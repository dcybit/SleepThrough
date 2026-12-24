package com.cx.sign.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface SignLogDao {
    /** 最多保留的每账号签到记录条数。 */
    companion object {
        const val MAX_LOGS_PER_ACCOUNT = 100
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: SignLog)

    /** 插入后裁剪该账号旧记录，只保留最近 100 条，避免数据库无限增长。 */
    @Transaction
    suspend fun insertAndTrim(log: SignLog) {
        insert(log)
        trimLogs(log.phone, MAX_LOGS_PER_ACCOUNT)
    }

    /** 只返回指定账号自己的最近 100 条签到记录，保证各账号记录/完成状态互不串用。 */
    @Query("SELECT * FROM sign_logs WHERE phone = :phone ORDER BY timestamp DESC, id DESC LIMIT 100")
    fun recentLogs(phone: String): Flow<List<SignLog>>

    /** 删除指定账号超出最近 [keep] 条的旧记录。 */
    @Query(
        "DELETE FROM sign_logs WHERE phone = :phone AND id NOT IN (" +
            "SELECT id FROM sign_logs WHERE phone = :phone ORDER BY timestamp DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimLogs(phone: String, keep: Int = MAX_LOGS_PER_ACCOUNT)

    /** 旧版本日志没有账号字段：仅迁移归属到主账号一次，之后严格按账号隔离。 */
    @Query("UPDATE sign_logs SET phone = :phone WHERE phone = ''")
    suspend fun bindLegacyLogs(phone: String)

    @Query("SELECT COUNT(*) FROM sign_logs WHERE phone = :phone AND activityId = :activityId AND result = '签到成功'")
    suspend fun countSuccess(phone: String, activityId: String): Int
}