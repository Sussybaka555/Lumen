package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.Context
import com.subhashh.lumen.ai.FaceModel
import com.subhashh.lumen.ai.FaceReader
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.media.FaceDetector
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.subhashh.lumen.data.vault.Vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** A person cluster inside the Hidden vault, strictly isolated from visible library people. */
data class HiddenPerson(
    val id: Long,
    val name: String?,
    val mediaIds: Set<Long>,
    val coverMediaId: Long,
    val box: List<Float> = emptyList(),
)

/**
 * Isolated face detection, clustering, and person storage for Hidden vault items.
 * Never shares rows, IDs, or cover thumbnails with [com.subhashh.lumen.ai.FaceStore].
 */
class HiddenFaceStore internal constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "hidden_faces.db", null, 4) {

    private val app = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE hidden_people(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT,
                hidden INTEGER NOT NULL DEFAULT 0,
                cover_box TEXT,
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
                sig BLOB NOT NULL,
                weight REAL NOT NULL DEFAULT 1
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

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE hidden_people ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE hidden_people ADD COLUMN cover_box TEXT")
            clearIndex(db)
        } else if (oldVersion == 2) {
            // Retry v2 misses without losing named, merged or dismissed groups.
            db.execSQL("DELETE FROM hidden_indexed WHERE media_id NOT IN (SELECT media_id FROM hidden_person_media)")
        }
        if (oldVersion < 4) {
            // Old rows have only a centroid. Estimate its weight once from membership.
            db.execSQL("ALTER TABLE hidden_face_signatures ADD COLUMN weight REAL NOT NULL DEFAULT 1")
            db.execSQL("UPDATE hidden_face_signatures SET weight=max(1,(SELECT count(*) FROM hidden_person_media WHERE person_id=hidden_face_signatures.person_id))")
            regroup(db, migrating = true)
        }
    }

    private fun clearIndex(db: SQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS hidden_face_models")
        for (table in listOf("hidden_person_media", "hidden_face_signatures", "hidden_indexed", "hidden_people"))
            db.delete(table, null, null)
    }

    val progress = MutableStateFlow<Pair<Int, Int>?>(null)
    private val scanPrefs = context.applicationContext.getSharedPreferences("hidden_face_scan", Context.MODE_PRIVATE)
    val paused = MutableStateFlow(scanPrefs.getString("state", "idle") == "paused")

    private fun saveState(state: String) {
        scanPrefs.edit().putString("state", state).apply()
        paused.value = state == "paused"
    }

    suspend fun remaining(items: List<MediaItem>): Int = withContext(indexing) {
        guarded {
            val already = indexedMap()
            items.count { eligibleForScan(it) && needsScan(already[it.id], it.modified, it.size) }
        } ?: items.size
    }

    val generation = MutableStateFlow(0)

    suspend fun reset() = withContext(indexing) {
        transaction { clearIndex(it) }
        saveState("idle")
        generation.value++
    }

    fun hide(id: Long) = transaction {
        it.execSQL("UPDATE hidden_people SET hidden=1 WHERE id=?", arrayOf(id))
    }

    fun merge(from: Long, into: Long) = transaction { db ->
        if (from == into) return@transaction
        db.rawQuery("SELECT id FROM hidden_people WHERE id=?", arrayOf(into.toString())).use {
            if (!it.moveToFirst()) return@transaction
        }
        db.execSQL("INSERT OR IGNORE INTO hidden_person_media SELECT ?,media_id FROM hidden_person_media WHERE person_id=?", arrayOf(into, from))
        db.execSQL("CREATE TABLE IF NOT EXISTS hidden_face_models(person_id INTEGER PRIMARY KEY, model TEXT)")
        db.execSQL("UPDATE OR REPLACE hidden_face_models SET person_id=? WHERE person_id=? AND NOT EXISTS " +
            "(SELECT 1 FROM hidden_face_signatures WHERE person_id=?)", arrayOf(into, from, into))
        db.execSQL("UPDATE OR IGNORE hidden_face_signatures SET person_id=? WHERE person_id=?", arrayOf(into, from))
        db.execSQL("DELETE FROM hidden_person_media WHERE person_id=?", arrayOf(from))
        cleanupPerson(db, from)
    }

    private fun transaction(action: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            action(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
    }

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
        db.rawQuery("SELECT id, name, cover_media_id, cover_box FROM hidden_people WHERE hidden=0", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1)
                val rawCover = c.getLong(2)
                val members = membersByPerson[id].orEmpty()
                if (members.isEmpty()) continue
                val cover = if (rawCover in members) rawCover else members.first()
                out.add(HiddenPerson(id = id, name = name, mediaIds = members, coverMediaId = cover,
                    box = if (cover == rawCover) parseBox(c.getString(3)) else emptyList()))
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
                if (old == new) continue
                val args = arrayOf<Any>(new, old)
                db.execSQL("UPDATE OR IGNORE hidden_person_media SET media_id=? WHERE media_id=?", args)
                db.execSQL("DELETE FROM hidden_person_media WHERE media_id=?", arrayOf(old))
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
            val photos = items.toList().distinctBy { it.id }.filter(::eligibleForScan)
            if (photos.isEmpty()) return@withContext
            val already = indexedMap()
            val todo = photos.filter { needsScan(already[it.id], it.modified, it.size) }
            if (todo.isEmpty()) return@withContext

            // An interrupted run always requires an explicit Resume, even after process death.
            saveState("paused")
            val revision = generation.value
            var changed = false
            var firstMatch = true
            val neural = guarded {
                if (FaceModel.installed(app)) FaceReader(app, FaceModel.dir(app), 2, FaceModel.recognizer(app)) else null
            }
            neural.use { reader ->
                for ((index, item) in todo.withIndex()) {
                    yield()
                    if (revision != generation.value) return@withContext
                    progress.value = index to todo.size
                    if (changed && publishAt(index)) {
                        bump()
                        changed = false
                    }
                    try {
                        val bmp = if (reader == null) decodeForDetection(item) else decodePhoto(item)
                        if (bmp == null) {
                            markIndexed(item.id, fingerprint(item.modified, item.size))
                            continue
                        }
                        try {
                            val found = reader?.let { guarded { it.read(bmp) } }
                            if (found != null && reader != null) {
                                for (face in found) {
                                    val box = face.box.map { it.coerceIn(0f, 1f) }
                                    if (!validBox(box) || face.vector.any { !it.isFinite() } ||
                                        face.quality < reader.recognizer.minQuality) continue
                                    matchOrCreateCluster(item.id, face.vector, box.joinToString(","),
                                        reader.recognizer.id, reader.recognizer.samePerson)
                                    if (firstMatch) bump() else changed = true
                                    firstMatch = false
                                }
                            } else {
                                val legacy = if (reader == null) bmp else evenRgb(bmp) ?: continue
                                try {
                                    val faces = Array<FaceDetector.Face?>(4) { null }
                                    val count = FaceDetector(legacy.width, legacy.height, faces.size).findFaces(legacy, faces).coerceIn(0, faces.size)
                                    val seen = mutableListOf<Pair<Float, Float>>()
                                    for (i in 0 until count) {
                                        val face = faces[i] ?: continue

                                        val mid = PointF().also { face.getMidPoint(it) }
                                        val d = face.eyesDistance()
                                        if (!eligible(face.confidence(), d, legacy.width, legacy.height) ||
                                            duplicate(seen, mid.x, mid.y, d)) continue
                                        val (sig, box) = extractSignature(legacy, mid, d) ?: continue
                                        seen.add(mid.x to mid.y)
                                        matchOrCreateCluster(item.id, sig, box)
                                        if (firstMatch) {
                                            bump()
                                            firstMatch = false
                                        } else changed = true
                                    }
                                } finally {
                                    if (legacy !== bmp) legacy.recycle()
                                }
                            }
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                        markIndexed(item.id, fingerprint(item.modified, item.size))
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (error: Throwable) {
                        android.util.Log.w("HiddenFaces", error.javaClass.simpleName)
                    }
                }
            }
            transaction { regroup(it) }
            if (remaining(photos) == 0) saveState("done")
        } catch (ce: CancellationException) {
            throw ce
        } catch (error: Throwable) {
            android.util.Log.w("HiddenFaces", error.javaClass.simpleName)
        } finally {
            progress.value = null
            bump()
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
                ContentValues().apply { put("cover_media_id", remaining.first()); putNull("cover_box") },
                "id = ? AND cover_media_id NOT IN (SELECT media_id FROM hidden_person_media WHERE person_id=hidden_people.id)",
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

    internal fun matchOrCreateCluster(mediaId: Long, raw: FloatArray, box: String,
        model: String = "legacy", threshold: Float = .82f) {
        val sig = normalized(raw) ?: return
        val db = writableDatabase
        db.beginTransaction()
        try {
            var bestId = -1L
            var bestSim = -1f
            var centroid = sig
            var weight = 1f
            // v3 legacy rows predate model identifiers. Keep incompatible vectors separate.
            db.execSQL("CREATE TABLE IF NOT EXISTS hidden_face_models(person_id INTEGER PRIMARY KEY, model TEXT)")
            db.rawQuery("SELECT s.person_id, s.sig, s.weight FROM hidden_face_signatures s LEFT JOIN hidden_face_models m ON s.person_id=m.person_id WHERE coalesce(m.model,'legacy')=? AND length(s.sig)=CAST(? AS INTEGER)", arrayOf(model, (sig.size * 4).toString())).use { c ->
                while (c.moveToNext()) {
                    val pid = c.getLong(0)
                    val other = bytesToFloats(c.getBlob(1))
                    val sim = unitDot(sig, other)
                    if (sim > bestSim) {
                        bestSim = sim
                        bestId = pid
                        centroid = other
                        weight = c.getFloat(2)
                    }
                }
            }
            val targetId = if (bestId > 0L && bestSim >= threshold) {
                combine(db, bestId, centroid, weight, sig, 1f)
                bestId
            } else {
                val pid = db.insertOrThrow(
                    "hidden_people",
                    null,
                    ContentValues().apply {
                        putNull("name")
                        put("cover_box", box)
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
                db.execSQL("INSERT OR REPLACE INTO hidden_face_models VALUES(?,?)", arrayOf<Any>(pid, model))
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

    internal fun decodeForDetection(item: MediaItem): Bitmap? {
        val decoded = decodePhoto(item) ?: return null
        return try {
            evenRgb(decoded)
        } finally {
            decoded.recycle()
        }
    }

    internal fun decodePhoto(item: MediaItem): Bitmap? {
        fun <T> readVault(block: (InputStream) -> T): T? =
            checkNotNull(Vault.reader(item)).use { reader ->
                val stream = object : InputStream() {
                    var pos = 0L
                    override fun read(): Int {
                        val byte = ByteArray(1)
                        return if (read(byte, 0, 1) == 1) byte[0].toInt() and 255 else -1
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (len == 0) return 0
                        val n = reader.read(pos, b, off, len)
                        if (n <= 0) return -1
                        pos += n
                        return n
                    }
                }
                block(stream.buffered())
            }
        fun decode(options: BitmapFactory.Options): Bitmap? {
            if (!Vault.isVault(item)) return BitmapFactory.decodeFile(item.uri.path ?: return null, options)
            return readVault { BitmapFactory.decodeStream(it, null, options) }
        }
        val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(optsBounds)
        if (minOf(optsBounds.outWidth, optsBounds.outHeight) < 32) return null
        val longSide = maxOf(optsBounds.outWidth, optsBounds.outHeight)
        if (longSide <= 0) return null
        var sample = 1
        while (longSide / sample > 768) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = decode(opts) ?: return null
        if (minOf(raw.width, raw.height) < 32 || maxOf(raw.width, raw.height) > 1024) {
            raw.recycle()
            return null
        }
        // Skip transparent cutout stickers (mostly empty alpha) so RGB_565 black fill doesn't create bogus faces.
        if (raw.hasAlpha() && isMostlyTransparent(raw)) {
            raw.recycle()
            return null
        }
        // Match the orientation used by ImageDecoder for the cover thumbnail.
        val exif = if (item.mimeType == "image/jpeg") {
            runCatching {
                if (Vault.isVault(item)) readVault { ExifInterface(it) }
                else ExifInterface(requireNotNull(item.uri.path))
            }.getOrNull()
        } else null
        val decoded = if (exif != null && (exif.rotationDegrees != 0 || exif.isFlipped)) {
            val transform = Matrix()
            if (exif.isFlipped) transform.postScale(-1f, 1f)
            transform.postRotate(exif.rotationDegrees.toFloat())
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, transform, false).also {
                if (it !== raw) raw.recycle()
            }
        } else raw
        return decoded
    }

    internal fun evenRgb(decoded: Bitmap): Bitmap? {
        if (decoded.isRecycled) return null
        val w = decoded.width and -2
        val h = decoded.height and -2
        if (minOf(w, h) < 32) return null
        val rgb = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        android.graphics.Canvas(rgb).drawBitmap(decoded, 0f, 0f, null)
        return rgb
    }

    private fun isMostlyTransparent(bmp: Bitmap): Boolean {
        if (bmp.width <= 0 || bmp.height <= 0) return false
        var sampled = 0
        var transparent = 0
        val steps = 8
        for (y in 0 until steps) {
            val py = ((y + 0.5f) * bmp.height / steps).toInt().coerceIn(0, bmp.height - 1)
            for (x in 0 until steps) {
                val px = ((x + 0.5f) * bmp.width / steps).toInt().coerceIn(0, bmp.width - 1)
                sampled++
                if (((bmp.getPixel(px, py) ushr 24) and 0xFF) < 32) transparent++
            }
        }
        return sampled > 0 && transparent * 10 >= sampled * 4
    }

    private fun extractSignature(bmp: Bitmap, mid: PointF, eyes: Float): Pair<FloatArray, String>? {
        if (!mid.x.isFinite() || !mid.y.isFinite() || !eyes.isFinite()) return null
        val half = (eyes * 1.4f).coerceAtLeast(8f)
        val left = (mid.x - half).toInt().coerceIn(0, bmp.width - 1)
        val top = (mid.y - half).toInt().coerceIn(0, bmp.height - 1)
        val right = (mid.x + half).toInt().coerceIn(left + 1, bmp.width)
        val bottom = (mid.y + half).toInt().coerceIn(top + 1, bmp.height)
        val w = right - left
        val h = bottom - top
        if (!plausible(w, h, half)) return null
        val gray = FloatArray(64)
        val counts = IntArray(64)
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y * 8 / h) * 8 + x * 8 / w
            val c = bmp.getPixel(left + x, top + y)
            gray[i] += .299f * (c shr 16 and 255) + .587f * (c shr 8 and 255) + .114f * (c and 255)
            counts[i]++
        }
        for (i in gray.indices) gray[i] = gray[i] / counts[i]
        val box = listOf(left.toFloat()/bmp.width, top.toFloat()/bmp.height,
            right.toFloat()/bmp.width, bottom.toFloat()/bmp.height)
        return (descriptor(gray) ?: return null) to box.joinToString(",")
    }

    // Both inputs are unit vectors, as in FaceIndexer. Keep the magnitude of the
    // sum so the next update weights actual embeddings, including multiple per photo.
    private fun combine(db: SQLiteDatabase, id: Long, a: FloatArray, wa: Float, b: FloatArray, wb: Float): Pair<FloatArray, Float> {
        val sum = FloatArray(a.size) { a[it] * wa + b[it] * wb }
        val weight = norm(sum).toFloat()
        val unit = FloatArray(sum.size) { sum[it] / weight }
        db.execSQL("UPDATE hidden_face_signatures SET sig=?,weight=? WHERE person_id=?", arrayOf<Any>(floatsToBytes(unit), weight, id))
        return unit to weight
    }

    internal fun regroup(db: SQLiteDatabase, migrating: Boolean = false) {
        data class Group(val id: Long, var unit: FloatArray, var weight: Float)
        val groups = mutableMapOf<Pair<String, Int>, MutableList<Group>>()
        db.execSQL("CREATE TABLE IF NOT EXISTS hidden_face_models(person_id INTEGER PRIMARY KEY, model TEXT)")
        db.rawQuery("""SELECT p.id,s.sig,s.weight,coalesce(m.model,'legacy'),p.name,p.hidden
            FROM hidden_people p JOIN hidden_face_signatures s ON p.id=s.person_id
            LEFT JOIN hidden_face_models m ON p.id=m.person_id ORDER BY s.weight DESC,p.id""", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val unit = normalized(bytesToFloats(c.getBlob(1))) ?: continue
                if (migrating) db.execSQL("UPDATE hidden_face_signatures SET sig=? WHERE person_id=?", arrayOf<Any>(floatsToBytes(unit), id))
                if (!c.isNull(4) || c.getInt(5) != 0) continue
                groups.getOrPut(c.getString(3) to unit.size) { mutableListOf() }.add(Group(id, unit, c.getFloat(2)))
            }
        }
        for ((key, rows) in groups) {
            val threshold = when (key.first) {
                FaceModel.Fast.id -> FaceModel.Fast.sameAverage
                FaceModel.AccurateId -> .40f // lumen-ai 0.1.7, even when NPU is unavailable
                "legacy" -> .82f
                else -> continue
            }
            val kept = mutableListOf<Group>()
            for (row in rows) {
                val best = kept.maxByOrNull { unitDot(it.unit, row.unit) }
                if (best == null || unitDot(best.unit, row.unit) < threshold) {
                    kept.add(row)
                    continue
                }
                val (unit, weight) = combine(db, best.id, best.unit, best.weight, row.unit, row.weight)
                best.unit = unit
                best.weight = weight
                db.execSQL("INSERT OR IGNORE INTO hidden_person_media SELECT ?,media_id FROM hidden_person_media WHERE person_id=?", arrayOf(best.id, row.id))
                db.execSQL("DELETE FROM hidden_person_media WHERE person_id=?", arrayOf(row.id))
                db.execSQL("DELETE FROM hidden_face_models WHERE person_id=?", arrayOf(row.id))
                cleanupPerson(db, row.id)
            }
        }
    }

    private fun unitDot(a: FloatArray, b: FloatArray): Float {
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
        internal fun validBox(b: List<Float>) = b.size == 4 && b.all { it in 0f..1f } &&
            b[0] < b[2] && b[1] < b[3]

        internal fun parseBox(raw: String?): List<Float> {
            val parts = raw?.takeIf { it.length <= 128 }?.split(",") ?: return emptyList()
            return parts.map { it.toFloatOrNull() ?: return emptyList() }.takeIf(::validBox).orEmpty()
        }

        internal inline fun <T> guarded(action: () -> T): T? = try {
            action()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Throwable) {
            android.util.Log.w("HiddenIndex", failure.javaClass.simpleName)
            null
        }

        internal fun <T> groups(rows: List<Pair<HiddenPerson, T>>): Pair<List<Pair<HiddenPerson, T>>, List<Pair<HiddenPerson, T>>> {
            val unique = rows.distinctBy { it.first.id }
            val groups = unique.partition { it.first.name != null || it.first.mediaIds.size >= 2 }
            return if (groups.first.isEmpty()) unique to emptyList() else groups
        }

        internal fun eligibleForScan(item: MediaItem): Boolean =
            !item.isVideo && item.id < 0L && !item.isScreenshot && !item.name.startsWith("Screenshot_", ignoreCase = true)

        internal fun fingerprint(modified: Long, size: Long) = modified * 1000000007L + size
        internal fun needsScan(previous: Long?, modified: Long, size: Long) = previous != fingerprint(modified, size)
        internal fun publishAt(index: Int) = index > 0 && index % 25 == 0
        internal fun eligible(confidence: Float, distance: Float, width: Int, height: Int) =
            confidence >= .45f && distance >= 8f && distance <= minOf(width, height)
        internal fun plausible(width: Int, height: Int, half: Float) =
            width >= 12 && height >= 12 && width * height >= 1.5f * half * half

        internal fun duplicate(seen: List<Pair<Float, Float>>, x: Float, y: Float, d: Float) =
            seen.any { (a, b) -> (a-x)*(a-x) + (b-y)*(b-y) < .36f*d*d }

        private fun norm(v: FloatArray) = sqrt(v.sumOf { it.toDouble() * it })

        private fun normalized(v: FloatArray): FloatArray? {
            val length = norm(v)
            if (!length.isFinite() || length == 0.0) return null
            return FloatArray(v.size) { (v[it] / length).toFloat() }
        }

        internal fun descriptor(gray: FloatArray): FloatArray? {
            if (gray.size != 64 || gray.any { !it.isFinite() }) return null
            val mean = gray.average().toFloat()
            val sigma = sqrt(gray.map { (it-mean)*(it-mean) }.average()).toFloat()
            if (sigma < 1.5f) return null
            val z = FloatArray(64) { (gray[it] - mean) / sigma }
            val dx = FloatArray(64) { if (it % 8 == 7) 0f else z[it+1] - z[it] }
            val dy = FloatArray(64) { if (it >= 56) 0f else z[it+8] - z[it] }
            return normalized(z + dx + dy)
        }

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
