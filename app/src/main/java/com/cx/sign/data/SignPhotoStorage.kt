package com.cx.sign.data

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 拍照签到本地照片目录（`files/sign_photos`）的孤儿文件清理。
 *
 * 照片文件一旦被选入签到设置、导入分享包或记入云盘上传缓存，就会被复制/压缩到
 * `files/sign_photos`（含 `imported` 子目录）。这些文件以前只增不减，删除/更换照片、
 * 导入账号配置被覆盖、缓存的 objectId 失效重传后，旧文件仍永久留在磁盘上。
 *
 * 引用来源只有两类：
 * 1. 各账号 `AutoSignConfig` 中的照片本地路径（默认课程/默认签退/各时间段独立设置/默认群聊）；
 * 2. `SettingsStore` 的照片上传凭证缓存（`CachedPhotoUpload.localPath`）。
 *
 * 清理规则：目录内文件若不被任何引用指向、且最后修改时间早于 `now - graceMs`，
 * 就视为孤儿并删除。[graceMs] 用于避开“已复制进目录、但还没写入配置”的正在编辑中的照片
 * 以及正在进行上传的临时文件。
 */
object SignPhotoStorage {
    private const val TAG = "SignPhotoStorage"

    /** 正在编辑（选好照片尚未点保存）时的保护窗口。 */
    const val DEFAULT_GRACE_MS = 60L * 60L * 1000L

    /** 照片根目录：`files/sign_photos`。 */
    fun dir(ctx: Context): File = File(ctx.filesDir, "sign_photos")

    /** 统一成规范绝对路径，避免相对路径/重复分隔符导致误判。 */
    fun canonicalPath(path: String): String {
        val raw = path.trim()
        if (raw.isEmpty()) return ""
        return runCatching { File(raw).canonicalPath }.getOrElse { File(raw).absolutePath }
    }

    /** 收集一份自动签到配置里引用的所有照片本地路径。 */
    fun collectConfigPhotoPaths(config: AutoSignConfig, out: MutableSet<String>) {
        fun add(path: String?) {
            val c = canonicalPath(path.orEmpty())
            if (c.isNotEmpty()) out += c
        }
        fun addCourse(cs: CourseSignSettings?) {
            if (cs == null) return
            add(cs.photoLocalPath)
            add(cs.signOutPolicy.photoLocalPath)
        }
        fun addGroup(gs: GroupSignSettings?) {
            add(gs?.photoLocalPath)
        }
        addCourse(config.defaultCourse)
        addGroup(config.defaultGroup)
        config.slots.forEach { slot ->
            addCourse(slot.courseSettings)
            addGroup(slot.groupSettings)
        }
    }

    /**
     * 清理 `files/sign_photos`（含 `imported`）中没有任何引用的旧文件。
     *
     * @param referencedPaths 所有仍被配置或上传缓存引用的本地路径集合
     * @param graceMs 新文件保护窗口，默认 60 分钟
     * @return (删除文件数, 释放字节数)
     */
    fun cleanupOrphanFiles(
        ctx: Context,
        referencedPaths: Set<String>,
        graceMs: Long = DEFAULT_GRACE_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Int, Long> {
        val root = dir(ctx)
        if (!root.exists() || !root.isDirectory) return 0 to 0L
        val refs = HashSet<String>(referencedPaths.size * 2)
        referencedPaths.forEach { p ->
            val c = canonicalPath(p)
            if (c.isNotEmpty()) refs += c
        }
        var removed = 0
        var freed = 0L
        val files = root.walkTopDown()
            .onEnter { dir ->
                // 只遍历照片根目录及其子目录（imported 等）
                dir == root || dir.canonicalPath.startsWith(root.canonicalPath + File.separator)
            }
            .filter { it.isFile }
        for (f in files) {
            val name = f.name
            if (name.startsWith(".") || name.endsWith(".tmp") || name.endsWith(".part")) continue
            val cp = runCatching { f.canonicalPath }.getOrElse { f.absolutePath }
            if (cp in refs) continue
            if (nowMs - f.lastModified() < graceMs) continue
            val len = f.length()
            val ok = runCatching { f.delete() }.getOrDefault(false)
            if (ok) {
                removed += 1
                freed += len
            }
        }
        if (removed > 0) {
            runCatching { Log.i(TAG, "cleaned $removed orphan sign photos, freed $freed bytes") }
        }
        return removed to freed
    }

    /** 便捷入口：基于 SettingsStore 汇总出的全部引用做清理（调用方自行切到 IO 线程）。 */
    suspend fun cleanupOrphanFiles(ctx: Context, settings: SettingsStore): Pair<Int, Long> {
        val refs = runCatching { settings.allReferencedPhotoPaths() }
            .getOrDefault(emptySet())
        return cleanupOrphanFiles(ctx, refs)
    }
}