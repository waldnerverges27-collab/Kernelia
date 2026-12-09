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

  fun resolvePhysicalFile(cartridge: CartridgeInfo, virtualPath: String): File? {
    val cleanRel = normalizeVirtualPath(virtualPath)
    if (cleanRel.isEmpty()) return null
    val upperRoot = cartridge.upperPath?.let { File(it) }
    if (upperRoot != null && isWhiteouted(upperRoot, cleanRel)) return null
    val upperFile = upperRoot?.let { File(it, cleanRel) }
    if (upperFile != null && upperFile.exists()) return upperFile
    if (upperRoot != null && isLowerBlockedByOpaque(upperRoot, cleanRel)) return null
    val lowerFile = File(cartridge.lowerPath, cleanRel)
    return if (lowerFile.exists()) lowerFile else null
  }

  fun hasBashInstalled(cartridge: CartridgeInfo? = null): Boolean {
    val bashFile = if (cartridge != null) {
      resolvePhysicalFile(cartridge, "/bin/bash")
    } else {
      File(baseRootfs, "bin/bash").takeIf { it.exists() }
    } ?: return false
    val resolved = runCatching { bashFile.canonicalFile }.getOrDefault(bashFile)
    return com.example.pty.Arm64ElfBuilder.isElf64Aarch64(resolved)
  }

  fun preferredShellExecutable(
    cartridge: CartridgeInfo? = null,
    preferBash: Boolean = false,
  ): String {
    if (preferBash && cartridge != null) {
      resolvePhysicalFile(cartridge, "/bin/bash")?.let { bashFile ->
        val resolved = runCatching { bashFile.canonicalFile }.getOrDefault(bashFile)
        if (com.example.pty.Arm64ElfBuilder.isElf64Aarch64(resolved)) {
          return resolved.absolutePath
        }
      }
    }
    val libBusybox = nativeLibDir?.let { File(it, "libbusybox.so") }
    if (libBusybox != null && libBusybox.exists()) {
      return libBusybox.absolutePath
    }
    val candidates = if (cartridge != null) {
      listOfNotNull(
        resolvePhysicalFile(cartridge, "/bin/busybox"),
        resolvePhysicalFile(cartridge, "/bin/sh"),
      )
    } else {
      listOf(File(baseRootfs, "bin/busybox"), File(baseRootfs, "bin/sh"))
    }
    for (candidate in candidates) {
      val resolved = runCatching { candidate.canonicalFile }.getOrDefault(candidate)
      if (com.example.pty.Arm64ElfBuilder.isElf64Aarch64(resolved)) {
        return resolved.absolutePath
      }
    }
    return "/system/bin/sh"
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
      val (changes, whiteouts) = countUpperStats(upperDir)
      items.add(
        CartridgeInfo(
          id = dir.name,
          name = name,
          baseId = meta?.optString("baseId", baseCartridgeId) ?: baseCartridgeId,
          isBase = false,
          mode = meta?.optString("mode", "kfs-cow") ?: "kfs-cow",
          rootPath = dir.absolutePath,
          lowerPath = baseRootfs.absolutePath,
          upperPath = upperDir.absolutePath,
          createdAt = createdAt,
          upperChangesCount = changes,
          whiteoutsCount = whiteouts,
        )
      )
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
    val (changes, whiteouts) = countUpperStats(upperDir)
    val created = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
    val meta = JSONObject().apply {
      put("id", candidateId)
      put("name", rawName.trim().ifEmpty { candidateId })
      put("baseId", baseCartridgeId)
      if (source != null && !source.isBase) {
        put("parentId", source.id)
      }
      put("mode", "kfs-cow")
      put("createdAt", created)
    }
    File(cloneDir, "meta.json").writeText(meta.toString(2))

    return CartridgeInfo(
      id = candidateId,
      name = meta.getString("name"),
      baseId = baseCartridgeId,
      isBase = false,
      mode = "kfs-cow",
      rootPath = cloneDir.absolutePath,
      lowerPath = baseRootfs.absolutePath,
      upperPath = upperDir.absolutePath,
      createdAt = created,
      upperChangesCount = changes,
      whiteoutsCount = whiteouts,
    )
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
    File(cartridge.rootPath).deleteRecursively()
  }

  fun buildEnvironment(cartridge: CartridgeInfo): Map<String, String> = buildMap {
    val usesKexecGuest = preferredShellExecutable(cartridge) != "/system/bin/sh"
    val homeDir = if (usesKexecGuest) "/root" else resolveWorkingDir(cartridge)
    put("TERM", "xterm-256color")
    put("HOME", homeDir)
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
    val lowerDir = if (cleanRel.isEmpty()) File(cartridge.lowerPath) else File(cartridge.lowerPath, cleanRel)
    val upperDir = cartridge.upperPath?.let {
      if (cleanRel.isEmpty()) File(it) else File(it, cleanRel)
    }

    val whiteouts = mutableSetOf<String>()
    val entriesMap = linkedMapOf<String, VirtualFileEntry>()
    val upperRootFile = cartridge.upperPath?.let { File(it) }
    val dirOpaqueBlocked = upperRootFile != null && (
      (upperDir != null && File(upperDir, OPAQUE_MARKER).exists()) ||
        isLowerBlockedByOpaque(upperRootFile, cleanRel)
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
    val upperFile = upperRoot?.let { File(it, cleanRel) }
    val lowerFile = File(cartridge.lowerPath, cleanRel)

    if (upperRoot != null && isWhiteouted(upperRoot, cleanRel)) {
      return VirtualReadResult.BinaryOrError("El archivo fue eliminado en la capa COW (whiteout).")
    }
    val opaqueBlocked = upperRoot != null && isLowerBlockedByOpaque(upperRoot, cleanRel)

    val (targetFile, origin) = when {
      upperFile != null && upperFile.exists() -> {
        val org = if (!opaqueBlocked && lowerFile.exists()) CowLayerOrigin.COPY_UP else CowLayerOrigin.UPPER
        upperFile to org
      }
      !opaqueBlocked && lowerFile.exists() -> lowerFile to CowLayerOrigin.LOWER
      else -> return VirtualReadResult.BinaryOrError("Archivo no encontrado: /$cleanRel")
    }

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
        resolvePhysicalFile(cartridge, "/lib/aarch64-linux-gnu/libkpatch_glibc.so")?.exists() == true
      return if (hasPatchShim) LibcFlavor.GLIBC_PATCHED else LibcFlavor.GLIBC
    }
    val hasMusl = resolvePhysicalFile(cartridge, "/lib/ld-musl-aarch64.so.1")?.exists() == true
    return if (hasMusl) LibcFlavor.MUSL else LibcFlavor.NONE
  }

  fun detectPackageEcosystem(cartridge: CartridgeInfo): PackageEcosystem {
    if (resolvePhysicalFile(cartridge, "/lib/apk/db/installed")?.isFile == true ||
      resolvePhysicalFile(cartridge, "/etc/apk/repositories")?.isFile == true
    ) {
      return PackageEcosystem.APK
    }
    if (resolvePhysicalFile(cartridge, "/var/lib/dpkg/status")?.isFile == true ||
      resolvePhysicalFile(cartridge, "/etc/apt/sources.list")?.isFile == true
    ) {
      return PackageEcosystem.APT
    }
    if (resolvePhysicalFile(cartridge, "/var/lib/pacman/local")?.isDirectory == true ||
      resolvePhysicalFile(cartridge, "/etc/pacman.conf")?.isFile == true
    ) {
      return PackageEcosystem.PACMAN
    }
    return if (isAlpineInstalled()) PackageEcosystem.APK else PackageEcosystem.NONE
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
    if (detectPackageEcosystem(cartridge) != PackageEcosystem.APK) return emptyList()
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
    return merged.values.sortedBy { it.name.lowercase(Locale.US) }
  }

  fun clearApkCache(cartridge: CartridgeInfo): Int {
    val entries = listMergedDir(cartridge, "/var/cache/apk")
      .filter { !it.isDirectory && (it.name.endsWith(".apk") || it.name.endsWith(".tar.gz")) }
    var removed = 0
    for (entry in entries) {
      deleteEntry(cartridge, entry.virtualPath)
      removed++
    }
    return removed
  }

  fun readRepoConfigText(
    cartridge: CartridgeInfo,
    ecosystem: PackageEcosystem = detectPackageEcosystem(cartridge),
  ): String {
    val path = when (ecosystem) {
      PackageEcosystem.APK, PackageEcosystem.NONE -> "/etc/apk/repositories"
      PackageEcosystem.APT -> "/etc/apt/sources.list"
      PackageEcosystem.PACMAN -> "/etc/pacman.d/mirrorlist"
    }
    val file = resolvePhysicalFile(cartridge, path)?.takeIf { it.isFile } ?: return ""
    return runCatching { file.readText() }.getOrDefault("")
  }

  fun saveRepoConfigText(
    cartridge: CartridgeInfo,
    ecosystem: PackageEcosystem,
    content: String,
  ) {
    val path = when (ecosystem) {
      PackageEcosystem.APK, PackageEcosystem.NONE -> "/etc/apk/repositories"
      PackageEcosystem.APT -> "/etc/apt/sources.list"
      PackageEcosystem.PACMAN -> "/etc/pacman.d/mirrorlist"
    }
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
    if (cleanRel.isEmpty()) return File(upperRoot, OPAQUE_MARKER).exists()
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

  private fun buildBaseInfo(): CartridgeInfo = CartridgeInfo(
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
