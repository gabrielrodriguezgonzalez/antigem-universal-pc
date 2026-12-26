package ai.antigem.desktop

import ai.antigem.data.remote.core.BridgeProtocol
import ai.antigem.desktop.profile.Access
import ai.antigem.desktop.profile.DesktopOS
import ai.antigem.desktop.profile.DesktopRoots
import ai.antigem.desktop.profile.Preferences
import ai.antigem.desktop.profile.ProfileId
import ai.antigem.desktop.profile.ProfileRef
import ai.antigem.desktop.shell.AttachTarget
import ai.antigem.desktop.shell.Placement
import ai.antigem.desktop.transport.HubMode
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Startup state of the bundled Go bridge that Windows launches automatically. */
internal sealed interface LocalBridgeState {
    data object Idle : LocalBridgeState
    data object Starting : LocalBridgeState
    data class Running(val external: Boolean) : LocalBridgeState
    data class Failed(val reason: Reason, val detail: String? = null) : LocalBridgeState

    enum class Reason { NOT_FOUND, UNSUPPORTED, INCOMPATIBLE, DID_NOT_START }
}

/**
 * Owns the bundled `agy_ide_bridge.exe` process on Windows.
 *
 * The bridge authenticates with the 12-character token in `~/.antigem_bridge/csrf_token.txt` (the same file the Go
 * binary reads when started without `--token`). The token is never written to logs or command-line arguments.
 * A bridge already listening on the loopback port is reused instead of spawning a second one; only a process started
 * here is stopped when the app closes.
 */
internal class LocalBridgeManager(
    private val roots: DesktopRoots,
    private val expectedVersion: String,
    private val home: Path = Path.of(System.getProperty("user.home")),
    private val env: Map<String, String> = System.getenv(),
    private val os: DesktopOS = DesktopOS.current(),
    private val resourcesDir: Path? = System.getProperty("compose.application.resources.dir")
        ?.takeIf { it.isNotBlank() }?.let { Path.of(it) },
    private val bridgePort: Int = 1234,
    private val hubPort: Int = 1235,
) : AutoCloseable {
    private val tokenFile = home.resolve(".antigem_bridge").resolve("csrf_token.txt")
    private val logFile = roots.data.resolve("logs").resolve("bridge.log")
    private val lock = Mutex()
    private val mutable = MutableStateFlow<LocalBridgeState>(LocalBridgeState.Idle)
    val state: StateFlow<LocalBridgeState> = mutable.asStateFlow()
    @Volatile private var token: String? = null
    @Volatile private var owned: Process? = null
    @Volatile private var closed = false

    /**
     * Starts the bundled bridge unless a compatible one is already answering on the loopback port.
     * Returns true when `/api/health` confirmed the expected bridge version.
     */
    suspend fun ensureStarted(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (closed) return@withLock false
            if (os != DesktopOS.WINDOWS) {
                mutable.value = LocalBridgeState.Failed(LocalBridgeState.Reason.UNSUPPORTED)
                return@withLock false
            }
            if (mutable.value is LocalBridgeState.Running && compatibleBridge(healthInfo())) {
                return@withLock true
            }
            mutable.value = LocalBridgeState.Starting

            val secret = try {
                resolveToken()
            } catch (e: Exception) {
                mutable.value = LocalBridgeState.Failed(LocalBridgeState.Reason.DID_NOT_START, e.message)
                return@withLock false
            }
            token = secret

            val existing = healthInfo()
            if (existing != null) {
                if (compatibleBridge(existing)) {
                    mutable.value = LocalBridgeState.Running(external = true)
                    return@withLock true
                }
                // A bridge left over from another installation/version: ask it to exit through its authenticated
                // endpoint and start the bundled one. Never kill a process we did not start.
                shutdown(secret)
                if (!waitUntilStopped(2500)) {
                    mutable.value = LocalBridgeState.Failed(LocalBridgeState.Reason.INCOMPATIBLE)
                    return@withLock false
                }
            }

            val binary = bridgeBinary()
            if (binary == null) {
                mutable.value = LocalBridgeState.Failed(LocalBridgeState.Reason.NOT_FOUND)
                return@withLock false
            }

            try {
                Files.createDirectories(logFile.parent)
                val builder = ProcessBuilder(
                    binary.toString(),
                    "--no-hub", "--no-claude", "--no-codex", "--no-dsh", "--no-proxy-headers",
                    "--port", bridgePort.toString(),
                    "--hub-port", hubPort.toString(),
                )
                builder.directory(home.toFile())
                builder.redirectErrorStream(true)
                builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()))
                val process = builder.start()
                owned = process

                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                while (System.nanoTime() < deadline) {
                    if (closed) {
                        stopOwned()
                        return@withLock false
                    }
                    val info = healthInfo()
                    if (compatibleBridge(info)) {
                        mutable.value = LocalBridgeState.Running(external = false)
                        return@withLock true
                    }
                    if (!process.isAlive) {
                        owned = null
                        mutable.value = LocalBridgeState.Failed(LocalBridgeState.Reason.DID_NOT_START, logTail())
                        return@withLock false
                    }
                    delay(200)
                }
                stopOwned()
                mutable.value = LocalBridgeState.Failed(LocalBridgeState.Reason.DID_NOT_START, logTail())
                false
            } catch (e: Exception) {
                stopOwned()
                mutable.value = LocalBridgeState.Failed(LocalBridgeState.Reason.DID_NOT_START, e.message)
                false
            }
        }
    }

    /** A fresh copy of the bridge token for [ai.antigem.desktop.shell.WorkspaceController.attach]; caller wipes it. */
    fun attachToken(): ByteArray? {
        val value = token ?: return null
        if (value.length != BridgeProtocol.TOKEN_LENGTH) return null
        return value.toByteArray(Charsets.US_ASCII)
    }

    /** Raw token for loopback requests to the bridge itself (OpenCode installer). Callers keep it in memory only. */
    internal fun controlToken(): String? = token

    internal val serviceBase: String get() = "http://127.0.0.1:$bridgePort"

    internal fun port(): Int = bridgePort

    override fun close() {
        if (closed) return
        closed = true
        stopOwned()
    }

    private fun bridgeBinary(): Path? {
        val candidates = buildList {
            resourcesDir?.let { add(it.resolve("agy_ide_bridge.exe")) }
            env["LOCALAPPDATA"]?.let { add(Path.of(it, "AntiGem", "tools", "agy_ide_bridge.exe")) }
        }
        return candidates.firstOrNull { Files.isRegularFile(it) }
    }

    private fun healthInfo(): JSONObject? = try {
        val body = request("GET", "$serviceBase/api/health", null, 1200)
        if (body == null) null else JSONObject(body).takeIf { it.optString("status") == "ok" }
    } catch (_: Exception) {
        null
    }

    private fun compatibleBridge(info: JSONObject?): Boolean =
        info != null &&
            info.optString("version") == expectedVersion &&
            info.optString("pc_abi") == EXPECTED_PC_BRIDGE_ABI

    private fun shutdown(secret: String) {
        try {
            request("POST", "$serviceBase/api/shutdown", secret, 1500)
        } catch (_: Exception) {
            // The bridge may already be gone.
        }
    }

    private fun waitUntilStopped(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (healthInfo() == null) return true
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return healthInfo() == null
    }

    @Synchronized
    private fun stopOwned() {
        val process = owned ?: return
        owned = null
        if (!process.isAlive) return
        val secret = token
        if (secret != null && healthInfo() != null) {
            shutdown(secret)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500)
            while (process.isAlive && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(75)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        if (process.isAlive) {
            process.destroy()
            try {
                if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                process.destroyForcibly()
            }
        }
    }

    private fun resolveToken(): String {
        val existing = runCatching { Files.readString(tokenFile).trim() }.getOrNull()
        if (existing != null && validToken(existing)) return existing
        val random = SecureRandom()
        val created = buildString {
            repeat(BridgeProtocol.TOKEN_LENGTH) { append(TOKEN_ALPHABET[random.nextInt(TOKEN_ALPHABET.length)]) }
        }
        try {
            Files.createDirectories(tokenFile.parent)
            Files.writeString(
                tokenFile, created,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE,
            )
            if ("posix" in tokenFile.fileSystem.supportedFileAttributeViews()) {
                Files.setPosixFilePermissions(tokenFile, PosixFilePermissions.fromString("rw-------"))
            }
        } catch (e: IOException) {
            throw IOException("Could not store the bridge token", e)
        }
        return created
    }

    private fun validToken(value: String) =
        value.length == BridgeProtocol.TOKEN_LENGTH && value.all { it in TOKEN_ALPHABET }

    private fun logTail(): String? = runCatching {
        if (!Files.isRegularFile(logFile)) return@runCatching null
        val text = Files.readAllLines(logFile).takeLast(40).joinToString("\n").replace(ANSI, "").trim()
        text.takeIf { it.isNotEmpty() }?.takeLast(1200)
    }.getOrNull()

    private companion object {
        const val TOKEN_ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz"
        // Must match the pc_abi value returned by the Go bridge's /api/health (new GitHub endpoints/behaviour).
        const val EXPECTED_PC_BRIDGE_ABI = "2"
        val ANSI = Regex("\u001B\\[[0-9;]*m")
    }
}

/**
 * Minimal loopback JSON request against the bridge. Returns the response body for 2xx answers and null otherwise.
 * [token] adds the bridge's framed auth header; health endpoints leave it null.
 */
internal fun bridgeRequest(
    method: String,
    url: String,
    token: String?,
    timeoutMs: Int = 2500,
    body: String = "{}",
): JSONObject? {
    val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
    try {
        connection.requestMethod = method
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        if (token != null) connection.setRequestProperty(BridgeProtocol.framedHeader(token), "1")
        if (method == "POST" || method == "PUT") {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = connection.responseCode
        if (code !in 200..299) return null
        val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    } finally {
        connection.disconnect()
    }
}

private fun request(method: String, url: String, token: String?, timeoutMs: Int): String? {
    val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
    try {
        connection.requestMethod = method
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        if (token != null) connection.setRequestProperty(BridgeProtocol.framedHeader(token), "1")
        if (method == "POST") {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
        }
        val code = connection.responseCode
        if (code !in 200..299) return null
        return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    } finally {
        connection.disconnect()
    }
}

private fun loopbackFingerprint(bridgePort: Int, hubPort: Int): String = HexFormat.of().formatHex(
    MessageDigest.getInstance("SHA-256").digest(
        "http://127.0.0.1:$bridgePort/\nhttp://127.0.0.1:$hubPort/".toByteArray(Charsets.UTF_8)
    )
)

/**
 * Picks the attach target for the automatic local bridge.
 *
 * - Never overrides a saved peer: that keeps the Connections workbench (and the linked Device Link peer).
 * - Reuses the saved loopback profile from Preferences (keeping history and the stored credential record) when it
 *   matches the standard ports, otherwise allocates a new profile on explicit first connection.
 */
internal suspend fun resolveAutoLocalTarget(
    preferences: Preferences,
    placement: Placement,
    bridgePort: Int = 1234,
    hubPort: Int = 1235,
): AttachTarget.Local? {
    val fingerprint = loopbackFingerprint(bridgePort, hubPort)
    suspend fun localTarget(ref: ProfileRef): AttachTarget.Local? {
        val record = when (val read = preferences.profile(ref).read()) {
            is Access.Ready -> read.value.preferences
            is Access.Problem -> return null
        }
        if (record.owner.environment.value != LOOPBACK_ENVIRONMENT) return null
        if (record.endpointFingerprint != fingerprint) return null
        return AttachTarget.Local(
            ref.id, bridgePort, hubPort, create = false, mode = HubMode.HTTP2, expected = record.endpoint,
        )
    }
    fun fresh() = AttachTarget.Local(ProfileId.new(), bridgePort, hubPort, create = true, mode = HubMode.HTTP2)

    val placedProfile = placement.profile
    if (placedProfile != null) {
        if (placement.peer != null) return null
        val ref = ProfileRef(placedProfile)
        return when (val read = preferences.profile(ref).read()) {
            is Access.Ready -> localTarget(ref) ?: fresh()
            Access.Problem.MISSING -> fresh()
            is Access.Problem -> null
        }
    }
    val saved = when (val result = preferences.savedConnections(includePeers = false)) {
        is Access.Ready -> result.value
        is Access.Problem -> emptyList()
    }
    for (ref in saved) {
        val target = localTarget(ref)
        if (target != null) return target
    }
    return fresh()
}

private const val LOOPBACK_ENVIRONMENT = "desktop-loopback"
