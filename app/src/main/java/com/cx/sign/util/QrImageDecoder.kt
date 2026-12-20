package com.cx.sign.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** 使用 ZXing 在本地识别图片中的二维码，不联网、不上传图片。 */
object QrImageDecoder {
    fun decodeUri(ctx: Context, uri: Uri): String? {
        return runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input)?.let { decodeBitmap(it) }
            }
        }.getOrNull()
    }

    fun decodeBitmap(source: Bitmap): String? {
        val maxDim = 1600
        val base = if (source.width > maxDim || source.height > maxDim) {
            val scale = maxDim.toFloat() / maxOf(source.width, source.height)
            Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1), (source.height * scale).toInt().coerceAtLeast(1), true)
        } else source

        for (rotate in intArrayOf(0, 90, 180, 270)) {
            val bmp = if (rotate == 0) base else {
                val m = Matrix()
                m.postRotate(rotate.toFloat())
                Bitmap.createBitmap(base, 0, 0, base.width, base.height, m, true)
            }
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val text = runCatching {
                val binary = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels)))
                QRCodeReader().decode(binary).text
            }.getOrNull()
            if (rotate != 0) bmp.recycle()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }
}
