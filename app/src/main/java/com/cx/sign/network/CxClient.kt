package com.cx.sign.network

import com.cx.sign.CxApp
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max
import kotlin.random.Random

private const val TAG = "CxClient"

// 学习通设备信息接口（sso）使用的 RSA-1024 公钥与 UA 盐，用来生成位置签到需要的 signConfig
private const val LOC_RSA_PUB =
    "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQC79d8Ot0hCbxxSISC6x8SCwTBspFSzlLKHJUYqoFNu1TSRaw4hEYkOnvEaL1VyoxV6HXcDrzwYvaFZaZaPQPFnfCHZy5dQwxcmifgSHqS+oKXw40Ys4cVIqnU5d90S7EWSRdBglX489jlqVaNcQSkDx2TYmC+DbAq9FV/BU09ISQIDAQAB"

// 云盘图片上传使用的 pan-yz 应用凭证（学习通客户端公开参数，不包含用户信息）
private const val PAN_UPLOAD_APP_ID = "B44F2B1D-03D0-47FF-A458-B734A9BF1FD2"
private const val PAN_UPLOAD_SECRET = "E39AB4163EC677E5BF3F80199945B1B4"
private const val ARCHIVE_FACE_MIN_BYTES = 1024
private const val MAX_FACE_ARCHIVE_DOWNLOAD_BYTES = 8L * 1024L * 1024L
private const val MAX_FACE_ARCHIVE_INFO_BYTES = 512L * 1024L
private val ARCHIVE_FACE_OBJECT_ID_REGEX = Regex("^[A-Za-z0-9_-]{8,128}$")

private val FACE_FORM_FIELDS = setOf(
    "currentFaceId", "ifCFP", "faceEnc", "faceCode", "faceEncAid", "faceFailConfirmed"
)

/** 学习通协议客户端。覆盖登录、课程列表、活动发现、预签到、8 种签到类型、群签到。 */
class CxClient(
    private val httpClient: OkHttpClient? = null,
    /** 该客户端所属账号 phone：用于按账号隔离设备指纹；为空时动态取当前登录账号 */
    private val accountKey: String? = null
) {

    private val client get() = httpClient ?: CxHttpClient.client

    /**
     * 当前客户端所属账号的设备指纹（按账号隔离）：
     * deviceId / deviceCode / OAID / App UA 后缀全部取自同一份账号档案，同一账号稳定不变、不同账号互不相同。
     */
    private fun effectiveAccountKey(): String =
        accountKey?.takeIf { it.isNotBlank() } ?: DeviceIdentity.currentAccountKey()

    private fun identity(): DeviceIdentity.AccountFingerprint =
        DeviceIdentity.profileFor(effectiveAccountKey())

    /** R1：当前账号的 WebView UA（带 schild 与设备后缀，与该账号设备档案一致）。 */
    private fun webUa(): String = identity().webViewUa

    /** R1/R13：当前账号的 App UA 与档案照片下载 UA 统一走设备指纹层，不再放过期版本常量。 */
    private fun appUa(): String = identity().appUa

    /** R2/R3：把风控信号统一上报给本机联动保护 + 事件记录（所有接口共用）。 */
    private fun reportRisk(result: SignResult, message: String?) {
        if (RiskSignalClassifier.isGuardSignal(result)) {
            DeviceRiskGuard.report(effectiveAccountKey(), result, message?.take(160))
        }
    }

    private fun riskException(result: SignResult, message: String): SignException {
        reportRisk(result, message)
        return SignException(result, message)
    }

    /** R2：签到/校验响应统一解析入口——解析后对平台风控类结果自动上报。 */
    private fun parseSignResult(
        raw: String,
        submission: Boolean = true,
        reportRiskOnFailure: Boolean = true
    ): SignResult {
        val result = SignResult.fromRaw(raw)
        if (reportRiskOnFailure) reportRisk(result, raw.take(160))
        if (submission) RequestPacer.noteSignOutcome(effectiveAccountKey(), result)
        return result
    }

    /** 活动列表 data.ext（新版 preSign 表单参数）按 activeId 缓存；activityDetail 单独调用时也能带上。 */
    private val activityExtCache = java.util.concurrent.ConcurrentHashMap<Long, String>()

    /** 最近一次预签到页地址，位置签到提交时作为 Referer 通过服务端权鉴校验 */
    @Volatile
    private var lastPreSignUrl: String? = null

    // ---------- 登录 ----------

    /**
     * 登录。
     * R5：参数改用 HttpUrl 标准编码（密码里的 & / + / # 等字符不再破坏查询串或误入其他参数），
     * 但 passport2 该接口实测只接受 GET（官方登录页同样把加密后的 pwd 放在查询串），故仍保留 GET 形式。
     * 失败时用统一风控分类器给出 riskSignal，供登录页做冷却与提示。
     */
    suspend fun login(phone: String, pwd: String, schoolId: String = ""): LoginResult = withContext(Dispatchers.IO) {
        val url = "https://passport2.chaoxing.com/api/login".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("name", phone)
            ?.addQueryParameter("pwd", pwd)
            ?.addQueryParameter("schoolid", schoolId)
            ?.addQueryParameter("verify", "")
            ?.build()?.toString()
            ?: "https://passport2.chaoxing.com/api/login?name=$phone&pwd=$pwd&schoolid=$schoolId&verify="
        try {
            val resp = client.newCall(Request.Builder().url(url).build()).execute()
            val body = resp.body?.string() ?: "{}"
            Log.d(TAG, "LOGIN_CODE=${resp.code}")
            val j = JSONObject(body)

            // SSO step 2：把 passport2 返回的 token 喂给 mobilelearn，拿 mobilelearn 域的 cookie
            val token = j.optString("token").ifBlank { j.optString("passporttoken") }
            if (token.isNotBlank()) {
                // R7：登录 → SSO 之间使用独立的 500~1200ms 拟人延迟（应急模式不涉及登录）
                RequestPacer.humanDelay(phone, 500L, 1_200L)
                val ssoUrl = "https://mobilelearn.chaoxing.com/login?token=$token&remember=true"
                val ssoResp = client.newCall(
                    Request.Builder().url(ssoUrl)
                        .header("User-Agent", webUa()).build()
                ).execute()
                Log.d(TAG, "SSO mobilelearn CODE=${ssoResp.code}")
                ssoResp.close()
            }
            // im.chaoxing.com 的证书 SAN 正常，可继续喂 SSO；group.yd.chaoxing.com 证书 SAN 为 *.chaoxing.com
            // 不匹配其二级域名，且本项目无任何业务使用该域 Cookie，因此不再向它发送携带 token 的请求。
            val ssoTargets = listOf(
                "https://im.chaoxing.com/login?token=$token"
            )
            for (t in ssoTargets) {
                if (token.isNotBlank()) RequestPacer.humanDelay(phone, 500L, 1_200L)
                runCatching {
                    client.newCall(
                        Request.Builder().url(t)
                            .header("User-Agent", webUa()).build()
                    ).execute().close()
                }
            }

            val ok = j.optBoolean("result")
            val errorMsg = j.optString("errorMsg", null)?.takeIf { it.isNotBlank() && it != "null" }
            val signal = if (!ok) RiskSignalClassifier.classify(errorMsg.orEmpty()) else null
            if (signal != null) reportRisk(signal, errorMsg)
            LoginResult(
                result = ok,
                uid = j.optLong("uid").takeIf { it > 0 },
                realname = j.optString("realname", null),
                schoolid = j.optString("schoolid", null),
                errorMsg = errorMsg,
                riskSignal = signal
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "${e.javaClass.simpleName}: ${e.message}\n${e.stackTraceToString().take(500)}"
            Log.e(TAG, "LOGIN_NET_ERR $msg")
            LoginResult(result = false, uid = null, realname = null, schoolid = null, errorMsg = "网络异常: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * R5：一次请求同时解析「学校名称 + 学校 fid」，避免登录流程对 i.chaoxing.com/base 连发两次 GET。
     * 返回 Pair(siteName, fid)；失败字段为空串。
     */
    suspend fun fetchSchoolInfo(): Pair<String, String> = withContext(Dispatchers.IO) {
        val url = "https://i.chaoxing.com/base?t=${System.currentTimeMillis()}"
        val html = runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() ?: "" }
        }.getOrDefault("")
        if (html.isBlank()) return@withContext "" to ""
        val siteName = runCatching {
            Jsoup.parse(html).selectFirst("#siteName")?.attr("title") ?: ""
        }.getOrDefault("")
        var fid = ""
        listOf(
            // i.chaoxing.com/base 实际输出的是 var siteFid = '12';
            Regex("""var\s+siteFid\s*=\s*['"]?(\d+)""", RegexOption.IGNORE_CASE),
            Regex("""var\s+fid\s*=\s*"(\d+)""""),
            Regex("""var\s+schoolid\s*=\s*"(\d+)""""),
            Regex("""data-fid\s*=\s*"(\d+)""""),
            Regex("""fid\s*[:=]\s*["']?(\d+)["']?"""),
            Regex("""schoolId\s*[:=]\s*["']?(\d+)["']?""")
        ).forEach { re ->
            if (fid.isBlank()) re.find(html)?.groupValues?.get(1)?.let { fid = it }
        }
        if (fid.isBlank()) {
            val doc = Jsoup.parse(html)
            fid = doc.select("input[name=fid]").firstOrNull()?.attr("value").orEmpty()
            if (fid.isBlank()) fid = doc.select("input[name=schoolid]").firstOrNull()?.attr("value").orEmpty()
        }
        siteName to fid
    }

    // ---------- 课程 ----------

    suspend fun getCourseList(): List<Course> = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("courseType", "1")
            .add("courseFolderId", "0")
            .add("courseFolderSize", "0")
            .build()
        client.newCall(
            Request.Builder()
                .url("https://mooc1-1.chaoxing.com/visit/courselistdata")
                .post(form)
                .build()
        ).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw riskException(SignResult.AUTH_FAILED, "登录态失效，请重新登录后再拉取课程")
            }
            if (!resp.isSuccessful) {
                throw SignException(SignResult.UNKNOWN, "拉取课程列表失败（HTTP ${resp.code}）")
            }
            if (html.isBlank()) {
                throw SignException(SignResult.UNKNOWN, "拉取课程列表失败：接口返回空内容")
            }
            val lower = html.lowercase()
            val looksLikeLogin = lower.contains("passport2.chaoxing.com") ||
                lower.contains("用户登录") ||
                lower.contains("请先登录") ||
                (lower.contains("<title>") && lower.contains("登录") &&
                    !lower.contains("course-list") && !lower.contains("courselist"))
            if (looksLikeLogin) {
                throw riskException(SignResult.AUTH_FAILED, "登录态失效，请重新登录后再拉取课程")
            }
            val doc = Jsoup.parse(html)
            val courseEls = doc.select("li.course, .course")
            val hasCourseContainer = doc.selectFirst("#courseList, .course-list, #courseNav") != null
            val courses = courseEls.mapNotNull { el ->
                val a = el.selectFirst(".course-info a") ?: el.selectFirst("a[href*=courseid]")
                val href = a?.attr("href").orEmpty()
                val name = el.selectFirst(".course-name")?.attr("title")
                    ?.takeIf { it.isNotBlank() }
                    ?: el.selectFirst(".course-name")?.text().orEmpty()
                val query = href.substringAfter('?', "").split("&").mapNotNull { part ->
                    val kv = part.split("=", limit = 2)
                    if (kv.size == 2) kv[0] to kv[1] else null
                }.toMap()
                // 新版课程卡片在 li 上直接带 courseId/clazzId，旧版从链接 query 解析，二者互为兜底
                val courseId = el.attr("courseid").ifBlank { query["courseid"].orEmpty() }
                val classId = el.attr("clazzid").ifBlank { query["clazzid"].orEmpty() }
                if (courseId.isBlank() || classId.isBlank()) return@mapNotNull null
                Course(
                    name = name,
                    courseId = courseId,
                    classId = classId,
                    image = el.selectFirst("img")?.attr("src").orEmpty(),
                    link = href
                )
            }
            // 完全识别不到课程页面结构时不能静默返回空列表（会把登录失效/风控页误显示成“暂无进行中的签到”）
            if (courses.isEmpty() && !hasCourseContainer) {
                val signal = RiskSignalClassifier.classify(html.take(2000))
                if (signal != null) {
                    throw riskException(signal, "拉取课程列表失败：${signal.display}")
                }
                throw SignException(SignResult.UNKNOWN, "拉取课程列表失败：未识别到课程页面（可能登录态失效或接口变化）")
            }
            courses
        }
    }

    // ---------- 活动 ----------

    suspend fun activityList(fid: String, courseId: String, classId: String): List<ActivityBrief> =
        withContext(Dispatchers.IO) {
            val url = ("https://mobilelearn.chaoxing.com/v2/apis/active/student/activelist" +
                "?fid=$fid&courseId=$courseId&classId=$classId&_=${System.currentTimeMillis()}")
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 || resp.code == 403) {
                    throw riskException(SignResult.AUTH_FAILED, "登录态失效，请重新登录")
                }
                if (!resp.isSuccessful) {
                    throw SignException(SignResult.UNKNOWN, "拉取课程签到失败（HTTP ${resp.code}）")
                }
                if (raw.isBlank()) {
                    throw SignException(SignResult.UNKNOWN, "拉取课程签到失败：接口返回空内容")
                }
                val j = runCatching { JSONObject(raw) }.getOrNull()
                    ?: throw SignException(SignResult.UNKNOWN, "拉取课程签到失败：返回内容不是有效 JSON")
                val err = j.optString("errorMsg").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                val resultCode = j.optInt("result", -1)
                // R2：统一风控分类（限制访问 / 操作频繁 / 版本门 / 安全验证 / 登录失效）
                val signal = RiskSignalClassifier.classify(err)
                if (signal != null && (err.isNotBlank() || resultCode != 1)) {
                    throw riskException(signal, err.ifBlank { when (signal) {
                        SignResult.AUTH_FAILED -> "登录态失效"
                        else -> signal.display
                    } })
                }
                if (resultCode != 1) {
                    val msg = err.ifBlank {
                        j.optString("msg").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                    }
                    if (msg.contains("未登录") || raw.contains("未登录")) {
                        throw riskException(SignResult.AUTH_FAILED, "登录态失效")
                    }
                    // 接口明确返回失败时不能再静默当成“没有进行中的签到”，否则页面只会显示 0 条且没有报错
                    throw SignException(
                        SignResult.UNKNOWN,
                        "拉取课程签到失败" + if (msg.isNotBlank()) "：$msg" else "（result=$resultCode）"
                    )
                }
                val dataObj = j.optJSONObject("data")
                val listExt = extractActivityExt(dataObj)
                val arr = dataObj?.optJSONArray("activeList")
                val result: List<ActivityBrief> = arr?.let { list ->
                    (0 until list.length()).map { i ->
                        val o = list.getJSONObject(i)
                        val rawType = o.optInt("type", 0)
                        val activeType = if (o.has("activeType") && !o.isNull("activeType")) {
                            o.optInt("activeType", rawType)
                        } else rawType
                        val id = o.optLong("id")
                        val itemExt = extractActivityExt(o) ?: listExt
                        if (!itemExt.isNullOrBlank()) activityExtCache[id] = itemExt
                        ActivityBrief(
                            id = id,
                            type = rawType,
                            status = o.optInt("status"),
                            activeType = activeType,
                            // 接口里 name 常为 JSON null，optString 会得到空串；转成 null 让界面和签到记录回退到 nameOne
                            name = o.optString("name").takeIf { it.isNotBlank() },
                            nameOne = o.optString("nameOne").takeIf { it.isNotBlank() },
                            ext = itemExt
                        )
                    }
                } ?: emptyList()
                // R7 应急模式：发现任何进行中的签到/签退（status=1）即切换到 120~350ms 短间隔、取消长停顿
                if (result.any { it.status == 1 }) {
                    RequestPacer.enterEmergency(effectiveAccountKey())
                }
                result
            }
        }

    suspend fun activityDetail(activeId: Long): ActivityDetail = withContext(Dispatchers.IO) {
        val url = "https://mobilelearn.chaoxing.com/newsign/signDetail?activePrimaryId=$activeId&type=1"
        val resp = client.newCall(Request.Builder().url(url).build()).execute()
        val j = JSONObject(resp.body?.string() ?: "{}")
        // R7：signDetail 与 getPPTActiveInfo 之间加入 300~900ms 拟人延迟（应急模式下降为 120~350ms）
        RequestPacer.humanDelay(effectiveAccountKey(), 300L, 900L)
        // signDetail 不下发人脸/验证码/签到码，需从 getPPTActiveInfo 补取。
        // 带 duid=&denc= 与 XHR 头时才按活动进行中状态下发 signCode（签到码/手势轨迹）。
        val infoData = runCatching {
            val infoUrl = "https://mobilelearn.chaoxing.com/v2/apis/active/getPPTActiveInfo" +
                "?activeId=$activeId&duid=&denc=&_=${System.currentTimeMillis()}"
            val ir = client.newCall(
                Request.Builder().url(infoUrl)
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Referer", "https://mobilelearn.chaoxing.com/page/sign/endSign?activeId=$activeId")
                    .build()
            ).execute()
            JSONObject(ir.body?.string() ?: "{}").optJSONObject("data")
        }.getOrNull()
        val faceFlag = infoData?.optInt("openCheckFaceFlag", 0) ?: 0
        val needVCode = infoData?.optInt("ifNeedVCode", 0) ?: 0
        val activeType = when {
            j.has("activeType") && !j.isNull("activeType") -> j.optInt("activeType", SignActivityType.SIGN_IN)
            infoData != null && infoData.has("activeType") && !infoData.isNull("activeType") ->
                infoData.optInt("activeType", SignActivityType.SIGN_IN)
            else -> SignActivityType.SIGN_IN
        }
        val signInId = optPositiveLong(infoData, "signInId") ?: optPositiveLong(j, "signInId")
        val signOutId = optPositiveLong(infoData, "signOutId") ?: optPositiveLong(j, "signOutId")
        val signOutPublishRaw = optPositiveLong(infoData, "signOutPublishTimeStamp")
            ?: optPositiveLong(j, "signOutPublishTimeStamp")
        // 4999 是“未设置签退”的哨兵值；真实时间戳统一转成毫秒（10 位按秒处理）
        val signOutPublishAtMs = when {
            signOutPublishRaw == null || signOutPublishRaw == 4999L -> null
            signOutPublishRaw >= 100_000_000_000L -> signOutPublishRaw
            else -> signOutPublishRaw * 1000L
        }
        // 动态二维码（ifRefreshEwm=1）的当前 signCode 只出现在 signDetail，getPPTActiveInfo 里为空
        val signCode = infoData?.optString("signCode").takeUnless { it == "null" }.orEmpty()
            .ifBlank { j.optString("signCode").takeUnless { it == "null" }.orEmpty() }
        val numberCount = infoData?.optInt("numberCount", 0) ?: 0
        val ifopenAddress = infoData?.optInt("ifopenAddress", 0) ?: 0
        val locationText = infoData?.optString("locationText").takeUnless { it == "null" }?.takeIf { it.isNotBlank() }
        val locationRange = infoData?.optString("locationRange").takeUnless { it == "null" }?.takeIf { it.isNotBlank() }
        val activityExt = activityExtCache[activeId]
            ?: extractActivityExt(infoData)
            ?: extractActivityExt(j.optJSONObject("data"))
            ?: extractActivityExt(j)
        if (!activityExt.isNullOrBlank()) activityExtCache[activeId] = activityExt
        ActivityDetail(
            id = j.optLong("id"),
            name = j.optString("name", null),
            otherId = j.optInt("otherId"),
            ifPhoto = j.optInt("ifPhoto"),
            ifRefreshEwm = j.optInt("ifRefreshEwm"),
            code = j.optString("code", null),
            enc = j.optString("enc", null),
            activeType = activeType,
            openCheckFaceFlag = faceFlag,
            ifNeedVCode = needVCode,
            signCode = signCode,
            numberCount = numberCount,
            ifopenAddress = ifopenAddress,
            locationText = locationText,
            locationRange = locationRange,
            signInId = signInId,
            signOutId = signOutId,
            signOutPublishAtMs = signOutPublishAtMs,
            ext = activityExt
        )
    }

    /** 从活动列表/详情 JSON 对象中提取 ext：兼容 JSONObject、JSONArray 或已序列化字符串。 */
    private fun extractActivityExt(obj: JSONObject?): String? {
        if (obj == null || !obj.has("ext") || obj.isNull("ext")) return null
        val raw = obj.opt("ext")
        val text = when (raw) {
            is JSONObject -> raw.toString()
            is org.json.JSONArray -> raw.toString()
            is String -> raw.trim()
            else -> null
        }
        return text?.takeIf { it.isNotBlank() && it != "null" && it != "{}" && it != "[]" }
    }

    private fun optPositiveLong(obj: JSONObject?, key: String): Long? {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null
        val v = when (val raw = obj.opt(key)) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
        return v?.takeIf { it > 0L }
    }

    // ---------- 预签到 preSign（所有签到类型必需的前置） ----------

    private fun buildPreSignUrl(
        courseId: String, classId: String,
        activity: ActivityDetail, uid: Long,
        rcode: String? = null
    ): String {
        val rcodeValue = rcode?.takeIf { it.isNotBlank() } ?: if (activity.ifRefreshEwm == 1) {
            val enc = activity.enc?.takeIf { it.isNotBlank() && it != "null" }
            val code = activity.code?.takeIf { it.isNotBlank() && it != "null" }
                ?: activity.signCode.takeIf { it.isNotBlank() }
            enc?.let { "SIGNIN:aid=${activity.id}&source=15&Code=${code.orEmpty()}&enc=$it" }
        } else null
        return ("https://mobilelearn.chaoxing.com/newsign/preSign" +
            "?courseId=${courseId.ifBlank { "" }}" +
            "&classId=$classId" +
            "&activePrimaryId=${activity.id}" +
            "&general=1&sys=1&ls=1&appType=15&uid=$uid&isTeacherViewOpen=0" +
            (if (!rcodeValue.isNullOrBlank())
                "&rcode=${java.net.URLEncoder.encode(rcodeValue, "UTF-8")}"
            else ""))
    }

    private val signedAttendStatuses = setOf(1, 2, 3, 9)

    private data class SignPageState(
        val statusText: String?,
        val signed: Boolean,
        val expired: Boolean
    )

    /**
     * 解析签到页状态。
     * 学习通网页既可能用 #statuscontent 文案表示“已签到/已结束”，也可能只在脚本里写
     * primaryAttend.status / signstatus（1/2/3/9 为已签到），两种都要识别。
     */
    private fun parseSignPage(html: String): SignPageState {
        val statusText = Jsoup.parse(html).selectFirst("#statuscontent")
            ?.text()?.trim()?.replace(Regex("[\\s\\n]+"), "")
            ?.takeIf { it.isNotBlank() }
        val primaryStatus = Regex("\"primaryAttend\"\\s*:\\s*\\{[^{}]*?\"status\"\\s*:\\s*(\\d+)")
            .find(html)?.groupValues?.get(1)?.toIntOrNull()
        val signStatus = Regex("signstatus\\s*=\\s*(\\d+)")
            .find(html)?.groupValues?.get(1)?.toIntOrNull()
        val statusCode = primaryStatus ?: signStatus
        val signedByCode = statusCode != null && statusCode in signedAttendStatuses
        val signedByText = statusText?.let {
            val r = SignResult.fromRaw(it)
            r == SignResult.SUCCESS || r == SignResult.ALREADY
        } == true
        // 注意：普通签到表单页的隐藏 JS 模板里始终包含“恭喜你已完成签到”，
        // 不能据此判断已签到；只有状态码或 #statuscontent 明确表示已签到才算。
        val signed = signedByCode || signedByText
        val expired = !signed && (
            statusText?.let {
                it.contains("过期") || it.contains("结束") || it.contains("截止") || it.contains("未开始")
            } == true || html.contains("下次早点哦")
            )
        return SignPageState(statusText = statusText, signed = signed, expired = expired)
    }

    private fun parsePreSignStatus(html: String): String? {
        val state = parseSignPage(html)
        return when {
            state.signed -> state.statusText ?: "签到成功"
            !state.statusText.isNullOrBlank() -> state.statusText
            state.expired -> "签到已过期"
            else -> null
        }
    }

    suspend fun preSign(
        courseId: String, classId: String,
        activity: ActivityDetail, uid: Long,
        rcode: String? = null
    ): String? = withContext(Dispatchers.IO) {
        val preUrl = buildPreSignUrl(courseId, classId, activity, uid, rcode)
        // Referer 保持官方原签到页域名，兼容后续 stuSignajax 的权鉴校验
        lastPreSignUrl = preUrl
        Log.d(TAG, "preSign STEP1")
        val html = client.newCall(Request.Builder().url(preUrl).build()).execute().use { resp ->
            val body = resp.body?.string() ?: ""
            Log.d(TAG, "preSign STEP1 CODE=${resp.code} htmlLen=${body.length}")
            body
        }

        // R7：固定 delay(500) 改为 300~900ms 随机拟人延迟（应急模式 120~350ms）
        RequestPacer.humanDelay(effectiveAccountKey(), 300L, 900L)

        val aid = activity.id
        val analysisUrl = "https://mobilelearn.chaoxing.com/pptSign/analysis?vs=1&DB_STRATEGY=RANDOM&aid=$aid"
        val resp2 = client.newCall(Request.Builder().url(analysisUrl).build()).execute()
        val analysis = resp2.body?.string() ?: ""
        Log.d(TAG, "preSign STEP2 CODE=${resp2.code} len=${analysis.length}")
        val code = Regex("code='\\+'(.*?)'").find(analysis)?.groupValues?.get(1)
        Log.d(TAG, "preSign STEP2 codeFound=${code != null}")

        code?.let {
            val analysis2Url = "https://mobilelearn.chaoxing.com/pptSign/analysis2?DB_STRATEGY=RANDOM&code=$it"
            Log.d(TAG, "preSign STEP3")
            val resp3 = client.newCall(Request.Builder().url(analysis2Url).build()).execute()
            val body3 = resp3.body?.string() ?: ""
            Log.d(TAG, "preSign STEP3 CODE=${resp3.code} len=${body3.length}")
        }

        // R7：固定 delay(500) 改为 300~900ms 随机拟人延迟（应急模式 120~350ms）
        RequestPacer.humanDelay(effectiveAccountKey(), 300L, 900L)

        parsePreSignStatus(html)?.also { Log.e(TAG, "preSign RESULT=$it") }
    }

    /**
     * 提交后重新拉一次签到页确认服务端真实状态。
     * 返回 true=已签到；false=明确未签到/已结束；null=页面没有可判断的状态信息。
     */
    private suspend fun verifyCourseSigned(
        courseId: String, classId: String,
        activity: ActivityDetail, uid: Long
    ): Boolean? = withContext(Dispatchers.IO) {
        runCatching {
            // R7：固定 delay(1000) 改为 300~900ms 随机拟人延迟（应急模式 120~350ms）
            RequestPacer.humanDelay(effectiveAccountKey(), 300L, 900L)
            val url = buildPreSignUrl(courseId, classId, activity, uid)
            val html = client.newCall(
                Request.Builder().url(url)
                    .header("Referer", "https://mobilelearn.chaoxing.com/")
                    .build()
            ).execute().body?.string() ?: ""
            val state = parseSignPage(html)
            Log.e(TAG, "verifySigned statusText=${state.statusText} signed=${state.signed} expired=${state.expired}")
            when {
                state.signed -> true
                state.expired || !state.statusText.isNullOrBlank() -> false
                else -> null
            }
        }.getOrNull()
    }

    /** 服务端返回 success 后二次确认签到页真实状态，避免“提交成功但未落库”。 */
    private suspend fun confirmIfSuccess(result: SignResult, ctx: SignContext, classId: String): SignResult {
        if (result != SignResult.SUCCESS) return result
        return when (verifyCourseSigned(ctx.courseId, classId, ctx.activity, ctx.uid)) {
            true -> SignResult.SUCCESS
            false -> SignResult.UNCONFIRMED
            null -> SignResult.SUCCESS
        }
    }

    // ---------- stuSign 公共提交 ----------

    private suspend fun stuSign(query: String): SignResult = withContext(Dispatchers.IO) {
        val fullUrl = "https://mobilelearn.chaoxing.com/pptSign/stuSignajax?$query"
        // R14：日志不再输出完整 URL（含 uid/姓名/坐标）与响应正文
        val resp = client.newCall(
            Request.Builder().url(fullUrl).build()
        ).execute()
        val body = resp.body?.string() ?: ""
        Log.d(TAG, "stuSign CODE=${resp.code} len=${body.length}")
        parseSignResult(body)
    }

    private fun qs(vararg pairs: Pair<String, String?>): String {
        return pairs.filter { it.second != null }.joinToString("&") {
            "${it.first}=${java.net.URLEncoder.encode(it.second, "UTF-8")}"
        }
    }

    // ---------- 6 种课程签到 ----------

    suspend fun signNormal(
        activityId: Long, uid: Long, fid: String, realname: String, validate: String? = null,
        courseId: String = "", faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null
    ): SignResult = withContext(Dispatchers.IO) {
        if (faceEnc.isNullOrBlank()) {
            return@withContext stuSign(
                qs(
                    "activeId" to activityId.toString(),
                    "uid" to uid.toString(),
                    "clientip" to "",
                    "latitude" to "-1",
                    "longitude" to "-1",
                    "appType" to "15",
                    "fid" to fid,
                    "name" to realname,
                    "validate" to validate
                )
            )
        }
        val form = FormBody.Builder()
            .add("activeId", activityId.toString())
            .add("courseId", courseId)
            .add("uid", uid.toString())
            .add("clientip", "")
            .add("useragent", "")
            .add("latitude", "-1")
            .add("longitude", "-1")
            .add("appType", "15")
            .add("fid", fid.ifBlank { "0" })
            .add("name", realname)
            .add("validate", validate.orEmpty())
            .add("deviceCode", buildDeviceCode())
            .add("enc2", "")
            .addFaceSignFields(faceObjectId, faceEnc, faceCode)
            .build()
        val referer = lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign"
        val body = submitFormWithFaceConfirm(form, referer, "signNormal-face activeId=$activityId")
        val result = parseSignResult(body)
        if (result == SignResult.NEED_FACE && body.isNotBlank()) throw SignException(result, body)
        result
    }

    // 课程位置签到：必须走新版表单提交。
    // 学习通服务端会校验 locationResult（含 signToken 签名）、deviceCode 与 Referer，
    // 只传经纬度/address 的旧 GET 请求可能返回 success 但不会真正写入签到记录。
    suspend fun signLocation(
        activityId: Long, uid: Long, fid: String, realname: String, loc: SignLocation,
        courseId: String = "",
        faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null,
        validate: String? = null
    ): SignResult = withContext(Dispatchers.IO) {
        val normalized = runCatching { SignLocation.fromInput(loc.latitude, loc.longitude, loc.text) }
            .getOrElse { throw SignException(SignResult.NEED_LOCATION, it.message ?: "经纬度格式不正确") }
        // R12：位置确定后，每次点击签到都在提交前对小数点后 5、6 位随机偏移（误差 ≤10 米）
        val submitted = LocationJitter.jitter(normalized)

        val auth = ensureLocationAuth()
        if (auth == null) {
            Log.e(TAG, "signLocation: 位置鉴权信息获取失败，locationResult 将不携带 signConfig")
        }
        val locationResult = buildLocationResult(submitted, auth)
        val deviceCode = buildDeviceCode()

        val form = FormBody.Builder()
            .add("name", realname)
            .add("address", submitted.text)
            .add("activeId", activityId.toString())
            .add("courseId", courseId)
            .add("uid", uid.toString())
            .add("clientip", "")
            .add("latitude", submitted.latitude)
            .add("longitude", submitted.longitude)
            .add("fid", fid.ifBlank { "0" })
            .add("appType", "15")
            .add("ifTiJiao", "1")
            .add("validate", validate.orEmpty())
            .add("deviceCode", deviceCode)
            .add("vpProbability", "-1")
            .add("vpStrategy", "")
            .add("locationResult", locationResult)
            .addFaceSignFields(faceObjectId, faceEnc, faceCode)
            .build()

        // R14：日志不再输出精确经纬度与 uid 等敏感字段
        Log.d(TAG, "signLocation activeId=$activityId face=${!faceEnc.isNullOrBlank()} auth=${auth != null}")
        val body = submitFormWithFaceConfirm(form, lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign", "signLocation activeId=$activityId")
        val result = parseSignResult(body)
        if (result == SignResult.NEED_FACE && body.isNotBlank()) {
            throw SignException(result, body)
        }
        result
    }

    /** 学习通客户端同款设备指纹 deviceCode：对账号专属 deviceId 做 AES/ECB/PKCS5Padding 后 Base64（同账号稳定、跨账号隔离） */
    private fun buildDeviceCode(): String = identity().deviceCode

    // ---------- 位置鉴权 ----------

    private data class LocationAuth(val sc: String, val cid: String)

    @Volatile
    private var locationAuthCache: LocationAuth? = null

    @Volatile
    private var locationAuthIdentityKey: String = ""

    private fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * 取当前登录会话的 sc / cxcid。服务端用 RSA(PKCS#1 v1.5) 加密 clientId 回传，
     * 客户端用公钥做一次模幂即得设备信息；结果按账号缓存（前台客户端切换账号后自动失效重取）。
     */
    private suspend fun ensureLocationAuth(): LocationAuth? = withContext(Dispatchers.IO) {
        val identity = identity()
        val sessionKey = effectiveAccountKey()
        locationAuthCache?.takeIf { locationAuthIdentityKey == sessionKey }?.let { return@withContext it }
        val auth = runCatching {
            val deviceId = identity.deviceId
            val info = JSONObject()
                .put("app_name", "com.chaoxing.mobile")
                .put("app_ver", DeviceIdentity.APP_VER)
                .put("board", DeviceIdentity.board)
                .put("brand", DeviceIdentity.brand)
                .put("cdid", deviceId)
                .put("cdtype", DeviceIdentity.deviceModel)
                .put("cpu_ar", DeviceIdentity.cpuAr)
                .put("device_id", deviceId)
                .put("dpi", DeviceIdentity.dpi)
                .put("hardware", DeviceIdentity.hardware)
                .put("mediaDrmId", "")
                .put("oaid", identity.oaid)
                .put("os_lang", "")
                .put("os_name", "REL")
                .put("os_ver", DeviceIdentity.androidVersion)
                .put("platform", "android")
                .put("resolution", DeviceIdentity.resolution)
                .put("time_stamp", System.currentTimeMillis())
            val enc = rsaEncryptChunked(info.toString().toByteArray(Charsets.UTF_8))
                ?: return@runCatching null
            val resp = client.newCall(
                Request.Builder()
                    .url("https://sso.chaoxing.com/apis/login/userLogin4Uname.do?puid=&hddInfo=&len=")
                    .header("User-Agent", appUa())
                    .header("Accept-Language", "zh_CN")
                    .post(FormBody.Builder().add("data", enc).build())
                    .build()
            ).execute()
            val body = resp.body?.string() ?: ""
            val clientId = JSONObject(body).optJSONObject("msg")?.optString("clientId").orEmpty()
            Log.e(TAG, "ensureLocationAuth CODE=${resp.code} clientIdLen=${clientId.length}")
            if (clientId.isBlank()) return@runCatching null
            val plain = rsaPublicDecryptChunked(clientId)
            if (plain == null) {
                Log.e(TAG, "ensureLocationAuth decrypt FAILED b64Len=${clientId.length}")
                return@runCatching null
            }
            val plainStr = String(plain, Charsets.UTF_8)
            Log.d(TAG, "ensureLocationAuth decrypt OK len=${plain.size}")
            val j = JSONObject(plainStr)
            LocationAuth(j.optString("sc"), j.optString("cid"))
                .takeIf { it.sc.isNotBlank() && it.cid.isNotBlank() }
        }.getOrNull()
        if (auth != null) {
            locationAuthCache = auth
            locationAuthIdentityKey = sessionKey
        }
        Log.e(TAG, "ensureLocationAuth result=${auth != null}")
        auth
    }

    private fun rsaPublicKey(): RSAPublicKey =
        KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(Base64.decode(LOC_RSA_PUB, Base64.DEFAULT))) as RSAPublicKey

    /** RSA-1024 单块上限 117 字节，超长要分块加密后拼接（学习通客户端同款做法） */
    private fun rsaEncryptChunked(plain: ByteArray): String? = runCatching {
        val key = rsaPublicKey()
        val blockSize = (key.modulus.bitLength() + 7) / 8
        val maxChunk = blockSize - 11
        val out = ByteArrayOutputStream()
        var offset = 0
        while (offset < plain.size) {
            val len = minOf(maxChunk, plain.size - offset)
            val em = ByteArray(blockSize)
            em[1] = 2
            val random = java.security.SecureRandom()
            for (i in 2 until 2 + (blockSize - 3 - len)) {
                var b = random.nextInt(256)
                if (b == 0) b = 1
                em[i] = b.toByte()
            }
            em[2 + (blockSize - 3 - len)] = 0
            System.arraycopy(plain, offset, em, blockSize - len, len)
            val m = BigInteger(1, em).modPow(key.publicExponent, key.modulus).toByteArray()
            val fixed = ByteArray(blockSize)
            System.arraycopy(m, maxOf(0, m.size - blockSize), fixed, maxOf(0, blockSize - m.size), minOf(m.size, blockSize))
            out.write(fixed)
            offset += len
        }
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    /** 上面加密的逆过程：公钥模幂后按 PKCS#1 v1.5 去填充，逐块还原 */
    private fun rsaPublicDecryptChunked(b64: String): ByteArray? {
        return try {
            val key = rsaPublicKey()
            val blockSize = (key.modulus.bitLength() + 7) / 8
            val data = Base64.decode(b64, Base64.DEFAULT)
            val out = ByteArrayOutputStream()
            var offset = 0
            while (offset < data.size) {
                val len = minOf(blockSize, data.size - offset)
                val chunk = data.copyOfRange(offset, offset + len)
                val c = BigInteger(1, chunk)
                val m = c.modPow(key.publicExponent, key.modulus).toByteArray()
                val em = ByteArray(blockSize)
                val srcPos = maxOf(0, m.size - blockSize)
                val dstPos = maxOf(0, blockSize - m.size)
                val copyLen = minOf(m.size, blockSize)
                System.arraycopy(m, srcPos, em, dstPos, copyLen)
                var i = 0
                while (i < em.size && em[i] == 0.toByte()) i++
                val typeByte = if (i < em.size) em[i].toInt() and 0xFF else -1
                if (i + 1 >= em.size || (typeByte != 1 && typeByte != 2)) {
                    return null
                }
                i++
                while (i < em.size && em[i] != 0.toByte()) i++
                if (i + 1 > em.size) {
                    return null
                }
                val plainStart = i + 1
                out.write(em, plainStart, em.size - plainStart)
                offset += len
            }
            out.toByteArray()
        } catch (e: Exception) {
            Log.e(TAG, "rsaDecrypt EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    /**
     * locationResult 是网页直接透传的原生定位对象。signToken 的算法：
     * 把 {data(经纬度/地址), cxtime, cxcid} 按 key 排序拼成 key+value，末尾追加 sc 再 MD5。
     * auth 为空时仍生成基础定位结果，便于服务端在未强制签名时接受；有 auth 时附带 signConfig。
     */
    private fun buildLocationResult(loc: SignLocation, auth: LocationAuth?): String {
        val lat = loc.latitude.toDoubleOrNull() ?: 0.0
        val lng = loc.longitude.toDoubleOrNull() ?: 0.0
        val result = JSONObject()
            .put("result", 1)
            .put("latitude", lat)
            .put("longitude", lng)
            .put("mockData", JSONObject().put("strategy", 0).put("probability", -1))
            .put("locType", 161)
            .put("address", loc.text)
        if (auth != null) {
            val cxtime = System.currentTimeMillis().toString()
            // 官方实现里 data 里的经纬度是 JSON 数字（不是字符串），服务端会用同样格式重算 signToken
            val data = JSONObject()
                .put("latitude", lat)
                .put("longitude", lng)
                .put("address", loc.text)
                .toString()
            val signToken = md5Hex("cxcid${auth.cid}cxtime$cxtime" + "data$data" + auth.sc)
            result.put("signConfig", JSONObject()
                .put("signToken", signToken)
                .put("cxcid", auth.cid)
                .put("cxtime", cxtime))
        }
        return result.toString()
    }

    // ---------- 人脸识别（位置+人脸等签到） ----------

    private data class FaceCheckResult(val enc: String, val code: String)
    private data class FaceSignInfo(val objectId: String, val enc: String, val code: String)

    /**
     * R13：档案照片下载使用与当前账号 WebView UA 一致的客户端 UA（带 schild 与设备后缀），
     * 不再写死 Chrome/120.0.0.0 造成 UA 前后不一致。
     */
    private fun archiveFaceUa(): String = webUa()

    /**
     * 拉取当前账号已存在的档案照片（仅保存在内存中用于完成服务端 1:1 校验）。
     * 需要移动端 UA + Referer，否则 p.cldisk.com 会返回 403。
     */
    private fun readFaceResponseBytesLimited(body: okhttp3.ResponseBody, maxBytes: Long): ByteArray? {
        if (body.contentLength() > maxBytes) return null
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        try {
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (out.size().toLong() + n > maxBytes) return null
                    out.write(buffer, 0, n)
                }
            }
            return out.toByteArray()
        } finally {
            buffer.fill(0)
        }
    }

    private suspend fun downloadArchiveFaceImage(objectId: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val safeObjectId = objectId.trim()
            if (!ARCHIVE_FACE_OBJECT_ID_REGEX.matches(safeObjectId)) return@withContext null
            client.newCall(
                Request.Builder()
                    .url("https://p.cldisk.com/star4/$safeObjectId/origin.jpg")
                    .header("User-Agent", archiveFaceUa())
                    .header("Referer", "https://mobilelearn.chaoxing.com/")
                    .build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                val bytes = readFaceResponseBytesLimited(body, MAX_FACE_ARCHIVE_DOWNLOAD_BYTES) ?: return@use null
                if (bytes.size > ARCHIVE_FACE_MIN_BYTES &&
                    bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
                ) {
                    bytes
                } else {
                    bytes.fill(0)
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 将档案照片/本地参考照字节随机裁剪、旋转、调色并叠加噪声后强压缩到 ≤40KB，再追加随机尾部字节，
     * 重新上传到 pan-yz 换取全新的合法 objectId 作为 currentFaceId。
     * 全程仅在内存中处理，不落盘、不打印；上传副本用完后清零，调用方负责清零传入的原图字节。
     */
    private suspend fun uploadFaceToPan(uid: Long, rawFace: ByteArray): String = withContext(Dispatchers.IO) {
        var uploadBytes: ByteArray? = null
        var optimizedFace: ByteArray? = null
        try {
            // 每次随机裁剪/旋转/调色并叠加噪声后强压缩到 ≤40KB，再追加随机尾部字节改变 CRC，
            // 既保证每次生成新的 objectId，也避免多次人脸校验上传过于相似的图片触发平台环境异常。
            val prepared = FaceReferenceStylizer.prepare(rawFace)
                ?: FaceImageCompressor.compress(rawFace)
            Log.d(TAG, "uploadFaceToPan faceBytes ${rawFace.size}->${prepared.size}")
            if (prepared !== rawFace) optimizedFace = prepared
            val bytes = prepared.copyOf(prepared.size + 8)
            for (i in prepared.size until bytes.size) bytes[i] = kotlin.random.Random.nextInt(256).toByte()
            uploadBytes = bytes
            val token = getPanToken()
            uploadToPanV1Bytes(
                token = token,
                puid = token.puid.ifBlank { uid.toString() },
                bytes = bytes,
                filename = "face_verify_${System.currentTimeMillis()}.jpg",
                contentType = "image/jpeg",
                failResult = SignResult.NEED_FACE
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: PanUploadBlockedException) {
            throw e
        } catch (e: SignException) {
            throw e
        } catch (e: Exception) {
            throw SignException(SignResult.NEED_FACE, "上传人脸校验凭证失败：${CxHttpClient.describeError(e)}")
        } finally {
            uploadBytes?.fill(0)
            optimizedFace?.fill(0)
        }
    }

    /** 新版 pan-yz v2 签名上传（appid + nonce + timestamp + signature），人脸与签到照片共用。 */
    private suspend fun uploadV2ToPan(
        uid: Long,
        bytes: ByteArray,
        filename: String,
        contentType: String,
        failResult: SignResult,
        failLabel: String
    ): String = withContext(Dispatchers.IO) {
        val timestamp = System.currentTimeMillis().toString()
        val nonce = kotlin.random.Random.nextInt(1 shl 30).toString()
        val params = sortedMapOf(
            "appid" to PAN_UPLOAD_APP_ID,
            "nonce" to nonce,
            "timestamp" to timestamp
        )
        val signature = md5Hex(params.entries.joinToString("") { "${it.key}#${it.value}#" } + PAN_UPLOAD_SECRET).uppercase()
        val url = "https://pan-yz.chaoxing.com/upload/v2".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("appid", PAN_UPLOAD_APP_ID)
            ?.addQueryParameter("nonce", nonce)
            ?.addQueryParameter("timestamp", timestamp)
            ?.addQueryParameter("signature", signature)
            ?.build() ?: throw SignException(failResult, "上传${failLabel}失败：上传地址异常，请稍后重试")
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("file", filename, bytes.toRequestBody(contentType.toMediaTypeOrNull()))
            .addFormDataPart("puid", uid.toString())
            .build()
        try {
            client.newCall(
                Request.Builder().url(url)
                    .header("User-Agent", appUa())
                    .header("Accept-Language", "zh_CN")
                    .post(body)
                    .build()
            ).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw SignException(failResult, "上传${failLabel}失败（HTTP ${resp.code}）")
                }
                val j = runCatching { JSONObject(text) }.getOrNull()
                    ?: throw SignException(failResult, "上传${failLabel}失败：返回内容异常")
                if (isPanUploadBlocked(j)) throw PanUploadBlockedException(panBlockedMessage())
                val oid = extractPanObjectId(j)
                if (oid.isBlank()) {
                    throw SignException(
                        failResult,
                        "上传${failLabel}失败：${panJsonMessage(j).ifBlank { "云盘未返回凭证编号" }}"
                    )
                }
                oid
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PanUploadBlockedException) {
            throw e
        } catch (e: SignException) {
            throw e
        } catch (e: Exception) {
            throw SignException(failResult, "上传${failLabel}失败：${CxHttpClient.describeError(e)}")
        }
    }

    /**
     * 学习通新版签到照片上传：先校验/压缩为 <50KB、最长边 <=1280、方向正确的上传图（需要时只在临时副本上压缩），
     * 再生成扰动副本（JPEG COM / PNG tEXt / 随机尾字节），最后走上游新版 `/upload/v2` 签名上传，
     * 失败再回退旧 `/upload?_from=mobilelearn`（两条链路复用同一份扰动后字节）。
     * 全程不改动本地图库原图，避免云盘按内容/CRC 秒传回旧 objectId 触发“签到环境异常”。
     */
    suspend fun uploadFreshSignPhoto(
        uid: Long,
        sourceFile: File,
        preferredName: String? = null
    ): String = withContext(Dispatchers.IO) {
        val compressed = SignPhotoUploadCompressor.prepare(sourceFile)
        val compressedBytes = compressed.file.length()
        val payload = try {
            SignPhotoPerturber.prepare(compressed.file, preferredName)
        } finally {
            compressed.close()
        }
        Log.d(
            TAG,
            "uploadFreshSignPhoto original=${compressed.originalBytes}B compressed=${compressedBytes}B " +
                "payload=${payload.bytes.size}B ext=${payload.ext}"
        )
        var v2Error: Throwable? = null
        try {
            return@withContext uploadV2ToPan(
                uid = uid,
                bytes = payload.bytes,
                filename = payload.filename,
                contentType = payload.contentType,
                failResult = SignResult.NEED_PHOTO,
                failLabel = "签到照片"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: RiskGuardPausedException) {
            throw e
        } catch (e: PanUploadBlockedException) {
            v2Error = e
        } catch (e: SignException) {
            v2Error = e
        } catch (e: Exception) {
            v2Error = e
        }
        var v1Error: Throwable? = null
        try {
            val pan = getPanToken()
            val puid = pan.puid.ifBlank { uid.toString() }
            return@withContext uploadToPanV1Bytes(
                token = pan,
                puid = puid,
                bytes = payload.bytes,
                filename = payload.filename,
                contentType = payload.contentType
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: RiskGuardPausedException) {
            throw e
        } catch (e: PanUploadBlockedException) {
            v1Error = e
        } catch (e: Exception) {
            v1Error = e
        }
        if (v2Error is PanUploadBlockedException) throw v2Error
        if (v1Error is PanUploadBlockedException) throw v1Error
        val reason = (v1Error?.message ?: v2Error?.message ?: "云盘未返回凭证编号")
            .takeIf { it.isNotBlank() }
            ?: "云盘未返回凭证编号"
        throw SignException(SignResult.NEED_PHOTO, "上传签到照片失败：$reason")
    }

    /** 取当前账号档案照片的旧 objectId（来自 passport 档案照片配置） */
    private suspend fun fetchArchiveFaceObjectId(uid: Long): String? = withContext(Dispatchers.IO) {
        try {
            val url = "https://mobilelearn.chaoxing.com/v2/apis/sign/collectionfilephotoEnc?DB_STRATEGY=DEFAULT"
            val body = client.newCall(
                Request.Builder().url(url).header("User-Agent", appUa()).build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val responseBody = resp.body ?: return@withContext null
                readFaceResponseBytesLimited(responseBody, MAX_FACE_ARCHIVE_INFO_BYTES)
                    ?.toString(Charsets.UTF_8)
                    ?: return@withContext null
            }
            val data = JSONObject(body).optJSONObject("data") ?: return@withContext null
            val oid = data.optString("objectId").takeUnless { it == "null" }.orEmpty()
                .ifBlank { data.optString("oldObjectId").takeUnless { it == "null" }.orEmpty() }
            oid.trim().takeIf { ARCHIVE_FACE_OBJECT_ID_REGEX.matches(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** 用设备 sc/cxcid 伪造人脸活体 signToken，向 check-face-result 换取 faceEnc */
    private suspend fun requestFaceEnc(activeId: Long, faceObjectId: String, auth: LocationAuth): FaceCheckResult =
        withContext(Dispatchers.IO) {
            val cxtime = System.currentTimeMillis().toString()
            // 与原生 bw/C3026c.m4937b 一致：按 key 排序拼接 key+value 后追加 sc 做 MD5
            val signToken = md5Hex(
                "LiveDetectionStatus1collectStatus1currentFaceId${faceObjectId}" +
                    "cxcid${auth.cid}cxtime$cxtime${auth.sc}"
            )
            val faceJson = JSONObject()
                .put("currentFaceId", faceObjectId)
                .put("LiveDetectionStatus", 1)
                .put("collectStatus", 1)
                .put("cxcid", auth.cid)
                .put("cxtime", cxtime)
                .put("signToken", signToken)
                .toString()
            val url = "https://mobilelearn.chaoxing.com/pptSign/check-face-result".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("DB_STRATEGY", "PRIMARY_KEY")
                ?.addQueryParameter("STRATEGY_PARA", "activeId")
                ?.addQueryParameter("activeId", activeId.toString())
                ?.addQueryParameter("faceResult", faceJson)
                ?.build() ?: throw SignException(SignResult.NEED_FACE, "人脸校验接口地址异常，请稍后重试")
            val body = try {
                client.newCall(
                    Request.Builder().url(url)
                        .header("User-Agent", appUa())
                        .header("Referer", lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign")
                        .build()
                ).execute().use { it.body?.string().orEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SignException(SignResult.NEED_FACE, CxHttpClient.describeError(e))
            }
            val j = runCatching { JSONObject(body) }.getOrNull()
                ?: throw SignException(SignResult.NEED_FACE, "人脸校验接口返回异常: ${body.take(120)}")
            val status = j.optInt("status", j.optInt("result", 0))
            val enc = j.optString("enc").takeUnless { it == "null" }.orEmpty()
                .ifBlank { j.optString("faceEnc").takeUnless { it == "null" }.orEmpty() }
            val code = j.optString("code").takeUnless { it == "null" }.orEmpty()
            if (status == 1 && enc.isNotBlank()) return@withContext FaceCheckResult(enc, code)
            val err = j.optString("errorMsg").takeUnless { it == "null" }.orEmpty()
                .ifBlank { j.optString("msg").takeUnless { it == "null" }.orEmpty() }
            val msg = when {
                err.isNotBlank() -> err
                code.contains("CFR002") -> "人脸验证缺少设备信息（CFR002）"
                code.contains("CFR003") -> "人脸验证时间戳无效（CFR003）"
                code.contains("CFR006") -> "人脸验证签名不匹配（CFR006）"
                else -> "人脸校验未通过（${code.ifBlank { status.toString() }}）"
            }
            throw SignException(SignResult.NEED_FACE, msg)
        }

    /**
     * 准备人脸识别签到凭证：服务端会校验当前人脸与账号人脸信息的 1:1 相似度，并要求 currentFaceId 为
     * 每次新上传到 pan-yz 的合法 objectId（直接使用旧 objectId 或占位值会触发“签到环境异常”）。
     * 优先读取账号档案照；新版账号 oldObjectId 为空或下载失败时，回退到按账号保存的本地人脸参考照。
     * 仅在内存中生成随机扰动小图后上传，不采集摄像头、不落盘、不打印人脸信息。
     */
    private suspend fun prepareFaceCredential(activeId: Long, uid: Long): FaceSignInfo {
        val auth = ensureLocationAuth()
            ?: throw SignException(SignResult.NEED_FACE, "无法获取设备校验信息，暂时无法自动完成人脸校验，请稍后重试")
        val archiveId = fetchArchiveFaceObjectId(uid)?.takeIf { it.isNotBlank() }
        val archiveBytes = archiveId?.let { downloadArchiveFaceImage(it) }
        // 新版学习通完成人脸采集后 collectionfilephotoEnc 的 oldObjectId 可能为空：
        // 优先账号档案照，取不到时回退到「设置 → 人脸校验参考照」里按账号保存的本人正脸照。
        val referenceBytes = if (archiveBytes == null) {
            CxApp.instance.faceRefs.readRandom(effectiveAccountKey())
        } else null
        Log.d(TAG, "prepareFaceCredential archive=${archiveId != null} archiveLoaded=${archiveBytes != null} refLoaded=${referenceBytes != null}")
        val faceBytes = archiveBytes ?: referenceBytes
        if (faceBytes == null) {
            val message = if (archiveId != null) {
                "获取账号档案照片失败，请检查网络后重试；也可在「设置 → 人脸校验参考照」选择本人正脸照片"
            } else {
                "未获取到账号档案照片，请到「设置 → 人脸校验参考照」选择本人正脸照片（或在官方学习通完成人脸采集后重试）"
            }
            throw SignException(SignResult.NEED_FACE, message)
        }
        try {
            val objectId = try {
                uploadFaceToPan(uid, faceBytes)
            } catch (e: PanUploadBlockedException) {
                // 云盘未实名认证 / 上传额度受限时，若有档案照片原 objectId 则退回尝试换取本轮 faceEnc；
                // 若服务端拒绝，则把明确的实名认证指引交给调用方，而不是吞成笼统的“稍后重试”。
                val fallback = archiveId?.let { runCatching { requestFaceEnc(activeId, it, auth) }.getOrNull() }
                if (archiveId != null && fallback != null && fallback.enc.isNotBlank()) {
                    return FaceSignInfo(archiveId, fallback.enc, fallback.code)
                }
                throw SignException(SignResult.NEED_FACE, "上传人脸校验失败：${e.message}")
            }
            val result = requestFaceEnc(activeId, objectId, auth)
            return FaceSignInfo(objectId, result.enc, result.code)
        } finally {
            faceBytes.fill(0)
        }
    }

    private fun FormBody.Builder.addFaceSignFields(
        faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null
    ): FormBody.Builder = apply {
        add("currentFaceId", faceObjectId.orEmpty())
        add("ifCFP", if (!faceEnc.isNullOrBlank()) "1" else "0")
        add("faceEnc", faceEnc.orEmpty())
        if (!faceCode.isNullOrBlank()) add("faceCode", faceCode)
        add("faceFailConfirmed", "0")
    }

    private fun FormBody.fieldPairs(): List<Pair<String, String>> =
        (0 until size).map { name(it) to value(it) }

    /**
     * 官方签到页在扫到二维码后、提交 stuSignajax 前会先调一次 signDetail（带 msg=二维码里的 Code），
     * 用于校验二维码并建立当前签到页环境；缺少这一步时服务端可能返回“签到环境异常，请重新进入签到页”。
     */
    private suspend fun confirmQrScanEnv(activeId: Long, msg: String) = withContext(Dispatchers.IO) {
        try {
            val url = "https://mobilelearn.chaoxing.com/newsign/signDetail?activePrimaryId=$activeId&type=1&msg=" +
                java.net.URLEncoder.encode(msg, "UTF-8")
            client.newCall(
                Request.Builder().url(url)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .build()
            ).execute().close()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 环境确认失败不阻断后续提交，由服务端最终校验结果决定
        }
    }

    private suspend fun postStuSignForm(form: FormBody, referer: String, logTag: String): String =
        withContext(Dispatchers.IO) {
            val resp = client.newCall(
                Request.Builder()
                    .url(PhotoSignRequest.SIGN_URL)
                    .header("User-Agent", appUa())
                    .header("Referer", referer)
                    .header("Origin", "https://mobilelearn.chaoxing.com")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .post(form)
                    .build()
            ).execute()
            val body = resp.body?.string() ?: ""
            Log.d(TAG, "$logTag POST CODE=${resp.code} len=${body.length}")
            body
        }

    /**
     * 提交表单；按官方签到页流程自动处理：
     * - validate_<enc2>：先由服务端下发环境校验标识，再完成滑块并把 enc2 + validate 一起重提；
     * - faceFail_N：确认人脸校验结果后带 faceFailCode + faceFailConfirmed=1 重试；
     * - checkFace_<enc2>：用档案照片重新生成全新的人脸凭证（新 objectId），再带 enc2 重试。
     */
    private suspend fun submitFormWithFaceConfirm(form: FormBody, referer: String, logTag: String): String {
        var current = form
        var confirmAttempted = false
        var checkFaceAttempted = false
        var validateAttempted = false
        var lastBody = ""
        var round = 0
        while (round < 5) {
            val body = postStuSignForm(current, referer, if (round == 0) logTag else "$logTag-r$round")
            lastBody = body
            val trimmed = body.trim()

            if (trimmed.startsWith("validate_")) {
                if (validateAttempted) break
                validateAttempted = true
                val enc2 = trimmed.removePrefix("validate_").trim()
                val validate = solveCaptcha()
                val fields = current.fieldPairs()
                val builder = FormBody.Builder()
                fields.forEach { (k, v) ->
                    when (k) {
                        "enc2" -> builder.add("enc2", enc2)
                        "validate" -> builder.add("validate", validate)
                        else -> builder.add(k, v)
                    }
                }
                if (fields.none { it.first == "enc2" }) builder.add("enc2", enc2)
                if (fields.none { it.first == "validate" }) builder.add("validate", validate)
                Log.e(TAG, "$logTag validate requested, retry with enc2 len=${enc2.length} solveLen=${validate.length}")
                current = builder.build()
                round++
                continue
            }

            val failCode = FaceSignProtocol.parseFaceFailCode(trimmed)
            if (failCode != null) {
                if (confirmAttempted) break
                confirmAttempted = true
                val builder = FormBody.Builder()
                FaceSignProtocol.confirmFields(current.fieldPairs(), failCode).forEach { (k, v) -> builder.add(k, v) }
                Log.e(TAG, "$logTag faceFail=$failCode, retry with faceFailConfirmed=1")
                current = builder.build()
                round++
                continue
            }

            if (trimmed.startsWith("checkFace_")) {
                if (checkFaceAttempted) break
                checkFaceAttempted = true
                val enc2 = trimmed.removePrefix("checkFace_").trim()
                val fields = current.fieldPairs()
                val activeId = fields.firstOrNull { it.first == "activeId" }?.second?.toLongOrNull()
                val uid = fields.firstOrNull { it.first == "uid" }?.second?.toLongOrNull()
                if (activeId == null || uid == null) {
                    throw SignException(SignResult.NEED_FACE, "无法刷新当前人脸校验信息，请稍后重试")
                }
                val freshFace = prepareFaceCredential(activeId, uid)
                val builder = FormBody.Builder()
                fields.forEach { (k, v) ->
                    if (k != "enc2" && k !in FACE_FORM_FIELDS) builder.add(k, v)
                }
                builder.add("enc2", enc2)
                builder.addFaceSignFields(freshFace.objectId, freshFace.enc, freshFace.code)
                Log.e(TAG, "$logTag checkFace requested, retry with fresh face credential")
                current = builder.build()
                round++
                continue
            }

            return body
        }
        if (FaceSignProtocol.parseFaceFailCode(lastBody.trim()) != null) {
            throw SignException(SignResult.NEED_FACE, "已确认人脸校验结果，但服务端仍未接受本次签到，请稍后重试")
        }
        return lastBody
    }

    /**
     * 课程拍照签到。新版签到页要求把照片 objectId 与其他字段以 POST 表单提交到 stuSignajax，
     * 必须带 courseId、deviceCode、Referer、Origin 与 App UA；旧版只带 objectId 的 GET 会被判为无效签到。
     */
    suspend fun signPhoto(
        activityId: Long, uid: Long, fid: String, realname: String, objectId: String,
        courseId: String = "", classId: String = "", validate: String? = null,
        location: SignLocation? = null,
        faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null,
        /** 照片可现场重传时，首次失败先不上报全局风控，交由上层换新 objectId 重试一次再决定。 */
        reportRiskOnFailure: Boolean = true
    ): SignResult = withContext(Dispatchers.IO) {
        val referer = lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign"
        val normalized = location?.let { loc ->
            runCatching { SignLocation.fromInput(loc.latitude, loc.longitude, loc.text) }
                .getOrElse { throw SignException(SignResult.NEED_LOCATION, it.message ?: "经纬度格式不正确") }
        }
        // R12：每次提交前对经纬度小数第 5、6 位随机偏移（误差 ≤10 米）
        val submitted = normalized?.let { LocationJitter.jitter(it) }
        val locAuth = if (submitted != null) ensureLocationAuth() else null
        val locationJson = submitted?.let { loc ->
            JSONObject()
                .put("result", 1)
                .put("address", loc.text)
                .put("longitude", loc.longitude.toDoubleOrNull() ?: 0.0)
                .put("latitude", loc.latitude.toDoubleOrNull() ?: 0.0)
                .toString()
        }.orEmpty()
        val locationResult = submitted?.let { buildLocationResult(it, locAuth) }.orEmpty()
        val formBuilder = FormBody.Builder()
        PhotoSignRequest.fields(
            activeId = activityId, uid = uid, fid = fid, realname = realname,
            objectId = objectId, courseId = courseId, validate = validate,
            deviceCode = buildDeviceCode(),
            latitude = submitted?.latitude ?: "-1",
            longitude = submitted?.longitude ?: "-1",
            address = submitted?.text.orEmpty(),
            locationJson = locationJson,
            locationResult = locationResult
        ).forEach { (key, value) -> formBuilder.add(key, value) }
        formBuilder.addFaceSignFields(faceObjectId, faceEnc, faceCode)
        val body = submitFormWithFaceConfirm(
            formBuilder.build(), referer,
            "signPhoto activeId=$activityId courseId=$courseId oidLen=${objectId.length} loc=${normalized != null}"
        )
        if (body.trim().equals("false", ignoreCase = true)) {
            throw SignException(SignResult.UNKNOWN, "服务端未接受本次拍照签到，请确认活动仍在进行后重试")
        }
        val result = parseSignResult(body, reportRiskOnFailure = reportRiskOnFailure)
        if ((result == SignResult.NEED_FACE || result == SignResult.LOCATION_OUT_OF_RANGE ||
                result == SignResult.NEED_LOCATION) && body.isNotBlank()) throw SignException(result, body)
        result
    }

    /**
     * 签到码 / 手势签到共用同一套校验与提交协议。
     * 先 GET checkSignCode 校验（失败时把服务端 errorMsg 透传给界面），
     * 再按官方签到页的 POST 表单提交 stuSignajax：必须带 courseId、deviceCode、
     * Referer 和 App UA，经纬度未定位时固定传 -1（旧版 GET + 空经纬度会被拦截）。
     * 手势的 signCode 是九宫格编码，比如 "123578" 代表顺序。
     */
    suspend fun signWithCode(
        activityId: Long, uid: Long, fid: String, realname: String, signCode: String,
        courseId: String = "", validate: String? = null, skipCheck: Boolean = false,
        location: SignLocation? = null,
        faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null
    ): SignResult = withContext(Dispatchers.IO) {
        val code = signCode.trim()
        val referer = lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign"
        val normalized = location?.let { loc ->
            runCatching { SignLocation.fromInput(loc.latitude, loc.longitude, loc.text) }
                .getOrElse { throw SignException(SignResult.NEED_LOCATION, it.message ?: "经纬度格式不正确") }
        }
        // R12：每次提交前对经纬度小数第 5、6 位随机偏移（误差 ≤10 米）
        val submitted = normalized?.let { LocationJitter.jitter(it) }
        val locAuth = if (submitted != null) ensureLocationAuth() else null
        val locationJson = submitted?.let { loc ->
            JSONObject()
                .put("result", 1)
                .put("address", loc.text)
                .put("longitude", loc.longitude.toDoubleOrNull() ?: 0.0)
                .put("latitude", loc.latitude.toDoubleOrNull() ?: 0.0)
                .toString()
        }.orEmpty()
        val locationResult = submitted?.let { buildLocationResult(it, locAuth) }.orEmpty()
        if (!skipCheck) {
            val checkUrl = "https://mobilelearn.chaoxing.com/widget/sign/pcStuSignController/checkSignCode?" +
                qs("activeId" to activityId.toString(), "signCode" to code)
            Log.e(TAG, "checkSignCode GET activeId=$activityId")
            val checkResp = client.newCall(
                Request.Builder().url(checkUrl)
                    .header("User-Agent", appUa())
                    .header("Referer", referer)
                    .build()
            ).execute()
            val checkBody = checkResp.body?.string() ?: "{}"
            Log.e(TAG, "checkSignCode CODE=${checkResp.code} bodyLen=${checkBody.length}")
            val j = runCatching { JSONObject(checkBody) }.getOrNull() ?: JSONObject()
            if (j.optInt("result") != 1) {
                val msg = j.optString("errorMsg").ifBlank { "签到码或手势验证失败" }
                // R2：先归类平台风控信号（验证码/限流/版本门/登录失效），其余再按签到码错误处理
                val signal = RiskSignalClassifier.classify(msg)
                if (signal != null && signal in setOf(
                        SignResult.LIMITING, SignResult.FREQUENCY_LIMIT, SignResult.VERSION_GATE,
                        SignResult.ENVIRONMENT_ERROR, SignResult.AUTH_FAILED, SignResult.NEED_VALIDATE
                    )
                ) {
                    throw riskException(signal, msg)
                }
                throw SignException(SignResult.CODE_INVALID, msg)
            }
            // R7：验证码校验失败后的重试间隔也纳入应急节奏控制
            RequestPacer.humanDelay(effectiveAccountKey(), 150L, 350L)
        }

        val form = FormBody.Builder()
            .add("activeId", activityId.toString())
            .add("courseId", courseId)
            .add("uid", uid.toString())
            .add("clientip", "")
            .add("latitude", submitted?.latitude ?: "-1")
            .add("longitude", submitted?.longitude ?: "-1")
            .add("appType", "15")
            .add("fid", fid.ifBlank { "0" })
            .add("name", realname)
            .add("signCode", code)
            .add("validate", validate.orEmpty())
            .add("deviceCode", buildDeviceCode())
            .add("useragent", "")
            .add("enc2", "")
            .add("location", locationJson)
            .add("locationResult", locationResult)
            .addFaceSignFields(faceObjectId, faceEnc, faceCode)
            .build()
        val body = submitFormWithFaceConfirm(form, referer, "signWithCode activeId=$activityId loc=${normalized != null}")
        val result = parseSignResult(body)
        if ((result == SignResult.LOCATION_OUT_OF_RANGE || result == SignResult.NEED_LOCATION ||
                result == SignResult.NEED_FACE) && body.isNotBlank()) {
            throw SignException(result, body)
        }
        result
    }

    /**
     * 课程二维码签到。官方签到页在扫描二维码后把 enc 和其余参数以 POST 表单提交到
     * stuSignajax，必须带 deviceCode、courseId、Referer 与 App UA；旧 GET 仅带 enc 的请求会被拦截。
     */
    suspend fun signQrCode(
        activityId: Long, uid: Long, fid: String, realname: String, enc: String,
        courseId: String = "", validate: String? = null, location: SignLocation? = null,
        faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null
    ): SignResult = withContext(Dispatchers.IO) {
        val referer = lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign"
        val normalized = location?.let { loc ->
            runCatching { SignLocation.fromInput(loc.latitude, loc.longitude, loc.text) }
                .getOrElse { throw SignException(SignResult.NEED_LOCATION, it.message ?: "经纬度格式不正确") }
        }
        // R12：每次提交前对经纬度小数第 5、6 位随机偏移（误差 ≤10 米）
        val submitted = normalized?.let { LocationJitter.jitter(it) }
        val locAuth = if (submitted != null) ensureLocationAuth() else null
        val locationJson = submitted?.let { loc ->
            JSONObject()
                .put("result", 1)
                .put("address", loc.text)
                .put("longitude", loc.longitude.toDoubleOrNull() ?: 0.0)
                .put("latitude", loc.latitude.toDoubleOrNull() ?: 0.0)
                .toString()
        }.orEmpty()
        val locationResult = submitted?.let { buildLocationResult(it, locAuth) }.orEmpty()
        val form = FormBody.Builder()
            .add("enc", enc.trim())
            .add("name", realname)
            .add("activeId", activityId.toString())
            .add("courseId", courseId)
            .add("uid", uid.toString())
            .add("clientip", "")
            .add("useragent", "")
            .add("location", locationJson)
            .add("latitude", submitted?.latitude ?: "-1")
            .add("longitude", submitted?.longitude ?: "-1")
            .add("fid", fid.ifBlank { "0" })
            .add("appType", "15")
            .add("deviceCode", buildDeviceCode())
            .add("vpProbability", if (normalized != null) "-1" else "")
            .add("vpStrategy", "")
            .add("enc2", "")
            .add("validate", validate.orEmpty())
            .add("locationResult", locationResult)
            .addFaceSignFields(faceObjectId, faceEnc, faceCode)
            .build()
        Log.d(TAG, "signQrCode activeId=$activityId loc=${submitted != null}")
        var body = submitFormWithFaceConfirm(form, referer, "signQrCode activeId=$activityId")
        val result = parseSignResult(body)
        if (result != SignResult.SUCCESS && result != SignResult.ALREADY && body.isNotBlank()) {
            throw SignException(result, body)
        }
        result
    }

    data class RefreshedQr(val enc: String, val signCode: String)

    /**
     * 教师端权威取码接口（page/sign/endSign 的 updateEwm 使用）。
     * 动态二维码（ifRefreshEwm=1）每次刷新 enc 都会变，旧 enc 很快被服务端判为过期；
     * 只有活动创建者/教师权限的账号能取到；学生账号会返回 result=0（无权限），此时返回 null。
     */
    suspend fun refreshQrCode(activeId: Long): RefreshedQr? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://mobilelearn.chaoxing.com/v2/apis/sign/refreshQRCode" +
                "?activeId=$activeId&time=${System.currentTimeMillis()}"
            val resp = client.newCall(
                Request.Builder().url(url)
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Referer", "https://mobilelearn.chaoxing.com/page/sign/endSign?activeId=$activeId")
                    .build()
            ).execute()
            val body = resp.body?.string() ?: return@runCatching null
            val j = JSONObject(body)
            val ok = j.optInt("result", 0) == 1 || j.optBoolean("result", false)
            if (!ok) {
                Log.e(TAG, "refreshQrCode aid=$activeId denied: ${j.optString("errorMsg")}")
                return@runCatching null
            }
            val d = j.optJSONObject("data") ?: return@runCatching null
            val enc = d.optString("enc").takeIf { it.isNotBlank() && it != "null" }
                ?: return@runCatching null
            val sc = d.optString("signCode").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            Log.e(TAG, "refreshQrCode aid=$activeId encLen=${enc.length} hasSignCode=${sc.isNotBlank()}")
            RefreshedQr(enc, sc)
        }.getOrNull()
    }

    // ---------- 防作弊滑块验证码（自动识别缺口并换取 validate） ----------

    private fun parseJsonp(body: String): JSONObject {
        val s = body.trim()
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        val json = if (start >= 0 && end > start) s.substring(start, end + 1) else s
        return JSONObject(json)
    }

    private fun grayOf(bmp: Bitmap): FloatArray {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xff
            val g = (c shr 8) and 0xff
            val b = c and 0xff
            out[i] = (r + g + b) / 3f
        }
        return out
    }

    private fun gradOf(gray: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = gray[y * w + x]
                val gx = if (x > 0) kotlin.math.abs(c - gray[y * w + x - 1]) else 0f
                val gy = if (y > 0) kotlin.math.abs(c - gray[(y - 1) * w + x]) else 0f
                out[y * w + x] = gx + gy
            }
        }
        return out
    }

    /** 用抠图 alpha 掩码在背景图上做梯度归一化互相关，定位缺口左边缘 x 偏移 */
    private fun predictSliderX(shade: Bitmap, cutout: Bitmap): Int {
        val sw = shade.width; val sh = shade.height
        val cw = cutout.width; val ch = cutout.height
        val gsh = gradOf(grayOf(shade), sw, sh)
        val gcu = gradOf(grayOf(cutout), cw, ch)
        val cutPx = IntArray(cw * ch)
        cutout.getPixels(cutPx, 0, cw, 0, 0, cw, ch)
        val maskX = ArrayList<Int>()
        val maskY = ArrayList<Int>()
        for (y in 0 until ch) {
            if (y >= sh) break
            for (x in 0 until cw) {
                val a = (cutPx[y * cw + x] ushr 24) and 0xff
                if (a > 128) { maskX.add(x); maskY.add(y) }
            }
        }
        val n = maskX.size
        if (n == 0 || sw <= cw) return 0
        var sumT = 0.0
        for (i in 0 until n) sumT += gcu[maskY[i] * cw + maskX[i]]
        val meanT = sumT / n
        var varT = 0.0
        for (i in 0 until n) {
            val d = gcu[maskY[i] * cw + maskX[i]] - meanT
            varT += d * d
        }
        if (varT <= 1e-9) return 0
        var bestScore = -2.0
        var bestX = 0
        for (off in 0..(sw - cw)) {
            var sumP = 0.0
            var sumP2 = 0.0
            for (i in 0 until n) {
                val p = gsh[maskY[i] * sw + off + maskX[i]].toDouble()
                sumP += p; sumP2 += p * p
            }
            val meanP = sumP / n
            val varP = sumP2 - n * meanP * meanP
            if (varP <= 1e-9) continue
            var dot = 0.0
            for (i in 0 until n) {
                val p = gsh[maskY[i] * sw + off + maskX[i]].toDouble()
                dot += (gcu[maskY[i] * cw + maskX[i]] - meanT) * (p - meanP)
            }
            val score = dot / kotlin.math.sqrt(varT * varP)
            if (score > bestScore) { bestScore = score; bestX = off }
        }
        Log.e(TAG, "predictSliderX bestX=$bestX score=${"%.3f".format(bestScore)}")
        return bestX
    }

    /**
     * 自动完成学习通滑块验证码：获取图片 → 本地梯度匹配缺口 x → 提交校验 → 返回 validate。
     * 全程无需用户手动拖拽，也不依赖第三方打码/模型服务。
     */
    suspend fun solveCaptcha(): String = withContext(Dispatchers.IO) {
        val captchaId = "Qt9FIw9o4pwRjOyqM6yizZBh682qN2TU"
        val type = "slide"
        val version = "1.1.20"
        val referer = lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign"
        val ua = webUa()
        var lastError = "验证码识别失败"
        for (attempt in 1..3) {
            try {
                val confUrl = "https://captcha.chaoxing.com/captcha/get/conf".toHttpUrlOrNull()!!
                    .newBuilder()
                    .addQueryParameter("callback", "cx_captcha_function")
                    .addQueryParameter("captchaId", captchaId)
                    .addQueryParameter("_", System.currentTimeMillis().toString())
                    .build()
                val confBody = client.newCall(
                    Request.Builder().url(confUrl)
                        .header("User-Agent", ua)
                        .header("Referer", referer)
                        .build()
                ).execute().body?.string() ?: ""
                val t = parseJsonp(confBody).optLong("t")
                if (t <= 0L) throw Exception("captcha conf 缺少 t")
                val captchaKey = md5Hex("$t${UUID.randomUUID()}")
                val iv = md5Hex("$captchaId$type${System.currentTimeMillis()}${UUID.randomUUID()}")
                val token = md5Hex("$t$captchaId$type$captchaKey") + ":${t + 300000L}"
                val imageUrl = "https://captcha.chaoxing.com/captcha/get/verification/image".toHttpUrlOrNull()!!
                    .newBuilder()
                    .addQueryParameter("callback", "cx_captcha_function")
                    .addQueryParameter("captchaId", captchaId)
                    .addQueryParameter("type", type)
                    .addQueryParameter("version", version)
                    .addQueryParameter("captchaKey", captchaKey)
                    .addQueryParameter("token", token)
                    .addQueryParameter("referer", referer)
                    .addQueryParameter("iv", iv)
                    .addQueryParameter("_", System.currentTimeMillis().toString())
                    .build()
                val imgBody = client.newCall(
                    Request.Builder().url(imageUrl)
                        .header("User-Agent", ua)
                        .header("Referer", referer)
                        .build()
                ).execute().body?.string() ?: ""
                var j = parseJsonp(imgBody)
                var imageToken = j.optString("token")
                if (imageToken.isBlank() || j.optInt("error", 0) == 1) {
                    throw Exception("captcha image 获取失败: ${imgBody.take(120)}")
                }
                val vo = j.optJSONObject("imageVerificationVo")
                    ?: throw Exception("captcha imageVerificationVo 缺失")
                val shadeUrl = vo.optString("shadeImage")
                val cutoutUrl = vo.optString("cutoutImage")
                val shadeBytes = client.newCall(
                    Request.Builder().url(shadeUrl)
                        .header("User-Agent", ua)
                        .header("Referer", "https://captcha.chaoxing.com/")
                        .build()
                ).execute().body?.bytes() ?: throw Exception("shadeImage 下载失败")
                val cutoutBytes = client.newCall(
                    Request.Builder().url(cutoutUrl)
                        .header("User-Agent", ua)
                        .header("Referer", "https://captcha.chaoxing.com/")
                        .build()
                ).execute().body?.bytes() ?: throw Exception("cutoutImage 下载失败")
                val shade = BitmapFactory.decodeByteArray(shadeBytes, 0, shadeBytes.size)
                    ?: throw Exception("shadeImage 解码失败")
                val cutout = BitmapFactory.decodeByteArray(cutoutBytes, 0, cutoutBytes.size)
                    ?: throw Exception("cutoutImage 解码失败")
                val x = predictSliderX(shade, cutout)
                shade.recycle(); cutout.recycle()
                val clickArr = "[{\"x\":$x}]"
                val resultUrl = "https://captcha.chaoxing.com/captcha/check/verification/result".toHttpUrlOrNull()!!
                    .newBuilder()
                    .addQueryParameter("callback", "cx_captcha_function")
                    .addQueryParameter("captchaId", captchaId)
                    .addQueryParameter("type", type)
                    .addQueryParameter("token", imageToken)
                    .addQueryParameter("textClickArr", clickArr)
                    .addQueryParameter("coordinate", "[]")
                    .addQueryParameter("runEnv", "10")
                    .addQueryParameter("version", version)
                    .addQueryParameter("t", "a")
                    .addQueryParameter("iv", iv)
                    .addQueryParameter("_", System.currentTimeMillis().toString())
                    .build()
                val resultBody = client.newCall(
                    Request.Builder().url(resultUrl)
                        .header("User-Agent", ua)
                        .header("Referer", referer)
                        .build()
                ).execute().body?.string() ?: ""
                j = parseJsonp(resultBody)
                Log.e(TAG, "solveCaptcha attempt=$attempt x=$x valid=${j.optBoolean("result", false)}")
                if (j.optInt("error", 0) == 1) {
                    lastError = j.optString("msg").ifBlank { "验证码校验失败" }
                    continue
                }
                if (j.optBoolean("result", false)) {
                    val extra = j.optString("extraData")
                    val validate = runCatching {
                        val fixed = extra.replace("\\\"", "\"")
                        JSONObject(fixed).optString("validate")
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: Regex("validate_[A-Za-z0-9_]+").find(extra)?.value
                    if (!validate.isNullOrBlank()) return@withContext validate
                    lastError = "验证码响应缺少 validate"
                } else {
                    lastError = "验证码坐标校验未通过"
                }
            } catch (e: Exception) {
                lastError = e.message ?: "验证码识别异常"
                Log.e(TAG, "solveCaptcha attempt=$attempt error: $lastError")
            }
        }
        throw SignException(SignResult.NEED_VALIDATE, lastError)
    }

    // ---------- 群发现（环信 IM） ----------

    private data class ImAccount(val username: String, val password: String)
    private data class ImSession(val token: String, val username: String, val uuid: String)

    @Volatile
    private var imSession: ImSession? = null
    private val imSessionLock = Any()

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    /** 环信账号密码可能是 16 进制 DES 密文，也可能直接是明文 */
    private fun resolveImPassword(raw: String): String {
        val s = raw.trim()
        if (s.length >= 16 && s.length % 2 == 0 && s.matches(Regex("[0-9A-Fa-f]+"))) {
            runCatching {
                val key = SecretKeySpec("SL2(M/eD".toByteArray(Charsets.UTF_8), "DES")
                val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, key)
                return String(cipher.doFinal(hexToBytes(s)), Charsets.UTF_8)
            }
        }
        return s
    }

    private suspend fun fetchImAccount(): ImAccount? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://sso.chaoxing.com/apis/login/userLogin4Uname.do?puid=&hddInfo=&len="
            val resp = client.newCall(
                Request.Builder().url(url)
                    .header("User-Agent", appUa())
                    .header("Accept-Language", "zh_CN")
                    .header("Accept", "application/json, text/plain, */*")
                    .build()
            ).execute()
            val body = resp.body?.string() ?: return@runCatching null
            val msg = JSONObject(body).optJSONObject("msg") ?: return@runCatching null
            val im = msg.optJSONObject("accountInfo")?.optJSONObject("imAccount")
                ?: return@runCatching null
            val username = im.optString("username").takeIf { it.isNotBlank() && it != "null" }
                ?: im.optString("uid").takeIf { it.isNotBlank() && it != "null" }
                ?: msg.optString("uid").takeIf { it.isNotBlank() && it != "null" }
                ?: return@runCatching null
            val pwd = im.optString("password")
            if (pwd.isBlank() || pwd == "null") return@runCatching null
            Log.d(TAG, "fetchImAccount pwdLen=${pwd.length}")
            ImAccount(username, resolveImPassword(pwd))
        }.getOrNull()
    }

    private suspend fun fetchImToken(account: ImAccount): ImSession? = withContext(Dispatchers.IO) {
        val tokenUrl = "https://a1-vip6.easemob.com/cx-dev/cxstudy/token"
        val emUa = "Easemob-SDK(Android) 4.9.0.1"
        val jsonBody = JSONObject()
            .put("grant_type", "password")
            .put("username", account.username)
            .put("password", account.password)
            .toString()
        val attempts = listOf(
            "application/x-www-form-urlencoded" to jsonBody,
            "application/json" to jsonBody,
            "application/x-www-form-urlencoded" to "grant_type=password&username=${java.net.URLEncoder.encode(account.username, "UTF-8")}&password=${java.net.URLEncoder.encode(account.password, "UTF-8")}"
        )
        for ((ct, bodyText) in attempts) {
            val result = runCatching {
                val resp = client.newCall(
                    Request.Builder().url(tokenUrl)
                        .post(bodyText.toRequestBody(ct.toMediaTypeOrNull()))
                        .header("Content-Type", ct)
                        .header("User-Agent", emUa)
                        .header("Accept", "application/json")
                        .build()
                ).execute()
                val code = resp.code
                val body = resp.body?.string() ?: ""
                if (code != 200) {
                    Log.d(TAG, "fetchImToken failed code=$code len=${body.length}")
                    return@runCatching null
                }
                val j = JSONObject(body)
                val token = j.optString("access_token").takeIf { it.isNotBlank() }
                    ?: return@runCatching null
                val user = j.optJSONObject("user")
                val uname = user?.optString("username")?.takeIf { it.isNotBlank() } ?: account.username
                val uuid = user?.optString("uuid").orEmpty()
                Log.d(TAG, "fetchImToken ok tokenLen=${token.length}")
                ImSession(token, uname, uuid)
            }.onFailure { Log.e(TAG, "fetchImToken error ct=$ct: ${it.message}") }.getOrNull()
            if (result != null) return@withContext result
        }
        null
    }

    private suspend fun ensureImSession(force: Boolean = false): ImSession? {
        if (!force) {
            synchronized(imSessionLock) { imSession }?.let { return it }
        }
        val account = fetchImAccount() ?: return null
        val session = fetchImToken(account) ?: return null
        synchronized(imSessionLock) { imSession = session }
        return session
    }

    /** 拉取当前账号加入的群聊列表（环信 joined_chatgroups） */
    suspend fun listGroups(uid: String): List<GroupBrief> = withContext(Dispatchers.IO) {
        var session = ensureImSession()
            ?: throw Exception("无法获取群聊登录凭证（环信 IM），请确认学习通登录状态后重试")
        val url = "https://a1-vip6.easemob.com/cx-dev/cxstudy/users/${session.username}/joined_chatgroups" +
            "?detail=true&version=v3&pagenum=1&pagesize=200"
        fun request(s: ImSession) = client.newCall(
            Request.Builder().url(url)
                .header("Authorization", "Bearer ${s.token}")
                .header("User-Agent", "Easemob-SDK(Android) 4.9.0.1")
                .header("Accept", "application/json")
                .build()
        ).execute()

        var resp = request(session)
        var code = resp.code
        var body = resp.body?.string() ?: ""
        // 环信 token 过期时接口返回 401：强制刷新 IM 凭证后重试一次，避免整个群列表刷新直接失败
        if (code == 401) {
            runCatching { resp.close() }
            session = ensureImSession(force = true) ?: session
            resp = request(session)
            code = resp.code
            body = resp.body?.string() ?: ""
        }
        if (code != 200) {
            Log.d(TAG, "listGroups CODE=$code len=${body.length}")
            throw Exception("拉取群聊列表失败（HTTP $code）")
        }
        val arr = JSONObject(body).optJSONArray("data") ?: return@withContext emptyList()
        val result = mutableListOf<GroupBrief>()
        val seen = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val chatId = g.optString("id").takeIf { it.isNotBlank() && it != "null" } ?: continue
            if (!seen.add(chatId)) continue
            val desc = runCatching { JSONObject(g.optString("description")) }.getOrNull()
            val courseInfo = desc?.optJSONObject("courseInfo")
            val name = g.optString("name").takeIf { it.isNotBlank() && it != "null" }
                ?: courseInfo?.optString("coursename")?.takeIf { it.isNotBlank() && it != "null" }
                ?: "群聊${chatId.takeLast(4)}"
            result += GroupBrief(chatId = chatId, name = name)
        }
        Log.d(TAG, "listGroups 返回 ${result.size} 个群聊")
        result
    }

    /**
     * 列出某个群聊里的进行中签到活动。
     * 环信消息漫游返回的 msg 是 base64 protobuf，attachmentType=15 的 att_chat_course 即签到卡片，
     * 卡片里的 aid 就是 activeId；courseInfo 非空为课程签到（走课程签到流程），否则为普通群签到。
     */
    suspend fun listGroupActivities(chatId: String): List<GroupActivityBrief> = withContext(Dispatchers.IO) {
        var session = ensureImSession()
            ?: throw Exception("无法获取群聊登录凭证（环信 IM），请确认学习通登录状态后重试")
        val roamingUrl = "https://a1-vip6.easecdn.com/cx-dev/cxstudy/users/${session.username}/messageroaming"
        val requestBody = JSONObject()
            .put("end", "-1")
            .put("queue", "${chatId}@conference.easemob.com")
            .put("start", "-1")
            .toString().toRequestBody("text/plain;charset=UTF-8".toMediaTypeOrNull())

        fun requestRoaming(s: ImSession) = client.newCall(
            Request.Builder().url(roamingUrl)
                .post(requestBody)
                .header("Authorization", "Bearer ${s.token}")
                .header("User-Agent", "Easemob-SDK(Android) 4.9.0.1")
                .header("Accept", "application/json")
                .build()
        ).execute()

        // 漫游接口偶发网络抖动/5xx 时有限重试；401 时强制刷新 IM token 后重试一次。
        var resp: okhttp3.Response? = null
        var lastError: Exception? = null
        for (attempt in 0 until 3) {
            try {
                val r = requestRoaming(session)
                when {
                    r.code == 401 && attempt == 0 -> {
                        runCatching { r.close() }
                        session = ensureImSession(force = true) ?: session
                        continue
                    }
                    r.code in 500..599 && attempt < 2 -> {
                        runCatching { r.close() }
                        RequestPacer.humanDelay(effectiveAccountKey(), 300L, 900L)
                        continue
                    }
                    else -> {
                        resp = r
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt >= 2) break
                RequestPacer.humanDelay(effectiveAccountKey(), 300L, 900L)
            }
        }
        val finalResp = resp ?: throw (lastError ?: Exception("拉取群消息失败，请稍后重试"))
        val body = finalResp.body?.string() ?: ""
        val code = finalResp.code
        if (code != 200) {
            Log.d(TAG, "listGroupActivities roaming chatId=$chatId CODE=$code len=${body.length}")
            throw Exception("拉取群消息失败（HTTP $code）")
        }
        val messages = JSONObject(body).optJSONObject("data")?.optJSONArray("msgs")
            ?: return@withContext emptyList()

        val cards = mutableListOf<ImSignCard>()
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            val msg = m.optString("msg")
            if (msg.isBlank()) continue
            runCatching { decodeImSignCards(msg) }.getOrNull()?.let { cards.addAll(it) }
        }
        // 同一 activeId 只保留最新一条卡片消息；只检查最近的卡片，避免历史签到过多时请求过多
        val unique = cards.distinctBy { it.activeId }.sortedByDescending { it.timestamp }
        val now = System.currentTimeMillis()
        val recentLimit = now - 6 * 60 * 60 * 1000L
        val candidates = unique.filter { it.timestamp <= 0L || it.timestamp >= recentLimit }.take(8)
        val result = mutableListOf<GroupActivityBrief>()
        for ((index, card) in candidates.withIndex()) {
            // R7：同一群的候选卡片详情不再背靠背连续请求，改为 300~900ms 随机拟人延迟（应急模式 120~350ms）
            if (index > 0) RequestPacer.humanDelay(effectiveAccountKey(), 300L, 900L)
            val aid = card.activeId.toString()
            // 详情偶发超时/失败时，在候选时间窗内保守判为进行中，避免长有效期签到因一次详情失败被漏掉
            val recentFallback = card.timestamp > 0L && card.timestamp >= now - 6 * 60 * 60 * 1000L
            val active: Boolean = if (card.courseId.isNotBlank() || card.classId.isNotBlank()) {
                val j = fetchCourseSignDetailRaw(card.activeId)
                if (j != null) j.optInt("status", -1) == 1 else recentFallback
            } else {
                val j = fetchGroupSignDetailRaw(aid)
                if (j == null) {
                    recentFallback
                } else {
                    val endMs = jsonTimeMs(j, "endtime").takeIf { it > 0 }
                        ?: jsonTimeMs(j, "endTime")
                    endMs <= 0 || endMs > now
                }
            }
            if (!active) continue
            result += GroupActivityBrief(
                activeId = aid,
                name = card.title.ifBlank {
                    card.atypeName.ifBlank { if (card.atype == SignActivityType.SIGN_OUT) "签退" else "签到" }
                },
                type = card.atype,
                status = 1,
                activeType = card.atype,
                subTitle = card.subTitle,
                courseId = card.courseId,
                classId = card.classId
            )
        }
        Log.e(TAG, "listGroupActivities chatId=$chatId 卡片=${cards.size} 进行中=${result.size} " +
            result.joinToString { "${it.activeId}:${it.name}:course=${it.courseId}/${it.classId}" })
        if (result.isNotEmpty()) RequestPacer.enterEmergency(effectiveAccountKey())
        result
    }

    private suspend fun fetchCourseSignDetailRaw(activeId: Long): JSONObject? = withContext(Dispatchers.IO) {
        repeat(2) { attempt ->
            val result = runCatching {
                val url = "https://mobilelearn.chaoxing.com/newsign/signDetail?activePrimaryId=$activeId&type=1"
                val resp = client.newCall(Request.Builder().url(url).build()).execute()
                val body = resp.body?.string() ?: return@runCatching null
                if (resp.code != 200 || body.isBlank() || body.trim() == "null") return@runCatching null
                JSONObject(body)
            }
            result.getOrNull()?.let { return@withContext it }
            if (attempt == 0) RequestPacer.humanDelay(effectiveAccountKey(), 250L, 600L)
        }
        null
    }

    private suspend fun fetchGroupSignDetailRaw(activeId: String): JSONObject? = withContext(Dispatchers.IO) {
        repeat(2) { attempt ->
            val result = runCatching {
                val url = "https://mobilelearn.chaoxing.com/sign/getSignDetail?id=$activeId"
                val resp = client.newCall(
                    Request.Builder().url(url)
                        .header("User-Agent", appUa())
                        .header("Referer", "https://mobilelearn.chaoxing.com/")
                        .build()
                ).execute()
                val body = resp.body?.string() ?: return@runCatching null
                if (resp.code != 200 || body.isBlank() || body.trim() == "null") return@runCatching null
                JSONObject(body)
            }
            result.getOrNull()?.let { return@withContext it }
            if (attempt == 0) RequestPacer.humanDelay(effectiveAccountKey(), 250L, 600L)
        }
        null
    }

    private fun jsonTimeMs(j: JSONObject, key: String): Long {
        val v = j.opt(key) ?: return 0L
        return when (v) {
            is JSONObject -> v.optLong("time", 0L)
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: 0L
            else -> 0L
        }
    }

    private data class ImSignCard(
        val activeId: Long,
        val title: String,
        val atypeName: String,
        val subTitle: String,
        val courseId: String,
        val classId: String,
        val timestamp: Long,
        val atype: Int = SignActivityType.SIGN_IN
    )

    /** 解码一条环信消息（base64 protobuf），提取所有 attachmentType=15 的签到卡片 */
    private fun decodeImSignCards(base64Msg: String): List<ImSignCard> {
        val bytes = Base64.decode(base64Msg, Base64.DEFAULT)
        val top = parseProtoFields(bytes)
        val timestamp = top.firstOrNull { it.field == 4 && it.wire == 0 }?.varint ?: 0L
        val body = top.firstOrNull { it.field == 6 && it.wire == 2 }?.bytes ?: return emptyList()
        val fields = parseProtoFields(body)
        val out = mutableListOf<ImSignCard>()
        for (f in fields) {
            if (f.field != 5 || f.wire != 2) continue
            val pair = parseProtoFields(f.bytes ?: continue)
            val key = pair.firstOrNull { it.field == 1 && it.wire == 2 }?.bytes
                ?.toString(Charsets.UTF_8) ?: continue
            if (key != "attachment") continue
            val value = pair.firstOrNull { it.field == 6 && it.wire == 2 }?.bytes
                ?.toString(Charsets.UTF_8) ?: continue
            val attach = runCatching { JSONObject(value) }.getOrNull() ?: continue
            if (attach.optInt("attachmentType", 0) != 15) continue
            val card = attach.optJSONObject("att_chat_course") ?: continue
            val activeId = card.optLong("aid", card.optString("aid").toLongOrNull() ?: 0L)
            if (activeId <= 0L) continue
            val atype = card.optInt("atype", 0)
            if (atype != SignActivityType.SIGN_IN && atype != SignActivityType.SIGN_OUT) continue
            val url = card.optString("url")
            val courseInfo = card.optJSONObject("courseInfo")
            val courseId = courseInfo?.optString("courseid").orEmpty().takeIf { it.isNotBlank() && it != "null" }
                ?: Regex("""[?&]courseId=([^&\s]+)""").find(url)?.groupValues?.get(1).orEmpty().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val classId = courseInfo?.optString("classid").orEmpty().takeIf { it.isNotBlank() && it != "null" }
                ?: Regex("""[?&]classId=([^&\s]+)""").find(url)?.groupValues?.get(1).orEmpty().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            out += ImSignCard(
                activeId = activeId,
                title = card.optString("title").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                atypeName = card.optString("atypeName").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                subTitle = card.optString("subTitle").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                courseId = courseId,
                classId = classId,
                timestamp = timestamp,
                atype = atype
            )
        }
        return out
    }

    // ---------- 群签到 ----------

    /** 群签到预检。返回 null 表示可以签到；返回字符串表示已签/已截止/已结束。 */
    /**
     * 群签到预检。先用 PC 端接口（只带 activeId），拿到页面后从里面解析 chatId 和类型信息。
     * 回退到 App 端接口（需要 activeId + chatId）。
     */
    suspend fun groupPreStuSign(activeId: String, chatId: String, uid: String): GroupPreResult =
        withContext(Dispatchers.IO) {
            // 先试 PC 端（chatId 从页面里抠，URL 不需要）
            val pcUrl = "https://mobilelearn.chaoxing.com/widget/sign/group/pcStuSignGroupController/preSign?activeId=$activeId"
            val pcResp = runCatching {
                client.newCall(
                    Request.Builder().url(pcUrl)
                        .header("Referer", "https://mobilelearn.chaoxing.com/")
                        .header("User-Agent", webUa())
                        .build()
                ).execute()
            }.getOrNull()
            val html = pcResp?.body?.string() ?: ""
            // R14：日志脱敏——不再输出页面 HTML 原文（可能含姓名/位置/签到参数）
            Log.d(TAG, "groupPreStuSign PC activeId=$activeId CODE=${pcResp?.code} htmlLen=${html.length}")

            // 群签详情接口能直接给出 otherId / ifPhoto，比从 HTML 猜类型更可靠（位置签到必备）
            val detailBody = runCatching {
                val resp = client.newCall(
                    Request.Builder()
                        .url("https://mobilelearn.chaoxing.com/sign/getSignDetail?id=$activeId")
                        .header("User-Agent", webUa())
                        .header("Referer", "https://mobilelearn.chaoxing.com/")
                        .build()
                ).execute()
                val b = resp.body?.string()
                if (resp.code == 200 && !b.isNullOrBlank() && b.trim() != "null") b else null
            }.getOrNull()
            val detailOtherId = GroupSignType.parseOtherId(detailBody)
            // 群签名详情可能只给 otherId=0 而不下发 ifPhoto；页面拍照标记由下面与详情取“或”兜底
            val detailIsPhoto = GroupSignType.isPhotoDetail(detailBody)
            val detailSignCode = GroupSignType.unwrapDetail(detailBody)?.get("signCode")
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                ?.takeUnless { it.isBlank() || it == "null" }?.trim().orEmpty()
            Log.e(TAG, "groupPreStuSign detail activeId=$activeId otherId=$detailOtherId ifPhoto=$detailIsPhoto hasSignCode=${detailSignCode.isNotBlank()}")

            // 从 PC 页面里抠 chatId（后续提交要用）
            val extractedChatId = Regex("""chatId[=:"']+(\d+)""").find(html)?.groupValues?.get(1)
                ?: Regex("""groupChatId[=:"']+(\d+)""").find(html)?.groupValues?.get(1)

            val st = Regex("""id="statuscontent"[^>]*>([\s\S]*?)<\/h1>""").find(html)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim()
            val hasSubmit = html.contains("stuSignajax") || html.contains("stuSign")
            val typeMatch = Regex("""if\(\(?(\d+)==\d+""").find(html)
            val type = typeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val isLocation = detectGroupLocationSign(html, type)

            // 回退：PC 端失败、需要登录，或 PC 页面里根本没有提交入口（位置签到常见）时，试 App 端
            if (html.isBlank() || html.contains("passport") || html.contains("login") ||
                (!hasSubmit && st == null)
            ) {
                val effectiveChatId = extractedChatId ?: chatId
                val appUrl = ("https://mobilelearn.chaoxing.com/sign/preStuSign" +
                    "?activeId=$activeId&code=&uid=$uid&courseId=null&classId=0&general=0" +
                    "&chatId=$effectiveChatId&appType=0&atype=null&sys=0")
                val appHtml = runCatching {
                    client.newCall(Request.Builder().url(appUrl).build()).execute().body?.string() ?: ""
                }.getOrDefault("")
                Log.e(TAG, "groupPreStuSign APP activeId=$activeId htmlLen=${appHtml.length}")
                // 不再打印签到页面关键词上下文，避免日志泄露响应体/参数。
                val appSt = Regex("""id="statuscontent"[^>]*>([\s\S]*?)<\/h1>""").find(appHtml)?.groupValues?.get(1)
                    ?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim()
                val appHas = appHtml.contains("stuSignajax")
                val appType = Regex("""if\(\(?(\d+)==\d+""").find(appHtml)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val appLocation = detectGroupLocationSign(appHtml, appType)
                val effType = detailOtherId ?: appType
                // 详情缺少 ifPhoto/ifphoto 或 otherId=0 时，必须保留页面识别出的拍照签到标记
                val effPhoto = GroupSignType.isPhotoRequired(detailBody, appHtml)
                val effLocation = if (detailOtherId != null) detailOtherId == 4 else appLocation
                Log.e(TAG, "groupPreStuSign APP result: canSubmit=$appHas type=$effType isPhoto=$effPhoto isLocation=$effLocation")
                return@withContext GroupPreResult(
                    statusContent = appSt, canSubmit = appHas, type = effType, isPhoto = effPhoto,
                    isLocation = effLocation, extractedChatId = extractedChatId, signCode = detailSignCode
                )
            }

            val effType = detailOtherId ?: type
            val effPhoto = GroupSignType.isPhotoRequired(detailBody, html)
            val effLocation = if (detailOtherId != null) detailOtherId == 4 else isLocation
            GroupPreResult(
                statusContent = st, canSubmit = hasSubmit, type = effType, isPhoto = effPhoto,
                isLocation = effLocation, extractedChatId = extractedChatId, signCode = detailSignCode
            )
        }

    /**
     * 群聊签到提交：按 Hangee 参考项目。
     * - 位置签到（有 location）：GET /sign/stuSignajax，简单 query 参数，**不传 locationResult/signToken**
     * - 拍照签到（有 objectId）：POST form，带 photoResult JSON
     * - 手势 / 签到码（有 signCode）：按官方群签 App 页协议 POST /sign/stuSignajax，query 带 signCode，body 带 locationResult
     * - 普通签到：GET query，latitude=-1 longitude=-1
     */
    suspend fun groupSubmit(
        activeId: String, chatId: String, uid: String, realname: String = "",
        location: SignLocation? = null,
        objectId: String? = null,
        photoResult: String? = null,
        fid: String = "0",
        signCode: String? = null,
        reportRiskOnFailure: Boolean = true
    ): SignResult = withContext(Dispatchers.IO) {
        val normalized = location?.let { loc ->
            runCatching { SignLocation.fromInput(loc.latitude, loc.longitude, loc.text) }
                .getOrElse { throw SignException(SignResult.NEED_LOCATION, it.message ?: "经纬度格式不正确") }
        }
        // R12：每次提交前对经纬度小数第 5、6 位随机偏移（误差 ≤10 米）
        val submitted = normalized?.let { LocationJitter.jitter(it) }

        val url = "https://mobilelearn.chaoxing.com/sign/stuSignajax"

        // 拍照签到：POST form（Hangee signPhotoGroup 模式）
        // 群聊“拍照+位置”签到同时携带位置字段与 locationResult 鉴权（与纯位置签到字段一致）
        if (objectId != null) {
            if (submitted != null) {
                val ua = appUa()
                val auth = ensureLocationAuth()
                if (auth == null) {
                    Log.e(TAG, "groupSubmit PHOTO+LOCATION: 位置鉴权信息获取失败，locationResult 将不携带 signConfig")
                }
                val locationResult = buildLocationResult(submitted, auth)
                val referer = ("https://mobilelearn.chaoxing.com/sign/preStuSign" +
                    "?activeId=$activeId&code=&uid=$uid&courseId=null&classId=0&general=0" +
                    "&chatId=${java.net.URLEncoder.encode(chatId, "UTF-8")}&appType=0&atype=null&sys=0")
                val formBuilder = FormBody.Builder()
                    .add("address", submitted.text)
                    .add("activeId", activeId)
                    .add("uid", uid)
                    .add("clientip", "")
                    .add("useragent", ua)
                    .add("latitude", submitted.latitude)
                    .add("longitude", submitted.longitude)
                    .add("fid", fid.ifBlank { "0" })
                    .add("ifTiJiao", "1")
                    .add("locationResult", locationResult)
                    .add("objectId", objectId)
                if (chatId.isNotBlank()) formBuilder.add("chatId", chatId)
                if (photoResult != null) formBuilder.add("photoResult", photoResult)
                val form = formBuilder.build()
                Log.d(TAG, "groupSubmit PHOTO+LOCATION activeId=$activeId auth=${auth != null}")
                val body = client.newCall(
                    Request.Builder()
                        .url(url)
                        .header("User-Agent", ua)
                        .header("Referer", referer)
                        .post(form)
                        .build()
                ).execute().body?.string() ?: ""
                return@withContext if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN
                else parseSignResult(body, reportRiskOnFailure = reportRiskOnFailure)
            }
            val formBuilder = FormBody.Builder()
                .add("activeId", activeId)
                .add("uid", uid)
                .add("clientip", "")
                .add("useragent", webUa())
                .add("latitude", "-1")
                .add("longitude", "-1")
                .add("fid", "0")
                .add("objectId", objectId)
            if (chatId.isNotBlank()) formBuilder.add("chatId", chatId)
            if (photoResult != null) formBuilder.add("photoResult", photoResult)
            val form = formBuilder.build()
            Log.d(TAG, "groupSubmit PHOTO activeId=$activeId")
            val body = client.newCall(
                Request.Builder().url(url).post(form).build()
            ).execute().body?.string() ?: ""
            return@withContext if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN
            else parseSignResult(body, reportRiskOnFailure = reportRiskOnFailure)
        }

        // 位置签到：新版群签页面同样要求 POST + locationResult 签名鉴权，
        // 字段与官方 /sign/preStuSign 页面一致（不传 deviceCode，否则服务端会返回 false）。
        if (submitted != null) {
            val ua = appUa()
            val auth = ensureLocationAuth()
            if (auth == null) {
                Log.e(TAG, "groupSubmit LOCATION: 位置鉴权信息获取失败，locationResult 将不携带 signConfig")
            }
            val locationResult = buildLocationResult(submitted, auth)
            val referer = ("https://mobilelearn.chaoxing.com/sign/preStuSign" +
                "?activeId=$activeId&code=&uid=$uid&courseId=null&classId=0&general=0" +
                "&chatId=${java.net.URLEncoder.encode(chatId, "UTF-8")}&appType=0&atype=null&sys=0")
            val form = FormBody.Builder()
                .add("address", submitted.text)
                .add("activeId", activeId)
                .add("uid", uid)
                .add("clientip", "")
                .add("useragent", ua)
                .add("latitude", submitted.latitude)
                .add("longitude", submitted.longitude)
                .add("fid", fid.ifBlank { "0" })
                .add("ifTiJiao", "1")
                .add("locationResult", locationResult)
                .build()
            // R14：日志不再输出精确经纬度
            Log.d(TAG, "groupSubmit LOCATION POST activeId=$activeId auth=${auth != null}")
            val body = client.newCall(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", ua)
                    .header("Referer", referer)
                    .post(form)
                    .build()
            ).execute().body?.string() ?: ""
            return@withContext if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN else parseSignResult(body)
        }

        // 手势 / 签到码：官方群签 App 页面（preStuSign）提交到 /sign/stuSignajax：
        // query 带 activeId / uid / clientip / useragent / latitude / longitude / fid / signCode / location / address，
        // 表单 body 带 locationResult（未要求定位时为空）。不携带 signCode 会被服务端判为“签到码或手势码错误”。
        if (!signCode.isNullOrBlank()) {
            val code = signCode.trim()
            val ua = appUa()
            val query = buildString {
                append("activeId=").append(java.net.URLEncoder.encode(activeId, "UTF-8"))
                append("&uid=").append(java.net.URLEncoder.encode(uid, "UTF-8"))
                append("&clientip=")
                append("&useragent=").append(java.net.URLEncoder.encode(ua, "UTF-8"))
                append("&latitude=-1&longitude=-1")
                append("&fid=").append(java.net.URLEncoder.encode(fid.ifBlank { "0" }, "UTF-8"))
                append("&signCode=").append(java.net.URLEncoder.encode(code, "UTF-8"))
                append("&location=&address=")
                if (chatId.isNotBlank()) {
                    append("&chatId=").append(java.net.URLEncoder.encode(chatId, "UTF-8"))
                }
            }
            val form = FormBody.Builder().add("locationResult", "").build()
            Log.d(TAG, "groupSubmit CODE POST activeId=$activeId codeLen=${code.length}")
            val body = client.newCall(
                Request.Builder()
                    .url("$url?$query")
                    .header("User-Agent", ua)
                    .header("Referer", "https://mobilelearn.chaoxing.com/sign/preStuSign?activeId=$activeId")
                    .post(form)
                    .build()
            ).execute().body?.string() ?: ""
            return@withContext if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN else parseSignResult(body)
        }

        // 普通签到：GET query
        val query = qs(
            "activeId" to activeId,
            "uid" to uid,
            "name" to realname,
            "clientip" to "",
            "latitude" to "-1",
            "longitude" to "-1",
            "fid" to "0",
            "appType" to "15",
        )
        val fullUrl = if (chatId.isNotBlank()) "$url?$query&chatId=${java.net.URLEncoder.encode(chatId, "UTF-8")}" else "$url?$query"
        Log.d(TAG, "groupSubmit NORMAL GET activeId=$activeId")
        val body = client.newCall(
            Request.Builder().url(fullUrl).build()
        ).execute().body?.string() ?: ""
        if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN else parseSignResult(body)
    }

    // ---------- 云盘（拍照签到上传） ----------

    suspend fun getPanToken(): PanToken = withContext(Dispatchers.IO) {
        val html = client.newCall(
            Request.Builder().url("https://pan-yz.chaoxing.com/").build()
        ).execute().body?.string() ?: ""
        val token = Regex("""const _token\s*=\s*"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: throw SignException(SignResult.AUTH_FAILED, "云盘 token 抓不到，登录态失效")
        val puid = Regex("""const currentPuid\s*=\s*"(\d+)"""").find(html)?.groupValues?.get(1) ?: ""
        PanToken(token, puid)
    }

    /** 旧版 `/upload?_from=mobilelearn` 字节上传；新签到照片仅作为 v2 失败时的兜底，并跳过额外限额预检请求。 */
    private suspend fun uploadToPanV1Bytes(
        token: PanToken,
        puid: String,
        bytes: ByteArray,
        filename: String,
        contentType: String,
        failResult: SignResult = SignResult.NEED_PHOTO
    ): String = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) {
            throw SignException(failResult, "待上传照片文件不存在或为空，请重新选择照片")
        }
        val reqBody = bytes.toRequestBody(contentType.toMediaTypeOrNull())
        val multipart = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("puid", puid)
            .addFormDataPart("_token", token.token)
            .addFormDataPart("file", filename, reqBody)
            .build()
        val url = "https://pan-yz.chaoxing.com/upload?_from=mobilelearn"
        Log.d(TAG, "uploadToPan request size=${bytes.size}")
        // 上传 POST 非幂等：不能对 IOException 盲目重试，否则“服务端已接收但响应超时”会生成重复云盘文件。
        // 单次尝试；网络/响应异常直接失败，由用户或下一次任务重新发起。
        val body: String = try {
            client.newCall(
                Request.Builder()
                    .url(url)
                    .post(multipart)
                    .build()
            ).execute().use { resp ->
                Log.d(TAG, "uploadToPan CODE=${resp.code}")
                if (!resp.isSuccessful) {
                    throw SignException(failResult, "云盘上传失败（HTTP ${resp.code}）")
                }
                resp.body?.string() ?: "{}"
            }
        } catch (e: SignException) {
            throw e
        } catch (e: RiskGuardPausedException) {
            // 必须原样抛出，不能被下面的 IOException/Exception 分支包装成普通失败。
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SignException(failResult, "云盘上传失败：${CxHttpClient.describeError(e)}")
        }
        val j = runCatching { JSONObject(body) }.getOrNull()
            ?: throw SignException(failResult, "云盘上传失败：返回内容异常")
        if (!j.optBoolean("result")) {
            if (isPanUploadBlocked(j)) throw PanUploadBlockedException(panBlockedMessage())
            throw SignException(failResult, panJsonMessage(j).ifBlank { "云盘上传失败" })
        }
        val oid = extractPanObjectId(j)
        if (oid.isBlank()) {
            throw SignException(failResult, "云盘上传失败：未返回文件凭证")
        }
        oid
    }

    // ---------- 统一分发 ----------

    data class SignContext(
        val activity: ActivityDetail,
        val uid: Long,
        val fid: String,
        val realname: String,
        val location: SignLocation? = null,
        val objectId: String? = null,
        /** 本地图库照片路径：新版流程在 preSign 之后用它现场生成扰动副本并上传，拿到全新 objectId。 */
        val photoLocalPath: String? = null,
        val signCode: String? = null,
        val qrEnc: String? = null,
        val qrCode: String? = null,
        val courseId: String = "",
        val classId: String = "",
        /** true 表示来自用户手动点击签到（非自动任务），用于 RequestPacer 的按账号短时加速。 */
        val manual: Boolean = false
    )

    /** 课程签到统一入口：自动分发到对应类型 */
    suspend fun handleCourseSign(ctx: SignContext): SignResult {
        val key = effectiveAccountKey()
        val isQr = ctx.activity.otherId == 2
        if (ctx.manual) RequestPacer.beginManualWindow(key)
        // 二维码有效期很短：整个二维码签到流程开启短时加速窗口（请求间隔 200~350ms，拟人等待 200~300ms）
        if (isQr) RequestPacer.beginFastWindow(key)
        return try {
            handleCourseSignInternal(ctx)
        } finally {
            if (isQr) RequestPacer.endFastWindow(key)
            if (ctx.manual) RequestPacer.endManualWindow(key)
        }
    }

    private suspend fun handleCourseSignInternal(ctx: SignContext): SignResult {
        Log.d(TAG, "handleCourseSign ctx: ifPhoto=${ctx.activity.ifPhoto} otherId=${ctx.activity.otherId}")
        // 预签到是所有类型的前置，签到页状态非空说明已签到/已结束/不可签，不能继续提交
        val classId = ctx.classId.ifBlank { "0" }
        var qrEncValue = if (ctx.activity.otherId == 2) {
            ctx.qrEnc?.takeIf { it.isNotBlank() && it != "null" }
                ?: ctx.activity.enc?.takeIf { it.isNotBlank() && it != "null" }
        } else null
        var qrCodeValue = if (ctx.activity.otherId == 2) {
            ctx.qrCode?.takeIf { it.isNotBlank() }
                ?: ctx.activity.code?.takeIf { it.isNotBlank() && it != "null" }
                ?: ctx.activity.signCode.takeIf { it.isNotBlank() }
        } else null
        // 没有二维码 enc 时，若账号有教师权限可直接取当前有效 enc
        if (ctx.activity.otherId == 2 && ctx.activity.ifRefreshEwm == 1 && qrEncValue == null) {
            refreshQrCode(ctx.activity.id)?.let { fresh ->
                qrEncValue = fresh.enc
                if (fresh.signCode.isNotBlank()) qrCodeValue = fresh.signCode
            }
        }
        // 官方流程顺序：先加载/预签到签到页，再用扫码得到的 msg(Code) 调 signDetail 建立本次扫码环境，最后提交 stuSignajax
        // 动态二维码预签到必须带回与本次提交一致的 enc/Code，否则页面 rcode 为 null 会被服务端拒绝
        val qrRcode = if (ctx.activity.otherId == 2 && ctx.activity.ifRefreshEwm == 1 && qrEncValue != null) {
            "SIGNIN:aid=${ctx.activity.id}&source=15&Code=${qrCodeValue.orEmpty()}&enc=$qrEncValue"
        } else null
        val status = preSign(ctx.courseId, classId, ctx.activity, ctx.uid, rcode = qrRcode)
        if (!status.isNullOrBlank()) {
            // 预签到页状态不是一次提交结果，不计入应急模式的“两次失败”计数
            val parsed = parseSignResult(status, submission = false)
            Log.d(TAG, "handleCourseSign preSign parsed=$parsed")
            val isExplicitExpired = parsed == SignResult.EXPIRED || parsed == SignResult.NO_ENTRY ||
                status.contains("结束") || status.contains("过期") || status.contains("截止")
            // 拍照签到页在未上传照片前可能返回“请先拍照/请上传照片”之类的提示，这不是已签到或已结束，需继续提交照片
            val photoHintCanContinue = parsed == SignResult.UNKNOWN && !isExplicitExpired &&
                PhotoSignRequest.canContinueAfterPreSignHint(ctx.activity.ifPhoto, status)
            if (!photoHintCanContinue) {
                return when {
                    parsed == SignResult.SUCCESS || parsed == SignResult.ALREADY -> SignResult.ALREADY
                    isExplicitExpired -> SignResult.EXPIRED
                    parsed == SignResult.AUTH_FAILED || parsed == SignResult.LIMITING ||
                        parsed == SignResult.FREQUENCY_LIMIT || parsed == SignResult.VERSION_GATE ||
                        parsed == SignResult.ENVIRONMENT_ERROR || parsed == SignResult.NEED_VALIDATE -> parsed
                    parsed != SignResult.UNKNOWN -> parsed
                    else -> SignResult.NO_ENTRY
                }
            }
        }

        // 与官方 H5 顺序保持一致：preSign 页面加载完成后再调用带 msg 的 signDetail 建立扫码环境
        if (ctx.activity.otherId == 2 && !qrCodeValue.isNullOrBlank()) {
            confirmQrScanEnv(ctx.activity.id, qrCodeValue!!)
        }

        // 验证码不预取：官方流程是先提交，由服务端返回 validate_<enc2> 后再完成滑块并带 enc2+validate 重提
        val preValidate: String? = null

        suspend fun retryWithCaptcha(first: suspend (String?) -> SignResult): SignResult {
            var r = first(preValidate)
            if (r == SignResult.NEED_VALIDATE) {
                Log.e(TAG, "服务端要求验证码校验，自动识别滑块后重试")
                val validate = solveCaptcha()
                r = first(validate)
            }
            if (r == SignResult.NEED_VALIDATE) {
                throw SignException(r, "验证码自动校验未通过，请重试")
            }
            return r
        }

        // 延迟准备人脸凭证；若详情未声明人脸但服务端返回 [face]，自动补一次带人脸凭证的重试
        var preparedFace: FaceSignInfo? = null
        suspend fun <T> withFaceRetry(call: suspend (FaceSignInfo?) -> T, needsFace: (T) -> Boolean): T {
            var face = preparedFace ?: if (ctx.activity.openCheckFaceFlag == 1) {
                prepareFaceCredential(ctx.activity.id, ctx.uid).also { preparedFace = it }
            } else null
            try {
                val r = call(face)
                if (!needsFace(r) || face != null) return r
            } catch (e: SignException) {
                if (face != null || e.result != SignResult.NEED_FACE) throw e
            }
            face = prepareFaceCredential(ctx.activity.id, ctx.uid).also { preparedFace = it }
            return call(face)
        }

        return when {
            ctx.activity.ifPhoto == 1 -> {
                val needsLocation = ctx.activity.photoRequiresLocation
                val loc = if (needsLocation) {
                    ctx.location ?: throw SignException(SignResult.NEED_LOCATION, "该拍照签到同时要求位置，请先选择签到地点")
                } else ctx.location
                val localFile = ctx.photoLocalPath?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { File(it) }
                    ?.takeIf { it.exists() && it.length() > 0L }
                var objectId = ctx.objectId?.trim().orEmpty()
                var uploadFailure: Throwable? = null
                suspend fun uploadFresh(attemptFile: File, tag: String): String {
                    val ext = if (attemptFile.absolutePath.endsWith(".png", ignoreCase = true)) "png" else "jpg"
                    return uploadFreshSignPhoto(
                        uid = ctx.uid,
                        sourceFile = attemptFile,
                        preferredName = "sign_${ctx.activity.id}_${tag}_${System.currentTimeMillis()}.$ext"
                    )
                }
                // 新版顺序：preSign 之后、stuSignajax 之前，才从本地原图生成扰动副本上传拿新 objectId
                if (localFile != null) {
                    try {
                        objectId = uploadFresh(localFile, "1")
                        Log.d(TAG, "handleCourseSign photo fresh upload ok oidLen=${objectId.length}")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RiskGuardPausedException) {
                        throw e
                    } catch (e: PanUploadBlockedException) {
                        uploadFailure = e
                    } catch (e: SignException) {
                        uploadFailure = e
                    }
                }
                if (objectId.isBlank()) {
                    // 无法现场上传且没有历史凭证可用时，保留明确失败文案
                    throw uploadFailure ?: SignException(SignResult.NEED_PHOTO, "拍照签到需要上传照片")
                }
                val canRetryFresh = localFile != null
                suspend fun submitOnce(oid: String, reportRiskOnFailure: Boolean): SignResult =
                    withFaceRetry({ face ->
                        retryWithCaptcha { v ->
                            signPhoto(
                                ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, oid,
                                courseId = ctx.courseId, classId = ctx.classId, validate = v, location = loc,
                                faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code,
                                reportRiskOnFailure = reportRiskOnFailure
                            )
                        }
                    }, { it == SignResult.NEED_FACE })

                // 首次提交：本地有可重传原图时先抑制全局风控，给“换新 objectId 重试一次”机会
                var firstResult: SignResult? = null
                var firstThrowable: SignException? = null
                try {
                    firstResult = submitOnce(objectId, reportRiskOnFailure = !canRetryFresh)
                } catch (e: SignException) {
                    if (!canRetryFresh || (e.result != SignResult.ENVIRONMENT_ERROR &&
                            e.result != SignResult.NEED_PHOTO && e.result != SignResult.UNKNOWN)) {
                        throw e
                    }
                    firstThrowable = e
                }
                val retryable = firstResult == SignResult.ENVIRONMENT_ERROR ||
                    firstResult == SignResult.NEED_PHOTO || firstResult == SignResult.UNKNOWN
                var finalResult = firstResult
                if (canRetryFresh && (retryable || firstThrowable != null)) {
                    Log.w(TAG, "handleCourseSign photo credential failed result=${firstResult ?: firstThrowable?.result}, retry fresh once")
                    val retryObjectId = try {
                        uploadFresh(localFile!!, "2")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RiskGuardPausedException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (!retryObjectId.isNullOrBlank()) {
                        finalResult = submitOnce(retryObjectId, reportRiskOnFailure = true)
                    } else if (firstResult == null && firstThrowable != null) {
                        if (firstThrowable.result == SignResult.ENVIRONMENT_ERROR) {
                            reportRisk(firstThrowable.result, "拍照签到换新照片凭证失败")
                        }
                        throw firstThrowable
                    } else if (firstResult == SignResult.ENVIRONMENT_ERROR) {
                        reportRisk(firstResult, "拍照签到换新照片凭证失败")
                    }
                } else if (canRetryFresh && firstResult != null &&
                    firstResult != SignResult.ENVIRONMENT_ERROR &&
                    RiskSignalClassifier.isGuardSignal(firstResult)) {
                    // 非照片凭证类风控（限制访问/版本门等）首次被抑制时要补报
                    reportRisk(firstResult, null)
                }
                val result = finalResult ?: throw (firstThrowable
                    ?: SignException(SignResult.UNKNOWN, "拍照签到失败"))
                confirmIfSuccess(result, ctx, classId)
            }
            ctx.activity.otherId == 4 -> {
                val loc = ctx.location ?: throw SignException(SignResult.NEED_LOCATION, "位置签到需要经纬度")
                val result = withFaceRetry({ face ->
                    retryWithCaptcha { v ->
                        signLocation(
                            ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, loc,
                            courseId = ctx.courseId,
                            faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code,
                            validate = v
                        )
                    }
                }, { it == SignResult.NEED_FACE })
                confirmIfSuccess(result, ctx, classId)
            }
            ctx.activity.otherId == 5 -> {
                // 优先使用 getPPTActiveInfo 下发的签到码（无需用户手输），手动输入值仅作兜底
                val code = ctx.signCode?.takeIf { it.isNotBlank() }
                    ?: ctx.activity.signCode.takeIf { it.isNotBlank() }
                    ?: throw SignException(SignResult.NEED_CODE, "签到码签到需要签到码")
                val loc = if (ctx.activity.ifopenAddress == 1) {
                    ctx.location ?: throw SignException(SignResult.NEED_LOCATION, "该签到设置了指定地点，请先选择签到地点")
                } else null
                val result = withFaceRetry({ face ->
                    var r = signWithCode(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, code,
                        courseId = ctx.courseId, validate = preValidate, location = loc,
                        faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                    if (r == SignResult.NEED_VALIDATE) {
                        Log.e(TAG, "签到码签到要求验证码校验，自动识别滑块后重试")
                        r = signWithCode(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, code,
                            courseId = ctx.courseId, validate = solveCaptcha(), skipCheck = true, location = loc,
                            faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                    }
                    if (r == SignResult.NEED_VALIDATE) throw SignException(r, "验证码自动校验未通过，请重试")
                    r
                }, { it == SignResult.NEED_FACE })
                confirmIfSuccess(result, ctx, classId)
            }
            ctx.activity.otherId == 3 -> {
                val code = ctx.signCode?.takeIf { it.isNotBlank() }
                    ?: ctx.activity.signCode.takeIf { it.isNotBlank() }
                    ?: throw SignException(SignResult.NEED_GESTURE, "手势签到需要手势码")
                val loc = if (ctx.activity.ifopenAddress == 1) {
                    ctx.location ?: throw SignException(SignResult.NEED_LOCATION, "该签到设置了指定地点，请先选择签到地点")
                } else null
                val result = withFaceRetry({ face ->
                    var r = signWithCode(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, code,
                        courseId = ctx.courseId, validate = preValidate, location = loc,
                        faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                    if (r == SignResult.NEED_VALIDATE) {
                        Log.e(TAG, "手势签到要求验证码校验，自动识别滑块后重试")
                        r = signWithCode(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, code,
                            courseId = ctx.courseId, validate = solveCaptcha(), skipCheck = true, location = loc,
                            faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                    }
                    if (r == SignResult.NEED_VALIDATE) throw SignException(r, "验证码自动校验未通过，请重试")
                    r
                }, { it == SignResult.NEED_FACE })
                confirmIfSuccess(result, ctx, classId)
            }
            ctx.activity.otherId == 2 -> {
                val enc = qrEncValue
                    ?: throw SignException(SignResult.NEED_QR, "二维码签到需要二维码内容或 enc")
                val loc = if (ctx.activity.ifopenAddress == 1) {
                    ctx.location ?: throw SignException(SignResult.NEED_LOCATION, "该签到设置了指定地点，请先选择签到地点")
                } else null
                val result = withFaceRetry({ face ->
                    try {
                        retryWithCaptcha { v ->
                            signQrCode(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, enc,
                                courseId = ctx.courseId, validate = v, location = loc,
                                faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                        }
                    } catch (e: SignException) {
                        // 动态二维码旧 enc 失效：有权限时刷新成当前有效 enc 后重新预签到并提交一次
                        if (e.result == SignResult.NEED_QR && ctx.activity.ifRefreshEwm == 1) {
                            val fresh = refreshQrCode(ctx.activity.id)
                            if (fresh != null && fresh.enc != enc) {
                                val newCode = fresh.signCode.ifBlank { qrCodeValue.orEmpty() }
                                val newRcode = "SIGNIN:aid=${ctx.activity.id}&source=15&Code=$newCode&enc=${fresh.enc}"
                                val st = preSign(ctx.courseId, classId, ctx.activity, ctx.uid, rcode = newRcode)
                                if (st.isNullOrBlank()) {
                                    retryWithCaptcha { v ->
                                        signQrCode(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, fresh.enc,
                                            courseId = ctx.courseId, validate = v, location = loc,
                                            faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                                    }
                                } else {
                                    throw e
                                }
                            } else {
                                throw SignException(SignResult.NEED_QR, "二维码已过期，请重新扫描最新二维码")
                            }
                        } else {
                            throw e
                        }
                    }
                }, { it == SignResult.NEED_FACE })
                confirmIfSuccess(result, ctx, classId)
            }
            ctx.activity.otherId == 0 -> {
                withFaceRetry({ face ->
                    retryWithCaptcha { v ->
                        signNormal(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, validate = v,
                            courseId = ctx.courseId,
                            faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                    }
                }, { it == SignResult.NEED_FACE })
            }
            else -> throw SignException(SignResult.UNKNOWN, "未知签到类型 otherId=${ctx.activity.otherId}")
        }
    }
}

/** 学习通云盘上传被服务端拒绝（账号未实名认证 / 未实名上传额度用尽）。 */
class PanUploadBlockedException(message: String) : Exception(message)

private fun panJsonMessage(j: JSONObject): String =
    sequenceOf("msg", "message", "errorMsg", "error")
        .map { j.optString(it) }
        .firstOrNull { it.isNotBlank() && it != "null" && it != "false" }
        .orEmpty()

private fun isPanUploadBlocked(j: JSONObject): Boolean {
    val code = j.optInt("code")
    val newCode = j.optInt("newCode")
    val msg = panJsonMessage(j)
    return code == -17 || newCode == 200020 || msg.contains("实名") || msg.contains("大小或数量")
}

private fun panBlockedMessage(): String =
    "学习通账号未完成实名认证，云盘拒绝上传（已上传文件总大小或数量超过限制）。" +
        "请打开学习通 →「我」→「云盘」按提示完成实名认证后再试；未实名情况下新版拍照签到可能无法生成新凭证。"

/** 兼容顶层 objectId、data.objectId、data.objectid 等不同云盘返回结构。 */
private fun extractPanObjectId(j: JSONObject): String {
    fun pick(obj: JSONObject?): String {
        if (obj == null) return ""
        val a = obj.optString("objectId").takeUnless { it == "null" }.orEmpty()
        if (a.isNotBlank()) return a.trim()
        val b = obj.optString("objectid").takeUnless { it == "null" }.orEmpty()
        return b.trim()
    }
    return pick(j).ifBlank { pick(j.optJSONObject("data")) }
}

data class PanToken(val token: String, val puid: String)

data class GroupPreResult(
    val statusContent: String?,
    val canSubmit: Boolean,
    val type: Int,
    val isPhoto: Boolean,
    val isLocation: Boolean = false,
    val extractedChatId: String? = null,
    /** 群签详情接口下发的签到码 / 手势轨迹（可能为空，需要用户手绘或输入） */
    val signCode: String = ""
)

/**
 * 判断群签预检页是不是"位置签到"。
 *
 * PC / App 两套预检页结构不同，`if((N==` 的正则经常抓不到类型；位置签到页面必然会渲染
 * latitude / longitude 输入框和定位结果字段，用这些稳定特征兜底，避免位置签到被误判成
 * 普通签到（用 -1 提交，必然失败）。
 */
private fun detectGroupLocationSign(html: String, type: Int): Boolean =
    type == 2 || type == 4 ||
        html.contains("位置签到") || html.contains("位置") ||
        html.contains("id=\"latitude\"", ignoreCase = true) ||
        html.contains("id='latitude'", ignoreCase = true) ||
        html.contains("paramAddress") ||
        html.contains("locationResult")

private data class ProtoField(
    val field: Int,
    val wire: Int,
    val varint: Long = 0L,
    val bytes: ByteArray? = null
)

private fun readProtoVarint(buf: ByteArray, start: Int): Pair<Long, Int> {
    var result = 0L
    var shift = 0
    var pos = start
    while (pos < buf.size) {
        val b = buf[pos++].toInt() and 0xff
        result = result or ((b and 0x7f).toLong() shl shift)
        if ((b and 0x80) == 0) return result to pos
        shift += 7
        if (shift > 63) break
    }
    throw IllegalArgumentException("invalid protobuf varint")
}

private fun parseProtoFields(buf: ByteArray): List<ProtoField> {
    val out = mutableListOf<ProtoField>()
    var pos = 0
    while (pos < buf.size) {
        val (tag, p1) = readProtoVarint(buf, pos)
        pos = p1
        val field = (tag shr 3).toInt()
        val wire = (tag and 7L).toInt()
        when (wire) {
            0 -> {
                val (v, p2) = readProtoVarint(buf, pos)
                pos = p2
                out += ProtoField(field, wire, varint = v)
            }
            2 -> {
                val (lenL, p2) = readProtoVarint(buf, pos)
                pos = p2
                val len = lenL.toInt()
                if (len < 0 || pos + len > buf.size) break
                out += ProtoField(field, wire, bytes = buf.copyOfRange(pos, pos + len))
                pos += len
            }
            1 -> pos += 8
            5 -> pos += 4
            else -> break
        }
    }
    return out
}

class SignException(val result: SignResult, message: String) : RuntimeException(message)
