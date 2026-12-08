package com.dedoom.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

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

    fun show(pkg: String, label: String, mode: LockMode) {
        hide()
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(BG)
            val p = px(28)
            setPadding(p, p, p, p)
            isClickable = true // swallow touches so nothing underneath can be used
        }

        root.addView(text("🔒", 56f))
        root.addView(text("$label is locked", 24f, WHITE, bold = true))
        root.addView(text("It's after your cutoff. It opens again after your morning check.", 16f, GREY))
        root.addView(space(24))
        root.addView(text("Instead:", 16f, ACCENT, bold = true))
        root.addView(text(INSTEAD.random(), 16f, WHITE))
        root.addView(space(24))

        if (mode == LockMode.SOFT) {
            val info = Night.passInfo(service)
            if (info.allowed) {
                root.addView(button("Quick pass: 5 min (${Night.MAX_PASSES - info.used} left tonight)", filled = true) {
                    if (Night.startPass(service)) {
                        hide()
                        service.packageManager.getLaunchIntentForPackage(pkg)?.let {
                            runCatching { service.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                    }
                })
            } else {
                val wait = if (info.waitMs > 0) " " + Night.fmtWait(info.waitMs) else ""
                root.addView(text(info.reason + wait, 15f, ACCENT))
            }
        } else {
            root.addView(text("Quick passes never open this one at night.", 13f, GREY))
        }
        root.addView(space(10))
        root.addView(button("OK, close", filled = false) { hide() })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching {
            wm.addView(root, lp)
            view = root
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

    private fun button(s: String, filled: Boolean, onClick: () -> Unit) = Button(service).apply {
        text = s
        isAllCaps = false
        textSize = 16f
        setTextColor(if (filled) DARK else ACCENT)
        background = GradientDrawable().apply {
            cornerRadius = px(28).toFloat()
            if (filled) setColor(ACCENT) else setStroke(px(2), ACCENT)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, px(56)
        ).apply { topMargin = px(6) }
        setOnClickListener { onClick() }
    }
}
