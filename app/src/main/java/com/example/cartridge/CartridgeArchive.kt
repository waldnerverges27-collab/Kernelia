package com.example.cartridge

import android.os.Build
import android.system.Os
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

data class CartridgeArchiveStats(
  val filesWritten: Int,
  val directoriesWritten: Int,
  val symlinksWritten: Int,
)

data class CartridgeImportResult(
  val cartridge: CartridgeInfo,
  val stats: TarExtractionStats,
)

/**
 * Pure-Kotlin USTAR/PAX `.tar.gz` exporter and importer for Kernelia cartridges.
 * Preserves regular files, execute bits, directories, symlinks, and COW `.wh.*` whiteouts.
 */
object CartridgeArchive {

  fun exportLayerTarGz(
    sourceRoot: File,
    outputStream: OutputStream,
    onProgress: ((Int, String) -> Unit)? = null,
  ): CartridgeArchiveStats {
    var filesWritten = 0
    var dirsWritten = 0
    var symlinksWritten = 0
    var entryCount = 0

    GZIPOutputStream(BufferedOutputStream(outputStream, 16 * 1024)).use { gz ->
      if (sourceRoot.exists() && sourceRoot.isDirectory) {
        val stack = ArrayDeque<File>()
        stack.addLast(sourceRoot)
        while (stack.isNotEmpty()) {
          val dir = stack.removeLast()
          val children = dir.listFiles()?.sortedBy { it.name } ?: continue
          for (child in children) {
            val rel = child.relativeTo(sourceRoot).invariantSeparatorsPath
            if (rel.isEmpty() || rel.startsWith("proc/.kexec_")) continue
            val symTarget = readSymlinkTarget(child)
            if (symTarget != null) {
              writePaxIfNeeded(gz, rel, symTarget)
              writeTarHeader(
                out = gz,
                name = rel,
                mode = 0b111_111_111,
                size = 0L,
                mtimeSec = (child.lastModified() / 1000L).coerceAtLeast(0L),
                typeFlag = '2',
                linkName = symTarget,
              )
              symlinksWritten++
              entryCount++
              onProgress?.invoke(entryCount, rel)
            } else if (child.isDirectory) {
              val dirName = if (rel.endsWith("/")) rel else "$rel/"
              writePaxIfNeeded(gz, dirName, null)
              writeTarHeader(
                out = gz,
                name = dirName,
                mode = 0b111_101_101,
                size = 0L,
                mtimeSec = (child.lastModified() / 1000L).coerceAtLeast(0L),
                typeFlag = '5',
                linkName = "",
              )
              dirsWritten++
              entryCount++
              onProgress?.invoke(entryCount, dirName)
              stack.addLast(child)
            } else if (child.isFile) {
              val size = child.length().coerceAtLeast(0L)
              val mode = if (child.canExecute()) 0b111_101_101 else 0b110_100_100
              writePaxIfNeeded(gz, rel, null)
              writeTarHeader(
                out = gz,
                name = rel,
                mode = mode,
                size = size,
                mtimeSec = (child.lastModified() / 1000L).coerceAtLeast(0L),
                typeFlag = '0',
                linkName = "",
              )
              copyFileToTar(child, gz, size)
              filesWritten++
              entryCount++
              onProgress?.invoke(entryCount, rel)
            }
          }
        }
      }
      // Standard TAR end-of-archive: two 512-byte zero blocks
      gz.write(ByteArray(1024))
      gz.flush()
    }

    return CartridgeArchiveStats(
      filesWritten = filesWritten,
      directoriesWritten = dirsWritten,
      symlinksWritten = symlinksWritten,
    )
  }

  fun importCloneFromArchive(
    repository: CartridgeRepository,
    rawName: String,
    inputStream: InputStream,
  ): CartridgeImportResult {
    val cleanName = rawName.trim().ifEmpty { "importado" }
    val created = repository.cloneBase(cleanName)
    val upperDir = File(created.upperPath ?: created.rootPath)
    return try {
      val stats = AlpineRootfsInstaller.extractTarArchive(
        inputStream = inputStream,
        destRoot = upperDir,
      )
      repository.promoteUpperToStandaloneDistroRootfs(created)
      val refreshed = repository.listCartridges().firstOrNull { it.id == created.id } ?: created
      CartridgeImportResult(cartridge = refreshed, stats = stats)
    } catch (t: Throwable) {
      repository.deleteClone(created)
      throw t
    }
  }

  fun importCloneFromTarGz(
    repository: CartridgeRepository,
    rawName: String,
    inputStream: InputStream,
  ): CartridgeImportResult = importCloneFromArchive(
    repository = repository,
    rawName = rawName,
    inputStream = inputStream,
  )

  private fun readSymlinkTarget(file: File): String? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val isSym = runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
      if (!isSym) return null
      return runCatching { Files.readSymbolicLink(file.toPath()).toString() }.getOrNull()
    }
    return runCatching { Os.readlink(file.absolutePath) }.getOrNull()
  }

  private fun writePaxIfNeeded(out: OutputStream, path: String, linkTarget: String?) {
    val pathBytes = path.toByteArray(StandardCharsets.UTF_8)
    val linkBytes = linkTarget?.toByteArray(StandardCharsets.UTF_8)
    if (pathBytes.size <= 100 && (linkBytes == null || linkBytes.size <= 100)) return

    val paxBody = ByteArrayOutputStream()
    if (pathBytes.size > 100) paxBody.write(buildPaxRecord("path", path))
    if (linkBytes != null && linkBytes.size > 100) paxBody.write(buildPaxRecord("linkpath", linkTarget))
    val payload = paxBody.toByteArray()
    if (payload.isEmpty()) return

    val paxHeaderName = "PaxHeaders.0/${path.substringAfterLast('/').take(60)}"
    writeTarHeader(
      out = out,
      name = paxHeaderName,
      mode = 0b110_100_100,
      size = payload.size.toLong(),
      mtimeSec = 0L,
      typeFlag = 'x',
      linkName = "",
    )
    out.write(payload)
    val pad = (512 - (payload.size % 512)) % 512
    if (pad > 0) out.write(ByteArray(pad))
  }

  private fun buildPaxRecord(key: String, value: String): ByteArray {
    val content = " $key=$value\n"
    val contentBytes = content.toByteArray(StandardCharsets.UTF_8).size
    var totalLen = contentBytes + contentBytes.toString().length
    while (totalLen != contentBytes + totalLen.toString().length) {
      totalLen = contentBytes + totalLen.toString().length
    }
    return "$totalLen$content".toByteArray(StandardCharsets.UTF_8)
  }

  private fun writeTarHeader(
    out: OutputStream,
    name: String,
    mode: Int,
    size: Long,
    mtimeSec: Long,
    typeFlag: Char,
    linkName: String,
  ) {
    val h = ByteArray(512)
    putTarString(h, 0, 100, name)
    putTarString(h, 100, 8, String.format("%07o\u0000", mode and 0xFFF))
    putTarString(h, 108, 8, "0000000\u0000")
    putTarString(h, 116, 8, "0000000\u0000")
    putTarString(h, 124, 12, String.format("%011o\u0000", size.coerceAtLeast(0L)))
    putTarString(h, 136, 12, String.format("%011o\u0000", mtimeSec.coerceAtLeast(0L)))
    for (i in 148 until 156) h[i] = ' '.code.toByte()
    h[156] = typeFlag.code.toByte()
    putTarString(h, 157, 100, linkName)
    putTarString(h, 257, 8, "ustar\u000000")
    putTarString(h, 265, 32, "root")
    putTarString(h, 297, 32, "root")
    val csum = h.sumOf { it.toInt() and 0xFF }
    putTarString(h, 148, 8, String.format("%06o\u0000 ", csum))
    out.write(h)
  }

  private fun putTarString(buf: ByteArray, offset: Int, maxLen: Int, value: String) {
    val bytes = value.toByteArray(StandardCharsets.UTF_8)
    val count = minOf(bytes.size, maxLen)
    System.arraycopy(bytes, 0, buf, offset, count)
  }

  private fun copyFileToTar(file: File, out: OutputStream, expectedSize: Long) {
    val buf = ByteArray(16 * 1024)
    var remaining = expectedSize
    FileInputStream(file).use { input ->
      while (remaining > 0L) {
        val toRead = minOf(remaining, buf.size.toLong()).toInt()
        val n = input.read(buf, 0, toRead)
        if (n <= 0) break
        out.write(buf, 0, n)
        remaining -= n
      }
    }
    while (remaining > 0L) {
      val padBytes = minOf(remaining, buf.size.toLong()).toInt()
      buf.fill(0, 0, padBytes)
      out.write(buf, 0, padBytes)
      remaining -= padBytes
    }
    val rem = (expectedSize % 512L).toInt()
    if (rem != 0) {
      out.write(ByteArray(512 - rem))
    }
  }
}
