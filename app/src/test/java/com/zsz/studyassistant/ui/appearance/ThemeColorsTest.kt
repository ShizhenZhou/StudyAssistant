package com.zsz.studyassistant.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeColorsTest {
    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
    }

    @Test fun secondaryColourIsIndependentAndDoesNotTintTheReadingSurface() {
        val defaults = SecondaryTheme()
        assertTrue(defaults.enabled)
        assertEquals(AppThemeColor.GREEN, defaults.color)
        assertNull(suggestedSecondary(AppThemeColor.DEFAULT.swatch, defaults.color.swatch))
        for (preset in AppThemeColor.presets) {
            val match = requireNotNull(suggestedSecondary(preset.swatch, preset.swatch))
            assertNull(suggestedSecondary(preset.swatch, match.swatch))
        }
        for (dark in listOf(false, true)) {
            val scheme = appColorScheme(dark, AppThemeColor.DEFAULT)
            val orange = defaults.copy(color = AppThemeColor.ORANGE)
            val greenChat = conversationColors(scheme, dark, defaults)
            val orangeChat = conversationColors(scheme, dark, orange)
            val primaryOnly = conversationColors(scheme, dark)
            assertEquals(greenChat.assistant, orangeChat.assistant)
            assertEquals(greenChat.assistant.red, greenChat.assistant.blue, .001f)
            assertNotEquals(greenChat.user, orangeChat.user)
            assertNotEquals(greenChat.quote, orangeChat.quote)
            assertNotEquals(greenChat.quoteAccent, orangeChat.quoteAccent)
            assertEquals(greenChat.menu, orangeChat.menu)
            for (chat in listOf(greenChat, orangeChat)) {
                assertTrue("Quote needs a separate tone in dark=$dark",
                    contrast(Color(chat.quote.toArgb()), Color(chat.assistant.toArgb())) >= 1.12f)
            }
            assertEquals(scheme.secondaryContainer, primaryOnly.user)
            assertEquals(primaryOnly, conversationColors(scheme, dark, defaults.copy(enabled = false)))
            assertEquals(primaryOnly, conversationColors(scheme, dark, orange.copy(enabled = false)))
        }
    }

    @Test fun conversationTextAndActionsAreReadableAfterWebColorConversion() {
        for (dark in listOf(false, true)) for (preset in AppThemeColor.entries) {
            val options = listOf(SecondaryTheme(), SecondaryTheme(enabled = false)) +
                AppThemeColor.presets.map { SecondaryTheme(color = it) } +
                listOf(0xFFFFFF00, 0xFFFFFFFF, 0xFF000000, 0xFF00FF00, 0xFF6750A4).map {
                    SecondaryTheme(color = AppThemeColor.CUSTOM, customArgb = it.toInt())
                }
            for (secondary in options) {
                val custom = secondary.customArgb
                val c = conversationColors(appColorScheme(dark, preset, custom), dark, secondary)
                fun check(text: Color, background: Color) {
                    val ratio = contrast(Color(text.toArgb()), Color(background.toArgb()))
                    assertTrue("dark=$dark preset=$preset secondary=$secondary contrast=$ratio", ratio >= 4.5f)
                }
                for (surface in listOf(c.assistant, c.user, c.quote, c.menu)) {
                    for (text in listOf(c.text, c.secondaryText, c.action)) check(text, surface)
                }
                check(c.quoteAccent, c.quote)
                check(c.selectedText, c.action)
            }
        }
    }

    @Test fun textRemainsReadableForPresetsAndExtremeCustomColors() {
        val customColors = listOf(0xFFFFFF00, 0xFFFFFFFF, 0xFF000000, 0xFF00FF00,
            0xFF00FFFF, 0xFFFF00FF, 0xFF808080, 0xFF6750A4)
        for (dark in listOf(false, true)) for (preset in AppThemeColor.entries) {
            for (custom in customColors) {
                val c = appColorScheme(dark, preset, custom.toInt())
                val pairs = listOf(c.onPrimary to c.primary, c.primary to c.surface,
                    c.onPrimaryContainer to c.primaryContainer, c.onSecondary to c.secondary,
                    c.onSecondaryContainer to c.secondaryContainer, c.onTertiary to c.tertiary,
                    c.onSurface to c.surface, c.onSurfaceVariant to c.surfaceVariant)
                pairs.forEachIndexed { index, (text, background) ->
                    assertTrue("dark=$dark preset=$preset custom=$custom role=$index contrast=${contrast(text, background)}",
                        contrast(text, background) >= 4.49f)
                }
            }
        }
    }

    @Test fun translucentBackgroundRemainsReadableOverBlackAndWhiteWallpapers() {
        for (dark in listOf(false, true)) for (preset in AppThemeColor.entries) {
            for (custom in listOf(0xFFFFFF00, 0xFFFFFFFF, 0xFF000000, 0xFF808080)) {
                val c = appColorScheme(dark, preset, custom.toInt())
                for (wallpaper in listOf(Color.Black, Color.White)) {
                    val background = c.surface.copy(alpha = if (dark) .90f else .88f).compositeOver(wallpaper)
                    for (text in listOf(c.primary, c.onSurface, c.onSurfaceVariant, c.outline)) {
                        assertTrue("dark=$dark preset=$preset custom=$custom text=$text wallpaper=$wallpaper contrast=${contrast(text, background)}",
                            contrast(text, background) >= 4.49f)
                    }
                }
            }
        }
    }
}
