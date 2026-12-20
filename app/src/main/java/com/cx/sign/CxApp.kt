package com.cx.sign

import android.app.Application
import com.cx.sign.data.CxDatabase
import com.cx.sign.data.DataStoreCookieStore
import com.cx.sign.data.SettingsStore
import com.cx.sign.network.CxHttpClient
import com.cx.sign.network.DeviceIdentity

class CxApp : Application() {
    lateinit var settings: SettingsStore
    lateinit var db: CxDatabase
    lateinit var cookieStore: DataStoreCookieStore

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsStore(this)
        db = CxDatabase.get(this)
        cookieStore = DataStoreCookieStore(settings)
        CxHttpClient.setCookieStore(cookieStore)
        DeviceIdentity.init(this, settings)
    }

    companion object {
        lateinit var instance: CxApp
            private set
    }
}
