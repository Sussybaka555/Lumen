package com.subhashh.lumen.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * What Lumen AI is shown when MediaStore loses a photo: kept for a month, given back to the same
 * file under a new id, and never kept for a folder the user excluded.
 */
@RunWith(RobolectricTestRunner::class)
class AiIndexRetentionTest {

    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun clean() {
        // Robolectric gives each test its own app, but the shadow is a plain file: start empty.
        context.noBackupFilesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun library(all: List<MediaItem>, visible: List<MediaItem> = all, exclusions: Exclusions = Exclusions()) =
        runBlocking { AiIndexRetention.library(context, all, visible, exclusions) }

    @Test
    fun aPhotoAndroidForgotKeepsItsIndex() {
        val photo = media(1, name = "IMG_1.jpg").copy(size = 4_000)
        library(listOf(photo))
        // Android lost the row; the file is still on the phone.
        val refs = library(emptyList(), emptyList())
        assertEquals(listOf(1L), refs.ids())
        // The counter of the index: the same value it stored, so it isn't read again.
        assertEquals(photo.toRef().modified, refs.single().modified)
        assertEquals("IMG_1.jpg", refs.single().name)
    }

    @Test
    fun theSameFileUnderANewIdTakesItsIndexAlong() {
        val photo = media(1, name = "IMG_1.jpg").copy(size = 4_000)
        library(listOf(photo))
        library(emptyList(), emptyList())
        // A restore or a rescan handed the very same file a new id.
        val again = media(99, name = "IMG_1.jpg").copy(size = 4_000, modified = photo.modified)
        val refs = library(listOf(again))
        assertEquals(listOf(99L), refs.ids())
        assertEquals(again.toRef().modified, refs.single().modified)
    }

    @Test
    fun aJpegXlStandInCarriesTheStoresVersion() {
        val photo = media(1, name = "IMG_1.jxl", mimeType = "image/jxl").copy(size = 4_000, modified = 500)
        library(listOf(photo))
        val refs = library(emptyList(), emptyList())
        assertEquals(501L, refs.single().modified)
    }

    @Test
    fun anEditedFileIsReadAgain() {
        val photo = media(1, name = "IMG_1.jpg").copy(size = 4_000)
        library(listOf(photo))
        library(emptyList(), emptyList())
        // Same name, new contents: a different photo as far as the index is concerned, so its
        // index is not moved onto it (the old one is still kept, as a photo Android lost).
        val edited = photo.copy(id = 7, size = 4_100, modified = photo.modified + 60)
        val refs = library(listOf(edited))
        assertEquals(listOf(7L, 1L), refs.ids())
        assertEquals(edited.toRef().modified, refs.first().modified)
    }

    @Test
    fun anExcludedFolderIsForgotten() {
        val photo = media(1, name = "IMG_1.jpg", relativePath = "Download/Telegram/").copy(size = 4_000)
        library(listOf(photo))
        val exclusions = Exclusions(excluded = setOf("Download/Telegram/"))
        val refs = library(emptyList(), emptyList(), exclusions)
        assertTrue(refs.isEmpty())
        // And it stays forgotten once the folder is back in: no stand-in was kept.
        assertEquals(emptyList<Long>(), library(emptyList(), emptyList()).ids())
    }

    @Test
    fun theVisibleLibraryComesBackUnchanged() {
        val a = media(1, name = "a.jpg").copy(size = 10)
        val b = media(2, name = "b.jpg").copy(size = 20)
        val refs = library(listOf(a, b))
        assertEquals(listOf(1L, 2L), refs.ids())
        assertEquals(a.toRef(), refs[0])
        assertEquals(b.toRef(), refs[1])
    }

    private fun List<com.subhashh.lumen.ai.MediaRef>.ids() = map { it.id }
}
