package com.cx.sign.network

import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

data class LoginResult(
    val result: Boolean,
    val uid: Long?,
    val realname: String?,
    val schoolid: String?,
    val errorMsg: String? = null,
    /** R2/R5：登录失败时由统一风控分类器给出的风控信号（无则 null）。 */
    val riskSignal: SignResult? = null
)

data class Course(
    val name: String,
    val courseId: String,
    val classId: String,
    val image: String = "",
    val link: String = ""
)

data class ActivityListResponse(
    val data: ActivityListData?
) {
    data class ActivityListData(
        val activeList: List<ActivityBrief>?,
        /** 7.1.0 新版签到页 preSign 需要透传的 data.ext */
        val ext: String? = null
    )
}

object SignActivityType {
    const val SIGN_IN = 2
    const val SIGN_OUT = 74

    /** 独立签退活动：活动类型/activeType 为 74（签到为 2）。 */
    fun isSignOut(type: Int, activeType: Int): Boolean =
        type == SIGN_OUT || activeType == SIGN_OUT

    /** 普通签到或独立签退活动（不含仅名称像签退的兜底判断）。 */
    fun isSupported(type: Int, activeType: Int): Boolean =
        type == SIGN_IN || type == SIGN_OUT || activeType == SIGN_IN || activeType == SIGN_OUT

    /** 教师手动把普通签到命名为“签退/下课签退”时的兜底提示（不具权威性）。 */
    fun looksLikeSignOutName(vararg names: String?): Boolean =
        names.any { it?.contains("签退") == true }
}

data class ActivityBrief(
    val id: Long,
    val type: Int,   // 2=签到 74=签退
    val status: Int, // 1=进行中
    val activeType: Int = type,
    val name: String? = null,
    val nameOne: String? = null,
    val course: Course? = null,
    val courseId: String? = null,
    val classId: String? = null,
    /** 活动列表接口返回的 data.ext 原样 JSON 字符串，供新版 preSign 表单透传。 */
    val ext: String? = null
) {
    val isSignOut: Boolean get() = SignActivityType.isSignOut(type, activeType)
    val isSupportedSign: Boolean get() = SignActivityType.isSupported(type, activeType)
    val looksLikeSignOutByName: Boolean get() =
        !isSignOut && SignActivityType.looksLikeSignOutName(name, nameOne)
}

data class ActivityDetail(
    val id: Long,
    val name: String? = null,
    val otherId: Int,       // 0普通 2二维码 3手势 4位置 5签到码
    val ifPhoto: Int = 0,   // 1=需要拍照
    val ifRefreshEwm: Int = 0,
    val code: String? = null,
    val enc: String? = null,
    val activeType: Int = 2,
    val openCheckFaceFlag: Int = 0, // 1=需要人脸识别
    val ifNeedVCode: Int = 0,       // 1=需要防作弊滑块验证码
    val signCode: String = "",      // 活动进行中时服务端下发的签到码/手势轨迹（可能为空）
    val numberCount: Int = 0,       // 签到码/手势位数（服务端下发）
    val ifopenAddress: Int = 0,     // 1=教师设置了指定地点（二维码/签到码/手势也会要求定位）
    val locationText: String? = null,
    val locationRange: String? = null,
    // 签退关联信息（来自 getPPTActiveInfo 的 data；无签退时为空）
    val signInId: Long? = null,
    val signOutId: Long? = null,
    val signOutPublishAtMs: Long? = null,
    /** 活动列表 data.ext，用于新版 preSign 的 ext 表单字段；旧路由可留空。 */
    val ext: String? = null
) {
    /** 拍照签到同时要求位置：必须先选定/填写签到地点，再选照片提交。 */
    val photoRequiresLocation: Boolean
        get() = ifPhoto == 1 && (otherId == 4 || ifopenAddress == 1)

    val isSignOut: Boolean get() = activeType == SignActivityType.SIGN_OUT

    /** 主签到是否配置了“下课签退”：得到发布时间戳或已发布的签退活动 id。 */
    val hasScheduledSignOut: Boolean get() = signOutPublishAtMs != null || signOutId != null

}

/**
 * 内部签到记录类型码：拍照签到其实是“普通签到 + ifPhoto=1”，
 * 记录/展示时单独记为 6，与无需照片的普通签到（otherId=0）区分。
 */
const val SIGN_TYPE_PHOTO = 6

/** 记录与展示用的签到类型码：拍照签到返回 [SIGN_TYPE_PHOTO]，其他类型保持服务端 otherId。 */
val ActivityDetail.signTypeCode: Int
    get() = if (ifPhoto == 1) SIGN_TYPE_PHOTO else otherId

/** 解析二维码内容：支持 SIGNIN:aid=..&Code=..&enc=..、widget/sign/e?id=..&c=..&enc=.. 链接以及纯 enc。 */
object QrCodePayload {
    data class Parsed(
        val enc: String,
        val activeId: String? = null,
        val code: String? = null
    )

    fun parse(raw: String): Parsed? {
        val s = raw.trim().trim('"', '\'', ' ', '\n', '\r', '\t')
        if (s.isEmpty()) return null
        val enc = extractAny(s, arrayOf("enc", "Enc", "ENC"))
        if (!enc.isNullOrBlank()) {
            val aid = extractAny(s, arrayOf("aid", "activeId", "activeid", "active_id", "id"))
            val code = extractAny(s, arrayOf("Code", "code", "c"))
            return Parsed(enc, aid, code)
        }
        // 纯 enc：必须是较长的字母数字混合串，避免把剪贴板里的验证码/数字误当成二维码直接提交
        if (!s.contains('=') && !s.contains(' ') && s.length >= 12 &&
            s.matches(Regex("[A-Za-z0-9_-]+")) && s.any { it.isLetter() } && s.any { it.isDigit() }
        ) {
            return Parsed(s)
        }
        return null
    }

    private fun extractAny(s: String, keys: Array<String>): String? {
        for (key in keys) {
            extract(s, key)?.let { return it }
        }
        return null
    }

    private fun extract(s: String, key: String): String? {
        val m = Regex("(?i)(?:^|[?&#:])${Regex.escape(key)}=([^&#\\s]+)").find(s) ?: return null
        return runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * 人脸校验失败确认协议：新版 stuSignajax 在人脸 1:1 比对通过、但活体/采集校验未通过时返回 `faceFail_<code>`，
 * 原样重建表单并追加 `faceFailCode`、`faceFailConfirmed=1` 可确认本次人脸校验结果后重试。
 */
object FaceSignProtocol {
    private val FACE_FAIL = Regex("""^faceFail_(\d+)$""")

    fun parseFaceFailCode(body: String): Int? =
        FACE_FAIL.find(body.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()

    fun confirmFields(fields: List<Pair<String, String>>, failCode: Int): List<Pair<String, String>> {
        val out = fields.filter { it.first != "faceFailCode" && it.first != "faceFailConfirmed" }.toMutableList()
        out.add("faceFailCode" to failCode.toString())
        out.add("faceFailConfirmed" to "1")
        return out
    }
}

/** 课程拍照签到提交协议：新版签到页要求 POST 表单必须携带 courseId、deviceCode 等字段。 */
object PhotoSignRequest {
    const val SIGN_URL = "https://mobilelearn.chaoxing.com/pptSign/stuSignajax"

    fun fields(
        activeId: Long,
        uid: Long,
        fid: String,
        realname: String,
        objectId: String,
        courseId: String,
        validate: String?,
        deviceCode: String,
        latitude: String = "-1",
        longitude: String = "-1",
        address: String = "",
        locationJson: String = "",
        locationResult: String = ""
    ): List<Pair<String, String>> = buildList {
        add("activeId" to activeId.toString())
        add("courseId" to courseId)
        add("uid" to uid.toString())
        add("clientip" to "")
        add("useragent" to "")
        add("latitude" to latitude)
        add("longitude" to longitude)
        add("appType" to "15")
        add("fid" to fid.ifBlank { "0" })
        add("objectId" to objectId)
        add("name" to realname)
        add("validate" to validate.orEmpty())
        add("deviceCode" to deviceCode)
        add("enc2" to "")
        if (address.isNotBlank()) add("address" to address)
        if (locationResult.isNotBlank()) {
            add("ifTiJiao" to "1")
            add("vpProbability" to "-1")
            add("vpStrategy" to "")
            if (locationJson.isNotBlank()) add("location" to locationJson)
            add("locationResult" to locationResult)
        }
    }

    /** 拍照签到页可能提示“请先拍照/请上传照片”，这不是已签到或已结束，应继续提交照片。 */
    fun canContinueAfterPreSignHint(ifPhoto: Int, rawStatus: String): Boolean {
        if (ifPhoto != 1) return false
        val status = rawStatus.trim()
        if (status.isEmpty()) return false
        if (status.contains("结束") || status.contains("过期") || status.contains("截止")) return false
        return status.contains("拍照") || status.contains("照片") || status.contains("上传")
    }
}

data class SignLocation(
    val latitude: String,
    val longitude: String,
    val text: String = ""
) {
    companion object {
        /** 校验并规范化手动输入的经纬度；非法输入抛 IllegalArgumentException，message 可直接展示 */
        fun fromInput(latText: String, lngText: String, address: String): SignLocation {
            val (lat, lng) = GeoCoordinate.parsePair(latText, lngText)
            return SignLocation(GeoCoordinate.format(lat), GeoCoordinate.format(lng), address.trim())
        }
    }
}

/**
 * 手动输入经纬度的解析 / 校验 / 规范化。
 *
 * 学习通最终把 latitude / longitude 当 JSON 数字用，所以只接受十进制数字；实际输入里常见的
 * 全角数字、全角逗号、空格、"纬度,经度" 粘在同一个输入框，都会让 locationResult 变成非法
 * JSON，服务端直接拒绝。这里统一收敛成 [-90,90] / [-180,180] 内的 6 位小数。
 */
object GeoCoordinate {
    /** 保留 6 位小数（约 0.1 米）：学习通客户端自身定位上报也是 6 位，再多没有意义 */
    const val SCALE = 6

    fun parsePair(latText: String, lngText: String): Pair<Double, Double> {
        var latRaw = latText
        var lngRaw = lngText
        // 常见操作：把 “纬度,经度” 整串粘进第一个输入框
        if (strip(lngRaw).isEmpty()) {
            splitPair(latRaw)?.let { (a, b) -> latRaw = a; lngRaw = b }
        }
        return parse(latRaw, -90.0, 90.0, "纬度") to parse(lngRaw, -180.0, 180.0, "经度")
    }

    /** 输出不带科学计数法的十进制字符串，固定 [SCALE] 位小数（末尾补 0，如 39.9163 → 39.916300） */
    fun format(value: Double): String {
        require(value.isFinite()) { "坐标不是有限数字" }
        val normalized = if (value == 0.0) BigDecimal.ZERO else BigDecimal.valueOf(value)
        return normalized.setScale(SCALE, RoundingMode.HALF_UP).toPlainString()
    }

    /** 展示用：能解析为有限数字时规范为固定 6 位小数（补零），否则原样返回（便于逐步输入时展示）。 */
    fun formatOrRaw(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val v = s.toDoubleOrNull() ?: return s
        if (!v.isFinite()) return s
        return runCatching { format(v) }.getOrDefault(s)
    }

    private fun parse(raw: String, min: Double, max: Double, label: String): Double {
        val s = strip(raw)
        if (s.isEmpty()) throw IllegalArgumentException("请输入${label}")
        val v = s.toDoubleOrNull() ?: throw IllegalArgumentException("${label}不是有效数字：$raw")
        if (!v.isFinite()) throw IllegalArgumentException("${label}不是有效数字：$raw")
        if (v < min || v > max) throw IllegalArgumentException("${label}超出范围（$min ~ $max）：$raw")
        return v
    }

    /** 全角转半角后去掉空白和度数符号，兼容中文输入法与从地图 App 复制的内容 */
    private fun strip(raw: String): String = buildString {
        for (c in halfWidth(raw)) {
            if (!c.isWhitespace() && c != '°') append(c)
        }
    }

    /** "30.2741,120.1551" / "30.2741 120.1551" 这种两值合一的输入拆成两个数 */
    private fun splitPair(raw: String): Pair<String, String>? {
        val parts = halfWidth(raw).trim().split(Regex("[,;|\\s]+")).filter { it.isNotEmpty() }
        return if (parts.size == 2) parts[0] to parts[1] else null
    }

    private fun halfWidth(raw: String): String = buildString {
        for (c in raw) {
            append(
                when {
                    c == '\u3000' -> ' '
                    c in '\uFF01'..'\uFF5E' -> (c.code - 0xFEE0).toChar()
                    else -> c
                }
            )
        }
    }
}

data class GroupBrief(
    val chatId: String,
    val name: String,
    val memberCount: Int = 0
)

data class GroupActivityBrief(
    val activeId: String,
    val name: String,
    val type: Int,   // 2=签到 74=签退
    val status: Int, // 1=进行中
    val activeType: Int = type,
    val subTitle: String = "",
    val courseId: String = "",
    val classId: String = ""
) {
    /** 课程群聊里的签到卡片走课程签到流程；普通群聊卡片走群签到流程 */
    val isCourseSign: Boolean get() = courseId.isNotBlank() || classId.isNotBlank()
    val isSignOut: Boolean get() = SignActivityType.isSignOut(type, activeType)
    val looksLikeSignOutByName: Boolean get() =
        !isSignOut && SignActivityType.looksLikeSignOutName(name, subTitle)
}

enum class SignResult(val display: String) {
    SUCCESS("签到成功"),
    ALREADY("已签到过"),
    EXPIRED("签到已过期"),
    NO_ENTRY("活动未开始/已结束"),
    NEED_PHOTO("需要拍照"),
    NEED_LOCATION("需要位置"),
    LOCATION_AUTH_FAILED("位置鉴权未通过（服务端拒绝了本次定位）"),
    LOCATION_OUT_OF_RANGE("不在签到范围内"),
    NEED_VALIDATE("需要完成验证码校验"),
    NEED_CODE("需要签到码"),
    CODE_INVALID("签到码或手势码错误"),
    ENVIRONMENT_ERROR("签到环境异常，请重新进入签到页"),
    NEED_GESTURE("需要手势码"),
    NEED_QR("需要二维码"),
    NEED_FACE("需要人脸识别"),
    AUTH_FAILED("登录失效"),
    LIMITING("账号被限制访问"),
    FREQUENCY_LIMIT("操作频繁，已触发平台限流"),
    VERSION_GATE("访问异常：客户端版本需更新"),
    NETWORK_ERROR("网络错误"),
    UNCONFIRMED("提交成功但签到状态未确认"),
    UNKNOWN("未知错误");

    companion object {
        fun fromRaw(raw: String): SignResult {
            val text = raw.trim().replace(Regex("<[^>]+>"), "").trim()
            val classified = RiskSignalClassifier.classify(text)
            return when {
                text.equals("success", ignoreCase = true) ||
                    text.contains("签到成功") || text.contains("签退成功") -> SUCCESS
                text.contains("您已签到过") || text.contains("已经签到") || text.contains("已签到过了") ||
                    text.contains("您已签退过") || text.contains("已经签退") ||
                    text.contains("已签退过了") || text.contains("已签退") -> ALREADY
                // 人脸校验未通过：保留原始文案由调用方展示（如“[face]活体协议验证不通过”）
                text.contains("[face]") || text.contains("人脸采集失败") ||
                    text.contains("活体协议验证不通过") || text.contains("人脸校验") -> NEED_FACE
                // 二维码有效期/扫描校验失败要提示重新获取二维码，不能当成活动已过期
                text.contains("重新扫描") || text.contains("二维码已过期") || text.contains("二维码失效") ||
                    text.contains("二维码验证失败") ||
                    (text.contains("二维码") && (text.contains("失败") || text.contains("过期") || text.contains("错误"))) -> NEED_QR
                text.equals("success2", ignoreCase = true) || text.contains("已过期") || text.contains("结束") -> EXPIRED
                // 签到码/手势校验失败或次数锁定提示（服务端文案可能包含“还剩N次签到机会”）
                text.contains("验证失败") || text.contains("数字错误") || text.contains("手势不正确") ||
                    text.contains("签到码错误") || text.contains("签到码不正确") -> CODE_INVALID
                text.contains("签到环境异常") -> ENVIRONMENT_ERROR
                // R2：统一风控分类器（版本门 / 限流 / 高频 / 安全验证 / 登录失效），避免"限制"这类过宽关键词误判
                classified != null -> classified
                text.startsWith("validate") -> NEED_VALIDATE
                text.startsWith("errorLocation") -> LOCATION_OUT_OF_RANGE
                text.contains("不在可签到范围内") || text.contains("超出签到范围") ||
                    text.contains("不在签到范围") || text.contains("距教师指定签到地点") -> LOCATION_OUT_OF_RANGE
                text.contains("登录") || text.contains("token") || text.contains("密码") -> AUTH_FAILED
                // 拍照/位置相关错误码（学习通 2024+ 新增的鉴权校验）
                // 服务端返回 locationAuthError_LCRxxx 表示它没接受我们提交的定位结果，
                // 与"客户端没填经纬度"（NEED_LOCATION）是两回事，必须分开提示
                text.contains("photoAuthError") -> NEED_PHOTO
                text.startsWith("faceFail_") -> NEED_FACE
                text.contains("locationAuthError") -> LOCATION_AUTH_FAILED
                text.contains("needphoto") || text.contains("请上传") -> NEED_PHOTO
                text.contains("needlocation") || text.contains("位置") -> NEED_LOCATION
                text.contains("needcode") -> NEED_CODE
                text.contains("needgesture") -> NEED_GESTURE
                text.contains("needqr") -> NEED_QR
                text.contains("活动未开始") || text.contains("已结束") -> NO_ENTRY
                text.startsWith("{") -> {
                    val j = try { JSONObject(text) } catch (_: Exception) { null }
                    if (j != null) {
                        val r = j.optInt("result", j.optInt("status", -1))
                        val m = j.optString("msg").ifBlank { j.optString("message") }
                        return when {
                            r == 1 || r == 200 -> SUCCESS
                            r == 0 && (m.contains("签到过") || m.contains("签退过") || m.contains("已签退")) -> ALREADY
                            r == 0 && m.isNotBlank() -> UNKNOWN
                            else -> UNKNOWN
                        }
                    }
                    UNKNOWN
                }
                else -> UNKNOWN
            }
        }
    }

    /** 签退活动使用“签退”文案展示结果，普通签到保持原有文案。 */
    fun displayFor(signOut: Boolean): String {
        if (!signOut) return display
        return when (this) {
            SUCCESS -> "签退成功"
            ALREADY -> "已签退过"
            EXPIRED -> "签退已过期"
            UNCONFIRMED -> "提交成功但签退状态未确认"
            else -> display
        }
    }
}
