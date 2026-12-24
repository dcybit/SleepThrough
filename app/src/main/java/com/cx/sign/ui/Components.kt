package com.cx.sign.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors

/** 黑底细边框圆角卡片，是页面内容的基础容器。 */
@Composable
fun CxCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(16.dp),
    background: Color = CxColors.Surface,
    borderColor: Color = CxColors.Border,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val border = BorderStroke(1.dp, borderColor)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = background,
            border = border
        ) {
            Column(Modifier.padding(padding), content = content)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = background,
            border = border
        ) {
            Column(Modifier.padding(padding), content = content)
        }
    }
}

/** 主按钮：默认电光蓝底白字，用于页面主操作。 */
@Composable
fun CxPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
    minHeight: Dp = 44.dp,
    containerColor: Color = CxColors.Accent,
    contentColor: Color = CxColors.OnAccent
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.height(minHeight),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = CxColors.DisabledSurface,
            disabledContentColor = CxColors.DisabledContent
        )
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                color = LocalContentColor.current,
                strokeWidth = 2.dp
            )
            Spacer(Modifier.width(8.dp))
            Text(if (text.isNotBlank()) text else "处理中...", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        } else {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 深色描边次按钮：辅助操作，可传入语义色用于图标/文字着色。 */
@Composable
fun CxSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
    minHeight: Dp = 44.dp,
    borderColor: Color = CxColors.BorderStrong,
    contentColor: Color = CxColors.TextPrimary
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.height(minHeight),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
        border = BorderStroke(1.dp, if (enabled) borderColor else CxColors.DisabledBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = CxColors.Background,
            contentColor = contentColor,
            disabledContainerColor = CxColors.DisabledSurfaceAlt,
            disabledContentColor = CxColors.DisabledContent
        )
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                color = LocalContentColor.current,
                strokeWidth = 2.dp
            )
            Spacer(Modifier.width(6.dp))
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        } else {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** 纯文字弱操作按钮。 */
@Composable
fun CxTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = CxColors.TextSecondary
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = color,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = CxColors.TextTertiary
        )
    ) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/** 黑底细描边输入框。 */
@Composable
fun CxTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    placeholder: String = "",
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    textStyle: TextStyle = TextStyle(fontSize = 15.sp, color = CxColors.TextPrimary),
    minLines: Int = 1
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else minLines,
        textStyle = textStyle,
        label = if (label.isNotBlank()) {
            { Text(label, fontSize = 12.sp) }
        } else null,
        placeholder = if (placeholder.isNotBlank()) {
            { Text(placeholder, fontSize = 14.sp, color = CxColors.TextTertiary) }
        } else null,
        trailingIcon = trailingIcon,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = CxColors.TextPrimary,
            unfocusedTextColor = CxColors.TextPrimary,
            disabledTextColor = CxColors.TextSecondary,
            focusedContainerColor = CxColors.SurfaceAlt,
            unfocusedContainerColor = CxColors.SurfaceAlt,
            disabledContainerColor = CxColors.Surface,
            cursorColor = CxColors.Accent,
            focusedBorderColor = CxColors.Accent,
            unfocusedBorderColor = CxColors.BorderStrong,
            disabledBorderColor = CxColors.Border,
            focusedLabelColor = CxColors.TextPrimary,
            unfocusedLabelColor = CxColors.TextSecondary,
            disabledLabelColor = CxColors.TextTertiary,
            focusedLeadingIconColor = CxColors.TextPrimary,
            unfocusedLeadingIconColor = CxColors.TextSecondary,
            focusedTrailingIconColor = CxColors.TextPrimary,
            unfocusedTrailingIconColor = CxColors.TextSecondary
        )
    )
}

/** 分区标题 + 数量徽标。 */
@Composable
fun CxSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = CxColors.TextPrimary)
        if (count != null) {
            Spacer(Modifier.width(8.dp))
            CxChip(text = count.toString(), color = SignColors.Accent)
        }
        Spacer(Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** 小型标签，支持普通描边、主色强调以及自定义语义色。 */
@Composable
fun CxChip(
    text: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    color: Color? = null,
    fontSize: TextUnit = 11.sp,
    maxLines: Int = Int.MAX_VALUE
) {
    val bg = when {
        color != null -> color.copy(alpha = 0.15f)
        emphasized -> CxColors.Accent
        else -> CxColors.SurfaceAlt
    }
    val border = when {
        color != null -> color.copy(alpha = 0.45f)
        emphasized -> CxColors.Accent
        else -> CxColors.Border
    }
    val fg = when {
        color != null -> color
        emphasized -> CxColors.OnAccent
        else -> CxColors.TextSecondary
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = bg,
        border = BorderStroke(1.dp, border)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            fontSize = fontSize,
            lineHeight = (fontSize.value * 1.35f).sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = maxLines,
            overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis
        )
    }
}

/**
 * 「文字 · 文字」形式的统一展示：
 * 第一段保持普通文字，点后的各段分别用胶囊框起来（文字 [文字]）。
 * 文本中不含 " · " 时与普通 Text 完全一致。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CxDotText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    color: Color = CxColors.TextTertiary,
    fontWeight: FontWeight? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    chipColor: Color? = null,
    chipFontSize: TextUnit? = null,
    chipMaxLines: Int = 2,
    maxLines: Int = Int.MAX_VALUE
) {
    val parts = text.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size <= 1) {
        Text(
            text = text,
            modifier = modifier,
            fontSize = fontSize,
            color = color,
            fontWeight = fontWeight,
            lineHeight = lineHeight,
            maxLines = maxLines,
            overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis
        )
    } else {
        val baseSp = if (fontSize.isSp) fontSize.value else 11f
        val chipSize = chipFontSize ?: when {
            baseSp >= 18f -> 13.sp
            baseSp >= 13f -> 11.sp
            else -> 10.sp
        }
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = parts.first(),
                fontSize = fontSize,
                color = color,
                fontWeight = fontWeight,
                lineHeight = lineHeight,
                maxLines = maxLines,
                overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
            parts.drop(1).forEach { part ->
                CxChip(
                    text = part,
                    color = chipColor,
                    fontSize = chipSize,
                    maxLines = chipMaxLines,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
        }
    }
}

/** 彩色状态圆点。 */
@Composable
fun CxStatusDot(color: Color, size: Dp = 8.dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
    )
}

/** 状态 / 错误提示条，可按语义色着色。 */
@Composable
fun CxNotice(
    message: String,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
    tone: Color? = null
) {
    val barColor = tone ?: if (prominent) CxColors.Accent else CxColors.TextTertiary
    val bgColor = when {
        tone != null -> tone.copy(alpha = 0.10f)
        prominent -> CxColors.SurfaceHigh
        else -> CxColors.SurfaceAlt
    }
    val borderColor = when {
        tone != null -> tone.copy(alpha = 0.35f)
        prominent -> CxColors.BorderStrong
        else -> CxColors.Border
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(width = 2.dp, height = 16.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(barColor)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = message,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = if (tone != null || prominent) CxColors.TextPrimary else CxColors.TextSecondary
            )
        }
    }
}

/** 空状态占位。 */
@Composable
fun CxEmptyState(
    title: String,
    hint: String = "",
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, CxColors.Border, RoundedCornerShape(16.dp))
            .padding(horizontal = 20.dp, vertical = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(CxColors.SurfaceAlt)
                .border(1.dp, CxColors.Border, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Inbox,
                contentDescription = null,
                tint = CxColors.TextTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = CxColors.TextPrimary)
        if (hint.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                hint,
                fontSize = 12.sp,
                color = CxColors.TextTertiary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

/** 页面内的小号加载指示器。 */
@Composable
fun CxLoadingRow(text: String = "加载中...", modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            color = CxColors.TextSecondary,
            strokeWidth = 2.dp
        )
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 12.sp, color = CxColors.TextSecondary)
    }
}

/** 圆形头像：可按账号映射彩色，便于区分多个账号。 */
@Composable
fun CxAvatar(text: String, size: Dp = 36.dp, inverted: Boolean = false, color: Color? = null) {
    val bgColor = when {
        color != null -> color.copy(alpha = 0.22f)
        inverted -> CxColors.Accent
        else -> CxColors.SurfaceHigh
    }
    val strokeColor = when {
        color != null -> color.copy(alpha = 0.85f)
        inverted -> CxColors.Accent
        else -> CxColors.BorderStrong
    }
    val textColor = when {
        color != null -> color
        inverted -> CxColors.OnAccent
        else -> CxColors.TextPrimary
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bgColor)
            .border(1.dp, strokeColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text.take(1).ifBlank { "C" },
            fontSize = (size.value / 2.4f).sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}

/** 细分割线。 */
@Composable
fun CxHairline(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier, thickness = 1.dp, color = CxColors.Divider)
}

/** 签到弹窗统一标题：彩色圆角图标徽标 + 标题 + 可选说明，所有签到/预检弹窗共用。 */
@Composable
fun SignDialogHeader(
    title: String,
    subtitle: String? = null,
    accent: Color = SignColors.Accent,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = 0.14f))
                .border(1.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = accent
                )
            } else {
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
            }
        }
        Column(Modifier.weight(1f)) {
            CxDotText(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary,
                lineHeight = 22.sp,
                chipFontSize = 11.sp
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                CxDotText(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary,
                    lineHeight = 16.sp,
                    chipFontSize = 10.sp
                )
            }
        }
    }
}

/** 底部固定导航栏单项。 */
data class CxNavItem(
    val label: String,
    val icon: ImageVector
)

/** 固定于页面底部的导航栏（白 / 灰选中态，不再随内容滚动）。 */
@Composable
fun CxBottomBar(
    items: List<CxNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Surface(color = CxColors.Background) {
        Column {
            HorizontalDivider(thickness = 1.dp, color = CxColors.Divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(62.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEachIndexed { index, item ->
                    val selected = index == selectedIndex
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelect(index) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .background(
                                    if (selected) CxColors.Accent.copy(alpha = 0.16f) else Color.Transparent,
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(horizontal = 18.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                modifier = Modifier.size(20.dp),
                                tint = if (selected) CxColors.Accent else CxColors.TextTertiary
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) CxColors.TextPrimary else CxColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** 通用小图标按钮。 */
@Composable
fun CxIconButton(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = CxColors.TextSecondary,
    enabled: Boolean = true
) {
    IconButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) tint else CxColors.TextTertiary,
            modifier = Modifier.size(20.dp)
        )
    }
}

/** 统一弹窗外观（与签到弹窗一致的圆角、底色与边框）。 */
@Composable
fun CxDialogSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = CxColors.Surface,
        border = BorderStroke(1.dp, CxColors.BorderStrong.copy(alpha = 0.72f))
    ) {
        Column(Modifier.padding(20.dp), content = content)
    }
}

/** 弹窗右上角统一关闭按钮（34dp 圆角方块，与签到弹窗一致）。 */
@Composable
fun CxDialogCloseButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "关闭",
                tint = if (enabled) CxColors.TextSecondary else CxColors.TextTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * 统一紧凑弹窗（确认 / 说明 / 选择类）：
 * 与签到弹窗共用 24dp 圆角、36dp 图标徽标 + 17sp 标题 + 34dp 关闭按钮的标题区。
 */
@Composable
fun CxCompactDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    accent: Color = SignColors.Accent,
    dismissEnabled: Boolean = true,
    footer: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CxDialogSurface(modifier.fillMaxWidth(0.90f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SignDialogHeader(
                    title = title,
                    subtitle = subtitle,
                    accent = accent,
                    icon = icon,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                CxDialogCloseButton(onClick = onDismiss, enabled = dismissEnabled)
            }
            Spacer(Modifier.height(14.dp))
            content()
            Spacer(Modifier.height(16.dp))
            footer()
        }
    }
}

fun maskPhone(phone: String): String =
    if (phone.length >= 7) "${phone.take(3)}****${phone.takeLast(4)}" else phone
