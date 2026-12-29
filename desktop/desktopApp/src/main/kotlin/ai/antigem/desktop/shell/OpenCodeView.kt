package ai.antigem.desktop.shell

import ai.antigem.data.agent.PromptText
import androidx.compose.foundation.text.selection.DisableSelection
import ai.antigem.data.agent.opencode.OpenCodeSettings
import ai.antigem.data.agent.opencode.OpenCodeState
import ai.antigem.data.agent.opencode.OpenCodeTranscript
import ai.antigem.data.agent.queue.QueuePause
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.desktop.render.DesktopFileLinkDialog
import ai.antigem.desktop.render.DesktopFullOutputDialog
import ai.antigem.desktop.render.DesktopMarkdownBlocks
import ai.antigem.desktop.render.DesktopMarkdownDocDialog
import ai.antigem.desktop.render.DesktopMarkdownImageView
import ai.antigem.desktop.render.DesktopSafeUriHandler
import ai.antigem.desktop.render.LocalDesktopBlockedLinkObserver
import ai.antigem.desktop.render.LocalDesktopExternalUrlOpener
import ai.antigem.desktop.render.LocalDesktopMediaContext
import ai.antigem.desktop.theme.ChatTextScaleScope
import ai.antigem.desktop.transport.Project
import ai.antigem.desktop.session.*
import ai.antigem.domain.model.*
import ai.antigem.i18n.L
import ai.antigem.i18n.L.desktopCodex as C
import ai.antigem.theme.AppColors
import ai.antigem.theme.ChatMono
import ai.antigem.theme.ChatType
import ai.antigem.theme.EtaSurface
import ai.antigem.theme.LocalChatScheme
import ai.antigem.theme.LocalChatType
import ai.antigem.ui.chat.*
import ai.antigem.ui.components.AgentLogo
import ai.antigem.ui.components.ChatActionIcons
import ai.antigem.ui.components.FileLinkHandler
import ai.antigem.ui.components.LocalChatWorkspace
import ai.antigem.ui.components.LocalFileLinkHandler
import ai.antigem.ui.components.OpenCodeAccent
import ai.antigem.ui.components.StopGenerationDialog
import ai.antigem.ui.components.formatCost
import ai.antigem.ui.components.messagePanel
import ai.antigem.ui.components.shortPath
import ai.antigem.ui.foundation.LocalUiSelectionHost
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.draganddrop.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Component
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.Transferable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun openCodeModeLabel(mode: String): String = when (mode) {
    OpenCodeSettings.MODE_AUTO -> L.opencode.chatUi.allowAll
    OpenCodeSettings.MODE_DEFAULT -> L.opencode.chatUi.opencodeRules
    else -> L.common.askFirst
}

private fun openCodeModeIcon(mode: String): ImageVector = when (mode) {
    OpenCodeSettings.MODE_AUTO -> Icons.Outlined.WarningAmber
    OpenCodeSettings.MODE_DEFAULT -> Icons.Outlined.Rule
    else -> Icons.Outlined.PanTool
}

private fun openCodeModeColor(mode: String): Color = when (mode) {
    OpenCodeSettings.MODE_AUTO -> AppColors.warning
    OpenCodeSettings.MODE_DEFAULT -> AppColors.accentAlt
    else -> OpenCodeAccent
}

private fun openCodeAgentIcon(id: String): ImageVector = when (id) {
    "plan" -> Icons.Outlined.Lightbulb
    "build" -> Icons.Outlined.SmartToy
    else -> Icons.Outlined.Psychology
}

private fun openCodeAgentLabel(id: String, agents: List<ai.antigem.data.agent.opencode.OpenCodeAgent>): String =
    (agents.firstOrNull { it.id == id }?.name ?: id).replaceFirstChar { it.uppercase() }

private fun openCodeEffortLabel(level: String?): String = when (level) {
    null -> L.common.default
    "xhigh" -> L.claude.uiKit.extraHigh
    else -> level.replaceFirstChar { it.uppercase() }
}

private fun permissionTitle(action: String): Pair<ImageVector, String> = when (action) {
    "shell", "bash" -> Icons.Outlined.Terminal to L.common.runACommand
    "edit" -> Icons.Outlined.EditNote to L.opencode.chatUi.changeAFile
    "write" -> Icons.AutoMirrored.Outlined.NoteAdd to L.opencode.chatUi.createAFile
    "webfetch" -> Icons.Outlined.Language to L.opencode.chatUi.fetchAWebPage
    "websearch" -> Icons.Outlined.TravelExplore to L.common.searchTheWeb
    "read", "list", "glob", "grep" -> Icons.Outlined.FolderOpen to L.opencode.chatUi.readThis
    "external_directory" -> Icons.Outlined.FolderOpen to L.opencode.chatUi.workOutsideTheProject
    "skill" -> Icons.Outlined.Extension to L.opencode.chatUi.useASkill
    else -> Icons.Outlined.Shield to L.opencode.chatUi.allowAction(action)
}

/**
 * Full-height desktop OpenCode chat stage (history lives in [DesktopHistorySidebar]).
 * Consumes the single hoisted [DesktopOpenCodeController] across Compact, Split and Wide layouts.
 */
@Composable
internal fun OpenCodeChatPane(
    controller: DesktopOpenCodeController,
    parent: Component? = null,
    onSelectWorkspace: (Project?) -> Unit = controller::selectWorkspace,
    showPromptsDialog: Boolean = false,
    onDismissPromptsDialog: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val panel = remember(controller) {
        controller.state.distinctUntilChanged { old, new ->
            old.editor?.message?.attachments == new.editor?.message?.attachments &&
                old.copy(editor = new.editor, savedDrafts = new.savedDrafts) == new
        }
    }
    val snapshot by panel.collectAsState(controller.state.value)

    val chatScheme = LocalChatScheme.current
    val externalOpener = LocalDesktopExternalUrlOpener.current
    val selectionHost = LocalUiSelectionHost.current
    var inspectedFileLink by remember { mutableStateOf<String?>(null) }
    var previewMarkdownDoc by remember { mutableStateOf<Pair<String, String>?>(null) }
    var fullToolOutput by remember(snapshot.input) { mutableStateOf<Pair<String, String>?>(null) }
    var blockedLinkNotice by remember { mutableStateOf<String?>(null) }
    var jumpToMessageKey by remember(snapshot.currentConversation?.id) { mutableStateOf<String?>(null) }

    val activeWorkspaceUri = snapshot.currentConversation?.workspaceUri?.takeIf { it.isNotBlank() }
        ?: snapshot.selectedWorkspace?.path
    val fileLinkHandler = remember(controller) {
        FileLinkHandler(
            onOpenFile = { inspectedFileLink = it },
            onShowDetails = { inspectedFileLink = it },
            onOpenConversation = { controller.selectConversation(it) },
        )
    }
    val safeUriHandler = remember(externalOpener, fileLinkHandler) {
        DesktopSafeUriHandler(
            externalOpener = externalOpener,
            fileLinkHandler = fileLinkHandler,
            onBlocked = { _, reason -> blockedLinkNotice = reason },
        )
    }

    EtaSurface(chatScheme) {
        val colors = MaterialTheme.colorScheme
        val density = LocalDensity.current
        var footerHeight by remember { mutableStateOf(0.dp) }
        Column(modifier.fillMaxSize().testTag("desktop-chat-stage")) {
            if (snapshot.disabled) {
                Text(C.disabled, color = colors.error, modifier = Modifier.padding(16.dp))
                return@Column
            }
            if (snapshot.probing) {
                LinearProgressIndicator(Modifier.padding(16.dp).fillMaxWidth())
                return@Column
            }
            if (snapshot.sessionBusy) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AppColors.warningContainer,
                    border = BorderStroke(1.dp, AppColors.warning),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).fillMaxWidth().testTag("session-busy-banner"),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(L.desktopNav.sessionBusyTitle, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                        Text(L.desktopNav.sessionBusyBody, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        Button(onClick = controller::retryConnections) { Text(L.desktopAttach.retry) }
                    }
                }
                return@Column
            }
            snapshot.missingWorkspaceNotice?.let { notice ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AppColors.warningContainer,
                    border = BorderStroke(1.dp, AppColors.warning),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).fillMaxWidth().testTag("missing-workspace-banner"),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(notice, style = MaterialTheme.typography.bodySmall, color = colors.onSurface, modifier = Modifier.weight(1f))
                        TextButton(onClick = controller::dismissMissingWorkspaceNotice) { Text(L.common.close) }
                    }
                }
            }
            snapshot.storageProblem?.let {
                Text("${L.desktopOpenCode.storageProblem} (${it.name})", color = colors.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            snapshot.sessionError?.let {
                Text(it, color = colors.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            if (!snapshot.sessionReady) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    snapshot.status?.error?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = colors.error)
                    }
                    if (snapshot.openCodeState != OpenCodeState.READY) {
                        Text(snapshot.openCodeState.label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = controller::retryConnections) { Text(L.desktopAttach.retry) }
                }
                return@Column
            }
            if (snapshot.openCodeState.isBlocking) {
                Text(
                    snapshot.openCodeState.label,
                    color = colors.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            val current = snapshot.currentConversation
            // The real empty start of a conversation: loaded, idle and with no messages yet.
            val home = current != null && snapshot.messages.isEmpty() && !snapshot.isLoadingConversation &&
                !snapshot.isStreaming && snapshot.conversationError == null &&
                snapshot.pendingPermissions.isEmpty()
            if (current == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(C.emptyThread, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = controller::newChat) { Text(C.newChat) }
                    }
                }
            } else if (home) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    snapshot.notice?.let { Text(it, color = AppColors.warning, style = MaterialTheme.typography.bodySmall) }
                    blockedLinkNotice?.let { notice ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "${L.desktopRender.blockedLink}: $notice",
                                color = colors.error,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { blockedLinkNotice = null }) { Text(L.common.close) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier.widthIn(max = 620.dp).padding(horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            L.desktopHome.greeting,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            L.desktopHome.subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    FlowRow(
                        Modifier.widthIn(max = MaxChatContentWidth).fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val editable = snapshot.input != null
                        OpenCodeSuggestionCard(
                            icon = Icons.Outlined.Search,
                            title = L.desktopHome.suggestionExploreTitle,
                            text = L.desktopHome.suggestionExploreText,
                            enabled = editable,
                            onClick = {
                                controller.editDraft(L.desktopHome.suggestionExplorePrompt)
                                snapshot.input?.let { it.focusRequest++ }
                            },
                        )
                        OpenCodeSuggestionCard(
                            icon = Icons.Outlined.Lightbulb,
                            title = L.desktopHome.suggestionPlanTitle,
                            text = L.desktopHome.suggestionPlanText,
                            enabled = editable,
                            onClick = {
                                controller.editDraft(L.desktopHome.suggestionPlanPrompt)
                                snapshot.input?.let { it.focusRequest++ }
                            },
                        )
                        OpenCodeSuggestionCard(
                            icon = Icons.Outlined.CheckCircle,
                            title = L.desktopHome.suggestionReviewTitle,
                            text = L.desktopHome.suggestionReviewText,
                            enabled = editable,
                            onClick = {
                                controller.editDraft(L.desktopHome.suggestionReviewPrompt)
                                snapshot.input?.let { it.focusRequest++ }
                            },
                        )
                    }
                    OpenCodeHomeContextBanner(snapshot)
                    Box(Modifier.widthIn(max = MaxChatContentWidth).fillMaxWidth()) {
                        OpenCodeControlsBar(snapshot, controller, onSelectWorkspace)
                    }
                    key(snapshot.input) {
                        OpenCodeQueuePanel(snapshot, controller)
                        OpenCodeComposerPanel(snapshot, controller, parent, home = true)
                    }
                    Spacer(Modifier.height(6.dp))
                }
            } else {
                if (snapshot.isLoadingConversation) LinearProgressIndicator(Modifier.fillMaxWidth())
                snapshot.conversationError?.let { error ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(error, Modifier.weight(1f), color = colors.error)
                        TextButton({ selectionHost.copyText(C.threads, error) }) { Text(L.common.copy) }
                    }
                }
                snapshot.notice?.let {
                    Text(
                        it,
                        color = AppColors.warning,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                blockedLinkNotice?.let { notice ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${L.desktopRender.blockedLink}: $notice",
                            color = colors.error,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { blockedLinkNotice = null }) { Text(L.common.close) }
                    }
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    ChatTextScaleScope {
                        CompositionLocalProvider(
                            LocalChatType provides ChatType.answer,
                            LocalChatWorkspace provides activeWorkspaceUri,
                            LocalFileLinkHandler provides fileLinkHandler,
                            LocalDesktopMediaContext provides snapshot.mediaContext,
                            LocalDesktopBlockedLinkObserver provides { _, reason -> blockedLinkNotice = reason },
                            LocalUriHandler provides safeUriHandler,
                        ) {
                            val owner = snapshot.feedOwner
                            DesktopChatFeed(
                                owner = owner,
                                feed = snapshot.feed,
                                older = snapshot.hasOlderHistory,
                                busy = snapshot.isStreaming || snapshot.pendingPermissions.isNotEmpty(),
                                loadOlder = { controller.loadOlder(owner, current.id) },
                                trim = { controller.trimFeed(owner, current.id) },
                                loadFailed = snapshot.conversationError != null,
                                bottomPadding = footerHeight,
                                modifier = Modifier.fillMaxSize(),
                                jumpToMessageKey = jumpToMessageKey,
                                onJumpHandled = { jumpToMessageKey = null },
                            ) { row, actions, readOnly ->
                                OpenCodeMessageCard(
                                    row = row,
                                    actions = actions,
                                    readOnly = readOnly,
                                    snapshot = snapshot,
                                    canRetry = !snapshot.isStreaming && snapshot.queueView == null,
                                    controller = controller,
                                    owner = owner,
                                    onOpenFullOutput = { title, output -> fullToolOutput = title to output },
                                )
                            }
                        }
                    }
                    DesktopChatFooter(
                        modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged {
                            footerHeight = with(density) { it.height.toDp() }
                        },
                    ) {
                        if (snapshot.isStreaming) {
                            Text(
                                C.working,
                                style = ChatType.subtitle,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        OpenCodeControlsBar(snapshot, controller, onSelectWorkspace)
                        if (snapshot.pendingPermissions.isNotEmpty()) {
                            key(snapshot.feedOwner, current.id) {
                                OpenCodeApprovalsPanel(snapshot, controller)
                            }
                        }
                        key(snapshot.input) {
                            OpenCodeQueuePanel(snapshot, controller)
                            OpenCodeComposerPanel(snapshot, controller, parent)
                        }
                        snapshot.lastToast?.let {
                            Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }

    if (showPromptsDialog) {
        DesktopPromptsDialog(
            messages = snapshot.messages,
            onJump = { messageKey ->
                jumpToMessageKey = messageKey
                onDismissPromptsDialog()
            },
            onDismiss = onDismissPromptsDialog,
        )
    }

    inspectedFileLink?.let { link ->
        DesktopFileLinkDialog(
            rawLink = link,
            workspaceUri = activeWorkspaceUri,
            onDismiss = { inspectedFileLink = null },
            onPreviewMarkdown = { path, content -> previewMarkdownDoc = path to content },
        )
    }
    previewMarkdownDoc?.let { (path, content) ->
        DesktopMarkdownDocDialog(
            title = shortPath(path, activeWorkspaceUri),
            markdown = content,
            onDismiss = { previewMarkdownDoc = null },
        )
    }
    fullToolOutput?.let { (title, output) ->
        DesktopFullOutputDialog(
            title = title,
            output = output,
            onDismiss = { fullToolOutput = null },
        )
    }
}

private data class OpenCodeChoice(
    val label: String,
    val icon: ImageVector? = null,
    val tint: Color? = null,
    val action: () -> Unit,
)

@Composable
private fun OpenCodeDropdown(
    label: String,
    current: String,
    options: List<OpenCodeChoice>,
    tag: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        DesktopControlChip(
            text = "$label · $current",
            showChevron = true,
            enabled = options.isNotEmpty(),
            onClick = { expanded = true },
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DisableSelection {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        leadingIcon = option.icon?.let { icon ->
                            {
                                Icon(
                                    icon,
                                    null,
                                    modifier = Modifier.size(18.dp),
                                    tint = option.tint ?: MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = { expanded = false; option.action() },
                    )
                }
            }
        }
    }
}

@Composable
internal fun OpenCodeControlsBar(
    snapshot: DesktopOpenCodeSnapshot,
    controller: DesktopOpenCodeController,
    onSelectWorkspace: (Project?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OpenCodeDropdown(
                label = C.workspace,
                current = snapshot.selectedWorkspace?.name ?: C.noWorkspace,
                options = listOf(OpenCodeChoice(C.noWorkspace) { onSelectWorkspace(null) }) +
                    snapshot.projects.map { p -> OpenCodeChoice(p.name) { onSelectWorkspace(p) } },
                tag = "opencode-workspace-picker",
            )
            val modelName = snapshot.availableModels.firstOrNull { it.id == snapshot.selectedModelId }?.displayName
                ?: snapshot.selectedModelId.ifBlank { L.common.default }
            OpenCodeDropdown(
                label = C.model,
                current = modelName,
                options = snapshot.availableModels.map { m ->
                    val text = if (m.baseName.isNotBlank()) "${m.displayName} · ${m.baseName}" else m.displayName
                    OpenCodeChoice(text) { controller.selectModel(m.id) }
                },
                tag = "opencode-model-picker",
            )
            val agentIds = snapshot.agents.map { it.id }.ifEmpty { listOf("build", "plan") }
            OpenCodeDropdown(
                label = L.opencode.chatUi.agent,
                current = openCodeAgentLabel(snapshot.agent, snapshot.agents),
                options = agentIds.map { id ->
                    OpenCodeChoice(
                        label = openCodeAgentLabel(id, snapshot.agents),
                        icon = openCodeAgentIcon(id),
                        tint = OpenCodeAccent,
                        action = { controller.selectAgent(id) },
                    )
                },
                tag = "opencode-agent-picker",
            )
            OpenCodeDropdown(
                label = L.common.permissions,
                current = openCodeModeLabel(snapshot.permissionMode),
                options = OpenCodeSettings.MODES.map { mode ->
                    OpenCodeChoice(
                        label = openCodeModeLabel(mode),
                        icon = openCodeModeIcon(mode),
                        tint = openCodeModeColor(mode),
                        action = { controller.setPermissionMode(mode) },
                    )
                },
                tag = "opencode-permissions-picker",
            )
            val model = snapshot.allModels.firstOrNull { it.id == snapshot.selectedModelId }
            val variants = snapshot.modelVariants[snapshot.selectedModelId].orEmpty()
            val canTurnOff = "none" in variants
            val levels = variants.filter { it != "none" }
            val thinkingOff = snapshot.variant == "none"
            val binary = canTurnOff && levels.size == 1
            if (levels.isNotEmpty() && !binary) {
                val level = snapshot.variant?.takeIf { it != "none" }
                OpenCodeDropdown(
                    label = L.claude.chatControls.effort,
                    current = openCodeEffortLabel(level),
                    options = (listOf<String?>(null) + levels).map { lv ->
                        OpenCodeChoice(openCodeEffortLabel(lv)) { controller.setVariant(lv) }
                    },
                    tag = "opencode-effort-picker",
                )
            }
            if (canTurnOff || thinkingOff) {
                DesktopControlChip(
                    text = L.common.thinking,
                    leadingIcon = if (!thinkingOff) Icons.Outlined.Check else Icons.Outlined.Lightbulb,
                    leadingTint = OpenCodeAccent,
                    selected = !thinkingOff,
                    onClick = {
                        controller.setVariant(if (thinkingOff) (if (binary) levels.single() else null) else "none")
                    },
                )
            } else if (variants.isNotEmpty() || model?.supportsThinking == true) {
                DesktopControlChip(
                    text = "${L.common.thinking} · ${L.common.on}",
                    leadingIcon = Icons.Outlined.Lightbulb,
                    leadingTint = OpenCodeAccent,
                    selected = true,
                )
            }
            if (variants.isNotEmpty() && !canTurnOff && !thinkingOff) {
                val modelName = model?.displayName ?: L.opencode.chatUi.thisModel
                Text(
                    L.opencode.chatUi.valueAlwaysThinksItCantBe(modelName),
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        snapshot.modelsError?.let { Text(it, color = colors.error, style = MaterialTheme.typography.labelSmall) }
    }
}

@Composable
internal fun OpenCodeHomeOrb(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.size(168.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(168.dp).clip(CircleShape).background(
                Brush.radialGradient(
                    listOf(
                        Color(0xFFB36BFF).copy(alpha = 0.22f),
                        OpenCodeAccent.copy(alpha = 0.12f),
                        Color.Transparent,
                    )
                )
            )
        )
        Box(
            Modifier.size(132.dp).clip(CircleShape).background(
                Brush.radialGradient(listOf(Color(0xFF8B5CF6).copy(alpha = 0.24f), Color.Transparent))
            )
        )
        Box(
            Modifier.size(92.dp).clip(CircleShape).background(
                Brush.linearGradient(
                    listOf(
                        Color(0xFF6EE7B7),
                        OpenCodeAccent,
                        Color(0xFF7C3AED),
                        Color(0xFFF59E0B),
                    )
                )
            ),
            contentAlignment = Alignment.Center,
        ) {
            AgentLogo(
                agent = AgentKind.OPENCODE,
                modifier = Modifier.size(52.dp),
                background = Color.Black,
            )
        }
    }
}

@Composable
internal fun OpenCodeSuggestionCard(
    icon: ImageVector,
    title: String,
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Surface(
        shape = shape,
        color = colors.surfaceContainer,
        border = BorderStroke(0.5.dp, colors.outline.copy(alpha = 0.4f)),
        modifier = Modifier.width(232.dp).heightIn(min = 86.dp).clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, Modifier.size(18.dp), tint = OpenCodeAccent)
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun OpenCodeHomeContextBanner(snapshot: DesktopOpenCodeSnapshot) {
    val workspaceName = snapshot.selectedWorkspace?.name ?: C.noWorkspace
    val agentLabel = openCodeAgentLabel(snapshot.agent, snapshot.agents)
    Row(
        Modifier.widthIn(max = MaxChatContentWidth).fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OpenCodeHomeChip(Icons.Outlined.FolderOpen, workspaceName, Modifier.weight(1f, fill = false))
        OpenCodeHomeChip(openCodeAgentIcon(snapshot.agent), agentLabel)
    }
}

@Composable
private fun OpenCodeHomeChip(icon: ImageVector, label: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(0.5.dp, colors.outline.copy(alpha = 0.35f)),
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OpenCodeMessageCard(
    row: DesktopMessageRow,
    actions: DesktopFeedInteractions,
    readOnly: Boolean,
    snapshot: DesktopOpenCodeSnapshot,
    canRetry: Boolean,
    controller: DesktopOpenCodeController,
    owner: Any,
    onOpenFullOutput: (title: String, output: String) -> Unit,
) {
    val msg = row.message
    val colors = MaterialTheme.colorScheme
    val selectionHost = LocalUiSelectionHost.current
    val workspace = LocalChatWorkspace.current
    val cleaned = row.copyableText
    var retry by remember(msg.id) { mutableStateOf<DesktopOpenCodeSnapshot?>(null) }
    retry?.let { shown ->
        ConfirmAction(C.retryReply, C.retryWarning, { retry = null }) { controller.regenerate(msg.id, shown) }
    }
    val chatReadOnly = readOnly || snapshot.currentConversation?.readOnly != false
    val canAct = !chatReadOnly && snapshot.currentConversation?.readOnly == false
    val input = snapshot.input
    val reply: (() -> Unit)? = if (canAct && cleaned.isNotBlank() && input != null) {
        {
            controller.changeDraft(input, input.field.insertComposerText(replyQuote(cleaned)))
            input.focusRequest++
        }
    } else null
    val onCopy = { selectionHost.copyText("message", cleaned) }

    if (msg.role == MessageRole.USER) {
        val empty by remember(input) {
            derivedStateOf { input?.field?.text?.isEmpty() == true && input.pending == null }
        }
        DesktopChatUserMessage(
            message = msg,
            text = row.text,
            copyText = cleaned,
            readOnly = !canAct,
            onCopy = onCopy,
            onReply = reply,
            onReuse = if (canAct && input != null) {
                { controller.reuse(snapshot, msg) }
            } else null,
            reuseEnabled = empty && snapshot.editor?.message?.attachments.isNullOrEmpty(),
        ) {
            if (msg.attachments.isNotEmpty()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    msg.attachments.forEach { att ->
                        if (att.isImage) {
                            val src = att.localUri?.takeIf { it.isNotBlank() } ?: att.path
                            DesktopMarkdownImageView(
                                source = src,
                                alt = att.name,
                                base64 = att.base64,
                                mimeType = att.mimeType,
                                maxHeight = 220.dp,
                            )
                        } else {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.surfaceContainerHigh,
                                border = BorderStroke(0.5.dp, colors.outline.copy(alpha = 0.4f)),
                            ) {
                                Text(
                                    text = att.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    } else {
        val roleLabel = when (msg.role) {
            MessageRole.ASSISTANT -> "OpenCode" + (msg.modelId?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
            MessageRole.TOOL -> "Tool"
            MessageRole.SUMMARY -> "Summary"
            MessageRole.SYSTEM -> "System"
            MessageRole.USER -> ""
        }
        val meta = msg.tokenUsage?.takeIf { it.totalTokens > 0 || it.costUsd != null }?.let { u ->
            listOfNotNull(
                "${C.tokens} ${u.totalTokens} (↑ ${u.promptTokens} ↓ ${u.outputTokens})",
                u.reasoningTokens.takeIf { it > 0 }?.let { "${C.thinking} $it" },
                u.costUsd?.let { "${C.cost} ${formatCost(it)}" },
            ).joinToString(" · ")
        }
        DesktopChatAssistantMessage(
            message = msg,
            copyText = cleaned,
            readOnly = !canAct,
            onCopy = onCopy,
            meta = meta,
            onReply = reply,
            onRetry = if (canAct && msg.role == MessageRole.ASSISTANT && canRetry) {
                { retry = snapshot }
            } else null,
        ) {
            if (msg.role != MessageRole.ASSISTANT) {
                Text(
                    roleLabel,
                    fontWeight = FontWeight.SemiBold,
                    style = ChatType.subtitle,
                    color = colors.primary,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            if (msg.isStreaming) {
                Text(
                    L.desktopRender.streamingBadge,
                    style = ChatType.subtitle,
                    color = AppColors.warning,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            if (row.blocks.isNotEmpty()) {
                DesktopMarkdownBlocks(
                    blocks = row.blocks,
                    messageKey = msg.id,
                    uiState = actions.blocks,
                    onOpenFullOutput = onOpenFullOutput,
                    renderTool = { tc ->
                        if (tc.toolType == ToolType.ASK_CHOICE && tc.status == "AWAITING_CHOICE" && tc.questionnaire != null) {
                            if (!chatReadOnly) OpenCodeQuestionCard(
                                snapshot,
                                tc,
                                tc.questionnaire!!,
                                controller,
                                actions.answers.getOrPut(tc.id) { QuestionDraft() },
                            )
                        } else {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = AppColors.codeBg,
                                border = BorderStroke(0.5.dp, colors.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "${tc.name} [${tc.status}]  ${shortPath(tc.command, workspace)}",
                                        style = ChatType.answer.code.copy(textDirection = TextDirection.Ltr),
                                        color = AppColors.codeText,
                                    )
                                    DesktopToolOutput(tc, actions, readOnly, onOpenFullOutput) {
                                        controller.requestToolDetail(tc, owner, msg.conversationId)
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun OpenCodeQuestionCard(
    snapshot: DesktopOpenCodeSnapshot,
    toolCall: ToolCall,
    q: ChoiceQuestionnaire,
    controller: DesktopOpenCodeController,
    draft: QuestionDraft,
) {
    val colors = MaterialTheme.colorScheme
    val selected = draft.selected
    val custom = draft.custom
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = AppColors.warningContainer,
        border = BorderStroke(1.dp, AppColors.warning),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(q.title, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            q.questions.forEach { item ->
                item.description?.let { Text(it, style = ChatType.subtitle, color = colors.onSurfaceVariant) }
                Text(item.prompt, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = colors.onSurface)
                val chosen = selected[item.id].orEmpty()
                item.options.forEach { opt ->
                    val on = opt.id in chosen
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp)
                        .toggleable(on, role = Role.Checkbox) { checked ->
                            if (!item.isMultiSelect && checked) custom.remove(item.id)
                            selected[item.id] = if (item.isMultiSelect) {
                                if (checked) chosen + opt.id else chosen - opt.id
                            } else {
                                if (checked) setOf(opt.id) else emptySet()
                            }
                        }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(on, null)
                        Text(
                            opt.label + (opt.description?.let { " — $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                        )
                    }
                }
                if (item.allowCustomAnswer) {
                    OutlinedTextField(
                        value = custom[item.id].orEmpty(),
                        onValueChange = {
                            if (!item.isMultiSelect && it.isNotBlank()) selected.remove(item.id)
                            custom[item.id] = it
                        },
                        label = { Text(C.customAnswer) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = q.questions.all { selected[it.id].orEmpty().isNotEmpty() || !custom[it.id].isNullOrBlank() },
                    onClick = {
                    val responses = q.questions.map { item ->
                        AskQuestionResponseItemDto(
                            question = item.prompt,
                            selectedOptionIds = selected[item.id].orEmpty().toList(),
                            writeInResponse = custom[item.id]?.trim()?.takeIf { it.isNotBlank() },
                            isMultiSelect = if (item.isMultiSelect) true else null,
                        )
                    }
                    controller.submitChoices(toolCall, responses, snapshot)
                    snapshot.input?.focusRequest++
                }) { Text(C.submitAnswers) }
                TextButton(onClick = { controller.submitChoices(toolCall, null, snapshot) }) { Text(C.cancelQuestion) }
            }
        }
    }
}

@Composable
private fun OpenCodeApprovalsPanel(snapshot: DesktopOpenCodeSnapshot, controller: DesktopOpenCodeController) {
    val pending = snapshot.pendingPermissions
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AppColors.warningContainer,
        border = BorderStroke(1.dp, AppColors.warning),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(C.pendingApprovals, fontWeight = FontWeight.SemiBold, color = AppColors.warning)
            pending.forEach { p ->
                var note by remember(p) { mutableStateOf("") }
                val (icon, title) = permissionTitle(p.action)
                val res = p.resources.joinToString("\n")
                val diff = listOf("diff", "patch").firstNotNullOfOrNull { (p.metadata[it] as? JsonPrimitive)?.contentOrNull }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(icon, null, Modifier.size(18.dp), tint = colors.onSurface)
                        Text(title, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall, color = colors.onSurface)
                    }
                    Text(p.action, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, fontFamily = ChatMono)
                    if (p.action == "shell") {
                        p.resources.joinToString("\n") { "$ $it" }.takeIf { it.isNotBlank() }?.let {
                            Text(it, fontFamily = ChatMono, style = MaterialTheme.typography.labelSmall, color = colors.onSurface)
                        }
                    } else {
                        res.takeIf { it.isNotBlank() }?.let {
                            Text(it, fontFamily = ChatMono, style = MaterialTheme.typography.labelSmall, color = colors.onSurface)
                        }
                        if (!diff.isNullOrBlank()) {
                            Text(
                                diff.lines().take(60).joinToString("\n"),
                                fontFamily = ChatMono,
                                style = ChatType.subtitle,
                                maxLines = 60,
                                color = colors.onSurface,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text(L.opencode.chatUi.tellOpencodeWhatToDoInstead) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (p.save.isNotEmpty()) {
                        Text(
                            L.opencode.chatUi.opencodeRemembersThisForTheProject,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { controller.replyPermission(p.id, "once", null, snapshot) }) {
                            Text(L.common.allow)
                        }
                        OutlinedButton(onClick = { controller.replyPermission(p.id, "always", null, snapshot) }) {
                            if (p.save.isEmpty()) Text(L.opencode.chatUi.alwaysAllowAction(p.action))
                            else Text(L.opencode.chatUi.alwaysAllowValue(p.save.joinToString(", ")))
                        }
                        TextButton(onClick = { controller.replyPermission(p.id, "reject", note.ifBlank { null }, snapshot) }) {
                            Text(C.deny)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OpenCodeQueuePanel(snapshot: DesktopOpenCodeSnapshot, controller: DesktopOpenCodeController) {
    val view = snapshot.queueView ?: return
    val colors = MaterialTheme.colorScheme
    if (view.queue.key.chat != snapshot.currentConversation?.id) return
    val unconfirmed = view.queue.paused == QueuePause.UNCONFIRMED
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (unconfirmed) AppColors.dangerContainer else colors.surfaceContainer,
        border = BorderStroke(1.dp, if (unconfirmed) colors.error else colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.heightIn(max = 148.dp).verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!unconfirmed && view.queue.sending == null) {
                val pause = view.queue.paused == null
                TextButton({ controller.pauseQueue(snapshot, pause) }) { Text(if (pause) C.pauseQueue else C.resumeQueue) }
            }
            Text(if (unconfirmed) C.unconfirmedTitle else C.queuedTitle, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (unconfirmed) {
                Text(C.unconfirmedBody, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Button(onClick = { controller.reconcileUnconfirmed(snapshot) }, enabled = !snapshot.reconciling) {
                    Text(if (snapshot.reconciling) C.reconciling else C.reconcile)
                }
            }
            snapshot.reconcileMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant) }
            view.queue.items.forEach { item ->
                key(item.id) {
                    var discard by remember { mutableStateOf(false) }
                    var interrupt by remember(view.turn) { mutableStateOf(false) }
                    var edit by remember(item.text) { mutableStateOf<String?>(null) }
                    if (discard) ConfirmAction(C.discardQueued, C.discardWarning, { discard = false }) {
                        controller.discardQueued(item.id, snapshot)
                    }
                    if (interrupt) StopGenerationDialog(true, { interrupt = false }) {
                        interrupt = false
                        controller.sendQueued(item.id, snapshot)
                    }
                    Text((listOf(item.text.take(120)) + item.attachments.map { it.name }).joinToString(" "),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurface, maxLines = 3)
                    if (view.queue.sending == item.id) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (edit != null) {
                        OutlinedTextField(edit.orEmpty(), { edit = it }, maxLines = 3)
                        Row {
                            Button({
                                controller.editQueued(snapshot, item.id, edit.orEmpty())
                                edit = null
                            }, enabled = !edit.isNullOrBlank() || item.attachments.isNotEmpty()) { Text(C.save) }
                            TextButton({ edit = null }) { Text(L.common.cancel) }
                        }
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!unconfirmed) {
                                OutlinedButton(onClick = {
                                    if (view.turn != null) interrupt = true else controller.sendQueued(item.id, snapshot)
                                }, enabled = view.canSendNow) { Text(C.sendQueued) }
                                TextButton({
                                    if (view.queue.paused == null) controller.pauseQueue(snapshot, true)
                                    edit = item.text
                                }) { Text(C.edit) }
                            }
                            TextButton({ discard = true }) { Text(C.discardQueued) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun OpenCodeComposerPanel(snapshot: DesktopOpenCodeSnapshot, controller: DesktopOpenCodeController, parent: Component?, home: Boolean = false) {
    val input = snapshot.input ?: return
    val editor = snapshot.editor ?: return
    if (snapshot.currentConversation?.readOnly != false || snapshot.currentConversation.id != editor.id) return
    key(input) {
        val colors = MaterialTheme.colorScheme
        val placeholder = if (home) L.desktopHome.placeholder else L.desktopOpenCode.messageHint
        val focus = remember { FocusRequester() }
        val manager = LocalFocusManager.current
        var help by remember { mutableStateOf(false) }
        var focused by remember { mutableStateOf(false) }
        var stopping by remember(snapshot.turn) { mutableStateOf(false) }
        val field = input.field
        val files = editor.message?.attachments.orEmpty()
        val pending = input.pending
        val canSend = !input.sending && pending == null && !snapshot.openCodeState.isBlocking &&
            !snapshot.isLoadingConversation && field.composition == null && (field.text.isNotBlank() || files.isNotEmpty())
        var dismissed by remember(field) { mutableStateOf(false) }
        val suggest = focused && field.composition == null && !dismissed
        val slash = if (suggest) slashTrigger(field.text, field.selection) else null
        val mention = if (suggest) mentionTrigger(field.text, field.selection) else null
        var paths by remember(mention, snapshot.mediaContext.workspaceUri) { mutableStateOf(emptyList<String>()) }
        LaunchedEffect(mention, snapshot.mediaContext.workspaceUri) {
            if (mention != null) paths = mentionPaths(snapshot.mediaContext, mention.query)
        }
        val choices = when {
            slash != null -> snapshot.slashCommands.asSequence()
                .filter { it.type != "app" }
                .filter { it.name.contains(slash.query, ignoreCase = true) }
                .take(8).map { it.command + " " to it.description }.toList()
            mention != null -> paths.map { it to "" }
            else -> emptyList()
        }
        var index by remember(choices) { mutableIntStateOf(0) }
        LaunchedEffect(input.focusRequest) { focus.requestFocus() }

        fun change(next: TextFieldValue) = controller.changeDraft(input, next)
        fun insert(value: String) {
            if (field != input.field) return
            val start = slash?.index ?: mention?.index ?: return
            change(field.insertComposerText(value, TextRange(start, field.selection.end)))
            focus.requestFocus()
        }
        fun send() {
            if (!canSend) return
            controller.sendDraft(snapshot)
        }
        fun receive(transferable: Transferable?): Boolean {
            val batch = try { transferable?.attachmentBatch() } catch (_: Exception) {
                input.error = C.attachmentError
                return true
            } ?: return false
            controller.attach(input, batch)
            return true
        }
        val drop = remember(input) {
            object : DragAndDropTarget {
                override fun onDrop(event: androidx.compose.ui.draganddrop.DragAndDropEvent) = receive(event.awtTransferable)
            }
        }
        Column(Modifier.widthIn(max = MaxChatContentWidth).fillMaxWidth()) {
            if (choices.isNotEmpty()) {
                val scroll = rememberScrollState()
                val density = LocalDensity.current
                LaunchedEffect(index) { scroll.scrollTo(with(density) { (index * 40).dp.roundToPx() }) }
                Column(Modifier.heightIn(max = 160.dp).verticalScroll(scroll)) {
                    choices.forEachIndexed { i, (value, description) ->
                        Row(Modifier.fillMaxWidth().height(40.dp)
                            .background(if (index == i) colors.secondaryContainer else colors.surface)
                            .semantics { selected = index == i }.clickable { insert(value) }.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(value, maxLines = 1, color = colors.onSurface)
                            Text(description, style = ChatType.subtitle, maxLines = 1, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            Box(
                Modifier.fillMaxWidth().heightIn(min = ComposerMinTotalHeight)
                    .desktopComposerPanel()
                    .dragAndDropTarget({ event ->
                        val data = event.awtTransferable
                        input.pending == null && !input.sending && (data.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.javaFileListFlavor) ||
                            data.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.imageFlavor))
                    }, drop),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    input.error?.let { error ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(error, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error)
                            TextButton({ input.error = null }) { Text(L.common.close) }
                        }
                    }
                    if (files.isNotEmpty() || pending != null) Row(Modifier.horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically) {
                        files.forEach { file ->
                            key(file.id) {
                                InputChip(selected = false, enabled = !input.sending,
                                    onClick = { controller.removeFile(input, file.id) },
                                    label = { Text(file.name, maxLines = 1) },
                                    trailingIcon = { Text("×", Modifier.semantics { contentDescription = C.remove }) })
                            }
                        }
                        if (pending != null) {
                            CircularProgressIndicator(Modifier.size(18.dp))
                            if (!pending.committing) TextButton({ pending.cancelled = true }) { Text(L.common.cancel) }
                        }
                    }
                    BasicTextField(
                        value = field, onValueChange = ::change, maxLines = 6,
                        readOnly = input.sending,
                        textStyle = ChatType.editor.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = ComposerMinEditorHeight)
                            .padding(horizontal = 6.dp, vertical = 5.dp).testTag("composer")
                            .semantics { contentDescription = placeholder }
                            .focusRequester(focus).onFocusChanged { focused = it.isFocused }
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown || input.field.composition != null) return@onPreviewKeyEvent false
                                when {
                                    event.key == Key.Escape -> {
                                        when {
                                            choices.isNotEmpty() -> dismissed = true
                                            help -> help = false
                                            else -> manager.clearFocus()
                                        }
                                    }
                                    (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.V ->
                                        return@onPreviewKeyEvent receive(runCatching { Toolkit.getDefaultToolkit().systemClipboard.getContents(null) }.getOrNull())
                                    event.isAltPressed || event.isCtrlPressed || event.isMetaPressed -> return@onPreviewKeyEvent false
                                    event.key == Key.Tab -> {
                                        if (choices.isNotEmpty() && !event.isShiftPressed) insert(choices[index].first)
                                        else manager.moveFocus(if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                                    }
                                    event.isShiftPressed -> return@onPreviewKeyEvent false
                                    choices.isNotEmpty() && event.key == Key.DirectionDown -> index = (index + 1) % choices.size
                                    choices.isNotEmpty() && event.key == Key.DirectionUp -> index = (index + choices.lastIndex) % choices.size
                                    event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                                        if (choices.isNotEmpty()) insert(choices[index].first) else send()
                                    }
                                    else -> return@onPreviewKeyEvent false
                                }
                                true
                            },
                        decorationBox = { inner ->
                            Box {
                                if (field.text.isEmpty()) Text(placeholder, style = ChatType.editor, color = colors.onSurfaceVariant)
                                inner()
                            }
                        },
                    )
                    if (help) Text(C.shortcuts, style = ChatType.subtitle, color = colors.onSurfaceVariant)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (home) {
                            DesktopComposerIconButton(
                                icon = Icons.Outlined.FolderOpen,
                                label = L.desktopHome.importFile,
                                enabled = pending == null && !input.sending,
                                onClick = {
                                    val picker = FileDialog(parent as? Frame, L.desktopHome.importFile, FileDialog.LOAD)
                                    try {
                                        picker.isMultipleMode = true
                                        picker.isVisible = true
                                        if (picker.files.isNotEmpty()) controller.attach(input, AttachmentBatch(picker.files.toList()))
                                    } finally { picker.dispose() }
                                    input.focusRequest++
                                },
                            )
                            DesktopComposerIconButton(
                                icon = Icons.Outlined.Terminal,
                                label = L.desktopHome.tools,
                                enabled = pending == null && !input.sending,
                                onClick = {
                                    if (field.text.isEmpty()) change(TextFieldValue("/", TextRange(1)))
                                    focus.requestFocus()
                                    input.focusRequest++
                                },
                            )
                            DesktopComposerIconButton(
                                icon = Icons.Outlined.Mic,
                                label = L.desktopHome.mic,
                                enabled = pending == null && !input.sending,
                                onClick = {
                                    input.error = L.desktopHome.voiceUnavailable
                                    focus.requestFocus()
                                },
                            )
                        } else {
                            DesktopComposerIconButton(
                                icon = Icons.Outlined.AttachFile,
                                label = C.attach,
                                enabled = pending == null && !input.sending,
                                onClick = {
                                    val picker = FileDialog(parent as? Frame, C.attach, FileDialog.LOAD)
                                    try {
                                        picker.isMultipleMode = true
                                        picker.isVisible = true
                                        if (picker.files.isNotEmpty()) controller.attach(input, AttachmentBatch(picker.files.toList()))
                                    } finally { picker.dispose() }
                                    input.focusRequest++
                                },
                            )
                            DesktopComposerIconButton(
                                icon = Icons.Outlined.Keyboard,
                                label = C.keys,
                                onClick = { help = !help },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (snapshot.isStreaming) {
                            DesktopComposerStopButton(
                                onClick = { stopping = true },
                                enabled = snapshot.turn != null,
                            )
                        }
                        DesktopComposerSendButton(
                            enabled = canSend,
                            queue = snapshot.isStreaming || snapshot.queueView != null,
                            label = if (snapshot.isStreaming || snapshot.queueView != null) C.queue else C.send,
                            onClick = ::send,
                        )
                    }
                }
            }
        }
        if (stopping) StopGenerationDialog(onDismiss = { stopping = false }, onConfirm = {
            stopping = false
            controller.stopActive(snapshot)
            input.focusRequest++
        })
    }
}
