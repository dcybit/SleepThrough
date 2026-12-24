package com.cx.sign.network

import com.cx.sign.CxApp
import com.cx.sign.data.AccountRiskGuardState
import com.cx.sign.data.RiskEvent
import com.cx.sign.data.RiskGuardState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** 账号处于风控保护期时网络层抛出：调用方按普通 IO 异常展示即可。 */
class RiskGuardPausedException(val remainingMs: Long, val guardReason: String) :
    IOException("当前账号风控保护中，预计 ${formatRemaining(remainingMs)} 后恢复") {
    companion object {
        fun formatRemaining(ms: Long): String {
            val totalSec = ((ms + 999) / 1000).coerceAtLeast(0)
            val m = totalSec / 60
            val s = totalSec % 60
            return if (m > 0) "${m}分${s.toString().padStart(2, '0')}秒" else "${s}秒"
        }
    }
}

/** 供界面观察的单个账号风控状态（含操作频繁封锁的手动放行状态）。 */
data class RiskGuardUiState(
    val untilMs: Long = 0L,
    val reason: String = "",
    val sourcePhone: String = "",
    /** 触发本次封锁的风控信号名称（SignResult.name），用于区分是否可手动取消/放行。 */
    val type: String = "",
    /** true 表示用户可手动取消本次封锁（版本门 / 签到环境异常 / 账号被限制）。 */
    val cancellable: Boolean = false,
    /** 本次操作频繁封锁已使用的手动放行次数（每次 30 秒 / 40 请求，最多 3 次）。 */
    val bypassUsed: Int = 0,
    /** 本次操作频繁封锁最多可手动放行的次数。 */
    val bypassMax: Int = DeviceRiskGuard.MAX_BYPASS_GRANTS,
    /** 当前正在生效的放行截止时间（0 表示当前没有生效中的放行）。 */
    val bypassUntilMs: Long = 0L,
    /** 当前生效中的放行剩余可发请求数。 */
    val bypassLeft: Int = 0
)

/**
 * 账号级风控保护（按账号独立生效，不联动暂停其他账号）：
 * - LIMITING（账号被限制访问）：暂停 60 分钟；
 * - VERSION_GATE（访问异常/版本门）：暂停 5 分钟，可手动取消；
 * - ENVIRONMENT_ERROR（签到环境异常）：暂停 5 分钟，可手动取消；
 * - FREQUENCY_LIMIT（操作频繁/限流）：暂停 10 分钟，不可手动取消；
 *   但用户确认后可在本次封锁内至多授予 3 次「手动操作放行」，每次 30 秒、最多 40 次请求。
 * 其他账号的自动任务与手动请求不受影响；暂停状态按账号落盘保存，进程被杀重启后仍然生效。
 */
object DeviceRiskGuard {
    private const val LIMITING_BASE_MS = 60 * 60_000L
    private const val VERSION_GATE_BASE_MS = 5 * 60_000L
    private const val ENVIRONMENT_ERROR_BASE_MS = 5 * 60_000L
    private const val FREQUENCY_BASE_MS = 10 * 60_000L

    private const val EVENT_DEDUP_MS = 60_000L
    private const val EVENT_RETENTION_MS = 7 * 24 * 60 * 60 * 1000L

    const val MAX_BYPASS_GRANTS = 3
    const val BYPASS_MAX_REQUESTS = 40
    const val BYPASS_WINDOW_MS = 30_000L

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // 账号 phone -> 账号级保护状态
    private val accountStates = ConcurrentHashMap<String, AccountRiskRuntime>()
    // 账号 phone -> 当前生效中的手动放行（仅内存态，按次消费；持久化只保存已用次数）
    private val bypassRuntime = HashMap<String, BypassRuntime>()
    // 网络层需要同步快速读取：只保留有效账号快照
    @Volatile private var snapshot: Map<String, RiskGuardUiState> = emptyMap()
    private val lastEventAtByKey = ConcurrentHashMap<String, Long>()

    private val _uiStates = MutableStateFlow<Map<String, RiskGuardUiState>>(emptyMap())
    val uiStates: StateFlow<Map<String, RiskGuardUiState>> = _uiStates.asStateFlow()

    private data class AccountRiskRuntime(
        var untilMs: Long = 0L,
        var reason: String = "",
        var type: String = "",
        var escalation: Int = 0,
        var lastEpisodeAtMs: Long = 0L,
        var lastReportAtMs: Long = 0L,
        var updatedAtMs: Long = 0L,
        var bypassUsed: Int = 0
    )

    private data class BypassRuntime(
        var untilMs: Long = 0L,
        var left: Int = 0
    )

    private fun keyOf(accountKey: String): String = accountKey.trim()

    private fun baseDurationMs(result: SignResult): Long = when (result) {
        SignResult.LIMITING -> LIMITING_BASE_MS
        SignResult.VERSION_GATE -> VERSION_GATE_BASE_MS
        SignResult.ENVIRONMENT_ERROR -> ENVIRONMENT_ERROR_BASE_MS
        SignResult.FREQUENCY_LIMIT -> FREQUENCY_BASE_MS
        else -> 0L
    }

    private fun isCancellableType(type: String): Boolean =
        type == SignResult.LIMITING.name ||
            type == SignResult.VERSION_GATE.name ||
            type == SignResult.ENVIRONMENT_ERROR.name

    private fun normalizeType(type: String, reason: String): String {
        if (type.isNotBlank()) return type
        return runCatching { RiskSignalClassifier.classify(reason)?.name.orEmpty() }.getOrDefault("")
    }

    private fun publishUiLocked() {
        val now = System.currentTimeMillis()
        val active = accountStates.mapNotNull { (phone, st) ->
            if (phone.isBlank() || st.untilMs <= now) return@mapNotNull null
            val bypass = bypassRuntime[phone]
            val bypassActive = bypass != null && bypass.untilMs > now && bypass.left > 0
            val type = normalizeType(st.type, st.reason)
            phone to RiskGuardUiState(
                untilMs = st.untilMs,
                reason = st.reason,
                sourcePhone = phone,
                type = type,
                cancellable = isCancellableType(type),
                bypassUsed = st.bypassUsed.coerceIn(0, MAX_BYPASS_GRANTS),
                bypassMax = MAX_BYPASS_GRANTS,
                bypassUntilMs = if (bypassActive) bypass!!.untilMs else 0L,
                bypassLeft = if (bypassActive) bypass!!.left else 0
            )
        }.toMap()
        snapshot = active
        _uiStates.value = active
    }

    /** 应用启动时调用：按账号恢复上次落盘的风控保护状态（兼容旧版本的单状态存储）。 */
    fun init() {
        runCatching {
            val saved = runBlocking { CxApp.instance.settings.loadRiskGuard() }
            synchronized(lock) {
                accountStates.clear()
                bypassRuntime.clear()
                saved.accounts.forEach { (phone, st) ->
                    val key = keyOf(phone)
                    if (key.isNotEmpty()) {
                        val type = normalizeType(st.type, st.reason)
                        accountStates[key] = AccountRiskRuntime(
                            untilMs = st.untilMs,
                            reason = st.reason,
                            type = type,
                            escalation = st.escalation,
                            lastEpisodeAtMs = st.lastEpisodeAtMs,
                            lastReportAtMs = st.lastReportAtMs,
                            updatedAtMs = st.updatedAtMs,
                            bypassUsed = st.bypassUsed.coerceIn(0, MAX_BYPASS_GRANTS)
                        )
                    }
                }
                // 旧版本单状态迁移：旧字段里记录过 sourcePhone，则把暂停归到该账号
                if (accountStates.isEmpty() && saved.untilMs > 0L && saved.sourcePhone.isNotBlank()) {
                    val key = keyOf(saved.sourcePhone)
                    val type = normalizeType("", saved.reason)
                    accountStates[key] = AccountRiskRuntime(
                        untilMs = saved.untilMs,
                        reason = saved.reason,
                        type = type,
                        escalation = 1,
                        lastEpisodeAtMs = saved.updatedAtMs,
                        lastReportAtMs = saved.updatedAtMs,
                        updatedAtMs = saved.updatedAtMs,
                        bypassUsed = 0
                    )
                }
                publishUiLocked()
            }
        }
    }

    /**
     * 记录一次平台风控信号：只暂停触发信号的账号，其他账号不受影响。
     * accountKey 为触发账号 phone。
     */
    fun report(accountKey: String, result: SignResult, message: String?) {
        val key = keyOf(accountKey)
        val baseMs = baseDurationMs(result)
        if (key.isEmpty() || baseMs <= 0L) return
        val now = System.currentTimeMillis()
        val cleanMsg = (message?.takeIf { it.isNotBlank() } ?: result.display).take(120)
        val pauseUntil: Long
        synchronized(lock) {
            val cur = accountStates[key] ?: AccountRiskRuntime()
            val sameActiveType = cur.untilMs > now && normalizeType(cur.type, cur.reason) == result.name
            if (!sameActiveType) {
                // 新的封锁事件（不同类型或上一轮已过期）：清空旧放行额度与已用次数
                cur.bypassUsed = 0
                bypassRuntime.remove(key)
            }
            cur.type = result.name
            cur.untilMs = maxOf(cur.untilMs, now + baseMs)
            cur.reason = (message?.takeIf { it.isNotBlank() } ?: result.display).take(80)
            cur.lastReportAtMs = now
            cur.lastEpisodeAtMs = now
            cur.updatedAtMs = now
            accountStates[key] = cur
            pauseUntil = cur.untilMs
            publishUiLocked()
            val state = buildPersistedStateLocked()
            scope.launch { runCatching { CxApp.instance.settings.saveRiskGuard(state) } }
        }
        // R11：记录风控事件（同账号同类型 60 秒内去重，避免递归详情页每个请求各写一条）
        val eventKey = "$key|${result.name}"
        val lastAt = lastEventAtByKey[eventKey] ?: 0L
        if (now - lastAt >= EVENT_DEDUP_MS) {
            lastEventAtByKey[eventKey] = now
            scope.launch {
                runCatching {
                    val dao = CxApp.instance.db.riskEventDao()
                    dao.insert(
                        RiskEvent(
                            atMs = now,
                            phone = key,
                            type = result.name,
                            message = cleanMsg,
                            pauseUntilMs = pauseUntil
                        )
                    )
                    dao.deleteBefore(now - EVENT_RETENTION_MS)
                }
            }
        }
    }

    /**
     * 用户手动取消当前账号的风控封锁。
     * 仅版本门、签到环境异常、账号被限制三类允许取消；操作频繁不可取消（返回 false）。
     */
    fun cancelPause(accountKey: String): Boolean {
        val key = keyOf(accountKey)
        if (key.isEmpty()) return false
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val cur = accountStates[key] ?: return false
            val type = normalizeType(cur.type, cur.reason)
            if (cur.untilMs <= now || !isCancellableType(type)) return false
            cur.untilMs = 0L
            cur.reason = ""
            cur.type = ""
            cur.escalation = 0
            cur.updatedAtMs = now
            cur.bypassUsed = 0
            bypassRuntime.remove(key)
            accountStates[key] = cur
            publishUiLocked()
            val state = buildPersistedStateLocked()
            scope.launch { runCatching { CxApp.instance.settings.saveRiskGuard(state) } }
            return true
        }
    }

    private fun buildPersistedStateLocked(): RiskGuardState {
        val accounts = accountStates.entries.associate { (phone, st) ->
            phone to AccountRiskGuardState(
                untilMs = st.untilMs,
                reason = st.reason,
                type = st.type,
                escalation = st.escalation,
                lastEpisodeAtMs = st.lastEpisodeAtMs,
                lastReportAtMs = st.lastReportAtMs,
                updatedAtMs = st.updatedAtMs,
                bypassUsed = st.bypassUsed
            )
        }
        return RiskGuardState(accounts = accounts)
    }

    /** 指定账号当前风控保护剩余毫秒数（0 表示未暂停）。 */
    fun pauseRemainingMs(accountKey: String, now: Long = System.currentTimeMillis()): Long {
        val key = keyOf(accountKey)
        if (key.isEmpty()) return 0L
        val st = snapshot[key] ?: return 0L
        return (st.untilMs - now).coerceAtLeast(0L)
    }

    /** 指定账号当前风控保护原因（未暂停时为空串）。 */
    fun pauseReason(accountKey: String): String {
        val key = keyOf(accountKey)
        if (key.isEmpty()) return ""
        return snapshot[key]?.reason.orEmpty()
    }

    /**
     * 用户在界面确认后授予「操作频繁封锁期间的手动操作放行」：
     * 每个账号在单次操作频繁封锁内至多 3 次，每次 30 秒、最多 40 次请求。
     * 仅用于用户明确点击的手动刷新 / 手动签到 / 切换账号等操作，自动任务不会调用。
     * @return true 表示成功消耗一次放行机会并开始新的 30 秒窗口。
     */
    fun grantManualBypass(accountKey: String): Boolean {
        val key = keyOf(accountKey)
        if (key.isEmpty()) return false
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val cur = accountStates[key] ?: return false
            val type = normalizeType(cur.type, cur.reason)
            if (cur.untilMs <= now || type != SignResult.FREQUENCY_LIMIT.name) return false
            if (cur.bypassUsed >= MAX_BYPASS_GRANTS) return false
            val active = bypassRuntime[key]
            if (active != null && active.untilMs > now && active.left > 0) return false
            cur.bypassUsed += 1
            cur.updatedAtMs = now
            accountStates[key] = cur
            bypassRuntime[key] = BypassRuntime(
                untilMs = now + BYPASS_WINDOW_MS,
                left = BYPASS_MAX_REQUESTS
            )
            publishUiLocked()
            val state = buildPersistedStateLocked()
            scope.launch { runCatching { CxApp.instance.settings.saveRiskGuard(state) } }
            return true
        }
    }

    /** 网络层调用：如果指定账号持有有效的手动放行额度则消耗一次并返回 true。 */
    fun tryConsumeBypass(accountKey: String): Boolean {
        val key = keyOf(accountKey)
        if (key.isEmpty()) return false
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val cur = accountStates[key] ?: return false
            if (cur.untilMs <= now || normalizeType(cur.type, cur.reason) != SignResult.FREQUENCY_LIMIT.name) {
                return false
            }
            val bypass = bypassRuntime[key] ?: return false
            if (bypass.untilMs <= now || bypass.left <= 0) {
                bypassRuntime.remove(key)
                publishUiLocked()
                return false
            }
            bypass.left -= 1
            if (bypass.left <= 0) {
                bypassRuntime.remove(key)
            }
            publishUiLocked()
            return true
        }
    }
}