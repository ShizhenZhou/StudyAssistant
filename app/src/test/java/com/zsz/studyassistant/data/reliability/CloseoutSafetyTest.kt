package com.zsz.studyassistant.data

import com.zsz.studyassistant.ChatItem
import java.time.*
import java.io.ByteArrayInputStream
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class CloseoutSafetyTest {
    @Test fun classificationPreservesValidFieldsInAMixedReply() {
        assertEquals("物理" to listOf("电场", "电势"), StudyAssistant.parseClassificationReply(
            """{"分类":null,"subject":"新：物理","知识点":[null,{"name":"忽略"},"电场",12,"电场","电势"]}"""))
        assertEquals("物理" to emptyList<String>(), StudyAssistant.parseClassificationReply(
            """{"分类":"物理","知识点":{"malformed":true}}"""))
        assertEquals(null to listOf("电场"), StudyAssistant.parseClassificationReply(
            """{"分类":"物理","知识点":"电场"}""", needCategory = false))
    }

    @Test fun verdictNegationsAndMachineTagsDoNotInvertReviewGrades() {
        assertEquals(2,GradeVerdict.suggestion("正确，未发现错误"))
        assertEquals(0,GradeVerdict.suggestion("Incorrect. Fix the sign."))
        assertEquals(2,GradeVerdict.suggestion("Correct. No errors."))
        assertEquals(0,GradeVerdict.suggestion("不正确，但第二步正确"))
        assertEquals(0,GradeVerdict.suggestion("解答：答案错误。讲解：后续分析"))
        assertEquals(2,GradeVerdict.suggestion("正しいです。誤りはありません"))
        assertEquals(2,GradeVerdict.suggestion("정답입니다"))
        assertNull(GradeVerdict.suggestion("推导中会讨论正确和错误的两种情况"))
        assertEquals(1,GradeVerdict.suggestion("文字正确\n<review_verdict>partial</review_verdict>"))
        assertNull(GradeVerdict.suggestion("<review_verdict>correct</review_verdict>\n<review_verdict>incorrect</review_verdict>"))
        assertNull(GradeVerdict.suggestion("<review_verdict>unknown</review_verdict>"))
    }
    @Test fun naturalDaysSurviveDstAndYesterdayIsNotRoundedToToday() {
        val spring=CalendarDay(LocalDate.of(2026,3,8),ZoneId.of("America/New_York"))
        val fall=CalendarDay(LocalDate.of(2026,11,1),spring.zone)
        assertEquals(23*3600000L,spring.end-spring.start+1)
        assertEquals(25*3600000L,fall.end-fall.start+1)
        assertEquals(spring.date.minusDays(1),spring.dateOf(spring.start-12*3600000L))
        assertEquals(2,ReviewPlanning.recordedStreak(listOf(spring.start,spring.start-12*3600000L),spring))
        assertEquals(1,ReviewPlanning.schedule(0,6).second)
        assertEquals(30,ReviewPlanning.schedule(2,6).second)
        for (day in listOf(spring, fall)) {
            val rows = (-31..1).flatMap { offset ->
                listOf(day.after(offset), day.after(offset + 1) - 1).mapIndexed { index, at ->
                    QuestionStatsRow(QuestionIdentity.create(1000L + (offset + 31) * 2 + index), at, null)
                }
            }
            val excluded = setOf(rows[4].id)
            val alive = rows.filterNot { it.id in excluded }
            val active = rows.first { it.createdAt == day.start }
            val deleted = QuestionIdentity.create(9000)
            val reviews = listOf(Review(active.id, 3, day.end, day.start, 1), Review(deleted, 3, day.start, day.start, 1))
            val stats = StudyStatistics.calculate(rows, reviews, emptyList(), day, excluded)
            val expected = (29 downTo 0).map { back -> alive.count { it.createdAt in day.after(-back) until day.after(1-back) } }
            assertEquals(expected, stats.last30Days)
            assertEquals(expected.takeLast(7), stats.last7Days)
            assertEquals(alive.size, stats.totalQuestions)
            assertEquals(1, stats.todayReviewed)
            assertEquals(1, stats.weekReviewed)
            assertEquals(0, stats.dueNow)
            assertEquals(1, stats.mastery.last().second)
            assertEquals(listOf("未分类" to alive.size), stats.subjects)
        }
    }
    @Test fun selectedReviewQueueRetainsScopeAndOrder() {
        val a=QuestionIdentity.create(1000); val b=QuestionIdentity.create(2000); val c=QuestionIdentity.create(3000)
        assertEquals(listOf(b,c,a),ReviewPlanning.ordered(listOf(a,b,c),1))
        assertEquals(listOf(a),ReviewPlanning.ordered(listOf(a,a),50))
    }
    @Test fun dailyReviewKeepsItsDenominatorAndCountsCommittedRatingsOnce() {
        val day = CalendarDay(LocalDate.of(2026, 11, 22), ZoneId.of("Asia/Shanghai"))
        val due = DailyReviewRow("due", false, day.start, null)
        val later = DailyReviewRow("later", false, day.after(1), null)
        val added = DailyReviewRow("added", false, day.start, null)
        val hidden = DailyReviewRow("hidden", true, day.start, day.start)
        val noSchedule = DailyReviewRow("legacy", false, null, null)
        val previousCompleted = DailyReviewRow("completed", false, day.after(1), day.start)
        val initial = DailyReviewPlan(day.date.toString())
            .reconcile(listOf(due, later, hidden, noSchedule, previousCompleted), day)
        assertEquals(setOf("due", "completed"), initial.planned)
        assertEquals(setOf("later", "hidden", "legacy"), initial.outsidePlan)
        assertEquals(1, initial.completed)
        val rated = due.copy(nextReviewAt = day.after(2), lastReviewedAt = day.start)
        val subsequent = initial.reconcile(listOf(added), day, ratedToday = listOf("due", "later", "hidden"))
        assertEquals(setOf("due", "completed", "added"), subsequent.planned)
        assertEquals(initial.outsidePlan, subsequent.outsidePlan)
        assertEquals(setOf("due", "completed", "later", "hidden"), subsequent.rated)
        assertEquals(2, subsequent.completed)
        assertSame(subsequent, subsequent.reconcile(emptyList(), day, ratedToday = listOf("due", "hidden")))
        val nextDay = CalendarDay(day.date.plusDays(1), day.zone)
        val tomorrow = DailyReviewPlan(nextDay.date.toString()).reconcile(listOf(rated, later, added), nextDay)
        assertEquals(setOf("later", "added"), tomorrow.planned)
        assertEquals(0, tomorrow.completed)
    }
    @Test fun streamCancellationBelongsToOneRequest() {
        var first=0;var second=0
        val a=StreamOwner(); val b=StreamOwner()
        a.attach { first++ }; b.attach { second++ }
        a.cancel();a.finish();a.cancel()
        assertEquals(1,first);assertEquals(0,second)
        b.cancel();assertEquals(1,second)
        val early=StreamOwner();early.cancel();early.attach { first++ };assertEquals(2,first)
    }
    @Test fun archivedSubjectsLeaveReviewCountsAndResumeAfterUnarchive() {
        val day = CalendarDay(LocalDate.of(2027, 1, 2), ZoneId.of("Asia/Shanghai"))
        val rows = listOf(QuestionStatsRow("due", day.start, 2), QuestionStatsRow("rated", day.start, 2),
            QuestionStatsRow("uncategorized", day.start, null))
        val plan = DailyReviewPlan(day.date.toString(), planned = rows.map { it.id }.toSet(), rated = setOf("rated"))
        val archived = setOf(2L)
        val active = plan.forActiveSubjects(rows, archived)
        assertEquals(setOf("uncategorized"), active.planned)
        assertEquals(0, active.completed)
        assertEquals(1, plan.forActiveSubjects(rows, emptySet()).completed)
        val reviews = listOf(Review("due", 1, day.end, day.after(-1), 1),
            Review("uncategorized", 1, day.end, day.after(-1), 1))
        val stats = StudyStatistics.calculate(rows, reviews, listOf(Category(2, "Physics")), day, archived = archived)
        assertEquals(1, stats.dueNow)
        assertEquals(3, stats.totalQuestions)
    }
    @Test fun resumedClassificationKeepsUserTextAndOnlyRefreshesGeneratedChoices() {
        val former = "Archived subject"
        val active = "Active subject"
        val text = "User mentioned $former"
        val categories = listOf(former, active)
        val history = StudyAssistant.textUserMessage(text)
        val original = listOf(StudyAssistant.textSolveMessage(text, categories), history)
        assertEquals(listOf(StudyAssistant.textSolveMessage(text, listOf(active)), history),
            StudyAssistant.refreshCategoryChoices(original, listOf(active)))
        val imageParts = listOf("unchanged-image")
        val photo = StudyAssistant.userMessageWithEncodedImages(StudyAssistant.solvePrompt(categories, emptyList()), imageParts)
        val expected = StudyAssistant.userMessageWithEncodedImages(StudyAssistant.solvePrompt(listOf(active), emptyList()), imageParts)
        assertEquals(listOf(expected), StudyAssistant.refreshCategoryChoices(listOf(photo), listOf(active)))
    }
    @Test fun regenerationKeepsPreviousFollowupsAndOldAnswerUntilCommit() {
        val original=listOf(ChatItem(0,"question","q"),ChatItem(1,"assistant","a"),ChatItem(2,"user","followup"),ChatItem(3,"assistant","old answer"))
        assertEquals(listOf("q","a","followup"),regenerationBase(original).map { it.content })
        assertEquals("old answer",original.last().content)
    }
    @Test fun editingLastSentMessageKeepsItsPositionAndDropsOnlyItsOldReply() {
        val earlierDoc = ConversationDocument("a".repeat(64), "earlier.pdf", 10)
        val editedDoc = ConversationDocument("b".repeat(64), "edited.pdf", 20)
        val initial = ChatItem(0, "question", "question", messageKey = "initial", documents = listOf(earlierDoc),
            conversationTitle = "original title")
        val answer = ChatItem(1, "assistant", "answer")
        val user = ChatItem(2, "user", "follow-up", messageKey = "last", documents = listOf(editedDoc))
        val original = listOf(initial, answer, user, ChatItem(3, "assistant", "old reply"))
        val revision = user.copy(content = "edited", images = listOf("attachment"),
            inputFormat = InputFormat(InputAlignment.CENTER))
        assertEquals(listOf(initial, answer, revision), replaceLastSentMessage(original, revision))
        assertNull(replaceLastSentMessage(original, initial.copy(content = "stale edit")))
        assertNull(replaceLastSentMessage(original, revision.copy(id = 99)))
        assertEquals(listOf(initial.copy(content = "revised question", conversationTitle = null)),
            replaceLastSentMessage(listOf(initial, answer), initial.copy(content = "revised question")))
        assertEquals("old reply", original.last().content)
        assertEquals(listOf(earlierDoc, editedDoc), conversationRequestDocuments(original, null))
        assertEquals(listOf(earlierDoc), conversationRequestDocuments(original, "last"))
    }
    @Test fun legacyMessageOcrSplitsImageCorrectionsWithoutChangingTheAuthoredText() {
        val authored = "Solve x_1.\n\nKeep this paragraph."
        val body = authored + "\n\nCorrected text for image 2:\nsecond image\n\nmore OCR"
        val labels = { number: Int -> setOf("Corrected text for image $number:", "第 ${number} 张图片的校对文字：") }
        assertEquals(EditableMessageText(authored, listOf(null, "second image\n\nmore OCR")), splitLegacyMessageOcr(body, 2, labels))
        assertEquals(EditableMessageText(authored), splitLegacyMessageOcr(authored, 2, labels))
        val ambiguous = body + "\n\nCorrected text for image 2:\na duplicate number"
        assertEquals(EditableMessageText(ambiguous), splitLegacyMessageOcr(ambiguous, 2, labels))
    }
    @Test fun draftRoundtripPreservesRequestAndPartialWithoutPromotingItToAnswer() {
        val value=ConversationDraft(QuestionIdentity.create(10000),10000,UUID.randomUUID().toString(),"fixture","followup","text","q",false,true,false,true,null,emptyList(),listOf(ChatItem(0,"assistant","old")),emptyList(),raw="partial")
        val encoded = ConversationDraftCodec.encode(value)
        val restored = ConversationDraftCodec.decodeForFile(encoded, value.id)
        assertThrows(IllegalStateException::class.java) {
            ConversationDraftCodec.decodeForFile(encoded, QuestionIdentity.create(10001))
        }
        assertEquals(value,restored);assertFalse(restored.complete);assertNull(restored.completedChats)
        try { ConversationDraftCodec.encode(value.copy(notebookId=QuestionIdentity.create(10000)));fail() } catch (_:IllegalArgumentException) { }
    }
    @Test fun recoveryExportIncludesBackupOnlyAndCountsUnreadableDrafts() {
        val directory = java.nio.file.Files.createTempDirectory("draft-recovery").toFile()
        val store = ConversationDraftStore(directory)
        fun draft() = ConversationDraft(QuestionIdentity.create(10000), 10000, UUID.randomUUID().toString(),
            "fixture", "initial", "text", "q", false, true, false, true, null, emptyList(), emptyList(), emptyList())
        val saved = draft()
        val misplaced = draft()
        try {
            val primary = java.io.File(directory, "${saved.id}.json")
            java.io.File(directory, "${saved.id}.json.bak").writeText(ConversationDraftCodec.encode(saved))
            java.io.File(directory, "${misplaced.id}.json").writeText(ConversationDraftCodec.encode(saved))
            assertEquals(listOf(saved) to 1, store.exportable())
            assertEquals(listOf(saved.id), store.summaries().first.map { it.id })
            store.reserve(saved.id, saved.generation)
            val updated = saved.copy(raw = "new", revision = 2)
            store.write(updated, null)
            store.write(saved.copy(raw = "late", revision = 1), null)
            assertEquals(updated, store.read(saved.id))
            assertTrue(primary.isFile)
            java.io.File(directory, "${saved.id}.json.bak").writeText("damaged")
            assertEquals(listOf(updated) to 1, store.exportable())
            store.invalidate(listOf(saved.id))
            store.write(updated, null)
            assertNull(store.read(saved.id))
        } finally {
            store.clearAll()
            directory.delete()
        }
    }

    @Test fun chunkedConversationPreservesUnicodeAndNulls() = runBlocking {
        val text="汉字🔬".repeat(40000)
        assertEquals(text, readChunkedText(text.codePointCount(0, text.length)) { start, size ->
            val first = text.offsetByCodePoints(0, start - 1)
            text.substring(first, text.offsetByCodePoints(first, size))
        })
        assertNull(readChunkedText(null) { _,_->error("must not read") })
        assertEquals("",readChunkedText(0) { _,_->error("must not read") })
    }
    @Test fun oversizedImportFailsBeforeUnboundedAllocation() {
        BackupLimits.checkEncoded("A汉🔬",8)
        try { BackupLimits.checkEncoded("A汉🔬",7);fail() } catch (_:BackupValidationException) { }

        LimitedBackupInput(ByteArrayInputStream(ByteArray(8)),8).use { assertEquals(8,it.readBytes().size) }
        try { LimitedBackupInput(ByteArrayInputStream(ByteArray(9)),8).use { it.readBytes() };fail() } catch (_:BackupValidationException) { }
        try { BackupLimits.checkEstimate(BackupLimits.maxBytes);fail() } catch (_:BackupValidationException) { }
    }
    @Test fun deletionGroupsAndUndoPreventsEveryDestructiveWrite() = runBlocking {
        val scope=CoroutineScope(coroutineContext+Job());val wake=Channel<Unit>(Channel.UNLIMITED);val commits=mutableListOf<DeleteBatch>();var clock=0L
        try {
            val queue=DeferredDeletion(scope,{commits+=it},{fail("unexpected failure")},now={clock},wait={wake.receive()})
            val a=QuestionIdentity.create(1000);val b=QuestionIdentity.create(2000)
            queue.stage(questions=setOf(a));yield();val stale=queue.state.value.pending!!.token
            queue.stage(questions=setOf(b));yield();val current=queue.state.value.pending!!
            assertEquals(setOf(a,b),current.questions);assertTrue(commits.isEmpty());assertFalse(queue.undo(stale))
            assertTrue(queue.undo(current.token));wake.send(Unit);yield();assertTrue(commits.isEmpty());assertFalse(queue.state.value.active)
        } finally { scope.cancel() }
    }
    @Test fun deletionCommitsOnlyAfterWindowAndRevealsFailures() = runBlocking {
        val scope=CoroutineScope(coroutineContext+Job());val wake=Channel<Unit>(Channel.UNLIMITED);var clock=0L;var failed=0;var attempts=0
        try {
            val queue=DeferredDeletion(scope,{attempts++;error("synthetic disk failure")},{failed++},now={clock},wait={wake.receive()})
            queue.stage(histories=setOf(QuestionIdentity.create(1000)));yield();val token=queue.state.value.pending!!.token
            clock=3001;assertFalse(queue.undo(token));assertEquals(0,attempts)
            wake.send(Unit);repeat(5){yield()}
            assertEquals(1,attempts);assertEquals(1,failed);assertFalse(queue.state.value.active)
        } finally { scope.cancel() }
    }
}
