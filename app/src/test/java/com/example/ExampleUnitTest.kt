package com.example

import com.example.cartridge.CowChangeEntry
import com.example.cartridge.PackageEcosystem
import com.example.terminal.TerminalXRaySnapshot
import com.example.terminal.computeCommandCowDelta
import com.example.terminal.snapshotCowFingerprints
import com.example.terminal.stripAnsiForCapsule
import com.example.ui.screens.buildCartridgeCommandRecipes
import org.junit.Assert.*
import org.junit.Test

/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
class ExampleUnitTest {
  @Test
  fun addition_isCorrect() {
    assertEquals(4, 2 + 2)
  }

  @Test
  fun commandPaletteRecipes_adaptToPackageEcosystem() {
    val apkRecipes = buildCartridgeCommandRecipes(cartridge = null, ecosystem = PackageEcosystem.APK)
    val aptRecipes = buildCartridgeCommandRecipes(cartridge = null, ecosystem = PackageEcosystem.APT)
    val pacmanRecipes = buildCartridgeCommandRecipes(cartridge = null, ecosystem = PackageEcosystem.PACMAN)

    assertTrue(apkRecipes.any { it.command == "apk search " })
    assertTrue(aptRecipes.any { it.command == "apt-cache search " })
    assertTrue(pacmanRecipes.any { it.command == "pacman -Ss " })
    assertTrue(apkRecipes.any { it.id == "vfs_mounts" && it.command.contains("/proc/mounts") })
  }

  @Test
  fun xraySnapshot_parsesCAtomicJsonAndRejectsInvalidPayloads() {
    val json = """
      {"syscalls":142,"seccomp":7,"vfs":58,"execs":4,"procs":2,"lastNr":56,"alive":1,"exe":"/bin/busybox\"sh"}
    """.trimIndent()
    val parsed = TerminalXRaySnapshot.fromJson(json)
    assertNotNull(parsed)
    assertEquals(142L, parsed!!.syscalls)
    assertEquals(7L, parsed.seccompEmulated)
    assertEquals(58L, parsed.vfsOps)
    assertEquals(4L, parsed.execChains)
    assertEquals(2, parsed.activeProcs)
    assertEquals(56L, parsed.lastSyscallNr)
    assertTrue(parsed.supervisorAlive)
    assertEquals("/bin/busybox\"sh", parsed.virtualExe)

    assertNull(TerminalXRaySnapshot.fromJson("not json"))
    assertNull(TerminalXRaySnapshot.fromJson(""))
  }

  @Test
  fun computeCommandCowDelta_classifiesAddedModifiedAndWhiteouts() {
    val beforeEntries = listOf(
      CowChangeEntry(virtualPath = "/etc/hosts", isDirectory = false, isWhiteout = false, sizeBytes = 40L, shadowsLower = true),
      CowChangeEntry(virtualPath = "/root/untouched.txt", isDirectory = false, isWhiteout = false, sizeBytes = 12L, shadowsLower = false),
    )
    val before = snapshotCowFingerprints(beforeEntries)

    val afterEntries = beforeEntries.map {
      if (it.virtualPath == "/etc/hosts") it.copy(sizeBytes = 64L) else it
    } + listOf(
      CowChangeEntry(virtualPath = "/root/nuevo.sh", isDirectory = false, isWhiteout = false, sizeBytes = 35L, shadowsLower = false),
      CowChangeEntry(virtualPath = "/etc/motd", isDirectory = false, isWhiteout = true, sizeBytes = 0L, shadowsLower = true),
    )

    val delta = computeCommandCowDelta(before, afterEntries)
    assertEquals(listOf("/root/nuevo.sh"), delta.added)
    assertEquals(listOf("/etc/hosts"), delta.modified)
    assertEquals(listOf("/etc/motd"), delta.deleted)
    assertEquals(3, delta.totalChanges)
  }

  @Test
  fun stripAnsiForCapsule_removesCsiAndOscSequencesCleanly() {
    val dirty = "\u001B]0;title\u0007\u001B[1;32mOK\u001B[0m línea 1\r\nlínea 2"
    assertEquals("OK línea 1\nlínea 2", stripAnsiForCapsule(dirty))
  }

  @Test
  fun computeTerminalPaneDiff_detectsIdenticalAndDivergentLines() {
    val same = com.example.terminal.computeTerminalPaneDiff(
      primaryPlainText = "Linux aarch64\n/root\n\n",
      secondaryPlainText = "Linux aarch64\n/root",
    )
    assertTrue(same.isIdentical)
    assertNull(same.firstDiffLineNumber)
    assertEquals(2, same.primaryNonBlankLines)

    val diff = com.example.terminal.computeTerminalPaneDiff(
      primaryPlainText = "kernelia:/# cat /etc/os-release\nNAME=\"Alpine Linux\"",
      secondaryPlainText = "kernelia:/# cat /etc/os-release\nNAME=\"Debian GNU/Linux\"",
    )
    assertFalse(diff.isIdentical)
    assertEquals(2, diff.firstDiffLineNumber)
    assertTrue(diff.primarySample.contains("Alpine"))
    assertTrue(diff.secondarySample.contains("Debian"))
  }

  @Test
  fun displayBootstrapPlans_andKeySyms_adaptToEcosystem() {
    val apk = com.example.display.buildDisplayBootstrapPlan(PackageEcosystem.APK)
    val apt = com.example.display.buildDisplayBootstrapPlan(PackageEcosystem.APT)
    val pacman = com.example.display.buildDisplayBootstrapPlan(PackageEcosystem.PACMAN)

    assertTrue(apk.installCommand.contains("apk add") && apk.installCommand.contains("tigervnc"))
    assertTrue(apk.installCommand.contains("apk fix --no-cache"))
    assertTrue(apt.installCommand.contains("tigervnc-standalone-server"))
    assertTrue(pacman.installCommand.contains("pacman -Sy"))

    assertEquals(com.example.display.RfbKeySyms.XK_RETURN, com.example.display.RfbKeySyms.charToKeySym('\n'))
    assertEquals(com.example.display.RfbKeySyms.XK_TAB, com.example.display.RfbKeySyms.charToKeySym('\t'))
    assertEquals('A'.code, com.example.display.RfbKeySyms.charToKeySym('A'))
    assertEquals(0x010020AC, com.example.display.RfbKeySyms.charToKeySym('€'))
  }

  @Test
  fun rfbClient_desBitReversalAndVncAuthEncryption() {
    val key = com.example.display.RfbClient.reverseKeyBits("secret")
    assertEquals(8, key.size)
    // 's' = 0x73 (0111_0011) bit-reversed -> 1100_1110 = 0xCE
    assertEquals(0xCE.toByte(), key[0])
    assertEquals(0.toByte(), key[6])
    assertEquals(0.toByte(), key[7])

    val challenge = ByteArray(16) { it.toByte() }
    val enc1 = com.example.display.RfbClient.encryptVncChallenge(challenge, "secret12")
    val enc2 = com.example.display.RfbClient.encryptVncChallenge(challenge, "secret12_ignored_tail")
    assertEquals(16, enc1.size)
    assertTrue(enc1.contentEquals(enc2))
    assertFalse(enc1.contentEquals(challenge))
  }

  @Test
  fun rfbClient_handshakeDecodesRawCopyRectDesktopResizeAndSendsInput() {
    val updates = java.util.concurrent.CopyOnWriteArrayList<Triple<Int, Int, IntArray>>()
    val clipboard = java.util.concurrent.CopyOnWriteArrayList<String>()
    val serverReady = java.util.concurrent.CountDownLatch(1)
    val inputReceived = java.util.concurrent.CountDownLatch(2)
    var pointerMsg: ByteArray? = null
    var keyMsg: ByteArray? = null

    val serverSocket = java.net.ServerSocket(0)
    val port = serverSocket.localPort
    val serverThread = Thread {
      serverReady.countDown()
      serverSocket.accept().use { sock ->
        val inS = java.io.DataInputStream(sock.getInputStream())
        val outS = java.io.DataOutputStream(sock.getOutputStream())
        // 1. Server ProtocolVersion
        outS.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
        outS.flush()
        val clientVer = ByteArray(12)
        inS.readFully(clientVer)
        assertEquals("RFB 003.008\n", String(clientVer, Charsets.US_ASCII))

        // 2. Security types (SEC_NONE) + SecurityResult OK
        outS.writeByte(1)
        outS.writeByte(com.example.display.RfbClient.SEC_NONE)
        outS.flush()
        assertEquals(com.example.display.RfbClient.SEC_NONE, inS.readUnsignedByte())
        outS.writeInt(0)
        outS.flush()

        // 3. ClientInit + ServerInit (4x4 "KerneliaX11")
        assertEquals(1, inS.readUnsignedByte())
        outS.writeShort(4)
        outS.writeShort(4)
        outS.write(ByteArray(16))
        val name = "KerneliaX11".toByteArray(Charsets.UTF_8)
        outS.writeInt(name.size)
        outS.write(name)
        outS.flush()

        // Read SetPixelFormat(20B), SetEncodings(16B), FramebufferUpdateRequest(10B)
        assertEquals(0, inS.readUnsignedByte())
        inS.readFully(ByteArray(19))
        assertEquals(2, inS.readUnsignedByte())
        inS.readFully(ByteArray(15))
        assertEquals(3, inS.readUnsignedByte())
        inS.readFully(ByteArray(9))

        // 4. Send FramebufferUpdate: Raw 1x1 at (0,0) = RGB(0x11,0x22,0x33) + CopyRect (0,0)->(1,1) 1x1
        outS.writeByte(0)
        outS.writeByte(0)
        outS.writeShort(2)
        // Rect 1: Raw 1x1 at (0,0)
        outS.writeShort(0); outS.writeShort(0); outS.writeShort(1); outS.writeShort(1)
        outS.writeInt(com.example.display.RfbClient.ENC_RAW)
        outS.writeByte(0x33); outS.writeByte(0x22); outS.writeByte(0x11); outS.writeByte(0x00)
        // Rect 2: CopyRect 1x1 from (0,0) to (1,1)
        outS.writeShort(1); outS.writeShort(1); outS.writeShort(1); outS.writeShort(1)
        outS.writeInt(com.example.display.RfbClient.ENC_COPY_RECT)
        outS.writeShort(0); outS.writeShort(0)
        outS.flush()

        // 5. Send ServerCutText("clip_x11") and DesktopSize resize to 6x5
        outS.writeByte(3)
        outS.writeByte(0); outS.writeShort(0)
        val clipBytes = "clip_x11".toByteArray(Charsets.UTF_8)
        outS.writeInt(clipBytes.size)
        outS.write(clipBytes)

        outS.writeByte(0)
        outS.writeByte(0)
        outS.writeShort(1)
        outS.writeShort(0); outS.writeShort(0); outS.writeShort(6); outS.writeShort(5)
        outS.writeInt(com.example.display.RfbClient.ENC_DESKTOP_SIZE)
        outS.flush()

        while (inputReceived.count > 0) {
          val msg = inS.readUnsignedByte()
          when (msg) {
            3 -> inS.readFully(ByteArray(9))
            5 -> {
              val buf = ByteArray(5)
              inS.readFully(buf)
              pointerMsg = buf
              inputReceived.countDown()
            }
            4 -> {
              val buf = ByteArray(7)
              inS.readFully(buf)
              keyMsg = buf
              inputReceived.countDown()
            }
          }
        }
      }
    }
    serverThread.start()
    serverReady.await()

    val client = com.example.display.RfbClient(
      onFramebufferUpdate = { w, h, px, _ -> updates.add(Triple(w, h, px)) },
      onServerClipboard = { clipboard.add(it) },
    )
    val info = client.connect("127.0.0.1", port)
    assertEquals("KerneliaX11", info.desktopName)
    assertEquals(4, info.width)
    assertEquals(4, info.height)

    val reader = Thread { client.runReadLoop() }
    reader.start()

    val deadline = System.currentTimeMillis() + 3000
    while ((updates.size < 2 || clipboard.isEmpty()) && System.currentTimeMillis() < deadline) {
      Thread.sleep(15)
    }
    assertTrue("Expected >= 2 framebuffer updates (initial + DesktopSize)", updates.size >= 2)
    val (w, h, px) = updates.first()
    assertEquals(4, w)
    assertEquals(4, h)
    assertEquals(0xFF112233.toInt(), px[0]) // (0,0)
    assertEquals(0xFF112233.toInt(), px[1 * 4 + 1]) // CopyRect at (1,1)

    assertEquals(listOf("clip_x11"), clipboard)
    assertEquals(6, updates[1].first)
    assertEquals(5, updates[1].second)

    client.sendPointerEvent(1, 2, 3)
    client.sendKeyEvent(true, com.example.display.RfbKeySyms.XK_RETURN)
    assertTrue(inputReceived.await(3, java.util.concurrent.TimeUnit.SECONDS))
    val pBytes = requireNotNull(pointerMsg)
    val kBytes = requireNotNull(keyMsg)
    assertEquals(1, pBytes[0].toInt())
    assertEquals(3, pBytes[4].toInt())
    assertEquals(1, kBytes[0].toInt())

    client.close()
    serverSocket.close()
    reader.join(1000)
    serverThread.join(1000)
  }
}
