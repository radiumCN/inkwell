package com.radium.inkwell.data.prefs

import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.api.FlipAnimation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayoutSchemeTest {

    private val tight = ReaderSettings(
        fontSizeSp = 16.5f, lineSpacingMult = 1.45f, paragraphSpacingEm = 0.3f, letterSpacingEm = 0.06f,
        firstLineIndentEm = 0f, justify = false, marginHorizontalDp = 16f, fontId = "file:霞鹜文楷.ttf",
        bodyFontWeight = ReaderSettings.FONT_WEIGHT_BOLD,
    )

    @Test
    fun `存下来再套回去是同一份排版`() {
        val scheme = LayoutScheme.capture("紧凑", tight)
        val applied = scheme.applyTo(ReaderSettings())
        assertTrue(scheme.matches(applied))
        assertEquals(tight.fontId, applied.fontId)
        assertEquals(tight.letterSpacingEm, applied.letterSpacingEm)
        assertEquals(tight.justify, applied.justify)
        assertEquals(tight.bodyFontWeight, applied.bodyFontWeight)
    }

    @Test
    fun `套方案不动纸色和翻页这些非排版设置`() {
        val base = ReaderSettings(
            theme = ReaderTheme.KRAFT,
            flipAnimation = FlipAnimation.SLIDE,
            volumeKeyFlip = false,
        )
        val applied = LayoutScheme.capture("紧凑", tight).applyTo(base)
        assertEquals(ReaderTheme.KRAFT, applied.theme)
        assertEquals(FlipAnimation.SLIDE, applied.flipAnimation)
        assertFalse(applied.volumeKeyFlip)
    }

    @Test
    fun `换了纸色仍算同一套方案，改了字号就不算`() {
        val scheme = LayoutScheme.capture("紧凑", tight)
        assertTrue(scheme.matches(tight.copy(theme = ReaderTheme.NIGHT)))
        assertFalse(scheme.matches(tight.copy(fontSizeSp = 17f)))
        assertFalse(scheme.matches(tight.copy(justify = true)))
        assertFalse(scheme.matches(tight.copy(bodyFontWeight = ReaderSettings.FONT_WEIGHT_NORMAL)))
    }

    @Test
    fun `编解码往返；坏 JSON 当没有`() {
        val list = listOf(LayoutScheme.capture("紧凑", tight), LayoutScheme.capture("默认", ReaderSettings()))
        assertEquals(list, LayoutSchemeCodec.decode(LayoutSchemeCodec.encode(list)))
        assertEquals(emptyList(), LayoutSchemeCodec.decode("{oops"))
        assertEquals(emptyList(), LayoutSchemeCodec.decode(null))
    }

    @Test
    fun `老版本存的方案缺字段时按默认补上`() {
        val decoded = LayoutSchemeCodec.decode("""[{"name":"旧方案","fontSizeSp":20.0}]""").single()
        assertEquals(20f, decoded.fontSizeSp)
        assertEquals(0f, decoded.letterSpacingEm)
        assertEquals(2f, decoded.applyTo(ReaderSettings()).firstLineIndentEm)
        assertTrue(decoded.justify)
        assertEquals(ReaderSettings.FONT_WEIGHT_NORMAL, decoded.bodyFontWeight)
    }

    @Test
    fun `排版方案保存负的头部留白并为旧版保留零值`() {
        val settings = tight.copy(headerTopSpacingDp = -16f, titleTopSpacingDp = 12f, marginVerticalDp = 0f)
        val scheme = LayoutScheme.capture("贴边", settings)
        val decoded = LayoutSchemeCodec.decode(LayoutSchemeCodec.encode(listOf(scheme))).single()
        assertEquals(0f, decoded.headerTopSpacingDp)
        assertEquals(settings, decoded.applyTo(ReaderSettings()))
        assertTrue(decoded.matches(settings))
        assertFalse(decoded.matches(settings.copy(headerTopSpacingDp = 0f)))
    }

    @Test
    fun `单书排版恢复默认间距后随页眉位置重新计算`() {
        val defaults = ReaderSettings()
        val raised = defaults.copy(raiseHeader = true)
        val custom = BookLayout.capture(true, raised.copy(headerTopSpacingDp = -8f, titleTopSpacingDp = 0f))
        val reset = BookLayout.capture(
            true,
            custom.applyTo(raised).copy(
                headerTopSpacingDp = defaults.headerTopSpacingDp,
                titleTopSpacingDp = defaults.titleTopSpacingDp,
            ),
        )
        val reopened = Json.decodeFromString<BookLayout>(Json.encodeToString(reset))
        val regular = reopened.applyTo(defaults)
        val raisedAgain = reopened.applyTo(raised)

        assertNull(regular.headerTopSpacingDp)
        assertNull(regular.titleTopSpacingDp)
        assertEquals(12f, regular.effectiveHeaderTopSpacingDp)
        assertEquals(12f, regular.effectiveTitleTopSpacingDp)
        assertEquals(8f, raisedAgain.effectiveHeaderTopSpacingDp)
        assertEquals(0f, raisedAgain.effectiveTitleTopSpacingDp)
        assertEquals(-8f, custom.applyTo(defaults).headerTopSpacingDp)
        assertEquals(0f, custom.applyTo(defaults).titleTopSpacingDp)
    }

    @Test
    fun `旧的单书配置仍保留显式间距`() {
        val layout = Json.decodeFromString<BookLayout>(
            """{"enabled":true,"scheme":{"name":"","headerTopSpacingDp":0,"headerTopOffsetDp":-6,"titleTopSpacingDp":12}}""",
        )
        val applied = layout.applyTo(ReaderSettings(raiseHeader = true))
        assertEquals(-6f, applied.headerTopSpacingDp)
        assertEquals(12f, applied.titleTopSpacingDp)
    }

    @Test
    fun `同名覆盖原地替换，新名追加到末尾`() {
        val a = LayoutScheme.capture("甲", ReaderSettings())
        val b = LayoutScheme.capture("乙", ReaderSettings())
        val a2 = LayoutScheme.capture("甲", tight)
        assertEquals(listOf(a2, b), LayoutSchemeCodec.upsert(listOf(a, b), a2))
        assertEquals(listOf(a, b), LayoutSchemeCodec.upsert(listOf(a), b))
    }
}
