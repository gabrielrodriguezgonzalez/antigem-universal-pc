@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
// Desktop Settings → Rea, ingeniería inversa: portable Windows REA toolchain (bridge /api/rea/*).
// Uses the same authenticated local bridge transport as DesktopPluginsSettings and follows the shared
// Settings design rules (grouped cards, plain 24 dp outline icons, title-only navigation links).
package ai.antigem.desktop.shell

import ai.antigem.data.agent.opencode.OpenCodeBridgeTransport
import ai.antigem.i18n.L
import ai.antigem.ui.components.OpenCodeAccent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.awt.Component
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private val REA_COMPONENTS = listOf(
    "java", "node", "rea", "jadx", "apktool", "launcher",
    "native", "adb", "hermes", "debug", "firmware",
)
private val REA_LABELS = mapOf(
    "java" to "Java 21 (headless)",
    "node" to "Node.js",
    "rea" to "rea-agents",
    "jadx" to "jadx-headless-mcp",
    "apktool" to "apktool",
    "launcher" to "rea-mcp launcher",
    "native" to "rizin (native code)",
    "adb" to "adb / fastboot",
    "hermes" to "hermes-dec",
    "debug" to "gdb",
    "firmware" to "binwalk",
)
private val REA_EXTERNAL_COMPONENTS = setOf("hermes", "debug", "firmware")

private class ReaClient(transport: OpenCodeBridgeTransport) {
    private val http = transport.httpClient.newBuilder().readTimeout(2, TimeUnit.MINUTES).build()
    private val base = transport.baseHttpUrl().trimEnd('/') + "/api/rea/"

    suspend fun request(method: String, path: String, body: String? = null): JSONObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(base + path)
        val payload = body ?: if (method == "POST" || method == "PUT") "" else null
        if (payload != null) builder.method(method, payload.toRequestBody("application/json".toMediaType()))
        else builder.method(method, null)
        http.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            if (!response.isSuccessful || json.optBoolean("success", true) == false) {
                throw IllegalStateException(json.optString("error").ifBlank { L.settings.extensions.transport(response.code) })
            }
            json
        }
    }
}

@Composable
internal fun DesktopReaSettingsContent(
    workspace: WorkspaceController,
    parent: Component?,
    onOpenPlugins: () -> Unit,
) {
    val transport by remember(workspace) { derivedStateOf { workspace.pluginsTransport() } }
    val client = remember(transport) { transport?.let { ReaClient(it) } }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var doctor by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun loadStatus() {
        val c = client ?: return
        try {
            val json = c.request("GET", "status")
            status = json
            error = json.optString("error").ifBlank { null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = e.message
        }
    }

    LaunchedEffect(client) {
        loadStatus()
        while (isActive) {
            delay(1500)
            if (status?.optBoolean("installing") == true) loadStatus()
        }
    }

    fun action(method: String, path: String, body: String? = null) {
        val c = client ?: return
        scope.launch {
            busy = true
            error = null
            try {
                val response = c.request(method, path, body)
                if (path == "doctor") doctor = response.optString("output").ifBlank { null }
                else doctor = null
                if (response.has("error") && response.optString("error").isNotBlank()) {
                    error = response.optString("error")
                }
                loadStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message
            } finally {
                busy = false
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    val installed = status?.optJSONObject("components")
    val versions = status?.optJSONObject("versions")
    val progress = status?.optJSONObject("progress")
    val installing = status?.optBoolean("installing") == true
    val ready = status?.optBoolean("installed") == true
    val mcpRegistered = status?.optBoolean("mcp_registered") == true
    val groups = status?.optJSONObject("groups")?.optJSONArray("groups")

    // DesktopSettingsPane already provides the outer verticalScroll; nesting another one
    // here would measure an unbounded scrollable and crash with infinite height constraints.
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(L.desktopRea.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text(L.desktopRea.intro, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (client == null) {
                    Text(L.desktopRea.bridgeOffline, style = MaterialTheme.typography.bodySmall, color = colors.error)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = { action("POST", "install", """{"preset":"android"}""") },
                            enabled = !installing && !busy,
                            modifier = Modifier.testTag("rea-install-android"),
                        ) { Text(L.desktopRea.installAndroid) }
                        OutlinedButton(
                            onClick = { action("POST", "install", """{"preset":"all"}""") },
                            enabled = !installing && !busy,
                        ) { Text(L.desktopRea.installAll) }
                    }
                    if (installing) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        val stage = progress?.optString("stage").orEmpty()
                        if (stage.isNotBlank()) {
                            Text(L.desktopRea.progress(stage), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    } else {
                        val label = when {
                            ready -> L.desktopRea.ready
                            installed != null && installed.length() > 0 -> L.desktopRea.partial
                            else -> L.desktopRea.notInstalled
                        }
                        Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    }
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
                }
            }
        }

        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L.desktopRea.install, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                REA_COMPONENTS.forEach { key ->
                    val isInstalled = installed?.optBoolean(key) == true
                    val version = versions?.optString(key).orEmpty()
                    val external = key in REA_EXTERNAL_COMPONENTS
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 42.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            if (isInstalled) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = if (isInstalled) OpenCodeAccent else colors.onSurfaceVariant,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(REA_LABELS[key] ?: key, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
                            if (version.isNotBlank() && !external) {
                                Text(version, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
                            }
                        }
                        if (!isInstalled && !external && client != null) {
                            TextButton(
                                onClick = { action("POST", "install", """{"components":["$key"]}""") },
                                enabled = !installing && !busy,
                            ) { Text(L.desktopRea.install) }
                        }
                    }
                }
                Text(L.desktopRea.externalNotice, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }

        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L.desktopRea.groups, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                val count = groups?.length() ?: 0
                if (count > 0) Text(L.desktopRea.toolsCount(count), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text(L.desktopRea.lazyMode, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                SettingsLinkRow(
                    icon = Icons.Outlined.Tune,
                    title = L.settings.rea.editToolGroups,
                    tag = "settings-rea-groups",
                    onClick = onOpenPlugins,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { action("POST", "doctor") },
                        enabled = !busy && ready,
                        modifier = Modifier.testTag("rea-doctor"),
                    ) { Text(L.desktopRea.doctor) }
                    OutlinedButton(
                        onClick = { action("POST", "install", """{"components":["launcher"]}""") },
                        enabled = !busy && !installing && ready,
                    ) { Text(L.desktopRea.refresh) }
                }
                doctor?.let {
                    Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                        )
                    }
                }
            }
        }

        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (mcpRegistered) L.desktopRea.mcpEnabled else L.desktopRea.mcpDisabled,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = { action("POST", "mcp") },
                        enabled = !busy && ready,
                        modifier = Modifier.testTag("rea-mcp-register"),
                    ) { Text(if (mcpRegistered) L.desktopRea.refresh else L.desktopRea.addMcp) }
                    if (mcpRegistered) {
                        OutlinedButton(onClick = { action("DELETE", "mcp") }, enabled = !busy) {
                            Text(L.desktopRea.removeMcp)
                        }
                    }
                    OutlinedButton(onClick = { action("POST", "uninstall") }, enabled = !busy && ready) {
                        Text(L.desktopRea.remove)
                    }
                }
            }
        }
    }
}
