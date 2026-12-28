package com.subhashh.lumen.data

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class HiddenFaceStoreTest {
    @Test fun scaledAndShiftedFacesClusterButDistinctFacesStaySeparate() {
        HiddenFaceStore(RuntimeEnvironment.getApplication()).use { store ->
            store.matchOrCreateCluster(-1L, floatArrayOf(.01f, 0f), "")
            store.matchOrCreateCluster(-2L, floatArrayOf(.02f, 0f), "")
            store.matchOrCreateCluster(-3L, floatArrayOf(10f, 1f), "")
            store.matchOrCreateCluster(-4L, floatArrayOf(0f, 100f), "")
            assertEquals(setOf(setOf(-1L, -2L, -3L), setOf(-4L)), store.people().map { it.mediaIds }.toSet())
        }
    }

    @Test fun postScanMergesSplitGroupsAndPreservesLabels() {
        HiddenFaceStore(RuntimeEnvironment.getApplication()).use { store ->
            for (i in 1..3) store.matchOrCreateCluster(-i.toLong(), floatArrayOf(1f, i * .1f), "", threshold = .9999f)
            assertEquals(3, store.people().size)
            store.rename(store.people().single { -3L in it.mediaIds }.id, "A")
            store.regroup(store.writableDatabase)
            assertEquals(setOf(-1L, -2L), store.people().single { it.name == null }.mediaIds)
            assertEquals(setOf(-3L), store.people().single { it.name == "A" }.mediaIds)
        }
    }

    @Test fun migrateAndManage() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.openOrCreateDatabase("hidden_faces.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE hidden_people(id INTEGER PRIMARY KEY, name TEXT, cover_media_id INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE hidden_person_media(person_id INTEGER, media_id INTEGER, PRIMARY KEY(person_id,media_id))")
            db.execSQL("CREATE TABLE hidden_face_signatures(person_id INTEGER PRIMARY KEY, sig BLOB)")
            db.execSQL("CREATE TABLE hidden_indexed(media_id INTEGER PRIMARY KEY, modified INTEGER)")
            db.execSQL("INSERT INTO hidden_people VALUES(1,NULL,-1)")
            db.execSQL("INSERT INTO hidden_person_media VALUES(1,-1)")
            db.execSQL("INSERT INTO hidden_face_signatures VALUES(1,zeroblob(192))")
            db.execSQL("INSERT INTO hidden_indexed VALUES(-1,1)")
            db.version = 1
        }
        val store = HiddenFaceStore.of(context)
        assertTrue(store.people().isEmpty())
        assertEquals(4, store.readableDatabase.version)
        for (table in listOf("hidden_indexed", "hidden_face_signatures", "hidden_people", "hidden_person_media")) {
            store.readableDatabase.rawQuery("SELECT * FROM $table", null).use { assertEquals(0, it.count) }
        }
        val a = store.createAndAssign("A", listOf(-1L, -2L))
        val b = store.createAndAssign("B", listOf(-2L, -3L))
        store.merge(a, b)
        assertEquals(3, store.people().single().mediaIds.size)
        store.purgeMedia(listOf(-2L, -3L))
        assertEquals(-1L, store.people().single().coverMediaId)
        store.hide(b)
        assertTrue(store.people().isEmpty())
        store.purgeMedia(listOf(-1L))
        store.readableDatabase.rawQuery("SELECT * FROM hidden_people", null).use { assertEquals(0, it.count) }
        store.createAndAssign("C", listOf(-4L))
        runBlocking { store.reset() }
        assertTrue(store.people().isEmpty())
    }

    @Test fun singletonsAreVisibleWithoutExpandingOther() {
        val rows = listOf(-1L, -2L).map { HiddenPerson(it, null, setOf(it), it) to Unit }
        val (visible, other) = HiddenFaceStore.groups(rows)
        assertEquals(rows, visible)
        assertTrue(other.isEmpty())
    }

    @Test fun eligibleForScanSkipsVideosPositiveIdsAndExactScreenshots() {
        assertTrue(HiddenFaceStore.eligibleForScan(media(-1, relativePath = "Trip/", name = "IMG_1.jpg")))
        assertFalse(HiddenFaceStore.eligibleForScan(media(-2, relativePath = "Trip/", name = "VID_1.mp4", isVideo = true)))
        assertFalse(HiddenFaceStore.eligibleForScan(media(1, relativePath = "Trip/", name = "IMG_1.jpg")))
        assertFalse(HiddenFaceStore.eligibleForScan(media(-3, relativePath = "Screenshots/", name = "a.png")))
        assertFalse(HiddenFaceStore.eligibleForScan(media(-4, relativePath = "Trip/", name = "Screenshot_20250101.png")))
    }

    @Test fun descriptorAndSpacing() {
        val seen = listOf(20f to 30f)
        assertTrue(HiddenFaceStore.duplicate(seen, 25f, 35f, 18f))
        assertFalse(HiddenFaceStore.duplicate(seen, 40f, 30f, 18f))
        val a = HiddenFaceStore.descriptor(FloatArray(64) { it.toFloat() })!!
        fun similarity(values: FloatArray): Double {
            val b = HiddenFaceStore.descriptor(values)!!
            return a.indices.sumOf { (a[it] * b[it]).toDouble() }
        }
        assertTrue(similarity(FloatArray(64) { 2f * it + 25f }) > .99)
        assertTrue(similarity(FloatArray(64) { (it % 8 * 8).toFloat() }) < .82)
    }
}
