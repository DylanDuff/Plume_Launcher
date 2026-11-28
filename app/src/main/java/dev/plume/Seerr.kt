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

    /** A Tomatometer score; [fresh] at 60% and over, as Rotten Tomatoes rates it. */
    class Score(val percent: Int, val fresh: Boolean)

    /** One search result: its TMDB [id], "movie" or "tv", its names and release year. */
    class Hit(val id: Int, val kind: String, val title: String, val original: String, val year: Int?)

    val urlField = KeyField("url", "Seerr address", "https?://[^\\s]{3,200}", 200, secret = false)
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

    // ---------- scores ----------

    private const val FOUND_MS = 14 * 24 * 3_600_000L // a score is asked again after two weeks
    private const val NONE_MS = 2 * 24 * 3_600_000L // no match, or no score yet: after two days
    private val memory: MutableMap<String, Score?> = java.util.Collections.synchronizedMap(HashMap()) // main and network threads

    private fun cache(c: Context) = c.getSharedPreferences("seerr", Context.MODE_PRIVATE)

    fun cacheKey(kind: String, title: String, year: Int?) = "$kind|${year ?: ""}|${normal(title)}"

    /** A score already known, without asking: (known, score). Main thread. */
    fun cached(c: Context, kind: String, title: String, year: Int?): Pair<Boolean, Score?> {
        val key = cacheKey(kind, title, year)
        if (key in memory) return true to memory[key]
        val saved = cache(c).getString(key, null) ?: return false to null
        val parts = saved.split(',')
        val at = parts.last().toLongOrNull() ?: return false to null
        val score = parts.first().toIntOrNull()?.let { Score(it, it >= 60) }
        if (System.currentTimeMillis() - at > if (score != null) FOUND_MS else NONE_MS) return false to null
        memory[key] = score
        return true to score
    }

    /** Asks the server (off the main thread): the title's score, or null when it has none or isn't clearly one title. */
    fun score(c: Context, config: Config, kind: String, title: String, year: Int?): Score? {
        val q = URLEncoder.encode(title, "UTF-8").replace("+", "%20") // Seerr wants spaces as %20
        val results = get(config, "search?query=$q&page=1").optJSONArray("results")
        val hits = (0 until (results?.length() ?: 0)).mapNotNull { i ->
            val r = results!!.getJSONObject(i)
            val type = r.optString("mediaType").takeIf { it == "movie" || it == "tv" } ?: return@mapNotNull null
            val movie = type == "movie"
            Hit(r.optInt("id"), type, r.optString(if (movie) "title" else "name"), r.optString(if (movie) "originalTitle" else "originalName"),
                r.optString(if (movie) "releaseDate" else "firstAirDate").take(4).toIntOrNull())
        }
        val id = match(hits, kind, title, year)
        val score = id?.let {
            try {
                get(config, "$kind/$it/ratings").let { r -> if (r.has("criticsScore") && !r.isNull("criticsScore")) r.getInt("criticsScore") else null }
            } catch (_: java.io.FileNotFoundException) {
                null // Rotten Tomatoes has no page for it
            }
        }?.takeIf { it in 0..100 }?.let { Score(it, it >= 60) }
        val key = cacheKey(kind, title, year)
        memory[key] = score
        cache(c).edit().putString(key, "${score?.percent ?: "-"},${System.currentTimeMillis()}").apply()
        return score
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

    private fun get(config: Config, path: String): JSONObject {
        val conn = URL("${config.url.trimEnd('/')}/api/v1/$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 10000
            conn.setRequestProperty("X-Api-Key", config.key)
            conn.setRequestProperty("Accept", "application/json")
            when (conn.responseCode) {
                200 -> return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                401, 403 -> throw Refused()
                404 -> throw java.io.FileNotFoundException(path)
                else -> throw IOException("Seerr answered ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }
}
