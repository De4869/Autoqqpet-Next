package io.github.juwanhwang.autoqqpet.keepalive

/**
 * 保活服务的省电与唤醒策略（纯函数，可单测）。
 *
 * 背景（Issue #34）：旧版 `KeepAliveService` 无论是否省电或是否开启托管，都持续持有
 * `PARTIAL_WAKE_LOCK`（每 15 秒续期一次），阻止 CPU 深度休眠，导致长挂耗电偏高。
 *
 * 开启「省电保活模式」后：
 *  - 不再常驻持有 WakeLock，仅在系统兜底闹钟（`ACTION_CHECK`）或触发静默恢复 QQ 时短持 15 秒并在结束后立即释放；
 *  - 轮询间隔随运行状态自适应放缓（正常运行时 60s，与 QQ 侧心跳周期对齐；暂停托管 120s；异常恢复期 30s）；
 *  - 正常心跳与设置变更通过 `ACTION_REFRESH` 广播即时刷新，不依赖高频轮询。
 *
 * 关闭「省电保活模式」时：切回传统强保活（开启托管期间常驻 WakeLock + 每 15 秒巡检）。
 */
object KeepAlivePowerPolicy {

    const val STRONG_TICK_MS = 15_000L
    const val POWER_SAVE_HEALTHY_TICK_MS = 60_000L
    const val POWER_SAVE_RECOVERING_TICK_MS = 30_000L
    const val POWER_SAVE_IDLE_TICK_MS = 120_000L
    const val CONTINUOUS_WAKELOCK_MS = 10 * 60 * 1000L
    const val BRIEF_WAKELOCK_MS = 15_000L

    /** 是否应常驻持有 PARTIAL_WAKE_LOCK：仅在关闭省电模式且托管开启时持有。 */
    fun shouldHoldContinuousWakeLock(powerSave: Boolean, autoOn: Boolean): Boolean =
        !powerSave && autoOn

    /** 下一次看门狗/通知刷新延迟（毫秒）。 */
    fun tickerDelayMs(powerSave: Boolean, autoOn: Boolean, healthy: Boolean): Long = when {
        !powerSave -> STRONG_TICK_MS
        !autoOn -> POWER_SAVE_IDLE_TICK_MS
        healthy -> POWER_SAVE_HEALTHY_TICK_MS
        else -> POWER_SAVE_RECOVERING_TICK_MS
    }
}
