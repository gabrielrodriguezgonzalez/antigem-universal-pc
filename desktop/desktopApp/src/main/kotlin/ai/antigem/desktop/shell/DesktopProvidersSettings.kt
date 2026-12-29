@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.antigem.desktop.shell

import ai.antigem.desktop.DesktopDialog
import ai.antigem.data.agent.opencode.OpenCodeAuth
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient
import ai.antigem.data.agent.opencode.OpenCodeCustomModel
import ai.antigem.data.agent.opencode.OpenCodeCustomProvider
import ai.antigem.desktop.render.SystemDesktopUrlOpener
import ai.antigem.desktop.session.DesktopOpenCodeSnapshot
import ai.antigem.i18n.L
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Frequently used sign-in methods, in display order (same as Android's OpenCode Providers page). */
private val QUICK_PROVIDERS get() = listOf(
    Triple("openai", "ChatGPT / OpenAI", L.opencode.providers.chatgptPlusProOrAnApi),
    Triple("github-copilot", L.opencode.providers.githubCopilot, L.opencode.providers.yourCopilotSubscription),
    Triple("claude-agent", L.opencode.providers.claudeSubscription, L.opencode.providers.usesClaudeCodesLogin),
    Triple("xai", "SuperGrok / xAI", L.opencode.providers.grokSubscriptionOrApiKey),
    Triple("opencode", L.opencode.providers.opencodeZen, L.opencode.providers.opencodeConsoleAccount),
    Triple("opencode-go", L.opencode.providers.opencodeGo, L.opencode.providers.opencodesPlanKey),
    Triple("openrouter", "OpenRouter", L.opencode.providers.hundredsOfModelsKey),
    Triple("anthropic", L.opencode.providers.anthropicApi, L.opencode.providers.claudeModelsKey),
)

private const val MAX_ACCOUNT_NAME_LEN = 80
private val CUSTOM_EFFORT_LEVELS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
private val DEFAULT_CUSTOM_EFFORTS = listOf("low", "medium", "high")

private data class ProviderAccountTarget(val integ: OpenCodeAuth.Integration, val id: String, val label: String)

/** Which of a provider's models the custom-provider list shows. */
private enum class ProviderModelFilter {
    ALL, ADDED, IMAGES, REASONING;

    val label: String
        get() = when (this) {
            ALL -> L.opencode.settings.all
            ADDED -> L.common.added
            IMAGES -> L.opencode.settings.images
            REASONING -> L.common.reasoning
        }
}

private fun providerMethodIcon(m: OpenCodeAuth.Method): ImageVector = when {
    m.isKey -> Icons.Outlined.Key
    m.isExternal -> Icons.Outlined.Link
    m.looksLikeDeviceCode -> Icons.Outlined.Devices
    else -> Icons.Outlined.OpenInBrowser
}

private fun providerMethodHint(m: OpenCodeAuth.Method): String = when {
    m.isKey -> L.opencode.providers.pasteTheProvidersApiKeyValue(
        m.envNames.firstOrNull()?.let { L.opencode.providers.orSetValueOnTheServer(it) } ?: ""
    )
    m.isExternal -> L.opencode.providers.usesCredentialsAlreadySetUpOn
    m.looksLikeDeviceCode -> L.opencode.providers.enterAShortCodeOnThe
    else -> L.desktopProviders.signInInBrowser
}

private fun copyText(text: String): Boolean = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    true
}.getOrDefault(false)

private fun effortLevelLabel(level: String): String = when (level) {
    "none" -> L.common.off
    "xhigh" -> L.claude.uiKit.extraHigh
    else -> level.replaceFirstChar { it.uppercase() }
}

/** Loads and mutates OpenCode providers/accounts/custom endpoints through the local bridge, without requiring a chat. */
@Stable
private class DesktopProvidersController(
    private val workspace: WorkspaceController,
    private val scope: CoroutineScope,
) {
    var loading by mutableStateOf(false)
        private set
    var integrations by mutableStateOf<List<OpenCodeAuth.Integration>>(emptyList())
        private set
    var credentials by mutableStateOf<List<OpenCodeAuth.Credential>>(emptyList())
        private set
    var customProviders by mutableStateOf<List<OpenCodeCustomProvider>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var customError by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    private var reloadJob: Job? = null

    fun client(): OpenCodeBridgeClient? = workspace.openCodeClient()

    fun showNotice(message: String) {
        notice = message
    }

    fun clearNotice() {
        notice = null
    }

    fun reload() {
        reloadJob?.cancel()
        reloadJob = scope.launch {
            val c = client()
            if (c == null) {
                loading = false
                error = L.desktopProviders.attachLocalBridge
                return@launch
            }
            loading = true
            val integrationResult = c.integrations()
            val credentialResult = c.credentials()
            val customResult = c.customProviders()
            integrationResult
                .onSuccess { integrations = it; error = null }
                .onFailure { error = it.message ?: L.settings.agents.providerError }
            credentialResult.onSuccess { credentials = it }
            customResult
                .onSuccess { customProviders = it; customError = null }
                .onFailure { customError = it.message ?: L.common.failed }
            loading = false
        }
    }

    fun afterProviderChange(message: String? = null) {
        if (message != null) notice = message
        workspace.openCode.refreshModelsAfterProviderChange()
        reload()
    }
}

/** Settings -> Providers: connected accounts, model toggles, provider sign-in and custom compatible endpoints. */
@Composable
internal fun DesktopProvidersSettingsContent(workspace: WorkspaceController) {
    val scope = rememberCoroutineScope()
    val controller = remember(workspace) { DesktopProvidersController(workspace, scope) }
    val ws by workspace.state.collectAsState()
    val snap by workspace.openCode.state.collectAsState()
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(ws.attached, ws.peer) { controller.reload() }
    LaunchedEffect(controller.notice) {
        val message = controller.notice ?: return@LaunchedEffect
        delay(4_000)
        if (controller.notice == message) controller.clearNotice()
    }

    var signingIn by remember { mutableStateOf<OpenCodeAuth.Integration?>(null) }
    var renaming by remember { mutableStateOf<ProviderAccountTarget?>(null) }
    var disconnecting by remember { mutableStateOf<ProviderAccountTarget?>(null) }
    var busyCredentialId by remember { mutableStateOf<String?>(null) }
    var showAll by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<OpenCodeCustomProvider?>(null) }
    var removing by remember { mutableStateOf<OpenCodeCustomProvider?>(null) }

    controller.notice?.let { message ->
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, Modifier.weight(1f), color = colors.primary, style = MaterialTheme.typography.bodySmall)
                IconButton(onClick = controller::clearNotice) {
                    Icon(Icons.Outlined.Close, L.common.close, modifier = Modifier.size(16.dp))
                }
            }
        }
    }

    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        L.opencode.providers.yourProviders,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        L.opencode.providers.signInWithASubscriptionChatgpt(snap.allModels.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (controller.loading) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = controller::reload) {
                        Icon(Icons.Outlined.Refresh, L.common.refresh)
                    }
                }
            }
            controller.error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
            val connected = controller.integrations.filter { it.connected }
            if (connected.isEmpty() && controller.error == null && !controller.loading) {
                Text(
                    L.opencode.providers.nothingConnectedYetOpencodesFreeModels,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            connected.forEach { integ ->
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        integ.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { signingIn = integ }) { Text(L.opencode.providers.addAccount) }
                }
                val creds = controller.credentials.filter { it.integrationId == integ.id }
                integ.connections.forEach { conn ->
                    val cred = creds.firstOrNull { it.id == conn.id }
                    val active = cred?.active ?: (integ.connections.size == 1)
                    val label = cred?.label?.takeIf { it.isNotBlank() } ?: conn.label
                    val isCred = conn.id.startsWith("cred")
                    val rowBusy = busyCredentialId == conn.id
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            if (active) Icons.Outlined.CheckCircle else Icons.Outlined.Key,
                            contentDescription = null,
                            tint = if (active) colors.primary else colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOfNotNull(
                                    when (cred?.type ?: conn.method) {
                                        "key" -> L.common.apiKey
                                        "oauth" -> L.common.signedIn
                                        else -> cred?.type ?: conn.method
                                    },
                                    if (active && integ.connections.size > 1) L.opencode.providers.inUse else null,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (!active && isCred) {
                            TextButton(
                                enabled = !rowBusy,
                                onClick = {
                                    scope.launch {
                                        val client = controller.client()
                                        if (client == null) {
                                            controller.showNotice(L.desktopProviders.attachLocalBridge)
                                            return@launch
                                        }
                                        busyCredentialId = conn.id
                                        client.activateCredential(conn.id)
                                            .onSuccess { controller.afterProviderChange(L.opencode.providers.nowUsingLabel(label)) }
                                            .onFailure { controller.showNotice(L.opencode.providers.couldNotSwitchMessage(it.message.orEmpty())) }
                                        busyCredentialId = null
                                    }
                                },
                            ) { Text(L.opencode.providers.useThis) }
                        }
                        if (isCred) {
                            IconButton(
                                enabled = !rowBusy,
                                onClick = { renaming = ProviderAccountTarget(integ, conn.id, label) },
                            ) {
                                Icon(Icons.Outlined.Edit, contentDescription = L.common.rename, modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                enabled = !rowBusy,
                                onClick = { disconnecting = ProviderAccountTarget(integ, conn.id, label) },
                            ) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = L.common.disconnect,
                                    tint = colors.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (!snap.sessionReady && ws.attached) {
                Text(
                    L.desktopProviders.modelsHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }

    if (snap.allModels.isNotEmpty()) DesktopProviderModelsCard(workspace, snap)

    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                L.common.connect,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            val byId = controller.integrations.associateBy { it.id }
            val quick = QUICK_PROVIDERS.filter { it.first in byId }
            quick.forEachIndexed { index, (id, title, hint) ->
                val integ = byId.getValue(id)
                if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                ConnectProviderRow(
                    title = title,
                    hint = hint,
                    connected = integ.connected,
                    onClick = { signingIn = integ },
                )
            }
            if (controller.integrations.isNotEmpty()) {
                if (quick.isNotEmpty()) Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { showAll = true },
                    enabled = controller.integrations.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(L.opencode.providers.allValueProviders(controller.integrations.size))
                }
            }
        }
    }

    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                L.opencode.settings.customProviders,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                L.opencode.settings.anyOpenaiCompatibleApiOllamaLm,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            controller.customError?.let {
                Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = controller::reload) { Text(L.common.retry) }
            }
            controller.customProviders.forEach { provider ->
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Outlined.Cloud, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            provider.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val kindLabel = when (provider.kind) {
                            "anthropic" -> "Anthropic"
                            "openai-responses" -> "OpenAI Responses"
                            else -> "OpenAI"
                        }
                        val summary = L.opencode.settings.kindCompatibleCountModels(provider.models.size, kindLabel) +
                            provider.models.count { it.images }.let { if (it > 0) L.opencode.settings.valueWithImages(it) else "" } +
                            (provider.api_key_hint?.let { L.opencode.settings.keyHint(it) }
                                ?: if (provider.has_api_key) L.opencode.settings.keySet else "") +
                            (if (provider.timeout_sec > 0) L.opencode.settings.timeoutSecondsTag(provider.timeout_sec) else "")
                        Text(
                            summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        Text(
                            provider.base_url,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { editing = provider }) {
                        Icon(Icons.Outlined.Edit, contentDescription = L.common.edit)
                    }
                    IconButton(onClick = { removing = provider }) {
                        Icon(Icons.Outlined.Delete, contentDescription = L.common.remove, tint = colors.error)
                    }
                }
            }
            OutlinedButton(onClick = { editing = OpenCodeCustomProvider() }) {
                Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.opencode.settings.addManually)
            }
        }
    }

    val activeClient = controller.client()
    LaunchedEffect(activeClient == null) {
        if (activeClient == null) {
            signingIn = null
            renaming = null
            disconnecting = null
            removing = null
        }
    }
    if (showAll) {
        AllProvidersDialog(
            list = controller.integrations.filter { it.signInMethods.isNotEmpty() },
            onDismiss = { showAll = false },
            onPick = {
                showAll = false
                signingIn = it
            },
        )
    }
    if (activeClient != null) {
        signingIn?.let { integ ->
            ProviderSignInDialog(
                workspace = workspace,
                client = activeClient,
                integ = integ,
                onDismiss = { signingIn = null },
                onConnected = { name ->
                    signingIn = null
                    controller.afterProviderChange(L.settings.agents.connected(name))
                },
            )
        }
        renaming?.let { target ->
            RenameProviderAccountDialog(
                client = activeClient,
                target = target,
                onDismiss = { renaming = null },
                onRenamed = { label ->
                    renaming = null
                    controller.showNotice(L.opencode.providers.renamedToLabel(label))
                    controller.reload()
                },
            )
        }
        disconnecting?.let { target ->
            DisconnectProviderAccountDialog(
                client = activeClient,
                target = target,
                onDismiss = { disconnecting = null },
                onDisconnected = {
                    disconnecting = null
                    controller.afterProviderChange()
                },
            )
        }
        removing?.let { provider ->
            RemoveCustomProviderDialog(
                client = activeClient,
                provider = provider,
                onDismiss = { removing = null },
                onRemoved = { name ->
                    removing = null
                    controller.afterProviderChange(L.opencode.settings.nameRemoved(name))
                },
            )
        }
    }
    editing?.let { provider ->
        CustomProviderDialog(
            workspace = workspace,
            initial = provider,
            onDismiss = { editing = null },
            onSaved = { savedName ->
                editing = null
                controller.afterProviderChange(L.settings.agents.saved(savedName))
            },
        )
    }
}

@Composable
private fun ConnectProviderRow(
    title: String,
    hint: String,
    connected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Outlined.Key, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            Text(
                if (connected) hint + " · " + L.opencode.providers.connectedTapToAddAnother else hint,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun DesktopProviderModelsCard(workspace: WorkspaceController, snap: DesktopOpenCodeSnapshot) {
    val colors = MaterialTheme.colorScheme
    val groups = snap.allModels
        .groupBy { it.id.substringBefore('/') }
        .toList()
        .sortedBy { (_, models) -> models.first().baseName.ifBlank { models.first().id }.lowercase() }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                L.common.models,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                L.opencode.providers.turnProvidersOrSingleModelsOff,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            groups.forEach { (providerId, models) ->
                val providerOn = providerId !in snap.hiddenProviders
                val onCount = models.count { it.id !in snap.hiddenModels }
                val open = expanded[providerId] == true
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { expanded[providerId] = !open }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (open) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            models.first().baseName.ifBlank { providerId },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (providerOn) L.opencode.providers.oncountOfModelscountModelsOn(onCount, models.size)
                            else L.opencode.providers.offModelscountModels(models.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = providerOn,
                        onCheckedChange = { workspace.openCode.setProviderEnabled(providerId, it) },
                    )
                }
                if (open) {
                    var query by remember(providerId) { mutableStateOf("") }
                    Column(Modifier.padding(start = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { workspace.openCode.setProviderModelsEnabled(providerId, true) },
                                enabled = providerOn,
                            ) { Text(L.opencode.providers.allOn) }
                            TextButton(
                                onClick = { workspace.openCode.setProviderModelsEnabled(providerId, false) },
                                enabled = providerOn,
                            ) { Text(L.opencode.providers.allOff) }
                        }
                        if (models.size > 12) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                                placeholder = { Text(L.opencode.providers.searchModelscountModels(models.size)) },
                                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            )
                        }
                        val visible = models.filter {
                            query.isBlank() || it.displayName.contains(query, true) || it.id.contains(query, true)
                        }
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                        ) {
                            visible.forEach { model ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            model.displayName,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (providerOn) colors.onSurface else colors.onSurface.copy(alpha = 0.45f),
                                        )
                                        Text(
                                            model.id.substringAfter('/'),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Switch(
                                        checked = model.id !in snap.hiddenModels,
                                        onCheckedChange = { workspace.openCode.setModelEnabled(model.id, it) },
                                        enabled = providerOn,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AllProvidersDialog(
    list: List<OpenCodeAuth.Integration>,
    onDismiss: () -> Unit,
    onPick: (OpenCodeAuth.Integration) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val shown = list.filter { query.isBlank() || it.name.contains(query, true) || it.id.contains(query, true) }
    DesktopDialog {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 580.dp).fillMaxWidth(0.92f).fillMaxHeight(0.84f),
            shape = RoundedCornerShape(20.dp),
            color = colors.surface,
        ) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        L.opencode.providers.connectAProvider,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, L.common.close) }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                    placeholder = { Text(L.opencode.providers.searchListcountProviders(list.size)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(shown, key = { it.id }) { integ ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { onPick(integ) }
                                .padding(horizontal = 8.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(integ.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    integ.signInMethods.joinToString(" · ") { m ->
                                        when {
                                            m.isKey -> "key"
                                            m.isExternal -> L.opencode.providers.serverLogin
                                            else -> L.opencode.providers.signIn
                                        }
                                    }.split(" · ").distinct().joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            if (integ.connected) {
                                Text(
                                    L.opencode.providers.connected,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ProviderSignInDialog(
    workspace: WorkspaceController,
    client: OpenCodeBridgeClient,
    integ: OpenCodeAuth.Integration,
    onDismiss: () -> Unit,
    onConnected: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val methods = integ.signInMethods.sortedBy { m ->
        when {
            m.isOAuth && m.looksLikeDeviceCode -> 0
            m.isOAuth -> 0
            m.isExternal -> 1
            else -> 3
        }
    }
    var method by remember(integ.id) { mutableStateOf(methods.singleOrNull()) }
    val answers = remember(integ.id) { mutableStateMapOf<String, String>() }
    var key by remember(integ.id) { mutableStateOf("") }
    var accountName by remember(integ.id) { mutableStateOf("") }
    var busy by remember(integ.id) { mutableStateOf(false) }
    var attempt by remember(integ.id) { mutableStateOf<OpenCodeAuth.Attempt?>(null) }
    var failed by remember(integ.id) { mutableStateOf<String?>(null) }
    var pasted by remember(integ.id) { mutableStateOf("") }
    var now by remember(integ.id) { mutableStateOf(System.currentTimeMillis()) }

    fun finish() {
        attempt = null
        onConnected(integ.name)
    }

    DisposableEffect(integ.id) {
        onDispose {
            attempt?.let { a -> workspace.cancelOpenCodeSignIn(integ.id, a.id) }
        }
    }

    LaunchedEffect(attempt?.id) {
        val a = attempt ?: return@LaunchedEffect
        while (attempt?.id == a.id) {
            delay(2_000)
            now = System.currentTimeMillis()
            when (val status = client.oauthStatus(integ.id, a.id).getOrNull()) {
                is OpenCodeAuth.AttemptStatus.Complete -> {
                    finish()
                    return@LaunchedEffect
                }
                is OpenCodeAuth.AttemptStatus.Failed -> {
                    failed = status.message
                    attempt = null
                    return@LaunchedEffect
                }
                else -> Unit
            }
            if (attempt?.id != a.id) return@LaunchedEffect
            if (a.expiresAt != null && now > a.expiresAt) {
                failed = L.opencode.providers.theSignInExpiredStartIt
                attempt = null
                return@LaunchedEffect
            }
        }
    }

    DesktopDialog {
    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.widthIn(max = 560.dp).fillMaxWidth(0.92f),
            shape = RoundedCornerShape(18.dp),
            color = colors.surface,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(integ.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            if (integ.connected) L.opencode.providers.addAnotherAccount else L.opencode.providers.connectYourAccount,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary,
                        )
                    }
                    IconButton(onClick = onDismiss, enabled = !busy) {
                        Icon(Icons.Outlined.Close, L.common.close)
                    }
                }

                val m = method
                when {
                    // ---- pick a method
                    m == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (methods.isEmpty()) {
                            Text(L.opencode.providers.thisProviderHasNoWayTo, style = MaterialTheme.typography.bodyMedium)
                        }
                        methods.forEach { opt ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = colors.surfaceContainer,
                                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(role = Role.Button) {
                                        method = opt
                                        failed = null
                                    },
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(providerMethodIcon(opt), null, tint = colors.primary, modifier = Modifier.size(20.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            OpenCodeAuth.methodTitle(opt),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            providerMethodHint(opt),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ---- an attempt is running
                    attempt != null -> {
                        val a = attempt!!
                        val code = a.userCode
                        Text(
                            OpenCodeAuth.methodTitle(m),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        accountName.trim().takeIf { it.isNotEmpty() }?.let {
                            Text(
                                L.settings.agents.authName(it),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary,
                            )
                        }
                        if (code != null) {
                            Text(
                                L.opencode.providers.enterThisCodeOnTheSign,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = colors.primary.copy(alpha = 0.10f),
                                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        code,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        letterSpacing = 2.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = { copyText(code) }) {
                                        Icon(Icons.Outlined.ContentCopy, L.opencode.providers.copyCode, tint = colors.primary)
                                    }
                                }
                            }
                        } else if (a.instructions.isNotBlank()) {
                            Text(
                                a.instructions,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Button(
                            onClick = {
                                if (code != null) copyText(code)
                                if (a.url.isNotBlank() && !SystemDesktopUrlOpener.open(a.url)) {
                                    failed = L.opencode.providers.noBrowserToOpenThePage
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                        ) {
                            Text(
                                if (code != null) L.opencode.providers.copyCodeOpenSignInPage
                                else L.opencode.providers.openSignInPage
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            val left = a.expiresAt?.let { ((it - now) / 1000).coerceAtLeast(0) }
                            Text(
                                L.opencode.providers.waitingForYouToFinishSigning(
                                    left?.let {
                                        L.opencode.providers.timeLeft("${it / 60}:${String.format("%02d", it % 60)}")
                                    } ?: ""
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (a.mode == "code" || a.paste) {
                            OutlinedTextField(
                                value = pasted,
                                onValueChange = { pasted = it },
                                label = { Text(L.opencode.providers.codeFromTheProvider) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedButton(
                                enabled = pasted.isNotBlank() && !busy,
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        client.completeOAuth(integ.id, a.id, pasted.trim())
                                            .onFailure { failed = it.message }
                                        busy = false
                                    }
                                },
                            ) { Text(L.opencode.providers.submitCode) }
                        }
                        failed?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    workspace.cancelOpenCodeSignIn(integ.id, a.id)
                                    attempt = null
                                    failed = null
                                },
                            ) { Text(L.common.cancel) }
                            if (methods.size > 1) {
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        workspace.cancelOpenCodeSignIn(integ.id, a.id)
                                        attempt = null
                                        failed = null
                                        method = null
                                    },
                                ) { Text(L.opencode.providers.otherWays) }
                            }
                        }
                    }

                    // ---- the chosen method: its form, then the action
                    else -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(providerMethodIcon(m), null, tint = colors.primary, modifier = Modifier.size(18.dp))
                            Text(
                                OpenCodeAuth.methodTitle(m),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            if (methods.size > 1) {
                                TextButton(onClick = {
                                    method = null
                                    failed = null
                                }) { Text(L.opencode.providers.otherWays) }
                            }
                        }
                        Text(
                            providerMethodHint(m),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        ProviderAuthForm(m.form, answers)
                        if (m.isKey) {
                            OutlinedTextField(
                                value = key,
                                onValueChange = { key = it },
                                label = { Text(L.common.apiKey) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                if (integ.connections.any { it.method == "key" }) {
                                    L.opencode.providers.savedByOpencodeOnTheServer(integ.name)
                                } else {
                                    L.opencode.providers.savedByOpencodeOnTheServer2
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        OutlinedTextField(
                            value = accountName,
                            onValueChange = { accountName = it.replace('\n', ' ').take(MAX_ACCOUNT_NAME_LEN) },
                            label = { Text(L.opencode.providers.accountNameOptional) },
                            placeholder = { Text(L.opencode.providers.accountNamePlaceholder) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            L.opencode.providers.accountNameHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        failed?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
                        val missing = OpenCodeAuth.missing(m.form, answers)
                        Button(
                            enabled = !busy && missing == null && (!m.isKey || key.isNotBlank()),
                            onClick = {
                                busy = true
                                failed = null
                                scope.launch {
                                    val answer = OpenCodeAuth.answer(m.form, answers)
                                    val label = accountName.trim().takeIf { it.isNotEmpty() }
                                    when {
                                        m.isKey -> client.connectKey(integ.id, key.trim(), answer, label)
                                            .onSuccess { finish() }
                                            .onFailure { failed = it.message }
                                        m.isExternal -> client.connectExternal(integ.id, m.id.orEmpty(), answer, label)
                                            .onSuccess { finish() }
                                            .onFailure { failed = it.message }
                                        else -> client.startOAuth(integ.id, m.id.orEmpty(), answer, label)
                                            .onSuccess { a ->
                                                attempt = a
                                                now = System.currentTimeMillis()
                                                a.userCode?.let { copyText(it) }
                                                if (a.url.isNotBlank() && a.userCode == null) {
                                                    if (!SystemDesktopUrlOpener.open(a.url)) {
                                                        failed = L.opencode.providers.noBrowserToOpenThePage
                                                    }
                                                }
                                            }
                                            .onFailure { failed = it.message }
                                    }
                                    busy = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                        ) {
                            Text(
                                when {
                                    m.isKey -> L.common.connect
                                    m.isExternal -> L.opencode.providers.useTheServersLogin
                                    else -> L.opencode.providers.startSignIn
                                }
                            )
                        }
                        if (missing != null) {
                            Text(
                                L.opencode.providers.fillInMissing(missing),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ProviderAuthForm(form: List<OpenCodeAuth.Field>, answers: MutableMap<String, String>) {
    val visible = OpenCodeAuth.visibleFields(form, answers)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        visible.forEach { field ->
            val value = answers[field.key] ?: field.default.orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    field.title + if (field.required) "" else " (${L.common.optional})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                field.description?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    field.options.isNotEmpty() -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            field.options.forEach { (optionValue, label, _) ->
                                FilterChip(
                                    selected = value == optionValue,
                                    onClick = { answers[field.key] = optionValue },
                                    label = { Text(label) },
                                )
                            }
                        }
                        if (field.custom) {
                            OutlinedTextField(
                                value = value,
                                onValueChange = { answers[field.key] = it },
                                placeholder = { field.placeholder?.let { Text(it) } },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    field.type == "boolean" -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = value == "true",
                                onClick = { answers[field.key] = "true" },
                                label = { Text(L.opencode.providers.yes) },
                            )
                            FilterChip(
                                selected = value == "false",
                                onClick = { answers[field.key] = "false" },
                                label = { Text(L.opencode.providers.no) },
                            )
                        }
                    }
                    else -> {
                        OutlinedTextField(
                            value = value,
                            onValueChange = { answers[field.key] = it },
                            placeholder = { field.placeholder?.let { Text(it) } },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameProviderAccountDialog(
    client: OpenCodeBridgeClient,
    target: ProviderAccountTarget,
    onDismiss: () -> Unit,
    onRenamed: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember(target.id) { mutableStateOf(target.label) }
    var saving by remember(target.id) { mutableStateOf(false) }
    var error by remember(target.id) { mutableStateOf<String?>(null) }
    val trimmed = text.trim()
    val canSave = !saving && trimmed.isNotEmpty() && trimmed != target.label

    fun submit() {
        if (!canSave) return
        saving = true
        error = null
        scope.launch {
            client.renameCredential(target.id, trimmed)
                .onSuccess { onRenamed(trimmed) }
                .onFailure {
                    error = L.opencode.providers.couldNotRenameMessage(it.message.orEmpty())
                    saving = false
                }
        }
    }

    DesktopDialog {
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(L.opencode.providers.renameAccount, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    target.integ.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.replace('\n', ' ').take(MAX_ACCOUNT_NAME_LEN); error = null },
                    label = { Text(L.opencode.providers.accountName) },
                    placeholder = { Text(L.opencode.providers.accountNamePlaceholder) },
                    singleLine = true,
                    enabled = !saving,
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = { submit() }) {
                Text(if (saving) L.common.saving else L.common.save)
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text(L.common.cancel) }
        },
    )
    }
}

@Composable
private fun DisconnectProviderAccountDialog(
    client: OpenCodeBridgeClient,
    target: ProviderAccountTarget,
    onDismiss: () -> Unit,
    onDisconnected: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(target.id) { mutableStateOf(false) }
    var error by remember(target.id) { mutableStateOf<String?>(null) }

    DesktopDialog {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(L.opencode.providers.disconnectAccountTitle(target.label), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L.opencode.providers.disconnectAccountBody(target.integ.name), style = MaterialTheme.typography.bodyMedium)
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        client.removeCredential(target.id)
                            .onSuccess { onDisconnected() }
                            .onFailure {
                                error = L.opencode.providers.couldNotDisconnectMessage(it.message.orEmpty())
                                busy = false
                            }
                    }
                },
            ) { Text(L.common.disconnect, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(L.common.cancel) }
        },
    )
    }
}

@Composable
private fun RemoveCustomProviderDialog(
    client: OpenCodeBridgeClient,
    provider: OpenCodeCustomProvider,
    onDismiss: () -> Unit,
    onRemoved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(provider.id) { mutableStateOf(false) }
    var error by remember(provider.id) { mutableStateOf<String?>(null) }
    DesktopDialog {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(L.settings.agents.remove(provider.name), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(provider.base_url, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        client.deleteCustomProvider(provider.id)
                            .onSuccess { onRemoved(provider.name) }
                            .onFailure {
                                error = L.opencode.settings.couldNotRemoveMessage(it.message.orEmpty())
                                busy = false
                            }
                    }
                },
            ) { Text(L.common.remove, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(L.common.cancel) }
        },
    )
    }
}

@Composable
private fun CustomProviderDialog(
    workspace: WorkspaceController,
    initial: OpenCodeCustomProvider,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val key = initial.id
    val isNew = initial.id.isBlank()
    var name by remember(key) { mutableStateOf(initial.name) }
    var kind by remember(key) { mutableStateOf(initial.kind.ifBlank { "openai" }) }
    var baseUrl by remember(key) { mutableStateOf(initial.base_url) }
    var apiKey by remember(key) { mutableStateOf("") }
    var timeoutText by remember(key) { mutableStateOf(if (initial.timeout_sec > 0) initial.timeout_sec.toString() else "") }
    val models = remember(key) {
        mutableStateMapOf<String, OpenCodeCustomModel>().apply {
            initial.models.forEach { put(it.id, it) }
        }
    }
    var fetched by remember(key) { mutableStateOf<List<OpenCodeCustomModel>>(emptyList()) }
    var newModel by remember(key) { mutableStateOf("") }
    var query by remember(key) { mutableStateOf("") }
    var filter by remember(key) { mutableStateOf(ProviderModelFilter.ALL) }
    var fetching by remember(key) { mutableStateOf(false) }
    var saving by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var confirmClose by remember(key) { mutableStateOf(false) }

    val rows by remember(key) {
        derivedStateOf {
            val fetchedIds = fetched.mapTo(HashSet()) { it.id }
            fetched + models.values.filter { it.id !in fetchedIds }.sortedBy { it.id.lowercase() }
        }
    }
    val shown by remember(key) {
        derivedStateOf {
            val q = query.trim()
            rows.filter { model ->
                val current = models[model.id] ?: model
                (q.isEmpty() || model.id.contains(q, true) || model.name?.contains(q, true) == true) &&
                    when (filter) {
                        ProviderModelFilter.ALL -> true
                        ProviderModelFilter.ADDED -> models.containsKey(model.id)
                        ProviderModelFilter.IMAGES -> current.images
                        ProviderModelFilter.REASONING -> current.reasoning
                    }
            }
        }
    }
    val inputs = listOf(name, kind, baseUrl, apiKey, timeoutText, models.toMap(), newModel)
    val baseline = remember(key) { inputs }
    val dirty = inputs != baseline

    fun tryClose() {
        if (saving) return
        if (dirty) confirmClose = true else onDismiss()
    }

    fun fetch() {
        fetching = true
        error = null
        scope.launch {
            val client = workspace.openCodeClient()
            if (client == null) {
                error = L.desktopProviders.attachLocalBridge
                fetching = false
                return@launch
            }
            client.fetchModels(kind, baseUrl.trim(), apiKey.trim(), initial.id)
                .onSuccess { list ->
                    val unique = list.distinctBy { it.id }
                    fetched = unique
                    when {
                        unique.isEmpty() -> error = L.opencode.settings.theEndpointListedNoModels
                        models.isEmpty() -> unique.forEach { models[it.id] = it }
                        else -> unique.forEach { f ->
                            models[f.id]?.let { o ->
                                models[f.id] = o.copy(
                                    images = o.images || f.images,
                                    reasoning = o.reasoning || f.reasoning,
                                    efforts = o.efforts.ifEmpty { f.efforts },
                                    context_length = o.context_length?.takeIf { it > 0 } ?: f.context_length,
                                    max_output_tokens = o.max_output_tokens?.takeIf { it > 0 } ?: f.max_output_tokens,
                                    detected = f.detected ?: o.detected,
                                )
                            }
                        }
                    }
                }
                .onFailure { error = it.message }
            fetching = false
        }
    }

    fun save() {
        val rawTimeout = timeoutText.trim()
        val parsedTimeout = rawTimeout.toIntOrNull()
        val timeoutSec = when {
            rawTimeout.isEmpty() || parsedTimeout == 0 -> 0
            parsedTimeout == initial.timeout_sec -> initial.timeout_sec
            parsedTimeout == null || parsedTimeout < 10 -> {
                error = L.agents.timeout.minSecondsError
                return
            }
            else -> parsedTimeout.coerceAtMost(86_400)
        }
        saving = true
        error = null
        scope.launch {
            val client = workspace.openCodeClient()
            if (client == null) {
                error = L.desktopProviders.attachLocalBridge
                saving = false
                return@launch
            }
            client.saveCustomProvider(
                initial.copy(
                    name = name.trim(),
                    kind = kind,
                    base_url = baseUrl.trim(),
                    api_key = apiKey.trim().ifBlank { null },
                    timeout_sec = timeoutSec,
                    models = models.values.sortedBy { it.id.lowercase() },
                )
            ).onSuccess { onSaved(it.name) }
                .onFailure { error = it.message ?: L.common.failed }
            saving = false
        }
    }

    DesktopDialog {
    Dialog(
        onDismissRequest = { tryClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.widthIn(max = 780.dp).fillMaxWidth(0.94f).fillMaxHeight(0.92f),
            shape = RoundedCornerShape(18.dp),
            color = colors.surface,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { tryClose() }) { Icon(Icons.Outlined.Close, L.common.close) }
                    Text(
                        if (isNew) L.opencode.settings.addACustomProvider else L.opencode.settings.editName(initial.name),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { save() },
                        enabled = !saving && name.isNotBlank() && baseUrl.isNotBlank() && models.isNotEmpty(),
                    ) { Text(if (saving) L.common.saving else L.common.save) }
                }
                error?.let {
                    Text(
                        it,
                        color = colors.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                    )
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                ) {
                    item(key = "fields") {
                        Column {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                label = { Text(L.common.name) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = kind == "openai",
                                    onClick = { kind = "openai" },
                                    label = { Text(L.settings.agents.compatible) },
                                )
                                FilterChip(
                                    selected = kind == "openai-responses",
                                    onClick = { kind = "openai-responses" },
                                    label = { Text("OpenAI Responses") },
                                )
                                FilterChip(
                                    selected = kind == "anthropic",
                                    onClick = { kind = "anthropic" },
                                    label = { Text(L.opencode.settings.anthropic) },
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            OutlinedTextField(
                                value = baseUrl,
                                onValueChange = { baseUrl = it },
                                label = { Text(L.opencode.settings.baseUrl) },
                                placeholder = {
                                    Text(if (kind == "anthropic") "https://api.example.com/v1" else "http://localhost:11434/v1")
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                label = {
                                    Text(
                                        if (!isNew && initial.has_api_key) {
                                            L.opencode.settings.apiKeyBlankKeepsValue(
                                                initial.api_key_hint ?: L.opencode.settings.theSavedOne
                                            )
                                        } else {
                                            L.opencode.settings.apiKeyOptionalForLocalServers
                                        }
                                    )
                                },
                                visualTransformation = PasswordVisualTransformation(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = timeoutText,
                                onValueChange = { timeoutText = it.filter(Char::isDigit).take(5) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text(L.opencode.settings.requestTimeoutSecondsOptional) },
                                placeholder = { Text(L.common.default) },
                            )
                        }
                    }
                    item(key = "models-header") {
                        Column(Modifier.padding(top = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    L.common.models,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (fetching) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                TextButton(
                                    onClick = { fetch() },
                                    enabled = baseUrl.isNotBlank() && !fetching,
                                ) {
                                    Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (fetching) L.opencode.settings.fetching else L.opencode.settings.fetchFromEndpoint)
                                }
                            }
                            Text(
                                L.opencode.settings.tickTheModelsToAddFor,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 6.dp),
                            ) {
                                OutlinedTextField(
                                    value = newModel,
                                    onValueChange = { newModel = it },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    placeholder = { Text(L.opencode.settings.addAModelIdByHand) },
                                )
                                IconButton(onClick = {
                                    val id = newModel.trim()
                                    if (id.isNotBlank() && !models.containsKey(id)) models[id] = OpenCodeCustomModel(id)
                                    newModel = ""
                                }) { Icon(Icons.Outlined.Add, L.opencode.settings.addModel) }
                            }
                        }
                    }
                    if (rows.isNotEmpty()) item(key = "model-tools") {
                        Column(Modifier.padding(top = 8.dp)) {
                            if (rows.size > 8) {
                                OutlinedTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    singleLine = true,
                                    leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                                    placeholder = { Text(L.opencode.settings.searchRowscountModels(rows.size)) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ProviderModelFilter.entries.forEach { option ->
                                    val count = when (option) {
                                        ProviderModelFilter.ALL -> rows.size
                                        ProviderModelFilter.ADDED -> models.size
                                        ProviderModelFilter.IMAGES -> rows.count { (models[it.id] ?: it).images }
                                        ProviderModelFilter.REASONING -> rows.count { (models[it.id] ?: it).reasoning }
                                    }
                                    FilterChip(
                                        selected = filter == option,
                                        onClick = { filter = option },
                                        label = { Text("${option.label} · $count") },
                                    )
                                }
                            }
                            val allShownAdded = shown.isNotEmpty() && shown.all { models.containsKey(it.id) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    L.opencode.settings.countAdded(models.size) +
                                        if (shown.size != rows.size) L.opencode.settings.countShown(shown.size) else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    enabled = shown.isNotEmpty(),
                                    onClick = {
                                        if (allShownAdded) {
                                            shown.forEach { models.remove(it.id) }
                                        } else {
                                            shown.forEach { if (!models.containsKey(it.id)) models[it.id] = it }
                                        }
                                    },
                                ) { Text(if (allShownAdded) L.opencode.settings.selectNone else L.common.selectAll) }
                            }
                        }
                    }
                    items(shown, key = { it.id }) { model ->
                        ProviderCustomModelRow(
                            model = model,
                            added = models[model.id],
                            onToggle = {
                                if (models.containsKey(model.id)) models.remove(model.id) else models[model.id] = model
                            },
                            onChange = { models[it.id] = it },
                        )
                    }
                    if (rows.isNotEmpty() && shown.isEmpty()) item(key = "none") {
                        Text(
                            L.opencode.settings.noModelsMatch,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
    }

    if (confirmClose) {
    DesktopDialog {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text(L.settings.agents.unsaved, fontWeight = FontWeight.Bold) },
            text = { Text(L.settings.agents.discardProvider) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClose = false
                    onDismiss()
                }) { Text(L.settings.serversSettings.discardChanges, color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClose = false }) { Text(L.common.cancel) }
            },
        )
    }
    }
}

@Composable
private fun ProviderCustomModelRow(
    model: OpenCodeCustomModel,
    added: OpenCodeCustomModel?,
    onToggle: () -> Unit,
    onChange: (OpenCodeCustomModel) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val current = added ?: model
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .padding(vertical = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = added != null, onCheckedChange = { onToggle() })
            Column(Modifier.weight(1f)) {
                val title = model.name?.takeIf { it.isNotBlank() && it != model.id }
                Text(
                    title ?: model.id,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val facts = listOfNotNull(
                    model.id.takeIf { title != null },
                    current.context_length?.takeIf { it > 0 }?.let { "${it / 1000}K" },
                    if (added == null) L.opencode.settings.images.takeIf { current.images } else null,
                    if (added == null) (current.efforts.takeIf { it.isNotEmpty() }?.joinToString(", ")
                        ?: L.common.reasoning.takeIf { current.reasoning }) else null,
                    if (added == null) L.opencode.settings.noTools.takeIf { current.no_tools } else null,
                )
                if (facts.isNotEmpty()) {
                    Text(
                        facts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (added != null) {
            ModelCapabilityChips(added, onChange, Modifier.padding(start = 48.dp, bottom = 6.dp))
        }
    }
}

@Composable
private fun ModelCapabilityChips(
    model: OpenCodeCustomModel,
    onChange: (OpenCodeCustomModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CapabilityChip(L.opencode.settings.images, Icons.Outlined.Image, model.images) {
                onChange(model.copy(images = it))
            }
            CapabilityChip(L.common.reasoning, Icons.Outlined.Psychology, model.reasoning) { on ->
                onChange(
                    model.copy(
                        reasoning = on,
                        efforts = when {
                            !on -> emptyList()
                            model.efforts.isNotEmpty() -> model.efforts
                            else -> DEFAULT_CUSTOM_EFFORTS
                        },
                    )
                )
            }
            CapabilityChip(L.opencode.settings.tools, Icons.Outlined.Build, !model.no_tools) {
                onChange(model.copy(no_tools = !it))
            }
            model.detected?.takeIf { it.isNotBlank() }?.let { detected ->
                Text(
                    L.opencode.settings.autoValue(detected),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
        if (model.reasoning || model.efforts.isNotEmpty()) {
            val active = model.efforts.toSet()
            Text(
                L.dsh.providers.reasoningEfforts,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CUSTOM_EFFORT_LEVELS.forEach { level ->
                    val on = level in active
                    FilterChip(
                        selected = on,
                        onClick = {
                            val next = if (on) active - level else active + level
                            onChange(model.copy(efforts = CUSTOM_EFFORT_LEVELS.filter { it in next }))
                        },
                        label = { Text(effortLevelLabel(level), fontSize = 11.sp) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CapabilityChip(label: String, icon: ImageVector, on: Boolean, onToggle: (Boolean) -> Unit) {
    FilterChip(
        selected = on,
        onClick = { onToggle(!on) },
        label = { Text(label, fontSize = 11.5.sp) },
        leadingIcon = { Icon(icon, null, Modifier.size(14.dp)) },
    )
}
