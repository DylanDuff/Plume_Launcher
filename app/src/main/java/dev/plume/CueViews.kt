package dev.plume

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/*
 * Cue's body (res/layout/cue_body.xml) is drawn by these two functions, on Home (inside the glass @id/cue) and over
 * other apps (CueOverlay, on a tint). One drawing path, so an item looks the same in both places. Home adds its own
 * extras after them: the marks, the music's bar and bars, the app's logo.
 */

private fun View.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Sizes and padding for [open] (the tile) or the pill at rest. [root] holds cue_body. */
internal fun cueShape(root: ViewGroup, open: Boolean) = with(root) {
    if (open) setPadding(dp(14), dp(14), dp(16), dp(14)) else setPadding(dp(4), dp(4), dp(14), dp(4))
    findViewById<View>(R.id.cueTop).layoutParams.width = if (open) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
    findViewById<View>(R.id.cueArt2).layoutParams.apply { width = dp(if (open) 48 else 28); height = width }
    (findViewById<View>(R.id.cueText).layoutParams as LinearLayout.LayoutParams).apply {
        marginStart = dp(if (open) 14 else 9)
        width = if (open) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
        weight = if (open) 1f else 0f
    }
    findViewById<TextView>(R.id.cueTitle).apply {
        maxLines = if (open) 2 else 1
        maxWidth = dp(if (open) 400 else 260)
    }
}

/**
 * [item]'s text, pictures and buttons in [root] (cue_body), [open] or as the pill. [ink] colours everything; [inked]
 * gives a text view that ink (with a shadow on glass). [picked] is the selected button, -1 for none; it sits on a
 * soft pill of [pickInk], the others dim.
 */
internal fun cueBind(
    root: ViewGroup, item: CueItem, open: Boolean, ink: Int, inked: (TextView) -> Unit,
    picture: Bitmap?, picture2: Bitmap?, picked: Int, pickInk: Int,
) = with(root) {
    // Open music: the art and the text on top (the app's mark top right), then the bar and the buttons across the tile
    // under them. Anything else keeps its buttons beside the picture, under the text.
    val more = findViewById<View>(R.id.cueMore)
    val across = open && (item.kind == CueKind.MEDIA || item.kind == CueKind.MEDIA_PAUSED)
    val home: ViewGroup = if (across) root else findViewById(R.id.cueText)
    if (more.parent !== home) {
        (more.parent as ViewGroup).removeView(more)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (across) 12 else 5) }
        if (across) root.addView(more, root.indexOfChild(findViewById(R.id.cueTop)) + 1, lp) else home.addView(more, lp)
    }
    // An open timer has its own form (cueTimer), in place of the usual one: no bar, no other buttons.
    val timer = open && item.kind == CueKind.TIMER
    findViewById<View>(R.id.cueTimer).visibility = if (timer) View.VISIBLE else View.GONE
    findViewById<View>(R.id.cueTop).visibility = if (timer) View.GONE else View.VISIBLE
    if (timer) {
        more.visibility = View.GONE
        return@with bindTimer(item, ink, inked, picked)
    }
    val sports = item.kind == CueKind.SPORTS || item.kind == CueKind.SPORTS_LIVE
    val music = item.kind == CueKind.MEDIA || item.kind == CueKind.MEDIA_PAUSED
    // At rest a song or an alert is one line: the title, then the artist or the detail a little dimmer.
    val oneLine = !open && !item.sub.isNullOrEmpty() && (music || item.kind == CueKind.ALERT || item.kind == CueKind.CALL || item.kind == CueKind.TIMER_DONE)
    findViewById<TextView>(R.id.cueTitle).apply {
        text = if (oneLine) SpannableString("${item.title}  ·  ${item.sub}").apply {
            setSpan(ForegroundColorSpan(ink and 0xFFFFFF or 0xB3000000.toInt()), item.title.length, length, 0)
        } else item.title
        textSize = if (!open) 13f else if (sports) 22f else 16f
        fontFeatureSettings = if (item.tick > 0 || item.kind == CueKind.SPORTS_LIVE) "tnum" else null // numbers that change keep their width
        inked(this)
    }
    findViewById<TextView>(R.id.cueArtist).apply {
        text = item.sub.orEmpty()
        visibility = if (open && !item.sub.isNullOrEmpty()) View.VISIBLE else View.GONE
        textSize = if (open) 13f else 11f
        maxLines = if (open) 2 else 1 // a match's state ("ABT batting · 28.1 ov · Zimbabwe lead by 291 runs") can take two lines
        inked(this)
    }
    contentDescription = item.description ?: listOfNotNull(item.title, item.sub).joinToString(", ")
    findViewById<ImageView>(R.id.cuePhoto).apply {
        visibility = if (open && item.photo != null) View.VISIBLE else View.GONE
        setImageBitmap(item.photo?.takeIf { open })
        clipToOutline = true
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
    }
    val art = findViewById<ImageView>(R.id.cueArt)
    // With a camera's snapshot above, the app's picture steps back to the pill's size.
    val size = dp(if (!open || item.photo != null) 28 else if (sports) 40 else if (music) 64 else 80)
    if (art.layoutParams.width != size) art.layoutParams = art.layoutParams.apply { width = size; height = size }
    // In the pill the cover is round, concentric with the pill's ends (4dp in from an 18dp curve); open, a soft square.
    // Set on every bind: a pill that never changed shape must be rounded too.
    if (art.getTag(R.id.cueArt) == null) {
        art.setTag(R.id.cueArt, true)
        art.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) =
                o.setRoundRect(0, 0, v.width, v.height, if (v.width <= v.dp(28)) v.width / 2f else v.dp(12).toFloat())
        }
        art.clipToOutline = true
    }
    art.invalidateOutline()
    when {
        picture != null -> { art.clearColorFilter(); art.setImageBitmap(picture); art.background = null; art.setPadding(0, 0, 0, 0) }
        item.icon != 0 -> {
            art.setImageResource(item.icon)
            if (item.mono) art.setColorFilter(ink) else art.clearColorFilter()
            // An icon sits on a soft disc of the ink, the size of the picture it stands in for.
            art.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ink and 0xFFFFFF or 0x26000000) }
            val pad = dp(if (size == dp(28)) 5 else if (sports) 8 else 20)
            art.setPadding(pad, pad, pad, pad)
        }
        else -> art.setImageDrawable(null)
    }
    art.scaleType = if (sports) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
    findViewById<ImageView>(R.id.cueArt2).apply {
        visibility = if (picture2 != null) View.VISIBLE else View.GONE
        setImageBitmap(picture2)
    }
    // Open: the buttons (Home adds the music's bar above them).
    findViewById<View>(R.id.cueMore).visibility = if (open && item.actions.isNotEmpty()) View.VISIBLE else View.GONE
    findViewById<View>(R.id.cueTimes).visibility = View.GONE
    val actions = findViewById<LinearLayout>(R.id.cueActions)
    actions.visibility = if (item.actions.isEmpty() || !open) View.GONE else View.VISIBLE
    val tag = item.key + item.actions.joinToString { "${it.icon}${it.label}" }
    if (actions.tag != tag) {
        actions.removeAllViews()
        actions.tag = tag
        item.actions.forEachIndexed { i, a ->
            val big = music && (a.icon == R.drawable.so_pause_fill || a.icon == R.drawable.so_play_fill)
            val v: View = if (a.icon != 0) ImageView(context).apply {
                setImageResource(a.icon)
                cueIconPadding(this, a.icon, dp(if (big) 14 else 12))
            } else TextView(context).apply {
                text = a.label
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(16), 0, dp(16), 0)
            }
            v.contentDescription = a.description ?: a.label
            val s = dp(if (big) 44 else 36)
            actions.addView(v, LinearLayout.LayoutParams(if (a.icon != 0) s else ViewGroup.LayoutParams.WRAP_CONTENT, s).apply {
                if (i > 0) marginStart = dp(if (music) 18 else 14)
            })
        }
    }
    for (i in 0 until actions.childCount) {
        val v = actions.getChildAt(i)
        val on = i == picked
        (v as? ImageView)?.setColorFilter(ink)
        (v as? TextView)?.setTextColor(ink)
        // The picked button sits on a soft disc (a pill for a word) of the ink, like a lit top bar icon: no ring, no growth.
        v.background = if (on) GradientDrawable().apply {
            if (v is ImageView) shape = GradientDrawable.OVAL else cornerRadius = dp(22).toFloat()
            setColor(pickInk)
        } else null
        v.alpha = if (on || picked < 0) 1f else 0.75f
    }
}

/** A timer's colour, as iOS gives its timers: orange, whatever the theme. */
private const val TIMER_ACCENT = 0xFFFF9F0A.toInt()

/**
 * An open timer, as iOS shows one in a Live Activity: the buttons as circles (the first, pause or resume, in the
 * timer's orange; the others in the ink), then on the right its name and the time left, large and orange. [picked] is
 * the selected button: its circle is stronger and a little larger.
 */
private fun ViewGroup.bindTimer(item: CueItem, ink: Int, inked: (TextView) -> Unit, picked: Int) {
    contentDescription = item.description ?: listOfNotNull(item.title, item.sub).joinToString(", ")
    val paused = item.actions.firstOrNull()?.icon == R.drawable.so_play_fill
    findViewById<TextView>(R.id.cueTimerName).apply { text = item.sub.orEmpty(); inked(this) }
    findViewById<TextView>(R.id.cueTimerTime).apply {
        text = item.title
        textSize = if (item.title.length > 5) 32f else 40f // "1:02:03" a little smaller, so it stays in the tile
        inked(this)
        setTextColor(TIMER_ACCENT)
        alpha = if (paused) 0.6f else 1f // paused, the time rests
    }
    val box = findViewById<LinearLayout>(R.id.cueTimerButtons)
    val tag = "timer" + item.actions.joinToString { "${it.icon}${it.label}" }
    if (box.tag != tag) {
        box.removeAllViews()
        box.tag = tag
        item.actions.forEachIndexed { i, a ->
            val v: View = if (a.icon != 0) ImageView(context).apply {
                setImageResource(a.icon)
                cueIconPadding(this, a.icon, dp(14))
            } else TextView(context).apply {
                text = a.label
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
            }
            v.contentDescription = a.description ?: a.label
            box.addView(v, LinearLayout.LayoutParams(dp(44), dp(44)).apply { if (i > 0) marginStart = dp(8) })
        }
    }
    for (i in 0 until box.childCount) {
        val v = box.getChildAt(i)
        val on = i == picked
        val colour = if (i == 0) TIMER_ACCENT else ink
        (v as? ImageView)?.setColorFilter(colour)
        (v as? TextView)?.setTextColor(colour)
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colour and 0xFFFFFF or (if (on) 0x59000000 else 0x29000000))
        }
        val scale = if (on) 1.08f else 1f
        v.scaleX = scale
        v.scaleY = scale
    }
}

/** Cue's progress: a rounded track with the played part filled, both in [color]. */
internal class CueBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var color = 0xFFFFFFFF.toInt()
        set(v) { if (field != v) { field = v; invalidate() } }
    var fraction = 0f
        set(v) { val c = v.coerceIn(0f, 1f); if (field != c) { field = c; invalidate() } }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val r = h / 2
        paint.color = color and 0xFFFFFF or 0x38000000
        rect.set(0f, 0f, width.toFloat(), h)
        c.drawRoundRect(rect, r, r, paint)
        paint.color = color
        rect.right = maxOf(h, width * fraction)
        c.drawRoundRect(rect, r, r, paint)
    }
}

/**
 * Three bars beside a song: moving while it plays, low and still while paused.
 *
 * They are their own small surface, drawn at 30 frames a second on top of the window, so moving them never redraws
 * Plume's window (a window frame cost ~3.8 ms of render thread and ~2.2 ms of GPU each; this costs the compositor a
 * 12dp layer). Drawn with a software canvas on purpose: a hardware canvas shares the window's render thread, and on
 * this TV posting it set the whole window redrawing in bursts (measured: ~20 window frames a second, against ~0). Being on top, they would show through anything over them in the window (the shade, settings, All
 * apps), so they draw nothing while [covered]. A surface doesn't take its views' alpha on this TV, so they draw at the
 * alpha their views would have, read each frame, and fade with the pill.
 */
internal class EqBars @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    android.view.SurfaceView(context, attrs), android.view.SurfaceHolder.Callback, android.view.Choreographer.FrameCallback {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var ready = false
    private var running = false
    private var dirty = true
    private var drawnAlpha = -1f
    private var lastDraw = 0L
    var color = 0xFFFFFFFF.toInt()
        set(v) { if (field != v) { field = v; dirty = true } }
    var playing = false
        set(v) { if (field != v) { field = v; dirty = true } }

    init {
        setZOrderOnTop(true)
        holder.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
    }

    override fun surfaceCreated(h: android.view.SurfaceHolder) { ready = true; dirty = true; loop() }
    override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hgt: Int) { dirty = true }
    override fun surfaceDestroyed(h: android.view.SurfaceHolder) { ready = false }

    private fun loop() {
        if (running || !ready) return
        running = true
        android.view.Choreographer.getInstance().postFrameCallback(this)
    }

    /** Every vsync while the surface lives: cheap checks, and a draw at most every [FRAME_NS] when something moves. */
    override fun doFrame(now: Long) {
        if (!ready || !isAttachedToWindow) { running = false; return }
        val alpha = if (covered) 0f else shownAlpha()
        val moving = playing && alpha > 0f
        if ((moving && now - lastDraw >= FRAME_NS) || dirty || alpha != drawnAlpha) {
            draw(alpha, now)
            lastDraw = now
        }
        android.view.Choreographer.getInstance().postFrameCallback(this)
    }

    /** The alpha the bars' views would draw at: their own and every parent's. */
    private fun shownAlpha(): Float {
        if (!isShown) return 0f
        var a = alpha
        var p = parent as? View
        while (p != null) { a *= p.alpha; p = p.parent as? View }
        return a
    }

    private fun draw(alpha: Float, now: Long) {
        val c = try { holder.lockCanvas() } catch (_: Exception) { null } ?: return
        try {
            c.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            if (alpha > 0f) {
                paint.color = color
                paint.alpha = (android.graphics.Color.alpha(color) * alpha).toInt()
                val w = width / 6f
                val gap = (width - 3 * w) / 2
                val t = now / 1e9
                for (i in 0..2) {
                    // Each bar on its own slow wave, so they never move together. Paused bars stay uneven: three equal
                    // dots would read as a "more" menu.
                    val f = if (playing) 0.35f + 0.65f * (0.5f + 0.5f * Math.sin(t * SPEEDS[i] + i * 2.1).toFloat()) else PAUSED[i]
                    val h = maxOf(w, height * f)
                    val x = i * (w + gap)
                    rect.set(x, (height - h) / 2, x + w, (height + h) / 2)
                    c.drawRoundRect(rect, w / 2, w / 2, paint)
                }
            }
        } finally {
            holder.unlockCanvasAndPost(c)
        }
        dirty = false
        drawnAlpha = alpha
    }

    companion object {
        /** Something in the window is over the home page (see MainActivity.homeFocusable): the bars draw nothing. */
        @Volatile var covered = false
        private const val FRAME_NS = 33_000_000L - 4_000_000L // 30 fps, with room for a vsync arriving a little early
        private val SPEEDS = doubleArrayOf(6.0, 8.3, 7.1)
        private val PAUSED = floatArrayOf(0.3f, 0.5f, 0.4f)
    }
}

/**
 * Cue's buttons are Solar's filled icons, the same as the control center's player card. They fill their whole 24-unit
 * box, so they get more padding than a Material icon did; a play triangle's weight sits left, so it moves 1dp right.
 */
private fun cueIconPadding(v: ImageView, icon: Int, p: Int) {
    val nudge = if (icon == R.drawable.so_play_fill) (v.resources.displayMetrics.density + 0.5f).toInt() else 0
    v.setPadding(p + nudge, p, p - nudge, p)
}
