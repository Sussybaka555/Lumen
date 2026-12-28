package com.subhashh.lumen.data.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultPlainOrganizeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyRootMediaWithOriginsMovesAndExistingFilesSurvive() {
        val root = temp.root
        val photo = temp.newFile("a.jpg").apply { writeText("new") }
        temp.newFile("a.jpg.lumenoriginal").writeText("edit")
        val unknown = temp.newFile("b.mp4")
        val dest = temp.newFolder("Trip")
        val existing = dest.resolve("a.jpg").apply { writeText("old") }
        val notes = mutableMapOf("a.jpg" to "Pictures/.Trip/a.jpg", "Trip/a.jpg" to "Pictures/.Trip/old.jpg")
        val plan = VaultPlain.plan(root, listOf("Trip/"), notes)
        assertEquals(mapOf("Trip/" to 1), plan.counts)
        assertEquals(1, plan.withoutOrigin)
        assertTrue(photo.exists())
        val oldId = VaultPlain.plainId(photo)
        val target = dest.resolve("a (1).jpg")
        val expected = mapOf(oldId to VaultPlain.plainId(target))
        val result = VaultPlain.organize(root, plan, notes, mutableMapOf(oldId to 1), { true }) {
            assertEquals(expected, it)
        }
        assertEquals(expected, result)
        assertTrue(unknown.exists())
        assertEquals("old", existing.readText())
        assertEquals("new", target.readText())
        assertEquals("edit", dest.resolve("a (1).jpg.lumenoriginal").readText())
        assertTrue(root.resolve(".origins.tsv").readLines().contains("Trip/a (1).jpg\tPictures/.Trip/a.jpg"))
        assertTrue(VaultPlain.plan(root, listOf("Trip/"), notes).targets.isEmpty())
    }

    @Test fun failedDatabaseUpdateRollsBackRenames() {
        val photo = temp.newFile("a.jpg")
        val notes = mutableMapOf("a.jpg" to "Trip/a.jpg")
        val plan = VaultPlain.plan(temp.root, emptyList(), notes)
        val ids = mutableMapOf(VaultPlain.plainId(photo) to 1)
        val result = VaultPlain.organize(temp.root, plan, notes, ids, { temp.root.resolve(it).mkdirs() }) {
            error("database unavailable")
        }
        assertTrue(result.isEmpty())
        assertTrue(photo.exists())
        assertEquals(mapOf("a.jpg" to "Trip/a.jpg"), notes)
    }
}
