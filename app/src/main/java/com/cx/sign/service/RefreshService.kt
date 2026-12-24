package com.cx.sign.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.cx.sign.CxApp
import com.cx.sign.MainActivity
import com.cx.sign.R
import com.cx.sign.data.AccountCookieStore
import com.cx.sign.data.SavedAccount
import com.cx.sign.network.CxClient
import com.cx.sign.network.CxHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.random.Random

/**
 * 多账号自动签到前台服务。
 *
 * 一个前台服务 + 每个已启用自动签到的账号各自独立的 [AutoSignWorker]：
 * - 每个账号使用独立的 Cookie 会话、独立的每周计划配置、独立的课程/群聊/签退状态；
 * - 账号选择页可逐个账号独立启用/关闭自动签到，切换账号不会改变其他账号的设置；
 * - 已启用账号的 phone 集合保存在 SettingsStore，服务被系统回收后可自动恢复；
 * - 用户手动划掉最近任务 / 在通知栏点停止时，清除所有账号的启用标记，自动签到立即失效；
 * - 不再用 appTasks 轮询判断任务是否被清理，避免按返回键/厂商 ROM 差异导致误停；
 * - 唤醒锁按屏幕状态按需持有：亮屏时释放，仅息屏后台期间持有并每 5 分钟续期（15 分钟超时保护）。
 */
class RefreshService : Service() {

    companion object {
        const val CHANNEL_ID = "cx_refresh"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.cx.sign.action.START_AUTO"
        const val ACTION_STOP = "com.cx.sign.action.STOP"
        private const val PREFS_NAME = "cx_auto_sign_prefs"
        private const val KEY_AUTO_ENABLED = "auto_enabled"
        private const val WAKE_LOCK_TIMEOUT_MS = 15 * 60 * 1000L
        private const val POWER_KEEPER_INTERVAL_MS = 5 * 60 * 1000L
        private const val WORKER_STABLE_RUN_MS = 60_000L
        private const val WORKER_RESTART_MAX_MS = 60_000L
        private const val TAG = "RefreshService"

        private fun setPersistedEnabled(context: Context, enabled: Boolean) {
            // 使用 commit 同步落盘：手动清后台后进程可能立即被系统杀死，apply 异步写入可能丢失导致下次打开被误恢复
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_ENABLED, enabled)
                .commit()
        }

        /** 用户开启自动签到后持久化标记：系统回收服务时可自动恢复；用户手动清后台/关闭时清除。 */
        fun isPersistedEnabled(context: Context): Boolean =
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_ENABLED, false)

        fun startAuto(context: Context) {
            setPersistedEnabled(context, true)
            val i = Intent(context, RefreshService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        /** 停止所有账号的自动签到，并清除各账号的启用标记。 */
        fun stopAuto(context: Context) {
            setPersistedEnabled(context, false)
            runCatching {
                runBlocking { CxApp.instance.settings.clearAutoEnabledPhones() }
            }
            AutoSignRuntime.clear()
            context.stopService(Intent(context, RefreshService::class.java))
        }

        /** 账号独立开关变化后调用：有任一账号启用则保持服务运行，否则停止前台服务。 */
        fun syncWithEnabled(context: Context) {
            val enabled = runCatching {
                runBlocking { CxApp.instance.settings.getAutoEnabledPhones() }
            }.getOrDefault(emptySet())
            if (enabled.isEmpty()) {
                setPersistedEnabled(context, false)
                AutoSignRuntime.clear()
                context.stopService(Intent(context, RefreshService::class.java))
            } else {
                startAuto(context)
            }
        }

        fun start(context: Context) = startAuto(context)

        fun stop(context: Context) = stopAuto(context)

        private fun maskPhone(phone: String): String =
            if (phone.length >= 7) "${phone.take(3)}****${phone.takeLast(4)}" else phone
    }

    private data class WorkerHandle(
        val worker: AutoSignWorker,
        val job: Job
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var supervisorJob: Job? = null
    private var powerKeeperJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenReceiverRegistered = false

    private val lock = Any()
    private val workers = mutableMapOf<String, WorkerHandle>()
    private val workerNames = mutableMapOf<String, String>()
    private val workerTexts = ConcurrentHashMap<String, String>()
    private val restartJobs = ConcurrentHashMap<String, Job>()
    private val workerRestartAttempts = ConcurrentHashMap<String, Int>()
    private val workerStartedAt = ConcurrentHashMap<String, Long>()

    @Volatile
    private var stopping = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF,
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> syncWakeLockForPowerState()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.refresh_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                setSound(null, null)
            }
            nm?.createNotificationChannel(channel)
        }
        registerScreenReceiver()
    }

    private fun buildNotification(text: String): Notification {
        val notifyIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            this, 0, notifyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, RefreshService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.refresh_notification_title))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.refresh_stop_action),
                stopPi
            )
            .build()
    }

    private fun updateNotification(text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    private fun updateSummaryNotification() {
        if (stopping) return
        val statuses = AutoSignRuntime.statuses.value
        val keys: List<String>
        val names: Map<String, String>
        synchronized(lock) {
            keys = workers.keys.toList()
            names = workerNames.toMap()
        }
        val allKeys = (keys + workerTexts.keys).distinct()
        val parts = allKeys.mapNotNull { phone ->
            val text = workerTexts[phone] ?: statuses[phone]?.statusText
            if (text.isNullOrBlank()) null
            else "${names[phone] ?: maskPhone(phone)}：$text"
        }
        val text = when {
            parts.isEmpty() -> "正在启动自动签到..."
            parts.size == 1 -> parts[0]
            else -> "${parts.size} 个账号自动签到中 · ${parts[0].take(48)}"
        }
        updateNotification(text)
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        screenReceiverRegistered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter)
            }
            true
        }.getOrDefault(false)
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { unregisterReceiver(screenReceiver) }
        screenReceiverRegistered = false
    }

    /** 亮屏时系统本身保持 CPU 唤醒，无需持有 WakeLock；息屏后后台自动签到再按需持锁。 */
    private fun syncWakeLockForPowerState() {
        val interactive = runCatching {
            getSystemService(PowerManager::class.java)?.isInteractive ?: true
        }.getOrDefault(true)
        if (interactive) releaseWakeLock() else acquireWakeLock()
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            var lockObj = wakeLock
            if (lockObj == null) {
                lockObj = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CxSign:autoSign").apply {
                    setReferenceCounted(false)
                }
                wakeLock = lockObj
            }
            // 非引用计数锁再次 acquire 不会刷新超时，先短暂 release 再 acquire，由守夜任务每 5 分钟续期
            if (lockObj.isHeld) runCatching { lockObj.release() }
            lockObj.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    private fun startPowerKeeper() {
        if (powerKeeperJob?.isActive == true) return
        powerKeeperJob = scope.launch {
            while (isActive) {
                delay(POWER_KEEPER_INTERVAL_MS)
                if (!stopping) syncWakeLockForPowerState()
            }
        }
    }

    private fun cancelWorkersAndRestarts() {
        synchronized(lock) {
            workers.values.forEach { it.job.cancel() }
            workers.clear()
            workerNames.clear()
        }
        restartJobs.values.forEach { it.cancel() }
        restartJobs.clear()
        workerRestartAttempts.clear()
        workerStartedAt.clear()
        workerTexts.clear()
    }

    /** 用户主动关闭 / 手动清理后台：同步清除持久化标记与各账号启用标记并停止服务。 */
    private fun stopByUserAndSelf() {
        stopping = true
        setPersistedEnabled(this, false)
        runCatching {
            runBlocking { CxApp.instance.settings.clearAutoEnabledPhones() }
        }
        AutoSignRuntime.clear()
        supervisorJob?.cancel()
        supervisorJob = null
        powerKeeperJob?.cancel()
        powerKeeperJob = null
        cancelWorkersAndRestarts()
        releaseWakeLock()
        unregisterScreenReceiver()
        ScreenUnlocker.end()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopByUserAndSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_START) {
            setPersistedEnabled(this, true)
        } else if (!isPersistedEnabled(this)) {
            // 用户已手动清后台或关闭自动签到：系统即使重建服务也不再恢复
            AutoSignRuntime.clear()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        stopping = false
        val restoring = action == null
        val startText = if (restoring) "系统回收服务后已自动恢复，正在继续自动签到..." else "正在启动自动签到..."
        startForeground(NOTIFICATION_ID, buildNotification(startText))
        registerScreenReceiver()
        syncWakeLockForPowerState()
        startPowerKeeper()
        if (supervisorJob?.isActive != true) {
            supervisorJob = scope.launch { superviseWorkers(restoring) }
        }
        // 删除基于 appTasks 的轮询强制停服：按返回键、厂商 ROM 任务栈实现差异都可能误判。
        // 保持前台服务运行；只有用户划掉最近任务（onTaskRemoved）或点击通知停止才结束自动签到。
        // START_STICKY：非用户主动关闭时，服务被系统回收后由系统自动重建并继续生效
        return START_STICKY
    }

    /** 持续观察“已启用自动签到的账号集合 + 账号列表”，动态增删每个账号的工作器。 */
    private suspend fun superviseWorkers(restoring: Boolean) {
        val settings = CxApp.instance.settings
        combine(settings.autoEnabledPhones, settings.accounts) { enabled, accounts -> enabled to accounts }
            .collect { (enabled, accounts) ->
                syncWorkers(enabled, accounts, restoring)
            }
    }

    private fun syncWorkers(
        enabled: Set<String>,
        accounts: List<SavedAccount>,
        restoring: Boolean,
        applyStagger: Boolean = true
    ) {
        if (stopping) return
        val accountMap = accounts.associateBy { it.phone }
        // 自动化仅对主账号生效（副账号仅支持手动签到）：即使旧数据残留启用标记也不为其启动工作器
        val target = enabled.filter { phone -> accountMap[phone]?.isMain == true }.toSet()
        val targetSorted = target.sorted()

        val removed = synchronized(lock) {
            val stale = workers.keys.filter { it !in target }
            stale.forEach { phone ->
                workers.remove(phone)?.job?.cancel()
                restartJobs.remove(phone)?.cancel()
                workerRestartAttempts.remove(phone)
                workerStartedAt.remove(phone)
                AutoSignRuntime.remove(phone)
                workerTexts.remove(phone)
                workerNames.remove(phone)
            }
            stale
        }
        restartJobs.keys.filter { it !in target }.forEach { phone ->
            restartJobs.remove(phone)?.cancel()
            workerRestartAttempts.remove(phone)
            workerTexts.remove(phone)
            AutoSignRuntime.remove(phone)
        }
        if (target.isEmpty()) {
            if (removed.isNotEmpty()) {
                Handler(Looper.getMainLooper()).post { stopServiceIfNoTarget() }
            }
            return
        }

        val startText = if (restoring) "系统回收服务后已自动恢复，正在继续自动签到..." else "正在启动自动签到..."
        for ((index, phone) in targetSorted.withIndex()) {
            val account = accountMap[phone] ?: continue
            synchronized(lock) {
                if (workers[phone]?.job?.isActive == true) return@synchronized
                // 该账号正处于异常退避重启倒计时中，等倒计时任务自行拉起，避免重复创建
                if (restartJobs[phone]?.isActive == true) return@synchronized
                AutoSignRuntime.setRunning(phone, true, startText)
                AutoSignRuntime.update(phone) {
                    it.copy(
                        inSchedule = false,
                        statusText = startText,
                        nextRefreshAt = null,
                        activeSlotId = null,
                        courseNextAt = null,
                        groupNextAt = null,
                        courseStopped = false,
                        groupStopped = false,
                        signOutNextAt = null,
                        signOutPending = 0,
                        signOutClosed = false
                    )
                }
                workerNames[phone] = account.realname.ifBlank { maskPhone(phone) }
                val settings = CxApp.instance.settings
                val cookieStore = AccountCookieStore(settings, phone, account.cookiesJson)
                // 每个账号一个独立客户端：独立 Cookie 会话 + 账号专属设备指纹（accountKey）+ 账号级请求节流
                val client = CxClient(CxHttpClient.buildClient(cookieStore, accountKey = phone), accountKey = phone)
                val worker = AutoSignWorker(this, phone, client, cookieStore) { text ->
                    workerTexts[phone] = text
                    updateSummaryNotification()
                }
                // 多账号错峰启动：按排序序号每账号间隔 5 秒 + 0~4 秒随机抖动，最多延后 30 秒；
                // 避免多个账号在服务启动/系统重启后同一时刻一起发请求
                val staggerMs = if (!applyStagger || targetSorted.size <= 1) {
                    0L
                } else {
                    val hashJitter = abs(phone.hashCode()) % 2_000L
                    val randomJitter = Random.nextLong(0L, 2_000L)
                    (index * 5_000L + hashJitter + randomJitter).coerceAtMost(30_000L)
                }
                val job = scope.launch {
                    var failure: Throwable? = null
                    try {
                        if (staggerMs > 0L) delay(staggerMs)
                        workerStartedAt[phone] = System.currentTimeMillis()
                        worker.run()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        failure = t
                        Log.e(TAG, "AutoSignWorker crashed for $phone", t)
                    } finally {
                        val failed = failure != null
                        val started = workerStartedAt.remove(phone) ?: System.currentTimeMillis()
                        val runtimeMs = System.currentTimeMillis() - started
                        onWorkerFinished(phone, currentCoroutineContext()[Job], failed, runtimeMs)
                    }
                }
                workers[phone] = WorkerHandle(worker, job)
            }
        }
        updateSummaryNotification()
    }

    private fun onWorkerFinished(
        phone: String,
        job: Job?,
        failed: Boolean = false,
        runtimeMs: Long = 0L
    ) {
        if (stopping) return
        val removed = synchronized(lock) {
            val handle = workers[phone]
            if (handle != null && (job == null || handle.job === job)) {
                workers.remove(phone)
                workerTexts.remove(phone)
                AutoSignRuntime.remove(phone)
                true
            } else false
        }
        if (!removed) return
        updateSummaryNotification()
        val enabled = runCatching {
            runBlocking { CxApp.instance.settings.getAutoEnabledPhones() }
        }.getOrDefault(emptySet())
        if (!enabled.contains(phone)) {
            workerRestartAttempts.remove(phone)
            if (enabled.isEmpty()) {
                Handler(Looper.getMainLooper()).post { stopServiceIfNoTarget() }
            }
            return
        }

        // 异常退出按 2s→4s→8s→16s→32s→60s 指数退避（运行超过 60 秒后再异常视为新的偶发故障）
        val attempts = if (failed && runtimeMs < WORKER_STABLE_RUN_MS) {
            ((workerRestartAttempts[phone] ?: 0) + 1).coerceAtMost(6)
        } else {
            0
        }
        if (failed && attempts > 0) workerRestartAttempts[phone] = attempts
        else workerRestartAttempts.remove(phone)

        val delayMs = if (failed) {
            val backoff = (2_000L shl (attempts - 1).coerceIn(0, 5)).coerceAtMost(WORKER_RESTART_MAX_MS)
            backoff + Random.nextLong(0L, 500L)
        } else {
            // 正常返回但账号仍启用（极少见），短暂等待后重新拉起，避免紧密循环
            800L
        }
        val seconds = ((delayMs + 999L) / 1000L).coerceAtLeast(1L)
        val text = if (failed) "工作器异常退出，${seconds} 秒后自动重试..." else "正在重新启动自动签到..."
        AutoSignRuntime.setRunning(phone, true, text)
        AutoSignRuntime.update(phone) {
            it.copy(
                running = true,
                statusText = text,
                nextRefreshAt = System.currentTimeMillis() + delayMs
            )
        }
        workerTexts[phone] = text
        updateSummaryNotification()

        val restartJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                delay(delayMs)
            } finally {
                restartJobs.remove(phone, currentCoroutineContext()[Job])
            }
            if (stopping) return@launch
            val enabledNow = runCatching {
                runBlocking { CxApp.instance.settings.getAutoEnabledPhones() }
            }.getOrDefault(emptySet())
            if (!enabledNow.contains(phone)) {
                workerRestartAttempts.remove(phone)
                workerTexts.remove(phone)
                AutoSignRuntime.remove(phone)
                updateSummaryNotification()
                return@launch
            }
            val accounts = runCatching { CxApp.instance.settings.accounts.first() }.getOrDefault(emptyList())
            syncWorkers(enabledNow, accounts, restoring = false, applyStagger = false)
        }
        restartJobs[phone] = restartJob
        restartJob.start()
    }

    private fun stopServiceIfNoTarget() {
        if (stopping) return
        val hasActive = synchronized(lock) { workers.values.any { it.job.isActive } }
        if (hasActive) return
        if (restartJobs.values.any { it.isActive }) return
        val enabled = runCatching {
            runBlocking { CxApp.instance.settings.getAutoEnabledPhones() }
        }.getOrDefault(emptySet())
        if (enabled.isNotEmpty()) {
            scope.launch {
                val accounts = runCatching { CxApp.instance.settings.accounts.first() }.getOrDefault(emptyList())
                syncWorkers(enabled, accounts, restoring = false, applyStagger = false)
            }
            return
        }
        stopping = true
        setPersistedEnabled(this, false)
        AutoSignRuntime.clear()
        supervisorJob?.cancel()
        supervisorJob = null
        powerKeeperJob?.cancel()
        powerKeeperJob = null
        cancelWorkersAndRestarts()
        releaseWakeLock()
        unregisterScreenReceiver()
        ScreenUnlocker.end()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 按返回键退出 Activity 也会走到这里时不应误停自动签到；仅把「从最近任务清理/划掉」视为用户手动清后台
        if (MainActivity.lastExitWasBackFinish) {
            super.onTaskRemoved(rootIntent)
            return
        }
        // 用户手动清理后台 / 划掉任务：同步清除持久化标记并停止，自动签到立即失效且不会被系统恢复
        stopByUserAndSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopping = true
        supervisorJob?.cancel()
        supervisorJob = null
        powerKeeperJob?.cancel()
        powerKeeperJob = null
        cancelWorkersAndRestarts()
        releaseWakeLock()
        unregisterScreenReceiver()
        ScreenUnlocker.end()
        if (!isPersistedEnabled(this)) {
            AutoSignRuntime.clear()
        } else {
            // 系统回收服务（非用户手动清后台）：保留各账号运行标记，等待 START_STICKY 自动恢复
            val enabled = runCatching {
                runBlocking { CxApp.instance.settings.getAutoEnabledPhones() }
            }.getOrDefault(emptySet())
            enabled.forEach { phone ->
                AutoSignRuntime.update(phone) {
                    it.copy(
                        running = true,
                        statusText = "服务被系统回收，正在等待系统自动恢复...",
                        nextRefreshAt = null,
                        courseNextAt = null,
                        groupNextAt = null,
                        signOutNextAt = null
                    )
                }
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}