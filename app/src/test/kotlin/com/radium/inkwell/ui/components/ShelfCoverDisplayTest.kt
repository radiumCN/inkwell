package com.radium.inkwell.ui.components

import coil3.decode.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals

class ShelfCoverDisplayTest {
    @Test fun coverLabelsCountSupplementaryCharactersAsOne() {
        assertEquals("书𠮷", coverTitleExcerpt("书𠮷录", 2))
        assertEquals("📚", coverTitleExcerpt("📚随笔", 1))
        assertEquals("𠮷📚", coverTitleExcerpt("𠮷📚", 2))
    }

    @Test fun titleExcerptFitsEachCoverSizeAndDropsTrailingSpaceAtTheCut() {
        assertEquals("", coverTitleExcerpt("小院记", 0))
        assertEquals("庭院", coverTitleExcerpt("庭院随笔 第32辑", 2))
        assertEquals("Ink", coverTitleExcerpt("Ink and Paper", 4))
        assertEquals("小院记 · 注音版", coverTitleExcerpt("小院记 · 注音版", 14))
    }

    @Test fun cachedShelfThumbnailSkipsColoredPlaceholderAndFade() {
        assertEquals(CoverDisplay.NEUTRAL, coverDisplay(true, hasModel = true, source = null))
        for (source in listOf(DataSource.DISK, DataSource.MEMORY_CACHE, DataSource.MEMORY)) {
            assertEquals(CoverDisplay.DIRECT, coverDisplay(true, hasModel = true, source = source))
        }
        assertEquals(CoverDisplay.FADE, coverDisplay(true, hasModel = true, source = DataSource.NETWORK))
        assertEquals(CoverDisplay.TITLE, coverDisplay(true, hasModel = false, source = null))
    }

    @Test fun otherScreensKeepTheirTitlePlaceholderAndDiskFade() {
        assertEquals(CoverDisplay.TITLE, coverDisplay(false, hasModel = true, source = null))
        assertEquals(CoverDisplay.FADE, coverDisplay(false, hasModel = true, source = DataSource.DISK))
    }
}
