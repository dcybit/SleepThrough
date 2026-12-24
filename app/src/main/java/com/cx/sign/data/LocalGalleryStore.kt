package com.cx.sign.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cx.sign.CxApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

private val Context.galleryDataStore: DataStore<Preferences> by preferencesDataStore(name = "cx_local_gallery")

private val GALLERY_JSON = stringPreferencesKey("gallery_v1_json")

/** 单张系统相册原图允许导入的最大字节数，避免异常大文件写满应用私有存储（导入后仍会压缩到 <50KB）。 */
private const val MAX_GALLERY_IMPORT_BYTES = 30L * 1024L * 1024L

/** 本地图库中的一个图集。albums 列表的先后顺序即界面展示顺序。 */
@Serializable
data class LocalGalleryAlbum(
    val id: String,
    val name: String,
    val createdAtMs: Long = 0L
)

/** 本地图库中的一张图片；albumId 为空串表示尚未归入任何图集。 */
@Serializable
data class LocalGalleryImage(
    val id: String,
    val fileName: String,
    val addedAtMs: Long = 0L,
    val albumId: String = ""
)

@Serializable
data class LocalGalleryState(
    val albums: List<LocalGalleryAlbum> = emptyList(),
    val images: List<LocalGalleryImage> = emptyList()
)

data class GalleryImportResult(
    val added: Int,
    val failed: Int,
    /** 导入时因超过 50KB 而被自动压缩的图片数量 */
    val compressed: Int = 0,
    /** 本次成功导入的图库图片对象（按导入顺序），供导入后自动预上传云盘 */
    val importedImages: List<LocalGalleryImage> = emptyList()
)

/**
 * 软件内置本地图库：图片文件保存在应用私有目录 files/local_gallery，
 * 图集、图片归属和排序信息以 JSON 保存在独立 DataStore 中。
 */
class LocalGalleryStore(private val ctx: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val rootDir: File
        get() = File(ctx.filesDir, "local_gallery").apply { mkdirs() }

    val state: Flow<LocalGalleryState> = ctx.galleryDataStore.data.map { prefs ->
        decode(prefs[GALLERY_JSON])
    }

    private fun decode(raw: String?): LocalGalleryState {
        if (raw.isNullOrBlank()) return LocalGalleryState()
        return runCatching {
            json.decodeFromString(LocalGalleryState.serializer(), raw)
        }.getOrDefault(LocalGalleryState())
    }

    private suspend fun update(transform: (LocalGalleryState) -> LocalGalleryState): LocalGalleryState {
        var result = LocalGalleryState()
        ctx.galleryDataStore.edit { prefs ->
            val current = decode(prefs[GALLERY_JSON])
            result = transform(current)
            prefs[GALLERY_JSON] = json.encodeToString(LocalGalleryState.serializer(), result)
        }
        return result
    }

    fun fileOf(image: LocalGalleryImage): File {
        val name = File(image.fileName).name
        return if (name.isBlank() || name == "." || name == "..") File(rootDir, "__invalid_${image.id}__")
        else File(rootDir, name)
    }

    /**
     * 从系统相册返回的 Uri 批量导入图片到本地图库。
     * albumId 为空串时进入「未分类」；图集不存在时也按未分类处理。
     */
    suspend fun importUris(
        resolver: ContentResolver,
        uris: List<Uri>,
        albumId: String = ""
    ): GalleryImportResult {
        if (uris.isEmpty()) return GalleryImportResult(0, 0, 0)
        val existingAlbumIds = stateSnapshot()?.albums?.map { it.id }?.toSet().orEmpty()
        val targetAlbum = albumId.takeIf { it in existingAlbumIds }.orEmpty()
        var added = 0
        var failed = 0
        var compressed = 0
        val imported = mutableListOf<LocalGalleryImage>()
        val dir = rootDir
        for (uri in uris) {
            val mime = runCatching { resolver.getType(uri) }.getOrNull()?.lowercase().orEmpty()
            val ext = when (mime) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                "image/heic", "image/heif" -> "heic"
                else -> "jpg"
            }
            val id = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            // 先落到临时文件（限制原始大小），再按 50KB 上限压缩/归一化格式，最后改名为正式图库文件
            val raw = File(dir, "raw_${now}_${id.take(8)}.$ext")
            var tooLarge = false
            val ok = runCatching {
                resolver.openInputStream(uri)?.use { input ->
                    raw.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_GALLERY_IMPORT_BYTES) {
                                tooLarge = true
                                break
                            }
                            output.write(buffer, 0, n)
                        }
                    }
                } ?: return@runCatching false
                !tooLarge && raw.length() > 0L
            }.getOrDefault(false)
            if (!ok) {
                runCatching { if (raw.exists()) raw.delete() }
                failed++
                continue
            }
            val originalBytes = raw.length()
            val processed = runCatching {
                GalleryImageCompressor.compressInPlace(raw, GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES)
            }.getOrDefault(raw)
            // 保证图库内不存在 >=50KB 的图片：压缩失败或仍超限则按导入失败处理
            val finalFile = File(dir, "img_${now}_${id.take(8)}.${processed.extension.ifBlank { ext }.lowercase()}")
            val moved = runCatching {
                if (processed != finalFile) {
                    if (finalFile.exists()) finalFile.delete()
                    if (!processed.renameTo(finalFile)) {
                        processed.inputStream().use { input ->
                            finalFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        runCatching { processed.delete() }
                    }
                }
                finalFile.exists() && finalFile.length() > 0L &&
                    finalFile.length() < GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES
            }.getOrDefault(false)
            if (!moved) {
                runCatching { if (raw.exists()) raw.delete() }
                runCatching { if (processed.exists()) processed.delete() }
                runCatching { if (finalFile.exists()) finalFile.delete() }
                failed++
                continue
            }
            if (originalBytes >= GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES) compressed++
            imported += LocalGalleryImage(
                id = id,
                fileName = finalFile.name,
                addedAtMs = now + imported.size,
                albumId = targetAlbum
            )
            added++
        }
        if (imported.isNotEmpty()) {
            var saved: List<LocalGalleryImage> = imported
            update { st ->
                // 重新检查图集有效性，避免导入期间图集被删除
                val validAlbum = targetAlbum.takeIf { id -> st.albums.any { it.id == id } }.orEmpty()
                saved = imported.map { it.copy(albumId = validAlbum) }
                st.copy(images = st.images + saved)
            }
            return GalleryImportResult(added, failed, compressed, saved)
        }
        return GalleryImportResult(added, failed, compressed, imported)
    }

    /**
     * 存量图库迁移：把历史导入的 >=50KB 图片压缩到 50KB 以内，并同步更新文件名
     * （PNG 会转成同名 JPG）。返回本次实际压缩的图片数量；已满足大小限制的图片会在毫秒级跳过。
     * 应用启动时调用一次即可，重复调用是幂等的。
     */
    suspend fun ensureAllImagesUnderLimit(): Int {
        val snapshot = stateSnapshot() ?: return 0
        if (snapshot.images.isEmpty()) return 0
        var changedCount = 0
        val renames = mutableMapOf<String, String>()
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            for (img in snapshot.images) {
                val file = fileOf(img)
                if (!file.exists()) continue
                val oldBytes = file.length()
                if (oldBytes <= 0L) continue
                // 对所有存量图执行一次标准化检查：>=50KB 压缩；小图若为 WebP/GIF/HEIC 或带 EXIF 旋转方向也会被转正/归一化
                val out = runCatching {
                    GalleryImageCompressor.compressInPlace(file, GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES)
                }.getOrNull() ?: continue
                if (!out.exists() || out.length() <= 0L || out.length() >= GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES) continue
                val contentChanged = out != file || out.length() != oldBytes
                var finalFile = out
                if (out.name != img.fileName) {
                    val targetName = img.fileName.substringBeforeLast('.', img.fileName) + "." + out.extension.lowercase()
                    val target = File(rootDir, targetName)
                    if (out != target) {
                        if (target.exists()) runCatching { target.delete() }
                        if (!out.renameTo(target)) {
                            out.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                            runCatching { out.delete() }
                        }
                    }
                    finalFile = target
                    if (target.name != img.fileName) renames[img.id] = target.name
                }
                if (finalFile.exists() && (contentChanged || finalFile.name != img.fileName)) changedCount++
            }
        }
        if (renames.isNotEmpty()) {
            update { st ->
                st.copy(images = st.images.map { img ->
                    val newName = renames[img.id]
                    if (newName != null && newName != img.fileName) img.copy(fileName = newName) else img
                })
            }
        }
        return changedCount
    }

    private suspend fun stateSnapshot(): LocalGalleryState? {
        return runCatching { decode(ctx.galleryDataStore.data.first()[GALLERY_JSON]) }.getOrNull()
    }

    /** 按图片 id 查找图库图片元数据（供自动签到解析云盘预上传映射）。 */
    suspend fun findImageById(id: String): LocalGalleryImage? {
        val target = id.trim()
        if (target.isEmpty()) return null
        return stateSnapshot()?.images?.firstOrNull { it.id == target }
    }

    /**
     * 按本地文件路径查找图库图片：仅当路径与图库目录内的真实文件一致时命中，
     * 不会把 sign_photos 下的历史副本误判为图库原图。
     */
    suspend fun findImageByPath(path: String): LocalGalleryImage? {
        val raw = path.trim()
        if (raw.isEmpty()) return null
        val snapshot = stateSnapshot() ?: return null
        val target = runCatching { File(raw).canonicalFile }.getOrNull() ?: return null
        return snapshot.images.firstOrNull { img ->
            runCatching { fileOf(img).canonicalFile == target }.getOrDefault(false)
        }
    }

    suspend fun createAlbum(name: String): LocalGalleryAlbum? {
        val clean = name.trim().take(30)
        if (clean.isEmpty()) return null
        val album = LocalGalleryAlbum(
            id = UUID.randomUUID().toString(),
            name = clean,
            createdAtMs = System.currentTimeMillis()
        )
        update { st -> st.copy(albums = st.albums + album) }
        return album
    }

    suspend fun renameAlbum(albumId: String, name: String): Boolean {
        val clean = name.trim().take(30)
        if (clean.isEmpty()) return false
        var changed = false
        update { st ->
            if (st.albums.none { it.id == albumId }) {
                st
            } else {
                changed = true
                st.copy(albums = st.albums.map { if (it.id == albumId) it.copy(name = clean) else it })
            }
        }
        return changed
    }

    /** 删除图集；deleteImages=false 时保留图片并移回未分类。 */
    suspend fun deleteAlbum(albumId: String, deleteImages: Boolean) {
        val removed = mutableListOf<LocalGalleryImage>()
        update { st ->
            val inAlbum = st.images.filter { it.albumId == albumId }
            if (deleteImages) removed += inAlbum
            st.copy(
                albums = st.albums.filterNot { it.id == albumId },
                images = if (deleteImages) {
                    st.images.filterNot { it.albumId == albumId }
                } else {
                    st.images.map { if (it.albumId == albumId) it.copy(albumId = "") else it }
                }
            )
        }
        if (deleteImages) {
            removed.forEach { img -> runCatching { fileOf(img).delete() } }
            if (removed.isNotEmpty()) {
                runCatching { CxApp.instance.settings.removeGalleryCloudUploadsForAllAccounts(removed.map { it.id }.toSet()) }
                cleanupSignPhotosSafe()
            }
        }
    }

    suspend fun reorderAlbums(orderedIds: List<String>) {
        update { st ->
            val byId = st.albums.associateBy { it.id }
            val ordered = orderedIds.mapNotNull { byId[it] }
            val missing = st.albums.filter { it.id !in orderedIds }
            st.copy(albums = ordered + missing)
        }
    }

    /** 将图片批量移入图集；albumId 为空串表示移出图集回到未分类。 */
    suspend fun assignImages(imageIds: Set<String>, albumId: String) {
        if (imageIds.isEmpty()) return
        update { st ->
            val validAlbum = albumId.takeIf { id -> st.albums.any { it.id == id } }.orEmpty()
            st.copy(images = st.images.map { img ->
                if (img.id in imageIds) img.copy(albumId = validAlbum) else img
            })
        }
    }

    /** 批量删除图片，同时删除应用私有目录中的文件。 */
    suspend fun deleteImages(imageIds: Set<String>) {
        if (imageIds.isEmpty()) return
        val removed = mutableListOf<LocalGalleryImage>()
        update { st ->
            removed += st.images.filter { it.id in imageIds }
            st.copy(images = st.images.filterNot { it.id in imageIds })
        }
        removed.forEach { img -> runCatching { fileOf(img).delete() } }
        if (removed.isNotEmpty()) {
            // 同步清理这些图库图片在各账号下的云盘预上传映射
            runCatching { CxApp.instance.settings.removeGalleryCloudUploadsForAllAccounts(removed.map { it.id }.toSet()) }
        }
        cleanupSignPhotosSafe()
    }

    /** 图库图片被删除后，部分签到引用的照片副本可能已无人使用，顺带清理 `files/sign_photos` 孤儿文件。 */
    private suspend fun cleanupSignPhotosSafe() {
        runCatching {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                SignPhotoStorage.cleanupOrphanFiles(ctx, CxApp.instance.settings)
            }
        }
    }
}