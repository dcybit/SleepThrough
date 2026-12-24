package com.cx.sign.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.cx.sign.network.SignLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 分享文件中附带的一张签到照片（图片原始字节以 Base64 内嵌，便于单文件转发）。 */
@Serializable
data class AutoSignSharedPhoto(
    val id: String,
    val fileName: String = "",
    val mime: String = "image/jpeg",
    val size: Int = 0,
    val sha256: String = "",
    val base64: String
)

/**
 * 自动化设置分享文件（单个 JSON 文件）。
 *
 * 只包含自动化配置、已保存地点以及配置中引用的照片；
 * **不包含**百度地图 AK、账号手机号、密码、Cookie、人脸 objectId 等隐私信息。
 * 配置里的本地图片路径在导出时会被替换为 `share-photo:<assetId>` 占位符，
 * 导入时再还原为本机应用私有目录中的实际路径。
 */
@Serializable
data class AutoSignSharePackage(
    val format: String = AutoSignShare.FORMAT,
    val schemaVersion: Int = AutoSignShare.SCHEMA_VERSION,
    val exportedAt: Long = 0L,
    val appVersion: String = "",
    val config: AutoSignConfig = AutoSignConfig(),
    val savedLocations: List<SavedLocation> = emptyList(),
    val photos: List<AutoSignSharedPhoto> = emptyList()
)

data class AutoSignExportSummary(
    val slotCount: Int,
    val enabledSlotCount: Int,
    val days: List<Int>,
    val photoCount: Int,
    val skippedPhotoCount: Int,
    val savedLocationCount: Int
)

data class AutoSignExportPayload(
    val fileName: String,
    val bytes: ByteArray,
    val summary: AutoSignExportSummary
)

data class AutoSignImportSummary(
    val slotCount: Int,
    val enabledSlotCount: Int,
    val days: List<Int>,
    val courseEnabledSlots: Int,
    val groupEnabledSlots: Int,
    val photoCount: Int,
    val savedLocationCount: Int,
    val exportedAt: Long,
    val appVersion: String
)

data class ParsedAutoSignShare(
    val pkg: AutoSignSharePackage,
    val summary: AutoSignImportSummary
)

sealed interface AutoSignImportParseResult {
    data class Success(val parsed: ParsedAutoSignShare) : AutoSignImportParseResult
    data class Failure(val message: String) : AutoSignImportParseResult
}

data class AutoSignImportCommitResult(
    val slotCount: Int,
    val photoCount: Int,
    val savedLocationAdded: Int
)

/**
 * 自动化设置导出/导入。支持把周一至周日全部时间段、默认设置、独立设置、地点与照片
 * 打包为单个 JSON 文件，通过系统文件选择器一键导出/导入，无需存储权限。
 */
object AutoSignShare {
    const val FORMAT = "sleepthrough-auto-sign"
    const val SCHEMA_VERSION = 1

    private const val PHOTO_TOKEN_PREFIX = "share-photo:"
    private const val MAX_EXPORT_PHOTO_BYTES = 8 * 1024 * 1024
    private const val MAX_EXPORT_TOTAL_PHOTO_BYTES = 24 * 1024 * 1024
    private const val MAX_IMPORT_FILE_BYTES = 40 * 1024 * 1024
    private const val MAX_IMPORT_PHOTOS = 40
    private const val MAX_IMPORT_PHOTO_BYTES = 8 * 1024 * 1024
    private const val MAX_IMPORT_SAVED_LOCATIONS = 500
    private const val MAX_IMPORT_SLOTS = 200
    private val SAFE_ASSET_ID = Regex("^[A-Za-z0-9._-]{1,160}$")

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val compactJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private class PhotoCollector {
        private val tokensByPath = mutableMapOf<String, String>()
        private val assetsById = linkedMapOf<String, AutoSignSharedPhoto>()
        private var totalRawBytes = 0
        var skippedCount = 0
            private set

        fun assets(): List<AutoSignSharedPhoto> = assetsById.values.toList()

        fun tokenFor(rawPath: String): String {
            val path = rawPath.trim()
            if (path.isEmpty()) return ""
            tokensByPath[path]?.let { return it }
            val file = File(path)
            if (!file.isFile || !file.canRead()) {
                skippedCount++
                tokensByPath[path] = ""
                return ""
            }
            val bytes = runCatching { file.readBytes() }.getOrNull()
            if (bytes == null || bytes.isEmpty() || bytes.size > MAX_EXPORT_PHOTO_BYTES) {
                skippedCount++
                tokensByPath[path] = ""
                return ""
            }
            val sha = sha256Hex(bytes)
            val ext = extensionFor(file.name)
            val id = "photo_$sha.$ext"
            val existing = assetsById[id]
            if (existing == null) {
                if (totalRawBytes + bytes.size > MAX_EXPORT_TOTAL_PHOTO_BYTES) {
                    skippedCount++
                    tokensByPath[path] = ""
                    return ""
                }
                totalRawBytes += bytes.size
                assetsById[id] = AutoSignSharedPhoto(
                    id = id,
                    fileName = file.name.take(120),
                    mime = mimeFor(ext),
                    size = bytes.size,
                    sha256 = sha,
                    base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                )
            }
            val token = PHOTO_TOKEN_PREFIX + id
            tokensByPath[path] = token
            return token
        }
    }

    /** 打包当前账号的自动化配置；在 IO 线程执行，调用方可直接传入 state 快照。 */
    suspend fun buildExport(
        context: Context,
        config: AutoSignConfig,
        savedLocations: List<SavedLocation>,
        appVersion: String
    ): AutoSignExportPayload = withContext(Dispatchers.IO) {
        val normalized = config.normalized().withoutSharedPhotoObjectIds()
        val collector = PhotoCollector()

        fun courseForShare(cs: CourseSignSettings): CourseSignSettings = cs.copy(
            photoObjectId = "",
            photoLocalPath = collector.tokenFor(cs.photoLocalPath),
            signOutPolicy = cs.signOutPolicy.copy(
                photoObjectId = "",
                photoLocalPath = collector.tokenFor(cs.signOutPolicy.photoLocalPath)
            )
        )

        fun groupForShare(gs: GroupSignSettings): GroupSignSettings = gs.copy(
            photoObjectId = "",
            photoLocalPath = collector.tokenFor(gs.photoLocalPath)
        )

        val sharedConfig = normalized.copy(
            defaultCourse = courseForShare(normalized.defaultCourse),
            defaultGroup = groupForShare(normalized.defaultGroup),
            slots = normalized.slots.map { slot ->
                slot.copy(
                    courseSettings = slot.courseSettings?.let(::courseForShare),
                    groupSettings = slot.groupSettings?.let(::groupForShare)
                )
            }
        )

        val sharedLocations = savedLocations.map { loc ->
            loc.copy(createdAt = 0L, updatedAt = 0L)
        }

        val pkg = AutoSignSharePackage(
            format = FORMAT,
            schemaVersion = SCHEMA_VERSION,
            exportedAt = System.currentTimeMillis(),
            appVersion = appVersion.trim(),
            config = sharedConfig,
            savedLocations = sharedLocations,
            photos = collector.assets()
        )
        val jsonText = prettyJson.encodeToString(AutoSignSharePackage.serializer(), pkg)
        // 防御性校验：分享包按构造不含 AK，这里再确认一次当前设备 AK 没有意外混入导出内容。
        val currentAk = runCatching { BaiduAkStore.read(context) }.getOrNull().orEmpty()
        if (currentAk.isNotBlank() && jsonText.contains(currentAk)) {
            throw IllegalStateException("检测到敏感配置混入，已中止导出")
        }
        val fileName = "sleepthrough-auto-sign-" +
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".json"
        val summary = AutoSignExportSummary(
            slotCount = sharedConfig.slots.size,
            enabledSlotCount = sharedConfig.slots.count { it.enabled },
            days = sharedConfig.slots.map { it.day }.distinct().sorted(),
            photoCount = pkg.photos.size,
            skippedPhotoCount = collector.skippedCount,
            savedLocationCount = sharedLocations.size
        )
        AutoSignExportPayload(
            fileName = fileName,
            bytes = jsonText.toByteArray(Charsets.UTF_8),
            summary = summary
        )
    }

    /** 从系统文件选择器返回的 Uri 读取并解析分享文件。 */
    suspend fun readImport(context: Context, uri: Uri): AutoSignImportParseResult =
        withContext(Dispatchers.IO) {
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_FILE_BYTES) {
                            return@withContext AutoSignImportParseResult.Failure(
                                "文件过大（超过 ${MAX_IMPORT_FILE_BYTES / (1024 * 1024)} MB）"
                            )
                        }
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                } ?: return@withContext AutoSignImportParseResult.Failure("无法打开所选文件")
            } catch (e: Exception) {
                return@withContext AutoSignImportParseResult.Failure(
                    "读取文件失败：${e.message ?: "未知错误"}"
                )
            }
            parseImport(bytes)
        }

    /** 解析并校验分享文件，不修改本机数据；校验通过后可交给界面确认预览。 */
    fun parseImport(raw: ByteArray): AutoSignImportParseResult {
        if (raw.isEmpty()) return AutoSignImportParseResult.Failure("文件为空")
        if (raw.size > MAX_IMPORT_FILE_BYTES) {
            return AutoSignImportParseResult.Failure(
                "文件过大（超过 ${MAX_IMPORT_FILE_BYTES / (1024 * 1024)} MB）"
            )
        }
        val text = runCatching {
            String(raw, Charsets.UTF_8).trimStart('\uFEFF')
        }.getOrElse {
            return AutoSignImportParseResult.Failure("文件不是有效的文本格式")
        }
        if (!text.trimStart().startsWith("{")) {
            return AutoSignImportParseResult.Failure("不是 SleepThrough 自动化配置分享文件")
        }
        val pkg = try {
            compactJson.decodeFromString(AutoSignSharePackage.serializer(), text)
        } catch (_: Exception) {
            return AutoSignImportParseResult.Failure("不是有效的自动化配置分享文件，或文件已损坏")
        }
        if (pkg.format != FORMAT) {
            return AutoSignImportParseResult.Failure("不是 SleepThrough 自动化配置分享文件")
        }
        if (pkg.schemaVersion > SCHEMA_VERSION) {
            return AutoSignImportParseResult.Failure(
                "分享文件版本过高（v${pkg.schemaVersion}），请先升级应用后再导入"
            )
        }
        if (pkg.schemaVersion < 1) {
            return AutoSignImportParseResult.Failure("分享文件版本无效")
        }

        val cfg = pkg.config.normalized().withoutSharedPhotoObjectIds()
        validateConfig(cfg)?.let { return AutoSignImportParseResult.Failure(it) }

        if (pkg.photos.size > MAX_IMPORT_PHOTOS) {
            return AutoSignImportParseResult.Failure("分享文件包含的照片数量过多")
        }
        val assetIds = mutableSetOf<String>()
        for (photo in pkg.photos) {
            if (!SAFE_ASSET_ID.matches(photo.id)) {
                return AutoSignImportParseResult.Failure("照片资源名称不合法")
            }
            if (!assetIds.add(photo.id)) {
                return AutoSignImportParseResult.Failure("照片资源存在重复：${photo.id}")
            }
            val decoded = runCatching { Base64.decode(photo.base64, Base64.DEFAULT) }.getOrNull()
                ?: return AutoSignImportParseResult.Failure("照片数据已损坏（${photo.fileName.ifBlank { photo.id }}）")
            if (decoded.isEmpty() || decoded.size > MAX_IMPORT_PHOTO_BYTES) {
                return AutoSignImportParseResult.Failure("照片大小超出限制（${photo.fileName.ifBlank { photo.id }}）")
            }
            if (photo.size > 0 && decoded.size != photo.size) {
                return AutoSignImportParseResult.Failure("照片数据长度不一致（${photo.fileName.ifBlank { photo.id }}）")
            }
            if (photo.sha256.isNotBlank() && !sha256Hex(decoded).equals(photo.sha256.trim(), ignoreCase = true)) {
                return AutoSignImportParseResult.Failure("照片校验失败（${photo.fileName.ifBlank { photo.id }}）")
            }
        }
        validatePhotoRefs(cfg, assetIds)?.let { return AutoSignImportParseResult.Failure(it) }

        if (pkg.savedLocations.size > MAX_IMPORT_SAVED_LOCATIONS) {
            return AutoSignImportParseResult.Failure("分享文件包含的已保存地点数量过多")
        }
        val locs = pkg.savedLocations.map { loc ->
            val lat = loc.lat.trim()
            val lng = loc.lng.trim()
            val fullName = loc.fullName.trim()
            if (lat.isEmpty() && lng.isEmpty()) {
                loc.copy(lat = "", lng = "", fullName = fullName, remark = SavedLocationCodec.trimRemark(loc.remark))
            } else {
                val norm = runCatching { SignLocation.fromInput(lat, lng, fullName) }.getOrNull()
                    ?: return AutoSignImportParseResult.Failure("已保存地点格式不正确：${loc.displayTitle}")
                loc.copy(
                    lat = norm.latitude,
                    lng = norm.longitude,
                    fullName = norm.text,
                    remark = SavedLocationCodec.trimRemark(loc.remark),
                    createdAt = 0L,
                    updatedAt = 0L
                )
            }
        }

        val summary = AutoSignImportSummary(
            slotCount = cfg.slots.size,
            enabledSlotCount = cfg.slots.count { it.enabled },
            days = cfg.slots.map { it.day }.distinct().sorted(),
            courseEnabledSlots = cfg.slots.count { it.courseActive },
            groupEnabledSlots = cfg.slots.count { it.groupActive },
            photoCount = pkg.photos.size,
            savedLocationCount = locs.size,
            exportedAt = pkg.exportedAt,
            appVersion = pkg.appVersion
        )
        return AutoSignImportParseResult.Success(
            ParsedAutoSignShare(pkg = pkg.copy(config = cfg, savedLocations = locs), summary = summary)
        )
    }

    /**
     * 应用导入预览：把照片写入应用私有目录，替换配置中的占位路径，保存当前账号的自动化配置，
     * 并合并已保存地点（按坐标/POI 去重，不删除也不覆盖本机已有地点）。
     * 不会修改百度 AK，也不会自动开启自动签到。
     */
    suspend fun commitImport(
        context: Context,
        settings: SettingsStore,
        phone: String,
        parsed: ParsedAutoSignShare
    ): AutoSignImportCommitResult = withContext(Dispatchers.IO) {
        require(phone.isNotBlank()) { "当前账号未登录" }
        val pkg = parsed.pkg
        val dir = File(context.filesDir, "sign_photos/imported").apply { mkdirs() }
        val rootPath = dir.canonicalPath + File.separator
        val idToPath = mutableMapOf<String, String>()
        try {
            for ((index, photo) in pkg.photos.withIndex()) {
                val bytes = Base64.decode(photo.base64, Base64.DEFAULT)
                // 加序号前缀：即使包内同时存在 a.png 与 a.jpg（压缩后可能同名），也不会互相覆盖。
                val target = File(dir, "${index}_${photo.id}")
                if (!target.canonicalPath.startsWith(rootPath)) {
                    error("照片路径不合法")
                }
                val tmp = File(dir, "${index}_${photo.id}.tmp")
                tmp.writeBytes(bytes)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                // 分享包里的照片可能来自旧版本（最大 8MB），导入时统一压缩/转正到 <50KB，
                // 保证图库/自动配置后续失效重传也不会把大图重新丢进云盘。
                val processed = runCatching {
                    GalleryImageCompressor.compressInPlace(target, GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES)
                }.getOrDefault(target)
                if (!processed.exists() || processed.length() <= 0L ||
                    processed.length() >= GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES
                ) {
                    if (processed != target) runCatching { processed.delete() }
                    target.delete()
                    error("照片无法压缩到 50KB 以内")
                }
                if (processed != target) {
                    idToPath[photo.id] = processed.absolutePath
                } else {
                    idToPath[photo.id] = target.absolutePath
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("保存照片失败：${e.message ?: "无法写入应用目录"}", e)
        }

        fun resolvePath(value: String): String {
            val s = value.trim()
            if (s.isEmpty()) return ""
            if (!s.startsWith(PHOTO_TOKEN_PREFIX)) return ""
            return idToPath[s.removePrefix(PHOTO_TOKEN_PREFIX)].orEmpty()
        }

        fun resolveCourse(cs: CourseSignSettings): CourseSignSettings = cs.copy(
            photoObjectId = "",
            photoLocalPath = resolvePath(cs.photoLocalPath),
            signOutPolicy = cs.signOutPolicy.copy(
                photoObjectId = "",
                photoLocalPath = resolvePath(cs.signOutPolicy.photoLocalPath)
            )
        )

        fun resolveGroup(gs: GroupSignSettings): GroupSignSettings = gs.copy(
            photoObjectId = "",
            photoLocalPath = resolvePath(gs.photoLocalPath)
        )

        val usedIds = mutableSetOf<String>()
        val resolved = pkg.config.normalized().let { cfg ->
            cfg.copy(
                defaultCourse = resolveCourse(cfg.defaultCourse),
                defaultGroup = resolveGroup(cfg.defaultGroup),
                slots = cfg.slots.map { slot ->
                    val rawId = slot.id.trim().take(80)
                    val id = if (rawId.isNotEmpty() && usedIds.add(rawId)) rawId
                    else UUID.randomUUID().toString().also { usedIds.add(it) }
                    slot.copy(
                        id = id,
                        courseSettings = slot.courseSettings?.let(::resolveCourse),
                        groupSettings = slot.groupSettings?.let(::resolveGroup)
                    )
                }
            )
        }.normalized()

        settings.saveAutoSignConfig(phone, resolved)
        val addedLocations = settings.mergeSavedLocations(pkg.savedLocations)
        AutoSignImportCommitResult(
            slotCount = resolved.slots.size,
            photoCount = pkg.photos.size,
            savedLocationAdded = addedLocations
        )
    }

    private fun AutoSignConfig.withoutSharedPhotoObjectIds(): AutoSignConfig = copy(
        defaultCourse = defaultCourse.copy(
            photoObjectId = "",
            signOutPolicy = defaultCourse.signOutPolicy.copy(photoObjectId = "")
        ),
        defaultGroup = defaultGroup.copy(photoObjectId = ""),
        slots = slots.map { slot ->
            slot.copy(
                courseSettings = slot.courseSettings?.let { cs ->
                    cs.copy(
                        photoObjectId = "",
                        signOutPolicy = cs.signOutPolicy.copy(photoObjectId = "")
                    )
                },
                groupSettings = slot.groupSettings?.let { gs -> gs.copy(photoObjectId = "") }
            )
        }
    )

    private fun validateConfig(cfg: AutoSignConfig): String? {
        if (cfg.slots.size > MAX_IMPORT_SLOTS) return "每周计划的时间段数量过多"
        cfg.defaultCourse.validated().second?.let { return "默认课程设置：$it" }
        validateGroupSettings(cfg.defaultGroup, "默认群聊设置")?.let { return it }
        for (slot in cfg.slots) {
            if (slot.day !in 1..7) return "每周计划包含无效的星期（${slot.day}）"
            if (slot.startMinute !in 0 until AutoSignSchedule.MINUTES_PER_DAY ||
                slot.endMinute !in 0 until AutoSignSchedule.MINUTES_PER_DAY
            ) {
                return "${AutoSignSchedule.dayName(slot.day)} 的时间段超出范围"
            }
            if (slot.startMinute == slot.endMinute) {
                return "${AutoSignSchedule.dayName(slot.day)} 存在开始与结束时间相同的时间段"
            }
            val label = "${AutoSignSchedule.dayName(slot.day)} ${AutoSignSchedule.slotRangeText(slot)}"
            slot.courseSettings?.let { cs ->
                cs.validated().second?.let { return "$label：$it" }
            }
            slot.groupSettings?.let { gs ->
                validateGroupSettings(gs, label)?.let { return it }
            }
        }
        AutoSignSchedule.findOverlap(cfg)?.let { (a, b) ->
            return "每周计划存在重叠时间段：${AutoSignSchedule.dayName(a.day)} ${AutoSignSchedule.slotRangeText(a)} 与 " +
                "${AutoSignSchedule.dayName(b.day)} ${AutoSignSchedule.slotRangeText(b)} 重叠"
        }
        return null
    }

    private fun validateGroupSettings(gs: GroupSignSettings, label: String): String? {
        val lat = gs.locLat.trim()
        val lng = gs.locLng.trim()
        if (lat.isNotEmpty() || lng.isNotEmpty()) {
            if (runCatching { SignLocation.fromInput(lat, lng, gs.locText) }.isFailure) {
                return "$label：群位置签到地点格式不正确"
            }
        }
        return null
    }

    private fun validatePhotoRefs(cfg: AutoSignConfig, assetIds: Set<String>): String? {
        fun check(path: String, label: String): String? {
            val s = path.trim()
            if (s.isEmpty()) return null
            if (!s.startsWith(PHOTO_TOKEN_PREFIX)) return "$label：照片引用格式不正确"
            val id = s.removePrefix(PHOTO_TOKEN_PREFIX)
            if (id !in assetIds) return "$label：分享文件缺少照片资源（$id）"
            return null
        }
        fun checkCourse(cs: CourseSignSettings, label: String): String? =
            check(cs.photoLocalPath, "${label}照片") ?: check(cs.signOutPolicy.photoLocalPath, "${label}签退照片")
        fun checkGroup(gs: GroupSignSettings, label: String): String? =
            check(gs.photoLocalPath, "${label}照片")

        checkCourse(cfg.defaultCourse, "默认课程")?.let { return it }
        checkGroup(cfg.defaultGroup, "默认群聊")?.let { return it }
        for (slot in cfg.slots) {
            val label = "${AutoSignSchedule.dayName(slot.day)} ${AutoSignSchedule.slotRangeText(slot)}"
            slot.courseSettings?.let { cs -> checkCourse(cs, "$label 课程")?.let { return it } }
            slot.groupSettings?.let { gs -> checkGroup(gs, "$label 群聊")?.let { return it } }
        }
        return null
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun extensionFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "png" -> "png"
        "webp" -> "webp"
        "jpeg", "jpg" -> "jpg"
        else -> "jpg"
    }

    private fun mimeFor(ext: String): String = when (ext) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }
}