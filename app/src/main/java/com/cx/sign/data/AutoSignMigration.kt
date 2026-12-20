package com.cx.sign.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * 自动签到配置的序列化/反序列化与旧版数据迁移。
 *
 * 旧版把课程/群聊设置平铺在全局配置里，时间段只保存少量“覆盖字段”；
 * 新版把全局设置收进 defaultCourse / defaultGroup，时间段可选择完整独立设置（courseSettings / groupSettings 非空）
 * 或复用全局默认（为 null）。读取旧 JSON 时把时间段的覆盖字段展开为完整独立设置，未覆盖的时间段继续复用全局默认。
 */
internal object AutoSignConfigCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    fun decode(raw: String): AutoSignConfig {
        if (raw.isBlank()) return AutoSignConfig()
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return AutoSignConfig()
        return try {
            if (root.containsKey("defaultCourse") || root.containsKey("defaultGroup")) {
                json.decodeFromString(AutoSignConfig.serializer(), raw).normalized()
            } else {
                val legacy = json.decodeFromString(LegacyAutoSignConfig.serializer(), raw)
                migrateLegacy(legacy).normalized()
            }
        } catch (_: Exception) {
            AutoSignConfig()
        }
    }

    fun encode(config: AutoSignConfig): String =
        json.encodeToString(AutoSignConfig.serializer(), config.normalized())

    internal fun migrateLegacy(old: LegacyAutoSignConfig): AutoSignConfig {
        val defaultCourse = CourseSignSettings(
            intervalSec = old.intervalSec,
            autoNormal = old.autoNormal,
            autoLocation = old.autoLocation,
            autoQr = old.autoQr,
            autoPhoto = old.autoPhoto,
            autoDesignatedLocation = old.autoDesignatedLocation,
            stopOnSuccess = old.stopOnSuccess,
            locLat = old.locLat,
            locLng = old.locLng,
            locText = old.locText,
            specLocLat = old.specLocLat,
            specLocLng = old.specLocLng,
            specLocText = old.specLocText,
            photoObjectId = old.photoObjectId
        ).normalized()
        val defaultGroup = GroupSignSettings(
            intervalSec = old.groupAuto.intervalSec,
            allGroups = old.groupAuto.allGroups,
            chatIds = old.groupAuto.chatIds,
            autoNormal = old.groupAuto.autoNormal,
            autoLocation = old.groupAuto.autoLocation,
            autoPhoto = old.groupAuto.autoPhoto,
            autoCourseCard = old.groupAuto.autoCourseCard,
            stopOnSuccess = old.groupAuto.stopOnSuccess,
            locLat = old.groupAuto.locLat,
            locLng = old.groupAuto.locLng,
            locText = old.groupAuto.locText,
            photoObjectId = old.groupAuto.photoObjectId
        ).normalized()

        val slots = old.slots.mapIndexed { index, s ->
            val ownLoc = s.locLat.isNotBlank() && s.locLng.isNotBlank()
            val ownSpec = s.specLocLat.isNotBlank() && s.specLocLng.isNotBlank()
            val ownGroupLoc = s.groupLocLat.isNotBlank() && s.groupLocLng.isNotBlank()
            val ownPhoto = s.photoObjectId.isNotBlank()
            val ownGroupScope = s.groupAllChats || s.groupChatIds.isNotEmpty()

            val courseSettings = if (ownLoc || ownSpec || ownPhoto) {
                defaultCourse.copy(
                    locLat = if (ownLoc) s.locLat else defaultCourse.locLat,
                    locLng = if (ownLoc) s.locLng else defaultCourse.locLng,
                    locText = if (ownLoc) s.locText else defaultCourse.locText,
                    specLocLat = if (ownSpec) s.specLocLat else defaultCourse.specLocLat,
                    specLocLng = if (ownSpec) s.specLocLng else defaultCourse.specLocLng,
                    specLocText = if (ownSpec) s.specLocText else defaultCourse.specLocText,
                    photoObjectId = if (ownPhoto) s.photoObjectId else defaultCourse.photoObjectId
                )
            } else null

            val groupSettings = if (ownGroupLoc || ownPhoto || ownGroupScope) {
                defaultGroup.copy(
                    locLat = if (ownGroupLoc) s.groupLocLat else defaultGroup.locLat,
                    locLng = if (ownGroupLoc) s.groupLocLng else defaultGroup.locLng,
                    locText = if (ownGroupLoc) s.groupLocText else defaultGroup.locText,
                    photoObjectId = if (ownPhoto) s.photoObjectId else defaultGroup.photoObjectId,
                    allGroups = when {
                        s.groupAllChats -> true
                        s.groupChatIds.isNotEmpty() -> false
                        else -> defaultGroup.allGroups
                    },
                    chatIds = if (s.groupChatIds.isNotEmpty()) s.groupChatIds else defaultGroup.chatIds
                )
            } else null

            AutoSignSlot(
                id = s.id.ifBlank { "legacy-$index-${s.day}-${s.startMinute}-${s.endMinute}" },
                day = s.day,
                startMinute = s.startMinute,
                endMinute = s.endMinute,
                enabled = s.enabled,
                courseEnabled = s.courseEnabled,
                groupEnabled = s.groupEnabled,
                courseSettings = courseSettings,
                groupSettings = groupSettings
            )
        }
        return AutoSignConfig(defaultCourse = defaultCourse, defaultGroup = defaultGroup, slots = slots)
    }
}

@Serializable
internal data class LegacyGroupAutoSignConfig(
    val enabled: Boolean = false,
    val intervalSec: Int = 60,
    val allGroups: Boolean = true,
    val chatIds: List<String> = emptyList(),
    val autoNormal: Boolean = true,
    val autoLocation: Boolean = true,
    val autoPhoto: Boolean = false,
    val autoCourseCard: Boolean = false,
    val stopOnSuccess: Boolean = false,
    val photoObjectId: String = "",
    val locLat: String = "",
    val locLng: String = "",
    val locText: String = ""
)

@Serializable
internal data class LegacyAutoSignSlot(
    val id: String = "",
    val day: Int,
    val startMinute: Int,
    val endMinute: Int,
    val enabled: Boolean = true,
    val courseEnabled: Boolean = true,
    val locLat: String = "",
    val locLng: String = "",
    val locText: String = "",
    val specLocLat: String = "",
    val specLocLng: String = "",
    val specLocText: String = "",
    val groupEnabled: Boolean = true,
    val groupLocLat: String = "",
    val groupLocLng: String = "",
    val groupLocText: String = "",
    val groupAllChats: Boolean = false,
    val groupChatIds: List<String> = emptyList(),
    val photoObjectId: String = ""
)

@Serializable
internal data class LegacyAutoSignConfig(
    val intervalSec: Int = 60,
    val slots: List<LegacyAutoSignSlot> = emptyList(),
    val autoNormal: Boolean = true,
    val autoLocation: Boolean = true,
    val autoQr: Boolean = true,
    val autoPhoto: Boolean = true,
    val photoObjectId: String = "",
    val autoDesignatedLocation: Boolean = true,
    val stopOnSuccess: Boolean = false,
    val locLat: String = "",
    val locLng: String = "",
    val locText: String = "",
    val specLocLat: String = "",
    val specLocLng: String = "",
    val specLocText: String = "",
    val groupAuto: LegacyGroupAutoSignConfig = LegacyGroupAutoSignConfig()
)