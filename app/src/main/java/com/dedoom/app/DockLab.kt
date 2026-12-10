package com.dedoom.app

import android.content.Intent
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope

/**
 * Test builds only (BuildConfig.TEST_HOOKS): launch extras swap the screen for a fixed synthetic
 * backdrop and pick the dock look, so looks can be compared over identical pixels.
 *   am start -n <pkg>/com.dedoom.app.MainActivity --es scene mix --es look test3
 * scene: mix | tiles | neutral | cool | bright | dark | flat (plain grey, for outline measurement)
 * look: (none) = the pill dock (PillDock) | smoky | test3 = the earlier FlowDock looks
 * Release builds never read the extras.
 */
object DockLab {
    var scene: String? = null
        private set
    /** null = the pill dock; otherwise one of the earlier dock looks. */
    var look: GlassLook? = null
        private set

    /** Page to open at launch: --es open <page name, e.g. partner, link, lock_preview>. */
    var openPage: Page? = null
        private set

    fun read(intent: Intent?) {
        openPage = intent?.getStringExtra("open")?.let { o -> Page.entries.firstOrNull { it.name.equals(o, ignoreCase = true) } }
        scene = intent?.getStringExtra("scene")?.takeIf { it in SCENES }
        look = when (intent?.getStringExtra("look")) {
            "test3" -> GlassLook.TEST3
            "smoky" -> GlassLook.SMOKY
            else -> null
        }
    }

    private val SCENES = setOf("mix", "tiles", "neutral", "cool", "bright", "dark", "flat")

    fun sceneModifier(): Modifier = when (val s = scene) {
        null -> Modifier
        else -> Modifier.drawBehind { drawScene(s) }
    }

    private val Neutral = Color(0xFF808080)
    private val Cool = Color(0xFF2F6FB0)
    private val Bright = Color(0xFFF4F4F0)
    private val Dark = Color(0xFF101010)
    private val TileColors = listOf(
        Color(0xFF3B7EA1), Color(0xFF6FA8C9), Color(0xFF2E5E4E), Color(0xFF8DB596), Color(0xFF7A6BA8),
        Color(0xFFB9C4D0), Color(0xFF465A78), Color(0xFFD9A46B), Color(0xFF1F2A36), Color(0xFF9FD3D6),
        Color(0xFFC77D8E), Color(0xFF5C8F3A), Color(0xFFE8E2D6), Color(0xFF34495E), Color(0xFF88A0B8),
    )

    private fun DrawScope.drawScene(s: String) {
        when (s) {
            "mix" -> {
                val cols = listOf(Neutral, Cool, Bright, Dark)
                val cw = size.width / cols.size
                cols.forEachIndexed { i, c ->
                    drawRect(c, topLeft = Offset(i * cw, 0f), size = Size(cw + 1f, size.height))
                    bars(i * cw, cw, if (c.luminance() > 0.4f) Color.Black else Color.White)
                }
            }
            "tiles" -> {
                val gap = 2f * density
                val tile = (size.width - 2f * gap) / 3f
                var row = 0
                var y = 0f
                while (y < size.height) {
                    for (col in 0 until 3) {
                        val c = TileColors[(row * 3 + col * 7 + row * row) % TileColors.size]
                        drawRect(c, topLeft = Offset(col * (tile + gap), y), size = Size(tile, tile))
                    }
                    y += tile + gap
                    row++
                }
            }
            "flat" -> drawRect(Color(0xFF8A8A8A))
            else -> {
                val c = when (s) { "neutral" -> Neutral; "cool" -> Cool; "bright" -> Bright; else -> Dark }
                drawRect(c)
                bars(0f, size.width, if (c.luminance() > 0.4f) Color.Black else Color.White)
            }
        }
    }

    /** Text-like strokes so blur and legibility have detail to work on. */
    private fun DrawScope.bars(x0: Float, w: Float, ink: Color) {
        val step = 22f * density
        val bh = 6f * density
        var y = step
        var k = 0
        while (y < size.height) {
            val frac = 0.45f + 0.4f * (((k * 37) % 11) / 10f)
            drawRect(ink.copy(alpha = 0.35f), topLeft = Offset(x0 + 12f * density, y), size = Size((w - 24f * density) * frac, bh))
            y += step
            k++
        }
    }

    private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
}
