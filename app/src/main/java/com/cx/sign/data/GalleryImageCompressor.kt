package com.cx.sign.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * 图库图片压缩器：保证软件本地图库内每张图片都小于 50KB。
 *
 * 背景：系统相册导入的原图常常是几 MB 的高分辨率照片；图库只用于拍照签到，过大既浪费本地空间，
 * 也会增加上传云盘耗时。这里统一采用「质量递减 → 分辨率递减」的迭代压缩，输出 JPEG（≤50KB，最长边 ≤1280）。
 * 标准 JPEG/PNG 且不超过 50KB、方向正常时保留原文件；其余情况（含非 JPEG/PNG 小图与带 EXIF 旋转的图）
 * 会重编码为正确的 JPEG 方向并校验大小。
 */
object GalleryImageCompressor {
    /** 图库单张图片的大小上限：50KB（50 * 1024 字节）。 */
    const val MAX_GALLERY_IMAGE_BYTES = 50L * 1024L

    private const val MAX_SIDE = 1280
    private const val MIN_SIDE = 200

    /** 质量从高到低尝试，确保画质尽可能好。 */
    private val QUALITY_STEPS = intArrayOf(82, 72, 62, 52, 42, 32, 22, 12)

    /**
     * 对单张图片做原地压缩：
     * - 文件不存在/为空/未超过 [maxBytes] → 原样返回；
     * - 超过 [maxBytes] → 压缩为 JPEG 并删除原文件，返回压缩后的新文件；
     * - 无法解码或压缩后仍超限 → 返回原文件（调用方需自行检查大小，例如导入时按失败处理）。
     */
    fun compressInPlace(file: File, maxBytes: Long = MAX_GALLERY_IMAGE_BYTES): File {
        if (!file.exists() || file.length() <= 0L) return file
        val ext = file.extension.lowercase()
        val supportedExt = ext == "jpg" || ext == "jpeg" || ext == "png"
        val orientation = readExifOrientation(file)
        val needsOrientationFix = orientation != ExifInterface.ORIENTATION_NORMAL &&
            orientation != ExifInterface.ORIENTATION_UNDEFINED
        val (width, height) = readImageBounds(file)
        val dimensionsOk = width > 0 && height > 0 && maxOf(width, height) <= MAX_SIDE
        // 小于 50KB、标准 JPEG/PNG、方向正常且最长边不超过 1280：直接保留原文件，避免无意义的有损压缩。
        // 非 JPEG/PNG（WebP/GIF/HEIC 等）统一归一化为 JPEG；带 EXIF 旋转方向或分辨率过大的图也需重编码。
        if (file.length() < maxBytes && supportedExt && !needsOrientationFix && dimensionsOk) return file
        val out = File(file.parentFile, file.nameWithoutExtension + ".jpg")
        val ok = compressToFile(file, out, maxBytes)
        if (!ok || !out.exists() || out.length() <= 0L || out.length() >= maxBytes) {
            if (out.exists() && out != file) runCatching { out.delete() }
            return file
        }
        if (out != file && file.exists()) runCatching { file.delete() }
        return out
    }

    /**
     * 上传前快速校验：文件必须已经是合规的小图（JPEG/PNG、真实文件头与扩展名一致、尺寸有效、
     * 最长边不超过 1280、EXIF 方向正常且小于 [maxBytes]）。返回 false 时调用方应重新压缩。
     */
    fun isReadyForUpload(file: File, maxBytes: Long = MAX_GALLERY_IMAGE_BYTES): Boolean {
        if (!file.exists() || file.length() <= 0L || file.length() >= maxBytes) return false
        val ext = file.extension.lowercase()
        if (ext != "jpg" && ext != "jpeg" && ext != "png") return false
        val head = readFileHead(file, 8) ?: return false
        val isJpeg = head.size >= 2 &&
            head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()
        val isPng = head.size >= 8 &&
            head[0] == 0x89.toByte() && head[1] == 0x50.toByte() &&
            head[2] == 0x4E.toByte() && head[3] == 0x47.toByte() &&
            head[4] == 0x0D.toByte() && head[5] == 0x0A.toByte() &&
            head[6] == 0x1A.toByte() && head[7] == 0x0A.toByte()
        val extMatches = if (ext == "png") isPng else isJpeg
        if (!extMatches) return false
        val (width, height) = readImageBounds(file)
        if (width <= 0 || height <= 0 || maxOf(width, height) > MAX_SIDE) return false
        val orientation = readExifOrientation(file)
        return orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
    }

    private fun readFileHead(file: File, count: Int): ByteArray? = runCatching {
        file.inputStream().use { input ->
            val buffer = ByteArray(count)
            var filled = 0
            while (filled < count) {
                val read = input.read(buffer, filled, count - filled)
                if (read < 0) break
                filled += read
            }
            if (filled <= 0) null else buffer.copyOf(filled)
        }
    }.getOrNull()

    private fun readImageBounds(file: File): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        return bounds.outWidth to bounds.outHeight
    }

    private fun readExifOrientation(file: File): Int = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    /** 按 EXIF Orientation 将解码后的像素转正，返回的 Bitmap 可能复用 src 或为新对象。 */
    private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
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
        }.getOrNull()?.also { if (it !== src) runCatching { src.recycle() } } ?: src
    }

    /**
     * 将 [source] 压缩写入 [target]（JPEG），使结果不超过 [maxBytes]。
     * 返回 true 表示成功写出满足大小限制的文件。
     */
    fun compressToFile(source: File, target: File, maxBytes: Long = MAX_GALLERY_IMAGE_BYTES): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(source.absolutePath, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return false
        val longest = maxOf(w, h)
        // 采样解码：先粗降到最长边不超过 1600，避免大图 OOM
        var sample = 1
        while (longest / (sample * 2) >= 1600) sample *= 2
        val decodedRaw = runCatching {
            BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull() ?: return false
        // 解码不会自动应用 EXIF 方向；转正后再缩放/重编码，避免竖拍照片被旋倒。
        val decoded = applyExifOrientation(decodedRaw, readExifOrientation(source))

        // 统一画到白底上，避免 PNG 透明区域转 JPEG 后变黑
        val base: Bitmap = try {
            val safe = Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(safe)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(decoded, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            if (decoded !== safe) decoded.recycle()
            safe
        } catch (_: Exception) {
            decoded
        }

        val baseLongest = maxOf(base.width, base.height)
        var targetSide = minOf(baseLongest, MAX_SIDE)
        var lastBytes: ByteArray? = null
        var succeeded = false
        try {
            while (targetSide >= MIN_SIDE) {
                val scaled: Bitmap = if (baseLongest <= targetSide) {
                    base
                } else {
                    val ratio = targetSide.toFloat() / baseLongest
                    val nw = (base.width * ratio).toInt().coerceAtLeast(1)
                    val nh = (base.height * ratio).toInt().coerceAtLeast(1)
                    runCatching { Bitmap.createScaledBitmap(base, nw, nh, true) }.getOrNull() ?: break
                }
                try {
                    for (quality in QUALITY_STEPS) {
                        val bos = ByteArrayOutputStream()
                        val ok = runCatching {
                            scaled.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                        }.getOrDefault(false)
                        if (!ok) continue
                        val bytes = bos.toByteArray()
                        if (bytes.isNotEmpty() && bytes.size < maxBytes) {
                            FileOutputStream(target).use { fos -> fos.write(bytes) }
                            lastBytes = bytes
                            succeeded = true
                            break
                        }
                    }
                    if (succeeded) break
                } finally {
                    if (scaled !== base) runCatching { scaled.recycle() }
                }
                targetSide = (targetSide * 0.82f).toInt()
            }
        } finally {
            runCatching { base.recycle() }
        }
        if (!succeeded) {
            // 极小概率：即使最低档也超限，写最后一次结果（调用方按大小复核会判定失败）
            lastBytes?.let { bytes ->
                runCatching { FileOutputStream(target).use { fos -> fos.write(bytes) } }
            }
        }
        return succeeded
    }
}