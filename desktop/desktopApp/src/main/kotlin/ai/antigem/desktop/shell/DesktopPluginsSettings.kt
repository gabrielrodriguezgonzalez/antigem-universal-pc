@file:OptIn(ExperimentalLayoutApi::class)

package ai.antigem.desktop.shell

import ai.antigem.desktop.render.SystemDesktopUrlOpener
import ai.antigem.desktop.render.formatDesktopBytes
import ai.antigem.i18n.L
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import ai.antigem.desktop.DesktopDialog
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.awt.Component
import java.awt.Frame
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Desktop Plugins settings: the same `/api/custom-plugins` bridge contract as the Android app, adapted to Windows.
 *
 * Installed plugins, local ZIPs, GitHub repositories, updates, export, removal and approvals all go through the
 * authenticated local bridge; the user's repository list is persisted under `%LOCALAPPDATA%\AntiGem`.
 */
@Composable
internal fun DesktopPluginsSettingsContent(
    section: String,
    workspace: WorkspaceController,
    parent: Component?,
    onNavigateSection: (String) -> Unit,
) {
    val isRepositories = section == DesktopNavigationController.SETTINGS_PLUGIN_REPOSITORIES
    val ws by workspace.state.collectAsState()
    val transport = remember(ws) { workspace.pluginsTransport() }
    val client = remember(transport) { transport?.let(::DesktopPluginClient) }
    val manager = remember { DesktopPluginManager() }
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var installingZip by remember { mutableStateOf(false) }
    var exportingId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }

    // Local ZIP being inspected / installed
    var zipFile by remember { mutableStateOf<File?>(null) }
    var zipManifest by remember { mutableStateOf<JSONObject?>(null) }
    var zipFolder by remember { mutableStateOf("") }
    var zipUpdate by remember { mutableStateOf<DesktopPlugin?>(null) }
    var zipConflict by remember { mutableStateOf<DesktopPlugin?>(null) }

    // Dialogs
    var details by remember { mutableStateOf<DesktopPlugin?>(null) }
    var removing by remember { mutableStateOf<DesktopPlugin?>(null) }
    var deleteData by remember { mutableStateOf(false) }
    var approving by remember { mutableStateOf<DesktopPlugin?>(null) }
    var repoUpdate by remember { mutableStateOf<Triple<DesktopPluginRepo, DesktopRepoPlugin, DesktopPlugin>?>(null) }
    var repoDetails by remember { mutableStateOf<Triple<DesktopPluginRepo, DesktopRepoPlugin, Boolean>?>(null) }
    var pendingFolder by remember { mutableStateOf<Triple<DesktopPluginRepo, DesktopRepoPlugin, DesktopRepoPluginDetails>?>(null) }
    var folderDraft by remember { mutableStateOf("") }
    var editingRepo by remember { mutableStateOf<DesktopPluginRepo?>(null) }
    var removingRepo by remember { mutableStateOf<DesktopPluginRepo?>(null) }

    fun folderTaken(name: String, exceptId: String? = null) =
        manager.plugins.any { it.id != exceptId && it.folderName.equals(name.trim(), ignoreCase = true) }

    fun freeFolder(base: String): String {
        val clean = base.take(64).trim('.', '-', '_').ifBlank { "plugin" }
        return generateSequence(2) { it + 1 }.map { "${clean.take(60)}-$it" }.first { !folderTaken(it) }
    }

    /** Runs a bridge operation, showing its result or error as feedback. */
    fun runOperation(action: suspend (DesktopPluginClient) -> String?) {
        val active = client ?: return
        if (busy) return
        busy = true
        scope.launch {
            error = null
            notice = null
            try {
                runCatching { action(active) }
                    .onSuccess { notice = it }
                    .onFailure { e ->
                        if (e is CancellationException || e.isCancellation()) throw e
                        error = e.message ?: L.settings.webViewExtensions.pluginOperationFailed
                    }
            } finally {
                busy = false
            }
        }
    }

    fun refreshPlugins(c: DesktopPluginClient) {
        runOperation { c ->
            manager.refresh(c)
            DesktopPluginRepositories.refreshAll(c)
            DesktopExtensionRuntime.sync(c)
            null
        }
    }

    fun installZip(file: File, folder: String, updateId: String?, asNew: Boolean) = runOperation { c ->
        installingZip = true
        val previous = manager.plugins.firstOrNull { it.id == updateId }
        val result = try {
            c.install(file, folder.trim(), updateId, asNew)
        } finally {
            installingZip = false
        }
        try {
            c.commit(result.plugin.folderName)
            manager.refresh(c)
            DesktopPluginRepositories.refreshAll(c)
            DesktopExtensionRuntime.sync(c, setOf(result.plugin.id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            c.restore(result.plugin.folderName)
            throw e
        }
        if (previous != null) {
            L.settings.targets.updated(result.plugin.folderName, DesktopPluginVersions.label(previous.version), DesktopPluginVersions.label(result.plugin.version))
        } else {
            L.settings.webViewExtensions.installedFoldernameLabel(result.plugin.folderName, DesktopPluginVersions.label(result.plugin.version))
        }
    }

    fun installFromRepo(repo: DesktopPluginRepo, plugin: DesktopRepoPlugin, folder: String, updateId: String?, asNew: Boolean, shown: DesktopRepoPluginDetails?) =
        runOperation { c ->
            val previous = manager.plugins.firstOrNull { it.id == updateId }
            val installed = DesktopPluginRepositories.install(c, repo, plugin, folder, updateId, asNew).plugin
            if (shown != null && !DesktopPluginPermissions.approvedInDialog(installed, shown)) {
                val shownAsks = (shown.permissions + shown.hostPermissions + shown.sites.map { "content:$it" }).toSet()
                val added = DesktopPluginPermissions.installedAsks(installed).filter { it !in shownAsks }.distinct()
                val asks = installed.permissions.joinToString(", ").ifBlank { L.browser.extensionManager.nothingExtra }
                val ok = askDesktopConfirm(
                    parent = parent,
                    title = if (previous != null && previous.version != installed.version) {
                        L.browser.extensionManager.updateNameFromFromToTo(installed.name, previous.version, installed.version)
                    } else {
                        L.browser.extensionManager.installName(installed.name)
                    },
                    message = buildString {
                        append(L.desktopPlugins.installConfirmBody(installed.name, DesktopPluginVersions.label(installed.version), asks))
                        if (added.isNotEmpty()) append("\n\n").append(L.browser.extensionManager.newPermissionsPermissions(added.joinToString(", ")))
                    },
                    confirm = L.common.install,
                )
                if (!ok) {
                    c.restore(installed.folderName)
                    manager.refresh(c)
                    DesktopExtensionRuntime.sync(c)
                    error = if (previous == null) L.browser.extensionManager.installCanceledWithoutApproval(installed.name)
                    else L.browser.extensionManager.updateCanceledWithoutApproval(installed.name)
                    return@runOperation null
                }
            }
            c.commit(installed.folderName)
            manager.refresh(c)
            DesktopPluginRepositories.refreshAll(c)
            DesktopExtensionRuntime.sync(c, setOf(installed.id))
            if (previous != null) {
                L.settings.targets.updated(installed.folderName, DesktopPluginVersions.label(previous.version), DesktopPluginVersions.label(installed.version))
            } else {
                L.settings.pluginRepositoriesTab.installedFoldernameLabelFromLabel2(
                    installed.folderName, DesktopPluginVersions.label(installed.version), repo.label
                )
            }
        }

    fun installOrUpdateFromRepo(repo: DesktopPluginRepo, plugin: DesktopRepoPlugin, shown: DesktopRepoPluginDetails) {
        val installed = DesktopPluginRepositories.installedFor(repo, plugin, manager.plugins)
        if (installed != null) {
            installFromRepo(repo, plugin, installed.folderName, installed.id, false, shown)
        } else {
            val name = plugin.path.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "-")
                .trimStart('.', '-', '_').take(64).ifBlank { "plugin" }
            if (folderTaken(name)) {
                pendingFolder = Triple(repo, plugin, shown)
                folderDraft = freeFolder(name)
            } else installFromRepo(repo, plugin, name, null, false, shown)
        }
    }

    fun pickZip(update: DesktopPlugin? = null) {
        val active = client ?: return
        val chooser = JFileChooser().apply {
            dialogTitle = L.desktopPlugins.selectPluginZip
            fileSelectionMode = JFileChooser.FILES_ONLY
            fileFilter = javax.swing.filechooser.FileNameExtensionFilter("ZIP (*.zip)", "zip")
            isMultiSelectionEnabled = false
        }
        val choice = if (parent is Frame) chooser.showOpenDialog(parent) else chooser.showOpenDialog(null)
        if (choice != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile ?: return
        zipUpdate = update
        val target = update?.folderName ?: file.nameWithoutExtension.replace(Regex("[^A-Za-z0-9._-]"), "-")
            .trim('.', '-', '_').take(64).ifBlank { "my-extension" }
        zipFolder = target
        scope.launch {
            reading = true
            error = null
            try {
                val manifest = try {
                    active.inspect(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e.isCancellation()) return@launch
                    error = L.settings.pluginDetails.couldNotRead(e.message.orEmpty())
                    return@launch
                }
                zipManifest = manifest
                val id = manifest.optString("id")
                zipConflict = if (update == null) {
                    manager.plugins.firstOrNull {
                        it.folderName.equals(zipFolder, ignoreCase = true) || (id.isNotBlank() && it.id == id)
                    }
                } else null
                zipFile = file
            } finally {
                reading = false
            }
        }
    }

    fun exportPlugin(plugin: DesktopPlugin) = runOperation { c ->
        exportingId = plugin.id
        try {
            val chooser = JFileChooser().apply {
                dialogTitle = L.settings.webViewExtensions.downloadAsZip
                selectedFile = File(System.getProperty("user.home"), "${plugin.folderName}-${plugin.version}.zip")
                fileFilter = javax.swing.filechooser.FileNameExtensionFilter("ZIP (*.zip)", "zip")
            }
            val choice = if (parent is Frame) chooser.showSaveDialog(parent) else chooser.showSaveDialog(null)
            if (choice != JFileChooser.APPROVE_OPTION) return@runOperation null
            val target = chooser.selectedFile
            if (target.exists() && !askDesktopConfirm(parent, L.settings.webViewExtensions.downloadAsZip, L.desktopPlugins.overwriteFile(target.name), L.common.save)) {
                return@runOperation null
            }
            c.export(plugin.id, target)
            L.desktopPlugins.exportedTo(target.absolutePath)
        } finally {
            exportingId = null
        }
    }

    LaunchedEffect(client) {
        if (client == null) return@LaunchedEffect
        DesktopPluginRepositories.init()
        try {
            error = null
            manager.refresh(client)
            DesktopExtensionRuntime.sync(client)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!e.isCancellation()) error = e.message
        }
    }
    LaunchedEffect(client, isRepositories) {
        if (client != null && isRepositories) {
            try {
                DesktopPluginRepositories.refreshAll(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!e.isCancellation()) error = e.message
            }
        }
    }

    val blocked = busy || reading || DesktopPluginRepositories.installProgress != null
    val feedback: @Composable () -> Unit = {
        val progress = DesktopPluginRepositories.installProgress
        val failure = error ?: manager.lastError
        if (failure != null || notice != null || blocked || progress != null) {
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    failure?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    notice?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
                    progress?.let { DesktopPluginInstallProgress(it) }
                    if (progress == null && blocked) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(
                            when {
                                reading -> L.settings.pluginDetails.readingThePlugin
                                installingZip -> L.settings.extensions.zipProgress
                                else -> L.common.working
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }

    if (client == null) {
        SettingsCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L.desktopPlugins.attachLocalBridge, style = MaterialTheme.typography.bodyMedium)
            }
        }
        return
    }

    if (isRepositories) {
        DesktopPluginRepositoriesPane(
            client = client,
            installed = manager.plugins,
            busy = blocked,
            search = search,
            onSearchChange = { search = it },
            runOperation = ::runOperation,
            onViewDetails = { repo, plugin -> repoDetails = Triple(repo, plugin, false) },
            onInstall = { repo, plugin -> repoDetails = Triple(repo, plugin, true) },
            onEditRepo = { editingRepo = it },
            onRemoveRepo = { removingRepo = it },
            header = feedback,
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsCard {
                SettingsLinkRow(
                    icon = Icons.Outlined.Extension,
                    title = L.settings.webViewExtensions.repositories,
                    tag = "settings-link-plugin-repositories",
                    onClick = { onNavigateSection(DesktopNavigationController.SETTINGS_PLUGIN_REPOSITORIES) },
                )
            }
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(L.desktopPlugins.intro, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    DesktopExtensionRuntimeStatus(client)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = !blocked, onClick = { pickZip() }) { Text(L.settings.webViewExtensions.installZip) }
                        OutlinedButton(enabled = !blocked, onClick = { refreshPlugins(client) }) { Text(L.common.refresh) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(L.common.installed, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        OutlinedTextField(
                            value = search,
                            onValueChange = { search = it },
                            placeholder = { Text(L.desktopPlugins.searchInstalled) },
                            leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                            singleLine = true,
                            modifier = Modifier.widthIn(max = 260.dp),
                        )
                    }
                    if (manager.plugins.isEmpty() && !blocked) {
                        Text(L.desktopPlugins.installedEmpty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            feedback()
            val query = search.trim()
            val visible = manager.plugins.filter { plugin ->
                query.isEmpty() || listOf(plugin.name, plugin.id, plugin.folderName, plugin.description, plugin.version)
                    .any { it.contains(query, ignoreCase = true) }
            }
            if (query.isNotBlank() && visible.isEmpty()) {
                SettingsCard {
                    Text(L.desktopPlugins.noMatchingPlugins, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
                }
            }
            visible.forEach { plugin ->
                DesktopInstalledPluginRow(
                    plugin = plugin,
                    blocked = blocked || exportingId != null,
                    exporting = exportingId == plugin.id,
                    updateOffer = DesktopPluginRepositories.updateFor(plugin, manager.plugins),
                    onToggle = { enabled ->
                        if (enabled && plugin.needsApproval) approving = plugin
                        else runOperation { c ->
                            c.setEnabled(plugin.id, enabled)
                            manager.refresh(c)
                            DesktopExtensionRuntime.sync(c, setOf(plugin.id))
                            null
                        }
                    },
                    onDetails = { details = plugin },
                    onExport = { exportPlugin(plugin) },
                    onRemove = { removing = plugin; deleteData = false },
                    onUpdateZip = { pickZip(plugin) },
                    onReload = {
                        runOperation { c ->
                            c.setEnabled(plugin.id, false)
                            c.setEnabled(plugin.id, true)
                            manager.refresh(c)
                            DesktopExtensionRuntime.sync(c, setOf(plugin.id))
                            null
                        }
                    },
                    onRepoUpdate = { repo, offered -> repoUpdate = Triple(repo, offered, plugin) },
                )
            }
        }
    }

    // ---- ZIP conflict / install confirmation ----
    val pendingZip = zipFile
    val pendingManifest = zipManifest
    if (pendingZip != null && pendingManifest != null) {
        val conflict = zipConflict
        val before = (conflict ?: zipUpdate)?.let { DesktopPluginPermissions.installedAsks(it) }
        if (conflict != null) {
            DesktopPluginAlert(
                onDismiss = { zipFile = null; zipManifest = null; zipConflict = null },
                title = L.settings.webViewExtensions.pluginAlreadyInstalled,
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(L.settings.targets.zipConflict(conflict.folderName, conflict.name), style = MaterialTheme.typography.bodySmall)
                        DesktopVersionChange(conflict.version, pendingManifest.optString("version"), L.settings.pluginUi.thisZip)
                        DesktopZipReview(pendingManifest, conflict, before)
                    }
                },
                confirmLabel = L.common.update,
                onConfirm = {
                    val file = pendingZip; val folder = conflict.folderName; val id = conflict.id
                    zipFile = null; zipManifest = null; zipConflict = null
                    installZip(file, folder, id, false)
                },
                dismissButtons = {
                    TextButton(onClick = { zipFile = null; zipManifest = null; zipConflict = null }) { Text(L.common.cancel) }
                    TextButton(onClick = {
                        zipConflict = null
                        zipFolder = freeFolder(zipFolder)
                    }) { Text(L.settings.webViewExtensions.installAsNew) }
                },
            )
        } else {
            val target = zipUpdate
            val incomingId = pendingManifest.optString("id")
            val extra = before?.let { beforeSet ->
                val incoming = pendingManifest.pluginDetails().let { d -> d.permissions + d.hostPermissions + d.sites.map { "content:$it" } }
                incoming.filter { it !in beforeSet }.distinct()
            }.orEmpty()
            DesktopPluginAlert(
                onDismiss = { zipFile = null; zipManifest = null; zipUpdate = null },
                title = if (target != null) {
                    L.browser.extensionManager.updateNameFromFromToTo(
                        pendingManifest.optString("name").ifBlank { target.name },
                        DesktopPluginVersions.label(target.version),
                        DesktopPluginVersions.label(pendingManifest.optString("version")),
                    )
                } else {
                    L.browser.extensionManager.installName(pendingManifest.optString("name").ifBlank { zipFolder })
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            L.desktopPlugins.installConfirmBody(
                                pendingManifest.optString("name").ifBlank { zipFolder },
                                DesktopPluginVersions.label(pendingManifest.optString("version")),
                                pendingManifest.optJSONArray("permissions")?.strings().orEmpty().joinToString(", ")
                                    .ifBlank { L.browser.extensionManager.nothingExtra },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (extra.isNotEmpty()) {
                            Text(L.browser.extensionManager.newPermissionsPermissions(extra.joinToString(", ")),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (incomingId.isNotBlank()) Text(L.settings.pluginDetails.pluginId(incomingId), style = MaterialTheme.typography.labelSmall)
                        DesktopZipReview(pendingManifest, target, before)
                    }
                },
                confirmLabel = if (target != null) L.common.update else L.common.install,
                onConfirm = {
                    val file = pendingZip; val folder = zipFolder; val updateId = target?.id
                    zipFile = null; zipManifest = null; zipUpdate = null
                    installZip(file, folder, updateId, false)
                },
            )
        }
    }

    // ---- Remove / approve / installed details ----
    removing?.let { plugin ->
        DesktopPluginAlert(
            onDismiss = { removing = null },
            title = L.settings.agentSkills.removeName(plugin.folderName),
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(L.settings.webViewExtensions.deletesThePluginFromDirpath(plugin.dirPath), style = MaterialTheme.typography.bodySmall)
                    Text(L.settings.webViewExtensions.ifYouAddedItInMcp, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(role = Role.Checkbox) { deleteData = !deleteData }) {
                        Checkbox(checked = deleteData, onCheckedChange = { deleteData = it })
                        Text(L.settings.webViewExtensions.alsoDeleteItsStoredDataOtherwise, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmLabel = L.common.remove,
            onConfirm = {
                val id = plugin.id; val folder = plugin.folderName; val wipe = deleteData
                removing = null
                runOperation { c ->
                    c.remove(id, wipe)
                    manager.refresh(c)
                    DesktopPluginRepositories.refreshAll(c)
                    DesktopExtensionRuntime.sync(c)
                    L.settings.webViewExtensions.removedFoldername(folder)
                }
            },
            destructive = true,
        )
    }
    approving?.let { plugin ->
        DesktopPluginAlert(
            onDismiss = { approving = null },
            title = L.desktopPlugins.approvalTitle(plugin.name),
            text = {
                Text(
                    L.desktopPlugins.approvalBody(plugin.name, File(plugin.dirPath).parent.orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmLabel = L.browser.extensionManager.turnOn,
            onConfirm = {
                val id = plugin.id
                approving = null
                runOperation { c ->
                    c.approve(id)
                    c.setEnabled(id, true)
                    manager.refresh(c)
                    DesktopExtensionRuntime.sync(c, setOf(id))
                    null
                }
            },
        )
    }
    details?.let { DesktopInstalledPluginDetailsDialog(it) { details = null } }

    // ---- Repository details / updates / folder conflicts / repo management ----
    repoDetails?.let { (repo, plugin, askFirst) ->
        DesktopRepoDetailsDialog(
            repo = repo,
            plugin = plugin,
            installed = DesktopPluginRepositories.installedFor(repo, plugin, manager.plugins),
            askFirst = askFirst,
            busy = blocked,
            client = client,
            onInstall = { shown ->
                repoDetails = null
                installOrUpdateFromRepo(repo, plugin, shown)
            },
            onDismiss = { repoDetails = null },
        )
    }
    repoUpdate?.let { (repo, offered, installed) ->
        DesktopRepoDetailsDialog(
            client = client,
            repo = repo,
            plugin = offered,
            installed = installed,
            askFirst = true,
            busy = blocked,
            onInstall = { shown ->
                repoUpdate = null
                runOperation { c ->
                    val result = DesktopPluginRepositories.install(c, repo, offered, installed.folderName, installed.id, false)
                    if (!DesktopPluginPermissions.approvedInDialog(result.plugin, shown)) {
                        c.restore(result.plugin.folderName)
                        manager.refresh(c)
                        DesktopExtensionRuntime.sync(c)
                        error = L.browser.extensionManager.updateCanceledWithoutApproval(result.plugin.name)
                        return@runOperation null
                    }
                    c.commit(result.plugin.folderName)
                    manager.refresh(c)
                    DesktopPluginRepositories.refreshAll(c)
                    DesktopExtensionRuntime.sync(c, setOf(installed.id))
                    L.settings.targets.updated(result.plugin.folderName, DesktopPluginVersions.label(installed.version), DesktopPluginVersions.label(result.plugin.version))
                }
            },
            onDismiss = { repoUpdate = null },
        )
    }
    pendingFolder?.let { (repo, plugin, shown) ->
        val taken = folderTaken(folderDraft)
        DesktopPluginAlert(
            onDismiss = { pendingFolder = null },
            title = L.settings.pluginRepositoriesTab.installName(plugin.name),
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(L.settings.pluginRepositoriesTab.aPluginAlreadyUsesTheFolder(plugin.path.substringAfterLast('/')), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = folderDraft,
                        onValueChange = { folderDraft = it },
                        label = { Text(L.settings.pluginRepositoriesTab.folderName) },
                        singleLine = true,
                        isError = taken,
                        supportingText = if (taken) ({ Text(L.settings.pluginRepositoriesTab.aPluginAlreadyUsesThisFolder) }) else null,
                    )
                }
            },
            confirmLabel = L.common.install,
            enabled = folderDraft.isNotBlank() && !taken,
            onConfirm = {
                val name = folderDraft.trim()
                pendingFolder = null
                installFromRepo(repo, plugin, name, null, false, shown)
            },
        )
    }
    editingRepo?.let { repo ->
        var draft by remember(repo) { mutableStateOf(repo.label) }
        var editError by remember(repo) { mutableStateOf<String?>(null) }
        DesktopPluginAlert(
            onDismiss = { editingRepo = null },
            title = L.settings.extensions.editSource,
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it; editError = null },
                    label = { Text(L.settings.pluginRepositoriesTab.githubRepository) },
                    singleLine = true,
                    isError = editError != null,
                    supportingText = { Text(editError ?: L.settings.pluginRepositoriesTab.onlyAddRepositoriesYouTrustPlugins) },
                )
            },
            confirmLabel = L.settings.extensions.savedSource,
            enabled = draft.isNotBlank() && draft != repo.label,
            onConfirm = {
                val next = runCatching { DesktopPluginRepositories.parse(draft).also { DesktopPluginRepositories.replace(repo, it) } }
                next.onSuccess { replacement ->
                    editingRepo = null
                    scope.launch {
                        try {
                            DesktopPluginRepositories.refresh(client, replacement)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                        }
                    }
                }.onFailure { editError = it.message }
            },
        )
    }
    removingRepo?.let { repo ->
        DesktopPluginAlert(
            onDismiss = { removingRepo = null },
            title = L.settings.pluginRepositoriesTab.removeRepository,
            text = { Text(L.settings.extensions.removeSource(repo.label), style = MaterialTheme.typography.bodySmall) },
            confirmLabel = L.common.remove,
            onConfirm = { DesktopPluginRepositories.remove(repo); removingRepo = null },
            destructive = true,
        )
    }
}

private fun askDesktopConfirm(parent: Component?, title: String, message: String, confirm: String): Boolean =
    JOptionPane.showConfirmDialog(
        parent, message, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE
    ) == JOptionPane.OK_OPTION

/** Repositories subpage: add/edit/remove GitHub sources and search their plugin catalogs. */
@Composable
private fun DesktopPluginRepositoriesPane(
    client: DesktopPluginClient,
    installed: List<DesktopPlugin>,
    busy: Boolean,
    search: String,
    onSearchChange: (String) -> Unit,
    runOperation: (suspend (DesktopPluginClient) -> String?) -> Unit,
    onViewDetails: (DesktopPluginRepo, DesktopRepoPlugin) -> Unit,
    onInstall: (DesktopPluginRepo, DesktopRepoPlugin) -> Unit,
    onEditRepo: (DesktopPluginRepo) -> Unit,
    onRemoveRepo: (DesktopPluginRepo) -> Unit,
    header: @Composable () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { DesktopPluginRepositories.init() }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        header()
        SettingsCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(L.desktopPlugins.repositoriesIntro, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; addError = null },
                    label = { Text(L.settings.pluginRepositoriesTab.githubRepository) },
                    placeholder = { Text(L.settings.pluginRepositoriesTab.ownerRepoOwnerRepoBranchOr) },
                    singleLine = true,
                    isError = addError != null,
                    supportingText = { Text(addError ?: L.settings.pluginRepositoriesTab.onlyAddRepositoriesYouTrustPlugins) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && input.isNotBlank(), onClick = {
                        runCatching { DesktopPluginRepositories.parse(input).also { DesktopPluginRepositories.add(it) } }
                            .onSuccess { repo ->
                                input = ""
                                addError = null
                                runOperation { DesktopPluginRepositories.refresh(client, repo); null }
                            }
                            .onFailure { addError = it.message }
                    }) { Text(L.settings.pluginRepositoriesTab.addRepository) }
                    OutlinedButton(enabled = !busy, onClick = { runOperation { DesktopPluginRepositories.refreshAll(client); null } }) {
                        Text(L.common.refresh)
                    }
                }
            }
        }
        SettingsCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search,
                    onValueChange = onSearchChange,
                    label = { Text(L.desktopPlugins.searchPlugins) },
                    leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(L.desktopPlugins.searchHint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val query = search.trim()
        DesktopPluginRepositories.repos.forEach { repo ->
            val listing = DesktopPluginRepositories.listings[repo.label]
            val allPlugins = listing?.plugins.orEmpty()
            val plugins = allPlugins.filter { plugin ->
                query.isEmpty() || listOf(repo.label, listing?.title.orEmpty(), plugin.name, plugin.id, plugin.path, plugin.description, plugin.author, plugin.owner)
                    .any { it.contains(query, ignoreCase = true) }
            }
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(listing?.title ?: repo.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            if (listing?.title != null && listing.title != repo.label) {
                                Text(repo.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (repo.label in DesktopPluginRepositories.loading) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            IconButton(onClick = { runOperation { DesktopPluginRepositories.refresh(client, repo); null } }) {
                                Icon(Icons.Outlined.Refresh, L.common.checkForUpdates)
                            }
                        }
                        IconButton(enabled = !busy, onClick = { onEditRepo(repo) }) { Icon(Icons.Outlined.Edit, L.settings.extensions.editSource) }
                        IconButton(enabled = !busy, onClick = { onRemoveRepo(repo) }) { Icon(Icons.Outlined.Delete, L.settings.pluginRepositoriesTab.removeRepository) }
                    }
                    DesktopPluginRepositories.errors[repo.label]?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (listing != null && allPlugins.isEmpty()) {
                        Text(L.settings.pluginRepositoriesTab.thisRepositoryListsNoPlugins, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (query.isNotEmpty() && plugins.isEmpty()) {
                        Text(L.desktopPlugins.noMatchingPlugins, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                plugins.forEach { plugin ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DesktopRepoPluginRow(
                        repo = repo,
                        plugin = plugin,
                        installed = DesktopPluginRepositories.installedFor(repo, plugin, installed),
                        busy = busy,
                        onView = { onViewDetails(repo, plugin) },
                        onInstall = { onInstall(repo, plugin) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopInstalledPluginRow(
    plugin: DesktopPlugin,
    blocked: Boolean,
    exporting: Boolean,
    updateOffer: DesktopRepoPlugin?,
    onToggle: (Boolean) -> Unit,
    onDetails: () -> Unit,
    onExport: () -> Unit,
    onRemove: () -> Unit,
    onUpdateZip: () -> Unit,
    onReload: () -> Unit,
    onRepoUpdate: (DesktopPluginRepo, DesktopRepoPlugin) -> Unit,
) {
    val repo = plugin.source?.let { s ->
        DesktopPluginRepositories.repos.firstOrNull { it.slug.equals(s.repo, ignoreCase = true) && it.ref == s.ref }
    }
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.clickable(enabled = !blocked, role = Role.Switch) { onToggle(!plugin.isEnabled) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DesktopPluginIcon(plugin.iconPath, 32.dp)
                Column(Modifier.weight(1f)) {
                    Text(plugin.folderName.ifBlank { plugin.name }, style = MaterialTheme.typography.titleMedium)
                    Text(L.settings.pluginDetails.pluginId(plugin.id), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        L.settings.webViewExtensions.nameLabelToolcountMcpToolsValue(
                            plugin.name, DesktopPluginVersions.label(plugin.version), plugin.toolCount,
                            if (plugin.skillCount > 0) L.settings.webViewExtensions.skillsCount(plugin.skillCount) else "",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    plugin.source?.let {
                        Text(L.settings.webViewExtensions.fromRepoValue(it.repo, if (it.ref.isNotBlank()) "@${it.ref}" else ""),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (plugin.needsApproval) {
                        Text(L.settings.webViewExtensions.notApprovedNewInThisFolder,
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Switch(checked = plugin.isEnabled, enabled = !blocked, onCheckedChange = null)
            }
            if (plugin.description.isNotBlank()) {
                Text(plugin.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            updateOffer?.let {
                Text(
                    L.settings.webViewExtensions.updateAvailableLabelLabel2(
                        DesktopPluginVersions.label(plugin.version), DesktopPluginVersions.label(it.version)
                    ),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = onDetails) { Text(L.common.details) }
                TextButton(enabled = !blocked, onClick = onUpdateZip) { Text(L.settings.webViewExtensions.updateZip) }
                if (plugin.isEnabled) TextButton(enabled = !blocked, onClick = onReload) { Text(L.common.reload) }
                if (repo != null && updateOffer != null) {
                    TextButton(enabled = !blocked, onClick = { onRepoUpdate(repo, updateOffer) }) { Text(L.common.update) }
                }
                IconButton(enabled = !blocked && !exporting, onClick = onExport) {
                    if (exporting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Outlined.Download, L.settings.webViewExtensions.downloadAsZip)
                }
                IconButton(enabled = !blocked, onClick = onRemove) {
                    Icon(Icons.Outlined.Delete, L.common.remove, tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun DesktopRepoPluginRow(
    repo: DesktopPluginRepo,
    plugin: DesktopRepoPlugin,
    installed: DesktopPlugin?,
    busy: Boolean,
    onView: () -> Unit,
    onInstall: () -> Unit,
) {
    val comparison = installed?.let { DesktopPluginVersions.compare(plugin.version, it.version) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DesktopPluginIcon(plugin.iconUrl, 28.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    "${plugin.name} · ${DesktopPluginVersions.label(plugin.version)}",
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (plugin.owner.isNotBlank()) {
                    Text(L.settings.pluginRepositoriesTab.communityByOwnerFromRepo(plugin.owner, plugin.upstream),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else if (plugin.author.isNotBlank()) {
                    Text(L.settings.pluginRepositoriesTab.byAuthor(plugin.author),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (plugin.description.isNotBlank()) {
                    Text(plugin.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                installed?.let {
                    Text(
                        when {
                            comparison == null -> L.settings.pluginRepositoriesTab.installedLabelAsFoldername(DesktopPluginVersions.label(it.version), it.folderName)
                            comparison > 0 -> L.settings.pluginRepositoriesTab.updateAvailableLabelLabel2(DesktopPluginVersions.label(it.version), DesktopPluginVersions.label(plugin.version))
                            comparison == 0 -> L.settings.pluginRepositoriesTab.installedUpToDate
                            else -> L.settings.pluginRepositoriesTab.installedLabelIsNewerThanThis(DesktopPluginVersions.label(it.version))
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (comparison != null && comparison > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(repo.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onView) { Text(L.settings.pluginRepositoriesTab.view) }
            Spacer(Modifier.width(8.dp))
            val label = when {
                installed == null -> L.common.install
                comparison != null && comparison > 0 -> L.common.update
                else -> L.common.reinstall
            }
            Button(enabled = !busy, onClick = onInstall, contentPadding = PaddingValues(horizontal = 14.dp)) { Text(label) }
        }
    }
}

/** Real progress of a repository install or update. */
@Composable
private fun DesktopPluginInstallProgress(progress: DesktopRepoInstallProgress) {
    val fraction = progress.fraction
    val files = if (progress.filesTotal > 0) L.settings.extensions.files(progress.filesDone, progress.filesTotal) else null
    val label = when (progress.phase) {
        "listing" -> L.settings.pluginRepositoriesTab.readingTheRepository
        "downloading" -> listOfNotNull(
            L.settings.pluginRepositoriesTab.downloading, files,
            if (progress.bytesTotal > 0) "${formatDesktopBytes(progress.bytesDone)} / ${formatDesktopBytes(progress.bytesTotal)}"
            else formatDesktopBytes(progress.bytesDone),
        ).joinToString(" · ")
        "extracting" -> listOfNotNull(L.settings.pluginRepositoriesTab.extracting, files).joinToString(" · ")
        "installing" -> L.common.installing
        else -> L.settings.pluginRepositoriesTab.startingPlugin
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = fraction, modifier = Modifier.fillMaxWidth())
    }
}

/** Dialog showing a repository plugin's author, source, permissions, tools and skills before installing it. */
@Composable
private fun DesktopRepoDetailsDialog(
    client: DesktopPluginClient,
    repo: DesktopPluginRepo,
    plugin: DesktopRepoPlugin,
    installed: DesktopPlugin?,
    askFirst: Boolean,
    busy: Boolean,
    onInstall: (DesktopRepoPluginDetails) -> Unit,
    onDismiss: () -> Unit,
) {
    var details by remember(repo.label, plugin.path) { mutableStateOf<DesktopRepoPluginDetails?>(null) }
    var error by remember(repo.label, plugin.path) { mutableStateOf<String?>(null) }
    var before by remember(installed?.dirPath) { mutableStateOf<Set<String>?>(null) }
    var showTools by remember { mutableStateOf(false) }
    LaunchedEffect(client, repo.label, plugin.path) {
        details = null
        error = null
        try {
            details = client.repoDetails(repo.label, plugin.path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!e.isCancellation()) error = e.message ?: e.toString()
        }
    }
    LaunchedEffect(installed?.dirPath) { before = installed?.let { DesktopPluginPermissions.installedAsks(it) } }

    val comparison = installed?.let { DesktopPluginVersions.compare(plugin.version, it.version) }
    val isUpdate = comparison != null && comparison > 0
    val confirmLabel = when {
        installed == null -> L.common.install
        isUpdate -> L.common.update
        else -> L.common.reinstall
    }
    val title = when {
        !askFirst -> plugin.name
        isUpdate && installed != null -> L.browser.extensionManager.updateNameFromFromToTo(
            plugin.name, DesktopPluginVersions.label(installed.version), DesktopPluginVersions.label(plugin.version)
        )
        else -> L.browser.extensionManager.installName(plugin.name)
    }
    DesktopPluginAlert(
        onDismiss = onDismiss,
        title = title,
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopPluginIcon(plugin.iconUrl, 40.dp)
                    Column {
                        Text(details?.name?.ifBlank { null } ?: plugin.name, style = MaterialTheme.typography.titleSmall)
                        Text(DesktopPluginVersions.label(details?.version?.ifBlank { null } ?: plugin.version), style = MaterialTheme.typography.bodySmall)
                        (details?.id?.ifBlank { null } ?: plugin.id).takeIf { it.isNotBlank() }?.let {
                            Text(L.settings.pluginDetails.pluginId(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                val d = details
                when {
                    error != null -> Text(L.settings.pluginDetails.couldNotRead(error.orEmpty()), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    d == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(L.settings.pluginDetails.readingThePlugin, style = MaterialTheme.typography.bodySmall)
                    }
                    else -> {
                        if (d.description.isNotBlank()) Text(d.description, style = MaterialTheme.typography.bodySmall)
                        DesktopInfoLine(Icons.Outlined.Person, L.settings.pluginDetails.madeBy, d.author.ifBlank { L.settings.pluginDetails.notStated })
                        if (d.owner.isNotBlank()) DesktopInfoLine(Icons.Outlined.Shield, L.settings.pluginDetails.listedBy, L.settings.pluginDetails.communityListedBy(d.owner, repo.slug))
                        val source = if (d.upstream.isNotBlank()) d.upstream.substringBefore('@') + " @ " + d.upstream.substringAfter('@').take(12)
                        else repo.label + "/" + plugin.path
                        DesktopInfoLine(Icons.Outlined.Code, L.settings.pluginDetails.source, source)
                        if (d.license.isNotBlank()) DesktopInfoLine(Icons.Outlined.Info, L.settings.pluginDetails.license, d.license)
                        if (d.files > 0) DesktopInfoLine(Icons.Outlined.FolderZip, L.settings.pluginDetails.size,
                            L.settings.pluginDetails.filesCount(d.files) + " · " + formatDesktopBytes(d.bytes))
                        DesktopPluginLinks(d)
                        HorizontalDivider()
                        DesktopPermissionsSection(d, installed, before)
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Build, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            Text(L.settings.pluginDetails.tools(d.tools.size), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            if (d.tools.isNotEmpty()) TextButton(onClick = { showTools = !showTools }) { Text(if (showTools) L.common.hide else L.common.show) }
                        }
                        if (showTools) Text(d.tools.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        d.skills?.takeIf { it.isNotEmpty() }?.let { skills ->
                            DesktopInfoLine(Icons.Outlined.Description, L.settings.pluginDetails.skills(skills.size), skills.joinToString(", "))
                        }
                        Text(L.settings.pluginDetails.everyPluginNote, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmLabel = confirmLabel,
        enabled = details != null && (installed == null || before != null) && !busy,
        onConfirm = { details?.let(onInstall) },
        dismissLabel = if (askFirst) L.common.cancel else L.common.close,
    )
}

/** Details of an installed plugin, read from its local folder. */
@Composable
private fun DesktopInstalledPluginDetailsDialog(plugin: DesktopPlugin, close: () -> Unit) {
    val info by androidx.compose.runtime.produceState<DesktopRepoPluginDetails?>(null, plugin) {
        value = withContext(Dispatchers.IO) { detailsForInstalled(plugin) }
    }
    DesktopPluginAlert(
        onDismiss = close,
        title = plugin.name.ifBlank { plugin.folderName },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(L.settings.pluginDetails.pluginId(plugin.id), style = MaterialTheme.typography.bodySmall)
                Text(DesktopPluginVersions.label(plugin.version), style = MaterialTheme.typography.bodySmall)
                Text(if (plugin.needsApproval) L.settings.webViewExtensions.notApprovedNewInThisFolder
                    else if (plugin.isEnabled) L.common.on else L.common.off,
                    style = MaterialTheme.typography.bodySmall)
                DesktopInfoLine(Icons.Outlined.Code, L.settings.pluginDetails.source, plugin.source?.let {
                    listOf(it.repo, it.ref, it.path, it.commit).filter(String::isNotBlank).joinToString(" · ")
                } ?: plugin.dirPath)
                val d = info
                if (d == null) Text(L.common.loading) else {
                    DesktopInfoLine(Icons.Outlined.Person, L.settings.pluginDetails.madeBy, d.author.ifBlank { L.settings.pluginDetails.notStated })
                    DesktopInfoLine(Icons.Outlined.Info, L.settings.pluginDetails.license, d.license.ifBlank { L.settings.pluginDetails.notStated })
                    if (d.files > 0) DesktopInfoLine(Icons.Outlined.FolderZip, L.settings.pluginDetails.size,
                        L.settings.pluginDetails.filesCount(d.files) + " · " + formatDesktopBytes(d.bytes))
                    else Text(L.settings.extensions.partialManifest, style = MaterialTheme.typography.bodySmall)
                    DesktopPluginLinks(d)
                    Text(L.settings.pluginDetails.tools(d.tools.size), style = MaterialTheme.typography.bodyMedium)
                    if (d.tools.isNotEmpty()) Text(d.tools.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                    Text(L.settings.pluginDetails.skills(d.skills?.size ?: plugin.skillCount), style = MaterialTheme.typography.bodyMedium)
                    d.skills?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(", "), style = MaterialTheme.typography.bodySmall) }
                    DesktopPermissionsSection(d, null, null, complete = d.files > 0)
                }
            }
        },
        confirmLabel = L.common.close,
        onConfirm = close,
        dismissLabel = null,
    )
}

@Composable
private fun DesktopZipReview(manifest: JSONObject, previous: DesktopPlugin?, before: Set<String>?) {
    val incoming = manifest.pluginDetails()
    Text(incoming.name.ifBlank { L.desktopPlugins.unnamedPlugin }, style = MaterialTheme.typography.titleMedium)
    if (incoming.id.isNotBlank()) Text(L.settings.pluginDetails.pluginId(incoming.id), style = MaterialTheme.typography.labelSmall)
    if (incoming.author.isNotBlank()) DesktopInfoLine(Icons.Outlined.Person, L.settings.pluginDetails.madeBy, incoming.author)
    if (incoming.license.isNotBlank()) DesktopInfoLine(Icons.Outlined.Info, L.settings.pluginDetails.license, incoming.license)
    DesktopPermissionsSection(incoming, previous, before)
    Text(L.settings.pluginDetails.everyPluginNote, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DesktopVersionChange(installed: String, incoming: String, incomingLabel: String = L.settings.pluginUi.thisZip) {
    val hint = when (DesktopPluginVersions.compare(incoming, installed)) {
        null -> ""
        0 -> L.settings.pluginUi.sameVersion
        in 1..Int.MAX_VALUE -> L.settings.extensions.newer
        else -> L.settings.pluginUi.olderThanInstalled
    }
    Text(
        L.settings.extensions.versions(DesktopPluginVersions.label(installed), incomingLabel, DesktopPluginVersions.label(incoming), hint),
        style = MaterialTheme.typography.bodySmall,
        color = if ((DesktopPluginVersions.compare(incoming, installed) ?: 0) < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DesktopPermissionsSection(
    d: DesktopRepoPluginDetails,
    installed: DesktopPlugin?,
    before: Set<String>?,
    complete: Boolean = true,
) {
    val names = d.permissions.filterNot(DesktopPluginPermissions::isHost).distinct()
    val hosts = (d.hostPermissions + d.permissions.filter(DesktopPluginPermissions::isHost)).distinct()
    Text(L.settings.pluginDetails.whatItCanDo, style = MaterialTheme.typography.titleSmall)
    if (installed != null && before != null) {
        val added = ((names + hosts).filter { it !in before } + d.sites.filter { "content:$it" !in before }).distinct()
        Surface(
            color = if (added.isEmpty()) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer,
            shape = MaterialTheme.shapes.small,
        ) {
            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (added.isEmpty()) Text(L.settings.pluginDetails.nothingNewInThisUpdate, style = MaterialTheme.typography.bodySmall)
                else {
                    Text(L.settings.pluginDetails.newInThisUpdate, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer)
                    Text(added.joinToString(", ") { if (DesktopPluginPermissions.isHost(it) || it in d.sites) it else DesktopPluginPermissions.info(it).title },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
    if (complete && names.isEmpty() && hosts.isEmpty() && d.sites.isEmpty()) {
        Text(L.settings.pluginDetails.noExtraPermissions, style = MaterialTheme.typography.bodySmall)
    }
    names.forEach { name ->
        val info = DesktopPluginPermissions.info(name)
        DesktopPermissionRow(if (info.sensitive) Icons.Outlined.WarningAmber else Icons.Outlined.Extension, info.title, info.text, info.sensitive)
    }
    if (hosts.isNotEmpty()) {
        val all = DesktopPluginPermissions.isAllSites(hosts)
        DesktopPermissionRow(Icons.Outlined.Public, L.settings.pluginDetails.websites,
            if (all) L.settings.pluginDetails.allWebsites else hosts.joinToString(", "), all)
    }
    if (d.sites.isNotEmpty()) {
        val all = DesktopPluginPermissions.isAllSites(d.sites)
        DesktopPermissionRow(Icons.Outlined.Language, L.settings.pluginDetails.runsOnPages,
            if (all) L.settings.pluginDetails.allWebsites else d.sites.joinToString(", "), all)
    }
}

@Composable
private fun DesktopPluginLinks(d: DesktopRepoPluginDetails) {
    val links = listOfNotNull(
        d.sourceUrl.takeIf { it.isNotBlank() }?.let { Triple(Icons.Outlined.Code, L.settings.pluginDetails.codeOnGithub, it) },
        d.issuesUrl.takeIf { it.isNotBlank() }?.let { Triple(Icons.Outlined.BugReport, L.settings.pluginDetails.reportAnIssue, it) },
        d.authorUrl.takeIf { it.isNotBlank() }?.let { Triple(Icons.Outlined.Person, L.settings.pluginDetails.authorsPage, it) },
        d.homepage.takeIf { it.isNotBlank() && it != d.sourceUrl }?.let { Triple(Icons.Outlined.Public, L.settings.pluginDetails.homepage, it) },
    )
    if (links.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        links.forEach { (icon, label, url) ->
            FilterChip(selected = false, onClick = { SystemDesktopUrlOpener.open(url) },
                label = { Text(label) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })
        }
    }
}

@Composable
private fun DesktopPermissionRow(icon: ImageVector, title: String, text: String, sensitive: Boolean) {
    val tint = if (sensitive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = if (sensitive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DesktopInfoLine(icon: ImageVector, label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** A local plugin icon or the generic extension icon; repository URLs use the fallback on desktop. */
@Composable
private fun DesktopPluginIcon(source: String, size: Dp = 40.dp) {
    val shape = RoundedCornerShape(size / 4)
    val bitmap = remember(source) {
        runCatching {
            val file = File(source)
            if (source.isNotBlank() && file.isFile && file.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp")) {
                ImageIO.read(file)?.toComposeImageBitmap()
            } else null
        }.getOrNull()
    }
    Box(
        Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.Extension, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(size * 0.6f))
        }
    }
}

/** Shared dialog shell for plugin confirmations, keeping the Settings card colors and plain controls. */
@Composable
private fun DesktopPluginAlert(
    onDismiss: () -> Unit,
    title: String,
    text: @Composable () -> Unit,
    confirmLabel: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    dismissLabel: String? = L.common.cancel,
    dismissButtons: (@Composable () -> Unit)? = null,
    onConfirm: () -> Unit,
) {
    DesktopDialog {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(title) },
        text = {
            Column(Modifier.widthIn(min = 360.dp, max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                text()
            }
        },
        confirmButton = {
            TextButton(enabled = enabled, onClick = onConfirm) {
                Text(confirmLabel, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = when {
            dismissButtons != null -> { { dismissButtons() } }
            dismissLabel == null -> null
            else -> { { TextButton(onClick = onDismiss) { Text(dismissLabel) } } }
        },
    )
    }
}


@Composable
private fun DesktopExtensionRuntimeStatus(client: DesktopPluginClient) {
    val runtime = DesktopExtensionRuntime.state
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val error = runtime.error
        when {
            error != null -> {
                Text(
                    L.desktopPlugins.runtimeError(error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = { DesktopExtensionRuntime.retry(client) }) {
                    Text(L.desktopPlugins.runtimeRetry)
                }
            }
            runtime.installingNode -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    L.desktopPlugins.runtimeInstalling(runtime.nodeProgress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            runtime.syncing -> {
                Text(
                    L.desktopPlugins.runtimeSyncing,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            runtime.hostReady -> {
                val version = runtime.nodeVersion.ifBlank { "Node.js" }
                Text(
                    L.desktopPlugins.runtimeReady(version),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                Text(
                    L.desktopPlugins.runtimeIdle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
