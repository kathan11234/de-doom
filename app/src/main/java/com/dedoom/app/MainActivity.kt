package com.dedoom.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.CompositingStrategy
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import kotlin.math.sign
import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.TimePickerDialog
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)
    private val locked = mutableStateOf(false)
    private var stoppedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Clock.read(this, intent) // test builds only: fixture clock
        Store.installDay(this)
        Store.rampStart(this)
        runCatching { Account.finishRestore(this) } // a restore the app didn't get to finish
        locked.value = Discreet.hasPin(this)
        if (BuildConfig.TEST_HOOKS) DockLab.read(intent)
        SpaceQa.read(intent) // test builds only
        if (BuildConfig.FIXTURES) Fixtures.read(this, intent) // synthetic data, test builds only
        UpdateDebug.read(this, intent) // debug builds only; release builds ignore it
        // Opened from the "update ready" notification: start on Settings, where App updates is.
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
                    App(resumeTick.intValue, startOnSettings)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = Clock.ms()
    }

    override fun onStart() {
        super.onStart()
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

/** Fixed bottom destinations. Everything else is a sub-page ([Page]) opened from Today or Settings. */
private enum class Dest(val label: String, val icon: NavIcon) {
    TODAY("Today", NavIcon.TODAY), APPS("Apps", NavIcon.APPS), LOG("Log", NavIcon.LOG), SETTINGS("Settings", NavIcon.SETTINGS)
}

/** The pill's five slots: Today | Apps | New task | Log | Settings. New task is an action, not a page. */
private const val NEW_TASK_SLOT = 2
private val slotLabels = listOf("Today", "Apps", "New task", "Log", "Settings")
private val slotIcons = listOf(NavIcon.TODAY, NavIcon.APPS, NavIcon.NEW_TASK, NavIcon.LOG, NavIcon.SETTINGS)
private fun slotOf(d: Dest) = if (d.ordinal >= NEW_TASK_SLOT) d.ordinal + 1 else d.ordinal
private fun destOfSlot(slot: Int): Dest? = when {
    slot == NEW_TASK_SLOT -> null
    slot > NEW_TASK_SLOT -> Dest.entries.getOrNull(slot - 1)
    else -> Dest.entries.getOrNull(slot)
}

@Composable
private fun App(resume: Int, startOnSettings: Boolean = false) {
    var tab by rememberSaveable { mutableIntStateOf(if (startOnSettings) Dest.SETTINGS.ordinal else 0) }
    var page by rememberSaveable { mutableStateOf(DockLab.openPage) }
    var navHeightPx by remember { mutableIntStateOf(0) }
    // Content scrolls under the floating nav. The measured nav height (system bar included) plus a
    // clear gap lets the last buttons scroll fully above the dock in any orientation or font size.
    val bottomPad = with(LocalDensity.current) { navHeightPx.toDp() } + 28.dp
    var dragSwitch by remember { mutableStateOf(false) }
    val dest = Dest.entries[tab.coerceIn(0, Dest.entries.size - 1)]
    val open: (Page) -> Unit = { page = it }
    val openSetup = { page = Page.SETUP }
    BackHandler(enabled = page != null) { page = null }
    // The date shown on Today (epoch day); null = follow the current app day, so it rolls over at 5 am.
    var todayView by rememberSaveable { mutableStateOf<Long?>(null) }
    // The quick-add sheet (New task in the pill, or Add task on Today): the day it adds to, or null = closed.
    var addDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val openAdd: (LocalDate) -> Unit = { addDay = it.toEpochDay() }

    val backdrop = if (rememberGlassSupported() || SpaceQa.forceGlass) rememberBackdrop() else null
    val reduce = rememberReducedMotion()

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
    // How the next tab change animates: direction of travel and style, fixed when it happens.
    val motionMemo = remember { TabMotionMemo(dest, page) }
    val tabMotion = motionMemo.update(dest, page, reduce, dragSwitch)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Space Glass: the wallpaper is drawn on the content side; the dock still samples the
            // backdrop it always had (see spaceBackdrop). Test scenes (DockLab) keep the earlier chain.
            val pageBackdrop = if (DockLab.scene == null) {
                Modifier.spaceBackdrop(backdrop)
            } else {
                Modifier
                    .then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)
                    .background(DockBaseColor)
                    .then(DockLab.sceneModifier())
            }
            // Today uses a second column once the space inside the gutters reaches 840 dp.
            // Keep the title and all tab content on the same edges at both widths.
            val tabWidth = if (maxWidth >= 872.dp) 1120.dp else 640.dp
            Column(
                Modifier
                    .fillMaxSize()
                    .then(pageBackdrop)
                    .statusBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ScreenHeader(
                    title = page?.title ?: dest.label,
                    onBack = if (page != null) ({ page = null }) else null,
                    modifier = Modifier.widthIn(max = tabWidth + 32.dp),
                    showAppName = dest != Dest.TODAY && dest != Dest.APPS,
                    trailing = if (dest == Dest.TODAY && page == null) ({ PartnerChip(open) }) else null,
                )
                // The four tabs stay composed once built (the ones not opened yet are built shortly after
                // launch), so switching, also while dragging along the dock, only changes which one is
                // drawn instead of building a whole page inside one frame. Sub-pages slide in above them.
                Box(Modifier.padding(horizontal = 16.dp).widthIn(max = tabWidth).fillMaxSize()) {
                    for (d in Dest.entries) {
                        if (d != dest && d !in built) continue
                        key(d) {
                            TabLayer(shown = page == null && d == dest, motion = tabMotion) {
                                when (d) {
                                    Dest.TODAY -> TodayScreen(
                                        resume, bottomPad, openSetup, open,
                                        viewDay = todayView?.let { LocalDate.ofEpochDay(it) },
                                        onViewDay = { todayView = it?.toEpochDay() },
                                        onAddTask = openAdd,
                                    )
                                    Dest.APPS -> AppsTab(resume, bottomPad, open)
                                    Dest.LOG -> LogTab(resume, bottomPad)
                                    Dest.SETTINGS -> SettingsTab(resume, bottomPad, openSetup, open)
                                }
                            }
                        }
                    }
                    AnimatedContent(
                        targetState = page,
                        transitionSpec = {
                            if (reduce) {
                                fadeIn(tween(90)) togetherWith fadeOut(tween(90))
                            } else {
                                val dir = if (targetState != null) 1 else -1
                                (fadeIn(tween(190, delayMillis = 40)) + slideInHorizontally(tween(260)) { it / 14 * dir }) togetherWith
                                    (fadeOut(tween(130)) + slideOutHorizontally(tween(260)) { -it / 14 * dir })
                            }.using(SizeTransform(clip = false))
                        },
                        label = "page",
                        modifier = Modifier.fillMaxSize(),
                    ) { p ->
                        if (p != null) when (p) {
                            Page.SETUP -> SetupTab(resume, bottomPad)
                            Page.PARTNER -> PartnerPage(bottomPad, open)
                            Page.ME -> MePage(bottomPad)
                            Page.LINK -> LinkPage(bottomPad)
                            Page.PENALTIES -> PenaltiesPage(bottomPad)
                            Page.WORKOUT -> WorkoutPage(bottomPad, open)
                            Page.STUDY -> StudyPage(bottomPad)
                            Page.FITNESS -> FitnessPage(bottomPad)
                            Page.PRIVACY -> PrivacyPage(bottomPad)
                            Page.ACCOUNT -> AccountPage(bottomPad)
                            Page.LOCK_PREVIEW -> LockPreviewPage(bottomPad)
                            Page.GAMES -> GamesPage(bottomPad)
                            Page.ALWAYS_OPEN -> AlwaysOpenPage(bottomPad)
                        }
                    }
                }
            }
            val onDockSelect: (Int, Boolean) -> Unit = { slot, dragging ->
                destOfSlot(slot)?.let { d ->
                    dragSwitch = dragging
                    tab = d.ordinal
                    page = null
                }
            }
            // New task: opens the quick-add sheet over the tab the touch started on (a held drag may have
            // passed other tabs on the way). It adds to the date shown on Today, or to the current app day.
            val onNewTask: (Int) -> Unit = { origin ->
                val back = destOfSlot(origin)
                if (back != null && back != dest) { dragSwitch = true; tab = back.ordinal }
                val on = back ?: dest
                val day = if (on == Dest.TODAY && page == null) todayView?.let { LocalDate.ofEpochDay(it) } else null
                openAdd(day ?: PrivateTasks.appDay())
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
                    labels = slotLabels,
                    icons = slotIcons,
                    // While the sheet is open the lens rests on New task, then returns to the tab.
                    selected = if (addDay != null) NEW_TASK_SLOT else slotOf(dest),
                    onSelect = onDockSelect,
                    modifier = dockModifier,
                    actionIndex = NEW_TASK_SLOT,
                    onAction = onNewTask,
                )
            } else {
                // Test builds only (--es look smoky|test3): the earlier docks, for side-by-side comparison.
                FlowDock(
                    look = legacyLook,
                    backdrop = backdrop,
                    labels = Dest.entries.map { it.label },
                    icons = Dest.entries.map { it.icon },
                    selected = dest.ordinal,
                    onSelect = { i, dragging -> onDockSelect(slotOf(Dest.entries[i]), dragging) },
                    modifier = dockModifier,
                )
            }
        }
    }
    addDay?.let { d ->
        val c = LocalContext.current
        TaskSheet(taskId = null, defaultDay = LocalDate.ofEpochDay(d)) { msg ->
            addDay = null
            if (msg != null) Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

/** How a tab enters or leaves: [dir] is the direction of travel along the dock. */
private data class TabMotion(val dir: Int, val style: Style) {
    enum class Style { NORMAL, DRAG, REDUCED }
}

/** Remembers the previous tab and page (plain fields, not state) to describe each change once. */
private class TabMotionMemo(private var dest: Dest, private var page: Page?) {
    private var motion = TabMotion(1, TabMotion.Style.NORMAL)
    fun update(newDest: Dest, newPage: Page?, reduce: Boolean, dragging: Boolean): TabMotion {
        if (newDest != dest || newPage != page) {
            val dir = when {
                newPage != page -> if (newPage != null) 1 else -1
                else -> (newDest.ordinal - dest.ordinal).sign.let { if (it == 0) 1 else it }
            }
            val style = when {
                reduce -> TabMotion.Style.REDUCED
                dragging && newPage == null && page == null -> TabMotion.Style.DRAG
                else -> TabMotion.Style.NORMAL
            }
            motion = TabMotion(dir, style)
            dest = newDest
            page = newPage
        }
        return motion
    }
}

/**
 * One kept-alive tab. While hidden it stays composed and measured but is not placed, so it is not
 * drawn, cannot be touched and is not in the accessibility tree. Fades and slides run in the draw
 * phase only, so showing or hiding a tab never recomposes its content.
 */
@Composable
private fun TabLayer(shown: Boolean, motion: TabMotion, content: @Composable () -> Unit) {
    val alpha = remember { Animatable(if (shown) 1f else 0f) }
    val shift = remember { Animatable(0f) } // fraction of the width
    val currentMotion by rememberUpdatedState(motion)
    val shownState = remember { mutableStateOf(shown) }
    SideEffect { shownState.value = shown }
    LaunchedEffect(shown) {
        val m = currentMotion
        coroutineScope {
            if (shown) when (m.style) {
                TabMotion.Style.DRAG -> { shift.snapTo(0f); alpha.animateTo(1f, tween(110)) }
                TabMotion.Style.REDUCED -> { shift.snapTo(0f); alpha.animateTo(1f, tween(90)) }
                TabMotion.Style.NORMAL -> {
                    if (alpha.value == 0f) shift.snapTo(m.dir / 14f)
                    launch { alpha.animateTo(1f, tween(190, delayMillis = 40)) }
                    shift.animateTo(0f, tween(260))
                }
            } else when (m.style) {
                // Held drag: the old tab stays opaque under the incoming one until that is fully in, so
                // only one tab is ever blended (cheap on slow GPUs) and the page never blanks.
                TabMotion.Style.DRAG -> { delay(110); alpha.snapTo(0f) }
                TabMotion.Style.REDUCED -> alpha.animateTo(0f, tween(90))
                TabMotion.Style.NORMAL -> {
                    launch { alpha.animateTo(0f, tween(130)) }
                    shift.animateTo(-m.dir / 14f, tween(260))
                }
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(if (shown) 1f else 0f)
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
            )
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    if (shown || alpha.value > 0f) placeable.placeWithLayer(0, 0) {
                        this.alpha = alpha.value
                        // Fade each drawing directly instead of through an offscreen copy of the whole page.
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        translationX = shift.value * size.width
                    }
                }
            },
    ) {
        CompositionLocalProvider(LocalTabShown provides shownState) { content() }
    }
}

@Composable
private fun ScreenHeader(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    showAppName: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = if (onBack != null) 4.dp else 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                FrostArrow(FrostArrowDir.BACK, size = 20.dp)
                Spacer(Modifier.width(4.dp))
                Text("Back", style = MaterialTheme.typography.labelLarge.copy(shadow = SpaceTextShadow), color = TextMain)
            }
            Spacer(Modifier.width(4.dp))
        }
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium.copy(shadow = SpaceTextShadow),
            fontWeight = FontWeight.Bold,
            color = TextMain,
        )
        if (onBack == null && trailing != null) {
            trailing()
        } else if (onBack == null && showAppName) {
            Text(
                Discreet.appName(LocalContext.current),
                style = MaterialTheme.typography.labelLarge.copy(shadow = SpaceTextShadow),
                color = Color(0xFFD3DEEB),
            )
        }
    }
}

// ============================== Today ==============================

@Composable
private fun TodayTab(resume: Int, bottom: Dp, onOpenSetup: () -> Unit, open: (Page) -> Unit) {
    val c = LocalContext.current
    rememberTicker()
    resume.hashCode()
    val now = Night.now()
    val nowMs = Clock.ms()
    val night = Night.isNight(c)
    val testUntil = Store.testNightUntil(c)
    val testOn = nowMs < testUntil
    val tonight = Night.morningOf(now)
    val week = Night.rampWeek(c, tonight) + 1
    val rampLen = Store.cutoffRamp(c).size
    val nextAlarm = Scheduler.nextWake(c, now)
    val nextLeave = Scheduler.nextLeave(c, now)
    val wake = Night.wakeStatus(c)
    val pass = Night.passInfo(c)
    val passOn = Night.passActive(c)
    val guardOn = guardEnabled(c)
    // Setup state only changes in system settings, so read it once per resume rather than on every
    // one-second tick (it is several system calls; on slow phones that stalls dragging along the dock).
    val pending = remember(resume) { setupChecks(c) }.filter { !it.done && !(it.optional && it.id == SetupId.CALLS) }

    // During a real night: the cutoff that started it. Otherwise: the next cutoff.
    val cutoffAt: LocalDateTime? =
        if (night && !testOn) Night.nightStart(c, tonight) else Scheduler.nextNightStart(c, now)
    val cutoffText = cutoffAt?.let { Night.fmtTime(Night.millis(it)) } ?: Night.fmtMin(Night.cutoffMin(c, tonight))

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (pending.isNotEmpty()) SetupShortcut(pending, guardOn, onOpenSetup)

        // ---- hero: the cutoff, big ----
        val sos = Rules.sosActive(c)
        val extra = Rules.extraActive(c)
        val (stateText, stateDot) = when {
            testOn -> "Test night lock" to Accent
            night && sos -> "Night · emergency unlock" to Bad
            night && extra -> "Night · extra time" to Good
            night -> "Night · locked" to Accent
            else -> "Day · everything open" to Good
        }
        val line1 = when {
            testOn -> "Test lock ends in ${Night.fmtWait(testUntil - nowMs)}."
            night && (sos || Rules.unlockActive(c)) -> "Locked apps are open until this ends."
            night -> "Locked apps stay closed" +
                (if (Grayscale.canControl(c)) " and the screen is black & white" else "") +
                " until your morning check."
            cutoffAt != null -> "Locks in ${fmtIn(Night.millis(cutoffAt) - nowMs)}."
            else -> "Everything is open."
        }
        val line2 = if (night && !testOn) {
            "Skip the check and it unlocks by itself at ${Night.fmtTime(Night.millis(Night.autoEnd(c, tonight)))}."
        } else null
        // The next thing on the day's routine, and how long until it.
        val nextUp = listOfNotNull(
            cutoffAt?.takeIf { !night }?.let { "Night cutoff" to it },
            nextAlarm?.let { "Wake-up alarm" to it },
            nextLeave?.let { "Leave for college" to it },
        ).filter { it.second.isAfter(now) }.minByOrNull { it.second }
        val plan = "Bedtime plan · week ${week.coerceAtMost(rampLen)}" +
            if (week >= rampLen) " (final cutoff)" else " of $rampLen"

        Box(Modifier.fillMaxWidth()) {
            AmberGlow(Modifier.matchParentSize(), if (night) 0.22f else 0.34f)
            FrostSurface(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(22.dp).semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusPill(stateText, stateDot)
                    if (nextUp != null) {
                        Text(
                            "Next: ${nextUp.first} at ${Night.fmtTime(Night.millis(nextUp.second))} · in ${fmtIn(Night.millis(nextUp.second) - nowMs)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Tonight's cutoff", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                    Text(
                        bigTime(cutoffText),
                        style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = TextMain,
                    )
                    Text(line1, style = MaterialTheme.typography.bodyLarge, color = TextMain)
                    if (line2 != null) {
                        Text(line2, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                    if (sos) {
                        Text(
                            "Emergency unlock: ${Night.fmtWait(Rules.sosUntil(c) - nowMs)} left" +
                                if (Rules.requests(c).lastOrNull { it.kind == RKind.UNLOCK }?.status == RStatus.PENDING) " · your partner judges it later" else "",
                            style = MaterialTheme.typography.bodyLarge, color = Bad, fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (extra) {
                        Text(
                            "Extra time from ${Roles.PARTNER_MID}: ${Night.fmtWait(Rules.extraUntil(c) - nowMs)} left",
                            style = MaterialTheme.typography.bodyLarge, color = Good, fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (night && passOn) {
                        Text(
                            "Quick pass running: ${Night.fmtWait(Store.passUntil(c) - nowMs)} left",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Accent,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(plan, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
            }
        }

        TodayStage2(open)

        // ---- morning ----
        GroupCard("Morning") {
            InfoRow(
                "Next wake-up",
                nextAlarm?.let { friendlyDayTime(it, now) } ?: "None set",
                note = if (nextAlarm == null) "Choose alarm days in Settings." else null,
            )
            InsetDivider()
            InfoRow("Leave-now reminder", nextLeave?.let { friendlyDayTime(it, now) } ?: "None set")
            // "No alarm today" / "hasn't rung yet" would only repeat (or contradict) the rows above.
            val wakeLine = when (wake) {
                Night.Wake.NOT_TODAY, Night.Wake.UPCOMING -> null
                Night.Wake.WAITING -> "Running: walk ${Night.STEPS_NEEDED} steps now" to Accent
                Night.Wake.ON_TIME -> "✅ Up on time" to Good
                Night.Wake.LATE -> "⚠️ Done, but late" to Accent
                Night.Wake.MISSED -> "❌ Missed" to Bad
            }
            if (wakeLine != null) {
                InsetDivider()
                InfoRow("Today's wake check", wakeLine.first, wakeLine.second)
            }
            if (Night.canDoWakeCheck(c) && (night || wake == Night.Wake.WAITING || wake == Night.Wake.MISSED)) {
                Button(
                    onClick = { c.startActivity(Intent(c, WakeCheckActivity::class.java)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp)
                        .heightIn(min = 48.dp),
                ) { Text("Do my wake check (${Night.STEPS_NEEDED} steps)") }
            }
        }

        // ---- quick passes ----
        val lastNight = !night && now.hour < 12
        val (passLine, passColor) = when {
            passOn -> "Pass running · ${Night.fmtWait(pass.waitMs)} left" to Accent
            pass.used >= Night.MAX_PASSES -> "None left ${if (lastNight) "last night" else "tonight"}" to TextSecondary
            pass.waitMs > 0 -> "Cooling down · next pass in ${Night.fmtWait(pass.waitMs)}" to TextSecondary
            night -> "Ready · open a Quick Peek app and tap Quick pass" to TextMain
            else -> "Ready for tonight · ${Night.PASS_MS / 60_000} min each, " +
                "${Night.COOLDOWN_MS / 60_000} min apart" to TextSecondary
        }
        GroupCard(if (lastNight) "Last night" else "Tonight") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("Quick passes", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${pass.used} of ${Night.MAX_PASSES} used",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    PassMeter(pass.used, Night.MAX_PASSES)
                }
                Text(passLine, style = MaterialTheme.typography.bodyMedium, color = passColor)
            }
            InsetDivider()
            InfoRow("Times a locked app was blocked", "${Store.blocks(c, tonight)}")
        }
    }
}

@Composable
private fun SetupShortcut(pending: List<SetupCheck>, guardOn: Boolean, onOpen: () -> Unit) {
    val tint = if (!guardOn) Bad else Accent
    val shape = RoundedCornerShape(24.dp)
    val title = when {
        !guardOn -> "⚠️ Lock guard is OFF, so apps won't lock."
        pending.all { it.optional } -> "Optional setup left"
        else -> "Setup needs attention"
    }
    val names = pending.joinToString(", ") { it.short + if (it.optional) " (optional)" else "" }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tint.copy(alpha = 0.14f))
            .border(1.dp, tint.copy(alpha = 0.45f), shape)
            .clickable(onClickLabel = "Open Setup", role = Role.Button, onClick = onOpen)
            .heightIn(min = 56.dp)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
        Text(
            "${pending.size} step${if (pending.size == 1) "" else "s"} left: $names",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
        )
        Text("Open Setup ›", style = MaterialTheme.typography.labelLarge, color = tint, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PassMeter(used: Int, max: Int) {
    Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(max) { i ->
            Box(
                Modifier
                    .size(width = 14.dp, height = 6.dp)
                    .clip(CircleShape)
                    .background(if (i < used) Accent else Hairline)
            )
        }
    }
}

/** "11:00 pm" with a smaller "pm", so the time itself is the display. */
private fun bigTime(t: String): AnnotatedString = buildAnnotatedString {
    val i = t.lastIndexOf(' ')
    if (i < 0) {
        append(t)
    } else {
        append(t.substring(0, i))
        withStyle(SpanStyle(fontSize = 0.42.em, fontWeight = FontWeight.Medium)) { append(" " + t.substring(i + 1)) }
    }
}

private fun friendlyDayTime(t: LocalDateTime, now: LocalDateTime): String {
    val time = Night.fmtTime(Night.millis(t))
    return when (t.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()) {
        0L -> "Today, $time"
        1L -> "Tomorrow, $time"
        else -> Night.fmtDayTime(t)
    }
}

private fun fmtIn(ms: Long): String {
    val mins = ((ms + 59_999) / 60_000).coerceAtLeast(0)
    val h = mins / 60
    val m = mins % 60
    return when {
        h == 0L -> "$m min"
        m == 0L -> "$h h"
        else -> "$h h $m min"
    }
}

// ============================== Apps ==============================

/** A launchable app. [isProtected]: on the never-locked list (calls, messages, maps, payments…), so it has no rule. */
private data class AppRow(val pkg: String, val label: String, val game: Boolean, val isProtected: Boolean)

/** Bumped whenever an app rule or "Lock all games" changes here, so the Apps tab and its lists re-read [Store]. */
private val appRulesVersion = mutableIntStateOf(0)

/** The last app list loaded, so the games and always-open lists open without a blank moment. */
private var appListCache: List<AppRow>? = null

private fun ruleLabel(m: LockMode) = when (m) {
    LockMode.OFF -> "Always open"
    LockMode.SOFT -> "Quick Peek allowed"
    LockMode.HARD -> "Locked at night"
}

private fun ruleHelp(m: LockMode, gameRule: Boolean) = when (m) {
    LockMode.OFF -> if (gameRule) "Locked at night: “Lock all games” is on." else "Never locked."
    LockMode.SOFT -> "Locked at night. A ${Night.PASS_MS / 60_000}-min quick pass opens it."
    LockMode.HARD -> "Closed all night. Quick passes don't open it."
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
    Locks.chosenMode(c, app.pkg) != LockMode.OFF -> if (lockGames) "Game · own rule, overrides “Lock all games”" else "Game · own rule"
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

/** One app in a list: the rule selector for an editable app, a fixed "Protected" badge otherwise. */
@Composable
private fun AppListItem(app: AppRow, subtitle: String?, onEdit: () -> Unit) {
    val c = LocalContext.current
    if (app.isProtected) {
        AppRuleRow(app.label, "Protected · never locked", onClick = null) {
            FrostBadge("Protected", FrostTone.NEUTRAL, glyph = Glyph.SHIELD_OK)
        }
    } else {
        AppRuleRow(app.label, subtitle, Locks.modeOf(c, app.pkg), onEdit)
    }
}

@Composable
private fun AppsNote(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
}

@Composable
private fun AppsTab(resume: Int, bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    val apps = rememberInstalledApps()
    val v = appRulesVersion.intValue
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<AppRow?>(null) }
    val lockGames = remember(v, resume) { Store.lockGames(c) }
    val editable = remember(apps) { apps.orEmpty().filter { !it.isProtected } }
    // Only apps with a rule of their own: games covered just by the games switch are not listed here.
    val withRule = remember(editable, v, resume) { editable.filter { Locks.chosenMode(c, it.pkg) != LockMode.OFF } }
    val games = remember(editable) { editable.filter { it.game } }
    val gamesLocked = remember(games, v, resume) { games.count { Locks.modeOf(c, it.pkg) != LockMode.OFF } }
    val openCount = remember(editable, v, resume) { editable.count { Locks.modeOf(c, it.pkg) == LockMode.OFF } }
    val q = query.trim()
    val results = remember(apps, q) {
        if (q.isEmpty()) emptyList()
        else apps.orEmpty().filter { it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true) }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = bottom)) {
        item {
            FrostSearchField(query, { query = it }, "Search all apps", Modifier.padding(bottom = 16.dp))
        }
        if (q.isNotEmpty()) {
            when {
                apps == null -> item { AppsNote("Loading apps…") }
                results.isEmpty() -> item { AppsNote("No apps match “$q”.") }
            }
            itemsIndexed(results, key = { _, a -> a.pkg }) { i, app ->
                TabGlassSegment(i, results.size) {
                    AppListItem(app, appKind(c, app, lockGames)) { editing = app }
                }
            }
        } else {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    TideGroup("App rules") {
                        when {
                            apps == null || withRule.isEmpty() -> Text(
                                if (apps == null) "Loading apps…" else "No app has its own rule yet. Search for an app to set one.",
                                Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                            )
                            else -> withRule.forEachIndexed { i, app ->
                                if (i > 0) TideDivider()
                                key(app.pkg) {
                                    AppRuleRow(app.label, appKind(c, app, lockGames), Locks.modeOf(c, app.pkg)) { editing = app }
                                }
                            }
                        }
                    }
                    TideGroup(null) {
                        SwitchRow(
                            "Lock all games",
                            "Games lock at night unless a game has its own rule.",
                            lockGames,
                        ) {
                            Store.setLockGames(c, it)
                            appRulesVersion.intValue++
                        }
                        TideDivider()
                        ListRow(
                            "View games",
                            subtitle = when {
                                apps == null -> null
                                games.isEmpty() -> "No games installed"
                                else -> "${games.size} game${if (games.size == 1) "" else "s"} · $gamesLocked locked at night"
                            },
                            onClick = { open(Page.GAMES) },
                            onClickLabel = "Open games list",
                        ) { TideChevron() }
                    }
                    TideGroup(null) {
                        ListRow(
                            "Always open",
                            subtitle = "Apps with no night rule",
                            onClick = { open(Page.ALWAYS_OPEN) },
                            onClickLabel = "Open always-open apps",
                        ) {
                            if (apps != null) {
                                Text("$openCount", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                            }
                            TideChevron()
                        }
                    }
                }
            }
        }
    }

    AppRuleEditor(editing) { editing = null }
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
                if (lockGames) "“Lock all games” is on: games without their own rule lock at night. Tap a game to give it its own rule."
                else "“Lock all games” is off: only games with their own rule lock. Tap a game to give it its own rule."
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
                own && lockGames -> "Own rule · overrides “Lock all games”"
                own -> "Own rule"
                lockGames -> "From “Lock all games”"
                else -> "No rule · “Lock all games” is off"
            }
            TabGlassSegment(i, games.size) {
                AppRuleRow(app.label, source, Locks.modeOf(c, app.pkg)) { editing = app }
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
        item {
            AppsNote("These apps stay open at night. Tap one to give it a rule.")
            Spacer(Modifier.height(16.dp))
        }
        when {
            apps == null -> item { AppsNote("Loading apps…") }
            shown.isEmpty() -> item { AppsNote("Every app has a night rule.") }
        }
        itemsIndexed(shown, key = { _, a -> a.pkg }) { i, app ->
            TabGlassSegment(i, shown.size) {
                AppRuleRow(app.label, appKind(c, app, lockGames), Locks.modeOf(c, app.pkg)) { editing = app }
            }
        }
        if (protectedCount > 0) {
            item {
                Spacer(Modifier.height(16.dp))
                AppsNote(
                    "Plus $protectedCount protected app${if (protectedCount == 1) "" else "s"} (calls, messages, maps, " +
                        "payments and other essentials) that are never locked. Search to find them."
                )
            }
        }
    }

    AppRuleEditor(editing) { editing = null }
}

@Composable
private fun AppRuleRow(label: String, subtitle: String?, mode: LockMode, onClick: () -> Unit) =
    AppRuleRow(label, subtitle, onClick) { RulePill(mode) }

/** An app row: name and note on the left, [badge] on the right. Tappable when [onClick] is set. */
@Composable
private fun AppRuleRow(label: String, subtitle: String?, onClick: (() -> Unit)?, badge: @Composable () -> Unit) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    val m = Modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp)
        .then(
            if (onClick != null) Modifier.clickable(onClickLabel = "Change night rule", role = Role.Button, onClick = onClick)
            else Modifier.semantics(mergeDescendants = true) {}
        )
        .padding(horizontal = 20.dp, vertical = 10.dp)
    val text: @Composable () -> Unit = {
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = TextMain)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
    }
    if (stacked) {
        Column(m, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            text()
            badge()
        }
    } else {
        Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) { text() }
            badge()
        }
    }
}

/** App lock badge: a frosted lock for "Locked at night", an hourglass for Quick Peek, slate when always open. */
@Composable
private fun RulePill(mode: LockMode) {
    when (mode) {
        LockMode.HARD -> FrostBadge(ruleLabel(mode), FrostTone.ICE, glyph = Glyph.LOCK, trailing = "▾")
        LockMode.SOFT -> FrostBadge(ruleLabel(mode), FrostTone.ICE, glyph = Glyph.HOURGLASS, trailing = "▾")
        LockMode.OFF -> FrostBadge(ruleLabel(mode), FrostTone.NEUTRAL, glyph = Glyph.UNLOCK, trailing = "▾")
    }
}

@Composable
private fun RuleDialog(
    label: String,
    chosen: LockMode,
    gameRule: Boolean,
    onPick: (LockMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text(label) },
        containerColor = CardHigh,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("At night, this app is…", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                Spacer(Modifier.height(8.dp))
                Column(Modifier.selectableGroup()) {
                    LockMode.entries.forEach { m ->
                        val sel = chosen == m
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (sel) AccentContainer.copy(alpha = 0.6f) else Color.Transparent)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsTab(resume: Int, bottom: Dp, onOpenSetup: () -> Unit, open: (Page) -> Unit) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    resume.hashCode()
    Account.version.intValue // sign in, sign out and restore refresh this tab
    val changed = {
        v++
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
    }
    val checks = remember(resume, v) { setupChecks(c) }
    val left = checks.count { !it.done && !it.optional }
    val grayPending = checks.any { it.optional && !it.done }
    val setupStatus = when {
        left > 0 -> "$left required step${if (left == 1) "" else "s"} left"
        grayPending -> "Required steps done · black & white is optional"
        else -> "All done"
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TideGroup(null) {
            ListRow(
                "Setup",
                subtitle = setupStatus,
                subtitleColor = if (left > 0) Accent else TextSecondary,
                onClick = onOpenSetup,
                onClickLabel = "Open Setup",
            ) { TideChevron() }
        }

        AppUpdatesCard()

        TideGroup("Account") {
            ListRow(
                "Account & backup",
                subtitle = Account.user(c)?.let { u ->
                    "Signed in as $u · " + if (Account.lastBackupAt(c) > 0) "backed up ${Account.fmtWhen(Account.lastBackupAt(c))}" else "not backed up yet"
                } ?: "Sign in to back up, or restore on a new phone",
                onClick = { open(Page.ACCOUNT) },
                onClickLabel = "Open account and backup",
            ) { SettingsChevron() }
        }

        TideGroup("Partner") {
            ListRow(
                "Partner link",
                subtitle = if (Link.paired(c)) "Linked with ${Roles.PARTNER_MID}" else "Not linked",
                onClick = { open(Page.LINK) },
                onClickLabel = "Open partner link",
            ) { SettingsChevron() }
            TideDivider()
            ListRow(
                "My penalty list",
                subtitle = Penalties.options(c).size.let { n -> "$n ${if (n == 1) "penalty" else "penalties"} your partner can pick from" },
                onClick = { open(Page.PENALTIES) },
                onClickLabel = "Open penalty list",
            ) { SettingsChevron() }
            TideDivider()
            ListRow("Privacy and discreet mode", subtitle = if (Discreet.on(c)) "On: shows as Daily Planner" else "Off", onClick = { open(Page.PRIVACY) }) { SettingsChevron() }
        }

        if (BuildConfig.TEST_HOOKS) TideGroup("Test build") {
            ListRow("Lock screen preview", subtitle = "What a locked Quick Peek app shows", onClick = { open(Page.LOCK_PREVIEW) }) { SettingsChevron() }
        }

        TideGroup("Goals") {
            ListRow("Workout plan", subtitle = if (Workout.plan(c).all) "All of these every day" else "Any one a day", onClick = { open(Page.WORKOUT) }) { SettingsChevron() }
            TideDivider()
            ListRow("Study", subtitle = "${Study.goalMin(c)} min a day on alarm days", onClick = { open(Page.STUDY) }) { SettingsChevron() }
            TideDivider()
            ListRow("Monthly fitness test", onClick = { open(Page.FITNESS) }) { SettingsChevron() }
        }

        CollegeSettings(changed)

        TideGroup("Morning") {
            TimeRow("Alarm", Store.wakeMin(c)) { Store.setWakeMin(c, it); changed() }
            TideDivider()
            TimeRow("Leave-now reminder", Store.leaveMin(c)) { Store.setLeaveMin(c, it); changed() }
            TideDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text("Alarm days", style = MaterialTheme.typography.bodyLarge)
                val days = Store.alarmDays(c)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DayOfWeek.entries.forEach { d ->
                        val on = d.value in days
                        Box(
                            Modifier
                                .padding(vertical = 4.dp)
                                .heightIn(min = 48.dp)
                                .frostFace(CircleShape, if (on) FrostTone.MINT_SOFT else FrostTone.ICE)
                                .clip(CircleShape)
                                .toggleable(value = on, role = Role.Checkbox) {
                                    Store.setAlarmDays(c, if (on) days - d.value else days + d.value)
                                    changed()
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                (if (on) "✓ " else "") + d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (on) FrostTone.MINT_SOFT.ink else TextMain,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            TideDivider()
            TimeRow("No-alarm days: lock ends at", Store.noAlarmUnlockMin(c)) {
                Store.setNoAlarmUnlockMin(c, it); changed()
            }
        }

        TideGroup("Bedtime plan") {
            Text(
                "The cutoff moves earlier each week, then stays at the last one.",
                Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 2.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
            val ramp = Store.cutoffRamp(c)
            ramp.forEachIndexed { i, m ->
                if (i > 0) TideDivider()
                TimeRow("Week ${i + 1}" + if (i == ramp.size - 1) "+" else "", m) { new ->
                    Store.setCutoffRamp(c, ramp.toMutableList().also { it[i] = new }); changed()
                }
            }
            TideDivider()
            ListRow("Week 1 started", subtitle = "${Store.rampStart(c)}")
            TideButton(
                "Restart plan from today",
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                style = TideButtonStyle.SECONDARY,
            ) { Store.setRampStart(c, Clock.today()); changed() }
        }

        TideGroup("Blocked websites") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SitesField("Hard (never at night)", Store.hardSitesText(c)) { Store.setHardSites(c, it) }
                SitesField("Soft (open in a quick pass)", Store.softSitesText(c)) { Store.setSoftSites(c, it) }
            }
        }

        TideGroup("Test it") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TideButton("Test alarm in 10 seconds", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) {
                    Scheduler.testAlarmIn(c, 10_000)
                    Toast.makeText(c, "Alarm in 10 seconds. Lock your phone.", Toast.LENGTH_LONG).show()
                }
                TideButton("Test night lock for 3 minutes", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) {
                    Store.setTestNightUntil(c, Clock.ms() + 3 * 60_000)
                    Enforcer.apply(c)
                    changed()
                    Toast.makeText(c, "Night lock on for 3 minutes. Try opening Instagram.", Toast.LENGTH_LONG).show()
                }
                TideButton("Stop test", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) {
                    Store.setTestNightUntil(c, 0)
                    Enforcer.apply(c)
                    changed()
                }
            }
        }
    }
}

@Composable
private fun SettingsChevron() = TideChevron()

/** Settings › App updates: from the de-doom server, same signing key only, installed through Android's own installer. */
@Composable
private fun AppUpdatesCard() {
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
        UpdateUi.Idle -> "Checks for updates every time the app opens."
        UpdateUi.Checking -> "Checking…"
        is UpdateUi.UpToDate -> "Up to date · checked ${ago(state.at)}"
        is UpdateUi.Available -> "Version ${state.offer.versionName} is ready (${mb(state.offer.size)})"
        is UpdateUi.Downloading -> "Downloading ${mb(state.done)} of ${mb(state.offer.size)}…"
        is UpdateUi.Installing -> "Confirm on Android's install screen to finish. Closed it? Tap install again."
        is UpdateUi.Failed -> state.message
    }
    TideGroup("App updates") {
        ListRow("Installed version", subtitle = Updater.installedName(c))
        TideDivider()
        ListRow(
            "Status",
            subtitle = status,
            subtitleColor = if (state is UpdateUi.Available || state is UpdateUi.Failed) Accent else TextSecondary,
        )
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (offer != null) {
                TideButton("Download and install ${offer.versionName}", Modifier.fillMaxWidth()) { Updater.install(c, offer) }
            }
            TideButton(
                "Check for updates",
                Modifier.fillMaxWidth(),
                style = TideButtonStyle.SECONDARY,
                enabled = state !is UpdateUi.Checking && state !is UpdateUi.Downloading,
            ) { Updater.checkNow(c)?.let { Toast.makeText(c, it, Toast.LENGTH_SHORT).show() } }
            Text(
                "Updates come from your de-doom server. Each one is verified, " +
                    "and Android asks before installing. Your data stays.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
        }
    }
}

private fun mb(bytes: Long) = "%.1f MB".format(Locale.ENGLISH, bytes / 1_048_576.0)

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
private fun TimeRow(label: String, minutes: Int, onPick: (Int) -> Unit) {
    val c = LocalContext.current
    ListRow(
        label,
        onClick = {
            TimePickerDialog(c, { _, h, m -> onPick(h * 60 + m) }, minutes / 60, minutes % 60, false).show()
        },
        onClickLabel = "Change time",
    ) {
        Text(
            Night.fmtMin(minutes),
            Modifier
                .frostFace(CircleShape, FrostTone.ICE)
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
                SetupId.GRAY, "Black & white (one time, over USB)", "Black & white",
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
            else "${todo.size} of ${required.size} required steps left. Do these once.",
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
                Text(
                    if (showDone) "Hide" else "Show",
                    style = MaterialTheme.typography.labelLarge,
                    color = Accent,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(6.dp))
                FrostArrow(if (showDone) FrostArrowDir.UP else FrostArrowDir.DOWN, size = 16.dp)
            }
            if (showDone) done.forEach { SetupStepCard(it, launch, changed) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupStepCard(check: SetupCheck, askPerm: (String) -> Unit, onChanged: () -> Unit) {
    val c = LocalContext.current
    val pkgUri = Uri.parse("package:${c.packageName}")
    val (body, actions) = setupContent(c, check.id, pkgUri, askPerm)
    val (tag, tagColor) = when {
        check.skipped -> "Skipped" to TextSecondary
        check.done -> "Done" to Good
        check.optional -> "Optional" to TextSecondary
        else -> "Needs action" to Accent
    }
    Surface(Modifier.fillMaxWidth().tideCard(RoundedCornerShape(24.dp)), shape = RoundedCornerShape(24.dp), color = Color.Transparent, contentColor = TextMain) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                FrostStepMark(check.done, skipped = check.skipped)
                Spacer(Modifier.width(14.dp))
                Box(Modifier.width(1.dp).height(32.dp).background(Color(0x40CFE6FF)))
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
            if (!check.done || check.id == SetupId.GRAY) {
                Text(body, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            if (check.id == SetupId.GRAY) GrayExtras(onChanged)
            if (!check.done) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEachIndexed { i, (label, act) ->
                        TideButton(label, style = if (i == 0 && !check.optional) TideButtonStyle.PRIMARY else TideButtonStyle.SECONDARY) { runCatching { act() } }
                    }
                }
            } else if (check.id == SetupId.GRAY && Grayscale.canControl(c) && actions.isNotEmpty()) {
                TideButton(actions.first().first, style = TideButtonStyle.SECONDARY) { runCatching { actions.first().second() } }
            }
        }
    }
}

@Composable
private fun StepMark(done: Boolean) {
    Box(
        Modifier
            .size(26.dp)
            .clip(CircleShape)
            .then(
                if (done) Modifier.background(Good)
                else Modifier.border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
            )
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (done) Text("✓", color = Charcoal, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

@Composable
private fun GrayExtras(onChanged: () -> Unit) {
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
    if (!Grayscale.canControl(c)) {
        val skipped = Store.flag(c, "skip_gray")
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = skipped, role = Role.Switch) {
                    if (it) Store.setFlag(c, "skip_gray") else Store.clearFlag(c, "skip_gray")
                    onChanged()
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Skip black & white on this phone", Modifier.weight(1f))
            FrostSwitch(skipped)
        }
    }
}

/** Body text and buttons for each step: unchanged from v0.1.2. */
private fun setupContent(
    c: Context,
    id: SetupId,
    pkgUri: Uri,
    askPerm: (String) -> Unit,
): Pair<String, List<Pair<String, () -> Unit>>> = when (id) {
    SetupId.GUARD -> "Settings → Accessibility → Installed apps → de-doom guard → On. Greyed out? " +
        "App info → ⋮ (top right) → Allow restricted settings, then retry." to listOf(
        "Open Accessibility" to { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
        "App info" to { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)) },
    )
    SetupId.NOTIFS -> "For the alarm, night mode and reminders." to listOf(
        "Allow" to {
            if (Build.VERSION.SDK_INT >= 33) askPerm(Manifest.permission.POST_NOTIFICATIONS)
            else c.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            )
        },
    )
    SetupId.ACTIVITY -> "To count your morning steps." to listOf(
        "Allow" to { askPerm(Manifest.permission.ACTIVITY_RECOGNITION) },
    )
    SetupId.OVERLAY -> "So the lock screen can appear over a locked app." to listOf(
        "Open" to { c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)) },
    )
    SetupId.FULL_SCREEN -> "So the alarm shows even when the phone is locked." to listOf(
        "Open" to {
            if (Build.VERSION.SDK_INT >= 34) {
                c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri))
            }
        },
    )
    SetupId.EXACT -> "So the alarm and cutoff happen on the minute." to listOf(
        "Open" to {
            if (Build.VERSION.SDK_INT >= 31) c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
        },
    )
    SetupId.BATTERY -> "Keeps the phone from putting de-doom to sleep. Samsung: Settings → Battery → Background usage limits → " +
        "remove de-doom from Sleeping and Deep sleeping apps. OnePlus: Settings → Apps → de-doom → Battery usage → " +
        "turn on Allow background activity and Allow auto launch." to listOf(
        "Allow" to {
            @Suppress("BatteryLife")
            c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
        },
    )
    SetupId.CALLS -> "Only for call penalties. Blocks normal calls with one number while the penalty runs. " +
        "WhatsApp is never touched. Allow both screens, then contacts." to listOf(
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
    )
    SetupId.GRAY -> "Connect to a laptop and run this command once. OnePlus / Oppo / Realme: first turn on " +
        "Developer options → Disable permission monitoring." to listOf(
        "Test 5 seconds" to {
            if (Grayscale.set(c, true)) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ Grayscale.set(c, false) }, 5000)
            } else {
                Toast.makeText(c, "Not set up yet: run the USB command first.", Toast.LENGTH_LONG).show()
            }
        },
    )
}

fun guardEnabled(c: Context): Boolean {
    val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?: return false
    val me = ComponentName(c, GuardService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

// ============================== Log ==============================

private val logDayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

@Composable
private fun LogTab(resume: Int, bottom: Dp) {
    val c = LocalContext.current
    resume.hashCode()
    rememberTicker(3000)
    val events = Store.events(c).reversed()
    if (events.isEmpty()) {
        TideGroup(null, Modifier.padding(top = 4.dp)) {
            TideRow("Nothing yet", subtitle = "Your nights, mornings and passes will show up here.")
        }
        return
    }
    val today = Clock.today()
    val byDay = events.groupBy { Night.fromMillis(it.at).toLocalDate() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = bottom)) {
        byDay.entries.forEachIndexed { dayIndex, (day, list) ->
            item(key = "day_${day.toEpochDay()}") {
                TideHeader(
                    when (day) {
                        today -> "Today"
                        today.minusDays(1) -> "Yesterday"
                        else -> day.format(logDayFmt)
                    },
                    Modifier.padding(top = if (dayIndex == 0) 0.dp else 16.dp),
                )
            }
            itemsIndexed(list) { i, e ->
                TabGlassSegment(i, list.size) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val (g, tone) = logGlyph(e.type)
                        FrostGlyph(g, tone = tone, size = 40.dp)
                        // Thin frosted divider between the glyph and the entry, as on the board.
                        Box(Modifier.width(1.dp).height(36.dp).background(Color(0x40CFE6FF)))
                        Column(Modifier.weight(1f)) {
                            Text(logTitle(e.type), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                            if (e.detail.isNotBlank()) {
                                Text(e.detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                            }
                        }
                        Text(Night.fmtTime(e.at), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun TabGlassSegment(index: Int, count: Int, content: @Composable () -> Unit) {
    val top = if (index == 0) 24.dp else 0.dp
    val bottom = if (index == count - 1) 24.dp else 0.dp
    val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    Column(Modifier.fillMaxWidth().tideCard(shape)) {
        content()
    }
}

/** The Log's words without the leading emoji: a frosted glyph shows the kind instead. */
private fun logTitle(t: String): String {
    val p = prettyType(t)
    val i = p.indexOf(' ')
    return if (i in 1..4 && !p[0].isLetterOrDigit()) p.substring(i + 1) else p
}

/** A glyph and tone per Log entry kind. Unverified-like states stay neutral; only real breaks are rose. */
private fun logGlyph(t: String): Pair<Glyph, FrostTone> = when (t) {
    "NIGHT_START" -> Glyph.MOON to FrostTone.ICE
    "WAKE_ON_TIME", "WAKE_DONE" -> Glyph.SUN to FrostTone.DONE
    "WAKE_LATE" -> Glyph.SUN to FrostTone.WARN
    "WAKE_MISSED", "BREAK" -> Glyph.CROSS to FrostTone.BAD
    "QUICK_PASS" -> Glyph.HOURGLASS to FrostTone.ICE
    "GUARD_ON" -> Glyph.SHIELD_OK to FrostTone.DONE
    "GUARD_OFF" -> Glyph.SHIELD to FrostTone.WARN
    "CLOCK_CHANGED" -> Glyph.CLOCK to FrostTone.WARN
    "APPEAL" -> Glyph.SCALE to FrostTone.ICE
    "APPEAL_OK", "REQUEST_OK" -> Glyph.CHECK to FrostTone.DONE
    "APPEAL_NO", "REQUEST_NO" -> Glyph.CROSS to FrostTone.NEUTRAL
    "PENALTY_PICKED", "PENALTY_ON" -> Glyph.SCALE to FrostTone.WARN
    "PENALTY_ENDED" -> Glyph.SCALE to FrostTone.DONE
    "SICK" -> Glyph.THERMO to FrostTone.NEUTRAL
    "UNLOCK" -> Glyph.UNLOCK to FrostTone.WARN
    "BONUS", "REWARD" -> Glyph.STAR to FrostTone.DONE
    "SKIP" -> Glyph.STAR to FrostTone.ICE
    "EXAM" -> Glyph.BOOK to FrostTone.ICE
    "STUDY_START", "STUDY_DONE" -> Glyph.BOOK to (if (t == "STUDY_DONE") FrostTone.DONE else FrostTone.ICE)
    "STUDY_STOP" -> Glyph.STOP to FrostTone.NEUTRAL
    "WORKOUT_START", "WORKOUT", "FITNESS" -> Glyph.BARBELL to (if (t == "WORKOUT") FrostTone.DONE else FrostTone.ICE)
    "COLLEGE_IN" -> Glyph.SCHOOL to FrostTone.DONE
    "COLLEGE_OFF" -> Glyph.SCHOOL to FrostTone.NEUTRAL
    "COLLEGE_SET" -> Glyph.PIN to FrostTone.ICE
    "CALL_BLOCKED" -> Glyph.PHONE to FrostTone.WARN
    "CALL_EMERGENCY" -> Glyph.PHONE to FrostTone.ICE
    "RESTORE", "RESTORE_ON", "RESTORE_SKIP" -> Glyph.CLOUD to FrostTone.ICE
    "UNLINK" -> Glyph.LINK to FrostTone.NEUTRAL
    "NOTIF" -> Glyph.BELL to FrostTone.ICE
    "EXTRA_TIME", "EXTRA_GIVEN" -> Glyph.HOURGLASS to FrostTone.DONE
    else -> Glyph.HISTORY to FrostTone.ICE
}

private fun prettyType(t: String) = when (t) {
    "NIGHT_START" -> "🌙 Night lock started"
    "WAKE_ON_TIME" -> "✅ Up on time"
    "WAKE_LATE" -> "⚠️ Wake check late"
    "WAKE_MISSED" -> "❌ Wake check missed"
    "WAKE_DONE" -> "☀️ Morning check done"
    "QUICK_PASS" -> "⏱️ Quick pass used"
    "GUARD_ON" -> "🛡️ Guard on"
    "GUARD_OFF" -> "⚠️ Guard turned off"
    "CLOCK_CHANGED" -> "⚠️ Phone clock changed"
    "BREAK" -> "❌ Rule broken"
    "APPEAL" -> "✍️ Appeal sent"
    "APPEAL_OK" -> "✅ Appeal accepted"
    "APPEAL_NO" -> "❌ Appeal denied"
    "PENALTY_PICKED" -> "⚖️ Penalty picked"
    "PENALTY_ON" -> "⚖️ Penalty started"
    "PENALTY_ENDED" -> "🕊️ Penalty ended early"
    "SICK" -> "🤒 Sick day"
    "UNLOCK" -> "🔓 Emergency unlock"
    "BONUS" -> "🎁 Bonus hour used"
    "SKIP" -> "🎟️ Skip pass used"
    "EXAM" -> "📖 Exam night asked"
    "REQUEST_OK" -> "✅ Request approved"
    "REQUEST_NO" -> "❌ Request denied"
    "REWARD" -> "🏆 Reward"
    "STUDY_START" -> "📚 Study started"
    "STUDY_DONE" -> "✅ Study session done"
    "STUDY_STOP" -> "⏹️ Study stopped early"
    "WORKOUT_START" -> "💪 Workout started"
    "WORKOUT" -> "💪 Workout"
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
    else -> t
}
