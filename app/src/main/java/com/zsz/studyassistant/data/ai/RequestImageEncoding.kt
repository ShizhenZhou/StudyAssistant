package com.zsz.studyassistant.data

import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private fun JsonElement.isImagePart(): Boolean = (this as? JsonObject)?.get("type") == JsonPrimitive("image_url")

internal fun DeepSeekMessage.hasInlineImages(): Boolean = (content as? JsonArray)?.any { it.isImagePart() } == true

/** Lower bound for sizing when inline images may be replaced by remote references. */
internal fun DeepSeekMessage.withoutInlineImages(): DeepSeekMessage = if (hasInlineImages())
    copy(content = JsonArray((content as JsonArray).filterNot { it.isImagePart() })) else this

/** Keep the original question, the latest user turn, and all earlier text and documents. */
internal fun withoutOlderRequestImages(messages: List<DeepSeekMessage>): List<DeepSeekMessage> {
    val first = messages.indexOfFirst { it.role == "user" }
    val last = messages.indexOfLast { it.role == "user" }
    return messages.mapIndexed { index, message ->
        if (index == first || index == last || message.role != "user" || !message.hasInlineImages()) message
        else message.withoutInlineImages()
    }
}

/** Bounded, memory-only derived content. Call from the request preparation dispatcher. */
internal object RequestImageEncoding {
    private const val MAX_BYTES = 16 * 1024 * 1024
    private val entries = LinkedHashMap<String, String>(8, .75f, true)
    private var bytes = 0

    @Synchronized fun encode(source: ByteArray): String {
        val key = MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) }
        entries[key]?.let { return it }
        val encoded = Base64.getEncoder().encodeToString(source)
        val weight = encoded.length.toLong() * 2
        if (weight <= MAX_BYTES) {
            while (entries.isNotEmpty() && (bytes + weight > MAX_BYTES || entries.size >= 8)) {
                bytes -= entries.remove(entries.keys.first())!!.length * 2
            }
            entries[key] = encoded
            bytes += weight.toInt()
        }
        return encoded
    }
}
