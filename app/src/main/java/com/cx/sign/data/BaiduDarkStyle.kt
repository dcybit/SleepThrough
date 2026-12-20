package com.cx.sign.data

import android.content.Context
import com.baidu.mapapi.map.MapCustomStyleOptions
import com.baidu.mapapi.map.TextureMapView
import java.io.File

/**
 * 百度地图暗色样式（尽量贴近 CxColors 的黑蓝配色）。
 *
 * 样式文件 assets/baidu_dark_style.json 是百度个性化地图的样式 JSON（与 JS API styleJson 同格式），
 * 首次使用时复制到 filesDir 再交给 SDK 加载；任何失败都静默回退到默认地图，不影响选点功能。
 */
object BaiduDarkStyle {
    private const val ASSET_NAME = "baidu_dark_style.json"
    // 百度 Android SDK 只接受 .sty 扩展名的本地样式文件，路径为 .json 时会被静默忽略。
    private const val FILE_NAME = "baidu_dark_style.sty"

    fun apply(view: TextureMapView, context: Context): Boolean {
        val path = ensureFile(context) ?: return false
        return runCatching {
            view.setMapCustomStyle(MapCustomStyleOptions().localCustomStylePath(path), null)
            // 本地样式分支不会自动打开开关，需要显式启用才会替换默认浅色底图。
            view.setMapCustomStyleEnable(true)
            true
        }.getOrDefault(false)
    }

    private fun ensureFile(context: Context): String? = runCatching {
        val app = context.applicationContext
        val file = File(app.filesDir, FILE_NAME)
        if (!file.exists() || file.length() < 16L) {
            app.assets.open(ASSET_NAME).use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
        file.absolutePath
    }.getOrNull()
}