package ai.antigem.desktop.shell

import ai.antigem.desktop.session.DesktopCodexController
import ai.antigem.desktop.session.DesktopCodexSnapshot
import ai.antigem.desktop.session.DesktopComposer
import ai.antigem.desktop.session.DesktopOpenCodeController
import ai.antigem.desktop.session.DesktopOpenCodeSnapshot
import ai.antigem.desktop.session.Editor
import ai.antigem.desktop.transport.Project
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation

/**
 * Active-agent view over the desktop Codex and OpenCode controllers.
 * OpenCode is the primary agent; an explicitly opened Codex chat takes precedence while active.
 */
internal interface DesktopChatActions {
    val open: Boolean
    val sessionReady: Boolean
    val currentConversation: Conversation?
    val selectedWorkspace: Project?
    val isStreaming: Boolean
    val messages: List<ChatMessage>
    val editor: Editor?
    val queueView: ai.antigem.data.agent.queue.QueueView?
    val input: DesktopComposer?
    val history: DesktopHistoryView

    fun hasUnsavedBuffer(): Boolean
    fun discardCurrentDraft()
    fun newChat()
    fun selectConversation(id: String)
    fun selectWorkspace(project: Project?)
    fun renameConversation(id: String, title: String)
    fun deleteConversation(id: String)
    fun setArchived(id: String, archived: Boolean)
    fun forkCurrent()
}

private class CodexActiveChat(
    private val snap: DesktopCodexSnapshot,
    private val controller: DesktopCodexController,
) : DesktopChatActions {
    override val open get() = snap.open
    override val sessionReady get() = snap.sessionReady
    override val currentConversation get() = snap.currentConversation
    override val selectedWorkspace get() = snap.selectedWorkspace
    override val isStreaming get() = snap.isStreaming
    override val messages get() = snap.messages
    override val editor get() = snap.editor
    override val queueView get() = snap.queueView
    override val input get() = snap.input
    override val history = DesktopHistoryView(
        agent = AgentKind.CODEX,
        conversations = snap.conversations,
        savedDrafts = snap.savedDrafts,
        currentConversationId = snap.currentConversation?.id,
        ownerScopeKey = snap.ownerScopeKey,
        sessionReady = snap.sessionReady,
        isStreaming = snap.isStreaming,
        waiting = snap.pendingApprovals.isNotEmpty() || snap.question != null,
        refresh = controller::refreshThreads,
        fork = controller::forkConversation,
        setArchived = controller::setArchived,
        rename = controller::renameConversation,
        delete = controller::deleteConversation,
        loadMessages = controller::loadHistoryMessages,
    )

    override fun hasUnsavedBuffer() = controller.hasUnsavedBuffer()
    override fun discardCurrentDraft() = controller.discardCurrentDraft()
    override fun newChat() = controller.newChat()
    override fun selectConversation(id: String) = controller.selectConversation(id)
    override fun selectWorkspace(project: Project?) = controller.selectWorkspace(project)
    override fun renameConversation(id: String, title: String) = controller.renameConversation(id, title)
    override fun deleteConversation(id: String) = controller.deleteConversation(id)
    override fun setArchived(id: String, archived: Boolean) = controller.setArchived(id, archived)
    override fun forkCurrent() = controller.fork(snap)
}

private class OpenCodeActiveChat(
    private val snap: DesktopOpenCodeSnapshot,
    private val controller: DesktopOpenCodeController,
) : DesktopChatActions {
    override val open get() = snap.open
    override val sessionReady get() = snap.sessionReady
    override val currentConversation get() = snap.currentConversation
    override val selectedWorkspace get() = snap.selectedWorkspace
    override val isStreaming get() = snap.isStreaming
    override val messages get() = snap.messages
    override val editor get() = snap.editor
    override val queueView get() = snap.queueView
    override val input get() = snap.input
    override val history = DesktopHistoryView(
        agent = AgentKind.OPENCODE,
        conversations = snap.conversations,
        savedDrafts = snap.savedDrafts,
        currentConversationId = snap.currentConversation?.id,
        ownerScopeKey = snap.ownerScopeKey,
        sessionReady = snap.sessionReady,
        isStreaming = snap.isStreaming,
        waiting = snap.pendingPermissions.isNotEmpty(),
        refresh = controller::refreshSessions,
        fork = controller::forkConversation,
        setArchived = controller::setArchived,
        rename = controller::renameConversation,
        delete = controller::deleteConversation,
        loadMessages = controller::loadHistoryMessages,
    )

    override fun hasUnsavedBuffer() = controller.hasUnsavedBuffer()
    override fun discardCurrentDraft() = controller.discardCurrentDraft()
    override fun newChat() = controller.newChat()
    override fun selectConversation(id: String) = controller.selectConversation(id)
    override fun selectWorkspace(project: Project?) = controller.selectWorkspace(project)
    override fun renameConversation(id: String, title: String) = controller.renameConversation(id, title)
    override fun deleteConversation(id: String) = controller.deleteConversation(id)
    override fun setArchived(id: String, archived: Boolean) = controller.setArchived(id, archived)
    override fun forkCurrent() = controller.fork(snap)
}

internal fun activeChat(
    codexSnapshot: DesktopCodexSnapshot,
    openCodeSnapshot: DesktopOpenCodeSnapshot,
    codex: DesktopCodexController,
    openCode: DesktopOpenCodeController,
): DesktopChatActions = if (openCodeSnapshot.open || !codexSnapshot.open) {
    OpenCodeActiveChat(openCodeSnapshot, openCode)
} else {
    CodexActiveChat(codexSnapshot, codex)
}

internal fun WorkspaceController.activeChat(): DesktopChatActions =
    activeChat(codex.state.value, openCode.state.value, codex, openCode)
