package com.cx.sign.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SignLogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: SignLog)

    @Query("SELECT * FROM sign_logs ORDER BY timestamp DESC LIMIT 200")
    fun recentLogs(): Flow<List<SignLog>>

    @Query("SELECT COUNT(*) FROM sign_logs WHERE activityId = :activityId AND result = '签到成功'")
    suspend fun countSuccess(activityId: String): Int
}
