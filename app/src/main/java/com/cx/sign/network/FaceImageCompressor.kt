package com.cx.sign.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * 人脸签到校验图压缩器。
 *
 * 服务端做人脸 1:1 相似度比对只需要能保留五官特征的小图；旧的「最长边 1080 / JPEG 84」
 * 输出常见仍有 80~250KB，而每次人脸校验都会在云盘新增一份文件。这里在保证五官清晰的前提下
 * 自适应压低体积：
 * - 最长边不超过 [MAX_LONG_SIDE]（仍远大于通用人脸模型 112~160px 的输入尺寸）；
 * - 依次尝试 JPEG 质量 [QUALITY_STEPS]，仍超过 [TARGET_BYTES] 才按 0.85 缩小分辨率；
 * - 最低保留 [MIN_LONG_SIDE] 最长边，之后取体积最小的结果，避免无限压缩影响识别；
 * - 重编码前按 EXIF 方向转正，避免竖拍/横拍档案照被转倒导致比对失败；
 * - 原图已足够小（JPEG 方向正常且 ≤640px、≤40KB）或压缩结果没有更小时原样返回。
 *
 * 全程仅在内存中处理，不落盘、不打印人脸内容。
 */
internal object FaceImageCompressor {
    const val MAX_LONG_SIDE = 640
    const val MIN_LONG_SIDE = 320
    const val TARGET_BYTES = 40 * 1024
    private const val SCALE_FACTOR = 0.85f
    private val QUALITY_STEPS = intArrayOf(72, 62, 52, 42, 34)

    fun compress(raw: ByteArray): ByteArray {
        if (raw.isEmpty()) return raw
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds) }
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return raw

        val rawMaxSide = max(width, height)
        val sourceIsJpeg = raw.size >= 2 &&
            raw[0] == 0xFF.toByte() && raw[1] == 0xD8.toByte()
        val orientation = readExifOrientation(raw)
        val orientationIsNormal = orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        if (sourceIsJpeg && orientationIsNormal && rawMaxSide <= MAX_LONG_SIDE && raw.size <= TARGET_BYTES) {
            return raw
        }

        var decoded: Bitmap? = null
        var oriented: Bitmap? = null
        var work: Bitmap? = null
        try {
            val opts = BitmapFactory.Options().apply {
                // 先按 2 的幂降采样解码，避免超大档案照全尺寸解码占用内存
                inSampleSize = sampleSizeFor(rawMaxSide, MAX_LONG_SIDE)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decodedBmp = runCatching { BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) }.getOrNull()
                ?: return raw
            decoded = decodedBmp
            val orientedBmp = applyExifOrientation(decodedBmp, orientation)
            oriented = orientedBmp
            var current = scaleToMaxSide(orientedBmp, MAX_LONG_SIDE) ?: return raw
            work = current
            var side = max(current.width, current.height)
            var best: ByteArray? = null
            while (true) {
                for (quality in QUALITY_STEPS) {
                    val candidate = encodeJpeg(current, quality)
                    if (candidate == null || candidate.isEmpty()) continue
                    if (best == null || candidate.size < best.size) best = candidate
                    if (candidate.size <= TARGET_BYTES) {
                        // 非 JPEG 或带旋转方向的原图即使重编码后略大，也必须返回转正后的 JPEG，避免上传类型/方向错误
                        return if (sourceIsJpeg && orientationIsNormal && candidate.size >= raw.size) raw else candidate
                    }
                }
                if (side <= MIN_LONG_SIDE) break
                val nextSide = max(MIN_LONG_SIDE, (side * SCALE_FACTOR).toInt())
                if (nextSide >= side) break
                val next = scaleToMaxSide(current, nextSide) ?: break
                if (next !== current) {
                    val old = current
                    current = next
                    work = next
                    if (old !== orientedBmp && old !== decodedBmp) runCatching { old.recycle() }
                }
                side = max(current.width, current.height)
            }
            val compressed = best
            return if (compressed != null && compressed.isNotEmpty() &&
                (!sourceIsJpeg || !orientationIsNormal || compressed.size < raw.size)
            ) {
                compressed
            } else {
                raw
            }
        } catch (_: Exception) {
            return raw
        } finally {
            val w = work
            if (w != null && w !== oriented && w !== decoded) runCatching { w.recycle() }
            val o = oriented
            if (o != null && o !== decoded) runCatching { o.recycle() }
            runCatching { decoded?.recycle() }
        }
    }

    private fun readExifOrientation(raw: ByteArray): Int = runCatching {
        ExifInterface(ByteArrayInputStream(raw))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun sampleSizeFor(srcMaxSide: Int, targetSide: Int): Int {
        var sample = 1
        while (srcMaxSide / (sample * 2) >= targetSide) {
            sample *= 2
        }
        return sample
    }

    private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
        if (orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        ) {
            return src
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return src
        }
        return runCatching {
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        }.getOrDefault(src)
    }

    /** 将最长边缩到不超过 [maxSide]；原图不超限时返回原对象。 */
    private fun scaleToMaxSide(src: Bitmap, maxSide: Int): Bitmap? {
        val longSide = max(src.width, src.height)
        if (longSide <= maxSide) return src
        val ratio = maxSide.toFloat() / longSide
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(src, w, h, true) }.getOrNull()
    }

    private fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray? = try {
        val out = ByteArrayOutputStream()
        val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (ok) out.toByteArray() else null
    } catch (_: Exception) {
        null
    }
}