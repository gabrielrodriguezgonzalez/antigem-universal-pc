@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package ai.antigem.desktop.shell

import ai.antigem.data.agent.codex.CodexPolicy
import ai.antigem.data.agent.opencode.OpenCodeSettings
import ai.antigem.desktop.DesktopLanguage
import ai.antigem.desktop.GitHubProvisioner
import ai.antigem.desktop.LocalBridgeState
import ai.antigem.desktop.OpenCodeProvisioner
import ai.antigem.desktop.profile.DesktopAppearancePrefs
import ai.antigem.desktop.profile.DesktopThemeMode
import ai.antigem.desktop.profile.EndpointId
import ai.antigem.desktop.profile.Preferences
import ai.antigem.desktop.profile.ProfileRef
import ai.antigem.i18n.L
import ai.antigem.theme.Accent
import ai.antigem.theme.ChatType
import ai.antigem.theme.EtaSurface
import ai.antigem.theme.LocalBaseScheme
import ai.antigem.theme.Palette
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.awt.Component
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Desktop Settings destination rendered inside [DesktopNavigationController]'s caller stack.
 *
 * Follows the shared Settings design rules: grouped cards, plain 24 dp outline icons with no colored tile,
 * and title-only navigation links with a mirrored chevron. Returns to the exact caller via [onBack].
 */
@Composable
internal fun DesktopSettingsPane(
    section: String,
    visitId: Long,
    parent: Component?,
    workspace: WorkspaceController,
    preferences: Preferences,
    restored: Placement,
    appearance: DesktopAppearancePrefs,
    onAppearanceChange: (DesktopAppearancePrefs) -> Unit,
    onSelectProfile: (ProfileRef, EndpointId) -> Unit,
    onNavigateSection: (String) -> Unit,
    onBack: (Long) -> Unit,
    onDone: (Long) -> Unit = onBack,
    modifier: Modifier = Modifier,
    openCode: OpenCodeProvisioner? = null,
    bridgeState: LocalBridgeState? = null,
    onRetryBridge: (() -> Unit)? = null,
    github: GitHubProvisioner? = null,
    onOpenProject: ((String, String) -> Unit)? = null,
) {
    EtaSurface(LocalBaseScheme.current) {
        val colors = MaterialTheme.colorScheme
        val title = when (section) {
            DesktopNavigationController.SETTINGS_APPEARANCE -> L.desktopNav.settingsAppearance
            DesktopNavigationController.SETTINGS_LANGUAGE -> L.common.language
            DesktopNavigationController.SETTINGS_CONNECTIONS -> L.desktopNav.settingsConnections
            DesktopNavigationController.SETTINGS_CODEX -> L.desktopNav.settingsCodex
            DesktopNavigationController.SETTINGS_OPENCODE -> L.opencode.settings.opencodeCli
            DesktopNavigationController.SETTINGS_PROVIDERS -> L.settings.agents.provider
            DesktopNavigationController.SETTINGS_PLUGINS -> L.settings.extensions.appPlugins
            DesktopNavigationController.SETTINGS_REA -> L.desktopRea.title
            DesktopNavigationController.SETTINGS_PLUGIN_REPOSITORIES -> L.settings.webViewExtensions.repositories
            DesktopNavigationController.SETTINGS_GITHUB -> L.settings.shell.github
            else -> L.desktopNav.settingsTitle
        }

        Column(
            modifier
                .fillMaxSize()
                .testTag("desktop-settings-pane-$section")
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                        onBack(visitId)
                        true
                    } else false
                }
        ) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = { onBack(visitId) },
                    modifier = Modifier.testTag("settings-back-button"),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = L.desktopNav.back,
                        tint = colors.onSurface,
                    )
                }
                Text(
                    title,
                    style = ChatType.title,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onDone(visitId) },
                    modifier = Modifier.testTag("settings-done-button"),
                ) {
                    Text(L.desktopNav.done)
                }
            }
            HorizontalDivider(color = colors.outlineVariant)

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier
                        .widthIn(max = 720.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when (section) {
                        DesktopNavigationController.SETTINGS_MAIN -> {
                            SettingsCard {
                                SettingsLinkRow(
                                    icon = Icons.Outlined.Palette,
                                    title = L.desktopNav.settingsAppearance,
                                    tag = "settings-link-appearance",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_APPEARANCE) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.Language,
                                    title = L.common.language,
                                    tag = "settings-link-language",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_LANGUAGE) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.Hub,
                                    title = L.desktopNav.settingsConnections,
                                    tag = "settings-link-connections",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_CONNECTIONS) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.SmartToy,
                                    title = L.desktopNav.settingsCodex,
                                    tag = "settings-link-codex",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_CODEX) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.Code,
                                    title = L.opencode.settings.opencodeCli,
                                    tag = "settings-link-opencode",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_OPENCODE) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.Key,
                                    title = L.settings.agents.provider,
                                    tag = "settings-link-providers",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_PROVIDERS) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.Extension,
                                    title = L.settings.extensions.appPlugins,
                                    tag = "settings-link-plugins",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_PLUGINS) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.Build,
                                    title = L.desktopRea.title,
                                    tag = "settings-link-rea",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_REA) },
                                )
                                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                                SettingsLinkRow(
                                    icon = Icons.Outlined.AccountTree,
                                    title = L.settings.shell.github,
                                    tag = "settings-link-github",
                                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_GITHUB) },
                                )
                            }
                        }

                        DesktopNavigationController.SETTINGS_APPEARANCE -> {
                            DesktopAppearanceSettingsContent(appearance, onAppearanceChange)
                        }

                        DesktopNavigationController.SETTINGS_LANGUAGE -> {
                            DesktopLanguageSettingsContent()
                        }

                        DesktopNavigationController.SETTINGS_CONNECTIONS -> {
                            ConnectionsWorkbench(
                                parent = parent,
                                controller = workspace,
                                preferences = preferences,
                                restored = restored,
                                selected = onSelectProfile,
                                showStatusPanel = true,
                            )
                        }

                        DesktopNavigationController.SETTINGS_CODEX -> {
                            DesktopCodexSettingsContent(workspace)
                        }

                        DesktopNavigationController.SETTINGS_OPENCODE -> {
                            DesktopOpenCodeSettingsContent(workspace, openCode, bridgeState, onRetryBridge)
                        }

                        DesktopNavigationController.SETTINGS_PROVIDERS -> {
                            DesktopProvidersSettingsContent(workspace)
                        }

                        DesktopNavigationController.SETTINGS_PLUGINS,
                        DesktopNavigationController.SETTINGS_PLUGIN_REPOSITORIES -> {
                            DesktopPluginsSettingsContent(section, workspace, parent, onNavigateSection)
                        }

                        DesktopNavigationController.SETTINGS_REA -> {
                            DesktopReaSettingsContent(
                                workspace = workspace,
                                parent = parent,
                                onOpenPlugins = { onNavigateSection(DesktopNavigationController.SETTINGS_PLUGINS) },
                            )
                        }

                        DesktopNavigationController.SETTINGS_GITHUB -> {
                            GitHubSettingsContent(
                                github = github,
                                parent = parent,
                                onOpenProject = onOpenProject,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun SettingsLinkRow(
    icon: ImageVector,
    title: String,
    tag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = colors.onSurfaceVariant)
        Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface, modifier = Modifier.weight(1f))
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun DesktopAppearanceSettingsContent(
    appearance: DesktopAppearancePrefs,
    onChange: (DesktopAppearancePrefs) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(L.settings.eta.colors, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(DesktopThemeMode.SYSTEM, DesktopThemeMode.LIGHT, DesktopThemeMode.DARK).forEach { mode ->
                    FilterChip(
                        selected = appearance.themeMode == mode,
                        onClick = { onChange(appearance.copy(themeMode = mode)) },
                        modifier = Modifier.testTag("settings-theme-mode-$mode"),
                        label = {
                            Text(
                                when (mode) {
                                    DesktopThemeMode.SYSTEM -> L.settings.eta.system
                                    DesktopThemeMode.LIGHT -> L.settings.themeQuick.light
                                    else -> L.settings.themeQuick.dark
                                }
                            )
                        },
                    )
                }
            }
            SettingsSwitchRow(L.settings.eta.monet, appearance.monet, tag = "settings-monet-switch") { onChange(appearance.copy(monet = it)) }
            if (appearance.monet) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(Palette.TONAL_SPOT, Palette.VIBRANT, Palette.EXPRESSIVE, Palette.NEUTRAL).forEach { palette ->
                        FilterChip(
                            selected = appearance.palette.equals(palette.name, ignoreCase = true),
                            onClick = { onChange(appearance.copy(palette = palette.name.lowercase())) },
                            label = { Text(palette.name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)) },
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(Accent.BLUE, Accent.TEAL, Accent.GREEN, Accent.ORANGE, Accent.PURPLE).forEach { accent ->
                        FilterChip(
                            selected = appearance.accent.equals(accent.name, ignoreCase = true),
                            onClick = { onChange(appearance.copy(accent = accent.name.lowercase())) },
                            label = { Text(accent.name.lowercase().replaceFirstChar(Char::uppercase)) },
                        )
                    }
                }
                SettingsSwitchRow(L.settings.eta.black, appearance.pureBlack) {
                    onChange(appearance.copy(pureBlack = it))
                }
            }
            SettingsSwitchRow(L.settings.eta.effects, appearance.blurEffects) {
                onChange(appearance.copy(blurEffects = it))
            }
            SettingsSwitchRow(L.pets.packs.motion, appearance.reducedMotion) {
                onChange(appearance.copy(reducedMotion = it))
            }
        }
    }

    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "${L.settings.dialog.appTextSize}: ${(appearance.appFontScale * 100).roundToInt()}%",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
            )
            Slider(
                value = appearance.appFontScale,
                onValueChange = { onChange(appearance.copy(appFontScale = it)) },
                valueRange = 0.85f..1.40f,
            )
            Text(
                "${L.settings.dialog.chatTextSize}: ${(appearance.chatFontScale * 100).roundToInt()}%",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
            )
            Slider(
                value = appearance.chatFontScale,
                onValueChange = { onChange(appearance.copy(chatFontScale = it)) },
                valueRange = 0.85f..1.50f,
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    tag: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
    }
}

@Composable
private fun DesktopLanguageSettingsContent() {
    val colors = MaterialTheme.colorScheme
    val currentId = DesktopLanguage.state.id
    val scope = rememberCoroutineScope()
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                L.settings.language.appLanguage,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                L.settings.language.appLanguageAbout,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            DesktopLanguage.CHOICES.forEach { choice ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.RadioButton) { scope.launch { DesktopLanguage.applyAndSave(choice.id) } }
                        .heightIn(min = 52.dp)
                        .testTag("settings-language-${choice.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RadioButton(
                        selected = currentId == choice.id,
                        onClick = { scope.launch { DesktopLanguage.applyAndSave(choice.id) } },
                    )
                    Column(Modifier.weight(1f)) {
                        Text(choice.nativeName, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                        if (choice.nativeName != choice.englishName) {
                            Text(choice.englishName, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopOpenCodeSettingsContent(
    workspace: WorkspaceController,
    openCode: OpenCodeProvisioner?,
    bridgeState: LocalBridgeState?,
    onRetryBridge: (() -> Unit)?,
) {
    val snap by workspace.openCode.state.collectAsState()
    val colors = MaterialTheme.colorScheme
    OpenCodeCard(openCode = openCode, bridgeState = bridgeState, onRetryBridge = onRetryBridge)
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L.opencode.settings.opencodeCli, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                snap.openCodeState.label + (snap.status?.version?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (!snap.sessionReady) {
                Text(L.desktopNav.attachToBrowse, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                OutlinedButton(onClick = workspace.openCode::retryConnections) { Text(L.desktopAttach.retry) }
            } else {
                Text(L.desktopOpenCode.permissions, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OpenCodeSettings.MODES.forEach { mode ->
                        FilterChip(
                            selected = snap.permissionMode == mode,
                            onClick = { workspace.openCode.setPermissionMode(mode) },
                            label = { Text(openCodeModeLabel(mode)) },
                        )
                    }
                }
                if (snap.agents.isNotEmpty()) {
                    Text(L.opencode.chatUi.agent, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        snap.agents.forEach { agent ->
                            FilterChip(
                                selected = snap.agent == agent.id,
                                onClick = { workspace.openCode.selectAgent(agent.id) },
                                label = { Text(agent.name.ifBlank { agent.id }.replaceFirstChar { it.uppercase() }) },
                            )
                        }
                    }
                }
                if (snap.allModels.isNotEmpty()) {
                    Text(L.desktopOpenCode.models, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    snap.allModels.take(40).forEach { model ->
                        SettingsSwitchRow(
                            label = model.displayName + (model.baseName.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                            checked = !snap.hiddenModels.contains(model.id),
                        ) { enabled ->
                            workspace.openCode.setModelEnabled(model.id, enabled)
                        }
                        if (!snap.hiddenModels.contains(model.id)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = snap.selectedModelId == model.id,
                                    onClick = { workspace.openCode.selectModel(model.id) },
                                    label = { Text(L.desktopOpenCode.useModel) },
                                )
                            }
                        }
                    }
                }
                snap.modelsError?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { workspace.openCode.refreshModels() },
                        enabled = !snap.isRefreshingModels,
                    ) { Text(if (snap.isRefreshingModels) L.common.loading else L.desktopCodex.refresh) }
                    OutlinedButton(onClick = workspace.openCode::retryConnections) { Text(L.desktopAttach.retry) }
                }
                snap.cliJob?.let { job ->
                    Text(
                        job.kind.ifBlank { L.opencode.settings.opencodeCli } + if (job.running) " · " + L.common.loading else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    if (job.running) {
                        OutlinedButton(onClick = workspace.openCode::refreshCliJob) { Text(L.desktopCodex.refresh) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopCodexSettingsContent(workspace: WorkspaceController) {
    val codex = workspace.codex
    val snap by codex.state.collectAsState()
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L.common.codex, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                snap.codexState.label + (snap.account?.email?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (snap.sessionReady) {
                Text(L.desktopCodex.approvals, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CodexPolicy.MODES.forEach { mode ->
                        FilterChip(
                            selected = snap.permissionMode == mode,
                            onClick = { codex.setPermissionMode(mode) },
                            label = { Text(mode) },
                        )
                    }
                }
                SettingsSwitchRow(L.desktopCodex.planMode, snap.planMode) { codex.setPlanMode(it) }
                OutlinedButton(onClick = codex::retryConnections) { Text(L.desktopCodex.refresh) }
            } else {
                Text(L.desktopNav.attachToBrowse, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
