package com.zsz.studyassistant.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

internal data class ConversationColors(
    val assistant: Color,
    val user: Color,
    val quote: Color,
    val quoteAccent: Color,
    val text: Color,
    val secondaryText: Color,
    val action: Color,
    val menu: Color,
    val border: Color,
    val selectedText: Color
) {
    fun webOptions(): String = JSONObject().apply {
        fun putColor(name: String, color: Color) { put(name, "#%06x".format(color.toArgb() and 0xffffff)) }
        putColor("assistant", assistant)
        putColor("user", user)
        putColor("quote", quote)
        putColor("quoteAccent", quoteAccent)
        putColor("text", text)
        putColor("secondaryText", secondaryText)
        putColor("action", action)
        putColor("menu", menu)
        putColor("border", border)
        putColor("selectedText", selectedText)
    }.toString()
}

internal val LocalBubbleTheme = compositionLocalOf { SecondaryTheme(enabled = false) }

internal fun conversationColors(
    scheme: ColorScheme,
    dark: Boolean,
    bubbleTheme: SecondaryTheme? = null
): ConversationColors {
    val accent = bubbleTheme?.takeIf { it.enabled }
    val answerSurface = scheme.surfaceContainerHigh
    val neutral = (answerSurface.red + answerSurface.green * 2 + answerSurface.blue) / 4
    val assistant = Color(neutral, neutral, neutral)
    val user = accent?.let {
        lerp(it.color.container(dark, it.customArgb), scheme.surface, .45f)
    } ?: scheme.secondaryContainer
    val menu = scheme.surfaceContainerHighest
    val bubbleAccent = accent?.let { it.color.accent(dark, it.customArgb) } ?: scheme.secondary
    val quote = when {
        !dark -> lerp(Color.White, user, .30f)
        accent != null -> lerp(assistant, bubbleAccent, .16f)
        else -> lerp(menu, bubbleAccent, .10f)
    }
    val readableEnd = if (dark) Color.White else Color.Black
    fun readable(color: Color, surfaces: List<Color>): Color {
        val backgrounds = surfaces.map { it.luminance() }
        fun contrast(candidate: Color): Float {
            val value = candidate.luminance()
            return backgrounds.minOf { (max(it, value) + .05f) / (min(it, value) + .05f) }
        }
        // Match the app accent when possible and allow for WebView's 8-bit color rounding.
        if (contrast(color) >= 4.65f) return color
        var low = 0f
        var high = 1f
        repeat(12) {
            val mid = (low + high) / 2
            if (contrast(lerp(color, readableEnd, mid)) >= 4.65f) high = mid else low = mid
        }
        return lerp(color, readableEnd, high)
    }
    val backgrounds = listOf(assistant, user, quote, menu)
    val action = readable(scheme.primary, backgrounds)
    return ConversationColors(
        assistant = assistant, user = user, quote = quote, quoteAccent = readable(bubbleAccent, listOf(quote)),
        text = readable(scheme.onSurface, backgrounds), secondaryText = readable(scheme.onSurfaceVariant, backgrounds),
        action = action, menu = menu, border = scheme.outlineVariant, selectedText = contrastForeground(action)
    )
}
