package com.zsz.studyassistant.data

import com.zsz.studyassistant.QuoteAnchor
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class InputDraftStoreTest {
    @Test fun editingDraftSurvivesReopenWithoutReplacingTheOrdinaryDraft() = withStore { directory, store ->
        val id = QuestionIdentity.create(1000)
        val key = InputDraftStore.editKey(id)
        val ordinary = InputDraftMetadata(id, "ordinary unsent question")
        val target = SentMessageDraftTarget("last-message", "original-revision")
        val edit = InputDraftMetadata(key, images = listOf(InputImageMetadata("fixture://image", "corrected OCR")),
            editTarget = target)
        store.write(InputDraftSnapshot(ordinary))
        store.write(InputDraftSnapshot(edit, listOf(byteArrayOf(1, 2, 3))))
        val reopened = InputDraftStore(directory)
        assertEquals(edit, reopened.read(key)?.metadata)
        assertArrayEquals(byteArrayOf(1, 2, 3), reopened.read(key)?.images?.single())
        // Clearing all content is still an explicit edit, not a deleted draft.
        val clearedContent = edit.copy(images = emptyList())
        reopened.write(InputDraftSnapshot(clearedContent))
        assertEquals(clearedContent, reopened.read(key)?.metadata)
        assertThrows(IllegalArgumentException::class.java) {
            reopened.write(InputDraftSnapshot(clearedContent.copy(key = id)))
        }
        reopened.clear(key)
        assertNull(reopened.read(key))
        assertEquals(ordinary, reopened.read(id)?.metadata)
    }

    @Test fun explicitStylesKeepLiteralTextAndRoundTripWithTheDraft() = withStore { directory, store ->
        val text = "  x_1 and x_2  "
        val format = InputFormat(alignment = InputAlignment.CENTER)
            .toggle(2, 5, InputTextStyle.BOLD).toggle(4, 5, InputTextStyle.SUBSCRIPT)
        val quote = "x_1"
        val quoteFormat = format.forQuote(text, quote, 2, 5)
        val metadata = InputDraftMetadata(InputDraftStore.NEW_ASK, text, quote = quote, format = format, quoteFormat = quoteFormat)
        store.write(InputDraftSnapshot(metadata))
        assertEquals(metadata, InputDraftStore(directory).read(InputDraftStore.NEW_ASK)?.metadata)
        assertEquals("  x_<sub>1</sub> and x_2  ", format.withScriptNotation(text))
        assertEquals(listOf(InputStyleRange(0, 3, InputTextStyle.BOLD), InputStyleRange(2, 3, InputTextStyle.SUBSCRIPT)),
            quoteFormat.spans)
        assertEquals(quoteFormat, format.forQuote(text, quote, -1, -1))
        assertTrue(format.forQuote("x_1 x_1", quote, -1, -1).spans.isEmpty())
    }

    @Test fun editUsesTheCaretWhenDifferentStylesTouchIdenticalLetters() {
        val bold = InputTextStyle.BOLD
        val italic = InputTextStyle.ITALIC
        val format = InputFormat(spans = listOf(InputStyleRange(1, 3, bold)))
        val edit = inputTextEdit("aaa", "aaaa", 1, 1, 2)
        assertEquals(InputTextEdit(1, 1, 1), edit)
        val inserted = format.replace(edit.start, edit.end, edit.inserted, setOf(italic))
        assertEquals(listOf(InputStyleRange(1, 2, italic), InputStyleRange(2, 4, bold)), inserted.spans)
        assertEquals(format, inserted.replace(1, 2, 0, emptySet()))
        val superscript = format.toggle(1, 2, InputTextStyle.SUPERSCRIPT)
            .toggle(1, 2, InputTextStyle.SUBSCRIPT)
        assertEquals(setOf(bold, InputTextStyle.SUBSCRIPT), superscript.stylesAt(1, 2))
    }

    private fun withStore(block: (File, InputDraftStore) -> Unit) {
        val directory = Files.createTempDirectory("input-draft-fixture").toFile()
        try { block(directory, InputDraftStore(directory)) } finally { directory.deleteRecursively() }
    }
    @Test fun roundTripPreservesQuoteImageOcrAndDocumentSelections() = withStore { directory, store ->
        val hash = "a".repeat(64)
        val metadata = InputDraftMetadata(InputDraftStore.NEW_ASK, "unsent synthetic text", "quote",
            QuoteAnchor("message", "body", 1, 6, "hash"), listOf(InputImageMetadata("content://fixture/image", "corrected OCR")),
            listOf(ConversationDocument(hash, "fixture.pdf", 10, pages = listOf(0, 2)),
                ConversationDocument("b".repeat(64), "fixture.xlsx", 20, sheets = listOf("Sheet1"))), excludedHashes = setOf(hash))
        store.write(InputDraftSnapshot(metadata, listOf(byteArrayOf(1, 2, 3))))
        val restored = InputDraftStore(directory).read(InputDraftStore.NEW_ASK)!!
        assertEquals(metadata, restored.metadata)
        assertArrayEquals(byteArrayOf(1, 2, 3), restored.images.single())
        assertEquals(setOf(hash, "b".repeat(64)), store.documentHashes())
    }
    @Test fun corruptionBlocksOverwriteAndCleanupUntilExplicitDiscard() = withStore { directory, store ->
        val file = File(directory, "${InputDraftStore.NEW_ASK}.input").apply { writeText("broken original") }
        val old = file.readBytes()
        assertThrows(Exception::class.java) { store.read(InputDraftStore.NEW_ASK) }
        assertThrows(Exception::class.java) { store.write(InputDraftSnapshot(InputDraftMetadata(InputDraftStore.NEW_ASK, "replacement"))) }
        assertThrows(Exception::class.java) { store.documentHashes() }
        assertArrayEquals(old, file.readBytes())
        store.clear(InputDraftStore.NEW_ASK)
        assertNull(store.read(InputDraftStore.NEW_ASK))
        repeat(InputDraftStore.MAX_DRAFTS) { File(directory, "abandoned-$it.new").writeText("interrupted write") }
        assertThrows(Exception::class.java) { store.write(InputDraftSnapshot(InputDraftMetadata(InputDraftStore.NEW_ASK, "over capacity"))) }
    }
    @Test fun queuedSendClearCannotResurrectOrEraseAnotherSession() = withStore { directory, store -> runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val failures = mutableListOf<String>()
        val queue = InputDraftPersistence(store, scope, { failures += it }, {})
        val a = InputDraftStore.NEW_ASK
        val b = QuestionIdentity.create()
        try {
            queue.save(InputDraftSnapshot(InputDraftMetadata(a, "old pending")))
            queue.save(InputDraftSnapshot(InputDraftMetadata(a, "last unsent text")))
            queue.save(InputDraftSnapshot(InputDraftMetadata(b, "other question")))
            queue.clear(a) // Accepted send replaces old pending generations synchronously.
            withTimeout(5000) { queue.awaitIdle() }
            assertNull(InputDraftStore(directory).read(a))
            assertEquals("other question", InputDraftStore(directory).read(b)!!.metadata.text)
            assertTrue(failures.isEmpty())
            queue.clearAll()
            assertNull(InputDraftStore(directory).read(b))
        } finally { scope.cancel() }
    } }

    @Test fun confirmedEditIsOnDiskAndOnlyConfirmedOrphansAreRemoved() = withStore { directory, store -> runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val queue = InputDraftPersistence(store, scope)
            val id = QuestionIdentity.create()
            val edit = InputDraftStore.editKey(id)
            val ordinary = InputDraftStore.NEW_ASK
            val snapshot = InputDraftSnapshot(InputDraftMetadata(edit, "last change", editTarget = SentMessageDraftTarget("m", null)))
            queue.reserve(edit, "editor")
            assertTrue(withTimeout(5000) { queue.saveAndConfirm(snapshot, "editor") })
            assertEquals(snapshot, InputDraftStore(directory).read(edit))
            store.write(InputDraftSnapshot(InputDraftMetadata(ordinary, "another draft")))
            assertTrue(queue.maintainOrphans(setOf(id), emptySet(), emptySet()).isEmpty())
            val candidates = queue.maintainOrphans(emptySet(), emptySet(), emptySet())
            assertEquals(listOf(edit), candidates.map { it.key })
            queue.maintainOrphans(setOf(id), emptySet(), candidates.toSet())
            assertNotNull(store.read(edit))
            queue.maintainOrphans(emptySet(), emptySet(), candidates.toSet())
            assertNull(store.read(edit))
            assertNotNull(store.read(ordinary))
        } finally { scope.cancel() }
    } }

    @Test fun endedSubscriberCannotCancelWritesOrResurrectANewOwnersSentInput() = withStore { directory, store -> runBlocking {
        val processScope = CoroutineScope(coroutineContext + SupervisorJob())
        val subscriberScope = CoroutineScope(coroutineContext + SupervisorJob())
        val queue = InputDraftPersistence(store, processScope)
        val key = InputDraftStore.NEW_ASK
        try {
            subscriberScope.launch { queue.saveState.collect {} }
            queue.reserve(key, "old-view-model")
            queue.save(InputDraftSnapshot(InputDraftMetadata(key, "last keystroke")), "old-view-model")
            subscriberScope.cancel() // Equivalent to onCleared: only the UI observer is cancelled.
            withTimeout(5000) { queue.awaitIdle() }
            assertEquals("last keystroke", InputDraftStore(directory).read(key)!!.metadata.text)
            queue.reserve(key, "new-view-model")
            queue.clear(key, "new-view-model")
            // A late onStop/observer from the old model must not revive the accepted message.
            queue.save(InputDraftSnapshot(InputDraftMetadata(key, "old delayed snapshot")), "old-view-model")
            withTimeout(5000) { queue.awaitIdle() }
            assertNull(InputDraftStore(directory).read(key))
        } finally { subscriberScope.cancel(); processScope.cancel() }
    } }
}
