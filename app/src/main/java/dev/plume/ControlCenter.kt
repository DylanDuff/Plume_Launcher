package dev.plume

import android.graphics.Rect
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
 * One tile of the control center. Everything it shows is read again on each refresh, so a tile follows what it
 * stands for (the network, a running timer) while the control center is open. [leaves]: OK takes the person
 * somewhere else (an app, a full-screen page), so the control center closes first; otherwise the tile's own menu
 * opens from it and the control center stays. [wide]: across the whole grid, first, and not moved or hidden.
 * [button]: a plain action, shown as a round icon in the row under the tiles; its name (and any status) shows under
 * the row while it has focus.
 */
internal class ControlTile(
    val key: String,
    val icon: () -> Int,
    val title: () -> String,
    val status: () -> String? = { null },
    val leaves: Boolean = true,
    val wide: Boolean = false,
    val button: Boolean = false,
    val run: (anchor: View) -> Unit,
)

/**
 * The control center: a glass card that drops from the one icon at the top right, as tvOS's does. What has live
 * status (now playing, the network, Sources, timers) is a tile, two across; the plain actions are a row of round icon
 * buttons over them. Hold OK on a tile to move or hide it; hidden tiles
 * wait at the bottom of the card, where OK puts one back. The order is saved under [PREF] (see [ControlTiles]).
 *
 * It is a view over the home screen, not a popup window, so Back can undo a move without closing it: MainActivity
 * hands it every key while it is open (see [key]).
 */
internal class ControlCenter(private val a: MainActivity) {
    private var card: LinearLayout? = null
    private var frame: View? = null // the card and its name line, as they sit on the home screen
    val open get() = card != null

    private var tiles: List<ControlTile> = emptyList()
    private var order: List<String> = emptyList() // the saved order, or the one on screen while a tile is moved
    private var moving: String? = null
    private var before: List<String> = emptyList() // the order when the move started, for Back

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
            setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10))
            elevation = a.dp(16).toFloat()
        }
        card = panel
        // The focused button's name sits over the card's top-left corner, on the wallpaper beside the icon, in the
        // top bar's colour (it is read against the same part of the picture).
        val name = a.label("", 13f).apply {
            setPadding(a.dp(4), 0, 0, a.dp(LABEL_GAP))
            a.ink(this, a.iconInk)
        }
        buttonName = name
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(LABEL_H)))
            addView(panel)
        }
        frame = box
        val root = a.findViewById<FrameLayout>(R.id.root)
        val button = a.controlButton
        val at = Rect(0, 0, button.width, button.height)
        root.offsetDescendantRectToMyCoords(button, at)
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply {
            // The card where it always was, under the icon; its name line above it, beside the icon.
            topMargin = at.bottom + a.dp(10) - a.dp(LABEL_H)
            // Its right edge on the icon's ring, so it drops from the icon.
            marginEnd = (root.width - at.right).coerceAtLeast(a.dp(24))
        })
        build(focus) // attached first: a view out of the window can't take focus
        a.homeFocusable(false)
        // It drops in from the icon: a short fall and a fade, both on the GPU.
        box.alpha = 0f
        box.translationY = -a.dp(8).toFloat()
        box.animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(MainActivity.DECELERATE).start()
        a.ui.postDelayed(tick, 1000)
    }

    fun close() {
        val panel = card ?: return
        if (moving != null) cancelMove()
        a.ui.removeCallbacks(tick)
        card = null
        buttonName = null
        a.findViewById<FrameLayout>(R.id.root).removeView(frame ?: panel)
        frame = null
        a.homeFocusable(true)
        a.controlButton.requestFocus()
    }

    /** The live lines (network, timer, update) again; the tiles stay where they are. Also when the network changes. */
    fun refresh() {
        val panel = card ?: return
        if (moving != null) return
        val now = a.controlTiles()
        // A tile that came or went (Sources with a new input, music that started): build the card again.
        if (now.map { it.key } != tiles.map { it.key }) return build((a.currentFocus?.getTag(R.id.controlTile) as? String))
        for (v in views(panel)) {
            val t = now.firstOrNull { it.key == v.getTag(R.id.controlTile) } ?: continue
            fill(v, t)
        }
    }

    /** Does [v] belong to the control center (holding OK on it is the control center's business)? */
    fun owns(v: View) = v.getTag(R.id.controlTile) != null

    /** Hold OK on a tile: move it, or hide it (Plume settings always stays, as the way to every other setting). */
    fun hold(v: View) {
        val key = v.getTag(R.id.controlTile) as? String ?: return
        if (tiles.firstOrNull { it.key == key }?.wide != false) return
        a.holdMenu(v, listOfNotNull(
            a.getString(R.string.cc_move) to { startMove(key) },
            if (key == REQUIRED) null else a.getString(R.string.cc_hide) to {
                val at = shown().indexOfFirst { it.key == key }
                save(ControlTiles.hide(order, key, REQUIRED))
                // Focus stays in the same place: on the tile that moved up into it, or the last one.
                build(shown().let { it.getOrNull(at) ?: it.lastOrNull() }?.key)
            },
        ), below = true)
    }

    /** Every key while the control center is open. False lets it go on as usual (OK clicks and holds, Home, volume). */
    fun key(e: KeyEvent, confirm: Boolean): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (!down) if (moving != null) cancelMove() else close()
            return true
        }
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> 0
        }
        val key = moving
        if (key != null) {
            if (confirm) { if (!down) place(); return true }
            if (dir == 0) return false
            if (down) {
                val dx = if (dir == View.FOCUS_LEFT) -1 else if (dir == View.FOCUS_RIGHT) 1 else 0
                val dy = if (dir == View.FOCUS_UP) -1 else if (dir == View.FOCUS_DOWN) 1 else 0
                // A tile moves among the tiles (two across), a button along the buttons' one row.
                val button = tiles.firstOrNull { it.key == key }?.button == true
                val group = shown().filter { it.button == button }.map { it.key }
                val stepped = ControlTiles.step(order, group, key, dx, dy, if (button) group.size.coerceAtLeast(1) else ControlTiles.COLUMNS)
                if (stepped != order) { order = stepped; build(key) }
            }
            return true
        }
        if (dir == 0) return false
        // Focus stays in the card: the home screen behind it is not reachable while it is open.
        if (down) {
            val panel = card ?: return true
            val from = a.currentFocus?.takeIf { it.isDescendantOf(panel) }
            (if (from == null) firstTile(panel) else FocusFinder.getInstance().findNextFocus(panel, from, dir))?.requestFocus()
        }
        return true
    }

    private fun View.isDescendantOf(parent: View): Boolean {
        var v: View? = this
        while (v != null) { if (v === parent) return true; v = v.parent as? View }
        return false
    }

    private fun shown() = tiles.filter { !it.wide && it.key in order }.sortedBy { order.indexOf(it.key) }

    private fun startMove(key: String) {
        before = order
        moving = key
        build(key)
    }

    private fun place() {
        moving = null
        save(order)
        build(a.currentFocus?.getTag(R.id.controlTile) as? String)
    }

    private fun cancelMove() {
        val key = moving
        moving = null
        order = before
        build(key)
    }

    private fun save(list: List<String>) {
        order = list
        a.prefs.edit().putString(PREF, list.joinToString(",")).apply()
    }

    /** The name (and status) of the focused button, over the card's top-left corner; empty while a tile has focus. */
    private var buttonName: TextView? = null

    /**
     * The card's content again: the buttons' row, the wide tile, the status tiles two across (an odd
     * last one across both), the hidden ones, and the hint while one is moved.
     */
    private fun build(focus: String?) {
        val panel = card ?: return
        tiles = a.controlTiles()
        // Parsed against every key, not the tiles there now: Sources away for a while (no input) keeps its place.
        if (moving == null) order = ControlTiles.parse(a.prefs.getString(PREF, null), KEYS, REQUIRED)
        panel.removeAllViews()
        val gap = a.dp(GAP)
        val full = a.dp(TILE_W) * ControlTiles.COLUMNS + gap * (ControlTiles.COLUMNS - 1)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        // The buttons' row first (its name line is over the card, see show), then the tiles under it.
        val buttons = shown().filter { it.button }
        buttonName?.text = ""
        if (buttons.isNotEmpty()) {
            // Spread across the card's width, so the row lines up with the tiles under it.
            val size = a.dp(BUTTON)
            val space = if (buttons.size > 1) (full - size * buttons.size) / (buttons.size - 1) else 0
            panel.addView(LinearLayout(a).apply {
                clipChildren = false
                buttons.forEachIndexed { j, t -> addView(button(t), LinearLayout.LayoutParams(size, size).apply { if (j > 0) marginStart = space }) }
            }, LinearLayout.LayoutParams(wrap, wrap).apply { bottomMargin = a.dp(12) })
        }
        tiles.filter { it.wide }.forEach { t ->
            panel.addView(tile(t), LinearLayout.LayoutParams(full, a.dp(TILE_H)).apply { bottomMargin = gap })
        }
        shown().filter { !it.button }.chunked(ControlTiles.COLUMNS).forEachIndexed { i, row ->
            panel.addView(LinearLayout(a).apply {
                clipChildren = false
                row.forEachIndexed { j, t ->
                    val w = if (row.size == 1) full else a.dp(TILE_W)
                    addView(tile(t), LinearLayout.LayoutParams(w, a.dp(TILE_H)).apply { if (j > 0) marginStart = gap })
                }
            }, LinearLayout.LayoutParams(wrap, wrap).apply { if (i > 0) topMargin = gap })
        }
        hiddenRow()?.let { panel.addView(it) }
        if (moving != null) panel.addView(a.label(a.getString(R.string.cc_hint_move), 12f).apply {
            setTextColor(a.valueInk())
            a.panelShadow(this)
            setPadding(a.dp(4), a.dp(10), a.dp(4), 0)
        })
        val target = views(panel).firstOrNull { it.getTag(R.id.controlTile) == focus } ?: firstTile(panel)
        target?.requestFocus()
    }

    /**
     * A round icon button for a plain action. Its name shows in the line under the row while it has focus; a dot on it
     * says it has something to tell (Plume settings: an update), and the name line says what.
     */
    private fun button(t: ControlTile): View {
        val lifted = t.key == moving
        val icon = ImageView(a)
        val dot = View(a).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(MainActivity.BADGE) } }
        return FrameLayout(a).apply {
            addView(icon, FrameLayout.LayoutParams(a.dp(22), a.dp(22), Gravity.CENTER))
            addView(dot, FrameLayout.LayoutParams(a.dp(8), a.dp(8), Gravity.TOP or Gravity.END).apply { setMargins(0, a.dp(3), a.dp(3), 0) })
            setTag(R.id.controlTile, t.key)
            contentDescription = t.title()
            isFocusable = true
            isClickable = true
            background = round(lifted, false)
            setOnClickListener { v ->
                if (moving != null) return@setOnClickListener
                if (t.leaves) close()
                t.run(v)
            }
            setOnLongClickListener { v -> a.holdFromView(v); true }
            setOnFocusChangeListener { v, focused ->
                v.background = round(lifted, focused)
                ink(v, focused)
                if (focused) name(t)
            }
            fill(this, t)
        }
    }

    private fun round(lifted: Boolean, focused: Boolean) = (if (focused) a.plate(BUTTON / 2) else GradientDrawable().apply {
        cornerRadius = a.dp(BUTTON / 2).toFloat()
        setColor(a.ink(0.07f))
    }).also { if (lifted) it.setStroke(a.dp(2), a.focusInk()) }

    /** The buttons' name line: the focused one's name, with its status after it. */
    private fun name(t: ControlTile) {
        buttonName?.text = listOfNotNull(t.title(), t.status()).joinToString("  ·  ")
    }

    /** Hidden tiles as small icons under the grid: OK puts one back at the end. None while a tile is moved. */
    private fun hiddenRow(): View? {
        if (moving != null) return null
        val hidden = tiles.filter { !it.wide && it.key !in order }
        if (hidden.isEmpty()) return null
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(4), a.dp(12), 0, 0)
            addView(a.label(a.getString(R.string.cc_hidden), 12f).apply { setTextColor(a.valueInk()); a.panelShadow(this) })
            addView(LinearLayout(a).apply {
                for (t in hidden) addView(ImageView(a).apply {
                    setImageResource(t.icon())
                    contentDescription = t.title()
                    setColorFilter(a.restInk())
                    setPadding(a.dp(9), a.dp(9), a.dp(9), a.dp(9))
                    isFocusable = true
                    setOnFocusChangeListener { v, focused ->
                        v.background = if (focused) a.plate(20) else null
                        setColorFilter(if (focused) a.focusInk() else a.restInk())
                    }
                    setOnClickListener {
                        save(ControlTiles.show(order, t.key))
                        build(t.key)
                    }
                }, LinearLayout.LayoutParams(a.dp(40), a.dp(40)).apply { if (childCount > 0) marginStart = a.dp(6) })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(4) })
        }
    }

    /** A tile: its icon, then its name over its status line. Focus lights it with the settings panel's plate. */
    private fun tile(t: ControlTile): View {
        val icon = ImageView(a)
        val title = a.label("", 14f).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; a.panelShadow(this) }
        val status = a.label("", 12f).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; a.panelShadow(this) }
        val texts = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(status)
        }
        val lifted = t.key == moving
        return LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(12), 0, a.dp(10), 0)
            addView(icon, LinearLayout.LayoutParams(a.dp(22), a.dp(22)).apply { marginEnd = a.dp(12) })
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            setTag(R.id.controlTile, t.key)
            isFocusable = true
            isClickable = true
            background = rest(lifted)
            setOnClickListener { v ->
                if (moving != null) return@setOnClickListener
                if (t.leaves) close()
                t.run(v)
            }
            setOnLongClickListener { v -> a.holdFromView(v); true }
            setOnFocusChangeListener { v, focused ->
                v.background = if (focused) a.plate(12).also { if (lifted) it.setStroke(a.dp(2), a.focusInk()) } else rest(lifted)
                ink(v, focused)
                if (focused) buttonName?.text = "" // a tile shows its own name
            }
            fill(this, t)
        }
    }

    /** A tile at rest: a faint fill on the card, so the grid reads as tiles; a ring while it is being moved. */
    private fun rest(lifted: Boolean) = GradientDrawable().apply {
        cornerRadius = a.dp(12).toFloat()
        setColor(a.ink(0.07f))
        if (lifted) setStroke(a.dp(2), a.focusInk())
    }

    private fun fill(v: View, t: ControlTile) {
        if (v is FrameLayout) { // a button
            (v.getChildAt(0) as ImageView).setImageResource(t.icon())
            v.getChildAt(1).visibility = if (t.status().isNullOrEmpty()) View.GONE else View.VISIBLE
            ink(v, v.isFocused)
            if (v.isFocused) name(t)
            return
        }
        val row = v as LinearLayout
        (row.getChildAt(0) as ImageView).setImageResource(t.icon())
        val texts = row.getChildAt(1) as LinearLayout
        (texts.getChildAt(0) as TextView).text = t.title()
        val status = texts.getChildAt(1) as TextView
        val line = t.status()
        if (status.text.toString() != line.orEmpty()) status.text = line.orEmpty()
        status.visibility = if (line.isNullOrEmpty()) View.GONE else View.VISIBLE
        ink(v, v.isFocused)
    }

    private fun ink(v: View, focused: Boolean) {
        if (v is FrameLayout) return (v.getChildAt(0) as ImageView).setColorFilter(a.iconInk(focused))
        val row = v as LinearLayout
        (row.getChildAt(0) as ImageView).setColorFilter(a.iconInk(focused))
        val texts = row.getChildAt(1) as LinearLayout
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

    private fun firstTile(panel: ViewGroup) = views(panel).firstOrNull()

    companion object {
        const val PREF = "control_center"
        /** Every tile that can be moved or hidden, in the default order (MainActivity.controlTiles). */
        val KEYS = listOf("wifi", "sources", "timer", "apps", "recents", "system", "plume", "screensaver", "power")
        const val REQUIRED = "plume" // Plume settings: the way to every other setting, so it can't be hidden
        const val TILE_W = 172 // dp
        const val TILE_H = 58
        const val GAP = 8
        const val BUTTON = 44 // dp, a round button
        const val LABEL_H = 26 // dp, the name line over the card
        const val LABEL_GAP = 6 // dp from its text to the card
    }
}
