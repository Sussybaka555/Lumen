package com.subhashh.lumen.data.vault

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class QuickHideStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun journalAndPartialFailure() {
        val store = QuickHideStore(temp.root)
        val first = temp.newFile("a.jpg")
        val absent = File(temp.root, "b.jpg")
        val moves = mutableMapOf(first.path to "Trip/a.jpg", absent.path to "Trip/b.jpg")
        val profile = QuickHideStore.Profile(setOf("Trip/"), moves)
        store.save(profile)
        File(temp.root, "quick_hide.json.tmp").writeText("{")
        assertEquals(profile, store.read())
        assertEquals(1, QuickHideStore.reconcile(moves, listOf(first, absent), temp.root))
        store.save(profile)
        assertEquals(mapOf(first.path to "Trip/a.jpg"), store.read().movedFiles)
        assertFalse(File(temp.root, "quick_hide.json.tmp").exists())
    }

    @Test fun guardMissingAndCollision() {
        assertFalse(QuickHideStore.allowed(true))
        assertTrue(QuickHideStore.allowed(false))
        assertTrue(QuickHideStore.media(temp.root, File(temp.root, "missing")).isEmpty())
        val existing = temp.newFile("pic.jpg")
        temp.newFile("pic (1).jpg")
        assertEquals("pic (2).jpg", VaultPlain.unique(existing).name)
    }
}
