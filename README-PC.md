# AntiGem Universal PC (Windows)

Versión de escritorio para Windows de [AntiGem](https://github.com/antigem/antigem),
basada en el fork [`gabrielrodriguezgonzalez/antigem`](https://github.com/gabrielrodriguezgonzalez/antigem)
(`7c4e4b7`), con **OpenCode** como agente principal y conexión mediante **Token de GitHub (PAT)**.

El proyecto Android original se conserva intacto en este repositorio. El trabajo de Windows
vive en `desktop/` y en los archivos compartidos que ese build consume explícitamente.

## Estado actual

| Fase | Contenido | Estado |
|---|---|---|
| 0 | Repositorio nuevo sembrado desde el fork, historial limpio | ✅ |
| 1 | `TargetFormat.Exe`, icono `.ico`, workflow `build-windows.yml` en `windows-latest` | ✅ |
| 1.1 | Selector de idioma al primer arranque y en Ajustes (Español/English), español integrado, acceso directo al escritorio, versión 1.0.1 | ✅ (compilado en Actions) |
| 2 | Bridge Go integrado en el `.exe`, arranque y conexión automáticos, OpenCode descargado/instalado e iniciado vía bridge (`@opencode/cli-windows-x64`) | ✅ (compilado en Actions) |
| 3 | Login PAT (Credential Manager) → `git`/`gh` portátiles → clonar/sincronizar repositorios | ✅ (1.0.4, compilado en Actions) |
| 4 | Chat funcional con OpenCode (streaming, modelos, aprobaciones, historial) | ✅ (1.0.5, compilado en Actions) |
| 4.1 | Corrección del cierre inesperado durante respuestas largas y log de errores (`%LOCALAPPDATA%\AntiGem\logs\desktop.log`) | ✅ (1.0.6, compilado en Actions) |
| 4.2 | Chat OpenCode operativo en conversaciones nuevas (`ses_` nativo y migración de borradores antiguos) | ✅ (1.0.7, compilado en Actions) |
| 4.3 | **Ajustes → Proveedores**: API keys/OAuth/cuentas de otros proveedores, modelos activables y proveedores personalizados compatibles (como Android) | ✅ (1.0.8, compilado en Actions) |
| 4.4 | **Ajustes → Plugins**: instalación interna desde ZIP o repositorios de GitHub, búsqueda, permisos, aprobación, actualización, exportación y eliminación (compatible con Android) | ✅ (1.0.9/1.0.10, compilado en Actions) |
| 4.5 | **Runtime Node.js portátil** y host de extensiones: ejecuta plugins aprobados, registra sus herramientas MCP/skills en OpenCode y muestra estado/progreso en Ajustes → Plugins | ✅ (1.0.11, en Actions) |
| 4.6 | **Nuevo inicio del chat OpenCode** (estilo LIX adaptado): orbe con logo, saludo, sugerencias que rellenan el borrador, composer central con chips de proyecto/agente y acciones Importar/Herramientas/voz/enviar | ✅ (1.0.11, en Actions) |
| 4.7 | Descargas reanudables y actualización sin borrar lo ya descargado/instalado (OpenCode, git, gh, Node, datos de usuario) | ✅ (1.0.11, en Actions) |
| 5 | Terminal PowerShell/CMD + editor JVM | ⏳ |
| 6 | Firma Authenticode, actualizaciones automáticas, rollback | ⏳ |

## Compilación (solo GitHub Actions)

Nada se compila en el teléfono ni hace falta JDK, Go o Node en el PC:

1. En GitHub → **Actions → Build AntiGem Windows (.exe) → Run workflow**.
2. Descargar el artefacto `AntiGem-Universal-PC-windows-x64` o el `.exe` del Release.
3. Ejecutar el instalador en Windows 10/11 x64 (instalación por usuario, sin elevación).

Detalles técnicos: JDK 21 Temurin x64, Go 1.26.12, Gradle 9.6.1, Compose Desktop 1.13.0,
Kotlin 2.5.0, WiX 3.11 para `jpackage --type exe`. `upgradeUuid` fijo para que las
actualizaciones substituyan la instalación sin tocar `%LOCALAPPDATA%\AntiGem`.

## Requisitos del PC de prueba

- Windows 10/11 de 64 bits.
- Conexión a Internet para descargar el CLI de OpenCode la primera vez (~250 MB, desde el registro
  oficial de npm) y para GitHub.
- Cuenta de GitHub con un Personal Access Token con scopes `repo`, `read:org`, `workflow`
  (los tokens de grano fino también funcionan si tienen acceso a los repositorios).

## Fase 2: qué hace la app al abrirse

1. Si no hay un bridge escuchando en `127.0.0.1:1234/api/health` con la versión esperada, arranca
   `agy_ide_bridge.exe` (incluido en el instalador, sin consola) con
   `--no-hub --no-claude --no-codex --no-dsh --no-proxy-headers`. El log queda en
   `%LOCALAPPDATA%\AntiGem\logs\bridge.log`.
2. El token del bridge (12 caracteres) vive en `%USERPROFILE%\.antigem_bridge\csrf_token.txt`;
   nunca se pasa por línea de comandos ni aparece en la UI. Si ya existe un token válido se reutiliza.
3. Se conecta automáticamente al perfil local guardado (o crea uno nuevo la primera vez) mediante el
   almacén de credenciales de Windows.
4. Consulta `GET /api/opencode/status`; si OpenCode no está instalado lanza
   `POST /api/opencode/cli/install` (descarga `@opencode/cli-windows-x64`, verifica el SHA-512 del
   registro y extrae `package/bin/opencode.exe` en `%USERPROFILE%\.opencode\bin`), sigue el progreso con
   `GET /api/opencode/cli/job` y arranca el servidor con `POST /api/opencode/start`.
5. Al cerrar la app solo se detiene el bridge que ella misma arrancó; un bridge externo se respeta.
6. El estado del bridge y de OpenCode aparece en la pantalla principal y en **Ajustes → OpenCode CLI**
   (instalar/reintentar e iniciar/reiniciar servidor).

## Fase 3: GitHub (PAT → git/gh → repositorios)

1. En **Ajustes → GitHub** (o desde la tarjeta de la pantalla principal) se pulsa
   **Iniciar sesión con token**. El token se escribe directamente en el
   Administrador de credenciales de Windows como credencial genérica
   `AntiGem/bridge/github-token` mediante un campo de contraseña nativo de Swing; nunca entra en el estado
   de Compose, no se envía en el cuerpo de ninguna petición y los logs de `/api/github/` se redactan.
2. La app llama a `POST /api/github/login`; el bridge lee el PAT de Credential Manager, lo valida con
   `GET https://api.github.com/user` y comprueba los scopes (`X-OAuth-Scopes`). El inicio de sesión termina
   en cuanto se valida el token; las herramientas se instalan aparte.
3. La primera vez el bridge descarga y extrae con protección zip-slip, en segundo plano:
   - MinGit `2.56.1.2` (64 bits, ~57 MB comprimido) → `%LOCALAPPDATA%\AntiGem\tools\git`
   - GitHub CLI `gh 2.108.0` (~13 MB) → `%LOCALAPPDATA%\AntiGem\tools\gh`

   La app consulta `GET /api/github/status` cada ~0,8 s y muestra en vivo la fase, el porcentaje y los MB
   descargados (`progress` en la respuesta). La descarga usa HTTP/1.1, guarda un archivo `.part`
   reanudable (`Range`), corta conexiones sin datos durante 60 s y reintenta hasta 8 veces con espera
   creciente; si la app se cierra a medias, al volver a iniciarla continúa desde lo descargado. Si falla,
   **Ajustes → GitHub** muestra el error y el botón **Reintentar herramientas**.
4. Configura `git` global solo donde falta: `user.name`/`user.email` a partir de la cuenta (o el correo
   noreply de GitHub) y el credential helper para `https://github.com`:
   `!"<ruta>\agy_ide_bridge.exe" git-credential`. El helper (`agy_ide_bridge.exe git-credential get`)
   devuelve el PAT desde Credential Manager a git sin escribirlo en `.gitconfig`.
5. Configura `gh` sin `gh auth login`: guarda el token en Credential Manager
   (`gh:github.com:<login>`) y escribe solo los metadatos en
   `%APPDATA%\GitHub CLI\hosts.yml` (preservando otros hosts).
6. **Repositorios** lista los repos accesibles (`GET /api/github/repos`), indica cuáles ya están clonados
   y permite:
   - **Clonar** en `%USERPROFILE%\AntiGem Projects\<repo>` (`POST /api/github/clone`), validando el
     nombre `owner/repo` y la ruta destino.
   - **Sincronizar** con `git fetch --prune` + `git pull --ff-only` (`POST /api/github/sync`), sin forzar
     historiales divergentes.
   - **Abrir carpeta** en el Explorador o **Abrir como proyecto** en AntiGem.
7. **Cerrar sesión** borra el PAT de Credential Manager, la credencial de `gh`, `hosts.yml` de GitHub y la
   caché `%LOCALAPPDATA%\AntiGem\config\github.json`; los proyectos clonados permanecen.
8. Endpoints nuevos del bridge: `GET /api/github/status`, `POST /api/github/login`,
   `POST /api/github/logout`, `POST /api/github/install`, `GET /api/github/repos`, `POST /api/github/clone`,
   `POST /api/github/sync`. `/api/health` incluye `pc_abi` para que la app de escritorio reinicie un bridge
   antiguo que hubiera quedado en ejecución tras actualizar.
   El archivo `github.json` solo guarda metadatos públicos de la cuenta (login, nombre, avatar, contadores,
   scopes), nunca el token.

## Fase 4: chat con OpenCode

1. Al conectarse al bridge (tras la instalación automática de OpenCode de la Fase 2), la pantalla principal
   abre directamente el chat de OpenCode. La tarjeta **Abrir OpenCode** y **Ajustes → OpenCode CLI** permiten
   volver a abrirlo; Codex sigue accesible desde el panel de conexiones.
2. La barra superior del chat permite elegir workspace (incluidos los repos clonados en la Fase 3), modelo,
   agente (`build`/`plan`), modo de permisos (_ask_, _auto_, reglas de OpenCode) y nivel de esfuerzo/pensamiento.
3. Las respuestas llegan en streaming; los permisos y formularios de herramientas se aprueban o rechazan en
   el propio chat, y los mensajes se pueden encolar, editar, reintentar, bifurcar o exportar a Markdown.
4. El historial lateral agrupa conversaciones y borradores por perfil, con búsqueda, filtros, fijado,
   archivo, renombrado y eliminación. Las preferencias (modelo, agente, permisos, modelos ocultos) se guardan
   en `%LOCALAPPDATA%\AntiGem\config`.
5. **Ajustes → Proveedores** (versión 1.0.8) permite configurar las API keys/cuentas de otros proveedores
   de modelos sin abrir un chat:
   - **Proveedores conectados**: cuentas guardadas por proveedor, añadir otra cuenta, usar una credencial,
     renombrarla o desconectarla.
   - **Conectar**: accesos rápidos (ChatGPT/OpenAI, GitHub Copilot, Claude, SuperGrok/xAI, OpenCode Zen/Go,
     OpenRouter, Anthropic) y lista completa con búsqueda; cada proveedor muestra sus métodos de OpenCode
     (API key, OAuth en navegador/código de dispositivo o credenciales ya presentes en el equipo) y sus
     formularios.
   - **Modelos**: activar/desactivar proveedores y modelos individuales (se aplica al selector de modelos de
     la sesión activa; al cambiar proveedores/credenciales se refrescan los modelos).
   - **Proveedores personalizados**: cualquier API compatible con OpenAI (chat/completions o responses) o
     Anthropic, con URL base, API key opcional (dejar vacío conserva la guardada; `-` la borra), timeout de
     respuesta y modelos descargados desde el endpoint o añadidos a mano, con búsqueda, filtros y
     capacidades (imágenes, razonamiento, niveles de esfuerzo y herramientas).
   Los datos se guardan en la configuración de OpenCode del bridge local; la app solo los envía al bridge
   autenticado (`127.0.0.1`).

## Fase 4.5: runtime de plugins y nuevo inicio (1.0.11)

1. Al conectarse al bridge local, la app sincroniza los plugins habilitados y aprobados. Si falta Node.js,
   llama al nuevo endpoint del bridge `POST /api/node/install` y sigue `GET /api/node/status`; el ZIP de
   Node.js 22.11.0 LTS se descarga de forma reanudable a `%LOCALAPPDATA%\AntiGem\tools\node` (archivo
   parcial fijo `.node.zip.part` con `Range`, reutilizado entre reintentos y actualizaciones).
2. La app copia `browser-runtime/*.mjs` (empaquetados como recursos del instalador) a
   `%LOCALAPPDATA%\AntiGem\browser-runtime` y arranca
   `node.exe --experimental-vm-modules extension-host.mjs --serve --port 8865 --root %USERPROFILE%\.antigem\browser-extensions --device-id <device> --bridge-url http://127.0.0.1:1234`.
   El log queda en `%LOCALAPPDATA%\AntiGem\logs\extension-host.log`.
3. El host arranca sin cargar plugins de usuario; la app carga/reinicia/descarga uno a uno solo los plugins
   habilitados y aprobados desde `%USERPROFILE%\extensions` (misma carpeta y aprobaciones que Android) y
   suelta los deshabilitados o eliminados. El ID local de dispositivo se guarda en
   `%LOCALAPPDATA%\AntiGem\config\extension-device-id.txt`.
4. Cada plugin con herramientas MCP o skills se registra en OpenCode mediante el bridge
   (`PUT /api/opencode/mcp/{name}`) con URL `http://127.0.0.1:8865/mcp?extension=<id>` y cabecera
   `X-Device-Id`; al deshabilitarlo o eliminarlo se borra del registro. `/api/opencode/mcp` conserva la
   configuración entre reinicios en `mcp_servers.json` del directorio de datos del bridge.
5. **Ajustes → Plugins** muestra el estado real del runtime (descarga de Node con porcentaje, sincronización,
   host listo con versión de Node o error con botón Reintentar).
6. **Inicio del chat OpenCode:** cuando la conversación actual está cargada, sin mensajes y sin streaming ni
   carga, se muestra la nueva pantalla de bienvenida (orbe con degradado y logo de OpenCode, saludo,
   subtítulo, tres tarjetas de sugerencias que rellenan el borrador y composer central con chips del
   workspace y agente). El composer usa el placeholder de inicio e incluye Importar archivo, Herramientas
   (abre el menú de comandos `/`), micrófono (aviso informativo en escritorio) y enviar. El resto del chat
   (controles de workspace/modelo/agente/permisos, historial, permisos, cola, proveedores y plugins) no
   cambia; al enviar el primer mensaje se muestra el feed normal.
7. Descargas reanudables: OpenCode guarda un parcial fijo por versión/plataforma
   (`.download-<version>-<target>.tgz.part`) con `Range`, verificación SHA-512 (admite varios hashes del
   registro) y HTTP/1.1; git/gh/Node usan el mismo descargador ZIP con `.part` fijo. El instalador conserva
   `upgradeUuid` y no toca `%LOCALAPPDATA%\AntiGem`, `%USERPROFILE%\.opencode`, `%USERPROFILE%\extensions`
   ni los proyectos clonados.

## Estructura añadida respecto al fork

- `.github/workflows/build-windows.yml` — compilación y publicación del `.exe`.
- `desktop/desktopApp/resources/windows/antigem.ico` — icono del instalador (generado
  desde `app/src/main/res/mipmap-xxxhdpi/ic_launcher.png` con `scripts/make_windows_icon.py`).
- `desktop/desktopApp/build.gradle.kts` — `TargetFormat.Exe`, `windows {}` (`shortcut = true`),
  `appResourcesRootDir`, versión 1.0.11; empaqueta `resources/windows/agy_ide_bridge.exe` generado por CI y
  `browser-runtime/*.mjs` para el host de extensiones.
- `desktop/desktopApp/src/main/resources/i18n/es.json` — paquete de español de la comunidad
  (repo `antigem/antigem_languages`, commit `23058fe`, SHA-256 `3e446299…`), incluido en el instalador.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/FirstRunLanguageWindow.kt` — selector de idioma
  del primer arranque. La elección se guarda en `%LOCALAPPDATA%\AntiGem\config\language.txt`.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/LocalBridge.kt` — gestor del bridge Go integrado
  (localizar binario, token, arranque, health check, perfil local y auto-conexión).
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/OpenCodeProvisioner.kt` — estado, instalación y
  arranque de OpenCode a través del bridge.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/DesktopDiagnostics.kt` — registro de errores no
  capturados y fallos de la sesión en `%LOCALAPPDATA%\AntiGem\logs\desktop.log` (máx. 4 MB, rota a `.1`).
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/shell/OpenCodePanel.kt` — tarjeta de estado en la
  pantalla principal y en Ajustes → OpenCode CLI.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/shell/DesktopProvidersSettings.kt` — página
  **Ajustes → Proveedores** (cuentas, API keys/OAuth, modelos y proveedores personalizados). Reutiliza
  `OpenCodeBridgeClient`/`OpenCodeAuth` de Android mediante un cliente del bridge local expuesto por
  `WorkspaceController.openCodeClient()`.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/GitHubProvisioner.kt` — estado, login/logout,
  repositorios, clonado y sincronización a través del bridge.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/shell/GitHubPanel.kt` — tarjeta de GitHub en la
  pantalla principal y página completa en Ajustes → GitHub (cuenta, herramientas, identidad, repositorios).
- `agy_ide_bridge/pkg/github/` — credencial de Windows, helper `git-credential`, instalación segura de
  MinGit/`gh`, configuración de git/`gh` y endpoints `/api/github/*`.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/session/DesktopOpenCode.kt` — sesión, controlador e
  historial de OpenCode en el escritorio.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/shell/OpenCodeView.kt` — vista de chat de OpenCode
  e inicio rediseñado (1.0.11).
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/shell/DesktopExtensionRuntime.kt` — gestor del runtime
  Node.js, proceso `extension-host.mjs` y registro de MCP de plugins en OpenCode (1.0.11).
- `agy_ide_bridge/pkg/noderuntime/noderuntime.go` — endpoints `/api/node/status` e `/api/node/install` para el
  Node.js portátil (1.0.11).
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/shell/DesktopActiveChat.kt` — adaptador común de
  chat e historial para OpenCode y Codex.
- `app/src/main/java/ai/antigem/data/agent/opencode/` — contratos neutrales compartidos con Android
  (`OpenCodeSettings`, `OpenCodeBackendHost`, `OpenCodeBridgeTransport`, `OpenCodeChatBackend`).
- `agy_ide_bridge/pkg/opencode/` y `pkg/handlers/debug_uid_*.go` — soporte Windows del CLI de OpenCode.
- `scripts/make_windows_icon.py` — regenerador del icono.

## Licencia

GPL-3.0, heredada del fork de AntiGem (Copyright © 2026 Santosh Kurmi). Ver `LICENSE`.
