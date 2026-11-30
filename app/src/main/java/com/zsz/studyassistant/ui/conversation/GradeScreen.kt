package com.zsz.studyassistant.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.zsz.studyassistant.MainViewModel
import com.zsz.studyassistant.data.StudyAssistant
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 批改题目：拍照（单张=题目；两张=题目+手写答案）→ AI 批改正误/错误步骤/针对性讲解 */
@Composable
fun GradeScreen(nav: NavHostController, vm: MainViewModel) {
    val context = LocalContext.current
    val s = LocalStrings.current
    val feedback = LocalAppFeedback.current
    val imageScope = rememberCoroutineScope()
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPermission = it }

    // 离开本页就退出"重做模式"（否则下次从首页进批改页会仍按"只拍作答"处理）
    val screenActive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(Unit) {
        onDispose {
            screenActive.set(false)
            vm.leaveRedoCamera()
        }
    }

    if (!hasPermission) {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(s["grade.permNeeded"])
            Spacer(Modifier.padding(8.dp))
            Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) { Text(s["camera.grantPerm"]) }
            TextButton(onClick = { nav.popBackStack() }) { Text(s["common.back"]) }
        }
        return
    }

    // 单张/两张模式：记住上次的选择（下次进本页直接沿用）
    var doubleMode by remember { mutableStateOf(com.zsz.studyassistant.data.CapturePrefs.gradeDouble(context)) }
    var questionBytes by remember { mutableStateOf<ByteArray?>(null) }
    var awaitingAnswer by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        val previewView = remember { PreviewView(context) }
        val imageCapture = remember { ImageCapture.Builder().build() }
        val lifecycleOwner = LocalLifecycleOwner.current
        var camera by remember { mutableStateOf<Camera?>(null) }
        var captureInFlight by remember { mutableStateOf(false) }
        LaunchedEffect(lifecycleOwner) {
            var provider: ProcessCameraProvider? = null
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            try {
                provider = awaitCameraProvider(context)
                camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                vm.showError(s["camera.unavailable"])
            } finally {
                camera = null
                provider?.let { runCatching { it.unbind(preview, imageCapture) } }
            }
        }

        // 点击对焦：tap 位置显示对焦框并触发 AF
        var focusPoint by remember { mutableStateOf<Offset?>(null) }
        var focusDone by remember { mutableStateOf(false) }

        AndroidView(
            { previewView },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val pt = previewView.meteringPointFactory.createPoint(offset.x, offset.y)
                        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
                        focusPoint = offset
                        focusDone = false
                    }
                }
        )

        LaunchedEffect(focusPoint) {
            if (focusPoint != null) {
                delay(700)
                focusDone = true
                delay(900)
                focusPoint = null
                focusDone = false
            }
        }
        focusPoint?.let { fp -> FocusRing(center = fp, focused = focusDone) }

        fun startGrade(question: ByteArray, answer: ByteArray?) {
            if (vm.startGrade(question, answer)) {
                questionBytes = null
                awaitingAnswer = false
                AppNav.openSolve(nav, AppNav.Origin.GRADE)
            } else {
                feedback.show(s["inputDraft.failed"], isError = true)
            }
        }

        // 统一处理一张图片：
        //  · 重做模式（B6）：这一张就是"我的手写作答" → 交给 vm 批改（题目来自刚才复习的那道题）
        //  · 单张：直接批改；两张：先存题目，再拍/选答案后批改
        // 拍完即进入**全屏批改页**（复用解题界面，流式输出批改结果，可继续带图追问）
        val redo = vm.redoMode
        val processImage: (ByteArray) -> Unit = { bytes ->
            if (redo) {
                vm.submitRedoAnswer(bytes,
                    onReady = { AppNav.openSolve(nav, AppNav.Origin.GRADE) },
                    onFailure = { feedback.show(it, isError = true) })
            } else if (doubleMode && questionBytes == null) {
                questionBytes = bytes
                awaitingAnswer = true
            } else {
                val q = questionBytes ?: bytes
                val ans = if (doubleMode) bytes else null
                startGrade(q, ans)
            }
        }

        // 系统相册（开启**有序选择**）：一次选两张 → 第 1 张=题目、第 2 张=我的作答 → 直接批改；
        // 只选一张 → 先当题目（等作答），可再点图库补选作答
        fun importGallery(uris: List<android.net.Uri>) {
            if (uris.isEmpty() || captureInFlight) return
            captureInFlight = true
            imageScope.launch {
                try {
                    val picked = withContext(Dispatchers.IO) { urisToCompressedBytes(context, uris.take(2)) }
                    if (!screenActive.get()) return@launch
                    when {
                        picked == null -> vm.showError(s["camera.errRead"])
                        picked.size >= 2 -> startGrade(picked[0], picked[1])
                        picked.size == 1 -> processImage(picked[0])
                    }
                } finally { captureInFlight = false }
            }
        }
        val gallerySingle = rememberLauncherForActivityResult(
            ActivityResultContracts.PickVisualMedia()
        ) { uri ->
            if (uri != null) importGallery(listOf(uri))
        }
        val galleryMulti = rememberLauncherForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(2)
        ) { uris ->
            importGallery(uris)
        }

        Text(
            when {
                redo -> s["redo.hint.shoot"]
                awaitingAnswer -> s["grade.hint.answer"]
                doubleMode -> s["grade.hint.twoFirst"]
                else -> s["grade.hint.one"]
            },
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(12.dp),
            style = MaterialTheme.typography.bodyMedium
        )

        // 图库按钮（左下，与拍题模式一致）
        Surface(
            onClick = {
                // 重做模式只取一张（= 我的作答）
                if (redo) gallerySingle.launch(imagePickRequest())
                else if (doubleMode) galleryMulti.launch(imagePickRequest(maxItems = 2))
                else gallerySingle.launch(imagePickRequest())
            },
            enabled = !vm.gradeBusy && !captureInFlight,
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 20.dp, bottom = 28.dp).size(60.dp)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { GalleryIcon(size = 34.dp) }
        }

        // 快门（严格横向居中，拍题页同款）
        Surface(
            onClick = {
                if (captureInFlight || camera == null) return@Surface
                captureInFlight = true
                var pendingFile: File? = null
                try {
                    val file = File.createTempFile("grade", ".jpg", context.cacheDir)
                    pendingFile = file
                    imageCapture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(o: ImageCapture.OutputFileResults) {
                                // Enter cleanup even if this page's scope was just cancelled.
                                imageScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                    try {
                                        val bytes = withContext(Dispatchers.IO) { StudyAssistant.compressImage(file) }
                                        if (screenActive.get()) processImage(bytes)
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) {
                                        if (screenActive.get()) vm.showError(s.format("camera.errShot", "msg" to (e.message ?: "")))
                                    } finally {
                                        file.delete()
                                        captureInFlight = false
                                    }
                                }
                            }
                            override fun onError(e: ImageCaptureException) {
                                captureInFlight = false
                                file.delete()
                                if (screenActive.get()) vm.showError(s.format("camera.errShot", "msg" to (e.message ?: "")))
                            }
                        })
                } catch (e: Exception) {
                    captureInFlight = false
                    pendingFile?.delete()
                    vm.showError(s.format("camera.errShot", "msg" to (e.message ?: "")))
                }
            },
            enabled = !vm.gradeBusy && !captureInFlight && camera != null,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 20.dp).size(76.dp)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ShutterIcon(size = 40.dp, color = MaterialTheme.colorScheme.onPrimary) }
        }

        // 单张/两张切换（右下，正常大小）；重做模式下这一张固定是"我的作答"，不显示切换
        if (!redo) {
            Surface(
                onClick = {
                    doubleMode = !doubleMode
                    com.zsz.studyassistant.data.CapturePrefs.setGradeDouble(context, doubleMode)
                    questionBytes = null; awaitingAnswer = false
                },
                enabled = !vm.gradeBusy && !captureInFlight,
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
                modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 20.dp, bottom = 36.dp).height(44.dp)
            ) {
                // 宽度随文字自适应（fillMaxSize 会撑满整屏，勿用）
                Box(Modifier.fillMaxHeight().padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    Text(if (doubleMode) s["camera.mode.two"] else s["camera.mode.one"], style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // 返回箭头：全应用统一样式（见 SubPageBackArrow）
        SubPageBackArrow(onClick = { nav.popBackStack() }, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp))
        // 批改结果不再显示在相机页：拍完直接进入全屏批改页（复用解题界面，流式输出）
    }
}
