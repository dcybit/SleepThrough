package com.cx.sign.network

/**
 * 统一风控信号识别（R2）：
 * 所有接口返回的文案 / 错误码都先经过这里归类，避免各接口各自为政导致
 * 「访问异常 / 操作频繁 / 版本门 / 安全验证」等信号漏判或被误判。
 *
 * 仅用于学习通接口返回内容的归类；不修改任何请求行为。
 */
object RiskSignalClassifier {

    private val VERSION_GATE_PHRASES = listOf(
        "访问异常", "升级学习通", "请升级学习通APP", "请升级APP", "版本过低", "当前版本过低", "版本过旧"
    )
    private val ENVIRONMENT_PHRASES = listOf("签到环境异常")
    private val LIMITING_PHRASES = listOf(
        "限制访问", "账号被限制", "账号受限", "账号已被限制", "禁止访问", "被限制访问",
        "账号已被冻结", "账号被封禁", "账号冻结", "账号封禁", "冻结账号"
    )
    // 兼容旧接口只返回「限制」二字的情况，但要求与账号/访问/登录/签到同现，避免误伤普通文案
    private val LIMITING_REGEX = Regex("(账号|访问|登录|签到|操作).{0,8}限制|限制.{0,6}(访问|登录|签到)")
    private val FREQUENCY_PHRASES = listOf(
        "操作频繁", "访问频繁", "请求频繁", "过于频繁", "频率过快", "操作过快", "操作太频繁",
        "访问过快", "请稍后再试", "稍后再试", "系统繁忙"
    )
    private val CAPTCHA_FAIL_PHRASES = listOf(
        "安全验证不通过", "请完成安全验证", "验证码校验失败", "验证码错误", "验证码已失效", "验证码已过期"
    )
    private val AUTH_PHRASES = listOf(
        "未登录", "登录失效", "登录已过期", "登录过期", "请重新登录", "重新登录",
        "token失效", "token无效", "token已过期", "token过期", "密码错误"
    )

    /** 只识别「平台风控类」信号；返回 null 表示没有命中风控关键词。 */
    fun classify(raw: String): SignResult? {
        val text = raw.trim().replace(Regex("<[^>]+>"), " ").trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        return when {
            VERSION_GATE_PHRASES.any { text.contains(it, ignoreCase = true) } -> SignResult.VERSION_GATE
            ENVIRONMENT_PHRASES.any { text.contains(it) } -> SignResult.ENVIRONMENT_ERROR
            LIMITING_PHRASES.any { text.contains(it) } || LIMITING_REGEX.containsMatchIn(text) -> SignResult.LIMITING
            FREQUENCY_PHRASES.any { text.contains(it) } -> SignResult.FREQUENCY_LIMIT
            CAPTCHA_FAIL_PHRASES.any { text.contains(it) } -> SignResult.NEED_VALIDATE
            AUTH_PHRASES.any { lower.contains(it.lowercase()) } -> SignResult.AUTH_FAILED
            else -> null
        }
    }

    /**
     * JSON 接口统一入口：当 result 不是成功值（默认 1 / 200）且带 errorMsg（或 msg）时归类；
     * 无风控返回 null。result 为 null 表示接口只有错误文案字段。
     */
    fun classifyError(
        result: Int?,
        errorMsg: String?,
        successValues: Set<Int> = setOf(1, 200)
    ): SignResult? {
        val msg = errorMsg?.trim().orEmpty()
        if (result != null && result in successValues) return null
        if (msg.isEmpty()) return null
        return classify(msg)
    }

    /** 是否属于需要联动暂停的本机级风控信号。 */
    fun isGuardSignal(result: SignResult): Boolean = when (result) {
        SignResult.LIMITING,
        SignResult.ENVIRONMENT_ERROR,
        SignResult.FREQUENCY_LIMIT,
        SignResult.VERSION_GATE -> true
        else -> false
    }
}