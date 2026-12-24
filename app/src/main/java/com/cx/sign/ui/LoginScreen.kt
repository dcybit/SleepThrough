package com.cx.sign.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.CxApp
import com.cx.sign.data.AccountManager
import com.cx.sign.data.AccountRoles
import com.cx.sign.data.AccountState
import com.cx.sign.data.SavedAccount
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.SignResult
import com.cx.sign.service.RefreshService
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    canGoBack: Boolean = false,
    onBack: () -> Unit = {},
    onDone: () -> Unit = {}
) {
    val settings = CxApp.instance.settings
    val context = LocalContext.current
    val accounts by settings.accounts.collectAsState(initial = emptyList())
    val state by settings.state.collectAsState(initial = AccountState())

    var phone by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var switchingPhone by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<SavedAccount?>(null) }
    var deleting by remember { mutableStateOf(false) }
    // 主/副账号类型：首个账号强制主账号，后续新增账号由用户在登录页选择（默认副账号）
    var roleChoice by remember { mutableStateOf(AccountRoles.SECONDARY) }
    // R5：登录失败触发风控信号后的本地冷却（避免连续撞库/高频重试加重风控）
    var cooldownUntil by remember { mutableStateOf(0L) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(cooldownUntil) {
        while (cooldownUntil > System.currentTimeMillis()) {
            nowMs = System.currentTimeMillis()
            delay(500)
        }
        nowMs = System.currentTimeMillis()
    }

    val scope = rememberCoroutineScope()
    val client = remember { CxClient() }
    val firstAccount = accounts.isEmpty()
    val existingForPhone = accounts.firstOrNull { it.phone == phone.trim() }
    val effectiveRole = when {
        firstAccount -> AccountRoles.MAIN
        existingForPhone != null -> existingForPhone.role
        else -> AccountRoles.normalize(roleChoice)
    }
    val cooldownRemainSec = ((cooldownUntil - nowMs + 999) / 1000).coerceAtLeast(0)

    BackHandler(enabled = canGoBack && !loading) { onBack() }

    fun submitLogin() {
        if (loading || phone.isBlank() || password.isBlank()) return
        if (cooldownRemainSec > 0) {
            error = "登录已进入冷却，请 ${cooldownRemainSec} 秒后再试"
            return
        }
        error = null
        loading = true
        scope.launch {
            var prev = ""
            try {
                prev = AccountManager.beginLogin()
                val res = client.login(phone.trim(), password)
                if (!res.result) {
                    AccountManager.cancelLogin(prev)
                    val signal = res.riskSignal
                    val base = res.errorMsg ?: "登录失败，请检查手机号或密码"
                    val waitSec = when (signal) {
                        SignResult.FREQUENCY_LIMIT -> 60
                        SignResult.LIMITING, SignResult.VERSION_GATE -> 120
                        else -> 0
                    }
                    if (waitSec > 0) {
                        cooldownUntil = System.currentTimeMillis() + waitSec * 1000L
                        error = "${signal?.display ?: "登录受限"}：$base（已冷却 $waitSec 秒，请稍后再试）"
                    } else {
                        error = base
                    }
                    return@launch
                }
                var realname = res.realname.orEmpty()
                var schoolId = res.schoolid.orEmpty()
                // R5：登录未返回 schoolid 时只请求一次 i.chaoxing.com/base，同时解析学校名与 fid
                if (schoolId.isBlank()) {
                    val info = runCatching { client.fetchSchoolInfo() }.getOrDefault("" to "")
                    schoolId = info.second
                }
                settings.saveLogin(
                    phone.trim(), password, realname,
                    res.uid?.toString().orEmpty(), schoolId,
                    role = effectiveRole
                )
                onDone()
            } catch (e: Exception) {
                AccountManager.cancelLogin(prev)
                error = CxHttpClient.describeError(e)
            } finally {
                loading = false
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(CxColors.Background)
            .imePadding()
    ) {
        // 纯黑背景上的低透明度冷色光晕，仅作层次点缀
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(300.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(SignColors.Accent.copy(alpha = 0.22f), Color.Transparent)
                    )
                )
        )
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .size(260.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(SignColors.Purple.copy(alpha = 0.12f), Color.Transparent)
                    )
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canGoBack) {
                    IconButton(
                        onClick = { if (!loading) onBack() },
                        enabled = !loading,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = CxColors.TextPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                CxChip(text = "CX SIGN", emphasized = true)
                Spacer(Modifier.weight(1f))
                if (canGoBack) {
                    Text("添加账号", fontSize = 12.sp, color = CxColors.TextTertiary)
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                text = "睡觉通",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = CxColors.TextPrimary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (canGoBack) "登录新账号，原有的账号和登录状态会保留" else "保存账号信息，随时一键切换",
                fontSize = 13.sp,
                color = CxColors.TextSecondary
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CxChip(text = "多账号", color = SignColors.Accent)
                CxChip(text = "主 / 副账号", color = SignColors.Success)
                CxChip(text = "Cookie 本地加密", color = SignColors.Cyan)
            }

            if (accounts.isNotEmpty()) {
                Spacer(Modifier.height(26.dp))
                CxSectionHeader(title = "已保存账号", count = accounts.size)
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    accounts.forEach { acc ->
                        SavedAccountRow(
                            account = acc,
                            isCurrent = acc.phone == state.phone,
                            switching = switchingPhone == acc.phone,
                            onClick = {
                                if (loading || switchingPhone != null) return@SavedAccountRow
                                error = null
                                switchingPhone = acc.phone
                                scope.launch {
                                    val ok = AccountManager.switchTo(acc.phone)
                                    switchingPhone = null
                                    if (ok) onDone() else error = "该账号已不存在，请重新登录"
                                }
                            },
                            onDelete = {
                                if (!loading && switchingPhone == null) pendingDelete = acc
                            },
                            onToggleRole = {
                                if (loading || switchingPhone != null) return@SavedAccountRow
                                val newRole = if (acc.isSecondary) AccountRoles.MAIN else AccountRoles.SECONDARY
                                scope.launch {
                                    settings.setAccountRole(acc.phone, newRole)
                                    RefreshService.syncWithEnabled(context)
                                    val msg = if (newRole == AccountRoles.SECONDARY) {
                                        "${acc.displayName} 已改为副账号：仅支持手动签到，自动化已关闭"
                                    } else {
                                        "${acc.displayName} 已改为主账号：使用真机设备标识，可开启自动化"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                }
            }

            Spacer(Modifier.height(26.dp))
            CxSectionHeader(title = if (canGoBack) "登录其他账号" else "账号登录")
            Spacer(Modifier.height(12.dp))
            CxTextField(
                value = phone,
                onValueChange = { if (!loading) phone = it },
                modifier = Modifier.fillMaxWidth(),
                label = "手机号",
                placeholder = "请输入学习通手机号",
                enabled = !loading,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
            )
            Spacer(Modifier.height(10.dp))
            CxTextField(
                value = password,
                onValueChange = { if (!loading) password = it },
                modifier = Modifier.fillMaxWidth(),
                label = "密码",
                placeholder = "请输入密码",
                enabled = !loading,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                            tint = CxColors.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            )

            Spacer(Modifier.height(14.dp))
            Text(
                text = "账号类型",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = CxColors.TextSecondary
            )
            Spacer(Modifier.height(6.dp))
            when {
                firstAccount -> {
                    CxNotice(
                        message = "首个登录的账号默认为主账号：使用与当前手机一致的真机设备标识，可开启自动化多账号签到。",
                        tone = SignColors.Accent
                    )
                }
                existingForPhone != null -> {
                    CxNotice(
                        message = "该手机号已保存为${existingForPhone.roleLabel}，登录后将保持原类型；" +
                            "如需修改可点击上方账号的类型标签切换。",
                        tone = SignColors.Accent
                    )
                }
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RoleOption(
                            title = "主账号",
                            desc = "与真实手机一致的真机设备标识；可开启自动签到与多账号自动化",
                            selected = roleChoice == AccountRoles.MAIN,
                            onClick = { if (!loading) roleChoice = AccountRoles.MAIN },
                            modifier = Modifier.weight(1f)
                        )
                        RoleOption(
                            title = "副账号",
                            desc = "独立派生的虚拟设备标识；仅支持手动签到，不能开启自动化",
                            selected = roleChoice == AccountRoles.SECONDARY,
                            onClick = { if (!loading) roleChoice = AccountRoles.SECONDARY },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            error?.let { msg ->
                Spacer(Modifier.height(12.dp))
                CxNotice(message = msg, prominent = true, tone = SignColors.Danger)
            }

            if (cooldownRemainSec > 0) {
                Spacer(Modifier.height(10.dp))
                CxNotice(
                    message = "登录冷却中：请 ${cooldownRemainSec} 秒后再试（平台风控期间频繁重试会加重限制）。",
                    tone = SignColors.Warning
                )
            }

            Spacer(Modifier.height(18.dp))
            CxPrimaryButton(
                text = if (loading) "登录中..." else if (canGoBack) "登录并保存" else "登录",
                onClick = { submitLogin() },
                modifier = Modifier.fillMaxWidth(),
                enabled = phone.isNotBlank() && password.isNotBlank() && cooldownRemainSec <= 0,
                loading = loading,
                minHeight = 50.dp
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "账号与 Cookie 经本机 Keystore 加密后仅保存在本机，可保存多个账号在左上角快速切换",
                modifier = Modifier.fillMaxWidth(),
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = CxColors.TextTertiary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(28.dp))
        }
    }

    pendingDelete?.let { target ->
        CxCompactDialog(
            title = "删除保存的账号？",
            subtitle = "仅移除本机保存的账号信息",
            accent = SignColors.Danger,
            dismissEnabled = !deleting,
            onDismiss = { pendingDelete = null },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CxSecondaryButton(
                        text = "取消",
                        onClick = { pendingDelete = null },
                        enabled = !deleting,
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                    CxPrimaryButton(
                        text = if (deleting) "删除中..." else "删除",
                        onClick = {
                            deleting = true
                            scope.launch {
                                AccountManager.delete(target.phone)
                                RefreshService.syncWithEnabled(context)
                                deleting = false
                                pendingDelete = null
                            }
                        },
                        loading = deleting,
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp,
                        containerColor = SignColors.Danger,
                        contentColor = Color(0xFF240808)
                    )
                }
            }
        ) {
            Text(
                "将移除 ${target.displayName}（${maskPhone(target.phone)}）的本地账号信息与登录状态。",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = CxColors.TextSecondary
            )
        }
    }
}

@Composable
private fun RoleOption(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    CxCard(
        modifier = modifier,
        onClick = onClick,
        padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        background = if (selected) CxColors.SurfaceAlt else CxColors.Surface,
        borderColor = if (selected) SignColors.Accent else CxColors.Border
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.weight(1f))
                if (selected) CxChip(text = "已选择", color = SignColors.Accent)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = desc,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = CxColors.TextSecondary
            )
        }
    }
}

@Composable
private fun SavedAccountRow(
    account: SavedAccount,
    isCurrent: Boolean,
    switching: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onToggleRole: () -> Unit
) {
    CxCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        background = if (isCurrent) CxColors.SurfaceAlt else CxColors.Surface,
        borderColor = if (isCurrent) CxColors.BorderStrong else CxColors.Border
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CxAvatar(
                text = account.initial,
                size = 38.dp,
                color = SignColors.avatarColor(account.phone)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = account.displayName,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        maxLines = 1
                    )
                    if (isCurrent) {
                        Spacer(Modifier.width(8.dp))
                        CxChip(text = "当前", color = SignColors.Accent)
                    }
                    Spacer(Modifier.width(6.dp))
                    CxChip(
                        text = account.roleLabel,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onToggleRole),
                        color = if (account.isSecondary) CxColors.TextTertiary else SignColors.Success
                    )
                }
                Spacer(Modifier.height(2.dp))
                CxDotText(
                    text = maskPhone(account.phone) + " · 点击类型标签可切换主/副账号",
                    fontSize = 11.sp,
                    color = CxColors.TextSecondary,
                    chipFontSize = 10.sp
                )
            }
            if (switching) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = CxColors.Accent,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(12.dp))
            } else {
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "删除账号",
                        tint = CxColors.TextTertiary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}