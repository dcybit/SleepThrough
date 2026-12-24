package com.cx.sign.service

import com.cx.sign.data.AutoSignConfig
import kotlin.random.Random

internal const val AUTO_POLL_MIN_EXTRA_MS = 1_000L
internal const val AUTO_POLL_MAX_EXTRA_MS = 15_000L

/** 非应急模式下临时失败仍按用户设置间隔等待；这两个常量仅保留用于兼容旧记录/展示。 */
internal const val AUTO_TRANSIENT_BACKOFF_BASE_MS = 3_000L
internal const val AUTO_TRANSIENT_BACKOFF_MAX_MS = 15_000L

/** 自动签到页每轮在用户设定间隔基础上额外附加的随机延迟：1~15 秒（含两端）。 */
internal fun randomAutoPollExtraMs(): Long =
    Random.nextLong(AUTO_POLL_MIN_EXTRA_MS, AUTO_POLL_MAX_EXTRA_MS + 1)

/** 应急模式（存在进行中且仍需重试的签到/签退）的轮询重试间隔：3~5 秒（含两端）。 */
internal const val AUTO_EMERGENCY_RETRY_MIN_MS = 3_000L
internal const val AUTO_EMERGENCY_RETRY_MAX_MS = 5_000L

internal fun randomAutoEmergencyRetryMs(): Long =
    Random.nextLong(AUTO_EMERGENCY_RETRY_MIN_MS, AUTO_EMERGENCY_RETRY_MAX_MS + 1)

/**
 * 课程签到与群聊签到各自独立的刷新排程（纯逻辑，可单元测试）。
 *
 * 约定：
 * - 课程签到维护自己的 nextCourseAt，群聊签到维护自己的 nextGroupAt，二者互不覆盖；
 * - 每次某类刷新完成后只重排它自己的下一次时间：
 *   非应急模式：完成时刻 + 1~15 秒随机附加延迟 + 该类生效的用户设定刷新间隔（30 秒~15 分钟）；
 *   应急模式（本轮仍有进行中且可重试的签到/签退）：完成时刻 + 随机 3~5 秒重试；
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
    private var courseEmergencyMs: Long = 0L
    private var groupEmergencyMs: Long = 0L
    private var courseInEmergency: Boolean = false
    private var groupInEmergency: Boolean = false

    private var courseStoppedKey: String? = null
    private var groupStoppedKey: String? = null

    // 临时失败连续次数（成功后清零），用于快速退避重试
    private var courseTransientFailures: Int = 0
    private var groupTransientFailures: Int = 0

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
        courseEmergencyMs = 0L
        groupEmergencyMs = 0L
        courseInEmergency = false
        groupInEmergency = false
        courseStoppedKey = null
        groupStoppedKey = null
        courseTransientFailures = 0
        groupTransientFailures = 0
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
            courseEmergencyMs = 0L
            groupEmergencyMs = 0L
            courseInEmergency = false
            groupInEmergency = false
            courseStoppedKey = null
            groupStoppedKey = null
            courseTransientFailures = 0
            groupTransientFailures = 0
        }

        // ---- 课程签到：独立维护 ----
        if (!courseActive || isCourseStopped(occurrenceKey)) {
            courseNextAt = null
        } else {
            val ci = normalizeInterval(courseIntervalSec)
            if (ci != this.courseIntervalSec) {
                this.courseIntervalSec = ci
                if (!courseInEmergency) {
                    val done = courseLastDoneAt
                    courseNextAt = if (done == null) null else {
                        val candidate = done + courseExtraMs + ci * 1000L
                        if (candidate <= now) null else candidate
                    }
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
                if (!groupInEmergency) {
                    val done = groupLastDoneAt
                    groupNextAt = if (done == null) null else {
                        val candidate = done + groupExtraMs + gi * 1000L
                        if (candidate <= now) null else candidate
                    }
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

    /**
     * 标记课程签到完成一轮刷新：只重排课程签到的下一次时间，返回该时间。
     * emergency=true 时（仍有进行中且可重试的签到）使用随机 3~5 秒重试；
     * 否则使用「1~15 秒随机附加 + 用户设定间隔」。
     */
    fun markCourseDone(now: Long, emergency: Boolean = false): Long {
        val extra = sanitizeExtra(randomExtraMs())
        courseTransientFailures = 0
        courseLastDoneAt = now
        courseExtraMs = extra
        courseInEmergency = emergency
        courseEmergencyMs = if (emergency) randomAutoEmergencyRetryMs() else 0L
        val next = if (emergency) now + courseEmergencyMs else now + extra + courseIntervalSec * 1000L
        courseNextAt = next
        return next
    }

    /** 标记群聊签到完成一轮刷新：只重排群聊签到的下一次时间，返回该时间。 */
    fun markGroupDone(now: Long, emergency: Boolean = false): Long {
        val extra = sanitizeExtra(randomExtraMs())
        groupTransientFailures = 0
        groupLastDoneAt = now
        groupExtraMs = extra
        groupInEmergency = emergency
        groupEmergencyMs = if (emergency) randomAutoEmergencyRetryMs() else 0L
        val next = if (emergency) now + groupEmergencyMs else now + extra + groupIntervalSec * 1000L
        groupNextAt = next
        return next
    }

    /**
     * 课程签到本轮遇到临时失败（断网/接口异常且不处于应急模式）：
     * 仍按「1~15 秒随机附加 + 用户设定间隔」等待，不再忽略用户间隔做 3~15 秒快速轮询；
     * 连续失败次数仅用于联网恢复时提前重试。
     */
    fun markCourseTransientFailure(now: Long): Long {
        val attempt = (courseTransientFailures + 1).coerceAtMost(8)
        courseTransientFailures = attempt
        val extra = sanitizeExtra(randomExtraMs())
        courseLastDoneAt = now
        courseExtraMs = extra
        courseInEmergency = false
        courseEmergencyMs = 0L
        val next = now + extra + courseIntervalSec * 1000L
        courseNextAt = next
        return next
    }

    /** 群聊签到本轮遇到临时失败（断网/接口异常且不处于应急模式）：同样必须加上用户设定间隔。 */
    fun markGroupTransientFailure(now: Long): Long {
        val attempt = (groupTransientFailures + 1).coerceAtMost(8)
        groupTransientFailures = attempt
        val extra = sanitizeExtra(randomExtraMs())
        groupLastDoneAt = now
        groupExtraMs = extra
        groupInEmergency = false
        groupEmergencyMs = 0L
        val next = now + extra + groupIntervalSec * 1000L
        groupNextAt = next
        return next
    }

    fun expediteTransientRetry(now: Long) {
        if (courseTransientFailures > 0) courseNextAt = now
        if (groupTransientFailures > 0) groupNextAt = now
    }

    fun markCourseStopped(occurrenceKey: String?) {
        if (occurrenceKey == null) return
        courseStoppedKey = occurrenceKey
        courseNextAt = null
        courseTransientFailures = 0
        courseInEmergency = false
        courseEmergencyMs = 0L
    }

    fun markGroupStopped(occurrenceKey: String?) {
        if (occurrenceKey == null) return
        groupStoppedKey = occurrenceKey
        groupNextAt = null
        groupTransientFailures = 0
        groupInEmergency = false
        groupEmergencyMs = 0L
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