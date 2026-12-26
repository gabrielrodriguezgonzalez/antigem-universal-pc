package ai.antigem.data.agent.opencode

import ai.antigem.domain.model.ChatAttachment

/** Platform-owned media cache and file URL hooks for [OpenCodeTranscript]. */
interface OpenCodeTranscriptHost {
    fun stored(attachments: List<ChatAttachment>): List<ChatAttachment> = attachments
    fun stored(attachment: ChatAttachment): ChatAttachment = attachment
    fun rawFileUrl(path: String): String = ""

    object Default : OpenCodeTranscriptHost
}

/** Platform-owned host callbacks for [OpenCodeChatBackend]. */
interface OpenCodeBackendHost : OpenCodeTranscriptHost {
    fun logWarn(tag: String, message: String) {}
    fun isBridgeStartingUp(): Boolean = false
    fun markBridgeReached() {}
    /** Android writes the `$PREFIX/bin/opencode` wrapper after an install; desktop needs nothing. */
    fun ensureOpenCodeWrapper() {}
    fun defaultWorkspacePath(): String? = null
    fun base64Of(attachment: ChatAttachment): String? = attachment.base64?.takeIf { it.isNotBlank() }
    fun beforeTurnInBackground(chatId: String, workspaceUri: String?, key: String, title: String) {}
    suspend fun beforeTurn(chatId: String, workspaceUri: String?, key: String, title: String) {}
    val perfEnabled: Boolean get() = false
    fun perfMark(stage: String, detail: String = "", id: String? = null) {}
    fun perfEmitted(ns: Long, count: Int) {}

    object Default : OpenCodeBackendHost
}
