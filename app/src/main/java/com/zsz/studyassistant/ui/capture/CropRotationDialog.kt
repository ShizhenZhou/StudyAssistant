package com.zsz.studyassistant.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.zsz.studyassistant.data.CaptureImage
import com.zsz.studyassistant.data.normalizeRotation
import com.zsz.studyassistant.data.rotatedImageExtent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private fun signedAngle(degrees: Float): Float = normalizeRotation(degrees).let { if (it > 180f) it - 360f else it }
private fun angleLabel(degrees: Float): String =
    String.format(Locale.ROOT, "%.2f", signedAngle(degrees)).trimEnd('0').trimEnd('.')

@Composable
internal fun CropRotationDialog(path: String, angle: Float, onDismiss: () -> Unit, onApply: (Float) -> Unit) {
    val s = LocalStrings.current
    var input by rememberSaveable(path) { mutableStateOf(angleLabel(angle)) }
    val value = input.trim().replace(',', '.').toFloatOrNull()?.takeIf { it in -180f..180f }
    val shown = value ?: signedAngle(angle)
    val source by produceState<Bitmap?>(null, path) {
        this.value = withContext(Dispatchers.IO) {
            try { CaptureImage.decode(path, maxDim = 640) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(s["crop.rotate"]) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                source?.let { bitmap ->
                    val image = remember(bitmap) { bitmap.asImageBitmap() }
                    BoxWithConstraints(Modifier.fillMaxWidth().height(146.dp).clipToBounds(),
                        contentAlignment = Alignment.Center) {
                        val (width, height) = rotatedImageExtent(bitmap.width, bitmap.height, shown)
                        val fit = minOf(maxWidth.value / width, maxHeight.value / height).toFloat()
                        Image(image, contentDescription = null,
                            modifier = Modifier.requiredSize((bitmap.width * fit).dp, (bitmap.height * fit).dp)
                                .graphicsLayer { rotationZ = shown })
                    }
                }
                OutlinedTextField(value = input, onValueChange = { input = it.take(12) },
                    label = { Text(s["crop.angle"]) }, suffix = { Text("°") },
                    singleLine = true, isError = value == null && input.isNotBlank(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth())
                Slider(value = shown, onValueChange = { input = it.roundToInt().toString() },
                    valueRange = -180f..180f, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { input = angleLabel(shown - 90f) }) { Text("−90°") }
                    TextButton(onClick = { input = "0" }) { Text(s["crop.resetAngle"]) }
                    TextButton(onClick = { input = angleLabel(shown + 90f) }) { Text("+90°") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s["common.cancel"]) } },
        confirmButton = {
            Button(onClick = { value?.let(onApply) }, enabled = value != null) { Text(s["common.ok"]) }
        }
    )
}
