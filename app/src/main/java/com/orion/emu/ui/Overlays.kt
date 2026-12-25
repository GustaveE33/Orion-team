package com.orion.emu.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.orion.emu.library.DxvkOverlay

private val ITEM_ICONS: Map<String, ImageVector> = mapOf(
    "fps" to Icons.Gauge, "frametimes" to Icons.Levels, "api" to Icons.Cube, "version" to Icons.Hash, "devinfo" to Icons.Card,
    "gpuload" to Icons.Cpu, "memory" to Icons.Memory, "compiler" to Icons.Bolt, "drawcalls" to Icons.Shapes,
    "submissions" to Icons.Present, "pipelines" to Icons.Fork, "descriptors" to Icons.Braces, "cs" to Icons.Sync,
    "samplers" to Icons.Picture, "allocations" to Icons.Disk, "ffshaders" to Icons.Layers, "swvp" to Icons.Cpu,
)

/** The names the two overlays of the Direct3D layers go by, as the game page shows them. */
fun dxmlOverlayText(value: String) = when (value) {
    "off" -> "Off"
    "dark" -> "Dark"
    else -> "Glass"
}

/** Everything DXVK's own overlay can show, each switched on its own. [version] is the DXVK that will draw it. */
@Composable
fun DxvkOverlayDialog(value: String, version: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var choice by remember { mutableStateOf(DxvkOverlay.read(value)) }
    GlassDialog(
        "DXVK HUD", onDismiss,
        actions = {
            ButtonRow {
                GlassButton("Cancel", onClick = onDismiss)
                AccentButton("Save") { onSave(DxvkOverlay.write(choice)) }
            }
        },
    ) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton("Nothing", Modifier.weight(1f)) { choice = choice.copy(items = emptySet()) }
            GlassButton("Basics", Modifier.weight(1f)) { choice = choice.copy(items = setOf("fps", "api", "version", "gpuload")) }
            GlassButton("All", Modifier.weight(1f)) { choice = choice.copy(items = DxvkOverlay.ITEMS.map { it.id }.toSet()) }
        }
        DxvkOverlay.ITEMS.forEach { item ->
            val on = item.id in choice.items
            val flip = { choice = choice.copy(items = if (on) choice.items - item.id else choice.items + item.id) }
            val missing = !DxvkOverlay.draws(version, item)
            SettingRow(
                item.title, detail = if (missing) "Needs DXVK ${item.since} or newer" else item.detail,
                onClick = flip, trailing = { Toggle(on) { flip() } }, icon = ITEM_ICONS[item.id], focusToggleAtTrailing = true,
            )
        }
        Label("Size")
        Segmented(DxvkOverlay.SIZES.map { it.first }, DxvkOverlay.SIZES.indexOfFirst { it.second == choice.size }.coerceAtLeast(0), Modifier.fillMaxWidth()) {
            choice = choice.copy(size = DxvkOverlay.SIZES[it].second)
        }
        Label("Opacity")
        Segmented(DxvkOverlay.OPACITIES.map { it.first }, DxvkOverlay.OPACITIES.indexOfFirst { it.second == choice.opacity }.coerceAtLeast(0), Modifier.fillMaxWidth()) {
            choice = choice.copy(opacity = DxvkOverlay.OPACITIES[it].second)
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(com.orion.emu.i18n.Tr.t(text).uppercase(), Modifier.padding(start = 6.dp, top = 12.dp, bottom = 6.dp), color = InkFaint, style = MaterialTheme.typography.labelMedium)
}
