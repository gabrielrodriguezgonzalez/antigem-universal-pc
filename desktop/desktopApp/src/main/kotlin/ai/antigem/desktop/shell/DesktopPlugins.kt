package ai.antigem.desktop.shell

import ai.antigem.data.agent.opencode.OpenCodeBridgeTransport
import ai.antigem.desktop.profile.DesktopRoots
import ai.antigem.i18n.L
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** One skill bundled in a plugin, as reported by the bridge. */
internal data class DesktopExtensionSkill(
    val name: String,
    val title: String,
    val description: String,
    val path: String,
    val detailDir: String? = null,
)

/** Written as `.antigem-source.json` by the bridge for plugins installed from a GitHub repository. */
internal data class DesktopPluginSource(val repo: String, val ref: String, val path: String, val commit: String = "")

/** A plugin as returned by GET /api/custom-plugins (same schema as the Android app). */
internal data class DesktopPlugin(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val toolCount: Int = 0,
    val skillCount: Int = 0,
    val folderName: String = "",
    val permissions: List<String> = emptyList(),
    val isEnabled: Boolean = true,
    val dirPath: String = "",
    val iconPath: String = "",
    val source: DesktopPluginSource? = null,
    val location: Location = Location.INSTALLED,
    val skills: List<DesktopExtensionSkill> = emptyList(),
    val needsApproval: Boolean = false,
) {
    enum class Location { INSTALLED, BUNDLED, USER_FOLDER }

    companion object {
        fun fromJson(o: JSONObject) = DesktopPlugin(
            id = o.getString("id"),
            name = o.optString("name"),
            version = o.optString("version"),
            description = o.optString("description"),
            toolCount = o.optInt("toolCount"),
            skillCount = o.optInt("skillCount"),
            folderName = o.optString("folderName"),
            permissions = o.optJSONArray("permissions")?.strings().orEmpty(),
            isEnabled = o.optBoolean("isEnabled", true),
            dirPath = o.optString("dirPath"),
            iconPath = o.optString("iconPath"),
            source = o.optJSONObject("source")?.let {
                DesktopPluginSource(it.optString("repo"), it.optString("ref"), it.optString("path"), it.optString("commit"))
            },
            location = when (o.optString("location")) {
                "bundled" -> Location.BUNDLED
                "user_folder" -> Location.USER_FOLDER
                else -> Location.INSTALLED
            },
            skills = o.optJSONArray("skills")?.let { array ->
                (0 until array.length()).map { i ->
                    array.getJSONObject(i).let {
                        DesktopExtensionSkill(
                            it.optString("name"), it.optString("title"), it.optString("description"),
                            it.optString("path"), it.optString("detailDir").ifBlank { null },
                        )
                    }
                }
            }.orEmpty(),
            needsApproval = o.optBoolean("needsApproval", false),
        )
    }
}

/** A public GitHub repository holding plugin folders; [ref] is a branch or tag, blank for the default branch. */
internal data class DesktopPluginRepo(val owner: String, val name: String, val ref: String = "") {
    val slug get() = "$owner/$name"
    val label get() = if (ref.isBlank()) slug else "$slug@$ref"
}

/** One plugin a repository offers; [version] comes from the index or from its manifest. */
internal data class DesktopRepoPlugin(
    val path: String, val id: String, val name: String, val version: String, val description: String, val iconUrl: String,
    val owner: String = "", val upstream: String = "", val author: String = "",
)

/** What a repository plugin's manifest asks for, read by the bridge before an install. */
internal data class DesktopRepoPluginDetails(
    val id: String, val name: String, val version: String, val description: String, val author: String,
    val homepage: String, val license: String, val owner: String, val upstream: String,
    val permissions: List<String>, val hostPermissions: List<String>, val sites: List<String>,
    val tools: List<String>, val skills: List<String>?, val files: Int, val bytes: Long,
    val sourceUrl: String = "", val issuesUrl: String = "", val authorUrl: String = "",
)

internal data class DesktopRepoListing(val title: String, val plugins: List<DesktopRepoPlugin>, val fromIndex: Boolean)

/** Progress of a running repository install, polled from GET /repo/progress. */
internal data class DesktopRepoInstallProgress(
    val phase: String, val bytesDone: Long, val bytesTotal: Long, val filesDone: Int, val filesTotal: Int, val note: String = "",
) {
    val fraction: Float?
        get() = if (bytesTotal > 0 && phase in setOf("downloading", "extracting")) {
            (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
        } else null
}

/** Dotted numeric versions, matching the Android plugin screens. */
internal object DesktopPluginVersions {
    fun label(version: String) = if (version.isBlank()) L.browser.pluginRepositories.noVersion else "v" + version.removePrefix("v")

    fun compare(a: String, b: String): Int? {
        if (a.isBlank() || b.isBlank()) return null
        val x = a.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: return null }
        val y = b.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: return null }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }
}

/** Description of one manifest permission for the user, with [sensitive] ones called out. */
internal data class DesktopPermissionInfo(val title: String, val text: String, val sensitive: Boolean)

internal object DesktopPluginPermissions {
    private val ALL_SITES = setOf("<all_urls>", "*://*/*", "http://*/*", "https://*/*")

    fun isHost(p: String) = p.contains("://") || p == "<all_urls>"
    fun isAllSites(sites: Collection<String>) = sites.any { it in ALL_SITES }

    fun info(name: String): DesktopPermissionInfo = when (name) {
        "antigemFiles" -> DesktopPermissionInfo(L.desktopPlugins.permFilesTitle, L.desktopPlugins.permFilesText, true)
        "storage", "unlimitedStorage" -> DesktopPermissionInfo(L.settings.pluginDetails.permStorageTitle, L.settings.pluginDetails.permStorageText, false)
        "alarms" -> DesktopPermissionInfo(L.settings.pluginDetails.permAlarmsTitle, L.settings.pluginDetails.permAlarmsText, false)
        "downloads" -> DesktopPermissionInfo(L.settings.pluginDetails.permDownloadsTitle, L.settings.pluginDetails.permDownloadsText, false)
        "scripting" -> DesktopPermissionInfo(L.settings.pluginDetails.permScriptingTitle, L.settings.pluginDetails.permScriptingText, true)
        "debugger" -> DesktopPermissionInfo(L.settings.pluginDetails.permDebuggerTitle, L.settings.pluginDetails.permDebuggerText, true)
        "cookies" -> DesktopPermissionInfo(L.settings.pluginDetails.permCookiesTitle, L.settings.pluginDetails.permCookiesText, true)
        "tabs" -> DesktopPermissionInfo(L.settings.pluginDetails.permTabsTitle, L.settings.pluginDetails.permTabsText, false)
        "activeTab" -> DesktopPermissionInfo(L.settings.pluginDetails.permActiveTabTitle, L.settings.pluginDetails.permActiveTabText, false)
        else -> DesktopPermissionInfo(name, L.settings.pluginDetails.unknownPermission, false)
    }

    /** Permissions, host patterns and content-script pages an installed plugin currently asks for. */
    fun installedAsks(plugin: DesktopPlugin): Set<String> {
        val asks = plugin.permissions.toMutableSet()
        if (plugin.dirPath.isBlank()) return asks
        runCatching {
            val manifest = JSONObject(File(plugin.dirPath, "manifest.json").readText())
            manifest.optJSONArray("host_permissions")?.let { asks += it.strings() }
            manifest.optJSONArray("content_scripts")?.let { scripts ->
                for (i in 0 until scripts.length()) {
                    scripts.optJSONObject(i)?.optJSONArray("matches")?.let { asks += it.strings().map { "content:$it" } }
                }
            }
        }
        return asks
    }

    /** The details the user saw cover everything the installed plugin actually asks for. */
    fun approvedInDialog(installed: DesktopPlugin, shown: DesktopRepoPluginDetails): Boolean {
        if (shown.id != installed.id || shown.version != installed.version) return false
        return shown.permissions.containsAll(installed.permissions) &&
            shown.hostPermissions.containsAll(hostPermissions(installed)) &&
            shown.sites.containsAll(contentScriptSites(installed))
    }

    fun hostPermissions(plugin: DesktopPlugin): List<String> = runCatching {
        JSONObject(File(plugin.dirPath, "manifest.json").readText()).optJSONArray("host_permissions")?.strings().orEmpty()
    }.getOrDefault(emptyList())

    fun contentScriptSites(plugin: DesktopPlugin): List<String> = runCatching {
        val scripts = JSONObject(File(plugin.dirPath, "manifest.json").readText()).optJSONArray("content_scripts") ?: return@runCatching emptyList()
        (0 until scripts.length()).flatMap { i ->
            scripts.optJSONObject(i)?.optJSONArray("matches")?.strings().orEmpty()
        }.filter { it.isNotBlank() }.distinct().take(12)
    }.getOrDefault(emptyList())
}

/** Builds [DesktopRepoPluginDetails] from a plugin's manifest, optionally blending installed-plugin state. */
internal fun JSONObject.pluginDetails(installed: DesktopPlugin? = null): DesktopRepoPluginDetails {
    fun JSONObject.valuesOf(key: String) = optJSONArray(key)?.strings().orEmpty()
    val scripts = optJSONArray("content_scripts")
    val tools = optJSONArray("mcp_tools")
    val repo = installed?.source?.repo
    return DesktopRepoPluginDetails(
        id = optString("id"),
        name = optString("name"),
        version = optString("version"),
        description = optString("description"),
        author = optString("author"),
        license = optString("license"),
        owner = "",
        upstream = "",
        homepage = optString("homepage_url").takeIf { it.startsWith("https://") }.orEmpty(),
        permissions = (valuesOf("permissions") + installed?.permissions.orEmpty()).distinct(),
        hostPermissions = valuesOf("host_permissions"),
        sites = (0 until (scripts?.length() ?: 0)).flatMap { scripts?.optJSONObject(it)?.valuesOf("matches").orEmpty() }.distinct(),
        tools = (0 until (tools?.length() ?: 0)).mapNotNull { tools?.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) },
        skills = installed?.skills?.map { it.name },
        files = 0,
        bytes = 0,
        sourceUrl = if (repo.isNullOrBlank()) "" else "https://github.com/$repo",
    )
}

/** Reads the installed plugin's own folder for size, file count and manifest details. */
internal fun detailsForInstalled(plugin: DesktopPlugin): DesktopRepoPluginDetails {
    val root = File(plugin.dirPath)
    val manifest = runCatching { JSONObject(File(root, "manifest.json").readText()) }.getOrNull()
    val data = (manifest ?: JSONObject()).pluginDetails(plugin).copy(
        skills = plugin.skills.map { it.name }.takeIf { it.isNotEmpty() },
    )
    if (manifest == null || !root.isDirectory) return data
    var count = 0
    var size = 0L
    runCatching {
        root.walkTopDown().onEnter { it.canonicalFile == it.absoluteFile }
            .filter { it.isFile && it.canonicalFile == it.absoluteFile }
            .forEach { count++; size += it.length() }
    }
    return data.copy(files = count, bytes = size)
}

internal fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

/** Cancellation can arrive wrapped in an IllegalStateException when a composition leaves mid-request.
 * Such errors are an expected lifecycle event, never a plugin failure to show to the user. */
internal fun Throwable.isCancellation(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is CancellationException ||
            current.message?.contains("coroutine was canceled", ignoreCase = true) == true
        ) return true
        current = current.cause
    }
    return false
}

/** Typed HTTP client over the bridge's authenticated local OpenCode transport, for the /api/custom-plugins endpoints.
 * Shares the exact ZIP, repository, approval and skill contracts used by the Android app. */
internal class DesktopPluginClient(transport: OpenCodeBridgeTransport) {
    private val http = transport.httpClient.newBuilder().readTimeout(5, TimeUnit.MINUTES).build()
    private val base = transport.baseHttpUrl().trimEnd('/')
    private fun url(path: String) = base + "/api/custom-plugins/" + path

    private fun call(request: Request): String = http.newCall(request).execute().use { response ->
        val text = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val message = runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null }
            throw IllegalStateException(message ?: L.settings.extensions.transport(response.code))
        }
        text
    }

    private fun get(path: String) = call(Request.Builder().url(url(path)).get().build())
    private fun post(path: String, body: JSONObject = JSONObject()) =
        JSONObject(call(Request.Builder().url(url(path)).post(body.toString().toRequestBody(JSON)).build()))

    private fun zipBody(file: File) = object : okhttp3.RequestBody() {
        override fun contentType() = ZIP
        override fun writeTo(sink: okio.BufferedSink) {
            file.inputStream().use { sink.writeAll(it.source()) }
        }
    }

    suspend fun list(): List<DesktopPlugin> = withContext(Dispatchers.IO) {
        val array = JSONObject(get("")).getJSONArray("plugins")
        (0 until array.length()).map { DesktopPlugin.fromJson(array.getJSONObject(it)) }
    }

    suspend fun inspect(file: File): JSONObject = withContext(Dispatchers.IO) {
        JSONObject(call(Request.Builder().url(url("inspect")).post(zipBody(file)).build())).getJSONObject("manifest")
    }

    data class Installed(val plugin: DesktopPlugin, val replaced: Boolean)

    suspend fun install(file: File, folder: String, updateId: String?, asNew: Boolean): Installed = withContext(Dispatchers.IO) {
        val target = url("install").query(
            "folder" to folder,
            "update_id" to updateId.orEmpty(),
            "as_new" to asNew.toString(),
        )
        val body = JSONObject(call(Request.Builder().url(target).post(zipBody(file)).build()))
        Installed(DesktopPlugin.fromJson(body.getJSONObject("plugin")), body.optBoolean("replaced"))
    }

    suspend fun repoProgress(folder: String): DesktopRepoInstallProgress? = withContext(Dispatchers.IO) {
        val body = JSONObject(get("repo/progress".query("folder" to folder)))
        if (!body.optBoolean("active")) null else DesktopRepoInstallProgress(
            body.optString("phase"), body.optLong("bytes_done"), body.optLong("bytes_total"),
            body.optInt("files_done"), body.optInt("files_total"), body.optString("note"),
        )
    }

    suspend fun repoInstall(repo: String, path: String, folder: String, updateId: String?, asNew: Boolean): Installed = withContext(Dispatchers.IO) {
        val body = post("repo/install", JSONObject().put("repo", repo).put("path", path).put("folder", folder)
            .put("update_id", updateId.orEmpty()).put("as_new", asNew))
        Installed(DesktopPlugin.fromJson(body.getJSONObject("plugin")), body.optBoolean("replaced"))
    }

    suspend fun repoList(repo: String): DesktopRepoListing = withContext(Dispatchers.IO) {
        val body = post("repo/list", JSONObject().put("repo", repo))
        val plugins = body.optJSONArray("plugins") ?: JSONArray()
        DesktopRepoListing(body.optString("title"), (0 until plugins.length()).map { i ->
            plugins.getJSONObject(i).let {
                DesktopRepoPlugin(
                    it.getString("path"), it.optString("id"), it.optString("name"), it.optString("version"),
                    it.optString("description"), it.optString("iconUrl"), it.optString("owner"),
                    it.optString("upstream"), it.optString("author"),
                )
            }
        }, body.optBoolean("fromIndex"))
    }

    suspend fun repoDetails(repo: String, path: String): DesktopRepoPluginDetails = withContext(Dispatchers.IO) {
        val d = post("repo/details", JSONObject().put("repo", repo).put("path", path))
        DesktopRepoPluginDetails(
            d.optString("id"), d.optString("name"), d.optString("version"), d.optString("description"), d.optString("author"),
            d.optString("homepage"), d.optString("license"), d.optString("owner"), d.optString("upstream"),
            d.optJSONArray("permissions")?.strings().orEmpty(),
            d.optJSONArray("hostPermissions")?.strings().orEmpty(),
            d.optJSONArray("sites")?.strings().orEmpty(),
            d.optJSONArray("tools")?.strings().orEmpty(),
            if (d.isNull("skills")) null else d.optJSONArray("skills")?.strings().orEmpty(),
            d.optInt("files"), d.optLong("bytes"),
            d.optString("sourceUrl"), d.optString("issuesUrl"), d.optString("authorUrl"),
        )
    }

    suspend fun commit(folder: String) = withContext(Dispatchers.IO) { post("commit", JSONObject().put("folder", folder)); Unit }
    suspend fun restore(folder: String) = withContext(Dispatchers.IO) { runCatching { post("restore", JSONObject().put("folder", folder)) }; Unit }
    suspend fun remove(id: String, deleteData: Boolean) = withContext(Dispatchers.IO) {
        post("remove", JSONObject().put("id", id).put("delete_data", deleteData)); Unit
    }
    suspend fun setEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        post("set-enabled", JSONObject().put("id", id).put("enabled", enabled)); Unit
    }
    suspend fun approve(id: String): DesktopPlugin = withContext(Dispatchers.IO) {
        DesktopPlugin.fromJson(post("approve", JSONObject().put("id", id)).getJSONObject("plugin"))
    }
    suspend fun rename(id: String, folder: String): DesktopPlugin = withContext(Dispatchers.IO) {
        DesktopPlugin.fromJson(post("rename", JSONObject().put("id", id).put("folder", folder)).getJSONObject("plugin"))
    }

    /** Downloads the bridge's plugin ZIP to [target]. Returns the suggested filename when known. */
    suspend fun export(id: String, target: File): String? = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url("export").query("id" to id)).get().build()).execute().use { response: Response ->
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(response.body!!.string()).optString("error") }.getOrNull()?.ifBlank { null }
                throw IllegalStateException(message ?: L.settings.extensions.transport(response.code))
            }
            val suggested = Regex("filename=\"([^\"]+)\"").find(response.header("Content-Disposition").orEmpty())
                ?.groupValues?.get(1)?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val out = if (target.isDirectory) File(target, suggested ?: "$id.zip") else target
            out.parentFile?.mkdirs()
            response.body!!.byteStream().use { input -> out.outputStream().use { input.copyTo(it) } }
            if (target.isDirectory) suggested else out.name
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val ZIP = "application/zip".toMediaType()
        private fun String.query(vararg params: Pair<String, String>) =
            this + "?" + params.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }
    }
}

/** State of installed plugins, refreshed through the bridge. */
@Stable
internal class DesktopPluginManager {
    val plugins = mutableStateListOf<DesktopPlugin>()
    var lastError by mutableStateOf<String?>(null)
        private set

    suspend fun refresh(client: DesktopPluginClient) = withContext(Dispatchers.IO) {
        val list = client.list()
        withContext(Dispatchers.Main) {
            plugins.clear()
            plugins.addAll(list)
            lastError = null
        }
        list
    }
}

/**
 * User's plugin repositories and their lazy listings, persisted under `%LOCALAPPDATA%\AntiGem`.
 * Official repositories mirror the Android app's defaults and are each added once, in order.
 */
@Stable
internal object DesktopPluginRepositories {
    const val INDEX = "antigem-plugins.json"
    private const val NAME = "[A-Za-z0-9_.-]+"
    private val DEFAULT_REPOS = listOf(
        "antigem/antigem_plugins" to "default_repo_added_santoshkurmi",
        "dipeshkrydv/antigem_plugins" to "default_repo_added",
    )
    private val storePath get() = DesktopRoots.current().data.resolve("plugin-repositories.json")

    val repos = mutableStateListOf<DesktopPluginRepo>()
    val listings = mutableStateMapOf<String, DesktopRepoListing>()
    val errors = mutableStateMapOf<String, String>()
    val loading = mutableStateListOf<String>()
    var installProgress by mutableStateOf<DesktopRepoInstallProgress?>(null)
        private set

    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true
        val json = runCatching { JSONObject(Files.readString(storePath)) }.getOrNull()
        json?.optJSONArray("repos")?.let { array ->
            runCatching { repos.addAll((0 until array.length()).map { parse(array.getString(it)) }) }
        }
        DEFAULT_REPOS.forEachIndexed { index, (repo, addedKey) ->
            if (json?.optBoolean(addedKey, false) == true) return@forEachIndexed
            val official = parse(repo)
            if (repos.none { it.slug.equals(official.slug, ignoreCase = true) }) {
                repos.add(index.coerceAtMost(repos.size), official)
            }
            persist()
        }
        val official = DEFAULT_REPOS.map { it.first.lowercase() }
        val ordered = repos.sortedBy { official.indexOf(it.slug.lowercase()).let { if (it < 0) official.size else it } }
        if (ordered != repos.toList()) {
            repos.clear()
            repos.addAll(ordered)
            persist()
        }
    }

    /** Accepts `owner/repo`, `owner/repo@branch`, `https://github.com/owner/repo` and `…/tree/branch` URLs. */
    fun parse(input: String): DesktopPluginRepo {
        val text = input.trim().removeSuffix("/").removeSuffix(".git")
            .replace(Regex("^(https?://)?(www\\.)?github\\.com/"), "")
        val tree = Regex("^($NAME)/($NAME)/tree/(.+)$").find(text)
        val plain = Regex("^($NAME)/($NAME)(?:@(.+))?$").find(text)
        val match = tree ?: plain ?: throw IllegalArgumentException(L.settings.pluginRepositoriesTab.ownerRepoOwnerRepoBranchOr)
        val ref = match.groupValues[3]
        require(ref.isEmpty() || ref.none { it.isWhitespace() } && ref.split('/').none { it.isEmpty() || it == ".." }) {
            L.settings.extensions.badRef(ref)
        }
        return DesktopPluginRepo(match.groupValues[1], match.groupValues[2], ref)
    }

    fun add(repo: DesktopPluginRepo) {
        require(repos.none { it.label.equals(repo.label, ignoreCase = true) }) { L.settings.extensions.duplicate(repo.label) }
        repos.add(repo)
        persist()
    }

    fun replace(previous: DesktopPluginRepo, replacement: DesktopPluginRepo) {
        val index = repos.indexOf(previous)
        require(index >= 0) { L.settings.shell.unavailable }
        require(repos.none { it != previous && it.label.equals(replacement.label, ignoreCase = true) }) {
            L.settings.extensions.duplicate(replacement.label)
        }
        repos[index] = replacement
        listings.remove(previous.label)
        errors.remove(previous.label)
        persist()
    }

    fun remove(repo: DesktopPluginRepo) {
        repos.remove(repo)
        listings.remove(repo.label)
        errors.remove(repo.label)
        persist()
    }

    private fun persist() {
        val data = JSONObject().put("repos", JSONArray(repos.map { it.label }))
        DEFAULT_REPOS.forEach { (_, key) -> data.put(key, true) }
        runCatching {
            Files.createDirectories(storePath.parent)
            Files.writeString(storePath, data.toString(2))
        }
    }

    suspend fun refreshAll(client: DesktopPluginClient) = kotlinx.coroutines.coroutineScope {
        repos.toList().map { async { refresh(client, it) } }.awaitAll()
    }

    suspend fun refresh(client: DesktopPluginClient, repo: DesktopPluginRepo): Unit = withContext(Dispatchers.Main) {
        if (repo.label in loading) return@withContext
        loading.add(repo.label)
        try {
            val listing = try {
                client.repoList(repo.label)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo in repos) errors[repo.label] = e.message ?: L.browser.pluginRepositories.couldNotReadLabel(repo.label)
                return@withContext
            }
            if (repo !in repos) return@withContext
            listings[repo.label] = listing
            errors.remove(repo.label)
        } finally {
            loading.remove(repo.label)
        }
    }

    fun installedFor(repo: DesktopPluginRepo, plugin: DesktopRepoPlugin, installed: List<DesktopPlugin>): DesktopPlugin? =
        installed.firstOrNull { it.source?.repo.equals(repo.slug, ignoreCase = true) && it.source?.path == plugin.path }
            ?: plugin.id.takeIf { it.isNotBlank() }?.let { id -> installed.firstOrNull { it.id == id } }

    fun updateFor(extension: DesktopPlugin, installed: List<DesktopPlugin>): DesktopRepoPlugin? {
        val source = extension.source ?: return null
        val repo = repos.firstOrNull { it.slug.equals(source.repo, ignoreCase = true) && it.ref == source.ref } ?: return null
        val offered = listings[repo.label]?.plugins?.firstOrNull { it.path == source.path } ?: return null
        return offered.takeIf { (DesktopPluginVersions.compare(it.version, extension.version) ?: 0) > 0 }
    }

    /** Runs a repository install while polling the bridge's real download/extract progress. */
    suspend fun install(
        client: DesktopPluginClient,
        repo: DesktopPluginRepo,
        plugin: DesktopRepoPlugin,
        folder: String,
        updateId: String?,
        asNew: Boolean = false,
    ): DesktopPluginClient.Installed = kotlinx.coroutines.coroutineScope {
        withContext(Dispatchers.Main) { installProgress = DesktopRepoInstallProgress("listing", 0, 0, 0, 0) }
        val poller = launch(Dispatchers.IO) {
            while (isActive) {
                val p = try {
                    client.repoProgress(folder.trim())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                withContext(Dispatchers.Main) { installProgress = p ?: installProgress?.copy(phase = "starting") }
                delay(250)
            }
        }
        try {
            client.repoInstall(repo.label, plugin.path, folder.trim(), updateId, asNew)
        } finally {
            poller.cancel()
            withContext(Dispatchers.Main + NonCancellable) { installProgress = null }
        }
    }
}
