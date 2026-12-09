package com.example.cartridge

enum class CowLayerOrigin(val badge: String) {
  LOWER("BASE"),
  UPPER("UPPER"),
  COPY_UP("COPY-UP"),
}

data class CartridgeInfo(
  val id: String,
  val name: String,
  val baseId: String,
  val isBase: Boolean,
  val mode: String,
  val rootPath: String,
  val lowerPath: String,
  val upperPath: String?,
  val createdAt: String,
  val upperChangesCount: Int,
  val whiteoutsCount: Int,
  val distroSummary: String = "",
)

data class VirtualFileEntry(
  val name: String,
  val virtualPath: String,
  val isDirectory: Boolean,
  val sizeBytes: Long,
  val origin: CowLayerOrigin,
  val isExecutableElf: Boolean = false,
  val isExecutableScript: Boolean = false,
)

sealed interface VirtualReadResult {
  data class Text(
    val content: String,
    val origin: CowLayerOrigin,
    val physicalPath: String,
  ) : VirtualReadResult

  data class BinaryOrError(val message: String) : VirtualReadResult
}

data class CowChangeEntry(
  val virtualPath: String,
  val isWhiteout: Boolean,
  val isDirectory: Boolean,
  val sizeBytes: Long,
  val shadowsLower: Boolean,
)
