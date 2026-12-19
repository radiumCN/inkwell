package com.radium.inkwell.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.assertEquals
import org.junit.Test
import top.yukonga.miuix.kmp.theme.TextStyles

class ThemeTypographyTest {
    @Test
    fun `all root text styles use the selected family`() {
        val base = TextStyles(
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
            TextStyle.Default,
        )
        val family = FontFamily.Serif

        val styled = base.withFontFamily(family)

        listOf(
            styled.main,
            styled.paragraph,
            styled.body1,
            styled.body2,
            styled.button,
            styled.footnote1,
            styled.footnote2,
            styled.headline1,
            styled.headline2,
            styled.subtitle,
            styled.title1,
            styled.title2,
            styled.title3,
            styled.title4,
        ).forEach { assertEquals(family, it.fontFamily) }
    }
}
