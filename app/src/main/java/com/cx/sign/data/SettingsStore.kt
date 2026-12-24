package com.cx.sign.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cx.sign.network.DeviceIdentity
import com.cx.sign.network.SignLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.prefs: DataStore<Preferences> by preferencesDataStore(name = "cx_sign_prefs")

private const val TAG = "SettingsStore"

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
    // 旧版单账号自动签到配置 JSON（仅用于迁移到按账号独立配置）
    val AUTO_SIGN_CONFIG = stringPreferencesKey("auto_sign_config_json")
    // 按账号保存的自动签到配置 JSON：Map<phone, AutoSignConfig>
    val AUTO_SIGN_CONFIGS = stringPreferencesKey("auto_sign_configs_json")
    // 已独立启用自动签到的账号 phone 集合 JSON（允许一台设备同时为多个账号自动签到）
    val AUTO_SIGN_ENABLED_PHONES = stringPreferencesKey("auto_sign_enabled_phones_json")
    // 已从课程/群聊签到列表隐藏的活动 key（仅本地隐藏，可恢复）
    val HIDDEN_SIGN_KEYS = stringPreferencesKey("hidden_sign_keys_json")
    // 按账号保存的默认群聊页个性化设置 JSON：Map<phone, GroupListPrefs>
    val GROUP_LIST_PREFS = stringPreferencesKey("group_list_prefs_json")
    // 设备级稳定标识（首次启动生成后持久化，清账号也保留，用作设备指纹）
    val DEVICE_ID = stringPreferencesKey("device_id")
    // 设备指纹派生密钥（首次启动生成后持久化，仅保存在本机、不随任何请求上报；用于为每个账号派生互不相同的稳定设备指纹）
    val FINGERPRINT_SECRET = stringPreferencesKey("fingerprint_secret")
    // 本机风控联动保护状态 JSON（跨进程重启保留，避免重启后立刻继续请求）
    val RISK_GUARD = stringPreferencesKey("risk_guard_json")
    // 用户是否已同意使用百度地图服务（首次打开选点页前弹出说明）
    val BAIDU_PRIVACY_AGREED = booleanPreferencesKey("baidu_privacy_agreed")
    // 上次百度地图选点页的中心点（"lat,lng"），下次打开时回到这里
    val BAIDU_MAP_LAST_CENTER = stringPreferencesKey("baidu_map_last_center")
    // 已成功上传到云盘的照片凭证缓存 JSON：Map<"accountKey|sourceSha256", CachedPhotoUpload>
    // 照片内容不变时直接复用已有 objectId，避免重复占用学习通云盘空间
    val PHOTO_UPLOAD_CACHE = stringPreferencesKey("photo_upload_cache_json")
    // 图库图片预上传云盘映射 JSON：Map<"accountKey|imageId", GalleryCloudUpload>
    // 导入图库后一次性上传云盘并记录 objectId，之后每次拍照签到选到这张图直接复用，不再重复上传
    val GALLERY_CLOUD_UPLOADS = stringPreferencesKey("gallery_cloud_uploads_json")
}

/** 本地图库原图哈希 → 学习通云盘已上传照片凭证（objectId + 可复用的本地预览路径）。 */
@Serializable
data class CachedPhotoUpload(
    val objectId: String = "",
    val localPath: String = ""
)

/**
 * 图库单张图片的云盘预上传映射（每账号每图一条）。
 *
 * @param sourceHash 上传时图库文件内容的 SHA-256，用于校验图片文件未被替换/篡改
 * @param status ok=可用；invalid=凭证失效（云盘文件被清理等），需重新上传；blocked=云盘受限（未实名/超额等），暂未上传
 */
@Serializable
data class GalleryCloudUpload(
    val accountKey: String = "",
    val imageId: String = "",
    val sourceHash: String = "",
    val objectId: String = "",
    val status: String = STATUS_OK,
    val uploadedAtMs: Long = 0L,
    val lastCheckedAtMs: Long = 0L,
    val uploadedBytes: Long = 0L,
    val message: String = ""
) {
    val isUsable: Boolean
        get() = status == STATUS_OK && objectId.isNotBlank() && sourceHash.isNotBlank()

    companion object {
        const val STATUS_OK = "ok"
        const val STATUS_INVALID = "invalid"
        const val STATUS_BLOCKED = "blocked"
    }
}

/** 账号角色：主账号（可开启自动化）/ 副账号（仅手动签到）；设备指纹仅账号列表首个账号使用真机档案，其余账号一律按手机号派生。 */
object AccountRoles {
    const val MAIN = "main"
    const val SECONDARY = "secondary"

    fun normalize(role: String?): String =
        if (role == SECONDARY) SECONDARY else MAIN

    fun label(role: String?): String = if (role == SECONDARY) "副账号" else "主账号"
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
    /** 账号角色：main=主账号，secondary=副账号；空串仅存在于旧版数据，解码时自动归一化。 */
    val role: String = ""
) {
    val displayName: String get() = realname.ifBlank { phone }
    val initial: String get() = displayName.take(1).ifBlank { "C" }
    val isSecondary: Boolean get() = role == AccountRoles.SECONDARY
    val isMain: Boolean get() = !isSecondary
    val roleLabel: String get() = AccountRoles.label(role)
}

/** 单个账号的风控保护状态（只暂停收到平台风控信号的账号）。 */
@Serializable
data class AccountRiskGuardState(
    val untilMs: Long = 0L,
    val reason: String = "",
    /** 触发封锁的风控信号名称（SignResult.name）；旧数据为空时按 reason 推断。 */
    val type: String = "",
    val escalation: Int = 0,
    val lastEpisodeAtMs: Long = 0L,
    val lastReportAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    /** 本次操作频繁封锁内已使用的手动放行次数（最多 3 次）。 */
    val bypassUsed: Int = 0
)

/**
 * 账号级风控保护状态（跨进程重启保留）。
 * accounts 为 phone -> 账号保护状态；旧版本的单状态字段仅用于反序列化迁移，新写入时不再使用。
 */
@Serializable
data class RiskGuardState(
    val accounts: Map<String, AccountRiskGuardState> = emptyMap(),
    val untilMs: Long = 0L,
    val reason: String = "",
    val sourcePhone: String = "",
    val updatedAtMs: Long = 0L
)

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
    val role: String = AccountRoles.MAIN
) {
    val isSecondary: Boolean get() = role == AccountRoles.SECONDARY
    val isMain: Boolean get() = !isSecondary
}

class SettingsStore(private val ctx: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // 当前账号 phone 的内存缓存：网络层（设备指纹/请求节流）需要同步读取，不依赖挂起上下文
    @Volatile
    private var cachedCurrentPhone: String = ""

    // 设备主账号 phone（账号列表中的首个账号）：设备指纹层仅该账号使用真机档案，其余账号（含其他主账号）均按账号派生
    @Volatile
    private var cachedDeviceOwnerPhone: String = ""

    /** 当前账号 phone 的同步缓存（未登录为空串）。所有修改 CURRENT_PHONE 的入口都会同步更新。 */
    val currentPhoneCache: String get() = cachedCurrentPhone

    /** 指定账号是否为设备主账号（首个保存的账号，可使用真机档案）。 */
    fun isDeviceOwnerCached(phone: String): Boolean =
        phone.trim().let { it.isNotEmpty() && it == cachedDeviceOwnerPhone }

    private fun refreshRoleCache(accounts: List<SavedAccount>) {
        cachedDeviceOwnerPhone = accounts.firstOrNull()?.phone.orEmpty()
    }

    /** 冷启动时把当前账号 phone 与账号角色读入内存缓存。 */
    suspend fun primeSessionCache() {
        val p = ctx.prefs.data.first()
        cachedCurrentPhone = p[SettingsKeys.CURRENT_PHONE].orEmpty()
        refreshRoleCache(decodeAccounts(p))
    }

    /** 旧数据未写 role 字段时的归一化：首个账号为主账号，其余为副账号。 */
    private fun normalizeRoles(list: List<SavedAccount>): List<SavedAccount> {
        if (list.isEmpty() || list.none { it.role.isBlank() }) return list
        var mainAssigned = list.any { it.role == AccountRoles.MAIN }
        return list.map { acc ->
            if (acc.role.isNotBlank()) acc
            else if (!mainAssigned) {
                mainAssigned = true
                acc.copy(role = AccountRoles.MAIN)
            } else {
                acc.copy(role = AccountRoles.SECONDARY)
            }
        }
    }

    private fun decodeAccountsRaw(p: Preferences): List<SavedAccount> {
        val raw = SecretVault.decrypt(p[SettingsKeys.ACCOUNTS].orEmpty())
        if (raw.isBlank()) return emptyList()
        return try {
            json.decodeFromString(ListSerializer(SavedAccount.serializer()), raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun decodeAccounts(p: Preferences): List<SavedAccount> =
        normalizeRoles(decodeAccountsRaw(p))

    /** R14：账号列表（含密码/Cookie）整体经 Keystore AES-GCM 加密后落盘。 */
    private fun encodeAccounts(list: List<SavedAccount>): String =
        SecretVault.encrypt(json.encodeToString(ListSerializer(SavedAccount.serializer()), list))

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
            cookiesJson = SecretVault.decrypt(p[SettingsKeys.COOKIES].orEmpty())
                .ifBlank { acc?.cookiesJson.orEmpty() },
            role = acc?.role?.ifBlank { AccountRoles.MAIN } ?: AccountRoles.MAIN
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

    private fun decodeAutoSignConfigs(p: Preferences): Map<String, AutoSignConfig> {
        val raw = p[SettingsKeys.AUTO_SIGN_CONFIGS].orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            json.decodeFromString(
                MapSerializer(String.serializer(), AutoSignConfig.serializer()),
                raw
            ).mapValues { AutoSignConfigCodec.decode(json.encodeToString(AutoSignConfig.serializer(), it.value)) }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun encodeAutoSignConfigs(map: Map<String, AutoSignConfig>): String =
        json.encodeToString(
            MapSerializer(String.serializer(), AutoSignConfig.serializer()),
            map.mapValues { AutoSignConfigCodec.decode(json.encodeToString(AutoSignConfig.serializer(), it.value)) }
        )

    private fun decodeEnabledPhones(p: Preferences): Set<String> {
        val raw = p[SettingsKeys.AUTO_SIGN_ENABLED_PHONES].orEmpty()
        if (raw.isBlank()) return emptySet()
        return try {
            json.decodeFromString(ListSerializer(String.serializer()), raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    private fun encodeEnabledPhones(phones: Set<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), phones.sorted())

    private fun decodeGroupListPrefs(p: Preferences): Map<String, GroupListPrefs> {
        val raw = p[SettingsKeys.GROUP_LIST_PREFS].orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            json.decodeFromString(
                MapSerializer(String.serializer(), GroupListPrefs.serializer()),
                raw
            ).mapValues { (_, prefs) -> cleanGroupListPrefs(prefs) }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun cleanGroupListPrefs(prefs: GroupListPrefs): GroupListPrefs = GroupListPrefs(
        order = prefs.order.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        hidden = prefs.hidden.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        remarks = prefs.remarks
            .mapKeys { it.key.trim() }
            .mapValues { it.value.trim().take(24) }
            .filter { (id, remark) -> id.isNotEmpty() && remark.isNotEmpty() },
        names = prefs.names
            .mapKeys { it.key.trim() }
            .mapValues { it.value.trim() }
            .filter { (id, name) -> id.isNotEmpty() && name.isNotEmpty() }
    )

    private fun encodeGroupListPrefs(map: Map<String, GroupListPrefs>): String =
        json.encodeToString(
            MapSerializer(String.serializer(), GroupListPrefs.serializer()),
            map
        )

    /** 指定账号的默认群聊页自定义顺序与隐藏列表（账号切换互不串用）。 */
    suspend fun getGroupListPrefs(phone: String): GroupListPrefs {
        val p = ctx.prefs.data.first()
        val key = phone.ifBlank { p[SettingsKeys.CURRENT_PHONE].orEmpty() }
        if (key.isBlank()) return GroupListPrefs()
        return decodeGroupListPrefs(p)[key] ?: GroupListPrefs()
    }

    suspend fun saveGroupListPrefs(phone: String, prefs: GroupListPrefs) {
        val key = phone.trim()
        if (key.isEmpty()) return
        val clean = cleanGroupListPrefs(prefs)
        ctx.prefs.edit { p ->
            val map = decodeGroupListPrefs(p).toMutableMap()
            map[key] = clean
            p[SettingsKeys.GROUP_LIST_PREFS] = encodeGroupListPrefs(map)
        }
    }

    private fun configForPhone(p: Preferences, phone: String): AutoSignConfig {
        val map = decodeAutoSignConfigs(p)
        map[phone]?.let { return it }
        // 升级后尚未迁移到按账号 map 的旧数据：仅当前账号回退读取旧全局配置
        if (map.isEmpty() && p[SettingsKeys.AUTO_SIGN_CONFIGS].isNullOrBlank() &&
            phone == p[SettingsKeys.CURRENT_PHONE].orEmpty()
        ) {
            return decodeAutoSignConfig(p)
        }
        return AutoSignConfig()
    }

    /** 当前账号的自动签到配置（随账号切换自动切换）。 */
    val autoSignConfig: Flow<AutoSignConfig> = ctx.prefs.data.map { p ->
        configForPhone(p, p[SettingsKeys.CURRENT_PHONE].orEmpty())
    }

    /** 全部账号各自的自动签到配置 Map<phone, config>。 */
    val autoSignConfigs: Flow<Map<String, AutoSignConfig>> = ctx.prefs.data.map { p ->
        decodeAutoSignConfigs(p)
    }

    /** 指定账号的自动签到配置。 */
    fun autoSignConfigFor(phone: String): Flow<AutoSignConfig> = ctx.prefs.data.map { p ->
        configForPhone(p, phone.ifBlank { p[SettingsKeys.CURRENT_PHONE].orEmpty() })
    }

    suspend fun getAutoSignConfig(phone: String): AutoSignConfig =
        autoSignConfigFor(phone).first()

    // ---------- 照片上传凭证缓存（避免相同原图重复上传占用云盘） ----------

    private fun photoCacheKey(accountKey: String, sourceHash: String): String =
        "${accountKey.trim()}|${sourceHash.trim()}"

    private fun decodePhotoUploadCache(p: Preferences): Map<String, CachedPhotoUpload> {
        val raw = p[SettingsKeys.PHOTO_UPLOAD_CACHE].orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            json.decodeFromString(
                MapSerializer(String.serializer(), CachedPhotoUpload.serializer()),
                raw
            )
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun encodePhotoUploadCache(map: Map<String, CachedPhotoUpload>): String =
        json.encodeToString(MapSerializer(String.serializer(), CachedPhotoUpload.serializer()), map)

    /** 查询某账号是否已为同一张本地图库原图上传过云盘照片凭证。 */
    suspend fun getCachedPhotoUpload(accountKey: String, sourceHash: String): CachedPhotoUpload? {
        if (accountKey.isBlank() || sourceHash.isBlank()) return null
        val map = decodePhotoUploadCache(ctx.prefs.data.first())
        return map[photoCacheKey(accountKey, sourceHash)]?.takeIf { it.objectId.isNotBlank() }
    }

    /** 记录已成功上传的照片凭证，后续相同原图直接复用 objectId，不再重复上传云盘。 */
    suspend fun putCachedPhotoUpload(
        accountKey: String,
        sourceHash: String,
        objectId: String,
        localPath: String
    ) {
        if (accountKey.isBlank() || sourceHash.isBlank() || objectId.isBlank()) return
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodePhotoUploadCache(p))
            val key = photoCacheKey(accountKey, sourceHash)
            // 同一凭证可能已被其它入口记录过本地路径，保留有效路径并更新 objectId
            val old = map[key]
            val keepPath = localPath.ifBlank { old?.localPath.orEmpty() }
            map.remove(key)
            map[key] = CachedPhotoUpload(objectId = objectId, localPath = keepPath)
            while (map.size > 200) {
                val oldest = map.keys.firstOrNull() ?: break
                map.remove(oldest)
            }
            p[SettingsKeys.PHOTO_UPLOAD_CACHE] = encodePhotoUploadCache(map)
        }
    }

    /** 某条照片凭证失效时从缓存移除，避免后续继续复用失效 objectId。 */
    suspend fun removeCachedPhotoUpload(accountKey: String, sourceHash: String, objectId: String) {
        if (accountKey.isBlank() || sourceHash.isBlank()) return
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodePhotoUploadCache(p))
            val key = photoCacheKey(accountKey, sourceHash)
            if (map[key]?.objectId == objectId) {
                map.remove(key)
                p[SettingsKeys.PHOTO_UPLOAD_CACHE] = encodePhotoUploadCache(map)
            }
        }
    }

    /**
     * 按账号 + objectId 清理缓存条目：缓存 objectId 失效时，即使已不知道原图的 sourceHash
     * （例如设置在其它会话中选择并保存过），也能把所有指向该失效 objectId 的缓存一并移除。
     */
    suspend fun removeCachedPhotoUploadByObjectId(accountKey: String, objectId: String) {
        val acc = accountKey.trim()
        val oid = objectId.trim()
        if (acc.isEmpty() || oid.isEmpty()) return
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodePhotoUploadCache(p))
            val prefix = "$acc|"
            val staleKeys = map.entries
                .filter { (k, v) -> k.startsWith(prefix) && v.objectId == oid }
                .map { it.key }
            if (staleKeys.isNotEmpty()) {
                staleKeys.forEach { map.remove(it) }
                p[SettingsKeys.PHOTO_UPLOAD_CACHE] = encodePhotoUploadCache(map)
            }
        }
    }

    // ---------- 图库图片云盘预上传映射（每账号每图一个 objectId，签到选图直接复用） ----------

    private fun galleryUploadKey(accountKey: String, imageId: String): String =
        "${accountKey.trim()}|${imageId.trim()}"

    private fun decodeGalleryCloudUploads(p: Preferences): Map<String, GalleryCloudUpload> {
        val raw = p[SettingsKeys.GALLERY_CLOUD_UPLOADS].orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            json.decodeFromString(
                MapSerializer(String.serializer(), GalleryCloudUpload.serializer()),
                raw
            )
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun encodeGalleryCloudUploads(map: Map<String, GalleryCloudUpload>): String =
        json.encodeToString(MapSerializer(String.serializer(), GalleryCloudUpload.serializer()), map)

    suspend fun getGalleryCloudUpload(accountKey: String, imageId: String): GalleryCloudUpload? {
        val acc = accountKey.trim()
        val id = imageId.trim()
        if (acc.isEmpty() || id.isEmpty()) return null
        val map = decodeGalleryCloudUploads(ctx.prefs.data.first())
        return map[galleryUploadKey(acc, id)]
    }

    /** 某账号全部图库云盘映射：imageId -> GalleryCloudUpload。 */
    suspend fun getGalleryCloudUploads(accountKey: String): Map<String, GalleryCloudUpload> {
        val acc = accountKey.trim()
        if (acc.isEmpty()) return emptyMap()
        val prefix = "$acc|"
        val out = LinkedHashMap<String, GalleryCloudUpload>()
        decodeGalleryCloudUploads(ctx.prefs.data.first()).forEach { (k, v) ->
            if (k.startsWith(prefix) && v.imageId.isNotBlank()) out[v.imageId] = v
        }
        return out
    }

    /** 写入/更新一条图库云盘映射（同一账号同一图片只保留一条，覆盖旧值并刷新为最新）。 */
    suspend fun putGalleryCloudUpload(upload: GalleryCloudUpload) {
        val acc = upload.accountKey.trim()
        val imageId = upload.imageId.trim()
        val objectId = upload.objectId.trim()
        if (acc.isEmpty() || imageId.isEmpty() || objectId.isEmpty()) return
        val normalized = upload.copy(accountKey = acc, imageId = imageId, objectId = objectId)
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodeGalleryCloudUploads(p))
            val key = galleryUploadKey(acc, imageId)
            map.remove(key)
            map[key] = normalized
            while (map.size > 3000) {
                val oldest = map.keys.firstOrNull() ?: break
                map.remove(oldest)
            }
            p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(map)
        }
    }

    /** 标记某张图的预上传凭证失效；若原本没有记录或对象不匹配则不动。 */
    suspend fun markGalleryCloudUploadInvalid(
        accountKey: String,
        imageId: String,
        objectId: String = "",
        message: String = "照片凭证已失效"
    ) {
        val acc = accountKey.trim()
        val id = imageId.trim()
        if (acc.isEmpty() || id.isEmpty()) return
        val now = System.currentTimeMillis()
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodeGalleryCloudUploads(p))
            val key = galleryUploadKey(acc, id)
            val old = map[key] ?: return@edit
            if (objectId.isNotBlank() && old.objectId.isNotBlank() && old.objectId != objectId) return@edit
            if (old.status == GalleryCloudUpload.STATUS_INVALID) return@edit
            map[key] = old.copy(
                status = GalleryCloudUpload.STATUS_INVALID,
                message = message.take(160),
                lastCheckedAtMs = now
            )
            p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(map)
        }
    }

    /** 按 objectId 批量标记失信：用于旧缓存命中失效 objectId 时，把图库映射里指向同一 objectId 的条目一并标失效。 */
    suspend fun markGalleryCloudUploadsInvalidByObjectId(
        accountKey: String,
        objectId: String,
        message: String = "照片凭证已失效"
    ) {
        val acc = accountKey.trim()
        val oid = objectId.trim()
        if (acc.isEmpty() || oid.isEmpty()) return
        val now = System.currentTimeMillis()
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodeGalleryCloudUploads(p))
            val prefix = "$acc|"
            var changed = false
            map.keys.toList().forEach { k ->
                if (!k.startsWith(prefix)) return@forEach
                val v = map[k] ?: return@forEach
                if (v.objectId == oid && v.status != GalleryCloudUpload.STATUS_INVALID) {
                    map[k] = v.copy(
                        status = GalleryCloudUpload.STATUS_INVALID,
                        message = message.take(160),
                        lastCheckedAtMs = now
                    )
                    changed = true
                }
            }
            if (changed) p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(map)
        }
    }

    /**
     * objectId 失效后重传成功：把该账号下匹配旧 objectId 或同 sourceHash 的图库映射刷新成新 objectId 并恢复 ok，
     * 保证失效兜底重传之后仍能继续复用新凭证。
     */
    suspend fun refreshGalleryCloudUploadsAfterReupload(
        accountKey: String,
        oldObjectId: String,
        newObjectId: String,
        sourceHash: String,
        uploadedBytes: Long
    ) {
        val acc = accountKey.trim()
        val newId = newObjectId.trim()
        if (acc.isEmpty() || newId.isEmpty()) return
        val oldId = oldObjectId.trim()
        val hash = sourceHash.trim()
        val now = System.currentTimeMillis()
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodeGalleryCloudUploads(p))
            val prefix = "$acc|"
            var changed = false
            map.keys.toList().forEach { k ->
                if (!k.startsWith(prefix)) return@forEach
                val v = map[k] ?: return@forEach
                val matchesOld = oldId.isNotBlank() && v.objectId == oldId
                val matchesHash = hash.isNotBlank() && v.sourceHash == hash
                if (matchesOld || matchesHash) {
                    map[k] = v.copy(
                        objectId = newId,
                        sourceHash = v.sourceHash.ifBlank { hash },
                        status = GalleryCloudUpload.STATUS_OK,
                        uploadedAtMs = now,
                        lastCheckedAtMs = now,
                        uploadedBytes = uploadedBytes.coerceAtLeast(0L),
                        message = ""
                    )
                    changed = true
                }
            }
            if (changed) p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(map)
        }
    }

    /**
     * 记录一次上传受限（如未实名云盘容量为 0）。
     * 若该图当前已有同 hash 的有效 ok 记录，不覆盖它（保留旧可用凭证）。
     */
    suspend fun markGalleryCloudUploadBlocked(
        accountKey: String,
        imageId: String,
        sourceHash: String,
        message: String
    ) {
        val acc = accountKey.trim()
        val id = imageId.trim()
        if (acc.isEmpty() || id.isEmpty()) return
        val now = System.currentTimeMillis()
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodeGalleryCloudUploads(p))
            val key = galleryUploadKey(acc, id)
            val old = map[key]
            if (old != null && old.isUsable && old.sourceHash == sourceHash) return@edit
            map.remove(key)
            map[key] = GalleryCloudUpload(
                accountKey = acc,
                imageId = id,
                sourceHash = sourceHash,
                objectId = "",
                status = GalleryCloudUpload.STATUS_BLOCKED,
                uploadedAtMs = 0L,
                lastCheckedAtMs = now,
                uploadedBytes = 0L,
                message = message.take(160)
            )
            p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(map)
        }
    }

    /** 删除图库图片时同步清理对应的云盘映射（不涉及云端文件）。 */
    suspend fun removeGalleryCloudUploads(accountKey: String, imageIds: Set<String>) {
        val acc = accountKey.trim()
        if (acc.isEmpty() || imageIds.isEmpty()) return
        val keysToRemove = imageIds.map { galleryUploadKey(acc, it) }.toSet()
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodeGalleryCloudUploads(p))
            val before = map.size
            keysToRemove.forEach { map.remove(it) }
            if (map.size != before) {
                p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(map)
            }
        }
    }

    /** 删除图库图片时清理所有账号下这些图片的云盘映射（按 imageId 匹配）。 */
    suspend fun removeGalleryCloudUploadsForAllAccounts(imageIds: Set<String>) {
        if (imageIds.isEmpty()) return
        ctx.prefs.edit { p ->
            val map = LinkedHashMap(decodeGalleryCloudUploads(p))
            val before = map.size
            map.entries.removeAll { (_, v) -> v.imageId in imageIds }
            if (map.size != before) {
                p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(map)
            }
        }
    }

    suspend fun clearGalleryCloudUploadsForAccount(accountKey: String) {
        val acc = accountKey.trim()
        if (acc.isEmpty()) return
        val prefix = "$acc|"
        ctx.prefs.edit { p ->
            val map = decodeGalleryCloudUploads(p)
            val filtered = map.filterKeys { !it.startsWith(prefix) }
            if (filtered.size != map.size) {
                p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(filtered)
            }
        }
    }

    /**
     * 汇总当前仍被引用的照片本地路径（所有账号自动签到配置中的照片 + 云盘上传缓存里的预览路径），
     * 供 [SignPhotoStorage.cleanupOrphanFiles] 判断 `files/sign_photos` 中哪些文件已无人引用。
     */
    suspend fun allReferencedPhotoPaths(): Set<String> {
        val p = ctx.prefs.data.first()
        val out = HashSet<String>()
        decodeAutoSignConfigs(p).values.forEach { cfg ->
            SignPhotoStorage.collectConfigPhotoPaths(cfg, out)
        }
        decodePhotoUploadCache(p).values.forEach { item ->
            val c = SignPhotoStorage.canonicalPath(item.localPath)
            if (c.isNotEmpty()) out += c
        }
        return out
    }

    /** 配置/缓存变更后清理 `files/sign_photos` 中不再被引用的旧照片，失败不影响主流程。 */
    private suspend fun cleanupOrphanSignPhotosSafe() {
        withContext(Dispatchers.IO) {
            runCatching { SignPhotoStorage.cleanupOrphanFiles(ctx, this@SettingsStore) }
                .onFailure { Log.w(TAG, "cleanup orphan sign photos failed: ${it.message}") }
        }
    }

    /** 已启用自动签到的账号 phone 集合（仅主账号，副账号不支持自动化）。 */
    val autoEnabledPhones: Flow<Set<String>> = ctx.prefs.data.map { p ->
        val mainPhones = decodeAccounts(p).filter { it.isMain }.map { it.phone }.toSet()
        decodeEnabledPhones(p).filter { it in mainPhones }.toSet()
    }

    suspend fun getAutoEnabledPhones(): Set<String> = autoEnabledPhones.first()

    /** 仅主账号允许开启自动签到；传入副账号时将忽略启用请求。 */
    suspend fun setAutoSignEnabled(phone: String, enabled: Boolean): Set<String> {
        if (phone.isBlank()) return emptySet()
        var result = emptySet<String>()
        ctx.prefs.edit { p ->
            val accounts = decodeAccounts(p)
            val mainPhones = accounts.filter { it.isMain }.map { it.phone }.toSet()
            val cur = decodeEnabledPhones(p).filter { it in mainPhones }.toMutableSet()
            if (enabled && phone in mainPhones) cur.add(phone) else cur.remove(phone)
            cur.retainAll(mainPhones)
            p[SettingsKeys.AUTO_SIGN_ENABLED_PHONES] = encodeEnabledPhones(cur)
            result = cur
        }
        return result
    }

    /**
     * 修改账号角色（主↔副）。
     * 从主账号改为副账号时会同时关闭其自动签到；设备指纹缓存同步失效，下一次请求即切换档案。
     */
    suspend fun setAccountRole(phone: String, role: String) {
        if (phone.isBlank()) return
        val target = AccountRoles.normalize(role)
        var updatedAccounts: List<SavedAccount> = emptyList()
        ctx.prefs.edit { p ->
            val list = decodeAccounts(p).map {
                if (it.phone == phone) it.copy(role = target) else it
            }
            updatedAccounts = list
            p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            if (target != AccountRoles.MAIN) {
                val enabled = decodeEnabledPhones(p) - phone
                p[SettingsKeys.AUTO_SIGN_ENABLED_PHONES] = encodeEnabledPhones(enabled)
            }
        }
        refreshRoleCache(updatedAccounts)
        DeviceIdentity.invalidateProfile(phone)
    }

    suspend fun clearAutoEnabledPhones() {
        ctx.prefs.edit { p ->
            p.remove(SettingsKeys.AUTO_SIGN_ENABLED_PHONES)
        }
    }

    /** 指定账号的资料与 Cookie（供多账号自动签到工作器读取）。 */
    suspend fun getAccountState(phone: String): AccountState? {
        val p = ctx.prefs.data.first()
        val acc = decodeAccounts(p).firstOrNull { it.phone == phone } ?: return null
        return AccountState(
            phone = acc.phone,
            password = acc.password,
            realname = acc.realname,
            uid = acc.uid,
            schoolId = acc.schoolId,
            cookiesJson = acc.cookiesJson,
            role = AccountRoles.normalize(acc.role)
        )
    }

    /** 自动签到工作器刷新 Cookie 后写回对应账号，避免多个账号共用同一份会话。 */
    suspend fun saveCookiesForPhone(phone: String, json: String) {
        if (phone.isBlank()) return
        ctx.prefs.edit { p ->
            val list = decodeAccounts(p)
            if (list.none { it.phone == phone }) return@edit
            val updated = list.map { if (it.phone == phone) it.copy(cookiesJson = json) else it }
            p[SettingsKeys.ACCOUNTS] = encodeAccounts(updated)
            if (p[SettingsKeys.CURRENT_PHONE].orEmpty() == phone) {
                p[SettingsKeys.COOKIES] = SecretVault.encrypt(json)
            }
        }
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
        val phone = ctx.prefs.data.first()[SettingsKeys.CURRENT_PHONE].orEmpty()
        if (phone.isBlank()) return
        saveAutoSignConfig(phone, config)
    }

    /** 保存指定账号的自动签到配置；切换账号不会互相覆盖。 */
    suspend fun saveAutoSignConfig(phone: String, config: AutoSignConfig) {
        if (phone.isBlank()) return
        ctx.prefs.edit { p ->
            val map = decodeAutoSignConfigs(p).toMutableMap()
            map[phone] = config.normalized()
            p[SettingsKeys.AUTO_SIGN_CONFIGS] = encodeAutoSignConfigs(map)
        }
        cleanupOrphanSignPhotosSafe()
    }

    /**
     * 以事务方式读取-修改-写回指定账号的自动签到配置，避免多个入口
     * 各自持有旧快照互相覆盖（例如预设群聊照片时不应丢失刚保存的每周计划）。
     */
    suspend fun updateAutoSignConfig(phone: String, transform: (AutoSignConfig) -> AutoSignConfig): AutoSignConfig {
        var result: AutoSignConfig? = null
        ctx.prefs.edit { p ->
            val key = phone.ifBlank { p[SettingsKeys.CURRENT_PHONE].orEmpty() }
            val map = decodeAutoSignConfigs(p).toMutableMap()
            val updated = transform(configForPhone(p, key)).normalized()
            if (key.isNotBlank()) {
                map[key] = updated
                p[SettingsKeys.AUTO_SIGN_CONFIGS] = encodeAutoSignConfigs(map)
            }
            result = updated
        }
        cleanupOrphanSignPhotosSafe()
        return result ?: AutoSignConfig()
    }

    suspend fun updateAutoSignConfig(transform: (AutoSignConfig) -> AutoSignConfig): AutoSignConfig {
        val phone = ctx.prefs.data.first()[SettingsKeys.CURRENT_PHONE].orEmpty()
        return updateAutoSignConfig(phone, transform)
    }

    /** 将旧版本单账号配置迁移到多账号列表，保留原有 cookies；并补齐账号角色等新字段。 */
    suspend fun migrateLegacyIfNeeded() {
        ctx.prefs.edit { p ->
            val legacyPhone = p[SettingsKeys.PHONE].orEmpty()
            if (p[SettingsKeys.ACCOUNTS].isNullOrBlank() && legacyPhone.isNotBlank()) {
                val acc = SavedAccount(
                    phone = legacyPhone,
                    password = SecretVault.decrypt(p[SettingsKeys.PASSWORD].orEmpty()),
                    realname = p[SettingsKeys.REALNAME].orEmpty(),
                    uid = p[SettingsKeys.UID].orEmpty(),
                    schoolId = p[SettingsKeys.SCHOOL_ID].orEmpty(),
                    cookiesJson = SecretVault.decrypt(p[SettingsKeys.COOKIES].orEmpty()),
                    lastUsedAt = System.currentTimeMillis(),
                    role = AccountRoles.MAIN
                )
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(listOf(acc))
                p[SettingsKeys.CURRENT_PHONE] = legacyPhone
            }
            // 旧数据没有 role 字段：第一个账号默认为主账号、其余为副账号，并写回持久化
            val rawAccounts = decodeAccountsRaw(p)
            if (rawAccounts.isNotEmpty() && rawAccounts.any { it.role.isBlank() }) {
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(normalizeRoles(rawAccounts))
            }
            // R14 旧明文升级：账号列表 / 会话 Cookie / 旧密码字段改写为密文
            val storedAccounts = p[SettingsKeys.ACCOUNTS].orEmpty()
            if (storedAccounts.isNotBlank() && !SecretVault.isEncrypted(storedAccounts)) {
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(decodeAccounts(p))
            }
            p[SettingsKeys.COOKIES]?.let { c ->
                if (c.isNotBlank() && !SecretVault.isEncrypted(c)) {
                    p[SettingsKeys.COOKIES] = SecretVault.encrypt(c)
                }
            }
            p[SettingsKeys.PASSWORD]?.let { pw ->
                if (pw.isNotBlank() && !SecretVault.isEncrypted(pw)) {
                    p[SettingsKeys.PASSWORD] = SecretVault.encrypt(pw)
                }
            }
            // 旧版单账号自动签到配置迁移给当前账号；之后每个账号各自维护独立配置
            if (p[SettingsKeys.AUTO_SIGN_CONFIGS].isNullOrBlank()) {
                val legacyConfig = p[SettingsKeys.AUTO_SIGN_CONFIG].orEmpty()
                val owner = p[SettingsKeys.CURRENT_PHONE].orEmpty().ifBlank { legacyPhone }
                if (legacyConfig.isNotBlank() && owner.isNotBlank()) {
                    val cfg = AutoSignConfigCodec.decode(legacyConfig)
                    p[SettingsKeys.AUTO_SIGN_CONFIGS] = encodeAutoSignConfigs(mapOf(owner to cfg))
                }
            }
            // 清理已不存在账号 / 副账号的自动签到启用标记（仅主账号允许自动化）
            val mainPhones = decodeAccounts(p).filter { it.isMain }.map { it.phone }.toSet()
            val enabled = decodeEnabledPhones(p)
            if (enabled.any { it !in mainPhones }) {
                p[SettingsKeys.AUTO_SIGN_ENABLED_PHONES] = encodeEnabledPhones(enabled.filter { it in mainPhones }.toSet())
            }
        }
        // 迁移可能写入/清理了当前账号，刷新内存缓存与角色缓存
        val p = ctx.prefs.data.first()
        cachedCurrentPhone = p[SettingsKeys.CURRENT_PHONE].orEmpty()
        refreshRoleCache(decodeAccounts(p))
    }

    /**
     * 登录成功：新增或更新账号，并设为当前账号。
     * cookie 从当前会话键 COOKIES 读取（登录过程中拦截器已写入）。
     *
     * @param role 新增账号时的角色（主/副）；首个账号强制为主账号；更新已有账号时保持原角色不变。
     */
    suspend fun saveLogin(
        phone: String,
        pwd: String,
        realname: String,
        uid: String,
        schoolId: String,
        role: String = AccountRoles.SECONDARY
    ) {
        var updatedList: List<SavedAccount> = emptyList()
        ctx.prefs.edit { p ->
            val sessionCookies = SecretVault.decrypt(p[SettingsKeys.COOKIES].orEmpty())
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
                    lastUsedAt = now,
                    role = list[existing].role.ifBlank { AccountRoles.MAIN }
                )
            } else {
                val chosen = if (list.isEmpty()) AccountRoles.MAIN else AccountRoles.normalize(role)
                SavedAccount(
                    phone = phone,
                    password = pwd,
                    realname = realname,
                    uid = uid,
                    schoolId = schoolId,
                    cookiesJson = sessionCookies,
                    lastUsedAt = now,
                    role = chosen
                )
            }
            if (existing >= 0) list[existing] = acc else list.add(acc)
            updatedList = list
            p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            p[SettingsKeys.CURRENT_PHONE] = phone
            p[SettingsKeys.COOKIES] = SecretVault.encrypt(acc.cookiesJson)
            // 兼容旧的单账号字段（密码同样加密落盘）
            p[SettingsKeys.PHONE] = phone
            p[SettingsKeys.PASSWORD] = SecretVault.encrypt(pwd)
            p[SettingsKeys.REALNAME] = realname
            p[SettingsKeys.UID] = uid
            p[SettingsKeys.SCHOOL_ID] = schoolId
        }
        cachedCurrentPhone = phone
        refreshRoleCache(updatedList)
        DeviceIdentity.invalidateProfile(phone)
        // 同一手机号重新登录后不得复用上一次运行周期遗留的群聊/课程缓存
        GroupRefreshSession.forget(phone)
        SharedRequestCache.clearAccount(phone)
    }

    /** 登录前调用：暂时清空当前会话，避免新账号登录时的 cookie 写入旧账号。返回原当前账号 phone。 */
    suspend fun beginLogin(): String {
        var prev = ""
        ctx.prefs.edit { p ->
            prev = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            p.remove(SettingsKeys.CURRENT_PHONE)
            p.remove(SettingsKeys.COOKIES)
        }
        cachedCurrentPhone = ""
        return prev
    }

    /** 登录失败/取消时恢复原账号会话；返回需恢复到内存的 cookie。 */
    suspend fun cancelLogin(prevPhone: String): String? {
        if (prevPhone.isBlank()) return null
        var cookies: String? = null
        ctx.prefs.edit { p ->
            val acc = decodeAccounts(p).firstOrNull { it.phone == prevPhone } ?: return@edit
            p[SettingsKeys.CURRENT_PHONE] = prevPhone
            p[SettingsKeys.COOKIES] = SecretVault.encrypt(acc.cookiesJson)
            cookies = acc.cookiesJson
        }
        cachedCurrentPhone = prevPhone
        return cookies
    }

    /** 切换账号：保存当前会话 cookie，加载目标账号 cookie。返回目标账号 cookie（找不到返回 null）。 */
    suspend fun switchAccount(phone: String): String? {
        var cookies: String? = null
        ctx.prefs.edit { p ->
            val list = decodeAccounts(p).toMutableList()
            val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            val session = SecretVault.decrypt(p[SettingsKeys.COOKIES].orEmpty())
            if (cur.isNotBlank()) {
                val ci = list.indexOfFirst { it.phone == cur }
                if (ci >= 0) list[ci] = list[ci].copy(cookiesJson = session.ifBlank { list[ci].cookiesJson })
            }
            val ti = list.indexOfFirst { it.phone == phone }
            if (ti >= 0) {
                list[ti] = list[ti].copy(lastUsedAt = System.currentTimeMillis())
                p[SettingsKeys.CURRENT_PHONE] = phone
                p[SettingsKeys.COOKIES] = SecretVault.encrypt(list[ti].cookiesJson)
                cookies = list[ti].cookiesJson
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            }
        }
        if (cookies != null) {
            cachedCurrentPhone = phone
            // 切换账号后强制丢弃目标账号可能残留的进程内群聊/课程缓存，进入页面时重新从服务端拉取
            GroupRefreshSession.forget(phone)
            SharedRequestCache.clearAccount(phone)
        }
        return cookies
    }

    /**
     * 删除账号。若删除的是当前账号，会自动切到剩余账号；返回需恢复到内存的 cookie
     * （null 表示无需变更，"" 表示全部账号已删除）。
     */
    suspend fun removeAccount(phone: String): String? {
        // 统一清理：无论从首页账号弹层还是登录页删除，都必须立即清掉该账号的进程内缓存与在途响应写回
        GroupRefreshSession.forget(phone)
        SharedRequestCache.clearAccount(phone)
        var nextCookies: String? = null
        var nextPhone = ""
        ctx.prefs.edit { p ->
            val list = decodeAccounts(p).filterNot { it.phone == phone }.toMutableList()
            val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            if (cur == phone) {
                val next = list.maxByOrNull { it.lastUsedAt }
                if (next != null) {
                    p[SettingsKeys.CURRENT_PHONE] = next.phone
                    p[SettingsKeys.COOKIES] = SecretVault.encrypt(next.cookiesJson)
                    nextCookies = next.cookiesJson
                    nextPhone = next.phone
                    cachedCurrentPhone = next.phone
                } else {
                    p.remove(SettingsKeys.CURRENT_PHONE)
                    p.remove(SettingsKeys.COOKIES)
                    nextCookies = ""
                    cachedCurrentPhone = ""
                }
            }
            p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            // 删除账号时一并清理该账号的自动签到配置与启用标记
            val configs = decodeAutoSignConfigs(p).toMutableMap()
            configs.remove(phone)
            p[SettingsKeys.AUTO_SIGN_CONFIGS] = encodeAutoSignConfigs(configs)
            val enabled = decodeEnabledPhones(p).toMutableSet()
            enabled.remove(phone)
            p[SettingsKeys.AUTO_SIGN_ENABLED_PHONES] = encodeEnabledPhones(enabled)
            // 同时清理该账号的群聊页自定义排序与隐藏记录
            val groupPrefs = decodeGroupListPrefs(p).toMutableMap()
            if (groupPrefs.remove(phone) != null) {
                p[SettingsKeys.GROUP_LIST_PREFS] = encodeGroupListPrefs(groupPrefs)
            }
            // 清理该账号的照片上传凭证缓存
            val photoCache = decodePhotoUploadCache(p)
            val prefix = "$phone|"
            val filteredCache = photoCache.filterKeys { !it.startsWith(prefix) }
            if (filteredCache.size != photoCache.size) {
                p[SettingsKeys.PHOTO_UPLOAD_CACHE] = encodePhotoUploadCache(filteredCache)
            }
            // 同步清理该账号的图库云盘映射
            val galleryUploads = decodeGalleryCloudUploads(p)
            val filteredGallery = galleryUploads.filterKeys { !it.startsWith(prefix) }
            if (filteredGallery.size != galleryUploads.size) {
                p[SettingsKeys.GALLERY_CLOUD_UPLOADS] = encodeGalleryCloudUploads(filteredGallery)
            }
        }
        refreshRoleCache(decodeAccounts(ctx.prefs.data.first()))
        DeviceIdentity.invalidateProfile(phone)
        cleanupOrphanSignPhotosSafe()
        if (nextPhone.isNotBlank()) {
            // 删除当前账号后自动切到下一账号：同样清掉该账号的旧缓存，避免其仍展示删除前的群聊/课程列表
            GroupRefreshSession.forget(nextPhone)
            SharedRequestCache.clearAccount(nextPhone)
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
            p[SettingsKeys.COOKIES] = SecretVault.encrypt(json)
            val cur = p[SettingsKeys.CURRENT_PHONE].orEmpty()
            if (cur.isNotBlank()) {
                val list = decodeAccounts(p).map {
                    if (it.phone == cur) it.copy(cookiesJson = json) else it
                }
                p[SettingsKeys.ACCOUNTS] = encodeAccounts(list)
            }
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

    /**
     * 读取（首次生成并持久化）设备指纹派生密钥：32 字节随机数的十六进制串。
     * 仅保存在本机应用私有存储中，不会随任何请求上报，用于给每个账号派生互不相同的稳定设备指纹。
     */
    suspend fun ensureFingerprintSecret(): String {
        var secret = ""
        ctx.prefs.edit { p ->
            val cur = p[SettingsKeys.FINGERPRINT_SECRET].orEmpty()
            if (cur.length >= 64) {
                secret = cur
            } else {
                val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val generated = bytes.joinToString("") { "%02x".format(it) }
                p[SettingsKeys.FINGERPRINT_SECRET] = generated
                secret = generated
            }
        }
        return secret
    }

    /** 读取本机风控联动保护状态（无记录时返回默认空状态）。 */
    suspend fun loadRiskGuard(): RiskGuardState {
        val raw = ctx.prefs.data.first()[SettingsKeys.RISK_GUARD].orEmpty()
        if (raw.isBlank()) return RiskGuardState()
        return runCatching { json.decodeFromString(RiskGuardState.serializer(), raw) }
            .getOrDefault(RiskGuardState())
    }

    /** 保存本机风控联动保护状态，进程重启后仍然生效。 */
    suspend fun saveRiskGuard(state: RiskGuardState) {
        ctx.prefs.edit { it[SettingsKeys.RISK_GUARD] = json.encodeToString(RiskGuardState.serializer(), state) }
    }

    /** 清空全部账号、会话、位置等数据（保留设备级稳定标识 device_id 与指纹派生密钥，避免设备指纹随清数据变化）。 */
    suspend fun clearAll() {
        ctx.prefs.edit { p ->
            val deviceId = p[SettingsKeys.DEVICE_ID]
            val fingerprintSecret = p[SettingsKeys.FINGERPRINT_SECRET]
            p.clear()
            if (!deviceId.isNullOrBlank()) p[SettingsKeys.DEVICE_ID] = deviceId
            if (!fingerprintSecret.isNullOrBlank()) p[SettingsKeys.FINGERPRINT_SECRET] = fingerprintSecret
        }
        cachedCurrentPhone = ""
        cachedDeviceOwnerPhone = ""
        GroupRefreshSession.reset()
        SharedRequestCache.clearAll()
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

    /**
     * 合并导入的已保存地点：按 poiUid / 6 位坐标去重，只补充本机没有的新地点，
     * 不修改已有地点，也不删除任何现有地点。返回实际新增数量。
     */
    suspend fun mergeSavedLocations(locations: List<SavedLocation>): Int {
        if (locations.isEmpty()) return 0
        var added = 0
        ctx.prefs.edit { p ->
            val list = SavedLocationCodec.decodeList(p[SettingsKeys.SAVED_LOCS].orEmpty()).toMutableList()
            val now = System.currentTimeMillis()
            for (loc in locations) {
                val lat = loc.lat.trim()
                val lng = loc.lng.trim()
                val fullName = loc.fullName.trim()
                val remark = SavedLocationCodec.trimRemark(loc.remark)
                if (lat.isEmpty() || lng.isEmpty()) {
                    // 没有坐标的地点仅在没有同名条目时补充，避免产生空坐标垃圾数据
                    if (fullName.isNotEmpty() && list.none { it.fullName.trim() == fullName && it.lat.isBlank() }) {
                        val id = if (loc.id.isNotBlank() && list.none { it.id == loc.id }) loc.id else UUID.randomUUID().toString()
                        list.add(
                            SavedLocation(
                                id = id,
                                remark = remark,
                                fullName = fullName,
                                lat = "",
                                lng = "",
                                source = if (loc.source == SavedLocation.SOURCE_BAIDU) SavedLocation.SOURCE_BAIDU else SavedLocation.SOURCE_MANUAL,
                                poiUid = loc.poiUid.trim(),
                                province = loc.province.trim(),
                                city = loc.city.trim(),
                                district = loc.district.trim(),
                                createdAt = now,
                                updatedAt = now
                            )
                        )
                        added++
                    }
                    continue
                }
                val norm = runCatching { SignLocation.fromInput(lat, lng, fullName) }.getOrNull() ?: continue
                val uid = loc.poiUid.trim()
                if (SavedLocationCodec.findDuplicate(list, uid, norm.latitude, norm.longitude) != null) continue
                val id = if (loc.id.isNotBlank() && list.none { it.id == loc.id }) loc.id else UUID.randomUUID().toString()
                list.add(
                    SavedLocation(
                        id = id,
                        remark = remark,
                        fullName = norm.text,
                        lat = norm.latitude,
                        lng = norm.longitude,
                        source = if (loc.source == SavedLocation.SOURCE_BAIDU) SavedLocation.SOURCE_BAIDU else SavedLocation.SOURCE_MANUAL,
                        poiUid = uid,
                        province = loc.province.trim(),
                        city = loc.city.trim(),
                        district = loc.district.trim(),
                        createdAt = if (loc.createdAt > 0L) loc.createdAt else now,
                        updatedAt = now
                    )
                )
                added++
            }
            if (added > 0) {
                p[SettingsKeys.SAVED_LOCS] = SavedLocationCodec.encodeList(list)
            }
        }
        return added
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
