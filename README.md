# Kernelia — Entorno Linux Nativo sin Root para Android

**Kernelia** es un entorno Linux nativo para Android (arm64-v8a) sin requerir permisos `root`, sin `chroot` y sin `PRoot`, construido en **Kotlin + Jetpack Compose + Motor nativo C/JNI** con arquitectura de **cartuchos Copy-on-Write (COW)** (`lower` compartido de solo lectura + `upper` editable + *whiteouts* `.wh.*`).

---

## Estado actual (Verificado en dispositivo real + JVM/Robolectric)

Pruebas empíricas realizadas en hardware real (**RedMagic 8S Pro / `nubia NX729J` · Android 15 / API 35 · `targetSdk=36` · `arm64-v8a`**):

| Capacidad | Estado | Evidencia / Mecanismo |
|---|---|---|
| Pseudoterminal PTY completo (`/dev/ptmx`, `TIOCSPTLCK`, `TIOCGPTN`, `fork`, `setsid`, `TIOCSCTTY`) | ✅ **Verificado** | `errno 0` en todas las etapas (`libkpty.so`) |
| Shell interactiva PTY con `/system/bin/sh` | ✅ **Verificado** | `KERNELIA_PTY_OK` (`uid=10495`) |
| Ejecución directa de binarios PIE propios en `nativeLibraryDir` | ✅ **Verificado** | `libkprobe_exec.so` -> `KERNELIA_NATIVE_LIB_EXEC_OK` |
| Ejecución en memoria `PROT_EXEC` (`mmap`/`mprotect` sobre anónimo y `filesDir`) | ✅ **Verificado** | `anon_wx_mprotect`, `anon_rwx_mmap`, `filesdir_mmap_rx` (`ret=42`) |
| Cargador *userland* ELF64 (`libkexec.so`) ejecutando binarios ELF64 almacenados en `filesDir` | ✅ **Verificado** | `KERNELIA_USERLAND_ELF_OK` (salta el bloqueo `ERRNO 13` de `app_data_file`) |
| Cargador ELF64 con soporte `PT_INTERP` (`ld-musl-aarch64.so.1`) y escudo `ptrace` anti-`seccomp` | ✅ **Verificado** | Confirmado en `NX729J`: `Prueba Alpine BusyBox (PT_INTERP ld-musl): OK -> KERNELIA_ALPINE_PT_INTERP_OK` |
| Motor VFS COW + encadenamiento `execve` / *shebangs* `#!` + `fakeroot` (`kexec_vfs.c`) | ✅ **Verificado** | Verificado en `NX729J`: lectura COW (`/etc/alpine-release` -> `3.21.10`), subprocesos (`/bin/echo`) y carga multi-librería dinámica (`apk-tools 2.14.13, compiled for aarch64.`) |
| Instalador Alpine Linux ARM64 (`minirootfs`) + extractor USTAR/PAX `.tar.gz` en Kotlin puro | ✅ **Verificado** | Descarga y extracción confirmadas en `NX729J` (`busybox` 919 304 B y `ld-musl-aarch64.so.1` 723 480 B `ELF64`) |
| Sistema de cartuchos COW (`base-0.1.0`, clones aislados, copy-up, `.wh.*`) y editor | ✅ **Verificado** | Tests unitarios + Robolectric Compose UI |
| Visor de archivos con botón **Ejecutar con `kexec`** en binarios ELF64 | ✅ **Implementado** | Disponible en la pestaña **Archivos** |

---

## Arquitectura del proyecto

```text
├── app/src/main/
│   ├── cpp/
│   │   ├── CMakeLists.txt           # Compila libkpty.so (JNI), libkprobe_exec.so y libkexec.so
│   │   ├── kpty.c                   # Motor PTY nativo, aislamiento estricto de errno y probes PROT_EXEC
│   │   ├── kexec.c                  # Cargador userland ELF64 aarch64 (ET_EXEC/ET_DYN + PT_INTERP + auxv)
│   │   ├── kexec_vfs.h / kexec_vfs.c # Supervisor ptrace: escudo seccomp, VFS COW, getdents64, fakeroot y execve -> libkexec.so
│   │   └── kprobe_exec.c            # Sonda PIE en nativeLibraryDir
│   └── java/com/example/
│       ├── MainActivity.kt          # Navegación adaptativa (NavigationBar / NavigationRail)
│       ├── KerneliaViewModel.kt     # Estado MVVM, sesiones PTY, instalación Alpine y ejecución ELF
│       ├── cartridge/
│       │   ├── CartridgeModels.kt
│       │   ├── CartridgeRepository.kt     # Motor COW cero capas (lower/upper/.wh.*)
│       │   └── AlpineRootfsInstaller.kt   # Descarga Alpine aarch64 (SHA-256) + parser TAR/PAX .tar.gz
│       ├── pty/
│       │   ├── KptyNative.kt        # Bindings JNI
│       │   ├── PtyModels.kt         # Reportes paso a paso y métricas de diagnóstico
│       │   ├── PtySession.kt        # AndroidShellLauncher (libkexec.so / libbusybox.so / fallback)
│       │   ├── Arm64ElfBuilder.kt   # Generador ELF64 aarch64 mínimo para pruebas
│       │   └── DeviceDiagnostics.kt # Suite de pruebas de syscalls, memoria y Alpine PT_INTERP
│       ├── terminal/
│       │   └── Vt100Emulator.kt     # Emulador ANSI/VT100 + UTF-8 incremental + scrollback
│       └── ui/screens/
│           ├── CartridgesScreen.kt  # Tarjeta Alpine ARM64, gestión de cartuchos y clones COW
│           ├── TerminalScreen.kt    # Terminal interactiva con barra de teclas CTRL/ALT/flechas
│           ├── FilesScreen.kt       # Explorador COW, editor copy-up y ejecución ELF64 con kexec
│           └── DiagnosticsScreen.kt # Inspección hardware/SELinux/syscalls y botón "Copiar reporte"
├── docs/
│   └── ARQUITECTURA_Y_PROGRESO.md   # Documentación técnica detallada para continuar en nuevas sesiones
├── DIAGNOSTICO_Y_SOLUCION.md        # Registro de los 4 reportes reales y causa raíz del errno 13
└── README.md                        # Este archivo
```

---

## Compilación y pruebas

### Requisitos
- Android SDK (compileSdk/targetSdk 36, minSdk 24), NDK / CMake (para `arm64-v8a` / `armeabi-v7a` / `x86_64`), JDK 17.
- Sin acceso necesario a claves API ni servicios externos privados.

### Comandos Gradle
```bash
# Ejecutar todos los tests unitarios y pruebas de UI Robolectric en JVM
./gradlew :app:testDebugUnitTest

# Compilar APK Debug
./gradlew :app:assembleDebug
```

El APK generado queda en `app/build/outputs/apk/debug/app-debug.apk`.

---

## Cómo probar en dispositivo real vía ADB

1. Instala el APK en tu teléfono (`adb install -r app-debug.apk`).
2. Abre **Kernelia**.
3. En la pestaña **Cartuchos**, pulsa **"Instalar Alpine ARM64"** para descargar e instalar el `minirootfs` oficial de Alpine Linux `aarch64` en `base-0.1.0`.
4. Abre la pestaña **Diagnóstico**, pulsa **"Ejecutar diagnóstico"** y comprueba la línea:
   `Prueba Alpine BusyBox (PT_INTERP)`
   (Puedes usar **"Copiar reporte"** para compartir el resultado exacto en una próxima sesión).
5. Abre **Terminal** en un cartucho para probar la shell con `libkexec.so`, o ve a **Archivos -> `/bin`** y pulsa el botón de ejecución junto a `busybox`.

---

## Hoja de ruta (Fases)

1. **Fase 1 — Motor PTY nativo sin errores ocultos (`libkpty.so`)** ✅ Completada.
2. **Fase 2 — Cartuchos COW (`lower`/`upper`/`.wh.*`) + Emulador VT100 + UI Compose** ✅ Completada.
3. **Fase 3 — Bypass de `ERRNO 13` con cargador *userland* ELF64 (`libkexec.so`)** ✅ Verificada en hardware Android 15.
4. **Fase 4 — Soporte `PT_INTERP` (`ld-musl-aarch64.so.1`) e instalador Alpine ARM64** ✅ Verificada en hardware (`KERNELIA_ALPINE_PT_INTERP_OK`).
5. **Fase 5 — Virtualización VFS COW en tiempo real + encadenamiento de subprocesos `execve` (`kexec_vfs.c`)** ✅ Verificada en hardware (`3.21.10 | apk-tools 2.14.13 | KERNELIA_ALPINE_PT_INTERP_OK`).
6. **Fase 6 — Repositorios de paquetes (`apk` / `pacman` / `apt`) sobre capas COW** ✅ Completada: centro de paquetes por pestañas (**Instalados**, **Catálogo**, **Repositorios**), lector `APKINDEX.*.tar.gz`, seguimiento `/etc/apk/world`, perfiles rápidos, selector de *mirrors* y canales, detección multi-ecosistema y suite automatizada.
7. **Fase 7 — Capa `glibc` parcheada (`libc.so.6` / `ld-linux-aarch64`) y compatibilidad multi-distro sin `chroot`** 🟡 En desarrollo: infraestructura multiarch y fallbacks `clone3`/`fchmodat2`/`pkey_*` en `libkexec.so` + detección de sabor `libc` (`musl`/`glibc`) + parches y script cruzado GNU en [`docs/FASE7_GLIBC_PARCHEADA.md`](docs/FASE7_GLIBC_PARCHEADA.md). Pendiente validación empírica en dispositivo con rootfs Debian/Ubuntu/Arch ARM64.
8. **Fase 8 — Soporte gráfico opcional (Wayland / Xwayland / Termux-X11)** 🔜 Futuro.

Para más detalles técnicos de cada capa y la hoja de ruta extendida, consulta [`docs/ARQUITECTURA_Y_PROGRESO.md`](docs/ARQUITECTURA_Y_PROGRESO.md) y [`docs/FASE7_GLIBC_PARCHEADA.md`](docs/FASE7_GLIBC_PARCHEADA.md).
