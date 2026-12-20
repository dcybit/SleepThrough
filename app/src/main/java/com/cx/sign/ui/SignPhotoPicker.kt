package com.cx.sign.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cx.sign.MainActivity
import com.cx.sign.network.CxClient
import com.cx.sign.ui.theme.CxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** 一次“从相册选图并上传云盘”的结果，同时保留本地预览图路径。 */
data class UploadedSignPhoto(
    val objectId: String,
    val localPath: String,
    val fileName: String,
    val fileType: String
)

sealed interface PhotoPickOutcome {
    data object Cancelled : PhotoPickOutcome
    data class Success(val photo: UploadedSignPhoto) : PhotoPickOutcome
    data class Failure(val message: String) : PhotoPickOutcome
}

/**
 * 打开系统相册选择一张图片并等待返回的 Uri。
 * 用户取消选择时返回 null（MainActivity 回调会把 photoPicked 置 true）。
 */
suspend fun pickImageFromAlbum(): Uri? {
    val act = MainActivity.instance ?: return null
    act.openPhotoPicker()
    var waited = 0
    while (!act.photoPicked && waited < 300) {
        delay(200)
        waited++
    }
    if (!act.photoPicked) {
        act.photoPicked = false
        act.photoResultUri = null
        return null
    }
    val uri = act.photoResultUri
    act.photoPicked = false
    act.photoResultUri = null
    return uri
}

/**
 * 提前从相册选择照片：复制到应用私有目录（用于各设置页/弹窗预览），再上传学习通云盘换取 objectId。
 * 可被多个入口复用（自动签到全局/时间段设置、群签弹窗、群活动卡片）。
 */
suspend fun pickAndUploadSignPhoto(
    client: CxClient,
    uid: String,
    prefix: String
): PhotoPickOutcome {
    val act = MainActivity.instance ?: return PhotoPickOutcome.Failure("当前无法打开相册")
    val uri = pickImageFromAlbum() ?: return PhotoPickOutcome.Cancelled
    return withContext(Dispatchers.IO) {
        var copied: File? = null
        try {
            val file = copyUriToSignPhotoDir(act, uri, prefix)
                ?: return@withContext PhotoPickOutcome.Failure("无法读取所选照片")
            copied = file
            val pan = client.getPanToken()
            val puid = pan.puid.ifBlank { uid }
            val objectId = client.uploadToPan(pan, puid, file, file.name)
            if (objectId.isBlank()) {
                return@withContext PhotoPickOutcome.Failure("云盘未返回照片 objectId")
            }
            val type = if (file.extension.equals("png", true)) "png" else "jpg"
            PhotoPickOutcome.Success(
                UploadedSignPhoto(
                    objectId = objectId,
                    localPath = file.absolutePath,
                    fileName = file.name,
                    fileType = type
                )
            )
        } catch (e: Exception) {
            runCatching { copied?.delete() }
            PhotoPickOutcome.Failure(e.message ?: "照片上传失败")
        }
    }
}

private fun copyUriToSignPhotoDir(ctx: Context, uri: Uri, prefix: String): File? {
    val dir = File(ctx.filesDir, "sign_photos").apply { mkdirs() }
    val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()
    val ext = if (mime == "image/png") "png" else "jpg"
    val safePrefix = prefix.ifBlank { "photo" }
    val file = File(dir, "${safePrefix}_${System.currentTimeMillis()}.$ext")
    ctx.contentResolver.openInputStream(uri)?.use { input ->
        file.outputStream().use { output -> input.copyTo(output) }
    } ?: return null
    return if (file.length() > 0) file else {
        runCatching { file.delete() }
        null
    }
}

/** 从本地预览图路径推断照片类型（png / jpg），供群签 photoResult 使用。 */
fun signPhotoTypeFromPath(path: String, fallback: String = "jpg"): String {
    val ext = path.substringAfterLast('.', "").lowercase()
    return if (ext == "png") "png" else fallback
}

fun decodeSampledBitmap(path: String, maxSize: Int): Bitmap? {
    if (path.isBlank()) return null
    val file = File(path)
    if (!file.exists()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxSize && bounds.outHeight / (sample * 2) >= maxSize) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return runCatching { BitmapFactory.decodeFile(path, opts) }.getOrNull()
}

/** 已选照片缩略图（读取本地预览图，加载失败时显示占位相机图标）。 */
@Composable
fun SignPhotoThumb(
    localPath: String,
    size: Dp = 72.dp,
    corner: Dp = 12.dp,
    modifier: Modifier = Modifier
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, localPath, size) {
        value = if (localPath.isBlank()) null else withContext(Dispatchers.IO) {
            decodeSampledBitmap(localPath, (size.value * 3).toInt().coerceAtLeast(160))?.asImageBitmap()
        }
    }
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(CxColors.SurfaceHigh)
            .border(1.dp, CxColors.Border, shape),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = "已选照片",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Filled.PhotoCamera,
                contentDescription = null,
                tint = CxColors.TextTertiary,
                modifier = Modifier.size(size / 2.6f)
            )
        }
    }
}