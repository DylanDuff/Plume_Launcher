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
 * Home service's overlay) Plume's own screens open Plume first. Sources and Timers open inside the panel itself, in both.
 */
internal interface ControlActions {
    fun settings(action: String, also: String? = null)
    fun plumeSettings()
    fun screensaver()
    fun recents()
    /** A timer or the stopwatch just started from the panel. */
    fun timerStarted(key: String)
    /** Timers' Other Length… and Live Now: Plume's own pages. */
    fun customTimer()
    fun liveGames()
    /** Home Assistant's Choose Devices…: Plume's own page. */
    fun homeDevices()
    fun power(anchor: View)
    fun media(): MediaController?
    fun plumeStatus(): String?
    /** Holding OK on an input puts it in or out of the home row; only where Plume sees the hold (its home screen). */
    val pinsInputs: Boolean get() = false
    fun pinInput(pkg: String) {}
}

/** The control center's items, the same wherever it shows. ControlCenter puts each in Google TV's place for it. */
internal fun controlItems(c: Context, x: ControlActions): List<ControlTile> = listOfNotNull(
    ControlTile("system", { R.drawable.so_settings }, { c.getString(R.string.cc_all_settings) }) { x.settings(Settings.ACTION_SETTINGS) },
    ControlTile("plume", { R.drawable.so_plume_settings }, { c.getString(R.string.plume_settings) }, { x.plumeStatus() }) { x.plumeSettings() },
    ControlTile("screensaver", { R.drawable.so_moon_sleep }, { c.getString(R.string.screensaver) }) { x.screensaver() },
    if (!MainActivity.hasSourcesKnown()) null
    else ControlTile("sources", { R.drawable.so_plug_circle }, { c.getString(R.string.sources) }, leaves = false,
        expand = { MainActivity.controlSources(c, if (x.pinsInputs) x::pinInput else null) }) {},
    ControlTile("display", { R.drawable.so_display }, { c.getString(R.string.cc_display) }) { x.settings(Settings.ACTION_DISPLAY_SETTINGS) },
    // The TV's own sound menu, over the screen as Google TV's panel opens it; Android's sound page where there is none.
    ControlTile("sound", { R.drawable.so_volume_loud }, { c.getString(R.string.cc_sound) }) {
        x.settings(MainActivity.TV_SOUND, also = Settings.ACTION_SOUND_SETTINGS)
    },
    ControlTile("wifi", { netIcon(c) }, { netTitle(c) }, { netStatus(c) }) { x.settings(Settings.ACTION_WIFI_SETTINGS) },
    ControlTile("recents", { R.drawable.so_history }, { c.getString(R.string.recent_apps) }) { x.recents() },
    // Android TV has no Bluetooth page of its own: its paired devices live under Remotes & accessories.
    ControlTile("bluetooth", { R.drawable.so_bluetooth }, { c.getString(R.string.cc_bluetooth) }) {
        x.settings(Settings.ACTION_BLUETOOTH_SETTINGS, also = MainActivity.TV_ACCESSORIES)
    },
    ControlTile("accessibility", { R.drawable.so_accessibility }, { c.getString(R.string.cc_accessibility) }) {
        x.settings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    },
    homeAssistant(c, x),
    nowPlaying(c, x),
    // Cue → Timers off hides timers here too.
    if (!c.getSharedPreferences("home", Context.MODE_PRIVATE).getBoolean("isl_timers", true)) null
    else ControlTile("timer", { R.drawable.so_alarm }, { c.getString(R.string.isl_timers) }, { timerStatus() }, leaves = false,
        expand = { timerChoices(c, x) }) {},
    ControlTile("power", { R.drawable.so_power }, { c.getString(R.string.act_power) }, leaves = false) { x.power(it) },
)

/** What plays now, as a card: OK plays or pauses it. Read live, as it changes under the card. Null when nothing plays. */
private fun nowPlaying(c: Context, x: ControlActions): ControlTile? {
    x.media()?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return null
    fun playing() = x.media()?.playbackState?.state == PlaybackState.STATE_PLAYING
    return ControlTile("media", { if (playing()) R.drawable.so_pause else R.drawable.so_play },
        { x.media()?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty() },
        {
            val app = x.media()?.packageName?.let { p ->
                try { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { null }
            }
            listOfNotNull(app, c.getString(if (playing()) R.string.cc_playing else R.string.cc_paused)).joinToString(" · ")
        }, leaves = false, player = { x.media() }) {
        val controls = x.media()?.transportControls
        if (playing()) controls?.pause() else controls?.play()
    }
}

/**
 * Timers inside the panel, as Sources: the recent lengths first (hold OK on one to take it off, on Plume's home screen),
 * then another length, the stopwatch and live games.
 */
private fun timerChoices(c: Context, x: ControlActions): List<ControlChoice> {
    val prefs = c.getSharedPreferences("home", Context.MODE_PRIVATE)
    fun recent() = prefs.getString(CUE_RECENT_PREF, null)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: CUE_RECENT
    fun save(list: List<Int>) = prefs.edit().putString(CUE_RECENT_PREF, list.joinToString(",")).apply()
    return recent().map { m ->
        ControlChoice(c.resources.getQuantityString(R.plurals.isl_minutes, m, m), c.getDrawable(R.drawable.so_alarm), null,
            hold = { save(recent() - m) }) {
            save(islRecent(recent(), m))
            CueTimers.startTimer(c, m * 60_000L)
            x.timerStarted("timer")
        }
    } + listOf(
        ControlChoice(c.getString(R.string.isl_custom), c.getDrawable(R.drawable.so_pen), null) { x.customTimer() },
        ControlChoice(c.getString(R.string.isl_stopwatch), c.getDrawable(R.drawable.so_stopwatch), null) {
            CueTimers.startStopwatch(c)
            x.timerStarted("stopwatch")
        },
        ControlChoice(c.getString(R.string.isl_games_now), c.getDrawable(R.drawable.so_play_circle), null) { x.liveGames() },
    )
}

/**
 * Home Assistant's devices, once it is set up: the ones chosen in settings, opened inside the panel as tiles. OK runs a
 * device's quick action (switches it, runs a scene or script, turns climate on or off) and the panel stays, so several
 * can be switched in a row; holding OK opens its detail page (see [homeDetail]). Its line counts what is on.
 */
private fun homeAssistant(c: Context, x: ControlActions): ControlTile? {
    if (HomeAssistant.config(c) == null) return null
    fun status(): String? {
        HomeAssistant.stale(c) // asked again every few seconds while the panel shows it
        val devices = HomeAssistant.devices(c)
        if (devices.isEmpty()) return c.getString(R.string.ha_choose_status)
        if (HomeAssistant.failed) return c.getString(R.string.ha_unreachable_short)
        val on = devices.count { d -> HomeAssistant.entity(d.id)?.let(HomeAssistant::on) == true }
        return if (on == 0) null else c.resources.getQuantityString(R.plurals.ha_n_on, on, on)
    }
    return ControlTile("homeassistant", { R.drawable.so_smart_home }, { c.getString(R.string.ha_tile) }, ::status, leaves = false,
        grid = true, expand = { homeChoices(c, x) }) {}
}

private fun homeChoices(c: Context, x: ControlActions): List<ControlChoice> {
    val devices = HomeAssistant.devices(c).map { d -> HomeAssistant.entity(d.id) ?: HomeAssistant.Entity(d.id, d.name, "") }
    return HomeAssistant.sorted(devices).map { first ->
        fun now() = HomeAssistant.entity(first.id) ?: first
        // Each tile has its own icons (a drawable carries its tint), made once, so its icon changes only with its state.
        val icons = HashMap<Int, android.graphics.drawable.Drawable?>()
        fun icon(res: Int) = icons.getOrPut(res) { c.getDrawable(res) }
        val detail = { homeDetail(c, now()) }.takeIf { first.kind == HomeAssistant.Kind.LIGHT || first.kind == HomeAssistant.Kind.CLIMATE }
        ControlChoice(first.name, { now().let { icon(homeIcon(it.kind, HomeAssistant.on(it))) } }, { homeStatus(c, now()) },
            stays = true, detail = detail) {
            HomeAssistant.press(c, first.id)
        }
    } + ControlChoice(c.getString(R.string.ha_choose), c.getDrawable(R.drawable.so_pen), null) { x.homeDevices() }
}

/** How long Left/Right must rest before a step is sent, so holding one sends the last value only. */
private const val STEP_WAIT_MS = 400L

/**
 * A device's detail page, opened by holding OK on its tile. A light: power, brightness, colour temperature, colour and
 * effect, each only when the light has it. Climate: power, target temperature, mode, and fan, preset and swing modes when
 * it has them. Each step shows at once and is sent once Left/Right rest.
 */
private fun homeDetail(c: Context, first: HomeAssistant.Entity): List<ControlSetting> {
    val id = first.id
    fun now() = HomeAssistant.entity(id) ?: first
    fun send(shown: HomeAssistant.Entity, service: String, data: Map<String, Any>) =
        HomeAssistant.send(c, shown, HomeAssistant.Call(shown.domain, service, data), STEP_WAIT_MS)
    val power = ControlSetting(c.getString(R.string.ha_power), { c.getString(if (HomeAssistant.on(now())) R.string.on else R.string.off) },
        run = { HomeAssistant.press(c, id) })
    /** A list the entity names its choices from: Left/Right go round it. */
    fun modes(label: Int, list: List<String>, value: (HomeAssistant.Entity) -> String?, name: (String) -> String,
              shown: (HomeAssistant.Entity, String) -> HomeAssistant.Entity, service: String, key: String) =
        ControlSetting(c.getString(label), { value(now())?.let(name) ?: c.getString(R.string.ha_none) }, step = { d ->
            HomeAssistant.cycle(list, value(now()), d)?.let { m -> send(shown(now(), m), service, mapOf(key to m)) }
        }).takeIf { list.size > 1 }
    val e = now()
    return when (e.kind) {
        HomeAssistant.Kind.LIGHT -> listOfNotNull(
            power,
            ControlSetting(c.getString(R.string.ha_brightness),
                { now().let { if (HomeAssistant.on(it)) "${it.brightness?.let(HomeAssistant::percent) ?: 100}%" else c.getString(R.string.off) } },
                level = { now().let { if (HomeAssistant.on(it)) (it.brightness ?: 255) / 255f else 0f } },
                step = { d ->
                    val pct = HomeAssistant.brightnessStep(now(), d)
                    send(now().copy(state = "on", brightness = pct * 255 / 100), "turn_on", mapOf("brightness_pct" to pct))
                }).takeIf { HomeAssistant.dims(e) },
            ControlSetting(c.getString(R.string.ha_kelvin),
                { now().let { if (it.colorMode == "color_temp" && it.kelvin != null) "${it.kelvin} K" else "—" } },
                level = { now().let { l -> l.kelvin?.takeIf { l.colorMode == "color_temp" }?.let { (it - l.minKelvin!!).toFloat() / (l.maxKelvin!! - l.minKelvin) } ?: 0f } },
                step = { d ->
                    val k = HomeAssistant.kelvinStep(now(), d)
                    send(now().copy(state = "on", kelvin = k, colorMode = "color_temp"), "turn_on", mapOf("color_temp_kelvin" to k))
                }).takeIf { HomeAssistant.hasKelvin(e) },
            colour(c, e, ::now, ::send).takeIf { HomeAssistant.hasColour(e) },
            modes(R.string.ha_effect, e.effects, { it.effect }, { it }, { l, m -> l.copy(state = "on", effect = m) }, "turn_on", "effect"),
        )
        HomeAssistant.Kind.CLIMATE -> listOfNotNull(
            power,
            ControlSetting(c.getString(R.string.ha_temperature), { now().target?.let(HomeAssistant::degrees) ?: "—" },
                level = { now().let { l -> l.target?.let { ((it - (l.minTemp ?: 7.0)) / ((l.maxTemp ?: 35.0) - (l.minTemp ?: 7.0))).toFloat() } ?: 0f } },
                step = { d ->
                    val t = HomeAssistant.temperatureStep(now(), d)
                    send(now().copy(target = t), "set_temperature", mapOf("temperature" to t))
                }).takeIf { e.target != null },
            modes(R.string.ha_mode, e.hvacModes, { it.state }, { hvacName(c, it) }, { l, m -> l.copy(state = m) }, "set_hvac_mode", "hvac_mode"),
            modes(R.string.ha_fan_mode, e.fanModes, { it.fanMode }, HomeAssistant::words, { l, m -> l.copy(fanMode = m) }, "set_fan_mode", "fan_mode"),
            modes(R.string.ha_preset, e.presets, { it.preset }, HomeAssistant::words, { l, m -> l.copy(preset = m) }, "set_preset_mode", "preset_mode"),
            modes(R.string.ha_swing, e.swings, { it.swing }, HomeAssistant::words, { l, m -> l.copy(swing = m) }, "set_swing_mode", "swing_mode"),
        )
        else -> emptyList()
    }
}

/** The colour names, in [HomeAssistant.HUES]' order. */
private val HUE_NAMES = listOf(R.string.ha_red, R.string.ha_orange, R.string.ha_yellow, R.string.ha_green, R.string.ha_cyan,
    R.string.ha_blue, R.string.ha_purple, R.string.ha_pink)

/**
 * A light's colour: white, then the hues of [HomeAssistant.HUES], round and round. White is the light's colour
 * temperature (4000 K, or what it had), or Home Assistant's white mode for a light without one.
 */
private fun colour(c: Context, e: HomeAssistant.Entity, now: () -> HomeAssistant.Entity,
                   send: (HomeAssistant.Entity, String, Map<String, Any>) -> Unit): ControlSetting {
    val white = HomeAssistant.hasKelvin(e) || "white" in e.colorModes
    // -1 is white; it's left out for a light that can't show it.
    val steps = (if (white) listOf(-1) else emptyList()) + HomeAssistant.HUES.indices
    return ControlSetting(c.getString(R.string.ha_colour),
        { HomeAssistant.hueIndex(now()).let { if (it < 0) c.getString(R.string.ha_white) else c.getString(HUE_NAMES[it]) } },
        swatch = { HomeAssistant.hueIndex(now()).let { if (it < 0) Color.WHITE else Color.HSVToColor(floatArrayOf(HomeAssistant.HUES[it], 1f, 1f)) } },
        step = { d ->
            val l = now()
            val at = steps.indexOf(HomeAssistant.hueIndex(l)).coerceAtLeast(0)
            val next = steps[Math.floorMod(at + d, steps.size)]
            when {
                next >= 0 -> HomeAssistant.HUES[next].let { h ->
                    send(l.copy(state = "on", hue = h, colorMode = "hs"), "turn_on", mapOf("hs_color" to listOf(h, 100)))
                }
                HomeAssistant.hasKelvin(l) -> (l.kelvin ?: 4000).let { k ->
                    send(l.copy(state = "on", kelvin = k, colorMode = "color_temp"), "turn_on", mapOf("color_temp_kelvin" to k))
                }
                else -> send(l.copy(state = "on", colorMode = "white"), "turn_on", mapOf("white" to (l.brightness ?: 255)))
            }
        })
}

/** Climate's modes by the names Home Assistant's own panel gives them. */
private fun hvacName(c: Context, mode: String) = when (mode) {
    "off" -> c.getString(R.string.off)
    "heat" -> c.getString(R.string.ha_mode_heat)
    "cool" -> c.getString(R.string.ha_mode_cool)
    "auto" -> c.getString(R.string.ha_mode_auto)
    "heat_cool" -> c.getString(R.string.ha_mode_heat_cool)
    "dry" -> c.getString(R.string.ha_mode_dry)
    "fan_only" -> c.getString(R.string.ha_mode_fan_only)
    "on" -> c.getString(R.string.on) // shown until the server says which mode it came back in
    else -> HomeAssistant.words(mode)
}

/** A kind's icon: Solar's Bold one while it is on, as the control center fills the focused item's. */
internal fun homeIcon(kind: HomeAssistant.Kind?, on: Boolean) = when (kind) {
    HomeAssistant.Kind.LIGHT -> if (on) R.drawable.so_lightbulb_fill else R.drawable.so_lightbulb
    HomeAssistant.Kind.CLIMATE -> if (on) R.drawable.so_thermometer_fill else R.drawable.so_thermometer
    HomeAssistant.Kind.FAN -> if (on) R.drawable.so_wind_fill else R.drawable.so_wind
    HomeAssistant.Kind.SCENE -> R.drawable.so_magic_stick
    HomeAssistant.Kind.SCRIPT -> if (on) R.drawable.so_play_circle_fill else R.drawable.so_play_circle
    else -> if (on) R.drawable.so_power_fill else R.drawable.so_power
}

/**
 * A device's line: On (with a light's brightness), Off, Running for a script, a climate's mode and target ("Cool · 23°");
 * nothing for a scene or before the first answer.
 */
private fun homeStatus(c: Context, e: HomeAssistant.Entity): String? = when {
    e.state.isEmpty() -> null
    !HomeAssistant.available(e) -> c.getString(R.string.ha_unavailable)
    e.kind == HomeAssistant.Kind.SCENE -> null
    e.kind == HomeAssistant.Kind.SCRIPT -> if (HomeAssistant.on(e)) c.getString(R.string.ha_running) else null
    e.kind == HomeAssistant.Kind.CLIMATE -> if (!HomeAssistant.on(e)) c.getString(R.string.off)
        else listOfNotNull(hvacName(c, e.state), e.target?.let(HomeAssistant::degrees)).joinToString(" · ")
    HomeAssistant.on(e) -> e.brightness?.let { c.getString(R.string.ha_on_percent, HomeAssistant.percent(it)) } ?: c.getString(R.string.on)
    else -> c.getString(R.string.off)
}

private fun timerStatus() = CueTimers.items(System.currentTimeMillis()).firstOrNull()?.let { listOfNotNull(it.title, it.sub).joinToString(" · ") }

/** The default network, asked each time: the overlay has no network callback of its own. */
private fun netCaps(c: Context): NetworkCapabilities? = c.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }

private fun ethernet(c: Context) = netCaps(c)?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

private fun netIcon(c: Context) = if (ethernet(c)) R.drawable.so_wi_fi_router else R.drawable.so_wi_fi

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
