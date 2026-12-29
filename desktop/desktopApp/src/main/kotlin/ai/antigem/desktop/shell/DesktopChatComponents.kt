// Shared desktop chat visuals adapted from AntiGem's Eta chat frame, message and composer components
// (MessageBubble.kt, ComposerEditor.kt, ComposerActions.kt, ChatFrame.kt; GPL-3.0).
package ai.antigem.desktop.shell

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import ai.antigem.theme.ChatType
import ai.antigem.ui.chat.MaxChatContentWidth
import ai.antigem.ui.components.ChatActionIcons
import ai.antigem.ui.components.LocalChatPage
import ai.antigem.ui.components.appGlassPanel
import ai.antigem.ui.components.a11yMinTouchTarget
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape

/** End-aligned prompt bubble, with attachments grouped above the text and compact actions below. */
@Composable
internal fun DesktopChatUserMessage(
    message: ChatMessage,
    text: String,
    copyText: String,
    readOnly: Boolean,
    onCopy: () -> Boolean,
    onReply: (() -> Unit)? = null,
    onReuse: (() -> Unit)? = null,
    reuseEnabled: Boolean = true,
    modifier: Modifier = Modifier,
    attachments: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    var copied by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }
    val canAct = !readOnly && !message.isStreaming
    val showActions = copyText.isNotBlank() || (canAct && text.isNotBlank() && (onReply != null || onReuse != null))
    Column(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            Modifier.widthIn(max = 520.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            attachments()
            if (text.isNotBlank()) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 4.dp))
                        .background(colors.surfaceContainerHigh)
                        .padding(horizontal = 16.dp, vertical = 10.5.dp),
                ) {
                    Text(
                        text = text,
                        style = ChatType.user.copy(textDirection = TextDirection.Content),
                        color = colors.onSurface,
                    )
                }
            }
        }
        if (showActions) {
            Row(
                Modifier.padding(top = 4.dp, end = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (copyText.isNotBlank()) {
                    DesktopMessageActionButton(
                        icon = if (copied) ChatActionIcons.Check else ChatActionIcons.Copy,
                        label = if (copied) L.common.copied else L.common.copy,
                        tint = if (copied) colors.primary else colors.onSurfaceVariant,
                        onClick = { copied = onCopy() },
                    )
                }
                if (canAct && text.isNotBlank()) {
                    onReply?.let { reply ->
                        DesktopMessageActionButton(
                            icon = Icons.AutoMirrored.Outlined.Reply,
                            label = L.desktopCodex.reply,
                            onClick = reply,
                        )
                    }
                    onReuse?.let { reuse ->
                        DesktopMessageActionButton(
                            icon = Icons.Outlined.EditNote,
                            label = L.desktopCodex.reuse,
                            enabled = reuseEnabled,
                            onClick = reuse,
                        )
                    }
                }
            }
        }
    }
}

/** Assistant answer drawn directly on the chat canvas, without a card or role header. */
@Composable
internal fun DesktopChatAssistantMessage(
    message: ChatMessage,
    copyText: String,
    readOnly: Boolean,
    onCopy: () -> Boolean,
    meta: String? = null,
    onReply: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var copied by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }
    val canAct = !readOnly && !message.isStreaming
    val showActions = !message.isStreaming &&
        (copyText.isNotBlank() || (canAct && onReply != null) || (canAct && onRetry != null))
    Column(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp),
    ) {
        content()
        if (!message.isStreaming && !meta.isNullOrBlank()) {
            Text(
                text = meta,
                style = ChatType.subtitle,
                color = colors.onSurface.copy(alpha = 0.52f),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (showActions) {
            Row(
                Modifier.padding(start = 6.dp, top = 4.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (copyText.isNotBlank()) {
                    DesktopMessageActionButton(
                        icon = if (copied) ChatActionIcons.Check else ChatActionIcons.Copy,
                        label = if (copied) L.common.copied else L.common.copy,
                        tint = if (copied) colors.primary else colors.onSurfaceVariant,
                        onClick = { copied = onCopy() },
                    )
                }
                if (canAct && copyText.isNotBlank()) {
                    onReply?.let { reply ->
                        DesktopMessageActionButton(
                            icon = Icons.AutoMirrored.Outlined.Reply,
                            label = L.desktopCodex.reply,
                            onClick = reply,
                        )
                    }
                }
                if (canAct && onRetry != null) {
                    DesktopMessageActionButton(
                        icon = ChatActionIcons.Refresh,
                        label = L.desktopCodex.retryReply,
                        tint = colors.onSurface.copy(alpha = 0.55f),
                        onClick = onRetry,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DesktopMessageActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(28.dp).a11yMinTouchTarget(false),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(16.dp),
            tint = if (enabled) tint else tint.copy(alpha = 0.35f),
        )
    }
}

/** Vertical Eta footer fade: transparent at the top, surface by the bottom edge. */
@Composable
internal fun DesktopChatFooter(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val surface = MaterialTheme.colorScheme.surface
    val fade = remember(surface) {
        Brush.verticalGradient(
            0f to Color.Transparent,
            0.26f to surface.copy(alpha = 0.86f),
            0.55f to surface.copy(alpha = 0.98f),
            1f to surface,
        )
    }
    Column(
        modifier.fillMaxWidth().background(fade),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = MaxChatContentWidth).fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/** Quiet rounded chip used by the workspace, model, agent and permission controls. */
@Composable
internal fun DesktopControlChip(
    text: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    leadingTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    selected: Boolean = false,
    enabled: Boolean = true,
    showChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val fill = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh
    val ink = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        selected -> colors.onSecondaryContainer
        else -> colors.onSurface
    }
    val base = modifier
        .clip(shape)
        .background(fill.copy(alpha = if (enabled) 0.94f else 0.55f))
        .border(0.5.dp, colors.outline.copy(alpha = 0.28f), shape)
    val interactive = if (onClick == null) base else base.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    Row(
        interactive.heightIn(min = 34.dp).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = if (selected) ink else leadingTint.copy(alpha = if (enabled) 1f else 0.38f),
            )
        }
        Text(
            text = text,
            style = ChatType.effort,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 240.dp),
        )
        if (showChevron) {
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = colors.onSurfaceVariant.copy(alpha = if (enabled) 0.85f else 0.38f),
            )
        }
    }
}

@Composable
internal fun DesktopComposerIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val colors = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(40.dp).semantics { contentDescription = label },
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
        )
    }
}

@Composable
internal fun DesktopComposerSendButton(
    enabled: Boolean,
    queue: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val fill = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.08f)
    val ink = if (enabled) colors.onPrimary else colors.onSurfaceVariant.copy(alpha = 0.55f)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(40.dp).semantics { contentDescription = label },
    ) {
        Box(Modifier.size(32.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = if (queue) Icons.AutoMirrored.Filled.PlaylistAdd else Icons.AutoMirrored.Outlined.Send,
                contentDescription = null,
                modifier = Modifier.size(if (queue) 20.dp else 17.dp),
                tint = ink,
            )
        }
    }
}

@Composable
internal fun DesktopComposerStopButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(40.dp).semantics { contentDescription = L.common.stop },
    ) {
        val fill = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.12f)
        val ink = if (enabled) colors.surface else colors.onSurfaceVariant.copy(alpha = 0.5f)
        Box(Modifier.size(32.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = ChatActionIcons.Stop,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = ink,
            )
        }
    }
}

/** Eta glass composer capsule with the flat surfaceContainer fallback when blur is unavailable. */
@Composable
internal fun Modifier.desktopComposerPanel(): Modifier {
    val page = LocalChatPage.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val shape = remember { GlassShape(24.dp) }
    if (page == null) {
        val fill = if (!dark && colors.surfaceContainer == colors.surface) Color(0xFFF5F6F8) else colors.surfaceContainer
        return clip(shape).background(fill).border(0.5.dp, colors.outline.copy(alpha = 0.5f), shape)
    }
    return appGlassPanel(
        backdrop = page,
        shape = shape,
        style = GlassDefaults.style(dark),
        material = GlassMaterials.puredThinGlass(dark),
        stroke = GlassEdgeStrokes.forTheme(dark, GlassEdgeStrokes.SmallLight, GlassEdgeStrokes.SmallDark),
        shadow = GlassShadows.Regular,
    )
}

/** Small rounded surface for queue/approval/error cards inside the footer or feed. */
@Composable
internal fun DesktopChatCardSurface(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    borderColor: Color = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = color,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, borderColor),
        modifier = modifier,
    ) {
        Column(content = content)
    }
}
