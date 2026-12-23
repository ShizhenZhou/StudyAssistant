package com.zsz.studyassistant.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.zsz.studyassistant.data.ConversationDocument
import com.zsz.studyassistant.data.InputAlignment
import com.zsz.studyassistant.data.InputFormat
import com.zsz.studyassistant.data.InputTextStyle
import com.zsz.studyassistant.data.SentMessageDraftTarget
import com.zsz.studyassistant.data.inputTextEdit
import com.zsz.studyassistant.data.opposite
import com.zsz.studyassistant.data.EditableMessageText
import com.zsz.studyassistant.data.splitLegacyMessageOcr
import java.util.UUID

/** Lives with one solve session across Activity recreation; image bytes never enter saved instance state. */
internal class SolveInputDraft(val storageKey: String? = null, val editTarget: SentMessageDraftTarget? = null) {
    val id = UUID.randomUUID().toString()
    var restoring by mutableStateOf(false)
    var restoreFailed by mutableStateOf(false)
    var saveFailed by mutableStateOf(false)
    val editable: Boolean get() = !restoring && !restoreFailed
    var editorValue by mutableStateOf(TextFieldValue())
        private set
    val text: String get() = editorValue.text
    var format by mutableStateOf(InputFormat())
        private set
    fun loadSentMessage(item: com.zsz.studyassistant.ChatItem, imageBytes: List<ByteArray>, imageSlots: List<Int>) {
        val original = item.quote?.question ?: item.content
        val metadata = item.sentInput
        val editable = when {
            metadata != null && metadata.authoredTextLength in 0..original.length ->
                EditableMessageText(original.take(metadata.authoredTextLength), metadata.imageCorrections)
            metadata == null && item.inputFormat != null && imageBytes.isNotEmpty() ->
                splitLegacyMessageOcr(original, item.images?.size ?: imageBytes.size) { number ->
                    UiLang.entries.mapTo(mutableSetOf()) { stringsFor(it).format("ocr.imageText", "n" to number.toString()) }
                }
            else -> EditableMessageText(original)
        }
        editorValue = TextFieldValue(editable.text, TextRange(editable.text.length))
        format = item.inputFormat?.bounded(editable.text.length) ?: InputFormat()
        quote = item.quote?.let { QuoteSelection(it.text, it.anchor, it.inputFormat) }
        documents = item.documents
        excludedDocumentHashes = item.excludedDocumentHashes.toSet()
        val uris = imageBytes.indices.map { Uri.parse("studyassistant-edit://$id/$it") }
        images.putAll(uris.zip(imageBytes))
        uris.zip(imageSlots).forEach { (uri, slot) -> editable.corrections.getOrNull(slot)?.let { correctedTexts[uri] = it } }
        attachments = uris
        restoreIme = true
    }
    private var typingStyles by mutableStateOf<Set<InputTextStyle>?>(null)
    val selectedStyles: Set<InputTextStyle> get() = editorValue.selection.let {
        if (it.collapsed) typingStyles ?: format.stylesAt(it.min, it.max) else format.stylesAt(it.min, it.max)
    }

    fun updateEditor(value: TextFieldValue) {
        val previous = editorValue
        if (value.text != previous.text) {
            val edit = inputTextEdit(previous.text, value.text, previous.selection.min, previous.selection.max, value.selection.max)
            val styles = if (previous.selection.collapsed) typingStyles ?: format.stylesAt(edit.start, edit.start)
                else format.stylesAt(edit.start, edit.end)
            format = format.replace(edit.start, edit.end, edit.inserted, styles)
        } else if (value.selection != previous.selection) {
            typingStyles = null
        }
        editorValue = value
    }

    fun insertText(value: String) {
        val selection = editorValue.selection
        updateEditor(TextFieldValue(text.replaceRange(selection.min, selection.max, value),
            TextRange(selection.min + value.length)))
    }

    fun appendText(value: String) {
        updateEditor(TextFieldValue(text, TextRange(text.length)))
        insertText(value)
    }

    fun toggleStyle(style: InputTextStyle) {
        val selection = editorValue.selection
        if (selection.collapsed) {
            val current = selectedStyles
            typingStyles = if (style in current) current - style else current.filterNot { it == style.opposite }.toSet() + style
        } else {
            format = format.toggle(selection.min, selection.max, style)
        }
    }

    fun align(alignment: InputAlignment) { format = format.copy(alignment = alignment) }
    fun clearFormat() { format = InputFormat(); typingStyles = null }

    fun requestFormat(): InputFormat {
        val trimmed = text.trim()
        val start = text.indexOf(trimmed)
        return format.forSubstring(start, start + trimmed.length)
    }
    var quote by mutableStateOf<QuoteSelection?>(null)
    val images = androidx.compose.runtime.mutableStateMapOf<Uri, ByteArray>()
    val correctedTexts = androidx.compose.runtime.mutableStateMapOf<Uri, String>()
    private var attachmentUris by mutableStateOf<List<Uri>>(emptyList())
    var attachments: List<Uri>
        get() = attachmentUris
        set(value) {
            attachmentUris = value
            images.keys.toList().filterNot { it in value }.forEach { images.remove(it) }
            correctedTexts.keys.toList().filterNot { it in value }.forEach { correctedTexts.remove(it) }
        }
    var importingImages by mutableStateOf(false)
    var documents by mutableStateOf<List<ConversationDocument>>(emptyList())
    var documentSelection by mutableStateOf<ConversationDocument?>(null)
    /** Applies only to historical attachments in the next accepted follow-up. */
    var excludedDocumentHashes by mutableStateOf<Set<String>>(emptySet())
    var importingDocuments by mutableStateOf(false)
    var awaitingDocumentPicker = false
    var awaitingPicker = false
    var fieldFocused = false
    var restoreIme by mutableStateOf(false)

    fun snapshot(): com.zsz.studyassistant.data.InputDraftSnapshot? {
        val key = storageKey ?: return null
        // A picker/crop is not accepted input yet. Only persist complete image/metadata pairs.
        val available = attachments.filter(images::containsKey)
        return com.zsz.studyassistant.data.InputDraftSnapshot(
            com.zsz.studyassistant.data.InputDraftMetadata(key, text, quote?.text, quote?.anchor,
                available.map { com.zsz.studyassistant.data.InputImageMetadata(it.toString(), correctedTexts[it]) },
                documents.toList(), documentSelection, excludedDocumentHashes.toSet(),
                format = format.takeUnless { it == InputFormat() }, quoteFormat = quote?.inputFormat, editTarget = editTarget),
            available.map { images.getValue(it) })
    }

    fun restore(value: com.zsz.studyassistant.data.InputDraftSnapshot) {
        require(value.metadata.key == storageKey && value.metadata.editTarget == editTarget)
        editorValue = TextFieldValue(value.metadata.text, TextRange(value.metadata.text.length))
        format = value.metadata.format?.bounded(text.length) ?: InputFormat()
        typingStyles = null
        quote = value.metadata.quote?.let { QuoteSelection(it, value.metadata.anchor, value.metadata.quoteFormat?.bounded(it.length)) }
        val uris = value.metadata.images.map { Uri.parse(it.uri) }
        images.putAll(uris.zip(value.images))
        value.metadata.images.forEachIndexed { index, item -> item.correctedText?.let { correctedTexts[uris[index]] = it } }
        attachments = uris
        documents = value.metadata.documents
        documentSelection = value.metadata.selection
        excludedDocumentHashes = value.metadata.excludedHashes
    }

    fun clearInput() {
        editorValue = TextFieldValue(); clearFormat(); quote = null; attachments = emptyList(); documents = emptyList()
        documentSelection = null; excludedDocumentHashes = emptySet()
    }

    fun imageCorrections(): List<String?> =
        attachments.filter(images::containsKey).map { correctedTexts[it]?.takeIf(String::isNotBlank) }
}
