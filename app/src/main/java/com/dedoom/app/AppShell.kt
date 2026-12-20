package com.dedoom.app

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The four tabs, in the reviewed order. Everything else is a sub-page ([Page]). The pill keeps its own glyphs. */
private enum class Dest(val label: String, val icon: NavIcon) {
    HOME("Home", NavIcon.TODAY),
    ACTIVITY("Activity", NavIcon.LOG),
    PROTECT("Protect", NavIcon.APPS),
    SETTINGS("Settings", NavIcon.SETTINGS),
}

private val headerDateFmt = DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.ENGLISH)
private val headerDateShortFmt = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)

@Composable
internal fun App(resume: Int, startOnSettings: Boolean = false, settingsAsk: Int = 0) {
    val c = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(if (startOnSettings) Dest.SETTINGS.ordinal else 0) }
    val scope = rememberCoroutineScope()
    // The open pages (0.3.9: a stack, so Back always returns exactly one page). Saved by name.
    val nav = rememberSaveable(
        saver = Saver<SlideNav<Page>, ArrayList<String>>(
            save = { ArrayList(it.stack.map { p -> p.name }) },
            restore = { names -> SlideNav(names.mapNotNull { n -> Page.entries.firstOrNull { it.name == n } }, scope) },
        ),
    ) { SlideNav(emptyList(), scope) }
    var navHeightPx by remember { mutableIntStateOf(0) }
    // Where the page layers start on screen (a pill's bounds are turned into their coordinates).
    var layersAt by remember { mutableStateOf(Offset.Zero) }
    val morphTint = Pal.text
    // Content scrolls under the floating nav. The measured nav height (system bar included) plus a
    // clear gap lets the last buttons scroll fully above the dock in any orientation or font size.
    val bottomPad = with(LocalDensity.current) { navHeightPx.toDp() } + 28.dp
    val dest = Dest.entries[tab.coerceIn(0, Dest.entries.size - 1)]
    val open: (Page) -> Unit = { nav.push(it) }
    val openSetup = { nav.push(Page.SETUP) }
    // Back: a sheet or dialog closes itself first (its own window); then the top page (following the
    // edge swipe where Android reports it); then back to Home; then out of the app as Android does it.
    // "Update ready" tapped while de-doom was already open: Settings, where Updates is, as on a fresh open.
    LaunchedEffect(settingsAsk) {
        if (settingsAsk > 0) {
            nav.clearByFade()
            tab = Dest.SETTINGS.ordinal
        }
    }
    SlideBackHandler(nav)
    BackHandler(enabled = nav.isEmpty && dest != Dest.HOME) { tab = Dest.HOME.ordinal }
    // The quick-add sheet (+ Add on Home): the day it adds to, or null = closed.
    var addDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val openAdd: (LocalDate) -> Unit = { addDay = it.toEpochDay() }

    val backdrop = if (rememberGlassSupported()) rememberBackdrop() else null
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
            // The wallpaper is drawn on the content side; the dock samples the backdrop (see spaceBackdrop).
            val pageBackdrop = Modifier.spaceBackdrop(backdrop)
            val tabWidth = 640.dp
            Column(
                Modifier
                    .fillMaxSize()
                    .then(pageBackdrop)
                    .statusBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Shared chrome: stays put while pages slide.
                // The Partner pill: its page grows out of it (Nav.kt, pushMorph), in the layers' coordinates.
                TopBar(
                    open,
                    { pill -> nav.pushMorph(Page.PARTNER, pill.translate(-layersAt)) },
                    themeShown = dest == Dest.HOME && nav.isEmpty,
                    modifier = Modifier.widthIn(max = tabWidth + 32.dp),
                )
                // The four tabs stay composed once built (the ones not opened yet are built shortly after
                // launch), so switching only changes which one is drawn: a direct crossfade, interrupted
                // from wherever it is by the next switch. Each tab and each page is one layer with its own
                // title, so a title always moves with its page ([SlideNav]).
                Box(Modifier.fillMaxSize().onGloballyPositioned { layersAt = it.positionInRoot() }) {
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
                                            short = Clock.today().format(headerDateShortFmt),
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
                                Modifier
                                    .fillMaxSize()
                                    .slideLayer(nav, nav.roleOf(i))
                                    // Growing out of a pill: the pill's glass tint, then the page fading in. The tint
                                    // reaches up over the top bar (the pill is there); the morph's outline clips it.
                                    .drawBehind {
                                        nav.morphTint(i).let { f ->
                                            if (f > 0f) drawRect(
                                                morphTint.copy(alpha = 0.14f * f),
                                                topLeft = Offset(0f, -size.height),
                                                size = Size(size.width, size.height * 2f),
                                            )
                                        }
                                    }
                                    .graphicsLayer { alpha = nav.morphAlpha(i) },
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
            PillDock(
                backdrop = backdrop,
                labels = Dest.entries.map { it.label },
                icons = Dest.entries.map { it.icon },
                selected = dest.ordinal,
                onSelect = onDockSelect,
                modifier = dockModifier,
            )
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
        Page.PARTNER_ACTIVITY -> ActivityTab(resume, bottomPad, open, partner = true)
        Page.ME -> MePage(bottomPad)
        Page.LINK -> LinkPage(bottomPad, open)
        Page.LINK_JOIN -> LinkJoinPage(bottomPad, back)
        Page.PENALTIES -> PenaltiesPage(bottomPad)
        Page.WORKOUT -> WorkoutPage(bottomPad, open)
        Page.STUDY -> StudyPage(bottomPad)
        Page.FITNESS -> FitnessPage(bottomPad)
        Page.PRIVACY -> PrivacyPage(bottomPad)
        Page.NOTIFICATIONS -> NotificationsPage(resume, bottomPad)
        Page.ACCOUNT -> AccountPage(bottomPad)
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

/**
 * Every screen: Partner at the top right; on Home only (no page open), the sun / moon switch at the top
 * left. It fades in and out in place, so the bar's height never changes.
 */
@Composable
private fun TopBar(open: (Page) -> Unit, openPartner: (Rect) -> Unit, themeShown: Boolean, modifier: Modifier = Modifier) {
    Row(
        // 8 dp above the 54 dp switch: the same height with or without it.
        modifier.fillMaxWidth().heightIn(min = 62.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(themeShown, enter = fadeIn(tween(Motion.TAB_FADE)), exit = fadeOut(tween(Motion.TAB_FADE))) { ThemeSwitch() }
        Spacer(Modifier.weight(1f))
        OfflineChip()
        PartnerButton(open, openPartner)
    }
}

/**
 * "Offline" beside the Partner pill while this phone can't reach the partner server ([Sync.offlineSince]);
 * TalkBack reads when it last synced. Nothing while online or unlinked.
 */
@Composable
private fun OfflineChip() {
    val c = LocalContext.current
    val tick = rememberTicker(15_000)
    Sync.version.intValue
    val since = remember(tick, Sync.version.intValue) { Sync.offlineSince(c) }
    AnimatedVisibility(since > 0, enter = fadeIn(tween(Motion.TAB_FADE)), exit = fadeOut(tween(Motion.TAB_FADE))) {
        val last = Sync.lastSync(c)
        Row(
            Modifier
                .padding(end = 10.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Offline" + if (last > 0) ", last synced ${ago(last)}" else ""
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Pal.attention))
            Text("Offline", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = Pal.attention, maxLines = 1)
        }
    }
}

/** A tab's big title, with an optional item at the right (Guard on Home). */
@Composable
private fun ScreenTitle(title: String, modifier: Modifier = Modifier, size: Int = 34, short: String? = null, trailing: (@Composable () -> Unit)? = null) {
    // With [short], the title stays on one line: the short form is used when the full one doesn't fit
    // (large text on a narrow phone).
    var useShort by remember(title) { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (useShort && short != null) short else title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge.copy(fontSize = size.sp, lineHeight = (size + 6).sp, letterSpacing = (-0.5).sp),
            fontWeight = FontWeight.Bold,
            color = Pal.text,
            maxLines = if (short != null) 1 else Int.MAX_VALUE,
            softWrap = short == null,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (short != null && !useShort && it.hasVisualOverflow) useShort = true },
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
            color = Pal.text,
        )
    }
}

internal fun friendlyDayTime(t: LocalDateTime, now: LocalDateTime): String {
    val time = Night.fmtTime(Night.millis(t))
    return when (t.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()) {
        0L -> time
        1L -> "$time tomorrow"
        else -> Night.fmtDayTime(t)
    }
}
