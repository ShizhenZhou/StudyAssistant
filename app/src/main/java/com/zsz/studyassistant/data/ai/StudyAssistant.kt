package com.zsz.studyassistant.data

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ResponseBody

/**
 * 核心业务逻辑：DeepSeek 视觉/文本模型 + 对话流 + 图片预处理
 * API Key 由 KeyManager（Keystore 解密）运行时提供
 */
object StudyAssistant {

    // V4.1-Flash：原生多模态，文字/图片通用。
    // 使用官方稳定别名；V4 Pro 仍独立提供服务，本应用不使用它。
    const val MODEL_VISION = "deepseek-flash"
    const val MODEL_TEXT = "deepseek-flash"   // 官方仅 flash / v4-pro；flash 默认开启思考模式并支持图像

    fun requireKey() {
        if (KeyManager.getApiKey().isBlank()) {
            throw IllegalStateException("尚未配置 DeepSeek API Key\n请到首页 ⚙️ 设置 里填写")
        }
    }

    data class SolveResult(val question: String, val answer: String, val category: String? = null, val tags: List<String> = emptyList())

    /**
     * 搜题指令（单图 / 多图 / 图文提问带图共用）。
     *
     * ★ 2026-10-13 改写（用户要求「看看有没有冗余或自相矛盾」）：
     *   · 去掉自相矛盾：原来写「**每行开头都必须带对应序号**」又说「④ 解答：<…可以多行>」→
     *     模型给解答的每一行都加 ④（项目里 `stripLeakedSectionMarks` 就是在给这句擦屁股）。现在明确
     *     仅禁止模板圈码泄漏；题目本身的小题编号必须保留。
     *   · 空列表时不再出现悬空句（原来固定拼「若题目属于其中某一个…」，列表为空时这句没有指代对象）。
     *   · 借用了 `classifyQuestion` 里那句治「重复分类」的措辞（沾边就必须选、宁可粗一点）。
     *   · 去掉文案里的 `**`：那等于在教模型输出 markdown 加粗（也顺带减少误加粗）。
     */
    /**
     * 「已知分类 / 已知知识点」两行（空列表时给**不悬空**的说法）。
     * solvePrompt 与文字解题共用，避免两份拷贝再漂移。
     */
    private fun solveKnownHint(categories: List<String>, tags: List<String>): String {
        val catLine = categoryChoiceLine(categories)
        val tagLine = if (tags.isEmpty())
            "已知知识点：暂无。请给出新知识点，最多 5 个、用「、」分隔。"
        else
            "已知知识点：${tags.joinToString("、")}。能对应上的优先原样沿用；都不符合才给新的，最多 5 个、用「、」分隔。"
        return catLine + "\n" + tagLine
    }

    private fun categoryChoiceLine(categories: List<String>): String =
        if (categories.isEmpty())
            "已知分类：暂无。请给出一个 2~6 字的常见学科名作为「② 分类」。"
        else
            "已知分类：${categories.joinToString("、")}。" +
                "只要有一个与本题沾边（近义、上下位、范围更大或更小都算）就必须原样选它，宁可粗一点也不要新建；" +
                "全都不沾边，才写一个新的简短科目名。"

    /** A resumed draft can already contain the generated choices as plain text or a vision text part. */
    internal fun refreshCategoryChoices(messages: List<DeepSeekMessage>, categories: List<String>): List<DeepSeekMessage> {
        val index = messages.indexOfFirst { it.role == "user" }
        val message = messages.getOrNull(index) ?: return messages
        val boundary = answerLayoutInstruction()
        fun update(value: JsonElement): JsonElement {
            val text = (value as? JsonPrimitive)?.contentOrNull ?: return value
            val start = text.lastIndexOf(boundary + "已知分类：").takeIf { it >= 0 }?.plus(boundary.length)
                ?: return value
            val end = text.indexOf("\n已知知识点：", start)
            if (end < 0) return value
            return JsonPrimitive(text.replaceRange(start, end, categoryChoiceLine(categories)))
        }
        val parts = message.content as? kotlinx.serialization.json.JsonArray
        val content = if (parts == null) update(message.content) else {
            val first = parts.firstOrNull() as? JsonObject ?: return messages
            val original = first["text"] ?: return messages
            val changed = update(original)
            if (changed == original) return messages
            kotlinx.serialization.json.JsonArray(listOf(JsonObject(first + ("text" to changed))) + parts.drop(1))
        }
        if (content == message.content) return messages
        return messages.toMutableList().apply { this[index] = message.copy(content = content) }
    }

    /** 解题/批改共用；模板节号不应影响原题编号，也不限制正常的推导步骤编号。 */
    private fun answerLayoutInstruction(): String =
        "保留题目原有的所有小题编号（如（1）（2）、(a)(b)、①②），题干转写、结论和详细过程均按原编号逐一对应，不合并或漏答。" +
            "模板的①②③④只标记题目、分类、知识点、解答这几个字段，不得重复加在正文每一行；详细推导可以使用步骤编号。\n" +
            "完整解答先写「结论」段，按原小题编号简要列出结果；随后空一行，单独输出一行 Markdown 分隔线 ---，" +
            "再空一行，写「详细过程」段，按原小题编号逐题推导。批改时结论说明正误和错误位置，详细过程给出正确解法与讲解。" +
            "分隔线不要放进公式或代码块；标题使用回答语言。简短追问、概念解释或只问某一步时直接回答，不强制重复完整结构。\n"

    fun solvePrompt(categories: List<String>, tags: List<String>): String {
        return "请识别图片中的题目并给出详细的分步解答。所有公式用 LaTeX（行内 $...$、独立成行 $$...$$），" +
            "上下标、分式、积分、矩阵、希腊字母要写对。\n" +
            "按下面模板输出，每项只写一次、各占一行；只有「④ 解答」可以多行，不要在解答中重复抄题干：\n" +
            "① 题目：<逐字照录题干，不改写、不省略>\n" +
            "② 分类：<所属科目>\n" +
            "③ 知识点：<知识点1、知识点2、知识点3>\n" +
            "④ 解答：<先给结论，再写详细步骤>\n" +
            answerLayoutInstruction() + solveKnownHint(categories, tags)
    }

    /** 视觉模型首条用户消息（文字 + 图片）；带已有分类名，让模型优先归入已有分类 */
    fun visionUserMessage(imageBytes: ByteArray, categories: List<String> = emptyList(), tags: List<String> = emptyList()): DeepSeekMessage {
        val base64 = RequestImageEncoding.encode(imageBytes)
        val content = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", solvePrompt(categories, tags))
            }
            addJsonObject {
                put("type", "image_url")
                putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$base64") }
            }
        }
        return DeepSeekMessage("user", content)
    }

    /** 搜题（多张图一起作为题目） */
    fun visionUserMessageMulti(images: List<ByteArray>, categories: List<String> = emptyList(), tags: List<String> = emptyList()): DeepSeekMessage =
        userMessageWithImages(solvePrompt(categories, tags), images)

    /**
     * 文字解题（图文提问的纯文字路径）：与搜题同样的输出格式（题目：/解答：/分类：/知识点：），
     * 这样错题本保存时也能自动预选科目与标签。
     */
    fun textSolveMessage(text: String, categories: List<String> = emptyList(), tags: List<String> = emptyList()): DeepSeekMessage {
        // ★ 2026-10-13：与 solvePrompt 统一口径（去 `**`、消掉"每行都必须带序号"与"解答可多行"的矛盾、
        //   空列表不再出现悬空句）。这里保留「① 题目：$text」是因为解析链路要靠它取题干。
        return DeepSeekMessage(
            "user",
            JsonPrimitive(
                "请解答下面这道题目并给出详细的分步解答。所有公式用 LaTeX（行内 $...$、独立成行 $$...$$）。\n" +
                    "按下面模板输出，每项只写一次、各占一行；只有「④ 解答」可以多行：\n" +
                    "① 题目：$text\n" +
                    "② 分类：<所属科目>\n" +
                    "③ 知识点：<知识点1、知识点2、知识点3>\n" +
                    "④ 解答：<先给结论，再写详细步骤>\n" +
                    answerLayoutInstruction() + solveKnownHint(categories, tags)
            )
        )
    }

    fun textUserMessage(text: String): DeepSeekMessage =
        DeepSeekMessage("user", JsonPrimitive(text))

    /**
     * 【分类兜底 C】只问一次「科目 + 知识点」。
     * 关键：把**已有分类/标签反向喂给 AI**，并要求它**从列表里选一个原样输出**（封闭集选择，
     * 命中率远高于让它自由命名）；只有确实都不合适才输出 `新：<简短科目名>`。
     * 返回 (分类, 知识点列表)；失败返回 (null, emptyList())。
     */
    suspend fun classifyQuestion(
        question: String,
        categories: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        images: List<ByteArray> = emptyList(),
        needCategory: Boolean = true,
        needTags: Boolean = true,
        timeoutMs: Long = 8000,
        onUsage: (DeepSeekUsage?) -> Unit = {},
    ): Pair<String?, List<String>> {
        if (question.isBlank() && images.isEmpty()) return null to emptyList()
        return runCatching {
            requireKey()
            val prompt = buildString {
                append("你是学科分类助手。判断下面这道理工科题目属于哪个科目、涉及哪些知识点。\n")
                append("题目：").append(question.take(600)).append("\n")
                append("已知分类（必须优先从中选一个并原样输出）：")
                append(if (categories.isEmpty()) "（暂无）" else categories.joinToString("、"))
                append("。只要有一个已知分类与本题沾边（近义、上下位、范围更大或更小都算）就必须选它，宁可粗一点也不要新建；只有全都不沾边，才输出 新：<简短科目名>\n")
                append("已知知识点标签（能对应上的优先使用，不要新造）：")
                append(if (tags.isEmpty()) "（暂无）" else tags.joinToString("、")).append("\n")
                append("只输出 JSON，不要任何解释：{\"分类\":\"...\",\"知识点\":[\"...\",\"...\"]}（知识点最多 5 个）")
            }
            // ★ 有图就把图一起发给**视觉模型**（文字+图片一并考虑，避免只看文字漏判科目）
            val msg = if (images.isNotEmpty()) {
                userMessageWithImages(
                    prompt + "\n（请结合我附上的图片一起判断）",
                    images.take(3)
                )
            } else {
                DeepSeekMessage("user", JsonPrimitive(prompt))
            }
            val resp = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                ApiClient.deepSeek.chat(
                    DeepSeekRequest(
                        model = if (images.isNotEmpty()) MODEL_VISION else MODEL_TEXT,
                        messages = listOf(DeepSeekMessage("system", JsonPrimitive("")), msg).drop(1),
                        maxTokens = 2048,
                        thinking = ThinkingOption("disabled"),   // 分类是简单判定，别花思考 token
                        temperature = 0.0
                    )
                )
            } ?: return@runCatching null to emptyList()
            onUsage(resp.usage)
            val txt = resp.choices.firstOrNull()?.message?.content?.asText()
                ?: return@runCatching null to emptyList()
            parseClassificationReply(txt, needCategory, needTags)
        }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            null to emptyList()
        }
    }

    internal fun parseClassificationReply(text: String, needCategory: Boolean = true,
                                          needTags: Boolean = true): Pair<String?, List<String>> {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null to emptyList()
        val root = try {
            Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null to emptyList()
        fun JsonElement?.string(): String? =
            (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        val category = if (needCategory) {
            listOf("分类", "科目", "类别", "学科", "subject", "category").firstNotNullOfOrNull { key ->
                root[key].string()?.removePrefix("新：")?.removePrefix("新:")?.trim()?.takeIf { it.isNotEmpty() }
            }
        } else null
        val tags = if (needTags) {
            listOf("知识点", "考点", "标签", "tags", "knowledge").firstNotNullOfOrNull { key ->
                val value = root[key]
                val parts = (value as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it.string() }
                    ?: value.string()?.split('、', '，', ',')?.map(String::trim).orEmpty()
                parts.filter(String::isNotEmpty).distinct().take(5).takeIf { it.isNotEmpty() }
            }.orEmpty()
        } else emptyList()
        return category to tags
    }

    /** 追问等场景：文字 + 1~3 张图 → 视觉模型 user 消息（多图 image_url） */
    fun userMessageWithImages(text: String, images: List<ByteArray>): DeepSeekMessage =
        encodedImageMessage(text, images.asSequence().map { RequestImageEncoding.encode(it) })

    internal fun userMessageWithEncodedImages(text: String, images: List<String>): DeepSeekMessage =
        encodedImageMessage(text, images.asSequence())

    private fun encodedImageMessage(text: String, images: Sequence<String>): DeepSeekMessage {
        val content = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", text)
            }
            for (base64 in images) {
                addJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$base64") }
                }
            }
        }
        return DeepSeekMessage("user", content)
    }

    /**
     * 同类题出题用的"人设"系统消息。
     * @param customPrompt 用户自定义要求（设置 → AI 管理）；2026-10-13 起同类题链路也会带上它
     *   （此前同类题只发人设、既没有自定义要求也没有分类概念）。
     */
    fun systemMessage(lang: AiLang = AiLang.DEFAULT, customPrompt: String = ""): DeepSeekMessage = DeepSeekMessage(
        "system",
        JsonPrimitive(
            "你是一名理工科大学解题助手。请给出清晰、分步的解答过程，包含必要的公式推导，" +
                "数学公式请用 LaTeX 书写（$...$ 或 $$...$$）。" +
                "\n" + answerLayoutInstruction() + diagramInstruction() +
                "\n" + languageInstruction(lang) +
                if (customPrompt.isBlank()) "" else "\n\n用户自定义要求（请务必遵守）：\n$customPrompt"
        )
    )

    /**
     * 系统消息：回答语言（+ 可选的用户自定义要求）。
     *
     * ★ 2026-10-13 修复：用户的「自定义要求」（设置 → AI 管理）此前**定义了 customPromptMessage() 却从来没被调用**，
     *   等于用户填的要求根本没发给模型。现在把它并进这一条 system 消息里
     *   （合成一条而不是发两条 system：更保险，避免有的网关只认第一条 system）。
     *
     * @param lang 回答语言
     * @param customPrompt 用户自定义要求原文（空串 = 没设置）
     */
    fun languageSystemMessage(lang: AiLang, customPrompt: String = ""): DeepSeekMessage {
        val langLine = answerLayoutInstruction() + diagramInstruction() + languageInstruction(lang)
        val text = if (customPrompt.isBlank()) langLine
        else "$langLine\n\n用户自定义要求（请务必遵守，与上面的固定格式冲突时以本条为准）：\n$customPrompt"
        return DeepSeekMessage("system", JsonPrimitive(text))
    }

    /** Draw only when useful/requested; one ordinary response, no extra service or code execution. */
    private fun diagramInstruction(): String = """
        用户要求画图，或坐标/曲线/几何示意图确实有助于理解时，可在回答中输出完整的 ```svg 代码块，应用会直接显示静态图形。不要用绘图替代文字推导，不需要图时不输出。
        SVG 使用 xmlns="http://www.w3.org/2000/svg" 和 viewBox（推荐 0 0 640 400），白色画布、深色文字、清晰彩色线条；title 和图中文字跟随回答语言。坐标轴标明方向、刻度、单位和原点，曲线采样符合函数及取值范围；近似示意图须说明。
        仅使用 svg/g/defs/path/line/polyline/polygon/rect/circle/ellipse/text/tspan/title/desc/marker/linearGradient/radialGradient/stop；基础属性写在元素上，文字用纯文本或 Unicode。箭头可用 marker 或线段，渐变/箭头只可引用本图已有 id。不要使用 style/class、脚本、事件、外部资源、链接、image/use/foreignObject、动画、DOCTYPE、XML声明或注释；defs 内不再互相引用。
        图形限64KB、512个元素、20层嵌套，viewBox宽高不超过4096、宽高比0.1至10；路径/坐标数值绝对值不超过100000，线宽不超过32，字号1至160。保持简洁，完整闭合 svg 和代码块。公式推导放在图外，用LaTeX；需要列对比项时可用标准Markdown表格（表头下一行为 |---|---|）。

    """.trimIndent() + "\n"

    /** 最近一次接口调用返回的 token 用量（调用方负责持久化统计） */
    @Volatile
    var lastUsage: DeepSeekUsage? = null
        private set

    /** 通用调用：发送一组消息，返回助手回复文本 */
    // [已停用 2026-09-16] 非流式旧实现，保留备查（当前全部走流式 streamCall）
//     suspend fun chatOnce(model: String, messages: List<DeepSeekMessage>): String {
//         requireKey()
//         val resp = ApiClient.deepSeek.chat(
//             DeepSeekRequest(model = model, messages = messages, maxTokens = 4096)
//         )
//         lastUsage = resp.usage
//         return resp.choices.firstOrNull()?.message?.content?.asText()
//             ?: throw IllegalStateException("DeepSeek 返回为空")
//     }


    /**
     * 流式调用：逐块回调增量文本，返回拼接后的完整文本（供落库/展示）。
     *
     * 实现要点：
     * - 传输起始和首段有效 SSE 有界，已有生成进度后沿用流式读空闲超时。
     * - 读取 finish_reason；非正常结束保留部分内容并由用户决定续写。
     * - 最后一片带 `usage` 时保存在本次 [StreamOwner]，避免不同请求互相覆盖用量。
     *
     * @param onDelta 每收到一段增量调用一次（调用方负责节流，避免频繁重渲染）
     */
    suspend fun chatStream(
        model: String,
        messages: List<DeepSeekMessage>,
        onDelta: suspend (String) -> Unit,
        /** 思考模式增量回调（官方 reasoning_content；思考模式关闭时不会触发） */
        onReasoning: (suspend (String) -> Unit)? = null,
        /** 是否开启思考模式（设置 → AI 配置 → **解题模式**） */
        thinkingEnabled: Boolean = true,
        owner: StreamOwner = StreamOwner(),
        task: String = "initial",
        webEnabled: Boolean = false,
        onToolProgress: (suspend (String) -> Unit)? = null,
        documents: List<RemoteAiFile> = emptyList(),
        documentStore: DocumentStore? = null,
        requestTitle: Boolean = false
    ): String {
        requireKey()
        val accountKey = KeyManager.getApiKey()
        require(accountKey.isNotBlank())
        val budget = AiRequestPolicy.budget(task, thinkingEnabled, webEnabled)
        fun request(input: List<DeepSeekMessage>) = DeepSeekRequest(
            model = model, messages = if (webEnabled) input else input.map { it.copy(reasoningContent = null, serverToolCalls = null) }, maxTokens = budget.tokens,
            stream = true, streamOptions = StreamOptions(includeUsage = true),
            thinking = ThinkingOption(if (thinkingEnabled) "enabled" else "disabled"),
            reasoningEffort = budget.effort,
            tools = if (webEnabled) listOf(DeepSeekTool("deepseek_web_search"), DeepSeekTool("deepseek_read_url")) else null,
            title = if (requestTitle) ConversationTitleOption(true) else null
        )
        fun preflight(input: List<DeepSeekMessage>, pendingFiles: Int) {
            val attached = attachDocuments(input, documents, accountKey)
            if (attached.fileReferenceCount() + pendingFiles > 20) throw DocumentProblem("document.tooMany")
            ApiClient.checkStreamRequestSize(request(attached.map { it.withoutInlineImages() }))
        }
        owner.usedWeb = webEnabled
        var lastProgress: String? = null
        suspend fun progress(key: String) {
            if (key == lastProgress) return
            lastProgress = key
            onToolProgress?.invoke(key)
        }
        val localPrepared = if (messages.any { it.localDocuments.isNotEmpty() }) {
            ConversationDocumentUploads.prepare(messages, requireNotNull(documentStore), accountKey, ::progress, ::preflight)
        } else messages.also { if (it.any(DeepSeekMessage::hasInlineImages)) preflight(it, 0) }
        val original = attachDocuments(localPrepared, documents, accountKey)
        val prepared = AiImageUploads.cache.prepare(original, accountKey, documentStore?.imageReferences,
            onUpload = { progress("solve.uploadingImages") })
        val firstResponse = TimeSource.Monotonic.markNow()
        fun firstResponseRemaining(): Long = (55_000 - firstResponse.elapsedNow().inWholeMilliseconds)
            .takeIf { it > 0 } ?: throw SocketTimeoutException("Stream first response timeout")
        var retriedBeforeSending = false
        suspend fun openOnce(request: DeepSeekRequest, forceConnection: Boolean): Triple<retrofit2.Call<ResponseBody>, ResponseBody, AiStreamAttempt> {
            ApiClient.refreshStreamConnection(documentStore?.context, force = forceConnection)
            val sent = CompletableDeferred<Unit>()
            val attempt = AiStreamAttempt { sent.complete(Unit) }
            val call = ApiClient.deepSeekStream.chatStream(request, "Bearer $accountKey", attempt)
            var pendingBody: ResponseBody? = null
            return try {
                val body = withTimeoutOrNull(firstResponseRemaining()) {
                    awaitStreamHeaders(sent, onRequestSent = { progress("solve.waitingResponse") }) {
                        awaitStreamBody(call, owner).also { pendingBody = it }
                    }
                } ?: throw SocketTimeoutException("Stream first response timeout")
                attempt.logStage("response-headers")
                Triple(call, body, attempt)
            } catch (error: Throwable) {
                pendingBody?.close()
                owner.finish()
                attempt.logStage("open-ended")
                if (!retriedBeforeSending && attempt.failed && !attempt.headersStarted &&
                    error is IOException && error !is javax.net.ssl.SSLException && error.isConnectionFailure()) {
                    currentCoroutineContext().ensureActive()
                    retriedBeforeSending = true
                    return openOnce(request, forceConnection = true)
                }
                throw error
            }
        }
        suspend fun open(input: List<DeepSeekMessage>): Triple<retrofit2.Call<ResponseBody>, ResponseBody, AiStreamAttempt> {
            val payload = request(input)
            ApiClient.checkStreamRequestSize(payload)
            progress(if (input.any { it.hasInlineImages() }) "solve.uploadingImages" else "solve.sendingRequest")
            return openOnce(payload, forceConnection = false)
        }
        val (call, body, attempt) = try {
            open(prepared.messages)
        } catch (e: AiRequestException) {
            if (!e.fileReferenceRejected) throw e
            currentCoroutineContext().ensureActive()
            // Retry images inline first, retaining parsed documents and avoiding a paid re-upload.
            try {
                val references = prepared.references ?: throw e
                AiImageUploads.cache.invalidate(references)
                open(original)
            } catch (fallback: AiRequestException) {
                if (fallback.fileReferenceRejected && messages.any { it.localDocuments.isNotEmpty() }) {
                    ConversationDocumentUploads.invalidate(messages, accountKey, requireNotNull(documentStore))
                    throw DocumentProblem("document.expired")
                }
                throw fallback
            }
        }
        val sb = StringBuilder()
        var usage: DeepSeekUsage? = null
        val completion = StreamCompletion()
        val finalThinking = StringBuilder()
        var toolCalls: kotlinx.serialization.json.JsonArray? = null
        var annotations: kotlinx.serialization.json.JsonArray? = null
        var terminalMetadata = false
        var sawToolCall = false
        val webProgress = WebToolProgress()
        try {
            body.use { b ->
                val src = b.source()
                progress("solve.waitingResponse")
                readStreamChunks(src, completion, call::cancel,
                    firstProgressMillis = minOf(45_000, firstResponseRemaining()),
                    onFirstProgress = { attempt.logStage("first-progress") }) { chunk ->
                    chunk.usage?.let { usage = it }
                    val choice = chunk.choices.firstOrNull()
                    choice?.serverToolEvent?.let { event ->
                        if ((event["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "call_started") sawToolCall = true
                        if ((event["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "step_reasoning_done") finalThinking.setLength(0)
                        webProgress.update(event)?.let { progress(it) }
                    }
                    val d = choice?.delta
                    if (requestTitle) normalizedConversationTitle(d?.title)?.let { owner.conversationTitle = it }
                    d?.reasoningContent?.let(finalThinking::append)
                    d?.serverToolCalls?.let { toolCalls = it }
                    d?.annotations?.let { annotations = it }
                    if (choice?.finishReason == "length") terminalMetadata = d?.serverToolCalls != null || !sawToolCall
                    // ★ 推理模型的"思考流"：单独回调，且**不并入**正文（避免污染答案与解析）
                    d?.reasoningContent?.takeIf { it.isNotEmpty() }?.let { r -> onReasoning?.invoke(r) }
                    val delta = d?.content
                    if (!delta.isNullOrEmpty()) {
                        progress("solve.generating")
                        sb.append(delta)
                        onDelta(delta)
                    } else if (!d?.reasoningContent.isNullOrEmpty() && !webProgress.running) {
                        progress("solve.thinking")
                    }
                }
            }
        } finally {
            owner.usage = usage
            if (webEnabled) owner.responseContext = AiResponseContext(sb.toString(),
                finalThinking.toString(), toolCalls, annotations)
            owner.finish()
        }
        if (webEnabled && completion.canContinueLength && terminalMetadata && sb.isNotBlank())
            owner.resumableContext = owner.responseContext
        completion.requireComplete()
        return sb.toString().ifBlank { throw IllegalStateException("DeepSeek 返回为空") }
    }

    private suspend fun awaitStreamBody(call: retrofit2.Call<ResponseBody>, owner: StreamOwner): ResponseBody {
        owner.attach { call.cancel() }
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : retrofit2.Callback<ResponseBody> {
                override fun onResponse(call: retrofit2.Call<ResponseBody>, response: retrofit2.Response<ResponseBody>) {
                    val received = response.body()
                    if (response.isSuccessful && received != null) {
                        continuation.resume(received) { _, resource, _ -> resource.close() }
                    } else {
                        val error = aiRequestException(response)
                        if (continuation.isActive) continuation.resumeWith(Result.failure(error))
                    }
                }
                override fun onFailure(call: retrofit2.Call<ResponseBody>, error: Throwable) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(error))
                }
            })
            owner.recordSubmission()
        }
    }

    /**
     * 批改提示词（流式/非流式共用）。
     * ⚠️ 与拍题统一成**同一套「序号 + 标签」格式**，原因（2026-09-25 踩坑）：
     *   旧文案写「请批改：①判断作答是否正确；②若不正确…；③给出正确的解题过程…」——
     *   这里的 ①②③ 是**给模型的指令编号**，模型会把它当成**段落标签照抄进答案**，
     *   于是答案里出现「① …② …③ …」这种莫名其妙的序号（与拍题里"④ 泄漏"同一类问题）；
     *   而且批改没有「解答：」标记 → `parseVisionOutput` 取不到正文，只能整段返回，清洗也不一致。
     *   现在统一：① 分类 / ② 知识点 / ③ 解答（正文里再写「结论：」「讲解：」），
     *   指令本身不再编号，避免被照抄。
     */
    private fun gradePrompt(hasAnswer: Boolean, lang: AiLang, categories: List<String> = emptyList(), tags: List<String> = emptyList()): String {
        // 带手写作答（真批改）：不要求回显题干，直接 ① 分类 / ② 知识点 / ③ 解答
        val fmtWithAnswer =
            "① 分类：<所属科目>\n" +
            "② 知识点：<知识点1、知识点2、知识点3>\n" +
            "③ 解答：<结论、分隔线、详细过程，按下方排版要求输出>"
        // 只拍了题目（无作答）：与拍题一致，含 ① 题目
        val fmtNoAnswer =
            "① 题目：<忠实转写的题干>\n" +
            "② 分类：<所属科目>\n" +
            "③ 知识点：<知识点1、知识点2、知识点3>\n" +
            "④ 解答：<详细步骤与结论，可多行>"
        return (if (hasAnswer)
            "你是一名批改老师。图片中是{题目}和{学生的手写作答}。" +
                "请判断作答是否正确；若不正确，指出错在哪一步、为什么错；并给出正确的解题过程与针对性讲解。用 LaTeX 写公式。"
        else
            "请识别图片中的题目，并给出完整、分步的解答过程，用 LaTeX 写公式。") +
            // ★ 2026-10-13：原句「每行开头都必须带对应序号」与「解答可多行」自相矛盾（模型会给解答每一行都加序号，
            //   项目里的 stripLeakedSectionMarks 就是给这句擦屁股的），且去掉了文案里的 `**`。
            "\n按下面模板输出，每项只写一次、各占一行，开头带对应序号；只有「解答」可以多行：\n" +
            (if (hasAnswer) fmtWithAnswer else fmtNoAnswer) + "\n" +
            "先单独输出一行 <review_verdict>correct|partial|incorrect|unknown</review_verdict>，只选一个英文值；这是机器评分建议，不随回答语言翻译。\n" +
            answerLayoutInstruction() + solveKnownHint(categories, tags) + "\n" +
            languageInstruction(lang)
    }

    internal fun gradeUserMessage(
        input: GradingInput,
        lang: AiLang,
        categories: List<String> = emptyList(),
        tags: List<String> = emptyList()
    ): DeepSeekMessage {
        val instructions = gradePrompt(input.answerImage != null, lang, categories, tags)
        val prompt = if (input.questionText == null) instructions else
            "题目：${input.questionText}\n\n前 ${input.questionImages.size} 张为题目附图，最后一张为学生的手写作答；请结合全部题干与附图批改。\n" + instructions
        val parts = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", prompt)
            }
            for (image in input.questionImages + listOfNotNull(input.answerImage)) {
                addJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$image") }
                }
            }
        }
        return DeepSeekMessage("user", parts)
    }

    /** 批改：单张(仅题目)或两张(题目+手写答案)，AI 判断正误、指出错误步骤、针对性讲解 */
    suspend fun gradeWithImages(questionBytes: ByteArray, answerBytes: ByteArray?, lang: AiLang = AiLang.DEFAULT): String {
        requireKey()
        val input = GradingInput(null, listOf(Base64.encodeToString(questionBytes, Base64.NO_WRAP)),
            answerBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) })
        val resp = ApiClient.deepSeek.chat(
            DeepSeekRequest(
                model = MODEL_VISION,
                messages = listOf(gradeUserMessage(input, lang)),
                maxTokens = 4096
            )
        )
        lastUsage = resp.usage
        return resp.choices.firstOrNull()?.message?.content?.asText()
            ?: throw IllegalStateException("批改返回为空")
    }

    /** 行首的序号 / 项目符号前缀（模型常写成「① 题目：…」「2. 分类：…」「- 知识点：…」） */
    private const val META_LEAD = "[\\s\\u2460-\\u2473\\d.、,，)）\\-*•·]*"
    /**
     * 元信息「标签 + 冒号」本体，容忍「核心知识点/难点」这类带修饰语、用 / 、 并列的写法。
     */
    private const val META_LABELS =
        "(?:核心|主要|本题|考察|考查)?\\s*" +
        "(?:题目|分类|科目|类别|分类名|所属科目|知识点|考点|标签|难点)" +
        "(?:[/／、和及](?:知识点|考点|标签|难点))*\\s*[:：]"

    /**
     * 元信息行：题目/分类/知识点…（模型偶尔把题干整行抄回答案里）。
     * ⚠️ 必须容忍**序号前缀**：提示词要求写「① 题目：…② 分类：…」，但模型经常只给第一项加序号
     * （`① 题目：…`）、其余不加 —— 只认"行首即标签"会让带序号的题干行逃过剔除
     * （用户 2026-09-25 截图实测：答案区开头又出现「① 题目：介绍一下高斯公式…」）。
     */
    private val META_LINE = Regex("^$META_LEAD$META_LABELS")

    /** 只匹配"开头那一个"标签（用于模型把题干与解答写在同一行/同一段时，去掉标签但保住正文） */
    private val META_PREFIX = Regex("^$META_LEAD$META_LABELS\\s*")

    /** 圈码①-⑳ 出现在行首 */
    private val CIRC_HEAD = Regex("^\\s*([\\u2460-\\u2473])")
    /** 圈码后面紧跟数字分点（如 `④ 1. 条件：…`）→ 那个圈码一定是泄漏的节标签 */
    private val CIRC_THEN_NUM = Regex("^\\s*[\\u2460-\\u2473]\\s*(?=\\d+\\s*[.、)）])")

    /** Bare circled numbers are content, even when identical to a template's section mark.
     * Only explicit metadata labels are removed elsewhere; ambiguous numbering is never guessed away.
     */
    private fun stripLeakedSectionMarks(text: String, sectionMark: String?): String = text

    private val ANSWER_SECTION_MARK = Regex("(?m)^\\s*([\\u2460-\\u2473])\\s*解答[:：]")

    /**
     * 清洗回答里**回显的元信息行**（"答案里又出现题目"的根因）与**泄漏的节序号**。
     * 只按行首标记剔整行 / 剔行首圈码，不做 `.*$` 式截断，因此对追问/口语化回答也安全。
     */
    fun stripMetaLines(output: String, sectionMark: String? = null): String {
        val kept = ThinkingOutput.split(output).body
            .lines()
            .filterNot { META_LINE.containsMatchIn(it) || Regex("^\\s*<review_verdict>[^<]*</review_verdict>\\s*$").matches(it) }
            .joinToString("\n")
            .trim()
        return stripLeakedSectionMarks(kept, sectionMark ?: ANSWER_SECTION_MARK.find(output)?.groupValues?.get(1))
    }

    /** Keep all lines until the next explicit metadata/answer heading, not just the first line. */
    private fun extractQuestionSection(output: String): String? {
        val lines = output.lines()
        val start = lines.indexOfFirst { Regex("^${META_LEAD}题目\\s*[:：]").containsMatchIn(it) }
        if (start < 0) return null
        val first = lines[start].replaceFirst(Regex("^${META_LEAD}题目\\s*[:：]\\s*"), "")
        val stop = Regex("^$META_LEAD(?:分类|科目|类别|所属科目|知识点|考点|标签|解答)\\s*[:：]")
        return (listOf(first) + lines.drop(start + 1).takeWhile { !stop.containsMatchIn(it) })
            .joinToString("\n").trim().takeIf { it.isNotBlank() }
    }

    /** 从视觉模型输出中分离「题目」「解答」与推测的「分类」 */
    fun parseVisionOutput(output: String): SolveResult {
        // 路线 A：若正文里混进了 <思考> 块，先剥掉（避免污染题目/解答）
        val output = ThinkingOutput.split(output).body.trim()
        val question = extractQuestionSection(output)
        // 容错：模型可能写成"科目/类别/分类名/所属科目"等
        val category = Regex("(?:分类|科目|类别|分类名|所属科目)[:：]\\s*(.+)").find(output)?.groupValues?.get(1)?.trim()
        // 知识点：按 、 / ， / 逗号 拆分，最多 5 个
        val tags = Regex("(?:知识点|考点|标签)[:：]\\s*(.+)").find(output)?.groupValues?.get(1)
            ?.split('、', '，', ',')
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.take(5)
            ?: emptyList()
        // 解答：取"解答："之后
        var answer = Regex("解答[:：]([\\s\\S]+)").find(output)?.groupValues?.get(1)?.trim() ?: output
        // 🚨 这里原本还有一条 `\\n*\\s*(?:分类|科目|…|知识点|考点|标签)[:：].*$`（DOT_MATCHES_ALL）的
        //    "砍掉末尾元信息整块"，**已删除**，它是「答案生成完就消失」和「答案里又出现题目」的共同根因：
        //    · 模型**没写「解答：」**时（很常见），上面一行会让 answer = 整段回复（含开头的"题目：/分类：/知识点："），
        //      于是那条正则从"分类："一路 DOT_MATCHES_ALL 砍到文末 → **把真正的解答整段删掉** → 气泡变空 =
        //      用户看到的"正式答案莫名其妙消失"；
        //    · 反之若没被砍空，回显的"题目：…"就会留在答案里 = 之前的"答案里又出现题目"。
        //    现在统一改成**按行**剔元信息（stripMetaLines），只删那些标签行本身，绝不截断正文。
        answer = stripMetaLines(answer, ANSWER_SECTION_MARK.find(output)?.groupValues?.get(1))
        // 兜底①：整段都被当成元信息行剔掉了（模型把题干与解答写在同一行/同一段）→
        //   只去掉开头那一个「① 题目：」标签，**保住正文**（用户截图里的高斯公式那题就是这种写法）
        if (answer.isBlank()) answer = output.trim().replace(META_PREFIX, "").trim()
        // 兜底②：万一连正文都取不到，退回原始输出，绝不显示空气泡
        if (answer.isBlank()) answer = output.trim()
        return SolveResult(
            question = question?.takeIf { it.isNotBlank() } ?: output.take(80),
            answer = answer,
            category = category?.takeIf { it.isNotBlank() },
            tags = tags
        )
    }

    private fun JsonElement.asText(): String = (this as? JsonPrimitive)?.content ?: toString()

    internal data class CropAiResult(val status: String, val box: ImageAutoCrop.NormRect? = null)

    /** Prepare an oriented JPEG; gallery formats and full-size camera files need not be valid API images. */
    internal suspend fun detectCrop(path: String, timeoutMs: Long, manual: Boolean,
                                   target: ImageAutoCrop.NormRect?, answerSheet: Boolean, rotationDegrees: Float = 0f,
                                   onUsage: (DeepSeekUsage?) -> Unit = {}): CropAiResult {
        return try {
            if (KeyManager.getApiKey().isBlank()) return CropAiResult("crop.aiKey")
            val jpeg = compressImage(File(path), maxDim = 1280, rotationDegrees = rotationDegrees)
            val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            requestCrop(b64, timeoutMs, manual, target, answerSheet, onUsage)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { CropAiResult("crop.aiError") }
    }

    private suspend fun requestCrop(b64: String, timeoutMs: Long, manual: Boolean,
                                    target: ImageAutoCrop.NormRect?, answerSheet: Boolean,
                                    onUsage: (DeepSeekUsage?) -> Unit): CropAiResult {
        val prompt = buildString {
            if (answerSheet) {
                append("这是学生的作答图。完整包住本题的手写推导、公式、作图和最终答案，作为一个框。不要排除手写内容。")
            } else {
                append("每道独立的题返回一个完整框。题号、题干、小问、选项、公式、题图及图注归入同一题；不要把相邻的题或另一栏合成一个框。")
            }
            append("排除页眉、页脚和界面按钮，无法识别则返回空数组。")
            target?.let { append("用户圈选的参考区域为 x=${it.x},y=${it.y},w=${it.w},h=${it.h}。请优先定位与该区域重叠的题，补全它的内容。") }
            append("只输出 json：{\"boxes\":[{\"x\":0.05,\"y\":0.35,\"w\":0.9,\"h\":0.12}]}。坐标相对整张图归一到 0~1，x/y 为左上角，w/h 为宽高。")
        }
        val parts = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", prompt)
            }
            addJsonObject {
                put("type", "image_url")
                putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$b64") }
            }
        }
        val api = if (timeoutMs == CropWait.UNLIMITED) ApiClient.unlimitedCrop else ApiClient.deepSeek
        val resp = CropWait.await(timeoutMs) {
            api.chat(DeepSeekRequest(model = MODEL_VISION, messages = listOf(DeepSeekMessage("user", parts)),
                maxTokens = 512, temperature = 0.0, thinking = ThinkingOption("disabled"),
                responseFormat = DeepSeekResponseFormat("json_object")))
        } ?: return CropAiResult("crop.aiTimeout")
        onUsage(resp.usage)
        val box = parseCropBox(resp.choices.firstOrNull()?.message?.content?.asText().orEmpty(), manual, target)
        return if (box == null) CropAiResult("crop.aiNoBox") else CropAiResult("crop.aiApplied", box)
    }

    internal fun parseCropBox(text: String, manual: Boolean = false, target: ImageAutoCrop.NormRect? = null): ImageAutoCrop.NormRect? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val boxes = runCatching { Json.parseToJsonElement(text.substring(start, end + 1)).jsonObject["boxes"]?.jsonArray }
            .getOrNull() ?: return null
        val valid = boxes.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun coordinate(key: String) = (o[key] as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() && it in 0f..1f }
            val x = coordinate("x") ?: return@mapNotNull null
            val y = coordinate("y") ?: return@mapNotNull null
            val w = coordinate("w") ?: return@mapNotNull null
            val h = coordinate("h") ?: return@mapNotNull null
            val box = ImageAutoCrop.NormRect(x, y, minOf(w, 1f - x), minOf(h, 1f - y))
            box.takeIf { it.w > .02f && it.h > .02f }
        }
        val candidates = if (target == null) valid else valid.filter { it.overlapScore(target) > 0f }
        val preferred = candidates.filter { it.usableAiBox() }.ifEmpty { if (manual) candidates else emptyList() }
        return if (target != null) preferred.maxByOrNull { it.overlapScore(target) }
            else preferred.maxByOrNull { it.area }

    }

    /** 同类题结果：AI 出的题目 + 完整解答 */
    data class SimilarResult(val question: String, val answer: String)

    /** 出题提示词（流式/非流式共用） */
    private fun similarPrompt(question: Question): String =
        "请根据下面这道题，出一道同知识点、同类题型、难度相近的“近似题”，并自行给出完整、正确的解答（务必确保题目可解）。" +
            "原题：${question.text}\n\n请用“题目：”开头写出新题，再另起一行用“解答：”开头写完整步骤与结论。" +
            "这两个分段标记保留原样。数学公式用 LaTeX。"

    /** 解析出题结果（流式/非流式共用） */
    internal fun parseSimilar(out: String): SimilarResult {
        val output = SimilarExerciseOutput.parse(out)
        val question = output.readyQuestion ?: throw StreamIncompleteException("err.streamInvalid")
        val answer = output.answer?.trim()?.takeIf { it.isNotEmpty() } ?: throw StreamIncompleteException("err.streamInvalid")
        return SimilarResult(question, answer)
    }

    /** 根据错题出一道同知识点、同类题型、难度相近的近似题，并自备完整解答（确保可解） */
    // [已停用 2026-09-16] 非流式旧实现，保留备查（当前全部走流式 streamCall）
//     suspend fun generateSimilarQuestion(question: Question, lang: AiLang = AiLang.DEFAULT): SimilarResult {
//         requireKey()
//         val msgs = listOf(
//             systemMessage(lang),
//             DeepSeekMessage("user", JsonPrimitive(similarPrompt(question)))
//         )
//         val resp = ApiClient.deepSeek.chat(
//             DeepSeekRequest(model = MODEL_TEXT, messages = msgs, maxTokens = 4096)
//         )
//         lastUsage = resp.usage
//         val out = resp.choices.firstOrNull()?.message?.content?.asText()
//             ?: throw IllegalStateException("出题返回为空")
//         return parseSimilar(out)
//     }

    /**
     * 流式出题：整体文本边生成边回调，调用方按题目、解答两段展示。
     */
    suspend fun generateSimilarQuestionStream(
        question: Question,
        lang: AiLang = AiLang.DEFAULT,
        owner: StreamOwner = StreamOwner(),
        onDelta: suspend (String) -> Unit,
        customPrompt: String = "",
        thinkingEnabled: Boolean = true
    ): SimilarResult {
        requireKey()
        val msgs = listOf(
            systemMessage(lang, customPrompt),
            DeepSeekMessage("user", JsonPrimitive(similarPrompt(question)))
        )
        val out = chatStream(MODEL_TEXT, msgs, onDelta, owner = owner, thinkingEnabled = thinkingEnabled)
        return parseSimilar(out)
    }


    /** 图片压缩为 JPEG 字节（发送前处理，最大边长 maxDim，质量 quality） */
    fun compressImage(file: File, maxDim: Int = 1280, quality: Int = 80, rotationDegrees: Float = 0f): ByteArray {
        val bitmap = CaptureImage.decode(file.absolutePath, maxDim, rotationDegrees)
        return try {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
    }
}
