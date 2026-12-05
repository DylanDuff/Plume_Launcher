package dev.plume

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.SSLException

/**
 * The user's own Home Assistant, for the control center's Home Assistant item: the devices they chose, each switched or
 * run with OK. Plume talks to Home Assistant's REST API with a long-lived access token, and only while the control center
 * is open (see [stale]). States are kept in memory, shared by the home screen's control center and the one over apps.
 */
internal object HomeAssistant {
    class Config(val url: String, val token: String)

    /**
     * One entity as the control center shows it, with what its detail page needs. Lights: [brightness] 0–255 while on,
     * [colorModes] as Home Assistant lists them, [kelvin] and [hue] for the colour shown now, [effects]. Climate:
     * [hvacModes], the [target] and [current] temperatures in the server's unit, and the fan/preset/swing lists it has.
     */
    data class Entity(
        val id: String, val name: String, val state: String,
        val brightness: Int? = null, val colorModes: List<String> = emptyList(), val colorMode: String? = null,
        val kelvin: Int? = null, val minKelvin: Int? = null, val maxKelvin: Int? = null, val hue: Float? = null,
        val effect: String? = null, val effects: List<String> = emptyList(),
        val hvacModes: List<String> = emptyList(), val target: Double? = null, val current: Double? = null,
        val minTemp: Double? = null, val maxTemp: Double? = null, val tempStep: Double? = null,
        val fanMode: String? = null, val fanModes: List<String> = emptyList(),
        val preset: String? = null, val presets: List<String> = emptyList(),
        val swing: String? = null, val swings: List<String> = emptyList(),
        val features: Int = 0,
    ) {
        val kind get() = kind(id)
        val domain get() = id.substringBefore('.')
    }

    /** A device the user chose, with the name it had then, so the list shows before the first answer comes. */
    class Device(val id: String, val name: String)

    /** A service call: Home Assistant's [domain] and [service], with [data] besides the entity id. */
    data class Call(val domain: String, val service: String, val data: Map<String, Any> = emptyMap())

    /**
     * What Plume can work, in the order the control center lists them. [domains]: Home Assistant's domains of that kind.
     * A switch-like kind toggles; a scene is only ever turned on.
     */
    enum class Kind(val domains: List<String>, val toggles: Boolean) {
        LIGHT(listOf("light"), true),
        CLIMATE(listOf("climate"), true),
        SWITCH(listOf("switch", "input_boolean"), true),
        FAN(listOf("fan"), true),
        SCENE(listOf("scene"), false),
        SCRIPT(listOf("script"), true),
    }

    fun kind(id: String): Kind? = id.substringBefore('.').let { d -> Kind.entries.firstOrNull { d in it.domains } }

    /** On: a light lit, a switch on, a script running, climate in any mode but off. A scene is never on. */
    fun on(e: Entity) = when (e.kind) {
        Kind.CLIMATE -> available(e) && e.state !in setOf("off", "unknown", "")
        null, Kind.SCENE -> false
        else -> e.state == "on"
    }

    fun available(e: Entity) = e.state != "unavailable"

    // Climate's supported_features bits (ClimateEntityFeature).
    private const val CLIMATE_TURN_OFF = 128
    private const val CLIMATE_TURN_ON = 256

    /**
     * What OK does: toggles a switch-like entity (a running script's toggle stops it), turns a scene on, and turns climate
     * on or off (by its mode, where it has no turn_on/turn_off of its own).
     */
    fun quick(e: Entity): Call? = when (e.kind) {
        null -> null
        Kind.SCENE -> Call(e.domain, "turn_on")
        Kind.CLIMATE -> when {
            on(e) -> if (e.features and CLIMATE_TURN_OFF != 0) Call(e.domain, "turn_off") else Call(e.domain, "set_hvac_mode", mapOf("hvac_mode" to "off"))
            e.features and CLIMATE_TURN_ON != 0 -> Call(e.domain, "turn_on")
            else -> e.hvacModes.firstOrNull { it != "off" }?.let { Call(e.domain, "set_hvac_mode", mapOf("hvac_mode" to it)) }
        }
        else -> Call(e.domain, "toggle")
    }

    /**
     * The state the entity will have once OK has worked, shown straight away. A scene keeps its state; climate turned on
     * shows "on" until the server says which mode it came back in.
     */
    fun pressed(e: Entity): Entity = when {
        e.kind?.toggles != true -> e
        on(e) -> e.copy(state = "off", brightness = null)
        else -> e.copy(state = "on")
    }

    /** A light's brightness as Home Assistant's own slider shows it: 1–100%, never 0% while on. */
    fun percent(brightness: Int) = ((brightness * 100 + 127) / 255).coerceIn(1, 100)

    // ---------- detail controls: each a step left or right from what shows now ----------

    /** Lights that can dim: any colour mode but plain on/off. */
    fun dims(e: Entity) = e.colorModes.any { it != "onoff" }

    fun hasKelvin(e: Entity) = "color_temp" in e.colorModes && e.minKelvin != null && e.maxKelvin != null

    fun hasColour(e: Entity) = e.colorModes.any { it in setOf("hs", "xy", "rgb", "rgbw", "rgbww") }

    /** Brightness, in tens of percent; from off, the first step right lights it at 10%. */
    fun brightnessStep(e: Entity, dir: Int): Int {
        val now = if (on(e)) e.brightness?.let(::percent) ?: 100 else 0
        return ((now + 5) / 10 * 10 + dir * 10).coerceIn(10, 100)
    }

    /** Colour temperature, in ten steps across the light's range, on whole hundreds of kelvin. */
    fun kelvinStep(e: Entity, dir: Int): Int {
        val lo = e.minKelvin ?: 2000
        val hi = e.maxKelvin ?: 6500
        val step = maxOf(100, (hi - lo) / 10 / 100 * 100)
        val now = e.kelvin ?: ((lo + hi) / 2)
        return (now + dir * step).coerceIn(lo, hi)
    }

    /** The target temperature by the entity's own step (half a degree when it gives none), within its range. */
    fun temperatureStep(e: Entity, dir: Int): Double {
        val step = e.tempStep?.takeIf { it > 0 } ?: 0.5
        val now = e.target ?: e.current ?: ((e.minTemp ?: 16.0) + (e.maxTemp ?: 30.0)) / 2
        val next = Math.round((now + dir * step) / step) * step
        return next.coerceIn(e.minTemp ?: next, e.maxTemp ?: next)
    }

    /** The choice [dir] places from [now] in [list], wrapping round; the first when [now] isn't in it. */
    fun cycle(list: List<String>, now: String?, dir: Int): String? {
        if (list.isEmpty()) return null
        val i = list.indexOf(now)
        return if (i < 0) list.first() else list[Math.floorMod(i + dir, list.size)]
    }

    /** A temperature as Google Home shows it: "23°", "23.5°". */
    fun degrees(t: Double) = if (t % 1.0 == 0.0) "${t.toInt()}°" else "${"%.1f".format(java.util.Locale.ROOT, t)}°"

    /** A Home Assistant value in words, for modes it names in snake case ("heat_cool" → "Heat cool"). */
    fun words(value: String) = value.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** The colours a light steps through, as hues; white goes by colour temperature (or Home Assistant's white mode). */
    val HUES = listOf(0f, 30f, 55f, 120f, 180f, 230f, 275f, 320f)

    /** The step of [HUES] nearest the light's hue, or -1 while it shows white or no colour. */
    fun hueIndex(e: Entity): Int {
        val hue = e.hue?.takeIf { e.colorMode in setOf("hs", "xy", "rgb", "rgbw", "rgbww") } ?: return -1
        return HUES.indices.minBy { i -> minOf(Math.abs(HUES[i] - hue), 360 - Math.abs(HUES[i] - hue)) }
    }

    /** By kind, then name. */
    fun sorted(list: List<Entity>) = list.sortedWith(compareBy({ it.kind?.ordinal ?: Int.MAX_VALUE }, { it.name.lowercase() }))

    /** A name for an entity Home Assistant gave none: its object id in words ("light.desk_lamp" → "Desk lamp"). */
    fun fallbackName(id: String) = id.substringAfter('.').replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** The chosen devices as kept in the `ha_devices` pref: one per line, id and name split by a tab. */
    fun parseDevices(saved: String?): List<Device> = saved.orEmpty().lines().mapNotNull { line ->
        val id = line.substringBefore('\t').trim()
        if (kind(id) == null) null else Device(id, line.substringAfter('\t', "").ifBlank { fallbackName(id) })
    }

    fun formatDevices(list: List<Device>) = list.joinToString("\n") { "${it.id}\t${it.name.replace('\n', ' ').replace('\t', ' ')}" }

    // ---------- the key page ----------

    val urlField = KeyField("url", "Home Assistant address", "https?://[^\\s]{3,200}", 200, kind = KeyKind.ADDRESS)
    val tokenField = KeyField("token", "Long-lived access token", "[A-Za-z0-9._-]{20,512}", 512)
    val form = KeyForm("Home Assistant",
        "In Home Assistant, open your <strong>profile → Security</strong> and create a <strong>long-lived access token</strong> at the bottom. The address is the one you open Home Assistant at, such as http://192.168.1.10:8123.",
        listOf(urlField, tokenField))

    /** The token was refused (401 or 403). */
    class Refused : IOException("Home Assistant refused the token")

    /** HTTPS with a certificate the TV doesn't trust (a self-signed one, or a proxy's default). */
    class Untrusted(cause: Throwable) : IOException("Untrusted certificate", cause)

    /** The address sends the API somewhere else ([to]), as a proxy sending http to https does. */
    class Redirected(val to: String) : IOException("Moved to $to")

    private fun file(c: Context) = AtomicFile(File(c.noBackupFilesDir, "homeassistant"))

    @Volatile private var read = false
    @Volatile private var current: Config? = null

    fun config(c: Context): Config? {
        if (!read) {
            current = try {
                JSONObject(file(c).readFully().decodeToString()).let { Config(it.getString("url"), it.getString("token")) }
            } catch (_: Exception) {
                null
            }
            read = true
        }
        return current
    }

    /** Saves [config] (null removes it, and the chosen devices with it) and forgets what the last server said. */
    fun save(c: Context, config: Config?) {
        val f = file(c)
        if (config == null) {
            f.delete()
            prefs(c).edit().remove(DEVICES).apply()
        } else {
            val out = f.startWrite()
            try {
                out.write(JSONObject().put("url", config.url.trimEnd('/')).put("token", config.token).toString().encodeToByteArray())
                f.finishWrite(out)
            } catch (e: IOException) {
                f.failWrite(out)
                throw e
            }
        }
        current = config?.let { Config(it.url.trimEnd('/'), it.token) }
        read = true
        known = emptyMap()
        at = 0L
        failed = false
    }

    /** Throws [Refused] for a wrong token, [Untrusted] for a certificate the TV refuses; anything else: unreachable. */
    fun check(config: Config) {
        fetch(config, "GET", "")
    }

    // ---------- the chosen devices ----------

    private const val DEVICES = "ha_devices"

    private fun prefs(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)

    fun devices(c: Context) = parseDevices(prefs(c).getString(DEVICES, null))

    fun choose(c: Context, e: Entity, chosen: Boolean) {
        val now = devices(c).filter { it.id != e.id }
        prefs(c).edit().putString(DEVICES, formatDevices(if (chosen) now + Device(e.id, e.name) else now)).apply()
    }

    // ---------- states ----------

    /** How often states are asked again while the control center shows them. */
    private const val POLL_MS = 5_000L
    /** After OK, the state is asked again this soon: a light's integration often answers after the service call does. */
    private const val SETTLE_MS = 1_500L

    private val worker = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) } // lazy: tests load this object without Android

    @Volatile private var known: Map<String, Entity> = emptyMap()
    @Volatile private var at = 0L // when states last came, or when they are due again
    @Volatile private var asking = false
    /** The last time each entity was pressed: an answer asked for before that is older than what the TV shows. */
    private val pressedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** The last answer failed: the server is down or the token was removed. */
    @Volatile var failed = false
        private set

    fun entity(id: String) = known[id]

    /** Every supported entity, as last fetched. */
    fun all() = known.values.toList()

    /** Asks for the states again when they are old. Called from the control center's live lines, so only while it shows. */
    fun stale(c: Context) {
        if (!asking && System.currentTimeMillis() - at >= POLL_MS) refresh(c)
    }

    /** Asks for every state now; [done] runs on the main thread with whether it worked. */
    fun refresh(c: Context, done: ((Boolean) -> Unit)? = null) {
        val config = config(c) ?: return done?.invoke(false) ?: Unit
        asking = true
        val started = System.currentTimeMillis()
        worker.execute {
            val ok = try {
                val states = parseStates(fetch(config, "GET", "states"))
                merge(states, started)
                true
            } catch (_: Exception) {
                false
            }
            failed = !ok
            at = System.currentTimeMillis()
            asking = false
            done?.let { main.post { it(ok) } }
        }
    }

    /** OK on [id]: its quick action (see [quick]). */
    fun press(c: Context, id: String) {
        val e = known[id]?.takeIf(::available) ?: return
        send(c, pressed(e), quick(e) ?: return)
    }

    private val waiting = java.util.concurrent.ConcurrentHashMap<String, Runnable>()

    /**
     * Shows [shown] at once and makes [call] for it. With [wait], the call goes once no other call of the same service
     * for that entity has come for that long, so holding Left on a brightness sends one call, not ten. The real state is
     * asked for soon after.
     */
    fun send(c: Context, shown: Entity, call: Call, wait: Long = 0L) {
        val config = config(c) ?: return
        val id = shown.id
        val before = known[id]
        pressedAt[id] = System.currentTimeMillis()
        known = known + (id to shown)
        val key = "$id ${call.service}"
        val task = object : Runnable {
            override fun run() {
                waiting.remove(key, this)
                worker.execute {
                    val sent = System.currentTimeMillis()
                    try {
                        val body = JSONObject().put("entity_id", id)
                        for ((k, v) in call.data) body.put(k, if (v is List<*>) JSONArray(v) else v)
                        merge(parseStates(fetch(config, "POST", "services/${call.domain}/${call.service}", body.toString())), sent)
                        failed = false
                    } catch (_: Exception) {
                        failed = true
                        // It didn't happen: show it as it was, unless something newer has been pressed since.
                        if ((pressedAt[id] ?: 0L) <= sent && before != null) known = known + (id to before)
                    }
                    at = System.currentTimeMillis() - POLL_MS + SETTLE_MS
                }
            }
        }
        waiting.put(key, task)?.let(main::removeCallbacks)
        main.postDelayed(task, wait)
    }

    /** Takes in [states] asked for at [since], except entities pressed after that (their shown state is newer). */
    private fun merge(states: List<Entity>, since: Long) {
        known = known + states.filter { (pressedAt[it.id] ?: 0L) <= since }.associateBy { it.id }
    }

    /** The supported entities in a list of Home Assistant states (`/api/states`, or a service call's answer). */
    private fun parseStates(text: String): List<Entity> {
        val array = JSONArray(text)
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("entity_id")
            if (kind(id) == null) return@mapNotNull null
            val attrs = o.optJSONObject("attributes")
            val name = attrs?.optString("friendly_name").orEmpty().ifBlank { fallbackName(id) }
            fun int(k: String) = attrs?.takeIf { it.has(k) && !it.isNull(k) }?.optInt(k)
            fun double(k: String) = attrs?.takeIf { it.has(k) && !it.isNull(k) }?.optDouble(k)?.takeIf { !it.isNaN() }
            fun text(k: String) = attrs?.takeIf { it.has(k) && !it.isNull(k) }?.optString(k)
            fun list(k: String) = attrs?.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            Entity(id, name, o.optString("state"),
                brightness = int("brightness"), colorModes = list("supported_color_modes"), colorMode = text("color_mode"),
                kelvin = int("color_temp_kelvin"), minKelvin = int("min_color_temp_kelvin"), maxKelvin = int("max_color_temp_kelvin"),
                hue = attrs?.optJSONArray("hs_color")?.optDouble(0)?.takeIf { !it.isNaN() }?.toFloat(),
                effect = text("effect"), effects = list("effect_list"),
                hvacModes = list("hvac_modes"), target = double("temperature"), current = double("current_temperature"),
                minTemp = double("min_temp"), maxTemp = double("max_temp"), tempStep = double("target_temp_step"),
                fanMode = text("fan_mode"), fanModes = list("fan_modes"), preset = text("preset_mode"), presets = list("preset_modes"),
                swing = text("swing_mode"), swings = list("swing_modes"), features = int("supported_features") ?: 0)
        }
    }

    /** The API's [path] (under /api/) as text: [Refused] for a refused token, [Untrusted] for a refused certificate. */
    private fun fetch(config: Config, method: String, path: String, body: String? = null): String {
        val conn = URL("${config.url}/api/$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 10000
            conn.requestMethod = method
            conn.setRequestProperty("Authorization", "Bearer ${config.token}")
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.encodeToByteArray()) }
            }
            when (conn.responseCode) {
                200, 201 -> return conn.inputStream.bufferedReader().use { it.readText() }
                401, 403 -> throw Refused()
                // HttpURLConnection never follows http → https: a proxy in front of Home Assistant often sends there.
                301, 302, 307, 308 -> throw Redirected(conn.getHeaderField("Location").orEmpty().substringBefore("/api/"))
                else -> throw IOException("Home Assistant answered ${conn.responseCode}")
            }
        } catch (e: SSLException) {
            throw Untrusted(e)
        } finally {
            conn.disconnect()
        }
    }
}
