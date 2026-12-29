package com.cx.sign.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri

/** 使用 ZXing 在本地识别图片中的二维码，不联网、不上传图片。 */
object QrImageDecoder {
    private const val MAX_DIM = 1600

    fun decodeUri(ctx: Context, uri: Uri): String? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sample = 1
            // 超大图先按 2 的幂降采样，避免直接解码 OOM；实际识别前再缩到 MAX_DIM 以内
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_DIM * 2) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, options)?.let { decodeBitmap(it) }
            }
        }.getOrNull()
    }

    fun decodeBitmap(source: Bitmap): String? {
        val base = if (source.width > MAX_DIM || source.height > MAX_DIM) {
            val scale = MAX_DIM.toFloat() / maxOf(source.width, source.height)
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else source
        return try {
            val w = base.width
            val h = base.height
            val pixels = IntArray(w * h)
            base.getPixels(pixels, 0, w, 0, 0, w, h)
            QrFrameDecoder.decodeArgbPixels(pixels, w, h)
        } finally {
            if (base !== source) base.recycle()
        }
    }
}