# Herramientas y compilación desde cero

Guía escrita para Linux x86_64. Es un punto de partida reproducible, no una garantía de que los servidores, las versiones o políticas Android sigan idénticos. Los comandos de esta guía son para el ordenador de desarrollo, **no se necesita ninguna de estas herramientas en el móvil**.

## Herramientas utilizadas en el último entorno

| Herramienta | Versión/configuración usada |
|---|---|
| Flutter | 3.50.2 stable; Dart 3.14.2 (`pubspec.yaml`: Dart `^3.14.2`) |
| JDK | 21 completo, con `javac` y `jlink` (un JRE no basta) |
| Android SDK | Plataforma `android-36`, build-tools 36.0.0, platform-tools/adb |
| NDK / CMake | NDK `28.2.13676358`; CMake `3.22.1` |
| Gradle wrapper | `app-flutter/android/gradle/wrapper`: Gradle 9.5.0 |
| Android Gradle Plugin / Kotlin plugin | 9.3.1 / 2.4.20, configurados en `settings.gradle.kts` |
| Sistema ARM64 | musl 1.2.6 con parches del proyecto; BusyBox 1.36.1; toolchain Bootlin `aarch64--musl--stable-2026.08-1` |
| Herramientas host | `bash`, `gcc`, `make`, `curl`, `tar`, `xz`, `bzip2`, `file`, `readelf`/binutils, `python3`, `unzip`, `git`; cabeceras Linux UAPI |

Se necesitan conexión a internet, varios GB para SDK/NDK/toolchains y espacio de trabajo. En Ubuntu/Debian, por ejemplo, los paquetes de desarrollo se pueden instalar con `build-essential curl git python3 xz-utils bzip2 file binutils unzip perl`; usar el gestor de paquetes apropiado en otras distribuciones. Android Studio es opcional, pero facilita instalar y administrar el SDK.

## 1. Preparar Flutter y Android

Instala Flutter 3.50.2 y un JDK 21 completo. Instala Android SDK Command-line Tools y agrega los binarios de Flutter y Android SDK al PATH. En Linux, un ejemplo (ajustar rutas):

```bash
export JAVA_HOME=/ruta/al/jdk-21
export ANDROID_HOME=/ruta/al/Android/Sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="/ruta/a/flutter/bin:$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
java -version
javac -version
flutter --version
flutter config --android-sdk "$ANDROID_HOME"
flutter config --jdk-dir "$JAVA_HOME"
flutter doctor
```

Con `sdkmanager` del SDK:

```bash
sdkmanager 'platform-tools' 'platforms;android-36' 'build-tools;36.0.0' \
  'ndk;28.2.13676358' 'cmake;3.22.1'
flutter doctor --android-licenses
```

Acepta las licencias interactivamente. Flutter suele crear `app-flutter/android/local.properties` durante la preparación de Android. Ese archivo es local y no se entrega. Si Gradle lo solicita antes de que Flutter lo cree, genera allí `sdk.dir=/ruta/al/Android/Sdk` y `flutter.sdk=/ruta/a/flutter` con rutas de tu ordenador, no las de la sesión anterior.

## 2. Reconstruir BusyBox ARM64 parcheado

Desde la raíz de este proyecto, `scripts/build-arm64.sh` necesita **dos archivos descargados previamente** en `build/trabajo` (el script no los descarga):

```bash
mkdir -p build/trabajo
curl -fL --retry 3 -o build/trabajo/musl-1.2.6.tar.gz \
  https://deb.debian.org/debian/pool/main/m/musl/musl-1.2.6.orig.tar.gz
curl -fL --retry 3 -o build/trabajo/busybox.tar.bz2 \
  https://busybox.net/downloads/busybox-1.36.1.tar.bz2
bash scripts/build-arm64.sh
file build/artefactos/libbusybox.so
readelf -h build/artefactos/libbusybox.so
readelf -l build/artefactos/libbusybox.so
```

El script descarga el compilador cruzado Bootlin, aplica `scripts/parches/musl/`, compila musl y BusyBox estático, e instala `build/artefactos/libbusybox.so` (ELF AArch64). Verifica fuentes y sumas oficiales cuando corresponda. El ejecutable es un binario estático, aunque el nombre termine en `.so`. Se usa dentro del APK, pero esto **no demuestra** que Android lo vaya a dejar ejecutar.

La última compilación conocida del artefacto ARM64 tenía SHA-256 `6b8dfaf5698392c430d47527935198c78917d6ac788e467d69c8bc113f696e32`. Una reconstrucción desde fuente puede ser distinta por toolchain, configuración y metadatos; investigar discrepancias, no asumir que ese hash deba reproducirse exactamente. El script ARM usa `make -j$(nproc)`; con poca RAM puede requerir adaptar el paralelismo. Si cambias los parches de musl, el script evita recompilar si existe `build/toolchain/musl-arm64/musl/lib/libc.a`: limpia de forma selectiva y revisada los productos afectados para recompilar realmente. **No borres cartuchos ni datos de usuario.**

## 3. Pruebas Flutter

```bash
cd app-flutter
flutter pub get
flutter test --concurrency=1
flutter analyze
```

Último resultado conocido: 50 tests verdes en host. `flutter analyze` puede mostrar avisos de estilo/deprecación con esa versión de SDK; que no existan errores de análisis no equivale a probar Android.

Prueba nativa del PTY en Linux, desde la raíz del proyecto:

```bash
mkdir -p build
cc -Wall -Wextra app-flutter/android/app/src/main/cpp/kpty.c \
  pruebas/prueba-pty-flutter.c -o build/prueba-pty-flutter
./build/prueba-pty-flutter
```

No compilar aquí con `-DPRUEBA_HOST`: ese flag crea otro `main`. La prueba usa `/bin/sh` y `/bin/sleep`, comprueba que el lanzador devuelve un PTY antes de que termine el proceso. No verifica la política de Android.

Para los experimentos Linux opcionales: `./bin/kernelia construir`, `bash pruebas/prueba-raiz.sh`, `bash pruebas/prueba-cow.sh`. El primero descarga y compila la musl del host y BusyBox. **Advertencia:** `pruebas/demo.sh` borra `build/instancias` y rutas de prueba en `/tmp`; `prueba-cow.sh` borra rutas fijas de `/tmp`. Revísalos antes de ejecutarlos y usa un entorno aislado si contienen información valiosa. El modo host con `unshare`/`chroot` no es la solución Android sin chroot.

## 4. Compilar APK Flutter de depuración

Con `build/artefactos/libbusybox.so` ya creado:

```bash
cd app-flutter
flutter pub get
flutter build apk --debug --target-platform android-arm64
```

El resultado normal es `app-flutter/build/app/outputs/flutter-apk/app-debug.apk`. `android/app/build.gradle.kts` conecta `copiarSistema` a `preBuild` y copia el artefacto ARM a `jniLibs`. La tarea opcionalmente copia un BusyBox **host** x86_64 si está presente; no asumir que ese ejecutable ni el APK resultante estén validados para emuladores x86_64. Inspeccionar la ABI y los archivos realmente empaquetados:

```bash
APK=build/app/outputs/flutter-apk/app-debug.apk
unzip -l "$APK" | grep -E 'lib/arm64-v8a/(libbusybox|libkpty|libflutter)\.so|assets/flutter_assets/kernel_blob.bin'
"$ANDROID_HOME/build-tools/36.0.0/aapt" dump badging "$APK" | grep -E 'package:|sdkVersion|targetSdkVersion|native-code'
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs "$APK"
sha256sum "$APK"
```

La opción `useLegacyPackaging=true` solicita extracción de bibliotecas nativas. La presencia de la biblioteca y la firma verificable no demuestran que la ejecución funcione. La configuración actual usa `targetSdk=28` deliberado y la versión interna del `pubspec.yaml` es `1.0.0+1` aunque el cartucho se llama `base-0.1.0`.

Si hay poca memoria, `android/gradle.properties` limita workers/heap y el proyecto anterior precompiló Flutter por separado antes de Gradle. Esa optimización es específica del entorno y no sustituye la compilación normal. El SDK Flutter y Android son voluminosos y no están incluidos.

## 5. Firma y actualización sin pérdida de datos

La clave debug del APK previo NO se distribuye en este ZIP. Un nuevo equipo genera una clave propia. Android solo acepta actualizar una app si la firma es compatible; la instalación de una nueva clave puede ser rechazada. **No recomendar desinstalar ni borrar datos como primer paso:** eso puede eliminar cartuchos y datos privados. Para conservarlos, obtener la clave anterior de forma segura y autorizada o diseñar un método de respaldo/exportación antes de cualquier reinstalación. No subir claves privadas al repositorio ni al ZIP. Para una publicación real configurar una firma release propia y segura; la firma debug actual no es de producción.

Con un dispositivo conectado y una firma compatible: `adb devices`, `adb install -r ruta/al/app-debug.apk`. Si falla la firma, detenerse y explicar la causa y las opciones; no usar `adb uninstall` sin consentimiento y respaldo.
