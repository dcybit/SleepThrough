package com.cx.sign.service

import com.cx.sign.data.AutoSignConfig
import kotlin.random.Random

internal const val AUTO_POLL_MIN_EXTRA_MS = 1_000L
internal const val AUTO_POLL_MAX_EXTRA_MS = 15_000L

/** 自动签到页每轮在用户设定间隔基础上额外附加的随机延迟：1~15 秒（含两端）。 */
internal fun randomAutoPollExtraMs(): Long =
    Random.nextLong(AUTO_POLL_MIN_EXTRA_MS, AUTO_POLL_MAX_EXTRA_MS + 1)

/**
 * 课程签到与群聊签到各自独立的刷新排程（纯逻辑，可单元测试）。
 *
 * 约定：
 * - 课程签到维护自己的 nextCourseAt，群聊签到维护自己的 nextGroupAt，二者互不覆盖；
 * - 每次某类刷新完成后只重排它自己的下一次时间：
 *   完成时刻 + 1~15 秒随机附加延迟 + 该类生效的用户设定刷新间隔（30 秒~15 分钟）；
 * - 某一类从未排程（或刚开启）时视为立即到期；
 * - “成功后停止”按类别分别记录，且只对当前时间段这一次出现（occurrenceKey）生效；
 * - 进入新的时间段实例或发生时间段切换时，清空停止标记，两类签到重新立即到期；
 * - 刷新间隔变化时按“上次完成时刻 + 随机附加 + 新间隔”重排该类，不影响另一类。
 */
class IndependentRefreshScheduler(
    private val randomExtraMs: () -> Long = { randomAutoPollExtraMs() }
) {
    private var occurrence: String? = null

    private var courseIntervalSec: Int = 60
    private var groupIntervalSec: Int = 60

    private var courseNextAt: Long? = null
    private var groupNextAt: Long? = null
    private var courseLastDoneAt: Long? = null
    private var groupLastDoneAt: Long? = null
    private var courseExtraMs: Long = 0L
    private var groupExtraMs: Long = 0L

    private var courseStoppedKey: String? = null
    private var groupStoppedKey: String? = null

    val currentOccurrence: String? get() = occurrence
    val nextCourseAt: Long? get() = courseNextAt
    val nextGroupAt: Long? get() = groupNextAt
    val nextCourseIntervalSec: Int get() = courseIntervalSec
    val nextGroupIntervalSec: Int get() = groupIntervalSec

    fun reset() {
        occurrence = null
        courseNextAt = null
        groupNextAt = null
        courseLastDoneAt = null
        groupLastDoneAt = null
        courseExtraMs = 0L
        groupExtraMs = 0L
        courseStoppedKey = null
        groupStoppedKey = null
    }

    fun isCourseStopped(occurrenceKey: String?): Boolean =
        occurrenceKey != null && courseStoppedKey == occurrenceKey

    fun isGroupStopped(occurrenceKey: String?): Boolean =
        occurrenceKey != null && groupStoppedKey == occurrenceKey

    /**
     * 对齐当前时间段与生效设置（每轮循环/等待醒来时调用）。
     */
    fun sync(
        occurrenceKey: String?,
        now: Long,
        courseActive: Boolean,
        courseIntervalSec: Int,
        groupActive: Boolean,
        groupIntervalSec: Int
    ) {
        if (occurrenceKey == null) {
            reset()
            return
        }
        if (occurrence != occurrenceKey) {
            // 进入新的时间段实例：重新开始，清空上一次出现留下的成功停止标记
            occurrence = occurrenceKey
            courseNextAt = null
            groupNextAt = null
            courseLastDoneAt = null
            groupLastDoneAt = null
            courseExtraMs = 0L
            groupExtraMs = 0L
            courseStoppedKey = null
            groupStoppedKey = null
        }

        // ---- 课程签到：独立维护 ----
        if (!courseActive || isCourseStopped(occurrenceKey)) {
            courseNextAt = null
        } else {
            val ci = normalizeInterval(courseIntervalSec)
            if (ci != this.courseIntervalSec) {
                this.courseIntervalSec = ci
                val done = courseLastDoneAt
                courseNextAt = if (done == null) null else {
                    val candidate = done + courseExtraMs + ci * 1000L
                    if (candidate <= now) null else candidate
                }
            }
        }

        // ---- 群聊签到：独立维护 ----
        if (!groupActive || isGroupStopped(occurrenceKey)) {
            groupNextAt = null
        } else {
            val gi = normalizeInterval(groupIntervalSec)
            if (gi != this.groupIntervalSec) {
                this.groupIntervalSec = gi
                val done = groupLastDoneAt
                groupNextAt = if (done == null) null else {
                    val candidate = done + groupExtraMs + gi * 1000L
                    if (candidate <= now) null else candidate
                }
            }
        }
    }

    fun courseDue(now: Long, courseActive: Boolean, occurrenceKey: String?): Boolean {
        if (!courseActive || isCourseStopped(occurrenceKey)) return false
        val t = courseNextAt
        return t == null || now >= t
    }

    fun groupDue(now: Long, groupActive: Boolean, occurrenceKey: String?): Boolean {
        if (!groupActive || isGroupStopped(occurrenceKey)) return false
        val t = groupNextAt
        return t == null || now >= t
    }

    /** 标记课程签到完成一轮刷新：只重排课程签到的下一次时间，返回该时间。 */
    fun markCourseDone(now: Long): Long {
        val extra = sanitizeExtra(randomExtraMs())
        courseLastDoneAt = now
        courseExtraMs = extra
        val next = now + extra + courseIntervalSec * 1000L
        courseNextAt = next
        return next
    }

    /** 标记群聊签到完成一轮刷新：只重排群聊签到的下一次时间，返回该时间。 */
    fun markGroupDone(now: Long): Long {
        val extra = sanitizeExtra(randomExtraMs())
        groupLastDoneAt = now
        groupExtraMs = extra
        val next = now + extra + groupIntervalSec * 1000L
        groupNextAt = next
        return next
    }

    fun markCourseStopped(occurrenceKey: String?) {
        if (occurrenceKey == null) return
        courseStoppedKey = occurrenceKey
        courseNextAt = null
    }

    fun markGroupStopped(occurrenceKey: String?) {
        if (occurrenceKey == null) return
        groupStoppedKey = occurrenceKey
        groupNextAt = null
    }

    /**
     * 还能运行的类别中最早的下次刷新时刻。
     * 某类尚未排程（立即到期）时返回 now；两类都不能运行时返回 null。
     */
    fun earliestNextAt(
        now: Long,
        courseActive: Boolean,
        groupActive: Boolean,
        occurrenceKey: String?
    ): Long? {
        val courseRun = courseActive && !isCourseStopped(occurrenceKey)
        val groupRun = groupActive && !isGroupStopped(occurrenceKey)
        if (!courseRun && !groupRun) return null
        val c = if (courseRun) (courseNextAt ?: now) else null
        val g = if (groupRun) (groupNextAt ?: now) else null
        return listOfNotNull(c, g).minOrNull()
    }

    /** 当前仍可刷新的类别中，下一次课程刷新时刻（停止或未开启时为 null）。 */
    fun activeCourseNextAt(courseActive: Boolean, occurrenceKey: String?): Long? =
        courseNextAt.takeIf { courseActive && !isCourseStopped(occurrenceKey) }

    /** 当前仍可刷新的类别中，下一次群聊刷新时刻（停止或未开启时为 null）。 */
    fun activeGroupNextAt(groupActive: Boolean, occurrenceKey: String?): Long? =
        groupNextAt.takeIf { groupActive && !isGroupStopped(occurrenceKey) }

    private fun sanitizeExtra(ms: Long): Long = ms.coerceIn(
        AUTO_POLL_MIN_EXTRA_MS,
        AUTO_POLL_MAX_EXTRA_MS
    )

    private fun normalizeInterval(sec: Int): Int = sec.coerceIn(
        AutoSignConfig.MIN_INTERVAL_SEC,
        AutoSignConfig.MAX_INTERVAL_SEC
    )
}