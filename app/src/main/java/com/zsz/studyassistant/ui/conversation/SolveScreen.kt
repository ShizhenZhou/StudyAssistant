package com.zsz.studyassistant.ui

import com.zsz.studyassistant.data.sources

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavHostController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.zsz.studyassistant.ChatItem
import com.zsz.studyassistant.MainViewModel
import com.zsz.studyassistant.data.Category
import com.zsz.studyassistant.data.StudyAssistant
import com.zsz.studyassistant.data.Tag
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SolveScreen(
    nav: NavHostController,
    vm: MainViewModel,
    // ★ 2026-10-18：解题页的**来路**（页面树里 solve 的父节点）—— 由 AppNav 传进来，
    //   返回箭头按它决定去处，不再靠 `isPhotoSession` 猜（那样会把"从搜题记录打开的照片题"送回拍照界面）。
    entryOrigin: AppNav.Origin = AppNav.Origin.HOME,
    notebookMatch: AppNav.NotebookMatch? = null
) {
    val context = LocalContext.current
    // 当前模式 + 该模式的界面配置（唯一的分支来源；放在函数最前面，供 LaunchedEffect 等使用）
    val sessionMode = when {
        vm.reviewMode -> SessionMode.REVIEW
        vm.gradeMode -> SessionMode.GRADE
        vm.isFromNotebook -> SessionMode.NOTEBOOK
        else -> SessionMode.SOLVE
    }
    val cfg = sessionConfig(sessionMode)
    val dailyPlan = if (sessionMode == SessionMode.REVIEW) vm.dailyReviewPlan.collectAsStateWithLifecycle().value else null
    val s = LocalStrings.current
    val scheme = MaterialTheme.colorScheme
    val feedback = LocalAppFeedback.current
    val draft = vm.solveInputDraft
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var expandedTools by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    fun closeComposer() {
        draft.restoreIme = false
        focus.clearFocus(force = true)
        keyboard?.hide()
        expandedTools = null
    }
    val inputEnabled = draft.editable && !vm.dataBusy && !vm.preparingInputImages
    var inputDiscardConfirm by remember(draft) { mutableStateOf(false) }
    var pendingGallery by remember(draft) { mutableStateOf<ImageGallery?>(null) }
    pendingGallery?.let { gallery -> ImageGalleryDialog(gallery) { pendingGallery = null } }
    var quoteFocusSignal by remember(draft) { mutableIntStateOf(0) }
    val attachments = draft.attachments
    val loaded = draft.images
    val inputScope = androidx.compose.runtime.rememberCoroutineScope()
    val selectedImages = attachments.mapNotNull { loaded[it] }
    val pickingImages = draft.importingImages || selectedImages.size != attachments.size
    val importingAttachments = vm.preparingInputImages || pickingImages || draft.importingDocuments || !draft.editable
    val canPickImages = inputEnabled && !importingAttachments && !vm.editMessageImagesLocked && attachments.size < 3
    LaunchedEffect(draft, attachments) {
        loaded.keys.toList().filterNot { it in attachments }.forEach { loaded.remove(it) }
        val missing = attachments.filterNot(loaded::containsKey)
        if (missing.isNotEmpty()) {
            val picked = withContext(Dispatchers.IO) { urisToCompressedBytes(context, missing) }
            if (vm.solveInputDraft === draft && draft.attachments == attachments) {
                if (picked == null) {
                    draft.attachments = attachments.filter(loaded::containsKey)
                    feedback.show(s["camera.errRead"])
                } else loaded.putAll(missing.zip(picked))
            }
        }
    }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val hasKey = vm.hasApiKey()
    // 深色 + 字号：对话区（C14）用（导出 B7 已于 v0.6.4 取消）
    val darkTheme = rememberDarkTheme(vm.theme)
    val fontScaleFactor = vm.fontScale.factor
    // 思考区展开/折叠的全局记忆（"auto" = 还没手动切过）：用户点一次之后，所有题目都按最后一次操作显示
    var thinkPref by remember {
        mutableStateOf(com.zsz.studyassistant.data.CapturePrefs.thinkExpandPref(context))
    }
    val categories by vm.categories.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    var categoryDialogFor by remember { mutableStateOf<String?>(null) } // null / "save" / "change"
    // 复习模式：默认先只给题目，自己回忆后再展开解答
    var answerRevealed by remember(vm.savedQuestionId, sessionMode) { mutableStateOf(false) }

    // 系统相册（开启**有序选择**）：选 1~3 张附到追问消息里，最多保留 3 张（返回顺序 = 勾选顺序）
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(3)
    ) { uris ->
        if (draft.awaitingPicker && vm.solveInputDraft === draft) {
            draft.awaitingPicker = false
            if (uris.any { it !in draft.attachments }) inputScope.launch {
                try {
                    if (vm.prepareAttachmentCrop(draft, uris)) AppNav.openAttachmentCrop(nav)
                    else if (vm.solveInputDraft === draft) feedback.show(s["camera.errRead"])
                } catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (_: Exception) { feedback.show(s["camera.errRead"]) }
            }
        }
    }
    fun pickImages() {
        if (!canPickImages || draft.awaitingPicker) return
        draft.awaitingPicker = true
        try {
            imagePicker.launch(imagePickRequest(maxItems = 3))
        } catch (_: Exception) {
            draft.awaitingPicker = false
            feedback.show(s["camera.errRead"])
        }
    }

    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (draft.awaitingDocumentPicker && vm.solveInputDraft === draft) {
            draft.awaitingDocumentPicker = false
            if (uri != null) inputScope.launch { vm.importDocument(draft, uri) }
        }
    }
    fun pickDocument() {
        if (!inputEnabled || vm.busy || importingAttachments || draft.awaitingDocumentPicker) return
        draft.awaitingDocumentPicker = true
        try {
            documentPicker.launch(SOLVE_DOCUMENT_MIME_TYPES)
        } catch (_: Exception) {
            draft.awaitingDocumentPicker = false
            feedback.show(s["document.importFailed"])
        }
    }

    // Freeze the selected messages before opening the system destination picker.
    val conversationExport = conversationExportViewModel()

    // 退出本页时：若已加入错题本，把当前完整对话更新保存
    DisposableEffect(Unit) {
        onDispose { feedback.dismiss("message-delete"); vm.flushInputDraft(); vm.saveSessionOnExit() }
    }

    // 一键回到顶部 / 滚到底部：每次自增向 WebView 发一次信号
    var scrollTopTick by remember { mutableIntStateOf(0) }
    var scrollBottomTick by remember { mutableIntStateOf(0) }
    var followQuestionTick by remember { mutableIntStateOf(0) }
    fun finishSubmittedMessage() {
        closeComposer()
        scrollBottomTick++
    }
    var returnQuoteTick by remember { mutableIntStateOf(0) }
    var clearQuoteHighlightTick by remember { mutableIntStateOf(0) }
    var conversationBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    var screenOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val pdfSource = rememberPdfSourceController(vm.chatItems.firstOrNull()?.messageKey)
    var quoteReturnAvailable by remember(vm.chatItems.firstOrNull()?.messageKey) { mutableStateOf(false) }
    // 会话是否已在顶部（网页上报）→ 按钮显示 ↓
    var atTop by remember { mutableStateOf(true) }
    // 「看解答」不动画面、「收起解答」回顶
    var noFollowTick by remember { mutableIntStateOf(0) }
    // 会话内容是否超过一屏：没超过就不显示 ↑/↓ 按钮
    var scrollable by remember { mutableStateOf(false) }
    // 换题（复习上一题→下一题、错题本切换）时立刻回到顶部
    var resetScrollTick by remember { mutableIntStateOf(0) }

    // 复习切题：先做一次「清屏」（人眼可见地提示换了题），同时折叠答案、回到顶部
    // ★ 2026-10-12 修复：switching 原来是"定时器标志"，effect 在 delay 期间被取消（换题/掉出复习模式）
    //   就会**永远停在 true** → 页面永久显示「下一题」空白（用户实测的 bug）。
    //   现在 ① delay 用 try/finally 复位；② 掉出复习模式时显式复位；③ 渲染处还要求处于复习模式。
    var switching by remember { mutableStateOf(false) }
    LaunchedEffect(sessionMode == SessionMode.REVIEW, vm.savedQuestionId) {
        if (sessionMode == SessionMode.REVIEW) {
            resetScrollTick++           // 新题从顶部开始
            switching = true
            try {
                delay(320)              // 约 0.3s 的空白，明确让人看到“换题了”
            } finally {
                switching = false
            }
        }
    }
    // 离开复习模式（三按钮分支）时，清屏标志必须一并复位，否则残留在普通页面上
    LaunchedEffect(sessionMode) {
        if (sessionMode != SessionMode.REVIEW) switching = false
    }

    // 对话消息：题目/我的提问统一作为浅绿色用户气泡（附图来自 questionImages），与后续问答一致
    // 拍照题：气泡只显示原图，不显示 AI 转译题干（题干照旧保存，供错题本/搜索/编辑用）
    // 复习模式且未展开解答时：只渲染题目气泡（先想再看）
    // 注意：streamInterrupted 也必须作为 key——中止时 streamingText 可能没变（节流窗口内），
    // 少了这个 key 这段就不会重算，末尾的蓝色「继续生成」永远不出现（曾踩过）。
    // ★★ 同一个坑第二次踩：thinkingText / thinkingDone / thinkingEnabled 只在 remember 块**内部**被读，
    //    块外的 key 不变时 remember 直接返回**缓存列表** → 思考增长期间 messages 根本不重算 →
    //    WebView 收到的 JSON 一模一样 → 表现成「思考不流式输出（最后一次性蹦出来）」。必须进 key。
    // Stable bubbles retain their lazy source hashes while only the streaming tail changes.
    val review = sessionMode == SessionMode.REVIEW
    val modelTranscribedQuestion = vm.questionFromPhoto && !vm.askMode
    val quoteFormats = remember(vm.chatItems, modelTranscribedQuestion) {
        conversationQuoteFormats(vm.chatItems, modelTranscribedQuestion)
    }
    val mappedMessages = remember(vm.chatItems, vm.questionImages, vm.gradeMode, review, answerRevealed, vm.thinkingEnabled, modelTranscribedQuestion, quoteFormats, s) {
        val gradingQuestion = if (review) vm.currentReviewGradingInput() else null
        var items = if (review && !answerRevealed) vm.chatItems.filter { it.role == "question" } else vm.chatItems
        // ★ 兜底去重：题干项按内容去重（旧数据/不同入口可能塞进重复题干，表现为"题目出现两遍"）
        run {
            val seen = HashSet<String>()
            items = items.filter { c -> c.role != "question" || seen.add(c.content.trim()) }
        }
        // ★ 生成中：题干/问答还没进 chatItems 时，先把"题目气泡"补上——
        //   否则拍题/批改/图文提问从发起到首字出现这段时间里，页面上看不到自己刚发的图与题干
        if (items.none { it.role == "question" } && vm.questionImages.isNotEmpty()) {
            items = listOf(com.zsz.studyassistant.ChatItem(-1L, "question", "", vm.questionImages)) + items
        }
        val question = items.firstOrNull { it.role == "question" }
        val legacyAnswer = gradingQuestion?.answerImage?.takeIf { answerRevealed && question?.gradePart != "question" }
        if (legacyAnswer != null) {
            // Older grading saves attached the handwriting to the question. Give it a display-only bubble.
            items = items.toMutableList().apply {
                add(indexOfFirst { it.role == "question" } + 1, ChatItem(-1L, "user", "", listOf(legacyAnswer)))
            }
        }
        items.map { c ->
            val isQuestion = c.role == "question"
            val imgs = if (isQuestion) {
                gradingQuestion?.questionImages ?: vm.questionImages.ifEmpty { c.images.orEmpty() }
            } else {
                c.images.orEmpty()
            }
            val text = if (isQuestion && gradingQuestion != null) gradingQuestion.questionText.orEmpty() else c.content
            // 复习题干同时显示已保存的转写和原图，其他带图消息沿用复习时的显示规则。
            val hideImageMessageText = review && imgs.isNotEmpty() && (!isQuestion || text.trim() == "（图片题）")
            ChatMsg(
                role = if (c.role == "assistant") "assistant" else "user",
                content = if (c.answerPending) s["solve.answerPending"]
                    else if (hideImageMessageText) "" else c.quote?.question ?: text,
                continuationLabel = s["solve.continueGen"].takeIf { c.answerPending },
                inputFormat = c.inputFormat.takeUnless { hideImageMessageText || (c.quote == null && text != c.content) },
                renderMarkdown = c.usesConversationMarkdown(modelTranscribedQuestion),
                sources = if (hideImageMessageText) emptyList() else c.aiContext?.sources().orEmpty(),
                sourcesLabel = s["ai.web.sources"],
                quotedText = if (hideImageMessageText) null else c.quote?.text,
                quoteInputFormat = if (hideImageMessageText) null else c.quote?.inputFormat ?: c.messageKey?.let(quoteFormats::get),
                messageKey = c.messageKey,
                quoteAnchor = if (hideImageMessageText) null else c.quote?.anchor,
                images = imgs,
                showImagesInline = review && isQuestion,
                documents = c.documents,
                thinking = if (vm.thinkingEnabled) c.thinking else null,
                // 思考块显示在对应气泡顶端；**快速模式（未开启思考）不渲染**
            )
        }
    }
    val pendingAnswerIndex = mappedMessages.indexOfFirst { message -> vm.chatItems.any { it.answerPending && it.messageKey == message.messageKey } }
    val restoringAnswer = vm.restoringInitialAnswer && pendingAnswerIndex >= 0
    val messages = remember(mappedMessages, vm.streamingText, vm.streamInterrupted, vm.thinkingText, vm.thinkingDone,
        vm.thinkingEnabled, vm.toolProgress, vm.retryAiRequest, s, restoringAnswer) {
        val mapped = mappedMessages
        // 流式：把已生成的部分作为一条「正在生成」的助手气泡实时渲染（末尾光标提示未完成）
        val live = vm.streamingText
        val rendered = when {
            live == null -> mapped
            // 被中断（网络异常 / 用户中止）：在已生成内容末尾补一行可点的蓝色「继续生成」
            // 空内容也显示中断状态和继续生成入口。
            vm.streamInterrupted -> mapped + ChatMsg(
                role = "assistant",
                content = live,
                statusText = s["solve.generationInterrupted"].takeIf { live.isEmpty() },
                continuationLabel = s[if (vm.retryAiRequest) "solve.retryRequest" else "solve.continue"],
                images = emptyList(),
                thinking = if (vm.thinkingEnabled) vm.thinkingText else null,
                thinkingOpen = true,
                thinkingDone = vm.thinkingDone
            )
            live.isEmpty() -> mapped + ChatMsg(role = "assistant",
                content = "",
                statusText = s[vm.toolProgress ?: if (vm.thinkingText.isNullOrEmpty()) "solve.waitingResponse" else "solve.thinking"],
                images = emptyList(), thinking = if (vm.thinkingEnabled) vm.thinkingText else null,
                thinkingOpen = true, thinkingDone = vm.thinkingDone)
            // 流式全程 thinkingOpen=true：思考结束不再自动收起（否则"正文一出思考块就被吞"）
            else -> mapped + ChatMsg(role = "assistant", content = live + "\n\n▍", images = emptyList(), thinking = if (vm.thinkingEnabled) vm.thinkingText else null, thinkingOpen = true, thinkingDone = vm.thinkingDone)
        }
        if (restoringAnswer && live != null) mapped.toMutableList().apply {
            this[pendingAnswerIndex] = rendered.last().copy(messageKey = mapped[pendingAnswerIndex].messageKey)
        } else rendered
    }

    // ★ 2026-10-13（用户要求）：中止后那条「思考中 / 已中断」的气泡**只在渲染层**（vm.streamingText /
    //   vm.thinkingText），不在 vm.chatItems 里 → 多选的两道守卫（下标必须在 chatItems 内）会拒绝它，
    //   删除也覆盖不到。这里给它一个"虚拟下标"（= 渲染列表的最后一项），并入可选范围；
    //   删除动作对应 vm.discardInterrupted()（丢弃中断态，而不是往 chatItems 里塞一条）。
    val virtualTailIndex = if (vm.streamInterrupted && messages.isNotEmpty()) {
        if (restoringAnswer) pendingAnswerIndex else messages.lastIndex
    } else -1
    // Rendering may hide duplicate legacy questions or prepend a photo placeholder.
    // Resolve back through stable keys before editing; a rendered position is not a storage index.
    val sourceIndices = remember(vm.chatItems, mappedMessages) {
        com.zsz.studyassistant.messageIndicesForKeys(vm.chatItems, mappedMessages.map { it.messageKey })
    }
    val visibleKeys = remember(mappedMessages) { mappedMessages.map { it.messageKey } }
    var editMode by remember(draft, visibleKeys, virtualTailIndex) { mutableStateOf(false) }
    val editableSentKey = vm.chatItems.lastOrNull { it.role != "assistant" }?.messageKey
        ?.takeIf { !editMode && it in visibleKeys && vm.canEditSentMessage(it) }
    fun canRegenerateLastAnswer(messageKey: String): Boolean {
        if (vm.reviewMode || vm.gradeMode || editMode || vm.editingSentMessage || switching ||
            vm.busy || vm.dataBusy || vm.streamingText != null || vm.streamInterrupted ||
            vm.initialAnswerPending
        ) return false
        val answer = vm.chatItems.lastOrNull() ?: return false
        return answer.role == "assistant" && answer.content.isNotBlank() && answer.messageKey == messageKey
    }
    val entryMatch = notebookMatch?.takeIf { entryOrigin == AppNav.Origin.NOTEBOOK && it.questionId == vm.savedQuestionId }
    var searchFinished by androidx.compose.runtime.saveable.rememberSaveable(entryMatch) { mutableStateOf(false) }
    LaunchedEffect(vm.busy, editMode) {
        if (vm.busy || editMode) searchFinished = true
    }
    val activeMatch = entryMatch?.takeUnless { searchFinished || vm.busy || editMode }
    var requestedMatch by androidx.compose.runtime.saveable.rememberSaveable(activeMatch) { mutableIntStateOf(-1) }
    var matchIndex by remember(activeMatch) { mutableIntStateOf(0) }
    var matchCount by remember(activeMatch) { mutableIntStateOf(0) }
    var selectedIndices by remember(draft, visibleKeys, virtualTailIndex) { mutableStateOf<Set<Int>>(emptySet()) }
    fun isSelectableIndexOf(idx: Int): Boolean =
        sourceIndices.getOrNull(idx)?.let { !vm.chatItems[it].answerPending } == true || (virtualTailIndex >= 0 && idx == virtualTailIndex)

    // Question input is selectable for export, but deletion is rejected as a whole.
    val lockedIndices = remember(vm.chatItems, sourceIndices, virtualTailIndex) {
        buildSet {
            sourceIndices.forEachIndexed { visible, source ->
                if (visible != virtualTailIndex && (source == null || vm.chatItems[source].answerPending)) add(visible)
            }
        }
    }
    val questionSelected = selectedIndices.any { sourceIndices.getOrNull(it) in com.zsz.studyassistant.protectedMessageIndices(vm.chatItems) }
    // Export stored Q/A, including answers hidden for review, without UI placeholders or streaming tails.
    val allExportMessages = remember(vm.chatItems, vm.questionImages, vm.thinkingEnabled, modelTranscribedQuestion, quoteFormats, s) {
        vm.chatItems.filterNot { it.answerPending }.map { item ->
            ChatMsg(
                role = if (item.role == "assistant") "assistant" else "user",
                content = item.quote?.question ?: item.content,
                inputFormat = item.inputFormat,
                renderMarkdown = item.usesConversationMarkdown(modelTranscribedQuestion),
                images = if (item.role == "question") vm.questionImages.ifEmpty { item.images.orEmpty() } else item.images.orEmpty(),
                documents = item.documents,
                thinking = if (vm.thinkingEnabled) item.thinking else null,
                quotedText = item.quote?.text,
                quoteInputFormat = item.quote?.inputFormat ?: item.messageKey?.let(quoteFormats::get),
                quoteAnchor = item.quote?.anchor,
                messageKey = item.messageKey,
                sources = item.aiContext?.sources().orEmpty(),
                sourcesLabel = s["ai.web.sources"]
            )
        }
    }
    var bookmarksOpen by remember(vm.chatItems.firstOrNull()?.messageKey) { mutableStateOf(false) }
    var bookmarkJump by remember(vm.chatItems.firstOrNull()?.messageKey) { mutableStateOf<com.zsz.studyassistant.ConversationBookmark?>(null) }
    var bookmarkJumpTick by remember { mutableStateOf(0) }
    val bookmarks = com.zsz.studyassistant.conversationBookmarks(vm.chatItems)
    if (bookmarksOpen) ConversationBookmarksDialog(bookmarks, enabled = !vm.busy && !vm.dataBusy && !vm.streamInterrupted,
        onDismiss = { bookmarksOpen = false }, onRemove = vm::removeBookmark,
        onJump = { bookmark ->
            if (com.zsz.studyassistant.bookmarkSourceAvailable(vm.chatItems, bookmark.anchor)) {
                bookmarksOpen = false
                bookmarkJump = bookmark
                bookmarkJumpTick++
            } else feedback.show(s["solve.quoteUnavailable"])
        })
    val moreTools: @Composable () -> Unit = {
        MoreFunctionsBar(
            onBookmarks = { bookmarksOpen = true },
            webEnabled = vm.webEnabled,
            onToggleWeb = { vm.updateWebEnabled(!vm.webEnabled) },
            onPickDocument = ::pickDocument,
            onExport = { conversationExport.begin(allExportMessages) },
            onInsert = { if (inputEnabled) draft.insertText(it) },
            canToggleWeb = !vm.busy && !vm.streamInterrupted,
            canPickDocument = !vm.busy && !vm.dataBusy && !importingAttachments,
            canExport = !vm.busy && allExportMessages.isNotEmpty(),
            draft = draft,
            canFormat = inputEnabled,
            expanded = expandedTools,
            onExpandedChange = { expandedTools = it }
        )
    }
    val documentAttachments: @Composable () -> Unit = {
        val draftNotice = when {
            draft.restoring -> "inputDraft.restoring"
            draft.restoreFailed -> "inputDraft.restoreFailed"
            draft.saveFailed -> "inputDraft.failed"
            else -> null
        }
        draftNotice?.let { notice ->
            Text(s[notice], style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            if (!draft.restoring) Row(Modifier.padding(horizontal = 12.dp)) {
                TextButton(onClick = { vm.retryInputDraft(draft) }) { Text(s["update.retry"]) }
                TextButton(onClick = { inputDiscardConfirm = true }) { Text(s["inputDraft.discard"]) }
            }
        }
        if (draft.importingDocuments && !vm.busy) Text(s["document.importing"],
            style = MaterialTheme.typography.bodySmall, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        DocumentAttachments(draft.documents, enabled = inputEnabled && !draft.importingDocuments && !vm.busy,
            onRemove = { document -> draft.documents = draft.documents.filterNot { it.sha256 == document.sha256 } },
            onEdit = { document -> draft.documentSelection = document })
    }
    if (inputDiscardConfirm) AlertDialog(onDismissRequest = { inputDiscardConfirm = false },
        title = { Text(s["inputDraft.discard"]) }, text = { Text(s["inputDraft.discardConfirm"]) },
        confirmButton = { TextButton(onClick = { inputDiscardConfirm = false; vm.discardInputDraft(draft) }) { Text(s["inputDraft.discard"]) } },
        dismissButton = { TextButton(onClick = { inputDiscardConfirm = false }) { Text(s["common.cancel"]) } })
    draft.documentSelection?.takeIf { inputEnabled }?.let { document ->
        DocumentSelectionDialog(document, onDismiss = { draft.documentSelection = null }, onConfirm = { selected ->
            draft.documents = if (draft.documents.any { it.sha256 == selected.sha256 })
                draft.documents.map { if (it.sha256 == selected.sha256) selected else it }
            else draft.documents + selected
            draft.documentSelection = null
        })
    }
    ConversationExportDialog(conversationExport, onFeedback = { feedback.show(it) })

    Scaffold(
        modifier = Modifier.onGloballyPositioned { screenOrigin = it.positionInRoot() }.pointerInput(Unit) {
            // Observe, never consume: composer and toolbar taps dismiss the HTML highlight too.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                if (!conversationBounds.contains(down.position + screenOrigin)) {
                    var moved = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.singleOrNull { it.id == down.id } ?: break
                        if (event.changes.size != 1 || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (!change.pressed) {
                            if (!moved) clearQuoteHighlightTick++
                            break
                        }
                    }
                }
            }
        },
        topBar = {
            val actionHeight = with(LocalDensity.current) {
                (MaterialTheme.typography.labelLarge.lineHeight * 2).toDp()
            }.coerceAtLeast(40.dp)
            TopAppBar(
                expandedHeight = maxOf(56.dp, actionHeight + 8.dp),
                title = {
                    if (editMode) {
                        // 多选态：左侧「全选 / 取消全选」+ 已选条数（删除/完成仍在右侧）
                        val selectable = messages.indices.filter { isSelectableIndexOf(it) && it !in lockedIndices }
                        val allSelected = selectable.isNotEmpty() && selectedIndices.size == selectable.size
                        SelectionSummary(selectedIndices.size, allSelected, "solve.selectedCount") {
                            selectedIndices = if (allSelected) emptySet() else selectable.toSet()
                        }
                    } else if (sessionMode == SessionMode.GRADE) {
                        // 批改模式：全屏复用解题界面，标题「批改」
                        Text(
                            s["solve.gradeTitle"],
                            fontSize = SOLVE_TITLE,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (sessionMode == SessionMode.REVIEW) {
                        Text(
                            if (dailyPlan == null) s["review.title"] else s.format(
                                "review.titleProgress",
                                "i" to "${dailyPlan.completed}",
                                "n" to "${dailyPlan.planned.size}"
                            ),
                            fontSize = SOLVE_TITLE,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (sessionMode == SessionMode.NOTEBOOK) {
                        // 错题页标题（内部页面统一比默认小 1sp）
                        Text(
                            s["solve.mistakeTitle"],
                            fontSize = SOLVE_TITLE,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            // 图文提问与拍照解题统一使用「解题」标题。
                            s["solve.title"],
                            fontSize = SOLVE_TITLE,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(min = 40.dp)
                        )
                    }
                },
                navigationIcon = {
                    if (editMode) {
                        TextButton(onClick = { editMode = false; selectedIndices = emptySet() }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("✕", fontSize = 18.sp) }
                    } else {
                        // 返回箭头：全应用统一样式（见 SubPageBackArrow）；**去处由页面树决定**（AppNav）
                        SubPageBackArrow(onClick = {
                            AppNav.backFromSolve(nav, entryOrigin) { vm.startNewQuestion() }
                        })
                    }
                },
                actions = {
                    val smallPad = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    // 顶栏右侧这几个按钮**字号统一**（用户要求）：一律用 BTN_LABEL_SOLVE（13sp）。
                    // 2026-10-07 用户要求「默认字号再缩小一些」（14 → 13），同栏里的按钮一起改，避免大小不一。
                    val actionModifier = Modifier.height(actionHeight)
                    if (cfg.showPracticeSimilar) {
                        TextButton(onClick = { bookmarksOpen = true }, contentPadding = smallPad,
                            modifier = actionModifier) {
                            Text("☆ " + s["bookmark.title"], fontSize = BTN_LABEL_SOLVE, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { vm.startSimilar(); nav.navigate(AppNav.SIMILAR) }, contentPadding = smallPad, modifier = actionModifier) { Text(s["solve.practiceSimilar"], fontSize = BTN_LABEL_SOLVE) }
                    } else if (editMode) {
                        TextButton(onClick = { conversationExport.begin(selectedIndices.sorted().mapNotNull(messages::getOrNull)) },
                            enabled = selectedIndices.isNotEmpty() && !vm.busy, contentPadding = smallPad, modifier = actionModifier) {
                            Text(s["solve.export"], fontSize = BTN_LABEL_SOLVE)
                        }
                        TextButton(onClick = {
                            if (questionSelected) feedback.show(s["solve.cannotDeleteQuestion"])
                            else {
                                val undo = vm.deleteMessagesWithUndo(
                                    selectedIndices.mapNotNull { sourceIndices.getOrNull(it) },
                                    virtualTailIndex >= 0 && virtualTailIndex in selectedIndices)
                                editMode = false; selectedIndices = emptySet()
                                if (undo != null) feedback.showMessageDeletion(s["solve.deletedMessages"], s["delete.undo"], undo)
                            }
                        }, enabled = selectedIndices.isNotEmpty() && !vm.busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = if (questionSelected)
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f) else MaterialTheme.colorScheme.primary),
                            contentPadding = smallPad, modifier = actionModifier) { Text(s["solve.delete"], fontSize = BTN_LABEL_SOLVE) }
                    } else {
                        // ★ 统一三段式（拍题 / 批改 / 图文提问 / 错题本 完全一致）：
                        //   右侧 = [⏸ 中止 或 🔄 重新生成] [📚 存错题本 或 📁 分类]
                        // 「中止 / 重新生成」按用户要求**带文字**（不要只有图标），字号与「存错题本」一致。
                        if (vm.busy) {
                            TextButton(
                                onClick = { vm.abortGeneration() },
                                contentPadding = smallPad,
                                modifier = actionModifier
                            ) { Text(s["solve.abort"], fontSize = BTN_LABEL_SOLVE) }
                        } else {
                            val continueAnswer = vm.streamInterrupted || vm.initialAnswerPending
                            TextButton(
                                onClick = { if (vm.streamInterrupted) vm.continueGeneration()
                                    else if (vm.initialAnswerPending) vm.generateMissingInitialAnswer()
                                    else if (sessionMode == SessionMode.GRADE) vm.regrade() else vm.regenerate() },
                                // ★ 中止后 chatItems 可能还是空的（题干/答案要流式结束才进），
                                //   但仍有流式气泡/已中断状态 → 「重新生成」必须可用
                                enabled = vm.chatItems.isNotEmpty() ||
                                    vm.streamInterrupted || vm.streamingText != null,
                                contentPadding = smallPad,
                                modifier = actionModifier
                            ) {
                                Text(if (continueAnswer) "▶ " + s["solve.continueGen"] else s["solve.regen"],
                                    fontSize = BTN_LABEL_SOLVE,
                                    fontWeight = if (continueAnswer) null else androidx.compose.ui.text.font.FontWeight.Bold)
                            }
                        }
                        // ★ 2026-10-13（用户要求）：「📚 存错题本」与「📁 分类」是同一个位置的两种状态，
                        //   **占位必须完全一致** —— 所以两者共用同一份宽度：都按「📁 + 空格 + 5 个汉字」的实测宽，
                        //   高度统一为紧凑的 actionHeight；文字**左对齐**、多余宽度留白在右侧。
                        //   这样「存错题本 → 分类」切换时右侧按钮组一动不动。
                        val density = LocalDensity.current
                        val measurer = rememberTextMeasurer()
                        // 必须用**按钮内容真正渲染用的样式**（M3 的 TextButton 内容样式 = labelLarge）来测：
                        // 曾用裸 `TextStyle(fontSize = 13.sp)` 测（字距 0），与渲染不一致 → 实测偏窄 →
                        // 5 个汉字被 Clip 掉最后一个字（用户实测「信号与系统」只显示「信号与系」）。
                        val baseTextStyle = MaterialTheme.typography.labelLarge.copy(fontSize = BTN_LABEL_SOLVE)
                        // 样本要**带上 emoji 后面那个空格**（标签形如「📁 名字」，少算空格会短一个字宽）
                        val sampleWidthPx = remember(measurer, density, vm.fontScale.factor) {
                            measurer.measure(
                                buildAnnotatedString {
                                    withStyle(SpanStyle(fontSize = BTN_LABEL_SOLVE)) { append("📁 ") }
                                    append("汉".repeat(CATEGORY_FULL_CHARS))
                                },
                                baseTextStyle
                            ).size.width
                        }
                        val horizontalPadPx = with(density) { 6.dp.roundToPx() }   // = smallPad 的左右各 6dp
                        val slackPx = with(density) { 1.dp.roundToPx() }           // 测量与排版之间 1px 级差异的余量
                        // 最后一个按钮的固定占位（宽度 = 5 个汉字 + emoji + 两侧内边距）
                        val lastSlotModifier = with(density) {
                            Modifier.width((sampleWidthPx + 2 * horizontalPadPx + slackPx).toDp()).height(actionHeight)
                        }

                        if (vm.isDeleted) {
                            // 已删除状态：保留「恢复」入口（删除入口已移入分类对话框）
                            Text(s["delete.removed"], fontSize = BTN_LABEL_SOLVE)
                        } else if (vm.savedToNotebook || vm.savedQuestionId != null) {
                            // ★ 「📁 分类」按钮（用户 2026-10-11 提出、2026-10-12 修订）：
                            //   ① 占位固定：**宽 = 「📁 + 5 个汉字」的实测宽**（比旁边的「⏸/🔄」宽一个汉字 ⇒
                            //      右侧按钮组整体往左挪一个汉字），**高 = 「⏸ 中止 / 🔄 重新生成」的实测高**；
                            //   ② **emoji 字号任何时候都不变**（永远 BTN_LABEL_SOLVE=13sp），只有分类名缩放/换行；
                            //   ③ 名字 ≤5 字用基准字号单行；多于 5 字**不出「…」**，先逐档调小字号，实在不行才换第二行。
                            //   决策逻辑在 `categoryLabelStyle()`（纯函数、可单测），能否放下由 TextMeasurer 实测。
                            val noneLabel = s["solve.category.none"]        // 形如「📁 暂不分类」
                            val curCat = categories.firstOrNull { it.id == vm.currentQuestionCategoryId }
                            val catName = curCat?.name ?: noneLabel.substringAfter(" ", noneLabel)
                            val emoji = if (curCat != null) "📁" else noneLabel.substringBefore(" ", "📁")
                            // **实际标签**（📁 + 空格 + 真名字）在基准字号下的宽度
                            val realLabelWidthPx = remember(catName, emoji, measurer, density, vm.fontScale.factor) {
                                measurer.measure(
                                    buildAnnotatedString {
                                        withStyle(SpanStyle(fontSize = BTN_LABEL_SOLVE)) { append("$emoji ") }
                                        withStyle(SpanStyle(fontSize = BTN_LABEL_SOLVE)) { append(catName) }
                                    },
                                    baseTextStyle
                                ).size.width
                            }
                            // 内容宽：至少给「5 个汉字」的位置；名字 ≤5 字时若实测更宽就按实测 —— **绝不裁字**。
                            // （>5 字不能按 13sp 的真宽给，否则按钮会被撑爆；那些名字交给下面的自适应缩字号）
                            val contentWidthPx =
                                if (catName.length <= CATEGORY_FULL_CHARS) maxOf(sampleWidthPx, realLabelWidthPx)
                                else sampleWidthPx
                            // 自适应：挑一个能完整放下的字号（>5 字先在单行里缩字号，仍不行才两行）
                            val (labelSp, labelMaxLines) = remember(catName, contentWidthPx, density, vm.fontScale.factor) {
                                categoryLabelStyle(catName.length) { sp, lines ->
                                    val r = measurer.measure(
                                        buildAnnotatedString {
                                            withStyle(SpanStyle(fontSize = BTN_LABEL_SOLVE)) { append("$emoji ") }
                                            withStyle(SpanStyle(fontSize = sp.sp)) { append(catName) }
                                        },
                                        baseTextStyle,
                                        maxLines = lines,
                                        constraints = Constraints(maxWidth = contentWidthPx)
                                    )
                                    !r.hasVisualOverflow
                                }
                            }
                            TextButton(
                                onClick = { categoryDialogFor = "change" },
                                contentPadding = smallPad,
                                modifier = with(density) {
                                    Modifier.width((contentWidthPx + 2 * horizontalPadPx + slackPx).toDp()).height(actionHeight)
                                }
                            ) {
                                Text(
                                    buildAnnotatedString {
                                        withStyle(SpanStyle(fontSize = BTN_LABEL_SOLVE)) { append("$emoji ") }
                                        withStyle(SpanStyle(fontSize = labelSp.sp)) { append(catName) }
                                    },
                                    fontSize = labelSp.sp,
                                    maxLines = labelMaxLines,
                                    // ★ 不再用 Ellipsis：用户明确要求"多于 5 字不要出现…，宁可把字号调小"
                                    overflow = TextOverflow.Clip,
                                    textAlign = TextAlign.Start,
                                    softWrap = true,
                                    // 撑满按钮内容区 + 左对齐：emoji 永远贴在同一个位置，剩余宽度留白在右侧
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        } else {
                            // ★ 与「📁 分类」**完全同占位**（见上面 lastSlotModifier）：宽度按「5 个汉字」给，
                            //   文字左对齐 → emoji 与「分类」状态时落在同一个 x，多余宽度留白在右侧（用户 2026-10-13 要求）。
                            TextButton(
                                // ★ 2026-10-14（用户要求）：点「存错题本」**不再**触发 AI 实时判断 ——
                                //   预置分类/标签在"解答完成"时就已经拿好了（建议只影响还没存的题）。
                                onClick = { categoryDialogFor = "save" },
                                enabled = vm.canSaveToNotebook,
                                contentPadding = smallPad,
                                modifier = lastSlotModifier
                            ) {
                                Text(
                                    s["solve.saveToNotebook"],
                                    fontSize = BTN_LABEL_SOLVE,
                                    maxLines = 1,
                                    textAlign = TextAlign.Start,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        // 删除确认
        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text(s["solve.deleteConfirm.title"]) },
                text = { Text(s["solve.deleteConfirm.text"]) },
                confirmButton = {
                    TextButton(onClick = {
                        // 从错题本移除（硬删除）：右上角按钮随即变回「📚 存错题本」，界面留在当前题目会话
                        vm.unsaveFromNotebook()
                        showDeleteConfirm = false
                    }) { Text(s["common.delete"], color = Color(0xFFE53935)) }
                },
                dismissButton = {
                    TextButton(onClick = { showDeleteConfirm = false }) { Text(s["common.cancel"]) }
                }
            )
        }
        // ★ 2026-10-16：读到**旧格式数据**时警示一次（[确认] → 去数据升级；[跳过] → 继续查看）
        if (vm.showLegacyImageWarn) {
            AlertDialog(
                onDismissRequest = { vm.dismissLegacyImageWarn() },
                title = { Text(s["data.legacyWarnTitle"]) },
                text = { Text(s["data.legacyWarnBody"]) },
                confirmButton = {
                    TextButton(onClick = {
                        vm.dismissLegacyImageWarn(goUpgrade = true)
                        AppNav.switchTab(nav, AppNav.SETTINGS)
                    }) { Text(s["data.upgradeNow"]) }
                },
                dismissButton = {
                    TextButton(onClick = { vm.dismissLegacyImageWarn() }) { Text(s["data.legacySkip"]) }
                }
            )
        }
        // 分类 + 标签选择对话框（存题 / 详情页改）
        // ★★ 2026-10-16 真机定位到的根因修复：**收键盘 + 清焦点**。
        //   实测（dumpsys window）：键盘明明"未显示"（mImeWindowVis=0 / mInputShown=false / frame 0x0 / alpha 0），
        //   但 InputMethod 窗口仍留着 `touchableRegion=SkRegion((0,1677,1264,2587))`，且它在窗口层级里**位于本对话框之上**
        //   → 屏幕下半部（y≥1677）的触摸被这个"看不见的键盘窗口"吞掉：
        //   标签第二行正好落在死带里 → 只剩 1~2 个标签时（对话框变矮、居中下移）尤其点不动。
        //   打开对话框时主动 hide 键盘并清焦点，让残留 IME 窗口消失即可根治。
        val kbCtl = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val focusMgr = androidx.compose.ui.platform.LocalFocusManager.current
        androidx.compose.runtime.LaunchedEffect(categoryDialogFor) {
            if (categoryDialogFor != null) {
                runCatching { focusMgr.clearFocus(force = true) }
                runCatching { kbCtl?.hide() }
            }
        }
        when (categoryDialogFor) {
            "save" -> {
                // ★★ 2026-10-14（用户反馈"取消勾选标签很卡"）：**打开对话框那一刻把 AI 预置冻结**。
                //   `remember {}`（无 key）只取首次值 → 之后即使"解答流式解析 / 完成兜底"再把
                //   suggestedCategory / suggestedTags 写进来，也**不会**改变对话框里的初始勾选，
                //   更不会把用户刚取消的 ✕ "复活"（这是残余的 AI 干扰来源）。
                val suggestions = remember { vm.notebookSaveSuggestions() }
                val frozenCat = suggestions.category
                val frozenTags = suggestions.tags
                val defaultCat = frozenCat
                val initCatId = categories.firstOrNull { it.name == defaultCat }?.id
                // ★ 2026-10-14（用户要求）：**打开对话框时不再后台问 AI**（原来是"预选为空就兜底问一次"）。
                //   预置只来自解答完成时的解析结果；没有就默认「暂不分类 + 不勾选标签」。
                // B9 查重：打开对话框时先查一次"是否已存过同一道题"（挂起操作，不能放在保存回调里）
                // ⚠️ 用 pendingQuestionText()：**与落库时取的是同一个串**（questionText 为空时会回退到
                //    AI 识别出的题干），否则存的串和查的串不一致 → 永远查不出重复
                var dupOf by remember { mutableStateOf<String?>(null) }
                androidx.compose.runtime.LaunchedEffect(vm.questionTextForUi) {
                    dupOf = vm.findDuplicateQuestion(vm.pendingQuestionText())?.text
                }
                // 注意：这里**不能**用 key(suggestedCategory/suggestedTags) 包住对话框——
                // AI 建议稍后到达会让 key 变化 → 对话框被重建 → 用户刚取消的标签会"复活"
                SaveDialog(
                    title = s["solve.catPicker.select"],
                    categories = categories,
                    tags = tags,
                    initialSelectedId = initCatId,
                    initialNewName = if (initCatId == null) defaultCat else null,
                    // 默认勾选预置的知识点标签（与已有标签同名者）——用**冻结快照**，不吃后续 AI 更新
                    initialSelectedTagIds = tags.filter { tg ->
                        frozenTags.any { it.trim() == tg.name.trim() }
                    }.map { it.id },
                    suggestedTagNames = frozenTags,
                    duplicateOf = dupOf,
                    onConfirm = { name, cid, tagNames, tagIds ->
                        if (vm.canSaveToNotebook) {
                            vm.saveToNotebook(name, cid, tagNames, tagIds)
                            categoryDialogFor = null
                        }
                    },
                    onDismiss = { categoryDialogFor = null }
                )
            }
            "change" -> {
                // ★ 2026-10-14：同样**冻结**打开瞬间的已存信息（分类/标签），避免"打开题目后
                //   异步读库结果到达"再把对话框里的初始勾选改掉（用户点了 ✕ 又跳回来）
                val frozenCatId = remember { vm.currentQuestionCategoryId }
                val frozenTagIds = remember { vm.currentQuestionTags }
                SaveDialog(
                    title = s["solve.catPicker.edit"],
                    categories = categories,
                    tags = tags,
                    initialSelectedId = frozenCatId,
                    initialNewName = null,
                    initialSelectedTagIds = frozenTagIds,
                    suggestedTagNames = emptyList(),
                    onConfirm = { name, cid, tagNames, tagIds ->
                        vm.changeCurrentCategory(name, cid)
                        vm.setCurrentTags(tagIds, tagNames)
                        categoryDialogFor = null
                    },
                    onDismiss = { categoryDialogFor = null },
                    // 分类对话框左下角的红色删除 → 弹确认框
                    onDelete = { categoryDialogFor = null; showDeleteConfirm = true }
                )
            }
        }
        Column(Modifier.readablePage(720.dp).imePadding().padding(padding)) {
            if (!hasKey) {
                Card(Modifier.fillMaxWidth().padding(12.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(s["solve.noKey"], color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { AppNav.switchTab(nav, AppNav.SETTINGS) }) { Text(s["solve.goSettings"]) }
                    }
                }
            }

            vm.error?.let { err ->
                Card(Modifier.fillMaxWidth().padding(8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(err, color = MaterialTheme.colorScheme.error)
                        if (vm.canRetryWithoutOlderImages) {
                            TextButton(onClick = vm::retryWithoutOlderImages, enabled = !vm.busy && !vm.dataBusy) {
                                Text(s["solve.retryWithoutOlderImages"])
                            }
                        }
                        TextButton(onClick = { vm.clearError() }) { Text(s["solve.gotIt"]) }
                    }
                }
            }

            if (vm.networkError && vm.streamInterrupted) {
                Card(Modifier.fillMaxWidth().padding(8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(s["solve.networkLost"], style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = vm::continueGeneration, enabled = !vm.busy && !vm.dataBusy) {
                            Text(
                                s["solve.continueGen"],
                                color = scheme.primary,
                                textDecoration = TextDecoration.Underline
                            )
                        }
                    }
                }
            }

            // 题目不再单独折叠显示：原题/我的提问已作为浅绿用户气泡显示在对话里

            // 多选不再切到缩略列表：仍在原消息界面上操作（气泡右上角圆圈 + 选中红框）
            // 保留等待响应与中断时的 WebView 气泡，即使正文还为空。
            val hasLiveBubble = vm.streamingText != null
            // ★ 2026-10-12：清屏占位只在**复习模式**下生效——否则一个残留的 switching 会把普通页面
            //   （错题本/图文提问）永久顶成「下一题」空白页（用户实测）。
            val showSwitching = switching && sessionMode == SessionMode.REVIEW
            if (showSwitching || (vm.chatItems.isEmpty() && !vm.busy && !hasLiveBubble)) {
                if (showSwitching) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            s["review.nextQuestion"],
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                } else if (!vm.askMode) {
                    // 非图文提问会话（如拍题/批改在失败后 chatItems 为空）**不能**显示大输入框，
                    // 否则用户会以为"被弹到图文提问界面、题目丢了"
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            s["solve.waitingQuestion"],
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
                    // ★ 空会话 + 图文提问：直接给大输入框（图文提问的入口）——
                    //   省掉"先进入独立输入页再跳转"的一跳，三种模式从此共用同一页
                    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {

                        documentAttachments()
                        OutlinedTextField(
                            value = draft.editorValue,
                            onValueChange = draft::updateEditor,
                            enabled = inputEnabled,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = draft.format.alignment.textAlign),
                            visualTransformation = remember(draft.format) { inputVisualTransformation(draft.format) },
                            placeholder = { Text(s["ask.placeholder"]) },
                            modifier = Modifier.fillMaxWidth().weight(1f).then(editorFocus(draft)),
                            maxLines = 12
                        )
                        if (selectedImages.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { pendingGallery = ImageGallery(selectedImages.map { GalleryImage(bytes = it) }, 0) }) {
                                Text(s.format("solve.imagesCount", "n" to "${selectedImages.size}"))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        moreTools()
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(enabled = canPickImages, onClick = ::pickImages) {
                                AppIconLabel(s["ask.addImage"])
                            }
                            Button(
                                onClick = {
                                    val requestImages = draft.attachments.mapNotNull(draft.images::get)
                                    vm.solveDirect(draft.text.trim(), requestImages, documents = draft.documents,
                                        format = draft.requestFormat(), ocrCorrections = draft.imageCorrections(),
                                        onSubmitted = ::finishSubmittedMessage)
                                },
                                enabled = !vm.busy && !vm.dataBusy && !importingAttachments &&
                                    (draft.text.isNotBlank() || selectedImages.isNotEmpty() || draft.documents.isNotEmpty()),
                                modifier = Modifier.height(52.dp)
                            ) { Text(s["solve.send"]) }
                        }
                    }
                }
            } else {
                if (activeMatch != null && matchCount > 1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { requestedMatch = (matchIndex + matchCount - 1) % matchCount }) {
                            Text(s["search.hit.previous"])
                        }
                        Text("${matchIndex + 1} / $matchCount", style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { requestedMatch = (matchIndex + 1) % matchCount }) {
                            Text(s["search.hit.next"])
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    ConversationWebView(
                        messages = messages,
                        notebookMatch = activeMatch,
                        notebookMatchText = activeMatch?.let { vm.notebookMatchText(it.questionId, it.answer) },
                        notebookMatchIndex = requestedMatch,
                        onNotebookMatch = { index, count ->
                            matchIndex = index
                            matchCount = count
                            if (count == 0) {
                                searchFinished = true
                                feedback.show(s["search.hit.missing"])
                            }
                        },
                        scrollTopSignal = scrollTopTick,
                        onContinue = { if (vm.initialAnswerPending) vm.generateMissingInitialAnswer() else vm.continueGeneration() },
                        onRegenerateLastAnswer = if (messages.lastOrNull()?.messageKey?.let(::canRegenerateLastAnswer) == true) {
                            { key -> if (canRegenerateLastAnswer(key)) vm.regenerate() }
                        } else null,
                        bookmarkJump = bookmarkJump,
                        bookmarkJumpSignal = bookmarkJumpTick,
                        onBookmarkText = if (!vm.busy && !vm.dataBusy && !vm.streamInterrupted && !editMode) { selection ->
                            feedback.show(s[vm.addBookmark(selection.text, selection.anchor)])
                        } else null,
                        onFindPdfText = if (!vm.busy && !editMode && vm.chatItems.any { item ->
                            item.documents.any { it.name.endsWith(".pdf", ignoreCase = true) }
                        }) { selection ->
                            val documents = selection.anchor?.let {
                                com.zsz.studyassistant.data.pdfDocumentsAtMessage(vm.chatItems, it.messageKey)
                            }.orEmpty()
                            pdfSource.find(selection.text, documents)
                        } else null,
                        onQuoteText = if (inputEnabled && sessionMode != SessionMode.REVIEW && !vm.busy && !editMode && !vm.editingSentMessage) { selection ->
                            draft.quote = selection
                            quoteFocusSignal++
                        } else null,
                        // 长按气泡 → 进入多选并选中该条（多选态下长按无效：只允许单次点击选择，JS 侧已拦截，这里再兜一层）
                        // Real question/answer bubbles may be selected; pending placeholders cannot.
                        editableSentMessageKey = editableSentKey,
                        onEditSentMessage = { key -> inputScope.launch { vm.editSentMessage(key) } },
                        onLongPressMessage = { idx ->
                            // 允许的条目：chatItems 里的 + （中止后的）虚拟尾气泡（见 isSelectableIndexOf）
                            if (!editMode && !vm.editingSentMessage && sessionMode != SessionMode.REVIEW && !vm.busy && isSelectableIndexOf(idx)) {
                                editMode = true
                                selectedIndices = if (idx in lockedIndices) emptySet() else setOf(idx)
                            }
                        },
                        // 多选态：气泡右上角圆圈 + 选中红框；点气泡切换选中
                        selectionMode = editMode,
                        selectedIndices = selectedIndices,
                        lockedIndices = lockedIndices,
                        onToggleSelect = { idx ->
                            if (isSelectableIndexOf(idx) && idx !in lockedIndices) {
                                selectedIndices = if (selectedIndices.contains(idx)) selectedIndices - idx else selectedIndices + idx
                            }
                        },
                        scrollBottomSignal = scrollBottomTick,
                        followQuestionSignal = followQuestionTick,
                        compactTop = true,
                        returnQuoteSignal = returnQuoteTick,
                        clearQuoteHighlightSignal = clearQuoteHighlightTick,
                        onQuoteReturnAvailable = { quoteReturnAvailable = it },
                        resetScrollSignal = resetScrollTick,
                        noFollowSignal = noFollowTick,
                        onAtTopChange = { atTop = it },
                        onScrollableChange = { scrollable = it },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 4.dp)
                            .onGloballyPositioned { conversationBounds = it.boundsInRoot() },
                        // 深色主题：气泡/正文/思考块配色由网页内 CSS 变量切换
                        dark = darkTheme,
                        // C14 字号档位：网页内文字同步缩放
                        fontScale = fontScaleFactor,
                        // 思考区展开/折叠的**全局记忆**（记住最后一次操作，换题也一致）
                        thinkPref = thinkPref,
                        onThinkToggled = { open ->
                            thinkPref = if (open) "open" else "closed"
                            com.zsz.studyassistant.data.CapturePrefs.setThinkExpandPref(context, thinkPref)
                        }
                    )
                    // 快速跳转按钮：仅在**内容超过一屏**时出现；在顶部显示 ↓（一按滚到最底），否则 ↑（一按回到顶部）
                    if (!editMode && (scrollable || quoteReturnAvailable)) {
                        Column(
                            Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (quoteReturnAvailable) Surface(
                                onClick = { returnQuoteTick++ }, shape = CircleShape,
                                color = scheme.secondaryContainer,
                                contentColor = scheme.onSecondaryContainer,
                                border = BorderStroke(1.dp, scheme.outlineVariant),
                                shadowElevation = 3.dp,
                                modifier = Modifier.size(44.dp).semantics { contentDescription = s["solve.returnToFollowUp"] }
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    val arrowColor = androidx.compose.material3.LocalContentColor.current
                                    androidx.compose.foundation.Canvas(Modifier.size(24.dp)) {
                                        val unit = size.width / 24f
                                        val path = androidx.compose.ui.graphics.Path().apply {
                                            moveTo(20f * unit, 4f * unit)
                                            lineTo(20f * unit, 14f * unit)
                                            lineTo(4f * unit, 14f * unit)
                                            moveTo(10f * unit, 8f * unit)
                                            lineTo(4f * unit, 14f * unit)
                                            lineTo(10f * unit, 20f * unit)
                                        }
                                        drawPath(path, arrowColor, style = androidx.compose.ui.graphics.drawscope.Stroke(
                                            width = 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round,
                                            join = androidx.compose.ui.graphics.StrokeJoin.Round))
                                    }
                                }
                            }
                            if (scrollable) ConversationScrollButton(atTop,
                                onTop = { scrollTopTick++ }, onBottom = { scrollBottomTick++ })
                        }
                    }
                }
            }

            // 复习结束（手动点按钮走到头、或重做后「下一题」走到头）：
            // ★ **显式回主页**。原来只 popBackStack()：当复习是从底部页签/通知进入、栈里没有可退页面时
            //   会直接把 Activity 退掉 → 表现为"点熟悉后回到桌面"。
            val onReviewFinished: () -> Unit = {
                vm.exitReviewMode()
                AppNav.switchTab(nav, AppNav.HOME)
                feedback.show(s["review.roundDone"])
            }

            // B6 重做：批改完成 → 显示"已按批改结果更新掌握度"，并可继续下一题
            vm.redoMessage?.let { msg ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(msg, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((level, key) in listOf(0 to "solve.forgot", 1 to "solve.vague", 2 to "solve.familiar")) {
                            AppOutlinedButton(enabled = !vm.reviewBusy && !vm.isDeleted, onClick = { vm.confirmRedo(level, onReviewFinished) },
                                modifier = Modifier.weight(1f)) { Text(s[key]) }
                        }
                    }
                }
            }

            if (sessionMode == SessionMode.REVIEW) {
                if (vm.busy) ConversationGenerationStatus(s[vm.toolProgress ?: "solve.waitingResponse"])
                val familiar = if (darkTheme) Color(0xFF254C31) else Color(0xFFD1EAD5)
                val vague = if (darkTheme) Color(0xFF624700) else Color(0xFFF9DE9B)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val total = dailyPlan?.planned?.size ?: 0
                    val cur = dailyPlan?.completed ?: 0
                    LinearProgressIndicator(
                        progress = { cur.toFloat() / total.coerceAtLeast(1) },
                        modifier = Modifier.weight(1f).height(8.dp),
                        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "$cur/$total",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.width(6.dp))
                    TextButton(onClick = {
                        if (answerRevealed) {
                            resetScrollTick++          // 收起解答 → 回到顶部
                            answerRevealed = false
                        } else {
                            noFollowTick++             // 看解答 → 画面保持不动
                            answerRevealed = true
                        }
                    }) {
                        Text(if (answerRevealed) s["review.hideAnswer"] else s["review.showAnswer"])
                    }
                }
                // B6 重做：先在纸上自己写一遍 → 拍一张 → AI 批改并**自动**更新掌握度
                AppOutlinedButton(
                    onClick = {
                        vm.startRedo()
                        nav.navigate(AppNav.GRADE)
                    },
                    shape = smoothPill(),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(46.dp)
                ) { Text(s["redo.entry"]) }
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { vm.reviewNext(2, onReviewFinished) },
                        enabled = !vm.reviewBusy && !vm.isDeleted,
                        modifier = Modifier.weight(1f).height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = familiar, contentColor = contrastForeground(familiar))
                    ) { Text(s["solve.familiar"]) }
                    Button(
                        onClick = { vm.reviewNext(1, onReviewFinished) },
                        enabled = !vm.reviewBusy && !vm.isDeleted,
                        modifier = Modifier.weight(1f).height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = vague, contentColor = contrastForeground(vague))
                    ) { Text(s["solve.vague"]) }
                    Button(
                        onClick = { vm.reviewNext(0, onReviewFinished) },
                        enabled = !vm.reviewBusy && !vm.isDeleted,
                        modifier = Modifier.weight(1f).height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
                    ) { Text(s["solve.forgot"]) }
                }
            } else if (vm.chatItems.isNotEmpty() || vm.busy) {
                ConversationInputBar(
                    value = draft.text,
                    onValueChange = { if (inputEnabled) draft.appendText(it.removePrefix(draft.text)) },
                    images = selectedImages,
                    onRemoveImage = { bytes -> if (inputEnabled) draft.attachments = attachments.filterNot { loaded[it] === bytes } },
                    onPickImages = ::pickImages,
                    canPickImages = canPickImages,
                    onSend = {
                        val requestImages = draft.attachments.mapNotNull(draft.images::get)
                        vm.sendFollowUp(draft.text.trim(), requestImages, draft.quote?.text, draft.quote?.anchor,
                                documents = draft.documents, excludedDocumentHashes = draft.excludedDocumentHashes,
                                format = draft.requestFormat(), quoteFormat = draft.quote?.inputFormat,
                                ocrCorrections = draft.imageCorrections(), onSubmitted = {
                                    closeComposer()
                                    followQuestionTick++
                                })
                    },
                    sendBlocked = vm.busy || vm.dataBusy || importingAttachments,
                    hint = s["solve.followUpHint"],
                    sendLabel = s["solve.send"],
                    imageDesc = s["solve.imageDesc"],
                    quotedText = draft.quote?.text,
                    onRemoveQuote = { if (inputEnabled) draft.quote = null },
                    quoteFocusSignal = quoteFocusSignal,
                    draft = draft,
                    editorEnabled = inputEnabled,
                    canChangeImages = !vm.editMessageImagesLocked,
                    hasDocuments = draft.documents.isNotEmpty(),
                    attachments = documentAttachments,
                    tools = moreTools,
                    generationStatus = if (vm.busy) s[vm.toolProgress ?: "solve.waitingResponse"] else null,
                    header = {
                        if (vm.editingSentMessage) Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(s["solve.editingSentMessage"], Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = !importingAttachments, onClick = {
                                closeComposer()
                                vm.cancelSentMessageEdit()
                            }) { Text(s["common.cancel"]) }
                        }
                        ConversationContextControls(vm.chatItems, draft, replacingKey = vm.editingSentMessageKey,
                            enabled = !vm.busy && !vm.dataBusy && !importingAttachments)
                    }
                )
            }
        }
    }
}

/**
 * 分类选择对话框：暂不分类 / 已有分类 / 新建分类。
 * initialNewName 非空 → 进入新建模式；否则按 initialSelectedId（null=暂不分类）。
 * onConfirm(name, categoryId)：name 非空表示新建分类，categoryId 为 null 表示暂不分类。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CategoryDialog(
    title: String,
    categories: List<Category>,
    initialSelectedId: Long?,
    initialNewName: String?,
    onConfirm: (name: String?, categoryId: Long?) -> Unit,
    onDismiss: () -> Unit
) {
    var selId by remember { mutableStateOf(initialSelectedId) }
    var newMode by remember { mutableStateOf(!initialNewName.isNullOrBlank()) }
    var newName by remember { mutableStateOf(initialNewName ?: "") }
    val s = LocalStrings.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(s["solve.cat.choose"], style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                FilterChip(
                    selected = !newMode && selId == null,
                    onClick = { selId = null; newMode = false },
                    label = { Text(s["solve.noCategory"]) }
                )
                Spacer(Modifier.height(4.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(categories, key = { it.id }) { c ->
                        FilterChip(
                            selected = !newMode && selId == c.id,
                            onClick = { selId = c.id; newMode = false },
                            label = { Text(c.name) }
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                FilterChip(
                    selected = newMode,
                    onClick = { newMode = true },
                    label = { Text(s["solve.cat.new"]) }
                )
                if (newMode) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(s["solve.cat.name"]) },
                        singleLine = true
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (newMode && newName.isNotBlank()) {
                    onConfirm(newName.trim(), null)
                } else {
                    onConfirm(null, selId)
                }
            }) { Text(s["common.save"]) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(s["common.cancel"]) }
        }
    )
}

/** 编辑（多选删除）模式下的一条消息 */
@Composable
private fun EditMsgRow(item: ChatItem, selected: Boolean, onClick: () -> Unit) {
    val s = LocalStrings.current
    val isAssistant = item.role == "assistant"
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isAssistant) Color(0xFFE9E9E9) else Color(0xFFD8F2D8))
            .then(if (selected) Modifier.border(2.dp, Color(0xFF4CAF50), RoundedCornerShape(10.dp)) else Modifier)
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                (if (isAssistant) "🤖 " else "🧑 ") + item.content.replace('\n', ' '),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF111111)
            )
            if (!item.images.isNullOrEmpty()) {
                Text(s["solve.textImageMark"], style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
        }
        Box(
            Modifier.size(20.dp).background(if (selected) Color(0xFF4CAF50) else Color(0x88000000), CircleShape),
            contentAlignment = Alignment.Center
        ) { if (selected) Text("✓", color = Color.White, fontSize = 12.sp) }
    }
}

/**
 * 存题 / 详情页修改用：分类（单选）+ 知识点标签（多选 ≤5）。
 * onConfirm(name, categoryId, tagNames, tagIds)：name/tagNames 非空 → 新建分类/标签；categoryId/tagIds 为空 → 暂不分类/无标签。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SaveDialog(
    title: String,
    categories: List<Category>,
    tags: List<Tag>,
    initialSelectedId: Long?,
    initialNewName: String?,
    initialSelectedTagIds: List<Long>,
    suggestedTagNames: List<String>,
    onConfirm: (name: String?, categoryId: Long?, tagNames: List<String>, tagIds: List<Long>) -> Unit,
    onDismiss: () -> Unit,
    /**
     * B9 查重：非空 = 已存在题干相同（归一化后）的错题，保存前先弹一句确认。
     * 由调用方**预先算好**（查库是挂起操作，不适合放在按钮回调里）。
     */
    duplicateOf: String? = null,
    /** 非空时在对话框左下角显示红色「🗑 删除」（分类场景用） */
    onDelete: (() -> Unit)? = null
) {
    // 分类状态
    var selCatId by remember { mutableStateOf(initialSelectedId) }
    var newCatMode by remember { mutableStateOf(!initialNewName.isNullOrBlank()) }
    var newCatName by remember { mutableStateOf(initialNewName ?: "") }
    val s = LocalStrings.current

    // 标签：统一用"标签名"集合表示选中（含已有 tag 名与 AI 建议/新建名），最多 5 个
    val existingNames = remember(tags) { tags.map { it.name }.toSet() }
    val initNames = remember(initialSelectedTagIds, suggestedTagNames, tags) {
        val set = LinkedHashSet<String>()
        for (id in initialSelectedTagIds) tags.firstOrNull { it.id == id }?.name?.let { set += it }
        for (s in suggestedTagNames) { if (set.size < 5) set += s }
        set
    }
    var selectedNames by remember { mutableStateOf(initNames) }
    var newTag by remember { mutableStateOf("") }

    // B9：查重提示（非空 = 正在弹"可能已存过"确认框）+ 待确认的保存参数
    var dupWarn by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<SaveArgs?>(null) }

    fun toggleTagName(name: String) {
        if (selectedNames.contains(name)) {
            // ★ 必须"构造新集合再赋值"：原地修改同一个 Set 实例可能不触发重组（表现为点了去不掉）
            val ns = LinkedHashSet(selectedNames)
            ns.remove(name)
            selectedNames = ns
        } else if (selectedNames.size < 5) {
            val ns = LinkedHashSet(selectedNames)
            ns.add(name)
            selectedNames = ns
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(s["solve.cat.name"], style = MaterialTheme.typography.labelMedium)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !newCatMode && selCatId == null, onClick = { selCatId = null; newCatMode = false }, label = { Text(s["solve.noCategory"]) })
                }
                if (categories.isNotEmpty()) {
                    LazyRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(categories, key = { it.id }) { c ->
                            FilterChip(selected = !newCatMode && selCatId == c.id, onClick = { selCatId = c.id; newCatMode = false }, label = { Text(c.name) })
                        }
                    }
                }
                FilterChip(selected = newCatMode, onClick = { newCatMode = true }, label = { Text(s["solve.cat.new"]) })
                if (newCatMode) {
                    OutlinedTextField(value = newCatName, onValueChange = { newCatName = it }, label = { Text(s["solve.cat.name"]) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }

                Spacer(Modifier.height(14.dp))
                Text(s["solve.tags"], style = MaterialTheme.typography.labelMedium)
                // 下拉菜单选择已有标签（标签多时可上下滑动）
                var tagMenu by remember { mutableStateOf(false) }
                Box {
                    Button(onClick = { tagMenu = true }, modifier = Modifier.padding(top = 6.dp)) {
                        Text(s.format("solve.tags.selected", "n" to "${selectedNames.size}"))
                    }
                    DropdownMenu(expanded = tagMenu, onDismissRequest = { tagMenu = false }) {
                        if (tags.isEmpty()) {
                            DropdownMenuItem(text = { Text(s["solve.tags.empty"]) }, onClick = { tagMenu = false })
                        } else {
                            tags.forEach { t ->
                                DropdownMenuItem(
                                    text = { Text(t.name) },
                                    onClick = { toggleTagName(t.name) },
                                    trailingIcon = { if (selectedNames.contains(t.name)) Text("✓") }
                                )
                            }
                        }
                    }
                }
                // 已选（含预置/新建），点整块即移除
                if (selectedNames.isNotEmpty()) {
                    // ★★ 2026-10-14（用户反馈"取消勾选标签仍然很卡/时常失灵"）：
                    //   原来是 `Row + horizontalScroll`，而它外层还有 `Column(verticalScroll)` ——
                    //   **嵌套的横向滚动容器会把点击吞掉**（手指稍微一动就被判定成"横向滑动"，
                    //   于是"点 ✕ 取消勾选"经常不生效）。改成 **FlowRow 自动换行**：
                    //   不再有横向滚动容器，**整块 chip（含 ✕）都是点击区**，点按即取消 ✅
                    FlowRow(
                        Modifier
                            .padding(top = 6.dp)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        selectedNames.toList().forEachIndexed { idx, name ->
                            // ★ 加 key(name)：删除某个 chip 后，Compose 按**位置**复用 composable 会让
                            //   按下/抬起落到"顶替它位置"的邻居上（表现为点了取消却没反应/取消错东西）
                            key(name) {
                                FilterChip(
                                    selected = true,
                                    onClick = { toggleTagName(name) },
                                    label = { Text(name) },
                                    trailingIcon = { Text("✕", fontSize = 12.sp) }
                                )
                            }
                        }
                    }
                }
                // ★★ 2026-10-16（真机定位）：这里的间距**不能小**。
                //   「新增标签」输入框（OutlinedTextField）自带一块**向上扩大的触摸区**，
                //   间距太小时它会盖住上面那排标签 chip 的**下半部分** ——
                //   表现为"点标签中间没反应、点最右边 ✕ 才行"，且**只剩最后一行时最明显**
                //   （对话框变矮→内容下移，第二行正好落在被盖住的位置）。
                //   实测：chip 行底 y≈1810 以上可点、以下被吃；「取消」按钮（y≈2307）正常。
                //   故此处保留 ≥24dp 间隔，把这层重叠推开。
                Spacer(Modifier.height(24.dp))
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newTag,
                        onValueChange = { newTag = it },
                        modifier = Modifier.weight(1f),
                        label = { Text(s["solve.tags.new"]) },
                        singleLine = true,
                        placeholder = { Text(s["solve.tags.newHint"]) }
                    )
                    TextButton(onClick = {
                        val n = newTag.trim()
                        if (n.isNotEmpty() && n !in selectedNames && selectedNames.size < 5) { toggleTagName(n); newTag = "" }
                    }) { Text(s["solve.tags.add"]) }
                }
            }
        },
        confirmButton = {
            // 保存动作（两种布局共用，避免重复）
            val doSave: () -> Unit = {
                val cname = if (newCatMode && newCatName.isNotBlank()) newCatName.trim() else null
                // 拆分为已有 id + 待新建名
                val tagIds = mutableListOf<Long>()
                val newNames = mutableListOf<String>()
                for (name in selectedNames) {
                    val t = tags.firstOrNull { it.name == name }
                    if (t != null) tagIds += t.id else newNames += name
                }
                // B9：题干重复 → 先确认（只提示，不阻止；用户可"仍然保存"）
                if (duplicateOf != null) {
                    pendingSave = SaveArgs(cname, selCatId, newNames, tagIds)
                    dupWarn = true
                } else {
                    onConfirm(cname, selCatId, newNames, tagIds)
                }
            }
            if (onDelete == null) {
                // 首次保存：**不要**用 Row/Spacer（weight 会把整行撑满，导致 dismissButton 的「取消」被挤到下一行）
                TextButton(onClick = doSave) { Text(s["common.save"]) }
            } else {
                // 分类对话框：占满整行 → 删除贴最左，取消/保存留在右侧
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { onDelete() }) {
                        Text(s["common.delete"], color = Color(0xFFE53935))
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(s["common.cancel"]) }
                    TextButton(onClick = doSave) { Text(s["common.save"]) }
                }
            }
        },
        dismissButton = {
            if (onDelete == null) {
                TextButton(onClick = onDismiss) { Text(s["common.cancel"]) }
            }
        }
    )

    // B9：可能已存过 —— 叠在保存对话框之上（保留下面已选好的分类/标签，取消即可回去改）
    if (dupWarn && duplicateOf != null) {
        AlertDialog(
            onDismissRequest = { dupWarn = false },
            title = { Text(s["dup.title"]) },
            text = {
                Column {
                    Text(s["dup.text"])
                    Spacer(Modifier.height(8.dp))
                    Text(
                        TextPretty.oneLine(duplicateOf, 90),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingSave?.let { a -> onConfirm(a.name, a.cid, a.tagNames, a.tagIds) }
                    pendingSave = null
                    dupWarn = false
                }) { Text(s["dup.saveAnyway"]) }
            },
            dismissButton = {
                TextButton(onClick = { pendingSave = null; dupWarn = false }) { Text(s["common.cancel"]) }
            }
        )
    }
}

/** SaveDialog 待确认的保存参数（B9 查重确认用） */
private data class SaveArgs(
    val name: String?,
    val cid: Long?,
    val tagNames: List<String>,
    val tagIds: List<Long>
)


/** 在已有分类里找最相近的：完全相等 → 包含关系 → 共有 2 个以上相同字（优先已有科目，避免重复新建） */
private fun bestCategoryMatch(categories: List<Category>, name: String?): Category? {
    if (name.isNullOrBlank()) return null
    val n = name.trim()
    categories.firstOrNull { it.name.trim() == n }?.let { return it }
    categories.firstOrNull { it.name.contains(n) || n.contains(it.name.trim()) }?.let { return it }
    return categories
        .map { it to it.name.trim().count { ch -> n.contains(ch) } }
        .filter { it.second >= 2 }
        .maxByOrNull { it.second }?.first
}

// ─────────────────────────────────────────────────────────────
// 解题页「多模式共用模板」配置化
// 拍题 / 批改 / 图文提问 / 复习 / 错题本 共用同一个 SolveScreen，
// 差异全部集中到这里：以后新增模式 = 加一个枚举值 + 一份配置，不再满屏 if (sessionMode == SessionMode.GRADE)。
// ─────────────────────────────────────────────────────────────

/** 解题页的会话模式 */
enum class SessionMode { SOLVE, GRADE, ASK, REVIEW, NOTEBOOK }

/**
 * 各模式在共用界面上的差异配置。
 * 说明：只描述"模式差异"；"生成中/多选"等瞬时状态仍由 vm.busy / editMode 判断。
 */
data class SessionUiConfig(
    val mode: SessionMode,
    /** 顶栏右侧第一个按钮：[⏸ 中止 / 🔄 重新生成] */
    val showAbortOrRegen: Boolean,
    /** 顶栏最右按钮：[📚 存错题本 / 📁 分类] */
    val showSaveOrCategory: Boolean,
    /** 顶栏「练同类题」（复习模式专用） */
    val showPracticeSimilar: Boolean,
    /** 题目气泡锁定（批改模式下原题不可选/不可删） */
    val lockQuestionBubbles: Boolean
)

fun sessionConfig(mode: SessionMode): SessionUiConfig = when (mode) {
    SessionMode.SOLVE -> SessionUiConfig(mode, true, true, false, false)
    SessionMode.GRADE -> SessionUiConfig(mode, true, true, false, true)
    SessionMode.ASK -> SessionUiConfig(mode, true, true, false, false)
    SessionMode.NOTEBOOK -> SessionUiConfig(mode, true, true, false, false)
    SessionMode.REVIEW -> SessionUiConfig(mode, false, false, true, false)
}
