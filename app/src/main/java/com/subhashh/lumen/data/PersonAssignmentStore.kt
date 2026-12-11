package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A named person cluster created manually from the visible library's Assign to Person flow. */
data class CustomPerson(
    val id: Long,
    val name: String,
    val mediaIds: Set<Long>,
    val coverMediaId: Long,
)

/**
 * Manual person assignments and removals for the visible library. Kept separate from Hidden so
 * visible people and hidden people never mix. Negative IDs identify custom people created here;
 * positive IDs refer to [com.subhashh.lumen.ai.Person.id] from FaceStore.
 */
class PersonAssignmentStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "person_assignments.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE custom_people(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                cover_media_id INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE person_additions(
                person_id INTEGER NOT NULL,
                media_id INTEGER NOT NULL,
                PRIMARY KEY (person_id, media_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE person_removals(
                person_id INTEGER NOT NULL,
                media_id INTEGER NOT NULL,
                PRIMARY KEY (person_id, media_id)
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun assign(personId: Long, mediaIds: Collection<Long>) {
        val ids = mediaIds.filter { it > 0L }.distinct()
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (mediaId in ids) {
                db.delete("person_removals", "person_id = ? AND media_id = ?", arrayOf(personId.toString(), mediaId.toString()))
                db.insertWithOnConflict(
                    "person_additions",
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
        val ids = mediaIds.filter { it > 0L }.distinct()
        if (clean.isEmpty() || ids.isEmpty()) return 0L
        val db = writableDatabase
        var personId = 0L
        db.beginTransaction()
        try {
            val rowId = db.insertOrThrow(
                "custom_people",
                null,
                ContentValues().apply {
                    put("name", clean)
                    put("cover_media_id", ids.first())
                },
            )
            personId = -rowId
            for (mediaId in ids) {
                db.insertWithOnConflict(
                    "person_additions",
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
                db.delete("person_additions", "person_id = ? AND media_id = ?", arrayOf(personId.toString(), mediaId.toString()))
                if (personId > 0L) {
                    db.insertWithOnConflict(
                        "person_removals",
                        null,
                        ContentValues().apply {
                            put("person_id", personId)
                            put("media_id", mediaId)
                        },
                        SQLiteDatabase.CONFLICT_IGNORE,
                    )
                }
            }
            if (personId < 0L) {
                val remaining = queryMediaIds(db, personId)
                if (remaining.isEmpty()) {
                    db.delete("custom_people", "id = ?", arrayOf((-personId).toString()))
                } else {
                    db.update(
                        "custom_people",
                        ContentValues().apply { put("cover_media_id", remaining.first()) },
                        "id = ?",
                        arrayOf((-personId).toString()),
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
    }

    fun renameCustom(personId: Long, name: String) {
        if (personId >= 0L) return
        val clean = name.trim()
        if (clean.isEmpty()) return
        writableDatabase.update(
            "custom_people",
            ContentValues().apply { put("name", clean) },
            "id = ?",
            arrayOf((-personId).toString()),
        )
        bump()
    }

    fun additions(): Map<Long, Set<Long>> = queryPairs("person_additions")

    fun removals(): Map<Long, Set<Long>> = queryPairs("person_removals")

    fun customPeople(validIds: Set<Long>? = null): List<CustomPerson> {
        val adds = additions()
        val out = ArrayList<CustomPerson>()
        readableDatabase.rawQuery("SELECT id, name, cover_media_id FROM custom_people ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) {
                val id = -c.getLong(0)
                val name = c.getString(1)
                val rawCover = c.getLong(2)
                val members = adds[id].orEmpty().let { m -> if (validIds == null) m else m.filterTo(HashSet()) { it in validIds } }
                if (members.isEmpty()) continue
                val cover = if (rawCover in members) rawCover else members.first()
                out.add(CustomPerson(id = id, name = name, mediaIds = members, coverMediaId = cover))
            }
        }
        return out
    }

    private fun queryPairs(table: String): Map<Long, Set<Long>> {
        val out = HashMap<Long, HashSet<Long>>()
        readableDatabase.rawQuery("SELECT person_id, media_id FROM $table", null).use { c ->
            while (c.moveToNext()) {
                out.getOrPut(c.getLong(0)) { HashSet() }.add(c.getLong(1))
            }
        }
        return out
    }

    private fun queryMediaIds(db: SQLiteDatabase, personId: Long): List<Long> {
        val out = ArrayList<Long>()
        db.rawQuery("SELECT media_id FROM person_additions WHERE person_id = ?", arrayOf(personId.toString())).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0))
        }
        return out
    }

    private fun bump() {
        _changes.value += 1
    }

    companion object {
        @Volatile
        private var instance: PersonAssignmentStore? = null
        private val _changes = MutableStateFlow(0)
        val changes: StateFlow<Int> get() = _changes

        fun of(context: Context): PersonAssignmentStore =
            instance ?: synchronized(this) {
                instance ?: PersonAssignmentStore(context).also { instance = it }
            }
    }
}
