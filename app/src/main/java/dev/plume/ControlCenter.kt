package dev.plume

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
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
 * The control center, laid out as Google TV's own panel, in Plume's glass: a full-height card on the right. At the
 * top, the date and time, with Android's settings (the gear) and Plume's settings where Google TV has the profile.
 * Then the quick tiles two across, in Google TV's places ([GRID]), now playing and timers where it lists
 * notifications ([CARDS]), and power in the footer where it has help. The places are fixed, as on Google TV; an item
 * that isn't there (no inputs, nothing playing) leaves the rest to close up.
 *
 * It is a view over the home screen, not a popup window: MainActivity hands it every key while it is open (see [key]).
 */
internal class ControlCenter(private val a: MainActivity) {
    private var card: LinearLayout? = null
    val open get() = card != null

    private var tiles: List<ControlTile> = emptyList()
    private var date: TextView? = null
    private var time: TextView? = null
    private var headerName: TextView? = null // the focused header button's name, under the buttons

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            a.ui.postDelayed(this, 1000)
        }
    }

    fun toggle() = if (open) close() else show()

    fun show(focus: String? = null) {
        if (open) return
        val panel = a.menuSurface().apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(PAD), a.dp(PAD), a.dp(PAD), a.dp(10))
            elevation = a.dp(16).toFloat()
        }
        card = panel
        val root = a.findViewById<FrameLayout>(R.id.root)
        root.addView(panel, FrameLayout.LayoutParams(a.dp(WIDTH), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END).apply {
            setMargins(0, a.dp(EDGE_Y), a.dp(EDGE_X), a.dp(EDGE_Y))
        })
        build(focus ?: FIRST) // attached first: a view out of the window can't take focus
        a.homeFocusable(false)
        // It slides in from the right edge, as Google TV's does: a short move and a fade, both on the GPU.
        panel.alpha = 0f
        panel.translationX = a.dp(24).toFloat()
        panel.animate().alpha(1f).translationX(0f).setDuration(200).setInterpolator(MainActivity.DECELERATE).start()
        a.ui.postDelayed(tick, 1000)
    }

    fun close() {
        val panel = card ?: return
        a.ui.removeCallbacks(tick)
        card = null
        date = null
        time = null
        headerName = null
        a.findViewById<FrameLayout>(R.id.root).removeView(panel)
        a.homeFocusable(true)
        a.controlButton.requestFocus()
    }

    /** The clock and the live lines (network, timer, now playing) again. Also when the network changes. */
    fun refresh() {
        val panel = card ?: return
        val now = a.controlTiles()
        // An item that came or went (Sources with a new input, music that started): build the card again.
        if (now.map { it.key } != tiles.map { it.key }) return build(a.currentFocus?.getTag(R.id.controlTile) as? String)
        clock()
        for (v in views(panel)) {
            val t = now.firstOrNull { it.key == v.getTag(R.id.controlTile) } ?: continue
            fill(v, t)
        }
    }

    /** Does [v] belong to the control center? Holding OK on it does nothing: its places are fixed. */
    fun owns(v: View) = v.getTag(R.id.controlTile) != null

    /** Every key while the control center is open. False lets it go on as usual (OK clicks, Home, volume). */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (!down) close()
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
            val from = a.currentFocus?.takeIf { it.isDescendantOf(panel) }
            (if (from == null) views(panel).firstOrNull() else FocusFinder.getInstance().findNextFocus(panel, from, dir))?.requestFocus()
        }
        return true
    }

    private fun View.isDescendantOf(parent: View): Boolean {
        var v: View? = this
        while (v != null) { if (v === parent) return true; v = v.parent as? View }
        return false
    }

    private fun clock() {
        date?.text = a.findViewById<TextView>(R.id.date).text
        time?.text = a.findViewById<TextView>(R.id.clock).text
    }

    /** The card's content again: header, grid, cards, then the footer at the bottom. */
    private fun build(focus: String?) {
        val panel = card ?: return
        tiles = a.controlTiles()
        val byKey = tiles.associateBy { it.key }
        panel.removeAllViews()
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val inner = a.dp(WIDTH - PAD * 2)

        // Header: the date over the time; the gear and Plume's settings on the right, the focused one named under them.
        val texts = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            date = a.label("", 13f).apply { setTextColor(a.valueInk()); a.panelShadow(this) }
            time = a.label("", 24f).apply {
                setTextColor(a.focusInk())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                a.panelShadow(this)
            }
            addView(date)
            addView(time)
        }
        val buttons = LinearLayout(a).apply {
            gravity = Gravity.END // the column gives it its full width: the buttons go to its right
            clipChildren = false
            HEADER.mapNotNull { byKey[it] }.forEachIndexed { i, t ->
                addView(button(t, BUTTON), LinearLayout.LayoutParams(a.dp(BUTTON), a.dp(BUTTON)).apply { if (i > 0) marginStart = a.dp(8) })
            }
        }
        val name = a.label("", 12f).apply {
            gravity = Gravity.END
            setTextColor(a.valueInk())
            a.panelShadow(this)
        }
        headerName = name
        panel.addView(LinearLayout(a).apply {
            gravity = Gravity.TOP
            clipChildren = false
            addView(texts, LinearLayout.LayoutParams(0, wrap, 1f))
            // A set width: measured from its contents, the column took the name line's width and pushed the second
            // button off the card.
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                clipChildren = false
                addView(buttons)
                addView(name, LinearLayout.LayoutParams(match, a.dp(20)).apply { topMargin = a.dp(4) })
            }, LinearLayout.LayoutParams(a.dp(BUTTON * 2 + 8 + 24), wrap))
        }, LinearLayout.LayoutParams(match, wrap))
        clock()

        // The quick tiles, two across.
        val tileW = (inner - a.dp(GAP)) / 2
        GRID.mapNotNull { byKey[it] }.chunked(2).forEachIndexed { i, row ->
            panel.addView(LinearLayout(a).apply {
                clipChildren = false
                row.forEachIndexed { j, t ->
                    addView(tile(t), LinearLayout.LayoutParams(tileW, a.dp(TILE_H)).apply { if (j > 0) marginStart = a.dp(GAP) })
                }
            }, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = a.dp(if (i == 0) 14 else GAP) })
        }

        // Where Google TV lists notifications: what plays now, and timers.
        CARDS.mapNotNull { byKey[it] }.forEach { t ->
            panel.addView(card(t), LinearLayout.LayoutParams(inner, a.dp(CARD_H)).apply { topMargin = a.dp(GAP) }) // the grid's own gap
        }

        // The footer, at the bottom of the card: Plume's name where Google TV has its own, power where it has help.
        panel.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))
        panel.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(a.label("Plume", 15f).apply { // the brand, as Google TV writes its own
                setTextColor(a.restInk())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                a.panelShadow(this)
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            byKey[FOOTER]?.let { addView(button(it, FOOTER_BUTTON), LinearLayout.LayoutParams(a.dp(FOOTER_BUTTON), a.dp(FOOTER_BUTTON))) }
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
        val icon = ImageView(a)
        val dot = View(a).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(MainActivity.BADGE) } }
        return FrameLayout(a).apply {
            addView(icon, FrameLayout.LayoutParams(a.dp(size * 9 / 20), a.dp(size * 9 / 20), Gravity.CENTER))
            addView(dot, FrameLayout.LayoutParams(a.dp(8), a.dp(8), Gravity.TOP or Gravity.END).apply { setMargins(0, a.dp(2), a.dp(2), 0) })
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

    private fun round(size: Int, focused: Boolean) = if (focused) a.plate(size / 2) else GradientDrawable().apply {
        cornerRadius = a.dp(size / 2).toFloat()
        setColor(a.ink(0.07f))
    }

    /** The header's name line shows the focused header button's name, as "All settings" sits under Google TV's gear. */
    private fun named(t: ControlTile, focused: Boolean) {
        if (t.key !in HEADER) return
        if (focused) headerName?.text = listOfNotNull(t.title(), t.status()).joinToString("  ·  ")
        else if (a.currentFocus?.getTag(R.id.controlTile) !in HEADER) headerName?.text = ""
    }

    /** A quick tile: a rounded rectangle with its icon, its name, and a status line when it has one (the network, inputs). */
    private fun tile(t: ControlTile): View = row(t, RADIUS, 16, 13f, 11f, null)

    /** A card where Google TV has notifications: its icon in a circle, its name over its status. */
    private fun card(t: ControlTile): View = row(t, RADIUS, 16, 13f, 11f, 30)

    private fun row(t: ControlTile, radius: Int, iconSize: Int, titleSp: Float, statusSp: Float, circle: Int?): View {
        val icon = ImageView(a)
        val holder: View = if (circle == null) icon else FrameLayout(a).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(a.ink(0.1f)) }
            addView(icon, FrameLayout.LayoutParams(a.dp(iconSize), a.dp(iconSize), Gravity.CENTER))
        }
        fun line(sp: Float) = a.label("", sp).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            tag = sp // its full size, for fit
            a.panelShadow(this)
        }
        val title = line(titleSp)
        val status = line(statusSp)
        val texts = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(titleSp.toInt() + 6)))
            addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(statusSp.toInt() + 5)))
        }
        val side = circle ?: iconSize
        return LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(12), 0, a.dp(8), 0)
            addView(holder, LinearLayout.LayoutParams(a.dp(side), a.dp(side)).apply { marginEnd = a.dp(8) })
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            runs(t)
            background = rest(radius)
            setOnFocusChangeListener { v, focused ->
                v.background = if (focused) a.plate(radius) else rest(radius)
                ink(v, focused)
            }
            fill(this, t)
        }
    }

    /** At rest: a faint fill on the card, so the tiles read as tiles. */
    private fun rest(radius: Int) = GradientDrawable().apply {
        cornerRadius = a.dp(radius).toFloat()
        setColor(a.ink(0.07f))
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
        iconOf(v).setColorFilter(a.iconInk(focused))
        if (v is FrameLayout) return
        val texts = (v as LinearLayout).getChildAt(1) as LinearLayout
        (texts.getChildAt(0) as TextView).setTextColor(if (focused) a.focusInk() else a.restInk())
        (texts.getChildAt(1) as TextView).setTextColor(a.valueInk(focused))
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
