package com.cx.sign.data

import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.DeviceRiskGuard
import com.cx.sign.network.PanUploadBlockedException
import com.cx.sign.network.PanToken
import com.cx.sign.network.RequestPacer
import com.cx.sign.network.RiskGuardPausedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 图库照片「预上传云盘并复用 objectId」管理器（方案A）。
 *
 * 目标：图库图片导入时（或手动触发）一次性上传到学习通云盘并记录 objectId；
 * 之后每次拍照签到选到这张图，直接复用该 objectId，不再重复上传，避免云盘被反复占满。
 *
 * 防风控设计（本管理器只做「慢速、串行、拟人」上传，绝不开启加速窗口）：
 * 1. 串行：同一时间只上传一张，逐张 await；
 * 2. 限流：复用全局 [RequestPacer]（OkHttp 拦截器对每个请求自动 awaitTurn，带随机长停顿与预算控制）；
 *    每张之间再额外 humanDelay(1600~3400ms)，整批最多 [MAX_BATCH_UPLOAD] 张；
 * 3. 不越权：不调用 beginManualWindow / beginFastWindow / enterEmergency，不使用手动放行；
 * 4. 尊重风控：开始前与每张前检查 DeviceRiskGuard.pauseRemainingMs，处于风控暂停期直接停止；
 * 5. 失败即停：遇到云盘受限（未实名/超限）或连续失败立即停止后续上传，避免对服务端刷请求；
 * 6. 本地预检：图片必须存在、非空、且 <50KB（保证与图库压缩策略一致）。
 */
object GalleryCloudUploadManager {

    /** 单次批量上传的图片数量上限，防止误选大量图片造成长时间连续请求。 */
    const val MAX_BATCH_UPLOAD = 30

    private const val GAP_MIN_MS = 1600L
    private const val GAP_MAX_MS = 3400L

    enum class OutcomeState {
        /** 本次上传成功，拿到新的 objectId */
        SUCCESS,
        /** 本地已有同 hash 的有效映射，跳过未联网 */
        REUSED,
        /** 云盘受限（未实名/容量超限等） */
        BLOCKED,
        /** 设备/账号处于风控暂停期，停止上传 */
        RISK_PAUSED,
        /** 网络或其它错误导致失败 */
        FAILED,
        /** 因前序失败/超限而跳过 */
        SKIPPED
    }

    data class GalleryUploadOutcome(
        val imageId: String,
        val state: OutcomeState,
        val upload: GalleryCloudUpload? = null,
        val message: String = ""
    )

    data class GalleryUploadProgress(
        val done: Int,
        val total: Int,
        val imageId: String,
        val state: OutcomeState,
        val message: String = ""
    )

    data class GalleryBatchUploadResult(
        val outcomes: List<GalleryUploadOutcome> = emptyList(),
        /** 批量开始前的整体预检错误（无网络等）；非空时未发出任何请求 */
        val precheckError: String = ""
    ) {
        val successCount: Int get() = outcomes.count { it.state == OutcomeState.SUCCESS }
        val reusedCount: Int get() = outcomes.count { it.state == OutcomeState.REUSED }
        val blockedCount: Int get() = outcomes.count { it.state == OutcomeState.BLOCKED }
        val failedCount: Int get() = outcomes.count { it.state == OutcomeState.FAILED }
        val skippedCount: Int get() = outcomes.count { it.state == OutcomeState.SKIPPED }
        val riskPausedCount: Int get() = outcomes.count { it.state == OutcomeState.RISK_PAUSED }
    }

    /** 把批量上传结果整理成给用户看的一句话摘要（界面提示用）。 */
    fun summarize(result: GalleryBatchUploadResult, truncated: Boolean = false): String {
        if (result.precheckError.isNotBlank()) return result.precheckError
        val parts = ArrayList<String>()
        if (result.successCount > 0) parts += "云盘上传成功 ${result.successCount} 张"
        if (result.reusedCount > 0) parts += "已有 ${result.reusedCount} 张云盘凭证（未重复上传）"
        if (result.blockedCount > 0) {
            val msg = result.outcomes.firstOrNull { it.state == OutcomeState.BLOCKED }?.message.orEmpty()
            parts += msg.ifBlank { "云盘上传受限" }
        }
        if (result.riskPausedCount > 0) {
            val msg = result.outcomes.firstOrNull { it.state == OutcomeState.RISK_PAUSED }?.message.orEmpty()
            parts += msg.ifBlank { "当前账号处于风控保护暂停期，已停止上传" }
        }
        if (result.failedCount > 0) {
            val firstErr = result.outcomes.firstOrNull { it.state == OutcomeState.FAILED }?.message.orEmpty()
            parts += if (firstErr.isNotBlank()) "上传失败 ${result.failedCount} 张：$firstErr" else "上传失败 ${result.failedCount} 张"
        }
        if (result.skippedCount > 0) parts += "已跳过 ${result.skippedCount} 张"
        if (truncated) parts += "单次最多上传 $MAX_BATCH_UPLOAD 张，其余请分批选择后上传"
        return parts.joinToString("；").ifBlank { "没有需要上传的图片" }
    }

    /**
     * 逐张上传图库图片到学习通云盘并写入 GalleryCloudUpload 映射。
     * 调用方应保证传入的 [images] 属于本地图库；本函数不抛出网络异常，全部转成 outcome 返回。
     */
    suspend fun uploadImages(
        client: CxClient,
        accountKey: String,
        uid: String,
        galleryStore: LocalGalleryStore,
        images: List<LocalGalleryImage>,
        onProgress: (GalleryUploadProgress) -> Unit = {}
    ): GalleryBatchUploadResult {
        val acc = accountKey.trim()
        if (acc.isEmpty()) return GalleryBatchUploadResult(precheckError = "当前账号未登录，无法上传云盘")
        if (images.isEmpty()) return GalleryBatchUploadResult()
        if (!CxHttpClient.isNetworkAvailable()) {
            return GalleryBatchUploadResult(precheckError = "设备当前没有可用网络（Wi-Fi / 移动数据未连接），请连上网络后再上传")
        }
        val settings = com.cx.sign.CxApp.instance.settings
        val total = images.size
        val outcomes = ArrayList<GalleryUploadOutcome>(total)
        var done = 0
        var panToken: PanToken? = null
        var consecutiveFailures = 0
        var stopReason: OutcomeState? = null
        var stopMessage = ""

        fun report(imageId: String, state: OutcomeState, message: String = "") {
            done++
            onProgress(GalleryUploadProgress(done = done, total = total, imageId = imageId, state = state, message = message))
        }

        // 开始前先尊重风控暂停
        val pauseBefore = DeviceRiskGuard.pauseRemainingMs(acc)
        if (pauseBefore > 0L) {
            val msg = "当前账号处于风控保护暂停期（剩余 ${RiskGuardPausedException.formatRemaining(pauseBefore)}），已暂停上传，请稍后再试"
            images.forEach { img ->
                val out = GalleryUploadOutcome(img.id, OutcomeState.RISK_PAUSED, message = msg)
                outcomes += out
                report(img.id, OutcomeState.RISK_PAUSED, msg)
            }
            return GalleryBatchUploadResult(outcomes)
        }

        // 整批只取一次 pan token（减少一次 GET 请求）；上传失败不做自动重试，避免非幂等上传产生重复文件
        suspend fun ensureToken(): PanToken {
            val old = panToken
            if (old != null && old.token.isNotBlank()) return old
            val fresh = client.getPanToken()
            panToken = fresh
            return fresh
        }

        // 轻微初始拟人等待
        RequestPacer.humanDelay(acc, 500L, 1200L)

        for ((index, image) in images.withIndex()) {
            if (stopReason != null) {
                val out = GalleryUploadOutcome(image.id, stopReason!!, message = stopMessage)
                outcomes += out
                report(image.id, stopReason!!, stopMessage)
                continue
            }
            val pauseNow = DeviceRiskGuard.pauseRemainingMs(acc)
            if (pauseNow > 0L) {
                stopReason = OutcomeState.RISK_PAUSED
                stopMessage = "当前账号处于风控保护暂停期（剩余 ${RiskGuardPausedException.formatRemaining(pauseNow)}），已停止后续上传"
                val out = GalleryUploadOutcome(image.id, OutcomeState.RISK_PAUSED, message = stopMessage)
                outcomes += out
                report(image.id, OutcomeState.RISK_PAUSED, stopMessage)
                continue
            }

            val file: File = galleryStore.fileOf(image)
            val localCheck = withContext(Dispatchers.IO) {
                when {
                    !file.exists() -> "图片文件不存在，请重新导入"
                    file.length() <= 0L -> "图片文件为空，请重新导入"
                    file.length() >= GalleryImageCompressor.MAX_GALLERY_IMAGE_BYTES ->
                        "图片超过 50KB（${(file.length() + 1023) / 1024}KB），请重新导入以自动压缩"
                    else -> ""
                }
            }
            if (localCheck.isNotEmpty()) {
                val out = GalleryUploadOutcome(image.id, OutcomeState.FAILED, message = localCheck)
                outcomes += out
                report(image.id, OutcomeState.FAILED, localCheck)
                consecutiveFailures++
                if (consecutiveFailures >= 2) {
                    stopReason = OutcomeState.SKIPPED
                    stopMessage = "连续失败，已停止后续上传"
                }
                continue
            }

            val sourceHash = withContext(Dispatchers.IO) { runCatching { sha256Hex(file) }.getOrDefault("") }
            if (sourceHash.isBlank()) {
                val msg = "读取图片内容失败，请重新导入"
                val out = GalleryUploadOutcome(image.id, OutcomeState.FAILED, message = msg)
                outcomes += out
                report(image.id, OutcomeState.FAILED, msg)
                continue
            }

            // 账号级互斥：与手动选图、自动签到失效重传共用同一把锁，避免“先查后传”并发重复上传。
            // 上传本身非幂等，只尝试一次；失败只记录结果，不在这里盲目重试。
            val outcome: GalleryUploadOutcome = try {
                PhotoUploadCoordinator.withAccountLock(acc) {
                    // 已有同图同 hash 的可用映射：直接复用，不发任何请求
                    val existing = settings.getGalleryCloudUpload(acc, image.id)
                    if (existing != null && existing.isUsable && existing.sourceHash == sourceHash) {
                        return@withAccountLock GalleryUploadOutcome(
                            image.id,
                            OutcomeState.REUSED,
                            upload = existing,
                            message = "已上传过云盘，复用现有凭证"
                        )
                    }
                    // 映射已明确标记失效（同 hash）时，不能再用旧 hash 缓存里的同一个 objectId 复活失效凭证。
                    val mappingMarkedInvalid = existing != null &&
                        existing.status == GalleryCloudUpload.STATUS_INVALID &&
                        (existing.sourceHash.isBlank() || existing.sourceHash == sourceHash)
                    if (mappingMarkedInvalid) {
                        val staleOid = existing?.objectId.orEmpty()
                        runCatching { settings.removeCachedPhotoUpload(acc, sourceHash, staleOid) }
                        if (staleOid.isNotBlank()) {
                            runCatching { settings.removeCachedPhotoUploadByObjectId(acc, staleOid) }
                        }
                    }
                    // 兼容旧版只写入 hash 缓存、尚未回填图库映射的情况：直接复用缓存 objectId 并补写映射
                    val cached = if (!mappingMarkedInvalid) {
                        settings.getCachedPhotoUpload(acc, sourceHash)
                    } else null
                    if (cached != null && cached.objectId.isNotBlank()) {
                        val now = System.currentTimeMillis()
                        val record = GalleryCloudUpload(
                            accountKey = acc,
                            imageId = image.id,
                            sourceHash = sourceHash,
                            objectId = cached.objectId,
                            status = GalleryCloudUpload.STATUS_OK,
                            uploadedAtMs = now,
                            lastCheckedAtMs = now,
                            uploadedBytes = file.length(),
                            message = ""
                        )
                        runCatching { settings.putGalleryCloudUpload(record) }
                        return@withAccountLock GalleryUploadOutcome(
                            image.id,
                            OutcomeState.REUSED,
                            upload = record,
                            message = "复用已有云盘凭证，未重复上传"
                        )
                    }

                    if (index > 0) {
                        // 逐张之间的拟人停顿（叠加 OkHttp 拦截器内部的请求节流）
                        RequestPacer.humanDelay(acc, GAP_MIN_MS, GAP_MAX_MS)
                    }
                    val token = ensureToken()
                    val puid = token.puid.ifBlank { uid }
                    val filename = "gallery_${image.id.take(12)}.${file.extension.ifBlank { "jpg" }}"
                    val objectId = client.uploadToPan(token, puid, file, filename)
                    if (objectId.isBlank()) {
                        throw IllegalStateException("云盘未返回文件凭证")
                    }
                    val now = System.currentTimeMillis()
                    val record = GalleryCloudUpload(
                        accountKey = acc,
                        imageId = image.id,
                        sourceHash = sourceHash,
                        objectId = objectId,
                        status = GalleryCloudUpload.STATUS_OK,
                        uploadedAtMs = now,
                        lastCheckedAtMs = now,
                        uploadedBytes = file.length(),
                        message = ""
                    )
                    settings.putGalleryCloudUpload(record)
                    // 双写旧缓存，兼容其它入口（按 sourceHash 复用）；不保留额外 sign_photos 副本
                    runCatching {
                        settings.putCachedPhotoUpload(acc, sourceHash, objectId, file.absolutePath)
                    }
                    GalleryUploadOutcome(image.id, OutcomeState.SUCCESS, upload = record, message = "已上传云盘")
                }
            } catch (e: PanUploadBlockedException) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "学习通云盘上传受限（未实名或容量超限）"
                runCatching { settings.markGalleryCloudUploadBlocked(acc, image.id, sourceHash, msg) }
                outcomes += GalleryUploadOutcome(image.id, OutcomeState.BLOCKED, message = msg)
                report(image.id, OutcomeState.BLOCKED, msg)
                stopReason = OutcomeState.SKIPPED
                stopMessage = "云盘上传受限，已停止后续上传"
                continue
            } catch (e: RiskGuardPausedException) {
                val msg = "当前账号处于风控保护暂停期（剩余 ${RiskGuardPausedException.formatRemaining(e.remainingMs)}）"
                outcomes += GalleryUploadOutcome(image.id, OutcomeState.RISK_PAUSED, message = msg)
                report(image.id, OutcomeState.RISK_PAUSED, msg)
                stopReason = OutcomeState.RISK_PAUSED
                stopMessage = msg
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                GalleryUploadOutcome(
                    image.id,
                    OutcomeState.FAILED,
                    message = e.message?.takeIf { it.isNotBlank() } ?: "云盘上传失败"
                )
            }

            outcomes += outcome
            report(image.id, outcome.state, outcome.message)
            when (outcome.state) {
                OutcomeState.REUSED -> consecutiveFailures = 0
                OutcomeState.SUCCESS -> consecutiveFailures = 0
                else -> {
                    consecutiveFailures++
                    if (consecutiveFailures >= 2) {
                        stopReason = OutcomeState.SKIPPED
                        stopMessage = "连续失败，已停止后续上传"
                    }
                }
            }
        }
        return GalleryBatchUploadResult(outcomes)
    }
}