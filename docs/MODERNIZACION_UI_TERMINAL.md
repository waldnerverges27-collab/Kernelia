# Modernización de la UI de Terminal — Diseño, Innovaciones y Seguimiento

Este documento registra la hoja de ruta completa para modernizar la terminal de **Kernelia** con conceptos diseñados específicamente para su arquitectura (**cartuchos Copy-on-Write + cargador `kexec` + supervisor `ptrace` + multi-distro sin `chroot`**), así como el estado exacto de implementación y el protocolo de reanudación (*handoff*) para futuras sesiones.

---

## 1. Por qué Kernelia permite una UI que no existe en ninguna otra terminal

Los emuladores convencionales (Termux, Blink, iSH, ConnectBot) y los clientes de escritorio (Warp, Ghostty, WezTerm) tratan la terminal como un flujo ciego de texto sobre un sistema monolítico. **Kernelia** tiene dos ventajas arquitectónicas únicas que ninguna otra app móvil posee:

1. **Filesystem Copy-on-Write (`lower` + `upper` + `.wh.*`) inspeccionable en tiempo real:** Cada cartucho clonado aísla todas sus escrituras en `upper`. La UI puede observar qué archivos tocó un comando y revertirlos sin salir de la terminal.
2. **Motor `libkexec.so` + `kexec_vfs.c` (`ptrace`):** Kernelia no ejecuta a través de un daemon remoto ni SSH; supervisa syscalls, `chroot` virtual, `PT_INTERP` y `Alt-Screen` directamente dentro del proceso Android.

---

## 2. Catálogo de 6 Ideas Inéditas para la Terminal de Kernelia

### Idea 1 — **Pulso COW en Vivo (COW Blast-Radius HUD)** · ✅ Implementado (Ola 1)
- **Qué lo hace único:** Ninguna terminal muestra el impacto Copy-on-Write del cartucho en el propio marco del viewport.
- **Diseño:**
  - Sustituye los 3 puntos decorativos genéricos de ventana de escritorio por una **píldora viva de presión COW** (`BASE RO`, `COW 0Δ`, `+14Δ · 2wh`).
  - Cada vez que se ejecuta un comando (`Enter`), `KerneliaViewModel.scheduleCowPulseRefresh()` recalcula los cambios de `upper` en segundo plano.
  - Al pulsar la píldora en cualquier clon, se abre directamente `CowChangesDialog` encima de la terminal para auditar o revertir archivos sin cambiar de pestaña.
- **Evolución en Ola 2:** Diff *por comando* ("antes/después" de cada Enter: `+2 archivos tocados por este comando`) con chip colapsable inline.

### Idea 2 — **Puck Táctil 360° (Radial Precision Cursor Trackpad)** · ✅ Implementado (Ola 1)
- **Qué lo hace único:** En móviles, editar código en `nano`/`vim` o navegar el historial obliga a cazar 4 botones diminutos (`← ↑ ↓ →`) en una barra horizontal.
- **Diseño:**
  - Overlay circular translúcido (`TerminalTrackpadPuck`) activable con 1 toque (`Puck`) desde la cabecera del viewport.
  - Arrastrar el pulgar emite secuencias VT100 continuas (`\u001b[A/B/C/D` o `\u001bO...` cuando `DECCKM` está activo), con retroalimentación háptica, indicador direccional (`↑ HIST`, `← CHAR`, `→ CHAR`, `↓ HIST`), **toque simple = `TAB`** y **doble toque = `ENTER`**.

### Idea 3 — **Barra Camaleónica por Modo VT100 (Context-Adaptive Morphing Deck)** · ✅ Implementado (Ola 1)
- **Qué lo hace único:** En lugar de una cinta interminable de 25+ botones horizontales donde hay que hacer scroll para llegar a `|`, `/` o `PGUP`, la barra muta según el estado real del emulador `Vt100Emulator`.
- **Diseño:**
  - Selector superior de contexto: **`Auto`**, **`Nav`**, **`Símbolos`**, **`Cartucho`**.
  - Cuando `Vt100Emulator` entra en **`Alt-Screen`** (`CSI ?1049h` al abrir `nano`, `vim`, `htop`, `less`), `Auto` se convierte automáticamente en **`Auto · TUI`**, muestra la insignia ámbar `TUI` en el header y mueve al frente `ESC`, `^O`, `^X`, `^W`, `^K`, flechas, `HOME`, `END`, `PGUP`, `PGDN`.
  - En modo normal, agrupa operadores shell (`&&`, `||`, `2>&1`, `$()`, `""`, `''`) en **Símbolos** y comandos del ecosistema (`apk`/`apt`/`pacman`, `bash`/`sh`, `A-`/`A+`) en **Cartucho**.

### Idea 4 — **Paleta Contextual de Cartucho (Inject vs Run)** · ✅ Implementado (Ola 1)
- **Qué lo hace único:** Adapta sus recetas al ecosistema real detectado del cartucho (`apk`, `apt`, `pacman`), su `libc` y la capa VFS de `kexec_vfs.c`.
- **Diseño:**
  - Diálogo buscable (`TerminalCommandPaletteDialog`) accesible desde el botón `>_✨` en la cabecera del viewport.
  - Cada receta ofrece **dos modos**: **Inyectar** (escribe en el prompt sin `\r` para que el usuario complete argumentos, p. ej. `apk search `) o **Ejecutar** (envía con `\r` al instante).

### Idea 5 — **Cápsulas Semánticas de Comando sin Hooks de Shell (Zero-Hook Command Capsules)** · ✅ Implementado (Ola 2)
- **Qué lo hace único:** Warp depende de scripts intrusivos en `zsh`/`bash` que rompen en entornos `BusyBox ash`, `dash` o `chroot` virtual sin `root`.
- **Diseño implementado:**
  - Sin modificar el shell invitado: `KerneliaViewModel` rastrea cada comando enviado con `\r`/`\n` (`trackInputForCommandCapsule`, `beginCommandCapsule`), acumula su salida limpia sin secuencias ANSI (`stripAnsiForCapsule`), mide la duración real y calcula el diff COW *por comando*.
  - Conmutador **`VT100` / `Cápsulas`** en `TerminalHeaderChrome` (`terminal_view_mode_toggle`) que alterna hacia `TerminalCapsulesView`, preservando la prioridad automática del buffer raw **VT100** cuando entra en **`Alt-Screen`** (`nano`/`vim`/`htop`).
  - Cada cápsula incluye **Re-ejecutar**, **Copiar**, salida larga colapsable (`>8` líneas), acordeón de **Impacto COW** (`+N nuevo`, `~M copy-up`, `-K whiteout`) y **Guardar `.sh`** directo en `/root/cmd_*.sh`.

### Idea 6 — **Modo Rayos-X del Kernel Virtual (`ptrace` Live Telemetry)** · ✅ Implementado (Ola 2)
- **Qué lo hace único:** Visualiza en tiempo real la traducción de syscalls de `kexec_vfs.c` que ocurre debajo del shell.
- **Diseño implementado:**
  - `kexec.c` lee `KERNELIA_XRAY_PATH` y `kexec_vfs.c` publica estadísticas atómicas cada ~200 ms (y al finalizar sesión, mediante `.tmp` + `rename()`): `syscalls`, `seccomp`, `vfs`, `execs`, `procs`, `lastNr`, `alive` y `exe`.
  - `KerneliaViewModel.startXrayPolling()` lee los snapshots bajo demanda cuando el usuario activa el botón **`Rayos-X`** (`terminal_xray_toggle`) y renderiza `TerminalXRayBar` (`terminal_xray_bar`) dentro del marco de la terminal.

### Idea 7 — **Terminal Dual-Cartucho Split & Broadcast Diff** · ✅ Implementado (Ola 3)
- **Qué lo hace único:** Aprovecha la concurrencia multi-PTY aislada de Kernelia para ejecutar y comparar **dos distribuciones o clones COW simultáneamente** dentro de un mismo viewport adaptativo.
- **Diseño implementado:**
  - Conmutador **`Split`** (`terminal_split_toggle`) en `TerminalHeaderChrome` que empareja automáticamente otro cartucho (p. ej. `base-0.1.0` vs clon `debian-sim`) e inicia su PTY secundario sin perder las pestañas abiertas.
  - Layout adaptativo en `TerminalScreen`: **`Row` lado a lado** en pantallas `Expanded` (`>= 600.dp`) y **stack vertical** en teléfonos estrechos, con selector rápido de cartucho en Panel B (`terminal_secondary_cartridge_button`).
  - Barra **`TerminalSplitControlsBar`** con botón **`Broadcast`** (`terminal_broadcast_toggle`) para enviar teclado/gestos a **ambos cartuchos a la vez** y píldora **`terminal_split_diff_pill`** con vista previa desplegable de la primera línea divergente calculada por `computeTerminalPaneDiff()`.

---

## 3. Registro de Progreso y Estado Actual

| Ola / Elemento | Estado | Archivos principales | Notas y `testTag`s |
|---|---|---|---|
| **Ola 1.1** Cabecera COW + Badge `TUI` + Triggers | ✅ Completado | `app/src/main/java/com/example/ui/screens/TerminalHeaderChrome.kt` | `terminal_cow_pulse_pill`, `terminal_altscreen_badge`, `terminal_trackpad_toggle`, `terminal_palette_button` |
| **Ola 1.2** Puck Táctil 360° (`TerminalTrackpadPuck`) | ✅ Completado | `app/src/main/java/com/example/ui/screens/TerminalTrackpadPuck.kt` | `terminal_trackpad_puck`; soporta DECCKM, tap=`TAB`, double-tap=`ENTER` |
| **Ola 1.3** Barra Camaleónica (`TerminalAdaptiveDeck`) | ✅ Completado | `app/src/main/java/com/example/ui/screens/TerminalAdaptiveDeck.kt` | `terminal_deck_mode_{auto,nav,symbols,cartridge}`, `terminal_tui_ctrl_o`, `terminal_tui_ctrl_x` |
| **Ola 1.4** Paleta Contextual (`TerminalCommandPaletteDialog`) | ✅ Completado | `app/src/main/java/com/example/ui/screens/TerminalCommandPalette.kt` | `terminal_command_palette_dialog`, `terminal_palette_search`, `palette_inject_*`, `palette_run_*` |
| **Ola 1.5** Integración `TerminalScreen` + Pulso COW en VM | ✅ Completado | `TerminalScreen.kt`, `MainActivity.kt`, `KerneliaViewModel.kt` | `scheduleCowPulseRefresh()` al enviar `\r` |
| **Ola 1.6** Pruebas UI y Unitarias de la Ola 1 | ✅ Completado | `ExampleUnitTest.kt`, `ExampleRobolectricTest.kt` | Cobertura de Puck, Paleta, Deck, `Alt-Screen` (`?1049h`) y acceso COW desde Terminal |
| **Ola 2.1** Cápsulas Semánticas Zero-Hook + Vista Timeline | ✅ Completado | `TerminalTelemetryModels.kt`, `TerminalCapsulesView.kt`, `TerminalHeaderChrome.kt`, `TerminalScreen.kt` | `terminal_view_mode_toggle`, `terminal_capsules_empty`, `terminal_capsules_list`, `capsule_card_*`, `capsule_rerun_*`, `capsule_copy_*`, `capsule_save_*` |
| **Ola 2.2** Pulso COW *por comando* (`CommandCowDelta`) | ✅ Completado | `TerminalTelemetryModels.kt`, `KerneliaViewModel.kt`, `TerminalCapsulesView.kt` | Snapshot diff antes/después por comando (`added`, `modified`, `deleted` whiteout); `capsule_cow_delta_*` |
| **Ola 2.3** Telemetría Rayos-X nativa desde `kexec_vfs.c` | ✅ Completado | `kexec_vfs.h`, `kexec.c`, `kexec_vfs.c`, `TerminalXRayBar.kt`, `KerneliaViewModel.kt` | Escritura JSON atómica en `KERNELIA_XRAY_PATH` + lector por polling en UI; `terminal_xray_toggle`, `terminal_xray_bar` |
| **Ola 3** Split Dual-Cartucho + Broadcast Input + Live Diff | ✅ Completado | `TerminalSplitPane.kt`, `TerminalTelemetryModels.kt`, `TerminalHeaderChrome.kt`, `TerminalScreen.kt`, `KerneliaViewModel.kt` | `terminal_split_toggle`, `terminal_broadcast_toggle`, `terminal_split_diff_pill`, `terminal_secondary_cartridge_button`, `terminal_primary_pane`, `terminal_secondary_pane` |
| **Refinamiento Menús Contextuales** Barra superior única + barra inferior limpia con menús agrupados (IME/Split/Puck optimizados) | ✅ Completado | `MainActivity.kt`, `TerminalHeaderChrome.kt`, `TerminalAdaptiveDeck.kt`, `TerminalTrackpadPuck.kt`, `TerminalSplitPane.kt`, `TerminalScreen.kt` | `terminal_top_bar`, `terminal_top_menu_button`, `terminal_top_context_menu`, `terminal_bottom_bar`, `terminal_bottom_menu_button`, `terminal_bottom_context_menu`, `terminal_zen_bar`, `terminal_zen_focus_exit`, `terminal_split_orientation_toggle`, `terminal_trackpad_anchor_toggle`, `terminal_trackpad_close` |

### Detalles clave de ergonomía móvil (Menús Contextuales + IME + Split + Puck)
- **`MainActivity.kt`:** Excluye `WindowInsets.ime` del `Scaffold` (`safeDrawing.exclude(WindowInsets.ime)`) y oculta la `NavigationBar` inferior mientras el teclado está abierto en **Terminal** o **Display**, recuperando el máximo alto útil de terminal.
- **`TerminalHeaderChrome.kt` (`TerminalUnifiedTopBar`) + `TerminalScreen.kt`:** Consolida la antigua doble cabecera y cinta de iconos en **una sola barra superior de ~48dp** con indicador COW (`terminal_cow_pulse_pill`), badge `TUI` condicional y solo 3 botones limpios (Teclado, Iniciar/Reiniciar y **Menú contextual `⋮`** `terminal_top_menu_button`), agrupando **Sesiones PTY** (pestañas, crear/cerrar), **Herramientas de terminal** (Paleta, Split, Puck 360°, Cápsulas, Rayos-X, Enfoque) y **Cartucho y apariencia** (Paquetes, COW Diff, `bash/sh`, Submenú de temas, Limpiar, Diagnóstico). Sin texto ni iconos cortados en pantallas estrechas.
- **`TerminalAdaptiveDeck.kt` (`terminal_bottom_bar`):** Muestra una barra inferior limpia de 5 controles equilibrados (`TAB`, `ESC`, `CTRL`/`^O`, `Pegar`/`^X` y **`Teclas ▾`** `terminal_bottom_menu_button`) junto con un menú contextual categorizado (**Edición y modificadores**, **Navegación de cursor** con `↑↓←→`/`HOME`/`END`/`PGUP`/`PGDN`, **Señales y editor TUI**, **Símbolos frecuentes** y **Zoom `A-`/`A+` + acciones del cartucho**).
- **`TerminalSplitPane.kt`:** En modo apilado vertical asigna **64%/36%** animado al panel con foco, e incorpora interruptor rápido **`A/B` ↔ `A|B`** para ver ambos cartuchos en paralelo incluso en pantalla vertical.
- **`TerminalTrackpadPuck.kt`:** Se reduce de `104.dp`+píldora a **`74.dp` translúcido** en teclado/Split, se ancla automáticamente arriba a la derecha para no tapar la línea activa del prompt e incluye botón rápido de cambio de esquina (`SwapVert`) y cierre (`×`).

---

## 4. Guía de Continuación (*Handoff*) para la Próxima Sesión

Con **Olas 1–3**, el **Refinamiento IME/Split/Puck** y la base de **Fase 8 (`Display` + `AF_UNIX` + RFB 3.8)** implementados:

1. **Archivos clave que debes leer primero:**
   - `docs/ARQUITECTURA_Y_PROGRESO.md` (estado global de fases, C/JNI, COW, multi-distro).
   - `docs/FASE7_GLIBC_PARCHEADA.md` (detalles del soporte Debian/Ubuntu/Arch sin `chroot`).
   - `docs/FASE8_DISPLAY_GRAFICO.md` (virtualización `AF_UNIX` + `RfbClient.kt` + `DisplayScreen.kt`).
   - `docs/MODERNIZACION_UI_TERMINAL.md` (innovaciones UI Terminal y compresión IME/Enfoque).
2. **Regla de compatibilidad de tests:**
   - Mantener operativos todos los `testTag` de `ExampleRobolectricTest.kt` (Olas 1–3, Enfoque/Split/Puck y Display) sin romper la prioridad de `Alt-Screen` (`?1049h`) ni ocultar `TerminalInputBridge`.
3. **Siguientes pasos recomendados:**
   - **Validación en hardware ARM64:** Probar la nueva compresión de teclado en **Terminal** (incluyendo Split `A|B` y Puck superior), validar **Display -> Instalar escritorio / Arrancar :1** (`Xvnc` + `fluxbox` + `xterm`) y validar `glibc` (`Fase 7`) con `.tar.xz` real.
   - **Fase 9 (Futura):** Puente nativo Wayland (`wl_shm` + `AHardwareBuffer`) y audio PipeWire/PulseAudio hacia `AudioTrack`.
