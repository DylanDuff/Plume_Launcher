package dev.plume

import android.content.Context
import android.graphics.BitmapFactory
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Unsplash photos as the wallpaper, with the user's own access key (Plume ships none). A topic (Unsplash's
 * categories) changes photo on the wallpaper interval; a single photo stays. The photo showing is kept on disk, and for
 * a topic the next one too (fetched ahead, so a change never waits on the network); both go when another wallpaper is
 * chosen.
 *
 * API guidelines this follows: photos are fetched from the URLs the API returns (with sizing parameters), each photo
 * set as the wallpaper is reported to its download_location, and the photographer is credited on the home screen.
 */
internal object Unsplash {
    /** "unsplash:<topic id>:<title>": a topic that changes photo. */
    const val TOPIC = "unsplash:"
    /** "unsplash-photo:<photo id>": one photo that stays. */
    const val PHOTO = "unsplash-photo:"

    /** Keys are 43 URL-safe characters today; the range leaves room for Unsplash to change that. */
    val field = KeyField("key", "Unsplash access key", "[A-Za-z0-9_-]{20,64}", 64)
    val form = KeyForm("Unsplash",
        """Create an app at <a href="https://unsplash.com/oauth/applications" target="_blank" rel="noopener">Unsplash Developers</a> and copy its <strong>Access Key</strong>.""",
        listOf(field))

    data class Topic(val id: String, val title: String, val cover: String?)

    data class Photo(val id: String, val author: String, val raw: String, val thumb: String, val track: String)

    /** The key was refused (401), or the hour's requests are used up (403). */
    class Refused(val limited: Boolean) : IOException(if (limited) "Unsplash rate limit" else "Unsplash refused the key")

    fun isChoice(choice: String) = choice.startsWith(TOPIC) || choice.startsWith(PHOTO)

    fun topicChoice(t: Topic) = "$TOPIC${t.id}:${t.title}"

    fun topicId(choice: String) = choice.removePrefix(TOPIC).substringBefore(':')

    fun topicTitle(choice: String) = choice.removePrefix(TOPIC).substringAfter(':')

    fun file(c: Context) = File(c.filesDir, "unsplash.jpg")

    /** A topic's next photo, fetched ahead of its turn. */
    fun nextFile(c: Context) = File(c.filesDir, "unsplash-next.jpg")

    private fun keyFile(c: Context) = AtomicFile(File(c.noBackupFilesDir, "unsplash-key"))

    fun key(c: Context): String? = try {
        keyFile(c).readFully().decodeToString().takeIf(field::valid)
    } catch (_: IOException) {
        null
    }

    fun saveKey(c: Context, key: String?) {
        val file = keyFile(c)
        if (key == null) return file.delete()
        val out = file.startWrite()
        try {
            out.write(key.encodeToByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }

    /** Throws [Refused] for a wrong key; any other exception means Unsplash could not be asked. */
    fun check(key: String) {
        request("topics?per_page=1", key)
    }

    fun topics(key: String): List<Topic> = JSONArray(request("topics?per_page=30&order_by=featured", key)).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { t ->
            Topic(t.getString("id"), t.getString("title"), t.optJSONObject("cover_photo")?.optJSONObject("urls")?.optString("small"))
        }
    }

    fun photos(key: String, topic: String, page: Int): List<Photo> =
        JSONArray(request("topics/${enc(topic)}/photos?per_page=30&page=$page&orientation=landscape", key)).let { a ->
            (0 until a.length()).map { photo(a.getJSONObject(it)) }
        }

    fun random(key: String, topic: String): Photo =
        photo(JSONObject(request("photos/random?topics=${enc(topic)}&orientation=landscape&content_filter=high", key)))

    fun photo(key: String, id: String): Photo = photo(JSONObject(request("photos/${enc(id)}", key)))

    /**
     * Puts [photo] on disk in [to] (the wallpaper, or the next one), sized for the screen. [report] tells Unsplash it is
     * used, as it asks; a photo fetched ahead is reported with [report] when it goes on screen instead.
     */
    fun download(c: Context, key: String, photo: Photo, width: Int, height: Int, to: File = file(c), report: Boolean = true) {
        val part = File(c.filesDir, to.nameWithoutExtension + ".part")
        try {
            val sep = if ('?' in photo.raw) '&' else '?'
            connect("${photo.raw}${sep}w=$width&h=$height&fit=crop&crop=entropy&fm=jpg&q=85", null).inputStream.use { input ->
                part.outputStream().use { input.copyTo(it) }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(part.path, bounds)
            if (bounds.outWidth <= 0 || !part.renameTo(to)) throw IOException("not a picture")
        } finally {
            part.delete()
        }
        if (report) report(key, photo.track)
    }

    /** Tells Unsplash a photo is used (its download_location). Best effort: the photo is already the wallpaper. */
    fun report(key: String, track: String) {
        runCatching { connect(track, key).inputStream.close() }
    }

    fun drop(c: Context) {
        for (f in listOf(file(c), nextFile(c), File(c.filesDir, "unsplash.part"), File(c.filesDir, "unsplash-next.part"))) f.delete()
    }

    private fun photo(p: JSONObject): Photo {
        val urls = p.getJSONObject("urls")
        return Photo(p.getString("id"), p.optJSONObject("user")?.optString("name").orEmpty().ifBlank { "Unsplash" },
            urls.getString("raw"), urls.getString("small"), p.getJSONObject("links").getString("download_location"))
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun request(path: String, key: String): String {
        val conn = connect("https://api.unsplash.com/$path", key)
        try {
            when (conn.responseCode) {
                200 -> return conn.inputStream.bufferedReader().use { it.readText() }
                401 -> throw Refused(false)
                403 -> throw Refused(true)
                else -> throw IOException("Unsplash answered ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun connect(url: String, key: String?): HttpURLConnection {
        // Only Unsplash's own hosts get the key; photo files come from its image CDN.
        val host = URL(url).host
        require(url.startsWith("https://") && (host == "unsplash.com" || host.endsWith(".unsplash.com"))) { "not an Unsplash address" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 20000
            if (key != null && host == "api.unsplash.com") {
                setRequestProperty("Authorization", "Client-ID $key")
                setRequestProperty("Accept-Version", "v1")
            }
        }
    }
}
