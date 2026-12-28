package com.subhashh.lumen.data.vault

import com.subhashh.lumen.data.CollectionKeys
import com.subhashh.lumen.data.HiddenFaceStore
import com.subhashh.lumen.data.MediaCollection
import com.subhashh.lumen.ui.hidden.FolderTools
import com.subhashh.lumen.ui.hidden.HiddenFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun scanGeometryAndResume() {
        for ((w, h) in listOf(400 to 500, 500 to 400)) {
            assertTrue(HiddenFaceStore.eligible(.45f, 12f, w, h))
            assertFalse(HiddenFaceStore.eligible(.44f, 32f, w, h))
            assertFalse(HiddenFaceStore.eligible(.9f, 5f, w, h))
        }
        assertTrue(HiddenFaceStore.plausible(90, 89, 44.8f))
        assertTrue(HiddenFaceStore.plausible(40, 89, 44.8f))
        assertFalse(HiddenFaceStore.plausible(7, 89, 44.8f))
        val saved = HiddenFaceStore.fingerprint(18, 300)
        assertFalse(HiddenFaceStore.needsScan(saved, 18, 300))
        assertTrue(HiddenFaceStore.needsScan(saved, 18, 301))
        assertEquals(listOf(25, 50), (0..60).filter { HiddenFaceStore.publishAt(it) })
    }

    @Test fun mergeSameNamesWithoutLosingOrigins() {
        val names = listOf("A", "B").map { temp.newFolder(it).resolve("a.jpg").apply { writeText(parentFile!!.name) } }
        val dest = temp.newFolder("C")
        val targets = names.associate { it.relativeTo(temp.root).path to "C/" }
        val notes = targets.keys.associateWith { "Pictures/$it" }.toMutableMap()
        val moves = VaultPlain.organize(temp.root, VaultPlain.OrganizePlan(targets, 0), notes,
            names.associate { VaultPlain.plainId(it) to 1 }.toMutableMap(), { true }) {}
        assertEquals(2, moves.size)
        assertEquals(setOf("A", "B"), dest.listFiles()!!.map { it.readText() }.toSet())
        assertTrue(notes.keys.all { it.startsWith("C/") })
        assertEquals(null, VaultFolders.path("../bad"))
    }

    @Test fun privateUtilitiesAndRenamedOrigins() {
        for (key in listOf(CollectionKeys.HiddenFavorites, CollectionKeys.HiddenVideos, CollectionKeys.HiddenScreenshots)) {
            assertTrue(CollectionKeys.isHidden(key))
        }
        val origins = mapOf("A/Sub/a.jpg" to "original/a.jpg", "AB/a.jpg" to "other/a.jpg")
        val updated = VaultPlain.renamedOrigins(origins, "A/", "B/")
        assertEquals(mapOf("B/Sub/a.jpg" to "original/a.jpg", "AB/a.jpg" to "other/a.jpg"), updated)
    }

    @Test fun pinSortAndProfile() {
        fun group(name: String, pin: Boolean, bytes: Long) =
            HiddenFolder(MediaCollection(name, name, null, 0, pinned = pin), false, bytes = bytes)
        val groups = listOf(group("A", false, 2), group("B", false, 9), group("Z", true, 1))
        assertEquals(listOf("Z", "B", "A"), FolderTools.sorted(groups, 3).map { it.collection.title })
        val paths = setOf("/A/", "/B/")
        val quick = QuickHideStore.Profile().updated(paths, false)
        assertEquals(paths, quick.folders)
        assertTrue(quick.updated(paths, true).folders.isEmpty())
        assertTrue(runCatching { quick.copy(movedFiles = mapOf("a" to "b")).updated(paths, true) }.isFailure)
    }

    @Test fun emptyFoldersAreReusedWithoutMintingDuplicates() {
        val empty = setOf("aniyomi/", "backdrops (2)/")
        val names = VaultPlain.Destinations(
            existing = listOf("Aniyomi/", "Backdrops/", "Backdrops (2)/"),
            origins = mapOf("Backdrops/a.jpg" to "Pictures/OtherBackdrops/a.jpg"),
            emptyFolders = empty,
        )
        assertEquals("Aniyomi/", names.folder("Pictures/Aniyomi/"))
        // Backdrops/ is occupied by a different origin, so reuse empty Backdrops (2)/ before minting (3).
        assertEquals("Backdrops (2)/", names.folder("Pictures/Backdrops/"))
        // Already claimed in the same session, so a third distinct parent with the same leaf gets Backdrops (3)/.
        assertEquals("Backdrops (3)/", names.folder("DCIM/Backdrops/"))
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class HiddenCoverTest {
    @Test fun preferredThenNewestPhotoThenVideo() {
        val media = listOf(com.subhashh.lumen.data.media(1), com.subhashh.lumen.data.media(2),
            com.subhashh.lumen.data.media(3, isVideo = true))
        fun order(id: Long) = com.subhashh.lumen.ui.hidden.coverCandidates(media, id).map { it.id }
        assertEquals(listOf(1L, 2L, 3L), order(1))
        assertEquals(listOf(2L, 1L, 3L), order(99))
    }

    @Test fun removableEmptyFoldersRespectsPinsEncryptedQuickHideAndChildren() {
        val pinned = com.subhashh.lumen.data.CollectionKeys.hiddenFolder(VaultFolders.bucketId("Pinned/"))
        val pool = listOf("EmptyA/", "Pinned/", "Encrypted/", "Quick/", "Parent/", "Parent/Child/", "NonEmpty/")
        val found = VaultFolders.removableEmptyFrom(
            pool = pool,
            allFolders = pool,
            isDirEmpty = { it != "NonEmpty/" },
            encryptedPaths = setOf("encrypted/"),
            pinnedKeys = setOf(pinned),
            protectedPaths = setOf("quick/"),
        )
        assertEquals(listOf("EmptyA/", "Parent/Child/"), found)
    }
}
