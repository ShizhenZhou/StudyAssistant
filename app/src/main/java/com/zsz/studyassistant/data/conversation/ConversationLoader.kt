package com.zsz.studyassistant.data

import android.util.Base64
import com.zsz.studyassistant.ChatItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Reads legacy/current messages and images without changing the visible conversation. */
internal class ConversationLoader(private val dao: QuestionDao) {
    private val json = Json { ignoreUnknownKeys = true }
    data class LoadedConversation(
        val messages: List<ChatItem>,
        val imageKeys: List<String>,
        val direct: List<ByteArray>,
        val grading: Boolean,
        val legacyImages: Boolean
    )

    suspend fun readConversation(
        text: String, answer: String, conversation: String?, primary: ByteArray?, grading: Boolean,
        notebookId: QuestionId? = null, historyImages: String? = null, decodeImages: Boolean = true,
        recognizeLegacyGrading: Boolean = false
    ): LoadedConversation = withContext(Dispatchers.Default) {
        val parsed = runCatching { json.decodeFromString<List<ChatItem>>(conversation.orEmpty()) }.getOrNull()
        val messages = parsed.orEmpty().ifEmpty { listOf(ChatItem(0, "question", text), ChatItem(1, "assistant", answer)) }
        val embedded = parsed?.firstOrNull { it.role == "question" }?.images
            ?: if (parsed == null) questionImageBase64(conversation) else emptyList()
        val primaryKey = primary?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        val candidates = historyImageKeys(historyImages) + embedded
        val fallback = mergeImageKeys(primaryKey, candidates)
        val stored = notebookId?.let { dao.imagesForQuestion(it) }.orEmpty().associate {
            Base64.encodeToString(it.bytes, Base64.NO_WRAP) to it.bytes
        }
        val keys = mergeImageKeys(null, stored.keys.toList() + fallback)
        val isGrade = if (recognizeLegacyGrading) reviewGradingInput(grading, text, messages, keys) != null
            else gradingInput(grading, text, messages, keys) != null
        if (notebookId == null && decodeImages && !isGrade) {
            val restored = recoverHistoryImages(primaryKey, primary, candidates)
            return@withContext LoadedConversation(messages, restored.keys.toList(), restored.values.toList(), false, false)
        }
        val bytes = if (isGrade || !decodeImages) emptyList() else keys.mapNotNull { key ->
            stored[key] ?: if (key == primaryKey) primary else runCatching { Base64.decode(key, Base64.NO_WRAP) }.getOrNull()
        }
        LoadedConversation(messages, keys, bytes, isGrade,
            notebookId != null && stored.size < MAX_QUESTION_IMAGES && fallback.any { it !in stored })
    }

}

/** Damage to the optional image list must not prevent opening the rest of an older record. */
internal fun historyImageKeys(extraImages: String?): List<String> {
    val extras = extraImages?.let {
        try { Json.parseToJsonElement(it) as? JsonArray } catch (_: IllegalArgumentException) { null }
    }.orEmpty()
    return extras.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
}

internal fun recoverHistoryImages(primaryKey: String?, primary: ByteArray?,
                                  candidates: List<String>): Map<String, ByteArray> {
    val images = linkedMapOf<String, ByteArray>()
    if (!primaryKey.isNullOrBlank() && primary != null && primary.isNotEmpty()) images[primaryKey] = primary
    for (key in candidates) {
        if (images.size >= MAX_QUESTION_IMAGES) break
        // Accept whitespace from older Base64 encoders with wrapped lines.
        val normalized = if (key.any(Char::isWhitespace)) key.filterNot(Char::isWhitespace) else key
        if (normalized.isEmpty() || normalized in images) continue
        val bytes = try {
            java.util.Base64.getDecoder().decode(normalized)
        } catch (_: IllegalArgumentException) { continue }
        if (bytes.isNotEmpty()) images[normalized] = bytes
    }
    return images
}
