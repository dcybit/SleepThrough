package com.cx.sign.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val tagName: String,
    val versionName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String
)

/** 通过 GitHub Releases API 检查项目最新版本（只读请求，不携带学习通 Cookie）。 */
object UpdateChecker {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/dcybit/SleepThrough/releases/latest"
    private const val FALLBACK_RELEASES_URL = "https://github.com/dcybit/SleepThrough/releases"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchLatest(): UpdateInfo = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "SleepThrough-Android")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val hint = when (resp.code) {
                    404 -> "仓库暂未发布 Release"
                    403 -> "GitHub API 访问受限，请稍后再试"
                    else -> "GitHub 返回 HTTP ${resp.code}"
                }
                throw IOException(hint)
            }
            val body = resp.body?.string().orEmpty()
            val json = try {
                JSONObject(body)
            } catch (_: Exception) {
                throw IOException("GitHub Release 返回内容解析失败")
            }
            val tag = json.optString("tag_name").trim()
            if (tag.isBlank()) throw IOException("未读取到版本号")
            UpdateInfo(
                tagName = tag,
                versionName = tagVersion(tag),
                releaseName = json.optString("name").trim(),
                releaseNotes = json.optString("body").trim(),
                htmlUrl = json.optString("html_url").trim().ifBlank { FALLBACK_RELEASES_URL }
            )
        }
    }

    private fun tagVersion(tag: String): String =
        tag.trim().trimStart('v', 'V').substringBefore('-').trim()

    /**
     * 比较版本号：返回正数表示 remote 更新，0 表示相同，负数表示本地 current 更新。
     * 逐段比较（例如 1.4 > 1.3、1.10 > 1.9），忽略前缀 v 与预发布后缀。
     */
    fun compareVersions(remote: String, current: String): Int {
        val a = parseVersion(remote)
        val b = parseVersion(current)
        val size = maxOf(a.size, b.size)
        for (i in 0 until size) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** 远端版本是否比本地新。 */
    fun isNewer(latest: String, current: String): Boolean =
        compareVersions(latest, current) > 0

    private fun parseVersion(version: String): List<Int> =
        version.trim()
            .trimStart('v', 'V')
            .substringBefore('-')
            .split('.')
            .mapNotNull { it.trim().toIntOrNull() }
}