package com.example.cartridge

import android.os.Build
import android.system.Os
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import org.tukaani.xz.XZInputStream

data class AlpineReleaseInfo(
  val version: String,
  val fileName: String,
  val downloadUrl: String,
  val sha256: String?,
)

data class AlpineInstallProgress(
  val stage: String,
  val detail: String,
  val bytesDownloaded: Long = 0L,
  val totalBytes: Long = -1L,
  val extractedEntries: Int = 0,
)

data class TarExtractionStats(
  val filesExtracted: Int,
  val symlinksCreated: Int,
  val hardlinksCreated: Int,
  val directoriesCreated: Int,
)

data class AlpineInstallResult(
  val version: String,
  val stats: TarExtractionStats,
  val sha256Verified: Boolean,
  val busyboxElfSummary: String,
)

object AlpineRootfsInstaller {
  private const val BASE_RELEASES_URL =
    "https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/aarch64/"
  private const val LATEST_RELEASES_YAML_URL = "${BASE_RELEASES_URL}latest-releases.yaml"
  private const val FALLBACK_VERSION = "3.21.3"
  private const val FALLBACK_FILENAME = "alpine-minirootfs-$FALLBACK_VERSION-aarch64.tar.gz"

  fun installMiniRootfs(
    baseRootfsDir: File,
    customTarGzUrl: String? = null,
    onProgress: (AlpineInstallProgress) -> Unit = {},
  ): AlpineInstallResult {
    baseRootfsDir.mkdirs()

    onProgress(
      AlpineInstallProgress(
        stage = "metadata",
        detail = "Consultando índice oficial Alpine Linux aarch64...",
      )
    )

    val release = if (!customTarGzUrl.isNullOrBlank()) {
      AlpineReleaseInfo(
        version = "custom",
        fileName = customTarGzUrl.substringAfterLast('/').ifEmpty { "custom-rootfs.tar.gz" },
        downloadUrl = customTarGzUrl.trim(),
        sha256 = null,
      )
    } else {
      runCatching { fetchLatestMiniRootfsMetadata() }.getOrElse {
        AlpineReleaseInfo(
          version = FALLBACK_VERSION,
          fileName = FALLBACK_FILENAME,
          downloadUrl = "$BASE_RELEASES_URL$FALLBACK_FILENAME",
          sha256 = null,
        )
      }
    }

    val archiveFile = File(baseRootfsDir.parentFile ?: baseRootfsDir, release.fileName)
    var shaVerified = false

    try {
      onProgress(
        AlpineInstallProgress(
          stage = "download",
          detail = "Descargando ${release.fileName}...",
        )
      )

      val downloadedSha = downloadWithProgress(
        urlStr = release.downloadUrl,
        destFile = archiveFile,
      ) { read, total ->
        onProgress(
          AlpineInstallProgress(
            stage = "download",
            detail = "Descargando ${release.fileName}",
            bytesDownloaded = read,
            totalBytes = total,
          )
        )
      }

      if (!release.sha256.isNullOrBlank()) {
        if (!downloadedSha.equals(release.sha256, ignoreCase = true)) {
          throw IllegalStateException(
            "SHA-256 inválido para ${release.fileName}: esperado ${release.sha256}, obtenido $downloadedSha"
          )
        }
        shaVerified = true
      }

      onProgress(
        AlpineInstallProgress(
          stage = "extract",
          detail = "Extrayendo rootfs ARM64 en base-0.1.0...",
        )
      )

      val stats = archiveFile.inputStream().buffered().use { raw ->
        extractTarArchive(
          inputStream = raw,
          destRoot = baseRootfsDir,
          preserveExisting = setOf(
            "etc/kernelia-release",
            "etc/hostname",
            "etc/hosts",
            "etc/profile",
            "etc/resolv.conf",
          ),
        ) { count, path ->
          if (count % 25 == 0) {
            onProgress(
              AlpineInstallProgress(
                stage = "extract",
                detail = "Extrayendo $path",
                extractedEntries = count,
              )
            )
          }
        }
      }

      // Ensure DNS config and Kernelia metadata exist after extraction
      val etcDir = File(baseRootfsDir, "etc").apply { mkdirs() }
      val resolv = File(etcDir, "resolv.conf")
      if (!resolv.exists() || resolv.readText().isBlank()) {
        resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
      }
      val kerneliaRelease = File(etcDir, "kernelia-release")
      kerneliaRelease.writeText(
        "KERNELIA_NAME=Kernelia\n" +
          "KERNELIA_VERSION=0.1.0\n" +
          "KERNELIA_DISTRO=alpine-${release.version}\n" +
          "KERNELIA_MOTOR=cero-capas-kfs\n"
      )

      val installedVersion = File(etcDir, "alpine-release")
        .takeIf { it.isFile }
        ?.readText()
        ?.trim()
        ?.ifEmpty { release.version }
        ?: release.version

      val busyboxFile = File(baseRootfsDir, "bin/busybox")
      val elfSummary = if (busyboxFile.exists()) {
        com.example.pty.DeviceDiagnostics.readElfSummary(busyboxFile)
      } else {
        "no encontrado"
      }

      onProgress(
        AlpineInstallProgress(
          stage = "done",
          detail = "Alpine $installedVersion instalado (${stats.filesExtracted} archivos, ${stats.symlinksCreated} symlinks).",
          extractedEntries = stats.filesExtracted + stats.symlinksCreated + stats.hardlinksCreated,
        )
      )

      return AlpineInstallResult(
        version = installedVersion,
        stats = stats,
        sha256Verified = shaVerified,
        busyboxElfSummary = elfSummary,
      )
    } finally {
      runCatching { archiveFile.delete() }
    }
  }

  fun fetchLatestMiniRootfsMetadata(): AlpineReleaseInfo {
    val yaml = fetchUrlText(LATEST_RELEASES_YAML_URL)
    return parseLatestReleasesYaml(yaml)
      ?: throw IllegalStateException("No se encontró alpine-minirootfs en latest-releases.yaml")
  }

  /**
   * Parses Alpine's `latest-releases.yaml` without external YAML libraries.
   */
  fun parseLatestReleasesYaml(yamlText: String): AlpineReleaseInfo? {
    val lines = yamlText.lines()
    var inMiniRootfs = false
    var file: String? = null
    var version: String? = null
    var sha256: String? = null

    fun flushIfMatch(): AlpineReleaseInfo? {
      val f = file
      if (inMiniRootfs && f != null && f.endsWith(".tar.gz")) {
        val ver = version ?: f.removePrefix("alpine-minirootfs-").substringBefore("-aarch64")
        return AlpineReleaseInfo(
          version = ver,
          fileName = f,
          downloadUrl = "$BASE_RELEASES_URL$f",
          sha256 = sha256,
        )
      }
      return null
    }

    for (rawLine in lines) {
      val trimmed = rawLine.trim()
      if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

      if (trimmed.startsWith("-")) {
        flushIfMatch()?.let { return it }
        inMiniRootfs = false
        file = null
        version = null
        sha256 = null
        val rest = trimmed.removePrefix("-").trim()
        if (rest.isNotEmpty()) {
          val (k, v) = splitYamlKv(rest)
          when (k) {
            "flavor" -> inMiniRootfs = (v == "alpine-minirootfs")
            "file" -> file = v
            "version" -> version = v
            "sha256" -> sha256 = v
          }
        }
      } else {
        val (k, v) = splitYamlKv(trimmed)
        when (k) {
          "flavor" -> inMiniRootfs = (v == "alpine-minirootfs")
          "file" -> {
            file = v
            if (v.startsWith("alpine-minirootfs-")) inMiniRootfs = true
          }
          "version" -> version = v
          "sha256" -> sha256 = v
        }
      }
    }
    return flushIfMatch()
  }

  private fun splitYamlKv(line: String): Pair<String, String> {
    val idx = line.indexOf(':')
    if (idx <= 0) return "" to ""
    val key = line.substring(0, idx).trim()
    val value = line.substring(idx + 1).trim().trim('"', '\'')
    return key to value
  }

  private fun fetchUrlText(urlStr: String): String {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
      connectTimeout = 15_000
      readTimeout = 20_000
      instanceFollowRedirects = true
      setRequestProperty("User-Agent", "Kernelia/0.1 (Android aarch64)")
    }
    try {
      val code = conn.responseCode
      if (code !in 200..299) {
        throw IllegalStateException("HTTP $code al consultar $urlStr")
      }
      return conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    } finally {
      conn.disconnect()
    }
  }

  private fun downloadWithProgress(
    urlStr: String,
    destFile: File,
    onBytes: (Long, Long) -> Unit,
  ): String {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
      connectTimeout = 15_000
      readTimeout = 30_000
      instanceFollowRedirects = true
      setRequestProperty("User-Agent", "Kernelia/0.1 (Android aarch64)")
    }
    try {
      val code = conn.responseCode
      if (code !in 200..299) {
        throw IllegalStateException("Error HTTP $code descargando $urlStr")
      }
      val total = conn.contentLengthLong
      val digest = MessageDigest.getInstance("SHA-256")
      val buf = ByteArray(16 * 1024)
      var totalRead = 0L

      destFile.parentFile?.mkdirs()
      conn.inputStream.use { input ->
        FileOutputStream(destFile).use { output ->
          while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            digest.update(buf, 0, n)
            totalRead += n
            onBytes(totalRead, total)
          }
        }
      }
      return digest.digest().joinToString("") { "%02x".format(it) }
    } finally {
      conn.disconnect()
    }
  }

  /**
   * Pure-Kotlin POSIX USTAR / PAX `.tar.gz`, `.tar.xz`, or raw `.tar` extractor
   * with magic-byte stream auto-detection and path-traversal protection.
   */
  fun extractTarArchive(
    inputStream: InputStream,
    destRoot: File,
    preserveExisting: Set<String> = emptySet(),
    onEntry: ((Int, String) -> Unit)? = null,
  ): TarExtractionStats {
    val buffered = BufferedInputStream(inputStream, 32 * 1024)
    buffered.mark(16)
    val magic = ByteArray(6)
    val readMagic = readFullyOrEof(buffered, magic)
    buffered.reset()

    val tarStream: InputStream = when {
      readMagic >= 2 && magic[0] == 0x1F.toByte() && magic[1] == 0x8B.toByte() ->
        GZIPInputStream(buffered, 16 * 1024)
      readMagic >= 6 &&
        magic[0] == 0xFD.toByte() &&
        magic[1] == 0x37.toByte() &&
        magic[2] == 0x7A.toByte() &&
        magic[3] == 0x58.toByte() &&
        magic[4] == 0x5A.toByte() &&
        magic[5] == 0x00.toByte() ->
        XZInputStream(buffered)
      else -> buffered
    }

    return extractTarStream(
      tarStream = tarStream,
      destRoot = destRoot,
      preserveExisting = preserveExisting,
      onEntry = onEntry,
    )
  }

  /**
   * Backwards-compatible entry point for `.tar.gz` archives (also accepts `.tar.xz` / `.tar`).
   */
  fun extractTarGz(
    inputStream: InputStream,
    destRoot: File,
    preserveExisting: Set<String> = emptySet(),
    onEntry: ((Int, String) -> Unit)? = null,
  ): TarExtractionStats = extractTarArchive(
    inputStream = inputStream,
    destRoot = destRoot,
    preserveExisting = preserveExisting,
    onEntry = onEntry,
  )

  /**
   * Downloads a compressed/uncompressed rootfs tarball from [urlStr] and imports it via
   * [CartridgeArchive.importCloneFromArchive], isolating complete distros into `distro-cow`.
   */
  fun importRootfsFromUrlToClone(
    repository: CartridgeRepository,
    rawName: String,
    urlStr: String,
    stagingDir: File,
    onProgress: (AlpineInstallProgress) -> Unit = {},
  ): CartridgeImportResult {
    val cleanUrl = urlStr.trim()
    val fileName = cleanUrl.substringAfterLast('/').substringBefore('?').ifEmpty { "distro-rootfs.tar.xz" }
    val tempArchive = File(stagingDir, "dl_${System.currentTimeMillis()}_$fileName")
    try {
      onProgress(AlpineInstallProgress(stage = "download", detail = "Descargando $fileName..."))
      downloadWithProgress(urlStr = cleanUrl, destFile = tempArchive) { read, total ->
        onProgress(
          AlpineInstallProgress(
            stage = "download",
            detail = "Descargando $fileName",
            bytesDownloaded = read,
            totalBytes = total,
          )
        )
      }
      onProgress(AlpineInstallProgress(stage = "extract", detail = "Extrayendo $fileName en cartucho aislado..."))
      return tempArchive.inputStream().buffered().use { raw ->
        CartridgeArchive.importCloneFromArchive(
          repository = repository,
          rawName = rawName,
          inputStream = raw,
        )
      }
    } finally {
      runCatching { tempArchive.delete() }
    }
  }

  private data class DeferredHardlink(
    val sourceRelPath: String,
    val destFile: File,
    val mode: Int,
  )

  private fun extractTarStream(
    tarStream: InputStream,
    destRoot: File,
    preserveExisting: Set<String>,
    onEntry: ((Int, String) -> Unit)?,
  ): TarExtractionStats {
    destRoot.mkdirs()
    val canonicalRoot = destRoot.canonicalFile
    val header = ByteArray(512)
    val zeroBlock = ByteArray(512)

    var filesExtracted = 0
    var symlinksCreated = 0
    var hardlinksCreated = 0
    var dirsCreated = 0
    var entryCount = 0
    val deferredHardlinks = mutableListOf<DeferredHardlink>()

    var paxNextPath: String? = null
    var paxNextLink: String? = null
    var paxNextSize: Long? = null
    var gnuLongName: String? = null
    var gnuLongLink: String? = null

    tarStream.use { gz ->
      while (true) {
        val readHdr = readFullyOrEof(gz, header)
        if (readHdr == 0 || header.contentEquals(zeroBlock)) break
        if (readHdr < 512) break

        val rawName = readTarString(header, 0, 100)
        val prefix = readTarString(header, 345, 155)
        val combinedName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
        val mode = parseOctal(header, 100, 8)
        val size = paxNextSize ?: parseOctal(header, 124, 12)
        val typeFlag = (header[156].toInt() and 0xFF).toChar().let {
          if (it == '\u0000') '0' else it
        }
        val rawLinkName = readTarString(header, 157, 100)

        // Handle metadata pseudo-entries (PAX / GNU long names)
        if (typeFlag == 'x' || typeFlag == 'g') {
          val payload = readExactPayload(gz, size)
          skipTarPadding(gz, size)
          if (typeFlag == 'x') {
            val paxMap = parsePaxRecords(payload)
            paxNextPath = paxMap["path"]
            paxNextLink = paxMap["linkpath"]
            paxNextSize = paxMap["size"]?.toLongOrNull()
          }
          continue
        }
        if (typeFlag == 'L' || typeFlag == 'K') {
          val payload = readExactPayload(gz, size)
          skipTarPadding(gz, size)
          val text = payload.toString(StandardCharsets.UTF_8).trimEnd('\u0000', '\n')
          if (typeFlag == 'L') gnuLongName = text else gnuLongLink = text
          continue
        }

        val entryPath = normalizeArchiveRelPath(paxNextPath ?: gnuLongName ?: combinedName)
        val linkTarget = paxNextLink ?: gnuLongLink ?: rawLinkName

        paxNextPath = null
        paxNextLink = null
        paxNextSize = null
        gnuLongName = null
        gnuLongLink = null

        if (entryPath.isEmpty()) {
          skipExact(gz, size)
          skipTarPadding(gz, size)
          continue
        }

        val targetFile = File(canonicalRoot, entryPath)
        ensureExtractParentDir(canonicalRoot, entryPath)
        val parentCanonical = (targetFile.parentFile ?: canonicalRoot).canonicalFile
        if (!isInsideRoot(canonicalRoot, parentCanonical) ||
          !isInsideRoot(canonicalRoot, File(parentCanonical, targetFile.name))
        ) {
          throw SecurityException("Ruta tar inválida fuera de rootfs: $entryPath")
        }

        entryCount++
        onEntry?.invoke(entryCount, entryPath)

        when (typeFlag) {
          '5' -> {
            targetFile.mkdirs()
            applyModeBestEffort(targetFile, mode.toInt(), isDir = true)
            dirsCreated++
          }
          '0' -> {
            val shouldPreserve = entryPath in preserveExisting && targetFile.exists()
            if (shouldPreserve) {
              skipExact(gz, size)
            } else {
              // If replacing an existing symlink, delete the link first so we don't write through it
              deleteLinkOrFileIfNeeded(targetFile)
              copyExactToFile(gz, targetFile, size)
              applyModeBestEffort(targetFile, mode.toInt(), isDir = false)
              filesExtracted++
            }
            skipTarPadding(gz, size)
          }
          '2' -> {
            deleteLinkOrFileIfNeeded(targetFile)
            val resolvedSymlinkTarget = makeSafeSymlinkTarget(canonicalRoot, targetFile, linkTarget)
            if (resolvedSymlinkTarget != null && createSymlinkCompat(resolvedSymlinkTarget, targetFile)) {
              symlinksCreated++
            }
            skipExact(gz, size)
            skipTarPadding(gz, size)
          }
          '1' -> {
            val relHardTarget = normalizeArchiveRelPath(linkTarget)
            if (relHardTarget.isNotEmpty()) {
              val srcFile = File(canonicalRoot, relHardTarget)
              if (isInsideRoot(canonicalRoot, srcFile) && srcFile.exists()) {
                materializeHardlink(srcFile, targetFile, mode.toInt())
                hardlinksCreated++
              } else {
                deferredHardlinks.add(DeferredHardlink(relHardTarget, targetFile, mode.toInt()))
              }
            }
            skipExact(gz, size)
            skipTarPadding(gz, size)
          }
          else -> {
            // Device nodes / FIFOs cannot be mknod'd rootlessly; skip payload cleanly
            skipExact(gz, size)
            skipTarPadding(gz, size)
          }
        }
      }
    }

    for (pending in deferredHardlinks) {
      val srcFile = File(canonicalRoot, pending.sourceRelPath)
      if (isInsideRoot(canonicalRoot, srcFile) && srcFile.exists()) {
        materializeHardlink(srcFile, pending.destFile, pending.mode)
        hardlinksCreated++
      }
    }

    return TarExtractionStats(
      filesExtracted = filesExtracted,
      symlinksCreated = symlinksCreated,
      hardlinksCreated = hardlinksCreated,
      directoriesCreated = dirsCreated,
    )
  }

  private fun materializeHardlink(srcFile: File, destFile: File, mode: Int) {
    destFile.parentFile?.mkdirs()
    deleteLinkOrFileIfNeeded(destFile)
    if (!createHardlinkCompat(srcFile, destFile)) {
      srcFile.copyTo(destFile, overwrite = true)
      applyModeBestEffort(destFile, mode, isDir = false)
    }
  }

  /**
   * Walks parent segments from [canonicalRoot] ensuring every intermediate directory exists,
   * is owner-writable (preventing EACCES on 0555/0500 rootfs dirs), and materializes targets
   * of pre-created usr-merge symlinks (such as `bin -> usr/bin` before `usr/bin` appears).
   */
  private fun ensureExtractParentDir(canonicalRoot: File, relEntryPath: String) {
    val parts = relEntryPath.split('/')
    if (parts.size <= 1) return
    var curr = canonicalRoot
    for (i in 0 until parts.size - 1) {
      val next = File(curr, parts[i])
      val isSym = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        runCatching { Files.isSymbolicLink(next.toPath()) }.getOrDefault(false)) ||
        runCatching { Os.readlink(next.absolutePath) }.isSuccess
      if (isSym) {
        val rawLink = runCatching {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Files.readSymbolicLink(next.toPath()).toString()
          } else {
            Os.readlink(next.absolutePath)
          }
        }.getOrNull()
        if (!rawLink.isNullOrEmpty()) {
          val resolved = if (rawLink.startsWith("/")) {
            File(canonicalRoot, normalizeArchiveRelPath(rawLink)).canonicalFile
          } else {
            File(curr, rawLink).canonicalFile
          }
          if (isInsideRoot(canonicalRoot, resolved)) {
            resolved.mkdirs()
            runCatching { Os.chmod(resolved.absolutePath, 0b111_101_101) }
            curr = resolved
            continue
          }
        }
      }
      if (!next.exists()) {
        next.mkdirs()
      }
      runCatching { Os.chmod(next.absolutePath, 0b111_101_101) }
      curr = next
    }
  }

  /**
   * Converts absolute archive symlink targets like `/bin/busybox` into safe relative links
   * (`../bin/busybox`) anchored inside [canonicalRoot], so Android `Os.stat`/`kexec` resolves
   * them inside the cartridge without touching host `/`.
   */
  private fun makeSafeSymlinkTarget(
    canonicalRoot: File,
    linkLocation: File,
    rawTarget: String,
  ): String? {
    if (rawTarget.isEmpty()) return null
    val resolvedTarget = if (rawTarget.startsWith("/")) {
      val cleanAbs = normalizeArchiveRelPath(rawTarget)
      if (cleanAbs.isEmpty()) canonicalRoot else File(canonicalRoot, cleanAbs)
    } else {
      val parent = linkLocation.parentFile ?: canonicalRoot
      File(parent, rawTarget).canonicalFile
    }
    if (!isInsideRoot(canonicalRoot, resolvedTarget)) {
      return null
    }
    return if (rawTarget.startsWith("/")) {
      val linkParent = (linkLocation.parentFile ?: canonicalRoot).canonicalFile
      resolvedTarget.relativeTo(linkParent).path.ifEmpty { "." }
    } else {
      rawTarget
    }
  }

  private fun createSymlinkCompat(linkTarget: String, destFile: File): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nioOk = runCatching {
        Files.createSymbolicLink(destFile.toPath(), Paths.get(linkTarget))
      }.isSuccess
      if (nioOk) return true
    }
    return runCatching { Os.symlink(linkTarget, destFile.absolutePath) }.isSuccess
  }

  private fun createHardlinkCompat(srcFile: File, destFile: File): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nioOk = runCatching {
        Files.createLink(destFile.toPath(), srcFile.toPath())
      }.isSuccess
      if (nioOk) return true
    }
    return runCatching { Os.link(srcFile.absolutePath, destFile.absolutePath) }.isSuccess
  }

  private fun deleteLinkOrFileIfNeeded(file: File) {
    val existsNio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      runCatching { Files.isSymbolicLink(file.toPath()) || Files.exists(file.toPath()) }.getOrDefault(false)
    val existsLstat = runCatching { Os.lstat(file.absolutePath) }.isSuccess
    if (existsNio || existsLstat || file.exists()) {
      file.delete()
    }
  }

  private fun applyModeBestEffort(file: File, mode: Int, isDir: Boolean) {
    val baseMode = if (mode > 0) mode and 0b111_111_111 else if (isDir) 0b111_101_101 else 0b110_100_100
    // Without root (CAP_DAC_OVERRIDE), owner rwx on dirs and rw on files prevent extraction/copy-up lockouts
    val cleanMode = if (isDir) {
      baseMode or 0b111_000_000
    } else {
      baseMode or 0b110_000_000
    }
    runCatching { Os.chmod(file.absolutePath, cleanMode) }
    if (!isDir && (cleanMode and 0b001_000_000) != 0) {
      file.setExecutable(true, false)
    }
  }

  private fun isInsideRoot(canonicalRoot: File, candidate: File): Boolean {
    val rootPath = canonicalRoot.canonicalPath
    val candPath = candidate.canonicalPath
    return candPath == rootPath || candPath.startsWith("$rootPath/")
  }

  internal fun normalizeArchiveRelPath(raw: String): String {
    val parts = raw.replace('\\', '/')
      .split('/')
      .filter { it.isNotEmpty() && it != "." }
    val out = ArrayDeque<String>()
    for (part in parts) {
      if (part == "..") {
        if (out.isNotEmpty()) out.removeLast()
      } else {
        out.addLast(part)
      }
    }
    return out.joinToString("/")
  }

  private fun parsePaxRecords(data: ByteArray): Map<String, String> {
    val text = data.toString(StandardCharsets.UTF_8)
    val result = mutableMapOf<String, String>()
    var idx = 0
    while (idx < text.length) {
      val spaceIdx = text.indexOf(' ', idx)
      if (spaceIdx <= idx) break
      val len = text.substring(idx, spaceIdx).toIntOrNull() ?: break
      val recEnd = (idx + len).coerceAtMost(text.length)
      val body = text.substring(spaceIdx + 1, recEnd).trimEnd('\n')
      val eq = body.indexOf('=')
      if (eq > 0) {
        result[body.substring(0, eq)] = body.substring(eq + 1)
      }
      if (recEnd <= idx) break
      idx = recEnd
    }
    return result
  }

  private fun readTarString(buf: ByteArray, offset: Int, maxLen: Int): String {
    var end = offset
    val limit = (offset + maxLen).coerceAtMost(buf.size)
    while (end < limit && buf[end] != 0.toByte()) end++
    return String(buf, offset, end - offset, StandardCharsets.UTF_8)
  }

  private fun parseOctal(buf: ByteArray, offset: Int, len: Int): Long {
    var result = 0L
    val limit = (offset + len).coerceAtMost(buf.size)
    for (i in offset until limit) {
      val b = buf[i].toInt() and 0xFF
      if (b == 0 || b == ' '.code) {
        if (result > 0L) break
        continue
      }
      if (b in '0'.code..'7'.code) {
        result = (result shl 3) + (b - '0'.code)
      }
    }
    return result
  }

  private fun readFullyOrEof(input: InputStream, dest: ByteArray): Int {
    var off = 0
    while (off < dest.size) {
      val n = input.read(dest, off, dest.size - off)
      if (n <= 0) break
      off += n
    }
    return off
  }

  private fun readExactPayload(input: InputStream, size: Long): ByteArray {
    val out = ByteArrayOutputStream(size.toInt().coerceAtLeast(0))
    val buf = ByteArray(4096)
    var remaining = size
    while (remaining > 0) {
      val toRead = minOf(remaining, buf.size.toLong()).toInt()
      val n = input.read(buf, 0, toRead)
      if (n <= 0) break
      out.write(buf, 0, n)
      remaining -= n
    }
    return out.toByteArray()
  }

  private fun copyExactToFile(input: InputStream, file: File, size: Long) {
    val buf = ByteArray(8192)
    var remaining = size
    FileOutputStream(file).use { out ->
      while (remaining > 0) {
        val toRead = minOf(remaining, buf.size.toLong()).toInt()
        val n = input.read(buf, 0, toRead)
        if (n <= 0) break
        out.write(buf, 0, n)
        remaining -= n
      }
    }
  }

  private fun skipExact(input: InputStream, size: Long) {
    if (size <= 0L) return
    val buf = ByteArray(4096)
    var remaining = size
    while (remaining > 0) {
      val toRead = minOf(remaining, buf.size.toLong()).toInt()
      val n = input.read(buf, 0, toRead)
      if (n <= 0) break
      remaining -= n
    }
  }

  private fun skipTarPadding(input: InputStream, size: Long) {
    val rem = (size % 512L).toInt()
    if (rem != 0) {
      skipExact(input, (512 - rem).toLong())
    }
  }
}
