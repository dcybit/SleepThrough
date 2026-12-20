package com.cx.sign.network

import android.content.Context
import android.os.Build
import android.util.Base64
import com.cx.sign.data.SettingsStore
import kotlinx.coroutines.runBlocking
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * 设备指纹统一出口：
 * - deviceId 首次启动生成并持久化到 DataStore，之后重启/清账号都复用同一个值；
 * - deviceCode 由稳定的 deviceId 加密得到，不再每次请求随机 UUID；
 * - WebView UA、App UA、位置鉴权设备信息统一取自同一份设备档案（真实 Build 机型 + 同一客户端版本），
 *   避免同一账号出现多套机型/系统版本/客户端版本等前后不一致的指纹。
 */
object DeviceIdentity {
    const val APP_VER = "6.7.4"
    const val STUDY_UA_VERSION = "ChaoXingStudy_3_6.7.4_android_phone_10940_314"
    private const val CHROME_VERSION = "83.0.4103.106"
    private const val DEVICE_CODE_KEY = "QrCbNY@MuK1X8HGw"

    @Volatile private var cachedDeviceId: String? = null
    @Volatile private var cachedDeviceCode: String? = null
    @Volatile private var cachedResolution: String = "1080*2240"
    @Volatile private var cachedDpi: String = "440"

    /** 在 Application.onCreate 中调用一次：加载/生成持久化 deviceId，并快照屏幕参数。 */
    fun init(context: Context, settings: SettingsStore) {
        if (cachedDeviceId.isNullOrBlank()) {
            cachedDeviceId = runBlocking { settings.ensureDeviceId() }
        }
        runCatching {
            val dm = context.resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                cachedResolution = "${dm.widthPixels}*${dm.heightPixels}"
            }
            if (dm.densityDpi > 0) cachedDpi = dm.densityDpi.toString()
        }
    }

    val deviceId: String
        get() = cachedDeviceId ?: run {
            // 理论上 init 已执行；兜底保证进程内仍保持稳定，而不是每次请求重新生成
            val id = UUID.randomUUID().toString().replace("-", "")
            cachedDeviceId = id
            id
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

    /** 学习通设备指纹 deviceCode：对稳定 deviceId 做 AES/ECB/PKCS5Padding 后 Base64，进程内缓存。 */
    val deviceCode: String
        get() = cachedDeviceCode ?: runCatching {
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(DEVICE_CODE_KEY.toByteArray(Charsets.UTF_8), "AES")
            )
            Base64.encodeToString(cipher.doFinal(deviceId.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }.getOrElse { "" }.also { cachedDeviceCode = it }

    val appUaSuffix: String
        get() = "(device:$deviceModel) Language/zh_CN com.chaoxing.mobile/$STUDY_UA_VERSION (@Kalimdor)_$deviceId"

    /** 网页接口默认 UA，与 App UA / 设备信息使用同一机型、系统版本和客户端版本。 */
    val webViewUa: String
        get() = "Mozilla/5.0 (Linux; Android $androidVersion; $deviceModel Build/$buildId; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/$CHROME_VERSION " +
            "Mobile Safari/537.36 com.chaoxing.mobile/$STUDY_UA_VERSION"

    private fun orFallback(value: String?, fallback: String): String =
        value?.takeIf { it.isNotBlank() } ?: fallback
}