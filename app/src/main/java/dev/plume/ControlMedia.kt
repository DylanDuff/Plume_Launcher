package dev.plume

import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * What plays now, at the top of the control center: the album art blurred behind the card, the art and the title over
 * it, a thin progress line, and previous, play/pause and next as their own buttons. Over the art everything is white on
 * a darkened picture, whatever the panel's ink; without art it sits on the panel's usual card fill.
 *
 * Sized to fit the panel's one screen of height with the header, the grid and the timer card (see [HEIGHT]).
 */
internal class ControlMedia(private val h: ControlHost, private val tile: ControlTile, private val player: () -> MediaController?) {
    private val backdrop = ImageView(h.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val art = ImageView(h.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; rounded(this, ART_RADIUS) }
    private val title = text(13f, true)
    private val sub = text(11f, false)
    private val progress = View(h.context)
    private val track = FrameLayout(h.context)
    private val play = button(R.drawable.so_play, PLAY, "play") { val c = player() ?: return@button; if (playing(c)) c.transportControls.pause() else c.transportControls.play() }
    private val buttons = listOf(
        button(R.drawable.so_skip_previous, SKIP, "previous") { player()?.transportControls?.skipToPrevious() },
        play,
        button(R.drawable.so_skip_next, SKIP, "next") { player()?.transportControls?.skipToNext() },
    )
    private var artShown: Bitmap? = null
    private var onArt = false

    val view: View = FrameLayout(h.context).apply {
        rounded(this, ControlCenter.RADIUS)
        background = rest()
        addView(backdrop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(LinearLayout(h.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(h.dp(10), h.dp(10), h.dp(10), h.dp(6))
            addView(LinearLayout(h.context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(art, LinearLayout.LayoutParams(h.dp(ART), h.dp(ART)).apply { marginEnd = h.dp(10) })
                addView(LinearLayout(h.context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title)
                    addView(sub)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            addView(LinearLayout(h.context).apply {
                gravity = Gravity.CENTER
                buttons.forEachIndexed { i, b ->
                    val size = if (b === play) PLAY else SKIP
                    addView(b, LinearLayout.LayoutParams(h.dp(size), h.dp(size)).apply { if (i > 0) marginStart = h.dp(18) })
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h.dp(PLAY)).apply { topMargin = h.dp(2) })
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The progress line along the bottom, inside the padding: it adds no height.
        track.addView(progress, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(track, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h.dp(2), Gravity.BOTTOM).apply {
            setMargins(h.dp(12), 0, h.dp(12), h.dp(4))
        })
    }

    /** Everything again from the player: called when built and every second while the panel is open. */
    fun fill() {
        val c = player()
        val meta = c?.metadata
        title.text = tile.title()
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
        sub.text = listOfNotNull(artist, tile.status()).joinToString(" · ")
        val picture = meta?.let {
            it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: it.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        }
        if (picture !== artShown) {
            artShown = picture
            onArt = picture != null
            art.setImageBitmap(picture)
            art.visibility = if (picture != null) View.VISIBLE else View.GONE
            backdrop.setImageBitmap(picture?.let { blurred(it) })
            // Darkened so white reads on any cover; the blur's colours still come through.
            backdrop.colorFilter = PorterDuffColorFilter(0x80000000.toInt(), PorterDuff.Mode.SRC_ATOP)
            view.background = if (picture != null) null else rest()
        }
        val playing = c != null && playing(c)
        play.tag = if (playing) R.drawable.so_pause else R.drawable.so_play
        title.setTextColor(ink(1f))
        sub.setTextColor(ink(0.7f))
        track.background = GradientDrawable().apply { cornerRadius = h.dp(1).toFloat(); setColor(ink(0.2f)) }
        progress.background = GradientDrawable().apply { cornerRadius = h.dp(1).toFloat(); setColor(ink(0.9f)) }
        val total = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val at = c?.playbackState?.let { s ->
            if (s.state == PlaybackState.STATE_PLAYING) s.position + ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
            else s.position
        } ?: 0L
        track.visibility = if (total > 0) View.VISIBLE else View.INVISIBLE
        if (total > 0) track.post {
            progress.layoutParams = progress.layoutParams.apply { width = (track.width * (at.toFloat() / total).coerceIn(0f, 1f)).toInt() }
        }
        for (b in buttons) paint(b, b.isFocused)
    }

    /** White over the art; the panel's own ink without it. */
    private fun ink(alpha: Float): Int =
        if (onArt) ((alpha * 255).toInt() shl 24) or 0xFFFFFF else h.ink.ink(alpha)

    private fun playing(c: MediaController) = c.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun text(sp: Float, bold: Boolean) = h.label("", sp).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    /** A round button; [key] tags it as the control center's, so focus, OK and Back treat it as one of its items. */
    private fun button(icon: Int, size: Int, key: String, run: () -> Unit) = FrameLayout(h.context).apply {
        tag = icon
        setTag(R.id.controlTile, "media:$key")
        contentDescription = key
        isFocusable = true
        isClickable = true
        addView(ImageView(h.context), FrameLayout.LayoutParams(h.dp(size * 9 / 20), h.dp(size * 9 / 20), Gravity.CENTER))
        setOnClickListener { run(); postDelayed({ fill() }, 150) } // the player has changed its state by now
        setOnFocusChangeListener { v, focused -> paint(v as FrameLayout, focused) }
    }

    /** Focused: a solid circle in the ink with the Bold icon cut out of it in the dark; at rest, the icon alone. */
    private fun paint(b: FrameLayout, focused: Boolean) {
        val res = b.tag as Int
        val icon = b.getChildAt(0) as ImageView
        icon.setImageResource(if (focused) h.context.filledIcon(res) else res)
        // A play triangle's weight sits left of its box: nudged right, it looks centred in its circle.
        icon.translationX = if (res == R.drawable.so_play) h.dp(1).toFloat() else 0f
        icon.setColorFilter(if (focused) (if (onArt) 0xFF111214.toInt() else h.ink.icon(true)) else ink(0.95f))
        b.background = if (!focused) null else GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (onArt) ink(1f) else h.ink.plate())
            if (!onArt) h.ink.plateRim()?.let { setStroke(1, it) }
        }
    }

    private fun rest() = GradientDrawable().apply {
        cornerRadius = h.dp(ControlCenter.RADIUS).toFloat()
        setColor(h.ink.ink(0.07f))
    }

    private fun rounded(v: View, radius: Int) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, h.dp(radius).toFloat())
        }
        v.clipToOutline = true
    }

    companion object {
        const val ART = 40
        const val ART_RADIUS = 8
        const val PLAY = 36
        const val SKIP = 32
        const val HEIGHT = 10 + ART + 2 + PLAY + 6 // dp

        /** A cover blurred small, as only its colours should show; the view scales it up, smooth. */
        private fun blurred(src: Bitmap): Bitmap {
            val small = Bitmap.createScaledBitmap(src.copy(Bitmap.Config.ARGB_8888, false), 24, 24, true)
            val px = IntArray(24 * 24)
            small.getPixels(px, 0, 24, 0, 0, 24, 24)
            val out = boxBlur(px, 24, 24, 3)
            for (i in out.indices) out[i] = out[i] or (0xFF shl 24)
            return Bitmap.createBitmap(out, 24, 24, Bitmap.Config.ARGB_8888)
        }
    }
}
