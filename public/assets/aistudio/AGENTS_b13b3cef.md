# Instrucciones para el agente que continúe Kernelia

El usuario habla español, no tiene experiencia programando y espera que el agente haga el trabajo. Explica de forma clara, sin pedirle programar. Informa con honestidad de qué se comprobó y qué queda pendiente.

## Prioridad inmediata

La app Flutter se instala pero la terminal no arranca en el **RedMagic 8S Pro**. La primera versión mostró `El lanzador nativo devolvió 13 (Permission denied)`; hay una captura en `docs/captura-error-v1.jpg`. Se entregó una segunda versión que arranca desde `nativeLibraryDir` en lugar de la copia en `filesDir` y añade diagnóstico. **El usuario informó que sigue igual**. No se recibió una captura con el detalle de la segunda versión: no inventes su contenido. Investiga con datos reales del dispositivo, reproduce y corrige; no declares solucionado por tener tests verdes.

## Condiciones acordadas

- Interfaz en Flutter/Dart; conservar tests ejecutables. Kotlin/JNI/C para el mínimo puente Android necesario, no para rehacer la interfaz.
- APK autocontenido, sin Termux ni otra app externa, sin root. El PC y sus herramientas de desarrollo sí pueden usarse para construir y depurar.
- Mantener el objetivo de cartuchos/clones COW y las fases posteriores. Para paquetes Debian/Ubuntu/Arch la decisión explícita es investigar **glibc parcheada sin chroot**; no cambiarla unilateralmente.
- `targetSdk=28` es una decisión de diseño actual: no asumir que garantiza ejecución de binarios; cambiarlo solo con justificación y acuerdo. No prometer compatibilidad en todos los dispositivos.
- No borrar datos del usuario, no desinstalar la app existente ni limpiar su almacenamiento para probar sin explicar consecuencias y obtener permiso. Un APK nuevo firmado con otra clave normalmente no puede actualizar al anterior.
- No añadir comandos que necesiten root o componentes externos en el teléfono como solución definitiva. No debilitar SELinux ni exigir root.

## Forma de trabajo

1. Lee `docs/ESTADO_Y_CONTEXTO.md`, `docs/COMPILACION.md` y `docs/DIAGNOSTICO_TERMINAL.md`.
2. Identifica primero si tienes acceso real al dispositivo; si no, pide únicamente la información imprescindible o prepara una app de diagnóstico que muestre los pasos y errores.
3. Añade pruebas de regresión de host y de integración, y cuando sea posible verifica en Android real. Ningún test mock de Flutter demuestra políticas SELinux/exec del teléfono.
4. Ante cada solución propuesta separa evidencia, hipótesis y resultados. Conserva errno de cada intento; no asumas que el último error identifica la causa de todos.
5. Entrega un APK o un enlace fiable solo después de compilar y verificar firma, ABI y contenido, e indica que falta validación en el móvil si no se probó allí.

El ZIP se genera sin toolchains y sin artefactos compilados. Las guías históricas tienen afirmaciones obsoletas; el código actual y los documentos `docs/` describen el estado de entrega.
