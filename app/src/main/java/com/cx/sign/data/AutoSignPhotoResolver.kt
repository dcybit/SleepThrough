package com.cx.sign.data

import com.cx.sign.CxApp
import com.cx.sign.network.SignResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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
 * 自动签到运行时的照片解析结果（学习通 7.1.0 新版语义）：
 * - [localPath] 指向本地图库原图或历史本地副本，运行时在 preSign 之后现场生成扰动副本上传拿全新 objectId；
 * - [objectId] 仅作为旧配置兼容兜底（本地照片缺失或历史映射刷新时使用）。
 */
internal data class AutoSignPhotoResolution(
    val objectId: String,
    val localPath: String
)

/**
 * 自动签到运行端的照片路径解析与旧映射兼容：
 * 1. 按配置 objectId、本地图库路径（imageId + 哈希）、文件 SHA-256 依次匹配历史 GalleryCloudUpload；
 * 2. 命中历史映射时使用映射里的 objectId，并把自动配置快照同步为最新值；
 * 3. 未命中时保留配置原有的本地路径与 objectId 兜底；
 * 4. 真正的上传在签到提交前现场完成，这里不再预上传或重传。
 */
internal object AutoSignPhotoResolver {

    /** 判断提交结果是否可能属于照片凭证失败（群聊提交接口不返回原始文案，UNKNOWN/NEED_PHOTO/环境异常统一覆盖）。 */
    fun isPhotoCredentialFailure(result: SignResult): Boolean =
        result == SignResult.NEED_PHOTO || result == SignResult.UNKNOWN ||
            result == SignResult.ENVIRONMENT_ERROR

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

        var canonicalFile: File? = configuredGalleryFile ?: configuredExisting
        if (hit != null) {
            val canonicalImage = if (configuredGallery?.id == hit.imageId) {
                configuredGallery
            } else {
                runCatching { gallery.findImageById(hit.imageId) }.getOrNull() ?: configuredGallery
            }
            val mappedGalleryFile = canonicalImage?.let { gallery.fileOf(it) }
                ?.takeIf { it.exists() && it.length() > 0L }
            canonicalFile = mappedGalleryFile ?: configuredGalleryFile ?: configuredExisting
        }

        val effectiveObjectId = hit?.objectId?.trim()?.takeIf { it.isNotBlank() } ?: configuredObjectId
        val effectivePath = when {
            configuredPath.isNotBlank() && configuredExisting != null -> configuredPath
            canonicalFile != null -> canonicalFile.absolutePath
            else -> configuredPath
        }
        if (hit != null && effectiveObjectId != configuredObjectId) {
            runCatching {
                persistObjectIdIfMatches(
                    phone = account,
                    kind = kind,
                    slotId = slot?.id,
                    expectedObjectId = configuredObjectId,
                    newObjectId = effectiveObjectId,
                    newLocalPath = effectivePath
                )
            }
        }

        return AutoSignPhotoResolution(
            objectId = effectiveObjectId,
            localPath = effectivePath
        )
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