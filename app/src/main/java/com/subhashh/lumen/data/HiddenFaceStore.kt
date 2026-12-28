package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.media.FaceDetector
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.subhashh.lumen.data.vault.Vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** A person cluster inside the Hidden vault, strictly isolated from visible library people. */
data class HiddenPerson(
    val id: Long,
    val name: String?,
    val mediaIds: Set<Long>,
    val coverMediaId: Long,
)

/**
 * Isolated face detection, clustering, and person storage for Hidden vault items.
 * Never shares rows, IDs, or cover thumbnails with [com.subhashh.lumen.ai.FaceStore].
 */
class HiddenFaceStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "hidden_faces.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE hidden_people(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT,
                cover_media_id INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE hidden_person_media(
                person_id INTEGER NOT NULL,
                media_id INTEGER NOT NULL,
                PRIMARY KEY (person_id, media_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE hidden_face_signatures(
                person_id INTEGER PRIMARY KEY,
                sig BLOB NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE hidden_indexed(
                media_id INTEGER PRIMARY KEY,
                modified INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun people(validIds: Set<Long>? = null): List<HiddenPerson> {
        val db = readableDatabase
        val membersByPerson = HashMap<Long, HashSet<Long>>()
        db.rawQuery("SELECT person_id, media_id FROM hidden_person_media", null).use { c ->
            while (c.moveToNext()) {
                val mediaId = c.getLong(1)
                if (validIds == null || mediaId in validIds) {
                    membersByPerson.getOrPut(c.getLong(0)) { HashSet() }.add(mediaId)
                }
            }
        }
        val out = ArrayList<HiddenPerson>()
        db.rawQuery("SELECT id, name, cover_media_id FROM hidden_people", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1)
                val rawCover = c.getLong(2)
                val members = membersByPerson[id].orEmpty()
                if (members.isEmpty()) continue
                val cover = if (rawCover in members) rawCover else members.first()
                out.add(HiddenPerson(id = id, name = name, mediaIds = members, coverMediaId = cover))
            }
        }
        return out.sortedWith(compareBy<HiddenPerson> { it.name == null }.thenByDescending { it.mediaIds.size })
    }

    fun assign(personId: Long, mediaIds: Collection<Long>) {
        val ids = mediaIds.filter { it < 0L }.distinct()
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (mediaId in ids) {
                db.insertWithOnConflict(
                    "hidden_person_media",
                    null,
                    ContentValues().apply {
                        put("person_id", personId)
                        put("media_id", mediaId)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
    }

    fun createAndAssign(name: String, mediaIds: Collection<Long>): Long {
        val clean = name.trim()
        val ids = mediaIds.filter { it < 0L }.distinct()
        if (clean.isEmpty() || ids.isEmpty()) return 0L
        val db = writableDatabase
        var personId = 0L
        db.beginTransaction()
        try {
            personId = db.insertOrThrow(
                "hidden_people",
                null,
                ContentValues().apply {
                    put("name", clean)
                    put("cover_media_id", ids.first())
                },
            )
            for (mediaId in ids) {
                db.insertWithOnConflict(
                    "hidden_person_media",
                    null,
                    ContentValues().apply {
                        put("person_id", personId)
                        put("media_id", mediaId)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
        return personId
    }

    fun remove(personId: Long, mediaIds: Collection<Long>) {
        val ids = mediaIds.distinct()
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (mediaId in ids) {
                db.delete("hidden_person_media", "person_id = ? AND media_id = ?", arrayOf(personId.toString(), mediaId.toString()))
            }
            cleanupPerson(db, personId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
    }

    fun rename(personId: Long, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        writableDatabase.update(
            "hidden_people",
            ContentValues().apply { put("name", clean) },
            "id = ?",
            arrayOf(personId.toString()),
        )
        bump()
    }

    internal fun remapMedia(moves: Map<Long, Long>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((old, new) in moves) {
                val args = arrayOf<Any>(new, old)
                db.execSQL("UPDATE hidden_person_media SET media_id=? WHERE media_id=?", args)
                db.execSQL("UPDATE hidden_people SET cover_media_id=? WHERE cover_media_id=?", args)
                db.execSQL("UPDATE OR REPLACE hidden_indexed SET media_id=? WHERE media_id=?", args)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
    }

    /** Removes unhidden or deleted items immediately so stale thumbnails never remain. */
    fun purgeMedia(mediaIds: Collection<Long>) {
        val ids = mediaIds.distinct()
        if (ids.isEmpty()) return
        val db = writableDatabase
        val affectedPeople = HashSet<Long>()
        db.beginTransaction()
        try {
            for (mediaId in ids) {
                db.rawQuery("SELECT person_id FROM hidden_person_media WHERE media_id = ?", arrayOf(mediaId.toString())).use { c ->
                    while (c.moveToNext()) affectedPeople.add(c.getLong(0))
                }
                db.delete("hidden_person_media", "media_id = ?", arrayOf(mediaId.toString()))
                db.delete("hidden_indexed", "media_id = ?", arrayOf(mediaId.toString()))
            }
            for (personId in affectedPeople) {
                cleanupPerson(db, personId)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
    }

    /**
     * Runs face detection and lightweight clustering on unindexed hidden photos strictly on
     * [Dispatchers.IO], never touching the visible library's FaceStore.
     */
    private val indexing = Dispatchers.IO.limitedParallelism(1)

    suspend fun indexHidden(items: List<MediaItem>) = withContext(indexing) {
        try {
            val photos = items.filter { !it.isVideo && it.id < 0L }
            if (photos.isEmpty()) return@withContext
            val already = indexedMap()
            val todo = photos.filter { already[it.id] != it.modified }
            if (todo.isEmpty()) return@withContext

            var changed = false
            for (item in todo) {
                ensureActive()
                try {
                    val bmp = decodeForDetection(item)
                    if (bmp != null) {
                        try {
                            if (!bmp.isRecycled && bmp.config == Bitmap.Config.RGB_565 && bmp.width >= 2 && bmp.height >= 2 && bmp.width % 2 == 0) {
                                val faces = Array<FaceDetector.Face?>(4) { null }
                                val count = FaceDetector(bmp.width, bmp.height, faces.size).findFaces(bmp, faces)
                                for (i in 0 until count) {
                                    val face = faces[i] ?: continue
                                    if (face.confidence() < 0.45f) continue
                                    val sig = extractSignature(bmp, face) ?: continue
                                    matchOrCreateCluster(item.id, sig)
                                    changed = true
                                }
                            }
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                    markIndexed(item.id, item.modified)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
            }
            if (changed) bump()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }

    private fun cleanupPerson(db: SQLiteDatabase, personId: Long) {
        val remaining = ArrayList<Long>()
        db.rawQuery("SELECT media_id FROM hidden_person_media WHERE person_id = ?", arrayOf(personId.toString())).use { c ->
            while (c.moveToNext()) remaining.add(c.getLong(0))
        }
        if (remaining.isEmpty()) {
            db.delete("hidden_people", "id = ?", arrayOf(personId.toString()))
            db.delete("hidden_face_signatures", "person_id = ?", arrayOf(personId.toString()))
        } else {
            db.update(
                "hidden_people",
                ContentValues().apply { put("cover_media_id", remaining.first()) },
                "id = ?",
                arrayOf(personId.toString()),
            )
        }
    }

    private fun indexedMap(): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        readableDatabase.rawQuery("SELECT media_id, modified FROM hidden_indexed", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = c.getLong(1)
        }
        return out
    }

    private fun markIndexed(mediaId: Long, modified: Long) {
        writableDatabase.insertWithOnConflict(
            "hidden_indexed",
            null,
            ContentValues().apply {
                put("media_id", mediaId)
                put("modified", modified)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun matchOrCreateCluster(mediaId: Long, sig: FloatArray) {
        val db = writableDatabase
        var bestId = -1L
        var bestSim = -1f
        db.rawQuery("SELECT person_id, sig FROM hidden_face_signatures", null).use { c ->
            while (c.moveToNext()) {
                val pid = c.getLong(0)
                val other = bytesToFloats(c.getBlob(1))
                val sim = cosine(sig, other)
                if (sim > bestSim) {
                    bestSim = sim
                    bestId = pid
                }
            }
        }
        db.beginTransaction()
        try {
            val targetId = if (bestId > 0L && bestSim >= 0.92f) {
                bestId
            } else {
                val pid = db.insertOrThrow(
                    "hidden_people",
                    null,
                    ContentValues().apply {
                        putNull("name")
                        put("cover_media_id", mediaId)
                    },
                )
                db.insertWithOnConflict(
                    "hidden_face_signatures",
                    null,
                    ContentValues().apply {
                        put("person_id", pid)
                        put("sig", floatsToBytes(sig))
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                pid
            }
            db.insertWithOnConflict(
                "hidden_person_media",
                null,
                ContentValues().apply {
                    put("person_id", targetId)
                    put("media_id", mediaId)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun decodeForDetection(item: MediaItem): Bitmap? {
        if (item.size <= 0L || item.size > 32L * 1024 * 1024) return null
        val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val bytes = if (Vault.isVault(item)) {
            Vault.reader(item)?.use { reader ->
                val len = item.size.toInt()
                val buf = ByteArray(len)
                var pos = 0
                while (pos < len) {
                    val n = reader.read(pos.toLong(), buf, pos, len - pos)
                    if (n <= 0) break
                    pos += n
                }
                if (pos == 0) null else if (pos == len) buf else buf.copyOf(pos)
            }
        } else {
            item.uri.path?.let { File(it).takeIf { f -> f.exists() && f.length() in 1L..(32L * 1024 * 1024) }?.readBytes() }
        } ?: return null

        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, optsBounds)
        val longSide = maxOf(optsBounds.outWidth, optsBounds.outHeight)
        if (longSide <= 0) return null
        var sample = 1
        while (longSide / sample > 512) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val rgb = if (decoded.config == Bitmap.Config.RGB_565) {
            decoded
        } else {
            val converted = decoded.copy(Bitmap.Config.RGB_565, false)
            decoded.recycle()
            converted ?: return null
        }
        // FaceDetector requires even width >= 2, height >= 2, and RGB_565.
        val evenW = rgb.width and 1.inv()
        val evenH = rgb.height and 1.inv()
        if (evenW < 2 || evenH < 2) {
            rgb.recycle()
            return null
        }
        if (evenW == rgb.width && evenH == rgb.height) return rgb
        val cropped = Bitmap.createBitmap(rgb, 0, 0, evenW, evenH)
        rgb.recycle()
        return if (cropped.config == Bitmap.Config.RGB_565) {
            cropped
        } else {
            val finalBmp = cropped.copy(Bitmap.Config.RGB_565, false)
            cropped.recycle()
            finalBmp
        }
    }

    private fun extractSignature(bmp: Bitmap, face: FaceDetector.Face): FloatArray? {
        val mid = PointF()
        face.getMidPoint(mid)
        val half = (face.eyesDistance() * 1.4f).coerceAtLeast(8f)
        val left = (mid.x - half).toInt().coerceIn(0, bmp.width - 1)
        val top = (mid.y - half).toInt().coerceIn(0, bmp.height - 1)
        val right = (mid.x + half).toInt().coerceIn(left + 1, bmp.width)
        val bottom = (mid.y + half).toInt().coerceIn(top + 1, bmp.height)
        val w = right - left
        val h = bottom - top
        if (w < 4 || h < 4) return null

        val grid = 4
        val vec = FloatArray(grid * grid * 3)
        var normSq = 0f
        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                val sx = (left + ((gx + 0.5f) / grid) * w).toInt().coerceIn(0, bmp.width - 1)
                val sy = (top + ((gy + 0.5f) / grid) * h).toInt().coerceIn(0, bmp.height - 1)
                val px = bmp.getPixel(sx, sy)
                val idx = (gy * grid + gx) * 3
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                vec[idx] = r
                vec[idx + 1] = g
                vec[idx + 2] = b
                normSq += r * r + g * g + b * b
            }
        }
        val norm = sqrt(normSq)
        if (norm < 1e-4f) return null
        for (i in vec.indices) vec[i] /= norm
        return vec
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return -1f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    private fun floatsToBytes(f: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(f.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in f) buf.putFloat(v)
        return buf.array()
    }

    private fun bytesToFloats(b: ByteArray): FloatArray {
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.size / 4) { buf.getFloat() }
    }

    private fun bump() {
        _changes.value += 1
    }

    companion object {
        @Volatile
        private var instance: HiddenFaceStore? = null
        private val _changes = MutableStateFlow(0)
        val changes: StateFlow<Int> get() = _changes

        fun of(context: Context): HiddenFaceStore =
            instance ?: synchronized(this) {
                instance ?: HiddenFaceStore(context).also { instance = it }
            }
    }
}
