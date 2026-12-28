package com.subhashh.lumen.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.subhashh.lumen.ui.viewer.ViewerMotion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenViewerTest {
    @Test fun closeSkipsUnattachedAndStaleGridTargets() {
        assertFalse(canScrollToViewerCell(0, 0))
        assertFalse(canScrollToViewerCell(10, 10))
        assertTrue(canScrollToViewerCell(9, 10))
    }

    @Test fun upwardDragInterruptingDismissClearsPagerOffsets() = runBlocking {
        val motion = ViewerMotion(this, 200f)
        val size = IntSize(1200, 2000)
        motion.onDragStart(Offset.Zero, size, Offset(8f, 40f))
        motion.onDragStart(Offset.Zero, size, Offset(0f, -40f))
        assertEquals(0f, motion.dismissX, 0f)
        assertEquals(0f, motion.dismissY, 0f)
    }
}
