package ai.antigem.desktop

import ai.antigem.desktop.profile.DesktopAppearancePrefs
import ai.antigem.desktop.theme.DesktopTheme
import ai.antigem.theme.ChatType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import java.util.Locale

/** Language the system suggests: Spanish when Windows itself is in Spanish, English otherwise. */
internal fun systemDefaultLanguageId(): String =
    if (Locale.getDefault().language.equals("es", ignoreCase = true)) "es" else "en"

/**
 * First-run language chooser. Shown before the main shell only when no language has been chosen yet
 * (and no --language= flag was passed), so the interface can open directly in Spanish.
 */
@Composable
internal fun FirstRunLanguageWindow(onChoose: (String) -> Unit) {
    val state = rememberWindowState(
        position = WindowPosition(Alignment.Center),
        width = 480.dp,
        height = 400.dp,
    )
    val language = DesktopLanguage.state
    Window(
        onCloseRequest = { onChoose(systemDefaultLanguageId()) },
        title = "AntiGem",
        state = state,
        resizable = false,
    ) {
        DesktopTheme(
            prefs = DesktopAppearancePrefs(),
            languageVersion = language.version,
            rtl = language.rtl,
            window = window,
        ) {
            val colors = MaterialTheme.colorScheme
            Column(
                modifier = Modifier.fillMaxSize().padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    "Elige tu idioma · Choose your language",
                    style = ChatType.title,
                    color = colors.onSurface,
                )
                Text(
                    "Puedes cambiarlo cuando quieras en Ajustes · You can change it later in Settings",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.padding(top = 4.dp))
                DesktopLanguage.CHOICES.forEach { choice ->
                    val recommended = choice.id == systemDefaultLanguageId()
                    Surface(
                        onClick = { onChoose(choice.id) },
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().testTag("first-run-language-${choice.id}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(choice.nativeName, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                                if (choice.nativeName != choice.englishName) {
                                    Text(
                                        choice.englishName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            if (recommended) {
                                Text(
                                    "Recomendado · Recommended",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                )
                            }
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "AntiGem Universal PC",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}
