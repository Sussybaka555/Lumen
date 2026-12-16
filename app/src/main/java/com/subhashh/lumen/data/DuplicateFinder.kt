package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.util.Size
import androidx.compose.runtime.Immutable
import java.security.MessageDigest
import java.util.Locale

/**
 * A set of files that are the same picture: byte-identical copies, or one photo saved at two
 * resolutions. [best] is what "Keep Best" keeps.
 */
@Immutable
data class DuplicateGroup(
    val id: String,
    val kind: Kind,
    /** Never fewer than two, [best] first. */
    val items: List<MediaItem>,
    val best: MediaItem,
) {
    enum class Kind { Exact, Similar }
}

/**
 * Finds the copies Lumen should offer to clean up: exact ones by content hash, and visual
 * near-duplicates by a 64-bit difference hash on a tiny greyscale thumbnail (the same idea the
 * AI index's image vectors use, but small enough to compute for a whole library on a phone).
 */
object DuplicateFinder {

    /** How far apart two dHashes may be and still be the same picture. 6 of 64 bits is strict. */
    private const val MaxDistance = 6

    /** Resolutions this far apart (in aspect ratio) are different crops, not the same photo. */
    private const val MaxAspectDrift = 0.08

    private val cacheLock = Any()
    private var cachedPhotoVersions: Map<Long, Long>? = null
    private var cachedGroups: List<DuplicateGroup>? = null

    /**
     * Returns the cached scan result if every photo in [items] was already scanned with the same
     * `modified` timestamp; removals/trashes are filtered out immediately without rescanning.
     */
    fun cached(items: List<MediaItem>): List<DuplicateGroup>? {
        val photos = items.filter { !it.isVideo && it.mimeType.startsWith("image/") && it.size > 0 }
        synchronized(cacheLock) {
            val versions = cachedPhotoVersions ?: return null
            val groups = cachedGroups ?: return null
            if (photos.any { versions[it.id] != it.modified }) return null
            val live = photos.mapTo(HashSet()) { it.id }
            val filtered = groups.mapNotNull { g ->
                val remaining = g.items.filter { it.id in live }
                if (remaining.size < 2) null
                else if (remaining.size == g.items.size) g
                else group(remaining, g.kind, g.id)
            }
            cachedGroups = filtered
            return filtered
        }
    }

    /** Removes [removedIds] from the cached groups immediately after "Keep Best" / "Keep Selected". */
    fun prune(removedIds: Set<Long>): List<DuplicateGroup>? {
        if (removedIds.isEmpty()) return synchronized(cacheLock) { cachedGroups }
        synchronized(cacheLock) {
            val groups = cachedGroups ?: return null
            val filtered = groups.mapNotNull { g ->
                val remaining = g.items.filterNot { it.id in removedIds }
                if (remaining.size < 2) null
                else if (remaining.size == g.items.size) g
                else group(remaining, g.kind, g.id)
            }
            cachedGroups = filtered
            cachedPhotoVersions = cachedPhotoVersions?.filterKeys { it !in removedIds }
            return filtered
        }
    }

    /**
     * Blocking — call from Dispatchers.IO. Groups are newest first; inside one, the best copy
     * leads. Only photos are looked at: a video has no cheap content hash, and a screenshot of
     * a video is not the video.
     */
    fun find(
        context: Context,
        items: List<MediaItem>,
        force: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<DuplicateGroup> {
        if (!force) cached(items)?.let { return it }
        val photos = items.filter { !it.isVideo && it.mimeType.startsWith("image/") && it.size > 0 }
        if (photos.size < 2) {
            synchronized(cacheLock) {
                cachedPhotoVersions = photos.associate { it.id to it.modified }
                cachedGroups = emptyList()
            }
            return emptyList()
        }
        val cache = HashCache(context.applicationContext)
        try {
            cache.keepOnly(photos.mapTo(HashSet()) { it.id })
            val total = photos.size
            var done = 0
            val progress = { onProgress(done, total) }

            // Exact copies first: same byte length, then same SHA-256. Hashing only buckets that
            // already have two members keeps a big library from hashing itself for nothing.
            val bySize = photos.groupBy { it.size }.filterValues { it.size > 1 }
            val exact = ArrayList<DuplicateGroup>()
            val grouped = HashSet<Long>()
            for ((_, sameSize) in bySize) {
                val byHash = LinkedHashMap<String, MutableList<MediaItem>>()
                for (item in sameSize) {
                    val sha = cache.sha(item) { sha256(context, item) }
                    done++
                    progress()
                    if (sha != null) byHash.getOrPut(sha) { ArrayList() }.add(item)
                }
                for ((sha, copies) in byHash) {
                    if (copies.size < 2) continue
                    grouped.addAll(copies.map { it.id })
                    exact.add(group(copies, DuplicateGroup.Kind.Exact, sha))
                }
            }

            // Then the same picture at other resolutions, among what is left. Hashing these
            // costs a thumbnail decode each, so it is done on a copy the exact pass spared.
            val loose = photos.filterNot { it.id in grouped }
            // Each cluster is judged by one member, so a long run of the same picture does not
            // turn into a chain where the first and last are nothing alike.
            val clusters = ArrayList<MutableList<MediaItem>>()
            val reps = ArrayList<Long>()
            for (item in loose) {
                val hash = cache.dhash(item) { dHash(context, item) }
                done++
                progress()
                if (hash == null) continue
                var at = -1
                for (i in clusters.indices) {
                    if (similar(reps[i], hash, clusters[i].first(), item)) {
                        at = i
                        break
                    }
                }
                if (at >= 0) clusters[at].add(item)
                else {
                    clusters.add(mutableListOf(item))
                    reps.add(hash)
                }
            }
            val similar = ArrayList<DuplicateGroup>()
            clusters.forEachIndexed { i, members ->
                if (members.size > 1) similar.add(group(members, DuplicateGroup.Kind.Similar, "similar-$i"))
            }

            // Exact copies first (Kind.Exact sorts before Kind.Similar), biggest sets first.
            val result = (exact + similar).sortedWith(compareBy<DuplicateGroup> { it.kind }.thenByDescending { it.items.size })
            synchronized(cacheLock) {
                cachedPhotoVersions = photos.associate { it.id to it.modified }
                cachedGroups = result
            }
            return result
        } finally {
            cache.close()
        }
    }

    /** Highest resolution wins; a tie goes to the bigger file, then to the newer photo. */
    private fun group(items: List<MediaItem>, kind: DuplicateGroup.Kind, id: String): DuplicateGroup {
        val best = items.maxWithOrNull(
            compareBy<MediaItem> { it.width.toLong() * it.height }.thenBy { it.size }.thenBy { it.takenAt },
        ) ?: items.first()
        return DuplicateGroup(
            id = id,
            kind = kind,
            items = listOf(best) + items.filterNot { it.id == best.id },
            best = best,
        )
    }

    /** Where two hashes may sit and still be the same picture: same shape, few bits apart. */
    private fun similar(a: Long, b: Long, itemA: MediaItem, itemB: MediaItem): Boolean {
        if (java.lang.Long.bitCount(a xor b) > MaxDistance) return false
        // A crop is not a copy: keeping the high-resolution one would throw away the other's
        // framing. Portrait and landscape are definitely different pictures.
        val ratioA = if (itemA.height == 0) 1f else itemA.width.toFloat() / itemA.height
        val ratioB = if (itemB.height == 0) 1f else itemB.width.toFloat() / itemB.height
        return kotlin.math.abs(ratioA - ratioB) <= MaxAspectDrift
    }

    /** Streaming SHA-256 of the file's bytes, in 64 KiB bites so a 4K photo never sits in RAM. */
    private fun sha256(context: Context, item: MediaItem): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(item.uri)?.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        } ?: return null
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        // A file that cannot be read is left out of the comparison, never a reason to fail.
        null
    }

    /**
     * 64-bit difference hash: 9x8 grey pixels, one bit per neighbouring pair (left brighter than
     * right). Cheap, and stable across re-encodes and rescaling, which is exactly the case here.
     */
    private fun dHash(context: Context, item: MediaItem): Long? {
        var bitmap: Bitmap? = null
        return try {
            bitmap = context.contentResolver.loadThumbnail(item.uri, Size(9, 8), null)
            if (bitmap.width < 9 || bitmap.height < 8) return null
            val pixels = IntArray(9 * 8)
            bitmap.getPixels(pixels, 0, 9, 0, 0, 9, 8)
            val grey = IntArray(9 * 8) { i ->
                val p = pixels[i]
                ((77 * (p shr 16 and 0xFF)) + (150 * (p shr 8 and 0xFF)) + (29 * (p and 0xFF))) shr 8
            }
            var hash = 0L
            var bit = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    if (grey[y * 9 + x] > grey[y * 9 + x + 1]) hash = hash or (1L shl bit)
                    bit++
                }
            }
            hash
        } catch (_: Exception) {
            null
        } finally {
            bitmap?.recycle()
        }
    }

    /**
     * Hashes are kept between runs: a library's photos rarely change, and decoding thumbnails for
     * every one of them on every scan is the expensive part. Keyed by id and last-modified, so an
     * edited photo is hashed again.
     */
    private class HashCache(context: Context) : SQLiteOpenHelper(context, "duplicates.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE hashes (" +
                    "media_id INTEGER PRIMARY KEY, " +
                    "modified INTEGER NOT NULL, " +
                    "size INTEGER NOT NULL, " +
                    "sha TEXT, " +
                    "dhash TEXT)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

        private var shaRow: HashMap<Long, Pair<Long, String?>>? = null
        private var dRow: HashMap<Long, Pair<Long, Long?>>? = null

        private fun loadSha(): HashMap<Long, Pair<Long, String?>> = shaRow ?: HashMap<Long, Pair<Long, String?>>().also { map ->
            readableDatabase.query("hashes", arrayOf("media_id", "modified", "sha"), null, null, null, null, null).use { c ->
                while (c.moveToNext()) map[c.getLong(0)] = c.getLong(1) to c.getString(2)
            }
            shaRow = map
        }

        private fun loadDhash(): HashMap<Long, Pair<Long, Long?>> = dRow ?: HashMap<Long, Pair<Long, Long?>>().also { map ->
            readableDatabase.query("hashes", arrayOf("media_id", "modified", "dhash"), null, null, null, null, null).use { c ->
                while (c.moveToNext()) {
                    val raw = c.getString(2)
                    map[c.getLong(0)] = c.getLong(1) to raw?.toLongOrNull()
                }
            }
            dRow = map
        }

        fun sha(item: MediaItem, compute: () -> String?): String? {
            loadSha()[item.id]?.let { (modified, sha) -> if (modified == item.modified) return sha }
            val sha = compute() ?: return null
            save(item, sha = sha)
            loadSha()[item.id] = item.modified to sha
            return sha
        }

        fun dhash(item: MediaItem, compute: () -> Long?): Long? {
            loadDhash()[item.id]?.let { (modified, hash) -> if (modified == item.modified) return hash }
            val hash = compute() ?: return null
            save(item, dhash = hash)
            loadDhash()[item.id] = item.modified to hash
            return hash
        }

        private fun save(item: MediaItem, sha: String? = null, dhash: Long? = null) {
            val row = ContentValues().apply {
                put("media_id", item.id)
                put("modified", item.modified)
                put("size", item.size)
                if (sha != null) put("sha", sha)
                if (dhash != null) put("dhash", dhash.toString())
            }
            writableDatabase.insertWithOnConflict("hashes", null, row, SQLiteDatabase.CONFLICT_REPLACE)
        }

        /**
         * Drops rows for photos that have left the library, so the table cannot grow forever.
         */
        fun keepOnly(ids: Set<Long>) {
            val stale = ArrayList<Long>()
            readableDatabase.query("hashes", arrayOf("media_id"), null, null, null, null, null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (id !in ids) stale.add(id)
                }
            }
            if (stale.isEmpty()) return
            writableDatabase.beginTransaction()
            try {
                for (chunk in stale.chunked(200)) {
                    writableDatabase.delete("hashes", "media_id IN (${chunk.joinToString(",")})", null)
                }
                writableDatabase.setTransactionSuccessful()
            } finally {
                writableDatabase.endTransaction()
            }
        }
    }

    /** "1.4 MB": what a file takes on the phone, which is what freeing space is counted in. */
    fun sizeText(bytes: Long): String {
        val mb = bytes / 1_048_576.0
        return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024) else String.format(Locale.US, "%.1f MB", mb)
    }
}
