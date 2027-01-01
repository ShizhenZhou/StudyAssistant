package com.zsz.studyassistant.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.zsz.studyassistant.MainViewModel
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

/** 复习：今天 / 本周（截止周日）两个选项卡，按 科目→知识点 分组，两列瀑布流 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(nav: NavHostController, vm: MainViewModel, entry: androidx.navigation.NavBackStackEntry) {
    val s = LocalStrings.current
    val dailyPlan by vm.dailyReviewPlan.collectAsStateWithLifecycle()
    val archived by vm.archivedCategoryIds.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) } // 0=今天 1=本周
    var selectedCategory by rememberSaveable { mutableStateOf<Long?>(null) }
    val filterCat = selectedCategory?.takeUnless { it in archived }
    var onlyWeak by rememberSaveable { mutableStateOf(false) }
    var catMenu by remember { mutableStateOf(false) }
    val dueRows = androidx.compose.runtime.key(tab, onlyWeak) {
        remember(vm, tab, onlyWeak) { vm.dueQuestions(tab == 1, onlyWeak) }
            .collectAsStateWithLifecycle(initialValue = null).value
    }
    val dueAll = dueRows.orEmpty()
    val questions = remember(dueAll, filterCat) {
        if (filterCat == null) dueAll else dueAll.filter { it.categoryId == filterCat }
    }
    val filterActive = filterCat != null || onlyWeak

    // 换 tab / 改筛选后回到顶部：否则瀑布流会按"第一个可见项的 key"锚定滚动位置，
    // 列表重排后视图跟着那道题跑到中间或底部（错题本排序踩过同一个坑）
    val gridState = rememberLazyStaggeredGridState()
    val filterKey = "$tab|$filterCat|$onlyWeak"
    var appliedFilter by rememberSaveable { mutableStateOf(filterKey) }
    LaunchedEffect(filterKey) {
        if (appliedFilter != filterKey) {
            gridState.scrollToItem(0)
            appliedFilter = filterKey
        }
    }

    val categories by vm.categories.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val questionTags by vm.questionTags.collectAsStateWithLifecycle()
    val catById = remember(categories) { categories.associateBy { it.id } }
    val tagById = remember(tags) { tags.associateBy { it.id } }
    val qTagIds = remember(questionTags) { questionTags.groupBy { it.questionId }.mapValues { e -> e.value.map { it.tagId } } }

    // 按 科目 → 知识点 分组；组内保持 nextReviewAt 升序（dueQuestions 已排序）
    val groups = remember(questions, catById, tagById, qTagIds, s) {
        val m = LinkedHashMap<String, MutableList<QuestionPreview>>()
        for (q in questions.distinctBy { it.id }) {   // 去重兜底：同 id 只出现一次
            val cn = q.categoryId?.let { catById[it]?.name } ?: s["notebook.filter.uncategorized"]
            val tn = (qTagIds[q.id] ?: emptyList()).mapNotNull { tagById[it]?.name }
            val key = if (tn.isEmpty()) cn else "$cn · ${tn.joinToString("/")}"
            m.getOrPut(key) { mutableListOf() }.add(q)
        }
        m.map { it.key to it.value.toList() }
    }

    // 保留各组在当前筛选下的切题顺序。
    val flat = remember(groups) { groups.flatMap { it.second } }
    LaunchedEffect(entry, dueRows) {
        if (dueRows == null || nav.currentBackStackEntry !== entry) return@LaunchedEffect
        if (entry.savedStateHandle.remove<Boolean>(AppNav.START_DUE_REVIEW) != true) return@LaunchedEffect
        val first = flat.firstOrNull() ?: return@LaunchedEffect
        vm.startReviewSession(flat, 0)
        vm.loadForReview(first) {
            if (nav.currentBackStackEntry === entry) AppNav.openSolve(nav, AppNav.Origin.REVIEW)
        }
    }

    Scaffold(
        topBar = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val filtersMaxWidth = (maxWidth - 144.dp).coerceAtLeast(0.dp)
                TopAppBar(
                    expandedHeight = 56.dp,
                    title = { Text(s["review.title"], fontSize = SUBPAGE_TITLE, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        // 返回箭头：全应用统一样式（见 SubPageBackArrow）
                        SubPageBackArrow(onClick = { nav.popBackStack() })
                    },
                    actions = {
                        if (dueAll.isNotEmpty() || filterActive) {
                            Row(
                                Modifier.widthIn(max = filtersMaxWidth).padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(Modifier.weight(1f, fill = false)) {
                                    ReviewFilterButton(selected = filterCat != null, onClick = { catMenu = true }) {
                                        Text(
                                            filterCat?.let { catById[it]?.name } ?: s["review.filter.allSubjects"],
                                            fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(androidx.compose.ui.res.painterResource(com.zsz.studyassistant.R.drawable.ic_arrow_drop_down), contentDescription = s["review.filter.chooseSubject"], modifier = Modifier.size(16.dp))
                                    }
                                    DropdownMenu(expanded = catMenu, onDismissRequest = { catMenu = false }) {
                                        DropdownMenuItem(
                                            text = { Text(s["review.filter.allSubjects"]) },
                                            onClick = { selectedCategory = null; catMenu = false },
                                            modifier = Modifier.semantics { this.selected = filterCat == null },
                                            trailingIcon = { if (filterCat == null) Text("✓") }
                                        )
                                        categories.filterNot { it.id in archived }.forEach { c ->
                                            DropdownMenuItem(
                                                text = { Text(c.name) },
                                                onClick = { selectedCategory = c.id; catMenu = false },
                                                modifier = Modifier.semantics { this.selected = filterCat == c.id },
                                                trailingIcon = { if (filterCat == c.id) Text("✓") }
                                            )
                                        }
                                    }
                                }
                                ReviewFilterButton(selected = onlyWeak, onClick = { onlyWeak = !onlyWeak }) {
                                    Text(s["review.filter.onlyWeak"], fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                )
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(s["review.tab.today"]) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(s["review.tab.week"]) })
            }
            dailyPlan?.let { plan ->
                Text(
                    s.format("review.dailyProgress", "i" to "${plan.completed}", "n" to "${plan.planned.size}"),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge
                )
            }
            if (dueRows == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            } else if (questions.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        when {
                            // 有题但被筛选滤空 → 明确说是筛选导致的（否则用户以为题库空了）
                            filterActive -> s["review.empty.filtered"]
                            tab == 0 -> s["review.empty.today"]
                            else -> s["review.empty.week"]
                        }
                    )
                }
            } else {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Fixed(1),   // 单列：整行宽度，图更大
                    state = gridState,
                    modifier = Modifier.readablePage(720.dp),
                    contentPadding = PaddingValues(12.dp),
                    verticalItemSpacing = 8.dp
                ) {
                    for (g in groups) {
                        item(key = "group:${g.first}", span = StaggeredGridItemSpan.FullLine) {
                            Text(
                                g.first,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                        }
                        items(g.second, key = { it.id }) { q ->
                            ReviewCard(q, modifier = Modifier.animateItem(fadeInSpec = null, placementSpec = tween(180), fadeOutSpec = tween(140)), onClick = {
                                vm.startReviewSession(flat, flat.indexOf(q))
                                vm.loadForReview(q) { AppNav.openSolve(nav, AppNav.Origin.REVIEW) }
                            })
                        }
                    }
                }
            }
        }
    }
}

/** Compact padding leaves room for the title and subject name on narrow top bars. */
@Composable
private fun ReviewFilterButton(
    selected: Boolean,
    onClick: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    AppOutlinedButton(
        onClick = onClick,
        modifier = Modifier.height(32.dp),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        ),
        content = content
    )
}

/** 复习卡片展示题干预览和原图。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReviewCard(q: QuestionPreview, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val s = LocalStrings.current
    Card(
        modifier = modifier
            .animateContentSize(tween(140))
            .padding(horizontal = 4.dp)
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = null),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(8.dp)) {
            QuestionCardPreview(q, s["review.imageDesc"], review = true)
            Text(
                TIME_FMT.format(Date(q.createdAt)),
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}
