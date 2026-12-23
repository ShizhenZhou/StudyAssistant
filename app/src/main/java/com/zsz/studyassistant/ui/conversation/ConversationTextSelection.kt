package com.zsz.studyassistant.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import android.widget.Toast
import org.json.JSONObject
import com.zsz.studyassistant.ChatItem
import com.zsz.studyassistant.data.InputFormat

data class QuoteSelection(
    val text: String,
    val anchor: com.zsz.studyassistant.QuoteAnchor? = null,
    val inputFormat: com.zsz.studyassistant.data.InputFormat? = null
)

internal fun ChatItem.usesConversationMarkdown(modelTranscribedQuestion: Boolean): Boolean =
    role == "assistant" || (role == "question" && inputFormat == null && modelTranscribedQuestion)

/** Recover the format of pre-v0.7.7.2 excerpts when the same conversation still has their source. */
internal fun conversationQuoteFormats(items: List<ChatItem>, modelTranscribedQuestion: Boolean): Map<String, InputFormat> {
    val sources = mutableMapOf<String, ChatItem>()
    val formats = mutableMapOf<String, InputFormat>()
    for (item in items) {
        val key = item.messageKey ?: continue
        val quote = item.quote
        val anchor = quote?.anchor
        val source = anchor?.let { sources[it.messageKey] }
        val format = quote?.inputFormat ?: if (source == null || anchor == null || quote == null) null else {
            val sourceText: String?
            val sourceFormat: InputFormat?
            when (anchor.scope) {
                "body" -> {
                    sourceText = source.quote?.question ?: source.content
                    sourceFormat = if (source.usesConversationMarkdown(modelTranscribedQuestion)) null
                        else source.inputFormat ?: InputFormat()
                }
                "quote" -> {
                    sourceText = source.quote?.text
                    sourceFormat = formats[anchor.messageKey]
                }
                "thinking" -> {
                    sourceText = source.thinking
                    sourceFormat = InputFormat()
                }
                else -> {
                    sourceText = null
                    sourceFormat = null
                }
            }
            if (sourceText != null) sourceFormat?.forQuote(sourceText, quote.text, anchor.start, anchor.end) else null
        }
        if (format != null) formats[key] = format
        sources[key] = item
    }
    return formats
}

/** Keep Chromium's selection handles and expose actions for the selected message. */
internal open class ConversationTextSelection(context: Context) : WebView(context) {
    var bookmarkLabel: String = ""
    var bookmarkEnabled = false
    var findPdfLabel: String = ""
    var findPdfEnabled = false
    var onBookmark: (Int, String, String, JSONObject) -> Unit = { _, _, _, _ -> }
    var onFindPdf: (Int, String, String, JSONObject) -> Unit = { _, _, _, _ -> }
    var quoteLabel: String = ""
    var selectionHint: String = ""
    var quoteEnabled: Boolean = false
    var onQuote: (Int, String, String, JSONObject) -> Unit = { _, _, _, _ -> }
    var editLabel: String = ""
    var editableMessageKey: String? = null
        set(value) {
            if (field == value) return
            field = value
            activeSelectionMode?.invalidate()
        }
    var onEditMessage: (String) -> Unit = {}
    private var activeSelectionMode: ActionMode? = null
    private var selectedMessageKey = ""

    fun updateSelectedMessage(key: String) {
        if (selectedMessageKey == key) return
        selectedMessageKey = key
        activeSelectionMode?.invalidate()
    }

    override fun startActionMode(callback: ActionMode.Callback): ActionMode? =
        super.startActionMode(wrap(callback))

    override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? =
        super.startActionMode(wrap(callback), type)

    private fun wrap(callback: ActionMode.Callback): ActionMode.Callback =
        if (callback is SelectionCallback) callback else SelectionCallback(callback)

    private inner class SelectionCallback(val delegate: ActionMode.Callback) : ActionMode.Callback2() {
        private fun updateMenu(menu: Menu) {
            val item = menu.findItem(QUOTE_ID) ?: menu.add(Menu.NONE, QUOTE_ID, 0, quoteLabel).apply {
                // Floating toolbars prioritize required actions over optional/overflow items.
                // Keep system actions intact; OEM assist actions may still take the first slot.
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
            }
            val edit = menu.findItem(EDIT_ID) ?: menu.add(Menu.NONE, EDIT_ID, 1, editLabel).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
            }
            edit.title = editLabel
            edit.isVisible = editableMessageKey == selectedMessageKey
            listOf(Triple(BOOKMARK_ID, bookmarkLabel, bookmarkEnabled), Triple(FIND_PDF_ID, findPdfLabel, findPdfEnabled)).forEach { (id, label, enabled) ->
                val extra = menu.findItem(id) ?: menu.add(Menu.NONE, id, 2, label).apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM) }
                extra.title = label
                extra.isVisible = enabled
            }
            item.title = quoteLabel
            item.isVisible = quoteEnabled
        }

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            if (!delegate.onCreateActionMode(mode, menu)) return false
            activeSelectionMode = mode
            updateMenu(menu)
            evaluateJavascript("window.dshSelectedMessageKey ? window.dshSelectedMessageKey() : null;") { result ->
                if (activeSelectionMode === mode) {
                    updateSelectedMessage(runCatching { org.json.JSONTokener(result).nextValue() as? String }.getOrNull().orEmpty())
                }
            }
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            delegate.onPrepareActionMode(mode, menu)
            updateMenu(menu)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (activeSelectionMode !== mode) return true
            val messageKey = selectedMessageKey
            if (item.itemId == android.R.id.selectAll) {
                // Select this message's text, not the entire conversation and hidden controls.
                evaluateJavascript("window.dshSelectMessageText && window.dshSelectMessageText(${JSONObject.quote(messageKey)});") { result ->
                    if (result != "true" && activeSelectionMode === mode && selectedMessageKey == messageKey)
                        delegate.onActionItemClicked(mode, item)
                }
                return true
            }
            if (item.itemId !in setOf(QUOTE_ID, EDIT_ID, BOOKMARK_ID, FIND_PDF_ID, android.R.id.copy)) {
                return delegate.onActionItemClicked(mode, item)
            }
            val bookmarking = item.itemId == BOOKMARK_ID
            val findingPdf = item.itemId == FIND_PDF_ID
            val quoting = item.itemId == QUOTE_ID
            val editing = item.itemId == EDIT_ID
            if ((bookmarking && !bookmarkEnabled) || (findingPdf && !findPdfEnabled)) return true
            if (quoting && !quoteEnabled) return true
            // Read before finishing ActionMode: finishing first collapses Chromium's selection.
            evaluateJavascript("window.dshSelectedText ? window.dshSelectedText() : null;") { result ->
                if (activeSelectionMode !== mode || selectedMessageKey != messageKey) return@evaluateJavascript
                val selected = runCatching { JSONObject(result) }.getOrNull()
                val text = selected?.optString("text").orEmpty()
                val key = selected?.optString("messageKey").orEmpty()
                if (messageKey.isNotEmpty() && key != messageKey) return@evaluateJavascript
                if (editing) {
                    if (text.isNotBlank() && key == editableMessageKey) {
                        mode.finish()
                        onEditMessage(key)
                    }
                } else if (text.isNotBlank()) {
                    if (bookmarking || findingPdf) {
                        if (bookmarking && bookmarkEnabled) onBookmark(selected!!.optInt("idx", -1), text, selected.optString("source"), selected)
                        if (findingPdf && findPdfEnabled) onFindPdf(selected!!.optInt("idx", -1), text, selected.optString("source"), selected)
                    } else if (quoting) {
                        if (quoteEnabled) onQuote(selected!!.optInt("idx", -1), text, selected.optString("source"), selected)
                    } else {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText(null, text))
                    }
                    mode.finish()
                } else {
                    if (quoting || bookmarking || findingPdf) Toast.makeText(context, selectionHint, Toast.LENGTH_SHORT).show()
                    else delegate.onActionItemClicked(mode, item)
                }
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (activeSelectionMode === mode) {
                activeSelectionMode = null
                selectedMessageKey = ""
            }
            delegate.onDestroyActionMode(mode)
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (delegate is ActionMode.Callback2) delegate.onGetContentRect(mode, view, outRect)
            else super.onGetContentRect(mode, view, outRect)
        }
    }

    private companion object {
        val QUOTE_ID = View.generateViewId()
        val EDIT_ID = View.generateViewId()
        val BOOKMARK_ID = View.generateViewId()
        val FIND_PDF_ID = View.generateViewId()
    }
}
