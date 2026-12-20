package com.cx.sign.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.CxApp
import com.cx.sign.MainActivity
import com.cx.sign.data.AccountManager
import com.cx.sign.data.AccountState
import com.cx.sign.data.AutoSignConfig
import com.cx.sign.data.BaiduMapSdk
import com.cx.sign.data.BaiduPlace
import com.cx.sign.data.SavedAccount
import com.cx.sign.data.SavedLocation
import com.cx.sign.data.SignActivityKeys
import com.cx.sign.data.SignActivityState
import com.cx.sign.data.SignLog
import com.cx.sign.network.ActivityBrief
import com.cx.sign.network.ActivityDetail
import com.cx.sign.network.Course
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.GroupActivityBrief
import com.cx.sign.network.GroupBrief
import com.cx.sign.network.QrCodePayload
import com.cx.sign.util.QrImageDecoder
import com.cx.sign.network.SignException
import com.cx.sign.network.SignLocation
import com.cx.sign.network.SignResult
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAB_COURSE = 0
private const val TAB_GROUP = 1
private const val TAB_RECORDS = 2
private const val TAB_AUTO = 3

@Composable
fun HomeScreen(
    accountState: AccountState,
    accounts: List<SavedAccount>,
    context: Context,
    onPickPhoto: () -> Unit,
    onAddAccount: () -> Unit
) {
    val settings = accountState
    val logDao = CxApp.instance.db.signLogDao()
    val recentLogs by logDao.recentLogs().collectAsState(initial = emptyList())
    val hiddenSignKeys by CxApp.instance.settings.hiddenSignKeys.collectAsState(initial = emptySet())
    val signedLogs = remember(recentLogs) { SignActivityState.latestSuccessLogs(recentLogs) }
    val client = remember { CxClient() }
    val scope = rememberCoroutineScope()
    var sessionSignedIds by remember { mutableStateOf(setOf<String>()) }
    val signedActivityIds = remember(signedLogs, sessionSignedIds) { signedLogs.keys + sessionSignedIds }
    val markSigned: (String) -> Unit = { id -> if (id.isNotBlank()) sessionSignedIds = sessionSignedIds + id }
    val hideSigns: (Collection<String>) -> Unit = { keys ->
        if (keys.isNotEmpty()) scope.launch { CxApp.instance.settings.hideSignKeys(keys) }
    }
    val unhideSigns: (Collection<String>) -> Unit = { keys ->
        if (keys.isNotEmpty()) scope.launch { CxApp.instance.settings.unhideSignKeys(keys) }
    }
    val mainAct = context as? MainActivity

    var tab by rememberSaveable { mutableStateOf(TAB_COURSE) }
    var showAccountSheet by remember { mutableStateOf(false) }
    var showLogoutConfirm by remember { mutableStateOf(false) }
    var showBaiduAkSheet by remember { mutableStateOf(false) }
    var baiduAkConfigured by remember { mutableStateOf(BaiduMapSdk.apiKey(context).isNotBlank()) }

    // ---- 课程签到 ----
    var courses by remember { mutableStateOf<List<Course>>(emptyList()) }
    var activeList by remember { mutableStateOf<List<ActivityBrief>>(emptyList()) }
    var courseLoading by remember { mutableStateOf(false) }
    var courseError by remember { mutableStateOf<String?>(null) }

    fun refreshCourses(silent: Boolean = false) {
        if (silent && courseLoading) return
        scope.launch {
            if (!silent) {
                courseLoading = true
                courseError = null
            }
            // 断网时 OkHttp 只会报 "Unable to resolve host ..."，先给出明确提示，避免无意义的请求
            if (!CxHttpClient.isNetworkAvailable()) {
                if (!silent) {
                    courseError = "设备当前没有可用网络（Wi-Fi / 移动数据未连接），请连上网络后重试"
                    courseLoading = false
                }
                return@launch
            }
            try {
                val cs = withContext(Dispatchers.IO) { client.getCourseList() }
                courses = cs
                val fid = settings.schoolId.ifBlank { "0" }
                val previousByCourse = activeList.groupBy { it.courseId }
                val all = mutableListOf<ActivityBrief>()
                var anyFetched = false
                var limiting: SignException? = null
                for (c in cs) {
                    val attempt = runCatching { client.activityList(fid, c.courseId, c.classId) }
                    (attempt.exceptionOrNull() as? SignException)?.takeIf { it.result == SignResult.LIMITING }
                        ?.let { limiting = it }
                    val list = attempt.getOrNull()
                    if (list != null) {
                        anyFetched = true
                        list.filter { it.isSupportedSign && it.status == 1 }
                            .map { it.copy(course = c, courseId = c.courseId, classId = c.classId) }
                            .let { all.addAll(it) }
                    } else {
                        // 单门课程请求失败时保留上一次的签到，避免瞬时网络抖动让卡片全部消失
                        previousByCourse[c.courseId]?.let { all.addAll(it) }
                    }
                }
                limiting?.let { throw it }
                if (cs.isNotEmpty() && !anyFetched) throw Exception("获取课程签到失败，请检查网络后重试")
                // 活动结束后接口不再返回 status==1，手动刷新后已结束卡片会自动消失
                activeList = all.sortedByDescending { it.id }
                if (!silent) courseError = null
            } catch (e: SignException) {
                if (!silent) {
                    val detail = e.message?.takeIf { it.isNotBlank() && it != e.result.display }?.let { "：$it" }.orEmpty()
                    courseError = "${e.result.display}$detail"
                }
            } catch (e: Exception) {
                if (!silent) courseError = CxHttpClient.describeError(e)
            } finally {
                if (!silent) courseLoading = false
            }
        }
    }

    // ---- 群聊签到 ----
    var groups by remember { mutableStateOf<List<GroupBrief>>(emptyList()) }
    var selectedGroup by remember { mutableStateOf<GroupBrief?>(null) }
    var groupActivities by remember { mutableStateOf<List<GroupActivityBrief>>(emptyList()) }
    var groupLoading by remember { mutableStateOf(false) }
    var groupError by remember { mutableStateOf<String?>(null) }
    var groupActivityLoading by remember { mutableStateOf(false) }

    fun refreshGroups() {
        scope.launch {
            groupLoading = true; groupError = null; selectedGroup = null; groupActivities = emptyList()
            if (!CxHttpClient.isNetworkAvailable()) {
                groupError = "设备当前没有可用网络（Wi-Fi / 移动数据未连接），请连上网络后重试"
                groupLoading = false
                return@launch
            }
            try {
                groups = withContext(Dispatchers.IO) { client.listGroups(settings.uid) }
                if (groups.isEmpty()) groupError = "没有拉到群列表（可能账号没加群或接口有变化）"
            } catch (e: Exception) {
                groupError = CxHttpClient.describeError(e)
            } finally {
                groupLoading = false
            }
        }
    }

    fun loadGroupActivities(group: GroupBrief, silent: Boolean = false) {
        if (silent && groupActivityLoading) return
        scope.launch {
            if (!silent) {
                groupActivityLoading = true
                groupError = null
            }
            try {
                val list = withContext(Dispatchers.IO) { client.listGroupActivities(group.chatId) }
                // 切换群聊后旧的加载结果不得写回当前群
                if (selectedGroup?.chatId == group.chatId) groupActivities = list
            } catch (e: Exception) {
                if (!silent) groupError = "拉取群内活动失败: ${CxHttpClient.describeError(e)}"
            } finally {
                if (!silent) groupActivityLoading = false
            }
        }
    }

    // 课程页与群聊页均不自动轮询，只通过右上角刷新按钮手动获取最新签到。

    val navItems = remember {
        listOf(
            CxNavItem(label = "课程", icon = Icons.Filled.School),
            CxNavItem(label = "群聊", icon = Icons.Filled.Forum),
            CxNavItem(label = "记录", icon = Icons.Filled.History),
            CxNavItem(label = "自动", icon = Icons.Filled.Schedule)
        )
    }

    Scaffold(
        containerColor = CxColors.Background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            CxBottomBar(
                items = navItems,
                selectedIndex = tab,
                onSelect = { tab = it }
            )
        }
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .background(CxColors.Background)
        ) {
            HomeHeader(
                account = settings,
                onAccountClick = {
                    baiduAkConfigured = BaiduMapSdk.apiKey(context).isNotBlank()
                    showAccountSheet = true
                },
                onRefresh = when (tab) {
                    TAB_COURSE -> ({ refreshCourses() })
                    TAB_GROUP -> ({
                        val g = selectedGroup
                        if (g != null) loadGroupActivities(g) else refreshGroups()
                    })
                    else -> null
                },
                refreshing = when (tab) {
                    TAB_COURSE -> courseLoading
                    TAB_GROUP -> if (selectedGroup != null) groupActivityLoading else groupLoading
                    else -> false
                }
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (tab) {
                    TAB_COURSE -> CourseTab(
                        activeList = activeList, loading = courseLoading, error = courseError,
                        onRefresh = { refreshCourses() },
                        signedIds = signedActivityIds, signedLogs = signedLogs,
                        hiddenKeys = hiddenSignKeys,
                        onMarkSigned = { id -> markSigned(id.toString()) },
                        onHideSigns = hideSigns, onUnhideSigns = unhideSigns,
                        client = client, settings = settings, scope = scope,
                        logDao = logDao, onPickPhoto = onPickPhoto, mainActivity = mainAct
                    )
                    TAB_GROUP -> GroupTab(
                        groups = groups, selectedGroup = selectedGroup,
                        groupActivities = groupActivities,
                        groupLoading = groupLoading, groupError = groupError,
                        groupActivityLoading = groupActivityLoading,
                        signedIds = signedActivityIds, signedLogs = signedLogs,
                        hiddenKeys = hiddenSignKeys,
                        onRefreshGroups = { refreshGroups() },
                        onRefreshGroupActivities = {
                            selectedGroup?.let { loadGroupActivities(it) }
                        },
                        onSelectGroup = { g ->
                            selectedGroup = g
                            groupActivities = emptyList()
                            loadGroupActivities(g)
                        },
                        onClearGroup = { selectedGroup = null; groupActivities = emptyList() },
                        onMarkSigned = markSigned,
                        onHideSigns = hideSigns, onUnhideSigns = unhideSigns,
                        client = client, settings = settings, scope = scope,
                        logDao = logDao, context = context
                    )
                    TAB_AUTO -> AutoSignTab(
                        accountState = settings,
                        context = context
                    )
                    else -> RecordsTab(recentLogs)
                }
            }
        }
    }

    if (showAccountSheet) {
        AccountSwitcherSheet(
            accounts = accounts,
            currentPhone = settings.phone,
            baiduAkConfigured = baiduAkConfigured,
            onDismiss = { showAccountSheet = false },
            onSwitch = { phone ->
                showAccountSheet = false
                scope.launch { AccountManager.switchTo(phone) }
            },
            onDelete = { account ->
                scope.launch { AccountManager.delete(account.phone) }
            },
            onAddAccount = {
                showAccountSheet = false
                onAddAccount()
            },
            onOpenBaiduAk = {
                showAccountSheet = false
                showBaiduAkSheet = true
            },
            onLogout = {
                showAccountSheet = false
                showLogoutConfirm = true
            }
        )
    }

    if (showBaiduAkSheet) {
        BaiduAkSetupSheet(
            initialAk = BaiduMapSdk.apiKey(context),
            onDismiss = { showBaiduAkSheet = false },
            onAkSaved = { ak -> baiduAkConfigured = ak.isNotBlank() },
            onAkCleared = { baiduAkConfigured = false }
        )
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            containerColor = CxColors.Surface,
            titleContentColor = CxColors.TextPrimary,
            textContentColor = CxColors.TextSecondary,
            shape = RoundedCornerShape(20.dp),
            title = { Text("退出当前账号？", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "将移除当前账号的登录状态与已保存的 Cookie，其他已保存账号不受影响。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                CxPrimaryButton(
                    text = "退出",
                    onClick = {
                        showLogoutConfirm = false
                        scope.launch { AccountManager.logoutCurrent() }
                    },
                    minHeight = 40.dp
                )
            },
            dismissButton = {
                CxSecondaryButton(
                    text = "取消",
                    onClick = { showLogoutConfirm = false },
                    minHeight = 40.dp
                )
            }
        )
    }
}

/** 顶部栏：左上角显示当前登录账号，右上角提供刷新。 */
@Composable
private fun HomeHeader(
    account: AccountState,
    onAccountClick: () -> Unit,
    onRefresh: (() -> Unit)?,
    refreshing: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CxColors.Background)
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 6.dp)
            .height(48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClick = onAccountClick)
                .padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CxAvatar(
                text = account.realname.ifBlank { account.phone }.ifBlank { "C" },
                size = 36.dp,
                color = SignColors.avatarColor(account.phone)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f, fill = false)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = account.realname.ifBlank { "学习通账号" },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(3.dp))
                    Icon(
                        imageVector = Icons.Filled.ExpandMore,
                        contentDescription = "切换账号",
                        tint = CxColors.TextTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = maskPhone(account.phone).ifBlank { "点击管理账号" },
                    fontSize = 11.sp,
                    color = CxColors.TextSecondary,
                    maxLines = 1
                )
            }
        }
        if (onRefresh != null) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(CxColors.SurfaceAlt)
                    .border(1.dp, SignColors.Accent.copy(alpha = 0.35f), CircleShape)
                    .clickable(enabled = !refreshing, onClick = onRefresh),
                contentAlignment = Alignment.Center
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = SignColors.Accent,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "刷新",
                        tint = SignColors.Accent,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}

/** 账号切换底部弹层：已保存账号快速切换、添加账号、退出当前账号。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountSwitcherSheet(
    accounts: List<SavedAccount>,
    currentPhone: String,
    baiduAkConfigured: Boolean,
    onDismiss: () -> Unit,
    onSwitch: (String) -> Unit,
    onDelete: (SavedAccount) -> Unit,
    onAddAccount: () -> Unit,
    onOpenBaiduAk: () -> Unit,
    onLogout: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingDelete by remember { mutableStateOf<SavedAccount?>(null) }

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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 12.dp)
                .navigationBarsPadding()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("账号", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = CxColors.TextPrimary)
                    Spacer(Modifier.height(2.dp))
                    Text("点击账号即可免登录切换", fontSize = 12.sp, color = CxColors.TextSecondary)
                }
                CxChip(text = "${accounts.size} 个账号", color = SignColors.Accent)
            }
            Spacer(Modifier.height(14.dp))

            Column(
                modifier = Modifier
                    .heightIn(max = 340.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                accounts.forEach { acc ->
                    val isCurrent = acc.phone == currentPhone
                    CxCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { if (!isCurrent) onSwitch(acc.phone) },
                        padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        background = if (isCurrent) CxColors.SurfaceAlt else CxColors.Surface,
                        borderColor = if (isCurrent) SignColors.Accent.copy(alpha = 0.45f) else CxColors.Border
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CxAvatar(
                                text = acc.initial,
                                size = 38.dp,
                                color = SignColors.avatarColor(acc.phone)
                            )
                            Spacer(Modifier.width(12.dp))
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
                                    if (isCurrent) {
                                        Spacer(Modifier.width(8.dp))
                                        CxChip(text = "当前", color = SignColors.Accent)
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = maskPhone(acc.phone),
                                    fontSize = 12.sp,
                                    color = CxColors.TextSecondary
                                )
                            }
                            IconButton(
                                onClick = { pendingDelete = acc },
                                modifier = Modifier.size(36.dp)
                            ) {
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

            Spacer(Modifier.height(12.dp))
            CxCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenBaiduAk,
                padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                background = if (baiduAkConfigured) CxColors.Surface else CxColors.SurfaceAlt,
                borderColor = if (baiduAkConfigured) CxColors.Border else SignColors.Warning.copy(alpha = 0.35f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = if (baiduAkConfigured) SignColors.Accent else SignColors.Warning,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "百度地图 AK",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (baiduAkConfigured) "已配置，可查看引导、更换或清除" else "未配置，点击查看获取与填写方法",
                            fontSize = 12.sp,
                            color = CxColors.TextSecondary
                        )
                    }
                    CxChip(
                        text = if (baiduAkConfigured) "已启用" else "未配置",
                        color = if (baiduAkConfigured) SignColors.Success else SignColors.Warning
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            CxSecondaryButton(
                text = "添加账号",
                onClick = onAddAccount,
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Filled.Add,
                minHeight = 48.dp,
                borderColor = SignColors.Accent.copy(alpha = 0.45f),
                contentColor = SignColors.Accent
            )
            Spacer(Modifier.height(4.dp))
            CxTextButton(
                text = "退出当前账号",
                onClick = onLogout,
                modifier = Modifier.fillMaxWidth(),
                color = SignColors.Danger
            )
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = CxColors.Surface,
            titleContentColor = CxColors.TextPrimary,
            textContentColor = CxColors.TextSecondary,
            shape = RoundedCornerShape(20.dp),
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
                    text = "删除",
                    onClick = {
                        pendingDelete = null
                        onDelete(target)
                    },
                    minHeight = 40.dp
                )
            },
            dismissButton = {
                CxSecondaryButton(
                    text = "取消",
                    onClick = { pendingDelete = null },
                    minHeight = 40.dp
                )
            }
        )
    }
}

@Composable
private fun CourseTab(
    activeList: List<ActivityBrief>, loading: Boolean, error: String?,
    onRefresh: () -> Unit,
    signedIds: Set<String>, signedLogs: Map<String, SignLog>, hiddenKeys: Set<String>,
    onMarkSigned: (Long) -> Unit,
    onHideSigns: (Collection<String>) -> Unit, onUnhideSigns: (Collection<String>) -> Unit,
    client: CxClient, settings: AccountState,
    scope: kotlinx.coroutines.CoroutineScope,
    logDao: com.cx.sign.data.SignLogDao,
    onPickPhoto: () -> Unit,
    mainActivity: MainActivity?
) {
    // 签到码、手势、二维码共用凭证弹窗；二维码从剪贴板拿到有效内容时直接提交。
    val ctx = LocalContext.current
    var codeDialogBrief by remember { mutableStateOf<ActivityBrief?>(null) }
    var codeDialogDetail by remember { mutableStateOf<ActivityDetail?>(null) }
    var codeDialogInput by remember { mutableStateOf("") }
    var codeDialogError by remember { mutableStateOf<String?>(null) }
    var codeDialogSigning by remember { mutableStateOf(false) }
    var toolbarMsg by remember { mutableStateOf<String?>(null) }
    val savedLocs by CxApp.instance.settings.savedLocations.collectAsState(initial = emptyList())
    var codeDialogLocLat by remember { mutableStateOf("") }
    var codeDialogLocLng by remember { mutableStateOf("") }
    var codeDialogLocText by remember { mutableStateOf("") }
    val pickerUi = rememberLocationPickerUiState()
    var codeDialogPickedPlace by remember { mutableStateOf<BaiduPlace?>(null) }
    val openCodeLocMapPicker = rememberBaiduMapPicker { place ->
        codeDialogLocLat = place.lat
        codeDialogLocLng = place.lng
        codeDialogLocText = place.fullName
        codeDialogPickedPlace = place
        codeDialogError = null
    }

    // 可见列表 = 当前进行中的签到 - 本地已隐藏；已完成/未完成由本地成功签到记录 + 本次会话成功标记派生
    val visibleActivities = activeList.filterNot { hiddenKeys.contains(SignActivityKeys.course(it.id)) }
    val hiddenActivities = activeList.filter { hiddenKeys.contains(SignActivityKeys.course(it.id)) }
    val doneCount = visibleActivities.count { signedIds.contains(it.id.toString()) }
    val pendingCount = visibleActivities.size - doneCount
    val visibleKeySet = visibleActivities.map { SignActivityKeys.course(it.id) }.toSet()
    val activeKeySet = activeList.map { SignActivityKeys.course(it.id) }.toSet()
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf(setOf<String>()) }
    var lastHiddenKeys by remember { mutableStateOf(listOf<String>()) }

    LaunchedEffect(visibleKeySet) {
        selectedKeys = selectedKeys.intersect(visibleKeySet)
    }

    fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
    }

    fun toggleSelection(key: String) {
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }

    fun defaultSignLocation(): SignLocation? {
        val lat = settings.lat.ifBlank { savedLocs.firstOrNull()?.lat.orEmpty() }
        val lng = settings.lng.ifBlank { savedLocs.firstOrNull()?.lng.orEmpty() }
        val text = settings.locText.ifBlank {
            val sl = savedLocs.firstOrNull()
            if (sl == null) "" else sl.uploadText.ifBlank { sl.coordinateText }
        }
        return runCatching { SignLocation.fromInput(lat, lng, text) }.getOrNull()
    }

    fun openCredentialDialog(
        brief: ActivityBrief, detail: ActivityDetail,
        initialInput: String = "", location: SignLocation? = null
    ) {
        codeDialogBrief = brief
        codeDialogDetail = detail
        codeDialogInput = initialInput
        codeDialogError = null
        val base = location ?: defaultSignLocation()
        codeDialogLocLat = base?.latitude ?: settings.lat
        codeDialogLocLng = base?.longitude ?: settings.lng
        codeDialogLocText = base?.text ?: settings.locText
    }

    fun readClipboardText(): String = runCatching {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
    }.getOrNull().orEmpty().trim()

    /** 读取剪贴板里的二维码：支持文本链接/enc，也支持剪贴板中的二维码图片（本地 ZXing 识别） */
    fun readClipboardQrContent(): String? = readQrFromClipboard(ctx)

    suspend fun executeCredential(
        brief: ActivityBrief, detail: ActivityDetail, raw: String,
        location: SignLocation? = null
    ): SignOutcome {
        if (detail.ifopenAddress == 1 && location == null) {
            return SignOutcome(SignResult.NEED_LOCATION, "该签到设置了指定地点，请先选择签到地点")
        }
        if (location != null) {
            runCatching { CxApp.instance.settings.updateLocation(location.latitude, location.longitude, location.text) }
        }
        val outcome = if (detail.otherId == 2) {
            val parsed = QrCodePayload.parse(raw)
            when {
                parsed == null -> SignOutcome(SignResult.NEED_QR, "无法解析二维码内容，请粘贴二维码链接/内容或 enc")
                !parsed.activeId.isNullOrBlank() &&
                    parsed.activeId != brief.id.toString() && parsed.activeId != detail.id.toString() ->
                    SignOutcome(SignResult.NEED_QR, "该二维码属于活动 ${parsed.activeId}，与当前活动不一致")
                else -> doCourseSign(
                    client, detail, settings, brief = brief, loc = location,
                    qrEnc = parsed.enc, qrCode = parsed.code
                )
            }
        } else {
            doCourseSign(client, detail, settings, brief = brief, loc = location, code = raw)
        }
        val isSignOut = brief.isSignOut || detail.isSignOut
        val activityName = (brief.name?.takeIf { it.isNotBlank() }
            ?: brief.nameOne?.takeIf { it.isNotBlank() }
            ?: brief.id.toString()).let {
            if (isSignOut && !it.contains("签退")) "${it}（签退）" else it
        }
        logDao.insert(
            SignLog(
                courseName = brief.course?.name ?: "",
                activityId = brief.id.toString(),
                activityName = activityName,
                signType = detail.otherId,
                result = outcome.result.displayFor(isSignOut)
            )
        )
        if (outcome.result == SignResult.SUCCESS || outcome.result == SignResult.ALREADY) {
            onMarkSigned(brief.id)
            val label = when (detail.otherId) {
                2 -> if (isSignOut) "二维码签退" else "二维码签到"
                3 -> if (isSignOut) "手势签退" else "手势签到"
                else -> if (isSignOut) "签退码签到" else "签到码签到"
            }
            toolbarMsg = "$label：${outcome.result.displayFor(isSignOut)}"
        } else if (outcome.result == SignResult.EXPIRED || outcome.result == SignResult.NO_ENTRY) {
            onHideSigns(listOf(SignActivityKeys.course(brief.id)))
            toolbarMsg = if (isSignOut) "该签退已结束，已从列表移除" else "该签到已结束，已从列表移除"
        }
        return outcome
    }

    suspend fun submitDirectCredential(
        brief: ActivityBrief, detail: ActivityDetail, raw: String,
        location: SignLocation? = null
    ) {
        val label = when (detail.otherId) {
            2 -> "二维码签到"
            3 -> "手势签到"
            else -> "签到码签到"
        }
        toolbarMsg = "正在提交${label}..."
        val outcome = executeCredential(brief, detail, raw, location)
        val ended = outcome.result == SignResult.EXPIRED || outcome.result == SignResult.NO_ENTRY
        if (outcome.result != SignResult.SUCCESS && outcome.result != SignResult.ALREADY && !ended) {
            openCredentialDialog(brief, detail, initialInput = raw, location = location)
            codeDialogError = outcome.error?.takeIf { it.isNotBlank() } ?: outcome.result.display
            toolbarMsg = null
        }
    }

    fun requestCredentialSign(brief: ActivityBrief, detail: ActivityDetail) {
        toolbarMsg = null
        val needsLoc = detail.ifopenAddress == 1
        val autoLoc = if (needsLoc) defaultSignLocation() else null
        if (detail.otherId == 5 || detail.otherId == 3) {
            // 签到码/手势：优先使用服务端下发的 signCode 直接签到（无需手动输入）。
            // 服务端不再下发时尝试从剪贴板取码：带“签到码/手势：”前缀直接提交，纯数字则回填弹窗一键确认。
            val autoCode = detail.signCode.takeIf { it.isNotBlank() }
            if (autoCode != null) {
                if (needsLoc && autoLoc == null) {
                    openCredentialDialog(brief, detail, initialInput = autoCode)
                } else {
                    scope.launch { submitDirectCredential(brief, detail, autoCode, autoLoc) }
                }
                return
            }
            val extracted = extractSignCodeFromText(readClipboardText(), detail.otherId, detail.numberCount)
            if (extracted != null) {
                val (code, strong) = extracted
                if (strong && (!needsLoc || autoLoc != null)) {
                    scope.launch { submitDirectCredential(brief, detail, code, autoLoc) }
                } else {
                    openCredentialDialog(brief, detail, initialInput = code, location = autoLoc)
                }
                return
            }
            openCredentialDialog(brief, detail, location = autoLoc)
            return
        }
        if (detail.otherId != 2) {
            openCredentialDialog(brief, detail)
            return
        }
        // 二维码：详情带有 enc 直接提交；否则自动读取剪贴板（文本链接/enc 或二维码图片）并直接签到
        val directEnc = detail.enc?.takeIf { it.isNotBlank() && it != "null" }
        if (directEnc != null) {
            if (needsLoc && autoLoc == null) openCredentialDialog(brief, detail, initialInput = directEnc)
            else scope.launch { submitDirectCredential(brief, detail, directEnc, autoLoc) }
            return
        }
        val clipQr = readClipboardQrContent()
        if (clipQr != null) {
            if (needsLoc && autoLoc == null) openCredentialDialog(brief, detail, initialInput = clipQr)
            else scope.launch { submitDirectCredential(brief, detail, clipQr, autoLoc) }
        } else {
            openCredentialDialog(brief, detail, location = autoLoc)
        }
    }

    val activeUndoKeys = lastHiddenKeys.filter { hiddenKeys.contains(it) && activeKeySet.contains(it) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 6.dp,
                bottom = if (selectionMode) 250.dp else 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "hero") {
                Column {
                    Text("课程签到", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = CxColors.TextPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text("汇总并处理进行中的课程签到 · 手动刷新", fontSize = 12.sp, color = CxColors.TextSecondary)
                }
            }
            error?.let { e ->
                item(key = "error") { CxNotice(message = e, tone = SignColors.Danger) }
            }
            toolbarMsg?.let { msg ->
                val msgTone = when {
                    msg.contains("成功") || msg.contains("已签到") -> SignColors.Success
                    msg.contains("结束") || msg.contains("没有") || msg.contains("不一致") -> SignColors.Warning
                    else -> SignColors.Accent
                }
                item(key = "msg") { CxNotice(message = msg, tone = msgTone) }
            }
            item(key = "active_header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CxSectionHeader(
                        title = "进行中的签到",
                        count = visibleActivities.size,
                        trailing = {
                            if (visibleActivities.isNotEmpty()) {
                                CxSecondaryButton(
                                    text = if (selectionMode) "退出管理" else "批量管理",
                                    onClick = {
                                        if (selectionMode) exitSelection() else {
                                            selectionMode = true
                                            toolbarMsg = null
                                        }
                                    },
                                    minHeight = 34.dp,
                                    borderColor = if (selectionMode) SignColors.Accent.copy(alpha = 0.5f) else CxColors.BorderStrong,
                                    contentColor = if (selectionMode) SignColors.Accent else CxColors.TextPrimary
                                )
                            }
                        }
                    )
                    if (visibleActivities.isNotEmpty()) {
                        SignSummaryChips(
                            pendingCount = pendingCount,
                            doneCount = doneCount,
                            hiddenCount = hiddenActivities.size,
                            onRestoreHidden = {
                                onUnhideSigns(hiddenActivities.map { SignActivityKeys.course(it.id) })
                            }
                        )
                    } else if (hiddenActivities.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            CxTextButton(
                                text = "恢复隐藏的 ${hiddenActivities.size} 个签到",
                                onClick = {
                                    onUnhideSigns(hiddenActivities.map { SignActivityKeys.course(it.id) })
                                },
                                color = SignColors.Accent
                            )
                        }
                    }
                }
            }
            if (activeUndoKeys.isNotEmpty()) {
                item(key = "undo") {
                    HiddenUndoBar(
                        count = activeUndoKeys.size,
                        onUndo = {
                            onUnhideSigns(activeUndoKeys)
                            lastHiddenKeys = emptyList()
                        }
                    )
                }
            }
            if (visibleActivities.isEmpty()) {
                item(key = "empty") {
                    when {
                        loading -> CxLoadingRow("正在获取课程签到...")
                        hiddenActivities.isNotEmpty() -> CxEmptyState(
                            title = "当前签到已全部隐藏",
                            hint = "点击上方「恢复隐藏的签到」可重新显示，也可等待新的签到"
                        )
                        else -> CxEmptyState(
                            title = "暂无进行中的签到",
                            hint = "点击右上角刷新获取最新课程签到"
                        )
                    }
                }
            } else {
                items(visibleActivities, key = { it.id }) { brief ->
                    val activityKey = SignActivityKeys.course(brief.id)
                    ActivityItem(
                        brief = brief, client = client, settings = settings,
                        signed = signedIds.contains(brief.id.toString()),
                        signedLog = signedLogs[brief.id.toString()],
                        selectionMode = selectionMode,
                        selected = activityKey in selectedKeys,
                        onToggleSelect = { toggleSelection(activityKey) },
                        onResult = { result, signType ->
                            scope.launch {
                                logDao.insert(
                                    SignLog(
                                        courseName = brief.course?.name ?: "",
                                        activityId = brief.id.toString(),
                                        activityName = brief.name?.takeIf { it.isNotBlank() }
                                            ?: brief.nameOne?.takeIf { it.isNotBlank() }
                                            ?: brief.id.toString(),
                                        signType = signType, result = result.displayFor(brief.isSignOut || brief.looksLikeSignOutByName)
                                    )
                                )
                            }
                            when (result) {
                                SignResult.SUCCESS, SignResult.ALREADY -> onMarkSigned(brief.id)
                                SignResult.EXPIRED, SignResult.NO_ENTRY -> {
                                    toolbarMsg = "该签到已结束，已从列表移除"
                                    onHideSigns(listOf(activityKey))
                                }
                                else -> {}
                            }
                        },
                        onPickPhoto = onPickPhoto, mainActivity = mainActivity,
                        onRequestCredentialSign = { cur -> requestCredentialSign(brief, cur) }
                    )
                }
            }
        }

        if (selectionMode) {
            val allSelected = visibleActivities.isNotEmpty() && selectedKeys.size == visibleActivities.size
            SignSelectionBar(
                selectedCount = selectedKeys.size,
                pendingCount = pendingCount,
                doneCount = doneCount,
                allSelected = allSelected,
                onSelectAll = { selectedKeys = if (allSelected) emptySet() else visibleKeySet },
                onSelectPending = {
                    selectedKeys = visibleActivities
                        .filterNot { signedIds.contains(it.id.toString()) }
                        .map { SignActivityKeys.course(it.id) }
                        .toSet()
                },
                onSelectDone = {
                    selectedKeys = visibleActivities
                        .filter { signedIds.contains(it.id.toString()) }
                        .map { SignActivityKeys.course(it.id) }
                        .toSet()
                },
                onHide = {
                    val keys = selectedKeys.filter { visibleKeySet.contains(it) }
                    if (keys.isNotEmpty()) {
                        lastHiddenKeys = keys
                        onHideSigns(keys)
                        exitSelection()
                    }
                },
                onCancel = { exitSelection() },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    val dialogBrief = codeDialogBrief
    val dialogDetail = codeDialogDetail
    if (dialogBrief != null && dialogDetail != null) {
        val isGesture = dialogDetail.otherId == 3
        val isQr = dialogDetail.otherId == 2
        val activityName = dialogBrief.name?.takeIf { it.isNotBlank() }
            ?: dialogBrief.nameOne?.takeIf { it.isNotBlank() }
            ?: dialogBrief.id.toString()
        AlertDialog(
            onDismissRequest = {
                if (!codeDialogSigning) {
                    codeDialogBrief = null
                    codeDialogDetail = null
                }
            },
            containerColor = CxColors.Surface,
            titleContentColor = CxColors.TextPrimary,
            textContentColor = CxColors.TextSecondary,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    when {
                        isQr -> "二维码签到"
                        isGesture -> "手势签到"
                        else -> "签到码签到"
                    },
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "${dialogBrief.course?.name.orEmpty()} · $activityName",
                        color = CxColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            isQr && dialogDetail.ifRefreshEwm == 1 ->
                                "动态二维码会定时刷新，请粘贴/选择老师屏幕上最新的二维码或 enc 后点“签到”"
                            isQr -> "粘贴二维码链接/内容或 enc 后点“签到”"
                            isGesture -> "按九宫格顺序输入轨迹（1 2 3 / 4 5 6 / 7 8 9），如 L 形输入 1478"
                            else -> "请输入老师提供的签到码后点“签到”；也可复制到剪贴板后点“读取剪贴板”"
                        },
                        fontSize = 13.sp,
                        color = CxColors.TextPrimary
                    )
                    Spacer(Modifier.height(10.dp))
                    CxTextField(
                        value = codeDialogInput,
                        onValueChange = { codeDialogInput = it },
                        label = when {
                            isQr -> "二维码内容 / 链接 / enc"
                            isGesture -> "手势轨迹"
                            else -> "签到码"
                        },
                        singleLine = true,
                        enabled = !codeDialogSigning,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (isQr) KeyboardType.Text else KeyboardType.Number
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    CxSecondaryButton(
                        text = "读取剪贴板",
                        enabled = !codeDialogSigning,
                        onClick = {
                            val clip = if (isQr) {
                                readClipboardQrContent() ?: readClipboardText()
                            } else {
                                val raw = readClipboardText()
                                extractSignCodeFromText(raw, dialogDetail.otherId, dialogDetail.numberCount)?.first
                                    ?: raw.filter { it.isDigit() }
                            }
                            if (clip.isNotBlank()) {
                                codeDialogInput = clip
                                codeDialogError = null
                            } else {
                                codeDialogError = if (isQr) "剪贴板为空或未识别到二维码" else "剪贴板为空或没有可用签到码"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 40.dp
                    )
                    if (isQr) {
                        Spacer(Modifier.height(8.dp))
                        CxSecondaryButton(
                            text = "选择二维码图片（自动识别并签到）",
                            enabled = !codeDialogSigning,
                            onClick = {
                                val act = mainActivity
                                val b = dialogBrief
                                val d = dialogDetail
                                if (act == null || b == null || d == null) {
                                    codeDialogError = "当前无法打开相册"
                                    return@CxSecondaryButton
                                }
                                scope.launch {
                                    codeDialogSigning = true
                                    codeDialogError = null
                                    try {
                                        act.photoPicked = false
                                        act.openPhotoPicker()
                                        var waited = 0
                                        while (!act.photoPicked && waited < 300) {
                                            kotlinx.coroutines.delay(200); waited++
                                        }
                                        if (!act.photoPicked) {
                                            codeDialogError = "未选择二维码图片（超时）"
                                            return@launch
                                        }
                                        val uri = act.photoResultUri
                                        act.photoPicked = false
                                        if (uri == null) {
                                            codeDialogError = "未选择二维码图片"
                                            return@launch
                                        }
                                        val decoded = withContext(Dispatchers.IO) {
                                            QrImageDecoder.decodeUri(ctx, uri)
                                        }
                                        if (decoded.isNullOrBlank()) {
                                            codeDialogError = "图片中未识别到二维码"
                                            return@launch
                                        }
                                        if (QrCodePayload.parse(decoded) == null) {
                                            codeDialogInput = decoded
                                            codeDialogError = "识别到二维码但未解析到 enc：${decoded.take(80)}"
                                            return@launch
                                        }
                                        codeDialogInput = decoded
                                        val loc: SignLocation? = if (d.ifopenAddress == 1) {
                                            val norm = runCatching {
                                                SignLocation.fromInput(codeDialogLocLat, codeDialogLocLng, codeDialogLocText)
                                            }.getOrNull()
                                            if (norm == null) {
                                                codeDialogError = "签到地点格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
                                                return@launch
                                            }
                                            codeDialogLocLat = norm.latitude
                                            codeDialogLocLng = norm.longitude
                                            codeDialogLocText = norm.text
                                            norm
                                        } else null
                                        val res = executeCredential(b, d, decoded, loc)
                                        val ended = res.result == SignResult.EXPIRED || res.result == SignResult.NO_ENTRY
                                        if (res.result == SignResult.SUCCESS || res.result == SignResult.ALREADY || ended) {
                                            codeDialogBrief = null
                                            codeDialogDetail = null
                                        } else {
                                            codeDialogError = res.error?.takeIf { it.isNotBlank() } ?: res.result.display
                                        }
                                    } catch (e: Exception) {
                                        codeDialogError = "识别二维码失败: ${e.message}"
                                    } finally {
                                        codeDialogSigning = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = 40.dp
                        )
                    }
                    if (dialogDetail.ifopenAddress == 1) {
                        Spacer(Modifier.height(8.dp))
                        CxHairline()
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "该签到设置了指定地点" +
                                (dialogDetail.locationText?.takeIf { it.isNotBlank() }?.let { "：$it" } ?: "") +
                                (dialogDetail.locationRange?.takeIf { it.isNotBlank() }?.let { "（范围 $it 米）" } ?: ""),
                            fontSize = 12.sp,
                            color = SignColors.Warning
                        )
                        Text(
                            "可选择已保存地点或填写自定义签到地点，提交时将使用该坐标完成定位校验",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = CxColors.TextTertiary
                        )
                        Spacer(Modifier.height(6.dp))
                        LocationQuickActions(
                            savedCount = savedLocs.size,
                            onOpenMap = { openCodeLocMapPicker(codeDialogLocLat, codeDialogLocLng) },
                            onOpenSaved = { pickerUi.showSavedSheet = true }
                        )
                        val picked = codeDialogPickedPlace
                        if (picked != null &&
                            picked.lat == codeDialogLocLat &&
                            picked.lng == codeDialogLocLng &&
                            picked.fullName == codeDialogLocText
                        ) {
                            LocationPickedSummary(
                                title = "已由百度地图填入全名与 6 位坐标",
                                fullName = picked.fullName,
                                coordinateText = "${picked.lat}, ${picked.lng}",
                                sourceLabel = "百度地图",
                                onSave = { pickerUi.prepareSaveFromPlace(picked) },
                                onClear = { codeDialogPickedPlace = null }
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CxTextField(
                                value = codeDialogLocLat,
                                onValueChange = {
                                    codeDialogLocLat = it
                                    codeDialogPickedPlace = null
                                    codeDialogError = null
                                },
                                label = "纬度 (BD-09)",
                                modifier = Modifier.weight(1f)
                            )
                            CxTextField(
                                value = codeDialogLocLng,
                                onValueChange = {
                                    codeDialogLocLng = it
                                    codeDialogPickedPlace = null
                                    codeDialogError = null
                                },
                                label = "经度 (BD-09)",
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        CxTextField(
                            value = codeDialogLocText,
                            onValueChange = {
                                codeDialogLocText = it
                                codeDialogPickedPlace = null
                                codeDialogError = null
                            },
                            label = "地点名称（全名，上传用）",
                            placeholder = "可用上方百度地图选点自动生成全名",
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        CxSecondaryButton(
                            text = "保存当前地点（可添加备注名）",
                            onClick = {
                                if (!pickerUi.prepareSaveManual(codeDialogLocText, codeDialogLocLat, codeDialogLocLng)) {
                                    codeDialogError = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = 38.dp
                        )
                        LocationInputHint()
                    }
                    codeDialogError?.let {
                        Spacer(Modifier.height(8.dp))
                        CxNotice(message = it, tone = SignColors.Danger)
                    }
                }
            },
            confirmButton = {
                CxPrimaryButton(
                    text = "签到",
                    enabled = codeDialogInput.isNotBlank(),
                    loading = codeDialogSigning,
                    onClick = {
                        val b = codeDialogBrief ?: return@CxPrimaryButton
                        val d = codeDialogDetail ?: return@CxPrimaryButton
                        scope.launch {
                            codeDialogSigning = true
                            codeDialogError = null
                            try {
                                val loc: SignLocation? = if (d.ifopenAddress == 1) {
                                    val norm = runCatching {
                                        SignLocation.fromInput(codeDialogLocLat, codeDialogLocLng, codeDialogLocText)
                                    }.getOrNull()
                                    if (norm == null) {
                                        codeDialogError = "签到地点格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
                                        return@launch
                                    }
                                    codeDialogLocLat = norm.latitude
                                    codeDialogLocLng = norm.longitude
                                    codeDialogLocText = norm.text
                                    norm
                                } else null
                                val res = executeCredential(b, d, codeDialogInput, loc)
                                val ended = res.result == SignResult.EXPIRED || res.result == SignResult.NO_ENTRY
                                if (res.result == SignResult.SUCCESS || res.result == SignResult.ALREADY || ended) {
                                    codeDialogBrief = null
                                    codeDialogDetail = null
                                } else {
                                    codeDialogError = res.error?.takeIf { it.isNotBlank() } ?: res.result.display
                                }
                            } catch (e: Exception) {
                                codeDialogError = "失败: ${e.message}"
                            } finally {
                                codeDialogSigning = false
                            }
                        }
                    },
                    minHeight = 40.dp
                )
            },
            dismissButton = {
                CxSecondaryButton(
                    text = "取消",
                    enabled = !codeDialogSigning,
                    onClick = {
                        codeDialogBrief = null
                        codeDialogDetail = null
                    },
                    minHeight = 40.dp
                )
            }
        )
    }

    LocationPickerOverlays(
        uiState = pickerUi,
        savedLocations = savedLocs,
        onPickSaved = { sl ->
            val sign = sl.toSignLocationOrNull()
            if (sign != null) {
                // 只回填全名与 6 位坐标，备注名绝不回填、绝不上传
                codeDialogLocLat = sign.latitude
                codeDialogLocLng = sign.longitude
                codeDialogLocText = sign.text
                codeDialogPickedPlace = null
                codeDialogError = null
            } else {
                codeDialogError = "该已保存地点坐标无效，请重新选择"
            }
        },
        onOpenMap = { openCodeLocMapPicker(codeDialogLocLat, codeDialogLocLng) }
    )
}

@Composable
private fun GroupTab(
    groups: List<GroupBrief>,
    selectedGroup: GroupBrief?,
    groupActivities: List<GroupActivityBrief>,
    groupLoading: Boolean, groupError: String?, groupActivityLoading: Boolean,
    signedIds: Set<String>, signedLogs: Map<String, SignLog>, hiddenKeys: Set<String>,
    onRefreshGroups: () -> Unit,
    onRefreshGroupActivities: () -> Unit,
    onSelectGroup: (GroupBrief) -> Unit,
    onClearGroup: () -> Unit,
    onMarkSigned: (String) -> Unit,
    onHideSigns: (Collection<String>) -> Unit, onUnhideSigns: (Collection<String>) -> Unit,
    client: CxClient, settings: AccountState,
    scope: kotlinx.coroutines.CoroutineScope,
    logDao: com.cx.sign.data.SignLogDao,
    context: Context
) {
    var showManualDialog by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf(setOf<String>()) }
    var lastHiddenKeys by remember { mutableStateOf(listOf<String>()) }

    LaunchedEffect(selectedGroup?.chatId) {
        selectionMode = false
        selectedKeys = emptySet()
        lastHiddenKeys = emptyList()
    }

    fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
    }

    fun toggleSelection(key: String) {
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }

    if (selectedGroup == null) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "hero") {
                Column {
                    Text("群聊签到", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = CxColors.TextPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text("选择群聊查看并快速处理群内签到 · 手动刷新", fontSize = 12.sp, color = CxColors.TextSecondary)
                }
            }
            item(key = "actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CxPrimaryButton(
                        text = if (groupLoading) "刷新中..." else "刷新群列表",
                        onClick = onRefreshGroups,
                        modifier = Modifier.weight(1f),
                        loading = groupLoading,
                        minHeight = 42.dp
                    )
                    CxSecondaryButton(
                        text = "手动填写",
                        onClick = { showManualDialog = true },
                        modifier = Modifier.weight(1f),
                        icon = Icons.Filled.Edit,
                        minHeight = 42.dp,
                        borderColor = SignColors.Accent.copy(alpha = 0.45f),
                        contentColor = SignColors.Accent
                    )
                }
            }
            groupError?.let { e ->
                item(key = "error") { CxNotice(message = e, tone = SignColors.Danger) }
            }
            item(key = "header") {
                CxSectionHeader(title = "我的群聊", count = groups.size)
            }
            if (groups.isEmpty()) {
                item(key = "empty") {
                    if (groupLoading) CxLoadingRow("正在加载群列表...")
                    else CxEmptyState(title = "暂无群聊", hint = "点击刷新群列表，或使用手动填写提交群签到")
                }
            } else {
                items(groups, key = { it.chatId }) { g ->
                    CxCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onSelectGroup(g) },
                        padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CxAvatar(
                                text = g.name,
                                size = 34.dp,
                                color = SignColors.avatarColor(g.chatId)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = g.name,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CxColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "chatId ${g.chatId}",
                                    fontSize = 11.sp,
                                    color = CxColors.TextTertiary,
                                    maxLines = 1
                                )
                            }
                            CxChip(text = "查看签到", color = SignColors.Accent)
                        }
                    }
                }
            }
        }
    } else {
        val cur = selectedGroup
        fun keyOf(act: GroupActivityBrief): String =
            SignActivityKeys.group(cur.chatId, act.activeId)

        val visibleActivities = groupActivities.filterNot { hiddenKeys.contains(keyOf(it)) }
        val hiddenActivities = groupActivities.filter { hiddenKeys.contains(keyOf(it)) }
        val visibleKeySet = visibleActivities.map { keyOf(it) }.toSet()
        val activeKeySet = groupActivities.map { keyOf(it) }.toSet()
        val doneCount = visibleActivities.count { signedIds.contains(it.activeId) }
        val pendingCount = visibleActivities.size - doneCount
        val activeUndoKeys = lastHiddenKeys.filter { hiddenKeys.contains(it) && activeKeySet.contains(it) }

        LaunchedEffect(visibleKeySet) {
            selectedKeys = selectedKeys.intersect(visibleKeySet)
        }

        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 4.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = onClearGroup,
                        shape = RoundedCornerShape(10.dp),
                        color = CxColors.SurfaceAlt,
                        border = androidx.compose.foundation.BorderStroke(1.dp, CxColors.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回群列表",
                                tint = SignColors.Accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("群列表", fontSize = 12.sp, color = SignColors.Accent, fontWeight = FontWeight.Medium)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = cur.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        onClick = { if (!groupActivityLoading) onRefreshGroupActivities() },
                        shape = RoundedCornerShape(10.dp),
                        color = CxColors.SurfaceAlt,
                        border = androidx.compose.foundation.BorderStroke(1.dp, CxColors.Border)
                    ) {
                        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                            if (groupActivityLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    color = SignColors.Accent,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "刷新群内签到",
                                    tint = SignColors.Accent,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp, end = 16.dp, top = 4.dp,
                        bottom = if (selectionMode) 250.dp else 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "header") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CxSectionHeader(
                                title = "群内签到",
                                count = visibleActivities.size,
                                trailing = {
                                    if (visibleActivities.isNotEmpty()) {
                                        CxSecondaryButton(
                                            text = if (selectionMode) "退出管理" else "批量管理",
                                            onClick = {
                                                if (selectionMode) exitSelection() else selectionMode = true
                                            },
                                            minHeight = 34.dp,
                                            borderColor = if (selectionMode) SignColors.Accent.copy(alpha = 0.5f) else CxColors.BorderStrong,
                                            contentColor = if (selectionMode) SignColors.Accent else CxColors.TextPrimary
                                        )
                                    }
                                }
                            )
                            if (visibleActivities.isNotEmpty()) {
                                SignSummaryChips(
                                    pendingCount = pendingCount,
                                    doneCount = doneCount,
                                    hiddenCount = hiddenActivities.size,
                                    onRestoreHidden = { onUnhideSigns(hiddenActivities.map { keyOf(it) }) }
                                )
                            } else if (hiddenActivities.isNotEmpty()) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    CxTextButton(
                                        text = "恢复隐藏的 ${hiddenActivities.size} 个签到",
                                        onClick = { onUnhideSigns(hiddenActivities.map { keyOf(it) }) },
                                        color = SignColors.Accent
                                    )
                                }
                            }
                        }
                    }
                    if (activeUndoKeys.isNotEmpty()) {
                        item(key = "undo") {
                            HiddenUndoBar(
                                count = activeUndoKeys.size,
                                onUndo = {
                                    onUnhideSigns(activeUndoKeys)
                                    lastHiddenKeys = emptyList()
                                }
                            )
                        }
                    }
                    if (groupError != null && visibleActivities.isNotEmpty()) {
                        item(key = "refresh_error") {
                            CxNotice(message = groupError, tone = SignColors.Danger)
                        }
                    }
                    if (groupActivityLoading && groupActivities.isEmpty()) {
                        item(key = "loading") { CxLoadingRow("正在加载群内签到...") }
                    } else if (visibleActivities.isEmpty()) {
                        item(key = "empty") {
                            when {
                                hiddenActivities.isNotEmpty() -> CxEmptyState(
                                    title = "当前签到已全部隐藏",
                                    hint = "点击上方「恢复隐藏的签到」可重新显示，也可等待新的签到"
                                )
                                groupError != null -> CxEmptyState(
                                    title = "群内签到加载失败",
                                    hint = groupError
                                )
                                else -> CxEmptyState(
                                    title = "该群没有进行中的签到",
                                    hint = "点击右上角刷新获取最新群内签到"
                                )
                            }
                        }
                    } else {
                        items(visibleActivities, key = { it.activeId }) { act ->
                            val aKey = keyOf(act)
                            GroupActivityItem(
                                act = act, group = cur, client = client,
                                settings = settings, scope = scope, logDao = logDao,
                                signed = signedIds.contains(act.activeId),
                                signedLog = signedLogs[act.activeId],
                                selectionMode = selectionMode,
                                selected = aKey in selectedKeys,
                                onToggleSelect = { toggleSelection(aKey) },
                                onResult = { onMarkSigned(act.activeId) },
                                onEnded = { onHideSigns(listOf(aKey)) }
                            )
                        }
                    }
                }
            }

            if (selectionMode) {
                val allSelected = visibleActivities.isNotEmpty() && selectedKeys.size == visibleActivities.size
                SignSelectionBar(
                    selectedCount = selectedKeys.size,
                    pendingCount = pendingCount,
                    doneCount = doneCount,
                    allSelected = allSelected,
                    onSelectAll = { selectedKeys = if (allSelected) emptySet() else visibleKeySet },
                    onSelectPending = {
                        selectedKeys = visibleActivities
                            .filterNot { signedIds.contains(it.activeId) }
                            .map { keyOf(it) }
                            .toSet()
                    },
                    onSelectDone = {
                        selectedKeys = visibleActivities
                            .filter { signedIds.contains(it.activeId) }
                            .map { keyOf(it) }
                            .toSet()
                    },
                    onHide = {
                        val keys = selectedKeys.filter { visibleKeySet.contains(it) }
                        if (keys.isNotEmpty()) {
                            lastHiddenKeys = keys
                            onHideSigns(keys)
                            exitSelection()
                        }
                    },
                    onCancel = { exitSelection() },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }

    if (showManualDialog) {
        GroupSignDialog(
            client = client, settings = settings, context = context,
            logDao = logDao,
            onDismiss = { showManualDialog = false },
            onResult = { }
        )
    }
}

/** 已保存地点选择已迁移到 SavedLocationUi.kt 的底部弹层（SavedLocationSheet）。 */
@Composable
private fun GroupActivityItem(
    act: GroupActivityBrief,
    group: GroupBrief,
    client: CxClient,
    settings: AccountState,
    scope: kotlinx.coroutines.CoroutineScope,
    logDao: com.cx.sign.data.SignLogDao,
    signed: Boolean,
    signedLog: SignLog?,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onResult: (SignResult) -> Unit,
    onEnded: () -> Unit
) {
    var status by remember { mutableStateOf("") }
    var signing by remember { mutableStateOf(false) }
    var showLoc by remember { mutableStateOf(false) }
    var locLat by remember { mutableStateOf(settings.lat) }
    var locLng by remember { mutableStateOf(settings.lng) }
    var locText by remember { mutableStateOf(settings.locText) }
    val savedLocs by CxApp.instance.settings.savedLocations.collectAsState(initial = emptyList())
    val ctx = LocalContext.current
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var pendingCourseQr by remember { mutableStateOf<QrCodePayload.Parsed?>(null) }
    val pickerUi = rememberLocationPickerUiState()
    var pickedPlace by remember { mutableStateOf<BaiduPlace?>(null) }
    val openMapPicker = rememberBaiduMapPicker { place ->
        locLat = place.lat
        locLng = place.lng
        locText = place.fullName
        pickedPlace = place
        status = "已填入百度地图地点：${place.fullName}"
    }

    fun reportResult(res: SignResult) {
        when (res) {
            SignResult.SUCCESS, SignResult.ALREADY -> onResult(res)
            SignResult.EXPIRED, SignResult.NO_ENTRY -> onEnded()
            else -> {}
        }
    }

    /**
     * 手动群聊拍照签到：每次现场选图上传并提交，不使用、也不修改自动页默认设置里的照片。
     */
    suspend fun submitGroupPhoto() {
        status = "请从相册选择照片..."
        val outcome = pickAndUploadSignPhoto(client, settings.uid, "group_sign")
        val objectId: String
        val type: String
        when (outcome) {
            PhotoPickOutcome.Cancelled -> { status = "未选择照片"; return }
            is PhotoPickOutcome.Failure -> { status = "照片上传失败：${outcome.message}"; return }
            is PhotoPickOutcome.Success -> {
                objectId = outcome.photo.objectId
                type = outcome.photo.fileType
                status = "照片上传成功，提交签到..."
            }
        }
        val photoResult = """{"files":[{"name":"auto.$type","objectid":"$objectId","type":"$type"}]}"""
        val res = client.groupSubmit(
            act.activeId, group.chatId, settings.uid,
            realname = settings.realname,
            objectId = objectId,
            photoResult = photoResult
        )
        status = "结果: ${res.display}"
        logDao.insert(
            SignLog(
                courseName = group.name,
                activityId = act.activeId,
                activityName = act.name,
                signType = 0,
                groupChatId = group.chatId,
                result = res.display
            )
        )
        reportResult(res)
    }

    val done = signed
    val cardBorder = when {
        selected -> SignColors.Accent.copy(alpha = 0.75f)
        done -> SignColors.Success.copy(alpha = 0.4f)
        else -> CxColors.Border
    }
    CxCard(
        Modifier.fillMaxWidth(),
        onClick = if (selectionMode) ({ onToggleSelect() }) else null,
        padding = PaddingValues(14.dp),
        borderColor = cardBorder,
        background = if (selected) CxColors.SurfaceAlt else CxColors.Surface
    ) {
        Row(verticalAlignment = Alignment.Top) {
            if (selectionMode) {
                SignSelectIndicator(selected)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = act.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    (if (act.isSignOut) "课程签退" else if (act.isCourseSign) "课程签到" else "群聊签到") +
                        if (act.subTitle.isNotBlank()) " · ${act.subTitle}" else "",
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text("活动 #${act.activeId}", fontSize = 11.sp, color = CxColors.TextTertiary)
            }
            Spacer(Modifier.width(8.dp))
            CxChip(
                text = if (done) "已完成" else "未完成",
                color = if (done) SignColors.Success else SignColors.Warning
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            CxChip(
                text = if (act.isSignOut) "课程签退" else if (act.isCourseSign) "课程签到" else "群聊签到",
                color = if (act.isSignOut) SignColors.Warning else if (act.isCourseSign) SignColors.Teal else SignColors.Info
            )
            if (signedLog != null) {
                CxChip(
                    text = SignColors.typeLabel(signedLog.signType),
                    color = SignColors.typeColor(signedLog.signType)
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        if (done) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("已签到", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SignColors.Success)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        signedLog?.let { "完成时间 ${timeFmt.format(Date(it.timestamp))}" } ?: "已完成签到",
                        fontSize = 11.sp,
                        color = CxColors.TextSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                SignedBadge()
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val statusColor = if (status.isBlank()) {
                    if (selectionMode) CxColors.TextSecondary else SignColors.Warning
                } else signStatusColor(status)
                if (status.isNotBlank()) {
                    CxStatusDot(statusColor, 7.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = status.ifBlank {
                        if (selectionMode) "未完成 · 点击卡片选择" else "未完成 · 点击右侧按钮开始签到"
                    },
                    fontSize = 12.sp,
                    color = statusColor,
                    modifier = Modifier.weight(1f)
                )
                if (!selectionMode) {
                    Spacer(Modifier.width(10.dp))
                    CxPrimaryButton(
                        text = if (signing) "处理中" else "签到",
                        loading = signing,
                        enabled = !signing,
                        modifier = Modifier.widthIn(min = 84.dp),
                        onClick = signClick@{
                            if (done || signing) return@signClick
                            scope.launch {
                        signing = true; status = "预检中..."; pendingCourseQr = null
                        try {
                            if (act.isCourseSign) {
                                val aidLong = act.activeId.toLongOrNull()
                                    ?: throw IllegalStateException("活动 ID 异常")
                                val brief = ActivityBrief(
                                    id = aidLong, type = 2, status = 1,
                                    name = act.name, courseId = act.courseId, classId = act.classId
                                )
                                val detail = withContext(Dispatchers.IO) { client.activityDetail(aidLong) }
                                when {
                                    detail.ifPhoto == 1 -> status = "课程拍照签到，请到「课程」页选择照片提交"
                                    detail.otherId == 2 -> {
                                        val raw = readQrFromClipboard(ctx)
                                        val parsed = raw?.let { QrCodePayload.parse(it) }
                                        if (parsed == null ||
                                            (!parsed.activeId.isNullOrBlank() && parsed.activeId != aidLong.toString())
                                        ) {
                                            status = "请在剪贴板放入本活动最新二维码后重试，或到「课程」页处理"
                                        } else if (detail.ifopenAddress == 1) {
                                            pendingCourseQr = parsed
                                            showLoc = true
                                            status = "已读取二维码，确认指定地点后点“用此位置签到”"
                                        } else {
                                            val res = withContext(Dispatchers.IO) {
                                                doCourseSign(
                                                    client, detail, settings, brief = brief,
                                                    qrEnc = parsed.enc, qrCode = parsed.code
                                                )
                                            }
                                            status = "结果: ${res.result.display}" +
                                                (res.error?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: "")
                                            if (res.result == SignResult.SUCCESS || res.result == SignResult.ALREADY) {
                                                logDao.insert(
                                                    SignLog(
                                                        courseName = group.name,
                                                        activityId = act.activeId,
                                                        activityName = act.name,
                                                        signType = detail.otherId,
                                                        result = res.result.display
                                                    )
                                                )
                                            }
                                            reportResult(res.result)
                                        }
                                    }
                                    detail.otherId == 4 || detail.ifopenAddress == 1 -> {
                                        showLoc = true
                                        status = "课程位置签到，选择已保存位置或填经纬度后提交"
                                    }
                                    (detail.otherId == 3 || detail.otherId == 5) && detail.signCode.isBlank() ->
                                        status = "未获取到签到码/手势，请到「课程」页处理"
                                    else -> {
                                        val res = withContext(Dispatchers.IO) {
                                            doCourseSign(client, detail, settings, brief = brief)
                                        }
                                        status = "结果: ${res.result.display}" +
                                            (res.error?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: "")
                                        if (res.result == SignResult.SUCCESS || res.result == SignResult.ALREADY) {
                                            logDao.insert(
                                                SignLog(
                                                    courseName = group.name,
                                                    activityId = act.activeId,
                                                    activityName = act.name,
                                                    signType = detail.otherId,
                                                    result = res.result.display
                                                )
                                            )
                                        }
                                        reportResult(res.result)
                                    }
                                }
                            } else {
                                val pre = withContext(Dispatchers.IO) {
                                    client.groupPreStuSign(act.activeId, group.chatId, settings.uid)
                                }
                                when {
                                    pre.statusContent != null -> {
                                        val sc = pre.statusContent
                                        status = "状态: $sc"
                                        when {
                                            sc.contains("已签到") || sc.contains("已完成") || sc.contains("签到成功") ->
                                                reportResult(SignResult.ALREADY)
                                            sc.contains("结束") || sc.contains("过期") || sc.contains("截止") ->
                                                onEnded()
                                        }
                                    }
                                    !pre.canSubmit -> status = "提交入口不可用"
                                    pre.isPhoto -> {
                                        submitGroupPhoto()
                                    }
                                    pre.isLocation -> {
                                        showLoc = true
                                        status = "位置签到，选择已保存位置或填经纬度后提交"
                                    }
                                    else -> {
                                        val res = withContext(Dispatchers.IO) {
                                            client.groupSubmit(
                                                act.activeId, group.chatId, settings.uid,
                                                realname = settings.realname
                                            )
                                        }
                                        status = "结果: ${res.display}"
                                        scope.launch {
                                            logDao.insert(
                                                SignLog(
                                                    courseName = group.name,
                                                    activityId = act.activeId,
                                                    activityName = act.name,
                                                    signType = 0, groupChatId = group.chatId,
                                                    result = res.display
                                                )
                                            )
                                        }
                                        reportResult(res)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            status = "失败: ${e.message}"
                        } finally {
                            signing = false
                        }
                    }
                },
                minHeight = 38.dp
            )
                }
            }
        }

        if (showLoc && !done && !selectionMode) {
            Spacer(Modifier.height(12.dp))
            CxHairline()
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LocationQuickActions(
                    savedCount = savedLocs.size,
                    onOpenMap = { openMapPicker(locLat, locLng) },
                    onOpenSaved = { pickerUi.showSavedSheet = true }
                )
                pickedPlace?.let { place ->
                    if (place.lat == locLat && place.lng == locLng && place.fullName == locText) {
                        LocationPickedSummary(
                            title = "已由百度地图填入全名与 6 位坐标",
                            fullName = place.fullName,
                            coordinateText = "${place.lat}, ${place.lng}",
                            sourceLabel = "百度地图",
                            onSave = { pickerUi.prepareSaveFromPlace(place) },
                            onClear = { pickedPlace = null }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CxTextField(
                        value = locLat,
                        onValueChange = { v -> locLat = v; pickedPlace = null },
                        label = "纬度 (BD-09)",
                        modifier = Modifier.weight(1f)
                    )
                    CxTextField(
                        value = locLng,
                        onValueChange = { v -> locLng = v; pickedPlace = null },
                        label = "经度 (BD-09)",
                        modifier = Modifier.weight(1f)
                    )
                }
                CxTextField(
                    value = locText,
                    onValueChange = { v -> locText = v; pickedPlace = null },
                    label = "地点名称（全名，上传用）",
                    placeholder = "可用上方百度地图选点自动生成全名",
                    modifier = Modifier.fillMaxWidth()
                )
                CxSecondaryButton(
                    text = "保存当前地点（可添加备注名）",
                    onClick = {
                        if (!pickerUi.prepareSaveManual(locText, locLat, locLng)) {
                            status = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 40.dp
                )
                LocationInputHint()
                CxPrimaryButton(
                        text = if (signing) "提交中..." else "用此位置签到",
                        loading = signing,
                        enabled = !signing,
                        onClick = {
                            val norm = runCatching { SignLocation.fromInput(locLat, locLng, locText) }.getOrNull()
                            if (norm == null) {
                                status = "经纬度格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
                            } else {
                                locLat = norm.latitude; locLng = norm.longitude; locText = norm.text
                                scope.launch {
                                    signing = true
                                    status = "提交中..."
                                    try {
                                        CxApp.instance.settings.updateLocation(norm.latitude, norm.longitude, norm.text)
                                        if (act.isCourseSign) {
                                            val aidLong = act.activeId.toLongOrNull()
                                                ?: throw IllegalStateException("活动 ID 异常")
                                            val detail = withContext(Dispatchers.IO) { client.activityDetail(aidLong) }
                                            val brief = ActivityBrief(
                                                id = aidLong, type = 2, status = 1,
                                                name = act.name, courseId = act.courseId, classId = act.classId
                                            )
                                            val qrParsed = if (detail.otherId == 2) {
                                                pendingCourseQr ?: readQrFromClipboard(ctx)?.let { QrCodePayload.parse(it) }
                                            } else null
                                            if (detail.otherId == 2 && (qrParsed == null ||
                                                    (!qrParsed.activeId.isNullOrBlank() && qrParsed.activeId != aidLong.toString()))
                                            ) {
                                                status = "未读取到本活动最新二维码，请放到剪贴板后重试"
                                            } else {
                                                val outcome = withContext(Dispatchers.IO) {
                                                    doCourseSign(
                                                        client, detail, settings, brief = brief, loc = norm,
                                                        qrEnc = qrParsed?.enc, qrCode = qrParsed?.code
                                                    )
                                                }
                                                status = "结果: ${outcome.result.display}" +
                                                    (outcome.error?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: "")
                                                logDao.insert(
                                                    SignLog(
                                                        courseName = group.name,
                                                        activityId = act.activeId,
                                                        activityName = act.name,
                                                        signType = detail.otherId,
                                                        result = outcome.result.display
                                                    )
                                                )
                                                if (outcome.result == SignResult.SUCCESS || outcome.result == SignResult.ALREADY) {
                                                    showLoc = false
                                                    pendingCourseQr = null
                                                    onResult(outcome.result)
                                                } else if (outcome.result == SignResult.EXPIRED || outcome.result == SignResult.NO_ENTRY) {
                                                    showLoc = false
                                                    pendingCourseQr = null
                                                    onEnded()
                                                }
                                            }
                                        } else {
                                            val res = withContext(Dispatchers.IO) {
                                                client.groupSubmit(
                                                    act.activeId, group.chatId, settings.uid,
                                                    realname = settings.realname,
                                                    location = norm,
                                                    fid = settings.schoolId.ifBlank { "0" }
                                                )
                                            }
                                            status = "结果: ${res.display}"
                                            logDao.insert(
                                                SignLog(
                                                    courseName = group.name,
                                                    activityId = act.activeId,
                                                    activityName = act.name,
                                                    signType = 4,
                                                    groupChatId = group.chatId,
                                                    result = res.display
                                                )
                                            )
                                            if (res == SignResult.SUCCESS || res == SignResult.ALREADY) {
                                                showLoc = false
                                                onResult(res)
                                            } else if (res == SignResult.EXPIRED || res == SignResult.NO_ENTRY) {
                                                showLoc = false
                                                onEnded()
                                            }
                                        }
                                    } catch (e: Exception) {
                                        status = "失败: ${e.message}"
                                    } finally {
                                        signing = false
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 42.dp
                    )
                CxSecondaryButton(
                    text = "取消",
                    onClick = { showLoc = false },
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 38.dp
                )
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
                locLat = sign.latitude
                locLng = sign.longitude
                locText = sign.text
                pickedPlace = null
                status = "已回填全名与坐标：${sl.displayTitle}"
            } else {
                status = "该已保存地点坐标无效，请重新选择"
            }
        },
        onOpenMap = { openMapPicker(locLat, locLng) }
    )
}

@Composable
private fun RecordsTab(logs: List<SignLog>) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "hero") {
            Column {
                Text("签到记录", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = CxColors.TextPrimary)
                Spacer(Modifier.height(4.dp))
                Text("最近 200 条签到记录", fontSize = 12.sp, color = CxColors.TextSecondary)
            }
        }
        if (logs.isEmpty()) {
            item(key = "empty") {
                CxEmptyState(title = "还没有签到记录", hint = "完成一次签到后会自动记录在这里")
            }
        } else {
            items(logs, key = { it.id }) { log ->
                RecordCard(log = log, time = formatter.format(Date(log.timestamp)))
            }
        }
    }
}

@Composable
private fun RecordCard(log: SignLog, time: String) {
    val statusColor = SignColors.resultColor(log.result)
    val ok = SignColors.isSuccess(log.result)
    CxCard(
        Modifier.fillMaxWidth(),
        padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        borderColor = statusColor.copy(alpha = 0.28f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = log.courseName.ifBlank { log.activityName },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (log.courseName.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = log.activityName,
                        fontSize = 12.sp,
                        color = CxColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CxChip(text = signTypeLabel(log.signType), color = SignColors.typeColor(log.signType))
                    Spacer(Modifier.width(8.dp))
                    Text(time, fontSize = 11.sp, color = CxColors.TextTertiary)
                }
            }
            Spacer(Modifier.width(10.dp))
            Row(
                modifier = Modifier.widthIn(max = 122.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                CxStatusDot(statusColor, 7.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    text = log.result,
                    fontSize = 12.sp,
                    fontWeight = if (ok) FontWeight.Medium else FontWeight.Normal,
                    color = statusColor,
                    textAlign = TextAlign.End,
                    maxLines = 2
                )
            }
        }
    }
}

private fun signTypeLabel(type: Int): String = when (type) {
    0 -> "普通"
    2 -> "二维码"
    3 -> "手势"
    4 -> "位置"
    5 -> "签到码"
    else -> "其他"
}

private data class SignOutcome(val result: SignResult, val error: String? = null)

/** 执行单次课程签到（外部 suspend helper） */
/** 从剪贴板文本提取签到码/手势轨迹；second=true 表示文本带明确前缀（可安全一键提交），否则仅回填待确认 */
private fun extractSignCodeFromText(text: String, otherId: Int, numberCount: Int): Pair<String, Boolean>? {
    val s = text.trim()
    if (s.isEmpty()) return null
    if (otherId == 3) {
        val strong = Regex("""(?:手势(?:轨迹|密码|图案)?|signCode)\s*[：:=]?\s*([1-9]{4,9})""", RegexOption.IGNORE_CASE)
            .find(s)
        if (strong != null) return strong.groupValues[1] to true
        // 纯手势轨迹（1-9、不重复、4~9 位）直接视为有效，复制后点击即可签到
        if (s.matches(Regex("[1-9]{4,9}")) && s.toSet().size == s.length) return s to true
        return null
    }
    val strong = Regex("""(?:签到码|口令|密码|signCode|code)\s*[：:=]?\s*(\d{3,8})""", RegexOption.IGNORE_CASE)
        .find(s)
    if (strong != null) return strong.groupValues[1] to true
    if (s.matches(Regex("\\d{3,8}")) && (numberCount <= 0 || s.length == numberCount)) return s to false
    return null
}

/** 读取剪贴板里的二维码：支持文本链接/enc，也支持剪贴板中的二维码图片（本地 ZXing 识别） */
private fun readQrFromClipboard(ctx: Context): String? {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    val text = runCatching { clip.getItemAt(0).coerceToText(ctx)?.toString() }.getOrNull().orEmpty().trim()
    if (QrCodePayload.parse(text) != null) return text
    for (i in 0 until clip.itemCount) {
        val uri = runCatching { clip.getItemAt(i).uri }.getOrNull() ?: continue
        val decoded = runCatching { QrImageDecoder.decodeUri(ctx, uri) }.getOrNull() ?: continue
        if (QrCodePayload.parse(decoded) != null) return decoded
    }
    return null
}

private suspend fun doCourseSign(
    client: CxClient, detail: ActivityDetail, settings: AccountState,
    brief: ActivityBrief? = null,
    objectId: String? = null, loc: SignLocation? = null, code: String? = null,
    qrEnc: String? = null, qrCode: String? = null
): SignOutcome {
    val ctx = CxClient.SignContext(
        activity = detail, uid = settings.uid.toLong(), fid = settings.schoolId,
        realname = settings.realname, objectId = objectId, location = loc, signCode = code,
        qrEnc = qrEnc, qrCode = qrCode,
        faceObjectId = settings.faceObjectId.takeIf { it.isNotBlank() },
        courseId = brief?.courseId.orEmpty(), classId = brief?.classId.orEmpty()
    )
    return runCatching { client.handleCourseSign(ctx) }
        .fold(
            onSuccess = { SignOutcome(it) },
            onFailure = { e ->
                SignOutcome(if (e is SignException) e.result else SignResult.UNKNOWN, e.message)
            }
        )
}

@Composable
private fun ActivityItem(
    brief: ActivityBrief, client: CxClient, settings: AccountState,
    signed: Boolean, signedLog: SignLog?,
    selectionMode: Boolean, selected: Boolean, onToggleSelect: () -> Unit,
    onResult: (SignResult, Int) -> Unit, onPickPhoto: () -> Unit, mainActivity: MainActivity?,
    onRequestCredentialSign: (ActivityDetail) -> Unit
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val mainAct = MainActivity.instance ?: mainActivity
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var signing by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<ActivityDetail?>(null) }
    var status by remember { mutableStateOf("") }
    var showLocConfig by remember { mutableStateOf(false) }
    var locLat by remember { mutableStateOf(settings.lat) }
    var locLng by remember { mutableStateOf(settings.lng) }
    var locText by remember { mutableStateOf(settings.locText) }
    val savedLocs by CxApp.instance.settings.savedLocations.collectAsState(initial = emptyList())
    val pickerUi = rememberLocationPickerUiState()
    var pickedPlace by remember { mutableStateOf<BaiduPlace?>(null) }
    val openMapPicker = rememberBaiduMapPicker { place ->
        locLat = place.lat
        locLng = place.lng
        locText = place.fullName
        pickedPlace = place
        status = "已填入百度地图地点：${place.fullName}"
    }

    // 拍照签到一条龙：点签到 → 开相册 → 轮询等待选图 → 上传云盘 → 提交（可携带位置签到坐标）
    fun launchPhotoSign(loc: SignLocation? = null) {
        val act = mainAct ?: run {
            status = "MainActivity 不可用"; return
        }
        scope.launch {
            act.openPhotoPicker()
            var waited = 0
            while (!act.photoPicked && waited < 300) {
                kotlinx.coroutines.delay(200); waited++
            }
            if (!act.photoPicked) { status = "未选择照片（超时）"; return@launch }
            val uri = act.photoResultUri ?: run { status = "未选择照片"; return@launch }
            act.photoPicked = false

            signing = true
            status = "上传照片中..."
            try {
                val file = contentUriToJpegFile(ctx, uri)
                val photoName = "sign_${System.currentTimeMillis()}.jpg"
                val pan = client.getPanToken()
                val puid = pan.puid.ifBlank { settings.uid }
                val realObjectId = client.uploadToPan(pan, puid, file, photoName)
                status = "上传成功，签到中..."
                val curDetail = detail ?: run { status = "详情丢失，请刷新列表"; signing = false; return@launch }
                val res = doCourseSign(client, curDetail, settings, brief = brief, objectId = realObjectId, loc = loc)
                status = res.error?.takeIf { it.isNotBlank() } ?: "结果: ${res.result.display}"
                onResult(res.result, curDetail.otherId)
            } catch (e: Exception) {
                status = "拍照签到失败 ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                signing = false
            }
        }
    }

    val detailNow = detail
    val typeAccent = detailNow?.let {
        if (it.ifPhoto == 1) SignColors.Rose else SignColors.typeColor(it.otherId)
    }
    val done = signed
    val cardBorder = when {
        selected -> SignColors.Accent.copy(alpha = 0.75f)
        done -> SignColors.Success.copy(alpha = 0.4f)
        typeAccent != null -> typeAccent.copy(alpha = 0.32f)
        else -> CxColors.Border
    }
    CxCard(
        Modifier.fillMaxWidth(),
        onClick = if (selectionMode) ({ onToggleSelect() }) else null,
        padding = PaddingValues(14.dp),
        borderColor = cardBorder,
        background = if (selected) CxColors.SurfaceAlt else CxColors.Surface
    ) {
        Row(verticalAlignment = Alignment.Top) {
            if (selectionMode) {
                SignSelectIndicator(selected)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!selectionMode && typeAccent != null) {
                        CxStatusDot(typeAccent, 7.dp)
                        Spacer(Modifier.width(7.dp))
                    }
                    val title = brief.name?.takeIf { it.isNotBlank() }
                        ?: brief.nameOne?.takeIf { it.isNotBlank() }
                        ?: "#${brief.id}"
                    Text(
                        text = title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = brief.course?.name.orEmpty().ifBlank { "未知课程" },
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            CxChip(
                text = if (done) "已完成" else "未完成",
                color = if (done) SignColors.Success else SignColors.Warning
            )
        }

        Spacer(Modifier.height(8.dp))
        val isSignOutActivity = brief.isSignOut || brief.looksLikeSignOutByName || detailNow?.isSignOut == true
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                detailNow != null && typeAccent != null -> CxChip(
                    text = if (detailNow.ifPhoto == 1) "拍照签到" else SignColors.typeLabel(detailNow.otherId),
                    color = typeAccent
                )
                signedLog != null -> CxChip(
                    text = SignColors.typeLabel(signedLog.signType),
                    color = SignColors.typeColor(signedLog.signType)
                )
            }
            if (isSignOutActivity) {
                CxChip(
                    text = if (brief.isSignOut || detailNow?.isSignOut == true) "签退" else "疑似签退",
                    color = SignColors.Warning
                )
            }
            Text("活动 #${brief.id}", fontSize = 11.sp, color = CxColors.TextTertiary)
            if (detailNow?.ifopenAddress == 1) {
                CxChip(text = "指定地点", color = SignColors.Teal)
            }
        }

        Spacer(Modifier.height(10.dp))
        if (done) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (isSignOutActivity) "已签退" else "已签到",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SignColors.Success
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        signedLog?.let { "完成时间 ${timeFmt.format(Date(it.timestamp))}" }
                            ?: if (isSignOutActivity) "已完成签退" else "已完成签到",
                        fontSize = 11.sp,
                        color = CxColors.TextSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                SignedBadge()
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val statusColor = if (status.isBlank()) {
                    if (selectionMode) CxColors.TextSecondary else SignColors.Warning
                } else signStatusColor(status)
                if (status.isNotBlank()) {
                    CxStatusDot(statusColor, 7.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = status.ifBlank {
                        if (selectionMode) "未完成 · 点击卡片选择"
                        else if (isSignOutActivity) "未完成 · 点击右侧按钮开始签退"
                        else "未完成 · 点击右侧按钮开始签到"
                    },
                    fontSize = 12.sp,
                    color = statusColor,
                    modifier = Modifier.weight(1f)
                )
                if (!selectionMode) {
                    Spacer(Modifier.width(10.dp))
                    CxPrimaryButton(
                        text = when {
                            signing && isSignOutActivity -> "签退中"
                            signing -> "签到中"
                            isSignOutActivity -> "签退"
                            else -> "签到"
                        },
                        loading = signing,
                        enabled = !signing,
                        modifier = Modifier.widthIn(min = 88.dp),
                        minHeight = 40.dp,
                        onClick = signClick@{
                            if (done || signing) return@signClick
                            scope.launch {
                                if (detail == null) {
                                    try {
                                        detail = client.activityDetail(brief.id)
                                    } catch (e: Exception) {
                                        status = "获取详情失败: ${e.message}"; return@launch
                                    }
                                }
                                val cur = detail!!
                                when {
                                    cur.otherId == 4 || cur.photoRequiresLocation ->
                                        showLocConfig = true
                                    cur.ifPhoto == 1 -> launchPhotoSign()
                                    cur.otherId == 5 || cur.otherId == 3 || cur.otherId == 2 ->
                                        onRequestCredentialSign(cur)
                                    else -> {
                                        signing = true
                                        status = "普通路径签到中..."
                                        try {
                                            val res = doCourseSign(client, cur, settings, brief = brief)
                                            status = res.error?.takeIf { it.isNotBlank() }
                                                ?: "结果: ${res.result.displayFor(isSignOutActivity)}"
                                            onResult(res.result, cur.otherId)
                                        } catch (e: Exception) {
                                            status = "失败: ${e.javaClass.simpleName}: ${e.message}"
                                        } finally {
                                            signing = false
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }

        if (showLocConfig && !done && !selectionMode) {
            Column(Modifier.padding(top = 12.dp)) {
                CxHairline()
                Spacer(Modifier.height(12.dp))
                Text(
                    "位置签到参数",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextSecondary
                )
                Spacer(Modifier.height(8.dp))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (detailNow?.ifPhoto == 1) {
                        Text(
                            "该签到同时要求位置与拍照：请先确认签到地点，再选择一张签到照片提交。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = SignColors.Teal
                        )
                    }
                    if (detailNow?.openCheckFaceFlag == 1 || status.contains("人脸")) {
                        Text(
                            "该签到已开启人脸识别",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = SignColors.Rose
                        )
                        Text(
                            "已启用隐私优先模式：优先使用不含真实人脸的占位凭证完成校验，必要时自动走人脸失败确认流程，" +
                                "不会采集或上传人脸照片。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = CxColors.TextTertiary
                        )
                    }
                    LocationQuickActions(
                        savedCount = savedLocs.size,
                        onOpenMap = { openMapPicker(locLat, locLng) },
                        onOpenSaved = { pickerUi.showSavedSheet = true }
                    )
                    pickedPlace?.let { place ->
                        if (place.lat == locLat && place.lng == locLng && place.fullName == locText) {
                            LocationPickedSummary(
                                title = "已由百度地图填入全名与 6 位坐标",
                                fullName = place.fullName,
                                coordinateText = "${place.lat}, ${place.lng}",
                                sourceLabel = "百度地图",
                                onSave = { pickerUi.prepareSaveFromPlace(place) },
                                onClear = { pickedPlace = null }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CxTextField(
                            value = locLat,
                            onValueChange = { locLat = it; pickedPlace = null },
                            label = "纬度 (BD-09)",
                            modifier = Modifier.weight(1f)
                        )
                        CxTextField(
                            value = locLng,
                            onValueChange = { locLng = it; pickedPlace = null },
                            label = "经度 (BD-09)",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    CxTextField(
                        value = locText,
                        onValueChange = { locText = it; pickedPlace = null },
                        label = "地点名称（全名，上传用）",
                        placeholder = "可用上方百度地图选点自动生成全名",
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CxSecondaryButton(
                            text = "存为默认",
                            onClick = {
                                scope.launch { CxApp.instance.settings.updateLocation(locLat, locLng, locText) }
                            },
                            modifier = Modifier.weight(1f),
                            minHeight = 38.dp
                        )
                        CxSecondaryButton(
                            text = "保存当前地点",
                            onClick = {
                                if (!pickerUi.prepareSaveManual(locText, locLat, locLng)) {
                                    status = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                                }
                            },
                            modifier = Modifier.weight(1f),
                            minHeight = 38.dp
                        )
                    }
                    LocationInputHint()

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CxPrimaryButton(
                            text = if (detailNow?.ifPhoto == 1) "选择照片并签到" else "用此坐标签到",
                            onClick = {
                                // 手动输入的坐标先校验/规范化，非法时直接提示，不发请求
                                val norm = runCatching { SignLocation.fromInput(locLat, locLng, locText) }.getOrNull()
                                if (norm == null) {
                                    status = "经纬度格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
                                } else {
                                    showLocConfig = false
                                    locLat = norm.latitude; locLng = norm.longitude; locText = norm.text
                                    scope.launch { CxApp.instance.settings.updateLocation(norm.latitude, norm.longitude, norm.text) }
                                    if (detail!!.ifPhoto == 1) {
                                        launchPhotoSign(norm)
                                    } else {
                                        scope.launch {
                                            signing = true
                                            try {
                                                val res = doCourseSign(
                                                    client, detail!!, settings,
                                                    brief = brief, loc = norm
                                                )
                                                status = res.error?.takeIf { it.isNotBlank() }
                                                    ?: "结果: ${res.result.displayFor(isSignOutActivity)}"
                                                if (res.result == SignResult.NEED_FACE) showLocConfig = true
                                                onResult(res.result, detail!!.otherId)
                                            } catch (e: Exception) {
                                                status = "失败: ${e.message}"
                                            } finally {
                                                signing = false
                                            }
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            minHeight = 40.dp
                        )
                        CxSecondaryButton(
                            text = "取消",
                            onClick = { showLocConfig = false },
                            minHeight = 40.dp
                        )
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
                locLat = sign.latitude
                locLng = sign.longitude
                locText = sign.text
                pickedPlace = null
                status = "已回填全名与坐标：${sl.displayTitle}"
            } else {
                status = "该已保存地点坐标无效，请重新选择"
            }
        },
        onOpenMap = { openMapPicker(locLat, locLng) }
    )
}

private fun signStatusColor(status: String): Color = when {
    status.isBlank() -> CxColors.TextTertiary
    status.contains("失败") || status.contains("错误") || status.contains("不正确") ||
        status.contains("不可用") || status.contains("超时") || status.contains("异常") ||
        status.contains("无效") -> SignColors.Danger
    status.contains("成功") || status.contains("已签到") || status.contains("已签退") -> SignColors.Success
    status.contains("过期") || status.contains("结束") -> SignColors.Warning
    status.contains("位置签到") || status.contains("预检") -> SignColors.Teal
    else -> CxColors.TextSecondary
}

@Composable
private fun SignSelectIndicator(selected: Boolean) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (selected) SignColors.Accent else CxColors.SurfaceAlt)
            .border(
                1.dp,
                if (selected) SignColors.Accent else CxColors.BorderStrong,
                CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "已选中",
                tint = CxColors.OnAccent,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun SignedBadge() {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SignColors.Success.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, SignColors.Success.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = SignColors.Success,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text("已签到", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SignColors.Success)
        }
    }
}

@Composable
private fun HiddenUndoBar(count: Int, onUndo: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "已隐藏 $count 个签到，不再显示",
                fontSize = 12.sp,
                color = CxColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
            CxTextButton(text = "撤销", onClick = onUndo, color = SignColors.Accent)
        }
    }
}

@Composable
private fun SignSummaryChips(
    pendingCount: Int,
    doneCount: Int,
    hiddenCount: Int,
    onRestoreHidden: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CxChip(text = "未完成 $pendingCount", color = SignColors.Warning)
        CxChip(text = "已完成 $doneCount", color = SignColors.Success)
        Spacer(Modifier.weight(1f))
        if (hiddenCount > 0) {
            CxTextButton(
                text = "恢复隐藏 $hiddenCount",
                onClick = onRestoreHidden,
                color = SignColors.Accent
            )
        }
    }
}

@Composable
private fun SignSelectionBar(
    selectedCount: Int,
    pendingCount: Int,
    doneCount: Int,
    allSelected: Boolean,
    onSelectAll: () -> Unit,
    onSelectPending: () -> Unit,
    onSelectDone: () -> Unit,
    onHide: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        shape = RoundedCornerShape(18.dp),
        color = CxColors.Surface,
        border = BorderStroke(1.dp, CxColors.BorderStrong),
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "已选 $selectedCount 项",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                CxTextButton(
                    text = if (allSelected) "取消全选" else "全选",
                    onClick = onSelectAll,
                    enabled = pendingCount + doneCount > 0,
                    color = SignColors.Accent
                )
                CxTextButton(text = "退出管理", onClick = onCancel)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CxSecondaryButton(
                    text = "选中未完成 ($pendingCount)",
                    onClick = onSelectPending,
                    modifier = Modifier.weight(1f),
                    minHeight = 36.dp,
                    enabled = pendingCount > 0
                )
                CxSecondaryButton(
                    text = "选中已完成 ($doneCount)",
                    onClick = onSelectDone,
                    modifier = Modifier.weight(1f),
                    minHeight = 36.dp,
                    enabled = doneCount > 0
                )
            }
            CxPrimaryButton(
                text = "批量删除所选（$selectedCount）",
                onClick = onHide,
                enabled = selectedCount > 0,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 42.dp,
                icon = Icons.Filled.DeleteOutline,
                containerColor = SignColors.Danger,
                contentColor = CxColors.TextPrimary
            )
            Text(
                "删除仅从列表隐藏，不会影响学习通签到记录；可随时撤销或恢复显示",
                fontSize = 10.sp,
                lineHeight = 14.sp,
                color = CxColors.TextTertiary
            )
        }
    }
}

private fun contentUriToJpegFile(ctx: Context, uri: android.net.Uri): java.io.File {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use {
        android.graphics.BitmapFactory.decodeStream(it, null, bounds)
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw Exception("无法解析所选照片")
    var sample = 1
    val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
    while (maxSide / sample > 1600) sample *= 2
    val decodeOptions = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = ctx.contentResolver.openInputStream(uri)?.use {
        android.graphics.BitmapFactory.decodeStream(it, null, decodeOptions)
    } ?: throw Exception("无法读取所选照片")
    val out = java.io.File.createTempFile("cx_sign_", ".jpg", ctx.cacheDir)
    try {
        java.io.FileOutputStream(out).use { fos ->
            if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, fos)) {
                throw Exception("照片压缩失败")
            }
        }
    } finally {
        bitmap.recycle()
    }
    return out
}
