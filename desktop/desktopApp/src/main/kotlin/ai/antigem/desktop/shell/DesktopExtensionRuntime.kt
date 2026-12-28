package ai.antigem.desktop.shell

import ai.antigem.desktop.bridgeRequest
import ai.antigem.desktop.profile.DesktopOS
import ai.antigem.desktop.profile.DesktopRoots
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Progress and result of the desktop Node.js runtime / extension host used to run plugin tools and skills. */
internal data class DesktopExtensionRuntimeState(
    val nodeInstalled: Boolean = false,
    val nodeVersion: String = "",
    val installingNode: Boolean = false,
    val nodeProgress: Int = 0,
    val hostReady: Boolean = false,
    val syncing: Boolean = false,
    val error: String? = null,
)

/**
 * Owns the portable Node.js runtime download (through the Go bridge's `/api/node` endpoints) and the local
 * `extension-host.mjs` process on Windows. Enabled, approved plugins are loaded/unloaded through the host's
 * control API and their MCP servers are registered in OpenCode through the bridge (`/api/opencode/mcp`).
 *
 * Android does the same with its own bundled Node; this is the desktop counterpart, sharing
 * `browser-runtime/extension-host.mjs` and the bridge plugin folders (`~/extensions`).
 */
internal object DesktopExtensionRuntime {
    private const val HOST_PORT = 8865
    private const val HOST_BRIDGE_PORT = 1234
    // Must match agy_ide_bridge/pkg/noderuntime.NodeVersion: rea-agents@latest requires Node.js 24.22.1+.
    private const val NODE_VERSION = "24.24.0"
    private const val MIN_NODE_VERSION = "24.24.0"
    private val RUNTIME_FILES = listOf(
        "browser-api.mjs",
        "chrome-api.mjs",
        "chrome-polyfill.mjs",
        "devtools.mjs",
        "extension-host.mjs",
        "skills.mjs",
    )

    var state by mutableStateOf(DesktopExtensionRuntimeState())
        private set

    private val mutex = Mutex()
    private var scope: CoroutineScope? = null
    private var roots: DesktopRoots? = null
    private var baseUrl: () -> String? = { null }
    private var token: () -> String? = { null }
    private var deviceId: String = ""
    private var process: Process? = null
    private val fingerprints = mutableMapOf<String, String>()
    private var logFile: Path? = null

    fun bind(scope: CoroutineScope, roots: DesktopRoots, baseUrl: () -> String?, token: () -> String?) {
        this.scope = scope
        this.roots = roots
        this.baseUrl = baseUrl
        this.token = token
        deviceId = loadDeviceId(roots)
        logFile = roots.data.resolve("logs").resolve("extension-host.log")
        state = state.copy(nodeInstalled = nodeExe(roots) != null)
    }

    fun close() {
        val current = process
        process = null
        fingerprints.clear()
        state = state.copy(hostReady = false, syncing = false)
        if (current != null) {
            runCatching {
                if (current.isAlive) {
                    current.destroy()
                    if (!current.waitFor(1, TimeUnit.SECONDS)) current.destroyForcibly()
                }
            }
        }
    }

    /** Schedules a sync (plugins load/unload/reload and MCP registration) without blocking the caller. */
    fun sync(client: DesktopPluginClient, forceReload: Set<String> = emptySet()) {
        val launchScope = scope ?: return
        launchScope.launch {
            mutex.withLock { runSync(client, forceReload) }
        }
    }

    fun retry(client: DesktopPluginClient) {
        state = state.copy(error = null)
        sync(client)
    }

    private suspend fun runSync(client: DesktopPluginClient, forceReload: Set<String>) = withContext(Dispatchers.IO) {
        try {
            state = state.copy(syncing = true, error = null)
            val plugins = try {
                client.list()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = state.copy(syncing = false, error = e.message)
                return@withContext
            }
            val node = nodeExe(requireRoots())
            if (node != null && (state.nodeVersion.isBlank() || !state.nodeInstalled)) {
                state = state.copy(nodeInstalled = true, nodeVersion = nodeVersion(node))
            }
            val wanted = plugins.filter { it.isEnabled && !it.needsApproval && it.dirPath.isNotBlank() }
            val errors = mutableListOf<String>()
            if (wanted.isEmpty()) {
                if (hostHealthy()) {
                    runCatching {
                        val loaded = loadedExtensions()
                        loaded.keys.forEach { id ->
                            runCatching { hostCall("POST", "/extension/unload", JSONObject().put("id", id)) }
                        }
                        fingerprints.clear()
                    }
                }
                removeManagedMcp(emptyMap(), errors)
                state = state.copy(
                    syncing = false,
                    hostReady = hostHealthy(),
                    error = errors.firstOrNull(),
                )
                return@withContext
            }
            ensureHost()
            reconcileHost(wanted, forceReload, errors)
            val readyIds = runCatching { loadedExtensions().keys }.getOrDefault(emptySet())
            reconcileMcp(wanted.filter { it.id in readyIds }, errors)
            state = state.copy(
                syncing = false,
                hostReady = true,
                error = errors.firstOrNull(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            state = state.copy(syncing = false, error = e.message ?: e.javaClass.simpleName)
        }
    }

    // ---- Node.js runtime ----

    private fun nodeExe(roots: DesktopRoots = requireRoots()): Path? {
        if (DesktopOS.current() == DesktopOS.WINDOWS) {
            val tools = roots.data.resolve("tools")
            val pinned = listOf(
                tools.resolve("node-v$NODE_VERSION").resolve("node.exe"),
                tools.resolve("node-v$NODE_VERSION").resolve("bin").resolve("node.exe"),
            ).firstOrNull { Files.isRegularFile(it) }
            if (pinned != null) return pinned
            val versioned = runCatching {
                val dirs = ArrayList<Path>()
                Files.newDirectoryStream(tools).use { stream ->
                    for (entry in stream) {
                        if (Files.isDirectory(entry) && entry.fileName.toString().startsWith("node-v")) dirs.add(entry)
                    }
                }
                dirs.sortedByDescending { it.fileName.toString() }
                    .flatMap { dir -> listOf(dir.resolve("node.exe"), dir.resolve("bin").resolve("node.exe")) }
                    .filter { Files.isRegularFile(it) }
            }.getOrDefault(emptyList())
            versioned.firstOrNull { nodeVersionOk(it) }?.let { return it }
            // Legacy tools/node (22.11.0 in 1.0.11–1.0.13): only use it if it is already new enough.
            val legacy = listOf(
                tools.resolve("node").resolve("node.exe"),
                tools.resolve("node").resolve("bin").resolve("node.exe"),
            ).firstOrNull { Files.isRegularFile(it) && nodeVersionOk(it) }
            if (legacy != null) return legacy
            return null
        }
        val path = System.getenv("PATH").orEmpty()
        for (dir in path.split(File.pathSeparator)) {
            if (dir.isBlank()) continue
            val candidate = File(dir, "node")
            if (candidate.isFile && candidate.canExecute()) return candidate.toPath()
        }
        return null
    }

    private fun nodeVersionOk(exe: Path): Boolean = versionAtLeast(nodeVersion(exe), MIN_NODE_VERSION)

    private fun versionParts(value: String): List<Int>? {
        val clean = value.trim().removePrefix("v")
        val parts = clean.split(".")
        if (parts.size < 3) return null
        val out = ArrayList<Int>(3)
        for (i in 0 until 3) {
            val digits = parts[i].takeWhile { it.isDigit() }
            val number = digits.toIntOrNull() ?: return null
            out += number
        }
        return out
    }

    private fun versionAtLeast(value: String, minimum: String): Boolean {
        val a = versionParts(value) ?: return false
        val b = versionParts(minimum) ?: return false
        for (i in 0 until 3) {
            if (a[i] != b[i]) return a[i] > b[i]
        }
        return true
    }

    private suspend fun ensureNode() {
        val root = requireRoots()
        val existing = nodeExe(root)
        if (existing != null) {
            val version = nodeVersion(existing).ifBlank { state.nodeVersion }
            state = state.copy(nodeInstalled = true, nodeVersion = version, installingNode = false)
            return
        }
        val base = baseUrl() ?: throw IllegalStateException("The local bridge is not attached")
        val secret = token() ?: throw IllegalStateException("The local bridge token is unavailable")
        state = state.copy(installingNode = true, nodeProgress = 0, error = null)
        val started = bridgeRequest("POST", "$base/api/node/install", secret, 10000)
        if (started != null && !started.optBoolean("success", true)) {
            throw IllegalStateException(started.optString("error").ifBlank { "Could not start the Node.js download" })
        }
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(32)
        while (System.nanoTime() < deadline) {
            val status = bridgeRequest("GET", "$base/api/node/status", secret, 6000)
            if (status != null) {
                if (status.optBoolean("installed", false)) {
                    state = state.copy(
                        nodeInstalled = true,
                        nodeVersion = status.optString("version"),
                        installingNode = false,
                        nodeProgress = 100,
                    )
                    return
                }
                val progress = status.optJSONObject("progress")?.optInt("percent", 0) ?: state.nodeProgress
                state = state.copy(installingNode = true, nodeProgress = progress.coerceIn(0, 100))
                if (!status.optBoolean("installing", false) && status.optString("error").isNotBlank()) {
                    throw IllegalStateException(status.optString("error"))
                }
            }
            delay(400)
        }
        state = state.copy(installingNode = false)
        throw IllegalStateException("Timed out waiting for the Node.js download")
    }

    private fun nodeVersion(exe: Path): String = runCatching {
        val proc = ProcessBuilder(exe.toString(), "--version").redirectErrorStream(true).start()
        if (!proc.waitFor(3, TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            return@runCatching ""
        }
        proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    }.getOrDefault("")

    // ---- Extension host process ----

    private suspend fun ensureHost() {
        val root = requireRoots()
        val current = process
        if (current != null && current.isAlive && hostHealthy(requireReady = true)) {
            state = state.copy(hostReady = true)
            return
        }
        if (current != null && current.isAlive) {
            current.destroy()
            if (!current.waitFor(2, TimeUnit.SECONDS)) current.destroyForcibly()
        }
        process = null
        ensureNode()
        // A host left behind by a previous run (or an earlier failed start) may still hold port 8865:
        // stop it before launching a fresh host owned by this app so its parent watch uses our PID.
        killStaleHosts()
        val node = nodeExe(root) ?: throw IllegalStateException("Node.js is not installed")
        copyRuntimeFiles(root)
        // The host's --root matches the bridge's bundled/state folder (home/.antigem/browser-extensions on non-Android),
        // so per-plugin storage is shared. Installed plugins are loaded one by one from the bridge's approved list.
        val bridgeHome = Path.of(System.getProperty("user.home")).resolve(".antigem")
        val extensionsDir = bridgeHome.resolve("browser-extensions")
        Files.createDirectories(extensionsDir)
        val script = root.data.resolve("browser-runtime").resolve("extension-host.mjs")
        val log = root.data.resolve("logs").resolve("extension-host.log")
        logFile = log
        Files.createDirectories(log.parent)
        val base = baseUrl() ?: "http://127.0.0.1:$HOST_BRIDGE_PORT"
        val builder = ProcessBuilder(
            node.toString(),
            "--experimental-vm-modules",
            script.toString(),
            "--serve",
            "--port", HOST_PORT.toString(),
            "--root", extensionsDir.toString(),
            "--device-id", deviceId,
            "--bridge-url", base,
        )
        builder.directory(root.data.toFile())
        builder.redirectErrorStream(true)
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
        val env = builder.environment()
        env["AGY_DEVICE_ID"] = deviceId
        env["AGY_BRIDGE_URL"] = base
        env["AGY_PARENT_PID"] = ProcessHandle.current().pid().toString()
        env["HOME"] = System.getProperty("user.home") ?: env["HOME"].orEmpty()
        env["ANTIGEM_HOST_PLATFORM"] = when (DesktopOS.current()) {
            DesktopOS.WINDOWS -> "win"
            DesktopOS.MAC -> "mac"
            DesktopOS.LINUX -> "linux"
        }
        val started = builder.start()
        process = started
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            if (hostHealthy(requireReady = true)) {
                state = state.copy(hostReady = true)
                return
            }
            if (!started.isAlive) {
                process = null
                throw IllegalStateException("The extension host exited: ${logTail(log)}")
            }
            delay(200)
        }
        if (started.isAlive) started.destroy()
        process = null
        throw IllegalStateException("The extension host did not start: ${logTail(log)}")
    }

    private fun killStaleHosts() {
        val self = ProcessHandle.current().pid()
        runCatching {
            ProcessHandle.allProcesses().forEach { handle ->
                if (handle.pid() == self) return@forEach
                val command = runCatching { handle.info().commandLine().orElse("") }.getOrDefault("")
                if (!command.contains("extension-host.mjs") || !command.contains(HOST_PORT.toString())) return@forEach
                if (!handle.isAlive) return@forEach
                handle.destroy()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (handle.isAlive && System.nanoTime() < deadline) Thread.sleep(50)
                if (handle.isAlive) handle.destroyForcibly()
            }
        }
    }

    private fun copyRuntimeFiles(root: DesktopRoots) {
        val target = root.data.resolve("browser-runtime")
        Files.createDirectories(target)
        for (name in RUNTIME_FILES) {
            val stream = DesktopExtensionRuntime::class.java.classLoader?.getResourceAsStream("browser-runtime/$name")
                ?: error("Missing bundled runtime file $name")
            val bytes = stream.use { it.readBytes() }
            val out = target.resolve(name)
            val current = if (Files.isRegularFile(out)) runCatching { Files.readAllBytes(out) }.getOrNull() else null
            if (current == null || !current.contentEquals(bytes)) Files.write(out, bytes)
        }
    }

    private fun hostHealthy(requireReady: Boolean = false): Boolean = runCatching {
        val text = hostRequestText("GET", "/health", null, 800)
        val info = JSONObject(text)
        info.optString("status") == "ok" && (!requireReady || info.optBoolean("ready", false))
    }.getOrDefault(false)

    private fun loadedExtensions(): Map<String, String> {
        val array = JSONArray(hostRequestText("GET", "/extensions", null, 5000))
        val out = LinkedHashMap<String, String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (item.optBoolean("enabled", true)) out[item.optString("id")] = item.optString("dir")
        }
        return out
    }

    private fun hostCall(method: String, path: String, body: JSONObject? = null, timeoutMs: Int = 10000): JSONObject {
        val text = hostRequestText(method, path, body, timeoutMs)
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun hostRequestText(method: String, path: String, body: JSONObject?, timeoutMs: Int): String {
        val connection = URI.create("http://127.0.0.1:$HOST_PORT$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("X-Device-Id", deviceId)
            if (body != null || method == "POST") {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write((body ?: JSONObject()).toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val message = runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "HTTP $code"
                throw IllegalStateException(message)
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun reconcileHost(wanted: List<DesktopPlugin>, forceReload: Set<String>, errors: MutableList<String>) {
        val loaded = loadedExtensions()
        val wantedIds = wanted.map { it.id }.toSet()
        // Unload plugins that are disabled, unapproved, removed or no longer known to the bridge.
        for (id in loaded.keys) {
            if (id !in wantedIds) {
                runCatching { hostCall("POST", "/extension/unload", JSONObject().put("id", id)) }
                    .onFailure { errors += it.message ?: "unload $id" }
                fingerprints.remove(id)
            }
        }
        for (plugin in wanted) {
            val id = plugin.id
            val dir = plugin.dirPath
            val loadedDir = loaded[id]
            val fingerprint = "${plugin.version}|$dir|${File(dir, "manifest.json").lastModified()}"
            try {
                when {
                    loadedDir == null -> {
                        hostCall("POST", "/extension/load", JSONObject().put("dir", dir))
                        fingerprints[id] = fingerprint
                    }
                    !samePath(loadedDir, dir) -> {
                        hostCall("POST", "/extension/unload", JSONObject().put("id", id))
                        hostCall("POST", "/extension/load", JSONObject().put("dir", dir))
                        fingerprints[id] = fingerprint
                    }
                    id in forceReload || fingerprints[id] != fingerprint -> {
                        hostCall("POST", "/extension/reload", JSONObject().put("id", id))
                        fingerprints[id] = fingerprint
                    }
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                errors += "${plugin.name.ifBlank { id }}: ${e.message}"
            }
        }
    }

    private fun samePath(a: String, b: String): Boolean {
        val x = runCatching { File(a).canonicalPath }.getOrDefault(File(a).absolutePath)
        val y = runCatching { File(b).canonicalPath }.getOrDefault(File(b).absolutePath)
        return if (DesktopOS.current() == DesktopOS.WINDOWS) x.equals(y, ignoreCase = true) else x == y
    }

    // ---- OpenCode MCP registration ----

    fun mcpServerName(id: String): String =
        if (id == "google-flow") "google_flow_mcp"
        else "extension_" + id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(54).ifBlank { "plugin" }

    private fun reconcileMcp(wanted: List<DesktopPlugin>, errors: MutableList<String>) {
        val desired = LinkedHashMap<String, String>()
        for (plugin in wanted) {
            if (plugin.toolCount > 0 || plugin.skillCount > 0) desired[mcpServerName(plugin.id)] = plugin.id
        }
        val base = baseUrl()
        val secret = token()
        if (base == null || secret == null) return
        val body = bridgeRequest("GET", "$base/api/opencode/mcp", secret, 8000)
        val servers = body?.optJSONObject("servers") ?: JSONObject()
        val managedPrefix = "http://127.0.0.1:$HOST_PORT/mcp"
        for ((name, pluginId) in desired) {
            val url = "$managedPrefix?extension=" + URLEncoder.encode(pluginId, "UTF-8").replace("+", "%20")
            val existing = servers.optJSONObject(name)
            val currentUrl = existing?.optString("url").orEmpty()
            val currentDevice = existing?.optJSONObject("headers")?.optString("X-Device-Id").orEmpty()
            if (existing == null || existing.optString("type") != "remote" || currentUrl != url || currentDevice != deviceId) {
                val payload = JSONObject()
                    .put("type", "remote")
                    .put("url", url)
                    .put("headers", JSONObject().put("X-Device-Id", deviceId))
                val response = bridgeRequest("PUT", "$base/api/opencode/mcp/$name", secret, 15000, payload.toString())
                if (response == null || !response.optBoolean("success", true)) {
                    errors += "MCP $name: " + (response?.optString("error")?.ifBlank { "no response" } ?: "no response")
                }
            }
        }
        val names = servers.keys()
        while (names.hasNext()) {
            val name = names.next().toString()
            if (name in desired) continue
            val existing = servers.optJSONObject(name) ?: continue
            if (!existing.optString("url").startsWith(managedPrefix)) continue
            bridgeRequest("DELETE", "$base/api/opencode/mcp/$name", secret, 15000)
        }
    }

    private fun removeManagedMcp(desired: Map<String, String>, errors: MutableList<String>) {
        val base = baseUrl() ?: return
        val secret = token() ?: return
        val body = bridgeRequest("GET", "$base/api/opencode/mcp", secret, 8000) ?: return
        val servers = body.optJSONObject("servers") ?: return
        val managedPrefix = "http://127.0.0.1:$HOST_PORT/mcp"
        val names = servers.keys()
        while (names.hasNext()) {
            val name = names.next().toString()
            if (name in desired) continue
            val existing = servers.optJSONObject(name) ?: continue
            if (!existing.optString("url").startsWith(managedPrefix)) continue
            val response = bridgeRequest("DELETE", "$base/api/opencode/mcp/$name", secret, 15000)
            if (response == null || !response.optBoolean("success", true)) {
                errors += "MCP $name: could not remove"
            }
        }
    }

    // ---- Helpers ----

    private fun requireRoots(): DesktopRoots = roots ?: error("Extension runtime is not initialized")

    private fun loadDeviceId(root: DesktopRoots): String {
        val file = root.config.resolve("extension-device-id.txt")
        val existing = runCatching { Files.readString(file).trim() }.getOrNull()
        if (!existing.isNullOrBlank() && existing.matches(Regex("[A-Za-z0-9_-]{8,64}"))) return existing
        val created = UUID.randomUUID().toString().replace("-", "")
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(file, created)
        }
        return created
    }

    private fun logTail(log: Path): String = runCatching {
        if (!Files.isRegularFile(log)) return@runCatching ""
        Files.readAllLines(log).takeLast(20).joinToString("\n").takeLast(1200)
    }.getOrDefault("")
}
