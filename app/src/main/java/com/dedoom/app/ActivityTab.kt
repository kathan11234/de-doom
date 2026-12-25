package com.dedoom.app

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

// ============================== Activity ==============================

private val chipDayFmt = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

/** "1h 12m", "45m", "0m". */
private fun fmtDuration(sec: Int): String {
    val m = sec / 60
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

/** Types whose detail would only repeat the title, or name apps and times (no app-by-app breakdown here). */
private val plainTypes = setOf("QUICK_PASS", "PEEK", "GUARD_ON", "GUARD_OFF", "NIGHT_START", "WOKE_UP")

/**
 * App time today as one read-only total (or "App time unavailable" when the guard that counts it is
 * not running), then the chosen day's recorded routine and protection events, newest first. Private
 * tasks are never logged, so they never show here.
 */
@Composable
internal fun ActivityTab(resume: Int, bottom: Dp, open: (Page) -> Unit, partner: Boolean = false) {
    val c = LocalContext.current
    resume.hashCode()
    rememberTicker(3000)
    val today = Clock.today()
    var dayEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = dayEpoch?.let { LocalDate.ofEpochDay(it) } ?: today
    var picking by rememberSaveable { mutableStateOf(false) }
    // Activity | Logs: opens on Activity; switching keeps the chosen day.
    var logsView by rememberSaveable { mutableStateOf(false) }
    // The Activity tab's Me / Partner switch (the Partner activity page is always Partner).
    var partnerView by rememberSaveable { mutableStateOf(false) }
    val showPartner = partner || partnerView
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
                        color = Pal.text,
                    )
                    FrostArrow(FrostArrowDir.DOWN, size = 16.dp)
                }
            }
        }
        // Me / Partner, under the date: the same day and the same Activity | Logs choice for both.
        if (!partner) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                MePartnerSwitch(partnerView) { partnerView = it }
            }
        }
        // One body at a time: Me and Partner never overlap, even mid-switch or after fast taps.
        SwapSolo(showPartner, Modifier.fillMaxWidth()) { theirView ->
            if (theirView) {
                // Partner › Activity | Logs (0.4.1): their routines and Activity, or their Logs, as sent.
                Sync.version.intValue
                val sent = if (Link.paired(c)) Sync.partner(c)?.logs else null
                val theirs = remember(sent) { sent?.map { Event(it.at, it.type, it.detail) } }
                val name = Sync.partnerName(c)
                SwapSolo(logsView, Modifier.fillMaxWidth()) { logs ->
                    if (logs) {
                        if (theirs == null) PartnerActivity(day, open)
                        else DayLog(day, EventKinds.View.LOGS, "No logs from ${mid(name)} for this day.", theirs)
                    } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        PartnerActivity(day, open)
                        if (theirs != null) {
                            DayLog(day, EventKinds.View.ACTIVITY, "No activity from ${mid(name)} for this day. Their phone sends the last week.", theirs)
                        }
                    }
                }
            } else {
                // One list at a time.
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
                                Text("App time unavailable", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = Pal.dim)
                            } else {
                                Text("App time today", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = Pal.text)
                                Text(fmtDuration(total), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Pal.text)
                            }
                        }
                        HorizontalDivider(thickness = Dp.Hairline, color = Pal.hairline)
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
    // Read and sorted out once per day, view and stored list, not on every tick: the stored text only
    // changes when something is logged.
    val stored = if (partner == null) Store.eventsRaw(c) else null
    fun entries(d: LocalDate): DayEntries {
        val all = when {
            partner != null -> partner
            view == EventKinds.View.LOGS -> Store.events(c) + Store.techEvents(c)
            else -> Store.events(c)
        }
        return DayEntries.of(all, view, d) { Night.fromMillis(it).toLocalDate() }
    }
    val today = remember(day, view, partner, stored) { entries(day) }
    // Logs: completed spans (my sync outages, partner update gaps), each on its own card above the day.
    val daySpans = today.spans
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        daySpans.forEach { (type, rec) ->
            if (type == SpanRec.PARTNER_GAP) PartnerGapCard(rec)
            else SpanCard(Glyph.WIFI, FrostTone.ICE, "Sync offline", rec, "Connection restored")
        }
        // The day's other entries on one card; a day with only spans shows no empty card under them.
        if (daySpans.isEmpty() || today.rows.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(top = 8.dp, bottom = 8.dp)) {
                Swap(day, Modifier.fillMaxWidth()) { d ->
                    // The day crossfading away keeps its own rows.
                    val events = if (d == day) today.rows else remember(d, view, partner, stored) { entries(d).rows }
                    Column(Modifier.fillMaxWidth()) {
                        if (events.isEmpty()) {
                            Text(
                                empty,
                                Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                color = Pal.dim,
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
            Text(logTitle(e.type), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
            if (e.detail.isNotBlank() && e.type !in plainTypes) {
                Text(e.detail, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(Night.fmtTime(e.at), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
    }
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
    "GUARD_OFF", "GUARD_GAP" -> Glyph.SHIELD to FrostTone.WARN
    "CLOCK_CHANGED" -> Glyph.CLOCK to FrostTone.WARN
    "APPEAL", "MORE_ASKED" -> Glyph.SCALE to FrostTone.ICE
    "APPEAL_OK", "REQUEST_OK" -> Glyph.CHECK to FrostTone.DONE
    "APPEAL_NO", "REQUEST_NO" -> Glyph.CROSS to FrostTone.NEUTRAL
    "PENALTY_PICKED", "PENALTY_ON" -> Glyph.SCALE to FrostTone.WARN
    "PENALTY_ENDED" -> Glyph.SCALE to FrostTone.DONE
    "SICK" -> Glyph.THERMO to FrostTone.NEUTRAL
    "UNLOCK" -> Glyph.UNLOCK to FrostTone.WARN
    LoosenCore.TYPE -> Glyph.UNLOCK to FrostTone.WARN
    "BONUS", "REWARD" -> Glyph.STAR to FrostTone.DONE
    "SKIP" -> Glyph.STAR to FrostTone.ICE
    "EXAM" -> Glyph.BOOK to FrostTone.ICE
    "STUDY_START" -> Glyph.BOOK to FrostTone.ICE
    "STUDY_DONE", "WORKOUT", "FITNESS", "COLLEGE_IN" -> Glyph.CHECK to FrostTone.DONE
    "STUDY_BREAK" -> Glyph.PAUSE to FrostTone.NEUTRAL
    "STUDY_RESUME" -> Glyph.BOOK to FrostTone.ICE
    "STUDY_STOP" -> Glyph.STOP to FrostTone.NEUTRAL
    "WORKOUT_START" -> Glyph.BARBELL to FrostTone.ICE
    "COLLEGE_OFF" -> Glyph.SCHOOL to FrostTone.NEUTRAL
    "COLLEGE_BACK" -> Glyph.SCHOOL to FrostTone.ICE
    "COLLEGE_SET" -> Glyph.PIN to FrostTone.ICE
    "CALL_BLOCKED" -> Glyph.PHONE to FrostTone.WARN
    "CALL_EMERGENCY" -> Glyph.PHONE to FrostTone.ICE
    "RESTORE", "RESTORE_ON", "RESTORE_SKIP" -> Glyph.CLOUD to FrostTone.ICE
    "UNLINK" -> Glyph.LINK to FrostTone.NEUTRAL
    "EXTRA_TIME", "EXTRA_GIVEN" -> Glyph.HOURGLASS to FrostTone.DONE
    "WOKE_UP" -> Glyph.SUN to FrostTone.DONE
    "SLEEP" -> Glyph.MOON to FrostTone.ICE
    "EXCUSED", "EXCUSE_OFF" -> Glyph.CALENDAR to FrostTone.NEUTRAL
    "SCHEDULE" -> Glyph.CLOCK to FrostTone.ICE
    "SHARE", "APP_SHARE_ON", "APP_SHARE_EDIT" -> Glyph.PEOPLE to FrostTone.ICE
    "APP_SHARE_OFF" -> Glyph.PEOPLE to FrostTone.NEUTRAL
    "MORE_OK" -> Glyph.HOURGLASS to FrostTone.DONE
    "MORE_NO" -> Glyph.CROSS to FrostTone.NEUTRAL
    "ALARMS_ON" -> Glyph.BELL to FrostTone.ICE
    "ALARMS_OFF" -> Glyph.BELL to FrostTone.NEUTRAL
    "ALARM_SET", "ALARM_ON", "ALARM_RANG", "WAKE_ALARM_SET" -> Glyph.ALARM to FrostTone.ICE
    "ALARM_OFF", "ALARM_DELETED" -> Glyph.ALARM to FrostTone.NEUTRAL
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
    "APP_LOCKS_ON", "APP_LOCKS_EDIT", "PARTNER_LOCKS" -> Glyph.LOCK to FrostTone.ICE
    "APP_LOCKS_OFF", "PARTNER_LOCKS_NO" -> Glyph.LOCK to FrostTone.NEUTRAL
    "PARTNER_NIGHT", "NIGHT_TONIGHT", "NIGHT_PLAN" -> Glyph.MOON to FrostTone.ICE
    "PARTNER_NIGHT_NO" -> Glyph.MOON to FrostTone.NEUTRAL
    else -> Glyph.HISTORY to FrostTone.ICE
}

private fun prettyType(t: String) = when (t) {
    "NIGHT_START" -> "🌙 Night Lock started"
    "WOKE_UP" -> "☀️ Woke up"
    "SLEEP" -> "🌙 Slept"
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
    LoosenCore.TYPE -> "🔓 Rule loosened at night"
    "BONUS" -> "🎁 Bonus hour used"
    "SKIP" -> "🎟️ Skip pass used"
    "EXAM" -> "📖 Exam night asked"
    "REQUEST_OK" -> "✅ Request approved"
    "REQUEST_NO" -> "❌ Request declined"
    "REWARD" -> "🏆 Reward"
    "STUDY_START" -> "📚 Study started"
    "STUDY_DONE" -> "✅ Study session complete"
    "STUDY_BREAK" -> "☕ Study break"
    "STUDY_RESUME" -> "📚 Study resumed"
    "STUDY_STOP" -> "⏹️ Study stopped early"
    "WORKOUT_START" -> "💪 Workout started"
    "WORKOUT" -> "💪 Workout complete"
    "COLLEGE_IN" -> "🎓 At college"
    "COLLEGE_OFF" -> "🎓 No college today"
    "COLLEGE_BACK" -> "🎓 College is on after all"
    "COLLEGE_SET" -> "📍 College spot saved"
    "CALL_BLOCKED" -> "📵 Call blocked"
    "RESTORE" -> "☁️ Restored from backup"
    "RESTORE_ON" -> "☁️ Restored routines turned on"
    "RESTORE_SKIP" -> "☁️ Restored routines not used"
    "CALL_EMERGENCY" -> "🚨 Emergency call let through"
    "FITNESS" -> "🏋️ Fitness test"
    "UNLINK" -> "🔗 Unlinked"
    "EXTRA_TIME" -> "⏳ Extra time from partner"
    "EXTRA_GIVEN" -> "⏳ Extra time given"
    "MORE_OK" -> "⏳ More time approved"
    "MORE_NO" -> "❌ More time declined"
    "ALARMS_ON" -> "⏰ Alarms on"
    "ALARMS_OFF" -> "⏰ Alarms off"
    "ALARM_SET" -> "⏰ Alarm set"
    "ALARM_ON" -> "⏰ Alarm turned on"
    "ALARM_OFF" -> "⏰ Alarm turned off"
    "ALARM_DELETED" -> "⏰ Alarm deleted"
    "ALARM_RANG" -> "⏰ Alarm rang"
    "WAKE_ALARM_SET" -> "⏰ Wake alarm changed"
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
    "GREY_OFF" -> "🎨 Black & white removed"
    "EXPORT" -> "📦 Data exported"
    "BACKUP_SERVER" -> "🗄️ Server backups"
    "GUARD_GAP" -> "⚠️ Guard wasn't running"
    "APP_SHARE_ALL" -> "👥 Sharing all app time"
    "APP_LOCKS_ON" -> "🔒 App locks shared with partner"
    "APP_LOCKS_EDIT" -> "🔒 Apps your partner can lock changed"
    "APP_LOCKS_OFF" -> "🔒 App locks no longer shared"
    "PARTNER_LOCKS" -> "🔒 Partner changed app locks"
    "PARTNER_LOCKS_NO" -> "🔒 Partner's app lock change not applied"
    "PARTNER_NIGHT" -> "🌙 Partner changed your Night Lock"
    "PARTNER_NIGHT_NO" -> "🌙 Partner's Night Lock change not applied"
    "NIGHT_TONIGHT" -> "🌙 Tonight's Night Lock changed"
    "NIGHT_PLAN" -> "🌙 Night Lock schedule changed"
    else -> t
}
