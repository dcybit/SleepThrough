package com.cx.sign.service

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.cx.sign.AutoUnlockActivity

/**
 * 息屏自动唤醒 / 解锁辅助。
 *
 * - 通过 FULL_WAKE_LOCK + ACQUIRE_CAUSES_WAKEUP 点亮屏幕，并保持屏幕在本次刷新期间不熄灭；
 * - 无密码/滑动锁屏：通过 KeyguardManager 的 KeyguardLock + 透明 Activity 的
 *   requestDismissKeyguard 自动解除锁屏；
 * - 设置了 PIN / 图案 / 密码的安全锁屏：Android 系统不允许普通应用静默绕过，
 *   此时仍会在锁屏状态下完成所有网络签到请求（无需用户操作），屏幕解锁需要系统凭证。
 */
object ScreenUnlocker {

    private var screenWakeLock: PowerManager.WakeLock? = null
    private var keyguardLock: KeyguardManager.KeyguardLock? = null

    fun begin(context: Context) {
        val pm = context.getSystemService(PowerManager::class.java)
        runCatching {
            if (screenWakeLock?.isHeld != true) {
                @Suppress("DEPRECATION")
                screenWakeLock = pm?.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "CxSign:screenUnlock"
                )?.apply {
                    setReferenceCounted(false)
                    acquire(120_000L)
                }
            }
        }

        val km = context.getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true && !km.isKeyguardSecure) {
            runCatching {
                if (keyguardLock == null) {
                    @Suppress("DEPRECATION")
                    keyguardLock = km.newKeyguardLock("CxSign:autoUnlock")
                    keyguardLock?.disableKeyguard()
                }
            }
        }

        runCatching {
            val intent = Intent(context, AutoUnlockActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
            context.startActivity(intent)
        }
    }

    fun end() {
        AutoUnlockActivity.finishIfShowing()
        runCatching { keyguardLock?.reenableKeyguard() }
        keyguardLock = null
        runCatching {
            screenWakeLock?.let { if (it.isHeld) it.release() }
        }
        screenWakeLock = null
    }
}
