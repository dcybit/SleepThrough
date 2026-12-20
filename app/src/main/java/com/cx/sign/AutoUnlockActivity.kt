package com.cx.sign

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager

/**
 * 透明解锁辅助页：由自动签到服务在检测到进行中的课程签到时拉起。
 *
 * 仅用于点亮屏幕并尝试解除无密码/滑动锁屏；不展示任何界面，刷新结束后由服务关闭。
 */
class AutoUnlockActivity : Activity() {

    companion object {
        @Volatile
        private var current: AutoUnlockActivity? = null

        fun finishIfShowing() {
            current?.let { act ->
                act.runOnUiThread {
                    runCatching { if (!act.isFinishing) act.finish() }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        val km = getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true && !km.isKeyguardSecure) {
            runCatching { km.requestDismissKeyguard(this, null) }
        }
        // 兜底：避免异常情况下透明页长期驻留
        Handler(Looper.getMainLooper()).postDelayed({
            if (current === this && !isFinishing) finish()
        }, 30_000L)
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }
}
