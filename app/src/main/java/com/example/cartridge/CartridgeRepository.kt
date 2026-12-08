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
      "bin", "dev", "etc", "home", "proc", "root", "tmp", "usr/bin", "var/log"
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
    val lowerFile = File(cartridge.lowerPath, cleanRel)
    return if (lowerFile.exists()) lowerFile else null
  }

  fun preferredShellExecutable(cartridge: CartridgeInfo? = null): String {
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

  fun cloneBase(rawName: String): CartridgeInfo {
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
    val created = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
    val meta = JSONObject().apply {
      put("id", candidateId)
      put("name", rawName.trim().ifEmpty { candidateId })
      put("baseId", baseCartridgeId)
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
      upperChangesCount = 0,
      whiteoutsCount = 0,
    )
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

    // 1. Inspect upper layer first (files + whiteouts .wh.<name>)
    if (upperDir != null && upperDir.exists() && upperDir.isDirectory) {
      upperDir.listFiles()?.forEach { f ->
        if (f.name.startsWith(WHITEOUT_PREFIX)) {
          whiteouts.add(f.name.removePrefix(WHITEOUT_PREFIX))
        } else {
          val vPath = joinVirtualPath(cleanRel, f.name)
          val existsInLower = File(lowerDir, f.name).exists()
          entriesMap[f.name] = VirtualFileEntry(
            name = f.name,
            virtualPath = vPath,
            isDirectory = f.isDirectory,
            sizeBytes = if (f.isFile) f.length() else 0L,
            origin = if (existsInLower) CowLayerOrigin.COPY_UP else CowLayerOrigin.UPPER,
            isExecutableElf = !f.isDirectory && com.example.pty.Arm64ElfBuilder.isElf64Aarch64(f),
          )
        }
      }
    }

    // 2. Inspect lower layer for entries not shadowed by upper or whiteout
    if (lowerDir.exists() && lowerDir.isDirectory) {
      lowerDir.listFiles()?.forEach { f ->
        if (f.name !in whiteouts && f.name !in entriesMap) {
          val vPath = joinVirtualPath(cleanRel, f.name)
          entriesMap[f.name] = VirtualFileEntry(
            name = f.name,
            virtualPath = vPath,
            isDirectory = f.isDirectory,
            sizeBytes = if (f.isFile) f.length() else 0L,
            origin = CowLayerOrigin.LOWER,
            isExecutableElf = !f.isDirectory && com.example.pty.Arm64ElfBuilder.isElf64Aarch64(f),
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

    val upperFile = cartridge.upperPath?.let { File(it, cleanRel) }
    val lowerFile = File(cartridge.lowerPath, cleanRel)

    if (upperFile != null && isWhiteouted(File(cartridge.upperPath), cleanRel)) {
      return VirtualReadResult.BinaryOrError("El archivo fue eliminado en la capa COW (whiteout).")
    }

    val (targetFile, origin) = when {
      upperFile != null && upperFile.exists() -> {
        val org = if (lowerFile.exists()) CowLayerOrigin.COPY_UP else CowLayerOrigin.UPPER
        upperFile to org
      }
      lowerFile.exists() -> lowerFile to CowLayerOrigin.LOWER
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
  }

  fun createDirectory(cartridge: CartridgeInfo, virtualPath: String) {
    val cleanRel = normalizeVirtualPath(virtualPath)
    require(cleanRel.isNotEmpty()) { "Ruta vacía" }
    val targetRoot = if (cartridge.isBase) {
      File(cartridge.lowerPath)
    } else {
      File(cartridge.upperPath ?: cartridge.lowerPath)
    }
    if (!cartridge.isBase) {
      clearWhiteout(targetRoot, cleanRel)
    }
    File(targetRoot, cleanRel).mkdirs()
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
    if (lowerTarget.exists()) {
      val parent = upperTarget.parentFile ?: upperRoot
      parent.mkdirs()
      File(parent, "$WHITEOUT_PREFIX${upperTarget.name}").writeText("")
    }
  }

  private fun isWhiteouted(upperRoot: File, cleanRel: String): Boolean {
    val parts = cleanRel.split("/")
    var curr = upperRoot
    for (part in parts) {
      if (File(curr, "$WHITEOUT_PREFIX$part").exists()) return true
      curr = File(curr, part)
    }
    return false
  }

  private fun clearWhiteout(upperRoot: File, cleanRel: String) {
    val target = File(upperRoot, cleanRel)
    val wh = File(target.parentFile ?: upperRoot, "$WHITEOUT_PREFIX${target.name}")
    if (wh.exists()) wh.delete()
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
      if (f != upperDir) {
        if (f.name.startsWith(WHITEOUT_PREFIX)) whiteouts++
        else if (f.isFile) changes++
      }
    }
    return changes to whiteouts
  }

  private fun writeIfMissing(file: File, content: String) {
    if (!file.exists()) {
      file.parentFile?.mkdirs()
      file.writeText(content)
    }
  }

  companion object {
    const val WHITEOUT_PREFIX = ".wh."

    fun normalizeVirtualPath(path: String): String =
      path.replace('\\', '/')
        .split('/')
        .filter { it.isNotEmpty() && it != "." && it != ".." }
        .joinToString("/")

    fun joinVirtualPath(dir: String, child: String): String =
      if (dir.isEmpty()) "/$child" else "/$dir/$child"
  }
}
