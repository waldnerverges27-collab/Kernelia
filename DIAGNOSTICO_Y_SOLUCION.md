# Diagnóstico y solución del error `13 (Permission denied)` en Kernelia

## 1. Evidencia empírica completa en RedMagic 8S Pro (`nubia NX729J`, Android 15)

Resultados verificados directamente en el dispositivo (`reporte_004cdfd3.txt`, `reporte_826eb434.txt`, `reporte_f5539a26.txt` y `reporte_a0143642.txt`):

- **Dispositivo:** `nubia NX729J` · Android 15 (API 35) · ABI `arm64-v8a` · `targetSdk=36`
- **Dominio SELinux:** `u:r:untrusted_app:s0:c239,c257,c512,c768`
- **Montaje `/data`:** `[rw,nosuid,nodev,noatime]`
- **PTY completo (`/dev/ptmx` → `TIOCSPTLCK` → `TIOCGPTN` → `/dev/pts/N` → `fork` → `setsid` → `TIOCSCTTY`):** **OK (0)**
- **Salida PTY real con `/system/bin/sh`:** `OK -> KERNELIA_PTY_OK | uid=10495(u0_a495) ...`
- **Salida PTY real con binario ARM64 PIE propio en `nativeLibraryDir` (`libkprobe_exec.so`):** `OK -> KERNELIA_NATIVE_LIB_EXEC_OK` (`execve_direct = OK (0)`)
- **Cargador *userland* ELF64 (`libkexec.so`, 13 528 B, `ELF64 aarch64 ET_DYN`) ejecutando un binario ELF64 guardado en `filesDir`:** **`OK -> KERNELIA_USERLAND_ELF_OK`**
- **Ejecución en memoria (Userland ELF / `PROT_EXEC`):**
  - `anon_wx_mprotect` (`mmap RW` + `mprotect RX`): **`OK (ret=42)`**
  - `anon_rwx_mmap` (`mmap RWX`): **`OK (ret=42)`**
  - `filesdir_mmap_rx` (`mmap PROT_READ | PROT_EXEC` sobre archivo en `filesDir`): **`OK (ret=42)`**
- **Vías bloqueadas por SELinux (`ERRNO 13 / Permission denied`):**
  - `execve_direct` en `filesDir` (`app_data_file`)
  - `memfd_create` + `execveat_memfd`
  - `execve("/proc/self/fd/...")`

## 2. Causa raíz del error `13 (Permission denied)` en el proyecto previo

1. El proyecto anterior intentaba `execve` seguido de `memfd_create` + `execveat` + `/proc/self/fd` sin aislar el `errno` de cada paso. En Android 15, `memfd`/`/proc/self/fd` siempre fallan con `ERRNO 13`, ocultando el fallo real del primer intento.
2. En el primer proyecto (`kpty.c`) además se dependía de `grantpt()` y faltaba `android:extractNativeLibs="true"` explícito junto con diagnóstico de formato ELF (`ET_DYN` PIE vs `ET_EXEC`).

## 3. Arquitectura validada para Linux nativo y paquetes de distribuciones

Con estas pruebas quedan demostradas las dos piezas necesarias para ejecutar Linux nativo y paquetes (Alpine, Debian, Ubuntu, Arch) en este dispositivo sin root ni `chroot`:

1. **Lanzador y cargador base en `nativeLibraryDir` (`ELF64 aarch64 ET_DYN PIE`):** `execve` directo funciona con `errno 0` y PTY completo.
2. **Carga *userland* de binarios descargados en `filesDir`:** dado que `filesdir_mmap_rx` y `anon_wx_mprotect` están permitidos (`ret=42`), un cargador ELF en `nativeLibraryDir` (junto con la `musl`/`glibc` o *shim* COW con `KERNELIA_ROOT`) puede mapear y ejecutar en memoria los ejecutables y librerías `.so` descargados en los cartuchos sin pasar por `execve` en `filesDir` ni por `memfd`.

## 4. Avance actual tras el diagnóstico

- `libkexec.so` (`app/src/main/cpp/kexec.c`) endurecido con reserva única *span*, acumulación por página para `mprotect`, relocalizaciones `R_AARCH64_RELATIVE`, resolución COW de `PT_INTERP` (`/lib/ld-musl-aarch64.so.1`) e inyección de `LD_LIBRARY_PATH` y vector auxiliar `AT_*`.
- Instalador puro Kotlin `AlpineRootfsInstaller` para descargar el `minirootfs` oficial de Alpine Linux `aarch64` (verificación SHA-256 + extracción USTAR/PAX) directamente en `base-0.1.0`.
- Visión técnica completa y plan de continuación en [`docs/ARQUITECTURA_Y_PROGRESO.md`](docs/ARQUITECTURA_Y_PROGRESO.md) y [`README.md`](README.md).

