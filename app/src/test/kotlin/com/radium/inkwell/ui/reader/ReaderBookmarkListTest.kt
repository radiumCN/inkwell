package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.POPUP_PANEL_ALPHA
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import com.radium.inkwell.ui.components.PopupStyle
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderBookmarkListTest {
    private val page = BookmarkEntity(
        id = "page", bookId = "river", chapterIndex = 4, chapterUrl = "", chapterTitle = "第五章 渡口的灯",
        charOffset = 32, endOffset = 32, excerpt = "雨停的时候，河对岸亮起了一盏灯。", createdAt = 100L,
    )
    private val line = page.copy(id = "line", charOffset = 345, endOffset = 358, excerpt = "“春水一涨，就接他回家。”", createdAt = 200L)
    private val other = page.copy(id = "other", chapterIndex = 1, chapterTitle = "第二章 Station", excerpt = "The train.", createdAt = 300L)
    private val items = listOf(other, line, page)

    @Test fun `filters by title or excerpt and keeps creation order`() {
        assertSame(items, shownBookmarks(items, "  ", false))
        assertEquals(listOf(line, page), shownBookmarks(items, " 渡口 ", false))
        assertEquals(listOf(line), shownBookmarks(items, "接他回家", false))
        assertEquals(listOf(other), shownBookmarks(items, "station", false))
        assertEquals(listOf(other), shownBookmarks(items, "TRAIN", false))
        assertEquals(emptyList(), shownBookmarks(items, "未找到", false))
    }

    @Test fun `reading order uses current chapter and original character offsets with stale chapters last`() {
        val missing = line.copy(id = "missing", chapterIndex = -1)
        val sameStart = line.copy(id = "start", charOffset = page.charOffset)
        val all = listOf(missing, sameStart) + items
        assertEquals(listOf(other, page, sameStart, line, missing), shownBookmarks(all, "", true))
        assertEquals(listOf(page, sameStart, line, missing), shownBookmarks(all, "第五章", true))
        assertEquals(listOf(missing, sameStart) + items, all)
    }

    @Test fun `titles and bookmark actions remain readable on both glass extremes or switch to solid`() {
        val gray = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)
        for (paper in ReaderTheme.ALL + gray) {
            for (preset in AppThemes.lightPresets + AppThemes.darkPresets) {
                val scheme = readerColorScheme(paper, preset.scheme)
                val material = scheme.readerTocMaterial(PopupStyle.GLASS, hasBackdrop = true)
                val glass = material.glass
                if (paper == gray) assertNull(glass) else assertNotNull(glass)
                val panel = material.scheme
                val tint = panel.background.copy(alpha = if (glass == null) 1f else POPUP_PANEL_ALPHA)
                for (background in listOf(Color.Black, Color.White)) {
                    val surface = tint.compositeOver(background)
                    for (ink in listOf(panel.onSurface, panel.onSurfaceVariantSummary, panel.onTertiaryContainer, panel.primary)) {
                        assertTrue(AppThemes.contrast(ink, surface) >= 4.5f, "${paper.label} × ${preset.label}")
                    }
                }
            }
        }
    }
}
