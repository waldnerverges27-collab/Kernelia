# Kernelia: entrega de código y contexto para OpenCode

Este directorio es el código fuente del proyecto, preparado para continuarlo en OpenCode. **La interfaz Flutter existe, pero el problema de arranque de la terminal en el RedMagic 8S Pro sigue abierto.** No presentes el producto como terminado ni los tests de escritorio como prueba de que funcione en el teléfono.

## Orden de lectura

1. `AGENTS.md`: instrucciones para el agente de OpenCode y prioridades.
2. `docs/ESTADO_Y_CONTEXTO.md`: objetivos, arquitectura, situación comprobada y decisiones del usuario.
3. `docs/COMPILACION.md`: herramientas, versiones, reconstrucción desde cero y firma del APK.
4. `docs/DIAGNOSTICO_TERMINAL.md`: error informado y plan de investigación.
5. `docs/MAPA_DEL_PROYECTO.md`: dónde está cada componente.
6. `README.md` y `app-android/GUIA.md`: documentos históricos; contienen afirmaciones y una arquitectura anteriores a la migración Flutter. En caso de contradicción, dan preferencia a los documentos de esta entrega y al código actual.

## Qué se incluye

Fuentes de Flutter/Dart, puente Kotlin/JNI, C de PTY, proyecto Android Kotlin anterior, scripts de construcción, parches propios a musl, CLI y pruebas de host. También se incluye el Gradle wrapper del proyecto Flutter y una captura del primer error.

## Qué NO se incluye

No incluye el APK, binarios compilados, SDK Android, NDK, Flutter, JDK, toolchain de Bootlin, árboles completos de BusyBox o musl, cachés, `local.properties`, datos privados de la app ni claves de firma. Las fuentes originales de BusyBox/musl se descargan al reconstruir; los parches propios sí van en `scripts/parches/musl/`. Consulta las licencias de los componentes externos al redistribuirlos.

La carpeta `build/` se genera al compilar y puede contener datos de prueba y cartuchos: **no se debe borrar sin revisar su contenido**. La firma debug incluida en el APK anterior no se entrega; una nueva máquina firmará con otra clave salvo que se importe de forma segura la anterior.
