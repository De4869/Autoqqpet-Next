package io.github.juwanhwang.autoqqpet

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.juwanhwang.autoqqpet.hook.cmd.CoreCommands
import io.github.juwanhwang.autoqqpet.net.ProtoBuf
import io.github.juwanhwang.autoqqpet.net.pb
import io.github.juwanhwang.autoqqpet.optimizer.AutoRunner
import io.github.juwanhwang.autoqqpet.optimizer.DayPlanner
import io.github.juwanhwang.autoqqpet.optimizer.OptimalPlanner
import io.github.juwanhwang.autoqqpet.optimizer.RiskCircuitBreaker
import io.github.juwanhwang.autoqqpet.optimizer.SchedulePlanner
import io.github.juwanhwang.autoqqpet.optimizer.Snapshot
import io.github.juwanhwang.autoqqpet.pet.Attr
import io.github.juwanhwang.autoqqpet.pet.CareBan
import io.github.juwanhwang.autoqqpet.pet.CourseInfo
import io.github.juwanhwang.autoqqpet.pet.DailyStore
import io.github.juwanhwang.autoqqpet.pet.FriendPolicy
import io.github.juwanhwang.autoqqpet.pet.GoalType
import io.github.juwanhwang.autoqqpet.pet.JobInfo
import io.github.juwanhwang.autoqqpet.pet.OidbPacer
import io.github.juwanhwang.autoqqpet.pet.PetResult
import io.github.juwanhwang.autoqqpet.pet.QQPetBridge
import io.github.juwanhwang.autoqqpet.pet.Rule
import io.github.juwanhwang.autoqqpet.pet.RuleThen
import io.github.juwanhwang.autoqqpet.pet.RuleWhen
import io.github.juwanhwang.autoqqpet.pet.Schedule
import io.github.juwanhwang.autoqqpet.pet.Step
import io.github.juwanhwang.autoqqpet.pet.StepKind
import io.github.juwanhwang.autoqqpet.pet.WriteBanState
import io.github.juwanhwang.autoqqpet.pet.service.FriendApi
import io.github.juwanhwang.autoqqpet.store.Store
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v2.4.0 核心回归测试：
 * - 全局写封禁（Ban state forbit write req）捕获、幂等退避与恢复清除；
 * - AppRuntime.isLogin() 掉线判定与重新登录恢复信号；
 * - OidbPacer 节流槽位、FriendApi 重试翻页与大好友名册防短池覆盖；
 * - SchedulePlanner 规则改派 redirected 标记与 GOLD_BELOW 前置守卫；
 * - OptimalPlanner 满档还原与午夜截断、开工前预补给、排班防回弹 ACK。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WriteBanAndRecoveryTest {

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun petResultWriteTriggersGlobalWriteBanOnTransportError() {
        val prev = PetResult.onWriteBan
        var caught = ""
        PetResult.onWriteBan = { caught = it }
        try {
            val r = PetResult.write<String> {
                throw QQPetBridge.NotReady("transport code=-1 Ban state forbit write req")
            }
            assertTrue(r is PetResult.Unverified)
            assertTrue(caught.contains("forbit write"))
        } finally {
            PetResult.onWriteBan = prev
        }
    }

    @Test
    fun writeBanStateIsIdempotentDuringActiveCooldownAndClearsCleanly() {
        val daily = DailyStore(ctx())
        val state = WriteBanState(daily)
        state.clear()
        val t0 = 1_700_000_000_000L

        val (entered1, ms1) = state.noteBan(t0)
        assertTrue(entered1)
        assertEquals(CareBan.BASE_MS, ms1)
        assertEquals(1, state.hits())
        assertTrue(state.cooling(t0 + 1_000L))

        // 冷却期内再次撞到不重复升级命中次数
        val (entered2, ms2) = state.noteBan(t0 + 5_000L)
        assertFalse(entered2)
        assertEquals(1, state.hits())
        assertEquals(CareBan.BASE_MS - 5_000L, ms2)

        // 到期后再撞才翻倍为 30 分钟
        val t1 = t0 + CareBan.BASE_MS
        val (entered3, ms3) = state.noteBan(t1)
        assertTrue(entered3)
        assertEquals(CareBan.BASE_MS * 2, ms3)
        assertEquals(2, state.hits())

        // 用户手动刷新/重开自动后彻底清除
        state.clear()
        assertFalse(state.cooling(t1 + 1_000L))
        assertEquals(0, state.hits())
    }

    @Test
    fun logoutTrackerRespectsIsLoggedInEvenWhenOldUinPersistsAndSignalsRecovery() {
        val tracker = RiskCircuitBreaker.LogoutTracker(confirmTicks = 2, coldBootConfirmTicks = 5)
        // 先观测到已登录
        assertFalse(tracker.observe("10001", loggedIn = true))
        assertFalse(tracker.consumeRecovered())

        // 被踢回登录页：旧 UIN 仍在但 isLogin=false
        assertFalse(tracker.observe("10001", loggedIn = false))
        // 第 1 次未达阈值，随后用户验证重新登录恢复
        assertFalse(tracker.observe("10001", loggedIn = true))
        assertTrue(tracker.consumeRecovered())
        assertFalse(tracker.consumeRecovered())

        // 连续 2 次 isLogin=false 确认掉线
        assertFalse(tracker.observe("10001", loggedIn = false))
        assertTrue(tracker.observe("10001", loggedIn = false))
    }

    @Test
    fun oidbPacerSpacesBackToBackRequests() {
        var now = 1_000L
        val sleeps = ArrayList<Long>()
        val pacer = OidbPacer(
            minGapMs = 200L,
            maxGapMs = 200L,
            clock = { now },
            nextGap = { 200L },
            sleeper = { ms -> sleeps += ms; now += ms },
        )
        assertEquals(0L, pacer.awaitSlot())
        assertEquals(200L, pacer.awaitSlot())
        assertEquals(listOf(200L), sleeps)
    }

    @Test
    fun friendApiReadPoolRetriesFlakyPageAndComparesByteArrayCursorByContent() {
        var page1Attempts = 0
        fun makePage(uins: List<Long>, cursorBytes: ByteArray?, hasMore: Boolean): ByteArray = pb {
            for (u in uins) {
                msg(1) {
                    msg(1) { str(8, "pet_$u") }
                    msg(2) { num(1, u); str(2, "nick_$u") }
                }
            }
            if (cursorBytes != null) bytes(2, cursorBytes)
            num(3, if (hasMore) 1L else 0L)
        }
        val res = FriendApi.readPool(
            readPage = { body ->
                val fields = ProtoBuf.parseMessage(body)
                val cursor = fields[1]?.firstOrNull()?.value as? ByteArray
                if (cursor == null) {
                    page1Attempts++
                    if (page1Attempts == 1) throw RuntimeException("transient timeout")
                    makePage(listOf(1001L, 1002L), byteArrayOf(1, 2), hasMore = true)
                } else {
                    makePage(listOf(1003L, 1004L), byteArrayOf(1, 2), hasMore = false)
                }
            },
            maxPages = 10,
            pageRetries = 2,
            retryDelayMs = 0L,
        )
        assertTrue(res.complete)
        assertEquals(listOf("1001", "1002", "1003", "1004"), res.items.map { it.uin })
        assertTrue(FriendApi.sameWireValue(
            ProtoBuf.WireValue(ProtoBuf.WIRE_LEN, byteArrayOf(9, 8)),
            ProtoBuf.WireValue(ProtoBuf.WIRE_LEN, byteArrayOf(9, 8)),
        ))
    }

    @Test
    fun friendPolicyShortPoolMergePreservesFullRosterAndFullRosterAt() {
        val fp = FriendPolicy(ctx())
        val full = (1..250).map { "${10000 + it}" to "好友$it" }
        fp.rememberRoster(full, full = true)
        val fullAt = fp.fullRosterAt()
        assertTrue(fullAt > 0L)
        assertEquals(250, fp.roster().size)

        // 短池只有前 20 人，不得覆盖掉 250 人全量名册
        val shortPool = (1..20).map { "${10000 + it}" to "新昵称$it" }
        fp.rememberRoster(shortPool, full = false)
        assertEquals(250, fp.roster().size)
        assertEquals(fullAt, fp.fullRosterAt())
        assertEquals("新昵称1", fp.roster().first { it.first == "10001" }.second)
    }

    @Test
    fun schedulePlannerMarksRedirectedAndAppliesGoldBelowPreGuard() {
        val planner = DayPlanner(Attr.STRENGTH, emptyList(), goldReserve = 100, staminaFloor = 30, cleanFloor = 30, pkEnabled = false)
        val sch = Schedule(
            steps = listOf(Step("st1", StepKind.STUDY, attr = "力量", goal = GoalType.COUNT, n = 2)),
            rules = listOf(Rule("r1", RuleWhen.GOLD_BELOW, value = 1000, then = RuleThen.WORK)),
        )
        val snap = Snapshot(
            gold = 500, stamina = 80, clean = 80, fatigueMin = 0, biscuits = 10, soap = 10,
            courses = listOf(CourseInfo("基础课", 1L, Attr.STRENGTH, 10, fee = 100, staminaCost = 10, cleanCost = 5, durationMin = 10, canDo = true)),
            jobs = listOf(JobInfo("搬砖", 1L, 2L, income = 80, incomeKnown = true, points = 10, staminaCost = 10, cleanCost = 5, durationMin = 10, credit = 10, canDo = true)),
            adventures = emptyList(),
        )
        val res = SchedulePlanner(planner).decide(sch, 0, { 0 to 0 }, snap)
        assertTrue(res.redirected)
        assertEquals(io.github.juwanhwang.autoqqpet.optimizer.Kind.WORK, res.decision.kind)
    }

    @Test
    fun optimalPlannerFullTierValueAndMidnightCutoffAndPreTaskTargets() {
        // 疲劳 500m 处于 25% 档，观测值 25 还原满档应为 100
        assertEquals(100.0, OptimalPlanner.fullTierValue(25.0, 500, 10), 1e-6)
        // 午夜前保留 5 分钟缓冲，绝不延后到次日
        assertEquals(1435, OptimalPlanner.effectiveEndMin(1400))
        assertEquals(1440, OptimalPlanner.effectiveEndMin(1437))
        // 预补给封顶 95，饱食满喂为 100
        assertEquals(65 to 45, AutoRunner.preTaskCareTargets(50, 35, feedFullOn = false, estStaminaCost = 15, estCleanCost = 10))
        assertEquals(100 to 95, AutoRunner.preTaskCareTargets(50, 90, feedFullOn = true, estStaminaCost = 15, estCleanCost = 20))
    }

    @Test
    fun coreCommandsValidatesScheduleJsonAndStoreProtectsPendingSchedule() {
        assertNull(CoreCommands.parseValidScheduleJson("{bad json"))
        assertNotNull(CoreCommands.parseValidScheduleJson(Schedule.encode(Schedule.OFF)))

        val c = ctx()
        val edited = Schedule.encode(Schedule(steps = listOf(Step("s1", StepKind.WORK, goal = GoalType.COUNT, n = 3))))
        val oldHost = Schedule.encode(Schedule(steps = listOf(Step("old", StepKind.STUDY, goal = GoalType.COUNT, n = 1))))
        Store.mergeSettingsLocal(c, mapOf(Schedule.PREF_KEY to edited), forceTouch = true)

        // QQ 上交带有更新时间戳但仍为旧排班的快照：pending 保护应阻止 schedule_json 回弹
        val hostJson = JSONObject()
            .put("__at", System.currentTimeMillis() + 5_000L)
            .put(Schedule.PREF_KEY, oldHost)
            .toString()
        Store.receiveHostSettings(c, hostJson)
        assertEquals(edited, Store.settingsJson(c).optString(Schedule.PREF_KEY))
    }
}
