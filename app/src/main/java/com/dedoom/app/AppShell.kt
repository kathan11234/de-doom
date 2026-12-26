package com.dedoom.app

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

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
internal fun App(resume: Int, goTo: LiveNow.Go? = null, arrived: () -> Unit = {}) {
    val c = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(if (goTo == LiveNow.Go.SETTINGS) Dest.SETTINGS.ordinal else 0) }
    val scope = rememberCoroutineScope()
    // The open pages (0.3.9: a stack, so Back always returns exactly one page). Saved by name.
    val nav = rememberSaveable(
        saver = Saver<SlideNav<Page>, ArrayList<String>>(
            save = { ArrayList(it.stack.map { p -> p.name }) },
            restore = { names -> SlideNav(names.mapNotNull { n -> Page.entries.firstOrNull { it.name == n } }, scope, ::fromPill) },
        ),
    ) { SlideNav(emptyList(), scope, ::fromPill) }
    /** The droplet's list of notifications. */
    val notice = remember { NoticeState() }
    /** The Partner dashboard's held drop, a card over everything here (PartnerDrop.kt). */
    val drops = remember { DropState(scope) }
    /** The glass cards Home's controls turn into (HomeLens.kt), and the dashboard its Partner button shows when held (PartnerPeek.kt). */
    val home = rememberHomeLens()
    val peek = remember { PeekState(scope) }
    var navHeightPx by remember { mutableIntStateOf(0) }
    // Where the page layers start on screen; Partner's reaches up over the bar, to the top edge.
    var layersAt by remember { mutableStateOf(Offset.Zero) }
    // Content scrolls under the floating nav. The measured nav height (system bar included) plus a
    // clear gap lets the last buttons scroll fully above the dock in any orientation or font size.
    val bottomPad = with(LocalDensity.current) { navHeightPx.toDp() } + 28.dp
    val dest = Dest.entries[tab.coerceIn(0, Dest.entries.size - 1)]
    val open: (Page) -> Unit = { nav.push(it) }
    val tabFade = remember { TabFade(Dest.entries.size, dest.ordinal, scope) }
    /** Every change of tab: open pages leave, and the tabs' fade starts here, before the new one is first drawn. */
    val toTab: (Dest) -> Unit = { d ->
        if (d.ordinal == tab) nav.popAll() else {
            val role = nav.roleOf(-1)
            nav.clearByFade()
            // A tab covered by a page was not on screen: it never fades back into view.
            val seen = if (role == SlideRole.COVERED || role == SlideRole.UNDER) nav.baseSeen else 1f
            tabFade.pick(tab, d.ordinal, seen, nav.reduce)
            tab = d.ordinal
        }
    }
    /** To what the droplet shows or a notification is about: its page, its tab, or the list. */
    val go: (LiveNow.Go) -> Unit = { to ->
        when (to) {
            LiveNow.Go.STUDY -> open(Page.STUDY)
            LiveNow.Go.WORKOUT -> open(Page.WORKOUT)
            LiveNow.Go.NIGHT -> open(Page.NIGHT)
            LiveNow.Go.ALARMS -> open(Page.MY_ALARMS)
            LiveNow.Go.LIMITS -> open(Page.MY_LIMITS)
            LiveNow.Go.RULES -> open(Page.ME)
            LiveNow.Go.PROTECT -> toTab(Dest.PROTECT)
            LiveNow.Go.HOME -> toTab(Dest.HOME)
            LiveNow.Go.ACTIVITY -> toTab(Dest.ACTIVITY)
            LiveNow.Go.SETTINGS -> toTab(Dest.SETTINGS)
            LiveNow.Go.PARTNER -> open(Page.PARTNER)
            LiveNow.Go.REQUEST -> open(Page.REQUEST)
            LiveNow.Go.NOTICES -> notice.show(true)
        }
    }
    val openSetup = { nav.push(Page.SETUP) }
    // Back: a sheet or dialog closes itself first (its own window); then the top page (following the
    // edge swipe where Android reports it); then back to Home; then out of the app as Android does it.
    // A notification was tapped, with de-doom closed or already open: once to its place, never again after a turn or the PIN.
    LaunchedEffect(goTo) {
        goTo ?: return@LaunchedEffect
        withFrameNanos {} // the dock has its place, for the list to grow from
        if (goTo != LiveNow.Go.NOTICES && notice.open) notice.show(false)
        go(goTo)
        arrived()
    }
    // Another page or tab: the keyboard doesn't come along.
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(nav.stack.size, nav.top, dest) { focusManager.clearFocus() }
    SlideBackHandler(nav)
    BackHandler(enabled = nav.isEmpty && dest != Dest.HOME) { toTab(Dest.HOME) }

    val backdrop = if (rememberGlassSupported()) rememberBackdrop() else null
    val reduce = rememberReducedMotion()
    nav.reduce = reduce
    // The background's reactions (drift with drags, lights under taps and switches); still when idle.
    BgMotion.Runner(reduce)
    drops.reduce = reduce
    home.reduce = reduce
    peek.reduce = reduce
    // Another page, a tab or the notifications came to the front: Home's cards don't stay over them.
    val atHome = dest == Dest.HOME && nav.isEmpty && !notice.open
    LaunchedEffect(atHome) { if (!atHome) { home.leave(); peek.gone() } }
    // Nor does a control's card over another page than the dashboard it belongs to.
    val atDash = nav.top == Page.PARTNER && !notice.open || atHome && peek.shown
    LaunchedEffect(atDash) { drops.front = atDash; if (!atDash) drops.gone() }
    // The rest of the app waits under an open card: neither read out nor reached by a keyboard.
    val covered = drops.kind != null || home.covered || peek.shown

    // Tabs built so far; the rest are built one at a time once the first screen has settled.
    val built = remember { mutableStateListOf(dest) }
    LaunchedEffect(dest) { if (dest !in built) built.add(dest) }
    LaunchedEffect(Unit) {
        delay(900)
        for (d in Dest.entries) if (d !in built) {
            Quiet.wait() // never under a finger that scrolls Home
            built.add(d)
            delay(350)
        }
    }
    val guardOn = remember(resume) { guardEnabled(c) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // Watches every touch (takes none) so the background can react to it.
        BoxWithConstraints(Modifier.fillMaxSize().reactiveBackgroundInput().hidesDonePill(home)) {
          CompositionLocalProvider(LocalHomeLens provides home) {
            val stage = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
            // The wallpaper is drawn on the content side; the dock samples the backdrop (see spaceBackdrop).
            val pageBackdrop = Modifier.spaceBackdrop(backdrop)
            val tabWidth = 640.dp
            // Everything a card lies over: softened, and neither touched, read out nor reached by a keyboard.
            Box(
                Modifier.fillMaxSize().underDrop(drops).underPeek(peek)
                    .then(if (covered) Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {} else Modifier),
            ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .then(pageBackdrop)
                    .statusBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Shared chrome: stays put while pages slide.
                TopBar(
                    nav,
                    // Partner opening over Home takes the switch with the rest of Home, by its own progress.
                    themeShown = dest == Dest.HOME && nav.stack.all(::fromPill),
                    onHold = if (atHome) ({ haptic.performHapticFeedback(HapticFeedbackType.LongPress); home.leave(); peek.show() }) else null,
                    modifier = Modifier.widthIn(max = tabWidth + 32.dp),
                )
                // The four tabs stay composed once built (the ones not opened yet are built shortly after
                // launch), so switching only changes which one is drawn: a direct crossfade, interrupted
                // from wherever it is by the next switch. Each tab and each page is one layer with its own
                // title, so a title always moves with its page ([SlideNav]).
                Box(
                    Modifier.fillMaxSize().onGloballyPositioned {
                        layersAt = it.positionInRoot()
                        nav.origin = Offset(layersAt.x, 0f)
                        nav.stage = Size(it.size.width.toFloat(), it.size.height + layersAt.y)
                    }.keyboardRoom(),
                ) {
                    val baseRole = nav.roleOf(-1)
                    for (d in Dest.entries) {
                        if (d != dest && d !in built) continue
                        key(d) {
                            TabLayer(
                                shown = d == dest,
                                active = d == dest && nav.isEmpty,
                                alpha = { tabFade.alpha(d.ordinal) },
                                slide = if (d == dest) baseRole else null,
                                nav = nav,
                                title = {
                                    when (d) {
                                        // Read again on its own, so the date turns at midnight with nobody touching the phone.
                                        Dest.HOME -> { rememberTicker(30_000); ScreenTitle(
                                            Clock.today().format(headerDateFmt),
                                            Modifier.widthIn(max = tabWidth + 32.dp),
                                            size = 28,
                                            short = Clock.today().format(headerDateShortFmt),
                                        ) { GuardChip(guardOn, openSetup) } }
                                        else -> ScreenTitle(d.label, Modifier.widthIn(max = tabWidth + 32.dp))
                                    }
                                },
                            ) {
                                Box(Modifier.padding(horizontal = 16.dp).widthIn(max = tabWidth).fillMaxSize()) {
                                    when (d) {
                                        Dest.HOME -> HomeScreen(resume, bottomPad, open)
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
                            // Only the page on top goes back: a second tap on its arrow while it leaves does nothing.
                            val back = { if (nav.stack.lastIndex == i) nav.pop() }
                            // The Partner page, and whatever was opened from it.
                            val partnerInk = nav.shown.take(i + 1).any(::fromPill)
                            val inner: @Composable (Modifier) -> Unit = { header ->
                                CompositionLocalProvider(LocalPartnerInk provides partnerInk) { Column(Modifier.fillMaxSize().then(if (fromPill(p)) Modifier.behindDrop(drops) else Modifier), horizontalAlignment = Alignment.CenterHorizontally) {
                                    // A second tap while the page over this one is still leaving was meant for that one.
                                    PageHeader(titleOf(p), { if (!nav.leaving) back() }, header.widthIn(max = tabWidth + 32.dp))
                                    Box(Modifier.padding(horizontal = 16.dp).widthIn(max = tabWidth).fillMaxSize()) {
                                        PageContent(p, resume, bottomPad, open, go, back)
                                    }
                                } }
                            }
                            if (fromPill(p)) CompositionLocalProvider(LocalDrops provides drops) { PartnerLayer(nav, i, p, layersAt.y, tabWidth + 32.dp, inner) }
                            else Box(Modifier.fillMaxSize().slideLayer(nav, nav.roleOf(i))) { inner(Modifier) }
                        }
                    }
                }
            }
            // Tapping the tab already shown goes back to its root page (the top page slides off); another
            // tab crossfades in while any open page fades out.
            val onDockSelect: (Int, Boolean) -> Unit = { slot, _ ->
                Dest.entries.getOrNull(slot)?.let(toTab)
            }
            // The dock, with its drop on the right (NowBell.kt).
            DockWithDrop(
                backdrop,
                Dest.entries.size,
                dest.icon,
                notice,
                go = go,
                next = { open(Page.NEXT) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { navHeightPx = it.height }
                    .navigationBarsPadding()
                    .padding(vertical = 14.dp),
            ) { state, pose ->
                PillDock(
                    state = state,
                    pose = pose,
                    labels = Dest.entries.map { it.label },
                    icons = Dest.entries.map { it.icon },
                    selected = dest.ordinal,
                    onSelect = onDockSelect,
                )
            }
            }
            val roof = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() } + 12.dp
            HomeLensOverlay(home, backdrop, stage) { HomeCardContent(it, guardOn, open) { toTab(Dest.PROTECT) } }
            // The dashboard over Home steps back under a control's card as its page does.
            Box(
                Modifier.fillMaxSize().underDrop(drops).behindDrop(drops)
                    .then(if (drops.kind != null) Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {} else Modifier),
            ) { PartnerPeek(peek, drops, nav.pill.translate(nav.origin), tabWidth, open) }
            PartnerDropCard(drops, bottomPad - 20.dp, roof)
            InboxPanel(notice, backdrop, open)
          }
        }
    }
}

/** One open page's content (its title is drawn by the layer around it). */
@Composable
private fun PageContent(p: Page, resume: Int, bottomPad: Dp, open: (Page) -> Unit, go: (LiveNow.Go) -> Unit, back: () -> Unit) {
    when (p) {
        Page.SETUP -> SetupTab(resume, bottomPad)
        Page.NIGHT -> NightLockPage(bottomPad)
        Page.BEDTIME -> BedtimePage(bottomPad)
        Page.ROUTINES -> RoutinesPage(bottomPad, open)
        Page.SITES -> SitesPage(bottomPad)
        Page.TESTS -> TestsPage(bottomPad, open)
        Page.PARTNER -> PartnerPage(bottomPad, open)
        Page.PARTNER_ACTIVITY -> ActivityTab(resume, bottomPad, open, partner = true)
        Page.ME -> MePage(bottomPad, open)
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
        Page.SHARE_APP_LOCKS -> AllowAppLocksPage(bottomPad, resume)
        Page.MANAGE_APP_LOCKS -> ManageAppLocksPage(bottomPad, open)
        Page.CONTROLS -> PartnerControlsPage(bottomPad, open)
        Page.CTL_PERMISSIONS -> CtlPermissionsPage(bottomPad)
        Page.CTL_SENT -> ChangesSentPage(bottomPad)
        Page.REQUESTS -> RequestsPage(bottomPad, open)
        Page.PARTNER_RECORD -> PartnerRecordPage(bottomPad, open)
        Page.PARTNER_UNLOCKS -> PartnerUnlocksPage(bottomPad)
        Page.PARTNER_NIGHTS -> PartnerNightsPage(bottomPad)
        Page.PARTNER_DAYS -> PartnerDaysPage(bottomPad)
        Page.PARTNER_ROUTINES -> PartnerRoutinesPage(bottomPad, open)
        Page.PARTNER_FITNESS -> PartnerFitnessPage(bottomPad)
        Page.MY_REQUESTS -> MyRequestsPage(bottomPad, open)
        Page.PARTNER_PENALTIES -> PenaltiesAppealsPage(bottomPad, open)
        Page.PARTNER_LINK -> PartnerLinkPage(bottomPad, open)
        Page.CTL_NIGHT -> CtlNightPage(bottomPad, open)
        Page.CTL_BEDTIME -> CtlBedtimePage(bottomPad)
        Page.CTL_ALARMS -> CtlAlarmsPage(bottomPad)
        Page.CTL_WORKOUT -> CtlWorkoutPage(bottomPad)
        Page.CTL_STUDY -> CtlStudyPage(bottomPad)
        Page.CTL_LIMITS -> CtlLimitsPage(bottomPad)
        Page.MY_ALARMS -> MyAlarmsPage(bottomPad, resume)
        Page.MY_LIMITS -> MyLimitsPage(bottomPad, resume)
        Page.NEXT -> NextPage(bottomPad, go)
        Page.MY_TASKS -> MyTasksPage(bottomPad)
    }
}

/**
 * One kept-alive tab: its title and its content. While hidden it stays composed and measured but is
 * not placed, so it is not drawn, cannot be touched and is not in the accessibility tree. Picking
 * another tab crossfades the content in the draw phase only (never recomposing it); the title changes
 * at once, as it always has. [alpha]: its part of the one fade all tabs share ([TabFade]). [slide]: the shown tab's place under open pages ([SlideNav.roleOf] for the
 * base); null for the other tabs. [active]: on screen with no page over it (its tickers run).
 */
@Composable
private fun TabLayer(
    shown: Boolean,
    active: Boolean,
    alpha: () -> Float,
    slide: SlideRole?,
    nav: SlideNav<Page>,
    title: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val activeState = remember { mutableStateOf(active) }
    SideEffect { activeState.value = active }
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
                            if (alpha() > 0f) placeable.place(0, 0)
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
                    this.alpha = alpha()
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
private fun TopBar(nav: SlideNav<Page>, themeShown: Boolean, onHold: (() -> Unit)?, modifier: Modifier = Modifier) {
    val covered = nav.top?.let(::fromPill) == true
    fun fades(alpha: () -> Float) = Modifier.outsideGlass(nav).graphicsLayer {
        this.alpha = alpha()
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
    Row(
        // 8 dp above the 54 dp switch: the same height with or without it.
        modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            // Under the open Partner page: neither read out nor reached by a keyboard.
            .then(if (covered) Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {} else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(fades { nav.switchAlpha }) {
            ThemeSlot(themeShown)
        }
        Spacer(Modifier.weight(1f))
        Box(fades { nav.barAlpha }) { OfflineChip() }
        PartnerButton(nav, Page.PARTNER, onHold) { nav.pill = it.translate(-nav.origin) }
    }
}

@Composable
private fun ThemeSlot(shown: Boolean) =
    AnimatedVisibility(shown, enter = fadeIn(tween(Motion.TAB_FADE)), exit = fadeOut(tween(Motion.TAB_FADE))) { ThemeSwitch() }

/** Partner grows out of its pill and takes the bar's place; every other page slides in under the bar. */
private fun fromPill(p: Page) = p == Page.PARTNER

/**
 * The Partner page's layer: from the top edge of the screen ([above] px over the other layers), so its
 * header stands where the pill's bar was. [content] draws the page, with a modifier for its header.
 */
@Composable
private fun PartnerLayer(nav: SlideNav<Page>, index: Int, page: Page, above: Float, maxWidth: Dp, content: @Composable (Modifier) -> Unit) {
    val d = LocalDensity.current
    val dark = Look.dark.value
    val opened = remember(nav, index) { { if (nav.shown.lastIndex == index && nav.morphTop) nav.p else 1f } }
    Box(
        Modifier
            .layout { measurable, c ->
                val up = above.roundToInt()
                val placeable = measurable.measure(c.copy(minHeight = c.maxHeight + up, maxHeight = c.maxHeight + up))
                layout(placeable.width, c.maxHeight) { placeable.place(0, -up) }
            }
            .slideLayer(nav, nav.roleOf(index))
            .glassTouches(nav, page)
            .partnerGlass(nav, dark),
    ) {
        PartnerWords(
            Modifier
                .clearAndSetSemantics {}
                .graphicsLayer {
                    if (!nav.morphing) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val g = nav.glass(density)
                    val edge = ((nav.stage.width - maxWidth.toPx()) / 2).coerceAtLeast(0f)
                    translationX = g.labelLeft(nav.pill.left, edge + 12.dp.toPx())
                    translationY = nav.pill.top
                    alpha = g.label
                },
        )
        CompositionLocalProvider(LocalOpened provides opened) {
            val bar = WindowInsets.statusBars.getTop(d)
            Box(Modifier.padding(top = with(d) { bar.toDp() })) {
                content(
                    Modifier
                        .pushShut(nav, page, bar.toFloat())
                        .graphicsLayer {
                            alpha = MorphShape.title(opened())
                            translationX = (1 - MorphShape.ease(opened() / .62f)) * 34 * density
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                )
            }
        }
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
            color = titleInk(),
        )
    }
}

/** "9:30 pm", "12:30 am tonight" (up to 5:00 am), "9:00 am tomorrow", or a dated time further out. */
internal fun friendlyDayTime(t: LocalDateTime, now: LocalDateTime): String {
    val time = Night.fmtTime(Night.millis(t))
    // After midnight, but still this activity day: people call that tonight.
    if (t.toLocalDate() == now.toLocalDate().plusDays(1) && Rules.activityDay(t) == Rules.activityDay(now)) return "$time tonight"
    return when (t.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()) {
        0L -> time
        1L -> "$time tomorrow"
        else -> Night.fmtDayTime(t)
    }
}
