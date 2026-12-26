package ai.antigem.desktop.shell

import ai.antigem.desktop.LocalBridgeState
import ai.antigem.desktop.OpenCodeProvisioner
import ai.antigem.desktop.OpenCodeState
import ai.antigem.i18n.L
import ai.antigem.i18n.L.desktopAttach as T
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Status of the bundled local bridge and of the OpenCode CLI it installs and runs.
 * Used on the main workbench and in Settings -> OpenCode.
 */
@Composable
internal fun OpenCodeCard(
    openCode: OpenCodeProvisioner?,
    bridgeState: LocalBridgeState?,
    modifier: Modifier = Modifier,
    onRetryBridge: (() -> Unit)? = null,
    onOpenChat: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val fallback = remember { MutableStateFlow<OpenCodeState>(OpenCodeState.Idle) }
    val state by (openCode?.state ?: fallback).collectAsState()
    val currentState = state
    val bridgeReady = bridgeState == null || bridgeState is LocalBridgeState.Running
    val bridgeFailed = bridgeState is LocalBridgeState.Failed
    val busy = openCode != null && bridgeReady &&
        (currentState is OpenCodeState.Checking || currentState is OpenCodeState.Installing)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                L.opencode.settings.opencodeCli,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            bridgeState?.let { bridge ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(T.bridge, Modifier.weight(1f), color = colors.onSurface)
                    Text(
                        when (bridge) {
                            LocalBridgeState.Idle -> T.unknown
                            LocalBridgeState.Starting -> T.starting
                            is LocalBridgeState.Running -> T.reachable
                            is LocalBridgeState.Failed -> L.common.failed
                        },
                        color = if (bridge is LocalBridgeState.Failed) colors.error else colors.primary,
                        fontWeight = FontWeight.Medium,
                    )
                    if (bridge is LocalBridgeState.Failed && onRetryBridge != null &&
                        bridge.reason != LocalBridgeState.Reason.UNSUPPORTED
                    ) {
                        TextButton(onClick = onRetryBridge) { Text(L.common.retry) }
                    }
                }
                if (bridge is LocalBridgeState.Failed) {
                    val reason = when (bridge.reason) {
                        LocalBridgeState.Reason.NOT_FOUND -> "agy_ide_bridge.exe · " + T.unavailable
                        LocalBridgeState.Reason.UNSUPPORTED -> T.unavailable
                        LocalBridgeState.Reason.INCOMPATIBLE -> T.incompatible
                        LocalBridgeState.Reason.DID_NOT_START -> bridge.detail ?: L.common.failed
                    }
                    Text(reason, style = MaterialTheme.typography.bodySmall, color = colors.error)
                }
            }
            if (bridgeState != null) HorizontalDivider(color = colors.outlineVariant)

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("OpenCode", Modifier.weight(1f), color = colors.onSurface)
                Text(
                    when (currentState) {
                        OpenCodeState.Idle -> when {
                            openCode == null || bridgeFailed -> T.unavailable
                            bridgeReady -> T.checking
                            else -> T.unavailable
                        }
                        OpenCodeState.Checking -> if (bridgeReady) T.checking else T.unavailable
                        is OpenCodeState.Installing -> L.common.installing
                        is OpenCodeState.Ready -> (currentState.version ?: L.common.installed) + " · " +
                            if (currentState.running) T.running else T.stopped
                        is OpenCodeState.Failed -> L.common.failed
                    },
                    color = when (currentState) {
                        is OpenCodeState.Failed -> colors.error
                        is OpenCodeState.Ready ->
                            if (currentState.running) colors.primary else colors.onSurfaceVariant
                        else -> if (busy) colors.primary else colors.onSurfaceVariant
                    },
                    fontWeight = FontWeight.Medium,
                )
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (val current = currentState) {
                is OpenCodeState.Installing -> current.progress?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1)
                }
                is OpenCodeState.Ready -> {
                    current.message?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (current.running) {
                            if (onOpenChat != null) {
                                Button(onClick = onOpenChat) { Text(L.desktopOpenCode.open) }
                            }
                            OutlinedButton(onClick = { openCode?.restartServer() }, enabled = openCode != null) {
                                Text(L.opencode.settings.restartOpencode)
                            }
                        } else {
                            Button(onClick = { openCode?.retry() }, enabled = openCode != null) {
                                Text(L.opencode.settings.startOpencode)
                            }
                        }
                    }
                }
                is OpenCodeState.Failed -> {
                    Text(current.message, style = MaterialTheme.typography.bodySmall, color = colors.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { openCode?.retry() }, enabled = openCode != null) {
                            Text(L.common.retry)
                        }
                    }
                }
                else -> Unit
            }
        }
    }
}
