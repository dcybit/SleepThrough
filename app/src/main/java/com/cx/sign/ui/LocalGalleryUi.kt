package com.cx.sign.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.cx.sign.CxApp
import com.cx.sign.data.AccountState
import com.cx.sign.data.GalleryCloudUpload
import com.cx.sign.data.GalleryCloudUploadManager
import com.cx.sign.data.GalleryImportResult
import com.cx.sign.data.LocalGalleryAlbum
import com.cx.sign.data.LocalGalleryImage
import com.cx.sign.data.LocalGalleryState
import com.cx.sign.data.LocalGalleryStore
import com.cx.sign.network.CxClient
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val MAX_IMPORT_IMAGES = 50

/** 应用内本地图库主入口：图集管理 + 图库图片批量操作。 */
@Composable
fun LocalGalleryScreen(onBack: () -> Unit) {
    val store = CxApp.instance.gallery
    val state by store.state.collectAsState(initial = LocalGalleryState())
    var openAlbumId by rememberSaveable { mutableStateOf<String?>(null) }
    val openAlbum = state.albums.firstOrNull { it.id == openAlbumId }

    LaunchedEffect(state.albums, openAlbumId) {
        if (openAlbumId != null && openAlbum == null) openAlbumId = null
    }

    if (openAlbum != null) {
        AlbumDetailScreen(
            album = openAlbum,
            state = state,
            store = store,
            onBack = { openAlbumId = null }
        )
    } else {
        GalleryHomeScreen(
            state = state,
            store = store,
            onBack = onBack,
            onOpenAlbum = { openAlbumId = it.id }
        )
    }
}

@Composable
private fun GalleryHomeScreen(
    state: LocalGalleryState,
    store: LocalGalleryStore,
    onBack: () -> Unit,
    onOpenAlbum: (LocalGalleryAlbum) -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeTone by remember { mutableStateOf<Color?>(null) }
    var filter by rememberSaveable { mutableStateOf("all") }
    var batchMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }

    var showCreateAlbum by remember { mutableStateOf(false) }
    var createAndMove by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<LocalGalleryAlbum?>(null) }
    var deleteTarget by remember { mutableStateOf<LocalGalleryAlbum?>(null) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var previewImage by remember { mutableStateOf<LocalGalleryImage?>(null) }

    // 当前账号 + 图库图片的云盘预上传映射（objectId 复用）
    val account by CxApp.instance.settings.state.collectAsState(initial = AccountState())
    var cloudUploads by remember { mutableStateOf<Map<String, GalleryCloudUpload>>(emptyMap()) }
    var cloudUploading by remember { mutableStateOf(false) }
    var cloudProgressDone by remember { mutableStateOf(0) }
    var cloudProgressTotal by remember { mutableStateOf(0) }
    var cloudReloadTick by remember { mutableStateOf(0) }
    LaunchedEffect(account.phone, state.images, cloudReloadTick) {
        cloudUploads = if (account.phone.isBlank()) {
            emptyMap()
        } else withContext(Dispatchers.IO) {
            runCatching { CxApp.instance.settings.getGalleryCloudUploads(account.phone) }.getOrDefault(emptyMap())
        }
    }

    fun startCloudUpload(images: List<LocalGalleryImage>, leadText: String? = null) {
        if (cloudUploading) return
        if (images.isEmpty()) {
            notice = leadText ?: "没有需要上传的图片"
            noticeTone = SignColors.Warning
            return
        }
        val acc = account.phone.trim()
        if (acc.isBlank()) {
            notice = listOfNotNull(leadText, "请先登录学习通账号后再上传云盘").joinToString("；")
            noticeTone = SignColors.Warning
            return
        }
        val targets = images.take(GalleryCloudUploadManager.MAX_BATCH_UPLOAD)
        val truncated = images.size > targets.size
        cloudUploading = true
        cloudProgressDone = 0
        cloudProgressTotal = targets.size
        fun progressNotice(done: Int, total: Int): String = buildString {
            if (!leadText.isNullOrBlank()) append(leadText).append('\n')
            append("正在逐张上传云盘（$done/$total），已自动限速防风控，请稍候...")
        }
        notice = progressNotice(0, targets.size)
        noticeTone = SignColors.Accent
        scope.launch {
            val client = CxApp.instance.accountClient(acc, account.cookiesJson)
            val result = runCatching {
                GalleryCloudUploadManager.uploadImages(
                    client = client,
                    accountKey = acc,
                    uid = account.uid,
                    galleryStore = store,
                    images = targets
                ) { p ->
                    cloudProgressDone = p.done
                    cloudProgressTotal = p.total
                    notice = progressNotice(p.done, p.total)
                }
            }.getOrElse { e ->
                GalleryCloudUploadManager.GalleryBatchUploadResult(
                    precheckError = e.message?.takeIf { it.isNotBlank() } ?: "云盘上传失败"
                )
            }
            cloudUploading = false
            cloudProgressDone = 0
            cloudProgressTotal = 0
            cloudReloadTick++
            val summary = GalleryCloudUploadManager.summarize(result, truncated)
            notice = if (!leadText.isNullOrBlank()) "$leadText\n$summary" else summary
            noticeTone = galleryCloudNoticeTone(result)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_IMPORT_IMAGES)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            notice = null
            val result = withContext(Dispatchers.IO) {
                store.importUris(context.contentResolver, uris, "")
            }
            importing = false
            val lead = importNoticeText(result)
            notice = lead
            noticeTone = if (result.failed > 0) SignColors.Warning else SignColors.Success
            // 导入后自动预上传到云盘（逐张限速），之后签到选中这些图直接复用 objectId
            if (result.importedImages.isNotEmpty()) {
                startCloudUpload(result.importedImages, lead)
            }
        }
    }

    val shownImages = remember(state.images, filter) {
        state.images
            .filter { img ->
                when (filter) {
                    "all" -> true
                    "unassigned" -> img.albumId.isBlank()
                    else -> img.albumId == filter
                }
            }
            .sortedByDescending { it.addedAtMs }
    }
    val cloudSummaryCount = state.images.count { img -> cloudUploads[img.id]?.isUsable == true }
    val pendingCloudImages = state.images.filter { img -> cloudUploads[img.id]?.isUsable != true }

    LaunchedEffect(filter) {
        selectedIds = emptySet()
        batchMode = false
    }
    LaunchedEffect(state.images) {
        val existing = state.images.map { it.id }.toSet()
        selectedIds = selectedIds.filter { it in existing }.toSet()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CxColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        GalleryTopBar(title = "本地图库", onBack = onBack)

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
                                imageVector = Icons.Filled.PhotoLibrary,
                                contentDescription = null,
                                tint = SignColors.Accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "应用本地图库",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Spacer(Modifier.height(2.dp))
                            CxDotText(
                                text = "${state.images.size} 张图片 · ${state.albums.size} 个图集 · 仅保存在本机",
                                fontSize = 12.sp,
                                color = CxColors.TextSecondary,
                                chipFontSize = 10.sp
                            )
                            if (state.images.isNotEmpty() && account.phone.isNotBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "云盘预上传：$cloudSummaryCount/${state.images.size} 张已就绪（签到选中直接复用 objectId）",
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = if (cloudSummaryCount == state.images.size) SignColors.Success else CxColors.TextTertiary
                                )
                            }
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
                            enabled = !importing && !cloudUploading,
                            icon = Icons.Filled.Add,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                        CxSecondaryButton(
                            text = "新建图集",
                            onClick = {
                                createAndMove = false
                                showCreateAlbum = true
                            },
                            enabled = !importing && !cloudUploading,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                    }
                    if (account.phone.isNotBlank() && (pendingCloudImages.isNotEmpty() || cloudUploading)) {
                        Spacer(Modifier.height(8.dp))
                        CxSecondaryButton(
                            text = if (cloudUploading) {
                                "上传云盘（$cloudProgressDone/$cloudProgressTotal）..."
                            } else {
                                "上传未上传图片到云盘（${pendingCloudImages.size} 张）"
                            },
                            onClick = { startCloudUpload(pendingCloudImages) },
                            loading = cloudUploading,
                            enabled = !cloudUploading && !importing,
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = 40.dp
                        )
                    }
                    notice?.let { msg ->
                        Spacer(Modifier.height(10.dp))
                        CxNotice(message = msg, tone = noticeTone)
                    }
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "图集",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "长按拖动排序，靠近时动态排斥，松手自动保存",
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = CxColors.TextTertiary
                            )
                        }
                        CxChip(text = "${state.albums.size} 个", color = SignColors.Accent)
                    }
                    if (state.albums.isEmpty()) {
                        CxEmptyState(
                            title = "还没有图集",
                            hint = "点击上方「新建图集」，或在下方批量选择图片后新建图集并移入。"
                        )
                    } else {
                        AlbumBoard(
                            albums = state.albums,
                            images = state.images,
                            pathOf = { store.fileOf(it).absolutePath },
                            onOpen = onOpenAlbum,
                            onRename = { renameTarget = it },
                            onDelete = { deleteTarget = it },
                            onReorder = { orderedIds ->
                                scope.launch { store.reorderAlbums(orderedIds) }
                            }
                        )
                    }
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "图库图片",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        CxSecondaryButton(
                            text = if (batchMode) "退出批量" else "批量选择",
                            onClick = {
                                batchMode = !batchMode
                                if (!batchMode) selectedIds = emptySet()
                            },
                            enabled = shownImages.isNotEmpty(),
                            minHeight = 34.dp,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        CxTextButton(
                            text = if (selectedIds.size == shownImages.size && shownImages.isNotEmpty()) "取消全选" else "全选",
                            onClick = {
                                selectedIds = if (selectedIds.size == shownImages.size) emptySet() else shownImages.map { it.id }.toSet()
                                if (selectedIds.isNotEmpty()) batchMode = true
                            },
                            enabled = shownImages.isNotEmpty()
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GalleryFilterChip("全部 (${state.images.size})", filter == "all") { filter = "all" }
                        GalleryFilterChip(
                            "未分类 (${state.images.count { it.albumId.isBlank() }})",
                            filter == "unassigned"
                        ) { filter = "unassigned" }
                        state.albums.forEach { album ->
                            GalleryFilterChip(
                                "${album.name} (${state.images.count { it.albumId == album.id }})",
                                filter == album.id
                            ) { filter = album.id }
                        }
                    }
                    if (batchMode) {
                        Text(
                            text = "已选择 ${selectedIds.size} 张图片",
                            fontSize = 12.sp,
                            color = SignColors.Accent
                        )
                    }
                }
            }

            if (shownImages.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    if (state.images.isEmpty()) {
                        CxEmptyState(
                            title = "本地图库还是空的",
                            hint = "点击上方「系统相册导入」选择图片，导入后可以批量移入图集或删除。"
                        )
                    } else {
                        CxEmptyState(
                            title = "当前筛选条件下没有图片",
                            hint = "切换上方图集筛选查看其他图片。"
                        )
                    }
                }
            } else {
                items(shownImages, key = { it.id }) { image ->
                    val selected = image.id in selectedIds
                    GalleryImageCell(
                        path = store.fileOf(image).absolutePath,
                        selected = selected,
                        showCheck = batchMode || selected,
                        cloudUpload = cloudUploads[image.id],
                        showCloudBadge = account.phone.isNotBlank(),
                        onClick = {
                            if (batchMode) {
                                selectedIds = if (selected) selectedIds - image.id else selectedIds + image.id
                            } else {
                                previewImage = image
                            }
                        },
                        onLongClick = {
                            batchMode = true
                            selectedIds = selectedIds + image.id
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (batchMode) {
            GalleryBatchBar(
                selectedCount = selectedIds.size,
                hasTargetAlbum = selectedIds.isNotEmpty(),
                onMoveToAlbum = { showMoveDialog = true },
                onDelete = { if (selectedIds.isNotEmpty()) showBatchDeleteConfirm = true },
                onUploadCloud = {
                    startCloudUpload(state.images.filter { it.id in selectedIds })
                },
                uploadingCloud = cloudUploading
            )
        }
    }

    if (showCreateAlbum) {
        GalleryNameDialog(
            title = if (createAndMove) "新建图集并移入" else "新建图集",
            initial = "",
            confirmText = "创建",
            onDismiss = { showCreateAlbum = false; createAndMove = false },
            onConfirm = { name ->
                showCreateAlbum = false
                val move = createAndMove
                createAndMove = false
                scope.launch {
                    val album = store.createAlbum(name)
                    if (album == null) {
                        notice = "图集名称不能为空"
                        noticeTone = SignColors.Warning
                    } else {
                        if (move && selectedIds.isNotEmpty()) {
                            store.assignImages(selectedIds, album.id)
                            selectedIds = emptySet()
                            batchMode = false
                        }
                        notice = if (move) "已新建图集「${album.name}」并移入图片" else "已新建图集「${album.name}」"
                        noticeTone = SignColors.Success
                    }
                }
            }
        )
    }

    renameTarget?.let { album ->
        GalleryNameDialog(
            title = "重命名图集",
            initial = album.name,
            confirmText = "保存",
            onDismiss = { renameTarget = null },
            onConfirm = { name ->
                renameTarget = null
                scope.launch {
                    if (store.renameAlbum(album.id, name)) {
                        notice = "图集已重命名为「${name.trim()}」"
                        noticeTone = SignColors.Success
                    } else {
                        notice = "图集名称不能为空"
                        noticeTone = SignColors.Warning
                    }
                }
            }
        )
    }

    deleteTarget?.let { album ->
        DeleteAlbumDialog(
            album = album,
            imageCount = state.images.count { it.albumId == album.id },
            onDismiss = { deleteTarget = null },
            onConfirm = { deleteImages ->
                deleteTarget = null
                scope.launch {
                    store.deleteAlbum(album.id, deleteImages)
                    notice = if (deleteImages) {
                        "已删除图集「${album.name}」及其图片"
                    } else {
                        "已删除图集「${album.name}」，图片保留到未分类"
                    }
                    noticeTone = SignColors.Success
                }
            }
        )
    }

    if (showMoveDialog) {
        MoveToAlbumDialog(
            albums = state.albums,
            selectedCount = selectedIds.size,
            onDismiss = { showMoveDialog = false },
            onPick = { albumId ->
                showMoveDialog = false
                scope.launch {
                    store.assignImages(selectedIds, albumId)
                    selectedIds = emptySet()
                    batchMode = false
                    notice = if (albumId.isBlank()) "已将图片移出图集" else {
                        val name = state.albums.firstOrNull { it.id == albumId }?.name.orEmpty()
                        "已将图片移入图集「$name」"
                    }
                    noticeTone = SignColors.Success
                }
            },
            onCreateNew = {
                showMoveDialog = false
                createAndMove = true
                showCreateAlbum = true
            }
        )
    }

    if (showBatchDeleteConfirm) {
        GalleryConfirmDialog(
            title = "删除图片",
            message = "确定删除选中的 ${selectedIds.size} 张图片吗？图片文件会从本地图库中永久移除，无法恢复。",
            confirmText = "删除",
            danger = true,
            onDismiss = { showBatchDeleteConfirm = false },
            onConfirm = {
                showBatchDeleteConfirm = false
                val ids = selectedIds
                scope.launch {
                    store.deleteImages(ids)
                    selectedIds = emptySet()
                    batchMode = false
                    notice = "已删除 ${ids.size} 张图片"
                    noticeTone = SignColors.Success
                }
            }
        )
    }

    previewImage?.let { image ->
        val previewUploadState = cloudUploads[image.id]
        ImagePreviewDialog(
            image = image,
            path = store.fileOf(image).absolutePath,
            onDismiss = { previewImage = null },
            onDelete = {
                previewImage = null
                scope.launch {
                    store.deleteImages(setOf(image.id))
                    notice = "已删除图片"
                    noticeTone = SignColors.Success
                }
            },
            cloudUpload = previewUploadState,
            cloudUploading = cloudUploading,
            onUploadCloud = if (account.phone.isNotBlank() && !cloudUploading && previewUploadState?.isUsable != true) {
                { startCloudUpload(listOf(image)) }
            } else null
        )
    }
}

private fun importNoticeText(result: GalleryImportResult): String {
    val compressSuffix = if (result.compressed > 0) "（其中 ${result.compressed} 张超过 50KB 已自动压缩）" else ""
    return when {
        result.added == 0 && result.failed == 0 -> "未选择图片"
        result.failed == 0 -> "已从系统相册导入 ${result.added} 张图片$compressSuffix"
        result.added == 0 -> "导入失败：${result.failed} 张图片无法读取或无法压缩到 50KB 以内"
        else -> "已导入 ${result.added} 张$compressSuffix，另有 ${result.failed} 张失败"
    }
}

/** 图库网格里单张图片的云盘预上传状态角标文案。 */
private fun galleryCloudBadgeText(upload: GalleryCloudUpload?): String = when {
    upload == null -> "未上传"
    upload.isUsable -> "云盘已传"
    upload.status == GalleryCloudUpload.STATUS_INVALID -> "凭证失效"
    upload.status == GalleryCloudUpload.STATUS_BLOCKED -> "云盘受限"
    else -> "未上传"
}

private fun galleryCloudBadgeColor(upload: GalleryCloudUpload?): Color = when {
    upload == null -> Color.White.copy(alpha = 0.82f)
    upload.isUsable -> SignColors.Success
    upload.status == GalleryCloudUpload.STATUS_INVALID -> SignColors.Danger
    upload.status == GalleryCloudUpload.STATUS_BLOCKED -> SignColors.Warning
    else -> Color.White.copy(alpha = 0.82f)
}

private fun galleryCloudNoticeTone(result: GalleryCloudUploadManager.GalleryBatchUploadResult): Color = when {
    result.precheckError.isNotBlank() -> SignColors.Warning
    result.blockedCount > 0 || result.failedCount > 0 || result.riskPausedCount > 0 || result.skippedCount > 0 -> SignColors.Warning
    result.successCount > 0 || result.reusedCount > 0 -> SignColors.Success
    else -> SignColors.Warning
}

@Composable
private fun AlbumDetailScreen(
    album: LocalGalleryAlbum,
    state: LocalGalleryState,
    store: LocalGalleryStore,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val albumImages = remember(state.images, album.id) {
        state.images.filter { it.albumId == album.id }.sortedByDescending { it.addedAtMs }
    }
    var importing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeTone by remember { mutableStateOf<Color?>(null) }
    var batchMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var showRename by remember { mutableStateOf(false) }
    var showDeleteAlbum by remember { mutableStateOf(false) }
    var showDeleteImages by remember { mutableStateOf(false) }
    var previewImage by remember { mutableStateOf<LocalGalleryImage?>(null) }

    // 图集页同样加载当前账号的图库云盘映射，用于角标、自动预上传与批量上传
    val account by CxApp.instance.settings.state.collectAsState(initial = AccountState())
    var cloudUploads by remember { mutableStateOf<Map<String, GalleryCloudUpload>>(emptyMap()) }
    var cloudUploading by remember { mutableStateOf(false) }
    var cloudProgressDone by remember { mutableStateOf(0) }
    var cloudProgressTotal by remember { mutableStateOf(0) }
    var cloudReloadTick by remember { mutableStateOf(0) }
    LaunchedEffect(account.phone, state.images, cloudReloadTick) {
        cloudUploads = if (account.phone.isBlank()) {
            emptyMap()
        } else withContext(Dispatchers.IO) {
            runCatching { CxApp.instance.settings.getGalleryCloudUploads(account.phone) }.getOrDefault(emptyMap())
        }
    }

    fun startCloudUpload(images: List<LocalGalleryImage>, leadText: String? = null) {
        if (cloudUploading) return
        if (images.isEmpty()) {
            notice = leadText ?: "没有需要上传的图片"
            noticeTone = SignColors.Warning
            return
        }
        val acc = account.phone.trim()
        if (acc.isBlank()) {
            notice = listOfNotNull(leadText, "请先登录学习通账号后再上传云盘").joinToString("；")
            noticeTone = SignColors.Warning
            return
        }
        val targets = images.take(GalleryCloudUploadManager.MAX_BATCH_UPLOAD)
        val truncated = images.size > targets.size
        cloudUploading = true
        cloudProgressDone = 0
        cloudProgressTotal = targets.size
        fun progressNotice(done: Int, total: Int): String = buildString {
            if (!leadText.isNullOrBlank()) append(leadText).append('\n')
            append("正在逐张上传云盘（$done/$total），已自动限速防风控，请稍候...")
        }
        notice = progressNotice(0, targets.size)
        noticeTone = SignColors.Accent
        scope.launch {
            val client = CxApp.instance.accountClient(acc, account.cookiesJson)
            val result = runCatching {
                GalleryCloudUploadManager.uploadImages(
                    client = client,
                    accountKey = acc,
                    uid = account.uid,
                    galleryStore = store,
                    images = targets
                ) { p ->
                    cloudProgressDone = p.done
                    cloudProgressTotal = p.total
                    notice = progressNotice(p.done, p.total)
                }
            }.getOrElse { e ->
                GalleryCloudUploadManager.GalleryBatchUploadResult(
                    precheckError = e.message?.takeIf { it.isNotBlank() } ?: "云盘上传失败"
                )
            }
            cloudUploading = false
            cloudProgressDone = 0
            cloudProgressTotal = 0
            cloudReloadTick++
            val summary = GalleryCloudUploadManager.summarize(result, truncated)
            notice = if (!leadText.isNullOrBlank()) "$leadText\n$summary" else summary
            noticeTone = galleryCloudNoticeTone(result)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_IMPORT_IMAGES)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            notice = null
            val result = withContext(Dispatchers.IO) {
                store.importUris(context.contentResolver, uris, album.id)
            }
            importing = false
            val compressSuffix = if (result.compressed > 0) "（其中 ${result.compressed} 张超过 50KB 已自动压缩）" else ""
            val lead = if (result.failed == 0) {
                "已向图集「${album.name}」导入 ${result.added} 张图片$compressSuffix"
            } else {
                "已导入 ${result.added} 张$compressSuffix，${result.failed} 张失败"
            }
            notice = lead
            noticeTone = if (result.failed > 0) SignColors.Warning else SignColors.Success
            // 导入后自动预上传云盘
            if (result.importedImages.isNotEmpty()) {
                startCloudUpload(result.importedImages, lead)
            }
        }
    }

    LaunchedEffect(state.images) {
        val existing = state.images.map { it.id }.toSet()
        selectedIds = selectedIds.filter { it in existing }.toSet()
    }
    val albumPendingUploads = albumImages.filter { img -> cloudUploads[img.id]?.isUsable != true }
    val albumReadyCount = albumImages.count { img -> cloudUploads[img.id]?.isUsable == true }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CxColors.Background)
            .statusBarsPadding()
    ) {
        GalleryTopBar(
            title = album.name,
            onBack = onBack,
            actions = {
                IconButton(
                    onClick = { showRename = true },
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = "重命名图集", tint = CxColors.TextPrimary, modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = { showDeleteAlbum = true },
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "删除图集", tint = SignColors.Danger, modifier = Modifier.size(21.dp))
                }
            }
        )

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
                                imageVector = Icons.Filled.Collections,
                                contentDescription = null,
                                tint = SignColors.Accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = album.name,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (account.phone.isNotBlank()) {
                                    "${albumImages.size} 张图片 · 云盘已就绪 $albumReadyCount 张"
                                } else {
                                    "${albumImages.size} 张图片"
                                },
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
                            enabled = !importing && !cloudUploading,
                            icon = Icons.Filled.Add,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                        CxSecondaryButton(
                            text = if (batchMode) "退出批量" else "批量选择",
                            onClick = {
                                batchMode = !batchMode
                                if (!batchMode) selectedIds = emptySet()
                            },
                            enabled = albumImages.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CxSecondaryButton(
                            text = "重命名图集",
                            onClick = { showRename = true },
                            enabled = !cloudUploading,
                            modifier = Modifier.weight(1f),
                            minHeight = 38.dp
                        )
                        CxSecondaryButton(
                            text = "删除图集",
                            onClick = { showDeleteAlbum = true },
                            enabled = !cloudUploading,
                            contentColor = SignColors.Danger,
                            borderColor = SignColors.Danger.copy(alpha = 0.45f),
                            modifier = Modifier.weight(1f),
                            minHeight = 38.dp
                        )
                    }
                    if (account.phone.isNotBlank() && (albumPendingUploads.isNotEmpty() || cloudUploading)) {
                        Spacer(Modifier.height(8.dp))
                        CxSecondaryButton(
                            text = if (cloudUploading) {
                                "上传云盘（$cloudProgressDone/$cloudProgressTotal）..."
                            } else {
                                "上传本图集未上传图片到云盘（${albumPendingUploads.size} 张）"
                            },
                            onClick = { startCloudUpload(albumPendingUploads) },
                            loading = cloudUploading,
                            enabled = !cloudUploading && !importing,
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = 40.dp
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
                                text = "已选择 ${selectedIds.size} / ${albumImages.size} 张",
                                fontSize = 12.sp,
                                color = SignColors.Accent,
                                modifier = Modifier.weight(1f)
                            )
                            CxTextButton(
                                text = if (selectedIds.size == albumImages.size && albumImages.isNotEmpty()) "取消全选" else "全选",
                                onClick = {
                                    selectedIds = if (selectedIds.size == albumImages.size && albumImages.isNotEmpty()) {
                                        emptySet()
                                    } else {
                                        albumImages.map { it.id }.toSet()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            if (albumImages.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    CxCard(
                        modifier = Modifier.fillMaxWidth(),
                        padding = PaddingValues(20.dp),
                        background = CxColors.SurfaceAlt
                    ) {
                        Text(
                            text = "这个图集里还没有图片。\n点击上方「系统相册导入」，图片会直接进入当前图集。",
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = CxColors.TextSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                items(albumImages, key = { it.id }) { image ->
                    val selected = image.id in selectedIds
                    GalleryImageCell(
                        path = store.fileOf(image).absolutePath,
                        selected = selected,
                        showCheck = batchMode || selected,
                        cloudUpload = cloudUploads[image.id],
                        showCloudBadge = account.phone.isNotBlank(),
                        onClick = {
                            if (batchMode) {
                                selectedIds = if (selected) selectedIds - image.id else selectedIds + image.id
                            } else {
                                previewImage = image
                            }
                        },
                        onLongClick = {
                            batchMode = true
                            selectedIds = selectedIds + image.id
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
                        text = if (cloudUploading) "正在上传云盘 · 请勿退出图库" else "批量操作 · 已选 ${selectedIds.size} 张",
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
                            text = if (cloudUploading) "上传中..." else "上传云盘",
                            onClick = {
                                if (selectedIds.isNotEmpty()) {
                                    startCloudUpload(albumImages.filter { it.id in selectedIds })
                                }
                            },
                            loading = cloudUploading,
                            enabled = selectedIds.isNotEmpty() && !cloudUploading,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                        CxSecondaryButton(
                            text = "移出图集",
                            onClick = {
                                val ids = selectedIds
                                if (ids.isEmpty()) return@CxSecondaryButton
                                scope.launch {
                                    store.assignImages(ids, "")
                                    selectedIds = emptySet()
                                    batchMode = false
                                    notice = "已将 ${ids.size} 张图片移出图集"
                                    noticeTone = SignColors.Success
                                }
                            },
                            enabled = selectedIds.isNotEmpty() && !cloudUploading,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CxPrimaryButton(
                            text = "删除图片",
                            onClick = { if (selectedIds.isNotEmpty()) showDeleteImages = true },
                            enabled = selectedIds.isNotEmpty() && !cloudUploading,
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

    if (showRename) {
        GalleryNameDialog(
            title = "重命名图集",
            initial = album.name,
            confirmText = "保存",
            onDismiss = { showRename = false },
            onConfirm = { name ->
                showRename = false
                scope.launch {
                    if (!store.renameAlbum(album.id, name)) {
                        notice = "图集名称不能为空"
                        noticeTone = SignColors.Warning
                    }
                }
            }
        )
    }

    if (showDeleteAlbum) {
        DeleteAlbumDialog(
            album = album,
            imageCount = albumImages.size,
            onDismiss = { showDeleteAlbum = false },
            onConfirm = { deleteImages ->
                showDeleteAlbum = false
                scope.launch {
                    store.deleteAlbum(album.id, deleteImages)
                    onBack()
                }
            }
        )
    }

    if (showDeleteImages) {
        GalleryConfirmDialog(
            title = "删除图片",
            message = "确定删除选中的 ${selectedIds.size} 张图片吗？图片文件会从本地图库中永久移除，无法恢复。",
            confirmText = "删除",
            danger = true,
            onDismiss = { showDeleteImages = false },
            onConfirm = {
                showDeleteImages = false
                val ids = selectedIds
                scope.launch {
                    store.deleteImages(ids)
                    selectedIds = emptySet()
                    batchMode = false
                    notice = "已删除 ${ids.size} 张图片"
                    noticeTone = SignColors.Success
                }
            }
        )
    }

    previewImage?.let { image ->
        val previewUploadState = cloudUploads[image.id]
        ImagePreviewDialog(
            image = image,
            path = store.fileOf(image).absolutePath,
            onDismiss = { previewImage = null },
            onDelete = {
                previewImage = null
                scope.launch {
                    store.deleteImages(setOf(image.id))
                    notice = "已删除图片"
                    noticeTone = SignColors.Success
                }
            },
            cloudUpload = previewUploadState,
            cloudUploading = cloudUploading,
            onUploadCloud = if (account.phone.isNotBlank() && !cloudUploading && previewUploadState?.isUsable != true) {
                { startCloudUpload(listOf(image)) }
            } else null
        )
    }
}

@Composable
private fun GalleryTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {}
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
            text = title,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            color = CxColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        actions()
    }
}

@Composable
private fun GalleryFilterChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (selected) CxColors.AccentSoft else CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, if (selected) SignColors.Accent.copy(alpha = 0.6f) else CxColors.Border)
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) SignColors.Accent else CxColors.TextSecondary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryImageCell(
    path: String,
    selected: Boolean,
    showCheck: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    cloudUpload: GalleryCloudUpload? = null,
    showCloudBadge: Boolean = false
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(CxColors.SurfaceHigh)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) SignColors.Accent else CxColors.Border,
                shape = shape
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        contentAlignment = Alignment.Center
    ) {
        GalleryThumb(
            path = path,
            maxSize = 360,
            modifier = Modifier.fillMaxSize()
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(SignColors.Accent.copy(alpha = 0.16f))
            )
        }
        if (showCloudBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = galleryCloudBadgeText(cloudUpload),
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = galleryCloudBadgeColor(cloudUpload),
                    maxLines = 1
                )
            }
        }
        if (showCheck) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (selected) CxColors.Accent else Color.Black.copy(alpha = 0.46f))
                    .border(
                        1.5.dp,
                        if (selected) CxColors.Accent else Color.White.copy(alpha = 0.85f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "已选择",
                        tint = CxColors.OnAccent,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryBatchBar(
    selectedCount: Int,
    hasTargetAlbum: Boolean,
    onMoveToAlbum: () -> Unit,
    onDelete: () -> Unit,
    onUploadCloud: () -> Unit = {},
    uploadingCloud: Boolean = false
) {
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
                text = if (uploadingCloud) "正在上传云盘 · 请勿退出图库" else "批量操作 · 已选 $selectedCount 张",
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
                    text = if (uploadingCloud) "上传中..." else "上传云盘",
                    onClick = onUploadCloud,
                    loading = uploadingCloud,
                    enabled = hasTargetAlbum && !uploadingCloud,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
                CxSecondaryButton(
                    text = "移入图集",
                    onClick = onMoveToAlbum,
                    enabled = hasTargetAlbum && !uploadingCloud,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CxPrimaryButton(
                    text = "删除图片",
                    onClick = onDelete,
                    enabled = hasTargetAlbum && !uploadingCloud,
                    containerColor = SignColors.Danger,
                    contentColor = Color.White,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    }
}

/**
 * 图集卡片看板：支持长按自由拖动排序；拖动时根据与其他卡片中心的距离产生弹性碰撞排斥，
 * 其他卡片用 spring 动画平滑让位，松手后通过 onReorder 持久化新顺序。
 */
@Composable
private fun AlbumBoard(
    albums: List<LocalGalleryAlbum>,
    images: List<LocalGalleryImage>,
    pathOf: (LocalGalleryImage) -> String,
    onOpen: (LocalGalleryAlbum) -> Unit,
    onRename: (LocalGalleryAlbum) -> Unit,
    onDelete: (LocalGalleryAlbum) -> Unit,
    onReorder: (List<String>) -> Unit
) {
    val ordered = remember { mutableStateListOf<LocalGalleryAlbum>().apply { addAll(albums) } }
    val dragIdState = remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    val currentDragId by rememberUpdatedState(dragIdState.value)

    LaunchedEffect(albums) {
        if (currentDragId == null) {
            ordered.clear()
            ordered.addAll(albums)
        } else {
            val byId = albums.associateBy { it.id }
            val kept = ordered.mapNotNull { old -> byId[old.id] }
            val keptIds = kept.map { it.id }.toSet()
            val merged = kept + albums.filter { it.id !in keptIds }
            ordered.clear()
            ordered.addAll(merged)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val columns = 2
        val spacingPx = with(density) { 12.dp.toPx() }
        val widthPx = with(density) { maxWidth.toPx() }
        val cardWidthPx = ((widthPx - spacingPx * (columns - 1)) / columns).coerceAtLeast(1f)
        val cardHeightPx = with(density) { 150.dp.toPx() }
        val rows = ((ordered.size + columns - 1) / columns).coerceAtLeast(1)
        val boardHeightPx = rows * cardHeightPx + (rows - 1) * spacingPx
        val repulsionRadiusPx = with(density) { 190.dp.toPx() }
        val repulsionPushPx = with(density) { 38.dp.toPx() }

        fun slotX(index: Int): Float = (index % columns) * (cardWidthPx + spacingPx)
        fun slotY(index: Int): Float = (index / columns) * (cardHeightPx + spacingPx)

        val draggingIndex = ordered.indexOfFirst { it.id == dragIdState.value }
        val draggedCenter = if (draggingIndex >= 0) {
            Offset(
                slotX(draggingIndex) + cardWidthPx / 2f + dragOffset.x,
                slotY(draggingIndex) + cardHeightPx / 2f + dragOffset.y
            )
        } else null

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(with(density) { boardHeightPx.toDp() })
        ) {
            ordered.forEachIndexed { index, album ->
                key(album.id) {
                    val isDragging = album.id == dragIdState.value
                    val baseX = slotX(index)
                    val baseY = slotY(index)
                    var repulseX = 0f
                    var repulseY = 0f
                    if (!isDragging && draggedCenter != null) {
                        val cx = baseX + cardWidthPx / 2f
                        val cy = baseY + cardHeightPx / 2f
                        val dx = cx - draggedCenter.x
                        val dy = cy - draggedCenter.y
                        val dist = sqrt(dx * dx + dy * dy)
                        if (dist > 0.001f && dist < repulsionRadiusPx) {
                            val strength = (1f - dist / repulsionRadiusPx) * repulsionPushPx
                            repulseX = dx / dist * strength
                            repulseY = dy / dist * strength
                        }
                    }
                    val cover = images.lastOrNull { it.albumId == album.id }
                    val count = images.count { it.albumId == album.id }

                    AlbumBoardCard(
                        album = album,
                        coverPath = cover?.let(pathOf).orEmpty(),
                        imageCount = count,
                        baseX = baseX,
                        baseY = baseY,
                        repulseX = repulseX,
                        repulseY = repulseY,
                        isDragging = isDragging,
                        dragOffset = dragOffset,
                        cardWidthPx = cardWidthPx,
                        cardHeightPx = cardHeightPx,
                        onOpen = { onOpen(album) },
                        onRename = { onRename(album) },
                        onDelete = { onDelete(album) },
                        modifier = Modifier.pointerInput(album.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    dragIdState.value = album.id
                                    dragOffset = Offset.Zero
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragOffset += dragAmount
                                    val curIdx = ordered.indexOfFirst { it.id == album.id }
                                    if (curIdx < 0) return@detectDragGesturesAfterLongPress
                                    val center = Offset(
                                        slotX(curIdx) + cardWidthPx / 2f + dragOffset.x,
                                        slotY(curIdx) + cardHeightPx / 2f + dragOffset.y
                                    )
                                    var bestIdx = curIdx
                                    var bestDist = Float.MAX_VALUE
                                    for (i in ordered.indices) {
                                        val dx = slotX(i) + cardWidthPx / 2f - center.x
                                        val dy = slotY(i) + cardHeightPx / 2f - center.y
                                        val d = dx * dx + dy * dy
                                        if (d < bestDist) {
                                            bestDist = d
                                            bestIdx = i
                                        }
                                    }
                                    if (bestIdx != curIdx) {
                                        val item = ordered.removeAt(curIdx)
                                        ordered.add(bestIdx, item)
                                        dragOffset += Offset(
                                            slotX(curIdx) - slotX(bestIdx),
                                            slotY(curIdx) - slotY(bestIdx)
                                        )
                                    }
                                },
                                onDragEnd = {
                                    dragIdState.value = null
                                    dragOffset = Offset.Zero
                                    onReorder(ordered.map { it.id })
                                },
                                onDragCancel = {
                                    dragIdState.value = null
                                    dragOffset = Offset.Zero
                                    onReorder(ordered.map { it.id })
                                }
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumBoardCard(
    album: LocalGalleryAlbum,
    coverPath: String,
    imageCount: Int,
    baseX: Float,
    baseY: Float,
    repulseX: Float,
    repulseY: Float,
    isDragging: Boolean,
    dragOffset: Offset,
    cardWidthPx: Float,
    cardHeightPx: Float,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val settledX by animateFloatAsState(
        targetValue = baseX + repulseX,
        animationSpec = spring(
            dampingRatio = 0.58f,
            stiffness = 430f
        ),
        label = "album_settle_x"
    )
    val settledY by animateFloatAsState(
        targetValue = baseY + repulseY,
        animationSpec = spring(
            dampingRatio = 0.58f,
            stiffness = 430f
        ),
        label = "album_settle_y"
    )
    val scale by animateFloatAsState(
        targetValue = if (isDragging) 1.045f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 360f),
        label = "album_scale"
    )
    val x = if (isDragging) baseX + dragOffset.x else settledX
    val y = if (isDragging) baseY + dragOffset.y else settledY
    var menuOpen by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)

    CxCard(
        modifier = Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .size(
                width = with(density) { cardWidthPx.toDp() },
                height = with(density) { cardHeightPx.toDp() }
            )
            .zIndex(if (isDragging) 10f else 1f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.shape = shape
                clip = true
                shadowElevation = if (isDragging) with(density) { 16.dp.toPx() } else 0f
            }
            .then(modifier)
            .clickable(onClick = onOpen),
        padding = PaddingValues(9.dp),
        background = if (isDragging) CxColors.SurfaceHigh else CxColors.Surface,
        borderColor = if (isDragging) SignColors.Accent.copy(alpha = 0.8f) else CxColors.Border
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(CxColors.SurfaceHigh)
            ) {
                if (coverPath.isNotBlank()) {
                    GalleryThumb(
                        path = coverPath,
                        maxSize = 360,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Collections,
                        contentDescription = null,
                        tint = CxColors.TextTertiary,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(30.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.58f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "$imageCount 张",
                        fontSize = 10.sp,
                        color = Color.White,
                        fontWeight = FontWeight.Medium
                    )
                }
                Box(modifier = Modifier.align(Alignment.TopEnd)) {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "图集操作",
                            tint = Color.White,
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.36f))
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("重命名图集", fontSize = 13.sp) },
                            onClick = {
                                menuOpen = false
                                onRename()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "删除图集",
                                    fontSize = 13.sp,
                                    color = SignColors.Danger
                                )
                            },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = album.name,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            CxDotText(
                text = if (isDragging) "拖动中 · 松手排序" else "长按拖动",
                fontSize = 10.sp,
                color = if (isDragging) SignColors.Accent else CxColors.TextTertiary,
                chipFontSize = 10.sp
            )
        }
    }
}

@Composable
private fun GalleryThumb(
    path: String,
    maxSize: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path, maxSize) {
        value = if (path.isBlank()) null else withContext(Dispatchers.IO) {
            decodeGalleryBitmap(path, maxSize)?.asImageBitmap()
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = "图库图片",
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Filled.PhotoCamera,
                contentDescription = null,
                tint = CxColors.TextTertiary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

private fun decodeGalleryBitmap(path: String, maxSize: Int): Bitmap? {
    if (path.isBlank()) return null
    val file = java.io.File(path)
    if (!file.exists()) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val target = maxSize.coerceAtLeast(96)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > target * 2 && sample < 64) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)
    } catch (_: Throwable) {
        null
    }
}

@Composable
private fun MoveToAlbumDialog(
    albums: List<LocalGalleryAlbum>,
    selectedCount: Int,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onCreateNew: () -> Unit
) {
    CxCompactDialog(
        title = "移入图集",
        subtitle = "将选中的 $selectedCount 张图片移动到指定图集",
        icon = Icons.Filled.Collections,
        accent = SignColors.Accent,
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CxSecondaryButton(
                    text = "新建图集并移入",
                    onClick = onCreateNew,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            GalleryPickRow(text = "未分类（移出图集）", subtitle = "不归入任何图集") { onPick("") }
            albums.forEach { album ->
                GalleryPickRow(
                    text = album.name,
                    subtitle = "图集",
                    onClick = { onPick(album.id) }
                )
            }
        }
    }
}

@Composable
private fun GalleryPickRow(text: String, subtitle: String, onClick: () -> Unit) {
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
                    text = text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = CxColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary
                )
            }
            Icon(
                imageVector = Icons.Filled.Collections,
                contentDescription = null,
                tint = CxColors.TextTertiary,
                modifier = Modifier.size(17.dp)
            )
        }
    }
}

@Composable
private fun GalleryNameDialog(
    title: String,
    initial: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    CxCompactDialog(
        title = title,
        icon = if (title.contains("重命名")) Icons.Filled.Edit else Icons.Filled.CreateNewFolder,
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
                    text = confirmText,
                    onClick = { onConfirm(value.trim()) },
                    enabled = value.trim().isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        CxTextField(
            value = value,
            onValueChange = { if (it.length <= 30) value = it },
            label = "图集名称",
            placeholder = "例如：课堂拍照",
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun DeleteAlbumDialog(
    album: LocalGalleryAlbum,
    imageCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit
) {
    CxCompactDialog(
        title = "删除图集「${album.name}」",
        subtitle = if (imageCount > 0) "图集内有 $imageCount 张图片" else "确定删除这个空图集吗？",
        icon = Icons.Filled.DeleteOutline,
        accent = SignColors.Danger,
        onDismiss = onDismiss,
        footer = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (imageCount > 0) {
                    CxPrimaryButton(
                        text = "仅删除图集（保留图片）",
                        onClick = { onConfirm(false) },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp
                    )
                    CxSecondaryButton(
                        text = "同时删除图集内 $imageCount 张图片",
                        onClick = { onConfirm(true) },
                        contentColor = SignColors.Danger,
                        borderColor = SignColors.Danger.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp
                    )
                } else {
                    CxPrimaryButton(
                        text = "删除图集",
                        onClick = { onConfirm(false) },
                        containerColor = SignColors.Danger,
                        contentColor = Color(0xFF240808),
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp
                    )
                }
                CxSecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Text(
            text = if (imageCount > 0) {
                "可以选择仅删除图集（图片保留到未分类），或同时删除图集内的图片。"
            } else {
                "删除后不可恢复，图集内的图片不受影响。"
            },
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = CxColors.TextSecondary
        )
    }
}

@Composable
private fun GalleryConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    danger: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    CxCompactDialog(
        title = title,
        icon = if (danger) Icons.Filled.DeleteOutline else Icons.Filled.CheckCircle,
        accent = if (danger) SignColors.Danger else SignColors.Accent,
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
                    text = confirmText,
                    onClick = onConfirm,
                    containerColor = if (danger) SignColors.Danger else CxColors.Accent,
                    contentColor = if (danger) Color(0xFF240808) else CxColors.OnAccent,
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp
                )
            }
        }
    ) {
        Text(
            text = message,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = CxColors.TextSecondary
        )
    }
}

@Composable
private fun ImagePreviewDialog(
    image: LocalGalleryImage,
    path: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    cloudUpload: GalleryCloudUpload? = null,
    cloudUploading: Boolean = false,
    onUploadCloud: (() -> Unit)? = null
) {
    CxCompactDialog(
        title = "图片预览",
        subtitle = "本地图库图片 · ${image.fileName} · ${galleryCloudBadgeText(cloudUpload)}",
        icon = Icons.Filled.PhotoLibrary,
        accent = SignColors.Accent,
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CxSecondaryButton(
                    text = "删除图片",
                    onClick = onDelete,
                    contentColor = SignColors.Danger,
                    borderColor = SignColors.Danger.copy(alpha = 0.45f),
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
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            GalleryThumb(
                path = path,
                maxSize = 1200,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.86f)
            )
        }
        Spacer(Modifier.height(10.dp))
        if (cloudUpload?.isUsable == true) {
            Text(
                text = "已预上传云盘：签到选中此图将直接复用该凭证，不再重复上传占用云盘空间",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = SignColors.Success,
                modifier = Modifier.fillMaxWidth()
            )
        } else if (onUploadCloud != null) {
            CxSecondaryButton(
                text = when {
                    cloudUploading -> "上传云盘中..."
                    cloudUpload?.status == GalleryCloudUpload.STATUS_INVALID -> "凭证已失效，重新上传到云盘"
                    cloudUpload?.status == GalleryCloudUpload.STATUS_BLOCKED -> "云盘受限，重试上传到云盘"
                    else -> "上传到云盘（签到选中时直接复用）"
                },
                onClick = onUploadCloud,
                enabled = !cloudUploading,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 42.dp
            )
        }
    }
}

/**
 * 签到页图片选择弹窗：直接浏览应用本地图库并按图集筛选，点击任意图片即完成选择。
 */
@Composable
fun LocalGalleryPickerDialog(
    onPicked: (LocalGalleryImage) -> Unit,
    onDismiss: () -> Unit,
    onOpenSettings: (() -> Unit)? = null
) {
    val store = CxApp.instance.gallery
    val state by store.state.collectAsState(initial = LocalGalleryState())
    var filter by remember { mutableStateOf("all") }
    LaunchedEffect(state.albums, filter) {
        if (filter != "all" && filter != "unassigned" && state.albums.none { it.id == filter }) {
            filter = "all"
        }
    }
    val shownImages = remember(state.images, filter) {
        state.images
            .filter { img ->
                when (filter) {
                    "all" -> true
                    "unassigned" -> img.albumId.isBlank()
                    else -> img.albumId == filter
                }
            }
            .sortedByDescending { it.addedAtMs }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 28.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp),
                shape = RoundedCornerShape(24.dp),
                color = CxColors.Surface,
                border = BorderStroke(1.dp, CxColors.BorderStrong.copy(alpha = 0.72f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 14.dp, top = 16.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SignDialogHeader(
                            title = "从本地图库选择图片",
                            subtitle = "点击图片用于本次签到 · 共 ${state.images.size} 张",
                            accent = SignColors.Accent,
                            icon = Icons.Filled.PhotoLibrary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        CxDialogCloseButton(onClick = onDismiss)
                    }
                    CxHairline()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GalleryFilterChip("全部 (${state.images.size})", filter == "all") { filter = "all" }
                        GalleryFilterChip(
                            "未分类 (${state.images.count { it.albumId.isBlank() }})",
                            filter == "unassigned"
                        ) { filter = "unassigned" }
                        state.albums.forEach { album ->
                            GalleryFilterChip(
                                "${album.name} (${state.images.count { it.albumId == album.id }})",
                                filter == album.id
                            ) { filter = album.id }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (state.images.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(CxColors.AccentSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PhotoLibrary,
                                    contentDescription = null,
                                    tint = SignColors.Accent,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Text(
                                text = "本地图库还没有图片",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CxColors.TextPrimary
                            )
                            Text(
                                text = "签到选图需要先从软件本地图库中选择图片。\n" +
                                    "请点击下方按钮前往「设置 → 本地图库」，点击「系统相册导入」从手机相册导入照片；导入完成后回到签到页重新打开选图即可选择。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = CxColors.TextSecondary,
                                textAlign = TextAlign.Center
                            )
                            if (onOpenSettings != null) {
                                CxPrimaryButton(
                                    text = "去设置导入图片",
                                    onClick = onOpenSettings,
                                    icon = Icons.Filled.Settings,
                                    modifier = Modifier.fillMaxWidth(),
                                    minHeight = 44.dp
                                )
                            }
                        }
                    } else if (shownImages.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "当前图集没有图片，请切换其他图集。",
                                fontSize = 13.sp,
                                color = CxColors.TextSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 4.dp)
                        ) {
                            items(shownImages, key = { it.id }) { image ->
                                GalleryImageCell(
                                    path = store.fileOf(image).absolutePath,
                                    selected = false,
                                    showCheck = false,
                                    onClick = { onPicked(image) },
                                    onLongClick = { onPicked(image) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    }
                    CxHairline()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        CxSecondaryButton(
                            text = "取消",
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = 44.dp
                        )
                    }
                }
            }
        }
    }
}