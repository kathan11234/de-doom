package com.dedoom.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.text.InputType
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
 */
class BlockOverlay(private val service: AccessibilityService) {
    companion object {
        private const val BG = 0xF7101014.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val GREY = 0xFFB8B8C0.toInt()
        private const val ACCENT = 0xFFFFC857.toInt()
        private const val DARK = 0xFF1A1400.toInt()

        private val INSTEAD = listOf(
            "Do 10 push-ups right now 💪",
            "Drink some water and lie down 😴",
            "Write tomorrow's 3 tasks on paper 📝",
            "Read 5 ACCA flashcards 📚",
            "Say goodnight to your partner and put the phone away 💬",
            "Plug the phone in across the room 🔌",
        )
    }

    private val wm = service.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private val dp = service.resources.displayMetrics.density

    val showing get() = view != null

    fun show(pkg: String, label: String, v: Verdict) {
        hide()
        val root = column()

        val (icon, why) = when (v.why) {
            Why.PENALTY -> "⚖️" to "Penalty: ${v.note}"
            Why.LIMIT -> "⏳" to "Daily limit reached: ${v.note}"
            Why.STUDY -> "📚" to "You're studying until ${Night.fmtTime(Study.until(service))}. " +
                "Trying a locked app added ${Study.ADD_MIN} minutes."
            Why.NIGHT -> "🔒" to "It's after your cutoff. It opens again after your morning check."
        }
        root.addView(text(icon, 56f))
        root.addView(text("$label is locked", 24f, WHITE, bold = true))
        root.addView(text(why, 16f, GREY))
        root.addView(space(24))
        root.addView(text("Instead:", 16f, ACCENT, bold = true))
        root.addView(text(INSTEAD.random(), 16f, WHITE))
        root.addView(space(24))

        if (v.why == Why.NIGHT && v.mode == LockMode.SOFT) {
            val info = Night.passInfo(service)
            if (info.allowed) {
                root.addView(button("Quick pass: 5 min (${Night.MAX_PASSES - info.used} left tonight)", filled = true) {
                    if (Night.startPass(service)) {
                        hide()
                        Sync.changed(service)
                        service.packageManager.getLaunchIntentForPackage(pkg)?.let {
                            runCatching { service.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                    }
                })
            } else {
                val wait = if (info.waitMs > 0) " " + Night.fmtWait(info.waitMs) else ""
                root.addView(text(info.reason + wait, 15f, ACCENT))
            }
        } else if (v.why == Why.NIGHT) {
            root.addView(text("Quick passes never open this one at night.", 13f, GREY))
        }
        // Emergency unlock: on every lock screen, separate from quick passes. Opens now, judged later.
        root.addView(space(10))
        root.addView(button("Emergency unlock", filled = false) { showSos(pkg, label) })
        root.addView(text("Opens every lock now. Your partner judges it later.", 13f, GREY))
        root.addView(space(6))
        root.addView(button("OK, close", filled = false, quiet = true) { hide() })
        attach(root)
    }

    /** The reason form for an emergency unlock, in place of the lock screen. */
    private fun showSos(pkg: String, label: String) {
        hide()
        // Top-aligned and compact, so the reason box and "Unlock now" stay above the keyboard.
        val root = column(top = true)
        var minutes = 15
        root.addView(text("Emergency unlock", 24f, WHITE, bold = true))
        root.addView(text(
            "Every app and call opens now, penalties included. Your partner judges it later: " +
                "if it wasn't an emergency, that's 3 penalties.",
            15f, GREY,
        ))
        root.addView(space(12))
        val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        val pills = listOf(15, 30, 60).map { m ->
            button("$m min", filled = m == minutes).also { b ->
                b.layoutParams = LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = if (m != 60) px(8) else 0 }
            }
        }
        fun refresh() = pills.forEachIndexed { i, b -> style(b, filled = listOf(15, 30, 60)[i] == minutes) }
        pills.forEachIndexed { i, b ->
            b.setOnClickListener { minutes = listOf(15, 30, 60)[i]; refresh() }
            row.addView(b)
        }
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(space(10))
        val reason = EditText(service).apply {
            hint = "Reason (needed)"
            setHintTextColor(GREY)
            setTextColor(WHITE)
            textSize = 16f
            minLines = 2
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setStroke(px(1), GREY)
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
            service.packageManager.getLaunchIntentForPackage(pkg)?.let {
                runCatching { service.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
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

    private fun column(top: Boolean = false) = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        gravity = if (top) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        val p = px(28)
        setPadding(p, if (top) px(72) else p, p, p) // top: clear the status bar
    }

    /** Full screen, scrollable (landscape and big text), swallowing touches so nothing underneath can be used. */
    private fun attach(content: LinearLayout, typing: Boolean = false) {
        val scroll = ScrollView(service).apply {
            isFillViewport = true
            setBackgroundColor(BG)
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
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    private fun px(v: Int) = (v * dp).toInt()

    private fun space(h: Int) = View(service).apply {
        layoutParams = LinearLayout.LayoutParams(1, px(h))
    }

    private fun text(s: String, sizeSp: Float, color: Int = WHITE, bold: Boolean = false) =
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

    private fun style(b: Button, filled: Boolean, quiet: Boolean = false) {
        b.setTextColor(if (filled) DARK else if (quiet) GREY else ACCENT)
        b.background = GradientDrawable().apply {
            cornerRadius = px(28).toFloat()
            when {
                filled -> setColor(ACCENT)
                quiet -> setColor(0)
                else -> setStroke(px(2), ACCENT)
            }
        }
    }
}
