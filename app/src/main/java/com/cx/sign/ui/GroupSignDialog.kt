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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoCamera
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
import com.cx.sign.data.SignLog
import com.cx.sign.data.SignLogDao
import com.cx.sign.network.CxClient
import com.cx.sign.network.RequestPacer
import com.cx.sign.network.SignLocation
import com.cx.sign.network.SignResult
import com.cx.sign.network.SIGN_TYPE_PHOTO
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
    // 每次打开手动群聊签到窗口都是独立配置：不自动沿用上次成功签到保存的地点
    var lat by remember { mutableStateOf("") }
    var lng by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var pre by remember { mutableStateOf<com.cx.sign.network.GroupPreResult?>(null) }
    // 群聊手势 / 签到码：预检详情可能直接下发 signCode，未下发时由用户手绘或手动输入
    var signCode by remember { mutableStateOf("") }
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
    // 本次手动签到的照片凭证来源，用于缓存 objectId 失效时自动重传并清掉失效缓存
    var manualPhotoSourceHash by remember { mutableStateOf("") }
    var manualPhotoCacheAccount by remember { mutableStateOf("") }
    var manualPhotoReusedCache by remember { mutableStateOf(false) }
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

    // 统一提交逻辑（位置 / 普通 / 手势 / 签到码 / 拍照：使用已准备好的 objectId）
    fun doSubmit(photoObjectId: String? = null, photoFilename: String? = null) {
        val r = pre ?: run { status = "请先预检"; return }
        if (r.statusContent != null || !r.canSubmit) return
        if (r.isPhoto && photoObjectId.isNullOrBlank()) { status = "请先从相册选择拍照签到照片"; return }
        val needsCode = !r.isPhoto && !r.isLocation && (r.type == 3 || r.type == 5)
        val code = signCode.trim()
        if (needsCode && (code.isBlank() || (r.type == 3 && code.length < 4))) {
            status = if (r.type == 3) "请先绘制或输入至少 4 个点的手势轨迹" else "请先填写签到码"
            return
        }
        // 群聊“拍照+位置”签到可能同时 isPhoto 与 isLocation：位置不再是拍照签到的互斥分支
        val needsLocation = r.isLocation
        val location = if (needsLocation) {
            if (lat.isBlank() || lng.isBlank()) {
                status = if (r.isPhoto) "该群聊签到同时要求位置，请先填写签到地点经纬度" else "请先填写签到地点经纬度"
                return
            }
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
            RequestPacer.beginManualWindow(settings.phone)
            try {
                fun buildPhotoResult(oid: String?, filename: String?): String? =
                    if (!oid.isNullOrBlank() && !filename.isNullOrBlank())
                        """{"files":[{"name":"$filename","objectid":"$oid","type":"${filename.substringAfterLast('.', "jpg")}"}]}"""
                    else null
                suspend fun submitOnce(oid: String?, filename: String?): SignResult = withContext(Dispatchers.IO) {
                    client.groupSubmit(
                        realActiveId, submitChatId, settings.uid,
                        realname = settings.realname,
                        location = location,
                        objectId = oid,
                        photoResult = buildPhotoResult(oid, filename),
                        fid = settings.schoolId.ifBlank { "0" },
                        signCode = if (needsCode) code else null
                    )
                }
                var result = submitOnce(photoObjectId, photoFilename)
                // 复用的缓存 objectId 失效时，自动重传本地照片并重试一次（与手动课程拍照保持一致）
                if (!photoObjectId.isNullOrBlank() && manualPhotoReusedCache &&
                    isPhotoCredentialInvalidResult(result) && manualPhotoPath.isNotBlank()
                ) {
                    status = "缓存照片凭证已失效，重新上传照片..."
                    val fresh = runCatching {
                        val savedFallback = runCatching {
                            CxApp.instance.settings.getAutoSignConfig(settings.phone).availableGroupPhotoCredential()
                        }.getOrNull() ?: ("" to "")
                        reuploadStoredSignPhoto(
                            client = client,
                            uid = settings.uid,
                            cacheAccount = manualPhotoCacheAccount.ifBlank { settings.phone },
                            sourceFile = java.io.File(manualPhotoPath),
                            oldObjectId = photoObjectId.orEmpty(),
                            sourceHash = manualPhotoSourceHash,
                            fallbackObjectId = savedFallback.first,
                            fallbackLocalPath = savedFallback.second
                        )
                    }.getOrNull()
                    if (fresh != null) {
                        manualPhotoId = fresh.objectId
                        manualPhotoPath = fresh.localPath
                        manualPhotoReusedCache = false
                        result = submitOnce(fresh.objectId, "auto.${fresh.fileType}")
                    }
                }
                status = "结果: ${result.display}"
                runCatching {
                    logDao.insertAndTrim(
                        SignLog(
                            courseName = "群聊签到",
                            activityId = realActiveId,
                            activityName = when {
                                location != null -> "位置签到"
                                r.isPhoto -> "拍照签到"
                                r.type == 3 -> "手势签到"
                                r.type == 5 -> "签到码签到"
                                else -> "普通签到"
                            },
                            signType = when {
                                r.isPhoto -> SIGN_TYPE_PHOTO
                                location != null -> 4
                                r.type == 3 || r.type == 5 -> r.type
                                else -> 0
                            },
                            groupChatId = submitChatId.takeIf { it.isNotBlank() },
                            result = result.display,
                            phone = settings.phone
                        )
                    )
                }
                if (result == SignResult.SUCCESS || result == SignResult.ALREADY) onResult(result)
            } catch (e: Exception) {
                status = "提交失败: ${e.message}"
            } finally {
                RequestPacer.endManualWindow(settings.phone)
                submitting = false
            }
        }
    }

    /**
     * 从相册选照片并上传，仅保存本次手动群签弹窗的临时状态，不写入自动页默认设置。
     * submitAfter=true 时上传成功后立即用这张照片提交拍照签到；false 时只提前准备本次照片。
     * 云盘因账号未实名拒绝上传时，只读复用已保存的群聊照片凭证完成本次手动签到。
     */
    fun pickManualPhoto(submitAfter: Boolean) {
        if (photoBusy || submitting) return
        focusManager.clearFocus()
        keyboard?.hide()
        scope.launch {
            photoBusy = true
            RequestPacer.beginManualWindow(settings.phone)
            status = if (submitAfter) "请从相册选择照片..." else "请从相册选择提前准备的照片..."
            try {
                val savedPhoto = runCatching {
                    CxApp.instance.settings.getAutoSignConfig(settings.phone).availableGroupPhotoCredential()
                }.getOrNull() ?: ("" to "")
                val outcome = pickAndUploadSignPhoto(
                    client, settings.uid, "group_photo",
                    accountKey = settings.phone,
                    fallbackObjectId = savedPhoto.first,
                    fallbackLocalPath = savedPhoto.second
                )
                when (outcome) {
                    PhotoPickOutcome.Cancelled -> {
                        status = "已取消选择照片"
                    }
                    is PhotoPickOutcome.Failure -> {
                        status = "照片上传失败: ${outcome.message}"
                    }
                    is PhotoPickOutcome.Success -> {
                        manualPhotoId = outcome.photo.objectId
                        manualPhotoPath = outcome.photo.localPath
                        manualPhotoSourceHash = outcome.photo.sourceHash
                        manualPhotoCacheAccount = outcome.photo.cacheAccount
                        manualPhotoReusedCache = outcome.photo.reusedCache
                        val reused = outcome.photo.reusedSaved
                        val cached = outcome.photo.reusedCache
                        if (submitAfter) {
                            status = when {
                                reused -> "云盘上传受限，已复用已保存的群聊签到照片，提交签到..."
                                cached -> "已复用此前上传的照片凭证（未占用新云盘空间），提交签到..."
                                else -> "照片已上传，提交签到..."
                            }
                            doSubmit(
                                photoObjectId = outcome.photo.objectId,
                                photoFilename = "auto.${outcome.photo.fileType}"
                            )
                        } else {
                            status = when {
                                reused -> "云盘上传受限，已复用已保存的群聊签到照片（仅用于本次手动签到，关闭弹窗后失效）"
                                cached -> "已复用此前上传的照片凭证（仅用于本次手动签到，关闭弹窗后失效）"
                                else -> "照片已上传，仅用于本次手动签到（关闭弹窗后失效）"
                            }
                        }
                    }
                }
            } finally {
                RequestPacer.endManualWindow(settings.phone)
                photoBusy = false
            }
        }
    }

    val busy = loading || submitting || photoBusy
    val r = pre
    val statusTone = when {
        status.isBlank() -> null
        status.contains("失败") || status.contains("不正确") || status.contains("错误") ||
            status.contains("不可用") || status.contains("超时") -> SignColors.Danger
        status.contains("成功") || status.contains("结果: 签到成功") ||
            status.contains("已签到") || status.contains("已上传") -> SignColors.Success
        status.contains("已保存") || status.contains("识别") || status.contains("已准备") -> SignColors.Accent
        else -> null
    }
    val preLabel = when {
        r == null -> null
        r.statusContent != null -> "已签/已截止"
        !r.canSubmit -> "不可用"
        r.isPhoto -> "拍照签到"
        r.isLocation -> "位置签到"
        r.type == 3 -> "手势签到"
        r.type == 5 -> "签到码签到"
        else -> "普通签到"
    }
    val preTone = when {
        r == null -> SignColors.Info
        r.statusContent != null -> SignColors.Warning
        !r.canSubmit -> SignColors.Danger
        r.isPhoto -> SignColors.Rose
        r.isLocation -> SignColors.Teal
        r.type == 3 -> SignColors.Purple
        r.type == 5 -> SignColors.Warning
        else -> SignColors.Info
    }
    val codeRequired = r != null && !r.isPhoto && !r.isLocation && (r.type == 3 || r.type == 5)
    val codeInputValid = r == null || !(r.type == 3 || r.type == 5) || when (r.type) {
        3 -> signCode.trim().length >= 4 && signCode.trim().all { it in '1'..'9' }
        else -> signCode.trim().isNotBlank()
    }

    SignPopupDialog(
        title = "群聊签到",
        subtitle = "粘贴群签链接或填写 activeId，chatId 可留空自动识别",
        accent = SignColors.Info,
        icon = Icons.Filled.Forum,
        onDismiss = onDismiss,
        dismissEnabled = !busy,
        badge = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CxChip(text = "手动填写", color = SignColors.Info)
                if (r?.extractedChatId != null) {
                    CxChip(text = "已识别 chatId", color = SignColors.Cyan)
                }
            }
        },
        statusBar = if (status.isNotBlank()) {
            { CxNotice(message = status, tone = statusTone) }
        } else null,
        footer = {
            // 拍照签到：有已准备照片直接提交；没有则选图→上传→保存→提交一条龙
            if (r?.isPhoto == true) {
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
                    enabled = !busy && r.statusContent == null && r.canSubmit,
                    loading = submitting || photoBusy,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 48.dp
                )
            } else {
                CxPrimaryButton(
                    text = if (submitting) "提交中..." else "提交签到",
                    onClick = { doSubmit() },
                    enabled = r != null && !busy &&
                        r.statusContent == null && r.canSubmit && codeInputValid,
                    loading = submitting,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 48.dp
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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
                            RequestPacer.beginManualWindow(settings.phone)
                            try {
                                pre = withContext(Dispatchers.IO) {
                                    client.groupPreStuSign(realActiveId, realChatId, settings.uid)
                                }
                                val loaded = pre
                                val detectedChat = loaded?.extractedChatId
                                if (chatId.isBlank() && !detectedChat.isNullOrBlank()) chatId = detectedChat
                                if (loaded != null && (loaded.type == 3 || loaded.type == 5)) {
                                    signCode = loaded.signCode
                                }
                                status = "预检成功"
                            } catch (e: Exception) {
                                status = "预检失败: ${e.message}"
                            } finally {
                                RequestPacer.endManualWindow(settings.phone)
                                loading = false
                            }
                        }
                    },
                    enabled = !busy && activeId.isNotBlank(),
                    loading = loading,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
                CxSecondaryButton(
                    text = "关闭",
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        SignDialogSection(
            title = "群签到信息",
            icon = Icons.Filled.Edit,
            accent = SignColors.Accent
        ) {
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
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = CxColors.SurfaceAlt,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "如何获取 activeId",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SignColors.Accent
                    )
                    Text(
                        text = "1. 打开学习通群聊中的群签到活动页面（活动需正在进行）；\n" +
                            "2. 复制活动页面的完整链接（形如 ...preSign?activeId=123456&chatId=789...）；\n" +
                            "3. 将整段链接粘贴到上方 activeId：软件会自动提取 activeId 与 chatId；也可只填数字 activeId，chatId 留空由「预检」自动识别。\n" +
                            "获取步骤详见「设置 → 帮助」。",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = CxColors.TextSecondary
                    )
                }
            }
        }

        if (r == null) {
            SignDialogSection(
                title = "操作步骤",
                icon = Icons.Filled.Info,
                accent = SignColors.Accent
            ) {
                Text(
                    "1. 填写 activeId（可直接粘贴群签链接；可选 chatId）\n" +
                        "2. 点击「预检」确认签到类型与要求\n" +
                        "3. 按提示补充地点或照片后提交签到",
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = CxColors.TextSecondary
                )
            }
        } else {
            SignDialogSection(
                title = "预检结果",
                icon = Icons.Filled.CheckCircle,
                accent = SignColors.Accent,
                trailing = { CxChip(text = preLabel.orEmpty(), color = preTone) }
            ) {
                when {
                    r.statusContent != null -> Text(
                        text = "状态：${r.statusContent}",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = SignColors.Warning
                    )
                    !r.canSubmit -> Text(
                        text = "提交入口不可用，当前无法提交群签到。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = SignColors.Danger
                    )
                    r.isPhoto -> Text(
                        text = "该群签名为拍照签到，需要先从相册选择一张本次签到的照片并上传。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = CxColors.TextPrimary
                    )
                    r.isLocation -> Text(
                        text = "该群签名为位置签到，请在下方确认签到地点后提交。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = CxColors.TextPrimary
                    )
                    r.type == 3 -> Text(
                        text = if (r.signCode.isNotBlank()) "该群签名为手势签到，已从服务端获取手势码，可直接提交或重新绘制。"
                        else "该群签名为手势签到，请在下方九宫格中绘制或输入手势轨迹后提交。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = CxColors.TextPrimary
                    )
                    r.type == 5 -> Text(
                        text = if (r.signCode.isNotBlank()) "该群签名为签到码签到，已从服务端获取签到码，可直接提交或修改。"
                        else "该群签名为签到码签到，请在下方填写签到码后提交。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = CxColors.TextPrimary
                    )
                    else -> Text(
                        text = "普通签到，无需填写地点或照片，可直接提交。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = CxColors.TextPrimary
                    )
                }
                if (r.extractedChatId != null) {
                    Text(
                        "已自动识别 chatId=${r.extractedChatId}",
                        fontSize = 12.sp,
                        color = SignColors.Cyan
                    )
                }
            }
        }

        if (codeRequired && r != null) {
            SignDialogSection(
                title = if (r.type == 3) "手势连线" else "签到码",
                icon = Icons.Filled.Edit,
                accent = if (r.type == 3) SignColors.Purple else SignColors.Warning
            ) {
                if (r.type == 3) {
                    GesturePatternPad(
                        value = signCode,
                        onValueChange = { signCode = it },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "也可在下方手动输入手势轨迹（1~9，如 1478963）",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary
                    )
                }
                CxTextField(
                    value = signCode,
                    onValueChange = { signCode = it },
                    label = if (r.type == 3) "手势轨迹" else "签到码",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (r != null && r.isLocation) {
            SignLocationSection(
                lat = lat,
                lng = lng,
                address = address,
                pickedPlace = pickedPlace,
                savedCount = savedLocs.size,
                onLatChange = { lat = it; pickedPlace = null },
                onLngChange = { lng = it; pickedPlace = null },
                onAddressChange = { address = it; pickedPlace = null },
                onOpenMap = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    openMapPicker(lat, lng)
                },
                onOpenSaved = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    pickerUi.showSavedSheet = true
                },
                onClearPicked = { pickedPlace = null },
                onSavePicked = { pickerUi.prepareSaveFromPlace(pickedPlace!!) },
                onSaveCurrent = {
                    if (!pickerUi.prepareSaveManual(address, lat, lng)) {
                        status = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                    }
                },
                enabled = !busy,
                detailHint = "位置签到为必填项；可直接使用已保存地点，或通过百度地图选点 / 手动填写 BD-09 坐标。"
            )
        }

        if (r?.isPhoto == true) {
            SignDialogSection(
                title = "拍照签到照片",
                icon = Icons.Filled.PhotoCamera,
                accent = SignColors.Rose,
                trailing = {
                    CxChip(
                        text = if (manualPhotoId.isNotBlank()) "已准备" else "未选择",
                        color = if (manualPhotoId.isNotBlank()) SignColors.Success else SignColors.Rose
                    )
                }
            ) {
                Text(
                    "这里的照片只用于本次手动群聊签到，不会使用或修改自动页默认设置；关闭弹窗后需要重新选择。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = CxColors.TextTertiary
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = CxColors.Surface,
                    border = BorderStroke(
                        1.dp,
                        if (manualPhotoId.isNotBlank()) SignColors.Success.copy(alpha = 0.40f) else CxColors.Border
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
                                minHeight = 38.dp,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }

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