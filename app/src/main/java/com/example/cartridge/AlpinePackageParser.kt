package com.example.cartridge

data class InstalledApkPackage(
  val name: String,
  val version: String,
  val description: String,
  val installedSizeBytes: Long,
  val addedInClone: Boolean = false,
)

data class CuratedApkPackage(
  val name: String,
  val summary: String,
)

object AlpinePackageParser {
  val curatedPackages: List<CuratedApkPackage> = listOf(
    CuratedApkPackage("nano", "Editor de texto ligero para terminal"),
    CuratedApkPackage("curl", "Cliente HTTP/HTTPS y APIs desde CLI"),
    CuratedApkPackage("bash", "Shell GNU Bourne-Again completa"),
    CuratedApkPackage("python3", "Intérprete Python 3 ARM64"),
    CuratedApkPackage("git", "Control de versiones distribuido"),
    CuratedApkPackage("htop", "Monitor interactivo de procesos"),
    CuratedApkPackage("openssh-client", "Cliente SSH, SCP y SFTP"),
    CuratedApkPackage("file", "Detector de tipos ELF y archivos"),
  )

  fun parseInstalledDb(
    dbText: String,
    basePackageNames: Set<String> = emptySet(),
    isClone: Boolean = false,
  ): List<InstalledApkPackage> {
    if (dbText.isBlank()) return emptyList()
    val result = mutableListOf<InstalledApkPackage>()

    var pkgName: String? = null
    var pkgVersion = ""
    var pkgDesc = ""
    var pkgSize = 0L

    fun flushStanza() {
      val name = pkgName?.trim()
      if (!name.isNullOrEmpty()) {
        result.add(
          InstalledApkPackage(
            name = name,
            version = pkgVersion,
            description = pkgDesc,
            installedSizeBytes = pkgSize,
            addedInClone = isClone && name !in basePackageNames,
          )
        )
      }
      pkgName = null
      pkgVersion = ""
      pkgDesc = ""
      pkgSize = 0L
    }

    for (line in dbText.lineSequence()) {
      if (line.isEmpty()) {
        flushStanza()
        continue
      }
      if (line.length >= 2 && line[1] == ':') {
        val value = line.substring(2)
        when (line[0]) {
          'P' -> pkgName = value
          'V' -> pkgVersion = value
          'T' -> pkgDesc = value
          'I' -> pkgSize = value.toLongOrNull() ?: 0L
        }
      }
    }
    flushStanza()

    return result.sortedWith(
      compareByDescending<InstalledApkPackage> { it.addedInClone }
        .thenBy { it.name.lowercase() }
    )
  }

  private const val DEFAULT_MAIN_REPO = "https://dl-cdn.alpinelinux.org/alpine/v3.21/main"
  private const val DEFAULT_COMMUNITY_REPO = "https://dl-cdn.alpinelinux.org/alpine/v3.21/community"

  fun isCommunityRepoEnabled(repositoriesText: String): Boolean =
    repositoriesText.lineSequence().any { raw ->
      val trimmed = raw.trim()
      trimmed.isNotEmpty() && !trimmed.startsWith("#") && trimmed.contains("/community")
    }

  fun toggleCommunityRepo(repositoriesText: String, enable: Boolean): String {
    val lines = if (repositoriesText.isBlank()) {
      mutableListOf(DEFAULT_MAIN_REPO, "#$DEFAULT_COMMUNITY_REPO")
    } else {
      repositoriesText.lines().toMutableList()
    }
    var foundCommunity = false
    val mainLine = lines.firstOrNull { line ->
      val t = line.trim().removePrefix("#").trim()
      t.isNotEmpty() && t.contains("/main")
    }?.trim()?.removePrefix("#")?.trim()

    val updated = lines.map { line ->
      val trimmed = line.trim()
      val uncommented = trimmed.removePrefix("#").trim()
      if (uncommented.contains("/community") && uncommented.contains("://")) {
        foundCommunity = true
        if (enable) uncommented else "#$uncommented"
      } else {
        line
      }
    }.toMutableList()

    if (!foundCommunity && enable) {
      val derived = mainLine?.replace("/main", "/community") ?: DEFAULT_COMMUNITY_REPO
      updated.add(derived)
    }
    val nonBlank = updated.dropLastWhile { it.isBlank() }
    return nonBlank.joinToString("\n") + "\n"
  }
}
