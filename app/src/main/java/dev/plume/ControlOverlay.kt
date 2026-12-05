package dev.plume

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The control center over an app, opened by the remote's gear button (see HomeOverride.settingsKey). The Home service
 * draws it as an accessibility overlay, so it needs no "draw over apps" access, and it never takes focus: the app
 * behind keeps playing and the service hands the panel the remote's arrows, OK and Back (see [key]). Without glass
 * there is nothing to frost over an app, so the card is solid, in Google TV's panel colour.
 */
internal class ControlOverlay(private val service: HomeOverride) : ControlHost, ControlActions {
    private val center = ControlCenter(this)
    private val windows = service.getSystemService(WindowManager::class.java)

    val open get() = center.open

    fun toggle() = if (open) center.close() else center.show()

    fun close() = center.close()

    /**
     * From the Home service while open. True: the key is the panel's and the app never sees it. Home closes it and
     * goes on to the service; volume and media keys go on to the system.
     */
    fun key(e: KeyEvent): Boolean {
        if (!open) return false
        if (e.keyCode == KeyEvent.KEYCODE_HOME) { if (e.action == KeyEvent.ACTION_DOWN) close(); return false }
        return center.key(e)
    }

    private val dark get() = prefersDark(service.getSharedPreferences("home", Context.MODE_PRIVATE))

    // ---------- ControlHost ----------

    override val context: Context get() = service
    override val ink get() = PanelInk(if (dark) MainActivity.DARK_TEXT else 0xFF111214.toInt(), dark, glass = false)
    override val routesKeys = true

    override fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    /**
     * Solid, as Google TV's own panel is: its dark blue-grey (#131D23) in the dark theme, the light ground in the
     * light one. The TV has no window blur (mBlurEnabled=false), so there is nothing to frost over an app.
     */
    override fun surface() = LinearLayout(service).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(if (dark) 0xFF131D23.toInt() else 0xFFF5F5F7.toInt())
        }
    }

    override fun label(text: String, size: Float) = TextView(service).apply {
        this.text = text
        textSize = size
        maxLines = 1
    }

    override fun shadow(t: TextView) = Unit // a tint, not glass over a picture: plain text reads

    override fun items() = controlItems(service, this)

    override fun attach(panel: View, width: Int, edgeX: Int, edgeY: Int) {
        val height = service.resources.displayMetrics.heightPixels - edgeY * 2
        windows.addView(panel, WindowManager.LayoutParams(width, height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.END
            x = edgeX
            y = edgeY
            title = "Plume control center"
        })
    }

    override fun detach(panel: View) {
        try { windows.removeView(panel) } catch (_: RuntimeException) {}
    }

    override fun opened() = service.applyKeyFilter() // the panel's keys must reach the service

    override fun closed() = service.applyKeyFilter()

    // The window never has focus, but its views do: focus moves inside it as on the home screen.
    override fun focused(panel: View): View? = panel.findFocus()

    // ---------- ControlActions ----------


    override fun settings(action: String, also: String?) {
        for (a in listOfNotNull(action, also, Settings.ACTION_SETTINGS)) {
            try {
                return service.startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
    }

    // Plume's own menus and screens: Plume opens with its control center, which runs the item there.
    override fun plumeSettings() = service.openPlume("plume")
    override fun screensaver() = service.openPlume("screensaver")
    override fun timerStarted(key: String) {} // the timer shows on Cue over the app as it runs
    override fun customTimer() = service.openPlume("timer-custom")
    override fun liveGames() = service.openPlume("games")
    override fun homeDevices() = service.openPlume("ha-devices")

    override fun recents() = service.openRecentApps()
    override fun power(anchor: View) = Remap.powerMenu(service)
    override fun plumeStatus(): String? = null

    /** What plays now: the playing session first. Needs notification access (Cue's); without it, no card. */
    override fun media(): MediaController? = try {
        service.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(service, MediaListener::class.java))
            .let { list -> list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull() }
    } catch (_: SecurityException) {
        null
    }
}
