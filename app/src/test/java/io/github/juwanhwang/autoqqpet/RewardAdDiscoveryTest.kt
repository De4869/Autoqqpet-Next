package io.github.juwanhwang.autoqqpet

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import io.github.juwanhwang.autoqqpet.pet.service.RewardAdApi
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 激励视频原生 Kuikly 模块适配单测：覆盖加载/播放/上报契约、冷启动 code=13 重试、
 * 后台直领严禁拉起前台、宿主机业务码还原、立即取消与元数据失败可重试缓存。
 */
class RewardAdDiscoveryTest {

    interface FakeRenderContext {
        fun getContext(): Context?
    }

    interface FakeCallback {
        fun invoke(arg: Any?): Any?
    }

    class FakeKuiklyRewardModule {
        private var renderCtx: FakeRenderContext? = null
        val calls = ArrayList<Pair<String, JSONObject>>()

        companion object {
            @Volatile var handler: ((FakeKuiklyRewardModule, String, JSONObject, FakeCallback) -> Unit)? = null
            @Volatile var failInitCount = AtomicInteger(0)
        }

        init {
            if (failInitCount.getAndDecrement() > 0) {
                throw IllegalStateException("cold init not ready")
            }
        }

        fun setKuiklyRenderContext(ctx: FakeRenderContext) {
            renderCtx = ctx
        }

        fun getActivity(): Activity? {
            var c: Context? = renderCtx?.getContext()
            while (c is ContextWrapper) {
                if (c is Activity) return c
                c = c.baseContext
            }
            return c as? Activity
        }

        fun call(method: String, params: String, callback: FakeCallback) {
            val json = JSONObject(params)
            calls += method to json
            handler?.invoke(this, method, json, callback)
        }
    }

    private fun newApi(
        activity: Activity? = null,
        metaRetryCooldownMs: Long = 0L,
    ): RewardAdApi = RewardAdApi(
        loader = FakeKuiklyRewardModule::class.java.classLoader!!,
        moduleClassName = FakeKuiklyRewardModule::class.java.name,
        activityProvider = { activity },
        mainThreadRunner = { it() },
        backgroundDelayMs = { 0L },
        backgroundActionValue = { 20 },
        retryDelayMs = 0L,
        coldStartWaitMs = 0L,
        metaRetryCooldownMs = metaRetryCooldownMs,
    )

    @Test
    fun parseHostRetCodeExtractsServerErrorCode() {
        assertEquals(1000360, RewardAdApi.parseHostRetCode("report rsp ret code: 1000360"))
        assertEquals(-99, RewardAdApi.parseHostRetCode("prefix report rsp ret code:-99 tail"))
        assertNull(RewardAdApi.parseHostRetCode("network timeout"))
    }

    @Test
    fun backgroundClaimSucceedsWithoutCallingShowOrActivity() {
        FakeKuiklyRewardModule.failInitCount.set(0)
        val methods = ArrayList<String>()
        FakeKuiklyRewardModule.handler = { _, method, _, cb ->
            methods += method
            when (method) {
                "loadRewardVideoAd" -> cb.invoke(JSONObject().put("code", 0).put("adSequence", 42L))
                "reportRewardVideoAd" -> cb.invoke(JSONObject().put("code", 0).put("remoteCode", 0))
                else -> error("unexpected method: $method")
            }
        }
        val res = newApi(activity = null).watchStoryCoin("pet1", "6400_abc", background = true)
        assertTrue(res.ok)
        assertEquals(0, res.code)
        assertEquals(listOf("loadRewardVideoAd", "reportRewardVideoAd"), methods)
    }

    @Test
    fun backgroundAlreadyClaimedMapsHostRetCodeAndNeverFallsBackToShow() {
        FakeKuiklyRewardModule.failInitCount.set(0)
        val methods = ArrayList<String>()
        FakeKuiklyRewardModule.handler = { _, method, _, cb ->
            methods += method
            when (method) {
                "loadRewardVideoAd" -> cb.invoke(JSONObject().put("code", 0).put("adSequence", 7L))
                "reportRewardVideoAd" -> cb.invoke(
                    JSONObject().put("code", 13).put("remoteErrMsg", "report rsp ret code: 1000360"),
                )
                else -> error("unexpected method: $method")
            }
        }
        val res = newApi(activity = null).watchStoryCoin("pet1", "6400_done", background = true)
        assertFalse(res.ok)
        assertEquals(-2, res.code)
        assertTrue(res.remote.contains("1000360"))
        assertEquals(listOf("loadRewardVideoAd", "reportRewardVideoAd"), methods)
    }

    @Test
    fun coldStartCode13RetriesLoadOnce() {
        FakeKuiklyRewardModule.failInitCount.set(0)
        var loadCalls = 0
        FakeKuiklyRewardModule.handler = { _, method, _, cb ->
            when (method) {
                "loadRewardVideoAd" -> {
                    loadCalls++
                    if (loadCalls == 1) cb.invoke(JSONObject().put("code", 13))
                    else cb.invoke(JSONObject().put("code", 0).put("adSequence", 99L))
                }
                "reportRewardVideoAd" -> cb.invoke(JSONObject().put("code", 0).put("remoteCode", 0))
            }
        }
        val res = newApi().watchDailyGift("pet1", background = true)
        assertTrue(res.ok)
        assertEquals(2, loadCalls)
    }

    @Test
    fun cancelledStopsImmediately() {
        FakeKuiklyRewardModule.failInitCount.set(0)
        val cancelled = AtomicBoolean(true)
        val res = newApi().watchDailyGift("pet1", background = true, cancelled = { cancelled.get() })
        assertFalse(res.ok)
        assertEquals(RewardAdApi.CODE_CANCELLED, res.code)
    }

    @Test
    fun metaInitFailureIsRetryableAfterCooldown() {
        FakeKuiklyRewardModule.failInitCount.set(1)
        FakeKuiklyRewardModule.handler = { _, method, _, cb ->
            when (method) {
                "loadRewardVideoAd" -> cb.invoke(JSONObject().put("code", 0).put("adSequence", 12L))
                "reportRewardVideoAd" -> cb.invoke(JSONObject().put("code", 0).put("remoteCode", 0))
            }
        }
        val api = newApi(metaRetryCooldownMs = 0L)
        val first = api.watchDailyGift("pet1", background = true)
        assertFalse(first.ok)
        assertTrue(first.message.contains("广告组件不可用"))

        val second = api.watchDailyGift("pet1", background = true)
        assertTrue(second.ok)
        assertNotNull(second.remote)
    }
}
