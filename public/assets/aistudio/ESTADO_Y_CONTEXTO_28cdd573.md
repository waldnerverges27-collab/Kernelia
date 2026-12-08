# Estado y contexto de Kernelia

## Objetivo y restricciones del usuario

Kernelia es un proyecto experimental para llevar una distribución/entorno Linux propio a una app Android autocontenida, con terminal, cartuchos y clones mediante capas COW. Dispositivo objetivo informado: RedMagic 8S Pro, ARM64. El usuario quiere usar únicamente la app instalada, sin root, sin Termux, sin otras apps ni dependencias externas en el dispositivo. Quiere la interfaz en Flutter/Dart para poder probarla. Su experiencia de programación es nula; el agente implementa y explica en español.

Las ideas futuras incluyen hardware mediante Binder, interfaz gráfica/compositor, LKL/VPN y paquetes Linux. Esos elementos son **planes**, no funcionalidades listas. Fase 7: la decisión explícita del usuario fue estudiar Alpine/musl y Debian/Ubuntu/Arch mediante **glibc parcheada, sin chroot**. Esto es un objetivo de investigación y no garantiza compatibilidad binaria general.

## Componentes actuales

- `app-flutter/`: app principal. La interfaz y la gestión de cartuchos están en Dart; Kotlin es el puente Android MethodChannel/EventChannel y C implementa PTY/JNI.
- `app-android/`: prototipo anterior de interfaz Kotlin; conservar como referencia, no como interfaz vigente.
- `scripts/parches/musl/`: modificaciones propias de musl para redirigir rutas y capas COW. En modo raíz se usa `KERNELIA_ROOT`. En modo clon `KERNELIA_LOWER` y `KERNELIA_UPPER`; whiteouts `.wh.*`, copy-up y directorios fusionados.
- `scripts/`, `bin/`, `share/`, `pruebas/`: construcción de BusyBox/musl y experimentos de host.

La raíz virtual es un mecanismo en libc, **no un límite de seguridad del kernel**: solo intercepta las operaciones implementadas y aplicables a binarios construidos para este mecanismo. No afirmar que procesos arbitrarios u otras libc quedan aislados. `/proc`, `/dev`, redes, llamadas directas al kernel y permisos Android requieren estudio específico.

## Hechos comprobados y no comprobados

- Se ejecutaron pruebas de host de raíz virtual y COW durante el desarrollo previo. Su éxito no demuestra políticas Android.
- Última ejecución de `flutter test --concurrency=1`: **50 pruebas correctas** en host, incluyendo las nuevas pruebas de migración del enlace a BusyBox. Las pruebas de widgets/canales usan mocks; no inician un shell real de Android.
- Existe `pruebas/prueba-pty-flutter.c`: prueba de host de que el PTY se devuelve mientras el shell continúa ejecutándose. El arreglo usa `FD_CLOEXEC` en el extremo de error para no esperar a que el shell termine.
- APK Flutter v1 se compiló, firmó y el usuario lo instaló en el teléfono. Al abrir la terminal apareció **13 / Permission denied** (captura incluida).
- Se intentó una v2: ejecutar la copia instalada `nativeLibraryDir/libbusybox.so` y enlazar a ella `rootfs/bin/busybox` (incluye migración de la copia anterior y enlace roto). La app agrega información de ruta/existencia/permisos en el error. Las pruebas de host y compilación se realizaron y el APK se entregó. **El usuario respondió que sigue igual.** No hay captura ni detalle adicional de ese segundo intento. No confirmar ni descartar ninguna causa concreta.
- La v2 se firmó con la misma clave debug que el APK anterior en aquel entorno. Esta entrega NO contiene dicha clave: una nueva clave puede impedir actualizar la app sin borrar datos.
- No hay evidencia de que la terminal, la ejecución de applets secundarios ni los clones funcionen en el teléfono. Antes de ampliar funcionalidades, resolver y comprobar esos flujos reales.

## Lo que se ha corregido en Flutter

Se separó VT100 como lógica Dart, se corrigieron operaciones CSI y un error de foco. `shouldRepaint` vuelve a pintar porque el objeto VT100 se muta; el redimensionamiento conserva las celdas. `FD_CLOEXEC` evita que la apertura del PTY espere hasta que termine el shell. La v2 modifica el arranque y la migración de BusyBox; no ha resuelto el problema según el usuario.

## Estado de fases

Los experimentos de host descritos en `README.md` forman parte del historial. Las fases 4–7 (hardware, interfaz gráfica, LKL/VPN y ecosistema de paquetes) siguen pendientes y no deben marcarse como implementadas. El `README.md` histórico menciona Kotlin como interfaz principal, chroot y FUSE con expresiones demasiado amplias; no son una descripción fiable del funcionamiento Android actual.

## Advertencias técnicas

- `targetSdk=28`, `minSdk=24` en Flutter, `compileSdk` y NDK derivados del SDK Flutter; el último entorno usó plataforma 36 y NDK 28.2.13676358. Bajo target 28 no se debe asegurar que Android/SELinux permitan ejecutar archivos privados.
- `libbusybox.so` es un ejecutable ELF estático ARM64 que se empaqueta con nombre de biblioteca; no presupone que cada fabricante/versión de Android lo permita ejecutar.
- El empaquetado puede incluir otras carpetas ABI; el APK de prueba se orientó a ARM64 y no se validó en x86/32 bits. No prometer que soporte todas las ABI.
- La configuración debug embebe firma debug para release en Gradle: esto no es una configuración de distribución segura ni producción.
