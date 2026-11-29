package dev.plume

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The user's own Jellyfin server, for rows of its own on Home: Next Up (the next episode of each show being watched)
 * and Recently Added. Signed in once with a user name and password; only the token Jellyfin hands back is kept (in
 * noBackupFilesDir), never the password. Cards open in a Jellyfin app that takes an item id (see
 * MainActivity.JELLYFIN_PLAYERS); images come straight from the server.
 */
internal object Jellyfin {
    class Config(val url: String, val user: String, val userId: String, val token: String)

    /** One movie or episode as a card shows it. [image] is a 16:9 picture's address on the server. */
    data class Item(
        val id: String, val movie: Boolean, val title: String, val episodeName: String?, val season: Int?, val episode: Int?,
        val year: Int?, val runTicks: Long, val positionTicks: Long, val image: String?, val genres: List<String> = emptyList(),
        val seasons: Int? = null, // a show's: how many seasons it has
    )

    /** The server turned the sign-in or the token down. */
    class Refused : IOException("Jellyfin refused the sign-in")

    val urlField = KeyField("url", "Jellyfin address", "https?://[^\\s]{3,200}", 200, kind = KeyKind.ADDRESS)
    val userField = KeyField("user", "Jellyfin user name", "[^\\n]{1,128}", 128, kind = KeyKind.TEXT)
    val passwordField = KeyField("password", "Jellyfin password", "[^\\n]{0,256}", 256)
    val form = KeyForm("Jellyfin",
        "The address you open Jellyfin at, such as http://192.168.1.10:8096, and your own Jellyfin user name and password. " +
            "The TV keeps the sign-in Jellyfin gives back, not the password.",
        listOf(urlField, userField, passwordField))

    private fun file(c: Context) = AtomicFile(File(c.noBackupFilesDir, "jellyfin"))

    // Read once: the rows ask on every refresh.
    @Volatile private var read = false
    @Volatile private var current: Config? = null

    fun config(c: Context): Config? {
        if (!read) {
            current = try {
                JSONObject(file(c).readFully().decodeToString()).let { Config(it.getString("url"), it.getString("user"), it.getString("userId"), it.getString("token")) }
            } catch (_: Exception) {
                null
            }
            read = true
        }
        return current
    }

    /** Saves [config] (null signs out). */
    fun save(c: Context, config: Config?) {
        val f = file(c)
        if (config == null) f.delete()
        else {
            val out = f.startWrite()
            try {
                out.write(JSONObject().put("url", config.url).put("user", config.user).put("userId", config.userId)
                    .put("token", config.token).toString().encodeToByteArray())
                f.finishWrite(out)
            } catch (e: IOException) {
                f.failWrite(out)
                throw e
            }
        }
        current = config
        read = true
    }

    /** Signs in as [user] (off the main thread): the token and the user's id, as a config to save. [Refused] when wrong. */
    fun signIn(url: String, user: String, password: String, device: String): Config {
        val base = url.trim().trimEnd('/')
        val answer = JSONObject(request(base, "Users/AuthenticateByName", null, device,
            JSONObject().put("Username", user).put("Pw", password)))
        return Config(base, user, answer.getJSONObject("User").getString("Id"), answer.getString("AccessToken"))
    }

    /** The next episode of each show being watched, most recent first. */
    fun nextUp(config: Config, device: String, max: Int = 20): List<Item> =
        items(config, JSONObject(request(config.url, "Shows/NextUp?userId=${config.userId}&limit=$max&enableUserData=true$FIELDS", config.token, device)).optJSONArray("Items"))

    /**
     * What came into the libraries last: movies, and shows as the show itself (its genres, year and seasons), however
     * many of its episodes came in, each once, in the order they came.
     */
    fun latest(config: Config, device: String, max: Int = 20): List<Item> {
        val list = JSONArray(request(config.url, "Users/${config.userId}/Items/Latest?limit=$max&includeItemTypes=Movie,Episode&enableUserData=true$FIELDS", config.token, device))
        // Each entry as (its own item, or the show it belongs to): new episodes stand for their show.
        val entries = (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { o ->
            when (o.optString("Type")) {
                "Episode" -> o.optString("SeriesId").takeIf { it.isNotEmpty() }?.let { null to it }
                else -> o to null
            }
        }
        val showIds = entries.mapNotNull { it.second }.distinct()
        val shows = if (showIds.isEmpty()) emptyMap() else {
            val got = JSONObject(request(config.url, "Users/${config.userId}/Items?ids=${showIds.joinToString(",")}&enableUserData=true$FIELDS", config.token, device)).optJSONArray("Items")
            (0 until (got?.length() ?: 0)).map { got!!.getJSONObject(it) }.associateBy { it.optString("Id") }
        }
        val items = entries.mapNotNull { (own, show) -> (own ?: shows[show])?.let { item(config, it) } }.distinctBy { it.id }
        // A show's ChildCount counts its episodes when they sit straight under it (no season folders): ask for its seasons.
        return items.map { i -> if (i.movie || i.season != null) i else i.copy(seasons = seasons(config, device, i.id)) }
    }

    /** How many seasons show [id] has, Specials (season 0) left out; null when unknown. */
    private fun seasons(config: Config, device: String, id: String): Int? = try {
        val list = JSONObject(request(config.url, "Shows/$id/Seasons?userId=${config.userId}", config.token, device)).optJSONArray("Items")
        (0 until (list?.length() ?: 0)).count { list!!.getJSONObject(it).optInt("IndexNumber", -1) != 0 }.takeIf { it > 0 }
    } catch (_: IOException) {
        null
    }

    private const val FIELDS = "&fields=PrimaryImageAspectRatio,Genres&enableImageTypes=Primary,Backdrop,Thumb&imageTypeLimit=1"

    private fun items(config: Config, list: JSONArray?): List<Item> =
        (0 until (list?.length() ?: 0)).mapNotNull { i -> item(config, list!!.getJSONObject(i)) }

    private fun item(config: Config, o: JSONObject): Item? {
        val type = o.optString("Type")
        val episode = type == "Episode"
        if (type != "Movie" && !episode && type != "Series") return null
        fun int(name: String) = if (o.has(name) && !o.isNull(name)) o.optInt(name) else null
        val user = o.optJSONObject("UserData")
        return Item(
            id = o.getString("Id"), movie = type == "Movie",
            title = (if (episode) o.optString("SeriesName") else o.optString("Name")).ifBlank { o.optString("Name") },
            episodeName = o.optString("Name").takeIf { episode && it.isNotBlank() },
            season = if (episode) int("ParentIndexNumber") else null, episode = if (episode) int("IndexNumber") else null,
            year = int("ProductionYear"), runTicks = o.optLong("RunTimeTicks"), positionTicks = user?.optLong("PlaybackPositionTicks") ?: 0L,
            image = image(config, o, episode),
            genres = o.optJSONArray("Genres")?.let { g -> (0 until g.length()).map { g.optString(it) }.filter { it.isNotBlank() } }.orEmpty(),
            seasons = null, // asked for apart (see seasons): ChildCount can be the episodes
        )
    }

    /**
     * A 16:9 picture, as the cards are: an episode's own still, else its show's thumb or backdrop; a movie's backdrop,
     * else its thumb. Null when there is none (the card keeps its plain ground).
     */
    private fun image(config: Config, o: JSONObject, episode: Boolean): String? {
        fun url(id: String, type: String, tag: String) = "${config.url}/Items/$id/Images/$type?tag=$tag&maxWidth=640&quality=85"
        val tags = o.optJSONObject("ImageTags")
        val backdrops = o.optJSONArray("BackdropImageTags")
        if (episode) {
            tags?.optString("Primary")?.takeIf { it.isNotEmpty() }?.let { return url(o.getString("Id"), "Primary", it) }
            o.optString("ParentThumbItemId").takeIf { it.isNotEmpty() }?.let { id ->
                o.optString("ParentThumbImageTag").takeIf { it.isNotEmpty() }?.let { return url(id, "Thumb", it) }
            }
            o.optString("ParentBackdropItemId").takeIf { it.isNotEmpty() }?.let { id ->
                o.optJSONArray("ParentBackdropImageTags")?.optString(0)?.takeIf { it.isNotEmpty() }?.let { return url(id, "Backdrop/0", it) }
            }
            return null
        }
        backdrops?.optString(0)?.takeIf { it.isNotEmpty() }?.let { return url(o.getString("Id"), "Backdrop/0", it) }
        tags?.optString("Thumb")?.takeIf { it.isNotEmpty() }?.let { return url(o.getString("Id"), "Thumb", it) }
        return null
    }

    /** Jellyfin's own client header: who is asking, from which device, with the token once signed in. */
    private fun authorization(device: String, token: String?) =
        "MediaBrowser Client=\"Plume\", Device=\"Android TV\", DeviceId=\"${URLEncoder.encode(device, "UTF-8")}\", Version=\"1\"" +
            (token?.let { ", Token=\"$it\"" } ?: "")

    /** A GET (or a POST of [body]) to the server's [path]; the answer as text. [Refused] for 401 or 403. */
    private fun request(base: String, path: String, token: String?, device: String, body: JSONObject? = null): String {
        val conn = URL("$base/$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 15000
            conn.setRequestProperty("Authorization", authorization(device, token))
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            }
            when (conn.responseCode) {
                200 -> return conn.inputStream.bufferedReader().use { it.readText() }
                401, 403 -> throw Refused()
                else -> throw IOException("Jellyfin answered ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }
}
