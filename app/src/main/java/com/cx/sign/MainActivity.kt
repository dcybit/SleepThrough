package com.cx.sign

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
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
import com.cx.sign.network.CxClient
import com.cx.sign.service.AutoSignRuntime
import com.cx.sign.service.RefreshService
import com.cx.sign.ui.HomeScreen
import com.cx.sign.ui.LoginScreen
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.CxTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {

    lateinit var client: CxClient
    var photoPicked = false
    var photoResultUri: android.net.Uri? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        client = CxClient()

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
        }
        // 任务恢复（系统回收进程后重新打开原任务）：继续恢复未失效的前台服务；
        // 全新任务（手动划掉最近任务 / 强制停止后重开）：即使白名单下服务残留或标记未清，也立即判定用户已关闭并失效。
        val autoPersisted = RefreshService.isPersistedEnabled(this)
        val autoRunning = AutoSignRuntime.status.value.running
        if (savedInstanceState != null) {
            if (autoPersisted && !autoRunning) {
                runCatching { RefreshService.startAuto(this) }
            }
        } else if (autoPersisted || autoRunning) {
            runCatching { RefreshService.stopAuto(this) }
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

    override fun onDestroy() {
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: MainActivity? = null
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
                onAddAccount = { addingAccount = true }
            )
        }
    }
}
