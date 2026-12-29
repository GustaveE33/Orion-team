package com.orion.emu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.orion.emu.i18n.Text

internal enum class PadKeyboardAction { TEXT, SHIFT, BACKSPACE, DONE, CLOSE }

internal data class PadKeyboardKey(
    val label: String,
    val text: String = label,
    val action: PadKeyboardAction = PadKeyboardAction.TEXT,
    val weight: Float = 1f,
)

private object PadKeyboardLayout {
    val rows = listOf(
        "1234567890".map { PadKeyboardKey(it.toString()) },
        "qwertyuiop".map { PadKeyboardKey(it.toString()) },
        "asdfghjkl'".map { PadKeyboardKey(it.toString()) },
        listOf(PadKeyboardKey("Shift", action = PadKeyboardAction.SHIFT, weight = 1.6f)) +
            "zxcvbnm".map { PadKeyboardKey(it.toString()) } +
            listOf(PadKeyboardKey(","), PadKeyboardKey("."), PadKeyboardKey("Bksp", action = PadKeyboardAction.BACKSPACE, weight = 1.6f)),
        listOf(PadKeyboardKey("Space", " ", weight = 4f)) + listOf("-", "_", "/", "@", ":").map { PadKeyboardKey(it) },
        listOf(
            PadKeyboardKey("Done", action = PadKeyboardAction.DONE, weight = 2f),
            PadKeyboardKey("Close", action = PadKeyboardAction.CLOSE),
        ),
    )
}

/** Current key highlighted and moved by the controller's D-pad. */
internal class PadKeyboardState {
    var row by mutableIntStateOf(1)
        private set
    var column by mutableIntStateOf(0)
        private set
    var shift by mutableStateOf(false)

    val selected: PadKeyboardKey get() = PadKeyboardLayout.rows[row][column]

    fun move(keyCode: Int) {
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_UP -> row = (row - 1).coerceAtLeast(0)
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> row = (row + 1).coerceAtMost(PadKeyboardLayout.rows.lastIndex)
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> column = (column - 1).coerceAtLeast(0)
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> column = (column + 1).coerceAtMost(PadKeyboardLayout.rows[row].lastIndex)
        }
        column = column.coerceAtMost(PadKeyboardLayout.rows[row].lastIndex)
    }
}

/** A keyboard overlay navigated with the D-pad, selected with A and dismissed with B. */
@Composable
internal fun PadKeyboardDialog(
    state: PadKeyboardState,
    onPress: (PadKeyboardKey) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(12.dp)
                    .clip(RoundedCornerShape(20.dp)).background(SheetFill)
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(20.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Keyboard", Modifier.padding(start = 4.dp, bottom = 2.dp), color = Ink)
                PadKeyboardLayout.rows.forEachIndexed { rowIndex, keys ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        keys.forEachIndexed { columnIndex, key ->
                            val selected = rowIndex == state.row && columnIndex == state.column
                            Box(
                                Modifier.weight(key.weight).height(42.dp).clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) Amber.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f))
                                    .border(if (selected) 2.dp else 1.dp, if (selected) Amber else Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                                    .clickable { onPress(key) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (key.action == PadKeyboardAction.TEXT && key.text.length == 1 && key.text[0].isLetter() && state.shift)
                                        key.text.uppercase() else key.label,
                                    color = if (selected) Amber else Ink,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
