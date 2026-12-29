package com.cx.sign.network

import java.io.File
import java.util.Locale
import java.util.Random
import java.util.zip.CRC32

/** 一份为本次签到现场生成的“新鲜”上传载荷：字节已轻微扰动，避免云盘按内容/CRC 秒传回旧 objectId。 */
internal data class PreparedSignPhoto(
    val bytes: ByteArray,
    val filename: String,
    val contentType: String,
    val ext: String
)

/**
 * 学习通新版拍照签到会校验照片凭证新鲜度，直接复用旧 objectId 或重复同一份文件容易触发“签到环境异常”。
 * 这里只改临时上传副本，不改动本地图库原图：
 * - JPEG：在 SOI 后插入一个合法的 COM 注释段（随机 hex），像素完全不变；
 * - PNG：在 IEND 前插入一个合法的 tEXt 块（随机 hex）；
 * - 其他格式：在文件尾追加随机字节。
 */
internal object SignPhotoPerturber {
    private const val MAX_SIGN_PHOTO_UPLOAD_BYTES = 8L * 1024L * 1024L

    fun prepare(
        source: File,
        preferredName: String? = null,
        random: Random = Random()
    ): PreparedSignPhoto {
        if (!source.exists() || source.length() <= 0L) {
            throw SignException(SignResult.NEED_PHOTO, "待上传照片文件不存在或为空，请重新选择照片")
        }
        if (source.length() > MAX_SIGN_PHOTO_UPLOAD_BYTES) {
            throw SignException(
                SignResult.NEED_PHOTO,
                "照片文件过大（${source.length() / 1024L} KB，上限 ${MAX_SIGN_PHOTO_UPLOAD_BYTES / 1024L / 1024L} MB），请重新选择照片"
            )
        }
        val original = source.readBytes()
        val pngMagic = original.size >= 8 &&
            original[0] == 0x89.toByte() && original[1] == 0x50.toByte() &&
            original[2] == 0x4E.toByte() && original[3] == 0x47.toByte()
        val jpegMagic = original.size >= 2 &&
            original[0] == 0xFF.toByte() && original[1] == 0xD8.toByte()
        val requestedExt = (preferredName ?: source.name)
            .substringAfterLast('.', "")
            .lowercase(Locale.US)
        val ext = when {
            pngMagic -> "png"
            jpegMagic -> "jpg"
            requestedExt == "png" -> "png"
            requestedExt == "webp" -> "webp"
            else -> "jpg"
        }
        val contentType = when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
        val mutated = when {
            jpegMagic -> insertJpegComment(original, random)
            pngMagic -> insertPngTextChunk(original, random)
            else -> appendRandomTail(original, random)
        }
        val base = (preferredName ?: source.name)
            .substringBeforeLast('.', "")
            .ifBlank { "sign_photo" }
        return PreparedSignPhoto(
            bytes = mutated,
            filename = "$base.$ext",
            contentType = contentType,
            ext = ext
        )
    }

    private fun randomHex(random: Random, byteCount: Int = 8): String {
        val chars = "0123456789abcdef"
        val out = StringBuilder(byteCount * 2)
        repeat(byteCount) {
            val v = random.nextInt(256)
            out.append(chars[v ushr 4])
            out.append(chars[v and 0x0F])
        }
        return out.toString()
    }

    private fun insertJpegComment(src: ByteArray, random: Random): ByteArray {
        // JPEG 结构：保留原 SOI/APP0 等头部顺序，在首个 SOS（或 EOI）前插入 COM 段；
        // 这样既保持 JFIF APP0 紧跟 SOI 的要求，也不改动任何熵编码像素数据。
        val payload = "xxt-${randomHex(random)}".toByteArray(Charsets.US_ASCII)
        val len = payload.size + 2
        val segment = byteArrayOf(
            0xFF.toByte(), 0xFE.toByte(),
            ((len ushr 8) and 0xFF).toByte(),
            (len and 0xFF).toByte()
        ) + payload
        val insertAt = findJpegInsertOffset(src)
        return insertBytes(src, insertAt, segment)
    }

    /** 查找首个 SOS/EOI 标记之前的插入点；解析失败时退回 SOI 后。 */
    private fun findJpegInsertOffset(src: ByteArray): Int {
        if (src.size < 4) return 2
        var pos = 2
        var insertAt = 2
        while (pos + 1 < src.size) {
            val segmentStart = pos
            if ((src[pos].toInt() and 0xFF) != 0xFF) return 2
            var markerPos = pos + 1
            while (markerPos < src.size && (src[markerPos].toInt() and 0xFF) == 0xFF) markerPos++
            if (markerPos >= src.size) return insertAt
            val marker = src[markerPos].toInt() and 0xFF
            // SOS(DA) / EOI(D9)：图像头结束，COM 应插在此标记之前
            if (marker == 0xDA || marker == 0xD9) return segmentStart
            // TEM(01) 与 RST0~RST7(D0~D7) 无长度字段
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                pos = markerPos + 1
                insertAt = pos
                continue
            }
            if (markerPos + 2 >= src.size) return 2
            val len = ((src[markerPos + 1].toInt() and 0xFF) shl 8) or
                (src[markerPos + 2].toInt() and 0xFF)
            if (len < 2) return 2
            val next = markerPos + 1 + len
            if (next <= segmentStart || next > src.size) return 2
            pos = next
            insertAt = next
        }
        return insertAt
    }

    private fun insertPngTextChunk(src: ByteArray, random: Random): ByteArray {
        // PNG 每个块：长度(4) + 类型(4) + 数据 + CRC32(类型+数据)，插在 IEND 前
        val chunkStart = findPngIendChunkStart(src)
        val payload = "Comment\u0000xxt-${randomHex(random)}".toByteArray(Charsets.US_ASCII)
        if (chunkStart < 8) return appendRandomTail(src, random)
        val type = "tEXt".toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(type)
            update(payload)
        }.value
        val chunk = ByteArray(4 + 4 + payload.size + 4)
        fun putInt(offset: Int, v: Int) {
            chunk[offset] = ((v ushr 24) and 0xFF).toByte()
            chunk[offset + 1] = ((v ushr 16) and 0xFF).toByte()
            chunk[offset + 2] = ((v ushr 8) and 0xFF).toByte()
            chunk[offset + 3] = (v and 0xFF).toByte()
        }
        putInt(0, payload.size)
        System.arraycopy(type, 0, chunk, 4, 4)
        System.arraycopy(payload, 0, chunk, 8, payload.size)
        putInt(8 + payload.size, crc.toInt())
        return insertBytes(src, chunkStart, chunk)
    }

    /** 按 PNG 块结构顺序解析，返回 IEND 块起点（长度字段所在位置），避免在 IDAT 数据里误匹配。 */
    private fun findPngIendChunkStart(src: ByteArray): Int {
        if (src.size < 8 + 12) return -1
        var pos = 8
        while (pos + 12 <= src.size) {
            val len = ((src[pos].toInt() and 0xFF) shl 24) or
                ((src[pos + 1].toInt() and 0xFF) shl 16) or
                ((src[pos + 2].toInt() and 0xFF) shl 8) or
                (src[pos + 3].toInt() and 0xFF)
            if (len < 0) return -1
            val next = pos.toLong() + 12L + len.toLong()
            if (next > src.size) return -1
            val type = String(src, pos + 4, 4, Charsets.US_ASCII)
            if (type == "IEND") return if (len == 0) pos else -1
            pos = next.toInt()
        }
        return -1
    }

    private fun insertBytes(src: ByteArray, offset: Int, inserted: ByteArray): ByteArray {
        val safeOffset = offset.coerceIn(0, src.size)
        val out = ByteArray(src.size + inserted.size)
        System.arraycopy(src, 0, out, 0, safeOffset)
        System.arraycopy(inserted, 0, out, safeOffset, inserted.size)
        System.arraycopy(src, safeOffset, out, safeOffset + inserted.size, src.size - safeOffset)
        return out
    }

    private fun appendRandomTail(src: ByteArray, random: Random): ByteArray {
        val tail = ByteArray(8) { random.nextInt(256).toByte() }
        return src + tail
    }
}