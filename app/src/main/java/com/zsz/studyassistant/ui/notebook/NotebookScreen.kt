package com.zsz.studyassistant.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.zsz.studyassistant.MainViewModel
import com.zsz.studyassistant.data.Category
import com.zsz.studyassistant.data.UNCATEGORIZED_ORDER_ID
import com.zsz.studyassistant.data.categoryChipOrder
import com.zsz.studyassistant.data.moveCategoryOrder
import com.zsz.studyassistant.data.NotebookSortMode
import com.zsz.studyassistant.data.QuestionPreview
import com.zsz.studyassistant.data.QuestionTag
import com.zsz.studyassistant.data.mergeImageKeys
import com.zsz.studyassistant.data.questionImageBase64
import com.zsz.studyassistant.data.Tag
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 复用同一个格式化器，避免列表每项每次重组都新建 SimpleDateFormat */
private val TIME_FMT = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun NotebookScreen(nav: NavHostController, vm: MainViewModel) {
    val s = LocalStrings.current
    val haptics = LocalHapticFeedback.current
    val questions by vm.notebook.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val archived by vm.archivedCategoryIds.collectAsStateWithLifecycle()
    val categoryById = remember(categories) { categories.associateBy { it.id } }
    val tags by vm.tags.collectAsStateWithLifecycle()
    val questionTags by vm.questionTags.collectAsStateWithLifecycle()
    var filterCategoryId by rememberSaveable { mutableStateOf<Long?>(null) } // null = 全部
    var showUncategorized by rememberSaveable { mutableStateOf(false) }
    var filterTagIds by rememberSaveable(stateSaver = listSaver<Set<Long>, Long>(
        save = { it.toList() }, restore = { it.toSet() }
    )) { mutableStateOf<Set<Long>>(emptySet()) }
    val notebookEntry = remember(nav) { nav.getBackStackEntry(AppNav.NOTEBOOK) }
    val tagResult by remember(notebookEntry) {
        notebookEntry.savedStateHandle.getStateFlow<LongArray?>(AppNav.NOTEBOOK_TAG_RESULT, null)
    }.collectAsStateWithLifecycle()
    LaunchedEffect(tagResult) {
        tagResult?.let { existingIds ->
            // Use the completed merge's inventory, not a transient empty Room flow on re-entry.
            filterTagIds = filterTagIds.intersect(existingIds.toSet())
            notebookEntry.savedStateHandle[AppNav.NOTEBOOK_TAG_RESULT] = null
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val sortMode by vm.notebookSort.collectAsStateWithLifecycle()
    // 列表滚动状态：切换排序后**主动回到顶部**。
    // 不这样做的话，LazyVerticalStaggeredGrid 会按"第一个可见项的 key"锚定滚动位置：
    // 你在顶部时第一个可见项是"最近添加"的那道题，切换成"最早添加"后它跑到列表末尾 →
    // 视图跟着它跳到**底部**（用户实测反馈的 bug）。
    val gridState = rememberLazyStaggeredGridState()
    var appliedSort by rememberSaveable { mutableStateOf(sortMode.id) }
    LaunchedEffect(sortMode) {
        if (appliedSort != sortMode.id) {
            gridState.scrollToItem(0)
            appliedSort = sortMode.id
        }
    }
    var page by remember { mutableStateOf("list") }   // list / manage（科目管理）
    var selectionMode by remember { mutableStateOf(false) }
    var requestedIds by remember { mutableStateOf<Set<com.zsz.studyassistant.data.QuestionId>>(emptySet()) }
    var showBatchCategory by remember { mutableStateOf(false) }
    var showBatchDelete by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    var requestSearchFocus by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current

    fun closeSearch() {
        searchOpen = false
        keyboard?.hide()
    }

    // 返回键：科目管理 → 回列表；搜索打开 → 先关搜索
    BackHandler(enabled = page != "list" || searchOpen) {
        if (page != "list") { page = "list"; searchOpen = false } else closeSearch()
    }

    fun exitSelection() { selectionMode = false; requestedIds = emptySet() }

    // 每题 → 其 tagId 列表；tagId → Tag
    val tagById = remember(tags) { tags.associateBy { it.id } }

    val keyword=query.trim()
    val searchMatches by remember(vm,keyword) { vm.notebookMatches(keyword) }.collectAsStateWithLifecycle(initialValue=null)
    val searching=keyword.isNotEmpty() && searchMatches?.first!=keyword
    val searchFailed=keyword.isNotEmpty() && searchMatches?.first==keyword && searchMatches?.second==null

    val matched = remember(keyword, searchMatches) {
        if (keyword.isEmpty()) null else if (searchMatches?.first == keyword) searchMatches?.second?.keys.orEmpty() else emptySet()
    }
    val projection = rememberNotebookProjection(questions, questionTags, showUncategorized, filterCategoryId, filterTagIds, matched)
    val categoryCounts = projection.counts
    val qTagIds = projection.tags
    val filtered = remember(projection.rows, archived) {
        if (archived.isEmpty()) projection.rows else projection.rows.sortedBy { it.categoryId in archived }
    }
    val baseCategoryOrder = remember(categories, categoryCounts, vm.customCategoryOrderEnabled, vm.customCategoryOrder) {
        categoryChipOrder(categories.map { it.id }, categoryCounts, vm.customCategoryOrderEnabled, vm.customCategoryOrder)
    }
    val chipOrder = remember(baseCategoryOrder, archived) { baseCategoryOrder.sortedBy { it in archived } }

    // A refreshed list must never apply a batch action to rows no longer on screen.
    val selectedIds = remember(filtered, requestedIds) {
        if (requestedIds.isEmpty()) emptySet() else filtered.mapNotNullTo(mutableSetOf()) { row ->
            row.id.takeIf { it in requestedIds }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                title = {
                    if (selectionMode) {
                        // 多选：小字号（与解题页会话多选一致）——左侧「全选/取消全选」+ 已选条数
                        // 全部不换行，避免被右侧按钮挤成两行
                        val allSelected = filtered.isNotEmpty() && selectedIds.size == filtered.size
                        SelectionSummary(selectedIds.size, allSelected, "notebook.selectedCount") {
                            requestedIds = if (allSelected) emptySet() else filtered.map { it.id }.toSet()
                        }
                    } else {
                        // 页标题：只写「错题本」（题数已挪到「按标签搜索」那一行右侧 → 「当前列表共 N 题」）
                        Text(
                            if (page == "manage") s["catManage.title"] else s["notebook.titlePlain"],
                            fontSize = SUBPAGE_TITLE,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    when {
                        // 多选：✕ 用紧凑 TextButton（IconButton 固定 48dp，会挤占标题空间）
                        selectionMode -> TextButton(
                            onClick = { exitSelection() },
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) { Text("✕", fontSize = 18.sp) }
                        // 返回箭头也用紧凑 TextButton：宽度只有"箭头 + 4dp"，标题因此更靠近 ←（用户要求）
                        page == "manage" -> SubPageBackArrow(onClick = { page = "list"; searchOpen = false })
                        else -> SubPageBackArrow(onClick = { nav.popBackStack() })
                    }
                },
                actions = {
                    when {
                        page == "manage" -> {
                            FilterChip(selected = vm.customCategoryOrderEnabled, onClick = {
                                if (!vm.customCategoryOrderEnabled && vm.customCategoryOrder.isEmpty()) vm.updateCustomCategoryOrder(baseCategoryOrder)
                                vm.updateCustomCategoryOrderEnabled(!vm.customCategoryOrderEnabled)
                            }, label = { Text(s["catManage.customOrder"], fontSize = BTN_LABEL_SOLVE) },
                                trailingIcon = { if (vm.customCategoryOrderEnabled) Text("✓") })
                        }
                        selectionMode -> {
                            // 三个按钮紧凑摆放（缩小左右内边距），给标题让出空间
                            val compact = PaddingValues(horizontal = 4.dp)
                            TextButton(onClick = { showBatchCategory = true }, enabled = selectedIds.isNotEmpty(), contentPadding = compact) { Text(s["notebook.category"], maxLines = 1, softWrap = false) }
                            TextButton(onClick = { showBatchDelete = true }, enabled = selectedIds.isNotEmpty(), contentPadding = compact) { Text(s["solve.delete"], maxLines = 1, softWrap = false) }
                        }
                        else -> {
                            // 🔍 搜索：点开才出现搜索框，再点别处关闭
                            // ★ 2026-10-14（用户要求）：与解题页「⏸ 中止 / 🔄 重新生成」**同字号** →
                            //   用它们同一个常量 BTN_LABEL_SOLVE（13sp），别再自创字号。
                            TextButton(
                                onClick = { if (searchOpen) closeSearch() else { searchOpen = true; requestSearchFocus = true } },
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) { Text("🔍", fontSize = BTN_LABEL_SOLVE) }
                            // ⇅ 排序（A5）：最近添加 / 最早添加 / 下次复习 / 复习次数 / 最不熟
                            Box {
                                TextButton(onClick = { sortMenu = true }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                    Text(s["notebook.sort"], fontSize = BTN_LABEL_SOLVE, maxLines = 1, softWrap = false)
                                }
                                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                    NotebookSortMode.menuOrder.forEach { m ->
                                        DropdownMenuItem(
                                            text = { Text(s["notebook.sort.${m.id}"]) },
                                            onClick = { vm.setNotebookSort(m); sortMenu = false },
                                            modifier = Modifier.semantics { this.selected = m == sortMode },
                                            trailingIcon = { if (m == sortMode) Text("✓") }
                                        )
                                    }
                                }
                            }
                            Box {
                                TextButton(onClick = { moreMenu = true }) {
                                    Text(settingsStructureStrings(LocalUiLang.current)["more"], fontSize = BTN_LABEL_SOLVE)
                                }
                                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                                    DropdownMenuItem(text = { Text(s["catManage.title"]) }, onClick = {
                                        moreMenu = false; page = "manage"; searchOpen = false
                                    })
                                    DropdownMenuItem(text = { Text(s["tagMerge.title"]) }, onClick = {
                                        moreMenu = false; AppNav.openNotebookTags(nav)
                                    })
                                }
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (page == "manage") {
            CategoryManagePage(
                vm = vm,
                categories = categories,
                categoryOrder = chipOrder,
                baseCategoryOrder = baseCategoryOrder,
                archived = archived,
                counts = categoryCounts,
                modifier = Modifier.fillMaxSize().padding(padding)
            )
            return@Scaffold
        }
        // 点空白处关闭搜索框（卡片/按钮自己处理点击，不受影响）
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .pointerInput(searchOpen) {
                    if (searchOpen) {
                        detectTapGestures {
                            searchOpen = false
                            keyboard?.hide()
                        }
                    }
                }
        ) {
            if (!selectionMode) {
                // 搜索框：点标题栏 🔍 才出现
                if (searchOpen) {
                    LaunchedEffect(requestSearchFocus) {
                        if (requestSearchFocus) { searchFocus.requestFocus(); requestSearchFocus = false }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).focusRequester(searchFocus),
                        placeholder = { Text(s["notebook.search"], style = MaterialTheme.typography.bodySmall) },
                        singleLine = true,
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                TextButton(onClick = { query = "" }) { Text("✕") }
                            }
                        },
                        shape = RoundedCornerShape(12.dp)
                    )
                }
                // 分类筛选 chips（全部 / 未分类 / 各分类）
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = filterCategoryId == null && !showUncategorized,
                            onClick = { filterCategoryId = null; showUncategorized = false },
                            label = { Text(s["notebook.filter.all"]) }
                        )
                    }
                    items(chipOrder, key = { it }) { id ->
                        val category = categoryById[id]
                        FilterChip(
                            selected = if (id == UNCATEGORIZED_ORDER_ID) showUncategorized else filterCategoryId == id && !showUncategorized,
                            onClick = { showUncategorized = id == UNCATEGORIZED_ORDER_ID; filterCategoryId = category?.id },
                            label = { Text(category?.name ?: s["notebook.filter.uncategorized"]) }
                        )
                    }
                }
                // Wrap filter actions at narrow widths and large font sizes.
                var tagMenu by remember { mutableStateOf(false) }
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    if (tags.isNotEmpty()) {
                        Box {
                            Button(onClick = { tagMenu = true }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                                Text(
                                    if (filterTagIds.isEmpty()) s["notebook.filter.tags"] else s.format("notebook.filter.tagsSelected", "n" to "${filterTagIds.size}")
                                )
                            }
                            DropdownMenu(expanded = tagMenu, onDismissRequest = { tagMenu = false }) {
                                tags.forEach { tag ->
                                    DropdownMenuItem(
                                        text = { Text(tag.name) },
                                        onClick = {
                                            filterTagIds = if (filterTagIds.contains(tag.id)) filterTagIds - tag.id else filterTagIds + tag.id
                                        },
                                        modifier = Modifier.semantics { this.selected = filterTagIds.contains(tag.id) },
                                        trailingIcon = { if (filterTagIds.contains(tag.id)) Text("✓") }
                                    )
                                }
                            }
                        }
                    }
                    NotebookPracticeEntry(
                        store = vm.notebookPractice,
                        canStart = filtered.isNotEmpty() && !searching && !searchFailed,
                        ids = { filtered.map { it.id } },
                        open = {
                            keyboard?.hide()
                            nav.navigate(AppNav.NOTEBOOK_PRACTICE) { launchSingleTop = true }
                        }
                    )
                    Text(
                        s.format("notebook.listCount", "n" to "${filtered.size}"),
                        modifier = Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if(searching || searchFailed) {
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                    if(searching) androidx.compose.material3.CircularProgressIndicator()
                    else Text(s["notebook.searchFailed"],color=MaterialTheme.colorScheme.error)
                }
            } else if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        when {
                            showUncategorized -> s["notebook.empty.uncategorized"]
                            filterCategoryId != null -> s["notebook.empty.category"]
                            filterTagIds.isNotEmpty() -> s["notebook.empty.tag"]
                            else -> s["notebook.empty.default"]
                        }
                    )
                }
            } else {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Adaptive(156.dp),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalItemSpacing = 8.dp
                ) {
                    // 瀑布流：卡片高度随图片比例错开，新→旧 从左到右、从上到下
                    staggeredItems(filtered, key = { it.id }) { q ->
                        NotebookItem(
                            q = q,
                            modifier = Modifier.animateItem(fadeInSpec = null, placementSpec = tween(180), fadeOutSpec = tween(140)),
                            snippet = searchMatches?.takeIf { keyword.isNotEmpty() && it.first == keyword }?.second?.get(q.id),
                            tags = (qTagIds[q.id] ?: emptyList()).mapNotNull { tagById[it] },
                            selectionMode = selectionMode,
                            selected = selectedIds.contains(q.id),
                            onSnippetClick = { answer ->
                                val target = AppNav.NotebookMatch(q.id, keyword, answer)
                                vm.openNotebookQuestion(q.id) { AppNav.openNotebookMatch(nav, target) }
                            },
                            onClick = {
                                if (selectionMode) {
                                    requestedIds = if (selectedIds.contains(q.id)) selectedIds - q.id else selectedIds + q.id
                                } else {
                                    vm.openNotebookQuestion(q.id) { AppNav.openSolve(nav, AppNav.Origin.NOTEBOOK) }
                                }
                            },
                            onLongClick = {
                                if (!selectionMode) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectionMode = true
                                    requestedIds = selectedIds + q.id
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    // 批量分类对话框
    if (showBatchCategory) {
        CategoryDialog(
            title = s["notebook.batchCategory"],
            categories = categories,
            initialSelectedId = null,
            initialNewName = null,
            onConfirm = { name, cid ->
                vm.batchSetCategory(selectedIds.toList(), name, cid)
                showBatchCategory = false
                exitSelection()
            },
            onDismiss = { showBatchCategory = false }
        )
    }

    // 批量删除确认框
    if (showBatchDelete) {
        AlertDialog(
            onDismissRequest = { showBatchDelete = false },
            title = { Text(s["notebook.purge.title"]) },
            text = { Text(s.format("notebook.purge.text", "n" to "${selectedIds.size}")) },
            confirmButton = {
                TextButton(onClick = {
                    vm.batchDelete(selectedIds.toList())
                    showBatchDelete = false
                    exitSelection()
                }) { Text(s["common.delete"]) }
            },
            dismissButton = { TextButton(onClick = { showBatchDelete = false }) { Text(s["common.cancel"]) } }
        )
    }
}

/* 错题条目（双列瀑布流卡片）：图片按比例显示（错开），无图显示文字；支持多选勾选 + 显示知识点标签 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun NotebookItem(
    q: QuestionPreview,
    modifier: Modifier = Modifier,
    snippet: com.zsz.studyassistant.data.SearchSnippet?,
    tags: List<Tag>,
    selectionMode: Boolean,
    selected: Boolean,
    onSnippetClick: (Boolean) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val s = LocalStrings.current
    val selectionBorder by androidx.compose.animation.animateColorAsState(if (selected) Color(0xFF4CAF50) else Color.Transparent, tween(140))
    Card(
        modifier = modifier
            .animateContentSize(tween(140))
            .padding(horizontal = 4.dp)
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(2.dp, selectionBorder)
    ) {
        Box {
            Column(Modifier.padding(8.dp)) {
                QuestionCardPreview(q, s["notebook.imageDesc"])
                snippet?.let { hit ->
                    val hitAction = if (selectionMode) Modifier else Modifier.combinedClickable(
                        onClickLabel = s["search.hit.open"], onClick = { onSnippetClick(hit.answer) }, onLongClick = onLongClick
                    )
                    Column(Modifier.fillMaxWidth().then(hitAction)) {
                        Text(s[if (hit.answer) "search.hit.answer" else "search.hit.question"],
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 6.dp))
                        val highlightColor = MaterialTheme.colorScheme.tertiaryContainer
                        val highlightText = MaterialTheme.colorScheme.onTertiaryContainer
                        val annotated = remember(hit, highlightColor, highlightText) {
                            androidx.compose.ui.text.buildAnnotatedString {
                                append(hit.text)
                                hit.highlights.forEach { range -> addStyle(
                                    androidx.compose.ui.text.SpanStyle(background = highlightColor, color = highlightText,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                                    range.first, range.last + 1)
                                }
                            }
                        }
                        Text(annotated, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(
                    TIME_FMT.format(Date(q.createdAt)),
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.labelSmall
                )
                if (tags.isNotEmpty()) {
                    FlowRow(
                        Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        tags.take(3).forEach { t ->
                            Text(
                                t.name,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                    .widthIn(max = 110.dp)
                            )
                        }
                    }
                }
            }
            // 多选：右上角勾选框
            if (selectionMode) {
                SelectionMark(selected, Modifier.align(Alignment.TopEnd).padding(6.dp), Color(0xFF4CAF50), idleFill = Color(0x88000000))
            }
        }
    }
}

/**
 * 科目管理：纵向列表，每行可勾选、可 ✏️ 重命名；底部可批量归档或删除。
 * 删除前二次确认，并询问是否连同科目下的错题一起删（不勾选则题目改为「未分类」）。
 */
@Composable
private fun CategoryManagePage(
    vm: MainViewModel,
    categories: List<Category>,
    categoryOrder: List<Long>,
    baseCategoryOrder: List<Long>,
    archived: Set<Long>,
    counts: Map<Long, Int>,
    modifier: Modifier = Modifier
) {
    val s = LocalStrings.current
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var renaming by remember { mutableStateOf<Category?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showDelete by remember { mutableStateOf(false) }
    var deleteQuestions by remember { mutableStateOf(false) }
    val categoryById = remember(categories) { categories.associateBy { it.id } }
    val liveSelection = selected.intersect(categoryById.keys)
    val listState = rememberLazyListState()
    LaunchedEffect(vm.customCategoryOrderEnabled) {
        // A mode change may move the old first-row key down; show the new order from its beginning.
        listState.scrollToItem(0)
    }
    val currentOrder by rememberUpdatedState(categoryOrder)
    val currentArchive by rememberUpdatedState(archived)
    val currentBaseOrder by rememberUpdatedState(baseCategoryOrder)
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var dragOrder by remember { mutableStateOf<List<Long>?>(null) }
    var dragStartY by remember { mutableFloatStateOf(0f) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    val edge = with(LocalDensity.current) { 48.dp.toPx() }
    val maxScroll = with(LocalDensity.current) { 12.dp.toPx() }
    val keys = if (vm.customCategoryOrderEnabled) dragOrder ?: categoryOrder
        else categoryOrder.filterNot { it == UNCATEGORIZED_ORDER_ID }
    fun sameArchiveGroup(a: Long, b: Long) = (a in currentArchive) == (b in currentArchive)
    fun saveOrder(order: List<Long>) {
        // Sort within each group while keeping their original interleaving for unarchive.
        val activeOrder = order.filterNot { it in currentArchive }.iterator()
        val archivedOrder = order.filter { it in currentArchive }.iterator()
        vm.updateCustomCategoryOrder(currentBaseOrder.map { id ->
            val group = if (id in currentArchive) archivedOrder else activeOrder
            if (group.hasNext()) group.next() else id
        })
    }
    fun endDrag(save: Boolean) {
        if (save && vm.customCategoryOrderEnabled) dragOrder?.let(::saveOrder)
        draggingId = null
        dragOrder = null
        dragDistance = 0f
    }
    LaunchedEffect(draggingId, vm.customCategoryOrderEnabled, archived) {
        val moving = draggingId ?: return@LaunchedEffect
        if (!vm.customCategoryOrderEnabled) { endDrag(false); return@LaunchedEffect }
        while (draggingId == moving) {
            withFrameNanos { }
            val layout = listState.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.key == moving } ?: continue
            val center = dragStartY + dragDistance + item.size / 2f
            val target = layout.visibleItemsInfo.filter { sameArchiveGroup(moving, it.key as Long) }
                .minByOrNull { kotlin.math.abs(center - (it.offset + it.size / 2f)) }
                ?.key as? Long
            if (target != null && target != moving) {
                val firstVisible = listState.firstVisibleItemIndex
                val firstOffset = listState.firstVisibleItemScrollOffset
                dragOrder = moveCategoryOrder(dragOrder ?: currentOrder, moving, target)
                // Keep screen coordinates fixed instead of following the dragged first-row key.
                listState.requestScrollToItem(firstVisible, firstOffset)
            }
            val scroll = when {
                center > layout.viewportEndOffset - edge -> (center - layout.viewportEndOffset + edge).coerceAtMost(maxScroll)
                center < layout.viewportStartOffset + edge -> (center - layout.viewportStartOffset - edge).coerceAtLeast(-maxScroll)
                else -> 0f
            }
            if (scroll != 0f) listState.scrollBy(scroll)
        }
    }

    Column(modifier.padding(12.dp)) {
        Text(
            s[if (vm.customCategoryOrderEnabled) "catManage.dragHint" else "catManage.hint"],
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.height(8.dp))

        if (keys.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(s["catManage.empty"], color = MaterialTheme.colorScheme.outline)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
                items(keys, key = { it }) { id ->
                    val c = categoryById[id]
                    val name = c?.name ?: s["notebook.filter.uncategorized"]
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .zIndex(if (draggingId == id) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (draggingId == id) dragStartY + dragDistance -
                                    (listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset ?: dragStartY.toInt()) else 0f
                            }
                            .background(if (draggingId == id) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                            .clickable {
                                if (c != null) selected = if (selected.contains(id)) selected - id else selected + id
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (c != null) Checkbox(
                            checked = selected.contains(id),
                            onCheckedChange = {
                                selected = if (selected.contains(id)) selected - id else selected + id
                            }
                        ) else Spacer(Modifier.size(48.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.bodyLarge)
                            val count = s.format("catManage.count", "n" to "${counts[id] ?: 0}")
                            Text(if (id in archived) "$count · ${s["catManage.archived"]}" else count,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (c != null) TextButton(onClick = { renaming = c; renameText = c.name }) { Text("✏️") }
                        if (vm.customCategoryOrderEnabled) Box(
                            Modifier.size(48.dp).semantics {
                                contentDescription = s.format("catManage.drag", "name" to name)
                                customActions = listOf(-1 to "catManage.moveUp", 1 to "catManage.moveDown").map { (delta, key) ->
                                    CustomAccessibilityAction(s[key]) {
                                        val index = currentOrder.indexOf(id)
                                        val destination = index + delta
                                        if (index >= 0 && destination in currentOrder.indices &&
                                            sameArchiveGroup(id, currentOrder[destination])) {
                                            saveOrder(moveCategoryOrder(currentOrder, id, currentOrder[destination]))
                                            true
                                        } else false
                                    }
                                }
                            }.pointerInput(id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.let { item ->
                                            dragStartY = item.offset.toFloat()
                                            dragDistance = 0f
                                            dragOrder = currentOrder.toList()
                                            draggingId = id
                                        }
                                    },
                                    onDragEnd = { endDrag(true) },
                                    onDragCancel = { endDrag(false) }
                                ) { change, amount -> change.consume(); dragDistance += amount.y }
                            }, contentAlignment = Alignment.Center
                        ) { Text("≡", fontSize = 24.sp) }
                    }
                    Spacer(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedButton(
                    onClick = { vm.setCategoriesArchived(liveSelection, archive = true) },
                    enabled = liveSelection.any { it !in archived },
                    modifier = Modifier.weight(1f)
                ) { Text(s["catManage.archive"]) }
                androidx.compose.material3.OutlinedButton(
                    onClick = { vm.setCategoriesArchived(liveSelection, archive = false) },
                    enabled = liveSelection.any { it in archived },
                    modifier = Modifier.weight(1f)
                ) { Text(s["catManage.unarchive"]) }
            }
            Button(
                onClick = { showDelete = true },
                enabled = liveSelection.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) {
                Text(s.format("catManage.delete", "n" to "${liveSelection.size}"))
            }
        }
    }

    // 重命名
    renaming?.let { c ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(s["catManage.renameTitle"]) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text(s["catManage.renameHint"]) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.renameCategory(c.id, renameText)
                    renaming = null
                }) { Text(s["common.save"]) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(s["common.cancel"]) } }
        )
    }

    // 删除二次确认 + 是否连题一起删
    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(s["catManage.deleteTitle"]) },
            text = {
                Column {
                    Text(s.format("catManage.deleteText", "n" to "${liveSelection.size}"))
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth().clickable { deleteQuestions = !deleteQuestions },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = deleteQuestions, onCheckedChange = { deleteQuestions = it })
                        Text(
                            s["catManage.deleteQuestions"],
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteCategories(liveSelection.toList(), deleteQuestions)
                        selected = emptySet()
                        deleteQuestions = false
                        showDelete = false
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text(s["common.ok"]) }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false; deleteQuestions = false }) { Text(s["common.cancel"]) }
            }
        )
    }
}
