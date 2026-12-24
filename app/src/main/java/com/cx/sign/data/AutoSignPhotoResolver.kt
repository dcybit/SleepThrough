package com.cx.sign.data

import com.cx.sign.CxApp
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.DeviceRiskGuard
import com.cx.sign.network.PanUploadBlockedException
import com.cx.sign.network.RequestPacer
import com.cx.sign.network.SignResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** 自动签到运行时要解析照片的三种拍照签到类型。 */
internal enum class AutoSignPhotoKind { COURSE, SIGN_OUT, GROUP }

internal data class AutoSignPhotoRef(
    val objectId: String,
    val localPath: String
)

/** 自动签到配置中“本时间段生效的照片”：优先级与 AutoSignConfig 的展示/运行取值方法保持一致。 */
internal fun AutoSignConfig.photoRefFor(kind: AutoSignPhotoKind, slot: AutoSignSlot?): AutoSignPhotoRef = when (kind) {
    AutoSignPhotoKind.COURSE -> AutoSignPhotoRef(coursePhotoFor(slot), coursePhotoPathFor(slot))
    AutoSignPhotoKind.SIGN_OUT -> AutoSignPhotoRef(signOutPhotoFor(slot), signOutPhotoPathFor(slot))
    AutoSignPhotoKind.GROUP -> AutoSignPhotoRef(groupPhotoFor(slot), groupPhotoPathFor(slot))
}

private fun CourseSignSettings.withPhoto(objectId: String, localPath: String): CourseSignSettings = copy(
    photoObjectId = objectId,
    photoLocalPath = if (photoLocalPath.isBlank() && localPath.isNotBlank()) localPath else photoLocalPath
)

private fun SignOutPolicy.withPhoto(objectId: String, localPath: String): SignOutPolicy = copy(
    photoObjectId = objectId,
    photoLocalPath = if (photoLocalPath.isBlank() && localPath.isNotBlank()) localPath else photoLocalPath
)

private fun GroupSignSettings.withPhoto(objectId: String, localPath: String): GroupSignSettings = copy(
    photoObjectId = objectId,
    photoLocalPath = if (photoLocalPath.isBlank() && localPath.isNotBlank()) localPath else photoLocalPath
)

/**
 * 仅更新指定时间段实际生效的那一处照片字段（独立设置优先，否则默认设置），
 * 保持与 [AutoSignConfig.photoRefFor] 的继承规则完全一致，避免改错字段。
 */
internal fun AutoSignConfig.withPhotoObjectId(
    kind: AutoSignPhotoKind,
    slotId: String?,
    objectId: String,
    localPath: String = ""
): AutoSignConfig {
    val targetSlot = slotId?.takeIf { it.isNotBlank() }?.let { id -> slots.firstOrNull { it.id == id } }
    fun updateSlot(transform: (AutoSignSlot) -> AutoSignSlot): AutoSignConfig =
        if (targetSlot == null) this else copy(slots = slots.map { if (it.id == targetSlot.id) transform(it) else it })

    return when (kind) {
        AutoSignPhotoKind.COURSE -> {
            val cs = targetSlot?.courseSettings
            if (cs != null && cs.hasPhoto) {
                updateSlot { it.copy(courseSettings = it.courseSettings?.withPhoto(objectId, localPath)) }
            } else {
                copy(defaultCourse = defaultCourse.withPhoto(objectId, localPath))
            }
        }

        AutoSignPhotoKind.SIGN_OUT -> {
            val cs = targetSlot?.courseSettings
            // 签退照片取值：signOutPolicyFor(slot) = 本时间段独立课程设置里的签退策略，或默认课程设置的签退策略；
            // 该策略无照片时回退 coursePhotoFor(slot)（本时间段独立课程照片 > 默认课程照片）。
            val sp = cs?.signOutPolicy ?: defaultCourse.signOutPolicy
            when {
                sp.hasPhoto ->
                    if (cs != null) {
                        updateSlot { it.copy(courseSettings = it.courseSettings?.copy(signOutPolicy = sp.withPhoto(objectId, localPath))) }
                    } else {
                        copy(defaultCourse = defaultCourse.copy(signOutPolicy = defaultCourse.signOutPolicy.withPhoto(objectId, localPath)))
                    }

                cs != null && cs.hasPhoto ->
                    updateSlot { it.copy(courseSettings = it.courseSettings?.withPhoto(objectId, localPath)) }

                else ->
                    copy(defaultCourse = defaultCourse.withPhoto(objectId, localPath))
            }
        }

        AutoSignPhotoKind.GROUP -> {
            val gs = targetSlot?.groupSettings
            if (gs != null && gs.hasPhoto) {
                updateSlot { it.copy(groupSettings = it.groupSettings?.withPhoto(objectId, localPath)) }
            } else {
                copy(defaultGroup = defaultGroup.withPhoto(objectId, localPath))
            }
        }
    }
}

/**
 * 自动签到运行时的照片解析结果。
 *
 * @param configuredObjectId 自动配置里保存的 objectId 快照
 * @param objectId 本次运行实际应使用的 objectId（命中图库预上传映射时为映射里的最新值）
 * @param localPath 可用的本地预览/重传源文件路径
 * @param galleryImage 关联到的图库图片（若配置路径/映射能对应上）
 * @param sourceFile 失效兜底重传时使用的本地图片文件
 * @param sourceHash 本地图片内容 SHA-256
 * @param mapping 命中的或用于诊断的云盘映射
 * @param mappingInvalid 映射已被标记失效（或配置 objectId 已被标记失效）
 * @param reusedPreupload true 表示本次 objectId 来自可用的图库预上传映射，未重复上传
 * @param configUpdated true 表示已把自动配置里的旧 objectId 回写为映射里的最新 objectId
 * @param canReupload 当前是否适合在照片凭证失效时重传一次
 */
internal data class AutoSignPhotoResolution(
    val kind: AutoSignPhotoKind,
    val configuredObjectId: String,
    val objectId: String,
    val localPath: String,
    val galleryImage: LocalGalleryImage?,
    val sourceFile: File?,
    val sourceHash: String,
    val mapping: GalleryCloudUpload?,
    val mappingInvalid: Boolean,
    val reusedPreupload: Boolean,
    val configUpdated: Boolean,
    val canReupload: Boolean
)

/**
 * 方案A在自动签到运行端的解析与失效兜底：
 * 1. 按本地图库路径 -> imageId、配置 objectId、文件 SHA-256 依次匹配 GalleryCloudUpload；
 * 2. 命中可用映射时使用映射里的最新 objectId，并把自动配置快照同步为最新值（不产生新上传）；
 * 3. 映射不可用时保留配置里原有的 objectId（不破坏可能仍有效的旧凭证）；
 * 4. 服务端判定照片凭证失效时，用图库原图/本地文件重传一次，刷新映射和自动配置后继续复用新凭证。
 */
internal object AutoSignPhotoResolver {

    private const val BLOCKED_RETRY_COOLDOWN_MS = 5 * 60_000L

    /** 判断课程签到/签退的失败结果是否属于照片凭证失效，可触发一次重传兜底。 */
    fun isPhotoCredentialFailure(result: SignResult, message: String?): Boolean {
        if (result == SignResult.NEED_PHOTO) return true
        if (result != SignResult.UNKNOWN) return false
        val m = message?.trim().orEmpty()
        if (m.isEmpty()) return false
        return m.contains("照片") || m.contains("图片") ||
            m.contains("objectId", ignoreCase = true) || m.contains("object", ignoreCase = true)
    }

    /** 判断群聊拍照提交结果是否值得触发一次照片重传（groupSubmit 的原始失败文案未透出，UNKNOWN/NEED_PHOTO 统一尝试）。 */
    fun isPhotoCredentialFailure(result: SignResult): Boolean =
        result == SignResult.NEED_PHOTO || result == SignResult.UNKNOWN

    /**
     * 纯匹配逻辑（便于单测）：
     * 配置 objectId 对应的可用映射 > 配置路径对应图库图片（内容一致）的映射 > 同图库/文件哈希的可用映射。
     * 只返回 status=ok 且带 objectId/sourceHash 的映射，blocked/invalid 永远不会被当成可用凭证。
     */
    internal fun selectUsableUpload(
        configuredObjectId: String,
        galleryImageId: String?,
        galleryHash: String,
        fileHash: String,
        uploads: Map<String, GalleryCloudUpload>
    ): GalleryCloudUpload? {
        val oid = configuredObjectId.trim()
        if (oid.isNotBlank()) {
            uploads.values.firstOrNull { it.isUsable && it.objectId == oid }?.let { return it }
        }
        val gId = galleryImageId?.trim().orEmpty()
        if (gId.isNotBlank() && galleryHash.isNotBlank()) {
            uploads[gId]?.takeIf { it.isUsable && it.sourceHash == galleryHash }?.let { return it }
        }
        if (galleryHash.isNotBlank()) {
            uploads.values.firstOrNull { it.isUsable && it.sourceHash == galleryHash }?.let { return it }
        }
        if (fileHash.isNotBlank()) {
            uploads.values.firstOrNull { it.isUsable && it.sourceHash == fileHash }?.let { return it }
        }
        return null
    }

    /**
     * 解析当前自动签到照片应使用的 objectId。无照片配置时返回 null。
     */
    suspend fun resolve(
        phone: String,
        config: AutoSignConfig,
        slot: AutoSignSlot?,
        kind: AutoSignPhotoKind
    ): AutoSignPhotoResolution? {
        val account = phone.trim()
        if (account.isEmpty()) return null
        val ref = config.photoRefFor(kind, slot)
        val configuredObjectId = ref.objectId.trim()
        val configuredPath = ref.localPath.trim()
        if (configuredObjectId.isEmpty() && configuredPath.isEmpty()) return null

        val settings = CxApp.instance.settings
        val gallery = CxApp.instance.gallery
        val configuredFile = configuredPath.takeIf { it.isNotBlank() }?.let { File(it) }
        val configuredExisting = configuredFile?.takeIf { it.exists() && it.length() > 0L }
        val configuredGallery = configuredExisting?.let { file ->
            runCatching { gallery.findImageByPath(file.absolutePath) }.getOrNull()
        }
        val configuredFileHash = configuredExisting?.let { file ->
            withContext(Dispatchers.IO) { runCatching { sha256Hex(file) }.getOrDefault("") }
        }.orEmpty()
        val configuredGalleryFile = configuredGallery?.let { gallery.fileOf(it) }
            ?.takeIf { it.exists() && it.length() > 0L }
        val configuredGalleryHash = configuredGalleryFile?.let { file ->
            withContext(Dispatchers.IO) { runCatching { sha256Hex(file) }.getOrDefault("") }
        }.orEmpty()
        val uploads = runCatching { settings.getGalleryCloudUploads(account) }.getOrDefault(emptyMap())

        val hit = selectUsableUpload(
            configuredObjectId = configuredObjectId,
            galleryImageId = configuredGallery?.id,
            galleryHash = configuredGalleryHash,
            fileHash = configuredFileHash,
            uploads = uploads
        )

        var canonicalImage = configuredGallery
        var canonicalFile: File? = null
        var canonicalHash = ""
        var diagnostic: GalleryCloudUpload? = null
        if (hit != null) {
            if (canonicalImage?.id != hit.imageId) {
                canonicalImage = runCatching { gallery.findImageById(hit.imageId) }.getOrNull() ?: canonicalImage
            }
            val mappedGalleryFile = canonicalImage?.let { gallery.fileOf(it) }
                ?.takeIf { it.exists() && it.length() > 0L }
            canonicalFile = mappedGalleryFile ?: configuredGalleryFile ?: configuredExisting
            canonicalHash = when {
                mappedGalleryFile != null && mappedGalleryFile == configuredGalleryFile && configuredGalleryHash.isNotBlank() ->
                    configuredGalleryHash
                mappedGalleryFile != null ->
                    withContext(Dispatchers.IO) { runCatching { sha256Hex(mappedGalleryFile) }.getOrDefault("") }
                configuredGalleryFile != null && configuredGalleryHash.isNotBlank() -> configuredGalleryHash
                else -> configuredFileHash
            }
        } else {
            canonicalFile = configuredGalleryFile ?: configuredExisting
            canonicalHash = if (configuredGalleryFile != null) configuredGalleryHash else configuredFileHash
            val byGallery = configuredGallery?.let { uploads[it.id] }
            val byObjectId = configuredObjectId.takeIf { it.isNotBlank() }?.let { oid ->
                uploads.values.firstOrNull { it.objectId == oid }
            }
            val byHash = canonicalHash.takeIf { it.isNotBlank() }?.let { hash ->
                uploads.values.firstOrNull { it.sourceHash == hash }
            }
            diagnostic = byGallery ?: byObjectId ?: byHash
        }

        val effectiveObjectId = hit?.objectId?.trim()?.takeIf { it.isNotBlank() } ?: configuredObjectId
        val effectivePath = when {
            configuredPath.isNotBlank() && configuredExisting != null -> configuredPath
            canonicalFile != null -> canonicalFile.absolutePath
            else -> configuredPath
        }
        var configUpdated = false
        if (hit != null && effectiveObjectId != configuredObjectId) {
            configUpdated = runCatching {
                persistObjectIdIfMatches(
                    phone = account,
                    kind = kind,
                    slotId = slot?.id,
                    expectedObjectId = configuredObjectId,
                    newObjectId = effectiveObjectId,
                    newLocalPath = effectivePath
                )
            }.getOrDefault(false)
        }

        val galleryMapping = configuredGallery?.let { uploads[it.id] }
        val mappingInvalid = hit == null && (
            galleryMapping?.status == GalleryCloudUpload.STATUS_INVALID ||
                (configuredObjectId.isNotBlank() && uploads.values.any {
                    it.objectId == configuredObjectId && it.status == GalleryCloudUpload.STATUS_INVALID
                })
            )
        val mapped = hit ?: diagnostic
        val blockedRecently = mapped?.status == GalleryCloudUpload.STATUS_BLOCKED &&
            mapped.lastCheckedAtMs > 0L &&
            System.currentTimeMillis() - mapped.lastCheckedAtMs in 0 until BLOCKED_RETRY_COOLDOWN_MS
        val canReupload = canonicalFile != null &&
            !blockedRecently &&
            DeviceRiskGuard.pauseRemainingMs(account) <= 0L

        return AutoSignPhotoResolution(
            kind = kind,
            configuredObjectId = configuredObjectId,
            objectId = effectiveObjectId,
            localPath = effectivePath,
            galleryImage = canonicalImage ?: configuredGallery,
            sourceFile = canonicalFile,
            sourceHash = canonicalHash,
            mapping = mapped,
            mappingInvalid = mappingInvalid,
            reusedPreupload = hit != null,
            configUpdated = configUpdated,
            canReupload = canReupload
        )
    }

    /**
     * 照片凭证失效后的兜底重传：用本地图库原图（或历史本地副本）重新上传一次，
     * 更新上传缓存/图库映射，并把自动配置里的旧 objectId 替换为新值与后续复用保持一致。
     * 云盘受限时记录 blocked 并原样抛出 [PanUploadBlockedException]；风控暂停/无网络/文件不存在返回 null 或抛出 IOException。
     */
    suspend fun reuploadAndPersist(
        phone: String,
        uid: String,
        client: CxClient,
        slotId: String?,
        resolution: AutoSignPhotoResolution
    ): AutoSignPhotoResolution? {
        val account = phone.trim()
        val sourceFile = resolution.sourceFile ?: return null
        if (account.isEmpty()) return null
        if (!sourceFile.exists() || sourceFile.length() <= 0L) return null
        if (DeviceRiskGuard.pauseRemainingMs(account) > 0L) return null
        if (!CxHttpClient.isNetworkAvailable()) {
            throw IOException("设备当前没有可用网络（Wi-Fi / 移动数据未连接），无法重新上传照片")
        }
        return PhotoUploadCoordinator.withAccountLock(account) {
        withContext(Dispatchers.IO) {
            val settings = CxApp.instance.settings
            val sourceHash = resolution.sourceHash.ifBlank {
                runCatching { sha256Hex(sourceFile) }.getOrDefault("")
            }
            val oldObjectId = resolution.objectId.trim()
            // 与手动选图/图库预上传共用账号级互斥后，先复查是否已有其它入口刚生成的新凭证，避免并发重复上传。
            val freshMapping = if (sourceHash.isNotBlank()) {
                val imageId = resolution.galleryImage?.id ?: resolution.mapping?.imageId.orEmpty()
                if (imageId.isNotBlank()) {
                    runCatching { settings.getGalleryCloudUpload(account, imageId) }.getOrNull()
                        ?.takeIf { it.isUsable && it.sourceHash == sourceHash && it.objectId.isNotBlank() && it.objectId != oldObjectId }
                } else null
            } else null
            val freshCached = if (freshMapping == null && sourceHash.isNotBlank()) {
                runCatching { settings.getCachedPhotoUpload(account, sourceHash) }.getOrNull()
                    ?.takeIf { it.objectId.isNotBlank() && it.objectId != oldObjectId }
            } else null
            val freshObjectId = freshMapping?.objectId ?: freshCached?.objectId
            if (freshObjectId != null) {
                val updated = runCatching {
                    persistObjectIdIfMatches(
                        phone = account,
                        kind = resolution.kind,
                        slotId = slotId,
                        expectedObjectId = oldObjectId,
                        newObjectId = freshObjectId,
                        newLocalPath = resolution.localPath
                    )
                }.getOrDefault(false)
                return@withContext resolution.copy(
                    objectId = freshObjectId,
                    sourceHash = sourceHash,
                    mappingInvalid = false,
                    reusedPreupload = true,
                    configUpdated = resolution.configUpdated || updated,
                    canReupload = false
                )
            }
            if (oldObjectId.isNotBlank()) {
                runCatching { settings.removeCachedPhotoUploadByObjectId(account, oldObjectId) }
                if (sourceHash.isNotBlank()) {
                    runCatching { settings.removeCachedPhotoUpload(account, sourceHash, oldObjectId) }
                }
                runCatching {
                    settings.markGalleryCloudUploadsInvalidByObjectId(account, oldObjectId, "照片凭证已失效，已重新上传")
                }
            }
            // 额外拟人停顿；真正的请求节流仍由 CxHttpClient 的 RequestPacer 拦截器统一控制
            runCatching { RequestPacer.humanDelay(account, 800L, 1_800L) }
            val pan = client.getPanToken()
            val puid = pan.puid.ifBlank { uid.trim() }
            val newObjectId = try {
                client.uploadToPan(pan, puid, sourceFile, sourceFile.name)
            } catch (e: PanUploadBlockedException) {
                val imageId = resolution.galleryImage?.id ?: resolution.mapping?.imageId.orEmpty()
                if (imageId.isNotBlank() && sourceHash.isNotBlank()) {
                    runCatching {
                        settings.markGalleryCloudUploadBlocked(
                            account,
                            imageId,
                            sourceHash,
                            e.message?.takeIf { it.isNotBlank() } ?: "学习通云盘上传受限"
                        )
                    }
                }
                throw e
            }
            if (newObjectId.isBlank()) throw IOException("云盘未返回照片 objectId")
            val now = System.currentTimeMillis()
            if (sourceHash.isNotBlank()) {
                runCatching {
                    settings.putCachedPhotoUpload(account, sourceHash, newObjectId, sourceFile.absolutePath)
                }
            }
            // 刷新已有映射（按旧 objectId 或同 sourceHash），保证后续选图/自动签到继续复用新凭证
            runCatching {
                settings.refreshGalleryCloudUploadsAfterReupload(
                    accountKey = account,
                    oldObjectId = oldObjectId,
                    newObjectId = newObjectId,
                    sourceHash = sourceHash,
                    uploadedBytes = sourceFile.length()
                )
            }
            val galleryImage = resolution.galleryImage
            if (galleryImage != null && sourceHash.isNotBlank()) {
                val existing = runCatching { settings.getGalleryCloudUpload(account, galleryImage.id) }.getOrNull()
                if (existing == null) {
                    runCatching {
                        settings.putGalleryCloudUpload(
                            GalleryCloudUpload(
                                accountKey = account,
                                imageId = galleryImage.id,
                                sourceHash = sourceHash,
                                objectId = newObjectId,
                                status = GalleryCloudUpload.STATUS_OK,
                                uploadedAtMs = now,
                                lastCheckedAtMs = now,
                                uploadedBytes = sourceFile.length(),
                                message = ""
                            )
                        )
                    }
                }
            }
            val updated = runCatching {
                persistObjectIdIfMatches(
                    phone = account,
                    kind = resolution.kind,
                    slotId = slotId,
                    expectedObjectId = oldObjectId,
                    newObjectId = newObjectId,
                    newLocalPath = resolution.localPath
                )
            }.getOrDefault(false)
            resolution.copy(
                objectId = newObjectId,
                sourceHash = sourceHash,
                mappingInvalid = false,
                reusedPreupload = true,
                configUpdated = resolution.configUpdated || updated,
                // 本次调用已经完成一次重传，调用方无需再次重传
                canReupload = false
            )
        }
        }
    }

    /** 比较并回写自动配置中的 objectId；若期间用户已改成其它照片则放弃覆盖，返回是否实际写回。 */
    private suspend fun persistObjectIdIfMatches(
        phone: String,
        kind: AutoSignPhotoKind,
        slotId: String?,
        expectedObjectId: String,
        newObjectId: String,
        newLocalPath: String
    ): Boolean {
        val accounted = phone.trim()
        if (accounted.isEmpty()) return false
        var changed = false
        CxApp.instance.settings.updateAutoSignConfig(accounted) { current ->
            val targetSlot = slotId?.takeIf { it.isNotBlank() }?.let { id ->
                current.slots.firstOrNull { it.id == id }
            }
            val ref = current.photoRefFor(kind, targetSlot)
            if (ref.objectId.trim() != expectedObjectId.trim() || ref.objectId.trim() == newObjectId.trim()) {
                current
            } else {
                changed = true
                current.withPhotoObjectId(kind, slotId, newObjectId, newLocalPath)
            }
        }
        return changed
    }
}