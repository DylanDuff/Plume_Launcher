package dev.plume

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View

/**
 * A picture on its own surface, under the app window: the display composes it, so drawing a frame of the home screen
 * doesn't paint it again. The full-resolution photo on TVs that render the app window at 1080p, and the blurred
 * backdrop (a small surface the display scales up, smooth, as a blur wants). [translucent]: the picture is drawn at
 * [opacity] over nothing, so the display blends it over what is under it; a SurfaceView's own alpha is not applied to
 * its surface on every TV.
 */
internal class PhotoWallpaperSurface(private val view: SurfaceView, private val width: Int = UHD_WIDTH, private val height: Int = UHD_HEIGHT,
                                     private val translucent: Boolean = false, private val ground: () -> Int) : SurfaceHolder.Callback {
    /** 0..255, with [translucent]: how much of the picture shows. Set with [fade]. */
    var opacity = 255
        private set
    var photo: Bitmap? = null
        private set
    private var onDraw: ((Boolean) -> Unit)? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        view.holder.setFixedSize(width, height)
        if (translucent) view.holder.setFormat(PixelFormat.TRANSLUCENT)
        view.holder.addCallback(this)
    }

    fun show(bitmap: Bitmap, done: (Boolean) -> Unit) {
        photo = bitmap
        onDraw = done
        view.visibility = View.VISIBLE
        if (view.holder.surface.isValid) draw(view.holder)
    }

    /** The picture at [alpha] (0..255) from now on; drawn at once when the surface is there. */
    fun fade(alpha: Int) {
        opacity = alpha
        if (photo != null && view.visibility == View.VISIBLE && view.holder.surface.isValid) draw(view.holder)
    }

    fun clear() {
        photo = null
        onDraw = null
        view.visibility = View.GONE
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit
    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = draw(holder)

    private fun draw(holder: SurfaceHolder) {
        val bitmap = photo ?: return
        val ok = try {
            val canvas = holder.lockHardwareCanvas()
            try {
                if (translucent) canvas.drawColor(0, PorterDuff.Mode.CLEAR) else canvas.drawColor(ground())
                paint.alpha = if (translucent) opacity else 255
                canvas.drawBitmap(bitmap, null, Rect(0, 0, canvas.width, canvas.height), paint)
                canvas.width == width && canvas.height == height
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        } catch (_: RuntimeException) {
            false
        } catch (_: OutOfMemoryError) {
            false
        }
        val done = onDraw
        if (!ok) clear()
        done?.invoke(ok)
    }
}
