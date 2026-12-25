package com.orion.emu.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import com.orion.emu.i18n.counted
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.orion.emu.core.StringUtils
import com.orion.emu.library.GameLibrary
import com.orion.emu.library.SetupBundle
import com.orion.emu.library.SetupBundle.Category
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Selective Backup and Restore: choose which parts of Orion (settings & library, system files & Proton,
 * store logins & libraries for Steam/GOG/Epic, and game saves & cloud state) to export or restore.
 */
@Composable
fun BackupScreen(model: LibraryViewModel, host: Host) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf<String?>(null) }
    var workLabel by remember { mutableStateOf("") }
    var workProgress by remember { mutableFloatStateOf(0f) }
    var confirmingDelete by remember { mutableStateOf(false) }

    val summary = remember(revision, model.fileAccess) { SetupBundle.inspect(context) }

    val exportSelection = remember {
        mutableStateMapOf<Category, Boolean>().apply {
            Category.entries.forEach { put(it, true) }
        }
    }
    val restoreSelection = remember(summary) {
        mutableStateMapOf<Category, Boolean>().apply {
            Category.entries.forEach { put(it, it in (summary?.available ?: emptySet())) }
        }
    }

    val list = rememberLazyListState()
    val screen = LocalScreenful.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val page = PaddingValues(
        start = safe.calculateStartPadding(direction) + screen.gutter,
        end = safe.calculateEndPadding(direction) + screen.gutter,
        top = safe.calculateTopPadding() + 10.dp,
        bottom = safe.calculateBottomPadding() + 16.dp,
    )
    val wide = Modifier.widthIn(max = 620.dp)

    fun categoryIcon(cat: Category) = when (cat) {
        Category.SETTINGS -> Icons.Sliders
        Category.SYSTEM -> Icons.Package
        Category.ACCOUNTS -> Icons.Key
        Category.SAVES -> Icons.Save
    }

    PinnedPage(
        page,
        scrolled = { list.canScrollBackward },
        header = { ScreenTitle("Backup and restore", modifier = wide, onBack = { model.back() }) },
    ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = inner,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (!model.fileAccess) {
                item {
                    SettingsGroup("Permission needed", wide) {
                        SettingRow(
                            "Allow Orion to manage files",
                            icon = Icons.Folder,
                            detail = "Backups are saved in ${SetupBundle.folder(context).path}, which survives uninstalls",
                            onClick = { host.requestFileAccess() },
                        )
                    }
                }
            }

            if (working != null) {
                item {
                    SettingsGroup(if (working == "backup") "Backing up" else "Restoring", wide) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(workLabel.ifEmpty { "Working…" }, color = Ink, style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(
                                progress = { workProgress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                                color = Amber,
                                trackColor = Color(0x26FFFFFF),
                                gapSize = 0.dp,
                                drawStopIndicator = {},
                            )
                        }
                    }
                }
            }

            item {
                val chosen = Category.entries.filter { exportSelection[it] == true }.toSet()
                SettingsGroup("Backup", wide) {
                    Category.entries.forEach { cat ->
                        val checked = exportSelection[cat] == true
                        SettingRow(
                            cat.title,
                            detail = cat.detail,
                            icon = categoryIcon(cat),
                            onClick = if (working != null) null else ({ exportSelection[cat] = !checked }),
                            trailing = {
                                Toggle(checked) { exportSelection[cat] = it }
                            },
                            focusToggleAtTrailing = true,
                        )
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                        AccentButton(
                            "Backup selected",
                            Modifier.fillMaxWidth(),
                            enabled = model.fileAccess && working == null && chosen.isNotEmpty(),
                        ) {
                            working = "backup"
                            workLabel = "Preparing backup…"
                            workProgress = 0.05f
                            scope.launch {
                                val res = runCatching {
                                    withContext(Dispatchers.IO) {
                                        SetupBundle.exportAll(context, chosen) { pct, status ->
                                            scope.launch(Dispatchers.Main) {
                                                workLabel = "$status ($pct%)"
                                                workProgress = pct / 100f
                                            }
                                        }
                                    }
                                }
                                working = null
                                revision++
                                model.message = res.fold(
                                    onSuccess = { "Backed up ${chosen.size} items to Orion/SetupBackup" },
                                    onFailure = { it.message ?: "Backup failed" },
                                )
                            }
                        }
                    }
                }
            }

            item {
                SettingsGroup("Restore", wide) {
                    if (summary == null) {
                        Text(
                            if (model.fileAccess) "No backup found yet in ${SetupBundle.folder(context).path}. Create a backup above first."
                            else "Orion looks for your backup in ${SetupBundle.folder(context).path}.",
                            Modifier.padding(14.dp),
                            color = InkSoft,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        val stamp = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(summary.created))
                        val metaLine = buildList {
                            add(counted(summary.containers, "container", "containers"))
                            if (summary.games > 0) add(counted(summary.games, "game", "games"))
                            if (summary.accounts.isNotEmpty()) add(summary.accounts.joinToString("/"))
                            add(StringUtils.formatBytes(summary.sizeBytes))
                        }.joinToString(" · ")
                        SettingRow(
                            "Saved backup ($stamp)",
                            detail = metaLine,
                            icon = Icons.Clock,
                            trailing = {},
                        )
                        Category.entries.forEach { cat ->
                            val inBackup = cat in summary.available
                            val checked = inBackup && restoreSelection[cat] == true
                            SettingRow(
                                cat.title,
                                detail = if (inBackup) cat.detail else "Not included in this backup",
                                icon = categoryIcon(cat),
                                onClick = if (working != null || !inBackup) null else ({ restoreSelection[cat] = !checked }),
                                trailing = {
                                    Toggle(checked) {
                                        if (inBackup) restoreSelection[cat] = it
                                    }
                                },
                                focusToggleAtTrailing = true,
                            )
                        }
                        val wanted = Category.entries.filter { it in summary.available && restoreSelection[it] == true }.toSet()
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AccentButton(
                                "Restore selected",
                                Modifier.fillMaxWidth(),
                                enabled = model.fileAccess && working == null && wanted.isNotEmpty(),
                            ) {
                                working = "restore"
                                workLabel = "Preparing restore…"
                                workProgress = 0.05f
                                scope.launch {
                                    val res = runCatching {
                                        withContext(Dispatchers.IO) {
                                            SetupBundle.importAll(context, GameLibrary(context), wanted) { pct, status ->
                                                scope.launch(Dispatchers.Main) {
                                                    workLabel = "$status ($pct%)"
                                                    workProgress = pct / 100f
                                                }
                                            }
                                        }
                                    }
                                    if (res.isSuccess) {
                                        model.applyRestoredState(refreshStores = Category.ACCOUNTS in wanted)
                                    }
                                    working = null
                                    model.message = res.fold(
                                        onSuccess = { "Restored ${wanted.size} categories cleanly" },
                                        onFailure = { it.message ?: "Restore failed" },
                                    )
                                }
                            }
                            GlassButton(
                                "Delete saved backup",
                                Modifier.fillMaxWidth(),
                                enabled = working == null,
                            ) { confirmingDelete = true }
                        }
                    }
                }
            }

            item {
                Text(
                    "Backups are saved in /sdcard/Orion/SetupBackup so they stay even when Orion is uninstalled, and can also be imported automatically on the very first launch screen. Uncheck Store logins before sharing a backup with others.",
                    wide.padding(horizontal = 8.dp),
                    color = InkFaint,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    if (confirmingDelete) {
        GlassDialog("Delete saved backup?", { confirmingDelete = false }) {
            Text(
                "Removes Orion/SetupBackup from your storage. Your current installed app and games stay.",
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                color = InkSoft,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(14.dp))
            ButtonRow {
                GlassButton("Cancel") { confirmingDelete = false }
                GlassButton("Delete", tint = Danger) {
                    confirmingDelete = false
                    scope.launch {
                        withContext(Dispatchers.IO) { SetupBundle.deleteBackup(context) }
                        revision++
                        model.message = "Deleted SetupBackup"
                    }
                }
            }
        }
    }
}
