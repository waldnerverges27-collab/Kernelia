# Fase 8 — Entorno Gráfico Nativo (`Display` + `AF_UNIX` Virtual + RFB 3.8)

Este documento describe la arquitectura implementada para ejecutar aplicaciones gráficas Linux (**X11 / TigerVNC `Xvnc` / `fluxbox` / `xterm` / `wayvnc`**) dentro de cartuchos COW de Kernelia sin acceso `root` y renderizar su escritorio de forma nativa en Android dentro de la pestaña **Display**.

---

## 1. Problema raíz resuelto en el kernel virtual (`AF_UNIX` y `UNIX_PATH_MAX`)

Los servidores y clientes gráficos Linux (`Xvnc`, `Xorg`, `Xwayland`, `fluxbox`, `D-Bus`, `Wayland`) se comunican mediante sockets Unix locales (`AF_UNIX`) en rutas como `/tmp/.X11-unix/X1` o `/run/user/0/wayland-0`. En Android:

1. **Límite de 108 bytes (`sizeof(sockaddr_un.sun_path)`):** Una ruta física reescrita dentro del cartucho (`<filesDir>/kernelia/instancias/<id>/upper/tmp/.X11-unix/X1`) supera con facilidad los 106–108 caracteres, provocando truncamiento o fallo de `bind`/`connect` (`ENAMETOOLONG` / `ENOENT`).
2. **Aislamiento entre procesos invitados:** Sin interceptar `bind`/`connect`, un proceso Linux intentaría escribir en `/tmp/.X11-unix/X1` del sistema Android real (bloqueado por SELinux).

### Solución en `app/src/main/cpp/kexec_vfs.c`
- `KexecSupervisorConfig` incorpora `sock_dir[256]` alimentado por `KERNELIA_SOCK_DIR` (`<baseDir>/ks`, provisto por `CartridgeRepository.buildEnvironment`).
- Al interceptar `__NR_bind` (`200`) y `__NR_connect` (`203`) sobre familias `AF_UNIX` con ruta absoluta no abstracta (`sun_path[0] == '/'`):
  1. Resuelve la ruta virtual mediante `resolve_child_path` (respetando `upper`, `lower`, *whiteouts* y symlinks COW).
  2. Si `strlen(phys_path) < sizeof(sun.sun_path) - 1`, usa la ruta física directa dentro del cartucho (creando directorios padre en `__NR_bind` con `ensure_upper_parent_dirs`).
  3. Si excede el límite `UNIX_PATH_MAX`, genera un identificador determinista **FNV-1a de 64 bits** sobre `res.clean_vpath` (`<sock_dir>/<16hex>`) para que servidor y clientes coincidan en el mismo socket corto.
  4. Escribe el `struct sockaddr_un` traducido bajo el *stack* del proceso invitado (`regs->sp - 2048`), actualiza `x1`/`x2` y los restaura transparentemente al salir de la syscall (`restore_mask`).

---

## 2. Cliente RFB 3.8 nativo sin dependencias externas (`app/src/main/java/com/example/display/`)

- **`RfbClient.kt`:** Cliente binario puro en Kotlin sobre `java.net.Socket` compatible con RFB `3.3`, `3.7` y `3.8`:
  - Autenticación **`SEC_NONE`** y **`SEC_VNC_AUTH`** (cifrado DES ECB con inversión de bits por octeto según RFC 6143 usando `javax.crypto.Cipher` integrado en Android).
  - Negociación `SetPixelFormat` en 32 bpp little-endian (`ARGB_8888`) y `SetEncodings` (`Raw`, `CopyRect`, `DesktopSize`).
  - Decodificación incremental en `IntArray` compartible directamente con `Bitmap.setPixels(...)`, más captura de `ServerCutText` (portapapeles Linux -> Android) y redimensionamiento dinámico (`ENC_DESKTOP_SIZE`).
  - Envío en tiempo real de `PointerEvent` (clic izquierdo/derecho/arrastre traducidos proporcionalmente) y `KeyEvent` (teclas X11 `RfbKeySyms` + texto UTF-8/IME).
- **`DisplayModels.kt`:**
  - Detecta automáticamente binarios instalados en las capas COW del cartucho (`Xvnc`/`Xtigervnc`/`vncserver`, `fluxbox`/`openbox`/`xfce4-session`/`i3`, `xterm`/`lxterminal`/`st`).
  - Genera planes de instalación y arranque específicos por ecosistema (**Alpine `apk`**, **Debian/Ubuntu `apt`**, **Arch Linux ARM `pacman`**).

---

## 3. Interfaz Compose y flujo en `DisplayScreen.kt` + `KerneliaViewModel.kt`

- Nueva pestaña adaptativa **`Display`** (`KerneliaTab.DISPLAY` en `NavigationBar` y `NavigationRail`, `testTag("nav_display")`).
- **Diagnóstico de disponibilidad:** Muestra si `Xvnc`, el gestor de ventanas y `xterm` existen dentro del cartucho activo, con botón **"Instalar escritorio"** (ejecuta el instalador gestado con el overlay de progreso de Fase 6) y **"Arrancar :1"** (lanza `Xvnc :1 + fluxbox + xterm` y conecta por loopback `127.0.0.1:5901` automáticamente).
- **Conexión directa y visor interactivo:** Permite también conectarse manualmente a cualquier host/puerto/contraseña VNC; cuando está conectado, dibuja el *framebuffer* escalado con proporción original en un `Canvas`, traduce gestos de toque/arrastre a eventos de ratón X11, ofrece modo **Click Der**, atajos rápidos (`ESC`, `TAB`, `Ctrl+C`, flechas, `Enter`) y puente de teclado Android (`BasicTextField`).

---

## 4. Punto de reanudación (*Handoff* hacia dispositivo real y Fase 9)

### Pendiente validar en hardware ARM64 (`nubia NX729J` / Android 15)
1. En un cartucho Alpine (o Debian/Arch en Fase 7), abrir **Display** -> **Instalar escritorio** y comprobar la detección de `/usr/bin/Xvnc`, `/usr/bin/fluxbox` y `/usr/bin/xterm`.
2. Pulsar **"Arrancar :1"**, revisar `/tmp/xvnc.log` en **Archivos** si hubiera alguna syscall adicional requerida por `Xvnc` en Android 15, y verificar el renderizado interactivo de `fluxbox` + `xterm`.

### Próxima frontera sugerida (Fase 9)
- **Puente Wayland nativo (`wl_shm` + `AHardwareBuffer`) / Audio PipeWire-PulseAudio (`AudioTrack`):** Pasar directamente buffers de memoria compartida Wayland o audio TCP/Unix hacia Android sin compresión RFB para aceleración fluida de escritorio y multimedia.
