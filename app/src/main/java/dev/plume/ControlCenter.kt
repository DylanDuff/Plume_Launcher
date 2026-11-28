package dev.plume

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.os.Handler
import android.os.Looper
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * One item of the control center. Everything it shows is read again on each refresh, so it follows what it stands
 * for (the network, a running timer) while the control center is open. [leaves]: OK takes the person somewhere else
 * (an app, a full-screen page), so the control center closes first; otherwise the item's own menu opens from it and
 * the control center stays.
 */
internal class ControlTile(
    val key: String,
    val icon: () -> Int,
    val title: () -> String,
    val status: () -> String? = { null },
    val leaves: Boolean = true,
    val run: (anchor: View) -> Unit,
)

/**
 * Where the control center shows, and in what material: Plume's home screen (glass over the wallpaper, keys from the
 * activity) or the Home service's overlay over an app (a plain tint, keys from the service: [routesKeys], so OK is
 * clicked here too). The panel is full height on the right in both.
 */
internal interface ControlHost {
    val context: Context
    val ink: PanelInk
    val routesKeys: Boolean
    fun dp(v: Int): Int
    fun surface(): LinearLayout
    fun label(text: String, size: Float): TextView
    fun shadow(t: TextView)
    fun items(): List<ControlTile>
    /** Puts [panel] on screen, [width] wide, full height less [edgeY] top and bottom, [edgeX] from the right edge. */
    fun attach(panel: View, width: Int, edgeX: Int, edgeY: Int)
    fun detach(panel: View)
    fun opened()
    fun closed()
    fun focused(panel: View): View?
}

/**
 * The control center, laid out as Google TV's own panel, in Plume's glass: a full-height card on the right. At the
 * top, the date and time, with Android's settings (the gear) and Plume's settings where Google TV has the profile.
 * Then the quick tiles two across, in Google TV's places ([GRID]), now playing and timers where it lists
 * notifications ([CARDS]), and power in the footer where it has help. The places are fixed, as on Google TV; an item
 * that isn't there (no inputs, nothing playing) leaves the rest to close up.
 *
 * On the home screen it is a view over the page, not a popup window: MainActivity hands it every key while it is open
 * (see [key]). Over an app the Home service does (see ControlOverlay).
 */
internal class ControlCenter(private val h: ControlHost) {
    private val ui = Handler(Looper.getMainLooper())
    private var card: LinearLayout? = null
    val open get() = card != null

    private var tiles: List<ControlTile> = emptyList()
    private var date: TextView? = null
    private var time: TextView? = null
    private var headerName: TextView? = null // the focused header button's name, under the buttons

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 1000)
        }
    }

    fun toggle() = if (open) close() else show()

    fun show(focus: String? = null) {
        if (open) return
        val panel = h.surface().apply {
            orientation = LinearLayout.VERTICAL
            setPadding(h.dp(PAD), h.dp(PAD), h.dp(PAD), h.dp(10))
            elevation = h.dp(16).toFloat()
        }
        card = panel
        h.attach(panel, h.dp(WIDTH), h.dp(EDGE_X), h.dp(EDGE_Y))
        build(focus ?: FIRST) // attached first: a view out of the window can't take focus
        h.opened()
        // It slides in from the right edge, as Google TV's does: a short move and a fade, both on the GPU.
        panel.alpha = 0f
        panel.translationX = h.dp(24).toFloat()
        panel.animate().alpha(1f).translationX(0f).setDuration(200).setInterpolator(MainActivity.DECELERATE).start()
        ui.postDelayed(tick, 1000)
    }

    fun close() {
        val panel = card ?: return
        ui.removeCallbacks(tick)
        card = null
        date = null
        time = null
        headerName = null
        h.detach(panel)
        h.closed()
    }

    /** The clock and the live lines (network, timer, now playing) again. Also when the network changes. */
    fun refresh() {
        val panel = card ?: return
        val now = h.items()
        // An item that came or went (Sources with a new input, music that started): build the card again.
        if (now.map { it.key } != tiles.map { it.key }) return build(focused()?.getTag(R.id.controlTile) as? String)
        clock()
        for (v in views(panel)) {
            val t = now.firstOrNull { it.key == v.getTag(R.id.controlTile) } ?: continue
            fill(v, t)
        }
    }

    /** Does [v] belong to the control center? Holding OK on it does nothing: its places are fixed. */
    fun owns(v: View) = v.getTag(R.id.controlTile) != null

    /** Every key while the control center is open. False lets it go on as usual (OK clicks on Home, Home, volume). */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (!down) close()
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!h.routesKeys) return false // the activity clicks the focused view itself
            if (!down && !e.isCanceled) card?.let { h.focused(it) }?.performClick()
            return true
        }
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> return false
        }
        // Focus stays in the card: the home screen behind it is not reachable while it is open.
        if (down) {
            val panel = card ?: return true
            val from = focused()?.takeIf { it.isDescendantOf(panel) }
            (if (from == null) views(panel).firstOrNull() else FocusFinder.getInstance().findNextFocus(panel, from, dir))?.requestFocus()
        }
        return true
    }

    private fun View.isDescendantOf(parent: View): Boolean {
        var v: View? = this
        while (v != null) { if (v === parent) return true; v = v.parent as? View }
        return false
    }

    private fun focused() = card?.let { h.focused(it) }

    /** Runs the item [key] as if OK were pressed on it (Plume opened from the overlay for one of its menus). */
    fun press(key: String) {
        val panel = card ?: return
        views(panel).firstOrNull { it.getTag(R.id.controlTile) == key }?.let { it.requestFocus(); it.performClick() }
    }

    private fun clock() {
        val (d, t) = controlClock(h.context)
        date?.text = d
        time?.text = t
    }

    /** The card's content again: header, grid, cards, then the footer at the bottom. */
    private fun build(focus: String?) {
        val panel = card ?: return
        tiles = h.items()
        val byKey = tiles.associateBy { it.key }
        panel.removeAllViews()
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val inner = h.dp(WIDTH - PAD * 2)

        // Header: the date over the time; the gear and Plume's settings on the right, the focused one named under them.
        val texts = LinearLayout(h.context).apply {
            orientation = LinearLayout.VERTICAL
            date = h.label("", 13f).apply { setTextColor(h.ink.value()); h.shadow(this) }
            time = h.label("", 24f).apply {
                setTextColor(h.ink.focus())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                h.shadow(this)
            }
            addView(date)
            addView(time)
        }
        val buttons = LinearLayout(h.context).apply {
            gravity = Gravity.END // the column gives it its full width: the buttons go to its right
            clipChildren = false
            HEADER.mapNotNull { byKey[it] }.forEachIndexed { i, t ->
                addView(button(t, BUTTON), LinearLayout.LayoutParams(h.dp(BUTTON), h.dp(BUTTON)).apply { if (i > 0) marginStart = h.dp(8) })
            }
        }
        val name = h.label("", 12f).apply {
            gravity = Gravity.END
            setTextColor(h.ink.value())
            h.shadow(this)
        }
        headerName = name
        panel.addView(LinearLayout(h.context).apply {
            gravity = Gravity.TOP
            clipChildren = false
            addView(texts, LinearLayout.LayoutParams(0, wrap, 1f))
            // A set width: measured from its contents, the column took the name line's width and pushed the second
            // button off the card.
            addView(LinearLayout(h.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                clipChildren = false
                addView(buttons)
                addView(name, LinearLayout.LayoutParams(match, h.dp(20)).apply { topMargin = h.dp(4) })
            }, LinearLayout.LayoutParams(h.dp(BUTTON * 2 + 8 + 24), wrap))
        }, LinearLayout.LayoutParams(match, wrap))
        clock()

        // The quick tiles, two across.
        val tileW = (inner - h.dp(GAP)) / 2
        GRID.mapNotNull { byKey[it] }.chunked(2).forEachIndexed { i, row ->
            panel.addView(LinearLayout(h.context).apply {
                clipChildren = false
                row.forEachIndexed { j, t ->
                    addView(tile(t), LinearLayout.LayoutParams(tileW, h.dp(TILE_H)).apply { if (j > 0) marginStart = h.dp(GAP) })
                }
            }, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = h.dp(if (i == 0) 14 else GAP) })
        }

        // Where Google TV lists notifications: what plays now, and timers.
        CARDS.mapNotNull { byKey[it] }.forEach { t ->
            panel.addView(card(t), LinearLayout.LayoutParams(inner, h.dp(CARD_H)).apply { topMargin = h.dp(GAP) }) // the grid's own gap
        }

        // The footer, at the bottom of the card: Plume's name where Google TV has its own, power where it has help.
        panel.addView(View(h.context), LinearLayout.LayoutParams(1, 0, 1f))
        panel.addView(LinearLayout(h.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(h.label("Plume", 15f).apply { // the brand, as Google TV writes its own
                setTextColor(h.ink.rest())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                h.shadow(this)
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            byKey[FOOTER]?.let { addView(button(it, FOOTER_BUTTON), LinearLayout.LayoutParams(h.dp(FOOTER_BUTTON), h.dp(FOOTER_BUTTON))) }
        }, LinearLayout.LayoutParams(match, wrap))

        val target = views(panel).firstOrNull { it.getTag(R.id.controlTile) == focus } ?: views(panel).firstOrNull()
        target?.requestFocus()
    }

    /** OK on an item: close first if it goes somewhere else, then run it. */
    private fun View.runs(t: ControlTile) {
        setTag(R.id.controlTile, t.key)
        isFocusable = true
        isClickable = true
        setOnClickListener { v ->
            if (t.leaves) close()
            t.run(v)
        }
    }

    /** A round icon button (the header's two, and power). A dot on it says it has something to tell. */
    private fun button(t: ControlTile, size: Int): View {
        val icon = ImageView(h.context)
        val dot = View(h.context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(MainActivity.BADGE) } }
        return FrameLayout(h.context).apply {
            addView(icon, FrameLayout.LayoutParams(h.dp(size * 9 / 20), h.dp(size * 9 / 20), Gravity.CENTER))
            addView(dot, FrameLayout.LayoutParams(h.dp(8), h.dp(8), Gravity.TOP or Gravity.END).apply { setMargins(0, h.dp(2), h.dp(2), 0) })
            contentDescription = t.title()
            runs(t)
            background = round(size, false)
            setOnFocusChangeListener { v, focused ->
                v.background = round(size, focused)
                ink(v, focused)
                named(t, focused)
            }
            fill(this, t)
        }
    }

    private fun round(size: Int, focused: Boolean) = if (focused) plate(size / 2) else GradientDrawable().apply {
        cornerRadius = h.dp(size / 2).toFloat()
        setColor(h.ink.ink(0.07f))
    }

    /** The header's name line shows the focused header button's name, as "All settings" sits under Google TV's gear. */
    private fun named(t: ControlTile, focused: Boolean) {
        if (t.key !in HEADER) return
        if (focused) headerName?.text = listOfNotNull(t.title(), t.status()).joinToString("  ·  ")
        else if (focused()?.getTag(R.id.controlTile) !in HEADER) headerName?.text = ""
    }

    /** A quick tile: a rounded rectangle with its icon, its name, and a status line when it has one (the network, inputs). */
    private fun tile(t: ControlTile): View = row(t, RADIUS, 16, 13f, 11f, null)

    /** A card where Google TV has notifications: its icon in a circle, its name over its status. */
    private fun card(t: ControlTile): View = row(t, RADIUS, 16, 13f, 11f, 30)

    private fun row(t: ControlTile, radius: Int, iconSize: Int, titleSp: Float, statusSp: Float, circle: Int?): View {
        val icon = ImageView(h.context)
        val holder: View = if (circle == null) icon else FrameLayout(h.context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(h.ink.ink(0.1f)) }
            addView(icon, FrameLayout.LayoutParams(h.dp(iconSize), h.dp(iconSize), Gravity.CENTER))
        }
        fun line(sp: Float) = h.label("", sp).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            tag = sp // its full size, for fit
            h.shadow(this)
        }
        val title = line(titleSp)
        val status = line(statusSp)
        val texts = LinearLayout(h.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h.dp(titleSp.toInt() + 6)))
            addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h.dp(statusSp.toInt() + 5)))
        }
        val side = circle ?: iconSize
        return LinearLayout(h.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(h.dp(12), 0, h.dp(8), 0)
            addView(holder, LinearLayout.LayoutParams(h.dp(side), h.dp(side)).apply { marginEnd = h.dp(8) })
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            runs(t)
            background = rest(radius)
            setOnFocusChangeListener { v, focused ->
                v.background = if (focused) plate(radius) else rest(radius)
                ink(v, focused)
            }
            fill(this, t)
        }
    }

    /** The plate under the focused item, as the settings panel's rows have. */
    private fun plate(radius: Int) = GradientDrawable().apply {
        cornerRadius = h.dp(radius).toFloat()
        setColor(h.ink.plate())
        h.ink.plateRim()?.let { setStroke(1, it) }
    }

    /** At rest: a faint fill on the card, so the tiles read as tiles. */
    private fun rest(radius: Int) = GradientDrawable().apply {
        cornerRadius = h.dp(radius).toFloat()
        setColor(h.ink.ink(0.07f))
    }

    private fun iconOf(v: View): ImageView = when (v) {
        is FrameLayout -> v.getChildAt(0) as ImageView // a round button
        else -> (v as LinearLayout).getChildAt(0).let { it as? ImageView ?: (it as FrameLayout).getChildAt(0) as ImageView }
    }

    private fun fill(v: View, t: ControlTile) {
        iconOf(v).setImageResource(t.icon())
        if (v is FrameLayout) { // a round button
            v.getChildAt(1).visibility = if (t.status().isNullOrEmpty()) View.GONE else View.VISIBLE
            ink(v, v.isFocused)
            if (v.isFocused) named(t, true)
            return
        }
        val texts = (v as LinearLayout).getChildAt(1) as LinearLayout
        val title = texts.getChildAt(0) as TextView
        title.text = t.title()
        val status = texts.getChildAt(1) as TextView
        val line = t.status()
        if (status.text.toString() != line.orEmpty()) status.text = line.orEmpty()
        status.visibility = if (line.isNullOrEmpty()) View.GONE else View.VISIBLE
        fit(title)
        fit(status)
        ink(v, v.isFocused)
    }

    /**
     * A name smaller until it fits its tile, down to 10sp, as Google TV's do ("Accessibility" on a half-width tile).
     * Measured by hand: Android's auto-size leaves single-line text alone. Before layout, once it has its width.
     */
    private fun fit(tv: TextView) {
        val full = tv.tag as? Float ?: return
        if (tv.width == 0) {
            tv.post { if (tv.width > 0) fit(tv) }
            return
        }
        val room = tv.width - tv.paddingLeft - tv.paddingRight
        var sp = full
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        while (sp > 10f && tv.paint.measureText(tv.text.toString()) > room) {
            sp -= 0.5f
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        }
    }

    private fun ink(v: View, focused: Boolean) {
        iconOf(v).setColorFilter(h.ink.icon(focused))
        if (v is FrameLayout) return
        val texts = (v as LinearLayout).getChildAt(1) as LinearLayout
        (texts.getChildAt(0) as TextView).setTextColor(if (focused) h.ink.focus() else h.ink.rest())
        (texts.getChildAt(1) as TextView).setTextColor(h.ink.value(focused))
    }

    private fun views(panel: ViewGroup): List<View> {
        val out = ArrayList<View>()
        fun walk(g: ViewGroup) {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c.getTag(R.id.controlTile) != null) out += c else if (c is ViewGroup) walk(c)
            }
        }
        walk(panel)
        return out
    }

    companion object {
        /** Google TV's places: the gear, then its profile (Plume's settings here). */
        val HEADER = listOf("system", "plume")
        /** Google TV's quick tiles, two across; its Google Home tile is Recent apps here. */
        val GRID = listOf("screensaver", "sources", "display", "sound", "wifi", "recents", "bluetooth", "accessibility")
        /** Where Google TV lists notifications. */
        val CARDS = listOf("media", "timer")
        /** Where Google TV has help. */
        const val FOOTER = "power"
        const val FIRST = "system" // focus on opening, as Google TV's gear
        const val WIDTH = 272 // dp, Google TV's panel on a 960dp-wide screen
        const val EDGE_X = 24 // dp from the screen's right edge
        const val EDGE_Y = 16 // dp from its top and bottom
        const val PAD = 14
        const val TILE_H = 52
        const val CARD_H = 56
        const val GAP = 8
        const val RADIUS = 12 // dp: tiles and cards are rounded rectangles, not Google TV's pills
        const val BUTTON = 40 // dp, a header button
        const val FOOTER_BUTTON = 34
    }
}
