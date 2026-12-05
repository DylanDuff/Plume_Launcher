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

    /** One entity as the control center shows it. [brightness] is Home Assistant's 0–255, for lights that are on. */
    class Entity(val id: String, val name: String, val state: String, val brightness: Int? = null) {
        val kind get() = kind(id)
    }

    /** A device the user chose, with the name it had then, so the list shows before the first answer comes. */
    class Device(val id: String, val name: String)

    /**
     * What Plume can work in v1, in the order the control center lists them. [domains]: Home Assistant's domains of that
     * kind. A switch-like kind toggles; a scene is only ever turned on.
     */
    enum class Kind(val domains: List<String>, val toggles: Boolean) {
        LIGHT(listOf("light"), true),
        SWITCH(listOf("switch", "input_boolean"), true),
        FAN(listOf("fan"), true),
        SCENE(listOf("scene"), false),
        SCRIPT(listOf("script"), true),
    }

    fun kind(id: String): Kind? = id.substringBefore('.').let { d -> Kind.entries.firstOrNull { d in it.domains } }

    /** On, for a kind that toggles: a light lit, a switch on, a script running. A scene is never on. */
    fun on(e: Entity) = e.kind?.toggles == true && e.state == "on"

    fun available(e: Entity) = e.state != "unavailable"

    /** The service OK calls, as (domain, service). A running script's toggle stops it. */
    fun service(e: Entity): Pair<String, String>? {
        val kind = e.kind ?: return null
        return e.id.substringBefore('.') to if (kind.toggles) "toggle" else "turn_on"
    }

    /** The state the entity will have once OK has worked, shown straight away. A scene keeps its state. */
    fun pressed(e: Entity): Entity =
        if (e.kind?.toggles != true) e else Entity(e.id, e.name, if (e.state == "on") "off" else "on", e.brightness.takeIf { e.state != "on" })

    /** A light's brightness as Home Assistant's own slider shows it: 1–100%, never 0% while on. */
    fun percent(brightness: Int) = ((brightness * 100 + 127) / 255).coerceIn(1, 100)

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

    /** OK on [id]: its new state shows at once, the service is called, and the real state is asked for soon after. */
    fun press(c: Context, id: String) {
        val config = config(c) ?: return
        val e = known[id] ?: return
        if (!available(e)) return
        val (domain, service) = service(e) ?: return
        val now = System.currentTimeMillis()
        pressedAt[id] = now
        known = known + (id to pressed(e))
        worker.execute {
            try {
                val changed = parseStates(fetch(config, "POST", "services/$domain/$service", JSONObject().put("entity_id", id).toString()))
                merge(changed, now)
                failed = false
            } catch (_: Exception) {
                failed = true
                known = known + (id to e) // it didn't happen: show it as it was
            }
            at = System.currentTimeMillis() - POLL_MS + SETTLE_MS
        }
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
            val brightness = attrs?.takeIf { it.has("brightness") && !it.isNull("brightness") }?.optInt("brightness")
            Entity(id, name, o.optString("state"), brightness)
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
