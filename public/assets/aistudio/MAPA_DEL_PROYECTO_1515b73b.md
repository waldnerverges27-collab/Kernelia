# Mapa del proyecto

- `app-flutter/lib/main.dart`: app, lista de instancias, acciones y preparación inicial.
- `app-flutter/lib/kernelia.dart`: ensamblado de rootfs, enlace a BusyBox de Android, metadatos de clones, variables de entorno y métodos de plataforma.
- `app-flutter/lib/terminal_screen.dart`: inicio y ciclo de interfaz de la terminal, recepción de bytes, barra de teclas.
- `app-flutter/lib/terminal_view.dart`: pintura de celdas y captura del teclado.
- `app-flutter/lib/vt100.dart`: estado del emulador VT100.
- `app-flutter/lib/file_viewer.dart`: visor/editor inicial. No asumir que es un gestor completo de archivos ni que respeta todos los casos de COW.
- `app-flutter/android/app/src/main/kotlin/com/kernelia/app/MainActivity.kt`: MethodChannel `kernelia/pty` y EventChannel `kernelia/salida`.
- `app-flutter/android/app/src/main/kotlin/com/kernelia/app/Kpty.kt`: firmas JNI.
- `app-flutter/android/app/src/main/cpp/kpty.c` y `CMakeLists.txt`: ejecución nativa y PTY.
- `app-flutter/test/`: tests de lógica del sistema, VT100 y widgets.
- `app-flutter/android/app/build.gradle.kts`: ABI, targetSdk, CMake y empaquetado de BusyBox. `pubspec.lock`, wrapper Gradle y recursos de Flutter también se incluyen.
- `app-android/`: primera app Kotlin, referencia histórica; sus instrucciones no sustituyen al proyecto Flutter.
- `scripts/parches/musl/`: tres archivos propios aplicados sobre las fuentes musl descargadas, incluyendo redirección de syscalls y COW.
- `scripts/toolchain-musl.sh`, `scripts/build-rootfs.sh`, `scripts/build-arm64.sh`: construcción host y ARM64.
- `bin/kernelia`, `bin/kcart`, `share/kinit`, `share/nspuro.sh`: herramientas experimentales de host y modelo de cartuchos. Algunos modos históricos del host usan namespaces/chroot; esto no es el modo Android acordado ni la solución para glibc futura.
- `pruebas/`: ensayos host, con advertencia de borrados en `COMPILACION.md`.
- `README.md`, `app-android/GUIA.md`: documentación histórica, puede contradecir el estado actual.

## Exclusiones deliberadas

`build/` y toolchains instaladas son productos generados, no fuentes. También se excluyen `.gradle`, `.dart_tool`, dependencias descargadas, `.cxx`, `jniLibs` generado, archivos `local.properties`, APK, claves/keystores, archivos temporales, IDE y registros locales. El Gradle wrapper JAR del proyecto Flutter es un auxiliar binario necesario para usar el wrapper y sí se conserva. Este ZIP no contiene los árboles completos de BusyBox/musl de terceros: los scripts los descargan para compilar y les aplican las fuentes propias incluidas.
