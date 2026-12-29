package ai.antigem.desktop

import ai.antigem.data.devicelink.hostWindowActive
import ai.antigem.desktop.profile.*
import ai.antigem.desktop.shell.*
import ai.antigem.desktop.theme.DesktopTheme
import ai.antigem.i18n.L
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.Frame
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate

internal fun compatibleVersion() = requireNotNull(Placement::class.java.getResourceAsStream("/bridge-version.txt"))
    .bufferedReader().use { it.readText().trim() }.also { require(it.isNotEmpty()) }

fun main(args: Array<String>) {
    // Capture startup and AWT/Swing thread failures before Compose mounts. Without this, a loader or
    // Skiko initialization failure can surface from the Windows launcher only as "Failed to launch JVM".
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        runCatching { DesktopDiagnostics.report("uncaught-${thread.name}", error) }
        error.printStackTrace()
    }
    try {
        val roots = DesktopRoots.current()
        DesktopDiagnostics.install(roots)
        runApp(args, roots)
    } catch (error: Throwable) {
        DesktopDiagnostics.report("main", error)
        runCatching {
            javax.swing.JOptionPane.showMessageDialog(
                null,
                "AntiGem encontro un error inesperado.\nLos detalles se guardaron en:\n${DesktopDiagnostics.path}",
                "AntiGem",
                javax.swing.JOptionPane.ERROR_MESSAGE,
            )
        }
    }
}

private fun runApp(args: Array<String>, roots: DesktopRoots) {
    val profiles = DesktopProfiles(Preferences(roots))
    val file = profiles.preferences.window(Placement.serializer())
    val appearanceFile = profiles.preferences.appearance()
    DesktopLanguage.preference = LanguagePreference(roots.config.resolve("language.txt"))
    // Read startup preferences before entering `application {}` so `Window` is mounted on the
    // very first composition (Compose Desktop calls `recomposer.close()` right after `setContent`).
    val startupLanguage = runBlocking {
        val option = args.firstOrNull { it.startsWith("--language=") }?.substringAfter('=')?.takeIf { it.isNotBlank() }
        if (option != null) {
            if (!DesktopLanguage.apply(option)) {
                System.err.println("Could not load the requested AntiGem language. Keeping the current language.")
            }
            null
        } else {
            val saved = DesktopLanguage.savedId()
            if (saved != null && !DesktopLanguage.apply(saved)) {
                System.err.println("Could not load the saved AntiGem language. Showing the language chooser.")
                null
            } else {
                saved
            }
        }
    }
    val needsLanguageChoice = args.none { it.startsWith("--language=") } && startupLanguage == null
    val (result, appearanceResult) = runBlocking {
        file.read() to appearanceFile.read()
    }
    val snapshot = (result as? Access.Ready)?.value
    val appearanceSnapshot = (appearanceResult as? Access.Ready)?.value
    val initial = (snapshot?.preferences ?: Placement.initial()).clamp(Placement.desktop())
    val initialAppearance = (appearanceSnapshot?.preferences ?: DesktopAppearancePrefs()).normalized()

    application {
        var choosingLanguage by remember { mutableStateOf(needsLanguageChoice) }
        val languageScope = rememberCoroutineScope { Dispatchers.Main.immediate }
        if (choosingLanguage) {
            FirstRunLanguageWindow(onChoose = { id ->
                languageScope.launch {
                    try {
                        if (DesktopLanguage.applyAndSave(id)) choosingLanguage = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (error: Throwable) {
                        DesktopDiagnostics.report("language", error)
                    }
                }
            })
        } else {
        val language = DesktopLanguage.state
        // Same composition context (frame clock, dispatcher) under a supervisor job: a failed background
        // task is logged and contained, and must never cancel the composition or exit the JVM.
        val composeScope = rememberCoroutineScope { Dispatchers.Main.immediate }
        val appScope = remember(composeScope) {
            CoroutineScope(
                composeScope.coroutineContext + SupervisorJob(composeScope.coroutineContext[Job]) +
                    CoroutineExceptionHandler { _, error -> DesktopDiagnostics.report("coroutine", error) }
            )
        }
        DisposableEffect(appScope) { onDispose { appScope.cancel() } }
        val controller = remember { WorkspaceController(appScope, roots, profiles, compatibleVersion()) }
        DisposableEffect(controller) { onDispose { controller.close() } }
        val bridge = remember { LocalBridgeManager(roots, compatibleVersion()) }
        DisposableEffect(bridge) { onDispose { bridge.close() } }
        val bridgeState by bridge.state.collectAsState()
        val openCode = remember(appScope, bridge) {
            OpenCodeProvisioner(appScope, { bridge.serviceBase }, { bridge.controlToken() })
        }
        DisposableEffect(openCode) { onDispose { openCode.close() } }
        val github = remember(appScope, bridge, profiles) {
            GitHubProvisioner(
                scope = appScope,
                baseUrl = { bridge.serviceBase },
                token = { bridge.controlToken() },
                saveCredential = { bytes -> profiles.saveGithubToken(bytes) },
                forgetCredential = { profiles.forgetGithubToken() },
            )
        }
        DisposableEffect(github) { onDispose { github.close() } }
        DisposableEffect(controller, bridge) {
            DesktopExtensionRuntime.bind(appScope, roots, { bridge.serviceBase }, { bridge.controlToken() })
            onDispose { DesktopExtensionRuntime.close() }
        }

        val nav = remember(controller, initial) {
            DesktopNavigationController(appScope, profiles.preferences, controller, initial)
        }
        var latest by remember { mutableStateOf(nav.applyToPlacement(initial)) }
        var revision by remember { mutableStateOf(snapshot?.revision) }
        var unavailable by remember { mutableStateOf(result is Access.Problem && result != Access.Problem.MISSING) }
        var appearance by remember { mutableStateOf(initialAppearance) }
        var appearanceRevision by remember { mutableStateOf(appearanceSnapshot?.revision) }
        var appearanceUnavailable by remember {
            mutableStateOf(appearanceResult is Access.Problem && appearanceResult != Access.Problem.MISSING)
        }
        var closing by remember { mutableStateOf(false) }
        var bridgeAttempt by remember { mutableStateOf(0) }
        var clockWarning by remember(language.version) { mutableStateOf<String?>(null) }
        LaunchedEffect(language.version) {
            if (withContext(Dispatchers.IO) { DesktopClockCheck.isOutOfSync() }) {
                clockWarning = L.desktopAttach.clockSkewWarning
            }
        }

        // Windows installer core: start the bundled Go bridge once, then attach the saved loopback profile
        // (or create a fresh one) so the window is usable without manual configuration.
        LaunchedEffect(bridge, controller, bridgeAttempt) {
            if (DesktopOS.current() != DesktopOS.WINDOWS) return@LaunchedEffect
            if (!bridge.ensureStarted()) return@LaunchedEffect
            if (closing || controller.state.value.target != null) return@LaunchedEffect
            val target = resolveAutoLocalTarget(profiles.preferences, latest)
            if (target != null) controller.attach(target, bridge.attachToken())
        }
        LaunchedEffect(github, bridge, bridgeState) {
            if ((bridgeState is LocalBridgeState.Running || bridgeState is LocalBridgeState.Failed) &&
                bridge.controlToken() != null
            ) {
                github.refresh()
            } else if (bridgeState is LocalBridgeState.Failed) {
                github.refresh()
            }
        }
        LaunchedEffect(controller, openCode, bridge) {
            var syncedPluginsFor: Any? = null
            controller.state.collectLatest { workspace ->
                val target = workspace.target
                if (workspace.attached && target is AttachTarget.Local &&
                    target.bridge == bridge.port() && bridge.controlToken() != null
                ) {
                    openCode.ensureReady()
                    // OpenCode is the primary desktop agent: bring its session up as soon as the local bridge attaches
                    // so the LIX home composer and suggestions are immediately usable without manual setup.
                    if (!controller.openCode.state.value.open) controller.openOpenCode()
                    val transport = controller.pluginsTransport()
                    if (transport != null && transport !== syncedPluginsFor) {
                        syncedPluginsFor = transport
                        DesktopExtensionRuntime.sync(DesktopPluginClient(transport))
                    }
                }
            }
        }

        val state = rememberWindowState(
            position = WindowPosition(initial.x.dp, initial.y.dp),
            width = initial.width.dp,
            height = initial.height.dp,
        )

        // Process incoming deep links from CLI flags (--link=antigem://... or bare antigem://...) and OS URI events.
        LaunchedEffect(nav) {
            val linkArg = args.firstOrNull { it.startsWith("--link=") }?.substringAfter('=')
                ?: args.firstOrNull { it.startsWith("antigem://", ignoreCase = true) }
            if (!linkArg.isNullOrBlank()) {
                nav.handleDeepLink(linkArg)
            }
        }

        // Keep persisted Placement synced with validated navigation, panel sizes and workspace identifiers.
        LaunchedEffect(nav) {
            snapshotFlow { nav.applyToPlacement(latest) }.collectLatest { updated ->
                if (updated != latest) {
                    delay(200)
                    latest = updated
                }
            }
        }

        // Serialize saves, including the last close. Never overwrite another window's revision.
        LaunchedEffect(Unit) {
            snapshotFlow { latest to closing }.collect { (placement, exiting) ->
                if (!unavailable && (exiting || placement != initial || revision != snapshot?.revision)) {
                    when (val saved = file.save(revision, placement)) {
                        is Access.Ready -> revision = saved.value.revision
                        is Access.Problem -> unavailable = true
                    }
                }
                if (exiting) exitApplication()
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow { appearance }.conflate().collect { next ->
                if (!appearanceUnavailable && (next != initialAppearance || appearanceRevision != appearanceSnapshot?.revision)) {
                    when (val saved = appearanceFile.save(appearanceRevision, next)) {
                        is Access.Ready -> appearanceRevision = saved.value.revision
                        is Access.Problem -> appearanceUnavailable = true
                    }
                }
            }
        }

        var frame by remember { mutableStateOf<Frame?>(null) }
        fun captureBounds() {
            val owner = frame ?: return
            if (state.placement != WindowPlacement.Floating || owner.extendedState != Frame.NORMAL) return
            val bounds = owner.bounds
            if (bounds.isEmpty) return
            val clamped = nav.applyToPlacement(latest)
                .copy(x = bounds.x, y = bounds.y, width = bounds.width, height = bounds.height)
                .clamp(Placement.desktop())
            latest = clamped
            if (bounds.x != clamped.x || bounds.y != clamped.y ||
                bounds.width != clamped.width || bounds.height != clamped.height
            ) {
                owner.setBounds(clamped.x, clamped.y, clamped.width, clamped.height)
            }
        }
        fun quit() {
            if (!closing) {
                DesktopDiagnostics.report("app", "quit requested")
                latest = nav.applyToPlacement(latest)
                openCode.close()
                github.close()
                DesktopExtensionRuntime.close()
                controller.close()
                bridge.close()
                captureBounds()
                closing = true
            }
        }
        DisposableEffect(nav) {
            val desktop = if (Desktop.isDesktopSupported()) Desktop.getDesktop() else null
            if (desktop != null && desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                desktop.setQuitHandler { _, response ->
                    response.cancelQuit()
                    EventQueue.invokeLater { quit() }
                }
            }
            if (desktop != null && desktop.isSupported(Desktop.Action.APP_OPEN_URI)) {
                desktop.setOpenURIHandler { event ->
                    val uriText = event.uri?.toString() ?: return@setOpenURIHandler
                    EventQueue.invokeLater { nav.handleDeepLink(uriText) }
                }
            }
            onDispose {
                if (desktop != null && desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                    desktop.setQuitHandler(null)
                }
                if (desktop != null && desktop.isSupported(Desktop.Action.APP_OPEN_URI)) {
                    desktop.setOpenURIHandler(null)
                }
            }
        }
        Window(
            title = L.settings.shell.antigem,
            resizable = true,
            state = state,
            onCloseRequest = ::quit,
        ) {
            val active = hostWindowActive()
            LaunchedEffect(active) { if (!active) controller.disconnect() }
            DisposableEffect(window) {
                frame = window
                onDispose { frame = null }
            }
            LaunchedEffect(window, active) {
                snapshotFlow { Triple(state.position, state.size, state.placement) }.collectLatest {
                    delay(300)
                    captureBounds()
                }
            }
            DesktopTheme(
                prefs = appearance,
                languageVersion = language.version,
                rtl = language.rtl,
                window = window,
            ) {
                if (active && !closing) DesktopShell(
                    parent = window,
                    controller = controller,
                    nav = nav,
                    preferences = profiles.preferences,
                    restored = latest,
                    warning = listOfNotNull(
                        if (unavailable || appearanceUnavailable) L.desktopAttach.restore else null,
                        clockWarning,
                    ).joinToString(" · ").ifBlank { null },
                    appearance = appearance,
                    onAppearanceChange = { appearance = it.normalized() },
                    selected = { profile, endpoint ->
                        latest = nav.applyToPlacement(latest)
                            .copy(profile = profile.id, peer = profile.peer, endpoint = endpoint)
                    },
                    quit = ::quit,
                    openCode = openCode,
                    bridgeState = bridgeState,
                    onRetryBridge = {
                        openCode.resetAutomatic()
                        bridgeAttempt++
                    },
                    github = github,
                )
            }
        }
        }
    }
}
