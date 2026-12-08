package com.example.pty

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Arm64ElfBuilder {

  /**
   * Builds a standalone 177-byte ELF64 AArch64 ET_DYN binary that calls
   * write(1, "KERNELIA_USERLAND_ELF_OK\n", 25) and exit(0) using raw Linux SVCs.
   */
  fun buildHelloWorldElf(): ByteArray {
    val msg = "KERNELIA_USERLAND_ELF_OK\n".encodeToByteArray() // 25 bytes
    val codeOffset = 0x78
    val msgOffset = 0x98
    val totalSize = msgOffset + msg.size // 0xB1 = 177 bytes

    val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

    // Elf64_Ehdr (64 bytes)
    buf.put(0x7F.toByte())
    buf.put('E'.code.toByte())
    buf.put('L'.code.toByte())
    buf.put('F'.code.toByte())
    buf.put(2.toByte()) // EI_CLASS = ELFCLASS64
    buf.put(1.toByte()) // EI_DATA = ELFDATA2LSB
    buf.put(1.toByte()) // EI_VERSION = EV_CURRENT
    buf.put(0.toByte()) // EI_OSABI = ELFOSABI_NONE
    buf.put(ByteArray(8)) // padding
    buf.putShort(3) // e_type = ET_DYN
    buf.putShort(0xB7.toShort()) // e_machine = EM_AARCH64
    buf.putInt(1) // e_version = EV_CURRENT
    buf.putLong(codeOffset.toLong()) // e_entry
    buf.putLong(64L) // e_phoff
    buf.putLong(0L) // e_shoff
    buf.putInt(0) // e_flags
    buf.putShort(64) // e_ehsize
    buf.putShort(56) // e_phentsize
    buf.putShort(1) // e_phnum
    buf.putShort(0) // e_shentsize
    buf.putShort(0) // e_shnum
    buf.putShort(0) // e_shstrndx

    // Elf64_Phdr (56 bytes) at 0x40
    buf.putInt(1) // p_type = PT_LOAD
    buf.putInt(5) // p_flags = PF_R | PF_X
    buf.putLong(0L) // p_offset
    buf.putLong(0L) // p_vaddr
    buf.putLong(0L) // p_paddr
    buf.putLong(totalSize.toLong()) // p_filesz
    buf.putLong(totalSize.toLong()) // p_memsz
    buf.putLong(0x1000L) // p_align

    // AArch64 machine code at 0x78
    buf.putInt(0xD2800020.toInt()) // mov x0, #1
    buf.putInt(0x100000E1) // adr x1, #28 (0x7C + 28 = 0x98)
    buf.putInt(0xD2800322.toInt()) // mov x2, #25
    buf.putInt(0xD2800808.toInt()) // mov x8, #64 (__NR_write)
    buf.putInt(0xD4000001.toInt()) // svc #0
    buf.putInt(0xD2800000.toInt()) // mov x0, #0
    buf.putInt(0xD2800BA8.toInt()) // mov x8, #93 (__NR_exit)
    buf.putInt(0xD4000001.toInt()) // svc #0

    // Payload at 0x98
    buf.put(msg)
    return buf.array()
  }

  fun isElf64Aarch64(file: File): Boolean {
    if (!file.isFile || file.length() < 64) return false
    return runCatching {
      RandomAccessFile(file, "r").use { raf ->
        val hdr = ByteArray(20)
        raf.readFully(hdr)
        hdr[0] == 0x7F.toByte() &&
          hdr[1] == 'E'.code.toByte() &&
          hdr[2] == 'L'.code.toByte() &&
          hdr[3] == 'F'.code.toByte() &&
          hdr[4] == 2.toByte() &&
          ((hdr[18].toInt() and 0xFF) or ((hdr[19].toInt() and 0xFF) shl 8)) == 0xB7
      }
    }.getOrDefault(false)
  }
}
