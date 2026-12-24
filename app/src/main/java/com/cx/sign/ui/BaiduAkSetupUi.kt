package com.cx.sign.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.data.BaiduAkStore
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import java.security.MessageDigest

private const val BAIDU_CONSOLE_URL = "https://lbsyun.baidu.com/apiconsole/key"
private const val BAIDU_SEARCH_KEYWORDS = "百度地图开放平台 创建应用 Android SDK AK SHA1 教程"

data class AppSignatureInfo(
    val packageName: String,
    val sha1: String
)

/** 读取当前安装包的包名与签名 SHA1（用于引导用户在百度控制台创建 AK）。 */
fun readAppSignatureInfo(context: Context): AppSignatureInfo {
    val pkg = context.packageName
    val sha1 = runCatching {
        val pm = context.packageManager
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                signingInfo.apkContentsSigners.takeIf { it.isNotEmpty() }
                    ?: signingInfo.signingCertificateHistory
            } else {
                null
            }
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        }
        val cert = signatures?.firstOrNull() ?: return@runCatching ""
        val digest = MessageDigest.getInstance("SHA-1").digest(cert.toByteArray())
        digest.joinToString(":") { byte ->
            (byte.toInt() and 0xFF).toString(16).padStart(2, '0').uppercase()
        }
    }.getOrDefault("")
    return AppSignatureInfo(pkg, sha1.ifBlank { "读取失败" })
}

private fun copyText(context: Context, label: String, value: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
    }
}

internal fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        copyText(context, "链接", url)
        Toast.makeText(context, "未找到浏览器，已复制链接", Toast.LENGTH_SHORT).show()
    }
}

/** 设置弹层中使用的「百度地图 AK」引导与填写面板。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BaiduAkSetupSheet(
    initialAk: String,
    onDismiss: () -> Unit,
    onAkSaved: (String) -> Unit,
    onAkCleared: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = CxColors.Surface,
        contentColor = CxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        scrimColor = CxColors.Scrim,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(CxColors.BorderStrong)
            )
        }
    ) {
        BaiduAkSetupContent(
            initialAk = initialAk,
            onAkSaved = onAkSaved,
            onAkCleared = onAkCleared,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
        )
    }
}

/**
 * 用户自备百度地图 AK 的操作指引：
 * 1. 提供当前安装包的包名与 SHA1（一键复制）；
 * 2. 小字步骤说明如何打开百度地图开放平台、搜索教程并创建 Android SDK AK；
 * 3. 明确列出必须启用的服务（地图 SDK、地点检索、逆地理编码）；
 * 4. 粘贴 AK 后加密保存到本机，由调用方负责初始化地图。
 */
@Composable
fun BaiduAkSetupContent(
    initialAk: String,
    onAkSaved: (String) -> Unit,
    onAkCleared: () -> Unit,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
    saveButtonLabel: String = "保存 AK"
) {
    val context = LocalContext.current
    val signature = remember { readAppSignatureInfo(context) }
    var savedAk by remember(initialAk) { mutableStateOf(initialAk) }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var showAk by remember { mutableStateOf(false) }

    fun saveAk() {
        val ak = BaiduAkStore.normalize(input)
        when {
            ak.isBlank() -> error = "请粘贴从百度地图开放平台复制的 AK"
            !BaiduAkStore.isValidFormat(ak) ->
                error = "AK 格式不正确：通常为 32 位字母或数字，请检查是否复制完整"
            else -> {
                val ok = BaiduAkStore.save(context, ak)
                if (!ok) {
                    error = "保存失败，请重试"
                } else {
                    savedAk = ak
                    input = ""
                    error = null
                    onAkSaved(ak)
                    Toast.makeText(context, "AK 已保存", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun clearAk() {
        BaiduAkStore.clear(context)
        savedAk = ""
        input = ""
        error = null
        onAkCleared()
        Toast.makeText(context, "已清除本机 AK", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showTitle) {
            Column {
                Text(
                    text = "启用百度地图",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "软件不内置任何百度 AK。请用你自己的百度地图开放平台 AK，按下面 3 步操作即可启用地图选点、地点搜索和逆地理编码。",
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary,
                    lineHeight = 18.sp
                )
            }
        }

        if (savedAk.isNotBlank()) {
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(12.dp),
                background = CxColors.AccentSoft,
                borderColor = CxColors.Accent.copy(alpha = 0.35f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("当前已保存 AK", fontSize = 11.sp, color = CxColors.TextSecondary)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = BaiduAkStore.mask(savedAk),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            color = CxColors.TextPrimary
                        )
                    }
                    CxChip(text = "已配置", color = SignColors.Success)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "AK 仅加密保存在本机。需要更换时，在下方粘贴新的 AK 保存即可。",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary,
                    lineHeight = 16.sp
                )
            }
        }

        GuideCard(number = "1", title = "复制包名和签名 SHA1") {
            Text(
                text = "在百度控制台创建「Android SDK」应用时需要填写这两项，点击右侧「复制」即可。",
                fontSize = 12.sp,
                color = CxColors.TextSecondary,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            CopyValueRow(
                label = "包名（必须一致）",
                value = signature.packageName,
                onCopy = { copyText(context, "包名", signature.packageName) }
            )
            Spacer(Modifier.height(6.dp))
            CopyValueRow(
                label = "签名 SHA1（必须一致）",
                value = signature.sha1,
                onCopy = { copyText(context, "签名 SHA1", signature.sha1) }
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "把 SHA1 填入「发布版SHA1」或「调试版SHA1」均可（建议两项填同一个值）。如果以后更换安装包签名，需要回到百度控制台更新 SHA1。",
                fontSize = 11.sp,
                color = CxColors.TextTertiary,
                lineHeight = 16.sp
            )
        }

        GuideCard(number = "2", title = "去百度开放平台创建 AK") {
            Text(
                text = "可在浏览器或百度搜索「百度地图开放平台 创建应用 AK」找到官方教程；也可以直接点下方按钮进入控制台。按页面提示登录 / 注册百度账号并完成实名认证。",
                fontSize = 12.sp,
                color = CxColors.TextSecondary,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            GuideStepLine("1", "进入「控制台 → 应用管理 → 我的应用 → 创建应用」。")
            GuideStepLine("2", "应用类型选择「Android SDK」，应用名称随意；包名、SHA1 粘贴第 1 步复制的内容。")
            GuideStepLine("3", "在「启用服务」中勾选下方列出的必需服务；定位、导航、路线规划等本软件用不到，不必勾选。")
            GuideStepLine("4", "提交后复制「访问应用（AK）」处的 AK（通常是一串 32 位字母或数字）。")

            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = CxColors.SurfaceAlt,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "创建 AK 时必须启用的服务",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.Accent
                    )
                    ServiceHintRow(
                        name = "地图 SDK",
                        badge = "必需",
                        badgeColor = SignColors.Success,
                        description = "显示底图、拖动和点选位置（控制台若显示为「Android 地图 SDK」请勾选它）"
                    )
                    ServiceHintRow(
                        name = "地点检索",
                        badge = "必需",
                        badgeColor = SignColors.Success,
                        description = "输入关键词搜索地点和输入联想（POI 搜索）"
                    )
                    ServiceHintRow(
                        name = "逆地理编码",
                        badge = "必需",
                        badgeColor = SignColors.Success,
                        description = "点击地图后解析省市区、街道和地点全名"
                    )
                    ServiceHintRow(
                        name = "定位 SDK / 导航 SDK / 路线规划 / 天气 / 地理编码",
                        badge = "不用勾选",
                        badgeColor = CxColors.TextTertiary,
                        description = "本软件不调用这些服务，保持不勾选可减少配额消耗"
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CxPrimaryButton(
                    text = "打开开放平台",
                    onClick = { openExternalUrl(context, BAIDU_CONSOLE_URL) },
                    modifier = Modifier.weight(1f),
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    minHeight = 42.dp
                )
                CxSecondaryButton(
                    text = "搜索教程",
                    onClick = {
                        openExternalUrl(
                            context,
                            "https://www.baidu.com/s?wd=" + Uri.encode(BAIDU_SEARCH_KEYWORDS)
                        )
                    },
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.Search,
                    minHeight = 42.dp
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "手机上不好操作时：先复制上面的包名和 SHA1，发到电脑上创建 AK，再把 AK 发回手机粘贴即可。",
                fontSize = 11.sp,
                color = CxColors.TextTertiary,
                lineHeight = 16.sp
            )
        }

        GuideCard(number = "3", title = "粘贴 AK 并保存") {
            CxTextField(
                value = input,
                onValueChange = {
                    input = it.trim().take(128)
                    error = null
                },
                label = "百度地图 AK",
                placeholder = "粘贴从百度控制台复制的 AK",
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done
                ),
                visualTransformation = if (showAk) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showAk = !showAk }) {
                        Icon(
                            imageVector = if (showAk) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showAk) "隐藏 AK" else "显示 AK",
                            tint = CxColors.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            error?.let {
                Spacer(Modifier.height(8.dp))
                CxNotice(message = it, tone = SignColors.Danger)
            }
            Spacer(Modifier.height(10.dp))
            CxPrimaryButton(
                text = if (savedAk.isBlank()) saveButtonLabel else "更换并保存 AK",
                onClick = { saveAk() },
                enabled = input.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                minHeight = 46.dp
            )
            if (savedAk.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                CxTextButton(
                    text = "清除本机 AK",
                    onClick = { clearAk() },
                    modifier = Modifier.fillMaxWidth(),
                    color = SignColors.Danger
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (saveButtonLabel.contains("启用")) {
                    "保存后会立即用你的 AK 初始化百度地图，并自动检查地图与地点检索是否可用。"
                } else {
                    "保存后会在打开「百度地图选点」时自动用你的 AK 初始化并验证；若提示鉴权失败，请检查包名、SHA1 及必需服务是否勾选。"
                },
                fontSize = 11.sp,
                color = CxColors.TextTertiary,
                lineHeight = 16.sp
            )
        }

        Text(
            text = "AK 使用 Android Keystore 加密后仅保存在本机，不上传服务器；请勿把 AK 分享给他人，泄露后可在百度控制台重置。启用百度地图即表示同意《百度地图开放平台服务协议》与《百度地图隐私政策》，搜索词与地图坐标会发送给百度用于返回地点结果。",
            fontSize = 11.sp,
            color = CxColors.TextTertiary,
            lineHeight = 16.sp
        )
    }
}

@Composable
private fun GuideCard(
    number: String,
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    CxCard(
        modifier = Modifier.fillMaxWidth(),
        padding = PaddingValues(14.dp),
        background = CxColors.Surface,
        borderColor = CxColors.Border
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(CxColors.AccentSoft),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = number,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.Accent
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary
            )
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun CopyValueRow(
    label: String,
    value: String,
    onCopy: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 10.sp, color = CxColors.TextTertiary)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = value,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = CxColors.TextPrimary,
                    lineHeight = 16.sp
                )
            }
            CxTextButton(
                text = "复制",
                onClick = onCopy,
                color = CxColors.Accent
            )
        }
    }
}

@Composable
private fun GuideStepLine(number: String, text: String) {
    Row(
        modifier = Modifier.padding(bottom = 5.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = "$number.",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = CxColors.Accent,
            modifier = Modifier.width(18.dp)
        )
        Text(
            text = text,
            fontSize = 12.sp,
            color = CxColors.TextSecondary,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ServiceHintRow(
    name: String,
    badge: String,
    badgeColor: androidx.compose.ui.graphics.Color,
    description: String
) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(4.dp)
                .clip(CircleShape)
                .background(badgeColor)
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextPrimary,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(6.dp))
                CxChip(text = badge, color = badgeColor)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                fontSize = 11.sp,
                color = CxColors.TextSecondary,
                lineHeight = 15.sp
            )
        }
    }
}