package com.zsz.studyassistant.data

import kotlinx.serialization.Serializable

@Serializable
data class SentInputMetadata(
    val authoredTextLength: Int,
    val imageCorrections: List<String?> = emptyList(),
    val editRevision: String? = null
)

internal data class EditableMessageText(val text: String, val corrections: List<String?> = emptyList())

/** Older direct questions/follow-ups stored generated OCR blocks at the end of the authored text. */
internal fun splitLegacyMessageOcr(body: String, imageCount: Int, labels: (Int) -> Set<String>): EditableMessageText {
    val headings = (1..imageCount).flatMap { number -> labels(number).map { it to number } }.toMap()
    val blocks = body.split("\n\n")
    val markers = blocks.mapIndexedNotNull { index, block ->
        headings[block.substringBefore('\n')]?.let { index to it }
    }
    if (markers.isEmpty() || markers.zipWithNext().any { (a, b) -> a.second >= b.second })
        return EditableMessageText(body)
    val corrections = MutableList<String?>(imageCount) { null }
    for ((markerIndex, marker) in markers.withIndex()) {
        val (start, imageNumber) = marker
        val end = markers.getOrNull(markerIndex + 1)?.first ?: blocks.size
        val correction = blocks.subList(start, end).joinToString("\n\n").substringAfter('\n', "")
        if (correction.isBlank()) return EditableMessageText(body)
        corrections[imageNumber - 1] = correction
    }
    return EditableMessageText(blocks.take(markers.first().first).joinToString("\n\n"), corrections)
}
