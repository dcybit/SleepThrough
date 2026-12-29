package com.cx.sign.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cx.sign.CxApp
import com.cx.sign.data.FaceReferenceStore
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 人脸参考照管理页：交互与样式和本地图库保持一致，支持系统相册导入、预览、批量选择与删除。 */
@Composable
fun FaceReferenceScreen(
    accountKey: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = CxApp.instance.faceRefs
    var files by remember(accountKey) { mutableStateOf(store.list(accountKey)) }
    var importing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeTone by remember { mutableStateOf<Color?>(null) }
    var batchMode by remember { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf(emptySet<String>()) }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var deleteTargets by remember { mutableStateOf<List<File>?>(null) }

    fun refresh() {
        files = store.list(accountKey)
        val existing = files.map { it.absolutePath }.toSet()
        selectedPaths = selectedPaths.filter { it in existing }.toSet()
        if (files.isEmpty()) batchMode = false
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(FaceReferenceStore.MAX_IMAGES)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            notice = null
            var added = 0
            var failed = 0
            val remaining = (FaceReferenceStore.MAX_IMAGES - store.count(accountKey)).coerceAtLeast(0)
            if (remaining == 0) {
                failed = uris.size
            } else {
                withContext(Dispatchers.IO) {
                    for (uri in uris.take(remaining)) {
                        if (store.importUri(context.contentResolver, accountKey, uri)) added++ else failed++
                    }
                }
                if (uris.size > remaining) failed += uris.size - remaining
            }
            refresh()
            importing = false
            noticeTone = if (added > 0 && failed == 0) SignColors.Success else SignColors.Warning
            notice = when {
                remaining == 0 -> "最多保存 ${FaceReferenceStore.MAX_IMAGES} 张人脸参考照，请先删除后再导入"
                added == 0 -> "导入失败：所选图片无法读取或解码，请换一张清晰的本人正脸照"
                failed > 0 -> "已导入 $added 张，$failed 张未能导入"
                else -> "已导入 $added 张人脸参考照"
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    BackHandler {
        when {
            batchMode -> {
                batchMode = false
                selectedPaths = emptySet()
            }
            else -> onBack()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CxColors.Background)
            .statusBarsPadding()
    ) {
        GalleryTopBar(title = "人脸参考照", onBack = onBack)

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                CxCard(
                    modifier = Modifier.fillMaxWidth(),
                    padding = PaddingValues(14.dp)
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
                                imageVector = Icons.Filled.Person,
                                contentDescription = null,
                                tint = SignColors.Accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "人脸参考照",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "${files.size} 张照片 · 最多 ${FaceReferenceStore.MAX_IMAGES} 张",
                                fontSize = 12.sp,
                                color = CxColors.TextSecondary
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CxPrimaryButton(
                            text = if (importing) "导入中..." else "系统相册导入",
                            onClick = {
                                importLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            loading = importing,
                            enabled = !importing,
                            icon = Icons.Filled.Add,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                        CxSecondaryButton(
                            text = if (batchMode) "退出批量" else "批量选择",
                            onClick = {
                                batchMode = !batchMode
                                if (!batchMode) selectedPaths = emptySet()
                            },
                            enabled = files.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                    }
                    notice?.let { msg ->
                        Spacer(Modifier.height(10.dp))
                        CxNotice(message = msg, tone = noticeTone)
                    }
                    if (batchMode) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "已选择 ${selectedPaths.size} / ${files.size} 张",
                                fontSize = 12.sp,
                                color = SignColors.Accent,
                                modifier = Modifier.weight(1f)
                            )
                            CxTextButton(
                                text = if (selectedPaths.size == files.size && files.isNotEmpty()) "取消全选" else "全选",
                                onClick = {
                                    selectedPaths = if (selectedPaths.size == files.size && files.isNotEmpty()) {
                                        emptySet()
                                    } else {
                                        files.map { it.absolutePath }.toSet()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            if (files.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    CxCard(
                        modifier = Modifier.fillMaxWidth(),
                        padding = PaddingValues(20.dp),
                        background = CxColors.SurfaceAlt
                    ) {
                        Text(
                            text = "还没有人脸参考照。\n点击上方「系统相册导入」添加本人正脸照片。",
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = CxColors.TextSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                items(files, key = { it.absolutePath }) { file ->
                    val selected = file.absolutePath in selectedPaths
                    GalleryImageCell(
                        path = file.absolutePath,
                        selected = selected,
                        showCheck = batchMode || selected,
                        onClick = {
                            if (batchMode) {
                                selectedPaths = if (selected) {
                                    selectedPaths - file.absolutePath
                                } else {
                                    selectedPaths + file.absolutePath
                                }
                            } else {
                                previewFile = file
                            }
                        },
                        onLongClick = {
                            batchMode = true
                            selectedPaths = selectedPaths + file.absolutePath
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (batchMode) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CxColors.Surface,
                border = BorderStroke(1.dp, CxColors.Border)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CxDotText(
                        text = "批量操作 · 已选 ${selectedPaths.size} 张",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = CxColors.TextPrimary,
                        chipFontSize = 11.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CxPrimaryButton(
                            text = "删除照片",
                            onClick = {
                                val targets = files.filter { it.absolutePath in selectedPaths }
                                if (targets.isNotEmpty()) deleteTargets = targets
                            },
                            enabled = selectedPaths.isNotEmpty(),
                            containerColor = SignColors.Danger,
                            contentColor = Color.White,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                    }
                }
            }
        }
    }

    previewFile?.let { file ->
        if (deleteTargets == null) {
            FaceReferencePreviewDialog(
                path = file.absolutePath,
                onDismiss = { previewFile = null },
                onDelete = { deleteTargets = listOf(file) }
            )
        }
    }

    deleteTargets?.let { targets ->
        GalleryConfirmDialog(
            title = "删除照片",
            message = "确定删除选中的 ${targets.size} 张人脸参考照吗？删除后无法恢复。",
            confirmText = "删除",
            danger = true,
            onDismiss = { deleteTargets = null },
            onConfirm = {
                deleteTargets = null
                val removed = store.deleteFiles(accountKey, targets)
                previewFile = null
                refresh()
                if (selectedPaths.isEmpty()) batchMode = false
                noticeTone = if (removed == targets.size) SignColors.Success else SignColors.Warning
                notice = if (removed == targets.size) "已删除 $removed 张照片" else "已删除 $removed 张，部分照片未删除"
            }
        )
    }
}

@Composable
private fun FaceReferencePreviewDialog(
    path: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit
) {
    CxCompactDialog(
        title = "照片预览",
        icon = Icons.Filled.Person,
        accent = SignColors.Accent,
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CxSecondaryButton(
                    text = "删除",
                    onClick = onDelete,
                    contentColor = SignColors.Danger,
                    borderColor = SignColors.Danger.copy(alpha = 0.45f),
                    icon = Icons.Filled.DeleteOutline,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
                CxPrimaryButton(
                    text = "关闭",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(14.dp))
                .background(CxColors.SurfaceAlt)
        ) {
            GalleryThumb(
                path = path,
                maxSize = 900,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        }
    }
}