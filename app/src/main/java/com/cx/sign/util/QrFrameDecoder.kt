package com.cx.sign.util

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * 本地二维码解码核心（纯亮度帧，不依赖 Android 组件，方便单测）。
 *
 * 识别顺序：中央取景区域优先，再尝试整帧；每个区域依次尝试
 * HybridBinarizer（局部阈值）、GlobalHistogramBinarizer（全局阈值）以及反色后的两种二值化，
 * 以兼顾低对比度、强反光、深色模式反色二维码和远距离小二维码。
 */
object QrFrameDecoder {

    data class LumaFrame(val data: ByteArray, val width: Int, val height: Int)

    private val QR_HINTS: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
    )

    /** 后置摄像头 YUV plane 亮度帧（传感器横向方向）→ 按 sensorOrientation 摆正后识别。 */
    fun decodeYuvFrame(
        luminance: ByteArray,
        width: Int,
        height: Int,
        sensorOrientation: Int
    ): String? {
        if (luminance.size < width * height || width <= 0 || height <= 0) return null
        val upright = rotate(LumaFrame(luminance, width, height), sensorOrientation)
        return decode(upright, preferCenter = true)
    }

    /** 从 ARGB 像素（相册/剪贴板图片）提取亮度并识别，自动尝试四个方向。 */
    fun decodeArgbPixels(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null
        val luma = ByteArray(width * height)
        for (i in luma.indices) {
            val p = pixels[i]
            val alpha = (p ushr 24) and 0xFF
            if (alpha == 0) {
                luma[i] = 255.toByte()
            } else {
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                luma[i] = ((r * 77 + g * 150 + b * 29) ushr 8).toByte()
            }
        }
        val base = LumaFrame(luma, width, height)
        for (degrees in intArrayOf(0, 90, 180, 270)) {
            val frame = if (degrees == 0) base else rotate(base, degrees)
            val text = decode(frame, preferCenter = false)
            if (text != null) return text
        }
        return null
    }

    /**
     * 识别一帧。
     * [preferCenter] 用于相机实时帧：先扫取景框附近区域，减少无效计算并更容易命中屏幕上的二维码；
     * 未命中时回退整帧（跳过较少见的整帧反色+全局阈值组合以控制空帧耗时），
     * QR 2D 定位图案本身不依赖旋转方向，倒置或侧放也由 ZXing 内部处理。
     */
    fun decode(frame: LumaFrame, preferCenter: Boolean = false): String? {
        if (frame.width <= 0 || frame.height <= 0 || frame.data.size < frame.width * frame.height) return null
        if (preferCenter) {
            centerCrop(frame, 0.88f, 0.72f)?.let { roi ->
                decodeVariants(roi)?.let { return it }
            }
            decodeVariants(frame, includeGlobalInverted = false)?.let { return it }
            return null
        }
        decodeVariants(frame)?.let { return it }
        centerCrop(frame, 0.88f, 0.72f)?.let { roi ->
            decodeVariants(roi)?.let { return it }
        }
        return null
    }

    private fun decodeVariants(frame: LumaFrame, includeGlobalInverted: Boolean = true): String? {
        // 1. 局部阈值：光照不均匀、屏幕反光时更稳
        decodeSingle(frame, invert = false, global = false)?.let { return it }
        // 2. 全局阈值：低对比度、整块高亮/偏灰的屏幕二维码更稳
        decodeSingle(frame, invert = false, global = true)?.let { return it }
        // 3. 反色 + 局部阈值：深色模式或白底黑码反色
        decodeSingle(frame, invert = true, global = false)?.let { return it }
        if (includeGlobalInverted) {
            decodeSingle(frame, invert = true, global = true)?.let { return it }
        }
        return null
    }

    private fun decodeSingle(frame: LumaFrame, invert: Boolean, global: Boolean): String? {
        val data = if (invert) {
            ByteArray(frame.width * frame.height) { i -> (255 - (frame.data[i].toInt() and 0xFF)).toByte() }
        } else frame.data
        val source = PlanarYUVLuminanceSource(
            data, frame.width, frame.height, 0, 0, frame.width, frame.height, false
        )
        val binary = BinaryBitmap(
            if (global) GlobalHistogramBinarizer(source) else HybridBinarizer(source)
        )
        return try {
            QRCodeReader().decode(binary, QR_HINTS).text?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /** 顺时针旋转亮度帧 90/180/270 度；0 的倍数返回原帧，避免多余拷贝。 */
    fun rotate(frame: LumaFrame, degrees: Int): LumaFrame {
        val w = frame.width
        val h = frame.height
        val src = frame.data
        return when (((degrees % 360) + 360) % 360) {
            90 -> {
                val out = ByteArray(w * h)
                for (y in 0 until h) {
                    val row = y * w
                    for (x in 0 until w) {
                        out[x * h + (h - 1 - y)] = src[row + x]
                    }
                }
                LumaFrame(out, h, w)
            }
            180 -> {
                val out = ByteArray(w * h)
                for (i in 0 until w * h) out[w * h - 1 - i] = src[i]
                LumaFrame(out, w, h)
            }
            270 -> {
                val out = ByteArray(w * h)
                for (y in 0 until h) {
                    val row = y * w
                    for (x in 0 until w) {
                        out[(w - 1 - x) * h + y] = src[row + x]
                    }
                }
                LumaFrame(out, h, w)
            }
            else -> frame
        }
    }

    private fun centerCrop(frame: LumaFrame, widthRatio: Float, heightRatio: Float): LumaFrame? {
        val srcW = frame.width
        val srcH = frame.height
        val cropW = (srcW * widthRatio).toInt().coerceIn(1, srcW)
        val cropH = (srcH * heightRatio).toInt().coerceIn(1, srcH)
        val left = (srcW - cropW) / 2
        val top = (srcH - cropH) / 2
        val out = ByteArray(cropW * cropH)
        for (y in 0 until cropH) {
            System.arraycopy(frame.data, (top + y) * srcW + left, out, y * cropW, cropW)
        }
        return LumaFrame(out, cropW, cropH)
    }
}
