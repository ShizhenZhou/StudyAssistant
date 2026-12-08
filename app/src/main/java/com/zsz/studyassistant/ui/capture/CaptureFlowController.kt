package com.zsz.studyassistant.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import com.zsz.studyassistant.data.CaptureImage
import com.zsz.studyassistant.data.QuestionId
import com.zsz.studyassistant.data.QuestionIdentity
import com.zsz.studyassistant.data.StudyAssistant
import com.zsz.studyassistant.data.normalizeRotation
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

/** Owns crop state, detection and private recovery checkpoints for one ViewModel lifetime.
 * Completion is handed to the conversation owner; restoration never launches an AI answer.
 */
internal class CaptureFlowController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val onUsageChanged: () -> Unit,
    private val persistCheckpoints: Boolean = true,
    private val onComplete: suspend (List<ByteArray>, Boolean, List<String?>) -> Boolean
) {
    private val ownedInputs = mutableSetOf<String>()
    private val rotations = mutableMapOf<String, Float>()
    internal data class Preview(val path: String, val angle: Float, val image: CaptureImage.Oriented) {
        val bitmap get() = image.bitmap
        val size get() = IntSize(bitmap.width, bitmap.height)
    }
    var preview by mutableStateOf<Preview?>(null)
        private set
    fun cropRotation(path: String): Float = rotations[path] ?: 0f

    suspend fun loadPreview(path: String) {
        val angle = cropRotation(path)
        if (preview?.let { it.path == path && it.angle == angle } == true) return
        val revision = captureFlowRevision
        var decoded: CaptureImage.Oriented? = null
        var accepted = false
        try {
            withContext(Dispatchers.IO) {
                decoded = CaptureImage.decodeOriented(path, rotationDegrees = angle)
            }
            if (currentCropPath != path || revision != captureFlowRevision || cropRotation(path) != angle) return
            preview = Preview(path, angle, checkNotNull(decoded))
            accepted = true
        } finally {
            if (!accepted) decoded?.bitmap?.recycle()
        }
    }
    var rotating by mutableStateOf(false)
        private set
    var captureIdentity: Pair<QuestionId, Long>? = null
    // 拍题/批改最多两张；输入框附图最多三张，按批次逐张处理。
    /** 待框选的图片路径（有序：单张 = 题目；两张 = 题目、我的作答） */
    var cropPaths by mutableStateOf<List<String>>(emptyList())
        private set
    /** 当前正在框选第几张（0 基） */
    var cropIndex by mutableStateOf(0)
        private set
    /** 本次流程是否属于批改（决定框选完成后走 startGrade 还是 solve） */
    var cropGrade by mutableStateOf(false)
        private set
    /** 期望张数：两张模式 = 2；其余 = 实际选择张数 */
    var cropExpect by mutableStateOf(1)
        private set
    /** 还差一张（两张模式只给了一张）→ 界面应回到拍摄界面继续拍/选 */
    var cropNeedsMore by mutableStateOf(false)
        private set
    private val cropResults = mutableListOf<ByteArray>()
    private val cropCorrectedTexts = mutableListOf<String?>()
    private val captureFlowStore by lazy { com.zsz.studyassistant.data.CaptureFlowStore(app) }
    private val captureRestoreMutex = kotlinx.coroutines.sync.Mutex()
    private var captureRecoveryChecked = false
    private var captureStartedAt = 0L
    private var captureFlowRevision = 0L
    private var captureWriteJob: kotlinx.coroutines.Job? = null
    var captureRecoveryNoticeKey by mutableStateOf<String?>(null)
        private set
    fun consumeCaptureRecoveryNotice() { captureRecoveryNoticeKey = null }

    /** Restore only the input/crop queue. Recovery must never start an AI request. */
    suspend fun restoreCaptureFlowIfNeeded() = captureRestoreMutex.withLock {
        if (!persistCheckpoints) return@withLock
        if (captureRecoveryChecked || cropPaths.isNotEmpty()) return@withLock
        val revision = captureFlowRevision
        val restored = try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { captureFlowStore.read() }
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (_: Exception) {
            if (revision == captureFlowRevision) captureRecoveryNoticeKey = "camera.recoveryReadFailed"
            null
        }
        if (revision != captureFlowRevision) return@withLock
        captureRecoveryChecked = true
        if (restored != null) {
            cropPaths = restored.paths
            rotations.clear()
            rotations.putAll(restored.paths.zip(restored.rotationDegrees))
            rotations.filterValues { it != 0f }.keys.forEach { cropSelection(it).touch() }
            cropIndex = restored.index
            cropGrade = restored.grade
            cropExpect = restored.expect
            cropNeedsMore = restored.needsMore
            cropResults.clear(); cropResults.addAll(restored.results)
            cropCorrectedTexts.clear(); cropCorrectedTexts.addAll(restored.correctedTexts)
            captureStartedAt = restored.createdAt
            captureIdentity = restored.questionId?.let { it to restored.createdAt }
        }
    }

    private fun checkpointCaptureFlow(debounceMs: Long = 0) {
        if (cropPaths.isEmpty()) return
        captureRecoveryChecked = true
        val revision = ++captureFlowRevision
        if (!persistCheckpoints) return
        val ticket = captureFlowStore.reserve()
        val state = com.zsz.studyassistant.data.CaptureFlowState(cropPaths.toList(), cropIndex, cropGrade,
            cropExpect, cropNeedsMore, cropResults.toList(), captureIdentity?.first, captureStartedAt,
            cropPaths.map(::cropRotation), cropCorrectedTexts.toList())
        captureWriteJob?.cancel()
        captureWriteJob = scope.launch {
            try {
                if (debounceMs > 0) delay(debounceMs)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val job = kotlinx.coroutines.currentCoroutineContext()
                    captureFlowStore.write(state, ticket) { job.ensureActive() }
                }
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (_: Exception) {
                if (revision == captureFlowRevision) captureRecoveryNoticeKey = "camera.recoveryWriteFailed"
            }
        }
    }

    /** Test/lifecycle callers can wait for the latest durable checkpoint without blocking Main. */
    internal suspend fun awaitCaptureCheckpoint() { captureWriteJob?.join() }


    val currentCropPath: String? get() = cropPaths.getOrNull(cropIndex)
    internal val cropRevision: Long get() = captureFlowRevision
    /**
     * 是否还有待框选的图。
     * 注意：submitCropResult 里"前进"是立刻发生的，所以提交完第一张后
     * currentCropPath 已经指向第二张 —— 这里就用它判断，不要再比较 index 与 size。
     */
    val cropHasNext: Boolean get() = currentCropPath != null
    val cropTotal: Int get() = cropPaths.size
    val cropPos: Int get() = cropIndex + 1

    private val selections = mutableMapOf<String, com.zsz.studyassistant.ui.CropSelection>()
    internal fun cropSelection(path: String) = selections.getOrPut(path) { com.zsz.studyassistant.ui.CropSelection() }

    /** Own detection in the capture flow, so replacing an Activity doesn't restart an AI request. */
    internal fun detectCrop(path: String, bounds: androidx.compose.ui.geometry.Rect, useAi: Boolean, timeout: Long,
                            manual: Boolean = false) {
        if (rotating || currentCropPath != path) return
        val region = cropSelection(path)
        if (!manual && (region.touched || region.autoJob != null)) return
        val target = if (manual && region.touched) region.fraction?.let {
            com.zsz.studyassistant.data.ImageAutoCrop.NormRect(it.left, it.top, it.width, it.height)
        } else null
        val angle = cropRotation(path)
        val answerSheet = cropGrade && cropIndex == 1
        val edit = if (manual) region.touch() else null
        region.autoJob = scope.launch {
            if (!manual) launch {
                val box = withContext(Dispatchers.Default) {
                    runCatching { com.zsz.studyassistant.data.ImageAutoCrop.detectQuestionRect(path, angle) }.getOrNull()
                }
                region.suggest(box, ai = false, bounds)
            }
            if (useAi) {
                region.status = "crop.aiBusy"
                val result = try {
                    withContext(Dispatchers.IO) {
                        StudyAssistant.detectCrop(path, timeout, manual, target, answerSheet, rotationDegrees = angle) {
                            com.zsz.studyassistant.data.UsageStats.add(app, it)
                        }
                    }
                } finally {
                    onUsageChanged()
                }
                if (currentCropPath != path || (edit != null && !region.isLatestEdit(edit))) return@launch
                result.box?.let { box ->
                    if (manual) region.applyManual(box, bounds) else region.suggest(box, ai = true, bounds)
                }
                region.status = result.status
            }
        }
    }

    private fun clearCropSelections() {
        selections.values.forEach { it.cancelDetection() }
        selections.clear()
        preview = null
        rotations.clear()
    }

    fun startCropFlow(paths: List<String>, grade: Boolean, expect: Int = paths.size) {
        if (!persistCheckpoints) ownedInputs += paths
        val firstTime = System.currentTimeMillis()
        captureStartedAt = firstTime
        captureIdentity = if (!grade) QuestionIdentity.create(firstTime) to firstTime else null
        clearCropSelections()
        cropPaths = paths.toList()
        cropIndex = 0
        cropGrade = grade
        cropExpect = maxOf(expect, paths.size).coerceAtLeast(1)
        cropNeedsMore = false
        cropResults.clear()
        cropCorrectedTexts.clear()
        checkpointCaptureFlow()
    }

    /** 两张模式下又拍到 / 选到第 2 张 */
    fun appendCropPath(path: String) {
        // ★ 只在"确实还缺一张"时追加（cropNeedsMore），并把索引指向**刚追加的这张**：
        //   否则框选页仍显示上一张（曾经：第一张提交后守卫直接 return，第二张永远进不来/显示错图）
        if (!cropNeedsMore) return
        cropPaths = cropPaths + path
        cropIndex = cropPaths.size - 1
        cropNeedsMore = false
        checkpointCaptureFlow()
    }

    /** 提交当前这张的框选结果：还有下一张就前进；否则凑够张数就进入解题/批改，不够就回拍摄界面 */
    suspend fun submitCropResult(bytes: ByteArray, correctedText: String? = null): Boolean {
        if (rotating || currentCropPath == null) return false
        val correction = correctedText?.trim()?.takeIf { it.isNotEmpty() }
        if (cropIndex == cropPaths.lastIndex && cropResults.size + 1 >= cropExpect) {
            return finishCropFlow(cropResults + bytes, cropCorrectedTexts + correction)
        }
        selections[currentCropPath]?.cancelDetection()
        preview = null
        cropResults.add(bytes)
        cropCorrectedTexts.add(correction)
        if (cropIndex + 1 < cropPaths.size) {
            cropIndex += 1
        } else {
            cropNeedsMore = true
        }
        checkpointCaptureFlow()
        return true
    }

    /** 长按「整张图片」：把本批剩下的图片全部按整图提交 */
    suspend fun skipRemainingCrop(decode: (String) -> ByteArray?): Boolean {
        if (rotating || currentCropPath == null) return false
        // Commit the batch only after every input decoded; dropping one changes question/answer roles.
        val decoded = cropPaths.drop(cropIndex).map { decode(it)?.takeIf { bytes -> bytes.isNotEmpty() } ?: return false }
        val corrections = List<String?>(decoded.size) { null }
        if (cropResults.size + decoded.size >= cropExpect) {
            return finishCropFlow(cropResults + decoded, cropCorrectedTexts + corrections)
        }
        selections[currentCropPath]?.cancelDetection()
        cropResults.addAll(decoded)
        cropCorrectedTexts.addAll(corrections)
        cropIndex = cropPaths.size
        cropNeedsMore = true
        checkpointCaptureFlow()
        return true
    }

    /** 两张模式：从第 2 张返回第 1 张重新框（丢弃第 1 张已提交的结果，保持队列一致） */
    fun cropGoBackOne() {
        if (cropIndex <= 0) return
        selections[currentCropPath]?.cancelDetection()
        if (cropResults.isNotEmpty()) cropResults.removeAt(cropResults.size - 1)
        if (cropCorrectedTexts.isNotEmpty()) cropCorrectedTexts.removeAt(cropCorrectedTexts.size - 1)
        preview = null
        cropIndex -= 1
        cropNeedsMore = false
        checkpointCaptureFlow()
    }

    fun cancelCropFlow() {
        val sharedSources = (cropPaths + ownedInputs).distinct().map { java.io.File(it) }.filter {
            it.parentFile == app.cacheDir && (it.absolutePath in ownedInputs || it.name.startsWith("shared_"))
        }
        ownedInputs.clear()
        captureRecoveryChecked = true
        val revision = ++captureFlowRevision
        val ticket = if (persistCheckpoints) captureFlowStore.reserve() else null
        if (persistCheckpoints) captureWriteJob?.cancel()
        // Transient attachment cleanup must survive the conversation/ViewModel being discarded.
        val cleanupScope = if (persistCheckpoints) scope else CoroutineScope(Dispatchers.IO)
        captureWriteJob = cleanupScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    if (ticket != null) captureFlowStore.clear(ticket)
                    sharedSources.forEach { it.delete() }
                }
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (_: Exception) {
                if (revision == captureFlowRevision) captureRecoveryNoticeKey = "camera.recoveryClearFailed"
            }
        }
        clearCropSelections()
        cropPaths = emptyList()
        cropIndex = 0
        cropGrade = false
        cropExpect = 1
        cropNeedsMore = false
        cropResults.clear()
        cropCorrectedTexts.clear()
        captureIdentity = null
        captureStartedAt = 0L
    }

    private suspend fun finishCropFlow(images: List<ByteArray>, correctedTexts: List<String?>): Boolean {
        val revision = captureFlowRevision
        if (!onComplete(images, cropGrade, correctedTexts) || revision != captureFlowRevision) return false
        cancelCropFlow()
        return true
    }

    /** Decode from the source so frequent corrections do not compound filtering or add extra borders. */
    suspend fun rotateCurrent(path: String, bitmap: android.graphics.Bitmap, degrees: Float): Boolean {
        val previous = preview?.takeIf { it.path == path && it.bitmap === bitmap } ?: return false
        if (rotating || currentCropPath != path) return false
        val angle = normalizeRotation(degrees)
        if (angle == previous.angle) return true
        val revision = captureFlowRevision
        val region = cropSelection(path)
        val edit = region.touch()
        val fraction = region.fraction
        var output: CaptureImage.Oriented? = null
        var accepted = false
        rotating = true
        try {
            withContext(Dispatchers.IO) {
                output = CaptureImage.decodeOriented(path, rotationDegrees = angle)
            }
            if (revision != captureFlowRevision || currentCropPath != path || !region.isLatestEdit(edit)) return false
            val updated = Preview(path, angle, checkNotNull(output))
            rotations[path] = angle
            region.fraction = fraction?.let {
                rotateCropRegion(it, previous.size, updated.size, angle - previous.angle, updated.image.scale / previous.image.scale)
            }
            preview = updated
            accepted = true
            checkpointCaptureFlow(debounceMs = 250)
            return true
        } finally {
            rotating = false
            if (!accepted) output?.bitmap?.recycle()
        }
    }

}
