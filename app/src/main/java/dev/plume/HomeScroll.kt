package dev.plume

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ScrollView

/**
 * The home screen as a page that scrolls up and down, as Google TV's does. The page's first child is the screen
 * itself (top bar, apps, the shows row) and is always exactly one screen tall, so with nothing under it the home
 * screen lays out as it would without a scroller. Rows in [rows], under that screen, are reached by scrolling:
 * focus in one of them glides the page until that row's top sits [anchor] px from the top of the screen, and focus
 * back on the first screen glides it back to the top.
 *
 * Keys never scroll it: MainActivity moves focus (see homeNav) and the page follows focus. Like [SnapScrollView] it
 * runs its own glide, so a held key gives one smooth run instead of ScrollView's jumps.
 */
class HomeScroll(context: Context, attrs: AttributeSet?) : ScrollView(context, attrs) {
    /** The rows under the first screen: each direct child is one row that focus brings to [anchor]. */
    var rows: ViewGroup? = null
    var anchor = 0

    private var gliding = false
    private val glide = ValueAnimator().apply {
        // Material's standard curve over 350 ms, as Google TV moves its rows: quick to start, a long soft settle.
        duration = 350
        interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        addUpdateListener {
            gliding = true
            scrollTo(scrollX, it.animatedValue as Int)
            gliding = false
        }
    }
    private var target = 0

    init {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        // ScrollView takes focus itself when none of its children can: with the home screen blocked behind an overlay
        // (homeFocusable), focus would land on the whole page and every key after it would go nowhere.
        isFocusable = false
    }

    private var rowsPad = -1 // the bottom padding [rows] has in the layout, the least it keeps

    // The first screen is exactly as tall as the scroller, so its spacer still pushes the rows to the bottom.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screen = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        (getChildAt(0) as? ViewGroup)?.getChildAt(0)?.layoutParams?.let { if (it.height != screen) it.height = screen }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Room under the last row for it to reach [anchor] too: every row stops at the same line, as on Google TV,
        // not lower down because the page ran out. Measured again only when that room changes (a row's height).
        val list = rows ?: return
        if (rowsPad < 0) rowsPad = list.paddingBottom
        val last = list.getChildAt(list.childCount - 1)
        val pad = if (last == null) rowsPad else maxOf(rowsPad, screen - anchor - last.measuredHeight)
        if (pad != list.paddingBottom) {
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, pad)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    // ScrollView asks this before every focus scroll. The place depends on which row has focus, not on how much of
    // the focused view shows, so the glide goes there and ScrollView is told 0 (its own scroll never runs).
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        glideTo(placeFor(findFocus()))
        return 0
    }

    override fun executeKeyEvent(event: KeyEvent) = false

    // Rows change height as focus moves (only the focused one shows its cards' text), which moves the focused row in
    // the page after its glide was aimed: aim it again at the new place.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (hasFocus()) glideTo(placeFor(findFocus()))
    }

    /** Where the page rests while [focus] has focus: the top, or its row's top at [anchor]. */
    private fun placeFor(focus: View?): Int {
        val list = rows ?: return 0
        var row = focus
        while (row != null && row.parent !== list) row = row.parent as? View
        if (row == null) return 0
        return (topInPage(row) - anchor).coerceIn(0, maxScroll())
    }

    private fun topInPage(v: View): Int {
        var y = 0
        var at: View? = v
        while (at != null && at.parent !== this) {
            y += at.top
            at = at.parent as? View
        }
        return y
    }

    private fun maxScroll() = maxOf(0, (getChildAt(0)?.height ?: 0) - (height - paddingTop - paddingBottom))

    /** Back to the first screen at once, with no glide (a rebuilt home, or rows that went away). */
    fun toTop() {
        glide.cancel()
        target = 0
        scrollTo(scrollX, 0)
    }

    private fun glideTo(y: Int) {
        if (y == target && (glide.isRunning || scrollY == y)) return
        target = y
        if (!isLaidOut) return scrollTo(scrollX, y)
        glide.cancel()
        glide.setIntValues(scrollY, y)
        glide.start()
    }

    // As in SnapScrollView: any other scroll wins over the glide, except a layout's scrollTo to where we already are.
    override fun scrollTo(x: Int, y: Int) {
        if (!gliding && glide.isRunning && (x != scrollX || y != scrollY)) glide.cancel()
        super.scrollTo(x, y)
    }
}
