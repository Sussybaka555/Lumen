package com.subhashh.lumen.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.provider.MediaStore
import android.util.Log
import com.subhashh.lumen.ai.MediaRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Lumen AI's index survives MediaStore forgetting it: the search vectors, the text read out of a
 * photo and the faces found in it are kept for a photo whose row goes away, and handed to the new
 * row when the same file comes back under a new id.
 *
 * Android can do that to a whole library at once: a gallery app reinstalled, a restore that puts
 * files back in a new order, a manufacturer's tool that rescans storage. The files are the same
 * photos, byte for byte, but every `_ID` is new, and an index that followed ids alone would throw
 * away days of reading (and the battery it took) and start again.
 *
 * What is kept is a shadow of the library in [FileName]: one line per photo, with the names and
 * the size and the `DATE_MODIFIED` it had, and the day it was first missed once MediaStore loses
 * it. That line stands in for the photo — [library] adds a [MediaRef] for it — so the indexers see
 * it as still there: its rows are not removed, and it is not read again (its `modified` is the
 * one they stored). Once a photo has been gone [KeepDays] days it is dropped, and its rows go with
 * it on the next pass, as a photo the user really deleted should.
 *
 * A new id is matched to a lost one by folder, name, size and `DATE_MODIFIED`: the same file seen
 * again. The index rows are moved to the new id in one transaction, the stores' own `modified`
 * left as they are, so the photo is not read a second time either.
 */
internal object AiIndexRetention {
    private const val Tag = "LumenRetain"
    private const val FileName = "ai-library.tsv"
    private const val SearchDir = "search"
    private const val Day = 24L * 60 * 60 * 1000

    /** A photo MediaStore lost keeps its index this long: a phone can be idle for weeks. */
    private const val KeepDays = 30L

    /** One at a time: the index passes run in parallel, and this file is read and written whole. */
    private val lock = Any()

    /**
     * The library as Lumen AI should see it: [visible] (the user's photos, no Hidden, no excluded
     * folders) plus a stand-in for every photo inside [all] that MediaStore no longer lists but
     * that was listed before. An excluded folder is never kept, so un-excluding it starts clean.
     */
    suspend fun library(
        context: Context,
        all: List<MediaItem>,
        visible: List<MediaItem>,
        exclusions: Exclusions,
    ): List<MediaRef> =
        withContext(Dispatchers.IO) {
            try {
                retain(context, all, visible, exclusions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Never in the way of indexing: without the shadow, the library is just what
                // MediaStore says.
                Log.w(Tag, "Couldn't keep the index of photos MediaStore lost", e)
                visible.map { it.toRef() }
            }
        }

    private fun retain(
        context: Context,
        all: List<MediaItem>,
        visible: List<MediaItem>,
        exclusions: Exclusions,
    ): List<MediaRef> = synchronized(lock) {
        val safeAll = all.filter { it.id > 0L && !it.relativePath.contains(".LumenAltVault", ignoreCase = true) && !it.relativePath.contains(".LumenVault", ignoreCase = true) }
        val safeVisible = visible.filter { it.id > 0L && !it.relativePath.contains(".LumenAltVault", ignoreCase = true) && !it.relativePath.contains(".LumenVault", ignoreCase = true) }
        val file = File(context.noBackupFilesDir, FileName)
        val was = read(file)
        val now = System.currentTimeMillis()
        val next = LinkedHashMap<Long, Row>(was.size + safeAll.size)
        val here = HashSet<Long>(safeAll.size)
        for (item in safeAll) here += item.id
        // A photo that left MediaStore: a stand-in from now on, from the day it was first missed.
        // One in a folder that's excluded now is dropped: the user asked for it to be forgotten.
        for ((id, row) in was) {
            if (id <= 0L || row.relativePath.contains(".LumenAltVault", ignoreCase = true) || row.relativePath.contains(".LumenVault", ignoreCase = true)) continue
            if (id in here) continue
            if (exclusions.covers(row.relativePath)) continue
            next[id] = if (row.seenAt == 0L) row.copy(seenAt = now) else row
        }
        // Everything still there, written afresh: a name, a size or an edit can have changed.
        for (item in safeAll) if (!exclusions.covers(item)) next[item.id] = row(item, 0L)
        // A lost photo whose file came back under a new id: its index moves along with it.
        val lost = next.values.filter { it.seenAt != 0L }
        if (lost.isNotEmpty()) {
            // Only files the user can have: an empty name or size can't tell two photos apart.
            val byPrint = HashMap<String, MediaItem>()
            for (item in safeVisible) if (item.name.isNotEmpty() && item.size > 0) byPrint[print(item)] = item
            for (ghost in lost) {
                val item = byPrint.remove(print(ghost)) ?: continue
                move(context, ghost.id, item.id)
                next.remove(ghost.id)
            }
        }
        // A photo gone this long is one the user deleted: its index goes with it, on this pass.
        val tooOld = now - KeepDays * Day
        next.values.removeIf { it.seenAt != 0L && it.seenAt < tooOld }
        if (next != was) write(file, next.values)
        safeVisible.map { it.toRef() } + next.values.filter { it.seenAt != 0L }.map { it.ref() }
    }

    /** The same folder, name, size and `DATE_MODIFIED`: one file, whatever id it has today. */
    private fun print(item: MediaItem) = print(item.relativePath, item.name, item.size, item.modified)

    private fun print(row: Row) = print(row.relativePath, row.name, row.size, row.modified)

    private fun print(relativePath: String, name: String, size: Long, modified: Long) = "$relativePath\t$name\t$size\t$modified"

    private fun row(item: MediaItem, seenAt: Long): Row {
        val ref = item.toRef()
        return Row(
            id = item.id,
            // What the stores were told this photo is: kept, so a stand-in carries the same value.
            refModified = ref.modified,
            modified = item.modified,
            takenAt = item.takenAt,
            mimeType = item.mimeType,
            isVideo = item.isVideo,
            durationMs = item.durationMs,
            name = item.name,
            relativePath = item.relativePath,
            size = item.size,
            seenAt = seenAt,
        )
    }

    /** A row for a photo MediaStore no longer lists: its id, and the uri it would have. */
    private fun Row.ref(): MediaRef = MediaRef(
        id = id,
        uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), id),
        mimeType = mimeType,
        isVideo = isVideo,
        takenAt = takenAt,
        durationMs = durationMs,
        modified = refModified,
        name = name,
    )

    // ---------- The index rows ----------

    /** Hands every row the stores keep for [from] to [to], in each store that has it. */
    private fun move(context: Context, from: Long, to: Long) {
        val files = File(context.noBackupFilesDir, SearchDir).listFiles() ?: return
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".db")) continue
            try {
                move(file, from, to)
            } catch (e: Throwable) {
                // Busy, or a store this version doesn't know: the photo is read again, no harm.
                Log.w(Tag, "Couldn't move ${file.name} from $from to $to", e)
            }
        }
    }

    private fun move(file: File, from: Long, to: Long) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            // Another process (a job of Lumen AI's) can have a write in flight: wait for it.
            db.execSQL("PRAGMA busy_timeout = 5000")
            db.beginTransaction()
            try {
                for (table in tables(db)) {
                    if (table.startsWith("sqlite_")) continue
                    try {
                        val columns = columns(db, table)
                        if ("media_id" !in columns) {
                            // Text is found by row-id (docid), not a column of its own.
                            if (table == "texts") moveText(db, from, to)
                            continue
                        }
                        if (!has(db, table, from)) continue
                        // The new id can have rows already (this file, read since): they go first,
                        // so the row moving over doesn't hit a primary key.
                        db.delete(table, "media_id = ?", arrayOf(to.toString()))
                        db.update(table, ContentValues().apply { put("media_id", to) }, "media_id = ?", arrayOf(from.toString()))
                    } catch (e: Throwable) {
                        Log.w(Tag, "Couldn't move $table in ${file.name}", e)
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun moveText(db: SQLiteDatabase, from: Long, to: Long) {
        val body = db.rawQuery("SELECT body FROM texts WHERE docid = ?", arrayOf(from.toString())).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: return
        db.delete("texts", "docid = ? OR docid = ?", arrayOf(to.toString(), from.toString()))
        db.insert("texts", null, ContentValues().apply {
            put("docid", to)
            put("body", body)
        })
    }

    /** Tables a store made; the FTS one's shadow tables have no ids of their own and are skipped. */
    private fun tables(db: SQLiteDatabase): List<String> =
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }

    private fun columns(db: SQLiteDatabase, table: String): List<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(1)) }
        }

    private fun has(db: SQLiteDatabase, table: String, id: Long): Boolean =
        db.rawQuery("SELECT 1 FROM $table WHERE media_id = ? LIMIT 1", arrayOf(id.toString())).use { it.moveToFirst() }

    // ---------- The file ----------

    private fun read(file: File): Map<Long, Row> {
        if (!file.isFile) return emptyMap()
        val rows = LinkedHashMap<Long, Row>()
        try {
            file.forEachLine { line ->
                if (line.isEmpty()) return@forEachLine
                val row = Row.of(line) ?: return@forEachLine
                rows[row.id] = row
            }
        } catch (e: Throwable) {
            // A half-written file from a killed process: the photos are read again, no harm.
            Log.w(Tag, "Couldn't read $FileName", e)
            return emptyMap()
        }
        return rows
    }

    private fun write(file: File, rows: Collection<Row>) {
        val temp = File(file.parentFile, "$FileName.tmp")
        try {
            temp.bufferedWriter().use { out ->
                for (row in rows) out.write(row.line().toString() + "\n")
            }
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) temp.delete()
            }
        } catch (e: Throwable) {
            Log.w(Tag, "Couldn't write $FileName", e)
            temp.delete()
        }
    }

    /** One photo, as MediaStore listed it: ten columns, and the day it was first missed (0: today). */
    private data class Row(
        val id: Long,
        /** The `modified` the stores were given (JPEG XL files carry one more than MediaStore's). */
        val refModified: Long,
        val modified: Long,
        val takenAt: Long,
        val mimeType: String,
        val isVideo: Boolean,
        val durationMs: Long,
        val name: String,
        val relativePath: String,
        val size: Long,
        val seenAt: Long,
    ) {
        /** Tabs and newlines can't be in the file: a name never has them either. */
        private fun String.plain() = replace('\t', ' ').replace('\n', ' ')

        fun line(): CharSequence = listOf(
            id, refModified, modified, takenAt, mimeType, isVideo, durationMs,
            name.plain(), relativePath.plain(), size, seenAt,
        ).joinToString("\t")

        companion object {
            fun of(line: String): Row? {
                val f = line.split('\t')
                if (f.size != 11) return null
                return Row(
                    id = f[0].toLongOrNull() ?: return null,
                    refModified = f[1].toLongOrNull() ?: return null,
                    modified = f[2].toLongOrNull() ?: return null,
                    takenAt = f[3].toLongOrNull() ?: return null,
                    mimeType = f[4],
                    isVideo = f[5] == "true",
                    durationMs = f[6].toLongOrNull() ?: return null,
                    name = f[7],
                    relativePath = f[8],
                    size = f[9].toLongOrNull() ?: return null,
                    seenAt = f[10].toLongOrNull() ?: return null,
                )
            }
        }
    }
}
