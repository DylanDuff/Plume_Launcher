package dev.plume

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Rotten Tomatoes scores for show cards, from the user's own Seerr (Overseerr / Jellyseerr) server: it finds the title
 * by name (TMDB, through Seerr) and asks Seerr for its ratings, which Seerr fetches and caches itself. Plume sends the
 * title only to that server. Answers are kept on the TV so each title is asked once (see [score]).
 */
internal object Seerr {
    class Config(val url: String, val key: String)

    /** One score as shown: [fresh] at 60% and over (a tomato, or an upright bucket), as Rotten Tomatoes rates it. */
    class Score(val percent: Int, val fresh: Boolean)

    /** A title's two scores: the critics' Tomatometer and the audience's Popcornmeter, each null when it has none. */
    class Scores(val critics: Int?, val audience: Int?) {
        fun pick(audience: Boolean) = (if (audience) this.audience else critics)?.let { Score(it, it >= 60) }
    }

    /** One search result: its TMDB [id], "movie" or "tv", its names and release year. */
    class Hit(val id: Int, val kind: String, val title: String, val original: String, val year: Int?)

    val urlField = KeyField("url", "Seerr address", "https?://[^\\s]{3,200}", 200, kind = KeyKind.ADDRESS)
    val keyField = KeyField("key", "Seerr API key", "[A-Za-z0-9+/=_-]{16,128}", 128)
    val form = KeyForm("Seerr",
        "Open Seerr's <strong>Settings → General</strong> and copy its <strong>API Key</strong>. The address is the one you open Seerr at, such as http://192.168.1.10:5055.",
        listOf(urlField, keyField))

    /** The key was refused (401 or 403). */
    class Refused : IOException("Seerr refused the key")

    private fun file(c: Context) = AtomicFile(File(c.noBackupFilesDir, "seerr"))

    // Read once: cards ask on every focus change.
    @Volatile private var read = false
    @Volatile private var current: Config? = null

    fun config(c: Context): Config? {
        if (!read) {
            current = try {
                JSONObject(file(c).readFully().decodeToString()).let { Config(it.getString("url"), it.getString("key")) }
            } catch (_: Exception) {
                null
            }
            read = true
        }
        return current
    }

    /** Saves [config] (null removes it) and forgets every answer, which may have come from another server. */
    fun save(c: Context, config: Config?) {
        val f = file(c)
        if (config == null) f.delete()
        else {
            val out = f.startWrite()
            try {
                out.write(JSONObject().put("url", config.url.trimEnd('/')).put("key", config.key).toString().encodeToByteArray())
                f.finishWrite(out)
            } catch (e: IOException) {
                f.failWrite(out)
                throw e
            }
        }
        current = config?.let { Config(it.url.trimEnd('/'), it.key) }
        read = true
        cache(c).edit().clear().apply()
        memory.clear()
    }

    /** Throws [Refused] for a wrong key; any other exception means the server could not be reached. */
    fun check(config: Config) {
        get(config, "auth/me")
    }

    // ---------- trending ----------

    /**
     * A trending title: its TMDB [id], "movie" or "tv", name, release year, 16:9 [backdrop] picture, and where it stands
     * on the server ([status], one of the STATUS_ values; [STATUS_NONE] when Seerr has never seen it).
     */
    class Trend(val id: Int, val kind: String, val title: String, val year: Int?, val backdrop: String, val status: Int)

    // Seerr's media status (MediaStatus in Overseerr; Jellyseerr adds blacklisted and deleted).
    const val STATUS_NONE = 0
    const val STATUS_UNKNOWN = 1
    const val STATUS_PENDING = 2
    const val STATUS_PROCESSING = 3
    const val STATUS_PARTIAL = 4
    const val STATUS_AVAILABLE = 5
    const val STATUS_BLACKLISTED = 6
    const val STATUS_DELETED = 7

    /** Whether a title can be requested: Seerr doesn't have it, isn't getting it, and hasn't been told not to. */
    fun requestable(status: Int) = status == STATUS_NONE || status == STATUS_UNKNOWN || status == STATUS_DELETED

    /** A title's status now, asked of the server (off the main thread). */
    fun status(config: Config, kind: String, id: Int): Int = mediaStatus(get(config, "$kind/$id"))

    private fun mediaStatus(item: JSONObject) = item.optJSONObject("mediaInfo")?.optInt("status", STATUS_NONE) ?: STATUS_NONE

    /**
     * What Seerr's Discover page lists as trending (TMDB's trending this week, movies and shows mixed), released ones only:
     * a title out later is no use on a row of things to watch. Two pages, at most [max]; those without a backdrop are left
     * out, as cards are 16:9. Off the main thread.
     */
    fun trending(config: Config, max: Int = 30): List<Trend> {
        val today = java.time.LocalDate.now().toString() // ISO dates compare as text
        val out = ArrayList<Trend>()
        for (page in 1..2) {
            val results = get(config, "discover/trending?page=$page").optJSONArray("results") ?: break
            for (i in 0 until results.length()) {
                val r = results.getJSONObject(i)
                val kind = r.optString("mediaType").takeIf { it == "movie" || it == "tv" } ?: continue
                val movie = kind == "movie"
                val date = r.optString(if (movie) "releaseDate" else "firstAirDate")
                if (date.length < 10 || date > today) continue
                val backdrop = r.optString("backdropPath").takeIf { it.startsWith("/") } ?: continue
                out += Trend(r.optInt("id"), kind, r.optString(if (movie) "title" else "name"), date.take(4).toIntOrNull(),
                    "https://image.tmdb.org/t/p/w780$backdrop", mediaStatus(r))
            }
        }
        return out.distinctBy { it.kind + it.id }.take(max)
    }

    // ---------- requests ----------

    /** A show's season: its [number], [name], episode count, and its status on the server (STATUS_). */
    class Season(val number: Int, val name: String, val episodes: Int, val status: Int)

    /** A Radarr or Sonarr server as Seerr knows it, with its quality profiles (id to name) and its defaults. */
    class Server(val id: Int, val name: String, val is4k: Boolean, val isDefault: Boolean, val profileId: Int, val rootFolder: String?,
                 val profiles: List<Pair<Int, String>>)

    /** What the request dialog needs: the title's status (and in 4K), a show's seasons, and the servers it can go to. */
    class RequestInfo(val status: Int, val status4k: Int, val seasons: List<Season>, val servers: List<Server>)

    /**
     * The request dialog's facts, asked of the server (off the main thread). Seasons are a show's numbered ones
     * (specials left out, as Seerr's own dialog does); each is marked from what Seerr has of it.
     */
    fun requestInfo(config: Config, kind: String, id: Int): RequestInfo {
        val item = get(config, "$kind/$id")
        val media = item.optJSONObject("mediaInfo")
        val had = HashMap<Int, Int>()
        media?.optJSONArray("seasons")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { had[it.optInt("seasonNumber")] = it.optInt("status") } }
        val seasons = item.optJSONArray("seasons")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optInt("seasonNumber") > 0 }.map {
                val n = it.optInt("seasonNumber")
                Season(n, it.optString("name").ifBlank { "Season $n" }, it.optInt("episodeCount"), had[n] ?: STATUS_NONE)
            }
        }.orEmpty()
        val service = if (kind == "movie") "radarr" else "sonarr"
        val servers = getArray(config, "service/$service").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { s ->
                try {
                    val detail = get(config, "service/$service/${s.getInt("id")}")
                    val profiles = detail.optJSONArray("profiles")?.let { p -> (0 until p.length()).map { p.getJSONObject(it).let { o -> o.getInt("id") to o.getString("name") } } }.orEmpty()
                    Server(s.getInt("id"), s.optString("name"), s.optBoolean("is4k"), s.optBoolean("isDefault"), s.optInt("activeProfileId"),
                        s.optString("activeDirectory").ifBlank { null }, profiles)
                } catch (_: Exception) {
                    null // a server Seerr can't reach: left out, the others still offered
                }
            }
        }
        return RequestInfo(media?.optInt("status", STATUS_NONE) ?: STATUS_NONE, media?.optInt("status4k", STATUS_NONE) ?: STATUS_NONE, seasons, servers)
    }

    /**
     * Asks Seerr for [id] as the key's user (off the main thread): [seasons] of a show (null: every season), on
     * [server] with [profileId] when chosen, in 4K or not. Seerr approves it, or keeps it for approval, by that user's
     * permissions; one without the advanced permission gets the server's defaults whatever is sent.
     */
    fun request(config: Config, kind: String, id: Int, seasons: List<Int>? = null, server: Server? = null, profileId: Int? = null, is4k: Boolean = false) {
        val body = JSONObject().put("mediaType", kind).put("mediaId", id).put("is4k", is4k)
        if (kind == "tv") body.put("seasons", seasons?.let { org.json.JSONArray(it) } ?: "all")
        server?.let { body.put("serverId", it.id); it.rootFolder?.let { f -> body.put("rootFolder", f) } }
        profileId?.let { body.put("profileId", it) }
        post(config, "request", body)
    }

    // ---------- scores ----------

    private const val FOUND_MS = 14 * 24 * 3_600_000L // a score is asked again after two weeks
    private const val NONE_MS = 2 * 24 * 3_600_000L // no match, or no score yet: after two days
    private val memory: MutableMap<String, Scores?> = java.util.Collections.synchronizedMap(HashMap()) // main and network threads

    private fun cache(c: Context) = c.getSharedPreferences("seerr", Context.MODE_PRIVATE)

    /** A title with a known TMDB id is kept by that id; any other by kind, year and name. */
    fun cacheKey(kind: String, title: String, year: Int?, tmdb: Int? = null) = tmdb?.let { "$kind#$it" } ?: "$kind|${year ?: ""}|${normal(title)}"

    /** Scores already known, without asking: (known, scores). Main thread. */
    fun cached(c: Context, kind: String, title: String, year: Int?, tmdb: Int? = null): Pair<Boolean, Scores?> {
        val key = cacheKey(kind, title, year, tmdb)
        if (key in memory) return true to memory[key]
        val (scores, at) = parseCached(cache(c).getString(key, null) ?: return false to null) ?: return false to null
        if (System.currentTimeMillis() - at > if (scores != null) FOUND_MS else NONE_MS) return false to null
        memory[key] = scores
        return true to scores
    }

    /** A saved answer as "critics;audience,time" ("-" for none, "-,time" for no scores); null when unreadable or saved
     *  before the audience score was kept (it is then asked again). */
    internal fun parseCached(saved: String): Pair<Scores?, Long>? {
        val at = saved.substringAfterLast(',').toLongOrNull() ?: return null
        val value = saved.substringBeforeLast(',')
        if (value == "-") return null to at
        if (';' !in value) return null
        val (c, a) = value.split(';', limit = 2)
        return Scores(c.toIntOrNull(), a.toIntOrNull()) to at
    }

    internal fun saved(scores: Scores?, at: Long) =
        if (scores == null) "-,$at" else "${scores.critics ?: "-"};${scores.audience ?: "-"},$at"

    /**
     * Asks the server (off the main thread): the title's score, or null when it has none or isn't clearly one title.
     * [tmdb]: its TMDB id when known (Seerr's own cards), so no search is needed.
     */
    fun score(c: Context, config: Config, kind: String, title: String, year: Int?, tmdb: Int? = null): Scores? {
        val id = tmdb ?: match(search(config, title), kind, title, year)
        val scores = id?.let {
            try {
                get(config, "$kind/$it/ratings").let { r ->
                    fun int(name: String) = if (r.has(name) && !r.isNull(name)) r.getInt(name).takeIf { v -> v in 0..100 } else null
                    Scores(int("criticsScore"), int("audienceScore"))
                }
            } catch (_: java.io.FileNotFoundException) {
                null // Rotten Tomatoes has no page for it
            }
        }?.takeIf { it.critics != null || it.audience != null }
        val key = cacheKey(kind, title, year, tmdb)
        memory[key] = scores
        cache(c).edit().putString(key, saved(scores, System.currentTimeMillis())).apply()
        return scores
    }

    private fun search(config: Config, title: String): List<Hit> {
        val q = URLEncoder.encode(title, "UTF-8").replace("+", "%20") // Seerr wants spaces as %20
        val results = get(config, "search?query=$q&page=1").optJSONArray("results")
        return (0 until (results?.length() ?: 0)).mapNotNull { i ->
            val r = results!!.getJSONObject(i)
            val type = r.optString("mediaType").takeIf { it == "movie" || it == "tv" } ?: return@mapNotNull null
            val movie = type == "movie"
            Hit(r.optInt("id"), type, r.optString(if (movie) "title" else "name"), r.optString(if (movie) "originalTitle" else "originalName"),
                r.optString(if (movie) "releaseDate" else "firstAirDate").take(4).toIntOrNull())
        }
    }

    /**
     * The one result that is [title] of [kind] ("movie" or "tv"): the same name (or original name), and the same
     * [year] when the card gives one. Null when none, or when more than one could be it: a wrong score is worse than none.
     */
    fun match(hits: List<Hit>, kind: String, title: String, year: Int?): Int? {
        val name = normal(title)
        val same = hits.filter { it.kind == kind && it.id > 0 && (normal(it.title) == name || normal(it.original) == name) }
            .distinctBy { it.id }
        if (year != null) same.filter { it.year == year }.let { if (it.size == 1) return it[0].id; if (it.size > 1) return null }
        return same.singleOrNull()?.id
    }

    /** A name to compare: lower case, letters and digits only, so "Spider-Man: No Way Home" meets "Spider Man No Way Home". */
    private fun normal(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun post(config: Config, path: String, body: JSONObject): JSONObject {
        val conn = URL("${config.url.trimEnd('/')}/api/v1/$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 15000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("X-Api-Key", config.key)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            when (conn.responseCode) {
                200, 201 -> return JSONObject(conn.inputStream.bufferedReader().use { it.readText() }.ifBlank { "{}" })
                401, 403 -> throw Refused()
                else -> throw IOException("Seerr answered ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun get(config: Config, path: String) = JSONObject(fetch(config, path))

    private fun getArray(config: Config, path: String) = org.json.JSONArray(fetch(config, path))

    /** A GET of the API's [path] as text; [Refused] for a refused key, FileNotFoundException for 404. */
    private fun fetch(config: Config, path: String): String {
        val conn = URL("${config.url.trimEnd('/')}/api/v1/$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 10000
            conn.setRequestProperty("X-Api-Key", config.key)
            conn.setRequestProperty("Accept", "application/json")
            when (conn.responseCode) {
                200 -> return conn.inputStream.bufferedReader().use { it.readText() }
                401, 403 -> throw Refused()
                404 -> throw java.io.FileNotFoundException(path)
                else -> throw IOException("Seerr answered ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }
}
