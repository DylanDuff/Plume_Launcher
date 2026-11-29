package dev.plume

import android.content.Context
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View

/**
 * What the control center's items do where it shows. On Plume's home screen everything runs there; over an app (the
 * Home service's overlay) Plume's own menus (timers) and screens open Plume first. [menusHere]: timers open their menu
 * in place, so the control center stays open for them. Sources opens inside the panel itself, in both.
 */
internal interface ControlActions {
    val menusHere: Boolean
    fun settings(action: String, also: String? = null)
    fun plumeSettings()
    fun screensaver()
    fun recents()
    fun timers(anchor: View)
    fun power(anchor: View)
    fun media(): MediaController?
    fun plumeStatus(): String?
    /** Holding OK on an input puts it in or out of the home row; only where Plume sees the hold (its home screen). */
    val pinsInputs: Boolean get() = false
    fun pinInput(pkg: String) {}
}

/** The control center's items, the same wherever it shows. ControlCenter puts each in Google TV's place for it. */
internal fun controlItems(c: Context, x: ControlActions): List<ControlTile> = listOfNotNull(
    ControlTile("system", { R.drawable.ic_settings }, { c.getString(R.string.cc_all_settings) }) { x.settings(Settings.ACTION_SETTINGS) },
    ControlTile("plume", { R.drawable.ic_plume }, { c.getString(R.string.plume_settings) }, { x.plumeStatus() }) { x.plumeSettings() },
    ControlTile("screensaver", { R.drawable.ms_bedtime }, { c.getString(R.string.screensaver) }) { x.screensaver() },
    if (!MainActivity.hasSourcesKnown()) null
    else ControlTile("sources", { R.drawable.ic_sources }, { c.getString(R.string.sources) }, leaves = false,
        expand = { MainActivity.controlSources(c, if (x.pinsInputs) x::pinInput else null) }) {},
    ControlTile("display", { R.drawable.ic_display }, { c.getString(R.string.cc_display) }) { x.settings(Settings.ACTION_DISPLAY_SETTINGS) },
    // The TV's own sound menu, over the screen as Google TV's panel opens it; Android's sound page where there is none.
    ControlTile("sound", { R.drawable.ms_volume_up }, { c.getString(R.string.cc_sound) }) {
        x.settings(MainActivity.TV_SOUND, also = Settings.ACTION_SOUND_SETTINGS)
    },
    ControlTile("wifi", { netIcon(c) }, { netTitle(c) }, { netStatus(c) }) { x.settings(Settings.ACTION_WIFI_SETTINGS) },
    ControlTile("recents", { R.drawable.ic_history }, { c.getString(R.string.recent_apps) }) { x.recents() },
    // Android TV has no Bluetooth page of its own: its paired devices live under Remotes & accessories.
    ControlTile("bluetooth", { R.drawable.ic_bluetooth }, { c.getString(R.string.cc_bluetooth) }) {
        x.settings(Settings.ACTION_BLUETOOTH_SETTINGS, also = MainActivity.TV_ACCESSORIES)
    },
    ControlTile("accessibility", { R.drawable.ic_accessibility }, { c.getString(R.string.cc_accessibility) }) {
        x.settings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    },
    nowPlaying(c, x),
    // Cue → Timers off hides timers here too.
    if (!c.getSharedPreferences("home", Context.MODE_PRIVATE).getBoolean("isl_timers", true)) null else ControlTile("timer", { R.drawable.ms_timer }, { c.getString(R.string.isl_timers) }, { timerStatus() }, leaves = !x.menusHere) { x.timers(it) },
    ControlTile("power", { R.drawable.ic_power }, { c.getString(R.string.act_power) }, leaves = false) { x.power(it) },
)

/** What plays now, as a card: OK plays or pauses it. Read live, as it changes under the card. Null when nothing plays. */
private fun nowPlaying(c: Context, x: ControlActions): ControlTile? {
    x.media()?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return null
    fun playing() = x.media()?.playbackState?.state == PlaybackState.STATE_PLAYING
    return ControlTile("media", { if (playing()) R.drawable.ic_pause else R.drawable.ic_play },
        { x.media()?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty() },
        {
            val app = x.media()?.packageName?.let { p ->
                try { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { null }
            }
            listOfNotNull(app, c.getString(if (playing()) R.string.cc_playing else R.string.cc_paused)).joinToString(" · ")
        }, leaves = false) {
        val controls = x.media()?.transportControls
        if (playing()) controls?.pause() else controls?.play()
    }
}

private fun timerStatus() = CueTimers.items(System.currentTimeMillis()).firstOrNull()?.let { listOfNotNull(it.title, it.sub).joinToString(" · ") }

/** The default network, asked each time: the overlay has no network callback of its own. */
private fun netCaps(c: Context): NetworkCapabilities? = c.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }

private fun ethernet(c: Context) = netCaps(c)?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

private fun netIcon(c: Context) = if (ethernet(c)) R.drawable.ic_ethernet else R.drawable.ic_wifi

private fun netTitle(c: Context) = c.getString(if (netCaps(c) == null) R.string.net_offline else if (ethernet(c)) R.string.net_ethernet else R.string.net_wifi)

/**
 * Only what is worth saying: "No internet" first (a network that can't reach out is what matters), then Wi-Fi's
 * strength, which Android gives without the location permission that the network's name would need. Nothing while a
 * wired or unrated network just works.
 */
private fun netStatus(c: Context): String? {
    val caps = netCaps(c) ?: return c.getString(R.string.net_not_connected)
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return c.getString(R.string.net_no_internet)
    val dbm = if (Build.VERSION.SDK_INT >= 29) caps.signalStrength else Int.MIN_VALUE
    if (ethernet(c) || dbm == Int.MIN_VALUE) return null
    return c.getString(when {
        dbm >= -60 -> R.string.net_strong
        dbm >= -70 -> R.string.net_good
        else -> R.string.net_weak
    })
}

/** The control center's date and time lines, in the formats the home screen's clock uses (Clock & weather settings). */
internal fun controlClock(c: Context, now: Long = System.currentTimeMillis()): Pair<CharSequence, CharSequence> {
    val prefs = c.getSharedPreferences("home", Context.MODE_PRIVATE)
    fun pattern(f: ClockFormat) = prefs.getString(f.key, null)?.takeIf(f::accepts)
    val time = pattern(ClockFormat.TIME) ?: if (DateFormat.is24HourFormat(c)) "HH:mm" else "h:mm"
    val date = pattern(ClockFormat.DATE) ?: "EEE d MMM"
    return DateFormat.format(date, now) to DateFormat.format(time, now)
}

/**
 * The settings panels' text and plate colours, from the theme's ink [fg]. [glass]: over frosted glass, which takes
 * stronger text; over a plain tint (no glass, or over an app) the quieter values read.
 */
internal class PanelInk(private val fg: Int, private val dark: Boolean, private val glass: Boolean) {
    fun ink(a: Float) = (fg and 0xFFFFFF) or ((a * 255).toInt() shl 24)
    fun rest() = ink(if (dark) (if (glass) .9f else .82f) else (if (glass) .86f else .8f))
    fun value(focused: Boolean = false) =
        if (focused) ink(if (dark) .85f else .8f) else ink(if (glass) (if (dark) .68f else .64f) else .56f)
    fun focus() = if (dark) Color.WHITE else fg
    fun icon(focused: Boolean) = if (focused) focus() else ink(if (dark) (if (glass) .8f else .7f) else .65f)
    /** The plate under a focused row: a white veil in dark, a white card in light. */
    fun plate() = if (dark) (if (glass) 0x2EFFFFFF else 0x1FFFFFFF) else if (glass) 0xC7FFFFFF.toInt() else Color.WHITE
    /** A hairline that catches the light, on dark plates only. */
    fun plateRim(): Int? = if (dark) 0x14FFFFFF else null
}
