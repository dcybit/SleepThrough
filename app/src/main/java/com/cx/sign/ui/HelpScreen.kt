package com.cx.sign.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors

/** 帮助页：集中说明地点经纬度获取方式与群聊手动签到 activeId 获取方式。 */
@Composable
fun HelpScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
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
                text = "帮助",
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
                .padding(top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "地点与群聊",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextSecondary,
                modifier = Modifier.padding(start = 4.dp)
            )

            // ---------- 经纬度获取方式 ----------
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = CxColors.Surface,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                tint = SignColors.Accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "经纬度获取方式",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "位置签到地点配置使用，统一按 BD-09 填写",
                                fontSize = 12.sp,
                                color = CxColors.TextSecondary
                            )
                        }
                    }

                    HelpNoteCard(
                        text = "1. 坐标格式：填写十进制经纬度并保留小数点后 6 位（如 39.916300，不足补 0），坐标系为 BD-09（百度坐标系）。\n" +
                            "2. 地点全名：格式为「中国XX省XX市XX区XX（后接街道/地点名）」，上传签到地点时使用全名。\n" +
                            "3. 已配置百度地图 AK 时，可在地点配置中点击「百度地图选点」自动填入全名与 6 位坐标。"
                    )

                    Text(
                        text = "在线获取方式",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary
                    )

                    HelpLinkCard(
                        title = "百度地图坐标拾取器（推荐）",
                        subtitle = "搜索地点后复制坐标，需完成个人开发者认证；与软件 BD-09 坐标系一致",
                        url = "https://api.map.baidu.com/lbsapi/getpoint/index.html",
                        onClick = { openExternalUrl(context, "https://api.map.baidu.com/lbsapi/getpoint/index.html") }
                    )
                    HelpLinkCard(
                        title = "高德地图坐标拾取器",
                        subtitle = "拾取坐标后请先转换为 BD-09 再填写，需完成实名认证",
                        url = "https://lbs.amap.com/tools/picker",
                        onClick = { openExternalUrl(context, "https://lbs.amap.com/tools/picker") }
                    )
                    HelpLinkCard(
                        title = "Google 地图",
                        subtitle = "在任意地点长按/右键查看经纬度；注意与 BD-09 坐标系存在偏移",
                        url = "https://www.google.com/maps",
                        onClick = { openExternalUrl(context, "https://www.google.com/maps") }
                    )
                }
            }

            // ---------- 群聊签到 activeId 获取方式 ----------
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = CxColors.Surface,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SignColors.Teal.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = null,
                                tint = SignColors.Teal,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "群聊签到 activeId 获取方式",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "用于「群聊 → 手动填写」临时提交群签到",
                                fontSize = 12.sp,
                                color = CxColors.TextSecondary
                            )
                        }
                    }

                    HelpNoteCard(
                        text = "activeId 是学习通群聊签到活动的活动编号（纯数字），通常包含在群签到页面链接中，形如 activeId=123456789&chatId=987654321。"
                    )

                    Text(
                        text = "获取步骤",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CxColors.TextPrimary
                    )
                    HelpStepRow(index = "1", text = "打开学习通，进入发布签到的群聊，找到老师或管理员发出的群签到卡片（活动仍在进行）。")
                    HelpStepRow(index = "2", text = "打开该群签到活动页面：电脑或网页版可直接复制浏览器地址栏的完整链接；手机端可通过页面分享/复制链接获取。链接中一般同时包含 activeId 与 chatId 两个参数。")
                    HelpStepRow(index = "3", text = "回到本软件「群聊 → 手动填写」，把整段链接粘贴到 activeId 输入框：软件会自动提取其中的 activeId 与 chatId；也可以只填写数字 activeId，chatId 留空由「预检」自动识别。")
                    HelpStepRow(index = "4", text = "点击「预检」确认签到类型与要求，再按提示补充地点或照片后提交签到。")

                    HelpNoteCard(
                        text = "提示：不要填写活动名称或群号；若复制的是完整链接无需手动删减参数。预检失败时请确认活动是否仍在进行、当前账号是否已加入该群。",
                        tone = SignColors.Warning
                    )
                }
            }
        }
    }
}

@Composable
private fun HelpNoteCard(
    text: String,
    tone: Color = SignColors.Info
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(tone)
            )
            Spacer(Modifier.width(9.dp))
            Text(
                text = text,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = CxColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun HelpStepRow(index: String, text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(CxColors.AccentSoft),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = index,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = SignColors.Accent
            )
        }
        Spacer(Modifier.width(9.dp))
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = CxColors.TextSecondary,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HelpLinkCard(
    title: String,
    subtitle: String,
    url: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextPrimary
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = CxColors.TextSecondary
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = url,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = SignColors.Accent,
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = "打开链接",
                tint = CxColors.TextTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}