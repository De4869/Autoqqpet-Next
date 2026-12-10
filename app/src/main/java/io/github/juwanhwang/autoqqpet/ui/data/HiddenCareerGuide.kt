package io.github.juwanhwang.autoqqpet.ui.data

import kotlin.math.roundToLong

/**
 * 隐藏职业偏科进度参考（纯函数，可单测）。
 *
 * 攻略经验公式（docs/game-economy-model.md §1.1）：
 * `主属性 ≥ (其余两属性之和) × 2.4` 时可稳定上课解锁对应隐藏职业（2.2× 起步可抽）：
 *  - 力量 → 武术家
 *  - 智力 → 造梦师
 *  - 魅力 → 大明星
 */
object HiddenCareerGuide {

    const val DRAW_START_MULT = 2.2
    const val SAFE_UNLOCK_MULT = 2.4

    data class Progress(
        val attrName: String,
        val careerName: String,
        val mainValue: Long,
        val otherSum: Long,
        val drawThreshold: Long,
        val safeThreshold: Long,
        val ratio: Double,
        val gapToSafe: Long,
        val drawReady: Boolean,
        val safeReady: Boolean,
        /** 0..1 进度条比例（相对于 2.4× 稳妥线）。 */
        val fraction: Float,
        val summary: String,
    )

    fun careerOf(attrName: String): String = when (attrName) {
        "力量" -> "武术家"
        "智力" -> "造梦师"
        "魅力" -> "大明星"
        else -> "隐藏职业"
    }

    fun evaluate(strength: Long, intel: Long, charm: Long, targetAttr: String): Progress? {
        val total = strength + intel + charm
        if (total <= 0L) return null
        val chosenAttr = when (targetAttr) {
            "力量", "智力", "魅力" -> targetAttr
            else -> listOf("力量" to strength, "智力" to intel, "魅力" to charm).maxBy { it.second }.first
        }
        val main = when (chosenAttr) {
            "力量" -> strength
            "智力" -> intel
            else -> charm
        }
        val other = (total - main).coerceAtLeast(0L)
        val drawLine = (other * DRAW_START_MULT).roundToLong()
        val safeLine = (other * SAFE_UNLOCK_MULT).roundToLong()
        val ratio = if (other > 0L) main.toDouble() / other.toDouble() else 9.99
        val gap = (safeLine - main).coerceAtLeast(0L)
        val drawReady = other > 0L && main >= drawLine
        val safeReady = other > 0L && main >= safeLine
        val frac = if (safeLine > 0L) (main.toFloat() / safeLine.toFloat()).coerceIn(0f, 1f) else 1f
        val career = careerOf(chosenAttr)
        val ratioStr = "%.2f×".format(ratio)
        val summary = when {
            other <= 0L -> "$career（主$chosenAttr）：暂无对照属性"
            safeReady -> "$career 偏科已达标（$chosenAttr $ratioStr ≥ 2.4×，可刷短课解锁）"
            drawReady -> "$career 可开始短课抽奖（$chosenAttr $ratioStr，距 2.4× 稳线还差 $gap）"
            else -> "$career 解锁参考：$chosenAttr $main / $safeLine（$ratioStr，距 2.4× 差 $gap）"
        }
        return Progress(
            attrName = chosenAttr,
            careerName = career,
            mainValue = main,
            otherSum = other,
            drawThreshold = drawLine,
            safeThreshold = safeLine,
            ratio = ratio,
            gapToSafe = gap,
            drawReady = drawReady,
            safeReady = safeReady,
            fraction = frac,
            summary = summary,
        )
    }
}
