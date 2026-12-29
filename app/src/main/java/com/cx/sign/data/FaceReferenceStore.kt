package com.cx.sign.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.max
import kotlin.random.Random

/**
 * 人脸校验参考照存储（按账号隔离，保存在应用私有目录 files/face_ref/<账号摘要>/）。
 *
 * 新版学习通账号完成人脸采集后，`collectionfilephotoEnc` 的 `oldObjectId` 可能为空，
 * 此时无法再下载账号档案照。这里允许用户预先从系统相册导入 1~5 张本人正脸参考照，
 * 仅保存在本机私有目录；签到时只在内存中随机挑选一张并生成校验小图上传，不提前上传云盘。
 */
class FaceReferenceStore(private val ctx: Context) {

    companion object {
        const val MAX_IMAGES = 5
        private const val MAX_IMPORT_BYTES = 30L * 1024L * 1024L
        private const val MAX_REFERENCE_SIDE = 1280
    }

    private val rootDir: File
        get() = File(ctx.filesDir, "face_ref").apply { mkdirs() }

    fun accountDir(accountKey: String): File {
        val key = accountKey.trim().ifBlank { "default" }
        return File(rootDir, md5Hex(key))
    }

    fun list(accountKey: String): List<File> {
        val dir = accountDir(accountKey)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && it.name.startsWith("face_") && it.name.endsWith(".jpg") }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    fun count(accountKey: String): Int = list(accountKey).size

    /** 随机取一张参考照的原始字节（内存中由调用方压缩/扰动后再上传）。 */
    fun readRandom(accountKey: String): ByteArray? {
        val files = list(accountKey)
        if (files.isEmpty()) return null
        return runCatching { files[Random.nextInt(files.size)].readBytes() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    /** 从系统相册 Uri 导入一张本人正脸参考照；已满 [MAX_IMAGES] 张或图片无法解码时返回 false。 */
    suspend fun importUri(resolver: ContentResolver, accountKey: String, uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            val dir = accountDir(accountKey)
            if (list(accountKey).size >= MAX_IMAGES) return@withContext false
            val raw = readUriLimited(resolver, uri) ?: return@withContext false
            val normalized = runCatching { normalizeToJpeg(raw) }.getOrNull() ?: return@withContext false
            return@withContext runCatching {
                dir.mkdirs()
                val file = File(dir, "face_${System.currentTimeMillis()}_${Random.nextInt(1000, 9999)}.jpg")
                file.writeBytes(normalized)
                file.exists() && file.length() > 0L
            }.getOrDefault(false)
        }

    /** 删除指定账号下的若干参考照，返回实际删除张数。 */
    fun deleteFiles(accountKey: String, files: Collection<File>): Int {
        val dir = accountDir(accountKey).canonicalFile
        var removed = 0
        for (file in files) {
            val target = runCatching { file.canonicalFile }.getOrNull() ?: continue
            if (target.parentFile != dir) continue
            if (runCatching { target.delete() }.getOrDefault(false)) removed++
        }
        return removed
    }

    /** 清除指定账号的全部参考照，返回删除张数。 */
    fun clear(accountKey: String): Int {
        val files = list(accountKey)
        files.forEach { runCatching { it.delete() } }
        return files.size
    }

    private fun readUriLimited(resolver: ContentResolver, uri: Uri): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        return try {
            resolver.openInputStream(uri)?.use { input ->
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_IMPORT_BYTES) return null
                    out.write(buffer, 0, n)
                }
            } ?: return null
            out.toByteArray().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeToJpeg(raw: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (max(w, h) / (sample * 2) >= MAX_REFERENCE_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return null
        var oriented: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(raw))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val rotated = applyExifOrientation(decoded, orientation)
            if (rotated !== decoded) oriented = rotated
            val base = oriented ?: decoded
            val longSide = max(base.width, base.height)
            val work = if (longSide > MAX_REFERENCE_SIDE) {
                val ratio = MAX_REFERENCE_SIDE.toFloat() / longSide
                val sw = (base.width * ratio).toInt().coerceAtLeast(1)
                val sh = (base.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(base, sw, sh, true).also { scaled = it }
            } else base
            val out = ByteArrayOutputStream()
            if (!work.compress(Bitmap.CompressFormat.JPEG, 88, out)) return null
            val bytes = out.toByteArray()
            bytes.takeIf { it.isNotEmpty() }
        } finally {
            runCatching { scaled?.recycle() }
            runCatching { oriented?.recycle() }
            runCatching { decoded.recycle() }
        }
    }

    private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
        if (orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        ) return src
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
        return runCatching { Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true) }
            .getOrDefault(src)
    }

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}