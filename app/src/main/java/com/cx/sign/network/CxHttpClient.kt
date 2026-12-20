package com.cx.sign.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import com.cx.sign.CxApp
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object CxHttpClient {
    // 与 App UA、位置鉴权设备信息保持同一套设备指纹（DeviceIdentity）
    val UA: String get() = DeviceIdentity.webViewUa

    private var _cookieStore: CookieStore? = null
    fun setCookieStore(store: CookieStore) { _cookieStore = store }
    private val cookieStore get() = _cookieStore ?: error("CookieStore 未初始化，需要先调用 setCookieStore")

    /**
     * 设备当前是否有可用网络。
     * 断网时 OkHttp 只会抛 UnknownHostException("Unable to resolve host ...")，界面上看不出是没连网，
     * 所以发请求前先自己判一次，直接给用户可操作的提示。
     */
    fun isNetworkAvailable(): Boolean {
        // 配置了全局 HTTP 代理时（例如 ADB reverse 转发的调试代理），即使系统没有默认网络也能访问
        val proxy = runCatching {
            Settings.Global.getString(CxApp.instance.contentResolver, Settings.Global.HTTP_PROXY)
        }.getOrNull()
        if (!proxy.isNullOrBlank() && proxy != ":0") return true
        val cm = CxApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** 把 OkHttp 的英文网络异常翻译成用户能看懂的提示（日志里仍保留原始异常）。 */
    fun describeError(e: Throwable): String = when (e) {
        is java.net.UnknownHostException ->
            "无法连接学习通：域名解析失败（DNS）。请确认设备已连接 Wi-Fi 或移动数据后重试"
        is java.net.ConnectException ->
            "无法连接学习通服务器，请检查网络后重试"
        is java.net.SocketTimeoutException ->
            "连接学习通超时，请检查网络后重试"
        is java.net.SocketException ->
            "网络连接中断，请检查网络后重试"
        else -> e.message ?: "刷新失败"
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            // group.yd.chaoxing.com 证书 SAN 只有 *.chaoxing.com，临时绕过 hostname 校验；
            // 其他域名（如环信 IM 的 easemob.com/easecdn.com）仍走系统默认证书校验
            .hostnameVerifier { hostname, session ->
                if (hostname.endsWith(".chaoxing.com") || hostname == "chaoxing.com") true
                else javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session)
            }
            .cookieJar(object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                    cookieStore.save(url, cookies)
                }
                override fun loadForRequest(url: HttpUrl): List<Cookie> {
                    return cookieStore.load(url)
                }
            })
            .addInterceptor { chain ->
                val req = chain.request()
                val b = req.newBuilder()
                // 允许单个请求覆盖 UA（位置签到鉴权必须用带 schild 的 App UA），未指定时才用默认 UA
                if (req.header("User-Agent") == null) b.header("User-Agent", UA)
                if (req.header("Accept") == null) b.header("Accept", "application/json, text/plain, */*")
                if (req.header("Accept-Language") == null) b.header("Accept-Language", "zh-CN,zh;q=0.9")
                chain.proceed(b.build())
            }
            .build()
    }
}

/** Cookie 持久化接口。实现方把 cookie 存在 DataStore 里，支持 App 杀后台后自动清除。 */
interface CookieStore {
    fun save(url: HttpUrl, cookies: List<Cookie>)
    fun load(url: HttpUrl): List<Cookie>
    fun clear()
}
