package com.zsz.studyassistant.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

internal fun normalizeRotation(degrees: Float): Float {
    require(degrees.isFinite())
    val wrapped = degrees % 360f
    return (if (wrapped < 0f) wrapped + 360f else abs(wrapped)).let { if (it == 360f) 0f else it }
}

internal fun rotatedImageExtent(width: Int, height: Int, degrees: Float): Pair<Double, Double> {
    val angle = Math.toRadians(degrees.toDouble())
    val c = abs(cos(angle))
    val s = abs(sin(angle))
    return (width * c + height * s) to (width * s + height * c)
}

/** One oriented, bounded software decode for crop preview, detection and whole-image submission. */
object CaptureImage {
    internal data class Oriented(val bitmap: Bitmap, val scale: Float)

    fun decode(path: String, maxDim: Int = 4096, rotationDegrees: Float = 0f): Bitmap =
        decodeOriented(path, maxDim, rotationDegrees).bitmap

    internal fun decodeOriented(path: String, maxDim: Int = 4096, rotationDegrees: Float = 0f): Oriented {
        require(maxDim > 0)
        val degrees = normalizeRotation(rotationDegrees)
        val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = minOf(1.0, maxDim.toDouble() / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize(
                (info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1)
            )
        }
        if (degrees == 0f) return Oriented(source, 1f)
        try {
            if (degrees % 90f == 0f) {
                val matrix = android.graphics.Matrix().apply { postRotate(degrees) }
                return Oriented(Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, false), 1f)
            }
            val (width, height) = rotatedImageExtent(source.width, source.height, degrees)
            val scale = minOf(1.0, maxDim / maxOf(width, height))
            val bitmap = Bitmap.createBitmap(ceil(width * scale).toInt().coerceIn(1, maxDim),
                ceil(height * scale).toInt().coerceIn(1, maxDim), Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                drawColor(android.graphics.Color.WHITE)
                translate(bitmap.width / 2f, bitmap.height / 2f)
                scale(scale.toFloat(), scale.toFloat())
                rotate(degrees)
                val halfWidth = source.width / 2f
                val halfHeight = source.height / 2f
                drawBitmap(source, null, RectF(-halfWidth, -halfHeight, halfWidth, halfHeight), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            return Oriented(bitmap, scale.toFloat())
        } finally { source.recycle() }
    }

    fun wholeJpeg(path: String, rotationDegrees: Float = 0f): ByteArray {
        val bitmap = decode(path, rotationDegrees = rotationDegrees)
        return try {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
    }
}
