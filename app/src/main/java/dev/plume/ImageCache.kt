package dev.plume

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Pictures fetched over the network for Home (posters, backdrops, Cue's art), kept on disk so a restart, a refresh or a
 * poster pushed out of the memory cache doesn't fetch them again. A picture not used for [MAX_IDLE_MS] goes, and the
 * whole cache stays under [MAX_BYTES] (the least recently used go first). Pictures from apps on the TV (content://)
 * aren't kept: they are already local, and an app can change the picture behind the same address.
 */
internal class ImageCache(private val dir: File) {

    /** [uri]'s bytes: from the disk when kept, else from [fetch], then kept. Marks it used. */
    fun bytes(uri: String, fetch: () -> ByteArray): ByteArray {
        if (!uri.startsWith("http")) return fetch()
        val file = File(dir, key(uri))
        if (file.isFile) {
            try {
                val bytes = file.readBytes()
                touch(file)
                return bytes
            } catch (_: IOException) {
                file.delete() // unreadable: fetched again below
            }
        }
        val bytes = fetch()
        try {
            dir.mkdirs()
            // Written beside it, then moved in: a picture half written (power cut) is never read as whole.
            val part = File(dir, file.name + ".part")
            part.writeBytes(bytes)
            if (!part.renameTo(file)) part.delete()
        } catch (_: IOException) {
            // Not kept this time; shown all the same.
        }
        return bytes
    }

    /** Deletes what has gone unused for [MAX_IDLE_MS], then the least recently used past [MAX_BYTES]. */
    fun prune(now: Long = System.currentTimeMillis()) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        val entries = files.map { Entry(it.name, it.lastModified(), it.length()) }
        val gone = stale(entries, now, MAX_IDLE_MS, MAX_BYTES).toSet()
        for (f in files) if (f.name in gone || f.name.endsWith(".part")) f.delete()
    }

    /** Marks [file] used now; at most once an hour, so a card focused again and again doesn't write each time. */
    private fun touch(file: File) {
        val now = System.currentTimeMillis()
        if (now - file.lastModified() > TOUCH_MS) file.setLastModified(now)
    }

    class Entry(val name: String, val lastUsed: Long, val size: Long)

    companion object {
        const val MAX_IDLE_MS = 48 * 3_600_000L
        const val MAX_BYTES = 150L * 1024 * 1024
        private const val TOUCH_MS = 3_600_000L

        /** A file name for [uri]: its SHA-1, so any address makes a safe, fixed-length name. */
        fun key(uri: String): String =
            MessageDigest.getInstance("SHA-1").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }

        /**
         * The entries to delete: every one unused for longer than [maxIdle], then, oldest use first, as many as it takes
         * to bring the rest under [maxBytes]. Pure, so it can be tested.
         */
        fun stale(entries: List<Entry>, now: Long, maxIdle: Long, maxBytes: Long): List<String> {
            val (old, kept) = entries.partition { now - it.lastUsed > maxIdle }
            var total = kept.sumOf { it.size }
            val over = ArrayList<String>()
            for (e in kept.sortedBy { it.lastUsed }) {
                if (total <= maxBytes) break
                over += e.name
                total -= e.size
            }
            return old.map { it.name } + over
        }
    }
}
