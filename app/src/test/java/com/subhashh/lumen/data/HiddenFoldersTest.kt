package com.subhashh.lumen.data

import com.subhashh.lumen.data.vault.VaultPlain
import com.subhashh.lumen.ui.library.mergedHidden
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiddenFoldersTest {
    @Test fun loadingUntilBothListsArrive() {
        assertNull(mergedHidden(null, emptyList()))
        assertNull(mergedHidden(emptyList(), null))
        assertEquals(emptyList<MediaItem>(), mergedHidden(emptyList(), emptyList()))
    }

    @Test fun sanitizeAndSeparateOrigins() {
        val folders = VaultPlain.Destinations(emptyList(), emptyMap())
        assertEquals("Cats/", folders.folder("Pictures/.Cats/"))
        assertEquals("Cats (2)/", folders.folder("Other/Cats/"))
        assertEquals("Cats/", folders.folder("Pictures/.Cats/"))
        assertEquals("Hidden/", folders.folder("../"))
    }
}
