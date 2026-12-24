package com.cx.sign.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.cx.sign.CxApp
import okhttp3.CertificatePinner
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object CxHttpClient {
    /** 当前账号（设备主账号=真机档案 / 其他账号=独立派生档案）对应的 WebView UA；保留属性兼容旧调用点。 */
    val UA: String get() = DeviceIdentity.profileFor(DeviceIdentity.currentAccountKey()).webViewUa

    /** 指定账号的 WebView UA（含 schild 与设备后缀），HTTP 客户端默认 UA 使用同一份。 */
    fun webUaFor(accountKey: String? = null): String =
        DeviceIdentity.profileFor(accountKey?.takeIf { it.isNotBlank() } ?: DeviceIdentity.currentAccountKey()).webViewUa

    private var _cookieStore: CookieStore? = null
    fun setCookieStore(store: CookieStore) { _cookieStore = store }
    private val cookieStore get() = _cookieStore ?: error("CookieStore 未初始化，需要先调用 setCookieStore")

    /**
     * 设备当前是否有可用网络。
     * 断网时 OkHttp 只会抛 UnknownHostException("Unable to resolve host ...")，界面上看不出是没连网，
     * 所以发请求前先自己判一次，直接给用户可操作的提示。
     */
    fun isNetworkAvailable(): Boolean {
        val cm = CxApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        // 仅声明 INTERNET 只代表网卡已连接（可能无公网、需门户认证或上游断开），
        // 同时要求系统校验通过（VALIDATED）才视为真正可用；不再因为残留的全局代理配置直接放行。
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** 把 OkHttp 的英文网络异常翻译成用户能看懂的提示（日志里仍保留原始异常）。 */
    fun describeError(e: Throwable): String = when (e) {
        is RiskGuardPausedException ->
            "当前账号风控保护中，预计 ${RiskGuardPausedException.formatRemaining(e.remainingMs)} 后恢复" +
                (if (e.guardReason.isNotBlank()) "（原因：${e.guardReason}）" else "")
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

    private fun baseBuilder(accountKey: String? = null): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            // 上传照片（multipart 请求体）时显式写超时：OkHttp 默认 10s 对移动网络下的图片上传偏短，容易中途超时
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            // TLS 安全：完全使用系统默认证书链与主机名校验（不再对个别域名放行）。
            // 对学习通与云盘域名增加证书公钥固定：同时固定当前叶子公钥和签发中间 CA 公钥，
            // 这样同 CA 续签换叶子不影响使用；若服务端更换 CA/公钥，需要同步更新这里的 pin。
            .certificatePinner(
                CertificatePinner.Builder()
                    .add(
                        "*.chaoxing.com",
                        "sha256/OLvRcMmtzfhgvkGPbbkJ5kny1UQmfzz01RiokDZ64vs=",
                        "sha256/mbZG9Ht4I+RkwHBqmTeS3Th7sKWBBjuLcCkq0zHgpmY="
                    )
                    .add(
                        "p.cldisk.com",
                        "sha256/htHc8Ck5Oru0ew9cKpYK7ATzXIcbm7HJZWcWdI01XzQ=",
                        "sha256/1JBDEIRiGeUpYDPmP59k44+SdOuHxRHBOvpwOqLsrE8="
                    )
                    .build()
            )
            .addInterceptor { chain ->
                val req = chain.request()
                // 跨账号请求节流：无论前台页面还是多账号 Worker，所有请求都按账号排队通过同一条单通道，
                // 同账号保持人工浏览节奏、换号留出 1.4~3.2s 空档，避免多账号请求并发/背靠背被平台关联
                val pacingKey = accountKey?.takeIf { it.isNotBlank() } ?: DeviceIdentity.currentAccountKey()
                // 账号级风控保护期间只拦截触发风控的账号；其他账号不受影响。
                // 用户在界面明确确认后的手动操作可通过 grantManualBypass 获得该账号短时放行额度
                if (pacingKey.isNotEmpty() && DeviceRiskGuard.pauseRemainingMs(pacingKey) > 0L &&
                    !DeviceRiskGuard.tryConsumeBypass(pacingKey)
                ) {
                    throw RiskGuardPausedException(
                        DeviceRiskGuard.pauseRemainingMs(pacingKey),
                        DeviceRiskGuard.pauseReason(pacingKey)
                    )
                }
                RequestPacer.awaitTurn(pacingKey)
                val b = req.newBuilder()
                // R1：默认 UA 按账号取带 schild 与设备后缀的 WebView UA（设备主账号真机档案 / 其他账号独立档案）；
                // 允许单个请求显式覆盖 UA（位置签到鉴权等使用 App UA）
                if (req.header("User-Agent") == null) {
                    b.header("User-Agent", DeviceIdentity.profileFor(pacingKey).webViewUa)
                }
                if (req.header("Accept") == null) b.header("Accept", "application/json, text/plain, */*")
                if (req.header("Accept-Language") == null) b.header("Accept-Language", "zh-CN,zh;q=0.9")
                chain.proceed(b.build())
            }

    /** 为指定 CookieStore 构建独立的 OkHttpClient（多账号自动签到各用各的会话与账号级请求节流）。 */
    fun buildClient(store: CookieStore, accountKey: String? = null): OkHttpClient = baseBuilder(accountKey)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                store.save(url, cookies)
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                return store.load(url)
            }
        })
        .build()

    val client: OkHttpClient by lazy {
        buildClient(cookieStore)
    }
}

/** Cookie 持久化接口。实现方把 cookie 存在 DataStore 里，支持 App 杀后台后自动清除。 */
interface CookieStore {
    fun save(url: HttpUrl, cookies: List<Cookie>)
    fun load(url: HttpUrl): List<Cookie>
    fun clear()
}