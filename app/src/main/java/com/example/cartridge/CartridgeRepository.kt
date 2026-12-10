package com.example.cartridge

import android.system.Os
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CartridgeRepository(
  private val baseDir: File,
  private val nativeLibDir: String? = null,
) {
  private val kerneliaRoot = File(baseDir, "kernelia")
  private val cartuchosDir = File(kerneliaRoot, "cartuchos")
  private val instanciasDir = File(kerneliaRoot, "instancias")
  private val baseCartridgeId = "base-0.1.0"
  private val baseRootfs = File(cartuchosDir, "$baseCartridgeId/rootfs")

  fun ensureBaseAssembled(): CartridgeInfo {
    listOf(
      "bin", "dev", "etc", "etc/apk", "home", "proc", "root", "run",
      "tmp", "usr/bin", "var/cache/apk", "var/log", "var/tmp"
    ).forEach { rel ->
      File(baseRootfs, rel).mkdirs()
    }

    writeIfMissing(
      File(baseRootfs, "etc/kernelia-release"),
      "KERNELIA_NAME=Kernelia\nKERNELIA_VERSION=0.1.0\nKERNELIA_MOTOR=cero-capas-kfs\n"
    )
    writeIfMissing(File(baseRootfs, "etc/hostname"), "kernelia\n")
    val defaultProfile =
      "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin\n" +
        "export HOME=/root\nexport PS1='kernelia:\\w\\$ '\n"
    val profileFile = File(baseRootfs, "etc/profile")
    if (!profileFile.exists()) {
      writeIfMissing(profileFile, defaultProfile)
    } else {
      val currentProfile = runCatching { profileFile.readText() }.getOrNull().orEmpty()
      if (!currentProfile.contains("/sbin") &&
        currentProfile.contains("PATH=/bin:/usr/bin:/system/bin")
      ) {
        profileFile.writeText(defaultProfile)
      }
    }
    writeIfMissing(
      File(baseRootfs, "etc/resolv.conf"),
      "nameserver 8.8.8.8\nnameserver 1.1.1.1\n"
    )
    writeIfMissing(
      File(baseRootfs, "etc/hosts"),
      "127.0.0.1 localhost kernelia\n::1 localhost kernelia\n"
    )
    writeIfMissing(
      File(baseRootfs, "etc/passwd"),
      "root:x:0:0:root:/root:/bin/sh\nnobody:x:65534:65534:nobody:/:/sbin/nologin\n"
    )
    writeIfMissing(
      File(baseRootfs, "etc/group"),
      "root:x:0:\ntty:x:5:\nnobody:x:65534:\n"
    )
    writeIfMissing(
      File(baseRootfs, "etc/shells"),
      "/bin/sh\n/bin/ash\n/bin/bash\n"
    )
    writeIfMissing(
      File(baseRootfs, "root/bienvenida.txt"),
      "Bienvenido a Kernelia (cartucho base-0.1.0).\n" +
        "Los clones usan capas COW (upper + lower + whiteouts .wh.*).\n" +
        "Tus cambios en un clon nunca modifican el cartucho base.\n"
    )

    migrateBusyboxLink()
    return buildBaseInfo()
  }

  /**
   * Migrates rootfs/bin/busybox to point to nativeLibraryDir/libbusybox.so when present.
   * Preserves an existing regular file as busybox.anterior so user data/binaries are never lost.
   */
  fun migrateBusyboxLink(): File {
    val binDir = File(baseRootfs, "bin").apply { mkdirs() }
    val busyboxLink = File(binDir, "busybox")
    val targetLib = nativeLibDir?.let { File(it, "libbusybox.so") }
    if (targetLib != null && targetLib.exists()) {
      try {
        val lstatExists = runCatching { Os.lstat(busyboxLink.absolutePath) }.isSuccess
        if (lstatExists) {
          val existingTarget = runCatching { Os.readlink(busyboxLink.absolutePath) }.getOrNull()
          if (existingTarget == targetLib.absolutePath) {
            return busyboxLink
          }
          if (existingTarget == null && busyboxLink.isFile) {
            val backup = File(binDir, "busybox.anterior")
            if (!backup.exists()) {
              busyboxLink.renameTo(backup)
            } else {
              busyboxLink.delete()
            }
          } else {
            busyboxLink.delete()
          }
        }
        Os.symlink(targetLib.absolutePath, busyboxLink.absolutePath)
      } catch (_: Throwable) {
        // On filesystems/hosts without symlink capability, ignore gracefully
      }
    }
    return busyboxLink
  }

  fun baseRootfsDir(): File = baseRootfs

  fun busyboxPathInRootfs(): File = File(baseRootfs, "bin/busybox")

  fun alpineVersion(): String? =
    File(baseRootfs, "etc/alpine-release")
      .takeIf { it.isFile }
      ?.readText()
      ?.trim()
      ?.takeIf { it.isNotEmpty() }

  fun isAlpineInstalled(): Boolean =
    File(baseRootfs, "etc/alpine-release").isFile &&
      File(baseRootfs, "bin/busybox").exists() &&
      File(baseRootfs, "lib/ld-musl-aarch64.so.1").exists()

  fun resolvePhysicalFile(cartridge: CartridgeInfo, virtualPath: String): File? =
    resolveMergedEntry(cartridge, virtualPath, followLastSymlink = true)?.first

  private fun resolveMergedEntry(
    cartridge: CartridgeInfo,
    virtualPath: String,
    followLastSymlink: Boolean,
    depth: Int = 0,
  ): Triple<File, CowLayerOrigin, String>? {
    if (depth > 16) return null
    val cleanRel = normalizeVirtualPath(virtualPath)
    val upperRoot = cartridge.upperPath?.let { File(it) }
    val lowerRoot = File(cartridge.lowerPath)
    if (cleanRel.isEmpty()) {
      return if (upperRoot != null && upperRoot.exists()) {
        Triple(upperRoot, CowLayerOrigin.UPPER, "")
      } else {
        Triple(lowerRoot, CowLayerOrigin.LOWER, "")
      }
    }

    val parts = cleanRel.split("/")
    val curParts = mutableListOf<String>()
    var lastPair: Triple<File, CowLayerOrigin, String>? = null

    for (i in parts.indices) {
      curParts.add(parts[i])
      val curRel = curParts.joinToString("/")
      if (upperRoot != null && isWhiteouted(upperRoot, curRel)) return null
      val opaqueBlocked = upperRoot != null && isLowerBlockedByOpaque(upperRoot, curRel)

      val upperFile = upperRoot?.let { File(it, curRel) }
      val lowerFile = File(lowerRoot, curRel)
      val upperSym = upperFile?.let { readSymlinkRaw(it) }
      val lowerSym = if (!opaqueBlocked) readSymlinkRaw(lowerFile) else null

      val upperExists = upperFile != null && (upperSym != null || upperFile.exists())
      val lowerExists = !opaqueBlocked && (lowerSym != null || lowerFile.exists())

      val (chosenFile, chosenOrigin, symTarget) = when {
        upperExists -> {
          val org = if (lowerExists) CowLayerOrigin.COPY_UP else CowLayerOrigin.UPPER
          Triple(upperFile!!, org, upperSym)
        }
        lowerExists -> Triple(lowerFile, CowLayerOrigin.LOWER, lowerSym)
        else -> return null
      }

      if (symTarget != null && (i < parts.lastIndex || followLastSymlink)) {
        val isHostTarget = symTarget.startsWith("/system/") ||
          symTarget.startsWith("/data/") ||
          symTarget.startsWith("/apex/") ||
          symTarget.startsWith("/vendor/")
        if (isHostTarget) {
          if (i == parts.lastIndex) {
            return Triple(chosenFile, chosenOrigin, curRel)
          }
          return null
        }

        val resolvedBaseRel = if (symTarget.startsWith("/")) {
          normalizeVirtualPath(symTarget)
        } else {
          val parentRel = curParts.dropLast(1).joinToString("/")
          normalizeVirtualPath(if (parentRel.isEmpty()) symTarget else "$parentRel/$symTarget")
        }
        val tail = parts.subList(i + 1, parts.size).joinToString("/")
        val redirectedRel = listOf(resolvedBaseRel, tail).filter { it.isNotEmpty() }.joinToString("/")
        return resolveMergedEntry(
          cartridge = cartridge,
          virtualPath = "/$redirectedRel",
          followLastSymlink = followLastSymlink,
          depth = depth + 1,
        )
      }

      lastPair = Triple(chosenFile, chosenOrigin, curRel)
    }

    return lastPair
  }

  private fun readSymlinkRaw(file: File): String? {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
      val isSym = runCatching { java.nio.file.Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
      if (isSym) {
        return runCatching { java.nio.file.Files.readSymbolicLink(file.toPath()).toString() }.getOrNull()
      }
    }
    return runCatching { Os.readlink(file.absolutePath) }.getOrNull()
  }

  fun findFirstVirtualBinary(cartridge: CartridgeInfo, virtualPaths: List<String>): String? {
    for (vpath in virtualPaths) {
      val resolved = resolvePhysicalFile(cartridge, vpath) ?: continue
      val canon = runCatching { resolved.canonicalFile }.getOrDefault(resolved)
      if (canon.isFile || resolved.exists()) return vpath
    }
    return null
  }

  fun hasBashInstalled(cartridge: CartridgeInfo? = null): Boolean {
    val bashFile = if (cartridge != null) {
      resolvePhysicalFile(cartridge, "/bin/bash")
        ?: resolvePhysicalFile(cartridge, "/usr/bin/bash")
    } else {
      File(baseRootfs, "bin/bash").takeIf { it.exists() }
        ?: File(baseRootfs, "usr/bin/bash").takeIf { it.exists() }
    } ?: return false
    val resolved = runCatching { bashFile.canonicalFile }.getOrDefault(bashFile)
    return com.example.pty.Arm64ElfBuilder.isElf64Aarch64(resolved)
  }

  fun preferredShellExecutable(
    cartridge: CartridgeInfo? = null,
    preferBash: Boolean = false,
  ): String = resolveShellSelection(cartridge, preferBash).first

  fun preferredVirtualShellPath(
    cartridge: CartridgeInfo? = null,
    preferBash: Boolean = false,
  ): String? = resolveShellSelection(cartridge, preferBash).second

  private fun resolveShellSelection(
    cartridge: CartridgeInfo?,
    preferBash: Boolean,
  ): Pair<String, String?> {
    fun findFirstElf(vpaths: List<String>): Pair<String, String?>? {
      for (vpath in vpaths) {
        val file = if (cartridge != null) {
          resolvePhysicalFile(cartridge, vpath)
        } else {
          File(baseRootfs, normalizeVirtualPath(vpath)).takeIf { it.exists() }
        } ?: continue
        val resolved = runCatching { file.canonicalFile }.getOrDefault(file)
        if (com.example.pty.Arm64ElfBuilder.isElf64Aarch64(resolved)) {
          return resolved.absolutePath to vpath
        }
      }
      return null
    }

    if (preferBash) {
      findFirstElf(listOf("/bin/bash", "/usr/bin/bash"))?.let { return it }
    }

    val preferGuestShellFirst = cartridge != null && (
      detectLibcFlavor(cartridge) in listOf(LibcFlavor.GLIBC, LibcFlavor.GLIBC_PATCHED) ||
        detectPackageEcosystem(cartridge) in listOf(PackageEcosystem.APT, PackageEcosystem.PACMAN)
      )
    if (preferGuestShellFirst) {
      findFirstElf(
        listOf(
          "/bin/bash",
          "/usr/bin/bash",
          "/bin/dash",
          "/usr/bin/dash",
          "/bin/sh",
          "/usr/bin/sh",
          "/bin/busybox",
        )
      )?.let { return it }
    }

    val libBusybox = nativeLibDir?.let { File(it, "libbusybox.so") }
    if (libBusybox != null && libBusybox.exists()) {
      return libBusybox.absolutePath to "/bin/sh"
    }

    findFirstElf(
      listOf(
        "/bin/busybox",
        "/bin/bash",
        "/usr/bin/bash",
        "/bin/dash",
        "/usr/bin/dash",
        "/bin/sh",
        "/usr/bin/sh",
      )
    )?.let { return it }

    return "/system/bin/sh" to null
  }

  fun listCartridges(): List<CartridgeInfo> {
    ensureBaseAssembled()
    val items = mutableListOf(buildBaseInfo())
    val dirs = instanciasDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: emptyList()
    for (dir in dirs) {
      val metaFile = File(dir, "meta.json")
      val upperDir = File(dir, "upper").apply { mkdirs() }
      val meta = runCatching { JSONObject(metaFile.readText()) }.getOrNull()
      val name = meta?.optString("name", dir.name) ?: dir.name
      val createdAt = meta?.optString("createdAt", "") ?: ""
      val customLower = meta?.optString("lowerPath", "")
        ?.takeIf { it.isNotBlank() && File(it).isDirectory }
      val resolvedLower = customLower ?: baseRootfs.absolutePath
      val defaultMode = if (customLower != null) "distro-cow" else "kfs-cow"
      val (changes, whiteouts) = countUpperStats(upperDir)
      val draft = CartridgeInfo(
        id = dir.name,
        name = name,
        baseId = meta?.optString("baseId", baseCartridgeId) ?: baseCartridgeId,
        isBase = false,
        mode = meta?.optString("mode", defaultMode) ?: defaultMode,
        rootPath = dir.absolutePath,
        lowerPath = resolvedLower,
        upperPath = upperDir.absolutePath,
        createdAt = createdAt,
        upperChangesCount = changes,
        whiteoutsCount = whiteouts,
      )
      items.add(draft.copy(distroSummary = detectDistroSummary(draft)))
    }
    return items
  }

  fun cloneBase(rawName: String): CartridgeInfo = cloneFromCartridge(source = null, rawName = rawName)

  fun cloneFromCartridge(source: CartridgeInfo?, rawName: String): CartridgeInfo {
    ensureBaseAssembled()
    val cleanName = rawName.trim()
      .lowercase(Locale.US)
      .replace(Regex("[^a-z0-9_-]"), "-")
      .trim('-')
      .ifEmpty { "clon-${System.currentTimeMillis() % 10000}" }

    var candidateId = cleanName
    var suffix = 2
    while (File(instanciasDir, candidateId).exists()) {
      candidateId = "$cleanName-$suffix"
      suffix++
    }

    val cloneDir = File(instanciasDir, candidateId).apply { mkdirs() }
    val upperDir = File(cloneDir, "upper").apply { mkdirs() }
    if (source != null && !source.isBase) {
      val sourceUpper = source.upperPath?.let { File(it) }
      if (sourceUpper != null && sourceUpper.exists()) {
        copyUpperTreePreservingSymlinks(sourceUpper, upperDir)
      }
    }
    val sourceLower = source?.takeIf { !it.isBase }
      ?.lowerPath
      ?.takeIf { it.isNotBlank() && File(it).isDirectory }
      ?: baseRootfs.absolutePath
    val usesCustomLower = File(sourceLower).canonicalPath != baseRootfs.canonicalPath
    val resolvedBaseId = if (usesCustomLower) source?.baseId ?: baseCartridgeId else baseCartridgeId
    val resolvedMode = if (usesCustomLower) "distro-cow" else "kfs-cow"

    val (changes, whiteouts) = countUpperStats(upperDir)
    val created = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
    val meta = JSONObject().apply {
      put("id", candidateId)
      put("name", rawName.trim().ifEmpty { candidateId })
      put("baseId", resolvedBaseId)
      if (usesCustomLower) {
        put("lowerPath", sourceLower)
      }
      if (source != null && !source.isBase) {
        put("parentId", source.id)
      }
      put("mode", resolvedMode)
      put("createdAt", created)
    }
    File(cloneDir, "meta.json").writeText(meta.toString(2))

    val createdInfo = CartridgeInfo(
      id = candidateId,
      name = meta.getString("name"),
      baseId = resolvedBaseId,
      isBase = false,
      mode = resolvedMode,
      rootPath = cloneDir.absolutePath,
      lowerPath = sourceLower,
      upperPath = upperDir.absolutePath,
      createdAt = created,
      upperChangesCount = changes,
      whiteoutsCount = whiteouts,
    )
    return createdInfo.copy(distroSummary = detectDistroSummary(createdInfo))
  }

  /**
   * If an imported archive extracted into `upper` turns out to be a complete standalone Linux rootfs
   * (e.g., Debian, Ubuntu, Arch, Void, Fedora or custom Alpine without COW whiteouts), promotes it
   * into an isolated `rootfs` lower layer (`mode = "distro-cow"`) with an empty writable `upper` layer
   * so base-0.1.0 files never bleed into the imported distribution.
   */
  fun promoteUpperToStandaloneDistroRootfs(cartridge: CartridgeInfo): CartridgeInfo {
    if (cartridge.isBase) return cartridge
    val upperDir = cartridge.upperPath?.let { File(it) } ?: return cartridge
    if (!looksLikeStandaloneLinuxRootfs(upperDir)) return cartridge

    val cartridgeDir = File(cartridge.rootPath)
    val rootfsDir = File(cartridgeDir, "rootfs")
    if (rootfsDir.exists()) {
      rootfsDir.deleteRecursively()
    }
    if (!upperDir.renameTo(rootfsDir)) {
      return cartridge
    }
    val freshUpper = File(cartridgeDir, "upper").apply { mkdirs() }

    listOf("proc", "tmp", "root", "dev", "run", "etc").forEach { rel ->
      File(rootfsDir, rel).mkdirs()
    }
    writeIfMissing(
      File(rootfsDir, "etc/resolv.conf"),
      "nameserver 8.8.8.8\nnameserver 1.1.1.1\n",
    )
    writeIfMissing(
      File(rootfsDir, "etc/hosts"),
      "127.0.0.1 localhost kernelia\n::1 localhost kernelia\n",
    )
    writeIfMissing(File(rootfsDir, "etc/hostname"), "kernelia\n")

    val metaFile = File(cartridgeDir, "meta.json")
    val meta = runCatching { JSONObject(metaFile.readText()) }.getOrElse { JSONObject() }
    meta.put("id", cartridge.id)
    meta.put("name", cartridge.name)
    meta.put("baseId", cartridge.id)
    meta.put("mode", "distro-cow")
    meta.put("lowerPath", rootfsDir.absolutePath)
    meta.remove("parentId")
    metaFile.writeText(meta.toString(2))

    val promoted = cartridge.copy(
      baseId = cartridge.id,
      mode = "distro-cow",
      lowerPath = rootfsDir.absolutePath,
      upperPath = freshUpper.absolutePath,
      upperChangesCount = 0,
      whiteoutsCount = 0,
    )
    ensureDistroCompatibilityFiles(promoted)
    val (changes, whiteouts) = countUpperStats(freshUpper)
    return promoted.copy(
      upperChangesCount = changes,
      whiteoutsCount = whiteouts,
      distroSummary = detectDistroSummary(promoted),
    )
  }

  private fun looksLikeStandaloneLinuxRootfs(dir: File): Boolean {
    if (!dir.isDirectory) return false
    val hasShellOrUsrBin = File(dir, "usr/bin").isDirectory ||
      File(dir, "bin/sh").exists() ||
      File(dir, "bin/bash").exists() ||
      File(dir, "usr/bin/bash").exists()
    if (!hasShellOrUsrBin) return false

    val hasDistroOrLibc = listOf(
      "etc/os-release",
      "etc/alpine-release",
      "etc/debian_version",
      "var/lib/dpkg",
      "var/lib/pacman",
      "lib/ld-linux-aarch64.so.1",
      "lib/aarch64-linux-gnu/ld-linux-aarch64.so.1",
      "usr/lib/ld-linux-aarch64.so.1",
      "lib/ld-musl-aarch64.so.1",
    ).any { File(dir, it).exists() }
    if (!hasDistroOrLibc) return false

    val hasWhiteoutMarkers = dir.walkTopDown().any { f ->
      f.name.startsWith(WHITEOUT_PREFIX)
    }
    return !hasWhiteoutMarkers
  }

  private fun copyUpperTreePreservingSymlinks(srcDir: File, dstDir: File) {
    dstDir.mkdirs()
    val children = srcDir.listFiles() ?: return
    for (child in children) {
      val dst = File(dstDir, child.name)
      val symTarget = runCatching { Os.readlink(child.absolutePath) }.getOrNull()
      if (symTarget != null) {
        runCatching { Os.symlink(symTarget, dst.absolutePath) }
      } else if (child.isDirectory) {
        copyUpperTreePreservingSymlinks(child, dst)
      } else if (child.isFile) {
        child.copyTo(dst, overwrite = true)
        if (child.canExecute()) {
          dst.setExecutable(true, false)
        }
      }
    }
  }

  fun resetCloneUpper(cartridge: CartridgeInfo) {
    if (cartridge.isBase) return
    val upper = cartridge.upperPath?.let { File(it) } ?: return
    upper.deleteRecursively()
    upper.mkdirs()
  }

  fun deleteClone(cartridge: CartridgeInfo) {
    if (cartridge.isBase) return
    val targetDir = File(cartridge.rootPath)
    val ownedRootfs = File(targetDir, "rootfs")
    if (ownedRootfs.exists() && ownedRootfs.isDirectory) {
      val ownedCanonical = ownedRootfs.canonicalPath
      val dependentDirs = instanciasDir.listFiles()
        ?.filter { it.isDirectory && it.canonicalPath != targetDir.canonicalPath }
        ?.filter { sibling ->
          val meta = runCatching { JSONObject(File(sibling, "meta.json").readText()) }.getOrNull()
          val lower = meta?.optString("lowerPath", "") ?: ""
          lower.isNotBlank() && runCatching { File(lower).canonicalPath }.getOrNull() == ownedCanonical
        }
        ?.sortedBy { it.name }
        .orEmpty()

      if (dependentDirs.isNotEmpty()) {
        val newOwnerDir = dependentDirs.first()
        val relocatedRootfs = File(newOwnerDir, "rootfs")
        if (ownedRootfs.renameTo(relocatedRootfs)) {
          dependentDirs.forEach { sibling ->
            val metaFile = File(sibling, "meta.json")
            val meta = runCatching { JSONObject(metaFile.readText()) }.getOrElse { JSONObject() }
            meta.put("lowerPath", relocatedRootfs.absolutePath)
            meta.put("baseId", newOwnerDir.name)
            metaFile.writeText(meta.toString(2))
          }
        }
      }
    }
    targetDir.deleteRecursively()
  }

  fun buildEnvironment(cartridge: CartridgeInfo): Map<String, String> = buildMap {
    val usesKexecGuest = preferredShellExecutable(cartridge) != "/system/bin/sh"
    val homeDir = if (usesKexecGuest) "/root" else resolveWorkingDir(cartridge)
    put("TERM", "xterm-256color")
    put("LANG", "C.UTF-8")
    put("LC_ALL", "C.UTF-8")
    put("HOME", homeDir)
    put(
      "TMPDIR",
      if (usesKexecGuest) "/tmp" else File(cartridge.upperPath ?: cartridge.lowerPath, "tmp").absolutePath
    )
    put("PS1", "kernelia:${cartridge.id}:\\w\\$ ")
    put(
      "PATH",
      if (usesKexecGuest) {
        "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin"
      } else {
        "/bin:/usr/bin:/system/bin:/system/xbin"
      }
    )
    put("KERNELIA_CARTRIDGE", cartridge.id)
    put("DISPLAY", ":1")
    put("XDG_RUNTIME_DIR", "/run/user/0")
    put("NO_AT_BRIDGE", "1")
    val sockDir = File(baseDir, "ks").apply { mkdirs() }
    put("KERNELIA_SOCK_DIR", sockDir.absolutePath)
    if (usesKexecGuest) {
      put("KERNELIA_FAKE_ROOT", "1")
    }
    if (cartridge.isBase) {
      put("KERNELIA_ROOT", cartridge.lowerPath)
    } else {
      put("KERNELIA_LOWER", cartridge.lowerPath)
      put("KERNELIA_UPPER", cartridge.upperPath ?: cartridge.lowerPath)
      put("KERNELIA_ROOT", cartridge.upperPath ?: cartridge.lowerPath)
    }
  }

  /**
   * Provisions distro-specific rootless defaults inside the cartridge (`upper` for clones)
   * such as `/tmp`, APT sandbox bypass (`APT::Sandbox::User "root"`), and clean glibc NSS resolution.
   */
  fun ensureDistroCompatibilityFiles(cartridge: CartridgeInfo) {
    val targetRoot = if (cartridge.isBase) {
      File(cartridge.lowerPath)
    } else {
      File(cartridge.upperPath ?: cartridge.lowerPath)
    }
    listOf("tmp", "tmp/.X11-unix", "var/tmp", "dev/shm", "run", "run/user/0").forEach { rel ->
      File(targetRoot, rel).mkdirs()
    }

    val ecosystem = detectPackageEcosystem(cartridge)
    if (ecosystem == PackageEcosystem.APT) {
      listOf(
        "var/lib/apt/lists/partial",
        "var/cache/apt/archives/partial",
        "var/lib/dpkg/updates",
        "var/lib/dpkg/info",
        "var/log/apt",
      ).forEach { rel ->
        File(targetRoot, rel).mkdirs()
      }
      val aptConfPath = "/etc/apt/apt.conf.d/99kernelia-rootless.conf"
      if (resolvePhysicalFile(cartridge, aptConfPath) == null) {
        writeFile(
          cartridge,
          aptConfPath,
          "APT::Sandbox::User \"root\";\n" +
            "Acquire::Retries \"3\";\n" +
            "DPkg::Options { \"--force-unsafe-io\"; };\n",
        )
      }
    } else if (ecosystem == PackageEcosystem.PACMAN) {
      listOf(
        "var/lib/pacman/sync",
        "var/cache/pacman/pkg",
        "var/log",
      ).forEach { rel ->
        File(targetRoot, rel).mkdirs()
      }
      val pacmanConf = resolvePhysicalFile(cartridge, "/etc/pacman.conf")
      if (pacmanConf != null && pacmanConf.isFile) {
        val raw = runCatching { pacmanConf.readText() }.getOrDefault("")
        val patched = AlpinePackageParser.injectPacmanDisableSandbox(raw)
        if (patched != raw) {
          writeFile(cartridge, "/etc/pacman.conf", patched)
        }
      }
    }

    val libc = detectLibcFlavor(cartridge)
    if (libc == LibcFlavor.GLIBC || libc == LibcFlavor.GLIBC_PATCHED) {
      val nssFile = resolvePhysicalFile(cartridge, "/etc/nsswitch.conf")
      if (nssFile == null) {
        writeFile(
          cartridge,
          "/etc/nsswitch.conf",
          "passwd:         files\n" +
            "group:          files\n" +
            "shadow:         files\n" +
            "hosts:          files dns\n" +
            "networks:       files\n" +
            "protocols:      files\n" +
            "services:       files\n",
        )
      } else if (nssFile.isFile) {
        val currentNss = runCatching { nssFile.readText() }.getOrDefault("")
        val hasSystemdResolve = currentNss.lines().any { line ->
          val trimmed = line.trim()
          trimmed.startsWith("hosts:") && trimmed.contains("resolve") && !trimmed.contains("dns")
        }
        if (hasSystemdResolve) {
          val updated = currentNss.lines().joinToString("\n") { line ->
            if (line.trim().startsWith("hosts:")) "hosts:          files dns" else line
          } + "\n"
          writeFile(cartridge, "/etc/nsswitch.conf", updated)
        }
      }
    }
  }

  fun resolveWorkingDir(cartridge: CartridgeInfo): String {
    val upperRoot = cartridge.upperPath?.let { File(it, "root") }
    if (upperRoot != null && upperRoot.exists()) return upperRoot.absolutePath
    val baseHome = File(cartridge.lowerPath, "root")
    if (baseHome.exists()) return baseHome.absolutePath
    return cartridge.lowerPath
  }

  // --- COW Merged Virtual File System ---

  fun listMergedDir(cartridge: CartridgeInfo, virtualDir: String): List<VirtualFileEntry> {
    val cleanRel = normalizeVirtualPath(virtualDir)
    val resolvedRel = if (cleanRel.isEmpty()) {
      ""
    } else {
      resolveMergedEntry(cartridge, virtualDir, followLastSymlink = true)?.third ?: cleanRel
    }
    val lowerDir = if (resolvedRel.isEmpty()) File(cartridge.lowerPath) else File(cartridge.lowerPath, resolvedRel)
    val upperDir = cartridge.upperPath?.let {
      if (resolvedRel.isEmpty()) File(it) else File(it, resolvedRel)
    }

    val whiteouts = mutableSetOf<String>()
    val entriesMap = linkedMapOf<String, VirtualFileEntry>()
    val upperRootFile = cartridge.upperPath?.let { File(it) }
    val dirOpaqueBlocked = upperRootFile != null && (
      (upperDir != null && File(upperDir, OPAQUE_MARKER).exists()) ||
        isLowerBlockedByOpaque(upperRootFile, resolvedRel)
      )

    // 1. Inspect upper layer first (files + whiteouts .wh.<name>)
    if (upperDir != null && upperDir.exists() && upperDir.isDirectory) {
      upperDir.listFiles()?.forEach { f ->
        if (f.name == OPAQUE_MARKER) {
          // Directory opacity marker is internal metadata
        } else if (f.name.startsWith(WHITEOUT_PREFIX)) {
          whiteouts.add(f.name.removePrefix(WHITEOUT_PREFIX))
        } else {
          val vPath = joinVirtualPath(cleanRel, f.name)
          val existsInLower = !dirOpaqueBlocked && File(lowerDir, f.name).exists()
          val isElf = !f.isDirectory && com.example.pty.Arm64ElfBuilder.isElf64Aarch64(f)
          val isScript = !f.isDirectory && !isElf && hasShebangHeader(f)
          entriesMap[f.name] = VirtualFileEntry(
            name = f.name,
            virtualPath = vPath,
            isDirectory = f.isDirectory,
            sizeBytes = if (f.isFile) f.length() else 0L,
            origin = if (existsInLower) CowLayerOrigin.COPY_UP else CowLayerOrigin.UPPER,
            isExecutableElf = isElf,
            isExecutableScript = isScript,
          )
        }
      }
    }

    // 2. Inspect lower layer for entries not shadowed by upper, whiteout, or opaque parent
    if (!dirOpaqueBlocked && lowerDir.exists() && lowerDir.isDirectory) {
      lowerDir.listFiles()?.forEach { f ->
        if (f.name !in whiteouts && f.name !in entriesMap) {
          val vPath = joinVirtualPath(cleanRel, f.name)
          val isElf = !f.isDirectory && com.example.pty.Arm64ElfBuilder.isElf64Aarch64(f)
          val isScript = !f.isDirectory && !isElf && hasShebangHeader(f)
          entriesMap[f.name] = VirtualFileEntry(
            name = f.name,
            virtualPath = vPath,
            isDirectory = f.isDirectory,
            sizeBytes = if (f.isFile) f.length() else 0L,
            origin = CowLayerOrigin.LOWER,
            isExecutableElf = isElf,
            isExecutableScript = isScript,
          )
        }
      }
    }

    return entriesMap.values.sortedWith(
      compareByDescending<VirtualFileEntry> { it.isDirectory }.thenBy { it.name.lowercase(Locale.US) }
    )
  }

  fun readMergedFile(cartridge: CartridgeInfo, virtualPath: String): VirtualReadResult {
    val cleanRel = normalizeVirtualPath(virtualPath)
    if (cleanRel.isEmpty()) return VirtualReadResult.BinaryOrError("Ruta inválida")

    val upperRoot = cartridge.upperPath?.let { File(it) }
    if (upperRoot != null && isWhiteouted(upperRoot, cleanRel)) {
      return VirtualReadResult.BinaryOrError("El archivo fue eliminado en la capa COW (whiteout).")
    }
    val resolved = resolveMergedEntry(cartridge, virtualPath, followLastSymlink = true)
      ?: return VirtualReadResult.BinaryOrError("Archivo no encontrado: /$cleanRel")

    val (targetFile, origin, _) = resolved
    if (targetFile.isDirectory) {
      return VirtualReadResult.BinaryOrError("Es un directorio")
    }
    if (targetFile.length() > 256 * 1024) {
      return VirtualReadResult.BinaryOrError("Archivo demasiado grande para visor de texto (${targetFile.length()} B)")
    }
    return try {
      VirtualReadResult.Text(
        content = targetFile.readText(),
        origin = origin,
        physicalPath = targetFile.absolutePath,
      )
    } catch (e: Exception) {
      VirtualReadResult.BinaryOrError("No se pudo leer como UTF-8: ${e.message}")
    }
  }

  fun detectLibcFlavor(cartridge: CartridgeInfo): LibcFlavor {
    val hasGlibcLinker = listOf(
      "/lib/ld-linux-aarch64.so.1",
      "/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1",
      "/usr/lib/ld-linux-aarch64.so.1",
    ).any { resolvePhysicalFile(cartridge, it)?.exists() == true }
    if (hasGlibcLinker) {
      val hasPatchShim = resolvePhysicalFile(cartridge, "/lib/libkpatch_glibc.so")?.exists() == true ||
        resolvePhysicalFile(cartridge, "/lib/aarch64-linux-gnu/libkpatch_glibc.so")?.exists() == true ||
        resolvePhysicalFile(cartridge, "/usr/lib/libkpatch_glibc.so")?.exists() == true
      return if (hasPatchShim) LibcFlavor.GLIBC_PATCHED else LibcFlavor.GLIBC
    }
    val hasMusl = resolvePhysicalFile(cartridge, "/lib/ld-musl-aarch64.so.1")?.exists() == true
    return if (hasMusl) LibcFlavor.MUSL else LibcFlavor.NONE
  }

  fun detectPackageEcosystem(cartridge: CartridgeInfo): PackageEcosystem {
    if (resolvePhysicalFile(cartridge, "/lib/apk/db/installed")?.isFile == true ||
      resolvePhysicalFile(cartridge, "/etc/apk/repositories")?.isFile == true ||
      resolvePhysicalFile(cartridge, "/etc/alpine-release")?.isFile == true
    ) {
      return PackageEcosystem.APK
    }
    if (resolvePhysicalFile(cartridge, "/var/lib/dpkg/status")?.isFile == true ||
      resolvePhysicalFile(cartridge, "/etc/apt/sources.list")?.isFile == true ||
      resolvePhysicalFile(cartridge, "/etc/apt/sources.list.d")?.isDirectory == true ||
      resolvePhysicalFile(cartridge, "/etc/debian_version")?.isFile == true
    ) {
      return PackageEcosystem.APT
    }
    if (resolvePhysicalFile(cartridge, "/var/lib/pacman/local")?.isDirectory == true ||
      resolvePhysicalFile(cartridge, "/etc/pacman.conf")?.isFile == true ||
      resolvePhysicalFile(cartridge, "/etc/pacman.d/mirrorlist")?.isFile == true
    ) {
      return PackageEcosystem.PACMAN
    }
    return if (resolvePhysicalFile(cartridge, "/lib/ld-musl-aarch64.so.1")?.exists() == true) {
      PackageEcosystem.APK
    } else {
      PackageEcosystem.NONE
    }
  }

  fun detectDistroSummary(cartridge: CartridgeInfo): String {
    val osRelease = resolvePhysicalFile(cartridge, "/etc/os-release")
      ?.takeIf { it.isFile }
      ?.let { runCatching { it.readText() }.getOrNull() }
      ?.let { AlpinePackageParser.parseOsPrettyName(it) }
    if (!osRelease.isNullOrBlank()) return osRelease

    resolvePhysicalFile(cartridge, "/etc/alpine-release")
      ?.takeIf { it.isFile }
      ?.let { runCatching { it.readText().trim() }.getOrNull() }
      ?.takeIf { it.isNotEmpty() }
      ?.let { return "Alpine Linux $it" }

    resolvePhysicalFile(cartridge, "/etc/debian_version")
      ?.takeIf { it.isFile }
      ?.let { runCatching { it.readText().trim() }.getOrNull() }
      ?.takeIf { it.isNotEmpty() }
      ?.let { return "Debian $it" }

    return when (detectPackageEcosystem(cartridge)) {
      PackageEcosystem.PACMAN -> "Arch Linux ARM"
      PackageEcosystem.APT -> "Debian / Ubuntu Linux"
      PackageEcosystem.APK -> "Alpine Linux"
      PackageEcosystem.NONE -> "Rootfs Linux"
    }
  }

  fun readApkWorld(cartridge: CartridgeInfo): Set<String> {
    val worldFile = resolvePhysicalFile(cartridge, "/etc/apk/world")?.takeIf { it.isFile }
      ?: return emptySet()
    val raw = runCatching { worldFile.readText() }.getOrDefault("")
    return AlpinePackageParser.parseApkWorld(raw)
  }

  fun readApkWorldRaw(cartridge: CartridgeInfo): String {
    val worldFile = resolvePhysicalFile(cartridge, "/etc/apk/world")?.takeIf { it.isFile }
      ?: return ""
    return runCatching { worldFile.readText() }.getOrDefault("")
  }

  fun listInstalledPackages(cartridge: CartridgeInfo): List<InstalledApkPackage> {
    return when (detectPackageEcosystem(cartridge)) {
      PackageEcosystem.APK, PackageEcosystem.NONE -> {
        val mergedDbFile = resolvePhysicalFile(cartridge, "/lib/apk/db/installed")
          ?.takeIf { it.isFile }
          ?: return emptyList()
        val mergedText = runCatching { mergedDbFile.readText() }.getOrNull().orEmpty()
        val baseNames = if (!cartridge.isBase) {
          val baseDb = File(cartridge.lowerPath, "lib/apk/db/installed")
          if (baseDb.isFile) {
            AlpinePackageParser.parseInstalledDb(runCatching { baseDb.readText() }.getOrNull().orEmpty())
              .mapTo(hashSetOf()) { it.name }
          } else {
            emptySet()
          }
        } else {
          emptySet()
        }
        val worldSet = readApkWorld(cartridge)
        AlpinePackageParser.parseInstalledDb(
          dbText = mergedText,
          basePackageNames = baseNames,
          isClone = !cartridge.isBase,
          worldPackages = worldSet,
        )
      }
      PackageEcosystem.APT -> {
        val statusFile = resolvePhysicalFile(cartridge, "/var/lib/dpkg/status")
          ?.takeIf { it.isFile }
          ?: return emptyList()
        val mergedText = runCatching { statusFile.readText() }.getOrNull().orEmpty()
        val baseNames = if (!cartridge.isBase) {
          val baseStatus = File(cartridge.lowerPath, "var/lib/dpkg/status")
          if (baseStatus.isFile) {
            AlpinePackageParser.parseDpkgStatus(runCatching { baseStatus.readText() }.getOrNull().orEmpty())
              .mapTo(hashSetOf()) { it.name }
          } else {
            emptySet()
          }
        } else {
          emptySet()
        }
        AlpinePackageParser.parseDpkgStatus(
          statusText = mergedText,
          basePackageNames = baseNames,
          isClone = !cartridge.isBase,
        )
      }
      PackageEcosystem.PACMAN -> {
        val localEntries = listMergedDir(cartridge, "/var/lib/pacman/local")
          .filter { it.isDirectory }
        val descTexts = localEntries.mapNotNull { entry ->
          resolvePhysicalFile(cartridge, "${entry.virtualPath}/desc")
            ?.takeIf { it.isFile }
            ?.let { runCatching { it.readText() }.getOrNull() }
        }
        val baseNames = if (!cartridge.isBase) {
          val baseLocalDir = File(cartridge.lowerPath, "var/lib/pacman/local")
          val baseDescs = baseLocalDir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir -> File(dir, "desc").takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() } }
            .orEmpty()
          AlpinePackageParser.parsePacmanLocalDescs(baseDescs).mapTo(hashSetOf()) { it.name }
        } else {
          emptySet()
        }
        AlpinePackageParser.parsePacmanLocalDescs(
          descTexts = descTexts,
          basePackageNames = baseNames,
          isClone = !cartridge.isBase,
        )
      }
    }
  }

  fun listCachedCatalogPackages(cartridge: CartridgeInfo): List<CatalogApkPackage> {
    return when (detectPackageEcosystem(cartridge)) {
      PackageEcosystem.APK, PackageEcosystem.NONE -> {
        val entries = listMergedDir(cartridge, "/var/cache/apk")
          .filter { !it.isDirectory && it.name.startsWith("APKINDEX.") && it.name.endsWith(".tar.gz") }
        if (entries.isEmpty()) return emptyList()
        val merged = linkedMapOf<String, CatalogApkPackage>()
        for (entry in entries) {
          val phys = resolvePhysicalFile(cartridge, entry.virtualPath) ?: continue
          val tag = entry.name.removePrefix("APKINDEX.").removeSuffix(".tar.gz")
          AlpinePackageParser.readCachedApkIndex(phys, repoTag = tag).forEach { pkg ->
            if (!merged.containsKey(pkg.name)) {
              merged[pkg.name] = pkg
            }
          }
        }
        merged.values.sortedBy { it.name.lowercase(Locale.US) }
      }
      PackageEcosystem.APT -> {
        val entries = listMergedDir(cartridge, "/var/lib/apt/lists")
          .filter { !it.isDirectory && (it.name.endsWith("_Packages") || it.name == "Packages") }
          .take(8)
        if (entries.isEmpty()) return emptyList()
        val merged = linkedMapOf<String, CatalogApkPackage>()
        for (entry in entries) {
          val phys = resolvePhysicalFile(cartridge, entry.virtualPath)?.takeIf { it.isFile } ?: continue
          if (phys.length() > 16L * 1024L * 1024L) continue
          val raw = runCatching { phys.readText() }.getOrNull().orEmpty()
          AlpinePackageParser.parseAptPackagesIndex(raw, repoTag = entry.name, maxEntries = 3000)
            .forEach { pkg ->
              if (!merged.containsKey(pkg.name) && merged.size < 3000) {
                merged[pkg.name] = pkg
              }
            }
          if (merged.size >= 3000) break
        }
        merged.values.sortedBy { it.name.lowercase(Locale.US) }
      }
      PackageEcosystem.PACMAN -> emptyList()
    }
  }

  fun clearPackageCache(cartridge: CartridgeInfo): Int {
    val (cacheDir, predicate) = when (detectPackageEcosystem(cartridge)) {
      PackageEcosystem.APT -> "/var/cache/apt/archives" to { name: String ->
        name.endsWith(".deb")
      }
      PackageEcosystem.PACMAN -> "/var/cache/pacman/pkg" to { name: String ->
        name.contains(".pkg.tar.")
      }
      PackageEcosystem.APK, PackageEcosystem.NONE -> "/var/cache/apk" to { name: String ->
        name.endsWith(".apk") || name.endsWith(".tar.gz")
      }
    }
    val entries = listMergedDir(cartridge, cacheDir)
      .filter { !it.isDirectory && predicate(it.name) }
    var removed = 0
    for (entry in entries) {
      deleteEntry(cartridge, entry.virtualPath)
      removed++
    }
    return removed
  }

  fun clearApkCache(cartridge: CartridgeInfo): Int = clearPackageCache(cartridge)

  fun resolveActiveRepoConfigPath(
    cartridge: CartridgeInfo,
    ecosystem: PackageEcosystem = detectPackageEcosystem(cartridge),
  ): String {
    return when (ecosystem) {
      PackageEcosystem.APK, PackageEcosystem.NONE -> "/etc/apk/repositories"
      PackageEcosystem.PACMAN -> {
        val mirrorlist = resolvePhysicalFile(cartridge, "/etc/pacman.d/mirrorlist")
        if (mirrorlist != null && mirrorlist.isFile) {
          "/etc/pacman.d/mirrorlist"
        } else if (resolvePhysicalFile(cartridge, "/etc/pacman.conf")?.isFile == true) {
          "/etc/pacman.conf"
        } else {
          "/etc/pacman.d/mirrorlist"
        }
      }
      PackageEcosystem.APT -> {
        val sourcesList = resolvePhysicalFile(cartridge, "/etc/apt/sources.list")
          ?.takeIf { it.isFile }
          ?.let { runCatching { it.readText() }.getOrDefault("") }
          .orEmpty()
        val hasActiveSourcesList = sourcesList.lineSequence().any {
          val t = it.trim()
          t.isNotEmpty() && !t.startsWith("#")
        }
        if (hasActiveSourcesList) {
          return "/etc/apt/sources.list"
        }
        val deb822Candidates = listOf(
          "/etc/apt/sources.list.d/debian.sources",
          "/etc/apt/sources.list.d/ubuntu.sources",
        )
        deb822Candidates.firstOrNull { resolvePhysicalFile(cartridge, it)?.isFile == true }
          ?.let { return it }

        val dynamic = listMergedDir(cartridge, "/etc/apt/sources.list.d")
          .firstOrNull { !it.isDirectory && (it.name.endsWith(".sources") || it.name.endsWith(".list")) }
        dynamic?.virtualPath ?: "/etc/apt/sources.list"
      }
    }
  }

  fun readRepoConfigText(
    cartridge: CartridgeInfo,
    ecosystem: PackageEcosystem = detectPackageEcosystem(cartridge),
  ): String {
    val path = resolveActiveRepoConfigPath(cartridge, ecosystem)
    val file = resolvePhysicalFile(cartridge, path)?.takeIf { it.isFile } ?: return ""
    return runCatching { file.readText() }.getOrDefault("")
  }

  fun saveRepoConfigText(
    cartridge: CartridgeInfo,
    ecosystem: PackageEcosystem,
    content: String,
  ) {
    val path = resolveActiveRepoConfigPath(cartridge, ecosystem)
    val normalized = if (content.isNotEmpty() && !content.endsWith("\n")) "$content\n" else content
    writeFile(cartridge, path, normalized)
  }

  fun readApkRepositories(cartridge: CartridgeInfo): String =
    readRepoConfigText(cartridge, PackageEcosystem.APK)

  fun saveApkRepositories(cartridge: CartridgeInfo, content: String) {
    saveRepoConfigText(cartridge, PackageEcosystem.APK, content)
  }

  fun writeFile(cartridge: CartridgeInfo, virtualPath: String, content: String) {
    val cleanRel = normalizeVirtualPath(virtualPath)
    require(cleanRel.isNotEmpty()) { "Ruta vacía" }

    val targetRoot = if (cartridge.isBase) {
      File(cartridge.lowerPath)
    } else {
      File(cartridge.upperPath ?: cartridge.lowerPath)
    }

    val targetFile = File(targetRoot, cleanRel)
    targetFile.parentFile?.mkdirs()
    if (!cartridge.isBase) {
      clearWhiteout(targetRoot, cleanRel)
    }
    targetFile.writeText(content)
    if (content.startsWith("#!")) {
      targetFile.setExecutable(true, false)
    }
  }

  fun writeBytes(cartridge: CartridgeInfo, virtualPath: String, bytes: ByteArray) {
    val cleanRel = normalizeVirtualPath(virtualPath)
    require(cleanRel.isNotEmpty()) { "Ruta vacía" }

    val targetRoot = if (cartridge.isBase) {
      File(cartridge.lowerPath)
    } else {
      File(cartridge.upperPath ?: cartridge.lowerPath)
    }

    val targetFile = File(targetRoot, cleanRel)
    targetFile.parentFile?.mkdirs()
    if (!cartridge.isBase) {
      clearWhiteout(targetRoot, cleanRel)
    }
    targetFile.writeBytes(bytes)
    val isShebang = bytes.size >= 2 && bytes[0] == '#'.code.toByte() && bytes[1] == '!'.code.toByte()
    val isElf = bytes.size >= 4 &&
      bytes[0] == 0x7F.toByte() &&
      bytes[1] == 'E'.code.toByte() &&
      bytes[2] == 'L'.code.toByte() &&
      bytes[3] == 'F'.code.toByte()
    if (isShebang || isElf) {
      targetFile.setExecutable(true, false)
    }
  }

  fun createDirectory(cartridge: CartridgeInfo, virtualPath: String) {
    val cleanRel = normalizeVirtualPath(virtualPath)
    require(cleanRel.isNotEmpty()) { "Ruta vacía" }
    val targetRoot = if (cartridge.isBase) {
      File(cartridge.lowerPath)
    } else {
      File(cartridge.upperPath ?: cartridge.lowerPath)
    }
    var recreatedOverWhiteout = false
    if (!cartridge.isBase) {
      recreatedOverWhiteout = clearWhiteout(targetRoot, cleanRel)
    }
    val dir = File(targetRoot, cleanRel)
    dir.mkdirs()
    if (!cartridge.isBase && recreatedOverWhiteout && File(cartridge.lowerPath, cleanRel).exists()) {
      File(dir, OPAQUE_MARKER).writeText("")
    }
  }

  fun deleteEntry(cartridge: CartridgeInfo, virtualPath: String) {
    val cleanRel = normalizeVirtualPath(virtualPath)
    require(cleanRel.isNotEmpty()) { "No se puede borrar la raíz" }

    if (cartridge.isBase) {
      File(cartridge.lowerPath, cleanRel).deleteRecursively()
      return
    }

    val upperRoot = File(cartridge.upperPath ?: return)
    val upperTarget = File(upperRoot, cleanRel)
    if (upperTarget.exists()) {
      upperTarget.deleteRecursively()
    }
    val lowerTarget = File(cartridge.lowerPath, cleanRel)
    if (lowerTarget.exists() && !isLowerBlockedByOpaque(upperRoot, cleanRel)) {
      val parent = upperTarget.parentFile ?: upperRoot
      parent.mkdirs()
      File(parent, "$WHITEOUT_PREFIX${upperTarget.name}").writeText("")
    }
  }

  fun listUpperChanges(cartridge: CartridgeInfo): List<CowChangeEntry> {
    if (cartridge.isBase) return emptyList()
    val upperRoot = cartridge.upperPath?.let { File(it) } ?: return emptyList()
    if (!upperRoot.exists()) return emptyList()

    val entries = mutableListOf<CowChangeEntry>()
    upperRoot.walkTopDown().forEach { f ->
      if (f == upperRoot || f.name == OPAQUE_MARKER) return@forEach
      val rel = f.relativeTo(upperRoot).invariantSeparatorsPath
      if (isSyntheticProcCachePath(rel)) return@forEach
      if (f.name.startsWith(WHITEOUT_PREFIX)) {
        val targetName = f.name.removePrefix(WHITEOUT_PREFIX)
        val parentRel = f.parentFile?.relativeTo(upperRoot)?.invariantSeparatorsPath.orEmpty()
        val vRel = if (parentRel.isEmpty()) targetName else "$parentRel/$targetName"
        entries.add(
          CowChangeEntry(
            virtualPath = "/$vRel",
            isWhiteout = true,
            isDirectory = File(cartridge.lowerPath, vRel).isDirectory,
            sizeBytes = 0L,
            shadowsLower = true,
          )
        )
      } else if (f.isFile) {
        val shadowsLower = File(cartridge.lowerPath, rel).exists() && !isLowerBlockedByOpaque(upperRoot, rel)
        entries.add(
          CowChangeEntry(
            virtualPath = "/$rel",
            isWhiteout = false,
            isDirectory = false,
            sizeBytes = f.length(),
            shadowsLower = shadowsLower,
          )
        )
      }
    }
    return entries.sortedBy { it.virtualPath }
  }

  fun revertUpperEntry(cartridge: CartridgeInfo, virtualPath: String) {
    if (cartridge.isBase) return
    val cleanRel = normalizeVirtualPath(virtualPath)
    if (cleanRel.isEmpty()) return
    val upperRoot = cartridge.upperPath?.let { File(it) } ?: return
    val upperTarget = File(upperRoot, cleanRel)
    if (upperTarget.exists()) {
      upperTarget.deleteRecursively()
    }
    clearWhiteout(upperRoot, cleanRel)
  }

  private fun isWhiteouted(upperRoot: File, cleanRel: String): Boolean {
    val parts = cleanRel.split("/")
    var curr = upperRoot
    for (i in parts.indices) {
      val part = parts[i]
      if (File(curr, "$WHITEOUT_PREFIX$part").exists()) return true
      curr = File(curr, part)
      if (i < parts.lastIndex && File(curr, OPAQUE_MARKER).exists()) {
        return !File(curr, parts.subList(i + 1, parts.size).joinToString("/")).exists()
      }
    }
    return false
  }

  private fun isLowerBlockedByOpaque(upperRoot: File, cleanRel: String): Boolean {
    if (File(upperRoot, OPAQUE_MARKER).exists()) return true
    if (cleanRel.isEmpty()) return false
    val parts = cleanRel.split("/")
    var curr = upperRoot
    for (i in 0 until parts.lastIndex) {
      curr = File(curr, parts[i])
      if (File(curr, OPAQUE_MARKER).exists()) return true
    }
    return false
  }

  private fun clearWhiteout(upperRoot: File, cleanRel: String): Boolean {
    val target = File(upperRoot, cleanRel)
    val wh = File(target.parentFile ?: upperRoot, "$WHITEOUT_PREFIX${target.name}")
    return if (wh.exists()) {
      wh.delete()
    } else {
      false
    }
  }

  private fun buildBaseInfo(): CartridgeInfo {
    val base = CartridgeInfo(
      id = baseCartridgeId,
      name = "Base Linux 0.1.0",
      baseId = baseCartridgeId,
      isBase = true,
      mode = "lower-ro",
      rootPath = baseRootfs.absolutePath,
      lowerPath = baseRootfs.absolutePath,
      upperPath = null,
      createdAt = "Integrada",
      upperChangesCount = 0,
      whiteoutsCount = 0,
    )
    return base.copy(distroSummary = detectDistroSummary(base))
  }

  private fun countUpperStats(upperDir: File): Pair<Int, Int> {
    var changes = 0
    var whiteouts = 0
    upperDir.walkTopDown().forEach { f ->
      if (f != upperDir && f.name != OPAQUE_MARKER) {
        val rel = f.relativeTo(upperDir).invariantSeparatorsPath
        if (isSyntheticProcCachePath(rel)) return@forEach
        if (f.name.startsWith(WHITEOUT_PREFIX)) whiteouts++
        else if (f.isFile) changes++
      }
    }
    return changes to whiteouts
  }

  private fun isSyntheticProcCachePath(rel: String): Boolean =
    rel.startsWith("proc/.kexec_")

  private fun hasShebangHeader(file: File): Boolean {
    if (!file.isFile || file.length() < 3L || file.length() > 512 * 1024L) return false
    return runCatching {
      file.inputStream().use { input ->
        val b0 = input.read()
        val b1 = input.read()
        b0 == '#'.code && b1 == '!'.code
      }
    }.getOrDefault(false)
  }

  private fun writeIfMissing(file: File, content: String) {
    if (!file.exists()) {
      file.parentFile?.mkdirs()
      file.writeText(content)
    }
  }

  companion object {
    const val WHITEOUT_PREFIX = ".wh."
    const val OPAQUE_MARKER = ".wh..wh..opq"

    fun normalizeVirtualPath(path: String): String =
      path.replace('\\', '/')
        .split('/')
        .filter { it.isNotEmpty() && it != "." && it != ".." }
        .joinToString("/")

    fun joinVirtualPath(dir: String, child: String): String =
      if (dir.isEmpty()) "/$child" else "/$dir/$child"
  }
}
