package com.cx.sign.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 群聊签到类型解析（纯 JVM 字符串实现，便于离线单测）。
 *
 * 群聊 `/sign/getSignDetail` 可能只返回 `{otherId:0, status:1}`，并不一定带 `ifPhoto/ifphoto`；
 * 旧逻辑在存在 otherId 时直接用详情里的 ifPhoto 覆盖页面识别结果，导致拍照群签被当成普通签到直接提交。
 * 这里把详情字段（兼容大小写/data 包裹）与预检页面标记统一成“或”判断。
 */
object GroupSignType {
    private val DETAIL_TYPE_KEYS = listOf(
        "otherId", "otherid", "other_id",
        "ifPhoto", "ifphoto", "if_photo", "isPhoto", "isphoto",
        "needPhoto", "needphoto", "photoFlag", "photoRequired"
    )
    private val OTHER_ID_KEYS = arrayOf("otherId", "otherid", "other_id")
    private val PHOTO_KEYS = arrayOf(
        "ifPhoto", "ifphoto", "if_photo", "isPhoto", "isphoto",
        "needPhoto", "needphoto", "ifNeedPhoto", "ifneedphoto",
        "photoFlag", "photoRequired"
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun unwrapDetail(source: String?): JsonObject? {
        val root = parseObject(source) ?: return null
        val data = root["data"] as? JsonObject ?: return root
        return if (DETAIL_TYPE_KEYS.any { data.containsKey(it) }) data else root
    }

    fun parseOtherId(detail: String?): Int? {
        val target = unwrapDetail(detail) ?: return null
        return optIntAny(target, *OTHER_ID_KEYS)?.takeIf { it >= 0 }
    }

    fun isPhotoDetail(detail: String?): Boolean {
        val root = parseObject(detail) ?: return false
        val objects = listOfNotNull(unwrapDetail(detail), root["data"] as? JsonObject)
        return objects.any { obj -> PHOTO_KEYS.any { key -> optIntAny(obj, key) == 1 } }
    }

    /** 判断签到页面是否要求拍照：兼容不同引号/空格写法，并保留旧版页面里的中文提示。 */
    fun isPhotoPage(html: String): Boolean {
        if (html.isBlank()) return false
        if (Regex("""<input\b[^>]*\btype\s*=\s*["']?file""", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
            return true
        }
        if (Regex("""type\s*=\s*["']?file""", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
            return true
        }
        return html.contains("请先拍照") || html.contains("上传照片") ||
            html.contains("拍照签到") || html.contains("拍照")
    }

    /** 详情和预检页面任一给出拍照标记即按拍照签到处理，不能被缺省字段覆盖。 */
    fun isPhotoRequired(detail: String?, vararg htmlPages: String): Boolean {
        if (isPhotoDetail(detail)) return true
        return htmlPages.any { isPhotoPage(it) }
    }

    private fun parseObject(source: String?): JsonObject? {
        if (source.isNullOrBlank()) return null
        val trimmed = source.trim()
        if (trimmed == "null") return null
        return runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
    }

    private fun optIntAny(obj: JsonObject, vararg keys: String): Int? {
        for (key in keys) {
            val raw = obj[key] ?: continue
            if (raw is JsonNull) continue
            val value = when (raw) {
                is JsonPrimitive -> {
                    if (raw.isString) {
                        when (val s = raw.content.trim().lowercase()) {
                            "true" -> 1
                            "false" -> 0
                            else -> s.toIntOrNull()
                        }
                    } else {
                        raw.intOrNull ?: raw.booleanOrNull?.let { if (it) 1 else 0 }
                            ?: raw.content.trim().toIntOrNull()
                    }
                }
                is JsonArray -> null
                is JsonObject -> null
            }
            if (value != null) return value
        }
        return null
    }
}