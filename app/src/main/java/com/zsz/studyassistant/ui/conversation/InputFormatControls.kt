package com.zsz.studyassistant.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import androidx.compose.ui.unit.sp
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
internal fun InputFormatControls(draft: SolveInputDraft, enabled: Boolean, onInsert: (String) -> Unit) {
    val s = LocalStrings.current
    val palette = MaterialTheme.colorScheme
    var formulaOpen by remember { mutableStateOf(false) }
    val toggleColors = IconButtonDefaults.iconToggleButtonColors(
        contentColor = palette.onSurfaceVariant,
        checkedContainerColor = palette.secondaryContainer,
        checkedContentColor = palette.onSecondaryContainer
    )
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val styles = listOf(
                Triple(InputTextStyle.BOLD, "B", "inputFormat.bold"),
                Triple(InputTextStyle.ITALIC, "I", "inputFormat.italic"),
                Triple(InputTextStyle.UNDERLINE, "U", "inputFormat.underline"),
                Triple(InputTextStyle.STRIKE, "S", "inputFormat.strike"),
                Triple(InputTextStyle.SUPERSCRIPT, "T¹", "inputFormat.super"),
                Triple(InputTextStyle.SUBSCRIPT, "T₁", "inputFormat.sub")
            )
            val selected = draft.selectedStyles
            for ((style, label, key) in styles) {
                val description = s[key]
                IconToggleButton(checked = style in selected, onCheckedChange = { draft.toggleStyle(style) },
                    enabled = enabled, colors = toggleColors,
                    modifier = Modifier.semantics { contentDescription = description }) {
                    Text(
                        label,
                        modifier = Modifier.clearAndSetSemantics {},
                        fontSize = 20.sp,
                        fontWeight = if (style == InputTextStyle.BOLD) FontWeight.Bold else null,
                        fontStyle = if (style == InputTextStyle.ITALIC) FontStyle.Italic else null,
                        textDecoration = when (style) {
                            InputTextStyle.UNDERLINE -> TextDecoration.Underline
                            InputTextStyle.STRIKE -> TextDecoration.LineThrough
                            else -> null
                        }
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                val alignments = listOf(InputAlignment.START to "inputFormat.left", InputAlignment.CENTER to "inputFormat.center",
                    InputAlignment.END to "inputFormat.right", InputAlignment.JUSTIFY to "inputFormat.justify")
                for ((alignment, key) in alignments) {
                    val description = s[key]
                    IconToggleButton(checked = draft.format.alignment == alignment,
                        onCheckedChange = { draft.align(alignment) }, enabled = enabled, colors = toggleColors,
                        modifier = Modifier.semantics { contentDescription = description }) {
                        InputAlignmentIcon(alignment)
                    }
                }
            }
            val clearDescription = s["inputFormat.clear"]
            IconButton(onClick = draft::clearFormat, enabled = enabled,
                colors = IconButtonDefaults.iconButtonColors(contentColor = palette.onSurfaceVariant),
                modifier = Modifier.semantics { contentDescription = clearDescription }) {
                ClearInputFormatIcon()
            }
            val formulaDescription = s["tools.formula"]
            IconToggleButton(checked = formulaOpen, onCheckedChange = { formulaOpen = it },
                enabled = enabled, colors = toggleColors,
                modifier = Modifier.semantics { contentDescription = formulaDescription }) {
                Text("∑", modifier = Modifier.clearAndSetSemantics {}, fontSize = 20.sp)
            }
        }
        if (formulaOpen) FormulaKeyboard(onInsert, enabled = enabled)
    }
}

@Composable
private fun InputAlignmentIcon(alignment: InputAlignment) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val edge = size.width * .14f
        val fullLine = size.width - 2 * edge
        repeat(4) { row ->
            val length = if (row % 2 == 0 || alignment == InputAlignment.JUSTIFY) fullLine else fullLine * .68f
            val x = when (alignment) {
                InputAlignment.CENTER -> (size.width - length) / 2
                InputAlignment.END -> size.width - edge - length
                else -> edge
            }
            val y = size.height * (.24f + row * .17f)
            drawLine(color, Offset(x, y), Offset(x + length, y), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun ClearInputFormatIcon() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 24f
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) {
            drawLine(color, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit),
                strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
        }
        line(4, 5, 19, 5)
        line(12, 5, 12, 14)
        line(8, 19, 12, 19)
        line(4, 9, 20, 20)
    }
}
