package com.orion.emu.ui

import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.orion.emu.inputcontrols.Binding
import com.orion.emu.inputcontrols.ExternalController
import com.orion.emu.inputcontrols.ExternalControllerBinding
import com.orion.emu.library.Bound
import com.orion.emu.library.Layouts
import com.orion.emu.math.Mathf
import kotlinx.coroutines.delay

/** What an input of a controller is called. */
private fun inputName(code: Int): String = when (code) {
    ExternalControllerBinding.AXIS_X_NEGATIVE.toInt() -> "Left stick, left"
    ExternalControllerBinding.AXIS_X_POSITIVE.toInt() -> "Left stick, right"
    ExternalControllerBinding.AXIS_Y_NEGATIVE.toInt() -> "Left stick, up"
    ExternalControllerBinding.AXIS_Y_POSITIVE.toInt() -> "Left stick, down"
    ExternalControllerBinding.AXIS_Z_NEGATIVE.toInt() -> "Right stick, left"
    ExternalControllerBinding.AXIS_Z_POSITIVE.toInt() -> "Right stick, right"
    ExternalControllerBinding.AXIS_RZ_NEGATIVE.toInt() -> "Right stick, up"
    ExternalControllerBinding.AXIS_RZ_POSITIVE.toInt() -> "Right stick, down"
    KeyEvent.KEYCODE_DPAD_UP -> "D-pad up"
    KeyEvent.KEYCODE_DPAD_DOWN -> "D-pad down"
    KeyEvent.KEYCODE_DPAD_LEFT -> "D-pad left"
    KeyEvent.KEYCODE_DPAD_RIGHT -> "D-pad right"
    KeyEvent.KEYCODE_BUTTON_THUMBL -> "Left stick click"
    KeyEvent.KEYCODE_BUTTON_THUMBR -> "Right stick click"
    KeyEvent.KEYCODE_BUTTON_L2 -> "Left trigger"
    KeyEvent.KEYCODE_BUTTON_R2 -> "Right trigger"
    KeyEvent.KEYCODE_BUTTON_START -> "Start"
    KeyEvent.KEYCODE_BUTTON_SELECT -> "Select"
    else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").let {
        if (it.startsWith("BUTTON_")) "${it.removePrefix("BUTTON_")} button" else words(it)
    }
}

private fun words(name: String) = name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }

/** What an input is made to do. */
internal fun actionName(binding: Binding): String = when {
    binding == Binding.NONE -> "Nothing"
    binding.isMouse -> "Mouse: ${words(binding.toString()).lowercase()}"
    binding.isGamepad -> "Gamepad: ${words(binding.toString()).lowercase()}"
    else -> binding.toString()
}

private fun choices(kind: Int): List<Binding> = when (kind) {
    1 -> Binding.mouseBindingValues()
    2 -> Binding.gamepadBindingValues()
    else -> Binding.keyboardBindingValues()
}.toList()

/** What the buttons and sticks of one controller do under a layout. Pressing one on the controller adds it here. */
@Composable
fun ControllerScreen(model: LibraryViewModel, layoutId: Int, controller: String, name: String) {
    val context = LocalContext.current
    val layouts = remember { Layouts(context) }
    val bound = remember { mutableStateListOf<Bound>().apply { addAll(runCatching { layouts.bindings(layoutId, controller) }.getOrDefault(emptyList())) } }
    // the input last pressed lights up; the count makes the same one light up again
    var lit by remember { mutableStateOf<Int?>(null) }
    var presses by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf<Bound?>(null) }
    val list = rememberLazyListState()

    fun save() = model.changeLayouts { layouts.saveBindings(layoutId, controller, name, bound.toList()) }

    fun pressed(code: Int) {
        if (code == KeyEvent.KEYCODE_UNKNOWN) return
        if (bound.none { it.input == code }) {
            bound.add(Bound(code, Binding.NONE))
            save()
        }
        if (lit != code) {
            lit = code
            presses++
        }
    }

    DisposableEffect(controller) {
        val reader = ExternalController().apply { id = controller }
        val listener: (InputEvent) -> Boolean = listener@{ event ->
            if (event.device?.descriptor != controller) return@listener false
            when (event) {
                is KeyEvent -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) pressed(event.keyCode)
                    true
                }
                is MotionEvent -> if (!reader.updateStateFromMotionEvent(event)) false else {
                    val state = reader.state
                    if (state.isPressed(ExternalController.IDX_BUTTON_L2.toInt())) pressed(KeyEvent.KEYCODE_BUTTON_L2)
                    if (state.isPressed(ExternalController.IDX_BUTTON_R2.toInt())) pressed(KeyEvent.KEYCODE_BUTTON_R2)
                    listOf(
                        MotionEvent.AXIS_X to state.thumbLX, MotionEvent.AXIS_Y to state.thumbLY,
                        MotionEvent.AXIS_Z to state.thumbRX, MotionEvent.AXIS_RZ to state.thumbRY,
                        MotionEvent.AXIS_HAT_X to state.getDPadX().toFloat(), MotionEvent.AXIS_HAT_Y to state.getDPadY().toFloat(),
                    ).forEach { (axis, value) ->
                        val sign = Mathf.sign(value)
                        if (sign.toInt() != 0) pressed(ExternalControllerBinding.getKeyCodeForAxis(axis, sign))
                    }
                    true
                }
                else -> false
            }
        }
        model.padListener = listener
        onDispose { if (model.padListener === listener) model.padListener = null }
    }

    LaunchedEffect(presses) {
        val code = lit ?: return@LaunchedEffect
        val at = bound.indexOfFirst { it.input == code }
        // the hint comes before the list
        if (at >= 0) list.animateScrollToItem(at + 1)
        delay(700)
        lit = null
    }

    val screen = LocalScreenful.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val page = PaddingValues(
        start = safe.calculateStartPadding(direction) + screen.gutter, end = safe.calculateEndPadding(direction) + screen.gutter,
        top = safe.calculateTopPadding() + 10.dp, bottom = safe.calculateBottomPadding() + 16.dp,
    )
    val wide = Modifier.widthIn(max = 620.dp)

    PinnedPage(page, scrolled = { list.canScrollBackward }, header = { ScreenTitle(name, "Controller", wide, onBack = { model.back() }) }) { inner ->
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = inner, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                SettingsGroup(null, wide) {
                    SettingRow(
                        "Press a button or move a stick",
                        detail = if (bound.isEmpty()) "It appears here; tap it to choose what it does. Everything else keeps working as a gamepad."
                        else "To add it. Everything not listed keeps working as a gamepad.",
                        icon = Icons.Pad,
                    )
                }
            }
            items(bound, key = { it.input }) { one ->
                val glow by animateColorAsState(if (lit == one.input) Amber.copy(alpha = 0.25f) else Color.Transparent, label = "pressed")
                SettingsGroup(null, wide) {
                    SettingRow(
                        inputName(one.input), Modifier.background(glow), value = actionName(one.binding),
                        onClick = { choosing = one },
                        trailing = {
                            RoundButton(Icons.Trash, "Remove ${inputName(one.input)}", size = 34.dp) {
                                bound.remove(one)
                                save()
                            }
                        },
                    )
                }
            }
        }
    }

    choosing?.let { one ->
        key(one.input) {
            ActionPicker(inputName(one.input), one.binding, { choosing = null }) { binding ->
                choosing = null
                val at = bound.indexOfFirst { it.input == one.input }
                if (at >= 0) {
                    bound[at] = Bound(one.input, binding)
                    save()
                }
            }
        }
    }
}

@Composable
internal fun ActionPicker(title: String, current: Binding, close: () -> Unit, choose: (Binding) -> Unit) {
    var kind by remember { mutableIntStateOf(if (current.isMouse) 1 else if (current.isGamepad) 2 else 0) }
    var term by remember { mutableStateOf("") }
    val found = remember(kind, term) { choices(kind).filter { actionName(it).contains(term.trim(), ignoreCase = true) } }
    GlassDialog(title, close, scrolls = false) {
        Segmented(listOf("Keyboard", "Mouse", "Gamepad"), kind, Modifier.fillMaxWidth()) { kind = it }
        Spacer(Modifier.height(8.dp))
        if (kind == 0) {
            GlassField(term, { term = it }, "Search keys", icon = Icons.Search)
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(found, key = { it.name }) { binding ->
                SettingRow(actionName(binding), onClick = { choose(binding) }, trailing = { Tick(binding == current) })
            }
        }
    }
}
