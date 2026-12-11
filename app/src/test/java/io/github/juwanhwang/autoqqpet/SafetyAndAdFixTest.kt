package io.github.juwanhwang.autoqqpet

import io.github.juwanhwang.autoqqpet.net.Proto
import io.github.juwanhwang.autoqqpet.optimizer.RiskCircuitBreaker
import io.github.juwanhwang.autoqqpet.pet.service.RewardAdApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.3.1 零方法 Hook、风控/掉线自动熔断与广告不误弹窗回归测试。 */
class SafetyAndAdFixTest {

    @Test
    fun `background ad claim never falls back to foreground popup on business rejection`() {
        assertFalse(RewardAdApi.shouldFallbackToForeground(true, RewardAdApi.REMOTE_ALREADY_CLAIMED))
        assertFalse(RewardAdApi.shouldFallbackToForeground(true, 1000999))
        assertFalse(RewardAdApi.shouldFallbackToForeground(true, -1))
        assertFalse(RewardAdApi.shouldFallbackToForeground(true, 0))
        assertFalse(RewardAdApi.shouldFallbackToForeground(false, RewardAdApi.REMOTE_ALREADY_CLAIMED))
    }

    @Test
    fun `risk circuit breaker catches 135080 and anti-cheat keywords without false positives`() {
        assertTrue(RiskCircuitBreaker.isRiskRejection(Proto.CODE_RISK_RESTRICTED, ""))
        assertTrue(RiskCircuitBreaker.isRiskRejection(999999, "检测到你的账号疑似存在外挂行为，暂时无法使用宠物"))
        assertTrue(RiskCircuitBreaker.isRiskRejection(123, "暂时无法使用宠物"))
        assertTrue(RiskCircuitBreaker.isRiskRejection(123, "账号异常，请稍后再试"))

        // 普通业务拒领码绝不误触发风控停机
        assertFalse(RiskCircuitBreaker.isRiskRejection(135052, "宠物正在忙"))
        assertFalse(RiskCircuitBreaker.isRiskRejection(135108, "道具不可用"))
        assertFalse(RiskCircuitBreaker.isRiskRejection(135004, "结算条件不满足"))
        assertFalse(RiskCircuitBreaker.isRiskRejection(0, ""))
    }

    @Test
    fun `logout tracker ignores cold boot empty uin and triggers after consecutive drops`() {
        val tracker = RiskCircuitBreaker.LogoutTracker(confirmTicks = 2)

        // 冷启动阶段从未读到过有效 UIN：不误杀托管
        assertFalse(tracker.observe(""))
        assertFalse(tracker.observe(null))
        assertFalse(tracker.observe("0"))

        // 正常登录后：
        assertFalse(tracker.observe("12345678"))
        // 第 1 次读到空（可能是瞬时波动）：先确认一次，不立即误停
        assertFalse(tracker.observe(""))
        // 若下一轮恢复有效 UIN：计数清零
        assertFalse(tracker.observe("12345678"))

        // 真正退出登录：连续 2 轮读不到有效 UIN → 触发熔断
        assertFalse(tracker.observe(""))
        assertTrue(tracker.observe(null))
    }

    @Test
    fun `logout tracker eventually trips if QQ stays logged out from cold boot`() {
        val tracker = RiskCircuitBreaker.LogoutTracker(confirmTicks = 2, coldBootConfirmTicks = 5)
        repeat(4) { assertFalse(tracker.observe("")) }
        assertTrue(tracker.observe(""))
        tracker.reset()
        assertFalse(tracker.observe(""))
    }

    @Test
    fun `pet result global rejection hook captures full-chain risk codes`() {
        val seen = ArrayList<Pair<Int, String>>()
        val prev = io.github.juwanhwang.autoqqpet.pet.PetResult.onServerRejected
        io.github.juwanhwang.autoqqpet.pet.PetResult.onServerRejected = { c, m -> seen += c to m }
        try {
            val r1 = io.github.juwanhwang.autoqqpet.pet.PetResult.read<Unit> {
                throw io.github.juwanhwang.autoqqpet.pet.QQPetBridge.ServerError(Proto.CODE_RISK_RESTRICTED, "外挂限制")
            }
            val r2 = io.github.juwanhwang.autoqqpet.pet.PetResult.write<Unit> {
                throw io.github.juwanhwang.autoqqpet.pet.QQPetBridge.ServerError(135052, "宠物忙")
            }
            assertTrue(r1 is io.github.juwanhwang.autoqqpet.pet.PetResult.Rejected)
            assertTrue(r2 is io.github.juwanhwang.autoqqpet.pet.PetResult.Rejected)
            assertTrue(seen.any { (c, m) -> RiskCircuitBreaker.isRiskRejection(c, m) })
            assertTrue(seen.size == 2)
        } finally {
            io.github.juwanhwang.autoqqpet.pet.PetResult.onServerRejected = prev
        }
    }
}
