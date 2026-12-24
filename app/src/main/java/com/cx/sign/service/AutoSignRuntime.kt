package com.cx.sign.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 自动签到的运行状态（多账号实时展示用）。
 *
 * 每个启用自动签到的账号都有独立的 Status，以账号 phone 为键保存在进程内存中；
 * 服务是否应保持开启由 RefreshService 持久化标记与 SettingsStore 中按账号的启用集合共同控制：
 * - 开启后若被系统回收，服务通过 START_STICKY / 打开应用时自动恢复；
 * - 用户手动清理后台或点击关闭会清除启用标记，自动签到立即失效且不会自动恢复。
 */
object AutoSignRuntime {
    data class Status(
        val running: Boolean = false,
        val startedAtMs: Long? = null,
        val inSchedule: Boolean = false,
        val statusText: String = "未开启",
        val lastRefreshAt: Long? = null,
        val nextRefreshAt: Long? = null,
        val lastSummary: String = "",
        // 当前正在运行的时间段（供每周计划高亮与状态展示）
        val activeSlotId: String? = null,
        // 课程与群聊各自独立的下一次刷新时刻
        val courseNextAt: Long? = null,
        val groupNextAt: Long? = null,
        // 当前时间段内课程 / 群聊是否已因成功而停止刷新
        val courseStopped: Boolean = false,
        val groupStopped: Boolean = false,
        // 签退策略：下一次签退刷新时刻与待处理的签退任务数
        val signOutNextAt: Long? = null,
        val signOutPending: Int = 0,
        /** 本时间段签退策略是否因“签退完成后自动关闭”已关闭（下一时间段自动恢复） */
        val signOutClosed: Boolean = false
    )

    private val _statuses = MutableStateFlow<Map<String, Status>>(emptyMap())
    val statuses: StateFlow<Map<String, Status>> = _statuses

    fun statusFor(phone: String): Status = _statuses.value[phone] ?: Status()

    fun anyRunning(): Boolean = _statuses.value.values.any { it.running }

    @Synchronized
    fun update(phone: String, transform: (Status) -> Status) {
        if (phone.isBlank()) return
        val current = _statuses.value[phone] ?: Status(
            running = true,
            startedAtMs = System.currentTimeMillis()
        )
        _statuses.value = _statuses.value + (phone to transform(current))
    }

    @Synchronized
    fun setRunning(phone: String, running: Boolean, statusText: String? = null) {
        if (phone.isBlank()) return
        val current = _statuses.value[phone] ?: Status()
        val next = if (running) {
            current.copy(
                running = true,
                startedAtMs = current.startedAtMs ?: System.currentTimeMillis(),
                statusText = statusText ?: current.statusText.ifBlank { "正在启动自动签到..." }
            )
        } else {
            current.copy(
                running = false,
                startedAtMs = null,
                inSchedule = false,
                statusText = statusText ?: "已关闭",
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
        _statuses.value = _statuses.value + (phone to next)
    }

    @Synchronized
    fun remove(phone: String) {
        if (phone.isBlank()) return
        _statuses.value = _statuses.value - phone
    }

    @Synchronized
    fun clear() {
        _statuses.value = emptyMap()
    }
}