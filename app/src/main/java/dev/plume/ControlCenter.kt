package dev.plume

import android.content.Context
import android.graphics.Rect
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
import android.widget.ScrollView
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
    /** Its choices, for an item that opens into the panel itself (Sources) instead of running [run]. */
    val expand: (() -> List<ControlChoice>)? = null,
    /** What plays now: the player it shows and controls, as its own card ([ControlMedia]). */
    val player: (() -> android.media.session.MediaController?)? = null,
    /** Its choices opened as tiles two across, like the panel's own (Home), rather than a list. */
    val grid: Boolean = false,
    val run: (anchor: View) -> Unit,
)

/**
 * One choice inside an item opened into the panel (an input of Sources): OK runs it and closes the panel; holding OK
 * runs [hold] where there is one (on the home screen: an input in or out of the home row). [icon] and [status] are read
 * again each second while it shows, as a Home Assistant light changes under it. [stays]: OK leaves the panel open (a
 * switch, whose new state shows in the row).
 */
internal class ControlChoice(val label: String, val icon: () -> android.graphics.drawable.Drawable?, val status: () -> String?,
                             val hold: (() -> Unit)? = null, val stays: Boolean = false,
                             /** Holding OK opens these inside the panel, in place of [hold] (a light's brightness and colour). */
                             val detail: (() -> List<ControlSetting>)? = null, val run: () -> Unit) {
    constructor(label: String, icon: android.graphics.drawable.Drawable?, status: String?, hold: (() -> Unit)? = null, run: () -> Unit) :
        this(label, { icon }, { status }, hold, false, null, run)
}

/**
 * One control on a choice's detail page: its name and [value], read again each second. Left and Right [step] it; OK
 * [run]s it, or steps it on when it has no run of its own. [level] (0–1) draws a bar under it; [swatch], a colour by the value.
 */
internal class ControlSetting(val label: String, val value: () -> String, val level: (() -> Float?)? = null,
                              val swatch: (() -> Int?)? = null, val step: ((Int) -> Unit)? = null, val run: (() -> Unit)? = null)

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
 * top, the date and time, with power, Plume's settings and Android's settings (the gear) where Google TV has the
 * profile. What plays now comes next, while something plays ([ControlMedia]). Then the quick tiles two across, in
 * Google TV's places ([GRID]), and timers where it lists notifications ([CARDS]). No footer. The places are fixed, as on Google TV; an item
 * that isn't there (no inputs, nothing playing) leaves the rest to close up.
 *
 * On the home screen it is a view over the page, not a popup window: MainActivity hands it every key while it is open
 * (see [key]). Over an app the Home service does (see ControlOverlay).
 */
internal class ControlCenter(private val h: ControlHost) {
    private val ui = Handler(Looper.getMainLooper())
    private var card: LinearLayout? = null
    private var stage: FrameLayout? = null // fills the card: the content, and an opened item over it
    private var content: LinearLayout? = null
    private var opened: View? = null // an item opened into the panel (see expand)
    private var openedFrom: View? = null
    private val choiceRows = ArrayList<() -> Unit>() // the opened item's rows, each reading its icon and status again
    private var openedHead: Pair<ImageView, TextView>? = null // the opened item's icon and name
    private var openedScroll: ScrollView? = null
    private var detailFrom: View? = null // the choice whose detail page shows, focused again on Back
    private var detailBack: (() -> Unit)? = null
    val open get() = card != null

    private var tiles: List<ControlTile> = emptyList()
    private var date: TextView? = null
    private var time: TextView? = null
    private var headerName: TextView? = null // the focused header button's name, under the buttons
    private var media: ControlMedia? = null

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
            setPadding(h.dp(PAD), h.dp(PAD), h.dp(PAD), h.dp(PAD)) // even all round
            elevation = h.dp(16).toFloat()
        }
        card = panel
        val box = LinearLayout(h.context).apply { orientation = LinearLayout.VERTICAL }
        content = box
        stage = FrameLayout(h.context).apply {
            clipChildren = false
            addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        panel.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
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
        stage = null
        content = null
        opened = null
        openedFrom = null
        choiceRows.clear()
        openedHead = null
        openedScroll = null
        detailFrom = null
        detailBack = null
        date = null
        time = null
        headerName = null
        media = null
        h.detach(panel)
        h.closed()
    }

    /** The clock and the live lines (network, timer, now playing) again. Also when the network changes. */
    fun refresh() {
        val panel = card ?: return
        // An opened item keeps its list as it was opened; only its rows' icons and statuses follow.
        if (opened != null) {
            clock()
            choiceRows.forEach { it() }
            return
        }
        val now = h.items()
        // An item that came or went (Sources with a new input, music that started): build the card again.
        if (now.map { it.key } != tiles.map { it.key }) return build(focused()?.getTag(R.id.controlTile) as? String)
        clock()
        media?.fill()
        for (v in views(panel)) {
            val t = now.firstOrNull { it.key == v.getTag(R.id.controlTile) } ?: continue
            fill(v, t)
        }
    }

    /** Does [v] belong to the control center? Holding OK there is the control center's (see [hold]). */
    fun owns(v: View) = v.getTag(R.id.controlTile) != null || v.getTag(R.id.controlChoice) != null

    /** Hold OK on [v]: a choice's detail page or its own hold, if it has one; on an item nothing, as its place is fixed. */
    fun hold(v: View) {
        val c = v.getTag(R.id.controlChoice) as? ControlChoice ?: return
        if (detailFrom != null) return
        val detail = c.detail
        if (detail != null) openDetail(v, c, detail()) else c.hold?.invoke()
    }

    /** Every key while the control center is open. False lets it go on as usual (OK clicks on Home, Home, volume). */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (!down) when {
                detailFrom != null -> detailBack?.invoke()
                opened != null -> collapse()
                else -> close()
            }
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!h.routesKeys) return false // the activity clicks the focused view itself
            // Over an app the hold is told by how long OK was down, as the Home key is: this TV's remote doesn't
            // reliably send key repeats.
            if (!down && !e.isCanceled) card?.let { h.focused(it) }?.let { v ->
                if (e.eventTime - e.downTime >= HomeOverride.LONG_PRESS_MS) hold(v) else v.performClick()
            }
            return true
        }
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> return false
        }
        // A detail page's setting steps with Left and Right.
        val setting = focused()?.takeIf { dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT }?.getTag(R.id.controlSetting) as? ControlSetting
        if (setting?.step != null) {
            if (down) {
                setting.step.invoke(if (dir == View.FOCUS_LEFT) -1 else 1)
                choiceRows.forEach { it() }
            }
            return true
        }
        // Focus stays in the card: the home screen behind it is not reachable while it is open.
        if (down) {
            // An opened item keeps focus in its own list.
            val panel = (opened ?: card) as? ViewGroup ?: return true
            val from = focused()?.takeIf { it.isDescendantOf(panel) }
            (if (from == null) focusables(panel).firstOrNull() else FocusFinder.getInstance().findNextFocus(panel, from, dir))?.requestFocus()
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

    private fun focusables(g: ViewGroup): List<View> = g.getFocusables(View.FOCUS_DOWN)

    /** The card's content again: header, grid, cards, then the footer at the bottom. */
    private fun build(focus: String?) {
        val panel = content ?: return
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
            }, LinearLayout.LayoutParams(h.dp(BUTTON * HEADER.size + 8 * (HEADER.size - 1) + 24), wrap))
        }, LinearLayout.LayoutParams(match, wrap))
        clock()

        // What plays now, at the top while something plays, with its own controls.
        media = byKey["media"]?.let { t -> t.player?.let { ControlMedia(h, t, it) } }?.also { m ->
            panel.addView(m.view, LinearLayout.LayoutParams(inner, h.dp(ControlMedia.HEIGHT)).apply { topMargin = h.dp(14) })
            m.fill()
        }

        // The quick tiles, two across.
        val tileW = (inner - h.dp(GAP)) / 2
        GRID.mapNotNull { byKey[it] }.chunked(2).forEachIndexed { i, row ->
            panel.addView(LinearLayout(h.context).apply {
                clipChildren = false
                row.forEachIndexed { j, t ->
                    addView(tile(t), LinearLayout.LayoutParams(tileW, h.dp(TILE_H)).apply { if (j > 0) marginStart = h.dp(GAP) })
                }
            }, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = h.dp(if (i == 0 && media == null) 14 else GAP) })
        }

        // Where Google TV lists notifications: what plays now, and timers.
        CARDS.mapNotNull { byKey[it] }.forEach { t ->
            panel.addView(card(t), LinearLayout.LayoutParams(inner, h.dp(CARD_H)).apply { topMargin = h.dp(GAP) }) // the grid's own gap
        }

        val target = views(panel).firstOrNull { it.getTag(R.id.controlTile) == (focus ?: DEFAULT) } ?: views(panel).firstOrNull()
        target?.requestFocus()
    }

    /** OK on an item: close first if it goes somewhere else, then run it. */
    private fun View.runs(t: ControlTile) {
        setTag(R.id.controlTile, t.key)
        isFocusable = true
        isClickable = true
        setOnClickListener { v ->
            if (opened != null) return@setOnClickListener
            if (t.expand != null) return@setOnClickListener expand(v, t)
            if (t.leaves) close()
            t.run(v)
        }
    }

    /**
     * Opens [t] into the panel, as iOS's control center opens a control: its tile grows from where it is to fill the
     * panel under the header, the other items fade away, and its choices fade in inside it. Back reverses it.
     */
    private fun expand(tile: View, t: ControlTile) {
        val stage = stage ?: return
        val content = content ?: return
        val choices = t.expand?.invoke().orEmpty()
        if (choices.isEmpty()) return
        val from = Rect(0, 0, tile.width, tile.height).also { stage.offsetDescendantRectToMyCoords(tile, it) }
        val first = content.getChildAt(1) ?: return // the first grid row: the opened item starts where the grid does
        val to = Rect(0, first.top, stage.width, stage.height)
        choiceRows.clear()
        val list = LinearLayout(h.context).apply {
            orientation = LinearLayout.VERTICAL
            if (t.grid) {
                // Tiles two across, as the panel's own, each the width of a grid tile.
                setPadding(h.dp(GRID_PAD), h.dp(4), h.dp(GRID_PAD), h.dp(GRID_PAD))
                val w = (to.width() - h.dp(GRID_PAD * 2 + GAP)) / 2
                choices.chunked(2).forEach { pair ->
                    addView(LinearLayout(h.context).apply {
                        pair.forEachIndexed { j, c ->
                            addView(choiceTile(c), LinearLayout.LayoutParams(w, h.dp(TILE_H)).apply { if (j > 0) marginStart = h.dp(GAP) })
                        }
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = h.dp(GAP) })
                }
            } else {
                setPadding(h.dp(6), h.dp(4), h.dp(6), h.dp(6))
                for (c in choices) addView(choice(c), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h.dp(CHOICE_H)).apply { topMargin = h.dp(4) })
            }
        }
        val title = h.label(t.title(), 15f).apply {
            setTextColor(h.ink.focus())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            h.shadow(this)
        }
        val headIcon = ImageView(h.context).apply { setImageResource(t.icon()); setColorFilter(h.ink.focus()) }
        openedHead = headIcon to title
        val scroll = ScrollView(h.context).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(list)
        }
        openedScroll = scroll
        val inner = LinearLayout(h.context).apply {
            orientation = LinearLayout.VERTICAL
            alpha = 0f
            addView(LinearLayout(h.context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(h.dp(12), h.dp(12), h.dp(12), h.dp(4))
                addView(headIcon, LinearLayout.LayoutParams(h.dp(18), h.dp(18)).apply { marginEnd = h.dp(10) })
                addView(title)
            })
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        // Laid out once at its full size; only its rounded outline grows from the tile (see reveal), so no frame lays
        // anything out again.
        val box = FrameLayout(h.context).apply {
            background = rest(RADIUS)
            addView(inner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        opened = box
        openedFrom = tile
        stage.addView(box, FrameLayout.LayoutParams(to.width(), to.height()).apply { leftMargin = to.left; topMargin = to.top })
        content.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        // A view's animator keeps its last start delay: reset it, or the close's delay holds this fade back.
        for (i in 1 until content.childCount) content.getChildAt(i).animate().alpha(0f).setStartDelay(0).setDuration(FADE_MS).start()
        // The choices come in while it grows, from about halfway, so it never stands open and empty.
        inner.animate().alpha(1f).setStartDelay(GROW_MS / 3).setDuration(GROW_MS * 2 / 3).start()
        reveal(box, from.relativeTo(to), Rect(0, 0, to.width(), to.height()), GROW_MS, MainActivity.EASE) {
            focusables(list).firstOrNull()?.requestFocus()
        }
    }

    private fun Rect.relativeTo(r: Rect) = Rect(left - r.left, top - r.top, right - r.left, bottom - r.top)

    /** Back from an opened item: its choices fade, it shrinks back into its tile, and the other items come back. */
    private fun collapse() {
        val box = opened ?: return
        val stage = stage ?: return
        val content = content ?: return
        val tile = openedFrom
        val at = Rect(box.left, box.top, box.right, box.bottom)
        val to = tile?.let { Rect(0, 0, it.width, it.height).also { r -> stage.offsetDescendantRectToMyCoords(it, r) } } ?: at
        // The choices go first and quickly; the other items come back once the box is mostly shrunk, so the two
        // never show through each other.
        (box as ViewGroup).getChildAt(0).animate().alpha(0f).setStartDelay(0).setDuration(FADE_MS / 2).start()
        for (i in 1 until content.childCount) content.getChildAt(i).animate().alpha(1f).setStartDelay(SHRINK_MS / 2).setDuration(FADE_MS).start()
        reveal(box, Rect(0, 0, at.width(), at.height()), to.relativeTo(at), SHRINK_MS, MainActivity.STANDARD) {
            stage.removeView(box)
            opened = null
            openedFrom = null
            choiceRows.clear()
            openedHead = null
            openedScroll = null
            content.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            tile?.requestFocus()
        }
    }

    /**
     * A choice's detail page, in place of the opened item's choices: its own name and icon at the top, then its settings.
     * It slides in from the right; Back slides the choices back and focuses [from] again.
     */
    private fun openDetail(from: View, c: ControlChoice, settings: List<ControlSetting>) {
        val scroll = openedScroll ?: return
        val (icon, title) = openedHead ?: return
        if (settings.isEmpty()) return
        val choices = scroll.getChildAt(0)
        val before = title.text to icon.drawable
        val rows = ArrayList<() -> Unit>()
        val list = LinearLayout(h.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(h.dp(6), h.dp(4), h.dp(6), h.dp(6))
            for (s in settings) addView(setting(s, rows), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h.dp(SETTING_H)).apply { topMargin = h.dp(4) })
        }
        fun swap(content: View, dir: Int) {
            scroll.removeAllViews()
            scroll.addView(content)
            scroll.scrollTo(0, 0)
            scroll.alpha = 0f
            scroll.translationX = h.dp(24) * dir.toFloat()
            scroll.animate().alpha(1f).translationX(0f).setDuration(FADE_MS).setInterpolator(MainActivity.DECELERATE).start()
        }
        val kept = ArrayList(choiceRows)
        detailFrom = from
        detailBack = {
            choiceRows.clear()
            choiceRows += kept
            title.text = before.first
            icon.setImageDrawable(before.second)
            detailFrom = null
            detailBack = null
            swap(choices, -1)
            from.requestFocus()
        }
        title.text = c.label
        c.icon()?.let { icon.setImageDrawable(it.constantState?.newDrawable()?.mutate() ?: it) }
        swap(list, 1)
        // Only the page that shows follows the server.
        choiceRows.clear()
        choiceRows += rows
        focusables(list).firstOrNull()?.requestFocus()
    }

    /**
     * A setting row: its name, then its value at the end (with ‹ › while focused, when it steps), and a bar under them for
     * a [ControlSetting.level].
     */
    private fun setting(s: ControlSetting, rows: MutableList<() -> Unit>): View {
        val name = h.label(s.label, 14f).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; h.shadow(this) }
        val value = h.label("", 13f).apply { isSingleLine = true; gravity = Gravity.END; h.shadow(this) }
        val dot = View(h.context)
        val fill = android.graphics.drawable.ClipDrawable(GradientDrawable().apply { cornerRadius = h.dp(2).toFloat() }, Gravity.START,
            android.graphics.drawable.ClipDrawable.HORIZONTAL)
        val track = GradientDrawable().apply { cornerRadius = h.dp(2).toFloat() }
        val bar = View(h.context).apply {
            background = android.graphics.drawable.LayerDrawable(arrayOf(track, fill))
            visibility = if (s.level == null) View.GONE else View.VISIBLE
        }
        lateinit var row: LinearLayout
        fun show() {
            val focused = row.isFocused
            val v = s.value()
            val text = if (focused && s.step != null) "‹  $v  ›" else v
            if (value.text.toString() != text) value.text = text
            val colour = s.swatch?.invoke()
            dot.visibility = if (colour == null) View.GONE else View.VISIBLE
            if (colour != null) dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour); setStroke(1, h.ink.ink(0.4f)) }
            s.level?.invoke()?.let { fill.level = (it.coerceIn(0f, 1f) * 10000).toInt() } ?: run { fill.level = 0 }
        }
        fun paint(focused: Boolean) {
            row.background = if (focused) plate(RADIUS - 2) else null
            name.setTextColor(if (focused) h.ink.focus() else h.ink.rest())
            value.setTextColor(h.ink.value(focused))
            track.setColor(h.ink.ink(0.14f))
            (fill.drawable as GradientDrawable).setColor(if (focused) h.ink.focus() else h.ink.icon(false))
            show()
        }
        row = LinearLayout(h.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(h.dp(12), 0, h.dp(12), 0)
            addView(LinearLayout(h.context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(dot, LinearLayout.LayoutParams(h.dp(10), h.dp(10)).apply { marginEnd = h.dp(6) })
                addView(value)
            })
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h.dp(3)).apply { topMargin = h.dp(6) })
            isFocusable = true
            isClickable = true
            setTag(R.id.controlSetting, s)
            setOnClickListener {
                s.run?.invoke() ?: s.step?.invoke(1)
                choiceRows.forEach { it() }
            }
            setOnFocusChangeListener { _, focused -> paint(focused) }
        }
        paint(false)
        rows += ::show
        return row
    }

    /** A choice as a tile of the panel's grid: its icon, name and status, read again each second. */
    private fun choiceTile(c: ControlChoice): View {
        var shown: android.graphics.drawable.Drawable? = null
        lateinit var v: LinearLayout
        fun show() {
            val d = c.icon()
            if (d !== shown) iconOf(v).setImageDrawable(d?.mutate())
            shown = d
            texts(v, c.label, c.status())
        }
        v = frame(RADIUS, 16, 13f, 11f, null).apply {
            isFocusable = true
            isClickable = true
            setTag(R.id.controlChoice, c)
            setOnClickListener {
                if (detailFrom != null) return@setOnClickListener
                if (c.stays) {
                    c.run()
                    show()
                } else {
                    close()
                    c.run()
                }
            }
        }
        show()
        ink(v, false)
        choiceRows += ::show
        return v
    }

    /**
     * Shows only [from] of [box] (in its own coordinates) growing or shrinking to [to], as a rounded clip: the outline
     * moves each frame, which costs no layout and no redraw of what's inside.
     */
    private fun reveal(box: View, from: Rect, to: Rect, ms: Long, curve: android.animation.TimeInterpolator, done: () -> Unit) {
        val now = Rect(from)
        val radius = h.dp(RADIUS).toFloat()
        box.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setRoundRect(now, radius)
        }
        box.clipToOutline = true
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = curve
            addUpdateListener {
                val f = it.animatedValue as Float
                fun lerp(a: Int, b: Int) = (a + (b - a) * f).toInt()
                now.set(lerp(from.left, to.left), lerp(from.top, to.top), lerp(from.right, to.right), lerp(from.bottom, to.bottom))
                box.invalidateOutline()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = done()
            })
            start()
        }
    }

    /**
     * A choice in an opened item: its icon, name and status; focus lights it; OK runs it and closes the panel, or, for a
     * choice that [ControlChoice.stays], shows what it did.
     */
    private fun choice(c: ControlChoice): View {
        val icon = ImageView(h.context)
        val title = h.label(c.label, 14f).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; h.shadow(this) }
        val status = h.label("", 11f).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; h.shadow(this) }
        var shown: android.graphics.drawable.Drawable? = null
        // Only what changed is set again: this runs each second while the item is open.
        fun show() {
            val d = c.icon()
            if (d !== shown || icon.drawable == null) icon.setImageDrawable(d?.mutate())
            shown = d
            val line = c.status()
            if (status.text.toString() != line.orEmpty()) status.text = line.orEmpty()
            status.visibility = if (line == null) View.GONE else View.VISIBLE
        }
        show()
        choiceRows += ::show
        fun paint(row: View, focused: Boolean) {
            row.background = if (focused) plate(RADIUS - 2) else null
            icon.setColorFilter(h.ink.icon(focused))
            title.setTextColor(if (focused) h.ink.focus() else h.ink.rest())
            status.setTextColor(h.ink.value(focused))
        }
        return LinearLayout(h.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(h.dp(10), 0, h.dp(10), 0)
            addView(icon, LinearLayout.LayoutParams(h.dp(20), h.dp(20)).apply { marginEnd = h.dp(10) })
            addView(LinearLayout(h.context).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(status)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            isFocusable = true
            isClickable = true
            setTag(R.id.controlChoice, c)
            setOnClickListener {
                if (c.stays) {
                    c.run()
                    show()
                } else {
                    close()
                    c.run()
                }
            }
            setOnFocusChangeListener { v, focused -> paint(v, focused) }
            paint(this, false)
        }
    }

    /** A round icon button (the header's). A dot on it says it has something to tell. */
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

    private fun row(t: ControlTile, radius: Int, iconSize: Int, titleSp: Float, statusSp: Float, circle: Int?): View =
        frame(radius, iconSize, titleSp, statusSp, circle).apply {
            runs(t)
            fill(this, t)
        }

    /** A tile's or card's frame: its icon (in a circle for a card), name over status; focus lights it. Filled by the caller. */
    private fun frame(radius: Int, iconSize: Int, titleSp: Float, statusSp: Float, circle: Int?): LinearLayout {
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
            background = rest(radius)
            setOnFocusChangeListener { v, focused ->
                v.background = if (focused) plate(radius) else rest(radius)
                ink(v, focused)
            }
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
        iconOf(v).setImageResource(t.icon()) // outline, focused or not: only the player card's buttons are filled
        if (v is FrameLayout) { // a round button
            v.getChildAt(1).visibility = if (t.status().isNullOrEmpty()) View.GONE else View.VISIBLE
            ink(v, v.isFocused)
            if (v.isFocused) named(t, true)
            return
        }
        texts(v as LinearLayout, t.title(), t.status())
        ink(v, v.isFocused)
    }

    /** A tile's name and status line, each made smaller until it fits. */
    private fun texts(v: LinearLayout, name: String, line: String?) {
        val texts = v.getChildAt(1) as LinearLayout
        val title = texts.getChildAt(0) as TextView
        // Fitted again only when the text changed: this runs each second for every tile.
        if (title.text.toString() != name) { title.text = name; fit(title) }
        val status = texts.getChildAt(1) as TextView
        if (status.text.toString() != line.orEmpty()) { status.text = line.orEmpty(); fit(status) }
        status.visibility = if (line.isNullOrEmpty()) View.GONE else View.VISIBLE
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
        /** The header's buttons: power, Plume's settings, then the TV's (the gear, at the edge). The TV's opens focused: DEFAULT. */
        val HEADER = listOf("power", "plume", "system")
        const val DEFAULT = "system"
        /** Google TV's quick tiles, two across; its Google Home tile is Recent apps here. Home Assistant, once set up, comes last. */
        val GRID = listOf("screensaver", "sources", "display", "sound", "wifi", "recents", "bluetooth", "accessibility", "homeassistant")
        /** Where Google TV lists notifications. What plays now has its own place, at the top ([ControlMedia]). */
        val CARDS = listOf("timer")
        const val FIRST = "system" // focus on opening, as Google TV's gear
        const val WIDTH = 272 // dp, Google TV's panel on a 960dp-wide screen
        const val EDGE_X = 24 // dp from the screen's right edge
        const val EDGE_Y = 16 // dp from its top and bottom
        const val PAD = 14
        const val TILE_H = 52
        const val CARD_H = 56
        const val GAP = 8
        const val CHOICE_H = 48 // dp, a choice in an opened item
        const val SETTING_H = 56 // dp, a setting on a choice's detail page
        const val GRID_PAD = 10 // dp, an opened grid's inset
        const val GROW_MS = 320L // an item opening into the panel, as iOS's controls do
        const val SHRINK_MS = 240L
        const val FADE_MS = 160L
        const val RADIUS = 12 // dp: tiles and cards are rounded rectangles, not Google TV's pills
        const val BUTTON = 40 // dp, a header button
    }
}
