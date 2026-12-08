# Kernelia — nuestro propio sistema Linux, nativo en Android

**Kernelia** es una distribución Linux creada por nosotros que corre **de forma
nativa** dentro de una app de Android — sin root, sin máquina virtual, sin
emulación y sin proot. El nombre viene de su idea central: el sistema se
distribuye como **cartuchos** — instancias clonables al instante sobre una base
compartida.

> **Decisión de diseño (diciembre 2026):** el MVP es el **motor cero capas**
> (idea 1 del brainstorm). Las demás ideas —kernel propio LKL + firewall del
> teléfono vía VpnService, puente Binder de hardware (cámara, llamadas, GPS),
> compositor "una ventana Linux = una ventana Android"— son fases posteriores
> del mismo sistema.

---

## 1. Por qué "cero capas"

Todos los proyectos existentes tratan a Android como un enemigo al que engañar:
proot *simula* root (ptrace sobre cada syscall), QEMU *finge* hardware (2-4× más
lento), VNC *esconde* una pantalla. La premisa de Kernelia es la contraria:

> **Android no es la cárcel: es la placa base.** El kernel de Android ya es
> Linux; una app puede usar FUSE, ptrace sobre sus hijos, seccomp, NDK,
> Vulkan y VpnService. Nuestro sistema se diseña *para* ese sandbox desde el
> día uno, en vez de adaptar un sistema ajeno.

Consecuencias de diseño:

- **Sin chroot ni proot**: nuestros binarios son estáticos (musl) o usan
  nuestra libc con *raíz virtual* (`KERNELIA_ROOT`); las rutas absolutas se
  resuelven contra nuestro rootfs sin interceptar syscalls.
- **`/etc`, `/proc` y `/dev` nuestros**: visibles de verdad para nuestros
  procesos (FUSE + libc parcheada en la fase 2; el host no se cuela).
- **Nuestro init** (`kinit`) es el PID-1 de nuestro árbol de procesos:
  servicios, sesiones y cartuchos los gestionamos nosotros.
- **Nativo de verdad**: los binarios se ejecutan en el CPU real del teléfono.
  El overhead del motor es ~0 (solo montajes FUSE).

## 2. Cartuchos

```
kernelia/
├── bin/        ← kernelia (CLI), kcart (gestor de cartuchos)   [FUENTE]
├── scripts/    ← build-rootfs.sh, toolchain-musl.sh            [FUENTE]
├── share/      ← kinit, nspuro.sh                              [FUENTE]
├── pruebas/    ← demo.sh                                       [FUENTE]
└── build/      ← artefactos, FUERA del snapshot (auto-excluido)
    ├── toolchain/    ← musl compilada
    ├── trabajo/      ← fuentes descargadas + objetos
    ├── cartuchos/base-0.1.0/{rootfs,manifest.sha256}
    └── instancias/   ← clones (meta.json + capas)
```

> **Repositorio vs artefactos:** el snapshot del workspace solo conserva
> **código fuente** (`bin/`, `scripts/`, `share/`, `pruebas/`, este README).
> Todo artefacto compilado vive en `build/` (excluido del snapshot): toolchain,
> fuentes descargadas, objetos, cartuchos e instancias. Tras un reinicio del
> sandbox, reconstruye todo con `./bin/kernelia construir`.

- **Clonar** crea una instancia nueva en un segundo: modo `overlay`
  (fuse-overlayfs: base compartida + capa superior) o modo `copia` como
  alternativa universal.
- Cada instancia = un "cartucho insertado": tu máquina de trabajo, tu máquina
  de privacidad, tu máquina de pruebas. Destruirla no toca la base.

## 3. Arquitectura completa (hoja de ruta)

**Principio rector: la app es autocontenida — ninguna dependencia de Termux ni
de ninguna otra aplicación externa.** Todo viaja dentro del APK: binarios como
librerías nativas (`lib*.so`), motor en Kotlin/C, terminal propia, visor propio.

```
 App "Kernelia" (Kotlin) — TODO dentro, cero apps externas
      │
      ├── launcher de cartuchos · terminal propia · settings · visor
      ├── binarios del sistema embebidos (libbusybox.so, libkinit.so, ...)
      │
      ├── motor cero capas (MVP hecho) ── rootfs + kinit + kcart (capas/copia)
      ├── libc de raíz virtual ────────── musl parcheada con KERNELIA_ROOT
      │                                   (la pieza central en Android: sin userns)
      ├── kfs (modo mapa) ─────────────── capas COW en la libc (ya integrado)
      ├── ejecución vía memfd/fexecve ─── binarios nuevos sin bloqueo W^X
      ├── puente Binder ───────────────── cámara→libcamera, llamadas→oFono, GPS→gpsd
      ├── compositor ──────────────────── una ventana Linux = una ventana Android
      └── kernel LKL + VpnService ─────── nuestro kernel = firewall/VPN del teléfono
```

> Nota: el motor (bin/kernelia, bin/kcart) sigue validándose en PC con Bash/
> Python durante el desarrollo; su **puerto a Kotlin/C** forma parte de la
> Fase 3 (la app), de modo que en el móvil no hay intérpretes externos.

## 4. Lenguajes

| Lenguaje | Uso |
|---|---|
| **C (musl)** | El sistema: busybox estático, libc de raíz virtual, kfs |
| **Python** | `kcart` (cartuchos, manifests, clones) |
| **Bash** | CLI `kernelia`, constructor del rootfs, init de sesión |
| **Rust** (fase 2+) | Compositor, puentes de hardware, seccomp-notify |
| **Kotlin** (fase 3) | La app de Android |

## 5. Estado

- [x] Fase 0 — Investigación, arquitectura y nombre (Kernelia)
- [x] **Fase 1 — MVP motor cero capas ✅ (demostrado 2026-12-08)**
      toolchain musl 1.2.6 propia · busybox estático 1.1 MB · cartucho base-0.1.0
      · kinit como PID 1 en su espacio de nombres · chroot sin root ·
      clonado instantáneo por capas + clon persistente · aislamiento verificado
      (ver `pruebas/demo.sh`)
- [x] **Fase 2 — autocontenida ✅ (completada 2026-12-08)**
      - [x] **libc de raíz virtual (`KERNELIA_ROOT`)** ✅ — musl parcheada con
        gancho de syscalls (3 archivos: raiz.c, syscall.h, getcwd.c); demostrado
        sin chroot/userns/proot (ver `pruebas/prueba-raiz.sh`)
      - [x] **`kfs` modo mapa: capas COW en la propia libc** ✅ — vista
        fusionada upper/lower con copy-up, whiteouts `.wh.*` y listados unidos
        (`getdents64`), SIN chroot/mount/overlayfs: **un clon de cartucho =
        `mkdir` (2 ms, cero copias)**. Es el modo que funciona en Android.
        `kcart clonar` ya lo usa por defecto (ver `pruebas/prueba-cow.sh`).
        *(El daemon FUSE para binarios ajenos queda como mejora futura.)*
      - [x] **`libbusybox.so` aarch64 para el APK** ✅ — ELF aarch64 estático
        (1.27 MB, con nuestra musl+kfs dentro) listo para `jniLibs`
        (`scripts/build-arm64.sh`; sha256: c6dfc74e…)
      - Nota técnica: aarch64 no tiene las syscalls legacy (open, mkdir, chmod…)
        — el mapper usa las formas `*at` vía la marca `KLEGACY` (solo x86/arm32
        tienen la familia clásica).
- [x] **Fase 3 — App Android (Kotlin) ✅ COMPLETA Y COMPILADA (2026-12-08)**
      Proyecto Android Studio en `app-android/`: terminal VT100 + PTY nativo
      (`cpp/kpty.c`: memfd+execveat, sortea el W^X), gestor de cartuchos con
      clonado kfs instantáneo, visor de archivos, app 100% autocontenida.
      **APK compilado**: `Kernelia-0.1.0-debug.apk` (2.4 MB, sha256 67b6baa5…)
      con libbusybox.so aarch64 + x86_64 en jniLibs (ver `app-android/GUIA.md`).
- [ ] Fase 4 — Puente Binder de hardware
- [ ] Fase 5 — Compositor por ventana
- [ ] Fase 6 — Kernel LKL + firewall/VPN vía VpnService
- [ ] Fase 7 — Ecosistema de paquetes: Alpine (`apk`, ~40 000 paquetes, misma
      libc musl → compatibilidad natural) y **Debian/Ubuntu/Arch vía glibc
      PARCHEADA** con la misma técnica de raíz virtual que nuestra musl
      (decisión del usuario: NO usar modo chroot para esto)

## 6. Probarlo (en Linux)

```bash
./bin/kernelia construir          # compila busybox+musl y ensambla el cartucho base
./bin/kernelia listar             # cartuchos e instancias
./bin/kernelia clonar base-0.1.0 pruebas   # clon instantáneo
./bin/kernelia entrar pruebas     # ¡sesión de nuestro sistema!
./bin/kernelia estado
```

## 7. Requisitos en el RedMagic 8S Pro

- **Ninguna app externa.** Solo instalar la app Kernelia (APK).
- ~500 MB de almacenamiento para la base (el MVP es diminuto).
- Android 13+ — sin root, sin Termux, sin permisos especiales.
