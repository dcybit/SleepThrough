package com.cx.sign.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.CxApp
import com.cx.sign.data.AccountRoles
import com.cx.sign.data.AutoSignConfig
import com.cx.sign.data.RiskEvent
import com.cx.sign.data.SavedAccount
import com.cx.sign.network.DeviceRiskGuard
import com.cx.sign.network.RiskGuardPausedException
import com.cx.sign.network.SignResult
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * R3：账号级风控状态条。仅当当前账号处于风控保护期时显示剩余时间、原因与操作入口：
 * - 版本门 / 签到环境异常 / 账号被限制：支持用户手动取消封锁；
 * - 操作频繁：不可手动取消，支持用户确认后至多 3 次「30 秒 / 40 请求」手动放行，并显示当前放行状态。
 * 其他账号触发风控不会影响当前账号，也不会在这里显示。
 */
@Composable
fun RiskGuardBanner(accountKey: String, modifier: Modifier = Modifier) {
    val states by DeviceRiskGuard.uiStates.collectAsState()
    val context = LocalContext.current
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var showBypassConfirm by remember { mutableStateOf(false) }
    var showCancelConfirm by remember { mutableStateOf(false) }
    val ui = states[accountKey.trim()]
    val untilMs = ui?.untilMs ?: 0L
    val bypassUntilMs = ui?.bypassUntilMs ?: 0L
    val remaining = untilMs - nowMs
    LaunchedEffect(untilMs, bypassUntilMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            if (untilMs <= nowMs && bypassUntilMs <= nowMs) break
            delay(1000)
        }
    }
    if (ui != null && remaining > 0L && untilMs > 0L) {
        val isFrequencyLimit = ui.type == SignResult.FREQUENCY_LIMIT.name
        val canCancel = ui.cancellable && !isFrequencyLimit
        val bypassRemaining = (ui.bypassUntilMs - nowMs).coerceAtLeast(0L)
        val bypassActive = ui.bypassUntilMs > nowMs && ui.bypassLeft > 0
        val grantsLeft = (ui.bypassMax - ui.bypassUsed).coerceAtLeast(0)
        val typeLabel = when (ui.type) {
            SignResult.LIMITING.name -> "账号被限制"
            SignResult.VERSION_GATE.name -> "访问异常 / 版本门"
            SignResult.ENVIRONMENT_ERROR.name -> "签到环境异常"
            SignResult.FREQUENCY_LIMIT.name -> "操作频繁"
            else -> "平台风控"
        }
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .background(SignColors.Warning.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "当前账号风控保护中",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SignColors.Warning
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "剩余 ${RiskGuardPausedException.formatRemaining(remaining)}",
                    fontSize = 12.sp,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.weight(1f))
                when {
                    isFrequencyLimit -> CxTextButton(
                        text = if (bypassActive) "放行中" else "手动放行",
                        enabled = !bypassActive && grantsLeft > 0,
                        onClick = { showBypassConfirm = true },
                        color = SignColors.Accent
                    )
                    canCancel -> CxTextButton(
                        text = "取消封锁",
                        onClick = { showCancelConfirm = true },
                        color = SignColors.Accent
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = "类型：$typeLabel。原因：${ui.reason.ifBlank { "平台风控信号" }}。暂停期间仅当前账号的自动任务与请求被拦截，其他账号不受影响。",
                fontSize = 11.sp,
                color = CxColors.TextSecondary,
                lineHeight = 15.sp
            )
            if (isFrequencyLimit) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        bypassActive ->
                            "放行状态：放行中，剩余 ${RiskGuardPausedException.formatRemaining(bypassRemaining)} / 剩余请求 ${ui.bypassLeft} 次" +
                                "（本次已使用 ${ui.bypassUsed}/${ui.bypassMax} 次放行机会）"
                        grantsLeft <= 0 ->
                            "放行状态：未放行，本次封锁的 ${ui.bypassMax} 次放行机会已用完"
                        else ->
                            "放行状态：未放行，还可手动放行 $grantsLeft 次（每次 30 秒 / 最多 40 次请求）"
                    },
                    fontSize = 11.sp,
                    color = if (bypassActive) SignColors.Success else SignColors.Warning,
                    lineHeight = 15.sp
                )
            } else if (canCancel) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "该类型封锁支持用户手动取消，取消后当前账号立即恢复正常请求。",
                    fontSize = 11.sp,
                    color = CxColors.TextSecondary,
                    lineHeight = 15.sp
                )
            }
        }
        if (showCancelConfirm) {
            CxCompactDialog(
                title = "取消当前风控封锁？",
                subtitle = "仅当前账号生效",
                accent = SignColors.Warning,
                onDismiss = { showCancelConfirm = false },
                footer = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CxSecondaryButton(
                            text = "保留封锁",
                            onClick = { showCancelConfirm = false },
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                        CxPrimaryButton(
                            text = "取消封锁",
                            onClick = {
                                showCancelConfirm = false
                                val ok = DeviceRiskGuard.cancelPause(accountKey)
                                Toast.makeText(
                                    context,
                                    if (ok) "已取消当前账号的风控封锁" else "取消失败：当前封锁不可手动取消或已结束",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                    }
                }
            ) {
                Text(
                    "${typeLabel}触发的封锁可由用户手动取消；取消后当前账号的手动请求与自动任务会立即恢复。" +
                        "若平台仍在风控中，继续请求可能再次触发限制，请谨慎操作。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = CxColors.TextSecondary
                )
            }
        }
        if (showBypassConfirm) {
            CxCompactDialog(
                title = "手动放行当前账号？",
                subtitle = "本次放行 30 秒，最多 40 次请求",
                accent = SignColors.Warning,
                onDismiss = { showBypassConfirm = false },
                footer = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CxSecondaryButton(
                            text = "取消",
                            onClick = { showBypassConfirm = false },
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                        CxPrimaryButton(
                            text = "确认放行",
                            onClick = {
                                showBypassConfirm = false
                                val ok = DeviceRiskGuard.grantManualBypass(accountKey)
                                Toast.makeText(
                                    context,
                                    if (ok) {
                                        val leftAfter = (grantsLeft - 1).coerceAtLeast(0)
                                        "已放行当前账号 30 秒（最多 40 次请求），剩余 $leftAfter 次放行机会"
                                    } else {
                                        "放行失败：当前无有效操作频繁封锁、已有放行进行中或次数已用完"
                                    },
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                    }
                }
            ) {
                Text(
                    "操作频繁封锁不可手动取消，每个账号在本次封锁内至多可手动放行 ${ui.bypassMax} 次（当前剩余 $grantsLeft 次）。" +
                        "每次放行仅对当前账号生效 30 秒、最多 40 次请求，用于手动刷新或手动签到；" +
                        "自动签到任务不会因此恢复。若平台仍在风控中，继续请求可能加重限制，请谨慎使用。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = CxColors.TextSecondary
                )
            }
        }
    }
}

/**
 * R11：自动化请求强度估算 + 多主账号并发提醒。
 * 基于每个主账号的默认课程/群聊刷新间隔与已选群聊数量给出每分钟请求量级估算。
 */
@Composable
fun AutoRequestInfoCard(
    enabledAccounts: List<SavedAccount>,
    configs: Map<String, AutoSignConfig>,
    modifier: Modifier = Modifier
) {
    CxCard(modifier = modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "请求强度估算",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.weight(1f))
                CxChip(
                    text = "已启用 ${enabledAccounts.size} 个主账号",
                    color = if (enabledAccounts.size >= 3) SignColors.Warning else SignColors.Accent
                )
            }
            Spacer(Modifier.height(6.dp))
            if (enabledAccounts.isEmpty()) {
                Text(
                    text = "当前没有主账号开启自动化。",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary
                )
            } else {
                enabledAccounts.forEach { acc ->
                    val cfg = configs[acc.phone] ?: AutoSignConfig()
                    val courseSec = cfg.defaultCourse.intervalSec.coerceAtLeast(AutoSignConfig.MIN_INTERVAL_SEC)
                    val groupSec = cfg.defaultGroup.intervalSec.coerceAtLeast(AutoSignConfig.MIN_INTERVAL_SEC)
                    val groupCount = cfg.defaultGroup.chatIds.size
                    // 每个刷新周期至少 1 次列表请求 + 每门课/每个群各 1 次活动请求（课程数按 6 门估算区间）
                    val groupPerMin = (1 + groupCount) * 60.0 / groupSec
                    val coursePerMinMin = (1 + 1) * 60.0 / courseSec
                    val coursePerMinMax = (1 + 6) * 60.0 / courseSec
                    Text(
                        text = "• ${acc.displayName}：课程间隔 ${courseSec}s，群聊间隔 ${groupSec}s（${groupCount} 个群）",
                        fontSize = 11.sp,
                        color = CxColors.TextSecondary,
                        lineHeight = 16.sp
                    )
                    Text(
                        text = "  估算：课程约 ${"%.1f".format(coursePerMinMin)}–${"%.1f".format(coursePerMinMax)} 次/分，" +
                            "群聊约 ${"%.1f".format(groupPerMin)} 次/分（另有 1–15s 随机错峰）",
                        fontSize = 11.sp,
                        color = CxColors.TextTertiary,
                        lineHeight = 16.sp
                    )
                }
            }
            if (enabledAccounts.size >= 3) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "提示：同一设备有 3 个及以上主账号同时开启自动化，请求量和设备/账号关联风险会明显增加；" +
                        "建议减少同时开启的账号数，或调大刷新间隔（不低于 60s）。",
                    fontSize = 11.sp,
                    color = SignColors.Warning,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

