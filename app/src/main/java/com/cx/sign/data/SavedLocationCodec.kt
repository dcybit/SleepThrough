package com.cx.sign.data

import com.cx.sign.network.GeoCoordinate
import com.cx.sign.network.SignLocation
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.util.UUID

/**
 * 已保存地点（v2）。
 *
 * - [remark]：备注名，仅用于列表展示与搜索，**绝不作为地点名称上传**；
 * - [fullName]：百度地图全名（旧数据为原地点说明），是唯一回填并上传的名称；
 * - [lat]/[lng]：BD-09 经纬度，固定 6 位小数字符串；
 * - [source]：[SOURCE_BAIDU] 表示来自百度地图选点，[SOURCE_MANUAL] 表示手动填写/旧数据。
 */
@Serializable
data class SavedLocation(
    val id: String = UUID.randomUUID().toString(),
    val remark: String = "",
    val fullName: String = "",
    val lat: String = "",
    val lng: String = "",
    val source: String = SOURCE_MANUAL,
    val poiUid: String = "",
    val province: String = "",
    val city: String = "",
    val district: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
) {
    /** 列表标题：备注名优先；无备注用全名；再没有用坐标。 */
    val displayTitle: String
        get() = remark.trim().ifBlank {
            fullName.trim().ifBlank {
                coordinateText.ifBlank { "未命名地点" }
            }
        }

    /** 副标题：当备注名与全名不同时展示全名，否则为空。 */
    val displaySubtitle: String
        get() = fullName.trim().takeIf { it.isNotBlank() && it != displayTitle }.orEmpty()

    val coordinateText: String
        get() = if (lat.isNotBlank() && lng.isNotBlank()) "$lat, $lng" else ""

    /** 唯一允许填入地点说明并上传的文本：百度地图全名（或旧版手动地点说明）。 */
    val uploadText: String get() = fullName.trim()

    val isBaidu: Boolean get() = source == SOURCE_BAIDU

    val sourceLabel: String get() = if (isBaidu) "百度地图" else "手动"

    fun toSignLocationOrNull(): SignLocation? =
        runCatching { SignLocation.fromInput(lat, lng, uploadText) }.getOrNull()

    companion object {
        const val SOURCE_BAIDU = "baidu"
        const val SOURCE_MANUAL = "manual"
        const val MAX_REMARK_LENGTH = 24
    }
}

/**
 * SavedLocation 的 JSON 编解码与旧数据迁移。
 *
 * v1（旧版）字段：id / name / lat / lng / address。
 * v2 字段：id / remark / fullName / lat / lng / source / poiUid / 行政区划 / createdAt / updatedAt。
 * 编码 v2 时同时写出兼容字段 name/address，旧版本降级安装仍能读取已保存地点。
 */
object SavedLocationCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }

    /** 坐标规范为固定 6 位小数；非法字符串保持原样（后续保存前会做有效性校验）。 */
    fun normalizeCoord(raw: String): String {
        val s = raw.trim()
        val v = s.toDoubleOrNull() ?: return s
        return runCatching { GeoCoordinate.format(v) }.getOrDefault(s)
    }

    fun trimRemark(raw: String): String = raw.trim().take(SavedLocation.MAX_REMARK_LENGTH)

    /** 查找同一地点：优先 poiUid，其次 6 位规范坐标。 */
    fun findDuplicate(list: List<SavedLocation>, poiUid: String, lat: String, lng: String): SavedLocation? {
        val uid = poiUid.trim()
        if (uid.isNotBlank()) {
            list.firstOrNull { it.poiUid.isNotBlank() && it.poiUid == uid }?.let { return it }
        }
        val la = normalizeCoord(lat)
        val ln = normalizeCoord(lng)
        if (la.isBlank() || ln.isBlank()) return null
        return list.firstOrNull {
            normalizeCoord(it.lat) == la && normalizeCoord(it.lng) == ln
        }
    }

    fun decodeList(raw: String): List<SavedLocation> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { json.parseToJsonElement(raw) as JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            runCatching { decodeOne(obj) }.getOrNull()
        }
    }

    fun encodeList(list: List<SavedLocation>): String =
        JsonArray(list.map { encodeOne(it) }).toString()

    fun encodeOne(loc: SavedLocation): JsonObject {
        val base = json.encodeToJsonElement(SavedLocation.serializer(), loc).jsonObject.toMutableMap()
        val coords = if (loc.lat.isNotBlank() && loc.lng.isNotBlank()) "${loc.lat}, ${loc.lng}" else ""
        // 兼容旧版读取字段：name 作为旧版标题，address 作为旧版上传文本（永远是全名）
        base["name"] = JsonPrimitive(
            loc.remark.trim().ifBlank { loc.fullName.trim().ifBlank { coords.ifBlank { "未命名地点" } } }
        )
        base["address"] = JsonPrimitive(loc.fullName.trim())
        return JsonObject(base)
    }

    private fun decodeOne(o: JsonObject): SavedLocation {
        val id = o.str("id").ifBlank { UUID.randomUUID().toString() }
        val lat = normalizeCoord(o.str("lat"))
        val lng = normalizeCoord(o.str("lng"))
        return if (o.containsKey("fullName")) {
            // v2 以 fullName 为唯一上传文本：即使为空也不能回退到旧版 name，
            // 否则会把备注名误当成地点全名（备注名绝不上传）。
            val remark = trimRemark(o.str("remark"))
            val fullName = o.str("fullName").trim()
            SavedLocation(
                id = id,
                remark = remark,
                fullName = fullName,
                lat = lat,
                lng = lng,
                source = o.str("source").takeIf { it == SavedLocation.SOURCE_BAIDU } ?: SavedLocation.SOURCE_MANUAL,
                poiUid = o.str("poiUid"),
                province = o.str("province"),
                city = o.str("city"),
                district = o.str("district"),
                createdAt = o.long("createdAt"),
                updatedAt = o.long("updatedAt")
            )
        } else {
            // v1 迁移：name 是自动生成的标题（通常等于 address 或坐标），address 是原地点说明
            val name = o.str("name").trim()
            val address = o.str("address").trim()
            val fullName = address.ifBlank { name }
            val coordA = "$lat, $lng"
            val coordB = "$lat,$lng"
            val remark = if (name.isNotBlank() && name != fullName && name != coordA && name != coordB) {
                trimRemark(name)
            } else ""
            SavedLocation(
                id = id,
                remark = remark,
                fullName = fullName,
                lat = lat,
                lng = lng,
                source = SavedLocation.SOURCE_MANUAL
            )
        }
    }

    private fun JsonObject.str(key: String): String {
        val e = this[key] ?: return ""
        return (e as? JsonPrimitive)?.contentOrNull ?: ""
    }

    private fun JsonObject.long(key: String): Long {
        val e = this[key] ?: return 0L
        return (e as? JsonPrimitive)?.longOrNull ?: 0L
    }

    @Suppress("unused")
    private fun JsonObject.bool(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
}