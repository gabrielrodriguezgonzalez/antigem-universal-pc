package ai.antigem.desktop

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Progress of the one-time OpenCode CLI download and server start performed through the local bridge. */
internal sealed interface OpenCodeState {
    data object Idle : OpenCodeState
    data object Checking : OpenCodeState
    data class Installing(val progress: String? = null) : OpenCodeState
    data class Ready(val version: String?, val running: Boolean, val message: String? = null) : OpenCodeState
    data class Failed(val message: String) : OpenCodeState
}

/**
 * Talks to the local bridge's OpenCode routes:
 * `GET /api/opencode/status`, `GET /api/opencode/cli/job`, `POST /api/opencode/cli/install`, `POST /api/opencode/start`.
 *
 * Only the bundled loopback bridge is controlled here. The bridge token never leaves this process except in the
 * framed auth header; no user-facing text includes it.
 */
internal class OpenCodeProvisioner(
    private val scope: CoroutineScope,
    private val baseUrl: () -> String,
    private val token: () -> String?,
) {
    private val mutable = MutableStateFlow<OpenCodeState>(OpenCodeState.Idle)
    val state: StateFlow<OpenCodeState> = mutable.asStateFlow()
    private var job: Job? = null
    @Volatile private var automaticRunDone = false

    /**
     * Checks status and, when needed, installs OpenCode (~250 MB) and starts its server.
     * Runs at most once automatically; the UI calls [retry] after a failure.
     */
    fun ensureReady() {
        if (automaticRunDone || job?.isActive == true) return
        automaticRunDone = true
        job = scope.launch(Dispatchers.IO) { run() }
    }

    /** User-requested retry: cancels a stuck check and runs the whole flow again. */
    fun retry() {
        automaticRunDone = true
        job?.cancel()
        job = scope.launch(Dispatchers.IO) { run() }
    }

    /** Lets the automatic check run again after the local bridge was restarted. */
    fun resetAutomatic() {
        automaticRunDone = false
    }

    /** Restarts a running OpenCode server (e.g. after installing providers). */
    fun restartServer() {
        automaticRunDone = true
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            val secret = token()
            val base = baseUrl()
            if (secret == null) {
                mutable.value = OpenCodeState.Failed("The local bridge is not ready")
                return@launch
            }
            mutable.value = OpenCodeState.Checking
            val response = try {
                bridgeRequest("POST", "$base/api/opencode/restart", secret, 180_000)
            } catch (e: Exception) {
                mutable.value = OpenCodeState.Failed(e.message ?: "The local bridge did not answer")
                return@launch
            }
            if (response == null) {
                mutable.value = OpenCodeState.Failed("The local bridge did not answer")
                return@launch
            }
            if (!response.optBoolean("success")) {
                mutable.value = OpenCodeState.Failed(errorText(response) ?: "OpenCode did not restart")
                return@launch
            }
            val current = status(base, secret)
            mutable.value = OpenCodeState.Ready(
                version = current?.optString("version")?.takeIf { it.isNotBlank() },
                running = current?.optBoolean("running") == true,
                message = current?.let { errorText(it) },
            )
        }
    }

    fun close() {
        job?.cancel()
        job = null
        mutable.value = OpenCodeState.Idle
    }

    private suspend fun run() {
        mutable.value = OpenCodeState.Checking
        val secret = token()
        val base = baseUrl()
        if (secret == null) {
            mutable.value = OpenCodeState.Failed("The local bridge is not ready")
            return
        }
        val initial = status(base, secret)
        if (initial == null) {
            mutable.value = OpenCodeState.Failed("The local bridge did not answer")
            return
        }
        if (!initial.optBoolean("installed")) {
            if (!install(base, secret)) return
        }
        val installed = status(base, secret)
        if (installed == null || !installed.optBoolean("installed")) {
            mutable.value = OpenCodeState.Failed("OpenCode was downloaded but could not be found")
            return
        }
        val knownVersion = installed.optString("version").takeIf { it.isNotBlank() }
        if (installed.optBoolean("running")) {
            mutable.value = OpenCodeState.Ready(knownVersion, running = true)
            return
        }
        mutable.value = OpenCodeState.Checking
        val started = try {
            bridgeRequest("POST", "$base/api/opencode/start", secret, 180_000)
        } catch (e: Exception) {
            mutable.value = OpenCodeState.Failed(e.message ?: "The local bridge did not answer")
            return
        }
        val after = status(base, secret)
        val running = after?.optBoolean("running") == true
        val error: String? = if (started == null) {
            "The local bridge did not answer"
        } else if (!started.optBoolean("success")) {
            errorText(started) ?: "OpenCode did not start"
        } else if (!running) {
            after?.let { errorText(it) } ?: "OpenCode did not start"
        } else {
            null
        }
        mutable.value = if (error != null && !running) {
            OpenCodeState.Failed(error)
        } else {
            OpenCodeState.Ready(
                version = after?.optString("version")?.takeIf { it.isNotBlank() } ?: knownVersion,
                running = running,
                message = error,
            )
        }
    }

    /** Starts the download job and follows its log. Returns true when the job finished successfully. */
    private suspend fun install(base: String, secret: String): Boolean {
        val started = try {
            bridgeRequest("POST", "$base/api/opencode/cli/install", secret, 5000)
        } catch (e: Exception) {
            mutable.value = OpenCodeState.Failed(e.message ?: "The local bridge did not answer")
            return false
        }
        if (started == null) {
            mutable.value = OpenCodeState.Failed("The local bridge did not answer")
            return false
        }
        if (!started.optBoolean("success")) {
            mutable.value = OpenCodeState.Failed(errorText(started) ?: "Could not start the OpenCode download")
            return false
        }
        mutable.value = OpenCodeState.Installing()
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(25)
        var lastLog = ""
        while (currentCoroutineContext().isActive && System.nanoTime() < deadline) {
            delay(1500)
            val snapshot = try {
                bridgeRequest("GET", "$base/api/opencode/cli/job", secret)?.optJSONObject("job")
            } catch (_: Exception) {
                null
            } ?: continue
            val log = snapshot.optString("log", "")
            if (log != lastLog) {
                lastLog = log
                mutable.value = OpenCodeState.Installing(summarize(log))
            }
            if (!snapshot.optBoolean("running")) {
                val code = if (snapshot.isNull("exit_code")) 1 else snapshot.optInt("exit_code", 1)
                if (code != 0) {
                    mutable.value = OpenCodeState.Failed(lastMeaningfulLine(log) ?: "OpenCode install failed")
                    return false
                }
                return true
            }
        }
        if (currentCoroutineContext().isActive) {
            mutable.value = OpenCodeState.Failed("The OpenCode download timed out")
        }
        return false
    }

    private fun status(base: String, secret: String): JSONObject? = try {
        // The bridge may run `opencode --version` on the first status call of a launch.
        bridgeRequest("GET", "$base/api/opencode/status", secret, 35_000)
    } catch (_: Exception) {
        null
    }

    private fun errorText(response: JSONObject): String? =
        if (response.isNull("error")) null else response.optString("error").takeIf { it.isNotBlank() && it != "null" }

    private fun summarize(log: String): String? =
        log.lines().lastOrNull { it.isNotBlank() }?.trim()?.take(160)

    private fun lastMeaningfulLine(log: String): String? =
        log.lines().map { it.trim() }.lastOrNull { it.startsWith("Error:", ignoreCase = true) || it.isNotBlank() }
            ?.take(200)
}
