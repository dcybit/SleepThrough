package com.cx.sign.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.CxApp
import com.cx.sign.data.AccountManager
import com.cx.sign.data.AccountState
import com.cx.sign.data.SavedAccount
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    canGoBack: Boolean = false,
    onBack: () -> Unit = {},
    onDone: () -> Unit = {}
) {
    val settings = CxApp.instance.settings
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

    val scope = rememberCoroutineScope()
    val client = remember { CxClient() }

    BackHandler(enabled = canGoBack && !loading) { onBack() }

    fun submitLogin() {
        if (loading || phone.isBlank() || password.isBlank()) return
        error = null
        loading = true
        scope.launch {
            var prev = ""
            try {
                prev = AccountManager.beginLogin()
                val res = client.login(phone.trim(), password)
                if (!res.result) {
                    AccountManager.cancelLogin(prev)
                    error = res.errorMsg ?: "登录失败，请检查手机号或密码"
                    return@launch
                }
                var realname = res.realname.orEmpty()
                var schoolId = res.schoolid.orEmpty()
                // 如果登录没返回 schoolid，访问 i.chaoxing.com/base 抓
                if (schoolId.isBlank()) {
                    runCatching {
                        client.parseSchoolName()
                        schoolId = client.fetchSchoolIdFromBase()
                    }
                }
                settings.saveLogin(
                    phone.trim(), password, realname,
                    res.uid?.toString().orEmpty(), schoolId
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
                CxChip(text = "免登录切换", color = SignColors.Success)
                CxChip(text = "Cookie 本地保存", color = SignColors.Cyan)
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

            error?.let { msg ->
                Spacer(Modifier.height(12.dp))
                CxNotice(message = msg, prominent = true, tone = SignColors.Danger)
            }

            Spacer(Modifier.height(18.dp))
            CxPrimaryButton(
                text = if (loading) "登录中..." else if (canGoBack) "登录并保存" else "登录",
                onClick = { submitLogin() },
                modifier = Modifier.fillMaxWidth(),
                enabled = phone.isNotBlank() && password.isNotBlank(),
                loading = loading,
                minHeight = 50.dp
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "账号与 Cookie 仅保存在本机，可保存多个账号在左上角快速切换",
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
        AlertDialog(
            onDismissRequest = { if (!deleting) pendingDelete = null },
            containerColor = CxColors.Surface,
            titleContentColor = CxColors.TextPrimary,
            textContentColor = CxColors.TextSecondary,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
            title = { Text("删除保存的账号？", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "将移除 ${target.displayName}（${maskPhone(target.phone)}）的本地账号信息与登录状态。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                CxPrimaryButton(
                    text = if (deleting) "删除中..." else "删除",
                    onClick = {
                        deleting = true
                        scope.launch {
                            AccountManager.delete(target.phone)
                            deleting = false
                            pendingDelete = null
                        }
                    },
                    loading = deleting,
                    minHeight = 40.dp
                )
            },
            dismissButton = {
                CxSecondaryButton(
                    text = "取消",
                    onClick = { if (!deleting) pendingDelete = null },
                    enabled = !deleting,
                    minHeight = 40.dp
                )
            }
        )
    }
}

@Composable
private fun SavedAccountRow(
    account: SavedAccount,
    isCurrent: Boolean,
    switching: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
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
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = maskPhone(account.phone),
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary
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
