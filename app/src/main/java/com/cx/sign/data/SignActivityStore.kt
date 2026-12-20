package com.cx.sign.data

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * 签到卡片「隐藏/恢复」与「已完成」派生逻辑。
 *
 * 隐藏只在本地生效：不会调用学习通接口删除签到，也不会影响签到记录；
 * 通过带命名空间的 key 区分同一活动出现在课程页与群聊页的两种展示。
 */
object SignActivityKeys {
    /** 最多保留的隐藏 key 数量，避免长期使用后无限增长。超出时丢弃最早的记录。 */
    const val MAX_HIDDEN = 500

    private val json = Json { ignoreUnknownKeys = true }

    fun course(activityId: Long): String = "course:$activityId"

    fun group(chatId: String, activeId: String): String = "group:$chatId:$activeId"

    /** 合并新隐藏的 key；保持插入顺序，按 [max] 截断最旧记录。 */
    fun hidden(current: Set<String>, added: Collection<String>, max: Int = MAX_HIDDEN): Set<String> {
        val merged = LinkedHashSet(current)
        added.filterTo(merged) { it.isNotBlank() }
        while (merged.size > max) {
            merged.remove(merged.first())
        }
        return merged
    }

    fun restored(current: Set<String>, removed: Collection<String>): Set<String> {
        if (removed.isEmpty()) return current
        return current - removed.toSet()
    }

    fun decode(raw: String): Set<String> {
        if (raw.isBlank()) return emptySet()
        return try {
            json.decodeFromString(ListSerializer(String.serializer()), raw)
                .filterTo(LinkedHashSet()) { it.isNotBlank() }
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun encode(keys: Collection<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), keys.toList())
}

/** 从签到记录中派生每个活动的完成状态（最近一条成功记录）。 */
object SignActivityState {
    fun isSuccessResult(result: String): Boolean =
        result.contains("签到成功") || result.contains("已签到")

    fun latestSuccessLogs(logs: List<SignLog>): Map<String, SignLog> {
        val latest = LinkedHashMap<String, SignLog>()
        for (log in logs) {
            if (log.activityId.isBlank() || !isSuccessResult(log.result)) continue
            val existing = latest[log.activityId]
            if (existing == null || log.timestamp > existing.timestamp) {
                latest[log.activityId] = log
            }
        }
        return latest
    }
}