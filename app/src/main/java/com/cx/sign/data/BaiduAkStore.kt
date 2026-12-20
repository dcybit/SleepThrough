package com.cx.sign.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 用户自备百度地图 AK 的本机加密存储。
 *
 * - AK 由用户自行在百度地图开放平台创建后粘贴，不随安装包分发，也不上传服务器；
 * - 使用 Android Keystore 中的 AES-256-GCM 密钥加密后保存在应用私有 SharedPreferences；
 * - 更换签名或卸载重装后若无法解密，会安全地视为「未配置」，由用户重新填写。
 */
object BaiduAkStore {
    private const val PREFS_NAME = "cx_baidu_ak_secure"
    private const val PREF_KEY = "ak_cipher"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "cx_baidu_ak_aes"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SEPARATOR = ":"

    // 百度地图 AK 常见为 32 位十六进制字符串；这里放宽到 16~64 位字母数字，避免误拒新版格式。
    private val validFormat = Regex("^[A-Za-z0-9]{16,64}$")

    fun normalize(raw: String): String = raw.trim()

    fun isValidFormat(raw: String): Boolean = validFormat.matches(normalize(raw))

    /** 仅用于界面展示，绝不要把完整 AK 打印到日志。 */
    fun mask(raw: String): String {
        val ak = normalize(raw)
        if (ak.isBlank()) return ""
        if (ak.length <= 8) return "•".repeat(ak.length)
        return "${ak.take(4)}••••••${ak.takeLast(4)}"
    }

    fun read(context: Context): String {
        return runCatching {
            val payload = prefs(context).getString(PREF_KEY, null) ?: return ""
            val parts = payload.split(IV_SEPARATOR, limit = 2)
            if (parts.size != 2) return ""
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8).trim()
        }.getOrDefault("")
    }

    fun save(context: Context, raw: String): Boolean {
        val ak = normalize(raw)
        if (!isValidFormat(ak)) return false
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val encrypted = cipher.doFinal(ak.toByteArray(Charsets.UTF_8))
            val payload = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) +
                IV_SEPARATOR +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
            prefs(context).edit().putString(PREF_KEY, payload).apply()
            true
        }.getOrDefault(false)
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(PREF_KEY).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}