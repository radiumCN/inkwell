package com.radium.inkwell.data.prefs

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.radium.inkwell.core.webdav.BackupSettings
import com.radium.inkwell.reader.api.BatteryDisplayStyle
import com.radium.inkwell.reader.api.DialogueHighlightStyle
import com.radium.inkwell.reader.api.PageInfoItem
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.api.ReaderSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupPreferencesTest {
    private fun TestScope.readerPrefs(initial: Preferences = mutablePreferencesOf()): ReaderPrefs {
        val store = object : DataStore<Preferences> {
            override val data = MutableStateFlow(initial)
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        return ReaderPrefs(store, initiallyDark = false, fontAvailable = { true }, scope = backgroundScope)
    }

    @Test fun `preset paper colors and resets round trip through backup`() = runTest {
        val prefs = readerPrefs()
        val warm = ReaderTheme.PAPER.withPaperColors(0xFFE8E8D0, 0xFF112233)
        val night = ReaderTheme.NIGHT.withPaperBackground(0xFF192135)
        prefs.savePaperColor(warm)
        prefs.savePaperColor(night)

        val restored = mutablePreferencesOf()
        assertTrue(ReaderBackupImport.apply(restored, prefs.backupSnapshot()) { true })
        assertEquals(warm, ReaderPaperPrefs.active(restored, dark = false))
        assertEquals(night, ReaderPaperPrefs.active(restored, dark = true))

        prefs.savePaperColor(ReaderTheme.PAPER)
        assertTrue(ReaderBackupImport.apply(restored, prefs.backupSnapshot()) { true })
        assertEquals(mapOf(ReaderTheme.NIGHT.id to night), ReaderPaperPrefs.presets(restored))
        assertEquals(ReaderTheme.PAPER, ReaderPaperPrefs.active(restored, dark = false))
        assertEquals(night, ReaderPaperPrefs.active(restored, dark = true))
    }

    @Test fun `directory display rule is saved by book and excluded from backup`() = runTest {
        val prefs = readerPrefs()
        val before = prefs.backupSnapshot()
        prefs.setBookTocRule("first", BookTocRule.GROUP_VOLUMES)
        assertEquals(BookTocRule.ORIGINAL, prefs.bookTocRule("second"))
        prefs.setBookTocRule("second", BookTocRule.HIDE_VOLUME)
        assertEquals(BookTocRule.GROUP_VOLUMES, prefs.bookTocRule("first"))
        prefs.setBookTocRule("first", BookTocRule.ORIGINAL)
        assertEquals(BookTocRule.ORIGINAL, prefs.bookTocRule("first"))
        assertEquals(BookTocRule.HIDE_VOLUME, prefs.bookTocRule("second"))
        assertEquals(before, prefs.backupSnapshot())
    }

    @Test fun bookOnlyEditDoesNotWinOverNewerSharedSettings() = runTest {
        val prefs = readerPrefs(mutablePreferencesOf(ReaderPrefs.Keys.UPDATED_AT to 100L))
        prefs.setBookLayoutEnabled("local", true)
        val layout = ReaderSettings(paragraphSpacingEm = 1.2f, showImages = true)
        prefs.update(layout, localBook = true, bookId = "local")
        val beforeSync = prefs.backupSnapshot()
        assertEquals(100L, beforeSync.updatedAt)
        assertEquals("0.6", beforeSync.values["para_spacing"])
        assertTrue(beforeSync.bookLayouts.getValue("local").updatedAt > 100L)
        assertTrue(prefs.restoreBackup(BackupSettings(200, mapOf("font_size_sp" to "22"))))
        assertEquals("22.0", prefs.backupSnapshot().values["font_size_sp"])
        prefs.update(layout.copy(lightweightEffects = true), localBook = true, bookId = "local")
        assertEquals(200L, prefs.backupSnapshot().updatedAt)
        prefs.update(layout.copy(keepScreenOn = false), localBook = true, bookId = "local")
        assertTrue(prefs.backupSnapshot().updatedAt > 200L)
    }

    @Test fun bookScopedFontDoesNotReplaceTheGlobalUiFont() = runTest {
        val prefs = readerPrefs()
        prefs.update(ReaderSettings(fontId = "serif"))
        prefs.setBookLayoutEnabled("book", true)

        prefs.update(ReaderSettings(fontId = "file:book.ttf"), bookId = "book")

        val snapshot = prefs.backupSnapshot()
        assertEquals("serif", snapshot.values.getValue("ui_font_id"))
        assertTrue(snapshot.bookLayouts.getValue("book").value.contains("file:book.ttf"))
    }

    @Test fun `local reader edit after snapshot wins without changing any field or stamp`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf(keys.UPDATED_AT to 300L, keys.FONT_SIZE to 24f, keys.SHOW_IMAGES to true)
        val before = p.toPreferences()
        assertFalse(ReaderBackupImport.apply(p, BackupSettings(200, mapOf("font_size_sp" to "16"))) { true })
        assertEquals(before, p)
    }

    @Test fun `reader settings themes schemes and remote timestamp change together`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf(keys.UPDATED_AT to 100L, keys.FONT_ID to "file:local.ttf", keys.PRELOAD_CHAPTERS to 5)
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, mapOf(
            "font_size_sp" to "22", "show_images" to "true", "theme_day" to ReaderTheme.CUSTOM_ID,
            "custom_day_bg" to "123", "custom_day_text" to "456", "theme_night" to ReaderTheme.NIGHT.id,
            "layout_schemes" to "[]", "font_id" to "file:missing.ttf",
        ))) { false })
        assertEquals(200L, p[keys.UPDATED_AT])
        assertEquals(22f, p[keys.FONT_SIZE])
        assertEquals(true, p[keys.SHOW_IMAGES])
        assertEquals(ReaderTheme.CUSTOM_ID, p[keys.THEME_DAY])
        assertEquals(123L, p[keys.CUSTOM_DAY_BG])
        assertEquals(456L, p[keys.CUSTOM_DAY_TEXT])
        assertEquals(ReaderTheme.NIGHT.id, p[keys.THEME_NIGHT])
        assertEquals("[]", p[keys.LAYOUT_SCHEMES])
        assertEquals("file:local.ttf", p[keys.FONT_ID])
        assertEquals(5, p[keys.PRELOAD_CHAPTERS])
        assertFalse(ReaderBackupImport.apply(p, BackupSettings(200, mapOf("font_size_sp" to "10"))) { true })
    }

    @Test fun `legacy reader theme maps to daytime without changing night or accepting invalid numeric value`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf(keys.THEME_NIGHT to ReaderTheme.NIGHT.id, keys.FONT_SIZE to 21f)
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(100, mapOf(
            "theme" to ReaderTheme.CUSTOM_ID, "theme_custom_bg" to "123", "theme_custom_text" to "456",
            "font_size_sp" to "NaN", "flip" to "UNKNOWN",
        ))) { true })
        assertEquals(ReaderTheme.CUSTOM_ID, p[keys.THEME_DAY])
        assertEquals(ReaderTheme.NIGHT.id, p[keys.THEME_NIGHT])
        assertEquals(21f, p[keys.FONT_SIZE])
        assertEquals(123L, p[keys.CUSTOM_DAY_BG])
    }

    @Test fun `local app edit after snapshot wins including local-only history`() {
        val keys = AppPrefs.Keys
        val p = mutablePreferencesOf(keys.UPDATED_AT to 300L, keys.SEARCH_HISTORY to "本机记录", keys.EXPLORE_ENABLED to true)
        val before = p.toPreferences()
        assertFalse(AppPrefs.BackupImport.applyBackup(p, BackupSettings(200, mapOf("explore_enabled" to "false"))))
        assertEquals(before, p)
    }

    @Test fun `app import preserves absent fields and clears history when remote disables it`() {
        val keys = AppPrefs.Keys
        val p = mutablePreferencesOf(keys.UPDATED_AT to 100L, keys.SEARCH_HISTORY to "旧词", keys.THEME_LIGHT to "custom")
        assertTrue(AppPrefs.BackupImport.applyBackup(p, BackupSettings(200, mapOf("search_history_enabled" to "false"))))
        assertEquals(200L, p[keys.UPDATED_AT])
        assertEquals("custom", p[keys.THEME_LIGHT])
        assertFalse(p.contains(keys.SEARCH_HISTORY))
    }

    @Test fun `local and online image preferences remain independent across backup versions`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf(keys.LOCAL_SHOW_IMAGES to false, keys.SHOW_IMAGES to false)
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(100, mapOf("show_images" to "true"))) { true })
        assertEquals(false, p[keys.LOCAL_SHOW_IMAGES])
        assertEquals(true, p[keys.SHOW_IMAGES])
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, mapOf("local_show_images" to "true", "show_images" to "false"))) { true })
        assertEquals(true, p[keys.LOCAL_SHOW_IMAGES])
        assertEquals(false, p[keys.SHOW_IMAGES])
    }

    @Test fun `header and footer switches restore from backup, older backups leave them alone`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf(keys.UPDATED_AT to 100L)
        // 0.6.1 之前的备份没有这两项：照旧不写，读出来是默认的「显示」
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, mapOf("show_battery" to "false"))) { true })
        assertFalse(p.contains(keys.SHOW_HEADER))
        assertFalse(p.contains(keys.SHOW_FOOTER))
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(300, mapOf("show_header" to "false", "show_footer" to "false"))) { true })
        assertEquals(false, p[keys.SHOW_HEADER])
        assertEquals(false, p[keys.SHOW_FOOTER])
        assertEquals(false, p[keys.SHOW_BATTERY])
    }

    @Test fun `backup restores a negative header offset without writing negative spacing to the legacy key`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf()
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(100, mapOf(
            "header_top_spacing" to "0", "header_top_offset" to "-16", "margin_v" to "0",
        ))) { true })
        assertEquals(0f, p[keys.HEADER_TOP_SPACING])
        assertEquals(-16f, p[keys.HEADER_TOP_OFFSET])
        assertEquals(0f, p[keys.MARGIN_V])

        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, mapOf("font_size_sp" to "20"))) { true })
        assertEquals(-16f, p[keys.HEADER_TOP_OFFSET])

        assertTrue(ReaderBackupImport.apply(p, BackupSettings(300, mapOf("header_top_spacing" to "8"))) { true })
        assertEquals(8f, p[keys.HEADER_TOP_SPACING])
        assertEquals(0f, p[keys.HEADER_TOP_OFFSET])
    }

    @Test fun `battery display style restores independently of the old visibility switch`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf(keys.SHOW_BATTERY to false)
        BatteryDisplayStyle.entries.forEachIndexed { index, style ->
            assertTrue(ReaderBackupImport.apply(p, BackupSettings(index + 1L, mapOf("battery_display_style" to style.name))) { true })
            assertEquals(style.name, p[keys.BATTERY_DISPLAY_STYLE])
            assertEquals(false, p[keys.SHOW_BATTERY])
        }
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(100, mapOf("show_battery" to "true"))) { true })
        assertEquals(BatteryDisplayStyle.PERCENT_ONLY.name, p[keys.BATTERY_DISPLAY_STYLE])
        assertEquals(true, p[keys.SHOW_BATTERY])
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, mapOf("battery_display_style" to "UNKNOWN"))) { true })
        assertEquals(BatteryDisplayStyle.PERCENT_ONLY.name, p[keys.BATTERY_DISPLAY_STYLE])
    }

    @Test fun `dialogue style survives switching off and syncs even with a book layout`() = runTest {
        val prefs = readerPrefs()
        prefs.setBookLayoutEnabled("book", true)
        val initial = prefs.backupSnapshot()
        assertEquals("false", initial.values["dialogue_highlight"])
        assertEquals("COLOR", initial.values["dialogue_highlight_style"])

        val enabled = ReaderSettings(dialogueHighlight = true)
        prefs.update(enabled, bookId = "book")
        val active = prefs.backupSnapshot()
        assertTrue(active.updatedAt > initial.updatedAt)
        assertEquals("true", active.values["dialogue_highlight"])

        val both = enabled.copy(dialogueHighlightStyle = DialogueHighlightStyle.BOTH)
        prefs.update(both, bookId = "book")
        val styled = prefs.backupSnapshot()
        assertTrue(styled.updatedAt > active.updatedAt)
        assertEquals("BOTH", styled.values["dialogue_highlight_style"])

        prefs.update(both.copy(dialogueHighlight = false), bookId = "book")
        val disabled = prefs.backupSnapshot()
        assertTrue(disabled.updatedAt > styled.updatedAt)
        assertEquals(initial.bookLayouts, disabled.bookLayouts)
        val restored = mutablePreferencesOf()
        assertTrue(ReaderBackupImport.apply(restored, disabled) { true })
        assertEquals(false, restored[ReaderPrefs.Keys.DIALOGUE_HIGHLIGHT])
        assertEquals("BOTH", restored[ReaderPrefs.Keys.DIALOGUE_HIGHLIGHT_STYLE])
    }

    @Test fun `dialogue color is global and resetting it syncs even while highlighting is off`() = runTest {
        val prefs = readerPrefs()
        prefs.setBookLayoutEnabled("book", true)
        val enabled = ReaderSettings(dialogueHighlight = true)
        prefs.update(enabled, bookId = "book")
        val initial = prefs.backupSnapshot()
        assertEquals("", initial.values["dialogue_highlight_color"])

        val color = 0xFF952747L
        val custom = enabled.copy(dialogueHighlightColor = color.toInt())
        prefs.update(custom, bookId = "book")
        val edited = prefs.backupSnapshot()
        assertTrue(edited.updatedAt > initial.updatedAt)
        assertEquals(color.toString(), edited.values["dialogue_highlight_color"])
        assertEquals(initial.bookLayouts, edited.bookLayouts)

        val disabled = custom.copy(dialogueHighlight = false)
        prefs.update(disabled, bookId = "book")
        val restored = readerPrefs()
        assertTrue(restored.restoreBackup(prefs.backupSnapshot()))
        restored.setDarkActive(true)
        testScheduler.runCurrent()
        assertEquals(ReaderTheme.NIGHT, restored.settings.value.theme)
        assertFalse(restored.settings.value.dialogueHighlight)
        assertEquals(color.toInt(), restored.settings.value.dialogueHighlightColor)

        prefs.update(disabled.copy(dialogueHighlightColor = null), bookId = "book")
        val reset = prefs.backupSnapshot()
        assertEquals("", reset.values["dialogue_highlight_color"])
        assertTrue(restored.restoreBackup(reset))
        testScheduler.runCurrent()
        assertNull(restored.settings.value.dialogueHighlightColor)
    }

    @Test fun `older and malformed backups preserve valid dialogue preferences`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf(
            keys.DIALOGUE_HIGHLIGHT to true, keys.DIALOGUE_HIGHLIGHT_STYLE to "WAVE",
            keys.DIALOGUE_HIGHLIGHT_COLOR to 0xFF1958A4L,
        )
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(100, emptyMap())) { true })
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, mapOf(
            "dialogue_highlight" to "invalid", "dialogue_highlight_style" to "UNKNOWN",
            "dialogue_highlight_color" to "invalid",
        ))) { true })
        for ((i, color) in listOf(0L, 0x80FFFFFFL, 0x1FF000000L).withIndex()) {
            val invalid = BackupSettings(300L + i, mapOf("dialogue_highlight_color" to color.toString()))
            assertTrue(ReaderBackupImport.apply(p, invalid) { true })
        }
        assertEquals(true, p[keys.DIALOGUE_HIGHLIGHT])
        assertEquals("WAVE", p[keys.DIALOGUE_HIGHLIGHT_STYLE])
        assertEquals(0xFF1958A4L, p[keys.DIALOGUE_HIGHLIGHT_COLOR])
    }

    @Test fun `reader status bar imports both values and keeps the local setting for older backups`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf()
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(100, mapOf("show_status_bar" to "true"))) { true })
        assertEquals(true, p[keys.SHOW_STATUS_BAR])
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, emptyMap())) { true })
        assertEquals(true, p[keys.SHOW_STATUS_BAR])
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(300, mapOf("show_status_bar" to "false"))) { true })
        assertEquals(false, p[keys.SHOW_STATUS_BAR])
    }

    @Test fun `header and footer custom slots round-trip and migrate legacy show_battery`() = runTest {
        val prefs = readerPrefs()
        val restored = readerPrefs()
        val custom = ReaderSettings(
            headerLeft = PageInfoItem.BOOK_TITLE,
            headerRight = PageInfoItem.TIME_AND_BATTERY,
            footerLeft = PageInfoItem.CHAPTER_TITLE,
            footerRight = PageInfoItem.PAGE_AND_PROGRESS,
        )
        prefs.update(custom, bookId = "book")
        val snapshot = prefs.backupSnapshot()
        assertEquals("BOOK_TITLE", snapshot.values["header_left"])
        assertEquals("TIME_AND_BATTERY", snapshot.values["header_right"])
        assertEquals("CHAPTER_TITLE", snapshot.values["footer_left"])
        assertEquals("PAGE_AND_PROGRESS", snapshot.values["footer_right"])
        assertEquals("true", snapshot.values["show_battery"])

        assertTrue(restored.restoreBackup(snapshot))
        testScheduler.runCurrent()
        assertEquals(PageInfoItem.BOOK_TITLE, restored.settings.value.headerLeft)
        assertEquals(PageInfoItem.TIME_AND_BATTERY, restored.settings.value.headerRight)
        assertEquals(PageInfoItem.CHAPTER_TITLE, restored.settings.value.footerLeft)
        assertEquals(PageInfoItem.PAGE_AND_PROGRESS, restored.settings.value.footerRight)

        val legacy = readerPrefs()
        assertTrue(legacy.restoreBackup(BackupSettings(100, mapOf("show_battery" to "false"))))
        testScheduler.runCurrent()
        assertEquals(PageInfoItem.PROGRESS_AND_TIME, legacy.settings.value.footerRight)
    }

    @Test fun `reader backup distinguishes saved zero spacing, defaults, and omitted values`() {
        val keys = ReaderPrefs.Keys
        val p = mutablePreferencesOf()
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(100, mapOf(
            "raise_header" to "true", "title_top_spacing" to "0", "header_top_spacing" to "0",
        ))) { true })
        assertTrue(ReaderBackupImport.apply(p, BackupSettings(200, emptyMap())) { true })
        assertEquals(true, p[keys.RAISE_HEADER])
        assertEquals(0f, p[keys.TITLE_TOP_SPACING])
        assertEquals(0f, p[keys.HEADER_TOP_SPACING])

        assertTrue(ReaderBackupImport.apply(p, BackupSettings(300, mapOf(
            "raise_header" to "false", "title_top_spacing" to "", "header_top_spacing" to "",
        ))) { true })
        assertEquals(false, p[keys.RAISE_HEADER])
        assertFalse(p.contains(keys.TITLE_TOP_SPACING))
        assertFalse(p.contains(keys.HEADER_TOP_SPACING))
        assertFalse(p.contains(keys.HEADER_TOP_OFFSET))
    }

    @Test fun `app backup restores popup style and ignores unknown values`() {
        val keys = AppPrefs.Keys
        val p = mutablePreferencesOf()
        assertTrue(AppPrefs.BackupImport.applyBackup(p, BackupSettings(100, mapOf("popup_style" to "SOLID"))))
        assertEquals("SOLID", p[keys.POPUP_STYLE])
        assertTrue(AppPrefs.BackupImport.applyBackup(p, BackupSettings(200, mapOf("popup_style" to "UNKNOWN"))))
        assertEquals("SOLID", p[keys.POPUP_STYLE])
        assertTrue(AppPrefs.BackupImport.applyBackup(p, BackupSettings(300, mapOf("popup_style" to "GLASS"))))
        assertEquals("GLASS", p[keys.POPUP_STYLE])
        assertTrue(AppPrefs.BackupImport.applyBackup(p, BackupSettings(400, mapOf("popup_style" to "SOFT_GLASS"))))
        assertEquals("SOFT_GLASS", p[keys.POPUP_STYLE])
    }

    @Test fun `app backup restores bookshelf sort and list cover toggle while ignoring unknown values`() {
        val keys = AppPrefs.Keys
        val p = mutablePreferencesOf()
        assertTrue(
            AppPrefs.BackupImport.applyBackup(
                p,
                BackupSettings(
                    100,
                    mapOf(
                        "bookshelf_list_show_cover" to "false",
                        "bookshelf_sort" to "RATING",
                        "bookshelf_sort_ascending" to "true",
                        "bookshelf_show_sort_entry" to "false",
                    ),
                ),
            ),
        )
        assertEquals(false, p[keys.BOOKSHELF_LIST_SHOW_COVER])
        assertEquals("RATING", p[keys.BOOKSHELF_SORT])
        assertEquals(true, p[keys.BOOKSHELF_SORT_ASC])
        assertEquals(false, p[keys.BOOKSHELF_SHOW_SORT_ENTRY])

        assertTrue(
            AppPrefs.BackupImport.applyBackup(
                p,
                BackupSettings(
                    200,
                    mapOf(
                        "bookshelf_list_show_cover" to "not_bool",
                        "bookshelf_sort" to "UNKNOWN_SORT",
                        "bookshelf_sort_ascending" to "invalid",
                        "bookshelf_show_sort_entry" to "bad_bool",
                    ),
                ),
            ),
        )
        assertEquals(false, p[keys.BOOKSHELF_LIST_SHOW_COVER])
        assertEquals("RATING", p[keys.BOOKSHELF_SORT])
        assertEquals(true, p[keys.BOOKSHELF_SORT_ASC])
        assertEquals(false, p[keys.BOOKSHELF_SHOW_SORT_ENTRY])
    }
}
