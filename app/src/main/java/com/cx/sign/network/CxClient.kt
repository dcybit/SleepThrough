package com.cx.sign.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
private const val LOC_SALT = "ipL\$TkeiEmfy1gTXb2XHrdLN0a@7c^vu"

/** 学习通协议客户端。覆盖登录、课程列表、活动发现、预签到、8 种签到类型、群签到。 */
class CxClient {

    private val client get() = CxHttpClient.client

    /** 最近一次预签到页地址，位置签到提交时作为 Referer 通过服务端权鉴校验 */
    @Volatile
    private var lastPreSignUrl: String? = null

    // ---------- 登录 ----------

    suspend fun login(phone: String, pwd: String, schoolId: String = ""): LoginResult = withContext(Dispatchers.IO) {
        val url = "https://passport2.chaoxing.com/api/login?name=$phone&pwd=$pwd&schoolid=$schoolId&verify="
        try {
            val resp = client.newCall(Request.Builder().url(url).build()).execute()
            val body = resp.body?.string() ?: "{}"
            Log.d(TAG, "LOGIN_CODE=${resp.code}")
            val j = JSONObject(body)

            // SSO step 2：把 passport2 返回的 token 喂给 mobilelearn，拿 mobilelearn 域的 cookie
            val token = j.optString("token").ifBlank { j.optString("passporttoken") }
            if (token.isNotBlank()) {
                val ssoUrl = "https://mobilelearn.chaoxing.com/login?token=$token&remember=true"
                val ssoResp = client.newCall(
                    Request.Builder().url(ssoUrl)
                        .header("User-Agent", CxHttpClient.UA).build()
                ).execute()
                Log.d(TAG, "SSO mobilelearn CODE=${ssoResp.code} FINAL_URL=${ssoResp.request.url}")
                ssoResp.close()
            }
            // 同样给 group.yd 和 im 也喂一下
            val ssoTargets = listOf(
                "https://group.yd.chaoxing.com/login?token=$token",
                "https://im.chaoxing.com/login?token=$token"
            )
            for (t in ssoTargets) {
                runCatching {
                    client.newCall(
                        Request.Builder().url(t)
                            .header("User-Agent", CxHttpClient.UA).build()
                    ).execute().close()
                }
            }

            LoginResult(
                result = j.optBoolean("result"),
                uid = j.optLong("uid").takeIf { it > 0 },
                realname = j.optString("realname", null),
                schoolid = j.optString("schoolid", null),
                errorMsg = j.optString("errorMsg", null)
            )
        } catch (e: Exception) {
            val msg = "${e.javaClass.simpleName}: ${e.message}\n${e.stackTraceToString().take(500)}"
            Log.e(TAG, "LOGIN_NET_ERR $msg")
            LoginResult(result = false, uid = null, realname = null, schoolid = null, errorMsg = "网络异常: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    suspend fun parseSchoolName(): String = withContext(Dispatchers.IO) {
        val url = "http://i.chaoxing.com/base?t=${System.currentTimeMillis()}"
        val resp = client.newCall(Request.Builder().url(url).build()).execute()
        val html = resp.body?.string() ?: ""
        Jsoup.parse(html).selectFirst("#siteName")?.attr("title") ?: ""
    }

    /** 从 i.chaoxing.com/base 抓学校 fid (schoolid) */
    suspend fun fetchSchoolIdFromBase(): String = withContext(Dispatchers.IO) {
        val url = "http://i.chaoxing.com/base?t=${System.currentTimeMillis()}"
        val resp = client.newCall(Request.Builder().url(url).build()).execute()
        val html = resp.body?.string() ?: ""
        // 尝试多种格式：var fid = "xxx" / data-fid="xxx" / schoolid=xxx / const fid = xxx
        listOf(
            // i.chaoxing.com/base 实际输出的是 var siteFid = '12';
            Regex("""var\s+siteFid\s*=\s*['"]?(\d+)""", RegexOption.IGNORE_CASE),
            Regex("""var\s+fid\s*=\s*"(\d+)""""),
            Regex("""var\s+schoolid\s*=\s*"(\d+)""""),
            Regex("""data-fid\s*=\s*"(\d+)""""),
            Regex("""fid\s*[:=]\s*["']?(\d+)["']?"""),
            Regex("""schoolId\s*[:=]\s*["']?(\d+)["']?""")
        ).forEach { re ->
            re.find(html)?.groupValues?.get(1)?.let { fid ->
                Log.e(TAG, "fetchSchoolIdFromBase found fid=$fid")
                return@withContext fid
            }
        }
        // 搜 input hidden 里的 fid
        val doc = Jsoup.parse(html)
        doc.select("input[name=fid]").firstOrNull()?.attr("value")?.let { return@withContext it }
        doc.select("input[name=schoolid]").firstOrNull()?.attr("value")?.let { return@withContext it }
        Log.e(TAG, "fetchSchoolIdFromBase NOT FOUND in htmlLen=${html.length}")
        ""
    }

    // ---------- 课程 ----------

    suspend fun getCourseList(): List<Course> = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("courseType", "1")
            .add("courseFolderId", "0")
            .add("courseFolderSize", "0")
            .build()
        val resp = client.newCall(
            Request.Builder()
                .url("http://mooc1-1.chaoxing.com/visit/courselistdata")
                .post(form)
                .build()
        ).execute()
        val html = resp.body?.string() ?: ""
        val doc = Jsoup.parse(html)
        doc.select(".course").mapNotNull { el ->
            val a = el.selectFirst(".course-info a") ?: return@mapNotNull null
            val href = a.attr("href")
            val name = el.selectFirst(".course-name")?.attr("title") ?: el.selectFirst(".course-name")?.text() ?: ""
            val query = href.substringAfter('?').split("&").associate {
                val kv = it.split("=", limit = 2)
                kv[0] to (kv.getOrNull(1) ?: "")
            }
            Course(
                name = name,
                courseId = query["courseid"] ?: return@mapNotNull null,
                classId = query["clazzid"] ?: return@mapNotNull null,
                image = el.selectFirst("img")?.attr("src") ?: "",
                link = href
            )
        }
    }

    // ---------- 活动 ----------

    suspend fun activityList(fid: String, courseId: String, classId: String): List<ActivityBrief> =
        withContext(Dispatchers.IO) {
            val url = ("https://mobilelearn.chaoxing.com/v2/apis/active/student/activelist" +
                "?fid=$fid&courseId=$courseId&classId=$classId&_=${System.currentTimeMillis()}")
            val resp = client.newCall(Request.Builder().url(url).build()).execute()
            val raw = resp.body?.string() ?: "{}"
            // 检测限流
            runCatching { JSONObject(raw) }.getOrNull()?.let { j ->
                if (j.optInt("result") == 0 && j.optString("errorMsg").contains("限制")) {
                    throw SignException(SignResult.LIMITING, j.optString("errorMsg"))
                }
                if (j.optInt("result") == 0 && j.optString("errorMsg").contains("未登录")) {
                    throw SignException(SignResult.AUTH_FAILED, "登录态失效")
                }
                val list = j.optJSONObject("data")?.optJSONArray("activeList")
                list?.let { arr ->
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        val rawType = o.optInt("type", 0)
                        val activeType = if (o.has("activeType") && !o.isNull("activeType")) {
                            o.optInt("activeType", rawType)
                        } else rawType
                        ActivityBrief(
                            id = o.optLong("id"),
                            type = rawType,
                            status = o.optInt("status"),
                            activeType = activeType,
                            // 接口里 name 常为 JSON null，optString 会得到空串；转成 null 让界面和签到记录回退到 nameOne
                            name = o.optString("name").takeIf { it.isNotBlank() },
                            nameOne = o.optString("nameOne").takeIf { it.isNotBlank() }
                        )
                    }
                }
            } ?: emptyList()
        }

    suspend fun activityDetail(activeId: Long): ActivityDetail = withContext(Dispatchers.IO) {
        val url = "https://mobilelearn.chaoxing.com/newsign/signDetail?activePrimaryId=$activeId&type=1"
        val resp = client.newCall(Request.Builder().url(url).build()).execute()
        val j = JSONObject(resp.body?.string() ?: "{}")
        // signDetail 与 getPPTActiveInfo 之间加入 300~500ms 随机延迟，避免连续请求突发
        delay(Random.nextLong(300L, 501L))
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
            signOutPublishAtMs = signOutPublishAtMs
        )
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
        lastPreSignUrl = preUrl
        Log.e(TAG, "preSign STEP1 URL=$preUrl")
        val resp1 = client.newCall(Request.Builder().url(preUrl).build()).execute()
        val html = resp1.body?.string() ?: ""
        Log.e(TAG, "preSign STEP1 CODE=${resp1.code} htmlLen=${html.length}")

        kotlinx.coroutines.delay(500)

        val aid = activity.id
        val analysisUrl = "https://mobilelearn.chaoxing.com/pptSign/analysis?vs=1&DB_STRATEGY=RANDOM&aid=$aid"
        Log.e(TAG, "preSign STEP2 URL=$analysisUrl")
        val resp2 = client.newCall(Request.Builder().url(analysisUrl).build()).execute()
        val analysis = resp2.body?.string() ?: ""
        Log.e(TAG, "preSign STEP2 CODE=${resp2.code} BODY=${analysis.take(300)}")
        val code = Regex("code='\\+'(.*?)'").find(analysis)?.groupValues?.get(1)
        Log.e(TAG, "preSign STEP2 code=$code")

        code?.let {
            val analysis2Url = "https://mobilelearn.chaoxing.com/pptSign/analysis2?DB_STRATEGY=RANDOM&code=$it"
            Log.e(TAG, "preSign STEP3 URL=$analysis2Url")
            val resp3 = client.newCall(Request.Builder().url(analysis2Url).build()).execute()
            val body3 = resp3.body?.string() ?: ""
            Log.e(TAG, "preSign STEP3 CODE=${resp3.code} BODY=${body3.take(300)}")
        }

        kotlinx.coroutines.delay(500)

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
            kotlinx.coroutines.delay(1000)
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
        Log.e(TAG, "stuSign URL=$fullUrl")
        val resp = client.newCall(
            Request.Builder().url(fullUrl).build()
        ).execute()
        val body = resp.body?.string() ?: ""
        Log.e(TAG, "stuSign CODE=${resp.code} BODY=[$body]")
        SignResult.fromRaw(body)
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
        val result = SignResult.fromRaw(body)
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

        val auth = ensureLocationAuth()
        if (auth == null) {
            Log.e(TAG, "signLocation: 位置鉴权信息获取失败，locationResult 将不携带 signConfig")
        }
        val locationResult = buildLocationResult(normalized, auth)
        val deviceCode = buildDeviceCode()

        val form = FormBody.Builder()
            .add("name", realname)
            .add("address", normalized.text)
            .add("activeId", activityId.toString())
            .add("courseId", courseId)
            .add("uid", uid.toString())
            .add("clientip", "")
            .add("latitude", normalized.latitude)
            .add("longitude", normalized.longitude)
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

        Log.e(TAG, "signLocation activeId=$activityId courseId=$courseId lat=${normalized.latitude} lng=${normalized.longitude} auth=${auth != null} faceId=${faceObjectId?.take(12)} faceEncLen=${faceEnc?.length ?: 0}")
        val body = submitFormWithFaceConfirm(form, lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign", "signLocation activeId=$activityId")
        val result = SignResult.fromRaw(body)
        if (result == SignResult.NEED_FACE && body.isNotBlank()) {
            throw SignException(result, body)
        }
        result
    }

    /** 学习通客户端同款设备指纹 deviceCode：对持久化 deviceId 做 AES/ECB/PKCS5Padding 后 Base64（稳定不随机） */
    private fun buildDeviceCode(): String = DeviceIdentity.deviceCode

    // ---------- 位置鉴权 ----------

    private data class LocationAuth(val sc: String, val cid: String)

    @Volatile
    private var locationAuthCache: LocationAuth? = null

    private fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 学习通 App 的 UA：设备信息接口与位置签到接口只认带 schild 的客户端 UA（与 DeviceIdentity 同一设备档案） */
    private fun appUa(): String {
        val suffix = DeviceIdentity.appUaSuffix
        val schild = md5Hex("(schild:$LOC_SALT) $suffix")
        return "Dalvik/2.1.0 (Linux; U; Android ${DeviceIdentity.androidVersion}; " +
            "${DeviceIdentity.deviceModel} Build/${DeviceIdentity.buildId}) (schild:$schild) $suffix"
    }

    /**
     * 取当前登录会话的 sc / cxcid。服务端用 RSA(PKCS#1 v1.5) 加密 clientId 回传，
     * 客户端用公钥做一次模幂即得设备信息；结果按进程缓存。
     */
    private suspend fun ensureLocationAuth(): LocationAuth? = withContext(Dispatchers.IO) {
        locationAuthCache?.let { return@withContext it }
        val auth = runCatching {
            val deviceId = DeviceIdentity.deviceId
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
                .put("oaid", "1004")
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
        if (auth != null) locationAuthCache = auth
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

    /** 取当前账号学籍照 objectId，仅在占位凭证被服务端拒绝时作为兜底（不会上传本地照片） */
    suspend fun fetchArchiveFaceObjectId(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://mobilelearn.chaoxing.com/v2/apis/sign/collectionfilephotoEnc?DB_STRATEGY=DEFAULT"
            val body = client.newCall(
                Request.Builder().url(url).header("User-Agent", appUa()).build()
            ).execute().body?.string() ?: ""
            Log.e(TAG, "collectionfilephotoEnc BODY=[${body.take(300)}]")
            val data = JSONObject(body).optJSONObject("data") ?: return@runCatching null
            val oid = data.optString("objectId").takeUnless { it == "null" }.orEmpty()
                .ifBlank { data.optString("oldObjectId").takeUnless { it == "null" }.orEmpty() }
            oid.ifBlank { null }
        }.getOrNull()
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
            val url = "https://mobilelearn.chaoxing.com/pptSign/check-face-result".toHttpUrlOrNull()!!
                .newBuilder()
                .addQueryParameter("DB_STRATEGY", "PRIMARY_KEY")
                .addQueryParameter("STRATEGY_PARA", "activeId")
                .addQueryParameter("activeId", activeId.toString())
                .addQueryParameter("faceResult", faceJson)
                .build()
            val body = client.newCall(
                Request.Builder().url(url)
                    .header("User-Agent", appUa())
                    .header("Referer", lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign")
                    .build()
            ).execute().body?.string() ?: ""
            Log.e(TAG, "checkFaceResult activeId=$activeId faceId=${faceObjectId.take(12)} BODY=[${body.take(400)}]")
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

    /** 隐私优先的人脸凭证：优先用不含真实人脸的占位 currentFaceId 换取 faceEnc，不需要上传任何照片。 */
    private suspend fun prepareFaceSign(ctx: SignContext): FaceSignInfo? {
        if (ctx.activity.openCheckFaceFlag != 1) return null
        val auth = ensureLocationAuth()
            ?: throw SignException(SignResult.NEED_FACE, "无法获取设备校验信息，暂时无法自动完成人脸校验，请稍后重试")
        // 占位值 "1" 能通过 check-face-result 的设备签名校验；若服务端仍判定失败，
        // 后续提交会收到 faceFail_N 并自动附带 faceFailConfirmed=1 完成确认，全程不采集、不上传人脸照片。
        val candidates = LinkedHashSet<String>()
        candidates.add("1")
        ctx.faceObjectId?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
        fetchArchiveFaceObjectId()?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
        var lastError: String? = null
        for (id in candidates) {
            try {
                val result = requestFaceEnc(ctx.activity.id, id, auth)
                Log.e(TAG, "prepareFaceSign OK candidate=${id.take(12)} faceEncLen=${result.enc.length}")
                return FaceSignInfo(id, result.enc, result.code)
            } catch (e: Exception) {
                lastError = e.message
                Log.e(TAG, "prepareFaceSign candidate=${id.take(12)} failed: ${e.message}")
            }
        }
        throw SignException(
            SignResult.NEED_FACE,
            lastError?.takeIf { it.isNotBlank() } ?: "人脸识别自动校验失败，请稍后重试"
        )
    }

    private fun FormBody.Builder.addFaceSignFields(
        faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null
    ): FormBody.Builder = apply {
        add("currentFaceId", faceObjectId.orEmpty())
        add("ifCFP", "0")
        add("faceEnc", faceEnc.orEmpty())
        add("faceCode", faceCode.orEmpty())
        add("faceEncAid", "")
        add("faceFailConfirmed", "0")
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
            Log.e(TAG, "$logTag POST CODE=${resp.code} BODY=[$body]")
            body
        }

    /** 提交表单；若服务端返回 faceFail_N，自动按官方确认流程附带 faceFailConfirmed=1 重试一次。 */
    private suspend fun submitFormWithFaceConfirm(form: FormBody, referer: String, logTag: String): String {
        val firstBody = postStuSignForm(form, referer, logTag)
        val failCode = FaceSignProtocol.parseFaceFailCode(firstBody) ?: return firstBody
        Log.e(TAG, "$logTag faceFail=$failCode, retry with faceFailConfirmed=1")
        val fields = (0 until form.size).map { form.name(it) to form.value(it) }
        val builder = FormBody.Builder()
        FaceSignProtocol.confirmFields(fields, failCode).forEach { (k, v) -> builder.add(k, v) }
        val body = postStuSignForm(builder.build(), referer, "$logTag-confirm")
        if (FaceSignProtocol.parseFaceFailCode(body) != null || body.trim().equals("false", ignoreCase = true)) {
            throw SignException(SignResult.NEED_FACE, "已确认跳过人脸识别，但服务端仍未接受本次签到，请稍后重试")
        }
        return body
    }

    /**
     * 课程拍照签到。新版签到页要求把照片 objectId 与其他字段以 POST 表单提交到 stuSignajax，
     * 必须带 courseId、deviceCode、Referer、Origin 与 App UA；旧版只带 objectId 的 GET 会被判为无效签到。
     */
    suspend fun signPhoto(
        activityId: Long, uid: Long, fid: String, realname: String, objectId: String,
        courseId: String = "", classId: String = "", validate: String? = null,
        location: SignLocation? = null,
        faceObjectId: String? = null, faceEnc: String? = null, faceCode: String? = null
    ): SignResult = withContext(Dispatchers.IO) {
        val referer = lastPreSignUrl ?: "https://mobilelearn.chaoxing.com/newsign/preSign"
        val normalized = location?.let { loc ->
            runCatching { SignLocation.fromInput(loc.latitude, loc.longitude, loc.text) }
                .getOrElse { throw SignException(SignResult.NEED_LOCATION, it.message ?: "经纬度格式不正确") }
        }
        val locAuth = if (normalized != null) ensureLocationAuth() else null
        val locationJson = normalized?.let { loc ->
            JSONObject()
                .put("result", 1)
                .put("address", loc.text)
                .put("longitude", loc.longitude.toDoubleOrNull() ?: 0.0)
                .put("latitude", loc.latitude.toDoubleOrNull() ?: 0.0)
                .toString()
        }.orEmpty()
        val locationResult = normalized?.let { buildLocationResult(it, locAuth) }.orEmpty()
        val formBuilder = FormBody.Builder()
        PhotoSignRequest.fields(
            activeId = activityId, uid = uid, fid = fid, realname = realname,
            objectId = objectId, courseId = courseId, validate = validate,
            deviceCode = buildDeviceCode(),
            latitude = normalized?.latitude ?: "-1",
            longitude = normalized?.longitude ?: "-1",
            address = normalized?.text.orEmpty(),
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
        val result = SignResult.fromRaw(body)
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
        val locAuth = if (normalized != null) ensureLocationAuth() else null
        val locationJson = normalized?.let { loc ->
            JSONObject()
                .put("result", 1)
                .put("address", loc.text)
                .put("longitude", loc.longitude.toDoubleOrNull() ?: 0.0)
                .put("latitude", loc.latitude.toDoubleOrNull() ?: 0.0)
                .toString()
        }.orEmpty()
        val locationResult = normalized?.let { buildLocationResult(it, locAuth) }.orEmpty()
        if (!skipCheck) {
            val checkUrl = "https://mobilelearn.chaoxing.com/widget/sign/pcStuSignController/checkSignCode?" +
                qs("activeId" to activityId.toString(), "signCode" to code)
            Log.e(TAG, "checkSignCode GET activeId=$activityId code=$code")
            val checkResp = client.newCall(
                Request.Builder().url(checkUrl)
                    .header("User-Agent", appUa())
                    .header("Referer", referer)
                    .build()
            ).execute()
            val checkBody = checkResp.body?.string() ?: "{}"
            Log.e(TAG, "checkSignCode CODE=${checkResp.code} BODY=[$checkBody]")
            val j = runCatching { JSONObject(checkBody) }.getOrNull() ?: JSONObject()
            if (j.optInt("result") != 1) {
                val msg = j.optString("errorMsg").ifBlank { "签到码或手势验证失败" }
                throw SignException(SignResult.CODE_INVALID, msg)
            }
            kotlinx.coroutines.delay(200)
        }

        val form = FormBody.Builder()
            .add("activeId", activityId.toString())
            .add("courseId", courseId)
            .add("uid", uid.toString())
            .add("clientip", "")
            .add("latitude", normalized?.latitude ?: "-1")
            .add("longitude", normalized?.longitude ?: "-1")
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
        val result = SignResult.fromRaw(body)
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
        val locAuth = if (normalized != null) ensureLocationAuth() else null
        val locationJson = normalized?.let { loc ->
            JSONObject()
                .put("result", 1)
                .put("address", loc.text)
                .put("longitude", loc.longitude.toDoubleOrNull() ?: 0.0)
                .put("latitude", loc.latitude.toDoubleOrNull() ?: 0.0)
                .toString()
        }.orEmpty()
        val locationResult = normalized?.let { buildLocationResult(it, locAuth) }.orEmpty()
        val form = FormBody.Builder()
            .add("enc", enc.trim())
            .add("name", realname)
            .add("activeId", activityId.toString())
            .add("courseId", courseId)
            .add("uid", uid.toString())
            .add("clientip", "")
            .add("useragent", "")
            .add("location", locationJson)
            .add("latitude", normalized?.latitude ?: "-1")
            .add("longitude", normalized?.longitude ?: "-1")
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
        Log.e(TAG, "signQrCode activeId=$activityId courseId=$courseId enc=$enc loc=${normalized != null}")
        val body = submitFormWithFaceConfirm(form, referer, "signQrCode activeId=$activityId")
        val result = SignResult.fromRaw(body)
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
            Log.e(TAG, "refreshQrCode aid=$activeId enc=${enc.take(8)}.. signCode=$sc")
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
        val ua = CxHttpClient.UA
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
                Log.e(TAG, "solveCaptcha attempt=$attempt x=$x result=${resultBody.take(300)}")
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
            Log.e(TAG, "fetchImAccount username=$username pwdLen=${pwd.length}")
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
                    Log.e(TAG, "fetchImToken failed code=$code ct=$ct body=${body.take(200)}")
                    return@runCatching null
                }
                val j = JSONObject(body)
                val token = j.optString("access_token").takeIf { it.isNotBlank() }
                    ?: return@runCatching null
                val user = j.optJSONObject("user")
                val uname = user?.optString("username")?.takeIf { it.isNotBlank() } ?: account.username
                val uuid = user?.optString("uuid").orEmpty()
                Log.e(TAG, "fetchImToken ok username=$uname tokenLen=${token.length}")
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
        val session = ensureImSession()
            ?: throw Exception("无法获取群聊登录凭证（环信 IM），请确认学习通登录状态后重试")
        val url = "https://a1-vip6.easemob.com/cx-dev/cxstudy/users/${session.username}/joined_chatgroups" +
            "?detail=true&version=v3&pagenum=1&pagesize=200"
        val resp = client.newCall(
            Request.Builder().url(url)
                .header("Authorization", "Bearer ${session.token}")
                .header("User-Agent", "Easemob-SDK(Android) 4.9.0.1")
                .header("Accept", "application/json")
                .build()
        ).execute()
        val body = resp.body?.string() ?: ""
        if (resp.code != 200) {
            Log.e(TAG, "listGroups CODE=${resp.code} BODY=${body.take(300)}")
            throw Exception("拉取群聊列表失败（HTTP ${resp.code}）")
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
        Log.e(TAG, "listGroups 返回 ${result.size} 个群聊: ${result.joinToString { "${it.name}(${it.chatId})" }}")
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

        var resp = requestRoaming(session)
        if (resp.code == 401) {
            runCatching { resp.close() }
            session = ensureImSession(force = true) ?: session
            resp = requestRoaming(session)
        }
        val body = resp.body?.string() ?: ""
        val code = resp.code
        if (code != 200) {
            Log.e(TAG, "listGroupActivities roaming chatId=$chatId CODE=$code BODY=${body.take(300)}")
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
            // 同一群的候选卡片详情不再背靠背连续请求：拉取间隔加入随机延迟
            if (index > 0) delay(Random.nextLong(250L, 601L))
            val aid = card.activeId.toString()
            // 接口偶发超时时，用「卡片发布时间很近」兜底，避免把正在进行中的签到漏掉
            val recentFallback = card.timestamp > 0L && card.timestamp >= now - 2 * 60 * 60 * 1000L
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
        result
    }

    private suspend fun fetchCourseSignDetailRaw(activeId: Long): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://mobilelearn.chaoxing.com/newsign/signDetail?activePrimaryId=$activeId&type=1"
            val resp = client.newCall(Request.Builder().url(url).build()).execute()
            val body = resp.body?.string() ?: return@runCatching null
            if (body.isBlank() || body.trim() == "null") return@runCatching null
            JSONObject(body)
        }.getOrNull()
    }

    private suspend fun fetchGroupSignDetailRaw(activeId: String): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://mobilelearn.chaoxing.com/sign/getSignDetail?id=$activeId"
            val resp = client.newCall(
                Request.Builder().url(url)
                    .header("User-Agent", appUa())
                    .header("Referer", "https://mobilelearn.chaoxing.com/")
                    .build()
            ).execute()
            val body = resp.body?.string() ?: return@runCatching null
            if (body.isBlank() || body.trim() == "null") return@runCatching null
            JSONObject(body)
        }.getOrNull()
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
                        .header("User-Agent", CxHttpClient.UA)
                        .build()
                ).execute()
            }.getOrNull()
            val html = pcResp?.body?.string() ?: ""
            val preview = html.take(500).replace(Regex("\\s+"), " ")
            Log.e(TAG, "groupPreStuSign PC activeId=$activeId CODE=${pcResp?.code} htmlLen=${html.length}")
            Log.e(TAG, "groupPreStuSign PC HTML=$preview")
            // 分批打完整 HTML
            val chunk = 800
            for (i in 0 until html.length step chunk) {
                val seg = html.substring(i, minOf(i + chunk, html.length))
                Log.e(TAG, "groupPreStuSign PC HTML[$i..${i+seg.length}]=${seg.replace('\n',' ')}")
            }

            // 群签详情接口能直接给出 otherId / ifPhoto，比从 HTML 猜类型更可靠（位置签到必备）
            val detailJson = runCatching {
                val resp = client.newCall(
                    Request.Builder()
                        .url("https://mobilelearn.chaoxing.com/sign/getSignDetail?id=$activeId")
                        .header("User-Agent", CxHttpClient.UA)
                        .header("Referer", "https://mobilelearn.chaoxing.com/")
                        .build()
                ).execute()
                val b = resp.body?.string()
                if (resp.code == 200 && !b.isNullOrBlank() && b.trim() != "null") JSONObject(b) else null
            }.getOrNull()
            val detailOtherId = detailJson?.optInt("otherId", -1)?.takeIf { it >= 0 }
            val detailIsPhoto = detailJson?.optInt("ifPhoto", 0) == 1
            Log.e(TAG, "groupPreStuSign detail activeId=$activeId otherId=$detailOtherId ifPhoto=$detailIsPhoto")

            // 从 PC 页面里抠 chatId（后续提交要用）
            val extractedChatId = Regex("""chatId[=:"']+(\d+)""").find(html)?.groupValues?.get(1)
                ?: Regex("""groupChatId[=:"']+(\d+)""").find(html)?.groupValues?.get(1)

            val st = Regex("""id="statuscontent"[^>]*>([\s\S]*?)<\/h1>""").find(html)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim()
            val hasSubmit = html.contains("stuSignajax") || html.contains("stuSign")
            val typeMatch = Regex("""if\(\(?(\d+)==\d+""").find(html)
            val type = typeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val isPhoto = Regex("""input\s+type="file"""", RegexOption.IGNORE_CASE).containsMatchIn(html) ||
                html.contains("拍照") || html.contains("上传照片")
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
                Log.e(TAG, "groupPreStuSign APP activeId=$activeId CODE htmlLen=${appHtml.length}")
                // 审计/调试用的 HTML 落盘代码已移除，避免向共享存储写入签到页面数据
                // 搜 paramToken / _signk / _csign / locationResult 上下文
                val keywords = listOf("paramToken", "_signk", "_csign", "locationResult", "_signt", "_cxcid", "_cxtime")
                for (kw in keywords) {
                    var searchFrom = 0
                    var hitCount = 0
                    while (true) {
                        val kwIdx = appHtml.indexOf(kw, searchFrom)
                        if (kwIdx < 0 || hitCount >= 3) break
                        val ctxStart = maxOf(0, kwIdx - 200)
                        val ctxEnd = minOf(appHtml.length, kwIdx + 300)
                        val ctx = appHtml.substring(ctxStart, ctxEnd).replace('\n', ' ')
                        Log.e(TAG, "APP_KW[$kw#$hitCount] $ctx")
                        searchFrom = kwIdx + kw.length
                        hitCount++
                    }
                }
                // 搜 stuSignajax 前后 context
                val idx = appHtml.indexOf("stuSignajax")
                if (idx >= 0) {
                    val before = appHtml.substring(maxOf(0, idx - 5000), idx)
                    val after = appHtml.substring(idx, minOf(appHtml.length, idx + 2000))
                    val chunk = 800
                    for (ci in 0 until before.length step chunk) {
                        val seg = before.substring(ci, minOf(ci + chunk, before.length))
                        Log.e(TAG, "APP_BEFORE[$ci]=${seg.replace('\n',' ')}")
                    }
                    for (ci in 0 until after.length step chunk) {
                        val seg = after.substring(ci, minOf(ci + chunk, after.length))
                        Log.e(TAG, "APP_AFTER[$ci]=${seg.replace('\n',' ')}")
                    }
                }
                val appSt = Regex("""id="statuscontent"[^>]*>([\s\S]*?)<\/h1>""").find(appHtml)?.groupValues?.get(1)
                    ?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim()
                val appHas = appHtml.contains("stuSignajax")
                val appType = Regex("""if\(\(?(\d+)==\d+""").find(appHtml)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val appPhoto = Regex("""input\s+type="file"""", RegexOption.IGNORE_CASE).containsMatchIn(appHtml) ||
                    appHtml.contains("拍照") || appHtml.contains("上传照片")
                val appLocation = detectGroupLocationSign(appHtml, appType)
                val effType = detailOtherId ?: appType
                val effPhoto = if (detailOtherId != null) detailIsPhoto else appPhoto
                val effLocation = if (detailOtherId != null) detailOtherId == 4 else appLocation
                Log.e(TAG, "groupPreStuSign APP result: status=$appSt canSubmit=$appHas type=$effType isPhoto=$effPhoto isLocation=$effLocation extractedChatId=$extractedChatId")
                return@withContext GroupPreResult(
                    statusContent = appSt, canSubmit = appHas, type = effType, isPhoto = effPhoto,
                    isLocation = effLocation, extractedChatId = extractedChatId
                )
            }

            val effType = detailOtherId ?: type
            val effPhoto = if (detailOtherId != null) detailIsPhoto else isPhoto
            val effLocation = if (detailOtherId != null) detailOtherId == 4 else isLocation
            GroupPreResult(
                statusContent = st, canSubmit = hasSubmit, type = effType, isPhoto = effPhoto,
                isLocation = effLocation, extractedChatId = extractedChatId
            )
        }

    /**
     * 群聊签到提交：按 Hangee 参考项目。
     * - 位置签到（有 location）：GET /sign/stuSignajax，简单 query 参数，**不传 locationResult/signToken**
     * - 拍照签到（有 objectId）：POST form，带 photoResult JSON
     * - 普通签到：GET query，latitude=-1 longitude=-1
     */
    suspend fun groupSubmit(
        activeId: String, chatId: String, uid: String, realname: String = "",
        location: SignLocation? = null,
        objectId: String? = null,
        photoResult: String? = null,
        fid: String = "0"
    ): SignResult = withContext(Dispatchers.IO) {
        val normalized = location?.let { loc ->
            runCatching { SignLocation.fromInput(loc.latitude, loc.longitude, loc.text) }
                .getOrElse { throw SignException(SignResult.NEED_LOCATION, it.message ?: "经纬度格式不正确") }
        }

        val url = "https://mobilelearn.chaoxing.com/sign/stuSignajax"

        // 拍照签到：POST form（Hangee signPhotoGroup 模式）
        if (objectId != null) {
            val formBuilder = FormBody.Builder()
                .add("activeId", activeId)
                .add("uid", uid)
                .add("clientip", "")
                .add("useragent", CxHttpClient.UA)
                .add("latitude", "-1")
                .add("longitude", "-1")
                .add("fid", "0")
                .add("objectId", objectId)
            if (chatId.isNotBlank()) formBuilder.add("chatId", chatId)
            if (photoResult != null) formBuilder.add("photoResult", photoResult)
            val form = formBuilder.build()
            Log.e(TAG, "groupSubmit PHOTO activeId=$activeId objectId=$objectId")
            val body = client.newCall(
                Request.Builder().url(url).post(form).build()
            ).execute().body?.string() ?: ""
            Log.e(TAG, "groupSubmit PHOTO BODY=[$body]")
            return@withContext if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN else SignResult.fromRaw(body)
        }

        // 位置签到：新版群签页面同样要求 POST + locationResult 签名鉴权，
        // 字段与官方 /sign/preStuSign 页面一致（不传 deviceCode，否则服务端会返回 false）。
        if (normalized != null) {
            val ua = appUa()
            val auth = ensureLocationAuth()
            if (auth == null) {
                Log.e(TAG, "groupSubmit LOCATION: 位置鉴权信息获取失败，locationResult 将不携带 signConfig")
            }
            val locationResult = buildLocationResult(normalized, auth)
            val referer = ("https://mobilelearn.chaoxing.com/sign/preStuSign" +
                "?activeId=$activeId&code=&uid=$uid&courseId=null&classId=0&general=0" +
                "&chatId=${java.net.URLEncoder.encode(chatId, "UTF-8")}&appType=0&atype=null&sys=0")
            val form = FormBody.Builder()
                .add("address", normalized.text)
                .add("activeId", activeId)
                .add("uid", uid)
                .add("clientip", "")
                .add("useragent", ua)
                .add("latitude", normalized.latitude)
                .add("longitude", normalized.longitude)
                .add("fid", fid.ifBlank { "0" })
                .add("ifTiJiao", "1")
                .add("locationResult", locationResult)
                .build()
            Log.e(TAG, "groupSubmit LOCATION POST activeId=$activeId lat=${normalized.latitude} lng=${normalized.longitude} auth=${auth != null}")
            val body = client.newCall(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", ua)
                    .header("Referer", referer)
                    .post(form)
                    .build()
            ).execute().body?.string() ?: ""
            Log.e(TAG, "groupSubmit LOCATION POST BODY=[$body]")
            return@withContext if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN else SignResult.fromRaw(body)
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
        Log.e(TAG, "groupSubmit NORMAL GET activeId=$activeId")
        val body = client.newCall(
            Request.Builder().url(fullUrl).build()
        ).execute().body?.string() ?: ""
        Log.e(TAG, "groupSubmit NORMAL BODY=[$body]")
        if (body.equals("false", ignoreCase = true)) SignResult.UNKNOWN else SignResult.fromRaw(body)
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

    /** 诊断：查云盘根目录有没有叫 0.jpg/0.png 的文件，以及它的 objectId */
    suspend fun findSignPhotoObjectId(token: PanToken, puid: String): String? = withContext(Dispatchers.IO) {
        val url = "https://pan-yz.chaoxing.com/api/getMyDirAndFiles?puid=$puid&fldid=&page=1&size=100&addrec=0&showCollect=1&_token=${token.token}"
        Log.e(TAG, "listPan url=$url")
        val resp = client.newCall(Request.Builder().url(url).build()).execute()
        val body = resp.body?.string() ?: "{}"
        Log.e(TAG, "listPan CODE=${resp.code} BODY=${body.take(500)}")
        val j = JSONObject(body)
        val data = j.optJSONArray("data") ?: return@withContext null
        for (i in 0 until data.length()) {
            val f = data.getJSONObject(i)
            val name = f.optString("name")
            val oid = f.optString("objectId").ifBlank { f.optString("objectid") }
            Log.e(TAG, "listPan file[$i]: name=$name objectId=$oid")
            if (name == "0.jpg" || name == "0.png") {
                Log.e(TAG, "listPan FOUND sign photo! name=$name objectId=$oid")
                return@withContext oid
            }
        }
        null
    }

    suspend fun uploadToPan(token: PanToken, puid: String, file: File, filename: String): String =
        withContext(Dispatchers.IO) {
            val mediaType = when (filename.substringAfterLast('.', "jpg").lowercase()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            }.toMediaTypeOrNull()
            val reqBody = file.asRequestBody(mediaType)
            val multipart = okhttp3.MultipartBody.Builder()
                .setType(okhttp3.MultipartBody.FORM)
                .addFormDataPart("puid", puid)
                .addFormDataPart("_token", token.token)
                .addFormDataPart("file", filename, reqBody)
                .build()
            val url = "https://pan-yz.chaoxing.com/upload?_from=mobilelearn"
            Log.e(TAG, "uploadToPan url=$url puid=$puid filename=$filename")
            val resp = client.newCall(
                Request.Builder()
                    .url(url)
                    .post(multipart)
                    .build()
            ).execute()
            val body = resp.body?.string() ?: "{}"
            Log.e(TAG, "uploadToPan CODE=${resp.code} BODY=$body")
            val j = JSONObject(body)
            if (!j.optBoolean("result")) {
                throw SignException(SignResult.UNKNOWN, j.optString("msg", "云盘上传失败"))
            }
            j.optString("objectId")
        }

    // ---------- 统一分发 ----------

    data class SignContext(
        val activity: ActivityDetail,
        val uid: Long,
        val fid: String,
        val realname: String,
        val location: SignLocation? = null,
        val objectId: String? = null,
        val signCode: String? = null,
        val qrEnc: String? = null,
        val qrCode: String? = null,
        val faceObjectId: String? = null,
        val courseId: String = "",
        val classId: String = ""
    )

    /** 课程签到统一入口：自动分发到对应类型 */
    suspend fun handleCourseSign(ctx: SignContext): SignResult {
        Log.e(TAG, "handleCourseSign ctx: fid=${ctx.fid} uid=${ctx.uid} courseId=${ctx.courseId} classId=${ctx.classId} ifPhoto=${ctx.activity.ifPhoto} otherId=${ctx.activity.otherId} objectId=${ctx.objectId}")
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
        // 动态二维码预签到必须带回与本次提交一致的 enc/Code，否则页面 rcode 为 null 会被服务端拒绝
        val qrRcode = if (ctx.activity.otherId == 2 && ctx.activity.ifRefreshEwm == 1 && qrEncValue != null) {
            "SIGNIN:aid=${ctx.activity.id}&source=15&Code=${qrCodeValue.orEmpty()}&enc=$qrEncValue"
        } else null
        val status = preSign(ctx.courseId, classId, ctx.activity, ctx.uid, rcode = qrRcode)
        if (!status.isNullOrBlank()) {
            val parsed = SignResult.fromRaw(status)
            Log.e(TAG, "handleCourseSign preSign status=[$status] parsed=$parsed")
            val isExplicitExpired = parsed == SignResult.EXPIRED || parsed == SignResult.NO_ENTRY ||
                status.contains("结束") || status.contains("过期") || status.contains("截止")
            // 拍照签到页在未上传照片前可能返回“请先拍照/请上传照片”之类的提示，这不是已签到或已结束，需继续提交照片
            val photoHintCanContinue = parsed == SignResult.UNKNOWN && !isExplicitExpired &&
                PhotoSignRequest.canContinueAfterPreSignHint(ctx.activity.ifPhoto, status)
            if (!photoHintCanContinue) {
                return when {
                    parsed == SignResult.SUCCESS || parsed == SignResult.ALREADY -> SignResult.ALREADY
                    isExplicitExpired -> SignResult.EXPIRED
                    parsed == SignResult.AUTH_FAILED || parsed == SignResult.LIMITING || parsed == SignResult.NEED_VALIDATE -> parsed
                    parsed != SignResult.UNKNOWN -> parsed
                    else -> SignResult.NO_ENTRY
                }
            }
        }

        // 活动声明 ifNeedVCode=1 时先自动解一次滑块验证码，提交时直接带上 validate，避免二次提交
        val preValidate: String? = if (ctx.activity.ifNeedVCode == 1) {
            runCatching { solveCaptcha() }
                .onFailure { Log.e(TAG, "预取滑块验证码失败: ${it.message}") }
                .getOrNull()
        } else null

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

        // 延迟准备无照片人脸凭证；若详情未声明人脸但服务端返回 [face]，自动补一次带人脸凭证的重试
        var preparedFace: FaceSignInfo? = null
        suspend fun <T> withFaceRetry(call: suspend (FaceSignInfo?) -> T, needsFace: (T) -> Boolean): T {
            var face = preparedFace ?: if (ctx.activity.openCheckFaceFlag == 1) {
                prepareFaceSign(ctx).also { preparedFace = it }
            } else null
            try {
                val r = call(face)
                if (!needsFace(r) || face != null) return r
            } catch (e: SignException) {
                if (face != null || e.result != SignResult.NEED_FACE) throw e
            }
            face = prepareFaceSign(ctx.copy(activity = ctx.activity.copy(openCheckFaceFlag = 1)))
                .also { preparedFace = it }
            return call(face)
        }

        return when {
            ctx.activity.ifPhoto == 1 -> {
                val objectId = ctx.objectId
                    ?: throw SignException(SignResult.NEED_PHOTO, "拍照签到需要上传照片")
                val needsLocation = ctx.activity.photoRequiresLocation
                val loc = if (needsLocation) {
                    ctx.location ?: throw SignException(SignResult.NEED_LOCATION, "该拍照签到同时要求位置，请先选择签到地点")
                } else ctx.location
                val result = withFaceRetry({ face ->
                    retryWithCaptcha { v ->
                        signPhoto(ctx.activity.id, ctx.uid, ctx.fid, ctx.realname, objectId,
                            courseId = ctx.courseId, classId = ctx.classId, validate = v, location = loc,
                            faceObjectId = face?.objectId, faceEnc = face?.enc, faceCode = face?.code)
                    }
                }, { it == SignResult.NEED_FACE })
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

data class PanToken(val token: String, val puid: String)

data class GroupPreResult(
    val statusContent: String?,
    val canSubmit: Boolean,
    val type: Int,
    val isPhoto: Boolean,
    val isLocation: Boolean = false,
    val extractedChatId: String? = null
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
