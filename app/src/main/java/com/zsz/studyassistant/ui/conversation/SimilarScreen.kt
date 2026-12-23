package com.zsz.studyassistant.ui

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.zsz.studyassistant.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 练同类题：AI 出一道同类题，先只显示题目，可互动；顶部「查看答案」再显示答案 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimilarScreen(nav: NavHostController, vm: MainViewModel) {
    androidx.compose.runtime.DisposableEffect(vm) { onDispose { vm.abortSimilar() } }
    val context = androidx.compose.ui.platform.LocalContext.current
    val s = LocalStrings.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val sessionId = vm.similarIdentity
    var input by remember(sessionId) { mutableStateOf("") }
    // 多选（长按进入）：与原消息界面就地操作
    var showSaveDialog by remember(sessionId) { mutableStateOf(false) }
    // 思考区展开/折叠的全局记忆（与解题页共用同一份偏好，跨题目一致）
    var thinkPref by remember {
        mutableStateOf(com.zsz.studyassistant.data.CapturePrefs.thinkExpandPref(context))
    }
    // 追问附图（与解题页一致，最多 3 张）
    var selectedImages by remember(sessionId) { mutableStateOf<List<ByteArray>>(emptyList()) }
    var pickingImages by remember(sessionId) { mutableStateOf(false) }
    var pickerSession by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val imageScope = rememberCoroutineScope()
    val feedback = LocalAppFeedback.current
    val categories by vm.categories.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    // 系统相册（有序选择）→ 追加附图
    val imagePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(3)
    ) { uris ->
        val owner = pickerSession
        pickerSession = null
        if (owner == sessionId && owner == vm.similarIdentity && uris.isNotEmpty() && !pickingImages) {
            val remaining = (3 - selectedImages.size).coerceAtLeast(0)
            pickingImages = true
            imageScope.launch {
                try {
                    val picked = withContext(Dispatchers.IO) { urisToCompressedBytes(context, uris.take(remaining)) }
                    if (owner == vm.similarIdentity) {
                        if (picked == null) feedback.show(s["camera.errRead"])
                        else selectedImages = (selectedImages + picked).take(3)
                    }
                } finally { pickingImages = false }
            }
        }
    }
    var scrollTopTick by remember { mutableIntStateOf(0) }
    // 「收起答案」时立刻回顶
    var resetScrollTick by remember { mutableIntStateOf(0) }
    // 「查看答案」时只关闭跟随、不动画面；「收起答案」时回顶
    var noFollowTick by remember { mutableIntStateOf(0) }
    var scrollBottomTick by remember { mutableIntStateOf(0) }
    var atTop by remember { mutableStateOf(true) }
    // 会话内容是否超过一屏：没超过就不显示 ↑/↓ 按钮
    var scrollable by remember { mutableStateOf(false) }
    val question = vm.similarQuestion
    val answer = vm.similarAnswer
    val revealed = vm.similarRevealed
    val followups = vm.similarMessages
    val failedPartial = vm.similarFollowupPartial.takeUnless { vm.similarBusy }
    val followupBubbles = remember(followups) {
        followups.map { item ->
            ChatMsg(if (item.role == "assistant") "assistant" else "user", item.content, images = item.images.orEmpty())
        }
    }
    val messages = remember(
        question, answer, s,
        followupBubbles,
        failedPartial,
        revealed,
        vm.similarStreamingText,
        vm.similarBusy,
        vm.similarInterrupted, vm.similarInterruptionMessage
    ) {
        buildList {
            // 出题中/被中止：流式文本就是题目本身（只含题目部分，答案不外显）；出题完成后用正式题目
            val qText = vm.similarQuestion ?: vm.similarStreamingText
            val qBase = qText ?: when {
                vm.similarInterrupted -> ""
                vm.similarBusy -> s["solve.thinking"]
                else -> null
            }
            if (qBase != null) {
                val interrupted = vm.similarInterrupted && !vm.similarBusy
                val content = if (interrupted) listOfNotNull(qBase.takeIf { it.isNotBlank() }, vm.similarInterruptionMessage)
                    .joinToString("\n\n") else qBase
                val action = if (vm.similarCanSave) s["solve.continue"] else s["similar.newQuestion"]
                add(ChatMsg("assistant", content, continuationLabel = action.takeIf { interrupted }))
            }
            addAll(followupBubbles)
            failedPartial?.let { add(ChatMsg("assistant", it)) }
            // 追问中：把流式回复作为最后一条实时气泡；首字未到时显示「思考中…」
            if (vm.similarQuestion != null && vm.similarStreamingText != null) {
                val live = vm.similarStreamingText!!
                add(ChatMsg("assistant", if (live.isEmpty()) s["solve.thinking"] else live + "\n\n▍"))
            }
            if (revealed && vm.similarAnswer != null) add(ChatMsg("assistant", s.format("similar.answerPrefix", "body" to vm.similarAnswer!!)))
        }
    }

    var editMode by remember(sessionId, followups, revealed, vm.similarBusy) { mutableStateOf(false) }
    var selectedIndices by remember(sessionId, followups, revealed, vm.similarBusy) { mutableStateOf<Set<Int>>(emptySet()) }
    var showDeleteConfirm by remember(sessionId, followups, revealed, vm.similarBusy) { mutableStateOf(false) }
    // 只允许选择追问往返；题目和已展开的参考答案均为固定气泡。
    val lockedIndices = remember(messages, revealed, answer, failedPartial) {
        buildSet {
            messages.indexOfFirst { it.role == "assistant" }.takeIf { it >= 0 }?.let { add(it) }
            if (revealed && answer != null) add(messages.lastIndex)
            if (failedPartial != null) add(messages.lastIndex - if (revealed && answer != null) 1 else 0)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (editMode) {
                        val selectable = messages.indices.filter { it !in lockedIndices }
                        val allSelected = selectable.isNotEmpty() && selectedIndices.size == selectable.size
                        SelectionSummary(selectedIndices.size, allSelected, "solve.selectedCount") {
                            selectedIndices = if (allSelected) emptySet() else selectable.toSet()
                        }
                    } else {
                        Text(s["similar.title"], fontSize = SUBPAGE_TITLE, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    // 内边距收紧 → 标题离 ← 更近（内部页面统一处理）
                    val pad = PaddingValues(horizontal = 4.dp)
                    if (editMode) {
                        TextButton(onClick = { editMode = false; selectedIndices = emptySet() }, contentPadding = pad) { Text("✕") }
                    } else {
                        SubPageBackArrow(onClick = { nav.popBackStack() })
                    }
                },
                actions = {
                    // 紧凑右对齐：只放「重新生成 / 中止生成」+「存错题本」（查看答案已移到左下角椭圆按钮）
                    val smallPad = PaddingValues(horizontal = 4.dp)
                    if (editMode) {
                        TextButton(onClick = { showDeleteConfirm = true }, enabled = selectedIndices.isNotEmpty(), contentPadding = smallPad) { Text(s["solve.delete"], fontSize = BTN_LABEL) }
                    } else {
                        // 生成中：⏸ 中止生成；空闲：🔄 重新生成（清空会话并重出一道题）
                        val questionShown = vm.similarQuestion != null || vm.similarStreamingText != null
                        if (vm.similarBusy) {
                            TextButton(onClick = { vm.abortSimilar() }, contentPadding = smallPad) {
                                Text(s["solve.abort"], fontSize = BTN_LABEL, maxLines = 1, softWrap = false)
                            }
                        } else if (questionShown || vm.similarInterrupted) {
                            // 出题完成、或被中止 → 都可「重新生成」（清空会话重出一题）
                            TextButton(onClick = { if (sessionId == vm.similarIdentity) vm.startSimilar() }, contentPadding = smallPad) {
                                Text(s["similar.newQuestion"], fontSize = BTN_LABEL, maxLines = 1, softWrap = false)
                            }
                        }
                        // 存错题本（逻辑同解题页：选分类/标签后保存；已存再点 = 取消保存）
                        val saved = vm.similarSavedQuestionId != null
                        TextButton(
                            onClick = {
                                if (saved) vm.unsaveSimilarFromNotebook() else showSaveDialog = true
                            },
                            enabled = vm.similarCanSave,
                            contentPadding = smallPad
                        ) {
                            val label = if (saved) s["solve.savedToNotebook"] else s["solve.saveToNotebook"]
                            if (saved) Text(label, color = Color(0xFF4CAF50), fontSize = BTN_LABEL, maxLines = 1, softWrap = false)
                            else Text(label, fontSize = BTN_LABEL, maxLines = 1, softWrap = false)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().imePadding().padding(padding)) {
            // 出题/追问生成中也走 WebView：首字未到时由「思考中…」气泡占位（不再用居中文字）
            if (messages.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(s["solve.thinking"], style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    ConversationWebView(
                        messages = messages,
                        scrollTopSignal = scrollTopTick,
                        scrollBottomSignal = scrollBottomTick,
                        resetScrollSignal = resetScrollTick,
                        noFollowSignal = noFollowTick,
                        onAtTopChange = { atTop = it },
                        onScrollableChange = { scrollable = it },
                        onContinue = { if (sessionId == vm.similarIdentity) vm.continueSimilar() },
                        // 长按气泡 → 进入多选并选中该条（多选态下长按无效：只允许单次点击选择）
                        onLongPressMessage = { idx ->
                            if (!editMode && !vm.similarBusy && idx in messages.indices) {
                                if (idx in lockedIndices) {
                                    editMode = true
                                    selectedIndices = emptySet()
                                } else if (editMode) {
                                    selectedIndices = if (selectedIndices.contains(idx)) selectedIndices - idx else selectedIndices + idx
                                } else {
                                    editMode = true
                                    selectedIndices = setOf(idx)
                                }
                            }
                        },
                        selectionMode = editMode,
                        selectedIndices = selectedIndices,
                        lockedIndices = lockedIndices,
                        onToggleSelect = { idx ->
                            if (idx in messages.indices && idx !in lockedIndices) {
                                selectedIndices = if (selectedIndices.contains(idx)) selectedIndices - idx else selectedIndices + idx
                            }
                        },
                        modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
                        // 深色主题：气泡/正文/思考块配色由网页内 CSS 变量切换
                        dark = rememberDarkTheme(vm.theme),
                        // C14 字号档位：网页内文字同步缩放
                        fontScale = vm.fontScale.factor,
                        // 思考区展开/折叠的全局记忆（与解题页共用同一份偏好）
                        thinkPref = thinkPref,
                        onThinkToggled = { open ->
                            thinkPref = if (open) "open" else "closed"
                            com.zsz.studyassistant.data.CapturePrefs.setThinkExpandPref(context, thinkPref)
                        }
                    )
                    // 左下角椭圆按钮：查看答案 / 收起答案（答案未生成好时置灰）
                    if (!editMode && (question != null || vm.similarStreamingText != null || revealed)) {
                        Surface(
                            onClick = {
                                if (revealed) {
                                    // 收起解答：回到顶部
                                    resetScrollTick++
                                    vm.hideSimilarAnswer()
                                } else {
                                    // 查看答案：画面保持不动（只关闭自动跟随）
                                    noFollowTick++
                                    vm.revealSimilarAnswer()
                                }
                            },
                            enabled = revealed || answer != null,
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.95f),
                            shadowElevation = 3.dp,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = 12.dp, bottom = 12.dp)
                        ) {
                            Text(
                                if (revealed) s["review.hideAnswer"] else s["similar.showAnswer"],
                                fontSize = BTN_LABEL,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                            )
                        }
                    }
                    // 快速跳转：仅在**内容超过一屏**时出现；顶部时显示 ↓（滚到最底），否则 ↑（回到顶部）
                    if (!editMode && scrollable) {
                        Surface(
                            onClick = { if (atTop) scrollBottomTick++ else scrollTopTick++ },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
                            shadowElevation = 3.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 12.dp, bottom = 12.dp)
                                .size(44.dp)
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(if (atTop) "↓" else "↑", fontSize = 19.sp, color = MaterialTheme.colorScheme.onSecondaryContainer)
                            }
                        }
                    }
                }
            }
            if (!editMode && !vm.similarBusy) vm.similarFollowupError?.let { detail ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(detail, Modifier.weight(1f), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = vm::retrySimilarFollowup) { Text(s["update.retry"]) }
                }
            }
            // 底部：输入栏（与解题页同一组件：附图 + 公式键盘 + 图库 + 发送）
            if (vm.similarCanSave) {
                ConversationInputBar(
                    value = input,
                    onValueChange = { input = it },
                    images = selectedImages,
                    onRemoveImage = { selectedImages = selectedImages - it },
                    onPickImages = {
                        pickerSession = sessionId
                        imagePicker.launch(imagePickRequest(maxItems = 3))
                    },
                    onSend = {
                        val text = input
                        val images = selectedImages
                        if (sessionId == vm.similarIdentity) {
                            vm.sendSimilar(text, images, onAccepted = {
                                focus.clearFocus(force = true)
                                keyboard?.hide()
                                if (input == text) input = ""
                                selectedImages = selectedImages.filterNot { it in images }
                                scrollBottomTick++
                            }, onFailure = { feedback.show(it) })
                        }
                    },
                    busy = vm.similarBusy || pickingImages,
                    hint = s["similar.hint"],
                    sendLabel = s["solve.send"],
                    imageDesc = s["solve.imageDesc"],
                    modifier = Modifier.navigationBarsPadding()
                )
            }
        }

        // 存错题本：选分类/标签（与解题页同一对话框，保存的是这道同类题）
        if (showSaveDialog && vm.similarCanSave) {
            // B9 查重：同类题也可能与已存的题重复（打开对话框时先查一次）
            var dupOf by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(vm.similarQuestion) {
                dupOf = vm.similarQuestion?.let { vm.findDuplicateQuestion(it)?.text }
            }
            SaveDialog(
                title = s["solve.catPicker.select"],
                categories = categories,
                tags = tags,
                initialSelectedId = null,
                initialNewName = null,
                initialSelectedTagIds = emptyList(),
                suggestedTagNames = emptyList(),
                duplicateOf = dupOf,
                onConfirm = { name, cid, tagNames, tagIds ->
                    if (sessionId == vm.similarIdentity) vm.saveSimilarToNotebook(name, cid, tagNames, tagIds)
                    showSaveDialog = false
                },
                onDismiss = { showSaveDialog = false }
            )
        }
        // 删除确认（与解题页一致）
        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text(s["solve.deleteMessages.title"]) },
                text = { Text(s.format("solve.deleteMessages.text", "n" to "${selectedIndices.size}")) },
                confirmButton = {
                    TextButton(onClick = {
                        if (sessionId == vm.similarIdentity && followups === vm.similarMessages) {
                            vm.deleteSimilarItems(selectedIndices.filter { it !in lockedIndices }.sorted())
                        }
                        showDeleteConfirm = false
                        editMode = false
                        selectedIndices = emptySet()
                    }) { Text(s["common.ok"]) }
                },
                dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text(s["common.cancel"]) } }
            )
        }
    }
}
