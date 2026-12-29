package com.cx.sign.network

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.webkit.WebSettings
import com.cx.sign.CxApp
import com.cx.sign.data.SettingsStore
import kotlinx.coroutines.runBlocking
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 设备指纹统一出口（一账号一设备档案）：
 *
 * - **未登录上下文 / 设备主账号（账号列表首个账号）**：使用「真机档案」——由本机 Android ID 确定性派生的稳定
 *   deviceId / OAID / deviceCode，并配合本机真实 WebView UA（缺省时按机型/系统版本拼装）+ 学习通 7.0.6 官方 UA 后缀。
 * - **其余已登录账号（包括被提升为“主账号”的账号）**：按手机号做 HMAC-SHA256 派生独立的
 *   deviceId / OAID / deviceCode 与 UA 后缀，与设备主账号及其他账号互不相同。
 *   这样同一台手机上的多个主账号（均可开启自动化）也不会被服务端识别为「同一设备」，
 *   避免多账号签到同一活动时触发「同一设备不允许重复签到」。
 * - 同一账号重启 / 清账号 / 重新登录后派生结果不变，不会出现「同一账号设备频繁变化」的可疑特征。
 * - 整条请求链路的设备标识（App/WebView UA 后缀 uniqueId、位置鉴权 cdid/device_id/oaid、签到表单 deviceCode）
 *   全部取自同一份账号档案，严格自洽。
 */
object DeviceIdentity {
    // 对齐官方学习通 7.1.0(12181143, agentCode 343) 的 UA 与设备信息 JSON 共用常量；
    // 升级后如官方抓包显示 agentCode/构建号变化，只需同步这一组常量
    const val APP_VER = "7.1.0"
    const val STUDY_UA_VERSION = "ChaoXingStudy_3_7.1.0_android_phone_12181143_343"
    private const val FALLBACK_CHROME_VERSION = "83.0.4103.106"
    private const val DEVICE_CODE_KEY = "QrCbNY@MuK1X8HGw"

    /** 学习通 UA schild 算法盐值（官方客户端内置常量，仅用于生成 UA 校验串）。 */
    const val UA_SALT = "ipL\$TkeiEmfy1gTXb2XHrdLN0a@7c^vu"

    @Volatile private var legacyDeviceId: String = ""
    @Volatile private var fingerprintSecret: ByteArray = ByteArray(0)
    @Volatile private var realSeed: String = ""
    @Volatile private var cachedRealProfile: AccountFingerprint? = null
    @Volatile private var cachedResolution: String = "1080*2240"
    @Volatile private var cachedDpi: String = "440"
    @Volatile private var systemWebUa: String = ""

    private val profileCache = ConcurrentHashMap<String, AccountFingerprint>()

    /** 单个账号的设备指纹（各字段之间保持自洽）。isRealDevice = true 表示共用真机档案。 */
    data class AccountFingerprint(
        val key: String,
        val deviceId: String,
        val deviceCode: String,
        val oaid: String,
        val appUaSuffix: String,
        val appUa: String,
        val webViewUa: String,
        val isRealDevice: Boolean
    )

    /** 在 Application.onCreate 中调用一次：加载/生成持久化设备秘密，并快照屏幕参数与系统 WebView UA。 */
    fun init(context: Context, settings: SettingsStore) {
        if (legacyDeviceId.isBlank()) {
            val (id, secret) = runBlocking {
                settings.ensureDeviceId() to settings.ensureFingerprintSecret()
            }
            legacyDeviceId = id
            fingerprintSecret = hexToBytes(secret)
        }
        if (realSeed.isBlank()) {
            val androidId = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull().orEmpty().trim().lowercase()
            realSeed = androidId.ifBlank { legacyDeviceId }
            cachedRealProfile = null
        }
        if (systemWebUa.isBlank()) {
            systemWebUa = runCatching { WebSettings.getDefaultUserAgent(context) }
                .getOrNull().orEmpty().trim()
        }
        runCatching {
            val dm = context.resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                cachedResolution = "${dm.widthPixels}*${dm.heightPixels}"
            }
            if (dm.densityDpi > 0) cachedDpi = dm.densityDpi.toString()
        }
    }

    /** 当前登录账号 phone 的同步缓存；未登录返回空串。 */
    fun currentAccountKey(): String =
        runCatching { CxApp.instance.settings.currentPhoneCache }.getOrDefault("")

    /**
     * 取指定账号的设备指纹：
     * - accountKey 为空（未登录）或为设备主账号（账号列表首个账号）：真机档案；
     * - 其他已登录账号（无论主账号 / 副账号）：按账号 HMAC 派生的独立虚拟设备档案。
     *
     * 注意：不能把所有“主账号”都映射到真机档案，否则同一设备上的多个主账号（均允许开启自动化）
     * 会共享同一 deviceId/deviceCode/OAID/UA，服务端会判定「同一设备不允许重复签到」。
     */
    fun profileFor(accountKey: String?): AccountFingerprint {
        val key = accountKey?.trim().orEmpty()
        if (key.isEmpty() || isDeviceOwner(key)) return realProfile()
        profileCache[key]?.let { return it }
        val deviceId = hmacHex("cx-device-id-v1", key).take(32)
        val oaid = uuidFromHex(hmacHex("cx-oaid-v1", key).take(32))
        val profile = buildProfile(key = key, deviceId = deviceId, oaid = oaid, isReal = false)
        return profileCache.putIfAbsent(key, profile) ?: profile
    }

    private fun isDeviceOwner(key: String): Boolean =
        runCatching { CxApp.instance.settings.isDeviceOwnerCached(key) }.getOrDefault(false)

    /** 账号角色变化后清除该账号缓存（设备档案按手机号派生，角色变化不影响派生结果）。 */
    fun invalidateProfile(accountKey: String) {
        val key = accountKey.trim()
        if (key.isNotEmpty()) profileCache.remove(key)
    }

    /** 真机档案：deviceId / oaid 从 Android ID 确定性派生，设备主账号与登录前请求共用。 */
    private fun realProfile(): AccountFingerprint {
        cachedRealProfile?.let { return it }
        val seed = realSeed.ifBlank { legacyDeviceId }.ifBlank {
            UUID.randomUUID().toString().replace("-", "").also { legacyDeviceId = it }
        }
        val deviceId = md5Hex("cx-real-device-v1|$seed").take(32)
        val oaid = uuidFromHex(md5Hex("cx-real-oaid-v1|$seed").take(32))
        val profile = buildProfile(key = "", deviceId = deviceId, oaid = oaid, isReal = true)
        cachedRealProfile = profile
        return profile
    }

    private fun buildProfile(
        key: String,
        deviceId: String,
        oaid: String,
        isReal: Boolean
    ): AccountFingerprint {
        val suffix = "(device:$deviceModel) Language/zh_CN com.chaoxing.mobile/$STUDY_UA_VERSION (@Kalimdor)_$deviceId"
        val schild = md5Hex("(schild:$UA_SALT) $suffix")
        val appUa = "Dalvik/2.1.0 (Linux; U; Android $androidVersion; $deviceModel Build/$buildId) " +
            "(schild:$schild) $suffix"
        val webBase = systemWebUa.ifBlank {
            "Mozilla/5.0 (Linux; Android $androidVersion; $deviceModel Build/$buildId; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/$FALLBACK_CHROME_VERSION " +
                "Mobile Safari/537.36"
        }
        val webUa = "$webBase (schild:$schild) $suffix"
        return AccountFingerprint(
            key = key,
            deviceId = deviceId,
            deviceCode = aesDeviceCode(deviceId),
            oaid = oaid,
            appUaSuffix = suffix,
            appUa = appUa,
            webViewUa = webUa,
            isRealDevice = isReal
        )
    }

    val deviceModel: String get() = orFallback(Build.MODEL, "Android")
    val androidVersion: String get() = orFallback(Build.VERSION.RELEASE, "13")
    val buildId: String get() = orFallback(Build.ID, "TQ3A.230805.001")
    val board: String get() = orFallback(Build.BOARD, "unknown")
    val brand: String get() = orFallback(Build.BRAND, "Android")
    val hardware: String get() = orFallback(Build.HARDWARE, "unknown")
    val cpuAr: String
        get() = runCatching { Build.SUPPORTED_ABIS?.filter { it.isNotBlank() }?.joinToString(",") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: "arm64-v8a,armeabi-v7a,armeabi"
    val resolution: String get() = cachedResolution
    val dpi: String get() = cachedDpi

    /** 当前账号（或真机档案）的 WebView UA；保留属性以兼容旧调用点。 */
    val webViewUa: String get() = profileFor(currentAccountKey()).webViewUa

    /** 学习通客户端同款 deviceCode：对 deviceId 做 AES/ECB/PKCS5Padding 后 Base64。 */
    private fun aesDeviceCode(deviceId: String): String = runCatching {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(DEVICE_CODE_KEY.toByteArray(Charsets.UTF_8), "AES")
        )
        Base64.encodeToString(cipher.doFinal(deviceId.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }.getOrElse { "" }

    /** HMAC-SHA256(账号派生密钥, purpose|accountKey) 的十六进制串（仅副账号使用）。 */
    private fun hmacHex(purpose: String, accountKey: String): String {
        val secret = fingerprintSecret
        val keyBytes = if (secret.isNotEmpty()) secret else legacyDeviceId.toByteArray(Charsets.UTF_8)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        return mac.doFinal("$purpose|$accountKey".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        if (clean.length < 2 || clean.length % 2 != 0) return clean.toByteArray(Charsets.UTF_8)
        return runCatching {
            ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }.getOrElse { clean.toByteArray(Charsets.UTF_8) }
    }

    /** 把 32 位十六进制串装成标准 UUID 字符串形态（OAID 常见格式），并带上 v4 版本位。 */
    private fun uuidFromHex(hex32: String): String {
        val chars = hex32.padEnd(32, '0').take(32).toCharArray()
        chars[12] = '4'
        chars[16] = "89ab"[(chars[16].digitToIntOrNull(16) ?: 0) and 3]
        val s = String(chars)
        return "${s.substring(0, 8)}-${s.substring(8, 12)}-${s.substring(12, 16)}-" +
            "${s.substring(16, 20)}-${s.substring(20, 32)}"
    }

    private fun orFallback(value: String?, fallback: String): String =
        value?.takeIf { it.isNotBlank() } ?: fallback
}