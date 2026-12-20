package com.cx.sign.data

import java.util.UUID

/**
 * 一次百度地图选点的结果。
 *
 * [fullName] 为「中国 + 省 + 市 + 区/县 + 乡镇/街道 + 地点名」的规范全名（唯一上传名称），
 * [lat]/[lng] 为 BD-09 坐标、固定 6 位小数字符串。
 */
data class BaiduPlace(
    val uid: String = "",
    val fullName: String,
    val name: String = "",
    val detailAddress: String = "",
    val lat: String,
    val lng: String,
    val province: String = "",
    val city: String = "",
    val district: String = "",
    val town: String = "",
    val adcode: String = "",
    val sourceType: String = SOURCE_TYPE_POI
) {
    /** 列表主标题：优先 POI 短名，其次回退全名。 */
    val displayName: String get() = name.trim().ifBlank { fullName.trim() }

    /** 转成待保存记录；备注名仅用于展示与搜索，不会影响 [fullName]。 */
    fun toSavedLocation(remark: String, id: String = UUID.randomUUID().toString()): SavedLocation =
        SavedLocation(
            id = id,
            remark = SavedLocationCodec.trimRemark(remark),
            fullName = fullName.trim(),
            lat = lat,
            lng = lng,
            source = SavedLocation.SOURCE_BAIDU,
            poiUid = uid.trim(),
            province = province.trim(),
            city = city.trim(),
            district = district.trim()
        )

    companion object {
        const val SOURCE_TYPE_POI = "poi"
        const val SOURCE_TYPE_REVERSE = "reverse"
        const val SOURCE_TYPE_MAP_TAP = "map_tap"
    }
}

/**
 * 百度地图全名生成规则（纯 Kotlin，便于单测）：
 * 「中国」+ 省 + 市 + 区/县 + 乡镇/街道 + 地点名。
 *
 * - 直辖市（province == city）只出现一次；
 * - 末段（POI 名或逆地理的 formattedAddress）已包含某个行政区划词时跳过该词，避免重复；
 * - 统一去掉输入里已有的「中国」前缀后重新拼接，保证只出现一次。
 */
object BaiduPlaceName {
    private const val COUNTRY = "中国"

    fun fullName(
        province: String = "",
        city: String = "",
        district: String = "",
        town: String = "",
        name: String = "",
        formattedAddress: String = ""
    ): String {
        val p = clean(province)
        val c = clean(city)
        val d = clean(district)
        val t = clean(town)
        val n = clean(name)
        var formatted = clean(formattedAddress)
        if (formatted.startsWith(COUNTRY)) formatted = formatted.removePrefix(COUNTRY).trim()

        val tail = n.ifBlank { formatted }
        if (listOf(p, c, d, t, tail).all { it.isBlank() }) return ""
        val tailCompact = compact(tail)

        val tokens = mutableListOf<String>()
        val adminOnlyBlank = listOf(p, c, d, t).all { it.isBlank() }
        // 没有行政区划且末段本身已以「中国」开头（如 POI「中国银行」）时不再叠一个中国
        if (!(adminOnlyBlank && tail.startsWith(COUNTRY))) tokens.add(COUNTRY)
        fun add(token: String) {
            if (token.isBlank()) return
            val k = compact(token)
            if (k.isEmpty()) return
            // 与上一段重复（如 北京市/北京市、西湖街道/西湖街道）
            if (compact(tokens.last()) == k) return
            // 末段里已经包含该行政区划词（如 "北京市东城区北京站"），不重复拼
            if (tailCompact.isNotEmpty() && tailCompact.contains(k)) return
            tokens.add(token)
        }
        add(p)
        add(c)
        add(d)
        add(t)
        if (tail.isNotBlank()) {
            // 末段若与已拼前缀完全重复，不再追加
            if (compact(tokens.joinToString("")) != tailCompact) tokens.add(tail)
        }
        return tokens.joinToString("")
    }

    /** 逆地理结果用：「中国 + 省市区 + formattedAddress（或街道门牌）」。 */
    fun fromReverse(
        province: String,
        city: String,
        district: String,
        town: String,
        street: String,
        streetNumber: String,
        formattedAddress: String
    ): String {
        val formatted = formattedAddress.trim()
        if (formatted.isNotBlank()) {
            return fullName(province = province, city = city, district = district, town = town, formattedAddress = formatted)
        }
        val road = (street.trim() + streetNumber.trim()).trim()
        return fullName(province = province, city = city, district = district, town = town, formattedAddress = road)
    }

    private fun clean(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ")

    private fun compact(s: String): String = s.filterNot { it.isWhitespace() }
}