package com.example.cartridge

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

enum class LibcFlavor(val label: String) {
  MUSL("musl"),
  GLIBC("glibc"),
  GLIBC_PATCHED("glibc+kpatch"),
  NONE("sin libc"),
}

enum class PackageEcosystem(
  val displayName: String,
  val cliName: String,
) {
  APK("Alpine apk-tools", "apk"),
  APT("Debian / Ubuntu apt", "apt"),
  PACMAN("Arch Linux pacman", "pacman"),
  NONE("Sin gestor detectado", "apk");

  fun installCommand(packages: String): String = when (this) {
    APK, NONE -> "apk add $packages"
    APT -> "apt-get update && apt-get install -y $packages"
    PACMAN -> "pacman -Sy --noconfirm $packages"
  }

  fun removeCommand(packages: String): String = when (this) {
    APK, NONE -> "apk del $packages"
    APT -> "apt-get remove -y $packages"
    PACMAN -> "pacman -Rs --noconfirm $packages"
  }

  fun updateCommand(): String = when (this) {
    APK, NONE -> "apk update"
    APT -> "apt-get update"
    PACMAN -> "pacman -Sy"
  }

  fun upgradeCommand(): String = when (this) {
    APK, NONE -> "apk upgrade"
    APT -> "apt-get upgrade -y"
    PACMAN -> "pacman -Su --noconfirm"
  }

  fun fixCommand(): String = when (this) {
    APK, NONE -> "apk fix"
    APT -> "apt-get -f install -y"
    PACMAN -> "pacman -Qk"
  }
}

data class InstalledApkPackage(
  val name: String,
  val version: String,
  val description: String,
  val installedSizeBytes: Long,
  val addedInClone: Boolean = false,
  val origin: String = "",
  val license: String = "",
  val url: String = "",
  val dependencies: List<String> = emptyList(),
  val isExplicit: Boolean = false,
)

data class CuratedApkPackage(
  val name: String,
  val summary: String,
  val category: String = "Utilidades",
)

data class CatalogApkPackage(
  val name: String,
  val version: String,
  val description: String,
  val installedSizeBytes: Long = 0L,
  val origin: String = "",
  val license: String = "",
  val repoTag: String = "",
)

data class PackageBundle(
  val id: String,
  val title: String,
  val subtitle: String,
  val packages: List<String>,
)

data class AlpineMirrorPreset(
  val id: String,
  val label: String,
  val baseUrl: String,
)

object AlpinePackageParser {
  private const val DEFAULT_ALPINE_BRANCH = "v3.21"
  private const val DEFAULT_MAIN_REPO = "https://dl-cdn.alpinelinux.org/alpine/$DEFAULT_ALPINE_BRANCH/main"
  private const val DEFAULT_COMMUNITY_REPO = "https://dl-cdn.alpinelinux.org/alpine/$DEFAULT_ALPINE_BRANCH/community"
  private const val DEFAULT_TESTING_REPO = "@testing https://dl-cdn.alpinelinux.org/alpine/edge/testing"

  val mirrorPresets: List<AlpineMirrorPreset> = listOf(
    AlpineMirrorPreset("dl-cdn", "dl-cdn.alpinelinux.org", "https://dl-cdn.alpinelinux.org/alpine"),
    AlpineMirrorPreset("kernel-org", "mirrors.edge.kernel.org", "https://mirrors.edge.kernel.org/alpine"),
    AlpineMirrorPreset("leaseweb", "mirror.leaseweb.net", "https://mirror.leaseweb.net/alpine"),
  )

  val pacmanMirrorPresets: List<AlpineMirrorPreset> = listOf(
    AlpineMirrorPreset("arch-global", "mirror.archlinuxarm.org", "http://mirror.archlinuxarm.org"),
    AlpineMirrorPreset("arch-us", "fl.us.mirror.archlinuxarm.org", "http://fl.us.mirror.archlinuxarm.org"),
    AlpineMirrorPreset("arch-eu", "eu.mirror.archlinuxarm.org", "http://eu.mirror.archlinuxarm.org"),
  )

  val quickBundles: List<PackageBundle> = listOf(
    PackageBundle(
      id = "esenciales",
      title = "Esenciales CLI",
      subtitle = "Editor, descargas, shell y monitor",
      packages = listOf("nano", "curl", "bash", "htop", "tmux", "file"),
    ),
    PackageBundle(
      id = "python",
      title = "Python Dev",
      subtitle = "Python 3, pip, SQLite y Git",
      packages = listOf("python3", "py3-pip", "git", "sqlite"),
    ),
    PackageBundle(
      id = "c-build",
      title = "C/C++ Build",
      subtitle = "Compilador GCC, musl-dev y make",
      packages = listOf("build-base", "gcc", "musl-dev", "make", "cmake"),
    ),
    PackageBundle(
      id = "net-git",
      title = "Red y Git",
      subtitle = "OpenSSH, Git, cURL, jq y ripgrep",
      packages = listOf("curl", "wget", "openssh-client", "git", "jq", "ripgrep"),
    ),
  )

  val curatedPackages: List<CuratedApkPackage> = listOf(
    CuratedApkPackage("nano", "Editor de texto ligero para terminal", "Shell & Editores"),
    CuratedApkPackage("vim", "Editor modal avanzado para código", "Shell & Editores"),
    CuratedApkPackage("bash", "Shell GNU Bourne-Again completa", "Shell & Editores"),
    CuratedApkPackage("tmux", "Multiplexor de sesiones en terminal", "Shell & Editores"),
    CuratedApkPackage("curl", "Cliente HTTP/HTTPS y APIs desde CLI", "Red & Git"),
    CuratedApkPackage("wget", "Descargas HTTP/FTP no interactivas", "Red & Git"),
    CuratedApkPackage("git", "Control de versiones distribuido", "Red & Git"),
    CuratedApkPackage("openssh-client", "Cliente SSH, SCP y SFTP", "Red & Git"),
    CuratedApkPackage("python3", "Intérprete Python 3 ARM64", "Desarrollo"),
    CuratedApkPackage("py3-pip", "Gestor de paquetes Python (pip)", "Desarrollo"),
    CuratedApkPackage("build-base", "Metapaquete compilación C/C++ Alpine", "Desarrollo"),
    CuratedApkPackage("nodejs", "Entorno JavaScript V8 ARM64", "Desarrollo"),
    CuratedApkPackage("htop", "Monitor interactivo de procesos", "Sistema"),
    CuratedApkPackage("file", "Detector de tipos ELF y archivos", "Sistema"),
    CuratedApkPackage("jq", "Procesador JSON rápido en línea", "Sistema"),
    CuratedApkPackage("ripgrep", "Buscador recursivo ultrarrápido", "Sistema"),
  )

  private val aptQuickBundles: List<PackageBundle> = listOf(
    PackageBundle(
      id = "esenciales",
      title = "Esenciales CLI",
      subtitle = "Editor, descargas, bash y monitor",
      packages = listOf("nano", "curl", "bash", "htop", "tmux", "file"),
    ),
    PackageBundle(
      id = "python",
      title = "Python Dev",
      subtitle = "Python 3, pip, SQLite y Git",
      packages = listOf("python3", "python3-pip", "git", "sqlite3"),
    ),
    PackageBundle(
      id = "c-build",
      title = "C/C++ Build",
      subtitle = "build-essential, GCC, make y CMake",
      packages = listOf("build-essential", "gcc", "make", "cmake"),
    ),
    PackageBundle(
      id = "net-git",
      title = "Red y Git",
      subtitle = "OpenSSH, Git, cURL, jq y ripgrep",
      packages = listOf("curl", "wget", "openssh-client", "git", "jq", "ripgrep"),
    ),
  )

  private val pacmanQuickBundles: List<PackageBundle> = listOf(
    PackageBundle(
      id = "esenciales",
      title = "Esenciales CLI",
      subtitle = "Editor, descargas, bash y monitor",
      packages = listOf("nano", "curl", "bash", "htop", "tmux", "file"),
    ),
    PackageBundle(
      id = "python",
      title = "Python Dev",
      subtitle = "Python, pip, SQLite y Git",
      packages = listOf("python", "python-pip", "git", "sqlite"),
    ),
    PackageBundle(
      id = "c-build",
      title = "C/C++ Build",
      subtitle = "base-devel, GCC, make y CMake",
      packages = listOf("base-devel", "gcc", "make", "cmake"),
    ),
    PackageBundle(
      id = "net-git",
      title = "Red y Git",
      subtitle = "OpenSSH, Git, cURL, jq y ripgrep",
      packages = listOf("curl", "wget", "openssh", "git", "jq", "ripgrep"),
    ),
  )

  private val aptCuratedPackages: List<CuratedApkPackage> = listOf(
    CuratedApkPackage("nano", "Editor de texto ligero para terminal", "Shell & Editores"),
    CuratedApkPackage("vim", "Editor modal avanzado para código", "Shell & Editores"),
    CuratedApkPackage("bash", "Shell GNU Bourne-Again completa", "Shell & Editores"),
    CuratedApkPackage("tmux", "Multiplexor de sesiones en terminal", "Shell & Editores"),
    CuratedApkPackage("curl", "Cliente HTTP/HTTPS y APIs desde CLI", "Red & Git"),
    CuratedApkPackage("wget", "Descargas HTTP/FTP no interactivas", "Red & Git"),
    CuratedApkPackage("git", "Control de versiones distribuido", "Red & Git"),
    CuratedApkPackage("openssh-client", "Cliente SSH, SCP y SFTP", "Red & Git"),
    CuratedApkPackage("python3", "Intérprete Python 3 ARM64", "Desarrollo"),
    CuratedApkPackage("python3-pip", "Gestor de paquetes Python (pip)", "Desarrollo"),
    CuratedApkPackage("build-essential", "Metapaquete compilación C/C++ Debian/Ubuntu", "Desarrollo"),
    CuratedApkPackage("nodejs", "Entorno JavaScript V8 ARM64", "Desarrollo"),
    CuratedApkPackage("htop", "Monitor interactivo de procesos", "Sistema"),
    CuratedApkPackage("file", "Detector de tipos ELF y archivos", "Sistema"),
    CuratedApkPackage("jq", "Procesador JSON rápido en línea", "Sistema"),
    CuratedApkPackage("ripgrep", "Buscador recursivo ultrarrápido", "Sistema"),
  )

  private val pacmanCuratedPackages: List<CuratedApkPackage> = listOf(
    CuratedApkPackage("nano", "Editor de texto ligero para terminal", "Shell & Editores"),
    CuratedApkPackage("vim", "Editor modal avanzado para código", "Shell & Editores"),
    CuratedApkPackage("bash", "Shell GNU Bourne-Again completa", "Shell & Editores"),
    CuratedApkPackage("tmux", "Multiplexor de sesiones en terminal", "Shell & Editores"),
    CuratedApkPackage("curl", "Cliente HTTP/HTTPS y APIs desde CLI", "Red & Git"),
    CuratedApkPackage("wget", "Descargas HTTP/FTP no interactivas", "Red & Git"),
    CuratedApkPackage("git", "Control de versiones distribuido", "Red & Git"),
    CuratedApkPackage("openssh", "Suite cliente/servidor SSH, SCP y SFTP", "Red & Git"),
    CuratedApkPackage("python", "Intérprete Python 3 ARM64", "Desarrollo"),
    CuratedApkPackage("python-pip", "Gestor de paquetes Python (pip)", "Desarrollo"),
    CuratedApkPackage("base-devel", "Grupo de compilación C/C++ Arch Linux", "Desarrollo"),
    CuratedApkPackage("nodejs", "Entorno JavaScript V8 ARM64", "Desarrollo"),
    CuratedApkPackage("htop", "Monitor interactivo de procesos", "Sistema"),
    CuratedApkPackage("file", "Detector de tipos ELF y archivos", "Sistema"),
    CuratedApkPackage("jq", "Procesador JSON rápido en línea", "Sistema"),
    CuratedApkPackage("ripgrep", "Buscador recursivo ultrarrápido", "Sistema"),
  )

  fun quickBundlesFor(ecosystem: PackageEcosystem): List<PackageBundle> = when (ecosystem) {
    PackageEcosystem.APT -> aptQuickBundles
    PackageEcosystem.PACMAN -> pacmanQuickBundles
    PackageEcosystem.APK, PackageEcosystem.NONE -> quickBundles
  }

  fun curatedPackagesFor(ecosystem: PackageEcosystem): List<CuratedApkPackage> = when (ecosystem) {
    PackageEcosystem.APT -> aptCuratedPackages
    PackageEcosystem.PACMAN -> pacmanCuratedPackages
    PackageEcosystem.APK, PackageEcosystem.NONE -> curatedPackages
  }

  fun parseApkWorld(worldText: String): Set<String> =
    worldText.lineSequence()
      .map { it.trim() }
      .filter { it.isNotEmpty() && !it.startsWith("#") }
      .map { token ->
        token.split(Regex("[<>=~]"), limit = 2).first().trim()
      }
      .filter { it.isNotEmpty() }
      .toSet()

  fun parseInstalledDb(
    dbText: String,
    basePackageNames: Set<String> = emptySet(),
    isClone: Boolean = false,
    worldPackages: Set<String> = emptySet(),
  ): List<InstalledApkPackage> {
    if (dbText.isBlank()) return emptyList()
    val result = mutableListOf<InstalledApkPackage>()

    var pkgName: String? = null
    var pkgVersion = ""
    var pkgDesc = ""
    var pkgSize = 0L
    var pkgOrigin = ""
    var pkgLicense = ""
    var pkgUrl = ""
    var pkgDeps: List<String> = emptyList()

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
            origin = pkgOrigin,
            license = pkgLicense,
            url = pkgUrl,
            dependencies = pkgDeps,
            isExplicit = name in worldPackages,
          )
        )
      }
      pkgName = null
      pkgVersion = ""
      pkgDesc = ""
      pkgSize = 0L
      pkgOrigin = ""
      pkgLicense = ""
      pkgUrl = ""
      pkgDeps = emptyList()
    }

    for (line in dbText.lineSequence()) {
      if (line.isEmpty()) {
        flushStanza()
        continue
      }
      if (line.length >= 2 && line[1] == ':') {
        val value = line.substring(2).trim()
        when (line[0]) {
          'P' -> pkgName = value
          'V' -> pkgVersion = value
          'T' -> pkgDesc = value
          'I' -> pkgSize = value.toLongOrNull() ?: 0L
          'o' -> pkgOrigin = value
          'L' -> pkgLicense = value
          'U' -> pkgUrl = value
          'D' -> pkgDeps = value.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
        }
      }
    }
    flushStanza()

    return result.sortedWith(
      compareByDescending<InstalledApkPackage> { it.addedInClone }
        .thenByDescending { it.isExplicit }
        .thenBy { it.name.lowercase() }
    )
  }

  fun parseApkIndexText(indexText: String, repoTag: String = ""): List<CatalogApkPackage> {
    if (indexText.isBlank()) return emptyList()
    val byName = linkedMapOf<String, CatalogApkPackage>()

    var pkgName: String? = null
    var pkgVersion = ""
    var pkgDesc = ""
    var pkgSize = 0L
    var pkgOrigin = ""
    var pkgLicense = ""

    fun flushStanza() {
      val name = pkgName?.trim()
      if (!name.isNullOrEmpty() && !byName.containsKey(name)) {
        byName[name] = CatalogApkPackage(
          name = name,
          version = pkgVersion,
          description = pkgDesc,
          installedSizeBytes = pkgSize,
          origin = pkgOrigin,
          license = pkgLicense,
          repoTag = repoTag,
        )
      }
      pkgName = null
      pkgVersion = ""
      pkgDesc = ""
      pkgSize = 0L
      pkgOrigin = ""
      pkgLicense = ""
    }

    for (line in indexText.lineSequence()) {
      if (line.isEmpty()) {
        flushStanza()
        continue
      }
      if (line.length >= 2 && line[1] == ':') {
        val value = line.substring(2).trim()
        when (line[0]) {
          'P' -> pkgName = value
          'V' -> pkgVersion = value
          'T' -> pkgDesc = value
          'I' -> pkgSize = value.toLongOrNull() ?: 0L
          'o' -> pkgOrigin = value
          'L' -> pkgLicense = value
        }
      }
    }
    flushStanza()
    return byName.values.sortedBy { it.name.lowercase() }
  }

  fun readCachedApkIndex(indexFile: File, repoTag: String = ""): List<CatalogApkPackage> {
    if (!indexFile.isFile) return emptyList()
    return runCatching {
      indexFile.inputStream().use { raw ->
        GZIPInputStream(raw).use { gz ->
          val indexText = extractApkIndexFromTarStream(gz) ?: return emptyList()
          parseApkIndexText(indexText, repoTag)
        }
      }
    }.getOrDefault(emptyList())
  }

  private fun extractApkIndexFromTarStream(stream: InputStream): String? {
    val header = ByteArray(512)
    while (readFullyOrEof(stream, header)) {
      if (header.all { it == 0.toByte() }) break
      val name = decodeTarString(header, 0, 100)
      val prefix = decodeTarString(header, 345, 155)
      val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name
      val size = parseTarOctal(header, 124, 12)
      val typeFlag = header[156].toInt().toChar()
      if ((typeFlag == '0' || typeFlag == '\u0000') &&
        (fullName == "APKINDEX" || fullName.endsWith("/APKINDEX"))
      ) {
        val capped = size.coerceAtMost(24L * 1024L * 1024L).toInt()
        val buf = ByteArrayOutputStream(capped)
        val chunk = ByteArray(8192)
        var rem = size
        while (rem > 0) {
          val toRead = minOf(chunk.size.toLong(), rem).toInt()
          val n = stream.read(chunk, 0, toRead)
          if (n <= 0) break
          if (buf.size() < capped) {
            buf.write(chunk, 0, n)
          }
          rem -= n
        }
        return buf.toString(StandardCharsets.UTF_8.name())
      } else if (size > 0L) {
        skipExact(stream, size)
      }
      val remPad = (512L - (size % 512L)) % 512L
      if (remPad > 0L) skipExact(stream, remPad)
    }
    return null
  }

  private fun readFullyOrEof(stream: InputStream, buf: ByteArray): Boolean {
    var off = 0
    while (off < buf.size) {
      val n = stream.read(buf, off, buf.size - off)
      if (n < 0) return false
      off += n
    }
    return true
  }

  private fun skipExact(stream: InputStream, count: Long) {
    var rem = count
    val scratch = ByteArray(4096)
    while (rem > 0L) {
      val n = stream.read(scratch, 0, minOf(scratch.size.toLong(), rem).toInt())
      if (n <= 0) break
      rem -= n
    }
  }

  private fun decodeTarString(buf: ByteArray, offset: Int, length: Int): String {
    var end = offset
    val max = minOf(offset + length, buf.size)
    while (end < max && buf[end] != 0.toByte()) end++
    return String(buf, offset, end - offset, StandardCharsets.UTF_8).trim()
  }

  private fun parseTarOctal(buf: ByteArray, offset: Int, length: Int): Long {
    val raw = decodeTarString(buf, offset, length).trim()
    if (raw.isEmpty()) return 0L
    return raw.toLongOrNull(8) ?: 0L
  }

  fun parseDpkgStatus(
    statusText: String,
    basePackageNames: Set<String> = emptySet(),
    isClone: Boolean = false,
  ): List<InstalledApkPackage> {
    if (statusText.isBlank()) return emptyList()
    val result = mutableListOf<InstalledApkPackage>()
    var name: String? = null
    var version = ""
    var description = ""
    var sizeBytes = 0L
    var installed = true
    var deps: List<String> = emptyList()
    var homepage = ""

    fun flush() {
      val cleanName = name?.trim()
      if (!cleanName.isNullOrEmpty() && installed) {
        result.add(
          InstalledApkPackage(
            name = cleanName,
            version = version,
            description = description,
            installedSizeBytes = sizeBytes,
            addedInClone = isClone && cleanName !in basePackageNames,
            url = homepage,
            dependencies = deps,
            isExplicit = true,
          )
        )
      }
      name = null
      version = ""
      description = ""
      sizeBytes = 0L
      installed = true
      deps = emptyList()
      homepage = ""
    }

    for (line in statusText.lineSequence()) {
      if (line.isBlank()) {
        flush()
        continue
      }
      val colon = line.indexOf(':')
      if (colon <= 0) continue
      val key = line.substring(0, colon).trim()
      val value = line.substring(colon + 1).trim()
      when (key) {
        "Package" -> name = value
        "Version" -> version = value
        "Description" -> description = value.lineSequence().firstOrNull().orEmpty()
        "Installed-Size" -> sizeBytes = (value.toLongOrNull() ?: 0L) * 1024L
        "Status" -> installed = value.contains("installed") && !value.contains("deinstall")
        "Homepage" -> homepage = value
        "Depends" -> deps = value.split(',').map { it.trim().substringBefore(' ') }.filter { it.isNotEmpty() }
      }
    }
    flush()
    return result.sortedWith(
      compareByDescending<InstalledApkPackage> { it.addedInClone }.thenBy { it.name.lowercase() }
    )
  }

  fun parsePacmanLocalDescs(
    descTexts: List<String>,
    basePackageNames: Set<String> = emptySet(),
    isClone: Boolean = false,
  ): List<InstalledApkPackage> {
    if (descTexts.isEmpty()) return emptyList()
    val result = mutableListOf<InstalledApkPackage>()
    for (descText in descTexts) {
      val sections = mutableMapOf<String, MutableList<String>>()
      var currentKey: String? = null
      for (line in descText.lineSequence()) {
        val t = line.trim()
        if (t.startsWith("%") && t.endsWith("%") && t.length > 2) {
          currentKey = t.removeSurrounding("%")
          sections.getOrPut(currentKey) { mutableListOf() }
        } else if (currentKey != null && t.isNotEmpty()) {
          sections.getOrPut(currentKey) { mutableListOf() }.add(t)
        }
      }
      val name = sections["NAME"]?.firstOrNull().orEmpty()
      if (name.isEmpty()) continue
      val explicit = (sections["REASON"]?.firstOrNull()?.toIntOrNull() ?: 0) == 0
      result.add(
        InstalledApkPackage(
          name = name,
          version = sections["VERSION"]?.firstOrNull().orEmpty(),
          description = sections["DESC"]?.firstOrNull().orEmpty(),
          installedSizeBytes = sections["SIZE"]?.firstOrNull()?.toLongOrNull() ?: 0L,
          addedInClone = isClone && name !in basePackageNames,
          license = sections["LICENSE"]?.joinToString(", ").orEmpty(),
          url = sections["URL"]?.firstOrNull().orEmpty(),
          dependencies = sections["DEPENDS"].orEmpty(),
          isExplicit = explicit,
        )
      )
    }
    return result.sortedWith(
      compareByDescending<InstalledApkPackage> { it.addedInClone }
        .thenByDescending { it.isExplicit }
        .thenBy { it.name.lowercase() }
    )
  }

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

  fun isEdgeTestingRepoEnabled(repositoriesText: String): Boolean =
    repositoriesText.lineSequence().any { raw ->
      val trimmed = raw.trim()
      trimmed.isNotEmpty() && !trimmed.startsWith("#") && trimmed.contains("/testing")
    }

  fun toggleEdgeTestingRepo(repositoriesText: String, enable: Boolean): String {
    val lines = if (repositoriesText.isBlank()) {
      mutableListOf(DEFAULT_MAIN_REPO, "#$DEFAULT_COMMUNITY_REPO")
    } else {
      repositoriesText.lines().toMutableList()
    }
    var foundTesting = false
    val mirrorBase = mirrorPresets.firstOrNull { repositoriesText.contains(it.baseUrl) }?.baseUrl
      ?: mirrorPresets.first().baseUrl

    val updated = lines.map { line ->
      val trimmed = line.trim()
      val uncommented = trimmed.removePrefix("#").trim()
      if (uncommented.contains("/testing") && uncommented.contains("://")) {
        foundTesting = true
        val normalized = if (uncommented.startsWith("@testing ")) uncommented else "@testing $uncommented"
        if (enable) normalized else "#$normalized"
      } else {
        line
      }
    }.toMutableList()

    if (!foundTesting && enable) {
      updated.add("@testing $mirrorBase/edge/testing")
    }
    val nonBlank = updated.dropLastWhile { it.isBlank() }
    return nonBlank.joinToString("\n") + "\n"
  }

  fun currentMirrorHost(repositoriesText: String): String? =
    repositoriesText.lineSequence()
      .map { it.trim().removePrefix("#").trim().removePrefix("@testing ").trim() }
      .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
      ?.substringAfter("://")
      ?.substringBefore("/")

  fun setApkMirror(repositoriesText: String, mirrorBaseUrl: String): String {
    val cleanMirror = mirrorBaseUrl.trimEnd('/')
    if (repositoriesText.isBlank()) {
      return "$cleanMirror/$DEFAULT_ALPINE_BRANCH/main\n#$cleanMirror/$DEFAULT_ALPINE_BRANCH/community\n"
    }
    val regex = Regex("""https?://[^/\s]+/alpine""")
    val updated = repositoriesText.lines().map { line ->
      if (regex.containsMatchIn(line)) {
        regex.replace(line, cleanMirror)
      } else {
        line
      }
    }
    val nonBlank = updated.dropLastWhile { it.isBlank() }
    return nonBlank.joinToString("\n") + "\n"
  }

  fun setPacmanMirror(mirrorlistText: String, mirrorBaseUrl: String): String {
    val cleanMirror = mirrorBaseUrl.trimEnd('/')
    val serverLine = "Server = $cleanMirror/\$arch/\$repo"
    if (mirrorlistText.isBlank()) {
      return "$serverLine\n"
    }
    val lines = mirrorlistText.lines()
    val filtered = lines.filterNot { line ->
      val t = line.trim()
      t == serverLine || t == "# $serverLine" || t == "#$serverLine"
    }.dropLastWhile { it.isBlank() }
    return (listOf(serverLine) + filtered).joinToString("\n") + "\n"
  }

  fun injectPacmanDisableSandbox(pacmanConfText: String): String {
    if (pacmanConfText.isBlank()) {
      return "[options]\nDisableSandbox\n"
    }
    val lines = pacmanConfText.lines().toMutableList()
    var inOptions = false
    var inserted = false
    var hasActiveDisableSandbox = false
    val out = mutableListOf<String>()

    for (raw in lines) {
      val trimmed = raw.trim()
      if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
        if (inOptions && !hasActiveDisableSandbox && !inserted) {
          out.add("DisableSandbox")
          inserted = true
        }
        inOptions = trimmed.equals("[options]", ignoreCase = true)
        out.add(raw)
        continue
      }
      if (trimmed == "DisableSandbox") {
        hasActiveDisableSandbox = true
        out.add(raw)
        continue
      }
      if (inOptions && (trimmed == "#DisableSandbox" || trimmed == "# DisableSandbox")) {
        hasActiveDisableSandbox = true
        inserted = true
        out.add("DisableSandbox")
        continue
      }
      if (inOptions && !trimmed.startsWith("#") && trimmed.startsWith("DownloadUser")) {
        out.add("#$trimmed")
        continue
      }
      out.add(raw)
    }
    if (!hasActiveDisableSandbox && !inserted) {
      if (inOptions) {
        out.add("DisableSandbox")
      } else {
        out.add("[options]")
        out.add("DisableSandbox")
      }
    }
    return out.dropLastWhile { it.isBlank() }.joinToString("\n") + "\n"
  }

  fun parseAptPackagesIndex(
    packagesText: String,
    repoTag: String = "apt",
    maxEntries: Int = 3000,
  ): List<CatalogApkPackage> {
    if (packagesText.isBlank()) return emptyList()
    val byName = linkedMapOf<String, CatalogApkPackage>()
    var pkgName: String? = null
    var pkgVersion = ""
    var pkgDesc = ""
    var pkgSize = 0L
    var pkgSection = ""

    fun flushStanza() {
      val name = pkgName?.trim()
      if (!name.isNullOrEmpty() && !byName.containsKey(name) && byName.size < maxEntries) {
        byName[name] = CatalogApkPackage(
          name = name,
          version = pkgVersion,
          description = pkgDesc,
          installedSizeBytes = pkgSize,
          origin = pkgSection,
          license = "",
          repoTag = repoTag,
        )
      }
      pkgName = null
      pkgVersion = ""
      pkgDesc = ""
      pkgSize = 0L
      pkgSection = ""
    }

    for (line in packagesText.lineSequence()) {
      if (line.isBlank()) {
        flushStanza()
        if (byName.size >= maxEntries) break
        continue
      }
      val colon = line.indexOf(':')
      if (colon <= 0) continue
      val key = line.substring(0, colon).trim()
      val value = line.substring(colon + 1).trim()
      when (key) {
        "Package" -> pkgName = value
        "Version" -> pkgVersion = value
        "Description" -> pkgDesc = value.lineSequence().firstOrNull().orEmpty()
        "Installed-Size" -> pkgSize = (value.toLongOrNull() ?: 0L) * 1024L
        "Section" -> pkgSection = value
      }
    }
    flushStanza()
    return byName.values.sortedBy { it.name.lowercase() }
  }

  fun parseOsPrettyName(osReleaseText: String): String? {
    if (osReleaseText.isBlank()) return null
    val kv = mutableMapOf<String, String>()
    osReleaseText.lineSequence().forEach { raw ->
      val trimmed = raw.trim()
      if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
      val eq = trimmed.indexOf('=')
      if (eq > 0) {
        val k = trimmed.substring(0, eq).trim()
        val v = trimmed.substring(eq + 1).trim().trim('"', '\'')
        kv[k] = v
      }
    }
    kv["PRETTY_NAME"]?.takeIf { it.isNotBlank() }?.let { return it }
    val name = kv["NAME"]?.takeIf { it.isNotBlank() } ?: return null
    val ver = kv["VERSION_ID"]?.takeIf { it.isNotBlank() }
    return if (ver != null && !name.contains(ver)) "$name $ver" else name
  }
}
