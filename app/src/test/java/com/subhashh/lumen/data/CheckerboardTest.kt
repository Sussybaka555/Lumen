package com.subhashh.lumen.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckerboardTest {
    @Test fun opaqueRowsReuseBuffer() {
        var first: IntArray? = null
        assertFalse(Checkerboard.hasTransparency(8, 10) { _, row ->
            if (first == null) first = row
            assertSame(first, row)
            row.fill(-1)
        })
    }

    @Test fun findsSinglePartiallyTransparentPixelAtEnd() {
        assertTrue(Checkerboard.hasTransparency(8, 10) { y, row ->
            row.fill(-1)
            if (y == 9) row[7] = 0x7fffffff
        })
    }
}
