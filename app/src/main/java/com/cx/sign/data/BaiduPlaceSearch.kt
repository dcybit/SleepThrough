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
 * 每个选点页创建一个实例，页面销毁时调用 [destroy]。所有方法都带 12 秒超时；
 * 同一时间只保留最后一个请求的等待者，旧请求的回调会被忽略。
 */
class BaiduPlaceSearcher {
    private val poiSearch: PoiSearch = PoiSearch.newInstance()
    private val suggestionSearch: SuggestionSearch = SuggestionSearch.newInstance()
    private val geoCoder: GeoCoder = GeoCoder.newInstance()

    private var poiWaiter: CompletableDeferred<PoiResult?>? = null
    private var suggestWaiter: CompletableDeferred<SuggestionResult?>? = null
    private var reverseWaiter: CompletableDeferred<ReverseGeoCodeResult?>? = null

    init {
        poiSearch.setOnGetPoiSearchResultListener(object : OnGetPoiSearchResultListener {
            override fun onGetPoiResult(result: PoiResult?) {
                val w = poiWaiter ?: return
                poiWaiter = null
                if (!w.isCompleted) w.complete(result)
            }

            override fun onGetPoiDetailResult(result: PoiDetailResult?) = Unit
            override fun onGetPoiDetailResult(result: PoiDetailSearchResult?) = Unit
            override fun onGetPoiIndoorResult(result: PoiIndoorResult?) = Unit
        })
        suggestionSearch.setOnGetSuggestionResultListener(object : OnGetSuggestionResultListener {
            override fun onGetSuggestionResult(result: SuggestionResult?) {
                val w = suggestWaiter ?: return
                suggestWaiter = null
                if (!w.isCompleted) w.complete(result)
            }
        })
        geoCoder.setOnGetGeoCodeResultListener(object : OnGetGeoCoderResultListener {
            override fun onGetGeoCodeResult(result: com.baidu.mapapi.search.geocode.GeoCodeResult?) = Unit
            override fun onGetReverseGeoCodeResult(result: ReverseGeoCodeResult?) {
                val w = reverseWaiter ?: return
                reverseWaiter = null
                if (!w.isCompleted) w.complete(result)
            }
        })
    }

    /** 关键词联想；[city] 为空或「全国」时全国范围检索。返回 (列表, 错误文案)。 */
    suspend fun suggest(keyword: String, city: String = ""): Pair<List<BaiduSuggestion>, String?> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList<BaiduSuggestion>() to null
        val option = SuggestionSearchOption()
            .keyword(kw)
            .city(city.trim().ifBlank { "全国" })
            .citylimit(false)
        val result = awaitSuggestion {
            suggestionSearch.requestSuggestion(option)
        } ?: return emptyList<BaiduSuggestion>() to "搜索超时，请重试"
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
        val result = awaitPoi { poiSearch.searchInCity(option) } ?: return null to
            "搜索超时：请检查网络；若刚填写或更换 AK，请确认已启用「地点检索」且包名、SHA1 匹配，并划掉本软件后重新打开"
        val err = result.error
        if (err != SearchResult.ERRORNO.NO_ERROR) return null to describeError(err)
        val places = (result.allPoi ?: emptyList()).mapNotNull { poiToPlace(it) }
        return BaiduPageResult(
            places = places,
            totalPage = result.totalPageNum,
            pageNum = result.currentPageNum
        ) to null
    }

    /** 逆地理编码：返回地图点对应的地点（全名 + 6 位小数坐标）及附近 POI 备选。 */
    suspend fun reverse(latLng: LatLng): Pair<BaiduReverseResult?, String?> {
        val option = ReverseGeoCodeOption()
            .location(latLng)
            .radius(200)
            .newVersion(1)
            .pageSize(10)
        val result = awaitReverse { geoCoder.reverseGeoCode(option) } ?: return null to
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

    private suspend fun awaitPoi(trigger: () -> Boolean): PoiResult? {
        poiWaiter?.let { if (!it.isCompleted) it.complete(null) }
        val d = CompletableDeferred<PoiResult?>()
        poiWaiter = d
        val started = runCatching { trigger() }.getOrDefault(false)
        if (!started) {
            if (poiWaiter === d) poiWaiter = null
            return null
        }
        val r = withTimeoutOrNull(12_000) { d.await() }
        if (poiWaiter === d) poiWaiter = null
        return r
    }

    private suspend fun awaitSuggestion(trigger: () -> Boolean): SuggestionResult? {
        suggestWaiter?.let { if (!it.isCompleted) it.complete(null) }
        val d = CompletableDeferred<SuggestionResult?>()
        suggestWaiter = d
        val started = runCatching { trigger() }.getOrDefault(false)
        if (!started) {
            if (suggestWaiter === d) suggestWaiter = null
            return null
        }
        val r = withTimeoutOrNull(12_000) { d.await() }
        if (suggestWaiter === d) suggestWaiter = null
        return r
    }

    private suspend fun awaitReverse(trigger: () -> Boolean): ReverseGeoCodeResult? {
        reverseWaiter?.let { if (!it.isCompleted) it.complete(null) }
        val d = CompletableDeferred<ReverseGeoCodeResult?>()
        reverseWaiter = d
        val started = runCatching { trigger() }.getOrDefault(false)
        if (!started) {
            if (reverseWaiter === d) reverseWaiter = null
            return null
        }
        val r = withTimeoutOrNull(12_000) { d.await() }
        if (reverseWaiter === d) reverseWaiter = null
        return r
    }

    fun destroy() {
        listOfNotNull(poiWaiter, suggestWaiter, reverseWaiter).forEach {
            if (!it.isCompleted) it.cancel()
        }
        poiWaiter = null
        suggestWaiter = null
        reverseWaiter = null
        runCatching { poiSearch.destroy() }
        runCatching { suggestionSearch.destroy() }
        runCatching { geoCoder.destroy() }
    }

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