package com.cx.sign.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.cx.sign.CxApp
import com.cx.sign.MainActivity
import com.cx.sign.data.AccountManager
import com.cx.sign.data.AccountRoles
import com.cx.sign.data.AccountState
import com.cx.sign.data.AutoSignConfig
import com.cx.sign.data.BaiduMapSdk
import com.cx.sign.data.BaiduPlace
import com.cx.sign.data.GroupListOrder
import com.cx.sign.data.GroupListPrefs
import com.cx.sign.data.GroupRefreshSession
import com.cx.sign.data.ManualRefreshLimiter
import com.cx.sign.data.SavedAccount
import com.cx.sign.data.SavedLocation
import com.cx.sign.data.SharedRequestCache
import com.cx.sign.data.SignActivityKeys
import com.cx.sign.data.SignActivityState
import com.cx.sign.data.SignLog
import com.cx.sign.data.validateAutoSignStart
import com.cx.sign.network.ActivityBrief
import com.cx.sign.network.ActivityDetail
import com.cx.sign.network.Course
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.DeviceRiskGuard
import com.cx.sign.network.GroupActivityBrief
import com.cx.sign.network.GroupBrief
import com.cx.sign.network.NetworkMonitor
import com.cx.sign.network.QrCodePayload
import com.cx.sign.network.RequestPacer
import com.cx.sign.util.QrImageDecoder
import com.cx.sign.network.SignException
import com.cx.sign.network.SignLocation
import com.cx.sign.network.SignResult
import com.cx.sign.network.SIGN_TYPE_PHOTO
import com.cx.sign.network.signTypeCode
import com.cx.sign.service.RefreshService
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    onAddAccount: () -> Unit,
    openSettingsRequest: Boolean = false,
    onOpenSettingsHandled: () -> Unit = {}
) {
    val settings = accountState
    val logDao = CxApp.instance.db.signLogDao()
    val savedAccounts by CxApp.instance.settings.accounts.collectAsState(initial = emptyList())
    // 历史旧日志没有账号归属：只归属到主账号一次，不能随账号切换反复改绑到其它账号
    LaunchedEffect(settings.phone, savedAccounts) {
        val mainPhone = savedAccounts.firstOrNull { it.isMain }?.phone
            ?: savedAccounts.firstOrNull()?.phone
        if (!mainPhone.isNullOrBlank()) {
            runCatching { logDao.bindLegacyLogs(mainPhone) }
        }
    }
    val recentLogsFlow = remember(settings.phone) { logDao.recentLogs(settings.phone) }
    val recentLogs by recentLogsFlow.collectAsState(initial = emptyList())
    // 进入账号时顺带把该账号历史记录裁剪到最近 100 条
    LaunchedEffect(settings.phone) {
        runCatching { logDao.trimLogs(settings.phone, com.cx.sign.data.SignLogDao.MAX_LOGS_PER_ACCOUNT) }
    }
    val hiddenSignKeys by CxApp.instance.settings.hiddenSignKeys.collectAsState(initial = emptySet())
    val autoEnabledPhones by CxApp.instance.settings.autoEnabledPhones.collectAsState(initial = emptySet())
    val signedLogs = remember(recentLogs) { SignActivityState.latestSuccessLogs(recentLogs) }
    val networkOnline by NetworkMonitor.online.collectAsState()
    // 每个账号使用独立的 CookieStore/OkHttpClient，避免切换或删除账号时在途请求误用新账号登录态
    val client = remember(accountState.phone) {
        CxApp.instance.accountClient(accountState.phone, accountState.cookiesJson)
    }
    val scope = rememberCoroutineScope()
    // 会话内成功标记也按账号隔离，切换账号后不能沿用上一个账号的完成状态
    var sessionSignedIds by remember(settings.phone) { mutableStateOf(setOf<String>()) }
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
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showBaiduAkSheet by remember { mutableStateOf(false) }
    var baiduAkConfigured by remember { mutableStateOf(BaiduMapSdk.apiKey(context).isNotBlank()) }

    // 图库选图弹窗空状态里点击“去设置导入图片”后，直接跳到设置页
    LaunchedEffect(openSettingsRequest) {
        if (openSettingsRequest) {
            showSettings = true
            onOpenSettingsHandled()
        }
    }

    // ---- 手动刷新防连点（仅展示剩余时间，不展示策略细节） ----
    val initialManualRefreshLockUntil = remember(settings.phone) {
        ManualRefreshLimiter.lockUntilMs(settings.phone)
    }
    var manualRefreshLockUntil by remember(settings.phone) {
        mutableStateOf(initialManualRefreshLockUntil)
    }
    var manualRefreshLocked by remember(settings.phone) {
        mutableStateOf(initialManualRefreshLockUntil > System.currentTimeMillis())
    }
    var manualRefreshRemainingSec by remember(settings.phone) {
        mutableStateOf(
            ManualRefreshLimiter.remainingSeconds(initialManualRefreshLockUntil - System.currentTimeMillis())
        )
    }
    LaunchedEffect(settings.phone, manualRefreshLockUntil) {
        val until = manualRefreshLockUntil
        if (until <= System.currentTimeMillis()) {
            manualRefreshLocked = false
            manualRefreshRemainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val remain = until - System.currentTimeMillis()
            if (remain <= 0L) break
            manualRefreshLocked = true
            manualRefreshRemainingSec = ManualRefreshLimiter.remainingSeconds(remain)
            delay(minOf(remain, 250L))
        }
        manualRefreshLocked = false
        manualRefreshRemainingSec = 0
        if (manualRefreshLockUntil == until) manualRefreshLockUntil = 0L
    }
    fun beginManualRefresh(windowMs: Long = ManualRefreshLimiter.DEFAULT_WINDOW_MS): Boolean {
        val decision = ManualRefreshLimiter.attempt(
            settings.phone, settings.isSecondary, windowMs = windowMs
        )
        val remainingSec = ManualRefreshLimiter.remainingSeconds(decision.remainingMs)
        val toastText = if (remainingSec > 0) {
            "${ManualRefreshLimiter.LOCK_PROMPT}（剩余 $remainingSec 秒）"
        } else {
            ManualRefreshLimiter.LOCK_PROMPT
        }
        if (!decision.allowed) {
            manualRefreshLockUntil = decision.lockUntilMs
            manualRefreshLocked = true
            manualRefreshRemainingSec = remainingSec
            Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
            return false
        }
        if (decision.justLocked) {
            manualRefreshLockUntil = decision.lockUntilMs
            manualRefreshLocked = true
            manualRefreshRemainingSec = remainingSec
            Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
        }
        return true
    }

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
                val phone = settings.phone
                val cs = SharedRequestCache.loadCourseList(phone, force = !silent) { client.getCourseList() }
                courses = cs
                val fid = settings.schoolId.ifBlank { "0" }
                val previousByCourse = activeList.groupBy { it.courseId }
                val all = mutableListOf<ActivityBrief>()
                var anyFetched = false
                var limiting: SignException? = null
                var firstError: Throwable? = null
                for (c in cs) {
                    val attempt = runCatching {
                        SharedRequestCache.loadCourseActivities(phone, c.courseId, c.classId, force = !silent) {
                            client.activityList(fid, c.courseId, c.classId)
                        }
                    }
                    val err = attempt.exceptionOrNull()
                    if (err != null) {
                        if (firstError == null) firstError = err
                        (err as? SignException)?.takeIf {
                            com.cx.sign.network.RiskSignalClassifier.isGuardSignal(it.result)
                        }?.let { limiting = it }
                    }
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
                if (cs.isNotEmpty() && !anyFetched) {
                    // 所有课程都拉取失败时，把真实的失败原因（登录失效/风控/HTTP 异常等）透传给用户
                    val err = firstError
                    if (err is SignException) throw err
                    throw Exception("获取课程签到失败：${err?.message?.takeIf { it.isNotBlank() } ?: "请检查网络后重试"}")
                }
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
    // 同一 App 运行周期内切换回已刷新过的账号时直接展示缓存列表，不重复自动刷新
    var groups by remember {
        mutableStateOf(GroupRefreshSession.cachedGroups(settings.phone).orEmpty())
    }
    var groupPrefs by remember { mutableStateOf(GroupListPrefs()) }
    var groupPrefsReady by remember { mutableStateOf(false) }
    var selectedGroup by remember { mutableStateOf<GroupBrief?>(null) }
    var groupActivities by remember { mutableStateOf<List<GroupActivityBrief>>(emptyList()) }
    var groupLoading by remember { mutableStateOf(false) }
    var groupManualRefreshQueued by remember { mutableStateOf(false) }
    var groupError by remember { mutableStateOf<String?>(null) }
    var groupActivityLoading by remember { mutableStateOf(false) }

    LaunchedEffect(settings.phone) {
        if (!groupPrefsReady) {
            val loaded = CxApp.instance.settings.getGroupListPrefs(settings.phone)
            // 防止首次加载期间自动刷新已经写入了更新后的偏好
            if (!groupPrefsReady) {
                groupPrefs = loaded
                groupPrefsReady = true
            }
        }
    }

    val groupLayout = remember(groups, groupPrefs) {
        GroupListOrder.normalize(groups, groupPrefs)
    }

    fun saveGroupPrefs(newPrefs: GroupListPrefs) {
        groupPrefs = newPrefs
        groupPrefsReady = true
        val phone = settings.phone
        scope.launch { CxApp.instance.settings.saveGroupListPrefs(phone, newPrefs) }
    }

    fun loadGroupActivities(group: GroupBrief, silent: Boolean = false) {
        if (silent && groupActivityLoading) return
        scope.launch {
            if (!silent) {
                groupActivityLoading = true
                groupError = null
            }
            try {
                val phone = settings.phone
                val list = SharedRequestCache.loadGroupActivities(phone, group.chatId, force = !silent) {
                    client.listGroupActivities(group.chatId)
                }
                // 切换群聊后旧的加载结果不得写回当前群
                if (selectedGroup?.chatId == group.chatId) groupActivities = list
            } catch (e: Exception) {
                if (!silent) groupError = "拉取群内活动失败: ${CxHttpClient.describeError(e)}"
            } finally {
                if (!silent) groupActivityLoading = false
            }
        }
    }

    /**
     * 刷新群列表。
     * - auto=true（进入群聊页的首次自动刷新）：只请求群列表，不加载任何群内签到；
     * - auto=false（列表页手动刷新）：重新拉取群列表，成功后才清空群内签到缓存（之后进入群聊会重新加载最新签到）；
     *   群聊顺序与隐藏状态保持用户自定义结果，新发现的群聊排在自定义顺序最上方。
     */
    fun refreshGroups(auto: Boolean = false) {
        // 自动刷新进行中用户点了手动刷新：不静默丢弃，排队到当前请求结束后立刻再刷新一次
        if (groupLoading) {
            if (!auto) groupManualRefreshQueued = true
            return
        }
        val phone = settings.phone
        scope.launch {
            groupLoading = true
            groupError = null
            if (!CxHttpClient.isNetworkAvailable()) {
                groupError = "设备当前没有可用网络（Wi-Fi / 移动数据未连接），请连上网络后重试"
                // 自动刷新因断网未真正执行：撤销本次标记，联网后仍可补做首次自动刷新
                if (auto) GroupRefreshSession.unmarkAutoRefreshed(phone)
                groupLoading = false
                if (groupManualRefreshQueued) {
                    groupManualRefreshQueued = false
                    refreshGroups(auto = false)
                }
                return@launch
            }
            var completed = false
            try {
                // 与后台 Worker 共享缓存/合并并发请求；手动刷新强制绕过缓存
                val fetched = SharedRequestCache.loadGroups(phone, force = !auto) { client.listGroups(settings.uid) }
                val base = if (groupPrefsReady) groupPrefs
                else CxApp.instance.settings.getGroupListPrefs(phone)
                val merged = GroupListOrder.normalize(fetched, base).prefs
                // 合并结果落盘：新群聊位于最上方，已删除的群聊从顺序/隐藏记录中清理
                CxApp.instance.settings.saveGroupListPrefs(phone, merged)
                groupPrefs = merged
                groupPrefsReady = true
                groups = fetched
                GroupRefreshSession.cacheGroups(phone, fetched)
                completed = true
                if (fetched.isEmpty()) groupError = "没有拉到群列表（可能账号没加群或接口有变化）"
                if (!auto) {
                    // 手动刷新成功后再处理选中状态：失败时保留原来的群聊选中与签到列表
                    val kept = selectedGroup?.let { sel -> fetched.firstOrNull { it.chatId == sel.chatId } }
                    if (kept != null) {
                        selectedGroup = kept
                        groupActivities = emptyList()
                        loadGroupActivities(kept)
                    } else {
                        selectedGroup = null
                        groupActivities = emptyList()
                    }
                }
            } catch (e: Exception) {
                groupError = CxHttpClient.describeError(e)
                if (auto && !CxHttpClient.isNetworkAvailable()) {
                    GroupRefreshSession.unmarkAutoRefreshed(phone)
                }
            } finally {
                groupLoading = false
                if (!completed && auto && !CxHttpClient.isNetworkAvailable()) {
                    GroupRefreshSession.unmarkAutoRefreshed(phone)
                }
                if (groupManualRefreshQueued) {
                    groupManualRefreshQueued = false
                    refreshGroups(auto = false)
                }
            }
        }
    }

    // 本次 App 运行周期内，每个账号首次从导航栏切换到“群聊”时自动刷新一次群列表
    // （只加载群聊，不加载签到；切换账号后新账号首次进入也会自动刷新一次）。
    LaunchedEffect(tab, settings.phone, networkOnline) {
        if (tab == TAB_GROUP && settings.phone.isNotBlank() &&
            GroupRefreshSession.markAutoRefreshedOnce(settings.phone)
        ) {
            refreshGroups(auto = true)
        }
    }

    // 课程页与群聊列表页均不自动轮询；群聊详情首次进入自动加载一次当前群签到，之后只由底部按钮手动刷新。
    // 课程页/群聊列表页底部刷新按钮手动获取最新列表或课程签到。

    val navItems = remember {
        listOf(
            CxNavItem(label = "课程", icon = Icons.Filled.School),
            CxNavItem(label = "群聊", icon = Icons.Filled.Forum),
            CxNavItem(label = "记录", icon = Icons.Filled.History),
            CxNavItem(label = "自动", icon = Icons.Filled.Schedule)
        )
    }

    if (showSettings) {
        SettingsScreen(
            baiduAkConfigured = baiduAkConfigured,
            onBack = { showSettings = false },
            onOpenBaiduAk = {
                baiduAkConfigured = BaiduMapSdk.apiKey(context).isNotBlank()
                showBaiduAkSheet = true
            }
        )
    } else {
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
                        showAccountSheet = true
                    },
                    onSettingsClick = { showSettings = true }
                )
                // R3：全局风控状态条（暂停时显示剩余时间/原因，并允许用户确认后手动放行 30 秒）
                RiskGuardBanner(accountKey = settings.phone)
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when (tab) {
                        TAB_COURSE -> CourseTab(
                            activeList = activeList, loading = courseLoading, error = courseError,
                            refreshLocked = manualRefreshLocked,
                            refreshRemainingSec = manualRefreshRemainingSec,
                            onRefresh = {
                                if (beginManualRefresh(ManualRefreshLimiter.COURSE_WINDOW_MS)) refreshCourses()
                            },
                            signedIds = signedActivityIds, signedLogs = signedLogs,
                            hiddenKeys = hiddenSignKeys,
                            onMarkSigned = { id -> markSigned(id.toString()) },
                            onHideSigns = hideSigns, onUnhideSigns = unhideSigns,
                            client = client, settings = settings, scope = scope,
                            logDao = logDao, onPickPhoto = onPickPhoto, mainActivity = mainAct
                        )
                        TAB_GROUP -> GroupTab(
                            groups = groupLayout.visible,
                            hiddenGroups = groupLayout.hidden,
                            selectedGroup = selectedGroup,
                            groupActivities = groupActivities,
                            groupLoading = groupLoading, groupError = groupError,
                            groupActivityLoading = groupActivityLoading,
                            refreshLocked = manualRefreshLocked,
                            refreshRemainingSec = manualRefreshRemainingSec,
                            signedIds = signedActivityIds, signedLogs = signedLogs,
                            hiddenKeys = hiddenSignKeys,
                            onRefreshGroups = { if (beginManualRefresh()) refreshGroups(auto = false) },
                            onRefreshGroupActivities = {
                                if (beginManualRefresh()) selectedGroup?.let { loadGroupActivities(it) }
                            },
                            onReorderGroups = { orderedIds ->
                                saveGroupPrefs(GroupListOrder.reorderVisible(groups, groupPrefs, orderedIds))
                            },
                            onHideGroups = { ids ->
                                saveGroupPrefs(GroupListOrder.hide(groups, groupPrefs, ids))
                            },
                            onUnhideGroup = { id ->
                                saveGroupPrefs(GroupListOrder.unhide(groups, groupPrefs, id))
                            },
                            groupRemarks = groupLayout.prefs.remarks,
                            onSetGroupRemarks = { updates ->
                                val base = GroupListOrder.normalize(groups, groupPrefs).prefs
                                val nextRemarks = base.remarks.toMutableMap()
                                updates.forEach { (id, raw) ->
                                    val key = id.trim()
                                    val text = raw.trim().take(24)
                                    if (key.isNotEmpty()) {
                                        if (text.isEmpty()) nextRemarks.remove(key) else nextRemarks[key] = text
                                    }
                                }
                                saveGroupPrefs(base.copy(remarks = nextRemarks))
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
                autoEnabledPhones = autoEnabledPhones,
                onDismiss = { showAccountSheet = false },
                onSwitch = { phone ->
                    showAccountSheet = false
                    scope.launch { AccountManager.switchTo(phone) }
                },
                onToggleAuto = { account, enabled ->
                    if (account.isSecondary) {
                        Toast.makeText(context, "副账号不支持自动化，仅支持手动签到", Toast.LENGTH_SHORT).show()
                    } else scope.launch {
                        if (enabled) {
                            val cfg = CxApp.instance.settings.getAutoSignConfig(account.phone).normalized()
                            val check = validateAutoSignStart(cfg)
                            if (check.error != null) {
                                Toast.makeText(
                                    context,
                                    "${account.displayName}：${check.error}",
                                    Toast.LENGTH_LONG
                                ).show()
                            } else {
                                CxApp.instance.settings.setAutoSignEnabled(account.phone, true)
                                RefreshService.syncWithEnabled(context)
                                val warn = check.warning?.let { "；$it" } ?: ""
                                Toast.makeText(
                                    context,
                                    "已开启 ${account.displayName} 的自动签到$warn",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        } else {
                            CxApp.instance.settings.setAutoSignEnabled(account.phone, false)
                            RefreshService.syncWithEnabled(context)
                            Toast.makeText(context, "已关闭 ${account.displayName} 的自动签到", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onDelete = { account ->
                    scope.launch {
                        GroupRefreshSession.forget(account.phone)
                        SharedRequestCache.clearAccount(account.phone)
                        AccountManager.delete(account.phone)
                        RefreshService.syncWithEnabled(context)
                    }
                },
                onAddAccount = {
                    showAccountSheet = false
                    onAddAccount()
                },
                onLogout = {
                    showAccountSheet = false
                    showLogoutConfirm = true
                }
            )
        }

        if (showLogoutConfirm) {
            CxCompactDialog(
                title = "退出当前账号？",
                subtitle = "仅退出当前账号，保留其他账号",
                accent = SignColors.Danger,
                onDismiss = { showLogoutConfirm = false },
                footer = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CxSecondaryButton(
                            text = "取消",
                            onClick = { showLogoutConfirm = false },
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                        CxPrimaryButton(
                            text = "退出",
                            onClick = {
                                showLogoutConfirm = false
                                SharedRequestCache.clearAccount(settings.phone)
                                scope.launch { AccountManager.logoutCurrent() }
                            },
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp,
                            containerColor = SignColors.Danger,
                            contentColor = Color(0xFF240808)
                        )
                    }
                }
            ) {
                Text(
                    "将移除当前账号的登录状态与已保存的 Cookie，其他已保存账号不受影响。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = CxColors.TextSecondary
                )
            }
        }
    }

    if (showBaiduAkSheet) {
        BaiduAkSetupSheet(
            initialAk = BaiduMapSdk.apiKey(context),
            onDismiss = { showBaiduAkSheet = false },
            onAkSaved = { ak -> baiduAkConfigured = ak.isNotBlank() },
            onAkCleared = { baiduAkConfigured = false }
        )
    }
}

/** 顶部栏：左上角显示当前登录账号，右上角提供设置入口。 */
@Composable
private fun HomeHeader(
    account: AccountState,
    onAccountClick: () -> Unit,
    onSettingsClick: () -> Unit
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
                CxDotText(
                    text = maskPhone(account.phone).ifBlank { "点击管理账号" } +
                        (if (account.phone.isNotBlank()) " · ${AccountRoles.label(account.role)}" else ""),
                    fontSize = 11.sp,
                    color = CxColors.TextSecondary,
                    chipFontSize = 10.sp
                )
            }
        }
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(CxColors.SurfaceAlt)
                .border(1.dp, SignColors.Accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                .clickable(onClick = onSettingsClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = "设置",
                tint = SignColors.Accent,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** 账号切换底部弹层：已保存账号快速切换、添加账号、退出当前账号。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountSwitcherSheet(
    accounts: List<SavedAccount>,
    currentPhone: String,
    autoEnabledPhones: Set<String>,
    onDismiss: () -> Unit,
    onSwitch: (String) -> Unit,
    onToggleAuto: (SavedAccount, Boolean) -> Unit,
    onDelete: (SavedAccount) -> Unit,
    onAddAccount: () -> Unit,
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
                    val autoOn = acc.phone in autoEnabledPhones
                    CxCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { if (!isCurrent) onSwitch(acc.phone) },
                        padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        background = if (isCurrent) CxColors.SurfaceAlt else CxColors.Surface,
                        borderColor = if (isCurrent) SignColors.Accent.copy(alpha = 0.45f) else CxColors.Border
                    ) {
                        Column {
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
                                        Spacer(Modifier.width(6.dp))
                                        CxChip(
                                            text = acc.roleLabel,
                                            color = if (acc.isSecondary) CxColors.TextTertiary else SignColors.Success
                                        )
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
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (acc.isSecondary) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "副账号不支持自动化",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = CxColors.TextPrimary
                                        )
                                        Text(
                                            text = "仅支持手动签到；可在「自动」页查看并控制主账号的自动化",
                                            fontSize = 10.sp,
                                            color = CxColors.TextTertiary
                                        )
                                    }
                                } else {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "自动签到（主账号）",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = CxColors.TextPrimary
                                        )
                                        CxDotText(
                                            text = if (autoOn) "已开启 · 独立按该账号的计划运行" else "未开启",
                                            fontSize = 10.sp,
                                            color = if (autoOn) SignColors.Success else CxColors.TextTertiary,
                                            chipFontSize = 10.sp
                                        )
                                    }
                                    Switch(
                                        checked = autoOn,
                                        onCheckedChange = { checked -> onToggleAuto(acc, checked) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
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
        CxCompactDialog(
            title = "删除保存的账号？",
            subtitle = "仅移除本机保存的账号信息",
            accent = SignColors.Danger,
            onDismiss = { pendingDelete = null },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CxSecondaryButton(
                        text = "取消",
                        onClick = { pendingDelete = null },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                    CxPrimaryButton(
                        text = "删除",
                        onClick = {
                            pendingDelete = null
                            onDelete(target)
                        },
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
private fun CourseTab(
    activeList: List<ActivityBrief>, loading: Boolean, error: String?,
    refreshLocked: Boolean,
    refreshRemainingSec: Int,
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
    val listState = rememberLazyListState()
    // 签到码、手势、二维码共用凭证弹窗；二维码从剪贴板拿到有效内容时直接提交。
    val ctx = LocalContext.current
    var codeDialogBrief by remember { mutableStateOf<ActivityBrief?>(null) }
    var codeDialogDetail by remember { mutableStateOf<ActivityDetail?>(null) }
    var codeDialogInput by remember { mutableStateOf("") }
    var codeDialogError by remember { mutableStateOf<String?>(null) }
    var codeDialogSigning by remember { mutableStateOf(false) }
    var credentialSigning by remember(settings.phone) { mutableStateOf(false) }
    var signingKeys by remember(settings.phone) { mutableStateOf(setOf<Long>()) }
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

    fun openCredentialDialog(
        brief: ActivityBrief, detail: ActivityDetail,
        initialInput: String = "", location: SignLocation? = null
    ) {
        codeDialogBrief = brief
        codeDialogDetail = detail
        codeDialogInput = initialInput
        codeDialogError = null
        // 每次手动签到都是独立的新配置窗口：不自动沿用上次成功签到保存的地点，由用户本次选择/填写
        codeDialogLocLat = location?.latitude.orEmpty()
        codeDialogLocLng = location?.longitude.orEmpty()
        codeDialogLocText = location?.text.orEmpty()
        codeDialogPickedPlace = null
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
        logDao.insertAndTrim(
            SignLog(
                courseName = brief.course?.name ?: "",
                activityId = brief.id.toString(),
                activityName = activityName,
                signType = detail.signTypeCode,
                result = outcome.result.displayFor(isSignOut),
                phone = settings.phone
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
        if (detail.otherId == 5 || detail.otherId == 3) {
            // 签到码/手势：不使用上次成功签到保存的地点；若要求指定地点，必须打开新配置窗口由用户本次选择地点。
            val autoCode = detail.signCode.takeIf { it.isNotBlank() }
            if (autoCode != null) {
                if (needsLoc) {
                    openCredentialDialog(brief, detail, initialInput = autoCode)
                } else {
                    scope.launch {
                        credentialSigning = true
                        try { submitDirectCredential(brief, detail, autoCode, null) }
                        finally { credentialSigning = false }
                    }
                }
                return
            }
            val extracted = extractSignCodeFromText(readClipboardText(), detail.otherId, detail.numberCount)
            if (extracted != null) {
                val (code, strong) = extracted
                if (strong && !needsLoc) {
                    scope.launch {
                        credentialSigning = true
                        try { submitDirectCredential(brief, detail, code, null) }
                        finally { credentialSigning = false }
                    }
                } else {
                    openCredentialDialog(brief, detail, initialInput = code)
                }
                return
            }
            openCredentialDialog(brief, detail)
            return
        }
        if (detail.otherId != 2) {
            openCredentialDialog(brief, detail)
            return
        }
        // 二维码：每次都是独立的新配置窗口，输入框必须留空，不自动填入详情 enc 或剪贴板里上一次的二维码，
        // 由用户本次扫码 / 粘贴 / 选择二维码图片 / 手动读取剪贴板后自行提交。
        openCredentialDialog(brief, detail)
    }

    // 后置摄像头扫码返回：解析并自动提交二维码签到；失败时把错误回显在凭证弹窗内。
    val qrScanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val raw = result.data?.getStringExtra(QrScanActivity.EXTRA_QR_RESULT)
        if (result.resultCode == Activity.RESULT_OK && !raw.isNullOrBlank()) {
            val b = codeDialogBrief
            val d = codeDialogDetail
            if (b != null && d != null && !codeDialogSigning) {
                codeDialogInput = raw
                codeDialogError = null
                scope.launch {
                    codeDialogSigning = true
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
                        val res = executeCredential(b, d, raw, loc)
                        val ended = res.result == SignResult.EXPIRED || res.result == SignResult.NO_ENTRY
                        if (res.result == SignResult.SUCCESS || res.result == SignResult.ALREADY || ended) {
                            codeDialogBrief = null
                            codeDialogDetail = null
                        } else {
                            codeDialogError = res.error?.takeIf { it.isNotBlank() } ?: res.result.display
                        }
                    } catch (e: Exception) {
                        codeDialogError = "扫码签到失败: ${e.message}"
                    } finally {
                        codeDialogSigning = false
                    }
                }
            }
        }
    }

    val activeUndoKeys = lastHiddenKeys.filter { hiddenKeys.contains(it) && activeKeySet.contains(it) }
    val refreshHidden = rememberHideRefreshOnScroll(listState, visibleActivities.isNotEmpty())
    Box(Modifier.fillMaxSize().clipToBounds()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 6.dp,
                bottom = if (selectionMode) 250.dp else 84.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "hero") {
                Column {
                    Text("课程签到", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = CxColors.TextPrimary)
                    Spacer(Modifier.height(4.dp))
                    CxDotText(
                        text = "汇总并处理进行中的课程签到 · 手动刷新",
                        fontSize = 12.sp,
                        color = CxColors.TextSecondary,
                        chipFontSize = 10.sp
                    )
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
                            hint = "点击下方「刷新课程」按钮获取最新课程签到"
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
                        onSigningChange = { busy ->
                            signingKeys = if (busy) signingKeys + brief.id else signingKeys - brief.id
                        },
                        onResult = { result, signType ->
                            scope.launch {
                                logDao.insertAndTrim(
                                    SignLog(
                                        courseName = brief.course?.name ?: "",
                                        activityId = brief.id.toString(),
                                        activityName = brief.name?.takeIf { it.isNotBlank() }
                                            ?: brief.nameOne?.takeIf { it.isNotBlank() }
                                            ?: brief.id.toString(),
                                        signType = signType, result = result.displayFor(brief.isSignOut || brief.looksLikeSignOutByName),
                                        phone = settings.phone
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

        RefreshBarOverlay(
            visible = !refreshHidden && !selectionMode,
            text = "刷新课程",
            loading = loading,
            signingLoading = signingKeys.isNotEmpty() || credentialSigning || codeDialogSigning,
            loadingText = "加载签到中",
            locked = refreshLocked,
            remainingSec = refreshRemainingSec,
            onClick = onRefresh,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }

val dialogBrief = codeDialogBrief
    val dialogDetail = codeDialogDetail
    if (dialogBrief != null && dialogDetail != null) {
        val isGesture = dialogDetail.otherId == 3
        val isQr = dialogDetail.otherId == 2
        val dialogType = when {
            isQr -> 2
            isGesture -> 3
            else -> 5
        }
        val dialogAccent = SignColors.typeColor(dialogType)
        val dialogNeedsLocation = dialogDetail.ifopenAddress == 1
        val dialogLocValid = !dialogNeedsLocation || runCatching {
            SignLocation.fromInput(codeDialogLocLat, codeDialogLocLng, codeDialogLocText)
        }.isSuccess
        val activityName = dialogBrief.name?.takeIf { it.isNotBlank() }
            ?: dialogBrief.nameOne?.takeIf { it.isNotBlank() }
            ?: dialogBrief.id.toString()
        SignPopupDialog(
            title = when {
                isQr -> "二维码签到"
                isGesture -> "手势签到"
                else -> "签到码签到"
            },
            subtitle = "${dialogBrief.course?.name.orEmpty()} · $activityName",
            accent = dialogAccent,
            icon = if (isQr) Icons.Filled.QrCodeScanner else Icons.Filled.Edit,
            onDismiss = {
                if (!codeDialogSigning) {
                    codeDialogBrief = null
                    codeDialogDetail = null
                }
            },
            dismissEnabled = !codeDialogSigning,
            badge = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CxChip(text = SignColors.typeLabel(dialogType), color = dialogAccent)
                    if (dialogDetail.ifopenAddress == 1) {
                        CxChip(text = "指定地点", color = SignColors.Teal)
                    }
                }
            },
            statusBar = codeDialogError?.let { err ->
                { CxNotice(message = err, tone = SignColors.Danger) }
            },
            footer = {
                CxPrimaryButton(
                    text = if (codeDialogSigning) "签到中..." else "签到",
                    enabled = codeDialogInput.isNotBlank() && dialogLocValid && !codeDialogSigning,
                    loading = codeDialogSigning,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 48.dp,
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
                    }
                )
                Row(modifier = Modifier.fillMaxWidth()) {
                    CxSecondaryButton(
                        text = "取消",
                        enabled = !codeDialogSigning,
                        onClick = {
                            codeDialogBrief = null
                            codeDialogDetail = null
                        },
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp
                    )
                }
            }
        ) {
            SignDialogSection(
                title = when {
                    isQr -> "扫码签到"
                    isGesture -> "手势连线"
                    else -> "填写签到码"
                },
                accent = dialogAccent,
                icon = Icons.Filled.Info
            ) {
                Text(
                    when {
                        isQr && dialogDetail.ifRefreshEwm == 1 ->
                            "动态二维码会定时刷新，请扫描/粘贴/选择老师屏幕上最新的二维码或 enc 后点“签到”"
                        isQr -> "打开后置摄像头扫描二维码即可自动识别签到，也可粘贴二维码链接/内容或 enc 后点“签到”"
                        isGesture -> "按老师展示的形状在下方九宫格中连线（如 1→4→7→8），也可继续手动输入轨迹"
                        else -> "请输入老师提供的签到码后点“签到”；也可复制到剪贴板后点“读取剪贴板”"
                    },
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = CxColors.TextPrimary
                )
                if (isQr) {
                    CxPrimaryButton(
                        text = "打开后置摄像头扫码签到",
                        icon = Icons.Filled.QrCodeScanner,
                        enabled = !codeDialogSigning,
                        onClick = {
                            qrScanLauncher.launch(Intent(ctx, QrScanActivity::class.java))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp
                    )
                    Text(
                        "识别到二维码后会自动返回并提交；下方仍可手动输入、读取剪贴板或选择二维码图片",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = CxColors.TextTertiary
                    )
                }
                if (isGesture) {
                    GesturePatternPad(
                        value = codeDialogInput,
                        onValueChange = {
                            codeDialogInput = it
                            codeDialogError = null
                        },
                        enabled = !codeDialogSigning,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "也可在下方手动输入或从剪贴板读取手势轨迹",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary
                    )
                }
            }

            SignDialogSection(
                title = "凭证输入",
                accent = dialogAccent,
                icon = Icons.Filled.Edit
            ) {
                CxTextField(
                    value = codeDialogInput,
                    onValueChange = { codeDialogInput = it },
                    label = when {
                        isQr -> "二维码内容 / 链接 / enc"
                        isGesture -> "手势轨迹（可手动输入）"
                        else -> "签到码"
                    },
                    singleLine = true,
                    enabled = !codeDialogSigning,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isQr) KeyboardType.Text else KeyboardType.Number
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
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
            }

            if (dialogDetail.ifopenAddress == 1) {
                SignLocationSection(
                    lat = codeDialogLocLat,
                    lng = codeDialogLocLng,
                    address = codeDialogLocText,
                    pickedPlace = codeDialogPickedPlace,
                    savedCount = savedLocs.size,
                    onLatChange = {
                        codeDialogLocLat = it
                        codeDialogPickedPlace = null
                        codeDialogError = null
                    },
                    onLngChange = {
                        codeDialogLocLng = it
                        codeDialogPickedPlace = null
                        codeDialogError = null
                    },
                    onAddressChange = {
                        codeDialogLocText = it
                        codeDialogPickedPlace = null
                        codeDialogError = null
                    },
                    onOpenMap = { openCodeLocMapPicker(codeDialogLocLat, codeDialogLocLng) },
                    onOpenSaved = { pickerUi.showSavedSheet = true },
                    onClearPicked = { codeDialogPickedPlace = null },
                    onSavePicked = { codeDialogPickedPlace?.let { pickerUi.prepareSaveFromPlace(it) } },
                    onSaveCurrent = {
                        if (!pickerUi.prepareSaveManual(codeDialogLocText, codeDialogLocLat, codeDialogLocLng)) {
                            codeDialogError = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                        }
                    },
                    enabled = !codeDialogSigning,
                    detailText = "该签到设置了指定地点" +
                        (dialogDetail.locationText?.takeIf { it.isNotBlank() }?.let { "：$it" } ?: "") +
                        (dialogDetail.locationRange?.takeIf { it.isNotBlank() }?.let { "（范围 $it 米）" } ?: "")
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
    hiddenGroups: List<GroupBrief>,
    selectedGroup: GroupBrief?,
    groupActivities: List<GroupActivityBrief>,
    groupLoading: Boolean, groupError: String?, groupActivityLoading: Boolean,
    refreshLocked: Boolean,
    refreshRemainingSec: Int,
    signedIds: Set<String>, signedLogs: Map<String, SignLog>, hiddenKeys: Set<String>,
    onRefreshGroups: () -> Unit,
    onRefreshGroupActivities: () -> Unit,
    onReorderGroups: (List<String>) -> Unit,
    onHideGroups: (Set<String>) -> Unit,
    onUnhideGroup: (String) -> Unit,
    groupRemarks: Map<String, String>,
    onSetGroupRemarks: (Map<String, String>) -> Unit,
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
    var groupManageMode by remember { mutableStateOf(false) }
    var selectedGroupIds by remember { mutableStateOf(setOf<String>()) }
    var showGroupRemarkDialog by remember { mutableStateOf(false) }
    var groupSigningKeys by remember(selectedGroup?.chatId) { mutableStateOf(setOf<String>()) }
    var hiddenExpanded by remember { mutableStateOf(false) }
    var draggingGroupId by remember { mutableStateOf<String?>(null) }
    var dragOffsetPx by remember { mutableStateOf(0f) }
    var dragOrderIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragFirstVisibleIndex by remember { mutableStateOf(0) }
    var settlingGroupId by remember { mutableStateOf<String?>(null) }
    val dragSettleAnim = remember { Animatable(0f) }
    val latestGroupsState = rememberUpdatedState(groups)
    val latestOnReorderGroups = rememberUpdatedState(onReorderGroups)
    val groupById = remember(groups) { groups.associateBy { it.chatId } }
    val previewGroups = remember(groups, dragOrderIds) {
        if (dragOrderIds.isEmpty()) groups else dragOrderIds.mapNotNull { groupById[it] }
    }
    val groupListState = rememberLazyListState()
    val groupActivityListState = rememberLazyListState()

    LaunchedEffect(selectedGroup?.chatId) {
        selectionMode = false
        selectedKeys = emptySet()
        lastHiddenKeys = emptyList()
        groupManageMode = false
        selectedGroupIds = emptySet()
        showGroupRemarkDialog = false
        draggingGroupId = null
        dragOffsetPx = 0f
        dragOrderIds = emptyList()
        settlingGroupId = null
        if (selectedGroup != null) {
            hiddenExpanded = false
            groupActivityListState.scrollToItem(0)
        }
    }

    LaunchedEffect(hiddenGroups.isEmpty()) {
        if (hiddenGroups.isEmpty()) hiddenExpanded = false
    }

    LaunchedEffect(groups.map { it.chatId }) {
        val valid = groups.map { it.chatId }.toSet()
        selectedGroupIds = selectedGroupIds.intersect(valid)
        if (groups.isEmpty()) {
            groupManageMode = false
            selectedGroupIds = emptySet()
            showGroupRemarkDialog = false
            draggingGroupId = null
            dragOffsetPx = 0f
            dragOrderIds = emptyList()
            settlingGroupId = null
        }
    }

    fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
    }

    fun exitGroupManage() {
        groupManageMode = false
        selectedGroupIds = emptySet()
        showGroupRemarkDialog = false
        draggingGroupId = null
        dragOffsetPx = 0f
        dragOrderIds = emptyList()
        settlingGroupId = null
    }

    fun toggleGroupSelection(chatId: String) {
        selectedGroupIds = if (chatId in selectedGroupIds) selectedGroupIds - chatId else selectedGroupIds + chatId
    }

    fun toggleSelection(key: String) {
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }

    // 群聊详情页按系统返回键 / 左滑返回时回到群聊列表，而不是直接退出应用
    BackHandler(enabled = selectedGroup != null) {
        if (selectionMode) exitSelection() else onClearGroup()
    }
    BackHandler(enabled = selectedGroup == null && (selectionMode || groupManageMode)) {
        if (selectionMode) exitSelection() else exitGroupManage()
    }

    if (selectedGroup == null) {
        val groupListHidden = rememberHideRefreshOnScroll(groupListState, groups.isNotEmpty() || hiddenGroups.isNotEmpty())
        Box(Modifier.fillMaxSize().clipToBounds()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = groupListState,
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp, top = 6.dp,
                    bottom = if (groupManageMode) 248.dp else 84.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "hero") {
                    Column {
                        Text("群聊签到", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = CxColors.TextPrimary)
                        Spacer(Modifier.height(4.dp))
                        CxDotText(
                            text = "选择群聊查看并快速处理群内签到 · 手动刷新",
                            fontSize = 12.sp,
                            color = CxColors.TextSecondary,
                            chipFontSize = 10.sp
                        )
                    }
                }
                item(key = "actions") {
                    CxSecondaryButton(
                        text = "手动填写",
                        onClick = { showManualDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        icon = Icons.Filled.Edit,
                        minHeight = 42.dp,
                        borderColor = SignColors.Accent.copy(alpha = 0.45f),
                        contentColor = SignColors.Accent
                    )
                }
                groupError?.let { e ->
                    item(key = "error") { CxNotice(message = e, tone = SignColors.Danger) }
                }
                item(key = "header") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        CxSectionHeader(
                            title = "我的群聊",
                            count = groups.size,
                            trailing = {
                                if (groups.isNotEmpty()) {
                                    CxSecondaryButton(
                                        text = if (groupManageMode) "退出管理" else "批量管理",
                                        onClick = {
                                            if (groupManageMode) exitGroupManage() else {
                                                groupManageMode = true
                                                selectedGroupIds = emptySet()
                                                hiddenExpanded = false
                                            }
                                        },
                                        minHeight = 34.dp,
                                        borderColor = if (groupManageMode) SignColors.Accent.copy(alpha = 0.5f) else CxColors.BorderStrong,
                                        contentColor = if (groupManageMode) SignColors.Accent else CxColors.TextPrimary
                                    )
                                }
                            }
                        )
                        if (hiddenGroups.isNotEmpty()) {
                            Text(
                                "已隐藏 ${hiddenGroups.size} 个群聊，可在列表底部折叠菜单展开查看或恢复",
                                fontSize = 11.sp,
                                color = CxColors.TextTertiary
                            )
                        }
                    }
                }
                if (groups.isEmpty()) {
                    item(key = "empty") {
                        when {
                            groupLoading -> CxLoadingRow("正在加载群列表...")
                            hiddenGroups.isNotEmpty() -> CxEmptyState(
                                title = "显示的群聊已全部隐藏",
                                hint = "可在下方「已隐藏的群聊」折叠菜单中展开并恢复显示"
                            )
                            else -> CxEmptyState(title = "暂无群聊", hint = "点击下方「刷新群列表」，或使用手动填写提交群签到")
                        }
                    }
                } else {
                    items(previewGroups, key = { it.chatId }) { g ->
                        val isManaging = groupManageMode
                        val isSelected = g.chatId in selectedGroupIds
                        val isDragging = draggingGroupId == g.chatId
                        val isSettling = settlingGroupId == g.chatId
                        val remark = groupRemarks[g.chatId]?.trim().orEmpty()
                        // 被拖动的卡片由手指位置直接驱动；其余卡片在实时换位时用弹簧动画滑入空位
                        val itemPlacement = if (isDragging) Modifier else Modifier.animateItem(
                            fadeInSpec = null,
                            fadeOutSpec = null,
                            placementSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                                visibilityThreshold = IntOffset.VisibilityThreshold
                            )
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 2f else 0f)
                                .then(itemPlacement)
                                .graphicsLayer {
                                    translationY = when {
                                        draggingGroupId == g.chatId -> dragOffsetPx
                                        settlingGroupId == g.chatId -> dragSettleAnim.value
                                        else -> 0f
                                    }
                                    scaleX = if (draggingGroupId == g.chatId) 1.035f else 1f
                                    scaleY = if (draggingGroupId == g.chatId) 1.035f else 1f
                                    shadowElevation = when {
                                        draggingGroupId == g.chatId -> 16.dp.toPx()
                                        isSettling -> 6.dp.toPx()
                                        else -> 0f
                                    }
                                }
                        ) {
                            CxCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    if (isManaging) toggleGroupSelection(g.chatId) else onSelectGroup(g)
                                },
                                padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isManaging) {
                                        SignSelectIndicator(selected = isSelected)
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    CxAvatar(
                                        text = remark.ifBlank { g.name },
                                        size = 34.dp,
                                        color = SignColors.avatarColor(g.chatId)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = remark.ifBlank { g.name },
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = CxColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = if (remark.isNotBlank()) "群名：${g.name}" else "chatId ${g.chatId}",
                                            fontSize = 11.sp,
                                            color = CxColors.TextTertiary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (isManaging) {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(
                                                    if (isDragging) SignColors.Accent.copy(alpha = 0.16f)
                                                    else CxColors.SurfaceAlt
                                                )
                                                .pointerInput(g.chatId) {
                                                    detectDragGestures(
                                                        onDragStart = {
                                                            settlingGroupId = null
                                                            val startIds = latestGroupsState.value.map { it.chatId }
                                                            val startSet = startIds.toSet()
                                                            val topVisibleId = groupListState.layoutInfo.visibleItemsInfo
                                                                .filter { it.key is String && it.key in startSet }
                                                                .minByOrNull { it.offset }
                                                                ?.key as? String
                                                            dragFirstVisibleIndex = if (topVisibleId != null) {
                                                                startIds.indexOf(topVisibleId).coerceAtLeast(0)
                                                            } else 0
                                                            dragOrderIds = startIds
                                                            draggingGroupId = g.chatId
                                                            dragOffsetPx = 0f
                                                        },
                                                        onDrag = { change, dragAmount ->
                                                            change.consume()
                                                            if (draggingGroupId == g.chatId) {
                                                                val result = resolveDragCollision(
                                                                    layoutInfo = groupListState.layoutInfo,
                                                                    ids = dragOrderIds,
                                                                    draggedId = g.chatId,
                                                                    offsetPx = dragOffsetPx + dragAmount.y,
                                                                    firstVisibleIndex = dragFirstVisibleIndex
                                                                )
                                                                if (result.first != dragOrderIds) dragOrderIds = result.first
                                                                dragOffsetPx = result.second
                                                            }
                                                        },
                                                        onDragEnd = {
                                                            val finalIds = dragOrderIds
                                                            val currentOffset = dragOffsetPx
                                                            val parentIds = latestGroupsState.value.map { it.chatId }
                                                            draggingGroupId = null
                                                            dragOffsetPx = 0f
                                                            if (finalIds.isNotEmpty() && finalIds != parentIds) {
                                                                latestOnReorderGroups.value(finalIds)
                                                            }
                                                            if (finalIds.isNotEmpty() && kotlin.math.abs(currentOffset) > 1f) {
                                                                settlingGroupId = g.chatId
                                                                scope.launch {
                                                                    dragSettleAnim.snapTo(currentOffset)
                                                                    dragSettleAnim.animateTo(
                                                                        targetValue = 0f,
                                                                        animationSpec = spring(
                                                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                                                            stiffness = Spring.StiffnessMediumLow
                                                                        )
                                                                    )
                                                                    if (settlingGroupId == g.chatId) {
                                                                        settlingGroupId = null
                                                                        dragOrderIds = emptyList()
                                                                    }
                                                                }
                                                            } else {
                                                                dragOrderIds = emptyList()
                                                            }
                                                        },
                                                        onDragCancel = {
                                                            draggingGroupId = null
                                                            dragOffsetPx = 0f
                                                            dragOrderIds = emptyList()
                                                            settlingGroupId = null
                                                        }
                                                    )
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.DragHandle,
                                                contentDescription = "拖动排序",
                                                tint = if (isDragging) SignColors.Accent else CxColors.TextSecondary,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    } else {
                                        CxChip(text = "查看签到", color = SignColors.Accent)
                                    }
                                }
                            }
                        }
                    }
                }

                // ---------- 已隐藏的群聊：折叠菜单固定放在所有显示群聊的最下方 ----------
                if (hiddenGroups.isNotEmpty()) {
                    item(key = "hidden_fold_header") {
                        CxCard(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { hiddenExpanded = !hiddenExpanded },
                            padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(CxColors.SurfaceAlt),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.VisibilityOff,
                                        contentDescription = null,
                                        tint = CxColors.TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "已隐藏的群聊",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CxColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    CxDotText(
                                        text = "${hiddenGroups.size} 个群聊已隐藏 · 点击${if (hiddenExpanded) "收起" else "展开"}",
                                        fontSize = 11.sp,
                                        color = CxColors.TextTertiary,
                                        chipFontSize = 10.sp
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Filled.ExpandMore,
                                    contentDescription = if (hiddenExpanded) "收起已隐藏的群聊" else "展开已隐藏的群聊",
                                    tint = SignColors.Accent,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .graphicsLayer { rotationZ = if (hiddenExpanded) 180f else 0f }
                                )
                            }
                        }
                    }
                    if (hiddenExpanded) {
                        items(hiddenGroups, key = { "hidden_${it.chatId}" }) { g ->
                            CxCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onSelectGroup(g) },
                                padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    val hiddenRemark = groupRemarks[g.chatId]?.trim().orEmpty()
                                    CxAvatar(
                                        text = hiddenRemark.ifBlank { g.name },
                                        size = 34.dp,
                                        color = SignColors.avatarColor(g.chatId)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = hiddenRemark.ifBlank { g.name },
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = CxColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = if (hiddenRemark.isNotBlank()) "群名：${g.name}" else "chatId ${g.chatId}",
                                            fontSize = 11.sp,
                                            color = CxColors.TextTertiary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        CxChip(text = "已隐藏", color = SignColors.Warning)
                                        CxTextButton(
                                            text = "恢复显示",
                                            onClick = {
                                                onUnhideGroup(g.chatId)
                                                Toast.makeText(context, "已恢复显示「${g.name}」", Toast.LENGTH_SHORT).show()
                                            },
                                            color = SignColors.Accent
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (groupManageMode) {
                val allSelected = groups.isNotEmpty() && selectedGroupIds.size == groups.size
                GroupSelectionBar(
                    selectedCount = selectedGroupIds.size,
                    totalVisible = groups.size,
                    allSelected = allSelected,
                    onSelectAll = {
                        selectedGroupIds = if (allSelected) emptySet() else groups.map { it.chatId }.toSet()
                    },
                    onEditRemarks = {
                        if (selectedGroupIds.isNotEmpty()) showGroupRemarkDialog = true
                    },
                    onHide = {
                        val validIds = groups.map { it.chatId }.toSet()
                        val ids = selectedGroupIds.filter { it in validIds }.toSet()
                        if (ids.isNotEmpty()) {
                            onHideGroups(ids)
                            hiddenExpanded = false
                            Toast.makeText(
                                context,
                                "已隐藏 ${ids.size} 个群聊，可在列表底部「已隐藏的群聊」展开恢复",
                                Toast.LENGTH_SHORT
                            ).show()
                            exitGroupManage()
                        }
                    },
                    onCancel = { exitGroupManage() },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }

            RefreshBarOverlay(
                visible = !groupListHidden && !groupManageMode,
                text = "刷新群列表",
                loading = groupLoading,
                locked = refreshLocked,
                remainingSec = refreshRemainingSec,
                onClick = onRefreshGroups,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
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
        val detailRefreshHidden = rememberHideRefreshOnScroll(groupActivityListState, visibleActivities.isNotEmpty())

        LaunchedEffect(visibleKeySet) {
            selectedKeys = selectedKeys.intersect(visibleKeySet)
        }

        Box(Modifier.fillMaxSize().clipToBounds()) {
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
                        text = groupRemarks[cur.chatId]?.trim().orEmpty().ifBlank { cur.name },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = groupActivityListState,
                    contentPadding = PaddingValues(
                        start = 16.dp, end = 16.dp, top = 4.dp,
                        bottom = if (selectionMode) 250.dp else 84.dp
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
                                    hint = "点击下方「刷新群内签到」按钮获取最新群内签到"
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
                                onSigningChange = { busy ->
                                    groupSigningKeys = if (busy) groupSigningKeys + act.activeId else groupSigningKeys - act.activeId
                                },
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

            RefreshBarOverlay(
                visible = !detailRefreshHidden && !selectionMode,
                text = "刷新群内签到",
                loading = groupActivityLoading,
                signingLoading = groupSigningKeys.isNotEmpty(),
                loadingText = "加载签到中",
                locked = refreshLocked,
                remainingSec = refreshRemainingSec,
                onClick = onRefreshGroupActivities,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
        }
    }

    if (showGroupRemarkDialog) {
        val targetGroups = groups.filter { it.chatId in selectedGroupIds }
        if (targetGroups.isNotEmpty()) {
            GroupRemarkDialog(
                groups = targetGroups,
                initialRemarks = groupRemarks,
                onDismiss = { showGroupRemarkDialog = false },
                onSave = { updated ->
                    onSetGroupRemarks(updated)
                    showGroupRemarkDialog = false
                    Toast.makeText(
                        context,
                        "已保存 ${updated.size} 个群聊的备注",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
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

/** 拖动卡片与相邻卡片的重叠比例达到该阈值时，自动与相邻卡片实时换位（让被撞到的卡片滑入空位）。 */
private const val GROUP_DRAG_COLLISION_RATIO = 0.48f

/**
 * 实时拖动碰撞换位：
 * - 以拖动卡片当前视觉位置（布局槽位 + 手指拖动偏移）和相邻卡片的槽位计算重叠量；
 * - 重叠超过卡片高度的一定比例时，立即与相邻卡片交换顺序（支持一次拖动事件跨越多张卡片）；
 * - 交换后重新计算拖动偏移，抵消槽位跳变，让被拖卡片视觉上继续吸附在手指下方不抖动；
 * - 返回 (最新可见群聊顺序，更新后的拖动偏移)。
 */
private fun resolveDragCollision(
    layoutInfo: androidx.compose.foundation.lazy.LazyListLayoutInfo,
    ids: List<String>,
    draggedId: String,
    offsetPx: Float,
    firstVisibleIndex: Int
): Pair<List<String>, Float> {
    if (ids.isEmpty() || draggedId !in ids) return ids to offsetPx
    val idSet = ids.toSet()
    // 槽位几何只取可见群聊卡片按屏幕位置排序后的槽位，不依赖 key 与旧顺序的映射：
    // 这样即使上一帧刚刚实时换位、LazyColumn 布局尚未重新排列，也不会用错卡片坐标。
    val slots = layoutInfo.visibleItemsInfo
        .filter { it.key is String && it.key in idSet }
        .sortedBy { it.offset }
    if (slots.isEmpty()) return ids to offsetPx

    val mutableIds = ids.toMutableList()
    val draggedIndex = mutableIds.indexOf(draggedId)
    if (draggedIndex < 0) return ids to offsetPx
    val draggedSlotIndex = draggedIndex - firstVisibleIndex
    if (draggedSlotIndex !in slots.indices) return ids to offsetPx

    val draggedSlot = slots[draggedSlotIndex]
    val visualTop = draggedSlot.offset + offsetPx
    val draggedHeight = draggedSlot.size.toFloat()
    var currentSlotIndex = draggedSlotIndex
    var changed = false
    var guard = 0

    while (guard++ <= mutableIds.size) {
        val idx = mutableIds.indexOf(draggedId)
        if (idx < 0) break
        var swapped = false

        // 向下撞到下一张卡片
        val nextIdx = idx + 1
        val nextSlotIndex = nextIdx - firstVisibleIndex
        if (nextIdx <= mutableIds.lastIndex && nextSlotIndex in slots.indices) {
            val nextId = mutableIds[nextIdx]
            val nextSlot = slots[nextSlotIndex]
            val overlap = (visualTop + draggedHeight) - nextSlot.offset
            val threshold = minOf(draggedHeight, nextSlot.size.toFloat()) * GROUP_DRAG_COLLISION_RATIO
            if (nextId in idSet && overlap > threshold) {
                mutableIds[idx] = nextId
                mutableIds[nextIdx] = draggedId
                currentSlotIndex = nextSlotIndex
                changed = true
                swapped = true
            }
        }
        if (swapped) continue

        // 向上撞到上一张卡片
        val prevIdx = idx - 1
        val prevSlotIndex = prevIdx - firstVisibleIndex
        if (prevIdx >= 0 && prevSlotIndex in slots.indices) {
            val prevId = mutableIds[prevIdx]
            val prevSlot = slots[prevSlotIndex]
            val prevBottom = prevSlot.offset + prevSlot.size
            val overlap = prevBottom - visualTop
            val threshold = minOf(draggedHeight, prevSlot.size.toFloat()) * GROUP_DRAG_COLLISION_RATIO
            if (prevId in idSet && overlap > threshold) {
                mutableIds[idx] = prevId
                mutableIds[prevIdx] = draggedId
                currentSlotIndex = prevSlotIndex
                changed = true
                swapped = true
            }
        }
        if (!swapped) break
    }
    if (!changed) return ids to offsetPx
    return mutableIds.toList() to (visualTop - slots[currentSlotIndex].offset)
}

@Composable
private fun GroupSelectionBar(
    selectedCount: Int,
    totalVisible: Int,
    allSelected: Boolean,
    onSelectAll: () -> Unit,
    onEditRemarks: () -> Unit,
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
                CxDotText(
                    text = "批量管理 · 已选 $selectedCount / $totalVisible",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary,
                    chipFontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )
                CxTextButton(
                    text = if (allSelected) "取消全选" else "全选",
                    onClick = onSelectAll,
                    enabled = totalVisible > 0,
                    color = SignColors.Accent
                )
                CxTextButton(text = "退出管理", onClick = onCancel)
            }
            CxSecondaryButton(
                text = "设置群聊备注（$selectedCount）",
                onClick = onEditRemarks,
                enabled = selectedCount > 0,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 42.dp,
                icon = Icons.Filled.Edit,
                borderColor = SignColors.Accent.copy(alpha = 0.45f),
                contentColor = SignColors.Accent
            )
            CxPrimaryButton(
                text = "隐藏所选群聊（$selectedCount）",
                onClick = onHide,
                enabled = selectedCount > 0,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 42.dp,
                icon = Icons.Filled.VisibilityOff
            )
            Text(
                text = "备注仅保存在本机并显示在群聊列表与自动签到目标群聊中；隐藏仅收纳到底部折叠菜单，不影响学习通群聊与签到",
                fontSize = 10.sp,
                lineHeight = 14.sp,
                color = CxColors.TextTertiary
            )
        }
    }
}

/**
 * 群聊批量编辑 · 设置群聊备注弹窗。
 * 一次列出所有已勾选的群聊，可逐个填写或清空本地备注（最多 24 字），保存后仅保存在本机。
 */
@Composable
private fun GroupRemarkDialog(
    groups: List<GroupBrief>,
    initialRemarks: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (Map<String, String>) -> Unit
) {
    val drafts = remember(groups.map { it.chatId }, initialRemarks) {
        mutableStateMapOf<String, String>().apply {
            groups.forEach { g -> put(g.chatId, initialRemarks[g.chatId].orEmpty()) }
        }
    }
    CxCompactDialog(
        title = "设置群聊备注",
        subtitle = "仅保存在本机，最多 24 字",
        icon = Icons.Filled.Edit,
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
                    text = "保存备注",
                    onClick = { onSave(drafts.toMap()) },
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            groups.forEach { g ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = g.name,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = CxColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    CxTextField(
                        value = drafts[g.chatId].orEmpty(),
                        onValueChange = { value -> drafts[g.chatId] = value.take(24) },
                        label = "群聊备注（${g.name.take(12)}）",
                        placeholder = "例如：高数群 / 专业课群，留空清除",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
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
    onSigningChange: (Boolean) -> Unit,
    onResult: (SignResult) -> Unit,
    onEnded: () -> Unit
) {
    var status by remember { mutableStateOf("") }
    var signing by remember { mutableStateOf(false) }
    LaunchedEffect(signing) { onSigningChange(signing) }
    DisposableEffect(Unit) { onDispose { onSigningChange(false) } }
    var showLoc by remember { mutableStateOf(false) }
    // 群聊“拍照+位置”签到：在位置弹窗确认地点后，继续走选图上传并携带坐标提交
    var groupPhotoPendingLoc by remember { mutableStateOf(false) }
    var locError by remember { mutableStateOf<String?>(null) }
    // 每次手动签到独立配置：地点初始为空，不自动沿用上次成功签到保存的位置
    var locLat by remember { mutableStateOf("") }
    var locLng by remember { mutableStateOf("") }
    var locText by remember { mutableStateOf("") }
    val savedLocs by CxApp.instance.settings.savedLocations.collectAsState(initial = emptyList())
    val ctx = LocalContext.current
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    // 普通群聊的手势 / 签到码签到弹窗（服务端未下发签到码时由用户手绘或输入）
    var showGroupCode by remember { mutableStateOf(false) }
    var groupCodeKind by remember { mutableStateOf(3) }
    var groupCodeInput by remember { mutableStateOf("") }
    var groupCodeError by remember { mutableStateOf<String?>(null) }
    var groupCodeSubmitting by remember { mutableStateOf(false) }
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
     * 若云盘因账号未实名拒绝上传，则只读复用已保存的群聊照片凭证完成本次签到。
     * 群聊同时要求位置（拍照+位置）时，携带 [loc] 与 fid 一并提交。
     * 复用的缓存 objectId 若被服务端判为失效，会自动重传本地照片并重试提交一次。
     */
    suspend fun submitGroupPhoto(loc: SignLocation? = null) {
        status = "请从相册选择照片..."
        val savedPhoto = runCatching {
            CxApp.instance.settings.getAutoSignConfig(settings.phone).availableGroupPhotoCredential()
        }.getOrNull() ?: ("" to "")
        val outcome = pickAndUploadSignPhoto(
            client, settings.uid, "group_sign",
            accountKey = settings.phone,
            fallbackObjectId = savedPhoto.first,
            fallbackLocalPath = savedPhoto.second
        )
        val photo = when (outcome) {
            PhotoPickOutcome.Cancelled -> { status = "未选择照片"; return }
            is PhotoPickOutcome.Failure -> { status = "照片上传失败：${outcome.message}"; return }
            is PhotoPickOutcome.Success -> outcome.photo
        }
        var objectId = photo.objectId
        var type = photo.fileType
        status = when {
            photo.reusedSaved -> "云盘上传受限，已复用已保存的群聊签到照片，提交签到..."
            photo.reusedCache -> "已复用此前上传的照片凭证（未占用新云盘空间），提交签到..."
            else -> "照片上传成功，提交签到..."
        }
        fun buildPhotoResult(oid: String, t: String): String =
            """{"files":[{"name":"auto.$t","objectid":"$oid","type":"$t"}]}"""
        val fid = if (loc != null) settings.schoolId.ifBlank { "0" } else "0"
        var res = client.groupSubmit(
            act.activeId, group.chatId, settings.uid,
            realname = settings.realname,
            location = loc,
            objectId = objectId,
            photoResult = buildPhotoResult(objectId, type),
            fid = fid
        )
        // 缓存 objectId 失效（云盘文件被清理等）时，作废缓存并重传本地照片重试一次，与手动课程拍照保持一致
        if (photo.reusedCache && isPhotoCredentialInvalidResult(res)) {
            status = "缓存照片凭证已失效，重新上传照片..."
            runCatching {
                val fresh = reuploadStoredSignPhoto(
                    client = client,
                    uid = settings.uid,
                    cacheAccount = photo.cacheAccount.ifBlank { settings.phone },
                    sourceFile = java.io.File(photo.localPath),
                    oldObjectId = photo.objectId,
                    sourceHash = photo.sourceHash,
                    fallbackObjectId = savedPhoto.first,
                    fallbackLocalPath = savedPhoto.second
                )
                objectId = fresh.objectId
                type = fresh.fileType
                res = client.groupSubmit(
                    act.activeId, group.chatId, settings.uid,
                    realname = settings.realname,
                    location = loc,
                    objectId = objectId,
                    photoResult = buildPhotoResult(objectId, type),
                    fid = fid
                )
            }
        }
        status = "结果: ${res.display}"
        logDao.insertAndTrim(
            SignLog(
                courseName = group.name,
                activityId = act.activeId,
                activityName = act.name,
                signType = SIGN_TYPE_PHOTO,
                groupChatId = group.chatId,
                result = res.display,
                phone = settings.phone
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
                CxDotText(
                    text = (if (act.isSignOut) "课程签退" else if (act.isCourseSign) "课程签到" else "群聊签到") +
                        if (act.subTitle.isNotBlank()) " · ${act.subTitle}" else "",
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary,
                    lineHeight = 17.sp,
                    chipFontSize = 10.sp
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
                CxDotText(
                    text = status.ifBlank {
                        if (selectionMode) "未完成 · 点击卡片选择" else "未完成 · 点击右侧按钮开始签到"
                    },
                    fontSize = 12.sp,
                    color = statusColor,
                    chipFontSize = 10.sp,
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
                        signing = true; status = "预检中..."
                        RequestPacer.beginManualWindow(settings.phone)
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
                                    detail.otherId == 2 ->
                                        status = "课程二维码签到，请到「课程」页扫描或粘贴本活动最新二维码提交"
                                    detail.otherId == 4 || detail.ifopenAddress == 1 -> {
                                        locError = null
                                        locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                        showLoc = true
                                        status = "课程位置签到，请确认签到地点后提交"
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
                                            logDao.insertAndTrim(
                                                SignLog(
                                                    courseName = group.name,
                                                    activityId = act.activeId,
                                                    activityName = act.name,
                                                    signType = detail.signTypeCode,
                                                    result = res.result.display,
                                                    phone = settings.phone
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
                                        if (pre.isLocation) {
                                            // 群聊“拍照+位置”：先确认签到地点，再走选图上传并带坐标提交
                                            groupPhotoPendingLoc = true
                                            locError = null
                                            locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                            showLoc = true
                                            status = "群聊拍照签到同时要求位置，请确认签到地点后提交"
                                        } else {
                                            groupPhotoPendingLoc = false
                                            submitGroupPhoto()
                                        }
                                    }
                                    pre.isLocation -> {
                                        groupPhotoPendingLoc = false
                                        locError = null
                                        locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                        showLoc = true
                                        status = "位置签到，请确认签到地点后提交"
                                    }
                                    pre.type == 3 || pre.type == 5 -> {
                                        val serverCode = pre.signCode.trim()
                                        if (serverCode.isNotBlank()) {
                                            // 群签详情已下发签到码 / 手势轨迹：直接携带 signCode 提交
                                            val res = withContext(Dispatchers.IO) {
                                                client.groupSubmit(
                                                    act.activeId, group.chatId, settings.uid,
                                                    realname = settings.realname,
                                                    fid = settings.schoolId.ifBlank { "0" },
                                                    signCode = serverCode
                                                )
                                            }
                                            status = "结果: ${res.display}"
                                            logDao.insertAndTrim(
                                                SignLog(
                                                    courseName = group.name,
                                                    activityId = act.activeId,
                                                    activityName = act.name,
                                                    signType = pre.type, groupChatId = group.chatId,
                                                    result = res.display,
                                                    phone = settings.phone
                                                )
                                            )
                                            reportResult(res)
                                        } else {
                                            groupCodeKind = pre.type
                                            groupCodeInput = ""
                                            groupCodeError = null
                                            showGroupCode = true
                                            status = if (pre.type == 3) "手势签到：请绘制手势轨迹" else "签到码签到：请填写签到码"
                                        }
                                    }
                                    else -> {
                                        val res = withContext(Dispatchers.IO) {
                                            client.groupSubmit(
                                                act.activeId, group.chatId, settings.uid,
                                                realname = settings.realname
                                            )
                                        }
                                        status = "结果: ${res.display}"
                                        logDao.insertAndTrim(
                                            SignLog(
                                                courseName = group.name,
                                                activityId = act.activeId,
                                                activityName = act.name,
                                                signType = if (pre.isPhoto) SIGN_TYPE_PHOTO else pre.type,
                                                groupChatId = group.chatId,
                                                result = res.display,
                                                phone = settings.phone
                                            )
                                        )
                                        reportResult(res)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            status = "失败: ${e.message}"
                        } finally {
                            RequestPacer.endManualWindow(settings.phone)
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
            val locDialogTitle = when {
                act.isCourseSign -> "课程位置签到"
                act.isSignOut -> "位置签退"
                groupPhotoPendingLoc -> "群聊拍照+位置签到"
                else -> "群聊位置签到"
            }
            val locDialogDetail = when {
                act.isCourseSign ->
                    "该课程签到要求在指定范围内提交位置坐标，可使用百度地图选点、已保存地点或手动填写 BD-09 经纬度。"
                groupPhotoPendingLoc ->
                    "该群聊签到同时要求拍照与位置：请先确认签到地点，提交后将再从本地图库选择照片并携带坐标一起提交。"
                else ->
                    "该群聊签到为位置签到，请在下方确认签到地点后提交。"
            }
            SignLocationDialog(
                title = locDialogTitle,
                subtitle = "${group.name} · ${act.name}",
                accent = if (act.isCourseSign) SignColors.Teal else SignColors.Info,
                icon = Icons.Filled.LocationOn,
                detailText = locDialogDetail,
                notes = {
                    Text(
                        if (act.isCourseSign) {
                            "当前是群内课程签到，提交时将按课程签到流程校验二维码或签到参数，结果会记入签到记录。"
                        } else {
                            "当前是群内签到，提交时使用下方地点全名与 6 位 BD-09 坐标完成定位校验。"
                        },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = CxColors.TextSecondary
                    )
                },
                lat = locLat,
                lng = locLng,
                address = locText,
                pickedPlace = pickedPlace,
                savedCount = savedLocs.size,
                error = locError,
                submitting = signing,
                submitText = if (signing) "提交中..." else if (groupPhotoPendingLoc) "下一步：选择照片" else "用此位置签到",
                submitEnabled = !signing,
                onLatChange = { locLat = it; pickedPlace = null; locError = null },
                onLngChange = { locLng = it; pickedPlace = null; locError = null },
                onAddressChange = { locText = it; pickedPlace = null; locError = null },
                onOpenMap = { openMapPicker(locLat, locLng) },
                onOpenSaved = { pickerUi.showSavedSheet = true },
                onClearPicked = { pickedPlace = null },
                onSavePicked = { pickedPlace?.let { pickerUi.prepareSaveFromPlace(it) } },
                onSaveCurrent = {
                    if (!pickerUi.prepareSaveManual(locText, locLat, locLng)) {
                        val msg = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                        locError = msg
                        status = msg
                    }
                },
                onSubmit = {
                    val norm = runCatching { SignLocation.fromInput(locLat, locLng, locText) }.getOrNull()
                    if (norm == null) {
                        val msg = "经纬度格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
                        locError = msg
                        status = msg
                    } else {
                        locError = null
                        locLat = norm.latitude; locLng = norm.longitude; locText = norm.text
                        scope.launch {
                            signing = true
                            status = "提交中..."
                            RequestPacer.beginManualWindow(settings.phone)
                            try {
                                if (act.isCourseSign) {
                                    val aidLong = act.activeId.toLongOrNull()
                                        ?: throw IllegalStateException("活动 ID 异常")
                                    val detail = withContext(Dispatchers.IO) { client.activityDetail(aidLong) }
                                    val brief = ActivityBrief(
                                        id = aidLong, type = 2, status = 1,
                                        name = act.name, courseId = act.courseId, classId = act.classId
                                    )
                                    val outcome = if (detail.otherId == 2) {
                                        val msg = "课程二维码签到，请到「课程」页扫描或粘贴本活动最新二维码提交"
                                        status = msg
                                        locError = msg
                                        null
                                    } else withContext(Dispatchers.IO) {
                                        doCourseSign(client, detail, settings, brief = brief, loc = norm)
                                    }
                                    if (outcome != null) {
                                        status = "结果: ${outcome.result.display}" +
                                            (outcome.error?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: "")
                                        logDao.insertAndTrim(
                                            SignLog(
                                                courseName = group.name,
                                                activityId = act.activeId,
                                                activityName = act.name,
                                                signType = detail.signTypeCode,
                                                result = outcome.result.display,
                                                phone = settings.phone
                                            )
                                        )
                                        if (outcome.result == SignResult.SUCCESS || outcome.result == SignResult.ALREADY) {
                                            showLoc = false
                                            locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                            onResult(outcome.result)
                                        } else if (outcome.result == SignResult.EXPIRED || outcome.result == SignResult.NO_ENTRY) {
                                            showLoc = false
                                            locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                            onEnded()
                                        } else {
                                            locError = outcome.error?.takeIf { it.isNotBlank() }
                                                ?: outcome.result.display.takeIf { it.isNotBlank() }
                                        }
                                    }
                                } else {
                                    if (groupPhotoPendingLoc) {
                                        showLoc = false
                                        groupPhotoPendingLoc = false
                                        submitGroupPhoto(norm)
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
                                        logDao.insertAndTrim(
                                            SignLog(
                                                courseName = group.name,
                                                activityId = act.activeId,
                                                activityName = act.name,
                                                signType = 4,
                                                groupChatId = group.chatId,
                                                result = res.display,
                                                phone = settings.phone
                                            )
                                        )
                                        if (res == SignResult.SUCCESS || res == SignResult.ALREADY) {
                                            showLoc = false
                                            locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                            onResult(res)
                                        } else if (res == SignResult.EXPIRED || res == SignResult.NO_ENTRY) {
                                            showLoc = false
                                            locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                            onEnded()
                                        } else {
                                            locError = res.display.takeIf { it.isNotBlank() }
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                status = "失败: ${e.message}"
                                locError = status
                            } finally {
                                RequestPacer.endManualWindow(settings.phone)
                                signing = false
                            }
                        }
                    }
                },
                onDismiss = {
                    if (!signing) {
                        showLoc = false
                        groupPhotoPendingLoc = false
                        locError = null
                        // 关闭后清空本次配置，下一次手动签到重新选择/填写地点
                        locLat = ""; locLng = ""; locText = ""
                        pickedPlace = null
                    }
                }
            )
        }
    }

    if (showGroupCode && !done && !selectionMode) {
        GroupCredentialSignDialog(
            title = if (groupCodeKind == 3) "群聊手势签到" else "群聊签到码签到",
            subtitle = "${group.name} · ${act.name}",
            isGesture = groupCodeKind == 3,
            code = groupCodeInput,
            onCodeChange = { groupCodeInput = it; groupCodeError = null },
            error = groupCodeError,
            submitting = groupCodeSubmitting,
            submitText = when {
                groupCodeSubmitting -> "提交中..."
                groupCodeKind == 3 -> "用手势签到"
                else -> "提交签到码"
            },
            onSubmit = {
                val code = groupCodeInput.trim()
                if (code.isBlank()) {
                    groupCodeError = if (groupCodeKind == 3) "请先绘制手势轨迹" else "请先填写签到码"
                } else {
                    scope.launch {
                        groupCodeSubmitting = true
                        groupCodeError = null
                        status = "提交中..."
                        RequestPacer.beginManualWindow(settings.phone)
                        try {
                            val res = withContext(Dispatchers.IO) {
                                client.groupSubmit(
                                    act.activeId, group.chatId, settings.uid,
                                    realname = settings.realname,
                                    fid = settings.schoolId.ifBlank { "0" },
                                    signCode = code
                                )
                            }
                            status = "结果: ${res.display}"
                            logDao.insertAndTrim(
                                SignLog(
                                    courseName = group.name,
                                    activityId = act.activeId,
                                    activityName = act.name,
                                    signType = groupCodeKind, groupChatId = group.chatId,
                                    result = res.display,
                                    phone = settings.phone
                                )
                            )
                            when (res) {
                                SignResult.SUCCESS, SignResult.ALREADY,
                                SignResult.EXPIRED, SignResult.NO_ENTRY -> {
                                    showGroupCode = false
                                    reportResult(res)
                                }
                                else -> groupCodeError = res.display.takeIf { it.isNotBlank() }
                            }
                        } catch (e: Exception) {
                            groupCodeError = "提交失败: ${e.message}"
                        } finally {
                            RequestPacer.endManualWindow(settings.phone)
                            groupCodeSubmitting = false
                        }
                    }
                }
            },
            onDismiss = {
                if (!groupCodeSubmitting) {
                    showGroupCode = false
                    groupCodeError = null
                    groupCodeInput = ""
                }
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
                Text("最近 100 条签到记录", fontSize = 12.sp, color = CxColors.TextSecondary)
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
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.Top) {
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
            }
            Spacer(Modifier.height(8.dp))
            // 结果文案单独占满整行，避免较长提示在右侧窄列被截断
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(statusColor.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Top
            ) {
                CxStatusDot(statusColor, 7.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = log.result,
                    fontSize = 12.sp,
                    fontWeight = if (ok) FontWeight.Medium else FontWeight.Normal,
                    color = statusColor,
                    lineHeight = 17.sp,
                    modifier = Modifier.weight(1f)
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
    6 -> "拍照"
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
        courseId = brief?.courseId.orEmpty(), classId = brief?.classId.orEmpty(),
        manual = true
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
    onSigningChange: (Boolean) -> Unit,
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
    var locError by remember { mutableStateOf<String?>(null) }
    // 每次手动签到独立配置：地点初始为空，不自动沿用上次成功签到保存的位置
    var locLat by remember { mutableStateOf("") }
    var locLng by remember { mutableStateOf("") }
    var locText by remember { mutableStateOf("") }
    val savedLocs by CxApp.instance.settings.savedLocations.collectAsState(initial = emptyList())
    val pickerUi = rememberLocationPickerUiState()
    var pickedPlace by remember { mutableStateOf<BaiduPlace?>(null) }

    // 把卡片内的签到加载状态上报给页面底部刷新按钮（变灰并显示“加载签到中”）
    LaunchedEffect(signing) { onSigningChange(signing) }
    DisposableEffect(Unit) { onDispose { onSigningChange(false) } }
    val openMapPicker = rememberBaiduMapPicker { place ->
        locLat = place.lat
        locLng = place.lng
        locText = place.fullName
        pickedPlace = place
        status = "已填入百度地图地点：${place.fullName}"
    }

    // 拍照签到一条龙：点签到 → 开相册 → 统一选图/复用映射/上传云盘 → 提交（可携带位置签到坐标）
    // 与设置页/群签共用 pickAndUploadSignPhoto + reuploadStoredSignPhoto，避免复制第二套缓存/压缩逻辑。
    fun launchPhotoSign(loc: SignLocation? = null): Boolean {
        mainAct ?: run {
            status = "MainActivity 不可用"; return false
        }
        signing = true
        scope.launch {
            RequestPacer.beginManualWindow(settings.phone)
            try {
                if (!CxHttpClient.isNetworkAvailable()) {
                    status = "设备当前没有可用网络（Wi-Fi / 移动数据未连接），无法上传照片，请连上网络后重试"
                    return@launch
                }
                status = "请从本地图库选择照片..."
                val settingsStore = CxApp.instance.settings
                val savedCredential = runCatching {
                    settingsStore.getAutoSignConfig(settings.phone).availableCoursePhotoCredential()
                }.getOrNull()
                val savedPhotoId = savedCredential?.first.orEmpty()
                val savedPhotoPath = savedCredential?.second.orEmpty()
                val pickedOutcome = pickAndUploadSignPhoto(
                    client = client,
                    uid = settings.uid,
                    prefix = "course",
                    accountKey = settings.phone,
                    fallbackObjectId = savedPhotoId,
                    fallbackLocalPath = savedPhotoPath
                )
                val photo = when (pickedOutcome) {
                    is PhotoPickOutcome.Cancelled -> {
                        status = "未选择照片"
                        return@launch
                    }
                    is PhotoPickOutcome.Failure -> {
                        status = pickedOutcome.message
                        return@launch
                    }
                    is PhotoPickOutcome.Success -> pickedOutcome.photo
                }
                status = when {
                    photo.reusedSaved -> "云盘上传受限，已复用已保存的签到照片凭证，签到中..."
                    photo.reusedCache -> "已复用此前上传的照片凭证（未占用新云盘空间），签到中..."
                    else -> "上传成功，签到中..."
                }
                val curDetail = detail ?: run { status = "详情丢失，请刷新列表"; return@launch }
                var activePhoto = photo
                var res = doCourseSign(client, curDetail, settings, brief = brief, objectId = activePhoto.objectId, loc = loc)
                // 复用的缓存 objectId 若已失效（云盘文件被清理等），自动作废并上传一次本次所选照片重试，保证功能不回归
                if (activePhoto.reusedCache && res.result != SignResult.SUCCESS && res.result != SignResult.ALREADY) {
                    val errText = res.error.orEmpty()
                    if (isPhotoCredentialInvalidMessage(errText)) {
                        val sourceFile = activePhoto.galleryImage?.let { CxApp.instance.gallery.fileOf(it) }
                            ?.takeIf { it.exists() }
                            ?: java.io.File(activePhoto.localPath)
                        status = "缓存照片凭证已失效，重新上传照片..."
                        try {
                            val fresh = reuploadStoredSignPhoto(
                                client = client,
                                uid = settings.uid,
                                cacheAccount = activePhoto.cacheAccount.ifBlank { settings.phone },
                                sourceFile = sourceFile,
                                oldObjectId = activePhoto.objectId,
                                sourceHash = activePhoto.sourceHash,
                                fallbackObjectId = savedPhotoId,
                                fallbackLocalPath = savedPhotoPath
                            )
                            activePhoto = fresh
                            res = doCourseSign(client, curDetail, settings, brief = brief, objectId = fresh.objectId, loc = loc)
                        } catch (_: Exception) {
                            // 重新上传失败时保留原始结果，下面照常展示错误
                        }
                    }
                }
                status = res.error?.takeIf { it.isNotBlank() } ?: "结果: ${res.result.display}"
                onResult(res.result, curDetail.signTypeCode)
            } catch (e: Exception) {
                status = "照片上传失败：${CxHttpClient.describeError(e)}"
            } finally {
                RequestPacer.endManualWindow(settings.phone)
                signing = false
            }
        }
        return true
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
                CxDotText(
                    text = status.ifBlank {
                        if (selectionMode) "未完成 · 点击卡片选择"
                        else if (isSignOutActivity) "未完成 · 点击右侧按钮开始签退"
                        else "未完成 · 点击右侧按钮开始签到"
                    },
                    fontSize = 12.sp,
                    color = statusColor,
                    chipFontSize = 10.sp,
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
                                signing = true
                                var asyncHandled = false
                                RequestPacer.beginManualWindow(settings.phone)
                                try {
                                    if (detail == null) {
                                        status = "正在获取签到详情..."
                                        try {
                                            detail = client.activityDetail(brief.id)
                                        } catch (e: Exception) {
                                            status = "获取详情失败: ${CxHttpClient.describeError(e)}"; return@launch
                                        }
                                    }
                                    val cur = detail!!
                                    when {
                                        cur.otherId == 4 || cur.photoRequiresLocation -> {
                                            locError = null
                                            locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                                            showLocConfig = true
                                        }
                                        cur.ifPhoto == 1 -> asyncHandled = launchPhotoSign()
                                        cur.otherId == 5 || cur.otherId == 3 || cur.otherId == 2 ->
                                            onRequestCredentialSign(cur)
                                        else -> {
                                            status = "普通路径签到中..."
                                            try {
                                                val res = doCourseSign(client, cur, settings, brief = brief)
                                                status = res.error?.takeIf { it.isNotBlank() }
                                                    ?: "结果: ${res.result.displayFor(isSignOutActivity)}"
                                                onResult(res.result, cur.signTypeCode)
                                            } catch (e: Exception) {
                                                status = "失败: ${CxHttpClient.describeError(e)}"
                                            }
                                        }
                                    }
                                } finally {
                                    RequestPacer.endManualWindow(settings.phone)
                                    if (!asyncHandled) signing = false
                                }
                            }
                        }
                    )
                }
            }
        }

if (showLocConfig && !done && !selectionMode) {
            val dialogTitle = when {
                detailNow?.ifPhoto == 1 -> "位置 + 拍照签到"
                isSignOutActivity -> "位置签退"
                else -> "位置签到"
            }
            val dialogSubtitle = "${brief.course?.name.orEmpty().ifBlank { "未知课程" }} · ${
                brief.name?.takeIf { it.isNotBlank() }
                    ?: brief.nameOne?.takeIf { it.isNotBlank() }
                    ?: "#${brief.id}"
            }"
            SignLocationDialog(
                title = dialogTitle,
                subtitle = dialogSubtitle,
                accent = SignColors.Teal,
                icon = Icons.Filled.LocationOn,
                detailText = "该签到要求提交指定范围内的位置坐标，可使用百度地图选点、已保存地点或手动填写 BD-09 经纬度。",
                notes = {
                    if (detailNow?.ifPhoto == 1) {
                        Text(
                            "该签到同时要求位置与拍照：请先确认签到地点，再选择一张签到照片提交。",
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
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
                            "人脸校验使用账号已采集的档案照在内存中压缩为 ≤40KB 的校验小图并上传云盘完成 1:1 比对，" +
                                "不会调用摄像头采集；每次校验需新的云盘凭证，已通过强压缩尽量降低云盘占用。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = CxColors.TextTertiary
                        )
                    }
                    if (detailNow?.ifPhoto != 1 && detailNow?.openCheckFaceFlag != 1 && !status.contains("人脸")) {
                        Text(
                            "确认地点后点击下方按钮提交，提交时将使用地点全名与 6 位 BD-09 坐标完成定位校验。",
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = CxColors.TextSecondary
                        )
                    }
                },
                lat = locLat,
                lng = locLng,
                address = locText,
                pickedPlace = pickedPlace,
                savedCount = savedLocs.size,
                error = locError,
                submitting = signing,
                submitText = if (detailNow?.ifPhoto == 1) "选择照片并签到" else "用此坐标签到",
                submitEnabled = !signing,
                onLatChange = { locLat = it; pickedPlace = null; locError = null },
                onLngChange = { locLng = it; pickedPlace = null; locError = null },
                onAddressChange = { locText = it; pickedPlace = null; locError = null },
                onOpenMap = { openMapPicker(locLat, locLng) },
                onOpenSaved = { pickerUi.showSavedSheet = true },
                onClearPicked = { pickedPlace = null },
                onSavePicked = { pickedPlace?.let { pickerUi.prepareSaveFromPlace(it) } },
                onSaveCurrent = {
                    if (!pickerUi.prepareSaveManual(locText, locLat, locLng)) {
                        val msg = "无法保存：请先填写有效的经纬度（纬度 -90~90，经度 -180~180）"
                        locError = msg
                        status = msg
                    }
                },
                onSaveAsDefault = {
                    scope.launch { CxApp.instance.settings.updateLocation(locLat, locLng, locText) }
                },
                onSubmit = {
                    // 手动输入的坐标先校验/规范化，非法时直接提示，不发请求
                    val norm = runCatching { SignLocation.fromInput(locLat, locLng, locText) }.getOrNull()
                    if (norm == null) {
                        val msg = "经纬度格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
                        locError = msg
                        status = msg
                    } else {
                        locError = null
                        showLocConfig = false
                        locLat = norm.latitude; locLng = norm.longitude; locText = norm.text
                        val curDetail = detail
                        if (curDetail == null) {
                            status = "详情丢失，请刷新列表"
                        } else if (curDetail.ifPhoto == 1) {
                            launchPhotoSign(norm)
                        } else {
                            scope.launch {
                                signing = true
                                try {
                                    val res = doCourseSign(
                                        client, curDetail, settings,
                                        brief = brief, loc = norm
                                    )
                                    status = res.error?.takeIf { it.isNotBlank() }
                                        ?: "结果: ${res.result.displayFor(isSignOutActivity)}"
                                    if (res.result == SignResult.NEED_FACE) {
                                        locError = res.error?.takeIf { it.isNotBlank() }
                                        showLocConfig = true
                                    }
                                    onResult(res.result, curDetail.signTypeCode)
                                } catch (e: Exception) {
                                    status = "失败: ${e.message}"
                                    locError = status
                                } finally {
                                    signing = false
                                }
                            }
                        }
                    }
                },
                onDismiss = {
                    if (!signing) {
                        showLocConfig = false
                        locError = null
                        locLat = ""; locLng = ""; locText = ""; pickedPlace = null
                    }
                }
            )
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


/** 列表向下滚动（内容上划）时隐藏底部刷新按钮，向上滑回或回到顶部时重新显示。 */
@Composable
private fun rememberHideRefreshOnScroll(listState: LazyListState, hasContent: Boolean): Boolean {
    var hidden by remember(listState) { mutableStateOf(false) }
    LaunchedEffect(listState, hasContent) {
        if (!hasContent) {
            hidden = false
            return@LaunchedEffect
        }
        var prevPos = listState.firstVisibleItemIndex * 100_000L + listState.firstVisibleItemScrollOffset
        snapshotFlow { listState.firstVisibleItemIndex * 100_000L + listState.firstVisibleItemScrollOffset }
            .collect { pos ->
                val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 24
                val delta = pos - prevPos
                if (atTop) {
                    hidden = false
                } else if (delta > 2) {
                    hidden = true
                } else if (delta < -2) {
                    hidden = false
                }
                prevPos = pos
            }
    }
    return hasContent && hidden
}

/** 底部导航栏上方的长方形圆角刷新按钮：蓝色主色，刷新中/签到加载中/封锁时置灰。 */
@Composable
private fun RefreshBarOverlay(
    visible: Boolean,
    text: String,
    loading: Boolean,
    signingLoading: Boolean = false,
    loadingText: String = "刷新中...",
    locked: Boolean = false,
    remainingSec: Int = 0,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val busy = loading || signingLoading
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(animationSpec = tween(220)) { fullHeight -> fullHeight } +
            fadeIn(animationSpec = tween(180)),
        exit = slideOutVertically(animationSpec = tween(220)) { fullHeight -> fullHeight } +
            fadeOut(animationSpec = tween(140)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (locked && !signingLoading) {
                val hint = if (remainingSec > 0) {
                    "${ManualRefreshLimiter.LOCK_PROMPT}（剩余 $remainingSec 秒）"
                } else {
                    ManualRefreshLimiter.LOCK_PROMPT
                }
                Text(
                    text = hint,
                    color = SignColors.Warning,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            Button(
                onClick = onClick,
                enabled = !busy && !locked,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CxColors.Accent,
                    contentColor = CxColors.OnAccent,
                    disabledContainerColor = CxColors.DisabledSurface,
                    disabledContentColor = CxColors.DisabledContent
                )
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(17.dp),
                        color = CxColors.DisabledContent,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (signingLoading) "加载签到中" else loadingText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
