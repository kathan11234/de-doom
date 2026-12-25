@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.exp

/*
 * Partner link (Dec 2026 redesign). You and Partner with a line between them:
 *   not linked   - the line is dotted and still; Join your partner / Create a code.
 *   waiting      - a code is set but nothing has come from the partner yet ([linkState] WAITING): a soft
 *                  pulse travels along the dots, and the code stays on screen with Copy.
 *   linked       - the partner's state has arrived on this link. The line turns solid with a small
 *                  settling bounce (only when that happens while the page is open). It stays "Linked"
 *                  while either phone is offline: last sync just gets older.
 * Pairing is the existing logic (Link.newCode / normalize / setCode, Sync.start / changed / unlink); only
 * the page changed. Join your partner is its own page (Page.LINK_JOIN), so Back, the wallpaper and both
 * pills work as on every other page.
 */

@Composable
fun LinkPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(3_000)
    val state = linkState(c)
    val code = Link.code(c)
    var confirmUnlink by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }

    PageColumn(bottom) {
        Column(
            Modifier
                .fillMaxWidth()
                .liquidGlass(Corners.hero)
                .animateContentSize(tween(Motion.SWAP + 40, easing = Motion.Settle))
                .padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PairLine(state)
            when (state) {
                LinkState.NONE -> {
                    HeroTitle("Not linked yet")
                    HeroText("Link with your partner to see each other's day and answer each other's requests. They also get your Activity and Logs of the last week, even from before linking.")
                    HeroText("Being linked lets your partner change your Night Lock, alarms and routines. You can turn areas off in Permissions. App rules and limits stay yours until you turn on Allow app locks.")
                    if (Link.server(c).isBlank()) HeroText("First enter the server address below (same on both phones).")
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TideButton("Join your partner", Modifier.fillMaxWidth(), onClickLabel = "Enter your partner's code") { open(Page.LINK_JOIN) }
                        TideButton("Create a code", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY, onClickLabel = "Create a code for your partner") {
                            Link.setCode(c, Link.newCode())
                            Sync.start(c)
                            Sync.changed(c)
                        }
                    }
                }
                LinkState.WAITING -> {
                    HeroTitle("Waiting for partner")
                    HeroText("Linking finishes when your partner's phone connects with this code. If they don't have it yet, send it to them: on their phone, Partner (top right) › Link partner › Join your partner.")
                    CodePanel(code)
                    NoteSlot(Sync.lastError, Pal.attention)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TideButton("Share", style = TideButtonStyle.SECONDARY, onClickLabel = "Share the code") { shareCode(c, code) }
                        TideButton("Cancel", style = TideButtonStyle.QUIET, onClickLabel = "Cancel this code") { confirmCancel = true }
                    }
                }
                LinkState.LINKED -> {
                    FrostBadge("Linked", FrostTone.DONE, glyph = Glyph.CHECK)
                }
            }
        }

        if (state == LinkState.LINKED) {
            val last = Sync.lastSync(c)
            val stale = AppTimeView.stale(last, Clock.ms())
            val err = Sync.lastError
            TideGroup(null) {
                TideInfoRow("Partner", Sync.partnerName(c))
                TideDivider()
                TideInfoRow(
                    "Last sync",
                    ago(last),
                    valueColor = if (stale || err.isNotEmpty()) Pal.attention else Pal.text,
                    // Offline is not unlinked: say so, so an old time never reads as a broken link.
                    note = when {
                        err == SyncFail.NO_INTERNET -> "$err You're still linked; this catches up once you're back online."
                        err.isNotEmpty() -> err
                        stale -> "Your partner's phone hasn't synced lately, maybe offline or asleep. You're still linked."
                        else -> null
                    },
                )
                TideDivider()
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Link code", style = MaterialTheme.typography.labelLarge, color = Pal.dim)
                    CodePanel(code)
                }
                TideButtons {
                    TideButton("Send now", style = TideButtonStyle.SECONDARY) {
                        Sync.sendNow(c) { ok -> shortToast(c, if (ok) "Sent" else Sync.lastError.ifEmpty { "Couldn't send. Try again." }) }
                    }
                    TideButton("Unlink", style = TideButtonStyle.SECONDARY) { confirmUnlink = true }
                }
            }
            if (Rules.practiceUntil(c) == Long.MAX_VALUE) TideNote("Practice week starts when your partner joins: breaks are recorded but carry no penalty.")
            else if (Rules.inPractice(c)) TideNote("Practice week until ${Night.fmtDayTime(Night.fromMillis(Rules.practiceUntil(c)))}: breaks are recorded but carry no penalty.")
        }

        YourDetails(code)

        // The server address is built into the app; only a debug build, or a build made without one
        // (dedoom.noServer), shows the editor. A saved address is still used (Link.server).
        if (Link.serverEditable) ServerCard()
    }

    if (confirmUnlink) {
        GlassAlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text("Unlink?") },
            text = {
                val known = remember { AppHistory.partnerId(c) != null }
                Text(
                    "Your partner stops seeing your day and isn't told. App locks and partner controls stop too. Agree on this together first.\n\n" +
                        "App time you shared stays hidden after that. It comes back only if you link with this partner again and turn sharing on: " +
                        if (known) "any code works while you're both signed in to the same accounts as now." else "use the same code then.",
                )
            },
            confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { Sync.unlink(c); confirmUnlink = false; Store.log(c, "UNLINK", "Unlinked from partner") }) { Text("Unlink") } },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmUnlink = false }) { Text("Cancel") } },
        )
    }
    if (confirmCancel) {
        GlassAlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Cancel this code?") },
            text = { Text("This phone stops waiting for it. You can join your partner or create a new code afterwards.") },
            confirmButton = {
                GlassTextButton(style = TideButtonStyle.DANGER, onClick = {
                    confirmCancel = false
                    // Answered meanwhile: then it's a real link, and only Unlink ends it.
                    if (linkState(c) == LinkState.WAITING) {
                        Sync.unlink(c, unanswered = true)
                        Store.logTech(c, "LINK_CANCEL", "Cancelled a partner code nobody had answered")
                    }
                }) { Text("Cancel code") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmCancel = false }) { Text("Keep waiting") } },
        )
    }
}

/** Join your partner: type or paste their code, then Join. Back returns to Partner link. */
@Composable
fun LinkJoinPage(bottom: Dp, back: () -> Unit) {
    val c = LocalContext.current
    var entered by rememberSaveable { mutableStateOf("") }
    // Errors show from the first Join (or Paste) on, then follow the typing.
    var tried by rememberSaveable { mutableStateOf(false) }
    val problem = LinkCode.problem(entered)
    val join = {
        tried = true
        val code = LinkCode.normalize(entered)
        if (code != null && !Link.paired(c)) {
            Link.setCode(c, code)
            Sync.start(c)
            Sync.changed(c)
            entered = ""
            tried = false
            back()
        }
    }

    PageColumn(bottom) {
        Column(
            Modifier
                .fillMaxWidth()
                .liquidGlass(Corners.hero)
                .padding(horizontal = 22.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (Link.paired(c)) {
                // Opened again from a restored page stack after linking: nothing to join.
                HeroTitle("This phone already has a link", center = false)
                HeroText("Go back to Partner link to see it.", center = false)
                TideButton("Back", style = TideButtonStyle.SECONDARY) { back() }
                return@Column
            }
            HeroTitle("Enter your partner's code", center = false)
            HeroText("Your partner finds it on their phone: Partner › Link partner › Create a code. Dashes, spaces and capitals don't matter.", center = false)
            CodeField(entered, { entered = it.take(40) }, onDone = join)
            NoteSlot(if (tried && problem != null) LinkCode.message(problem) else "", Pal.bad)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TideButton("Paste", style = TideButtonStyle.SECONDARY, onClickLabel = "Paste the code") {
                    val text = pasteText(c)
                    if (text != null) {
                        entered = text.trim().take(40)
                        tried = true
                    } else shortToast(c, "Nothing to paste")
                }
                TideButton("Join", Modifier.weight(1f), onClickLabel = "Join your partner") { join() }
            }
        }
    }
}

// ---------------- the pair and the line ----------------

/**
 * You and Partner, with the line between them: dotted and still (not linked), dotted with a travelling
 * pulse (waiting), solid (linked). The bounce plays only when the link is confirmed while shown; with
 * reduced motion there is no pulse and no bounce.
 */
@Composable
private fun PairLine(state: LinkState) {
    val reduce = rememberReducedMotion()
    val linked = state == LinkState.LINKED
    val solid = remember { Animatable(if (linked) 1f else 0f) }
    val sag = remember { Animatable(0f) }
    var seen by remember { mutableStateOf(state) }
    LaunchedEffect(state, reduce) {
        val from = seen
        seen = state
        when {
            !linked -> { solid.snapTo(0f); sag.snapTo(0f) }
            from == LinkState.LINKED || reduce -> { solid.snapTo(1f); sag.snapTo(0f) }
            else -> {
                // Confirmed while watching: the dots join into a line that dips a little and settles.
                sag.snapTo(1f)
                launch { solid.animateTo(1f, tween(280, easing = Motion.Settle)) }
                sag.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 260f))
            }
        }
    }
    val pulse: State<Float>? = if (state == LinkState.WAITING && !reduce) {
        rememberInfiniteTransition(label = "linkPulse").animateFloat(
            0f, 1f, infiniteRepeatable(tween(2000, easing = LinearEasing)), label = "linkPulseAt",
        )
    } else null

    val say = when (state) {
        LinkState.NONE -> "You and your partner: not linked"
        LinkState.WAITING -> "You and your partner: waiting for your partner"
        LinkState.LINKED -> "You and your partner: linked"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp)
            .clearAndSetSemantics { contentDescription = say; liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.Top,
    ) {
        PairFace("You", FrostTone.ICE, faint = false)
        Canvas(Modifier.weight(1f).height(48.dp).padding(horizontal = 8.dp)) {
            val w = size.width
            val y = size.height / 2
            val s = solid.value
            val dip = sag.value * 7.dp.toPx()
            val dim = Pal.dim
            val green = Pal.greenInk
            // Dip along the line: 0 at the ends, [dip] in the middle.
            fun yAt(x: Float): Float { val t = if (w > 0f) x / w else 0f; return y + dip * 4f * t * (1f - t) }
            if (s < 1f) {
                val gap = 9.dp.toPx()
                val n = maxOf(2, (w / gap).toInt())
                val step = w / n
                val r = 1.8.dp.toPx()
                val spread = maxOf(18.dp.toPx(), w * 0.14f)
                // The pulse runs a little past both ends, so it fades in and out at the faces.
                val at = pulse?.value?.let { it * (w + 2 * spread) - spread }
                for (i in 0..n) {
                    val x = i * step
                    val k = at?.let { val d = (x - it) / spread; exp(-d * d) } ?: 0f
                    val col = lerp(dim.copy(alpha = 0.5f), green, k)
                    drawCircle(col.copy(alpha = col.alpha * (1f - s)), radius = r * (1f + 0.8f * k), center = Offset(x, yAt(x)))
                }
                if (at != null) drawCircle(green.copy(alpha = 0.14f * (1f - s)), radius = 10.dp.toPx(), center = Offset(at.coerceIn(0f, w), y))
            }
            if (s > 0f) {
                // A quadratic through (w/2, y + dip) needs its control point at twice the dip.
                val path = Path().apply { moveTo(0f, y); quadraticTo(w / 2, y + 2 * dip, w, y) }
                drawPath(path, green.copy(alpha = s), style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        PairFace("Partner", if (linked) FrostTone.DONE else FrostTone.ICE, faint = state == LinkState.NONE)
    }
}

@Composable
private fun PairFace(label: String, tone: FrostTone, faint: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(48.dp).frostFace(CircleShape, tone), contentAlignment = Alignment.Center) {
            FrostIcon(Glyph.PERSON, size = 22.dp, ink = if (faint) tone.ink.copy(alpha = 0.55f) else tone.ink)
        }
        Text(label, style = MaterialTheme.typography.labelLarge, color = Pal.dim)
    }
}

// ---------------- pieces ----------------

@Composable
private fun HeroTitle(text: String, center: Boolean = true) {
    Text(
        text,
        Modifier.fillMaxWidth().semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        color = Pal.text,
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
    )
}

@Composable
private fun HeroText(text: String, center: Boolean = true) {
    Text(
        text,
        Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium,
        color = Pal.dim,
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
    )
}

/** The code on smoked glass, with Copy beside it. Shown in fours; Copy gives the plain code. */
@Composable
private fun CodePanel(code: String) {
    val c = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .frostFace(RoundedCornerShape(18.dp), FrostTone.SMOKE)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val measurer = rememberTextMeasurer()
        BoxWithConstraints(Modifier.weight(1f)) {
            val pretty = LinkCode.pretty(code)
            // The largest size up to 18 sp that keeps the code on one line, measured (a 360 dp phone wrapped
            // it at 18 sp, and an estimate of the glyph width cut off the last letter). With a very large
            // font, two lines of two groups each, never a group cut off.
            val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            fun fit(t: String) = constraints.maxWidth.toFloat() / measurer.measure(t, style, softWrap = false, maxLines = 1).size.width.coerceAtLeast(1)
            val whole = fit(pretty)
            val one = whole * 18f >= 13f || pretty.length < 10
            // A little under the exact fit, for rounding.
            val size = 18f * minOf(1f, if (one) whole else fit(pretty.substring(0, 9))) * 0.97f
            Text(
                if (one) pretty else pretty.substring(0, 9) + "\n" + pretty.substring(10),
                // Read out one character at a time.
                Modifier.semantics { contentDescription = "Code " + code.toList().joinToString(" ") },
                fontFamily = FontFamily.Monospace,
                fontSize = size.sp,
                fontWeight = FontWeight.SemiBold,
                color = Pal.text,
                softWrap = false,
                maxLines = 2,
            )
        }
        TideButton("Copy", style = TideButtonStyle.SECONDARY, onClickLabel = "Copy the code") { copyCode(c, code) }
    }
}

/** The code input: smoked glass, monospace, capitals, no autocorrect. */
@Composable
private fun CodeField(value: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .frostFace(Corners.field, FrostTone.SMOKE)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val style = MaterialTheme.typography.bodyLarge.copy(color = Pal.text, fontFamily = FontFamily.Monospace, fontSize = 18.sp)
        if (value.isEmpty()) Text("XXXX-XXXX-XXXX-XXXX", style = style, color = Pal.dim.copy(alpha = 0.6f), modifier = Modifier.clearAndSetSemantics {})
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Pal.green),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Your partner's code" },
        )
    }
}

/** Saves (and sends) [value] once typing pauses, or when the page closes, instead of on every letter. */
@Composable
private fun SaveTyped(value: String, save: (String) -> Unit) {
    val saved = remember { arrayOf(value) }
    val now by rememberUpdatedState(value)
    val run by rememberUpdatedState(save)
    fun flush() { if (saved[0] != now) { saved[0] = now; run(now) } }
    LaunchedEffect(value) { delay(600); flush() }
    DisposableEffect(Unit) { onDispose { flush() } }
}

/** Name, phone and partner nickname: unchanged from the earlier page. Keyed by [code] so a new link starts fresh. */
@Composable
private fun YourDetails(code: String) {
    val c = LocalContext.current
    var name by remember { mutableStateOf(Db.myName(c).let { if (it == "Me") "" else it }) }
    var phone by remember { mutableStateOf(Db.myPhone(c)) }
    var nick by remember(code) { mutableStateOf(Db.partnerNick(c)) }
    SaveTyped(name) { Db.setStr(c, "my_name", it.trim().ifEmpty { "Me" }); Sync.changed(c) }
    SaveTyped(phone) { Db.setStr(c, "my_phone", it.trim()); Sync.changed(c) }
    // A name typed for one partner is never saved for the next.
    key(code) { SaveTyped(nick) { if (Link.code(c) == code) { Db.setStr(c, "partner_nick", it.trim()); Sync.changed(c) } } }
    TideGroup("You") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                name, { name = it.take(30) },
                label = { Text("Your name (shown to your partner)") }, singleLine = true,
                shape = Corners.field, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                phone, { phone = it.filter { ch -> ch.isDigit() || ch == '+' || ch == ' ' }.take(20) },
                label = { Text("Your phone number") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                supportingText = { Text("Only used by your partner's phone, for the “no calls” penalty.") },
                shape = Corners.field, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                nick, { nick = it.take(30) },
                label = { Text("Partner nickname") }, singleLine = true,
                shape = Corners.field, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ServerCard() {
    val c = LocalContext.current
    var server by remember { mutableStateOf(Link.server(c)) }
    TideGroup("Server") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                server, { server = it.trim() },
                label = { Text("Server address") }, singleLine = true,
                shape = Corners.field, modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TideButton("Save", style = TideButtonStyle.SECONDARY) { Link.setServer(c, server); shortToast(c, "Saved") }
                TideButton("Default", style = TideButtonStyle.SECONDARY) { server = Link.DEFAULT_SERVER; Link.setServer(c, server) }
            }
        }
    }
}

// ---------------- clipboard and sharing ----------------

/** The plain code, exactly as stored: no dashes, spaces or label. */
private fun copyCode(c: Context, code: String) {
    val cm = c.getSystemService(ClipboardManager::class.java) ?: return
    // Marked as private, so the clipboard preview doesn't show it (the key's name works before Android 13 too).
    cm.setPrimaryClip(ClipData.newPlainText("de-doom partner code", code).apply {
        description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    })
    // Android 13 and later confirm a copy on screen themselves.
    if (Build.VERSION.SDK_INT < 33) shortToast(c, "Code copied")
}

private fun shareCode(c: Context, code: String) {
    c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code), null))
}

private fun pasteText(c: Context): String? {
    val cm = c.getSystemService(ClipboardManager::class.java) ?: return null
    return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c)?.toString()?.takeIf { it.isNotBlank() }
}

private fun shortToast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_SHORT).show()
