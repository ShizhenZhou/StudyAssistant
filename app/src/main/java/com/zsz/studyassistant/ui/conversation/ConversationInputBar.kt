package com.zsz.studyassistant.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 会话底部输入栏（解题页与同类题页共用）：
 *  已选附图缩略图（可点 ✕ 删除） + 公式快捷输入条 + 图库按钮 + 输入框 + 发送
 * 参数全部由调用方提供，页面只负责保管状态与发送逻辑。
 */
@Composable
internal fun ConversationInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    images: List<ByteArray>,
    onRemoveImage: (ByteArray) -> Unit,
    onPickImages: () -> Unit,
    canPickImages: Boolean,
    onSend: () -> Unit,
    sendBlocked: Boolean,
    hint: String,
    sendLabel: String,
    imageDesc: String,
    modifier: Modifier = Modifier,
    quotedText: String? = null,
    onRemoveQuote: () -> Unit = {},
    quoteFocusSignal: Int = 0,
    draft: SolveInputDraft? = null,
    editorEnabled: Boolean = true,
    canChangeImages: Boolean = true,
    hasDocuments: Boolean = false,
    attachments: @Composable () -> Unit = {},
    tools: (@Composable () -> Unit)? = null,
    generationStatus: String? = null,
    header: @Composable () -> Unit = {}
) {
    var previewGallery by remember { mutableStateOf<ImageGallery?>(null) }
    previewGallery?.let { ImageGalleryDialog(it) { previewGallery = null } }
    LaunchedEffect(images) { previewGallery = null }
    val addImageLabel = appLabelIcon(LocalStrings.current["ask.addImage"]).second
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().background(scheme.surfaceContainerLow)) {
        HorizontalDivider(color = scheme.outlineVariant)
        generationStatus?.let { ConversationGenerationStatus(it, compact = tools != null) }
        header()
        quotedText?.let { quote ->
            QuotedTextPreview(quote, onRemoveQuote)
            val strings = LocalStrings.current
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (prompt in listOf(strings["solve.quoteExplainStep"], strings["solve.quoteWhyFormula"])) {
                    AssistChip(
                        onClick = {
                            val separator = if (value.isEmpty() || value.last().isWhitespace()) "" else "\n"
                            onValueChange(value + separator + prompt)
                        },
                        enabled = editorEnabled,
                        label = { Text(prompt) }
                    )
                }
            }
        }
        // 已选 1~3 张附图缩略图（可删除）
        if (images.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                images.forEachIndexed { index, img ->
                    key(img) {
                        val bmp by produceState<android.graphics.Bitmap?>(null, img) {
                            this.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                decodeBoundedBitmap(img, 256)
                            }
                        }
                        Box(Modifier.size(60.dp)) {
                            bmp?.let { preview ->
                                Image(
                                    bitmap = preview.asImageBitmap(),
                                    contentDescription = imageDesc,
                                    modifier = Modifier.size(60.dp).clickable {
                                        previewGallery = ImageGallery(images.map { GalleryImage(bytes = it) }, index)
                                    },
                                    contentScale = ContentScale.Crop
                                )
                            }
                            if (canChangeImages) Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .size(22.dp)
                                    .clickable { onRemoveImage(img) }
                                    .background(Color(0xCC000000), CircleShape),
                                contentAlignment = Alignment.Center
                            ) { Text("✕", color = Color.White, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
        attachments()
        if (tools != null) tools() else FormulaBar(onInsert = { onValueChange(value + it) })
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp,
                top = if (tools != null) 4.dp else 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 图库选图（最多 3 张，附在消息里）
            val galleryEnabled = canPickImages && canChangeImages && images.size < 3
            Surface(
                onClick = onPickImages,
                enabled = galleryEnabled,
                shape = CircleShape,
                color = if (galleryEnabled) scheme.secondaryContainer else scheme.onSurface.copy(alpha = 0.12f),
                contentColor = if (galleryEnabled) scheme.onSecondaryContainer else scheme.onSurface.copy(alpha = 0.38f),
                modifier = Modifier.size(44.dp).semantics { contentDescription = addImageLabel }
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AppSymbol(AppIcon.Gallery, size = 23.dp, monochrome = !galleryEnabled)
                }
            }
            Spacer(Modifier.width(8.dp))
            val shape = RoundedCornerShape(22.dp)
            val placeholder: @Composable () -> Unit = { Text(hint, fontSize = 14.sp, maxLines = 1, softWrap = false) }
            val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp)
            // A different draft needs a fresh text layout before Compose can position its cursor.
            key(draft) {
                val field = Modifier.weight(1f).heightIn(min = 44.dp).then(editorFocus(draft, quoteFocusSignal))
                if (draft != null) {
                    OutlinedTextField(value = draft.editorValue, onValueChange = draft::updateEditor, enabled = editorEnabled,
                        modifier = field, placeholder = placeholder, textStyle = style.copy(textAlign = draft.format.alignment.textAlign),
                        visualTransformation = remember(draft.format) { inputVisualTransformation(draft.format) }, maxLines = 3, shape = shape)
                } else {
                    OutlinedTextField(value = value, onValueChange = onValueChange, modifier = field,
                        placeholder = placeholder, textStyle = style, maxLines = 3, shape = shape)
                }
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onSend,
                enabled = (value.isNotBlank() || images.isNotEmpty() || hasDocuments) && !sendBlocked,
                shape = RoundedCornerShape(22.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
            ) { Text(sendLabel, fontSize = BTN_LABEL) }
        }
    }
}

@Composable
internal fun ConversationGenerationStatus(text: String, compact: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp,
        top = 6.dp, bottom = if (compact) 1.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(6.dp).background(scheme.primary, CircleShape))
        Text(text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
}

@Composable
internal fun editorFocus(draft: SolveInputDraft?, quoteSignal: Int = 0): Modifier {
    val requester = remember(draft) { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    var handled by remember(draft) { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.DisposableEffect(draft) {
        onDispose { draft?.fieldFocused = false }
    }
    LaunchedEffect(windowFocused, draft, draft?.restoreIme, quoteSignal) {
        if (windowFocused && (draft?.restoreIme == true || quoteSignal > handled)) {
            requester.requestFocus()
            keyboard?.show()
            draft?.restoreIme = false
            handled = quoteSignal
        }
    }
    return Modifier.focusRequester(requester).onFocusChanged { draft?.fieldFocused = it.isFocused }
}

@Composable
private fun QuotedTextPreview(text: String, onRemove: () -> Unit) {
    val s = LocalStrings.current
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val colors = remember(scheme, dark) { conversationColors(scheme, dark) }
    val preview = remember(text) { text.replace(Regex("\\s+"), " ").trim() }
    var expanded by remember(text) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(8.dp),
        color = colors.quote,
        contentColor = colors.secondaryText
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.width(3.dp).height(22.dp).background(colors.quoteAccent, RoundedCornerShape(2.dp)))
            Text(preview, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable { expanded = true }.padding(vertical = 12.dp))
            IconButton(onClick = onRemove, modifier = Modifier.semantics { contentDescription = s["solve.quoteRemove"] }) {
                Text("×", color = colors.action, fontSize = 22.sp)
            }
        }
    }
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(s["solve.quoteTitle"]) },
        text = {
            ConversationWebView(
                messages = remember(text) { listOf(ChatMsg(role = "assistant", content = text)) },
                modifier = Modifier.fillMaxWidth().height(320.dp),
                dark = dark,
                fontScale = LocalDensity.current.fontScale
            )
        },
        confirmButton = { TextButton(onClick = { expanded = false }) { Text(s["common.ok"]) } }
    )
}
