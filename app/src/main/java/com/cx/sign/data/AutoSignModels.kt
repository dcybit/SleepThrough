package com.cx.sign.data

import com.cx.sign.network.SignLocation
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * 签退策略中的一个时间段，仅在 [date]（yyyy-MM-dd）所选日期当天生效，不会每天重复。
 * startMinute / endMinute 为当天 0 点起的分钟数；endMinute < startMinute 表示跨午夜到次日。
 */
@Serializable
data class SignOutWindow(
    val id: String = System.nanoTime().toString(),
    val startMinute: Int,
    val endMinute: Int,
    val date: String = ""
) {
    val parsedDate: LocalDate?
        get() = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    val hasValidDate: Boolean get() = parsedDate != null

    val rangeText: String
        get() {
            val range = "${AutoSignSchedule.formatMinute(startMinute)} - ${AutoSignSchedule.formatMinute(endMinute)}"
            return if (endMinute in 0 until startMinute) "$range（次日）" else range
        }

    /** 带生效日期的完整展示，空白旧数据提示未设置日期。 */
    val dateRangeText: String
        get() = "${date.trim().ifEmpty { "未设置生效日期" }} $rangeText"
}

/**
 * 课程签退策略（属于自动化设置的一部分）。
 * 自动化签到时间段内识别到签退活动会立即按本策略执行，不等待签退时间段；
 * [windows] 为可选的补充时间段，仅在所选日期当天（或跨午夜延续到次日凌晨）额外轮询待签退活动，
 * [closeOnSuccess] 控制签退成功后是否自动关闭当前时间段的签退策略。
 */
@Serializable
data class SignOutPolicy(
    val intervalSec: Int = 60,
    val autoNormal: Boolean = true,
    val autoLocation: Boolean = true,
    val autoPhoto: Boolean = true,
    /** 签退成功后自动关闭本时间段的签退策略（下一时间段自动恢复） */
    val closeOnSuccess: Boolean = true,
    // 签退位置签到地点（留空时回退对应课程签到地点）
    val locLat: String = "",
    val locLng: String = "",
    val locText: String = "",
    // 签退拍照签到照片（留空时回退对应课程签到照片）
    val photoObjectId: String = "",
    val photoLocalPath: String = "",
    // 可选的补充签退时间段（可为空；不为空时每条都必须有有效日期且不能重叠）
    val windows: List<SignOutWindow> = emptyList()
) {
    val hasLocation: Boolean get() = locLat.isNotBlank() && locLng.isNotBlank()
    // 分享导入的照片会先清空 objectId、仅保留本地原图路径，等首次自动签到时再上传换新凭证；
    // 因此只要 objectId 或本地路径任一存在，就视为本层已配置独立照片（避免继承逻辑忽略导入的签退照片）。
    val hasPhoto: Boolean get() = photoObjectId.isNotBlank() || photoLocalPath.isNotBlank()

    fun normalized(): SignOutPolicy = copy(
        intervalSec = intervalSec.coerceIn(AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC),
        photoObjectId = photoObjectId.trim(),
        windows = windows.map { it.copy(date = it.date.trim()) }
    )

    /** 校验并规范化签退策略；签退时间段为可选项，填写时校验日期、时间与重叠。返回 (规范化设置, 错误信息)。 */
    fun validated(): Pair<SignOutPolicy?, String?> {
        var d = normalized()
        for (w in d.windows) {
            if (!w.hasValidDate) {
                return null to "签退时间段 ${w.rangeText} 未设置有效生效日期，请删除后重新添加"
            }
            if (w.startMinute !in 0 until AutoSignSchedule.MINUTES_PER_DAY ||
                w.endMinute !in 0 until AutoSignSchedule.MINUTES_PER_DAY
            ) {
                return null to "签退时间段 ${w.dateRangeText} 时间无效，请重新设置"
            }
            if (w.startMinute == w.endMinute) {
                return null to "签退时间段开始与结束时间不能相同（${w.dateRangeText}）"
            }
        }
        SignOutSchedule.findOverlap(d.windows)?.let { (a, b) ->
            return null to "签退时间段存在重叠：${a.rangeText} 与 ${b.rangeText} 重叠，请调整后再保存"
        }
        val lat = d.locLat.trim()
        val lng = d.locLng.trim()
        if (lat.isEmpty() && lng.isEmpty()) {
            d = d.copy(locLat = "", locLng = "", locText = "")
        } else {
            val norm = runCatching { SignLocation.fromInput(lat, lng, d.locText) }.getOrNull()
                ?: return null to "签退位置签到地点格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
            d = d.copy(locLat = norm.latitude, locLng = norm.longitude, locText = norm.text)
        }
        return d to null
    }

    /** 用于运行期判断配置是否发生变化的签名。 */
    fun signature(): String = buildString {
        append(intervalSec).append('|')
        append(autoNormal).append('|').append(autoLocation).append('|').append(autoPhoto).append('|')
        append(closeOnSuccess).append('|')
        append(locLat).append(',').append(locLng).append(',').append(locText).append('|')
        append(photoObjectId).append(',').append(photoLocalPath).append('|')
        windows.forEach {
            append(it.id).append('@').append(it.date).append(':')
                .append(it.startMinute).append('-').append(it.endMinute).append(';')
        }
    }
}

/**
 * 课程签到的一套完整运行设置。
 * 既可以作为默认设置（[AutoSignConfig.defaultCourse]），
 * 也可以作为某个时间段的独立设置（[AutoSignSlot.courseSettings]）。
 */
@Serializable
data class CourseSignSettings(
    val intervalSec: Int = 60,
    // 处理方式开关
    val autoNormal: Boolean = true,
    val autoLocation: Boolean = true,
    val autoQr: Boolean = true,
    // 拍照签到：使用配置的照片自动提交
    val autoPhoto: Boolean = true,
    // 二维码/签到码/手势签到被教师添加指定地点时，使用独立指定地点自动提交
    val autoDesignatedLocation: Boolean = true,
    // 检测到签到成功后，只停止当前时间段的课程签到刷新（下一时间段恢复）
    val stopOnSuccess: Boolean = true,
    // 本套设置的普通位置签到地点（留空时回退默认地点）
    val locLat: String = "",
    val locLng: String = "",
    val locText: String = "",
    // 指定地点签到独立位置（留空时回退默认指定地点 / 普通位置签到地点）
    val specLocLat: String = "",
    val specLocLng: String = "",
    val specLocText: String = "",
    // 拍照签到照片 objectId 与本地预览图路径
    val photoObjectId: String = "",
    val photoLocalPath: String = "",
    // 课程签退策略
    val signOutPolicy: SignOutPolicy = SignOutPolicy()
) {
    val hasLocation: Boolean get() = locLat.isNotBlank() && locLng.isNotBlank()
    val hasSpecLocation: Boolean get() = specLocLat.isNotBlank() && specLocLng.isNotBlank()
    // 同 SignOutPolicy：仅剩本地路径（分享导入待首次上传）也视为已配置独立照片，保证继承路径不丢。
    val hasPhoto: Boolean get() = photoObjectId.isNotBlank() || photoLocalPath.isNotBlank()

    fun normalized(): CourseSignSettings = copy(
        intervalSec = intervalSec.coerceIn(AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC),
        photoObjectId = photoObjectId.trim(),
        signOutPolicy = signOutPolicy.normalized()
    )

    /** 校验并规范化手动输入的地点/照片字段与签退策略（签退时间段可选）。返回 (规范化设置, 错误信息)。 */
    fun validated(): Pair<CourseSignSettings?, String?> {
        var d = normalized()
        val lat = d.locLat.trim()
        val lng = d.locLng.trim()
        if (lat.isEmpty() && lng.isEmpty()) {
            d = d.copy(locLat = "", locLng = "", locText = "")
        } else {
            val norm = runCatching { SignLocation.fromInput(lat, lng, d.locText) }.getOrNull()
                ?: return null to "课程位置签到地点格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
            d = d.copy(locLat = norm.latitude, locLng = norm.longitude, locText = norm.text)
        }
        val specLat = d.specLocLat.trim()
        val specLng = d.specLocLng.trim()
        if (specLat.isEmpty() && specLng.isEmpty()) {
            d = d.copy(specLocLat = "", specLocLng = "", specLocText = "")
        } else {
            val norm = runCatching { SignLocation.fromInput(specLat, specLng, d.specLocText) }.getOrNull()
                ?: return null to "指定地点签到位置格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
            d = d.copy(specLocLat = norm.latitude, specLocLng = norm.longitude, specLocText = norm.text)
        }
        val (policy, policyErr) = d.signOutPolicy.validated()
        if (policy == null) return null to policyErr
        d = d.copy(signOutPolicy = policy)
        return d to null
    }
}

/**
 * 群聊签到的一套完整运行设置。
 * 既可以作为默认设置（[AutoSignConfig.defaultGroup]），
 * 也可以作为某个时间段的独立设置（[AutoSignSlot.groupSettings]）。
 */
@Serializable
data class GroupSignSettings(
    val intervalSec: Int = 60,
    // 目标群聊：始终按用户选中的 chatIds 刷新（不再支持遍历全部群聊）
    // allGroups 仅为兼容旧版本数据保留，规范化时固定为 false
    val allGroups: Boolean = false,
    val chatIds: List<String> = emptyList(),
    // 处理方式开关
    val autoNormal: Boolean = true,
    val autoLocation: Boolean = true,
    val autoPhoto: Boolean = true,
    // 课程群里的签到卡片（courseInfo 非空）也交给课程签到流程处理
    val autoCourseCard: Boolean = false,
    // 群签成功后只停止当前时间段的群聊签到刷新（下一时间段恢复）
    val stopOnSuccess: Boolean = true,
    // 群位置签到地点（留空回退默认群地点 / 课程位置签到地点）
    val locLat: String = "",
    val locLng: String = "",
    val locText: String = "",
    // 拍照群签照片 objectId 与本地预览图路径
    val photoObjectId: String = "",
    val photoLocalPath: String = ""
) {
    val hasLocation: Boolean get() = locLat.isNotBlank() && locLng.isNotBlank()
    // 同 CourseSignSettings：分享导入的群聊照片暂存为本地路径，待首次自动签到上传后再写回 objectId。
    val hasPhoto: Boolean get() = photoObjectId.isNotBlank() || photoLocalPath.isNotBlank()

    fun normalized(): GroupSignSettings = copy(
        intervalSec = intervalSec.coerceIn(AutoSignConfig.MIN_INTERVAL_SEC, AutoSignConfig.MAX_INTERVAL_SEC),
        allGroups = false,
        chatIds = chatIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        photoObjectId = photoObjectId.trim()
    )

    /** 校验并规范化地点/群聊范围；返回 (规范化设置, 错误信息)。 */
    fun validated(): Pair<GroupSignSettings?, String?> {
        var d = normalized()
        val lat = d.locLat.trim()
        val lng = d.locLng.trim()
        if (lat.isEmpty() && lng.isEmpty()) {
            d = d.copy(locLat = "", locLng = "", locText = "")
        } else {
            val norm = runCatching { SignLocation.fromInput(lat, lng, d.locText) }.getOrNull()
                ?: return null to "群位置签到地点格式不正确：纬度填 -90~90、经度填 -180~180 的十进制数字"
            d = d.copy(locLat = norm.latitude, locLng = norm.longitude, locText = norm.text)
        }
        if (d.chatIds.isEmpty()) {
            return null to "请至少选择一个目标群聊"
        }
        return d to null
    }
}

/**
 * 一周内的一个自动签到时间段。
 * day 采用 ISO 星期：1=周一 ... 7=周日。
 * startMinute / endMinute 为当天 0 点起的分钟数；endMinute < startMinute 表示跨午夜到次日。
 *
 * 每个时间段都可以单独开关课程签到 / 群聊签到，并分别为两类签到选择：
 * - 复用默认设置（courseSettings / groupSettings 为 null）；
 * - 本时间段单独设置（非 null，包含刷新间隔、处理开关、成功后停止、地点与照片等全部字段）。
 */
@Serializable
data class AutoSignSlot(
    val id: String = System.nanoTime().toString(),
    val day: Int,
    val startMinute: Int,
    val endMinute: Int,
    val enabled: Boolean = true,
    val courseEnabled: Boolean = true,
    val groupEnabled: Boolean = true,
    val courseSettings: CourseSignSettings? = null,
    val groupSettings: GroupSignSettings? = null
) {
    /** 本时间段是否实际参与课程签到。 */
    val courseActive: Boolean get() = enabled && courseEnabled
    /** 本时间段是否实际参与群聊签到。 */
    val groupActive: Boolean get() = enabled && groupEnabled
    val usesDefaultCourse: Boolean get() = courseSettings == null
    val usesDefaultGroup: Boolean get() = groupSettings == null
}

/** 自动签到配置：默认设置 + 每周计划。 */
@Serializable
data class AutoSignConfig(
    val defaultCourse: CourseSignSettings = CourseSignSettings(),
    val defaultGroup: GroupSignSettings = GroupSignSettings(),
    val slots: List<AutoSignSlot> = emptyList()
) {
    companion object {
        const val MIN_INTERVAL_SEC = 30
        const val MAX_INTERVAL_SEC = 900
    }

    /** 规范化开关关系与刷新间隔，避免旧数据/异常数据造成“已停用却仍参与调度”。 */
    fun normalized(): AutoSignConfig = copy(
        defaultCourse = defaultCourse.normalized(),
        defaultGroup = defaultGroup.normalized(),
        slots = slots.map { slot ->
            val courseOn = slot.enabled && slot.courseEnabled
            val groupOn = slot.enabled && slot.groupEnabled
            slot.copy(
                enabled = courseOn || groupOn,
                courseEnabled = courseOn,
                groupEnabled = groupOn,
                courseSettings = slot.courseSettings?.normalized(),
                groupSettings = slot.groupSettings?.normalized()
            )
        }
    )

    /** 本时间段生效的课程签到设置：独立设置 > 默认。 */
    fun courseSettingsFor(slot: AutoSignSlot?): CourseSignSettings =
        slot?.courseSettings ?: defaultCourse

    /** 本时间段生效的课程签退策略：独立设置 > 默认。 */
    fun signOutPolicyFor(slot: AutoSignSlot?): SignOutPolicy =
        courseSettingsFor(slot).signOutPolicy

    /** 课程签退位置签到地点：签退策略独立地点 > 本时间段课程地点 > 默认课程地点。 */
    fun signOutLocationFor(slot: AutoSignSlot?): Triple<String, String, String> {
        val sp = signOutPolicyFor(slot)
        if (sp.hasLocation) return Triple(sp.locLat, sp.locLng, sp.locText)
        return courseLocationFor(slot)
    }

    /** 课程签退拍照签到照片：签退策略独立照片 > 课程签到照片。 */
    fun signOutPhotoFor(slot: AutoSignSlot?): String {
        val sp = signOutPolicyFor(slot)
        if (sp.hasPhoto) return sp.photoObjectId
        return coursePhotoFor(slot)
    }

    /** 课程签退拍照签到照片的本地预览图路径。 */
    fun signOutPhotoPathFor(slot: AutoSignSlot?): String {
        val sp = signOutPolicyFor(slot)
        if (sp.hasPhoto && sp.photoLocalPath.isNotBlank()) return sp.photoLocalPath
        return coursePhotoPathFor(slot)
    }

    /** 本时间段生效的群聊签到设置：独立设置 > 默认。 */
    fun groupSettingsFor(slot: AutoSignSlot?): GroupSignSettings =
        slot?.groupSettings ?: defaultGroup

    /** 课程位置签到地点：本时间段独立地点 > 默认地点。 */
    fun courseLocationFor(slot: AutoSignSlot?): Triple<String, String, String> {
        val cs = courseSettingsFor(slot)
        if (cs.hasLocation) return Triple(cs.locLat, cs.locLng, cs.locText)
        return Triple(defaultCourse.locLat, defaultCourse.locLng, defaultCourse.locText)
    }

    /**
     * 指定地点签到（二维码/签到码/手势）使用的独立位置：
     * 本时间段独立指定地点 > 默认指定地点 > 课程位置签到地点（兜底）。
     */
    fun designatedLocationFor(slot: AutoSignSlot?): Triple<String, String, String> {
        val cs = courseSettingsFor(slot)
        if (cs.hasSpecLocation) return Triple(cs.specLocLat, cs.specLocLng, cs.specLocText)
        if (defaultCourse.hasSpecLocation) {
            return Triple(defaultCourse.specLocLat, defaultCourse.specLocLng, defaultCourse.specLocText)
        }
        return courseLocationFor(slot)
    }

    /** 群位置签到地点：本时间段群地点 > 默认群地点 > 课程位置签到地点。 */
    fun groupLocationFor(slot: AutoSignSlot?): Triple<String, String, String> {
        val gs = groupSettingsFor(slot)
        if (gs.hasLocation) return Triple(gs.locLat, gs.locLng, gs.locText)
        if (defaultGroup.hasLocation) {
            return Triple(defaultGroup.locLat, defaultGroup.locLng, defaultGroup.locText)
        }
        return courseLocationFor(slot)
    }

    /**
     * 本时间段实际刷新的目标群聊：
     * 独立设置时使用本时间段选中的群聊；复用默认时使用默认选中的群聊。
     * 未选择时返回空列表（不会回退成遍历全部群聊）。
     */
    fun groupChatIdsFor(slot: AutoSignSlot?): List<String> {
        val gs = groupSettingsFor(slot)
        return gs.chatIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    /** 课程拍照签到照片：本时间段照片 > 默认课程照片。 */
    fun coursePhotoFor(slot: AutoSignSlot?): String {
        val cs = courseSettingsFor(slot)
        if (cs.hasPhoto) return cs.photoObjectId
        return defaultCourse.photoObjectId
    }

    /** 课程拍照签到照片的本地预览图路径（用于设置页与计划卡片展示）。 */
    fun coursePhotoPathFor(slot: AutoSignSlot?): String {
        val cs = courseSettingsFor(slot)
        if (cs.hasPhoto && cs.photoLocalPath.isNotBlank()) return cs.photoLocalPath
        return defaultCourse.photoLocalPath
    }

    /** 群聊拍照签到照片：本时间段照片 > 默认群聊照片。 */
    fun groupPhotoFor(slot: AutoSignSlot?): String {
        val gs = groupSettingsFor(slot)
        if (gs.hasPhoto) return gs.photoObjectId
        return defaultGroup.photoObjectId
    }

    /** 群聊拍照签到照片的本地预览图路径。 */
    fun groupPhotoPathFor(slot: AutoSignSlot?): String {
        val gs = groupSettingsFor(slot)
        if (gs.hasPhoto && gs.photoLocalPath.isNotBlank()) return gs.photoLocalPath
        return defaultGroup.photoLocalPath
    }

    /**
     * 已保存的课程签到照片凭证（objectId 与本地预览路径），用于云盘上传被拒时回退复用。
     * 优先默认课程照片与签退照片，其次最近的时间段照片。
     */
    fun availableCoursePhotoCredential(): Pair<String, String> {
        val list = mutableListOf<Pair<String, String>>()
        list += defaultCourse.photoObjectId to defaultCourse.photoLocalPath
        defaultCourse.signOutPolicy.let { list += it.photoObjectId to it.photoLocalPath }
        slots.asReversed().forEach { slot ->
            slot.courseSettings?.let { cs ->
                list += cs.photoObjectId to cs.photoLocalPath
                list += cs.signOutPolicy.photoObjectId to cs.signOutPolicy.photoLocalPath
            }
        }
        return list.firstOrNull { it.first.isNotBlank() } ?: ("" to "")
    }

    /** 已保存的群聊签到照片凭证（objectId 与本地预览路径），用于云盘上传被拒时回退复用。 */
    fun availableGroupPhotoCredential(): Pair<String, String> {
        val list = mutableListOf<Pair<String, String>>()
        list += defaultGroup.photoObjectId to defaultGroup.photoLocalPath
        slots.asReversed().forEach { slot ->
            slot.groupSettings?.let { gs -> list += gs.photoObjectId to gs.photoLocalPath }
        }
        return list.firstOrNull { it.first.isNotBlank() } ?: ("" to "")
    }
}

data class AutoSignStartCheck(
    val error: String? = null,
    val warning: String? = null
)

/**
 * 开启自动签到前的校验：阻断性错误（缺少必要地点 / 群聊范围）与提醒（未配置照片，运行时该类签到会记为需手动）。
 * 每个时间段使用其生效设置（独立设置或默认）检查。
 */
fun validateAutoSignStart(config: AutoSignConfig): AutoSignStartCheck {
    val cfg = config.normalized()
    val enabledSlots = cfg.slots.filter { it.courseActive || it.groupActive }
    if (enabledSlots.isEmpty()) {
        return AutoSignStartCheck(error = "请先在每周计划中添加并启用至少一个时间段")
    }
    AutoSignSchedule.findOverlap(cfg)?.let { (a, b) ->
        return AutoSignStartCheck(
            error = "每周计划存在重叠时间段：${AutoSignSchedule.dayName(a.day)} ${AutoSignSchedule.slotRangeText(a)} 与 " +
                "${AutoSignSchedule.dayName(b.day)} ${AutoSignSchedule.slotRangeText(b)} 重叠，请调整后再开启"
        )
    }
    var warning: String? = null
    for (slot in enabledSlots) {
        val label = "${AutoSignSchedule.dayName(slot.day)} ${AutoSignSchedule.slotRangeText(slot)}"
        if (slot.courseActive) {
            val cs = cfg.courseSettingsFor(slot)
            val (_, soErr) = cs.signOutPolicy.validated()
            if (soErr != null) {
                return AutoSignStartCheck(error = "时间段 $label $soErr")
            }
            if (cs.autoLocation) {
                val (lat, lng, text) = cfg.courseLocationFor(slot)
                if (runCatching { SignLocation.fromInput(lat, lng, text) }.isFailure) {
                    return AutoSignStartCheck(error = "时间段 $label 未设置有效的课程位置签到地点，请在时间段设置或默认设置中设置")
                }
            }
            if (cs.signOutPolicy.autoLocation) {
                val (lat, lng, text) = cfg.signOutLocationFor(slot)
                if (runCatching { SignLocation.fromInput(lat, lng, text) }.isFailure) {
                    return AutoSignStartCheck(error = "时间段 $label 未设置有效的签退位置签到地点，请在签退策略或课程位置签到地点中设置")
                }
            }
            if (cs.autoPhoto && cfg.coursePhotoFor(slot).isBlank() && cfg.coursePhotoPathFor(slot).isBlank()) {
                warning = "未配置照片的课程拍照签到将需手动处理"
            }
            if (cs.signOutPolicy.autoPhoto && cfg.signOutPhotoFor(slot).isBlank() && cfg.signOutPhotoPathFor(slot).isBlank()) {
                warning = "未配置照片的课程签退拍照签到将需手动处理"
            }
        }
        if (slot.groupActive) {
            val gs = cfg.groupSettingsFor(slot)
            if (cfg.groupChatIdsFor(slot).isEmpty()) {
                return AutoSignStartCheck(error = "时间段 $label 已启用群聊签到但未选择目标群聊，请在时间段设置或默认设置中选择群聊")
            }
            if (gs.autoLocation) {
                val (lat, lng, text) = cfg.groupLocationFor(slot)
                if (runCatching { SignLocation.fromInput(lat, lng, text) }.isFailure) {
                    return AutoSignStartCheck(error = "时间段 $label 未设置有效的群位置签到地点，请在时间段设置或默认设置中设置")
                }
            }
            if (gs.autoPhoto && cfg.groupPhotoFor(slot).isBlank() && cfg.groupPhotoPathFor(slot).isBlank()) {
                warning = "未配置照片的群聊拍照签到将需手动处理"
            }
        }
    }
    return AutoSignStartCheck(warning = warning)
}

object AutoSignSchedule {
    const val MINUTES_PER_DAY = 24 * 60
    private const val MINUTES_PER_WEEK = 7 * MINUTES_PER_DAY
    private val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    fun dayName(day: Int): String = dayNames.getOrElse(day - 1) { "周?" }

    fun formatMinute(minute: Int): String {
        val m = minute.coerceIn(0, 24 * 60)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    fun parseTime(text: String): Int? {
        val s = text.trim().replace('：', ':')
        val parts = s.split(':')
        if (parts.size != 2) return null
        val h = parts[0].trim().toIntOrNull() ?: return null
        val m = parts[1].trim().toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    fun slotRangeText(slot: AutoSignSlot): String {
        val range = "${formatMinute(slot.startMinute)} - ${formatMinute(slot.endMinute)}"
        return if (slot.endMinute < slot.startMinute) "$range（次日）" else range
    }

    /**
     * 返回当前时刻所处的时间段；不在任何启用时间段内返回 null。
     * 若存在重叠时间段（例如旧数据），结果与列表顺序无关：优先取本次开始时刻最晚的时间段，
     * 开始时刻相同取持续时间更短的，仍相同按 id 字典序，保证选择稳定可预期。
     */
    fun activeSlot(config: AutoSignConfig, now: ZonedDateTime): AutoSignSlot? {
        val minuteOfDay = now.hour * 60 + now.minute
        val today = now.dayOfWeek.value
        val prevDay = if (today == 1) 7 else today - 1
        var best: AutoSignSlot? = null
        var bestElapsed = Int.MAX_VALUE
        var bestDuration = Int.MAX_VALUE
        for (slot in config.slots) {
            if (!slot.enabled || slot.startMinute == slot.endMinute) continue
            val elapsed: Int
            val duration: Int
            if (slot.startMinute < slot.endMinute) {
                if (slot.day != today || minuteOfDay < slot.startMinute || minuteOfDay >= slot.endMinute) continue
                elapsed = minuteOfDay - slot.startMinute
                duration = slot.endMinute - slot.startMinute
            } else {
                // 跨午夜：当天 start 之后，或次日 end 之前
                elapsed = when {
                    slot.day == today && minuteOfDay >= slot.startMinute -> minuteOfDay - slot.startMinute
                    slot.day == prevDay && minuteOfDay < slot.endMinute ->
                        minuteOfDay + MINUTES_PER_DAY - slot.startMinute
                    else -> continue
                }
                duration = slot.endMinute + MINUTES_PER_DAY - slot.startMinute
            }
            // 本次开始时刻最晚 ⇔ 已开始的分钟数最小
            val better = best == null ||
                elapsed < bestElapsed ||
                (elapsed == bestElapsed && duration < bestDuration) ||
                (elapsed == bestElapsed && duration == bestDuration && slot.id < best!!.id)
            if (better) {
                best = slot
                bestElapsed = elapsed
                bestDuration = duration
            }
        }
        return best
    }

    /** 时间段在“一周分钟轴”上的半开区间 [start, end)；跨午夜会延续到次日，周界循环由 overlaps 处理。 */
    private fun slotSpan(slot: AutoSignSlot): IntRange? {
        if (slot.startMinute == slot.endMinute || slot.day !in 1..7) return null
        val dayBase = (slot.day - 1) * MINUTES_PER_DAY
        val start = dayBase + slot.startMinute.coerceIn(0, MINUTES_PER_DAY - 1)
        val end = if (slot.startMinute < slot.endMinute) {
            dayBase + slot.endMinute.coerceIn(slot.startMinute + 1, MINUTES_PER_DAY)
        } else {
            dayBase + MINUTES_PER_DAY + slot.endMinute.coerceIn(0, MINUTES_PER_DAY - 1)
        }
        return start until end
    }

    private fun spansOverlap(a: IntRange, b: IntRange): Boolean {
        val aStart = a.first
        val aEnd = a.last + 1
        for (shift in intArrayOf(-MINUTES_PER_WEEK, 0, MINUTES_PER_WEEK)) {
            val bStart = b.first + shift
            val bEnd = b.last + 1 + shift
            if (aStart < bEnd && bStart < aEnd) return true
        }
        return false
    }

    /** 检查 candidate 是否与 config 中其他已启用时间段重叠（含跨午夜跨天重叠），返回冲突时间段或 null。 */
    fun overlapConflict(
        config: AutoSignConfig,
        candidate: AutoSignSlot,
        excludeId: String? = candidate.id
    ): AutoSignSlot? {
        if (!candidate.enabled) return null
        val candSpan = slotSpan(candidate) ?: return null
        return config.slots.firstOrNull { other ->
            other.enabled && other.id != excludeId && other.id != candidate.id &&
                slotSpan(other)?.let { spansOverlap(candSpan, it) } == true
        }
    }

    /** 找出配置中第一对相互重叠的启用时间段。 */
    fun findOverlap(config: AutoSignConfig): Pair<AutoSignSlot, AutoSignSlot>? {
        val slots = config.slots.filter { it.enabled && it.startMinute != it.endMinute }
        for (i in slots.indices) {
            val aSpan = slotSpan(slots[i]) ?: continue
            for (j in i + 1 until slots.size) {
                val bSpan = slotSpan(slots[j]) ?: continue
                if (spansOverlap(aSpan, bSpan)) return slots[i] to slots[j]
            }
        }
        return null
    }

    fun overlapMessage(other: AutoSignSlot): String =
        "与${dayName(other.day)} ${slotRangeText(other)} 时间段重叠，请调整开始时间或结束时间"

    /** 找出下一个将来开始的时间段起点；没有配置有效时间段时返回 null。 */
    fun nextStart(config: AutoSignConfig, now: ZonedDateTime): ZonedDateTime? {
        var best: ZonedDateTime? = null
        for (slot in config.slots) {
            if (!slot.enabled || slot.startMinute == slot.endMinute) continue
            for (offset in 0..7) {
                val date = now.toLocalDate().plusDays(offset.toLong())
                if (date.dayOfWeek.value != slot.day) continue
                val dt = date.atTime(slot.startMinute / 60, slot.startMinute % 60)
                    .atZone(now.zone)
                if (dt.isAfter(now) && (best == null || dt.isBefore(best))) best = dt
            }
        }
        return best
    }

    /**
     * 当前时间段这一次出现的唯一标识（日期 + 起止时刻），
     * 用于“成功后停止当前时间段”只对这一次时间段生效，下次同一时间段（明天/下周）自动恢复。
     */
    fun slotOccurrenceKey(slot: AutoSignSlot, now: ZonedDateTime): String {
        val minuteOfDay = now.hour * 60 + now.minute
        val startDate = if (slot.startMinute > slot.endMinute && minuteOfDay < slot.endMinute) {
            now.toLocalDate().minusDays(1)
        } else {
            now.toLocalDate()
        }
        val start = startDate.atTime(slot.startMinute / 60, slot.startMinute % 60).atZone(now.zone)
        val endDate = if (slot.startMinute < slot.endMinute) startDate else startDate.plusDays(1)
        val end = endDate.atTime(slot.endMinute / 60, slot.endMinute % 60).atZone(now.zone)
        return "${slot.id}@${start.toInstant().toEpochMilli()}-${end.toInstant().toEpochMilli()}"
    }
}

data class ActiveSignOutWindow(
    val window: SignOutWindow,
    val startMs: Long,
    val endMs: Long
) {
    val occurrenceKey: String get() = "${window.id}@$startMs-$endMs"
}

/** 签退时间段计算：每个时间段绑定到所选日期，仅在该日期当天（含跨午夜到次日凌晨的延续）生效，不会每天重复。 */
object SignOutSchedule {
    private const val MINUTES_PER_DAY = AutoSignSchedule.MINUTES_PER_DAY
    private val validWindows = { windows: List<SignOutWindow> ->
        windows.filter {
            it.startMinute in 0 until MINUTES_PER_DAY &&
                it.endMinute in 0 until MINUTES_PER_DAY &&
                it.startMinute != it.endMinute
        }
    }

    /** 以 epoch 分钟表示的区间（含起点不含终点），已把生效日期与跨午夜计算进去。 */
    private fun windowEpochSpan(w: SignOutWindow): LongRange? {
        val date = w.parsedDate ?: return null
        if (w.startMinute !in 0 until MINUTES_PER_DAY ||
            w.endMinute !in 0 until MINUTES_PER_DAY ||
            w.startMinute == w.endMinute
        ) return null
        val start = date.toEpochDay() * MINUTES_PER_DAY + w.startMinute
        val duration = if (w.startMinute < w.endMinute) {
            w.endMinute - w.startMinute
        } else {
            w.endMinute + MINUTES_PER_DAY - w.startMinute
        }
        return start until (start + duration)
    }

    /** 找出签退时间段中的第一对重叠（仅同一日期内或跨午夜延续到次日与次日时间段重叠）。 */
    fun findOverlap(windows: List<SignOutWindow>): Pair<SignOutWindow, SignOutWindow>? {
        val list = validWindows(windows)
        for (i in list.indices) {
            val aSpan = windowEpochSpan(list[i]) ?: continue
            for (j in i + 1 until list.size) {
                val bSpan = windowEpochSpan(list[j]) ?: continue
                if (aSpan.first <= bSpan.last && bSpan.first <= aSpan.last) {
                    return list[i] to list[j]
                }
            }
        }
        return null
    }

    /**
     * 当前时刻命中的签退时间段；不在任何签退时间段内返回 null。
     * 时间段仅在自身生效日期当天有效，不会在其它日期重复；旧数据重叠时优先取本次开始更晚的。
     */
    fun activeWindow(policy: SignOutPolicy, now: ZonedDateTime): ActiveSignOutWindow? {
        val today = now.toLocalDate()
        val minuteOfDay = now.hour * 60 + now.minute
        var best: ActiveSignOutWindow? = null
        var bestElapsed = Int.MAX_VALUE
        for (w in validWindows(policy.windows)) {
            val date = w.parsedDate ?: continue
            val startDate = when {
                w.startMinute < w.endMinute -> {
                    if (today != date || minuteOfDay < w.startMinute || minuteOfDay >= w.endMinute) continue
                    date
                }
                else -> {
                    when {
                        today == date && minuteOfDay >= w.startMinute -> date
                        today == date.plusDays(1) && minuteOfDay < w.endMinute -> date
                        else -> continue
                    }
                }
            }
            val start = startDate.atTime(w.startMinute / 60, w.startMinute % 60).atZone(now.zone)
            val endDate = if (w.startMinute < w.endMinute) startDate else startDate.plusDays(1)
            val end = endDate.atTime(w.endMinute / 60, w.endMinute % 60).atZone(now.zone)
            val elapsed = if (w.startMinute < w.endMinute) {
                minuteOfDay - w.startMinute
            } else {
                (minuteOfDay - w.startMinute + MINUTES_PER_DAY) % MINUTES_PER_DAY
            }
            val candidate = ActiveSignOutWindow(w, start.toInstant().toEpochMilli(), end.toInstant().toEpochMilli())
            if (best == null || elapsed < bestElapsed) {
                best = candidate
                bestElapsed = elapsed
            }
        }
        return best
    }

    /** 下一个将来开始的签退时间段起点（仅匹配各时间段自身的生效日期）；无则返回 null。 */
    fun nextStart(policy: SignOutPolicy, now: ZonedDateTime): ZonedDateTime? {
        var best: ZonedDateTime? = null
        for (w in validWindows(policy.windows)) {
            val date = w.parsedDate ?: continue
            val dt = date.atTime(w.startMinute / 60, w.startMinute % 60).atZone(now.zone)
            if (dt.isAfter(now) && (best == null || dt.isBefore(best))) best = dt
        }
        return best
    }

    fun nextStartMs(policy: SignOutPolicy, now: ZonedDateTime): Long? =
        nextStart(policy, now)?.toInstant()?.toEpochMilli()
}