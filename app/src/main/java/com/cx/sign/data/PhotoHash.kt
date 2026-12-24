package com.cx.sign.data

import java.io.File
import java.security.MessageDigest

/** 计算本地文件 SHA-256（十六进制小写），用于照片内容去重 / 缓存校验。 */
internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}