package com.cx.sign.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.cx.sign.data.BaiduPlace

/** 百度地图选点页的入参 / 出参约定。 */
object BaiduMapPickerContract {
    const val EXTRA_LAT = "extra_lat"
    const val EXTRA_LNG = "extra_lng"
    const val EXTRA_FULL_NAME = "extra_full_name"
    const val EXTRA_NAME = "extra_name"
    const val EXTRA_DETAIL_ADDRESS = "extra_detail_address"
    const val EXTRA_UID = "extra_uid"
    const val EXTRA_PROVINCE = "extra_province"
    const val EXTRA_CITY = "extra_city"
    const val EXTRA_DISTRICT = "extra_district"
    const val EXTRA_TOWN = "extra_town"
    const val EXTRA_ADCODE = "extra_adcode"
    const val EXTRA_SOURCE_TYPE = "extra_source_type"

    fun createIntent(context: Context, lat: String = "", lng: String = ""): Intent =
        Intent(context, BaiduMapPickerActivity::class.java)
            .putExtra(EXTRA_LAT, lat)
            .putExtra(EXTRA_LNG, lng)

    fun resultIntent(place: BaiduPlace): Intent = Intent()
        .putExtra(EXTRA_FULL_NAME, place.fullName)
        .putExtra(EXTRA_NAME, place.name)
        .putExtra(EXTRA_DETAIL_ADDRESS, place.detailAddress)
        .putExtra(EXTRA_LAT, place.lat)
        .putExtra(EXTRA_LNG, place.lng)
        .putExtra(EXTRA_UID, place.uid)
        .putExtra(EXTRA_PROVINCE, place.province)
        .putExtra(EXTRA_CITY, place.city)
        .putExtra(EXTRA_DISTRICT, place.district)
        .putExtra(EXTRA_TOWN, place.town)
        .putExtra(EXTRA_ADCODE, place.adcode)
        .putExtra(EXTRA_SOURCE_TYPE, place.sourceType)

    fun parseResult(resultCode: Int, data: Intent?): BaiduPlace? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        val fullName = data.getStringExtra(EXTRA_FULL_NAME)?.trim().orEmpty()
        val lat = data.getStringExtra(EXTRA_LAT)?.trim().orEmpty()
        val lng = data.getStringExtra(EXTRA_LNG)?.trim().orEmpty()
        if (fullName.isBlank() || lat.isBlank() || lng.isBlank()) return null
        return BaiduPlace(
            uid = data.getStringExtra(EXTRA_UID).orEmpty(),
            fullName = fullName,
            name = data.getStringExtra(EXTRA_NAME).orEmpty(),
            detailAddress = data.getStringExtra(EXTRA_DETAIL_ADDRESS).orEmpty(),
            lat = lat,
            lng = lng,
            province = data.getStringExtra(EXTRA_PROVINCE).orEmpty(),
            city = data.getStringExtra(EXTRA_CITY).orEmpty(),
            district = data.getStringExtra(EXTRA_DISTRICT).orEmpty(),
            town = data.getStringExtra(EXTRA_TOWN).orEmpty(),
            adcode = data.getStringExtra(EXTRA_ADCODE).orEmpty(),
            sourceType = data.getStringExtra(EXTRA_SOURCE_TYPE) ?: BaiduPlace.SOURCE_TYPE_POI
        )
    }
}

/**
 * 在 Composable 顶层注册百度地图选点 launcher。
 * 返回的函数接收当前表单的纬度、经度（用于初始地图中心）；用户取消时不回调。
 */
@Composable
fun rememberBaiduMapPicker(onPicked: (BaiduPlace) -> Unit): (lat: String, lng: String) -> Unit {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        BaiduMapPickerContract.parseResult(result.resultCode, result.data)?.let { callback(it) }
    }
    return remember(launcher, context) {
        { lat: String, lng: String ->
            launcher.launch(BaiduMapPickerContract.createIntent(context, lat, lng))
        }
    }
}