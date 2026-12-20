package com.cx.sign.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.widget.Toast
import com.cx.sign.CxApp
import com.cx.sign.data.BaiduPlace
import com.cx.sign.data.SavedLocation
import com.cx.sign.data.SavedLocationCodec
import com.cx.sign.network.SignLocation
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.launch
import java.util.UUID

/** 待保存地点的草稿（来自百度选点或表单手动输入）。 */
data class SaveLocationDraft(
    val fullName: String,
    val lat: String,
    val lng: String,
    val sourceLabel: String,
    val source: String,
    val poiUid: String = "",
    val province: String = "",
    val city: String = "",
    val district: String = ""
) {
    fun toSavedLocation(remark: String, existingId: String? = null): SavedLocation =
        SavedLocation(
            id = existingId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            remark = remark,
            fullName = fullName,
            lat = lat,
            lng = lng,
            source = source,
            poiUid = poiUid,
            province = province,
            city = city,
            district = district
        )
}

/** 地点选择相关的弹层状态：已保存地点弹层 / 保存弹窗 / 编辑备注名 / 删除确认。 */
class LocationPickerUiState {
    var showSavedSheet by mutableStateOf(false)
    var saveDraft by mutableStateOf<SaveLocationDraft?>(null)
    var editTarget by mutableStateOf<SavedLocation?>(null)
    var deleteTarget by mutableStateOf<SavedLocation?>(null)

    /** 直接保存百度选点结果。 */
    fun prepareSaveFromPlace(place: BaiduPlace) {
        saveDraft = SaveLocationDraft(
            fullName = place.fullName,
            lat = place.lat,
            lng = place.lng,
            sourceLabel = "百度地图",
            source = SavedLocation.SOURCE_BAIDU,
            poiUid = place.uid,
            province = place.province,
            city = place.city,
            district = place.district
        )
    }

    /** 保存表单当前内容（手动草稿）。经纬度非法时返回 false。 */
    fun prepareSaveManual(fullName: String, lat: String, lng: String): Boolean {
        val valid = runCatching { SignLocation.fromInput(lat, lng, fullName) }.getOrNull() ?: return false
        saveDraft = SaveLocationDraft(
            fullName = valid.text,
            lat = valid.latitude,
            lng = valid.longitude,
            sourceLabel = "手动",
            source = SavedLocation.SOURCE_MANUAL
        )
        return true
    }
}

@Composable
fun rememberLocationPickerUiState(): LocationPickerUiState = remember { LocationPickerUiState() }

/** 表单里的两个地点入口按钮：左侧百度地图选点，右侧已保存地点。 */
@Composable
fun LocationQuickActions(
    savedCount: Int,
    onOpenMap: () -> Unit,
    onOpenSaved: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CxSecondaryButton(
            text = "百度地图选点",
            onClick = onOpenMap,
            modifier = Modifier.weight(1f),
            icon = Icons.Filled.LocationOn,
            minHeight = 40.dp,
            borderColor = CxColors.Accent.copy(alpha = 0.55f),
            contentColor = CxColors.Accent
        )
        CxSecondaryButton(
            text = if (savedCount > 0) "已保存地点 · $savedCount" else "已保存地点",
            onClick = onOpenSaved,
            modifier = Modifier.weight(1f),
            icon = Icons.Filled.Star,
            minHeight = 40.dp
        )
    }
}

/** 地点输入栏下方的小字说明：全名格式、6 位小数要求及常用经纬度获取网址。 */
@Composable
fun LocationInputHint(
    modifier: Modifier = Modifier,
    containerColor: Color = CxColors.SurfaceAlt
) {
    val linkStyles = TextLinkStyles(style = SpanStyle(color = CxColors.Accent))
    val hint = remember {
        buildAnnotatedString {
            append("全名格式：中国XX省XX市XX区XX（后接街道/地点名），上传时使用全名。\n")
            append("经纬度精度：保留小数点后 6 位（如 39.916300，不足补 0），坐标系为 BD-09。\n")
            append("获取经纬度：\n")
            append("• Google 地图：")
            withLink(LinkAnnotation.Url("https://www.google.com/maps", linkStyles)) {
                append("https://www.google.com/maps")
            }
            append("\n• 百度地图坐标拾取器（需完成个人开发者认证）：")
            withLink(LinkAnnotation.Url("https://api.map.baidu.com/lbsapi/getpoint/index.html", linkStyles)) {
                append("https://api.map.baidu.com/lbsapi/getpoint/index.html")
            }
            append("\n• 高德地图坐标拾取器（需完成实名认证）：")
            withLink(LinkAnnotation.Url("https://lbs.amap.com/tools/picker", linkStyles)) {
                append("https://lbs.amap.com/tools/picker")
            }
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Text(
            text = hint,
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = CxColors.TextTertiary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

/** 已从地图或已保存地点回填时的信息条（全名唯一上传文本）。 */
@Composable
fun LocationPickedSummary(
    title: String,
    fullName: String,
    coordinateText: String,
    sourceLabel: String,
    modifier: Modifier = Modifier,
    onSave: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CxChip(
                        text = sourceLabel,
                        color = if (sourceLabel == "百度地图") CxColors.Accent else null
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = title,
                        fontSize = 11.sp,
                        color = CxColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = fullName.ifBlank { "（未填写地点名称）" },
                    fontSize = 13.sp,
                    color = CxColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (coordinateText.isNotBlank()) {
                    Text(
                        text = coordinateText,
                        fontSize = 11.sp,
                        color = CxColors.TextSecondary,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            if (onSave != null) {
                CxTextButton(text = "保存", onClick = onSave, color = CxColors.Accent)
            }
            if (onClear != null) {
                CxIconButton(
                    icon = Icons.Filled.Close,
                    onClick = onClear,
                    contentDescription = "取消已选地点",
                    tint = CxColors.TextTertiary
                )
            }
        }
    }
}

/**
 * 保存地点 / 编辑备注名弹窗。
 * 只读展示百度地图全名与 6 位坐标；备注名仅用于列表展示与搜索（≤24 字，绝不上传）。
 */
@Composable
fun SaveLocationDialog(
    fullName: String,
    lat: String,
    lng: String,
    sourceLabel: String,
    existing: SavedLocation?,
    onDismiss: () -> Unit,
    onConfirm: (remark: String) -> Unit,
    titleOverride: String? = null,
    confirmLabelOverride: String? = null
) {
    var remark by remember(existing?.id) { mutableStateOf(existing?.remark.orEmpty()) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true)
    ) {
        CxDialogSurface(Modifier.fillMaxWidth()) {
            Text(
                text = titleOverride ?: if (existing != null) "更新已保存地点" else "保存地点",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary
            )
            Spacer(Modifier.height(12.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = CxColors.SurfaceAlt,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (sourceLabel == "百度地图") "地点全名 · 来自百度地图" else "地点名称 · 手动填写",
                            fontSize = 11.sp,
                            color = CxColors.TextTertiary,
                            modifier = Modifier.weight(1f)
                        )
                        CxChip(
                            text = sourceLabel,
                            color = if (sourceLabel == "百度地图") CxColors.Accent else null
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = fullName.ifBlank { "（未填写地点名称）" },
                        fontSize = 14.sp,
                        color = CxColors.TextPrimary,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 19.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "坐标（BD-09）  $lat, $lng",
                        fontSize = 12.sp,
                        color = CxColors.TextSecondary,
                        fontFamily = FontFamily.Monospace
                    )
                    if (sourceLabel != "百度地图") {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "提示：上传时使用上面的地点名称；百度地图选点会自动给出含省市区的全名。",
                            fontSize = 11.sp,
                            color = CxColors.TextTertiary,
                            lineHeight = 15.sp
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CxTextField(
                    value = remark,
                    onValueChange = { input ->
                        if (input.length <= SavedLocation.MAX_REMARK_LENGTH) remark = input
                    },
                    modifier = Modifier.weight(1f),
                    label = "备注名（选填，≤${SavedLocation.MAX_REMARK_LENGTH} 字）",
                    placeholder = "如：故宫、天安门、颐和园",
                    singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${remark.length}/${SavedLocation.MAX_REMARK_LENGTH}",
                    fontSize = 11.sp,
                    color = if (remark.length >= SavedLocation.MAX_REMARK_LENGTH) SignColors.Warning else CxColors.TextTertiary
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "备注名只方便你在列表里查找，不会上传；上传和回填始终使用地点全名。",
                fontSize = 11.sp,
                color = CxColors.TextTertiary,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                CxPrimaryButton(
                    text = confirmLabelOverride ?: if (existing != null) "更新保存" else "保存",
                    onClick = { onConfirm(SavedLocationCodec.trimRemark(remark)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** 已保存地点底部弹层：本地搜索、点击回填、编辑备注名、删除确认。 */
@Composable
fun SavedLocationSheet(
    locations: List<SavedLocation>,
    onDismiss: () -> Unit,
    onPick: (SavedLocation) -> Unit,
    onEditRemark: (SavedLocation) -> Unit,
    onDelete: (SavedLocation) -> Unit,
    onOpenMap: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val sorted = remember(locations) { locations.sortedByDescending { it.updatedAt } }
    val filtered = remember(sorted, query) {
        val q = query.trim()
        if (q.isBlank()) sorted
        else sorted.filter {
            it.remark.contains(q, ignoreCase = true) || it.fullName.contains(q, ignoreCase = true)
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.78f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                color = CxColors.Surface,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(top = 10.dp, start = 16.dp, end = 16.dp, bottom = 12.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .width(36.dp)
                                .height(4.dp)
                                .background(CxColors.BorderStrong, RoundedCornerShape(2.dp))
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "已保存地点",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Text(
                                text = "共 ${locations.size} 个 · 点击地点即回填全名与坐标（不上传备注名）",
                                fontSize = 11.sp,
                                color = CxColors.TextTertiary,
                                lineHeight = 15.sp
                            )
                        }
                        CxIconButton(
                            icon = Icons.Filled.Close,
                            onClick = onDismiss,
                            contentDescription = "关闭已保存地点"
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    CxTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "搜索备注名 / 地点全名",
                        singleLine = true,
                        trailingIcon = if (query.isNotBlank()) {
                            {
                                CxIconButton(
                                    icon = Icons.Filled.Close,
                                    onClick = { query = "" },
                                    contentDescription = "清空搜索"
                                )
                            }
                        } else null
                    )
                    Spacer(Modifier.height(10.dp))

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (filtered.isEmpty()) {
                            CxEmptyState(
                                title = if (locations.isEmpty()) "还没有保存地点" else "没有匹配的已保存地点",
                                hint = if (locations.isEmpty()) {
                                    "点击下方按钮用百度地图选一个地点，或在表单里填好后点「保存」。"
                                } else {
                                    "换个关键词试试，或清空搜索查看全部 ${locations.size} 个地点。"
                                },
                                modifier = Modifier.align(Alignment.Center)
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(bottom = 8.dp)
                            ) {
                                items(filtered, key = { it.id }) { item ->
                                    SavedLocationRow(
                                        item = item,
                                        onPick = { onPick(item) },
                                        onEditRemark = { onEditRemark(item) },
                                        onDelete = { onDelete(item) }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    CxSecondaryButton(
                        text = "用百度地图新选一个地点",
                        onClick = onOpenMap,
                        modifier = Modifier.fillMaxWidth(),
                        icon = Icons.Filled.LocationOn,
                        borderColor = CxColors.Accent.copy(alpha = 0.55f),
                        contentColor = CxColors.Accent
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedLocationRow(
    item: SavedLocation,
    onPick: () -> Unit,
    onEditRemark: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        onClick = onPick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.displayTitle,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    CxChip(
                        text = item.sourceLabel,
                        color = if (item.isBaidu) CxColors.Accent else null
                    )
                }
                if (item.displaySubtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item.displaySubtitle,
                        fontSize = 12.sp,
                        color = CxColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 16.sp
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "BD-09  ${item.coordinateText}",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
            CxIconButton(
                icon = Icons.Filled.Edit,
                onClick = onEditRemark,
                contentDescription = "编辑备注名",
                tint = CxColors.Accent
            )
            CxIconButton(
                icon = Icons.Filled.DeleteOutline,
                onClick = onDelete,
                contentDescription = "删除地点",
                tint = SignColors.Danger
            )
        }
    }
}

/** 删除地点二次确认。 */
@Composable
fun DeleteLocationConfirmDialog(
    location: SavedLocation,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        CxDialogSurface(Modifier.fillMaxWidth()) {
            Text(
                text = "删除已保存地点？",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "「${location.displayTitle}」将从本机已保存地点中移除，不影响已填写的签到地点。",
                fontSize = 14.sp,
                color = CxColors.TextSecondary,
                lineHeight = 20.sp
            )
            if (location.fullName.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = location.fullName,
                    fontSize = 12.sp,
                    color = CxColors.TextTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                CxPrimaryButton(
                    text = "删除",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    containerColor = SignColors.Danger,
                    contentColor = Color(0xFF1F0808)
                )
            }
        }
    }
}

/**
 * 挂在各表单顶层：统一渲染已保存地点弹层、保存地点弹窗、编辑备注名弹窗、删除确认弹窗。
 * 所有写操作走 SettingsStore（upsertLocation / updateLocationRemark / deleteLocation）。
 */
@Composable
fun LocationPickerOverlays(
    uiState: LocationPickerUiState,
    savedLocations: List<SavedLocation>,
    onPickSaved: (SavedLocation) -> Unit,
    onOpenMap: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val settings = CxApp.instance.settings
    val context = androidx.compose.ui.platform.LocalContext.current

    if (uiState.showSavedSheet) {
        SavedLocationSheet(
            locations = savedLocations,
            onDismiss = { uiState.showSavedSheet = false },
            onPick = { picked ->
                uiState.showSavedSheet = false
                onPickSaved(picked)
            },
            onEditRemark = { uiState.editTarget = it },
            onDelete = { uiState.deleteTarget = it },
            onOpenMap = {
                uiState.showSavedSheet = false
                onOpenMap()
            }
        )
    }

    uiState.editTarget?.let { target ->
        SaveLocationDialog(
            fullName = target.fullName,
            lat = target.lat,
            lng = target.lng,
            sourceLabel = target.sourceLabel,
            existing = target,
            titleOverride = "编辑备注名",
            confirmLabelOverride = "保存备注",
            onDismiss = { uiState.editTarget = null },
            onConfirm = { remark ->
                val editing = target
                uiState.editTarget = null
                scope.launch {
                    settings.updateLocationRemark(editing.id, remark)
                    Toast.makeText(
                        context,
                        if (remark.isBlank()) "已清除备注名" else "备注名已更新",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    uiState.deleteTarget?.let { target ->
        DeleteLocationConfirmDialog(
            location = target,
            onDismiss = { uiState.deleteTarget = null },
            onConfirm = {
                uiState.deleteTarget = null
                scope.launch {
                    settings.deleteLocation(target.id)
                    Toast.makeText(context, "已删除「${target.displayTitle}」", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    uiState.saveDraft?.let { draft ->
        val existing = SavedLocationCodec.findDuplicate(savedLocations, draft.poiUid, draft.lat, draft.lng)
        SaveLocationDialog(
            fullName = draft.fullName,
            lat = draft.lat,
            lng = draft.lng,
            sourceLabel = draft.sourceLabel,
            existing = existing,
            onDismiss = { uiState.saveDraft = null },
            onConfirm = { remark ->
                uiState.saveDraft = null
                scope.launch {
                    val saved = settings.upsertLocation(draft.toSavedLocation(remark, existing?.id))
                    Toast.makeText(
                        context,
                        if (existing != null) "已更新「${saved.displayTitle}」" else "已保存「${saved.displayTitle}」",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}