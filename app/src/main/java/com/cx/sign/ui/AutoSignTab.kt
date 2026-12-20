package com.cx.sign.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cx.sign.CxApp
import com.cx.sign.data.AccountState
import com.cx.sign.data.AutoSignConfig
import com.cx.sign.data.AutoSignSchedule
import com.cx.sign.data.AutoSignSlot
import com.cx.sign.data.SignOutSchedule
import com.cx.sign.data.validateAutoSignStart
import com.cx.sign.service.AutoSignRuntime
import com.cx.sign.service.RefreshService
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    val scope = rememberCoroutineScope()
    val config by settings.autoSignConfig.collectAsState(initial = AutoSignConfig())
    val runtime by AutoSignRuntime.status.collectAsState()
    val savedLocs by settings.savedLocations.collectAsState(initial = emptyList())

    val today = remember { LocalDate.now() }
    var selectedDay by rememberSaveable { mutableStateOf(today.dayOfWeek.value) }
    var showDefaults by remember { mutableStateOf(false) }
    var editorDay by remember { mutableStateOf<Int?>(null) }
    var editingSlot by remember { mutableStateOf<AutoSignSlot?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    var showRuntimeDetail by remember { mutableStateOf(false) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    fun persist(newConfig: AutoSignConfig) {
        scope.launch { settings.saveAutoSignConfig(newConfig) }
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
            // ---------- 标题 + 默认入口 ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "自动签到",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = CxColors.TextPrimary
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "每周计划为主体 · 课程与群聊各自独立计时",
                        fontSize = 12.sp,
                        color = CxColors.TextSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                CxSecondaryButton(
                    text = "默认设置",
                    onClick = { showDefaults = true },
                    icon = Icons.Filled.Tune,
                    minHeight = 38.dp,
                    borderColor = SignColors.Accent.copy(alpha = 0.45f),
                    contentColor = SignColors.Accent
                )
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
                    Text(
                        "${AutoSignSchedule.dayName(selectedDay)} · ${daySlots.size} 个时间段",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (daySlots.isEmpty()) "点击右侧按钮添加这一天的自动签到时间段"
                        else "点时间段卡片可设置课程/群聊、地点与照片",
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
                        faceObjectId = accountState.faceObjectId,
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
        RuntimeBar(
            runtime = runtime,
            nowMs = nowMs,
            enabledSlots = enabledSlots,
            starting = starting,
            onOpenDetail = { showRuntimeDetail = true },
            onStart = {
                if (starting) return@RuntimeBar
                val normalized = config.normalized()
                val check = validateAutoSignStart(normalized, accountState.faceObjectId)
                if (check.error != null) {
                    notice = check.error
                    config.slots.firstOrNull { it.courseActive || it.groupActive }?.let { selectedDay = it.day }
                } else {
                    starting = true
                    scope.launch {
                        try {
                            settings.saveAutoSignConfig(normalized)
                            RefreshService.startAuto(context)
                            notice = buildString {
                                append("自动签到已开启，按每周计划与设定间隔轮询（每次额外随机 1~15 秒）")
                                check.warning?.let { append("；").append(it) }
                            }
                        } catch (e: Exception) {
                            notice = "开启失败：${e.message ?: "未知错误"}"
                        } finally {
                            starting = false
                        }
                    }
                }
            },
            onStop = {
                RefreshService.stopAuto(context)
                notice = "自动签到已关闭"
            }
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

    // ---------- 运行详情弹窗（点击底部运行状态条打开） ----------
    if (showRuntimeDetail) {
        RuntimeDetailDialog(
            context = context,
            runtime = runtime,
            config = config,
            activeSlot = activeSlot,
            enabledSlots = enabledSlots,
            totalSlots = totalSlots,
            nowMs = nowMs,
            onDismiss = { showRuntimeDetail = false }
        )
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
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (on) color.copy(alpha = 0.12f) else CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, if (on) color.copy(alpha = 0.40f) else CxColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CxStatusDot(if (on) color else CxColors.TextTertiary, 6.dp)
            Spacer(Modifier.width(5.dp))
            Text(
                text = "$label · ${if (on) "开" else "关"}",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = fg,
                maxLines = 1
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
}

/** 计划卡片上的地点短文案：有地点说明时只显示说明（坐标在编辑弹窗中完整展示），没有说明时显示坐标。 */
private fun compactLocText(lat: String, lng: String, text: String): String {
    if (lat.isBlank() || lng.isBlank()) return "未设置"
    val t = text.trim()
    return if (t.isNotBlank()) t else "$lat, $lng"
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
        Text(
            text = text,
            fontSize = 12.sp,
            color = CxColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
    faceObjectId: String,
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

    val courseLoc = config.courseLocationFor(slot)
    val courseLocText = compactLocText(courseLoc.first, courseLoc.second, courseLoc.third)
    val courseLocSource = when {
        slot.courseActive && slot.courseSettings?.hasLocation == true -> "（本时段）"
        courseLocText != "未设置" -> "（默认）"
        else -> ""
    }
    val groupLoc = config.groupLocationFor(slot)
    val groupLocText = compactLocText(groupLoc.first, groupLoc.second, groupLoc.third)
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
        faceObjectId.isNotBlank() -> "已注册人脸照片"
        else -> "未选照片"
    }
    val groupPhotoId = config.groupPhotoFor(slot)
    val groupPhotoPath = config.groupPhotoPathFor(slot)
    val groupPhotoLabel = when {
        slot.groupSettings?.hasPhoto == true -> "本时段独立照片"
        groupPhotoId.isNotBlank() -> "默认照片"
        faceObjectId.isNotBlank() -> "已注册人脸照片"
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

            if (slot.courseActive) {
                SlotDetailLine(
                    icon = Icons.Filled.LocationOn,
                    text = "课程地点：$courseLocText$courseLocSource",
                    accent = SignColors.Accent
                )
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
            if (slot.groupActive) {
                SlotDetailLine(
                    icon = Icons.Filled.LocationOn,
                    text = "群聊地点：$groupLocText$groupLocSource",
                    accent = SignColors.Teal
                )
            }

            if (slot.courseActive || slot.groupActive) {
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
                            ready = coursePhotoId.isNotBlank() || faceObjectId.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (slot.groupActive) {
                        PhotoBadge(
                            label = "群聊照片",
                            photoPath = groupPhotoPath,
                            photoLabel = groupPhotoLabel,
                            ready = groupPhotoId.isNotBlank() || faceObjectId.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            when {
                slot.courseActive && slot.groupActive ->
                    Text(
                        "课程每 ${formatInterval(cs.intervalSec)} · 群聊每 ${formatInterval(gs.intervalSec)} 刷新（额外随机 1~15 秒）",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary
                    )
                slot.courseActive ->
                    Text(
                        "课程每 ${formatInterval(cs.intervalSec)} 刷新（额外随机 1~15 秒）",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary
                    )
                slot.groupActive -> {
                    val chatIds = config.groupChatIdsFor(slot)
                    Text(
                        "群聊每 ${formatInterval(gs.intervalSec)} 刷新（额外随机 1~15 秒） · " +
                            if (chatIds.isEmpty()) "未选择目标群聊" else "已选 ${chatIds.size} 个群",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary
                    )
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

/** 固定在底部的紧凑运行条：点击整条或“详情”可查看完整运行详情，同时保留开启/关闭快捷入口。 */
@Composable
private fun RuntimeBar(
    runtime: AutoSignRuntime.Status,
    nowMs: Long,
    enabledSlots: Int,
    starting: Boolean,
    onOpenDetail: () -> Unit,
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
                    Text(
                        text = if (running) "运行状态 · 运行中" else "运行状态 · 未开启",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (running) CxColors.TextPrimary else CxColors.TextSecondary
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = runtime.statusText.ifBlank { "开启后按每周计划自动运行" },
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = if (running) CxColors.TextSecondary else CxColors.TextTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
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
                val nextText = if (parts.isEmpty()) "等待下一次计划时间段" else parts.joinToString("  ·  ")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = CxColors.TextTertiary,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "下次刷新：$nextText",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
                            "将按每周计划运行 $enabledSlots 个时间段；按设定间隔轮询，每次额外随机 1~15 秒"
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
        Text(
            text = value,
            fontSize = 12.sp,
            color = valueColor,
            lineHeight = 17.sp,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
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
        Text(
            text = value,
            fontSize = 12.sp,
            color = CxColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
    activeSlot: AutoSignSlot?,
    enabledSlots: Int,
    totalSlots: Int,
    nowMs: Long,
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
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "自动签到运行详情",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Text(
                                text = "实时自动更新 · 向下滚动查看更多",
                                fontSize = 11.sp,
                                color = CxColors.TextTertiary
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "关闭",
                                tint = CxColors.TextSecondary
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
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
                                    Text(
                                        text = runtime.statusText.ifBlank { "开启后按每周计划自动运行" },
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = CxColors.TextSecondary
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
                                Text(
                                    text = nextTriggerHeadline,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CxColors.TextPrimary
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = nextTriggerSub,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = CxColors.TextSecondary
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
                                Text(
                                    text = signOutHeadline,
                                    fontSize = 21.sp,
                                    lineHeight = 26.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = signOutColor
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

                        // ---------- 5. 后台保活 ----------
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
                                Text(
                                    text = if (running) "前台服务 · 唤醒锁 · 自动恢复" else "未启用",
                                    fontSize = 10.sp,
                                    color = if (running) SignColors.Success else CxColors.TextTertiary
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

                        // ---------- 6. 底部小字说明指示 ----------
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