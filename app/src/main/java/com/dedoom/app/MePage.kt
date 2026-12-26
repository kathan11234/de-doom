@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// ============================== Me ==============================

@Composable
fun MePage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(5_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed: () -> Unit = { v++ }
    // Saveable: a form with typed text stays open when the phone is turned.
    var appealing by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by rememberSaveable { mutableStateOf<RKind?>(null) }

    var info by rememberSaveable { mutableStateOf<String?>(null) }
    var breakOpen by rememberSaveable { mutableStateOf<String?>(null) }
    PageColumn(bottom) {
        // Streak and practice week, compact (image 02); the rules behind them are unchanged.
        HubCard {
            val streak = Rules.streak(c)
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Streak", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
                Text("$streak ${if (streak == 1) "day" else "days"} in a row", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Pal.text)
                Text("7 days: bonus hour · 14 days: skip pass", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            }
            if (Rules.inPractice(c)) {
                HubDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Practice week", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
                        FrostBadge("Active", FrostTone.DONE)
                    }
                    Text(
                        if (Link.paired(c) && Rules.practiceUntil(c) == Long.MAX_VALUE) "Starts when your partner joins"
                        else if (Link.paired(c)) "Until ${Night.fmtDayTime(Night.fromMillis(Rules.practiceUntil(c)))}" else "Until you link with your partner",
                        style = MaterialTheme.typography.bodyLarge, color = Pal.done,
                    )
                    Text("Breaks are logged. No penalties.", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                }
            }
            HubDivider()
            CountRow("Bonus hours", Rules.bonusHours(c)) { info = "bonus" }
            HubDivider()
            CountRow("Skip passes", Rules.skipPasses(c)) { info = "skip" }
            HubDivider()
            // Tonight's Quick Peeks and Night Lock, as Protect and the Night Lock page have them.
            TideInfoRow("Quick Peeks", "${(Night.MAX_PASSES - Night.passInfo(c).used).coerceAtLeast(0)} of ${Night.MAX_PASSES} left tonight")
            HubDivider()
            val now = Night.now()
            val cut = Scheduler.nextNightStart(c, now)
            HubRow(
                Glyph.MOON, "My Night Lock",
                sub = when {
                    Night.isNight(c, now) -> "On now"
                    Night.offTonight(c, now) -> "Off tonight"
                    cut != null -> friendlyDayTime(cut, now)
                    else -> "Not set"
                },
                onClickLabel = "Open Night Lock",
            ) { open(Page.NIGHT) }
            if (Rules.unlockActive(c)) {
                HubDivider()
                UnlockedRow(
                    UnlockWhy.of(
                        sos = if (Rules.sosActive(c)) Rules.sosUntil(c) else 0L,
                        extra = if (Rules.extraActive(c)) Rules.extraUntil(c) else 0L,
                        unlock = if (Deadline.active(c, "unlock_until", Db.long(c, "unlock_until"))) Db.long(c, "unlock_until") else 0L,
                        given = Rules.sosGiven(c),
                    )
                )
            }
        }

        // Broken rules, the last two weeks, right under it.
        val breaks = Rules.recent(c)
        HubCard {
            Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Broken rules", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
                Text("Last 2 weeks", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            }
            if (breaks.isEmpty()) TideNote("No broken rules.")
            breaks.forEach { b ->
                HubDivider()
                BreakRow(b) { breakOpen = b.id }
            }
        }

        val waiting = Penalties.waiting(c)
        val active = Penalties.shown(c)
        if (waiting.isNotEmpty() || active.isNotEmpty()) {
            TideGroup("My penalties") {
                waiting.forEachIndexed { i, p ->
                    if (i > 0) TideDivider()
                    val b = Rules.breaks(c).firstOrNull { it.id == p.breakId }
                    TideRow(
                        p.option.label,
                        subtitle = listOfNotNull(
                            b?.let { "For: ${breakTitle(it).lowercase()}, ${dayLabel(it.day).lowercase()}." },
                            "Starts by itself at ${Night.fmtTime(p.autoAt())}.",
                            if (b != null && Rules.canAppeal(c, b)) "Until then you can appeal under Broken rules." else null,
                            Calls.notWorking(c, p.option.type)?.let { "Not working yet: $it." },
                        ).joinToString(" "),
                        subtitleColor = Pal.bad,
                    )
                    TideButtons { TideButton("Accept penalty") { Penalties.accept(c, p.id); changed() } }
                }
                active.forEachIndexed { i, p ->
                    if (i > 0 || waiting.isNotEmpty()) TideDivider()
                    TideRow(p.option.label, subtitle = Penalties.onText(c, p))
                }
            }
        }

        // Emergency unlock stays here, separate from the requests on Partner (it opens at once and is
        // judged later). Sick days, exam nights and more app time are asked on Partner.
        TideGroup(null) {
            TideRow(
                "Emergency unlock",
                subtitle = "${LockCopy.SOS_LINE} ${Rules.unlocksThisWeek(c)} used this week.",
                onClick = { dialog = RKind.UNLOCK },
                onClickLabel = "Use an emergency unlock",
            ) { Chevron() }
        }
    }

    when (info) {
        "bonus" -> HubSheet({ info = null }) { close ->
            val n = Rules.bonusHours(c)
            SheetTitle("Bonus hours", "$n left")
            SheetNote("An hour of any app with the night locks off. Penalties stay on. You earn one for each 7-day streak.")
            if (n > 0) TideButton("Use one now", Modifier.fillMaxWidth()) { Rules.useBonusHour(c); changed(); close() }
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
        "skip" -> HubSheet({ info = null }) { close ->
            SheetTitle("Skip passes", "${Rules.skipPasses(c)} left")
            SheetNote("Cancels one broken rule without a penalty, while your partner hasn't picked penalties for it yet. Open the broken rule below to use one. You earn one for each 14-day streak.")
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
        else -> {}
    }
    breakOpen?.let { id ->
        val b = Rules.breaks(c).firstOrNull { it.id == id }
        if (b == null) breakOpen = null else HubSheet({ breakOpen = null }) { close ->
            SheetTitle(breakTitle(b), dayLabel(b.day))
            if (b.detail.isNotBlank()) SheetNote(b.detail)
            SheetNote(
                when {
                    b.waived -> "Your partner chose no penalty this time. The streak stays lost."
                    b.status != BStatus.DENIED || !EmergencyPenalty.isDenial(b.id) -> b.status.title
                    Penalties.options(c).isEmpty() -> "Not an emergency: your penalty list is empty, so no penalty"
                    else -> "Not an emergency: partner may pick one penalty"
                },
                breakColor(b),
            )
            if (Rules.canAppeal(c, b)) TideButton("Appeal", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { appealing = b.id; close() }
            if (b.status == BStatus.OPEN && Rules.skipPasses(c) > 0) TideButton("Use skip pass", Modifier.fillMaxWidth()) { Rules.useSkip(c, b.id); changed(); close() }
            TideButton("Close", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
        }
    }

    appealing?.let { id -> Rules.breaks(c).firstOrNull { it.id == id } }?.let { b ->
        ReasonDialog(
            "Appeal: ${breakTitle(b)}",
            "Your partner reads this and decides. Accepted: no penalty. ${RulesCore.appealCost(b)} One appeal per broken rule.",
            "Send appeal",
            onDismiss = { appealing = null },
        ) {
            Rules.appeal(c, b.id, it)
            appealing = null
            changed()
        }
    }

    when (dialog) {
        RKind.UNLOCK -> {
            var minutes by rememberSaveable { mutableIntStateOf(30) }
            ReasonDialog(
                "Emergency unlock",
                LockCopy.SOS_INFO,
                "Unlock now",
                onDismiss = { dialog = null },
                extra = {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 60).forEach { m -> TideSelect("$m min", minutes == m, { minutes = m }, compact = true) }
                    }
                },
            ) {
                Rules.requestUnlock(c, it, minutes)
                dialog = null
                changed()
            }
        }
        else -> {}
    }
}

/** A short title for a broken rule (My rules). */
private fun breakTitle(b: Break) = if (EmergencyPenalty.isDenial(b.id)) "Not an emergency" else when (b.rule) {
    Rule.WAKE -> "Missed wake check"
    Rule.COLLEGE -> "Late for college"
    Rule.WORKOUT -> "Missed workout"
    Rule.STUDY -> "Missed study"
    Rule.CUTOFF -> "Night cutoff broken"
    Rule.APP_OFF -> "App turned off"
}

private fun breakStatus(b: Break) = when (b.status) {
    BStatus.PRACTICE -> "No penalty"
    BStatus.OPEN -> "Penalty pending"
    BStatus.ON_HOLD -> "On hold"
    BStatus.APPEALED -> "Appealed"
    BStatus.DENIED -> if (EmergencyPenalty.isDenial(b.id)) "Streak lost" else "Appeal denied"
    BStatus.PENALIZED -> if (b.waived) "No penalty this time" else "Penalty given"
    BStatus.CANCELLED -> "Cancelled"
    BStatus.SKIPPED -> "Skip pass used"
}

private fun breakColor(b: Break) = when (b.status) {
    BStatus.CANCELLED, BStatus.SKIPPED, BStatus.PRACTICE -> Pal.dim
    BStatus.OPEN, BStatus.DENIED -> Pal.bad
    BStatus.PENALIZED -> if (b.waived) Pal.dim else Pal.attention
    else -> Pal.greenInk
}

private val breakDayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

@Composable
private fun BreakRow(b: Break, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Open ${breakTitle(b).lowercase()}", onClick = onClick)
            .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(breakTitle(b), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(breakStatus(b), style = MaterialTheme.typography.bodyMedium, color = breakColor(b))
        }
        Text(runCatching { LocalDate.parse(b.day).format(breakDayFmt) }.getOrDefault(b.day), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        TideChevron()
    }
}

/** Why locks are open right now and until when, one line per reason. Nothing to tap. */
@Composable
private fun UnlockedRow(why: List<UnlockWhy>) {
    Column(
        Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 12.dp, bottom = 12.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Unlocked", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text)
        why.forEach { w ->
            Column {
                Text("${w.reason.title} until ${friendlyDayTime(Night.fromMillis(w.until), Night.now())}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.greenInk)
                Text(w.reason.detail, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            }
        }
    }
}

/** A short count row with details on tap ("Bonus hours  0 ›"). */
@Composable
private fun CountRow(title: String, n: Int?, value: String? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .touchGlassPress(source)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = "Show $title", onClick = onClick)
            .padding(start = 22.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text)
        Text(value ?: "$n", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = if (value != null) Pal.greenInk else Pal.text)
        if (n != null) TideChevron()
    }
}

// ============================== Link ==============================
// Partner link and Join your partner: LinkPage.kt.
