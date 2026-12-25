package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime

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
    LockMode.OFF -> if (gameRule) "Locked at night: “Lock all games” is on." else "Never locked by its own rule."
    LockMode.SOFT -> "Locked at night. A ${Night.PASS_MS / 60_000}-min Quick Peek opens it."
    LockMode.HARD -> "Closed all night. Quick Peek doesn't open it."
}

/** An app's rule as its row shows it, with its daily limit and lock windows. */
private fun ruleValue(c: Context, pkg: String, lim: Limits.Row?): String =
    RuleText.value(Locks.modeOf(c, pkg), lim?.limitMin, lim != null && lim.leftSec <= 0, DayPlan.windows(c).any { WindowCore.covers(it, pkg) })

/**
 * Every app with a launcher icon, protected ones included and marked. Null until the first load is done.
 * Loaded again when an app is installed, updated or removed; the list shown stays until the new one is ready.
 */
@Composable
private fun rememberInstalledApps(): List<AppRow>? {
    val c = LocalContext.current
    val apps by androidx.compose.runtime.produceState(appListCache, c, InstalledApps.version.intValue) {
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
        also = RuleText.value(LockMode.OFF, Limits.limitFor(c, app.pkg), usedUp = false, window = DayPlan.windows(c).any { WindowCore.covers(it, app.pkg) })
            .takeIf { it != LockShareCore.title(LockMode.OFF) },
        onPick = { m ->
            val before = Locks.modeOf(c, app.pkg)
            Store.setAppMode(c, app.pkg, m)
            val after = Locks.modeOf(c, app.pkg)
            if (LoosenCore.looser(before, after)) noteLooser(c, LoosenCore.appLine(app.label, after))
            appRulesVersion.intValue++
            onClose()
        },
        onDismiss = onClose,
    )
}

/** A rule got looser: it counts at once, and during the Night Lock Activity says so. The test lock is no night. */
internal fun noteLooser(c: Context, line: String?) {
    if (line == null || !Night.isNight(c) || Night.testing(c)) return
    Store.log(c, LoosenCore.TYPE, line)
    Sync.changed(c)
}

@Composable
private fun AppsNote(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
}

/** Opens Android's Accessibility settings, where the guard is switched on or off. */
private fun openGuardSettings(c: Context) {
    runCatching { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    Toast.makeText(c, "Find “de-doom guard” in Accessibility.", Toast.LENGTH_LONG).show()
}

/** The app being edited was removed from the phone: forget it, so its sheet doesn't open by itself later. */
@Composable
private fun DropRemoved(apps: List<AppRow>?, pkg: String?, drop: () -> Unit) {
    val gone = pkg != null && apps != null && apps.none { it.pkg == pkg }
    LaunchedEffect(gone) { if (gone) drop() }
}

@Composable
internal fun ProtectTab(resume: Int, bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    rememberTicker()
    val slow = rememberTicker(SLOW_TICK_MS)
    val syncV = Sync.version.intValue
    val apps = rememberInstalledApps()
    val v = appRulesVersion.intValue
    var query by rememberSaveable { mutableStateOf("") }
    // The app being edited is kept by package, so the sheet stays open on rotate.
    var editingPkg by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = editingPkg?.let { p -> apps?.firstOrNull { it.pkg == p } }
    DropRemoved(apps, editingPkg) { editingPkg = null }
    var peekSheet by rememberSaveable { mutableStateOf(false) }
    val guardOn = remember(resume) { guardEnabled(c) }
    val lockGames = remember(v, resume) { Store.lockGames(c) }
    val editable = remember(apps) { apps.orEmpty().filter { !it.isProtected } }
    val limits = remember(slow, v, resume, syncV) { Limits.rows(c).associateBy { it.pkg } }
    // Apps with a rule of their own, and apps with a daily limit today.
    val overrides = remember(editable, v, resume, limits.keys, DayPlan.version.intValue) {
        val windows = DayPlan.windows(c)
        editable.filter { a -> Locks.chosenMode(c, a.pkg) != LockMode.OFF || a.pkg in limits || windows.any { WindowCore.covers(it, a.pkg) } }
    }
    val games = remember(editable) { editable.filter { it.game } }
    val gamesLocked = remember(games, v, resume) { games.count { Locks.modeOf(c, it.pkg) != LockMode.OFF } }
    val openCount = remember(editable, v, resume) { editable.count { Locks.modeOf(c, it.pkg) == LockMode.OFF } }
    val q = query.trim()
    val results = remember(apps, q) {
        if (q.isEmpty()) emptyList()
        else InstalledAppsCore.search(apps.orEmpty(), q, { it.label }, { it.pkg })
    }
    val list = rememberLazyListState()
    var searching by remember { mutableStateOf(false) }
    KeyboardOverPage(searching)
    // The field goes to the top, so the results have the room above the keyboard.
    LaunchedEffect(searching) { if (searching) list.animateScrollToItem(SEARCH_ITEM) }
    val ime = if (searching) WindowInsets.ime.asPaddingValues().calculateBottomPadding() else 0.dp
    val now = Night.now()
    val nowMs = Clock.ms()
    val night = Night.isNight(c)
    val testUntil = Store.testNightUntil(c)
    val testOn = nowMs < testUntil

    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 2.dp, bottom = maxOf(bottom, ime + 16.dp))) {
        item {
            ProtectStatus(guardOn, night, testOn, testUntil, now, nowMs)
            Spacer(Modifier.height(16.dp))
        }
        item {
            Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(vertical = 8.dp)) {
                Text(
                    "Rules",
                    Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Pal.text,
                )
                GuardRow(guardOn) { openGuardSettings(c) }
                TideDivider()
                RuleSwitchRow("Lock all games", lockGames) {
                    Store.setLockGames(c, it)
                    if (!it) noteLooser(c, LoosenCore.GAMES_LINE)
                    appRulesVersion.intValue++
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        item {
            // Night: everything about the night in one place (Night Lock, bedtime, alarms).
            Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(vertical = 8.dp)) {
                Text(
                    "Night",
                    Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Pal.text,
                )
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
                val bed = Store.bedtimeMin(c)
                RuleRow("Bedtime", if (bed >= 0) Night.fmtMin(bed) else "Not set", onClickLabel = "Open bedtime") { open(Page.BEDTIME) }
                TideDivider()
                Alarms.version.intValue
                // Build 67: the wake alarm included, with how long until it rings (within a day).
                val now0 = Night.now()
                val next = UserAlarms.nextRing(c, now0)
                RuleRow(
                    "My alarms",
                    when {
                        !Alarms.on(c) -> "Off"
                        next == null -> "None"
                        java.time.Duration.between(now0, next.second).toHours() < 24 ->
                            "${SchedCore.fmt(next.second.hour * 60 + next.second.minute)} · in ${UserAlarmCore.ringsIn(now0, next.second)}"
                        else -> "${CtlCore.dayText(next.second.toLocalDate(), Clock.today())}, ${SchedCore.fmt(next.second.hour * 60 + next.second.minute)}"
                    },
                    onClickLabel = "Open my alarms",
                ) { open(Page.MY_ALARMS) }
            }
            Spacer(Modifier.height(20.dp))
        }
        item {
            FrostSearchField(query, { query = it }, "Search apps", Modifier.padding(bottom = 18.dp).onFocusChanged { searching = it.hasFocus })
        }
        if (q.isNotEmpty()) {
            when {
                apps == null -> item { AppsNote("Loading apps…") }
                results.isEmpty() -> item { AppsNote("No apps match “$q”.") }
            }
            itemsIndexed(results, key = { _, a -> a.pkg }) { i, app ->
                GlassSegment(i, results.size) {
                    if (app.isProtected) AppLine(app, "Protected", onClick = null)
                    else AppLine(app, ruleValue(c, app.pkg, limits[app.pkg]), sub = appKind(c, app, lockGames)) { editingPkg = app.pkg }
                }
            }
        } else {
            item {
                Text(
                    "App overrides",
                    Modifier.padding(start = 6.dp, bottom = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = Pal.dim,
                )
            }
            when {
                apps == null -> item { AppsNote("Loading apps…") }
                overrides.isEmpty() -> item { AppsNote("No app overrides") }
            }
            itemsIndexed(overrides, key = { _, a -> "o_" + a.pkg }) { i, app ->
                GlassSegment(i, overrides.size) {
                    AppLine(app, ruleValue(c, app.pkg, limits[app.pkg])) { editingPkg = app.pkg }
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
                    val sites = remember(resume, v) { Store.hardSites(c).size + Store.softSites(c).size }
                    GlassLinkRow("Blocked websites", value = if (sites == 0) "None" else "$sites", onClickLabel = "Open blocked websites") { open(Page.SITES) }
                    DayPlan.version.intValue
                    val ownLimits = DayPlan.limits(c).size + DayPlan.windows(c).size
                    GlassLinkRow("App limits & lock windows", value = if (ownLimits == 0) "None" else "$ownLimits", onClickLabel = "Open app limits and lock windows") { open(Page.MY_LIMITS) }
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        TideButton("Quick Peek", Modifier.widthIn(min = 200.dp), style = TideButtonStyle.PRIMARY, onClickLabel = "Show Quick Peek") { peekSheet = true }
                    }
                }
            }
        }
    }

    AppRuleEditor(editing) { editingPkg = null }
    if (peekSheet) QuickPeekSheet { peekSheet = false }
}

/** The search field's place in the page's list, after the status, Rules and Night. */
private const val SEARCH_ITEM = 3

/**
 * While the search field is in use the keyboard lies over the page, which makes its own room for it. Android
 * otherwise pushes the whole window up, title and all, and the results stay hidden. Needs Android 11 (it tells
 * the page how high the keyboard is); before that nothing changes.
 */
@Composable
private fun KeyboardOverPage(on: Boolean) {
    val window = (LocalContext.current as? android.app.Activity)?.window ?: return
    if (android.os.Build.VERSION.SDK_INT < 30) return
    DisposableEffect(on) {
        val before = window.attributes.softInputMode
        if (on) window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        onDispose { if (on) window.setSoftInputMode(before) }
    }
}

/** What is active now and when the next lock starts. */
@Composable
private fun ProtectStatus(guardOn: Boolean, night: Boolean, testOn: Boolean, testUntil: Long, now: LocalDateTime, nowMs: Long) {
    val c = LocalContext.current
    val slow = rememberTicker(SLOW_TICK_MS)
    val next = if (night && !testOn) null else Scheduler.nextNightStart(c, now)
    val right = when {
        testOn -> "Test lock · ${Night.fmtWait(testUntil - nowMs)} left"
        night -> "Night Lock on"
        next != null -> "Night Lock at ${friendlyDayTime(next, now)}"
        else -> "No Night Lock set"
    }
    val lines = buildList {
        if (night && !testOn) {
            add(LockCopy.nightEnd(c, "Ends") to Pal.dim)
        }
        // Extra time also counts as "everything open": a bonus hour is named only when it runs longer (UnlockWhy).
        val open = UnlockWhy.of(
            sos = 0L,
            extra = if (Rules.extraActive(c)) Rules.extraUntil(c) else 0L,
            unlock = if (Deadline.active(c, "unlock_until", Db.long(c, "unlock_until"))) Db.long(c, "unlock_until") else 0L,
        )
        if (Rules.sosActive(c)) add("Emergency unlock · ${Night.fmtWait(Rules.sosUntil(c) - nowMs)} left · reviewed later" to Pal.bad)
        open.firstOrNull { it.reason == UnlockWhy.Reason.EXTRA }?.let { add("Extra time from ${Roles.PARTNER_MID} · ${Night.fmtWait(it.until - nowMs)} left" to Pal.done) }
        if (Night.passActive(c)) add("Quick Peek open · ${Night.fmtWait(Store.passUntil(c) - nowMs)} left" to Pal.greenInk)
        open.firstOrNull { it.reason == UnlockWhy.Reason.BONUS }?.let { add("Bonus hour · ${Night.fmtWait(it.until - nowMs)} left" to Pal.greenInk) }
        val limits = remember(slow) { Limits.rows(c) }
        if (limits.any { it.leftSec <= 0 }) add(Limits.peekLine(c) to Pal.dim)
        Limits.pendingMore(c, Request.MORE_NIGHT)?.let { add("Waiting for approval: ${it.minutes} more min (${LockCopy.moreLabel(it)})" to Pal.greenInk) }
        limits.forEach { r -> Limits.pendingMore(c, r.pkg)?.let { add("Waiting for approval: ${it.minutes} more min for ${r.label}" to Pal.greenInk) } }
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
            Text(right, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Pal.dim, textAlign = androidx.compose.ui.text.style.TextAlign.End)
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
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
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
        Text("Lock Guard", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
        FrostBadge(if (on) "On" else "Off", if (on) FrostTone.DONE else FrostTone.BAD)
        TideChevron()
    }
}

/** Row padding, page margins, gaps and the chevron: what a rule's row needs besides its words. */
private const val ROW_FIXED_DP = 116
/** The same for an app's row: its icon instead of the chevron. */
private const val APP_ROW_FIXED_DP = 132

/** The value goes under the name instead of squeezing it ([RuleText.stacked]). */
@Composable
private fun valueUnder(fixedDp: Int, name: Int, value: Int): Boolean =
    RuleText.stacked(LocalConfiguration.current.screenWidthDp, LocalDensity.current.fontScale, fixedDp, name, value)

/** A rule that opens a page: its value at the right, then a chevron. */
@Composable
internal fun RuleRow(title: String, value: String, onClickLabel: String, onClick: () -> Unit) {
    val flash = rememberStatusFlash(value)
    val under = valueUnder(ROW_FIXED_DP, title.length, value.length)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
            if (under) Text(value, style = MaterialTheme.typography.bodyMedium, color = statusInk(flash()))
        }
        if (!under) Text(value, style = MaterialTheme.typography.bodyLarge, color = statusInk(flash()))
        TideChevron()
    }
}

/** One glass row that opens a list, with a short value at the right. */
@Composable
private fun GlassLinkRow(title: String, value: String?, onClickLabel: String, onClick: () -> Unit) {
    val flash = rememberStatusFlash(value)
    val under = value != null && valueUnder(ROW_FIXED_DP, title.split(' ').maxOf { it.length }, value.length)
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
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
            if (under) Text(value.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = statusInk(flash()))
        }
        if (value != null && !under) Text(value, style = MaterialTheme.typography.bodyLarge, color = statusInk(flash()))
        TideChevron()
    }
}

/** An app in a list: its launcher icon, its name (and a note), and its rule at the right. */
@Composable
private fun AppLine(app: AppRow, value: String, sub: String? = null, onClick: (() -> Unit)?) {
    val stacked = valueUnder(APP_ROW_FIXED_DP, app.label.split(' ').maxOf { it.length }, value.length)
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
            Text(app.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            if (stacked) Text(value, style = MaterialTheme.typography.bodyMedium, color = statusInk(flash()))
        }
        if (!stacked) Text(value, style = MaterialTheme.typography.bodyLarge, color = statusInk(flash()))
    }
}

/** A row's status words: their usual secondary ink, brightened toward green by [flash] (0..1). */
@Composable
private fun statusInk(flash: Float): Color =
    if (flash <= 0f) Pal.dim else androidx.compose.ui.graphics.lerp(Pal.dim, Pal.greenInk, flash)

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
        // No pass on an exam night, so nothing is "ready" (by day this is about the night ahead).
        !lastNight && !passOn && !Night.testing(c) && Night.examNight(c) -> "Exam night: no Quick Peek"
        passOn -> "Running · ${Night.fmtWait(Store.passUntil(c) - Clock.ms())} left"
        pass.used >= Night.MAX_PASSES -> "None left ${if (lastNight) "last night" else "tonight"}"
        pass.waitMs > 0 -> "Cooling down · next one in ${Night.fmtWait(pass.waitMs)}"
        night -> "Ready · tap Quick Peek on a locked app"
        else -> "Ready for tonight"
    }
    // Only apps on this phone: a rule stays stored for one that isn't installed now.
    val softCount = remember(InstalledApps.version.intValue) { Store.softApps(c).count { Locks.canOpen(c, it) && Locks.modeOf(c, it) == LockMode.SOFT } }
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
            Text("Quick Peek", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Pal.text)
            Text(
                "Apps set to “Quick Peek allowed” open for ${Night.PASS_MS / 60_000} min during the Night Lock, " +
                    "${Night.MAX_PASSES} times a night, ${Night.COOLDOWN_MS / 60_000} min apart. " +
                    when (softCount) { 0 -> "No app allows it yet."; 1 -> "1 app allows it."; else -> "$softCount apps allow it." },
                style = MaterialTheme.typography.bodyMedium,
                color = Pal.dim,
            )
            Column(Modifier.fillMaxWidth().liquidGlass(Corners.group).padding(18.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (lastNight) "Last night" else "Tonight", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
                Text("${pass.used} of ${Night.MAX_PASSES} used", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
                FrostBar(pass.used / Night.MAX_PASSES.toFloat())
                Text(passLine, style = MaterialTheme.typography.bodyMedium, color = if (passOn) Pal.greenInk else Pal.dim)
                Text("Times a locked app was blocked: ${Store.blocks(c, Night.morningOf(now))}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            }
            if (Limits.rows(c).isNotEmpty()) {
                Text("Daily limits: ${Limits.peekLine(c)}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            }
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { close() }
        }
    }
}

/** Every game, with the rule that is enforced and whether the games switch or the game's own rule sets it. */
@Composable
internal fun GamesPage(bottom: Dp) {
    val c = LocalContext.current
    val apps = rememberInstalledApps()
    val v = appRulesVersion.intValue
    // The app being edited is kept by package, so the sheet stays open on rotate.
    var editingPkg by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = editingPkg?.let { p -> apps?.firstOrNull { it.pkg == p } }
    DropRemoved(apps, editingPkg) { editingPkg = null }
    val lockGames = remember(v) { Store.lockGames(c) }
    val limits = remember(v) { Limits.rows(c).associateBy { it.pkg } }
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
                AppLine(app, ruleValue(c, app.pkg, limits[app.pkg]), sub = source) { editingPkg = app.pkg }
            }
        }
    }

    AppRuleEditor(editing) { editingPkg = null }
}

/** Apps that are not locked at night. Taken once per visit, so a row stays put while you change it. */
@Composable
internal fun AlwaysOpenPage(bottom: Dp) {
    val c = LocalContext.current
    val apps = rememberInstalledApps()
    val v = appRulesVersion.intValue
    // The app being edited is kept by package, so the sheet stays open on rotate.
    var editingPkg by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = editingPkg?.let { p -> apps?.firstOrNull { it.pkg == p } }
    DropRemoved(apps, editingPkg) { editingPkg = null }
    val lockGames = remember(v) { Store.lockGames(c) }
    val limits = remember(v) { Limits.rows(c).associateBy { it.pkg } }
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
                AppLine(app, ruleValue(c, app.pkg, limits[app.pkg]), sub = appKind(c, app, lockGames)) { editingPkg = app.pkg }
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

    AppRuleEditor(editing) { editingPkg = null }
}

@Composable
private fun RuleDialog(
    label: String,
    chosen: LockMode,
    gameRule: Boolean,
    /** A daily limit or lock window it has besides its rule, or null. */
    also: String?,
    onPick: (LockMode) -> Unit,
    onDismiss: () -> Unit,
) {
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { DialogButton("Cancel", TideButtonStyle.QUIET, onClick = onDismiss) },
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (also != null) {
                    Text(
                        "It also has: $also. Change that in App limits & lock windows.",
                        Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Pal.dim,
                    )
                }
                Column(Modifier.selectableGroup()) {
                    LockMode.entries.forEach { m ->
                        val sel = chosen == m
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                // The chosen rule sits on green-washed glass; the row presses as glass.
                                .then(if (sel) Modifier.glassFace(Corners.field, LocalGlassBed.current, tint = Pal.green.copy(alpha = 0.16f), depth = 0.5f) else Modifier)
                                .clip(Corners.field)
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
                                    color = Pal.text,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Text(
                                    ruleHelp(m, gameRule),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Pal.dim,
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}
