## 1.0.16: rediseño del chat de escritorio con la interfaz Eta de AntiGem

- **Paso 1 (chat desktop) completado:** OpenCode y Codex comparten ahora
  `DesktopChatComponents.kt` (`DesktopChatUserMessage`, `DesktopChatAssistantMessage`,
  `DesktopMessageActionButton`, `DesktopChatFooter`, `DesktopControlChip`,
  `DesktopComposerIconButton`, `DesktopComposerSendButton`, `DesktopComposerStopButton`,
  `DesktopComposerPanel`/`Modifier.desktopComposerPanel()` y `DesktopChatCardSurface`).
- **Mensajes:** el mensaje del usuario es una burbuja alineada a la derecha
  (`surfaceContainerHigh`, forma 22/22/4/22, máximo 520 dp) con adjuntos encima y acciones
  compactas (copiar, citar, editar como nuevo). La respuesta del asistente se dibuja directamente
  sobre el lienzo (sin tarjeta ni cabecera de rol) con meta de tokens/coste y acciones copiar,
  citar y reintentar; solo TOOL/SUMMARY/SYSTEM muestran etiqueta. Se conservan el render de
  bloques Markdown, herramientas, preguntas, adjuntos y reintento con confirmación.
- **Footer y composer:** el footer usa el degradado vertical Eta (0% transparente, 26% 86%,
  55% 98%, 100% opaco), columna de 820 dp y padding 14/14/14/10; el feed recibe
  `bottomPadding = footerHeight` medido con `onSizeChanged` para que el último mensaje no quede
  tapado. El composer replica `composerPanel` (cristal con `appGlassPanel` y fallback
  `surfaceContainer` + borde 0.5 dp), interior 10×8, editor 6×5 con mínimo 56 dp, fila de
  acciones de 48 dp y botones de icono (40 dp/24 dp) más enviar/encolar y detener circulares
  de 32 dp. Se conservan adjuntos, `/`, menciones, drag&drop, cola, `compact`, `/stop`, atajos
  y las acciones de inicio (importar, herramientas, micrófono).
- **Controles e inicio:** workspace/modelo/agente/permisos/plan/thinking usan
  `DesktopControlChip`; se retiran el orbe de bienvenida y el lavado radial del inicio LIX y del
  chat vacío de OpenCode, con saludo `headlineSmall` y espaciado compacto.
- **Feed:** nuevo botón flotante «Ir al final» (`uiSurfacePanel(CircleShape)`) cuando hay
  historial por debajo; el espaciado entre mensajes pasa a los propios mensajes.
- **Validación:** CI `52584053570` ✅. Instalador
  `AntiGem-Universal-PC-1.0.16-x64.exe` (182.517.248 bytes, SHA-256
  `c69448041dd681d51ea0181de58f3a312488e06db337d9cd1b528a9e806271c4`). Release
  `pc-v1.0.16-phase1` publicada; commit `102fd03`.

## 1.0.15: diálogos sobre el chat, adb sin VPN, CERT_NOT_YET_VALID y recortes de interfaz

- **Error nativo «layouts are not part of the same hierarchy»:** el feed del chat desktop envuelve los
  mensajes en `SelectionContainer` (`LocalUiSelectionHost.current.Selectable`). En Compose Multiplatform
  1.13 los `AlertDialog`/`Dialog` se dibujan en un `ComposeSceneLayer` que hereda el contexto de
  composición del chat (incluido su `LocalSelectionRegistrar`), así que el texto del diálogo se
  registraba en la jerarquía de selección del feed y al redibujar/limpiar la selección fallaba
  `NodeCoordinator.findCommonAncestor`. Se añadió `DesktopDialog { ... }` en
  `ai.antigem.desktop` (`DesktopDialogSafety.kt`), que envuelve el contenido en `DisableSelection`
  (registrar nulo), y se aplicó a todos los diálogos desktop (REA/confirmaciones, Codex, historial,
  guardado sin enviar, GitHub, plugins, proveedores, documentos markdown, lightbox de imágenes, enlaces
  y salidas completas). Los diálogos con texto seleccionable que crean su propio `Selectable` dentro
  conservan la selección. En común se envolvió `ChatDropdownMenu` en `DisableSelection` (reproporciona
  el `compositionLocalContext` del ancla en el overlay) y los `DropdownMenu` de OpenCode y Codex.
- **`adb` sin VPN:** `https://dl.google.com/android/repository/platform-tools-latest-windows.zip`
  devuelve 404 en algunas regiones; en `agy_ide_bridge/pkg/rea/rea.go` se añadió `adbMirrors` con
  `redirector.gvt1.com`, `dl.google.com` y `mirrors.cloud.tencent.com/AndroidSDK/...` (todos el mismo
  zip de platform-tools). `installAdb` los prueba en orden con `InstallZipTool`, manteniendo la
  descarga reanudable `.rea-adb.zip.part`, y resume los errores de todos los espejos si fallan.
- **`CERT_NOT_YET_VALID`:** `OpenCodeTranscript` reconoce el error (y el cuerpo HTTP de la respuesta)
  y muestra título/mensaje localizados (`agent.openCodeTranscript.certificateNotYetValid` y `...Help`)
  explicando que el reloj de Windows suele estar atrasado, con pasos para sincronizar hora/zona y
  revisar VPN/proxy, conservando el detalle original. Se añadió `DesktopClockCheck` (cabecera `Date`
  de `https://github.com/` por HTTPS en IO, con timeouts) y `Main.kt` muestra al arrancar el aviso
  descartable `desktopAttach.clockSkewWarning` si el desfase supera 2 minutos. Claves nuevas en
  `app/src/main/assets/i18n/en.json` y `desktop/desktopApp/src/main/resources/i18n/es.json`.
- **Recortes de interfaz:** `DesktopLixHome` centra el contenido con `heightIn(min = viewport)` dentro
  del scroll (sin peso que comprima en ventanas bajas) y el rail de iconos usa scroll si la altura es
  menor de 430 dp; el estado de conexión del inicio muestra spinner mientras conecta y solo el botón
  Reintentar cuando falla. En Ajustes, los chips de Apariencia y los botones de REA usan `FlowRow`
  (varias filas) y el título usa elipsis. Aviso de advertencia descartable en `DesktopShell`.
- **Publicado:** `pc-v1.0.15-phase1` ✅ (CI `52572280507`);
  `AntiGem-Universal-PC-1.0.15-x64.exe` (182.480.384 bytes,
  SHA-256 `404126602fd378c9fee4799f87a48e0db2fe97a35937940118d5ece67cccdbb1`).
- **Pendiente:** verificar en Windows el reintento de respuesta y los diálogos/menús sobre el chat,
  la instalación de `adb` sin VPN (y actualización sobre 1.0.14 conservando descargas `.part`),
  el aviso de reloj desincronizado y el nuevo mensaje de `CERT_NOT_YET_VALID`, y el aspecto del inicio,
  Ajustes y REA en ventanas pequeñas. Queda pendiente comprobar si la fecha real del PC del usuario está
  atrasada (sincronizar hora en Windows resuelve el fallo de certificado).


## 1.0.14: REA en modo lazy, Node.js 24 portable y rea-agents/adb/rizin

- **Error de tokens de OpenCode:** `launcherEnv` registraba REA con `REA_MODE=direct` y
  `REA_GROUPS=all` (o la selección), anunciando hasta 288 herramientas (~477 KB ≈ 119k tokens de
  esquemas por petición). Eso agotaba al instante el límite gratuito del modelo de OpenCode Zen
  (`Free usage limit reached`). Ahora `launcherEnv` usa `REA_MODE=lazy` y `REA_DIRECT_GROUPS=""`:
  solo se anuncian `rea_tools`, `rea_tool_info`, `rea_call` y `rea_call_change` (~3 KB). Además
  `Manager.SyncMcp()` se ejecuta al arrancar el bridge y reescribe el MCP `rea` ya registrado con el
  entorno nuevo (y `runInstall` lo refresca al terminar cualquier instalación).
- **Error de instalación de `rea-agents`:** el Node portátil 22.11.0 no cumple el `engines.node`
  de `rea-agents@latest` (`^22.23.4 || ^24.22.1 || >=26.12.1`), y en Windows se invocaba `npm.cmd`
  directamente con `exec.Command`. Se actualizó `NodeVersion` a `24.24.0` (`noderuntime`), se instala
  en `%LOCALAPPDATA%\AntiGem\tools\node-v24.24.0` (versionado para no chocar con archivos bloqueados
  del Node antiguo; parte `.part` versionada `node-24.24.0`), `NodeExePath()` solo acepta la versión
  mínima (22.11.0 deja de ser válido y se actualiza), se añadió `AnyNodeExePath()` para el filtro MCP,
  `NpmCLIPath()` (`node_modules/npm/bin/npm-cli.js`) y `installRea` ejecuta
  `node.exe npm-cli.js install -g rea-agents@latest --prefix …` (fallback `cmd.exe /C npm.cmd`).
  `installRea` e `installLauncher` aseguran Node 24 aunque se instale solo ese componente; estado
  `rea` exige `rea.cmd` y `node_modules/rea-agents/package.json`. `DesktopExtensionRuntime.kt`
  resuelve `tools/node-v24.24.0`, ignora el Node antiguo y fuerza la descarga/actualización; se
  añadieron los directorios versionados a `config.ToolBinDirs()`.
- **Herramientas opcionales:** `adb`/`fastboot` (platform-tools oficiales de Google) y `rizin`
  (Windows shared64 v0.9.1) se instalan ya de forma portátil en `tools/rea/adb` y `tools/rea/rizin`
  (componentes `adb` y `native`, botones individuales y presets). `installZipTool` reconoce
  `rea-adb` y `rea-rizin`. El preset «Todos los componentes portátiles» ya no falla por
  `objdump`, `hermes-dec`, `gdb` y `binwalk` (siguen siendo externos opcionales, indicados en la UI).
  Se añadió el aviso `desktopRea.lazyMode` y se actualizaron `en.json`/`es.json`.
- **Publicado:** `pc-v1.0.14-phase9` ✅ (CI `52392654880`);
  `AntiGem-Universal-PC-1.0.14-x64.exe` (182.464.000 bytes,
  SHA-256 `6af77d3c8d863dd81f2e934dd82ec18bd0b8bae7a15c98480679b2f5049ebb28`).
- **Pendiente:** probar en Windows la actualización sobre 1.0.13 (debe descargar Node 24 al pulsar
  instalar y registrar REA en modo lazy), instalar `rea-agents`, `adb` y `rizin`, verificar que
  OpenCode lista solo las 4 herramientas gateway y que `rea_tools`/`rea_call` funcionan. El límite
  gratuito de OpenCode Zen es del servidor: si la cuenta ya lo agotó, debe esperar a que se renueve
  o conectar un proveedor/API key en **Ajustes → Proveedores**. Quedan como externos opcionales
  `objdump`, `hermes-dec`, `gdb` y `binwalk`.


## 1.0.13: corrección de Ajustes → Rea, ingeniería inversa

- **Causa:** `DesktopSettingsPane` ya aplica `Column(...verticalScroll(...))` a todas las páginas de
  Ajustes, y `DesktopReaSettingsContent` añadía un segundo `Column(Modifier.fillMaxSize().verticalScroll(...))`.
  El scroll anidado se medía con altura máxima infinita y lanzaba `IllegalStateException` al abrir la página.
- **Arreglo:** `DesktopReaSettingsContent` usa `Modifier.fillMaxWidth()` sin scroll propio (hereda el de
  `DesktopSettingsPane`), y el bloque de salida de `doctor` pone `heightIn(max = 220.dp)` **antes** de
  `verticalScroll` para acotar la altura del contenedor desplazable.
- **Publicado:** `pc-v1.0.13-phase6` ✅; `AntiGem-Universal-PC-1.0.13-x64.exe` (182.451.712 bytes,
  SHA-256 `0a5c675ac8a2180f3969bbf57b40dd6046e7b44d4bde327029dc5f0ddda7f159`).
- **Pendiente:** verificar en Windows la apertura de REA, el doctor y el resto de flujos de 1.0.12.


## AntiGem Universal PC (Windows): inicio LIX, REA portátil y correcciones 1.0.12

- **Status:** Added in `pc-v1.0.12-phase5`, built in GitHub Actions (`packageVersion` y `exePackageVersion` 1.0.12).
- **Inicio LIX visible desde el primer frame:** `DesktopLixHome.kt` dibuja la ventana/card oscura redondeada,
  rail de iconos, orbe degradado central, saludo (`desktopHome.*`), composer y tres tarjetas de sugerencias.
  `DesktopShell.kt` lo muestra siempre que no hay chat con mensajes ni Ajustes abiertos; `Main.kt` abre
  automáticamente OpenCode al adjuntar el bridge local para que el composer y las sugerencias estén activos
  sin pasar por la pantalla anterior. El rail y el drawer de historial reutilizan la navegación existente.
- **REA en Windows:** `agy_ide_bridge/pkg/rea/rea.go` expone `/api/rea/status|install|tools|groups|doctor|mcp|uninstall`
  y provisiona (descargas reanudables `.part`, igual que git/gh/Node) Java 21 headless de Adoptium, Node.js,
  `rea-agents` (npm), `jadx-headless-mcp-0.8.0-all.jar`, `apktool.jar`, `rea-filter.mjs` y `groups.default.json`
  desde `antigem/antigem_plugins@main`, parcheando los `spawn("rea", ...)` a `rea.cmd` con `shell: true`.
  Genera `rea-mcp.cmd` y `rea-shell.cmd` con el entorno REA y registra el servidor MCP `rea` en OpenCode
  (`PUT /api/opencode/mcp/rea`) respetando `defaultSelection` de `groups.json`. `DesktopReaSettings.kt`
  añade **Ajustes → Rea, ingeniería inversa** con instalación por preset/componente, progreso, estado,
  grupos, `doctor` y registro MCP. El repositorio oficial `antigem/antigem_plugins` ya está por defecto en
  **Ajustes → Repositorios**.
- **Correcciones:** `Throwable.isCancellation()` detecta cancelaciones envueltas al inspeccionar/instalar plugins;
  `SessionJournal.migrateLegacyOpenCodeDrafts` y `OpenCodeChatBackend.startNewChat` renumeran borradores
  antiguos a ids `ses_` para evitar `Expected a string starting with "ses" at ["id"]`; `Main.kt` instala un
  `UncaughtExceptionHandler` que registra fallos de arranque del JVM en `desktop.log` (antes «Failed to launch JVM»).
- **Verificación:** CI `windows-latest` ✅ (`pc-v1.0.12-phase5`); `AntiGem-Universal-PC-1.0.12-x64.exe`
  (182.451.712 bytes, SHA-256 `5b1435900307d1157318f32b18734774b670b1997b3eabb71c17d5ba4297176d`).
  Pendiente comprobar en Windows el aspecto del inicio, la instalación de REA y la carga del plugin REA desde
  el repositorio oficial, además de la actualización sobre 1.0.11 sin borrar datos.


## AntiGem Universal PC (Windows): runtime Node/plugins y nuevo inicio 1.0.11

- **Status:** Added in `pc-v1.0.11-phase4`, built in GitHub Actions.
- **Feature:** runtime **Node.js portátil** (`%LOCALAPPDATA%\AntiGem\tools\node`, v22.11.0 LTS, ZIP reanudable con
  `.node.zip.part`) gestionado por `/api/node/status|install` (`agy_ide_bridge/pkg/noderuntime`). La app
  (`DesktopExtensionRuntime.kt`) copia `browser-runtime/*.mjs` a `%LOCALAPPDATA%\AntiGem\browser-runtime`,
  arranca `extension-host.mjs --serve --port 8865` con `--root %USERPROFILE%\.antigem\browser-extensions` y
  carga uno a uno los plugins habilitados y aprobados desde `%USERPROFILE%\extensions` (mismo patrón que
  Android). Cada plugin con herramientas MCP o skills se registra en OpenCode con `PUT /api/opencode/mcp/{name}`
  (`http://127.0.0.1:8865/mcp?extension=<id>`, cabecera `X-Device-Id`) y se elimina al desactivarlo. El ID
  local se guarda en `%LOCALAPPDATA%\AntiGem\config\extension-device-id.txt` y el log en
  `%LOCALAPPDATA%\AntiGem\logs\extension-host.log`.
- **Wiring:** `Main.kt` vincula `DesktopExtensionRuntime` al `appScope`/`roots`/bridge y dispara `sync` cuando se
  adjunta el bridge local; `DesktopPluginsSettings.kt` sincroniza tras refrescar/instalar/actualizar/activar/
  recargar/eliminar/aprobar/restaurar y muestra `DesktopExtensionRuntimeStatus` (descarga con porcentaje,
  sincronización, listo con versión o error con Reintentar). Se eliminó la nota antigua que decía que Windows
  no tenía runtime.
- **Future/1.0.11:** el host de extensiones comparte `browser-runtime/extension-host.mjs` con Android; se
  adaptaron `runtime.getPlatformInfo` (win/mac/linux/android) y `filePath` (rutas Windows, comparación sin
  distinguir mayúsculas, `~` con `\\` y fallback de home en Android). El bridge Go no implementa aún
  `/api/browser/*` (automatización de navegador de plugins); los plugins con MCP/skills que no usan navegador
  funcionan. Evaluar endpoints de navegador en una fase posterior.
- **OpenCode resumible:** `pkg/opencode/install.go` descarga a `.download-<version>-<target>.tgz.part` con
  `Range`, reintentos, cliente HTTP/1.1, `Accept-Encoding: identity`, SHA-512 con soporte de múltiples hashes
  del registro y limpieza del parcial asegurando cerrar el archivo antes de borrar (Windows). `uninstallTargets`
  limpia también los `.part`.
- **UI inicio OpenCode:** en `OpenCodeView.kt`, cuando `currentConversation != null`, `messages.isEmpty()`,
  sin carga/streaming/error/permisos pendientes, se muestra pantalla de bienvenida: orbe con degradado y logo
  `AgentKind.OPENCODE`, saludo/subtítulo (`desktopHome.*`), tres tarjetas de sugerencias que rellenan el
  borrador, chips de workspace/agente y composer central con placeholder propio y acciones Importar archivo,
  Herramientas (inserta `/` si está vacío), micrófono (aviso `desktopHome.voiceUnavailable`) y enviar. Se
  conservan `OpenCodeControlsBar`, feed, permisos, cola, composer normal, historial y proveedores.
- **i18n:** claves `desktopPlugins.runtime*` y `desktopHome.*` añadidas al final de `en.json` y `es.json`.
- **Deferred:** probar en Windows el primer arranque con descarga de Node, carga de un plugin MCP/skill real en
  OpenCode, reinicio de la app con plugin ya activo y el rediseño visual en ventana estrecha/oscura/clara y
  texto grande. Validar que el host mata procesos huérfanos (usa `AGY_PARENT_PID`).

## AntiGem Universal PC (Windows): corrección de Plugins 1.0.10

- **Status:** Fixed in `pc-v1.0.10-phase4`, built in GitHub Actions.
- **Bug:** las tarjetas de repositorio y los diálogos de instalar/actualizar mostraban
  “The coroutine was canceled because it left the composition”. `WorkspaceController.pluginsTransport()`
  devolvía una instancia nueva de `OpenCodeBridgeTransport` en cada recomposición, así que
  `remember(transport)` recreaba `DesktopPluginClient` y `LaunchedEffect(client, …)` cancelaba
  continuamente las peticiones; `runCatching` capturaba `CancellationException` y la mostraba como error.
- **Fix:** transporte cacheado por `BridgeGeneration` en `WorkspaceController`; el contenido de Plugins
  observa `workspace.state` para reconectar cuando el puente se adjunta; todas las rutas asíncronas
  (`runOperation`, `pickZip`, `installZip`, `DesktopRepoDetailsDialog`, `DesktopPluginRepositories.refresh/install`
  y efectos de carga) relanzan `CancellationException` y solo muestran errores reales. `init()` de repositorios
  ya no muta estado durante la composición. La confirmación de instalación desde repositorio muestra permisos
  añadidos reales y distingue instalación de actualización.

## AntiGem Universal PC (Windows): plugins y repositorios 1.0.9

- **Status:** Added in `pc-v1.0.9-phase4`, built in GitHub Actions.
- **Feature:** **Ajustes → Plugins** (`DesktopPluginsSettings.kt`, `DesktopPlugins.kt`) reutiliza el contrato HTTP
  `/api/custom-plugins/*` del bridge Go y los DTOs/formatos de la app Android (`manifest.json`, `mcp_tools`,
  `skills/*.md`, ZIP, repositorios `antigem-plugins.json`, `.antigem-source.json`, aprobaciones y progreso real).
- **Wiring:** `WorkspaceController.pluginsTransport()` expone `BridgeGeneration.openCodeTransport()` sobre
  `DesktopPluginClient`; `SETTINGS_PLUGINS` y `SETTINGS_PLUGIN_REPOSITORIES` en `DesktopNavigation.kt`, con link
  title-only `Icons.Outlined.Extension` y tarjetas agrupadas según las reglas de Settings.
- **Storage:** repositorios del usuario en `%LOCALAPPDATA%\AntiGem\plugin-repositories.json` (oficiales
  `antigem/antigem_plugins` y `dipeshkrydv/antigem_plugins` por defecto, igual que Android); plugins en
  `~/extensions` y aprobaciones en `~/.antigem/plugin-approvals.json` gestionados por el bridge.
- **i18n:** nuevas claves `desktopPlugins.*` al final de `en.json` y `es.json`; el resto reutiliza claves
  `settings.webViewExtensions.*`, `settings.pluginRepositoriesTab.*`, `settings.pluginDetails.*`,
  `settings.extensions.*`, `browser.extensionManager.*` y `browser.pluginRepositories.*`.
- **Windows:** no se incluye el host de extensiones Node.js (`extension-host.mjs`) que usa Android, así que la
  gestión interna (instalar, actualizar, activar, eliminar, repositorios, aprobaciones, skills) funciona, pero
  ejecutar scripts de navegador y herramientas MCP de extensiones requiere un runtime Node ausente en PC.
- **Deferred:** añadir el host Node.js empaquetado si se quiere ejecutar el código de los plugins en Windows;
  probar en el PC la aprobación de plugins y la instalación desde los repositorios oficiales.

## AntiGem Universal PC (Windows): proveedores y API keys 1.0.8

- **Status:** Added in `pc-v1.0.8-phase4`, built in GitHub Actions.
- **Feature:** **Ajustes → Proveedores** (`SETTINGS_PROVIDERS`, `DesktopProvidersSettings.kt`) reutiliza el
  contrato de proveedores de Android (`OpenCodeBridgeClient`, `OpenCodeAuth`) para configurar API keys,
  OAuth, credenciales externas, cuentas múltiples, modelos activables y proveedores personalizados
  (OpenAI/OpenAI Responses/Anthropic, `fetchModels`, capacidades y timeout) sin necesitar un chat abierto.
- **Wiring:** `WorkspaceController.openCodeClient()` crea un `OpenCodeBridgeClient` sobre
  `BridgeGeneration.openCodeTransport()` del bridge local adjunto y lo invalida al desconectar;
  `DesktopOpenCodeController.refreshModelsAfterProviderChange()` refresca los modelos si hay sesión activa.
- **i18n:** nuevas claves `desktopProviders.*` añadidas al final de `en.json` y `es.json`; el resto reutiliza
  claves existentes de proveedores/ajustes/agentes.
- **Android:** sin cambios funcionales; CI sigue compilando solo el escritorio Windows.
- **Deferred:** la sección usa claves i18n existentes en su mayoría; revisar en el PC la lista real de
  proveedores que devuelve el bridge y el flujo OAuth con navegador (callback local). No hay tests de UI
  nuevos para los diálogos de proveedores; añadir pruebas Compose cuando se estabilice el diseño.

## AntiGem Universal PC (Windows): chat OpenCode 1.0.7

- **Status:** Fixed in `pc-v1.0.7-phase4`, built in GitHub Actions.
- **Reported symptom (1.0.6):** OpenCode chat failed with every model on new conversations; server replied `Expected a string starting with "ses"`.
- **Root cause:** `DesktopOpenCode.newChat()` created temporary draft ids as `opencode-new-<uuid>` and `OpenCodeChatBackend.dispatchPrompt()` sent that id in `POST /session`. OpenCode only accepts session ids in its `ses_...` format.
- **Fix:** New desktop drafts use `OpenCodeChatBackend.newId("ses", descending = true)`. Existing drafts persisted by older versions (`opencode-new-...`) are migrated in `SessionJournal` before the session starts, preserving draft text, attachments and queue keys. 1.0.6's crash containment and `desktop.log` remain in place.
- **Deferred:** Keep an eye on `SessionJournal` validation when changing draft id formats; no test yet covers the OpenCode legacy-id migration.

## Termux:X11 (`ai.antigem.x11`): `BadParcelableException` — missing `CREATOR` on `ViewPager$SavedState`

- **Status:** Patched in the separate local `termux-x11/` checkout. The signed companion APK release is pending.
- **Reported symptom:** Crash reported via AntiGem's `CrashHandler` under `ai.antigem` during `ActivityThread.handleStartActivity` → `Activity.performRestoreInstanceState` → `Activity.onRestoreInstanceState` → `PhoneWindow.restoreHierarchyState`:
  ```text
  android.os.BadParcelableException: Parcelable protocol requires a Parcelable.Creator object called CREATOR on class androidx.viewpager.widget.ViewPager$SavedState
  Caused by: java.lang.NoSuchFieldException: CREATOR
  ```
  There is no AntiGem activity frame in the stack trace, and nothing new appears in `Last screens`.
- **Root cause:**
  - `antigem-termux-x11-sharedUid.apk` (`ai.antigem.x11`) declares both `android:sharedUserId="ai.antigem"` and `android:process="ai.antigem"` (see `app/src/main/java/ai/antigem/data/x11/X11DesktopManager.kt`), so its activities run inside AntiGem's process and uncaught exceptions hit AntiGem's `CrashHandler`. Because `CrashBreadcrumbs` is registered on `AntiGemApplication` (not Termux:X11's `com.termux.x11.LorieApp`), Termux:X11 screens never appear in `Last screens`.
  - The affected build's `com.termux.x11.MainActivity` uses `androidx.viewpager.widget.ViewPager` (`getTerminalToolbarViewPager()`) for its extra-keys toolbar and inherits `AppCompatActivity`'s state restoration.
  - R8 in `antigem-termux-x11-sharedUid.apk` stripped the static `CREATOR` field from `androidx.viewpager.widget.ViewPager$SavedState` — and from all 15 other `*SavedState` classes in that APK (`AbsSavedState`, `Toolbar$SavedState`, `SearchView$SavedState`, `AppCompatSpinner$SavedState`, `NestedScrollView$SavedState`, `RecyclerView$SavedState`, `LinearLayoutManager$SavedState`, `StaggeredGridLayoutManager$SavedState`, and all `androidx.preference.*SavedState` classes).
  - AntiGem's own `app/proguard-rules.pro` and `SafeActivity` / `SafeComponentActivity` guards only affect AntiGem's APK (which does not package `androidx.viewpager`).
- **Fix:** `lorie-app/proguard-rules.pro` keeps `Parcelable.CREATOR` fields in the companion APK. `MainActivity` and `LoriePreferences` catch `BadParcelableException` during view-state restoration and log the skipped state.
- **Release:** Ship the fix in a new signed `antigem-termux-x11-sharedUid.apk` from `antigem/termux-x11`.
