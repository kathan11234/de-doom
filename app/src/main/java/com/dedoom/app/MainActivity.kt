package com.dedoom.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableFloatStateOf
import kotlin.math.abs
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sign

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)
    private val locked = mutableStateOf(false)
    private var stoppedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Clock.read(this, intent) // test builds only: fixture clock
        Store.installDay(this)
        Store.rampStart(this)
        runCatching { Account.finishRestore(this) } // a restore the app didn't get to finish
        Account.migrateGate(this) // signed in before 0.3.9: opens straight to Home, never asked again
        locked.value = Discreet.hasPin(this)
        if (BuildConfig.TEST_HOOKS) DockLab.read(intent)
        SpaceQa.read(intent) // test builds only
        if (BuildConfig.FIXTURES) Fixtures.read(this, intent) // synthetic data, test builds only
        UpdateDebug.read(this, intent) // debug builds only; release builds ignore it
        // Opened from the "update ready" notification: start on Settings, where Updates is.
        val startOnSettings = intent?.getBooleanExtra(Updater.EXTRA_OPEN, false) == true
        setContent {
            DeDoomTheme {
                // A higher build is on the server: the update screen replaces the whole app until it's installed.
                val update = Updater.required.value
                if (update != null) {
                    UpdateGate(update)
                } else if (locked.value) {
                    Surface(Modifier.fillMaxSize().spaceWallpaper(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
                        PinGate { locked.value = false }
                    }
                } else {
                    // Light / dark crossfades as one picture (no white flash, nothing moves).
                    ThemeCrossfadeHost {
                        // The one-time sign-in comes before Home; once passed, the app opens straight to Home.
                        Account.version.intValue
                        if (Account.gatePassed(this@MainActivity)) App(resumeTick.intValue, startOnSettings) else SignInGate()
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = Clock.ms()
        Foreground.stopped()
        Updater.onAppHidden(this)
    }

    override fun onStart() {
        super.onStart()
        Foreground.started()
        if (Discreet.hasPin(this) && stoppedAt > 0 && Clock.ms() - stoppedAt > 30_000) locked.value = true
        Updater.checkOnOpen(this) // every open and every return to the front; quiet if it fails
    }

    override fun onResume() {
        super.onResume()
        Scheduler.scheduleAll(this)
        Enforcer.apply(this)
        val on = guardEnabled(this)
        if (on != Store.flag(this, "guard_was_on") || !Store.flag(this, "guard_seen")) {
            Store.setFlag(this, "guard_seen")
            if (on) Store.setFlag(this, "guard_was_on") else Store.clearFlag(this, "guard_was_on")
            val wasSeen = Store.flag(this, "guard_seen_once")
            Store.setFlag(this, "guard_seen_once")
            Store.log(this, if (on) "GUARD_ON" else "GUARD_OFF", if (on) "Lock guard is on" else "Lock guard was switched off")
            // Rule 6: switching the guard off counts (not the very first time the app is opened).
            // (Fixture mode in test builds: the guard is deliberately off, so it isn't counted.)
            if (!on && wasSeen && !Clock.fixture(this)) runCatching { Rules.guardWasOff(this) }
        }
        runCatching { Rules.evaluate(this) }
        Sync.start(this)
        Sync.changed(this)
        Account.maybeAutoBackup(this)
        resumeTick.intValue++
    }
}

/** The four tabs, in the reviewed order. Everything else is a sub-page ([Page]). The pill keeps its own glyphs. */
private enum class Dest(val label: String, val icon: NavIcon) {
    HOME("Home", NavIcon.TODAY),
    ACTIVITY("Activity", NavIcon.LOG),
    PROTECT("Protect", NavIcon.APPS),
    SETTINGS("Settings", NavIcon.SETTINGS),
}

private val headerDateFmt = DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.ENGLISH)

@Composable
private fun App(resume: Int, startOnSettings: Boolean = false) {
    val c = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(if (startOnSettings) Dest.SETTINGS.ordinal else 0) }
    val scope = rememberCoroutineScope()
    // The open pages (0.3.9: a stack, so Back always returns exactly one page). Saved by name.
    val nav = rememberSaveable(
        saver = Saver<SlideNav<Page>, ArrayList<String>>(
            save = { ArrayList(it.stack.map { p -> p.name }) },
            restore = { names -> SlideNav(names.mapNotNull { n -> Page.entries.firstOrNull { it.name == n } }, scope) },
        ),
    ) { SlideNav(listOfNotNull(DockLab.openPage), scope) }
    var navHeightPx by remember { mutableIntStateOf(0) }
    // Content scrolls under the floating nav. The measured nav height (system bar included) plus a
    // clear gap lets the last buttons scroll fully above the dock in any orientation or font size.
    val bottomPad = with(LocalDensity.current) { navHeightPx.toDp() } + 28.dp
    val dest = Dest.entries[tab.coerceIn(0, Dest.entries.size - 1)]
    val open: (Page) -> Unit = { nav.push(it) }
    val openSetup = { nav.push(Page.SETUP) }
    // Partner › View activity: the Activity tab, on Partner, with any open page faded away.
    val activityAsk = ActivityNav.showPartner.intValue
    LaunchedEffect(activityAsk) {
        if (activityAsk != ActivityNav.tabHandled) {
            ActivityNav.tabHandled = activityAsk
            nav.clearByFade()
            tab = Dest.ACTIVITY.ordinal
        }
    }
    // Back: a sheet or dialog closes itself first (its own window); then the top page (following the
    // edge swipe where Android reports it); then back to Home; then out of the app as Android does it.
    SlideBackHandler(nav)
    BackHandler(enabled = nav.isEmpty && dest != Dest.HOME) { tab = Dest.HOME.ordinal }
    // The quick-add sheet (+ Add on Home): the day it adds to, or null = closed.
    var addDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val openAdd: (LocalDate) -> Unit = { addDay = it.toEpochDay() }

    val backdrop = if (rememberGlassSupported() || SpaceQa.forceGlass) rememberBackdrop() else null
    val reduce = rememberReducedMotion()
    nav.reduce = reduce
    // The background's reactions (drift with drags, lights under taps and switches); still when idle.
    BgMotion.Runner(reduce)

    // Tabs built so far; the rest are built one at a time once the first screen has settled.
    val built = remember { mutableStateListOf(dest) }
    LaunchedEffect(dest) { if (dest !in built) built.add(dest) }
    LaunchedEffect(Unit) {
        delay(900)
        for (d in Dest.entries) if (d !in built) {
            built.add(d)
            delay(350)
        }
    }
    // How a tab change animates: a direct crossfade (or a short fade with reduced motion).
    val tabMotion = if (reduce) TabMotion.REDUCED else TabMotion.TAB
    val guardOn = remember(resume) { guardEnabled(c) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // Watches every touch (takes none) so the background can react to it.
        BoxWithConstraints(Modifier.fillMaxSize().reactiveBackgroundInput()) {
            // The wallpaper is drawn on the content side; the dock still samples the backdrop it always
            // had (see spaceBackdrop). Test scenes (DockLab) keep the earlier chain.
            val pageBackdrop = if (DockLab.scene == null) {
                Modifier.spaceBackdrop(backdrop)
            } else {
                Modifier
                    .then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)
                    .background(DockBaseColor)
                    .then(DockLab.sceneModifier())
            }
            val tabWidth = 640.dp
            Column(
                Modifier
                    .fillMaxSize()
                    .then(pageBackdrop)
                    .statusBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Shared chrome: stays put while pages slide.
                TopBar(open, Modifier.widthIn(max = tabWidth + 32.dp))
                // The four tabs stay composed once built (the ones not opened yet are built shortly after
                // launch), so switching only changes which one is drawn: a direct crossfade, interrupted
                // from wherever it is by the next switch. Each tab and each page is one layer with its own
                // title, so a title always moves with its page ([SlideNav]).
                Box(Modifier.fillMaxSize()) {
                    val baseRole = nav.roleOf(-1)
                    for (d in Dest.entries) {
                        if (d != dest && d !in built) continue
                        key(d) {
                            TabLayer(
                                shown = d == dest,
                                active = d == dest && nav.isEmpty,
                                motion = tabMotion,
                                slide = if (d == dest) baseRole else null,
                                nav = nav,
                                title = {
                                    when (d) {
                                        Dest.HOME -> ScreenTitle(
                                            Clock.today().format(headerDateFmt),
                                            Modifier.widthIn(max = tabWidth + 32.dp),
                                            size = 28,
                                        ) { GuardChip(guardOn) { if (guardOn) tab = Dest.PROTECT.ordinal else openSetup() } }
                                        else -> ScreenTitle(d.label, Modifier.widthIn(max = tabWidth + 32.dp))
                                    }
                                },
                            ) {
                                Box(Modifier.padding(horizontal = 16.dp).widthIn(max = tabWidth).fillMaxSize()) {
                                    when (d) {
                                        Dest.HOME -> HomeScreen(resume, bottomPad, openSetup, open, onAddTask = openAdd)
                                        Dest.ACTIVITY -> ActivityTab(resume, bottomPad, open)
                                        Dest.PROTECT -> ProtectTab(resume, bottomPad, open)
                                        Dest.SETTINGS -> SettingsTab(resume, bottomPad, openSetup, open)
                                    }
                                }
                            }
                        }
                    }
                    nav.shown.forEachIndexed { i, p ->
                        // Keyed by place and page: the same page opened twice is two layers.
                        key(i, p) {
                            Column(
                                Modifier.fillMaxSize().slideLayer(nav, nav.roleOf(i)),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                PageHeader(p.title, { nav.pop() }, Modifier.widthIn(max = tabWidth + 32.dp))
                                Box(Modifier.padding(horizontal = 16.dp).widthIn(max = tabWidth).fillMaxSize()) {
                                    PageContent(p, resume, bottomPad, open) { nav.pop() }
                                }
                            }
                        }
                    }
                }
            }
            // Tapping the tab already shown goes back to its root page (the top page slides off); another
            // tab crossfades in while any open page fades out.
            val onDockSelect: (Int, Boolean) -> Unit = { slot, _ ->
                Dest.entries.getOrNull(slot)?.let { d ->
                    if (d == dest) nav.popAll() else nav.clearByFade()
                    tab = d.ordinal
                }
            }
            val dockModifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { navHeightPx = it.height }
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
            val legacyLook = DockLab.look
            if (legacyLook == null) {
                PillDock(
                    backdrop = backdrop,
                    labels = Dest.entries.map { it.label },
                    icons = Dest.entries.map { it.icon },
                    selected = dest.ordinal,
                    onSelect = onDockSelect,
                    modifier = dockModifier,
                )
            } else {
                // Test builds only (--es look smoky|test3): the earlier docks, for side-by-side comparison.
                FlowDock(
                    look = legacyLook,
                    backdrop = backdrop,
                    labels = Dest.entries.map { it.label },
                    icons = Dest.entries.map { it.icon },
                    selected = dest.ordinal,
                    onSelect = onDockSelect,
                    modifier = dockModifier,
                )
            }
        }
    }
    addDay?.let { d ->
        TaskSheet(taskId = null, defaultDay = LocalDate.ofEpochDay(d)) { msg ->
            addDay = null
            if (msg != null) Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

/** One open page's content (its title is drawn by the layer around it). */
@Composable
private fun PageContent(p: Page, resume: Int, bottomPad: Dp, open: (Page) -> Unit, back: () -> Unit) {
    when (p) {
        Page.SETUP -> SetupTab(resume, bottomPad)
        Page.NIGHT -> NightLockPage(bottomPad)
        Page.BEDTIME -> BedtimePage(bottomPad)
        Page.ROUTINES -> RoutinesPage(bottomPad, open)
        Page.SITES -> SitesPage(bottomPad)
        Page.TESTS -> TestsPage(bottomPad, open)
        Page.PARTNER -> PartnerPage(bottomPad, open)
        Page.ME -> MePage(bottomPad)
        Page.LINK -> LinkPage(bottomPad, open)
        Page.LINK_JOIN -> LinkJoinPage(bottomPad, back)
        Page.PENALTIES -> PenaltiesPage(bottomPad)
        Page.WORKOUT -> WorkoutPage(bottomPad, open)
        Page.STUDY -> StudyPage(bottomPad)
        Page.FITNESS -> FitnessPage(bottomPad)
        Page.PRIVACY -> PrivacyPage(bottomPad)
        Page.ACCOUNT -> AccountPage(bottomPad)
        Page.LOCK_PREVIEW -> LockPreviewPage(bottomPad)
        Page.GAMES -> GamesPage(bottomPad)
        Page.ALWAYS_OPEN -> AlwaysOpenPage(bottomPad)
        Page.SCHEDULE -> SchedulePage(bottomPad, open)
        Page.SCHEDULE_WORKOUT -> ScheduleEditPage(RoutineId.WORKOUT, bottomPad, back)
        Page.SCHEDULE_SLEEP -> ScheduleEditPage(RoutineId.SLEEP, bottomPad, back)
        Page.SCHEDULE_SCHOOL -> ScheduleEditPage(RoutineId.SCHOOL, bottomPad, back)
        Page.SCHEDULE_STUDY -> ScheduleEditPage(RoutineId.STUDY, bottomPad, back)
        Page.WEEK_PREVIEW -> WeekPreviewPage(bottomPad)
        Page.REQUEST -> RequestPage(bottomPad)
        Page.MY_APP_USAGE -> MyAppUsagePage(bottomPad, resume)
        Page.SHARE_APP_TIME -> ShareAppTimePage(bottomPad, resume)
        Page.PARTNER_APP_TIME -> PartnerAppTimePage(bottomPad)
        Page.SHARE_APP_LOCKS -> ShareAppTimePage(bottomPad, resume, locks = true)
        Page.MANAGE_APP_LOCKS -> ManageAppLocksPage(bottomPad)
        Page.CONTROLS -> PartnerControlsPage(bottomPad, open)
        Page.CTL_PERMISSIONS -> CtlPermissionsPage(bottomPad, open)
        Page.CTL_NIGHT -> CtlNightPage(bottomPad)
        Page.CTL_BEDTIME -> CtlBedtimePage(bottomPad)
        Page.CTL_ALARMS -> CtlAlarmsPage(bottomPad)
        Page.CTL_WORKOUT -> CtlWorkoutPage(bottomPad)
        Page.CTL_STUDY -> CtlStudyPage(bottomPad)
        Page.CTL_LIMITS -> CtlLimitsPage(bottomPad)
        Page.MY_ALARMS -> MyAlarmsPage(bottomPad, resume)
        Page.MY_LIMITS -> MyLimitsPage(bottomPad, resume)
    }
}

/** How a tab enters or leaves when another tab is picked: a direct crossfade, or a short fade (reduced motion). */
private enum class TabMotion { TAB, REDUCED }

/**
 * One kept-alive tab: its title and its content. While hidden it stays composed and measured but is
 * not placed, so it is not drawn, cannot be touched and is not in the accessibility tree. Picking
 * another tab crossfades the content in the draw phase only (never recomposing it); the title changes
 * at once, as it always has. A new change restarts the fade from the current alpha (never queued,
 * never a blank frame). [slide]: the shown tab's place under open pages ([SlideNav.roleOf] for the
 * base); null for the other tabs. [active]: on screen with no page over it (its tickers run).
 */
@Composable
private fun TabLayer(
    shown: Boolean,
    active: Boolean,
    motion: TabMotion,
    slide: SlideRole?,
    nav: SlideNav<Page>,
    title: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val alpha = remember { Animatable(if (shown) 1f else 0f) }
    // A tab left while a page covered it was not on screen: it leaves at once, never fading back into view.
    val coveredNow = slide == SlideRole.COVERED || slide == SlideRole.UNDER
    val wasCovered = remember { booleanArrayOf(false) }
    SideEffect { if (shown) wasCovered[0] = coveredNow }
    val currentMotion by rememberUpdatedState(motion)
    val activeState = remember { mutableStateOf(active) }
    SideEffect { activeState.value = active }
    LaunchedEffect(shown) {
        val m = currentMotion
        // Tab to tab (tap or a held drag on the pill): one quick fade at a constant pace, from wherever
        // the alpha is. A tab passed during a fast drag leaves as quickly as it came, so it never
        // lingers or flashes after the finger has moved on.
        if (shown) when (m) {
            TabMotion.TAB -> alpha.animateTo(1f, tween((Motion.TAB_FADE * (1f - alpha.value)).toInt(), easing = LinearEasing))
            TabMotion.REDUCED -> alpha.animateTo(1f, tween(Motion.REDUCED))
        } else if (wasCovered[0]) {
            alpha.snapTo(0f)
        } else when (m) {
            TabMotion.TAB -> alpha.animateTo(0f, tween((Motion.TAB_FADE * alpha.value).toInt(), easing = LinearEasing))
            TabMotion.REDUCED -> alpha.animateTo(0f, tween(Motion.REDUCED))
        }
    }
    val role = slide ?: SlideRole.TOP
    Column(
        Modifier
            .fillMaxSize()
            .then(if (shown) Modifier.slideLayer(nav, role) else Modifier.zIndex(0f))
            .then(
                if (shown) Modifier
                else Modifier
                    .clearAndSetSemantics {}
                    // A tab that is fading out takes no touches.
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            if (alpha.value > 0f) placeable.place(0, 0)
                        }
                    }
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The title shows only while its tab is the one picked (it changes at once, as before 0.3.9).
        Box(Modifier.graphicsLayer { this.alpha = if (shown) 1f else 0f }) { title() }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    this.alpha = alpha.value
                    // Fade each drawing directly instead of through an offscreen copy of the whole page.
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
            // Centred like the title, the pages and the dock: on a wide screen (tablet) the tab's column
            // would otherwise sit at the left edge.
            contentAlignment = Alignment.TopCenter,
        ) {
            CompositionLocalProvider(LocalTabShown provides activeState) { content() }
        }
    }
}

// ============================== header ==============================

/** Every screen: the sun / moon switch at the top left, Partner at the top right. */
@Composable
private fun TopBar(open: (Page) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemeSwitch()
        Spacer(Modifier.weight(1f))
        PartnerButton(open)
    }
}

/**
 * Light or dark: a lens glass pill with two segments and one raised lens (the thumb) that slides to the
 * chosen one at once; the colours then crossfade (ThemeCrossfadeHost). The smoke behind the glass moves
 * with the thumb. Reduced motion: the thumb and the look change at once.
 *
 * Press and slide (0.4.3): after a sideways move the thumb follows the finger, and the look changes as
 * soon as the finger crosses the middle, while it is still held; letting go keeps the side it was on
 * (left of the middle is light). Once pressed, the finger may leave the switch: only left/right counts.
 * A move that starts up or down is left to the page; a tap works as before.
 */
@Composable
internal fun ThemeSwitch() {
    val dark = Look.dark.value
    val switchLook = LocalThemeSwitch.current
    val reduce = rememberReducedMotion()
    val density = LocalDensity.current
    // The thumb follows the tap immediately; the look itself follows a frame later.
    var chosen by remember { mutableStateOf(dark) }
    LaunchedEffect(dark) { chosen = dark }
    val t = remember { Animatable(if (dark) 1f else 0f) }
    // While a finger slides it: where the thumb is (0 = light, 1 = dark), drawn instead of [t].
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(if (dark) 1f else 0f) }
    // Where a slide was let go: the lens settles from there (once).
    var settleFrom by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(chosen, reduce, dragging) {
        if (dragging) return@LaunchedEffect
        val to = if (chosen) 1f else 0f
        // Let go after a slide: the lens settles from under the finger.
        settleFrom?.let { t.snapTo(it); settleFrom = null }
        // The lens glides across and lands with one small settle (a single soft overshoot); a second tap
        // mid-glide turns it around from where it is.
        // 0.4.4: a softer spring, so the glide reads as one smooth move with a barely-there settle.
        if (reduce) t.snapTo(to) else t.animateTo(to, spring(dampingRatio = 0.82f, stiffness = 460f))
    }
    val bounds = remember { arrayOf(androidx.compose.ui.geometry.Rect.Zero) }
    val step = 54.dp // one segment (52 dp) and the 2 dp gap
    val pick: (Boolean) -> Unit = { v ->
        if (v != chosen) {
            chosen = v
            val b = bounds[0]
            with(density) {
                val y = b.center.y
                val x0 = b.left + 3.dp.toPx() + 26.dp.toPx()
                val from = Offset(x0 + if (v) 0f else step.toPx(), y)
                val to = Offset(x0 + if (v) step.toPx() else 0f, y)
                BgMotion.toggle(from, to, Motion.THEME, 26.dp.toPx())
            }
            switchLook(v)
        }
    }
    val pickNow by rememberUpdatedState(pick)
    val chosenNow by rememberUpdatedState(chosen)
    // Where the lens is now (0 = light, 1 = dark): the icons' brightness and the lens's stretch follow it.
    val pos = (if (dragging) dragPos else t.value).coerceIn(0f, 1f)
    Box(
        Modifier
            .themeHole()
            .onGloballyPositioned { bounds[0] = it.boundsInRoot() }
            .pointerInput(reduce) {
                awaitEachGesture {
                    // Seen first (Initial pass): once the finger slides sideways, its moves are taken here,
                    // so the segment under it doesn't also count a tap.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val slop = viewConfiguration.touchSlop
                    val x0 = (3.dp + 26.dp).toPx() // the light segment's centre
                    val span = step.toPx()
                    var sliding = false
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                if (sliding) ch.consume()
                                break
                            }
                            val dx = ch.position.x - down.position.x
                            val dy = ch.position.y - down.position.y
                            if (!sliding) {
                                if (abs(dy) > slop && abs(dy) > abs(dx)) break // the page scrolls
                                if (abs(dx) <= slop) continue
                                sliding = true
                                dragPos = t.value
                                dragging = true
                            }
                            ch.consume()
                            val p = ((ch.position.x - x0) / span).coerceIn(0f, 1f)
                            val darkSide = p >= 0.5f
                            dragPos = if (reduce) (if (darkSide) 1f else 0f) else p
                            if (darkSide != chosenNow) pickNow(darkSide)
                        }
                    } finally {
                        if (sliding) {
                            settleFrom = dragPos
                            dragging = false
                        }
                    }
                }
            }
            .lensGlass(CircleShape)
            .padding(3.dp)
            .selectableGroup(),
    ) {
        Box(
            Modifier
                // The settle may pass the end by at most 2.7 dp, inside the 3 dp rim.
                .offset { IntOffset(((if (dragging) dragPos else t.value).coerceIn(-0.05f, 1.05f) * step.toPx()).roundToInt(), 0) }
                .size(width = 52.dp, height = 44.dp)
                // 0.4.4: stretches a little mid-way, like a drop of liquid, and is round again where it lands.
                // Drawn only (the 3 dp rim leaves room); none with reduced motion.
                .graphicsLayer {
                    val st = if (reduce) 0f else kotlin.math.sin(Math.PI.toFloat() * (if (dragging) dragPos else t.value).coerceIn(0f, 1f))
                    scaleX = 1f + 0.10f * st
                    scaleY = 1f - 0.04f * st
                }
                .lensGlass(CircleShape, LensBed.INSET, tint = Pal.green.copy(alpha = 0.14f)),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ThemeOption(Glyph.SUN_FULL, "Light look", selected = !chosen, lit = 1f - pos) { pick(false) }
            ThemeOption(Glyph.MOON, "Dark look", selected = chosen, lit = pos) { pick(true) }
        }
    }
}

@Composable
private fun ThemeOption(g: Glyph, label: String, selected: Boolean, lit: Float, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = 52.dp, height = 44.dp)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
        // 0.4.4: brightens and dims with the lens passing over it, instead of switching at once.
    ) { FrostIcon(g, size = 22.dp, ink = androidx.compose.ui.graphics.lerp(Pal.dim, Pal.text, lit.coerceIn(0f, 1f))) }
}

/** A tab's big title, with an optional item at the right (Guard on Home). */
@Composable
private fun ScreenTitle(title: String, modifier: Modifier = Modifier, size: Int = 34, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge.copy(fontSize = size.sp, lineHeight = (size + 6).sp, letterSpacing = (-0.5).sp),
            fontWeight = FontWeight.Bold,
            color = TextMain,
        )
        trailing?.invoke()
    }
}

/** A sub-page's title with a round Back button. */
@Composable
private fun PageHeader(title: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FrostArrowButton(FrostArrowDir.BACK, "Back", onClick = onBack)
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = TextMain,
        )
    }
}

private fun friendlyDayTime(t: LocalDateTime, now: LocalDateTime): String {
    val time = Night.fmtTime(Night.millis(t))
    return when (t.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()) {
        0L -> time
        1L -> "$time tomorrow"
        else -> Night.fmtDayTime(t)
    }
}

// ============================== Activity ==============================

private val chipDayFmt = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

/** "1h 12m", "45m", "0m". */
private fun fmtDuration(sec: Int): String {
    val m = sec / 60
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

/** Types whose detail would only repeat the title, or name apps and times (no app-by-app breakdown here). */
/** Log entries shown as a span card ([SpanRec]) rather than a timeline row. */
private val spanTypes = setOf(SpanRec.SYNC_OFFLINE, SpanRec.PARTNER_GAP)

private val plainTypes = setOf("QUICK_PASS", "PEEK", "GUARD_ON", "GUARD_OFF", "NIGHT_START", "NOTIF", "WOKE_UP")

/**
 * App time today as one read-only total (or "App time unavailable" when the guard that counts it is
 * not running), then the chosen day's recorded routine and protection events, newest first. Private
 * tasks are never logged, so they never show here.
 */
@Composable
private fun ActivityTab(resume: Int, bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    resume.hashCode()
    rememberTicker(3000)
    val today = Clock.today()
    var dayEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = dayEpoch?.let { LocalDate.ofEpochDay(it) } ?: today
    var picking by rememberSaveable { mutableStateOf(false) }
    var partnerView by rememberSaveable { mutableStateOf(false) }
    // Me › Activity | Logs: opens on Activity; switching keeps the chosen day.
    var logsView by rememberSaveable { mutableStateOf(false) }
    val activityAsk = ActivityNav.showPartner.intValue
    LaunchedEffect(activityAsk) {
        if (activityAsk != ActivityNav.bodyHandled) {
            ActivityNav.bodyHandled = activityAsk
            partnerView = true
            dayEpoch = null
        }
    }
    // App time is counted by the lock guard; without it running there is nothing to read, which is
    // not the same as zero minutes.
    val guardOn = remember(resume) { guardEnabled(c) }
    val total: Int? = if (guardOn) runCatching { Usage.totalSeconds(c) }.getOrNull() else null

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // The date on the left; on Me, Activity | Logs on the right (switching keeps the day).
        DateFilterRow(showFilter = true, logs = logsView, onPick = { logsView = it }) {
            Box(Modifier.padding(start = 4.dp).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                // The selected-day chip: a glass button (press and one spring back), and one tiny settle
                // when a different day is chosen. It never moves or resizes the header around it.
                val chipSource = remember { MutableInteractionSource() }
                Row(
                    Modifier
                        .settleOnChange(day)
                        .pressBounce(chipSource)
                        .lensGlass(CircleShape, LensBed.CARD)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = chipSource,
                            indication = GlassFocusIndication,
                            role = Role.Button,
                            onClickLabel = "Pick a day",
                        ) { picking = true }
                        .padding(start = 14.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FrostIcon(Glyph.CALENDAR, size = 20.dp)
                    Text(
                        (if (day == today) "Today" else if (day == today.minusDays(1)) "Yesterday" else day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)) +
                            " · " + day.format(chipDayFmt),
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = TextMain,
                    )
                    FrostArrow(FrostArrowDir.DOWN, size = 16.dp)
                }
            }
        }
        // Me / Partner, under the date: the same day for both.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            MePartnerSwitch(partnerView) { partnerView = it }
        }
        // One body at a time: Me and Partner never overlap, even mid-switch or after fast taps.
        SwapSolo(partnerView, Modifier.fillMaxWidth()) { showPartner ->
            if (showPartner) {
                // Partner › Activity | Logs (0.4.1): their routines and Activity, or their Logs, as sent.
                Sync.version.intValue
                val theirs = if (Link.paired(c)) Sync.partner(c)?.logs?.map { Event(it.at, it.type, it.detail) } else null
                val name = Sync.partnerName(c)
                SwapSolo(logsView, Modifier.fillMaxWidth()) { logs ->
                    if (logs) {
                        if (theirs == null) PartnerActivity(day, open)
                        else DayLog(day, EventKinds.View.LOGS, "No logs from $name for this day.", theirs)
                    } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        PartnerActivity(day, open)
                        if (theirs != null) {
                            DayLog(day, EventKinds.View.ACTIVITY, "No activity from $name for this day. Their phone sends the last week.", theirs)
                        }
                    }
                }
            } else {
                // One list at a time, as Me / Partner.
                SwapSolo(logsView, Modifier.fillMaxWidth()) { logs ->
                    if (logs) {
                        DayLog(day, EventKinds.View.LOGS, "No logs for this day. Updates, backups and sync problems show here.")
                    } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 4.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = if (total == null) "App time unavailable" else "App time today, ${fmtDuration(total)}"
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            FrostIcon(Glyph.HOURGLASS, size = 24.dp)
                            if (total == null) {
                                Text("App time unavailable", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = TextSecondary)
                            } else {
                                Text("App time today", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = TextMain)
                                Text(fmtDuration(total), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = TextMain)
                            }
                        }
                        HorizontalDivider(thickness = Dp.Hairline, color = Hairline)
                        DayLog(day, EventKinds.View.ACTIVITY, "No activity recorded for this day.")
                    }
                }
            }
        }
    }

    if (picking) {
        // Done applies the day at once; the sheet then slides away.
        DatePickerSheet(day, today, onDone = { d ->
            dayEpoch = if (d == today) null else d.toEpochDay()
        }, onClose = { picking = false })
    }
}

/**
 * The chosen day's events for one view of Activity › Me ([EventKinds]), newest first, on one glass card;
 * the day's list crossfades as one block (the empty state too), with no row-by-row motion. Logs also
 * reads the technical list ([Store.logTech]).
 */
@Composable
private fun DayLog(day: LocalDate, view: EventKinds.View, empty: String, partner: List<Event>? = null) {
    val c = LocalContext.current
    fun dayOf(ms: Long) = Night.fromMillis(ms).toLocalDate()
    // Logs: completed spans (my sync outages, partner update gaps), each on its own card above the day.
    fun spans(d: LocalDate): List<Pair<String, SpanRec>> =
        if (view != EventKinds.View.LOGS) emptyList()
        else EventKinds.forDay(partner ?: Store.techEvents(c), view, d, ::dayOf)
            .filter { it.type in spanTypes }
            .mapNotNull { e -> SpanRec.parse(e.detail)?.let { e.type to it } }
    fun rows(d: LocalDate): List<Event> {
        val all = when {
            partner != null -> partner
            view == EventKinds.View.LOGS -> Store.events(c) + Store.techEvents(c)
            else -> Store.events(c)
        }
        return EventKinds.forDay(all, view, d, ::dayOf).filter { it.type !in spanTypes || SpanRec.parse(it.detail) == null }
    }
    val daySpans = spans(day)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        daySpans.forEach { (type, rec) ->
            if (type == SpanRec.PARTNER_GAP) PartnerGapCard(rec)
            else SpanCard(Glyph.WIFI, FrostTone.ICE, "Sync offline", rec, "Connection restored")
        }
        // The day's other entries on one card; a day with only spans shows no empty card under them.
        if (daySpans.isEmpty() || rows(day).isNotEmpty()) {
            Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(top = 8.dp, bottom = 8.dp)) {
                Swap(day, Modifier.fillMaxWidth()) { d ->
                    val events = rows(d)
                    Column(Modifier.fillMaxWidth()) {
                        if (events.isEmpty()) {
                            Text(
                                empty,
                                Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextSecondary,
                            )
                        }
                        events.forEachIndexed { i, e -> TimelineRow(e, first = i == 0, last = i == events.lastIndex) }
                    }
                }
            }
        }
    }
}

/** One event on the timeline: a small icon on the rail, what happened and when. */
@Composable
private fun TimelineRow(e: Event, first: Boolean, last: Boolean) {
    val rail = Pal.text.copy(alpha = 0.16f)
    val (g, tone) = logGlyph(e.type)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(start = 16.dp, end = 20.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(40.dp)
                .fillMaxHeight()
                .heightIn(min = 60.dp)
                .drawBehind {
                    val x = size.width / 2f
                    val top = if (first) size.height / 2f else 0f
                    val end = if (last) size.height / 2f else size.height
                    if (end > top) drawLine(rail, Offset(x, top), Offset(x, end), 1.5.dp.toPx())
                },
            contentAlignment = Alignment.Center,
        ) { LensGlyph(g, tone, size = 34.dp) }
        Column(
            Modifier
                .weight(1f)
                .padding(start = 14.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(logTitle(e.type), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = TextMain)
            if (e.detail.isNotBlank() && e.type !in plainTypes) {
                Text(e.detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(Night.fmtTime(e.at), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    }
}

// ============================== Protect ==============================

/** A launchable app. [isProtected]: on the never-locked list (calls, messages, maps, payments…), so it has no rule. */
private data class AppRow(val pkg: String, val label: String, val game: Boolean, val isProtected: Boolean)

/** Bumped whenever an app rule or "Lock all games" changes here, so Protect and its lists re-read [Store]. */
internal val appRulesVersion = mutableIntStateOf(0)

/** The last app list loaded, so the games and always-open lists open without a blank moment. */
private var appListCache: List<AppRow>? = null

private fun ruleLabel(m: LockMode) = when (m) {
    LockMode.OFF -> "Always open"
    LockMode.SOFT -> "Quick Peek allowed"
    LockMode.HARD -> "Locked at night"
}

private fun ruleHelp(m: LockMode, gameRule: Boolean) = when (m) {
    LockMode.OFF -> if (gameRule) "Locked at night: “Lock all games” is on." else "Never locked."
    LockMode.SOFT -> "Locked at night. A ${Night.PASS_MS / 60_000}-min Quick Peek opens it."
    LockMode.HARD -> "Closed all night. Quick Peek doesn't open it."
}

/** Every app with a launcher icon, protected ones included and marked. Null until the first load is done. */
@Composable
private fun rememberInstalledApps(): List<AppRow>? {
    val c = LocalContext.current
    val apps by androidx.compose.runtime.produceState(appListCache, c) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val pm = c.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it != c.packageName }
                .map { pkg ->
                    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
                        .getOrDefault(pkg)
                    AppRow(pkg, label, Locks.isGame(c, pkg), Locks.never(c, pkg))
                }
                .sortedBy { it.label.lowercase() }
        }.also { appListCache = it }
    }
    return apps
}

/** "Game", and whether the games switch or the game's own rule decides it. Null for other apps. */
private fun appKind(c: Context, app: AppRow, lockGames: Boolean): String? = when {
    !app.game -> null
    Locks.chosenMode(c, app.pkg) != LockMode.OFF -> "Game · own rule"
    lockGames -> "Game · locked by “Lock all games”"
    else -> "Game"
}

/** The rule selector for one app; saving works exactly as before (the app's own rule in [Store]). */
@Composable
private fun AppRuleEditor(app: AppRow?, onClose: () -> Unit) {
    val c = LocalContext.current
    app ?: return
    RuleDialog(
        label = app.label,
        chosen = Locks.chosenMode(c, app.pkg),
        gameRule = app.game && Store.lockGames(c),
        onPick = { m ->
            Store.setAppMode(c, app.pkg, m)
            appRulesVersion.intValue++
            onClose()
        },
        onDismiss = onClose,
    )
}

@Composable
private fun AppsNote(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
}

/** Opens Android's Accessibility settings, where the guard is switched on or off. */
private fun openGuardSettings(c: Context) {
    runCatching { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    Toast.makeText(c, "Find “de-doom guard” in Accessibility.", Toast.LENGTH_LONG).show()
}

@Composable
private fun ProtectTab(resume: Int, bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    rememberTicker()
    Sync.version.intValue
    val apps = rememberInstalledApps()
    val v = appRulesVersion.intValue
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<AppRow?>(null) }
    var peekSheet by rememberSaveable { mutableStateOf(false) }
    val guardOn = remember(resume) { guardEnabled(c) }
    val lockGames = remember(v, resume) { Store.lockGames(c) }
    val editable = remember(apps) { apps.orEmpty().filter { !it.isProtected } }
    val limits = Limits.rows(c).associateBy { it.pkg }
    // Apps with a rule of their own, and apps with a daily limit today.
    val overrides = remember(editable, v, resume, limits.keys) {
        editable.filter { Locks.chosenMode(c, it.pkg) != LockMode.OFF || it.pkg in limits }
    }
    val games = remember(editable) { editable.filter { it.game } }
    val gamesLocked = remember(games, v, resume) { games.count { Locks.modeOf(c, it.pkg) != LockMode.OFF } }
    val openCount = remember(editable, v, resume) { editable.count { Locks.modeOf(c, it.pkg) == LockMode.OFF } }
    val q = query.trim()
    val results = remember(apps, q) {
        if (q.isEmpty()) emptyList()
        else apps.orEmpty().filter { it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true) }
    }
    val now = Night.now()
    val nowMs = Clock.ms()
    val night = Night.isNight(c)
    val testUntil = Store.testNightUntil(c)
    val testOn = nowMs < testUntil

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 2.dp, bottom = bottom)) {
        item {
            ProtectStatus(guardOn, night, testOn, testUntil, now, nowMs)
            Spacer(Modifier.height(16.dp))
        }
        item {
            Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 8.dp)) {
                Text(
                    "Rules",
                    Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = TextMain,
                )
                GuardRow(guardOn) { openGuardSettings(c) }
                TideDivider()
                val nextCut = if (night && !testOn) null else Scheduler.nextNightStart(c, now)
                RuleRow(
                    "Night Lock",
                    value = when {
                        testOn -> "Test on"
                        night -> "On now"
                        nextCut != null -> friendlyDayTime(nextCut, now)
                        else -> "Not set"
                    },
                    onClickLabel = "Open Night Lock",
                ) { open(Page.NIGHT) }
                TideDivider()
                RuleSwitchRow("Lock all games", lockGames) {
                    Store.setLockGames(c, it)
                    appRulesVersion.intValue++
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        item {
            FrostSearchField(query, { query = it }, "Search apps", Modifier.padding(bottom = 18.dp))
        }
        if (q.isNotEmpty()) {
            when {
                apps == null -> item { AppsNote("Loading apps…") }
                results.isEmpty() -> item { AppsNote("No apps match “$q”.") }
            }
            itemsIndexed(results, key = { _, a -> a.pkg }) { i, app ->
                GlassSegment(i, results.size) {
                    if (app.isProtected) AppLine(app, "Protected", onClick = null)
                    else AppLine(app, limits[app.pkg]?.let { "${it.limitMin} min limit" } ?: ruleLabel(Locks.modeOf(c, app.pkg)), sub = appKind(c, app, lockGames)) { editing = app }
                }
            }
        } else {
            item {
                Text(
                    "App overrides",
                    Modifier.padding(start = 6.dp, bottom = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = TextSecondary,
                )
            }
            when {
                apps == null -> item { AppsNote("Loading apps…") }
                overrides.isEmpty() -> item { AppsNote("No app overrides") }
            }
            itemsIndexed(overrides, key = { _, a -> "o_" + a.pkg }) { i, app ->
                GlassSegment(i, overrides.size) {
                    val lim = limits[app.pkg]
                    val value = when {
                        lim == null -> ruleLabel(Locks.modeOf(c, app.pkg))
                        lim.leftSec <= 0 -> "Limit used up"
                        else -> "${lim.limitMin} min limit"
                    }
                    AppLine(app, value) { editing = app }
                }
            }
            item {
                Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassLinkRow(
                        "Games",
                        value = when {
                            apps == null -> null
                            games.isEmpty() -> "None"
                            else -> "$gamesLocked of ${games.size} locked"
                        },
                        onClickLabel = "Open games list",
                    ) { open(Page.GAMES) }
                    GlassLinkRow("Always open", value = if (apps != null) "$openCount" else null, onClickLabel = "Open always-open apps") { open(Page.ALWAYS_OPEN) }
                    DayPlan.version.intValue
                    val ownLimits = DayPlan.limits(c).size + DayPlan.windows(c).size
                    GlassLinkRow("App limits & lock windows", value = if (ownLimits == 0) "None" else "$ownLimits", onClickLabel = "Open app limits and lock windows") { open(Page.MY_LIMITS) }
                    val streak = Rules.streak(c)
                    GlassLinkRow(
                        "My rules",
                        value = "$streak-day streak",
                        onClickLabel = "Open my rules, passes and penalties",
                    ) { open(Page.ME) }
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        TideButton("Quick Peek", Modifier.widthIn(min = 200.dp), style = TideButtonStyle.PRIMARY, onClickLabel = "Show Quick Peek") { peekSheet = true }
                    }
                }
            }
        }
    }

    AppRuleEditor(editing) { editing = null }
    if (peekSheet) QuickPeekSheet { peekSheet = false }
}

/** What is active now and when the next lock starts. */
@Composable
private fun ProtectStatus(guardOn: Boolean, night: Boolean, testOn: Boolean, testUntil: Long, now: LocalDateTime, nowMs: Long) {
    val c = LocalContext.current
    val tonight = Night.morningOf(now)
    val next = if (night && !testOn) null else Scheduler.nextNightStart(c, now)
    val right = when {
        testOn -> "Test lock · ${Night.fmtWait(testUntil - nowMs)} left"
        night -> "Night Lock on"
        next != null -> "Night Lock at ${friendlyDayTime(next, now)}"
        else -> "No Night Lock set"
    }
    val lines = buildList {
        if (night && !testOn) {
            add("Ends after your morning check, or by itself at " +
                "${Night.fmtTime(Night.millis(Night.autoEnd(c, tonight)))}." to TextSecondary)
        }
        if (Rules.sosActive(c)) add("Emergency unlock · ${Night.fmtWait(Rules.sosUntil(c) - nowMs)} left · reviewed later" to Bad)
        if (Rules.extraActive(c)) add("Extra time from ${Roles.PARTNER_MID} · ${Night.fmtWait(Rules.extraUntil(c) - nowMs)} left" to Good)
        if (Night.passActive(c)) add("Quick Peek open · ${Night.fmtWait(Store.passUntil(c) - nowMs)} left" to Accent)
        if (Rules.unlockActive(c) && !Rules.sosActive(c)) add("Bonus time · ${Night.fmtWait(Rules.unlockUntil(c) - nowMs)} left" to Accent)
        val limits = Limits.rows(c)
        if (limits.any { it.leftSec <= 0 }) add(Limits.peekLine(c) to TextSecondary)
        Limits.pendingMore(c, Request.MORE_NIGHT)?.let { add("Waiting for approval: ${it.minutes} more min (night lock)" to Accent) }
        limits.forEach { r -> Limits.pendingMore(c, r.pkg)?.let { add("Waiting for approval: ${it.minutes} more min for ${r.label}" to Accent) } }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FrostIcon(if (guardOn) Glyph.SHIELD_PLAIN else Glyph.SHIELD, size = 24.dp, ink = if (guardOn) Pal.greenInk else Pal.bad)
            Text(
                if (guardOn) "Guard on" else "Guard off",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = if (guardOn) Pal.greenInk else Pal.bad,
            )
            Text(right, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = TextSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
        lines.forEach { (t, col) -> Text(t, style = MaterialTheme.typography.bodyMedium, color = col) }
    }
}

/** A rule with a glass switch; the whole row toggles. */
@Composable
private fun RuleSwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(value = checked, interactionSource = source, indication = LocalIndication.current, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
        FrostSwitch(checked, press = source)
    }
}

/**
 * Lock Guard (0.3.7): a glass navigation row, not a switch, because Android's Accessibility settings
 * are where the guard is really turned on or off. The badge shows the guard's actual state ([on] is
 * read again on every return to the app), then a chevron.
 */
@Composable
private fun GuardRow(on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .rowGlass(source)
            .clickable(
                interactionSource = source,
                indication = GlassFocusIndication, // the face brightens; no second glass on press
                onClickLabel = "Open Accessibility settings to turn the guard ${if (on) "off" else "on"}",
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Lock Guard", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
        FrostBadge(if (on) "On" else "Off", if (on) FrostTone.DONE else FrostTone.BAD)
        TideChevron()
    }
}

/** A rule that opens a page: its value at the right, then a chevron. */
@Composable
private fun RuleRow(title: String, value: String, onClickLabel: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
        val flash = rememberStatusFlash(value)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = statusInk(flash()))
        TideChevron()
    }
}

/** One glass row that opens a list, with a short value at the right. */
@Composable
private fun GlassLinkRow(title: String, value: String?, onClickLabel: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .liquidGlass(RoundedCornerShape(22.dp))
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
        val flash = rememberStatusFlash(value)
        if (value != null) Text(value, style = MaterialTheme.typography.bodyLarge, color = statusInk(flash()))
        TideChevron()
    }
}

/** An app in a list: its launcher icon, its name (and a note), and its rule at the right. */
@Composable
private fun AppLine(app: AppRow, value: String, sub: String? = null, onClick: (() -> Unit)?) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    // The rule just changed for this app: only its status words brighten for a moment.
    val flash = rememberStatusFlash(value)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(
                if (onClick != null) Modifier.clickable(onClickLabel = "Change night rule", role = Role.Button, onClick = onClick)
                else Modifier.semantics(mergeDescendants = true) {}
            )
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppIcon(app.pkg, 40.dp)
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            if (stacked) Text(value, style = MaterialTheme.typography.bodyMedium, color = statusInk(flash()))
        }
        if (!stacked) Text(value, style = MaterialTheme.typography.bodyLarge, color = statusInk(flash()))
    }
}

/** A row's status words: their usual secondary ink, brightened toward green by [flash] (0..1). */
@Composable
private fun statusInk(flash: Float): Color =
    if (flash <= 0f) TextSecondary else androidx.compose.ui.graphics.lerp(TextSecondary, Pal.greenInk, flash)

/** One slice of a glass card, for rows inside lazy lists. */
@Composable
private fun GlassSegment(index: Int, count: Int, content: @Composable () -> Unit) {
    val r = 22.dp
    val top = if (index == 0) r else 0.dp
    val bottom = if (index == count - 1) r else 0.dp
    val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    Column(Modifier.fillMaxWidth().liquidGlass(shape, if (count == 1) GlassKind.CARD else GlassKind.FLAT)) {
        if (index > 0) TideDivider()
        content()
    }
}

/** Quick Peek: tonight's passes, how they work, and the daily-limit peek. Nothing here changes a rule. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickPeekSheet(onClose: () -> Unit) {
    val c = LocalContext.current
    rememberTicker()
    val now = Night.now()
    val night = Night.isNight(c)
    val pass = Night.passInfo(c)
    val passOn = Night.passActive(c)
    val lastNight = !night && now.hour < 12
    val passLine = when {
        passOn -> "Running · ${Night.fmtWait(Store.passUntil(c) - Clock.ms())} left"
        pass.used >= Night.MAX_PASSES -> "None left ${if (lastNight) "last night" else "tonight"}"
        pass.waitMs > 0 -> "Cooling down · next one in ${Night.fmtWait(pass.waitMs)}"
        night -> "Ready · tap Quick pass on a locked app"
        else -> "Ready for tonight"
    }
    val softCount = Store.softApps(c).size
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetCloser(sheet, onClose)
    GlassSheet(onDismissRequest = onClose, sheetState = sheet) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Quick Peek", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TextMain)
            Text(
                "Apps set to “Quick Peek allowed” open for ${Night.PASS_MS / 60_000} min during the Night Lock, " +
                    "${Night.MAX_PASSES} times a night, ${Night.COOLDOWN_MS / 60_000} min apart. " +
                    "$softCount app${if (softCount == 1) "" else "s"} allow it.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
            Column(Modifier.fillMaxWidth().liquidGlass(TideGroupShape).padding(18.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (lastNight) "Last night" else "Tonight", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                Text("${pass.used} of ${Night.MAX_PASSES} used", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
                FrostBar(pass.used / Night.MAX_PASSES.toFloat())
                Text(passLine, style = MaterialTheme.typography.bodyMedium, color = if (passOn) Accent else TextSecondary)
                Text("Times a locked app was blocked: ${Store.blocks(c, Night.morningOf(now))}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            if (Limits.rows(c).isNotEmpty()) {
                Text("Daily limits: ${Limits.peekLine(c)}", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { close() }
        }
    }
}

/** Every game, with the rule that is enforced and whether the games switch or the game's own rule sets it. */
@Composable
private fun GamesPage(bottom: Dp) {
    val c = LocalContext.current
    val apps = rememberInstalledApps()
    val v = appRulesVersion.intValue
    var editing by remember { mutableStateOf<AppRow?>(null) }
    val lockGames = remember(v) { Store.lockGames(c) }
    val games = remember(apps) { apps.orEmpty().filter { it.game && !it.isProtected } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = bottom)) {
        item {
            AppsNote(
                if (lockGames) "“Lock all games” is on: games without their own rule lock at night."
                else "“Lock all games” is off: only games with their own rule lock."
            )
            Spacer(Modifier.height(16.dp))
        }
        when {
            apps == null -> item { AppsNote("Loading apps…") }
            games.isEmpty() -> item { AppsNote("No games installed.") }
        }
        itemsIndexed(games, key = { _, a -> a.pkg }) { i, app ->
            val own = Locks.chosenMode(c, app.pkg) != LockMode.OFF
            val source = when {
                own -> "Own rule"
                lockGames -> "From “Lock all games”"
                else -> "No rule"
            }
            GlassSegment(i, games.size) {
                AppLine(app, ruleLabel(Locks.modeOf(c, app.pkg)), sub = source) { editing = app }
            }
        }
    }

    AppRuleEditor(editing) { editing = null }
}

/** Apps that are not locked at night. Taken once per visit, so a row stays put while you change it. */
@Composable
private fun AlwaysOpenPage(bottom: Dp) {
    val c = LocalContext.current
    val apps = rememberInstalledApps()
    val v = appRulesVersion.intValue
    var editing by remember { mutableStateOf<AppRow?>(null) }
    val lockGames = remember(v) { Store.lockGames(c) }
    val shown = remember(apps) {
        apps.orEmpty().filter { !it.isProtected && Locks.modeOf(c, it.pkg) == LockMode.OFF }
    }
    val protectedCount = remember(apps) { apps.orEmpty().count { it.isProtected } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = bottom)) {
        when {
            apps == null -> item { AppsNote("Loading apps…") }
            shown.isEmpty() -> item { AppsNote("Every app has a night rule.") }
        }
        itemsIndexed(shown, key = { _, a -> a.pkg }) { i, app ->
            GlassSegment(i, shown.size) {
                AppLine(app, ruleLabel(Locks.modeOf(c, app.pkg)), sub = appKind(c, app, lockGames)) { editing = app }
            }
        }
        if (protectedCount > 0) {
            item {
                Spacer(Modifier.height(16.dp))
                AppsNote(
                    "Plus $protectedCount protected app${if (protectedCount == 1) "" else "s"} (calls, messages, maps, " +
                        "payments and other essentials) that never lock."
                )
            }
        }
    }

    AppRuleEditor(editing) { editing = null }
}

@Composable
private fun RuleDialog(
    label: String,
    chosen: LockMode,
    gameRule: Boolean,
    onPick: (LockMode) -> Unit,
    onDismiss: () -> Unit,
) {
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { DialogButton("Cancel", TideButtonStyle.QUIET, onClick = onDismiss) },
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Column(Modifier.selectableGroup()) {
                    LockMode.entries.forEach { m ->
                        val sel = chosen == m
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                // The chosen rule sits on green-washed glass; the row presses as glass.
                                .then(if (sel) Modifier.glassFace(RoundedCornerShape(16.dp), LocalGlassBed.current, tint = Pal.green.copy(alpha = 0.16f), depth = 0.5f) else Modifier)
                                .clip(RoundedCornerShape(16.dp))
                                .selectable(selected = sel, role = Role.RadioButton, onClick = { onPick(m) })
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FrostRadio(sel)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    ruleLabel(m),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = TextMain,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Text(
                                    ruleHelp(m, gameRule),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

// ============================== Settings ==============================

/**
 * Permissions & setup and Account & backup, then App preferences (every other settings page, in
 * related groups), then Updates.
 */
@Composable
private fun SettingsTab(resume: Int, bottom: Dp, onOpenSetup: () -> Unit, open: (Page) -> Unit) {
    val c = LocalContext.current
    resume.hashCode()
    Account.version.intValue // sign in, sign out and restore refresh this tab
    Sync.version.intValue // partner link changes refresh the Partner link line
    val checks = remember(resume) { setupChecks(c) }
    val left = checks.count { !it.done && !it.optional }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 6.dp)) {
            SettingsLink(
                Glyph.SHIELD_PLAIN,
                "Permissions & setup",
                if (left == 0) "All set" else "$left step${if (left == 1) "" else "s"} left",
                if (left == 0) Pal.greenInk else Pal.attention,
                onClickLabel = "Open permissions and setup",
                onClick = onOpenSetup,
            )
            HorizontalDivider(Modifier.padding(start = 76.dp, end = 20.dp), thickness = Dp.Hairline, color = Hairline)
            val user = Account.user(c)
            SettingsLink(
                Glyph.KEY,
                "Account & backup",
                if (user == null) "Not signed in to backup"
                else "Signed in as $user · " + if (Account.lastBackupAt(c) > 0) "backed up ${Account.fmtWhen(Account.lastBackupAt(c))}" else "not backed up yet",
                Pal.greenInk,
                onClickLabel = "Open account and backup",
            ) { open(Page.ACCOUNT) }
        }

        AppPreferences(open)

        AppUpdates()
    }
}

/**
 * App preferences: every other settings page, one tap away, in the upper cards' glass. Related rows
 * share a card: your day (routines, schedule, bedtime), your partner (link, penalty list), then
 * privacy and the test tools. Blocked websites has no row (copy cleanup, Dec 2026): its lists, matching and enforcement
 * are unchanged, only the editor is hidden.
 */
@Composable
private fun AppPreferences(open: (Page) -> Unit) {
    val c = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "App preferences",
            Modifier.padding(horizontal = 22.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = TextMain,
        )
        PrefCard {
            PrefRow(Glyph.CALENDAR, "Routines", null) { open(Page.ROUTINES) }
            PrefDivider()
            PrefRow(Glyph.CLOCK, "Schedule", null) { open(Page.SCHEDULE) }
            PrefDivider()
            val bed = Store.bedtimeMin(c)
            PrefRow(Glyph.MOON, "Bedtime", if (bed >= 0) Night.fmtMin(bed) else "Not set") { open(Page.BEDTIME) }
            PrefDivider()
            Alarms.version.intValue
            val next = UserAlarmCore.nextOfAll(UserAlarms.list(c), Night.now())
            PrefRow(Glyph.ALARM, "My alarms", next?.let { (_, t) -> "${CtlCore.dayText(t.toLocalDate(), Clock.today())}, ${SchedCore.fmt(t.hour * 60 + t.minute)}" } ?: "None") { open(Page.MY_ALARMS) }
        }
        PrefCard {
            Sync.version.intValue
            PrefRow(
                Glyph.PEOPLE, "Partner link",
                when (linkState(c)) {
                    LinkState.NONE -> "Not linked"
                    LinkState.WAITING -> "Waiting for partner"
                    LinkState.LINKED -> "Linked with ${Roles.PARTNER_MID}"
                },
            ) { open(Page.LINK) }
            PrefDivider()
            PrefRow(
                Glyph.SCALE,
                "My penalty list",
                Penalties.options(c).size.let { n -> "$n ${if (n == 1) "penalty" else "penalties"}" },
            ) { open(Page.PENALTIES) }
        }
        PrefCard {
            PrefRow(Glyph.EYE, "Privacy & discreet mode", if (Discreet.on(c)) "On: shows as Daily Planner" else "Off") { open(Page.PRIVACY) }
            PrefDivider()
            PrefRow(Glyph.BOLT, "Test tools", null) { open(Page.TESTS) }
        }
    }
}

@Composable
private fun PrefCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 4.dp), content = content)
}

@Composable
private fun PrefDivider() {
    HorizontalDivider(Modifier.padding(start = 62.dp, end = 20.dp), thickness = Dp.Hairline, color = Hairline)
}

/**
 * A compact App preferences row: a 24 dp line icon, the title (18 sp, as in the upper cards' style
 * scale, never smaller than body text), an optional status line, and a chevron. At least 56 dp tall;
 * it grows with larger text. Plain at rest, like Account & backup; while a finger is on it, the same
 * glass slab as Account & backup ([touchGlassPress], 0.3.8), shown at once and cleared on lift,
 * scroll or cancel.
 */
@Composable
private fun PrefRow(g: Glyph, title: String, status: String?, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .touchGlassPress(source)
            .clickable(
                interactionSource = source,
                indication = null, // touchGlassPress draws the press and the focus ring
                onClickLabel = "Open ${title.replace("&", "and")}",
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FrostIcon(g, size = 24.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
            if (status != null) Text(status, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        TideChevron()
    }
}

/** A Settings row with a line icon, a title and a coloured status line. */
@Composable
private fun SettingsLink(g: Glyph, title: String, status: String, statusColor: Color, onClickLabel: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(start = 22.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        FrostIcon(g, size = 32.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = TextMain)
            Text(status, style = MaterialTheme.typography.bodyLarge, color = statusColor)
        }
        TideChevron()
    }
}

/** Updates: from the de-doom server, same signing key only, installed through Android's own installer. */
@Composable
private fun AppUpdates() {
    val c = LocalContext.current
    remember { Updater.load(c) }
    val state = Updater.ui.value
    // While Android's install screen is open the button stays: some phones don't report a cancel there.
    val offer = when (state) {
        is UpdateUi.Available -> state.offer
        is UpdateUi.Installing -> state.offer
        is UpdateUi.Failed -> state.offer
        else -> null
    }
    val status = when (state) {
        UpdateUi.Idle -> null
        UpdateUi.Checking -> "Checking…"
        is UpdateUi.UpToDate -> "Up to date · checked ${ago(state.at)}"
        is UpdateUi.Available -> "Version ${state.offer.versionName} is ready (${mb(state.offer.size)})"
        is UpdateUi.Downloading -> "Downloading ${mb(state.done)} of ${mb(state.offer.size)}…"
        is UpdateUi.Installing -> "Confirm on Android's install screen to finish. Closed it? Tap install again."
        is UpdateUi.Failed -> state.message
    }
    // The last offer, kept while its button folds away.
    val shownOffer = remember { arrayOfNulls<UpdateOffer>(1) }
    if (offer != null) shownOffer[0] = offer
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        FrostIcon(Glyph.SYNC, size = 32.dp, modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text("Updates", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = TextMain)
                Text("Installed version ${Updater.installedName(c)}", style = MaterialTheme.typography.bodyLarge, color = TextSecondary)
                // Checking, up to date, ready and failed share one line that is always there, so the
                // button below never jumps; the words crossfade.
                val accent = state is UpdateUi.Available || state is UpdateUi.Failed
                Swap(status.orEmpty() to accent, key = { it.first }) { (s, a) ->
                    Text(
                        s.ifEmpty { " " },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (a) Accent else TextSecondary,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            AnimatedVisibility(
                visible = offer != null,
                enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
                exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
            ) {
                shownOffer[0]?.let { o ->
                    TideButton("Download and install ${o.versionName}", style = TideButtonStyle.PRIMARY) { Updater.install(c, o) }
                }
            }
            TideButton(
                "Check for updates",
                style = TideButtonStyle.PRIMARY,
                enabled = state !is UpdateUi.Checking && state !is UpdateUi.Downloading,
            ) { Updater.checkNow(c)?.let { Toast.makeText(c, it, Toast.LENGTH_SHORT).show() } }
        }
    }
    AutoUpdateRow()
}

/**
 * Settings › Updates › Auto-update (0.3.11; on by default since 0.4.1). On: a new version is checked,
 * downloaded and verified like Update, then installed in place by Android when de-doom isn't in use,
 * without a tap or a notification where Android allows it. Where Android asks first, the update screen
 * asks when de-doom is next opened. Check for updates stays as the fallback.
 */
@Composable
private fun AutoUpdateRow() {
    val c = LocalContext.current
    Updater.autoVersion.value
    val tick = rememberTicker(5_000)
    val on = Updater.autoOn(c)
    val canInstall = remember(tick, on) { Updater.canInstall(c) }
    val st = remember(tick, on, Updater.autoVersion.value) { Updater.autoState(c) }
    val status = when {
        !on -> "Off. New versions wait for you here."
        !canInstall -> "Android needs your OK once: allow de-doom to install updates."
        st.prompted -> "Android asks you to confirm. Tap Install update."
        st.readyVc > 0 -> "Update downloaded and checked. Installs when de-doom isn't in use" + (st.blocker?.let { " (now: $it)" } ?: ".")
        st.stoppedVc > 0 && st.stopWhy.isNotEmpty() -> st.stopWhy
        st.doneAt > 0 -> "Updated to ${st.doneName} automatically · ${ago(st.doneAt)}"
        else -> "On. Installs new versions by itself when de-doom isn't in use."
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val source = remember { MutableInteractionSource() }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .toggleable(
                    value = on, interactionSource = source, indication = LocalIndication.current, role = Role.Switch,
                    onValueChange = { v ->
                        Updater.setAuto(c, v)
                        // The one-time system setup, Android's own screen.
                        if (v && !Updater.canInstall(c)) Updater.openInstallSettings(c)
                    },
                )
                .padding(start = 72.dp, end = 22.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Auto-update", style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
                Swap(status, key = { it }) { s ->
                    Text(s, style = MaterialTheme.typography.bodyMedium, color = if (on && (!canInstall || st.prompted)) Accent else TextSecondary)
                }
            }
            Spacer(Modifier.width(12.dp))
            FrostSwitch(on, press = source)
        }
        if (on && !canInstall) {
            Row(Modifier.padding(start = 72.dp, end = 22.dp)) {
                TideButton("Allow in Android settings", style = TideButtonStyle.SECONDARY) { Updater.openInstallSettings(c) }
            }
        } else if (on && st.prompted) {
            Row(Modifier.padding(start = 72.dp, end = 22.dp)) {
                TideButton("Install update", style = TideButtonStyle.PRIMARY) { Updater.installWaiting(c) }
            }
        }
    }
}

private fun mb(bytes: Long) = "%.1f MB".format(Locale.ENGLISH, bytes / 1_048_576.0)

/** Settings › Routines: goals, college and the morning, unchanged from before. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutinesPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed = {
        v++
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
    }
    PageColumn(bottom) {
        TideGroup("Goals") {
            ListRow("Workout plan", subtitle = if (Workout.plan(c).all) "All of these every day" else "Any one a day", onClick = { open(Page.WORKOUT) }) { TideChevron() }
            TideDivider()
            ListRow("Study", subtitle = "${Study.goalMin(c)} min a day on alarm days", onClick = { open(Page.STUDY) }) { TideChevron() }
            TideDivider()
            ListRow("Monthly fitness test", onClick = { open(Page.FITNESS) }) { TideChevron() }
        }

        CollegeSettings(changed)

        TideGroup("Morning") {
            // Off by default (and after updating from 0.3.5): nothing rings. Only this switch turns alarms on.
            Alarms.version.intValue
            val alarmsOn = Alarms.on(c)
            SwitchRow(
                "Alarms",
                if (alarmsOn) "The wake alarm and leave-now reminder ring on alarm days."
                else "Off: no wake alarm or leave-now reminder. Times and days are kept.",
                alarmsOn,
            ) { on ->
                if (on) Alarms.switchOn(c) else Alarms.switchOff(c)
                v++
            }
            TideDivider()
            TimeRow("Alarm", Store.wakeMin(c)) { Store.setWakeMin(c, it); changed() }
            TideDivider()
            TimeRow("Leave-now reminder", Store.leaveMin(c)) { Store.setLeaveMin(c, it); changed() }
            TideDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text("Alarm days", style = MaterialTheme.typography.bodyLarge, color = TextMain)
                val days = Store.alarmDays(c)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DayOfWeek.entries.forEach { d ->
                        val on = d.value in days
                        val source = remember { MutableInteractionSource() }
                        Box(
                            Modifier
                                .padding(vertical = 4.dp)
                                .pressBounce(source)
                                .heightIn(min = 48.dp)
                                .glassFace(CircleShape, LocalGlassBed.current, tint = if (on) Pal.green else null)
                                .clip(CircleShape)
                                .toggleable(value = on, interactionSource = source, indication = GlassFocusIndication, role = Role.Checkbox) {
                                    // Alarm days set when a night ends (without an end time): a night already begun keeps its end.
                                    NightSchedule.beforeAlarmDays(c)
                                    Store.setAlarmDays(c, if (on) days - d.value else days + d.value)
                                    changed()
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                (if (on) "✓ " else "") + d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (on) FrostTone.MINT.ink else TextMain,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            TideDivider()
            // Build 62: once Night Lock has its own end time, that is the one automatic unlock; this row only says so.
            val nightEnd = Store.nightEndMin(c)
            if (nightEnd >= 0) {
                ListRow(
                    "No-alarm days: lock ends at",
                    subtitle = "Not used: Night Lock unlocks by ${Night.fmtMin(nightEnd)} every morning. Change it in Protect › Night Lock.",
                    onClick = { open(Page.NIGHT) },
                    onClickLabel = "Open Night Lock",
                ) { TideChevron() }
            } else {
                TimeRow("No-alarm days: lock ends at", Store.noAlarmUnlockMin(c)) {
                    NightSchedule.setNoAlarmUnlock(c, it)?.let { msg -> Toast.makeText(c, msg, Toast.LENGTH_LONG).show() }
                    changed()
                }
            }
        }
    }
}

/**
 * Night Lock, the only place to manage it (Settings has Bedtime instead): tonight's lock as this phone
 * enforces it, with "Lock starts at" and "Lock ends at" together at the top (build 62), a one-night change of
 * its own, then the weekly start plan (the cutoff for each week, its start date and restart).
 */
@Composable
private fun NightLockPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed: () -> Unit = { v++ }
    val say: (NightSchedule.Result) -> Unit = { r ->
        Toast.makeText(c, r.text, Toast.LENGTH_LONG).show()
        if (r.ok) changed()
    }
    val now = Night.now()
    val tonight = Night.morningOf(now)
    val week = Night.rampWeek(c, tonight) + 1
    val ramp = Store.cutoffRamp(c)
    val end = Store.nightEndMin(c)
    PageColumn(bottom) {
        TonightNightLock(v, onChanged = changed)
        Note(
            "Locked apps close at the start time and open again at the end time, or earlier with your morning check. " +
                if (week >= ramp.size) "You're on the final start time." else "Week $week of ${ramp.size}."
        )
        // A partner's change to the weekly plan: who, why and when, above the plan.
        Controls.version.intValue
        Controls.history(c).firstOrNull { it.dir == CtlCore.Dir.IN && it.area == Area.NIGHT.key && it.st == CtlCore.St.OK && it.what.startsWith("Night Lock weekly plan") }?.let { h ->
            Note(
                "Weekly plan changed by ${mid(Sync.partnerName(c))}, ${atText(h.at)}" + (if (h.reason.isNotBlank()) ". Reason: ${h.reason}" else "") + ".",
                TideAttention,
            )
        }
        TideGroup("Weekly start plan") {
            Text(
                "When the lock starts. It moves earlier each week, then stays at the last one.",
                Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
            ramp.forEachIndexed { i, m ->
                if (i > 0) TideDivider()
                TimeRow("Week ${i + 1}" + if (i == ramp.size - 1) "+" else "", m) { new ->
                    // New starts only from 9:00 pm to 9:00 am (build 61), and before the end time (build 62); a
                    // time saved earlier stays as it is. A night already begun keeps its times.
                    say(NightSchedule.setPlan(c, ramp.toMutableList().also { it[i] = new }))
                }
            }
            Text(
                CutoffWindow.TEXT + if (end >= 0) " The lock ends by ${Night.fmtMin(end)} every morning (Lock ends at, above)."
                else " The morning unlock on days without an alarm stays at ${Night.fmtMin(Store.noAlarmUnlockMin(c))}.",
                Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
            TideDivider()
            ListRow("Week 1 started", subtitle = "${Store.rampStart(c)}")
            TideButton(
                "Restart plan from today",
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                style = TideButtonStyle.SECONDARY,
            ) { say(NightSchedule.restartPlan(c)) }
        }
    }
}

/**
 * Tonight's Night Lock: whether it is scheduled, on or off, "Lock starts at" and "Lock ends at" with tonight's actual
 * times (what the lock uses: [NightShare.tonightView], [Night.autoEnd]), who changed the start (and the partner's
 * reason, in full), the phone-free time before Bedtime if one is set, and Change tonight's cutoff, which opens in the
 * card itself (no sheet), in the weekly plan's own time pill and glass buttons. "Lock ends at" opens the time picker
 * and saves the end for every morning ([NightSchedule.setEnd]). Redrawn each minute and whenever a change arrives.
 */
@Composable
private fun TonightNightLock(planVersion: Int, onChanged: () -> Unit) {
    val c = LocalContext.current
    val nv = NightShare.version.intValue
    // A partner's change (Lock ends at, the weekly plan) arrives through Partner controls.
    val cv = Controls.version.intValue
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            tick++
        }
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    val (morning, t) = remember(planVersion, nv, tick, Sync.version.intValue) { NightShare.tonightView(c) }
    val nowMs = Clock.ms()
    val testOn = nowMs < Store.testNightUntil(c)
    val fmt: (Long) -> String = { Night.fmtTime(it) }
    val who = when (t.source) {
        NightShareCore.Source.PARTNER -> "Changed by ${Roles.PARTNER_MID}"
        NightShareCore.Source.SELF -> "Changed by you"
        NightShareCore.Source.PLAN -> null
    }
    val status = listOfNotNull(
        when (t.state) {
            NightShareCore.State.ACTIVE -> "Active since ${fmt(t.since)}"
            NightShareCore.State.OFF -> "Off tonight"
            NightShareCore.State.SCHEDULED -> "Scheduled"
        },
        who,
    ).joinToString(" · ")
    // A night that had begun when the schedule was edited keeps its times; the settings count from the next one.
    val held = remember(planVersion, nv, cv, tick, morning) { Night.held(c, morning) }
    val endMin = remember(planVersion, cv) { Store.nightEndMin(c) }
    val endBy = remember(planVersion, cv) { Store.nightEndByPartner(c) }
    val endAt = remember(planVersion, nv, cv, tick, morning) { Night.millis(Night.autoEnd(c, morning)) }
    val next = remember(planVersion, nv, cv, tick, morning, held) {
        held?.let {
            val n = morning.plusDays(1)
            val s = Night.millis(Night.planStart(c, n))
            val e = Night.millis(Night.settingsEnd(c, n))
            if (s - Night.millis(n.minusDays(1).atStartOfDay()) != it.start - Night.millis(morning.minusDays(1).atStartOfDay()) ||
                e - Night.millis(n.atStartOfDay()) != it.end - Night.millis(morning.atStartOfDay())
            ) s to e else null
        }
    }
    // The weekly plan's own cutoff, to tell a penalty's earlier start from the plan.
    val base = remember(planVersion, morning) {
        val m = Night.cutoffMin(c, morning)
        val day = if (m >= 12 * 60) morning.minusDays(1) else morning
        Night.millis(day.atStartOfDay().plusMinutes(m.toLong()))
    }
    val earlier = if (held != null) 0 else ((base - t.planned) / 60_000).coerceAtLeast(0)
    val plan = "Weekly plan ${fmt(t.planned)}" + if (earlier > 0) " (${NightShareCore.fmtGap(earlier)} earlier: penalty)" else ""
    val source = when (t.source) {
        NightShareCore.Source.PLAN -> when {
            held != null -> "From your weekly plan, as it was when tonight began"
            earlier > 0 -> "From your weekly plan, ${NightShareCore.fmtGap(earlier)} earlier (penalty)"
            else -> "From your weekly plan"
        }
        NightShareCore.Source.SELF -> listOfNotNull(
            if (t.setAt > 0) "You set it at ${fmt(t.setAt)}" else "You set it",
            "tonight only",
            plan,
        ).joinToString(" · ")
        NightShareCore.Source.PARTNER -> listOfNotNull(
            if (t.state == NightShareCore.State.OFF && t.off > 0) "Turned off at ${fmt(t.off)}" else null,
            if (t.setAt > 0) "Changed at ${fmt(t.setAt)}" else null,
            "tonight only",
            plan,
        ).joinToString(" · ")
    }
    val bed = Store.bedtimeMin(c)
    val gap = if (bed >= 0 && t.state != NightShareCore.State.OFF) NightShareCore.gapMin(morning, Night.fromMillis(t.start), bed) else null
    val locked = t.state == NightShareCore.State.ACTIVE || testOn

    TideGroup("Tonight's Night Lock") {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp).semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            FrostIcon(Glyph.MOON, size = 24.dp, modifier = Modifier.padding(top = 2.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(status, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = TextMain)
                if (t.source == NightShareCore.Source.PARTNER) {
                    Text(
                        t.reason?.let { "Reason: $it" } ?: "No reason provided",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (t.reason != null) TextMain else TextSecondary,
                    )
                }
                if (testOn) Text("Test lock on · ${Night.fmtWait(Store.testNightUntil(c) - nowMs)} left", style = MaterialTheme.typography.bodyMedium, color = Accent)
            }
        }
        TideDivider()
        NightTimeRow(
            "Lock starts at", fmt(t.start), source,
            onClickLabel = "Change tonight's Night Lock cutoff",
            onClick = if (locked) null else ({ editing = true }),
        )
        TideDivider()
        NightTimeRow(
            "Lock ends at", fmt(endAt), "Unlocks by this time. Wake Check can unlock earlier.",
            onClickLabel = "Change when Night Lock ends",
        ) {
            val cur = if (endMin >= 0) endMin else Night.fromMillis(endAt).let { it.hour * 60 + it.minute }
            showTimePicker(c, cur) { m ->
                val r = NightSchedule.setEnd(c, m)
                Toast.makeText(c, r.text, Toast.LENGTH_LONG).show()
                if (r.ok) onChanged()
            }
        }
        val notes = buildList {
            if (endMin < 0) {
                add(
                    "No end time set: it ends by 12:00 pm on alarm days and ${Night.fmtMin(Store.noAlarmUnlockMin(c))} on other days " +
                        "(Settings › Routines). Set one to use the same time every morning." to TextSecondary,
                )
            } else {
                add("Every morning, alarm or not. This is the only automatic unlock time." to TextSecondary)
                // Build 63: set by the partner, with their reason.
                endBy?.let { add(("Set by ${Roles.PARTNER_MID}" + if (it.isNotBlank()) ". Reason: $it" else "") to TextMain) }
            }
            next?.let { (s, e) ->
                add(
                    "Tonight had already begun when the schedule changed, so it keeps these times. " +
                        "From the next night: ${fmt(s)} to ${fmt(e)}." to TideAttention,
                )
            }
            if (bed >= 0 && t.state != NightShareCore.State.OFF) {
                add(
                    (if (gap != null) "${NightShareCore.fmtGap(gap)} phone-free before bedtime (${Night.fmtMin(bed)})"
                    else "Bedtime ${Night.fmtMin(bed)} is at or before tonight's cutoff: no phone-free time") to
                        (if (gap != null) Pal.greenInk else TideAttention),
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            notes.forEach { (s, col) -> Text(s, style = MaterialTheme.typography.bodyMedium, color = col) }
        }
        if (endMin >= 0) {
            TideButton(
                "Remove end time",
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp),
                style = TideButtonStyle.QUIET,
                onClickLabel = "Remove Night Lock's end time",
            ) {
                val r = NightSchedule.setEnd(c, NightEnd.NOT_SET)
                Toast.makeText(c, r.text, Toast.LENGTH_LONG).show()
                if (r.ok) onChanged()
            }
        }
        val open = editing && !locked
        AnimatedVisibility(
            visible = !open,
            enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
            exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
        ) {
            Column {
                TideButton(
                    "Change tonight's cutoff",
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = if (locked) 4.dp else 16.dp),
                    style = TideButtonStyle.SECONDARY,
                    enabled = !locked,
                    onClickLabel = "Change tonight's Night Lock cutoff",
                ) { editing = true }
                if (locked) {
                    Text(
                        "Night Lock is on now, so tonight's cutoff can't be changed until it ends.",
                        Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = open,
            enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
            exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
        ) {
            OwnCutoffEditor(morning, t, endAt, onDone = { editing = false })
        }
    }
}

/** A time in the smoked-glass pill, as [TimeRow] shows it, with a line under the label; [onClick] null: shown only. */
@Composable
private fun NightTimeRow(label: String, time: String, sub: String, onClickLabel: String, onClick: (() -> Unit)?) {
    ListRow(label, subtitle = sub, onClick = onClick, onClickLabel = onClickLabel) {
        Text(
            time,
            Modifier
                .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = TextMain,
        )
    }
}

/**
 * Change tonight's cutoff on this phone, inside the Tonight card: the weekly plan's time pill for a one-night
 * time, then Save for tonight, Use weekly plan tonight (when tonight differs) or Cancel. The plan itself is untouched.
 * [endAt]: when tonight ends by itself; a start at or after it is refused.
 */
@Composable
private fun OwnCutoffEditor(morning: LocalDate, t: NightShareCore.Tonight, endAt: Long, onDone: () -> Unit) {
    val c = LocalContext.current
    var pick by rememberSaveable { mutableIntStateOf(Night.fromMillis(t.start).let { it.hour * 60 + it.minute }) }
    val at = NightShare.startAt(morning, pick)
    val passed = at <= Clock.ms()
    val done: (NightShareCore.OwnNo?, String) -> Unit = { no, ok ->
        Toast.makeText(
            c,
            when (no) {
                null -> ok
                NightShareCore.OwnNo.LOCKED -> "Night Lock is on now. Tonight's cutoff can't be changed until it ends."
                NightShareCore.OwnNo.OUTSIDE -> "That time isn't part of tonight."
                NightShareCore.OwnNo.WINDOW -> CutoffWindow.TEXT
                NightShareCore.OwnNo.AFTER_END -> "Tonight's lock ends at ${Night.fmtTime(endAt)}. Pick a start before it."
            },
            Toast.LENGTH_SHORT,
        ).show()
        onDone()
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        TideDivider()
        TimeRow("Tonight only", pick) { pick = it }
        Text(
            when {
                at >= endAt -> "That's at or after tonight's end (${Night.fmtTime(endAt)}). Pick an earlier start."
                passed -> "That time has passed: Night Lock starts as soon as you save."
                else -> "Your weekly plan (${Night.fmtTime(t.planned)}) and your partner link stay as they are."
            },
            Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = if (passed || at >= endAt) TideAttention else TextSecondary,
        )
        if (t.source != NightShareCore.Source.PLAN) {
            TideButton(
                "Use weekly plan tonight",
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                style = TideButtonStyle.SECONDARY,
            ) { done(NightShare.setOwn(c, 0), "Tonight follows your weekly plan: ${Night.fmtTime(t.planned)}") }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TideButton("Cancel", Modifier.weight(1f), style = TideButtonStyle.QUIET) { onDone() }
            TideButton("Save for tonight", Modifier.weight(1f)) { done(NightShare.setOwn(c, at), "Tonight's cutoff: ${Night.fmtTime(at)}") }
        }
    }
}

/**
 * Bedtime: when you plan to fall asleep. Only shown next to tonight's cutoff as phone-free time; it changes
 * no lock, alarm or morning check, and it starts unset (never taken from the cutoff).
 */
@Composable
private fun BedtimePage(bottom: Dp) {
    val c = LocalContext.current
    var bed by remember { mutableIntStateOf(Store.bedtimeMin(c)) }
    val nv = NightShare.version.intValue
    val view = remember(bed, nv) { NightShare.tonightView(c) }
    PageColumn(bottom) {
        TideGroup(null) {
            ListRow(
                "I plan to sleep at",
                subtitle = if (bed < 0) "Not set" else null,
                onClick = {
                    val cur = if (bed >= 0) bed else 0
                    showTimePicker(c, cur) { m ->
                        Store.setBedtimeMin(c, m)
                        bed = Store.bedtimeMin(c)
                    }
                },
                onClickLabel = if (bed < 0) "Set bedtime" else "Change bedtime",
            ) {
                Text(
                    if (bed >= 0) Night.fmtMin(bed) else "Set",
                    Modifier
                        .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = TextMain,
                )
            }
            if (bed >= 0) {
                val (morning, t) = view
                TideDivider()
                val line = if (t.state == NightShareCore.State.OFF) "Night Lock is off tonight."
                else NightShareCore.gapMin(morning, Night.fromMillis(t.start), bed)
                    ?.let { "Tonight: ${NightShareCore.fmtGap(it)} phone-free (Night Lock ${Night.fmtTime(t.start)})." }
                    ?: "Tonight's Night Lock (${Night.fmtTime(t.start)}) starts at or after your bedtime: no phone-free time."
                ListRow(line)
                TideButton(
                    "Clear bedtime",
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    style = TideButtonStyle.QUIET,
                ) {
                    Store.setBedtimeMin(c, -1)
                    bed = Store.bedtimeMin(c)
                }
            }
        }
        Note("Bedtime is only for you: it shows how long you're off your phone before sleep. It doesn't change Night Lock, your alarms or your morning check. Night Lock is in Protect.")
    }
}

/** Blocked websites, unchanged from before. */
@Composable
private fun SitesPage(bottom: Dp) {
    val c = LocalContext.current
    PageColumn(bottom) {
        TideGroup(null) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SitesField("Hard (never at night)", Store.hardSitesText(c)) { Store.setHardSites(c, it) }
                SitesField("Soft (open in a Quick Peek)", Store.softSitesText(c)) { Store.setSoftSites(c, it) }
            }
        }
    }
}

/**
 * Test tools: non-alarm checks only (a short Night Lock test). There is no alarm test here: the
 * alarm is never triggered from Settings.
 */
@Composable
private fun TestsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed = {
        v++
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
    }
    PageColumn(bottom) {
        TideGroup(null) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TideButton("Test night lock for 3 minutes", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) {
                    Store.setTestNightUntil(c, Clock.ms() + 3 * 60_000)
                    Enforcer.apply(c)
                    changed()
                    Toast.makeText(c, "Night lock on for 3 minutes. Try a locked app.", Toast.LENGTH_LONG).show()
                }
                TideButton("Stop test", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) {
                    Store.setTestNightUntil(c, 0)
                    Enforcer.apply(c)
                    changed()
                }
            }
        }
        if (BuildConfig.TEST_HOOKS) TideGroup("Test build") {
            ListRow("Lock screen preview", subtitle = "What a locked Quick Peek app shows", onClick = { open(Page.LOCK_PREVIEW) }) { TideChevron() }
        }
    }
}

@Composable
private fun CollegeSettings(changed: () -> Unit) {
    val c = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { changed() }
    TideGroup("College") {
        TimeRow("First lecture (check in by)", College.startMin(c)) { College.setStartMin(c, it); changed() }
        TideDivider()
        ListRow(
            if (College.configured(c)) "College spot saved" else "College spot not saved",
            subtitle = if (busy) "Finding where you are…" else "Save this while at college. Check-in works within ${College.RADIUS_M.toInt()} m. Your partner never sees a location.",
        )
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            TideButton(
                if (College.configured(c)) "I'm at college: save this spot again" else "I'm at college: save this spot",
                Modifier.fillMaxWidth(),
                style = TideButtonStyle.SECONDARY,
                enabled = !busy,
            ) {
                if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                } else {
                    busy = true
                    College.locate(c) { loc ->
                        busy = false
                        if (loc == null) {
                            Toast.makeText(c, "Couldn't get your location. Turn on Location and try again.", Toast.LENGTH_LONG).show()
                        } else {
                            College.save(c, loc)
                            Toast.makeText(c, "College spot saved. Checking in starts tomorrow.", Toast.LENGTH_LONG).show()
                        }
                        changed()
                    }
                }
            }
        }
    }
}

/** The whole row opens the time picker; the time shows as a pill on the right. */
@Composable
internal fun TimeRow(label: String, minutes: Int, onPick: (Int) -> Unit) {
    val c = LocalContext.current
    ListRow(
        label,
        onClick = {
            showTimePicker(c, minutes, onPick)
        },
        onClickLabel = "Change time",
    ) {
        Text(
            Night.fmtMin(minutes),
            Modifier
                .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = TextMain,
        )
    }
}

@Composable
private fun SitesField(label: String, initial: String, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onSave(it) },
        label = { Text(label) },
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

// ============================== Setup ==============================

enum class SetupId { GUARD, NOTIFS, ACTIVITY, OVERLAY, FULL_SCREEN, EXACT, BATTERY, CALLS, GRAY }

data class SetupCheck(
    val id: SetupId,
    val title: String,
    val short: String,
    val done: Boolean,
    val optional: Boolean = false,
    val skipped: Boolean = false,
)

/** The same checks as v0.1.2 Setup. Black & white counts as done when granted or skipped. */
fun setupChecks(c: Context): List<SetupCheck> {
    val nm = c.getSystemService(NotificationManager::class.java)
    val am = c.getSystemService(AlarmManager::class.java)
    val pm = c.getSystemService(PowerManager::class.java)
    val grayOk = Grayscale.canControl(c)
    val skipGray = Store.flag(c, "skip_gray")
    return buildList {
        add(SetupCheck(SetupId.GUARD, "Lock guard (Accessibility)", "Lock guard", guardEnabled(c)))
        add(SetupCheck(SetupId.NOTIFS, "Notifications", "Notifications", nm.areNotificationsEnabled()))
        add(
            SetupCheck(
                SetupId.ACTIVITY, "Physical activity", "Physical activity",
                c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED,
            )
        )
        add(SetupCheck(SetupId.OVERLAY, "Show on top of other apps", "Show on top", Settings.canDrawOverlays(c)))
        if (Build.VERSION.SDK_INT >= 34) {
            add(SetupCheck(SetupId.FULL_SCREEN, "Full-screen alarm", "Full-screen alarm", nm.canUseFullScreenIntent()))
        }
        add(SetupCheck(SetupId.EXACT, "Exact alarms", "Exact alarms", Scheduler.canExact(am)))
        add(
            SetupCheck(
                SetupId.BATTERY, "Battery: unrestricted", "Battery",
                pm.isIgnoringBatteryOptimizations(c.packageName),
            )
        )
        add(
            SetupCheck(
                SetupId.CALLS, "Call penalties", "Call penalties",
                Calls.rolesHeld(c) && c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
                optional = true,
            )
        )
        add(
            SetupCheck(
                SetupId.GRAY, "Black & white", "Black & white",
                done = grayOk || skipGray, optional = true, skipped = !grayOk && skipGray,
            )
        )
    }
}

@Composable
private fun SetupTab(resume: Int, bottom: Dp) {
    var v by remember { mutableIntStateOf(0) }
    rememberTicker(2000)
    resume.hashCode(); v.hashCode()
    val askPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { v++ }
    var showDone by rememberSaveable { mutableStateOf(false) }

    val checks = setupChecks(LocalContext.current)
    val required = checks.filter { !it.optional }
    val todo = required.filter { !it.done }
    val optionalTodo = checks.filter { it.optional && !it.done }
    val done = checks.filter { it.done }
    val launch: (String) -> Unit = { askPerm.launch(it) }
    val changed: () -> Unit = { v++ }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (todo.isEmpty()) "All required steps are done."
            else "${todo.size} of ${required.size} required steps left.",
            Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = if (todo.isEmpty()) Good else TextMain,
        )
        if (todo.isNotEmpty()) {
            GroupHeader("To do")
            todo.forEach { SetupStepCard(it, launch, changed) }
        }
        if (optionalTodo.isNotEmpty()) {
            GroupHeader("Optional")
            optionalTodo.forEach { SetupStepCard(it, launch, changed) }
        }
        if (done.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClickLabel = if (showDone) "Hide finished steps" else "Show finished steps", role = Role.Button) {
                        showDone = !showDone
                    }
                    .semantics { stateDescription = if (showDone) "Expanded" else "Collapsed" }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Done (${done.size})",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = TextSecondary,
                )
                // Show / Hide on a small glass pill, so it reads as a control (the whole row is the target).
                Row(
                    Modifier
                        .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                        .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (showDone) "Hide" else "Show",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextMain,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(6.dp))
                    FrostArrow(if (showDone) FrostArrowDir.UP else FrostArrowDir.DOWN, size = 16.dp)
                }
            }
            AnimatedVisibility(
                visible = showDone,
                enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.PAGE_SLIDE, easing = Motion.Settle)),
                exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.PAGE_SLIDE, easing = Motion.Settle)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { done.forEach { SetupStepCard(it, launch, changed) } }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupStepCard(check: SetupCheck, askPerm: (String) -> Unit, onChanged: () -> Unit) {
    val c = LocalContext.current
    val pkgUri = Uri.parse("package:${c.packageName}")
    val (body, help, actions) = setupContent(c, check.id, pkgUri, askPerm)
    // Device-specific paths and the USB command stay folded away until Setup help is tapped.
    var showHelp by rememberSaveable(check.id) { mutableStateOf(false) }
    val (tag, tagColor) = when {
        check.skipped -> "Skipped" to TextSecondary
        check.done -> "Done" to Good
        check.optional -> "Optional" to TextSecondary
        else -> "Needs action" to TideAttention
    }
    Surface(Modifier.fillMaxWidth().tideCard(RoundedCornerShape(24.dp)), shape = RoundedCornerShape(24.dp), color = Color.Transparent, contentColor = TextMain) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                FrostStepMark(check.done, skipped = check.skipped)
                Spacer(Modifier.width(14.dp))
                Text(
                    buildAnnotatedString {
                        append(check.title)
                        withStyle(SpanStyle(color = tagColor, fontWeight = FontWeight.Medium)) { append(" · $tag") }
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (!check.done) {
                Text(body, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            if (!check.done && help != null && showHelp) {
                Text(help, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                if (check.id == SetupId.GRAY) GrayCommand()
            }
            if (check.id == SetupId.GRAY) GraySkip(onChanged)
            if (!check.done) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEachIndexed { i, (label, act) ->
                        TideButton(label, style = if (i == 0 && !check.optional) TideButtonStyle.PRIMARY else TideButtonStyle.SECONDARY) { runCatching { act() } }
                    }
                    if (help != null) {
                        TideButton(if (showHelp) "Hide help" else "Setup help", style = TideButtonStyle.QUIET) { showHelp = !showHelp }
                    }
                }
            } else if (check.id == SetupId.GRAY && Grayscale.canControl(c) && actions.isNotEmpty()) {
                TideButton(actions.first().first, style = TideButtonStyle.SECONDARY) { runCatching { actions.first().second() } }
            }
        }
    }
}

/** The one-time USB command for black & white, shown only under Setup help. */
@Composable
private fun GrayCommand() {
    val c = LocalContext.current
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Charcoal)
            .padding(12.dp)
    ) {
        SelectionContainer {
            Text(Grayscale.adbCommand(c), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Accent)
        }
    }
}

@Composable
private fun GraySkip(onChanged: () -> Unit) {
    val c = LocalContext.current
    if (!Grayscale.canControl(c)) {
        val skipped = Store.flag(c, "skip_gray")
        val source = remember { MutableInteractionSource() }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = skipped, interactionSource = source, indication = LocalIndication.current, role = Role.Switch) {
                    if (it) Store.setFlag(c, "skip_gray") else Store.clearFlag(c, "skip_gray")
                    onChanged()
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Skip black & white on this phone", Modifier.weight(1f))
            FrostSwitch(skipped, press = source)
        }
    }
}

/** What a setup step says (its purpose), its optional Setup help, and its buttons. */
private data class SetupContent(val body: String, val help: String?, val actions: List<Pair<String, () -> Unit>>)

/**
 * Body text and buttons for each step (the buttons are unchanged from v0.1.2). Long device-specific
 * paths and the USB command are [SetupContent.help], shown only after Setup help is tapped.
 */
private fun setupContent(
    c: Context,
    id: SetupId,
    pkgUri: Uri,
    askPerm: (String) -> Unit,
): SetupContent = when (id) {
    SetupId.GUARD -> SetupContent(
        "Closes locked apps. Turn on de-doom guard in Accessibility.",
        "Settings → Accessibility → Installed apps → de-doom guard → On. Greyed out? " +
            "App info → ⋮ (top right) → Allow restricted settings, then retry.",
        listOf(
            "Open Accessibility" to { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            "App info" to { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)) },
        ),
    )
    SetupId.NOTIFS -> SetupContent(
        "For the alarm, night mode and reminders.", null,
        listOf(
            "Allow" to {
                if (Build.VERSION.SDK_INT >= 33) askPerm(Manifest.permission.POST_NOTIFICATIONS)
                else c.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
                )
            },
        ),
    )
    SetupId.ACTIVITY -> SetupContent(
        "To count your morning steps.", null,
        listOf("Allow" to { askPerm(Manifest.permission.ACTIVITY_RECOGNITION) }),
    )
    SetupId.OVERLAY -> SetupContent(
        "So the lock screen can appear over a locked app.", null,
        listOf("Open" to { c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)) }),
    )
    SetupId.FULL_SCREEN -> SetupContent(
        "So the alarm shows even when the phone is locked.", null,
        listOf(
            "Open" to {
                if (Build.VERSION.SDK_INT >= 34) {
                    c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri))
                }
            },
        ),
    )
    SetupId.EXACT -> SetupContent(
        "So the alarm and cutoff happen on the minute.", null,
        listOf(
            "Open" to {
                if (Build.VERSION.SDK_INT >= 31) c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
            },
        ),
    )
    SetupId.BATTERY -> SetupContent(
        "Keeps the phone from putting de-doom to sleep.",
        "Samsung: Settings → Battery → Background usage limits → remove de-doom from Sleeping and Deep " +
            "sleeping apps. OnePlus: Settings → Apps → de-doom → Battery usage → turn on Allow background " +
            "activity and Allow auto launch.",
        listOf(
            "Allow" to {
                @Suppress("BatteryLife")
                c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
            },
        ),
    )
    SetupId.CALLS -> SetupContent(
        "Only for call penalties. Blocks normal calls with one number while the penalty runs. " +
            "WhatsApp is never touched.",
        null,
        listOf(
            "Allow call blocking" to {
                val rm = c.getSystemService(android.app.role.RoleManager::class.java)
                val act = c as? android.app.Activity
                if (act != null) {
                    if (!rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING)) {
                        act.startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_SCREENING), 41)
                    } else if (!rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_REDIRECTION)) {
                        act.startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_REDIRECTION), 42)
                    }
                }
            },
            "Allow contacts" to { askPerm(Manifest.permission.READ_CONTACTS) },
        ),
    )
    SetupId.GRAY -> SetupContent(
        "Turns the screen black & white during the Night Lock. Needs a one-time step on a computer.",
        "Connect to a laptop and run this command once. OnePlus / Oppo / Realme: first turn on " +
            "Developer options → Disable permission monitoring.",
        listOf(
            "Test 5 seconds" to {
                if (Grayscale.set(c, true)) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ Grayscale.set(c, false) }, 5000)
                } else {
                    Toast.makeText(c, "Not set up yet. See Setup help.", Toast.LENGTH_LONG).show()
                }
            },
        ),
    )
}

fun guardEnabled(c: Context): Boolean {
    val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?: return false
    val me = ComponentName(c, GuardService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

// ============================== event names and icons ==============================

/** An event's words without the leading emoji: an icon shows the kind instead. */
private fun logTitle(t: String): String {
    val p = prettyType(t)
    val i = p.indexOf(' ')
    return if (i in 1..4 && !p[0].isLetterOrDigit()) p.substring(i + 1) else p
}

/** An icon and tone per event kind. Unverified-like states stay neutral; only real breaks are rose. */
private fun logGlyph(t: String): Pair<Glyph, FrostTone> = when (t) {
    "NIGHT_START" -> Glyph.MOON to FrostTone.ICE
    "WAKE_ON_TIME", "WAKE_DONE" -> Glyph.CHECK to FrostTone.DONE
    "WAKE_LATE" -> Glyph.SUN to FrostTone.WARN
    "WAKE_MISSED", "BREAK" -> Glyph.CROSS to FrostTone.BAD
    "QUICK_PASS", "PEEK" -> Glyph.EYE to FrostTone.ICE
    "GUARD_ON" -> Glyph.SHIELD_OK to FrostTone.DONE
    "GUARD_OFF" -> Glyph.SHIELD to FrostTone.WARN
    "CLOCK_CHANGED" -> Glyph.CLOCK to FrostTone.WARN
    "APPEAL", "MORE_ASKED" -> Glyph.SCALE to FrostTone.ICE
    "APPEAL_OK", "REQUEST_OK" -> Glyph.CHECK to FrostTone.DONE
    "APPEAL_NO", "REQUEST_NO" -> Glyph.CROSS to FrostTone.NEUTRAL
    "PENALTY_PICKED", "PENALTY_ON" -> Glyph.SCALE to FrostTone.WARN
    "PENALTY_ENDED" -> Glyph.SCALE to FrostTone.DONE
    "SICK" -> Glyph.THERMO to FrostTone.NEUTRAL
    "UNLOCK" -> Glyph.UNLOCK to FrostTone.WARN
    "BONUS", "REWARD" -> Glyph.STAR to FrostTone.DONE
    "SKIP" -> Glyph.STAR to FrostTone.ICE
    "EXAM" -> Glyph.BOOK to FrostTone.ICE
    "STUDY_START" -> Glyph.BOOK to FrostTone.ICE
    "STUDY_DONE", "WORKOUT", "FITNESS", "COLLEGE_IN" -> Glyph.CHECK to FrostTone.DONE
    "STUDY_STOP" -> Glyph.STOP to FrostTone.NEUTRAL
    "WORKOUT_START" -> Glyph.BARBELL to FrostTone.ICE
    "COLLEGE_OFF" -> Glyph.SCHOOL to FrostTone.NEUTRAL
    "COLLEGE_SET" -> Glyph.PIN to FrostTone.ICE
    "CALL_BLOCKED" -> Glyph.PHONE to FrostTone.WARN
    "CALL_EMERGENCY" -> Glyph.PHONE to FrostTone.ICE
    "RESTORE", "RESTORE_ON", "RESTORE_SKIP" -> Glyph.CLOUD to FrostTone.ICE
    "UNLINK" -> Glyph.LINK to FrostTone.NEUTRAL
    "NOTIF" -> Glyph.BELL to FrostTone.ICE
    "EXTRA_TIME", "EXTRA_GIVEN" -> Glyph.HOURGLASS to FrostTone.DONE
    "WOKE_UP" -> Glyph.SUN to FrostTone.DONE
    "EXCUSED", "EXCUSE_OFF" -> Glyph.CALENDAR to FrostTone.NEUTRAL
    "SCHEDULE" -> Glyph.CLOCK to FrostTone.ICE
    "SHARE", "APP_SHARE_ON", "APP_SHARE_EDIT" -> Glyph.PEOPLE to FrostTone.ICE
    "APP_SHARE_OFF" -> Glyph.PEOPLE to FrostTone.NEUTRAL
    "MORE_OK" -> Glyph.HOURGLASS to FrostTone.DONE
    "MORE_NO" -> Glyph.CROSS to FrostTone.NEUTRAL
    "ALARMS_ON" -> Glyph.BELL to FrostTone.ICE
    "ALARMS_OFF" -> Glyph.BELL to FrostTone.NEUTRAL
    "APP_UPDATE_START" -> Glyph.CLOUD to FrostTone.ICE
    "APP_UPDATED", "APP_INSTALLED" -> Glyph.CHECK to FrostTone.DONE
    "APP_UPDATE_DOWNLOADED" -> Glyph.CLOUD to FrostTone.ICE
    "APP_UPDATE_FAILED", "BACKUP_FAILED", "SYNC_ERROR", "ERROR" -> Glyph.CLOUD to FrostTone.WARN
    "BACKUP_SAVED" -> Glyph.CLOUD to FrostTone.DONE
    "SYNC_LOST" -> Glyph.SYNC to FrostTone.WARN
    "SYNC_OFFLINE" -> Glyph.WIFI to FrostTone.ICE
    "PARTNER_GAP" -> Glyph.CLOCK to FrostTone.WARN
    "SYNC_BACK", "SYNC_FIRST" -> Glyph.SYNC to FrostTone.DONE
    "SYNC_REVOKED" -> Glyph.SYNC to FrostTone.NEUTRAL
    "APP_SHARE_ALL" -> Glyph.PEOPLE to FrostTone.ICE
    "APP_LOCKS_ON", "PARTNER_LOCKS" -> Glyph.LOCK to FrostTone.ICE
    "APP_LOCKS_OFF", "PARTNER_LOCKS_NO" -> Glyph.LOCK to FrostTone.NEUTRAL
    "PARTNER_NIGHT", "NIGHT_TONIGHT", "NIGHT_PLAN" -> Glyph.MOON to FrostTone.ICE
    "PARTNER_NIGHT_NO" -> Glyph.MOON to FrostTone.NEUTRAL
    else -> Glyph.HISTORY to FrostTone.ICE
}

private fun prettyType(t: String) = when (t) {
    "NIGHT_START" -> "🌙 Night Lock started"
    "WOKE_UP" -> "☀️ Woke up"
    "EXCUSED" -> "🗓️ Excused"
    "EXCUSE_OFF" -> "🗓️ Excuse undone"
    "SCHEDULE" -> "🗓️ Schedule changed"
    "SHARE" -> "👥 Sharing changed"
    "WAKE_ON_TIME" -> "✅ Up on time"
    "WAKE_LATE" -> "⚠️ Wake check late"
    "WAKE_MISSED" -> "❌ Wake check missed"
    "WAKE_DONE" -> "☀️ Morning check complete"
    "QUICK_PASS" -> "⏱️ Quick Peek used"
    "PEEK" -> "⏱️ Limit peek used"
    "GUARD_ON" -> "🛡️ Guard on"
    "GUARD_OFF" -> "⚠️ Guard turned off"
    "CLOCK_CHANGED" -> "⚠️ Phone clock changed"
    "BREAK" -> "❌ Rule broken"
    "APPEAL" -> "✍️ Appeal sent"
    "APPEAL_OK" -> "✅ Appeal accepted"
    "APPEAL_NO" -> "❌ Appeal denied"
    "MORE_ASKED" -> "✍️ More time asked"
    "PENALTY_PICKED" -> "⚖️ Penalty picked"
    "PENALTY_ON" -> "⚖️ Penalty started"
    "PENALTY_ENDED" -> "🕊️ Penalty ended early"
    "SICK" -> "🤒 Sick day"
    "UNLOCK" -> "🔓 Emergency unlock"
    "BONUS" -> "🎁 Bonus hour used"
    "SKIP" -> "🎟️ Skip pass used"
    "EXAM" -> "📖 Exam night asked"
    "REQUEST_OK" -> "✅ Request approved"
    "REQUEST_NO" -> "❌ Request declined"
    "REWARD" -> "🏆 Reward"
    "STUDY_START" -> "📚 Study started"
    "STUDY_DONE" -> "✅ Study session complete"
    "STUDY_STOP" -> "⏹️ Study stopped early"
    "WORKOUT_START" -> "💪 Workout started"
    "WORKOUT" -> "💪 Workout complete"
    "COLLEGE_IN" -> "🎓 At college"
    "COLLEGE_OFF" -> "🎓 No college today"
    "COLLEGE_SET" -> "📍 College spot saved"
    "CALL_BLOCKED" -> "📵 Call blocked"
    "RESTORE" -> "☁️ Restored from backup"
    "RESTORE_ON" -> "☁️ Restored routines turned on"
    "RESTORE_SKIP" -> "☁️ Restored routines not used"
    "CALL_EMERGENCY" -> "🚨 Emergency call let through"
    "FITNESS" -> "🏋️ Fitness test"
    "UNLINK" -> "🔗 Unlinked"
    "NOTIF" -> "🔔 Notification (test build: shown here only)"
    "EXTRA_TIME" -> "⏳ Extra time from partner"
    "EXTRA_GIVEN" -> "⏳ Extra time given"
    "MORE_OK" -> "⏳ More time approved"
    "MORE_NO" -> "❌ More time declined"
    "ALARMS_ON" -> "⏰ Alarms on"
    "ALARMS_OFF" -> "⏰ Alarms off"
    "APP_SHARE_ON" -> "👥 App time sharing on"
    "APP_SHARE_EDIT" -> "👥 Shared apps changed"
    "APP_SHARE_OFF" -> "👥 App time sharing off"
    "APP_UPDATE_START" -> "⬇️ Installing update"
    "APP_UPDATED" -> "✅ App updated"
    "APP_INSTALLED" -> "✅ Installed a new version"
    "APP_UPDATE_DOWNLOADED" -> "⬇️ Update downloaded"
    "APP_UPDATE_FAILED" -> "⚠️ Update not installed"
    "BACKUP_SAVED" -> "☁️ Backup saved"
    "BACKUP_FAILED" -> "⚠️ Backup not saved"
    "SYNC_FIRST" -> "🔄 First update from partner"
    "SYNC_LOST" -> "⚠️ Partner sync interrupted"
    "SYNC_OFFLINE" -> "📶 Sync offline"
    "PARTNER_GAP" -> "🕒 No updates from partner"
    "SYNC_BACK" -> "🔄 Partner sync working again"
    "SYNC_ERROR" -> "⚠️ Sync error"
    "SYNC_REVOKED" -> "🔄 App time removed from the old link"
    "ERROR" -> "⚠️ Error"
    "APP_SHARE_ALL" -> "👥 Sharing all app time"
    "APP_LOCKS_ON" -> "🔒 App locks shared with partner"
    "APP_LOCKS_OFF" -> "🔒 App locks no longer shared"
    "PARTNER_LOCKS" -> "🔒 Partner changed app locks"
    "PARTNER_LOCKS_NO" -> "🔒 Partner's app lock change not applied"
    "PARTNER_NIGHT" -> "🌙 Partner changed your Night Lock"
    "PARTNER_NIGHT_NO" -> "🌙 Partner's Night Lock change not applied"
    "NIGHT_TONIGHT" -> "🌙 Tonight's Night Lock changed"
    "NIGHT_PLAN" -> "🌙 Night Lock schedule changed"
    else -> t
}
