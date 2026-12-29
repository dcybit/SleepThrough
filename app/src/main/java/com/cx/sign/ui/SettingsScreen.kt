package com.cx.sign.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.CxApp
import com.cx.sign.data.FaceReferenceStore
import com.cx.sign.data.LocalGalleryState
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.DeviceIdentity
import com.cx.sign.network.UpdateChecker
import com.cx.sign.network.UpdateInfo
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val GITHUB_URL = "https://github.com/dcybit/SleepThrough"

/** 设置页：百度地图 AK 配置详情入口、检查更新与 GitHub 项目地址。 */
@Composable
fun SettingsScreen(
    baiduAkConfigured: Boolean,
    onBack: () -> Unit,
    onOpenBaiduAk: () -> Unit
) {
    var showGallery by rememberSaveable { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var showFaceRefs by rememberSaveable { mutableStateOf(false) }

    // ---------- 人脸校验参考照（按当前账号隔离保存于私有目录） ----------
    val currentAccountKey = remember { DeviceIdentity.currentAccountKey() }
    val faceRefsStore = CxApp.instance.faceRefs
    var faceRefCount by remember { mutableStateOf(faceRefsStore.count(currentAccountKey)) }

    if (showHelp) {
        HelpScreen(onBack = { showHelp = false })
        return
    }
    if (showGallery) {
        LocalGalleryScreen(onBack = { showGallery = false })
        return
    }
    if (showFaceRefs) {
        FaceReferenceScreen(
            accountKey = currentAccountKey,
            onBack = {
                showFaceRefs = false
                faceRefCount = faceRefsStore.count(currentAccountKey)
            }
        )
        return
    }
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gallery by CxApp.instance.gallery.state.collectAsState(initial = LocalGalleryState())
    var importingGallery by remember { mutableStateOf(false) }
    var galleryMessage by remember { mutableStateOf<String?>(null) }
    var galleryMessageTone by remember { mutableStateOf<Color?>(null) }

    var importingFaceRefs by remember { mutableStateOf(false) }
    var faceRefMessage by remember { mutableStateOf<String?>(null) }
    var faceRefTone by remember { mutableStateOf<Color?>(null) }
    val faceRefImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(FaceReferenceStore.MAX_IMAGES)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importingFaceRefs = true
            faceRefMessage = null
            val remaining = (FaceReferenceStore.MAX_IMAGES - faceRefsStore.count(currentAccountKey)).coerceAtLeast(0)
            var added = 0
            var failed = 0
            if (remaining == 0) {
                failed = uris.size
            } else {
                withContext(Dispatchers.IO) {
                    for (uri in uris.take(remaining)) {
                        val ok = faceRefsStore.importUri(context.contentResolver, currentAccountKey, uri)
                        if (ok) added++ else failed++
                    }
                }
                if (uris.size > remaining) failed += uris.size - remaining
            }
            faceRefCount = faceRefsStore.count(currentAccountKey)
            importingFaceRefs = false
            faceRefTone = if (added > 0 && failed == 0) SignColors.Success else SignColors.Warning
            faceRefMessage = when {
                remaining == 0 -> "最多保存 ${FaceReferenceStore.MAX_IMAGES} 张人脸参考照，请先删除后再导入"
                added == 0 -> "导入失败：所选图片无法读取或解码，请换一张清晰的本人正脸照"
                failed == 0 -> "已导入 $added 张人脸参考照"
                else -> "已导入 $added 张，另有 $failed 张未导入"
            }
        }
    }
    val galleryImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(50)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importingGallery = true
            galleryMessage = null
            val result = withContext(Dispatchers.IO) {
                CxApp.instance.gallery.importUris(context.contentResolver, uris, "")
            }
            importingGallery = false
            val compressSuffix = if (result.compressed > 0) "（其中 ${result.compressed} 张超过 50KB 已自动压缩）" else ""
            var msg = when {
                result.added == 0 && result.failed == 0 -> "未选择图片"
                result.failed == 0 -> "已从系统相册导入 ${result.added} 张图片到本地图库$compressSuffix"
                result.added == 0 -> "导入失败：${result.failed} 张图片无法读取或无法压缩到 50KB 以内"
                else -> "已导入 ${result.added} 张$compressSuffix，另有 ${result.failed} 张失败"
            }
            galleryMessageTone = if (result.failed > 0) SignColors.Warning else SignColors.Success
            // 学习通 7.1.0 起不再提前把图库照片预上传云盘：本地图库只保存本机图片，签到提交前再现场生成新凭证上传
            galleryMessage = msg + if (result.added > 0) "\n照片仅保存在本地图库，签到提交时现场生成新凭证上传" else ""
        }
    }
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty().ifBlank { "未知" }
    }
    var checking by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    var updateTone by remember { mutableStateOf<Color>(SignColors.Success) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }

    fun checkUpdate() {
        if (checking) return
        scope.launch {
            checking = true
            updateMessage = null
            updateInfo = null
            if (!CxHttpClient.isNetworkAvailable()) {
                updateMessage = "检查更新失败：设备当前没有可用网络，请连上网络后重试"
                updateTone = SignColors.Danger
                checking = false
                return@launch
            }
            try {
                val info = UpdateChecker.fetchLatest()
                val cmp = UpdateChecker.compareVersions(info.versionName, versionName)
                when {
                    cmp > 0 -> {
                        updateInfo = info
                        updateMessage = "发现新版本 ${info.tagName}（本地 v$versionName → 线上 v${info.versionName}）"
                        updateTone = SignColors.Success
                    }
                    cmp == 0 -> {
                        updateMessage = "当前已是最新版本（本地 v$versionName = GitHub Release ${info.tagName}）"
                        updateTone = SignColors.Success
                    }
                    else -> {
                        updateMessage = "无需更新：本地 v$versionName 高于 GitHub 最新 Release ${info.tagName}"
                        updateTone = SignColors.Success
                    }
                }
            } catch (e: Exception) {
                updateMessage = "检查更新失败：${describeUpdateError(e)}"
                updateTone = SignColors.Danger
            } finally {
                checking = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CxColors.Background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = CxColors.TextPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "设置",
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "通用",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextSecondary,
                modifier = Modifier.padding(start = 4.dp)
            )

            // ---------- 本地图库 ----------
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(14.dp),
                background = CxColors.Surface
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CxColors.AccentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PhotoLibrary,
                            contentDescription = null,
                            tint = SignColors.Accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "本地图库",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "签到选图时从这里选择",
                            fontSize = 12.sp,
                            color = CxColors.TextSecondary
                        )
                    }
                    CxChip(
                        text = if (gallery.images.isEmpty()) "空" else "${gallery.images.size} 张",
                        color = if (gallery.images.isEmpty()) CxColors.TextTertiary else SignColors.Accent
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CxPrimaryButton(
                        text = if (importingGallery) "导入中..." else "系统相册导入",
                        onClick = {
                            galleryImportLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        loading = importingGallery,
                        enabled = !importingGallery,
                        icon = Icons.Filled.Add,
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                    CxSecondaryButton(
                        text = "打开本地图库",
                        onClick = { showGallery = true },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                }
                galleryMessage?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    CxNotice(message = msg, tone = galleryMessageTone)
                }
            }

            // ---------- 人脸校验参考照 ----------
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(14.dp),
                background = CxColors.Surface
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CxColors.AccentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Person,
                            contentDescription = null,
                            tint = SignColors.Accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "人脸校验参考照",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "人脸签到选图时从这里选择",
                            fontSize = 12.sp,
                            color = CxColors.TextSecondary
                        )
                    }
                    CxChip(
                        text = if (faceRefCount == 0) "空" else "$faceRefCount 张",
                        color = if (faceRefCount == 0) CxColors.TextTertiary else SignColors.Accent
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CxPrimaryButton(
                        text = if (importingFaceRefs) "导入中..." else "系统相册导入",
                        onClick = {
                            faceRefImportLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        loading = importingFaceRefs,
                        enabled = !importingFaceRefs,
                        icon = Icons.Filled.Add,
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                    CxSecondaryButton(
                        text = "打开人脸参考照",
                        onClick = { showFaceRefs = true },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                }
                faceRefMessage?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    CxNotice(message = msg, tone = faceRefTone)
                }
            }

            // ---------- 百度地图 AK（从账号切换栏迁移到这里） ----------
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenBaiduAk,
                padding = PaddingValues(14.dp),
                background = if (baiduAkConfigured) CxColors.Surface else CxColors.SurfaceAlt,
                borderColor = if (baiduAkConfigured) CxColors.Border else SignColors.Warning.copy(alpha = 0.35f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CxColors.AccentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.LocationOn,
                            contentDescription = null,
                            tint = if (baiduAkConfigured) SignColors.Accent else SignColors.Warning,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "百度地图 AK",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (baiduAkConfigured) "点击查看配置详情、更换或清除 AK" else "未配置，点击查看获取与填写方法",
                            fontSize = 12.sp,
                            color = CxColors.TextSecondary
                        )
                    }
                    CxChip(
                        text = if (baiduAkConfigured) "已配置" else "未配置",
                        color = if (baiduAkConfigured) SignColors.Success else SignColors.Warning
                    )
                }
            }

            // ---------- 帮助 ----------
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = { showHelp = true },
                padding = PaddingValues(14.dp),
                background = CxColors.Surface
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CxColors.AccentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.HelpOutline,
                            contentDescription = null,
                            tint = SignColors.Accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "帮助",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "经纬度与群聊 activeId 获取方式",
                            fontSize = 12.sp,
                            color = CxColors.TextSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowRight,
                        contentDescription = "打开帮助",
                        tint = CxColors.TextTertiary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // ---------- GitHub 项目地址 ----------
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = { openExternalUrl(context, GITHUB_URL) },
                padding = PaddingValues(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CxColors.AccentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Code,
                            contentDescription = null,
                            tint = SignColors.Accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "GitHub 项目地址",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = GITHUB_URL,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = SignColors.Accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "打开 GitHub 项目地址",
                        tint = CxColors.TextTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // ---------- 检查更新（固定在页面最底部） ----------
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CxColors.AccentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SystemUpdate,
                            contentDescription = null,
                            tint = SignColors.Accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "检查更新",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "从 GitHub Releases 检查最新版本",
                            fontSize = 12.sp,
                            color = CxColors.TextSecondary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "当前版本 v$versionName",
                            fontSize = 11.sp,
                            color = CxColors.TextTertiary
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                CxPrimaryButton(
                    text = if (checking) "正在检查更新..." else "检查更新",
                    onClick = { checkUpdate() },
                    modifier = Modifier.fillMaxWidth(),
                    loading = checking,
                    icon = Icons.Filled.Refresh,
                    minHeight = 44.dp
                )
                updateMessage?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    CxNotice(message = msg, tone = updateTone)
                }
            }

            Text(
                text = "SleepThrough（睡觉通）\n百度地图 AK 仅加密保存在本机，不会上传服务器。",
                fontSize = 11.sp,
                color = CxColors.TextTertiary,
                lineHeight = 16.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
    }

    updateInfo?.let { info ->
        CxCompactDialog(
            title = "发现新版本 ${info.tagName}",
            subtitle = "当前本地版本 v$versionName",
            icon = Icons.Filled.SystemUpdate,
            accent = SignColors.Accent,
            onDismiss = { updateInfo = null },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CxSecondaryButton(
                        text = "稍后再说",
                        onClick = { updateInfo = null },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                    CxPrimaryButton(
                        text = "前往下载",
                        onClick = {
                            updateInfo = null
                            openExternalUrl(context, info.htmlUrl)
                        },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (info.releaseName.isNotBlank() && info.releaseName != info.tagName) {
                    Text(
                        text = info.releaseName,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = CxColors.TextPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Text(
                    text = info.releaseNotes.ifBlank { "前往 GitHub Releases 查看更新内容并下载最新安装包。" },
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = CxColors.TextSecondary
                )
            }
        }
    }
}

private fun describeUpdateError(e: Throwable): String = when (e) {
    is java.net.UnknownHostException -> "无法连接 GitHub，请检查网络后重试"
    is java.net.SocketTimeoutException -> "连接 GitHub 超时，请检查网络后重试"
    is java.net.ConnectException -> "无法连接 GitHub，请检查网络后重试"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
}