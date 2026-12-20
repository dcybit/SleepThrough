package com.cx.sign.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

@Database(entities = [SignLog::class], version = 1, exportSchema = false)
abstract class CxDatabase : RoomDatabase() {
    abstract fun signLogDao(): SignLogDao

    companion object {
        @Volatile private var INSTANCE: CxDatabase? = null
        fun get(ctx: Context): CxDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                ctx.applicationContext,
                CxDatabase::class.java,
                "cx_sign.db"
            ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
        }
    }
}

/** OkHttp CookieStore 实现：cookie 序列化存 DataStore。App 被杀时进程销毁，Cookie 自然清除。 */
class DataStoreCookieStore(private val settings: SettingsStore) : com.cx.sign.network.CookieStore {
    private val hosts = mutableMapOf<String, MutableList<Cookie>>()

    override fun save(url: HttpUrl, cookies: List<Cookie>) {
        for (c in cookies) {
            val key = c.domain.lowercase()
            hosts.getOrPut(key) { mutableListOf() }
                .removeAll { it.name == c.name }
            hosts[key]!!.add(c)
        }
        persist()
    }

    override fun load(url: HttpUrl): List<Cookie> {
        val domain = url.host.lowercase()
        val result = mutableListOf<Cookie>()
        for ((host, list) in hosts) {
            if (domain == host || domain.endsWith(".$host") || host.endsWith(".$domain") || domain.endsWith(host)) {
                for (c in list) {
                    if (c.matches(url) && !isExpired(c)) result.add(c)
                }
            }
        }
        return result
    }

    override fun clear() {
        hosts.clear()
        runBlocking { settings.clearCookies() }
    }

    private fun persist() {
        val arr = JSONArray()
        for ((_, list) in hosts) {
            for (c in list) {
                arr.put(JSONObject().apply {
                    put("name", c.name); put("value", c.value)
                    put("domain", c.domain); put("path", c.path)
                    put("expiresAt", c.expiresAt)
                    put("httpOnly", c.httpOnly); put("secure", c.secure)
                })
            }
        }
        runBlocking { settings.saveCookies(arr.toString()) }
    }

    /** App 启动时把持久化的 cookie 恢复到内存（runBlocking 桥接） */
    fun restore(json: String) {
        hosts.clear()
        if (json.isBlank()) return
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val j = arr.getJSONObject(i)
            val cookie = Cookie.Builder()
                .name(j.getString("name"))
                .value(j.getString("value"))
                .domain(j.getString("domain"))
                .path(j.getString("path"))
                .expiresAt(j.getLong("expiresAt"))
                .apply {
                    if (j.optBoolean("httpOnly")) httpOnly()
                    if (j.optBoolean("secure")) secure()
                }
                .build()
            hosts.getOrPut(cookie.domain.lowercase()) { mutableListOf() }
                .removeAll { it.name == cookie.name }
            hosts[cookie.domain.lowercase()]!!.add(cookie)
        }
    }

    private fun isExpired(c: Cookie): Boolean = c.expiresAt > 0 && c.expiresAt < System.currentTimeMillis()
}
