package com.cx.sign.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.prefs: DataStore<Preferences> by preferencesDataStore(name = "cx_sign_prefs")

object SettingsKeys {
    val PHONE = stringPreferencesKey("phone")
    val PASSWORD = stringPreferencesKey("password")
    val REALNAME = stringPreferencesKey("realname")
    val UID = stringPreferencesKey("uid")
    val SCHOOL_ID = stringPreferencesKey("schoolid")
    val LOC_LAT = stringPreferencesKey("loc_lat")
    val LOC_LNG = stringPreferencesKey("loc_lng")
    val LOC_TEXT = stringPreferencesKey("loc_text")
    // 当前会话 cookie 序列化为 JSON 字符串
    val COOKIES = stringPreferencesKey("cookies_json")
    // 保存的位置列表 JSON
    val SAVED_LOCS = stringPreferencesKey("saved_locs_json")
    // 已保存的账号列表 JSON
    val ACCOUNTS = stringPreferencesKey("accounts_json")
    // 当前登录账号的 phone（为空表示未登录）
    val CURRENT_PHONE = stringPreferencesKey("current_phone")
    // 自动签到配置 JSON（每周计划、刷新间隔、处理方式、位置等）
    val AUTO_SIGN_CONFIG = stringPreferencesKey("auto_sign_config_json")
    // 已从课程/群聊签到列表隐藏的活动 key（仅本地隐藏，可恢复）
    val HIDDEN_SIGN_KEYS = stringPreferencesKey("hidden_sign_keys_json")
    // 设备级稳定标识（首次启动生成后持久化，清账号也保留，用作设备指纹）
    val DEVICE_ID = stringPreferencesKey("device_id")
    // 用户是否已同意使用百度地图服务（首次打开选点页前弹出说明）
    val BAIDU_PRIVACY_AGREED = booleanPreferencesKey("baidu_privacy_agreed")
    // 上次百度地图选点页的中心点（"lat,lng"），下次打开时回到这里
    val BAIDU_MAP_LAST_CENTER = stringPreferencesKey("baidu_map_last_center")
}

/** 已保存的账号；每个账号独立保存 cookie，可免登录快速切换。 */
@Serializable
data class SavedAccount(
    val phone: String,
    val password: String = "",
    val realname: String = "",
    val uid: String = "",
    val schoolId: String = "",
    val cookiesJson: String = "",
    val lastUsedAt: Long = 0L,
    val faceObjectId: String = ""
) {
    val displayName: String get() = realname.ifBlank { phone }
    val initial: String get() = displayName.take(1).ifBlank { "C" }
}

data class AccountState(
    val phone: String = "",
    val password: String = "",
    val realname: String = "",
    val uid: String = "",
    val schoolId: String = "",
    val lat: String = "",
    val lng: String = "",
    val locText: String = "",
    val cookiesJson: String = "",
    val faceObjectId: String = ""
)

class SettingsStore(private val ctx: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun decodeAccounts(p: Preferences): List<SavedAccount> {
        val raw = p[SettingsKeys.ACCOUNTS].orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            json.decodeFromString(ListSerializer(SavedAccount.serializer()), raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun encodeAccounts(list: List<SavedAccount>): String =
        json.encodeToString(ListSerializer(SavedAccount.serializer()), list)

    private fun currentAccount(p: Preferences): SavedAccount? {
        val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
        if (cur.isBlank()) return null
        return decodeAccounts(p).firstOrNull { it.phone == cur }
    }

    val state: Flow<AccountState> = ctx.prefs.data.map { p ->
        val acc = currentAccount(p)
        AccountState(
            phone = acc?.phone ?: "",
            password = acc?.password ?: "",
            realname = acc?.realname ?: "",
            uid = acc?.uid ?: "",
            schoolId = acc?.schoolId ?: "",
            lat = p[SettingsKeys.LOC_LAT] ?: "",
            lng = p[SettingsKeys.LOC_LNG] ?: "",
            locText = p[SettingsKeys.LOC_TEXT] ?: "",
            cookiesJson = p[SettingsKeys.COOKIES] ?: acc?.cookiesJson ?: "",
            faceObjectId = acc?.faceObjectId.orEmpty()
        )
    }

    val accounts: Flow<List<SavedAccount>> = ctx.prefs.data.map { p ->
        decodeAccounts(p).sortedByDescending { it.lastUsedAt }
    }

    val savedLocations: Flow<List<SavedLocation>> = ctx.prefs.data.map { p ->
        SavedLocationCodec.decodeList(p[SettingsKeys.SAVED_LOCS].orEmpty())
    }

    val baiduPrivacyAgreed: Flow<Boolean> = ctx.prefs.data.map { p ->
        p[SettingsKeys.BAIDU_PRIVACY_AGREED] ?: false
    }

    suspend fun isBaiduPrivacyAgreed(): Boolean =
        ctx.prefs.data.first()[SettingsKeys.BAIDU_PRIVACY_AGREED] ?: false

    suspend fun setBaiduPrivacyAgreed(agreed: Boolean) {
        ctx.prefs.edit { it[SettingsKeys.BAIDU_PRIVACY_AGREED] = agreed }
    }

    suspend fun getBaiduLastCenter(): String =
        ctx.prefs.data.first()[SettingsKeys.BAIDU_MAP_LAST_CENTER].orEmpty()

    suspend fun setBaiduLastCenter(center: String) {
        ctx.prefs.edit { it[SettingsKeys.BAIDU_MAP_LAST_CENTER] = center }
    }

    private fun decodeAutoSignConfig(p: Preferences): AutoSignConfig =
        AutoSignConfigCodec.decode(p[SettingsKeys.AUTO_SIGN_CONFIG].orEmpty())

    val autoSignConfig: Flow<AutoSignConfig> = ctx.prefs.data.map { p ->
        decodeAutoSignConfig(p)
    }

    /** 已从签到列表隐藏的活动 key 集合（仅本地隐藏，不影响学习通签到记录）。 */
    val hiddenSignKeys: Flow<Set<String>> = ctx.prefs.data.map { p ->
        SignActivityKeys.decode(p[SettingsKeys.HIDDEN_SIGN_KEYS].orEmpty())
    }

    suspend fun hideSignKeys(keys: Collection<String>) {
        if (keys.isEmpty()) return
        ctx.prefs.edit { p ->
            val current = SignActivityKeys.decode(p[SettingsKeys.HIDDEN_SIGN_KEYS].orEmpty())
            p[SettingsKeys.HIDDEN_SIGN_KEYS] = SignActivityKeys.encode(SignActivityKeys.hidden(current, keys))
        }
    }

    suspend fun unhideSignKeys(keys: Collection<String>) {
        if (keys.isEmpty()) return
        ctx.prefs.edit { p ->
            val current = SignActivityKeys.decode(p[SettingsKeys.HIDDEN_SIGN_KEYS].orEmpty())
            p[SettingsKeys.HIDDEN_SIGN_KEYS] = SignActivityKeys.encode(SignActivityKeys.restored(current, keys))
        }
    }

    suspend fun saveAutoSignConfig(config: AutoSignConfig) {
        ctx.prefs.edit { p ->
            p[SettingsKeys.AUTO_SIGN_CONFIG] = AutoSignConfigCodec.encode(config)
        }
    }

    /**
     * 以事务方式读取-修改-写回自动签到配置，避免多个入口（自动页、群签弹窗、群活动卡片）
     * 各自持有旧快照互相覆盖（例如预设群聊照片时不应丢失刚保存的每周计划）。
     */
    suspend fun updateAutoSignConfig(transform: (AutoSignConfig) -> AutoSignConfig): AutoSignConfig {
        var result: AutoSignConfig? = null
        ctx.prefs.edit { p ->
            val updated = transform(decodeAutoSignConfig(p)).normalized()
            p[SettingsKeys.AUTO_SIGN_CONFIG] = AutoSignConfigCodec.encode(updated)
            result = updated
        }
        return result ?: AutoSignConfig()
    }

    /** 将旧版本单账号配置迁移到多账号列表，保留原有 cookies。 */
    suspend fun migrateLegacyIfNeeded() {
        ctx.prefs.edit { p ->
            val legacyPhone = p[SettingsKeys.PHONE].orEmpty()
            if (p[SettingsKeys.ACCOUNTS].isNullOrBlank() && legacyPhone.isNotBlank()) {
                val acc = SavedAccount(
                    phone = legacyPhone,
                    password = p[SettingsKeys.PASSWORD].orEmpty(),
                    realname = p[SettingsKeys.REALNAME].orEmpty(),
                    uid = p[SettingsKeys.UID].orEmpty(),
                    schoolId = p[SettingsKeys.SCHOOL_ID].orEmpty(),
                    cookiesJson = p[SettingsKeys.COOKIES].orEmpty(),
                    lastUsedAt = System.currentTimeMillis()
                )
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(listOf(acc))
                p[SettingsKeys.CURRENT_PHONE] = legacyPhone
            }
        }
    }

    /**
     * 登录成功：新增或更新账号，并设为当前账号。
     * cookie 从当前会话键 COOKIES 读取（登录过程中拦截器已写入）。
     */
    suspend fun saveLogin(phone: String, pwd: String, realname: String, uid: String, schoolId: String) {
        ctx.prefs.edit { p ->
            val sessionCookies = p[SettingsKeys.COOKIES].orEmpty()
            val list = decodeAccounts(p).toMutableList()
            val now = System.currentTimeMillis()
            val existing = list.indexOfFirst { it.phone == phone }
            val acc = if (existing >= 0) {
                list[existing].copy(
                    password = pwd,
                    realname = realname,
                    uid = uid,
                    schoolId = schoolId,
                    cookiesJson = sessionCookies.ifBlank { list[existing].cookiesJson },
                    lastUsedAt = now
                )
            } else {
                SavedAccount(
                    phone = phone,
                    password = pwd,
                    realname = realname,
                    uid = uid,
                    schoolId = schoolId,
                    cookiesJson = sessionCookies,
                    lastUsedAt = now
                )
            }
            if (existing >= 0) list[existing] = acc else list.add(acc)
            p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            p[SettingsKeys.CURRENT_PHONE] = phone
            p[SettingsKeys.COOKIES] = acc.cookiesJson
            // 兼容旧的单账号字段
            p[SettingsKeys.PHONE] = phone
            p[SettingsKeys.PASSWORD] = pwd
            p[SettingsKeys.REALNAME] = realname
            p[SettingsKeys.UID] = uid
            p[SettingsKeys.SCHOOL_ID] = schoolId
        }
    }

    /** 登录前调用：暂时清空当前会话，避免新账号登录时的 cookie 写入旧账号。返回原当前账号 phone。 */
    suspend fun beginLogin(): String {
        var prev = ""
        ctx.prefs.edit { p ->
            prev = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            p.remove(SettingsKeys.CURRENT_PHONE)
            p.remove(SettingsKeys.COOKIES)
        }
        return prev
    }

    /** 登录失败/取消时恢复原账号会话；返回需恢复到内存的 cookie。 */
    suspend fun cancelLogin(prevPhone: String): String? {
        if (prevPhone.isBlank()) return null
        var cookies: String? = null
        ctx.prefs.edit { p ->
            val acc = decodeAccounts(p).firstOrNull { it.phone == prevPhone } ?: return@edit
            p[SettingsKeys.CURRENT_PHONE] = prevPhone
            p[SettingsKeys.COOKIES] = acc.cookiesJson
            cookies = acc.cookiesJson
        }
        return cookies
    }

    /** 切换账号：保存当前会话 cookie，加载目标账号 cookie。返回目标账号 cookie（找不到返回 null）。 */
    suspend fun switchAccount(phone: String): String? {
        var cookies: String? = null
        ctx.prefs.edit { p ->
            val list = decodeAccounts(p).toMutableList()
            val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            val session = p[SettingsKeys.COOKIES].orEmpty()
            if (cur.isNotBlank()) {
                val ci = list.indexOfFirst { it.phone == cur }
                if (ci >= 0) list[ci] = list[ci].copy(cookiesJson = session.ifBlank { list[ci].cookiesJson })
            }
            val ti = list.indexOfFirst { it.phone == phone }
            if (ti >= 0) {
                list[ti] = list[ti].copy(lastUsedAt = System.currentTimeMillis())
                p[SettingsKeys.CURRENT_PHONE] = phone
                p[SettingsKeys.COOKIES] = list[ti].cookiesJson
                cookies = list[ti].cookiesJson
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            }
        }
        return cookies
    }

    /**
     * 删除账号。若删除的是当前账号，会自动切到剩余账号；返回需恢复到内存的 cookie
     * （null 表示无需变更，"" 表示全部账号已删除）。
     */
    suspend fun removeAccount(phone: String): String? {
        var nextCookies: String? = null
        ctx.prefs.edit { p ->
            val list = decodeAccounts(p).filterNot { it.phone == phone }.toMutableList()
            val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            if (cur == phone) {
                val next = list.maxByOrNull { it.lastUsedAt }
                if (next != null) {
                    p[SettingsKeys.CURRENT_PHONE] = next.phone
                    p[SettingsKeys.COOKIES] = next.cookiesJson
                    nextCookies = next.cookiesJson
                } else {
                    p.remove(SettingsKeys.CURRENT_PHONE)
                    p.remove(SettingsKeys.COOKIES)
                    nextCookies = ""
                }
            }
            p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
        }
        return nextCookies
    }

    suspend fun updateLocation(lat: String, lng: String, text: String) {
        ctx.prefs.edit { p ->
            p[SettingsKeys.LOC_LAT] = lat
            p[SettingsKeys.LOC_LNG] = lng
            p[SettingsKeys.LOC_TEXT] = text
        }
    }

    /** 拦截器保存 cookie 时调用：同步写入会话与当前账号，退出登录后不清空账号列表。 */
    suspend fun saveCookies(json: String) {
        ctx.prefs.edit { p ->
            p[SettingsKeys.COOKIES] = json
            val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            if (cur.isNotBlank()) {
                val list = decodeAccounts(p).map {
                    if (it.phone == cur) it.copy(cookiesJson = json) else it
                }
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            }
        }
    }

    /** 保存当前账号已通过 changefaceid 注册的人脸照片 objectId，后续人脸签到可直接复用。 */
    suspend fun updateFaceObjectId(objectId: String) {
        ctx.prefs.edit { p ->
            val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            if (cur.isBlank()) return@edit
            val list = decodeAccounts(p).map {
                if (it.phone == cur) it.copy(faceObjectId = objectId) else it
            }
            p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
        }
    }

    suspend fun clearCookies() {
        ctx.prefs.edit { it.remove(SettingsKeys.COOKIES) }
    }

    /** 读取设备级稳定标识；首次调用时生成并持久化，后续复用同一个值。 */
    suspend fun ensureDeviceId(): String {
        var id = ""
        ctx.prefs.edit { p ->
            val cur = p[SettingsKeys.DEVICE_ID].orEmpty()
            if (cur.isNotBlank()) {
                id = cur
            } else {
                val generated = java.util.UUID.randomUUID().toString().replace("-", "")
                p[SettingsKeys.DEVICE_ID] = generated
                id = generated
            }
        }
        return id
    }

    /** 清空全部账号、会话、位置等数据（保留设备级稳定标识 device_id，避免设备指纹随清数据变化）。 */
    suspend fun clearAll() {
        ctx.prefs.edit { p ->
            val deviceId = p[SettingsKeys.DEVICE_ID]
            p.clear()
            if (!deviceId.isNullOrBlank()) p[SettingsKeys.DEVICE_ID] = deviceId
        }
    }

    /**
     * 新增或更新已保存地点（原子读-改-写）。
     *
     * 去重优先级：同 id → 同 poiUid（非空）→ 同 6 位坐标；命中已有记录时保留原 id/createdAt，
     * 更新备注名、全名、来源、POI 与行政区划。备注名只保留前 24 个字符。
     */
    suspend fun upsertLocation(loc: SavedLocation): SavedLocation {
        var saved = loc
        ctx.prefs.edit { p ->
            val raw = p[SettingsKeys.SAVED_LOCS].orEmpty()
            val list = SavedLocationCodec.decodeList(raw).toMutableList()
            val lat = SavedLocationCodec.normalizeCoord(loc.lat)
            val lng = SavedLocationCodec.normalizeCoord(loc.lng)
            val remark = SavedLocationCodec.trimRemark(loc.remark)
            val fullName = loc.fullName.trim()

            val byId = list.indexOfFirst { it.id == loc.id }
            val byUid = if (loc.poiUid.isNotBlank()) {
                list.indexOfFirst { it.poiUid.isNotBlank() && it.poiUid == loc.poiUid }
            } else -1
            val byCoord = if (lat.isNotBlank() && lng.isNotBlank()) {
                list.indexOfFirst {
                    SavedLocationCodec.normalizeCoord(it.lat) == lat &&
                        SavedLocationCodec.normalizeCoord(it.lng) == lng
                }
            } else -1
            val idx = when {
                byId >= 0 -> byId
                byUid >= 0 -> byUid
                else -> byCoord
            }
            val now = System.currentTimeMillis()
            if (idx >= 0) {
                val old = list[idx]
                val merged = old.copy(
                    remark = remark,
                    fullName = fullName.ifBlank { old.fullName },
                    lat = lat.ifBlank { old.lat },
                    lng = lng.ifBlank { old.lng },
                    source = if (loc.source == SavedLocation.SOURCE_BAIDU) SavedLocation.SOURCE_BAIDU else old.source,
                    poiUid = loc.poiUid.ifBlank { old.poiUid },
                    province = loc.province.ifBlank { old.province },
                    city = loc.city.ifBlank { old.city },
                    district = loc.district.ifBlank { old.district },
                    createdAt = if (old.createdAt > 0L) old.createdAt else now,
                    updatedAt = now
                )
                list[idx] = merged
                saved = merged
            } else {
                val created = loc.copy(
                    id = loc.id.ifBlank { UUID.randomUUID().toString() },
                    remark = remark,
                    fullName = fullName,
                    lat = lat,
                    lng = lng,
                    source = loc.source.takeIf { it == SavedLocation.SOURCE_BAIDU } ?: SavedLocation.SOURCE_MANUAL,
                    poiUid = loc.poiUid.trim(),
                    province = loc.province.trim(),
                    city = loc.city.trim(),
                    district = loc.district.trim(),
                    createdAt = if (loc.createdAt > 0L) loc.createdAt else now,
                    updatedAt = now
                )
                list.add(created)
                saved = created
            }
            p[SettingsKeys.SAVED_LOCS] = SavedLocationCodec.encodeList(list)
        }
        return saved
    }

    /** 只修改备注名（不影响 fullName 与上传内容）。 */
    suspend fun updateLocationRemark(id: String, remark: String): Boolean {
        var changed = false
        ctx.prefs.edit { p ->
            val list = SavedLocationCodec.decodeList(p[SettingsKeys.SAVED_LOCS].orEmpty()).toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx >= 0) {
                list[idx] = list[idx].copy(
                    remark = SavedLocationCodec.trimRemark(remark),
                    updatedAt = System.currentTimeMillis()
                )
                p[SettingsKeys.SAVED_LOCS] = SavedLocationCodec.encodeList(list)
                changed = true
            }
        }
        return changed
    }

    suspend fun deleteLocation(id: String) {
        ctx.prefs.edit { p ->
            val list = SavedLocationCodec.decodeList(p[SettingsKeys.SAVED_LOCS].orEmpty())
            p[SettingsKeys.SAVED_LOCS] = SavedLocationCodec.encodeList(list.filter { it.id != id })
        }
    }
}
