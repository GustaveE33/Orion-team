package com.orion.emu.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import com.orion.emu.library.StorageVolumes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.orion.emu.library.ArtFinder
import com.orion.emu.library.LibraryShow
import com.orion.emu.steam.AntiCheat
import com.orion.emu.steam.Download
import com.orion.emu.steam.PUBLIC
import com.orion.emu.steam.SteamLanguages
import com.orion.emu.steam.Guard
import com.orion.emu.steam.SteamApp
import com.orion.emu.steam.SteamData
import com.orion.emu.steam.SteamDownloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Steam: signing in, the owned games, fetching them. What is installed is an ordinary game of the library. */
@Composable
fun SteamScreen(model: LibraryViewModel, host: Host) {
    val steam: SteamModel = viewModel()
    // what was read or signed in here shows up among the library's games
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { model.refresh() } }
    val downloads by SteamDownloads.state.collectAsState()
    val installs by SteamDownloads.installs.collectAsState()
    LaunchedEffect(installs) { steam.reload() }
    LaunchedEffect(steam.message) {
        steam.message?.let {
            model.message = it
            steam.message = null
        }
    }

    val missing = missingLink()
    OnReconnect { if (steam.account != null && steam.games.isNullOrEmpty()) steam.refresh() }

    val context = androidx.compose.ui.platform.LocalContext.current
    var byPassword by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var sweeping by remember { mutableStateOf<Int?>(null) }

    val screen = LocalScreenful.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val page = PaddingValues(
        start = safe.calculateStartPadding(direction) + screen.gutter, end = safe.calculateEndPadding(direction) + screen.gutter,
        top = safe.calculateTopPadding() + 10.dp, bottom = safe.calculateBottomPadding() + 16.dp,
    )
    val wide = Modifier.widthIn(max = 620.dp)
    val account = steam.account
    val all = steam.games.orEmpty()
    // what has just finished counts as installed at once, not only when the library has been read again
    val here = steam.installed + downloads.values.mapNotNull { item -> item.record?.takeIf { item.step == Download.Step.DONE }?.let { item.appId to it } }

    PinnedPage(page, scrolled = { false }, header = {
        ScreenTitle("Steam", modifier = if (account == null) wide else Modifier, onBack = { model.back() }, mark = Icons.Steam.takeIf { account != null })
    }) { inner ->
        if (account == null) LazyColumn(Modifier.fillMaxSize(), contentPadding = inner, horizontalAlignment = Alignment.CenterHorizontally) {
            item {
                Column(wide, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Steam, null, Modifier.padding(top = 8.dp, bottom = 18.dp).size(if (screen.shallow) 48.dp else 76.dp), tint = Ink)
                    if (missing != null) {
                        OfflineCard(missing, "Signing in to Steam needs the internet.")
                        Spacer(Modifier.height(10.dp))
                    }
                    SettingsGroup("Sign in") {
                        SettingRow("With a code", detail = "Approve it in the Steam app, on this phone or another", icon = Icons.Key, onClick = { steam.signInWithCode() })
                        SettingRow("With name and password", detail = "Steam Guard is asked for as needed", icon = Icons.Pencil, onClick = { byPassword = true })
                    }
                    Spacer(Modifier.height(10.dp))
                    SteamNote(
                        "Orion keeps only Steam's sign-in token, locked to this phone, never your password. Games are fetched from " +
                            "Steam and started by Valve's own client with your licences. Orion is not made or endorsed by Valve.",
                    )
                }
            }
        } else AccountBody(
            inner, wide, "Steam", account, steam.games?.size, here.size, steam.reading,
            downloads.values.filter { it.unfinished }.map { d ->
                AccountDownload(
                    d.appId.toString(), d.name, (downloadText(d) + downloadPace(d).let { if (it.isEmpty()) "" else " · $it" }).let { if (d.step == Download.Step.FAILED) d.error ?: it else it },
                    barOf(d), d.running, d.step == Download.Step.PAUSED, d.step == Download.Step.FAILED,
                    { SteamDownloads.pause(context, d.appId) }, { SteamDownloads.resume(context, d.appId) }, { SteamDownloads.cancel(context, d.appId) },
                )
            },
            { model.showLibrary(LibraryShow.STEAM) }, { steam.refresh() }, { leaving = true },
            extra = {
                if (steam.leftovers.isNotEmpty()) item(key = "leftovers") {
                    SettingsGroup("Left behind", wide) {
                        steam.leftovers.forEach { left ->
                            SettingRow(
                                left.name, icon = Icons.Trash, onClick = { sweeping = left.appId },
                                detail = "${SteamDownloads.size(left.depots.sumOf { it.size })} kept from a game you removed",
                            )
                        }
                    }
                }
                item(key = "downloads") {
                    var picking by remember { mutableStateOf(false) }
                    var chosenLanguage by remember { mutableStateOf(steam.chosenLanguage()) }
                    SettingsGroup("Downloads", wide) {
                        SettingRow(
                            "Game language", icon = Icons.Globe, onClick = { picking = true },
                            value = chosenLanguage?.let { SteamLanguages.label(it).substringBefore(" (") } ?: "Phone's language",
                            detail = "What new downloads are in. A game that lacks it comes in English.",
                        )
                    }
                    if (picking) ChoiceDialog(
                        "Game language", listOf("" to "Phone's language") + SteamLanguages.all, chosenLanguage ?: "", { picking = false },
                    ) { picked ->
                        picking = false
                        chosenLanguage = picked.ifEmpty { null }
                        steam.chooseLanguage(chosenLanguage)
                    }
                }
            },
        )
    }

    if (byPassword) PasswordDialog({ byPassword = false }) { name, password ->
        byPassword = false
        steam.signInWithPassword(name, password)
    }
    steam.signingIn?.let { SignInDialog(steam, host, it) }
    steam.leftovers.firstOrNull { it.appId == sweeping }?.let { left ->
        GlassDialog("Delete ${left.name}'s files?", { sweeping = null }) {
            SteamNote("No installed game uses them now. Keeping them saves fetching them again if you reinstall the demo or game that did.")
            Spacer(Modifier.height(16.dp))
            ButtonRow {
                GlassButton("Keep", onClick = { sweeping = null })
                GlassButton("Delete", tint = Danger) {
                    sweeping = null
                    steam.discardLeftover(left.appId)
                }
            }
        }
    }
    if (leaving) GlassDialog("Sign out of Steam?", { leaving = false }) {
        SteamNote("Orion forgets the sign-in and the list of your games.")
        Spacer(Modifier.height(16.dp))
        ButtonRow {
            GlassButton("Cancel", onClick = { leaving = false })
            AccentButton("Sign out") {
                leaving = false
                steam.signOut()
            }
        }
    }
}

@Composable
private fun SteamNote(text: String, oneLine: Boolean = false) {
    // a line that changes while it is watched keeps its height, so that the dialog does not move
    Text(
        text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = InkFaint, style = MaterialTheme.typography.bodySmall,
        maxLines = if (oneLine) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
    )
}

/** How far the bar of a download stands: the step's own measure while it works, what is on the phone while it waits. */
internal fun barOf(download: Download): Float? = when (download.step) {
    Download.Step.CLIENT, Download.Step.CHECKING, Download.Step.GAME, Download.Step.FINISHING -> download.progress
    else -> if (download.total > 0) (download.done.toDouble() / download.total).toFloat().coerceIn(0f, 1f) else download.progress
}

/** What an unfinished download is doing, in a few words; [short] for a card that is only half the screen wide. */
internal fun downloadText(download: Download, short: Boolean = false, withPace: Boolean = true): String {
    val percent = barOf(download)?.let { " ${(it * 100).toInt()} %" }.orEmpty()
    return when {
        // after the app was closed: said as such, so that the checking that follows is not a surprise
        download.resumed && download.step == Download.Step.WAITING -> "Resuming where it stopped"
        download.resumed && download.step == Download.Step.CHECKING && !download.verify ->
            (if (short) "Resuming" else "Resuming · checking what is on the phone") + percent
        else -> downloadStep(download, short, withPace, percent)
    }
}

/** The speed and the time left, for a line of their own; empty while there is no pace to tell. */
internal fun downloadPace(download: Download): String {
    if (download.step != Download.Step.GAME || download.speed <= 0) return ""
    return SteamDownloads.speed(download.speed) + if (download.secondsLeft > 0) " · ${SteamDownloads.timeLeft(download.secondsLeft)}" else ""
}

private fun downloadStep(download: Download, short: Boolean, withPace: Boolean, percent: String): String {
    return when (download.step) {
        Download.Step.WAITING -> "Waiting its turn"
        Download.Step.CLIENT -> "Getting Valve's client$percent"
        Download.Step.ASKING -> "Asking Steam"
        Download.Step.CHECKING -> (if (download.verify) "Verifying" else "Checking files") + percent
        Download.Step.GAME -> {
            val moving = withPace && download.speed > 0
            // a card has room for the number, the speed and the time; the accent color and the bar already say what is going on
            val first = if (short) percent.trim() else (if (download.verify) "Repairing" else "Downloading") + percent
            first + (if (moving) " · ${SteamDownloads.speed(download.speed)}" else "") +
                (if (moving && download.secondsLeft > 0) " · ${SteamDownloads.timeLeft(download.secondsLeft, short)}" else "")
        }
        Download.Step.FINISHING, Download.Step.DONE -> "Finishing"
        Download.Step.OFFLINE -> "Waiting for the network"
        Download.Step.PAUSED -> "Paused$percent"
        Download.Step.FAILED -> "Did not finish"
    }
}

private fun stateText(game: SteamApp, download: Download?, record: SteamData.Record?, short: Boolean = false, withPace: Boolean = true): String = when {
    download != null && download.unfinished -> downloadText(download, short, withPace)
    record == null -> SteamDownloads.size(game.diskBytes())
    record.buildId < game.buildOn(record.branch) -> "Installed · update available"
    download?.note?.startsWith("Verified") == true -> "Verified"
    else -> "Installed"
}

/** A download's bar; one that is on its way without a measure yet runs, so that it never blinks away. */
@Composable
internal fun DownloadBar(download: Download, modifier: Modifier, track: Color) {
    val color = if (download.running) Amber else InkSoft
    val at = barOf(download)
    if (at != null) LinearProgressIndicator({ at }, modifier, color = color, trackColor = track, gapSize = 0.dp, drawStopIndicator = {})
    else if (download.running) LinearProgressIndicator(modifier, color = color, trackColor = track)
}

/** A game of the account: its picture, its name, and what Orion has of it. */
@Composable
private fun SteamTile(game: SteamApp, download: Download?, record: SteamData.Record?, removing: Boolean, modifier: Modifier, open: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val source = remember { MutableInteractionSource() }
    Column(modifier.pressable(source = source, ring = Color.Transparent, onClick = open)) {
        Box(Modifier.fillMaxWidth().aspectRatio(460f / 215f).shadow(12.dp, shape).controllerFocusRing(source, focusShape = shape).clip(shape)) {
            Header(game.id, Modifier.fillMaxSize())
            if (download?.unfinished == true) DownloadBar(download, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp), Color(0x99000000))
            Box(Modifier.matchParentSize().glassEdge(shape))
        }
        Text(game.name, Modifier.padding(start = 4.dp, top = 8.dp, end = 4.dp), color = Ink, style = MaterialTheme.typography.labelLarge)
        Text(
            if (removing) "Deleting…" else stateText(game, download, record, short = true), Modifier.padding(horizontal = 4.dp),
            color = when {
                removing -> InkSoft
                download?.step == Download.Step.FAILED -> Danger
                download?.running == true || record != null -> Amber
                download?.step == Download.Step.PAUSED -> InkSoft
                else -> InkFaint
            },
            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

private val SHELVES = listOf("All", "Installed", "Demos")

/** Pictures already read, so that a tile scrolled back into view has its picture at once. */
internal val headers = object : LruCache<Int, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
}

/** The store's wide picture of a game, kept in the cache. */
@Composable
private fun Header(appId: Int, modifier: Modifier) {
    val context = LocalContext.current
    val picture by produceState<Bitmap?>(headers.get(appId), appId) {
        value = headers.get(appId) ?: withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, "steam-art").apply { mkdirs() }
            val file = File(folder, "$appId.jpg")
            if (!file.isFile) runCatching { ArtFinder.download(listOf("https://cdn.cloudflare.steamstatic.com/steam/apps/$appId/header.jpg"), file) }
            if (file.isFile) decode(file, 600)?.also { headers.put(appId, it) } else null
        }
    }
    Box(modifier.background(Color(0x14FFFFFF)), contentAlignment = Alignment.Center) {
        if (picture == null) Icon(Icons.Steam, null, Modifier.size(22.dp), tint = InkFaint)
        picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
internal fun GameDialog(
    model: LibraryViewModel, host: Host, steam: SteamModel, game: SteamApp, download: Download?, record: SteamData.Record?, close: () -> Unit,
) {
    var removing by remember { mutableStateOf(false) }
    var dropping by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var placing by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf(false) }
    var versioning by remember { mutableStateOf(false) }
    var extras by remember { mutableStateOf(false) }
    // the DLC chosen to come with the game, or to be added to it
    var picked by remember { mutableStateOf(emptySet<Int>()) }
    // the version a new install is of; null is the default
    var version by remember { mutableStateOf<String?>(null) }
    // the language a new install is in; null is the player's choice, else the phone's
    var language by remember { mutableStateOf<String?>(null) }
    var languaging by remember { mutableStateOf(false) }
    val card = model.games?.firstOrNull { it.steamApp == game.id }
    // the launch entries and sizes of the version that is, or is about to be, on the phone
    val shown = remember(game, record, version) {
        (record?.branch ?: version ?: PUBLIC).let { if (game.offers(it)) game.onBranch(it) else game }
    }
    val launches = remember(shown) { shown.windowsLaunches() }
    val dlcs = remember(shown) { shown.dlcs() }
    val have = record?.dlc.orEmpty()
    val languages = remember(game) { SteamLanguages.offered(game.languages) }
    val languageNow = shown.gameLanguage(record?.language ?: language ?: steam.preferredLanguage())
    val context = androidx.compose.ui.platform.LocalContext.current

    fun openCard() {
        close()
        val found = model.games?.firstOrNull { it.steamApp == game.id }
        if (found != null) {
            model.back()
            model.open(Screen.GamePage(found.id))
        } else steam.addCard(game) {
            model.refresh()
            model.message = "${game.name} is in your library"
        }
    }

    val busy = download != null && download.unfinished
    val deleting = !busy && game.id in steam.removing
    // a sideways phone has little height; the banner is the first thing to go, and the buttons stay in view
    val short = LocalConfiguration.current.screenHeightDp < 480
    GlassDialog(
        game.name, close,
        actions = when {
            busy -> ({
                // still installed as it was: nothing of it has been changed yet
                val intact = record != null && download?.changed != true
                ButtonRow {
                    GlassButton(if (intact) "Stop" else "Cancel", tint = Danger) { if (intact) steam.cancel(game, delete = false) else dropping = true }
                    GlassButton("Close", onClick = close)
                    when (download?.step) {
                        Download.Step.PAUSED -> AccentButton("Resume", icon = Icons.Play) { steam.resume(game) }
                        Download.Step.FAILED -> AccentButton("Try again", icon = Icons.Sync) { steam.resume(game) }
                        else -> AccentButton("Pause", icon = Icons.Pause) { steam.pause(game) }
                    }
                }
            })
            deleting -> ({ ButtonRow { GlassButton("Close", onClick = close) } })
            record != null -> null
            else -> ({
                ButtonRow {
                    GlassButton("Cancel", onClick = close)
                    AccentButton("Install", icon = Icons.Download) { steam.install(game, branch = version, dlc = picked.takeIf { it.isNotEmpty() }, language = language) }
                }
            })
        },
    ) {
        if (!short) {
            Header(game.id, Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(14.dp)))
            Spacer(Modifier.height(10.dp))
        }
        when {
            download != null && download.unfinished -> {
                SteamNote(stateText(game, download, record, withPace = false), oneLine = true)
                DownloadBar(download, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).height(4.dp), Color(0x22FFFFFF))
                // the speed and the time left change every second; a line of their own, always there
                SteamNote(downloadPace(download).ifEmpty { " " }, oneLine = true)
                // always a line, so that the dialog keeps its height from step to step
                SteamNote(
                    when {
                        download.step == Download.Step.CHECKING -> "Checking what is already here"
                        download.total <= 0 -> "${SteamDownloads.size(game.diskBytes())} when installed"
                        else -> "${if (download.done > 0) SteamDownloads.size(download.done) else "Nothing yet"} of ${SteamDownloads.size(download.total)} on the phone"
                    },
                )
                download.warning?.let { AntiCheatNote(it) }
                if (download.step == Download.Step.FAILED) Text(download.error.orEmpty(), Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = Danger, style = MaterialTheme.typography.bodySmall)
                SteamNote(
                    when (download.step) {
                        Download.Step.PAUSED -> "What is here stays. Resume fetches only the rest, after a restart of the phone too."
                        Download.Step.FAILED -> "What is here stays. Try again goes on from it."
                        else -> "It goes on while you use other apps, waits while a game runs, and carries on by itself afterwards."
                    },
                )
            }

            game.id in steam.removing -> {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = Amber, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Deleting its files…", color = Ink, style = MaterialTheme.typography.bodyMedium)
                }
            }

            record != null -> {
                OfflineNotice("Updating and verifying wait for the internet.", Modifier.padding(bottom = 6.dp))
                val found by produceState(emptyList<AntiCheat.Kind>(), game.id, record) {
                    value = withContext(Dispatchers.IO) { game.installFolder()?.let { AntiCheat.inFolder(steam.folder(it)) }.orEmpty() }
                }
                AntiCheat.warning(found)?.let { AntiCheatNote(it) }
                download?.note?.let { note ->
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Check, null, Modifier.size(18.dp), tint = Amber)
                        Spacer(Modifier.width(10.dp))
                        Text(note, color = Ink, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                SettingRow(if (card != null) "Open in the library" else "Add to the library", icon = Icons.Play, onClick = ::openCard)
                if (record.buildId < game.buildOn(record.branch)) SettingRow("Update", detail = "A newer build is on Steam", icon = Icons.Sync, onClick = { steam.install(game) })
                if (game.versions().isNotEmpty()) SettingRow(
                    "Version", value = versionLabel(record.branch), icon = Icons.Fork, onClick = { versioning = true },
                    detail = "Betas and other releases the publisher lists, such as one without ray tracing",
                )
                if (languages.size > 1) SettingRow(
                    "Language", value = SteamLanguages.label(languageNow).substringBefore(" ("), icon = Icons.Globe, onClick = { languaging = true },
                    detail = "Changing it downloads that language's files and keeps the rest",
                )
                if (dlcs.isNotEmpty()) SettingRow(
                    "Extra content", value = "${dlcs.count { it.id in have }} of ${dlcs.size}", icon = Icons.Package, onClick = { extras = true },
                    detail = "DLC of yours that comes with files; add what you want",
                )
                if (card != null && launches.size > 1) {
                    val current = model.library.steamLaunch(card) ?: shown.defaultLaunch()?.index
                    SettingRow("Starts", value = launches.firstOrNull { it.index == current }?.let(::launchName), icon = Icons.Fork, onClick = { choosing = true })
                    if (choosing) ChoiceDialog("What Play starts", launches.map { it.index to launchName(it) }, current, { choosing = false }) {
                        model.library.setSteamLaunch(card, it)
                        choosing = false
                    }
                }
                SettingRow("Verify files", detail = "Checks every file and fetches what is wrong", icon = Icons.Check, onClick = { steam.install(game, verify = true) })
                val outside = remember(record) { steam.elsewhere(record.installDir) }
                SettingRow(
                    "Uninstall", icon = Icons.Trash, onClick = { removing = true },
                    detail = "Frees about ${SteamDownloads.size(game.diskBytes())}" + if (outside != null) " in ${placeName(context, outside)}" else "",
                )
            }

            else -> {
                OfflineNotice("The download starts by itself when you are back online.", Modifier.padding(bottom = 6.dp))
                SettingRow("Space needed", value = SteamDownloads.size(shown.diskBytes(languageNow, picked)), icon = Icons.Disk, trailing = {})
                if (game.versions().isNotEmpty()) SettingRow("Version", value = versionLabel(version ?: PUBLIC), icon = Icons.Fork, onClick = { versioning = true })
                if (languages.size > 1) SettingRow("Language", value = SteamLanguages.label(languageNow).substringBefore(" ("), icon = Icons.Globe, onClick = { languaging = true })
                if (dlcs.isNotEmpty()) SettingRow("Extra content", value = if (picked.isEmpty()) "None" else "${picked.size} of ${dlcs.size}", icon = Icons.Package, onClick = { extras = true })
                SettingRow("Install to", value = placeName(context, steam.base), icon = Icons.Folder, onClick = { placing = true })
                if (!steam.clientReady()) SteamNote("The first game also brings Valve's client files, about ${SteamDownloads.size(steam.clientDownloadBytes)}, straight from Valve.")
            }
        }
    }

    if (extras) GlassDialog(
        "Extra content", { extras = false },
        actions = {
            ButtonRow {
                GlassButton(if (record != null && picked.isNotEmpty()) "Cancel" else "Close") {
                    if (record != null) picked = emptySet()
                    extras = false
                }
                if (record != null && picked.isNotEmpty()) AccentButton("Install ${picked.size}", icon = Icons.Download) {
                    extras = false
                    steam.install(game, dlc = picked)
                    picked = emptySet()
                }
            }
        },
    ) {
        dlcs.forEach { dlc ->
            val owned = dlc.id in have
            val on = owned || dlc.id in picked
            SettingRow(
                steam.dlcName(dlc.id), detail = if (owned) "On the phone" else SteamDownloads.size(dlc.diskBytes),
                onClick = if (owned) null else ({ picked = if (on) picked - dlc.id else picked + dlc.id }), trailing = { Tick(on) },
            )
        }
    }

    if (versioning) {
        val now = record?.branch ?: version ?: PUBLIC
        ChoiceDialog(
            "Version", listOf(PUBLIC to versionLabel(PUBLIC)) + game.versions().map { it.name to it.name }, now, { versioning = false },
            detail = { name -> game.versions().firstOrNull { it.name == name }?.description?.ifEmpty { null } },
        ) { picked ->
            versioning = false
            if (record == null) version = picked.takeIf { it != PUBLIC }
            else if (!picked.equals(record.branch, true)) steam.install(game, branch = picked)
        }
    }

    if (languaging) {
        ChoiceDialog(
            "Language", languages.map { it to SteamLanguages.label(it) }, languageNow, { languaging = false },
        ) { picked ->
            languaging = false
            if (record == null) language = picked
            else if (!picked.equals(record.language, true)) steam.install(game, language = picked)
        }
    }

    if (placing) {
        val places = (places(context) + steam.base).distinct()
        ChoiceDialog(
            "Install to", places.map { it to placeName(context, it) } + (CHOOSE to "Choose a folder…"), steam.base, { placing = false },
            detail = { if (it == null) "Private to Orion, and removed with it" else if (it == CHOOSE) null else StorageVolumes.placeLabel(context, File(it)) },
        ) { picked ->
            placing = false
            val needsAccess = picked != null && picked != CHOOSE && "/Android/data/${context.packageName}/files" !in picked
            if (needsAccess && !model.fileAccess) host.requestFileAccess()
            else if (picked == CHOOSE) browsing = true
            else steam.base = picked
        }
    }
    if (browsing) FolderDialog(steam.base, { browsing = false }) {
        steam.base = it
        browsing = false
    }

    if (dropping) GlassDialog("Cancel this download?", { dropping = false }) {
        SteamNote(
            if (download?.had == true) "The game was installed before this began. Keeping the files lets a later Install put it right. " +
                "Deleting removes the whole game and its card, saves kept inside its folder too."
            else "Keeping the files lets a later Install go on from them. Deleting removes this game's folder from the phone.",
        )
        Spacer(Modifier.height(8.dp))
        SettingRow("Keep the files", icon = Icons.Save, onClick = {
            dropping = false
            steam.cancel(game, delete = false)
        })
        SettingRow("Delete the files", icon = Icons.Trash, onClick = {
            dropping = false
            steam.cancel(game, delete = true)
        })
        Spacer(Modifier.height(10.dp))
        ButtonRow { GlassButton("Back", onClick = { dropping = false }) }
    }

    if (removing) GlassDialog("Uninstall ${game.name}?", { removing = false }) {
        SteamNote("Its files are deleted from the phone for good, and its card leaves the library. Saves kept inside containers stay.")
        Spacer(Modifier.height(16.dp))
        ButtonRow {
            GlassButton("Cancel", onClick = { removing = false })
            GlassButton("Uninstall", tint = Danger) {
                removing = false
                close()
                steam.uninstall(game) { model.refresh() }
            }
        }
    }
}

private const val CHOOSE = "?"

/** The places a new game can go: Orion's own storage, the phone's, and any SD card or USB drive. */
private fun places(context: android.content.Context): List<String?> = StorageVolumes.storePlaces(context, "Steam")

private fun placeName(context: android.content.Context, path: String?): String = StorageVolumes.storePlaceName(context, path, "Steam", CHOOSE)

private fun launchName(launch: com.orion.emu.steam.SteamLaunch) = launch.label.ifBlank { launch.executable.substringAfterLast('\\').substringAfterLast('/') }

@Composable
private fun PasswordDialog(close: () -> Unit, signIn: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val done = { if (name.isNotBlank() && password.isNotEmpty()) signIn(name.trim(), password) }
    GlassDialog("Sign in to Steam", close) {
        GlassField(name, { name = it }, "Account name")
        Spacer(Modifier.height(8.dp))
        GlassField(password, { password = it }, "Password", secret = true, onDone = done)
        Spacer(Modifier.height(16.dp))
        ButtonRow {
            GlassButton("Cancel", onClick = close)
            AccentButton("Sign in", enabled = name.isNotBlank() && password.isNotEmpty(), onClick = done)
        }
    }
}

private fun code(address: String): Bitmap {
    val bits = QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    val pixels = IntArray(bits.width * bits.height) { if (bits[it % bits.width, it / bits.width]) -0x1000000 else -1 }
    return Bitmap.createBitmap(pixels, bits.width, bits.height, Bitmap.Config.ARGB_8888)
}

@Composable
private fun SignInDialog(steam: SteamModel, host: Host, state: SigningIn) {
    GlassDialog("Sign in to Steam", { steam.giveUp() }) {
        when (state) {
            SigningIn.Starting -> Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), color = Amber, strokeWidth = 3.dp)
            }

            is SigningIn.Code -> {
                val picture = remember(state.address) { code(state.address) }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(picture.asImageBitmap(), "Sign-in code", Modifier.size(if (LocalScreenful.current.shallow) 140.dp else 210.dp).clip(RoundedCornerShape(12.dp)), filterQuality = FilterQuality.None)
                }
                SteamNote("Scan it with the Steam app on another device, or open it in the Steam app on this phone.")
                SettingRow("Open in the Steam app", icon = Icons.Steam, onClick = {
                    runCatching { host.activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(state.address))) }
                })
            }

            is SigningIn.Asked -> when (val guard = state.guard) {
                Guard.Phone -> SteamNote("Approve the sign-in in the Steam app on your phone.")
                is Guard.Code -> {
                    var typed by remember(guard) { mutableStateOf("") }
                    SteamNote(
                        (if (guard.wrong) "That code was not accepted. " else "") +
                            if (guard.fromEmail) "Enter the code sent to ${guard.address ?: "your e-mail"}." else "Enter the code from the Steam Guard screen of the Steam app.",
                    )
                    Spacer(Modifier.height(8.dp))
                    GlassField(typed, { typed = it }, "Code", onDone = { if (typed.isNotBlank()) steam.answer(typed) })
                    Spacer(Modifier.height(10.dp))
                    AccentButton("Continue", Modifier.fillMaxWidth(), enabled = typed.isNotBlank()) { steam.answer(typed) }
                }
            }

            is SigningIn.Failed -> Text(state.why, Modifier.padding(horizontal = 8.dp), color = Danger, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(16.dp))
        ButtonRow { GlassButton(if (state is SigningIn.Failed) "Close" else "Cancel", onClick = { steam.giveUp() }) }
    }
}

/** What a branch is called on screen. */
@Composable
private fun AntiCheatNote(text: String) = Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
    Icon(Icons.Block, null, Modifier.size(18.dp), tint = Amber)
    Spacer(Modifier.width(10.dp))
    Text(text, color = Ink, style = MaterialTheme.typography.bodyMedium)
}

private fun versionLabel(branch: String) = if (branch.equals(PUBLIC, true)) "Default" else branch
