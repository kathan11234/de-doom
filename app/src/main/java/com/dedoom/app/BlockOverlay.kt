package com.dedoom.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Browser
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.graphics.BlurMaskFilter
import android.graphics.RectF
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.content.Intent
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.widget.ImageView
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * The lock screen you see instead of a locked app. It is drawn by the lock guard as an
 * accessibility overlay, because some phones (OnePlus, Android 17) silently refuse to open
 * an app screen from the background.
 *
 * It says when the lock lifts and offers (words in LockScreen.kt) a 5-minute peek every 20 minutes for a used-up
 * daily limit (no approval), asking the partner for more time (stays locked until approved), and an emergency
 * unlock (needs a reason, opens now, reviewed later). Plain views; the buttons are glass (OverlayGlass) and give a
 * small press, nothing else moves.
 *
 * Android draws it above everything, the phone's own lock screen, calls and alarms included, so it leaves by itself
 * (0.6.1, [GuardCore.away]): display off, Back, Home, a call, an alarm, or another app in front. The locked app was
 * already sent away, and it locks again when opened.
 *
 * [onNewTab]: a fresh tab opens in this browser, so its old address must not be judged for a moment.
 * [onClosed]: look again at what is on screen.
 */
class BlockOverlay(
    private val service: AccessibilityService,
    private val onNewTab: (String) -> Unit = {},
    private val onClosed: () -> Unit = {},
) {
    companion object {
        @Volatile private var up: BlockOverlay? = null

        /** A call is coming in: the lock screen goes at once. From any thread. */
        fun stepAside() { up?.let { o -> o.handler.post { o.hide() } } }

        /** Where "Open a new tab" goes. */
        private const val NEW_TAB = "https://www.google.com"
        private const val RECHECK_MS = 2_000L
        private const val CLOSE_DIALOGS = "android.intent.action.CLOSE_SYSTEM_DIALOGS"
        private const val RED = 0xFFF29A8A.toInt()

        // Space Glass: navy glass card over the Smoked Ice loop (LockBackdrop), thin icy edge.
        private const val CARD = 0xD8101C30.toInt()
        private const val TEXT = 0xFFF1F5FB.toInt()
        private const val DIM = 0xFFB5C2D3.toInt()
        private const val MINT = 0xFF7EF2C8.toInt()
        private const val ACCENT = 0xFF7FD8E6.toInt()
        private const val EDGE = 0x57CFE6FF
        private const val VEIL = 0x4D050A12
    }

    private val wm = service.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private val dp = service.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    /** Lines that count down while the lock screen is up (peek, Quick Peek). */
    private val live = mutableListOf<() -> Unit>()
    private var recheckAt = 0L
    private val tick = object : Runnable {
        override fun run() {
            if (view == null) return
            live.toList().forEach { it() }
            watch()
            if (view == null) return
            if (SystemClock.elapsedRealtime() >= recheckAt) recheck()
            handler.postDelayed(this, 1000)
        }
    }

    val showing get() = view != null

    private enum class Pane { LOCK, ASK, SOS, OPEN }

    /** What is locked: an app, or with [url] a website in the browser [pkg]. */
    private class Shown(val pkg: String, val label: String, val v: Verdict, val url: String?)

    private var shown: Shown? = null
    private var pane = Pane.LOCK
    private var shownAt = 0L
    private var homeAt = 0L
    /** The emergency reason typed so far, kept while the lock screen is up. */
    private var draft = ""

    /** The lock screen for this app (or for a website in it) is already up. */
    fun isFor(pkg: String) = view != null && shown?.pkg == pkg

    /** The guard just went to the home screen itself: that is not the person leaving. */
    fun wentHome() { homeAt = SystemClock.elapsedRealtime() }

    /** False when the phone needs its screen (a call, an alarm, its own lock screen): then nothing is shown. */
    fun show(pkg: String, label: String, v: Verdict, url: String? = null): Boolean {
        if (phone().busy) {
            hide()
            return false
        }
        draft = ""
        shownAt = SystemClock.elapsedRealtime()
        showLock(Shown(pkg, label, v, url))
        return view != null
    }

    // ---------------- getting out of the way ----------------

    private fun phone(): GuardCore.Phone {
        val audio = service.getSystemService(AudioManager::class.java)
        return GuardCore.Phone(
            screenOn = service.getSystemService(PowerManager::class.java).isInteractive,
            locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked,
            // Every mode above "normal" is a call that rings, runs or is being screened.
            call = runCatching { audio.mode > AudioManager.MODE_NORMAL }.getOrDefault(false),
            ringing = runCatching {
                audio.activePlaybackConfigurations.any {
                    it.audioAttributes.usage == AudioAttributes.USAGE_ALARM || it.audioAttributes.usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE
                }
            }.getOrDefault(false),
        )
    }

    /** The app windows on screen now, topmost first. This lock screen isn't one of them. */
    private fun appWindows(): List<GuardCore.Win> = runCatching { service.windows }.getOrNull().orEmpty()
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { w ->
            runCatching { w.root?.packageName?.toString() }.getOrNull()?.let { GuardCore.Win(it, w.isActive || w.isFocused, w.isInPictureInPictureMode) }
        }

    /** The locked app itself, the home screen, the system and the keyboard: they may be behind the lock screen. */
    private fun ignored(pkg: String): Set<String> = Usage.notCounted(service) - service.packageName + pkg

    private fun watch() {
        val s = shown ?: return
        if (view == null) return
        if (GuardCore.away(phone(), SystemClock.elapsedRealtime() - shownAt, appWindows(), ignored(s.pkg))) hide()
    }

    /** A window of [pkg] came up. A real screen of another app (or of de-doom: its alarm, its wake check) closes this one. */
    fun onWindow(pkg: String, cls: String?) {
        val s = shown ?: return
        if (view == null || cls == null || pkg in ignored(s.pkg)) return
        if (SystemClock.elapsedRealtime() - shownAt < GuardCore.SETTLE_MS) return
        if (runCatching { service.packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.isSuccess) hide()
    }

    private val leave = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> hide()
                CLOSE_DIALOGS ->
                    if (i.getStringExtra("reason") == "homekey" && SystemClock.elapsedRealtime() - homeAt >= GuardCore.SETTLE_MS) hide()
            }
        }
    }
    private val sound = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) = watch()
    }
    private var mode: Any? = null
    private var listening = false

    private fun listen(on: Boolean) {
        if (listening == on) return
        listening = on
        up = if (on) this else null
        val audio = service.getSystemService(AudioManager::class.java)
        runCatching {
            if (on) {
                val f = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(CLOSE_DIALOGS) }
                if (Build.VERSION.SDK_INT >= 33) service.registerReceiver(leave, f, Context.RECEIVER_NOT_EXPORTED) else service.registerReceiver(leave, f)
            } else service.unregisterReceiver(leave)
        }
        runCatching { if (on) audio.registerAudioPlaybackCallback(sound, handler) else audio.unregisterAudioPlaybackCallback(sound) }
        if (Build.VERSION.SDK_INT >= 31) runCatching {
            if (on) AudioManager.OnModeChangedListener { watch() }.let { audio.addOnModeChangedListener(service.mainExecutor, it); mode = it }
            else (mode as? AudioManager.OnModeChangedListener)?.let { audio.removeOnModeChangedListener(it) }
        }
        // A call on a silent phone makes no sound: only while this is up, the guard also hears that a notification of
        // the kind "call" or "alarm" came (GuardService). Its text is never read.
        runCatching {
            val n = AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
            service.serviceInfo = service.serviceInfo.apply { eventTypes = if (on) eventTypes or n else eventTypes and n.inv() }
        }
    }

    // ---------------- still locked? ----------------

    private fun blocker(s: Shown, limits: Boolean = true): Verdict? =
        Locks.appBlocked(service, s.pkg, limits) ?: s.url?.let { Locks.urlBlocked(service, it, limits)?.second }

    /** Approved time, a lock that ended or another reason shows by itself, within 2 seconds. */
    private fun recheck() {
        recheckAt = SystemClock.elapsedRealtime() + RECHECK_MS
        val s = shown ?: return
        val now = blocker(s)
        when {
            now == null -> if (pane != Pane.OPEN) showOpen(s)
            pane == Pane.OPEN || (pane == Pane.LOCK && !GuardCore.sameLock(now, s.v)) -> showLock(Shown(s.pkg, s.label, now, s.url))
        }
    }

    /** From a form back to the lock screen, or to "Open now" when nothing locks it any more. */
    private fun back() {
        val s = shown ?: return hide()
        val now = blocker(s) ?: return showOpen(s)
        showLock(Shown(s.pkg, s.label, if (GuardCore.sameLock(now, s.v)) s.v else now, s.url))
    }

    private fun showOpen(s: Shown) {
        live.clear()
        val root = column()
        val app = Limits.appLabel(service, s.pkg)
        root.addView(text("Open now", 24f, TEXT, bold = true))
        val line = text("", 16f, DIM)
        fun refresh() { line.text = "${s.label}\n${LockCopy.openBecause(service, s.pkg)}" }
        refresh()
        live += ::refresh
        root.addView(line)
        root.addView(space(16))
        root.addView(button("Open $app", filled = true) { hide(); open(s.pkg) })
        root.addView(button("OK, close", filled = false, quiet = true) { hide() })
        put(root, Pane.OPEN)
    }

    private fun showLock(s: Shown) {
        shown = s
        live.clear()
        val pkg = s.pkg
        val label = s.label
        val v = s.v
        val root = column()

        val (icon, why) = LockCopy.why(service, v)
        if (v.why == Why.NIGHT) {
            // Night lock: frosted moon, the state, which app and how it is locked, then when it lifts.
            // Drawn in a box larger than its 104 dp slot so the glow isn't cut off square; the margins keep the slot.
            root.addView(MoonView(service), LinearLayout.LayoutParams(px(MoonView.BOX), px(MoonView.BOX)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                val spill = (MoonView.BOX - MoonView.SLOT) / 2
                topMargin = -px(spill)
                bottomMargin = px(4) - px(spill)
            })
            root.addView(text("Night Lock is on", 28f, TEXT, bold = true))
            root.addView(space(6))
            root.addView(appChip(pkg, "$label · ${LockShareCore.title(v.mode)}"), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.CENTER_HORIZONTAL })
            root.addView(space(6))
            LockCopy.reset(service, v)?.let { first ->
                val line = text(first, 15f, DIM)
                if (Night.testing(service)) live += { LockCopy.reset(service, v)?.let { line.text = it } }
                root.addView(line)
            }
        } else {
            root.addView(text(icon, 48f))
            root.addView(text("$label is locked", 24f, TEXT, bold = true))
            root.addView(text(why, 16f, DIM))
            LockCopy.reset(service, v)?.let { root.addView(text(it, 16f, TEXT)) }
        }
        root.addView(space(16))

        val card = card()
        // Only the site is locked, not the browser: the way to another page, since the browser reopens this one.
        if (s.url != null && Locks.appBlocked(service, pkg) == null && Locks.urlBlocked(service, NEW_TAB) == null) {
            card.addView(button("Open a new tab", filled = false) { newTab(pkg) })
        }
        when (v.why) {
            Why.LIMIT -> {
                // 5-minute peek every 20 minutes, no approval needed.
                val peekBtn = button("", filled = true)
                val peekLine = text("", 14f, DIM)
                fun refreshPeek() {
                    // A peek lifts only the limit: none is offered while something else locks it too.
                    val (can, line) = blocker(s, limits = false)?.let { false to LockCopy.also(it) } ?: LockCopy.peek(service)
                    peekBtn.visibility = if (can) View.VISIBLE else View.GONE
                    peekBtn.text = line
                    peekLine.visibility = if (can) View.GONE else View.VISIBLE
                    peekLine.text = line
                }
                val limited = v.target.ifEmpty { pkg }
                peekBtn.setOnClickListener {
                    if (blocker(s, limits = false) == null && Limits.startPeek(service, limited)) {
                        hide()
                        open(pkg)
                    } else refreshPeek()
                }
                refreshPeek()
                live += ::refreshPeek
                card.addView(peekBtn)
                card.addView(peekLine)
                askMore(card, limited, Limits.appLabel(service, limited))
            }
            Why.NIGHT -> {
                if (v.mode == LockMode.SOFT) {
                    val passBtn = button("", filled = true)
                    val passLine = text("", 14f, ACCENT)
                    fun refreshPass() {
                        val (can, line) = LockCopy.pass(service)
                        passBtn.visibility = if (can) View.VISIBLE else View.GONE
                        passBtn.text = withGlyph(PLAY, MINT, true, line)
                        passLine.visibility = if (can) View.GONE else View.VISIBLE
                        passLine.text = line
                    }
                    passBtn.setOnClickListener {
                        if (Night.startPass(service)) {
                            hide()
                            Sync.changed(service)
                            open(pkg)
                        } else refreshPass()
                    }
                    refreshPass()
                    live += ::refreshPass
                    card.addView(passBtn)
                    card.addView(passLine)
                } else {
                    card.addView(text("Quick Peek doesn't open this one.", 14f, DIM))
                }
                // A test lock ends by itself in minutes: nothing to ask the partner for.
                if (!Night.testing(service)) askMore(card, Request.MORE_NIGHT, "Night Lock")
            }
            // A lock window: more time from the partner opens it, as it opens night locks.
            Why.WINDOW -> askMore(card, Request.MORE_NIGHT, LockCopy.WINDOW_LABEL)
            else -> {}
        }
        // Emergency unlock: on every lock screen. Needs a reason, opens now, reviewed later.
        card.addView(button("", filled = false) { showSos() }.apply {
            text = withGlyph(Glyph.SHIELD.d, TEXT, false, "Emergency unlock")
            contentDescription = "Emergency unlock"
        })
        card.addView(text(LockCopy.SOS_LINE, 13f, DIM))
        root.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        root.addView(space(16))
        root.addView(button("OK, close", filled = false, quiet = true) { hide() })
        put(root, Pane.LOCK)
    }

    private fun newTab(pkg: String) {
        onNewTab(pkg)
        hide()
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(NEW_TAB)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Browser.EXTRA_APPLICATION_ID, service.packageName).putExtra(Browser.EXTRA_CREATE_NEW_TAB, true)
        runCatching { service.startActivity(i) }.onFailure { open(pkg) }
    }

    /** "Ask for more time", or the waiting request. Locked either way until the partner approves. */
    private fun askMore(card: LinearLayout, target: String, label: String) {
        val pending = Limits.pendingMore(service, target)
        // Answered (or asked in de-doom) while this is up: the line and the button follow.
        live += { if (pane == Pane.LOCK && Limits.pendingMore(service, target)?.id != pending?.id) back() }
        when {
            pending != null -> card.addView(text(LockCopy.waitingLine(pending), 14f, ACCENT))
            !Link.paired(service) -> card.addView(text(LockCopy.NOT_LINKED, 13f, DIM))
            else -> card.addView(button("Ask for more time", filled = false) { showAsk(target, label) })
        }
    }

    /** Picks how many minutes to ask for. Sending changes nothing now: it stays locked until approved. */
    private fun showAsk(target: String, label: String) {
        live.clear()
        val root = column()
        var minutes = 15
        root.addView(text("Ask for more time", 24f, TEXT, bold = true))
        root.addView(text(LockCopy.askInfo(label), 15f, DIM))
        root.addView(space(12))
        val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        val choices = listOf(15, 30)
        val pills = choices.map { m ->
            button("$m min", filled = m == minutes, choice = true).also { b ->
                b.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (m != choices.last()) px(8) else 0 }
            }
        }
        fun refresh() = pills.forEachIndexed { i, b -> style(b, filled = choices[i] == minutes, choice = true) }
        pills.forEachIndexed { i, b ->
            b.setOnClickListener { minutes = choices[i]; refresh() }
            b.contentDescription = "${choices[i]} minutes"
            row.addView(b)
        }
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(space(10))
        root.addView(button("Send request", filled = true) {
            Rules.requestMoreTime(service, target, label, minutes)
            Toast.makeText(service, "Asked. Locked until approved.", Toast.LENGTH_SHORT).show()
            back()
        })
        root.addView(button("Back", filled = false, quiet = true) { back() })
        put(root, Pane.ASK)
    }

    /** The reason form for an emergency unlock, in place of the lock screen. */
    private fun showSos() {
        live.clear()
        // Top-aligned and compact, so the reason box and "Unlock now" stay above the keyboard.
        val root = column(top = true)
        var minutes = 15
        root.addView(text("Emergency unlock", 24f, TEXT, bold = true))
        root.addView(text(LockCopy.SOS_INFO, 15f, DIM))
        root.addView(space(12))
        val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        val choices = listOf(15, 30, 60)
        val pills = choices.map { m ->
            button("$m min", filled = m == minutes, choice = true).also { b ->
                b.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (m != 60) px(8) else 0 }
            }
        }
        fun refresh() = pills.forEachIndexed { i, b -> style(b, filled = choices[i] == minutes, choice = true) }
        pills.forEachIndexed { i, b ->
            b.setOnClickListener { minutes = choices[i]; refresh() }
            b.contentDescription = "${choices[i]} minutes"
            row.addView(b)
        }
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(space(10))
        val reason = EditText(service).apply {
            setText(draft)
            setSelection(draft.length)
            hint = "Reason (needed)"
            setHintTextColor(DIM)
            setTextColor(TEXT)
            textSize = 16f
            minLines = 2
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setColor(CARD)
                setStroke(px(1), DIM)
            }
            setPadding(px(16), px(12), px(16), px(12))
            contentDescription = "Reason for the emergency unlock"
        }
        root.addView(reason, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        // Android's own small message would lie behind this screen, so what is missing is said here.
        val missing = text("Write a short reason first.", 14f, RED).apply { visibility = View.GONE }
        root.addView(missing)
        root.addView(space(12))
        val unlock = button("Unlock now", filled = true) {
            val why = draft.trim()
            if (why.length < 3) {
                missing.visibility = View.VISIBLE
                return@button
            }
            val pkg = shown?.pkg.orEmpty()
            Rules.requestUnlock(service, why, minutes)
            hide()
            open(pkg)
        }
        fun ready() {
            val ok = draft.trim().length >= 3
            unlock.alpha = if (ok) 1f else 0.5f
            if (ok) missing.visibility = View.GONE
        }
        ready()
        reason.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) { draft = e?.toString().orEmpty(); ready() }
        })
        root.addView(unlock)
        root.addView(button("Back", filled = false, quiet = true) { back() })
        put(root, Pane.SOS, typing = true)
        reason.requestFocus()
        reason.postDelayed({
            service.getSystemService(InputMethodManager::class.java)?.showSoftInput(reason, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
    }

    private fun open(pkg: String) {
        if (pkg.isEmpty()) return
        service.packageManager.getLaunchIntentForPackage(pkg)?.let {
            runCatching { service.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun column(top: Boolean = false) = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        gravity = if (top) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        val p = px(24)
        setPadding(p, if (top) px(72) else p, p, p) // top: clear the status bar
    }

    /** A navy glass card for the choices: translucent fill and a thin icy edge. */
    private fun card() = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = px(24).toFloat()
            setColor(CARD)
            setStroke(px(1), EDGE)
        }
        setPadding(px(16), px(12), px(16), px(16))
    }

    /**
     * Full screen, scrollable (landscape and big text), swallowing touches so nothing underneath can be used.
     * Behind it, the Smoked Ice loop ([LockBackdrop]) under a light veil; it stops when the screen goes.
     * One window for as long as the lock screen is up: a form or a new state only swaps the content in it.
     */
    private fun put(content: LinearLayout, p: Pane, typing: Boolean = false) {
        pane = p
        val scroll = ScrollView(service).apply {
            isFillViewport = true
            isClickable = true
            addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            // Keep everything reachable above the keyboard (overlays are not resized for it).
            setOnApplyWindowInsetsListener { v, insets ->
                val bottom = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
                v.setPadding(0, 0, 0, bottom)
                insets
            }
        }
        val soft = if (typing) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        else WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        val match = FrameLayout.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        view?.let { screen ->
            if (!typing) service.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(screen.windowToken, 0)
            lp.softInputMode = soft
            runCatching { wm.updateViewLayout(screen, lp) }
            holder.removeAllViews()
            holder.addView(scroll, match)
            scroll.requestApplyInsets()
            return
        }
        lp.softInputMode = soft
        holder = FrameLayout(service).apply { addView(scroll, match) }
        val screen = LockRoot(service) { if (pane == Pane.LOCK || pane == Pane.OPEN) hide() else back() }.apply {
            addView(LockBackdrop.view(service), match)
            // A light veil, so the glass card and the words stay readable over the lighter corners.
            addView(View(service).apply { setBackgroundColor(VEIL) }, match)
            addView(holder, match)
        }
        runCatching {
            wm.addView(screen, lp)
            view = screen
        }
        if (view == null) return
        listen(true)
        recheckAt = SystemClock.elapsedRealtime() + RECHECK_MS
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
    }

    private var holder = FrameLayout(service)
    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    )

    fun hide() {
        handler.removeCallbacks(tick)
        live.clear()
        draft = ""
        shown = null
        val old = view ?: return
        view = null
        listen(false)
        runCatching { wm.removeView(old) }
        onClosed()
    }

    /** "[icon] Instagram · Locked at night" on a small iced pill. */
    private fun appChip(pkg: String, line: String) = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = px(22).toFloat()
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            colors = intArrayOf(0x37A4D2EB, 0x39446C87, 0xA2162E42.toInt())
            setStroke(px(1), 0x84A2C3D5.toInt())
        }
        setPadding(px(12), px(8), px(16), px(8))
        runCatching { service.packageManager.getApplicationIcon(pkg) }.getOrNull()?.let { d ->
            addView(ImageView(service).apply {
                setImageDrawable(d)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(px(24), px(24)).apply { marginEnd = px(10) })
        }
        addView(TextView(service).apply {
            text = line
            textSize = 16f
            setTextColor(TEXT)
        })
    }

    /** A small line or solid glyph in front of a button label, centred with the text. */
    private fun withGlyph(d: String, color: Int, solid: Boolean, label: String): CharSequence {
        val size = px(20)
        val g = GlyphDrawable(d, color, solid, px(2).toFloat()).apply { setBounds(0, 0, size, size) }
        return SpannableString("  $label").apply { setSpan(ImageSpan(g, ImageSpan.ALIGN_CENTER), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }

    private fun px(v: Int) = (v * dp).toInt()

    private fun space(h: Int) = View(service).apply {
        layoutParams = LinearLayout.LayoutParams(1, px(h))
    }

    private fun text(s: String, sizeSp: Float, color: Int = TEXT, bold: Boolean = false) =
        TextView(service).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, px(4), 0, px(4))
        }

    /**
     * [quiet]: a compact glass button for "close" and "back"; [choice]: one of a row of choices (the
     * chosen one is [filled]).
     */
    private fun button(s: String, filled: Boolean, quiet: Boolean = false, choice: Boolean = false, onClick: (() -> Unit)? = null) = Button(service).apply {
        text = s
        isAllCaps = false
        textSize = 16f
        style(this, filled, quiet, choice)
        // At least this high; a long label on a narrow phone or with large text makes it taller.
        minHeight = px(if (choice) 48 else 56)
        setPadding(paddingLeft, px(8), paddingRight, px(8))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = px(6) }
        onClick?.let { f -> setOnClickListener { f() } }
    }

    /**
     * The app's glass buttons (0.3.6), in the Start button's finish on the overlay's dark glass: see-through
     * veil, thin reflective rim, soft shadow and a small press with one short bounce. Main action: mint
     * words. Others: light words. A chosen option: a mint wash and mint words.
     */
    private fun style(b: Button, filled: Boolean, quiet: Boolean = false, choice: Boolean = false) {
        val kind = when {
            quiet -> OverlayGlass.Kind.QUIET
            choice && filled -> OverlayGlass.Kind.CHOSEN
            filled && !choice -> OverlayGlass.Kind.PRIMARY
            else -> OverlayGlass.Kind.SECONDARY
        }
        b.setTextColor(if (kind == OverlayGlass.Kind.PRIMARY || kind == OverlayGlass.Kind.CHOSEN) MINT else TEXT)
        b.typeface = Typeface.create(Typeface.DEFAULT, if (kind == OverlayGlass.Kind.PRIMARY || kind == OverlayGlass.Kind.CHOSEN) 600 else 500, false)
        b.background = OverlayGlass(dp, kind)
        b.stateListAnimator = pressBounce()
        if (choice) b.isSelected = filled
    }

    /** Pressed: a small compression; released: back with one short overshoot (as pressBounce in the app). */
    private fun pressBounce() = StateListAnimator().apply {
        fun scale(to: Float, ms: Long, interp: android.animation.TimeInterpolator) = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(null, View.SCALE_X, to),
                ObjectAnimator.ofFloat(null, View.SCALE_Y, to),
            )
            duration = ms
            interpolator = interp
        }
        addState(intArrayOf(android.R.attr.state_pressed), scale(0.94f, 90, DecelerateInterpolator()))
        addState(intArrayOf(), scale(1f, 260, OvershootInterpolator(2.4f)))
    }
}

/** The lock screen's window: Back closes it (or a form in it). Android 16 sends Back only to the newer callback. */
private class LockRoot(c: Context, private val onBack: () -> Unit) : FrameLayout(c) {
    private var callback: Any? = null

    init { isClickable = true }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) onBack()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            val cb = OnBackInvokedCallback { onBack() }
            findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
            callback = cb
        }
    }

    override fun onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            (callback as? OnBackInvokedCallback)?.let { findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(it) }
        }
        super.onDetachedFromWindow()
    }
}

/**
 * The lens glass finish for the overlay's native buttons, matching LiquidLens.kt's dark look: a smoked
 * veil (optionally washed in mint), the bright refracted band inside the edge, a soft shade toward the
 * bottom, the thin reflective rim with its diagonal glint, and a soft blurred shadow. The face is drawn a
 * little inside the button's bounds so the shadow fits and the layout stays the same; QUIET is compact.
 */
internal class OverlayGlass(private val dp: Float, private val kind: Kind) : Drawable() {
    enum class Kind { PRIMARY, SECONDARY, QUIET, CHOSEN }

    private val face = RectF()
    private val path = Path()
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66000000
        maskFilter = BlurMaskFilter(6f * dp, BlurMaskFilter.Blur.NORMAL)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2E7EF2C8 }
    private val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x66000000; strokeWidth = 1.5f * dp }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * dp }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * dp }
    private var alphaAll = 255

    override fun onBoundsChange(b: android.graphics.Rect) {
        val iy = when (kind) { Kind.QUIET -> 9f; else -> if (b.height() <= 50 * dp) 3f else 4f } * dp
        val ix = 2f * dp
        face.set(b.left + ix, b.top + iy, b.right - ix, b.bottom - iy)
        val r = face.height() / 2f
        path.reset()
        path.addRoundRect(face, r, r, Path.Direction.CW)
        val white = { a: Float -> (((a * 255).toInt().coerceIn(0, 255)) shl 24) or 0xFFFFFF }
        val veilTop = if (kind == Kind.QUIET) 0.10f else 0.13f
        val veilBottom = if (kind == Kind.QUIET) 0.05f else 0.07f
        fill.shader = LinearGradient(0f, face.top, 0f, face.bottom, white(veilTop), white(veilBottom), Shader.TileMode.CLAMP)
        val s = if (kind == Kind.QUIET) 0.8f else 1f
        band.shader = LinearGradient(
            face.left, face.top, face.right, face.bottom,
            intArrayOf(white(0.22f * s), white(0f), white(0f), white(0.12f * s)), floatArrayOf(0f, 0.42f, 0.72f, 1f), Shader.TileMode.CLAMP,
        )
        shade.shader = LinearGradient(
            0f, face.top, 0f, face.bottom,
            intArrayOf(0x00000000, 0x00000000, 0x38000000), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        glint.shader = LinearGradient(
            face.left, face.top, face.right, face.bottom,
            intArrayOf(white(0.35f), white(0f), white(0f)), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP,
        )
        rim.shader = LinearGradient(
            0f, face.top, 0f, face.bottom,
            intArrayOf(white(0.50f), white(0.14f), white(0.30f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        shadow.alpha = if (kind == Kind.QUIET) 0x38 else 0x66
    }

    override fun draw(canvas: Canvas) {
        if (face.isEmpty) return
        val save = if (alphaAll < 255) canvas.saveLayerAlpha(null, alphaAll) else canvas.save()
        // The shadow outside the face only: the glass itself is never darkened.
        canvas.save()
        canvas.clipOutPath(path)
        canvas.translate(0f, (if (kind == Kind.QUIET) 1.4f else 2.5f) * dp)
        canvas.drawPath(path, shadow)
        canvas.restore()
        canvas.save()
        canvas.clipPath(path)
        canvas.drawPath(path, fill)
        if (kind == Kind.CHOSEN) canvas.drawPath(path, tint)
        band.strokeWidth = 10f * dp; band.alpha = (0.30f * 255).toInt(); canvas.drawPath(path, band)
        band.strokeWidth = 4f * dp; band.alpha = (0.55f * 255).toInt(); canvas.drawPath(path, band)
        band.strokeWidth = 1.6f * dp; band.alpha = 255; canvas.drawPath(path, band)
        canvas.drawPath(path, shade)
        canvas.restore()
        canvas.drawPath(path, edge)
        canvas.drawPath(path, glint)
        canvas.drawPath(path, rim)
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) { alphaAll = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

private const val PLAY = "M8 5.5v13l10.5-6.5z"

/** A 24-unit path drawn as a stroke or a fill, for glyphs inside overlay buttons. */
private class GlyphDrawable(d: String, color: Int, solid: Boolean, private val strokePx: Float) : Drawable() {
    private val path = PathParser().parsePathString(d).toPath().asAndroidPath()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = if (solid) Paint.Style.FILL else Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(canvas: Canvas) {
        val k = bounds.width() / 24f
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(k, k)
        paint.strokeWidth = strokePx / k
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** The night lock's frosted crescent: pale glass face, icy rim, a soft blue glow. Decorative. */
private class MoonView(c: Context) : View(c) {
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xB8E2F3FF.toInt() }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x00000000 }
    private var moon = Path()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    companion object {
        /** The moon's place in the layout (dp) and the larger box it draws in, so its glow fits (dp). */
        const val SLOT = 104
        const val BOX = 160
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val r = minOf(w, h) * 0.36f * SLOT / BOX
        val cx = w / 2f
        val cy = h / 2f
        val disc = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        val bite = Path().apply { addCircle(cx + r * 0.52f, cy - r * 0.34f, r * 0.86f, Path.Direction.CW) }
        moon = Path().apply { op(disc, bite, Path.Op.DIFFERENCE) }
        body.shader = LinearGradient(cx - r, cy - r, cx + r * 0.4f, cy + r, intArrayOf(0xFFF3FAFF.toInt(), 0xFFB9CFE3.toInt(), 0xFF6E8AA6.toInt()), null, Shader.TileMode.CLAMP)
        rim.strokeWidth = r * 0.04f
        glow.setShadowLayer(r * 0.55f, 0f, 0f, 0x8890C8FF.toInt())
        glow.color = 0x3390C8FF
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(moon, glow)
        canvas.drawPath(moon, body)
        canvas.drawPath(moon, rim)
    }
}
