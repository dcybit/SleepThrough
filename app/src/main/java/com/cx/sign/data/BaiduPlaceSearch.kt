package com.cx.sign.data

import com.baidu.mapapi.model.LatLng
import com.baidu.mapapi.search.core.PoiInfo
import com.baidu.mapapi.search.core.SearchResult
import com.baidu.mapapi.search.geocode.GeoCoder
import com.baidu.mapapi.search.geocode.OnGetGeoCoderResultListener
import com.baidu.mapapi.search.geocode.ReverseGeoCodeOption
import com.baidu.mapapi.search.geocode.ReverseGeoCodeResult
import com.baidu.mapapi.search.poi.OnGetPoiSearchResultListener
import com.baidu.mapapi.search.poi.PoiCitySearchOption
import com.baidu.mapapi.search.poi.PoiDetailResult
import com.baidu.mapapi.search.poi.PoiDetailSearchResult
import com.baidu.mapapi.search.poi.PoiIndoorResult
import com.baidu.mapapi.search.poi.PoiResult
import com.baidu.mapapi.search.poi.PoiSearch
import com.baidu.mapapi.search.sug.OnGetSuggestionResultListener
import com.baidu.mapapi.search.sug.SuggestionResult
import com.baidu.mapapi.search.sug.SuggestionSearch
import com.baidu.mapapi.search.sug.SuggestionSearchOption
import com.cx.sign.network.GeoCoordinate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 搜索框联想词（[lat]/[lng] 为空表示只有文字，没有可直接定位的坐标）。 */
data class BaiduSuggestion(
    val key: String,
    val city: String = "",
    val district: String = "",
    val address: String = "",
    val uid: String = "",
    val lat: Double? = null,
    val lng: Double? = null
) {
    val hasCoordinates: Boolean get() = lat != null && lng != null
}

data class BaiduPageResult(
    val places: List<BaiduPlace>,
    val totalPage: Int,
    val pageNum: Int
)

data class BaiduReverseResult(
    val place: BaiduPlace,
    val nearby: List<BaiduPlace>
)

/**
 * 百度地图检索 / 联想 / 逆地理编码的协程封装。
 *
 * 每个选点页创建一个实例，页面销毁时调用 [destroy]。
 * 每次请求临时创建一个独立的百度 SDK 检索实例，协程取消（例如搜索框防抖里旧请求被取消）时
 * 在 finally 中立即 destroy 该实例，终止旧请求并隔离旧回调，避免旧请求结果串到新请求。
 */
class BaiduPlaceSearcher {
    /** 关键词联想；[city] 为空或「全国」时全国范围检索。返回 (列表, 错误文案)。 */
    suspend fun suggest(keyword: String, city: String = ""): Pair<List<BaiduSuggestion>, String?> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList<BaiduSuggestion>() to null
        val option = SuggestionSearchOption()
            .keyword(kw)
            .city(city.trim().ifBlank { "全国" })
            .citylimit(false)
        val search = SuggestionSearch.newInstance()
        val waiter = CompletableDeferred<SuggestionResult?>()
        search.setOnGetSuggestionResultListener(object : OnGetSuggestionResultListener {
            override fun onGetSuggestionResult(result: SuggestionResult?) {
                if (!waiter.isCompleted) waiter.complete(result)
            }
        })
        try {
            val started = runCatching { search.requestSuggestion(option) }.getOrDefault(false)
            if (!started) return emptyList<BaiduSuggestion>() to "搜索请求失败，请稍后重试"
            val result = withTimeoutOrNull(12_000L) { waiter.await() }
                ?: return emptyList<BaiduSuggestion>() to "搜索超时，请重试"
            val err = result.error
            if (err != SearchResult.ERRORNO.NO_ERROR) {
                return emptyList<BaiduSuggestion>() to
                    if (err == SearchResult.ERRORNO.RESULT_NOT_FOUND) null else describeError(err)
            }
            val list = (result.allSuggestions ?: emptyList()).mapNotNull { info ->
                val key = info.key?.trim().orEmpty()
                if (key.isBlank()) return@mapNotNull null
                BaiduSuggestion(
                    key = key,
                    city = info.city?.trim().orEmpty(),
                    district = info.district?.trim().orEmpty(),
                    address = info.address?.trim().orEmpty(),
                    uid = info.uid?.trim().orEmpty(),
                    lat = info.pt?.latitude,
                    lng = info.pt?.longitude
                )
            }.distinctBy { it.key to it.city }.take(10)
            return list to null
        } finally {
            if (!waiter.isCompleted) waiter.cancel()
            runCatching { search.destroy() }
        }
    }

    /** 城市内 POI 检索（[city] 为空或「全国」时全国范围）。 */
    suspend fun searchPoi(
        keyword: String,
        city: String = "",
        pageNum: Int = 0,
        pageCapacity: Int = 20
    ): Pair<BaiduPageResult?, String?> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return null to "请输入地点名称或地址"
        val option = PoiCitySearchOption()
            .city(city.trim().ifBlank { "全国" })
            .keyword(kw)
            .pageNum(pageNum.coerceAtLeast(0))
            .pageCapacity(pageCapacity.coerceIn(1, 50))
            .isReturnAddr(true)
            .cityLimit(false)
        val search = PoiSearch.newInstance()
        val waiter = CompletableDeferred<PoiResult?>()
        search.setOnGetPoiSearchResultListener(object : OnGetPoiSearchResultListener {
            override fun onGetPoiResult(result: PoiResult?) {
                if (!waiter.isCompleted) waiter.complete(result)
            }

            override fun onGetPoiDetailResult(result: PoiDetailResult?) = Unit
            override fun onGetPoiDetailResult(result: PoiDetailSearchResult?) = Unit
            override fun onGetPoiIndoorResult(result: PoiIndoorResult?) = Unit
        })
        try {
            val started = runCatching { search.searchInCity(option) }.getOrDefault(false)
            if (!started) return null to "搜索请求失败，请稍后重试"
            val result = withTimeoutOrNull(12_000L) { waiter.await() } ?: return null to
                "搜索超时：请检查网络；若刚填写或更换 AK，请确认已启用「地点检索」且包名、SHA1 匹配，并划掉本软件后重新打开"
            val err = result.error
            if (err != SearchResult.ERRORNO.NO_ERROR) return null to describeError(err)
            val places = (result.allPoi ?: emptyList()).mapNotNull { poiToPlace(it) }
            return BaiduPageResult(
                places = places,
                totalPage = result.totalPageNum,
                pageNum = result.currentPageNum
            ) to null
        } finally {
            if (!waiter.isCompleted) waiter.cancel()
            runCatching { search.destroy() }
        }
    }

    /** 逆地理编码：返回地图点对应的地点（全名 + 6 位小数坐标）及附近 POI 备选。 */
    suspend fun reverse(latLng: LatLng): Pair<BaiduReverseResult?, String?> {
        val option = ReverseGeoCodeOption()
            .location(latLng)
            .radius(200)
            .newVersion(1)
            .pageSize(10)
        val geoCoder = GeoCoder.newInstance()
        val waiter = CompletableDeferred<ReverseGeoCodeResult?>()
        geoCoder.setOnGetGeoCodeResultListener(object : OnGetGeoCoderResultListener {
            override fun onGetGeoCodeResult(result: com.baidu.mapapi.search.geocode.GeoCodeResult?) = Unit
            override fun onGetReverseGeoCodeResult(result: ReverseGeoCodeResult?) {
                if (!waiter.isCompleted) waiter.complete(result)
            }
        })
        try {
            val started = runCatching { geoCoder.reverseGeoCode(option) }.getOrDefault(false)
            if (!started) return null to "获取地点信息失败，请重试"
            val result = withTimeoutOrNull(12_000L) { waiter.await() } ?: return null to
                "获取地点信息超时：请检查网络；若刚填写或更换 AK，请确认已启用「逆地理编码」且包名、SHA1 匹配，并划掉本软件后重新打开"
            val err = result.error
            if (err != SearchResult.ERRORNO.NO_ERROR) return null to describeError(err)

            val ac = result.addressDetail
            val province = ac?.province?.trim().orEmpty()
            val city = ac?.city?.trim().orEmpty().ifBlank { province }
            val district = ac?.district?.trim().orEmpty()
            val town = ac?.town?.trim().orEmpty()
            val street = ac?.street?.trim().orEmpty()
            val streetNumber = ac?.streetNumber?.trim().orEmpty()
            val formatted = listOf(result.address, result.formattedPoiAddress, result.sematicDescription)
                .firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()
            val fullName = BaiduPlaceName.fromReverse(
                province = province,
                city = city,
                district = district,
                town = town,
                street = street,
                streetNumber = streetNumber,
                formattedAddress = formatted
            ).ifBlank { formatted.prependIfMissingCountry() }
            if (fullName.isBlank()) return null to "获取地点信息失败，请重试"

            val adcode = (ac?.adcode ?: result.adcode).takeIf { it > 0 }?.toString().orEmpty()
            val detail = formatted.ifBlank { (street + streetNumber).trim() }
            val main = BaiduPlace(
                uid = "",
                fullName = fullName,
                name = detail,
                detailAddress = detail,
                lat = GeoCoordinate.format(latLng.latitude),
                lng = GeoCoordinate.format(latLng.longitude),
                province = province,
                city = city,
                district = district,
                town = town,
                adcode = adcode,
                sourceType = BaiduPlace.SOURCE_TYPE_REVERSE
            )
            val nearby = (result.poiList ?: emptyList())
                .mapNotNull { poi ->
                    poiToPlace(poi, fallbackProvince = province, fallbackCity = city, fallbackDistrict = district)
                }
                .filter { it.fullName != main.fullName }
                .distinctBy { it.uid.ifBlank { it.fullName + it.lat + it.lng } }
                .take(8)
            return BaiduReverseResult(main, nearby) to null
        } finally {
            if (!waiter.isCompleted) waiter.cancel()
            runCatching { geoCoder.destroy() }
        }
    }

    /** 把单个 POI 转成 [BaiduPlace]；缺失的行政区划用 fallback 补齐。 */
    fun poiToPlace(
        poi: PoiInfo,
        fallbackProvince: String = "",
        fallbackCity: String = "",
        fallbackDistrict: String = ""
    ): BaiduPlace? {
        val loc = poi.location ?: return null
        val province = poi.province?.trim().orEmpty().ifBlank { fallbackProvince }
        val city = poi.city?.trim().orEmpty().ifBlank { fallbackCity }
        val district = poi.area?.trim().orEmpty().ifBlank { fallbackDistrict }
        val name = poi.name?.trim().orEmpty()
        val address = poi.address?.trim().orEmpty()
        val fullName = BaiduPlaceName.fullName(
            province = province,
            city = city,
            district = district,
            name = name,
            formattedAddress = if (name.isBlank()) address else ""
        ).ifBlank { name.ifBlank { address } }
        if (fullName.isBlank()) return null
        return BaiduPlace(
            uid = poi.uid?.trim().orEmpty(),
            fullName = fullName,
            name = name.ifBlank { address },
            detailAddress = address,
            lat = GeoCoordinate.format(loc.latitude),
            lng = GeoCoordinate.format(loc.longitude),
            province = province,
            city = city,
            district = district,
            adcode = runCatching { poi.adCode }.getOrDefault(0).takeIf { it > 0 }?.toString().orEmpty(),
            sourceType = BaiduPlace.SOURCE_TYPE_POI
        )
    }

    fun destroy() = Unit

    companion object {
        fun describeError(err: SearchResult.ERRORNO?): String = when (err) {
            SearchResult.ERRORNO.NO_ERROR -> ""
            SearchResult.ERRORNO.RESULT_NOT_FOUND -> "未找到相关地点，试试更具体的关键词"
            SearchResult.ERRORNO.NETWORK_ERROR,
            SearchResult.ERRORNO.NETWORK_TIME_OUT -> "网络不可用或超时，请检查网络后重试"
            SearchResult.ERRORNO.PERMISSION_UNFINISHED,
            SearchResult.ERRORNO.KEY_ERROR ->
                "百度地图鉴权失败：请确认 AK 有效、包名与签名 SHA1 匹配，并已在百度控制台启用地图 SDK、地点检索、逆地理编码服务"
            SearchResult.ERRORNO.REQUEST_ERROR -> "搜索请求失败，请稍后重试"
            else -> "搜索失败，请稍后重试"
        }

        private fun String.prependIfMissingCountry(): String =
            if (isBlank() || startsWith("中国")) this else "中国$this"
    }
}