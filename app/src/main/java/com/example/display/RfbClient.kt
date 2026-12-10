package com.example.display

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin RFB 3.8 (VNC) binary protocol client targeting Xvnc / TigerVNC / x11vnc / wayvnc
 * inside Kernelia cartridges. Decodes Raw, CopyRect, and DesktopSize directly into ARGB_8888 IntArrays.
 */
class RfbClient(
  private val onFramebufferUpdate: (width: Int, height: Int, pixels: IntArray, bytesDelta: Long) -> Unit,
  private val onServerClipboard: (String) -> Unit = {},
  private val onDisconnected: (reason: String?) -> Unit = {},
) {
  companion object {
    const val ENC_RAW = 0
    const val ENC_COPY_RECT = 1
    const val ENC_DESKTOP_SIZE = -223

    const val SEC_INVALID = 0
    const val SEC_NONE = 1
    const val SEC_VNC_AUTH = 2

    fun reverseKeyBits(password: String): ByteArray {
      val raw = password.toByteArray(StandardCharsets.ISO_8859_1)
      val key = ByteArray(8)
      for (i in 0 until minOf(8, raw.size)) {
        val b = raw[i].toInt() and 0xFF
        var rev = 0
        for (bit in 0 until 8) {
          if ((b and (1 shl bit)) != 0) {
            rev = rev or (1 shl (7 - bit))
          }
        }
        key[i] = rev.toByte()
      }
      return key
    }

    fun encryptVncChallenge(challenge16: ByteArray, password: String): ByteArray {
      val keySpec = SecretKeySpec(reverseKeyBits(password), "DES")
      val cipher = Cipher.getInstance("DES/ECB/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, keySpec)
      return cipher.doFinal(challenge16)
    }
  }

  data class SessionInfo(
    val desktopName: String,
    val width: Int,
    val height: Int,
  )

  private var socket: Socket? = null
  private var input: DataInputStream? = null
  private var output: DataOutputStream? = null
  private val writeLock = Any()

  @Volatile
  private var closed = false

  @Volatile
  var fbWidth: Int = 0
    private set

  @Volatile
  var fbHeight: Int = 0
    private set

  private var framebuffer: IntArray = IntArray(0)

  fun connect(
    host: String,
    port: Int,
    password: String = "",
    connectTimeoutMs: Int = 4000,
  ): SessionInfo {
    close()
    closed = false

    val sock = Socket()
    sock.tcpNoDelay = true
    sock.soTimeout = connectTimeoutMs
    sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
    sock.soTimeout = 0

    val inStream = DataInputStream(BufferedInputStream(sock.getInputStream(), 65536))
    val outStream = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 16384))
    socket = sock
    input = inStream
    output = outStream

    // 1. ProtocolVersion handshake
    val verBuf = ByteArray(12)
    inStream.readFully(verBuf)
    val serverVer = String(verBuf, StandardCharsets.US_ASCII)
    require(serverVer.startsWith("RFB ")) { "Respuesta no válida del servidor VNC: $serverVer" }
    val minor = serverVer.substring(8, 11).toIntOrNull() ?: 8
    val clientVer = if (minor <= 3) "RFB 003.003\n" else "RFB 003.008\n"
    outStream.write(clientVer.toByteArray(StandardCharsets.US_ASCII))
    outStream.flush()

    // 2. Security negotiation
    if (minor <= 3) {
      val secType = inStream.readInt()
      performSecurityHandshake(inStream, outStream, secType, password, checkResultForNone = false)
    } else {
      val numTypes = inStream.readUnsignedByte()
      if (numTypes == 0) {
        val reason = readVncString(inStream)
        error(reason.ifBlank { "El servidor rechazó la conexión RFB" })
      }
      val types = ByteArray(numTypes)
      inStream.readFully(types)
      val typeList = types.map { it.toInt() and 0xFF }
      val chosen = when {
        SEC_NONE in typeList -> SEC_NONE
        SEC_VNC_AUTH in typeList -> SEC_VNC_AUTH
        else -> error("Tipos de autenticación RFB no soportados: $typeList")
      }
      outStream.writeByte(chosen)
      outStream.flush()
      performSecurityHandshake(inStream, outStream, chosen, password, checkResultForNone = minor >= 8)
    }

    // 3. ClientInit (shared flag = 1)
    outStream.writeByte(1)
    outStream.flush()

    // 4. ServerInit
    val initW = inStream.readUnsignedShort().coerceIn(1, 4096)
    val initH = inStream.readUnsignedShort().coerceIn(1, 4096)
    val pixelFmt = ByteArray(16)
    inStream.readFully(pixelFmt) // Replaced immediately via SetPixelFormat
    val desktopName = readVncString(inStream)

    fbWidth = initW
    fbHeight = initH
    framebuffer = IntArray(initW * initH) { 0xFF000000.toInt() }

    // 5. SetPixelFormat: 32bpp TrueColor little-endian ARGB (B, G, R, X in wire stream)
    sendSetPixelFormat(outStream)

    // 6. SetEncodings: Raw + CopyRect + DesktopSize
    sendSetEncodings(outStream, intArrayOf(ENC_RAW, ENC_COPY_RECT, ENC_DESKTOP_SIZE))

    // Initial full framebuffer request
    sendFramebufferUpdateRequest(incremental = false, x = 0, y = 0, width = fbWidth, height = fbHeight)

    return SessionInfo(
      desktopName = desktopName.ifBlank { "$host:$port" },
      width = fbWidth,
      height = fbHeight,
    )
  }

  private fun performSecurityHandshake(
    inStream: DataInputStream,
    outStream: DataOutputStream,
    secType: Int,
    password: String,
    checkResultForNone: Boolean,
  ) {
    when (secType) {
      SEC_INVALID -> {
        val reason = runCatching { readVncString(inStream) }.getOrDefault("Conexión rechazada")
        error(reason)
      }
      SEC_NONE -> {
        if (checkResultForNone) {
          val result = inStream.readInt()
          if (result != 0) {
            val reason = runCatching { readVncString(inStream) }.getOrDefault("Autenticación fallida")
            error(reason)
          }
        }
      }
      SEC_VNC_AUTH -> {
        val challenge = ByteArray(16)
        inStream.readFully(challenge)
        val response = encryptVncChallenge(challenge, password)
        outStream.write(response)
        outStream.flush()
        val result = inStream.readInt()
        if (result != 0) {
          val reason = runCatching { readVncString(inStream) }.getOrDefault("Contraseña VNC incorrecta")
          error(reason)
        }
      }
      else -> error("Esquema de seguridad RFB no soportado: $secType")
    }
  }

  private fun readVncString(inStream: DataInputStream): String {
    val len = inStream.readInt().coerceIn(0, 8192)
    if (len == 0) return ""
    val bytes = ByteArray(len)
    inStream.readFully(bytes)
    return String(bytes, StandardCharsets.UTF_8)
  }

  private fun sendSetPixelFormat(out: DataOutputStream) {
    synchronized(writeLock) {
      out.writeByte(0) // message-type = SetPixelFormat
      out.writeByte(0); out.writeByte(0); out.writeByte(0) // padding
      out.writeByte(32) // bits-per-pixel
      out.writeByte(24) // depth
      out.writeByte(0)  // big-endian-flag = 0 (little-endian)
      out.writeByte(1)  // true-colour-flag = 1
      out.writeShort(255) // red-max
      out.writeShort(255) // green-max
      out.writeShort(255) // blue-max
      out.writeByte(16) // red-shift
      out.writeByte(8)  // green-shift
      out.writeByte(0)  // blue-shift
      out.writeByte(0); out.writeByte(0); out.writeByte(0) // padding
      out.flush()
    }
  }

  private fun sendSetEncodings(out: DataOutputStream, encodings: IntArray) {
    synchronized(writeLock) {
      out.writeByte(2) // message-type = SetEncodings
      out.writeByte(0) // padding
      out.writeShort(encodings.size)
      for (enc in encodings) {
        out.writeInt(enc)
      }
      out.flush()
    }
  }

  fun sendFramebufferUpdateRequest(
    incremental: Boolean,
    x: Int = 0,
    y: Int = 0,
    width: Int = fbWidth,
    height: Int = fbHeight,
  ) {
    val out = output ?: return
    if (closed) return
    synchronized(writeLock) {
      out.writeByte(3) // FramebufferUpdateRequest
      out.writeByte(if (incremental) 1 else 0)
      out.writeShort(x)
      out.writeShort(y)
      out.writeShort(width)
      out.writeShort(height)
      out.flush()
    }
  }

  fun sendPointerEvent(buttonMask: Int, x: Int, y: Int) {
    val out = output ?: return
    if (closed || fbWidth <= 0 || fbHeight <= 0) return
    val clampedX = x.coerceIn(0, fbWidth - 1)
    val clampedY = y.coerceIn(0, fbHeight - 1)
    synchronized(writeLock) {
      out.writeByte(5) // PointerEvent
      out.writeByte(buttonMask and 0xFF)
      out.writeShort(clampedX)
      out.writeShort(clampedY)
      out.flush()
    }
  }

  fun sendKeyEvent(down: Boolean, keySym: Int) {
    val out = output ?: return
    if (closed) return
    synchronized(writeLock) {
      out.writeByte(4) // KeyEvent
      out.writeByte(if (down) 1 else 0)
      out.writeShort(0) // padding
      out.writeInt(keySym)
      out.flush()
    }
  }

  fun runReadLoop() {
    val inStream = input ?: return
    var disconnectReason: String? = null
    try {
      while (!closed) {
        val msgType = inStream.readUnsignedByte()
        when (msgType) {
          0 -> { // FramebufferUpdate
            inStream.readUnsignedByte() // padding
            val numRects = inStream.readUnsignedShort()
            var bytesDelta = 4L
            for (r in 0 until numRects) {
              val rx = inStream.readUnsignedShort()
              val ry = inStream.readUnsignedShort()
              val rw = inStream.readUnsignedShort()
              val rh = inStream.readUnsignedShort()
              val enc = inStream.readInt()
              bytesDelta += 12L
              when (enc) {
                ENC_RAW -> {
                  val expectedBytes = rw * rh * 4
                  val raw = ByteArray(expectedBytes)
                  inStream.readFully(raw)
                  bytesDelta += expectedBytes
                  applyRawRect(rx, ry, rw, rh, raw)
                }
                ENC_COPY_RECT -> {
                  val srcX = inStream.readUnsignedShort()
                  val srcY = inStream.readUnsignedShort()
                  bytesDelta += 4L
                  applyCopyRect(srcX, srcY, rx, ry, rw, rh)
                }
                ENC_DESKTOP_SIZE -> {
                  if (rw in 1..4096 && rh in 1..4096) {
                    fbWidth = rw
                    fbHeight = rh
                    framebuffer = IntArray(rw * rh) { 0xFF000000.toInt() }
                  }
                }
                else -> error("Codificación RFB inesperada: $enc")
              }
            }
            if (fbWidth > 0 && fbHeight > 0) {
              onFramebufferUpdate(fbWidth, fbHeight, framebuffer.copyOf(), bytesDelta)
            }
            sendFramebufferUpdateRequest(incremental = true)
          }
          1 -> { // SetColourMapEntries
            inStream.readUnsignedByte() // padding
            inStream.readUnsignedShort() // first-colour
            val count = inStream.readUnsignedShort()
            inStream.readFully(ByteArray(count * 6))
          }
          2 -> { /* Bell */ }
          3 -> { // ServerCutText
            inStream.readUnsignedByte(); inStream.readUnsignedShort() // 3 bytes padding
            val text = readVncString(inStream)
            if (text.isNotEmpty()) onServerClipboard(text)
          }
          else -> error("Mensaje RFB desconocido: $msgType")
        }
      }
    } catch (t: Throwable) {
      if (!closed) {
        disconnectReason = t.message ?: "Conexión cerrada"
      }
    } finally {
      close()
      onDisconnected(disconnectReason)
    }
  }

  private fun applyRawRect(x: Int, y: Int, w: Int, h: Int, raw: ByteArray) {
    if (fbWidth <= 0 || fbHeight <= 0 || w <= 0 || h <= 0) return
    var srcIdx = 0
    for (row in 0 until h) {
      val dstY = y + row
      if (dstY !in 0 until fbHeight) {
        srcIdx += w * 4
        continue
      }
      val rowOffset = dstY * fbWidth
      for (col in 0 until w) {
        val dstX = x + col
        if (dstX in 0 until fbWidth) {
          val b = raw[srcIdx].toInt() and 0xFF
          val g = raw[srcIdx + 1].toInt() and 0xFF
          val r = raw[srcIdx + 2].toInt() and 0xFF
          framebuffer[rowOffset + dstX] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        srcIdx += 4
      }
    }
  }

  private fun applyCopyRect(srcX: Int, srcY: Int, dstX: Int, dstY: Int, w: Int, h: Int) {
    if (fbWidth <= 0 || fbHeight <= 0 || w <= 0 || h <= 0) return
    val rowRange = if (dstY > srcY) (h - 1) downTo 0 else 0 until h
    for (row in rowRange) {
      val sy = srcY + row
      val dy = dstY + row
      if (sy !in 0 until fbHeight || dy !in 0 until fbHeight) continue
      val srcOff = sy * fbWidth + srcX
      val dstOff = dy * fbWidth + dstX
      val copyLen = minOf(w, fbWidth - srcX, fbWidth - dstX)
      if (copyLen > 0 && srcOff >= 0 && dstOff >= 0) {
        System.arraycopy(framebuffer, srcOff, framebuffer, dstOff, copyLen)
      }
    }
  }

  fun close() {
    closed = true
    runCatching { socket?.close() }
    socket = null
    input = null
    output = null
  }
}
