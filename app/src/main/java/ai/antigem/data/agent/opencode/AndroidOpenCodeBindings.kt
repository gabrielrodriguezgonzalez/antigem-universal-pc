package ai.antigem.data.agent.opencode

import android.app.Application
import android.util.Log
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.claude.BridgeStartup
import ai.antigem.data.checkpoint.ProjectCheckpoints
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.files.AttachedFiles
import ai.antigem.data.files.FileExplorerApi
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.media.InlineMediaStore
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyBridgeService
import ai.antigem.data.remote.McpDeviceId
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.ui.chat.ChatPerf
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient

/** Android-owned bridge transport binding for [OpenCodeBridgeClient]. */
class AndroidOpenCodeBridgeTransport(
    private val bridge: AgyBridgeService = AgyBridgeService.instance
) : OpenCodeBridgeTransport {
    override val httpClient: OkHttpClient get() = bridge.client
    override fun baseHttpUrl(): String = AuthPreferences.currentBridgeHttpUrl
    override val perfEnabled: Boolean get() = ChatPerf.on
    override fun perfNet(what: String, size: Long, fetchMs: Long, decodeMs: Long) {
        ChatPerf.net(what, size, fetchMs, decodeMs)
    }
    override fun isLocalAppMcpEndpoint(url: String?): Boolean = McpDeviceId.isAppEndpoint(url)
}

fun androidOpenCodeBridgeClient(bridge: AgyBridgeService = AgyBridgeService.instance): OpenCodeBridgeClient =
    OpenCodeBridgeClient(AndroidOpenCodeBridgeTransport(bridge))

/** Android-owned host callbacks for [OpenCodeChatBackend], retaining all phone behaviors. */
class AndroidOpenCodeBackendHost(private val application: Application) : OpenCodeBackendHost {
    override fun stored(attachments: List<ChatAttachment>): List<ChatAttachment> = InlineMediaStore.stored(attachments)
    override fun stored(attachment: ChatAttachment): ChatAttachment = InlineMediaStore.stored(attachment)
    override fun rawFileUrl(path: String): String = FileExplorerApi.rawUrl(path)
    override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
    override fun isBridgeStartingUp(): Boolean = BridgeStartup.isStartingUp()
    override fun markBridgeReached() { BridgeStartup.markReached() }
    override fun ensureOpenCodeWrapper() { LocalEnvironmentManager.ensureOpenCodeWrapper(application) }
    override fun defaultWorkspacePath(): String? = IdeDaemonManager.activeProject.value?.path
    override fun base64Of(attachment: ChatAttachment): String? = InlineMediaStore.base64Of(attachment)

    override fun beforeTurnInBackground(chatId: String, workspaceUri: String?, key: String, title: String) {
        ProjectCheckpoints.beforeTurnInBackground(AgentKind.OPENCODE, chatId, workspaceUri, key, title)
    }

    override suspend fun beforeTurn(chatId: String, workspaceUri: String?, key: String, title: String) {
        ProjectCheckpoints.beforeTurn(AgentKind.OPENCODE, chatId, workspaceUri, key, title)
    }

    override val perfEnabled: Boolean get() = ChatPerf.on
    override fun perfMark(stage: String, detail: String, id: String?) { ChatPerf.mark(stage, detail, id) }
    override fun perfEmitted(ns: Long, count: Int) { ChatPerf.emitted(ns, count) }
}

fun androidOpenCodeBackend(
    application: Application,
    backendScope: CoroutineScope,
    store: ChatSessionStore,
    prefs: OpenCodeSettings,
    client: OpenCodeBridgeClient = androidOpenCodeBridgeClient(),
    rememberChoices: Boolean = true,
    extraRules: List<kotlinx.serialization.json.JsonObject> = emptyList(),
    toolPreviews: Boolean = false,
): OpenCodeChatBackend = OpenCodeChatBackend(
    backendScope = backendScope,
    store = store,
    prefs = prefs,
    client = client,
    host = AndroidOpenCodeBackendHost(application),
    rememberChoices = rememberChoices,
    extraRules = extraRules,
    toolPreviews = toolPreviews,
)
