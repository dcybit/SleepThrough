package com.cx.sign.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** 纯黑背景 + 蓝黑灰阶 + 白字；浅蓝为强调色，红绿分别表达错误与成功。 */
object CxColors {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF0B1018)
    val SurfaceAlt = Color(0xFF121A26)
    val SurfaceHigh = Color(0xFF1A2432)
    val SurfaceHighest = Color(0xFF263346)
    val Border = Color(0xFF1E293B)
    val BorderStrong = Color(0xFF334155)
    val Divider = Color(0xFF151E2A)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFA8B6CC)
    val TextTertiary = Color(0xFF6B7A90)

    // 主操作色：浅蓝
    val Accent = Color(0xFF7CB8FF)
    val OnAccent = Color(0xFF061322)
    val AccentSoft = Color(0xFF12233A)
    val Scrim = Color(0xB3000000)

    // 禁用态：中性灰，确保校验不通过 / 报错阻塞时按钮明显灰掉
    val DisabledSurface = Color(0xFF474C54)
    val DisabledSurfaceAlt = Color(0xFF2E3238)
    val DisabledBorder = Color(0xFF4B5058)
    val DisabledContent = Color(0xFFA4A9B2)
}

/** 语义色：红=错误失败，绿=成功，蓝青系=信息/类型，琥珀橙=警示。 */
object SignColors {
    val Accent = CxColors.Accent
    val Success = Color(0xFF4ADE80)
    val Info = Color(0xFF60A5FA)
    val Warning = Color(0xFFFBBF24)
    val Danger = Color(0xFFF87171)
    val Purple = Color(0xFFA78BFA)
    val Cyan = Color(0xFF38BDF8)
    val Teal = Color(0xFF34D399)
    val Rose = Color(0xFFFB7185)
    val Orange = Color(0xFFFB923C)

    /** 签到类型配色：0普通 2二维码 3手势 4位置 5签到码 6拍照 */
    fun typeColor(type: Int): Color = when (type) {
        0 -> Info
        2 -> Cyan
        3 -> Purple
        4 -> Teal
        5 -> Warning
        6 -> Rose
        else -> Accent
    }

    fun typeLabel(type: Int): String = when (type) {
        0 -> "普通签到"
        2 -> "二维码签到"
        3 -> "手势签到"
        4 -> "位置签到"
        5 -> "签到码签到"
        6 -> "拍照签到"
        else -> "其他签到"
    }

    /** 记录结果配色：成功绿、已签到/已签退蓝、过期琥珀、异常橙、失败红。 */
    fun resultColor(result: String): Color = when {
        result.contains("成功") -> Success
        result.contains("已签到") || result.contains("已签退") -> Info
        result.contains("需手动") -> Warning
        result.contains("过期") || result.contains("结束") || result.contains("未开始") -> Warning
        result.contains("网络") || result.contains("限制") || result.contains("环境") -> Orange
        else -> Danger
    }

    fun isSuccess(result: String): Boolean =
        result.contains("成功") || result.contains("已签到") || result.contains("已签退")

    /** 账号头像配色：蓝、绿、红、灰蓝为主，按手机号稳定映射。 */
    private val avatarPalette = listOf(
        Color(0xFF7CB8FF),
        Color(0xFF4ADE80),
        Color(0xFFA78BFA),
        Color(0xFF60A5FA),
        Color(0xFFF87171),
        Color(0xFF38BDF8),
        Color(0xFF34D399),
        Color(0xFF94A3B8)
    )

    fun avatarColor(seed: String): Color {
        if (seed.isBlank()) return avatarPalette[0]
        var hash = 0
        for (c in seed) hash = hash * 31 + c.code
        val idx = (hash and 0x7FFFFFFF) % avatarPalette.size
        return avatarPalette[idx]
    }
}

private val CxDarkColors = darkColorScheme(
    primary = CxColors.Accent,
    onPrimary = CxColors.OnAccent,
    primaryContainer = CxColors.AccentSoft,
    onPrimaryContainer = CxColors.TextPrimary,
    secondary = Color(0xFF94A3B8),
    onSecondary = Color(0xFF000000),
    secondaryContainer = CxColors.SurfaceAlt,
    onSecondaryContainer = CxColors.TextPrimary,
    tertiary = SignColors.Teal,
    onTertiary = Color(0xFF032018),
    background = CxColors.Background,
    onBackground = CxColors.TextPrimary,
    surface = CxColors.Surface,
    onSurface = CxColors.TextPrimary,
    surfaceVariant = CxColors.SurfaceAlt,
    onSurfaceVariant = CxColors.TextSecondary,
    surfaceContainerLowest = CxColors.Background,
    surfaceContainerLow = CxColors.Surface,
    surfaceContainer = CxColors.Surface,
    surfaceContainerHigh = CxColors.SurfaceAlt,
    surfaceContainerHighest = CxColors.SurfaceHigh,
    outline = CxColors.BorderStrong,
    outlineVariant = CxColors.Border,
    error = SignColors.Danger,
    onError = Color(0xFF2A0808),
    errorContainer = Color(0xFF2A1215),
    onErrorContainer = Color(0xFFFFD9D9),
    scrim = CxColors.Scrim
)

private val CxTypography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun CxTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CxDarkColors, typography = CxTypography, content = content)
}
