package com.cx.sign.network

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 进程级跨账号请求节流器（R7 · RequestPacer 2.0 · B 均衡档）。
 *
 * 所有 OkHttp 请求仍在同一把锁内串行通过单通道，避免同设备多账号并发请求被平台关联：
 * - 短间隔：对数正态分布（截断在 300~1200ms，中位数约 620ms），取代原来的均匀随机；
 * - 偶发长间隔：约 9% 概率替换为 2~4s（计入本轮额外耗时预算）；
 * - 阅读停顿：每 3~5 个请求后插入一次 2~6s 停顿（计入预算）；
 * - 首个请求：页面/前台/新一轮进入后的第一个请求延迟 0.2~0.8s；
 * - 换号空档：保持 1.4~3.2s 不变；
 * - 额外耗时预算：每一轮（每个账号的一次连续请求回合）最多额外增加 8s，预算耗尽后跳过停顿/长间隔，
 *   只保留基础短间隔；用户设置的轮询间隔完全不受影响（由 Worker/调度层控制）；
 * - 应急模式：发现进行中签到/签退后进入，仅保留 120~350ms 短间隔、取消长间隔/阅读停顿，
 *   签到完成或连续两次失败后退出，恢复拟人节奏。
 */
object RequestPacer {
    // ---------- B 均衡档参数 ----------
    private const val SHORT_MIN_MS = 300L
    private const val SHORT_MAX_MS = 1_200L

    // 对数正态分布：median = 620ms, sigma = 0.45，截断到 [300, 1200]
    private const val SHORT_LOG_MEDIAN = 620.0
    private const val SHORT_LOG_SIGMA = 0.45

    private const val LONG_MIN_MS = 2_000L
    private const val LONG_MAX_MS = 4_000L
    private const val LONG_PROBABILITY = 0.09

    private const val FIRST_MIN_MS = 200L
    private const val FIRST_MAX_MS = 800L

    private const val PAUSE_MIN_MS = 2_000L
    private const val PAUSE_MAX_MS = 6_000L
    private const val PAUSE_EVERY_MIN = 3
    private const val PAUSE_EVERY_MAX = 5

    // ---------- 应急模式 ----------
    private const val EMERGENCY_MIN_MS = 120L
    private const val EMERGENCY_MAX_MS = 350L

    // ---------- 二维码签到加速窗口：请求间隔 200~350ms，拟人等待 200~300ms，跳过停顿/长间隔/换号空档 ----------
    private const val FAST_SHORT_MIN_MS = 200L
    private const val FAST_SHORT_MAX_MS = 350L
    private const val FAST_HUMAN_MIN_MS = 200L
    private const val FAST_HUMAN_MAX_MS = 300L
    private const val FAST_WINDOW_MS = 20_000L

    // ---------- 其他手动签到加速窗口：整体速度约提升 20% ----------
    private const val MANUAL_FACTOR = 0.8
    private const val MANUAL_WINDOW_MS = 30_000L

    // ---------- 换号空档（保持不变） ----------
    private const val SWITCH_MIN_MS = 1_400L
    private const val SWITCH_MAX_MS = 3_200L

    // ---------- 预算 / 回合 ----------
    private const val EXTRA_BUDGET_MS = 8_000L
    private const val IDLE_RESET_MS = 120_000L
    private const val MIN_USEFUL_PAUSE_MS = 700L

    private val lock = Any()
    private var lastAtMs = 0L
    private var lastAccountKey = ""

    // 当前回合状态（每账号一次连续请求回合）
    private var roundKey = ""
    private var lastActivityAtMs = 0L
    private var extraSpentMs = 0L
    private var requestsSincePause = 0
    private var pauseEvery = PAUSE_EVERY_MIN
    private var firstRequest = true

    // 应急模式状态
    private var emergencyKey = ""
    private var emergencyFailures = 0

    // 二维码签到加速窗口（按账号生效、到期自动失效）
    private var fastKey = ""
    private var fastUntilMs = 0L

    // 其他手动签到加速窗口（按账号生效、支持嵌套调用计数）
    private var manualKey = ""
    private var manualUntilMs = 0L
    private var manualDepth = 0

    /** 阻塞到允许发出下一次请求为止（在 OkHttp 拦截器线程调用，调用方均位于 IO 线程）。 */
    fun awaitTurn(accountKey: String) {
        val key = accountKey.trim()
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            ensureRoundLocked(key, now)
            val isSwitch = key.isNotBlank() && lastAccountKey.isNotBlank() && key != lastAccountKey
            val inEmergency = key.isNotBlank() && emergencyKey == key
            val inFast = key.isNotBlank() && fastKey == key && now < fastUntilMs
            val inManual = key.isNotBlank() && manualKey == key && now < manualUntilMs
            var servedPause = false
            val gap = when {
                // 二维码签到优先：无论是否处于应急模式，都固定为 200~350ms 并跳过停顿/换号空档
                inFast -> {
                    firstRequest = false
                    Random.nextLong(FAST_SHORT_MIN_MS, FAST_SHORT_MAX_MS + 1)
                }
                inEmergency -> Random.nextLong(EMERGENCY_MIN_MS, EMERGENCY_MAX_MS + 1)
                isSwitch -> {
                    // 换号空档保持原 1.4~3.2s（手动签到窗口内整体缩短约 20%）
                    firstRequest = false
                    val base = Random.nextLong(SWITCH_MIN_MS, SWITCH_MAX_MS + 1)
                    if (inManual) scaleManual(base) else base
                }
                lastAtMs == 0L || firstRequest -> {
                    firstRequest = false
                    val base = Random.nextLong(FIRST_MIN_MS, FIRST_MAX_MS + 1)
                    val desired = if (inManual) scaleManual(base) else base
                    val granted = takeBudgetLocked(desired, 1L)
                    if (granted > 0L) granted else desired
                }
                requestsSincePause >= pauseEvery -> {
                    servedPause = true
                    val base = Random.nextLong(PAUSE_MIN_MS, PAUSE_MAX_MS + 1)
                    val desired = if (inManual) scaleManual(base) else base
                    val granted = takeBudgetLocked(desired, MIN_USEFUL_PAUSE_MS)
                    if (granted > 0L) granted else nextNormalGapLocked(inManual)
                }
                else -> nextNormalGapLocked(inManual)
            }
            val target = lastAtMs + gap
            val waitMs = target - now
            if (waitMs > 0L) {
                try {
                    Thread.sleep(waitMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            lastAtMs = SystemClock.elapsedRealtime()
            if (key.isNotBlank()) lastAccountKey = key
            if (servedPause) {
                requestsSincePause = 0
                pauseEvery = Random.nextInt(PAUSE_EVERY_MIN, PAUSE_EVERY_MAX + 1)
            } else {
                requestsSincePause++
            }
            lastActivityAtMs = lastAtMs
        }
    }

    /**
     * 替代 CxClient 内的固定 delay（250/500/1000ms 等）：
     * - 普通模式：在 [minMs, maxMs] 随机，并计入本轮 8s 额外预算（预算耗尽则不再额外等待）；
     * - 应急模式：只等待 120~350ms，不消耗预算；
     * - 二维码加速窗口：固定 200~300ms，不消耗预算；
     * - 其他手动签到窗口：整体缩短约 20%；
     * - 登录/SSO 传入 500~1200ms 区间即可。
     */
    suspend fun humanDelay(accountKey: String?, minMs: Long = 300L, maxMs: Long = 900L) {
        val key = accountKey?.trim().orEmpty()
        val waitMs = synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            ensureRoundLocked(key, now)
            val inFast = key.isNotBlank() && fastKey == key && now < fastUntilMs
            val inEmergency = key.isNotBlank() && emergencyKey == key
            val inManual = key.isNotBlank() && manualKey == key && now < manualUntilMs
            when {
                inFast -> Random.nextLong(FAST_HUMAN_MIN_MS, FAST_HUMAN_MAX_MS + 1)
                inEmergency -> Random.nextLong(EMERGENCY_MIN_MS, EMERGENCY_MAX_MS + 1)
                else -> {
                    val lo = minOf(minMs, maxMs)
                    val hi = maxOf(minMs, maxMs)
                    val base = Random.nextLong(lo, hi + 1)
                    val desired = if (inManual) scaleManual(base) else base
                    takeBudgetLocked(desired, 1L)
                }
            }
        }
        if (waitMs > 0L) delay(waitMs)
    }

    /**
     * 保留 Worker 原有的请求间基线间隔（不占新预算）：
     * 普通模式维持原区间随机；应急模式压缩到 120~350ms；二维码窗口 200~350ms；其他手动窗口缩短约 20%。
     */
    suspend fun betweenRequestDelay(accountKey: String?, minMs: Long, maxMs: Long) {
        val key = accountKey?.trim().orEmpty()
        val waitMs = synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            ensureRoundLocked(key, now)
            val inFast = key.isNotBlank() && fastKey == key && now < fastUntilMs
            val inEmergency = key.isNotBlank() && emergencyKey == key
            val inManual = key.isNotBlank() && manualKey == key && now < manualUntilMs
            when {
                inFast -> Random.nextLong(FAST_SHORT_MIN_MS, FAST_SHORT_MAX_MS + 1)
                inEmergency -> Random.nextLong(EMERGENCY_MIN_MS, EMERGENCY_MAX_MS + 1)
                else -> {
                    val lo = minOf(minMs, maxMs)
                    val hi = maxOf(minMs, maxMs)
                    val base = Random.nextLong(lo, hi + 1)
                    if (inManual) scaleManual(base) else base
                }
            }
        }
        if (waitMs > 0L) delay(waitMs)
    }

    /** 开始一个账号回合：重置本轮预算/停顿计数/应急状态。Worker 每次账号轮次前后调用。 */
    fun beginRound(accountKey: String) {
        val key = accountKey.trim()
        synchronized(lock) {
            roundKey = key
            lastActivityAtMs = SystemClock.elapsedRealtime()
            extraSpentMs = 0L
            requestsSincePause = 0
            pauseEvery = Random.nextInt(PAUSE_EVERY_MIN, PAUSE_EVERY_MAX + 1)
            firstRequest = true
            emergencyKey = ""
            emergencyFailures = 0
        }
    }

    /** 结束一个账号回合：清理应急状态与预算，避免残留影响下一轮。 */
    fun endRound(accountKey: String) {
        val key = accountKey.trim()
        synchronized(lock) {
            if (roundKey == key) {
                roundKey = ""
                extraSpentMs = 0L
                requestsSincePause = 0
                firstRequest = true
                emergencyKey = ""
                emergencyFailures = 0
                lastActivityAtMs = 0L
            }
        }
    }

    /** 发现进行中的签到/签退时进入应急模式。 */
    fun enterEmergency(accountKey: String) {
        val key = accountKey.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            ensureRoundLocked(key, now)
            emergencyKey = key
            emergencyFailures = 0
            lastActivityAtMs = now
        }
    }

    /** 二维码签到开始前开启短时加速窗口：请求间隔 200~350ms、拟人等待 200~300ms，并跳过停顿/换号空档。 */
    fun beginFastWindow(accountKey: String, durationMs: Long = FAST_WINDOW_MS) {
        val key = accountKey.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            ensureRoundLocked(key, now)
            fastKey = key
            fastUntilMs = now + durationMs.coerceAtLeast(1_000L)
        }
    }

    /** 二维码签到流程结束后立即关闭加速窗口，恢复正常拟人节奏。 */
    fun endFastWindow(accountKey: String) {
        val key = accountKey.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            if (fastKey == key) {
                fastKey = ""
                fastUntilMs = 0L
            }
        }
    }

    /** 其他类型手动签到开始前开启短时加速窗口：请求间隔与拟人等待整体缩短约 20%。支持嵌套调用。 */
    fun beginManualWindow(accountKey: String, durationMs: Long = MANUAL_WINDOW_MS) {
        val key = accountKey.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            ensureRoundLocked(key, now)
            if (manualKey == key) {
                manualDepth++
            } else {
                manualKey = key
                manualDepth = 1
            }
            manualUntilMs = now + durationMs.coerceAtLeast(1_000L)
        }
    }

    /** 手动签到流程结束后关闭当前层加速窗口；嵌套调用全部结束后才恢复正常节奏。 */
    fun endManualWindow(accountKey: String) {
        val key = accountKey.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            if (manualKey != key) return
            manualDepth = (manualDepth - 1).coerceAtLeast(0)
            if (manualDepth == 0) {
                manualKey = ""
                manualUntilMs = 0L
            }
        }
    }

    /**
     * 记录一次签到提交结果：
     * - 成功/已签到/未确认/活动失效/平台风控：立即退出应急模式；
     * - 需要人脸/验证码/拍照/位置等人工补全的中途结果：保持应急模式等待重试；
     * - 其余可重试失败：累计 2 次后退出应急模式，恢复拟人节奏。
     */
    fun noteSignOutcome(accountKey: String, result: SignResult) {
        val key = accountKey.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            if (emergencyKey.isBlank() || emergencyKey != key) return
            when (result) {
                SignResult.SUCCESS,
                SignResult.ALREADY,
                SignResult.UNCONFIRMED,
                SignResult.EXPIRED,
                SignResult.NO_ENTRY,
                SignResult.AUTH_FAILED,
                SignResult.LIMITING,
                SignResult.FREQUENCY_LIMIT,
                SignResult.VERSION_GATE,
                SignResult.ENVIRONMENT_ERROR -> {
                    emergencyKey = ""
                    emergencyFailures = 0
                }
                // 需要用户/自动补全凭证后重试的中途结果，不计失败次数，继续保持应急
                SignResult.NEED_FACE,
                SignResult.NEED_VALIDATE,
                SignResult.NEED_PHOTO,
                SignResult.NEED_LOCATION,
                SignResult.NEED_CODE,
                SignResult.NEED_GESTURE,
                SignResult.NEED_QR -> Unit
                else -> {
                    emergencyFailures++
                    if (emergencyFailures >= 2) {
                        emergencyKey = ""
                        emergencyFailures = 0
                    }
                }
            }
            lastActivityAtMs = SystemClock.elapsedRealtime()
        }
    }

    // ---------- 内部实现（调用方必须持有 lock） ----------

    private fun ensureRoundLocked(key: String, now: Long) {
        if (roundKey != key || lastActivityAtMs == 0L || now - lastActivityAtMs > IDLE_RESET_MS) {
            roundKey = key
            extraSpentMs = 0L
            requestsSincePause = 0
            pauseEvery = Random.nextInt(PAUSE_EVERY_MIN, PAUSE_EVERY_MAX + 1)
            firstRequest = true
            emergencyKey = ""
            emergencyFailures = 0
        }
        lastActivityAtMs = now
    }

    /** 对数正态短间隔（Box-Muller），截断在 300~1200ms。 */
    private fun nextShortMs(): Long {
        var u1 = Random.nextDouble()
        while (u1 <= 1e-12) u1 = Random.nextDouble()
        val u2 = Random.nextDouble()
        val z = sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
        val multiplier = exp((z * SHORT_LOG_SIGMA).coerceIn(-1.3, 1.3))
        return (SHORT_LOG_MEDIAN * multiplier).toLong().coerceIn(SHORT_MIN_MS, SHORT_MAX_MS)
    }

    /** 手动签到加速：保持随机分布形态，整体缩短约 20%。 */
    private fun scaleManual(ms: Long): Long =
        (ms * MANUAL_FACTOR).toLong().coerceAtLeast(80L)

    /** 正常模式：9% 概率长间隔 2~4s（仅超出 1.2s 的部分计入预算），否则对数正态短间隔。 */
    private fun nextNormalGapLocked(manual: Boolean = false): Long {
        if (Random.nextDouble() < LONG_PROBABILITY) {
            val base = Random.nextLong(LONG_MIN_MS, LONG_MAX_MS + 1)
            val desired = if (manual) scaleManual(base) else base
            val extra = desired - SHORT_MAX_MS
            if (extra > 0L && trySpendBudgetLocked(extra)) return desired
        }
        val short = nextShortMs()
        return if (manual) scaleManual(short) else short
    }

    /** 从本轮 8s 预算中申请 [desired] 毫秒；剩余不足 [minUseful] 时不申请，返回 0 表示跳过。 */
    private fun takeBudgetLocked(desired: Long, minUseful: Long): Long {
        val remaining = EXTRA_BUDGET_MS - extraSpentMs
        if (remaining < minUseful || remaining <= 0L) return 0L
        val granted = minOf(desired, remaining)
        extraSpentMs += granted
        return granted
    }

    private fun trySpendBudgetLocked(amount: Long): Boolean {
        val remaining = EXTRA_BUDGET_MS - extraSpentMs
        if (remaining < amount) return false
        extraSpentMs += amount
        return true
    }
}