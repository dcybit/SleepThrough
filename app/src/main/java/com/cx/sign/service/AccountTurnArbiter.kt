package com.cx.sign.service

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

/**
 * 本机多账号「轮次串行」仲裁器：
 * 同一台手机同一时刻只允许一个账号执行自动签到刷新轮次（课程 / 群聊 / 签退），
 * 不同账号之间留出 1.6~3.8 秒的“换号”空档，每轮开始前再加 200~900ms 随机延迟，
 * 避免多个账号在时间段开始或同一时刻并发、交替地发请求，被平台按「同设备多账号同时活跃」关联。
 */
object AccountTurnArbiter {
    private const val SWITCH_MIN_MS = 1_600L
    private const val SWITCH_MAX_MS = 3_800L
    private const val START_MIN_MS = 200L
    private const val START_MAX_MS = 900L

    private val mutex = Mutex()

    @Volatile private var lastAccountKey: String = ""
    @Volatile private var lastFinishedAtMs: Long = 0L

    suspend fun <T> withAccountTurn(accountKey: String, block: suspend () -> T): T {
        val key = accountKey.trim()
        return mutex.withLock {
            val now = System.currentTimeMillis()
            // 换号冷却：上一个账号刚结束，切换到本账号前留出人工操作般的空档
            if (lastAccountKey.isNotBlank() && lastAccountKey != key) {
                val gap = Random.nextLong(SWITCH_MIN_MS, SWITCH_MAX_MS + 1)
                val wait = lastFinishedAtMs + gap - now
                if (wait > 0) delay(wait)
            }
            // 每轮开始前的随机“思考”延迟，打散多个账号在整点 / 时间段开始时的同步启动
            delay(Random.nextLong(START_MIN_MS, START_MAX_MS + 1))
            try {
                block()
            } finally {
                lastAccountKey = key
                lastFinishedAtMs = System.currentTimeMillis()
            }
        }
    }
}