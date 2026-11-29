package dev.plume

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.style.ReplacementSpan

/**
 * A remote key named in a line of text, like the hint above the apps row while it is edited: [KeyCap] draws a word
 * ("OK", "Back") in an outlined key, [KeyIcon] draws an icon (the arrows) centred on the text. Both take the text's
 * colour, so they follow the home screen's ink.
 */
internal class KeyCap(private val stroke: Float, private val padX: Float, private val padY: Float, private val radius: Float,
                      private val scale: Float = 1f) : ReplacementSpan() {
    private val box = RectF()

    /** The key's word is drawn a little smaller than the text around it ([scale]). */
    private inline fun <T> scaled(paint: Paint, block: () -> T): T {
        val size = paint.textSize
        paint.textSize = size * scale
        return try { block() } finally { paint.textSize = size }
    }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        scaled(paint) { (paint.measureText(text, start, end) + padX * 2 + stroke * 2).toInt() }

    override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) =
        scaled(paint) { drawCap(c, text, start, end, x, y, paint) }

    private fun drawCap(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, y: Int, paint: Paint) {
        // The smaller word keeps the surrounding text's baseline, so it reads as part of the line.
        val m = paint.fontMetrics
        val width = paint.measureText(text, start, end)
        box.set(x + stroke / 2, y + m.ascent - padY, x + width + padX * 2 + stroke * 1.5f, y + m.descent + padY)
        val style = paint.style
        val strokeWidth = paint.strokeWidth
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        c.drawRoundRect(box, radius, radius, paint)
        paint.style = style
        paint.strokeWidth = strokeWidth
        c.drawText(text, start, end, x + padX + stroke, y.toFloat(), paint)
    }
}

/** [size] high, and [width] wide (a wordmark is wider than tall). */
internal class KeyIcon(private val icon: Drawable, private val size: Int, private val width: Int = size) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) = width

    override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val m = paint.fontMetrics
        val centre = y + (m.ascent + m.descent) / 2 // the middle of the text, not of the line
        icon.setTint(paint.color)
        icon.setBounds(x.toInt(), (centre - size / 2f).toInt(), x.toInt() + width, (centre + size / 2f).toInt())
        icon.draw(c)
    }
}
