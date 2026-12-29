package ai.antigem.desktop.shell

import ai.antigem.desktop.GitHubAccount
import ai.antigem.desktop.GitHubProgress
import ai.antigem.desktop.GitHubProvisioner
import ai.antigem.desktop.GitHubRepo
import ai.antigem.desktop.GitHubState
import ai.antigem.desktop.render.SystemDesktopUrlOpener
import ai.antigem.i18n.L
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import ai.antigem.desktop.DesktopDialog
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Desktop
import java.io.File
import java.nio.CharBuffer
import javax.swing.BorderFactory
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * GitHub status card shown on the main workbench next to OpenCode. Full account details and the repository
 * list live in Settings -> GitHub.
 */
@Composable
internal fun GitHubCard(
    github: GitHubProvisioner?,
    parent: Component?,
    onOpenSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val fallback = remember { MutableStateFlow(GitHubState(loading = false)) }
    val state by (github?.state ?: fallback).collectAsState()
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    L.settings.shell.github,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    when {
                        github == null -> L.desktopAttach.unavailable
                        state.loading -> L.desktopAttach.checking
                        state.signingIn -> L.github.desktop.signingIn
                        state.signedIn -> L.common.signedIn
                        state.errorCode == "bridge" -> L.desktopAttach.unavailable
                        else -> L.settings.gitHub.notSignedIn
                    },
                    color = when {
                        state.signedIn -> colors.primary
                        state.errorCode == "bridge" -> colors.error
                        else -> colors.onSurfaceVariant
                    },
                    fontWeight = FontWeight.Medium,
                )
            }
            if (state.signingIn || state.installingTools) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (github == null) {
                Text(
                    L.github.desktop.desktopOnly,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            } else {
                val ready = !state.loading && state.errorCode != "bridge"
                when {
                    state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.signedIn -> {
                        val account = state.account
                        if (account != null) {
                            Text(
                                "${account.name ?: account.login} · @${account.login}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurface,
                            )
                        }
                        if (state.installingTools) {
                            Text(
                                progressDescription(state.toolsProgress) ?: L.github.desktop.toolsInstalling,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (!state.toolsError.isNullOrBlank()) {
                            Text(
                                L.github.desktop.toolsInstallFailed,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.error,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { github.refresh() },
                                enabled = !state.signingIn && !state.signingOut,
                            ) {
                                Text(L.common.refresh)
                            }
                            if (onOpenSettings != null) {
                                Button(onClick = onOpenSettings, enabled = !state.signingIn && !state.signingOut) {
                                    Text(L.settings.gitHub.repositories)
                                }
                            }
                        }
                    }
                    else -> {
                        if (state.errorCode != "bridge") {
                            Text(
                                L.settings.gitHub.notSignedIn,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { promptAndSignIn(github, parent) },
                                enabled = ready && !state.signingIn && !state.signingOut,
                            ) {
                                Text(L.settings.gitHub.signInWithToken)
                            }
                            if (onOpenSettings != null) {
                                TextButton(
                                    onClick = onOpenSettings,
                                    enabled = !state.signingIn && !state.signingOut,
                                ) {
                                    Text(L.desktopNav.settingsTitle)
                                }
                            }
                        }
                    }
                }
            }
            state.error?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            state.notice?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.primary)
            }
            if (state.signedIn && state.git.installed && state.gh.installed) {
                val gitVersion = state.git.version?.removePrefix("git version ")?.takeIf { it.isNotBlank() }
                val ghVersion = state.gh.version?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
                if (gitVersion != null || ghVersion != null) {
                    Text(
                        buildList {
                            gitVersion?.let { add("Git $it") }
                            ghVersion?.let { add("GitHub CLI $it") }
                        }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Settings -> GitHub: sign-in with a PAT, tools/identity status and the repository list with clone/sync. */
@Composable
internal fun GitHubSettingsContent(
    github: GitHubProvisioner?,
    parent: Component?,
    onOpenProject: ((name: String, path: String) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    if (github == null) {
        GitHubCardSurface {
            Text(
                L.github.desktop.desktopOnly,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }
    LaunchedEffect(github) { github.refresh() }
    val state by github.state.collectAsState()
    var confirmSignOut by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var visibleCount by remember { mutableStateOf(30) }
    LaunchedEffect(search) { visibleCount = 30 }
    LaunchedEffect(state.signedIn, state.reposLoaded, state.reposLoading) {
        if (state.signedIn && !state.reposLoaded && !state.reposLoading) github.loadRepos()
    }

    if (confirmSignOut) {
        DesktopDialog {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(L.settings.gitHub.signOutOfGithub) },
            text = { Text(L.github.desktop.signOutBody) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    github.signOut()
                }) { Text(L.common.signOut, color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text(L.common.cancel) }
            },
        )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        state.error?.takeIf { it.isNotBlank() }?.let { message ->
            GitHubCardSurface {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(message, Modifier.weight(1f), color = colors.error, style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = github::clearMessage) {
                        Icon(Icons.Filled.Close, L.common.dismiss, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
        state.notice?.takeIf { it.isNotBlank() }?.let { message ->
            GitHubCardSurface {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(message, Modifier.weight(1f), color = colors.primary, style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = github::clearMessage) {
                        Icon(Icons.Filled.Close, L.common.dismiss, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        when {
            state.loading -> GitHubCardSurface {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(L.common.loading, color = colors.onSurfaceVariant)
                }
            }
            state.signingIn -> GitHubCardSurface {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(L.github.desktop.signingIn, color = colors.onSurface)
                    }
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    progressDescription(state.toolsProgress)?.let { detail ->
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Text(
                        L.github.desktop.portableTools,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            !state.signedIn -> GitHubSignInCard(github, parent, state)
            else -> state.account?.let { GitHubAccountCard(github, it, state, onSignOut = { confirmSignOut = true }) }
        }

        if (!state.loading) {
            GitHubToolsCard(
                state = state,
                onRetry = { github.retryTools() },
                retryEnabled = !state.signingIn && !state.signingOut,
            )
        }

        if (state.signedIn && state.account != null) {
            GitHubRepositoriesCard(
                github = github,
                state = state,
                search = search,
                onSearchChange = { search = it; visibleCount = 30 },
                visibleCount = visibleCount,
                onShowMore = { visibleCount = (visibleCount + 50).coerceAtMost(10_000) },
                onOpenProject = onOpenProject,
            )
        }
    }
}

@Composable
private fun GitHubSignInCard(github: GitHubProvisioner, parent: Component?, state: GitHubState) {
    val colors = MaterialTheme.colorScheme
    GitHubCardSurface {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                L.settings.gitHub.signInToGithub,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Text(L.github.desktop.description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Text(
                L.settings.gitHub.classicTokensNeedTheRepoAnd,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                L.github.desktop.portableTools,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { promptAndSignIn(github, parent) },
                    enabled = !state.signingIn && !state.signingOut,
                ) {
                    Text(L.settings.gitHub.signInWithToken)
                }
                OutlinedButton(
                    onClick = { SystemDesktopUrlOpener.open(TOKEN_CREATE_URL) },
                    enabled = !state.signingIn && !state.signingOut,
                ) {
                    Text(L.settings.gitHub.createATokenOnGithub)
                }
            }
            if (state.tokenStored) {
                Text(
                    L.settings.gitHub.tokenStoredIn + ": " + L.github.desktop.credentialManager,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun GitHubAccountCard(
    github: GitHubProvisioner,
    account: GitHubAccount,
    state: GitHubState,
    onSignOut: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    GitHubCardSurface {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.size(52.dp).clip(CircleShape).background(colors.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        account.login.take(1).uppercase(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onPrimaryContainer,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        account.name ?: account.login,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Text("@" + account.login, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            account.bio?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                account.email?.let { InfoRow(L.settings.gitHub.email, it) }
                account.company?.let { InfoRow(L.settings.gitHub.company, it) }
                account.location?.let { InfoRow(L.common.location, it) }
                account.blog?.let { InfoRow(L.settings.gitHub.website, it) }
                account.createdAt?.take(10)?.takeIf { it.length == 10 }?.let {
                    InfoRow(L.settings.gitHub.memberSince, it)
                }
                InfoRow(L.settings.gitHub.followers, L.settings.gitHub.followersFollowersFollowingFollowing(account.followers, account.following))
                InfoRow(
                    L.github.desktop.plan,
                    account.plan ?: (
                        "${L.github.desktop.publicRepos}: ${account.publicRepos} · " +
                            "${L.github.desktop.privateRepos}: ${account.privateRepos}"
                        ),
                )
                if (state.scopes.isNotBlank()) InfoRow(L.settings.gitHub.tokenScopes, state.scopes)
                InfoRow(
                    L.settings.gitHub.tokenStoredIn,
                    if (state.tokenStored) L.github.desktop.credentialManager else L.github.desktop.tokenMissing,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { github.refresh() },
                    enabled = !state.signingIn && !state.signingOut,
                ) {
                    Text(L.github.desktop.reloadAccount)
                }
                if (!account.htmlUrl.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { account.htmlUrl?.let { SystemDesktopUrlOpener.open(it) } },
                        enabled = !state.signingIn && !state.signingOut,
                    ) {
                        Text(L.settings.gitHub.openProfile)
                    }
                }
                OutlinedButton(
                    onClick = onSignOut,
                    enabled = !state.signingIn && !state.signingOut,
                ) {
                    Text(L.common.signOut)
                }
            }
            if (state.signingOut) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun GitHubToolsCard(
    state: GitHubState,
    onRetry: () -> Unit,
    retryEnabled: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    GitHubCardSurface {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                L.github.desktop.tools,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            if (state.installingTools) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    progressDescription(state.toolsProgress) ?: L.github.desktop.toolsInstalling,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    L.github.desktop.toolsInstalling,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            InfoRow(
                L.settings.gitHub.git,
                when {
                    state.git.installed -> state.git.version?.takeIf { it.isNotBlank() } ?: L.common.installed
                    state.installingTools -> toolProgressLabel(state, "git") ?: L.desktopAttach.unavailable
                    else -> L.desktopAttach.unavailable
                },
                if (state.git.installed) colors.onSurface else if (state.installingTools) colors.onSurfaceVariant else colors.error,
            )
            InfoRow(
                L.settings.gitHub.githubCli,
                when {
                    state.gh.installed -> state.gh.version?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() } ?: L.common.installed
                    state.installingTools -> toolProgressLabel(state, "gh") ?: L.desktopAttach.unavailable
                    else -> L.desktopAttach.unavailable
                },
                if (state.gh.installed) colors.onSurface else if (state.installingTools) colors.onSurfaceVariant else colors.error,
            )
            HorizontalDivider(color = colors.outlineVariant)
            val identity = if (state.identity.name.isNotBlank() || state.identity.email.isNotBlank()) {
                "${state.identity.name} <${state.identity.email}>"
            } else {
                L.github.desktop.notSet
            }
            InfoRow(L.github.desktop.gitIdentity, identity)
            InfoRow(
                L.github.desktop.credentialHelper,
                if (state.identity.helper) L.github.desktop.helperReady else L.github.desktop.helperPending,
                if (state.identity.helper) colors.primary else colors.onSurfaceVariant,
            )
            InfoRow(
                L.github.desktop.projectsFolder,
                state.projectsDir?.takeIf { it.isNotBlank() } ?: L.desktopAttach.unavailable,
                mono = true,
            )
            if (!state.toolsError.isNullOrBlank()) {
                Text(
                    L.github.desktop.toolsInstallFailed,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.error,
                )
                Text(
                    state.toolsError,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Button(onClick = onRetry, enabled = retryEnabled) {
                    Text(L.github.desktop.retryTools)
                }
            }
        }
    }
}

private fun toolProgressLabel(state: GitHubState, tool: String): String? {
    if (!state.installingTools) return null
    val progress = state.toolsProgress ?: return null
    if (progress.tool != tool) return null
    return progressDescription(progress)
}

private fun progressDescription(progress: GitHubProgress?): String? {
    val p = progress ?: return null
    val tool = when (p.tool) {
        "git" -> "Git"
        "gh" -> "GitHub CLI"
        else -> p.tool ?: ""
    }
    val percent = p.percent.coerceIn(0, 100)
    return when (p.stage) {
        "checking" -> L.github.desktop.preparingTools
        "downloading" -> L.github.desktop.downloading(
            tool,
            percent,
            formatMegabytes(p.downloaded),
            if (p.total > 0L) formatMegabytes(p.total) else "?",
        )
        "extracting" -> L.github.desktop.extracting(tool, percent)
        "configuring" -> L.github.desktop.configuringTools
        else -> null
    }
}

private fun formatMegabytes(bytes: Long): String =
    String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

@Composable
private fun GitHubRepositoriesCard(
    github: GitHubProvisioner,
    state: GitHubState,
    search: String,
    onSearchChange: (String) -> Unit,
    visibleCount: Int,
    onShowMore: () -> Unit,
    onOpenProject: ((name: String, path: String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val query = search.trim()
    val filtered = remember(state.repos, query) {
        if (query.isEmpty()) state.repos
        else state.repos.filter { repo ->
            repo.fullName.contains(query, ignoreCase = true) ||
                repo.name.contains(query, ignoreCase = true) ||
                repo.description?.contains(query, ignoreCase = true) == true ||
                repo.language?.contains(query, ignoreCase = true) == true
        }
    }
    GitHubCardSurface {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    L.settings.gitHub.repositoriesCount(state.repos.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { github.loadRepos(force = true) },
                    enabled = !state.reposLoading && state.cloning == null && state.syncing == null && !state.installingTools,
                ) {
                    Text(L.settings.gitHub.reloadRepositories)
                }
            }
            OutlinedTextField(
                value = search,
                onValueChange = onSearchChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(L.settings.gitHub.searchRepositories) },
            )
            if (state.reposLoading && state.repos.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(L.settings.gitHub.loadingYourRepositories, color = colors.onSurfaceVariant)
                }
            } else if (state.reposError != null && state.repos.isEmpty()) {
                Text(state.reposError, style = MaterialTheme.typography.bodySmall, color = colors.error)
                OutlinedButton(onClick = { github.loadRepos(force = true) }) { Text(L.common.retry) }
            } else if (filtered.isEmpty()) {
                Text(
                    if (query.isNotEmpty()) L.settings.gitHub.noRepositoryMatchesQ(query)
                    else L.settings.gitHub.noRepositoriesYet,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            } else {
                if (state.reposLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                val busy = state.cloning != null || state.syncing != null || state.signingOut || state.installingTools
                filtered.take(visibleCount).forEachIndexed { index, repo ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
                    GitHubRepoRow(
                        github = github,
                        repo = repo,
                        busy = busy,
                        cloning = state.cloning == repo.fullName,
                        syncing = state.syncing == repo.fullName,
                        onOpenProject = onOpenProject,
                    )
                }
                val remaining = filtered.size - visibleCount
                if (remaining > 0) {
                    TextButton(onClick = onShowMore) {
                        Text(L.settings.gitHub.showMoreValueLeft(remaining))
                    }
                }
                if (state.reposError != null) {
                    Text(state.reposError, style = MaterialTheme.typography.bodySmall, color = colors.error)
                }
            }
        }
    }
}

@Composable
private fun GitHubRepoRow(
    github: GitHubProvisioner,
    repo: GitHubRepo,
    busy: Boolean,
    cloning: Boolean,
    syncing: Boolean,
    onOpenProject: ((name: String, path: String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                repo.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (repo.private) GitHubBadge(L.common.private)
            if (repo.fork) GitHubBadge(L.settings.gitHub.fork)
            if (repo.archived) GitHubBadge(L.settings.gitHub.archived)
            if (repo.cloned) GitHubBadge(L.github.desktop.cloned, primary = true)
        }
        Text(repo.fullName, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        repo.description?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurface)
        }
        val meta = buildList {
            repo.language?.takeIf { it.isNotBlank() }?.let { add(it) }
            repo.pushedAt?.take(10)?.takeIf { it.length == 10 }?.let { add(L.settings.gitHub.updatedValue(it)) }
            if (repo.stargazersCount > 0) add("★ ${repo.stargazersCount}")
        }
        if (meta.isNotEmpty()) {
            Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        val repoPath = repo.path
        if (repo.cloned && !repoPath.isNullOrBlank()) {
            Text(
                repoPath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = colors.onSurfaceVariant,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (repo.cloned) {
                OutlinedButton(
                    onClick = { github.syncRepo(repo.fullName) },
                    enabled = !busy,
                ) {
                    Text(if (syncing) L.github.desktop.syncing else L.github.desktop.sync)
                }
                if (!repoPath.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { openFolder(repoPath) },
                        enabled = !busy,
                    ) {
                        Text(L.github.desktop.openFolder)
                    }
                    if (onOpenProject != null) {
                        Button(
                            onClick = { onOpenProject(repo.name, repoPath) },
                            enabled = !busy,
                        ) {
                            Text(L.github.desktop.openProject)
                        }
                    }
                }
            } else {
                Button(
                    onClick = { github.cloneRepo(repo.fullName) },
                    enabled = !busy,
                ) {
                    Text(if (cloning) L.github.desktop.cloning else L.github.desktop.clone)
                }
            }
            repo.htmlUrl?.takeIf { it.isNotBlank() }?.let { url ->
                TextButton(onClick = { SystemDesktopUrlOpener.open(url) }, enabled = !busy) {
                    Text(L.settings.gitHub.openOnGithub)
                }
            }
        }
    }
}

@Composable
private fun GitHubBadge(text: String, primary: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (primary) colors.primaryContainer else colors.surfaceVariant,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (primary) colors.onPrimaryContainer else colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface, mono: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(0.4f),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = valueColor,
            fontFamily = if (mono) FontFamily.Monospace else null,
            modifier = Modifier.weight(0.6f),
        )
    }
}

@Composable
private fun GitHubCardSurface(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

private const val TOKEN_CREATE_URL =
    "https://github.com/settings/tokens/new?scopes=repo,read:org,workflow&description=AntiGem%20Universal%20PC"

private fun promptAndSignIn(github: GitHubProvisioner, parent: Component?) {
    val bytes = promptGitHubToken(
        parent,
        L.github.desktop.tokenPrompt,
        L.github.desktop.tokenPromptHint,
    ) ?: return
    github.signIn(bytes)
}

/** Native Swing password field so the PAT never enters Compose state; the character array is wiped afterwards. */
private fun promptGitHubToken(parent: Component?, title: String, hint: String): ByteArray? {
    val field = JPasswordField(36)
    val panel = JPanel(BorderLayout(0, 8)).apply {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        add(JLabel(hint), BorderLayout.NORTH)
        add(field, BorderLayout.CENTER)
    }
    val result = JOptionPane.showConfirmDialog(
        parent,
        panel,
        title,
        JOptionPane.OK_CANCEL_OPTION,
        JOptionPane.PLAIN_MESSAGE,
    )
    if (result != JOptionPane.OK_OPTION) {
        field.text = ""
        return null
    }
    val chars = field.password ?: return null
    field.text = ""
    val trimmed = trimTokenChars(chars)
    chars.fill('\u0000')
    if (trimmed.isEmpty()) return null
    return try {
        val buffer = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(trimmed))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        bytes
    } catch (_: Exception) {
        null
    } finally {
        trimmed.fill('\u0000')
    }
}

private fun trimTokenChars(chars: CharArray): CharArray {
    var start = 0
    var end = chars.size
    while (start < end && chars[start].isWhitespace()) start++
    while (end > start && chars[end - 1].isWhitespace()) end--
    return chars.copyOfRange(start, end)
}

private fun openFolder(path: String) {
    runCatching {
        val dir = File(path)
        if (!dir.isDirectory) return@runCatching
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
            Desktop.getDesktop().open(dir)
        } else if (System.getProperty("os.name").orEmpty().lowercase().contains("windows")) {
            ProcessBuilder("explorer.exe", dir.absolutePath).start()
        }
    }
}
