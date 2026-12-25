package com.orion.emu.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.orion.emu.container.ContainerManager
import com.orion.emu.library.RuntimeDownloads
import com.orion.emu.library.RuntimeJob
import com.orion.emu.library.RuntimeState
import com.orion.emu.library.Runtimes
import com.orion.emu.library.WindowsRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the dialog needs, read before it opens so that it opens whole and does not change in front of the player. */
class RuntimesLoaded(val catalog: List<WindowsRuntime>, val known: Map<String, RuntimeState>)

/** What fits the container, and what each runtime is in it: read where the installers left their notes. */
private fun load(context: android.content.Context, containerId: Int, clean: Boolean): RuntimesLoaded {
    val container = ContainerManager(context).getContainerById(containerId) ?: return RuntimesLoaded(emptyList(), emptyMap())
    // the installers and the batch file of an earlier run are not needed any more, unless they are still on their way
    if (clean && !RuntimeDownloads.holds(containerId)) Runtimes.clean(container)
    val catalog = Runtimes.forContainer(context, container)
    return RuntimesLoaded(catalog, catalog.associate { it.id to Runtimes.state(container, it) })
}

/** The row in the Wine settings that opens the list of runtimes to add. */
@Composable
fun SetupEditor.RuntimesGroup(model: LibraryViewModel, host: Host) {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    // a session that installed runtimes ends, and this page is shown again
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) round++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val loaded by produceState<RuntimesLoaded?>(null, setup.containerId, round) {
        value = withContext(Dispatchers.IO) { load(context, setup.containerId, clean = true) }
    }
    val job by RuntimeDownloads.state.collectAsState()
    val installed = loaded?.known?.count { it.value.installed } ?: 0
    SettingsGroup("Windows runtimes") {
        SettingRow(
            "Add runtimes", detail = "Visual C++, PhysX, OpenAL, Wine Mono and Wine Gecko, from the makers' own servers",
            value = when {
                job?.running == true && job?.containerId == setup.containerId -> "Downloading"
                installed > 0 -> "$installed added"
                else -> null
            },
            icon = Icons.Package,
            // the dialog opens when what it shows is read, so that it does not fill in after it is up
            onClick = loaded?.let { ready -> { dialog = { RuntimesDialog(model, host, ready) } } },
        )
    }
}

@Composable
private fun SetupEditor.RuntimesDialog(model: LibraryViewModel, host: Host, loaded: RuntimesLoaded) {
    val context = LocalContext.current
    val catalog = loaded.catalog
    val known = loaded.known
    // the download is not the dialog's: it goes on when the dialog is closed, or the app is left
    val job by RuntimeDownloads.state.collectAsState()
    var chosen by remember { mutableStateOf(setOf<String>()) }
    // what Verify found: nothing for a runtime that has not been looked at, an empty list when all its files are there
    var verdicts by remember { mutableStateOf(emptyMap<String, List<String>>()) }
    var checking by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var seenRunning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picked = catalog.filter { it.id in chosen }
    val running = job?.running == true
    val busy = running || checking
    val added = catalog.filter { known[it.id]?.installed == true }
    val ended = job?.takeIf { !it.running }

    // all is here and the install session starts: this dialog has nothing left to do
    if (running) seenRunning = true
    if (!running) stopping = false
    LaunchedEffect(job?.step, job == null) { if (seenRunning && (job == null || job?.step == RuntimeJob.Step.READY)) close() }

    fun verify() {
        checking = true
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                val container = ContainerManager(context).getContainerById(setup.containerId) ?: return@withContext emptyMap()
                added.associate { it.id to Runtimes.verify(container, it) }
            }
            verdicts = found
            // what is not whole is chosen to be put right
            chosen = chosen + found.filter { it.value.isNotEmpty() }.keys
            checking = false
        }
    }

    fun leave() {
        // how a try ended was shown, and is not shown again
        if (ended != null) RuntimeDownloads.consume(context)
        close()
    }

    GlassDialog(
        "Windows runtimes", { if (!checking) leave() },
        actions = {
            // beside the buttons, not in the list: the list is long, and what is happening must be seen
            job?.takeIf { it.running }?.let { now ->
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Text(if (stopping) "Stopping…" else now.label, color = Ink, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { now.fraction }, Modifier.fillMaxWidth(), color = Amber)
                    Text(
                        "You can close this. The download goes on, and Orion tells you when it is ready.",
                        Modifier.padding(top = 6.dp), color = InkSoft, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            ended?.problem?.let { Text(it, Modifier.padding(bottom = 8.dp), color = Danger, style = MaterialTheme.typography.bodyMedium) }
            ButtonRow {
                if (!running && added.isNotEmpty()) GlassButton(if (checking) "Looking…" else "Verify", enabled = !busy) { verify() }
                if (running) GlassButton(if (stopping) "Stopping…" else "Cancel", enabled = !stopping) {
                    stopping = true
                    RuntimeDownloads.cancel()
                }
                GlassButton(if (checking) "Wait" else "Close", enabled = !checking, onClick = ::leave)
                val again = picked.isNotEmpty() && picked.all { known[it.id]?.installed == true }
                AccentButton(
                    when {
                        picked.isEmpty() -> "Add"
                        again -> "Reinstall ${picked.size}"
                        else -> "Add ${picked.size}"
                    },
                    enabled = !busy && picked.isNotEmpty(),
                ) {
                    RuntimeDownloads.consume(context)
                    RuntimeDownloads.start(context, setup.containerId, setup.gameId, picked)
                }
            }
        },
    ) {
        Text(
            "Orion downloads each one from the server of the people who make it and checks it, then installs it inside this container with a short session that closes by itself.",
            Modifier.padding(bottom = 10.dp), color = InkSoft, style = MaterialTheme.typography.bodySmall,
        )
        var group = ""
        catalog.forEach { runtime ->
            if (runtime.group != group) {
                group = runtime.group
                Text(com.orion.emu.i18n.Tr.t(group).uppercase(), Modifier.padding(top = 8.dp, bottom = 2.dp, start = 4.dp), color = InkFaint, style = MaterialTheme.typography.labelMedium)
            }
            val state = known[runtime.id]
            val on = runtime.id in chosen
            val flip = {
                chosen = if (on) chosen - runtime.id else chosen + runtime.id
                // a new choice is a new start: what went wrong before is not about it
                if (ended != null) RuntimeDownloads.consume(context)
            }
            // Mono and Gecko are as big as the Wine build says; their rows say it in words
            val size = if (runtime.bytes > 0) " (${Formatter.formatShortFileSize(context, runtime.bytes)})" else ""
            val verdict = verdicts[runtime.id]
            val broken = !verdict.isNullOrEmpty()
            val status = when {
                state == null -> runtime.detail
                state.installed && verdict != null && !broken -> "Added, and all its files are there"
                state.installed && broken -> "Not whole: ${verdict?.joinToString()}"
                state.installed -> "Added. ${runtime.detail}"
                state.code != null -> "The last try ended with code ${state.code}. ${runtime.detail}"
                else -> runtime.detail
            }
            if (state?.installed == true) {
                // added already: nothing to switch on, only to put right
                SettingRow(
                    runtime.name, detail = if (verdict == null) "$status$size" else status, icon = Icons.Package,
                    onClick = if (busy) null else flip,
                    trailing = { GlassButton(if (on) "Will reinstall" else "Reinstall", tint = if (broken) Danger else if (on) Amber else InkSoft, enabled = !busy) { flip() } },
                )
            } else SettingRow(
                runtime.name, detail = "$status$size", icon = Icons.Package,
                onClick = if (busy) null else flip,
                trailing = { Toggle(on) { if (!busy) flip() } }, focusToggleAtTrailing = true,
            )
        }
    }
}
