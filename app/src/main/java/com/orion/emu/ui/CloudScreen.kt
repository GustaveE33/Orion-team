package com.orion.emu.ui

import com.orion.emu.library.Connection
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orion.emu.library.CloudBackend
import com.orion.emu.library.CloudReport
import com.orion.emu.library.SaveFile
import com.orion.emu.library.SaveSide
import com.orion.emu.library.SaveState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One game's cloud saves and what is being done with them; one thing at a time. */
class CloudModel(private val saves: CloudBackend, private val scope: CoroutineScope) {
    /** The store whose cloud this is, as the screens say it. */
    val store get() = saves.store

    var report by mutableStateOf<CloudReport?>(null)
        private set
    /** What is going on right now, or null. */
    var doing by mutableStateOf<String?>(null)
        private set
    /** How the last thing ended. */
    var outcome by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var auto by mutableStateOf(saves.automatic)
    var automatic: Boolean
        get() = auto
        set(value) {
            auto = value
            saves.automatic = value
        }

    fun check() = run("Comparing with ${saves.store}'s cloud…") {
        val found = saves.look()
        report = found
        "Checked just now"
    }

    fun fetch(files: List<SaveFile>) = run("Getting ${count(files.size)} from ${saves.store}…") {
        val found = checkNotNull(report)
        val got = saves.fetch(found, files) { doing = "Getting from ${saves.store}: $it of ${files.size}…" }
        doing = "Checking the result…"
        report = saves.look()
        "${count(got)} fetched from ${saves.store}. The files replaced were kept aside."
    }

    fun send(files: List<SaveFile>) = run("Sending ${count(files.size)} to ${saves.store}…") {
        val found = checkNotNull(report)
        val sent = saves.send(found, files) { doing = "Sending to ${saves.store}: $it of ${files.size}…" }
        doing = "Checking the result…"
        report = saves.look()
        "${count(sent)} sent to ${saves.store}"
    }

    private fun run(what: String, work: suspend () -> String) {
        if (doing != null) return
        doing = what
        outcome = null
        scope.launch {
            try {
                outcome = work()
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                outcome = e.message ?: "${saves.store}'s cloud could not be reached."
                failed = true
            } finally {
                doing = null
            }
        }
    }
}

private fun count(files: Int) = if (files == 1) "1 save file" else "$files save files"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CloudScreen(model: LibraryViewModel, store: String, key: String, game: String, containerId: Int) {
    val cloud = remember(store, key, containerId) { model.cloud(store, key, containerId) }
    val name = cloud?.store ?: "the store"
    var asking by remember { mutableStateOf<List<SaveFile>?>(null) }
    val context = LocalContext.current
    val missing = missingLink()
    LaunchedEffect(cloud) { if (Connection.possible(context)) cloud?.check() }
    OnReconnect { cloud?.check() }
    val state = rememberLazyListState()
    val page = WindowInsets.safeDrawing.asPaddingValues()
    val wide = Modifier.widthIn(max = 620.dp)
    val padding = PaddingValues(start = 18.dp, end = 18.dp, top = page.calculateTopPadding() + 12.dp, bottom = page.calculateBottomPadding() + 18.dp)
    val files = cloud?.report?.files.orEmpty()
    val incoming = files.filter { it.fromCloud }
    val outgoing = files.filter { it.toCloud }

    asking?.let { chosen ->
        GlassDialog(
            "Send to $name's cloud?", { asking = null },
            actions = {
                ButtonRow {
                    GlassButton("Cancel") { asking = null }
                    AccentButton("Send") {
                        asking = null
                        cloud?.send(chosen)
                    }
                }
            },
        ) {
            Text(
                "${count(chosen.size)} from this phone will be put into your $name account's cloud, where your other computers get them. " +
                    "What the cloud holds now is copied to this phone first.",
                Modifier.padding(horizontal = 4.dp), color = InkSoft, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    PinnedPage(
        padding, scrolled = { state.canScrollBackward },
        header = { ScreenTitle("Cloud saves", game, wide, onBack = { model.back() }) },
    ) { inner ->
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = inner, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (cloud == null) {
                item { Text("This game's container is missing.", color = InkSoft, style = MaterialTheme.typography.bodyMedium) }
                return@LazyColumn
            }
            if (missing != null) item { OfflineCard(missing, "Comparing, getting and sending saves needs the internet. The saves on the phone stay as they are.", wide) }
            item {
                Column(wide.fillMaxWidth().glass(RoundedCornerShape(20.dp), LocalCard.current).padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (cloud.doing != null) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Amber, strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(cloud.doing ?: headline(cloud.report, cloud.failed, name), color = Ink, style = MaterialTheme.typography.titleMedium)
                    }
                    val idle = cloud.doing == null && missing == null
                    // the line is there while something runs too, so that the card and what is under it stay put
                    Text(
                        if (idle) cloud.outcome.orEmpty() else "", Modifier.padding(top = 4.dp),
                        color = if (cloud.failed) Amber else InkSoft, style = MaterialTheme.typography.bodyMedium, minLines = 1,
                    )
                    Spacer(Modifier.height(14.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // first, so that it stays under the finger when the others come
                        GlassButton("Check again", Modifier.height(44.dp), enabled = idle) { cloud.check() }
                        if (incoming.isNotEmpty()) AccentButton("Get ${incoming.size} from $name", enabled = idle) { cloud.fetch(incoming) }
                        if (outgoing.isNotEmpty()) GlassButton("Send ${outgoing.size} to $name", Modifier.height(44.dp), enabled = idle) { asking = outgoing }
                    }
                }
            }
            item {
                Column(wide.fillMaxWidth().glass(RoundedCornerShape(20.dp), LocalCard.current).padding(vertical = 3.dp)) {
                    SettingRow(
                        "Sync automatically", detail = "Gets newer saves before the game starts and sends yours after it ends",
                        trailing = { Toggle(cloud.automatic) { cloud.automatic = it } }, focusToggleAtTrailing = true,
                    )
                }
            }
            items(files, key = { it.name }) { file -> SaveCard(file, wide, name, idle = cloud.doing == null && missing == null, get = { cloud.fetch(listOf(file)) }, put = { asking = listOf(file) }) }
        }
    }
}

private fun headline(report: CloudReport?, failed: Boolean, store: String): String {
    val files = report?.files ?: return if (failed) "Not checked" else "Cloud saves"
    val differ = files.count { it.state == SaveState.BOTH }
    val incoming = files.count { it.fromCloud }
    val outgoing = files.count { it.toCloud }
    return when {
        files.isEmpty() -> "No saves yet, here or in $store's cloud"
        differ > 0 -> "${count(differ)} to choose between"
        incoming > 0 && outgoing > 0 -> "Both sides have something new"
        incoming > 0 -> "$store's cloud has something new"
        outgoing > 0 -> "This phone has something new"
        files.all { it.state == SaveState.SAME } -> "Everything matches $store's cloud"
        else -> "Nothing to do by itself"
    }
}

@Composable
private fun SaveCard(file: SaveFile, modifier: Modifier, store: String, idle: Boolean, get: () -> Unit, put: () -> Unit) {
    val name = file.name.substringAfterLast('/').substringAfterLast('%')
    val folder = file.name.removeSuffix(name).trimEnd('/').replace(Regex("^%(\\w+)%"), "$1/").trimEnd('/')
    Column(modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp), LocalCard.current).padding(14.dp)) {
        Text(name, color = Ink, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (folder.isNotEmpty()) Text(folder, color = InkFaint, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val settled = file.state == SaveState.SAME
        Text(label(file.state, store), Modifier.padding(top = 4.dp), color = if (settled) InkSoft else Amber, style = MaterialTheme.typography.labelLarge)
        if (settled) file.phone?.let { Detail(null, it) }
        else {
            file.cloud?.let { Detail(store, it) }
            file.phone?.let { Detail("Phone", it) }
        }
        val fetches = file.state == SaveState.BOTH || file.state == SaveState.GONE_FROM_PHONE
        val sends = file.state == SaveState.BOTH || file.state == SaveState.GONE_FROM_CLOUD
        if (fetches || sends) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (fetches) GlassButton(if (file.state == SaveState.BOTH) "Keep $store's" else "Bring back", enabled = idle, onClick = get)
            if (sends) GlassButton(if (file.state == SaveState.BOTH) "Keep the phone's" else "Send again", enabled = idle, onClick = put)
        }
    }
}

@Composable
private fun Detail(side: String?, what: SaveSide) {
    val context = LocalContext.current
    val size = Formatter.formatShortFileSize(context, what.size)
    val time = DateUtils.formatDateTime(context, what.time * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
    Text(listOfNotNull(side, size, time).joinToString(" · "), color = InkSoft, style = MaterialTheme.typography.bodySmall)
}

private fun label(state: SaveState, store: String) = when (state) {
    SaveState.SAME -> "Matches $store"
    SaveState.ONLY_CLOUD -> "Only in $store's cloud"
    SaveState.ONLY_PHONE -> "Only on this phone"
    SaveState.NEWER_CLOUD -> "Newer in $store's cloud"
    SaveState.NEWER_PHONE -> "Newer on this phone"
    SaveState.BOTH -> "Different on each side"
    SaveState.GONE_FROM_PHONE -> "Deleted on this phone"
    SaveState.GONE_FROM_CLOUD -> "Deleted from $store's cloud"
    SaveState.NO_PLACE -> "Orion does not know where this goes"
}
