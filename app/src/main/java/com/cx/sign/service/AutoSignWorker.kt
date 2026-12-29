package com.cx.sign.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.cx.sign.CxApp
import com.cx.sign.MainActivity
import com.cx.sign.R
import com.cx.sign.data.AccountCookieStore
import com.cx.sign.data.AccountState
import com.cx.sign.data.ActiveSignOutWindow
import com.cx.sign.data.AutoSignConfig
import com.cx.sign.data.AutoSignPhotoKind
import com.cx.sign.data.AutoSignPhotoResolution
import com.cx.sign.data.AutoSignPhotoResolver
import com.cx.sign.data.AutoSignSchedule
import com.cx.sign.data.AutoSignSlot
import com.cx.sign.data.CourseSignSettings
import com.cx.sign.data.GroupSignSettings
import com.cx.sign.data.SignLog
import com.cx.sign.data.SignOutPolicy
import com.cx.sign.data.SharedRequestCache
import com.cx.sign.data.SignOutSchedule
import com.cx.sign.network.ActivityBrief
import com.cx.sign.network.ActivityDetail
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.Course
import com.cx.sign.network.DeviceRiskGuard
import com.cx.sign.network.GroupActivityBrief
import com.cx.sign.network.GroupBrief
import com.cx.sign.network.RequestPacer
import com.cx.sign.network.RiskGuardPausedException
import com.cx.sign.network.RiskSignalClassifier
import com.cx.sign.network.SignException
import com.cx.sign.network.SignLocation
import com.cx.sign.network.SignResult
import com.cx.sign.network.SIGN_TYPE_PHOTO
import com.cx.sign.network.signTypeCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * 单个账号的自动签到工作器：持有该账号独立的 Cookie、配置与运行状态，
 * 由 RefreshService 为每个已启用自动签到的账号各启动一个实例，互不干扰。
 */
internal class AutoSignWorker(
    private val context: Context,
    private val phone: String,
    private val client: CxClient,
    private val cookieStore: AccountCookieStore,
    private val onNotify: (String) -> Unit = {}
) {
    private val settings get() = CxApp.instance.settings
    private var lastSyncedCookiesJson: String = ""

    private companion object {
        const val RETRY_COOLDOWN_MS = 30_000L
        // 同一活动在一个时间段内最多尝试 2 次（首次 + 按刷新间隔重试一次）
        const val MAX_ACTIVITY_ATTEMPTS = 2
    }

    private fun syncCookiesFromAccount(json: String) {
        if (json == lastSyncedCookiesJson) return
        lastSyncedCookiesJson = json
        if (json.isNotBlank()) cookieStore.restore(json)
    }

    private fun updateRuntime(transform: (AutoSignRuntime.Status) -> AutoSignRuntime.Status) {
        AutoSignRuntime.update(phone, transform)
    }

    private fun updateNotification(text: String) {
        onNotify(text)
    }

    private suspend fun isStillEnabled(): Boolean =
        runCatching { CxApp.instance.settings.getAutoEnabledPhones().contains(phone) }.getOrDefault(true)

    /**
     * 自动签到照片解析（学习通 7.1.0 新版）：只解析配置对应的本地图库原图/历史本地副本与兜底 objectId，
     * **不再在轮询阶段提前上传云盘**；真正上传推迟到 preSign 之后、提交之前的现场新凭证上传。
     */
    private suspend fun resolveAutoPhoto(
        config: AutoSignConfig,
        slot: AutoSignSlot?,
        kind: AutoSignPhotoKind,
        account: AccountState
    ): AutoSignPhotoResolution? {
        return AutoSignPhotoResolver.resolve(phone, config, slot, kind)
    }
    // 本次服务运行期间已成功/已过期处理的签到活动，避免重复提交
    private val handledIds = mutableSetOf<Long>()
    // 需要人工处理的类型（拍照/签到码/手势/未知类型），只记录一次提示
    private val manualIds = mutableSetOf<Long>()
    private val lastAttemptAt = mutableMapOf<Long, Long>()
    private val lastLoggedResult = mutableMapOf<Long, String>()

    // 群聊自动签到独立状态（群签 activeId 与课程 aid 是两套编号体系，单独去重）
    private val handledGroupIds = mutableSetOf<String>()
    private val manualGroupIds = mutableSetOf<String>()
    private val lastGroupAttemptAt = mutableMapOf<String, Long>()
    private val lastGroupLoggedResult = mutableMapOf<String, String>()
    private var cachedGroups: List<GroupBrief> = emptyList()
    private var cachedGroupsAt = 0L
    private var groupListFetchFailed = false
    private var lastNetworkAvailable: Boolean = true

    // 课程与群聊各自独立的刷新排程（含各自的成功停止标记）
    private val scheduler = IndependentRefreshScheduler()

    // 当前时间段内的活动失败次数（同一活动失败后最多按间隔重试一次；切换时间段/离开时间段时清零）
    private val activityAttempts = mutableMapOf<Long, Int>()
    private val groupActivityAttempts = mutableMapOf<String, Int>()
    private var attemptsOccurrenceKey: String? = null

    // 平台风控/环境异常：当前时间段熔断（课程+群聊全部暂停），下一时间段恢复
    private var riskPausedOccurrence: String? = null
    private var riskPauseReason: String = ""

    // 登录态失效（AUTH_FAILED）：立即暂停自动刷新，直到重新登录（cookie 变化）或重启服务
    private var authPaused: Boolean = false
    private var authPausedCookies: String = ""

    // 本轮刷新中捕获到的全局信号
    private var pendingGlobalSignal: SignResult? = null
    private var pendingGlobalMessage: String? = null

    private val globalPauseSignals = setOf(
        SignResult.LIMITING,
        SignResult.ENVIRONMENT_ERROR,
        SignResult.AUTH_FAILED
    )

    // 课程签退策略独立状态
    private data class PendingSignOut(
        val key: String,
        val courseId: String,
        val classId: String,
        val courseName: String,
        val signInId: Long? = null,
        val signOutId: Long? = null,
        val publishAtMs: Long? = null,
        val publishJitterMs: Long,
        val slotId: String? = null,
        val registeredAtMs: Long,
        val expiresAtMs: Long
    )

    private data class SignOutTaskState(
        val task: PendingSignOut,
        val policy: SignOutPolicy,
        val slot: AutoSignSlot?,
        val activeWindow: ActiveSignOutWindow?,
        val due: Boolean,
        val nextAtMs: Long?
    )

    private val pendingSignOuts = linkedMapOf<String, PendingSignOut>()
    private val handledSignOutIds = mutableSetOf<Long>()
    private val manualSignOutIds = mutableSetOf<Long>()
    private val lastSignOutAttemptAt = mutableMapOf<Long, Long>()
    private val lastSignOutLoggedResult = mutableMapOf<Long, String>()
    // 同一签退活动最多尝试 2 次（首次 + 按签退刷新间隔重试一次），整个服务运行期间按活动 id 计数
    private val signOutActivityAttempts = mutableMapOf<Long, Int>()
    // 签退策略每个待处理课程独立的上次刷新时间与随机延迟
    private val signOutLastDoneAt = mutableMapOf<String, Long>()
    private val signOutExtraMs = mutableMapOf<String, Long>()
    // 应急模式（签退活动进行中但尚未处理成功）：该签退任务按随机 3~5 秒重试
    private val signOutEmergencyKeys = mutableSetOf<String>()
    private val signOutEmergencyDelayMs = mutableMapOf<String, Long>()
    // 应急模式（课程/群聊存在进行中且仍可重试的签到）：对应类别按随机 3~5 秒重试
    private val emergencyCourseIds = mutableSetOf<Long>()
    private val emergencyGroupIds = mutableSetOf<String>()
    // 签退策略触发平台限制/环境异常时，暂停到当前签退时间段结束
    private var signOutRiskPausedUntilMs: Long = 0L
    // “签退完成后自动关闭”：记录已自动关闭签退策略的时间段实例与时间段 id（下一时间段自动恢复）
    private var signOutClosedOccurrence: String? = null
    private var signOutClosedSlotId: String? = null

    private fun noteGlobalSignal(result: SignResult, message: String? = null): Boolean {
        if (result !in globalPauseSignals) return false
        // 账号级风控保护：只有收到平台风控信号（限制访问 / 签到环境异常）的该账号被暂停一个冷却窗口，
        // 同一账号的自动任务不再继续请求；本机其他账号不受影响
        if (result == SignResult.LIMITING || result == SignResult.ENVIRONMENT_ERROR) {
            DeviceRiskGuard.report(phone, result, message)
        }
        if (pendingGlobalSignal == null) {
            pendingGlobalSignal = result
            pendingGlobalMessage = message?.takeIf { it.isNotBlank() }
        }
        return true
    }

    /** 本机账号轮次串行：同一时刻只允许一个账号执行自动签到刷新轮次，换号留空档，避免多账号并发/交替发请求。 */
    private suspend fun <T> withDeviceTurn(block: suspend () -> T): T {
        // R7：每个账号回合拥有独立的 8s 额外耗时预算与应急模式状态，回合结束立即清理
        RequestPacer.beginRound(phone)
        try {
            return AccountTurnArbiter.withAccountTurn(phone, block)
        } finally {
            RequestPacer.endRound(phone)
        }
    }

    /**
     * 账号级风控保护暂停：展示状态并等待到暂停窗口结束（时间段切换 / 配置变化会提前唤醒，由外层重新判断）。
     * 单次只等待一轮，是否仍需暂停由外层循环重新检查。
     */
    private suspend fun pauseForDeviceRiskGuard(
        config: AutoSignConfig,
        slot: AutoSignSlot?,
        occurrenceKey: String?,
        signOutClosedNow: Boolean = false
    ) {
        val remain = DeviceRiskGuard.pauseRemainingMs(phone)
        if (remain <= 0L) return
        val until = System.currentTimeMillis() + remain
        val reason = DeviceRiskGuard.pauseReason(phone).take(40)
        val reasonText = reason.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        val clock = formatClock(until)
        val text = "当前账号触发平台风控保护$reasonText，该账号已暂停自动刷新，预计 $clock 后自动恢复（部分类型可在页面手动取消封锁或放行）"
        if (slot == null) {
            updateRuntime {
                it.copy(
                    inSchedule = false,
                    statusText = text,
                    nextRefreshAt = until,
                    activeSlotId = null,
                    courseNextAt = null,
                    groupNextAt = null,
                    courseStopped = false,
                    groupStopped = false,
                    signOutNextAt = null,
                    signOutPending = pendingSignOuts.size,
                    signOutClosed = false
                )
            }
            updateNotification(text)
            waitUntilIdleEvent(until, idleSignature(config), exitOnGuardRelease = true)
        } else {
            updateRuntime {
                it.copy(
                    inSchedule = true,
                    statusText = text,
                    nextRefreshAt = until,
                    activeSlotId = slot.id,
                    courseNextAt = null,
                    groupNextAt = null,
                    courseStopped = false,
                    groupStopped = false,
                    signOutNextAt = null,
                    signOutPending = pendingSignOuts.size,
                    signOutClosed = signOutClosedNow
                )
            }
            updateNotification(text)
            waitUntilNext(until, occurrenceKey.orEmpty(), scheduleSignature(config, slot), exitOnGuardRelease = true)
        }
    }

    private fun recordActivityFailure(id: Long): ActivityOutcome {
        activityAttempts[id] = (activityAttempts[id] ?: 0) + 1
        return ActivityOutcome.FAILED
    }

    private fun recordGroupActivityFailure(aid: String): ActivityOutcome {
        groupActivityAttempts[aid] = (groupActivityAttempts[aid] ?: 0) + 1
        return ActivityOutcome.FAILED
    }

    private fun resetSlotAttemptsIfNeeded(occurrenceKey: String) {
        if (attemptsOccurrenceKey != occurrenceKey) {
            attemptsOccurrenceKey = occurrenceKey
            activityAttempts.clear()
            groupActivityAttempts.clear()
            emergencyCourseIds.clear()
            emergencyGroupIds.clear()
        }
        if (riskPausedOccurrence != null && riskPausedOccurrence != occurrenceKey) {
            riskPausedOccurrence = null
            riskPauseReason = ""
        }
    }

    // ---------------- 课程签退策略：待处理任务与独立调度 ----------------

    private fun signOutExtraDelayMs(): Long = Random.nextLong(1_000L, 15_001L)

    private fun registerPendingSignOut(
        courseId: String,
        classId: String,
        courseName: String,
        signInId: Long? = null,
        signOutId: Long? = null,
        publishAtMs: Long? = null,
        slotId: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (courseId.isBlank() || classId.isBlank()) return
        // 当前时间段签退策略已“完成后自动关闭”：本时间段不再登记新的签退任务，下一时间段自动恢复
        if (slotId != null && slotId == signOutClosedSlotId) return
        // 已成功/需手动/已达到最大失败次数的签退活动不再登记，避免主签到刷新重复拉起无效签退任务
        if (signOutId != null && (
                signOutId in handledSignOutIds || signOutId in manualSignOutIds ||
                    (signOutActivityAttempts[signOutId] ?: 0) >= MAX_ACTIVITY_ATTEMPTS
                )
        ) return
        val key = "$courseId|$classId"
        val existing = pendingSignOuts[key]
        val sameSignIn = existing == null || signInId == null || existing.signInId == null || existing.signInId == signInId
        val base = if (sameSignIn) existing else null
        val mergedSignInId = signInId ?: base?.signInId
        val mergedSignOutId = signOutId ?: base?.signOutId
        val mergedPublishAt = publishAtMs ?: base?.publishAtMs
        val baseMs = maxOf(nowMs, mergedPublishAt ?: nowMs)
        // 签退通常在下课前/课后发布，保存 2 小时足够覆盖；超时后自动清理，避免跨天无效轮询
        val expiresAtMs = baseMs + 2 * 60 * 60 * 1000L
        val jitter = if (
            base != null && base.publishAtMs == mergedPublishAt &&
            base.publishJitterMs in 1_000L..15_000L
        ) base.publishJitterMs else signOutExtraDelayMs()
        pendingSignOuts[key] = PendingSignOut(
            key = key,
            courseId = courseId,
            classId = classId,
            courseName = courseName.ifBlank { base?.courseName.orEmpty() },
            signInId = mergedSignInId,
            signOutId = mergedSignOutId,
            publishAtMs = mergedPublishAt,
            publishJitterMs = jitter,
            slotId = slotId ?: base?.slotId,
            registeredAtMs = base?.registeredAtMs ?: nowMs,
            expiresAtMs = expiresAtMs
        )
    }

    private fun registerPendingSignOutFromDetail(brief: ActivityBrief, detail: ActivityDetail, slot: AutoSignSlot?) {
        val courseId = brief.courseId ?: brief.course?.courseId ?: return
        val classId = brief.classId ?: brief.course?.classId ?: return
        registerPendingSignOut(
            courseId = courseId,
            classId = classId,
            courseName = brief.course?.name.orEmpty(),
            signInId = brief.id,
            signOutId = detail.signOutId,
            publishAtMs = detail.signOutPublishAtMs,
            slotId = slot?.id
        )
    }

    private fun registerPendingSignOutFromSignOutBrief(brief: ActivityBrief, slot: AutoSignSlot?) {
        val courseId = brief.courseId ?: brief.course?.courseId ?: return
        val classId = brief.classId ?: brief.course?.classId ?: return
        registerPendingSignOut(
            courseId = courseId,
            classId = classId,
            courseName = brief.course?.name.orEmpty(),
            signOutId = brief.id,
            slotId = slot?.id
        )
    }

    private fun removePendingSignOut(key: String) {
        pendingSignOuts.remove(key)
        signOutLastDoneAt.remove(key)
        signOutExtraMs.remove(key)
        signOutEmergencyKeys.remove(key)
        signOutEmergencyDelayMs.remove(key)
    }

    /** 签退本轮遇到临时失败（非应急模式）：按「随机附加 + 用户设置间隔」等待；若仍在应急模式则 3~5 秒重试。 */
    private fun rescheduleSignOutTransient(key: String, nowMs: Long) {
        signOutLastDoneAt[key] = nowMs
        signOutExtraMs[key] = signOutExtraDelayMs()
        if (key in signOutEmergencyKeys) {
            signOutEmergencyDelayMs[key] = randomAutoEmergencyRetryMs()
        }
    }

    private fun prunePendingSignOuts(nowMs: Long) {
        val expired = pendingSignOuts.values.filter { it.expiresAtMs <= nowMs }.map { it.key }
        expired.forEach { removePendingSignOut(it) }
        if (signOutRiskPausedUntilMs <= nowMs) signOutRiskPausedUntilMs = 0L
    }

    private fun resolveSignOutSlot(config: AutoSignConfig, task: PendingSignOut): AutoSignSlot? =
        task.slotId?.let { id -> config.slots.firstOrNull { it.id == id } }

    private fun computeSignOutTaskStates(
        config: AutoSignConfig,
        now: ZonedDateTime,
        nowMs: Long
    ): List<SignOutTaskState> {
        if (pendingSignOuts.isEmpty()) return emptyList()
        // 自动化签到时间段内（课程签到启用）：识别到签退活动后立即按当前时间段签退策略执行，不等待签退时间段；
        // 签退时间段为可选补充，仅在自动化时间段外额外提供轮询窗口。
        val activeSlot = AutoSignSchedule.activeSlot(config, now)
        val inAutoSlot = activeSlot?.courseActive == true
        val activeOccurrence = activeSlot?.let { AutoSignSchedule.slotOccurrenceKey(it, now) }
        if (inAutoSlot && signOutClosedOccurrence != null && signOutClosedOccurrence == activeOccurrence) {
            return emptyList()
        }
        val result = mutableListOf<SignOutTaskState>()
        for (task in pendingSignOuts.values) {
            if (task.expiresAtMs <= nowMs) continue
            val slot = if (inAutoSlot) activeSlot else resolveSignOutSlot(config, task)
            val policy = config.signOutPolicyFor(slot)
            val active = SignOutSchedule.activeWindow(policy, now)
            if (!inAutoSlot && active == null) {
                val nextStart = SignOutSchedule.nextStartMs(policy, now)
                val nextAt = listOfNotNull(nextStart, task.expiresAtMs).minOrNull()
                result += SignOutTaskState(task, policy, slot, null, false, nextAt)
                continue
            }
            if (!inAutoSlot && signOutRiskPausedUntilMs > nowMs) {
                val nextAt = listOfNotNull(active?.endMs, task.expiresAtMs).minOrNull()
                result += SignOutTaskState(task, policy, slot, active, false, nextAt)
                continue
            }
            // 已设置待发布签退时间但签退活动尚未发布：到发布时间戳 + 1~15 秒随机延迟后再请求
            if (task.signOutId == null && task.publishAtMs != null) {
                val publishCheckAt = task.publishAtMs + task.publishJitterMs
                if (nowMs < publishCheckAt) {
                    val nextAt = listOfNotNull(publishCheckAt, active?.endMs, task.expiresAtMs).minOrNull()
                    result += SignOutTaskState(task, policy, slot, active, false, nextAt)
                    continue
                }
            }
            val intervalMs =
                policy.intervalSec.coerceIn(AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC) * 1000L
            val lastDone = signOutLastDoneAt[task.key]
            val dueAt = when {
                lastDone == null -> nowMs
                task.key in signOutEmergencyKeys ->
                    lastDone + (signOutEmergencyDelayMs[task.key] ?: randomAutoEmergencyRetryMs())
                else -> lastDone + (signOutExtraMs[task.key] ?: 0L) + intervalMs
            }
            val due = nowMs >= dueAt
            result += SignOutTaskState(task, policy, slot, active, due, if (due) nowMs else dueAt)
        }
        return result
    }

    private fun nextSignOutEventAt(states: List<SignOutTaskState>): Long? =
        states.mapNotNull { it.nextAtMs }.minOrNull()

    private fun maxActiveSignOutWindowEndMs(
        config: AutoSignConfig,
        now: ZonedDateTime,
        nowMs: Long
    ): Long {
        if (pendingSignOuts.isEmpty()) return 0L
        var end = 0L
        for (task in pendingSignOuts.values) {
            if (task.expiresAtMs <= nowMs) continue
            val slot = resolveSignOutSlot(config, task)
            val policy = config.signOutPolicyFor(slot)
            SignOutSchedule.activeWindow(policy, now)?.let { active ->
                if (active.endMs > end) end = active.endMs
            }
        }
        return end
    }

    private fun signOutResultText(result: SignResult): String = when (result) {
        SignResult.SUCCESS -> "签退成功"
        SignResult.ALREADY -> "已签退过"
        SignResult.EXPIRED -> "签退已过期"
        SignResult.UNCONFIRMED -> "提交成功但签退状态未确认"
        else -> result.display
    }

    private fun recordSignOutFailure(id: Long): ActivityOutcome {
        signOutActivityAttempts[id] = (signOutActivityAttempts[id] ?: 0) + 1
        return ActivityOutcome.FAILED
    }

    private enum class ActivityOutcome { SUCCESS, FAILED, MANUAL, SKIPPED }

    private data class RefreshOutcome(
        val summary: String,
        val successDetected: Boolean,
        /** 断网/接口异常等临时失败：非应急模式下仍按用户设置间隔等待，联网恢复时可提前重试。 */
        val transientFailure: Boolean = false,
        /** 应急模式：存在进行中且仍需自动重试的签到/签退，下一轮按随机 3~5 秒重试。 */
        val emergency: Boolean = false
    )


    private fun formatClock(ms: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

    /** 用于在等待期间感知配置变化（时间段/开关/间隔/成功后停止变化）的签名。 */
    private fun scheduleSignature(config: AutoSignConfig, slot: AutoSignSlot): String {
        val cs = config.courseSettingsFor(slot)
        val gs = config.groupSettingsFor(slot)
        return listOf(
            slot.id, slot.day, slot.startMinute, slot.endMinute, slot.enabled,
            slot.courseActive, cs.intervalSec, cs.stopOnSuccess, cs.signOutPolicy.signature(),
            slot.groupActive, gs.intervalSec, gs.stopOnSuccess,
            config.groupChatIdsFor(slot).joinToString(",")
        ).joinToString("|")
    }

    /** 无每周计划时间段时（仅签退策略待处理）用于感知配置/时间段变化的签名。 */
    private fun idleSignature(config: AutoSignConfig): String = buildString {
        append(config.defaultCourse.signOutPolicy.signature()).append('|')
        config.slots.forEach { s ->
            append(s.id).append(':').append(s.day).append(',').append(s.startMinute).append('-')
                .append(s.endMinute).append(',').append(s.enabled).append(',')
                .append(s.courseActive).append(',').append(s.courseSettings?.signOutPolicy?.signature().orEmpty())
                .append(';')
        }
    }

    private fun nextStartText(config: AutoSignConfig, now: ZonedDateTime): String {
        val nextStart = AutoSignSchedule.nextStart(config, now) ?: return ""
        val minute = nextStart.hour * 60 + nextStart.minute
        return "，下次开始 ${AutoSignSchedule.dayName(nextStart.dayOfWeek.value)} ${AutoSignSchedule.formatMinute(minute)}"
    }


    suspend fun run() {
        val settings = CxApp.instance.settings
        while (currentCoroutineContext().isActive) {
            if (!isStillEnabled()) break
            val config = runCatching { settings.getAutoSignConfig(phone) }.getOrElse { AutoSignConfig() }
            val now = ZonedDateTime.now()
            val loopNowMs = System.currentTimeMillis()
            // 断网恢复：立即把仍在退避中的课程/群聊任务提前到现在重试，无需等退避计时结束
            val networkOnline = CxHttpClient.isNetworkAvailable()
            if (networkOnline && !lastNetworkAvailable) {
                scheduler.expediteTransientRetry(loopNowMs)
            }
            lastNetworkAvailable = networkOnline
            prunePendingSignOuts(loopNowMs)
            val slot = AutoSignSchedule.activeSlot(config, now)
            val account = runCatching { settings.getAccountState(phone) }.getOrNull()
            if (account != null) syncCookiesFromAccount(account.cookiesJson)

            // 登录态失效为全局暂停：检测到 cookie 更新（重新登录）后自动恢复
            if (authPaused) {
                val cookies = account?.cookiesJson.orEmpty()
                if (cookies.isNotBlank() && cookies != authPausedCookies) {
                    authPaused = false
                    authPausedCookies = ""
                }
            }

            // ---------- 不在任何计划时间段内 ----------
            if (slot == null) {
                scheduler.reset()
                // 离开时间段：签退策略的“完成后自动关闭”仅对触发的那个时间段实例生效
                signOutClosedOccurrence = null
                signOutClosedSlotId = null
                // 群列表缓存保留到 TTL 到期：避免每次进入新时间段首轮都强制重新拉群列表
                // 离开时间段：清空当前时间段的失败重试计数与风控熔断状态（签退策略独立运行，不清空）
                attemptsOccurrenceKey = null
                activityAttempts.clear()
                groupActivityAttempts.clear()
                riskPausedOccurrence = null
                riskPauseReason = ""
                val nextSlot = AutoSignSchedule.nextStart(config, now)
                val nextSlotMs = nextSlot?.toInstant()?.toEpochMilli()
                val signOutStates = computeSignOutTaskStates(config, now, loopNowMs)

                // 没有待处理签退任务：保持原有“等待下一个每周计划时间段”行为
                if (signOutStates.isEmpty()) {
                    val text = if (nextSlot == null) {
                        "未设置有效的计划时间段"
                    } else {
                        val nextMinute = nextSlot.hour * 60 + nextSlot.minute
                        "当前不在计划时间段，下次开始 ${AutoSignSchedule.dayName(nextSlot.dayOfWeek.value)} ${AutoSignSchedule.formatMinute(nextMinute)}"
                    }
                    updateRuntime {
                        it.copy(
                            inSchedule = false,
                            statusText = text,
                            nextRefreshAt = null,
                            activeSlotId = null,
                            courseNextAt = null,
                            groupNextAt = null,
                            courseStopped = false,
                            groupStopped = false,
                            signOutNextAt = null,
                            signOutPending = 0,
                            signOutClosed = false
                        )
                    }
                    updateNotification(text)
                    val waitMs = if (nextSlot == null) {
                        3000L
                    } else {
                        (nextSlotMs!! - System.currentTimeMillis()).coerceAtLeast(1000L).coerceAtMost(5000L)
                    }
                    delay(waitMs)
                    continue
                }

                // 存在待处理签退任务：允许在签退策略自定义的时间段内独立轮询（不在签退时间段内不请求）
                if (authPaused) {
                    val text = "登录态已失效，已暂停自动刷新与签退策略，请重新登录学习通账号（重新登录后自动恢复）"
                    updateRuntime {
                        it.copy(
                            inSchedule = false,
                            statusText = text,
                            nextRefreshAt = null,
                            activeSlotId = null,
                            courseNextAt = null,
                            groupNextAt = null,
                            courseStopped = false,
                            groupStopped = false,
                            signOutNextAt = null,
                            signOutPending = pendingSignOuts.size,
                            signOutClosed = false
                        )
                    }
                    updateNotification(text)
                    delay(2000L)
                    continue
                }

                // 账号级风控保护：仅当当前账号触发平台风控时在冷却窗口内暂停，其他账号不受影响
                if (DeviceRiskGuard.pauseRemainingMs(phone) > 0L) {
                    pauseForDeviceRiskGuard(config, null, null)
                    continue
                }

                val dueStates = signOutStates.filter { it.due }
                if (dueStates.isNotEmpty()) {
                    val workingText = "正在执行签退策略（${dueStates.size} 个待签退课程）..."
                    updateRuntime {
                        it.copy(
                            inSchedule = false,
                            statusText = workingText,
                            nextRefreshAt = null,
                            activeSlotId = null,
                            courseNextAt = null,
                            groupNextAt = null,
                            courseStopped = false,
                            groupStopped = false,
                            signOutNextAt = null,
                            signOutPending = pendingSignOuts.size,
                            signOutClosed = false
                        )
                    }
                    updateNotification(workingText)
                    pendingGlobalSignal = null
                    pendingGlobalMessage = null
                    val outcome = try {
                        withDeviceTurn { performSignOutRefresh(config, account, dueStates) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        RefreshOutcome("签退刷新异常：${CxHttpClient.describeError(e)}", false, transientFailure = true)
                    }
                    val signal = pendingGlobalSignal
                    val signalMsg = pendingGlobalMessage
                    pendingGlobalSignal = null
                    pendingGlobalMessage = null
                    val doneAt = System.currentTimeMillis()
                    // 签退策略开启“完成后自动关闭”：成功签退后清理同一时间段内的其余待签退任务
                    if (outcome.successDetected) {
                        val closeDefault = dueStates.any { it.policy.closeOnSuccess && it.slot?.id == null }
                        val closedSlotIds = dueStates.filter { it.policy.closeOnSuccess }.mapNotNull { it.slot?.id }.toSet()
                        if (closeDefault || closedSlotIds.isNotEmpty()) {
                            pendingSignOuts.values.filter { task ->
                                (task.slotId == null && closeDefault) ||
                                    (task.slotId != null && task.slotId in closedSlotIds)
                            }.map { it.key }.forEach { removePendingSignOut(it) }
                        }
                    }
                    if (signal != null) {
                        if (signal == SignResult.AUTH_FAILED) {
                            authPaused = true
                            authPausedCookies = account?.cookiesJson.orEmpty()
                            val text = "登录态已失效，已暂停自动刷新与签退策略，请重新登录学习通账号（重新登录后自动恢复）"
                            updateRuntime {
                                it.copy(
                                    inSchedule = false,
                                    statusText = text,
                                    lastRefreshAt = doneAt,
                                    nextRefreshAt = null,
                                    activeSlotId = null,
                                    courseNextAt = null,
                                    groupNextAt = null,
                                    courseStopped = false,
                                    groupStopped = false,
                                    signOutNextAt = null,
                                    signOutPending = pendingSignOuts.size,
                                    signOutClosed = false
                                )
                            }
                            updateNotification(text)
                        } else {
                            val endMs = maxActiveSignOutWindowEndMs(config, now, loopNowMs)
                            signOutRiskPausedUntilMs = maxOf(signOutRiskPausedUntilMs, endMs)
                            val reason = signalMsg?.take(40) ?: signal.display
                            val reasonText = reason.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                            val text = "触发平台限制/签到环境异常$reasonText，签退策略本时间段已暂停，下一签退时间段恢复"
                            updateRuntime {
                                it.copy(
                                    inSchedule = false,
                                    statusText = text,
                                    lastRefreshAt = doneAt,
                                    nextRefreshAt = null,
                                    activeSlotId = null,
                                    courseNextAt = null,
                                    groupNextAt = null,
                                    courseStopped = false,
                                    groupStopped = false,
                                    signOutNextAt = null,
                                    signOutPending = pendingSignOuts.size,
                                    signOutClosed = false
                                )
                            }
                            updateNotification(text)
                        }
                        delay(2000L)
                        continue
                    }
                    if (signal == null) {
                        if (outcome.transientFailure) {
                            // 断网/接口临时异常：非应急模式仍遵守用户设置的刷新间隔；应急模式保留 3~5 秒重试
                            dueStates.forEach { rescheduleSignOutTransient(it.task.key, doneAt) }
                        }
                    }
                    prunePendingSignOuts(System.currentTimeMillis())
                    val afterNow = ZonedDateTime.now()
                    val afterMs = System.currentTimeMillis()
                    val nextSignOut = nextSignOutEventAt(computeSignOutTaskStates(config, afterNow, afterMs))
                    val nextAt = listOfNotNull(nextSignOut, nextSlotMs).minOrNull() ?: (afterMs + 2000L)
                    val summary = outcome.summary
                    val text = buildString {
                        append("签退策略 ${formatClock(doneAt)} · $summary")
                        if (pendingSignOuts.isNotEmpty()) append(" · 待处理 ${pendingSignOuts.size} 个")
                    }
                    updateRuntime {
                        it.copy(
                            inSchedule = false,
                            statusText = text,
                            lastRefreshAt = doneAt,
                            nextRefreshAt = nextAt,
                            lastSummary = summary,
                            activeSlotId = null,
                            courseNextAt = null,
                            groupNextAt = null,
                            courseStopped = false,
                            groupStopped = false,
                            signOutNextAt = nextSignOut,
                            signOutPending = pendingSignOuts.size,
                            signOutClosed = false
                        )
                    }
                    updateNotification(text)
                    waitUntilIdleEvent(nextAt, idleSignature(config))
                    continue
                }

                // 有签退任务但当前不在签退时间段 / 等待签退发布时间：只等待，不请求
                val nextSignOut = nextSignOutEventAt(signOutStates)
                val nextAt = listOfNotNull(nextSignOut, nextSlotMs).minOrNull() ?: (loopNowMs + 2000L)
                val anyInWindow = signOutStates.any { it.activeWindow != null }
                val hasOptionalWindows = pendingSignOuts.values.any { task ->
                    config.signOutPolicyFor(resolveSignOutSlot(config, task)).windows.isNotEmpty()
                }
                val text = when {
                    anyInWindow -> "签退策略运行中，等待下一次签退刷新（待处理 ${pendingSignOuts.size} 个课程签退）"
                    hasOptionalWindows -> "当前不在每周计划或签退策略时间段，等待签退时间段（待处理 ${pendingSignOuts.size} 个课程签退）"
                    else -> "当前不在自动化签到时间段，待处理 ${pendingSignOuts.size} 个课程签退将在下一时间段继续（未设置可选签退时间段）"
                }
                updateRuntime {
                    it.copy(
                        inSchedule = false,
                        statusText = text,
                        nextRefreshAt = nextAt,
                        activeSlotId = null,
                        courseNextAt = null,
                        groupNextAt = null,
                        courseStopped = false,
                        groupStopped = false,
                        signOutNextAt = nextSignOut,
                        signOutPending = pendingSignOuts.size,
                        signOutClosed = false
                    )
                }
                updateNotification(text)
                waitUntilIdleEvent(nextAt, idleSignature(config))
                continue
            }

            // ---------- 当前时间段：解析本时间段生效设置（独立设置或全局默认） ----------
            val occurrenceKey = AutoSignSchedule.slotOccurrenceKey(slot, now)
            resetSlotAttemptsIfNeeded(occurrenceKey)
            // “签退完成后自动关闭”仅作用于触发的当前时间段实例，下一时间段自动恢复
            if (signOutClosedOccurrence != null && signOutClosedOccurrence != occurrenceKey) {
                signOutClosedOccurrence = null
                signOutClosedSlotId = null
            }
            if (signOutClosedOccurrence == occurrenceKey && !config.signOutPolicyFor(slot).closeOnSuccess) {
                signOutClosedOccurrence = null
                signOutClosedSlotId = null
            }
            val signOutClosedNow = signOutClosedOccurrence == occurrenceKey
            if (signOutClosedNow) {
                val closedId = signOutClosedSlotId
                pendingSignOuts.values
                    .filter { it.slotId == null || it.slotId == closedId }
                    .map { it.key }
                    .forEach { removePendingSignOut(it) }
            }

            // 登录态失效（AUTH_FAILED）：暂停全部自动刷新，提示重新登录；检测到 cookie 更新（重新登录）后自动恢复
            if (authPaused) {
                val cookies = account?.cookiesJson.orEmpty()
                if (cookies.isNotBlank() && cookies != authPausedCookies) {
                    authPaused = false
                    authPausedCookies = ""
                } else {
                    val text = "登录态已失效，已暂停自动刷新与签退策略，请重新登录学习通账号（重新登录后自动恢复）"
                    updateRuntime {
                        it.copy(
                            inSchedule = true,
                            statusText = text,
                            nextRefreshAt = null,
                            activeSlotId = slot.id,
                            courseNextAt = null,
                            groupNextAt = null,
                            courseStopped = false,
                            groupStopped = false,
                            signOutNextAt = null,
                            signOutPending = pendingSignOuts.size,
                            signOutClosed = signOutClosedNow
                        )
                    }
                    updateNotification(text)
                    delay(2000L)
                    continue
                }
            }

            // 平台风控/环境异常熔断：当前时间段剩余时间内课程、群聊与签退策略均不再自动刷新，下一时间段恢复
            if (riskPausedOccurrence == occurrenceKey) {
                val reasonText = riskPauseReason.takeIf { it.isNotBlank() }?.let { "（${it.take(40)}）" }.orEmpty()
                val text = "触发平台限制/签到环境异常$reasonText，本时间段已暂停自动刷新（含签退策略），下一时间段恢复" +
                    nextStartText(config, now)
                updateRuntime {
                    it.copy(
                        inSchedule = true,
                        statusText = text,
                        nextRefreshAt = null,
                        activeSlotId = slot.id,
                        courseNextAt = null,
                        groupNextAt = null,
                        courseStopped = false,
                        groupStopped = false,
                        signOutNextAt = null,
                        signOutPending = pendingSignOuts.size,
                        signOutClosed = signOutClosedNow
                    )
                }
                updateNotification(text)
                delay(2000L)
                continue
            }

            // 账号级风控保护：仅当前账号触发平台风控时，暂停到该账号自己的冷却窗口结束
            if (DeviceRiskGuard.pauseRemainingMs(phone) > 0L) {
                pauseForDeviceRiskGuard(config, slot, occurrenceKey, signOutClosedNow)
                continue
            }

            val courseActive = slot.courseActive
            val groupActive = slot.groupActive
            val groupConfigured = config.groupChatIdsFor(slot).isNotEmpty()
            val groupSchedulable = groupActive && groupConfigured
            val courseSettings = config.courseSettingsFor(slot)
            val groupSettings = config.groupSettingsFor(slot)
            val syncNow = System.currentTimeMillis()
            scheduler.sync(
                occurrenceKey = occurrenceKey,
                now = syncNow,
                courseActive = courseActive,
                courseIntervalSec = courseSettings.intervalSec,
                groupActive = groupSchedulable,
                groupIntervalSec = groupSettings.intervalSec
            )
            val courseStopped = scheduler.isCourseStopped(occurrenceKey)
            val groupStopped = scheduler.isGroupStopped(occurrenceKey)
            val courseRunnable = courseActive && !courseStopped
            val groupRunnable = groupSchedulable && !groupStopped

            if (!courseActive && !groupActive && pendingSignOuts.isEmpty()) {
                val text = "当前时间段未启用课程签到与群聊签到，等待下一个时间段"
                updateRuntime {
                    it.copy(
                        inSchedule = true,
                        statusText = text,
                        nextRefreshAt = null,
                        activeSlotId = slot.id,
                        courseNextAt = null,
                        groupNextAt = null,
                        courseStopped = false,
                        groupStopped = false,
                        signOutNextAt = null,
                        signOutPending = 0,
                        signOutClosed = signOutClosedNow
                    )
                }
                updateNotification(text)
                delay(2000L)
                continue
            }

            if (!courseRunnable && !groupRunnable && pendingSignOuts.isEmpty() &&
                groupActive && !groupStopped && !groupConfigured
            ) {
                val text = "当前时间段群聊签到未选择目标群聊，选择目标群聊后将自动继续" + nextStartText(config, now)
                updateRuntime {
                    it.copy(
                        inSchedule = true,
                        statusText = text,
                        nextRefreshAt = null,
                        activeSlotId = slot.id,
                        courseNextAt = null,
                        groupNextAt = null,
                        courseStopped = courseStopped,
                        groupStopped = false,
                        signOutNextAt = null,
                        signOutPending = 0,
                        signOutClosed = signOutClosedNow
                    )
                }
                updateNotification(text)
                // 低频等待而非每秒空转；配置/选择目标群聊变化时签名变化会立即唤醒
                waitUntilNext(System.currentTimeMillis() + 5_000L, occurrenceKey, scheduleSignature(config, slot))
                continue
            }

            if (!courseRunnable && !groupRunnable && pendingSignOuts.isEmpty()) {
                val stoppedParts = buildList {
                    if (courseActive && courseStopped) add("课程签到")
                    if (groupActive && groupStopped) add("群聊签到")
                    if (signOutClosedNow) add("签退策略")
                }
                val text = when {
                    signOutClosedNow && stoppedParts.size == 1 ->
                        "当前时间段签退策略完成后已自动关闭，已停止刷新" + nextStartText(config, now)
                    stoppedParts.isEmpty() -> "当前时间段任务已全部完成，已自动停止刷新" + nextStartText(config, now)
                    else -> "当前时间段${stoppedParts.joinToString("、")}已成功完成，已自动停止刷新" + nextStartText(config, now)
                }
                updateRuntime {
                    it.copy(
                        inSchedule = true,
                        statusText = text,
                        nextRefreshAt = null,
                        activeSlotId = slot.id,
                        courseNextAt = null,
                        groupNextAt = null,
                        courseStopped = courseStopped,
                        groupStopped = groupStopped,
                        signOutNextAt = null,
                        signOutPending = 0,
                        signOutClosed = signOutClosedNow
                    )
                }
                updateNotification(text)
                delay(2000L)
                continue
            }

            // 账号未登录 / 信息不完整：按当前仍可运行的类别里较短的设定间隔等待，并附加 1~15 秒随机延迟
            if (account == null || account.phone.isBlank() || account.cookiesJson.isBlank() ||
                account.uid.toLongOrNull() == null
            ) {
                val signOutStates = computeSignOutTaskStates(config, now, System.currentTimeMillis())
                val signOutNext = nextSignOutEventAt(signOutStates)
                val intervals = buildList {
                    courseSettings.intervalSec.takeIf { courseRunnable }?.let { add(it) }
                    groupSettings.intervalSec.takeIf { groupRunnable }?.let { add(it) }
                    signOutStates.map { it.policy.intervalSec }.minOrNull()?.let { add(it) }
                }
                val intervalSec = (intervals.minOrNull() ?: 60).coerceIn(
                    AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC
                )
                val nextMain = System.currentTimeMillis() + intervalSec * 1000L + randomAutoPollExtraMs()
                val nextAt = listOfNotNull(
                    nextMain.takeIf { courseRunnable || groupRunnable || signOutStates.isEmpty() },
                    signOutNext
                ).minOrNull() ?: nextMain
                val text = "当前账号未登录或登录信息不完整，等待登录后再刷新"
                updateRuntime {
                    it.copy(
                        inSchedule = true,
                        statusText = text,
                        nextRefreshAt = nextAt,
                        activeSlotId = slot.id,
                        courseNextAt = nextMain.takeIf { courseRunnable },
                        groupNextAt = nextMain.takeIf { groupRunnable },
                        courseStopped = courseStopped,
                        groupStopped = groupStopped,
                        signOutNextAt = signOutNext,
                        signOutPending = pendingSignOuts.size,
                        signOutClosed = signOutClosedNow
                    )
                }
                updateNotification(text)
                waitUntilNext(nextAt, occurrenceKey, scheduleSignature(config, slot))
                continue
            }

            val nowMs = System.currentTimeMillis()
            val courseDue = scheduler.courseDue(nowMs, courseActive, occurrenceKey)
            val groupDue = scheduler.groupDue(nowMs, groupSchedulable, occurrenceKey)
            val signOutStatesNow = computeSignOutTaskStates(config, now, nowMs)
            val signOutDueStates = signOutStatesNow.filter { it.due }
            val signOutNextNow = nextSignOutEventAt(signOutStatesNow)

            if (!courseDue && !groupDue && signOutDueStates.isEmpty()) {
                val mainWaiting = scheduler.earliestNextAt(nowMs, courseActive, groupSchedulable, occurrenceKey)
                val waitingFor = listOfNotNull(mainWaiting, signOutNextNow).minOrNull()
                    ?: (nowMs + 1000L)
                updateRuntime {
                    it.copy(
                        inSchedule = true,
                        activeSlotId = slot.id,
                        nextRefreshAt = waitingFor,
                        courseNextAt = scheduler.activeCourseNextAt(courseActive, occurrenceKey),
                        groupNextAt = scheduler.activeGroupNextAt(groupSchedulable, occurrenceKey),
                        courseStopped = courseStopped,
                        groupStopped = groupStopped,
                        signOutNextAt = signOutNextNow,
                        signOutPending = pendingSignOuts.size,
                        signOutClosed = signOutClosedNow
                    )
                }
                waitUntilNext(waitingFor, occurrenceKey, scheduleSignature(config, slot))
                continue
            }

            val parts = mutableListOf<String>()
            if (courseDue) parts.add("正在刷新课程签到...")
            if (groupDue) parts.add("正在刷新群聊签到...")
            if (signOutDueStates.isNotEmpty()) parts.add("正在执行签退策略（${signOutDueStates.size} 个待签退课程）...")
            val workingText = parts.joinToString(" / ")
            updateRuntime {
                it.copy(
                    inSchedule = true,
                    statusText = workingText,
                    nextRefreshAt = null,
                    activeSlotId = slot.id,
                    courseNextAt = scheduler.activeCourseNextAt(courseActive, occurrenceKey),
                    groupNextAt = scheduler.activeGroupNextAt(groupSchedulable, occurrenceKey),
                    courseStopped = courseStopped,
                    groupStopped = groupStopped,
                    signOutNextAt = null,
                    signOutPending = pendingSignOuts.size,
                    signOutClosed = signOutClosedNow
                )
            }
            updateNotification(workingText)

            // ---------- 分别执行到期的一类或两类刷新，并各自独立重排下一次时间 ----------
            pendingGlobalSignal = null
            pendingGlobalMessage = null
            var courseSuccess = false
            var groupSuccess = false
            var courseTransientFailure = false
            var groupTransientFailure = false
            val summaries = mutableListOf<String>()
            var signOutClosedAfter = signOutClosedNow
            if (courseDue) {
                val outcome = try {
                    withDeviceTurn { performRefresh(config, account, slot, courseSettings) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RefreshOutcome("课程刷新异常：${CxHttpClient.describeError(e)}", false, transientFailure = true)
                }
                summaries += outcome.summary
                courseSuccess = outcome.successDetected
                // 只重排课程签到自己的下一次刷新时间，不影响群聊签到
                val courseDoneMs = System.currentTimeMillis()
                when {
                    outcome.emergency && pendingGlobalSignal == null ->
                        scheduler.markCourseDone(courseDoneMs, emergency = true)
                    outcome.transientFailure && pendingGlobalSignal == null ->
                        scheduler.markCourseTransientFailure(courseDoneMs)
                    else -> scheduler.markCourseDone(courseDoneMs)
                }
                if (outcome.transientFailure && pendingGlobalSignal == null) {
                    courseTransientFailure = true
                } else if (courseSuccess && courseSettings.stopOnSuccess) {
                    scheduler.markCourseStopped(occurrenceKey)
                }
            }
            // 课程刷新已捕获到全局信号（风控/环境异常/登录失效）时，本轮不再继续群聊刷新
            if (groupDue && pendingGlobalSignal == null) {
                val outcome = try {
                    withDeviceTurn { performGroupRefresh(config, account, slot, groupSettings) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RefreshOutcome("群聊刷新异常：${CxHttpClient.describeError(e)}", false, transientFailure = true)
                }
                summaries += outcome.summary
                groupSuccess = outcome.successDetected
                // 只重排群聊签到自己的下一次刷新时间，不影响课程签到
                val groupDoneMs = System.currentTimeMillis()
                when {
                    outcome.emergency && pendingGlobalSignal == null ->
                        scheduler.markGroupDone(groupDoneMs, emergency = true)
                    outcome.transientFailure && pendingGlobalSignal == null ->
                        scheduler.markGroupTransientFailure(groupDoneMs)
                    else -> scheduler.markGroupDone(groupDoneMs)
                }
                if (outcome.transientFailure && pendingGlobalSignal == null) {
                    groupTransientFailure = true
                } else if (groupSuccess && groupSettings.stopOnSuccess) {
                    scheduler.markGroupStopped(occurrenceKey)
                }
            }
            // 签退策略独立执行：即使主签到已“成功后停止”，待处理签退仍按签退策略继续轮询处理
            if (signOutDueStates.isNotEmpty() && pendingGlobalSignal == null) {
                val outcome = try {
                    withDeviceTurn { performSignOutRefresh(config, account, signOutDueStates) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RefreshOutcome("签退刷新异常：${CxHttpClient.describeError(e)}", false, transientFailure = true)
                }
                summaries += outcome.summary
                val doneMs = System.currentTimeMillis()
                if (outcome.transientFailure) {
                    // 临时失败：非应急模式仍按用户设置的签退间隔；应急模式按 3~5 秒重试
                    signOutDueStates.forEach { rescheduleSignOutTransient(it.task.key, doneMs) }
                }
                // 用户提前开启“签退完成后自动关闭”：本时间段成功完成签退后关闭签退策略并清理待处理任务，
                // 下一时间段自动恢复；主签到是否“成功后停止”不受影响。
                if (outcome.successDetected && config.signOutPolicyFor(slot).closeOnSuccess) {
                    signOutClosedOccurrence = occurrenceKey
                    signOutClosedSlotId = slot.id
                    signOutClosedAfter = true
                    pendingSignOuts.values
                        .filter {
                            it.slotId == null || it.slotId == slot.id ||
                                resolveSignOutSlot(config, it)?.id == slot.id
                        }
                        .map { it.key }
                        .forEach { removePendingSignOut(it) }
                }
            }

            // ---------- 全局熔断 / 暂停：LIMITING、ENVIRONMENT_ERROR、AUTH_FAILED ----------
            val signal = pendingGlobalSignal
            if (signal != null) {
                val signalMsg = pendingGlobalMessage
                pendingGlobalSignal = null
                pendingGlobalMessage = null
                val doneAt = System.currentTimeMillis()
                if (signal == SignResult.AUTH_FAILED) {
                    authPaused = true
                    authPausedCookies = account.cookiesJson
                    val text = "登录态已失效，已暂停自动刷新与签退策略，请重新登录学习通账号（重新登录后自动恢复）"
                    updateRuntime {
                        it.copy(
                            inSchedule = true,
                            statusText = text,
                            lastRefreshAt = doneAt,
                            nextRefreshAt = null,
                            activeSlotId = slot.id,
                            courseNextAt = null,
                            groupNextAt = null,
                            courseStopped = false,
                            groupStopped = false,
                            signOutNextAt = null,
                            signOutPending = pendingSignOuts.size,
                            signOutClosed = signOutClosedAfter
                        )
                    }
                    updateNotification(text)
                } else {
                    riskPausedOccurrence = occurrenceKey
                    riskPauseReason = signalMsg?.take(40) ?: signal.display
                    // 同步暂停当前签退时间段内剩余的签退轮询
                    val activeSignOutEnd = maxActiveSignOutWindowEndMs(config, now, doneAt)
                    if (activeSignOutEnd > 0L) {
                        signOutRiskPausedUntilMs = maxOf(signOutRiskPausedUntilMs, activeSignOutEnd)
                    }
                    val reasonText = riskPauseReason.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                    val text = "触发平台限制/签到环境异常$reasonText，本时间段已暂停自动刷新（含签退策略），下一时间段恢复" +
                        nextStartText(config, now)
                    updateRuntime {
                        it.copy(
                            inSchedule = true,
                            statusText = text,
                            lastRefreshAt = doneAt,
                            nextRefreshAt = null,
                            activeSlotId = slot.id,
                            courseNextAt = null,
                            groupNextAt = null,
                            courseStopped = false,
                            groupStopped = false,
                            signOutNextAt = null,
                            signOutPending = pendingSignOuts.size,
                            signOutClosed = signOutClosedAfter
                        )
                    }
                    updateNotification(text)
                }
                delay(2000L)
                continue
            }

            val summary = summaries.joinToString("；")
            val doneAt = System.currentTimeMillis()
            prunePendingSignOuts(doneAt)
            val cStoppedNow = scheduler.isCourseStopped(occurrenceKey)
            val gStoppedNow = scheduler.isGroupStopped(occurrenceKey)
            val courseNext = scheduler.activeCourseNextAt(courseActive, occurrenceKey)
            val groupNext = scheduler.activeGroupNextAt(groupSchedulable, occurrenceKey)
            val signOutNextAfter = nextSignOutEventAt(
                computeSignOutTaskStates(config, ZonedDateTime.now(), doneAt)
            )
            val signOutPendingCount = pendingSignOuts.size
            val nextAt = listOfNotNull(courseNext, groupNext, signOutNextAfter).minOrNull()

            val stopSuffix = buildString {
                if (courseActive && cStoppedNow) append("课程签到已成功停止刷新")
                if (groupActive && gStoppedNow) {
                    if (isNotEmpty()) append("，")
                    append("群聊签到已成功停止刷新")
                }
                if (signOutClosedAfter) {
                    if (isNotEmpty()) append("，")
                    append("签退策略完成后已自动关闭")
                }
            }
            val text = buildString {
                append("上次刷新 ${formatClock(doneAt)} · $summary")
                if (courseTransientFailure || groupTransientFailure) append(" · 网络/接口异常，将快速重试")
                if (stopSuffix.isNotEmpty()) append(" · $stopSuffix")
                if (signOutPendingCount > 0) append(" · 待处理签退 $signOutPendingCount 个")
            }
            updateRuntime {
                it.copy(
                    inSchedule = true,
                    statusText = text,
                    lastRefreshAt = doneAt,
                    nextRefreshAt = nextAt,
                    lastSummary = summary,
                    activeSlotId = slot.id,
                    courseNextAt = courseNext,
                    groupNextAt = groupNext,
                    courseStopped = cStoppedNow,
                    groupStopped = gStoppedNow,
                    signOutNextAt = signOutNextAfter,
                    signOutPending = signOutPendingCount,
                    signOutClosed = signOutClosedAfter
                )
            }
            updateNotification(text)
            if (nextAt != null) {
                waitUntilNext(nextAt, occurrenceKey, scheduleSignature(config, slot))
            } else {
                // 当前时间段各类任务都已成功停止：短暂等待后由外层转入“已停止刷新”状态
                delay(2000L)
            }
        }
    }

    /**
     * 等待到 nextAt。等待期间每秒检查一次：
     * - 离开当前时间段 / 切换到另一个时间段实例；
     * - 配置发生变化（开关、间隔、成功后停止、时间段起止时间等）。
     * 任一变化都立即返回，由外层重新 sync 并按新设置重排，不会傻等到旧的下次刷新时刻。
     */
    private suspend fun waitUntilNext(
        nextAt: Long,
        occurrenceKey: String,
        signature: String,
        exitOnGuardRelease: Boolean = false
    ) {
        val settings = CxApp.instance.settings
        var sawOffline = !CxHttpClient.isNetworkAvailable()
        while (true) {
            if (!isStillEnabled()) return
            val nowMs = System.currentTimeMillis()
            if (exitOnGuardRelease && DeviceRiskGuard.pauseRemainingMs(phone) <= 0L) return
            if (nowMs >= nextAt) return
            val online = CxHttpClient.isNetworkAvailable()
            if (online && sawOffline) return
            if (!online) sawOffline = true
            val cfg = runCatching { settings.getAutoSignConfig(phone) }.getOrNull()
            if (cfg != null) {
                val now = ZonedDateTime.now()
                val slotNow = AutoSignSchedule.activeSlot(cfg, now)
                if (slotNow == null) return
                if (AutoSignSchedule.slotOccurrenceKey(slotNow, now) != occurrenceKey) return
                if (scheduleSignature(cfg, slotNow) != signature) return
            }
            delay(minOf(nextAt - nowMs, 1000L))
        }
    }

    /** 无每周计划时间段、仅等待签退策略/下一个计划时间段时的等待：配置或时间段变化立即返回。 */
    private suspend fun waitUntilIdleEvent(
        nextAt: Long,
        signature: String,
        exitOnGuardRelease: Boolean = false
    ) {
        val settings = CxApp.instance.settings
        var sawOffline = !CxHttpClient.isNetworkAvailable()
        while (true) {
            if (!isStillEnabled()) return
            val nowMs = System.currentTimeMillis()
            if (exitOnGuardRelease && DeviceRiskGuard.pauseRemainingMs(phone) <= 0L) return
            if (nowMs >= nextAt) return
            val online = CxHttpClient.isNetworkAvailable()
            if (online && sawOffline) return
            if (!online) sawOffline = true
            val cfg = runCatching { settings.getAutoSignConfig(phone) }.getOrNull()
            if (cfg != null && idleSignature(cfg) != signature) return
            delay(minOf(nextAt - nowMs, 1000L).coerceAtLeast(200L))
        }
    }

    private suspend fun performRefresh(
        config: AutoSignConfig,
        account: AccountState,
        slot: AutoSignSlot?,
        courseSettings: CourseSignSettings
    ): RefreshOutcome {
        if (!CxHttpClient.isNetworkAvailable()) {
            return RefreshOutcome("设备当前无可用网络，联网后将自动重试", false, transientFailure = true)
        }
        val fid = account.schoolId.ifBlank { "0" }
        val courses = try {
            SharedRequestCache.loadCourseList(phone, force = false) { client.getCourseList() }
        } catch (e: SignException) {
            val global = noteGlobalSignal(e.result, e.message)
            return RefreshOutcome("拉取课程失败：${e.result.display}", false, transientFailure = !global)
        } catch (e: Exception) {
            return RefreshOutcome("拉取课程失败：${CxHttpClient.describeError(e)}", false, transientFailure = true)
        }
        if (courses.isEmpty()) return RefreshOutcome("未获取到课程列表", false)

        val active = mutableListOf<ActivityBrief>()
        val signOutBriefs = mutableListOf<ActivityBrief>()
        var listFailures = 0
        for ((index, c) in courses.withIndex()) {
            // R7：课程之间保持原有 300~800ms 基线间隔；发现进行中签到进入应急模式后压缩到 120~350ms
            if (index > 0) RequestPacer.betweenRequestDelay(phone, 300L, 800L)
            val list = try {
                SharedRequestCache.loadCourseActivities(phone, c.courseId, c.classId, force = false) {
                    client.activityList(fid, c.courseId, c.classId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignException) {
                if (noteGlobalSignal(e.result, e.message)) {
                    return RefreshOutcome("课程刷新已暂停：${e.result.display}", false)
                }
                listFailures++
                continue
            } catch (e: Exception) {
                listFailures++
                continue
            }
            // 主签到刷新只处理普通/签到码等主签到活动；签退活动（type/activeType=74）登记后交由签退策略处理
            list.filter { it.status == 1 && !it.isSignOut && (it.type == 2 || it.activeType == 2) }
                .map { it.copy(course = c, courseId = c.courseId, classId = c.classId) }
                .let { active.addAll(it) }
            list.filter { it.status == 1 && it.isSignOut }
                .map { it.copy(course = c, courseId = c.courseId, classId = c.classId) }
                .let { signOutBriefs.addAll(it) }
        }
        if (pendingGlobalSignal != null) {
            val display = pendingGlobalSignal?.display ?: "已暂停"
            return RefreshOutcome("课程刷新已暂停：$display", false)
        }
        // 识别到独立签退活动：登记到签退策略（按用户设置的签退时间段与签退行为处理，不占用主签到停止逻辑）
        if (signOutBriefs.isNotEmpty()) {
            signOutBriefs.forEach { registerPendingSignOutFromSignOutBrief(it, slot) }
        }
        // R7 应急模式：只要发现任何进行中的签到/签退，立即切换到短间隔、取消长停顿
        if (active.isNotEmpty() || signOutBriefs.isNotEmpty()) {
            RequestPacer.enterEmergency(phone)
        }
        if (active.isEmpty() && signOutBriefs.isEmpty() && listFailures > 0) {
            return RefreshOutcome(
                "拉取课程签到失败（$listFailures/${courses.size} 门课程），请检查网络后重试",
                false,
                transientFailure = true
            )
        }
        if (active.isEmpty()) {
            return if (signOutBriefs.isNotEmpty()) {
                RefreshOutcome("未发现进行中的课程签到，已识别 ${signOutBriefs.size} 个签退活动交由签退策略处理", false)
            } else {
                RefreshOutcome("未发现进行中的课程签到", false)
            }
        }

        // 有进行中的课程签到时，即使息屏/锁屏也先唤醒屏幕并尝试解锁，再依次处理全部签到
        ScreenUnlocker.begin(context)
        var summary = ""
        var successDetected = false
        try {
            RequestPacer.betweenRequestDelay(phone, 250L, 250L)
            var processed = 0
            var okCount = 0
            var failCount = 0
            var manualCount = 0
            val ordered = active.sortedByDescending { it.id }
            // 已经不在进行中活动列表里的签到不再保持应急重试标记
            emergencyCourseIds.retainAll(ordered.map { it.id }.toSet())
            for ((index, brief) in ordered.withIndex()) {
                if (pendingGlobalSignal != null) break
                // R7：多个进行中活动之间保持 500~1000ms 基线间隔（应急模式 120~350ms）
                if (index > 0) RequestPacer.betweenRequestDelay(phone, 500L, 1_000L)
                when (processActivity(brief, config, account, slot, courseSettings)) {
                    ActivityOutcome.SUCCESS -> {
                        processed++; okCount++; successDetected = true
                        emergencyCourseIds.remove(brief.id)
                    }
                    ActivityOutcome.FAILED -> {
                        processed++; failCount++
                        if ((activityAttempts[brief.id] ?: 0) < MAX_ACTIVITY_ATTEMPTS) {
                            emergencyCourseIds.add(brief.id)
                        } else {
                            emergencyCourseIds.remove(brief.id)
                        }
                    }
                    ActivityOutcome.MANUAL -> {
                        manualCount++
                        emergencyCourseIds.remove(brief.id)
                    }
                    ActivityOutcome.SKIPPED -> {
                        // 30s 冷却内跳过时保留应急标记；已处理/需手动/达到 2 次上限则不再应急重试
                        if (brief.id in handledIds || brief.id in manualIds ||
                            (activityAttempts[brief.id] ?: 0) >= MAX_ACTIVITY_ATTEMPTS
                        ) {
                            emergencyCourseIds.remove(brief.id)
                        }
                    }
                }
            }
            val parts = mutableListOf<String>()
            if (processed > 0) parts.add("处理 $processed 个")
            if (okCount > 0) parts.add("成功 $okCount 个")
            if (failCount > 0) parts.add("失败 $failCount 个")
            if (manualCount > 0) parts.add("需手动 $manualCount 个")
            summary = if (parts.isEmpty()) {
                "发现 ${active.size} 个签到，均未自动处理"
            } else {
                "发现 ${active.size} 个签到，" + parts.joinToString("、")
            }
        } finally {
            ScreenUnlocker.end()
        }
        val emergency = pendingGlobalSignal == null && emergencyCourseIds.isNotEmpty()
        return RefreshOutcome(summary, successDetected, emergency = emergency)
    }

    /**
     * 课程签退策略：自动化签到时间段内识别到签退活动会立即按当前时间段签退策略执行；
     * 自动化时间段外仍可在可选的签退时间段内按独立频率与行为设置处理已登记签退。
     * 主签到“成功后停止”不会停止这里；签退失败与主签到一致，同一签退活动最多尝试 2 次。
     */
    private suspend fun performSignOutRefresh(
        config: AutoSignConfig,
        account: AccountState?,
        dueStates: List<SignOutTaskState>
    ): RefreshOutcome {
        if (!CxHttpClient.isNetworkAvailable()) {
            return RefreshOutcome("签退：设备当前无可用网络，联网后将自动重试", false, transientFailure = true)
        }
        if (account == null || account.phone.isBlank() || account.cookiesJson.isBlank() ||
            account.uid.toLongOrNull() == null
        ) {
            return RefreshOutcome("签退：当前账号未登录或登录信息不完整", false)
        }
        val fid = account.schoolId.ifBlank { "0" }
        ScreenUnlocker.begin(context)
        var totalFound = 0
        var processed = 0
        var okCount = 0
        var failCount = 0
        var manualCount = 0
        var successDetected = false
        var transientFailure = false
        try {
            RequestPacer.betweenRequestDelay(phone, 250L, 250L)
            var courseIndex = 0
            for (state in dueStates) {
                if (pendingGlobalSignal != null) break
                if (courseIndex > 0) RequestPacer.betweenRequestDelay(phone, 500L, 1_000L)
                courseIndex++
                val task = state.task
                val policy = state.policy
                val list = try {
                    SharedRequestCache.loadCourseActivities(phone, task.courseId, task.classId, force = false) {
                        client.activityList(fid, task.courseId, task.classId)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SignException) {
                    noteGlobalSignal(e.result, e.message)
                    if (pendingGlobalSignal != null) break
                    transientFailure = true
                    rescheduleSignOutTransient(task.key, System.currentTimeMillis())
                    continue
                } catch (e: Exception) {
                    transientFailure = true
                    rescheduleSignOutTransient(task.key, System.currentTimeMillis())
                    continue
                }
                val candidates = list.filter { item ->
                    item.status == 1 && (item.isSignOut || (task.signOutId != null && item.id == task.signOutId))
                }.map { it.copy(courseId = task.courseId, classId = task.classId) }
                if (candidates.isNotEmpty()) {
                    totalFound += candidates.size
                    // R7 应急模式：发现进行中的签退活动
                    RequestPacer.enterEmergency(phone)
                }
                var closeOnSuccessHit = false
                var taskHandled = false
                var activityIndex = 0
                for (item in candidates) {
                    if (pendingGlobalSignal != null) break
                    if (activityIndex > 0) RequestPacer.betweenRequestDelay(phone, 500L, 1_000L)
                    activityIndex++
                    // 同一签退活动已处理/需手动/失败次数已满时跳过
                    if (item.id in handledSignOutIds || item.id in manualSignOutIds ||
                        (signOutActivityAttempts[item.id] ?: 0) >= MAX_ACTIVITY_ATTEMPTS
                    ) {
                        taskHandled = true
                        continue
                    }
                    when (processSignOutActivity(item, task, policy, config, state.slot, account)) {
                        ActivityOutcome.SUCCESS -> {
                            processed++; okCount++; successDetected = true; taskHandled = true
                            // 开启“签退完成后自动关闭”：成功完成当前签退后立即停止本时间段后续签退处理
                            if (policy.closeOnSuccess) closeOnSuccessHit = true
                        }
                        ActivityOutcome.FAILED -> {
                            processed++; failCount++
                            if ((signOutActivityAttempts[item.id] ?: 0) >= MAX_ACTIVITY_ATTEMPTS) taskHandled = true
                        }
                        ActivityOutcome.MANUAL -> { manualCount++; taskHandled = true }
                        ActivityOutcome.SKIPPED -> {
                            if (item.id in handledSignOutIds || item.id in manualSignOutIds ||
                                (signOutActivityAttempts[item.id] ?: 0) >= MAX_ACTIVITY_ATTEMPTS
                            ) taskHandled = true
                        }
                    }
                    if (closeOnSuccessHit) break
                }
                val nowDone = System.currentTimeMillis()
                // 应急模式判断：仍在进行中且未处理完成、还有重试次数的签退活动 → 随机 3~5 秒重试
                val hasRetryableActive = candidates.any { item ->
                    item.id !in handledSignOutIds && item.id !in manualSignOutIds &&
                        (signOutActivityAttempts[item.id] ?: 0) < MAX_ACTIVITY_ATTEMPTS
                }
                if (taskHandled || task.expiresAtMs <= nowDone) {
                    removePendingSignOut(task.key)
                } else {
                    signOutLastDoneAt[task.key] = nowDone
                    signOutExtraMs[task.key] = signOutExtraDelayMs()
                    if (hasRetryableActive) {
                        signOutEmergencyKeys.add(task.key)
                        signOutEmergencyDelayMs[task.key] = randomAutoEmergencyRetryMs()
                    } else {
                        signOutEmergencyKeys.remove(task.key)
                        signOutEmergencyDelayMs.remove(task.key)
                    }
                }
                if (closeOnSuccessHit) break
            }
        } finally {
            ScreenUnlocker.end()
        }
        val parts = mutableListOf<String>()
        if (totalFound > 0) parts.add("发现签退 $totalFound 个")
        if (processed > 0) parts.add("处理 $processed 个")
        if (okCount > 0) parts.add("成功 $okCount 个")
        if (failCount > 0) parts.add("失败 $failCount 个")
        if (manualCount > 0) parts.add("需手动 $manualCount 个")
        val summary = if (parts.isEmpty()) {
            "未发现进行中的课程签退"
        } else {
            parts.joinToString("，")
        }
        return RefreshOutcome(summary, successDetected, transientFailure = transientFailure)
    }

    private suspend fun processSignOutActivity(
        brief: ActivityBrief,
        task: PendingSignOut,
        policy: SignOutPolicy,
        config: AutoSignConfig,
        slot: AutoSignSlot?,
        account: AccountState
    ): ActivityOutcome {
        val id = brief.id
        if (id in handledSignOutIds) return ActivityOutcome.SKIPPED
        if (id in manualSignOutIds) return ActivityOutcome.MANUAL

        val now = System.currentTimeMillis()
        val lastAttempt = lastSignOutAttemptAt[id]
        if (lastAttempt != null && now - lastAttempt < RETRY_COOLDOWN_MS) return ActivityOutcome.SKIPPED
        // 签退策略中同一签退活动失败后至多按间隔重试一次，之后不再重试
        if ((signOutActivityAttempts[id] ?: 0) >= MAX_ACTIVITY_ATTEMPTS) return ActivityOutcome.SKIPPED

        val detail = try {
            client.activityDetail(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignException) {
            if (noteGlobalSignal(e.result, e.message)) return ActivityOutcome.SKIPPED
            logOnceSignOut(brief, task, null, "拉取签退详情失败：${signOutResultText(e.result)}")
            return recordSignOutFailure(id)
        } catch (e: Exception) {
            logOnceSignOut(brief, task, null, "拉取签退详情异常：${CxHttpClient.describeError(e)}")
            return recordSignOutFailure(id)
        }

        // 二维码、手势、签退码需要用户手动输入，签退策略不自动处理
        if (detail.otherId == 2 || detail.otherId == 3 || detail.otherId == 5) {
            manualSignOutIds.add(id)
            val typeName = when (detail.otherId) {
                2 -> "二维码签退"
                3 -> "手势签退"
                else -> "签退码签到"
            }
            logOnceSignOut(brief, task, detail, "需手动处理：${typeName}需手动完成，签退策略不自动处理")
            return ActivityOutcome.MANUAL
        }

        var location: SignLocation? = null
        var photoObjectId: String? = null
        var photoLocalPath: String? = null
        var resolvedPhoto: AutoSignPhotoResolution? = null
        if (detail.ifPhoto == 1) {
            if (!policy.autoPhoto) {
                manualSignOutIds.add(id)
                logOnceSignOut(brief, task, detail, "需手动处理：未开启签退拍照自动提交")
                return ActivityOutcome.MANUAL
            }
            // 新版：解析本地图库原图/历史本地副本用于提交前现场生成新凭证；旧 objectId 仅作兜底
            resolvedPhoto = resolveAutoPhoto(config, slot, AutoSignPhotoKind.SIGN_OUT, account)
            photoObjectId = (resolvedPhoto?.objectId ?: config.signOutPhotoFor(slot)).trim()
            val configuredLocal = resolvedPhoto?.localPath?.takeIf { it.isNotBlank() }
                ?: config.signOutPhotoPathFor(slot)
            val localFile = configuredLocal.takeIf { it.isNotBlank() }?.let { File(it) }
                ?.takeIf { it.exists() && it.length() > 0L }
            photoLocalPath = localFile?.absolutePath
            if (photoObjectId.isBlank() && photoLocalPath.isNullOrBlank()) {
                manualSignOutIds.add(id)
                logOnceSignOut(brief, task, detail, "需手动处理：未配置签退拍照照片且本地图库照片不可用")
                return ActivityOutcome.MANUAL
            }
            if (detail.photoRequiresLocation) {
                if (!policy.autoLocation) {
                    manualSignOutIds.add(id)
                    logOnceSignOut(brief, task, detail, "需手动处理：该签退拍照同时要求位置，未开启签退位置自动提交")
                    return ActivityOutcome.MANUAL
                }
                val (lat, lng, text) = config.signOutLocationFor(slot)
                val loc = runCatching { SignLocation.fromInput(lat, lng, text) }.getOrNull()
                if (loc == null) {
                    manualSignOutIds.add(id)
                    logOnceSignOut(brief, task, detail, "需手动处理：未设置有效的签退位置签到地点")
                    return ActivityOutcome.MANUAL
                }
                location = loc
            }
        }
        if (detail.ifPhoto != 1) when (detail.otherId) {
            0 -> if (!policy.autoNormal) {
                manualSignOutIds.add(id)
                logOnceSignOut(brief, task, detail, "需手动处理：未开启签退普通签到自动提交")
                return ActivityOutcome.MANUAL
            }
            4 -> {
                if (!policy.autoLocation) {
                    manualSignOutIds.add(id)
                    logOnceSignOut(brief, task, detail, "需手动处理：未开启签退位置签到自动提交")
                    return ActivityOutcome.MANUAL
                }
                val (lat, lng, text) = config.signOutLocationFor(slot)
                val loc = runCatching { SignLocation.fromInput(lat, lng, text) }.getOrNull()
                if (loc == null) {
                    manualSignOutIds.add(id)
                    logOnceSignOut(brief, task, detail, "需手动处理：未设置有效的签退位置签到地点")
                    return ActivityOutcome.MANUAL
                }
                location = loc
            }
            else -> {
                manualSignOutIds.add(id)
                logOnceSignOut(brief, task, detail, "需手动处理：未知签退类型(${detail.otherId})")
                return ActivityOutcome.MANUAL
            }
        }

        val uid = account.uid.toLongOrNull() ?: return recordSignOutFailure(id)
        lastSignOutAttemptAt[id] = System.currentTimeMillis()
        val ctx = CxClient.SignContext(
            activity = detail,
            uid = uid,
            fid = account.schoolId,
            realname = account.realname,
            location = location,
            objectId = photoObjectId,
            photoLocalPath = photoLocalPath,
            courseId = task.courseId,
            classId = task.classId
        )
        val pair = submitCourseSignWithPhotoFallback(ctx, resolvedPhoto, slot?.id, account.uid)
        val result = pair.first
        val errMsg = pair.second
        val display = when {
            result == SignResult.SUCCESS || result == SignResult.ALREADY -> signOutResultText(result)
            !errMsg.isNullOrBlank() -> "${signOutResultText(result)}（${errMsg.take(60)}）"
            else -> signOutResultText(result)
        }
        logOnceSignOut(brief, task, detail, display)
        if (noteGlobalSignal(result, errMsg)) return ActivityOutcome.SKIPPED

        return when (result) {
            SignResult.SUCCESS, SignResult.ALREADY -> {
                handledSignOutIds.add(id)
                ActivityOutcome.SUCCESS
            }
            SignResult.EXPIRED, SignResult.NO_ENTRY -> {
                handledSignOutIds.add(id)
                ActivityOutcome.SKIPPED
            }
            else -> recordSignOutFailure(id)
        }
    }

    private suspend fun logOnceSignOut(
        brief: ActivityBrief,
        task: PendingSignOut,
        detail: ActivityDetail?,
        result: String
    ) {
        if (lastSignOutLoggedResult[brief.id] == result) return
        val rawName = brief.name?.takeIf { it.isNotBlank() }
            ?: brief.nameOne?.takeIf { it.isNotBlank() }
            ?: brief.id.toString()
        val name = if (rawName.contains("签退")) rawName else "$rawName（签退）"
        runCatching {
            CxApp.instance.db.signLogDao().insertAndTrim(
                SignLog(
                    courseName = task.courseName,
                    activityId = brief.id.toString(),
                    activityName = name,
                    signType = detail?.signTypeCode ?: 0,
                    result = result,
                    phone = phone
                )
            )
        }
        lastSignOutLoggedResult[brief.id] = result
    }

    private suspend fun ensureAutoGroups(
        config: AutoSignConfig,
        account: AccountState,
        slot: AutoSignSlot?
    ): List<GroupBrief> {
        groupListFetchFailed = false
        // 只刷新用户在目标群聊里选中的群聊；未选择时不拉取群列表、不遍历全部群
        val chatIds = config.groupChatIdsFor(slot)
        if (chatIds.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        // 优先复用与前台共享的群列表缓存（TTL 10 分钟），页面刚拉取过时 Worker 不重复请求
        val shared = SharedRequestCache.cachedGroups(phone)
        if (shared != null && shared.isNotEmpty()) {
            cachedGroups = shared
            cachedGroupsAt = now
            return shared.filter { it.chatId in chatIds }
        }
        // 本地保留的旧缓存仍在 TTL 内（例如共享缓存刚被其他调用清理）时直接复用
        if (cachedGroups.isNotEmpty() && now - cachedGroupsAt <= 10 * 60 * 1000L) {
            return cachedGroups.filter { it.chatId in chatIds }
        }
        val groups: List<GroupBrief>? = try {
            SharedRequestCache.loadGroups(phone, force = false) { client.listGroups(account.uid) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignException) {
            val global = noteGlobalSignal(e.result, e.message)
            if (!global) groupListFetchFailed = true
            null
        } catch (e: Exception) {
            groupListFetchFailed = true
            null
        }
        if (groups != null) {
            if (groups.isNotEmpty()) {
                cachedGroups = groups
                cachedGroupsAt = now
            } else if (cachedGroups.isEmpty()) {
                cachedGroups = emptyList()
                cachedGroupsAt = now
            }
            // 空列表不覆盖仍有旧群缓存的本地副本，避免接口偶发返回空导致整轮直接跳过
            val chosen = if (groups.isEmpty() && cachedGroups.isNotEmpty()) cachedGroups else groups
            return chosen.filter { it.chatId in chatIds }
        }
        // 拉取失败时保留旧缓存继续扫描（若有），并在 groups 为空时由上层触发快速重试
        return cachedGroups.filter { it.chatId in chatIds }
    }

    /** 群聊自动签到：按本时间段群聊设置与独立刷新节奏拉取群列表中的签到卡片并处理。 */
    private suspend fun performGroupRefresh(
        config: AutoSignConfig,
        account: AccountState,
        slot: AutoSignSlot?,
        groupSettings: GroupSignSettings
    ): RefreshOutcome {
        if (!CxHttpClient.isNetworkAvailable()) {
            return RefreshOutcome("群聊：设备当前无可用网络，联网后将自动重试", false, transientFailure = true)
        }
        val selectedChatIds = config.groupChatIdsFor(slot)
        val groups = ensureAutoGroups(config, account, slot)
        if (pendingGlobalSignal != null) {
            val display = pendingGlobalSignal?.display ?: "已暂停"
            return RefreshOutcome("群聊刷新已暂停：$display", false)
        }
        if (groups.isEmpty()) {
            return if (groupListFetchFailed) {
                RefreshOutcome("群聊：拉取群列表失败，将在下一轮重试", false, transientFailure = true)
            } else if (selectedChatIds.isEmpty()) {
                RefreshOutcome("群聊：当前时间段未选择目标群聊", false)
            } else {
                RefreshOutcome("群聊：当前时间段未获取到可自动处理的群聊", false)
            }
        }

        ScreenUnlocker.begin(context)
        var found = 0
        var processed = 0
        var okCount = 0
        var failCount = 0
        var manualCount = 0
        var groupFetchFailures = 0
        var successDetected = false
        var sawAnyGroupList = false
        val seenGroupActivityIds = mutableSetOf<String>()
        try {
            RequestPacer.betweenRequestDelay(phone, 250L, 250L)
            for (g in groups) {
                if (pendingGlobalSignal != null) break
                val activities = try {
                    SharedRequestCache.loadGroupActivities(phone, g.chatId, force = false) {
                        client.listGroupActivities(g.chatId)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SignException) {
                    if (noteGlobalSignal(e.result, e.message)) break
                    groupFetchFailures++
                    continue
                } catch (e: Exception) {
                    groupFetchFailures++
                    continue
                }
                sawAnyGroupList = true
                seenGroupActivityIds.addAll(activities.map { it.activeId })
                found += activities.size
                if (activities.isNotEmpty()) RequestPacer.enterEmergency(phone)
                for (act in activities) {
                    if (pendingGlobalSignal != null) break
                    val aid = act.activeId
                    when (processGroupActivity(act, g, config, account, slot, groupSettings)) {
                        ActivityOutcome.SUCCESS -> {
                            processed++; okCount++; successDetected = true
                            emergencyGroupIds.remove(aid)
                        }
                        ActivityOutcome.FAILED -> {
                            processed++; failCount++
                            val retryable = if (act.isCourseSign) {
                                val cid = aid.toLongOrNull()
                                cid != null && cid !in handledIds && cid !in manualIds &&
                                    (activityAttempts[cid] ?: 0) < MAX_ACTIVITY_ATTEMPTS
                            } else {
                                (groupActivityAttempts[aid] ?: 0) < MAX_ACTIVITY_ATTEMPTS
                            }
                            if (retryable) emergencyGroupIds.add(aid) else emergencyGroupIds.remove(aid)
                        }
                        ActivityOutcome.MANUAL -> {
                            manualCount++
                            emergencyGroupIds.remove(aid)
                        }
                        ActivityOutcome.SKIPPED -> {
                            val stillRetryable = if (act.isCourseSign) {
                                val cid = aid.toLongOrNull()
                                cid != null && cid !in handledIds && cid !in manualIds &&
                                    (activityAttempts[cid] ?: 0) < MAX_ACTIVITY_ATTEMPTS
                            } else {
                                aid !in handledGroupIds && aid !in manualGroupIds &&
                                    (groupActivityAttempts[aid] ?: 0) < MAX_ACTIVITY_ATTEMPTS
                            }
                            if (!stillRetryable) emergencyGroupIds.remove(aid)
                        }
                    }
                }
                if (pendingGlobalSignal != null) break
                // R7：群与群之间保持 400~900ms 基线间隔（应急模式 120~350ms）
                RequestPacer.betweenRequestDelay(phone, 400L, 900L)
            }
        } finally {
            ScreenUnlocker.end()
        }
        // 成功拉到过群活动列表时，清理已经不在进行中的应急重试标记；全部拉取失败时保留
        if (sawAnyGroupList) emergencyGroupIds.retainAll(seenGroupActivityIds)
        val parts = mutableListOf<String>()
        if (processed > 0) parts.add("处理 $processed 个")
        if (okCount > 0) parts.add("成功 $okCount 个")
        if (failCount > 0) parts.add("失败 $failCount 个")
        if (manualCount > 0) parts.add("需手动 $manualCount 个")
        val summary = if (parts.isEmpty()) {
            "群聊：扫描 ${groups.size} 个群，未发现可自动处理的签到"
        } else {
            "群聊：发现 $found 个签到，" + parts.joinToString("、")
        }
        val emergency = pendingGlobalSignal == null && emergencyGroupIds.isNotEmpty()
        return RefreshOutcome(
            summary,
            successDetected,
            transientFailure = pendingGlobalSignal == null && groups.isNotEmpty() && groupFetchFailures >= groups.size,
            emergency = emergency
        )
    }

    private suspend fun processGroupActivity(
        act: GroupActivityBrief,
        group: GroupBrief,
        config: AutoSignConfig,
        account: AccountState,
        slot: AutoSignSlot?,
        groupSettings: GroupSignSettings
    ): ActivityOutcome {
        val aid = act.activeId
        if (aid in handledGroupIds) return ActivityOutcome.SKIPPED
        if (aid in manualGroupIds) return ActivityOutcome.MANUAL
        val now = System.currentTimeMillis()
        val lastAttempt = lastGroupAttemptAt[aid]
        if (lastAttempt != null && now - lastAttempt < RETRY_COOLDOWN_MS) return ActivityOutcome.SKIPPED

        // 课程群里的签到卡片：按本时间段生效的课程签到设置处理（与课程列表轮询共用去重状态）
        if (act.isCourseSign) {
            if (slot != null && !slot.courseActive) return ActivityOutcome.SKIPPED
            if (!groupSettings.autoCourseCard) return ActivityOutcome.SKIPPED
            // 课程群里的独立签退卡片（type/activeType=74）：登记给课程签退策略，按签退时间段与签退行为处理
            if (act.isSignOut) {
                val courseId = act.courseId
                val classId = act.classId
                if (!courseId.isNullOrBlank() && !classId.isNullOrBlank()) {
                    registerPendingSignOut(
                        courseId = courseId,
                        classId = classId,
                        courseName = group.name,
                        signOutId = aid.toLongOrNull(),
                        slotId = slot?.id
                    )
                    return ActivityOutcome.SKIPPED
                }
                manualGroupIds.add(aid)
                logGroupOnce(act, group, "需手动处理：课程群签退卡片缺少课程信息")
                return ActivityOutcome.MANUAL
            }
            val id = aid.toLongOrNull() ?: return ActivityOutcome.FAILED
            val brief = ActivityBrief(
                id = id, type = 2, activeType = 2, status = 1, name = act.name,
                course = Course(name = group.name, courseId = act.courseId, classId = act.classId),
                courseId = act.courseId, classId = act.classId
            )
            return processActivity(brief, config, account, slot, config.courseSettingsFor(slot))
        }
        // 普通群聊的签退活动第一版仅提示手动处理，不自动提交（避免与课程签退策略混淆）
        if (act.isSignOut) {
            manualGroupIds.add(aid)
            logGroupOnce(act, group, "需手动处理：群聊签退活动需手动完成，暂不自动处理")
            return ActivityOutcome.MANUAL
        }
        // 同一群活动在本时间段内失败后最多按间隔重试一次，之后再失败则不再重试
        if ((groupActivityAttempts[aid] ?: 0) >= MAX_ACTIVITY_ATTEMPTS) return ActivityOutcome.SKIPPED

        val preResult = runCatching { client.groupPreStuSign(aid, group.chatId, account.uid) }
        val preErr = preResult.exceptionOrNull()
        if (preErr is SignException && noteGlobalSignal(preErr.result, preErr.message)) return ActivityOutcome.SKIPPED
        val pre = preResult.getOrNull() ?: return recordGroupActivityFailure(aid)
        // 普通签到按 ifPhoto 细分：ifPhoto=1 记为拍照签到（6），否则按服务端 otherId 记录
        val groupSignType = if (pre.isPhoto) SIGN_TYPE_PHOTO else pre.type.takeIf { it >= 0 } ?: 0
        if (pre.statusContent != null) {
            handledGroupIds.add(aid)
            logGroupOnce(act, group, "状态: ${pre.statusContent}", groupSignType)
            return ActivityOutcome.SKIPPED
        }
        if (!pre.canSubmit) {
            logGroupOnce(act, group, "提交入口不可用", groupSignType)
            return ActivityOutcome.MANUAL
        }

        val result: SignResult = try {
            when {
                pre.isPhoto -> {
                if (!groupSettings.autoPhoto) {
                    manualGroupIds.add(aid)
                    logGroupOnce(act, group, "需手动处理：未开启拍照群签自动提交", groupSignType)
                    return ActivityOutcome.MANUAL
                }
                // 新版：解析本地图库原图/历史本地副本，在群聊预检之后、提交之前现场生成新凭证上传；
                // 旧 objectId 仅作上传受限/本地文件缺失时的历史兜底
                val resolvedPhoto = resolveAutoPhoto(config, slot, AutoSignPhotoKind.GROUP, account)
                val fallbackObjectId = (resolvedPhoto?.objectId ?: config.groupPhotoFor(slot)).trim()
                val photoPath = resolvedPhoto?.localPath?.takeIf { it.isNotBlank() }
                    ?: config.groupPhotoPathFor(slot)
                val localFile = photoPath.takeIf { it.isNotBlank() }?.let { File(it) }
                    ?.takeIf { it.exists() && it.length() > 0L }
                if (fallbackObjectId.isBlank() && localFile == null) {
                    manualGroupIds.add(aid)
                    logGroupOnce(act, group, "需手动处理：未配置拍照群签照片且本地图库照片不可用", groupSignType)
                    return ActivityOutcome.MANUAL
                }
                // 群聊“拍照+位置”：同时要求位置时额外携带地点与 fid
                var photoLoc: SignLocation? = null
                if (pre.isLocation) {
                    if (!groupSettings.autoLocation) {
                        manualGroupIds.add(aid)
                        logGroupOnce(act, group, "需手动处理：该拍照群签同时要求位置，未开启位置群签自动提交", groupSignType)
                        return ActivityOutcome.MANUAL
                    }
                    val (lat, lng, text) = config.groupLocationFor(slot)
                    photoLoc = runCatching { SignLocation.fromInput(lat, lng, text) }.getOrNull()
                    if (photoLoc == null) {
                        manualGroupIds.add(aid)
                        logGroupOnce(act, group, "需手动处理：该拍照群签同时要求位置，未设置有效的群位置签到地点", groupSignType)
                        return ActivityOutcome.MANUAL
                    }
                }
                val ext = photoTypeFromPath(photoPath)
                suspend fun submitGroupPhoto(oid: String, reportRisk: Boolean): SignResult {
                    val photoResult = """{"files":[{"name":"auto.$ext","objectid":"$oid","type":"$ext"}]}"""
                    return client.groupSubmit(
                        aid, group.chatId, account.uid, realname = account.realname,
                        location = photoLoc,
                        objectId = oid,
                        photoResult = photoResult,
                        fid = if (photoLoc != null) account.schoolId.ifBlank { "0" } else "0",
                        reportRiskOnFailure = reportRisk
                    )
                }
                suspend fun freshUpload(tag: String): String? {
                    val source = localFile ?: return null
                    return try {
                        client.uploadFreshSignPhoto(
                            uid = account.uid.toLongOrNull() ?: 0L,
                            sourceFile = source,
                            preferredName = "auto_group_${aid}_${tag}.$ext"
                        )
                    } catch (e: RiskGuardPausedException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                lastGroupAttemptAt[aid] = System.currentTimeMillis()
                var riskReported = true
                var submittedResult: SignResult
                val firstFresh = freshUpload("1_${System.currentTimeMillis()}")
                if (firstFresh != null) {
                    // 首次环境异常/照片凭证失败先抑制风控上报，争取现场换一份新照片再试一次
                    riskReported = false
                    submittedResult = submitGroupPhoto(firstFresh, reportRisk = false)
                } else {
                    if (fallbackObjectId.isBlank()) {
                        throw SignException(SignResult.NEED_PHOTO, "上传签到照片失败，请检查网络或账号云盘状态")
                    }
                    submittedResult = submitGroupPhoto(fallbackObjectId, reportRisk = true)
                }
                if (!riskReported && AutoSignPhotoResolver.isPhotoCredentialFailure(submittedResult)) {
                    val retryFresh = freshUpload("2_${System.currentTimeMillis()}")
                    if (retryFresh != null) {
                        submittedResult = submitGroupPhoto(retryFresh, reportRisk = true)
                        riskReported = true
                    }
                }
                if (!riskReported && RiskSignalClassifier.isGuardSignal(submittedResult)) {
                    DeviceRiskGuard.report(phone, submittedResult, "群聊拍照签到重试后仍异常")
                }
                submittedResult
            }
            pre.isLocation -> {
                if (!groupSettings.autoLocation) {
                    manualGroupIds.add(aid)
                    logGroupOnce(act, group, "需手动处理：未开启位置群签自动提交", groupSignType)
                    return ActivityOutcome.MANUAL
                }
                val (lat, lng, text) = config.groupLocationFor(slot)
                val loc = runCatching { SignLocation.fromInput(lat, lng, text) }.getOrNull()
                if (loc == null) {
                    manualGroupIds.add(aid)
                    logGroupOnce(act, group, "需手动处理：未设置有效的群位置签到地点", groupSignType)
                    return ActivityOutcome.MANUAL
                }
                lastGroupAttemptAt[aid] = System.currentTimeMillis()
                client.groupSubmit(
                    aid, group.chatId, account.uid, realname = account.realname,
                    location = loc, fid = account.schoolId.ifBlank { "0" }
                )
            }
            pre.type == 3 || pre.type == 5 -> {
                // 群签详情已下发签到码/手势轨迹时可直接自动提交；未下发则转手动
                val code = pre.signCode.trim()
                if (code.isBlank()) {
                    manualGroupIds.add(aid)
                    logGroupOnce(act, group, "需手动处理：${if (pre.type == 3) "手势" else "签到码"}签到需手动完成", groupSignType)
                    return ActivityOutcome.MANUAL
                }
                lastGroupAttemptAt[aid] = System.currentTimeMillis()
                client.groupSubmit(
                    aid, group.chatId, account.uid, realname = account.realname,
                    fid = account.schoolId.ifBlank { "0" }, signCode = code
                )
            }
            else -> {
                    if (!groupSettings.autoNormal) return ActivityOutcome.SKIPPED
                    lastGroupAttemptAt[aid] = System.currentTimeMillis()
                    client.groupSubmit(aid, group.chatId, account.uid, realname = account.realname)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignException) {
            if (noteGlobalSignal(e.result, e.message)) return ActivityOutcome.SKIPPED
            logGroupOnce(act, group, "提交失败：${e.result.display}", groupSignType)
            return recordGroupActivityFailure(aid)
        } catch (e: Exception) {
            logGroupOnce(act, group, "提交异常：${CxHttpClient.describeError(e)}", groupSignType)
            return recordGroupActivityFailure(aid)
        }
        logGroupOnce(act, group, result.display, groupSignType)
        if (noteGlobalSignal(result, null)) return ActivityOutcome.SKIPPED
        return when (result) {
            SignResult.SUCCESS, SignResult.ALREADY -> {
                handledGroupIds.add(aid)
                ActivityOutcome.SUCCESS
            }
            SignResult.EXPIRED, SignResult.NO_ENTRY -> {
                handledGroupIds.add(aid)
                ActivityOutcome.SKIPPED
            }
            else -> recordGroupActivityFailure(aid)
        }
    }

    /**
 * 课程签到/签退的统一提交流程（学习通 7.1.0 新版）：
 * 把本地照片路径随 [CxClient.SignContext] 交给 CxClient，由其在 preSign 之后现场生成扰动副本上传新凭证并提交；
 * 首次遇到环境异常/照片凭证失败时 CxClient 内部会抑制风控上报、再上传一份新照片重试一次，重试仍失败才进入风控保护。
 * 这里只负责捕获异常并返回结果与文案，保持调用方对其它错误类型的处理不变。
 */
private suspend fun submitCourseSignWithPhotoFallback(
        ctx: CxClient.SignContext,
        photo: AutoSignPhotoResolution?,
        slotId: String?,
        uid: String
    ): Pair<SignResult, String?> {
        val submitObjectId = photo?.objectId?.takeIf { it.isNotBlank() } ?: ctx.objectId
        return runCatching { client.handleCourseSign(ctx.copy(objectId = submitObjectId)) }.fold(
            onSuccess = { it to null },
            onFailure = { e ->
                (if (e is SignException) e.result else SignResult.UNKNOWN) to e.message
            }
        )
    }

    private fun photoTypeFromPath(path: String, fallback: String = "jpg"): String {
        val ext = path.substringAfterLast('.', "").lowercase()
        return if (ext == "png") "png" else fallback
    }

    private suspend fun logGroupOnce(act: GroupActivityBrief, group: GroupBrief, result: String, signType: Int = 0) {
        if (lastGroupLoggedResult[act.activeId] == result) return
        runCatching {
            CxApp.instance.db.signLogDao().insertAndTrim(
                SignLog(
                    courseName = group.name,
                    activityId = act.activeId,
                    activityName = act.name,
                    signType = signType,
                    groupChatId = group.chatId,
                    result = result,
                    phone = phone
                )
            )
        }
        lastGroupLoggedResult[act.activeId] = result
    }

    private suspend fun processActivity(
        brief: ActivityBrief,
        config: AutoSignConfig,
        account: AccountState,
        slot: AutoSignSlot?,
        courseSettings: CourseSignSettings
    ): ActivityOutcome {
        val id = brief.id
        if (id in handledIds) return ActivityOutcome.SKIPPED
        if (id in manualIds) return ActivityOutcome.MANUAL

        val now = System.currentTimeMillis()
        val lastAttempt = lastAttemptAt[id]
        if (lastAttempt != null && now - lastAttempt < RETRY_COOLDOWN_MS) return ActivityOutcome.SKIPPED
        // 同一活动在本时间段内失败后最多按间隔重试一次，之后不再重试
        if ((activityAttempts[id] ?: 0) >= MAX_ACTIVITY_ATTEMPTS) return ActivityOutcome.SKIPPED

        val detail = try {
            client.activityDetail(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignException) {
            if (noteGlobalSignal(e.result, e.message)) return ActivityOutcome.SKIPPED
            logOnce(brief, null, "拉取签到详情失败：${e.result.display}")
            return recordActivityFailure(id)
        } catch (e: Exception) {
            logOnce(brief, null, "拉取签到详情异常：${CxHttpClient.describeError(e)}")
            return recordActivityFailure(id)
        }

        // 若活动本身是独立签退（type/activeType=74 或详情 activeType=74），交由签退策略处理
        if (brief.isSignOut || detail.isSignOut) {
            val courseId = brief.courseId ?: brief.course?.courseId
            val classId = brief.classId ?: brief.course?.classId
            if (courseId != null && classId != null) {
                registerPendingSignOut(
                    courseId = courseId,
                    classId = classId,
                    courseName = brief.course?.name.orEmpty(),
                    signOutId = brief.id,
                    slotId = slot?.id
                )
            }
            return ActivityOutcome.SKIPPED
        }
        // 主签到配置了“下课签退”（已有签退活动 id 或待发布时间戳）：登记给签退策略按用户设置执行
        if (detail.hasScheduledSignOut) {
            registerPendingSignOutFromDetail(brief, detail, slot)
        }

        // 二维码(2)、手势(3)、签到码(5) 需要用户手动输入，自动签到不再处理这三种类型
        if (detail.otherId == 2 || detail.otherId == 3 || detail.otherId == 5) {
            manualIds.add(id)
            val typeName = when (detail.otherId) {
                2 -> "二维码签到"
                3 -> "手势签到"
                else -> "签到码签到"
            }
            logOnce(brief, detail, "需手动处理：${typeName}需手动完成，不自动处理")
            return ActivityOutcome.MANUAL
        }

        var location: SignLocation? = null
        var photoObjectId: String? = null
        var photoLocalPath: String? = null
        var resolvedPhoto: AutoSignPhotoResolution? = null
        if (detail.ifPhoto == 1) {
            if (!courseSettings.autoPhoto) {
                manualIds.add(id)
                logOnce(brief, detail, "需手动处理：未开启拍照签到自动提交")
                return ActivityOutcome.MANUAL
            }
            // 新版：解析本地图库原图/历史本地副本用于提交前现场生成新凭证；旧 objectId 仅作兜底
            resolvedPhoto = resolveAutoPhoto(config, slot, AutoSignPhotoKind.COURSE, account)
            photoObjectId = (resolvedPhoto?.objectId ?: config.coursePhotoFor(slot)).trim()
            val configuredLocal = resolvedPhoto?.localPath?.takeIf { it.isNotBlank() }
                ?: config.coursePhotoPathFor(slot)
            val localFile = configuredLocal.takeIf { it.isNotBlank() }?.let { File(it) }
                ?.takeIf { it.exists() && it.length() > 0L }
            photoLocalPath = localFile?.absolutePath
            if (photoObjectId.isBlank() && photoLocalPath.isNullOrBlank()) {
                manualIds.add(id)
                logOnce(brief, detail, "需手动处理：未配置拍照签到照片且本地图库照片不可用")
                return ActivityOutcome.MANUAL
            }
            if (detail.photoRequiresLocation) {
                if (!courseSettings.autoLocation) {
                    manualIds.add(id)
                    logOnce(brief, detail, "需手动处理：该拍照签到同时要求位置，未开启位置签到自动提交")
                    return ActivityOutcome.MANUAL
                }
                val (lat, lng, text) = config.courseLocationFor(slot)
                val loc = runCatching { SignLocation.fromInput(lat, lng, text) }.getOrNull()
                if (loc == null) {
                    manualIds.add(id)
                    logOnce(brief, detail, "需手动处理：该拍照签到同时要求位置，未设置有效的自动签到地点")
                    return ActivityOutcome.MANUAL
                }
                location = loc
            }
        }
        // 拍照签到由 handleCourseSign 优先分发，无需再按 otherId 准备位置
        if (detail.ifPhoto != 1) when (detail.otherId) {
            0 -> if (!courseSettings.autoNormal) return ActivityOutcome.SKIPPED
            4 -> {
                if (!courseSettings.autoLocation) return ActivityOutcome.SKIPPED
                val (lat, lng, text) = config.courseLocationFor(slot)
                val loc = runCatching {
                    SignLocation.fromInput(lat, lng, text)
                }.getOrNull()
                if (loc == null) {
                    logOnce(brief, detail, "需手动处理：未设置有效的自动签到地点")
                    return ActivityOutcome.MANUAL
                }
                location = loc
            }
            else -> {
                manualIds.add(id)
                logOnce(brief, detail, "需手动处理：未知签到类型(${detail.otherId})")
                return ActivityOutcome.MANUAL
            }
        }

        val uid = account.uid.toLongOrNull() ?: return recordActivityFailure(id)
        lastAttemptAt[id] = System.currentTimeMillis()
        val ctx = CxClient.SignContext(
            activity = detail,
            uid = uid,
            fid = account.schoolId,
            realname = account.realname,
            location = location,
            objectId = photoObjectId,
            photoLocalPath = photoLocalPath,
            courseId = brief.courseId.orEmpty(),
            classId = brief.classId.orEmpty()
        )

        val pair = submitCourseSignWithPhotoFallback(ctx, resolvedPhoto, slot?.id, account.uid)
        val result = pair.first
        val errMsg = pair.second
        val display = when {
            result == SignResult.SUCCESS || result == SignResult.ALREADY -> result.display
            !errMsg.isNullOrBlank() -> "${result.display}（${errMsg.take(60)}）"
            else -> result.display
        }
        logOnce(brief, detail, display)
        if (noteGlobalSignal(result, errMsg)) return ActivityOutcome.SKIPPED

        return when (result) {
            SignResult.SUCCESS, SignResult.ALREADY -> {
                handledIds.add(id)
                ActivityOutcome.SUCCESS
            }
            SignResult.EXPIRED, SignResult.NO_ENTRY -> {
                handledIds.add(id)
                ActivityOutcome.SKIPPED
            }
            else -> recordActivityFailure(id)
        }
    }

    private suspend fun logOnce(brief: ActivityBrief, detail: ActivityDetail?, result: String) {
        if (lastLoggedResult[brief.id] == result) return
        val name = brief.name?.takeIf { it.isNotBlank() }
            ?: brief.nameOne?.takeIf { it.isNotBlank() }
            ?: brief.id.toString()
        runCatching {
            CxApp.instance.db.signLogDao().insertAndTrim(
                SignLog(
                    courseName = brief.course?.name ?: "",
                    activityId = brief.id.toString(),
                    activityName = name,
                    signType = detail?.signTypeCode ?: 0,
                    result = result,
                    phone = phone
                )
            )
        }
        lastLoggedResult[brief.id] = result
    }
}

