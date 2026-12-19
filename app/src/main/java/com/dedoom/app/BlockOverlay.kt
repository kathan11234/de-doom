package com.dedoom.app

import android.accessibilityservice.AccessibilityService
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
 * Same choices as the in-app preview (LockScreen.kt), in the Tide look: when the lock lifts, a
 * 5-minute peek every 20 minutes for a used-up daily limit (no approval), asking the partner for
 * more time (stays locked until approved), and an emergency unlock (needs a reason, opens now,
 * reviewed later). Plain views; the buttons are glass (OverlayGlass) and give a small press, nothing else moves.
 */
class BlockOverlay(private val service: AccessibilityService) {
    companion object {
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
        if (v.why == Why.NIGHT) {
            // Night lock: frosted moon, the state, which app and how it is locked, then when it lifts.
            // Drawn in a box larger than its 104 dp slot so the glow isn't cut off square; the margins keep the slot.
            root.addView(MoonView(service), LinearLayout.LayoutParams(px(MoonView.BOX), px(MoonView.BOX)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                val spill = (MoonView.BOX - MoonView.SLOT) / 2
                topMargin = -px(spill)
                bottomMargin = px(4) - px(spill)
            })
            root.addView(text("Night lock is on", 28f, TEXT, bold = true))
            root.addView(space(6))
            root.addView(appChip(pkg, "$label · ${if (v.mode == LockMode.SOFT) "Soft lock" else "Hard lock"}"), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.CENTER_HORIZONTAL })
            root.addView(space(6))
            LockCopy.reset(service, v)?.let { root.addView(text(it, 15f, DIM)) }
        } else {
            root.addView(text(icon, 48f))
            root.addView(text("$label is locked", 24f, TEXT, bold = true))
            root.addView(text(why, 16f, DIM))
            LockCopy.reset(service, v)?.let { root.addView(text(it, 16f, TEXT)) }
        }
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
                askMore(card, pkg, limited, Limits.appLabel(service, limited))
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
                    card.addView(text("Quick passes never open this one at night.", 14f, DIM))
                }
                askMore(card, pkg, Request.MORE_NIGHT, label)
            }
            // A lock window: more time from the partner opens it, as it opens night locks.
            Why.WINDOW -> askMore(card, pkg, Request.MORE_NIGHT, label)
            else -> {}
        }
        // Emergency unlock: on every lock screen. Needs a reason, opens now, reviewed later.
        card.addView(button("", filled = false) { showSos(pkg, label) }.apply {
            text = withGlyph(Glyph.SHIELD.d, TEXT, false, "Emergency unlock")
            contentDescription = "Emergency unlock"
        })
        card.addView(text(LockCopy.SOS_LINE, 13f, DIM))
        root.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        root.addView(space(16))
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
            button("$m min", filled = m == minutes, choice = true).also { b ->
                b.layoutParams = LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = if (m != choices.last()) px(8) else 0 }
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
            button("$m min", filled = m == minutes, choice = true).also { b ->
                b.layoutParams = LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = if (m != 60) px(8) else 0 }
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

    /**
     * Full screen, scrollable (landscape and big text), swallowing touches so nothing underneath can be used.
     * Behind it, the Smoked Ice loop ([LockBackdrop]) under a light veil; it stops when the screen goes.
     */
    private fun attach(content: LinearLayout, typing: Boolean = false) {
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
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            if (typing) softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }
        val match = android.widget.FrameLayout.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        val screen = LockBackdrop.view(service).apply {
            // A light veil, so the glass card and the words stay readable over the lighter corners.
            addView(View(service).apply { setBackgroundColor(VEIL) }, match)
            addView(scroll, match)
        }
        runCatching {
            wm.addView(screen, lp)
            view = screen
        }
    }

    fun hide() {
        handler.removeCallbacks(tick)
        live.clear()
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    /** "[icon] Instagram · Soft lock" on a small iced pill. */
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
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, px(56)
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
