package com.cx.sign.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 自动签到的运行状态（实时展示用）。
 *
 * 运行详情只保存在进程内存中；服务是否应保持开启由 RefreshService 持久化标记控制：
 * - 开启后若被系统回收，服务通过 START_STICKY / 打开应用时自动恢复；
 * - 用户手动清理后台或点击关闭会清除标记，自动签到立即失效且不会自动恢复。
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

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    fun update(transform: (Status) -> Status) {
        _status.value = transform(_status.value)
    }

    fun setRunning(running: Boolean) {
        _status.value = if (running) {
            _status.value.copy(
                running = true,
                startedAtMs = _status.value.startedAtMs ?: System.currentTimeMillis()
            )
        } else {
            _status.value.copy(
                running = false,
                startedAtMs = null,
                inSchedule = false,
                statusText = "已关闭",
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
    }
}