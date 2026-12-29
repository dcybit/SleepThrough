package com.cx.sign.network

import com.cx.sign.CxApp
import com.cx.sign.data.GalleryImageCompressor
import java.io.Closeable
import java.io.File

/**
 * 签到照片上传前的统一入口：确保送进扰动器和云盘的是尺寸、方向、格式和体积都合规的小图。
 *
 * 本地图库在导入/启动迁移时已经压缩到 <50KB、最长边 <=1280；这里再做一次轻量校验，
 * 既避免每次上传重复解码压缩，也能兜住历史配置、旧版本本地路径或异常图片绕过图库压缩的情况。
 * 需要重压缩时只在临时文件上处理，不改动图库原图。
 */
internal object SignPhotoUploadCompressor {
    const val MAX_UPLOAD_BYTES = GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES
    private const val MAX_SOURCE_BYTES = 8L * 1024L * 1024L

    class Prepared internal constructor(
        val file: File,
        val temporary: Boolean,
        val originalBytes: Long
    ) : Closeable {
        override fun close() {
            if (temporary) runCatching { file.delete() }
        }
    }

    fun prepare(source: File): Prepared {
        if (!source.exists() || source.length() <= 0L) {
            throw SignException(SignResult.NEED_PHOTO, "待上传照片文件不存在或为空，请重新选择照片")
        }
        val originalBytes = source.length()
        if (originalBytes > MAX_SOURCE_BYTES) {
            throw SignException(
                SignResult.NEED_PHOTO,
                "照片文件过大（${originalBytes / 1024L} KB，上限 8 MB），请重新选择照片"
            )
        }
        if (GalleryImageCompressor.isReadyForUpload(source, MAX_UPLOAD_BYTES)) {
            return Prepared(source, temporary = false, originalBytes = originalBytes)
        }
        val tempDir = source.parentFile?.takeIf { it.isDirectory && it.canWrite() }
            ?: CxApp.instance.cacheDir
        val temp = try {
            File.createTempFile("sign_upload_", ".jpg", tempDir)
        } catch (e: Exception) {
            throw SignException(SignResult.NEED_PHOTO, "无法创建照片压缩临时文件：${e.message ?: "存储不可用"}")
        }
        val compressed = runCatching {
            GalleryImageCompressor.compressToFile(source, temp, MAX_UPLOAD_BYTES)
        }.getOrDefault(false)
        val size = temp.length()
        if (!compressed || size <= 0L || size >= MAX_UPLOAD_BYTES) {
            runCatching { temp.delete() }
            throw SignException(SignResult.NEED_PHOTO, "照片压缩失败，请重新从本地图库选择照片")
        }
        return Prepared(temp, temporary = true, originalBytes = originalBytes)
    }
}
