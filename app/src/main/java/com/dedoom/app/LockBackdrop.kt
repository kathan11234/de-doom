package com.dedoom.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Build
import android.provider.Settings
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView

/*
 * The lock screen's background (Dec 2026, "Smoked Ice"): a slow, muted 10-second loop of smoke and frost
 * with a dark centre, so the words on top stay readable. Plain views, for the lock guard's overlay
 * ([BlockOverlay]). The first frame shows at once and stays as the picture when motion is reduced or the
 * video can't play; the video fades in over it once its first frame is drawn. It plays only while the
 * lock screen is up and the screen is on, and is released when the lock screen goes.
 */
object LockBackdrop {
    /** Android's "Remove animations" (animator duration scale 0). */
    private fun reducedMotion(c: Context): Boolean =
        runCatching { Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)

    fun view(c: Context): FrameLayout = LockVideoView(c, play = !reducedMotion(c))
}

private class LockVideoView(c: Context, private val play: Boolean) : FrameLayout(c), TextureView.SurfaceTextureListener {
    private val still = ImageView(c).apply {
        setImageResource(R.drawable.lock_bg_still)
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val tex = TextureView(c).apply { alpha = 0f }
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var videoW = 0
    private var videoH = 0

    /** Pauses with the screen off (the overlay stays up), plays again when it comes back on. */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val p = player ?: return
            runCatching { if (intent.action == Intent.ACTION_SCREEN_OFF) p.pause() else if (!p.isPlaying) p.start() }
        }
    }
    private var listening = false

    init {
        val match = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        addView(still, match)
        if (play) {
            tex.surfaceTextureListener = this
            addView(tex, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!play || listening) return
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(screen, f, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(screen, f)
            listening = true
        }
    }

    override fun onDetachedFromWindow() {
        if (listening) runCatching { context.unregisterReceiver(screen) }
        listening = false
        release()
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        runCatching {
            val s = Surface(st).also { surface = it }
            player = MediaPlayer().apply {
                resources.openRawResourceFd(R.raw.lock_bg).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                setSurface(s)
                isLooping = true
                setVolume(0f, 0f)
                setOnVideoSizeChangedListener { _, w, h -> videoW = w; videoH = h; crop() }
                setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) tex.animate().alpha(1f).setDuration(250).start()
                    false
                }
                // Can't play: the still picture stays.
                setOnErrorListener { _, _, _ -> release(); true }
                setOnPreparedListener { it.start() }
                prepareAsync()
            }
        }.onFailure { release() }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = crop()

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        release()
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    /** Fills the view like the still (centre crop): a TextureView otherwise stretches the video to fit. */
    private fun crop() {
        val w = tex.width.toFloat()
        val h = tex.height.toFloat()
        if (w <= 0f || h <= 0f || videoW <= 0 || videoH <= 0) return
        val scale = maxOf(w / videoW, h / videoH)
        tex.setTransform(Matrix().apply { setScale(videoW * scale / w, videoH * scale / h, w / 2f, h / 2f) })
    }

    private fun release() {
        player?.let { p -> runCatching { p.stop() }; runCatching { p.release() } }
        player = null
        surface?.release()
        surface = null
        tex.alpha = 0f
    }
}
