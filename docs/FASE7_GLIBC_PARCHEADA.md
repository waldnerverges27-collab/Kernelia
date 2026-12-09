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
| **1. En proceso (`scripts/parches/glibc/`)** | Parches fuente sobre GNU libc (`INTERNAL_SYSCALL_RAW`, `getcwd`, `ld-linux`) + biblioteca `libkpatch_glibc.so` compilada con toolchain GNU AArch64 (`glibc`), inyectable por `LD_PRELOAD` o sustitución COW de `/lib/*/libc.so.6`. | 🟡 Base fuente creada en `scripts/parches/glibc/` y script `scripts/build-glibc-arm64.sh` |
| **2. Cargador ELF64 (`libkexec.so`)** | Mapea `ET_EXEC`/`ET_DYN` + `PT_INTERP` (`/lib/ld-linux-aarch64.so.1` o `/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1`), inyecta `LD_LIBRARY_PATH` multiarch completo y `LD_PRELOAD=/lib/libkpatch_glibc.so` si existe en el cartucho. | ✅ Actualizado en `kexec.c` |
| **3. Supervisor `seccomp` (`kexec_vfs.c`)** | Blindaje `-ENOSYS` para `clone3`, `fchmodat2`, `openat2`, `rseq`, `pkey_*` y emulación de `fakeroot`/`/proc`/`uname` para binarios no modificados o estáticos. | ✅ Actualizado en `kexec_vfs.c` |
| **4. Detección multi-libc en App Kotlin** | `CartridgeRepository` identifica automáticamente `MUSL`, `GLIBC`, `HYBRID` o `NONE`, además del ecosistema (`apk`, `apt`, `pacman`) en los cartuchos. | ✅ Implementado y cubierto por tests |

> **Nota técnica importante de ABI:** A diferencia de `libkpty.so` y `libkexec.so` (compilados contra Bionic del Android NDK), cualquier `libc.so.6` parcheada o `libkpatch_glibc.so` **debe compilarse contra ABI GNU (`aarch64-linux-gnu-gcc`)** mediante `scripts/build-glibc-arm64.sh` en Linux x86_64/ARM64. Nunca mezclar objetos compilados contra Bionic dentro del espacio de direcciones de `ld-linux-aarch64.so.1`.

---

## 3. Hitos de la Fase 7

- [x] **7.1 Especificación e infraestructura nativa en `libkexec.so`:** soporte multiarch en `LD_LIBRARY_PATH`, detección `ld-linux-aarch64.so.1`, auto-inyección opcional de `libkpatch_glibc.so` y fallbacks `clone3` / `fchmodat2` / `pkey_*` en `kexec_vfs.c`.
- [x] **7.2 Detección de sabor `libc` (`musl` / `glibc` / `hybrid`) en cartuchos:** integración en repositorio y pruebas automatizadas junto con `apk`/`apt`/`pacman`.
- [x] **7.3 Kit de parches fuente `glibc` + script ARM64 (`scripts/parches/glibc/`):** interceptor VFS COW en C puro + guía y script de compilación cruzada para Debian/Ubuntu/Arch ARM64.
- [ ] **7.4 Validación en dispositivo real con rootfs Debian/Ubuntu y Arch ARM64:** compilar `libkpatch_glibc.so` / `glibc` parcheada en host Linux, desplegar en un clon COW e instalar paquetes reales con `apt-get` / `pacman` vía Terminal.
