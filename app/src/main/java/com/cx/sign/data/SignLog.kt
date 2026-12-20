package com.cx.sign.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sign_logs")
data class SignLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val courseName: String,
    val activityId: String,
    val activityName: String,
    val signType: Int,          // 0普通 2二维码 3手势 4位置 5签到码
    val groupChatId: String? = null,   // 群签才有
    val result: String,
    val timestamp: Long = System.currentTimeMillis()
)
