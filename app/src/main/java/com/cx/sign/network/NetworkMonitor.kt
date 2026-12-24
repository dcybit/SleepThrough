package com.cx.sign.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.cx.sign.CxApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全局网络可用状态监听：
 * - 以 CxHttpClient.isNetworkAvailable()（INTERNET + VALIDATED）为准；
 * - 网络恢复/断开时更新 StateFlow，供页面在恢复联网后补做被中断的首次自动刷新；
 * - 只注册一次系统默认网络回调，避免各页面重复监听。
 */
object NetworkMonitor {
    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private var started = false
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start() {
        if (started) return
        started = true
        _online.value = runCatching { CxHttpClient.isNetworkAvailable() }.getOrDefault(false)
        val cm = runCatching {
            CxApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull() ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
        }
        callback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
            .onFailure { started = false; callback = null }
    }

    private fun refresh() {
        val value = runCatching { CxHttpClient.isNetworkAvailable() }.getOrDefault(false)
        _online.value = value
    }
}