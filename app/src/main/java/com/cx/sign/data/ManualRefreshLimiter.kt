package com.cx.sign.data

import android.content.Context
import android.content.SharedPreferences
import com.cx.sign.CxApp
import java.security.MessageDigest

/**
 * 手动刷新按钮的防连点保护。
 *
 * 仅统计用户主动点击课程/群列表/群内签到刷新按钮的行为，自动加载与静默刷新不参与。
 * 触发窗口内第 4 次手动刷新时触发封锁：
 * - 课程签到页使用 10 秒窗口；
 * - 群列表与群内签到页保持 5 秒窗口；
 * - 主账号：每次固定封锁 3 秒；
 * - 副账号：按连续触发次数递增封锁时长（3s → 5s → 30s → 60s → 300s → 3600s → 24h），
 *   解锁后超过对应观察窗口未再触发则自动回到 3 秒。
 *
 * 状态按账号持久化，切换账号互不影响。
 */
object ManualRefreshLimiter {
    const val LOCK_PROMPT = "请勿短时间内多次刷新。"
    const val DEFAULT_WINDOW_MS = 5_000L
    const val COURSE_WINDOW_MS = 10_000L

    private const val PREFS_NAME = "manual_refresh_guard"
    private const val HISTORY_RETENTION_MS = 10_000L
    private const val MAX_REFRESHES_IN_WINDOW = 3
    private const val PRIMARY_LOCK_MS = 3_000L
    private const val LAST_STEP = 6

    // 索引对应「上一次封锁时长」：3s, 5s, 30s, 60s, 300s, 3600s, 24h
    private val LOCK_DURATIONS = longArrayOf(
        3_000L,
        5_000L,
        30_000L,
        60_000L,
        300_000L,
        3_600_000L,
        24L * 60L * 60L * 1000L
    )

    // 上一次封锁解锁后，多久内再次触发才会升级：
    // 3s 后 1min → 5s；5s 后 5min → 30s；30s 后 15min → 60s；
    // 60s 后 30min → 300s；300s 后 60min → 3600s；3600s 后 24h → 24h。
    private val ESCALATION_WINDOWS = longArrayOf(
        60_000L,
        5L * 60L * 1000L,
        15L * 60L * 1000L,
        30L * 60L * 1000L,
        60L * 60L * 1000L,
        24L * 60L * 60L * 1000L
    )

    data class Decision(
        /** 本次点击是否允许触发刷新（触发封锁的那次刷新本身仍会执行）。 */
        val allowed: Boolean,
        /** 是否刚刚进入封锁（用于弹出一次提示）。 */
        val justLocked: Boolean,
        /** 当前封锁结束时间戳；未封锁时为 0。 */
        val lockUntilMs: Long,
        /** 当前剩余封锁时长；未封锁时为 0。 */
        val remainingMs: Long
    )

    @Synchronized
    fun attempt(
        phone: String,
        isSecondary: Boolean,
        windowMs: Long = DEFAULT_WINDOW_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Decision {
        val prefs = prefs()
        val prefix = prefixOf(phone)

        var lockUntil = prefs.getLong(key(prefix, "lock_until"), 0L)
        var step = prefs.getInt(key(prefix, "step"), 0)
        var unlockAt = prefs.getLong(key(prefix, "unlock_at"), 0L)
        var history = parseHistory(prefs.getString(key(prefix, "history"), ""), nowMs)

        if (lockUntil > nowMs) {
            return Decision(
                allowed = false,
                justLocked = false,
                lockUntilMs = lockUntil,
                remainingMs = lockUntil - nowMs
            )
        }

        // 封锁已到期：记录解锁时刻；24h 封锁结束后直接重置整个递增链
        if (lockUntil > 0L) {
            val expiredAt = lockUntil
            lockUntil = 0L
            if (step >= LAST_STEP) {
                step = 0
                unlockAt = 0L
            } else {
                unlockAt = expiredAt
            }
            prefs.edit()
                .putLong(key(prefix, "lock_until"), 0L)
                .putInt(key(prefix, "step"), step)
                .putLong(key(prefix, "unlock_at"), unlockAt)
                .apply()
        }

        if (!isSecondary) {
            // 主账号固定 3 秒，不继承副账号的递增状态
            step = 0
            unlockAt = 0L
        }

        history.add(nowMs)
        history = history.filter {
            it <= nowMs && nowMs - it <= HISTORY_RETENTION_MS
        }.sorted().toMutableList()
        val effectiveWindow = windowMs.coerceIn(0L, HISTORY_RETENTION_MS)
        val inWindowCount = history.count { it <= nowMs && nowMs - it <= effectiveWindow }
        if (inWindowCount > MAX_REFRESHES_IN_WINDOW) {
            var newStep = 0
            if (isSecondary) {
                if (unlockAt > 0L && step in ESCALATION_WINDOWS.indices) {
                    val elapsed = nowMs - unlockAt
                    val window = ESCALATION_WINDOWS[step]
                    newStep = if (elapsed in 0..window) (step + 1).coerceAtMost(LAST_STEP) else 0
                }
            }
            val duration = if (isSecondary) LOCK_DURATIONS[newStep] else PRIMARY_LOCK_MS
            val newLockUntil = nowMs + duration
            prefs.edit()
                .putLong(key(prefix, "lock_until"), newLockUntil)
                .putInt(key(prefix, "step"), if (isSecondary) newStep else 0)
                .putLong(key(prefix, "unlock_at"), 0L)
                .putString(key(prefix, "history"), "")
                .apply()
            return Decision(
                allowed = true,
                justLocked = true,
                lockUntilMs = newLockUntil,
                remainingMs = duration
            )
        }

        prefs.edit()
            .putString(key(prefix, "history"), history.joinToString(","))
            .putInt(key(prefix, "step"), step)
            .putLong(key(prefix, "unlock_at"), unlockAt)
            .apply()
        return Decision(allowed = true, justLocked = false, lockUntilMs = 0L, remainingMs = 0L)
    }

    @Synchronized
    fun lockUntilMs(phone: String, nowMs: Long = System.currentTimeMillis()): Long {
        val until = prefs().getLong(key(prefixOf(phone), "lock_until"), 0L)
        return if (until > nowMs) until else 0L
    }

    fun remainingSeconds(remainingMs: Long): Int =
        if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1_000L).toInt()

    private fun parseHistory(raw: String?, nowMs: Long): MutableList<Long> {
        if (raw.isNullOrBlank()) return mutableListOf()
        return raw.split(',').mapNotNull { it.trim().toLongOrNull() }
            .filter { it <= nowMs && nowMs - it <= HISTORY_RETENTION_MS }
            .sorted()
            .toMutableList()
    }

    private fun prefs(): SharedPreferences =
        CxApp.instance.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun key(prefix: String, name: String): String = "${prefix}_$name"

    private fun prefixOf(phone: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(phone.trim().toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            digest.forEach { b -> append("%02x".format(b.toInt() and 0xFF)) }
        }.take(16)
    }
}