package ai.antigem.desktop.session

import ai.antigem.data.agent.PromptText
import ai.antigem.data.agent.queue.QueuePause
import ai.antigem.data.agent.queue.QueueTurn
import ai.antigem.data.agent.queue.QueueView
import ai.antigem.data.remote.HostFileUri
import ai.antigem.data.remote.SlashCommandItem
import ai.antigem.i18n.L
import ai.antigem.i18n.L.desktopCodex as C
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import ai.antigem.data.agent.AttachedFileBlocks
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.opencode.*
import ai.antigem.data.media.DesktopInlineMediaCache
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.desktop.DesktopDiagnostics
import ai.antigem.desktop.profile.*
import ai.antigem.desktop.render.DesktopMediaContext
import ai.antigem.desktop.transport.*
import ai.antigem.domain.model.*
import ai.antigem.ui.chat.ScreenFeed
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** Owner-scoped OpenCode preferences persisted through the atomic PreferenceFile. */
internal class DesktopOpenCodePreferences(
    private val file: PreferenceFile<OpenCodeSessionPrefs>,
    scope: CoroutineScope,
    initialRevision: String?,
    initial: OpenCodeSessionPrefs,
) : OpenCodeSettings {
    private val _model = MutableStateFlow(initial.model)
    override val model: StateFlow<String> = _model.asStateFlow()

    private val _agent = MutableStateFlow(initial.agent)
    override val agent: StateFlow<String> = _agent.asStateFlow()

    private val _permissionMode = MutableStateFlow(initial.permissionMode)
    override val permissionMode: StateFlow<String> = _permissionMode.asStateFlow()

    private val _hiddenModels = MutableStateFlow(initial.hiddenModels)
    override val hiddenModels: StateFlow<Set<String>> = _hiddenModels.asStateFlow()

    private val _hiddenProviders = MutableStateFlow(initial.hiddenProviders)
    override val hiddenProviders: StateFlow<Set<String>> = _hiddenProviders.asStateFlow()

    private val _responseTimeoutSec = MutableStateFlow(initial.responseTimeoutSec)
    override val responseTimeoutSec: StateFlow<Int> = _responseTimeoutSec.asStateFlow()

    @Volatile private var picker: String = initial.pickerProvider
    private val variantLock = Any()
    private val variants: MutableMap<String, String> = initial.variants.toMutableMap()

    private val _problem = MutableStateFlow<Access.Problem?>(null)
    val problem: StateFlow<Access.Problem?> = _problem.asStateFlow()

    private var revision: String? = initialRevision
    private val writes = Channel<Unit>(Channel.CONFLATED)
    private var pendingFlush: CompletableDeferred<Boolean>? = null

    init {
        scope.launch {
            for (signal in writes) {
                val flush = pendingFlush
                pendingFlush = null
                try {
                    if (_problem.value != null) {
                        flush?.complete(false)
                        continue
                    }
                    val snapshot = OpenCodeSessionPrefs(
                        model = _model.value,
                        agent = _agent.value,
                        permissionMode = _permissionMode.value,
                        hiddenModels = _hiddenModels.value,
                        hiddenProviders = _hiddenProviders.value,
                        pickerProvider = picker,
                        responseTimeoutSec = _responseTimeoutSec.value,
                        variants = synchronized(variantLock) { variants.toMap() },
                    )
                    when (val saved = file.save(revision, snapshot)) {
                        is Access.Ready -> {
                            revision = saved.value.revision
                            flush?.complete(true)
                        }
                        is Access.Problem -> {
                            _problem.value = saved
                            flush?.complete(false)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Throwable) {
                    DesktopDiagnostics.report("opencode-prefs", error)
                    _problem.value = Access.Problem.STORAGE_ERROR
                    flush?.complete(false)
                }
            }
        }
    }

    override fun setModel(id: String) {
        if (_model.value == id) return
        _model.value = id
        writes.trySend(Unit)
    }

    override fun setAgent(id: String) {
        if (id.isBlank() || _agent.value == id) return
        _agent.value = id
        writes.trySend(Unit)
    }

    override fun setPermissionMode(mode: String) {
        if (mode !in OpenCodeSettings.MODES || _permissionMode.value == mode) return
        _permissionMode.value = mode
        writes.trySend(Unit)
    }

    override fun setResponseTimeoutSec(seconds: Int) {
        if (seconds < 0 || _responseTimeoutSec.value == seconds) return
        _responseTimeoutSec.value = seconds
        writes.trySend(Unit)
    }

    override fun setHiddenModels(ids: Set<String>) {
        if (_hiddenModels.value == ids) return
        _hiddenModels.value = ids
        writes.trySend(Unit)
    }

    override fun setHiddenProviders(ids: Set<String>) {
        if (_hiddenProviders.value == ids) return
        _hiddenProviders.value = ids
        writes.trySend(Unit)
    }

    override fun pickerProvider(): String = picker

    override fun setPickerProvider(id: String) {
        if (picker == id) return
        picker = id
        writes.trySend(Unit)
    }

    override fun variantFor(modelId: String): String? = synchronized(variantLock) { variants[modelId] }

    override fun setVariant(modelId: String, variant: String?) {
        val changed = synchronized(variantLock) {
            val previous = variants[modelId]
            if (variant == null) {
                variants.remove(modelId) != null
            } else if (previous == variant) {
                false
            } else {
                variants[modelId] = variant
                true
            }
        }
        if (changed) writes.trySend(Unit)
    }

    suspend fun flush(): Boolean {
        val signal = pendingFlush ?: CompletableDeferred<Boolean>().also { pendingFlush = it }
        writes.trySend(Unit)
        return signal.await()
    }
}

internal class DesktopOpenCodeBackendHost(
    private val cache: DesktopInlineMediaCache,
    private val mediaDir: Path,
    private val baseBridgeUrl: String,
    private val workspacePath: () -> String?,
) : OpenCodeBackendHost {
    override fun logWarn(tag: String, message: String) {
        DesktopDiagnostics.report(tag, message)
    }

    override fun stored(attachments: List<ChatAttachment>): List<ChatAttachment> = cache.stored(attachments)
    override fun stored(attachment: ChatAttachment): ChatAttachment = cache.stored(attachment)

    override fun rawFileUrl(path: String): String =
        if (path.isBlank()) "" else "$baseBridgeUrl/api/fs/raw?path=${URLEncoder.encode(path, "UTF-8")}"

    override fun defaultWorkspacePath(): String? = workspacePath()

    override fun base64Of(attachment: ChatAttachment): String? {
        attachment.base64?.takeIf { it.isNotBlank() }?.let { return it }
        val uri = attachment.localUri?.takeIf { it.startsWith("file:") } ?: return null
        return runCatching {
            val file = Path.of(URI(uri)).normalize()
            val expectedDir = mediaDir.normalize()
            if (file.parent != expectedDir || !Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
            Base64.getEncoder().encodeToString(Files.readAllBytes(file))
        }.getOrNull()
    }
}

private class OpenCodeOwnerService(
    private val delegate: BridgeGeneration,
    override val owner: SessionOwner,
) : OwnerService {
    override val endpoint = delegate.endpoint
    override val generation = delegate.generation
    override val hubState = delegate.hubState
    override suspend fun projects() = delegate.projects()
    override suspend fun signedIn() = delegate.signedIn()
    override suspend fun cancelInvocation(cascadeId: String) = delegate.cancelInvocation(cascadeId)
    override fun openCodeEvents() = delegate.openCodeEvents()
    fun openCodeTransport(): OpenCodeBridgeTransport = delegate.openCodeTransport()
}

internal data class DesktopOpenCodeSnapshot(
    val open: Boolean = false,
    val disabled: Boolean = false,
    val probing: Boolean = false,
    val openCodeState: OpenCodeState = OpenCodeState.CHECKING,
    val status: OpenCodeStatus? = null,
    val storageProblem: Access.Problem? = null,
    val sessionError: String? = null,
    val sessionBusy: Boolean = false,
    val missingWorkspaceNotice: String? = null,
    val ownerScopeKey: String? = null,
    val sessionReady: Boolean = false,
    val projects: List<Project> = emptyList(),
    val selectedWorkspace: Project? = null,
    val allModels: List<AiModel> = emptyList(),
    val availableModels: List<AiModel> = emptyList(),
    val hiddenModels: Set<String> = emptySet(),
    val hiddenProviders: Set<String> = emptySet(),
    val modelsError: String? = null,
    val isRefreshingModels: Boolean = false,
    val selectedModelId: String = "",
    val providers: List<OpenCodeProviderInfo> = emptyList(),
    val modelVariants: Map<String, List<String>> = emptyMap(),
    val variant: String? = null,
    val agents: List<OpenCodeAgent> = emptyList(),
    val agent: String = "build",
    val permissionMode: String = OpenCodeSettings.MODE_ASK,
    val connectedProviders: List<String> = emptyList(),
    val cliJob: OpenCodeCliJob? = null,
    val notice: String? = null,
    val slashCommands: List<SlashCommandItem> = emptyList(),
    val pendingPermissions: List<OpenCodeTranscript.Permission> = emptyList(),
    val conversations: List<Conversation> = emptyList(),
    val savedDrafts: List<Editor> = emptyList(),
    val currentConversation: Conversation? = null,
    val feedOwner: Any = Any(),
    val feed: ScreenFeed = ScreenFeed(null, emptyList(), false),
    val isStreaming: Boolean = false,
    val conversationError: String? = null,
    val editor: Editor? = null,
    val input: DesktopComposer? = null,
    val turn: QueueTurn? = null,
    val queueView: QueueView? = null,
    val hasOlderHistory: Boolean = false,
    val reconciling: Boolean = false,
    val reconcileMessage: String? = null,
    val lastToast: String? = null,
    val mediaContext: DesktopMediaContext = DesktopMediaContext(),
) {
    val messages get() = feed.messages
    val isLoadingConversation get() = feed.loadingFor(currentConversation?.id)
}

/**
 * Owns one desktop OpenCode chat session bound to an attached local [BridgeGeneration].
 * All mutations serialize on the window dispatcher; detaching or switching endpoints cancels everything.
 */
internal class DesktopOpenCodeController(
    private val scope: CoroutineScope,
    private val roots: DesktopRoots,
    private val preferences: Preferences,
    private val uiDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) : AutoCloseable {
    private val mutable = MutableStateFlow(DesktopOpenCodeSnapshot())
    val state: StateFlow<DesktopOpenCodeSnapshot> = mutable.asStateFlow()

    private var runJob: Job? = null
    private var commands: Channel<suspend () -> Unit>? = null
    private var activeSession: DesktopChatSession? = null
    private var activeBackend: OpenCodeChatBackend? = null
    private var activePrefs: DesktopOpenCodePreferences? = null
    private var activeGeneration: BridgeGeneration? = null
    private var activeTransport: StateFlow<Connection>? = null
    private var activeWorkspace: Project? = null
    private var activeMediaContext: DesktopMediaContext = DesktopMediaContext()
    private var closed = false

    fun open(generation: BridgeGeneration, transport: StateFlow<Connection>, workspace: Project? = null) {
        if (closed) return
        val previous = runJob
        stopCurrent()
        activeGeneration = generation
        activeTransport = transport
        activeWorkspace = workspace
        mutable.value = DesktopOpenCodeSnapshot(
            open = true,
            probing = true,
            openCodeState = OpenCodeState.CHECKING,
            selectedWorkspace = workspace,
        )
        runJob = scope.launch(uiDispatcher) {
            try {
                previous?.join()
                runSession(generation, transport, workspace)
            } catch (e: CancellationException) {
                throw e
            } catch (error: Throwable) {
                DesktopDiagnostics.report("opencode-session", error)
                if (!closed && mutable.value.open) {
                    mutable.value = DesktopOpenCodeSnapshot(
                        open = true,
                        openCodeState = OpenCodeState.ERROR,
                        status = OpenCodeStatus(error = error.message ?: error::class.java.simpleName),
                        selectedWorkspace = workspace,
                    )
                }
            }
        }
    }

    /** A deliberate window action drains pending draft writes before releasing the journal lock. */
    fun closePanel() {
        if (commands == null) closeOpenCode() else enqueue { _, _ -> closeOpenCode() }
    }

    /** Hide the pane while switching agents, keeping the existing session alive in the background. */
    fun hidePanel() {
        if (!mutable.value.open) return
        if (mutable.value.probing) runJob?.cancel()
        mutable.value = mutable.value.copy(open = false)
    }

    fun closeOpenCode() {
        stopCurrent()
        mutable.value = DesktopOpenCodeSnapshot()
    }

    override fun close() {
        closed = true
        closeOpenCode()
    }

    private fun stopCurrent() {
        runJob?.cancel()
        runJob = null
        commands?.close()
        commands = null
        runCatching { activeBackend?.stop() }
        activeBackend = null
        activeSession = null
        activePrefs = null
        activeGeneration = null
        activeTransport = null
        activeWorkspace = null
        activeMediaContext = DesktopMediaContext()
    }

    private suspend fun runSession(
        generation: BridgeGeneration,
        transport: StateFlow<Connection>,
        workspace: Project?,
    ) {
        while (currentCoroutineContext().isActive) {
            val currentAttached = transport.value as? Connection.Attached
            if (currentAttached == null || currentAttached.service !== generation) {
                mutable.value = DesktopOpenCodeSnapshot(open = true, openCodeState = OpenCodeState.OFFLINE)
                return
            }
            val probeClient = OpenCodeBridgeClient(generation.openCodeTransport(), ioDispatcher)
            val statusResult = probeClient.status()
            val st = statusResult.getOrElse { e ->
                val openCodeState = when {
                    e is OpenCodeUnavailableException && e.disabled -> OpenCodeState.DISABLED
                    e is OpenCodeUnavailableException && e.outdated -> OpenCodeState.OUTDATED
                    e is IOException -> OpenCodeState.OFFLINE
                    else -> OpenCodeState.ERROR
                }
                mutable.value = DesktopOpenCodeSnapshot(
                    open = true,
                    openCodeState = openCodeState,
                    status = OpenCodeStatus(error = e.message),
                    selectedWorkspace = workspace,
                )
                return
            }
            if (!st.installed) {
                mutable.value = DesktopOpenCodeSnapshot(
                    open = true,
                    openCodeState = OpenCodeState.NOT_INSTALLED,
                    status = st,
                    selectedWorkspace = workspace,
                )
                return
            }
            val probedState = OpenCodeState.READY
            val projects = runCatching { generation.projects() }.getOrDefault(emptyList())
            val resolvedAccount = Account.Provider("opencode", AccountId("local"))

            // Detect deleted/removed projects cleanly and fall back to Projectless without crashing.
            val requestedKey = workspace?.path?.takeIf { it.isNotBlank() }?.let { HostFileUri.folderKey(it) }
            val matchedWorkspace = if (requestedKey == null) null else {
                projects.firstOrNull { p -> p.path?.takeIf { it.isNotBlank() }?.let(HostFileUri::folderKey) == requestedKey }
            }
            val missingNotice = if (workspace != null && projects.isNotEmpty() && matchedWorkspace == null) {
                L.desktopNav.missingWorkspace
            } else null
            val effectiveWorkspaceChoice = if (missingNotice != null) null else (matchedWorkspace ?: workspace)
            activeWorkspace = effectiveWorkspaceChoice

            val workspaceScope = effectiveWorkspaceChoice?.path?.takeIf { it.isNotBlank() }?.let { Workspace.Project(WorkspaceId(it)) }
                ?: Workspace.Projectless
            val owner = SessionOwner(
                host = generation.owner.host,
                workspace = workspaceScope,
                account = resolvedAccount,
                kind = AgentKind.OPENCODE,
                agent = AgentId("opencode"),
            )
            val prefFile = preferences.openCode(owner)
            val initialPrefs: Pair<String?, OpenCodeSessionPrefs> = when (val loaded = prefFile.read()) {
                Access.Problem.MISSING -> null to OpenCodeSessionPrefs()
                is Access.Ready -> loaded.value.revision to loaded.value.preferences
                is Access.Problem -> {
                    mutable.value = DesktopOpenCodeSnapshot(
                        open = true,
                        openCodeState = probedState,
                        status = st,
                        storageProblem = loaded,
                        projects = projects,
                        selectedWorkspace = effectiveWorkspaceChoice,
                        missingWorkspaceNotice = missingNotice,
                    )
                    return
                }
            }

            val derivedConnection = MutableStateFlow<Connection>(Connection.Attached(OpenCodeOwnerService(generation, owner)))
            coroutineScope {
                val watchTransport = launch(start = CoroutineStart.UNDISPATCHED) {
                    transport.first { (it as? Connection.Attached)?.service !== generation }
                    derivedConnection.value = Connection.Disconnected
                }
                try {
                    withDesktopChat(
                        roots = roots,
                        owner = owner,
                        connection = derivedConnection,
                        factory = DesktopAgentFactory { service, store, sessionScope ->
                            val openCodeService = service as OpenCodeOwnerService
                            val openCodePrefs = DesktopOpenCodePreferences(prefFile, sessionScope, initialPrefs.first, initialPrefs.second)
                            activePrefs = openCodePrefs
                            val cacheRoot = roots.session(owner).cache
                            val mediaCache = DesktopInlineMediaCache(cacheRoot) { sessionScope.ensureActive() }
                            val openCodeTransport = openCodeService.openCodeTransport()
                            val bridgeBase = openCodeTransport.baseHttpUrl().trimEnd('/')
                            activeMediaContext = DesktopMediaContext(
                                inlineMediaCache = mediaCache,
                                bridgeBaseUrl = bridgeBase,
                                bridgeHttpClient = openCodeTransport.httpClient,
                                workspaceUri = effectiveWorkspaceChoice?.path,
                            )
                            val host = DesktopOpenCodeBackendHost(
                                cache = mediaCache,
                                mediaDir = cacheRoot.resolve("inline-media"),
                                baseBridgeUrl = bridgeBase,
                                workspacePath = { effectiveWorkspaceChoice?.path },
                            )
                            val client = OpenCodeBridgeClient(openCodeTransport, ioDispatcher)
                            OpenCodeChatBackend(
                                backendScope = sessionScope,
                                store = store,
                                prefs = openCodePrefs,
                                client = client,
                                host = host,
                                rememberChoices = true,
                                toolPreviews = true,
                                mainDispatcher = uiDispatcher,
                                worker = workerDispatcher,
                            ).also {
                                activeBackend = it
                                it.start()
                            }
                        },
                        dispatcher = uiDispatcher,
                    ) {
                        val session = this
                        val backend = requireNotNull(activeBackend)
                        val openCodePrefs = requireNotNull(activePrefs)
                        activeSession = session
                        val cmdChannel = Channel<suspend () -> Unit>(Channel.UNLIMITED)
                        commands = cmdChannel

                        mutable.value = DesktopOpenCodeSnapshot(
                            open = true,
                            openCodeState = probedState,
                            status = st,
                            sessionReady = true,
                            ownerScopeKey = owner.key,
                            projects = projects,
                            selectedWorkspace = effectiveWorkspaceChoice,
                            missingWorkspaceNotice = missingNotice,
                            permissionMode = openCodePrefs.permissionMode.value,
                            selectedModelId = openCodePrefs.model.value,
                            agent = openCodePrefs.agent.value,
                            savedDrafts = session.savedDrafts(),
                            editor = session.editor.value,
                            input = session.input,
                            queueView = session.queue.view.value,
                            mediaContext = activeMediaContext,
                        )

                        fun publish() {
                            val cur = backend.currentConversation.value
                            val messages = backend.messages.value
                            val loading = backend.isLoadingConversation.value
                            if (mutable.value.currentConversation?.id != cur?.id) backend.refreshSlashCommands()
                            val previous = mutable.value.feed
                            val feed = if (previous.chatId == cur?.id && previous.messages === messages && previous.loading == loading)
                                previous else ScreenFeed(cur?.id, messages, loading)
                            val effectiveWorkspace = cur?.workspaceUri?.takeIf { it.isNotBlank() } ?: effectiveWorkspaceChoice?.path
                            val effectiveMedia = if (activeMediaContext.workspaceUri == effectiveWorkspace) {
                                activeMediaContext
                            } else {
                                activeMediaContext.copy(workspaceUri = effectiveWorkspace)
                            }
                            mutable.value = mutable.value.copy(
                                probing = false,
                                openCodeState = backend.state.value.let { if (it == OpenCodeState.CHECKING) probedState else it },
                                status = backend.status.value ?: st,
                                storageProblem = openCodePrefs.problem.value ?: if (session.storageError.value) Access.Problem.STORAGE_ERROR else null,
                                allModels = backend.allModels.value,
                                availableModels = backend.availableModels.value,
                                hiddenModels = backend.hiddenModels.value,
                                hiddenProviders = backend.hiddenProviders.value,
                                modelsError = backend.modelsError.value,
                                isRefreshingModels = backend.isRefreshingModels.value,
                                selectedModelId = backend.selectedModelId.value,
                                providers = backend.providers.value,
                                modelVariants = backend.modelVariants.value,
                                variant = backend.variant.value,
                                agents = backend.agents.value,
                                agent = backend.agent.value,
                                permissionMode = backend.permissionMode.value,
                                connectedProviders = backend.connectedProviders.value,
                                cliJob = backend.cliJob.value,
                                notice = backend.notice.value,
                                slashCommands = backend.slashCommands.value,
                                pendingPermissions = backend.pendingPermissions.value.filter {
                                    cur != null && (it.sessionId.isBlank() || it.sessionId == cur.id)
                                },
                                conversations = backend.conversations.value,
                                savedDrafts = session.savedDrafts(),
                                currentConversation = cur,
                                feed = feed,
                                isStreaming = backend.isStreaming.value,
                                conversationError = backend.conversationError.value,
                                editor = session.editor.value,
                                input = session.input,
                                turn = backend.queueTurn.value?.takeIf { it.chat == cur?.id },
                                reconcileMessage = mutable.value.reconcileMessage.takeIf { mutable.value.input === session.input },
                                queueView = session.queue.view.value,
                                hasOlderHistory = cur != null && backend.hasOlderHistory(cur.id),
                                mediaContext = effectiveMedia,
                            )
                        }

                        val commandLoop = launch(uiDispatcher) {
                            for (cmd in cmdChannel) {
                                try {
                                    cmd()
                                    ensureActive()
                                    publish()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (error: Throwable) {
                                    DesktopDiagnostics.report("opencode-command", error)
                                }
                            }
                        }

                        val collector = launch(uiDispatcher) {
                            merge(
                                backend.state,
                                backend.status,
                                backend.allModels,
                                backend.availableModels,
                                backend.hiddenModels,
                                backend.hiddenProviders,
                                backend.modelsError,
                                backend.isRefreshingModels,
                                backend.selectedModelId,
                                backend.providers,
                                backend.modelVariants,
                                backend.variant,
                                backend.agents,
                                backend.agent,
                                backend.permissionMode,
                                backend.connectedProviders,
                                backend.cliJob,
                                backend.notice,
                                backend.pendingPermissions,
                                backend.slashCommands,
                                backend.conversations,
                                backend.currentConversation,
                                backend.messages,
                                backend.isStreaming,
                                backend.isLoadingConversation,
                                backend.conversationError,
                                backend.queueTurn,
                                session.editor,
                                session.queue.view,
                                session.storageError,
                                openCodePrefs.problem,
                            ).collect {
                                try {
                                    publish()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (error: Throwable) {
                                    DesktopDiagnostics.report("opencode-publish", error)
                                }
                            }
                        }

                        val toastCollector = launch(uiDispatcher) {
                            backend.toasts.collect { msg ->
                                try {
                                    mutable.value = mutable.value.copy(lastToast = msg)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (error: Throwable) {
                                    DesktopDiagnostics.report("opencode-toast", error)
                                }
                            }
                        }

                        try {
                            awaitCancellation()
                        } finally {
                            runCatching { cmdChannel.close() }
                            commandLoop.cancel()
                            collector.cancel()
                            toastCollector.cancel()
                            runCatching { backend.stop() }
                        }
                    }
                } catch (e: CancellationException) {
                    if (currentCoroutineContext().isActive &&
                        (transport.value as? Connection.Attached)?.service !== generation
                    ) {
                        // Detach also retires the viewport owner and all transcript references.
                        mutable.value = DesktopOpenCodeSnapshot(open = true, openCodeState = OpenCodeState.OFFLINE)
                    } else {
                        throw e
                    }
                } catch (e: IOException) {
                    val busy = e.message?.contains("Session busy", ignoreCase = true) == true
                    mutable.value = DesktopOpenCodeSnapshot(
                        open = true,
                        openCodeState = probedState,
                        status = st,
                        sessionBusy = busy,
                        sessionError = if (busy) L.desktopNav.sessionBusyBody else (e.message ?: "Could not open OpenCode session"),
                        projects = projects,
                        selectedWorkspace = effectiveWorkspaceChoice,
                        missingWorkspaceNotice = missingNotice,
                    )
                } finally {
                    watchTransport.cancel()
                    runCatching { activeBackend?.stop() }
                    activeSession = null
                    activeBackend = null
                    activePrefs = null
                    commands = null
                }
            }
            return
        }
    }

    private fun enqueue(action: suspend (DesktopChatSession, OpenCodeChatBackend) -> Unit) {
        val ch = commands ?: return
        ch.trySend {
            val session = activeSession ?: return@trySend
            val backend = activeBackend ?: return@trySend
            action(session, backend)
        }
    }

    fun newChat() = enqueue { session, backend ->
        val id = OpenCodeChatBackend.newId("ses", descending = true)
        val ws = activeWorkspace?.path?.takeIf { it.isNotBlank() }?.let {
            if (it.startsWith("file://")) it else "file://$it"
        }.orEmpty()
        val draft = Conversation(
            id = id,
            title = "New Chat",
            modelId = backend.selectedModelId.value,
            sessionId = id,
            workspaceUri = ws,
            agent = AgentKind.OPENCODE,
        )
        session.select(id, draft)
    }

    fun selectConversation(id: String) = enqueue { session, _ ->
        session.select(id)
    }

    fun selectWorkspace(project: Project?) {
        val gen = activeGeneration ?: return
        val transport = activeTransport ?: return
        if (activeWorkspace?.path == project?.path && mutable.value.sessionReady) return
        if (commands == null) open(gen, transport, project) else enqueue { _, _ -> open(gen, transport, project) }
    }

    fun selectWorkspaceByPath(path: String?) {
        if (path.isNullOrBlank()) {
            selectWorkspace(null)
            return
        }
        val key = HostFileUri.folderKey(path)
        val existing = mutable.value.projects.firstOrNull { p -> p.path?.takeIf { it.isNotBlank() }?.let(HostFileUri::folderKey) == key }
        if (existing != null) {
            selectWorkspace(existing)
        } else {
            mutable.value = mutable.value.copy(missingWorkspaceNotice = L.desktopNav.missingWorkspace)
            selectWorkspace(null)
        }
    }

    fun dismissMissingWorkspaceNotice() {
        if (mutable.value.missingWorkspaceNotice != null) {
            mutable.value = mutable.value.copy(missingWorkspaceNotice = null)
        }
    }

    fun hasUnsavedBuffer(): Boolean {
        val snap = mutable.value
        val input = snap.input
        val hasDraftText = input != null && (input.field.text.isNotBlank() || input.pending != null || input.sending)
        val hasDraftAttachments = snap.editor?.message?.attachments?.isNotEmpty() == true
        val hasUnconfirmedQueue = snap.queueView?.queue?.paused == QueuePause.UNCONFIRMED
        return hasDraftText || hasDraftAttachments || hasUnconfirmedQueue
    }

    fun discardCurrentDraft() = enqueue { session, _ ->
        session.clearCurrentDraft()
    }

    fun renameConversation(id: String, newTitle: String) = enqueue { session, backend ->
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return@enqueue
        if (session.renameLocal(id, trimmed)) return@enqueue
        backend.renameConversation(id, trimmed)
    }

    fun setArchived(id: String, archived: Boolean) = enqueue { _, backend ->
        backend.setArchived(id, archived)
    }

    fun forkConversation(id: String) = enqueue { session, backend ->
        if (backend.isStreaming.value || backend.isLoadingConversation.value) return@enqueue
        val result = backend.forkSession(id)
        val fork = result.getOrNull()
        if (fork != null) {
            session.select(fork)
        } else {
            mutable.value = mutable.value.copy(lastToast = result.exceptionOrNull()?.message ?: "Could not copy the chat")
        }
    }

    fun deleteConversation(id: String) = enqueue { session, backend ->
        if (session.deleteLocal(id)) return@enqueue
        val result = backend.deleteRemoteSession(id)
        if (result.isFailure) {
            mutable.value = mutable.value.copy(lastToast = "Could not delete the chat: ${result.exceptionOrNull()?.message}")
            return@enqueue
        }
        if (backend.currentConversation.value?.id == id || mutable.value.currentConversation?.id == id) {
            val ws = backend.currentConversation.value?.workspaceUri
                ?: activeWorkspace?.path?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("file://")) it else "file://$it" }
                ?: ""
            val next = mutable.value.currentConversation?.id?.let { currentId ->
                mutable.value.conversations.firstOrNull { it.id != id && it.id != currentId && !it.archived && it.parentConversationId == null }
            }
            if (next != null) {
                session.select(next.id)
            } else {
                val newId = OpenCodeChatBackend.newId("ses", descending = true)
                val draft = Conversation(
                    id = newId,
                    title = "New Chat",
                    modelId = backend.selectedModelId.value,
                    sessionId = newId,
                    workspaceUri = ws,
                    agent = AgentKind.OPENCODE,
                )
                session.select(newId, draft)
            }
        }
    }

    fun refreshSessions() = enqueue { _, backend ->
        backend.refreshSessions()
    }

    suspend fun loadHistoryMessages(conversation: Conversation): List<ChatMessage> {
        val snap = mutable.value
        if (snap.currentConversation?.id == conversation.id && snap.messages.isNotEmpty()) {
            return snap.messages
        }
        val backend = activeBackend ?: return emptyList()
        return try {
            backend.loadMessages(conversation.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Capture the activation at the event source. A → B → A also retires old callbacks. */
    private fun selected(
        shown: DesktopOpenCodeSnapshot,
        action: suspend (DesktopChatSession, OpenCodeChatBackend) -> Unit,
    ) = enqueue { session, backend ->
        if (shown.input == null || session.input !== shown.input || shown.feedOwner !== state.value.feedOwner ||
            backend.currentConversation.value?.id != shown.currentConversation?.id ||
            backend.currentConversation.value?.readOnly != false) return@enqueue
        action(session, backend)
    }

    fun changeDraft(input: DesktopComposer, next: TextFieldValue) {
        if (input !== state.value.input || !input.change(next) || input.saveScheduled) return
        // Coalesce edits while the last write is on disk. Always enqueue before a send or switch.
        input.saveScheduled = true
        enqueue { session, _ ->
            input.saveScheduled = false
            if (session.input === input) save(session, input)
        }
    }

    fun editDraft(text: String, anchor: Int = text.length, cursor: Int = anchor) {
        val input = state.value.input ?: return
        changeDraft(input, TextFieldValue(text, TextRange(anchor.coerceIn(0, text.length), cursor.coerceIn(0, text.length))))
    }

    private suspend fun save(
        session: DesktopChatSession,
        input: DesktopComposer,
        files: List<ChatAttachment> = session.editor.value?.message?.attachments.orEmpty(),
    ): Boolean {
        val editor = session.editor.value ?: return false
        val value = input.committed
        return try {
            session.edit(editor.id, value.text, files, value.selection.start, value.selection.end)
            true
        } catch (_: IllegalArgumentException) {
            input.error = C.draftLimit
            false
        } catch (_: IOException) {
            input.error = C.storageProblem
            false
        }
    }

    fun attach(input: DesktopComposer, batch: AttachmentBatch) {
        if (state.value.input !== input || input.pending != null || input.sending) return
        input.pending = batch
        input.error = null
        enqueue { session, _ ->
            try {
                if (session.input !== input || batch.cancelled) return@enqueue
                val message = session.editor.value?.message
                val files = message?.attachments.orEmpty()
                val encoded = (message?.media?.values?.sum() ?: 0) + files.sumOf { it.base64.orEmpty().length }
                val added = withContext(ioDispatcher) { batch.read(files.size, encoded) }
                if (!batch.cancelled && input === session.input) {
                    batch.committing = true
                    save(session, input, files + added)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!batch.cancelled) input.error = C.attachmentError
            } finally {
                if (input.pending === batch) input.pending = null
            }
        }
    }

    fun removeFile(input: DesktopComposer, id: String) = enqueue { session, _ ->
        if (session.input === input) {
            val files = session.editor.value?.message?.attachments.orEmpty()
            if (files.any { it.id == id }) save(session, input, files.filterNot { it.id == id })
        }
    }

    fun sendDraft(shown: DesktopOpenCodeSnapshot = state.value) {
        val input = shown.input ?: return
        if (input !== state.value.input || input.sending || input.pending != null || input.field.composition != null ||
            shown.openCodeState.isBlocking || shown.isLoadingConversation || shown.currentConversation?.readOnly != false) return
        input.sending = true
        enqueue { session, backend ->
            try {
                if (session.input !== input) return@enqueue
                if (backend.state.value.isBlocking || backend.isLoadingConversation.value) {
                    input.error = C.sendFailed
                    return@enqueue
                }
                val entry = session.editor.value ?: return@enqueue
                val message = entry.message ?: return@enqueue
                if (message.text != input.committed.text || backend.currentConversation.value?.id != entry.id) {
                    input.error = C.sendFailed
                    return@enqueue
                }
                if (session.submit(entry)) input.consumed() else input.error = C.sendFailed
            } finally {
                input.sending = false
            }
        }
    }

    fun stop(shown: DesktopOpenCodeSnapshot = state.value) = selected(shown) { session, backend ->
        val turn = shown.turn ?: return@selected
        if (backend.queueTurn.value == turn) {
            session.queue.finished(backend.kind, turn.chat, stopped = true, userStop = true)
            backend.stopStreaming()
        }
    }

    fun stopActive(shown: DesktopOpenCodeSnapshot = state.value) = selected(shown) { session, backend ->
        if (shown.isStreaming || backend.isCurrentChatActivelyRunning.value) session.stopActive()
    }

    fun regenerate(assistantMessageId: String, shown: DesktopOpenCodeSnapshot = state.value) = selected(shown) { session, backend ->
        val message = shown.messages.firstOrNull { it.id == assistantMessageId && it.role == MessageRole.ASSISTANT }
            ?: return@selected
        if (backend.isStreaming.value || backend.isLoadingConversation.value || session.queue.view.value != null) return@selected
        backend.regenerate(assistantMessageId)
    }

    /** Fork the history, keeping unsent text and files with their original thread. */
    fun fork(shown: DesktopOpenCodeSnapshot) = selected(shown) { session, backend ->
        if (backend.isStreaming.value || backend.isLoadingConversation.value || session.queue.view.value != null) return@selected
        val id = shown.currentConversation?.id ?: return@selected
        val result = backend.forkSession(id)
        val fork = result.getOrNull()
        if (fork != null) {
            session.select(fork)
        } else {
            shown.input?.error = result.exceptionOrNull()?.message ?: C.sendFailed
        }
    }

    fun reuse(shown: DesktopOpenCodeSnapshot, message: ChatMessage) = selected(shown) { session, backend ->
        val input = shown.input ?: return@selected
        if (input.field.text.isNotEmpty() || input.pending != null || session.editor.value?.message != null ||
            message.role != MessageRole.USER || message !in backend.messages.value) return@selected
        val text = PromptText.collapse(message.content)
        if (input.change(TextFieldValue(text, TextRange(text.length))) || text.isEmpty()) {
            save(session, input, message.attachments)
            input.focusRequest++
        }
    }

    /** A queued viewport callback must still belong to the same live session and selected thread. */
    private fun feedCommand(owner: Any, id: String?, action: (OpenCodeChatBackend) -> Unit) = enqueue { _, backend ->
        if (id != null && mutable.value.feedOwner === owner && backend.currentConversation.value?.id == id &&
            !backend.isLoadingConversation.value) action(backend)
    }

    fun loadOlder(owner: Any = state.value.feedOwner, id: String? = state.value.feed.chatId) =
        feedCommand(owner, id) { it.loadOlder() }

    fun trimFeed(owner: Any, id: String) = feedCommand(owner, id) {
        if (!it.isStreaming.value && it.pendingPermissions.value.isEmpty()) it.trimToNewest()
    }

    fun requestToolDetail(toolCall: ToolCall, owner: Any = state.value.feedOwner, id: String? = state.value.feed.chatId) =
        feedCommand(owner, id) { it.requestToolDetail(toolCall) }

    fun retryConnections() {
        val backend = activeBackend
        if (backend != null) {
            backend.retryConnections()
            return
        }
        val gen = activeGeneration ?: return
        val transport = activeTransport ?: return
        open(gen, transport, activeWorkspace)
    }

    fun selectModel(modelId: String) = enqueue { _, backend -> backend.selectModel(modelId) }
    fun setVariant(variant: String?) = enqueue { _, backend -> backend.setVariant(variant) }
    fun selectAgent(agentId: String) = enqueue { _, backend -> backend.selectAgent(agentId) }
    fun setPermissionMode(mode: String) = enqueue { _, backend -> backend.setPermissionMode(mode) }

    fun setModelEnabled(modelId: String, enabled: Boolean) = enqueue { _, backend -> backend.setModelEnabled(modelId, enabled) }
    fun setProviderEnabled(providerId: String, enabled: Boolean) = enqueue { _, backend -> backend.setProviderEnabled(providerId, enabled) }
    fun setProviderModelsEnabled(providerId: String, enabled: Boolean) = enqueue { _, backend -> backend.setProviderModelsEnabled(providerId, enabled) }
    fun refreshModels(delayMs: Long = 0L) = enqueue { _, backend -> backend.refreshModels(delayMs) }

    /** Reloads models after providers, keys or custom endpoints changed in Settings. No-op without an active session. */
    fun refreshModelsAfterProviderChange() {
        if (activeBackend != null && commands != null) enqueue { _, backend -> backend.refreshModels() }
    }
    fun refreshAgents(delayMs: Long = 0L) = enqueue { _, backend -> backend.refreshAgents(delayMs) }
    fun refreshStatus(showProgress: Boolean = false) {
        val backend = activeBackend ?: return
        scope.launch(uiDispatcher) { backend.refreshStatus(showProgress) }
    }

    fun startCliJob(action: String, deleteData: Boolean = false) = enqueue { _, backend -> backend.startCliJob(action, deleteData) }
    fun refreshCliJob() = enqueue { _, backend -> backend.refreshCliJob() }
    fun restartServer(onDone: (String?) -> Unit = {}) = enqueue { _, backend -> backend.restartServer(onDone) }

    fun replyPermission(
        requestId: String,
        decision: String,
        message: String? = null,
        shown: DesktopOpenCodeSnapshot = state.value,
    ) = selected(shown) { _, backend ->
        if (shown.pendingPermissions.none { it.id == requestId }) return@selected
        backend.replyPermission(requestId, decision, message)
    }

    fun submitChoices(
        tool: ToolCall,
        responses: List<AskQuestionResponseItemDto>?,
        shown: DesktopOpenCodeSnapshot = state.value,
    ) = selected(shown) { _, backend ->
        if (shown.messages.none { tool in it.toolCalls }) return@selected
        if (responses == null) backend.cancelChoices(tool) else backend.submitChoices(tool, responses)
    }

    /**
     * Reconciles unconfirmed sends against remote history before allowing any resend.
     * Confirmed items are retired; unconfirmed items remain user-paused for explicit action.
     */
    fun reconcileUnconfirmed(shown: DesktopOpenCodeSnapshot = state.value) = selected(shown) { session, backend ->
        if (shown.queueView != session.queue.view.value) return@selected
        val view = session.queue.view.value ?: return@selected
        if (view.queue.paused != QueuePause.UNCONFIRMED) return@selected
        val key = view.queue.key
        val reviewed = view.queue.items
        val threadId = key.chat
        mutable.value = mutable.value.copy(reconciling = true, reconcileMessage = null)
        try {
            val isLocalDraft = shown.savedDrafts.any { it.id == threadId && it.local != null } ||
                threadId.startsWith("opencode-new-")
            if (isLocalDraft) {
                backend.refreshSessions()
                session.queue.reconciled(key, reviewed, emptySet())
                session.flush()
                mutable.value = mutable.value.copy(
                    reconciling = false,
                    reconcileMessage = "Thread list refreshed. Review threads before resending.",
                )
                return@selected
            }
            val remote = try {
                backend.loadMessages(threadId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(
                    reconciling = false,
                    reconcileMessage = e.message ?: "Could not check remote history.",
                )
                return@selected
            }
            val users = remote.filter { it.role == MessageRole.USER }
            val delivered = reviewed.mapNotNullTo(HashSet()) { item ->
                val text = PromptText.collapse(item.text).trim()
                val hit = users.any { message ->
                    message.id == item.id || (text.isNotEmpty() && PromptText.collapse(message.content).trim() == text)
                }
                if (hit) item.id else null
            }
            session.queue.reconciled(key, reviewed, delivered)
            session.flush()
            val remaining = reviewed.size - delivered.size
            mutable.value = mutable.value.copy(
                reconciling = false,
                reconcileMessage = when {
                    delivered.isNotEmpty() && remaining == 0 -> "Confirmed in remote history. No resend needed."
                    delivered.isNotEmpty() -> "${delivered.size} confirmed in history; $remaining paused for review."
                    else -> "Not found in remote history. Paused for explicit resend or discard."
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutable.value = mutable.value.copy(
                reconciling = false,
                reconcileMessage = e.message ?: "Reconciliation failed.",
            )
        }
    }

    private fun queueAction(shown: DesktopOpenCodeSnapshot, action: (DesktopChatSession, QueueView) -> Unit) =
        selected(shown) { session, _ ->
            val view = shown.queueView ?: return@selected
            if (session.queue.view.value != view || view.queue.key.chat != shown.currentConversation?.id) return@selected
            action(session, view)
            session.flush()
        }

    fun sendQueued(itemId: String, shown: DesktopOpenCodeSnapshot = state.value) = queueAction(shown) { session, view ->
        if (view.canSendNow) session.queue.send(view.queue.key, itemId, confirmedTurn = view.turn)
    }

    fun discardQueued(itemId: String, shown: DesktopOpenCodeSnapshot = state.value) = queueAction(shown) { session, view ->
        session.queue.remove(view.queue.key, itemId)
    }

    fun editQueued(shown: DesktopOpenCodeSnapshot, id: String, text: String) = queueAction(shown) { session, view ->
        if (view.queue.paused != QueuePause.UNCONFIRMED && !session.queue.edit(view.queue.key, id, text)) {
            shown.input?.error = C.draftLimit
        }
    }

    fun pauseQueue(shown: DesktopOpenCodeSnapshot, pause: Boolean) = queueAction(shown) { session, view ->
        if (view.queue.paused != QueuePause.UNCONFIRMED) session.queue.pause(view.queue.key, pause)
    }

    internal suspend fun flushPrefs(): Boolean = activePrefs?.flush() ?: true

    internal suspend fun flushSession() {
        val done = CompletableDeferred<Unit>()
        val ch = commands ?: return
        if (!ch.trySend {
            try {
                activeSession?.flush()
            } finally {
                done.complete(Unit)
            }
        }.isSuccess) return
        val handle = runJob?.invokeOnCompletion { done.complete(Unit) }
        try {
            done.await()
        } finally {
            handle?.dispose()
        }
    }
}
