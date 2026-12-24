package com.cx.sign.data

import com.cx.sign.network.GroupBrief
import kotlinx.serialization.Serializable

/**
 * 默认群聊页的按账号个性化设置：
 * - order：用户自定义的 chatId 顺序（包含已隐藏的群聊，保留它们原来的相对位置）
 * - hidden：被隐藏的 chatId 集合（在列表底部折叠菜单中展示）
 * - remarks：用户为群聊设置的本地备注（chatId -> 备注，仅本机保存与展示）
 * - names：最近一次从服务端获取到的群聊名称缓存（chatId -> 群名），用于自动签到配置等处展示实际群名
 */
@Serializable
data class GroupListPrefs(
    val order: List<String> = emptyList(),
    val hidden: List<String> = emptyList(),
    val remarks: Map<String, String> = emptyMap(),
    val names: Map<String, String> = emptyMap()
)

data class GroupListLayout(
    val visible: List<GroupBrief>,
    val hidden: List<GroupBrief>,
    /** 合并了本次新发现群聊后的最新偏好（新群聊会排在自定义顺序最上方）。 */
    val prefs: GroupListPrefs
)

/** 群聊展示名：有备注时显示「备注（群名）」，没有备注时显示实际群名；都无法获取时给出可读占位。 */
fun groupDisplayName(chatId: String, prefs: GroupListPrefs, fallbackName: String? = null): String {
    val remark = prefs.remarks[chatId]?.trim().orEmpty()
    val name = (fallbackName ?: prefs.names[chatId])?.trim().orEmpty()
    return when {
        remark.isNotEmpty() && name.isNotEmpty() -> "$remark（$name）"
        name.isNotEmpty() -> name
        remark.isNotEmpty() -> remark
        else -> "群聊 ${chatId.takeLast(4)}"
    }
}

object GroupListOrder {

    /**
     * 把服务端返回的群聊列表与本地自定义偏好合并：
     * - 已见过的群聊严格按用户自定义顺序；
     * - 本次新发现（不在已保存顺序中）的群聊排在最上方，多个新群聊保持服务端顺序；
     * - 已不存在的群聊从顺序、隐藏集合、备注与群名缓存中清理；
     * - 隐藏的群聊按自定义顺序归入 folded 列表。
     */
    fun normalize(groups: List<GroupBrief>, prefs: GroupListPrefs): GroupListLayout {
        val serverIds = groups.map { it.chatId.trim() }.filter { it.isNotEmpty() }.distinct()
        val byId = groups.associateBy { it.chatId.trim() }
        val savedOrder = prefs.order.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val savedSet = savedOrder.toSet()

        val newIds = serverIds.filter { it !in savedSet }
        val knownIds = savedOrder.filter { it in byId }
        val mergedOrder = (newIds + knownIds).distinct()
        val mergedSet = mergedOrder.toSet()

        val hiddenSet = prefs.hidden.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val orderedGroups = mergedOrder.mapNotNull { byId[it] }
        val visible = orderedGroups.filter { it.chatId !in hiddenSet }
        val hidden = orderedGroups.filter { it.chatId in hiddenSet }
        val validHidden = mergedOrder.filter { it in hiddenSet }

        val serverNames = orderedGroups
            .associate { it.chatId.trim() to it.name.trim() }
            .filter { it.key.isNotEmpty() && it.value.isNotEmpty() }
        val mergedNames = (prefs.names + serverNames)
            .mapKeys { it.key.trim() }
            .mapValues { it.value.trim() }
            .filter { (id, name) -> id in mergedSet && name.isNotEmpty() }
        val mergedRemarks = prefs.remarks
            .mapKeys { it.key.trim() }
            .mapValues { it.value.trim() }
            .filter { (id, remark) -> id in mergedSet && remark.isNotEmpty() }

        return GroupListLayout(
            visible = visible,
            hidden = hidden,
            prefs = GroupListPrefs(
                order = mergedOrder,
                hidden = validHidden,
                remarks = mergedRemarks,
                names = mergedNames
            )
        )
    }

    /**
     * 只重排“当前显示的群聊”，隐藏群聊仍保留在原自定义顺序的位置上不动。
     */
    fun reorderVisible(
        groups: List<GroupBrief>,
        prefs: GroupListPrefs,
        newVisibleOrder: List<String>
    ): GroupListPrefs {
        val normalized = normalize(groups, prefs)
        val current = normalized.prefs
        val visibleIds = normalized.visible.map { it.chatId }.toSet()
        val queue = newVisibleOrder.map { it.trim() }.filter { it in visibleIds }.distinct().toMutableList()
        if (queue.isEmpty()) return current

        val rebuilt = mutableListOf<String>()
        for (id in current.order) {
            if (id in visibleIds) {
                if (queue.isNotEmpty()) rebuilt.add(queue.removeAt(0)) else rebuilt.add(id)
            } else {
                rebuilt.add(id)
            }
        }
        rebuilt.addAll(queue)
        for (id in current.order) {
            if (id !in rebuilt) rebuilt.add(id)
        }
        return current.copy(order = rebuilt.distinct())
    }

    fun hide(groups: List<GroupBrief>, prefs: GroupListPrefs, ids: Collection<String>): GroupListPrefs {
        val normalized = normalize(groups, prefs).prefs
        val visibleIds = normalize(groups, normalized).visible.map { it.chatId }.toSet()
        val hideIds = ids.map { it.trim() }.filter { it in visibleIds }
        if (hideIds.isEmpty()) return normalized
        return normalized.copy(hidden = (normalized.hidden + hideIds).distinct())
    }

    fun unhide(groups: List<GroupBrief>, prefs: GroupListPrefs, id: String): GroupListPrefs {
        val normalized = normalize(groups, prefs).prefs
        val target = id.trim()
        if (target.isEmpty()) return normalized
        return normalized.copy(hidden = normalized.hidden.filterNot { it == target })
    }
}

/**
 * 当前进程（本次 App 运行周期）内的群聊页状态缓存：
 * - 每个账号在当前进程内只允许自动刷新群列表一次；
 * - 记录各账号最近一次拉取到的群列表，切换回已刷新过的账号时展示缓存列表而不再次自动刷新。
 * 仅保存在内存中：清除后台/杀进程后重新进入会自然重置。
 */
object GroupRefreshSession {
    private val autoRefreshedPhones = mutableSetOf<String>()
    private val cachedGroups = mutableMapOf<String, List<GroupBrief>>()

    /** 返回 true 表示本次是当前账号在本进程内第一次触发自动刷新（并立即标记为已触发）。 */
    @Synchronized
    fun markAutoRefreshedOnce(phone: String): Boolean {
        val key = phone.trim()
        if (key.isEmpty()) return false
        return autoRefreshedPhones.add(key)
    }

    /** 自动刷新因断网等原因尚未真正执行时撤销标记，联网后仍可补做本运行周期的首次自动刷新。 */
    @Synchronized
    fun unmarkAutoRefreshed(phone: String) {
        val key = phone.trim()
        if (key.isNotEmpty()) autoRefreshedPhones.remove(key)
    }

    @Synchronized
    fun isAutoRefreshed(phone: String): Boolean = phone.trim() in autoRefreshedPhones

    @Synchronized
    fun cachedGroups(phone: String): List<GroupBrief>? = cachedGroups[phone.trim()]

    @Synchronized
    fun cacheGroups(phone: String, groups: List<GroupBrief>) {
        val key = phone.trim()
        if (key.isNotEmpty()) cachedGroups[key] = groups
    }

    @Synchronized
    fun forget(phone: String) {
        val key = phone.trim()
        autoRefreshedPhones.remove(key)
        cachedGroups.remove(key)
    }

    @Synchronized
    fun reset() {
        autoRefreshedPhones.clear()
        cachedGroups.clear()
    }
}