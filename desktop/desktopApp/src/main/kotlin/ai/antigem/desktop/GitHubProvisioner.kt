package ai.antigem.desktop

import ai.antigem.desktop.profile.Access
import ai.antigem.desktop.profile.DesktopProfiles
import ai.antigem.i18n.L
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class GitHubTool(
    val installed: Boolean = false,
    val path: String? = null,
    val version: String? = null,
)

internal data class GitHubAccount(
    val login: String,
    val name: String? = null,
    val email: String? = null,
    val avatarUrl: String? = null,
    val htmlUrl: String? = null,
    val bio: String? = null,
    val company: String? = null,
    val location: String? = null,
    val blog: String? = null,
    val publicRepos: Int = 0,
    val privateRepos: Int = 0,
    val followers: Int = 0,
    val following: Int = 0,
    val plan: String? = null,
    val createdAt: String? = null,
)

internal data class GitHubRepo(
    val fullName: String,
    val name: String,
    val owner: String,
    val description: String? = null,
    val private: Boolean = false,
    val fork: Boolean = false,
    val archived: Boolean = false,
    val htmlUrl: String? = null,
    val pushedAt: String? = null,
    val stargazersCount: Int = 0,
    val language: String? = null,
    val cloned: Boolean = false,
    val path: String? = null,
)

internal data class GitHubIdentity(
    val name: String = "",
    val email: String = "",
    val helper: Boolean = false,
)

internal data class GitHubProgress(
    val stage: String = "",
    val tool: String? = null,
    val downloaded: Long = 0L,
    val total: Long = 0L,
    val percent: Int = 0,
    val attempt: Int = 0,
)

internal data class GitHubState(
    val loading: Boolean = true,
    val signedIn: Boolean = false,
    val tokenStored: Boolean = false,
    val account: GitHubAccount? = null,
    val scopes: String = "",
    val git: GitHubTool = GitHubTool(),
    val gh: GitHubTool = GitHubTool(),
    val identity: GitHubIdentity = GitHubIdentity(),
    val projectsDir: String? = null,
    val signingIn: Boolean = false,
    val signingOut: Boolean = false,
    val installingTools: Boolean = false,
    val toolsProgress: GitHubProgress? = null,
    val toolsError: String? = null,
    val repos: List<GitHubRepo> = emptyList(),
    val reposLoading: Boolean = false,
    val reposLoaded: Boolean = false,
    val reposError: String? = null,
    val cloning: String? = null,
    val syncing: String? = null,
    val errorCode: String? = null,
    val error: String? = null,
    val notice: String? = null,
)

/**
 * Talks to the local bridge's GitHub routes:
 * `GET /api/github/status`, `POST /api/github/login`, `POST /api/github/logout`,
 * `GET /api/github/repos`, `POST /api/github/clone` and `POST /api/github/sync`.
 *
 * The personal access token is written only to the OS credential store (Windows Credential Manager); the bridge
 * reads it from there, so no request body or log ever contains the token. The caller owns [signIn]'s byte array,
 * which is wiped when the operation finishes.
 */
internal class GitHubProvisioner(
    private val scope: CoroutineScope,
    private val baseUrl: () -> String,
    private val token: () -> String?,
    private val saveCredential: suspend (ByteArray) -> Access<Unit>,
    private val forgetCredential: suspend () -> Access<Unit>,
) {
    private val mutable = MutableStateFlow(GitHubState())
    val state: StateFlow<GitHubState> = mutable.asStateFlow()
    private val bridgeMutex = Mutex()
    private var statusJob: Job? = null
    private var signInJob: Job? = null
    private var signOutJob: Job? = null
    private var reposJob: Job? = null
    private var cloneJob: Job? = null
    private var syncJob: Job? = null
    private var pollJob: Job? = null
    private var toolsJob: Job? = null

    /** Loads the status without network access. If a stored token has no cached account, validates it once. */
    fun refresh() {
        if (statusJob?.isActive == true) return
        statusJob = scope.launch(Dispatchers.IO) { refreshInternal() }
    }

    private suspend fun refreshInternal() {
        val base = baseUrl()
        val secret = token()
        if (secret == null || base.isBlank()) {
            mutable.value = mutable.value.copy(
                loading = false,
                errorCode = "bridge",
                error = L.github.desktop.bridgeNotReady,
            )
            return
        }
        val response = try {
            bridgeMutex.withLock { bridgeRequest("GET", "$base/api/github/status", secret, 30_000) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (response == null) {
            mutable.value = mutable.value.copy(
                loading = false,
                errorCode = "bridge",
                error = L.github.desktop.bridgeNotReady,
            )
            return
        }
        val current = applyStatus(mutable.value, response).copy(loading = false)
        mutable.value = current
        if (current.tokenStored && !current.signedIn && signInJob?.isActive != true) {
            validateStoredToken(base, secret)
        } else if (current.installingTools) {
            startPolling()
        }
    }

    private suspend fun validateStoredToken(base: String, secret: String) {
        mutable.value = mutable.value.copy(signingIn = true, error = null, errorCode = null, notice = null)
        val response = try {
            bridgeMutex.withLock { bridgeRequest("POST", "$base/api/github/login", secret, LOGIN_TIMEOUT_MS) }
        } catch (cancelled: CancellationException) {
            mutable.value = mutable.value.copy(signingIn = false)
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (response == null) {
            mutable.value = mutable.value.copy(
                signingIn = false,
                errorCode = "bridge",
                error = L.github.desktop.bridgeNotReady,
            )
            return
        }
        if (!response.optBoolean("success")) {
            val code = response.optString("code").takeIf { it.isNotBlank() && it != "null" }
            if (code == "invalid_token" || code == "no_token") {
                forgetCredential()
                mutable.value = mutable.value.copy(
                    signingIn = false,
                    tokenStored = false,
                    signedIn = false,
                    account = null,
                    scopes = "",
                    repos = emptyList(),
                    reposLoaded = false,
                    reposError = null,
                    errorCode = code,
                    error = errorMessage(code, response.optString("error")),
                )
            } else {
                mutable.value = mutable.value.copy(
                    signingIn = false,
                    errorCode = code,
                    error = errorMessage(code, response.optString("error")),
                )
            }
            return
        }
        val updated = applyStatus(mutable.value, response).copy(signingIn = false, error = null, errorCode = null)
        mutable.value = updated
        if (updated.installingTools) startPolling()
        if (updated.signedIn) loadRepos(force = true)
    }

    /** Stores [tokenBytes] in the OS credential store and validates it through the local bridge. */
    fun signIn(tokenBytes: ByteArray) {
        if (signInJob?.isActive == true) {
            tokenBytes.fill(0)
            return
        }
        signInJob = scope.launch(Dispatchers.IO) {
            try {
                if (tokenBytes.isEmpty() || tokenBytes.size > DesktopProfiles.MAX_TOKEN) {
                    mutable.value = mutable.value.copy(errorCode = "empty_token", error = L.github.desktop.emptyToken)
                    return@launch
                }
                val base = baseUrl()
                val secret = token()
                if (secret == null || base.isBlank()) {
                    mutable.value = mutable.value.copy(errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                    return@launch
                }
                mutable.value = mutable.value.copy(signingIn = true, error = null, errorCode = null, notice = null)
                val saved: Access<Unit> = try {
                    saveCredential(tokenBytes)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Access.Problem.UNAVAILABLE
                }
                if (saved !is Access.Ready) {
                    mutable.value = mutable.value.copy(signingIn = false, errorCode = "save_failed", error = L.github.desktop.saveFailed)
                    return@launch
                }
                val response = try {
                    bridgeMutex.withLock { bridgeRequest("POST", "$base/api/github/login", secret, LOGIN_TIMEOUT_MS) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (response == null) {
                    mutable.value = mutable.value.copy(signingIn = false, errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                    return@launch
                }
                if (!response.optBoolean("success")) {
                    val code = response.optString("code").takeIf { it.isNotBlank() && it != "null" }
                    if (code == "invalid_token" || code == "no_token") {
                        runCatching { forgetCredential() }
                        mutable.value = mutable.value.copy(
                            signingIn = false,
                            tokenStored = false,
                            signedIn = false,
                            account = null,
                            scopes = "",
                            repos = emptyList(),
                            reposLoaded = false,
                            reposError = null,
                            errorCode = code,
                            error = errorMessage(code, response.optString("error")),
                        )
                    } else {
                        mutable.value = mutable.value.copy(
                            signingIn = false,
                            errorCode = code,
                            error = errorMessage(code, response.optString("error")),
                        )
                    }
                    return@launch
                }
                val updated = applyStatus(mutable.value, response).copy(
                    signingIn = false,
                    error = null,
                    errorCode = null,
                    repos = emptyList(),
                    reposLoaded = false,
                    reposError = null,
                )
                mutable.value = updated
                if (updated.installingTools) startPolling()
                if (updated.signedIn) loadRepos(force = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(
                    signingIn = false,
                    errorCode = "unknown",
                    error = e.message?.takeIf { it.isNotBlank() } ?: L.github.desktop.unknownError,
                )
            } finally {
                mutable.value = mutable.value.copy(signingIn = false)
                tokenBytes.fill(0)
            }
        }
    }

    fun signOut() {
        if (signOutJob?.isActive == true) return
        signOutJob = scope.launch(Dispatchers.IO) {
            val base = baseUrl()
            val secret = token()
            mutable.value = mutable.value.copy(signingOut = true, error = null, errorCode = null, notice = null)
            try {
                val forgotten: Access<Unit> = try {
                    forgetCredential()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Access.Problem.UNAVAILABLE
                }
                val response = if (secret != null && base.isNotBlank()) {
                    try {
                        bridgeMutex.withLock { bridgeRequest("POST", "$base/api/github/logout", secret, 30_000) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                } else null
                val cleared = mutable.value.copy(
                    tokenStored = false,
                    signedIn = false,
                    account = null,
                    scopes = "",
                    installingTools = false,
                    toolsProgress = null,
                    toolsError = null,
                    repos = emptyList(),
                    reposLoaded = false,
                    reposLoading = false,
                    reposError = null,
                    cloning = null,
                    syncing = null,
                )
                mutable.value = when {
                    response != null && response.optBoolean("success") ->
                        applyStatus(cleared, response).copy(signingOut = false, error = null, errorCode = null)
                    forgotten is Access.Problem ->
                        cleared.copy(signingOut = false, errorCode = "save_failed", error = L.github.desktop.saveFailed)
                    else -> cleared.copy(signingOut = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(
                    signingOut = false,
                    errorCode = "unknown",
                    error = e.message?.takeIf { it.isNotBlank() } ?: L.github.desktop.unknownError,
                )
            } finally {
                mutable.value = mutable.value.copy(signingOut = false)
            }
        }
    }

    fun loadRepos(force: Boolean = false) {
        if (reposJob?.isActive == true) return
        reposJob = scope.launch(Dispatchers.IO) { loadReposInternal(force) }
    }

    private suspend fun loadReposInternal(force: Boolean) {
        val base = baseUrl()
        val secret = token()
        if (secret == null || base.isBlank()) {
            mutable.value = mutable.value.copy(
                reposLoading = false,
                reposLoaded = true,
                reposError = L.github.desktop.bridgeNotReady,
            )
            return
        }
        mutable.value = mutable.value.copy(reposLoading = true, reposError = null)
        try {
            val url = "$base/api/github/repos" + if (force) "?refresh=1" else ""
            val response = bridgeMutex.withLock { bridgeRequest("GET", url, secret, REPOS_TIMEOUT_MS) }
            if (response == null) {
                mutable.value = mutable.value.copy(
                    reposLoading = false,
                    reposLoaded = true,
                    reposError = L.github.desktop.bridgeNotReady,
                )
                return
            }
            if (!response.optBoolean("success")) {
                val code = response.optString("code").takeIf { it.isNotBlank() && it != "null" }
                val message = errorMessage(code, response.optString("error"))
                if (code == "invalid_token") {
                    runCatching { forgetCredential() }
                    mutable.value = mutable.value.copy(
                        tokenStored = false,
                        signedIn = false,
                        account = null,
                        scopes = "",
                        repos = emptyList(),
                        reposLoaded = true,
                        reposLoading = false,
                        reposError = message,
                    )
                } else {
                    mutable.value = mutable.value.copy(
                        reposLoading = false,
                        reposLoaded = true,
                        reposError = message,
                    )
                }
                return
            }
            val array = response.optJSONArray("repos") ?: JSONArray()
            val repos = ArrayList<GitHubRepo>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                parseRepo(item)?.let { repos.add(it) }
            }
            mutable.value = mutable.value.copy(
                repos = repos,
                reposLoading = false,
                reposLoaded = true,
                reposError = null,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            mutable.value = mutable.value.copy(
                reposLoading = false,
                reposLoaded = true,
                reposError = e.message?.takeIf { it.isNotBlank() } ?: L.github.desktop.unknownError,
            )
        }
    }

    fun cloneRepo(fullName: String) {
        if (cloneJob?.isActive == true || syncJob?.isActive == true) return
        cloneJob = scope.launch(Dispatchers.IO) {
            val base = baseUrl()
            val secret = token()
            if (secret == null || base.isBlank()) {
                mutable.value = mutable.value.copy(errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                return@launch
            }
            mutable.value = mutable.value.copy(cloning = fullName, error = null, errorCode = null, notice = null)
            try {
                val body = JSONObject().put("fullName", fullName).toString()
                val response = bridgeMutex.withLock {
                    bridgeRequest("POST", "$base/api/github/clone", secret, CLONE_TIMEOUT_MS, body)
                }
                if (response == null) {
                    mutable.value = mutable.value.copy(errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                } else if (!response.optBoolean("success")) {
                    val code = response.optString("code").takeIf { it.isNotBlank() && it != "null" }
                    mutable.value = mutable.value.copy(
                        errorCode = code,
                        error = errorMessage(code, response.optString("error")),
                    )
                } else {
                    val path = response.optString("path").takeIf { it.isNotBlank() && it != "null" }
                    val updated = mutable.value.repos.map { repo ->
                        if (repo.fullName == fullName) repo.copy(cloned = true, path = path ?: repo.path) else repo
                    }
                    mutable.value = mutable.value.copy(
                        repos = updated,
                        error = null,
                        errorCode = null,
                        notice = L.github.desktop.clonedOk,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(
                    errorCode = "unknown",
                    error = e.message?.takeIf { it.isNotBlank() } ?: L.github.desktop.unknownError,
                )
            } finally {
                mutable.value = mutable.value.copy(cloning = null)
            }
        }
    }

    fun syncRepo(fullName: String) {
        if (cloneJob?.isActive == true || syncJob?.isActive == true) return
        syncJob = scope.launch(Dispatchers.IO) {
            val base = baseUrl()
            val secret = token()
            if (secret == null || base.isBlank()) {
                mutable.value = mutable.value.copy(errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                return@launch
            }
            mutable.value = mutable.value.copy(syncing = fullName, error = null, errorCode = null, notice = null)
            try {
                val body = JSONObject().put("fullName", fullName).toString()
                val response = bridgeMutex.withLock {
                    bridgeRequest("POST", "$base/api/github/sync", secret, SYNC_TIMEOUT_MS, body)
                }
                if (response == null) {
                    mutable.value = mutable.value.copy(errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                } else if (!response.optBoolean("success")) {
                    val code = response.optString("code").takeIf { it.isNotBlank() && it != "null" }
                    mutable.value = mutable.value.copy(
                        errorCode = code,
                        error = errorMessage(code, response.optString("error")),
                    )
                } else {
                    mutable.value = mutable.value.copy(
                        error = null,
                        errorCode = null,
                        notice = L.github.desktop.synced,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(
                    errorCode = "unknown",
                    error = e.message?.takeIf { it.isNotBlank() } ?: L.github.desktop.unknownError,
                )
            } finally {
                mutable.value = mutable.value.copy(syncing = null)
            }
        }
    }

    /** Retries installing the portable tools (portable Git, gh) after a failure. */
    fun retryTools() {
        if (toolsJob?.isActive == true || signInJob?.isActive == true) return
        toolsJob = scope.launch(Dispatchers.IO) {
            val base = baseUrl()
            val secret = token()
            if (secret == null || base.isBlank()) {
                mutable.value = mutable.value.copy(errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                return@launch
            }
            mutable.value = mutable.value.copy(toolsError = null, error = null, errorCode = null, notice = null)
            val response = try {
                bridgeMutex.withLock { bridgeRequest("POST", "$base/api/github/install", secret, 60_000) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (response == null) {
                mutable.value = mutable.value.copy(errorCode = "bridge", error = L.github.desktop.bridgeNotReady)
                return@launch
            }
            if (!response.optBoolean("success")) {
                val code = response.optString("code").takeIf { it.isNotBlank() && it != "null" }
                mutable.value = mutable.value.copy(errorCode = code, error = errorMessage(code, response.optString("error")))
                return@launch
            }
            val updated = applyStatus(mutable.value, response)
            mutable.value = updated
            if (updated.installingTools) startPolling()
        }
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        val base = baseUrl()
        val secret = token()
        if (secret == null || base.isBlank()) return
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val current = mutable.value
                if (!current.signingIn && !current.installingTools) break
                delay(800)
                if (!isActive) break
                val response = try {
                    bridgeMutex.withLock { bridgeRequest("GET", "$base/api/github/status", secret, 30_000) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (response == null) continue
                val updated = applyStatus(mutable.value, response).copy(loading = false)
                mutable.value = updated
                if (!updated.signingIn && !updated.installingTools) {
                    if (updated.signedIn && !updated.reposLoaded && !updated.reposLoading) loadRepos()
                    break
                }
            }
        }
    }

    fun clearMessage() {
        mutable.value = mutable.value.copy(error = null, errorCode = null, notice = null)
    }

    fun close() {
        statusJob?.cancel()
        signInJob?.cancel()
        signOutJob?.cancel()
        reposJob?.cancel()
        cloneJob?.cancel()
        syncJob?.cancel()
        pollJob?.cancel()
        toolsJob?.cancel()
    }

    private fun errorMessage(code: String?, fallback: String?): String = when (code) {
        "invalid_token" -> L.github.desktop.invalidToken
        "no_token" -> L.github.desktop.noToken
        "network" -> L.github.desktop.networkError
        else -> fallback?.takeIf { it.isNotBlank() && it != "null" } ?: L.github.desktop.unknownError
    }

    private fun applyStatus(base: GitHubState, json: JSONObject): GitHubState {
        val account = parseAccount(json.optJSONObject("account"))
        val identity = json.optJSONObject("identity")
        return base.copy(
            signedIn = json.optBoolean("signedIn") && account != null,
            tokenStored = json.optBoolean("tokenStored"),
            account = account,
            scopes = json.stringOrNull("scopes").orEmpty(),
            git = parseTool(json.optJSONObject("git")),
            gh = parseTool(json.optJSONObject("gh")),
            identity = GitHubIdentity(
                name = identity?.stringOrNull("name").orEmpty(),
                email = identity?.stringOrNull("email").orEmpty(),
                helper = identity?.optBoolean("helper") == true,
            ),
            projectsDir = json.stringOrNull("projectsDir"),
            installingTools = json.optBoolean("installingTools"),
            toolsProgress = parseProgress(json.optJSONObject("progress")),
            toolsError = json.stringOrNull("toolsError"),
        )
    }

    private fun parseProgress(obj: JSONObject?): GitHubProgress? {
        if (obj == null) return null
        val stage = obj.stringOrNull("stage") ?: return null
        return GitHubProgress(
            stage = stage,
            tool = obj.stringOrNull("tool"),
            downloaded = obj.optLong("downloaded"),
            total = obj.optLong("total"),
            percent = obj.optInt("percent"),
            attempt = obj.optInt("attempt"),
        )
    }

    private fun parseTool(obj: JSONObject?): GitHubTool {
        if (obj == null) return GitHubTool()
        return GitHubTool(
            installed = obj.optBoolean("installed"),
            path = obj.stringOrNull("path"),
            version = obj.stringOrNull("version"),
        )
    }

    private fun parseAccount(obj: JSONObject?): GitHubAccount? {
        if (obj == null) return null
        val login = obj.stringOrNull("login") ?: return null
        return GitHubAccount(
            login = login,
            name = obj.stringOrNull("name"),
            email = obj.stringOrNull("email"),
            avatarUrl = obj.stringOrNull("avatarUrl"),
            htmlUrl = obj.stringOrNull("htmlUrl"),
            bio = obj.stringOrNull("bio"),
            company = obj.stringOrNull("company"),
            location = obj.stringOrNull("location"),
            blog = obj.stringOrNull("blog"),
            publicRepos = obj.optInt("publicRepos"),
            privateRepos = obj.optInt("privateRepos"),
            followers = obj.optInt("followers"),
            following = obj.optInt("following"),
            plan = obj.stringOrNull("plan"),
            createdAt = obj.stringOrNull("createdAt"),
        )
    }

    private fun parseRepo(obj: JSONObject): GitHubRepo? {
        val fullName = obj.stringOrNull("fullName") ?: return null
        val name = obj.stringOrNull("name") ?: fullName.substringAfter('/', fullName)
        return GitHubRepo(
            fullName = fullName,
            name = name,
            owner = obj.stringOrNull("owner").orEmpty().ifBlank { fullName.substringBefore('/') },
            description = obj.stringOrNull("description"),
            private = obj.optBoolean("private"),
            fork = obj.optBoolean("fork"),
            archived = obj.optBoolean("archived"),
            htmlUrl = obj.stringOrNull("htmlUrl"),
            pushedAt = obj.stringOrNull("pushedAt"),
            stargazersCount = obj.optInt("stargazersCount"),
            language = obj.stringOrNull("language"),
            cloned = obj.optBoolean("cloned"),
            path = obj.stringOrNull("path"),
        )
    }

    private companion object {
        const val LOGIN_TIMEOUT_MS = 1_500_000
        const val REPOS_TIMEOUT_MS = 120_000
        const val CLONE_TIMEOUT_MS = 1_200_000
        const val SYNC_TIMEOUT_MS = 600_000
    }
}

private fun JSONObject.stringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }
