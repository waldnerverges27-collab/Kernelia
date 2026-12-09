# Arquitectura Técnica y Registro de Progreso — Kernelia

Este documento sirve como referencia técnica completa y punto de reanudación (*handoff*) para continuar el desarrollo en GitHub o en futuras sesiones de trabajo sin perder contexto.

---

## 1. Hallazgos empíricos en dispositivo real (`nubia NX729J`, Android 15)

Se ejecutaron cuatro rondas de diagnóstico en hardware real (**RedMagic 8S Pro**, `nubia NX729J`, Android 15 / SDK 35, `targetSdk=36`, ABI `arm64-v8a`, dominio SELinux `u:r:untrusted_app:s0:c239,c257,c512,c768`, `/data` montado con `rw,nosuid,nodev,noatime`):

1. **Qué bloquea SELinux en Android 15 (`ERRNO 13 - Permission denied`):**
   - `execve()` sobre scripts o binarios dentro de `filesDir` (`app_data_file`).
   - `memfd_create()` + `execveat(..., AT_EMPTY_PATH)` (tanto `memfd_create` como `write` dan `0`, pero `execveat` da `13`).
   - `execve("/proc/self/fd/<fd>")` sobre un descriptor de memoria.
2. **Por qué el proyecto original reportaba siempre `13 (Permission denied)`:**
   - El `kpty.c` original intentaba `execve` en disco y luego hacía *fallback* automático a `memfd_create` + `execveat`, sobrescribiendo el `errno` original (que podía ser `ENOENT` si el symlink estaba roto o faltaba el binario) con el `13` inevitable del `memfd`.
   - Además faltaban `android:extractNativeLibs="true"` y `useLegacyPackaging = true` explícitos para garantizar ejecutables desempaquetados en `nativeLibraryDir`, y usaba `grantpt()` en lugar de `TIOCSPTLCK` + `TIOCGPTN`.
3. **Qué sí permite el kernel y SELinux en Android 15 (probado `100%` OK):**
   - Creación completa de PTY (`/dev/ptmx`, `ioctl(TIOCSPTLCK)`, `ioctl(TIOCGPTN)`, `open("/dev/pts/N")`, `fork()`, `setsid()`, `ioctl(TIOCSCTTY)`).
   - `execve()` directo de binarios **ELF64 AArch64 PIE (`ET_DYN`)** empaquetados en `nativeLibraryDir` (`apk_data_file` con `useLegacyPackaging = true` y `extractNativeLibs = true`): `libkprobe_exec.so` imprimió `KERNELIA_NATIVE_LIB_EXEC_OK`.
   - Permisos de memoria ejecutables (`PROT_EXEC`):
     - `anon_wx_mprotect` (`mmap RW` + `mprotect RX`) -> **`OK (ret=42)`**.
     - `anon_rwx_mmap` (`mmap RWX`) -> **`OK (ret=42)`**.
     - `filesdir_mmap_rx` (`mmap PROT_READ | PROT_EXEC` directo sobre fichero en `filesDir`) -> **`OK (ret=42)`**.
   - **Ejecución *userland* de ELF64 guardados en `filesDir`:** `libkexec.so` (en `nativeLibraryDir`) mapeó y ejecutó el ELF64 `kernelia_userland_hello.elf` almacenado en `filesDir`, devolviendo **`KERNELIA_USERLAND_ELF_OK`**.
   - **Instalación Alpine ARM64 y diagnóstico `PT_INTERP`:** Se verificó en dispositivo la extracción real de `/bin/busybox` (919 304 B, `ELF64 aarch64 ET_DYN`) y `/lib/ld-musl-aarch64.so.1` (723 480 B, `ELF64 aarch64 ET_DYN`). El cargador saltó al intérprete dinámico y completó `set_tid_address`, `brk`, `mmap`, `mprotect`, `getuid`, `getgid` y `rt_sigprocmask`.
   - **Bloqueo `seccomp-bpf` (`SIGSYS`, señal 31) y validación de `ptrace`:** `busybox` (compilado con `CONFIG_FEATURE_SUID`) invocó `setgid(10495)` (`x8=144`), que Android 15 `untrusted_app` bloquea con `SECCOMP_RET_TRAP` / `SIGSYS`. Se confirmó en `nubia NX729J` que el proceso padre puede adjuntarse por `ptrace` (`PTRACE_TRACEME` + `PTRACE_O_TRACESYSGOOD` + `PTRACE_GETREGSET`) sin `EPERM`. Al comprobar que `NT_ARM_SYSTEM_CALL = -1` sigue siendo atrapado por `secure_computing()` en ARM64, se cambió a redirección hacia `__NR_getpid` (`172`, siempre permitido y sin efectos secundarios) sobrescribiendo `x0` al salir de la syscall, más un *fallback* ante `SIGSYS`.
   - **Ejecución Alpine `PT_INTERP` + VFS + subproceso `execve` + `apk-tools` verificada en dispositivo:** `Prueba Alpine BusyBox (PT_INTERP ld-musl): OK -> 3.21.10 | apk-tools 2.14.13, compiled for aarch64. | KERNELIA_ALPINE_PT_INTERP_OK` en `nubia NX729J` (confirma carga de `ld-musl`, lectura virtual `/etc/alpine-release`, encadenamiento `busybox sh` -> `execve("/sbin/apk")` / `execve("/bin/echo")` vía `libkexec.so`, y enlazado dinámico multi-librería con `libapk`/`libssl`/`libcrypto`/`libz`).

---

## 2. Componentes nativos C/JNI (`app/src/main/cpp/`)

### `CMakeLists.txt`
Compila tres artefactos en `CMAKE_LIBRARY_OUTPUT_DIRECTORY` (por lo que Gradle los empaqueta en `lib/arm64-v8a/` y Android los extrae a `nativeLibraryDir`):
- `libkpty.so` (`SHARED`): Biblioteca JNI con la lógica PTY y sondas de diagnóstico.
- `libkprobe_exec.so` (`EXECUTABLE` PIE `-fPIE -pie`): Binario mínimo para validar `execve` + salida PTY desde `nativeLibraryDir`.
- `libkexec.so` (`EXECUTABLE` PIE `-fPIE -pie`, compilado desde `kexec.c` + `kexec_vfs.c`): Cargador *userland* ELF64 AArch64 con supervisor `ptrace` y VFS COW integrado.

### `kpty.c`
Funciones JNI expuestas bajo `com.example.pty.KptyNative`:
- `nativeLaunchPty(exePath, cwd, argv, envp, cols, rows) -> JSON`:
  - Abre PTY maestro/esclavo, realiza `fork()`, configura tamaño de ventana `TIOCSWINSZ`, redirige `stdin/stdout/stderr` y ejecuta `execve`.
  - Si falla, reporta el `errno` exacto de cada etapa (`open_ptmx`, `tiocsptlck`, `tiocgptn`, `open_slave`, `fork`, `execve_direct`, `memfd_create`, `execveat_memfd`, `execve_proc_fd`) sin enmascarar errores previos.
- `nativeReadPty`, `nativeWritePty`, `nativeResizePty`, `nativeClosePty`, `nativeWaitPidStatus`.
- `nativeProbeExec(exePath)`: sonda rápida paso a paso sin sesión persistente.
- `nativeProbeMemExec(filesDir)`: ejecuta 3 procesos hijo aislados por `fork()` probando `anon_wx_mprotect`, `anon_rwx_mmap` y `filesdir_mmap_rx` con código máquina AArch64 (`mov w0, #42; ret`).

### `kexec.c` y `kexec_vfs.c` (Cargador ELF64 + Supervisor VFS COW)
1. **Cargador ELF64 (`kexec.c`):**
   - Reserva el *span* `[min_vaddr, max_vaddr)` de `PT_LOAD`, aplica `R_AARCH64_RELATIVE`, limpia caché de instrucciones y aplica `mprotect` página a página.
   - Carga `PT_INTERP` (ej. `/lib/ld-musl-aarch64.so.1`) desde las capas COW del cartucho y construye el *stack* Linux ABI AArch64 (`argc`, `argv`, `envp` con `LD_LIBRARY_PATH` virtualizado `/lib:/usr/lib:/usr/local/lib` y vector auxiliar `AT_*`).
   - Acepta invocación encadenada `--kexec-bin <ruta_fisica> --kexec-vpath <ruta_virtual> -- <argv0> ...` y detecta `/proc/self/status` (`TracerPid != 0`) para no lanzar supervisores anidados tras `execve`.
   - Emite `faccessat(AT_FDCWD, "/__kernelia_guest_enter__", ...)` justo antes de saltar al código invitado para activar la virtualización únicamente sobre código Linux (sin interferir con `/system/bin/linker64`).
2. **Supervisor `ptrace` + VFS COW (`kexec_vfs.c`):**
    - **Escudo `seccomp`:** Redirige `fchown*`, `set*uid*`, `set*gid*`, `setgroups`, `syslog`, `sethostname`, `setdomainname` y `rseq` a `__NR_getpid` (`172`) y emula `x0` al salir; devuelve `-ENOSYS` seguro para `clone3`, `fchmodat2`, `openat2`, `pkey_*`, **`io_uring_{setup,enter,register}`**, **`landlock_{create_ruleset,add_rule,restrict_self}`**, **`memfd_secret`**, **`futex_waitv`** y `process_madvise`; y recupera ante cualquier `SIGSYS` inesperado con `-ENOSYS`.
   - **Virtualización de rutas, `chroot` y symlinks:** Resuelve rutas relativas (`cwd` / `dirfd`) y absolutas componente por componente entre `KERNELIA_UPPER`, `KERNELIA_LOWER` y *whiteouts* `.wh.*`, siguiendo enlaces simbólicos relativos y absolutos dentro del cartucho, mientras deja pasar rutas nativas de Android (`/system`, `/data`, `/proc`, `/sys`, `/dev/null|ptmx|pts|urandom`). Soporta **`__NR_chroot` virtual por proceso (`virtual_chroot` heredado en `fork`/`clone`/`execve`)** ajustando `getcwd` y `readlinkat(/proc/self/exe)`. Además normaliza con `realpath()` las rutas crudas (`raw_*`) y canónicas en `KexecSupervisorConfig` para resolver alias del kernel como `/data/user/0/...` frente a `/data/data/...`.
   - **Virtualización `/proc` y dispositivos:** Sintetiza `/proc/mounts`, `/proc/self/mounts`, `/proc/*/mountinfo` y `/proc/filesystems` (`.kexec_filesystems`), además de `/proc/{stat,uptime,loadavg,version,meminfo,cpuinfo}` cuando el acceso del host falla en `.kexec_*`. En `__NR_mknodat` bajo `KERNELIA_FAKE_ROOT=1`, crea nodos virtuales vacíos para dispositivos de bloque/carácter (`S_ISCHR`/`S_ISBLK`) de forma que `dpkg`, `tar` y `pacman` no fallen por `-EPERM`, y valida existencia VFS real en `__NR_fchownat` (`0` o `-ENOENT`).
   - **Operaciones COW en tiempo real:** *Copy-up* automático en `openat` de escritura/truncado, `truncate`, `utimensat`, `fchmodat`, `linkat` y `renameat`; creación de `.wh.*` en `unlinkat` cuando el elemento existe en `lower`; `getdents64` fusionado (`upper` + `lower` filtrando `.wh.*`) y `getcwd` virtualizado.
   - **Encadenamiento `execve`/`execveat`:** Intercepta `execve`, `execveat` y llamadas a `/proc/self/exe` (clave en BusyBox), resuelve scripts *shebang* (`#!`) y reescribe la llamada hacia `libkexec.so --kexec-bin ... --kexec-vpath ...` usando memoria segura bajo `regs.sp` y preservando `x1..x4` al salir.
   - **Modo `KERNELIA_FAKE_ROOT=1`:** Emula `uid/euid/gid/egid = 0` en syscalls y vector auxiliar `auxv` para habilitar gestores de paquetes (`apk`, `dpkg`/`apt`, `pacman`) sin acceso `root`.

---

## 3. Capa Kotlin: Cartuchos COW e Instalador Multi-Distro

### `CartridgeRepository.kt`
- **Cartucho base (`base-0.1.0`):** ubicado en `<filesDir>/kernelia/cartuchos/base-0.1.0/rootfs` (genera automáticamente `/etc/resolv.conf` con `8.8.8.8`/`1.1.1.1`, `/etc/hosts` y actualiza `/etc/profile` si falta `/sbin:/usr/sbin` en `PATH` para que las shells interactivas `sh -il` encuentren `apk`).
- **Clones COW (`instancias/<id>/upper`) y cartuchos `distro-cow` aislados:**
  - Si un `.tar.gz`/`.tar.xz`/`.tar` importado (local o por URL personalizada) contiene un *rootfs* Linux completo (`Debian`, `Ubuntu`, `Arch`, `Alpine`, sin *whiteouts* `.wh.*`), `CartridgeRepository.promoteUpperToStandaloneDistroRootfs` lo aísla en `instancias/<id>/rootfs` como capa `lower` dedicada (`mode = "distro-cow"`, etiqueta **`DISTRO AISLADA`** en UI) con una capa `upper` limpia, evitando que `base-0.1.0` contamine a la distribución importada.
  - Al clonar desde un cartucho `distro-cow`, los hijos heredan el mismo `lowerPath`; y al eliminar el padre, el motor reubica de forma transparente el `rootfs` hacia un clon dependiente.
  - Identidad visible del sistema (`distroSummary`): lee `PRETTY_NAME`/`NAME` de `/etc/os-release`, `/etc/alpine-release` o `/etc/debian_version` y la muestra en cada tarjeta de **Cartuchos**.
  - Lectura combinada con **resolución `usr-merge`**: recorre componente por componente `upper` + `lower` + *whiteouts* `.wh.*` y sigue symlinks intermedios (ej. `/bin -> usr/bin` en Debian 12+/Ubuntu/Arch cuando el binario modificado vive en `upper/usr/bin`).
  - Escritura (*copy-up*): toda modificación en un clon se guarda exclusivamente en `upper` sin alterar la base.
- **Compatibilidad multi-distro (`ensureDistroCompatibilityFiles`, `clearPackageCache` y `buildEnvironment`):**
  - Configura `LANG=C.UTF-8`, `LC_ALL=C.UTF-8`, `TMPDIR=/tmp` y crea `/tmp`, `/var/tmp`, `/dev/shm` y `/run` en el cartucho.
  - En cartuchos **APT/Debian/Ubuntu**, crea los directorios de estado (`var/lib/apt/lists/partial`, `var/cache/apt/archives/partial`, `var/lib/dpkg/{updates,info}`, `var/log/apt`), escribe automáticamente `/etc/apt/apt.conf.d/99kernelia-rootless.conf` (`APT::Sandbox::User "root";` + `DPkg::Options { "--force-unsafe-io"; };`), detecta tanto `/etc/apt/sources.list` como archivos **DEB822** (`/etc/apt/sources.list.d/{debian,ubuntu}.sources`) e indexa la caché `/var/lib/apt/lists/*_Packages` en el catálogo.
  - En cartuchos **Arch/Pacman**, crea `/var/lib/pacman/sync`, `/var/cache/pacman/pkg`, `/var/log`, inyecta `DisableSandbox` comentando `DownloadUser` en `/etc/pacman.conf` y ofrece *presets* rápidos de *mirrors* Arch Linux ARM en `/etc/pacman.d/mirrorlist`.
  - En cartuchos **`glibc`**, garantiza un `/etc/nsswitch.conf` funcional (`files dns`) si falta o si depende exclusivamente de `systemd-resolved`.
  - Limpia caché de paquetes según ecosistema (`/var/cache/apt/archives`, `/var/cache/pacman/pkg`, `/var/cache/apk`) y adapta perfiles rápidos, catálogo y distintivos (`WORLD` / `EXPLÍCITO`) en `AlpinePackageParser` y `PackagesTabs`.
- **Resolución de shell (`preferredShellExecutable` + `preferredVirtualShellPath`):**
  1. Si el usuario solicita `bash` (o si el cartucho usa `glibc` / `apt` / `pacman`), prioriza las shells nativas del cartucho (`/bin/bash`, `/usr/bin/bash`, `/bin/dash`, `/usr/bin/dash`, `/bin/sh`, `/usr/bin/sh`) pasando su `virtualExePath` a `libkexec.so`.
  2. En cartuchos Alpine / Base `musl`, prioriza `nativeLibraryDir/libbusybox.so` si existe o `/bin/busybox` / `/bin/sh`.
  3. Último recurso: `/system/bin/sh`.

### `AlpineRootfsInstaller.kt` y `CartridgeArchive.kt`
- Consulta `https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/aarch64/latest-releases.yaml` (parser propio sin dependencias externas) o importa archivos locales / URLs personalizadas directamente en cartuchos `distro-cow` aislados (`importRootfsFromUrlToClone`).
- Descarga con barra de progreso y verifica integridad **SHA-256**.
- Extrae **`.tar.gz`, `.tar.xz` (`org.tukaani:xz`) y `.tar`** con autodetección por *magic bytes* sobre parser POSIX USTAR + PAX (`x`/`g`) + GNU LongName (`L`/`K`):
  - Valida estrictamente rutas relativas para impedir *path traversal* (`..`).
  - Convierte symlinks absolutos del archivo (ej. `/bin/busybox`) en enlaces simbólicos **relativos dentro del `rootfs`** para que tanto Android (`Os.stat` / `kexec`) como el árbol virtual Linux los resuelvan correctamente.
  - Resiliencia para tarballs reales Debian/Ubuntu/Arch: fuerza permisos de propietario (`rwx` en directorios `0555`/`0500`, `rw` en archivos), materializa directorios destino de symlinks *usr-merge* emitidos antes de orden (`bin -> usr/bin`) y difiere la creación de *hardlinks* hasta extraer su archivo destino.

### Terminal directa y portapapeles (`TerminalScreen.kt` y `Vt100Emulator.kt`)
- **Escritura directa en el viewport:** Se eliminó el cuadro de texto separado; tocar cualquier parte de la terminal enfoca un puente `BasicTextField` transparente con búfer centinela (`TERMINAL_INPUT_SENTINEL`) y maneja tanto IME de Android (*composing*, autocorrección, `Backspace`, `Enter`) como teclados físicos (`Tab`, `Esc`, flechas, `Ctrl+letra` y `Ctrl+Shift+V`), manteniendo el orden estricto mediante un dispatcher secuencial (`limitedParallelism(1)`).
- **Copiar y pegar:** El texto renderizado está envuelto en `SelectionContainer` para selección táctil con pulsación larga, además de botones dedicados **Copiar** (usando `TerminalSnapshot.toPlainText()`) y **Pegar** en la barra rápida junto al icono de teclado en la barra superior (`android:windowSoftInputMode="adjustResize"`).

---

## 4. Progreso de fases recientes (Fase 6 completada -> Fase 7: `glibc` parcheada)

- **Fase 6 (Completada):** Centro de paquetes COW multi-ecosistema (`apk`, `apt`, `pacman`), lectura de `/etc/apk/world` y archivos comprimidos `APKINDEX.*.tar.gz`, perfiles rápidos, selector de *mirrors* y canal `@testing`, además de limpieza selectiva de `/var/cache/apk` y endurecimiento de `AT_RANDOM` / `/proc/{meminfo,cpuinfo}` / `close_range`.
- **Fase 7 (En progreso — previa al soporte gráfico Fase 8):** Capa **`glibc` parcheada y compatibilidad multi-distro** (`Debian` / `Ubuntu` / `Arch Linux ARM` / `Fedora` sin `chroot`). Ver diseño completo en [`docs/FASE7_GLIBC_PARCHEADA.md`](FASE7_GLIBC_PARCHEADA.md) y kit fuente en `scripts/parches/glibc/`.
  1. **Ya implementado:** `virtual_chroot` en `kexec_vfs.c`, `/proc/mounts`, `mountinfo` y `/proc/filesystems` sintéticos, `mknodat` virtual, validación VFS en `fchownat` + blindaje `-ENOSYS` (`clone3`, `fchmodat2`, `openat2`, `pkey_*`, `landlock_*`, `io_uring_*`, `memfd_secret`, `futex_waitv`), búsqueda multiarch de `libkpatch_glibc.so` en `kexec.c`, interceptor COW C completo en `kernelia_glibc_cow.c`, extractor `.tar.xz`/`.tar.gz`/`.tar` resiliente con descarga/importación directa en **`distro-cow`** (`DISTRO AISLADA`), soporte **DEB822 `.sources` + catálogo APT cacheado**, **Pacman `DisableSandbox` + *mirrors* Arch ARM**, `/dev/shm` + `distroSummary`, resolución `usr-merge` COW, shells `bash`/`dash`/`sh`, `C.UTF-8`/`TMPDIR`, caché/bundles por ecosistema y configuración automática APT/`nsswitch.conf`.
  2. **Pendiente validación en hardware:** Compilar `libkpatch_glibc.so` / `glibc` parcheada en host Linux con `scripts/build-glibc-arm64.sh`, importar rootfs Debian/Ubuntu/Arch `.tar.xz` y validar `apt-get` / `pacman` reales sobre dispositivo ARM64.
- **Fase 8 (Futura):** Soporte gráfico opcional (Wayland / Xwayland / Termux-X11).

---

## 5. Pruebas automatizadas actuales

- `app/src/test/java/com/example/KerneliaCoreTest.kt`:
  - Ciclo completo COW (lectura `LOWER`, escritura `COPY_UP`, borrado `.wh.*`, `resetCloneUpper` sin tocar la base, directorios opacos `.wh..wh..opq` incluido opaco en raíz).
  - Aislamiento **`distro-cow`** en rootfs importados (`.tar.xz` Debian sin filtración de Alpine `base-0.1.0`, herencia de `lowerPath` al clonar y reubicación segura al eliminar el cartucho padre).
  - Resolución COW **`usr-merge`** (`/bin -> usr/bin`), detección de `bash` multi-distro, perfiles/caché (`apk`/`apt`/`pacman`), fuentes **DEB822** (`ubuntu.sources`) + catálogo APT (`_Packages`), inyección **`DisableSandbox`** + *mirrorlist* Arch ARM, identidad `/etc/os-release` y provisión automática de `99kernelia-rootless.conf` / `nsswitch.conf` / `/dev/shm` / `LANG=C.UTF-8`.
  - Migración segura de `busybox` a `busybox.anterior`.
  - Validación de reportes `LaunchReport` y `MemExecProbeEntry`.
  - Emulador `Vt100Emulator` (UTF-8 partido entre chunks, `resize`, alt-screen `?1049h`, xterm-256 y DECCKM).
  - Generador ELF64 `Arm64ElfBuilder`.
  - Parser `latest-releases.yaml` de Alpine, extractor **`.tar.gz` y `.tar.xz`** (directorios `0555`, symlinks *usr-merge* emitidos antes de su destino, *hardlinks* diferidos, symlinks absolutos normalizados, rechazo de *path traversal* `../`) y exportación/importación de clones COW (`CartridgeArchive`).
- `app/src/test/java/com/example/ExampleRobolectricTest.kt`:
  - Flujo UI completo con Compose + Robolectric: clonar cartucho COW, navegar por **Cartuchos**, **Archivos**, **Diagnóstico** y **Terminal**.
