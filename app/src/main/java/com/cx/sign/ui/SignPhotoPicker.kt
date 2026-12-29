package com.cx.sign.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import com.cx.sign.CxApp
import com.cx.sign.MainActivity
import com.cx.sign.data.LocalGalleryImage
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.PanUploadBlockedException
import com.cx.sign.network.RiskGuardPausedException
import com.cx.sign.network.SignException
import com.cx.sign.network.SignResult
import com.cx.sign.ui.theme.CxColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 本地图库选图结果：真正上传推迟到签到提交前现场执行，这里只携带本地路径与格式。 */
data class UploadedSignPhoto(
    val localPath: String,
    val fileType: String
)

/** 仅凭结果类型判断照片凭证是否可能失效（群聊提交接口不返回原始文案，失败统一落到 UNKNOWN / NEED_PHOTO）。 */
fun isPhotoCredentialInvalidResult(result: SignResult): Boolean =
    result == SignResult.UNKNOWN || result == SignResult.NEED_PHOTO ||
        result == SignResult.ENVIRONMENT_ERROR

sealed interface PhotoPickOutcome {
    data object Cancelled : PhotoPickOutcome
    data class Success(val photo: UploadedSignPhoto) : PhotoPickOutcome
    data class Failure(val message: String) : PhotoPickOutcome
}

/** 从软件内置本地图库中选择一张图片；取消或超时返回 null。 */
suspend fun pickLocalGalleryPhoto(): LocalGalleryImage? {
    val act = MainActivity.instance ?: return null
    return act.pickLocalGalleryImage()
}

/**
 * 新版签到照片选择：只从本地图库选图并返回本地路径，**不在选图阶段上传云盘**。
 * 真正的上传统一推迟到 preSign 之后、stuSignajax 之前现场执行（见 CxClient.uploadFreshSignPhoto），
 * 避免提前生成/复用旧 objectId 被新版服务端判定“签到环境异常”。
 */
suspend fun pickSignPhotoLocal(): PhotoPickOutcome {
    val act = MainActivity.instance ?: return PhotoPickOutcome.Failure("当前无法打开本地图库")
    val picked = pickLocalGalleryPhoto() ?: return PhotoPickOutcome.Cancelled
    return withContext(Dispatchers.IO) {
        try {
            val source = CxApp.instance.gallery.fileOf(picked)
            if (!source.exists() || source.length() <= 0L) {
                return@withContext PhotoPickOutcome.Failure("无法读取本地图库中的所选照片")
            }
            val type = signPhotoTypeFromPath(source.absolutePath, "jpg")
            PhotoPickOutcome.Success(
                UploadedSignPhoto(
                    localPath = source.absolutePath,
                    fileType = type
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PhotoPickOutcome.Failure(CxHttpClient.describeError(e))
        }
    }
}

/**
 * 签到提交前现场上传本地照片：生成扰动副本并走 v2/v1 云盘换取新 objectId。
 * 失败且调用方提供了历史保存凭证时回退旧凭证，尽量保留老账号/未实名账号的可用性。
 */
suspend fun uploadSignPhotoForSubmit(
    client: CxClient,
    uid: String,
    localPath: String,
    fallbackObjectId: String = ""
): String {
    val fallback = fallbackObjectId.trim()
    val file = File(localPath)
    if (!file.exists() || file.length() <= 0L) {
        if (fallback.isNotBlank()) return fallback
        throw SignException(SignResult.NEED_PHOTO, "本地照片不存在，请重新从本地图库选择照片")
    }
    return try {
        client.uploadFreshSignPhoto(uid.toLongOrNull() ?: 0L, file)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RiskGuardPausedException) {
        throw e
    } catch (e: PanUploadBlockedException) {
        if (fallback.isNotBlank()) fallback else throw e
    } catch (e: SignException) {
        if (fallback.isNotBlank()) fallback else throw e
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