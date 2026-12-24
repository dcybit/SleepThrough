package com.cx.sign.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 账号级照片上传互斥协调器。
 *
 * 方案 A 的各个入口（图库预上传、手动选图、群聊选图、自动签到失效重传）都会做
 * “先查映射/缓存 → 未命中再上传 → 写回映射”的检查-执行流程。若不加互斥，
 * 两个入口并发时可能同时 miss 并各自上传一份，导致云盘重复文件。
 *
 * 这里按 accountKey 提供非重入的挂起锁；调用方只在上传/重传关键区内使用，
 * 不要把用户选图等长时间交互放进锁内。
 */
object PhotoUploadCoordinator {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withAccountLock(accountKey: String, block: suspend () -> T): T {
        val key = accountKey.trim()
        if (key.isEmpty()) return block()
        return locks.computeIfAbsent(key) { Mutex() }.withLock { block() }
    }
}