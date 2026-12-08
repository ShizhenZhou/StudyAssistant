package com.zsz.studyassistant.data

/**
 * 本地「预框选」检测：把图片按**文本块**切分，找出最可能是题目的区域。
 *
 * 纯本地、毫秒级、零成本；对白底印刷题 / 作业 App 截图效果好，对斜拍手写照片一般
 * （那种场景由调用方叠加 AI 视觉结果兜底）。
 *
 * 算法：灰度化 → Otsu 自适应阈值 → 逐行暗像素投影得文本行 → 按行间空隙合并成「块」
 * → 取块内暗像素的左右边界收紧 → 归一到 0~1 相对坐标。
 */
object ImageAutoCrop {

    /** 归一化矩形（相对整张图，x/y 为左上角） */
    data class NormRect(val x: Float, val y: Float, val w: Float, val h: Float) {
        val area: Float get() = w * h
        fun touchesEdge(margin: Float = 0.012f): Boolean =
            x <= margin || y <= margin || x + w >= 1f - margin || y + h >= 1f - margin
        fun looksUnreliable(): Boolean = h > .72f || h < .055f || w < .30f
        // A long complete question or a narrow handwritten column can legitimately be tall.
        fun usableAiBox() = !touchesEdge() && w >= .12f && h >= .035f && area >= .012f && area <= .82f

        fun overlapScore(other: NormRect): Float {
            val width = (minOf(x+w, other.x+other.w) - maxOf(x, other.x)).coerceAtLeast(0f)
            val height = (minOf(y+h, other.y+other.h) - maxOf(y, other.y)).coerceAtLeast(0f)
            val intersection = width * height
            return if (intersection > 0) intersection / (area + other.area - intersection) else 0f
        }
    }

    /** 按文本块切分，返回按面积从大到小排序的归一化矩形 */
    fun detectBlocks(path: String, maxDim: Int = 600, rotationDegrees: Float = 0f): List<NormRect> {
        val bmp = runCatching { CaptureImage.decode(path, maxDim, rotationDegrees) }.getOrNull() ?: return emptyList()

        val w = bmp.width
        val h = bmp.height
        val pixels = try {
            IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
        } finally { bmp.recycle() }
        return projectBlocks(pixels, w, h)
    }

    /** Convert the private pixel buffer in place. Use light ink on predominantly dark screenshots. */
    internal fun projectBlocks(gray: IntArray, w: Int, h: Int): List<NormRect> {
        val hist = IntArray(256)
        for (i in gray.indices) {
            val c = gray[i]
            val g = ((c shr 16 and 0xFF) * 299 + (c shr 8 and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
            gray[i] = g
            hist[g]++
        }
        if (hist.count { it > 0 } < 2) return emptyList()
        if ((0..96).sumOf { hist[it] } > gray.size / 2) {
            for (i in gray.indices) gray[i] = 255 - gray[i]
            hist.reverse()
        }
        val total = gray.size
        var sum = 0.0
        for (i in 0..255) sum += i.toDouble() * hist[i]
        var sumB = 0.0
        var wB = 0
        var maxVar = 0.0
        var thr = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val v = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (v > maxVar) { maxVar = v; thr = t }
        }
        val darkThr = minOf(thr, 200)

        // ── 逐行暗像素占比 → 文本行 ──
        val rowDark = FloatArray(h)
        for (y in 0 until h) {
            var d = 0
            val base = y * w
            for (x in 0 until w) if (gray[base + x] <= darkThr) d++
            rowDark[y] = d.toFloat() / w
        }
        val lines = ArrayList<IntArray>()
        var st = -1
        for (y in 0 until h) {
            if (rowDark[y] > 0.015f) {
                if (st < 0) st = y
            } else if (st >= 0) {
                lines += intArrayOf(st, y - 1); st = -1
            }
        }
        if (st >= 0) lines += intArrayOf(st, h - 1)
        if (lines.isEmpty()) return emptyList()

        // Use typical text height so one tall diagram does not merge unrelated paragraphs.
        // （取 2.6 是为了把「题干 + 其下方选项」归到同一块；太大则整页会连成一块）
        val heights = lines.map { it[1] - it[0] + 1 }.sorted()
        val typicalLine = heights[(heights.size - 1) / 2].coerceAtLeast(3)
        val gapThr = (typicalLine * 2.2f).toInt().coerceIn(maxOf(3, h / 120), maxOf(8, h / 24))
        val blocks = ArrayList<IntArray>()
        var top = lines[0][0]
        var bottom = lines[0][1]
        for (i in 1 until lines.size) {
            val (a, b) = lines[i]
            if (a - bottom > gapThr) {
                blocks += intArrayOf(top, bottom); top = a; bottom = b
            } else bottom = b
        }
        blocks += intArrayOf(top, bottom)

        // ── 每块收紧左右边界 ──
        val out = ArrayList<NormRect>()
        for (blk in blocks) {
            val t = blk[0]
            val b = blk[1]
            var minX = w
            var maxX = -1
            for (y in t..b) {
                val base = y * w
                for (x in 0 until w) {
                    if (gray[base + x] <= darkThr) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                    }
                }
            }
            if (maxX < 0) continue
            val padX = (w * 0.012f).toInt()
            val padY = (h * 0.006f).toInt()
            val x0 = (minX - padX).coerceAtLeast(0)
            val x1 = (maxX + padX).coerceAtMost(w - 1)
            val y0 = (t - padY).coerceAtLeast(0)
            val y1 = (b + padY).coerceAtMost(h - 1)
            out += NormRect(
                x0.toFloat() / w,
                y0.toFloat() / h,
                (x1 - x0 + 1).toFloat() / w,
                (y1 - y0 + 1).toFloat() / h
            )
        }
        return out.sortedByDescending { it.area }
    }

    /**
     * 选出最像"题目"的一块。
     * 不能只看面积：状态栏/页眉/底部导航/「提交」按钮都很长很扁，面积未必小。
     * 因此按「面积 × 中段权重 × 边缘惩罚」打分：
     *  - 越靠近页面中部权重越高（题目通常在中间）
     *  - 贴上下边缘的块显著降权（状态栏、底部导航、提交按钮、页脚页码）
     */
    fun detectQuestionRect(path: String, rotationDegrees: Float = 0f): NormRect? =
        selectQuestionBlock(detectBlocks(path, rotationDegrees = rotationDegrees))

    internal fun selectQuestionBlock(blocks: List<NormRect>): NormRect? {
        if (blocks.isEmpty()) return null
        val cand = blocks.filter { it.h in 0.02f..0.90f && it.w >= 0.20f }
        if (cand.isEmpty()) return blocks.firstOrNull()
        val best = cand.maxByOrNull { score(it) } ?: return null

        // ── 向上下"吸收"紧邻的块：把题干下方的选项 / 上方的「单选题」标签一起并入 ──
        // （行间空隙比块本身还大时才会分开，所以单看一个块往往只有一行）
        var top = best.y
        var bottom = best.y + best.h
        var left = best.x
        var right = best.x + best.w
        // Attach short nearby fragments to the original block. A second full question is not
        // an option or a caption; merging outward from a growing union can swallow a whole page.
        val maxGap = (best.h * .3f).coerceIn(.018f, .045f)
        for (part in blocks) {
            if (part == best || part.h > minOf(.10f, best.h * .65f) || part.touchesEdge()) continue
            val gap = maxOf(best.y - (part.y + part.h), part.y - (best.y + best.h))
            val overlap = minOf(best.x + best.w, part.x + part.w) - maxOf(best.x, part.x)
            if (gap !in 0f..maxGap || overlap < .45f * minOf(best.w, part.w)) continue
            top = minOf(top, part.y)
            bottom = maxOf(bottom, part.y + part.h)
            left = minOf(left, part.x)
            right = maxOf(right, part.x + part.w)
        }
        // ── 向四周略微外扩：视觉更舒适，也给识别留出上下文（题号、单位、边距） ──
        // 外扩量按比例给：横向上限 2%、纵向上限 1.6%，且不低于块高的 12%（一行字的呼吸感）
        val padX = 0.02f
        val padY = maxOf(0.016f, (bottom - top) * 0.12f).coerceAtMost(0.05f)
        val l2 = (left - padX).coerceAtLeast(0f)
        val t2 = (top - padY).coerceAtLeast(0f)
        val r2 = (right + padX).coerceAtMost(1f)
        val b2 = (bottom + padY).coerceAtMost(1f)
        val padded = NormRect(
            l2,
            t2,
            (r2 - l2).coerceIn(0.05f, 1f),
            (b2 - t2).coerceIn(0.03f, 1f)
        )
        // Padding alone must not turn an otherwise valid selection into a rejected edge box.
        val content = NormRect(left, top, right - left, bottom - top)
        return if (!content.touchesEdge() && padded.touchesEdge()) content else padded
    }

    /** 像不像"题目块"：面积 × 中段权重 × 边缘惩罚（见 detectQuestionRect 注释） */
    private fun score(b: NormRect): Float {
        val centerY = b.y + b.h / 2f
        val centerScore = (1f - kotlin.math.abs(centerY - 0.5f) * 1.2f).coerceAtLeast(0.15f)
        val edgePenalty = when {
            b.y < 0.04f || b.y + b.h > 0.96f -> 0.35f   // 状态栏 / 底部导航
            b.y < 0.08f || b.y + b.h > 0.90f -> 0.70f   // 页眉 / 「提交」按钮附近
            else -> 1f
        }
        return b.area * centerScore * edgePenalty
    }
}
