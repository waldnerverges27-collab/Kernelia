# Fase 7 — Motor `glibc` Parcheada y Compatibilidad Multi-Distro (Debian / Ubuntu / Arch)

> **Decisión arquitectónica original de Kernelia:** Para ejecutar ecosistemas basados en **GNU libc (`Debian`, `Ubuntu`, `Arch Linux ARM`, `Fedora`)** sin `root`, sin `chroot` y sin sobrecarga por cada syscall de `ptrace`, se replica sobre **glibc** la misma técnica de **raíz virtual COW (`KERNELIA_ROOT`, `KERNELIA_LOWER`, `KERNELIA_UPPER`, whiteouts `.wh.*`)** aplicada originalmente a **musl libc**.

---

## 1. Por qué `glibc` requiere su propia fase antes de Wayland/X11 (Fase 8)

Las distribuciones de escritorio y sus dependencias gráficas (`mesa`, `wayland`, `xwayland`, `pulseaudio`, `pipewire`, `apt`, `pacman`, `python3`, `nodejs`) asumen un entorno GNU/Linux estándar con:

1. **Rutas multiarch y caché dinámica distinta a `musl`:**
   - Debian/Ubuntu utilizan `/lib/aarch64-linux-gnu/` y `/usr/lib/aarch64-linux-gnu/`.
   - Arch/Fedora utilizan `/usr/lib/` y `/lib64/`.
   - `ld-linux-aarch64.so.1` lee `/etc/ld.so.cache`, `/etc/ld.so.preload` y rutas `DT_RPATH`/`DT_RUNPATH` antes de invocar `main()`.
2. **Syscalls modernas de `glibc 2.34+` frente a `seccomp-bpf` en Android 13–15:**
   - `clone3` (`435` en AArch64): `pthread_create`, `fork` y `posix_spawn` requieren respuesta `-ENOSYS` si Android seccomp la bloquea, para retroceder de forma segura a `clone()`.
   - `rseq` (`293`): inicialización TLS de hilos requiere `-ENOSYS` controlado.
   - `fchmodat2` (`452`) y `openat2` (`437`): herramientas GNU modernas (`coreutils`, `dpkg`, `tar`) necesitan `-ENOSYS` para retroceder a `fchmodat` / `openat`.
   - `pkey_alloc` / `pkey_free` / `pkey_mprotect`: motores JIT/OpenSSL en `glibc` esperan `-ENOSYS` si el kernel/sandbox no permite MPK.
3. **Resolución DNS, NSS y locales sin daemons del host:**
   - En Android no existen `systemd-resolved`, `/run/nscd/socket` ni `avahi`. Una `glibc` adaptada debe resolver directamente `/etc/hosts` y `/etc/resolv.conf` del cartucho COW (`nss_files` + `nss_dns`) ignorando `getpwuid` de Bionic.
4. **Rendimiento sin cuello de botella `ptrace` en operaciones frecuentes:**
   - Compiladores, gestores de paquetes (`apt`, `dpkg`, `pacman`) y runtimes gráficos ejecutan decenas de miles de `openat`/`newfstatat`/`faccessat`/`getdents64`. Al resolver la vista COW **en proceso dentro de `libc.so.6` / `libkpatch_glibc.so`** (exactamente como `musl` en Fase 2), el acceso a disco opera a velocidad nativa.

---

## 2. Arquitectura dual: `glibc` parcheada + respaldo `libkexec.so`

| Capa | Función | Estado |
|---|---|---|
| **1. En proceso (`scripts/parches/glibc/`)** | Parches fuente sobre GNU libc (`INTERNAL_SYSCALL_RAW`, `getcwd`, `ld-linux`) + biblioteca `libkpatch_glibc.so` compilada con toolchain GNU AArch64 (`glibc`), con interposición COW completa (`open`/`openat`/`open64`/`openat64`, `stat`/`lstat`/`fstatat`, `access`/`faccessat`, `readlink`/`readlinkat`, `mkdir`/`mkdirat`, `unlink`/`unlinkat`/`rmdir` con whiteouts `.wh.*`, `rename`/`renameat` con copy-up, `symlink`/`chmod`/`chown` con `fakeroot`, `getcwd` y `get*id`). | ✅ C completo listo para compilar con `scripts/build-glibc-arm64.sh` |
| **2. Cargador ELF64 (`libkexec.so`)** | Mapea `ET_EXEC`/`ET_DYN` + `PT_INTERP` (`/lib/ld-linux-aarch64.so.1` o `/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1`), inyecta `LD_LIBRARY_PATH` multiarch completo y `LD_PRELOAD` multiarch (`/lib`, `/lib/aarch64-linux-gnu`, `/usr/lib`) para `libkpatch_glibc.so` si existe en el cartucho. | ✅ Actualizado en `kexec.c` |
| **3. Supervisor `seccomp` + VFS (`kexec_vfs.c`)** | Blindaje `-ENOSYS` para `clone3`, `fchmodat2`, `openat2`, `rseq`, `pkey_*`, **`landlock_*`**, **`io_uring_*`**, **`memfd_secret`**, **`futex_waitv`** y `process_madvise`, emulación `fakeroot` en `fchown`/`fchownat` (con validación VFS `0`/`-ENOENT`) y `uname`, **`__NR_chroot` virtual por proceso (`virtual_chroot` heredado en `fork`/`clone`/`execve`)**, **síntesis de `/proc/mounts`, `/proc/*/mountinfo` y `/proc/filesystems`**, y **nodos de dispositivo virtuales en `__NR_mknodat`** (`S_ISCHR`/`S_ISBLK`) para `dpkg`/`tar`/`pacman`. | ✅ Actualizado en `kexec_vfs.h` y `kexec_vfs.c` |
| **4. Capa Kotlin multi-distro (`CartridgeRepository` + `AlpineRootfsInstaller`)** | Detección `MUSL`/`GLIBC`/`GLIBC_PATCHED`/`NONE`, ecosistemas `apk`/`apt`/`pacman` e identidad `/etc/os-release` (`distroSummary`) por cartucho; aislamiento **`distro-cow`** (`DISTRO AISLADA` en UI) automático al importar o descargar por URL rootfs `.tar.gz`/`.tar.xz`/`.tar` (con permisos `rwx` seguros, *usr-merge* desordenado y *hardlinks* diferidos); **resolución COW `usr-merge`** (`/bin -> usr/bin`); shells `bash`/`dash`/`sh`; **DEB822 `.sources` + caché APT `_Packages`**; **Pacman `DisableSandbox` + *mirrors* Arch ARM**; `/dev/shm` + `LANG=C.UTF-8`/`TMPDIR=/tmp` + `APT::Sandbox::User "root"` (`--force-unsafe-io`) + `/etc/nsswitch.conf`. | ✅ Implementado y cubierto por tests |

> **Nota técnica importante de ABI:** A diferencia de `libkpty.so` y `libkexec.so` (compilados contra Bionic del Android NDK), cualquier `libc.so.6` parcheada o `libkpatch_glibc.so` **debe compilarse contra ABI GNU (`aarch64-linux-gnu-gcc`)** mediante `scripts/build-glibc-arm64.sh` en Linux x86_64/ARM64. Nunca mezclar objetos compilados contra Bionic dentro del espacio de direcciones de `ld-linux-aarch64.so.1`.

---

## 3. Hitos de la Fase 7

- [x] **7.1 Especificación e infraestructura nativa en `libkexec.so`:** soporte multiarch en `LD_LIBRARY_PATH`, detección `ld-linux-aarch64.so.1`, auto-inyección multiarch de `libkpatch_glibc.so`, fallbacks `-ENOSYS` (`clone3`, `fchmodat2`, `openat2`, `pkey_*`, `landlock_*`, `io_uring_*`, `memfd_secret`, `futex_waitv`), `fchown*` fakeroot con validación VFS en `fchownat`, `chroot` virtual, `/proc/mounts`/`mountinfo`/`filesystems` sintéticos y `mknodat` virtual en `kexec_vfs.c`.
- [x] **7.2 Aislamiento `distro-cow`, `.tar.xz`, `usr-merge` y runtime multi-distro en Kotlin:** extracción resiliente de archivos `.tar.xz`/`.tar.gz`/`.tar` (directorios `0555`, symlinks *usr-merge* previos y *hardlinks* diferidos), descarga directa por URL a cartuchos aislados `distro-cow` (`DISTRO AISLADA`), resolución de symlinks `usr-merge` en capas COW, soporte **DEB822 `.sources` + catálogo APT cacheado**, **Pacman `DisableSandbox` + *mirrors* Arch ARM**, `/dev/shm` e identidad `/etc/os-release` (`distroSummary`), selección nativa de `bash`/`dash`/`sh` con `virtualExePath`, perfiles rápidos/caché por ecosistema, locales `C.UTF-8` y mitigación de *sandbox* APT / `nsswitch.conf`.
- [x] **7.3 Kit de parches fuente `glibc` completo (`scripts/parches/glibc/`):** interceptor VFS COW completo en C puro + script de compilación cruzada ARM64.
- [ ] **7.4 Validación en dispositivo real con rootfs Debian/Ubuntu y Arch ARM64:** compilar `libkpatch_glibc.so` / `glibc` parcheada en host Linux, importar un rootfs `.tar.xz` en un clon COW e instalar paquetes reales con `apt-get` / `pacman` vía Terminal.

