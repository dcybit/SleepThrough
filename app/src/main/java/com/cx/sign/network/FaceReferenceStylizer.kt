package com.cx.sign.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/** 每次人脸校验时随机生成的几何/色彩扰动参数（拆成纯数据便于离线单测）。 */
internal data class FaceVariantPlan(
    val cropRatio: Float,
    val cropShiftX: Float,
    val cropShiftY: Float,
    val rotationDeg: Float,
    val zoom: Float,
    val targetLongSide: Int,
    val contrast: Float,
    val gamma: Float,
    val brightness: Int,
    val saturation: Float,
    val luminanceGain: Float,
    val temperature: Float,
    val tint: Float,
    val fineNoise: Int,
    val coarseNoise: Int,
    val gradientX: Float,
    val gradientY: Float
)

internal object FaceVariantPlanner {
    fun random(random: Random): FaceVariantPlan = FaceVariantPlan(
        cropRatio = 0.85f + random.nextFloat() * 0.08f,
        cropShiftX = random.nextFloat() * 2f - 1f,
        cropShiftY = random.nextFloat() * 2f - 1f,
        rotationDeg = random.nextFloat() * 8f - 4f,
        zoom = 1.09f + random.nextFloat() * 0.08f,
        targetLongSide = 380 + random.nextInt(0, 141),
        contrast = 0.92f + random.nextFloat() * 0.18f,
        gamma = 0.93f + random.nextFloat() * 0.17f,
        brightness = random.nextInt(-8, 9),
        saturation = 0.88f + random.nextFloat() * 0.26f,
        luminanceGain = 0.96f + random.nextFloat() * 0.10f,
        temperature = (random.nextFloat() - 0.5f) * 0.14f,
        tint = (random.nextFloat() - 0.5f) * 0.10f,
        fineNoise = 4 + random.nextInt(0, 5),
        coarseNoise = 3 + random.nextInt(0, 4),
        gradientX = (random.nextFloat() - 0.5f) * 0.16f,
        gradientY = (random.nextFloat() - 0.5f) * 0.16f
    )
}

/**
 * 人脸校验图现场扰动器：
 * - 每次随机裁剪、轻微旋转/缩放、重采样；
 * - 随机调整对比度/伽马/亮度/饱和度/色温并叠加细粒度与粗粒度噪声、渐变光照；
 * - 重新编码为 ≤40KB 的 JPEG。
 *
 * 避免每次人脸校验都上传内容几乎相同的图片触发学习通“重复使用相似人脸照片”的环境异常；
 * 全程内存处理，不落盘、不打印人脸内容。
 */
internal object FaceReferenceStylizer {
    const val TARGET_BYTES = 40 * 1024
    private const val MAX_SOURCE_SIDE = 640
    private const val MIN_TARGET_SIDE = 280
    private val QUALITY_STEPS = intArrayOf(72, 60, 48, 38)

    fun prepare(raw: ByteArray): ByteArray? {
        if (raw.isEmpty()) return null
        val source = decodeOriented(raw) ?: return null
        var work: Bitmap? = null
        var stylized: Bitmap? = null
        try {
            val random = Random.Default
            val plan = FaceVariantPlanner.random(random)
            val cropped = renderVariant(source, plan) ?: return null
            work = cropped
            val styled = stylizePixels(cropped, plan, random) ?: return null
            stylized = styled
            var current = styled
            var side = max(current.width, current.height)
            var fallbackBest: ByteArray? = null
            while (true) {
                for (q in QUALITY_STEPS) {
                    val bytes = encodeJpeg(current, q) ?: continue
                    if (fallbackBest == null || bytes.size < fallbackBest.size) fallbackBest = bytes
                    if (bytes.size <= TARGET_BYTES) return bytes
                }
                if (side <= MIN_TARGET_SIDE) break
                val nextSide = max(MIN_TARGET_SIDE, (side * 0.85f).toInt())
                if (nextSide >= side) break
                val ratio = nextSide.toFloat() / max(current.width, current.height)
                val nw = (current.width * ratio).toInt().coerceAtLeast(1)
                val nh = (current.height * ratio).toInt().coerceAtLeast(1)
                val next = runCatching { Bitmap.createScaledBitmap(current, nw, nh, true) }.getOrNull() ?: break
                if (next !== current) {
                    current = next
                    work = next
                }
                side = max(current.width, current.height)
            }
            return fallbackBest
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { stylized?.recycle() }
            runCatching { work?.recycle() }
            runCatching { source.recycle() }
        }
    }

    private fun decodeOriented(raw: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (max(w, h) / (sample * 2) >= MAX_SOURCE_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return null
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(raw))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        if (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
            return decoded
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return decoded
        }
        val oriented = runCatching {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        }.getOrNull()
        if (oriented != null && oriented !== decoded) {
            runCatching { decoded.recycle() }
            return oriented
        }
        return decoded
    }

    private fun renderVariant(source: Bitmap, plan: FaceVariantPlan): Bitmap? = runCatching {
        val sw = source.width.toFloat()
        val sh = source.height.toFloat()
        val cropW = (sw * plan.cropRatio).coerceAtLeast(1f)
        val cropH = (sh * plan.cropRatio).coerceAtLeast(1f)
        val marginX = sw - cropW
        val marginY = sh - cropH
        val left = (marginX / 2f + plan.cropShiftX * marginX * 0.35f).coerceIn(0f, marginX)
        val top = (marginY / 2f + plan.cropShiftY * marginY * 0.35f).coerceIn(0f, marginY)
        val longSide = max(cropW, cropH)
        val targetSide = plan.targetLongSide.coerceAtMost(longSide.toInt().coerceAtLeast(1))
        val scale = targetSide / longSide
        val outW = (cropW * scale).toInt().coerceAtLeast(1)
        val outH = (cropH * scale).toInt().coerceAtLeast(1)

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        canvas.save()
        canvas.translate(outW / 2f, outH / 2f)
        canvas.rotate(plan.rotationDeg)
        canvas.scale(plan.zoom, plan.zoom)
        canvas.translate(-outW / 2f, -outH / 2f)
        canvas.drawBitmap(
            source,
            Rect(
                left.toInt().coerceIn(0, source.width - 1),
                top.toInt().coerceIn(0, source.height - 1),
                (left + cropW).toInt().coerceIn(1, source.width),
                (top + cropH).toInt().coerceIn(1, source.height)
            ),
            Rect(0, 0, outW, outH),
            paint
        )
        canvas.restore()
        output
    }.getOrNull()

    private fun stylizePixels(src: Bitmap, plan: FaceVariantPlan, random: Random): Bitmap? = runCatching {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)

        fun buildLut(gain: Float): IntArray = IntArray(256) { value ->
            val normalized = ((value / 255f - 0.5f) * plan.contrast + 0.5f + plan.brightness / 255f)
                .coerceIn(0f, 1f)
            (normalized.pow(plan.gamma) * gain * 255f).roundToInt().coerceIn(0, 255)
        }
        val redLut = buildLut(plan.luminanceGain * (1f + plan.temperature))
        val greenLut = buildLut(plan.luminanceGain * (1f + plan.tint))
        val blueLut = buildLut(plan.luminanceGain * (1f - plan.temperature))

        val fineSize = 2
        val fineW = (w + fineSize - 1) / fineSize
        val fineH = (h + fineSize - 1) / fineSize
        val fineCount = fineW * fineH
        val fineLuma = IntArray(fineCount) { random.nextInt(-plan.fineNoise, plan.fineNoise + 1) }
        val fineR = IntArray(fineCount) { random.nextInt(-3, 4) }
        val fineB = IntArray(fineCount) { random.nextInt(-3, 4) }
        val coarseSize = 5
        val coarseW = (w + coarseSize - 1) / coarseSize
        val coarseH = (h + coarseSize - 1) / coarseSize
        val coarseCount = coarseW * coarseH
        val coarseLuma = IntArray(coarseCount) { random.nextInt(-plan.coarseNoise, plan.coarseNoise + 1) }
        val coarseR = IntArray(coarseCount) { random.nextInt(-2, 3) }
        val coarseB = IntArray(coarseCount) { random.nextInt(-2, 3) }
        val centerX = (w - 1) / 2f
        val centerY = (h - 1) / 2f
        val maxDist = (centerX * centerX + centerY * centerY).coerceAtLeast(1f)
        val radialGain = -0.10f + random.nextFloat() * 0.16f

        for (row in 0 until h) {
            val rowOffset = row * w
            val fineRow = (row / fineSize) * fineW
            val coarseRow = (row / coarseSize) * coarseW
            val dy = row - centerY
            val normRow = if (centerY > 0f) dy / centerY else 0f
            for (col in 0 until w) {
                val p = pixels[rowOffset + col]
                val dx = col - centerX
                val normCol = if (centerX > 0f) dx / centerX else 0f
                val fi = fineRow + col / fineSize
                val ci = coarseRow + col / coarseSize
                val r0 = redLut[(p ushr 16) and 0xFF]
                val g0 = greenLut[(p ushr 8) and 0xFF]
                val b0 = blueLut[p and 0xFF]
                val luma = (r0 + g0 + b0) / 3f
                val sr = luma + (r0 - luma) * plan.saturation
                val sg = luma + (g0 - luma) * plan.saturation
                val sb = luma + (b0 - luma) * plan.saturation
                val distRatio = (dx * dx + dy * dy) / maxDist
                val illum = (1f + plan.gradientX * normCol + plan.gradientY * normRow) *
                    (1f + radialGain * distRatio)
                val noise = fineLuma[fi] + coarseLuma[ci]
                val r = (sr * illum + noise + fineR[fi] + coarseR[ci]).roundToInt().coerceIn(0, 255)
                val g = (sg * illum + noise).roundToInt().coerceIn(0, 255)
                val b = (sb * illum + noise + fineB[fi] + coarseB[ci]).roundToInt().coerceIn(0, 255)
                out[rowOffset + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }.getOrNull()

    private fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray? = runCatching {
        val out = ByteArrayOutputStream()
        if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray().takeIf { it.isNotEmpty() }
        else null
    }.getOrNull()
}