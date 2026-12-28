package com.subhashh.lumen.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class HiddenSafetyTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun privateMetadataSurvivesClearingVectorsButFollowsMovesAndRemoval() {
        HiddenIndex(context).use { index ->
            index.save("-7", "mirror, beach", "blue")
            index.save("folder", "sky", "")
            index.clear()
            index.move("-7", "-8")
            assertEquals("mirror, beach" to "blue", index.notes()["-8"])
            assertNull(index.notes()["-7"])
            index.purge(listOf(-8L))
            assertEquals(setOf("folder"), index.notes().keys)
            index.save("folder", "", "")
            assertTrue(index.notes().isEmpty())
        }
    }

    @Test fun malformed() {
        for (raw in listOf(null, "", "1,2", "x,0,1,1", "NaN,0,1,1", "0,0,0,1", "-1,0,1,1", "0,1,1,0", "0,0,2,1"))
            assertTrue(HiddenFaceStore.parseBox(raw).isEmpty())
        assertEquals(4, HiddenFaceStore.parseBox("0,0,1,1").size)
        assertNull(HiddenFaceStore.descriptor(FloatArray(64) { Float.NaN }))
        val person = HiddenPerson(1, null, setOf(-1), -1)
        assertEquals(1, HiddenFaceStore.groups(List(2) { person to Unit }).first.size)
    }

    @Test fun upgradeKeepsNamedMembershipAndRetriesMisses() {
        HiddenFaceStore(context).use { store ->
            store.createAndAssign("A", listOf(-1))
            store.writableDatabase.apply {
                execSQL("UPDATE hidden_people SET cover_box='bad'")
                execSQL("INSERT INTO hidden_indexed VALUES(-1,1),(-2,2)")
                // Recreate the pre-weight signature schema as well as the version.
                execSQL("DROP TABLE hidden_face_signatures")
                execSQL("CREATE TABLE hidden_face_signatures(person_id INTEGER PRIMARY KEY, sig BLOB NOT NULL)")
                version = 2
            }
        }
        HiddenFaceStore(context).use { store ->
            assertEquals("A", store.people().single().name)
            assertTrue(store.people().single().box.isEmpty())
            assertEquals(4, store.readableDatabase.version)
            store.readableDatabase.rawQuery("SELECT media_id FROM hidden_indexed", null).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals(-1L, it.getLong(0))
            }
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun decodeAndScan() = runBlocking {
        HiddenFaceStore(context).use { store ->
            val file = File(context.cacheDir, "test.png")
            val item = media(-1, name = file.name, mimeType = "image/png").copy(uri = Uri.fromFile(file))
            file.writeText("broken")
            assertNull(store.decodeForDetection(item))
            for (n in listOf(1, 65)) {
                val bitmap = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                assertNull(store.decodeForDetection(item))
                if (n == 65) {
                    bitmap.eraseColor(android.graphics.Color.RED)
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    val result = checkNotNull(store.decodeForDetection(item))
                    assertEquals(64, result.width)
                    assertEquals(Bitmap.Config.RGB_565, result.config)
                    result.recycle()
                }
                bitmap.recycle()
                assertNull(store.evenRgb(bitmap))
            }
            file.writeText("bad")
            store.createAndAssign("A", listOf(-1))
            val rows = List(30) { item.copy(id = -it.toLong() - 1) }
            val job = launch(Dispatchers.IO) { store.indexHidden(rows) }
            repeat(20) { assertEquals("A", store.people().single().name) }
            job.join()
            assertEquals(0, store.remaining(rows))
        }
    }
}
