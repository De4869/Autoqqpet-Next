package io.github.juwanhwang.autoqqpet.optimizer

import io.github.juwanhwang.autoqqpet.pet.Attr
import io.github.juwanhwang.autoqqpet.pet.CourseInfo
import java.time.Duration
import java.time.LocalDateTime

/**
 * 通用 8 小时 / 12 小时疲劳策略与三档进度计算（纯函数，无 Android 依赖，可单测）。
 *
 * QQ 宠物每日学习 + 打工累计时长三档：
 *  - 0 ~ 480 分钟（0–8h）：100% 全额收益
 *  - 480 ~ 720 分钟（8–12h）：25% 二五折
 *  - 720+ 分钟（12h 以上）：10% 一折
 */
object FatiguePolicy {

    const val FULL_TIER_MIN = 480
    const val QUARTER_TIER_MIN = 720

    const val MODE_NORMAL = "normal"
    const val MODE_ADV_8H = "adv_8h"
    const val MODE_REST_8H = "rest_8h"
    const val MODE_REST_12H = "rest_12h"
    const val MODE_DRAW_8H = "draw_8h"

    enum class Action {
        /** 维持原有调度逻辑（按疲劳折算继续跑）。 */
        NORMAL,
        /** 满 8h 后不打折刷学工，只刷冒险直到金币池见底，见底后休眠到次日零点。 */
        ADV_ONLY_OR_REST,
        /** 到达疲劳线后直接停止主任务，休眠到次日零点（省电降风控）。 */
        REST_UNTIL_MIDNIGHT,
        /** 满 8h 后转刷最便宜最短的目标属性课程，利用“疲劳不影响隐藏职业抽奖”高频抽奖。 */
        DRAW_CHEAP_COURSE,
    }

    /** 根据设置与今日已累计学工分钟数，决定是否接管决策。 */
    fun resolve(mode: String, fatigueMin: Int): Action = when (mode) {
        MODE_ADV_8H -> if (fatigueMin >= FULL_TIER_MIN) Action.ADV_ONLY_OR_REST else Action.NORMAL
        MODE_REST_8H -> if (fatigueMin >= FULL_TIER_MIN) Action.REST_UNTIL_MIDNIGHT else Action.NORMAL
        MODE_REST_12H -> if (fatigueMin >= QUARTER_TIER_MIN) Action.REST_UNTIL_MIDNIGHT else Action.NORMAL
        MODE_DRAW_8H -> if (fatigueMin >= FULL_TIER_MIN) Action.DRAW_CHEAP_COURSE else Action.NORMAL
        else -> Action.NORMAL
    }

    /** 当前所处收益倍率（100 / 25 / 10）。 */
    fun tierPct(fatigueMin: Int): Int = when {
        fatigueMin < FULL_TIER_MIN -> 100
        fatigueMin < QUARTER_TIER_MIN -> 25
        else -> 10
    }

    /** 是否仍处于 0–8 小时全额收益窗口内。 */
    fun isFullTier(fatigueMin: Int): Boolean = fatigueMin < FULL_TIER_MIN

    /** 首页三档疲劳进度展示数据。 */
    data class TierStatus(
        val minutes: Int,
        val tierPct: Int,
        val badge: String,
        val detail: String,
        /** 0~8h 段占比（0..1）。 */
        val fullFrac: Float,
        /** 8~12h 段占比（0..1）。 */
        val quarterFrac: Float,
        /** 12~16h 展示段占比（0..1）。 */
        val lowFrac: Float,
    )

    fun statusOf(studyWorkMin: Int): TierStatus {
        val m = studyWorkMin.coerceAtLeast(0)
        val pct = tierPct(m)
        val badge = when (pct) {
            100 -> "全额 100%"
            25 -> "二五折 25%"
            else -> "一折 10%"
        }
        val detail = when (pct) {
            100 -> "全额还剩 ${formatMin(FULL_TIER_MIN - m)}"
            25 -> "距一折还剩 ${formatMin(QUARTER_TIER_MIN - m)}"
            else -> "今日学工已超 12 小时"
        }
        return TierStatus(
            minutes = m,
            tierPct = pct,
            badge = badge,
            detail = detail,
            fullFrac = (m.coerceAtMost(FULL_TIER_MIN) / FULL_TIER_MIN.toFloat()).coerceIn(0f, 1f),
            quarterFrac = ((m - FULL_TIER_MIN).coerceIn(0, QUARTER_TIER_MIN - FULL_TIER_MIN) /
                (QUARTER_TIER_MIN - FULL_TIER_MIN).toFloat()).coerceIn(0f, 1f),
            lowFrac = ((m - QUARTER_TIER_MIN).coerceIn(0, 240) / 240f).coerceIn(0f, 1f),
        )
    }

    private fun formatMin(min: Int): String {
        val m = min.coerceAtLeast(0)
        val h = m / 60
        val rem = m % 60
        return when {
            h > 0 && rem > 0 -> "${h}h${rem}m"
            h > 0 -> "${h}h"
            else -> "${rem}m"
        }
    }

    /**
     * 满 8h 后抽隐藏职业专用选课：优先匹配目标属性，选时长最短、学费最低且扣完不穿预留金币的课。
     */
    fun pickDrawCourse(
        courses: List<CourseInfo>,
        targetAttr: Attr,
        gold: Int,
        goldReserve: Int,
    ): CourseInfo? {
        val budget = gold - goldReserve
        val affordable = courses.filter { it.canDo && it.durationMin > 0 && it.fee <= budget }
        if (affordable.isEmpty()) return null
        val matched = if (targetAttr != Attr.STRENGTH && targetAttr != Attr.INTEL && targetAttr != Attr.CHARM) affordable
        else affordable.filter { it.attr == targetAttr }.ifEmpty { affordable }
        return matched.minWithOrNull(compareBy<CourseInfo> { it.durationMin }.thenBy { it.fee })
    }

    /** 距离次日 00:01:00 的毫秒数（至少 60 秒）。 */
    fun msUntilNextDay(now: LocalDateTime): Long {
        val next = now.toLocalDate().plusDays(1).atTime(0, 1)
        return Duration.between(now, next).toMillis().coerceAtLeast(60_000L)
    }
}
