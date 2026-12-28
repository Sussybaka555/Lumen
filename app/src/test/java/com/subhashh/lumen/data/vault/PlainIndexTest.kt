package com.subhashh.lumen.data.vault

import android.net.Uri
import com.subhashh.lumen.data.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class PlainIndexTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun restoresDimensionsWithoutReadingMediaAndRejectsPartialFiles() {
        val root = temp.newFolder()
        val index = PlainIndex(temp.root, root)
        val folder = "Trip 100%/"
        val name = "a\tb.jpg"
        val photo = File(root, folder + name)
        val item = MediaItem(
            id = VaultPlain.plainId(photo), uri = Uri.fromFile(photo), mimeType = "image/jpeg",
            isVideo = false, takenAt = 12345L, durationMs = 0L, isFavorite = false,
            relativePath = folder, bucketId = VaultFolders.bucketId(folder),
            bucketName = VaultFolders.name(folder), width = 900, height = 1600,
            modified = 12L, name = name, size = 321L,
        )
        assertNull(index.read())
        index.write(listOf(item), mapOf(folder + name to "Pictures/$name"))
        assertEquals(listOf(item), index.read())
        File(temp.root, "plain_index.tsv").writeText("1\n")
        assertNull(index.read())
    }
}
