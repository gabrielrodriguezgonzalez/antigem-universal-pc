// Desktop dialogs and popups open in their own ComposeSceneLayer but inherit the composition locals of the screen
// that opened them, including the chat feed's SelectionContainer. Text inside the layer then registers with the
// parent selection manager, and deselection/redraw looks for a common ancestor across two layouts that have none:
// IllegalArgumentException("layouts are not part of the same hierarchy").
// Dialogs without selectable text clear the registrar; dialogs that need selection create their own inside.
package ai.antigem.desktop

import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable

@Composable
internal fun DesktopDialog(content: @Composable () -> Unit) {
    DisableSelection(content)
}
