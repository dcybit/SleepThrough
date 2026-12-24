package com.cx.sign.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors

/**
 * 仿学习通手势签到的九宫格连线画板。
 * 输出的轨迹为 1~9 的按序数字串（如 1→4→7→8 对应 "1478"），与手动输入框共用同一份文本。
 * 手势经过未选中的中间点时会自动补点（如 1→3 自动经过 2，1→9 自动经过 5）。
 */
@Composable
fun GesturePatternPad(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    var selectedPoints by remember { mutableStateOf<List<Int>>(emptyList()) }
    var isDragging by remember { mutableStateOf(false) }
    var fingerPosition by remember { mutableStateOf<Offset?>(null) }

    // 手动输入或剪贴板回填时，同步高亮九宫格上的连线；绘制过程中不被外部回写打断。
    LaunchedEffect(value, isDragging) {
        if (!isDragging) {
            val parsed = parseGestureCode(value)
            if (parsed != selectedPoints) selectedPoints = parsed
        }
    }

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 280.dp)
                .aspectRatio(1f)
                .align(Alignment.CenterHorizontally)
                .clip(RoundedCornerShape(20.dp))
                .background(CxColors.SurfaceAlt)
                .border(1.dp, CxColors.Border, RoundedCornerShape(20.dp))
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val width = size.width.toFloat()
                        val height = size.height.toFloat()
                        val current = mutableListOf<Int>()

                        selectedPoints = emptyList()
                        fingerPosition = down.position
                        isDragging = true
                        onValueChange("")

                        val first = hitPatternPoint(down.position, width, height)
                        if (first != null) {
                            current.add(first)
                            selectedPoints = current.toList()
                            onValueChange(patternCode(current))
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            val pos = change.position
                            fingerPosition = pos
                            val hit = hitPatternPoint(pos, width, height)
                            if (hit != null && hit !in current) {
                                appendPatternPoint(current, hit)
                                selectedPoints = current.toList()
                                onValueChange(patternCode(current))
                            }
                        }
                        isDragging = false
                        fingerPosition = null
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val selected = selectedPoints
                val accent = CxColors.Accent
                val lineWidth = 4.dp.toPx()

                // 已连接点之间的连线
                if (selected.size >= 2) {
                    val path = Path()
                    selected.forEachIndexed { index, point ->
                        val center = patternPointCenter(point, w, h)
                        if (index == 0) path.moveTo(center.x, center.y)
                        else path.lineTo(center.x, center.y)
                    }
                    drawPath(
                        path = path,
                        color = accent.copy(alpha = 0.9f),
                        style = Stroke(width = lineWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // 手指当前所在位置到最后一个点的跟随线
                if (isDragging && selected.isNotEmpty()) {
                    val lastCenter = patternPointCenter(selected.last(), w, h)
                    val finger = fingerPosition
                    if (finger != null && (finger - lastCenter).getDistance() > 1f) {
                        drawLine(
                            color = accent.copy(alpha = 0.48f),
                            start = lastCenter,
                            end = finger,
                            strokeWidth = lineWidth,
                            cap = StrokeCap.Round
                        )
                    }
                }

                // 九个圆点：未选中为灰蓝小圆点，选中后显示浅蓝光环 + 高亮圆心
                for (index in 0 until 9) {
                    val center = patternPointCenter(index, w, h)
                    if (index in selected) {
                        drawCircle(
                            color = accent.copy(alpha = 0.16f),
                            radius = 18.dp.toPx(),
                            center = center
                        )
                        drawCircle(
                            color = accent.copy(alpha = 0.96f),
                            radius = 9.dp.toPx(),
                            center = center
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.92f),
                            radius = 2.8.dp.toPx(),
                            center = center
                        )
                    } else {
                        drawCircle(
                            color = CxColors.SurfaceHighest,
                            radius = 8.5.dp.toPx(),
                            center = center
                        )
                        drawCircle(
                            color = CxColors.BorderStrong,
                            radius = 8.5.dp.toPx(),
                            center = center,
                            style = Stroke(width = 1.4.dp.toPx())
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val code = selectedPoints.joinToString("") { (it + 1).toString() }
        val valid = code.length >= 4
        when {
            valid -> Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已连接 ${code.length} 个点：$code",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = SignColors.Success
                )
                Spacer(Modifier.width(5.dp))
                CxChip(text = "点击下方「签到」提交", fontSize = 10.sp)
            }
            else -> Text(
                text = if (code.isEmpty()) "按住圆点滑动连线，松开手指完成绘制（至少连接 4 个点）" else "已连接 $code，还需 ${4 - code.length} 个点",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = if (code.isEmpty()) CxColors.TextTertiary else SignColors.Warning,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun patternCode(points: List<Int>): String =
    points.joinToString("") { (it + 1).toString() }

/** 解析用户手动输入/剪贴板回填的轨迹（仅接受 1~9 且不重复），用于同步九宫格展示。 */
private fun parseGestureCode(value: String): List<Int> {
    val s = value.trim()
    if (s.isEmpty()) return emptyList()
    val out = mutableListOf<Int>()
    for (ch in s) {
        if (ch !in '1'..'9') return emptyList()
        val idx = ch - '1'
        if (idx in out) return emptyList()
        out.add(idx)
    }
    return out
}

/** 将新点追加到轨迹；若与上一点之间跨过未选中的中间点，则先补上中间点。 */
private fun appendPatternPoint(points: MutableList<Int>, target: Int) {
    if (points.isEmpty()) {
        points.add(target)
        return
    }
    val last = points.last()
    if (last == target) return
    val lastRow = last / 3
    val lastCol = last % 3
    val targetRow = target / 3
    val targetCol = target % 3
    if ((lastRow + targetRow) % 2 == 0 && (lastCol + targetCol) % 2 == 0) {
        val midRow = (lastRow + targetRow) / 2
        val midCol = (lastCol + targetCol) / 2
        val mid = midRow * 3 + midCol
        if (mid != last && mid != target && mid !in points) {
            points.add(mid)
        }
    }
    if (target !in points) points.add(target)
}

private fun patternPointCenter(index: Int, width: Float, height: Float): Offset {
    val side = minOf(width, height)
    val pad = side * 0.22f
    val spacing = (side - pad * 2f) / 2f
    val originX = (width - side) / 2f
    val originY = (height - side) / 2f
    val row = index / 3
    val col = index % 3
    return Offset(
        x = originX + pad + col * spacing,
        y = originY + pad + row * spacing
    )
}

private fun patternHitRadius(width: Float, height: Float): Float {
    val side = minOf(width, height)
    val spacing = (side - side * 0.22f * 2f) / 2f
    return spacing * 0.42f
}

private fun hitPatternPoint(pos: Offset, width: Float, height: Float): Int? {
    val radius = patternHitRadius(width, height)
    var best: Int? = null
    var bestDistance = Float.MAX_VALUE
    for (index in 0 until 9) {
        val center = patternPointCenter(index, width, height)
        val d = (pos - center).getDistance()
        if (d <= radius && d < bestDistance) {
            bestDistance = d
            best = index
        }
    }
    return best
}