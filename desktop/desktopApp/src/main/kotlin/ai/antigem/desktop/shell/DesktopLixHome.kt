// LIX-inspired desktop home: dark rounded stage, icon rail, gradient orb, greeting, composer and suggestion cards.
// Adapted to AntiGem's theme, navigation and OpenCode session so it is visible from the very first frame.
package ai.antigem.desktop.shell

import ai.antigem.data.agent.opencode.OpenCodeState
import ai.antigem.desktop.profile.DesktopAppearancePrefs
import ai.antigem.desktop.session.DesktopOpenCodeController
import ai.antigem.desktop.session.DesktopOpenCodeSnapshot
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.theme.AppColors
import ai.antigem.theme.ChatType
import ai.antigem.theme.EtaSurface
import ai.antigem.theme.LocalChatScheme
import ai.antigem.ui.agents.AgentStatusDot
import ai.antigem.ui.chat.MaxChatContentWidth
import ai.antigem.ui.components.AgentLogo
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.awt.Component
import java.awt.Cursor

/**
 * Full-window home shown before a conversation starts (and whenever the user has no active chat).
 * The outer canvas, rounded card, left icon rail and central orb follow the LIX visual reference;
 * every rail action maps to AntiGem's existing navigation, settings, history and OpenCode session.
 */
@Composable
internal fun DesktopLixHome(
    parent: Component?,
    controller: WorkspaceController,
    nav: DesktopNavigationController,
    openCode: DesktopOpenCodeController,
    snapshot: DesktopOpenCodeSnapshot,
    appearance: DesktopAppearancePrefs,
    onAppearanceChange: (DesktopAppearancePrefs) -> Unit,
    onRetryBridge: (() -> Unit)?,
    quit: () -> Unit,
    warning: String?,
    notice: String?,
    onDismissNotices: () -> Unit,
    layoutMode: DesktopLayoutMode,
    modifier: Modifier = Modifier,
) {
    val chatScheme = LocalChatScheme.current
    val colors = MaterialTheme.colorScheme
    EtaSurface(chatScheme) {
        var showControls by remember { mutableStateOf(false) }
        val workspaceState by controller.state.collectAsState()
        Box(
            modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        listOf(
                            colors.surfaceContainerLowest,
                            colors.background,
                        )
                    )
                )
                .testTag("desktop-lix-home"),
        ) {
            Column(Modifier.fillMaxSize()) {
                listOfNotNull(warning, notice).forEach { message ->
                    Surface(color = AppColors.warningContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                message,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onDismissNotices) { Text(L.common.close) }
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(10.dp)) {
                    Surface(
                        shape = RoundedCornerShape(26.dp),
                        color = colors.surface,
                        tonalElevation = 2.dp,
                        shadowElevation = 12.dp,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(26.dp)),
                    ) {
                        Row(Modifier.fillMaxSize()) {
                            DesktopLixRail(
                                nav = nav,
                                openCode = openCode,
                                snapshot = snapshot,
                                showControls = showControls,
                                onToggleControls = { showControls = !showControls },
                                appearance = appearance,
                                onAppearanceChange = onAppearanceChange,
                                quit = quit,
                            )
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .width(1.dp)
                                    .background(colors.outlineVariant.copy(alpha = 0.5f)),
                            )
                            DesktopLixCenter(
                                parent = parent,
                                controller = controller,
                                nav = nav,
                                openCode = openCode,
                                snapshot = snapshot,
                                showControls = showControls,
                                onToggleControls = { showControls = !showControls },
                                onRetryBridge = onRetryBridge,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                }
            }
            if (nav.compactDrawerOpen) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.36f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = nav::closeCompactDrawer,
                        )
                        .testTag("compact-drawer-scrim"),
                )
                Surface(
                    shape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
                    color = colors.surfaceVariant,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(min = 260.dp, max = 340.dp)
                        .fillMaxWidth(0.84f)
                        .align(Alignment.CenterStart),
                ) {
                    DesktopHistorySidebar(
                        nav = nav,
                        workspaceState = workspaceState,
                        chatHistory = activeChat(controller.codex.state.value, snapshot, controller.codex, openCode).history,
                        parent = parent,
                        isOpen = true,
                        onConversationSelected = { id ->
                            nav.closeCompactDrawer()
                            openCode.selectConversation(id)
                        },
                        onNewChat = {
                            nav.closeCompactDrawer()
                            openCode.newChat()
                        },
                        onOpenSettings = {
                            nav.closeCompactDrawer()
                            nav.openSettings(DesktopNavigationController.SETTINGS_MAIN, fromDrawer = false)
                        },
                        onOpenConnections = {
                            nav.closeCompactDrawer()
                            nav.openConnections(fromDrawer = false)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopLixRail(
    nav: DesktopNavigationController,
    openCode: DesktopOpenCodeController,
    snapshot: DesktopOpenCodeSnapshot,
    showControls: Boolean,
    onToggleControls: () -> Unit,
    appearance: DesktopAppearancePrefs,
    onAppearanceChange: (DesktopAppearancePrefs) -> Unit,
    quit: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxHeight().width(64.dp)) {
    val scrollable = maxHeight < 430.dp
    Column(
        Modifier
            .fillMaxHeight()
            .width(64.dp)
            .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(vertical = 14.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            AgentLogo(AgentKind.AGY, Modifier.size(26.dp), background = colors.surfaceContainerHigh)
        }
        Spacer(Modifier.height(10.dp))
        LixRailButton(
            icon = Icons.Outlined.AddComment,
            label = L.chat.screen.newChat,
            selected = false,
        ) {
            nav.closeCompactDrawer()
            openCode.newChat()
        }
        LixRailButton(
            icon = Icons.Outlined.FolderOpen,
            label = L.desktopAttach.workspace,
            selected = showControls,
            onClick = onToggleControls,
        )
        LixRailButton(
            icon = Icons.Outlined.History,
            label = L.desktopCodex.threads,
            selected = nav.compactDrawerOpen,
        ) {
            nav.compactDrawerOpen = !nav.compactDrawerOpen
        }
        LixRailButton(
            icon = Icons.Outlined.Extension,
            label = L.settings.extensions.appPlugins,
            selected = false,
        ) {
            nav.openSettings(DesktopNavigationController.SETTINGS_PLUGINS)
        }
        LixRailButton(
            icon = Icons.Outlined.Settings,
            label = L.desktopNav.settingsTitle,
            selected = false,
        ) {
            nav.openSettings(DesktopNavigationController.SETTINGS_MAIN)
        }
        if (scrollable) Spacer(Modifier.height(18.dp)) else Spacer(Modifier.weight(1f))
        AppearanceMenuButton(appearance, onAppearanceChange)
        LixRailButton(
            icon = Icons.Outlined.Logout,
            label = L.desktopAttach.quit,
            selected = false,
            onClick = quit,
        )
    }
    }
}

@Composable
private fun LixRailButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .size(44.dp)
            .clip(shape)
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .pointerHoverIcon(PointerIcon(Cursor(Cursor.HAND_CURSOR)))
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            modifier = Modifier.size(22.dp),
            tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun DesktopLixCenter(
    parent: Component?,
    controller: WorkspaceController,
    nav: DesktopNavigationController,
    openCode: DesktopOpenCodeController,
    snapshot: DesktopOpenCodeSnapshot,
    showControls: Boolean,
    onToggleControls: () -> Unit,
    onRetryBridge: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(modifier) {
        val viewport = maxHeight
        // Soft gradient wash behind the orb, local to the home card.
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-90).dp)
                .size(460.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            Color(0xFF7C3AED).copy(alpha = 0.12f),
                            Color(0xFF10B981).copy(alpha = 0.05f),
                            Color.Transparent,
                        )
                    )
                ),
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = viewport)
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                AgentStatusDot(
                    colors = controller.state.value.statusColors(),
                    size = 8.dp,
                    pulsing = controller.state.value.loading,
                )
                Text(
                    snapshot.selectedWorkspace?.name ?: L.desktopCodex.noWorkspace,
                    style = ChatType.project,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = onToggleControls, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Outlined.Tune,
                        contentDescription = L.desktopAttach.workspace,
                        modifier = Modifier.size(18.dp),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
            if (showControls) {
                OpenCodeControlsBar(snapshot, openCode) { project -> nav.requestWorkspaceSwitch(project) }
                Spacer(Modifier.height(8.dp))
            }
            OpenCodeHomeOrb()
            Spacer(Modifier.height(18.dp))
            Column(
                modifier = Modifier.widthIn(max = 620.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    L.desktopHome.greeting,
                    style = MaterialTheme.typography.headlineMedium,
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
            Spacer(Modifier.height(24.dp))
            if (!snapshot.sessionReady) {
                val failure = snapshot.status?.error?.takeIf { it.isNotBlank() }
                    ?: snapshot.sessionError?.takeIf { it.isNotBlank() }
                val connecting = failure == null &&
                    (snapshot.openCodeState == OpenCodeState.CHECKING || snapshot.openCodeState == OpenCodeState.READY)
                val status = failure
                    ?: if (snapshot.openCodeState != OpenCodeState.READY) snapshot.openCodeState.label else null
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(0.5.dp, colors.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.widthIn(max = MaxChatContentWidth).fillMaxWidth().padding(horizontal = 4.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (connecting) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                status ?: L.desktopAttach.loading,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (failure != null) colors.error else colors.onSurfaceVariant,
                            )
                        }
                        if (!connecting) {
                            TextButton(onClick = { onRetryBridge?.invoke() ?: openCode.retryConnections() }) {
                                Text(L.desktopAttach.retry)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            } else {
                key(snapshot.input) {
                    OpenCodeQueuePanel(snapshot, openCode)
                    OpenCodeComposerPanel(snapshot, openCode, parent, home = true)
                }
                Spacer(Modifier.height(18.dp))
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
                        openCode.editDraft(L.desktopHome.suggestionExplorePrompt)
                        snapshot.input?.let { it.focusRequest++ }
                    },
                )
                OpenCodeSuggestionCard(
                    icon = Icons.Outlined.Lightbulb,
                    title = L.desktopHome.suggestionPlanTitle,
                    text = L.desktopHome.suggestionPlanText,
                    enabled = editable,
                    onClick = {
                        openCode.editDraft(L.desktopHome.suggestionPlanPrompt)
                        snapshot.input?.let { it.focusRequest++ }
                    },
                )
                OpenCodeSuggestionCard(
                    icon = Icons.Outlined.CheckCircle,
                    title = L.desktopHome.suggestionReviewTitle,
                    text = L.desktopHome.suggestionReviewText,
                    enabled = editable,
                    onClick = {
                        openCode.editDraft(L.desktopHome.suggestionReviewPrompt)
                        snapshot.input?.let { it.focusRequest++ }
                    },
                )
            }
            Spacer(Modifier.height(14.dp))
            OpenCodeHomeContextBanner(snapshot)
            Spacer(Modifier.height(24.dp))
        }
        }
    }
}
