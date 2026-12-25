package com.dedoom.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp

/** Now and next (from the droplet): all that runs now or comes up within a day. */
@Composable
fun NextPage(bottom: Dp, go: (LiveNow.Go) -> Unit) {
    val c = LocalContext.current
    val coming = rememberComing()
    val slow = rememberTicker(SLOW_TICK_MS)
    val now = remember(slow, coming, LiveNow.beat.intValue, WorkoutService.type, WorkoutService.count) {
        // What Home's Your day counts as due comes before something else at the same time.
        LiveNow.all(c, (ComingUp.due(c) + coming).sortedBy { it.at })
    }
    PageColumn(bottom) {
        if (now.isEmpty()) TideNote("Nothing runs now or comes up in the next 24 hours.")
        else TideGroup("Next 24 hours") {
            now.forEachIndexed { i, x ->
                if (i > 0) TideDivider()
                TideRow(x.title, subtitle = x.text.ifEmpty { null }, onClick = { go(x.go) }, onClickLabel = "Open") {
                    Text(
                        x.count?.let { "$it ${x.unit}" } ?: if (x.paused) "${Night.fmtWait(x.still)} left" else UserAlarmCore.ringsIn(Night.now(), Night.fromMillis(x.endsAt)),
                        style = MaterialTheme.typography.labelLarge, color = if (x.live) Pal.greenInk else Pal.dim,
                    )
                }
            }
        }
    }
}

/** What is coming up, read again after a change and every 15 seconds. */
@Composable
internal fun rememberComing(): List<Coming> {
    val c = LocalContext.current
    val tick = rememberTicker(15_000)
    return remember(
        tick, LiveNow.beat.intValue, Alarms.version.intValue, Schedule.version.intValue, DayPlan.version.intValue,
        NightShare.version.intValue, Controls.version.intValue, Sync.version.intValue,
    ) { ComingUp.list(c) }
}
