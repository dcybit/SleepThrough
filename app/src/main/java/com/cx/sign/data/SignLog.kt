package com.cx.sign.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sign_logs")
data class SignLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val courseName: String,
    val activityId: String,
    val activityName: String,
    val signType: Int,          // 0普通 2二维码 3手势 4位置 5签到码 6拍照（普通签到+需要照片）
    val groupChatId: String? = null,   // 群签才有
    val result: String,
    val timestamp: Long = System.currentTimeMillis(),
    /** 产生该日志的账号手机号（空串仅见于历史旧数据，会迁移归属到首个打开记录的账号）。 */
    val phone: String = ""
)
