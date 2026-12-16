package com.zsz.studyassistant.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.zsz.studyassistant.data.InputAlignment
import com.zsz.studyassistant.data.InputFormat
import com.zsz.studyassistant.data.InputTextStyle

internal val InputAlignment.textAlign: TextAlign get() = when (this) {
    InputAlignment.START -> TextAlign.Start
    InputAlignment.CENTER -> TextAlign.Center
    InputAlignment.END -> TextAlign.End
    InputAlignment.JUSTIFY -> TextAlign.Justify
}

internal fun inputVisualTransformation(format: InputFormat): VisualTransformation {
    if (format.spans.isEmpty()) return VisualTransformation.None
    return VisualTransformation { original ->
        val styled = buildAnnotatedString {
            append(original)
            val spans = format.bounded(original.length).spans
            for (span in spans) {
                val style = when (span.style) {
                    InputTextStyle.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                    InputTextStyle.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
                    InputTextStyle.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
                    InputTextStyle.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    InputTextStyle.SUPERSCRIPT -> SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = .75.em)
                    InputTextStyle.SUBSCRIPT -> SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = .75.em)
                }
                addStyle(style, span.start, span.end)
            }
            val underlines = spans.filter { it.style == InputTextStyle.UNDERLINE }.sortedBy { it.start }
            val strikes = spans.filter { it.style == InputTextStyle.STRIKE }.sortedBy { it.start }
            val combined = SpanStyle(textDecoration = TextDecoration.Underline + TextDecoration.LineThrough)
            var underlineIndex = 0
            var strikeIndex = 0
            while (underlineIndex < underlines.size && strikeIndex < strikes.size) {
                val underline = underlines[underlineIndex]
                val strike = strikes[strikeIndex]
                val start = maxOf(underline.start, strike.start)
                val end = minOf(underline.end, strike.end)
                if (start < end) addStyle(combined, start, end)
                if (underline.end <= strike.end) underlineIndex++
                if (strike.end <= underline.end) strikeIndex++
            }
        }
        TransformedText(styled, OffsetMapping.Identity)
    }
}

@Composable
internal fun InputFormatControls(draft: SolveInputDraft, enabled: Boolean) {
    val s = LocalStrings.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val styles = listOf(
                Triple(InputTextStyle.BOLD, "B", "inputFormat.bold"),
                Triple(InputTextStyle.ITALIC, "I", "inputFormat.italic"),
                Triple(InputTextStyle.UNDERLINE, "U", "inputFormat.underline"),
                Triple(InputTextStyle.STRIKE, "S", "inputFormat.strike"),
                Triple(InputTextStyle.SUPERSCRIPT, "x²", "inputFormat.super"),
                Triple(InputTextStyle.SUBSCRIPT, "x₂", "inputFormat.sub")
            )
            val selected = draft.selectedStyles
            for ((style, label, key) in styles) {
                val description = s[key]
                FilterChip(selected = style in selected, onClick = { draft.toggleStyle(style) }, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = description },
                    label = { Text(label,
                        fontWeight = if (style == InputTextStyle.BOLD) FontWeight.Bold else null,
                        fontStyle = if (style == InputTextStyle.ITALIC) FontStyle.Italic else null,
                        textDecoration = when (style) {
                            InputTextStyle.UNDERLINE -> TextDecoration.Underline
                            InputTextStyle.STRIKE -> TextDecoration.LineThrough
                            else -> null
                        }) })
            }
            TextButton(onClick = draft::clearFormat, enabled = enabled) { Text(s["inputFormat.clear"]) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val alignments = listOf(InputAlignment.START to "inputFormat.left", InputAlignment.CENTER to "inputFormat.center",
                InputAlignment.END to "inputFormat.right", InputAlignment.JUSTIFY to "inputFormat.justify")
            for ((alignment, key) in alignments) {
                FilterChip(selected = draft.format.alignment == alignment, onClick = { draft.align(alignment) },
                    enabled = enabled, label = { Text(s[key]) })
            }
        }
    }
}
