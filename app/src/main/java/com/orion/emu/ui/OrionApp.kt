@file:OptIn(ExperimentalSharedTransitionApi::class)

package com.orion.emu.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
import kotlinx.coroutines.delay

/** The scopes a screen needs to hand a picture on to the next one; [flies] is false once a finger has come down mid-way. */
class Shared(val transition: SharedTransitionScope, val visibility: AnimatedVisibilityScope, val flies: () -> Boolean)

val LocalShared = compositionLocalOf<Shared?> { null }

/** Marks a picture that flies between screens (now kept grounded to avoid LookaheadDelegate layout crashes inside lazy grids). */
@Composable
fun Modifier.sharedArt(@Suppress("UNUSED_PARAMETER") key: String): Modifier = this

private val Ease = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private fun forward(): ContentTransform =
    (slideInHorizontally(tween(420, easing = Ease)) { it / 7 } + fadeIn(tween(300, delayMillis = 40))) togetherWith
        (slideOutHorizontally(tween(420, easing = Ease)) { -it / 12 } + fadeOut(tween(180)))

private fun backward(): ContentTransform =
    (slideInHorizontally(tween(420, easing = Ease)) { -it / 12 } + fadeIn(tween(300, delayMillis = 40))) togetherWith
        (slideOutHorizontally(tween(420, easing = Ease)) { it / 7 } + fadeOut(tween(180)))

@Composable
fun OrionApp(model: LibraryViewModel, host: Host) {
    val haze = remember { HazeState() }
    val saved = rememberSaveableStateHolder()
    // runtimes that were downloading while the player was elsewhere are installed when the player is back
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            com.orion.emu.library.RuntimeDownloads.watching = true
            try {
                com.orion.emu.library.RuntimeDownloads.state.collect { job ->
                    if (job?.step == com.orion.emu.library.RuntimeJob.Step.READY) {
                        com.orion.emu.library.RuntimeDownloads.consume(appContext)
                        model.library.installRuntimes(host.activity, job.containerId, job.gameId)
                    }
                }
            } finally {
                com.orion.emu.library.RuntimeDownloads.watching = false
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Night).onFocusChanged { Pad.anyFocus = it.hasFocus }.focusGroup()) {
        val screen = Screenful(maxWidth, maxHeight)
        val landscape = screen.sideways
        val direction = LocalLayoutDirection.current
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        // lists scroll beneath the system bars and the floating dock; this keeps their ends reachable
        val dock = PaddingValues(
            start = safe.calculateStartPadding(direction) + if (landscape) 74.dp + screen.gutter else screen.gutter,
            end = safe.calculateEndPadding(direction) + screen.gutter,
            top = safe.calculateTopPadding() + 12.dp,
            bottom = safe.calculateBottomPadding() + PadRoom + if (landscape) 16.dp else if (screen.tiny) 84.dp else 100.dp,
        )

        BackHandler(model.stack.size > 1 || model.tab != 0) {
            if (model.stack.size > 1) model.back() else model.tab = 0
        }

        CompositionLocalProvider(LocalScreenful provides screen) {
        // outside what the dock blurs, so that the moving sky does not make the blur work all the time
        OrionSky(Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().haze(haze)) {
            var depth by remember { mutableStateOf(model.stack.size) }
            val goingBack = model.stack.size < depth
            LaunchedEffect(model.stack.size) { depth = model.stack.size }
            AnimatedContent(
                model.stack.last(),
                Modifier.fillMaxSize(),
                transitionSpec = { if (goingBack) backward() else forward() },
                label = "screen",
            ) { page ->
                val window = LocalScreenful.current
                saved.SaveableStateProvider(page.toString()) {
                    // the first page is made of tabs, and each of those is a page of its own to a controller
                    if (page == Screen.Home) Home(model, host, landscape, dock)
                    else PadPage(page == model.stack.last(), Modifier.fillMaxSize().padding(bottom = PadRoom)) { when (page) {
                        Screen.Home -> Unit
                        is Screen.GamePage -> GameScreen(model, host, page.id, window.twoColumns)
                        is Screen.Artwork -> ArtworkScreen(model, host, page.id)
                        Screen.Add -> AddGameScreen(model, host, window.twoColumns)
                        Screen.Steam -> SteamScreen(model, host)
                        Screen.Gog -> GogScreen(model, host)
                        Screen.Epic -> EpicScreen(model, host)
                        Screen.Itch -> ItchScreen(model, host)
                        Screen.Backup -> BackupScreen(model, host)
                        is Screen.Achievements -> AchievementsScreen(model, page.appId, page.game)
                        is Screen.StoreAchievements -> StoreAchievementsScreen(model, page.store, page.key, page.game)
                        is Screen.CloudSaves -> CloudScreen(model, page.store, page.key, page.game, page.containerId)
                        is Screen.SaveBackups -> SaveBackupsScreen(model, host, page.id)
                        Screen.Containers -> ContainersScreen(model, host, landscape)
                        Screen.Components -> ComponentsScreen(model, host)
                        Screen.Updates -> UpdatesScreen(model, host)
                        Screen.Preferences -> PreferencesScreen(model, host)
                        Screen.Storage -> StorageScreen(model)
                        is Screen.Layout -> LayoutScreen(model, page.id)
                        is Screen.Controller -> ControllerScreen(model, page.layoutId, page.id, page.name)
                        is Screen.Presets -> PresetsScreen(model, host, page.emulator)
                        is Screen.PresetPage -> PresetScreen(model, page.emulator, page.id)
                        is Screen.Configure -> SetupScreen(model, host, page.containerId, page.gameId, window.twoColumns, page.section)
                    } }
                }
            }
        }

        Snowfall(model.snowfall, Modifier.fillMaxSize())

        AnimatedVisibility(
            model.stack.last() == Screen.Home,
            Modifier.align(if (landscape) Alignment.CenterStart else Alignment.BottomCenter),
            enter = if (landscape) slideInHorizontally(spring(0.8f, Spring.StiffnessMediumLow)) { -it * 2 } + fadeIn()
            else slideInVertically(spring(0.8f, Spring.StiffnessMediumLow)) { it * 2 } + fadeIn(),
            exit = if (landscape) slideOutHorizontally { -it * 2 } + fadeOut() else slideOutVertically { it * 2 } + fadeOut(),
        ) {
            Dock(model.tab, landscape, haze, onTab = { model.tab = it }, onAdd = { model.open(Screen.Add) })
        }

        Pad.dockAside = landscape
        val onDock = model.stack.last() == Screen.Home && !landscape
        PadHints(
            model,
            Modifier.align(if (landscape) Alignment.BottomEnd else Alignment.BottomCenter).navigationBarsPadding()
                .padding(end = if (landscape) 14.dp else 0.dp, bottom = if (onDock) 80.dp else 8.dp),
        )

        SkyLapseLabel(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp))
        // low on the screen, where the thumb that just pressed something and the eyes that follow it already are, above the dock
        // and the controller hints, and never over a title or a header
        Message(model, Modifier.align(Alignment.BottomCenter), lift = (if (onDock) 92.dp else 16.dp) + if (Pad.active) 44.dp else 0.dp)
        UpdateDialogs(model, host)
        ConnectionWatch(model)
        Moving(model)
        Working(model.working)
        model.install?.let { if (!(model.browsingSources && model.stack.last() == Screen.Components)) FirstStartScreen(model, host, it) }
        LaunchedEffect(model.pendingPlay, model.revision, model.install) { model.playPending(host.activity) }
        }
    }
}

@Composable
private fun Home(model: LibraryViewModel, host: Host, landscape: Boolean, padding: PaddingValues) {
    val saved = rememberSaveableStateHolder()
    AnimatedContent(
        model.tab, Modifier.fillMaxSize(),
        transitionSpec = {
            val side: AnimatedContentTransitionScope.SlideDirection =
                if (targetState > initialState) AnimatedContentTransitionScope.SlideDirection.Start else AnimatedContentTransitionScope.SlideDirection.End
            (slideIntoContainer(side, tween(360, easing = Ease)) { it / 10 } + fadeIn(tween(260, delayMillis = 60))) togetherWith fadeOut(tween(120))
        },
        label = "tab",
    ) { tab ->
        saved.SaveableStateProvider(tab) {
            PadPage(tab == model.tab && model.stack.size == 1, Modifier.fillMaxSize()) {
                when (tab) {
                    0 -> LibraryScreen(model, host, landscape, padding)
                    1 -> ControlsScreen(model, host, landscape, padding)
                    else -> SettingsScreen(model, host, landscape, padding)
                }
            }
        }
    }
}

/** Library, controls and settings as icons on a floating glass bar, with the button that adds a game beside it. */
@Composable
private fun Dock(selected: Int, landscape: Boolean, haze: HazeState, onTab: (Int) -> Unit, onAdd: () -> Unit) {
    val items = listOf(Icons.Home to "Library", Icons.Gamepad to "Controls", Icons.Gear to "Settings")
    val small = LocalScreenful.current.tiny
    val step = if (small) 40.dp else 50.dp
    val view = LocalView.current
    val at by animateDpAsState(step * selected, spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow), label = "dock")
    val shape = RoundedCornerShape(30.dp)

    @Composable
    fun bar() {
        Box(Modifier.onFocusChanged { Pad.dockFocus = it.hasFocus }.focusGroup().frosted(haze, shape).padding(if (small) 4.dp else 5.dp)) {
            Box(
                Modifier.offset(x = if (landscape) 0.dp else at, y = if (landscape) at else 0.dp)
                    .size(step).clip(CircleShape)
                    .background(if (ExpressiveLook) MaterialTheme.colorScheme.primaryContainer else Color(0x30FFFFFF)),
            )
            val choose = { i: Int -> if (i != selected) Feel.play(view, Feel.Cue.SELECT); onTab(i) }
            if (landscape) Column { items.forEachIndexed { i, (icon, label) -> DockItem(icon, label, i == selected, step) { choose(i) } } }
            else Row { items.forEachIndexed { i, (icon, label) -> DockItem(icon, label, i == selected, step) { choose(i) } } }
        }
    }

    @Composable
    fun add() {
        val source = remember { MutableInteractionSource() }
        val size = step + 4.dp
        Box(
            Modifier.size(size).pressable(scale = 0.88f, source = source, ring = Color.Transparent, onClick = onAdd)
            .controllerFocusRing(source, focusShape = CircleShape)
            .then(if (ExpressiveLook) Modifier else Modifier.shadow(18.dp, CircleShape, spotColor = AmberDeep, ambientColor = AmberDeep))
            .clip(CircleShape).background(AccentBrush),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Plus, "Add a game", Modifier.size(25.dp), tint = OnAmber) }
    }

    val insets = Modifier.padding(WindowInsets.safeDrawing.asPaddingValues())
    if (landscape) {
        Column(insets.padding(start = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            bar()
            add()
        }
    } else {
        Row(insets.padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            bar()
            add()
        }
    }
}

@Composable
private fun DockItem(icon: ImageVector, label: String, selected: Boolean, size: Dp, onClick: () -> Unit) {
    val lift by animateDpAsState(size * if (selected) 0.47f else 0.42f, spring(dampingRatio = 0.55f), label = "icon")
    val source = remember { MutableInteractionSource() }
    Box(Modifier.size(size).pressable(scale = 0.86f, role = Role.Tab, source = source, ring = Color.Transparent, onClick = onClick)
        .controllerFocusRing(source, focusShape = CircleShape), contentAlignment = Alignment.Center) {
        Icon(
            icon, label, Modifier.size(lift),
            tint = if (selected && ExpressiveLook) MaterialTheme.colorScheme.onPrimaryContainer else if (selected) Amber else InkSoft,
        )
    }
}

/** The offer of a newer Orion, and after an update what is new in it. Neither shows while a first start runs. */
@Composable
private fun UpdateDialogs(model: LibraryViewModel, host: Host) {
    if (model.install != null) return
    if (model.reportAsk) ReportAskDialog(model::answerReports)
    val offered = model.update
    val news = model.whatsNew
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    if (news != null) {
        val close = {
            model.whatsNew = null
            com.orion.emu.library.AppUpdate.markSeen(context, com.orion.emu.BuildConfig.VERSION_CODE)
        }
        GlassDialog("Orion ${news.name}", close, actions = { ButtonRow { AccentButton("Got it", onClick = close) } }) {
            Text("Orion was updated. What's new:", Modifier.padding(horizontal = 6.dp), color = InkSoft)
            if (news.changes.isNotBlank()) Changelog(news.changes, Modifier.padding(horizontal = 6.dp, vertical = 12.dp))
        }
    } else if (offered == null && model.systemPending.isNotEmpty() && !model.systemLater && !model.autoUpdate) {
        val busy = model.systemUpdating
        val size = model.systemPending.sumOf { it.pack.asset.size }
        GlassDialog("System update", { if (!busy) model.systemLater = true }, actions = {
            ButtonRow {
                if (!busy) GlassButton("Keep current") { model.systemLater = true }
                AccentButton(if (busy) "Updating…" else "Update", enabled = !busy) { model.updateSystem() }
            }
        }) {
            Text(
                "Newer system files are ready, ${com.orion.emu.core.StringUtils.formatBytes(size)} to download. Games keep working either way.",
                Modifier.padding(horizontal = 6.dp), color = InkSoft,
            )
            for (item in model.systemPending) {
                Text(
                    "${item.pack.title}  ${item.have} → ${item.pack.version}", Modifier.padding(horizontal = 6.dp, vertical = 6.dp), color = Ink,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (item.pack.changes.isNotBlank()) Text(item.pack.changes, Modifier.padding(horizontal = 6.dp), color = InkSoft)
            }
            model.systemStatus?.let { Text(it, Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = Amber) }
        }
    } else if (offered != null && !model.updateLater) {
        val busy = model.updating
        GlassDialog("Orion ${offered.name} is ready", { if (!busy) model.updateLater = true }, actions = {
            ButtonRow {
                if (!busy) GlassButton("Later") { model.updateLater = true }
                AccentButton(if (busy) "Please wait" else "Update now", enabled = !busy) { model.installUpdate(host.activity) }
            }
        }) {
            Text("Download ${com.orion.emu.core.StringUtils.formatBytes(offered.asset.size)}", Modifier.padding(horizontal = 6.dp), color = InkSoft)
            if (offered.changes.isBlank()) Text("A newer Orion is available.", Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = InkSoft)
            else Changelog(offered.changes, Modifier.padding(horizontal = 6.dp, vertical = 12.dp))
            model.updateStatus?.let { Text(it, Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = Amber) }
        }
    }
}

@Composable
private fun Message(model: LibraryViewModel, modifier: Modifier, lift: Dp) {
    val text = model.message
    var last by remember { mutableStateOf("") }
    if (text != null) last = text
    LaunchedEffect(text) {
        if (text != null) {
            // long enough to be read at an easy pace: a second and a half to notice it, then about 55 ms for each letter
            delay((1500L + 55L * text.length).coerceIn(4000L, 9000L))
            model.message = null
        }
    }
    AnimatedVisibility(
        text != null, modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = lift),
        enter = slideInVertically { it / 2 } + fadeIn(), exit = fadeOut(),
    ) {
        Text(
            last,
            Modifier.widthIn(max = 520.dp).clip(RoundedCornerShape(22.dp)).background(SheetFill).glass(RoundedCornerShape(22.dp))
                .clickable { model.message = null }.padding(horizontal = 18.dp, vertical = 13.dp)
                // said aloud by a screen reader without taking its place
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = Ink, style = MaterialTheme.typography.bodyMedium, maxLines = 3,
        )
    }
}

/** Covers the screen while something has to finish first. */
@Composable
private fun Working(label: String?) {
    var last by remember { mutableStateOf("") }
    if (label != null) last = label
    AnimatedVisibility(label != null, enter = fadeIn(), exit = fadeOut()) {
        BackHandler {}
        Box(
            Modifier.fillMaxSize().background(Color(0xD1000000)).clickable(remember { MutableInteractionSource() }, indication = null) {},
            contentAlignment = Alignment.Center,
        ) {
            Row(Modifier.padding(24.dp).glass(RoundedCornerShape(28.dp)).padding(horizontal = 22.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(26.dp), color = Amber, strokeWidth = 3.dp)
                Spacer(Modifier.width(16.dp))
                Text(last, color = Ink, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/**
 * Thins what scrolls past the upper or lower edge out to nothing, so that it never ends in a line. [top] and [bottom]
 * say how much of that edge's fade shows, from none at 0 to all of it at 1.
 */
fun Modifier.fadingEdges(top: () -> Float, bottom: () -> Float = { 0f }): Modifier =
    graphicsLayer { compositingStrategy = if (top() > 0f || bottom() > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
        .drawWithContent {
            drawContent()
            val deep = minOf(24.dp.toPx(), size.height / 2f)
            val upper = top()
            if (upper > 0f) drawRect(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 1f - upper), Color.Black), 0f, deep),
                size = Size(size.width, deep), blendMode = BlendMode.DstIn,
            )
            val lower = bottom()
            if (lower > 0f) drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Black.copy(alpha = 1f - lower)), size.height - deep, size.height),
                topLeft = Offset(0f, size.height - deep), size = Size(size.width, deep), blendMode = BlendMode.DstIn,
            )
        }

/** The fades of a scrolling column, each showing only while there is more beyond its edge. */
fun Modifier.fadingEdges(scroll: ScrollState): Modifier = fadingEdges(
    top = { (scroll.value / 48f).coerceIn(0f, 1f) },
    bottom = { ((scroll.maxValue - scroll.value) / 48f).coerceIn(0f, 1f) },
)

/**
 * A page whose title and buttons stay where they are while the list beneath them moves. [padding] is the page's own;
 * the list gets what is left of it and fades out where it passes under the header.
 */
@Composable
fun PinnedPage(
    padding: PaddingValues, scrolled: () -> Boolean, header: @Composable ColumnScope.() -> Unit,
    content: @Composable BoxScope.(PaddingValues) -> Unit,
) {
    val direction = LocalLayoutDirection.current
    val start = padding.calculateStartPadding(direction)
    val end = padding.calculateEndPadding(direction)
    val under by remember { derivedStateOf(scrolled) }
    val shade by animateFloatAsState(if (under) 1f else 0f, tween(220), label = "shade")
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(start = start, end = end, top = padding.calculateTopPadding()), horizontalAlignment = Alignment.CenterHorizontally, content = header)
        // the list's own upper edge thins out to nothing, so the sky runs unbroken from the header into the page
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().fadingEdges(top = { shade })) { content(PaddingValues(start = start, end = end, top = 12.dp, bottom = padding.calculateBottomPadding())) }
    }
}

@Composable
fun ScreenTitle(
    title: String, subtitle: String? = null, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null,
    /** How many there are of what the page lists, shown beside the title. */
    tally: String? = null,
    /** The sign of whose page it is, before the title. */
    mark: ImageVector? = null, actions: @Composable () -> Unit = {},
) {
    val screen = LocalScreenful.current
    // where there is little height, the title takes less of it
    val short = screen.tiny || screen.shallow
    Row(modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            val pad = LocalPadScope.current
            RoundButton(Icons.Back, "Back", Modifier.onFocusChanged { pad?.onBack = it.hasFocus }, onClick = onBack)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            val type = MaterialTheme.typography
            val large = if (short) type.headlineSmall.copy(fontSize = 24.sp, lineHeight = 30.sp) else type.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp)
            val style = if (onBack == null) large.copy(fontWeight = FontWeight.Bold, letterSpacing = if (com.orion.emu.i18n.Tr.current.rtl) 0.sp else (-0.8).sp) else type.titleLarge
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (mark != null) Icon(mark, null, Modifier.padding(end = 10.dp).size(24.dp), tint = Ink)
                Text(title, Modifier.weight(1f, fill = false), color = Ink, style = style.copy(shadow = Halo), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (tally != null) Text(
                    tally, Modifier.padding(start = 10.dp).glass(CircleShape).padding(horizontal = 10.dp, vertical = 3.dp),
                    color = Amber, style = type.labelLarge, maxLines = 1,
                )
            }
            if (subtitle != null) Text(subtitle, color = InkSoft, style = MaterialTheme.typography.bodyMedium.copy(shadow = Halo), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { actions() }
    }
    Spacer(Modifier.height(6.dp))
}
