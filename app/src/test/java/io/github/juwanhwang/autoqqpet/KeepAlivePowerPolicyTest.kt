package io.github.juwanhwang.autoqqpet

import io.github.juwanhwang.autoqqpet.keepalive.KeepAlivePowerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证省电保活策略：省电模式绝不常驻持锁，强保活模式仅在开启托管时常驻持锁。 */
class KeepAlivePowerPolicyTest {

    @Test
    fun continuousWakeLockOnlyWhenStrongAndAutoOn() {
        assertFalse(KeepAlivePowerPolicy.shouldHoldContinuousWakeLock(powerSave = true, autoOn = true))
        assertFalse(KeepAlivePowerPolicy.shouldHoldContinuousWakeLock(powerSave = true, autoOn = false))
        assertFalse(KeepAlivePowerPolicy.shouldHoldContinuousWakeLock(powerSave = false, autoOn = false))
        assertTrue(KeepAlivePowerPolicy.shouldHoldContinuousWakeLock(powerSave = false, autoOn = true))
    }

    @Test
    fun tickerDelayAdaptsToPowerSaveAndHealth() {
        assertEquals(15_000L, KeepAlivePowerPolicy.tickerDelayMs(powerSave = false, autoOn = true, healthy = true))
        assertEquals(15_000L, KeepAlivePowerPolicy.tickerDelayMs(powerSave = false, autoOn = false, healthy = false))

        assertEquals(60_000L, KeepAlivePowerPolicy.tickerDelayMs(powerSave = true, autoOn = true, healthy = true))
        assertEquals(30_000L, KeepAlivePowerPolicy.tickerDelayMs(powerSave = true, autoOn = true, healthy = false))
        assertEquals(120_000L, KeepAlivePowerPolicy.tickerDelayMs(powerSave = true, autoOn = false, healthy = true))
    }

    @Test
    fun resolveAutoOnPrefersPrefsOverStaleMemoryState() {
        // 关键回归：用户关闭托管或触发安全熔断把 prefs 写为 false 时，即使内存中 StatusStore.autoOn 仍为 true，也必须返回 false
        assertFalse(KeepAlivePowerPolicy.resolveAutoOn(prefsHasKey = true, prefsValue = false, memoryAutoOn = true))
        assertTrue(KeepAlivePowerPolicy.resolveAutoOn(prefsHasKey = true, prefsValue = true, memoryAutoOn = false))
        // prefs 尚未写入该键时，回退到内存镜像
        assertTrue(KeepAlivePowerPolicy.resolveAutoOn(prefsHasKey = false, prefsValue = false, memoryAutoOn = true))
        assertFalse(KeepAlivePowerPolicy.resolveAutoOn(prefsHasKey = false, prefsValue = false, memoryAutoOn = false))
    }
}
