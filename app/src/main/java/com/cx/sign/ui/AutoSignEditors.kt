package com.cx.sign.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import com.cx.sign.CxApp
import com.cx.sign.data.AccountState
import com.cx.sign.data.AutoSignConfig
import com.cx.sign.data.BaiduPlace
import com.cx.sign.data.SavedLocationCodec
import com.cx.sign.data.AutoSignSchedule
import com.cx.sign.data.AutoSignSlot
import com.cx.sign.data.CourseSignSettings
import com.cx.sign.data.GroupListOrder
import com.cx.sign.data.GroupListPrefs
import com.cx.sign.data.GroupRefreshSession
import com.cx.sign.data.GroupSignSettings
import com.cx.sign.data.LocalGalleryImage
import com.cx.sign.data.groupDisplayName
import com.cx.sign.data.SavedLocation
import com.cx.sign.data.SignOutPolicy
import com.cx.sign.data.SignOutSchedule
import com.cx.sign.data.SignOutWindow
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.GeoCoordinate
import com.cx.sign.network.GroupBrief
import com.cx.sign.network.PanUploadBlockedException
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 刷新间隔展示文案（30 秒 ~ 15 分钟）。 */
internal fun formatInterval(sec: Int): String {
    val s = sec.coerceIn(AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC)
    return if (s < 60) "${s}秒" else {
        val m = s / 60
        val r = s % 60
        if (r == 0) "${m}分" else "${m}分${r}秒"
    }
}

/** 地点展示文案：有地点说明时显示说明，否则显示经纬度；未设置时明确提示。 */
internal fun locDisplay(lat: String, lng: String, text: String): String {
    if (lat.isBlank() || lng.isBlank()) return "未设置"
    val t = text.trim()
    return if (t.isNotBlank()) "$t（$lat, $lng）" else "$lat, $lng"
}

internal fun locValid(lat: String, lng: String): Boolean = lat.isNotBlank() && lng.isNotBlank()

private fun photoSourceLabel(
    own: Boolean,
    effectiveObjectId: String,
    ownLabel: String,
    fallbackLabel: String
): String = when {
    own -> ownLabel
    effectiveObjectId.isNotBlank() -> fallbackLabel
    else -> "尚未选择照片"
}

/** 编辑弹窗内的分区切换标签（基础 / 课程签到 / 群聊签到 或 课程默认 / 群聊默认）。 */
@Composable
internal fun AutoEditorTabs(
    tabs: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    accent: Color = SignColors.Accent
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = CxColors.Background,
            border = BorderStroke(1.dp, CxColors.Border)
        ) {
            Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                tabs.forEachIndexed { index, label ->
                    val active = index == selected
                    Surface(
                        onClick = { onSelect(index) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) accent.copy(alpha = 0.15f) else Color.Transparent,
                        border = if (active) BorderStroke(1.dp, accent.copy(alpha = 0.6f)) else null
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) accent else CxColors.TextSecondary,
                            maxLines = 1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 9.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = CxColors.TextPrimary)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(subtitle, fontSize = 11.sp, lineHeight = 15.sp, color = CxColors.TextTertiary)
            }
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 统一设置分区标题：左侧强调色竖条 + 标题。 */
@Composable
private fun SettingSectionTitle(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(width = 3.dp, height = 15.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accent)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = CxColors.TextPrimary
        )
    }
}

/** 设置分区卡片：把同一组设置收进一个圆角面板，统一标题、副标题与右侧附加操作。 */
@Composable
private fun SettingSectionCard(
    title: String,
    accent: Color,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingSectionTitle(text = title, accent = accent, modifier = Modifier.weight(1f))
                    if (trailing != null) {
                        Spacer(Modifier.width(8.dp))
                        trailing()
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = CxColors.TextTertiary,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            content()
        }
    }
}

/** 卡片内设置行之间的细分隔线。 */
@Composable
private fun SectionDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(CxColors.Divider)
    )
}

/** 刷新间隔：滑块（5 秒步进）+ 常用预设按钮；每次完成后再额外附加 1~15 秒随机延迟。 */
@Composable
private fun IntervalSettingSection(
    intervalSec: Int,
    accent: Color,
    onChange: (Int) -> Unit,
    title: String = "刷新间隔",
    note: String = "本类签到独立计时：完成一次刷新后额外等待 1~15 秒随机延迟，再等待该刷新间隔；不影响另一类签到"
) {
    val clamped = intervalSec.coerceIn(AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC)
    SettingSectionCard(
        title = title,
        accent = accent,
        trailing = {
            Surface(
                shape = RoundedCornerShape(9.dp),
                color = accent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.4f))
            ) {
                Text(
                    text = formatInterval(clamped),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
    ) {
        Slider(
            value = clamped.toFloat(),
            onValueChange = { raw ->
                val snapped = ((raw / 5f).roundToInt() * 5)
                    .coerceIn(AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC)
                if (snapped != clamped) onChange(snapped)
            },
            valueRange = AutoSignConfig.MIN_INTERVAL_SEC.toFloat()..AutoSignConfig.MAX_INTERVAL_SEC.toFloat(),
            steps = 173,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = CxColors.SurfaceHighest
            )
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(30 to "30秒", 60 to "1分", 120 to "2分", 300 to "5分", 600 to "10分", 900 to "15分").forEach { (sec, label) ->
                val selected = clamped == sec
                Surface(
                    onClick = { if (!selected) onChange(sec) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(9.dp),
                    color = if (selected) accent.copy(alpha = 0.16f) else CxColors.Surface,
                    border = BorderStroke(
                        1.dp,
                        if (selected) accent.copy(alpha = 0.55f) else CxColors.Border
                    )
                ) {
                    Text(
                        text = label,
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) accent else CxColors.TextSecondary,
                        modifier = Modifier.padding(vertical = 7.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
        }
        Text(
            note,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = CxColors.TextTertiary
        )
    }
}

/** 设置来源选择：复用默认 / 本时间段单独设置。 */
@Composable
private fun SettingModeSelector(
    title: String,
    custom: Boolean,
    accent: Color,
    summary: String,
    onSelect: (Boolean) -> Unit
) {
    SettingSectionCard(title = title, subtitle = summary, accent = accent) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeOption(
                title = "复用默认",
                subtitle = "跟随默认设置",
                selected = !custom,
                accent = accent,
                modifier = Modifier.weight(1f),
                onClick = { if (custom) onSelect(false) }
            )
            ModeOption(
                title = "本时间段单独设置",
                subtitle = "仅本时间段生效",
                selected = custom,
                accent = accent,
                modifier = Modifier.weight(1f),
                onClick = { if (!custom) onSelect(true) }
            )
        }
    }
}

@Composable
private fun ModeOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) accent.copy(alpha = 0.14f) else CxColors.Surface,
        border = BorderStroke(1.dp, if (selected) accent.copy(alpha = 0.6f) else CxColors.Border)
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(
                title,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) accent else CxColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontSize = 10.sp, color = CxColors.TextTertiary, maxLines = 1)
        }
    }
}

/** 当前生效地点摘要卡片。 */
@Composable
private fun LocationSummaryCard(
    sourceLabel: String,
    lat: String,
    lng: String,
    text: String,
    accent: Color,
    isOwn: Boolean
) {
    val valid = locValid(lat, lng)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CxColors.Surface,
        border = BorderStroke(
            1.dp,
            if (isOwn && valid) accent.copy(alpha = 0.45f) else CxColors.Border
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.LocationOn,
                contentDescription = null,
                tint = if (valid) accent else CxColors.TextTertiary,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = sourceLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (valid) accent else SignColors.Warning
                )
                Spacer(Modifier.height(2.dp))
                if (valid) {
                    Text(
                        text = text.trim().ifBlank { "已选坐标" },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = CxColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    CxDotText(
                        text = "纬度 ${GeoCoordinate.formatOrRaw(lat)} · 经度 ${GeoCoordinate.formatOrRaw(lng)}",
                        fontSize = 10.sp,
                        color = CxColors.TextTertiary,
                        chipFontSize = 10.sp
                    )
                } else {
                    Text("未设置地点", fontSize = 13.sp, color = CxColors.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun LocationSettingSection(
    title: String,
    description: String,
    fallbackNote: String,
    lat: String,
    lng: String,
    text: String,
    effectiveLat: String,
    effectiveLng: String,
    effectiveText: String,
    effectiveSource: String,
    isOwn: Boolean,
    accent: Color,
    savedLocs: List<SavedLocation>,
    onDeleteSavedLocation: (SavedLocation) -> Unit,
    /** 一次性原子更新经纬度与全名：避免连续三次 onChange 基于同一份旧快照互相覆盖。 */
    onLocationChange: (lat: String, lng: String, text: String) -> Unit,
    onClearLabel: String
) {
    val context = LocalContext.current
    val pickerUi = rememberLocationPickerUiState()
    var pickedPlace by remember { mutableStateOf<BaiduPlace?>(null) }
    val openMapPicker = rememberBaiduMapPicker { place ->
        onLocationChange(place.lat, place.lng, place.fullName)
        pickedPlace = place
    }
    val pickedStillMatches = pickedPlace?.let { place ->
        SavedLocationCodec.normalizeCoord(place.lat) == SavedLocationCodec.normalizeCoord(lat) &&
            SavedLocationCodec.normalizeCoord(place.lng) == SavedLocationCodec.normalizeCoord(lng) &&
            place.fullName == text.trim()
    } == true
    val canClear = lat.isNotBlank() || lng.isNotBlank() || text.isNotBlank()
    SettingSectionCard(
        title = title,
        subtitle = description.takeIf { it.isNotBlank() },
        accent = accent,
        trailing = if (canClear) {
            {
                CxTextButton(text = onClearLabel, onClick = {
                    pickedPlace = null
                    onLocationChange("", "", "")
                }, color = accent)
            }
        } else null
    ) {
        LocationSummaryCard(
            sourceLabel = effectiveSource,
            lat = effectiveLat,
            lng = effectiveLng,
            text = effectiveText,
            accent = accent,
            isOwn = isOwn
        )
        LocationQuickActions(
            savedCount = savedLocs.size,
            onOpenMap = { openMapPicker(lat, lng) },
            onOpenSaved = { pickerUi.showSavedSheet = true }
        )
        if (pickedStillMatches && pickedPlace != null) {
            val place = pickedPlace!!
            LocationPickedSummary(
                title = "已由百度地图填入全名与 6 位坐标",
                fullName = place.fullName,
                coordinateText = "${place.lat}, ${place.lng}",
                sourceLabel = "百度地图",
                onSave = { pickerUi.prepareSaveFromPlace(place) },
                onClear = { pickedPlace = null }
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CxTextField(
                value = lat,
                onValueChange = { pickedPlace = null; onLocationChange(it, lng, text) },
                label = "纬度 (BD-09)",
                modifier = Modifier.weight(1f)
            )
            CxTextField(
                value = lng,
                onValueChange = { pickedPlace = null; onLocationChange(lat, it, text) },
                label = "经度 (BD-09)",
                modifier = Modifier.weight(1f)
            )
        }
        CxTextField(
            value = text,
            onValueChange = { pickedPlace = null; onLocationChange(lat, lng, it) },
            label = "地点名称 / 全名（上传用）",
            placeholder = "可用上方百度地图选点自动生成全名",
            modifier = Modifier.fillMaxWidth()
        )
        CxSecondaryButton(
            text = "保存当前地点（可添加备注名）",
            onClick = {
                if (!pickerUi.prepareSaveManual(text, lat, lng)) {
                    Toast.makeText(
                        context,
                        "请先填写有效的经纬度（纬度 -90~90，经度 -180~180）",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            modifier = Modifier.fillMaxWidth(),
            icon = Icons.Filled.Star,
            minHeight = 40.dp,
            borderColor = accent.copy(alpha = 0.5f),
            contentColor = accent
        )
        LocationInputHint(containerColor = CxColors.Surface)
        if (fallbackNote.isNotBlank()) {
            Text(fallbackNote, fontSize = 11.sp, lineHeight = 16.sp, color = CxColors.TextTertiary)
        }
    }

    LocationPickerOverlays(
        uiState = pickerUi,
        savedLocations = savedLocs,
        onPickSaved = { sl ->
            val sign = sl.toSignLocationOrNull()
            if (sign != null) {
                // 只回填全名与 6 位坐标，备注名绝不回填、绝不上传
                pickedPlace = null
                onLocationChange(sign.latitude, sign.longitude, sign.text)
            } else {
                Toast.makeText(context, "该已保存地点坐标无效，请重新选择", Toast.LENGTH_SHORT).show()
            }
        },
        onOpenMap = { openMapPicker(lat, lng) }
    )
}

/**
 * 照片设置区：显示当前生效照片（含本地预览图），支持提前从相册选择并上传、清空回退默认、手动填写 objectId。
 */
@Composable
private fun PhotoSettingSection(
    title: String,
    subtitle: String,
    ownObjectId: String,
    ownLocalPath: String,
    fallbackObjectId: String,
    fallbackLocalPath: String,
    fallbackLabel: String,
    ownLabel: String,
    accent: Color,
    uid: String,
    phone: String,
    photoPrefix: String,
    onChange: (objectId: String, localPath: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    suspend fun accountUploadClient(): CxClient {
        val st = runCatching { CxApp.instance.settings.getAccountState(phone) }.getOrNull()
        return if (st != null) CxApp.instance.accountClient(st.phone, st.cookiesJson)
        else CxClient(accountKey = phone)
    }
    var uploading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // 本次编辑会话里刚选中的“缓存命中”原图信息：缓存 objectId 失效时可一键重新上传换新凭证
    var cacheHitObjectId by remember { mutableStateOf("") }
    var cacheHitSourceHash by remember { mutableStateOf("") }
    var cacheHitImage by remember { mutableStateOf<LocalGalleryImage?>(null) }
    val own = ownObjectId.isNotBlank()
    val effectiveId = if (own) ownObjectId else fallbackObjectId
    val effectivePath = if (own) ownLocalPath else fallbackLocalPath
    val source = photoSourceLabel(own, effectiveId, ownLabel, fallbackLabel)
    val cacheHitActive = own && cacheHitObjectId.isNotBlank() &&
        ownObjectId == cacheHitObjectId && cacheHitImage != null
    fun clearCacheHitMarker() {
        cacheHitObjectId = ""
        cacheHitSourceHash = ""
        cacheHitImage = null
    }

    SettingSectionCard(
        title = title,
        subtitle = subtitle.takeIf { it.isNotBlank() },
        accent = accent
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = CxColors.Surface,
            border = BorderStroke(1.dp, if (own) accent.copy(alpha = 0.45f) else CxColors.Border)
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SignPhotoThumb(localPath = effectivePath, size = 76.dp, corner = 12.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (effectiveId.isNotBlank()) "已选照片" else "照片预览",
                        fontSize = 10.sp,
                        color = CxColors.TextTertiary
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = source,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (effectiveId.isNotBlank()) accent else SignColors.Warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (effectiveId.isNotBlank()) {
                            "objectId ${effectiveId.take(20)}${if (effectiveId.length > 20) "…" else ""}"
                        } else {
                            "可提前从图库选图并上传，自动签到直接使用"
                        },
                        fontSize = 10.sp,
                        color = CxColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CxSecondaryButton(
                text = when {
                    uploading -> "上传中..."
                    effectiveId.isBlank() -> "从本地图库选择"
                    else -> "更换照片"
                },
                loading = uploading,
                enabled = !uploading,
                onClick = {
                    if (uploading) return@CxSecondaryButton
                    // 先收起键盘并清除输入框焦点，避免从相册返回后键盘自动弹出遮挡照片区
                    focusManager.clearFocus()
                    keyboard?.hide()
                    uploading = true
                    error = null
                    scope.launch {
                        try {
                            when (val outcome = pickAndUploadSignPhoto(
                                accountUploadClient(), uid, photoPrefix, accountKey = phone
                            )) {
                                PhotoPickOutcome.Cancelled -> Unit
                                is PhotoPickOutcome.Failure -> error = outcome.message
                                is PhotoPickOutcome.Success -> {
                                    val pickedPhoto = outcome.photo
                                    onChange(pickedPhoto.objectId, pickedPhoto.localPath)
                                    if (pickedPhoto.reusedCache && pickedPhoto.galleryImage != null) {
                                        cacheHitObjectId = pickedPhoto.objectId
                                        cacheHitSourceHash = pickedPhoto.sourceHash
                                        cacheHitImage = pickedPhoto.galleryImage
                                    } else {
                                        clearCacheHitMarker()
                                    }
                                }
                            }
                        } finally {
                            uploading = false
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                minHeight = 40.dp,
                borderColor = accent.copy(alpha = 0.45f),
                contentColor = accent
            )
            if (own) {
                CxSecondaryButton(
                    text = "清空照片",
                    onClick = {
                        error = null
                        clearCacheHitMarker()
                        onChange("", "")
                    },
                    enabled = !uploading,
                    modifier = Modifier.weight(1f),
                    minHeight = 40.dp
                )
            }
        }
        if (cacheHitActive) {
            CxNotice(
                message = "当前照片复用了此前上传的云盘凭证（未占用新云盘空间）。若签到提示照片/图片/objectId 失效，" +
                    "可点下方按钮用本地图库原图重新上传换一个新凭证，后续不会再复用失效的缓存 objectId。",
                tone = SignColors.Warning
            )
            CxSecondaryButton(
                text = if (uploading) "重新上传中..." else "重新上传照片（换新凭证）",
                loading = uploading,
                enabled = !uploading,
                onClick = {
                    val picked = cacheHitImage ?: return@CxSecondaryButton
                    if (uploading) return@CxSecondaryButton
                    focusManager.clearFocus()
                    keyboard?.hide()
                    uploading = true
                    error = null
                    scope.launch {
                        try {
                            val fresh = reuploadFromGallerySignPhoto(
                                client = accountUploadClient(),
                                uid = uid,
                                prefix = photoPrefix,
                                cacheAccount = phone,
                                picked = picked,
                                oldObjectId = ownObjectId,
                                sourceHash = cacheHitSourceHash
                            )
                            clearCacheHitMarker()
                            onChange(fresh.objectId, fresh.localPath)
                        } catch (e: PanUploadBlockedException) {
                            error = e.message ?: "学习通云盘拒绝上传（账号未完成实名认证）"
                        } catch (e: Exception) {
                            error = CxHttpClient.describeError(e)
                        } finally {
                            uploading = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                minHeight = 38.dp,
                borderColor = SignColors.Warning.copy(alpha = 0.45f),
                contentColor = SignColors.Warning
            )
        }
        CxTextField(
            value = ownObjectId,
            onValueChange = { v ->
                val trimmed = v.trim()
                // 手动改写 objectId 时旧的本地预览图已不对应，清掉预览路径
                clearCacheHitMarker()
                onChange(v, if (trimmed == ownObjectId) ownLocalPath else "")
            },
            label = "照片 objectId（自动填入或手动填写）",
            enabled = !uploading,
            modifier = Modifier.fillMaxWidth()
        )
        error?.let {
            CxNotice(message = "选择/上传照片失败：$it", tone = SignColors.Danger)
        }
    }
}

/** 目标群聊设置：从群列表多选目标群聊（仅刷新选中的群聊）。 */
@Composable
private fun GroupScopeSection(
    chatIds: List<String>,
    uid: String,
    phone: String,
    accent: Color,
    onChange: (List<String>) -> Unit,
    onError: (String?) -> Unit
) {
    val scope = rememberCoroutineScope()
    suspend fun accountPickerClient(): CxClient {
        val st = runCatching { CxApp.instance.settings.getAccountState(phone) }.getOrNull()
        return if (st != null) CxApp.instance.accountClient(st.phone, st.cookiesJson)
        else CxClient(accountKey = phone)
    }
    var loading by remember { mutableStateOf(false) }
    var groups by remember { mutableStateOf<List<GroupBrief>>(emptyList()) }
    var showPicker by remember { mutableStateOf(false) }
    var namePrefs by remember { mutableStateOf(GroupListPrefs()) }

    // 目标群聊需要展示实际群聊名称：优先读取本账号已缓存的群名/备注；若还没有群名缓存，
    // 先从本次运行周期缓存恢复，仍缺失时在后台拉取一次群列表补全（不改变选择结果）。
    LaunchedEffect(phone, uid) {
        val settingsStore = CxApp.instance.settings
        val stored = settingsStore.getGroupListPrefs(phone)
        val cached = GroupRefreshSession.cachedGroups(phone)
        var merged = stored
        if (!cached.isNullOrEmpty()) {
            merged = GroupListOrder.normalize(cached, stored).prefs
            if (merged != stored) settingsStore.saveGroupListPrefs(phone, merged)
        }
        namePrefs = merged
        val missingNames = chatIds.any { merged.names[it].isNullOrBlank() }
        if (chatIds.isNotEmpty() && missingNames) {
            val res = runCatching { withContext(Dispatchers.IO) { accountPickerClient().listGroups(uid) } }
            res.onSuccess { fetched ->
                if (fetched.isNotEmpty()) {
                    groups = fetched
                    val latest = settingsStore.getGroupListPrefs(phone)
                    val mergedPrefs = GroupListOrder.normalize(fetched, latest).prefs
                    settingsStore.saveGroupListPrefs(phone, mergedPrefs)
                    namePrefs = mergedPrefs
                }
            }
        }
    }

    fun persistNamesFrom(fetched: List<GroupBrief>) {
        if (fetched.isEmpty()) return
        val nextNames = namePrefs.names + fetched.associate { it.chatId to it.name }
        val updated = namePrefs.copy(names = nextNames)
        namePrefs = updated
        val fetchedIds = fetched.map { it.chatId }.toSet()
        val phoneKey = phone
        scope.launch {
            val settingsStore = CxApp.instance.settings
            val latest = settingsStore.getGroupListPrefs(phoneKey)
            val merged = GroupListOrder.normalize(fetched, latest.copy(names = latest.names + nextNames.filterKeys { it in fetchedIds })).prefs
            // 保留尚未出现在本次拉取结果中的旧选择备注/名称，只补充本次拿到的群名
            val finalPrefs = merged.copy(
                remarks = latest.remarks,
                names = latest.names + fetched.associate { it.chatId to it.name }
            )
            settingsStore.saveGroupListPrefs(phoneKey, finalPrefs)
            namePrefs = finalPrefs
        }
    }

    SettingSectionCard(
        title = "目标群聊",
        subtitle = "仅刷新选中的群聊，不再遍历全部群；选择结果随当前设置一起保存",
        accent = accent,
        trailing = {
            CxChip(
                text = if (chatIds.isEmpty()) "未选择" else "${chatIds.size} 个群",
                color = if (chatIds.isEmpty()) SignColors.Warning else accent
            )
        }
    ) {
        if (chatIds.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = CxColors.Surface,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Text(
                    text = "已选群聊：${chatIds.map { groupDisplayName(it, namePrefs) }.joinToString("、")}",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = CxColors.TextSecondary,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        } else {
            Text(
                "尚未选择群聊：请至少选择一个目标群聊，否则无法开启自动签到。",
                fontSize = 11.sp,
                color = SignColors.Warning
            )
        }
        CxSecondaryButton(
            text = if (chatIds.isEmpty()) "从群列表选择目标群聊" else "调整已选群聊（${chatIds.size}）",
            loading = loading,
            enabled = !loading,
            onClick = {
                if (loading) return@CxSecondaryButton
                loading = true
                onError(null)
                scope.launch {
                    try {
                        val res = runCatching { withContext(Dispatchers.IO) { accountPickerClient().listGroups(uid) } }
                        res.onSuccess { fetched ->
                            groups = fetched
                            persistNamesFrom(fetched)
                            // 已选群聊可能来自已退出的群/旧账号，列表里不存在时既无法取消勾选又会虚增计数；
                            // 拉取成功后按当前群列表收敛一次选择，保证各处数量与实际勾选一致。
                            if (fetched.isNotEmpty()) {
                                val availableIds = fetched.map { it.chatId }.toSet()
                                val pruned = chatIds.filter { it in availableIds }.distinct()
                                if (pruned != chatIds) onChange(pruned)
                            }
                            showPicker = true
                        }.onFailure {
                            onError("拉取群列表失败：${it.message ?: "未知错误"}")
                        }
                    } finally {
                        loading = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            minHeight = 40.dp,
            borderColor = accent.copy(alpha = 0.45f),
            contentColor = accent
        )
    }

    if (showPicker) {
        GroupPickerDialog(
            groups = groups,
            loading = loading,
            selected = chatIds,
            remarks = namePrefs.remarks,
            onToggle = { chatId ->
                val next = if (chatId in chatIds) chatIds - chatId else chatIds + chatId
                onChange(next)
            },
            onDismiss = { showPicker = false }
        )
    }
}

/** 课程签到完整设置编辑器（默认与时间段独立设置共用）。 */
@Composable
internal fun CourseSettingsEditor(
    settings: CourseSignSettings,
    onChange: (CourseSignSettings) -> Unit,
    uid: String,
    phone: String,
    savedLocs: List<SavedLocation>,
    onDeleteSavedLocation: (SavedLocation) -> Unit,
    fallbackCourse: CourseSignSettings?,
    isGlobalDefault: Boolean
) {
    val accent = SignColors.Accent
    val ownLoc = settings.hasLocation
    val fbLoc = fallbackCourse?.takeIf { it.hasLocation }

    // 普通位置签到地点：本时段独立地点 > 默认地点
    val effLocLat: String
    val effLocLng: String
    val effLocText: String
    val locSource: String
    when {
        ownLoc -> {
            effLocLat = settings.locLat; effLocLng = settings.locLng; effLocText = settings.locText
            locSource = if (isGlobalDefault) "当前使用：默认课程位置" else "当前使用：本时间段独立地点"
        }
        fbLoc != null -> {
            effLocLat = fbLoc.locLat; effLocLng = fbLoc.locLng; effLocText = fbLoc.locText
            locSource = "未单独设置，回退默认地点"
        }
        else -> {
            effLocLat = ""; effLocLng = ""; effLocText = ""
            locSource = if (isGlobalDefault) "尚未设置默认地点" else "尚未设置（默认也未设置）"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IntervalSettingSection(
            intervalSec = settings.intervalSec,
            accent = accent,
            onChange = { onChange(settings.copy(intervalSec = it)) }
        )
        SettingSectionCard(title = "处理方式", accent = accent) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingSwitchRow(
                    title = "普通签到",
                    subtitle = "检测到进行中的普通课程签到自动提交",
                    checked = settings.autoNormal,
                    onCheckedChange = { onChange(settings.copy(autoNormal = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "位置签到",
                    subtitle = "使用下方“位置签到地点”自动提交",
                    checked = settings.autoLocation,
                    onCheckedChange = { onChange(settings.copy(autoLocation = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "拍照签到",
                    subtitle = "使用下方“拍照签到照片”自动提交",
                    checked = settings.autoPhoto,
                    onCheckedChange = { onChange(settings.copy(autoPhoto = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "成功后自动停止",
                    subtitle = "本时间段课程签到成功后只停止课程刷新（下一时间段恢复）",
                    checked = settings.stopOnSuccess,
                    onCheckedChange = { onChange(settings.copy(stopOnSuccess = it)) }
                )
                SectionDivider()
                Text(
                    "二维码签到、签到码签到、手势签到需要手动输入，自动签到不会处理这三种类型。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = CxColors.TextTertiary
                )
            }
        }
        LocationSettingSection(
            title = "位置签到地点",
            description = "位置签到（otherId=4）以及拍照签到的定位校验使用该地点。",
            fallbackNote = if (isGlobalDefault) {
                "保存默认地点后，所有选择“复用默认”的时间段都会使用它。"
            } else {
                "留空则回退默认地点；也可以点“已保存位置”快速填入。"
            },
            lat = settings.locLat,
            lng = settings.locLng,
            text = settings.locText,
            effectiveLat = effLocLat,
            effectiveLng = effLocLng,
            effectiveText = effLocText,
            effectiveSource = locSource,
            isOwn = ownLoc,
            accent = accent,
            savedLocs = savedLocs,
            onDeleteSavedLocation = onDeleteSavedLocation,
            onLocationChange = { newLat, newLng, newText ->
                onChange(settings.copy(locLat = newLat, locLng = newLng, locText = newText))
            },
            onClearLabel = if (isGlobalDefault) "清空地点" else "清空（回退默认）"
        )
        PhotoSettingSection(
            title = "拍照签到照片",
            subtitle = if (isGlobalDefault) {
                "课程拍照签到使用；可从图库选图并上传。未配置时，拍照签到将需手动处理。"
            } else {
                "课程拍照签到使用；可从图库选图并上传。未单独设置时回退默认课程照片。"
            },
            ownObjectId = settings.photoObjectId,
            ownLocalPath = settings.photoLocalPath,
            fallbackObjectId = fallbackCourse?.photoObjectId.orEmpty(),
            fallbackLocalPath = fallbackCourse?.photoLocalPath.orEmpty(),
            fallbackLabel = "未单独设置，回退默认课程照片",
            ownLabel = if (isGlobalDefault) "默认课程照片（已就绪）" else "本时间段独立照片（仅本时间段使用）",
            accent = accent,
            uid = uid,
            phone = phone,
            photoPrefix = "course_photo",
            onChange = { objectId, localPath ->
                onChange(settings.copy(photoObjectId = objectId, photoLocalPath = localPath))
            }
        )
        Spacer(Modifier.height(2.dp))
        SettingSectionTitle("签退策略", accent)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = CxColors.SurfaceAlt,
            border = BorderStroke(1.dp, CxColors.Border)
        ) {
            Text(
                "自动化签到时间段内识别到签退会立即按本策略执行；可选签退时间段仅在所选日期当天额外轮询。" +
                    "“成功后自动停止”只停止主签到刷新，签退失败后按间隔至多再尝试一次。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = CxColors.TextTertiary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
        val coursePhotoIdForSignOut = if (settings.hasPhoto) settings.photoObjectId else fallbackCourse?.photoObjectId.orEmpty()
        val coursePhotoPathForSignOut = if (settings.hasPhoto) settings.photoLocalPath else fallbackCourse?.photoLocalPath.orEmpty()
        SignOutPolicyEditor(
            policy = settings.signOutPolicy,
            onChange = { onChange(settings.copy(signOutPolicy = it)) },
            courseFallbackLoc = Triple(effLocLat, effLocLng, effLocText),
            courseFallbackPhotoId = coursePhotoIdForSignOut,
            courseFallbackPhotoPath = coursePhotoPathForSignOut,
            uid = uid,
            phone = phone,
            savedLocs = savedLocs,
            onDeleteSavedLocation = onDeleteSavedLocation,
            isGlobalDefault = isGlobalDefault,
            accent = accent
        )
    }
}

@Composable
private fun SignOutWindowsSection(
    windows: List<SignOutWindow>,
    accent: Color,
    onChange: (List<SignOutWindow>) -> Unit
) {
    var showAdd by remember { mutableStateOf(false) }
    val overlap = SignOutSchedule.findOverlap(windows)
    val hasMissingDate = windows.any { !it.hasValidDate }
    SettingSectionCard(
        title = "签退时间段（可选）",
        subtitle = "不是必填项：识别到签退会立即按策略执行；若填写，仅在所选日期当天额外轮询。",
        accent = accent,
        trailing = { CxTextButton(text = "添加时间段", onClick = { showAdd = true }, color = accent) }
    ) {
        if (windows.isEmpty()) {
            CxNotice(
                message = "未设置签退时间段（可选）：自动化签到时间段内识别到签退活动后会立即按当前时间段签退策略执行",
                tone = SignColors.Info
            )
        } else if (hasMissingDate) {
            CxNotice(
                message = "存在未设置生效日期的旧签退时间段，请删除后重新添加",
                tone = SignColors.Warning
            )
        }
        if (windows.isNotEmpty()) {
            windows.forEachIndexed { index, w ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = CxColors.Surface,
                    border = BorderStroke(1.dp, CxColors.Border)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "签退时间段 ${index + 1}：${if (w.hasValidDate) "${w.date}（仅当天） ${w.rangeText}" else "未设置生效日期 ${w.rangeText}"}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (w.hasValidDate) CxColors.TextPrimary else SignColors.Warning
                            )
                            CxDotText(
                                text = buildString {
                                    if (w.hasValidDate) append("仅在 ${w.date} 当天生效，不会每天重复")
                                    else append("缺少生效日期，请删除后重新添加")
                                    if (w.endMinute in 0 until w.startMinute) append(" · 结束早于开始，按跨午夜到次日处理")
                                },
                                fontSize = 11.sp,
                                color = CxColors.TextTertiary,
                                chipFontSize = 10.sp
                            )
                        }
                        CxTextButton(
                            text = "删除",
                            onClick = { onChange(windows.filterNot { it.id == w.id }) },
                            color = SignColors.Danger
                        )
                    }
                }
            }
        }
        overlap?.let { (a, b) ->
            CxNotice(
                message = "签退时间段存在重叠：${a.dateRangeText} 与 ${b.dateRangeText} 重叠，请删除或调整后再保存",
                tone = SignColors.Danger
            )
        }
    }

    if (showAdd) {
        var selectedDate by remember { mutableStateOf(LocalDate.now()) }
        var startMinute by remember { mutableStateOf(11 * 60 + 30) }
        var endMinute by remember { mutableStateOf(12 * 60) }
        val selectedDateText = selectedDate.toString()
        val conflict = if (startMinute == endMinute) null else {
            SignOutSchedule.findOverlap(
                windows + SignOutWindow(
                    id = "candidate",
                    startMinute = startMinute,
                    endMinute = endMinute,
                    date = selectedDateText
                )
            )
        }
        CxCompactDialog(
            title = "添加签退时间段",
            subtitle = "仅所选日期当天生效，不会每天重复",
            icon = Icons.Filled.Schedule,
            accent = SignColors.Accent,
            onDismiss = { showAdd = false },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CxSecondaryButton(
                        text = "取消",
                        onClick = { showAdd = false },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                    CxPrimaryButton(
                        text = "添加",
                        enabled = startMinute != endMinute && conflict == null,
                        onClick = {
                            if (startMinute == endMinute || conflict != null) return@CxPrimaryButton
                            onChange(windows + SignOutWindow(
                                id = System.nanoTime().toString(),
                                startMinute = startMinute,
                                endMinute = endMinute,
                                date = selectedDateText
                            ))
                            showAdd = false
                        },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "生效日期（仅该日期当天生效，不会每天重复）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextPrimary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CxTextButton(
                        text = "前一天",
                        onClick = { selectedDate = selectedDate.minusDays(1) }
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = selectedDateText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Text(
                            text = if (selectedDate == LocalDate.now()) "今天（当天生效）" else "仅 ${selectedDateText} 当天生效",
                            fontSize = 10.sp,
                            color = CxColors.TextTertiary
                        )
                    }
                    CxTextButton(
                        text = "后一天",
                        onClick = { selectedDate = selectedDate.plusDays(1) }
                    )
                }
                TimeRangeEditor(
                    startMinute = startMinute,
                    endMinute = endMinute,
                    onChangeStart = { startMinute = it },
                    onChangeEnd = { endMinute = it }
                )
                if (startMinute == endMinute) {
                    CxNotice(message = "签退时间段开始与结束时间不能相同", tone = SignColors.Warning)
                } else if (conflict != null) {
                    CxNotice(
                        message = "与已有效签退时间段 ${conflict.first.dateRangeText} 重叠，请调整时间或日期",
                        tone = SignColors.Warning
                    )
                }
            }
        }
    }
}

@Composable
private fun SignOutPolicyEditor(
    policy: SignOutPolicy,
    onChange: (SignOutPolicy) -> Unit,
    courseFallbackLoc: Triple<String, String, String>,
    courseFallbackPhotoId: String,
    courseFallbackPhotoPath: String,
    uid: String,
    phone: String,
    savedLocs: List<SavedLocation>,
    onDeleteSavedLocation: (SavedLocation) -> Unit,
    isGlobalDefault: Boolean,
    accent: Color
) {
    val ownLoc = policy.hasLocation
    val courseLocValid = locValid(courseFallbackLoc.first, courseFallbackLoc.second)
    val effLocLat: String
    val effLocLng: String
    val effLocText: String
    val locSource: String
    when {
        ownLoc -> {
            effLocLat = policy.locLat; effLocLng = policy.locLng; effLocText = policy.locText
            locSource = if (isGlobalDefault) "当前使用：默认签退位置" else "当前使用：本时间段签退独立地点"
        }
        courseLocValid -> {
            effLocLat = courseFallbackLoc.first
            effLocLng = courseFallbackLoc.second
            effLocText = courseFallbackLoc.third
            locSource = "未单独设置，回退课程签到地点"
        }
        else -> {
            effLocLat = ""; effLocLng = ""; effLocText = ""
            locSource = "尚未设置签退地点（课程签到地点也未设置）"
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IntervalSettingSection(
            intervalSec = policy.intervalSec,
            accent = accent,
            onChange = { onChange(policy.copy(intervalSec = it)) },
            title = "签退刷新间隔",
            note = "签退策略独立计时：自动化签到时间段内识别到签退活动会立即执行；每次签退刷新后额外等待 1~15 秒随机延迟再等待该刷新间隔，不影响主签到刷新"
        )
        SignOutWindowsSection(
            windows = policy.windows,
            accent = accent,
            onChange = { onChange(policy.copy(windows = it)) }
        )
        SettingSectionCard(title = "签退处理方式", accent = accent) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingSwitchRow(
                    title = "普通签退",
                    subtitle = "检测到进行中的普通签退自动提交",
                    checked = policy.autoNormal,
                    onCheckedChange = { onChange(policy.copy(autoNormal = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "位置签退",
                    subtitle = "使用下方“签退位置签到地点”自动提交",
                    checked = policy.autoLocation,
                    onCheckedChange = { onChange(policy.copy(autoLocation = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "拍照签退",
                    subtitle = "使用下方“签退拍照签到照片”自动提交",
                    checked = policy.autoPhoto,
                    onCheckedChange = { onChange(policy.copy(autoPhoto = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "签退完成后自动关闭",
                    subtitle = if (policy.closeOnSuccess) {
                        "本时间段内成功完成一次签退后，自动关闭本时间段的签退策略，不再继续轮询签退；下一时间段自动恢复"
                    } else {
                        "未开启：签退成功后本时间段仍按签退策略继续轮询待签退活动"
                    },
                    checked = policy.closeOnSuccess,
                    onCheckedChange = { onChange(policy.copy(closeOnSuccess = it)) }
                )
                SectionDivider()
                Text(
                    "二维码签退、签退码、手势签退需要手动输入，签退策略不会自动处理这三种类型。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = CxColors.TextTertiary
                )
            }
        }
        LocationSettingSection(
            title = "签退位置签到地点",
            description = "签退位置签到时使用该地点；未单独设置时回退对应课程签到地点。",
            fallbackNote = if (isGlobalDefault) {
                "默认签退地点会用于所有复用默认设置的时间段。"
            } else {
                "留空则回退本时间段课程签到地点（未单独设置时再回退默认课程地点）。"
            },
            lat = policy.locLat,
            lng = policy.locLng,
            text = policy.locText,
            effectiveLat = effLocLat,
            effectiveLng = effLocLng,
            effectiveText = effLocText,
            effectiveSource = locSource,
            isOwn = ownLoc,
            accent = accent,
            savedLocs = savedLocs,
            onDeleteSavedLocation = onDeleteSavedLocation,
            onLocationChange = { newLat, newLng, newText ->
                onChange(policy.copy(locLat = newLat, locLng = newLng, locText = newText))
            },
            onClearLabel = if (isGlobalDefault) "清空签退地点" else "清空（回退课程地点）"
        )
        PhotoSettingSection(
            title = "签退拍照签到照片",
            subtitle = "签退拍照签到使用；可从图库选图并上传。未单独设置时回退课程签到照片。",
            ownObjectId = policy.photoObjectId,
            ownLocalPath = policy.photoLocalPath,
            fallbackObjectId = courseFallbackPhotoId,
            fallbackLocalPath = courseFallbackPhotoPath,
            fallbackLabel = "未单独设置，回退课程签到照片",
            ownLabel = if (isGlobalDefault) "默认签退照片（已就绪）" else "本时间段签退独立照片（仅本时间段使用）",
            accent = accent,
            uid = uid,
            phone = phone,
            photoPrefix = "signout_photo",
            onChange = { objectId, localPath ->
                onChange(policy.copy(photoObjectId = objectId, photoLocalPath = localPath))
            }
        )
    }
}

/** 群聊签到完整设置编辑器（默认与时间段独立设置共用）。 */
@Composable
internal fun GroupSettingsEditor(
    settings: GroupSignSettings,
    onChange: (GroupSignSettings) -> Unit,
    uid: String,
    phone: String,
    savedLocs: List<SavedLocation>,
    onDeleteSavedLocation: (SavedLocation) -> Unit,
    fallbackGroup: GroupSignSettings?,
    courseLocationFallback: Triple<String, String, String>?,
    isGlobalDefault: Boolean,
    onError: (String?) -> Unit
) {
    val accent = SignColors.Teal
    val ownLoc = settings.hasLocation
    val fbLoc = fallbackGroup?.takeIf { it.hasLocation }
    val courseFb = courseLocationFallback?.takeIf { locValid(it.first, it.second) }

    val effLocLat: String
    val effLocLng: String
    val effLocText: String
    val locSource: String
    when {
        ownLoc -> {
            effLocLat = settings.locLat; effLocLng = settings.locLng; effLocText = settings.locText
            locSource = if (isGlobalDefault) "当前使用：默认群地点" else "当前使用：本时间段独立群地点"
        }
        fbLoc != null -> {
            effLocLat = fbLoc.locLat; effLocLng = fbLoc.locLng; effLocText = fbLoc.locText
            locSource = "未单独设置，回退默认群地点"
        }
        courseFb != null -> {
            effLocLat = courseFb.first; effLocLng = courseFb.second; effLocText = courseFb.third
            locSource = "未单独设置，回退课程位置签到地点"
        }
        else -> {
            effLocLat = ""; effLocLng = ""; effLocText = ""
            locSource = "尚未设置"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IntervalSettingSection(
            intervalSec = settings.intervalSec,
            accent = accent,
            onChange = { onChange(settings.copy(intervalSec = it)) }
        )
        SettingSectionCard(title = "处理方式", accent = accent) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingSwitchRow(
                    title = "普通群签",
                    subtitle = "检测到进行中的普通群聊签到自动提交",
                    checked = settings.autoNormal,
                    onCheckedChange = { onChange(settings.copy(autoNormal = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "位置群签",
                    subtitle = "使用下方“群位置签到地点”自动提交",
                    checked = settings.autoLocation,
                    onCheckedChange = { onChange(settings.copy(autoLocation = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "拍照群签",
                    subtitle = "使用下方“群聊拍照签到照片”自动提交；照片可提前从图库准备",
                    checked = settings.autoPhoto,
                    onCheckedChange = { onChange(settings.copy(autoPhoto = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "课程群签到卡片",
                    subtitle = "课程群里发现的签到卡片也交给本时间段课程签到设置处理",
                    checked = settings.autoCourseCard,
                    onCheckedChange = { onChange(settings.copy(autoCourseCard = it)) }
                )
                SectionDivider()
                SettingSwitchRow(
                    title = "成功后自动停止",
                    subtitle = "本时间段群聊签到成功后只停止群聊刷新（下一时间段恢复）",
                    checked = settings.stopOnSuccess,
                    onCheckedChange = { onChange(settings.copy(stopOnSuccess = it)) }
                )
            }
        }
        GroupScopeSection(
            chatIds = settings.chatIds,
            uid = uid,
            phone = phone,
            accent = accent,
            onChange = { ids -> onChange(settings.copy(allGroups = false, chatIds = ids)) },
            onError = onError
        )
        LocationSettingSection(
            title = "群位置签到地点",
            description = "群聊位置签到（含群活动卡片位置签到）使用该地点。",
            fallbackNote = if (isGlobalDefault) {
                "未设置群地点时回退到默认课程位置签到地点。"
            } else {
                "留空则优先回退默认群地点，再回退课程位置签到地点。"
            },
            lat = settings.locLat,
            lng = settings.locLng,
            text = settings.locText,
            effectiveLat = effLocLat,
            effectiveLng = effLocLng,
            effectiveText = effLocText,
            effectiveSource = locSource,
            isOwn = ownLoc,
            accent = accent,
            savedLocs = savedLocs,
            onDeleteSavedLocation = onDeleteSavedLocation,
            onLocationChange = { newLat, newLng, newText ->
                onChange(settings.copy(locLat = newLat, locLng = newLng, locText = newText))
            },
            onClearLabel = if (isGlobalDefault) "清空群地点" else "清空（回退默认）"
        )
        PhotoSettingSection(
            title = "群聊拍照签到照片",
            subtitle = "群聊拍照签到使用；可从图库选图并上传，群签弹窗与群活动卡片也会复用这张照片。" +
                if (isGlobalDefault) "未配置时，拍照群签将需手动处理。" else "未单独设置时回退默认群聊照片。",
            ownObjectId = settings.photoObjectId,
            ownLocalPath = settings.photoLocalPath,
            fallbackObjectId = fallbackGroup?.photoObjectId.orEmpty(),
            fallbackLocalPath = fallbackGroup?.photoLocalPath.orEmpty(),
            fallbackLabel = "未单独设置，回退默认群聊照片",
            ownLabel = if (isGlobalDefault) "默认群聊照片（已就绪）" else "本时间段独立照片（仅本时间段使用）",
            accent = accent,
            uid = uid,
            phone = phone,
            photoPrefix = "group_photo",
            onChange = { objectId, localPath ->
                onChange(settings.copy(photoObjectId = objectId, photoLocalPath = localPath))
            }
        )
    }
}

// ---------------------------------------------------------------------------
// 只读摘要（复用默认时展示；也用于“基础”页预览已选地点与照片）
// ---------------------------------------------------------------------------

private fun courseMethodSummary(settings: CourseSignSettings): String {
    val list = buildList {
        if (settings.autoNormal) add("普通")
        if (settings.autoLocation) add("位置")
        if (settings.autoPhoto) add("拍照")
    }
    val auto = if (list.isEmpty()) "全部关闭" else list.joinToString("、") + if (settings.stopOnSuccess) " · 成功后停止" else ""
    return "$auto · 二维码/签到码/手势需手动"
}

private fun groupMethodSummary(settings: GroupSignSettings): String {
    val list = buildList {
        if (settings.autoNormal) add("普通群签")
        if (settings.autoLocation) add("位置群签")
        if (settings.autoPhoto) add("拍照群签")
        if (settings.autoCourseCard) add("课程群卡片")
    }
    return if (list.isEmpty()) "全部关闭" else list.joinToString("、") + if (settings.stopOnSuccess) " · 成功后停止" else ""
}

internal fun signOutMethodSummary(policy: SignOutPolicy): String {
    val list = buildList {
        if (policy.autoNormal) add("普通")
        if (policy.autoLocation) add("位置")
        if (policy.autoPhoto) add("拍照")
    }
    return (if (list.isEmpty()) "全部关闭" else list.joinToString("、")) +
        (if (policy.closeOnSuccess) " · 成功后自动关闭" else "") + " · 二维码/签退码/手势需手动"
}

internal fun signOutWindowsSummary(policy: SignOutPolicy): String =
    if (policy.windows.isEmpty()) "未设置（可选）"
    else policy.windows.joinToString("、") {
        "${it.date.trim().ifEmpty { "未设置日期" }} ${it.rangeText}"
    }

@Composable
private fun SummaryKv(label: String, value: String, valueColor: Color = CxColors.TextPrimary) {
    Row(verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 11.sp, color = CxColors.TextTertiary, modifier = Modifier.width(84.dp))
        Spacer(Modifier.width(6.dp))
        CxDotText(
            text = value,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = valueColor,
            chipFontSize = 10.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SummaryPhotoRow(
    label: String,
    objectId: String,
    localPath: String,
    fallbackName: String
) {
    val available = objectId.isNotBlank()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 11.sp, color = CxColors.TextTertiary, modifier = Modifier.width(84.dp))
        Spacer(Modifier.width(6.dp))
        SignPhotoThumb(localPath = localPath, size = 40.dp, corner = 8.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = when {
                objectId.isNotBlank() -> "$fallbackName（已就绪）"
                else -> "未选照片（拍照签到将需手动处理）"
            },
            fontSize = 12.sp,
            color = if (available) CxColors.TextPrimary else SignColors.Warning,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ReadOnlyCourseSummary(settings: CourseSignSettings) {
    val policy = settings.signOutPolicy
    val soLocationText = if (policy.hasLocation) {
        locDisplay(policy.locLat, policy.locLng, policy.locText)
    } else if (settings.hasLocation) {
        locDisplay(settings.locLat, settings.locLng, settings.locText) + "（回退课程位置）"
    } else "未设置"
    val soLocationOk = policy.hasLocation || settings.hasLocation
    val soPhotoId = if (policy.hasPhoto) policy.photoObjectId else settings.photoObjectId
    val soPhotoPath = if (policy.hasPhoto) policy.photoLocalPath else settings.photoLocalPath
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SummaryKv("刷新间隔", "${formatInterval(settings.intervalSec)} + 随机 1~15 秒", SignColors.Accent)
            SummaryKv("处理方式", courseMethodSummary(settings))
            SummaryKv(
                "位置签到地点",
                locDisplay(settings.locLat, settings.locLng, settings.locText),
                if (settings.hasLocation) CxColors.TextPrimary else SignColors.Warning
            )
            SummaryPhotoRow("拍照签到照片", settings.photoObjectId, settings.photoLocalPath, "默认课程照片")
            CxHairline()
            SummaryKv(
                "签退时间段",
                signOutWindowsSummary(policy),
                if (policy.windows.isEmpty()) CxColors.TextSecondary else CxColors.TextPrimary
            )
            SummaryKv("签退刷新间隔", "${formatInterval(policy.intervalSec)} + 随机 1~15 秒", SignColors.Accent)
            SummaryKv("签退处理方式", signOutMethodSummary(policy))
            SummaryKv("签退位置地点", soLocationText, if (soLocationOk) CxColors.TextPrimary else SignColors.Warning)
            SummaryPhotoRow("签退拍照照片", soPhotoId, soPhotoPath, "课程签退照片")
        }
    }
}

@Composable
private fun ReadOnlyGroupSummary(
    settings: GroupSignSettings,
    courseFallbackLoc: Triple<String, String, String>
) {
    val locText = when {
        settings.hasLocation -> locDisplay(settings.locLat, settings.locLng, settings.locText)
        locValid(courseFallbackLoc.first, courseFallbackLoc.second) ->
            locDisplay(courseFallbackLoc.first, courseFallbackLoc.second, courseFallbackLoc.third) + "（回退课程位置）"
        else -> "未设置"
    }
    val locOk = settings.hasLocation || locValid(courseFallbackLoc.first, courseFallbackLoc.second)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SummaryKv("刷新间隔", "${formatInterval(settings.intervalSec)} + 随机 1~15 秒", SignColors.Teal)
            SummaryKv("处理方式", groupMethodSummary(settings))
            SummaryKv(
                "目标群聊",
                if (settings.chatIds.isEmpty()) "尚未选择目标群聊" else "已选 ${settings.chatIds.size} 个群",
                if (settings.chatIds.isNotEmpty()) CxColors.TextPrimary else SignColors.Warning
            )
            SummaryKv("群位置签到地点", locText, if (locOk) CxColors.TextPrimary else SignColors.Warning)
            SummaryPhotoRow("群拍照签到照片", settings.photoObjectId, settings.photoLocalPath, "默认群聊照片")
        }
    }
}

// ---------------------------------------------------------------------------
// 时间段编辑弹窗
// ---------------------------------------------------------------------------

@Composable
private fun EditorDialogShell(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    icon: ImageVector? = null,
    accent: Color = SignColors.Accent,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.90f),
            shape = RoundedCornerShape(24.dp),
            color = CxColors.Surface,
            border = BorderStroke(1.dp, CxColors.BorderStrong.copy(alpha = 0.72f))
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 14.dp, top = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SignDialogHeader(
                        title = title,
                        subtitle = subtitle.ifBlank { null },
                        accent = accent,
                        icon = icon,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    CxDialogCloseButton(onClick = onDismiss)
                }
                CxHairline()
                content()
            }
        }
    }
}

@Composable
private fun SlotOverviewBlock(
    prefix: String,
    modeLabel: String,
    accent: Color,
    locationText: String,
    locationValid: Boolean,
    photoPath: String,
    photoLabel: String,
    photoReady: Boolean,
    extra: String?
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(prefix, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = accent)
                Spacer(Modifier.width(6.dp))
                CxChip(text = modeLabel, color = accent)
                Spacer(Modifier.weight(1f))
                if (!extra.isNullOrBlank()) {
                    Text(extra, fontSize = 11.sp, color = CxColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.LocationOn,
                    contentDescription = null,
                    tint = if (locationValid) accent else CxColors.TextTertiary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(7.dp))
                Column(Modifier.weight(1f)) {
                    Text("已选地点", fontSize = 10.sp, color = CxColors.TextTertiary)
                    Text(
                        text = locationText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (locationValid) CxColors.TextPrimary else SignColors.Warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SignPhotoThumb(localPath = photoPath, size = 46.dp, corner = 8.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("已选照片", fontSize = 10.sp, color = CxColors.TextTertiary)
                    Text(
                        text = photoLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (photoReady) CxColors.TextPrimary else SignColors.Warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeRangeEditor(
    startMinute: Int,
    endMinute: Int,
    onChangeStart: (Int) -> Unit,
    onChangeEnd: (Int) -> Unit
) {
    val hours = remember { (0..23).toList() }
    val minutes = remember { (0..59).toList() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            TimeWheelPanel(
                label = "开始时间",
                hour = startMinute / 60,
                minute = startMinute % 60,
                hours = hours,
                minutes = minutes,
                accent = SignColors.Accent,
                onChange = onChangeStart,
                modifier = Modifier.weight(1f)
            )
            TimeWheelPanel(
                label = "结束时间",
                hour = endMinute / 60,
                minute = endMinute % 60,
                hours = hours,
                minutes = minutes,
                accent = SignColors.Teal,
                onChange = onChangeEnd,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = when {
                startMinute == endMinute -> "开始与结束时间相同：此时间段不会生效，请调整时间"
                endMinute < startMinute ->
                    "结束时间早于开始时间：按跨午夜到次日 ${AutoSignSchedule.formatMinute(endMinute)} 处理"
                else ->
                    "在 ${AutoSignSchedule.formatMinute(startMinute)} - ${AutoSignSchedule.formatMinute(endMinute)} 内按下方课程/群聊设置自动运行"
            },
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = if (startMinute == endMinute) SignColors.Warning else CxColors.TextTertiary
        )
    }
}

@Composable
private fun TimeWheelPanel(
    label: String,
    hour: Int,
    minute: Int,
    hours: List<Int>,
    minutes: List<Int>,
    accent: Color,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                WheelPicker(hours, hour, itemHeight = 30.dp, wheelWidth = 44.dp) { h ->
                    onChange(h * 60 + minute)
                }
                Text(
                    ":",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
                WheelPicker(minutes, minute, itemHeight = 30.dp, wheelWidth = 44.dp) { m ->
                    onChange(hour * 60 + m)
                }
            }
        }
    }
}

private data class SlotSaveCheck(
    val candidate: AutoSignSlot?,
    val errorMessage: String?,
    val errorTab: Int
)

@Composable
internal fun SlotEditorDialog(
    day: Int,
    existing: AutoSignSlot?,
    config: AutoSignConfig,
    accountState: AccountState,
    savedLocs: List<SavedLocation>,
    onDeleteSavedLocation: (SavedLocation) -> Unit,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (AutoSignSlot) -> Unit
) {
    val editorKey = existing?.id ?: "new-$day"
    var startMinute by remember(editorKey) { mutableStateOf(existing?.startMinute ?: (8 * 60)) }
    var endMinute by remember(editorKey) { mutableStateOf(existing?.endMinute ?: (9 * 60)) }
    var courseEnabled by remember(editorKey) { mutableStateOf(existing?.courseActive ?: true) }
    var groupEnabled by remember(editorKey) { mutableStateOf(existing?.groupActive ?: true) }
    var courseCustom by remember(editorKey) { mutableStateOf(existing?.courseSettings != null) }
    var groupCustom by remember(editorKey) { mutableStateOf(existing?.groupSettings != null) }
    var courseDraft by remember(editorKey) { mutableStateOf(existing?.courseSettings ?: config.defaultCourse) }
    var groupDraft by remember(editorKey) { mutableStateOf(existing?.groupSettings ?: config.defaultGroup) }
    var tab by remember(editorKey) { mutableStateOf(0) }
    var error by remember(editorKey) { mutableStateOf<String?>(null) }
    var editorError by remember(editorKey) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(editorKey) { mutableStateOf(false) }

    val title = if (existing == null) "添加时间段 · ${AutoSignSchedule.dayName(day)}" else "编辑时间段 · ${AutoSignSchedule.dayName(day)}"
    val subtitle = "可独立设置，也可复用默认设置"
    val scrollState = rememberScrollState()
    LaunchedEffect(tab) { scrollState.scrollTo(0) }

    fun evaluateDraft(): SlotSaveCheck {
        if (startMinute == endMinute) {
            return SlotSaveCheck(null, "开始时间和结束时间不能相同", 0)
        }
        var finalCourse: CourseSignSettings? = null
        var finalGroup: GroupSignSettings? = null
        if (courseCustom) {
            val (validated, err) = courseDraft.validated()
            if (validated == null) {
                if (courseEnabled) return SlotSaveCheck(null, err, 1)
                finalCourse = courseDraft.normalized()
            } else finalCourse = validated
        }
        if (groupCustom) {
            val (validated, err) = groupDraft.validated()
            if (validated == null) {
                if (groupEnabled) return SlotSaveCheck(null, err, 2)
                finalGroup = groupDraft.normalized()
            } else finalGroup = validated
        }
        if (courseEnabled) {
            val effectivePolicy = if (courseCustom) {
                (finalCourse ?: courseDraft.normalized()).signOutPolicy
            } else {
                config.defaultCourse.signOutPolicy
            }
            val (_, soErr) = effectivePolicy.normalized().validated()
            if (soErr != null) {
                val msg = if (courseCustom) soErr else "默认课程设置的$soErr，请先在「默认设置」中修正签退策略，或切换为「本时间段单独设置」"
                return SlotSaveCheck(null, msg, 1)
            }
        }
        val base = existing ?: AutoSignSlot(day = day, startMinute = startMinute, endMinute = endMinute)
        val candidate = base.copy(
            day = day,
            startMinute = startMinute,
            endMinute = endMinute,
            enabled = courseEnabled || groupEnabled,
            courseEnabled = courseEnabled,
            groupEnabled = groupEnabled,
            courseSettings = if (courseCustom) finalCourse else null,
            groupSettings = if (groupCustom) finalGroup else null
        )
        val conflict = AutoSignSchedule.overlapConflict(config, candidate, excludeId = existing?.id)
        if (conflict != null) {
            return SlotSaveCheck(null, "时间段重叠：${AutoSignSchedule.overlapMessage(conflict)}", 0)
        }
        return SlotSaveCheck(candidate, null, 0)
    }

    val draftCheck = evaluateDraft()
    LaunchedEffect(draftCheck.candidate != null) {
        if (draftCheck.candidate != null) error = null
    }

    fun save() {
        val check = evaluateDraft()
        if (check.candidate == null) {
            error = check.errorMessage
            tab = check.errorTab
            return
        }
        error = null
        onSave(check.candidate)
    }

    EditorDialogShell(
        title = title,
        subtitle = subtitle,
        onDismiss = onDismiss,
        icon = Icons.Filled.Schedule,
        accent = SignColors.Accent
    ) {
        Spacer(Modifier.height(12.dp))
        AutoEditorTabs(
            tabs = listOf("基础", "课程签到", "群聊签到"),
            selected = tab,
            onSelect = { tab = it; error = null; editorError = null },
            accent = when (tab) {
                1 -> SignColors.Accent
                2 -> SignColors.Teal
                else -> SignColors.Accent
            }
        )
        Spacer(Modifier.height(10.dp))
        CxHairline()
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (tab) {
                0 -> {
                    SettingSectionTitle("时间段", SignColors.Accent)
                    TimeRangeEditor(
                        startMinute = startMinute,
                        endMinute = endMinute,
                        onChangeStart = { startMinute = it },
                        onChangeEnd = { endMinute = it }
                    )
                    val overlapPreview = if (startMinute != endMinute && (courseEnabled || groupEnabled)) {
                        AutoSignSchedule.overlapConflict(
                            config = config,
                            candidate = AutoSignSlot(
                                day = day,
                                startMinute = startMinute,
                                endMinute = endMinute,
                                enabled = true
                            ),
                            excludeId = existing?.id
                        )
                    } else null
                    if (overlapPreview != null) {
                        CxNotice(
                            message = "时间段重叠：${AutoSignSchedule.overlapMessage(overlapPreview)}",
                            tone = SignColors.Warning
                        )
                    }
                    SettingSectionCard(title = "本时间段签到开关", accent = SignColors.Accent) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SettingSwitchRow(
                                title = "课程签到",
                                subtitle = if (courseEnabled) "本时间段参与课程自动签到" else "本时间段不参与课程自动签到",
                                checked = courseEnabled,
                                onCheckedChange = { courseEnabled = it }
                            )
                            SectionDivider()
                            SettingSwitchRow(
                                title = "群聊签到",
                                subtitle = if (groupEnabled) "本时间段参与群聊自动签到" else "本时间段不参与群聊自动签到",
                                checked = groupEnabled,
                                onCheckedChange = { groupEnabled = it }
                            )
                            if (!courseEnabled && !groupEnabled) {
                                SectionDivider()
                                Text(
                                    "两项都关闭时该时间段不会参与自动刷新；仍会保留在每周计划中，方便随时重新开启。",
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = SignColors.Warning
                                )
                            }
                        }
                    }
                    val courseLocPreview = if (courseCustom && courseDraft.hasLocation) {
                        Triple(courseDraft.locLat, courseDraft.locLng, courseDraft.locText)
                    } else {
                        Triple(config.defaultCourse.locLat, config.defaultCourse.locLng, config.defaultCourse.locText)
                    }
                    val coursePhotoIdPreview = if (courseCustom && courseDraft.hasPhoto) courseDraft.photoObjectId else config.defaultCourse.photoObjectId
                    val coursePhotoPathPreview = if (courseCustom && courseDraft.hasPhoto) courseDraft.photoLocalPath else config.defaultCourse.photoLocalPath
                    val groupLocPreview = when {
                        groupCustom && groupDraft.hasLocation -> Triple(groupDraft.locLat, groupDraft.locLng, groupDraft.locText)
                        config.defaultGroup.hasLocation -> Triple(config.defaultGroup.locLat, config.defaultGroup.locLng, config.defaultGroup.locText)
                        else -> courseLocPreview
                    }
                    val groupPhotoIdPreview = if (groupCustom && groupDraft.hasPhoto) groupDraft.photoObjectId else config.defaultGroup.photoObjectId
                    val groupPhotoPathPreview = if (groupCustom && groupDraft.hasPhoto) groupDraft.photoLocalPath else config.defaultGroup.photoLocalPath
                    val groupIdsPreview = if (groupCustom) groupDraft.chatIds else config.defaultGroup.chatIds

                    SettingSectionTitle("本时间段已选地点与照片", SignColors.Accent)
                    SlotOverviewBlock(
                        prefix = "课程",
                        modeLabel = if (courseCustom) "独立设置" else "复用默认",
                        accent = SignColors.Accent,
                        locationText = locDisplay(courseLocPreview.first, courseLocPreview.second, courseLocPreview.third),
                        locationValid = locValid(courseLocPreview.first, courseLocPreview.second),
                        photoPath = coursePhotoPathPreview,
                        photoLabel = when {
                            coursePhotoIdPreview.isNotBlank() -> if (courseCustom && courseDraft.hasPhoto) "本时段独立照片" else "默认课程照片"
                            else -> "未选照片"
                        },
                        photoReady = coursePhotoIdPreview.isNotBlank(),
                        extra = if (courseEnabled) null else "课程签到未开启"
                    )
                    val courseSignOutPreview = if (courseCustom) courseDraft.signOutPolicy else config.defaultCourse.signOutPolicy
                    CxDotText(
                        text = "课程签退策略：" + signOutWindowsSummary(courseSignOutPreview) +
                            " · 每 ${formatInterval(courseSignOutPreview.intervalSec)} · " +
                            signOutMethodSummary(courseSignOutPreview),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = CxColors.TextSecondary,
                        chipFontSize = 10.sp
                    )
                    SlotOverviewBlock(
                        prefix = "群聊",
                        modeLabel = if (groupCustom) "独立设置" else "复用默认",
                        accent = SignColors.Teal,
                        locationText = locDisplay(groupLocPreview.first, groupLocPreview.second, groupLocPreview.third),
                        locationValid = locValid(groupLocPreview.first, groupLocPreview.second),
                        photoPath = groupPhotoPathPreview,
                        photoLabel = when {
                            groupPhotoIdPreview.isNotBlank() -> if (groupCustom && groupDraft.hasPhoto) "本时段独立照片" else "默认群聊照片"
                            else -> "未选照片"
                        },
                        photoReady = groupPhotoIdPreview.isNotBlank(),
                        extra = if (groupEnabled) {
                            if (groupIdsPreview.isEmpty()) "尚未选择目标群聊" else "已选 ${groupIdsPreview.size} 个群"
                        } else "群聊签到未开启"
                    )
                    Text(
                        "点击上方「课程签到」「群聊签到」标签，可分别选择复用默认或本时间段单独设置，并全方位调整刷新间隔、处理开关、地点与照片。",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = CxColors.TextTertiary
                    )
                }
                1 -> {
                    if (!courseEnabled) {
                        CxNotice(
                            message = "本时间段未开启课程签到，下方设置已保留，开启后生效。",
                            tone = SignColors.Warning
                        )
                    }
                    SettingModeSelector(
                        title = "课程签到运行设置",
                        custom = courseCustom,
                        accent = SignColors.Accent,
                        summary = if (courseCustom) {
                            "本时间段的课程签到设置完全独立，修改默认不会影响它。"
                        } else {
                            "复用默认课程设置；修改默认会同步影响本时间段。"
                        },
                        onSelect = { custom -> courseCustom = custom }
                    )
                    if (courseCustom) {
                        CourseSettingsEditor(
                            settings = courseDraft,
                            onChange = { courseDraft = it },
                            uid = accountState.uid,
                            phone = accountState.phone,
                            savedLocs = savedLocs,
                            onDeleteSavedLocation = onDeleteSavedLocation,
                            fallbackCourse = config.defaultCourse,
                            isGlobalDefault = false
                        )
                    } else {
                        SettingSectionTitle("默认课程设置（只读）", SignColors.Accent)
                        ReadOnlyCourseSummary(config.defaultCourse)
                        Text(
                            "如需修改这些内容，请点击右上角「默认设置」，或切换为「本时间段单独设置」。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = CxColors.TextTertiary
                        )
                    }
                }
                else -> {
                    if (!groupEnabled) {
                        CxNotice(
                            message = "本时间段未开启群聊签到，下方设置已保留，开启后生效。",
                            tone = SignColors.Warning
                        )
                    }
                    SettingModeSelector(
                        title = "群聊签到运行设置",
                        custom = groupCustom,
                        accent = SignColors.Teal,
                        summary = if (groupCustom) {
                            "本时间段的群聊签到设置完全独立（含群聊范围、间隔、地点、照片），修改默认不会影响它。"
                        } else {
                            "复用默认群聊设置（含群聊范围、间隔、地点、照片）；修改默认会同步影响本时间段。"
                        },
                        onSelect = { custom -> groupCustom = custom }
                    )
                    if (groupCustom) {
                        val courseFb = if (courseCustom && courseDraft.hasLocation) {
                            Triple(courseDraft.locLat, courseDraft.locLng, courseDraft.locText)
                        } else {
                            Triple(config.defaultCourse.locLat, config.defaultCourse.locLng, config.defaultCourse.locText)
                        }
                        GroupSettingsEditor(
                            settings = groupDraft,
                            onChange = { groupDraft = it },
                            uid = accountState.uid,
                            phone = accountState.phone,
                            savedLocs = savedLocs,
                            onDeleteSavedLocation = onDeleteSavedLocation,
                            fallbackGroup = config.defaultGroup,
                            courseLocationFallback = courseFb,
                            isGlobalDefault = false,
                            onError = { editorError = it }
                        )
                    } else {
                        val courseFb = if (courseCustom && courseDraft.hasLocation) {
                            Triple(courseDraft.locLat, courseDraft.locLng, courseDraft.locText)
                        } else {
                            Triple(config.defaultCourse.locLat, config.defaultCourse.locLng, config.defaultCourse.locText)
                        }
                        SettingSectionTitle("默认群聊设置（只读）", SignColors.Teal)
                        ReadOnlyGroupSummary(config.defaultGroup, courseFb)
                        Text(
                            "如需修改这些内容，请点击右上角「默认设置」，或切换为「本时间段单独设置」。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = CxColors.TextTertiary
                        )
                    }
                }
            }
            editorError?.let { CxNotice(message = it, tone = SignColors.Danger) }
            error?.let { CxNotice(message = it, tone = SignColors.Danger) }
            val blocked = draftCheck.errorMessage
            if (blocked != null && !(tab == 0 && blocked.startsWith("时间段重叠："))) {
                CxNotice(message = "暂不能保存：$blocked", tone = SignColors.Warning)
            }
        }
        CxHairline()
        Surface(color = CxColors.SurfaceAlt) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (existing != null) {
                    CxTextButton(text = "删除时间段", onClick = { confirmDelete = true }, color = SignColors.Danger)
                }
                Spacer(Modifier.weight(1f))
                CxSecondaryButton(text = "取消", onClick = onDismiss, minHeight = 44.dp)
                Spacer(Modifier.width(8.dp))
                CxPrimaryButton(
                    text = "保存时间段",
                    onClick = { save() },
                    enabled = draftCheck.candidate != null,
                    minHeight = 44.dp
                )
            }
        }
    }

    if (confirmDelete) {
        CxCompactDialog(
            title = "删除这个时间段？",
            subtitle = "删除后不可恢复",
            accent = SignColors.Danger,
            onDismiss = { confirmDelete = false },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CxSecondaryButton(
                        text = "取消",
                        onClick = { confirmDelete = false },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                    CxPrimaryButton(
                        text = "删除",
                        onClick = { confirmDelete = false; onDelete() },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp,
                        containerColor = SignColors.Danger,
                        contentColor = Color(0xFF240808)
                    )
                }
            }
        ) {
            Text(
                "将删除 ${AutoSignSchedule.dayName(day)} ${AutoSignSchedule.formatMinute(startMinute)} - ${AutoSignSchedule.formatMinute(endMinute)} 的时间段及其独立设置，删除后不可恢复。",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = CxColors.TextSecondary
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 默认设置弹窗
// ---------------------------------------------------------------------------

@Composable
internal fun GlobalDefaultsDialog(
    config: AutoSignConfig,
    accountState: AccountState,
    savedLocs: List<SavedLocation>,
    onDeleteSavedLocation: (SavedLocation) -> Unit,
    onDismiss: () -> Unit,
    onSave: (CourseSignSettings, GroupSignSettings) -> Unit
) {
    var courseDraft by remember { mutableStateOf(config.defaultCourse) }
    var groupDraft by remember { mutableStateOf(config.defaultGroup) }
    var tab by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }
    val scrollState = rememberScrollState()
    LaunchedEffect(tab) { scrollState.scrollTo(0) }

    val courseCheck = courseDraft.validated()
    val groupCheck = groupDraft.validated()
    val groupEmptyAllowed = groupCheck.second == "请至少选择一个目标群聊"
    val canSaveDefaults = courseCheck.first != null && (groupCheck.first != null || groupEmptyAllowed)
    val defaultsBlockReason = when {
        courseCheck.first == null -> courseCheck.second
        groupCheck.first == null && !groupEmptyAllowed -> groupCheck.second
        else -> null
    }

    fun save() {
        val (course, courseErr) = courseDraft.validated()
        if (course == null) {
            error = courseErr
            tab = 0
            return
        }
        val (group, groupErr) = groupDraft.validated()
        if (group == null) {
            if (groupErr == "请至少选择一个目标群聊") {
                // 允许先保存其他默认设置；启用群聊签到的时间段在开启自动签到前仍会被校验要求选择目标群聊
                val normalized = groupDraft.normalized()
                error = null
                onSave(course, normalized)
                return
            }
            error = groupErr
            tab = 1
            return
        }
        error = null
        onSave(course, group)
    }

    EditorDialogShell(
        title = "默认设置",
        subtitle = "仅作用于自动页的时间段",
        onDismiss = onDismiss,
        icon = Icons.Filled.Tune,
        accent = SignColors.Accent
    ) {
        Spacer(Modifier.height(12.dp))
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(14.dp),
            color = CxColors.SurfaceAlt,
            border = BorderStroke(1.dp, CxColors.Border)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(width = 3.dp, height = 34.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(SignColors.Accent)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "默认设置的使用范围",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "仅用于自动页时间段内的自动签到，手动点击签到不生效。每个时间段可选择「复用默认」或「本时间段单独设置」，单独设置不受这里影响。",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = CxColors.TextTertiary
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        AutoEditorTabs(
            tabs = listOf("课程签到默认", "群聊签到默认"),
            selected = tab,
            onSelect = { tab = it; error = null; editorError = null },
            accent = if (tab == 0) SignColors.Accent else SignColors.Teal
        )
        Spacer(Modifier.height(10.dp))
        CxHairline()
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (tab == 0) {
                CourseSettingsEditor(
                    settings = courseDraft,
                    onChange = { courseDraft = it },
                    uid = accountState.uid,
                    phone = accountState.phone,
                    savedLocs = savedLocs,
                    onDeleteSavedLocation = onDeleteSavedLocation,
                    fallbackCourse = null,
                    isGlobalDefault = true
                )
            } else {
                val courseFb = Triple(courseDraft.locLat, courseDraft.locLng, courseDraft.locText)
                GroupSettingsEditor(
                    settings = groupDraft,
                    onChange = { groupDraft = it },
                    uid = accountState.uid,
                    phone = accountState.phone,
                    savedLocs = savedLocs,
                    onDeleteSavedLocation = onDeleteSavedLocation,
                    fallbackGroup = null,
                    courseLocationFallback = courseFb,
                    isGlobalDefault = true,
                    onError = { editorError = it }
                )
            }
            editorError?.let { CxNotice(message = it, tone = SignColors.Danger) }
            error?.let { CxNotice(message = it, tone = SignColors.Danger) }
            if (!canSaveDefaults && defaultsBlockReason != null) {
                CxNotice(message = "暂不能保存：$defaultsBlockReason", tone = SignColors.Warning)
            }
        }
        CxHairline()
        Surface(color = CxColors.SurfaceAlt) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(Modifier.weight(1f))
                CxSecondaryButton(text = "取消", onClick = onDismiss, minHeight = 44.dp)
                Spacer(Modifier.width(8.dp))
                CxPrimaryButton(
                    text = "保存默认",
                    onClick = { save() },
                    enabled = canSaveDefaults,
                    minHeight = 44.dp
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 滚轮时间选择 / 群聊多选弹窗（与旧版交互保持一致）
// ---------------------------------------------------------------------------

@Composable
private fun WheelPicker(
    values: List<Int>,
    selected: Int,
    itemHeight: Dp = 34.dp,
    wheelWidth: Dp = 52.dp,
    onSelectedChange: (Int) -> Unit
) {
    val itemHeightPx = with(LocalDensity.current) { itemHeight.toPx() }
    val initialIndex = values.indexOf(selected).coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val fling = rememberSnapFlingBehavior(lazyListState = state)
    val latestOnSelected by rememberUpdatedState(onSelectedChange)
    val latestValues by rememberUpdatedState(values)
    // 时间滚轮滚动到首/尾后，吞掉剩余位移与惯性，避免继续传递给外层可滚动的编辑页面导致整页滚动
    val wheelScrollGuard = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y != 0f) Offset(0f, available.y) else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                Velocity(0f, available.y)
        }
    }

    LaunchedEffect(state) {
        snapshotFlow {
            val index = state.firstVisibleItemIndex
            index + if (state.firstVisibleItemScrollOffset > itemHeightPx / 2f) 1 else 0
        }.distinctUntilChanged().collect { index ->
            latestValues.getOrNull(index)?.let { latestOnSelected(it) }
        }
    }

    Box(
        modifier = Modifier
            .height(itemHeight * 5)
            .width(wheelWidth)
            .nestedScroll(wheelScrollGuard),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .height(itemHeight)
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(CxColors.SurfaceHigh.copy(alpha = 0.75f))
        )
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize(),
            flingBehavior = fling,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            items(values.size + 4) { listIndex ->
                val valueIndex = listIndex - 2
                Box(
                    modifier = Modifier
                        .height(itemHeight)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    if (valueIndex in values.indices) {
                        val v = values[valueIndex]
                        val isSelected = v == selected
                        Text(
                            text = "%02d".format(v),
                            fontSize = if (isSelected) 18.sp else 14.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) CxColors.TextPrimary else CxColors.TextTertiary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/** 选择参与群聊自动签到的群。 */
@Composable
private fun GroupPickerDialog(
    groups: List<GroupBrief>,
    loading: Boolean,
    selected: List<String>,
    remarks: Map<String, String> = emptyMap(),
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit
) {
    CxCompactDialog(
        title = "选择监控的群聊",
        subtitle = "只监控这里勾选的群聊",
        icon = Icons.Filled.Groups,
        accent = SignColors.Teal,
        onDismiss = onDismiss,
        footer = {
            CxPrimaryButton(
                text = "完成",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 44.dp
            )
        }
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 400.dp)
                .verticalScroll(rememberScrollState())
        ) {
            val visibleSelectedCount = groups.count { g -> g.chatId in selected }
            Text(
                "已选 $visibleSelectedCount 个群；只监控这里勾选的群聊。",
                fontSize = 12.sp,
                color = CxColors.TextSecondary
            )
            Spacer(Modifier.height(8.dp))
            if (loading) {
                CxLoadingRow("正在拉取群列表...")
            } else if (groups.isEmpty()) {
                CxNotice(message = "没有拉到群聊列表，请检查网络或登录状态", tone = SignColors.Warning)
            } else {
                groups.forEach { g ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(g.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = CxColors.TextPrimary)
                            val remark = remarks[g.chatId]?.trim().orEmpty()
                            Text(
                                text = when {
                                    remark.isNotEmpty() -> "备注：$remark"
                                    g.memberCount > 0 -> "${g.memberCount} 人群聊"
                                    else -> "点击右侧开关选择该群聊"
                                },
                                fontSize = 11.sp,
                                color = CxColors.TextTertiary
                            )
                        }
                        Switch(checked = g.chatId in selected, onCheckedChange = { onToggle(g.chatId) })
                    }
                    CxHairline()
                }
            }
        }
    }
}