package com.cx.sign.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.cx.sign.CxApp
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

@Database(entities = [SignLog::class, RiskEvent::class], version = 3, exportSchema = false)
abstract class CxDatabase : RoomDatabase() {
    abstract fun signLogDao(): SignLogDao
    abstract fun riskEventDao(): RiskEventDao

    companion object {
        @Volatile private var INSTANCE: CxDatabase? = null

        /** 1→2：新增风控事件表（R11），保留既有签到日志。 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `risk_events` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`atMs` INTEGER NOT NULL, " +
                        "`phone` TEXT NOT NULL, " +
                        "`type` TEXT NOT NULL, " +
                        "`message` TEXT NOT NULL, " +
                        "`pauseUntilMs` INTEGER NOT NULL)"
                )
            }
        }

        /** 2→3：签到日志增加账号字段 phone，用于按账号隔离日志与“已完成”状态。 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sign_logs ADD COLUMN phone TEXT NOT NULL DEFAULT ''")
            }
        }

        fun get(ctx: Context): CxDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                ctx.applicationContext,
                CxDatabase::class.java,
                "cx_sign.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).fallbackToDestructiveMigration().build().also { INSTANCE = it }
        }
    }
}

/** OkHttp CookieStore 实现：cookie 序列化存 DataStore。App 被杀时进程销毁，Cookie 自然清除。 */
class DataStoreCookieStore(private val settings: SettingsStore) : com.cx.sign.network.CookieStore {
    private val hosts = mutableMapOf<String, MutableList<Cookie>>()

    @Synchronized
    override fun save(url: HttpUrl, cookies: List<Cookie>) {
        for (c in cookies) {
            val key = c.domain.lowercase().trimStart('.')
            hosts.getOrPut(key) { mutableListOf() }
                .removeAll { it.name == c.name }
            hosts[key]!!.add(c)
        }
        persist()
    }

    @Synchronized
    override fun load(url: HttpUrl): List<Cookie> {
        val domain = url.host.lowercase()
        val result = mutableListOf<Cookie>()
        for ((host, list) in hosts) {
            if (domain == host || domain.endsWith(".$host")) {
                for (c in list) {
                    if (c.matches(url) && !isExpired(c)) result.add(c)
                }
            }
        }
        return result
    }

    @Synchronized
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
    @Synchronized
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
            hosts.getOrPut(cookie.domain.lowercase().trimStart('.')) { mutableListOf() }
                .removeAll { it.name == cookie.name }
            hosts[cookie.domain.lowercase().trimStart('.')]!!.add(cookie)
        }
    }

    private fun isExpired(c: Cookie): Boolean = c.expiresAt > 0 && c.expiresAt < System.currentTimeMillis()
}

/**
 * 指定账号独立的 CookieStore：多账号自动签到工作器各自持有，
 * 请求产生的 Cookie 变更只写回该账号的 SavedAccount，不污染当前 UI 会话。
 */
class AccountCookieStore(
    private val settings: SettingsStore,
    private val phone: String,
    initialJson: String
) : com.cx.sign.network.CookieStore {
    private val hosts = mutableMapOf<String, MutableList<Cookie>>()

    init {
        restore(initialJson)
    }

    @Synchronized
    override fun save(url: HttpUrl, cookies: List<Cookie>) {
        for (c in cookies) {
            val key = c.domain.lowercase().trimStart('.')
            hosts.getOrPut(key) { mutableListOf() }
                .removeAll { it.name == c.name }
            hosts[key]!!.add(c)
        }
        persist()
    }

    @Synchronized
    override fun load(url: HttpUrl): List<Cookie> {
        val domain = url.host.lowercase()
        val result = mutableListOf<Cookie>()
        for ((host, list) in hosts) {
            if (domain == host || domain.endsWith(".$host")) {
                for (c in list) {
                    if (c.matches(url) && !isExpired(c)) result.add(c)
                }
            }
        }
        return result
    }

    @Synchronized
    override fun clear() {
        hosts.clear()
        persist()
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
        val json = arr.toString()
        runBlocking { settings.saveCookiesForPhone(phone, json) }
        // 当前账号的会话若已切换给其他账号，则只更新该账号自己的存档，不能覆盖全局会话 Cookie。
        if (CxApp.instance.settings.currentPhoneCache == phone) {
            runCatching { CxApp.instance.cookieStore.restore(json) }
        }
    }

    @Synchronized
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
            hosts.getOrPut(cookie.domain.lowercase().trimStart('.')) { mutableListOf() }
                .removeAll { it.name == cookie.name }
            hosts[cookie.domain.lowercase().trimStart('.')]!!.add(cookie)
        }
    }

    private fun isExpired(c: Cookie): Boolean = c.expiresAt > 0 && c.expiresAt < System.currentTimeMillis()
}

