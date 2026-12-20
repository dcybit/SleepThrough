package com.cx.sign.data

import android.content.Context
import com.baidu.mapapi.CoordType
import com.baidu.mapapi.SDKInitializer

sealed class BaiduSdkInitResult {
    data object Ok : BaiduSdkInitResult()
    data object NoApiKey : BaiduSdkInitResult()
    data object NotAgreed : BaiduSdkInitResult()
    data object ApiKeyChanged : BaiduSdkInitResult()
    data class Failed(val message: String) : BaiduSdkInitResult()
}

/**
 * 百度地图 SDK 的用户 AK 读取与延迟初始化。
 *
 * AK 由用户在软件内自行填写并加密保存在本机（[BaiduAkStore]），构建时不再注入任何 AK。
 * 合规要求：必须先征得用户对百度地图隐私说明的同意，再调用 [SDKInitializer.setAgreePrivacy]
 * 与 [SDKInitializer.setApiKey]、[SDKInitializer.initialize]；因此 **不要** 在 Application.onCreate 里初始化。
 */
object BaiduMapSdk {
    @Volatile
    private var initialized = false

    @Volatile
    private var initializedApiKey = ""

    /** 读取用户在本机保存的 AK；未配置时返回空串。 */
    fun apiKey(context: Context): String = BaiduAkStore.read(context)

    fun isInitialized(): Boolean = initialized || runCatching { SDKInitializer.isInitialized() }.getOrDefault(false)

    /**
     * 确保 SDK 已初始化。可重复调用；SDK 在一次进程内只能初始化一次，
     * 若初始化后又更换了 AK，会返回 [BaiduSdkInitResult.ApiKeyChanged]，由界面提示用户重启软件。
     */
    @Synchronized
    fun ensureInitialized(
        context: Context,
        privacyAgreed: Boolean,
        apiKey: String = apiKey(context)
    ): BaiduSdkInitResult {
        val app = context.applicationContext
        val key = BaiduAkStore.normalize(apiKey)
        if (key.isBlank()) return BaiduSdkInitResult.NoApiKey
        if (!BaiduAkStore.isValidFormat(key)) {
            return BaiduSdkInitResult.Failed("AK 格式不正确，请检查是否复制完整")
        }
        if (!privacyAgreed) return BaiduSdkInitResult.NotAgreed

        if (isInitialized()) {
            initialized = true
            return if (initializedApiKey.isNotBlank() && initializedApiKey != key) {
                BaiduSdkInitResult.ApiKeyChanged
            } else {
                BaiduSdkInitResult.Ok
            }
        }

        return try {
            SDKInitializer.setAgreePrivacy(app, true)
            // 必须在 initialize 之前设置运行时 AK；SDK 7.6.4.1 支持该公开接口。
            SDKInitializer.setApiKey(key)
            SDKInitializer.setCoordType(CoordType.BD09LL)
            SDKInitializer.setHttpsEnable(true)
            SDKInitializer.initialize(app)
            initialized = true
            initializedApiKey = key
            BaiduSdkInitResult.Ok
        } catch (t: Throwable) {
            BaiduSdkInitResult.Failed(t.message ?: "百度地图初始化失败")
        }
    }
}