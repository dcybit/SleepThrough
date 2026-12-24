package com.cx.sign

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.cx.sign.data.GroupRefreshSession
import com.cx.sign.data.LocalGalleryImage
import com.cx.sign.data.SignPhotoStorage
import com.cx.sign.network.CxClient
import com.cx.sign.service.AutoSignRuntime
import com.cx.sign.service.RefreshService
import com.cx.sign.ui.HomeScreen
import com.cx.sign.ui.LocalGalleryPickerDialog
import com.cx.sign.ui.LoginScreen
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.CxTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {

    lateinit var client: CxClient
    var photoPicked = false
    var photoResultUri: Uri? = null

    private val photoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        // 取消选择时 uri 为 null，也要把 picked 置为 true，避免调用方一直等到超时
        photoResultUri = uri
        photoPicked = true
    }

    fun openPhotoPicker() {
        photoResultUri = null
        photoPicked = false
        photoLauncher.launch("image/*")
    }

    /** 当前正在等待用户从应用本地图库选图；非空时 CxRoot 展示 LocalGalleryPickerDialog。 */
    private var pendingGalleryPick by mutableStateOf<CompletableDeferred<LocalGalleryImage?>?>(null)

    /** 图库选图弹窗空状态点击“去设置导入图片”时置为 true，由 HomeScreen 消费并直接打开设置页。 */
    var openSettingsRequest by mutableStateOf(false)

    val hasPendingGalleryPick: Boolean
        get() = pendingGalleryPick != null

    /** 挂起等待用户从软件本地图库选择一张图片；取消或超时返回 null。 */
    suspend fun pickLocalGalleryImage(): LocalGalleryImage? {
        val deferred = CompletableDeferred<LocalGalleryImage?>()
        withContext(Dispatchers.Main.immediate) {
            val previous = pendingGalleryPick
            pendingGalleryPick = deferred
            if (previous != null && !previous.isCompleted) previous.complete(null)
        }
        return try {
            withTimeoutOrNull(300_000L) { deferred.await() }
        } catch (e: CancellationException) {
            throw e
        } finally {
            runCatching {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (pendingGalleryPick === deferred) pendingGalleryPick = null
                    if (!deferred.isCompleted) deferred.complete(null)
                }
            }
        }
    }

    fun completeGalleryPick(image: LocalGalleryImage?) {
        val deferred = pendingGalleryPick
        pendingGalleryPick = null
        if (deferred != null && !deferred.isCompleted) deferred.complete(image)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        client = CxClient()
        // 全新的 App 任务/进程入口：重置本次运行周期内的群聊自动刷新与列表缓存。
        // 系统因配置变更/后台回收而重建（savedInstanceState != null）时保留，避免同一次运行内重复自动刷新。
        if (savedInstanceState == null) {
            GroupRefreshSession.reset()
        }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        // 冷启动时用开屏图铺满窗口背景（精确 centerCrop，与 Compose 层裁剪方式一致），
        // 避免系统首帧黑屏；开屏结束后清除，避免透出到其他界面。
        applySplashWindowBackground()

        // 迁移旧版单账号配置，并把当前账号的 cookie 恢复到内存
        runBlocking {
            CxApp.instance.settings.migrateLegacyIfNeeded()
            val init = CxApp.instance.settings.state.first()
            CxApp.instance.cookieStore.restore(init.cookiesJson)
            // 旧版全局自动签到开启状态迁移到当前账号（按账号独立启用集合）
            if (RefreshService.isPersistedEnabled(this@MainActivity) &&
                CxApp.instance.settings.getAutoEnabledPhones().isEmpty() &&
                init.phone.isNotBlank()
            ) {
                CxApp.instance.settings.setAutoSignEnabled(init.phone, true)
            }
            // 冷启动清理 files/sign_photos 中已无任何配置/缓存引用的旧照片（保留最近 60 分钟的，避免误删正在编辑中的照片）
            withContext(Dispatchers.IO) {
                // 存量图库迁移：历史导入的图片若 >=50KB，启动时压缩到 50KB 以内（幂等，已合格的图片直接跳过）
                runCatching { CxApp.instance.gallery.ensureAllImagesUnderLimit() }
                // 冷启动清理 files/sign_photos 中已无任何配置/缓存引用的旧照片（保留最近 60 分钟的，避免误删正在编辑中的照片）
                runCatching { SignPhotoStorage.cleanupOrphanFiles(this@MainActivity, CxApp.instance.settings) }
            }
        }
        // 未手动清理后台时保持/恢复自动签到：若持久化标记仍在但前台服务未运行（系统回收、厂商清理等），
// 重新拉起服务；手动划掉最近任务时 RefreshService.onTaskRemoved 已清除标记，不会在这里被误恢复。
        // 不再在“全新任务启动”时无条件 stopAuto：系统重建任务栈、从桌面重新打开都不应误判为用户关闭。
        val autoPersisted = RefreshService.isPersistedEnabled(this)
        val autoRunning = AutoSignRuntime.anyRunning()
        if (autoPersisted && !autoRunning) {
            runCatching { RefreshService.startAuto(this) }
        }

        setContent {
            CxTheme {
                var showSplash by rememberSaveable { mutableStateOf(true) }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(CxColors.Background)
                ) {
                    if (showSplash) {
                        CxSplash(onFinished = { showSplash = false })
                    } else {
                        LaunchedEffect(Unit) { clearSplashWindowBackground() }
                        CxRoot(activity = this@MainActivity)
                    }
                }
            }
        }
    }

    /** 按屏幕尺寸对开屏图做 centerCrop，作为冷启动窗口背景，与 Compose 的 ContentScale.Crop 一致。 */
    private fun applySplashWindowBackground() {
        val src = BitmapFactory.decodeResource(resources, R.drawable.splash) ?: return
        val dm = resources.displayMetrics
        val targetW = dm.widthPixels
        val targetH = dm.heightPixels
        if (targetW <= 0 || targetH <= 0) return
        val scale = maxOf(targetW.toFloat() / src.width, targetH.toFloat() / src.height)
        val scaledW = (src.width * scale).toInt()
        val scaledH = (src.height * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(src, scaledW, scaledH, true)
        val left = (scaledW - targetW) / 2
        val top = (scaledH - targetH) / 2
        val cropped = Bitmap.createBitmap(scaled, left, top, targetW, targetH)
        window.setBackgroundDrawable(BitmapDrawable(resources, cropped))
    }

    /** 开屏结束后把窗口背景恢复为纯黑。 */
    private fun clearSplashWindowBackground() {
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
    }

    override fun onStart() {
        super.onStart()
        lastExitWasBackFinish = false
    }

    override fun onStop() {
        super.onStop()
        // 区分「返回键正常退出」与「到最近任务里划掉 App」：后者 isFinishing=false，onTaskRemoved 应停服
        lastExitWasBackFinish = isFinishing && !isChangingConfigurations
    }

    override fun onDestroy() {
        super.onDestroy()
        pendingGalleryPick?.takeIf { !it.isCompleted }?.complete(null)
        pendingGalleryPick = null
    }

    companion object {
        @Volatile var instance: MainActivity? = null

        /** 最近一次离开前台是否由返回键正常退出触发，用于避免 onTaskRemoved 误停自动签到。 */
        @Volatile var lastExitWasBackFinish: Boolean = false
    }
}

@Composable
private fun CxSplash(onFinished: () -> Unit) {
    var visible by remember { mutableStateOf(true) }
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(320),
        label = "splash_fade"
    )
    Box(Modifier.fillMaxSize().background(CxColors.Background)) {
        Image(
            painter = painterResource(R.drawable.splash),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().alpha(alpha),
            contentScale = ContentScale.Crop
        )
    }
    LaunchedEffect(Unit) {
        delay(1600)
        visible = false
        delay(340)
        onFinished()
    }
}

@Composable
private fun CxRoot(activity: MainActivity) {
    val settings = CxApp.instance.settings
    val state by settings.state.collectAsState(initial = null)
    val accounts by settings.accounts.collectAsState(initial = emptyList())
    var addingAccount by rememberSaveable { mutableStateOf(false) }

    val current = state
    if (current == null) {
        Box(Modifier.fillMaxSize().background(CxColors.Background))
        return
    }

    val loggedIn = current.phone.isNotBlank() && current.password.isNotBlank()
    // 添加账号过程中即使短暂清空会话，也保持同一个 LoginScreen 实例，避免输入与 loading 状态丢失
    val showLogin = addingAccount || !loggedIn

    if (showLogin) {
        LoginScreen(
            canGoBack = addingAccount,
            onBack = { addingAccount = false },
            onDone = { addingAccount = false }
        )
    } else {
        key(current.phone) {
            HomeScreen(
                accountState = current,
                accounts = accounts,
                context = activity,
                onPickPhoto = { activity.openPhotoPicker() },
                onAddAccount = { addingAccount = true },
                openSettingsRequest = activity.openSettingsRequest,
                onOpenSettingsHandled = { activity.openSettingsRequest = false }
            )
        }
    }
    if (activity.hasPendingGalleryPick) {
        LocalGalleryPickerDialog(
            onPicked = { image -> activity.completeGalleryPick(image) },
            onDismiss = { activity.completeGalleryPick(null) },
            onOpenSettings = {
                activity.completeGalleryPick(null)
                activity.openSettingsRequest = true
            }
        )
    }
}
