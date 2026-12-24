package com.cx.sign.network

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 位置签到提交前的坐标随机微扰动（R12）：
 * - 只在用户选定坐标的小数点后第 5、6 位（微度，1e-6°）施加随机偏移；
 * - 每次提交重新采样，且保证扰动后的坐标与原坐标的球面距离不超过 10 米（实现上限 9 米，留安全余量）；
 * - 返回新的 [SignLocation]，原坐标对象与地址文案保持不变。
 */
object LocationJitter {
    const val MAX_ERROR_METERS = 10.0
    private const val SAFE_RADIUS_METERS = 9.0
    private const val MIN_RADIUS_METERS = 0.3
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MICRO = 1_000_000.0
    // 1e-6° 对应纬度约 0.111 米；±85 微度 ≈ ±9.45 米
    private const val MAX_MICRO_OFFSET = 85

    /** 生成一个新的带随机偏移的坐标（误差 ≤ 10 米）。解析失败时原样返回。 */
    fun jitter(loc: SignLocation, random: Random = Random.Default): SignLocation {
        val lat = loc.latitude.toDoubleOrNull() ?: return loc
        val lng = loc.longitude.toDoubleOrNull() ?: return loc
        if (!lat.isFinite() || !lng.isFinite()) return loc
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return loc

        repeat(48) {
            // 仅改动小数点后第 5、6 位：微度整数偏移
            val dLatMicro = random.nextInt(-MAX_MICRO_OFFSET, MAX_MICRO_OFFSET + 1)
            val dLngMicro = random.nextInt(-MAX_MICRO_OFFSET, MAX_MICRO_OFFSET + 1)
            if (dLatMicro == 0 && dLngMicro == 0) return@repeat
            val newLat = lat + dLatMicro / MICRO
            val newLng = lng + dLngMicro / MICRO
            if (newLat !in -90.0..90.0 || newLng !in -180.0..180.0) return@repeat
            val distance = distanceMeters(lat, lng, newLat, newLng)
            if (distance < MIN_RADIUS_METERS || distance > SAFE_RADIUS_METERS) return@repeat
            return SignLocation(
                latitude = GeoCoordinate.format(newLat),
                longitude = GeoCoordinate.format(newLng),
                text = loc.text
            )
        }
        return loc
    }

    /** Haversine 球面距离（米）。 */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_METERS * Math.asin(minOf(1.0, sqrt(a)))
    }
}