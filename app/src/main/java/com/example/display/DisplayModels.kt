package com.example.display

import com.example.cartridge.PackageEcosystem

enum class DisplayConnectionStatus {
  DISCONNECTED,
  CONNECTING,
  CONNECTED,
  ERROR,
}

data class DisplayBootstrapPlan(
  val ecosystem: PackageEcosystem,
  val installTitle: String,
  val installCommand: String,
  val launchCommand: String,
  val packagesLabel: String,
)

data class CartridgeDisplayReadiness(
  val vncServerPath: String? = null,
  val windowManagerPath: String? = null,
  val xtermPath: String? = null,
  val plan: DisplayBootstrapPlan = buildDisplayBootstrapPlan(PackageEcosystem.APK),
) {
  val isServerInstalled: Boolean
    get() = !vncServerPath.isNullOrBlank()
}

data class DisplayUiState(
  val host: String = "127.0.0.1",
  val port: Int = 5901,
  val password: String = "",
  val status: DisplayConnectionStatus = DisplayConnectionStatus.DISCONNECTED,
  val desktopName: String = "",
  val width: Int = 0,
  val height: Int = 0,
  val framebufferRevision: Long = 0L,
  val bytesReceived: Long = 0L,
  val rightClickArmed: Boolean = false,
  val errorMessage: String? = null,
  val statusNote: String? = null,
  val readiness: CartridgeDisplayReadiness = CartridgeDisplayReadiness(),
)

internal fun buildDisplayBootstrapPlan(ecosystem: PackageEcosystem): DisplayBootstrapPlan =
  when (ecosystem) {
    PackageEcosystem.APT -> DisplayBootstrapPlan(
      ecosystem = ecosystem,
      installTitle = "Instalando escritorio Xvnc (APT)",
      installCommand = "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y tigervnc-standalone-server fluxbox xterm",
      launchCommand = "pkill -f 'Xvnc :1' 2>/dev/null; Xvnc :1 -geometry 1280x720 -depth 24 -SecurityTypes None -localhost yes >/tmp/xvnc.log 2>&1 & sleep 1; DISPLAY=:1 fluxbox >/tmp/fluxbox.log 2>&1 & DISPLAY=:1 xterm >/tmp/xterm.log 2>&1 & echo KERNELIA_DISPLAY_READY",
      packagesLabel = "tigervnc-standalone-server + fluxbox + xterm",
    )
    PackageEcosystem.PACMAN -> DisplayBootstrapPlan(
      ecosystem = ecosystem,
      installTitle = "Instalando escritorio TigerVNC (Pacman)",
      installCommand = "pacman -Sy --noconfirm tigervnc fluxbox xterm",
      launchCommand = "pkill -f 'Xvnc :1' 2>/dev/null; Xvnc :1 -geometry 1280x720 -depth 24 -SecurityTypes None -localhost yes >/tmp/xvnc.log 2>&1 & sleep 1; DISPLAY=:1 fluxbox >/tmp/fluxbox.log 2>&1 & DISPLAY=:1 xterm >/tmp/xterm.log 2>&1 & echo KERNELIA_DISPLAY_READY",
      packagesLabel = "tigervnc + fluxbox + xterm",
    )
    PackageEcosystem.APK, PackageEcosystem.NONE -> DisplayBootstrapPlan(
      ecosystem = PackageEcosystem.APK,
      installTitle = "Instalando escritorio TigerVNC (Alpine)",
      installCommand = "apk add --no-cache tigervnc fluxbox xterm font-dejavu || (apk fix --no-cache && apk add --no-cache tigervnc fluxbox xterm font-dejavu)",
      launchCommand = "pkill -f 'Xvnc :1' 2>/dev/null; Xvnc :1 -geometry 1280x720 -depth 24 -SecurityTypes None -localhost=1 >/tmp/xvnc.log 2>&1 & sleep 1; DISPLAY=:1 fluxbox >/tmp/fluxbox.log 2>&1 & DISPLAY=:1 xterm >/tmp/xterm.log 2>&1 & echo KERNELIA_DISPLAY_READY",
      packagesLabel = "tigervnc + fluxbox + xterm + font-dejavu",
    )
  }

object RfbKeySyms {
  const val XK_BACKSPACE = 0xFF08
  const val XK_TAB = 0xFF09
  const val XK_RETURN = 0xFF0D
  const val XK_ESCAPE = 0xFF1B
  const val XK_DELETE = 0xFFFF
  const val XK_HOME = 0xFF50
  const val XK_LEFT = 0xFF51
  const val XK_UP = 0xFF52
  const val XK_RIGHT = 0xFF53
  const val XK_DOWN = 0xFF54
  const val XK_PAGE_UP = 0xFF55
  const val XK_PAGE_DOWN = 0xFF56
  const val XK_END = 0xFF57
  const val XK_SHIFT_L = 0xFFE1
  const val XK_CONTROL_L = 0xFFE3
  const val XK_ALT_L = 0xFFE9

  fun charToKeySym(ch: Char): Int = when (ch) {
    '\n', '\r' -> XK_RETURN
    '\t' -> XK_TAB
    '\b' -> XK_BACKSPACE
    '\u001B' -> XK_ESCAPE
    else -> {
      val code = ch.code
      if (code in 0x20..0xFF) code else (0x01000000 or code)
    }
  }
}
