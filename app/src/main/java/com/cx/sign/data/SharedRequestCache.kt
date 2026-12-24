package com.cx.sign.data

import com.cx.sign.network.ActivityBrief
import com.cx.sign.network.Course
import com.cx.sign.network.GroupActivityBrief
import com.cx.sign.network.GroupBrief
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 进程级只读数据请求缓存 / 合并层：
 * - 前台页面与后台自动签到 Worker 共用同一份课程列表、课程活动、群列表、群活动数据；
 * - 同一 key 的并发请求会合并为一次真实网络请求，避免页面刚拉完 Worker 又立刻拉一遍；
 * - 只缓存成功结果，失败不写入缓存；所有 key 都按账号 phone 隔离；
 * - 内存缓存随进程退出自动清空，切换/删除账号时可主动清理。
 */
object SharedRequestCache {
    private const val COURSE_LIST_TTL_MS = 30_000L
    private const val COURSE_ACTIVITY_TTL_MS = 15_000L
    private const val GROUP_LIST_TTL_MS = 10 * 60 * 1000L
    private const val GROUP_ACTIVITY_TTL_MS = 20_000L

    private data class Entry<T>(val value: T, val at: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 缓存失效代次：清理账号或切换账号时递增。
     * 在途请求启动时记录代次，完成时若代次已变化则丢弃结果，避免已删除/已切换账号的迟到响应重新写回缓存。
     */
    private val invalidationEpoch = AtomicLong(0L)

    private val courseLists = ConcurrentHashMap<String, Entry<List<Course>>>()
    private val courseActivities = ConcurrentHashMap<String, Entry<List<ActivityBrief>>>()
    private val groupLists = ConcurrentHashMap<String, Entry<List<GroupBrief>>>()
    private val groupActivities = ConcurrentHashMap<String, Entry<List<GroupActivityBrief>>>()

    private val inFlightCourseLists = ConcurrentHashMap<String, CompletableDeferred<Result<List<Course>>>>()
    private val inFlightCourseActivities = ConcurrentHashMap<String, CompletableDeferred<Result<List<ActivityBrief>>>>()
    private val inFlightGroupLists = ConcurrentHashMap<String, CompletableDeferred<Result<List<GroupBrief>>>>()
    private val inFlightGroupActivities =
        ConcurrentHashMap<String, CompletableDeferred<Result<List<GroupActivityBrief>>>>()

    private fun normalizePhone(phone: String): String = phone.trim()

    private suspend fun <T> load(
        cache: ConcurrentHashMap<String, Entry<T>>,
        inFlight: ConcurrentHashMap<String, CompletableDeferred<Result<T>>>,
        key: String,
        ttlMs: Long,
        force: Boolean,
        preserveNonEmptyOnEmpty: Boolean = false,
        loader: suspend () -> T
    ): T {
        val now = System.currentTimeMillis()
        if (!force) {
            cache[key]?.takeIf { now - it.at in 0..ttlMs }?.let { return it.value }
        }
        val gate = CompletableDeferred<Result<T>>()
        val existing = inFlight.putIfAbsent(key, gate)
        if (existing != null) {
            return existing.await().getOrThrow()
        }
        val startEpoch = invalidationEpoch.get()
        scope.launch {
            val result = runCatching { loader() }
            var outcome: Result<T> = result
            result.onSuccess { value ->
                // 账号已清理/切换：丢弃迟到的成功响应，不能污染新账号或重新登录后的缓存
                if (invalidationEpoch.get() != startEpoch) {
                    outcome = Result.failure(CancellationException("账号缓存已失效"))
                    return@onSuccess
                }
                val previous = cache[key]
                val emptyResult = value is Collection<*> && value.isEmpty()
                val previousNonEmpty = previous != null &&
                    previous.value is Collection<*> && previous.value.isNotEmpty()
                if (preserveNonEmptyOnEmpty && emptyResult && previousNonEmpty) {
                    // 课程接口偶发返回空集合时，对调用方回退到上次非空结果，避免页面误显示“暂无签到”
                    @Suppress("UNCHECKED_CAST")
                    val fallback = previous!!.value as T
                    outcome = Result.success(fallback)
                } else if (!(emptyResult && previousNonEmpty)) {
                    cache[key] = Entry(value, System.currentTimeMillis())
                }
            }
            gate.complete(outcome)
            inFlight.remove(key, gate)
        }
        return gate.await().getOrThrow()
    }

    suspend fun loadCourseList(
        phone: String,
        force: Boolean = false,
        loader: suspend () -> List<Course>
    ): List<Course> = load(
        cache = courseLists,
        inFlight = inFlightCourseLists,
        key = normalizePhone(phone),
        ttlMs = COURSE_LIST_TTL_MS,
        force = force,
        preserveNonEmptyOnEmpty = true,
        loader = loader
    )

    suspend fun loadCourseActivities(
        phone: String,
        courseId: String,
        classId: String,
        force: Boolean = false,
        loader: suspend () -> List<ActivityBrief>
    ): List<ActivityBrief> = load(
        cache = courseActivities,
        inFlight = inFlightCourseActivities,
        key = "${normalizePhone(phone)}|$courseId|$classId",
        ttlMs = COURSE_ACTIVITY_TTL_MS,
        force = force,
        preserveNonEmptyOnEmpty = true,
        loader = loader
    )

    suspend fun loadGroups(
        phone: String,
        force: Boolean = false,
        loader: suspend () -> List<GroupBrief>
    ): List<GroupBrief> = load(
        cache = groupLists,
        inFlight = inFlightGroupLists,
        key = normalizePhone(phone),
        ttlMs = GROUP_LIST_TTL_MS,
        force = force,
        loader = loader
    )

    fun cachedGroups(phone: String): List<GroupBrief>? {
        val entry = groupLists[normalizePhone(phone)] ?: return null
        val age = System.currentTimeMillis() - entry.at
        return entry.value.takeIf { age in 0..GROUP_LIST_TTL_MS }
    }

    suspend fun loadGroupActivities(
        phone: String,
        chatId: String,
        force: Boolean = false,
        loader: suspend () -> List<GroupActivityBrief>
    ): List<GroupActivityBrief> = load(
        cache = groupActivities,
        inFlight = inFlightGroupActivities,
        key = "${normalizePhone(phone)}|$chatId",
        ttlMs = GROUP_ACTIVITY_TTL_MS,
        force = force,
        loader = loader
    )

    private fun keysOfAccount(map: ConcurrentHashMap<String, *>, phone: String): List<String> =
        map.keys.filter { k -> k == phone || k.startsWith("$phone|") }

    /** 删除账号、退出登录或切换账号后清理该账号的缓存，避免跨账号复用旧数据或在途响应回流。 */
    fun clearAccount(phone: String) {
        val key = normalizePhone(phone)
        if (key.isEmpty()) return
        // 递增代次让所有旧在途请求的完成结果失效，防止迟到响应重新写回缓存
        invalidationEpoch.incrementAndGet()
        courseLists.remove(key)
        groupLists.remove(key)
        keysOfAccount(courseActivities, key).forEach { courseActivities.remove(it) }
        keysOfAccount(groupActivities, key).forEach { groupActivities.remove(it) }
        keysOfAccount(inFlightCourseLists, key).forEach { inFlightCourseLists.remove(it) }
        keysOfAccount(inFlightCourseActivities, key).forEach { inFlightCourseActivities.remove(it) }
        keysOfAccount(inFlightGroupLists, key).forEach { inFlightGroupLists.remove(it) }
        keysOfAccount(inFlightGroupActivities, key).forEach { inFlightGroupActivities.remove(it) }
    }

    /** 清空全部账号的缓存（清除全部数据/退出所有账号时使用）。 */
    fun clearAll() {
        invalidationEpoch.incrementAndGet()
        courseLists.clear()
        groupLists.clear()
        courseActivities.clear()
        groupActivities.clear()
        inFlightCourseLists.clear()
        inFlightCourseActivities.clear()
        inFlightGroupLists.clear()
        inFlightGroupActivities.clear()
    }
}