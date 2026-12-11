package io.github.juwanhwang.autoqqpet

import android.app.Activity
import io.github.juwanhwang.autoqqpet.pet.service.RewardAdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 验证激励视频组件的跨版本动态发现（不依赖写死混淆名）。 */
class RewardAdDiscoveryTest {

    // 模拟 QQ 宿主的非混淆 PB 类型
    class FakeVacAdvRsp
    class FakeRewardReportInfo
    class FakeAdInfo

    // 模拟 QQ 宿主中经过混淆（每次版本升级都会改名）的接口、参数与单例 helper
    interface FakeShowCb {
        fun onDone(isEnd: Boolean, elapsed: Int, total: Int)
    }

    interface FakeServiceCb {
        fun onOk(rsp: Any)
        fun onErr(code: Any, msg: String, cause: Throwable?)
    }

    class FakeLoadParams(val type: Int, val item: String, val a: Int, val b: String)

    class FakeReportParams(
        val seq: Long,
        val finished: Boolean,
        val type: Int,
        val item: String,
        val extra: Int,
        val rsp: FakeVacAdvRsp,
        val info: FakeRewardReportInfo?,
    )

    class FakeHelper private constructor() {
        companion object {
            @JvmField
            val singleton = FakeHelper()
        }

        private var seq = 100L
        fun genSeq(): Long = ++seq
        fun fetchRsp(id: Long): FakeVacAdvRsp = FakeVacAdvRsp()
        fun cacheRsp(id: Long, rsp: FakeVacAdvRsp) {}
        fun doLoad(p: FakeLoadParams, cb: FakeServiceCb) {}
        fun doReport(p: FakeReportParams, cb: FakeServiceCb) {}
        fun doShow(act: Activity, ad: FakeAdInfo, cb: WeakReference<Any>, src: String, text: String) {}
    }

    class FakeApiImpl {
        @Suppress("unused")
        private var mVasProfitableTimeCallback: FakeShowCb? = null
        fun requestAd(p: FakeLoadParams, cb: Any) {}
        fun reportRewardAd(p: FakeReportParams, cb: Any) {}
    }

    @Test
    fun neighborPackagesCoverKnownShifts() {
        val from9390 = RewardAdApi.neighborPackages("sx2")
        assertTrue("9.3.90 sx2 应包含 rx2", "rx2" in from9390)
        assertEquals("rx2 应排在第一位以便最快命中", "rx2", from9390.first())

        val from9380 = RewardAdApi.neighborPackages("bu2")
        assertTrue("9.3.80 bu2 应包含 au2", "au2" in from9380)
        assertEquals("au2 应排在第一位", "au2", from9380.first())

        val wrap = RewardAdApi.neighborPackages("ab2")
        assertTrue("首字母 a 应处理绕回", "za2" in wrap)
    }

    @Test
    fun discoversObfuscatedHelperAndMethodNamesDynamically() {
        val meta = RewardAdApi.findMeta(
            loader = javaClass.classLoader!!,
            anchorApiImpl = FakeApiImpl::class.java.name,
            anchorKuiklyModule = "non.existent.Module",
            anchorKuiklyPkg = "non.existent.",
            rspClassName = FakeVacAdvRsp::class.java.name,
            reportInfoClassName = FakeRewardReportInfo::class.java.name,
            adInfoClassName = FakeAdInfo::class.java.name,
            extraHelperCandidates = listOf(FakeHelper::class.java.name),
        )
        assertEquals(FakeHelper::class.java, meta.helperClass)
        assertEquals(FakeHelper.singleton, meta.helper)
        assertEquals(FakeLoadParams::class.java, meta.loadParams)
        assertEquals(FakeReportParams::class.java, meta.reportParams)
        assertEquals(FakeServiceCb::class.java, meta.callbackClass)
        assertEquals(FakeShowCb::class.java, meta.showCallbackClass)
        assertEquals("genSeq", meta.nextSeq.name)
        assertEquals("fetchRsp", meta.getRsp.name)
        assertEquals("cacheRsp", meta.store.name)
        assertEquals("doLoad", meta.load.name)
        assertEquals("doReport", meta.report.name)
        assertEquals("doShow", meta.show.name)
        assertEquals("onOk", meta.cbSuccessName)
        assertEquals("onErr", meta.cbErrorName)
        assertEquals("onDone", meta.showCbMethodName)
    }

    @Test
    fun parsesMinimalDexClassDescriptors() {
        // 构造一个极简标准 DEX 头 + 2 条 string/type/class_def，验证兜底解析器
        val str1 = "Lrx2/i;"
        val str2 = "Lcom/tencent/Foo;"
        val dex = ByteArray(256)
        val bb = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray(Charsets.US_ASCII).copyInto(dex, 0)
        // string_ids @ 112 (2 * 4 = 8 bytes)
        bb.putInt(56, 2); bb.putInt(60, 112)
        // type_ids @ 120 (2 * 4 = 8 bytes)
        bb.putInt(64, 2); bb.putInt(68, 120)
        // class_defs @ 128 (2 * 32 = 64 bytes -> 128..192)
        bb.putInt(96, 2); bb.putInt(100, 128)

        // string data @ 192 & 210
        bb.putInt(112, 192); bb.putInt(116, 210)
        dex[192] = str1.length.toByte()
        str1.toByteArray(Charsets.UTF_8).copyInto(dex, 193)
        dex[210] = str2.length.toByte()
        str2.toByteArray(Charsets.UTF_8).copyInto(dex, 211)

        // type_ids -> string indices 0, 1
        bb.putInt(120, 0); bb.putInt(124, 1)
        // class_defs -> type indices 0, 1
        bb.putInt(128, 0); bb.putInt(160, 1)

        val names = RewardAdApi.extractDexClassNames(dex)
        assertEquals(listOf("rx2.i", "com.tencent.Foo"), names)
    }

    @Test
    fun dexFallbackFilterAndStreamMarkerAvoidsUnrelatedClasses() {
        val filtered = RewardAdApi.filterDexCandidates(
            listOf(
                "com.tencent.mobileqq.unrelated.HeavyInit",
                "rx2.i",
                "rx2.i\$Inner",
                "au2.i",
                "com.tencent.mobileqq.vas.adv.VasRewardAdHelper",
                "androidx.core.app.ActivityCompat",
            ),
        )
        assertTrue("rx2.i" in filtered)
        assertTrue("au2.i" in filtered)
        assertTrue("com.tencent.mobileqq.vas.adv.VasRewardAdHelper" in filtered)
        assertTrue("rx2.i\$Inner" !in filtered)
        assertTrue("com.tencent.mobileqq.unrelated.HeavyInit" !in filtered)
        assertTrue("androidx.core.app.ActivityCompat" !in filtered)

        val needle = "VasRewardAdHelper".toByteArray(Charsets.UTF_8)
        // 跨越 64KB 分块边界时也必须能准确匹配
        val prefix = ByteArray(64 * 1024 - 5) { 'x'.code.toByte() }
        val payload = prefix + needle + "tail".toByteArray(Charsets.UTF_8)
        assertTrue(RewardAdApi.streamContainsBytes(payload.inputStream(), needle))
        assertTrue(!RewardAdApi.streamContainsBytes("no marker here".toByteArray().inputStream(), needle))
    }
}
