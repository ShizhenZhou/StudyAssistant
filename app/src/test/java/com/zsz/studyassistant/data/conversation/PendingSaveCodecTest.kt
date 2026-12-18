package com.zsz.studyassistant.data

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class PendingSaveCodecTest {
    @Test fun initialAnswerDeletionKeepsFollowupsAndRestoresTheOriginalSlot() {
        val items = com.zsz.studyassistant.withStableMessageKeys(listOf(
            com.zsz.studyassistant.ChatItem(0, "question", "q"),
            com.zsz.studyassistant.ChatItem(1, "assistant", "old answer", thinking = "old thought"),
            com.zsz.studyassistant.ChatItem(2, "user", "followup"),
            com.zsz.studyassistant.ChatItem(3, "assistant", "followup answer")))
        assertEquals(items, com.zsz.studyassistant.deleteConversationMessages(items, setOf(0, 1)))
        val deleted = com.zsz.studyassistant.deleteConversationMessages(items, setOf(1))
        assertTrue(deleted[1].answerPending)
        assertEquals("", deleted[1].content)
        assertNull(deleted[1].thinking)
        assertEquals(items.drop(2), deleted.drop(2))
        val serializer = kotlinx.serialization.builtins.ListSerializer(com.zsz.studyassistant.ChatItem.serializer())
        val restored = kotlinx.serialization.json.Json.decodeFromString(serializer,
            kotlinx.serialization.json.Json.encodeToString(serializer, deleted))
        val filled = com.zsz.studyassistant.restoreInitialAnswer(restored, com.zsz.studyassistant.ChatItem(9, "assistant", "new answer"))
        assertEquals(listOf("q", "new answer", "followup", "followup answer"), filled.map { it.content })
        assertFalse(filled[1].answerPending)
        assertNotEquals(items[1].messageKey, filled[1].messageKey)
        assertEquals(items.drop(2), filled.drop(2))
    }
    @Test fun unsavedDraftCannotOverwriteLaterNotebookEdits() {
        val base = listOf(com.zsz.studyassistant.ChatItem(0, "question", "q"),
            com.zsz.studyassistant.ChatItem(1, "assistant", "a"))
        val draft = ConversationDraft(payload.id, 1234, java.util.UUID.randomUUID().toString(),
            "model", "followup", "ask", "q", false, true, false, true, null,
            emptyList(), base, emptyList())
        val encoded = kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(com.zsz.studyassistant.ChatItem.serializer()), base)
        val row = Question(id=payload.id, createdAt=1234, text="q", answer="a", conversationJson=encoded)
        assertTrue(ConversationDraftCodec.matchesNotebook(draft, row))
        assertFalse(ConversationDraftCodec.matchesNotebook(draft, row.copy(answer="edited")))
        assertFalse(ConversationDraftCodec.matchesNotebook(draft, row.copy(conversationJson="[]")))
        assertFalse(ConversationDraftCodec.matchesNotebook(draft, row.copy(deleted=true)))
        assertTrue(ConversationDraftCodec.matchesNotebook(draft.copy(base=emptyList(), completedChats=base), row))
        val edited = draft.copy(question = "revised", base = listOf(base[0].copy(content = "revised")),
            notebookId = row.id, baseline = PendingSaveCodec.fingerprint(SavePayload.notebook(row)))
        val revisedRow = row.copy(text = "revised", answer = "", conversationJson =
            kotlinx.serialization.json.Json.encodeToString(edited.base))
        assertNotEquals(edited.baseline, PendingSaveCodec.fingerprint(SavePayload.notebook(revisedRow)))
        assertTrue(ConversationDraftCodec.matchesNotebookBase(edited, revisedRow))
        assertFalse(ConversationDraftCodec.matchesNotebookBase(edited, row))
        assertFalse(ConversationDraftCodec.matchesNotebookBase(edited, revisedRow.copy(deleted = true)))
    }
    @Test fun gradingRolesSurviveRestoreAndProtectOnlyOriginalAnswer() {
        val original = com.zsz.studyassistant.ChatItem(0, "question", "conditions", listOf("one", "two", "three"), gradePart="question")
        val answer = com.zsz.studyassistant.ChatItem(1, "user", "answer", listOf("handwriting"), gradePart="answer")
        val result = com.zsz.studyassistant.ChatItem(2, "assistant", "grade")
        val follow = com.zsz.studyassistant.ChatItem(3, "user", "followup", listOf("new-image"))
        val serializer = kotlinx.serialization.builtins.ListSerializer(com.zsz.studyassistant.ChatItem.serializer())
        val items = listOf(original, answer, result, follow)
        val restored = kotlinx.serialization.json.Json.decodeFromString(serializer,
            kotlinx.serialization.json.Json.encodeToString(serializer, items))
        assertEquals(items, restored)
        assertEquals(setOf(0, 1), com.zsz.studyassistant.protectedMessageIndices(restored))
        assertEquals(listOf("one", "two", "three"), questionImageBase64(
            kotlinx.serialization.json.Json.encodeToString(serializer, restored)))
        val input = gradingInput(false, "conditions", restored, emptyList())!!
        assertEquals(GradingInput("conditions", original.images!!, "handwriting"), input)
        val parts = StudyAssistant.gradeUserMessage(input, AiLang.DEFAULT).content as kotlinx.serialization.json.JsonArray
        val sentImages = parts.drop(1).map {
            val image = (it as kotlinx.serialization.json.JsonObject)["image_url"] as kotlinx.serialization.json.JsonObject
            (image.getValue("url") as kotlinx.serialization.json.JsonPrimitive).content.substringAfter("base64,")
        }
        assertEquals(listOf("one", "two", "three", "handwriting"), sentImages)
        val followUp = StudyAssistant.userMessageWithEncodedImages("conditions", input.questionImages)
            .content as kotlinx.serialization.json.JsonArray
        assertEquals(parts.subList(1, 4), followUp.drop(1))
        assertFalse(gradingInput(true, "conditions", listOf(original, follow), listOf("one"))!!.canGrade)
        val old = kotlinx.serialization.json.Json.decodeFromString(com.zsz.studyassistant.ChatItem.serializer(),
            """{"id":0,"role":"question","content":"legacy"}""")
        assertNull(old.gradePart)
        val legacy = old.copy(content = "conditions\nMy answer", images = listOf("handwriting"))
        assertEquals(GradingInput("conditions", emptyList(), "handwriting"),
            gradingInput(true, "conditions", listOf(legacy, follow), emptyList()))
        for (photos in listOf(listOf("photo"), listOf("photo", "answer"))) {
            assertEquals(GradingInput(null, listOf("photo"), photos.getOrNull(1)),
                gradingInput(true, "legacy", listOf(old, follow), photos))
        }
        assertNull(gradingInput(false, "legacy", listOf(old, follow), listOf("photo", "second question photo")))
    }
    @Test fun savedReviewSeparatesLegacyAnswerFromQuestion() {
        val legacy = com.zsz.studyassistant.ChatItem(0, "question", "題目 + 我的作答",
            listOf("question-photo", "answer-photo"), ocrCorrections = listOf("Solve x^2=4", "x=2"))
        assertEquals(GradingInput("Solve x^2=4", listOf("question-photo"), "answer-photo"),
            reviewGradingInput(false, legacy.content, listOf(legacy), legacy.images.orEmpty()))
        assertEquals(GradingInput("", listOf("question-photo"), "answer-photo"),
            reviewGradingInput(false, legacy.content, listOf(legacy.copy(ocrCorrections = listOf(null, "x=2"))),
                legacy.images.orEmpty()))

        val redo = legacy.copy(content = "Conditions\nMy answer", images = listOf("answer-photo"),
            ocrCorrections = emptyList())
        assertEquals(GradingInput("Conditions", emptyList(), "answer-photo"),
            reviewGradingInput(false, "Conditions", listOf(redo), redo.images.orEmpty()))

        val separated = legacy.copy(content = "Conditions", images = listOf("first", "second"), gradePart = "question")
        val answer = com.zsz.studyassistant.ChatItem(1, "user", "My answer", listOf("answer-photo"), gradePart = "answer")
        assertEquals(GradingInput("Conditions", listOf("first", "second"), "answer-photo"),
            reviewGradingInput(false, "Conditions", listOf(separated, answer), separated.images.orEmpty()))
        assertNull(reviewGradingInput(false, "Conditions", listOf(separated.copy(gradePart = null)),
            separated.images.orEmpty()))
    }
    @Test fun savedSinglePhotoReviewUsesOcrWithoutSolveHistory() {
        val saved = com.zsz.studyassistant.ChatItem(0, "question", "题目", listOf("question-photo"),
            ocrCorrections = listOf("Solve x² = 4"))
        assertEquals(GradingInput("Solve x² = 4", listOf("question-photo"), null),
            reviewGradingInput(false, saved.content, listOf(saved), saved.images.orEmpty()))
        assertNull(reviewGradingInput(false, saved.content, listOf(saved.copy(ocrCorrections = emptyList())),
            saved.images.orEmpty()))
        val ordinary = saved.copy(content = "Question", images = listOf("first", "second"))
        assertNull(reviewGradingInput(false, ordinary.content, listOf(ordinary), ordinary.images.orEmpty()))
    }
    @Test fun originalNotebookSuggestionsSurviveReopening() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val original = NotebookSuggestions("物理", listOf("电场", "电势"))
        val chats = listOf(
            com.zsz.studyassistant.ChatItem(0, "question", "题目"),
            com.zsz.studyassistant.ChatItem(1, "assistant", "解答", notebookSuggestions = original),
            com.zsz.studyassistant.ChatItem(2, "assistant", "分类：数学\n知识点：函数")
        )
        val restored = json.decodeFromString<List<com.zsz.studyassistant.ChatItem>>(json.encodeToString(chats))
        assertEquals(original, firstAnswerSuggestions(restored, NotebookSuggestions("其他", listOf("旧标签"))))
        for (lang in com.zsz.studyassistant.ui.UiLang.entries) {
            val hint = com.zsz.studyassistant.ui.stringsFor(lang)["solve.tagsHint"]
            val legacy = listOf(com.zsz.studyassistant.ChatItem(1, "assistant", "旧解答" + hint + "电场、 电势"))
            assertEquals(original, firstAnswerSuggestions(legacy, NotebookSuggestions("物理")))
        }
        val raw = listOf(com.zsz.studyassistant.ChatItem(1, "assistant", "分类：物理\n知识点：电场、电势\n解答：内容"))
        assertEquals(original, firstAnswerSuggestions(raw))
    }

    @Test fun quotedConversationRetainsFullContentAcrossSaveAndRestore() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val legacySource = com.zsz.studyassistant.ChatItem(1, "assistant", "Formula: \\(x^2\\)")
        val source = com.zsz.studyassistant.withStableMessageKeys(listOf(legacySource)).single()
        val anchor = com.zsz.studyassistant.QuoteAnchor(source.messageKey!!, "body", 9, 16, "a".repeat(64))
        val quote = com.zsz.studyassistant.QuotedFollowUp("Formula: \\(x^2\\)", "Why?", anchor)
        val message = com.zsz.studyassistant.ChatItem(2, "user", quote.text + "\n\n" + quote.question, quote = quote)
        val encoded = json.encodeToString(com.zsz.studyassistant.ChatItem.serializer(), message)
        val fragment = message.copy(quote = quote.copy(text = "x", anchor = anchor.copy(visualMath = true)))
        val fragmentJson = json.encodeToString(com.zsz.studyassistant.ChatItem.serializer(), fragment)
        assertEquals(fragment, json.decodeFromString(com.zsz.studyassistant.ChatItem.serializer(), fragmentJson))
        val entry = PendingSave(SaveTarget.NOTEBOOK, payload.copy(conversationJson = "[$encoded]"), PendingSaveCodec.fingerprint(payload))
        val restored = PendingSaveCodec.decode(PendingSaveCodec.encode(entry))
        assertEquals(entry.payload.conversationJson, restored.payload.conversationJson)
        assertEquals(message, json.decodeFromString(com.zsz.studyassistant.ChatItem.serializer(), encoded))
        val legacy = """{"id":2,"role":"user","content":"old follow-up"}"""
        assertNull(json.decodeFromString(com.zsz.studyassistant.ChatItem.serializer(), legacy).quote)
        // Older clients ignore quote metadata and continue reading the complete content.
        val legacyView = json.parseToJsonElement(encoded) as kotlinx.serialization.json.JsonObject
        assertEquals(quote.text + "\n\n" + quote.question,
            (legacyView["content"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(source, com.zsz.studyassistant.withStableMessageKeys(listOf(source)).single())
        val restoredSource = json.decodeFromString(com.zsz.studyassistant.ChatItem.serializer(),
            json.encodeToString(com.zsz.studyassistant.ChatItem.serializer(), source))
        assertEquals(anchor.messageKey, restoredSource.messageKey)
        // Reused numeric IDs and imported duplicate keys must never redirect an old quote to a new message.
        val afterDelete = com.zsz.studyassistant.withStableMessageKeys(listOf(legacySource)).single()
        assertNotEquals(source.messageKey, afterDelete.messageKey)
        val duplicates = com.zsz.studyassistant.withStableMessageKeys(listOf(source, source.copy(id = 2)))
        assertEquals(2, duplicates.map { it.messageKey }.distinct().size)
        assertTrue(duplicates.none { it.messageKey == source.messageKey })
        // A hidden duplicate question shifts display indices; deletion must still target the selected key.
        val stored = com.zsz.studyassistant.withStableMessageKeys(listOf(
            legacySource.copy(id = 0, role = "question", content = "q"),
            legacySource.copy(id = 1, role = "question", content = "q"), source, message))
        val displayed = listOf(null, stored[0].messageKey, stored[2].messageKey, stored[3].messageKey)
        assertEquals(listOf(null, 0, 2, 3), com.zsz.studyassistant.messageIndicesForKeys(stored, displayed))
        assertEquals(listOf(null, 0, 2, null), com.zsz.studyassistant.messageIndicesForKeys(stored.dropLast(1), displayed))
        assertEquals(listOf(null), com.zsz.studyassistant.messageIndicesForKeys(listOf(source, source), listOf(source.messageKey)))
    }
    private val payload = SavePayload(QuestionIdentity.create(1234), 1234, "question", "answer", "[]")
    @Test fun roundTripRetainsAnswerIdentityAndBase() {
        val entry = PendingSave(SaveTarget.NOTEBOOK, payload, PendingSaveCodec.fingerprint(payload.copy(answer = "old")))
        assertEquals(entry, PendingSaveCodec.decode(PendingSaveCodec.encode(entry)))
    }
    @Test fun changedAnswerCannotMatchOriginalBase() {
        assertNotEquals(PendingSaveCodec.fingerprint(payload), PendingSaveCodec.fingerprint(payload.copy(answer = "new")))
    }
    @Test fun historyImagesRoundTripWithoutAndroidBase64() {
        val row = SolveSession(payload.id, 1234, 2000, "ask", "q", "a", imageBytes = byteArrayOf(0, 7, -1))
        val restored = SavePayload.history(row).historyRow(null)
        assertEquals(row.id, restored.id)
        assertArrayEquals(row.imageBytes, restored.imageBytes)
    }
    @Test fun invalidIdentityAndFormatAreRejected() {
        for (entry in listOf(PendingSave(SaveTarget.HISTORY, payload.copy(id = "12"), null),
            PendingSave(SaveTarget.HISTORY, payload, null, version = 2),
            PendingSave(SaveTarget.HISTORY, payload.copy(createdAt = 99), null))) {
            try { PendingSaveCodec.encode(entry); fail("Invalid journal accepted") } catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun unavailableBaseIsPreservedWithoutPretendingToMatch() {
        val entry = PendingSave(SaveTarget.NOTEBOOK, payload, "unavailable")
        assertEquals("unavailable", PendingSaveCodec.decode(PendingSaveCodec.encode(entry)).expected)
        assertNotEquals(entry.expected, PendingSaveCodec.fingerprint(payload))
    }
}
