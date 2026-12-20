package com.cx.sign.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.CxApp
import com.cx.sign.data.BaiduPlace
import com.cx.sign.data.AccountState
import com.cx.sign.data.SavedLocation
import com.cx.sign.data.SignLog
import com.cx.sign.data.SignLogDao
import com.cx.sign.network.CxClient
import com.cx.sign.network.SignLocation
import com.cx.sign.network.SignResult
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GroupSignDialog(
    client: CxClient,
    settings: AccountState,
    context: Context,
    logDao: SignLogDao,
    onDismiss: () -> Unit,
    onResult: (SignResult) -> Unit
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    var activeId by remember { mutableStateOf("") }
    var chatId by remember { mutableStateOf("") }
    var lat by remember { mutableStateOf(settings.lat) }
    var lng by remember { mutableStateOf(settings.lng) }
    var address by remember { mutableStateOf(settings.locText) }
    var loading by remember { mutableStateOf(false) }
    var pre by remember { mutableStateOf<com.cx.sign.network.GroupPreResult?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var photoBusy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val savedLocs by CxApp.instance.settings.savedLocations.collectAsState(initial = emptyList())
    val pickerUi = rememberLocationPickerUiState()
    var pickedPlace by remember { mutableStateOf<BaiduPlace?>(null) }
    val openMapPicker = rememberBaiduMapPicker { place ->
        lat = place.lat
        lng = place.lng
        address = place.fullName
        pickedPlace = place
        status = "已填入百度地图地点：${place.fullName}"
    }

    // 手动群聊签到只使用本次弹窗内临时选择的照片，不读取、也不写入自动页默认设置。
    var manualPhotoId by remember { mutableStateOf("") }
    var manualPhotoPath by remember { mutableStateOf("") }
    val manualPhotoType = signPhotoTypeFromPath(manualPhotoPath)

    fun parseGroupIds(text: String): Pair<String?, String?> {
        val aid = Regex("""activeId[=:]+(\d+)""").find(text)?.groupValues?.get(1)
        val cid = Regex("""(?:chatId|chatid)[=:]+(\d+)""").find(text)?.groupValues?.get(1)
        return aid to cid
    }

    // 自动从剪贴板检测学习通群签链接 → 提取 activeId / chatId
    LaunchedEffect(Unit) {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val text = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            val (aid, cid) = parseGroupIds(text)
            if (aid != null && activeId.isBlank()) {
                activeId = aid
                if (cid != null && chatId.isBlank()) chatId = cid
                status = "已从剪贴板识别 activeId=$aid" + (if (cid != null) "，chatId=$cid" else "")
            }
        } catch (_: Exception) { /* 忽略 */ }
    }

    // 统一提交逻辑（位置 / 普通 / 拍照：使用已准备好的 objectId）
    fun doSubmit(photoObjectId: String? = null, photoFilename: String? = null) {
        val r = pre ?: run { status = "请先预检"; return }
        if (r.statusContent != null || !r.canSubmit) return
        if (r.isPhoto && photoObjectId.isNullOrBlank()) { status = "请先从相册选择拍照签到照片"; return }
        val needsLocation = !r.isPhoto && r.isLocation
        val location = if (needsLocation) {
            // 手动输入的坐标先校验/规范化，非法时直接提示，不发请求
            val norm = runCatching { SignLocation.fromInput(lat, lng, address) }.getOrNull()
            if (norm == null) {
                status = "经纬度格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
                return
            }
            lat = norm.latitude; lng = norm.longitude; address = norm.text
            norm
        } else null
        val (linkedAid, linkedCid) = parseGroupIds(activeId)
        val realActiveId = linkedAid ?: activeId.trim()
        val submitChatId = chatId.trim().ifBlank { linkedCid ?: r.extractedChatId ?: "" }
        scope.launch {
            submitting = true
            try {
                if (location != null) {
                    // 记住本次使用的位置，下次可直接从"已保存位置"里选
                    CxApp.instance.settings.updateLocation(location.latitude, location.longitude, location.text)
                }
                val result = withContext(Dispatchers.IO) {
                    client.groupSubmit(
                        realActiveId, submitChatId, settings.uid,
                        realname = settings.realname,
                        location = location,
                        objectId = photoObjectId,
                        photoResult = if (!photoObjectId.isNullOrBlank() && !photoFilename.isNullOrBlank())
                            """{"files":[{"name":"$photoFilename","objectid":"$photoObjectId","type":"${photoFilename.substringAfterLast('.', "jpg")}"}]}""" else null,
                        fid = settings.schoolId.ifBlank { "0" }
                    )
                }
                status = "结果: ${result.display}"
                runCatching {
                    logDao.insert(
                        SignLog(
                            courseName = "群聊签到",
                            activityId = realActiveId,
                            activityName = when {
                                location != null -> "位置签到"
                                r.isPhoto -> "拍照签到"
                                else -> "普通签到"
                            },
                            signType = if (location != null) 4 else 0,
                            groupChatId = submitChatId.takeIf { it.isNotBlank() },
                            result = result.display
                        )
                    )
                }
                if (result == SignResult.SUCCESS || result == SignResult.ALREADY) onResult(result)
            } catch (e: Exception) {
                status = "提交失败: ${e.message}"
            } finally {
                submitting = false
            }
        }
    }

    /**
     * 从相册选照片并上传，仅保存本次手动群签弹窗的临时状态，不写入自动页默认设置。
     * submitAfter=true 时上传成功后立即用这张照片提交拍照签到；false 时只提前准备本次照片。
     */
    fun pickManualPhoto(submitAfter: Boolean) {
        if (photoBusy || submitting) return
        focusManager.clearFocus()
        keyboard?.hide()
        scope.launch {
            photoBusy = true
            status = if (submitAfter) "请从相册选择照片..." else "请从相册选择提前准备的照片..."
            try {
                when (val outcome = pickAndUploadSignPhoto(client, settings.uid, "group_photo")) {
                    PhotoPickOutcome.Cancelled -> {
                        status = "已取消选择照片"
                    }
                    is PhotoPickOutcome.Failure -> {
                        status = "照片上传失败: ${outcome.message}"
                    }
                    is PhotoPickOutcome.Success -> {
                        manualPhotoId = outcome.photo.objectId
                        manualPhotoPath = outcome.photo.localPath
                        if (submitAfter) {
                            status = "照片已上传，提交签到..."
                            doSubmit(
                                photoObjectId = outcome.photo.objectId,
                                photoFilename = "auto.${outcome.photo.fileType}"
                            )
                        } else {
                            status = "照片已上传，仅用于本次手动签到（关闭弹窗后失效）"
                        }
                    }
                }
            } finally {
                photoBusy = false
            }
        }
    }

    val busy = loading || submitting || photoBusy
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = CxColors.Surface,
        titleContentColor = CxColors.TextPrimary,
        textContentColor = CxColors.TextSecondary,
        shape = RoundedCornerShape(20.dp),
        title = { Text("群聊签到", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "粘贴群签链接或填写 activeId，chatId 可留空自动识别",
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary
                )
                CxTextField(
                    value = activeId,
                    onValueChange = { v -> activeId = v },
                    label = "activeId（必填）",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                CxTextField(
                    value = chatId,
                    onValueChange = { v -> chatId = v },
                    label = "chatId（可留空）",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )

                val r = pre
                if (r != null) {
                    when {
                        r.statusContent != null -> CxNotice(
                            message = "已签/已截止: ${r.statusContent}",
                            tone = SignColors.Warning
                        )
                        !r.canSubmit -> CxNotice(message = "提交入口不可用", tone = SignColors.Danger)
                        r.isPhoto -> {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("拍照签到", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SignColors.Rose)
                                Text(
                                    if (manualPhotoId.isNotBlank()) "已选择本次签到照片，点“提交拍照签到”直接使用"
                                    else "可从下方提前选好本次照片，或点“选择照片并签到”一步完成",
                                    fontSize = 12.sp,
                                    color = if (manualPhotoId.isNotBlank()) SignColors.Success else CxColors.TextSecondary
                                )
                            }
                        }
                        r.isLocation -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("位置签到", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SignColors.Teal)
                                // 百度地图选点 / 已保存地点（底部弹层）
                                LocationQuickActions(
                                    savedCount = savedLocs.size,
                                    onOpenMap = {
                                        focusManager.clearFocus()
                                        keyboard?.hide()
                                        openMapPicker(lat, lng)
                                    },
                                    onOpenSaved = {
                                        focusManager.clearFocus()
                                        keyboard?.hide()
                                        pickerUi.showSavedSheet = true
                                    }
                                )
                                pickedPlace?.let { place ->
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
                                        onValueChange = { v -> lat = v; pickedPlace = null },
                                        label = "纬度 (BD-09)",
                                        modifier = Modifier.weight(1f)
                                    )
                                    CxTextField(
                                        value = lng,
                                        onValueChange = { v -> lng = v; pickedPlace = null },
                                        label = "经度 (BD-09)",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                CxTextField(
                                    value = address,
                                    onValueChange = { v -> address = v; pickedPlace = null },
                                    label = "地点名称（全名，上传用）",
                                    modifier = Modifier.fillMaxWidth()
                                )
                                CxSecondaryButton(
                                    text = "保存当前地点（可添加备注名）",
                                    onClick = {
                                        if (!pickerUi.prepareSaveManual(address, lat, lng)) {
                                            status = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    minHeight = 40.dp
                                )
                                LocationInputHint()
                            }
                        }
                        else -> Text("普通签到", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SignColors.Info)
                    }
                }
                if (pre?.extractedChatId != null) {
                    Text(
                        "已自动识别 chatId=${pre!!.extractedChatId}",
                        fontSize = 12.sp,
                        color = SignColors.Cyan
                    )
                }

                // ---------- 拍照签到照片：仅本次手动群签临时使用，不改动自动页默认设置 ----------
                CxHairline()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "拍照签到照片",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.width(6.dp))
                        CxChip(
                            text = if (manualPhotoId.isNotBlank()) "已准备" else "未选择",
                            color = if (manualPhotoId.isNotBlank()) SignColors.Success else CxColors.TextTertiary
                        )
                    }
                    Text(
                        "这里的照片只用于本次手动群聊签到，不会使用或修改自动页默认设置；关闭弹窗后需要重新选择。",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = CxColors.TextTertiary
                    )
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = CxColors.SurfaceAlt,
                        border = BorderStroke(
                            1.dp,
                            if (manualPhotoId.isNotBlank()) SignColors.Rose.copy(alpha = 0.45f) else CxColors.Border
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SignPhotoThumb(localPath = manualPhotoPath, size = 70.dp, corner = 10.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = if (manualPhotoId.isNotBlank()) "照片已就绪，可直接提交" else "尚未选择照片",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (manualPhotoId.isNotBlank()) SignColors.Success else SignColors.Warning,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (manualPhotoId.isNotBlank()) {
                                        "objectId ${manualPhotoId.take(18)}${if (manualPhotoId.length > 18) "…" else ""}"
                                    } else {
                                        "本次手动签到有效，关闭弹窗后不保留"
                                    },
                                    fontSize = 10.sp,
                                    color = CxColors.TextTertiary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(2.dp))
                                CxSecondaryButton(
                                    text = when {
                                        photoBusy -> "上传中..."
                                        manualPhotoId.isNotBlank() -> "更换照片"
                                        else -> "从相册选择照片"
                                    },
                                    onClick = { pickManualPhoto(submitAfter = false) },
                                    enabled = !busy,
                                    loading = photoBusy,
                                    minHeight = 36.dp,
                                    modifier = Modifier.fillMaxWidth(),
                                    borderColor = SignColors.Rose.copy(alpha = 0.45f),
                                    contentColor = SignColors.Rose
                                )
                            }
                        }
                    }
                }

                if (status.isNotBlank()) {
                    val tone = when {
                        status.contains("失败") || status.contains("不正确") ||
                            status.contains("不可用") || status.contains("超时") -> SignColors.Danger
                        status.contains("成功") || status.contains("结果: 签到成功") ||
                            status.contains("已签到") || status.contains("已上传") -> SignColors.Success
                        status.contains("已保存") || status.contains("识别") || status.contains("已准备") -> SignColors.Accent
                        else -> null
                    }
                    CxNotice(message = status, tone = tone)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CxSecondaryButton(
                    text = if (loading) "预检中..." else "预检",
                    onClick = {
                        val (linkedAid, linkedCid) = parseGroupIds(activeId)
                        val realActiveId = linkedAid ?: activeId.trim()
                        val realChatId = chatId.trim().ifBlank { linkedCid ?: "" }
                        if (realActiveId != activeId) activeId = realActiveId
                        if (realChatId != chatId && chatId.isBlank()) chatId = realChatId
                        scope.launch {
                            loading = true
                            try {
                                pre = withContext(Dispatchers.IO) {
                                    client.groupPreStuSign(realActiveId, realChatId, settings.uid)
                                }
                                val detectedChat = pre?.extractedChatId
                                if (chatId.isBlank() && !detectedChat.isNullOrBlank()) chatId = detectedChat
                                status = "预检成功"
                            } catch (e: Exception) {
                                status = "预检失败: ${e.message}"
                            } finally {
                                loading = false
                            }
                        }
                    },
                    enabled = !busy && activeId.isNotBlank(),
                    loading = loading,
                    minHeight = 40.dp
                )
                // 拍照签到：有已准备照片直接提交；没有则选图→上传→保存→提交一条龙
                if (pre?.isPhoto == true) {
                    CxPrimaryButton(
                        text = when {
                            submitting -> "提交中..."
                            photoBusy -> "处理中..."
                            manualPhotoId.isNotBlank() -> "提交拍照签到"
                            else -> "选择照片并签到"
                        },
                        onClick = {
                            if (manualPhotoId.isNotBlank()) {
                                doSubmit(
                                    photoObjectId = manualPhotoId,
                                    photoFilename = "auto.$manualPhotoType"
                                )
                            } else {
                                pickManualPhoto(submitAfter = true)
                            }
                        },
                        enabled = !busy && pre?.statusContent == null && pre?.canSubmit == true,
                        loading = submitting || photoBusy,
                        minHeight = 40.dp
                    )
                } else {
                    CxPrimaryButton(
                        text = if (submitting) "提交中..." else "提交签到",
                        onClick = { doSubmit() },
                        enabled = pre != null && !busy &&
                            pre?.statusContent == null && pre?.canSubmit == true,
                        loading = submitting,
                        minHeight = 40.dp
                    )
                }
            }
        },
        dismissButton = {
            CxSecondaryButton(
                text = "关闭",
                onClick = onDismiss,
                enabled = !busy,
                minHeight = 40.dp
            )
        }
    )

    LocationPickerOverlays(
        uiState = pickerUi,
        savedLocations = savedLocs,
        onPickSaved = { sl ->
            val sign = sl.toSignLocationOrNull()
            if (sign != null) {
                // 只回填全名与 6 位坐标，备注名绝不回填、绝不上传
                lat = sign.latitude
                lng = sign.longitude
                address = sign.text
                pickedPlace = null
                status = "已回填全名与坐标：${sl.displayTitle}"
            } else {
                status = "该已保存地点坐标无效，请重新选择"
            }
        },
        onOpenMap = {
            focusManager.clearFocus()
            keyboard?.hide()
            openMapPicker(lat, lng)
        }
    )
}