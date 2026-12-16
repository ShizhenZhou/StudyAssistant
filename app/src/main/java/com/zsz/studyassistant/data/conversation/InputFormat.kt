package com.zsz.studyassistant.data

import kotlinx.serialization.Serializable

@Serializable
enum class InputTextStyle { BOLD, ITALIC, UNDERLINE, STRIKE, SUPERSCRIPT, SUBSCRIPT }

@Serializable
enum class InputAlignment { START, CENTER, END, JUSTIFY }

@Serializable
data class InputStyleRange(val start: Int, val end: Int, val style: InputTextStyle)

@Serializable
data class InputFormat(
    val alignment: InputAlignment = InputAlignment.START,
    val spans: List<InputStyleRange> = emptyList()
) {
    internal fun stylesAt(start: Int, end: Int): Set<InputTextStyle> =
        spans.filter { if (start == end) it.start < start && start < it.end else it.start <= start && it.end >= end }
            .mapTo(mutableSetOf()) { it.style }

    internal fun toggle(start: Int, end: Int, style: InputTextStyle): InputFormat {
        val remove = style in stylesAt(start, end)
        val opposite = style.opposite
        val ranges = spans.flatMap { span ->
            if (span.style == style || (!remove && span.style == opposite)) span.outside(start, end) else listOf(span)
        }
        return withSpans(if (remove) ranges else ranges + InputStyleRange(start, end, style))
    }

    internal fun replace(start: Int, end: Int, inserted: Int, styles: Set<InputTextStyle>): InputFormat {
        val shift = inserted - (end - start)
        val updated = spans.flatMap { span ->
            span.outside(start, end).map {
                if (it.start >= end) it.copy(start = it.start + shift, end = it.end + shift) else it
            }
        }
        val additions = if (inserted == 0) emptyList() else styles.map { InputStyleRange(start, start + inserted, it) }
        return withSpans(updated + additions)
    }

    internal fun forSubstring(start: Int, end: Int): InputFormat = copy(spans = spans.mapNotNull {
        val left = maxOf(start, it.start)
        val right = minOf(end, it.end)
        if (left < right) it.copy(start = left - start, end = right - start) else null
    })

    internal fun forQuote(source: String, excerpt: String, start: Int, end: Int): InputFormat {
        if (start in 0..source.length && end in start..source.length && end - start == excerpt.length &&
            source.regionMatches(start, excerpt, 0, excerpt.length)) return forSubstring(start, end)
        val match = source.indexOf(excerpt)
        return if (match >= 0 && match == source.lastIndexOf(excerpt)) forSubstring(match, match + excerpt.length)
        else copy(spans = emptyList())
    }

    internal fun bounded(length: Int): InputFormat =
        copy(spans = spans.take(MAX_SPANS).filter { it.start in 0 until it.end && it.end <= length })

    /** Carry explicit mathematical baselines into the request without changing the saved text. */
    internal fun withScriptNotation(text: String): String {
        val scripts = bounded(text.length).spans.filter { it.style.opposite != null }.sortedBy { it.start }
        if (scripts.isEmpty()) return text
        return buildString {
            var cursor = 0
            for (span in scripts) {
                if (span.start < cursor) continue
                append(text, cursor, span.start)
                val tag = if (span.style == InputTextStyle.SUPERSCRIPT) "sup" else "sub"
                append('<').append(tag).append('>')
                append(text, span.start, span.end)
                append("</").append(tag).append('>')
                cursor = span.end
            }
            append(text, cursor, text.length)
        }
    }

    private fun withSpans(ranges: List<InputStyleRange>): InputFormat {
        val merged = ranges.groupBy { it.style }.values.flatMap { sameStyle ->
            val runs = mutableListOf<InputStyleRange>()
            sameStyle.sortedBy { it.start }.forEach { range ->
                val last = runs.lastOrNull()
                if (last != null && last.end >= range.start)
                    runs[runs.lastIndex] = last.copy(end = maxOf(last.end, range.end))
                else runs.add(range)
            }
            runs
        }
        return copy(spans = merged.sortedBy { it.start }.take(MAX_SPANS))
    }

    private fun InputStyleRange.outside(start: Int, end: Int): List<InputStyleRange> {
        if (this.end <= start || this.start >= end) return listOf(this)
        return listOfNotNull(
            copy(end = start).takeIf { this.start < start },
            copy(start = end).takeIf { this.end > end }
        )
    }

    companion object {
        private const val MAX_SPANS = 2048
    }
}

internal val InputTextStyle.opposite: InputTextStyle?
    get() = when (this) {
        InputTextStyle.SUPERSCRIPT -> InputTextStyle.SUBSCRIPT
        InputTextStyle.SUBSCRIPT -> InputTextStyle.SUPERSCRIPT
        else -> null
    }

internal data class InputTextEdit(val start: Int, val end: Int, val inserted: Int)

/** Use the caret to disambiguate a change among identical letters, then fall back to a single diff. */
internal fun inputTextEdit(before: String, after: String, oldStart: Int, oldEnd: Int, newEnd: Int): InputTextEdit {
    val delta = after.length - before.length
    val candidateStart = minOf(oldStart, newEnd)
    val candidateEnd = if (oldStart != oldEnd) oldEnd
        else if (delta < 0) candidateStart - delta else oldEnd
    val inserted = candidateEnd - candidateStart + delta
    if (candidateStart in 0..after.length && candidateEnd in candidateStart..before.length &&
        inserted >= 0 && candidateStart + inserted == newEnd &&
        before.regionMatches(0, after, 0, candidateStart) &&
        before.regionMatches(candidateEnd, after, newEnd, before.length - candidateEnd)) {
        return InputTextEdit(candidateStart, candidateEnd, inserted)
    }
    var prefix = 0
    while (prefix < minOf(before.length, after.length) && before[prefix] == after[prefix]) prefix++
    var suffix = 0
    while (suffix < minOf(before.length, after.length) - prefix &&
        before[before.lastIndex - suffix] == after[after.lastIndex - suffix]) suffix++
    return InputTextEdit(prefix, before.length - suffix, after.length - prefix - suffix)
}
