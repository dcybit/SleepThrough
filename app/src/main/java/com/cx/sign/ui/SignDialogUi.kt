package com.cx.sign.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cx.sign.data.BaiduPlace
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors

/**
 * 所有签到弹窗（课程签到码 / 手势 / 二维码、位置签到、群聊手动签到等）共用的统一外壳。
 * 结构固定为：标题区（图标徽标 + 标题 + 说明 + 关闭按钮） → 分割线 → 可滚动内容区 → 可选状态条 → 分割线 → 底部操作区。
 */
@Composable
fun SignPopupDialog(
    title: String,
    subtitle: String? = null,
    accent: Color = SignColors.Accent,
    icon: ImageVector? = null,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean = true,
    badge: (@Composable () -> Unit)? = null,
    statusBar: (@Composable () -> Unit)? = null,
    footer: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.9f),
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
                        subtitle = subtitle,
                        accent = accent,
                        icon = icon,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    CxDialogCloseButton(onClick = onDismiss, enabled = dismissEnabled)
                }
                CxHairline()
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    badge?.invoke()
                    content()
                }
                if (statusBar != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 10.dp)
                    ) {
                        statusBar()
                    }
                }
                CxHairline()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = footer
                )
            }
        }
    }
}

/** 签到弹窗内的统一分区卡片：细边框圆角块 + 可选标题 / 图标 / 右侧标签。 */
@Composable
fun SignDialogSection(
    title: String? = null,
    modifier: Modifier = Modifier,
    accent: Color = CxColors.TextPrimary,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            if (!title.isNullOrBlank() || icon != null || trailing != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (!title.isNullOrBlank()) {
                        Text(
                            text = title,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    trailing?.invoke()
                }
            }
            content()
        }
    }
}

/** 签到弹窗内的地点填写区：地图选点 / 已保存地点 / 经纬度 / 地点全名 / 保存 / 输入提示。 */
@Composable
fun SignLocationFields(
    lat: String,
    lng: String,
    address: String,
    pickedPlace: BaiduPlace?,
    savedCount: Int,
    onLatChange: (String) -> Unit,
    onLngChange: (String) -> Unit,
    onAddressChange: (String) -> Unit,
    onOpenMap: () -> Unit,
    onOpenSaved: () -> Unit,
    onClearPicked: () -> Unit,
    onSavePicked: () -> Unit,
    onSaveCurrent: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSaveAsDefault: (() -> Unit)? = null,
    showHint: Boolean = true
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LocationQuickActions(
            savedCount = savedCount,
            onOpenMap = onOpenMap,
            onOpenSaved = onOpenSaved
        )
        pickedPlace?.let { place ->
            if (place.lat == lat && place.lng == lng && place.fullName == address) {
                LocationPickedSummary(
                    title = "已由百度地图填入全名与 6 位坐标",
                    fullName = place.fullName,
                    coordinateText = "${place.lat}, ${place.lng}",
                    sourceLabel = "百度地图",
                    onSave = onSavePicked,
                    onClear = onClearPicked
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CxTextField(
                value = lat,
                onValueChange = onLatChange,
                label = "纬度 (BD-09)",
                enabled = enabled,
                modifier = Modifier.weight(1f)
            )
            CxTextField(
                value = lng,
                onValueChange = onLngChange,
                label = "经度 (BD-09)",
                enabled = enabled,
                modifier = Modifier.weight(1f)
            )
        }
        CxTextField(
            value = address,
            onValueChange = onAddressChange,
            label = "地点名称（全名，上传用）",
            placeholder = "可用上方百度地图选点自动生成全名",
            enabled = enabled,
            modifier = Modifier.fillMaxWidth()
        )
        if (onSaveAsDefault != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CxSecondaryButton(
                    text = "存为默认",
                    onClick = onSaveAsDefault,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    minHeight = 40.dp
                )
                CxSecondaryButton(
                    text = "保存当前地点",
                    onClick = onSaveCurrent,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    minHeight = 40.dp
                )
            }
        } else {
            CxSecondaryButton(
                text = "保存当前地点（可添加备注名）",
                onClick = onSaveCurrent,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 40.dp
            )
        }
        if (showHint) {
            LocationInputHint()
        }
    }
}

/** 所有位置签到弹窗共用的「签到地点」分区。 */
@Composable
fun SignLocationSection(
    lat: String,
    lng: String,
    address: String,
    pickedPlace: BaiduPlace?,
    savedCount: Int,
    onLatChange: (String) -> Unit,
    onLngChange: (String) -> Unit,
    onAddressChange: (String) -> Unit,
    onOpenMap: () -> Unit,
    onOpenSaved: () -> Unit,
    onClearPicked: () -> Unit,
    onSavePicked: () -> Unit,
    onSaveCurrent: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    detailText: String? = null,
    detailHint: String = "可选择已保存地点或填写自定义签到地点，提交时将使用该坐标完成定位校验",
    onSaveAsDefault: (() -> Unit)? = null,
    showHint: Boolean = true
) {
    SignDialogSection(
        title = "签到地点",
        modifier = modifier,
        accent = SignColors.Teal,
        icon = Icons.Filled.LocationOn,
        trailing = { CxChip(text = "指定地点", color = SignColors.Teal) }
    ) {
        if (!detailText.isNullOrBlank()) {
            Text(
                text = detailText,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = SignColors.Warning
            )
        }
        if (detailHint.isNotBlank()) {
            Text(
                text = detailHint,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = CxColors.TextTertiary
            )
        }
        SignLocationFields(
            lat = lat,
            lng = lng,
            address = address,
            pickedPlace = pickedPlace,
            savedCount = savedCount,
            onLatChange = onLatChange,
            onLngChange = onLngChange,
            onAddressChange = onAddressChange,
            onOpenMap = onOpenMap,
            onOpenSaved = onOpenSaved,
            onClearPicked = onClearPicked,
            onSavePicked = onSavePicked,
            onSaveCurrent = onSaveCurrent,
            enabled = enabled,
            onSaveAsDefault = onSaveAsDefault,
            showHint = showHint
        )
    }
}

/**
 * 位置签到统一弹窗：课程位置签到（含位置+拍照、人脸提示）与群聊/群内课程位置签到共用。
 */
@Composable
fun SignLocationDialog(
    title: String,
    subtitle: String,
    accent: Color = SignColors.Teal,
    icon: ImageVector? = null,
    detailText: String? = null,
    notes: (@Composable ColumnScope.() -> Unit)? = null,
    lat: String,
    lng: String,
    address: String,
    pickedPlace: BaiduPlace?,
    savedCount: Int,
    error: String?,
    submitting: Boolean,
    submitText: String,
    onLatChange: (String) -> Unit,
    onLngChange: (String) -> Unit,
    onAddressChange: (String) -> Unit,
    onOpenMap: () -> Unit,
    onOpenSaved: () -> Unit,
    onClearPicked: () -> Unit,
    onSavePicked: () -> Unit,
    onSaveCurrent: () -> Unit,
    onSaveAsDefault: (() -> Unit)? = null,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
    submitEnabled: Boolean = true
) {
    SignPopupDialog(
        title = title,
        subtitle = subtitle,
        accent = accent,
        icon = icon,
        onDismiss = onDismiss,
        dismissEnabled = !submitting,
        badge = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CxChip(text = "位置签到", color = accent)
                CxChip(text = "指定地点", color = SignColors.Teal)
            }
        },
        statusBar = if (error != null) {
            { CxNotice(message = error, tone = SignColors.Danger) }
        } else null,
        footer = {
            CxPrimaryButton(
                text = submitText,
                onClick = onSubmit,
                enabled = submitEnabled && !submitting,
                loading = submitting,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 48.dp
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    enabled = !submitting,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        if (notes != null) {
            SignDialogSection(content = notes)
        }
        SignLocationSection(
            lat = lat,
            lng = lng,
            address = address,
            pickedPlace = pickedPlace,
            savedCount = savedCount,
            onLatChange = onLatChange,
            onLngChange = onLngChange,
            onAddressChange = onAddressChange,
            onOpenMap = onOpenMap,
            onOpenSaved = onOpenSaved,
            onClearPicked = onClearPicked,
            onSavePicked = onSavePicked,
            onSaveCurrent = onSaveCurrent,
            enabled = !submitting,
            detailText = detailText,
            onSaveAsDefault = onSaveAsDefault
        )
    }
}

/**
 * 群聊手势 / 签到码签到弹窗：手势签到提供九宫格连线画板，同时也允许手动输入手势轨迹或签到码。
 */
@Composable
fun GroupCredentialSignDialog(
    title: String,
    subtitle: String,
    isGesture: Boolean,
    code: String,
    onCodeChange: (String) -> Unit,
    error: String?,
    submitting: Boolean,
    submitText: String,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val accent = if (isGesture) SignColors.Purple else SignColors.Warning
    val codeValid = if (isGesture) {
        code.trim().length >= 4 && code.trim().all { it in '1'..'9' } && code.trim().toSet().size == code.trim().length
    } else {
        code.trim().isNotBlank()
    }
    SignPopupDialog(
        title = title,
        subtitle = subtitle,
        accent = accent,
        icon = Icons.Filled.Edit,
        onDismiss = onDismiss,
        dismissEnabled = !submitting,
        badge = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CxChip(text = if (isGesture) "手势签到" else "签到码签到", color = accent)
                CxChip(text = "群聊签到", color = SignColors.Info)
            }
        },
        statusBar = if (error != null) {
            { CxNotice(message = error, tone = SignColors.Danger) }
        } else null,
        footer = {
            CxPrimaryButton(
                text = submitText,
                onClick = onSubmit,
                enabled = !submitting && codeValid,
                loading = submitting,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 48.dp
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    enabled = !submitting,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        SignDialogSection(
            title = if (isGesture) "手势连线" else "签到码",
            accent = accent,
            icon = Icons.Filled.Info
        ) {
            Text(
                text = if (isGesture) "按老师展示的形状在下方九宫格中连线（如 1→4→7→8），也可在下方手动输入手势轨迹"
                else "请输入老师提供的签到码后点击下方按钮提交",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = CxColors.TextPrimary
            )
            if (isGesture) {
                GesturePatternPad(
                    value = code,
                    onValueChange = onCodeChange,
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        SignDialogSection(
            title = "凭证输入",
            accent = accent,
            icon = Icons.Filled.Edit
        ) {
            CxTextField(
                value = code,
                onValueChange = onCodeChange,
                label = if (isGesture) "手势轨迹（1~9，如 1478963）" else "签到码",
                singleLine = true,
                enabled = !submitting,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** 轻量提示 / 错误弹窗（与签到弹窗同一套视觉语言）。 */
@Composable
fun CxMessageDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    tone: Color = SignColors.Warning,
    icon: ImageVector = Icons.Filled.WarningAmber,
    confirmText: String = "知道了",
    onConfirm: (() -> Unit)? = null
) {
    CxCompactDialog(
        title = title,
        onDismiss = onDismiss,
        icon = icon,
        accent = tone,
        footer = {
            CxPrimaryButton(
                text = confirmText,
                onClick = {
                    onDismiss()
                    onConfirm?.invoke()
                },
                modifier = Modifier.fillMaxWidth(),
                minHeight = 44.dp
            )
        }
    ) {
        Text(
            text = message,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = CxColors.TextSecondary
        )
    }
}