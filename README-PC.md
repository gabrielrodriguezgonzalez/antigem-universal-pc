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
| 3 | Primer arranque: login PAT → `git`/`gh` → clonar/sincronizar repos | ⏳ |
| 4 | Chat funcional con OpenCode (streaming, modelos, aprobaciones, historial) | ⏳ |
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
  (en fases posteriores; todavía no pide token).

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

## Estructura añadida respecto al fork

- `.github/workflows/build-windows.yml` — compilación y publicación del `.exe`.
- `desktop/desktopApp/resources/windows/antigem.ico` — icono del instalador (generado
  desde `app/src/main/res/mipmap-xxxhdpi/ic_launcher.png` con `scripts/make_windows_icon.py`).
- `desktop/desktopApp/build.gradle.kts` — `TargetFormat.Exe`, `windows {}` (`shortcut = true`),
  `appResourcesRootDir`, versión 1.0.2; empaqueta `resources/windows/agy_ide_bridge.exe` generado por CI.
- `desktop/desktopApp/src/main/resources/i18n/es.json` — paquete de español de la comunidad
  (repo `antigem/antigem_languages`, commit `23058fe`, SHA-256 `3e446299…`), incluido en el instalador.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/FirstRunLanguageWindow.kt` — selector de idioma
  del primer arranque. La elección se guarda en `%LOCALAPPDATA%\AntiGem\config\language.txt`.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/LocalBridge.kt` — gestor del bridge Go integrado
  (localizar binario, token, arranque, health check, perfil local y auto-conexión).
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/OpenCodeProvisioner.kt` — estado, instalación y
  arranque de OpenCode a través del bridge.
- `desktop/desktopApp/src/main/kotlin/ai/antigem/desktop/shell/OpenCodePanel.kt` — tarjeta de estado en la
  pantalla principal y en Ajustes → OpenCode CLI.
- `agy_ide_bridge/pkg/opencode/` y `pkg/handlers/debug_uid_*.go` — soporte Windows del CLI de OpenCode.
- `scripts/make_windows_icon.py` — regenerador del icono.

## Licencia

GPL-3.0, heredada del fork de AntiGem (Copyright © 2026 Santosh Kurmi). Ver `LICENSE`.
