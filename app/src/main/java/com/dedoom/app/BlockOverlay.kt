package com.dedoom.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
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
 * Same choices as the in-app preview (LockScreen.kt), in the Tide look: when the lock lifts, a
 * 5-minute peek every 20 minutes for a used-up daily limit (no approval), asking the partner for
 * more time (stays locked until approved), and an emergency unlock (needs a reason, opens now,
 * reviewed later). Plain views and two gradients: no blur, nothing animated.
 */
class BlockOverlay(private val service: AccessibilityService) {
    companion object {
        // Space Glass: navy glass card over the space wallpaper (SpaceWallDrawable), thin icy edge.
        private const val CARD = 0xD8101C30.toInt()
        private const val TEXT = 0xFFF1F5FB.toInt()
        private const val DIM = 0xFFB5C2D3.toInt()
        private const val MINT = 0xFF7EF2C8.toInt()
        private const val ON_MINT = 0xFF04241A.toInt()
        private const val ACCENT = 0xFF7FD8E6.toInt()
        private const val EDGE = 0x57CFE6FF

        private val INSTEAD = listOf(
            "Do 10 push-ups right now",
            "Drink some water and lie down",
            "Write tomorrow's 3 tasks on paper",
            "Read 5 flashcards",
            "Say goodnight and put the phone away",
            "Plug the phone in across the room",
        )
    }

    private val wm = service.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private val dp = service.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    /** Lines that count down while the lock screen is up (peek, quick pass). */
    private val live = mutableListOf<() -> Unit>()
    private val tick = object : Runnable {
        override fun run() {
            live.forEach { it() }
            if (view != null && live.isNotEmpty()) handler.postDelayed(this, 1000)
        }
    }

    val showing get() = view != null

    /** The last lock shown (package, label, verdict), to come back to from the ask and emergency forms. */
    private var lastShown: Triple<String, String, Verdict>? = null

    fun show(pkg: String, label: String, v: Verdict) {
        hide()
        lastShown = Triple(pkg, label, v)
        val root = column()

        val (icon, why) = LockCopy.why(service, v)
        root.addView(text(icon, 48f))
        root.addView(text("$label is locked", 24f, TEXT, bold = true))
        root.addView(text(why, 16f, DIM))
        LockCopy.reset(service, v)?.let { root.addView(text(it, 16f, TEXT)) }
        root.addView(space(16))

        val card = card()
        when (v.why) {
            Why.LIMIT -> {
                // 5-minute peek every 20 minutes, no approval needed.
                val peekBtn = button("", filled = true)
                val peekLine = text("", 14f, DIM)
                fun refreshPeek() {
                    val (can, line) = LockCopy.peek(service)
                    peekBtn.visibility = if (can) View.VISIBLE else View.GONE
                    peekBtn.text = line
                    peekLine.visibility = if (can) View.GONE else View.VISIBLE
                    peekLine.text = line
                }
                val limited = v.target.ifEmpty { pkg }
                peekBtn.setOnClickListener {
                    if (Limits.startPeek(service, limited)) {
                        hide()
                        open(pkg)
                    } else refreshPeek()
                }
                refreshPeek()
                live += ::refreshPeek
                card.addView(peekBtn)
                card.addView(peekLine)
                card.addView(text("No approval needed.", 13f, DIM))
                askMore(card, pkg, limited, Limits.appLabel(service, limited))
            }
            Why.NIGHT -> {
                if (v.mode == LockMode.SOFT) {
                    val passBtn = button("", filled = true)
                    val passLine = text("", 14f, ACCENT)
                    fun refreshPass() {
                        val (can, line) = LockCopy.pass(service)
                        passBtn.visibility = if (can) View.VISIBLE else View.GONE
                        passBtn.text = line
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
                    card.addView(text("Quick passes never open this one at night.", 14f, DIM))
                }
                askMore(card, pkg, Request.MORE_NIGHT, label)
            }
            else -> {}
        }
        // Emergency unlock: on every lock screen. Needs a reason, opens now, reviewed later.
        card.addView(button("Emergency unlock", filled = false) { showSos(pkg, label) })
        card.addView(text(LockCopy.SOS_LINE, 13f, DIM))
        root.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        root.addView(space(16))
        root.addView(text("Instead: ${INSTEAD.random()}", 15f, DIM))
        root.addView(button("OK, close", filled = false, quiet = true) { hide() })
        attach(root)
        if (live.isNotEmpty()) handler.postDelayed(tick, 1000)
    }

    /** "Ask for approval" (more time), or the waiting request. Locked either way until the partner approves. */
    private fun askMore(card: LinearLayout, pkg: String, target: String, label: String) {
        val pending = Limits.pendingMore(service, target)
        when {
            pending != null -> card.addView(text(LockCopy.waitingLine(pending), 14f, ACCENT))
            !Link.paired(service) -> card.addView(text(LockCopy.NOT_LINKED, 13f, DIM))
            else -> card.addView(button("Ask for approval", filled = false) { showAsk(pkg, target, label) })
        }
    }

    /** Picks how many minutes to ask for. Sending changes nothing now: it stays locked until approved. */
    private fun showAsk(pkg: String, target: String, label: String) {
        val shownLabel = appLabelOrSite(pkg)
        hide()
        val root = column()
        var minutes = 15
        root.addView(text("Ask for more time", 24f, TEXT, bold = true))
        root.addView(text(LockCopy.askInfo(label, target), 15f, DIM))
        root.addView(space(12))
        val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        val choices = listOf(15, 30)
        val pills = choices.map { m ->
            button("$m min", filled = m == minutes).also { b ->
                b.layoutParams = LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = if (m != choices.last()) px(8) else 0 }
            }
        }
        fun refresh() = pills.forEachIndexed { i, b -> style(b, filled = choices[i] == minutes) }
        pills.forEachIndexed { i, b ->
            b.setOnClickListener { minutes = choices[i]; refresh() }
            b.contentDescription = "${choices[i]} minutes"
            row.addView(b)
        }
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(space(10))
        root.addView(button("Send request", filled = true) {
            Rules.requestMoreTime(service, target, if (target == Request.MORE_NIGHT) "Night lock" else label, minutes)
            Toast.makeText(service, "Asked. Locked until approved.", Toast.LENGTH_SHORT).show()
            reshow(pkg, shownLabel)
        })
        root.addView(button("Back", filled = false, quiet = true) { reshow(pkg, shownLabel) })
        attach(root)
    }

    /** Back to the lock screen for [pkg], or nothing if it isn't locked any more. */
    private fun reshow(pkg: String, label: String) {
        lastShown?.takeIf { it.first == pkg }?.let { (_, l, v) -> return show(pkg, l, Locks.appBlocked(service, pkg) ?: v) }
        Locks.appBlocked(service, pkg)?.let { show(pkg, label, it) } ?: hide()
    }

    private fun appLabelOrSite(pkg: String) = lastShown?.takeIf { it.first == pkg }?.second ?: Limits.appLabel(service, pkg)

    /** The reason form for an emergency unlock, in place of the lock screen. */
    private fun showSos(pkg: String, label: String) {
        hide()
        // Top-aligned and compact, so the reason box and "Unlock now" stay above the keyboard.
        val root = column(top = true)
        var minutes = 15
        root.addView(text("Emergency unlock", 24f, TEXT, bold = true))
        root.addView(text(LockCopy.SOS_INFO, 15f, DIM))
        root.addView(space(12))
        val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        val choices = listOf(15, 30, 60)
        val pills = choices.map { m ->
            button("$m min", filled = m == minutes).also { b ->
                b.layoutParams = LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = if (m != 60) px(8) else 0 }
            }
        }
        fun refresh() = pills.forEachIndexed { i, b -> style(b, filled = choices[i] == minutes) }
        pills.forEachIndexed { i, b ->
            b.setOnClickListener { minutes = choices[i]; refresh() }
            b.contentDescription = "${choices[i]} minutes"
            row.addView(b)
        }
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(space(10))
        val reason = EditText(service).apply {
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
        root.addView(space(12))
        root.addView(button("Unlock now", filled = true) {
            val why = reason.text.toString().trim()
            if (why.length < 3) {
                Toast.makeText(service, "Write a short reason first.", Toast.LENGTH_SHORT).show()
                return@button
            }
            Rules.requestUnlock(service, why, minutes)
            hide()
            open(pkg)
        })
        root.addView(button("Back", filled = false, quiet = true) {
            Locks.appBlocked(service, pkg)?.let { show(pkg, label, it) } ?: hide()
        })
        attach(root, typing = true)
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

    /** Full screen, scrollable (landscape and big text), swallowing touches so nothing underneath can be used. */
    private fun attach(content: LinearLayout, typing: Boolean = false) {
        val scroll = ScrollView(service).apply {
            isFillViewport = true
            // The space wallpaper under a navy veil, decoded once.
            background = SpaceWallDrawable(service.resources)
            isClickable = true
            addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            // Keep everything reachable above the keyboard (overlays are not resized for it).
            setOnApplyWindowInsetsListener { v, insets ->
                val bottom = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
                v.setPadding(0, 0, 0, bottom)
                insets
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            if (typing) softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }
        runCatching {
            wm.addView(scroll, lp)
            view = scroll
        }
    }

    fun hide() {
        handler.removeCallbacks(tick)
        live.clear()
        view?.let { runCatching { wm.removeView(it) } }
        view = null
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

    /** [quiet]: a plain text button (no outline), for "close" and "back". */
    private fun button(s: String, filled: Boolean, quiet: Boolean = false, onClick: (() -> Unit)? = null) = Button(service).apply {
        text = s
        isAllCaps = false
        textSize = 16f
        stateListAnimator = null
        style(this, filled, quiet)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, px(56)
        ).apply { topMargin = px(6) }
        onClick?.let { f -> setOnClickListener { f() } }
    }

    /** Frosted glass, as in the app: glossy mint for the main action, iced glass for the rest. */
    private fun style(b: Button, filled: Boolean, quiet: Boolean = false) {
        b.setTextColor(if (filled) ON_MINT else if (quiet) ACCENT else TEXT)
        b.background = GradientDrawable().apply {
            cornerRadius = px(28).toFloat()
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            when {
                filled -> { colors = intArrayOf(0xFFD6FFF3.toInt(), 0xFF93F4D9.toInt(), 0xFF61D3AE.toInt(), 0xFF81EFC9.toInt()); setStroke(px(1), 0xC4D9FFF0.toInt()) }
                quiet -> setColor(0)
                else -> { colors = intArrayOf(0x37A4D2EB, 0x39446C87, 0xA2162E42.toInt()); setStroke(px(1), 0x84A2C3D5.toInt()) }
            }
        }
    }
}
