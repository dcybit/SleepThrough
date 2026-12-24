@file:OptIn(ExperimentalLayoutApi::class)

package com.cx.sign.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cx.sign.CxApp
import com.cx.sign.data.AccountRoles
import com.cx.sign.data.AccountState
import com.cx.sign.data.AutoSignConfig
import com.cx.sign.data.AutoSignExportPayload
import com.cx.sign.data.AutoSignImportParseResult
import com.cx.sign.data.AutoSignSchedule
import com.cx.sign.data.AutoSignShare
import com.cx.sign.data.AutoSignSlot
import com.cx.sign.data.ParsedAutoSignShare
import com.cx.sign.data.SavedAccount
import com.cx.sign.data.SavedLocation
import com.cx.sign.data.SavedLocationCodec
import com.cx.sign.data.SignOutSchedule
import com.cx.sign.data.validateAutoSignStart
import com.cx.sign.service.AutoSignRuntime
import com.cx.sign.service.RefreshService
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * 自动签到主页面：
 * - 主体是「每周计划」：星期选择 + 当天时间段卡片列表（时间、课程/群聊开关、独立/默认模式、
 *   生效地点、已选照片缩略图、各自刷新间隔）；
 * - 运行状态是次要信息：固定在页面底部的紧凑运行条（状态 + 下次刷新 + 开启/关闭按钮）；
 * - 每个时间段点开独立设置弹窗，可全方位设置地点/照片/间隔/开关，或复用默认设置；
 * - 课程与群聊签到不再有单独的顶层设置页，全部收敛到时间段与「默认设置」。
 */
@Composable
fun AutoSignTab(
    accountState: AccountState,
    context: Context
) {
    val settings = CxApp.instance.settings
    val accounts by settings.accounts.collectAsState(initial = emptyList())
    val configs by settings.autoSignConfigs.collectAsState(initial = emptyMap())
    val statuses by AutoSignRuntime.statuses.collectAsState()
    val enabledPhones by settings.autoEnabledPhones.collectAsState(initial = emptySet())
    val currentAcc = accounts.firstOrNull { it.phone == accountState.phone }
    val isSecondary = currentAcc?.isSecondary == true || accountState.isSecondary
    if (isSecondary) {
        SecondaryAutoPanel(
            accountState = accountState,
            accounts = accounts,
            configs = configs,
            statuses = statuses,
            enabledPhones = enabledPhones,
            context = context
        )
    } else {
        PrimaryAutoContent(accountState = accountState, context = context)
    }
}

/**
 * 副账号进入「自动」页：
 * - 明确提示副账号不支持自动化（仅支持手动签到）；
 * - 展示并可控制所有主账号的自动化详情（开启/关闭、进入主账号的自动化设置）；
 * - 不展示、不允许开启或设置副账号自身的自动化。
 */
@Composable
private fun SecondaryAutoPanel(
    accountState: AccountState,
    accounts: List<SavedAccount>,
    configs: Map<String, AutoSignConfig>,
    statuses: Map<String, AutoSignRuntime.Status>,
    enabledPhones: Set<String>,
    context: Context
) {
    val settings = CxApp.instance.settings
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf<String?>(null) }
    var startError by remember { mutableStateOf<String?>(null) }
    var controlPhone by remember { mutableStateOf<String?>(null) }
    val mainAccounts = accounts.filter { it.isMain }

    val controlling = controlPhone?.let { phone -> mainAccounts.firstOrNull { it.phone == phone } }
    if (controlling != null) {
        val controlState = AccountState(
            phone = controlling.phone,
            password = "",
            realname = controlling.realname,
            uid = controlling.uid,
            schoolId = controlling.schoolId,
            cookiesJson = "",
            role = AccountRoles.MAIN
        )
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CxTextButton(
                    text = "← 返回主账号列表",
                    onClick = { controlPhone = null },
                    color = SignColors.Accent
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "正在控制主账号：${controlling.displayName}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                PrimaryAutoContent(
                    accountState = controlState,
                    context = context,
                    isControlMode = true
                )
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RiskGuardBanner(accountKey = accountState.phone)

        Text(
            "自动签到",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = CxColors.TextPrimary
        )

        CxCard(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(14.dp),
            background = SignColors.Warning.copy(alpha = 0.10f),
            borderColor = SignColors.Warning.copy(alpha = 0.45f)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CxChip(text = "副账号", color = SignColors.Warning)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = accountState.realname.ifBlank { maskPhone(accountState.phone) },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "副账号不支持自动化，仅支持手动签到。",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "你可以在下方查看当前主账号们的自动化详情，并控制主账号的开启/关闭与设置；" +
                        "不能开启或设置自身副账号及其他副账号的自动化。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = CxColors.TextSecondary
                )
            }
        }

        notice?.let { msg ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                CxNotice(
                    message = msg,
                    modifier = Modifier.weight(1f),
                    tone = if (msg.contains("失败") || msg.contains("不能") || msg.contains("未设置") ||
                        msg.contains("请先") || msg.contains("未开启")
                    ) SignColors.Warning else SignColors.Accent
                )
                IconButton(onClick = { notice = null }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "关闭提示",
                        tint = CxColors.TextTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "主账号自动化",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${mainAccounts.size} 个主账号",
                fontSize = 11.sp,
                color = CxColors.TextTertiary,
                modifier = Modifier.weight(1f)
            )
        }

        if (mainAccounts.isEmpty()) {
            CxEmptyState(
                title = "还没有主账号",
                hint = "请先在登录页把某个已保存账号的类型标签切换为主账号（或在添加账号时选择主账号），再回到这里开启自动化"
            )
        } else {
            mainAccounts.forEach { acc ->
                val cfg = configs[acc.phone] ?: AutoSignConfig()
                val st = statuses[acc.phone] ?: AutoSignRuntime.Status()
                val enabled = acc.phone in enabledPhones
                val enabledSlots = cfg.slots.count { it.courseActive || it.groupActive }
                val courseMinutes = cfg.defaultCourse.intervalSec
                val groupMinutes = cfg.defaultGroup.intervalSec
                CxCard(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CxAvatar(text = acc.initial, size = 36.dp, color = SignColors.avatarColor(acc.phone))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = acc.displayName,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CxColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    CxChip(text = "主账号", color = SignColors.Success)
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = maskPhone(acc.phone),
                                    fontSize = 11.sp,
                                    color = CxColors.TextSecondary
                                )
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        val normalized = cfg.normalized()
                                        val check = validateAutoSignStart(normalized)
                                        if (check.error != null) {
                                            startError = "${acc.displayName}：${check.error}"
                                        } else {
                                            scope.launch {
                                                try {
                                                    settings.saveAutoSignConfig(acc.phone, normalized)
                                                    settings.setAutoSignEnabled(acc.phone, true)
                                                    RefreshService.syncWithEnabled(context)
                                                    val warn = check.warning?.let { "；$it" } ?: ""
                                                    notice = "已开启主账号 ${acc.displayName} 的自动签到$warn"
                                                } catch (e: Exception) {
                                                    startError = "开启失败：${e.message ?: "未知错误"}"
                                                }
                                            }
                                        }
                                    } else {
                                        scope.launch {
                                            settings.setAutoSignEnabled(acc.phone, false)
                                            RefreshService.syncWithEnabled(context)
                                            notice = "已关闭主账号 ${acc.displayName} 的自动签到"
                                        }
                                    }
                                }
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        CxDotText(
                            text = "状态：" + (if (!enabled) "未开启" else if (st.running) (st.statusText.ifBlank { "运行中" }) else "已开启，等待启动") +
                                " · 时间段 $enabledSlots/${cfg.slots.size}",
                            fontSize = 11.sp,
                            color = if (enabled) SignColors.Success else CxColors.TextTertiary,
                            chipFontSize = 10.sp
                        )
                        Spacer(Modifier.height(2.dp))
                        CxDotText(
                            text = "默认间隔：课程 ${courseMinutes}s / 群聊 ${groupMinutes}s · 目标群聊 ${cfg.defaultGroup.chatIds.size} 个",
                            fontSize = 11.sp,
                            color = CxColors.TextTertiary,
                            chipFontSize = 10.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        CxSecondaryButton(
                            text = "自动化设置",
                            onClick = { controlPhone = acc.phone },
                            modifier = Modifier.fillMaxWidth(),
                            icon = Icons.Filled.Tune,
                            minHeight = 38.dp,
                            borderColor = SignColors.Accent.copy(alpha = 0.45f),
                            contentColor = SignColors.Accent
                        )
                    }
                }
            }
        }
    }

    startError?.let { msg ->
        CxMessageDialog(
            title = "无法开启自动签到",
            message = msg,
            onDismiss = { startError = null },
            tone = SignColors.Warning,
            confirmText = "知道了"
        )
    }
}

/**
 * 主账号的「自动」页主体（也可在副账号的「控制主账号」模式中复用）。
 */
@Composable
private fun PrimaryAutoContent(
    accountState: AccountState,
    context: Context,
    isControlMode: Boolean = false
) {
    val settings = CxApp.instance.settings
    val scope = rememberCoroutineScope()
    val accounts by settings.accounts.collectAsState(initial = emptyList())
    val configs by settings.autoSignConfigs.collectAsState(initial = emptyMap())
    val config by settings.autoSignConfigFor(accountState.phone).collectAsState(initial = AutoSignConfig())
    val statuses by AutoSignRuntime.statuses.collectAsState()
    val runtime = statuses[accountState.phone] ?: AutoSignRuntime.Status()
    val enabledPhones by settings.autoEnabledPhones.collectAsState(initial = emptySet())
    val savedLocs by settings.savedLocations.collectAsState(initial = emptyList())

    val today = remember { LocalDate.now() }
    var selectedDay by rememberSaveable { mutableStateOf(today.dayOfWeek.value) }
    var showDefaults by remember { mutableStateOf(false) }
    var editorDay by remember { mutableStateOf<Int?>(null) }
    var editingSlot by remember { mutableStateOf<AutoSignSlot?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var startError by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    var showRuntimeDetail by remember { mutableStateOf(false) }
    var detailPhone by remember { mutableStateOf(accountState.phone) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    fun persist(newConfig: AutoSignConfig) {
        scope.launch { settings.saveAutoSignConfig(accountState.phone, newConfig) }
    }

    // ---------- 自动化配置分享：导出 / 导入（单个 JSON 文件，不含百度 AK） ----------
    var exporting by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<AutoSignExportPayload?>(null) }
    var importPreview by remember { mutableStateOf<ParsedAutoSignShare?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val payload = pendingExport
        pendingExport = null
        if (uri == null || payload == null) {
            exporting = false
            if (uri == null) notice = "已取消导出"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri)
                        ?: error("无法打开输出文件")
                    out.use { it.write(payload.bytes) }
                }
                notice = buildString {
                    append("已导出 ${payload.fileName}：")
                    append("${payload.summary.slotCount} 个时间段（覆盖 ${payload.summary.days.size} 天）")
                    append("、${payload.summary.photoCount} 张照片")
                    if (payload.summary.savedLocationCount > 0) {
                        append("、${payload.summary.savedLocationCount} 个已保存地点")
                    }
                    if (payload.summary.skippedPhotoCount > 0) {
                        append("；有 ${payload.summary.skippedPhotoCount} 张照片文件缺失或过大未包含")
                    }
                    append("。不包含百度 AK")
                }
            } catch (e: Exception) {
                notice = "导出失败：${e.message ?: "无法写入文件"}"
            } finally {
                exporting = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) {
            importing = false
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            try {
                when (val result = AutoSignShare.readImport(context, uri)) {
                    is AutoSignImportParseResult.Success -> importPreview = result.parsed
                    is AutoSignImportParseResult.Failure -> notice = "导入失败：${result.message}"
                }
            } catch (e: Exception) {
                notice = "导入失败：${e.message ?: "无法读取文件"}"
            } finally {
                importing = false
            }
        }
    }

    fun startExport() {
        if (exporting || importing) return
        exporting = true
        notice = null
        scope.launch {
            try {
                val snapshot = settings.getAutoSignConfig(accountState.phone)
                val locations = settings.savedLocations.first()
                val versionName = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull().orEmpty()
                val payload = AutoSignShare.buildExport(context, snapshot, locations, versionName)
                pendingExport = payload
                exportLauncher.launch(payload.fileName)
            } catch (e: Exception) {
                pendingExport = null
                exporting = false
                notice = "导出失败：${e.message ?: "未知错误"}"
            }
        }
    }

    fun startImport() {
        if (exporting || importing) return
        importing = true
        notice = null
        try {
            importLauncher.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            importing = false
            notice = "导入失败：无法打开文件选择器"
        }
    }

    fun commitImport(parsed: ParsedAutoSignShare) {
        if (importing) return
        importing = true
        scope.launch {
            try {
                val result = AutoSignShare.commitImport(context, settings, accountState.phone, parsed)
                importPreview = null
                val importedDays = parsed.summary.days
                if (importedDays.isNotEmpty() && today.dayOfWeek.value !in importedDays) {
                    selectedDay = importedDays.first()
                }
                notice = buildString {
                    append("已导入配置：${result.slotCount} 个时间段、${result.photoCount} 张照片")
                    if (result.savedLocationAdded > 0) {
                        append("、新增 ${result.savedLocationAdded} 个已保存地点")
                    }
                    append("。不包含百度 AK")
                }
            } catch (e: Exception) {
                importPreview = null
                notice = "导入失败：${e.message ?: "未知错误"}"
            } finally {
                importing = false
            }
        }
    }

    val activeSlot = runtime.activeSlotId
        ?.let { id -> config.slots.firstOrNull { it.id == id } }
        ?.takeIf { runtime.running }
    val daySlots = config.slots.filter { it.day == selectedDay }.sortedBy { it.startMinute }
    val totalSlots = config.slots.size
    val enabledSlots = config.slots.count { it.courseActive || it.groupActive }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isControlMode) {
                CxNotice(
                    message = "当前正以副账号身份控制主账号「${accountState.realname.ifBlank { maskPhone(accountState.phone) }}」的自动化设置；" +
                        "此处仅作用于主账号，副账号自身不支持自动化。",
                    tone = SignColors.Warning
                )
            }
            // R3：全局风控状态条
            RiskGuardBanner(accountKey = accountState.phone)

            // ---------- 标题 + 配置操作（导出 / 导入 / 默认设置） ----------
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "自动签到",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CxSecondaryButton(
                        text = "导出配置",
                        onClick = { showExportDialog = true },
                        modifier = Modifier.weight(1f),
                        enabled = !importing,
                        icon = Icons.Filled.FileUpload,
                        minHeight = 40.dp,
                        borderColor = SignColors.Accent.copy(alpha = 0.45f),
                        contentColor = SignColors.Accent
                    )
                    CxSecondaryButton(
                        text = "导入配置",
                        onClick = { showImportDialog = true },
                        modifier = Modifier.weight(1f),
                        enabled = !exporting,
                        icon = Icons.Filled.FileDownload,
                        minHeight = 40.dp,
                        borderColor = SignColors.Accent.copy(alpha = 0.45f),
                        contentColor = SignColors.Accent
                    )
                    CxSecondaryButton(
                        text = "默认设置",
                        onClick = { showDefaults = true },
                        modifier = Modifier.weight(1f),
                        icon = Icons.Filled.Tune,
                        minHeight = 40.dp,
                        borderColor = SignColors.Accent.copy(alpha = 0.45f),
                        contentColor = SignColors.Accent
                    )
                }
            }

            notice?.let { msg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CxNotice(
                        message = msg,
                        modifier = Modifier.weight(1f),
                        tone = if (
                            msg.contains("失败") || msg.contains("未设置") ||
                            msg.contains("请先") || msg.contains("未选择") || msg.contains("不能")
                        ) SignColors.Warning else SignColors.Accent
                    )
                    IconButton(onClick = { notice = null }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "关闭提示",
                            tint = CxColors.TextTertiary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // 正在运行的时间段不在当前查看的星期时，给出可点击的跳转提示
            if (activeSlot != null && activeSlot.day != selectedDay) {
                Surface(
                    onClick = { selectedDay = activeSlot.day },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = CxColors.AccentSoft,
                    border = BorderStroke(1.dp, SignColors.Accent.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CxStatusDot(SignColors.Success, 7.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "正在运行：${AutoSignSchedule.dayName(activeSlot.day)} ${AutoSignSchedule.slotRangeText(activeSlot)}",
                            fontSize = 12.sp,
                            color = SignColors.Accent,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text("查看", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SignColors.Accent)
                    }
                }
            }

            // ---------- 每周计划（主体） ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "每周计划",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (totalSlots == 0) "还没有时间段" else "已启用 $enabledSlots / $totalSlots 个时间段",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary,
                    modifier = Modifier.weight(1f)
                )
            }

            WeekdaySelector(
                config = config,
                selectedDay = selectedDay,
                todayDay = today.dayOfWeek.value,
                activeDay = activeSlot?.day,
                onSelect = { selectedDay = it; notice = null }
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    CxDotText(
                        text = "${AutoSignSchedule.dayName(selectedDay)} · ${daySlots.size} 个时间段",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        chipFontSize = 11.sp
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (daySlots.isEmpty()) "点击右侧按钮添加这一天的自动签到时间段"
                        else "点卡片编辑课程/群聊、地点与照片",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary
                    )
                }
                Spacer(Modifier.width(8.dp))
                CxPrimaryButton(
                    text = "添加时间段",
                    onClick = { editingSlot = null; editorDay = selectedDay },
                    icon = Icons.Filled.Add,
                    minHeight = 38.dp
                )
            }

            if (daySlots.isEmpty()) {
                CxEmptyState(
                    title = "${AutoSignSchedule.dayName(selectedDay)}还没有时间段",
                    hint = if (totalSlots == 0) {
                        "先添加一个时间段，再在时间段内全方位设置课程签到与群聊签到；也可以在右上角先确定「默认设置」，时间段默认复用它"
                    } else {
                        "点击上方「添加时间段」为这一天添加自动签到时间段"
                    }
                )
            } else {
                daySlots.forEach { slot ->
                    PlanSlotCard(
                        slot = slot,
                        config = config,
                        savedLocs = savedLocs,
                        runtimeRunning = runtime.running,
                        activeSlotId = runtime.activeSlotId,
                        onEdit = { editingSlot = slot; editorDay = selectedDay },
                        onToggleCourse = { enabled ->
                            persist(
                                config.copy(
                                    slots = config.slots.map {
                                        if (it.id == slot.id) it.copy(
                                            courseEnabled = enabled,
                                            groupEnabled = it.groupActive,
                                            enabled = enabled || it.groupActive
                                        ) else it
                                    }
                                )
                            )
                        },
                        onToggleGroup = { enabled ->
                            persist(
                                config.copy(
                                    slots = config.slots.map {
                                        if (it.id == slot.id) it.copy(
                                            courseEnabled = it.courseActive,
                                            groupEnabled = enabled,
                                            enabled = it.courseActive || enabled
                                        ) else it
                                    }
                                )
                            )
                        }
                    )
                }
            }

            }

        // ---------- 运行状态（次要，固定在底部） ----------
        // 自动化只对主账号生效：运行条与详情弹窗只列主账号
        val otherAccounts = accounts
            .filter { it.phone != accountState.phone && it.isMain }
            .map { acc ->
                val st = statuses[acc.phone] ?: AutoSignRuntime.Status()
                OtherAccountRuntime(
                    phone = acc.phone,
                    name = acc.displayName,
                    enabled = enabledPhones.contains(acc.phone),
                    running = st.running,
                    statusText = st.statusText
                )
            }
        RuntimeBar(
            runtime = runtime,
            nowMs = nowMs,
            enabledSlots = enabledSlots,
            starting = starting,
            otherAccounts = otherAccounts,
            onOpenDetail = { detailPhone = accountState.phone; showRuntimeDetail = true },
            onOpenOtherDetail = { phone -> detailPhone = phone; showRuntimeDetail = true },
            onStart = {
                if (starting) return@RuntimeBar
                val normalized = config.normalized()
                val check = validateAutoSignStart(normalized)
                if (check.error != null) {
                    config.slots.firstOrNull { it.courseActive || it.groupActive }?.let { selectedDay = it.day }
                    startError = check.error
                } else {
                    starting = true
                    scope.launch {
                        try {
                            settings.saveAutoSignConfig(accountState.phone, normalized)
                            val nowEnabled = settings.setAutoSignEnabled(accountState.phone, true)
                            RefreshService.syncWithEnabled(context)
                            val others = nowEnabled.count { it != accountState.phone }
                            notice = buildString {
                                append("${accountState.realname.ifBlank { "本账号" }} 的自动签到已开启，按每周计划与设定间隔轮询（每次额外随机 1~15 秒）")
                                if (others > 0) append("；另有 $others 个账号同时开启")
                                check.warning?.let { append("；").append(it) }
                            }
                        } catch (e: Exception) {
                            startError = "开启失败：${e.message ?: "未知错误"}"
                        } finally {
                            starting = false
                        }
                    }
                }
            },
            onStop = {
                scope.launch {
                    val remain = settings.setAutoSignEnabled(accountState.phone, false)
                    RefreshService.syncWithEnabled(context)
                    notice = if (remain.isEmpty()) {
                        "已关闭自动签到"
                    } else {
                        "已关闭本账号自动签到，其他 ${remain.size} 个账号仍在运行"
                    }
                }
            }
        )
    }

    // ---------- 开启失败弹出提示 ----------
    startError?.let { msg ->
        CxMessageDialog(
            title = if (msg.startsWith("开启失败")) "开启自动签到失败" else "无法开启自动签到",
            message = msg,
            onDismiss = { startError = null },
            tone = SignColors.Warning,
            confirmText = "知道了"
        )
    }

    // ---------- 时间段设置弹窗 ----------
    val eDay = editorDay
    if (eDay != null) {
        SlotEditorDialog(
            day = eDay,
            existing = editingSlot,
            config = config,
            accountState = accountState,
            savedLocs = savedLocs,
            onDeleteSavedLocation = { sl -> scope.launch { settings.deleteLocation(sl.id) } },
            onDismiss = { editorDay = null; editingSlot = null },
            onDelete = {
                val id = editingSlot?.id
                if (id != null) {
                    persist(config.copy(slots = config.slots.filterNot { it.id == id }))
                    notice = "已删除该时间段"
                }
                editorDay = null
                editingSlot = null
            },
            onSave = { newSlot ->
                val updatedSlots = if (editingSlot == null) {
                    config.slots + newSlot
                } else {
                    config.slots.map { if (it.id == newSlot.id) newSlot else it }
                }
                persist(config.copy(slots = updatedSlots))
                notice = "已保存 ${AutoSignSchedule.dayName(newSlot.day)} ${AutoSignSchedule.slotRangeText(newSlot)} 的设置"
                editorDay = null
                editingSlot = null
            }
        )
    }

    // ---------- 默认设置弹窗 ----------
    if (showDefaults) {
        GlobalDefaultsDialog(
            config = config,
            accountState = accountState,
            savedLocs = savedLocs,
            onDeleteSavedLocation = { sl -> scope.launch { settings.deleteLocation(sl.id) } },
            onDismiss = { showDefaults = false },
            onSave = { newCourse, newGroup ->
                persist(config.copy(defaultCourse = newCourse, defaultGroup = newGroup))
                notice = "默认设置已保存，所有选择「复用默认」的时间段已同步"
                showDefaults = false
            }
        )
    }

    // ---------- 导出配置说明弹窗 ----------
    if (showExportDialog) {
        ExportConfigDialog(
            accountName = accountState.realname.ifBlank { maskPhone(accountState.phone) },
            slotCount = config.slots.size,
            savedLocationCount = savedLocs.size,
            onDismiss = { showExportDialog = false },
            onConfirm = {
                showExportDialog = false
                startExport()
            }
        )
    }

    // ---------- 导入配置说明弹窗 ----------
    if (showImportDialog) {
        ImportConfigDialog(
            accountName = accountState.realname.ifBlank { maskPhone(accountState.phone) },
            onDismiss = { showImportDialog = false },
            onConfirm = {
                showImportDialog = false
                startImport()
            }
        )
    }

    // ---------- 运行详情弹窗（点击底部运行状态条或某个账号打开） ----------
    if (showRuntimeDetail) {
        val activePhone = detailPhone.ifBlank { accountState.phone }
        val tabs = accounts.filter { it.isMain }.map { acc ->
            val st = statuses[acc.phone] ?: AutoSignRuntime.Status()
            RuntimeAccountTab(
                phone = acc.phone,
                name = acc.displayName,
                enabled = enabledPhones.contains(acc.phone),
                running = st.running,
                statusText = st.statusText
            )
        }
        val dConfig = configs[activePhone]
            ?: if (activePhone == accountState.phone) config else AutoSignConfig()
        val dRuntime = statuses[activePhone] ?: AutoSignRuntime.Status()
        val dActiveSlot = dRuntime.activeSlotId
            ?.let { id -> dConfig.slots.firstOrNull { it.id == id } }
            ?.takeIf { dRuntime.running }
        RuntimeDetailDialog(
            context = context,
            runtime = dRuntime,
            config = dConfig,
            requestAccounts = accounts.filter { it.isMain && it.phone in enabledPhones },
            allConfigs = configs,
            activeSlot = dActiveSlot,
            enabledSlots = dConfig.slots.count { it.courseActive || it.groupActive },
            totalSlots = dConfig.slots.size,
            nowMs = nowMs,
            accountTabs = tabs,
            selectedPhone = activePhone,
            onSelectAccount = { detailPhone = it },
            onDismiss = { showRuntimeDetail = false }
        )
    }

    // ---------- 导入预览确认弹窗 ----------
    importPreview?.let { parsed ->
        ImportPreviewDialog(
            parsed = parsed,
            accountName = accountState.realname.ifBlank { accountState.phone },
            importing = importing,
            onDismiss = { if (!importing) importPreview = null },
            onConfirm = { commitImport(parsed) }
        )
    }
}

@Composable
private fun ExportConfigDialog(
    accountName: String,
    slotCount: Int,
    savedLocationCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    CxCompactDialog(
        title = "导出自动化配置",
        subtitle = "打包为 JSON 文件备份或分享",
        icon = Icons.Filled.FileUpload,
        accent = SignColors.Accent,
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
                CxPrimaryButton(
                    text = "选择保存位置",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "将「$accountName」当前的自动化配置导出到文件。",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = CxColors.TextPrimary
            )
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(12.dp),
                background = CxColors.SurfaceAlt
            ) {
                Text(
                    text = "导出内容",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = "• 周一至周日每周计划（当前 $slotCount 个时间段）\n" +
                        "• 默认设置与各时间段独立设置\n" +
                        "• 已保存地点（当前 $savedLocationCount 个）及引用的签到照片",
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = CxColors.TextSecondary
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "不包含百度地图 AK、账号登录信息等隐私内容。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = SignColors.Accent
                )
            }
            Text(
                text = "点击「选择保存位置」后将打开系统文件保存界面，由你决定文件名与保存目录。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = CxColors.TextSecondary
            )
        }
    }
}

@Composable
private fun ImportConfigDialog(
    accountName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    CxCompactDialog(
        title = "导入自动化配置",
        subtitle = "读取之前导出的 JSON 配置文件",
        icon = Icons.Filled.FileDownload,
        accent = SignColors.Accent,
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
                CxPrimaryButton(
                    text = "选择配置文件",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "选择配置文件并导入到「$accountName」。",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = CxColors.TextPrimary
            )
            CxNotice(
                message = "导入会覆盖当前账号的全部自动化设置（周一至周日计划、默认设置与时间段独立设置），确认预览后立即生效。",
                tone = SignColors.Warning
            )
            Text(
                text = "• 已保存地点按坐标去重合并，不会删除或覆盖本机已有地点。\n" +
                    "• 不包含百度 AK，也不会修改本机百度地图 AK。\n" +
                    "• 选择文件后会先显示内容预览，确认后才执行覆盖导入。\n" +
                    "• 导入完成后不会自动开启自动签到。",
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = CxColors.TextSecondary
            )
        }
    }
}

@Composable
private fun ImportPreviewDialog(
    parsed: ParsedAutoSignShare,
    accountName: String,
    importing: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val summary = parsed.summary
    val dayNames = if (summary.days.isEmpty()) "无"
    else summary.days.joinToString("、") { AutoSignSchedule.dayName(it) }
    CxCompactDialog(
        title = "覆盖导入自动化配置",
        subtitle = "导入后将覆盖当前账号的全部自动化设置",
        accent = SignColors.Warning,
        dismissEnabled = !importing,
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    enabled = !importing,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
                CxPrimaryButton(
                    text = if (importing) "正在导入..." else "覆盖导入",
                    onClick = onConfirm,
                    enabled = !importing,
                    loading = importing,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "将覆盖「$accountName」当前的全部自动化设置（周一至周日的每周计划、默认设置与时间段独立设置），导入后立即生效。",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = CxColors.TextPrimary
            )
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                padding = PaddingValues(10.dp),
                background = CxColors.SurfaceAlt
            ) {
                Text(
                    text = "文件内容",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "每周计划：${summary.slotCount} 个时间段（覆盖 ${summary.days.size} 天：$dayNames）\n" +
                        "已启用时间段：${summary.enabledSlotCount} 个（课程 ${summary.courseEnabledSlots} / 群聊 ${summary.groupEnabledSlots}）\n" +
                        "附带资源：${summary.photoCount} 张照片、${summary.savedLocationCount} 个已保存地点",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = CxColors.TextSecondary
                )
            }
            Text(
                text = "• 已保存地点按坐标去重合并，不会删除或覆盖本机已有地点。\n" +
                    "• 照片会保存到本机应用私有目录，并恢复各时间段照片预览。\n" +
                    "• 不会自动开启自动签到，也不会修改百度地图 AK。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = CxColors.TextSecondary
            )
            if (summary.appVersion.isNotBlank()) {
                Text(
                    text = "来源应用版本：v${summary.appVersion}",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary
                )
            }
        }
    }
}

/** 一周七天选择器：显示每天已启用/总时间段数，今天与正在运行的星期有额外标记。 */
@Composable
private fun WeekdaySelector(
    config: AutoSignConfig,
    selectedDay: Int,
    todayDay: Int,
    activeDay: Int?,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        (1..7).forEach { day ->
            val slots = config.slots.filter { it.day == day }
            val enabledCount = slots.count { it.courseActive || it.groupActive }
            val selected = day == selectedDay
            val isToday = day == todayDay
            val isActive = day == activeDay
            Surface(
                onClick = { onSelect(day) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 58.dp),
                shape = RoundedCornerShape(12.dp),
                color = if (selected) CxColors.AccentSoft else CxColors.Surface,
                border = BorderStroke(
                    1.dp,
                    when {
                        selected -> SignColors.Accent.copy(alpha = 0.65f)
                        isActive -> SignColors.Success.copy(alpha = 0.5f)
                        else -> CxColors.Border
                    }
                )
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = AutoSignSchedule.dayName(day).removePrefix("周"),
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = when {
                            selected -> SignColors.Accent
                            isToday -> CxColors.TextPrimary
                            else -> CxColors.TextSecondary
                        },
                        maxLines = 1
                    )
                    Spacer(Modifier.height(3.dp))
                    when {
                        isActive -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CxStatusDot(SignColors.Success, 5.dp)
                            Spacer(Modifier.width(3.dp))
                            Text(
                                if (slots.isEmpty()) "运行中" else "$enabledCount/${slots.size}",
                                fontSize = 9.sp,
                                color = SignColors.Success,
                                maxLines = 1
                            )
                        }
                        slots.isNotEmpty() -> Text(
                            text = "$enabledCount/${slots.size}",
                            fontSize = 10.sp,
                            color = if (enabledCount > 0) CxColors.TextSecondary else CxColors.TextTertiary,
                            maxLines = 1
                        )
                        isToday -> Text("今天", fontSize = 9.sp, color = CxColors.TextTertiary, maxLines = 1)
                        else -> Text("—", fontSize = 10.sp, color = CxColors.TextTertiary, maxLines = 1)
                    }
                    if (isToday) {
                        Spacer(Modifier.height(2.dp))
                        CxStatusDot(if (selected) SignColors.Accent else CxColors.TextTertiary, 3.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun TypeChip(
    label: String,
    on: Boolean,
    mode: String,
    color: Color
) {
    val fg = if (on) color else CxColors.TextTertiary
    Row(
        modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CxStatusDot(if (on) color else CxColors.TextTertiary, 6.dp)
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1
        )
        Spacer(Modifier.width(5.dp))
        CxChip(
            text = if (on) "开" else "关",
            color = if (on) color else CxColors.TextTertiary,
            fontSize = 10.sp
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = mode,
            fontSize = 10.sp,
            color = if (on) fg.copy(alpha = 0.85f) else CxColors.TextTertiary,
            maxLines = 1
        )
    }
}

/** 计划卡片上的地点短文案：有地点说明时只显示说明（坐标在编辑弹窗中完整展示），没有说明时显示坐标。 */
private fun compactLocText(lat: String, lng: String, text: String): String {
    if (lat.isBlank() || lng.isBlank()) return "未设置"
    val t = text.trim()
    return if (t.isNotBlank()) t else "$lat, $lng"
}

/** 按 6 位规范坐标查找已保存地点的备注名；备注名仅用于概览展示，不参与上传。 */
private fun savedLocationRemarkFor(savedLocs: List<SavedLocation>, lat: String, lng: String): String {
    if (lat.isBlank() || lng.isBlank()) return ""
    val targetLat = SavedLocationCodec.normalizeCoord(lat)
    val targetLng = SavedLocationCodec.normalizeCoord(lng)
    return savedLocs.firstOrNull { sl ->
        sl.remark.isNotBlank() &&
            SavedLocationCodec.normalizeCoord(sl.lat) == targetLat &&
            SavedLocationCodec.normalizeCoord(sl.lng) == targetLng
    }?.remark?.trim().orEmpty()
}

@Composable
private fun SlotDetailLine(
    icon: ImageVector,
    text: String,
    accent: Color
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent.copy(alpha = 0.8f),
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(6.dp))
        CxDotText(
            text = text,
            fontSize = 12.sp,
            color = CxColors.TextSecondary,
            lineHeight = 16.sp,
            chipFontSize = 10.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

/** 计划概览地点行：已保存地点有备注名时，备注名以小胶囊显示在全称前面（上传仍使用全称）。 */
@Composable
private fun SlotLocationLine(
    icon: ImageVector,
    label: String,
    fullName: String,
    source: String,
    remark: String,
    accent: Color
) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent.copy(alpha = 0.8f),
            modifier = Modifier.padding(top = 2.dp).size(14.dp)
        )
        Spacer(Modifier.width(6.dp))
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = "$label：",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = CxColors.TextSecondary,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
            if (remark.isNotBlank()) {
                CxChip(
                    text = remark,
                    color = accent,
                    fontSize = 10.sp,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
            Text(
                text = "$fullName$source",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = CxColors.TextSecondary,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }
    }
}

@Composable
private fun PhotoBadge(
    label: String,
    photoPath: String,
    photoLabel: String,
    ready: Boolean,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        SignPhotoThumb(localPath = photoPath, size = 34.dp, corner = 8.dp)
        Spacer(Modifier.width(7.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 10.sp, color = CxColors.TextTertiary, maxLines = 1)
            Text(
                text = photoLabel,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (ready) CxColors.TextPrimary else SignColors.Warning,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 每周计划里的单个时间段卡片：摘要信息 + 可点击进入完整设置。 */
@Composable
private fun PlanSlotCard(
    slot: AutoSignSlot,
    config: AutoSignConfig,
    savedLocs: List<SavedLocation>,
    runtimeRunning: Boolean,
    activeSlotId: String?,
    onEdit: () -> Unit,
    onToggleCourse: (Boolean) -> Unit,
    onToggleGroup: (Boolean) -> Unit
) {
    val anyOn = slot.courseActive || slot.groupActive
    val isActiveNow = runtimeRunning && activeSlotId == slot.id
    val cs = config.courseSettingsFor(slot)
    val gs = config.groupSettingsFor(slot)
    var detailExpanded by remember(slot.id) { mutableStateOf(false) }

    val courseLoc = config.courseLocationFor(slot)
    val courseLocText = compactLocText(courseLoc.first, courseLoc.second, courseLoc.third)
    val courseLocRemark = savedLocationRemarkFor(savedLocs, courseLoc.first, courseLoc.second)
    val courseLocSource = when {
        slot.courseActive && slot.courseSettings?.hasLocation == true -> "（本时段）"
        courseLocText != "未设置" -> "（默认）"
        else -> ""
    }
    val groupLoc = config.groupLocationFor(slot)
    val groupLocText = compactLocText(groupLoc.first, groupLoc.second, groupLoc.third)
    val groupLocRemark = savedLocationRemarkFor(savedLocs, groupLoc.first, groupLoc.second)
    val groupLocSource = when {
        slot.groupActive && slot.groupSettings?.hasLocation == true -> "（本时段）"
        slot.groupActive && config.defaultGroup.hasLocation -> "（默认）"
        groupLocText != "未设置" -> "（回退课程位置）"
        else -> ""
    }

    val coursePhotoId = config.coursePhotoFor(slot)
    val coursePhotoPath = config.coursePhotoPathFor(slot)
    val coursePhotoLabel = when {
        slot.courseSettings?.hasPhoto == true -> "本时段独立照片"
        coursePhotoId.isNotBlank() -> "默认照片"
        else -> "未选照片"
    }
    val groupPhotoId = config.groupPhotoFor(slot)
    val groupPhotoPath = config.groupPhotoPathFor(slot)
    val groupPhotoLabel = when {
        slot.groupSettings?.hasPhoto == true -> "本时段独立照片"
        groupPhotoId.isNotBlank() -> "默认照片"
        else -> "未选照片"
    }

    Surface(
        onClick = onEdit,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (isActiveNow) CxColors.SurfaceAlt else if (anyOn) CxColors.Surface else CxColors.Surface.copy(alpha = 0.55f),
        border = BorderStroke(
            if (isActiveNow) 1.5.dp else 1.dp,
            when {
                isActiveNow -> SignColors.Success.copy(alpha = 0.65f)
                anyOn -> CxColors.Border
                else -> CxColors.Divider
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${AutoSignSchedule.formatMinute(slot.startMinute)} - ${AutoSignSchedule.formatMinute(slot.endMinute)}",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (anyOn) CxColors.TextPrimary else CxColors.TextTertiary
                )
                Spacer(Modifier.width(8.dp))
                if (slot.endMinute < slot.startMinute) {
                    CxChip(text = "次日", color = SignColors.Warning)
                }
                if (isActiveNow) {
                    Spacer(Modifier.width(6.dp))
                    CxChip(text = "运行中", color = SignColors.Success)
                }
                Spacer(Modifier.weight(1f))
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = "编辑时间段设置",
                    tint = CxColors.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                TypeChip(
                    label = "课程",
                    on = slot.courseActive,
                    mode = if (slot.usesDefaultCourse) "默认" else "独立设置",
                    color = SignColors.Accent
                )
                TypeChip(
                    label = "群聊",
                    on = slot.groupActive,
                    mode = if (slot.usesDefaultGroup) "默认" else "独立设置",
                    color = SignColors.Teal
                )
            }

            if (slot.courseActive || slot.groupActive) {
                // 地点与照片详情收进二级菜单，点击展开/收起；折叠时保持概览简洁
                Surface(
                    onClick = { detailExpanded = !detailExpanded },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = CxColors.SurfaceAlt,
                    border = BorderStroke(1.dp, CxColors.Border)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.LocationOn,
                            contentDescription = null,
                            tint = CxColors.TextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "地点与照片",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = CxColors.TextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        CxChip(
                            text = if (detailExpanded) "已展开" else "点击展开",
                            fontSize = 10.sp
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = if (detailExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (detailExpanded) "收起地点与照片详情" else "展开地点与照片详情",
                            tint = CxColors.TextTertiary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (detailExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (slot.courseActive) {
                            SlotLocationLine(
                                icon = Icons.Filled.LocationOn,
                                label = "课程地点",
                                fullName = courseLocText,
                                source = courseLocSource,
                                remark = courseLocRemark,
                                accent = SignColors.Accent
                            )
                        }
                        if (slot.groupActive) {
                            SlotLocationLine(
                                icon = Icons.Filled.LocationOn,
                                label = "群聊地点",
                                fullName = groupLocText,
                                source = groupLocSource,
                                remark = groupLocRemark,
                                accent = SignColors.Teal
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (slot.courseActive) {
                                PhotoBadge(
                                    label = "课程照片",
                                    photoPath = coursePhotoPath,
                                    photoLabel = coursePhotoLabel,
                                    ready = coursePhotoId.isNotBlank(),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (slot.groupActive) {
                                PhotoBadge(
                                    label = "群聊照片",
                                    photoPath = groupPhotoPath,
                                    photoLabel = groupPhotoLabel,
                                    ready = groupPhotoId.isNotBlank(),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            if (slot.courseActive) {
                val so = config.signOutPolicyFor(slot)
                val soWindows = if (so.windows.isEmpty()) {
                    "自动化时间段内立即执行（未设可选签退时间段）"
                } else {
                    "自动化时间段内立即执行；可选时间段 ${signOutWindowsSummary(so)}"
                }
                SlotDetailLine(
                    icon = Icons.Filled.Schedule,
                    text = "签退策略：$soWindows · 每 ${formatInterval(so.intervalSec)}" +
                        if (so.closeOnSuccess) " · 完成后自动关闭" else "",
                    accent = SignColors.Accent
                )
            }

            when {
                slot.courseActive && slot.groupActive ->
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            "课程每 ${formatInterval(cs.intervalSec)}",
                            fontSize = 11.sp,
                            color = CxColors.TextTertiary
                        )
                        CxChip(
                            text = "群聊每 ${formatInterval(gs.intervalSec)}",
                            fontSize = 10.sp
                        )
                        Text(
                            "刷新（额外随机 1~15 秒）",
                            fontSize = 11.sp,
                            color = CxColors.TextTertiary
                        )
                    }
                slot.courseActive ->
                    Text(
                        "课程每 ${formatInterval(cs.intervalSec)} 刷新（额外随机 1~15 秒）",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary
                    )
                slot.groupActive -> {
                    val chatIds = config.groupChatIdsFor(slot)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            "群聊每 ${formatInterval(gs.intervalSec)} 刷新（额外随机 1~15 秒）",
                            fontSize = 11.sp,
                            color = CxColors.TextTertiary
                        )
                        if (chatIds.isEmpty()) {
                            CxChip(text = "未选择目标群聊", color = SignColors.Warning, fontSize = 10.sp)
                        } else {
                            CxChip(text = "已选 ${chatIds.size} 个群", color = SignColors.Teal, fontSize = 10.sp)
                        }
                    }
                }
                else -> Text(
                    "该时间段课程与群聊签到均已关闭，不参与自动刷新",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary
                )
            }

            CxHairline()

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "课程",
                    fontSize = 12.sp,
                    color = if (slot.courseActive) CxColors.TextPrimary else CxColors.TextSecondary
                )
                Spacer(Modifier.width(2.dp))
                Switch(
                    checked = slot.courseActive,
                    onCheckedChange = onToggleCourse
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "群聊",
                    fontSize = 12.sp,
                    color = if (slot.groupActive) CxColors.TextPrimary else CxColors.TextSecondary
                )
                Spacer(Modifier.width(2.dp))
                Switch(
                    checked = slot.groupActive,
                    onCheckedChange = onToggleGroup
                )
                Spacer(Modifier.weight(1f))
                CxTextButton(
                    text = "编辑设置",
                    onClick = onEdit,
                    color = SignColors.Accent
                )
            }
        }
    }
}

private fun formatRemain(targetAt: Long, nowMs: Long): String {
    val diff = targetAt - nowMs
    if (diff <= 0) return "即将刷新"
    val totalSec = (diff + 999) / 1000
    return if (totalSec < 60) "还剩 ${totalSec} 秒" else "还剩 ${totalSec / 60} 分 ${totalSec % 60} 秒"
}

private data class OtherAccountRuntime(
    val phone: String,
    val name: String,
    val enabled: Boolean,
    val running: Boolean,
    val statusText: String
)

private data class RuntimeAccountTab(
    val phone: String,
    val name: String,
    val enabled: Boolean,
    val running: Boolean,
    val statusText: String
)

/** 固定在底部的紧凑运行条：点击整条或“详情”可查看完整运行详情，同时保留开启/关闭快捷入口。 */
@Composable
private fun RuntimeBar(
    runtime: AutoSignRuntime.Status,
    nowMs: Long,
    enabledSlots: Int,
    starting: Boolean,
    otherAccounts: List<OtherAccountRuntime>,
    onOpenDetail: () -> Unit,
    onOpenOtherDetail: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    val running = runtime.running
    Surface(
        onClick = onOpenDetail,
        color = CxColors.Surface,
        border = BorderStroke(1.dp, CxColors.Divider),
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CxStatusDot(if (running) SignColors.Success else CxColors.TextTertiary, 8.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    CxDotText(
                        text = if (running) "运行状态 · 运行中" else "运行状态 · 未开启",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (running) CxColors.TextPrimary else CxColors.TextSecondary,
                        chipColor = if (running) SignColors.Success else CxColors.TextTertiary,
                        chipFontSize = 11.sp
                    )
                    Spacer(Modifier.height(1.dp))
                    CxDotText(
                        text = runtime.statusText.ifBlank { "开启后按每周计划自动运行" },
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = if (running) CxColors.TextSecondary else CxColors.TextTertiary,
                        chipFontSize = 10.sp,
                        maxLines = 2
                    )
                }
                Spacer(Modifier.width(10.dp))
                if (running) {
                    CxSecondaryButton(
                        text = "关闭自动签到",
                        onClick = onStop,
                        minHeight = 40.dp,
                        borderColor = SignColors.Danger.copy(alpha = 0.5f),
                        contentColor = SignColors.Danger
                    )
                } else {
                    CxPrimaryButton(
                        text = if (starting) "开启中..." else "开启自动签到",
                        onClick = onStart,
                        loading = starting,
                        minHeight = 40.dp
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
            if (running) {
                val parts = buildList {
                    val cn = runtime.courseNextAt
                    val gn = runtime.groupNextAt
                    when {
                        cn != null -> add("课程 ${formatRemain(cn, nowMs)}")
                        runtime.courseStopped -> add("课程 本时段已完成")
                    }
                    when {
                        gn != null -> add("群聊 ${formatRemain(gn, nowMs)}")
                        runtime.groupStopped -> add("群聊 本时段已完成")
                    }
                    when {
                        runtime.signOutClosed -> add("签退 本时间段已自动关闭")
                        runtime.signOutPending > 0 && runtime.signOutNextAt != null ->
                            add("签退 ${formatRemain(runtime.signOutNextAt!!, nowMs)}（待处理 ${runtime.signOutPending}）")
                        runtime.signOutPending > 0 && runtime.inSchedule ->
                            add("签退 待处理 ${runtime.signOutPending} 个（立即执行）")
                        runtime.signOutPending > 0 -> add("签退 等待签退时间段（待处理 ${runtime.signOutPending}）")
                    }
                }
                val nextText = if (parts.isEmpty()) "等待下一次计划时间段" else parts.joinToString(" · ")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = CxColors.TextTertiary,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    CxDotText(
                        text = "下次刷新：$nextText",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary,
                        chipFontSize = 10.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("详情 ›", fontSize = 11.sp, color = SignColors.Accent, fontWeight = FontWeight.Medium)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (enabledSlots == 0) {
                            "每周计划还没有启用时间段，先添加并启用时间段"
                        } else {
                            "按每周计划轮询 $enabledSlots 个时间段"
                        },
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("详情 ›", fontSize = 11.sp, color = SignColors.Accent, fontWeight = FontWeight.Medium)
                }
            }

            // ---------- 其他账号的自动签到状态（点击直接查看对应账号详情） ----------
            if (otherAccounts.isNotEmpty()) {
                Spacer(Modifier.height(7.dp))
                CxHairline()
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "其他账号自动签到",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextTertiary
                )
                Spacer(Modifier.height(3.dp))
                otherAccounts.forEach { other ->
                    val on = other.enabled || other.running
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenOtherDetail(other.phone) }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CxStatusDot(if (on) SignColors.Success else CxColors.TextTertiary, 6.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = other.name.ifBlank { "未命名账号" },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = CxColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(74.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        CxDotText(
                            text = if (on) {
                                val brief = other.statusText.ifBlank { "自动签到已开启" }
                                "已开启 · $brief"
                            } else {
                                "未开启"
                            },
                            fontSize = 10.sp,
                            color = if (on) SignColors.Success else CxColors.TextTertiary,
                            chipFontSize = 10.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("详情 ›", fontSize = 10.sp, color = SignColors.Accent, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

private fun runtimeHeadline(runtime: AutoSignRuntime.Status): String {
    if (!runtime.running) return "未开启"
    val t = runtime.statusText
    return when {
        t.contains("失效") -> "已暂停"
        t.contains("限制") || t.contains("异常") -> "风控暂停"
        t.contains("系统回收") || t.contains("自动恢复") -> "自动恢复中"
        t.contains("启动") -> "启动中"
        else -> "运行中"
    }
}

private fun runtimeAccent(runtime: AutoSignRuntime.Status): Color {
    if (!runtime.running) return CxColors.TextTertiary
    return when (runtimeHeadline(runtime)) {
        "已暂停", "风控暂停" -> SignColors.Warning
        "自动恢复中", "启动中" -> SignColors.Info
        else -> SignColors.Success
    }
}

private fun formatClock(ms: Long): String {
    val z = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    fun p(v: Int) = v.toString().padStart(2, '0')
    return "${p(z.hour)}:${p(z.minute)}:${p(z.second)}"
}

private fun formatDateTime(ms: Long): String {
    val z = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    fun p(v: Int) = v.toString().padStart(2, '0')
    return "${p(z.monthValue)}-${p(z.dayOfMonth)} ${p(z.hour)}:${p(z.minute)}:${p(z.second)}"
}

private fun formatDayTime(dt: ZonedDateTime): String {
    fun p(v: Int) = v.toString().padStart(2, '0')
    val today = LocalDate.now()
    val d = dt.toLocalDate()
    val hm = "${p(dt.hour)}:${p(dt.minute)}"
    return when {
        d == today -> "今天 $hm"
        d == today.plusDays(1) -> "明天 $hm"
        d.isAfter(today) && d.isBefore(today.plusDays(7)) -> "${AutoSignSchedule.dayName(d.dayOfWeek.value)} $hm"
        else -> "${p(dt.monthValue)}-${p(dt.dayOfMonth)} $hm"
    }
}

private fun formatDuration(ms: Long): String {
    val sec = (ms.coerceAtLeast(0L)) / 1000
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return when {
        h > 0 -> "${h} 小时 ${m} 分 ${s} 秒"
        m > 0 -> "${m} 分 ${s} 秒"
        else -> "${s} 秒"
    }
}

private fun formatRemainFriendly(targetAt: Long, nowMs: Long): String {
    val diff = targetAt - nowMs
    if (diff <= 0) return "即将触发"
    val sec = (diff + 999) / 1000
    return when {
        sec < 60 -> "还剩 $sec 秒"
        sec < 3600 -> "还剩 ${sec / 60} 分 ${sec % 60} 秒"
        sec < 86400 -> "还剩 ${sec / 3600} 小时 ${(sec % 3600) / 60} 分"
        else -> "还剩 ${sec / 86400} 天 ${(sec % 86400) / 3600} 小时"
    }
}

/** 当前每周时间段结束时刻（跨午夜的时间段结束在次日）。 */
private fun slotEndMs(slot: AutoSignSlot, now: ZonedDateTime): Long {
    val minute = now.hour * 60 + now.minute
    val startDate = if (slot.startMinute < slot.endMinute) {
        now.toLocalDate()
    } else if (minute >= slot.startMinute) {
        now.toLocalDate()
    } else {
        now.toLocalDate().minusDays(1)
    }
    val endDate = if (slot.startMinute < slot.endMinute) startDate else startDate.plusDays(1)
    return endDate.atTime(slot.endMinute / 60, slot.endMinute % 60)
        .atZone(now.zone)
        .toInstant()
        .toEpochMilli()
}

@Composable
private fun DetailInfoRow(
    label: String,
    value: String,
    valueColor: Color = CxColors.TextPrimary,
    maxLines: Int = 2
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = CxColors.TextTertiary,
            modifier = Modifier.width(92.dp)
        )
        Spacer(Modifier.width(6.dp))
        CxDotText(
            text = value,
            fontSize = 12.sp,
            color = valueColor,
            lineHeight = 17.sp,
            chipFontSize = 10.sp,
            maxLines = maxLines,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DetailTriggerRow(
    label: String,
    value: String,
    dotColor: Color
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        CxStatusDot(dotColor, 6.dp)
        Spacer(Modifier.width(7.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = CxColors.TextSecondary,
            modifier = Modifier.width(60.dp)
        )
        CxDotText(
            text = value,
            fontSize = 12.sp,
            color = CxColors.TextPrimary,
            lineHeight = 17.sp,
            chipFontSize = 10.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

/** 点击底部运行状态后展示的运行详情：当前状态 / 下一次触发时间 / 签退策略状态置顶突出，运行总览居中。 */
@Composable
private fun RuntimeDetailDialog(
    context: Context,
    runtime: AutoSignRuntime.Status,
    config: AutoSignConfig,
    requestAccounts: List<SavedAccount>,
    allConfigs: Map<String, AutoSignConfig>,
    activeSlot: AutoSignSlot?,
    enabledSlots: Int,
    totalSlots: Int,
    nowMs: Long,
    accountTabs: List<RuntimeAccountTab>,
    selectedPhone: String,
    onSelectAccount: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val now = remember(nowMs / 1000L) { ZonedDateTime.now() }
    val running = runtime.running
    val accent = runtimeAccent(runtime)
    val headline = runtimeHeadline(runtime)

    val signOutPolicy = config.signOutPolicyFor(activeSlot)
    val inAutoSignSlot = activeSlot?.courseActive == true
    val activeSignOutWindow = remember(nowMs / 1000L, signOutPolicy) {
        SignOutSchedule.activeWindow(signOutPolicy, now)
    }
    val nextSignOutWindow = remember(nowMs / 1000L, signOutPolicy) {
        SignOutSchedule.nextStart(signOutPolicy, now)
    }
    val nextSlot = remember(nowMs / 1000L, config) {
        AutoSignSchedule.nextStart(config, now)
    }
    val nextSlotMs = nextSlot?.toInstant()?.toEpochMilli()

    val triggerEvents = buildList {
        runtime.courseNextAt?.let { add("课程签到" to it) }
        runtime.groupNextAt?.let { add("群聊签到" to it) }
        if (runtime.signOutPending > 0) runtime.signOutNextAt?.let { add("课程签退" to it) }
    }
    val nextEvent = triggerEvents.minByOrNull { it.second }

    val nextTriggerAt: Long?
    val nextTriggerHeadline: String
    val nextTriggerSub: String
    when {
        !running -> {
            nextTriggerAt = null
            nextTriggerHeadline = "—"
            nextTriggerSub = "开启自动签到后才会触发下一次刷新"
        }
        nextEvent != null -> {
            nextTriggerAt = nextEvent.second
            nextTriggerHeadline = "${nextEvent.first} · ${formatRemain(nextEvent.second, nowMs)}"
            nextTriggerSub = "到达该时间后自动发起对应刷新"
        }
        runtime.statusText.contains("登录态已失效") || runtime.statusText.contains("暂停") ||
            runtime.statusText.contains("限制") || runtime.statusText.contains("异常") -> {
            nextTriggerAt = null
            nextTriggerHeadline = "当前已暂停"
            nextTriggerSub = "等待重新登录或进入下一时间段后恢复自动刷新"
        }
        runtime.inSchedule && runtime.courseStopped && runtime.groupStopped && runtime.signOutPending == 0 -> {
            nextTriggerAt = nextSlotMs
            nextTriggerHeadline = if (nextSlot != null) "下个时间段 ${formatDayTime(nextSlot)}" else "本时间段已完成"
            nextTriggerSub = "当前时间段任务已停止，不再自动刷新"
        }
        runtime.inSchedule -> {
            nextTriggerAt = null
            nextTriggerHeadline = "按计划轮询中"
            nextTriggerSub = runtime.statusText.ifBlank { "当前处于计划时间段内，按设定间隔刷新" }
        }
        nextSlot != null -> {
            nextTriggerAt = nextSlotMs
            nextTriggerHeadline = "下个计划时间段 ${formatDayTime(nextSlot)}"
            nextTriggerSub = "当前不在设定时间段内，不会发起任何自动刷新请求"
        }
        else -> {
            nextTriggerAt = null
            nextTriggerHeadline = "暂无计划"
            nextTriggerSub = "每周计划没有启用的时间段"
        }
    }

    val signOutColor = when {
        !running -> CxColors.TextTertiary
        runtime.signOutClosed -> SignColors.Success
        runtime.statusText.contains("登录态已失效") -> SignColors.Warning
        inAutoSignSlot -> SignColors.Teal
        activeSignOutWindow != null -> SignColors.Teal
        runtime.signOutPending > 0 -> SignColors.Info
        else -> SignColors.Success
    }
    val signOutHeadline = when {
        !running -> "未运行"
        runtime.signOutClosed -> "已自动关闭"
        runtime.statusText.contains("登录态已失效") -> "已暂停"
        runtime.statusText.contains("正在执行签退") -> "正在执行 · 待处理 ${runtime.signOutPending} 个"
        inAutoSignSlot && runtime.signOutPending > 0 -> "自动化时间段内 · 待处理 ${runtime.signOutPending} 个"
        activeSignOutWindow != null && runtime.signOutPending > 0 -> "签退时间段内 · 待处理 ${runtime.signOutPending} 个"
        runtime.signOutPending > 0 -> "待处理 ${runtime.signOutPending} 个"
        inAutoSignSlot -> "监控中"
        else -> "待命中"
    }
    val signOutNextText = when {
        !running -> "未开启"
        runtime.signOutClosed -> "本时间段已自动关闭，下一时间段自动恢复"
        runtime.statusText.contains("正在执行签退") -> "正在执行签退刷新..."
        runtime.signOutPending > 0 && runtime.signOutNextAt != null ->
            "${formatClock(runtime.signOutNextAt)} · ${formatRemain(runtime.signOutNextAt, nowMs)}"
        runtime.signOutPending > 0 && inAutoSignSlot -> "自动化时间段内立即执行（不等待签退时间段）"
        runtime.signOutPending > 0 && activeSignOutWindow != null -> "签退时间段内立即执行"
        runtime.signOutPending > 0 && nextSignOutWindow != null -> "${formatDayTime(nextSignOutWindow)} 开始（可选签退时间段）"
        runtime.signOutPending > 0 -> "等待下一个自动化签到时间段继续"
        activeSignOutWindow != null -> "签退时间段内按间隔轮询"
        inAutoSignSlot -> "自动化时间段内识别到签退后立即执行"
        nextSignOutWindow != null -> "可选时间段 ${formatDayTime(nextSignOutWindow)} 开始"
        else -> "未设置可选签退时间段（自动化时间段内仍会立即执行）"
    }
    val signOutWindowText = when {
        runtime.signOutClosed -> "本时间段已自动关闭（下一时间段恢复）"
        activeSignOutWindow != null -> "生效中：${activeSignOutWindow.window.dateRangeText}"
        nextSignOutWindow != null -> "可选补充：${formatDayTime(nextSignOutWindow)} 开始"
        else -> "未设置（可选，自动化时间段内立即执行）"
    }

    val startedAt = runtime.startedAtMs
    val runText = if (running) {
        startedAt?.let { formatDuration(nowMs - it) } ?: "刚刚启动"
    } else "未运行"
    val activeSlotText = activeSlot?.let {
        "${AutoSignSchedule.dayName(it.day)} ${AutoSignSchedule.slotRangeText(it)}"
    } ?: if (running && runtime.inSchedule) "计划时间段内" else "当前不在每周计划时间段"
    val slotEnd = activeSlot?.let { slotEndMs(it, now) }
    val nextSlotText = nextSlot?.let { formatDayTime(it) } ?: "暂无启用时间段"

    val courseInterval = config.courseSettingsFor(activeSlot).intervalSec
    val groupInterval = config.groupSettingsFor(activeSlot).intervalSec
    val intervalText = if (activeSlot != null) {
        "课程 ${formatInterval(courseInterval)} / 群聊 ${formatInterval(groupInterval)}"
    } else {
        "按各时间段独立设置（30 秒 ~ 15 分钟）"
    }

    val pm = context.getSystemService(PowerManager::class.java)
    val batteryExempt = remember(nowMs) {
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }
    val openBatterySettings = {
        val requestOk = runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}")
                )
            )
        }.isSuccess
        if (!requestOk) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        Unit
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.92f),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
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
                            title = "自动签到运行详情",
                            subtitle = "实时自动更新 · 向下滚动查看更多",
                            accent = SignColors.Accent,
                            icon = Icons.Filled.Schedule,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        CxDialogCloseButton(onClick = onDismiss)
                    }
                    CxHairline()

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // ---------- 账号切换（多账号时展示每个账号的独立运行详情） ----------
                        if (accountTabs.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                accountTabs.forEach { tab ->
                                    val selected = tab.phone == selectedPhone
                                    val on = tab.enabled || tab.running
                                    Surface(
                                        onClick = { onSelectAccount(tab.phone) },
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (selected) CxColors.AccentSoft else CxColors.SurfaceAlt,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) SignColors.Accent.copy(alpha = 0.55f) else CxColors.Divider
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            CxStatusDot(if (on) SignColors.Success else CxColors.TextTertiary, 6.dp)
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = tab.name.ifBlank { "未命名账号" },
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) SignColors.Accent else CxColors.TextPrimary,
                                                maxLines = 1
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = if (on) "已开启" else "未开启",
                                                fontSize = 10.sp,
                                                color = if (on) SignColors.Success else CxColors.TextTertiary
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // ---------- 1. 当前状态（最显眼） ----------
                        CxCard(
                            padding = PaddingValues(16.dp),
                            background = if (running) CxColors.SurfaceAlt else CxColors.Surface,
                            borderColor = accent.copy(alpha = 0.55f)
                        ) {
                            Row(verticalAlignment = Alignment.Top) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "当前状态",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = CxColors.TextTertiary
                                    )
                                    Spacer(Modifier.height(5.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CxStatusDot(accent, 10.dp)
                                        Spacer(Modifier.width(9.dp))
                                        Text(
                                            text = headline,
                                            fontSize = 25.sp,
                                            lineHeight = 29.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = accent
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    CxDotText(
                                        text = runtime.statusText.ifBlank { "开启后按每周计划自动运行" },
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = CxColors.TextSecondary,
                                        chipFontSize = 11.sp
                                    )
                                }
                                if (running) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = SignColors.Success.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, SignColors.Success.copy(alpha = 0.4f))
                                    ) {
                                        Text(
                                            text = "前台常驻",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SignColors.Success,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // ---------- 2. 下一次触发时间（最显眼） ----------
                        CxCard(
                            padding = PaddingValues(16.dp),
                            background = CxColors.SurfaceAlt,
                            borderColor = SignColors.Accent.copy(alpha = 0.45f)
                        ) {
                            Text(
                                text = "下一次触发时间",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = CxColors.TextTertiary
                            )
                            Spacer(Modifier.height(5.dp))
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = if (nextTriggerAt != null) formatClock(nextTriggerAt) else nextTriggerHeadline,
                                    fontSize = if (nextTriggerAt != null) 30.sp else 21.sp,
                                    lineHeight = 34.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SignColors.Accent,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (nextTriggerAt != null) {
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = formatRemainFriendly(nextTriggerAt, nowMs),
                                        fontSize = 12.sp,
                                        color = CxColors.TextSecondary,
                                        modifier = Modifier.padding(bottom = 4.dp)
                                    )
                                }
                            }
                            if (nextTriggerAt != null) {
                                Spacer(Modifier.height(4.dp))
                                CxDotText(
                                    text = nextTriggerHeadline,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CxColors.TextPrimary,
                                    chipFontSize = 11.sp
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            CxDotText(
                                text = nextTriggerSub,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = CxColors.TextSecondary,
                                chipFontSize = 10.sp
                            )
                            Spacer(Modifier.height(10.dp))
                            CxHairline()
                            Spacer(Modifier.height(8.dp))
                            val courseText = when {
                                !running -> "未开启"
                                runtime.courseNextAt != null ->
                                    "${formatClock(runtime.courseNextAt)} · ${formatRemain(runtime.courseNextAt, nowMs)}"
                                runtime.courseStopped -> "本时间段已完成，已停止刷新"
                                else -> "等待调度 / 刷新中"
                            }
                            val groupText = when {
                                !running -> "未开启"
                                runtime.groupNextAt != null ->
                                    "${formatClock(runtime.groupNextAt)} · ${formatRemain(runtime.groupNextAt, nowMs)}"
                                runtime.groupStopped -> "本时间段已完成，已停止刷新"
                                else -> "等待调度 / 刷新中"
                            }
                            DetailTriggerRow("课程签到", courseText, SignColors.Info)
                            Spacer(Modifier.height(5.dp))
                            DetailTriggerRow("群聊签到", groupText, SignColors.Purple)
                            Spacer(Modifier.height(5.dp))
                            val signOutRowText = when {
                                !running -> "未开启"
                                runtime.signOutClosed -> "本时间段签退策略已自动关闭"
                                runtime.signOutPending > 0 && runtime.signOutNextAt != null ->
                                    "${formatClock(runtime.signOutNextAt)} · ${formatRemain(runtime.signOutNextAt, nowMs)}（待处理 ${runtime.signOutPending}）"
                                runtime.signOutPending > 0 && inAutoSignSlot -> "自动化时间段内立即执行（待处理 ${runtime.signOutPending}）"
                                runtime.signOutPending > 0 -> "等待签退时间段（待处理 ${runtime.signOutPending}）"
                                inAutoSignSlot -> "监控中 · 识别到签退后立即执行"
                                activeSignOutWindow != null -> "签退时间段内 · 暂无待处理签退"
                                else -> "暂无待处理签退"
                            }
                            DetailTriggerRow("课程签退", signOutRowText, SignColors.Teal)
                        }

                        // ---------- 3. 签退策略执行状态（最显眼） ----------
                        CxCard(
                            padding = PaddingValues(16.dp),
                            background = CxColors.SurfaceAlt,
                            borderColor = signOutColor.copy(alpha = 0.5f)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "签退策略执行状态",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = CxColors.TextTertiary,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = if (activeSlot != null) "当前时间段策略" else "默认策略",
                                    fontSize = 10.sp,
                                    color = CxColors.TextTertiary
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CxStatusDot(signOutColor, 9.dp)
                                Spacer(Modifier.width(8.dp))
                                CxDotText(
                                    text = signOutHeadline,
                                    fontSize = 21.sp,
                                    lineHeight = 26.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = signOutColor,
                                    chipColor = signOutColor,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            CxHairline()
                            Spacer(Modifier.height(8.dp))
                            DetailInfoRow("待处理签退", "${runtime.signOutPending} 个")
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow(
                                "下次签退刷新",
                                signOutNextText,
                                valueColor = if (runtime.signOutNextAt != null && running) SignColors.Accent else CxColors.TextPrimary
                            )
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("签退时间段", signOutWindowText)
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("签退轮询间隔", formatInterval(signOutPolicy.intervalSec))
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow(
                                "完成后自动关闭",
                                if (signOutPolicy.closeOnSuccess) "已开启（成功签退后关闭本时间段签退策略）" else "未开启"
                            )
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("已配置时间段", signOutWindowsSummary(signOutPolicy), maxLines = 3)
                        }

                        // ---------- 4. 运行时间总览（中部） ----------
                        CxCard(
                            padding = PaddingValues(14.dp),
                            background = CxColors.Surface,
                            borderColor = CxColors.Border
                        ) {
                            Text(
                                text = "运行时间总览",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Spacer(Modifier.height(9.dp))
                            DetailInfoRow(
                                "已运行时长",
                                runText,
                                valueColor = if (running) SignColors.Success else CxColors.TextSecondary
                            )
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("启动时间", startedAt?.let { formatDateTime(it) } ?: "—")
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("上次刷新时间", runtime.lastRefreshAt?.let { formatDateTime(it) } ?: "尚未刷新")
                            if (runtime.lastSummary.isNotBlank()) {
                                Spacer(Modifier.height(5.dp))
                                DetailInfoRow("上次刷新摘要", runtime.lastSummary, maxLines = 4)
                            }
                            Spacer(Modifier.height(8.dp))
                            CxHairline()
                            Spacer(Modifier.height(8.dp))
                            DetailInfoRow("当前时间段", activeSlotText)
                            if (slotEnd != null) {
                                Spacer(Modifier.height(5.dp))
                                DetailInfoRow("本时段剩余", formatRemain(slotEnd, nowMs))
                            }
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("下个时间段", nextSlotText)
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("每周计划", "已启用 $enabledSlots 个 / 共 $totalSlots 个时间段")
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("当前刷新间隔", intervalText)
                            Spacer(Modifier.height(5.dp))
                            DetailInfoRow("随机间隔", "每次刷新后额外随机 1~15 秒，再进入下一次计时")
                        }

                        // ---------- 5. 请求强度估算（仅统计主账号） ----------
                        AutoRequestInfoCard(
                            enabledAccounts = requestAccounts,
                            configs = allConfigs
                        )

                        // ---------- 6. 后台保活 ----------
                        CxCard(
                            padding = PaddingValues(14.dp),
                            background = CxColors.Surface,
                            borderColor = CxColors.Border
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CxStatusDot(if (running) SignColors.Success else CxColors.TextTertiary, 7.dp)
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = "后台保活",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CxColors.TextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                CxDotText(
                                    text = if (running) "前台服务 · 唤醒锁 · 自动恢复" else "未启用",
                                    fontSize = 10.sp,
                                    color = if (running) SignColors.Success else CxColors.TextTertiary,
                                    chipColor = if (running) SignColors.Success else null,
                                    chipFontSize = 10.sp
                                )
                            }
                            Spacer(Modifier.height(7.dp))
                            Text(
                                text = if (running) {
                                    "已启用前台服务、WakeLock 与系统回收恢复：只要不手动清理后台，自动签到会持续生效；手动清理后台或点击关闭后立即失效。"
                                } else {
                                    "开启自动签到后启用前台服务与唤醒锁，避免被系统自动清理后台。"
                                },
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = CxColors.TextSecondary
                            )
                            Spacer(Modifier.height(8.dp))
                            CxHairline()
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("电池优化", fontSize = 11.sp, color = CxColors.TextTertiary)
                                    Text(
                                        text = if (batteryExempt) "已忽略电池优化（推荐）" else "未忽略，系统可能限制后台运行",
                                        fontSize = 12.sp,
                                        color = if (batteryExempt) SignColors.Success else SignColors.Warning
                                    )
                                }
                                CxTextButton(
                                    text = "去设置",
                                    onClick = openBatterySettings,
                                    color = SignColors.Accent
                                )
                            }
                            if (!batteryExempt) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "部分手机还需在系统设置中允许本应用自启动 / 后台运行。",
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    color = CxColors.TextTertiary
                                )
                            }
                        }

                        // ---------- 7. 底部小字说明指示 ----------
                        Text(
                            text = "运行状态说明：自动化签到仅在你设置的每周时间段内触发；时间段内识别到签退活动会立即按当前时间段签退策略执行，签退时间段为可选补充。时间段之外不会发起自动刷新请求。" +
                                "开启后通过前台服务常驻后台，系统不会自动清理后台任务；用户手动清理后台或点击关闭后自动签到立即失效，下次需手动重新开启。",
                            fontSize = 10.sp,
                            lineHeight = 15.sp,
                            color = CxColors.TextTertiary,
                            modifier = Modifier.padding(horizontal = 2.dp)
                        )
                    }
                }
            }
        }
    }
}
