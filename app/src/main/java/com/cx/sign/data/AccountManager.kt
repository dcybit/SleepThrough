package com.cx.sign.data

import com.cx.sign.CxApp
import kotlinx.coroutines.flow.first

/**
 * 多账号与 cookie 内存的协调层：
 * 切换 / 删除账号时，把对应账号的 cookie 同步到 OkHttp 的 CookieStore。
 */
object AccountManager {
    private val settings get() = CxApp.instance.settings
    private val cookieStore get() = CxApp.instance.cookieStore

    /** 免登录切换到已保存账号。 */
    suspend fun switchTo(phone: String): Boolean {
        val cookies = settings.switchAccount(phone) ?: return false
        cookieStore.restore(cookies)
        return true
    }

    /** 删除账号；若删除的是当前账号则自动切到剩余账号或回到登录页。 */
    suspend fun delete(phone: String) {
        val next = settings.removeAccount(phone)
        if (next != null) cookieStore.restore(next)
    }

    /** 退出当前账号（保留其他已保存账号）。 */
    suspend fun logoutCurrent() {
        val current = settings.state.first().phone
        if (current.isNotBlank()) delete(current)
    }

    /** 登录新账号前清空会话 cookie，返回原当前账号 phone 以便失败时恢复。 */
    suspend fun beginLogin(): String {
        val prev = settings.beginLogin()
        cookieStore.restore("")
        return prev
    }

    /** 登录失败 / 取消时恢复原账号会话。 */
    suspend fun cancelLogin(prevPhone: String) {
        val cookies = settings.cancelLogin(prevPhone)
        if (prevPhone.isNotBlank()) cookieStore.restore(cookies.orEmpty())
    }
}
