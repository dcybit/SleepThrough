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
import com.cx.sign.data.GalleryCloudUpload
import com.cx.sign.data.LocalGalleryImage
import com.cx.sign.data.PhotoUploadCoordinator
import com.cx.sign.data.sha256Hex
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.PanUploadBlockedException
import com.cx.sign.ui.theme.CxColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** 一次“从相册选图并上传云盘”的结果，同时保留本地预览图路径。 */
data class UploadedSignPhoto(
    val objectId: String,
    val localPath: String,
    val fileName: String,
    val fileType: String,
    /** true 表示云盘上传受限，本次直接复用了设置里已保存的照片凭证 */
    val reusedSaved: Boolean = false,
    /** true 表示本次所选原图此前已上传过，直接复用本地缓存 objectId，未再占用云盘 */
    val reusedCache: Boolean = false,
    /** 原图（本地图库文件）的 SHA-256，缓存的键之一；命中缓存/新上传成功时都会填充，用于缓存失效后重传更新 */
    val sourceHash: String = "",
    /** 上传凭证所属账号（phone / uid），缓存的键之一 */
    val cacheAccount: String = "",
    /** 本次选中的本地图库原图（仅选图入口填充），缓存 objectId 失效时可直接重新读取原图重传 */
    val galleryImage: LocalGalleryImage? = null
)

/** 判断签到接口返回的错误文案是否属于“照片凭证（objectId）失效/不可用”类错误。 */
fun isPhotoCredentialInvalidMessage(text: String): Boolean {
    val t = text.trim()
    if (t.isEmpty()) return false
    return t.contains("照片") || t.contains("图片") ||
        t.contains("objectId", ignoreCase = true) || t.contains("object", ignoreCase = true)
}

/** 仅凭结果类型判断照片凭证是否可能失效（群聊提交接口不返回原始文案，失败统一落到 UNKNOWN / NEED_PHOTO）。 */
fun isPhotoCredentialInvalidResult(result: com.cx.sign.network.SignResult): Boolean =
    result == com.cx.sign.network.SignResult.UNKNOWN || result == com.cx.sign.network.SignResult.NEED_PHOTO

sealed interface PhotoPickOutcome {
    data object Cancelled : PhotoPickOutcome
    data class Success(val photo: UploadedSignPhoto) : PhotoPickOutcome
    data class Failure(val message: String) : PhotoPickOutcome
}

/**
 * 从软件内置本地图库中选择一张图片；取消或超时返回 null。
 */
suspend fun pickLocalGalleryPhoto(): LocalGalleryImage? {
    val act = MainActivity.instance ?: return null
    return act.pickLocalGalleryImage()
}

/**
 * 从本地图库选择照片：复制并压缩到应用私有目录（用于各设置页/弹窗预览），再上传学习通云盘换取 objectId。
 * 可被多个入口复用（自动签到全局/时间段设置、群签弹窗、群活动卡片）。
 * 优化：
 * 1) 以本地图库原图 SHA-256 + 账号为键缓存成功上传的 objectId，相同照片再次选择时直接复用，不重复占用云盘；
 * 2) 命中缓存且本地预览仍在时完全不拷贝、不压缩、不上传；
 * 3) 云盘因账号未实名拒绝上传、且调用方提供了已保存的照片凭证时，直接复用已保存凭证而不阻塞本次签到。
 */
suspend fun pickAndUploadSignPhoto(
    client: CxClient,
    uid: String,
    prefix: String,
    accountKey: String = "",
    fallbackObjectId: String = "",
    fallbackLocalPath: String = ""
): PhotoPickOutcome {
    val act = MainActivity.instance ?: return PhotoPickOutcome.Failure("当前无法打开本地图库")
    val picked = pickLocalGalleryPhoto() ?: return PhotoPickOutcome.Cancelled
    val cacheAccount = accountKey.trim().ifBlank { uid.trim() }
    return PhotoUploadCoordinator.withAccountLock(cacheAccount) {
        pickAndUploadSignPhotoLocked(client, uid, picked, cacheAccount, fallbackObjectId, fallbackLocalPath)
    }
}

private suspend fun pickAndUploadSignPhotoLocked(
    client: CxClient,
    uid: String,
    picked: LocalGalleryImage,
    cacheAccount: String,
    fallbackObjectId: String,
    fallbackLocalPath: String
): PhotoPickOutcome = withContext(Dispatchers.IO) {
        try {
            val source = CxApp.instance.gallery.fileOf(picked)
            val sourceHash = runCatching { sha256File(source) }.getOrNull().orEmpty()
            val settingsStore = CxApp.instance.settings
            // 方案A：优先查「图库图片预上传映射」（accountKey + imageId），命中同 hash 的有效 objectId 直接复用，
            // 不再拷贝、不再压缩、不再联网上传，也不占用新云盘空间（预览直接用图库原图路径）。
            val rawGalleryMapping = if (sourceHash.isNotBlank()) {
                runCatching { settingsStore.getGalleryCloudUpload(cacheAccount, picked.id) }.getOrNull()
            } else null
            val galleryHit = rawGalleryMapping?.takeIf {
                it.isUsable && it.sourceHash == sourceHash && source.exists() && source.length() > 0L
            }
            if (galleryHit != null) {
                runCatching {
                    settingsStore.putCachedPhotoUpload(cacheAccount, sourceHash, galleryHit.objectId, source.absolutePath)
                }
                val directType = signPhotoTypeFromPath(source.absolutePath, "jpg")
                return@withContext PhotoPickOutcome.Success(
                    UploadedSignPhoto(
                        objectId = galleryHit.objectId,
                        localPath = source.absolutePath,
                        fileName = source.name.ifBlank { "gallery_photo.$directType" },
                        fileType = directType,
                        reusedCache = true,
                        sourceHash = sourceHash,
                        cacheAccount = cacheAccount,
                        galleryImage = picked
                    )
                )
            }
            // 映射已明确标记失效（同 hash）时，不再信任按 hash 的旧缓存，直接清理残留缓存并重新上传换新凭证
            val mappingMarkedInvalid = rawGalleryMapping != null &&
                rawGalleryMapping.status == GalleryCloudUpload.STATUS_INVALID &&
                (rawGalleryMapping.sourceHash.isBlank() || rawGalleryMapping.sourceHash == sourceHash)
            if (mappingMarkedInvalid) {
                val staleOid = rawGalleryMapping?.objectId.orEmpty()
                if (sourceHash.isNotBlank()) {
                    runCatching { settingsStore.removeCachedPhotoUpload(cacheAccount, sourceHash, staleOid) }
                }
                if (staleOid.isNotBlank()) {
                    runCatching { settingsStore.removeCachedPhotoUploadByObjectId(cacheAccount, staleOid) }
                }
            }
            val cachedHit = if (sourceHash.isNotBlank() && !mappingMarkedInvalid) {
                runCatching { settingsStore.getCachedPhotoUpload(cacheAccount, sourceHash) }.getOrNull()
            } else null
            if (cachedHit != null) {
                var localPath = cachedHit.localPath.takeIf { it.isNotBlank() && File(it).exists() }
                if (localPath == null) {
                    // 缓存 objectId 仍在，仅补齐本地预览路径（直接使用图库原图，不再复制到 sign_photos），不需要重新上传云盘
                    localPath = source.absolutePath.takeIf { File(it).exists() && File(it).length() > 0L }
                    if (localPath != null) {
                        runCatching {
                            settingsStore.putCachedPhotoUpload(cacheAccount, sourceHash, cachedHit.objectId, localPath)
                        }
                    }
                }
                if (localPath != null) {
                    // 旧缓存（按 hash）命中后回填图库映射，后续选这张图直接走 imageId 映射
                    if (sourceHash.isNotBlank()) {
                        val now = System.currentTimeMillis()
                        runCatching {
                            settingsStore.putGalleryCloudUpload(
                                GalleryCloudUpload(
                                    accountKey = cacheAccount,
                                    imageId = picked.id,
                                    sourceHash = sourceHash,
                                    objectId = cachedHit.objectId,
                                    status = GalleryCloudUpload.STATUS_OK,
                                    uploadedAtMs = now,
                                    lastCheckedAtMs = now,
                                    uploadedBytes = source.length(),
                                    message = ""
                                )
                            )
                        }
                    }
                    val cachedType = signPhotoTypeFromPath(localPath, "jpg")
                    return@withContext PhotoPickOutcome.Success(
                        UploadedSignPhoto(
                            objectId = cachedHit.objectId,
                            localPath = localPath,
                            fileName = File(localPath).name.ifBlank { "sign_photo.$cachedType" },
                            fileType = cachedType,
                            reusedCache = true,
                            sourceHash = sourceHash,
                            cacheAccount = cacheAccount,
                            galleryImage = picked
                        )
                    )
                }
            }
            // 缓存未命中才需要联网上传；命中缓存可在离线时直接复用。
            // 图库图片已保证 <50KB 且已压缩过，直接上传图库原图，不再复制/二次压缩到 sign_photos，
            // 这样自动配置的 photoLocalPath 始终指向图库原路径，运行时可直接关联预上传映射（方案A）。
            if (!source.exists() || source.length() <= 0L) {
                return@withContext PhotoPickOutcome.Failure("无法读取本地图库中的所选照片")
            }
            if (!CxHttpClient.isNetworkAvailable()) {
                return@withContext PhotoPickOutcome.Failure("设备当前没有可用网络（Wi-Fi / 移动数据未连接），无法上传照片，请连上网络后重试")
            }
            val file = source
            val pan = client.getPanToken()
            val puid = pan.puid.ifBlank { uid }
            val savedId = fallbackObjectId.trim()
            val objectId = try {
                client.uploadToPan(pan, puid, file, "gallery_${picked.id.take(12)}.${file.extension.ifBlank { "jpg" }}")
            } catch (e: PanUploadBlockedException) {
                if (sourceHash.isNotBlank()) {
                    runCatching {
                        settingsStore.markGalleryCloudUploadBlocked(
                            cacheAccount, picked.id, sourceHash, e.message?.takeIf { it.isNotBlank() } ?: "学习通云盘上传受限"
                        )
                    }
                }
                if (savedId.isBlank()) throw e
                val savedPath = fallbackLocalPath.trim()
                val previewPath = savedPath.takeIf { it.isNotBlank() && File(it).exists() } ?: file.absolutePath
                val fbType = signPhotoTypeFromPath(previewPath, "jpg")
                return@withContext PhotoPickOutcome.Success(
                    UploadedSignPhoto(
                        objectId = savedId,
                        localPath = previewPath,
                        fileName = File(previewPath).name.ifBlank { "sign_photo.$fbType" },
                        fileType = fbType,
                        reusedSaved = true,
                        sourceHash = sourceHash,
                        cacheAccount = cacheAccount,
                        galleryImage = picked
                    )
                )
            }
            if (objectId.isBlank()) {
                return@withContext PhotoPickOutcome.Failure("云盘未返回照片 objectId")
            }
            if (sourceHash.isNotBlank()) {
                runCatching {
                    settingsStore.putCachedPhotoUpload(cacheAccount, sourceHash, objectId, file.absolutePath)
                }
                val now = System.currentTimeMillis()
                runCatching {
                    settingsStore.putGalleryCloudUpload(
                        GalleryCloudUpload(
                            accountKey = cacheAccount,
                            imageId = picked.id,
                            sourceHash = sourceHash,
                            objectId = objectId,
                            status = GalleryCloudUpload.STATUS_OK,
                            uploadedAtMs = now,
                            lastCheckedAtMs = now,
                            uploadedBytes = file.length(),
                            message = ""
                        )
                    )
                }
            }
            val type = if (file.extension.equals("png", true)) "png" else "jpg"
            PhotoPickOutcome.Success(
                UploadedSignPhoto(
                    objectId = objectId,
                    localPath = file.absolutePath,
                    fileName = file.name,
                    fileType = type,
                    sourceHash = sourceHash,
                    cacheAccount = cacheAccount,
                    galleryImage = picked
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = if (!CxHttpClient.isNetworkAvailable()) {
                "设备当前没有可用网络（Wi-Fi / 移动数据未连接），无法上传照片，请连上网络后重试"
            } else {
                CxHttpClient.describeError(e)
            }
            PhotoPickOutcome.Failure(reason)
        }
    }

/**
 * 缓存 objectId 失效后的兜底重传：用本地已有的照片文件重新上传云盘，换回新 objectId 并刷新上传凭证缓存。
 *
 * 与 [pickAndUploadSignPhoto] 的区别：不再从图库选图、不重新压缩，直接复用已选照片的本地文件；
 * 重传前按 objectId 清掉该账号下已失效的缓存条目（避免后续又从缓存拿到同一个失效 objectId）。
 * 云盘因未实名拒绝上传时，若提供了 fallback 凭证则回退为已保存凭证，不阻塞本次签到。
 */
suspend fun reuploadStoredSignPhoto(
    client: CxClient,
    uid: String,
    cacheAccount: String,
    sourceFile: File,
    oldObjectId: String = "",
    sourceHash: String = "",
    fallbackObjectId: String = "",
    fallbackLocalPath: String = ""
): UploadedSignPhoto {
    val account = cacheAccount.trim().ifBlank { uid.trim() }
    return PhotoUploadCoordinator.withAccountLock(account) {
        reuploadStoredSignPhotoLocked(
            client, uid, account, sourceFile, oldObjectId, sourceHash, fallbackObjectId, fallbackLocalPath
        )
    }
}

private suspend fun reuploadStoredSignPhotoLocked(
    client: CxClient,
    uid: String,
    account: String,
    sourceFile: File,
    oldObjectId: String,
    sourceHash: String,
    fallbackObjectId: String,
    fallbackLocalPath: String
): UploadedSignPhoto = withContext(Dispatchers.IO) {
    val settingsStore = CxApp.instance.settings
    // 拿到账号锁后先看是否已有其它入口刚完成重传/复用：避免并发时再上传一份。
    if (sourceHash.isNotBlank()) {
        val existing = runCatching { settingsStore.getCachedPhotoUpload(account, sourceHash) }.getOrNull()
        if (existing != null && existing.objectId.isNotBlank() && existing.objectId != oldObjectId) {
            val localPath = existing.localPath.takeIf { it.isNotBlank() && File(it).exists() }
                ?: sourceFile.absolutePath
            if (sourceFile.exists() && sourceFile.length() > 0L) {
                val type = signPhotoTypeFromPath(localPath, "jpg")
                return@withContext UploadedSignPhoto(
                    objectId = existing.objectId,
                    localPath = localPath,
                    fileName = File(localPath).name.ifBlank { "sign_photo.$type" },
                    fileType = type,
                    reusedCache = true,
                    sourceHash = sourceHash,
                    cacheAccount = account
                )
            }
        }
    }
    if (oldObjectId.isNotBlank()) {
        runCatching { settingsStore.removeCachedPhotoUploadByObjectId(account, oldObjectId) }
        if (sourceHash.isNotBlank()) {
            runCatching { settingsStore.removeCachedPhotoUpload(account, sourceHash, oldObjectId) }
        }
        // 图库映射里指向这个失效 objectId 的条目一并标记失效（重传成功后会在下面刷新为新凭证）
        runCatching { settingsStore.markGalleryCloudUploadsInvalidByObjectId(account, oldObjectId, "照片凭证已失效，已重新上传") }
    }
    if (!sourceFile.exists() || sourceFile.length() <= 0L) {
        throw IOException("本地照片文件已不存在，请重新从图库选择照片")
    }
    if (!CxHttpClient.isNetworkAvailable()) {
        throw IOException("设备当前没有可用网络（Wi-Fi / 移动数据未连接），无法重新上传照片")
    }
    val pan = client.getPanToken()
    val puid = pan.puid.ifBlank { uid }
    val savedId = fallbackObjectId.trim()
    val type = signPhotoTypeFromPath(sourceFile.name, "jpg")
    val objectId = try {
        client.uploadToPan(pan, puid, sourceFile, sourceFile.name)
    } catch (e: PanUploadBlockedException) {
        if (savedId.isBlank()) throw e
        val savedPath = fallbackLocalPath.trim()
        val previewPath = savedPath.takeIf { it.isNotBlank() && File(it).exists() } ?: sourceFile.absolutePath
        val fbType = signPhotoTypeFromPath(previewPath, type)
        return@withContext UploadedSignPhoto(
            objectId = savedId,
            localPath = previewPath,
            fileName = File(previewPath).name.ifBlank { "sign_photo.$fbType" },
            fileType = fbType,
            reusedSaved = true,
            sourceHash = sourceHash,
            cacheAccount = account
        )
    }
    if (objectId.isBlank()) throw IOException("云盘未返回照片 objectId")
    if (sourceHash.isNotBlank()) {
        runCatching { settingsStore.putCachedPhotoUpload(account, sourceHash, objectId, sourceFile.absolutePath) }
    }
    // 失效兜底重传成功：把图库预上传映射刷新为新 objectId，保证之后选图仍可直接复用新凭证
    runCatching {
        settingsStore.refreshGalleryCloudUploadsAfterReupload(
            accountKey = account,
            oldObjectId = oldObjectId,
            newObjectId = objectId,
            sourceHash = sourceHash,
            uploadedBytes = sourceFile.length()
        )
    }
    UploadedSignPhoto(
        objectId = objectId,
        localPath = sourceFile.absolutePath,
        fileName = sourceFile.name,
        fileType = type,
        sourceHash = sourceHash,
        cacheAccount = account
    )
}

/**
 * 设置页场景：直接使用图库原图重新上传云盘（图库图已 <50KB），不再复制到 sign_photos 产生重复副本。
 */
@Suppress("UNUSED_PARAMETER")
suspend fun reuploadFromGallerySignPhoto(
    client: CxClient,
    uid: String,
    prefix: String,
    cacheAccount: String,
    picked: LocalGalleryImage,
    oldObjectId: String = "",
    sourceHash: String = "",
    fallbackObjectId: String = "",
    fallbackLocalPath: String = ""
): UploadedSignPhoto {
    val file = CxApp.instance.gallery.fileOf(picked)
    if (!file.exists() || file.length() <= 0L) throw IOException("无法读取本地图库中的所选照片")
    return reuploadStoredSignPhoto(
        client, uid, cacheAccount, file,
        oldObjectId = oldObjectId,
        sourceHash = sourceHash,
        fallbackObjectId = fallbackObjectId,
        fallbackLocalPath = fallbackLocalPath
    )
}

/** 计算本地文件 SHA-256（十六进制），用于照片上传凭证去重。 */
internal fun sha256File(file: File): String = sha256Hex(file)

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