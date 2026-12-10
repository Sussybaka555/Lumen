package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.Immutable

/**
 * A "stack": several device albums shown as one, in a chosen order. Nothing on disk moves — the
 * stack is only a list of MediaStore bucket ids, so deleting a stack leaves every photo alone.
 */
@Immutable
data class AlbumStack(
    val id: Long,
    val title: String,
    /** In the order the stack shows them. */
    val bucketIds: List<Long>,
)

/**
 * Stacks live in Lumen's own database, like [CaptionStore]: the app has no Room, and a stack is
 * a handful of rows, so plain SQLite is plenty. Calls block; use Dispatchers.IO.
 */
class AlbumStackStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "album-stacks.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE stacks (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "title TEXT NOT NULL, " +
                "position INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE stack_albums (" +
                "stack_id INTEGER NOT NULL, " +
                "bucket_id INTEGER NOT NULL, " +
                "position INTEGER NOT NULL, " +
                "PRIMARY KEY (stack_id, bucket_id))",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** Every stack, in the order they were made. Stacks whose albums are all gone are dropped. */
    fun all(): List<AlbumStack> {
        val albums = HashMap<Long, MutableList<Long>>()
        readableDatabase.query(
            "stack_albums",
            arrayOf("stack_id", "bucket_id"),
            null,
            null,
            null,
            null,
            "stack_id ASC, position ASC",
        ).use { c ->
            while (c.moveToNext()) albums.getOrPut(c.getLong(0)) { ArrayList() }.add(c.getLong(1))
        }
        val out = ArrayList<AlbumStack>()
        val empty = ArrayList<Long>()
        readableDatabase.query("stacks", arrayOf("id", "title"), null, null, null, null, "position ASC, id ASC")
            .use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val ids = albums[id]?.toList().orEmpty()
                    // An empty stack is a stack nobody can open, so forget it. After the cursor
                    // closes: deleting rows under it upsets it.
                    if (ids.isEmpty()) empty.add(id)
                    else out.add(AlbumStack(id, c.getString(1), ids))
                }
            }
        empty.forEach(::dissolve)
        return out
    }

    fun create(title: String, bucketIds: List<Long>): AlbumStack? {
        val ids = bucketIds.distinct()
        if (ids.isEmpty()) return null
        val name = clean(title)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val position = scalar(db, "SELECT IFNULL(MAX(position), -1) + 1 FROM stacks")
            val row = ContentValues().apply {
                put("title", name)
                put("position", position)
            }
            val id = db.insertOrThrow("stacks", null, row)
            writeAlbums(db, id, ids, 0)
            db.setTransactionSuccessful()
            return AlbumStack(id, name, ids)
        } finally {
            db.endTransaction()
        }
    }

    fun rename(id: Long, title: String) {
        writableDatabase.update("stacks", ContentValues().apply { put("title", clean(title)) }, "id = ?", arrayOf(id.toString()))
    }

    /** Adds albums to the end of the stack, skipping ones it already shows. Null when it is gone. */
    fun addAlbums(id: Long, bucketIds: Collection<Long>): AlbumStack? {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = albumsOf(db, id) ?: return null
            val fresh = bucketIds.distinct().filterNot { it in current }
            if (fresh.isEmpty()) return stackOf(db, id)
            val position = scalar(db, "SELECT IFNULL(MAX(position), -1) + 1 FROM stack_albums WHERE stack_id = $id")
            writeAlbums(db, id, fresh, position)
            db.setTransactionSuccessful()
            return stackOf(db, id)
        } finally {
            db.endTransaction()
        }
    }

    /** Replaces what the stack shows, in this order. Null when the stack is gone or left empty. */
    fun setAlbums(id: Long, bucketIds: Collection<Long>): AlbumStack? {
        val ids = bucketIds.distinct()
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (!exists(db, id)) return null
            if (ids.isEmpty()) {
                dissolve(id)
                return null
            }
            db.delete("stack_albums", "stack_id = ?", arrayOf(id.toString()))
            writeAlbums(db, id, ids, 0)
            db.setTransactionSuccessful()
            return stackOf(db, id)
        } finally {
            db.endTransaction()
        }
    }

    /** Takes one album out; the stack goes with the last one. Null when the stack is gone. */
    fun removeAlbum(id: Long, bucketId: Long): AlbumStack? {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("stack_albums", "stack_id = ? AND bucket_id = ?", arrayOf(id.toString(), bucketId.toString()))
            if (albumsOf(db, id).isNullOrEmpty()) {
                dissolve(id)
                return null
            }
            db.setTransactionSuccessful()
            return stackOf(db, id)
        } finally {
            db.endTransaction()
        }
    }

    fun dissolve(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("stack_albums", "stack_id = ?", arrayOf(id.toString()))
            db.delete("stacks", "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** The stacks an album belongs to, so a long-press can offer to take it out again. */
    fun stacksFor(bucketId: Long): List<AlbumStack> {
        val ids = HashSet<Long>()
        readableDatabase.query(
            "stack_albums",
            arrayOf("stack_id"),
            "bucket_id = ?",
            arrayOf(bucketId.toString()),
            null,
            null,
            null,
        ).use { c -> while (c.moveToNext()) ids.add(c.getLong(0)) }
        return if (ids.isEmpty()) emptyList() else all().filter { it.id in ids }
    }

    private fun albumsOf(db: SQLiteDatabase, id: Long): List<Long>? {
        if (!exists(db, id)) return null
        val out = ArrayList<Long>()
        db.query("stack_albums", arrayOf("bucket_id"), "stack_id = ?", arrayOf(id.toString()), null, null, "position ASC")
            .use { c -> while (c.moveToNext()) out.add(c.getLong(0)) }
        return out
    }

    private fun stackOf(db: SQLiteDatabase, id: Long): AlbumStack? {
        val ids = albumsOf(db, id) ?: return null
        db.query("stacks", arrayOf("title"), "id = ?", arrayOf(id.toString()), null, null, null).use { c ->
            if (!c.moveToNext()) return null
            return AlbumStack(id, c.getString(0), ids)
        }
    }

    private fun exists(db: SQLiteDatabase, id: Long): Boolean =
        db.query("stacks", arrayOf("id"), "id = ?", arrayOf(id.toString()), null, null, null).use { it.moveToNext() }

    private fun writeAlbums(db: SQLiteDatabase, id: Long, bucketIds: List<Long>, from: Int) {
        bucketIds.forEachIndexed { i, bucketId ->
            val row = ContentValues().apply {
                put("stack_id", id)
                put("bucket_id", bucketId)
                put("position", from + i)
            }
            db.insertWithOnConflict("stack_albums", null, row, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    private fun scalar(db: SQLiteDatabase, sql: String): Int =
        db.rawQuery(sql, null).use { if (it.moveToNext()) it.getInt(0) else 0 }

    /** A stack always needs a name someone can read, even if the field was left empty. */
    private fun clean(title: String): String = title.trim().ifEmpty { FallbackTitle }

    companion object {
        private const val FallbackTitle = "Stack"

        @Volatile
        private var shared: AlbumStackStore? = null

        fun of(context: Context): AlbumStackStore =
            shared ?: synchronized(this) {
                shared ?: AlbumStackStore(context.applicationContext).also { shared = it }
            }
    }
}
