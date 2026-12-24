package com.cx.sign.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** 风控事件记录（R11）：用于在界面展示近期风控信号与排查依据。 */
@Entity(tableName = "risk_events")
data class RiskEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val atMs: Long = System.currentTimeMillis(),
    val phone: String = "",
    val type: String = "",
    val message: String = "",
    val pauseUntilMs: Long = 0L
)

@Dao
interface RiskEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: RiskEvent)

    @Query("SELECT * FROM risk_events ORDER BY atMs DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<RiskEvent>>

    @Query("SELECT COUNT(*) FROM risk_events WHERE atMs >= :sinceMs")
    suspend fun countSince(sinceMs: Long): Int

    @Query("SELECT COUNT(*) FROM risk_events WHERE phone = :phone AND atMs >= :sinceMs")
    suspend fun countForPhoneSince(phone: String, sinceMs: Long): Int

    @Query("DELETE FROM risk_events WHERE atMs < :beforeMs")
    suspend fun deleteBefore(beforeMs: Long)
}