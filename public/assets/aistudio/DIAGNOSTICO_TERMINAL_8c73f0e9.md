# Terminal Android: problema abierto y plan de diagnóstico

## Informe del usuario

El RedMagic 8S Pro instaló el primer APK Flutter y al abrir la terminal mostró: `El lanzador nativo devolvió 13 (Permission denied)`. Imagen: `captura-error-v1.jpg`. Una segunda compilación cambió el ejecutable inicial a `applicationInfo.nativeLibraryDir/libbusybox.so`, migró `rootfs/bin/busybox` a un enlace hacia ese archivo y amplió el texto de diagnóstico. El usuario respondió **«sigue igual»**. No hay captura del texto completo v2; no inferir que todas sus líneas sean iguales a la captura v1.

El código 13 apunta a EACCES, pero **no establece por sí solo qué operación concreta falla ni por qué**. En `kpty.c`, `ejecutar_memfd` intenta `execve`, luego `memfd_create` + copia + `execveat`, y finalmente `execve` vía `/proc/self/fd/...`. El `errno` final puede reemplazar al error de los intentos previos. Además, algunos fallos anteriores al fork retornan `-1` sin codificar el errno real. `kpty_lanzar` y JNI deben revisarse sin concluir prematuramente que se trata de una única restricción.

## Qué está implementado hoy

1. `main.dart` invoca `Kernelia.ensamblar(... usarLibreriaEjecutable: Platform.isAndroid)`.
2. `kernelia.dart` enlaza el BusyBox de la raíz virtual al ejecutable instalado, preservando una copia `.anterior` cuando encuentra un archivo normal, y actualiza enlaces rotos o cambiados en siguientes arranques.
3. `TerminalScreen._arrancar` obtiene `rutaLibreria`, prepara entorno del cartucho y solicita `abrirShell` con `argv = ['/bin/sh', '-il']`.
4. `MainActivity.kt` recibe la llamada y llama al puente JNI desde otro hilo; devuelve errno y texto con ruta/propiedades.
5. `kpty.c` abre PTY, crea un pipe de error con `FD_CLOEXEC`, hace fork y ejecuta. Al tener éxito devuelve fd y pid; la salida se transmite por EventChannel.

No se cuenta con conexión ADB al RedMagic en la sesión que preparó esta entrega. Tampoco hay emulador o validación real de las alternativas; los tests de Dart son de lógica/widgets, no de ejecución bajo SELinux Android.

## Pasos recomendados al siguiente desarrollador

1. **Pedir el texto/captura completa de la v2** o, con autorización, recoger logcat del dispositivo. Saber versión de Android/compilación del sistema y si la app se actualizó o se reinstaló. No pedir que borre datos.
2. Instrumentar los pasos de forma independiente: ruta efectiva, `stat/lstat`/modo/tipo ELF, acceso al archivo, aperturas PTY y descriptores, resultado y errno de **cada** `execve`, `open`, `memfd_create`, `write`, `execveat` y fallback; evitar sobrescribir errores. Capturar lo necesario con seguridad y controlar tiempos/cierre de FDs. Verificar valores de retorno de `ioctl`, `setsid`, `chdir` y manejo de errores. No enviar información privada a terceros sin consentimiento.
3. Inspeccionar APK instalado: `applicationId`, target/min SDK, ABI elegida, `extractNativeLibs`, `libbusybox.so`, `libkpty.so` y `libflutter.so`; comprobar que el fichero que intenta ejecutar sea el esperado. Investigar políticas de Android/SELinux/noexec y soporte de `memfd`/`execveat` **según evidencia del dispositivo**, así como ELF estático/PIE y las particularidades del fabricante; son hipótesis, no causas confirmadas.
4. Crear una reproducción mínima y pruebas de integración en Android que distingan ejecución de shell, comandos, escritura, redimensionamiento, salida en UTF-8 y cierre/reapertura del PTY. Conservar fallback y diagnósticos claros, sin exigir root y sin introducir Termux.
5. Cuando el shell abra, probar applets (`echo hola`, `ls`, `cat /etc/kernelia-release`), configuración, clon, aislamiento COW y ciclo de vida. Los enlaces a BusyBox y las llamadas exec posteriores también pueden tener restricciones; un arranque inicial exitoso no prueba comandos secundarios.

Comandos de diagnóstico para un ordenador con ADB y dispositivo autorizado (no eliminan datos):

```bash
adb devices -l
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell dumpsys package com.kernelia.app
adb logcat -d -v time | grep -iE 'kernelia|avc:|denied|selinux|execve|memfd'
adb shell run-as com.kernelia.app id
```

La visibilidad de `logcat`/SELinux y `run-as` varía por dispositivo; ausencia de mensajes no descarta ninguna hipótesis. Los logs pueden contener información personal: revisarlos y compartir solo lo necesario. `adb logcat -c`, `pm clear`, `uninstall`, cambios SELinux, root, o sobrescribir archivos privados no son pasos inocuos y no deben hacerse sin acuerdo y respaldo.

## Firma y persistencia

El APK v2 se firmó con la clave debug del entorno anterior; no incluida. Si la nueva compilación tiene distinta firma Android puede rechazar la actualización. No pedir al usuario desinstalar sin explicar que esto borra datos y obtener consentimiento; primero estudiar exportación/respaldo.
