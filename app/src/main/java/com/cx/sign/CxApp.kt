package com.cx.sign

import android.app.Application
import com.cx.sign.data.AccountCookieStore
import com.cx.sign.data.CxDatabase
import com.cx.sign.data.DataStoreCookieStore
import com.cx.sign.data.FaceReferenceStore
import com.cx.sign.data.LocalGalleryStore
import com.cx.sign.data.SettingsStore
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.DeviceIdentity
import com.cx.sign.network.DeviceRiskGuard
import com.cx.sign.network.NetworkMonitor
import kotlinx.coroutines.runBlocking

class CxApp : Application() {
    lateinit var settings: SettingsStore
    lateinit var db: CxDatabase
    lateinit var cookieStore: DataStoreCookieStore
    lateinit var gallery: LocalGalleryStore
    lateinit var faceRefs: FaceReferenceStore

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsStore(this)
        db = CxDatabase.get(this)
        gallery = LocalGalleryStore(this)
        faceRefs = FaceReferenceStore(this)
        cookieStore = DataStoreCookieStore(settings)
        CxHttpClient.setCookieStore(cookieStore)
        DeviceIdentity.init(this, settings)
        // 当前账号 phone 的内存缓存：供网络层按账号取设备指纹 / 请求节流同步读取
        runCatching { runBlocking { settings.primeSessionCache() } }
        // 恢复上次落盘的本机风控联动保护状态（跨进程重启仍然生效）
        DeviceRiskGuard.init()
        NetworkMonitor.start()
    }

    /**
     * 为指定账号构建独立 CookieStore 的会话客户端。
     * 前台页面/图库上传等长耗时请求必须使用账号自己的客户端：切换或删除账号时，
     * 全局 DataStoreCookieStore 会被替换成其他账号的 Cookie，若请求仍在排队/执行中，
     * 会误用新账号登录态并把返回结果缓存到旧账号名下（表现为群聊列表串号、课程拉取异常）。
     */
    fun accountClient(phone: String, cookiesJson: String): CxClient {
        val key = phone.trim()
        val store = AccountCookieStore(settings, key, cookiesJson)
        return CxClient(CxHttpClient.buildClient(store, accountKey = key), accountKey = key)
    }

    companion object {
        lateinit var instance: CxApp
            private set
    }
}
