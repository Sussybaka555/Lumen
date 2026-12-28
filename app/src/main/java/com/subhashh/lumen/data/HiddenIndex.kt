package com.subhashh.lumen.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.subhashh.lumen.ai.ModelDownloads
import com.subhashh.lumen.ai.OcrModel
import com.subhashh.lumen.ai.Npu
import com.subhashh.lumen.ai.OnnxEmbedder
import com.subhashh.lumen.ai.TextReader
import com.subhashh.lumen.data.HiddenFaceStore.Companion.guarded
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import java.nio.ByteBuffer
import java.io.File

/** Only called from unlocked UI jobs. No MediaRef, shared model sessions or library index. */
internal class HiddenIndex(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val db = SQLiteDatabase.openOrCreateDatabase(File(app.noBackupFilesDir, "hidden_smart.db"), null)
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS notes(k TEXT PRIMARY KEY, tags TEXT, note TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS photos(id INTEGER PRIMARY KEY, stamp INTEGER, model TEXT, vector BLOB, words TEXT)")
    }
    override fun close() = db.close()
    fun clear() = db.execSQL("DELETE FROM photos")
    fun save(key: String, tags: String, note: String) {
        if (tags.isBlank() && note.isBlank()) db.delete("notes", "k=?", arrayOf(key))
        else db.execSQL("INSERT OR REPLACE INTO notes VALUES(?,?,?)", arrayOf(key, tags.trim(), note.trim()))
    }
    fun notes() = buildMap<String, Pair<String, String>> {
        db.rawQuery("SELECT k,tags,note FROM notes", null).use {
            while (it.moveToNext()) put(it.getString(0), it.getString(1) to it.getString(2))
        }
    }
    fun purge(ids: Collection<Long>) {
        for (id in ids) {
            db.delete("photos", "id=?", arrayOf(id.toString()))
            db.delete("notes", "k=?", arrayOf(id.toString()))
        }
    }
    fun move(from: String, to: String) {
        db.execSQL("UPDATE OR REPLACE notes SET k=? WHERE k=?", arrayOf(to, from))
        db.execSQL("UPDATE OR REPLACE photos SET id=? WHERE id=?", arrayOf(to, from))
    }

    private fun completedIds(items: List<MediaItem>): Set<Long> {
        val stamps = items.associate { it.id to HiddenFaceStore.fingerprint(it.modified, it.size) }
        val model = ModelDownloads.installed(app)
        val ocr = OcrModel.installed(app)
        val saved = HashSet<Long>()
        db.rawQuery("SELECT id,stamp,model,vector IS NOT NULL,words IS NOT NULL FROM photos", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (stamps[id] != c.getLong(1) || (ocr && c.getInt(4) == 0)) continue
                if (model != null && (c.getString(2) != model.id || c.getInt(3) == 0)) continue
                saved.add(id)
            }
        }
        return saved
    }

    fun completed(items: List<MediaItem>) = completedIds(items.filter { it.id < 0 && !it.isVideo }).size

    suspend fun scan(items: List<MediaItem>, progress: (Int, Int) -> Unit): Int {
        val photos = items.filter { it.id < 0 && !it.isVideo }
        val model = ModelDownloads.installed(app)
        val ocr = OcrModel.installed(app)
        if (model == null && !ocr) return -1
        val saved = completedIds(photos)
        val pending = photos.filterNot { it.id in saved }
        progress(saved.size, photos.size)
        if (pending.isEmpty()) return 0
        var failed = 0
        guarded { model?.let { OnnxEmbedder(it.dir(app), it.spec, 2, npu = if (File(it.dir(app), it.spec.visualFile).isFile) null else Npu.searchModel(app, it)) } }.use { encoder ->
            guarded { if (ocr) TextReader(OcrModel.dir(app), OcrModel.recFile(app), 2, npu = Npu.textDetector(app)) else null }.use { reader ->
                for ((i, item) in pending.withIndex()) {
                    yield()
                    val stamp = HiddenFaceStore.fingerprint(item.modified, item.size)
                    val ok = guarded {
                        var words: String? = null
                        var vector: ByteArray? = null
                        var key: String? = null
                        db.rawQuery("SELECT model,vector,words FROM photos WHERE id=? AND stamp=?",
                            arrayOf(item.id.toString(), stamp.toString())).use { c ->
                            if (c.moveToFirst()) {
                                key = c.getString(0)
                                vector = c.getBlob(1)
                                words = c.getString(2)
                            }
                        }
                        fun complete() = (!ocr || words != null) && (model == null || (key == model.id && vector != null))
                        if (!complete()) {
                            val bitmap = HiddenFaceStore.of(app).decodePhoto(item) ?: return@guarded false
                            try {
                                if (words == null) words = guarded { reader?.read(bitmap)?.joinToString(" ")?.take(32000) }
                                currentCoroutineContext().ensureActive()
                                if (encoder != null && (key != model?.id || vector == null)) {
                                    guarded { encoder.embedImage(bitmap) }?.let { v ->
                                        vector = ByteBuffer.allocate(v.size * 4).apply { v.forEach { putFloat(it) } }.array()
                                        key = model?.id
                                    }
                                }
                                currentCoroutineContext().ensureActive()
                                db.execSQL("INSERT OR REPLACE INTO photos VALUES(?,?,?,?,?)", arrayOf<Any?>(item.id, stamp, key, vector, words))
                            } finally { bitmap.recycle() }
                        }
                        complete()
                    }
                    if (ok != true) failed++
                    progress(saved.size + i + 1, photos.size)
                }
            }
        }
        return failed
    }

    suspend fun matches(query: String, items: List<MediaItem>): List<Long> {
        val stamps = items.associate { it.id to HiddenFaceStore.fingerprint(it.modified, it.size) }
        val exact = mutableListOf<Long>()
        val scores = mutableListOf<Pair<Long, Float>>()
        val model = ModelDownloads.installed(app)
        val embedding by lazy {
            guarded { model?.let { OnnxEmbedder(it.dir(app), it.spec, 2).use { e -> e.embedText(query) } } }
        }
        db.rawQuery("SELECT id,stamp,model,vector,words FROM photos", null).use { c ->
            while (c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = c.getLong(0)
                if (stamps[id] != c.getLong(1)) continue
                if (c.getString(4)?.contains(query, ignoreCase = true) == true) exact.add(id)
                else if (model != null && c.getString(2) == model.id && !c.isNull(3)) {
                    val q = embedding ?: continue
                    val bytes = ByteBuffer.wrap(c.getBlob(3))
                    if (bytes.remaining() != q.size * 4) continue
                    var score = 0f
                    for (f in q) score += f * bytes.float
                    if (score.isFinite()) scores.add(id to score)
                }
            }
        }
        val ranked = scores.sortedByDescending { it.second }
        if (ranked.isEmpty()) return exact
        val cutoff = (ranked.first().second + ranked[ranked.size / 2].second) / 2
        return exact + ranked.takeWhile { it.second >= cutoff }.take(50).map { it.first }
    }
}
