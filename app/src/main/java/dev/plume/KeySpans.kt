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
internal class KeyCap(private val stroke: Float, private val padX: Float, private val padY: Float, private val radius: Float) : ReplacementSpan() {
    private val box = RectF()

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        (paint.measureText(text, start, end) + padX * 2 + stroke * 2).toInt()

    override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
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

internal class KeyIcon(private val icon: Drawable, private val size: Int) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) = size

    override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val m = paint.fontMetrics
        val centre = y + (m.ascent + m.descent) / 2 // the middle of the text, not of the line
        icon.setTint(paint.color)
        icon.setBounds(x.toInt(), (centre - size / 2f).toInt(), x.toInt() + size, (centre + size / 2f).toInt())
        icon.draw(c)
    }
}
