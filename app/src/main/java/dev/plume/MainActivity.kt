package dev.plume

import android.animation.ObjectAnimator
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.app.Dialog
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.TransitionDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.text.Editable
import android.text.InputFilter
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.text.style.BulletSpan
import android.text.style.StyleSpan
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.TextClock
import android.widget.Toast
import android.widget.VideoView
import android.view.SurfaceView
import java.io.File
import java.lang.ref.WeakReference
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.net.URLEncoder
import java.util.Calendar
import java.util.Date
import java.util.concurrent.Executors
import org.json.JSONObject

/** Light/dark from the launcher's theme setting; shared with the Gallery screensaver. Wallpaper: dark on a dark picture. */
internal fun prefersDark(prefs: SharedPreferences) = when (prefs.getString("theme", "light")) {
    "dark" -> true
    "wallpaper" -> prefs.getInt("glass_hue", GLASS_GREY).let { (it shr 16 and 0xFF) * 299 + (it shr 8 and 0xFF) * 587 + (it and 0xFF) * 114 } < 128_000
    "auto" -> autoDark(sunPlace(prefs), System.currentTimeMillis(), Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
    else -> false
}

/** The weather's location (found or chosen), kept on the TV: Auto follows the sun there. Null until there is one. */
internal fun sunPlace(prefs: SharedPreferences) =
    if (prefs.contains("geo_lat")) prefs.getFloat("geo_lat", 0f).toDouble() to prefs.getFloat("geo_lon", 0f).toDouble() else null

/** Dark from sunset to sunrise at [place]; with no place, from 19:00 to 7:00 as before. */
internal fun autoDark(place: Pair<Double, Double>?, now: Long, hour: Int) =
    if (place == null) hour !in 7..18 else Sun.dark(place.first, place.second, now)

/** "1.10" > "1.9" > "1.2.1" > "1.2": compared number by number, missing parts count as 0. */
internal fun newerVersion(a: String, b: String): Boolean {
    val x = a.split('.').map { it.toIntOrNull() ?: 0 }
    val y = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

/** "external" covers every attached volume (USB drives too) from Android 10; before that only the main one. */
internal val PHOTOS: Uri by lazy { // lazy: unit tests load this file without Android
    if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
}

/** Photo ids in a "folder:<bucket id>:<name>" choice. */
internal fun folderPhotos(cr: ContentResolver, choice: String): List<Long> =
    cr.query(PHOTOS, arrayOf(MediaStore.Images.Media._ID), "${MediaStore.Images.Media.BUCKET_ID} = ?", arrayOf(choice.split(':')[1]), null)
        ?.use { c -> List(c.count) { c.moveToNext(); c.getLong(0) } } ?: emptyList()

/** Picks the current or next photo from [ids], preserving [deck] if the media scan is still pending. */
internal fun pickFolderPhoto(
    ids: List<Long>,
    currentSaved: Long?,
    deck: ArrayDeque<Long>,
    previous: Long? = null,
    shuffle: (List<Long>) -> List<Long> = { it.shuffled() }
): Long? {
    if (ids.isEmpty()) return null
    val all = ids.toHashSet()
    if (currentSaved != null && currentSaved in all) return currentSaved
    deck.removeAll { it !in all }
    if (deck.isEmpty()) {
        deck.addAll(shuffle(ids))
        if (deck.size > 1 && deck.first() == previous) deck.addLast(deck.removeFirst())
    }
    return deck.removeFirstOrNull()
}

/** Whether the Google TV launcher package is active (not debloated or disabled). */
internal fun isGoogleTvLauncher(enabled: Boolean, setting: Int): Boolean =
    enabled && (setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT || setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED)

/**
 * Sort key of a Watch Next row: what you started comes before suggestions (types other than 0, "continue"), then
 * newest first. Some apps write the time in seconds, not milliseconds (Wholphin does, for what is playing): a number
 * that small is read as seconds, or it would sort a thousand times older than every other row.
 */
internal fun watchSortKey(type: Long, engaged: Long): Long {
    val millis = if (engaged in 1 until 100_000_000_000L) engaged * 1000 else engaged
    return (if (type == 0L) 1L shl 50 else 0L) + millis
}

/**
 * Sort key of a card from an app's home-screen channel. Channels have no Watch Next type, so every card counts as
 * "continue". The card's own last-watched time when the app sets one (Nuvio does), else the time the app was last
 * opened from Plume.
 */
internal fun channelSortKey(engaged: Long, opened: Long) = watchSortKey(0, if (engaged > 0) engaged else opened)

/**
 * Rows as (weight, sort key, item) to (sort key, item), highest weight first. A channel's cards often share one sort
 * key; the weight is the app's own order for them (Nuvio gives its newest the highest), and [newestPerApp] keeps it.
 */
internal fun <T> byWeight(rows: List<Triple<Long, Long, T>>) = rows.sortedByDescending { it.first }.map { it.second to it.third }

/**
 * A season or episode number fit to show, else null. Some apps store their own data in these columns (Alder puts "e"
 * and a long base64 string there), which would print as "Se EeyJzIjoi..." under the card.
 */
/** A Jellyfin item id in one form: lower case, no hyphens (the server writes them bare, apps sometimes as a UUID). */
internal fun jellyfinId(id: String?) = id?.trim()?.lowercase()?.replace("-", "")?.takeIf { it.length == 32 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

/** What a card's detail line puts between its parts, the score included: one bullet throughout. */
internal const val DETAIL_SEP = " • "

/**
 * A movie's facts for its detail line, kept short so a score still fits after them: not started, its year and two
 * genres ("2021 · Action, Sci-Fi"); started, its first genre only, as the time left follows. Null with nothing to say.
 */
internal fun movieFacts(year: Int?, genres: List<String>, started: Boolean): String? =
    listOfNotNull(year?.takeIf { !started }?.toString(), genres.take(if (started) 1 else 2).joinToString(", ").ifEmpty { null })
        .joinToString(DETAIL_SEP).ifEmpty { null }

/** An app's row name as Home shows it: "Recommended for you" is just "Recommended". */
internal fun tidyRowName(name: String): String =
    if (name.trim().equals("recommended for you", ignoreCase = true)) "Recommended" else name

/** A row name in Title Case ("Recently added" to "Recently Added"), small words kept small after the first. */
internal fun titleCase(s: String): String {
    val small = setOf("a", "an", "and", "as", "at", "by", "for", "in", "of", "on", "or", "the", "to", "with")
    return s.split(' ').mapIndexed { i, w ->
        if (i > 0 && w.lowercase() in small) w.lowercase() else w.replaceFirstChar { it.uppercaseChar() }
    }.joinToString(" ")
}

/** A show's facts for its detail line: its [seasons], then the year it started ("3 Seasons · 2019"). */
internal fun showFacts(year: Int?, seasons: String?): String? =
    listOfNotNull(seasons, year?.toString()).joinToString(DETAIL_SEP).ifEmpty { null }

internal fun displayNumber(s: String?) = s?.trim()?.takeIf { it.length in 1..6 && it.any(Char::isDigit) }

private val SEASON_SUFFIX = Regex("""^(.*?\S)\s*(?:[-–—:|]\s*|\(\s*)?(?:season|series)\s+(\d{1,3})\s*\)?$""", RegexOption.IGNORE_CASE)

/**
 * A show title with its season taken off the end ("Severance - Season 2", "Bluey: Series 3", "Fargo (Season 5)"):
 * the show's name and the season's number, which the card shows on its detail line instead. Null for no season.
 */
internal fun splitSeason(title: String): Pair<String, String?> =
    SEASON_SUFFIX.find(title.trim())?.let { m -> m.groupValues[1].trimEnd(' ', '-', '–', '—', ':', '|') to m.groupValues[2] } ?: (title to null)

/**
 * Newest first across apps (ties keep their order), each app's [perApp] newest ahead of the rest: one app's ten
 * shows can't bury the others. The rest follow, newest first, so an app on its own isn't held to [perApp].
 */
internal fun <T> newestPerApp(items: List<Pair<Long, T>>, perApp: Int, app: (T) -> String?): List<T> {
    val shown = HashMap<String?, Int>()
    val (front, rest) = items.sortedByDescending { it.first }.map { it.second }.partition { shown.merge(app(it), 1, Int::plus)!! <= perApp }
    return front + rest
}

/**
 * The cards of one source of a split row (By title, Per channel), in the order of the mixed row: newest first by the sort key, not
 * the order the channel lists them in. Turned-off apps and repeats are left out, and no more than [limit] stay.
 */
internal fun <T> sourceCards(items: List<Pair<Long, T>>, perApp: Int, limit: Int, app: (T) -> String?, off: (T) -> Boolean, same: (T) -> String): List<T> =
    newestPerApp(items, perApp, app).filter { !off(it) }.distinctBy(same).take(limit)

/**
 * Whether an app's home-screen channel feeds Continue Watching. Channels named "Continue Watching" (Stremio's) start
 * on, every other one (Plex On Deck, a Stremio catalog) starts off; [flipped] holds the ones the user switched.
 */
/** A channel is on by default when it is a Continue Watching row, or every row is on by default ([allOn], fresh installs). */
/** The Bold twin of a Solar icon ("<name>_fill"), shown while its row or button is focused; [res] itself when there is none. */
internal fun Context.filledIcon(res: Int) =
    resources.getIdentifier(resources.getResourceEntryName(res) + "_fill", "drawable", packageName).takeIf { it != 0 } ?: res

internal fun channelOn(name: String, key: String, flipped: Set<String>, allOn: Boolean = false) =
    (allOn || name.equals("Continue Watching", ignoreCase = true)) != (key in flipped)

private val SET_TOP_WORDS = listOf("sky", "tivo", "xfinity", "comcast", "directv", "dish", "stb", "set-top", "settop", "cable", "satellite", "freesat", "freeview")
private val AUDIO_WORDS = listOf("soundbar", "sound bar", "sonos", "avr", "receiver", "home theater", "home theatre", "bose", "denon", "marantz", "onkyo", "yamaha", "harman", "jbl")

/**
 * Icon key for an HDMI tile, from its name: the CEC device name, or the name the user gave the input in TV
 * settings. Android doesn't give apps the CEC device type, so the name is all there is. One brand word covers
 * the family ("PlayStation" is PS3 to PS5). [named]: a CEC device, which is a player when nothing else matches.
 */
internal fun hdmiIcon(name: String, named: Boolean): String {
    val n = name.lowercase()
    return when {
        "playstation" in n -> "playstation"
        "xbox" in n -> "xbox"
        "nintendo" in n || "switch" in n -> "nintendoswitch"
        "apple tv" in n || "appletv" in n -> "appletv"
        "shield" in n -> "nvidia"
        "chromecast" in n || "google tv" in n -> "chromecast"
        SET_TOP_WORDS.any { it in n } -> "settop"
        named -> "playback"
        else -> "hdmi"
    }
}

/** Soundbars and AV receivers name themselves over CEC too, but there's nothing to switch to. */
internal fun isAudioDevice(name: String) = name.lowercase().let { n -> AUDIO_WORDS.any { it in n } }

/**
 * An app is in the home row unless it was taken out; it stays in All apps either way. An [extra] app starts out of
 * the row, so for it [hidden] lists the ones put in.
 */
internal fun inRow(pkg: String, hidden: Set<String>, extra: Boolean = false) = (pkg in hidden) == extra

/** A phone app the TV maker put on (no TV entry): All apps shows it only after Show mobile apps, the home row only when added. */
internal fun isExtraApp(tvEntry: Boolean, systemApp: Boolean) = !tvEntry && systemApp

/**
 * Before the Sources list, an input with a signal or a CEC name was in the row without a pin. Once, on the update,
 * pin every input that was in the row so that no tile goes away. [inputs]: the input key and whether it has no signal.
 */
internal fun pinsAfterSourcesUpdate(inputs: List<Pair<String, Boolean>>, hidden: Set<String>, pinned: Set<String>) =
    pinned + inputs.filter { (pkg, offline) -> pkg !in hidden && (!offline || pkg in pinned) }.map { it.first }

/** The icon styles, in the order the setting steps through them. */
internal val ICON_STYLE_KEYS = listOf("mono", "colour", "banner", "bannermono")

/** Banner and Monochrome banner: the row shows the apps' own pictures in 16:9 tiles. */
internal fun isBannerStyle(style: String) = style.startsWith("banner")

/** The style a stored choice means. Before styles, Colour was an on/off setting ([oldColour]): it decides until a style is picked. */
internal fun iconStyleOf(stored: String?, oldColour: Boolean) =
    stored?.takeIf { it in ICON_STYLE_KEYS } ?: if (oldColour) "colour" else "mono"

/** Allowed to start an activity from the background because the Home button service is bound. */
class Updated : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        c.startActivity(Intent(c, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

internal fun <T> preferTvApps(tv: List<T>, other: List<T>, pkg: (T) -> String) = (tv + other).distinctBy(pkg)

class MainActivity : Activity() {

    /**
     * An app's icon is loaded once, but not held: the mono mark and the accent colour are made from it and kept, and a
     * tile that shows the icon holds its own copy, so ~20 launcher icons (up to a megabyte each) need not stay in memory.
     * If the garbage collector took it before it was needed, [load] brings it back.
     * [offline]: an HDMI port with no signal right now (the Sources list says so).
     */
    private class App(val pkg: String, val label: String, val launch: Intent, icon: Drawable, val offline: Boolean = false,
                      private val load: (() -> Drawable)? = null, val extra: Boolean = false) {
        private val strong = if (load == null) icon else null // our own drawables (HDMI marks) are tiny and have no loader
        private var weak = java.lang.ref.WeakReference(icon)
        val icon: Drawable get() = strong ?: weak.get() ?: load!!().also { weak = java.lang.ref.WeakReference(it) }
    }
    /** [group]: what shares the front places in Continue Watching, the app or, for an app channel, that channel. */
    /** [kind]: "movie" or "tv" when the app says which (for its Rotten Tomatoes score, see Seerr); [year]: its release year. */
    private class Prog(val title: String, val sub: String, val progress: Int, val image: String?, val intent: String?, val pkg: String?,
                       val group: String? = pkg, val kind: String? = null, val year: Int? = null, val tmdb: Int? = null,
                       val status: Int = Seerr.STATUS_NONE, val jf: String? = null)
    /** One row of cards you can switch to: Watch Next, or one app channel that is on. */
    private class CardSource(val key: String, val title: String)
    /**
     * What the shows row holds: the [sources] it is split in (none when mixed), the one on show and its cards.
     * Per channel, [below] holds every other source with its cards, a row each under the shows row.
     */
    private class Cards(val sources: List<CardSource>, val current: CardSource?, val list: List<Prog>, val ahead: List<String> = emptyList(),
                        val below: List<Pair<CardSource, List<Prog>>> = emptyList())

    /**
     * A row of show cards: the shows row, or a Per channel row under it ([title] set). Cards exist up to index [fill]'s
     * last only: the four on screen and the four after them, more as focus moves on. Every card costs drawing time on
     * each frame of the home screen (20 dropped ~6% of frames on the test TV, 8 about 2%), on screen or not, so the rest
     * of the list waits until focus gets near.
     */
    private inner class CardRow(val row: LinearLayout, var list: List<Prog>, val source: CardSource? = null, val title: TextView? = null) {
        /** The card focus last had in this row, so Up and Down come back to it. */
        var last: View? = null

        /** The colour of the cards' text: the shows row's, or the one for the rows that scroll over the whole wallpaper. */
        val ink get() = if (title == null) watchInk else stackInk

        /** Per channel, an app's own row already names the app, so its cards leave out the app's mark; Watch Next keeps it. */
        val marks get() = cardsMode() != ShowRows.PER_CHANNEL || (source ?: cardCurrent)?.key == WATCH_NEXT

        fun fill(last: Int) {
            while (row.childCount <= minOf(last, list.size - 1)) {
                val col = watchCard(list[row.childCount], row.childCount > 0, ink, marks) as ViewGroup
                if (!text) cardText(col, false, hidden)
                row.addView(col)
                if (dimmed > 0f) paint()
            }
        }

        private var text = true
        // Hidden text keeps its space in the shows row, so the first screen doesn't move; a stacked row closes up.
        private val hidden get() = if (title == null) View.INVISIBLE else View.GONE

        /** The cards' titles and details shown ([on]) or hidden; see [labelRows]. */
        fun showText(on: Boolean) {
            if (on == text) return
            text = on
            for (col in columns()) cardText(col, on, hidden)
        }

        private var dimmed = 0f // 0 bright .. 1 dimmed
        private var dimming: ValueAnimator? = null

        /**
         * Darkens the posters (a colour filter) and fades the title, easing over [ROW_EASE_MS]. Not the row's alpha: a
         * row at part alpha is drawn into an extra buffer on every frame, too much for a TV's GPU while it scrolls.
         */
        fun dim(on: Boolean) {
            val to = if (on) 1f else 0f
            if (dimming?.isRunning != true && dimmed == to) return
            dimming?.cancel()
            dimming = ValueAnimator.ofFloat(dimmed, to).apply {
                duration = ROW_EASE_MS
                interpolator = STANDARD
                addUpdateListener { paint(it.animatedValue as Float) }
                start()
            }
        }

        /** Dimmed [amount] of the way: also for cards built later, so a new card matches its row. */
        fun paint(amount: Float = dimmed) {
            dimmed = amount
            val shade = (255 - (255 * (1 - ROW_DIM) * amount)).toInt()
            val filter = if (amount == 0f) null else PorterDuffColorFilter(Color.rgb(shade, shade, shade), PorterDuff.Mode.MULTIPLY)
            for (img in posters()) img.colorFilter = filter
            title?.alpha = TITLE_REST * (1 - (1 - ROW_DIM) * amount)
        }

        /** One card's text again: its focus changed, which decides whether it shows its title (see [cardText]). */
        fun label(col: ViewGroup) = cardText(col, text, hidden)

        /** Every card's text and shade as this row wants them: its cards came from another row (see swapTopRow). */
        fun adopt() {
            for (col in columns()) cardText(col, text, hidden)
            paint()
        }

        fun card(at: Int): View? = (row.getChildAt(at) as? ViewGroup)?.getChildAt(0)

        /** Where Up or Down lands in this row: the card it last had, else its first. */
        fun landing() = last?.takeIf { it.isAttachedToWindow && it.parent?.parent === row } ?: card(0)

        fun columns() = (0 until row.childCount).map { row.getChildAt(it) as ViewGroup }

        fun posters() = columns().map { CardParts(it).img }
    }

    internal val isl by lazy { CueView(this) }
    internal val prefs by lazy { getSharedPreferences("home", MODE_PRIVATE) }
    private val io = Executors.newSingleThreadExecutor()
    /** Network work that must not queue behind [io]'s decodes: Unsplash lists, photos and their small pictures. */
    private val web = Executors.newFixedThreadPool(3)
    /** Small wallpaper pictures for the settings grids, by choice and size; 8 MB holds every built-in twice over. */
    private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    // Posters get their own threads: one slow image server must not hold up the rest (or the row data).
    internal val posterIo = Executors.newFixedThreadPool(3)
    private val loading = java.util.Collections.synchronizedSet(HashSet<String>())
    internal val ui = Handler(Looper.getMainLooper())
    /** Recent apps' full-size Continue Watching art, apart so it never pushes the row's posters out. */
    private val windowArt = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** Home's network pictures on disk, kept while used (see ImageCache); pruned at most every [IMAGE_PRUNE_MS]. */
    internal val images by lazy { ImageCache(File(cacheDir, "images")) }
    private var imagesPruned = 0L

    internal val posters = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    // Kept across activity rebuilds (theme switch), so the new home screen shows its apps at once.
    private var apps = APPS ?: emptyList()
    private var sources = SOURCES ?: emptyList() // HDMI ports and the devices on them: the Sources list, not the apps
    private var cvteSourcePanel = CVTE_SOURCE_PANEL
    private var appsDirty = APPS == null
    private var appGeneration = 0
    private var iconPack: IconPacks.Pack? = null
    private var iconPackStamp = ""
    private var watchKey: String? = null
    private var cardSources = emptyList<CardSource>() // By title and Per channel: the sources the shows row is split in
    private var cardCurrent: CardSource? = null
    private var switching = false // the next list is another source of the same row: its cards are swapped in place
    internal var lastTop: View? = null // last focused view in each home row, so Up/Down return to it
    private var lastApp: View? = null
    private var editing = false
    private var grabbed: View? = null
    private var holdFired = false
    private var dark = false
    internal var fg = Color.BLACK
    private var ground = Color.WHITE
    private var cardRest = intArrayOf(Color.WHITE, Color.WHITE)
    private var cardLit = cardRest

    private lateinit var appRow: LinearLayout
    private lateinit var watchRow: LinearLayout
    private lateinit var shows: CardRow // the shows row's cards (watchRow)
    private lateinit var home: HomeScroll
    private lateinit var stack: LinearLayout // Per channel: the rows under the shows row
    private var stackRows = emptyList<CardRow>()
    private lateinit var watchTitle: CrossfadeLabel
    private val appsTitle by lazy { findViewById<TextView>(R.id.appsTitle) }
    private lateinit var watchScroll: View
    private val appScroll by lazy { findViewById<View>(R.id.appScroll) }
    private var titleAlpha = 1f // the row title's own alpha from the layout, read before placeRow fades it
    private var rowOut = false // "Show row: On Down": the bottom row has focus, so it's slid in
    internal lateinit var allApps: View
    private lateinit var allAppsGrid: GridLayout
    internal lateinit var controlButton: ImageView // the top right: opens the control center
    internal lateinit var glass: GlassLayer // paints the blurred wallpaper under glass tiles
    internal fun glassReady() = ::glass.isInitialized // false until the screen is built
    private lateinit var videoWallpaper: VideoWallpaper

    internal var resumed = false
    private var ready = false // false while the user is still locked: no prefs, files or cache yet
    private var recreating = false
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = rebuildWhenUnlocked()
    }
    private val refreshIfDirty = Runnable { if (appsDirty && !editing) refreshApps() } // not while a tile is being moved: onResume catches up

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            appsDirty = true
            appGeneration++ // discard work that started before this package changed
            i.data?.schemeSpecificPart?.let { GLYPHS.remove(it); ACCENTS.remove(it) } // an update may bring a new icon
            // The system can tell us after we are back in front, for example after an uninstall: onResume has run already.
            if (resumed) {
                ui.removeCallbacks(refreshIfDirty)
                ui.postDelayed(refreshIfDirty, 300L)
            }
        }
    }

    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
            ui.post {
                if (isDestroyed) return@post
                showNet(caps)
                // Online again (e.g. Wi-Fi coming up after boot): fetch any posters that failed meanwhile.
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) retryPosters()
            }
        }

        override fun onLost(n: Network) {
            ui.post { showNet(null) }
        }
    }

    /** The user is unlocked now: rebuild the home screen, so it reads the now-available saved data. */
    private fun channelsAllOn() = prefs.getBoolean("ch_all_on", false)

    /** The remote's gear button opens the shade (Override Control Shade, run by the Home service). */
    private fun gearOpensShade() = prefs.getBoolean(Remap.SETTINGS_KEY, false) && homeServiceOn()

    /**
     * The shade button hides only while the gear button opens the shade: the shade is the way to Plume's settings, so
     * it must stay reachable. Turning the override off brings the button back.
     */
    internal fun shadeButtonShown() = !(prefs.getBoolean("shade_hidden", false) && gearOpensShade())

    internal fun cueRight() = prefs.getString("cue_place", "center") == "right"

    /** The top bar as the settings say: the shade button shown or not, and Cue's pills placed to suit. */
    internal fun applyTopBar() {
        controlButton.visibility = if (shadeButtonShown()) View.VISIBLE else View.GONE
        isl.place()
    }

    /** Where focus goes in the top bar: the shade button, or the apps when it is hidden. */
    internal fun topFocus(): View = controlButton.takeIf { it.visibility == View.VISIBLE } ?: appRow.getChildAt(0) ?: controlButton

    private fun rebuildWhenUnlocked() {
        if (ready || recreating || isFinishing || isDestroyed) return
        recreating = true
        recreate()
    }

    // Every launch from the home screen goes through here, so Fire TV's Home watch knows Amazon's home may show first.
    override fun startActivity(intent: Intent?, options: Bundle?) {
        HomeOverride.running?.launched()
        super.startActivity(intent, options)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // The system starts Home before the user unlocks (Direct Boot). Register first, so a missed
        // broadcast cannot leave the home screen empty. Do not read prefs, files or the cache yet.
        registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        if (!getSystemService(UserManager::class.java).isUserUnlocked) {
            setContentView(View(this).apply { setBackgroundColor(Color.BLACK) })
            return
        }
        ready = true
        loadLists() // the servers' rows as they last were, so they show with the first rows (a small file)
        // A fresh install (nothing saved yet) shows every app's rows by default; one from before keeps the old default
        // (only "Continue Watching" rows), so nobody's choices flip. Decided once.
        if (!prefs.contains("ch_all_on")) prefs.edit().putBoolean("ch_all_on", prefs.all.isEmpty()).apply()
        setContentView(R.layout.activity_main)
        if (prefs.contains("lock_pin")) prefs.edit().remove("lock_pin").apply() // the PIN lock is gone: no stale hash kept
        if (prefs.contains("smooth_volume")) prefs.edit().remove("smooth_volume").apply() // Smooth Volume is gone
        glass = GlassLayer(this)
        // Over the wallpaper and its blurred backdrop, under the home page: the frost sits behind the tiles.
        findViewById<ViewGroup>(R.id.root).let { it.addView(glass, it.indexOfChild(it.findViewById(R.id.home)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        videoWallpaper = VideoWallpaper(findViewById<SurfaceView>(R.id.videoWallpaper),
            { findViewById<ImageView>(R.id.wallpaper).alpha = 0f },
            { findViewById<ImageView>(R.id.wallpaper).alpha = 1f; if (resumed) toast(getString(R.string.video_cannot_play), long = true) })
        for (id in intArrayOf(R.id.appScroll, R.id.watchScroll, R.id.allApps)) findViewById<View>(id).setOnScrollChangeListener { _, _, _, _, _ -> glass.kick(150) }
        findViewById<View>(R.id.home).setOnScrollChangeListener { _, _, y, _, _ ->
            glass.kick(150)
            fadeBackdrop(y)
        }
        appRow = findViewById(R.id.appRow)
        watchRow = findViewById(R.id.watchRow)
        shows = CardRow(watchRow, emptyList())
        home = findViewById(R.id.home)
        stack = findViewById(R.id.stack)
        home.rows = stack
        easeHeights(stack, findViewById(R.id.page))
        home.anchor = dp(STACK_ANCHOR)
        watchTitle = findViewById(R.id.watchTitle)
        titleAlpha = watchTitle.alpha
        watchScroll = findViewById(R.id.watchScroll)
        allApps = findViewById(R.id.allApps)
        allAppsGrid = findViewById(R.id.allAppsGrid)
        controlButton = findViewById(R.id.controlButton)
        // A new install starts with the light theme and Frosted glass.
        val info = packageManager.getPackageInfo(packageName, 0)
        if (info.firstInstallTime == info.lastUpdateTime && !prefs.contains("wp_light") && !prefs.contains("wp_dark"))
            prefs.edit().putString("theme", "light").putString("glass_style", GlassStyle.FROSTED.key).apply()
        dropRetiredWallpapers()
        if (!prefs.getBoolean("wp_shared", false)) {
            val wasDark = wantDark()
            val choice = prefs.getString(if (wasDark) "wp_dark" else "wp_light", null)
                ?: Bing.CHOICE
            val photo = prefs.getLong(if (wasDark) "wp_photo_dark" else "wp_photo_light", -1)
            val at = prefs.getLong(if (wasDark) "wp_photo_at_dark" else "wp_photo_at_light", System.currentTimeMillis())
            prefs.edit().putString("wp_light", choice).putString("wp_dark", choice)
                .putLong("wp_photo_light", photo).putLong("wp_photo_at_light", at)
                .putBoolean("wp_shared", true).apply()
        }
        applyTheme()
        setUpTitle() // after the theme: the pill is styled with the theme's card colours
        glassShown = glassLook() to null // the tiles are built for this look; only the blur is still to come
        loadWallpaper()
        // "Show row: On Down": the row slides in while one of its cards has focus, however focus got there.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            val out = ShowRows.slidesIn(rowShow(), onCard = now?.getTag(R.id.watchRow) is Prog, onTitle = now === watchTitle)
            if (out != rowOut) { rowOut = out; placeRow(animate = true) }
            labelRows()
        }
        watchScroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (top != oldTop || bottom != oldBottom) placeRow(animate = false) // the drop is measured from the layout
        }

        // The top bar's one icon, the control center's. Round, lit on focus.
        controlButton.apply {
            setColorFilter(fg)
            val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            // Lit, the icon sits on its ring, so it takes the theme colour; otherwise it's on the wallpaper (see fitInk).
            // Under the ring, the icon's shadow (see iconShadow); empty until fitInk.
            background = LayerDrawable(arrayOf(ColorDrawable(Color.TRANSPARENT), ring))
            setOnFocusChangeListener { v, focused ->
                if (focused) lastTop = v
                (background as LayerDrawable).getDrawable(0).alpha = if (focused) 0 else 255 // on its disc it needs none
                // With glass a lit icon sits on a glass disc: the frost, its light and the wallpaper's tint.
                val disc = glassActive()
                ring.setColor(if (!focused) 0 else if (disc) glassLook().tile(lit = true) else if (dark) DARK_CARD_LIT[0] else Color.WHITE)
                if (focused && disc) glass.add(v, v.width / 2f) else glass.remove(v)
                if (disc) glass.kick(260) // the disc grows with the icon
                setImageResource(if (focused) R.drawable.so_tuning_2_fill else R.drawable.so_tuning_2) // Bold when lit, as the settings rows
                setColorFilter(if (focused) fg else iconInk)
                animate().scaleX(if (focused) 1.15f else 1f).scaleY(if (focused) 1.15f else 1f)
                    .setDuration(160).setInterpolator(DECELERATE).start()
            }
            setOnClickListener { controls.toggle() }
        }
        isl.setUp()
        if (allAppsIntent(intent) || intent.getBooleanExtra(Remap.OPEN_RECENT_APPS, false) || fakeSetup(intent)) {
            // An explicit drawer request takes priority over setup and update cards.
        } else if (prefs.getBoolean("reopen_settings", false)) {
            prefs.edit().remove("reopen_settings").apply()
            ui.post { openLauncherSettings(R.string.theme) }
        } else if (!homeSetUp() && !prefs.getBoolean("setup_shown", false)) {
            // Fresh install: walk through making Home land on Plume, the one step that has to happen by hand.
            prefs.edit().putBoolean("setup_shown", true).apply()
            ui.post { startHomeSetup() }
        } else if (notesUnseen()) {
            ui.post { whatsNewCard() } // after an update; the self-updater reopens Plume, so it's seen right away
        }

        try {
            contentResolver.registerContentObserver(PHOTOS, true, photoObserver)
        } catch (e: Exception) {
        }

        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        // Application context: ConnectivityManager keeps its first instance (and that instance's context) in a
        // static callback handler forever, so an Activity context here leaks the whole first home screen.
        applicationContext.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(net)
        getSystemService(TvInputManager::class.java)?.registerCallback(inputCallback, ui)

        if (checkSelfPermission(TV_LISTINGS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(TV_LISTINGS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!ready) {
            if (getSystemService(UserManager::class.java).isUserUnlocked) rebuildWhenUnlocked()
            return
        }
        resumed = true
        HomeOverride.running?.endStockVisit() // back in Plume: the TV's own home is covered again
        isl.start()
        applyTopBar() // the override or the Home service may have changed while away
        // Pictures unused for two days leave the disk cache: at most every few hours, off the main thread.
        if (System.currentTimeMillis() - imagesPruned > IMAGE_PRUNE_MS) {
            imagesPruned = System.currentTimeMillis()
            io.execute { images.prune() }
        }
        CueOverlay.home(true)
        // Back from the TV's overlay screen without allowing it: the switch goes off, and says why. Some TVs (Hisense,
        // Android 12) list an app that was never asked as Allowed while Android still refuses it, so the toast says
        // how to get past that.
        val refused = overlayAsked && !overlayOn()
        overlayAsked = false
        if (isl.on("isl_overlay", false) && !overlayOn()) prefs.edit().putBoolean("isl_overlay", false).apply()
        if (refused) toast(getString(R.string.isl_overlay_denied), long = true)
        ui.postDelayed({ if (resumed && settingsScrim.visibility != View.VISIBLE) isl.askAccess() }, 1500)
        val recentAppsRequested = intent.getBooleanExtra(Remap.OPEN_RECENT_APPS, false)
        val allAppsRequested = allAppsIntent(intent) || recentAppsRequested
        val controlItem = intent.getStringExtra(Remap.OPEN_CONTROL_ITEM)
        val controlsRequested = controlItem != null
        front = java.lang.ref.WeakReference(this)
        overlay()?.close() // Plume in front: its own control center, not the one over apps
        if (shownWallpaper().startsWith("video:")) videoWallpaper.resume()
        returnTo = null // back by another way than Home: the next Home starts again at the first tile
        openedFrom?.get()?.let { tile -> ui.post { if (tile.isAttachedToWindow) settleRow(tile) } }
        openedFrom = null
        ensureHomeService()
        if (!recentAppsRequested) homeSetupResumed()
        // Back from a screen that settings opened: settings again, on the same row (and the Home switch as it is now).
        val back = if (allAppsRequested || controlsRequested) 0 else prefs.getInt("return_settings", 0)
        if (back != 0 && hidden) {
            prefs.edit().remove("return_settings").remove("return_dream").apply()
            if (settingsScrim.visibility == View.VISIBLE) renderSettings(back) else openLauncherSettings(back)
        }
        hidden = false
        if (wantDark() != dark) {
            recreate()
            return
        }
        // Only rebuild what changed, so focus stays where it was when returning from an app.
        if (appsDirty) refreshApps() else if (appRow.childCount == 0) renderApps()
        checkIconPack()
        refreshWatchNext()
        showWeather()
        ui.removeCallbacks(weatherTick)
        ui.post(weatherTick)
        ui.postDelayed(themeTick, 60_000L)
        ui.removeCallbacks(wallpaperTick)
        ui.post(wallpaperTick)
        updateCredit()
        // Gallery chosen but its paintings missing (updated from a version that bundled them): fetch them.
        if (galleryOn() && photoScreensaver() == null && !aerialScreensaverOn() && !paintingsReady(this)) downloadPaintings {}
        // A version before the fork kept the update it found and its downloaded file: gone, with nothing to install.
        prefs.edit().remove("upd_ver").remove("upd_time").remove("upd_told").apply()
        Bing.onChanged = bingChanged
        Bing.refresh(applicationContext, prefs)
        ui.post { updateBadge() } // after layout, so the icon has its size
        if (allAppsRequested) {
            if (intent.action == Intent.ACTION_ALL_APPS) intent.action = null
            intent.removeExtra(Remap.OPEN_ALL_APPS) // consume only after initialization and any theme recreation
            intent.removeExtra(Remap.OPEN_RECENT_APPS)
            prefs.edit().remove("return_settings").remove("return_dream").remove("reopen_settings").apply()
            if (editing) endEdit()
            controls.close()
            if (settingsScrim.visibility == View.VISIBLE) closeLauncherSettings()
            if (recentAppsRequested || allApps.visibility != View.VISIBLE || recentAppsOpen) openAllApps(recentAppsRequested)
        }
        // An item of the control center over an app that needs Plume (its settings, Sources, timers, the screensaver):
        // the control center here, and that item pressed in it.
        if (controlItem != null) {
            intent.removeExtra(Remap.OPEN_CONTROL_ITEM)
            prefs.edit().remove("return_settings").remove("return_dream").remove("reopen_settings").apply()
            if (editing) endEdit()
            if (settingsScrim.visibility == View.VISIBLE) closeLauncherSettings()
            if (allApps.visibility == View.VISIBLE) closeAllApps()
            // Timers' Other Length…, Live Now and Home Assistant's Choose Devices… are Plume's own pages, not items.
            when (controlItem) {
                "timer-custom" -> homeActions.customTimer()
                "games" -> homeActions.liveGames()
                "ha-devices" -> homeActions.homeDevices()
                else -> {
                    controls.show(controlItem)
                    controls.press(controlItem)
                }
            }
        }
    }

    private fun overlay() = HomeOverride.running?.controlOverlay

    /** Auto theme flips at sunrise and sunset (or 7:00 and 19:00) even while the home screen just sits there. */
    private val themeTick = object : Runnable {
        override fun run() {
            if (wantDark() != dark && !wallpaperPickerOpen()) recreate() else ui.postDelayed(this, 60_000L)
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (code != MEDIA_REQUEST) return refreshWatchNext()
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) afterPhotoAccess?.invoke()
        else toast(getString(R.string.photos_permission), long = true)
    }

    @Deprecated("Only used for the default-home role request")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == ROLE_REQUEST && settingsScrim.visibility == View.VISIBLE) renderSettings(R.string.default_launcher)
        if (code == ROLE_REQUEST && setupStep == 1) {
            setupStep = 0
            afterHomeRole()
        }
    }

    override fun onPause() {
        if (ready) {
            resumed = false
            isl.stop()
            CueOverlay.home(false)
            videoWallpaper.pause()
            findViewById<ImageView>(R.id.wallpaper).alpha = 1f
            ui.removeCallbacks(refreshIfDirty)
            ui.removeCallbacks(weatherTick)
            ui.removeCallbacks(themeTick)
            ui.removeCallbacks(wallpaperTick)
            if (editing) endEdit()
            front = null
            controls.close()
            if (movingRow != null) endRowMove(keep = true) // the row stays where it was moved to
        }
        super.onPause()
    }

    override fun onStop() {
        if (ready) {
            if (upload != null) closeLauncherSettings()
            hidden = true
            Remap.learn = null // never keep swallowing keys for a page that's no longer on screen
            if (homeTest != 0) leftDuringTest = true
        }
        super.onStop()
    }

    /**
     * Posters stay while Plume is only out of sight (Android says so each time another app comes up), so coming back
     * doesn't decode them all again; under real pressure half go, and all only when Plume is next in line to be closed.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_COMPLETE -> posters.evictAll()
            level >= TRIM_MEMORY_MODERATE || level == TRIM_MEMORY_RUNNING_CRITICAL -> posters.trimToSize(posters.maxSize() / 2)
        }
    }

    override fun onDestroy() {
        cueAdbDialog?.dismiss()
        cancelCueAdb()
        unregisterReceiver(unlockReceiver)
        if (ready) {
            videoWallpaper.clear()
            if (Bing.onChanged === bingChanged) Bing.onChanged = null
            unregisterReceiver(packageReceiver)
            applicationContext.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(net)
            getSystemService(TvInputManager::class.java)?.unregisterCallback(inputCallback)
            pageExit?.invoke()
            pageExit = null
            upload?.stop()
            try {
                contentResolver.unregisterContentObserver(photoObserver)
            } catch (e: Exception) {
            }
            ui.removeCallbacks(folderRetryTask)
            ui.removeCallbacksAndMessages(null) // the clocks and the posts still queued must not use the pools below
            io.shutdownNow()
            posterIo.shutdownNow()
        }
        super.onDestroy()
    }

    /**
     * Android drops our Home service from the enabled accessibility services whenever the app is
     * force-stopped, and then Home lands on Google TV. Put it back (needs the adb-granted permission),
     * unless the user turned it off.
     */
    private fun ensureHomeService() {
        if (homeServiceOn()) {
            prefs.edit().remove("home_off").apply() // what Android says wins
            // On in Settings, yet not started: a moment for it to connect, then see that it did (kickHome).
            if (HomeOverride.running == null) { ui.removeCallbacks(kickHome); ui.postDelayed(kickHome, 1500) }
            return
        }
        HomeAlarm.release(this) // the service died without telling us: its alarm setting must not stay
        if (prefs.getBoolean("home_off", false) || checkSelfPermission(WRITE_SECURE) != PackageManager.PERMISSION_GRANTED) return
        // Listed but off happens too (accessibility's own switch off after force-stops and updates): then only the
        // switch goes back on, and we aren't listed twice.
        if (!homeServiceListed()) {
            val me = ComponentName(this, HomeOverride::class.java).flattenToString()
            val on = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (on.isEmpty()) me else "$on:$me")
        }
        Settings.Secure.putInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        ui.removeCallbacks(kickHome)
        ui.postDelayed(kickHome, 1500)
    }

    /**
     * The Home service is on in Settings but Android never started it (seen on the test TV after force-stops and
     * updates: listed, switch on, nothing bound). Listing it afresh, out and back in, makes Android look again; writing
     * the same list again it ignores, and so it does two writes made together. Needs the adb permission, and leaves a
     * running service alone.
     */
    private val kickHome = Runnable {
        if (isDestroyed || HomeOverride.running != null || prefs.getBoolean("home_off", false) || !homeServiceListed() ||
            checkSelfPermission(WRITE_SECURE) != PackageManager.PERMISSION_GRANTED) return@Runnable
        val me = ComponentName(this, HomeOverride::class.java)
        val on = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val others = on.split(':').filter { it.isNotEmpty() && ComponentName.unflattenFromString(it) != me }.joinToString(":")
        Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others)
        // Back in after a pause: two writes in the same instant reach Android as one, the list it already had.
        ui.postDelayed({
            if (isDestroyed) return@postDelayed
            val now = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            if (now.split(':').any { ComponentName.unflattenFromString(it) == me }) return@postDelayed
            Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                if (now.isEmpty()) me.flattenToString() else "$now:${me.flattenToString()}")
        }, 600)
    }

    /**
     * On: listed among the enabled services and accessibility itself switched on. Listed alone isn't enough: with
     * accessibility's switch off (seen after force-stops and updates) Android lists us but never starts the service.
     */
    private fun homeServiceOn() = homeServiceListed() &&
        Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1

    /** Compared as components: Settings may store us in short form (dev.plume/.HomeOverride). */
    private fun homeServiceListed(): Boolean {
        val me = ComponentName(this, HomeOverride::class.java)
        return Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun toggleHomeButton() = if (homeServiceOn()) turnOffHomeButton() else turnOnHomeButton()

    /** Off hands Home back to the TV's own launcher, and Plume leaves it off until switched on again. */
    private fun turnOffHomeButton() {
        prefs.edit().putBoolean("home_off", true).apply()
        HomeOverride.running?.disableSelf()
        if (homeServiceListed() && checkSelfPermission(WRITE_SECURE) == PackageManager.PERMISSION_GRANTED) {
            val me = ComponentName(this, HomeOverride::class.java)
            val on = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                on.split(':').filter { ComponentName.unflattenFromString(it) != me }.joinToString(":"))
        }
        // disableSelf takes a moment: only send the user to Accessibility if the service is still on after it.
        ui.postDelayed({
            if (homeServiceOn()) {
                toast(getString(R.string.home_off_hint), long = true, system = true)
                returnTo(R.string.home_button)
                openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            } else if (settingsScrim.visibility == View.VISIBLE && lastSettings == R.string.section_remote_home) renderSettings(R.string.home_button)
        }, 800)
        renderSettings(R.string.home_button)
    }

    /** The Home key service is an accessibility service, which Android only lets the user switch on. */
    private fun turnOnHomeButton() {
        prefs.edit().remove("home_off").apply()
        ensureHomeService() // works where the adb permission was granted
        if (homeServiceOn()) {
            // A switch-off just before (disableSelf) can land after this write: check again, and write again if it did.
            ui.postDelayed({ ensureHomeService(); if (settingsScrim.visibility == View.VISIBLE && lastSettings == R.string.section_remote_home) renderSettings(R.string.home_button) }, 800)
            return renderSettings(R.string.home_button)
        }
        // The written path is the safety net: some Google TVs (a Xiaomi stick) answer the Accessibility link
        // with "You don't have an app that can do this", which we can't detect from here.
        toast(getString(R.string.home_on_hint), long = true, system = true)
        returnTo(R.string.home_button)
        openHomeServiceSettings()
    }

    /** False when no Settings screen opened at all. */
    private fun openHomeServiceSettings(): Boolean {
        val service = ComponentName(this, HomeOverride::class.java).flattenToString()
        val tries = listOf(
            // Straight to our own toggle (Android 12+, where the TV supports it), then the list, then Settings.
            Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME, service),
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in tries) {
            try {
                startActivity(intent) // not resolveActivity(): Android 11+ hides other apps from that
                return true
            } catch (e: Exception) {
            }
        }
        return false
    }

    /** Whether Android resolves the Home intent to Plume. Xiaomi can grant the Home role without routing Home to Plume. */
    private fun isDefaultHome(): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    }

    /**
     * Asks Android to make us the default home app (its own confirmation dialog). On Google TV the system
     * launcher still wins Home intents, which is why the Home button service exists; on other Android TVs
     * this alone is enough.
     */
    private fun makeDefaultHome() {
        returnTo(R.string.default_launcher)
        val roles = if (Build.VERSION.SDK_INT >= 29) getSystemService(RoleManager::class.java) else null
        if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
            @Suppress("DEPRECATION")
            startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), ROLE_REQUEST)
        } else {
            openSettings(Settings.ACTION_HOME_SETTINGS) // Android lets apps ask for Home, not give it back
        }
    }

    // ---------- Home setup ----------
    // Popups that try each way of making Home land on Plume, stopping at the first that works: the default-home
    // role (skipped on Google TV and Fire TV, which ignore it), then the Home button service, then on Android 13+
    // App info's "Allow restricted settings" for sideloaded apps, then adb help for TVs that still grey it out.
    // Each way is checked by asking for a Home press: one that reaches us arrives as a Home intent; one that
    // doesn't sends us to the background.

    internal var setupDialog: Dialog? = null
    private var setupStep = 0 // 1 role dialog open, 2 Accessibility settings open, 3 App info open
    private var homeTest = 0 // the way being checked (1 role, 2 service) while waiting for a Home press
    private var leftDuringTest = false
    private var previewAt = -1 // debug builds: which popup the preview is on, -1 when not previewing
    private var restrictedTried = false // App info's "Allow restricted settings" already offered this round

    /** Google TV takes the home role but its own launcher still gets Home, so only the service works there. */
    private fun googleTv() = fakeDevice?.let { it == "google" } ?: try {
        val app = packageManager.getApplicationInfo(HomeWatch.GOOGLE_TV, 0)
        val setting = packageManager.getApplicationEnabledSetting(HomeWatch.GOOGLE_TV)
        isGoogleTvLauncher(app.enabled, setting)
    } catch (e: Exception) {
        false
    }

    private fun fireTv() = fakeDevice?.let { it == "fire" } ?: HomeOverride.fireTv(this)
    private fun sdk() = if (fakeSdk > 0) fakeSdk else Build.VERSION.SDK_INT

    /**
     * Debug builds: act as another TV and start setup as on a first launch, to walk each device's popups here.
     * adb shell am start -n dev.plume/.MainActivity --es fake_device fire|google|stock|real --ei fake_sdk 33
     * Only the setup's choices change; the TV's own screens and Home key stay what they are.
     */
    private fun fakeSetup(intent: Intent?): Boolean {
        val device = intent?.getStringExtra("fake_device") ?: return false
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return false
        fakeDevice = device.takeIf { it != "real" }
        fakeSdk = intent.getIntExtra("fake_sdk", 0)
        ui.post { startHomeSetup() }
        return true
    }

    /** Home opens Plume one way or the other: the service anywhere, the role only where the TV honours it. */
    internal fun homeSetUp() = homeServiceOn() || (isDefaultHome() && !googleTv() && !fireTv())

    private fun startHomeSetup() {
        restrictedTried = false
        // Fire OS takes the role request and ignores it; Google TV grants it and still opens its own launcher.
        if (fireTv() || googleTv()) return tryHomeService()
        val roles = if (Build.VERSION.SDK_INT >= 29) getSystemService(RoleManager::class.java) else null
        if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) rolePopup()
        else afterHomeRole()
    }

    private fun afterHomeRole() = if (isDefaultHome() || homeServiceOn()) testPopup(1) else tryHomeService()

    /** Service still off after Accessibility: on Android 13+ a sideloaded app's toggle is greyed until App info allows it. */
    private fun serviceStillOff() = if (sdk() >= 33 && !restrictedTried) restrictedPopup() else adbPopup()

    private fun tryHomeService() {
        prefs.edit().remove("home_off").apply()
        ensureHomeService() // works where the adb permission was granted
        if (homeServiceOn()) testPopup(2) else servicePopup()
    }

    /** Back from the role dialog, Accessibility settings, or another home screen after a Home press. */
    private fun homeSetupResumed() {
        if (setupStep == 2) {
            setupStep = 0
            if (homeServiceOn()) testPopup(2) else serviceStillOff()
        } else if (setupStep == 3) {
            setupStep = 0
            servicePopup()
        } else if (homeTest != 0 && leftDuringTest) {
            val failed = homeTest
            homeTest = 0
            if (failed == 1) tryHomeService() else adbPopup()
        }
    }

    private fun rolePopup() = homePopup(1, getString(R.string.setup_role_title), getString(R.string.setup_role_body), null,
        getString(R.string.setup_continue) to {
            setupStep = 1
            @Suppress("DEPRECATION")
            startActivityForResult(getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_HOME), ROLE_REQUEST)
        },
        getString(R.string.setup_not_now) to { setupDialog?.dismiss() })

    private fun testPopup(way: Int) {
        if (previewAt < 0) {
            homeTest = way
            leftDuringTest = false
        }
        homePopup(way, getString(R.string.setup_test_title), getString(R.string.setup_test_body), null,
            getString(R.string.setup_skip_check) to { homeTest = 0; if (way == 1) tryHomeService() else adbPopup() })
    }

    private fun servicePopup() = homePopup(2, getString(R.string.setup_service_title), getString(R.string.setup_service_body), null,
        getString(R.string.setup_open_accessibility) to {
            setupStep = 2
            if (!openHomeServiceSettings()) {
                setupStep = 0
                adbPopup()
            }
        },
        getString(R.string.setup_not_now) to { setupDialog?.dismiss() })

    /** Android 13+ "restricted settings": App info has "Allow restricted settings", as a row or under ⋮, on TVs that show it. */
    private fun restrictedPopup() {
        if (previewAt < 0) restrictedTried = true
        homePopup(2, getString(R.string.setup_restricted_title), getString(R.string.setup_restricted_body), null,
            getString(R.string.setup_open_app_info) to {
                setupStep = 3
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                } catch (e: Exception) {
                    setupStep = 0
                    adbPopup()
                }
            },
            getString(R.string.setup_no_menu) to { adbPopup() })
    }

    /** The one-time grant lets Plume switch the service on itself, past the greyed-out toggle. */
    private fun adbPopup() {
        val mono = Typeface.MONOSPACE
        val code = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (dark) DARK_BG else 0xFFE9EBEF.toInt())
            }
            listOfNotNull(lanAddress()?.let { "adb connect $it:5555" }, "adb shell pm grant $packageName $WRITE_SECURE").forEach {
                addView(label(it, 12f).apply { typeface = mono; maxLines = 2; ellipsize = null; setPadding(0, dp(2), 0, dp(2)) })
            }
        }
        val qr = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(context).apply { setImageBitmap(qrBitmap(HELP_URL, dp(108))) }, LinearLayout.LayoutParams(dp(108), dp(108)))
            addView(label(getString(R.string.setup_scan_help), 11f).apply { alpha = 0.6f; setPadding(0, dp(6), 0, 0) })
        }
        val extra = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
            addView(code, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(qr, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(20) })
        }
        homePopup(3, getString(R.string.setup_adb_title), getString(R.string.setup_adb_body), extra,
            getString(R.string.setup_try_again) to { tryHomeService() },
            getString(R.string.setup_close) to { setupDialog?.dismiss() })
    }

    /**
     * Once after an update: the first six CHANGELOG.md entries of this version, so put the best ones first.
     * The card shows each entry's bold headline and the sentence after it; See all changes shows the rest.
     * Closing it counts as reading the notes, which clears the dot on the Plume settings icon.
     */
    private fun whatsNewCard() {
        prefs.edit().putString("seen_notes", myVersion()).apply()
        updateBadge()
        val notes = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            getString(R.string.whats_new).split('\n').filter { !it.startsWith("#") }.take(6).forEach {
                val head = it.indexOf("**", 2)
                val cut = if (head < 0) -1 else it.indexOf(". ", head + 2)
                addView(label("", 15f).apply {
                    text = noteText(if (cut < 0) it else it.substring(0, cut + 1))
                    maxLines = Int.MAX_VALUE
                    ellipsize = null
                    setLineSpacing(0f, 1.15f)
                    setPadding(0, dp(12), 0, 0)
                })
            }
        }
        homePopup(0, getString(R.string.whats_new_card_title, myVersion()), null, notes,
            getString(R.string.done) to { setupDialog?.dismiss() },
            getString(R.string.see_all_changes) to {
                setupDialog?.dismiss()
                openLauncherSettings(R.string.updates)
                showUpdates()
            }, frosted = true)
    }

    private fun donePopup(): Unit {
        prefs.edit().putBoolean("setup_shown", true).apply()
        homePopup(0, getString(R.string.setup_done_title),
            getString(if (homeServiceOn() && !fireTv()) R.string.setup_done_body_service else R.string.setup_done_body), null,
            getString(R.string.setup_done) to { setupDialog?.dismiss() })
    }

    /**
     * A card in the middle of the screen over the dimmed home screen, in the hold menus' colours.
     * [frosted] makes it Frosted glass whatever the Glass setting is, when there is a picture to blur.
     */
    internal fun homePopup(step: Int, title: String, body: String?, extra: View?, vararg buttons: Pair<String, () -> Unit>, frosted: Boolean = false) {
        setupDialog?.let { setupDialog = null; it.dismiss() } // replaced, not closed: the dismiss listener leaves the flow alone
        val frost = frosted && Backdrop.of(currentWallpaper()) != Backdrop.PLAIN
        val card: LinearLayout = if (frost || glassActive()) glassSurface(dp(20).toFloat()).also { box ->
            if (frost) {
                // Its own blur, not the setting's: applyGlass sets it, also when the wallpaper loads after the card opens.
                glassSurfaces.removeAll { it.get() === box.glass }
                frostedCard = java.lang.ref.WeakReference(box.glass)
                box.glass.setBlur(frostedBlur())
            }
        } else LinearLayout(this).apply {
            background = if (dark) rimCard(dp(16), false, solid = true) else GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xFFF7F8FA.toInt())
            }
        }
        card.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(24), dp(28), dp(20))
            // Google TV and Fire TV skip the role step, so their count starts at the service.
            val skip = if (fireTv() || googleTv()) 1 else 0
            if (step > 0) addView(label(getString(R.string.setup_step, step - skip, 3 - skip), 12f).apply { secondary(0.6f) })
            addView(label(title, 22f).apply { setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(4), 0, 0) })
            body?.let { addView(label(it, 14f).apply { maxLines = 6; secondary(0.8f); setLineSpacing(0f, 1.15f); setPadding(0, dp(10), 0, 0) }) }
            extra?.let { addView(it) }
            buttons.forEachIndexed { i, (name, action) ->
                addView(settingsRow(name, "") { if (previewAt >= 0) previewHomeSetup(previewAt + 1) else action() },
                    LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = if (i == 0) dp(20) else dp(4) })
            }
        }
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.setOnKeyListener { _, code, event ->
            if (event.action == KeyEvent.ACTION_DOWN) systemHomePress.interruptedBy(code)
            false
        }
        dialog.window?.run {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(dp(if (extra != null) 600 else 480), ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount((if (frost) GlassStyle.FROSTED else glassLook().active)?.dim ?: 0.6f) // glass shows what is behind, so it needs less dimming
        }
        dialog.setOnDismissListener {
            if (cueAdbDialog === dialog) cancelCueAdb()
            if (setupDialog !== dialog) return@setOnDismissListener
            setupDialog = null // closed with Back or a button: setup stops here, and Settings can start it again
            setupStep = 0
            homeTest = 0
            previewAt = -1
        }
        setupDialog = dialog
        dialog.show()
        card.getChildAt(card.childCount - buttons.size).requestFocus()
    }

    /** Debug builds: every popup in turn, with buttons that only move on, to check the look on a TV. */
    private fun previewHomeSetup(at: Int = 0) {
        previewAt = at
        when (at) {
            0 -> rolePopup()
            1 -> testPopup(1)
            2 -> servicePopup()
            3 -> restrictedPopup()
            4 -> adbPopup()
            5 -> donePopup()
            else -> setupDialog?.dismiss()
        }
    }

    private fun allAppsIntent(i: Intent?) =
        i?.action == Intent.ACTION_ALL_APPS || i?.getBooleanExtra(Remap.OPEN_ALL_APPS, false) == true

    /** Home pressed while already home: close whatever is open and go back to the start of the apps row. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent) // keep requests received before unlock or a theme recreation
        if (!ready) return
        // Home pressed in Android's settings means home, not settings; the screensaver's end comes in as Home too.
        if (intent.hasCategory(Intent.CATEGORY_HOME) && !prefs.getBoolean("return_dream", false)) prefs.edit().remove("return_settings").apply()
        if (allAppsIntent(intent) || intent.getBooleanExtra(Remap.OPEN_RECENT_APPS, false) ||
            intent.hasExtra(Remap.OPEN_CONTROL_ITEM)) return // onResume handles new and existing activities
        if (fakeSetup(intent)) return
        if (homeTest != 0 && intent.hasCategory(Intent.CATEGORY_HOME)) { // the Home press reached us: setup works
            homeTest = 0
            return donePopup()
        }
        // Plume as Android TV's home app, without the Home service: the system sends each Home press here as an intent.
        // The service counts presses itself and sends Recent apps as an extra (handled above), so skip it when it is on.
        if (intent.hasCategory(Intent.CATEGORY_HOME) && !prefs.getBoolean("return_dream", false) && HomeOverride.running == null &&
            systemHomePress.released(SystemClock.uptimeMillis())) return openAllApps(recent = true)
        val back = returnTo // set when Plume started the app that Home leaves
        returnTo = null
        if (editing) endEdit()
        controls.close()
        if (settingsScrim.visibility == View.VISIBLE) closeLauncherSettings()
        if (allApps.visibility == View.VISIBLE) closeAllApps()
        // Home from an app goes back to the tile or card it was started from, wherever focus is now. If Plume did not start the app,
        // or the tile or card is gone, Home starts again at the first tile.
        if (back?.let { homeViewFor(it) }?.requestFocus() == true) return
        watchScroll.scrollTo(0, 0)
        appRow.getChildAt(0)?.requestFocus()
    }

    @Deprecated("Home screen: Back only closes overlays")
    override fun onBackPressed() {
        if (!ready) return
        when {
            isl.back() -> {}
            photoPreview != null -> finishPhotoPreview(false)
            settingsScrim.visibility == View.VISIBLE -> pageBack?.invoke() ?: closeLauncherSettings()
            allApps.visibility == View.VISIBLE && recentAppsOpen && animationsOn() && ValueAnimator.areAnimatorsEnabled() ->
                recentWindows.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(150).setInterpolator(EASE)
                    .withEndAction { recentWindows.alpha = 1f; recentWindows.scaleX = 1f; recentWindows.scaleY = 1f; if (recentAppsOpen) closeAllApps() }.start()
            allApps.visibility == View.VISIBLE -> {
                val choice = choosing
                closeAllApps()
                choice?.let { it.done(); openLauncherSettings(it.setting) } // a choice is made from settings: back there
            }
        }
    }

    // ---------- theme ----------

    private fun wantDark() = prefersDark(prefs)

    /** The clock's digits only: the date keeps the system font, which has every language's month names. */
    private fun clockFace(): Typeface = when (prefs.getString("clock_style", "light")) {
        "bold" -> Typeface.create("sans-serif", Typeface.BOLD) // strong on busy wallpapers
        "serif" -> resources.getFont(R.font.clock_serif) // Fraunces, OFL
        else -> Typeface.create("sans-serif-light", Typeface.NORMAL)
    }

    private fun clockSize() = CLOCK_SIZES.keys.first { it.toString() == prefs.getString("clock_size", "48") }

    private fun clockPattern(format: ClockFormat) = prefs.getString(format.key, null)?.takeIf(format::accepts)

    private fun applyClockFormats() {
        val time = clockPattern(ClockFormat.TIME)
        findViewById<TextClock>(R.id.clock).apply {
            format12Hour = time ?: "h:mm"
            format24Hour = time ?: "HH:mm"
        }
        val date = clockPattern(ClockFormat.DATE) ?: "EEE d MMM"
        findViewById<TextClock>(R.id.date).apply {
            format12Hour = date
            format24Hour = date
        }
    }

    private fun applyTheme() {
        dark = wantDark()
        fg = if (dark) DARK_TEXT else 0xFF111214.toInt()
        // Without glass the cards are nearly solid, so Off looks clearly different from glass: dark ones are rimCard()s
        // at 90%, light ones grey at 94%, and focus lifts them to 95% and 100%.
        // Over a blur the light tiles need less colour of their own (43% at rest, 75% selected).
        val look = glassLook()
        val glassy = look.active
        // Glass tints with the wallpaper's own colour, and focus brightens a tile without filling it white.
        cardRest = if (dark) DARK_CARD else if (glassy != null) IntArray(2) { look.tile(lit = false) } else intArrayOf(0xF0E2E5E9.toInt(), 0xF0D8DCE1.toInt())
        cardLit = if (dark) DARK_CARD_LIT else if (glassy != null) IntArray(2) { look.tile(lit = true) } else intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())
        ground =if (dark) DARK_BG else 0xFFF3F5F7.toInt()
        findViewById<View>(R.id.root).setBackgroundColor(ground)
        // With glass, the wallpaper and the frost behind the grid are the point of All apps: let them show.
        allApps.setBackgroundColor(if (recentAppsOpen || glassy != null) Color.TRANSPARENT else ground)
        findViewById<TextView>(R.id.clock).typeface = clockFace()
        findViewById<TextView>(R.id.clock).textSize = clockSize().toFloat()
        applyClockFormats()
        for (id in intArrayOf(R.id.clock, R.id.date, R.id.appsTitle, R.id.watchTitle, R.id.allAppsTitle, R.id.rowLabel, R.id.weather, R.id.featured)) {
            findViewById<TextView>(id).setTextColor(fg)
        }
        iconInk = fg
        for (v in topIcons()) v.setColorFilter(if (v.isFocused) fg else iconInk)
        watchInk = fg
        appsInk = fg
    }

    // ---------- text over the wallpaper ----------
    // The wallpaper can be any photo, so the theme's text colour can vanish into it. A tiny copy of the wallpaper is
    // kept, and the clock block and the Continue watching text each take white or near-black, whichever stands out
    // more from the pixels right behind them. Plain wallpapers keep the theme's colour.

    private var wpThumb: Bitmap? = null
    private var wpFrames: List<Bitmap> = emptyList() // what the text is measured on: the still's thumb, or a video's frames
    private var watchInk = Color.BLACK
    private var stackInk = Color.WHITE // Per channel rows under the shows row (see fitInk)
    internal var iconInk = Color.BLACK // the top bar's colour on the wallpaper (see fitInk)
    private var appsInk = Color.BLACK

    private fun topIcons() = listOf(controlButton)

    private fun fitInk() {
        val top = listOf(R.id.clock, R.id.date, R.id.weather, R.id.featured).map { findViewById<TextView>(it) }
        val topInk = inkBehind(top)
        for (v in top) ink(v, topInk, fade = true)
        val icons = topIcons()
        iconInk = inkBehind(icons)
        for (v in icons) {
            if (!v.isFocused) v.setColorFilter(iconInk)
            iconShadow(v)
        }
        val names = findViewById<LinearLayout>(R.id.nameRow).let { row -> (0 until row.childCount).map { row.getChildAt(it) as TextView } }
        val apps = listOf(findViewById<TextView>(R.id.appsTitle)) + names
        // Measured over the whole row, so the On focus name keeps one colour as it moves from tile to tile.
        appsInk = inkBehind(apps + findViewById<View>(R.id.appScroll))
        for (v in apps) ink(v, appsInk, fade = true)
        ink(findViewById(R.id.rowLabel), appsInk, fade = true)
        watchInk = inkBehind(listOf(watchTitle) + cardTexts(shows))
        inkCards(watchTitle, shows, watchInk)
        // Per channel rows scroll over the whole picture, so their colour is judged against all of it.
        if (stackRows.isNotEmpty()) stackInk = inkBehind(listOf(findViewById(R.id.wallpaper)))
        for (r in stackRows) inkCards(r.title!!, r, stackInk)
    }

    private fun cardTexts(r: CardRow) = r.columns().flatMap { col -> (0 until col.childCount).mapNotNull { col.getChildAt(it) as? TextView } }

    /** A row's title and card text take [colour]; the progress bars and source marks go with the text. */
    private fun inkCards(title: TextView, r: CardRow, colour: Int) {
        for (v in listOf(title) + cardTexts(r)) ink(v, colour, fade = true)
        for (col in r.columns()) for (i in 0 until col.childCount) when (val v = col.getChildAt(i)) {
            is ProgressBar -> v.progressDrawable = progressBarDrawable(colour)
            is TextView -> if (v.tag == INK_MARK) v.compoundDrawablesRelative[0]?.setTint(colour)
        }
    }

    /**
     * A tight contrast shadow under a top icon so it stays readable on busy photos.
     * Drawn once into a small bitmap in the icon's background, under its focus ring; none on a plain wallpaper.
     */
    private fun iconShadow(v: ImageView) {
        val layers = v.background as? LayerDrawable ?: return
        val icon = v.drawable?.constantState?.newDrawable(resources)?.mutate()
        val box = v.layoutParams.width - v.paddingLeft - v.paddingRight
        if (wpThumb == null || icon == null || box <= 0) return layers.setDrawable(0, ColorDrawable(Color.TRANSPARENT))
        val blur = dp(1).coerceAtLeast(1)
        val mask = Bitmap.createBitmap(box + blur * 2, box + blur * 2, Bitmap.Config.ARGB_8888)
        icon.setBounds(blur, blur, blur + box, blur + box)
        icon.draw(Canvas(mask))
        val shape = mask.extractAlpha()
        mask.eraseColor(Color.TRANSPARENT)
        Canvas(mask).drawBitmap(shape, 0f, dp(1).toFloat(), Paint().apply {
            color = if (iconInk == Color.WHITE) 0x2E000000 else 0x2EFFFFFF
            maskFilter = BlurMaskFilter(blur.toFloat(), BlurMaskFilter.Blur.NORMAL)
        })
        shape.recycle()
        layers.setDrawable(0, BitmapDrawable(resources, mask).apply { alpha = if (v.isFocused) 0 else 255 })
        val inset = v.paddingLeft - blur
        layers.setLayerInset(0, inset, inset, inset, inset)
    }

    /**
     * White or near-black for text over [views], readable on every frame of the wallpaper (one for a photo, a video's
     * samples, see [inkFor]); the theme colour without a picture.
     */
    private fun inkBehind(views: List<View>): Int {
        val t = wpFrames.firstOrNull() ?: return fg
        val wall = findViewById<View>(R.id.wallpaper)
        val at = IntArray(2)
        wall.getLocationInWindow(at)
        val (wx, wy) = at[0] to at[1]
        val r = Rect()
        for (v in views) if (v.isShown && v.width > 0) {
            v.getLocationInWindow(at)
            r.union(at[0] - wx, at[1] - wy, at[0] - wx + v.width, at[1] - wy + v.height)
        }
        if (r.isEmpty || wall.width == 0) return fg
        // The wallpaper is centre-cropped: scaled to cover the screen, centred.
        val s = maxOf(wall.width.toFloat() / t.width, wall.height.toFloat() / t.height)
        val dx = (wall.width - t.width * s) / 2
        val dy = (wall.height - t.height * s) / 2
        fun tx(x: Int) = ((x - dx) / s).toInt().coerceIn(0, t.width - 1)
        fun ty(y: Int) = ((y - dy) / s).toInt().coerceIn(0, t.height - 1)
        // Every frame has the thumb's size, so one mapping serves all of them.
        return inkFor(wpFrames.map { f ->
            val px = ArrayList<Float>()
            for (y in ty(r.top)..ty(r.bottom)) for (x in tx(r.left)..tx(r.right)) px += Color.luminance(f.getPixel(x, y))
            px.toFloatArray()
        })
    }

    /**
     * Text colour plus a shadow in the opposite colour. Plume never darkens the picture, so on a busy one this shadow
     * is what keeps the text readable: wider and stronger than a plain drop shadow.
     */
    /** Text colour, and the same for an icon beside the text (the weather's). */
    private fun TextView.tint(color: Int) {
        setTextColor(color)
        compoundDrawableTintList = ColorStateList.valueOf(color)
    }

    internal fun ink(v: TextView, color: Int, fade: Boolean = false) {
        if (wpThumb == null) v.setShadowLayer(0f, 0f, 0f, 0)
        // Tight and light: a wide one is cut off at the view's edges and shows as a dark box behind the text.
        else v.setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), if (color == Color.WHITE) 0x73000000 else 0x66FFFFFF)
        if (!fade || v.currentTextColor == color) return v.tint(color)
        ValueAnimator.ofArgb(v.currentTextColor, color).apply {
            duration = 800 // with the wallpaper's crossfade
            addUpdateListener { v.tint(it.animatedValue as Int) }
            start()
        }
    }

    // ---------- wallpapers ----------
    // Shown as they are: Plume never paints over the picture, the text and the glass adapt to it instead.
    // Your own go in Android/data/dev.plume/files/wallpapers/ (adb push, no permission needed). A folder on the TV
    // (MediaStore, so USB drives too) shows its photos in shuffled turns, one decoded at a time.
    // Decoded off the UI thread. Full colour, not RGB_565:
    // 565 rounds a smooth sky's 1-2 level JPEG ripples into visible grey and green blocks.

    private fun wallpaperDir() = getExternalFilesDir("wallpapers")

    /** A plain choice first (just the theme's base colour, no image), then pictures. */
    private fun wallpaperChoices(forDark: Boolean): List<Pair<String, String>> =
        listOf(plainWallpaper(forDark).let { wallpaperName(it) to it }) +
            (wallpaperName(Bing.CHOICE) to Bing.CHOICE) +
            (wallpaperDir()?.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
                ?.sortedBy { it.name }?.map { it.nameWithoutExtension to "file:${it.name}" } ?: emptyList()) +
            listOfNotNull(currentWallpaper(forDark).takeIf { it.startsWith("folder:") }?.let { wallpaperName(it) to it })

    // Light gets a soft white (the light ground colour), not #FFFFFF: pure white glares on a TV.
    private fun plainWallpaper(forDark: Boolean) = if (forDark) "plain:Pure black" else "plain:Soft white"

    private fun currentWallpaper(forDark: Boolean = dark) =
        prefs.getString(if (forDark) "wp_dark" else "wp_light", null)?.takeUnless(::retiredWallpaper) ?: Bing.CHOICE

    /** The built-in pack ("pack:", "res:"), the shows wallpaper and folder slideshows are gone: those choices fall back to Bing. */
    private fun retiredWallpaper(choice: String) = choice == "shows" || choice.startsWith("pack:") || choice.startsWith("res:") || choice.startsWith("folder:")

    /** Once: the retired wallpapers' files and what Plume remembered about them go. */
    private fun dropRetiredWallpapers() {
        if (prefs.getBoolean("wp_retired", false)) return
        for (name in listOf("shows-hd.jpg", "shows.jpg", "shows.part")) File(filesDir, name).delete()
        File(filesDir, "wallpaper-pack").deleteRecursively()
        File(noBackupFilesDir, "tmdb-key").delete()
        prefs.edit().apply {
            for (key in listOf("wp_show_key", "wp_show_at", "wp_show_title", "wp_flip")) remove(key)
            for (key in listOf("wp_light", "wp_dark")) if (prefs.getString(key, null)?.let(::retiredWallpaper) == true) remove(key)
        }.putBoolean("wp_retired", true).apply()
    }

    /**
     * Glass: the tiles are see-through over a blur of the wallpaper (a setting, on by default since 1.6).
     * The stored style is Frosted or off; the old on/off switch is read until a style is picked.
     */
    private fun glassStyle() = GlassStyle.of(prefs.getString("glass_style", null), prefs.getBoolean("glass", true))

    /**
     * The style, the theme and what is behind the home screen: all that glass depends on. A video is never captured
     * to blur (that fails on TVs that play video on a hardware overlay, and redrawing costs frames): it gets a tint.
     */
    private fun glassLook() = GlassLook(glassStyle(), dark, Backdrop.of(currentWallpaper()), prefs.getInt("glass_hue", GLASS_GREY),
        coloured = prefs.getString("theme", null) == "wallpaper")

    /** Glass needs something behind it: with a plain background the tiles stay as they are. */
    internal fun glassActive() = glassLook().active != null

    /** The name of the current style, for the settings row. */
    private fun glassName() = if (glassStyle() == null) R.string.off else R.string.glass_frosted

    /** The glass surfaces that are on screen, so that a wallpaper change (or a blur that arrives late) reaches them. */
    private val glassSurfaces = ArrayList<java.lang.ref.WeakReference<GlassDrawable>>()

    /** A glass surface in this theme: the blurred wallpaper under it, a tint, a hairline rim and a little light on top. */
    private fun glassSurface(round: Float, flatRight: Boolean = false): GlassBox = GlassBox(this).also { styleGlass(it.glass, round, flatRight) }

    private fun styleGlass(g: GlassDrawable, round: Float, flatRight: Boolean = false) {
        g.round = round
        g.flatRight = flatRight
        g.ref = findViewById(R.id.root) // the wallpaper the blur shows, also for a menu in its own window
        g.wash = glassLook().wash()
        g.highlight = if (dark) 0x26FFFFFF else 0x66FFFFFF
        g.setBlur(surfaceBlur)
        glassSurfaces.removeAll { it.get() == null }
        if (glassSurfaces.none { it.get() === g }) glassSurfaces.add(java.lang.ref.WeakReference(g)) // the panel is styled again and again
    }

    /** The shown picture (a video's first frame) as [glassScreen] pixels, not blurred; null for a plain background. */
    private var glassPixels: IntArray? = null

    /**
     * The blurred, dimmed wallpaper behind the stacked rows, made from [px] (the [glassPixels] of the picture on screen):
     * blurred hard, as only its colours should show, and scaled up smooth. None for a plain background.
     */
    private fun showBackdrop(px: IntArray?) {
        if (px == null) { backdropPicture = null; return backdrop.clear() }
        io.execute {
            // Mutable, to dim it once here, into the picture: nothing is done to it on any frame after.
            val blurred = Bitmap.createBitmap(GLASS_W, GLASS_H, Bitmap.Config.ARGB_8888)
                .apply { setPixels(boxBlur(px, GLASS_W, GLASS_H, BACKDROP_BLUR, passes = 3), 0, GLASS_W, 0, 0, GLASS_W, GLASS_H) }
            Canvas(blurred).drawColor(BACKDROP_DIM)
            ui.post {
                if (isDestroyed || glassPixels !== px) return@post // a newer picture is on its way
                backdropPicture = blurred
                if (backdropOn) backdrop.show(blurred) {} // over the rows now: the new picture at once
            }
        }
    }

    private var backdropOn = false
    private var backdropFade: ValueAnimator? = null

    /**
     * Into the stacked rows (the page scrolled past a quarter of the first screen) the backdrop fades in over the sharp
     * wallpaper; back on the first screen it fades out. The backdrop is a surface the display composes: painted in the
     * window, a whole-screen picture on every frame tripled a scroll's frame time on the test TV, whose wallpaper is a
     * surface too and so had cost the window nothing.
     */
    private fun fadeBackdrop(scrollY: Int) {
        val on = scrollY > home.height / 4
        if (on == backdropOn) return
        backdropOn = on
        val picture = backdropPicture ?: return // a plain background: nothing to blur
        val sharp = findViewById<ImageView>(R.id.wallpaper)
        backdropFade?.cancel()
        // The surface is there only while some of it shows: off, it costs the display nothing either.
        if (on && findViewById<View>(R.id.backdrop).visibility != View.VISIBLE) { backdrop.fade(0); backdrop.show(picture) {} }
        // The backdrop fades in its own surface, the sharp picture (when it is the window's, not a surface) out by its
        // own alpha: the window paints nothing more on any frame than it did before.
        backdropFade = ValueAnimator.ofInt(backdrop.opacity, if (on) 255 else 0).apply {
            duration = BACKDROP_FADE_MS
            interpolator = STANDARD
            addUpdateListener {
                val a = it.animatedValue as Int
                backdrop.fade(a)
                sharp.imageAlpha = 255 - a
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (backdropFade === animation && !on) backdrop.clear()
                }
            })
            start()
        }
    }

    /** The blurred, dimmed picture for the backdrop, kept while the surface is away. */
    private var backdropPicture: Bitmap? = null

    /** A card that is Frosted whatever the Glass setting is (see [homePopup]). */
    private var frostedCard: java.lang.ref.WeakReference<GlassDrawable>? = null

    private fun frostedBlur(): Bitmap? = if (glassLook().active == GlassStyle.FROSTED) surfaceBlur
        else glassPixels?.let { Bitmap.createBitmap(glassBlur(it, GlassStyle.FROSTED.radius, dark), GLASS_W, GLASS_H, Bitmap.Config.ARGB_8888) }

    /**
     * The blur for menus, dialogs and the panel: softer than tiles so text stays readable.
     */
    private var surfaceBlur: Bitmap? = null

    /** The look and the pixels that glass was last drawn for. */
    private var glassShown: Pair<GlassLook, IntArray?>? = null

    /**
     * Brings everything glass paints in line with [glassLook] and [glassPixels]. Call it whenever the style, the theme
     * or the shown wallpaper changes; it does nothing when neither did.
     */
    private fun applyGlass() {
        val look = glassLook()
        val px = glassPixels
        val was = glassShown
        // The layer's own values first: cheap, and a new screen (a theme change) has none yet even when the look
        // matches what its tiles were built for.
        glass.grain = look.active?.grain == true
        glass.edge = look.active?.edge ?: 0
        glass.shade = look.active?.shade ?: 0
        if (was != null && was.first == look && was.second === px) return
        glassShown = look to px
        val shown = px?.takeIf { look.active != null }
        glass.setBlur(shown?.let { glassBlur(it, look.active!!.radius, look.dark) })
        surfaceBlur = glass.blur
        glassSurfaces.forEach { it.get()?.setBlur(surfaceBlur) } // menus and cards that are open, and the panel
        frostedCard?.get()?.setBlur(frostedBlur())
        if (was?.first != look) { // the card tints and which tiles get frost follow the look
            applyTheme()
            baked.clear()
            glass.clearTiles()
            renderApps()
            redrawCards()
            isl.style()
        }
        showPanelGlass()
    }

    private var noteView: View? = null
    private var noteHide: Runnable? = null

    /**
     * A short message at the bottom of the screen. With Glass it is a frosted pill, which fades in and out;
     * otherwise it is the system's toast. A message shown just before another screen opens keeps the system's toast
     * ([system]): the pill would stay behind that screen and nobody would see it.
     */
    internal fun toast(text: CharSequence, long: Boolean = false, system: Boolean = false) {
        if (system || !glassActive()) return Toast.makeText(this, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        val root = findViewById<FrameLayout>(R.id.root)
        noteHide?.let { ui.removeCallbacks(it) }
        noteView?.let { root.removeView(it) }
        val pill = glassSurface(dp(24).toFloat()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(26), dp(13), dp(26), dp(13))
            alpha = 0f
            translationY = dp(14).toFloat()
            addView(label(text.toString(), 15f).apply {
                maxLines = 3
                ellipsize = null
                maxWidth = dp(640)
            })
        }
        root.addView(pill, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(34) })
        noteView = pill
        pill.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(DECELERATE).start()
        noteHide = Runnable {
            pill.animate().alpha(0f).translationY(dp(8).toFloat()).setDuration(220).withEndAction { root.removeView(pill) }.start()
        }.also { ui.postDelayed(it, if (long) 3500L else 2000L) }
    }

    /** Supporting text in dark mode: dim grey on black, lighter on glass, where it sits over a photo. */
    private fun text2() = if (glassActive()) 0xFFCCCCCC.toInt() else DARK_TEXT_2

    private fun wallpaperName(choice: String) = when {
        choice == Bing.CHOICE -> getString(R.string.bing_daily)
        choice == SHUFFLE_PHOTOS -> getString(R.string.shuffle_photos)
        choice == SHUFFLE_SCENES -> getString(R.string.shuffle_scenes)
        choice.startsWith("video:") -> videoScenes(this).firstOrNull { "video:${it.file}" == choice }?.name
            ?: choice.removePrefix("video:").substringBeforeLast('.')
        choice.startsWith("folder:") -> getString(R.string.folder_name, choice.substringAfter(':').substringAfter(':'))
        choice.startsWith("photo:") -> getString(R.string.wall_single_photo)
        choice.startsWith(Unsplash.TOPIC) -> Unsplash.topicTitle(choice)
        choice.startsWith(Unsplash.PHOTO) -> prefs.getString("unsplash_author", null)
            ?.takeIf { choice == currentWallpaper() }?.let { getString(R.string.unsplash_credit, it) } ?: getString(R.string.unsplash_photo)
        else -> choice.substringAfter(':').substringBeforeLast('.').let { n -> WALLPAPER_NAMES[n]?.let { getString(it) } ?: n }
    }

    private val photoWallpaper by lazy { PhotoWallpaperSurface(findViewById(R.id.photoWallpaper)) { ground } }

    /** The blurred backdrop's surface, over the photo and video surfaces, under the window (see fadeBackdrop). */
    private val backdrop by lazy {
        val view = findViewById<SurfaceView>(R.id.backdrop).apply { setZOrderMediaOverlay(true) }
        PhotoWallpaperSurface(view, BACKDROP_W, BACKDROP_H, translucent = true) { ground }
    }

    @Suppress("DEPRECATION") // defaultDisplay is the fallback on Android 8 and 9.
    private fun supportsUhdWallpaper(): Boolean {
        // shortcut: Hisense lushan captures the 4K layer but displays it black; remove when panel output is verified.
        if (Build.MANUFACTURER.equals("Hisense", ignoreCase = true) && Build.DEVICE == "lushan") return false
        val mode = if (Build.VERSION.SDK_INT >= 30) display?.mode else windowManager.defaultDisplay.mode
        if (mode == null || mode.physicalWidth < UHD_WIDTH || mode.physicalHeight < UHD_HEIGHT) return false
        val memory = getSystemService(android.app.ActivityManager::class.java)
        return !memory.isLowRamDevice && memory.memoryClass >= 192
    }

    private fun loadWallpaper(decodedUpload: Bitmap? = null) {
        val choice = shownWallpaper()
        if (wallpaperFadeRunning) {
            // Finish the visible blend before loading the latest selection.
            if (decodedUpload != null || pendingWallpaperLoad?.first != choice) {
                pendingWallpaperLoad?.second?.recycle()
                pendingWallpaperLoad = choice to decodedUpload
            }
            return
        }
        val view = findViewById<ImageView>(R.id.wallpaper)
        if (resumed && choice == Bing.CHOICE) Bing.refresh(applicationContext, prefs)
        val video = choice.startsWith("video:")
        val slideshow = choice.startsWith("folder:")
        val load = ++wallpaperLoad
        view.alpha = 1f
        if (!video) videoWallpaper.clear()
        if (choice.startsWith("plain:")) { // the root's ground colour shows through
            photoWallpaper.clear()
            view.setImageDrawable(null)
            glassPixels = null
            applyGlass() // open menus and the panel lose their frost too
            wpThumb = null
            wpFrames = emptyList()
            fitInk()
            return
        }
        val allowUhd = !video && supportsUhdWallpaper()
        io.execute {
            val photo = if (slideshow) runCatching { folderPhoto(choice) }.getOrNull() else null
            fun decode(uhd: Boolean) = when {
                video -> videoPoster(File(wallpaperDir(), choice.removePrefix("video:")))
                slideshow -> photo?.let { decodeMediaPhoto(it, uhd) }
                else -> decodeWallpaper(choice, uhd)
            }
            val bmp = decodedUpload ?: decodeWallpaperBitmap(allowUhd, ::decode)
            if (slideshow) {
                if (bmp == null) {
                    folderPending = true
                    ui.post { scheduleFolderRetry() }
                } else {
                    folderPending = false
                    folderRetries = 0
                    ui.post { ui.removeCallbacks(folderRetryTask) }
                }
            } else {
                folderPending = false
                folderRetries = 0
                ui.post { ui.removeCallbacks(folderRetryTask) }
            }
            // Kept even with glass off, so turning it on needs no second decode.
            val screen = bmp?.let { glassScreen(it, ground) }
            val thumb = bmp?.let { Bitmap.createScaledBitmap(it, 64, maxOf(1, 64 * it.height / it.width), true) }
            // Nothing reads the pixels from here on: keep the picture in graphics memory only, not once more in the process.
            val shown = bmp?.let { b ->
                try {
                    b.copy(Bitmap.Config.HARDWARE, false)?.also { b.recycle() } ?: b
                } catch (e: Exception) {
                    b
                } catch (_: OutOfMemoryError) {
                    b
                }
            }
            ui.post {
                if (isDestroyed || load != wallpaperLoad) return@post
                if (photo != null && bmp != null && photo != prefs.getLong(photoKey(), -1)) {
                    prefs.edit().putLong(photoKey(), photo).apply()
                }
                wpThumb = thumb
                wpFrames = listOfNotNull(thumb)
                // The glass is tinted with the wallpaper's mean colour; kept, so the next start has it before the picture.
                thumb?.let { t -> prefs.edit().putInt("glass_hue", meanColour(IntArray(t.width * t.height).also { t.getPixels(it, 0, t.width, 0, 0, t.width, t.height) })).apply() }
                if (wantDark() != dark && !wallpaperPickerOpen()) return@post recreate()
                fitInk()
                val uhd = shown?.takeIf { allowUhd && it.width == UHD_WIDTH && it.height == UHD_HEIGHT }
                val oldSurfacePhoto = photoWallpaper.photo
                val old = view.drawable ?: oldSurfacePhoto?.let { BitmapDrawable(resources, it) }
                    ?: ColorDrawable(ground).takeIf { choice.startsWith("file:") && wallpaperPickerOpen() }
                fun showWallpaper() {
                    glassPixels = screen
                    showBackdrop(screen)
                    applyGlass()
                    view.setImageBitmap(shown)
                    if (uhd != null) {
                        val fallback = view.drawable
                        photoWallpaper.show(uhd) { drewUhd ->
                            if (!isDestroyed && (view.drawable === fallback || (view.drawable == null && load == wallpaperLoad))) {
                                view.setImageDrawable(if (drewUhd) null else fallback)
                            }
                        }
                    } else {
                        photoWallpaper.clear()
                    }
                }
                if (video && thumb != null) io.execute {
                    val frames = videoFrames(File(wallpaperDir(), choice.removePrefix("video:")), thumb.width, thumb.height)
                    if (frames.isNotEmpty()) ui.post { if (load == wallpaperLoad) { wpFrames = frames; fitInk() } }
                }
                val duration = (800 * Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)).toInt()
                if (old == null || shown == null || duration <= 0) {
                    showWallpaper()
                    if (video) videoWallpaper.show(File(wallpaperDir(), choice.removePrefix("video:")), resumed)
                    return@post
                }
                // Soft change from one photo to the next; then drop the old one so only one stays in memory.
                val fade = TransitionDrawable(arrayOf(old, BitmapDrawable(resources, shown))).apply { isCrossFadeEnabled = true }
                view.setImageDrawable(fade)
                if (oldSurfacePhoto != null) photoWallpaper.clear()
                wallpaperFadeRunning = true
                fade.startTransition(duration)
                ui.postDelayed({
                    wallpaperFadeRunning = false
                    if (isDestroyed) return@postDelayed
                    showWallpaper()
                    pendingWallpaperLoad?.let { (pendingChoice, decoded) ->
                        pendingWallpaperLoad = null
                        if (pendingChoice == shownWallpaper()) {
                            loadWallpaper(decoded)
                        } else {
                            decoded?.recycle()
                            loadWallpaper()
                        }
                    }
                }, duration.toLong())
                if (video) videoWallpaper.show(File(wallpaperDir(), choice.removePrefix("video:")), resumed)
            }
        }
    }

    private var wallpaperLoad = 0
    private var wallpaperFadeRunning = false
    private var pendingWallpaperLoad: Pair<String, Bitmap?>? = null
    private var folderPending = false
    private var folderRetries = 0

    private val folderRetryTask = Runnable {
        if (!isDestroyed && folderPending && currentWallpaper().startsWith("folder:")) {
            loadWallpaper()
        }
    }

    private val photoObserver by lazy {
        object : ContentObserver(ui) {
            override fun onChange(selfChange: Boolean) {
                if (!isDestroyed && folderPending && currentWallpaper().startsWith("folder:")) {
                    loadWallpaper()
                }
            }
        }
    }

    private fun scheduleFolderRetry() {
        if (folderRetries >= 5 || isDestroyed) return
        val delay = when (folderRetries++) {
            0 -> 2_000L
            1 -> 4_000L
            2 -> 8_000L
            else -> 15_000L
        }
        ui.removeCallbacks(folderRetryTask)
        ui.postDelayed(folderRetryTask, delay)
    }

    /**
     * The first frame of a video wallpaper, shown until the video plays: the player takes a second to start (longer
     * after a theme change recreates the screen), and the default picture in that second looked like a wrong
     * wallpaper. The video starts at this same frame, so the switch does not show. Read once, then kept as a JPEG.
     */
    private fun videoPoster(video: File): Bitmap? {
        val cache = File(cacheDir, "poster-${video.name}-${video.length()}-${video.lastModified()}.jpg")
        if (cache.isFile) BitmapFactory.decodeFile(cache.path)?.let { return it }
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(video.path)
            val at = android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val frame = if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(0, at, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
                else r.getFrameAtTime(0, at)?.let { f -> // Android 8.0 has no scaled read: a 4K frame is 33 MB, shrink it
                    val w = resources.displayMetrics.widthPixels
                    if (f.width <= w) f else Bitmap.createScaledBitmap(f, w, maxOf(1, f.height * w / f.width), true).also { f.recycle() }
                }
            frame?.also { f ->
                cacheDir.listFiles { f2 -> f2.name.startsWith("poster-") }?.forEach { it.delete() } // only the shown video's
                cache.outputStream().use { f.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            }
        } catch (e: Exception) {
            null
        } finally {
            r.release()
        }
    }

    /**
     * Small frames of a video, one every 4 s (at most 30), read from the file, so the text colour can be one that reads
     * on all of them: the screen cannot be read on TVs that play video on an overlay, and a colour that changed with
     * the picture would flicker. ponytail: read again on every load (a few seconds, off the UI thread); cache if it shows.
     */
    private fun videoFrames(video: File, w: Int, h: Int): List<Bitmap> {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(video.path)
            val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val at = android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            (0L..ms step 4000L).take(30).mapNotNull { t ->
                val f = if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(t * 1000, at, w * 4, h * 4) else r.getFrameAtTime(t * 1000, at)
                f?.let { Bitmap.createScaledBitmap(it, w, h, true).also { s -> if (s !== it) it.recycle() } }
            }
        } catch (e: Exception) {
            emptyList()
        } finally {
            r.release()
        }
    }

    private inline fun decodeWallpaperBitmap(allowUhd: Boolean, decode: (Boolean) -> Bitmap?): Bitmap? = try {
        decode(allowUhd)
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        if (allowUhd) runCatching { decode(false) }.getOrNull() else null
    }

    private fun decodeWallpaper(choice: String, allowUhd: Boolean = false): Bitmap? {
        if (choice.startsWith("plain:")) return null
        return when {
            choice == Bing.CHOICE -> fitWallpaper(allowUhd) { Bing.file(this).inputStream() }
            choice.startsWith("photo:") -> decodeMediaPhoto(choice.substringAfter(':').toLongOrNull() ?: return null, allowUhd)
            Unsplash.isChoice(choice) -> fitWallpaper(allowUhd) { Unsplash.file(this).inputStream() }
            else -> {
                val file = File(wallpaperDir(), choice.removePrefix("file:"))
                fitWallpaper(allowUhd) { file.inputStream() }
            }
        }
    }

    private fun wallpaperPickerOpen() = settingsScrim.visibility == View.VISIBLE && lastSettings == R.string.wallpaper

    private fun pickWallpaper(forDark: Boolean, focusOn: String? = null) {
        lastSettings = R.string.wallpaper
        val current = currentWallpaper(forDark)
        val scene = current.startsWith("video:") || current == SHUFFLE_SCENES
        val categories = listOf(
            Tile(getString(R.string.wall_my_photos), cover = R.drawable.wall_cover_photos, captionIcon = R.drawable.so_smartphone,
                checked = current.startsWith("file:") || current == SHUFFLE_PHOTOS) { pickUploads(forDark) },
            Tile(getString(R.string.video_wallpapers), cover = R.drawable.wall_cover_aerial, captionIcon = R.drawable.so_videocamera_record, checked = scene) { pickVideoWallpaper(forDark) },
            Tile(getString(R.string.unsplash), cover = R.drawable.wall_cover_collection, captionIcon = R.drawable.so_camera,
                checked = Unsplash.isChoice(current)) { pickUnsplash(forDark) },
            Tile(getString(R.string.bing_daily), cover = R.drawable.wall_cover_automatic, captionIcon = R.drawable.so_global,
                checked = current == Bing.CHOICE) { pickBing(forDark) },
        )
        // How a shuffling wallpaper moves on, under the sources. Shuffle Now only while one shuffles.
        val again = { pickWallpaper(forDark, getString(R.string.wall_shuffle_now)) }
        val footer = listOf(
            "" to groupTitle(getString(R.string.wall_shuffle_group)),
            getString(R.string.folder_photo_changes) to settingsRow(getString(R.string.folder_photo_changes), getString(PHOTO_EVERY.getValue(photoEvery())),
                style = RowStyle(R.drawable.so_clock_circle, help = getString(R.string.help_photo_every))) { pickPhotoEvery() },
        ) + listOfNotNull(if (!current.startsWith(Unsplash.TOPIC) && !current.startsWith("shuffle:")) null else getString(R.string.wall_shuffle_now) to
            settingsRow(getString(R.string.wall_shuffle_now), "", style = RowStyle(R.drawable.so_shuffle, help = getString(R.string.wall_shuffle_now_help))) {
                if (current.startsWith(Unsplash.TOPIC)) nextUnsplash() else nextShuffle()
                again()
            })
        wallGrid(getString(R.string.wallpaper), listOf(R.string.wall_browse to categories), forDark, "", focusOn ?: getString(R.string.wall_my_photos),
            columns = 2, tileHeight = 86, footer = footer) { renderSettings(WALLPAPER_CARD) }
    }

    /** Photo of the Day: what it is, and a row that sets it, so the tile never changes the wallpaper by itself. */
    private fun pickBing(forDark: Boolean) {
        val on = currentWallpaper(forDark) == Bing.CHOICE
        val about = pageNote(getString(R.string.bing_about))
        showPage(getString(R.string.bing_daily), listOf(page(getString(R.string.set_as_wallpaper), if (on) CHOSEN else "") {
            setWallpaper(forDark, Bing.CHOICE)
            previewWallpaper(Bing.CHOICE) { pickBing(forDark) }
        }), top = about, crumb = getString(R.string.wallpaper)) { pickWallpaper(forDark, getString(R.string.bing_daily)) }
    }

    /** A tile in the wallpaper grid: a [choice]'s picture (for a tile that opens more, the one in use there) or an [icon]. */
    private class Tile(val name: String, val choice: String? = null, val icon: Int? = null, val help: Int? = null,
                             val cover: Int? = null, val checked: Boolean = false, val hideLabel: Boolean = false,
                             val captionIcon: Int? = null, val detail: String? = null,
                             val action: () -> Unit)

    /** Focus [focusOn] by choice or label. If it is gone, focus the active wallpaper. */
    private fun wallGrid(title: String, groups: List<Pair<Int?, List<Tile>>>, forDark: Boolean, current: String, focusOn: String?,
                         extras: List<Pair<String, View>> = emptyList(), columns: Int = 3, tileHeight: Int = 62,
                         footer: List<Pair<String, View>> = emptyList(), crumb: String = getString(R.string.plume_settings), back: () -> Unit) {
        var focus = (extras + footer).firstOrNull { it.first == focusOn }?.second
        var selected: View? = null
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            extras.forEach { (_, view) -> addView(view) }
            for ((name, tiles) in groups) {
                name?.let {
                    addView(groupTitle(getString(it)).apply { setPadding(dp(16), dp(10), dp(16), dp(2)) })
                }
                for (i in tiles.indices step columns) tiles.subList(i, minOf(i + columns, tiles.size)).let { line ->
                    addView(LinearLayout(context).apply {
                        line.forEach { t ->
                            val chosen = t.checked || (t.choice != null && t.choice == current)
                            val help = t.help ?: if (t.icon == null && t.captionIcon == null) R.string.help_wp_tile else null
                            val v = wallpaperTile(t, forDark, chosen, help, tileHeight)
                            if (focusOn != null && focus == null && (t.choice == focusOn || t.name == focusOn)) focus = v
                            if (chosen && selected == null) selected = v
                            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        }
                        repeat(columns - line.size) { addView(View(context), LinearLayout.LayoutParams(0, 0, 1f)) }
                    })
                }
            }
            footer.forEach { (_, view) -> addView(view) }
        }
        showPage(title, emptyList(), top = grid, crumb = crumb) { back() }
        (focus ?: selected ?: grid.getFocusables(View.FOCUS_DOWN).firstOrNull())?.requestFocus()
    }

    /** Your uploaded photos and videos, as choices; videos are the MP4s that are not catalogue scenes. */
    private fun ownUploads(forDark: Boolean, scenes: List<VideoScene>): List<Pair<String, File?>> {
        val photos = wallpaperChoices(forDark).filter { it.second.startsWith("file:") }.map { it.second to null as File? }
        val videos = wallpaperDir()?.listFiles { f -> f.extension.equals("mp4", true) }
            ?.filterNot { f -> scenes.any { it.file == f.name } }?.sortedBy { it.name }.orEmpty().map { "video:${it.name}" to it }
        return photos + videos
    }

    /** Your uploads: OK uses one; the last tiles remove a photo or a video. */
    /** Sent from Phone: the way to send more first, then the photos you sent. Videos you sent are in Live Wallpapers. */
    private fun pickUploads(forDark: Boolean, focusOn: String? = null) {
        val current = currentWallpaper(forDark)
        val uploads = ownUploads(forDark, videoScenes(this)).filter { it.second == null }
        val photos = wallpaperChoices(forDark).filter { it.second.startsWith("file:") }
        var photoRequest = 0
        val send = Tile(getString(R.string.add_from_phone), icon = R.drawable.so_qr_code) {
            uploadWallpaper(forDark, applyPhoto = false) { pickUploads(forDark, getString(R.string.add_from_phone)) }
        }
        val shuffle = Tile(getString(R.string.shuffle_photos), icon = R.drawable.so_shuffle, help = R.string.help_shuffle_photos, checked = current == SHUFFLE_PHOTOS) {
            startPhotoShuffle(forDark)
            pickUploads(forDark, getString(R.string.shuffle_photos))
        }
        val tiles = listOfNotNull(send, shuffle.takeIf { uploads.size > 1 }) + uploads.map { (choice, video) ->
            Tile(wallpaperName(choice), choice, help = R.string.wall_apply_photo_hint.takeIf { video == null }) {
                val request = ++photoRequest
                if (video != null) previewVideo(forDark, video) { pickUploads(forDark, choice) }
                else if (choice != currentWallpaper(forDark)) {
                    val allowUhd = supportsUhdWallpaper()
                    io.execute {
                        val decoded = decodeWallpaperBitmap(allowUhd) { decodeWallpaper(choice, it) }
                        ui.post {
                            if (isDestroyed || request != photoRequest) {
                                decoded?.recycle()
                                return@post
                            }
                            if (decoded == null) {
                                toast(getString(R.string.wall_photo_unavailable), long = true)
                                return@post
                            }
                            setWallpaper(forDark, choice, decodedUpload = decoded)
                            pickUploads(forDark, choice)
                        }
                    }
                }
            }
        } + listOfNotNull(if (photos.isEmpty()) null else Tile(getString(R.string.remove_photo_row), icon = R.drawable.so_trash_bin_minimalistic) { removeWallpaper(photos, forDark) })
        wallGrid(getString(R.string.wall_my_photos), listOf(null to tiles), forDark, current, focusOn, crumb = getString(R.string.wallpaper)) {
            pickWallpaper(forDark, getString(R.string.wall_my_photos))
        }
        pageExit = { photoRequest++ }
    }

    /** One wallpaper in the grid: its picture (or an icon for an action), its name, and a check on the one in use. */
    private fun wallpaperTile(tile: Tile, forDark: Boolean, chosen: Boolean, help: Int?, height: Int): View {
        val pic: View = if (tile.cover != null) ImageView(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(ink(.08f)) }
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(tile.cover)
        } else if (tile.choice != null) wallpaperThumb(tile.choice, forDark, big = height > 62) else FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(ink(.07f)); setStroke(1, ink(.14f)) }
            addView(icon(tile.icon!!, 26, valueInk()), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        }
        val frame = FrameLayout(this).apply {
            addView(pic, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (tile.hideLabel) alpha = .87f
            // The one in use: a white circle with a tick at the top right, as in the app picker.
            if (chosen) addView(icon(R.drawable.so_check, 16, 0xFF111214.toInt()).apply {
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
                elevation = dp(1).toFloat()
            }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(6), dp(6), 0)
            })
        }
        val name = label(tile.name, if (height > 70) 15f else 13f).apply {
            maxLines = if (tile.captionIcon != null || tile.detail != null) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(restInk())
            panelShadow()
        }
        val smallIcon = tile.captionIcon?.let { icon(it, 16, iconInk(false)) }
        return LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
            if (tile.hideLabel) clipToPadding = false
            setPadding(dp(6), dp(5), dp(6), dp(if (tile.hideLabel) 5 else 8))
            addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, dp(height)))
            if (tile.hideLabel) {
                contentDescription = if (chosen) getString(R.string.wall_checked, tile.name) else tile.name
            } else {
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    smallIcon?.let {
                        addView(it, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) })
                    }
                    addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    tile.detail?.let {
                        addView(label(it, 12f).apply {
                            setTextColor(valueInk())
                            setPadding(dp(6), 0, 0, 0)
                            panelShadow()
                        })
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) })
            }
            setOnClickListener { tile.action() }
            panelFocus(this, 12, help?.let { getString(it) }, AREA_ALL) { focused ->
                name.setTextColor(if (focused) focusInk() else restInk())
                smallIcon?.setColorFilter(iconInk(focused))
                if (tile.hideLabel) {
                    background = null
                    frame.animate().cancel()
                    val scale = if (focused) 1.06f else 1f
                    frame.animate().scaleX(scale).scaleY(scale).alpha(if (focused) 1f else .87f)
                        .setDuration(if (animationsOn()) 120 else 0).start()
                    translationZ = if (focused) dp(5).toFloat() else 0f
                }
            }
            // The panel turns Left and Right into a row's step; in the grid they move between pictures.
            tag = { d: Int -> focusSearch(if (d < 0) View.FOCUS_LEFT else View.FOCUS_RIGHT)?.requestFocus(); Unit }
        }
    }

    /** A random live scene: played at once when it's on the TV, downloaded first when not. */
    private fun surpriseVideo(forDark: Boolean, back: () -> Unit) {
        val dir = wallpaperDir() ?: return
        val scene = videoScenes(this).randomOrNull() ?: return
        val file = File(dir, scene.file)
        if (file.isFile && validVideo(file)) previewVideo(forDark, file, back)
        else downloadVideo(forDark, scene, file, back)
    }

    private var wallPreview: String? = null
    private var hidden = false // stopped since settings opened another screen (a trampoline only pauses us)

    /** Settings is about to open another screen: come back to row [at] after it ([dream]: the screensaver, which ends with Home). */
    private fun returnTo(at: Int, dream: Boolean = false) = prefs.edit().putInt("return_settings", at).putBoolean("return_dream", dream).apply()

    /** A picked wallpaper, shown whole: the panel and the dimming step aside until any button. */
    private var previewBack: (() -> Unit)? = null

    private fun previewWallpaper(choice: String, back: (() -> Unit)? = null) {
        wallPreview = choice
        previewBack = back
        settingsScrim.animate().alpha(0f).setDuration(220).setInterpolator(DECELERATE).start()
        toast(getString(R.string.wp_preview_hint))
    }

    private fun endWallPreview() {
        val choice = wallPreview ?: return
        wallPreview = null
        settingsScrim.animate().alpha(1f).setDuration(220).setInterpolator(DECELERATE).start()
        previewBack?.invoke() ?: pickWallpaper(dark, choice)
        previewBack = null
    }

    private class PhotoPreview(
        val layer: ImageView, val controls: TextView, val choices: List<String>,
        val apply: (String) -> Unit, val back: () -> Unit,
        var index: Int = 0, var shown: Boolean = false, var generation: Int = 0,
    )

    private var photoPreview: PhotoPreview? = null

    private fun previewPhotoChoice(forDark: Boolean, choice: String, photos: List<String>, selected: Set<Long> = emptySet(), back: () -> Unit) {
        if (photos.isEmpty() || photoPreview != null) return
        val root = findViewById<FrameLayout>(R.id.root)
        val layer = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(layer, root.indexOfChild(home), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val controls = label("", 15f).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(0xE6222026.toInt()); cornerRadius = dp(12).toFloat() }
            setPadding(dp(20), dp(10), dp(20), dp(10))
            visibility = View.INVISIBLE
        }
        root.addView(controls, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(24)
        })
        val preview = PhotoPreview(layer, controls, photos, { shown ->
            val id = shown.takeIf { it.startsWith("photo:") }?.substringAfter(':')?.toLongOrNull()
            setWallpaper(forDark, choice, selected, id.takeIf { choice.startsWith("folder:") })
        }, back)
        photoPreview = preview
        showPhotoPreview(preview)
    }

    private fun showPhotoPreview(preview: PhotoPreview) {
        val photo = preview.choices[preview.index]
        val generation = ++preview.generation
        preview.shown = false
        if (preview.layer.visibility == View.VISIBLE) preview.controls.text = getString(R.string.wall_loading_photo)
        io.execute {
            val color = if (photo.startsWith("plain:")) if (dark) DARK_BG else 0xFFF3F5F7.toInt() else null
            val bitmap = if (color == null) runCatching { decodeWallpaper(photo) }.getOrNull() else null
            ui.post {
                if (isDestroyed || photoPreview !== preview || generation != preview.generation) return@post
                if (bitmap == null && color == null) {
                    finishPhotoPreview(false)
                    toast(getString(R.string.wall_photo_unavailable), long = true)
                    return@post
                }
                preview.layer.setBackgroundColor(color ?: Color.BLACK)
                preview.layer.setImageBitmap(bitmap)
                preview.layer.visibility = View.VISIBLE
                preview.controls.text = if (preview.choices.size == 1) getString(R.string.wall_preview_apply)
                    else getString(R.string.wall_preview_apply_multiple, preview.index + 1, preview.choices.size)
                preview.controls.visibility = View.VISIBLE
                preview.shown = true
                settingsScrim.animate().alpha(0f).setDuration(180).start()
            }
        }
    }

    private fun finishPhotoPreview(apply: Boolean, returnToPicker: Boolean = true) {
        val preview = photoPreview ?: return
        photoPreview = null
        val root = findViewById<FrameLayout>(R.id.root)
        root.removeView(preview.layer)
        root.removeView(preview.controls)
        settingsScrim.animate().alpha(1f).setDuration(180).start()
        if (apply) preview.apply(preview.choices[preview.index])
        if (returnToPicker) preview.back()
    }

    private fun cleanUnusedVideoWallpapers(dir: File) {
        val light = prefs.getString("wp_light", null)
        val dark = prefs.getString("wp_dark", null)
        // Scenes the Aerial Views screensaver plays share this folder: keep them while it's on.
        val screensaver = if (aerialScreensaverOn()) aerialScenes(this).map { it.file }.toSet() else emptySet()
        val shuffle = if (currentWallpaper() == SHUFFLE_SCENES) setOfNotNull(prefs.getString("wp_scene_now", null), prefs.getString("wp_scene_next", null)) else emptySet()
        val catalogFiles = videoScenes(this).map { it.file }.toSet() - screensaver - shuffle
        dir.listFiles { f -> f.extension.equals("mp4", true) }?.forEach { file ->
            val choice = "video:${file.name}"
            if (file.name in catalogFiles && choice != light && choice != dark) {
                file.delete()
            }
        }
    }

    /** Live Wallpapers: Surprise Me, the scenes grouped by who made them, then the videos you sent (Uploaded). */
    private fun pickVideoWallpaper(forDark: Boolean, focusOn: String? = null) {
        fun returnToControl(id: Int) = pickVideoWallpaper(forDark, getString(id))
        val dir = wallpaperDir() ?: return
        val current = currentWallpaper(forDark)
        val allScenes = videoScenes(this)
        val currentScene = allScenes.firstOrNull { "video:${it.file}" == current }
        val own = ownVideos(dir, allScenes)
        val providers = allScenes.groupBy { it.source }.entries.sortedByDescending { it.value.size }
        val rows = listOf(
            page(getString(R.string.surprise_me)) { surpriseVideo(forDark) { returnToControl(R.string.surprise_me) } },
            page(getString(R.string.shuffle_scenes), if (current == SHUFFLE_SCENES) CHOSEN else "") {
                startSceneShuffle(forDark) { returnToControl(R.string.shuffle_scenes) }
            },
        ) + providers.map { (source, list) ->
            val name = providerName(source)
            page(name, if (currentScene?.source == source) CHOSEN else "${resources.getQuantityString(R.plurals.n_scenes, list.size, list.size)}  ›") {
                pickVideoScenesList(forDark, name, list.sortedBy { it.name }) { pickVideoWallpaper(forDark, name) }
            }
        } + page(getString(R.string.uploaded), "${resources.getQuantityString(R.plurals.n_videos, own.size, own.size)}  ›") {
            pickUploadedVideos(forDark)
        }
        val styles = rows.map { (title) ->
            when (title) {
                getString(R.string.uploaded) -> RowStyle(R.drawable.so_smartphone, help = getString(R.string.help_uploaded))
                getString(R.string.shuffle_scenes) -> RowStyle(R.drawable.so_shuffle, help = getString(R.string.help_shuffle_scenes))
                else -> null
            }
        }
        val inUse = when {
            current == SHUFFLE_SCENES -> 1
            currentScene != null -> rows.indexOfFirst { it.first == providerName(currentScene.source) }
            current.startsWith("video:") -> rows.size - 1
            else -> 0
        }
        val focus = rows.indexOfFirst { it.first == focusOn }.takeIf { it >= 0 } ?: inUse.coerceAtLeast(0)
        showPage(getString(R.string.video_wallpapers), rows, focus, styles = styles, crumb = getString(R.string.wallpaper),
            top = pageNote(getString(R.string.video_sources_credit), 2)) {
            pickWallpaper(forDark, getString(R.string.video_wallpapers))
        }
    }

    /** The scenes' providers by the names Plume shows. */
    private fun providerName(source: String) = when (source) {
        "NASA Earth" -> getString(R.string.nasa_earth)
        "Apple Aerial" -> getString(R.string.apple_aerial)
        "Amazon Fire TV" -> getString(R.string.amazon_fire_tv)
        else -> source
    }

    /** The videos you sent: MP4s in the wallpaper folder that are not catalogue scenes. */
    private fun ownVideos(dir: File, scenes: List<VideoScene>) =
        dir.listFiles { f -> f.extension.equals("mp4", true) && scenes.none { it.file == f.name } }?.sortedBy { it.name } ?: emptyList()

    /** Uploaded: the way to send a video first, then the videos you sent, then removing one. */
    private fun pickUploadedVideos(forDark: Boolean, focusOn: String? = null) {
        val dir = wallpaperDir() ?: return
        val current = currentWallpaper(forDark)
        val own = ownVideos(dir, videoScenes(this))
        val again = { name: String -> pickUploadedVideos(forDark, name) }
        val rows = listOf(page(getString(R.string.add_from_phone)) { uploadWallpaper(forDark) { again(getString(R.string.add_from_phone)) } }) +
            own.map { file ->
                page(file.nameWithoutExtension, if (current == "video:${file.name}") CHOSEN else "") {
                    previewVideo(forDark, file) { again(file.nameWithoutExtension) }
                }
            } + listOfNotNull(if (own.isEmpty()) null else page(getString(R.string.remove_video)) {
                removeVideo(forDark, own) { again(getString(R.string.remove_video)) }
            })
        val styles = rows.map { (title) -> if (title == getString(R.string.add_from_phone)) RowStyle(R.drawable.so_qr_code, getString(R.string.wall_phone_detail)) else null }
        val focus = rows.indexOfFirst { it.first == (focusOn ?: wallpaperName(current)) }.coerceAtLeast(0)
        showPage(getString(R.string.uploaded), rows, focus, styles = styles, crumb = getString(R.string.video_wallpapers)) {
            pickVideoWallpaper(forDark, getString(R.string.uploaded))
        }
    }

    private fun pickVideoScenesList(forDark: Boolean, title: String, scenes: List<VideoScene>, focusOn: String? = null, onBack: () -> Unit) {
        val dir = wallpaperDir() ?: return
        val current = currentWallpaper(forDark)
        val rows = scenes.map { item ->
            val file = File(dir, item.file)
            page(item.name, if (current == "video:${file.name}") CHOSEN else "") {
                val back = { pickVideoScenesList(forDark, title, scenes, item.name, onBack) }
                if (file.isFile && validVideo(file)) previewVideo(forDark, file, back)
                else downloadVideo(forDark, item, file, back)
            }
        }
        val initialIndex = rows.indexOfFirst { it.first == (focusOn ?: wallpaperName(current)) }.coerceAtLeast(0)
        showPage(title, rows, initialIndex) {
            onBack()
        }
    }

    private fun downloadVideo(forDark: Boolean, item: VideoScene, file: File, onBack: () -> Unit, done: ((File) -> Unit)? = null) {
        val cancelled = AtomicBoolean(false)
        val status = label(getString(R.string.video_downloading, 0), 16f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(24), 0, dp(12))
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply {
                setMargins(dp(14), 0, dp(14), dp(24))
            }
            max = 100
            progress = 0
            isIndeterminate = false
            progressDrawable = progressBarDrawable()
        }
        val topBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(status)
            addView(progressBar)
        }
        showPage(item.name, listOf(page(getString(R.string.cancel)) { onBack() }), top = topBox) {
            onBack()
        }
        pageExit = { cancelled.set(true) }
        io.execute {
            val ok = downloadVideoScene(item, file, cancelled) { pct ->
                ui.post {
                    if (!cancelled.get()) {
                        status.text = getString(R.string.video_downloading, pct)
                        progressBar.progress = pct
                    }
                }
            }
            ui.post {
                if (cancelled.get() || isDestroyed) return@post
                if (ok) done?.invoke(file) ?: previewVideo(forDark, file, onBack)
                else { toast(getString(R.string.video_download_failed), long = true); onBack() }
            }
        }
    }

    private fun previewVideo(forDark: Boolean, file: File, back: () -> Unit) {
        videoWallpaper.pause()
        findViewById<ImageView>(R.id.wallpaper).alpha = 1f
        val preview = VideoView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(182)).apply {
                setMargins(dp(14), dp(4), dp(14), dp(14))
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, dp(14).toFloat())
                }
            }
            clipToOutline = true
            setVideoPath(file.path)
            setOnPreparedListener { player -> player.isLooping = true; player.setVolume(0f, 0f); start() }
            setOnErrorListener { _, _, _ -> toast(getString(R.string.video_cannot_play), long = true); true }
        }
        showPage(wallpaperName("video:${file.name}"), listOf(
            page(getString(R.string.use_video)) {
                preview.stopPlayback()
                setWallpaper(forDark, "video:${file.name}")
                back()
            },
            page(getString(R.string.cancel), action = back),
        ), top = preview, back = back)
        pageExit = {
            preview.stopPlayback()
            if (resumed && shownWallpaper().startsWith("video:")) videoWallpaper.resume()
        }
        preview.start()
    }

    private fun removeVideo(forDark: Boolean, files: List<File>, focus: Int = 0, back: () -> Unit) {
        showPage(getString(R.string.remove_video), files.mapIndexed { index, file ->
            page(wallpaperName("video:${file.name}")) {
                showPage(getString(R.string.delete_photo, wallpaperName("video:${file.name}")), listOf(
                    page(getString(R.string.cancel)) { removeVideo(forDark, files, index, back) },
                    page(getString(R.string.delete)) {
                        val choice = "video:${file.name}"
                        prefs.edit().apply {
                            if (prefs.getString("wp_light", null) == choice) remove("wp_light")
                            if (prefs.getString("wp_dark", null) == choice) remove("wp_dark")
                        }.apply()
                        videoWallpaper.clear()
                        file.delete()
                        loadWallpaper()
                        back()
                    },
                )) { removeVideo(forDark, files, index, back) }
            }
        }, focus, back = back)
    }

    private fun setWallpaper(forDark: Boolean, choice: String, selected: Set<Long> = emptySet(), firstPhoto: Long? = null,
                             decodedUpload: Bitmap? = null) {
        prefs.edit().putString("wp_dark", choice).putString("wp_light", choice)
            .putLong(photoAtKey(), System.currentTimeMillis()).apply {
                if (firstPhoto == null) remove(photoKey()) else putLong(photoKey(), firstPhoto)
                remove("wp_previous_photo")
                if (selected.isEmpty()) remove("wp_selected_photos")
                else putStringSet("wp_selected_photos", selected.mapTo(mutableSetOf()) { it.toString() })
            }.apply()
        io.execute { deck.clear() }
        scheduleWallpaperTick()
        Bing.dropIfUnused(applicationContext, prefs) // choosing another wallpaper deletes the Bing picture at once
        if (!Unsplash.isChoice(choice)) {
            Unsplash.drop(this)
            prefs.edit().remove("unsplash_author").remove("wp_unsplash_at").apply()
        }
        updateCredit()
        if (choice == Bing.CHOICE) Bing.refresh(applicationContext, prefs, force = true)
        if (choice != SHUFFLE_PHOTOS) prefs.edit().remove("wp_shuffle_now").remove("wp_shuffle_round").apply()
        if (choice != SHUFFLE_SCENES) {
            sceneFetch?.set(true)
            prefs.edit().remove("wp_scene_now").remove("wp_scene_next").remove("wp_scene_owned").apply()
        }
        if (choice.startsWith(Unsplash.TOPIC)) prefetchUnsplash()
        loadWallpaper(decodedUpload)
    }

    private val bingChanged: () -> Unit = { if (currentWallpaper() == Bing.CHOICE) loadWallpaper() }

    // ---------- Unsplash wallpapers (see Unsplash) ----------

    /** Choice → the photo's small picture, for the grids; filled as topics and their photos are listed. */
    private val unsplashThumbs = HashMap<String, String>()
    private var unsplashTopics: List<Unsplash.Topic>? = null
    /** Each topic page already listed, by "topic id:page": a demo key has 50 requests an hour, so pages are asked once. */
    private val unsplashPages = HashMap<String, List<Unsplash.Photo>>()
    private var unsplashBusy = false

    private fun unsplashSize() = if (supportsUhdWallpaper()) UHD_WIDTH to UHD_HEIGHT else 1920 to 1080

    private fun unsplashFailed(e: Throwable) = toast(getString(when {
        e is Unsplash.Refused && e.limited -> R.string.unsplash_limited
        e is Unsplash.Refused -> R.string.unsplash_key_invalid
        else -> R.string.unsplash_failed
    }), long = true)

    /** Runs [ask] off the UI thread while a loading page shows, then [show]s the result if the page is still open. */
    private fun <T> unsplashLoad(title: String, ask: (String) -> T, back: () -> Unit, show: (T) -> Unit) {
        val key = Unsplash.key(this) ?: return back()
        var active = true
        showPage(title, emptyList(), top = pageNote(getString(R.string.unsplash_loading)), crumb = getString(R.string.wallpaper)) { back() }
        pageExit = { active = false }
        web.execute {
            val result = runCatching { ask(key) }
            ui.post {
                if (isDestroyed || !active) return@post
                result.onSuccess(show).onFailure {
                    unsplashFailed(it)
                    back()
                }
            }
        }
    }

    private fun pickUnsplash(forDark: Boolean, focusOn: String? = null) {
        val back = { pickWallpaper(forDark, getString(R.string.unsplash)) }
        if (Unsplash.key(this) == null) return configureUnsplash(back = back, done = { pickUnsplash(forDark) })
        val topics = unsplashTopics ?: return unsplashLoad(getString(R.string.unsplash), Unsplash::topics, back) {
            unsplashTopics = it
            pickUnsplash(forDark, focusOn)
        }
        val tiles = topics.map { t ->
            val choice = Unsplash.topicChoice(t)
            t.cover?.let { unsplashThumbs[choice] = it }
            Tile(t.title, choice, help = R.string.help_unsplash_topic) { pickUnsplashTopic(forDark, t) }
        } + Tile(getString(R.string.unsplash_access_key), icon = R.drawable.so_key_minimalistic, help = R.string.help_unsplash_key) {
            val again = { pickUnsplash(forDark, getString(R.string.unsplash_access_key)) }
            configureUnsplash(back = again, done = again)
        }
        wallGrid(getString(R.string.unsplash), listOf(null to tiles), forDark, currentWallpaper(forDark), focusOn,
            crumb = getString(R.string.wallpaper)) { back() }
    }

    /** A topic's photos: the first tile shuffles the topic on the wallpaper interval, the others pin one photo. */
    private fun pickUnsplashTopic(forDark: Boolean, topic: Unsplash.Topic, page: Int = 1, focusOn: String? = null) {
        val back = { pickUnsplash(forDark, Unsplash.topicChoice(topic)) }
        val photos = unsplashPages["${topic.id}:$page"]
            ?: return unsplashLoad(topic.title, { Unsplash.photos(it, topic.id, page) }, back) {
                unsplashPages["${topic.id}:$page"] = it
                pickUnsplashTopic(forDark, topic, page, focusOn)
            }
        val topicChoice = Unsplash.topicChoice(topic)
        val current = currentWallpaper(forDark)
        val shuffle = getString(R.string.unsplash_shuffle)
        val tiles = listOf(Tile(shuffle, icon = R.drawable.so_shuffle, help = R.string.help_unsplash_shuffle, checked = current == topicChoice) {
            useUnsplash(forDark, topicChoice, { Unsplash.random(it, topic.id) }) { pickUnsplashTopic(forDark, topic, page, shuffle) }
        }) + photos.map { p ->
            val choice = Unsplash.PHOTO + p.id
            unsplashThumbs[choice] = p.thumb
            Tile(p.author, choice) { useUnsplash(forDark, choice, { p }) { pickUnsplashTopic(forDark, topic, page, choice) } }
        } + listOfNotNull(if (photos.size < 30) null else Tile(getString(R.string.unsplash_more), icon = R.drawable.so_alt_arrow_right, help = R.string.help_unsplash_more) {
            pickUnsplashTopic(forDark, topic, page + 1)
        })
        wallGrid(topic.title, listOf(null to tiles), forDark, current, focusOn, crumb = getString(R.string.unsplash)) {
            if (page > 1) pickUnsplashTopic(forDark, topic, page - 1) else back()
        }
    }

    /** Downloads the photo [find] gives, makes [choice] the wallpaper and shows it whole; [back] is where the preview returns. */
    private fun useUnsplash(forDark: Boolean, choice: String, find: (String) -> Unsplash.Photo, back: () -> Unit) {
        val key = Unsplash.key(this) ?: return configureUnsplash(back = back, done = back)
        if (unsplashBusy) return toast(getString(R.string.downloading))
        unsplashBusy = true
        toast(getString(R.string.downloading))
        val (w, h) = unsplashSize()
        web.execute {
            val result = runCatching { find(key).also { Unsplash.download(this, key, it, w, h) } }
            ui.post {
                unsplashBusy = false
                if (isDestroyed) return@post
                result.onSuccess { photo ->
                    prefs.edit().putString("unsplash_author", photo.author).putLong("wp_unsplash_at", System.currentTimeMillis()).apply()
                    thumbCache.remove("$choice|true")
                    setWallpaper(forDark, choice)
                    previewWallpaper(choice, back)
                }.onFailure(::unsplashFailed)
            }
        }
    }

    /** The topic on show moves on to a new random photo. A failure waits for the next turn: no retries against the hourly limit. */
    private fun nextUnsplash() {
        val choice = currentWallpaper()
        val key = Unsplash.key(this)
        if (!choice.startsWith(Unsplash.TOPIC) || key == null) return
        val next = Unsplash.nextFile(this)
        // Not here yet: the photo showing stays, and the change happens when it lands (see prefetchUnsplash).
        if (!next.isFile) return prefetchUnsplash()
        if (!next.renameTo(Unsplash.file(this))) return
        val track = prefs.getString("unsplash_next_track", null)
        prefs.edit().putString("unsplash_author", prefs.getString("unsplash_next_author", null))
            .remove("unsplash_next_author").remove("unsplash_next_track").putLong("wp_unsplash_at", System.currentTimeMillis()).apply()
        thumbCache.remove("$choice|true")
        loadWallpaper()
        updateCredit()
        track?.let { web.execute { Unsplash.report(key, it) } } // used now, so Unsplash hears of it now
        prefetchUnsplash()
    }

    /** A topic's next photo, fetched in the background straight after a change, so the next change is instant. */
    private fun prefetchUnsplash() {
        val choice = currentWallpaper()
        val key = Unsplash.key(this)
        if (!choice.startsWith(Unsplash.TOPIC) || key == null || unsplashBusy || Unsplash.nextFile(this).isFile) return
        unsplashBusy = true
        val (w, h) = unsplashSize()
        web.execute {
            val photo = runCatching {
                Unsplash.random(key, Unsplash.topicId(choice)).also { Unsplash.download(this, key, it, w, h, Unsplash.nextFile(this), report = false) }
            }.onFailure { android.util.Log.w("Plume", "Unsplash next photo failed ($it)") }.getOrNull()
            ui.post {
                unsplashBusy = false
                if (isDestroyed || photo == null) return@post
                // Another wallpaper was chosen meanwhile: the photo that just landed is not kept.
                if (currentWallpaper() != choice) return@post Unsplash.nextFile(this).delete().let {}
                prefs.edit().putString("unsplash_next_author", photo.author).putString("unsplash_next_track", photo.track).apply()
                // Its turn came while it was on the way: change now.
                if (System.currentTimeMillis() - prefs.getLong("wp_unsplash_at", 0) >= photoEvery() * 60_000L) nextUnsplash()
            }
        }
    }

    // ---------- Shuffle Your Photos and Shuffle Scenes ----------
    // A shuffle is a choice of its own ("shuffle:…"); what it shows now is a plain file: or video: choice (shownWallpaper).
    // A change only switches to something already on the TV: your photos are local, and the next scene is downloaded
    // straight after a change. The shuffle's own scenes go once they are done with (see the Plan in prototype/NOTES.md).

    /** What [choice] shows now: a shuffle's current photo or scene; any other choice is itself. */
    private fun shownWallpaper(choice: String = currentWallpaper()) = when (choice) {
        SHUFFLE_PHOTOS -> prefs.getString("wp_shuffle_now", null)?.let { "file:$it" } ?: choice
        SHUFFLE_SCENES -> prefs.getString("wp_scene_now", null)?.let { "video:$it" } ?: choice
        else -> choice
    }

    /** The photos you sent (the file names in the wallpaper folder). */
    private fun sentPhotos() = wallpaperChoices(dark).map { it.second }.filter { it.startsWith("file:") }.map { it.removePrefix("file:") }

    /** Starts Shuffle Your Photos on a photo of this round. */
    private fun startPhotoShuffle(forDark: Boolean) {
        val (first, round) = ShufflePick.next(sentPhotos(), emptyList(), null)
        first ?: return
        prefs.edit().putString("wp_shuffle_now", first).putString("wp_shuffle_round", round.joinToString("/"))
            .putLong("wp_shuffle_at", System.currentTimeMillis()).apply()
        setWallpaper(forDark, SHUFFLE_PHOTOS)
    }

    /** Starts Shuffle Scenes on a scene already on the TV, or downloads one first; the next one is fetched after. */
    private fun startSceneShuffle(forDark: Boolean, back: () -> Unit) {
        val dir = wallpaperDir() ?: return
        val scenes = videoScenes(this)
        fun begin(file: String) {
            prefs.edit().putString("wp_scene_now", file).remove("wp_scene_next").putLong("wp_shuffle_at", System.currentTimeMillis()).apply()
            setWallpaper(forDark, SHUFFLE_SCENES)
            back()
            prefetchScene()
        }
        scenes.filter { File(dir, it.file).isFile }.randomOrNull()?.let { return begin(it.file) }
        val item = scenes.randomOrNull() ?: return
        downloadVideo(forDark, item, File(dir, item.file), back) { file ->
            prefs.edit().putStringSet("wp_scene_owned", sceneOwned() + file.name).apply()
            begin(file.name)
        }
    }

    /** Scenes the shuffle downloaded itself: only these are ever deleted by it. */
    private fun sceneOwned() = prefs.getStringSet("wp_scene_owned", emptySet()).orEmpty()

    private var sceneFetch: AtomicBoolean? = null

    /** The next scene, downloaded in the background (its own thread: a video takes a while). Skipped when space is short. */
    private fun prefetchScene() {
        if (currentWallpaper() != SHUFFLE_SCENES || sceneFetch != null) return
        val dir = wallpaperDir() ?: return
        if (prefs.getString("wp_scene_next", null)?.let { File(dir, it).isFile } == true) return
        val now = prefs.getString("wp_scene_now", null)
        val item = videoScenes(this).filter { it.file != now }.randomOrNull() ?: return
        val file = File(dir, item.file)
        if (file.isFile) return prefs.edit().putString("wp_scene_next", item.file).apply()
        val cancelled = AtomicBoolean(false)
        sceneFetch = cancelled
        Thread {
            // A failure (no network, no space, too big) leaves a partial file behind nowhere: downloadVideoScene deletes it.
            val ok = downloadVideoScene(item, file, cancelled) {}
            ui.post {
                sceneFetch = null
                if (!ok || isDestroyed) return@post
                if (currentWallpaper() != SHUFFLE_SCENES) return@post file.delete().let {}
                prefs.edit().putString("wp_scene_next", item.file).putStringSet("wp_scene_owned", sceneOwned() + item.file).apply()
                if (System.currentTimeMillis() - prefs.getLong("wp_shuffle_at", 0) >= photoEvery() * 60_000L) nextShuffle()
            }
        }.start()
    }

    /** A shuffle moves on: to the next photo of the round, or to the scene waiting on disk (else it stays as it is). */
    private fun nextShuffle() {
        val now = System.currentTimeMillis()
        when (currentWallpaper()) {
            SHUFFLE_PHOTOS -> {
                val round = prefs.getString("wp_shuffle_round", "").orEmpty().split('/').filter { it.isNotEmpty() }
                val (next, rest) = ShufflePick.next(sentPhotos(), round, prefs.getString("wp_shuffle_now", null))
                prefs.edit().putString("wp_shuffle_now", next).putString("wp_shuffle_round", rest.joinToString("/")).putLong("wp_shuffle_at", now).apply()
                loadWallpaper() // the photo showing stays until the next one is decoded, then they crossfade
            }
            SHUFFLE_SCENES -> {
                val dir = wallpaperDir() ?: return
                val next = prefs.getString("wp_scene_next", null)?.takeIf { File(dir, it).isFile } ?: return prefetchScene()
                val old = prefs.getString("wp_scene_now", null)
                prefs.edit().putString("wp_scene_now", next).remove("wp_scene_next").putLong("wp_shuffle_at", now).apply()
                loadWallpaper()
                // The outgoing scene goes once the new one plays, then the one after is fetched.
                ui.postDelayed({
                    old?.takeIf { it != prefs.getString("wp_scene_now", null) }?.let { dropShuffleScene(dir, it) }
                    prefetchScene()
                }, 15_000)
            }
        }
    }

    /** Deletes a scene the shuffle downloaded, unless something else uses it (the screensaver, the other theme). */
    private fun dropShuffleScene(dir: File, name: String) {
        if (name !in sceneOwned()) return
        val inUse = "video:$name".let { it == prefs.getString("wp_light", null) || it == prefs.getString("wp_dark", null) } ||
            (aerialScreensaverOn() && aerialScenes(this).any { it.file == name })
        if (!inUse) File(dir, name).delete()
        prefs.edit().putStringSet("wp_scene_owned", sceneOwned() - name).apply()
    }

    /** "Photo by … on Unsplash" under the weather while an Unsplash photo is the wallpaper, as Unsplash asks. */
    private fun updateCredit() {
        val author = prefs.getString("unsplash_author", null)?.takeIf { Unsplash.isChoice(currentWallpaper()) && Unsplash.file(this).isFile }
        val v = findViewById<TextView>(R.id.featured)
        v.text = author?.let { getString(R.string.unsplash_credit, it) }.orEmpty()
        v.visibility = if (author == null) View.GONE else View.VISIBLE
    }

    // ---------- service keys (Unsplash, Seerr) ----------

    /**
     * A service the user brings their own key (and address) for. [hints] name the form's fields on the TV; [apply]
     * checks and saves the values (null removes them) off the UI thread, and returns what went wrong, or null;
     * [removed] is where the page goes once they are removed.
     */
    private class Credentials(
        val title: String, val help: String, val crumb: String, val form: KeyForm, val hints: List<String>,
        val invalid: String, val remove: String, val saved: () -> Map<String, String>?,
        val apply: (Map<String, String>?) -> String?, val removed: () -> Unit,
    )

    /** A service's key page: a field for each value, then Done, Send from phone, and Remove once set. */
    private fun credentials(spec: Credentials, received: Map<String, String>? = null, back: () -> Unit, done: () -> Unit = back) {
        val configured = spec.saved() != null
        val start = received ?: spec.saved().orEmpty()
        lateinit var fields: List<EditText>
        fun values() = spec.form.fields.zip(fields).associate { (f, e) -> f.name to e.text.toString().trim() }
        fun save(values: Map<String, String>?) {
            if (!fields[0].isEnabled) return
            if (values != null) spec.form.fields.zip(fields).firstOrNull { (f, _) -> !f.valid(values.getValue(f.name)) }?.let { (_, e) ->
                e.requestFocus()
                e.error = spec.invalid
                return
            }
            fields.forEach { it.isEnabled = false }
            web.execute {
                val error = spec.apply(values)
                ui.post {
                    if (isDestroyed || !fields[0].isAttachedToWindow) return@post
                    if (error == null) {
                        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(fields[0].windowToken, 0)
                        if (values == null) spec.removed() else done()
                    } else {
                        fields.forEach { it.isEnabled = true }
                        fields[0].requestFocus()
                        fields[0].error = error
                    }
                }
            }
        }
        fields = spec.form.fields.mapIndexed { i, f ->
            val last = i == spec.form.fields.lastIndex
            textField(start[f.name].orEmpty(), spec.hints[i],
                when (f.kind) {
                    KeyKind.SECRET -> InputType.TYPE_TEXT_VARIATION_PASSWORD
                    KeyKind.ADDRESS -> InputType.TYPE_TEXT_VARIATION_URI
                    KeyKind.TEXT -> InputType.TYPE_TEXT_VARIATION_NORMAL
                },
                if (last) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT) { if (last) save(values()) }.apply {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                isSaveEnabled = false
            }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(pageNote(spec.help, 5))
            fields.forEach { addView(it.parent as View) }
        }
        val rows = listOfNotNull(
            page(getString(R.string.done)) { save(values()) },
            page(getString(R.string.key_from_phone)) { if (fields[0].isEnabled) credentialsFromPhone(spec, values(), back, done) },
            if (configured) page(spec.remove) { save(null) } else null,
        )
        showPage(spec.title, rows, top = top, crumb = spec.crumb, back = back)
        fields.zipWithNext { a, b -> a.nextFocusDownId = b.id; b.nextFocusUpId = a.id }
        settingsList.getChildAt(1).nextFocusUpId = fields.last().id
        fields.last().nextFocusDownId = settingsList.getChildAt(1).id
        if (received == null) fields[0].requestFocus()
    }

    /** The phone form: a QR code for a one-use page on the TV, whose values come back into the key page. */
    private fun credentialsFromPhone(spec: Credentials, typed: Map<String, String>, back: () -> Unit, done: () -> Unit) {
        val ip = lanAddress() ?: return toast(getString(R.string.connect_network))
        val address = java.net.InetAddress.getByName(ip)
        if (!address.isSiteLocalAddress) return toast(getString(R.string.connect_network))
        val active = AtomicBoolean(true)
        val transfer = try {
            KeyTransfer(address, spec.form) { values ->
                ui.post { if (!isDestroyed && active.get()) credentials(spec, values, back, done) }
            }
        } catch (_: IOException) {
            return toast(getString(R.string.key_phone_unavailable))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(context).apply {
                setImageBitmap(qrBitmap(transfer.url, dp(190), rounded = true))
                contentDescription = getString(R.string.key_from_phone)
            }, LinearLayout.LayoutParams(dp(190), dp(190)))
            addView(pageNote(getString(R.string.key_scan), 4).apply { setPadding(paddingLeft, dp(10), paddingRight, dp(6)) })
        }
        val cancel = { credentials(spec, typed, back, done) }
        showPage(getString(R.string.key_from_phone), listOf(page(getString(R.string.cancel), action = cancel)),
            top = top, crumb = spec.title, back = cancel)
        pageExit = {
            active.set(false)
            transfer.stop()
        }
    }

    /** Unsplash's access key. Back goes to [back]; a key that Unsplash accepts goes on to [done]; removing it, to the wallpaper page. */
    private fun configureUnsplash(back: () -> Unit, done: () -> Unit = back) = credentials(Credentials(
        getString(R.string.unsplash_access_key), getString(R.string.unsplash_help), getString(R.string.unsplash), Unsplash.form,
        listOf(getString(R.string.unsplash_key)), getString(R.string.unsplash_key_invalid), getString(R.string.unsplash_turn_off),
        saved = { Unsplash.key(this)?.let { mapOf("key" to it) } },
        apply = { values ->
            try {
                values?.getValue("key")?.let(Unsplash::check)
                Unsplash.saveKey(this, values?.getValue("key"))
                ui.post { unsplashTopics = null; unsplashPages.clear() }
                null
            } catch (e: Unsplash.Refused) {
                getString(if (e.limited) R.string.unsplash_limited else R.string.unsplash_key_invalid)
            } catch (_: Exception) {
                getString(R.string.unsplash_key_error)
            }
        },
        removed = { pickWallpaper(dark, getString(R.string.unsplash)) },
    ), back = back, done = done)

    /** Seerr's address and API key, for Rotten Tomatoes scores on show cards (see Seerr). */
    private fun configureSeerr(back: () -> Unit) = credentials(Credentials(
        getString(R.string.seerr), getString(R.string.seerr_help), getString(R.string.bottom_row), Seerr.form,
        listOf(getString(R.string.seerr_url), getString(R.string.seerr_key)), getString(R.string.seerr_invalid), getString(R.string.seerr_remove),
        saved = { Seerr.config(this)?.let { mapOf("url" to it.url, "key" to it.key) } },
        apply = { values ->
            try {
                val config = values?.let { Seerr.Config(it.getValue("url"), it.getValue("key")) }
                config?.let(Seerr::check)
                Seerr.save(this, config)
                ui.post { trend = emptyList(); trendAt = 0L; refreshWatchNext() } // another server: its own trending
                null
            } catch (_: Seerr.Refused) {
                getString(R.string.seerr_refused)
            } catch (_: Exception) {
                getString(R.string.seerr_unreachable)
            }
        },
        removed = back,
    ), back = back)

    // ---------- folder wallpapers ----------

    private var afterPhotoAccess: (() -> Unit)? = null // what asked, while Android's permission prompt is up
    private val deck = ArrayDeque<Long>() // photos not shown yet this round; io thread only

    private fun photoKey(forDark: Boolean = dark) = "wp_photo_light"
    private fun photoAtKey(forDark: Boolean = dark) = "wp_photo_at_light"
    private fun photoEvery() = prefs.getInt("wp_every", 30).takeIf { it in PHOTO_EVERY } ?: 30

    private fun scheduleWallpaperTick() {
        ui.removeCallbacks(wallpaperTick)
        ui.post(wallpaperTick)
    }

    private fun pickPhotoEvery(back: () -> Unit = { pickWallpaper(dark, getString(R.string.folder_photo_changes)) }) {
        val rows = PHOTO_EVERY.map { (minutes, name) ->
            page(getString(name), if (minutes == photoEvery()) CHOSEN else "") {
                prefs.edit().putInt("wp_every", minutes).apply()
                scheduleWallpaperTick()
                back()
            }
        }
        val scenes = currentWallpaper() == SHUFFLE_SCENES
        val styles = PHOTO_EVERY.keys.map { m -> RowStyle(sub = getString(R.string.every_recommended_scenes).takeIf { scenes && m == 1440 }) }
        showPage(getString(R.string.folder_photo_changes), rows, PHOTO_EVERY.keys.indexOf(photoEvery()), styles = styles, back = back)
    }

    // ---------- remote keys ----------
    // Settings > Remote keys: press a key on the remote to pick it, then choose what it does. The work is done by
    // the Home key service (see Remap), which is why the page asks for it to be on.

    private fun keysSummary() = Remap.all(this).size.let { if (it == 0) getString(R.string.key_unset) else resources.getQuantityString(R.plurals.n_keys, it, it) }

    private fun pickKeys(focus: Int = 0) {
        val keys = Remap.all(this).entries.toList()
        showPage(getString(R.string.section_keys),
            listOf(page(getString(R.string.key_add)) { learnKey() }) + keys.map { (id, e) ->
                page(Remap.name(this, id), Remap.describe(this, e.short.ifEmpty { e.long })) { keyPage(id) }
            }, focus) { renderSettings(R.string.section_keys) }
    }

    /** Waits for the next key press (Back and the arrows are left alone so the page can always be left). */
    private fun learnKey() {
        if (HomeOverride.running == null) return Toast.makeText(this, getString(R.string.home_on_hint), Toast.LENGTH_LONG).show()
        val hint = pageNote(getString(R.string.key_press_prompt), 5)
        Remap.learn = { e ->
            val id = Remap.id(e) // read now: the framework recycles the event as soon as the service returns
            ui.post { Remap.learn = null; keyPage(id) }
        }
        showPage(getString(R.string.key_add), emptyList(), top = hint) { Remap.learn = null; pickKeys() }
        pageExit = { Remap.learn = null }
    }

    private fun keyPage(id: String, focus: Int = 0) {
        val e = Remap.all(this)[id] ?: Remap.Entry("", "")
        showPage(Remap.name(this, id), listOf(
            page(getString(R.string.key_short), Remap.describe(this, e.short)) { pickAction(id, false) },
            page(getString(R.string.key_long), Remap.describe(this, e.long)) { pickAction(id, true) },
            page(getString(R.string.key_remove)) { Remap.put(this, id, "", ""); pickKeys() },
        ), focus) { pickKeys() }
    }

    /** Saves [action] as what [id] does on a press (or a hold) and returns to the key's page. */
    private fun setAction(id: String, hold: Boolean, action: String) {
        val e = Remap.all(this)[id] ?: Remap.Entry("", "")
        if (hold) Remap.put(this, id, e.short, action) else Remap.put(this, id, action, e.long)
        keyPage(id, if (hold) 1 else 0)
    }

    private fun pickAction(id: String, hold: Boolean) {
        val e = Remap.all(this)[id] ?: Remap.Entry("", "")
        val now = if (hold) e.long else e.short
        fun row(action: String, name: String) = page(name, if (action == now) CHOSEN else "") { setAction(id, hold, action) }
        val rows = listOf(
            row("", getString(R.string.key_unset)),
            row("none", getString(R.string.key_block)),
            page(getString(R.string.key_open_app), if (now.startsWith("app:") || now.startsWith("hdmi:")) Remap.describe(this, now) else "") {
                pickApp(id, hold, now)
            },
        ) + Remap.MEDIA.map { (k, v) -> row("media:$k", getString(v.second)) } +
            Remap.SYS.map { (k, v) -> row("sys:$k", getString(v.second)) } +
            Remap.OPEN.map { (k, v) -> row("open:$k", getString(v.second)) }
        showPage(getString(if (hold) R.string.key_long else R.string.key_short), rows) { keyPage(id, if (hold) 1 else 0) }
    }

    private fun pickApp(id: String, hold: Boolean, now: String) {
        // Every input counts, with or without a signal: sortedApps() has only the ones pinned to the row.
        showPage(getString(R.string.key_open_app), (sources + sortedApps().filter { !it.pkg.startsWith(HDMI) }).map { a ->
            val action = if (a.pkg.startsWith(HDMI)) "hdmi:" + a.pkg.removePrefix(HDMI) else "app:" + a.pkg
            page(a.label, if (action == now) CHOSEN else "") { setAction(id, hold, action) }
        }) { pickAction(id, hold) }
    }

    /** While the home screen shows, a folder wallpaper moves on to its next photo when its time is up. */
    private val wallpaperTick = object : Runnable {
        override fun run() {
            if (currentWallpaper() == Bing.CHOICE) {
                Bing.refresh(applicationContext, prefs)
                ui.postDelayed(this, 60_000L)
                return
            }
            val every = photoEvery() * 60_000L
            val choice = currentWallpaper()
            val unsplash = choice.startsWith(Unsplash.TOPIC)
            val shuffle = choice == SHUFFLE_PHOTOS || choice == SHUFFLE_SCENES
            if (!unsplash && !shuffle) return
            val wait = prefs.getLong(if (unsplash) "wp_unsplash_at" else "wp_shuffle_at", 0) + every - System.currentTimeMillis()
            if (wait <= 0) { if (unsplash) nextUnsplash() else nextShuffle() }
            // Whatever comes next is fetched now, so it is on the TV well before its turn.
            if (unsplash) prefetchUnsplash() else if (choice == SHUFFLE_SCENES) prefetchScene()
            ui.postDelayed(this, if (wait <= 0) every else wait)
        }
    }

    private fun nextPhoto() {
        val previous = prefs.getLong(photoKey(), -1)
        prefs.edit().remove(photoKey()).putLong("wp_previous_photo", previous).putLong(photoAtKey(), System.currentTimeMillis()).apply()
        loadWallpaper()
    }

    /** The folder's photo on show now, or the next one in this round's shuffle. Runs on the io thread. */
    private fun folderPhoto(choice: String): Long? {
        val ids = folderPhotos(contentResolver, choice)
        val selected = savedPhotoSelection()
        val eligible = if (selected.isEmpty()) ids else ids.filter { it in selected }
        val saved = prefs.getLong(photoKey(), -1).takeIf { it >= 0 }
        val previous = prefs.getLong("wp_previous_photo", -1)
        val picked = pickFolderPhoto(eligible, saved, deck, previous)
        if (picked != null) deck.remove(picked)
        return picked
    }

    /** Every folder with photos in it, internal storage and USB drives alike: (bucket id, name, photo count). */
    private fun photoFolders(): List<Triple<String, String, Int>> {
        val found = LinkedHashMap<String, Pair<String, Int>>()
        contentResolver.query(PHOTOS, arrayOf(MediaStore.Images.Media.BUCKET_ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME),
            null, null, "${MediaStore.Images.Media.BUCKET_DISPLAY_NAME} COLLATE NOCASE")?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                found[id] = (c.getString(1) ?: "Photos") to (found[id]?.second ?: 0) + 1
            }
        }
        return found.map { (id, v) -> Triple(id, v.first, v.second) }
    }

    private fun savedPhotoSelection(): Set<Long> =
        prefs.getStringSet("wp_selected_photos", emptySet()).orEmpty().mapNotNullTo(mutableSetOf()) { it.toLongOrNull() }

    private fun decodeMediaPhoto(id: Long, allowUhd: Boolean = false): Bitmap? {
        val uri = ContentUris.withAppendedId(PHOTOS, id)
        return fitWallpaper(allowUhd) { contentResolver.openInputStream(uri) ?: throw IOException("gone: $uri") }
    }

    private fun mediaPhotoThumb(id: Long, big: Boolean): Bitmap? {
        val uri = ContentUris.withAppendedId(PHOTOS, id)
        val size = if (big) android.util.Size(dp(186), dp(105)) else android.util.Size(dp(112), dp(68))
        if (Build.VERSION.SDK_INT >= 29) return contentResolver.loadThumbnail(uri, size, null)
        @Suppress("DEPRECATION")
        return MediaStore.Images.Thumbnails.getThumbnail(contentResolver, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
    }

    /** Folders page for wallpapers and the screensaver; [onPick] gets "folder:<bucket id>:<name>". */
    private fun pickFolder(back: () -> Unit, onPick: (String) -> Unit) {
        if (checkSelfPermission(READ_PHOTOS) != PackageManager.PERMISSION_GRANTED) {
            afterPhotoAccess = { pickFolder(back, onPick) }
            return requestPermissions(arrayOf(READ_PHOTOS), MEDIA_REQUEST)
        }
        val folders = photoFolders()
        if (folders.isEmpty()) {
            return toast(getString(R.string.no_photos), long = true)
        }
        val rows = folders.map { (id, name, n) ->
            page(name, resources.getQuantityString(R.plurals.photo_count, n, n)) { onPick("folder:$id:$name") }
        }
        showPage(getString(R.string.choose_folder), rows, back = back)
    }

    private fun removeWallpaper(own: List<Pair<String, String>>, forDark: Boolean, focus: Int = 0) {
        val back = { pickUploads(forDark, getString(R.string.remove_photo_row)) }
        showPage(getString(R.string.remove_photo_title), own.mapIndexed { index, (name, choice) ->
            page(name) {
                showPage(getString(R.string.delete_photo, name), listOf(
                    page(getString(R.string.cancel)) { removeWallpaper(own, forDark, index) },
                    page(getString(R.string.delete)) {
                        File(wallpaperDir(), choice.removePrefix("file:")).delete()
                        // A theme showing it falls back to its default.
                        prefs.edit().apply {
                            if (prefs.getString("wp_light", null) == choice) remove("wp_light")
                            if (prefs.getString("wp_dark", null) == choice) remove("wp_dark")
                        }.apply()
                        loadWallpaper()
                        back()
                    },
                )) { removeWallpaper(own, forDark, index) }
            }
        }, focus, back = back)
    }

    private var upload: UploadServer? = null

    /**
     * "Add from phone": a QR code for a page served from this TV. The phone posts a photo, we turn it into a
     * wallpaper and show it at once. The server runs only while this panel is open.
     */
    /** Add from phone: one QR page that takes a photo (set at once) or an MP4 video (previewed first). */
    private fun uploadWallpaper(forDark: Boolean, applyPhoto: Boolean = true, back: () -> Unit) {
        val ip = lanAddress() ?: return toast(getString(R.string.connect_network), long = true)
        val dir = wallpaperDir() ?: return
        val active = AtomicBoolean(true)
        val status = label(getString(R.string.waiting_photo), 14f).apply { gravity = Gravity.CENTER; maxLines = 2 }
        val server = try {
            UploadServer(File.createTempFile("upload-", ".tmp", cacheDir)) { file, video ->
                if (!active.get()) return@UploadServer null
                val saved = (if (video) importVideoWallpaper(file, dir) else importWallpaper(file, dir)) ?: return@UploadServer null
                ui.post {
                    if (isDestroyed || !active.get()) { saved.delete(); return@post }
                    if (video) {
                        status.text = getString(R.string.video_added, saved.nameWithoutExtension)
                        previewVideo(forDark, saved) { uploadWallpaper(forDark, applyPhoto, back) }
                    } else {
                        if (applyPhoto) setWallpaper(forDark, "file:${saved.name}")
                        status.text = getString(R.string.photo_added, saved.nameWithoutExtension)
                    }
                }
                saved.nameWithoutExtension
            }
        } catch (e: IOException) {
            return toast(getString(R.string.upload_failed), long = true)
        }
        upload = server
        val url = "http://$ip:${server.port}/${server.code}"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(4), 0, dp(12))
            addView(ImageView(this@MainActivity).apply { setImageBitmap(qrBitmap(url, dp(200))) })
            addView(label(url, 14f).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(4)) })
            addView(label(getString(R.string.scan_hint), 12f).apply {
                gravity = Gravity.CENTER
                alpha = 0.6f
                maxLines = 3
            })
            addView(status.apply { setPadding(0, dp(12), 0, 0) })
        }
        showPage(getString(R.string.add_from_your_phone), listOf(page(getString(R.string.done), action = back)), top = box, back = back)
        pageExit = {
            active.set(false)
            server.stop()
            if (upload === server) upload = null
        }
    }

    /** The TV's own address on the home network (IPv4: easy to read and type). */
    private fun lanAddress(): String? {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }

    /** Whole pixels per module and at least four clear modules around the code. */
    private fun qrBitmap(text: String, maxPx: Int, rounded: Boolean = false): Bitmap {
        val (m, fixed) = Qr.symbol(text)
        val margin = if (rounded) 6 else 4
        val n = m.size + margin * 2
        val px = maxOf(1, maxPx / n)
        val size = n * px
        val bmp = Bitmap.createBitmap(size, size, if (rounded) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (rounded) {
            paint.color = 0xFFF4F8FF.toInt()
            val radius = px * 3f
            canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), radius, radius, paint)
            paint.color = 0xFF0D2540.toInt()
        } else {
            canvas.drawColor(Color.WHITE)
            paint.color = Color.BLACK
        }
        for (r in m.indices) for (c in m.indices) if (m[r][c]) {
            val x = ((c + margin) * px).toFloat()
            val y = ((r + margin) * px).toFloat()
            if (rounded && !fixed[r][c]) {
                val radius = px * .28f
                canvas.drawRoundRect(x, y, x + px, y + px, radius, radius, paint)
            } else {
                canvas.drawRect(x, y, x + px, y + px, paint)
            }
        }
        return bmp
    }

    // ---------- launcher settings panel (top-bar button; the Settings tile is Android's) ----------

    internal val settingsScrim by lazy { findViewById<View>(R.id.settingsScrim) }
    internal val settingsList by lazy { findViewById<LinearLayout>(R.id.settingsList) }

    internal fun openLauncherSettings(at: Int = lastSettings) {
        showPanel()
        renderSettings(at)
    }

    internal fun showPanel() {
        panelFrom = currentFocus
        // Dark: true black, set apart from the home screen by a hairline on its left edge.
        showPanelGlass()
        findViewById<TextView>(R.id.settingsTitle).apply { setTextColor(focusInk()); panelShadow() }
        for (id in listOf(R.id.settingsHelp)) findViewById<TextView>(id).apply { setTextColor(valueInk()); panelShadow() }
        settingsScrim.background = spotlight.apply { reset() }
        pages.clear()
        settingsScrim.visibility = View.VISIBLE
        homeFocusable(false)
    }

    /** The panel is frosted glass over the wallpaper when Glass is on, and the plain surface otherwise. */
    private fun showPanelGlass() {
        val panel = findViewById<GlassBox>(R.id.settingsPanel)
        if (glassActive()) {
            panel.background = null
            panel.setWillNotDraw(false)
            styleGlass(panel.glass, dp(22).toFloat(), flatRight = true)
        } else {
            panel.setWillNotDraw(true)
            panel.background = if (!dark) ColorDrawable(0xFFF7F8FA.toInt())
                else LayerDrawable(arrayOf(ColorDrawable(DARK_BG), ColorDrawable(PANEL_EDGE))).apply {
                    setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL)
                    setLayerWidth(1, 1)
                }
        }
        panel.invalidate()
        if (settingsScrim.background === spotlight) spotlight.invalidateSelf()
        settingsScrim.invalidate()
    }

    /** The TV's own home screen besides Plume, Google TV's or Android TV's first; null when there is none. */
    private fun stockHome(): android.content.pm.ActivityInfo? {
        val homes = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo }
            // Google TV's setup also answers Home, as a recovery screen: never the one to open.
            .filter { it.packageName != packageName && !it.packageName.contains("setup", ignoreCase = true) }
        return homes.firstOrNull { it.packageName == HomeWatch.GOOGLE_TV || it.packageName == HomeWatch.ANDROID_TV } ?: homes.firstOrNull()
    }

    /** Settings → Open the TV's home: shows it until an app is opened there, or Home brings Plume back. */
    private fun openStockHome() {
        val home = stockHome() ?: return
        closeLauncherSettings()
        HomeOverride.running?.visitStock() // or the Home service covers it again at once
        try {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClassName(home.packageName, home.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            HomeOverride.running?.endStockVisit()
            android.util.Log.w("Plume", "stock home failed ($e)")
            toast(getString(R.string.stock_home_failed))
        }
    }

    internal fun closeLauncherSettings() {
        val updateTheme = wallpaperPickerOpen() && wantDark() != dark
        finishPhotoPreview(false, returnToPicker = false)
        wallPreview = null
        settingsScrim.animate().cancel()
        settingsScrim.alpha = 1f
        pageExit?.invoke()
        pageExit = null
        pageBack = null
        settingsScrim.visibility = View.GONE
        // Scenes tried while settings were open stay until they close, so comparing them never downloads one twice.
        wallpaperDir()?.let { dir -> io.execute { cleanUnusedVideoWallpapers(dir) } }
        homeFocusable(allApps.visibility != View.VISIBLE) // the PIN can open over All apps
        (panelFrom?.takeIf { it.isAttachedToWindow && it.isShown } ?: topFocus()).requestFocus()
        panelFrom = null
        if (updateTheme) recreate()
    }

    private var panelFrom: View? = null // focus to go back to when the panel closes

    /**
     * Plume settings, as a short list of sections that each open a page. [at] is the string id of the row to
     * focus: a row inside a section opens that section on it; a section or a top-level row focuses it in the
     * main list. Rows are found by name, so adding one never moves the others.
     */
    private fun renderSettings(at: Int = 0) {
        applyTopBar()
        val theme = prefs.getString("theme", "light")!!
        val sort = prefs.getString("sort", "manual")!!
        val hidden = prefs.getStringSet("hidden_watch", emptySet())!!.size
        val weather = prefs.getString("weather", "off")!!
        val unit = if (weather == "off") prefs.getString("wx_unit", "c")!! else weather
        val rowHidden = rowHiddenSet().let { set -> apps.count { !inRow(it.pkg, set, it.extra) } }
        val chFlip = prefs.getStringSet("ch_flip", emptySet())!!
        val channelsOn = (if (WATCH_NEXT in chFlip) 0 else 1) + appChannels().distinctBy { (_, p, n) -> channelKey(p, n) }.count { (_, p, n) -> channelOn(n, channelKey(p, n), chFlip, channelsAllOn()) }
        val names = rowNames()
        // Rows with more than two values also step back with Left; two-value rows flip either way.
        val steps = mutableMapOf<Int, (Int) -> Unit>(
            R.string.clock_size to { d ->
                prefs.edit().putString("clock_size", CLOCK_SIZES.keys.toList().step(clockSize(), d).toString()).apply()
                findViewById<TextView>(R.id.clock).textSize = clockSize().toFloat()
                findViewById<View>(R.id.clock).post { fitInk() } // the clock now covers other pixels
                renderSettings(R.string.clock_size)
            },
            R.string.clock_style to { d ->
                prefs.edit().putString("clock_style", CLOCK_STYLES.keys.toList().step(prefs.getString("clock_style", "light")!!, d)).apply()
                findViewById<TextView>(R.id.clock).typeface = clockFace()
                findViewById<View>(R.id.clock).post { fitInk() } // the clock now covers other pixels
                renderSettings(R.string.clock_style)
            },
            R.string.icon_style to { d ->
                prefs.edit().putString("icon_style", ICON_STYLES.keys.toList().step(iconStyle(), d)).apply()
                renderApps()
                renderSettings(R.string.icon_style)
            },
            R.string.theme to { d ->
                prefs.edit().putString("theme", THEMES.step(theme, d)).putBoolean("reopen_settings", true).apply()
                recreate() // colours are applied once per activity; reopen the panel after
            },
            R.string.row_size to { d ->
                prefs.edit().putString("row_size", ROW_SIZES.keys.toList().step(rowSize(), d)).apply()
                renderApps()
                renderSettings(R.string.row_size)
            },
            R.string.row_position to { d ->
                prefs.edit().putString("row_align", ROW_ALIGN.keys.toList().step(rowAlign(), d)).apply()
                alignRow()
                renderSettings(R.string.row_position)
            },
            R.string.app_names to { d ->
                prefs.edit().putString("names", listOf("focus", "always", "never").step(names, d)).apply()
                renderApps()
                renderSettings(R.string.app_names)
            },
            R.string.show_row to { d ->
                prefs.edit().putString("row_show", ROW_SHOW.keys.toList().step(rowShow(), d)).apply()
                placeRow(animate = false)
                renderSettings(R.string.show_row)
            },
            R.string.apps_when_hidden to { _ ->
                prefs.edit().putBoolean("row_drop", !rowDrops()).apply()
                placeRow(animate = false)
                renderSettings(R.string.apps_when_hidden)
            },
            R.string.rt_score to { d ->
                val keys = RT_SCORES.keys.toList()
                prefs.edit().putString("rt_score", keys[(keys.indexOf(rtScore()) + d).mod(keys.size)]).apply()
                redrawCards()
                renderSettings(R.string.rt_score)
            },
            R.string.show_icons to { d ->
                // Off, Monochrome, Colour: Off keeps the colour choice for when the mark comes back.
                val at = (markChoice() + d).mod(3)
                val edit = prefs.edit().putBoolean("cw_marks_off", at == 0)
                if (at > 0) edit.putBoolean("cw_colour", at == 2)
                edit.apply()
                redrawCards() // with the new source icons
                renderSettings(R.string.show_icons)
            },
            R.string.isl_idle to { d ->
                prefs.edit().putLong("isl_idle", CUE_IDLES.step(prefs.getLong("isl_idle", CUE_IDLE_MS), d)).apply()
                isl.show()
                renderSettings(R.string.isl_idle)
            },
            R.string.isl_alert_time to { d ->
                prefs.edit().putLong("isl_alert_ms", CUE_ALERT_TIMES.step(prefs.getLong("isl_alert_ms", CUE_ALERT_MS), d)).apply()
                renderSettings(R.string.isl_alert_time)
            },
            R.string.isl_privacy to { d ->
                prefs.edit().putString("isl_alert_privacy", CUE_PRIVACY.step(prefs.getString("isl_alert_privacy", "app")!!, d)).apply()
                isl.show()
                renderSettings(R.string.isl_privacy)
            },
            R.string.cue_place to { _ ->
                prefs.edit().putString("cue_place", if (cueRight()) "center" else "right").apply()
                applyTopBar()
                renderSettings(R.string.cue_place)
            },
            R.string.glass to { d ->
                prefs.edit().putString("glass_style", GLASS_STYLES.step(glassStyle(), d)?.key ?: "off").apply()
                applyGlass()
                renderSettings(R.string.glass)
            },
        )
        val rows = linkedMapOf<Int, Triple<String, String, () -> Unit>>(
            R.string.theme to Triple(getString(R.string.theme), getString(mapOf("light" to R.string.theme_light, "dark" to R.string.theme_dark, "wallpaper" to R.string.theme_wallpaper, "auto" to R.string.theme_auto)[theme] ?: R.string.theme_light)) {
                steps[R.string.theme]!!(1)
            },
            R.string.wallpaper to Triple(getString(R.string.wallpaper), wallpaperName(currentWallpaper())) { pickWallpaper(dark) },
            R.string.glass to Triple(getString(R.string.glass), getString(glassName())) {
                steps[R.string.glass]!!(1)
            },
            R.string.live_inputs to Triple(getString(R.string.live_inputs), toggle(liveInputs())) {
                prefs.edit().putBoolean("inputs_live", !liveInputs()).apply()
                renderApps()
                renderSettings(R.string.live_inputs)
            },
            R.string.shade_button to Triple(getString(R.string.shade_button), toggle(shadeButtonShown())) {
                if (shadeButtonShown() && !gearOpensShade()) toast(getString(R.string.needs_settings_key))
                else {
                    prefs.edit().putBoolean("shade_hidden", shadeButtonShown()).apply()
                    applyTopBar()
                    renderSettings(R.string.shade_button)
                }
            },
            R.string.cue_place to Triple(getString(R.string.cue_place), getString(if (cueRight()) R.string.cue_right else R.string.cue_centre)) {
                steps[R.string.cue_place]!!(1)
            },
            R.string.app_animations to Triple(getString(R.string.app_animations), toggle(animationsOn())) {
                prefs.edit().putBoolean("app_anim", !animationsOn()).apply()
                renderSettings(R.string.app_animations)
            },
            R.string.folder_photo_changes to Triple(getString(R.string.folder_photo_changes), getString(PHOTO_EVERY[photoEvery()]!!)) { pickPhotoEvery() },
            R.string.sort_apps to Triple(getString(R.string.sort_apps), if (sort == "manual") getString(R.string.manual) else getString(R.string.most_used)) {
                prefs.edit().putString("sort", if (sort == "manual") "usage" else "manual").apply()
                renderApps()
                renderSettings(R.string.sort_apps)
            },
            R.string.apps_in_row to Triple(getString(R.string.apps_in_row), if (rowHidden == 0) getString(R.string.all) else getString(R.string.n_of_m, apps.size - rowHidden, apps.size)) { pickRowApps() },
            R.string.row_position to Triple(getString(R.string.row_position), getString(ROW_ALIGN[rowAlign()]!!.first)) {
                steps[R.string.row_position]!!(1)
            },
            R.string.app_names to Triple(getString(R.string.app_names), mapOf("focus" to getString(R.string.on_focus), "always" to getString(R.string.always), "never" to getString(R.string.never))[names]!!) {
                steps[R.string.app_names]!!(1)
            },
            R.string.icon_style to Triple(getString(R.string.icon_style), getString(ICON_STYLES.getValue(iconStyle()))) {
                steps[R.string.icon_style]!!(1)
            },
            R.string.icon_pack to Triple(getString(R.string.icon_pack),
                if (prefs.getString("icon_pack", null) == null) getString(R.string.icon_pack_default)
                else iconPack?.label ?: getString(R.string.icon_pack_unavailable)) { pickIconPack() },
            R.string.row_size to Triple(getString(R.string.row_size), getString(ROW_SIZES.getValue(rowSize()).first)) {
                steps[R.string.row_size]!!(1)
            },
            R.string.restore_hidden to Triple(getString(R.string.restore_hidden), if (hidden == 0) getString(R.string.none_hidden) else resources.getQuantityString(R.plurals.show_again, hidden, hidden)) {
                prefs.edit().remove("hidden_watch").apply()
                watchKey = null
                refreshWatchNext()
                renderSettings(R.string.restore_hidden)
            },
            R.string.rt_score to Triple(getString(R.string.rt_score), getString(RT_SCORES.getValue(rtScore()))) {
                // Only reached without Seerr (with it, OK opens the choices): say what it needs.
                toast(getString(R.string.needs_seerr))
            },
            R.string.refresh_home to Triple(getString(R.string.refresh_home), "") { refreshHome() },
            R.string.yt_opener to Triple(getString(R.string.yt_opener), appLabel(this, ytOpener()) ?: ytOpener()) { pickYtOpener() },
            R.string.shows_from to Triple(getString(R.string.shows_from), resources.getQuantityString(R.plurals.rows_on, channelsOn, channelsOn)) { pickShowSources() },
            R.string.show_icons to Triple(getString(R.string.show_icons), getString(listOf(R.string.off, R.string.monochrome, R.string.colour)[markChoice()])) {
                steps[R.string.show_icons]!!(1)
            },
            R.string.show_row to Triple(getString(R.string.show_row), getString(ROW_SHOW.getValue(rowShow()))) { steps[R.string.show_row]!!(1) },
            R.string.cards_rows to Triple(getString(R.string.cards_rows), getString(CARDS_ROWS.getValue(cardsMode()))) { pickCardsRows() },
            R.string.apps_when_hidden to Triple(getString(R.string.apps_when_hidden), getString(if (rowDrops()) R.string.moves_down else R.string.stays_put)) {
                steps[R.string.apps_when_hidden]!!(1)
            },
            R.string.clock_size to Triple(getString(R.string.clock_size), getString(CLOCK_SIZES.getValue(clockSize()))) {
                steps[R.string.clock_size]!!(1)
            },
            R.string.clock_style to Triple(getString(R.string.clock_style), getString(CLOCK_STYLES.getValue(prefs.getString("clock_style", "light")!!))) {
                steps[R.string.clock_style]!!(1)
            },
            R.string.date_format to clockFormatRow(R.string.date_format, ClockFormat.DATE),
            R.string.time_format to clockFormatRow(R.string.time_format, ClockFormat.TIME),
            // "weather" is off/c/f as before; "wx_unit" keeps the unit while it's off.
            R.string.weather to Triple(getString(R.string.weather), toggle(weather != "off")) {
                if (weather == "off") prefs.edit().putString("weather", unit).apply()
                else prefs.edit().putString("wx_unit", weather).putString("weather", "off").apply()
                showWeather()
                ui.removeCallbacks(weatherTick)
                ui.post(weatherTick)
                renderSettings(R.string.weather)
            },
            R.string.weather_units to Triple(getString(R.string.weather_units), if (unit == "f") "°F" else "°C") {
                val next = if (unit == "f") "c" else "f"
                prefs.edit().putString("wx_unit", next).putString("weather", if (weather == "off") "off" else next).apply()
                showWeather()
                renderSettings(R.string.weather_units)
            },
            R.string.weather_location to Triple(getString(R.string.weather_location), if (manualCity()) prefs.getString("geo_city", null) ?: "" else "Automatic") { pickCity() },
            R.string.screensaver to Triple(getString(R.string.screensaver), when {
                downloading -> getString(R.string.downloading_gallery)
                !galleryOn() -> screensaverName()
                aerialScreensaverOn() -> getString(R.string.aerial_views)
                else -> photoScreensaver()?.let { wallpaperName(it) } ?: getString(R.string.gallery)
            }) { pickScreensaver() },
            R.string.test_screensaver to Triple(getString(R.string.test_screensaver), "") { testScreensaver() },
            R.string.screensaver_timing to Triple(getString(R.string.screensaver_timing), screensaverDelayName()) { pickScreensaverDelay() },
            R.string.setup_home to Triple(getString(R.string.setup_home), "") { closeLauncherSettings(); startHomeSetup() },
            R.string.home_button to Triple(getString(R.string.home_button), toggle(homeServiceOn())) { toggleHomeButton() },
            R.string.settings_key to Triple(getString(R.string.settings_key), toggle(prefs.getBoolean(Remap.SETTINGS_KEY, false))) {
                prefs.edit().putBoolean(Remap.SETTINGS_KEY, !prefs.getBoolean(Remap.SETTINGS_KEY, false)).commit()
                HomeOverride.running?.applyKeyFilter() // the service must see the key
                renderSettings(R.string.settings_key)
            },
            R.string.recent_previews to Triple(getString(R.string.recent_previews), toggle(prefs.getBoolean(HomeOverride.RECENT_PREVIEWS, false))) {
                if (prefs.getBoolean(HomeOverride.RECENT_PREVIEWS, false)) {
                    prefs.edit().remove(HomeOverride.RECENT_PREVIEWS).apply()
                    HomeOverride.running?.applyKeyFilter()
                    RecentPreviews.clear(this)
                    renderSettings(R.string.recent_previews)
                } else {
                    homePopup(0, getString(R.string.recent_previews), getString(R.string.recent_previews_disclosure), null,
                        getString(R.string.recent_previews_enable) to {
                            prefs.edit().putBoolean(HomeOverride.RECENT_PREVIEWS, true).apply()
                            HomeOverride.running?.applyKeyFilter()
                            setupDialog?.dismiss()
                            renderSettings(R.string.recent_previews)
                        },
                        getString(R.string.cancel) to { setupDialog?.dismiss() })
                }
            },
            R.string.stock_home to Triple(getString(R.string.stock_home, stockHome()?.loadLabel(packageManager) ?: ""), "›") { openStockHome() },
            R.string.default_launcher to Triple(getString(R.string.default_launcher), if (isDefaultHome()) "Plume" else getString(R.string.press_to_set)) { makeDefaultHome() },
            R.string.updates to Triple(getString(R.string.updates),
                if (notesUnseen()) getString(R.string.whats_new_title, myVersion()) else getString(R.string.version_row, myVersion())) { showUpdates() },
        )
        // Cue's rows: most are switches that take effect at once.
        fun islRow(k: Int, pref: String, def: Boolean = true, after: () -> Unit = {}) = Triple(getString(k), toggle(isl.on(pref, def))) {
            prefs.edit().putBoolean(pref, !isl.on(pref, def)).apply()
            after()
            isl.show()
            renderSettings(k)
        }
        val wxAgain = { CueWeather.stop(); CueWeather.start(this) }
        rows[R.string.isl_on] = islRow(R.string.isl_on, "isl_on") {
            wxAgain()
            CueSports.start(this)
        }
        // Permissions: what the TV allows Plume, each with what depends on it (subs below). OK opens Android's screen for it.
        val allowed = getString(R.string.isl_access_on)
        val secure = checkSelfPermission(WRITE_SECURE) == PackageManager.PERMISSION_GRANTED
        val listings = checkSelfPermission(TV_LISTINGS) == PackageManager.PERMISSION_GRANTED
        rows[R.string.perm_accessibility] = Triple(getString(R.string.perm_accessibility), if (homeServiceOn()) allowed else getString(R.string.isl_access_off)) {
            returnTo(R.string.perm_accessibility)
            openHomeServiceSettings()
        }
        rows[R.string.isl_access] = Triple(getString(R.string.isl_access), accessValue(listenerOn(), listenerScreen())) {
            if (listenerOn() && !hasScreen(listenerScreen())) toast(allowed) else openAccess(listenerScreen(), R.string.isl_access)
        }
        rows[R.string.isl_overlay_access] = Triple(getString(R.string.isl_overlay_access),
            if (overlayBlocked()) getString(R.string.isl_overlay_low) else accessValue(overlayOn(), overlayScreen())) {
            when {
                overlayBlocked() -> toast(getString(R.string.isl_overlay_low))
                overlayOn() && !hasScreen(overlayScreen()) -> toast(allowed)
                else -> openAccess(overlayScreen(), R.string.isl_overlay_access)
            }
        }
        rows[R.string.perm_secure] = Triple(getString(R.string.perm_secure), if (secure) allowed else getString(R.string.isl_access_adb)) {
            if (secure) toast(allowed) else secureSettingsPage()
        }
        rows[R.string.perm_listings] = Triple(getString(R.string.perm_listings), if (listings) allowed else getString(R.string.isl_access_off)) {
            if (listings) toast(allowed) else requestPermissions(arrayOf(TV_LISTINGS), 1)
        }
        val permissionKeys = listOf(R.string.perm_accessibility, R.string.isl_access, R.string.isl_overlay_access, R.string.perm_secure, R.string.perm_listings)
        val missing = permissionKeys.count { rows[it]!!.second != allowed }
        // On only with the access too. Turning it on without access asks for it; onResume undoes a refusal.
        rows[R.string.isl_alert_time] = Triple(getString(R.string.isl_alert_time),
            getString(R.string.isl_seconds, prefs.getLong("isl_alert_ms", CUE_ALERT_MS) / 1000)) { steps[R.string.isl_alert_time]!!(1) }
        rows[R.string.isl_overlay] = Triple(getString(R.string.isl_overlay), toggle(isl.on("isl_overlay", false) && overlayOn())) {
            val on = isl.on("isl_overlay", false) && overlayOn()
            prefs.edit().putBoolean("isl_overlay", !on && !overlayBlocked()).apply()
            when {
                on || overlayOn() -> renderSettings(R.string.isl_overlay)
                overlayBlocked() -> toast(getString(R.string.isl_overlay_low))
                else -> openAccess(overlayScreen(), R.string.isl_overlay)
            }
        }
        rows[R.string.isl_music] = islRow(R.string.isl_music, "isl_music")
        rows[R.string.isl_idle] = Triple(getString(R.string.isl_idle), getString(CUE_IDLE_NAMES[CUE_IDLES.indexOf(prefs.getLong("isl_idle", CUE_IDLE_MS)).coerceAtLeast(0)])) {
            steps[R.string.isl_idle]!!(1)
        }
        rows[R.string.isl_timers] = islRow(R.string.isl_timers, "isl_timers") { controls.refresh() } // off also hides the shade's Timers
        rows[R.string.isl_alerts] = islRow(R.string.isl_alerts, "isl_alerts")
        rows[R.string.isl_privacy] = Triple(getString(R.string.isl_privacy),
            getString(CUE_PRIVACY_NAMES[CUE_PRIVACY.indexOf(prefs.getString("isl_alert_privacy", "app")).coerceAtLeast(0)])) { steps[R.string.isl_privacy]!!(1) }
        rows[R.string.isl_alert_apps] = Triple(getString(R.string.isl_alert_apps), prefs.getStringSet("isl_alert_seen", emptySet())!!.let { seen ->
            val off = prefs.getStringSet("isl_alert_off", emptySet())!!.count { it in seen }
            if (seen.isEmpty()) "" else if (off == 0) getString(R.string.all_on) else getString(R.string.n_off, off)
        }) { pickAlertApps() }
        rows[R.string.isl_sports] = islRow(R.string.isl_sports, "isl_sports") { CueSports.start(this) }
        // Everything about games on one page: the picks, where to pick them, your teams and how many fit.
        rows[R.string.isl_games] = Triple(getString(R.string.isl_games), CueSports.pinned(this).size.let { if (it == 0) "›" else getString(R.string.isl_n_pinned, it) }) { pickGames() }
        rows[R.string.isl_wx_rain_row] = islRow(R.string.isl_wx_rain_row, "isl_wx_rain", def = false, after = wxAgain)
        for (k in listOf(R.string.sort_apps, R.string.weather_units)) steps[k] = { rows[k]!!.third() }
        val on = { b: Boolean -> getString(if (b) R.string.on else R.string.off) }
        // Cue's groups: a row on the Cue page each, opening the group's page, which starts with its switch.
        val cueGroups = listOf(
            Triple(R.string.isl_alerts_page, R.string.isl_alerts, listOf(R.string.isl_alerts) +
                if (isl.on("isl_alerts")) listOf(R.string.isl_privacy, R.string.isl_alert_apps, R.string.isl_overlay, R.string.isl_alert_time) else emptyList()),
            Triple(R.string.isl_music_page, R.string.isl_music, listOfNotNull(R.string.isl_music, R.string.isl_idle.takeIf { isl.on("isl_music") })),
            Triple(R.string.isl_sports_page, R.string.isl_sports, listOfNotNull(R.string.isl_sports, R.string.isl_games.takeIf { isl.on("isl_sports") })),
        )
        for ((group, first, _) in cueGroups) rows[group] = Triple(getString(first), "${on(rows[first]!!.second == TOGGLE_ON)}  ›") { renderSettings(first) }
        // Clock & Weather is a page inside Appearance, opened from its row there.
        val clockValue = if (weather == "off") on(false) else "${rows[R.string.weather_units]!!.second} · ${prefs.getString("geo_city", null) ?: rows[R.string.weather_location]!!.second}"
        rows[R.string.section_clock_weather] = page(getString(R.string.section_clock_weather), "$clockValue  ›") { renderSettings(R.string.clock_style) }
        // A group page's crumb is its parent, and Back lands on its row there.
        val groupParent = mapOf(R.string.section_clock_weather to R.string.section_style)
        val groupRow = cueGroups.associate { (group, first, _) -> first to group } + (R.string.section_clock_weather to R.string.section_clock_weather)
        // A feature that lacks a permission says so under its name.
        val needsListener = !listenerOn()
        // Appearance's first row: the wallpaper, its name under it and its picture at the end.
        val wall = currentWallpaper()
        rows[WALLPAPER_CARD] = page(getString(R.string.wallpaper)) { pickWallpaper(dark) }
        val subs = mapOf(
            WALLPAPER_CARD to wallpaperName(wall),
            R.string.isl_alerts_page to getString(R.string.needs_listener).takeIf { needsListener && isl.on("isl_alerts") },
            R.string.isl_alerts to getString(R.string.needs_listener).takeIf { needsListener && isl.on("isl_alerts") },
            R.string.isl_music_page to getString(R.string.needs_listener).takeIf { needsListener && isl.on("isl_music") },
            R.string.isl_music to getString(R.string.needs_listener).takeIf { needsListener && isl.on("isl_music") },
            R.string.isl_overlay to (if (!isl.on("isl_overlay", false)) null else when {
                overlayBlocked() -> getString(R.string.isl_overlay_low)
                !overlayOn() -> getString(R.string.needs_overlay)
                !homeServiceOn() -> getString(R.string.needs_home)
                else -> null
            }),
            R.string.shade_button to getString(R.string.needs_settings_key).takeIf { !gearOpensShade() },
            R.string.rt_score to getString(R.string.needs_seerr).takeIf { Seerr.config(this) == null },
            R.string.perm_accessibility to getString(R.string.perm_accessibility_uses),
            R.string.isl_access to getString(R.string.perm_notifications_uses),
            R.string.isl_overlay_access to getString(R.string.perm_overlay_uses),
            R.string.perm_secure to getString(R.string.perm_secure_uses),
            R.string.perm_listings to getString(R.string.perm_listings_uses),
            R.string.updates to rows[R.string.updates]!!.second,
        )
        // Advanced: what is opened rarely.
        rows[R.string.backup] = page(getString(R.string.backup), "›") { showBackup() }
        rows[R.string.updates] = rows[R.string.updates]!!.let { (t, _, a) -> page(t, "›", a) }
        rows[R.string.experiments] = Triple(getString(R.string.experiments), toggle(prefs.getBoolean("experiments", false))) {
            prefs.edit().putBoolean("experiments", !prefs.getBoolean("experiments", false)).apply()
            renderSettings(R.string.experiments)
        }
        rows[R.string.preview_home_setup] = page(getString(R.string.preview_home_setup)) { closeLauncherSettings(); previewHomeSetup() }
        val debug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        rows[R.string.section_keys] = page(getString(R.string.section_keys), "${keysSummary()}  ›") { pickKeys() }
        // Home Assistant: its server, then the devices the control center shows.
        val haServer = HomeAssistant.config(this)?.let { Uri.parse(it.url).host ?: it.url }
        val haDevices = HomeAssistant.devices(this).size
        rows[R.string.ha_server] = page(getString(R.string.ha_server), "${haServer ?: getString(R.string.ha_not_set_up)}  ›") {
            configureHomeAssistant { renderSettings(R.string.ha_server) }
        }
        rows[R.string.ha_devices] = page(getString(R.string.ha_devices),
            "${if (haDevices == 0) getString(R.string.ha_none) else resources.getQuantityString(R.plurals.ha_n_devices, haDevices, haDevices)}  ›") {
            pickHomeDevices { renderSettings(R.string.ha_devices) }
        }
        // The wallpaper has its own page of pictures; the photo timer and the shows sources live there too.
        if (at in WALLPAPER_KEYS) return pickWallpaper(dark)
        // In the order things sit on the home screen, top to bottom, then the TV itself.
        val sections = listOf(
            Triple(R.string.section_style, "${wallpaperName(wall)} · ${rows[R.string.theme]!!.second}",
                listOf(WALLPAPER_CARD, R.string.theme, R.string.glass, R.string.section_clock_weather, R.string.shade_button, R.string.cue_place, R.string.app_animations)),
            Triple(R.string.section_app_row, "${rows[R.string.apps_in_row]!!.second} · ${rows[R.string.row_position]!!.second}",
                listOfNotNull(R.string.apps_in_row, R.string.live_inputs.takeIf { sources.isNotEmpty() }, R.string.sort_apps, R.string.app_names, R.string.icon_style, R.string.icon_pack, R.string.row_size, R.string.row_position)),
            // "When hidden" only means something once the row can hide.
            Triple(R.string.bottom_row, "${rowName()} · ${rows[R.string.show_row]!!.second}", listOfNotNull(R.string.shows_from, R.string.cards_rows, R.string.show_row, R.string.apps_when_hidden.takeIf { rowShow() != "always" },
                R.string.show_icons, R.string.yt_opener.takeIf { ytOpeners().size > 1 },
                R.string.rt_score, R.string.restore_hidden)),
            Triple(R.string.section_clock_weather, clockValue,
                listOf(R.string.clock_style, R.string.clock_size, R.string.date_format, R.string.time_format,
                    R.string.weather, R.string.weather_units, R.string.weather_location)),
            Triple(R.string.isl_section, on(isl.on("isl_on")), if (!isl.on("isl_on")) listOf(R.string.isl_on, R.string.isl_timers)
                else listOf(R.string.isl_on, R.string.isl_timers, R.string.isl_wx_rain_row) + cueGroups.map { it.first }),
            Triple(R.string.section_screensaver, rows[R.string.screensaver]!!.second, listOf(R.string.screensaver, R.string.test_screensaver, R.string.screensaver_timing)),
            Triple(R.string.ha_section, haServer ?: getString(R.string.ha_not_set_up),
                listOfNotNull(R.string.ha_server, R.string.ha_devices.takeIf { haServer != null })),
            // Home app is Android TV's own way (Google TV and Fire OS keep their home).
            Triple(R.string.section_remote_home, if (homeSetUp()) getString(R.string.home_button) else on(false),
                listOfNotNull(R.string.home_button, R.string.settings_key.takeIf { !fireTv() }, R.string.default_launcher.takeIf { !googleTv() && !fireTv() },
                    R.string.recent_previews.takeIf { Build.VERSION.SDK_INT >= 30 && !fireTv() },
                    R.string.section_keys, R.string.setup_home)),
            Triple(R.string.section_permissions, if (missing == 0) getString(R.string.perm_all) else resources.getQuantityString(R.plurals.perm_missing, missing, missing),
                permissionKeys),
            Triple(R.string.section_advanced, "", listOfNotNull(R.string.refresh_home, R.string.backup, R.string.updates, R.string.stock_home.takeIf { stockHome() != null },
                R.string.experiments, R.string.preview_home_setup.takeIf { debug })),
        ) + cueGroups.map { (_, first, keys) -> Triple(first, "", keys) }
        val section = sections.firstOrNull { at in it.third }
        if (section != null) {
            lastSettings = section.first
            val keys = section.third
            // What Auto does today goes in the theme row's help.
            val help = { k: Int ->
                when {
                    k == R.string.theme && theme == "auto" -> autoNote()
                    k == R.string.theme && theme == "wallpaper" -> getString(R.string.help_theme_wallpaper)
                    // Fire OS never passes the Home key to Plume, so it can't see a double press there.
                    k == R.string.home_button && fireTv() -> getString(R.string.help_home_button_fire)
                    k in CUE_WX_ROWS && !prefs.contains("geo_lat") -> getString(R.string.isl_wx_needs_place)
                    else -> ROW_HELP[k]?.let { getString(it) }
                }
            }
            // A row with a few short choices opens a menu of them under itself; Size and Position draw theirs as pictures.
            // The row's value is the picked one's name.
            val choices = mapOf(
                R.string.theme to listOf(R.string.theme_light to R.drawable.so_sun, R.string.theme_dark to R.drawable.so_moon,
                    R.string.theme_wallpaper to R.drawable.so_gallery_wide, R.string.theme_auto to R.drawable.so_sunset).map { (s, i) -> getString(s) to i },
                R.string.glass to listOf(R.string.off, R.string.glass_frosted).map { getString(it) to null },
                R.string.cue_place to listOf(R.string.cue_centre, R.string.cue_right).map { getString(it) to null },
                R.string.sort_apps to listOf(R.string.manual, R.string.most_used).map { getString(it) to null },
                R.string.icon_style to ICON_STYLES.values.map { getString(it) to null },
                R.string.app_names to listOf(R.string.on_focus, R.string.always, R.string.never).map { getString(it) to null },
                R.string.row_size to ROW_SIZES.values.map { getString(it.first) to null },
                R.string.row_position to ROW_ALIGN.values.map { getString(it.first) to null },
                R.string.show_row to ROW_SHOW.values.map { getString(it) to null },
                R.string.apps_when_hidden to listOf(R.string.stays_put, R.string.moves_down).map { getString(it) to null },
                R.string.show_icons to listOf(R.string.off, R.string.monochrome, R.string.colour).map { getString(it) to null },
                R.string.weather_units to listOf("°C" to null, "°F" to null),
                R.string.isl_idle to CUE_IDLE_NAMES.map { getString(it) to null },
                R.string.isl_alert_time to CUE_ALERT_TIMES.map { getString(R.string.isl_seconds, it / 1000) to null },
                R.string.isl_privacy to CUE_PRIVACY_NAMES.map { getString(it) to null },
                R.string.clock_style to CLOCK_STYLES.values.map { getString(it) to null },
                R.string.clock_size to CLOCK_SIZES.values.map { getString(it) to null },
            ) + listOfNotNull(
                // Without Seerr there is nothing to choose: OK says so instead (see the row).
                (R.string.rt_score to RT_SCORES.values.map { getString(it) to null }).takeIf { Seerr.config(this) != null },
            )
            val styles = keys.map { k ->
                RowStyle(ROW_ICONS[k] ?: SECTION_ICONS[k], sub = subs[k], choices = choices[k].takeIf { k in ROW_ART }, thumb = (wall to dark).takeIf { k == WALLPAPER_CARD }, menu = k in choices && k !in ROW_ART,
                    help = help(k), area = SECTION_AREAS[section.first], art = ROW_ART[k],
                    // Without the adb permission, Home opens Plume is switched on in Android's Accessibility screen.
                    ext = k == R.string.home_button && !homeServiceOn() && checkSelfPermission(WRITE_SECURE) != PackageManager.PERMISSION_GRANTED)
            }
            // OK opens a menu row's menu (and never changes a choice by itself); Left and Right step only the picture choices.
            val pageRows = keys.map { k ->
                val (title, value, _) = rows[k]!!
                when {
                    k in ROW_ART -> Triple(title, value) {}
                    k in choices -> Triple(title, value) {
                        val options = choices.getValue(k)
                        val now = options.indexOfFirst { it.first == value }.coerceAtLeast(0)
                        choiceMenu(options, now, help(k), MENU_HELP[k].orEmpty().map { getString(it) }.ifEmpty { if (k == R.string.theme) themeHelp() else emptyList() }) { i ->
                            if (i != now) steps.getValue(k)(i - now)
                        }
                    }
                    else -> rows[k]!!
                }
            }
            return showPage(getString(section.first), pageRows, keys.indexOf(at), steps = keys.map { if (it in ROW_ART) steps[it] else null }, styles = styles,
                crumb = getString(if (section.first in groupRow) groupParent[section.first] ?: R.string.isl_section else R.string.plume_settings)) {
                renderSettings(groupRow[section.first] ?: section.first)
            }
        }
        val sectionRow = { key: Int ->
            val (k, value, keys) = sections.first { it.first == key }
            Triple(k, page(getString(k), "›") { renderSettings(keys[0]) },
                RowStyle(SECTION_ICONS[k], value.takeIf { it.isNotEmpty() }, help = ROW_HELP[k]?.let { getString(it) }, area = SECTION_AREAS[k]))
        }
        // Until Home opens Plume one way or the other, a card on top leads to the setup; not after Home was turned off on purpose.
        val top = listOfNotNull(if (homeSetUp() || prefs.getBoolean("home_off", false)) null
                else Triple(R.string.finish_setup, page(getString(R.string.finish_setup), "›") { closeLauncherSettings(); startHomeSetup() },
                    RowStyle(R.drawable.so_home_2, getString(R.string.finish_setup_value), help = getString(R.string.help_finish_setup)))) +
            // The look (wallpaper first) and the screen's parts top to bottom, then the TV: one list, no groups.
            listOf(R.string.section_style, R.string.section_app_row, R.string.bottom_row, R.string.section_remote_home,
                R.string.section_screensaver, R.string.isl_section, R.string.ha_section, R.string.section_permissions, R.string.section_advanced).map(sectionRow)
        lastSettings = 0
        showPage(getString(R.string.plume_settings), top.map { it.second }, maxOf(0, top.indexOfFirst { it.first == at }), styles = top.map { it.third }, back = null)
    }

    private var lastSettings = 0 // section used last, focused when settings open again

    // ---------- Cue's settings pages ----------

    internal fun listenerOn(): Boolean = if (Build.VERSION.SDK_INT >= 27) getSystemService(android.app.NotificationManager::class.java).isNotificationListenerAccessGranted(isl.mediaAccess)
        else Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(isl.mediaAccess.flattenToString()) == true

    // ---------- Cue's access: notification access and drawing over apps ----------
    // Plume asks Android whether the TV has each screen, never guesses from the brand. No screen: the ADB sheet.

    private fun listenerScreen() = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    private fun overlayScreen() = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
    private fun hasScreen(i: Intent) = i.resolveActivity(packageManager) != null
    /** Android refuses overlays on low-RAM TVs, whatever the user allows. */
    private fun overlayBlocked() = getSystemService(android.app.ActivityManager::class.java).isLowRamDevice
    internal fun overlayOn() = Settings.canDrawOverlays(this)

    /** A Cue access row's value: Allowed, Give access (the TV has the screen) or Needs ADB. */
    private fun accessValue(on: Boolean, screen: Intent) =
        getString(if (on) R.string.isl_access_on else if (hasScreen(screen)) R.string.isl_access_off else R.string.isl_access_adb)

    /** The TV's own Notification access screen; a TV without one gets the ADB sheet. */
    internal fun openListenerAccess() = openAccess(listenerScreen(), R.string.isl_access)

    private fun openAccess(screen: Intent, row: Int) {
        if (!hasScreen(screen)) return cueAdbSheet()
        overlayAsked = screen.action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION
        returnTo(row) // back from the TV's screen: the Cue page again, with the new value
        try {
            startActivity(screen)
        } catch (e: Exception) {
            prefs.edit().remove("return_settings").apply()
            cueAdbSheet()
        }
    }

    private var cueAdbSocket: Socket? = null
    private var cueAdbDialog: Dialog? = null
    private var cueAdbEndpoint = InetSocketAddress("127.0.0.1", 5555)
    private var overlayAsked = false // the TV's overlay screen is open from Cue's rows

    /** One sheet for both accesses: the TV gives them to itself over its own ADB, or a computer does. */
    private fun cueAdbSheet(body: String? = null) {
        val adbOn = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        val text = body ?: listOfNotNull(
            getString(if (fireTv()) R.string.isl_adb_fire else R.string.isl_adb_tv),
            if (adbOn) null else getString(if (fireTv()) R.string.isl_adb_off_fire else R.string.isl_adb_off_tv),
        ).joinToString("\n\n")
        val dev = getString(R.string.isl_adb_dev) to {
            setupDialog?.dismiss()
            openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
        val buttons = listOfNotNull(getString(R.string.isl_adb_here) to { cueGrantHere() }, dev.takeIf { !adbOn },
            getString(R.string.isl_adb_computer) to { cueAdbComputer() })
        homePopup(0, getString(R.string.isl_adb_title), text, null, *buttons.toTypedArray())
    }

    private fun cueGrantHere() {
        cancelCueAdb()
        homePopup(0, getString(R.string.isl_adb_title), getString(R.string.isl_adb_wait), null,
            getString(android.R.string.cancel) to { cancelCueAdb(); setupDialog?.dismiss() })
        val dialog = setupDialog!!
        val socket = Socket()
        cueAdbDialog = dialog
        cueAdbSocket = socket
        Thread({
            try {
                socket.use { LocalAdb.shell(it, cueGrant(packageName), cueAdbEndpoint) }
            } catch (e: java.io.IOException) { // the check below also covers a disconnect after the grant
            } catch (e: java.security.GeneralSecurityException) { // no usable RSA here: a computer still works
            }
            ui.post {
                if (cueAdbSocket !== socket || cueAdbDialog !== dialog || !dialog.isShowing || isDestroyed) return@post
                cueAdbSocket = null
                cueAdbDialog = null
                // Both accesses, or the sheet says it failed: a TV with notification access already came here for overlays.
                if (listenerOn() && (overlayOn() || overlayBlocked())) {
                    homePopup(0, getString(R.string.isl_adb_title), getString(R.string.isl_adb_done), null,
                        getString(R.string.done) to { setupDialog?.dismiss() })
                    if (settingsScrim.visibility == View.VISIBLE) renderSettings(R.string.isl_access)
                } else cueAdbSheet(getString(R.string.isl_adb_failed))
            }
        }, "cue-local-adb").start()
    }

    private fun cancelCueAdb() {
        cueAdbSocket?.let { runCatching { it.close() } }
        cueAdbSocket = null
        cueAdbDialog = null
    }

    private fun cueAdbComputer() {
        val code = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (dark) DARK_BG else 0xFFE9EBEF.toInt())
            }
            listOfNotNull(lanAddress()?.let { "adb connect $it:5555" }, "adb shell \"${cueGrant(packageName)}\"").forEach {
                addView(label(it, 12f).apply { typeface = Typeface.MONOSPACE; maxLines = 3; ellipsize = null; setPadding(0, dp(2), 0, dp(2)) })
            }
        }
        val extra = FrameLayout(this).apply { setPadding(0, dp(12), 0, 0); addView(code) }
        homePopup(0, getString(R.string.isl_adb_title), getString(R.string.isl_adb_computer_body), extra,
            getString(R.string.done) to {
                setupDialog?.dismiss()
                if (settingsScrim.visibility == View.VISIBLE) renderSettings(R.string.isl_access)
            })
    }

    /** Timer and stopwatch. Starting one closes the panel, so it shows on Cue at once. */
    /** The apps that sent alerts so far, each on or off. */
    private fun pickAlertApps() {
        val seen = prefs.getStringSet("isl_alert_seen", emptySet())!!
        if (seen.isEmpty()) return toast(getString(R.string.isl_alert_apps_none))
        toggles(getString(R.string.isl_alert_apps), seen.map { (appLabel(this, it) ?: it) to it }.sortedBy { it.first.lowercase() }, "isl_alert_off",
            getString(R.string.on), getString(R.string.off)) { isl.show(); renderSettings(R.string.isl_alert_apps) }
    }

    /**
     * Games: one page for all of it, like Apple's "Follow live" and "My Sports". First the games on Cue now (OK
     * takes one off), then Live now (a league with a game on, then its live games) to pick one, then Your teams (every game they
     * play shows by itself), then how many games fit. A pick when Cue is full takes the place of the oldest one.
     */
    internal fun pickGames(focus: Int = 0) {
        if (CueSports.trimPins(this)) gamesChanged()
        val pins = CueSports.pinned(this).sortedBy { it.at }
        val max = CueSports.max(this)
        val teams = CueSports.followed(this)
        val rows = pins.map { p ->
            page(CueSports.pinName(this, p) ?: getString(R.string.isl_game), getString(R.string.isl_pinned)) {
                CueSports.unpinGame(this, p.eventId)
                gamesChanged()
                pickGames()
            }
        } + listOf(
            page(getString(R.string.isl_games_now), "›") { pickLiveNow() },
            page(getString(R.string.isl_teams), teams.joinToString(", ") { it.abbreviation }.ifEmpty { "›" }) { pickSport() },
            // How many fit: a menu, like the other short choices.
            page(getString(R.string.isl_games_max), resources.getQuantityString(R.plurals.isl_n_games, max, max)) {
                choiceMenu((1..3).map { resources.getQuantityString(R.plurals.isl_n_games, it, it) to null }, max - 1, getString(R.string.help_isl_games), emptyList()) { i ->
                    prefs.edit().putInt("isl_sports_max", i + 1).apply()
                    gamesChanged()
                    // Fewer games drops the oldest picks, so the focus stays on this row by its place from the end.
                    pickGames(minOf(pins.size, i + 1) + 2)
                }
            },
        )
        val styles = rows.map { null as RowStyle? }.toMutableList().apply { this[size - 1] = RowStyle(menu = true) }
        showPage(getString(R.string.isl_games), rows, focus.coerceIn(0, rows.size - 1), styles = styles, crumb = getString(R.string.isl_sports)) { renderSettings(R.string.isl_games) }
    }

    private fun gamesChanged() {
        CueSports.start(this)
        isl.show()
    }

    /** OK on a game row: takes it off Cue, or puts it on (in place of the oldest pick when Cue is full). */
    private fun toggleGame(g: CueSports.NowGame) {
        if (CueSports.pinned(this).any { it.eventId == g.eventId }) CueSports.unpinGame(this, g.eventId)
        else CueSports.pinGame(this, g).firstOrNull()?.let { toast(getString(R.string.isl_game_replaced, CueSports.pinName(this, it) ?: getString(R.string.isl_game))) }
        gamesChanged()
    }

    /** A list of games to pick from: "On Cue" beside the picked ones, else the league or the start time. */
    private fun showGames(title: String, list: List<CueSports.NowGame>, focus: Int, crumb: String, again: (Int) -> Unit, back: () -> Unit,
                          note: (CueSports.NowGame) -> String? = { null }) {
        val pins = CueSports.pinned(this).map { it.eventId }.toSet()
        showPage(title, list.mapIndexed { i, g ->
            page(g.title, if (g.eventId in pins) getString(R.string.isl_pinned) else note(g) ?: g.leagueName) { toggleGame(g); again(i) }
        }, focus, styles = list.map { RowStyle(logo = it.awayLogo ?: it.homeLogo) }, crumb = crumb, back = back)
    }

    /** One league's games on now (Live now). [list]: the games Live now already has, else the league is asked again. */
    private fun pickLeagueGames(l: CueSports.League, focus: Int = 0, list: List<CueSports.NowGame>? = null, back: () -> Unit) {
        val crumb = getString(R.string.isl_games_now)
        if (list == null) {
            showPage(l.name, listOf(page(getString(R.string.isl_teams_loading)) {}), crumb = crumb, back = back)
            var active = true
            pageExit = { active = false }
            return CueSports.leagueGames(this, l) { games ->
                if (!active || isDestroyed || settingsScrim.visibility != View.VISIBLE) return@leagueGames
                when {
                    games == null -> showPage(l.name, listOf(page(getString(R.string.isl_games_failed)) { pickLeagueGames(l, back = back) }), crumb = crumb, back = back)
                    games.isEmpty() -> showPage(l.name, listOf(page(getString(R.string.isl_league_none)) {}), crumb = crumb, back = back)
                    else -> pickLeagueGames(l, 0, games, back)
                }
            }
        }
        showGames(l.name, list, focus, crumb, { pickLeagueGames(l, it, list, back) }, back)
    }

    /**
     * Live now: only the leagues with a game on now, then only their live games. Every league is asked when the page
     * opens; the answer is kept for a minute. With nothing on, one row leads to Your teams, whose games show by
     * themselves when they start.
     */
    internal fun pickLiveNow(focus: Int = 0, list: List<CueSports.LiveLeague>? = CueSports.liveNowKept()) {
        val title = getString(R.string.isl_games_now)
        val crumb = getString(R.string.isl_games)
        val back = { pickGames(CueSports.pinned(this).size) }
        if (list == null) {
            showPage(title, listOf(page(getString(R.string.isl_games_loading)) {}), crumb = crumb, back = back)
            var active = true
            pageExit = { active = false }
            return CueSports.liveNow(this) { leagues ->
                if (!active || isDestroyed || settingsScrim.visibility != View.VISIBLE) return@liveNow
                if (leagues == null) showPage(title, listOf(page(getString(R.string.isl_games_failed)) { pickLiveNow(list = null) }), crumb = crumb, back = back)
                else pickLiveNow(focus, leagues)
            }
        }
        if (list.isEmpty()) return showPage(title, listOf(page(getString(R.string.isl_live_none), "›") { pickSport() }), crumb = crumb, back = back)
        showPage(title, list.mapIndexed { i, ll ->
            page(ll.league.name, getString(R.string.isl_n_live, ll.games.size)) {
                pickLeagueGames(ll.league, 0, ll.games) { pickLiveNow(i) }
            }
        }, focus.coerceIn(0, list.size - 1), crumb = crumb, back = back)
    }

    /** Your teams: sport folders (Football, Basketball…), so no list is long. */
    internal fun pickSport(focus: Int = 0) {
        val groups = CueSports.LEAGUES.filter { it.teams }.groupBy { it.group }
        val mine = CueSports.followed(this).map { "${it.sport}/${it.league}" }
        val pins = CueSports.pinned(this).size
        showPage(getString(R.string.isl_teams), groups.entries.mapIndexed { i, (group, leagues) ->
            val n = mine.count { m -> leagues.any { it.key == m } }
            page(getString(group), if (n == 0) "›" else getString(R.string.n_on, n)) { pickSportLeagues(leagues, i) }
        }, focus, crumb = getString(R.string.isl_games)) { pickGames(pins + 1) }
    }

    /** One sport's leagues for Your teams: OK opens its teams. */
    private fun pickSportLeagues(leagues: List<CueSports.League>, groupAt: Int, focus: Int = 0) {
        val followed = CueSports.followed(this)
        showPage(getString(leagues.first().group), leagues.mapIndexed { i, l ->
            page(l.name, followed.filter { it.sport == l.sport && it.league == l.league }.joinToString(", ") { it.abbreviation }.ifEmpty { "›" }) {
                pickTeams(l) { pickSportLeagues(leagues, groupAt, i) }
            }
        }, focus, crumb = getString(R.string.isl_teams)) { pickSport(groupAt) }
    }

    /**
     * One league's teams, playing today first (marked Today), then A to Z. OK follows or unfollows; Left and Right
     * jump to the next or previous first letter, so a long list is a few presses.
     */
    private fun pickTeams(l: CueSports.League, focus: Int = 0, list: List<CueSports.Team>? = null, back: () -> Unit) {
        if (list == null) {
            showPage(l.name, listOf(page(getString(R.string.isl_teams_loading)) {}), crumb = getString(R.string.isl_teams), back = back)
            var active = true
            pageExit = { active = false }
            return CueSports.teams(l.sport, l.league) { teams ->
                if (!active || isDestroyed || settingsScrim.visibility != View.VISIBLE) return@teams
                if (teams.isEmpty()) showPage(l.name, listOf(page(getString(R.string.isl_teams_failed)) { pickTeams(l, back = back) }),
                    crumb = getString(R.string.isl_teams), back = back)
                else pickTeams(l, 0, teams, back)
            }
        }
        val ids = CueSports.followed(this).filter { it.sport == l.sport && it.league == l.league }.map { it.teamId }.toSet()
        val today = CueSports.playingToday(l.sport, l.league)
        val jump = { from: Int, d: Int ->
            val letter = list[from].name.first().uppercaseChar()
            val to = if (d > 0) list.indices.drop(from + 1).firstOrNull { list[it].name.first().uppercaseChar() != letter && list[it].id !in today }
                else list.indices.take(from).lastOrNull { list[it].name.first().uppercaseChar() != letter && list[it].id !in today }?.let { j ->
                    val l2 = list[j].name.first().uppercaseChar()
                    list.indices.first { list[it].name.first().uppercaseChar() == l2 && list[it].id !in today }
                }
            pickTeams(l, to ?: from, list, back)
        }
        showPage(l.name, list.mapIndexed { i, t ->
            page(t.name, when { t.id in ids -> getString(R.string.isl_following); t.id in today -> getString(R.string.isl_today); else -> "" }) {
                if (t.id in ids) CueSports.unfollow(this, l.sport, l.league, t.id) else CueSports.follow(this, l.sport, l.league, t)
                CueSports.start(this)
                pickTeams(l, i, list, back)
            }
        }, focus, steps = list.indices.map { i -> { d: Int -> jump(i, d) } }, styles = list.map { RowStyle(logo = it.logo) },
            crumb = getString(R.string.isl_teams), back = back)
    }

    private fun clockFormatRow(title: Int, format: ClockFormat) = page(getString(title),
        clockPattern(format)?.let { DateFormat.format(it, System.currentTimeMillis()).toString() }
            ?: getString(R.string.clock_format_default)) { pickClockFormat(title, format) }

    private fun saveClockFormat(title: Int, format: ClockFormat, pattern: String?) {
        prefs.edit().putString(format.key, pattern).apply()
        applyClockFormats()
        findViewById<View>(R.id.clock).post { fitInk() }
        renderSettings(title)
    }

    private fun pickClockFormat(title: Int, format: ClockFormat, focus: Int? = null) {
        val selected = clockPattern(format)
        val patterns = listOf(null) + format.presets
        val example = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 23, 17, 5, 9) }
        val rows = patterns.map { pattern ->
            page(pattern?.let { DateFormat.format(it, example).toString() } ?: getString(R.string.clock_format_default),
                if (pattern == selected) CHOSEN else "") { saveClockFormat(title, format, pattern) }
        } + page(getString(R.string.clock_format_custom), if (selected != null && selected !in format.presets) CHOSEN else "") {
            editClockFormat(title, format, selected ?: format.presets.first())
        }
        val selectedRow = patterns.indexOf(selected).takeIf { it >= 0 } ?: rows.lastIndex
        showPage(getString(title), rows, focus ?: selectedRow, crumb = getString(R.string.section_clock_weather)) {
            renderSettings(title)
        }
    }

    private fun editClockFormat(title: Int, format: ClockFormat, pattern: String) {
        fun save(value: String, field: EditText) {
            if (!format.accepts(value)) return
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
            saveClockFormat(title, format, value)
        }
        val preview = pageNote("", 3)
        val hint = getString(if (format == ClockFormat.DATE) R.string.date_format_hint else R.string.time_format_hint)
        lateinit var field: EditText
        field = textField(pattern, hint, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, EditorInfo.IME_ACTION_DONE) { save(it, field) }
        field.filters = arrayOf(InputFilter.LengthFilter(ClockFormat.MAX_LENGTH))
        fun updatePreview(value: String) {
            preview.text = if (format.accepts(value)) getString(R.string.clock_format_preview, DateFormat.format(value, System.currentTimeMillis()))
                else getString(R.string.clock_format_invalid, hint)
        }
        updatePreview(pattern)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updatePreview(s.toString().trim())
            override fun afterTextChanged(s: Editable?) {}
        })
        val top = (field.parent as LinearLayout).apply {
            val help = if (format == ClockFormat.DATE) R.string.date_format_tokens else R.string.time_format_tokens
            addView(pageNote(getString(help), 3).apply { setPadding(paddingLeft, dp(8), paddingRight, 0) })
            addView(preview)
        }
        showPage(getString(R.string.clock_format_custom), listOf(page(getString(R.string.done)) { save(field.text.toString().trim(), field) }),
            top = top, crumb = getString(title)) { pickClockFormat(title, format, format.presets.size + 1) }
        val done = settingsList.getChildAt(1)
        done.nextFocusUpId = field.id
        field.nextFocusDownId = done.id
        field.requestFocus()
    }

    /** What Auto does here today, under Wallpaper & theme. Times in the TV's 12- or 24-hour format. */
    private fun autoNote(): String {
        val time = DateFormat.getTimeFormat(this)
        val place = sunPlace(prefs) ?: return getString(R.string.auto_note_clock,
            time.format(Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 7); set(Calendar.MINUTE, 0) }.time),
            time.format(Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 19); set(Calendar.MINUTE, 0) }.time))
        val city = prefs.getString("geo_city", null).orEmpty().ifEmpty { getString(R.string.your_area) }
        // Today's noon, not now: just after midnight, now's nearest sun day is still yesterday's.
        val noon = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0) }.timeInMillis
        return when (val d = Sun.day(place.first, place.second, noon)) {
            Sun.Day.AlwaysUp -> getString(R.string.auto_note_up, city)
            Sun.Day.AlwaysDown -> getString(R.string.auto_note_down, city)
            is Sun.Day.Times -> getString(R.string.auto_note_sun, city, time.format(Date(d.rise)), time.format(Date(d.set)))
        }
    }

    private fun <T> List<T>.step(current: T, dir: Int) = this[((indexOf(current) + dir) % size + size) % size]

    // Pages inside the settings panel (wallpaper list, app toggles…) instead of system dialogs, so they
    // match Plume's look. Back goes up one page; from the main list it closes the panel.

    private var pageBack: (() -> Unit)? = null
    private var pageExit: (() -> Unit)? = null // cleanup when the page goes away (stops the upload server)

    internal fun page(title: String, value: String = "", action: () -> Unit) = Triple(title, value, action)

    internal fun showPage(title: String, rows: List<Triple<String, String, () -> Unit>>, focus: Int = 0, top: View? = null,
                         steps: List<((Int) -> Unit)?> = emptyList(), styles: List<RowStyle?> = emptyList(), crumb: String? = null,
                         back: (() -> Unit)?) {
        pageExit?.invoke()
        pageExit = null
        pageBack = back
        // Deeper pages slide in from the right, ones already visited (Back) from the left; a redraw of the same page stays put.
        // With the crumb, so a section and a page inside it with the same name (Screensaver) count as two pages.
        val key = "$crumb › $title"
        val dir = when {
            pages.lastOrNull() == key -> 0
            key in pages -> -1.also { while (pages.last() != key) pages.removeAt(pages.size - 1) }
            else -> (if (pages.isEmpty()) 0 else 1).also { pages.add(key) }
        }
        if (dir != 0) for (v in listOf<View>(settingsList, findViewById(R.id.settingsTitle))) {
            v.translationX = dp(32) * dir.toFloat()
            v.alpha = 0f
            v.animate().translationX(0f).alpha(1f).setDuration(200).setInterpolator(DECELERATE).start()
        }
        findViewById<TextView>(R.id.settingsTitle).text = title
        showHelp(null)
        settingsList.removeAllViews()
        top?.let { settingsList.addView(it) }
        val first = settingsList.childCount
        rows.forEachIndexed { i, (name, value, action) ->
            val style = styles.getOrNull(i)
            settingsList.addView(settingsRow(name, value, steps.getOrNull(i), style, action),
                LinearLayout.LayoutParams(MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (style?.header != true) topMargin = dp(4) })
        }
        // Focus wraps: Up from the first row goes to the last, Down from the last to the first. Group titles are skipped.
        (settingsList.parent as View).scrollTo(0, 0)
        if (rows.isEmpty()) return // a page that's all [top], like the PIN boxes, focuses itself
        val added = (first until settingsList.childCount).map { settingsList.getChildAt(it) }
        val focusables = added.filter { it.isFocusable }
        if (focusables.isEmpty()) return
        focusables.first().nextFocusUpId = focusables.last().id
        focusables.last().nextFocusDownId = focusables.first().id
        (added.drop(focus.coerceIn(0, rows.size - 1)).firstOrNull { it.isFocusable } ?: focusables.first()).requestFocus()
    }

    /** A settings row; with [step], Left and Right change its value in place, and ‹ › show that while focused. */
    private val pages = ArrayList<String>() // crumb and title of the settings pages open, from the main list down
    private val spotlight by lazy { Spotlight() }

    /**
     * The settings panel's dim over the home screen, with a soft window over [area]'s part of it: the part the
     * selected section changes. It glides from part to part; null dims evenly. Animators follow the TV's animation scale.
     */
    private inner class Spotlight : Drawable() {
        private val hole = RectF()
        private var open = 0f // 0: even dim, 1: the window fully clear
        private var anim: ValueAnimator? = null
        private val path = Path()

        fun reset() {
            anim?.cancel()
            open = 0f
            invalidateSelf()
        }

        fun show(target: RectF?) {
            anim?.cancel()
            val from = RectF(hole)
            val fromOpen = open
            // Coming from an even dim, the window opens in place rather than flying in from the last spot.
            if (target != null && open == 0f) from.set(target)
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 260
                interpolator = DECELERATE
                addUpdateListener { a ->
                    val t = a.animatedValue as Float
                    if (target != null) hole.set(from.left + (target.left - from.left) * t, from.top + (target.top - from.top) * t,
                        from.right + (target.right - from.right) * t, from.bottom + (target.bottom - from.bottom) * t)
                    open = fromOpen + ((if (target == null) 0f else 1f) - fromOpen) * t
                    invalidateSelf()
                }
                start()
            }
        }

        private val scrimAlpha get() = glassLook().active?.scrim ?: SCRIM_ALPHA

        override fun draw(c: Canvas) {
            val dim = scrimAlpha shl 24
            if (open == 0f) return c.drawColor(dim)
            path.reset()
            path.addRoundRect(hole, dp(16).toFloat(), dp(16).toFloat(), Path.Direction.CW)
            c.save()
            c.clipOutPath(path)
            c.drawColor(dim)
            c.restore()
            c.save()
            c.clipPath(path)
            c.drawColor((scrimAlpha * (1 - open)).toInt() shl 24) // the window clears as it opens
            c.restore()
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Where [area] sits on the screen, with some room around it; null when it has no part on screen. */
    private fun areaBounds(area: Int?): RectF? {
        val views = when (area) {
            // Past the edges by the window's corner radius, so the round corners fall off screen and no corner stays dim.
            AREA_ALL -> return RectF(0f, 0f, settingsScrim.width.toFloat(), settingsScrim.height.toFloat()).apply { inset(-dp(16).toFloat(), -dp(16).toFloat()) }
            AREA_CLOCK -> listOf(findViewById<View>(R.id.clock).parent as View)
            AREA_APPS -> listOf(findViewById(R.id.appScroll))
            // "On Down" hides the row by sliding it out, still VISIBLE, so isShown below can't tell.
            AREA_SHOWS -> if (rowShow() == "down" && !rowOut) return null
                else listOf(findViewById(R.id.watchTitle), findViewById<View>(R.id.watchScroll))
            else -> return null
        }.filter { it.isShown && it.height > 0 }
        if (views.isEmpty()) return null
        val at = IntArray(2)
        settingsScrim.getLocationInWindow(at)
        val (ox, oy) = at[0] to at[1]
        return views.map { v -> v.getLocationInWindow(at); RectF((at[0] - ox).toFloat(), (at[1] - oy).toFloat(), (at[0] - ox + v.width).toFloat(), (at[1] - oy + v.height).toFloat()) }
            .reduce { a, b -> a.apply { union(b) } }.apply { inset(-dp(14).toFloat(), -dp(10).toFloat()) }
    }

    /**
     * Extras for a settings row: an [icon] in front (outlined, filled while focused), a second line ([sub]), [choices]
     * drawn as small pictures ([art]), [menu] for a row whose value opens a menu of its choices, a wallpaper picture at the end ([thumb], 16:9, filling the row's
     * height), a [help] line and the home [area] it changes. [ext] marks a row that opens Android's settings and
     * [header] a group's title.
     */
    internal class RowStyle(val icon: Int? = null, val sub: String? = null, val choices: List<Pair<String, Int?>>? = null,
                           val thumb: Pair<String, Boolean>? = null, val help: String? = null, val area: Int? = null,
                           val art: String? = null, val ext: Boolean = false, val header: Boolean = false,
                           val menu: Boolean = false, val logo: String? = null)

    // Settings colours, one set for each surface (dark or light, solid or glass). Over glass the text is a little
    // stronger and has a soft shadow, as the wallpaper's colour shows through the panel. Focus is always the brightest.
    /** The settings panels' colours in this theme (shared with the control center over apps). */
    private fun panelInk() = PanelInk(fg, dark, glassActive())
    internal fun ink(a: Float) = panelInk().ink(a)
    internal fun restInk() = panelInk().rest()
    internal fun valueInk(focused: Boolean = false) = panelInk().value(focused)
    internal fun focusInk() = panelInk().focus()
    internal fun iconInk(focused: Boolean) = panelInk().icon(focused)

    /** The plate under the focused row: a white veil in dark, a white card in light (its shadow is the view's elevation). */
    internal fun plate(radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        val ink = panelInk()
        setColor(ink.plate())
        ink.plateRim()?.let { setStroke(1, it) }
    }

    internal fun panelShadow(t: TextView) = t.panelShadow()

    private fun TextView.panelShadow() {
        if (glassActive()) setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), if (dark) 0x73000000 else 0x59FFFFFF)
    }

    /** The filled twin of an outlined Material Symbols icon (ms_x has ms_x_fill), or the icon itself. */
    private fun filled(res: Int) = filledIcon(res)

    private fun icon(res: Int, size: Int, color: Int) = ImageView(this).apply {
        setImageResource(res)
        setColorFilter(color)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** A settings group's title, like "Home screen". Not focusable. */
    private fun groupTitle(text: String) = label(text, 13f).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(valueInk())
        panelShadow()
        setPadding(dp(16), dp(18), dp(16), dp(4))
    }

    /** Focus fades the plate in and lights the row; the row's own parts restyle themselves in [onFocus]. */
    private fun panelFocus(v: View, radius: Int, help: String?, area: Int?, onFocus: (Boolean) -> Unit) {
        val lit = plate(radius)
        v.isFocusable = true
        v.isClickable = true
        v.setOnFocusChangeListener { _, focused ->
            v.background = if (focused) lit else null
            if (focused) ValueAnimator.ofInt(0, 255).apply {
                duration = 140
                interpolator = DECELERATE
                addUpdateListener { lit.alpha = it.animatedValue as Int }
            }.start()
            if (!dark) { // the white card needs a shadow to stand off the near-white panel
                v.outlineProvider = ViewOutlineProvider.BACKGROUND
                v.elevation = if (focused) dp(3).toFloat() else 0f
            }
            onFocus(focused)
            if (focused) {
                showHelp(help)
                // Posted: when the panel first opens, the scrim has no size yet in this frame.
                settingsScrim.post { if (v.hasFocus()) spotlight.show(areaBounds(area)) }
            }
        }
    }

    private fun settingsRow(title: String, value: String, step: ((Int) -> Unit)? = null, style: RowStyle? = null, action: () -> Unit): View {
        if (style?.header == true) return groupTitle(title)
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val options = style?.choices
        // Choices that would squeeze the title go under it, across the row.
        val stacked = style?.art != null // picture choices go under the title, across the row
        val restyle = mutableListOf<(Boolean) -> Unit>()
        val name = label(title, 16f).apply { setTextColor(restInk()); panelShadow() }
        val sub = style?.sub?.let { label(it, 13f).apply { setTextColor(valueInk()); panelShadow() } }
        // A team's or an event's logo, fetched once and kept (see CueView.logo); else the row's icon.
        val iconView = style?.logo?.let { url -> ImageView(this).apply { isl.logo(url, this) } } ?: style?.icon?.let { icon(it, 24, iconInk(false)) }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            iconView?.let { addView(it, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) }) }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(name)
                sub?.let { addView(it, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(2) }) }
            }, LinearLayout.LayoutParams(0, wrap, 1f))
        }
        val end = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun endIcon(res: Int, size: Int) = icon(res, size, valueInk()).also { v ->
            end.addView(v, LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginStart = dp(6) })
            restyle += { f -> v.setColorFilter(valueInk(f)) }
        }
        // The picture fills the row 5 dp in from the plate's edge; its corners follow the plate's (12 - 5).
        style?.thumb?.let { (choice, forDark) ->
            val picture = wallpaperThumb(choice, forDark, big = true).apply { (background as GradientDrawable).cornerRadius = dp(7).toFloat() }
            end.addView(picture, LinearLayout.LayoutParams(dp(103), dp(58)))
        }
        var below: View? = null
        when {
            options != null -> {
                val (view, paint) = artChoices(style.art!!, options, value)
                restyle += paint
                if (stacked) below = view else end.addView(view)
            }
            value == TOGGLE_ON || value == TOGGLE_OFF -> {
                val (view, paint) = switch(value == TOGGLE_ON)
                restyle += paint
                end.addView(view, LinearLayout.LayoutParams(dp(44), dp(24)))
            }
            value == CHOSEN -> endIcon(R.drawable.so_check, 22)
            else -> {
                val opens = value.endsWith("›") // a row that opens a page ends in a chevron, not the "›" character
                val text = value.removeSuffix("›").trim()
                if (text.isNotEmpty()) {
                    val shown = label(text, 15f).apply { setTextColor(valueInk()); panelShadow() }
                    end.addView(shown, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = dp(16) })
                    restyle += { f ->
                        shown.setTextColor(valueInk(f))
                        // A row stepped with Left and Right shows its arrows while focused.
                        if (step != null) shown.setCompoundDrawablesRelative(if (f) arrow(R.drawable.so_alt_arrow_left, valueInk(f)) else null, null,
                            if (f) arrow(R.drawable.so_alt_arrow_right, valueInk(f)) else null, null)
                    }
                }
                if (opens) endIcon(R.drawable.so_alt_arrow_right, 22)
                if (style?.menu == true) endIcon(R.drawable.so_alt_arrow_down, 22)
            }
        }
        if (style?.ext == true) endIcon(R.drawable.so_square_arrow_right_up, 18)
        if (end.childCount > 0) line.addView(end, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = dp(12) })
        return LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            if (style?.thumb != null) setPadding(dp(16), dp(5), dp(5), dp(5))
            else setPadding(dp(16), dp(if (stacked) 12 else 6), dp(16), dp(if (stacked) 14 else 6))
            minimumHeight = dp(if (sub != null) 68 else 56)
            addView(line, LinearLayout.LayoutParams(MATCH_PARENT, wrap))
            below?.let { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, wrap).apply { topMargin = dp(10); marginStart = if (iconView != null) dp(40) else 0 }) }
            setOnClickListener { action() }
            panelFocus(this, 12, style?.help, style?.area) { focused ->
                // The title glides to bright rather than snapping, so moving through the list feels smooth.
                ValueAnimator.ofArgb(name.currentTextColor, if (focused) focusInk() else restInk()).apply {
                    duration = 160
                    interpolator = DECELERATE
                    addUpdateListener { a -> name.setTextColor(a.animatedValue as Int) }
                }.start()
                if (style?.logo == null) iconView?.let { v -> style?.icon?.let { v.setImageResource(if (focused) filled(it) else it) }; v.setColorFilter(iconInk(focused)) }
                sub?.setTextColor(valueInk(focused))
                restyle.forEach { it(focused) }
            }
            tag = step // dispatchKeyEvent calls it for Left (-1) and Right (+1)
        }
    }

    private fun arrow(res: Int, color: Int) = getDrawable(res)!!.mutate().apply { setBounds(0, 0, dp(18), dp(18)); setTint(color) }

    /** Choices drawn as small pictures of what they do ([OptionArt]), each with its name under it. */
    private fun artChoices(kind: String, options: List<Pair<String, Int?>>, picked: String): Pair<View, (Boolean) -> Unit> {
        val cells = options.mapIndexed { i, (text, _) ->
            Triple(OptionArt(kind, i, resources.displayMetrics.density), label(text, 13f).apply { gravity = Gravity.CENTER; panelShadow() }, text == picked)
        }
        val box = LinearLayout(this).apply {
            for ((art, name, _) in cells) addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(View(context).apply { background = art }, LinearLayout.LayoutParams(dp(76), dp(42)))
                addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val paint = { focused: Boolean ->
            for ((art, name, on) in cells) {
                art.ink = fg
                art.on = on
                art.focused = focused
                art.invalidateSelf()
                name.setTextColor(if (on) (if (focused) focusInk() else restInk()) else valueInk(focused))
                name.typeface = Typeface.create(if (on) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            }
        }
        paint(false)
        return box to paint
    }

    /** A small picture of a wallpaper (plain ones are their colour), decoded small off the UI thread; [big] for larger pictures. */
    private fun wallpaperThumb(shuffleOrChoice: String, forDark: Boolean, big: Boolean = false) = ImageView(this).apply {
        val choice = shownWallpaper(shuffleOrChoice) // a shuffle's picture is the one showing now
        background = GradientDrawable().apply {
            cornerRadius = dp(if (big) 14 else 8).toFloat()
            setColor(if (choice.startsWith("plain:")) (if (forDark) DARK_BG else 0xFFF3F5F7.toInt()) else ink(.08f))
            setStroke(1, ink(.16f))
        }
        clipToOutline = true
        if (!choice.startsWith("plain:")) {
            // A picture icon while it loads, and if it can't (Bing not downloaded yet, file gone).
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setImageResource(R.drawable.so_gallery_wide)
            setColorFilter(ink(.4f))
        }
        // Fixed pictures keep their small copy, so a grid opened again shows them at once; Bing and folders change.
        val key = "$choice|$big".takeIf { listOf("file:", "video:", "photo:", Unsplash.PHOTO).any { choice.startsWith(it) } }
        // The wallpaper on show is read from disk; other Unsplash photos come over the network, on their own threads.
        val remote = Unsplash.isChoice(choice) && !(choice == currentWallpaper(forDark) && Unsplash.file(this@MainActivity).isFile)
        val cached = key?.let { thumbCache.get(it) }
        if (cached != null) {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setPadding(0, 0, 0, 0)
            clearColorFilter()
            setImageBitmap(cached)
        } else if (!choice.startsWith("plain:")) (if (remote) web else io).execute {
            val bmp = key?.let { thumbCache.get(it) } ?: try {
                // 1920 px wide comes out 120 small, 480 big
                val small = BitmapFactory.Options().apply { inSampleSize = if (big) 4 else 16 }
                when {
                    choice == Bing.CHOICE -> BitmapFactory.decodeFile(Bing.file(this@MainActivity).path, small)
                    choice.startsWith("file:") -> BitmapFactory.decodeFile(File(wallpaperDir(), choice.removePrefix("file:")).path, small)
                    choice.startsWith("video:") -> File(wallpaperDir(), choice.removePrefix("video:")).takeIf { it.isFile }?.let { videoPoster(it) }?.let { p ->
                        val w = if (big) 480 else 160
                        Bitmap.createScaledBitmap(p, w, maxOf(1, w * p.height / p.width), true).also { if (it !== p) p.recycle() }
                    }
                    choice.startsWith("photo:") -> choice.substringAfter(':').toLongOrNull()?.let { mediaPhotoThumb(it, big) }
                    remote -> unsplashThumbs[choice]?.let { url -> openStream(url).use { BitmapFactory.decodeStream(it) } }
                    Unsplash.isChoice(choice) -> BitmapFactory.decodeFile(Unsplash.file(this@MainActivity).path, small)
                    choice.startsWith("folder:") -> {
                        val ids = folderPhotos(contentResolver, choice)
                        val active = choice == currentWallpaper(forDark)
                        val selected = if (active) savedPhotoSelection() else emptySet()
                        val id = prefs.getLong(photoKey(forDark), -1).takeIf { active && it in ids }
                            ?: ids.firstOrNull { selected.isEmpty() || it in selected }
                        id?.let { mediaPhotoThumb(it, big) }
                    }
                    else -> null
                }
            } catch (e: Exception) {
                null
            }
            if (bmp != null && key != null) thumbCache.put(key, bmp)
            if (bmp != null) ui.post {
                if (isDestroyed) return@post
                scaleType = ImageView.ScaleType.CENTER_CROP
                setPadding(0, 0, 0, 0)
                clearColorFilter()
                setImageBitmap(bmp)
            }
        }
    }

    /** A note on a page, above or among its rows: one size, starting 16dp in, where the title and the rows' content start. */
    private fun pageNote(text: String, lines: Int = 6) = label(text, 14f).apply {
        maxLines = lines
        ellipsize = null
        setPadding(dp(16), dp(4), dp(16), dp(12))
    }

    private fun showHelp(text: String?) = findViewById<TextView>(R.id.settingsHelp).apply {
        this.text = text
    }

    private fun toggle(on: Boolean) = if (on) TOGGLE_ON else TOGGLE_OFF

    /** On/off: one track and one 18 dp knob; on and off differ only in the track's colour and the knob's side. */
    private fun switch(on: Boolean): Pair<View, (Boolean) -> Unit> {
        val knob = View(this).apply {
            elevation = dp(1).toFloat() // a soft shadow, so the knob reads on a pale track
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        val track = FrameLayout(this).apply {
            addView(knob, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER_VERTICAL or if (on) Gravity.END else Gravity.START).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            })
        }
        val paint = { focused: Boolean ->
            track.background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(if (on) glassLook().accent() ?: (if (focused) focusInk() else restInk()) else ink(if (focused) .28f else .2f))
            }
            knob.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (dark && on) Color.BLACK else Color.WHITE) // a dark track's light "on" takes a dark knob
            }
        }
        paint(false)
        return track to paint
    }

    @Suppress("UNUSED_PARAMETER") // the control center asks the network itself; this only redraws it
    private fun showNet(caps: NetworkCapabilities?) = controls.refresh()

    /** Android's settings page for [action]; else the page for [also] when given; else Settings' first page. */
    internal fun openSettings(action: String, data: Uri? = null, also: String? = null) {
        for (a in listOfNotNull(action, also)) {
            try {
                return startActivity(Intent(a, data.takeIf { a == action }))
            } catch (_: Exception) {
            }
        }
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }

    // ---------- apps row ----------

    /** Labels and icons come from each app's resources, ~200 ms on this TV: done off the UI thread. */
    private fun refreshApps(pack: String? = prefs.getString("icon_pack", null), selectPack: Boolean = false) {
        appsDirty = false
        val generation = ++appGeneration
        io.execute {
            val list = try {
                loadApps()
            } catch (e: Exception) {
                ui.post { if (generation == appGeneration) {
                    appsDirty = true
                    if (selectPack) toast(getString(R.string.icon_pack_failed), long = true)
                } }
                return@execute
            }
            val stamp = IconPacks.stamp(this, pack)
            val artwork = if (pack == null) null else try {
                IconPacks.load(this, pack, list.mapNotNull { it.launch.component?.flattenToString() })
            } catch (e: Exception) {
                android.util.Log.w("Plume", "Icon pack unavailable: $pack", e)
                null
            }
            if (selectPack && pack != null && artwork == null) {
                ui.post { if (!isDestroyed && generation == appGeneration) {
                    toast(getString(R.string.icon_pack_failed), long = true)
                    updateIconPackSetting()
                } }
                return@execute
            }
            val inputs = hdmiInputs()
            val panel = Intent("com.cvte.intent.SHOW_INPUT").setPackage("com.cvte.tv.setting").takeIf {
                it.resolveActivityInfo(packageManager, PackageManager.MATCH_DEFAULT_ONLY)?.exported == true
            }
            ui.post {
                if (isDestroyed || generation != appGeneration) return@post
                if (selectPack) prefs.edit().putString("icon_pack", pack).apply()
                iconPack = artwork
                iconPackStamp = stamp
                if (inputs.isNotEmpty() && !prefs.getBoolean("inputs_moved", false)) moveInputsToSources(inputs)
                // Once: extra apps leave the home row. row_hidden lists the extras put back in from now on.
                if (!prefs.getBoolean("extras_moved", false)) prefs.edit().putBoolean("extras_moved", true)
                    .putStringSet("row_hidden", rowHiddenSet() - list.filter { it.extra }.map { it.pkg }.toSet()).apply()
                apps = list
                APPS = list
                sources = inputs
                SOURCES = inputs
                cvteSourcePanel = panel
                CVTE_SOURCE_PANEL = panel
                controls.refresh() // Sources comes or goes with the inputs
                renderApps()
                if (allApps.visibility == View.VISIBLE) {
                    val selected = currentFocus?.tag
                    openAllApps(recentAppsOpen, choose = choosing != null) // an app added or gone: the same grid again
                    allAppsGrid.findViewWithTag<View>(selected)?.requestFocus()
                }
                updateIconPackSetting()
            }
        }
    }

    private fun checkIconPack() {
        val pack = prefs.getString("icon_pack", null)
        val generation = appGeneration
        io.execute {
            val stamp = IconPacks.stamp(this, pack)
            ui.post {
                if (!isDestroyed && generation == appGeneration && stamp != iconPackStamp) refreshApps()
            }
        }
    }

    private fun updateIconPackSetting() {
        if (settingsScrim.visibility != View.VISIBLE || findViewById<TextView>(R.id.settingsTitle).text != getString(R.string.section_app_row)) return
        val focus = settingsList.indexOfChild(currentFocus)
        renderSettings(R.string.icon_pack)
        settingsList.getChildAt(focus)?.requestFocus()
    }

    private fun pickIconPack() {
        var active = true
        showPage(getString(R.string.icon_pack), emptyList(), top = pageNote(getString(R.string.icon_pack_loading))) {
            renderSettings(R.string.icon_pack)
        }
        pageExit = { active = false }
        io.execute {
            val packs = try { IconPacks.discover(this) } catch (_: Exception) { emptyList() }
            ui.post {
                if (!active || isDestroyed) return@post
                val chosen = prefs.getString("icon_pack", null)
                val choices = listOf(IconPacks.Choice("", getString(R.string.icon_pack_default))) + packs
                showPage(getString(R.string.icon_pack), choices.map { choice ->
                    page(choice.label, if (choice.pkg == (chosen ?: "")) CHOSEN else "") {
                        refreshApps(choice.pkg.takeIf { it.isNotEmpty() }, selectPack = true)
                        renderSettings(R.string.icon_pack)
                    }
                }, focus = choices.indexOfFirst { it.pkg == (chosen ?: "") }.coerceAtLeast(0),
                    top = pageNote(getString(if (packs.isEmpty()) R.string.icon_pack_empty else R.string.help_icon_pack))
                        .apply { maxLines = 6; ellipsize = null }) { renderSettings(R.string.icon_pack) }
            }
        }
    }

    private fun loadApps(): List<App> {
        val pm = packageManager
        fun query(category: String) = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
            .map { it.activityInfo to category }
        return preferTvApps(query(Intent.CATEGORY_LEANBACK_LAUNCHER), query(Intent.CATEGORY_LAUNCHER)) { it.first.packageName }
            .filter { (a, _) -> a.packageName != packageName && a.packageName != TV_SETTINGS }
            .map { (a, category) ->
                App(
                    a.packageName,
                    a.loadLabel(pm).toString(),
                    Intent(Intent.ACTION_MAIN).addCategory(category)
                        .setComponent(ComponentName(a.packageName, a.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    a.loadIcon(pm),
                    load = { a.loadIcon(pm) },
                    extra = isExtraApp(category == Intent.CATEGORY_LEANBACK_LAUNCHER, a.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0),
                )
            }
    }

    /**
     * One entry per HDMI port, keyed by the port's input id. A device that names itself over CEC (the PS5 shows up
     * as "PlayStation 5") takes over its port's entry; it's listed while asleep too, and opening it wakes it.
     * A port without one is named as in TV settings ("HDMI 2") and says so when it has no signal.
     */
    private fun hdmiInputs(): List<App> = try {
        val tv = getSystemService(TvInputManager::class.java)
        val inputs = tv.tvInputList.filter { it.type == TvInputInfo.TYPE_HDMI && !it.isHidden(this) }
        val devices = inputs.filter { it.parentId != null }
        val audio = devices.filter { isAudioDevice(it.loadLabel(this).toString()) }.map { it.parentId }.toSet()
        // Devices first, so distinctBy keeps the device over its port.
        (devices + inputs.filter { it.parentId == null }).filter { (it.parentId ?: it.id) !in audio }.map { input ->
            val port = input.parentId ?: input.id
            val named = input.parentId != null
            val label = (if (named) input.loadLabel(this) else input.loadCustomLabel(this) ?: input.loadLabel(this)).toString()
            App(
                HDMI + port,
                label,
                Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(port)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                getDrawable(HDMI_ICONS[hdmiIcon(label, named)]!!)!!,
                offline = !named && tv.getInputState(port) != TvInputManager.INPUT_STATE_CONNECTED,
            )
        }.distinctBy { it.pkg }
    } catch (e: Exception) {
        emptyList()
    }

    private val inputCallback = object : TvInputManager.TvInputCallback() {
        override fun onInputAdded(id: String) = refreshApps()
        override fun onInputRemoved(id: String) = refreshApps()
        override fun onInputStateChanged(id: String, state: Int) = refreshApps()
    }

    /** HDMI inputs pinned to the home row by hand (hold OK in the Sources list): shown with or without a signal. */
    private fun pinnedInputs() = prefs.getStringSet("inputs_pinned", emptySet())!!

    /** "Show inputs with a signal": an input with a device on and sending comes into the row by itself, and leaves when it stops. */
    private fun liveInputs() = prefs.getBoolean("inputs_live", false)

    /**
     * The apps, and the inputs in the row: pinned ones, and with [liveInputs] the ones with a signal. The entries the
     * row and All apps are made of (All apps leaves inputs out). A change in an input's signal rebuilds the row (inputCallback).
     */
    private fun listed(): List<App> = apps + sources.filter { it.pkg in pinnedInputs() || liveInputs() && !it.offline }

    /** Once: after an update, the inputs in the row stay pinned, and the inputs drop out of row_hidden, where only apps go now. */
    private fun moveInputsToSources(inputs: List<App>) {
        val hidden = rowHiddenSet()
        val info = packageManager.getPackageInfo(packageName, 0)
        val pins = if (info.firstInstallTime == info.lastUpdateTime) pinnedInputs() // a new install: no tile to keep
            else pinsAfterSourcesUpdate(inputs.map { it.pkg to it.offline }, hidden, pinnedInputs())
        prefs.edit()
            .putStringSet("inputs_pinned", pins)
            .putStringSet("row_hidden", hidden.filterNot { it.startsWith(HDMI) }.toSet())
            .putBoolean("inputs_moved", true)
            .apply()
    }

    private fun togglePin(src: App) {
        val pinned = pinnedInputs()
        val on = src.pkg !in pinned
        prefs.edit().putStringSet("inputs_pinned", if (on) pinned + src.pkg else pinned - src.pkg).apply()
        renderApps()
        Toast.makeText(this, getString(if (on) R.string.input_added else R.string.input_removed), Toast.LENGTH_SHORT).show()
    }

    /** An app's name: from the app list when it is loaded, else from the package manager (null when the app is not there). */
    private fun appName(label: Map<String, String>, p: String): String? = label[p] ?: try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) { null }

    private fun sortedApps(): List<App> {
        // Streaming apps first by default, then alphabetical; manual order or usage overrides.
        val byDefault = compareBy<App> { DEFAULT_ORDER.indexOf(it.pkg).let { i -> if (i < 0) Int.MAX_VALUE else i } }
            .thenBy { it.label.lowercase() }
        if (prefs.getString("sort", "manual") == "usage") {
            return listed().sortedWith(compareByDescending<App> { prefs.getInt("n_" + it.pkg, 0) }.then(byDefault))
        }
        val order = prefs.getString("order", "")!!.split(',')
        // An input just pinned goes first, so it's visible without scrolling.
        return listed().sortedWith(compareBy<App> {
            order.indexOf(it.pkg).let { i -> if (i >= 0) i else if (it.pkg.startsWith(HDMI)) -1 else Int.MAX_VALUE }
        }.then(byDefault))
    }

    /**
     * Every app, logo only, on the same 8-column grid as the Continue Watching cards (one card = two
     * tiles), so 8 show at once and the row scrolls for the rest. All apps and Settings are in the top bar.
     */
    private fun rowAlign() = prefs.getString("row_align", "left")!!.takeIf { it in ROW_ALIGN } ?: "left"

    /**
     * A row shorter than the screen sits left, centred or right. A longer row always starts at the left:
     * centred, the scroller would push its first tiles out of reach.
     */
    private fun alignRow() {
        val content = appRow.parent as View
        (content.layoutParams as FrameLayout.LayoutParams).gravity =
            if (appTileCount() > rowTiles()) Gravity.START else ROW_ALIGN[rowAlign()]!!.second
        content.requestLayout()
    }

    private fun renderApps() {
        val focusedTag = currentFocus?.tag
        // Rebuilds can happen in the background (an app or HDMI device added); only take focus if the row had it.
        // First fill after a cold start: Android already gave the default focus to the top bar's first icon.
        val firstFill = appRow.childCount == 0 && currentFocus === controlButton
        val takeFocus = currentFocus == null || currentFocus?.parent === appRow || firstFill
        val gap = dp(GRID_GAP)
        val width = rowTileWidth()
        val tileH = if (isBannerStyle(iconStyle())) width * 9 / 16 else (dp(76) * rowScale()).toInt() // 16:9 like a banner
        // The row sits on the bottom of its space. A banner row is shorter, so lift it by half the difference: its
        // centre stays where the card row's is, between the clock and Continue Watching. A taller row (Large,
        // Largest) grows upward only, or it would cover Continue Watching's title.
        findViewById<View>(R.id.appScroll).apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(-24) + maxOf(0, dp(76) - tileH) / 2
            requestLayout()
        }
        appRow.removeAllViews()
        val hidden = rowHiddenSet()
        val apps = sortedApps().filter { inRow(it.pkg, hidden, it.extra) }.map { appTile(it, labeled = false) }
        // All apps closes the row: it isn't an app, so it can't be moved or removed (see appTileCount).
        val tiles = apps + tile(null, getDrawable(R.drawable.ic_apps)!!, true, ALL_APPS_TILE) { openAllApps() }
            .apply { contentDescription = getString(R.string.all_apps) }
        tiles.forEachIndexed { i, t ->
            t.id = View.generateViewId()
            appRow.addView(t, LinearLayout.LayoutParams(width, tileH).apply { if (i > 0) marginStart = gap })
            val own = t.onFocusChangeListener
            t.setOnFocusChangeListener { v, focused ->
                own.onFocusChange(v, focused)
                if (focused) lastApp = v
                showRowLabel(v, focused)
            }
        }
        showNames()
        alignRow()
        if (takeFocus) (tiles.firstOrNull { it.tag == focusedTag } ?: tiles[0]).requestFocus()
        if (!prefs.getBoolean("tip_move", false)) {
            prefs.edit().putBoolean("tip_move", true).apply()
            toast(getString(R.string.tip_move), long = true)
        }
    }

    /** Home row names: "focus" (under the focused tile only), "always" (in every tile) or "never". */
    private fun rowNames() = prefs.getString("names", "focus")!!

    /** "mono", "colour" or "banner". The old on/off "colour_icons" decides until a style has been picked. */
    private fun iconStyle() = iconStyleOf(prefs.getString("icon_style", null), prefs.getBoolean("colour_icons", false))

    private fun colourIcons() = iconStyle().let { it == "colour" || it == "banner" } // a monochrome banner row keeps the marks grey too

    /** A brand or app colour made deep enough to carry a white mark. */
    private fun deepen(c: Int) = Color.rgb((Color.red(c) * 0.6f).toInt(), (Color.green(c) * 0.6f).toInt(), (Color.blue(c) * 0.6f).toInt())

    /** "standard", "large" or "largest": how big the home row's tiles and banners are. */
    private fun rowSize() = prefs.getString("row_size", "standard")!!.takeIf { it in ROW_SIZES } ?: "standard"

    private fun rowTiles() = ROW_SIZES.getValue(rowSize()).second

    /** Width of a home row tile: [across] of them fill the screen, eight at Standard size. */
    private fun rowTileWidth(across: Int = rowTiles()) = (resources.displayMetrics.widthPixels - dp(96) - dp(GRID_GAP) * (across - 1)) / across

    /** How much bigger the row's tiles are than at Standard size: their height and the space around the mark grow with it. */
    private fun rowScale() = rowTileWidth().toFloat() / rowTileWidth(ROW_TILES)

    /**
     * Apple TV style: the app's own banner fills the tile, rounded. Only when the banner is at least as wide as a
     * Standard-size tile, or it would be upscaled and soft (4K); null then, and the tile shows the app's mark as usual.
     * Large and Largest stretch a banner of that width a little (most are 320 px, Largest is ~400 px on a 1080p TV).
     */
    private fun appBanner(a: App): Drawable? =
        AppPictures.read(this, a.pkg, banner = true) ?: try {
            packageManager.getActivityBanner(a.launch)
        } catch (e: Exception) {
            null
        }

    /** [art] is a banner-shaped icon pack picture; it skips the size check, as packs ship small artwork. */
    private fun bannerTile(a: App, art: Drawable? = null): View? {
        if (a.pkg.startsWith(HDMI)) return null
        val banner = art ?: appBanner(a) ?: return null
        val w = rowTileWidth()
        if (art == null && banner.intrinsicWidth in 1 until rowTileWidth(ROW_TILES)) return null
        // Drawn once, centre-cropped, at the tile's exact size: a row of banners then costs ~80 KB each, not the
        // banner's own size, and the full-size banner isn't kept.
        val h = w * 9 / 16
        val bw = banner.intrinsicWidth.takeIf { it > 0 } ?: w
        val bh = banner.intrinsicHeight.takeIf { it > 0 } ?: h
        val scale = maxOf(w.toFloat() / bw, h.toFloat() / bh)
        val dw = (bw * scale).toInt()
        val dh = (bh * scale).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        (banner as? BitmapDrawable)?.isFilterBitmap = true
        banner.setBounds((w - dw) / 2, (h - dh) / 2, (w - dw) / 2 + dw, (h - dh) / 2 + dh)
        banner.draw(Canvas(bmp))
        // Monochrome banner: grey at rest, in colour while selected, as the marks brighten in dark mode.
        val grey = iconStyle() == "bannermono"
        val rest = if (dark) 0.8f else 1f
        val pic = ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_XY
            if (grey) { colorFilter = GREYSCALE; alpha = rest }
        }
        // A colour banner rests dimmed a little, so the selected one, risen out of the row, also stands out in
        // brightness. The dim fades over the same 160 ms as the lift.
        val dim = View(this).apply { setBackgroundColor(Color.BLACK); alpha = if (grey) 0f else BANNER_DIM }
        val col = FrameLayout(this).apply {
            addView(pic, MATCH_PARENT, MATCH_PARENT)
            addView(dim, MATCH_PARENT, MATCH_PARENT)
            tag = a.pkg
            setOnClickListener { launch(a) }
        }
        style(col, dp(8), card = false, lift = 1.12f) { focused ->
            if (!grey) dim.animate().alpha(if (focused) 0f else BANNER_DIM).setDuration(160).start()
            if (!grey) return@style
            pic.colorFilter = if (focused) null else GREYSCALE
            pic.animate().alpha(if (focused) 1f else rest).setDuration(160).start()
        }
        return col
    }

    /** The home row shows marks only by default (see rowNames); the All apps grid always labels them. */
    private fun appTile(a: App, labeled: Boolean = true, window: Boolean = false): View {
        val component = if (a.pkg.startsWith(HDMI) || a.pkg.startsWith(SERVICE)) null else a.launch.component?.flattenToString()
        val bannerRow = !labeled && !window && isBannerStyle(iconStyle())
        if (bannerRow) {
            // Order: the person's uploaded banner, then banner-shaped pack art, then the app's own banner. All go
            // through bannerTile, so Banner and Monochrome banner treat them the same at every row size.
            val art = component?.takeIf { AppPictures.read(this, a.pkg, banner = true) == null }
                ?.let { iconPack?.banner(resources, it) }
            bannerTile(a, art)?.let { it.contentDescription = a.label; return it }
        }
        component?.let { iconPack?.icon(resources, it) }?.let { packed ->
            // A person's uploaded icon keeps precedence over a globally selected pack.
            if (labeled || bannerRow || AppPictures.read(this, a.pkg, banner = false) == null) {
                val drawable = customIcon(a.pkg) ?: packed
                if (!colourIcons()) drawable.colorFilter = GREYSCALE
                return tile(a.label.takeIf { labeled }, drawable, false, a.pkg) { launch(a) }
                    .apply { contentDescription = a.label }
            }
        }
        val logo = LOGOS[a.pkg]
        val custom = (if (!labeled && !a.pkg.startsWith(HDMI) && !a.pkg.startsWith(SERVICE) && !isBannerStyle(iconStyle())) AppPictures.read(this, a.pkg, banner = false) else null)
            ?.apply { if (!colourIcons()) colorFilter = GREYSCALE }
            ?: customIcon(a.pkg)
        val name = a.label.takeIf { labeled }
        // Colour mode keeps the same marks, tinted with the brand colour (or the colour the app's icon is mostly).
        val colour = colourIcons()
        // A banner style, an app with no banner: its own colour behind its mark in white, so the row doesn't mix pictures
        // and grey squares. HDMI tiles keep the plain mark.
        val onColour = !labeled && isBannerStyle(iconStyle()) && !a.pkg.startsWith(HDMI)
        val t = when {
            custom != null -> tile(name, custom, false, a.pkg) { launch(a) }
            a.pkg.startsWith(HDMI) -> tile(name, a.icon, true, a.pkg,
                tint = BRAND_COLOURS[hdmiIcon(a.label, true)]?.takeIf { colour }) { launch(a) }
            a.pkg.startsWith(SERVICE) -> tile(name, a.icon, true, a.pkg, tint = BRAND_COLOURS[a.pkg]?.takeIf { colour }) { launch(a) }
            logo != null -> tile(name.takeIf { !logo.second }, getDrawable(logo.first)!!, true, a.pkg,
                wordmarkInset = if (!logo.second) null else wordmarkInset(labeled),
                tint = if (onColour && BRAND_COLOURS[a.pkg] != null) Color.WHITE else BRAND_COLOURS[a.pkg]?.takeIf { colour }) { launch(a) }
                .also { if (onColour) BRAND_COLOURS[a.pkg]?.let { c -> it.backgroundTintList = ColorStateList.valueOf(deepen(c)) } }
            else -> cachedGlyph(a)?.let { g ->
                val accent = cachedAccent(a)
                val wordmark = g.intrinsicWidth >= g.intrinsicHeight * WORDMARK_RATIO
                tile(name.takeIf { !wordmark }, g, true, a.pkg, wordmarkInset = if (wordmark) wordmarkInset(labeled) else null,
                    tint = if (onColour && accent != null) Color.WHITE else if (colour) accent else null) { launch(a) }
                    .also { if (onColour && accent != null) it.backgroundTintList = ColorStateList.valueOf(deepen(accent)) }
            }
                ?: if (colour || onColour) tile(name, a.icon.constantState?.newDrawable(resources) ?: a.icon, false, a.pkg) { launch(a) }
                // A copy: greying the shared icon itself would keep it grey after switching to colour.
                else tile(name, (a.icon.constantState?.newDrawable(resources) ?: a.icon).mutate().apply { colorFilter = GREYSCALE }, false, a.pkg) { launch(a) }
        }
        t.contentDescription = a.label
        return t
    }

    /** Side margin of a wordmark in its tile: it fits by width, so this sets its size. */
    private fun wordmarkInset(labeled: Boolean) = if (labeled) dp(28) else (dp(14) * rowScale()).toInt()

    /** "App names: Always": a name under every tile, same width and gap as the tiles, so they line up. */
    private fun showNames() {
        val row = findViewById<LinearLayout>(R.id.nameRow)
        val names = rowNames()
        val always = names == "always"
        row.visibility = if (always) View.VISIBLE else View.GONE
        findViewById<View>(R.id.rowLabel).visibility = if (names == "focus") View.VISIBLE else View.GONE
        row.removeAllViews()
        if (!always) return
        for (i in 0 until appRow.childCount) {
            val t = appRow.getChildAt(i)
            row.addView(fittingLabel(t.contentDescription.toString(), 13f).apply {
                gravity = Gravity.CENTER
                alpha = if (dark) 0.85f else 1f
                ink(this, appsInk)
            }, LinearLayout.LayoutParams(t.layoutParams as LinearLayout.LayoutParams).apply { height = MATCH_PARENT })
        }
        row.post { fitInk() } // measured again over the names' own place on the wallpaper
    }

    /** Slides the shared name label under the focused row tile; fades it out once focus leaves the row. */
    private fun showRowLabel(v: View, focused: Boolean) {
        val label = findViewById<FittingLabel>(R.id.rowLabel)
        if (rowNames() == "always") { // the names under every tile: only the selected tile's name scrolls, if it is too wide
            val names = findViewById<LinearLayout>(R.id.nameRow)
            val at = appRow.indexOfChild(v)
            for (i in 0 until names.childCount) (names.getChildAt(i) as? FittingLabel)?.setActive(focused && !editing && i == at)
        }
        if (focused && !editing && rowNames() == "focus") {
            // Name and place change together, or moving quickly shows the next name under the previous tile for a frame.
            // Posted only on first render, when focus lands before layout and every width is still 0. A post that runs
            // after focus moved on is skipped, or it would show this old name while a newer tile is selected.
            val place = {
                label.text = v.contentDescription
                label.box = v.width // the name stays inside its tile: when it is wider it scrolls
                label.translationX = v.left + v.width / 2f - label.width / 2f
                label.setActive(true)
                ink(label, appsInk) // the row's colour (see fitInk): one colour, not a new one under each tile
            }
            if (v.width > 0 && label.width > 0) place() else v.post { if (v.isFocused) place() }
            label.animate().alpha(if (dark) 0.85f else 1f).setDuration(160).start()
        } else {
            ui.post {
                if (currentFocus?.parent !== appRow || editing) {
                    label.animate().alpha(0f).setDuration(120).start()
                    label.setActive(false)
                }
            }
        }
    }

    /** White card: logo on top, name underneath. With no label the mark sits alone, centred, at one size. */
    private fun tile(label: String?, icon: Drawable, mono: Boolean, tag: String, wordmarkInset: Int? = null, tint: Int? = null, onClick: () -> Unit): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val img = ImageView(this).apply {
            setImageDrawable(icon.mutate())
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (mono) setColorFilter(tint ?: fg)
        }
        val text = label?.let {
            fittingLabel(it, 13f).apply {
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(7), dp(6), 0)
            }
        }
        // Same card as light mode; in dark the marks rest slightly dimmed and brighten with focus.
        val restLogo = if (dark) 0.8f else 1f
        val restText = if (dark) 0.65f else 1f
        img.alpha = restLogo
        text?.alpha = restText
        style(col, dp(8), card = true) { focused ->
            text?.setActive(focused) // a name too wide for the tile scrolls while it is selected
            if (!dark) return@style
            img.animate().alpha(if (focused) 1f else restLogo).setDuration(160).start()
            text?.animate()?.alpha(if (focused) 1f else restText)?.setDuration(160)?.start()
        }
        if (text == null) {
            // Icons share one height. Wordmarks fit by width instead, or they shrink to a sliver: one in a square
            // viewport (the vector logos) crops its empty top and bottom, one already cut to the mark just fits.
            if (wordmarkInset != null) {
                img.scaleType = if (icon.intrinsicWidth > icon.intrinsicHeight) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                img.setPadding(wordmarkInset, 0, wordmarkInset, 0)
            } else {
                val s = rowScale() // only home row tiles have no name: All apps keeps its one size
                val v = ((if (isBannerStyle(iconStyle())) dp(8) else dp(20)) * s).toInt() // banner rows are shorter
                val h = (dp(16) * s).toInt()
                img.setPadding(h, v, h, v)
            }
            col.addView(img, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            col.addView(img, LinearLayout.LayoutParams(MATCH_PARENT, dp(26)))
            col.addView(text, LinearLayout.LayoutParams(MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        col.tag = tag
        col.setOnClickListener { onClick() }
        return col
    }

    /**
     * A mono mark from an adaptive icon's foreground layer (its symbol, without the coloured backplate),
     * cropped to the safe zone. Brightness becomes opacity: the light symbol becomes the mark, and dark
     * details in it (a note inside a circle) become holes, so the mono tint keeps them. Null for old
     * single-layer icons and for photo-like layers that fill the square, which keep the greyscale look.
     */
    private fun glyph(icon: Drawable): Bitmap? {
        val fg = (icon as? AdaptiveIconDrawable)?.foreground ?: return null
        val size = dp(96) // large, so a small symbol is still sharp after trimming and scaling up
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        // Layers are 108dp with the symbol inside the middle 72dp; drawing at 1.5x crops to that.
        fg.setBounds(-size / 4, -size / 4, size * 5 / 4, size * 5 / 4)
        fg.draw(Canvas(bmp))
        val px = IntArray(size * size)
        bmp.getPixels(px, 0, size, 0, 0, size, size)
        if (px.count { Color.alpha(it) > 200 } > px.size * 0.7) return null // a picture, not a symbol
        val alpha = FloatArray(px.size) { i ->
            val c = px[i]
            Color.alpha(c) * (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f
        }
        val peak = alpha.max().takeIf { it > 0f } ?: return null
        // Stretch so the brightest part is fully opaque: an orange symbol shouldn't look dimmer than a white one.
        for (i in px.indices) px[i] = Color.argb((alpha[i] * 255f / peak).toInt().coerceAtMost(255), 255, 255, 255)
        bmp.setPixels(px, 0, size, 0, 0, size, size)
        // Trim to the visible mark (as a square, centred), so small symbols fill the tile like the logos do. A wordmark
        // (Disney+) keeps its own shape: squared, it would fit the tile by its empty height and come out small.
        val on = px.indices.filter { Color.alpha(px[it]) > 40 }.ifEmpty { return null }
        val l = on.minOf { it % size }; val r = on.maxOf { it % size }
        val t = on.minOf { it / size }; val b = on.maxOf { it / size }
        if (r - l + 1 >= (b - t + 1) * WORDMARK_RATIO) return Bitmap.createBitmap(bmp, l, t, r - l + 1, b - t + 1)
        val side = maxOf(r - l, b - t) + 1
        val x = ((l + r + 1 - side) / 2).coerceIn(0, size - side)
        val y = ((t + b + 1 - side) / 2).coerceIn(0, size - side)
        return Bitmap.createBitmap(bmp, x, y, side, side)
    }

    /** glyph() walks every pixel, too slow to redo on each row rebuild; kept per app until the app changes. */
    private fun cachedGlyph(a: App): Drawable? {
        val bmp = if (a.pkg in GLYPHS) GLYPHS[a.pkg] else glyph(a.icon).also { GLYPHS[a.pkg] = it }
        return bmp?.let { BitmapDrawable(resources, it) }
    }

    /**
     * The colour an icon is mostly, for tinting its mark: the biggest hue among its vivid pixels (backplate
     * included, which is where most apps keep their colour). Null if it's all greys, or too close to the
     * card colour to read on it; the mark then stays the theme's mono colour.
     */
    private fun accent(icon: Drawable): Int? {
        val size = 32
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        icon.constantState?.newDrawable(resources)?.apply { setBounds(0, 0, size, size) }?.draw(Canvas(bmp)) ?: return null
        val px = IntArray(size * size).also { bmp.getPixels(it, 0, size, 0, 0, size, size) }
        bmp.recycle()
        val hsv = FloatArray(3)
        val buckets = px.filter { Color.alpha(it) > 200 }
            .filter { Color.colorToHSV(it, hsv); hsv[1] > 0.35f && hsv[2] > 0.3f }
            .groupBy { Color.colorToHSV(it, hsv); (hsv[0] / 30).toInt() } // 12 hue buckets
        val top = buckets.values.maxByOrNull { it.size }?.takeIf { it.size > px.size / 20 } ?: return null
        return Color.rgb(top.sumOf { Color.red(it) } / top.size, top.sumOf { Color.green(it) } / top.size, top.sumOf { Color.blue(it) } / top.size)
    }

    /** accent() per app, kept like GLYPHS; the contrast check is per theme, so it runs on every use. */
    private fun cachedAccent(a: App): Int? {
        val c = if (a.pkg in ACCENTS) ACCENTS[a.pkg] else accent(a.icon).also { ACCENTS[a.pkg] = it }
        val lum = c?.let { Color.luminance(it) } ?: return null
        return c.takeIf { if (dark) lum > 0.08f else lum < 0.6f }
    }

    /** Optional per-theme icons: assets/icons/<package>_dark.png, <package>_light.png, or <package>.png. */
    private fun customIcon(pkg: String): Drawable? =
        listOf("icons/${pkg}_${if (dark) "dark" else "light"}.png", "icons/$pkg.png").firstNotNullOfOrNull { path ->
            try {
                assets.open(path).use { Drawable.createFromStream(it, null) }
            } catch (e: IOException) {
                null
            }
        }

    // ---------- holding OK, and editing the apps row ----------

    /**
     * Hold detection lives here, not in View long-click: this TV's remote doesn't reliably trigger the
     * framework's long-press timer. We treat the first auto-repeat of OK as "held"; the long-click
     * listener in style() is a fallback for remotes that send no repeats. [holdFired] stops both firing.
     */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) systemHomePress.interruptedBy(e.keyCode)
        val before = currentFocus
        val used = routeKey(e)
        // Android plays the move sound only for keys nobody took. Our rows and homeNav take them, so play it
        // here when focus moved. A key nobody took gets Android's own sound, so never both.
        val after = currentFocus
        if (used && e.action == KeyEvent.ACTION_DOWN && after != null && after !== before) navSound(after, e)
        return used
    }

    /** The system's focus-move sound for a D-pad key; while held, its repeat sounds (Android 12+). */
    private fun navSound(v: View, e: KeyEvent) {
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> return
        }
        v.playSoundEffect(
            if (Build.VERSION.SDK_INT >= 31) SoundEffectConstants.getConstantForFocusDirection(dir, e.repeatCount > 0)
            else SoundEffectConstants.getContantForFocusDirection(dir)
        )
    }

    private fun routeKey(e: KeyEvent): Boolean {
        if (!ready) return super.dispatchKeyEvent(e)
        photoPreview?.let { preview ->
            val released = e.action == KeyEvent.ACTION_UP && !e.isCanceled
            return when (e.keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (released && preview.shown) finishPhotoPreview(true)
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (released && preview.choices.size > 1) {
                        val step = if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                        preview.index = (preview.index + step + preview.choices.size) % preview.choices.size
                        showPhotoPreview(preview)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> true
                else -> super.dispatchKeyEvent(e)
            }
        }
        if (wallPreview != null) { // a picked wallpaper shown whole: any button brings the panel back
            if (e.action == KeyEvent.ACTION_UP) endWallPreview()
            return true
        }
        val panel = cvteSourcePanel
        if (panel != null && !editing && !controls.open &&
            settingsScrim.visibility != View.VISIBLE && allApps.visibility != View.VISIBLE &&
            Remap.cvteSourceKey(e.keyCode, e.scanCode, Remap.all(this))) {
            if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) openCvteSources(panel)
            return true
        }
        val confirm = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER ||
            e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (controls.open && controls.key(e)) return true
        if (movingRow != null && rowMoveKey(e, confirm)) return true
        if (confirm) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) holdFired = false
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount > 0) {
                if (!holdFired) currentFocus?.let { fireHold(it) }
                return true
            }
            if (e.action == KeyEvent.ACTION_UP && holdFired) {
                currentFocus?.isPressed = false
                return true
            }
        }
        // The settings panel is a vertical list: Left/Right step a row's value (its tag, see settingsRow) and
        // never leak focus to the home screen behind it. The PIN boxes and the city search box use them themselves.
        if (settingsScrim.visibility == View.VISIBLE && currentFocus !is EditText &&
            (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        ) {
            @Suppress("UNCHECKED_CAST")
            if (e.action == KeyEvent.ACTION_DOWN) (currentFocus?.tag as? (Int) -> Unit)?.let {
                it(if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                currentFocus?.let { v -> navSound(v, e) } // a value step sounds like a move
            }
            return true
        }
        // By title, the title is a pill you select: Left and Right (or OK) show another source.
        if (currentFocus === watchTitle && (confirm || e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) cycleSource(if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
            return true
        }
        if (editing && editKey(e, confirm)) return true
        if (e.action == KeyEvent.ACTION_DOWN && settingsScrim.visibility != View.VISIBLE && allApps.visibility != View.VISIBLE) {
            isl.cueRepeat = e.repeatCount
            currentFocus?.let { homeNav(it, e.keyCode) }?.let { it.requestFocus(); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    /**
     * The home screen is three rows: top bar, apps, Continue Watching. Left/Right stay inside a row.
     * The apps row wraps round: Right from the last app goes to the first, Left from the first to the last; other row
     * ends stop focus. Up/Down move between
     * rows and land where you last were, not on whatever happens to sit nearest on screen.
     * Returns the view to focus (itself = stay), or null to let Android handle the key.
     */
    private fun homeNav(v: View, key: Int): View? {
        fun alive(x: View?) = x?.takeIf { it.isAttachedToWindow }
        val apps = alive(lastApp)?.takeIf { it.parent === appRow } ?: appRow.getChildAt(0)
        val cards = if (watchScroll.visibility != View.VISIBLE) null
            else alive(shows.last) ?: (watchRow.getChildAt(0) as? ViewGroup)?.getChildAt(0)
        val title = watchTitle.takeIf { it.isFocusable && it.visibility == View.VISIBLE }
        val isle = isl.cue.takeIf { it.visibility == View.VISIBLE }
        // The shade button can be hidden: then Up goes to Cue, or nowhere.
        val top = alive(lastTop)?.takeIf { it.visibility == View.VISIBLE } ?: controlButton.takeIf { it.visibility == View.VISIBLE } ?: isle ?: v
        return when {
            v === isl.cue -> isl.key(key, apps ?: cards) // its rows and cells (see cueKey)
            v === controlButton -> when (key) { // top bar
                KeyEvent.KEYCODE_DPAD_DOWN -> apps ?: cards ?: v // the apps row can be empty (all hidden)
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT -> v
                KeyEvent.KEYCODE_DPAD_LEFT -> isle ?: v
                else -> null
            }
            v.parent === appRow -> when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> top
                KeyEvent.KEYCODE_DPAD_DOWN -> title ?: cards ?: v
                KeyEvent.KEYCODE_DPAD_LEFT -> if (appRow.indexOfChild(v) == 0) appRow.getChildAt(appRow.childCount - 1) else null
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (appRow.indexOfChild(v) == appRow.childCount - 1) appRow.getChildAt(0) else null
                else -> null
            }
            v === watchTitle -> when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> apps ?: top
                KeyEvent.KEYCODE_DPAD_DOWN -> cards ?: v
                else -> null
            }
            // A card: in the shows row, or in a Per channel row under it (Up and Down go from row to row).
            v.getTag(R.id.watchRow) is Prog -> {
                val row = v.parent.parent as ViewGroup
                val i = row.indexOfChild(v.parent as View)
                val rows = stacked()
                val at = rows.indexOfFirst { it.row === row } // -1: the shows row
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> when (at) {
                        -1 -> title ?: apps ?: top
                        0 -> cards ?: v
                        else -> rows[at - 1].landing() ?: v
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> rows.getOrNull(at + 1)?.landing() ?: v
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (i == 0) v else null
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (i == row.childCount - 1) v else null
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Overlays (All apps, launcher settings) sit on top of the home rows; keep focus from slipping behind them. */
    internal fun homeFocusable(on: Boolean) {
        EqBars.covered = !on // Cue's bars are a surface on top of the window: they'd show through the overlay
        home.descendantFocusability =
            if (on) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }

    private fun fireHold(v: View) {
        holdFired = true
        v.cancelLongPress()
        v.isPressed = false
        onHold(v)
    }

    /** What holding OK does depends on what's focused. */
    private fun onHold(v: View) {
        val tag = v.tag as? String
        when {
            recentAppsOpen -> if (tag != null && v.parent?.parent === recentWindowRow) recentMenu(v, tag)
            allApps.visibility == View.VISIBLE && choosing != null -> Unit
            allApps.visibility == View.VISIBLE && tag != null -> gridMenu(v, tag)
            controls.owns(v) -> controls.hold(v)
            v.parent === appRow && tag != ALL_APPS_TILE -> appMenu(v)
            v.getTag(R.id.watchRow) is Prog -> (v.getTag(R.id.watchRow) as Prog).takeIf { it.group != SKELETON }?.let { watchMenu(v, it) }
            v === isl.cue -> isl.hold()
        }
    }

    /**
     * Hold OK on an app in All apps: put it at the front of the row (adding it if it was left out), change its picture,
     * open its App info, or uninstall it. Picture and App info live here only; the home row's menu is about the row.
     */
    private fun gridMenu(v: View, pkg: String) {
        val app = apps.firstOrNull { it.pkg == pkg }
        val listed = app != null && inRow(pkg, rowHiddenSet(), app.extra)
        holdMenu(v, listOfNotNull(
            getString(if (listed) R.string.move_to_front else R.string.add_to_row) to {
                putInRow(pkg, true)
                saveOrder(listOf(pkg) + sortedApps().map { it.pkg }.filter { it != pkg })
                closeAllApps()
                appRow.getChildAt(0)?.requestFocus() // show the app just pinned
            },
            if (pkg.startsWith(HDMI)) null else getString(R.string.change_app_picture) to {
                val name = v.contentDescription.toString()
                closeAllApps()
                appPictures(pkg, name)
            },
            if (pkg.startsWith(HDMI)) null else getString(R.string.app_info) to {
                openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
            },
            if (canUninstall(pkg)) getString(R.string.uninstall) to { uninstall(pkg) } else null,
        ))
    }

    /** Hold OK on a row app: Move (rearrange the row), Remove from row (stays in All apps), Uninstall. */
    private fun appMenu(v: View) {
        val pkg = v.tag as String
        holdMenu(v, listOfNotNull(
            getString(R.string.move) to { startEdit(grab = v) },
            getString(R.string.remove_from_row) to {
                val i = appRow.indexOfChild(v)
                // An input just unpins: it is in the Sources list anyway, so there is nothing to hide.
                if (pkg.startsWith(HDMI)) prefs.edit().putStringSet("inputs_pinned", pinnedInputs() - pkg).apply()
                else putInRow(pkg, false)
                renderApps()
                appRow.getChildAt(minOf(i, appRow.childCount - 1))?.requestFocus()
                toast(getString(R.string.removed_from_row))
            },
            if (canUninstall(pkg)) getString(R.string.uninstall) to { uninstall(pkg) } else null,
        ))
    }

    /** Apps the user installed, and system apps that have an update on top. Never Plume or an HDMI tile. */
    private fun canUninstall(pkg: String): Boolean {
        if (pkg == packageName || pkg.startsWith(HDMI)) return false
        return try {
            val flags = packageManager.getApplicationInfo(pkg, 0).flags
            flags and ApplicationInfo.FLAG_SYSTEM == 0 || flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
        } catch (_: Exception) { false }
    }

    private fun appPictures(pkg: String, name: String) {
        if (settingsScrim.visibility != View.VISIBLE) showPanel()
        showPage(getString(R.string.change_app_picture), listOf(
            page(getString(R.string.app_picture_icon), getString(R.string.app_picture_icon_hint)) { uploadAppPicture(pkg, name, false) },
            page(getString(R.string.banner), getString(R.string.app_picture_banner_hint)) { uploadAppPicture(pkg, name, true) },
            page(getString(R.string.reset_app_picture)) {
                AppPictures.reset(this, pkg)
                renderApps()
                appPictures(pkg, name)
            },
        ), crumb = name) {
            closeLauncherSettings()
            (0 until appRow.childCount).map { appRow.getChildAt(it) }.firstOrNull { it.tag == pkg }?.requestFocus()
        }
    }

    private fun uploadAppPicture(pkg: String, name: String, banner: Boolean) {
        val ip = lanAddress() ?: return toast(getString(R.string.connect_network), long = true)
        if (settingsScrim.visibility != View.VISIBLE) showPanel()
        val active = AtomicBoolean(true)
        val status = label(getString(R.string.waiting_app_picture), 14f).apply { gravity = Gravity.CENTER; maxLines = 2 }
        val server = try {
            UploadServer(File.createTempFile("app-picture-", ".tmp", cacheDir), imagesOnly = true) { file, _ ->
                if (!active.get()) return@UploadServer null
                val bitmap = AppPictures.fit(file, banner) ?: return@UploadServer null
                val saved = try {
                    AppPictures.save(AppPictures.file(this, pkg, banner), bitmap) { active.get() }
                } finally { bitmap.recycle() }
                if (!saved) return@UploadServer null
                ui.post {
                    if (!active.get() || isDestroyed) return@post
                    renderApps()
                    status.text = getString(R.string.app_picture_added)
                }
                name
            }
        } catch (_: IOException) { return toast(getString(R.string.upload_failed), long = true) }
        upload = server
        val url = "http://$ip:${server.port}/${server.code}"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ImageView(this@MainActivity).apply { setImageBitmap(qrBitmap(url, dp(200))) })
            addView(label(url, 14f).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(4)) })
            addView(label(getString(R.string.scan_hint), 12f).apply { gravity = Gravity.CENTER; maxLines = 3 })
            addView(status.apply { setPadding(0, dp(12), 0, 0) })
        }
        showPage(getString(if (banner) R.string.banner else R.string.app_picture_icon),
            listOf(page(getString(R.string.done)) { appPictures(pkg, name) }), top = box, crumb = name) { appPictures(pkg, name) }
        pageExit = {
            active.set(false)
            server.stop()
            if (upload === server) upload = null
        }
    }

    private fun uninstall(pkg: String) {
        try {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", pkg, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.cant_uninstall), Toast.LENGTH_SHORT).show()
        }
    }

    /** Hold OK on a Continue Watching card: hide the show, or open its app rather than the episode. */
    private fun watchMenu(v: View, p: Prog) {
        val row = rowKeyOf(v)
        holdMenu(v, listOfNotNull(
            getString(if (fromRow(p)) R.string.hide_show else R.string.remove_from_cw) to { hideWatch(p) },
            // Seerr's cards: the request dialog, while there is something to ask for (a single press opens its page later).
            // A show partly there can still get its other seasons; the dialog says what is left.
            if (p.tmdb != null && (Seerr.requestable(p.status) || (p.kind == "tv" && p.status == Seerr.STATUS_PARTIAL)))
                getString(R.string.seerr_request_menu) to { requestSeerr(p) } else null,
            if (row == null || rowKeys().size < 2) null else getString(R.string.move_row) to { startRowMove(row) },
            p.pkg?.let { pkg ->
                getString(R.string.open_app) to {
                    (packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg))
                        ?.let { startActivity(it) }
                    Unit
                }
            },
        ))
    }

    private var activeMenu: PopupWindow? = null

    /** A small Plume-styled menu just above [anchor] (under it when [below]); Back closes it. [rows] builds its rows. */
    /** The card under a menu or the top bar's edit panel: glass, or the theme's solid card. */
    internal fun menuSurface(): LinearLayout = if (glassActive()) glassSurface(dp(14).toFloat()) else LinearLayout(this).apply {
        background = if (dark) rimCard(dp(12), false, solid = true) else GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(0xFFF7F8FA.toInt())
        }
        elevation = if (dark) 0f else dp(8).toFloat()
    }

    private fun popupMenu(anchor: View, below: Boolean = false, focus: Int = 0, rows: (dismiss: () -> Unit) -> List<View>) {
        val list = menuSurface()
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(6), dp(6), dp(6), dp(6))
        val menu = PopupWindow(list, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, true)
        activeMenu = menu
        menu.setOnDismissListener { if (activeMenu === menu) activeMenu = null }
        rows { menu.dismiss() }.forEachIndexed { i, row ->
            list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (i > 0) topMargin = dp(2)
            })
            row.minimumHeight = dp(40)
        }
        // As wide as the longest item, never narrower than the tile or card it opens from.
        // A very long translation wraps onto two lines instead of stretching across the screen.
        list.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        menu.width = list.measuredWidth.coerceIn(anchor.width, maxOf(anchor.width, dp(360)))
        list.measure(View.MeasureSpec.makeMeasureSpec(menu.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        menu.elevation = if (dark) 0f else dp(8).toFloat()
        // Over the anchor's left edge, but kept inside the row's 48 dp side margin near the right of the screen.
        val x = minOf(at[0], resources.displayMetrics.widthPixels - dp(48) - menu.width)
        val fitsBelow = at[1] + anchor.height + dp(8) + list.measuredHeight <= resources.displayMetrics.heightPixels - dp(8)
        val y = if (below && fitsBelow) at[1] + anchor.height + dp(8) else maxOf(dp(8), at[1] - list.measuredHeight - dp(8))
        menu.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        list.getChildAt(focus.coerceIn(0, list.childCount - 1)).requestFocus()
    }

    /** A menu of [items]. [holds] (by position, null for none) is what holding OK on an item does. */
    internal fun holdMenu(anchor: View, items: List<Pair<String, () -> Unit>>, below: Boolean = false, holds: List<(() -> Unit)?> = emptyList()) =
        popupMenu(anchor, below) { dismiss ->
            items.mapIndexed { i, (name, action) ->
                settingsRow(name, "") { dismiss(); action() }.also { row -> holds.getOrNull(i)?.let { onHoldOk(row) { dismiss(); it() } } }
            }
        }

    /**
     * Holding OK on a row in a menu: the first repeat of OK, or the long click on remotes that send no repeats.
     * [holdFired] then keeps the OK that is let go, back on the home screen, from clicking what is under the menu.
     */
    private fun onHoldOk(row: View, run: () -> Unit) {
        var fired = false
        val hold = { if (!fired) { fired = true; holdFired = true; run() } }
        row.setOnKeyListener { _, code, e ->
            val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (ok && e.action == KeyEvent.ACTION_DOWN && e.repeatCount > 0) { hold(); true } else false
        }
        row.setOnLongClickListener { hold(); true }
    }

    // ---------- the control center (see ControlCenter) ----------

    internal val controls by lazy { ControlCenter(homeHost) }

    private fun hasSources() = sources.isNotEmpty() || cvteSourcePanel != null

    private fun plumeStatus() = getString(R.string.cc_whats_new).takeIf { notesUnseen() }

    /** The control center on the home screen: glass over the wallpaper, a view over the page, keys from routeKey. */
    private val homeHost = object : ControlHost {
        override val context: Context get() = this@MainActivity
        override val ink get() = panelInk()
        override val routesKeys = false
        override fun dp(v: Int) = this@MainActivity.dp(v)
        override fun surface() = menuSurface()
        override fun label(text: String, size: Float) = this@MainActivity.label(text, size)
        override fun shadow(t: TextView) = panelShadow(t)
        override fun items() = controlItems(this@MainActivity, homeActions)
        override fun attach(panel: View, width: Int, edgeX: Int, edgeY: Int) =
            findViewById<FrameLayout>(R.id.root).addView(panel, FrameLayout.LayoutParams(width, MATCH_PARENT, Gravity.END).apply {
                setMargins(0, edgeY, edgeX, edgeY)
            })
        override fun detach(panel: View) = findViewById<FrameLayout>(R.id.root).removeView(panel)
        override fun opened() = homeFocusable(false)
        override fun closed() {
            homeFocusable(true)
            topFocus().requestFocus()
        }
        override fun focused(panel: View): View? = currentFocus
    }

    private val homeActions = object : ControlActions {
        override fun settings(action: String, also: String?) = openSettings(action, also = also)
        override fun plumeSettings() = openLauncherSettings()
        override fun screensaver() = startScreensaver()
        override fun recents() = openAllApps(recent = true)
        override fun timerStarted(key: String) = isl.started(key)
        override fun customTimer() { showPanel(); isl.customTimer(::closeLauncherSettings) }
        override fun liveGames() { showPanel(); pickLiveNow() }
        override fun homeDevices() { showPanel(); pickHomeDevices(back = ::closeLauncherSettings) }
        override fun power(anchor: View) = powerDialog(anchor)
        override fun media() = isl.media
        override fun plumeStatus() = this@MainActivity.plumeStatus()
        override val pinsInputs = true
        override fun pinInput(pkg: String) { sources.firstOrNull { it.pkg == pkg }?.let(::togglePin) }
    }

    /**
     * The system's own power dialog (power off, restart; Cancel leaves everything as it was). Only the Home button service can
     * ask for it, so without the service the icon offers to turn that on.
     */
    private fun powerDialog(anchor: View) {
        val service = HomeOverride.running
            ?: return holdMenu(anchor, listOf(getString(R.string.power_needs_home) to { turnOnHomeButton() }), below = true)
        Remap.powerMenu(service)
    }

    /** A menu row with [icon] before its name. The row is a column (name line, then choices), so the icon goes in the name line. */
    private fun rowIcon(row: View, icon: Drawable?) = row.also {
        ((it as ViewGroup).getChildAt(0) as LinearLayout).addView(ImageView(this).apply {
            setImageDrawable(icon)
            setColorFilter(if (dark) DARK_TEXT_2 else fg)
        }, 0, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
    }

    private fun openCvteSources(panel: Intent) {
        try {
            startActivity(panel)
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.tv_sources_failed))
        } catch (_: SecurityException) {
            toast(getString(R.string.tv_sources_failed))
        }
    }

    /** The row's apps, without the All apps tile at its end. */
    private fun appTileCount() = appRow.childCount - if (appRow.getChildAt(appRow.childCount - 1)?.tag == ALL_APPS_TILE) 1 else 0

    /**
     * Editing the apps row, from Move in an app's hold menu: OK picks a tile up or puts it down, Left and Right move the
     * one held, and editing goes on (OK on another tile picks that one up) until Back. While a tile is held, the
     * others fade, so the one moving stands out.
     */
    private fun startEdit(grab: View?) {
        editing = true
        appsTitle.visibility = View.VISIBLE
        (grab ?: appRow.getChildAt(0)).requestFocus()
        setGrabbed(grab)
    }

    private fun setGrabbed(v: View?) {
        grabbed = v
        for (i in 0 until appRow.childCount) appRow.getChildAt(i).let { fadeTile(it, v != null && it !== v) }
        appsTitle.text = editHint(held = v != null)
        // Laid out only once shown: build the line again at its real width, so the right side reaches the edge.
        appsTitle.post { if (editing && grabbed === v) appsTitle.text = editHint(held = v != null) }
    }

    // The faded tiles' own image and text alphas, to put back. Their content fades, not the tile view, so no row-wide
    // offscreen buffer is drawn each frame (see the GPU budget in CLAUDE.md).
    private val tileAlphas = java.util.WeakHashMap<View, Float>()

    private fun fadeTile(tile: View, faded: Boolean) {
        fun walk(v: View) {
            if (v is ImageView || v is TextView) {
                if (faded) {
                    tileAlphas.getOrPut(v) { v.alpha }
                    v.animate().alpha(.3f).setDuration(150).start()
                } else tileAlphas.remove(v)?.let { v.animate().alpha(it).setDuration(150).start() }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(tile)
    }

    /**
     * The keys while editing, as key caps and arrows with a word each. What moves the tile sits on the left, over the
     * row; OK and Back on the right, across from it (a spacer fills the line between them).
     */
    private fun editHint(held: Boolean): CharSequence {
        val size = (appsTitle.textSize * 1.25f).toInt()
        fun part(build: SpannableStringBuilder.() -> Unit) = SpannableStringBuilder().apply(build)
        fun SpannableStringBuilder.icon(res: Int) = append(" ", KeyIcon(getDrawable(res)!!.mutate(), size), 0)
        fun SpannableStringBuilder.cap(key: Int) =
            append(getString(key), KeyCap(dp(1).toFloat(), dp(5).toFloat(), dp(2).toFloat(), dp(4).toFloat(), scale = .8f), 0)
        fun SpannableStringBuilder.says(word: Int) = append(" ").append(getString(word))
        val left = part {
            if (held) { icon(R.drawable.ms_chevron_left); icon(R.drawable.ms_chevron_right); says(R.string.edit_move) }
            else { cap(R.string.edit_ok); says(R.string.edit_pick_up) }
        }
        val right = part {
            if (held) { cap(R.string.edit_ok); says(R.string.edit_place); append("      ") }
            cap(R.string.edit_back); says(R.string.done)
        }
        val room = appsTitle.width - appsTitle.paddingLeft - appsTitle.paddingRight -
            android.text.Layout.getDesiredWidth(left, appsTitle.paint) - android.text.Layout.getDesiredWidth(right, appsTitle.paint)
        return SpannableStringBuilder(left).append(" ", KeyIcon(android.graphics.drawable.ColorDrawable(0), maxOf(dp(24), room.toInt() - 1)), 0).append(right)
    }

    private fun endEdit() {
        setGrabbed(null)
        editing = false
        appsTitle.visibility = View.GONE
        val row = (0 until appTileCount()).map { appRow.getChildAt(it).tag as String }
        saveOrder(row + sortedApps().map { it.pkg }.filter { it !in row })
        currentFocus?.takeIf { it.parent === appRow }?.let { showRowLabel(it, true) } // the name was hidden while editing
    }

    /** While editing, keys only rearrange the row; nothing launches and focus can't leave it. */
    private fun editKey(e: KeyEvent, confirm: Boolean): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP) endEdit()
            return true
        }
        val v = currentFocus ?: return false
        val i = appRow.indexOfChild(v)
        if (confirm) {
            if (e.action == KeyEvent.ACTION_UP && i in 0 until appTileCount()) {
                setGrabbed(if (grabbed === v) null else v)
            }
            return true
        }
        if (e.action != KeyEvent.ACTION_DOWN) return e.keyCode in EDIT_KEYS
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val j = if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) i - 1 else i + 1
                if (j !in 0 until appTileCount()) return true
                if (grabbed === v) {
                    // Swap layout params too, so the first tile keeps no leading margin.
                    val other = appRow.getChildAt(j)
                    val lp = v.layoutParams
                    v.layoutParams = other.layoutParams
                    other.layoutParams = lp
                    appRow.removeViewAt(i)
                    appRow.addView(v, j)
                    showNames()
                    v.requestFocus()
                    return true
                }
                return false // not holding anything: normal focus movement within the row
            }
        }
        return false
    }

    /** Apps left out of the home row; they stay in All apps. New installs show until hidden. */
    private fun rowHiddenSet() = prefs.getStringSet("row_hidden", emptySet())!!

    private fun putInRow(pkg: String, show: Boolean) {
        val listed = show != apps.any { it.pkg == pkg && it.extra } // see inRow
        prefs.edit().putStringSet("row_hidden", if (listed) rowHiddenSet() - pkg else rowHiddenSet() + pkg).apply()
    }

    /**
     * A choice of apps made in the All apps grid: [title] and [hint] over it, [apps] in it, each ticked while [on];
     * OK [pick]s one: flips it, or opens a menu from its tile, then calls mark to show the tile's new state. [apps] is read on each build, so an app installed meanwhile shows. Back runs [done] and returns to the settings row [setting] it was opened from.
     */
    private class AppChoice(val title: Int, val hint: Int, val apps: () -> List<App>, val on: (App) -> Boolean,
                            val pick: (app: App, tile: View, mark: () -> Unit) -> Unit, val setting: Int, val done: () -> Unit = {})

    /** The choice the All apps grid is open for; null while it opens apps. */
    private var choosing: AppChoice? = null

    private fun choose(choice: AppChoice) {
        closeLauncherSettings()
        choosing = choice
        openAllApps(choose = true)
    }

    /** Choose apps: the apps in the home row (inputs are pinned from the Sources list). */
    private fun pickRowApps() = choose(AppChoice(R.string.apps_in_row, R.string.choose_apps_hint, { sortedApps().filter { !it.pkg.startsWith(HDMI) } },
        on = { inRow(it.pkg, rowHiddenSet(), it.extra) }, pick = { a, _, mark -> putInRow(a.pkg, !inRow(a.pkg, rowHiddenSet(), a.extra)); mark() },
        setting = R.string.apps_in_row))

    /** The chosen apps have a tick and full colour, the others are dimmed; OK flips one. */
    private fun chooseTile(tile: View, a: App, choice: AppChoice) {
        fun mark() {
            val on = choice.on(a)
            tile.alpha = if (on) 1f else 0.45f
            tile.overlay.clear()
            if (on && tile.width > 0) tile.overlay.add(tickBadge(tile.width))
        }
        tile.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> mark() }
        tile.setOnClickListener { choice.pick(a, tile) { mark() } }
    }

    /** A white disc with a dark tick, in the top corner of a tile [width] wide: the app is in the row. */
    private fun tickBadge(width: Int): Drawable {
        val size = dp(20)
        val inset = dp(6)
        val disc = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        val tick = getDrawable(R.drawable.ms_check_fill)!!.mutate().apply { setTint(0xFF111214.toInt()) }
        return LayerDrawable(arrayOf(disc, tick)).apply {
            setLayerInset(1, dp(3), dp(3), dp(3), dp(3))
            setBounds(width - inset - size, inset, width - inset, inset + size)
        }
    }

    /** A page of on/off rows saved as the set of keys that are off; [done] runs on Back. */
    /** [pref] holds the keys switched from where they start: on, or off for the keys in [startsOff]. */
    private fun toggles(title: String, items: List<Pair<String, String>>, pref: String, on: String, off: String, focus: Int = 0,
                        startsOff: Set<String> = emptySet(), done: () -> Unit) {
        val offSet = prefs.getStringSet(pref, emptySet())!!
        showPage(title, items.mapIndexed { i, (name, key) ->
            page(name, if ((key in offSet) != (key in startsOff)) off else on) {
                prefs.edit().putStringSet(pref, if (key in offSet) offSet - key else offSet + key).apply()
                toggles(title, items, pref, on, off, i, startsOff, done)
            }
        }, focus, back = done)
    }

    private fun saveOrder(pkgs: List<String>) {
        prefs.edit().putString("order", pkgs.joinToString(",")).putString("sort", "manual").apply()
    }

    private fun launch(a: App) {
        prefs.edit().putInt("n_" + a.pkg, prefs.getInt("n_" + a.pkg, 0) + 1).putLong("t_" + a.pkg, System.currentTimeMillis()).apply()
        if (prefs.getString("sort", "manual") == "usage") appsDirty = true
        val from = currentFocus?.takeIf { it.tag == a.pkg } // the tile that was pressed, not one a remote key opened it from
        try {
            if (a.pkg.startsWith(HDMI)) {
                Remap.openInput(this, a.pkg.removePrefix(HDMI))
                returnTo = focusKey(from)
            } else startApp(a.launch, from)
        } catch (e: Exception) {
            (packageManager.getLeanbackLaunchIntentForPackage(a.pkg) ?: packageManager.getLaunchIntentForPackage(a.pkg))?.let { startApp(it, from) }
        }
    }

    private fun animationsOn() = prefs.getBoolean("app_anim", true)

    private var openedFrom: WeakReference<View>? = null // the tile or card an app was opened from, until we come back

    /** Starts an app. With [from] and the animations on, the app opens out of that tile and the row settles on return. */
    private fun startApp(intent: Intent, from: View?) {
        val source = from?.takeIf { animationsOn() && it.isAttachedToWindow && it.width > 0 }
        val options = source?.let { ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle() }
        try {
            startActivity(intent, options)
        } catch (_: SecurityException) {
            toast(getString(R.string.cant_open_app))
            return
        }
        openedFrom = source?.let { WeakReference(it) }
        returnTo = focusKey(from)
    }

    /** What Home goes back to: the pressed tile's package or the pressed card's [cardKey], and null for an app that Plume did not start. */
    private var returnTo: String? = null

    private fun cardKey(p: Prog) = "card|${p.title}|${p.pkg}|${p.intent}"

    private fun focusKey(v: View?): String? = (v?.getTag(R.id.watchRow) as? Prog)?.let { cardKey(it) } ?: v?.tag as? String

    /** The tile or card that [key] names, with the cards built up to it; null when it left the rows (uninstalled, hidden, off the list). */
    private fun homeViewFor(key: String): View? {
        (0 until appRow.childCount).map { appRow.getChildAt(it) }.firstOrNull { it.tag == key }?.let { return it }
        for (r in listOf(shows) + stacked()) {
            val at = r.list.indexOfFirst { cardKey(it) == key }
            if (at < 0) continue
            r.fill(at)
            return r.card(at)
        }
        return null
    }

    /**
     * Back from an app: the row of the tile it came from settles in, a little larger and dimmer at first. It settles
     * around that tile when it is on screen, and around the middle of the row's window when Home has moved the row.
     */
    private fun settleRow(tile: View) {
        // A Continue watching card sits in a column of its own: the row is the one that holds the columns.
        val row = (if (tile.getTag(R.id.watchRow) is Prog) watchRow else tile.parent) as? ViewGroup ?: return
        row.animate().cancel()
        val at = Rect(0, 0, tile.width, tile.height)
        row.offsetDescendantRectToMyCoords(tile, at) // the tile's place in the row, whatever sits between them
        var pivot = at.exactCenterX()
        val scroll = row.ancestor<HorizontalScrollView>()
        if (scroll != null && (at.left < scroll.scrollX || at.right > scroll.scrollX + scroll.width)) pivot = scroll.scrollX + scroll.width / 2f
        row.pivotX = pivot
        row.pivotY = at.exactCenterY()
        row.scaleX = 1.12f
        row.scaleY = 1.12f
        row.alpha = 0.4f
        // A moment late: the app's own window is still fading out over us for the first part.
        row.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(90).setDuration(420).setInterpolator(DECELERATE).start()
        // The row scales and fades with no layout and no focus change: the frost must redraw as it settles.
        glass.kick(600)
    }

    // ---------- all apps ----------

    private var recentAppsOpen = false
    private val systemHomePress = HomePress()
    private var gridFrom: Pair<WeakReference<View>, String?>? = null
    private val recentWindows by lazy { findViewById<RecentWindowStrip>(R.id.recentWindows) }
    private val recentWindowRow by lazy { findViewById<LinearLayout>(R.id.recentWindowRow) }

    private fun openAllApps(recent: Boolean = false, at: Int = -1, choose: Boolean = false) {
        if (!choose || recent) choosing = null
        val choice = choosing
        val selected = if (recent && recentAppsOpen) currentFocus?.tag else null
        if (recent) {
            activeMenu?.dismiss()
            setupDialog?.dismiss()
        }
        // Back returns focus to where All apps or Recent apps was opened (a menu is its own window: then its icon).
        // Switching between the two keeps the first place.
        // A chooser (opened from settings) leaves focus to the settings page it returns to.
        if (choose) gridFrom = null
        else if (allApps.visibility != View.VISIBLE) gridFrom = currentFocus?.let { WeakReference(it) to (it.tag as? String) }
        val opening = recent && !recentAppsOpen
        recentAppsOpen = recent
        allAppsGrid.removeAllViews()
        recentWindowRow.removeAllViews()
        recentWindows.visibility = View.GONE
        allAppsGrid.visibility = if (recent) View.GONE else View.VISIBLE
        val margin = if (recent) 0 else dp(48)
        allApps.setPadding(margin, if (recent) resources.displayMetrics.heightPixels / 14 else dp(28), margin, dp(28))
        // Recent apps sits on the bare wallpaper, like the home screen: no scrim (text colour and shadow give contrast).
        allApps.setBackgroundColor(if (recent || glassActive()) Color.TRANSPARENT else ground)
        // Recent apps titles itself like Continue Watching; All apps keeps its own title.
        val title = findViewById<TextView>(R.id.allAppsTitle).apply {
            setText(if (recent) R.string.recent_apps else choice?.title ?: R.string.all_apps)
            setTextColor(fg)
            if (!recent) setShadowLayer(0f, 0f, 0f, 0)
            setPaddingRelative(if (recent) dp(48) else 0, 0, 0, 0)
            typeface = Typeface.create(if (recent) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            textSize = if (recent) 14f else 20f
            alpha = if (recent) 0.7f else 1f
        }
        val list = sortedApps().let { all -> if (recent) recentApps(all.filter { !it.pkg.startsWith(HDMI) },
            removed = { prefs.getLong("r_${it.pkg}", 0) }) { prefs.getLong("t_${it.pkg}", 0) }
            else if (choice != null) choice.apps()
            else if (showMobileApps()) all else all.filter { !it.extra } }
        val info = findViewById<TextView>(R.id.allAppsInfo).apply {
            visibility = if (recent && list.isEmpty() || choice != null) View.VISIBLE else View.GONE
            isFocusable = list.isEmpty()
            isFocusableInTouchMode = list.isEmpty()
            // Without the Home service Plume sees only the apps it opens itself.
            setText(if (choice != null) choice.hint else if (HomeOverride.running != null) R.string.recent_apps_empty_any else R.string.recent_apps_empty)
            textSize = if (choice != null) 14f else 18f
            // Choose apps: a line under the title, read like it; Recent apps' empty text sits centred on the screen.
            gravity = if (choice != null) Gravity.START else Gravity.CENTER
            setTextColor(fg)
            alpha = if (choice != null) 0.75f else 1f
            setPadding(0, 0, 0, if (choice != null) dp(12) else 0)
            (layoutParams as ViewGroup.MarginLayoutParams).topMargin = if (recent) resources.displayMetrics.heightPixels / 4 else if (choice != null) 0 else dp(26)
        }
        recentClear.visibility = if (recent && list.isNotEmpty()) View.VISIBLE else View.GONE
        val extras = apps.count { it.extra }
        mobileAppsButton.visibility = if (!recent && choice == null && extras > 0) View.VISIBLE else View.GONE
        if (extras > 0) (mobileAppsButton.getChildAt(0) as TextView).text =
            if (showMobileApps()) getString(R.string.hide_mobile_apps) else getString(R.string.show_mobile_apps, extras)
        if (recent) {
            recentWindows.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
            recentsFocus = (selected as? String)?.takeIf { pkg -> list.any { it.pkg == pkg } }
                ?: list.getOrNull(if (at >= 0) minOf(at, list.size - 1) else 0)?.pkg
            buildRecentWindows(list)
            // The title and the empty text sit on the wallpaper: one colour picked against it once laid out (see fitInk).
            allApps.post {
                if (!recentAppsOpen) return@post
                val color = inkBehind(listOf(title, if (list.isEmpty()) info else title))
                for (v in listOf(title, info)) ink(v, color)
            }
            // Opening: the windows settle in from slightly smaller, as Plume's sheets do.
            if (opening) recentWindows.apply {
                val animate = animationsOn() && ValueAnimator.areAnimatorsEnabled()
                alpha = if (animate) 0f else 1f
                scaleX = if (animate) 0.94f else 1f
                scaleY = scaleX
                animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(if (animate) 220 else 0).setInterpolator(EASE).start()
            }
        } else {
            val gap = dp(10)
            val width = (resources.displayMetrics.widthPixels - dp(96) - gap * 5) / 6
            for (a in list) {
                allAppsGrid.addView(appTile(a).also { if (choice != null) chooseTile(it, a, choice) }, GridLayout.LayoutParams().apply {
                    this.width = width
                    height = dp(76)
                    setMargins(0, 0, gap, gap)
                })
            }
        }
        allApps.visibility = View.VISIBLE
        // Glass shows the wallpaper here, so the home screen under the grid has to go; without glass the opaque
        // background covers it anyway.
        home.visibility = if (recent || glassActive()) View.INVISIBLE else View.VISIBLE
        homeFocusable(false)
        val row = if (recent) recentWindowRow else allAppsGrid
        val first = (row.getChildAt(if (at >= 0) minOf(at, row.childCount - 1) else 0) as? ViewGroup)?.getChildAt(0)?.takeIf { recent }
        val target = selected?.let { row.findViewWithTag<View>(it) } ?: first ?: row.getChildAt(0) ?: info
        target.requestFocus()
    }

    /**
     * Recent apps' Clear all, small, at the end of the title's line. Made once: the title moves into a header row
     * with it (All apps keeps the same title, the button hidden).
     */
    private val recentClear by lazy {
        val title = findViewById<TextView>(R.id.allAppsTitle)
        val column = title.parent as ViewGroup
        val at = column.indexOfChild(title)
        val params = title.layoutParams as LinearLayout.LayoutParams
        column.removeView(title)
        val header = FrameLayout(this)
        header.addView(title, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.CENTER_VERTICAL))
        column.addView(header, at, LinearLayout.LayoutParams(MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = params.bottomMargin })
        pill(getString(R.string.recent_clear_all), small = true) { clearRecentApps() }.also { button ->
            header.addView(button, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(48) })
            button.nextFocusLeftId = button.id
            button.nextFocusRightId = button.id
            button.nextFocusUpId = button.id
        }
    }

    /** All apps: TV apps and apps the user installed, or the TV maker's mobile apps (extras) too. */
    private fun showMobileApps() = prefs.getBoolean("all_apps_mobile", false)

    /** All apps' Show mobile apps / Hide mobile apps switch, at the end of the title's line where Recent apps has Clear all. */
    private val mobileAppsButton: LinearLayout by lazy {
        val header = recentClear.parent as FrameLayout
        pill("", small = true) {
            prefs.edit().putBoolean("all_apps_mobile", !showMobileApps()).apply()
            openAllApps()
            mobileAppsButton.requestFocus()
        }.also { button ->
            header.addView(button, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL)) // All apps' own padding sets it in from the edge
            button.nextFocusLeftId = button.id
            button.nextFocusRightId = button.id
            button.nextFocusUpId = button.id
        }
    }

    /** A button in the home row's tile style (glass or rim card, rise on focus); [small] for the quiet ones. */
    private fun pill(text: String, small: Boolean = false, onClick: () -> Unit) = LinearLayout(this).apply {
        id = View.generateViewId()
        gravity = Gravity.CENTER
        if (small) setPadding(dp(14), dp(6), dp(14), dp(6)) else setPadding(dp(18), dp(8), dp(18), dp(8))
        addView(label(text, if (small) 13f else 15f))
        style(this, dp(8), card = true)
        elevation = 0f
        setOnClickListener { onClick() }
    }

    /**
     * What a window shows under its title bar: the app's last screen, else its Continue Watching art, else its banner
     * (never stretched past its own size) or icon. Rounded inside the frosted frame, like a window on a pane.
     */
    private fun windowContent(app: App, picture: Bitmap?, uri: String?, wide: Int): View = FrameLayout(this).apply {
        val inner = dp(8).toFloat()
        background = GradientDrawable().apply { cornerRadius = inner; setColor(0x26000000) }
        clipToOutline = true
        val image = ImageView(this@MainActivity).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        if (picture == null && uri == null) {
            val banner = appBanner(app)?.takeIf { it.intrinsicWidth >= dp(120) }
            image.setImageDrawable(banner ?: app.icon)
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            val w = banner?.let { minOf(it.intrinsicWidth, wide / 2) } ?: dp(88)
            val h = banner?.let { w * it.intrinsicHeight / maxOf(1, it.intrinsicWidth) } ?: dp(88)
            addView(image, FrameLayout.LayoutParams(w, h, Gravity.CENTER))
            return@apply
        }
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (picture != null) return@apply image.setImageBitmap(picture)
        // The window is ~4x a card's width: the card's small RGB_565 poster would be stretched soft and banded.
        val key = "window|$uri"
        image.tag = key
        windowArt.get(key)?.let { return@apply image.setImageBitmap(it) }
        posterIo.execute {
            val bmp = try { decode(uri!!, wide, Bitmap.Config.ARGB_8888) } catch (e: Exception) { null } ?: return@execute
            windowArt.put(key, bmp)
            ui.post { if (image.tag == key) image.setImageBitmap(bmp) }
        }
    }

    /** Where the strip is, in windows from the first (fractional while it moves); see [placeWindows]. */
    private var recentAt = 0f
    private var recentMotion: ValueAnimator? = null

    /**
     * One position drives the whole strip, so the scroll, each window's size and its pull toward the centre move
     * as one piece: [at] 2.5 is halfway between the third and fourth window.
     */
    private fun placeWindows(at: Float, width: Int, gap: Int) {
        recentAt = at
        val rtl = recentWindows.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val count = recentWindowRow.childCount
        recentWindows.scrollTo(((if (rtl) count - 1 - at else at) * (width + gap)).toInt(), 0)
        for (i in 0 until count) {
            val d = i - at
            val far = kotlin.math.abs(d)
            val shrink = width * (1 - SIDE_WINDOW)
            // Smaller side windows leave a hole: pull each one in so every visible gap stays [gap] wide.
            val pull = shrink * (if (far < 1) far / 2 else far - 0.5f)
            recentWindowRow.getChildAt(i).apply {
                val size = 1 - (1 - SIDE_WINDOW) * minOf(far, 1f)
                scaleX = size
                scaleY = size
                translationX = if ((d > 0) != rtl) -pull else pull
            }
        }
    }

    /** Glide the strip to window [to] from wherever it is now; a new press takes over mid-way, with no jump. */
    private fun moveWindows(to: Int, width: Int, gap: Int) {
        recentMotion?.cancel()
        val from = recentAt
        if (from == to.toFloat()) return placeWindows(from, width, gap)
        if (!animationsOn() || !ValueAnimator.areAnimatorsEnabled()) return placeWindows(to.toFloat(), width, gap)
        glass.kick(400) // the frost follows the windows while they move
        recentMotion = ValueAnimator.ofFloat(from, to.toFloat()).apply {
            duration = 300
            interpolator = EASE
            addUpdateListener { placeWindows(it.animatedValue as Float, width, gap) }
            start()
        }
    }

    /**
     * Recent apps: one frosted window per app, in the home row's tile style (glass or rim card, the same rise on
     * focus). A title bar with the app's own icon and name sits on the pane; under it, inset and rounded, the app's
     * last screen, its Continue Watching art, or its banner or icon. The selected window sits in the centre, the
     * others smaller beside it. Under the selected window: Remove.
     */
    private fun buildRecentWindows(list: List<App>) {
        val screen = resources.displayMetrics
        val width = minOf(screen.widthPixels * 45 / 100, screen.heightPixels * 4 / 5)
        val inset = dp(8)
        val bar = dp(44)
        val height = bar + (width - inset * 2) * 9 / 16 + inset
        val gap = dp(GRID_GAP)
        val edge = (screen.widthPixels - width) / 2
        recentWindowRow.setPadding(edge, dp(16), edge, dp(8))
        recentMotion?.cancel()
        val previews = prefs.getBoolean(HomeOverride.RECENT_PREVIEWS, false)
        val clear = recentClear
        for ((index, app) in list.withIndex()) {
            val preview = if (previews) RecentPreviews.get(this, app.pkg) else null
            val art = shows.list.firstOrNull { it.pkg == app.pkg }?.image?.takeIf { preview == null }
            val window = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), 0, dp(14), 0)
                    addView(ImageView(this@MainActivity).apply {
                        setImageDrawable(app.icon.constantState?.newDrawable(resources) ?: app.icon)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(24), dp(24)))
                    addView(label(app.label, 15f).apply {
                        setPaddingRelative(dp(10), 0, 0, 0)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }, LinearLayout.LayoutParams(MATCH_PARENT, bar))
                addView(windowContent(app, preview, art, width), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                    setMargins(inset, 0, inset, inset)
                })
                style(this, dp(14), card = true)
                setOnClickListener { launch(app) }
            }
            window.id = View.generateViewId()
            window.tag = app.pkg
            window.contentDescription = app.label
            // No system shadow: through a see-through pane this large, its corner-to-corner shape shows as a dark X.
            // The glass draws its own shade along the bottom rim (see GlassLayer.light).
            window.elevation = 0f
            window.nextFocusUpId = clear.id
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
            }
            val actions = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                alpha = 0f
            }
            // No Resume: OK on the window already returns to the app where it was left.
            val buttons = listOf(pill(getString(R.string.recent_remove)) { removeWindow(card, app.pkg, index) })
            for ((i, b) in buttons.withIndex()) {
                actions.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (i > 0) marginStart = dp(12)
                })
                b.nextFocusUpId = window.id
                b.nextFocusDownId = b.id
            }
            buttons.first().nextFocusLeftId = buttons.first().id
            buttons.last().nextFocusRightId = buttons.last().id
            window.nextFocusDownId = buttons.first().id
            card.addView(window, LinearLayout.LayoutParams(MATCH_PARENT, height))
            card.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
            // The buttons show while the window or one of them has focus.
            val showActions = Runnable {
                val on = window.isFocused || buttons.any { it.isFocused }
                actions.animate().alpha(if (on) 1f else 0f).setDuration(160).start()
            }
            for (b in buttons) {
                val pillFocus = b.onFocusChangeListener
                b.setOnFocusChangeListener { v, focused -> pillFocus?.onFocusChange(v, focused); v.post(showActions) }
            }
            val tileFocus = window.onFocusChangeListener // the tile's own rise (see style)
            window.setOnFocusChangeListener { v, focused ->
                tileFocus?.onFocusChange(v, focused)
                v.animate().translationZ(0f).setDuration(0).start() // keeps the tile's rise, drops its shadow lift
                v.post(showActions)
                if (focused) {
                    clear.nextFocusDownId = window.id
                    moveWindows(index, width, gap)
                }
            }
            recentWindowRow.addView(card, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) marginStart = gap
            })
        }
        // Start where focus will land (see openAllApps), without motion; the scroll waits for layout.
        val start = list.indexOfFirst { it.pkg == recentsFocus }.coerceAtLeast(0)
        recentsFocus = null
        placeWindows(start.toFloat(), width, gap)
        recentWindows.post { if (recentAppsOpen) placeWindows(recentAt, width, gap) }
    }

    /** The window that should be selected when the strip is rebuilt (see buildRecentWindows). */
    private var recentsFocus: String? = null

    /** Remove: the window fades and shrinks away, then the strip closes the gap from the next window. */
    private fun removeWindow(card: View, pkg: String, index: Int) {
        forgetRecent(pkg)
        val done = { openAllApps(recent = true, at = index) }
        if (!animationsOn() || !ValueAnimator.areAnimatorsEnabled()) return done()
        card.animate().alpha(0f).scaleX(SIDE_WINDOW).scaleY(SIDE_WINDOW).setDuration(180).setInterpolator(EASE)
            .withEndAction { if (recentAppsOpen) done() }.start()
    }

    /**
     * Hold OK on a recent window: open it, or take it off the list. No "Close app": Android 14 and newer don't let one
     * app stop another, and on a Google TV with Android 12 killBackgroundProcesses was refused ("Invalid packageName").
     */
    private fun recentMenu(v: View, pkg: String) {
        val app = sortedApps().firstOrNull { it.pkg == pkg } ?: return
        val at = (0 until recentWindowRow.childCount).indexOfFirst { (recentWindowRow.getChildAt(it) as ViewGroup).getChildAt(0) === v }
        holdMenu(v, listOf(
            getString(R.string.recent_open) to { launch(app) },
            getString(R.string.recent_remove) to { forgetRecent(pkg); openAllApps(recent = true, at = at) },
        ))
    }

    /** Off the list, with its saved picture, until it is opened again (see recentApps). */
    private fun forgetRecent(pkg: String) {
        prefs.edit().putLong("r_$pkg", System.currentTimeMillis()).apply()
        RecentPreviews.remove(this, pkg)
    }

    private fun clearRecentApps() {
        for (i in 0 until recentWindowRow.childCount) {
            ((recentWindowRow.getChildAt(i) as ViewGroup).getChildAt(0).tag as? String)?.let { forgetRecent(it) }
        }
        RecentPreviews.clear(this)
        openAllApps(recent = true)
    }

    private fun closeAllApps() {
        choosing = null
        allApps.visibility = View.GONE
        val back = gridFrom
        gridFrom = null
        recentAppsOpen = false
        recentWindowRow.removeAllViews()
        home.visibility = View.VISIBLE
        homeFocusable(true)
        renderApps()
        // The row is rebuilt, so a tile is found again by its tag; the top icons stay the same views.
        val again = back?.second?.let { homeViewFor(it) } ?: back?.first?.get()?.takeIf { it.isAttachedToWindow }
        (again ?: topFocus()).requestFocus() // back where it was opened from
    }

    // ---------- screensaver ----------
    // Gallery on: remember whatever screensaver was set (Aerial Views here) and switch to ours.
    // Gallery off: put that one back. Needs the adb-granted WRITE_SECURE_SETTINGS, like the Home service.

    private fun gallery() = ComponentName(this, GalleryDream::class.java).flattenToString()

    private fun currentScreensaver() = Settings.Secure.getString(contentResolver, "screensaver_components").orEmpty()

    private fun galleryOn() = currentScreensaver() == gallery()

    private fun screensaverName(component: String = currentScreensaver()): String {
        val pkg = ComponentName.unflattenFromString(component)?.packageName ?: return getString(R.string.off)
        return try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            getString(R.string.system_default)
        }
    }

    /** The folder the Gallery screensaver shows instead of paintings, or null for paintings. */
    private fun photoScreensaver() = prefs.getString("ss_folder", null)?.takeIf { it != AERIAL_SCREENSAVER }

    private fun aerialScreensaverOn() = galleryOn() && prefs.getString("ss_folder", null) == AERIAL_SCREENSAVER

    private fun pickScreensaver(focus: Int = 0) {
        val paintings = galleryOn() && photoScreensaver() == null && !aerialScreensaverOn()
        val photos = galleryOn() && photoScreensaver() != null
        val other = if (galleryOn()) prefs.getString("prev_screensaver", "").orEmpty() else currentScreensaver()
        showPage(getString(R.string.screensaver), listOf(
            page(getString(R.string.gallery_paintings), if (paintings) CHOSEN else if (downloading) getString(R.string.downloading) else PAINTINGS_MB) {
                useGallery(null)
                pickScreensaver(0)
            },
            page(getString(R.string.aerial_views), if (aerialScreensaverOn()) CHOSEN else aerialFiles(this).size.let { resources.getQuantityString(R.plurals.n_scenes, it, it) }) {
                pickAerialScenes()
            },
            page(getString(R.string.your_photos), if (photos) "${wallpaperName(photoScreensaver()!!)} $CHOSEN" else "") {
                pickFolder({ pickScreensaver(2) }) { choice ->
                    useGallery(choice)
                    pickScreensaver(2)
                }
            },
            page(screensaverName(other), if (galleryOn()) "" else CHOSEN) {
                if (galleryOn()) stopGallery()
                pickScreensaver(3)
            },
        ), focus) { renderSettings(R.string.screensaver) }
    }

    @Volatile private var aerialDownload: String? = null // the scene file being fetched, one at a time

    /**
     * Aerial Views: turn it on, then the Apple scenes. A scene on disk (from here or from the video wallpaper)
     * plays at once; selecting it offers Remove. A scene not on disk downloads into the shared wallpaper folder.
     */
    private fun pickAerialScenes(focus: Int = 0) {
        val dir = wallpaperDir() ?: return
        val onDisk = aerialFiles(this)
        val mb = onDisk.sumOf { it.length() } / (1024 * 1024)
        val rows = listOf(
            page(getString(R.string.use_aerial_views), if (aerialScreensaverOn()) CHOSEN else resources.getQuantityString(R.plurals.aerial_on_disk, onDisk.size, onDisk.size, mb)) {
                if (onDisk.isEmpty()) toast(getString(R.string.aerial_download_first), long = true)
                else useGallery(AERIAL_SCREENSAVER)
                pickAerialScenes(0)
            },
        ) + aerialScenes(this).groupBy { it.category }.entries.sortedByDescending { it.value.size }.mapIndexed { i, (kind, list) ->
            val have = list.count { File(dir, it.file).isFile }
            page(kind, "${resources.getQuantityString(R.plurals.n_scenes, list.size, list.size)}${if (have > 0) " · $have ✓" else ""}  ›") {
                pickAerialKind(kind, list.sortedBy { it.name }) { pickAerialScenes(i + 1) }
            }
        }
        showPage(getString(R.string.aerial_views), rows, focus) { pickScreensaver(1) }
    }

    /** One kind of Apple scene for the screensaver: OK downloads a scene, or offers to remove one that is on the TV. */
    private fun pickAerialKind(kind: String, scenes: List<VideoScene>, focus: Int = 0, back: () -> Unit) {
        val dir = wallpaperDir() ?: return
        showPage(kind, scenes.mapIndexed { i, scene ->
            val file = File(dir, scene.file)
            val value = when {
                aerialDownload == scene.file -> getString(R.string.downloading)
                file.isFile -> "${file.length() / (1024 * 1024)} MB"
                else -> ""
            }
            page(scene.name, value) {
                if (file.isFile) removeAerialScene(scene, file) { pickAerialKind(kind, scenes, i, back) }
                else downloadAerialScene(scene, file) { pickAerialKind(kind, scenes, i, back) }
            }
        }, focus, crumb = getString(R.string.aerial_views)) { back() }
    }

    private fun removeAerialScene(scene: VideoScene, file: File, back: () -> Unit) {
        showPage(scene.name, listOf(page(getString(R.string.delete)) {
            val choice = "video:${file.name}"
            // The wallpaper still uses it: keep it, or Home would lose its picture.
            if (choice == prefs.getString("wp_light", null) || choice == prefs.getString("wp_dark", null)) {
                toast(getString(R.string.aerial_in_use), long = true)
            } else {
                file.delete()
                if (aerialScreensaverOn() && aerialFiles(this).isEmpty()) stopGallery()
            }
            back()
        })) { back() }
    }

    private fun downloadAerialScene(scene: VideoScene, file: File, back: () -> Unit) {
        if (aerialDownload != null) return toast(getString(R.string.downloading))
        aerialDownload = scene.file
        back()
        io.execute {
            val ok = downloadVideoScene(scene, file, AtomicBoolean(false)) {}
            ui.post {
                aerialDownload = null
                if (isDestroyed) return@post
                if (!ok) toast(getString(R.string.video_download_failed), long = true)
                if (settingsScrim.visibility == View.VISIBLE) back()
            }
        }
    }

    /** Gallery on, with paintings ([folder] null, downloaded first if needed) or a folder of photos. */
    private fun useGallery(folder: String?) {
        prefs.edit().putString("ss_folder", folder).apply()
        if (folder == null && !paintingsReady(this)) return downloadPaintings { useGallery(null) }
        if (folder != null) paintingsDir(this).deleteRecursively() // not needed for photos: give the space back
        if (galleryOn()) return
        if (checkSelfPermission(WRITE_SECURE) != PackageManager.PERMISSION_GRANTED) {
            // Without the adb permission Plume can't switch it itself; Android's own list has getString(R.string.gallery).
            toast(getString(R.string.choose_gallery_hint), long = true, system = true)
            return openScreensaverSettings()
        }
        prefs.edit().putString("prev_screensaver", currentScreensaver()).apply()
        Settings.Secure.putString(contentResolver, "screensaver_components", gallery())
        Settings.Secure.putInt(contentResolver, "screensaver_enabled", 1)
    }

    /** Back to whatever screensaver was set before Gallery. */
    private fun stopGallery() {
        if (checkSelfPermission(WRITE_SECURE) != PackageManager.PERMISSION_GRANTED) return openScreensaverSettings()
        Settings.Secure.putString(contentResolver, "screensaver_components", prefs.getString("prev_screensaver", "") ?: "")
        paintingsDir(this).deleteRecursively() // another screensaver is in charge: give the space back
    }

    private fun readDreamSetting(key: String): String? = if (key == Settings.System.SCREEN_OFF_TIMEOUT)
        Settings.System.getString(contentResolver, key) else Settings.Secure.getString(contentResolver, key)

    private fun screensaverDelayName(): String {
        if (readDreamSetting("screensaver_enabled") == "0") return getString(R.string.never)
        val key = if (fireTv() && readDreamSetting("contextual_screen_off_timeout") != null)
            "contextual_screen_off_timeout" else Settings.System.SCREEN_OFF_TIMEOUT
        val ms = readDreamSetting(key)?.toLongOrNull() ?: return ""
        if (ms <= 0 || ms % 60_000 != 0L) return ""
        val minutes = (ms / 60_000).toInt()
        return resources.getQuantityString(R.plurals.screensaver_minutes, minutes, minutes)
    }

    /** The apps that can open YouTube links: a page, as the list comes from the TV. */
    private fun pickYtOpener() {
        val now = ytOpener()
        val apps = ytOpeners()
        showPage(getString(R.string.yt_opener), apps.map { pkg ->
            page(appLabel(this, pkg) ?: pkg, if (pkg == now) CHOSEN else "") {
                prefs.edit().putString("yt_opener", pkg).apply()
                renderSettings(R.string.yt_opener)
            }
        }, apps.indexOf(now).coerceAtLeast(0), crumb = getString(R.string.bottom_row)) { renderSettings(R.string.yt_opener) }
    }

    /** Theme's choices explained while its menu is open; Auto says where and when today. */
    private fun themeHelp() = listOf(getString(R.string.theme_light_help), getString(R.string.theme_dark_help),
        getString(R.string.help_theme_wallpaper), autoNote())

    /**
     * A row's choices as a menu under it, the Control Shade's Timers menu: it opens on the one in use (✓), Up and
     * Down move, OK picks and closes, Back closes. The help line follows the focused choice when it has its own help.
     */
    private fun choiceMenu(options: List<Pair<String, Int?>>, picked: Int, rowHelp: String?, optionHelp: List<String>, pick: (Int) -> Unit) {
        val anchor = currentFocus ?: return
        popupMenu(anchor, below = true, focus = picked) { dismiss ->
            options.mapIndexed { i, (name, icon) ->
                settingsRow(name, if (i == picked) CHOSEN else "", style = RowStyle(icon, help = optionHelp.getOrNull(i) ?: rowHelp)) { dismiss(); pick(i) }
            }
        }
    }

    /** Secure settings has no screen on a TV: it is granted once with adb. */
    private fun secureSettingsPage() {
        val hint = pageNote(getString(R.string.perm_secure_adb) + "\n\nadb shell pm grant $packageName $WRITE_SECURE", 8)
        showPage(getString(R.string.perm_secure), listOf(page(getString(R.string.done)) { renderSettings(R.string.perm_secure) }), top = hint,
            crumb = getString(R.string.section_permissions)) { renderSettings(R.string.perm_secure) }
    }

    private fun pickScreensaverDelay() {
        if (checkSelfPermission(WRITE_SECURE) != PackageManager.PERMISSION_GRANTED) {
            val hint = pageNote(getString(R.string.screensaver_delay_permission) + "\n\nadb shell pm grant $packageName $WRITE_SECURE", 8)
            return showPage(getString(R.string.screensaver_timing),
                listOf(page(getString(R.string.act_settings), "") { openScreensaverSettings() }), top = hint) {
                renderSettings(R.string.screensaver_timing)
            }
        }
        val choices = SCREENSAVER_DELAYS
        val current = screensaverDelayName()
        showPage(getString(R.string.screensaver_timing), choices.map { minutes ->
            val name = if (minutes == 0) getString(R.string.never)
                else resources.getQuantityString(R.plurals.screensaver_minutes, minutes, minutes)
            page(name, if (name == current) CHOSEN else "") {
                try {
                    saveScreensaverDelay(minutes, fireTv(), { readDreamSetting(it) }) { key, value ->
                        if (key == Settings.System.SCREEN_OFF_TIMEOUT) Settings.System.putString(contentResolver, key, value)
                        else Settings.Secure.putString(contentResolver, key, value)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("Plume", "Could not save screensaver timing", e)
                    toast(getString(R.string.screensaver_delay_failed), long = true)
                }
                pickScreensaverDelay()
            }
        } + page(getString(R.string.act_settings), "") { openScreensaverSettings() },
            maxOf(0, choices.indexOfFirst { minutes ->
                current == if (minutes == 0) getString(R.string.never)
                    else resources.getQuantityString(R.plurals.screensaver_minutes, minutes, minutes)
            })) { renderSettings(R.string.screensaver_timing) }
    }

    /** Android's screensaver settings (timing, sleep): plain Android TV and Google TV name them differently. */
    private fun openScreensaverSettings() {
        returnTo(R.string.screensaver_timing)
        for (action in listOf(Settings.ACTION_DREAM_SETTINGS, "com.google.android.tv.settings.ambient")) {
            try {
                return startActivity(Intent(action))
            } catch (e: Exception) {
            }
        }
        openSettings(Settings.ACTION_SETTINGS)
    }

    @Volatile private var downloading = false

    /**
     * Fetches the Gallery paintings into a temporary folder and only swaps it in once every file arrived,
     * so a dropped connection never leaves a half-filled Gallery behind.
     */
    private fun downloadPaintings(then: () -> Unit) =
        download(PAINTINGS_URL, PAINTING_FILES, paintingsDir(this), getString(R.string.downloading_paintings, PAINTINGS_MB), R.string.paintings_failed) { ok ->
            if (ok) then()
            if (settingsScrim.visibility == View.VISIBLE) renderSettings(R.string.screensaver)
        }

    /** Fetches [files] from [url] into [dir], all or nothing; [done] runs on the UI thread with whether they all arrived. */
    private fun download(url: String, files: List<String>, dir: File, start: String, failed: Int, done: (Boolean) -> Unit) {
        if (downloading) return
        downloading = true
        toast(start)
        Thread {
            val part = File(dir.path + ".part").apply { deleteRecursively(); mkdirs() }
            val ok = try {
                for (f in files) openStream(url + f).use { input ->
                    File(part, f).outputStream().use { input.copyTo(it) }
                }
                dir.deleteRecursively()
                part.renameTo(dir)
            } catch (e: Exception) {
                android.util.Log.w("Plume", "download from $url failed ($e)")
                part.deleteRecursively()
                false
            }
            ui.post {
                if (isDestroyed) return@post
                downloading = false
                if (!ok) toast(getString(failed), long = true)
                done(ok)
            }
        }.start()
    }

    private fun testScreensaver() {
        returnTo(R.string.test_screensaver, dream = !galleryOn())
        startScreensaver()
    }

    /** Plume previews its own content; other screensavers use the system entry point. */
    private fun startScreensaver() {
        if (galleryOn()) return startActivity(Intent(this, GalleryPreview::class.java))
        try {
            startActivity(Intent(Intent.ACTION_MAIN).setClassName("com.android.systemui", "com.android.systemui.Somnambulator"))
        } catch (e: Exception) {
            toast(getString(R.string.cant_dream))
        }
    }

    // ---------- version and What's new ----------
    // The fork publishes no releases, so Plume no longer checks GitHub or installs updates itself: a new build is
    // installed over adb. What's new still shows this version's CHANGELOG.md notes.

    private fun myVersion() = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()

    private var transferringSettings = false

    private fun showBackup() {
        showPage(getString(R.string.backup), listOf(
            page(getString(R.string.save_settings), "") { transferSettings(false) },
            page(getString(R.string.load_settings), "") { confirmLoadSettings() },
        ), top = pageNote(getString(R.string.help_settings_transfer))) {
            renderSettings(R.string.backup)
        }
    }

    private fun confirmLoadSettings() {
        val path = try { SettingsTransfer.file(this).path } catch (e: Exception) {
            toast(getString(R.string.settings_transfer_failed), long = true)
            return
        }
        showPage(getString(R.string.load_settings), listOf(
            page(getString(R.string.load_settings), "") { transferSettings(true) },
            page(getString(R.string.cancel), "") { showBackup() },
        ), top = pageNote(getString(R.string.settings_load_warning, path), 12)) {
            showBackup()
        }
    }

    private fun transferSettings(load: Boolean) {
        if (transferringSettings) return
        transferringSettings = true
        val snapshot = prefs.all
        io.execute {
            val result = runCatching {
                val file = SettingsTransfer.file(this)
                val list = loadApps()
                val extras = list.filter { it.extra }.map { it.pkg }.toSet()
                if (load) SettingsTransfer.restore(prefs, SettingsTransfer.load(file), extras)
                else SettingsTransfer.save(file, snapshot + mapOf("row_extras" to extras, "row_apps" to list.map { it.pkg }.toSet()))
                file.path
            }
            ui.post {
                transferringSettings = false
                if (isDestroyed) return@post
                result.onSuccess { path ->
                    if (load) {
                        prefs.edit().remove("reopen_settings").remove("return_settings").remove("return_dream").apply()
                        recreate()
                    } else showPage(getString(R.string.save_settings), listOf(
                        page(getString(R.string.done), "") { showBackup() },
                    ), top = pageNote(getString(R.string.settings_saved, path), 12)) {
                        showBackup()
                    }
                }.onFailure { e ->
                    android.util.Log.w("Plume", "Settings transfer failed", e)
                    toast(getString(R.string.settings_transfer_failed), long = true)
                }
            }
        }
    }

    /** What's new in this version (the CHANGELOG.md section the build put in). */
    private fun showUpdates() {
        prefs.edit().putString("seen_notes", myVersion()).apply()
        updateBadge()
        showPage(getString(R.string.whats_new_title, myVersion()), emptyList(), back = { renderSettings(R.string.updates) })
        // Focusable, lit on focus, so Down walks through notes longer than the panel and it scrolls along.
        getString(R.string.whats_new).split('\n').forEach {
            if (it.startsWith("#")) {
                settingsList.addView(label(it.substring(1), 13f).apply {
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(dp(16), dp(18), dp(16), dp(2))
                })
                return@forEach
            }
            settingsList.addView(label("", 13f).apply {
                text = noteText(it)
                maxLines = Int.MAX_VALUE
                ellipsize = null
                alpha = 0.7f
                isFocusable = true
                setOnFocusChangeListener { v, focused -> v.alpha = if (focused) 1f else 0.7f }
                setPadding(dp(16), dp(10), dp(16), dp(2))
            })
        }
        settingsList.getChildAt(0).nextFocusDownId = View.NO_ID // showPage stops Down at its last row
        settingsList.getChildAt(settingsList.childCount - 1).let { it.id = View.generateViewId(); it.nextFocusDownId = it.id }
    }

    /** A What's new entry with a bullet, its **marked** words bold and the marks removed. */
    private fun noteText(entry: String): SpannableString {
        val parts = entry.split("**")
        val s = SpannableString(parts.joinToString(""))
        var at = 0
        parts.forEachIndexed { i, part ->
            if (i % 2 == 1) s.setSpan(StyleSpan(Typeface.BOLD), at, at + part.length, 0)
            at += part.length
        }
        s.setSpan(BulletSpan(dp(10), fg), 0, s.length, 0)
        return s
    }

    /** Notes the user hasn't opened since updating. A fresh install has nothing new to tell. */
    private fun notesUnseen(): Boolean {
        val info = packageManager.getPackageInfo(packageName, 0)
        return info.firstInstallTime != info.lastUpdateTime && prefs.getString("seen_notes", null) != info.versionName
    }

    private val badge by lazy { GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BADGE) } }

    /** A dot on the Plume settings icon while this version's notes are unread. */
    private fun updateBadge() {
        val icon = controlButton
        icon.overlay.clear()
        if (!notesUnseen()) return
        val size = dp(9)
        badge.setBounds(icon.width - size - dp(3), dp(3), icon.width - dp(3), dp(3) + size)
        icon.overlay.add(badge)
    }

    // ---------- weather (under the date) ----------
    // Location comes from the public IP (ipwho.is): a TV has no GPS and Android TV no location service.
    // Weather is Open-Meteo. Both are free and keyless. We always fetch Celsius and convert, so
    // switching units needs no refetch. The last reading is kept in prefs and shows instantly.

    private val weatherTick = object : Runnable {
        override fun run() {
            refreshWeather()
            ui.postDelayed(this, 30 * 60_000L)
        }
    }

    private fun refreshWeather() {
        if (prefs.getString("weather", "off") == "off") return
        if (System.currentTimeMillis() - prefs.getLong("wx_time", 0) < 25 * 60_000L) return
        io.execute {
            try {
                if (!manualCity() && System.currentTimeMillis() - prefs.getLong("geo_time", 0) > 6 * 3600_000L) {
                    val geo = getJson("https://ipwho.is/?fields=success,city,latitude,longitude")
                    if (geo.optBoolean("success")) prefs.edit()
                        .putString("geo_city", geo.getString("city"))
                        .putFloat("geo_lat", geo.getDouble("latitude").toFloat())
                        .putFloat("geo_lon", geo.getDouble("longitude").toFloat())
                        .putLong("geo_time", System.currentTimeMillis()).apply()
                }
                if (!prefs.contains("geo_lat")) return@execute
                val now = getJson("https://api.open-meteo.com/v1/forecast?latitude=${prefs.getFloat("geo_lat", 0f)}" +
                    "&longitude=${prefs.getFloat("geo_lon", 0f)}&current=temperature_2m,weather_code,is_day").getJSONObject("current")
                prefs.edit()
                    .putFloat("wx_temp", now.getDouble("temperature_2m").toFloat())
                    .putInt("wx_code", now.getInt("weather_code"))
                    .putBoolean("wx_day", now.optInt("is_day", 1) == 1)
                    .putLong("wx_time", System.currentTimeMillis()).apply()
                ui.post { if (!isDestroyed) showWeather() }
            } catch (e: Exception) {
                android.util.Log.w("TvHome", "weather failed ($e)") // keep the last reading; next tick retries
            }
        }
    }

    // An IP's location is wherever the provider routes it, sometimes a whole region off (Rome showing as
    // Sicily), so you can pick the city instead. Open-Meteo's geocoding, also free and keyless.

    /** A one-line text box for the top of a settings page, inside its own holder; [done] gets the trimmed text. */
    internal fun textField(text: String, hint: String, flags: Int, ime: Int, done: (String) -> Unit): EditText {
        val field = EditText(this).apply {
            id = View.generateViewId()
            setText(text)
            setSelection(text.length)
            this.hint = hint
            textSize = 14f
            setTextColor(fg)
            setHintTextColor(Color.argb(120, Color.red(fg), Color.green(fg), Color.blue(fg)))
            isSingleLine = true
            inputType = if (flags and InputType.TYPE_MASK_CLASS == 0) InputType.TYPE_CLASS_TEXT or flags else flags
            imeOptions = ime
            setPadding(dp(16), 0, dp(16), 0) // the text starts 16dp in, in line with the title and the rows' content
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.argb(80, Color.red(fg), Color.green(fg), Color.blue(fg)))
            }
            setOnEditorActionListener { v, _, _ -> done(v.text.toString().trim()); true }
        }
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
            addView(field, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))
        }
        return field
    }

    private fun manualCity() = prefs.getBoolean("geo_manual", false)

    private class City(val name: String, val where: String, val lat: Float, val lon: Float)

    /** Automatic first, then the search box; a search lists what it found under them. */
    private fun pickCity(query: String = "", found: List<City>? = null, status: String = "") {
        val field = textField(query, getString(R.string.city_hint), InputType.TYPE_TEXT_FLAG_CAP_WORDS, EditorInfo.IME_ACTION_SEARCH) { searchCity(it) }
        val top = (field.parent as LinearLayout).apply {
            if (status.isNotEmpty()) addView(pageNote(status, 2).apply { setPadding(paddingLeft, dp(8), paddingRight, 0) })
        }
        val rows = listOf(page(getString(R.string.automatic_ip), if (manualCity()) "" else CHOSEN) {
            prefs.edit().remove("geo_manual").remove("geo_time").remove("wx_time").apply()
            refreshWeather()
            renderSettings(R.string.weather_location)
        }) + found.orEmpty().map { c ->
            page(c.name, c.where) {
                prefs.edit().putBoolean("geo_manual", true).putString("geo_city", c.name)
                    .putFloat("geo_lat", c.lat).putFloat("geo_lon", c.lon).remove("wx_time").apply()
                CueWeather.start(this)
                isl.show()
                refreshWeather()
                renderSettings(R.string.weather_location)
            }
        }
        showPage(getString(R.string.weather_location), rows, if (found.isNullOrEmpty()) 0 else 1, top = top) { renderSettings(R.string.weather_location) }
        // showPage pins Up on the first row to itself; here Up goes to the search box.
        settingsList.getChildAt(1).nextFocusUpId = field.id
        if (found.isNullOrEmpty()) field.requestFocus()
        // Results in: put the keyboard away, it would cover them.
        else getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
    }

    private fun searchCity(query: String) {
        if (query.isEmpty()) return
        pickCity(query, status = getString(R.string.searching))
        io.execute {
            val found = try {
                val r = getJson("https://geocoding-api.open-meteo.com/v1/search?count=8&format=json" +
                    "&language=${java.util.Locale.getDefault().language}&name=${URLEncoder.encode(query, "UTF-8")}")
                val list = r.optJSONArray("results")
                (0 until (list?.length() ?: 0)).map { i ->
                    val c = list!!.getJSONObject(i)
                    City(c.getString("name"), listOf(c.optString("admin1"), c.optString("country")).filter { it.isNotEmpty() }.joinToString(", "),
                        c.getDouble("latitude").toFloat(), c.getDouble("longitude").toFloat())
                }
            } catch (e: Exception) {
                null
            }
            ui.post {
                if (isDestroyed) return@post
                // Only if the page is still open: Back may have left it while the search ran.
                if (settingsScrim.visibility != View.VISIBLE || findViewById<TextView>(R.id.settingsTitle).text.toString() != getString(R.string.weather_location)) return@post
                when {
                    found == null -> pickCity(query, status = getString(R.string.search_failed))
                    found.isEmpty() -> pickCity(query, status = getString(R.string.no_places, query))
                    else -> pickCity(query, found)
                }
            }
        }
    }

    private fun showWeather() {
        val view = findViewById<TextView>(R.id.weather)
        val unit = prefs.getString("weather", "off")
        if (unit == "off" || !prefs.contains("wx_temp")) {
            view.visibility = View.GONE
            return
        }
        val c = prefs.getFloat("wx_temp", 0f)
        val temp = Math.round(if (unit == "f") c * 9 / 5 + 32 else c)
        // Sits after the date on the same line: an icon for the sky, then the temperature. The city stays in settings.
        val code = prefs.getInt("wx_code", 0)
        view.text = "$temp°"
        view.contentDescription = "$temp° ${weatherWord(code)}"
        val icon = getDrawable(weatherIcon(code, prefs.getBoolean("wx_day", true)))!!.mutate().apply { setBounds(0, 0, dp(18), dp(18)) }
        view.setCompoundDrawablesRelative(icon, null, null, null)
        view.compoundDrawableTintList = ColorStateList.valueOf(view.currentTextColor)
        view.visibility = View.VISIBLE
        view.post { fitInk() }
    }

    /** The same WMO codes as icons. Clear and partly cloudy have a night version. */
    /** WMO weather codes, as Open-Meteo reports them. */
    private fun weatherWord(code: Int) = when (code) {
        0 -> getString(R.string.wx_clear)
        1, 2 -> getString(R.string.wx_partly_cloudy)
        3 -> getString(R.string.wx_cloudy)
        45, 48 -> getString(R.string.wx_fog)
        in 51..57 -> getString(R.string.wx_drizzle)
        in 61..67, in 80..82 -> getString(R.string.wx_rain)
        in 71..77, 85, 86 -> getString(R.string.wx_snow)
        in 95..99 -> getString(R.string.wx_thunderstorm)
        else -> ""
    }

    private fun getJson(url: String) = JSONObject(openStream(url).use { it.readBytes().decodeToString() })

    // ---------- continue watching (Android TV Watch Next) ----------

    private fun refreshWatchNext() {
        if (watchKey == null && shows.list.isEmpty()) showSkeleton()
        if (checkSelfPermission(TV_LISTINGS) != PackageManager.PERMISSION_GRANTED) {
            android.util.Log.w("Plume", "continue watching: no $TV_LISTINGS")
            showWatchNext(Cards(emptyList(), null, emptyList()))
            return
        }
        io.execute {
            val cards = try {
                queryWatchNext()
            } catch (e: Exception) {
                android.util.Log.w("Plume", "continue watching failed ($e)")
                Cards(emptyList(), null, emptyList())
            }
            ui.post { if (!isDestroyed) showWatchNext(cards) }
        }
    }

    /**
     * Two sources, same columns:
     * 1. The system Watch Next list (Netflix etc.), newest engagement first.
     * 2. Apps' own home-screen channels the user switched on (see [channelOn]); ones named "Continue Watching"
     *    are on to start with. Stremio publishes one (with progress and an autoPlay resume link) instead of
     *    using Watch Next, so signing in to Stremio on the TV is all it takes. Channel rows sort by their own
     *    last-watched time when the app sets one, else by the time the app was last opened from Plume, see [channelSortKey].
     * Newest first across apps, each app's [PER_APP] newest ahead of the rest, so one app with ten shows can't bury the others.
     */
    private fun queryWatchNext(): Cards {
        val hidden = prefs.getStringSet("hidden_watch", emptySet())!!
        val watchNextOn = WATCH_NEXT !in prefs.getStringSet("ch_flip", emptySet())!!
        // Jellyfin's Next Up joins Watch Next, after its own items: an item Wholphin already put there shows once.
        val watchNext = (if (watchNextOn) readPrograms(TvContract.WatchNextPrograms.CONTENT_URI, hidden) else emptyList()) + jellyfinNextUp(hidden)
        val on = continueChannels()
        autoRowName = if (watchNextOn) null
            else on.map { it.third }.distinct().singleOrNull()?.takeUnless { it.equals("Continue Watching", ignoreCase = true) }
        val off = prefs.getStringSet("cw_off", emptySet())!!
        if (cardsMode() != ShowRows.MIXED) return splitCards(watchNext, on, hidden, off)
        val channels = on.flatMap { (id) ->
            readPrograms(TvContract.buildPreviewProgramsUriForChannel(id), hidden, "ch$id")
        }
        // An app's "Continue watching" off hides its Watch Next items only: its own rows are chosen apart (see appShowsMenu).
        val all = watchNext.filter { it.second.pkg !in off } + channels
        android.util.Log.i("Plume", "continue watching: ${watchNext.size} from Watch Next, ${channels.size} from ${on.size} channels")
        publishingPkgs = all.mapNotNull { it.second.pkg }.toSet()
        return Cards(emptyList(), null, newestPerApp(all.distinctBy { it.second.jf ?: it.second.intent ?: it.second.title }, PER_APP) { it.group }
            .take(ROW_CARDS))
    }

    /**
     * By title and Per channel: a list of cards for Watch Next and one for each channel that is on, each in its own order
     * (the same rules as the mixed row: hidden shows and turned-off apps left out, no repeats, at most [ROW_CARDS]).
     * A source with nothing in it is left out. [ShowRows.ordered] puts Watch Next first, then the Continue Watching channels.
     */
    private fun splitCards(watchNext: List<Pair<Long, Prog>>, on: List<Triple<Long, String, String>>, hidden: Set<String>, off: Set<String>): Cards {
        val label = apps.associate { it.pkg to it.label }
        val found = ArrayList<Pair<ShowRows.Source, List<Prog>>>()
        val seen = HashSet<String>()
        fun add(key: String, title: String, kind: ShowRows.Kind, items: List<Pair<Long, Prog>>) {
            seen += items.mapNotNull { it.second.pkg }
            // An app's "Continue watching" off hides its Watch Next items only: its own rows are chosen apart.
            val shown = sourceCards(items, PER_APP, ROW_CARDS, { it.group }, { kind == ShowRows.Kind.WATCH_NEXT && it.pkg in off }) { it.intent ?: it.title }
            if (shown.isNotEmpty()) found += ShowRows.Source(key, title, kind) to shown
        }
        add(WATCH_NEXT, getString(R.string.watch_next_tab), ShowRows.Kind.WATCH_NEXT, watchNext)
        seerrTrending(hidden).takeIf { it.isNotEmpty() }?.let {
            found += ShowRows.Source(SEERR_TRENDING, getString(R.string.seerr_trending), ShowRows.Kind.OTHER) to it
        }
        jellyfinRows(hidden).forEach { (key, title, list) -> found += ShowRows.Source(key, title, ShowRows.Kind.OTHER) to list }
        // Jellyfin's Recently Added takes the place of a Jellyfin app's own (Wholphin's): built from the server's data,
        // opening in that app all the same. It keeps the replaced row's place in the order.
        val replacing = jellyfinOn() && jfRowOn("jf_latest")
        var replaced: String? = null
        for ((id, p, n) in on.distinctBy { (_, p, n) -> channelKey(p, n) }) {
            if (replacing && p in JELLYFIN_PLAYERS && n.contains("recent", ignoreCase = true)) { replaced = channelKey(p, n); continue }
            val kind = if (n.equals("Continue Watching", ignoreCase = true)) ShowRows.Kind.CONTINUE else ShowRows.Kind.OTHER
            // The app list can still be empty on the first read after a start: ask the package manager, or the name loses its app.
            val app = appName(label, p)
            // With Jellyfin connected, a Jellyfin app's rows are Jellyfin's own ("Recently Added", not "Wholphin · Recently added").
            val jellyfinRow = p in JELLYFIN_PLAYERS && jellyfinOn()
            val shown = tidyRowName(n)
            add(channelKey(p, n), if (jellyfinRow) titleCase(shown) else if (n == app || app.isNullOrBlank()) shown else "$app · $shown", kind,
                readPrograms(TvContract.buildPreviewProgramsUriForChannel(id), hidden, "ch$id"))
        }
        publishingPkgs = seen
        // A Jellyfin item shows once: in the first row that has it (Wholphin's Watch Next before Jellyfin's own rows).
        val shownItems = HashSet<String>()
        val order = rowsOrder().let { o -> if (replaced != null && JELLYFIN_LATEST !in o) o.map { if (it == replaced) JELLYFIN_LATEST else it } else o }
        val rows = ShowRows.ordered(found.map { it.first }, order).map { s -> found.first { it.first === s } }
            .map { (s, list) -> s to list.filter { it.jf == null || shownItems.add(it.jf) } }.filter { it.second.isNotEmpty() }
        // Per channel: the first source fills the shows row and every other one gets a row under it.
        if (cardsMode() == ShowRows.PER_CHANNEL) {
            val sources = rows.map { CardSource(it.first.key, it.first.title) }
            return Cards(sources, sources.firstOrNull(), rows.firstOrNull()?.second ?: emptyList(), below = sources.drop(1).zip(rows.drop(1).map { it.second }))
        }
        val at = ShowRows.current(rows.map { it.first.key }, prefs.getString("cards_src", null))
        val current = rows.firstOrNull { it.first.key == at }
        // The first posters of the other sources load in the background, so a switch finds them ready.
        val ahead = rows.filter { it !== current }.flatMap { r -> r.second.take(4).mapNotNull { it.image } }
            .take(8) // ponytail: the 6 MB poster cache holds ~18; more ahead would push out the row on show
        return Cards(rows.map { CardSource(it.first.key, it.first.title) }, current?.let { CardSource(it.first.key, it.first.title) }, current?.second ?: emptyList(), ahead)
    }

    // ---------- the servers' lists, kept for a quick start ----------

    /**
     * Jellyfin's and Seerr's last lists, kept on disk: after Plume was closed (Android closes it when another app needs
     * the memory), their rows show at once and update when the servers answer, instead of appearing late and pushing
     * the rows about.
     */
    private fun listsFile() = File(cacheDir, "lists.json")

    private fun saveLists() {
        val next = jfNext
        val latest = jfLatest
        val trending = trend
        io.execute {
            try {
                fun arr(l: List<Prog>) = org.json.JSONArray(l.map { p ->
                    JSONObject().put("t", p.title).put("s", p.sub).put("p", p.progress).put("i", p.image).put("u", p.intent)
                        .put("k", p.pkg).put("g", p.group).put("d", p.kind).put("y", p.year).put("m", p.tmdb).put("st", p.status).put("j", p.jf)
                })
                listsFile().writeText(JSONObject().put("next", arr(next)).put("latest", arr(latest)).put("trend", arr(trending)).toString())
            } catch (e: Exception) {
                android.util.Log.w("Plume", "lists not kept ($e)")
            }
        }
    }

    /** The kept lists, read once at start (the rows fetch new ones as usual). */
    private fun loadLists() {
        try {
            val o = JSONObject(listsFile().readText())
            fun list(name: String) = o.optJSONArray(name)?.let { a -> (0 until a.length()).map { i ->
                val p = a.getJSONObject(i)
                fun str(k: String) = if (p.isNull(k)) null else p.optString(k)
                fun int(k: String) = if (p.isNull(k) || !p.has(k)) null else p.optInt(k)
                Prog(p.optString("t"), p.optString("s"), p.optInt("p"), str("i"), str("u"), str("k"), str("g"), str("d"), int("y"), int("m"),
                    p.optInt("st", Seerr.STATUS_NONE), str("j"))
            } }.orEmpty()
            if (Jellyfin.config(this) != null) { jfNext = list("next"); jfLatest = list("latest") }
            if (Seerr.config(this) != null) trend = list("trend")
        } catch (_: Exception) {
            // None kept yet: the rows come when the servers answer.
        }
    }

    // ---------- Jellyfin's rows ----------

    /** Next Up and Recently Added as last fetched, and when; refreshed in the background (see jellyfinRows). */
    @Volatile private var jfNext: List<Prog> = emptyList()
    @Volatile private var jfLatest: List<Prog> = emptyList()
    @Volatile private var jfAt = 0L
    @Volatile private var jfFetching = false

    /** Jellyfin's own name for this TV, so the server lists it as one device. */
    private fun jellyfinDevice() = "plume-" + (Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "tv")

    /**
     * Jellyfin's rows (By title and Per channel), each on its own switch: (key, title, cards). Off the main thread it
     * gives the last lists at once and fetches new ones when they are [JF_MS] old (sooner after a card was opened, as
     * Next Up moves on); new lists redraw the rows. Hidden titles stay out, as on any row.
     */
    private fun jellyfinRows(hidden: Set<String>): List<Triple<String, String, List<Prog>>> {
        val config = Jellyfin.config(this) ?: return emptyList()
        val next = jfRowOn("jf_next")
        val latest = jfRowOn("jf_latest")
        if (System.currentTimeMillis() - jfAt > JF_MS && !jfFetching) {
            jfFetching = true
            val device = jellyfinDevice()
            web.execute {
                val got: Pair<List<Prog>, List<Prog>>? = try {
                    // Each row only while it is on: with the Jellyfin app's own rows, only the details are wanted.
                    (if (next) Jellyfin.nextUp(config, device).map(::jellyfinCard) else emptyList()) to
                        (if (latest) Jellyfin.latest(config, device).map(::jellyfinCard) else emptyList())
                } catch (e: Exception) {
                    android.util.Log.w("Plume", "Jellyfin rows failed ($e)")
                    null
                }
                jfAt = System.currentTimeMillis() - if (got == null) JF_MS - 5 * 60_000L else 0L
                jfFetching = false
                if (got != null && (got.first.map { it.jf to it.sub } != jfNext.map { it.jf to it.sub } || got.second.map { it.jf to it.sub } != jfLatest.map { it.jf to it.sub })) {
                    jfNext = got.first
                    jfLatest = got.second
                    saveLists()
                    ui.post { if (!isDestroyed) refreshWatchNext() }
                }
            }
        }
        fun shown(list: List<Prog>) = list.filter { hideKey(it.pkg, it.title) !in hidden }
        return listOfNotNull(Triple(JELLYFIN_LATEST, getString(R.string.jf_latest), shown(jfLatest)).takeIf { latest && it.third.isNotEmpty() })
    }

    /**
     * Jellyfin's Next Up for the Watch Next row, as (sort key, card): after every Watch Next item, in Jellyfin's order
     * (the show watched last first). Fetched with the rows (see [jellyfinRows]).
     */
    private fun jellyfinNextUp(hidden: Set<String>): List<Pair<Long, Prog>> {
        if (Jellyfin.config(this) == null || !jfRowOn("jf_next")) return emptyList()
        return jfNext.filter { hideKey(it.pkg, it.title) !in hidden }.mapIndexed { i, p -> (Long.MIN_VALUE / 2 - i) to p }
    }

    /**
     * The Jellyfin item a Jellyfin app's own card (its Watch Next or a channel) is for, from the item id in its link, so
     * it and Jellyfin's rows show each item once. Null for anything else.
     */
    private fun jellyfinItem(uri: String?, pkg: String?): String? {
        val extra = JELLYFIN_PLAYERS[pkg ?: return null]?.second ?: return null
        val intent = try { Intent.parseUri(uri ?: return null, Intent.URI_INTENT_SCHEME) } catch (_: Exception) { return null }
        return jellyfinId(intent.getStringExtra(extra) ?: intent.data?.getQueryParameter("itemId"))
    }

    /** A Jellyfin item as a card: the show's name, then the episode ("S2 E4 - Its Name") and the time left. */
    private fun jellyfinCard(i: Jellyfin.Item): Prog {
        val left = if (i.runTicks > 0 && i.positionTicks > 10_000_000L && i.positionTicks < i.runTicks) timeLeft((i.runTicks - i.positionTicks) / 10_000) else null
        val episode = if (i.season != null && i.episode != null) getString(R.string.season_episode, i.season.toString(), i.episode.toString()) else null
        val facts = when {
            i.movie -> movieFacts(i.year, i.genres, left != null)
            episode == null -> showFacts(i.year, i.seasons?.let { resources.getQuantityString(R.plurals.jf_seasons, it, it) }) // a show itself
            else -> listOfNotNull(episode, i.episodeName).joinToString(DETAIL_SEP).ifEmpty { null }
        }
        val sub = listOfNotNull(facts, left).joinToString(DETAIL_SEP)
        val progress = if (i.runTicks > 0) (i.positionTicks * 100 / i.runTicks).toInt().coerceIn(0, 100) else 0
        // "ch:" so it reads as a row's card (Hide this show); the player's mark on it, as it opens there.
        return Prog(i.title, sub, progress, i.image, null, jellyfinPlayer(), "ch:jellyfin", if (i.movie) "movie" else "tv", i.year, jf = jellyfinId(i.id))
    }

    /** The Jellyfin apps installed that open an item by its id, in [JELLYFIN_PLAYERS]' order. */
    private fun jellyfinPlayers() = JELLYFIN_PLAYERS.keys.filter { pkg ->
        try { packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
    }

    /** The app Jellyfin cards open in: the one picked while it is installed, else the first installed. */
    private fun jellyfinPlayer() = jellyfinPlayers().let { all -> prefs.getString("jf_player", null)?.takeIf { it in all } ?: all.firstOrNull() }

    /** Opens Jellyfin item [id] on its page in the chosen player; false when no player is installed. */
    private fun openJellyfin(id: String, from: View?): Boolean {
        val pkg = jellyfinPlayer() ?: return false
        val (activity, extra) = JELLYFIN_PLAYERS.getValue(pkg)
        jfAt = System.currentTimeMillis() - JF_MS + 60_000L // Next Up moves on once it is watched: look again soon
        startApp(Intent(Intent.ACTION_VIEW).setClassName(pkg, activity).putExtra(extra, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), from)
        return true
    }

    /** The Jellyfin apps that open an item: a page, as the list comes from the TV. */
    private fun pickJellyfinPlayer(back: () -> Unit) {
        val now = jellyfinPlayer()
        val apps = jellyfinPlayers()
        showPage(getString(R.string.jf_player), apps.map { pkg ->
            page(appLabel(this, pkg) ?: pkg, if (pkg == now) CHOSEN else "") {
                prefs.edit().putString("jf_player", pkg).apply()
                jfAt = 0L // the cards carry the player's mark
                refreshWatchNext()
                back()
            }
        }, apps.indexOf(now).coerceAtLeast(0), crumb = getString(R.string.bottom_row)) { back() }
    }

    /** Home Assistant's address and long-lived access token, for its item in the control center (see HomeAssistant). */
    private fun configureHomeAssistant(back: () -> Unit) = credentials(Credentials(
        getString(R.string.ha_section), getString(R.string.ha_help), getString(R.string.ha_section), HomeAssistant.form,
        listOf(getString(R.string.ha_url), getString(R.string.ha_token)), getString(R.string.ha_invalid), getString(R.string.ha_remove),
        saved = { HomeAssistant.config(this)?.let { mapOf("url" to it.url, "token" to it.token) } },
        apply = { values ->
            try {
                val config = values?.let { HomeAssistant.Config(it.getValue("url").trimEnd('/'), it.getValue("token")) }
                config?.let(HomeAssistant::check)
                HomeAssistant.save(this, config)
                null
            } catch (_: HomeAssistant.Refused) {
                getString(R.string.ha_refused)
            } catch (e: HomeAssistant.Redirected) {
                getString(R.string.ha_redirected, e.to)
            } catch (_: HomeAssistant.Untrusted) {
                getString(R.string.ha_untrusted)
            } catch (_: Exception) {
                getString(R.string.ha_unreachable)
            }
        },
        removed = back,
    ), back = back)

    /**
     * The devices Home Assistant's item shows: every light, climate device, switch, fan, scene and script, each with a switch. Asked from
     * the server each time the page opens; [list] is that answer when the page is drawn again after a switch.
     */
    private fun pickHomeDevices(focus: Int = 0, list: List<HomeAssistant.Entity>? = null, back: () -> Unit) {
        val title = getString(R.string.ha_devices)
        val crumb = getString(R.string.ha_section)
        if (list == null) {
            showPage(title, emptyList(), top = pageNote(getString(R.string.ha_loading), 2), crumb = crumb, back = back)
            HomeAssistant.refresh(this) { ok ->
                if (isDestroyed || pages.lastOrNull() != "$crumb › $title") return@refresh
                val all = HomeAssistant.sorted(HomeAssistant.all())
                if (!ok || all.isEmpty()) {
                    toast(getString(if (ok) R.string.ha_no_devices else R.string.ha_unreachable))
                    back()
                } else pickHomeDevices(focus, all, back)
            }
            return
        }
        val chosen = HomeAssistant.devices(this).map { it.id }.toSet()
        val kinds = mapOf(HomeAssistant.Kind.LIGHT to R.string.ha_light, HomeAssistant.Kind.CLIMATE to R.string.ha_climate, HomeAssistant.Kind.SWITCH to R.string.ha_switch,
            HomeAssistant.Kind.FAN to R.string.ha_fan, HomeAssistant.Kind.SCENE to R.string.ha_scene, HomeAssistant.Kind.SCRIPT to R.string.ha_script)
        showPage(title, list.mapIndexed { i, e ->
            page(e.name, toggle(e.id in chosen)) {
                HomeAssistant.choose(this, e, e.id !in chosen)
                pickHomeDevices(i, list, back)
            }
        }, focus, styles = list.map { e -> RowStyle(homeIcon(e.kind, false), sub = e.kind?.let { getString(kinds.getValue(it)) }) },
            crumb = crumb, back = back)
    }

    /** Jellyfin's address and sign-in, for its rows on Home (see Jellyfin). */
    private fun configureJellyfin(back: () -> Unit) = credentials(Credentials(
        getString(R.string.jellyfin), getString(R.string.jellyfin_help), getString(R.string.bottom_row), Jellyfin.form,
        listOf(getString(R.string.jellyfin_url), getString(R.string.jellyfin_user), getString(R.string.jellyfin_password)),
        getString(R.string.jellyfin_invalid), getString(R.string.jellyfin_remove),
        // The password is never kept: the page shows the address and the user, and asks for the password again.
        saved = { Jellyfin.config(this)?.let { mapOf("url" to it.url, "user" to it.user, "password" to "") } },
        apply = { values ->
            try {
                val config = values?.let { Jellyfin.signIn(it.getValue("url"), it.getValue("user"), it.getValue("password"), jellyfinDevice()) }
                Jellyfin.save(this, config)
                ui.post { jfNext = emptyList(); jfLatest = emptyList(); jfAt = 0L; refreshWatchNext() }
                null
            } catch (_: Jellyfin.Refused) {
                getString(R.string.jellyfin_refused)
            } catch (_: Exception) {
                getString(R.string.jellyfin_unreachable)
            }
        },
        removed = back,
    ), back = back)

    /** Refresh Home Screen: the apps, the rows and every server's lists read again now, not at their next turn. */
    private fun refreshHome() {
        closeLauncherSettings()
        trendAt = 0L
        jfAt = 0L
        refreshApps()
        refreshWatchNext()
    }

    // ---------- Seerr's trending row ----------

    /** The trending list last fetched, as cards, and when; refreshed in the background (see seerrTrending). */
    @Volatile private var trend: List<Prog> = emptyList()
    @Volatile private var trendAt = 0L
    @Volatile private var trendFetching = false

    private fun jellyfinOn() = Jellyfin.config(this) != null

    /** Next Up in Watch Next ([key] "jf_next") or the Recently Added row ("jf_latest"): on unless switched off. */
    private fun jfRowOn(key: String) = prefs.getBoolean(key, true)

    private fun seerrRowOn() = Seerr.config(this) != null && prefs.getBoolean("seerr_trending", true)

    /**
     * Seerr's trending titles as cards, for a row of their own (By title and Per channel). Off the main thread, it gives
     * the last list at once and fetches a new one when that is over half an hour old, or five minutes after a failure;
     * a new list redraws the rows. Its cards open nothing yet. Hidden titles stay out, as on any row.
     */
    private fun seerrTrending(hidden: Set<String>): List<Prog> {
        if (!seerrRowOn()) return emptyList()
        val config = Seerr.config(this) ?: return emptyList()
        if (System.currentTimeMillis() - trendAt > TREND_MS && !trendFetching) {
            trendFetching = true
            web.execute {
                val got = try {
                    Seerr.trending(config).map { t ->
                        // "ch:" so it reads as a row's card (Hide this show), not Continue Watching's.
                        Prog(t.title, listOfNotNull(t.year?.toString(), getString(if (t.kind == "movie") R.string.seerr_movie else R.string.seerr_tv),
                            seerrStatusName(t.status)).joinToString(DETAIL_SEP), 0, t.backdrop, null, null, "ch:seerr", t.kind, t.year, t.id, t.status)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("Plume", "Seerr trending failed ($e)")
                    null
                }
                trendAt = System.currentTimeMillis() - if (got == null) TREND_MS - 5 * 60_000L else 0L
                trendFetching = false
                if (got != null && got.map { it.title to it.status } != trend.map { it.title to it.status }) {
                    trend = got
                    saveLists()
                    ui.post { if (!isDestroyed) refreshWatchNext() }
                }
            }
        }
        // What Seerr already has in full is in the library, not something to find: left out (partly there stays).
        return trend.filter { hideKey(it.pkg, it.title) !in hidden && it.status != Seerr.STATUS_AVAILABLE }
    }

    /** Where a title stands on Seerr, for its card's detail line; nothing while it can still be requested. */
    private fun seerrStatusName(status: Int) = when (status) {
        Seerr.STATUS_AVAILABLE -> getString(R.string.seerr_available)
        Seerr.STATUS_PARTIAL -> getString(R.string.seerr_partial)
        Seerr.STATUS_PENDING, Seerr.STATUS_PROCESSING -> getString(R.string.seerr_requested)
        else -> null
    }

    /** A request being put together in the request dialog: which seasons, 4K or not, and the quality profile. */
    private class SeerrDraft(val p: Prog, val info: Seerr.RequestInfo) {
        /** Every season Seerr doesn't have or isn't getting, to start with. */
        var seasons: Set<Int> = info.seasons.filter { Seerr.requestable(it.status) }.map { it.number }.toSet()
        var four = false
        var profile: Int? = null // null: the server's own default
        var sending = false
        fun open() = info.seasons.filter { Seerr.requestable(it.status) }.map { it.number }
        /** The server it goes to: the default one of its kind (4K or not), as Seerr picks. */
        fun server() = info.servers.filter { it.is4k == four }.let { s -> s.firstOrNull { it.isDefault } ?: s.firstOrNull() }
        fun status() = if (four) info.status4k else info.status
        fun can() = if (p.kind == "tv") seasons.isNotEmpty() else Seerr.requestable(status())
    }

    /**
     * The request dialog for a Seerr title, in the settings panel, as Seerr's own: a show's seasons, the quality
     * profile (the server's default, e.g. 1080p, to start with), 4K when Seerr has a 4K server, then Request. From a
     * card's hold menu now, and from its own page later.
     */
    private fun requestSeerr(p: Prog) {
        val config = Seerr.config(this) ?: return
        val kind = p.kind ?: return
        val id = p.tmdb ?: return
        showPanel()
        showPage(getString(R.string.seerr_request_title, p.title), emptyList(), top = pageNote(getString(R.string.seerr_loading)), crumb = getString(R.string.seerr_trending)) { closeLauncherSettings() }
        var active = true
        pageExit = { active = false }
        web.execute {
            val info = runCatching { Seerr.requestInfo(config, kind, id) }
            ui.post {
                if (isDestroyed || !active) return@post
                info.onSuccess { requestPage(SeerrDraft(p, it)) }.onFailure {
                    android.util.Log.w("Plume", "Seerr request info failed ($it)")
                    closeLauncherSettings()
                    toast(getString(if (it is Seerr.Refused) R.string.seerr_request_refused else R.string.seerr_request_failed), long = true)
                }
            }
        }
    }

    private fun requestPage(d: SeerrDraft, focus: Int = 0) {
        val tv = d.p.kind == "tv"
        val server = d.server()
        val profile = d.profile ?: server?.profileId
        val rows = ArrayList<Triple<String, String, () -> Unit>>()
        if (tv) rows += page(getString(R.string.seerr_seasons), when {
            d.open().isEmpty() -> getString(R.string.seerr_nothing_left)
            d.seasons.size == d.open().size -> getString(R.string.seerr_all_n, d.seasons.size)
            else -> getString(R.string.n_of_m, d.seasons.size, d.open().size)
        }) { seasonsPage(d) }
        if (server != null && server.profiles.isNotEmpty())
            rows += page(getString(R.string.seerr_quality), server.profiles.firstOrNull { it.first == profile }?.second ?: getString(R.string.seerr_default)) { qualityPage(d) }
        if (d.info.servers.any { it.is4k }) rows += page(getString(R.string.seerr_4k), toggle(d.four)) {
            d.four = !d.four
            d.profile = null // the other server's own default
            requestPage(d, rows.indexOfFirst { it.first == getString(R.string.seerr_4k) })
        }
        rows += if (d.can()) page(getString(R.string.seerr_request)) { sendRequest(d) }
            else page(seerrStatusName(d.status()) ?: getString(R.string.seerr_nothing_left)) {}
        showPage(getString(R.string.seerr_request_title, d.p.title), rows, focus.coerceIn(0, rows.size - 1),
            crumb = getString(R.string.seerr_trending)) { closeLauncherSettings() }
    }

    /** A show's seasons: All, then each; one Seerr has or is getting shows that, and can't be picked. */
    private fun seasonsPage(d: SeerrDraft, focus: Int = 0) {
        val open = d.open()
        val rows = listOf(page(getString(R.string.seerr_all_seasons), toggle(open.isNotEmpty() && d.seasons.size == open.size)) {
            d.seasons = if (d.seasons.size == open.size) emptySet() else open.toSet()
            seasonsPage(d, 0)
        }) + d.info.seasons.mapIndexed { i, season ->
            val taken = seerrStatusName(season.status)
            page(season.name, taken ?: toggle(season.number in d.seasons)) {
                if (taken != null) return@page
                d.seasons = if (season.number in d.seasons) d.seasons - season.number else d.seasons + season.number
                seasonsPage(d, i + 1)
            }
        }
        showPage(getString(R.string.seerr_seasons), rows, focus, crumb = d.p.title) { requestPage(d) }
    }

    /** The server's quality profiles; its default marked as such. */
    private fun qualityPage(d: SeerrDraft) {
        val server = d.server() ?: return requestPage(d)
        val now = d.profile ?: server.profileId
        val rows = server.profiles.map { (id, name) ->
            page(if (id == server.profileId) getString(R.string.seerr_default_named, name) else name, if (id == now) CHOSEN else "") {
                d.profile = id
                requestPage(d, if (d.p.kind == "tv") 1 else 0)
            }
        }
        showPage(getString(R.string.seerr_quality), rows, server.profiles.indexOfFirst { it.first == now }.coerceAtLeast(0), crumb = d.p.title) {
            requestPage(d, if (d.p.kind == "tv") 1 else 0)
        }
    }

    private fun sendRequest(d: SeerrDraft) {
        if (d.sending) return
        val config = Seerr.config(this) ?: return
        val kind = d.p.kind ?: return
        val id = d.p.tmdb ?: return
        d.sending = true
        val server = d.server()
        web.execute {
            val said = try {
                Seerr.request(config, kind, id, if (kind == "tv") d.seasons.sorted() else null, server, d.profile ?: server?.profileId, d.four)
                getString(R.string.seerr_request_sent, d.p.title)
            } catch (_: Seerr.Refused) {
                getString(R.string.seerr_request_refused)
            } catch (e: Exception) {
                android.util.Log.w("Plume", "Seerr request failed ($e)")
                getString(R.string.seerr_request_failed)
            }
            ui.post {
                d.sending = false
                if (isDestroyed) return@post
                closeLauncherSettings()
                toast(said, long = true)
                trendAt = 0L // the card says Requested once the row comes back
                refreshWatchNext()
            }
        }
    }

    /** Apps last seen publishing, so the settings list includes them even without the permission check. */
    @Volatile private var publishingPkgs = emptySet<String>()

    /**
     * Apps that can feed Continue Watching: anything allowed to write TV listings, plus anything
     * actually publishing now. Built from installed apps each time, so new apps appear on their own.
     */
    private fun watchSources(): List<App> = apps.filter { a ->
        a.pkg in publishingPkgs || try {
            packageManager.getPackageInfo(a.pkg, PackageManager.GET_PERMISSIONS)
                .requestedPermissions?.contains(WRITE_EPG) == true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }.sortedBy { it.label.lowercase() }

    /**
     * Apps and rows: every app that offers shows, in the All apps grid, ticked while it adds any. OK opens its menu:
     * Continue watching (its Watch Next items, see cw_off) and each of its own rows (see channelOn), each on or off.
     */
    private fun pickShowSources() {
        val writers = watchSources().map { it.pkg }.toSet() // read once: it asks the package manager about every app
        val channels = appChannels().distinctBy { (_, p, n) -> channelKey(p, n) }
        val owners = channels.map { it.second }.toSet()
        val list = (apps.filter { it.pkg in writers || it.pkg in owners } + serviceApps()).sortedBy { it.label.lowercase() }
        fun cwOff() = prefs.getStringSet("cw_off", emptySet())!!
        fun flipped() = prefs.getStringSet("ch_flip", emptySet())!!
        fun on(a: App) = serviceOn(a.pkg) ?: (a.pkg in writers && a.pkg !in cwOff()) ||
            channels.any { (_, p, n) -> p == a.pkg && channelOn(n, channelKey(p, n), flipped(), channelsAllOn()) }
        choose(AppChoice(R.string.shows_from, R.string.choose_shows_hint, { list }, ::on,
            pick = { a, tile, mark ->
                if (a.pkg.startsWith(SERVICE)) serviceMenu(a.pkg, tile, mark)
                else appShowsMenu(a, tile, a.pkg in writers, channels.filter { it.second == a.pkg }, mark)
            },
            setting = R.string.shows_from) {
            watchKey = null
            refreshWatchNext()
        })
    }

    /** Jellyfin and Seerr in Enabled Apps: services, not apps, drawn as a plain mark like the HDMI tiles. */
    private fun serviceApps() = listOf(
        App(SERVICE_JELLYFIN, getString(R.string.jellyfin), Intent(), getDrawable(R.drawable.logo_jellyfin_mark)!!),
        App(SERVICE_SEERR, getString(R.string.seerr_name), Intent(), getDrawable(R.drawable.logo_seerr_mark)!!),
    )

    /** A service tile's tick: on once it is set up and gives Home something; null for an app. */
    private fun serviceOn(pkg: String) = when (pkg) {
        SERVICE_JELLYFIN -> jellyfinOn() && (jfRowOn("jf_next") || jfRowOn("jf_latest"))
        SERVICE_SEERR -> Seerr.config(this) != null
        else -> null
    }

    /**
     * A service's tile in Enabled Apps: not set up yet, its sign-in page (back to the grid after); set up, its controls in a
     * menu under the tile, as an app's rows are: switches flip in place, the rest open their page or a small menu.
     */
    private fun serviceMenu(pkg: String, tile: View, mark: () -> Unit, focus: Int = 0) {
        val toGrid = { pickShowSources() }
        fun page(open: (back: () -> Unit) -> Unit) {
            closeAllApps()
            showPanel()
            open(toGrid)
        }
        val jellyfin = pkg == SERVICE_JELLYFIN
        if (if (jellyfin) !jellyfinOn() else Seerr.config(this) == null) return page { if (jellyfin) configureJellyfin(it) else configureSeerr(it) }
        popupMenu(tile, below = true, focus = focus) { dismiss ->
            val rows = ArrayList<View>()
            fun row(name: String, value: String, change: () -> Unit) {
                val at = rows.size
                rows += settingsRow(name, value) { dismiss(); change(); mark(); serviceMenu(pkg, tile, mark, at) }
            }
            fun open(name: String, value: String, go: () -> Unit) { rows += settingsRow(name, value) { dismiss(); go() } }
            fun onOff(b: Boolean) = getString(if (b) R.string.on else R.string.off)
            if (jellyfin) {
                for ((key, label) in listOf("jf_next" to R.string.jf_next_up, "jf_latest" to R.string.jf_latest)) row(getString(label), onOff(jfRowOn(key))) {
                    prefs.edit().putBoolean(key, !jfRowOn(key)).apply()
                    jfAt = 0L // switched on, its list is fetched now
                    refreshWatchNext()
                }
                if (jellyfinPlayers().size > 1) open(getString(R.string.jf_player), jellyfinPlayer()?.let { appLabel(this, it) ?: it } ?: getString(R.string.jf_none)) { page(::pickJellyfinPlayer) }
                open(getString(R.string.service_account), Jellyfin.config(this)?.user.orEmpty()) { page(::configureJellyfin) }
            } else {
                if (cardsMode() != ShowRows.MIXED) row(getString(R.string.seerr_row), onOff(prefs.getBoolean("seerr_trending", true))) {
                    prefs.edit().putBoolean("seerr_trending", !prefs.getBoolean("seerr_trending", true)).apply()
                    trendAt = 0L
                    trend = emptyList()
                    refreshWatchNext()
                }
                open(getString(R.string.service_account), getString(R.string.seerr_set_up)) { page(::configureSeerr) }
            }
            rows
        }
    }

    /** One app's shows: Continue watching (it [writes] Watch Next) and each of its [channels]. OK flips one; the menu stays. */
    private fun appShowsMenu(a: App, tile: View, writes: Boolean, channels: List<Triple<Long, String, String>>, mark: () -> Unit, focus: Int = 0) {
        fun set(pref: String) = prefs.getStringSet(pref, emptySet())!!
        fun flip(pref: String, key: String) = prefs.edit().putStringSet(pref, if (key in set(pref)) set(pref) - key else set(pref) + key).apply()
        popupMenu(tile, below = true, focus = focus) { dismiss ->
            val rows = ArrayList<View>()
            fun row(name: String, on: Boolean, change: () -> Unit) {
                val at = rows.size
                rows += settingsRow(name, getString(if (on) R.string.on else R.string.off)) {
                    dismiss()
                    change()
                    mark()
                    appShowsMenu(a, tile, writes, channels, mark, at)
                }
            }
            if (writes) row(getString(R.string.continue_watching), a.pkg !in set("cw_off")) {
                flip("cw_off", a.pkg)
                // Watch Next as a whole was off (the old Channels list could do that): turning an app's on brings it back.
                if (a.pkg !in set("cw_off") && WATCH_NEXT in set("ch_flip")) flip("ch_flip", WATCH_NEXT)
            }
            for ((_, p, n) in channels) row(n, channelOn(n, channelKey(p, n), set("ch_flip"), channelsAllOn())) { flip("ch_flip", channelKey(p, n)) }
            rows
        }
    }

    /**
     * Every other app's home-screen channel as (id, package, name); empty where Android won't let us read them. Only
     * preview channels: a live TV app (TCL's Live TV) lists hundreds of broadcast channels in the same table, which are
     * programme guides, not rows of shows.
     */
    private fun appChannels(): List<Triple<Long, String, String>> = try {
        val out = ArrayList<Triple<Long, String, String>>()
        contentResolver.query(TvContract.Channels.CONTENT_URI, null, null, null, null)?.use { c ->
            val name = c.getColumnIndex("display_name")
            val pkg = c.getColumnIndex("package_name")
            val id = c.getColumnIndex("_id")
            val type = c.getColumnIndex("type")
            while (c.moveToNext()) {
                val p = c.getString(pkg) ?: continue
                val n = c.getString(name) ?: continue
                if (type >= 0 && c.getString(type) != TvContract.Channels.TYPE_PREVIEW) continue
                if (p != packageName) out += Triple(c.getLong(id), p, n)
            }
        }
        out
    } catch (e: Exception) {
        emptyList()
    }

    private fun channelKey(pkg: String, name: String) = "$pkg/$name"

    private fun continueChannels(): List<Triple<Long, String, String>> {
        val flipped = prefs.getStringSet("ch_flip", emptySet())!!
        return appChannels().filter { (_, p, n) -> channelOn(n, channelKey(p, n), flipped, channelsAllOn()) }
    }

    /** The one channel on, unless it's a "Continue Watching" one: the bottom row is named after it. */
    @Volatile private var autoRowName: String? = null

    /** The bottom row's name: the user's own, else the one channel on, else Continue Watching. */
    private fun rowName() = autoRowName ?: getString(R.string.continue_watching)

    /**
     * Only the columns [readPrograms] reads. A null projection makes the TV provider select every column Android
     * knows, split_id included (added in Android 12); some TVs upgraded to 12 (Philips 2019 OLEDs) never added it to
     * watch_next_programs, so the whole query failed and Continue Watching stayed empty.
     * weight exists only for preview programs; watch_next_type and the engagement time only for Watch Next.
     */
    private fun programColumns(uri: Uri): Array<String> {
        val common = arrayOf("browsable", "title", "package_name", "season_display_number", "episode_display_number",
            "duration_millis", "last_playback_position_millis", "thumbnail_uri", "poster_art_uri", "poster_art_aspect_ratio",
            "type", "intent_uri", "release_date")
        return if (uri.pathSegments.firstOrNull() == TvContract.WatchNextPrograms.CONTENT_URI.pathSegments.first())
            common + arrayOf("watch_next_type", "last_engagement_time_utc_millis")
        else common + "weight"
    }

    /** Pairs of (sort key, item), see [watchSortKey]; a [group] is a channel, its rows sorted by [channelSortKey] and [byWeight]. */
    private fun readPrograms(uri: Uri, hidden: Set<String>, group: String? = null): List<Pair<Long, Prog>> {
        val out = ArrayList<Triple<Long, Long, Prog>>()
        val cursor = contentResolver.query(uri, programColumns(uri), null, null, null)
        if (cursor == null) android.util.Log.w("Plume", "no TV provider answer for $uri") // provider hidden from us or missing
        cursor?.use { c ->
            fun str(col: String) = c.getColumnIndex(col).let { if (it < 0 || c.isNull(it)) null else c.getString(it) }
            fun num(col: String) = c.getColumnIndex(col).let { if (it < 0 || c.isNull(it)) 0L else c.getLong(it) }
            while (c.moveToNext()) {
                if (str("browsable") == "0") continue
                val title = str("title") ?: continue
                if (hideKey(str("package_name"), title) in hidden) continue
                val season = displayNumber(str("season_display_number"))
                val episode = displayNumber(str("episode_display_number"))
                val duration = num("duration_millis")
                val position = num("last_playback_position_millis")
                // "Show - Season 2" shows as "Show", with the season on the detail line (unless S1 E2 already says it).
                val (name, titleSeason) = splitSeason(title)
                val sub = listOfNotNull(
                    if (season != null && episode != null) getString(R.string.season_episode, season, episode)
                    else (titleSeason ?: season)?.let { getString(R.string.season_only, it) },
                    // Under a second in means "not really started": no "time left", no bar.
                    if (duration > 0 && position in 1000 until duration) timeLeft(duration - position) else null,
                ).joinToString(DETAIL_SEP)
                val progress = if (duration > 0 && position >= 1000) (position * 100 / duration).toInt().coerceIn(0, 100) else 0
                val pkg = str("package_name")
                val thumbnail = str("thumbnail_uri")
                val poster = str("poster_art_uri")
                val kind = when (str("type")?.toIntOrNull()) {
                    TvContract.PreviewPrograms.TYPE_MOVIE -> "movie"
                    TvContract.PreviewPrograms.TYPE_TV_SERIES, TvContract.PreviewPrograms.TYPE_TV_SEASON,
                    TvContract.PreviewPrograms.TYPE_TV_EPISODE -> "tv"
                    else -> null // clips, games, tracks: no Rotten Tomatoes page
                }
                val intent = str("intent_uri")
                val prog = Prog(name, sub, progress, thumbnail ?: poster, intent, pkg, group ?: pkg,
                    kind, str("release_date")?.take(4)?.toIntOrNull()?.takeIf { it in 1888..2100 }, jf = jellyfinItem(intent, pkg))
                val engaged = num("last_engagement_time_utc_millis")
                out += Triple(num("weight"),
                    if (group == null) watchSortKey(num("watch_next_type"), engaged) else channelSortKey(engaged, prefs.getLong("t_$pkg", 0)), prog)
            }
        }
        return byWeight(out)
    }

    /** "mixed" (every source in one row), "title" (one row, switched with its title) or "stack" (one row per source, Down and Up). */
    private fun cardsMode() = ShowRows.mode(prefs.getString("cards_rows", null))

    /**
     * The Rows page: one line for each way to group the shows, to select (not a value to step through). The picked one has a
     * tick, and the help line under the list says what it does and which keys to press.
     */
    private fun pickCardsRows(focusAt: Int = CARDS_ROWS.keys.indexOf(cardsMode())) {
        val current = cardsMode()
        val help = mapOf(ShowRows.MIXED to R.string.help_cards_mixed, ShowRows.BY_TITLE to R.string.help_cards_title, ShowRows.PER_CHANNEL to R.string.help_cards_each)
        val rows = CARDS_ROWS.map { (mode, name) ->
            page(getString(name), if (mode == current) CHOSEN else "") {
                prefs.edit().putString("cards_rows", mode).apply()
                watchKey = null
                refreshWatchNext()
                pickCardsRows()
            }
        }
        // Split by source with one source only, the row looks like Mixed: say so, or the choice seems to do nothing.
        val note = getString(R.string.cards_rows_note) + if (current != ShowRows.MIXED && cardSources.size == 1) " " + getString(R.string.cards_rows_one) else ""
        showPage(getString(R.string.cards_rows), rows, focusAt, styles = CARDS_ROWS.keys.map { RowStyle(help = getString(help.getValue(it))) },
            top = pageNote(note, 5)) {
            renderSettings(R.string.cards_rows)
        }
        cardsPage = true // the sources are known a moment after a choice: the note is drawn again then (see showWatchNext)
        pageExit = { cardsPage = false }
    }

    private var cardsPage = false

    /** By title with at least two sources: the title is a pill you can select. */
    private fun canCycle() = cardsMode() == ShowRows.BY_TITLE && cardSources.size > 1

    /** By title: Left or Right on the title shows the next or the previous source. */
    private fun cycleSource(d: Int) {
        switchX = d
        switchTo(ShowRows.beside(cardSources.map { it.key }, cardCurrent?.key, d) ?: return) // stops at the ends, as the arrows show
    }

    private fun switchTo(key: String) {
        prefs.edit().putString("cards_src", key).apply()
        switching = true
        // The title answers the key at once; the cards follow when the new list is read.
        cardSources.firstOrNull { it.key == key }?.let { cardCurrent = it; showTitle(fade = true) }
        refreshWatchNext()
    }

    /** Where the new content of a source change comes from: +1 right, -1 left (the key's direction). */
    private var switchX = 0

    /** What the row is called: its own name when mixed, else the source on show. */
    private fun rowTitle(): CharSequence {
        val cur = cardCurrent
        if (cardsMode() == ShowRows.MIXED || cur == null) return rowName()
        return rowLabel(cur)
    }

    /**
     * By title, the row has one title: the source on show, then a counter (dots up to five sources, "2 / 7" past that).
     * It can be selected: a glass chip that fits the name, with the arrows after the name. The chip's start edge
     * never moves, so the name sits on the grid edge, where the plain title sits, for every source.
     */
    private fun setUpTitle() {
        watchTitle.isFocusable = false
        watchTitle.isSingleLine = true
        watchTitle.compoundDrawablePadding = dp(8)
        watchTitle.setOnFocusChangeListener { _, focused ->
            watchTitle.chip = focused
            watchTitle.animate().alpha(if (focused) 1f else titleAlpha).setDuration(160).start()
            showTitle()
        }
        (watchTitle.parent as ViewGroup).clipChildren = false // the chip can shrink past the label's new width
    }

    /** Change the title without interrupting the row's visibility or focus animations. */
    private fun showTitle(fade: Boolean = false) {
        val cycle = canCycle()
        watchTitle.isFocusable = cycle
        val ink = watchTitle.currentTextColor
        watchTitle.chipColor = if (Color.luminance(ink) > 0.5f) 0x38FFFFFF else 0x24000000
        val at = cardSources.indexOfFirst { it.key == cardCurrent?.key }
        // Arrows only while selected, one for each way that has another source, both after the name (left one on the left, as
        // the remote's keys), so the chip's start edge stays in one place for every source.
        val ids = listOfNotNull(R.drawable.ms_chevron_left.takeIf { at > 0 }, R.drawable.ms_chevron_right.takeIf { at in 0 until cardSources.size - 1 })
        val c = dp(CHEVRON)
        val arrows = if (!cycle || ids.isEmpty()) null else LayerDrawable(ids.map { getDrawable(it)!!.mutate().apply { setTint(ink) } }.toTypedArray()).apply {
            ids.indices.forEach { setLayerSize(it, c, c); setLayerGravity(it, Gravity.LEFT or Gravity.TOP); setLayerInset(it, it * (c + dp(4)), 0, 0, 0) }
            setBounds(0, 0, ids.size * c + (ids.size - 1) * dp(4), c)
            alpha = if (watchTitle.isFocused) 255 else 0
        }
        watchTitle.setCompoundDrawablesRelative(null, null, arrows, null)
        val side = if (cycle) dp(12) else 0
        watchTitle.setPaddingRelative(side, dp(4), side, dp(4))
        val lp = watchTitle.layoutParams as LinearLayout.LayoutParams
        val start = -side
        if (lp.marginStart != start) { lp.marginStart = start; watchTitle.layoutParams = lp }
        val room = ((resources.displayMetrics.widthPixels - dp(96)) * 2 / 3).toFloat()
        val name = TextUtils.ellipsize(rowTitle(), watchTitle.paint, room, TextUtils.TruncateAt.END)
        val text: CharSequence = if (cardsMode() != ShowRows.BY_TITLE || cardSources.size < 2 || at < 0) name else {
            val count = if (cardSources.size <= 5) cardSources.indices.joinToString(" ") { if (it == at) "●" else "○" }
                else "${at + 1} / ${cardSources.size}"
            SpannableStringBuilder(name).append("   ").also {
                val from = it.length
                it.append(count)
                if (cardSources.size <= 5) it.setSpan(android.text.style.RelativeSizeSpan(0.75f), from, it.length, 0)
                it.setSpan(ForegroundColorSpan((ink and 0xFFFFFF) or (0x99 shl 24)), from, it.length, 0)
            }
        }
        val shift = dp(16).toFloat()
        watchTitle.change(text, if (fade) TITLE_SLIDE_MS else 0, offsetX = switchX * shift)
    }

    private fun hideKey(pkg: String?, title: String) = "$pkg/$title"

    /** A card from an app's own row (a channel), not from Continue Watching: hiding it is worded for what it is. */
    private fun fromRow(p: Prog) = p.group?.startsWith("ch") == true

    /** We can't delete another app's Watch Next row, so hiding is a local filter. */
    private fun hideWatch(p: Prog) {
        val hidden = prefs.getStringSet("hidden_watch", emptySet())!! + hideKey(p.pkg, p.title)
        prefs.edit().putStringSet("hidden_watch", hidden).apply()
        toast(getString(if (fromRow(p)) R.string.show_hidden else R.string.hidden_from_cw))
        refreshWatchNext()
    }

    /**
     * Small source-app mark for the details line, the same mark the apps row shows: the bundled logo (wordmarks too),
     * else the mark traced from the icon's foreground, in the brand colour with colour icons. Only an app with neither
     * shows its whole icon (greyscale unless colour). Second: whether the mark takes the text colour (see INK_MARK).
     */
    internal fun sourceMark(pkg: String?, text: Int = watchInk): Pair<Drawable, Boolean>? {
        if (pkg == null) return null
        val colour = cwColour()
        LOGOS[pkg]?.let { logo ->
            val brand = BRAND_COLOURS[pkg]?.takeIf { colour }
            return getDrawable(logo.first)!!.mutate().apply { setTint(brand ?: text) } to (brand == null)
        }
        apps.firstOrNull { it.pkg == pkg }?.let { a ->
            cachedGlyph(a)?.let { g ->
                val accent = if (colour) cachedAccent(a) else null
                return g.mutate().apply { setTint(accent ?: text) } to (accent == null)
            }
        }
        return try {
            packageManager.getApplicationIcon(pkg).mutate().apply { if (!colour) colorFilter = GREYSCALE } to false
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    internal fun sourceIcon(pkg: String?, text: Int = watchInk): Drawable? = sourceMark(pkg, text)?.first

    private fun timeLeft(ms: Long): String {
        val min = ms / 60_000
        return if (min >= 60) getString(R.string.time_left_hm, min / 60, min % 60) else getString(R.string.time_left_m, min)
    }

    private fun showWatchNext(cards: Cards) {
        val list = cards.list
        fun stamp(p: Prog) = "${p.title}/${p.sub}/${p.progress}/${p.image}"
        val key = ShowRows.stamp(cards.sources.map { it.key to it.title }, cards.current?.key,
            list.map { stamp(it) } + cards.below.flatMap { (s, l) -> listOf("#${s.key}") + l.map { stamp(it) } })
        if (key == watchKey) { // unchanged: keep views (and focus) as they are, just fill in missing posters
            retryPosters()
            return
        }
        if (list.firstOrNull()?.group != SKELETON) saveSkeleton(cards)
        // Another source of the same row: the title and the cards stay where they are and change their content.
        val inPlace = switching && watchRow.childCount > 0 && list.isNotEmpty() && cardCurrent != null
        switching = false
        watchKey = key
        shows.list = list
        cardSources = cards.sources
        cardCurrent = cards.current
        for (uri in cards.ahead) if (posters.get(uri) == null && loading.add(uri)) posterIo.execute {
            try { decode(uri)?.let { posters.put(uri, it) } } catch (e: Exception) { android.util.Log.w("TvHome", "poster failed: $uri ($e)") } finally { loading.remove(uri) }
        }
        if (cardsPage) pickCardsRows((settingsList.indexOfChild(currentFocus) - 1).coerceIn(0, CARDS_ROWS.size - 1)) // child 0 is the note
        showStack(cards.below)
        if (inPlace) { // no wait for posters: each one fades in on its card when it is there
            showTitle(fade = true)
            swapCards()
            return
        }
        showTitle()
        val focusedAt = watchRow.indexOfChild(currentFocus?.parent as? View)
        val focusedKey = (currentFocus?.getTag(R.id.watchRow) as? Prog)?.let { cardKey(it) } // the same show, whatever place it has now
        watchRow.removeAllViews()
        placeRow(animate = false)
        // ~16 ms per card here and only four show at once: the first four now, the next four on the next frame.
        shows.fill(3)
        watchRow.post { fitInk() }
        ui.post { if (watchKey == key) shows.fill(CARDS_AHEAD - 1) } // unless a newer list replaced this one
        if (focusedAt >= 0) {
            val at = shows.list.indexOfFirst { cardKey(it) == focusedKey }.takeIf { it >= 0 } ?: focusedAt.coerceAtMost(shows.list.size - 1)
            shows.fill(at) // the card may be past the first ones that are built
            ((watchRow.getChildAt(at) as? LinearLayout)?.getChildAt(0) ?: appRow.getChildAt(0))?.requestFocus()
        }
    }

    // ---------- skeleton rows, while the first rows load ----------

    /**
     * The rows Home showed last (the Rows choice, then each row's key and name), kept so the next start can lay them
     * out at once with stand-in cards (see showSkeleton). Written only when it changed.
     */
    private fun saveSkeleton(cards: Cards) {
        val rows = if (cardsMode() == ShowRows.MIXED || cards.sources.isEmpty()) listOf("" to rowName()) else cards.sources.map { it.key to it.title }
        val value = (listOf(cardsMode()) + rows.map { (k, t) -> "$k\t$t" }).joinToString("\n")
        if (rows.isNotEmpty() && cards.list.isNotEmpty() && prefs.getString("skeleton", null) != value) prefs.edit().putString("skeleton", value).apply()
    }

    /**
     * Before the first rows come (a start, or Plume reopened after Android closed it), the rows it showed last, laid out
     * with stand-in cards: the cards' plain ground, no pictures, no text, so nothing moves when the real ones take their
     * places (layout shift). Still, not shimmering: an animation would redraw the window every frame.
     */
    private fun showSkeleton() {
        val saved = prefs.getString("skeleton", null)?.split('\n') ?: return
        if (saved.firstOrNull() != cardsMode()) return // laid out for another Rows choice
        val rows = saved.drop(1).mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 }?.let { CardSource(it[0], it[1]) } }
        if (rows.isEmpty()) return
        fun stand() = List(SKELETON_CARDS) { Prog(" ", " ", 0, null, null, null, SKELETON) }
        val cards = when (cardsMode()) {
            ShowRows.MIXED -> Cards(emptyList(), null, stand())
            ShowRows.PER_CHANNEL -> Cards(rows, rows.first(), stand(), below = rows.drop(1).map { it to stand() })
            else -> Cards(rows, rows.first(), stand())
        }
        showWatchNext(cards)
    }

    // ---------- moving a Per channel row (hold OK on a card › Move row) ----------

    /** The row being moved: Up and Down move it, OK places it, Back puts every row back. Null while none is. */
    private var movingRow: String? = null
    private var rowsBefore = emptyList<String>()

    private fun rowsOrder() = prefs.getString("rows_order", null)?.split(',').orEmpty()

    /** Per channel's rows on screen, top to bottom, by source key. Empty in the other modes, which have one row. */
    private fun rowKeys() = if (cardsMode() != ShowRows.PER_CHANNEL) emptyList() else listOfNotNull(cardCurrent?.key) + stacked().mapNotNull { it.source?.key }

    private fun rowKeyOf(card: View): String? {
        val row = card.parent?.parent ?: return null
        return if (row === watchRow) cardCurrent?.key else stackRows.firstOrNull { it.row === row }?.source?.key
    }

    /** A row's title; the one being moved is marked, so it's clear what Up and Down move. */
    /**
     * A row's title: its provider's mark in place of the provider's name where there is a plain mark (drawn in the
     * title's own colour, so it follows the ink), else the name as it is. "↕" leads while the row is being moved.
     */
    private fun rowLabel(s: CardSource): CharSequence {
        val moving = if (s.key == movingRow) "↕  " else ""
        val (mark, name) = rowMark(s.key) ?: return moving + s.title
        val h = (watchTitle.textSize * 0.85f).toInt()
        val w = if (mark.intrinsicWidth > 0 && mark.intrinsicHeight > 0) (h * mark.intrinsicWidth / mark.intrinsicHeight).coerceIn(h, h * 4) else h
        return SpannableStringBuilder(moving).append(" ", KeyIcon(mark.mutate(), h, w), 0).append("  ").append(name)
    }

    /** A row's provider mark and its name without the provider: Seerr's and Jellyfin's rows, and apps' rows with a plain mark. */
    private fun rowMark(key: String): Pair<Drawable, String>? = when {
        key == SEERR_TRENDING -> getDrawable(R.drawable.logo_seerr_mark)!! to getString(R.string.trending)
        key == JELLYFIN_LATEST -> getDrawable(R.drawable.logo_jellyfin_mark)!! to getString(R.string.jf_latest)
        // An app's mark as a shape only (the title colours it, whatever the cards' colour setting): a bundled logo, else
        // the mark traced from its icon. An app with neither keeps its name: its whole icon would be a blot in the line.
        '/' in key && !key.startsWith(WATCH_NEXT) -> key.substringBefore('/').let { pkg ->
            LOGOS[pkg]?.let { getDrawable(it.first) } ?: apps.firstOrNull { it.pkg == pkg }?.let { cachedGlyph(it) }
        }?.let { it to titleCase(tidyRowName(key.substringAfter('/'))) }
        else -> null
    }

    private fun startRowMove(key: String) {
        rowsBefore = rowKeys()
        movingRow = key
        relabelRows()
        toast(getString(R.string.move_row_hint))
    }

    /** Every key while a row moves. Left and Right still browse its cards. */
    private fun rowMoveKey(e: KeyEvent, confirm: Boolean): Boolean {
        val key = movingRow ?: return false
        val down = e.action == KeyEvent.ACTION_DOWN
        when {
            e.keyCode == KeyEvent.KEYCODE_BACK -> if (!down) endRowMove(keep = false)
            confirm -> if (!down) endRowMove(keep = true)
            e.keyCode == KeyEvent.KEYCODE_DPAD_UP || e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                if (moveRow(key, if (e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1)) saveRowsOrder(rowKeys())
            }
            else -> return false
        }
        return true
    }

    private fun endRowMove(keep: Boolean) {
        val key = movingRow ?: return
        // Back: the rows step back to where they were, the same way they moved (nothing is built again).
        if (!keep) for (k in rowsBefore) {
            val at = rowKeys().indexOf(k)
            val want = rowsBefore.indexOf(k)
            repeat(maxOf(0, at - want)) { moveRow(k, -1) }
        }
        movingRow = null
        saveRowsOrder(rowKeys())
        relabelRows()
        rowOf(key)?.landing()?.requestFocus()
    }

    /**
     * Moves row [key] one place up (-1) or down (+1) by moving the rows that are already on screen, so no card is built
     * again and no poster loads again (building them all again on each press dropped frames and flashed the posters).
     * Two stacked rows swap their places in the stack; the shows row and the first stacked row swap their cards. False
     * past either end.
     */
    private fun moveRow(key: String, d: Int): Boolean {
        val keys = rowKeys()
        val i = keys.indexOf(key)
        val j = i + d
        if (i < 0 || j !in keys.indices) return false
        val upper = minOf(i, j)
        if (upper == 0) swapTopRow() else {
            val list = stackRows.toMutableList()
            val a = list[upper - 1]
            val b = list[upper]
            list[upper - 1] = b
            list[upper] = a
            stackRows = list
            // The lower row's box goes above the upper one; the stack eases the rows into their new places.
            val box = b.row.parent.parent as View
            stack.removeView(box)
            stack.addView(box, upper - 1)
            glass.kick(ROW_EASE_MS + 100)
        }
        cardSources = listOfNotNull(cardCurrent) + stackRows.mapNotNull { it.source }
        relabelRows()
        labelRows()
        rowOf(key)?.landing()?.requestFocus()
        stack.post { fitInk() } // the rows now sit over other parts of the wallpaper
        return true
    }

    /** The shows row and the first stacked row trade their cards (the same views, posters and all), lists and titles. */
    private fun swapTopRow() {
        val r = stackRows.firstOrNull() ?: return
        val top = cardCurrent ?: return
        val topCards = shows.columns()
        val rowCards = r.columns()
        val topScroll = watchScroll.scrollX
        val rowScroll = (r.row.parent as View).scrollX
        watchRow.removeAllViews()
        r.row.removeAllViews()
        rowCards.forEach(watchRow::addView)
        topCards.forEach(r.row::addView)
        val topList = shows.list
        val topLast = shows.last
        shows.list = r.list
        shows.last = r.last
        cardCurrent = r.source
        stackRows = listOf(CardRow(r.row, topList, top, r.title).also { it.last = topLast }) + stackRows.drop(1)
        // Each scroller keeps the place its cards were scrolled to.
        watchScroll.scrollTo(rowScroll, 0)
        (r.row.parent as View).scrollTo(topScroll, 0)
        shows.adopt()
        stackRows[0].adopt()
        showTitle()
    }

    /** The rows' titles again: the moving one marked, the rest as they are (see rowLabel). */
    private fun relabelRows() {
        showTitle()
        for (r in stackRows) r.source?.let { r.title?.text = rowLabel(it) }
    }

    /** The row on screen holding source [key]. */
    private fun rowOf(key: String) = if (cardCurrent?.key == key) shows else stackRows.firstOrNull { it.source?.key == key }

    private fun saveRowsOrder(keys: List<String>) = prefs.edit().putString("rows_order", keys.joinToString(",")).apply()

    /** The same cards built again (a new look, other source icons), the Per channel rows with them. */
    private fun redrawCards() {
        watchKey = null
        showWatchNext(Cards(cardSources, cardCurrent, shows.list, below = stackRows.map { it.source!! to it.list }))
    }

    /** Split by source, a card without details keeps their space, or the row would change height with the source. */
    private fun detailsVisibility(sub: TextView) =
        if (sub.text.isNotEmpty()) View.VISIBLE
        else if (cardsMode() == ShowRows.MIXED) View.GONE else View.INVISIBLE

    /**
     * A card's title and details line: shown, or [hidden] (INVISIBLE or GONE). The progress bar stays on the poster.
     * Per channel, as on Google TV, only the focused card shows its title. The details (time left, a price) show on the
     * focused card only; the others keep their space where a title stands under them, so the row doesn't jump.
     */
    private fun cardText(col: ViewGroup, on: Boolean, hidden: Int) {
        val parts = CardParts(col)
        val sub = parts.sub
        val title = on && (cardsMode() != ShowRows.PER_CHANNEL || parts.frame.isFocused)
        rating(parts, on && parts.frame.isFocused)
        show(parts.title, if (title) View.VISIBLE else if (on) View.GONE else hidden, 1f)
        show(sub, if (on && parts.frame.isFocused) detailsVisibility(sub) else if (on && title) View.INVISIBLE else if (on) View.GONE else hidden, 0.8f)
    }

    /** Titles being looked up in Seerr now, so a card focused again doesn't ask twice. Main thread. */
    private val rating = HashSet<String>()

    /**
     * The focused card's detail line starts with its Rotten Tomatoes score ("🍅 94% • 1 hr left"),
     * when Seerr is set up and finds the title; other cards show their line as it is. A score not known yet is looked
     * up once and appears when it comes, if the card still has focus.
     */
    /**
     * Whether a card is worth a Rotten Tomatoes lookup: Seerr's and Jellyfin's own cards, and the streaming apps and media
     * servers in [RT_APPS]. Not YouTube, live TV or anything else whose "movies" are clips, so no lookup is wasted.
     */
    private fun scored(p: Prog) = rtScore() != "off" && (p.tmdb != null || p.jf != null || p.pkg in RT_APPS || p.pkg in JELLYFIN_PLAYERS)

    private fun rating(parts: CardParts, focused: Boolean) {
        val p = parts.frame.getTag(R.id.watchRow) as? Prog ?: return
        val kind = p.kind
        val config = if (focused && kind != null && scored(p)) Seerr.config(this) else null
        if (config == null || kind == null) return scoreLine(parts.sub, p, null)
        val (known, scores) = Seerr.cached(this, kind, p.title, p.year, p.tmdb)
        if (known) return scoreLine(parts.sub, p, scores?.pick(audienceScore()))
        scoreLine(parts.sub, p, null)
        val key = Seerr.cacheKey(kind, p.title, p.year, p.tmdb)
        if (!rating.add(key)) return
        web.execute {
            val found = try {
                Seerr.score(this, config, kind, p.title, p.year, p.tmdb)
            } catch (e: Exception) {
                android.util.Log.w("Plume", "Seerr score failed ($e)") // not kept: the next focus asks again
                null
            }
            ui.post {
                rating.remove(key)
                if (!isDestroyed && parts.frame.isFocused && parts.frame.getTag(R.id.watchRow) === p) {
                    scoreLine(parts.sub, p, found?.pick(audienceScore()))
                    parts.sub.visibility = detailsVisibility(parts.sub)
                }
            }
        }
    }

    /** Rotten Tomatoes Score: the audience's Popcornmeter instead of the critics' Tomatometer. */
    private fun audienceScore() = prefs.getString("rt_score", "critics") == "audience"

    /** Rotten Tomatoes Score: Off, Critics or Audience. Only with Seerr set up; Off otherwise. */
    private fun rtScore() = if (Seerr.config(this) == null) "off" else prefs.getString("rt_score", "critics")!!

    /**
     * [p]'s detail line, with [score] at its start, then the separator between its other parts: the critics' tomato or splat, or the audience's upright or
     * spilled bucket.
     */
    private fun scoreLine(sub: TextView, p: Prog, score: Seerr.Score?) {
        if (score == null) {
            if (sub.text.toString() != p.sub) sub.text = p.sub
            return
        }
        val icon = getDrawable(if (audienceScore()) (if (score.fresh) R.drawable.ic_popcorn else R.drawable.ic_popcorn_spilled)
            else if (score.fresh) R.drawable.ic_tomato else R.drawable.ic_splat)!!.mutate()
        val size = (sub.textSize * 1.05f).toInt()
        icon.setBounds(0, 0, size, size)
        // The score first, then the rest, so a long line never cuts it off.
        sub.text = android.text.SpannableStringBuilder(" ").apply {
            setSpan(android.text.style.ImageSpan(icon, if (Build.VERSION.SDK_INT >= 29) android.text.style.DynamicDrawableSpan.ALIGN_CENTER
                else android.text.style.DynamicDrawableSpan.ALIGN_BASELINE), 0, 1, 0)
            append(" ${score.percent}%")
            if (p.sub.isNotEmpty()) append("$DETAIL_SEP${p.sub}")
        }
    }

    /**
     * Text that comes into sight fades up to its [rest] alpha, as Google TV's does; text that goes, goes at once, so its
     * row closes up in the same frame instead of after a fade.
     */
    private fun show(v: View, visibility: Int, rest: Float) {
        val appears = visibility == View.VISIBLE && v.visibility != View.VISIBLE
        v.visibility = visibility
        if (!appears || !ValueAnimator.areAnimatorsEnabled()) return
        v.alpha = 0f
        v.animate().alpha(rest).setStartDelay(0).setDuration(TEXT_FADE_MS).setInterpolator(DECELERATE).start()
    }

    /**
     * Per channel, only the row with focus shows its cards' titles and details, as on Google TV: the others are
     * posters only, so the rows sit closer together. Every other Rows choice keeps the text.
     */
    private fun labelRows() {
        val per = cardsMode() == ShowRows.PER_CHANNEL
        val rows = listOf(shows) + stackRows
        val inRows = per && rows.any { it.row.hasFocus() }
        for (r in rows) {
            r.showText(!per || r.row.hasFocus())
            // The rows without focus dim while one has it, as Google TV's do; with focus above them, all are bright.
            r.dim(inRows && !r.row.hasFocus())
        }
    }

    /**
     * Rows that change height in [groups] (a row's text coming and going) move the rows under them along an ease
     * instead of a jump, as Google TV's rows do. LayoutTransition moves the views that are already drawn, so no layout
     * runs on each frame. Only the stack and the page: inside a row, a scroller animating its own height clips the text
     * that just appeared in it.
     */
    private fun easeHeights(vararg groups: ViewGroup) {
        for (g in groups) g.layoutTransition = LayoutTransition().apply {
            for (t in intArrayOf(LayoutTransition.APPEARING, LayoutTransition.DISAPPEARING, LayoutTransition.CHANGE_APPEARING, LayoutTransition.CHANGE_DISAPPEARING)) disableTransitionType(t)
            enableTransitionType(LayoutTransition.CHANGING)
            setDuration(LayoutTransition.CHANGING, ROW_EASE_MS)
            setInterpolator(LayoutTransition.CHANGING, STANDARD)
        }
    }

    /** The Per channel rows when they show: empty with any other Rows choice, or while the shows row is hidden. */
    private fun stacked() = if (stack.visibility == View.VISIBLE) stackRows else emptyList()

    /**
     * Per channel: a row for each source after the first, under the shows row, reached by scrolling the page down (see
     * HomeScroll). Built again whole when anything in them changes; focus in one stays on the same show in the same row.
     */
    private fun showStack(below: List<Pair<CardSource, List<Prog>>>) {
        val focus = currentFocus
        val focusedRow = stackRows.indexOfFirst { it.row.hasFocus() }
        val focusedAt = stackRows.getOrNull(focusedRow)?.row?.indexOfChild(focus?.parent as? View) ?: -1
        val focusedKey = (focus?.getTag(R.id.watchRow) as? Prog)?.let { cardKey(it) }
        stack.removeAllViews()
        stackRows = below.map { (source, list) -> stackRow(source, list) }
        placeRow(animate = false) // shows or hides the stack with the shows row
        if (stackRows.isEmpty()) home.toTop()
        // Each row builds what is on screen now and the rest of its first eight a frame later, as the shows row does.
        for (r in stackRows) r.fill(3)
        val rows = stackRows
        ui.post { if (stackRows === rows) rows.forEach { it.fill(CARDS_AHEAD - 1) } }
        if (focusedRow >= 0) {
            val r = stackRows.getOrNull(focusedRow) ?: stackRows.lastOrNull()
            val at = r?.list?.indexOfFirst { cardKey(it) == focusedKey }?.takeIf { it >= 0 } ?: focusedAt.coerceIn(0, maxOf(0, (r?.list?.size ?: 1) - 1))
            r?.fill(at)
            (r?.card(at) ?: shows.landing() ?: appRow.getChildAt(0))?.requestFocus()
        }
        labelRows()
        stack.post { fitInk() }
    }

    /** One Per channel row: the shows row's own layout (shows_row.xml) again, with its ids cleared so they stay unique. */
    private fun stackRow(source: CardSource, list: List<Prog>): CardRow {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        layoutInflater.inflate(R.layout.shows_row, box, true)
        val title = box.getChildAt(0) as TextView
        val scroll = box.getChildAt(1) as ViewGroup
        val row = scroll.getChildAt(0) as LinearLayout
        for (v in listOf(title, scroll, row)) v.id = View.NO_ID
        title.text = rowLabel(source)
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        (title.layoutParams as LinearLayout.LayoutParams).topMargin = dp(STACK_GAP)
        title.visibility = View.VISIBLE
        scroll.visibility = View.VISIBLE
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> glass.kick(150) }
        title.alpha = TITLE_REST
        stack.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return CardRow(row, list, source, title)
    }

    /** "always", "down" (hidden until Down reaches it) or "never". */
    private fun rowShow() = prefs.getString("row_show", "always")!!.takeIf { it in ROW_SHOW } ?: "always"

    /** While the bottom row is hidden, the app row drops into its space (true) or stays where it is. */
    private fun rowDrops() = prefs.getBoolean("row_drop", false)

    /** "Icons" in the shows row: source marks in colour (true) or monochrome, apart from the app row's icon style. */
    internal fun cwColour() = prefs.getBoolean("cw_colour", false)

    /** App Mark on the show cards: 0 off, 1 monochrome, 2 colour. */
    private fun markChoice() = if (prefs.getBoolean("cw_marks_off", false)) 0 else if (cwColour()) 2 else 1

    /**
     * Puts the bottom row and the app row where "Show row" wants them. Both rows are built once and only
     * slide (translationY on a layer), so the move costs no layout or redraw, even on a slow TV.
     */
    private fun placeRow(animate: Boolean) {
        val show = rowShow()
        val has = shows.list.isNotEmpty()
        val keepSpace = show != "always" && !rowDrops() // "Stays put": the apps keep their place, even with no shows
        // With no shows, an invisible stand-in card holds the row's height, so the apps don't fall to the bottom.
        if (!has && keepSpace && watchRow.childCount == 0) watchRow.addView(watchCard(Prog(" ", " ", 0, null, null, null), false))
        else if (!has && !keepSpace && watchRow.childCount > 0) watchRow.removeAllViews()
        val vis = when {
            !has -> if (keepSpace) View.INVISIBLE else View.GONE
            show == "never" -> if (rowDrops()) View.GONE else View.INVISIBLE // invisible keeps its space
            else -> View.VISIBLE
        }
        if (watchScroll.visibility != vis) { watchTitle.visibility = vis; watchScroll.visibility = vis }
        stack.visibility = if (vis == View.VISIBLE && stackRows.isNotEmpty()) View.VISIBLE else View.GONE
        val hidden = show == "down" && has && !rowOut
        // From where the app row sits above the bottom row to where it would sit without it.
        val drop = (watchScroll.bottom - appScroll.bottom).toFloat().coerceAtLeast(0f)
        val appY = if (hidden && rowDrops()) drop else 0f
        val rowY = if (!hidden) 0f else if (rowDrops()) drop else dp(24).toFloat()
        fun move(v: View, y: Float, a: Float) {
            if (v.translationY == y && v.alpha == a) return // a layer for a view that doesn't move only costs frames
            if (animate) v.animate().translationY(y).alpha(a).setDuration(250).setInterpolator(DECELERATE).start()
            else { v.animate().cancel(); v.translationY = y; v.alpha = a }
        }
        move(appsTitle, appY, appsTitle.alpha)
        move(appScroll, appY, 1f)
        move(watchTitle, rowY, if (hidden) 0f else if (watchTitle.isFocused) 1f else titleAlpha)
        move(watchScroll, rowY, if (hidden) 0f else 1f)
        // The rows are layers: they move and fade without a layout, so the frost has to be told to follow them.
        glass.kick(if (animate) 320 else 0)
    }

    /**
     * A show card, as Google TV draws one: a 16:9 poster with its progress over the artwork's bottom edge, then the title
     * and details underneath. Four fit across, [CARD_GAP] apart and a little narrower than the row, so the next one peeks
     * in at the edge.
     * The poster sits in a focusable frame [RING_PAD] larger on every side (negative margins keep its place in the row):
     * the focus ring is drawn on that frame, outside the poster with a gap, and grows with it. See [CardParts].
     */
    private fun watchCard(p: Prog, gapBefore: Boolean, colour: Int = watchInk, marks: Boolean = true): View {
        val gap = dp(CARD_GAP)
        val w = ((resources.displayMetrics.widthPixels - dp(96) - gap * 3) / 4 * CARD_WIDTH).toInt()
        val pad = dp(RING_PAD)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            layoutParams = LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (gapBefore) marginStart = gap
            }
        }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val radius = dp(12)
        val poster = FrameLayout(this).apply {
            setBackgroundColor(if (dark) DARK_SURFACE else 0xFFDDE1E5.toInt())
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, radius.toFloat())
            }
            clipToOutline = true
            addView(img, MATCH_PARENT, MATCH_PARENT)
            // Progress over the picture's bottom edge, inset from its sides; white, as it sits on the art, not the wallpaper.
            addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progressDrawable = progressBarDrawable(Color.WHITE)
            }, FrameLayout.LayoutParams(MATCH_PARENT, dp(3), Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(8)) })
            // The app it's from, in the top right corner over the art, close to the edge.
            addView(ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                maxWidth = dp(MARK_H * 4) // a wordmark keeps its shape, at most four times as wide as tall
                visibility = View.GONE
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(MARK_H), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6), dp(6), 0) })
        }
        // Long titles scroll while their poster is focused instead of staying cut off.
        val title = TextView(this).apply {
            text = p.title
            textSize = 13f
            setPadding(0, dp(10), 0, 0)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END // MARQUEE while focused
            // A scrolling title fades out at the card's edges instead of being cut there.
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(16))
            marqueeRepeatLimit = -1
            ink(this, colour)
            // TextView widens its clip by the shadow, so a scrolling title would show past the card's sides.
            addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ -> v.clipBounds = Rect(0, -dp(4), r - l, b - t + dp(4)) }
        }
        val frame = FrameLayout(this).apply { setPadding(pad, pad, pad, pad); clipChildren = false }
        // The poster fills the card, so frost under it would never show and would only cost work on every frame.
        style(frame, radius + pad, card = false, lift = CARD_LIFT, frost = false, ring = true) { focused ->
            // The lift grows the card (and its ring) past the text: the text moves down with it, a little more, and widens
            // to the grown card's sides, so it lines up with them and a scrolling title fades at the card's own edges.
            // The width is a layout change (once per focus change); a slide from where the text was hides the jump.
            val drop = if (focused) frame.height * (CARD_LIFT - 1f) / 2f + dp(4) else 0f
            val side = (w * (CARD_LIFT - 1f) / 2f).toInt()
            for (i in 1 until col.childCount) {
                val t = col.getChildAt(i)
                val lp = t.layoutParams as LinearLayout.LayoutParams
                val grown = if (focused) side else 0
                if (lp.marginStart != -grown) {
                    t.translationX = (grown + lp.marginStart).toFloat() // where it was, then glides to where it goes
                    lp.width = w + grown * 2
                    lp.marginStart = -grown
                    lp.marginEnd = -grown
                    t.layoutParams = lp
                }
                t.animate().translationY(drop).translationX(0f).setDuration(160).setInterpolator(DECELERATE).start()
            }
            title.isSelected = focused
            title.ellipsize = if (focused) TextUtils.TruncateAt.MARQUEE else TextUtils.TruncateAt.END
            (listOf(shows) + stackRows).firstOrNull { it.row === col.parent }?.let { r ->
                r.label(col)
                if (!focused) return@let
                r.last = frame
                r.fill(r.row.indexOfChild(col) + CARDS_AHEAD)
            }
        }
        frame.addView(poster, MATCH_PARENT, MATCH_PARENT)
        frame.setOnClickListener { (frame.getTag(R.id.watchRow) as? Prog)?.let { open(it) } }
        // 16:9, the shape providers make their art in, as Google TV shows it: logos and badges stay whole.
        col.addView(frame, LinearLayout.LayoutParams(w + pad * 2, w * 9 / 16 + pad * 2).apply { setMargins(-pad, -pad, -pad, -pad) })
        col.addView(title)
        col.addView(TextView(this).apply {
            text = p.sub
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            ink(this, colour)
            alpha = 0.8f
            setPadding(0, dp(2), 0, 0)
            compoundDrawablePadding = dp(6)
        })
        bindCard(col, p, colour = colour, marks = marks)
        return col
    }

    /** The parts of a [watchCard] column, by place: the focusable frame, the poster, its picture and progress, the text. */
    private class CardParts(col: ViewGroup) {
        val frame = col.getChildAt(0) as ViewGroup
        val poster = frame.getChildAt(0) as ViewGroup
        val img = poster.getChildAt(0) as ImageView
        val bar = poster.getChildAt(1) as ProgressBar
        val mark = poster.getChildAt(2) as ImageView
        val title = col.getChildAt(1) as TextView
        val sub = col.getChildAt(2) as TextView
    }

    /**
     * Keep the card and focus in place. Text and posters crossfade together.
     */
    private fun bindCard(col: ViewGroup, p: Prog, fade: Boolean = false, delay: Long = 0, colour: Int = watchInk, marks: Boolean = true) {
        val parts = CardParts(col)
        val frame = parts.frame
        val img = parts.img
        val bar = parts.bar
        val title = parts.title
        val sub = parts.sub
        frame.setTag(R.id.watchRow, p) // holding OK hides it (see onHold)
        frame.contentDescription = p.title
        // Over the art, a plain mark is white, whatever the wallpaper's ink.
        val mark = if (marks && markChoice() > 0) sourceMark(p.pkg, Color.WHITE) else null
        parts.mark.setImageDrawable(mark?.first)
        parts.mark.visibility = if (mark != null) View.VISIBLE else View.GONE
        bar.setProgress(p.progress, fade && ValueAnimator.areAnimatorsEnabled())
        bar.visibility = if (p.progress > 0) View.VISIBLE else View.INVISIBLE
        val slide = fade && ValueAnimator.areAnimatorsEnabled()
        val dx = switchX * dp(SLIDE).toFloat()
        fun swap(v: View, rest: Float, after: Long, set: () -> Unit) = if (slide) slideSwap(v, rest, delay + after, dx, set) else set()
        swap(title, 1f, 0) { title.text = p.title }
        swap(sub, 0.8f, 20) {
            sub.text = p.sub
            sub.visibility = detailsVisibility(sub)
        }
        if (!slide || img.getTag(R.id.poster_loaded) == p.image) loadPoster(img, p.image)
        else swap(img, 1f, 0) {
            // Out of sight now: put the new poster in at once (no crossfade from the old one), or the empty card to fade into.
            val bmp = p.image?.let { posters.get(it) }
            if (bmp != null) { img.tag = p.image; img.setTag(R.id.poster_loaded, p.image); img.setImageDrawable(BitmapDrawable(resources, bmp)) }
            else { img.setImageDrawable(ColorDrawable(Color.TRANSPARENT)); img.setTag(R.id.poster_loaded, null); loadPoster(img, p.image) }
        }
    }

    /**
     * [v] moves out against the key's direction and fades, [set] changes its content while it is out of sight, then it comes in
     * from the other side to [rest] alpha. These are view properties, so the GPU moves what is drawn and nothing is drawn again
     * on each frame. The card frame clips the poster, so the card stays still and only its picture moves.
     */
    private fun slideSwap(v: View, rest: Float, delay: Long, dx: Float, set: () -> Unit) {
        v.animate().cancel()
        v.animate().translationX(-dx).alpha(0f).setStartDelay(delay).setDuration(SLIDE_OUT_MS)
            .setInterpolator(android.view.animation.AccelerateInterpolator()).withEndAction {
                set()
                v.translationX = dx
                v.animate().translationX(0f).alpha(rest).setStartDelay(0).setDuration(CARD_SLIDE_MS - SLIDE_OUT_MS)
                    .setInterpolator(CrossfadeLabel.EASE).withEndAction(null).start()
            }.start()
    }

    /**
     * Another source of the same row: the cards that are there change their content in place (title, poster, progress), the
     * ones the new source has more of fade in and the ones it has fewer of fade out. Nothing slides and the row keeps its place.
     */
    private fun swapCards() {
        for (i in watchRow.childCount - 1 downTo 0) if (watchRow.getChildAt(i).tag == FADING) watchRow.removeViewAt(i)
        val kept = minOf(watchRow.childCount, shows.list.size)
        // A new source starts at its first show, at the start of the row.
        if (watchRow.hasFocus()) (watchRow.getChildAt(0) as ViewGroup).getChildAt(0).requestFocus()
        (watchScroll as? android.widget.HorizontalScrollView)?.smoothScrollTo(0, 0)
        // Only the cards on screen move, left to right; the ones past them change at once.
        for (i in 0 until kept) bindCard(watchRow.getChildAt(i) as ViewGroup, shows.list[i], fade = i < 4, delay = i * STAGGER_MS)
        for (i in watchRow.childCount - 1 downTo kept) {
            val col = watchRow.getChildAt(i)
            if (col.hasFocus()) (watchRow.getChildAt(kept - 1) as ViewGroup).getChildAt(0).requestFocus()
            col.tag = FADING
            col.animate().alpha(0f).setDuration(SWAP_OUT_MS).withEndAction { watchRow.removeView(col) }.start()
        }
        val before = watchRow.childCount
        shows.fill(3)
        for (i in before until watchRow.childCount) watchRow.getChildAt(i).apply { alpha = 0f; animate().alpha(1f).setStartDelay(i * STAGGER_MS).setDuration(CARD_SLIDE_MS).start() }
        placeRow(animate = false)
        watchRow.post { fitInk() }
        val key = watchKey
        ui.post { if (watchKey == key) shows.fill(CARDS_AHEAD - 1) }
    }

    /** [ink] fills it; the track is a faint version on the same side, light behind white and dark behind near-black. */
    private fun progressBarDrawable(ink: Int = fg): Drawable {
        fun bar(color: Int) = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(color) }
        return LayerDrawable(arrayOf(
            bar(if (Color.luminance(ink) > 0.5f) 0x40FFFFFF else 0x26000000),
            ClipDrawable(bar(ink), Gravity.START, ClipDrawable.HORIZONTAL),
        )).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
    }

    private fun open(p: Prog) {
        if (p.group == SKELETON) return // a stand-in while the rows load
        if (p.intent == null) p.jf?.let { id -> // a Jellyfin app's own card keeps its own link
            if (!openJellyfin(id, currentFocus)) toast(getString(R.string.jf_no_player))
            return
        }
        if (p.intent == null && p.pkg == null) return // Seerr's cards: their own page comes later
        prefs.edit().putLong("t_${p.pkg}", System.currentTimeMillis()).apply()
        val from = currentFocus?.takeIf { it.getTag(R.id.watchRow) is Prog }
        try {
            startApp(ytRedirect(Intent.parseUri(p.intent, Intent.URI_INTENT_SCHEME)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), from)
        } catch (e: Exception) {
            val pkg = if (p.pkg == YOUTUBE) ytOpener() else p.pkg
            pkg?.let { packageManager.getLeanbackLaunchIntentForPackage(it) }?.let { startApp(it, from) }
        }
    }

    /**
     * "Open YouTube with": apps that take YouTube's own links (a YouTube client such as UTV or SmartTube), YouTube first.
     * Only the ones Android says open a youtube.com watch link, so a card's link is sure to land.
     */
    private fun ytOpeners(): List<String> {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=0"))
        // A TV app only: system stubs claim these links too ("Activity stub"), with nothing to open.
        val others = packageManager.queryIntentActivities(link, 0).map { it.activityInfo.packageName }
            .filter { it != YOUTUBE && packageManager.getLeanbackLaunchIntentForPackage(it) != null }
        return (listOf(YOUTUBE) + others).distinct()
    }

    /** The app YouTube cards open in: the one picked, while it is still installed, else YouTube. */
    private fun ytOpener() = prefs.getString("yt_opener", null)?.takeIf { it in ytOpeners() } ?: YOUTUBE

    /**
     * A YouTube card's link, sent to [ytOpener] instead: the same link, action and extras, only the app changes. A YouTube
     * card opens youtube.com links in YouTube's ShellActivity, which UTV has too; Android finds the activity in the app.
     */
    private fun ytRedirect(i: Intent): Intent {
        val to = ytOpener().takeIf { it != YOUTUBE } ?: return i
        if (i.`package` == YOUTUBE || i.component?.packageName == YOUTUBE) {
            i.component = null
            i.`package` = to
        }
        return i
    }

    private fun loadPoster(v: ImageView, uri: String?) {
        v.tag = uri // a load still on its way for the show this card had finds another uri here and drops its picture
        if (uri == null) {
            v.setImageDrawable(null)
            v.setTag(R.id.poster_loaded, null)
            return
        }
        if (v.getTag(R.id.poster_loaded) == uri) return
        posters.get(uri)?.let { showPoster(v, uri, it); return }
        if (!loading.add(uri)) return // already on its way: posterArrived fills this card when it lands
        posterIo.execute {
            val bmp = try {
                decode(uri)
            } catch (e: Exception) {
                android.util.Log.w("TvHome", "poster failed: $uri ($e)") // retried by retryPosters()
                null
            } finally {
                loading.remove(uri)
            } ?: return@execute
            posters.put(uri, bmp)
            ui.post { posterArrived(uri) }
        }
    }

    /** A poster is in the cache: each card that wants it shows it, whichever load fetched it. */
    private fun posterArrived(uri: String) {
        if (isDestroyed) return
        val bmp = posters.get(uri) ?: return
        for (img in cardPosters()) if (img.tag == uri) showPoster(img, uri, bmp)
    }

    private fun showPoster(v: ImageView, uri: String, bmp: Bitmap) {
        if (v.getTag(R.id.poster_loaded) == uri) return
        v.setTag(R.id.poster_loaded, uri)
        val next = BitmapDrawable(resources, bmp)
        // A card's first picture fades in over its plain ground (the skeleton look), not in one frame.
        val old = v.drawable.let { if (it is TransitionDrawable) it.getDrawable(1) else it } ?: ColorDrawable(Color.TRANSPARENT)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            v.setImageDrawable(next)
            return
        }
        val fade = TransitionDrawable(arrayOf(old, next)).apply { isCrossFadeEnabled = true }
        v.setImageDrawable(fade)
        // TransitionDrawable does not apply the system duration scale; match the text's ValueAnimator.
        val duration = (POSTER_FADE_MS * Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)).toLong()
        fade.startTransition(duration.toInt())
        ui.postDelayed({ if (!isDestroyed && v.drawable === fade) v.setImageDrawable(next) }, duration)
    }

    /** Cards whose poster never arrived (offline, server timeout) try again; loaded ones are left alone. */
    private fun retryPosters() {
        for (img in cardPosters()) if (img.tag != img.getTag(R.id.poster_loaded)) loadPoster(img, img.tag as? String)
    }

    /** Every card's poster: the shows row's and the Per channel rows'. */
    private fun cardPosters() = (listOf(shows) + stackRows).flatMap { it.posters() }

    /** Downsample to card size in RGB_565 so a dozen posters stay around 1-2 MB. */
    /** At least [wide] px across (halved while it stays that wide); [config] RGB_565 for small cards, ARGB for large art. */
    internal fun decode(uri: String, wide: Int = dp(220), config: Bitmap.Config = Bitmap.Config.RGB_565): Bitmap? {
        val bytes = images.bytes(uri) { openStream(uri).use { it.readBytes() } } // from the disk once fetched (see ImageCache)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= wide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = config
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun openStream(uri: String): InputStream =
        if (uri.startsWith("http")) {
            (URL(uri).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
            }.inputStream
        } else {
            contentResolver.openInputStream(Uri.parse(uri)) ?: throw IOException("no stream for $uri")
        }

    // ---------- shared view bits ----------

    /**
     * tvOS-style focus, no outline: the focused card lifts (scale + shadow). Light mode adds a soft
     * top sheen; dark mode brightens the glass gradient instead (a white sheen would haze it grey).
     * Only transform/alpha/colour change, so it stays on the GPU and costs no re-layout.
     * [ring]: Google TV's focus for show cards: a soft outline and a slight growth, no rise or shadow.
     */
    internal fun style(v: View, radius: Int, card: Boolean, lift: Float = 1.08f, frost: Boolean = true, rise: Boolean = true, sheen: Boolean = true,
                       ring: Boolean = false, onFocus: ((Boolean) -> Unit)? = null) {
        fun gradient(colors: IntArray) = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors).apply {
            cornerRadius = radius.toFloat()
            setDither(true)
        }
        val sheenColors = intArrayOf(0x40FFFFFF, 0x00FFFFFF)
        val sheenLayer = Baked("sheen $radius", gradient(sheenColors)).apply { alpha = 0 }
        val rest = if (card) Baked("card $radius ${cardRest.contentToString()}", gradient(cardRest)) else null
        val lit = if (card) Baked("card $radius ${cardLit.contentToString()}", gradient(cardLit)) else null
        val frosted = frost && card && glassActive()
        if (frosted) glass.add(v, radius.toFloat(), sheen)
        v.background = if (dark && card) rimCard(radius, false, frosted = frosted) else rest ?: GradientDrawable().apply { cornerRadius = radius.toFloat() }
        val ringLayer = if (ring) focusRing(radius).apply { alpha = 0 } else null
        if (ringLayer != null) v.foreground = ringLayer
        else if (!dark && sheen) v.foreground = sheenLayer
        v.clipToOutline = true
        v.elevation = if (card) dp(2).toFloat() else 0f
        v.isFocusable = true
        v.isClickable = true
        v.setOnLongClickListener { if (!holdFired) fireHold(v); true }
        v.setOnFocusChangeListener { _, focused ->
            sheenLayer.alpha = if (focused) 255 else 0
            // The ring fades with the growth, over the same time.
            ringLayer?.let { ring ->
                ValueAnimator.ofInt(ring.alpha, if (focused) 255 else 0).apply {
                    duration = 160
                    interpolator = DECELERATE
                    addUpdateListener { ring.alpha = it.animatedValue as Int }
                }.start()
            }
            if (card && dark) v.background = rimCard(radius, focused, frosted = frosted)
            else if (card) v.background = if (focused) lit else rest
            if (frosted) glass.kick(260) // the lift moves the tile: its blur follows
            // The selected tile rises out of the row's line. Its growth stops short of the gap, so at the
            // largest size it still doesn't cover its neighbours. With a ring (Google TV's look) it only grows: the
            // ring marks it, with no rise and no shadow.
            // A show card's ring has its own room: CARD_GAP is wide enough for the ring at [lift] (see watchCard).
            val grow = if (!focused || v.width == 0) 1f else if (ringLayer != null) lift else minOf(lift, 1 + dp(GRID_GAP) * 1.2f / v.width)
            v.animate()
                .scaleX(grow).scaleY(grow)
                .translationY(if (focused && rise && ringLayer == null) -maxOf(v.height * 0.06f, dp(4).toFloat()) else 0f)
                .translationZ(if (focused && ringLayer == null) dp(14).toFloat() else 0f)
                .setDuration(160).setInterpolator(DECELERATE).start()
            onFocus?.invoke(focused)
        }
    }

    /**
     * Google TV's focus outline at the tile's edge: soft, in a light tint of the wallpaper's own colour (glass_hue) rather
     * than plain white, so it belongs to the picture. A show card's frame keeps a gap between it and the poster.
     */
    private fun focusRing(radius: Int): Drawable = GradientDrawable().apply {
        cornerRadius = radius.toFloat()
        val hue = prefs.getInt("glass_hue", GLASS_GREY)
        fun pale(c: Int) = c + (255 - c) / 2 // half way to white: a light tint of the picture, not white
        setStroke(dp(3), Color.argb(200, pale(Color.red(hue)), pale(Color.green(hue)), pale(Color.blue(hue))))
    }

    /**
     * A dark-mode card on true black: near-black glass with a hairline rim, brighter along the top edge as if
     * lit from above. [lit] is the focused look: brighter glass and rim. [solid]: no see-through, for menus and
     * dialogs, which sit over other things and have to stay readable (light mode's are solid too).
     */
    private fun rimCard(radius: Int, lit: Boolean, solid: Boolean = false, frosted: Boolean = false): Drawable {
        val style = if (frosted) glassLook().active ?: GlassStyle.FROSTED else null
        val glass = (if (lit) DARK_CARD_LIT else DARK_CARD).let { c ->
            if (solid) IntArray(c.size) { c[it] or 0xFF000000.toInt() }
            else if (style != null) IntArray(c.size) { glassLook().tile(lit) }
            else c
        }
        val body = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, glass).apply {
            cornerRadius = radius.toFloat()
            if (style == null) setStroke(1, if (lit) RIM_SIDE_LIT else RIM_SIDE) // 1px, not 1dp: a hairline stays crisp
            setDither(true) // near black the gradient has ~8 steps; dithered, they don't show as bands
        }
        // Glass has no outline (its sheen and shadow give its shape, see GlassLayer); a solid card keeps its rim.
        if (style != null) return Baked("rim $radius $lit $solid $frosted", body)
        return Baked("rim $radius $lit $solid $frosted", LayerDrawable(arrayOf(body, ColorDrawable(if (lit) RIM_TOP_LIT else RIM_TOP))).apply {
            setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL)
            setLayerHeight(1, 1)
            setLayerInsetLeft(1, radius)
            setLayerInsetRight(1, radius)
        })
    }

    /**
     * Draws [src] once into a bitmap, then only copies that bitmap. Drawn in software, so the dithering is real
     * and free afterwards; dithered on the GPU it costs every pixel on every frame, which tripled app-row jank on
     * the TV. Same look and size share one bitmap, so a row of tiles costs one.
     */
    private inner class Baked(private val key: String, private val src: Drawable) : Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var bmp: Bitmap? = null
        private var resizedAt = 0L
        override fun onBoundsChange(b: Rect) {
            src.setBounds(0, 0, b.width(), b.height())
            bmp = if (b.isEmpty) null else baked["$key ${b.width()}x${b.height()}"]
            resizedAt = SystemClock.uptimeMillis()
        }
        override fun draw(c: Canvas) {
            val b = bounds
            if (bmp == null && !b.isEmpty && SystemClock.uptimeMillis() - resizedAt > SETTLE_MS) {
                bmp = baked.getOrPut("$key ${b.width()}x${b.height()}") {
                    Bitmap.createBitmap(b.width(), b.height(), Bitmap.Config.ARGB_8888).also { src.draw(Canvas(it)) }
                }
            }
            val m = bmp
            if (m != null) return c.drawBitmap(m, b.left.toFloat(), b.top.toFloat(), paint)
            // Still changing size (Cue opening): a new bitmap and texture upload per frame made every frame of the
            // shape change ~7 ms too long on the TV. Draw it live until the size holds, then bake that size.
            // This instance's alpha and tint go on src only for this draw: the baked bitmap is shared, so it must
            // hold the plain pixels (a sheen at alpha 0 would otherwise bake as a clear bitmap for every tile).
            src.alpha = paint.alpha
            src.colorFilter = paint.colorFilter
            c.save(); c.translate(b.left.toFloat(), b.top.toFloat()); src.draw(c); c.restore()
            src.alpha = 255
            src.colorFilter = null
            invalidateSelf()
        }
        override fun getOutline(o: Outline) { src.getOutline(o); o.offset(bounds.left, bounds.top) }
        override fun setAlpha(a: Int) { if (paint.alpha != a) { paint.alpha = a; invalidateSelf() } }
        override fun getAlpha() = paint.alpha
        override fun setColorFilter(f: ColorFilter?) { paint.colorFilter = f }
        // A tinted tile (Banner style, an app with no banner) is one solid colour in the card's shape.
        override fun setTintList(t: ColorStateList?) { paint.colorFilter = t?.let { PorterDuffColorFilter(it.defaultColor, PorterDuff.Mode.SRC_IN) }; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    // ponytail: never evicted; only settled sizes are baked (see Baked.draw), so it holds a few per tile shape
    private val baked = HashMap<String, Bitmap>()
    private val SETTLE_MS = 300L // a size that holds this long is baked

    /** Supporting text: the secondary grey in dark mode, [lightAlpha] of the main colour in light mode. */
    private fun TextView.secondary(lightAlpha: Float) = if (dark) setTextColor(text2()) else alpha = lightAlpha

    /** A name that stays inside its box: it scrolls slowly while its tile is selected if it is too wide (see FittingLabel). */
    private fun fittingLabel(text: String, size: Float) = FittingLabel(this).apply {
        this.text = text
        textSize = size
        setTextColor(fg)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    internal fun label(text: String, size: Float) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(fg)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    internal companion object {
        val CUE_IDLE_NAMES = listOf(R.string.isl_idle_1, R.string.isl_idle_5, R.string.never)
        val CUE_PRIVACY = listOf("full", "app", "hidden")
        val CUE_PRIVACY_NAMES = listOf(R.string.isl_privacy_full, R.string.isl_privacy_app, R.string.isl_privacy_hidden)
        val CUE_WX_ROWS = setOf(R.string.isl_wx_rain_row)
        var fakeDevice: String? = null // debug builds: see fakeSetup()
        var fakeSdk = 0
        const val TV_LISTINGS = "android.permission.READ_TV_LISTINGS"
        const val WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS"
        const val ROLE_REQUEST = 2
        val ROW_ALIGN = linkedMapOf( // setting -> its name, and the row's gravity in the scroller
            "left" to (R.string.align_left to Gravity.START),
            "centre" to (R.string.align_centre to Gravity.CENTER_HORIZONTAL),
            "right" to (R.string.align_right to Gravity.END),
        )
        const val SCRIM_ALPHA = 0x99 // the settings panel's dim over the home screen
        const val AREA_ALL = 0
        const val AREA_CLOCK = 1
        const val AREA_APPS = 2
        const val AREA_SHOWS = 3
        /** The part of the home screen each section changes, lit by the spotlight; other sections dim it all. */
        val SECTION_AREAS = mapOf(
            R.string.section_style to AREA_ALL, R.string.section_clock_weather to AREA_CLOCK,
            R.string.section_app_row to AREA_APPS, R.string.bottom_row to AREA_SHOWS,
        )
        /** Key of the Wallpaper row (first in Appearance); the keys that open the wallpaper page. */
        const val WALLPAPER_CARD = -2
        /** The shuffles: what they show now is shownWallpaper(). */
        const val SHUFFLE_PHOTOS = "shuffle:photos"
        const val SHUFFLE_SCENES = "shuffle:scenes"
        val WALLPAPER_KEYS = setOf(R.string.wallpaper, R.string.folder_photo_changes)
        /** Rows whose choices are drawn as pictures (see OptionArt). */
        val ROW_ART = mapOf(R.string.row_size to "size", R.string.row_position to "position")
        /** Menus whose choices each explain themselves in the help line (Theme's come from themeHelp()). */
        val MENU_HELP = mapOf(R.string.isl_privacy to listOf(R.string.isl_privacy_full_help, R.string.isl_privacy_app_help, R.string.isl_privacy_hidden_help))
        // Settings icons are Solar (480 Design, CC BY 4.0): Linear at rest, Bold (the _fill twin) on the focused row.
        val ROW_ICONS = mapOf(
            WALLPAPER_CARD to R.drawable.so_gallery_wide,
            R.string.isl_alerts_page to R.drawable.so_bell, R.string.isl_music_page to R.drawable.so_music_note, R.string.isl_sports_page to R.drawable.so_cup_star,
            R.string.perm_accessibility to R.drawable.so_accessibility, R.string.perm_secure to R.drawable.so_shield_keyhole,
            R.string.perm_listings to R.drawable.so_tv, R.string.backup to R.drawable.so_folder, R.string.updates to R.drawable.so_refresh_circle,
            R.string.experiments to R.drawable.so_test_tube, R.string.preview_home_setup to R.drawable.so_code,
            R.string.theme to R.drawable.so_contrast, R.string.glass to R.drawable.so_radial_blur, R.string.app_animations to R.drawable.so_maximize_square_minimalistic,
            R.string.shade_button to R.drawable.so_tuning_2, R.string.cue_place to R.drawable.so_align_right,
            R.string.apps_in_row to R.drawable.so_checklist, R.string.live_inputs to R.drawable.so_plug_circle, R.string.sort_apps to R.drawable.so_sort_vertical,
            R.string.icon_style to R.drawable.so_widget_2, R.string.icon_pack to R.drawable.so_layers, R.string.row_size to R.drawable.so_scaling, R.string.app_names to R.drawable.so_tag,
            R.string.row_position to R.drawable.so_align_left,
            R.string.show_row to R.drawable.so_eye, R.string.apps_when_hidden to R.drawable.so_align_bottom,
            R.string.show_icons to R.drawable.so_tag, R.string.shows_from to R.drawable.so_tv, R.string.yt_opener to R.drawable.so_play_circle,
            R.string.restore_hidden to R.drawable.so_filter_close, R.string.seerr to R.drawable.so_tomato, R.string.jellyfin to R.drawable.so_server_minimalistic,
            R.string.jf_player to R.drawable.so_play_circle, R.string.jf_next_up to R.drawable.so_skip_next, R.string.jf_latest to R.drawable.so_clock_circle,
            R.string.refresh_home to R.drawable.so_restart, R.string.rt_score to R.drawable.so_tomato, R.string.cards_rows to R.drawable.so_library, R.string.seerr_row to R.drawable.so_eye,
            R.string.clock_style to R.drawable.so_text_circle, R.string.clock_size to R.drawable.so_paragraph_spacing,
            R.string.date_format to R.drawable.so_calendar, R.string.time_format to R.drawable.so_clock_circle,
            R.string.weather to R.drawable.so_cloud_sun, R.string.weather_units to R.drawable.so_thermometer, R.string.weather_location to R.drawable.so_map_point,
            R.string.screensaver to R.drawable.so_moon_sleep, R.string.test_screensaver to R.drawable.so_play_circle, R.string.screensaver_timing to R.drawable.so_stopwatch,
            R.string.home_button to R.drawable.so_home_2, R.string.default_launcher to R.drawable.so_home_smile, R.string.settings_key to R.drawable.so_remote_controller,
            R.string.stock_home to R.drawable.so_square_arrow_right_up,
            R.string.recent_previews to R.drawable.so_posts_carousel_horizontal,
            R.string.section_keys to R.drawable.so_keyboard, R.string.setup_home to R.drawable.so_restart,
            R.string.isl_on to R.drawable.so_widget_4, R.string.isl_access to R.drawable.so_bell, R.string.isl_overlay_access to R.drawable.so_layers_minimalistic,
            R.string.isl_overlay to R.drawable.so_layers_minimalistic, R.string.isl_alert_time to R.drawable.so_stopwatch, R.string.isl_timers to R.drawable.so_alarm,
            R.string.isl_music to R.drawable.so_music_note, R.string.isl_idle to R.drawable.so_pause_circle, R.string.isl_alerts to R.drawable.so_bell,
            R.string.isl_privacy to R.drawable.so_eye_closed, R.string.isl_alert_apps to R.drawable.so_checklist, R.string.isl_sports to R.drawable.so_cup_star,
            R.string.isl_games to R.drawable.so_basketball, R.string.isl_wx_rain_row to R.drawable.so_cloud_rain,
        )
        val SECTION_ICONS = mapOf(
            R.string.section_permissions to R.drawable.so_shield_check, R.string.section_advanced to R.drawable.so_tuning_2,
            R.string.section_style to R.drawable.so_palette, R.string.section_clock_weather to R.drawable.so_cloud_sun,
            R.string.section_app_row to R.drawable.so_posts_carousel_horizontal, R.string.bottom_row to R.drawable.so_clapperboard_play,
            R.string.section_screensaver to R.drawable.so_moon_sleep, R.string.section_remote_home to R.drawable.so_remote_controller,
            R.string.isl_section to R.drawable.so_widget_4, R.string.ha_section to R.drawable.so_smart_home,
        )
        /** The help line shown at the bottom of Plume settings while a row is selected. */
        val ROW_HELP = mapOf(
            WALLPAPER_CARD to R.string.help_wallpaper,
            R.string.section_permissions to R.string.help_permissions, R.string.section_advanced to R.string.help_advanced,
            R.string.perm_accessibility to R.string.help_perm_accessibility, R.string.perm_secure to R.string.help_perm_secure,
            R.string.perm_listings to R.string.help_perm_listings, R.string.experiments to R.string.help_experiments,
            R.string.backup to R.string.help_backup, R.string.updates to R.string.help_updates,
            R.string.isl_alerts_page to R.string.help_isl_alerts, R.string.isl_music_page to R.string.help_isl_music, R.string.isl_sports_page to R.string.help_isl_sports,
            R.string.section_style to R.string.help_style, R.string.section_clock_weather to R.string.help_clock_weather,
            R.string.theme to R.string.help_theme, R.string.glass to R.string.help_glass, R.string.app_animations to R.string.help_app_animations,
            R.string.shade_button to R.string.help_shade_button, R.string.cue_place to R.string.help_cue_place,
            R.string.app_names to R.string.help_app_names, R.string.row_position to R.string.help_row_position, R.string.show_row to R.string.help_show_row,
            R.string.clock_style to R.string.help_clock_style, R.string.clock_size to R.string.help_clock_size, R.string.weather to R.string.help_weather, R.string.weather_units to R.string.help_units, R.string.screensaver to R.string.help_screensaver_pick,
            R.string.test_screensaver to R.string.help_preview, R.string.folder_photo_changes to R.string.help_photo_every,
            R.string.section_app_row to R.string.help_apps_row, R.string.bottom_row to R.string.help_shows_row,
            R.string.section_screensaver to R.string.help_screensaver, R.string.section_remote_home to R.string.help_remote_home,
            R.string.weather_location to R.string.help_location,
            R.string.apps_in_row to R.string.help_choose_apps, R.string.live_inputs to R.string.help_live_inputs,
            R.string.sort_apps to R.string.help_order, R.string.icon_style to R.string.help_icon_style, R.string.icon_pack to R.string.help_icon_pack, R.string.row_size to R.string.help_row_size,
            R.string.apps_when_hidden to R.string.help_apps_when_hidden,
            R.string.show_icons to R.string.help_show_icons,
            R.string.shows_from to R.string.help_shows_from, R.string.yt_opener to R.string.help_yt_opener, R.string.cards_rows to R.string.help_cards_rows,
R.string.restore_hidden to R.string.help_hidden_shows, R.string.screensaver_timing to R.string.help_screensaver_delay,
            R.string.home_button to R.string.help_home_button,
            R.string.recent_previews to R.string.help_recent_previews,
            R.string.default_launcher to R.string.help_default_launcher, R.string.seerr to R.string.help_seerr, R.string.jellyfin to R.string.help_jellyfin, R.string.jf_player to R.string.help_jf_player,
            R.string.jf_next_up to R.string.help_jf_next_up, R.string.jf_latest to R.string.help_jf_latest, R.string.refresh_home to R.string.help_refresh_home, R.string.rt_score to R.string.help_rt_score, R.string.seerr_row to R.string.help_seerr_row, R.string.settings_key to R.string.help_settings_key, R.string.stock_home to R.string.help_stock_home,
            R.string.setup_home to R.string.help_run_setup, R.string.section_keys to R.string.help_remote_keys,
            R.string.ha_section to R.string.help_ha_section, R.string.ha_server to R.string.help_ha_server, R.string.ha_devices to R.string.help_ha_devices,
            R.string.isl_section to R.string.help_isl_section, R.string.isl_on to R.string.help_isl_on, R.string.isl_access to R.string.help_isl_access, R.string.isl_overlay_access to R.string.help_isl_overlay_access, R.string.isl_overlay to R.string.help_isl_overlay, R.string.isl_alert_time to R.string.help_isl_alert_time,
            R.string.isl_music to R.string.help_isl_music, R.string.isl_idle to R.string.help_isl_idle, R.string.isl_timers to R.string.help_isl_timers,
            R.string.isl_alerts to R.string.help_isl_alerts, R.string.isl_privacy to R.string.help_isl_privacy, R.string.isl_alert_apps to R.string.help_isl_alert_apps,
            R.string.isl_sports to R.string.help_isl_sports, R.string.isl_games to R.string.help_isl_games,
            R.string.isl_wx_rain_row to R.string.help_isl_wx_rain,
        )
        val ROW_SHOW = linkedMapOf("always" to R.string.always, "down" to R.string.on_down, "never" to R.string.never) // "Show row"
        val CLOCK_SIZES = linkedMapOf(38 to R.string.clock_small, 48 to R.string.clock_medium, 60 to R.string.clock_large) // sp
        val CLOCK_STYLES = linkedMapOf("light" to R.string.clock_light, "bold" to R.string.clock_bold, "serif" to R.string.clock_serif)
        val CARDS_ROWS = linkedMapOf(ShowRows.PER_CHANNEL to R.string.cards_each, ShowRows.BY_TITLE to R.string.cards_title, ShowRows.MIXED to R.string.cards_mixed) // "Grouping"
        const val BADGE = 0xFFFF453A.toInt()
        // Dark mode tokens, for AMOLED: true black, and near-black cards that read as cards because their edge
        // catches light (brightest along the top), the way light-mode cards use a soft shadow.
        const val DARK_BG = 0xFF000000.toInt() // home ground, settings panel, inset boxes
        const val DARK_SURFACE = 0xFF0B0B0B.toInt() // placeholders behind images
        const val DARK_TEXT = 0xFFF5F5F5.toInt()
        const val DARK_TEXT_2 = 0xFF7A7A7A.toInt() // values, unfocused rows, supporting text
        // Translucent (70% at rest, 80% selected), so the wallpaper shows through the tiles like frosted glass.
        /** Android's own Watch Next list, listed with the channels so it can be turned off too. */
        const val WATCH_NEXT = "watchnext"
        const val SEERR_TRENDING = "seerr:trending" // its row's key, for the rows' order
        const val TREND_MS = 30 * 60_000L // Seerr's trending list is fetched again after half an hour
        /**
         * Apps whose movies and shows have Rotten Tomatoes pages: the big streaming services (here and in Australia) and
         * media servers. Cards from anything else (YouTube, live TV, free-to-air catch-up) are never looked up.
         */
        val RT_APPS = setOf(
            "com.netflix.ninja", "com.disney.disneyplus", "com.amazon.amazonvideo.livingroom", "com.wbd.stream", "com.hbo.hbonow",
            "com.hulu.livingroomplus", "com.apple.atve.androidtv.appletv", "com.cbs.ott", "com.peacocktv.peacockandroid",
            "au.com.stan.and", "au.com.streamotion.ares", "com.mubi", "com.google.android.videos",
            "com.plexapp.android", "tv.emby.embyatv", "org.xbmc.kodi",
        )
        /** Rotten Tomatoes Score's choices: none, the critics' Tomatometer, the audience's Popcornmeter. */
        val RT_SCORES = linkedMapOf("off" to R.string.off, "critics" to R.string.rt_critics, "audience" to R.string.rt_audience)
        const val SKELETON = "skeleton" // a stand-in card's group, while the rows load (see showSkeleton)
        const val SKELETON_CARDS = 5 // a screen's worth of stand-ins in each row
        const val SERVICE = "service:" // Enabled Apps' tiles for Jellyfin and Seerr, which aren't apps
        const val SERVICE_JELLYFIN = "service:jellyfin"
        const val SERVICE_SEERR = "service:seerr"
        const val JELLYFIN_NEXT = "jellyfin:next" // Jellyfin's rows' keys, for the rows' order
        const val JELLYFIN_LATEST = "jellyfin:latest"
        const val IMAGE_PRUNE_MS = 6 * 3_600_000L // the picture cache is pruned at most this often (see ImageCache)
        const val JF_MS = 10 * 60_000L // Jellyfin's rows are fetched again after ten minutes
        /**
         * Jellyfin apps that open an item by its id, on its page: (activity, the id's extra). Others (Findroid, Jellyfin
         * for Android) have no way in, so they can't be picked. See each app's source: Wholphin's Intents.md, Jellyfin
         * for Android TV's StartupActivity.EXTRA_ITEM_ID.
         */
        val JELLYFIN_PLAYERS = linkedMapOf(
            "com.github.damontecres.wholphin" to ("com.github.damontecres.wholphin.MainActivity" to "itemId"),
            "org.jellyfin.androidtv" to ("org.jellyfin.androidtv.ui.startup.StartupActivity" to "ItemId"),
        )
        val DARK_CARD = intArrayOf(0xE60B0B0B.toInt(), 0xE6040404.toInt())
        val DARK_CARD_LIT = intArrayOf(0xF2141414.toInt(), 0xF2070707.toInt())
        const val RIM_TOP = 0x17FFFFFF // white 9%
        const val RIM_SIDE = 0x0AFFFFFF // white 4%
        const val RIM_TOP_LIT = 0x38FFFFFF // white 22%
        const val RIM_SIDE_LIT = 0x17FFFFFF
        const val PANEL_EDGE = 0x0FFFFFFF // white 6%, the settings panel's left edge
        const val HELP_URL = "https://github.com/aradhyas8/Plume_Launcher#home-button-on-android-13-and-newer"
        const val TOGGLE_ON = "\u0000on" // row values drawn as a switch instead of text
        const val TOGGLE_OFF = "\u0000off"
        const val BANNER_DIM = 0.3f // black laid over a colour banner at rest, so the selected one stands out

        const val MEDIA_REQUEST = 3
        const val PER_APP = 3 // Continue Watching items per app ahead of the rest
        const val ROW_CARDS = 20 // the most cards a row holds
        const val SWAP_OUT_MS = 90L // another source with fewer shows: the extra cards fade out
        const val POSTER_FADE_MS = 220L // a poster that lands late fades in on its card
        const val TITLE_SLIDE_MS = 260L // a source change: the title slides first ...
        const val CARD_SLIDE_MS = 320L // ... then each card's content, about the time to see it move
        const val SLIDE_OUT_MS = 110L // the old poster leaves in this part of CARD_SLIDE_MS
        const val STAGGER_MS = 30L // each card starts this long after the one before it
        const val SLIDE = 24 // dp the content moves
        const val CHEVRON = 16 // dp, the arrows beside the shows row's title
        const val TV_SOUND = "com.android.tv.action.VIEW_SOUND_SETTINGS"
        const val TV_ACCESSORIES = "com.android.tv.settings.ACCESSORIES_CONNECTED_DEVICES" // Remotes & accessories
        const val ALL_APPS_TILE = "plume:all-apps" // the app row's last tile; its tag, never a package
        const val WORDMARK_RATIO = 1.6f // a traced mark this much wider than tall is a wordmark, sized by width
        const val STACK_GAP = 14
        const val YOUTUBE = "com.google.android.youtube.tv"
        const val ROW_DIM = 0.6f // a Per channel row without focus, while another has it
        const val ROW_EASE_MS = 250L // a row's height and brightness easing as focus moves between rows
        const val TITLE_REST = 0.9f // a stacked row's title, as the shows row's (shows_row.xml)
        val STANDARD = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f) // Material's standard curve
        const val CARD_WIDTH = 0.96f // of a quarter of the row: four fit with the next peeking in, as on Google TV
        const val RING_PAD = 6 // dp around a show card's poster for its focus ring: 3 of ring, 3 of gap
        const val TEXT_FADE_MS = 150L // card text coming into sight
        const val BACKDROP_FADE_MS = 300L
        const val BACKDROP_W = 640 // the backdrop surface; the display scales it to the screen, smooth
        const val BACKDROP_H = 360
        const val BACKDROP_BLUR = 8 // px of the 320x180 picture, 3 passes: only the colours are left
        const val BACKDROP_DIM = 0x40000000 // a quarter black over it: rows stand apart without the picture going dark
        // dp from the top of the screen to a focused stacked row's title: the row above peeks in over it, as on Google TV.
        const val STACK_ANCHOR = 44 // dp from one Per channel row's cards to the next row's title
        const val FADING = "fading" // the tag of a card that is fading out
        const val CARDS_AHEAD = 8 // Continue Watching cards built past the focused one (see addCardsTo)
        val READ_PHOTOS = if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_IMAGES" else "android.permission.READ_EXTERNAL_STORAGE"
        /** Minutes between folder photos. */
        val PHOTO_EVERY = linkedMapOf(
            1 to R.string.every_1, 5 to R.string.every_5, 10 to R.string.every_10, 15 to R.string.every_15, 30 to R.string.every_30,
            60 to R.string.every_60, 1440 to R.string.every_1440, 10080 to R.string.wall_every_week, 43200 to R.string.wall_every_30_days,
        )
        const val CHOSEN = "✓"
        const val WRITE_EPG ="com.android.providers.tv.permission.WRITE_EPG_DATA"
        const val TV_SETTINGS = "com.android.tv.settings"
        const val HDMI = "hdmi:" // App.pkg prefix for HDMI device tiles; the rest is the TV input id
        const val ROW_TILES = 8 // across at Standard size; the other sizes scale from it
        /** "Size" setting -> its name, and how many tiles fit across. 8 and 4 keep the columns over the four cards. */
        val ROW_SIZES = linkedMapOf("standard" to (R.string.size_standard to 8), "large" to (R.string.size_large to 6), "largest" to (R.string.size_largest to 4))
        /** Icon style setting -> its name. */
        val ICON_STYLES = linkedMapOf(ICON_STYLE_KEYS[0] to R.string.monochrome, ICON_STYLE_KEYS[1] to R.string.colour, ICON_STYLE_KEYS[2] to R.string.banner, ICON_STYLE_KEYS[3] to R.string.banner_mono)
        /** Glass setting -> its styles in cycling order; null is off. */
        val GLASS_STYLES: List<GlassStyle?> = listOf(null, GlassStyle.FROSTED)
        val THEMES = listOf("light", "dark", "wallpaper", "auto")
        const val GRID_GAP = 16 // dp between the apps row's tiles
        // dp between show cards, as on Google TV: a focused card grows 9% and its ring sits RING_PAD outside it, which
        // reaches ~15dp past the poster; 20 leaves ~5dp clear of the next card.
        const val CARD_GAP = 20
        const val CARD_LIFT = 1.09f // a focused show card's growth
        const val MARK_H = 12 // dp, the app's mark in a show card's corner (a wordmark runs wider)
        const val INK_MARK = "ink mark" // tag on a card's detail line whose source mark takes the text colour
        /** Shown names for the wallpaper keys saved in prefs (the keys stay English). */
        val WALLPAPER_NAMES = mapOf(
            "Mist (day)" to R.string.wp_mist_day, "Peak (dusk)" to R.string.wp_peak_dusk,
            "Pure black" to R.string.wp_pure_black, "Soft white" to R.string.wp_soft_white,
        )
        val EDIT_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        )
        val GREYSCALE = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        val DECELERATE = android.view.animation.DecelerateInterpolator(1.5f)
        const val SIDE_WINDOW = 0.78f // Recent apps: scale of the windows beside the selected one
        val EASE = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f) // Material's emphasized decelerate
        @Volatile private var APPS: List<App>? = null
        @Volatile private var SOURCES: List<App>? = null
        /** Plume's home screen while it is in front, for the Home service (the gear button toggles its control center). */
        @Volatile var front: java.lang.ref.WeakReference<MainActivity>? = null
        /** Whether the TV has inputs, as the home screen last found: the control center over apps shows Sources by it. */
        fun hasSourcesKnown() = !SOURCES.isNullOrEmpty() || CVTE_SOURCE_PANEL != null

        /**
         * The TV's inputs as the control center's Sources choices: inputs with a signal first, then the TV's own sources
         * panel where it has one, then the inputs without a signal; by name within each. Each opens from any context
         * (the home screen or the Home service).
         */
        fun controlSources(c: Context, pin: ((String) -> Unit)? = null): List<ControlChoice> {
            val pinned = c.getSharedPreferences("home", Context.MODE_PRIVATE).getStringSet("inputs_pinned", emptySet())!!
            val (live, dark) = SOURCES.orEmpty().sortedBy { it.label.lowercase() }.map { src ->
                val status = listOfNotNull(
                    if (src.offline) c.getString(R.string.no_signal) else null,
                    if (pin != null && src.pkg in pinned) c.getString(R.string.in_row) else null,
                ).joinToString(" · ").ifEmpty { null }
                src.offline to ControlChoice(src.label, src.icon, status, pin?.let { p -> { p(src.pkg) } }) { Remap.openInput(c, src.pkg.removePrefix(HDMI)) }
            }.partition { !it.first }
            return live.map { it.second } + listOfNotNull(tvSourcesChoice(c)) + dark.map { it.second }
        }

        private fun tvSourcesChoice(c: Context) = CVTE_SOURCE_PANEL?.let { panel ->
            ControlChoice(c.getString(R.string.tv_sources), c.getDrawable(R.drawable.so_plug_circle), null) {
                try {
                    c.startActivity(Intent(panel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    Toast.makeText(c, R.string.tv_sources_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
        private var CVTE_SOURCE_PANEL: Intent? = null
        /** Mono marks made by glyph(), by package; null = icon has no usable symbol. Main thread only. */
        val GLYPHS = HashMap<String, Bitmap?>()
        /** accent() colours by package; null = no clear colour. Main thread only. */
        val ACCENTS = HashMap<String, Int?>()

        /**
         * Colour mode tints for the bundled marks: Simple Icons' brand hex, except where that's too dark to
         * read on dark cards (PlayStation, Prime Video) or grey (Google Play), where the brand's brighter blue/green is used.
         */
        val BRAND_COLOURS = mapOf(
            SERVICE_JELLYFIN to 0xFF00A4DC.toInt(), // Simple Icons' Jellyfin blue
            SERVICE_SEERR to 0xFF897DF8.toInt(), // the middle of Seerr's purple-to-blue
            "playstation" to 0xFF0070D1.toInt(),
            "xbox" to 0xFF107C10.toInt(),
            "nintendoswitch" to 0xFFE60012.toInt(),
            "com.netflix.ninja" to 0xFFE50914.toInt(),
            "com.stremio.one" to 0xFF8D3DAF.toInt(),
            "io.gh.reisxd.tizentube.cobalt" to 0xFFFF0000.toInt(),
            "com.utv.runtime" to 0xFFFF0000.toInt(),
            "com.google.android.youtube.tv" to 0xFFFF0000.toInt(),
            "com.google.android.youtube.tvmusic" to 0xFFFF0000.toInt(),
            "com.amazon.amazonvideo.livingroom" to 0xFF00A8E1.toInt(),
            "au.com.ninenow.ctv" to 0xFF0AA6DD.toInt(),
            "com.spotify.tv.android" to 0xFF1DB954.toInt(),
            "org.videolan.vlc" to 0xFFFF8800.toInt(),
            "com.android.vending" to 0xFF01875F.toInt(),
        )

        val DEFAULT_ORDER = listOf(
            "com.netflix.ninja",
            "com.stremio.one",
            "io.gh.reisxd.tizentube.cobalt",
            "com.google.android.youtube.tv",
            "com.amazon.amazonvideo.livingroom",
            "com.spotify.tv.android",
        )

        /** HDMI tile icons by hdmiIcon key: brand marks (Simple Icons, CC0), the rest from Material Symbols (Apache 2.0). */
        val HDMI_ICONS = mapOf(
            "playstation" to R.drawable.logo_playstation,
            "xbox" to R.drawable.logo_xbox,
            "nintendoswitch" to R.drawable.logo_nintendoswitch,
            "appletv" to R.drawable.logo_appletv,
            "nvidia" to R.drawable.logo_nvidia,
            "chromecast" to R.drawable.logo_chromecast,
            "settop" to R.drawable.ic_settop,
            "playback" to R.drawable.ic_playback,
            "hdmi" to R.drawable.ic_hdmi,
        )

        /** Monochrome brand marks (Simple Icons, CC0). `true` = wordmark, shown without a label. */
        val LOGOS = mapOf(
            "com.netflix.ninja" to (R.drawable.logo_netflix to false),
            "com.stremio.one" to (R.drawable.logo_stremio to false),
            "io.gh.reisxd.tizentube.cobalt" to (R.drawable.logo_youtube to false),
            "com.utv.runtime" to (R.drawable.logo_youtube to false),
            "com.google.android.youtube.tv" to (R.drawable.logo_youtube to false),
            "com.google.android.youtube.tvmusic" to (R.drawable.logo_youtubemusic to false),
            "com.amazon.amazonvideo.livingroom" to (R.drawable.logo_primevideo to true),
            "au.com.ninenow.ctv" to (R.drawable.logo_9now to true), // cut from the app's own banner (white mark only)
            "com.spotify.tv.android" to (R.drawable.logo_spotify to false),
            "org.videolan.vlc" to (R.drawable.logo_vlcmediaplayer to false),
            "com.android.vending" to (R.drawable.logo_googleplay to false),
        )
    }
}

/** White or near-black over a background of luminance [lum], whichever has the higher contrast (WCAG). */
/**
 * White or near-black text over [frames] (the luminances behind the text, one array per frame). Each colour is judged
 * by its worst case: white by the bright end (80th percentile) of the brightest frame, dark by the dim end (20th) of
 * the darkest, so one white thread or one bright scene counts, not the average. White wins unless dark reads clearly
 * better (1.5x), as white with its shadow holds up best on busy pictures.
 */
internal fun inkFor(frames: List<FloatArray>): Int {
    val dark = 0xFF111214.toInt()
    val darkLum = 0.0063f // luminance of #111214
    val ends = frames.filter { it.isNotEmpty() }.map { f -> f.sorted().let { it[it.size / 5] to it[(it.size - 1) * 4 / 5] } }
    if (ends.isEmpty()) return Color.WHITE
    val white = 1.05f / (ends.maxOf { it.second } + 0.05f)
    val black = (ends.minOf { it.first } + 0.05f) / (darkLum + 0.05f)
    return if (black > white * 1.5f) dark else Color.WHITE
}
