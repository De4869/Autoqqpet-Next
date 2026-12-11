package io.github.juwanhwang.autoqqpet.pet.service

import android.app.Activity
import android.content.Intent
import io.github.juwanhwang.autoqqpet.hook.ActivityTracker
import io.github.juwanhwang.autoqqpet.hook.HostRuntime
import io.github.juwanhwang.autoqqpet.log.PLog
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import kotlin.random.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 激励视频奖励（QQ 宠物的「看视频」奖励）。
 *
 * 页面侧走 `QQKuiklyRewardVideoModule.call(load/show/report)`，宿主实现最终落在
 * `VasRewardAdHelper` 单例（QQ 9.3.80 为 `au2.i`，QQ 9.3.90 为 `rx2.i`）上。
 * 这里通过非混淆锚点类（`VasRewardAdApiImpl` / `QQKuiklyRewardVideoModule` / PB 类）
 * 按方法与字段签名**动态发现** helper、参数类与回调接口，不写死混淆名，跨 QQ 版本自动适配。
 *
 * 抓包依据（2026-11-11，QQ 9.3.80；2026-12-10，QQ 9.3.90 反编译复核）：
 *  - rewardType=60：结算页「看视频 +金币」，rewardItem={petId, storyId}
 *  - rewardType=61：每日广告免费福利，rewardItem={scene:"gift_bundle", gift_bundle:{gift_id:"10002", pet_id}}
 *  - load 回 adSequence；show 要 adSequence；report 要 adSequence + isFinished + rewardType + rewardItem
 */
class RewardAdApi(private val loader: ClassLoader) {

    companion object {
        const val TYPE_STORY_COIN = 60
        const val TYPE_GIFT_BUNDLE = 61
        const val DAILY_GIFT_ID = "10002"
        /** 同一条 story 的结算广告已领过（服务端明确业务拒领）。 */
        const val REMOTE_ALREADY_CLAIMED = 1000360

        /**
         * 后台模式收到服务端非 0 remoteCode 时，是否应该回退到前台弹窗播放。
         * v2.3.1 修复：用户已明确选择后台模式时，服务端返回业务拒领码（如 1000360=已领过）
         * 绝不应再回退弹出全屏广告（播完依旧被拒、白白抢占屏幕）。纯函数，可单测。
         */
        internal fun shouldFallbackToForeground(backgroundMode: Boolean, remoteCode: Int): Boolean {
            if (!backgroundMode) return false
            if (remoteCode == 0 || remoteCode == REMOTE_ALREADY_CLAIMED) return false
            return false
        }

        private const val TAG = "RewardAd"
        private const val BIZ_SRC = "biz_src_kuiklyRewardVideo"
        private const val CUSTOM_REWARD_TEXT = "已获得奖励"
        /** 动态发现失败后的重试冷却，避免冷启动时某组件未就绪导致整个进程生命周期永久不可用。 */
        private const val META_RETRY_COOLDOWN_MS = 60_000L
        /** 单 DEX 兜底扫描大小上限（32MB），防止异常文件撑爆宿主堆内存。 */
        private const val MAX_FALLBACK_DEX_BYTES = 32L * 1024L * 1024L

        private const val ANCHOR_API_IMPL = "com.tencent.mobileqq.vas.adv.reward.api.impl.VasRewardAdApiImpl"
        private const val ANCHOR_KUIKLY_MODULE = "com.tencent.mobileqq.vas.adv.kuikly.reward.QQKuiklyRewardVideoModule"
        private const val ANCHOR_KUIKLY_PKG = "com.tencent.mobileqq.vas.adv.kuikly.reward."
        private const val PB_VAC_ADV_RSP = "com.tencent.mobileqq.vas.adv.common.pb.vac_adv_get\$VacAdvRsp"
        private const val PB_REWARD_REPORT_INFO = "com.tencent.mobileqq.vas.adv.common.pb.adv_report\$RewardReportInfo"
        private const val PB_AD_INFO = "tencent.gdt.qq_ad_get\$QQAdGetRsp\$AdInfo"
        private const val HELPER_MARKER = "VasRewardAdHelper"

        /** 每日广告免费福利的 rewardItem（gift_bundle + 固定礼包 10002）。纯函数，可单测。 */
        fun dailyGiftItem(petId: String): String =
            JSONObject()
                .put("scene", "gift_bundle")
                .put("gift_bundle", JSONObject().put("gift_id", DAILY_GIFT_ID).put("pet_id", petId))
                .toString()

        /** 结算页看视频加金币的 rewardItem。纯函数，可单测。 */
        fun storyCoinItem(petId: String, storyId: String): String =
            JSONObject().put("petId", petId).put("storyId", storyId).toString()

        /**
         * 生成混淆包名的邻近候选包：R8/ProGuard 按字典序给同族子包分配相邻短包名
         * （如 9.3.80: au2/bu2/cu2；9.3.90: rx2/sx2/tx2）。纯函数，可单测。
         */
        internal fun neighborPackages(pkg: String?): List<String> {
            if (pkg.isNullOrBlank()) return emptyList()
            val out = LinkedHashSet<String>()
            val first = pkg[0]
            val rest = pkg.substring(1)
            // 优先首字母 -1 / -2 / 原包 / +1 / +2（helper 包在已知版本里总比 showCallback 包首字母小 1）
            for (delta in intArrayOf(-1, -2, 0, 1, 2)) {
                val c = first + delta
                if (c in 'a'..'z') out += "$c$rest"
            }
            // 处理首字母绕回（如 ab2 -> za2 / z2 / a1）
            if (first == 'a' && rest.isNotEmpty() && rest[0] in 'b'..'z') {
                out += "z${(rest[0] - 1)}${rest.substring(1)}"
            }
            if (first == 'z' && rest.isNotEmpty() && rest[0] in 'a'..'y') {
                out += "a${(rest[0] + 1)}${rest.substring(1)}"
            }
            // 若尾字母偏移（例如 sx2 -> sw2 / sy2）也顺带覆盖
            val letterEnd = pkg.indexOfFirst { !it.isLetter() }.let { if (it < 0) pkg.length else it }
            if (letterEnd >= 2) {
                val idx = letterEnd - 1
                val ch = pkg[idx]
                for (delta in intArrayOf(-1, 1)) {
                    val c = ch + delta
                    if (c in 'a'..'z') out += pkg.substring(0, idx) + c + pkg.substring(idx + 1)
                }
            }
            return out.toList()
        }

        /**
         * 纯 Kotlin DEX 类表读取器（标准公开格式，不碰任何隐藏 API）：
         * 仅在邻近包探测落空时兜底使用，从含 `"VasRewardAdHelper"` 的单个 DEX 中列出候选短类名。
         */
        internal fun extractDexClassNames(dex: ByteArray): List<String> {
            if (dex.size < 112) return emptyList()
            if (dex[0] != 'd'.code.toByte() || dex[1] != 'e'.code.toByte() || dex[2] != 'x'.code.toByte() || dex[3] != '\n'.code.toByte()) {
                return emptyList()
            }
            val bb = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
            val strSize = bb.getInt(56)
            val strOff = bb.getInt(60)
            val typeSize = bb.getInt(64)
            val typeOff = bb.getInt(68)
            val classSize = bb.getInt(96)
            val classOff = bb.getInt(100)
            if (strSize <= 0 || typeSize <= 0 || classSize <= 0) return emptyList()
            if (classOff + classSize * 32 > dex.size) return emptyList()

            fun readString(idx: Int): String? {
                if (idx < 0 || idx >= strSize) return null
                val dataOff = bb.getInt(strOff + idx * 4)
                if (dataOff < 0 || dataOff >= dex.size) return null
                var p = dataOff
                // 跳过 ULEB128 utf16_size
                while (p < dex.size && (dex[p].toInt() and 0x80) != 0) p++
                p++
                val start = p
                while (p < dex.size && dex[p] != 0.toByte()) p++
                if (start >= p || p > dex.size) return null
                return String(dex, start, p - start, Charsets.UTF_8)
            }

            val result = ArrayList<String>(classSize)
            for (i in 0 until classSize) {
                val typeIdx = bb.getInt(classOff + i * 32)
                if (typeIdx < 0 || typeIdx >= typeSize) continue
                val descIdx = bb.getInt(typeOff + typeIdx * 4)
                val desc = readString(descIdx) ?: continue
                if (desc.startsWith("L") && desc.endsWith(";")) {
                    result += desc.substring(1, desc.length - 1).replace('/', '.')
                }
            }
            return result
        }

        internal fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
            if (needle.isEmpty() || haystack.size < needle.size) return -1
            val first = needle[0]
            val max = haystack.size - needle.size
            var i = 0
            while (i <= max) {
                if (haystack[i] != first) {
                    while (++i <= max && haystack[i] != first) {}
                }
                if (i <= max) {
                    var j = i + 1
                    val end = j + needle.size - 1
                    var k = 1
                    while (j < end && haystack[j] == needle[k]) {
                        j++; k++
                    }
                    if (j == end) return i
                }
                i++
            }
            return -1
        }

        internal fun findMeta(
            loader: ClassLoader,
            apkPath: String? = null,
            anchorApiImpl: String = ANCHOR_API_IMPL,
            anchorKuiklyModule: String = ANCHOR_KUIKLY_MODULE,
            anchorKuiklyPkg: String = ANCHOR_KUIKLY_PKG,
            rspClassName: String = PB_VAC_ADV_RSP,
            reportInfoClassName: String = PB_REWARD_REPORT_INFO,
            adInfoClassName: String = PB_AD_INFO,
            extraHelperCandidates: List<String> = emptyList(),
        ): Meta {
            val rspClass = loader.loadClass(rspClassName)
            val reportInfoClass = loader.loadClass(reportInfoClassName)
            val adInfoClass = loader.loadClass(adInfoClassName)

            val apiImpl = runCatching { loader.loadClass(anchorApiImpl) }.getOrNull()
            val kuiklyMod = runCatching { loader.loadClass(anchorKuiklyModule) }.getOrNull()

            val showCbCls = findShowCallbackClass(apiImpl, kuiklyMod)
                ?: throw IllegalStateException("找不到激励视频播放回调接口（mVasProfitableTimeCallback / mShowRewardVideoCallback）")
            val showCbMethod = showCbCls.methods.firstOrNull {
                it.parameterTypes.contentEquals(
                    arrayOf(Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
                )
            }?.name ?: "a"

            val hintCallbackCls = findCallbackInterface(loader, anchorKuiklyPkg)
            val hintLoadParams = findLoadParamsHint(apiImpl)
            val hintReportParams = findReportParamsHint(apiImpl, rspClass, reportInfoClass)

            fun tryBind(cls: Class<*>): Meta? =
                bindHelperClass(
                    helperClass = cls,
                    rspClass = rspClass,
                    reportInfoClass = reportInfoClass,
                    adInfoClass = adInfoClass,
                    showCallbackClass = showCbCls,
                    showCbMethodName = showCbMethod,
                    hintCallbackClass = hintCallbackCls,
                    hintLoadParams = hintLoadParams,
                    hintReportParams = hintReportParams,
                )

            // 1. 显式候选（主要给单元测试注入）
            for (name in extraHelperCandidates) {
                val cls = runCatching { loader.loadClass(name) }.getOrNull() ?: continue
                tryBind(cls)?.let { return it }
            }

            // 2. 第一层（<1ms）：从非混淆锚点推出的混淆邻近包扫描（9.3.90: sx2→rx2.i；9.3.80: bu2→au2.i）
            val pkgs = LinkedHashSet<String>()
            pkgs += neighborPackages(pkgOf(showCbCls))
            pkgs += neighborPackages(pkgOf(hintLoadParams))
            pkgs += neighborPackages(pkgOf(hintReportParams))
            pkgs += listOf("rx2", "au2")
            val classOrder = listOf("i") + ('a'..'z').map { it.toString() }.filter { it != "i" }
            for (pkg in pkgs) {
                for (shortName in classOrder) {
                    val cls = runCatching { loader.loadClass("$pkg.$shortName") }.getOrNull() ?: continue
                    tryBind(cls)?.let { return it }
                }
            }

            // 3. 第二层兜底：扫描宿主 APK 中含 "VasRewardAdHelper" 的单个 DEX 类表，无视包名重排
            if (!apkPath.isNullOrBlank() && File(apkPath).isFile) {
                scanApkForHelper(loader, apkPath, ::tryBind)?.let { return it }
            }

            throw IllegalStateException(
                "未发现 VasRewardAdHelper（showCb=${showCbCls.name} loadHint=${hintLoadParams?.name} " +
                    "reportHint=${hintReportParams?.name} cbHint=${hintCallbackCls?.name}）",
            )
        }

        private fun pkgOf(cls: Class<*>?): String? {
            val n = cls?.name ?: return null
            val dot = n.lastIndexOf('.')
            return if (dot > 0) n.substring(0, dot) else null
        }

        private fun isShowCallbackInterface(cls: Class<*>): Boolean =
            cls.isInterface && cls.methods.any {
                it.parameterTypes.contentEquals(
                    arrayOf(Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
                )
            }

        private fun findShowCallbackClass(vararg anchors: Class<*>?): Class<*>? {
            val preferredNames = setOf("mVasProfitableTimeCallback", "mShowRewardVideoCallback")
            for (cls in anchors) {
                if (cls == null) continue
                val fields = runCatching { cls.declaredFields }.getOrNull() ?: continue
                fields.firstOrNull { it.name in preferredNames && it.type.isInterface }?.let { return it.type }
                fields.firstOrNull { isShowCallbackInterface(it.type) }?.let { return it.type }
            }
            return null
        }

        private fun isServiceCallbackInterface(cls: Class<*>): Boolean {
            if (!cls.isInterface) return false
            val ms = cls.methods.filter { !Modifier.isStatic(it.modifiers) && it.declaringClass != Any::class.java }
            val hasSuccess = ms.any { it.parameterTypes.size == 1 }
            val hasError = ms.any {
                it.parameterTypes.size == 3 &&
                    it.parameterTypes[1] == String::class.java &&
                    Throwable::class.java.isAssignableFrom(it.parameterTypes[2])
            }
            return hasSuccess && hasError
        }

        private fun findCallbackInterface(loader: ClassLoader, kuiklyPkg: String): Class<*>? {
            for (c in 'a'..'f') {
                val impl = runCatching { loader.loadClass("$kuiklyPkg$c") }.getOrNull() ?: continue
                impl.interfaces.firstOrNull { isServiceCallbackInterface(it) }?.let { return it }
            }
            return null
        }

        private fun loadParamsCtor(cls: Class<*>): Constructor<*>? =
            runCatching {
                cls.getConstructor(
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    String::class.java,
                )
            }.getOrNull()

        private fun reportParamsCtor(
            cls: Class<*>,
            rspClass: Class<*>,
            reportInfoClass: Class<*>,
        ): Constructor<*>? =
            runCatching {
                cls.getConstructor(
                    Long::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    rspClass,
                    reportInfoClass,
                )
            }.getOrNull()

        private fun findLoadParamsHint(apiImpl: Class<*>?): Class<*>? {
            val ms = runCatching { apiImpl?.methods }.getOrNull() ?: return null
            return ms.firstOrNull {
                it.parameterTypes.size == 2 && loadParamsCtor(it.parameterTypes[0]) != null
            }?.parameterTypes?.get(0)
        }

        private fun findReportParamsHint(
            apiImpl: Class<*>?,
            rspClass: Class<*>,
            reportInfoClass: Class<*>,
        ): Class<*>? {
            val ms = runCatching { apiImpl?.methods }.getOrNull() ?: return null
            return ms.firstOrNull {
                it.parameterTypes.size == 2 && reportParamsCtor(it.parameterTypes[0], rspClass, reportInfoClass) != null
            }?.parameterTypes?.get(0)
        }

        private fun bindHelperClass(
            helperClass: Class<*>,
            rspClass: Class<*>,
            reportInfoClass: Class<*>,
            adInfoClass: Class<*>,
            showCallbackClass: Class<*>,
            showCbMethodName: String,
            hintCallbackClass: Class<*>?,
            hintLoadParams: Class<*>?,
            hintReportParams: Class<*>?,
        ): Meta? {
            val fields = runCatching { helperClass.declaredFields }.getOrNull() ?: return null
            val singletonField = fields.firstOrNull {
                Modifier.isStatic(it.modifiers) && it.type == helperClass
            } ?: return null
            val methods = runCatching { helperClass.methods }.getOrNull() ?: return null

            val show = methods.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 5 &&
                    p[0] == Activity::class.java &&
                    p[1] == adInfoClass &&
                    p[2] == WeakReference::class.java &&
                    p[3] == String::class.java &&
                    p[4] == String::class.java
            } ?: return null

            val getRsp = methods.firstOrNull { m ->
                m.parameterTypes.size == 1 &&
                    m.parameterTypes[0] == Long::class.javaPrimitiveType &&
                    m.returnType == rspClass
            } ?: return null

            val store = methods.firstOrNull { m ->
                m.parameterTypes.size == 2 &&
                    m.parameterTypes[0] == Long::class.javaPrimitiveType &&
                    m.parameterTypes[1] == rspClass
            } ?: return null

            val nextSeq = methods.firstOrNull { m ->
                m.declaringClass == helperClass &&
                    !Modifier.isStatic(m.modifiers) &&
                    m.parameterTypes.isEmpty() &&
                    m.returnType == Long::class.javaPrimitiveType
            } ?: return null

            val load = methods.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 2 &&
                    (hintLoadParams == null || p[0] == hintLoadParams) &&
                    loadParamsCtor(p[0]) != null &&
                    (hintCallbackClass == null || p[1] == hintCallbackClass) &&
                    isServiceCallbackInterface(p[1])
            } ?: methods.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 2 && loadParamsCtor(p[0]) != null && isServiceCallbackInterface(p[1])
            } ?: return null

            val callbackClass = load.parameterTypes[1]
            val loadParams = load.parameterTypes[0]
            val loadCtor = loadParamsCtor(loadParams) ?: return null

            val report = methods.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 2 &&
                    (hintReportParams == null || p[0] == hintReportParams) &&
                    reportParamsCtor(p[0], rspClass, reportInfoClass) != null &&
                    p[1] == callbackClass
            } ?: methods.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 2 && reportParamsCtor(p[0], rspClass, reportInfoClass) != null && p[1] == callbackClass
            } ?: return null

            val reportParams = report.parameterTypes[0]
            val reportCtor = reportParamsCtor(reportParams, rspClass, reportInfoClass) ?: return null

            val cbMethods = callbackClass.methods.filter { !Modifier.isStatic(it.modifiers) && it.declaringClass != Any::class.java }
            val cbSuccessName = cbMethods.firstOrNull { it.parameterTypes.size == 1 }?.name ?: "a"
            val cbErrorName = cbMethods.firstOrNull { it.parameterTypes.size == 3 }?.name ?: "b"

            singletonField.isAccessible = true
            val helper = runCatching { singletonField.get(null) }.getOrNull() ?: return null

            return Meta(
                helperClass = helperClass,
                helper = helper,
                loadParams = loadParams,
                reportParams = reportParams,
                callbackClass = callbackClass,
                showCallbackClass = showCallbackClass,
                loadCtor = loadCtor,
                reportCtor = reportCtor,
                load = load,
                show = show,
                report = report,
                getRsp = getRsp,
                nextSeq = nextSeq,
                store = store,
                cbSuccessName = cbSuccessName,
                cbErrorName = cbErrorName,
                showCbMethodName = showCbMethodName,
            )
        }

        /**
         * 从单个含 marker 的 DEX 类表中过滤最可能的 Helper 候选类名（纯函数，可单测）。
         * 避免对一个 DEX 中成百上千个无关类逐一 `loadClass` 造成卡顿或触发无关静态初始化块。
         */
        internal fun filterDexCandidates(classNames: List<String>): List<String> =
            classNames.asSequence()
                .filter { !it.contains('$') }
                .filter { cn ->
                    val dot = cn.lastIndexOf('.')
                    if (dot <= 0) {
                        cn.length <= 2 || cn.contains("RewardAd", ignoreCase = true)
                    } else {
                        val pkg = cn.substring(0, dot)
                        val simple = cn.substring(dot + 1)
                        val shortObfuscated = !pkg.contains('.') && pkg.length <= 4 && simple.length <= 2
                        val namedMatch = simple.contains("RewardAd", ignoreCase = true) || simple.contains("VasAdv", ignoreCase = true)
                        shortObfuscated || namedMatch
                    }
                }
                .sortedBy { it.length }
                .toList()

        /** 流式检测输入流中是否包含目标字节串，避免为不含 marker 的 DEX 分配整块字节数组。 */
        internal fun streamContainsBytes(input: java.io.InputStream, needle: ByteArray): Boolean {
            if (needle.isEmpty()) return true
            val overlap = (needle.size - 1).coerceAtLeast(0)
            val buf = ByteArray(64 * 1024 + overlap)
            var keep = 0
            while (true) {
                val n = input.read(buf, keep, buf.size - keep)
                if (n < 0) return false
                val total = keep + n
                if (total >= needle.size && indexOfBytesRange(buf, total, needle) >= 0) return true
                keep = minOf(total, overlap)
                if (keep > 0) System.arraycopy(buf, total - keep, buf, 0, keep)
            }
        }

        private fun indexOfBytesRange(haystack: ByteArray, length: Int, needle: ByteArray): Int {
            if (needle.isEmpty() || length < needle.size) return -1
            val first = needle[0]
            val max = length - needle.size
            var i = 0
            while (i <= max) {
                if (haystack[i] != first) {
                    while (++i <= max && haystack[i] != first) {}
                }
                if (i <= max) {
                    var j = i + 1
                    val end = j + needle.size - 1
                    var k = 1
                    while (j < end && haystack[j] == needle[k]) {
                        j++; k++
                    }
                    if (j == end) return i
                }
                i++
            }
            return -1
        }

        private fun scanApkForHelper(
            loader: ClassLoader,
            apkPath: String,
            tryBind: (Class<*>) -> Meta?,
        ): Meta? = runCatching {
            val needle = HELPER_MARKER.toByteArray(Charsets.UTF_8)
            ZipFile(apkPath).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    if (!name.startsWith("classes") || !name.endsWith(".dex") || name.contains('/')) continue
                    if (entry.size > MAX_FALLBACK_DEX_BYTES) continue
                    val hasMarker = zip.getInputStream(entry).use { streamContainsBytes(it, needle) }
                    if (!hasMarker) continue
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val candidates = filterDexCandidates(extractDexClassNames(bytes))
                    for (cn in candidates) {
                        val cls = runCatching { loader.loadClass(cn) }.getOrNull() ?: continue
                        tryBind(cls)?.let { return@use it }
                    }
                }
                null
            }
        }.getOrNull()
    }

    data class AdResult(
        val ok: Boolean,
        val code: Int,
        val message: String,
        val remote: String = "",
        val isEnd: Boolean = false,
    )

    data class ShowResult(val isEnd: Boolean, val elapsed: Int, val total: Int)

    private class AdError(message: String) : Exception(message)

    /** 反射元数据（全按签名动态发现）；宿主版本彻底改写时由 [meta] 捕获并静默降级。 */
    internal class Meta(
        val helperClass: Class<*>,
        val helper: Any,
        val loadParams: Class<*>,
        val reportParams: Class<*>,
        val callbackClass: Class<*>,
        val showCallbackClass: Class<*>,
        val loadCtor: Constructor<*>,
        val reportCtor: Constructor<*>,
        val load: Method,
        val show: Method,
        val report: Method,
        val getRsp: Method,
        val nextSeq: Method,
        val store: Method,
        val cbSuccessName: String,
        val cbErrorName: String,
        val showCbMethodName: String,
    ) {
        fun describe(): String =
            "helper=${helperClass.name}(load=${load.name},show=${show.name},report=${report.name}) " +
                "params=${loadParams.name}/${reportParams.name} cb=${callbackClass.name} showCb=${showCallbackClass.name}"
    }

    @Volatile private var cachedMeta: Meta? = null
    @Volatile private var lastMetaFailAt: Long = 0L

    /** 仅缓存成功发现的元数据；若冷启动首次探测失败，冷却 [META_RETRY_COOLDOWN_MS] 后允许重试，避免永久失效。 */
    @Synchronized
    private fun resolveMeta(): Meta? {
        cachedMeta?.let { return it }
        val now = System.currentTimeMillis()
        if (lastMetaFailAt > 0L && now - lastMetaFailAt < META_RETRY_COOLDOWN_MS) return null
        val apkPath = runCatching { HostRuntime.appContext()?.applicationInfo?.sourceDir }.getOrNull()
        val found = runCatching { findMeta(loader, apkPath = apkPath) }
            .onSuccess { PLog.i(TAG, "🎬 广告组件动态发现成功：${it.describe()}") }
            .onFailure { PLog.w(TAG, "广告组件不可用（QQ 版本可能已变或尚未就绪）：${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
        if (found != null) cachedMeta = found else lastMetaFailAt = now
        return found
    }

    /** 供诊断/调试查看广告组件是否发现成功及具体绑定到的宿主类。 */
    fun probeSummary(): String = resolveMeta()?.describe() ?: "不可用（未发现 VasRewardAdHelper）"

    /**
     * 领取一次广告奖励。成功 = 服务器 remoteCode=0。任何失败都收成 [AdResult]，不抛给自动流程。
     *
     * [background]=true 时在后台完成领取；服务端返回业务拒领码（如已领过 1000360）时绝不回退弹窗。
     */
    @Synchronized
    fun watch(
        rewardType: Int,
        rewardItem: String,
        timeoutMs: Long = 180_000L,
        background: Boolean = false,
    ): AdResult {
        val m = resolveMeta() ?: return AdResult(false, -1, "广告组件不可用（QQ 版本可能已变）")
        var last = ""
        for (attempt in 0 until 2) {
            try {
                val seq = load(m, rewardType, rewardItem)
                if (background) {
                    Thread.sleep(900L + Random.nextLong(1_200L))
                    PLog.i(TAG, "后台领取 type=$rewardType seq=$seq")
                    val remote = report(m, seq, true, rewardType, rewardItem)
                    val remoteCode = runCatching { JSONObject(remote).optInt("remoteCode", 0) }.getOrDefault(0)
                    if (remoteCode == 0) return AdResult(true, 0, "已领取", remote, true)
                    if (!shouldFallbackToForeground(backgroundMode = true, remoteCode = remoteCode)) {
                        val msg = if (remoteCode == REMOTE_ALREADY_CLAIMED) {
                            "该条奖励已领过（remoteCode=$remoteCode）"
                        } else {
                            "服务器未发奖（remoteCode=$remoteCode）"
                        }
                        PLog.i(TAG, "后台领取未发奖且不弹窗回退：$msg")
                        return AdResult(false, -2, msg, remote, true)
                    }
                }
                PLog.i(TAG, "广告已加载 type=$rewardType seq=$seq，开始播放")
                val shown = show(m, seq, timeoutMs)
                if (!shown.isEnd) {
                    runCatching { report(m, seq, false, rewardType, rewardItem) }
                    return AdResult(false, 1, "广告没有看完", isEnd = false)
                }
                val remote = report(m, seq, true, rewardType, rewardItem)
                val remoteCode = runCatching { JSONObject(remote).optInt("remoteCode", 0) }.getOrDefault(0)
                return if (remoteCode == 0) {
                    AdResult(true, 0, "已看完", remote, true)
                } else {
                    AdResult(false, -2, "服务器未发奖（remoteCode=$remoteCode）", remote, true)
                }
            } catch (t: Throwable) {
                last = t.message ?: t.javaClass.simpleName
                PLog.w(TAG, "广告第 ${attempt + 1} 次失败：$last")
                if (last.contains("前台页面")) break
                Thread.sleep(1_500L)
            }
        }
        return AdResult(false, -1, last.ifEmpty { "广告失败" })
    }

    /** 每日广告免费福利（rewardType 61）。 */
    fun watchDailyGift(petId: String, background: Boolean = false): AdResult =
        watch(TYPE_GIFT_BUNDLE, dailyGiftItem(petId), background = background)

    /** 结算页看视频加金币（rewardType 60）。 */
    fun watchStoryCoin(petId: String, storyId: String, background: Boolean = false): AdResult =
        watch(TYPE_STORY_COIN, storyCoinItem(petId, storyId), background = background)

    private fun load(m: Meta, rewardType: Int, rewardItem: String): Long {
        val latch = CountDownLatch(1)
        var rsp: Any? = null
        var err = ""
        val cb = Proxy.newProxyInstance(loader, arrayOf(m.callbackClass), InvocationHandler { proxy, method, args ->
            when (method.name) {
                m.cbSuccessName -> {
                    rsp = args?.getOrNull(0)
                    latch.countDown()
                    null
                }
                m.cbErrorName -> {
                    err = errorText(args)
                    latch.countDown()
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "RewardAdLoadCb"
                else -> null
            }
        })
        val seq = m.nextSeq.invoke(m.helper) as Long
        val params = m.loadCtor.newInstance(rewardType, rewardItem, 0, "")
        m.load.invoke(m.helper, params, cb)
        if (!latch.await(25, TimeUnit.SECONDS)) throw AdError("广告加载超时")
        val got = rsp ?: throw AdError("广告加载失败${if (err.isNotEmpty()) "：$err" else ""}")
        m.store.invoke(m.helper, seq, got)
        return seq
    }

    private fun show(m: Meta, seq: Long, timeoutMs: Long): ShowResult {
        val rsp = m.getRsp.invoke(m.helper, seq) ?: throw AdError("广告已过期（没有加载结果）")
        val adInfo = firstAdInfo(rsp) ?: throw AdError("广告内容为空（可能已过期）")
        val activity = activity() ?: throw AdError("QQ 没有前台页面，无法播放广告")
        val latch = CountDownLatch(1)
        var end = false
        var elapsed = 0
        var total = 0
        val cb = Proxy.newProxyInstance(loader, arrayOf(m.showCallbackClass), InvocationHandler { proxy, method, args ->
            when (method.name) {
                m.showCbMethodName -> {
                    end = args?.getOrNull(0) as? Boolean ?: false
                    elapsed = (args?.getOrNull(1) as? Int) ?: 0
                    total = (args?.getOrNull(2) as? Int) ?: 0
                    latch.countDown()
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "RewardAdShowCb"
                else -> null
            }
        })
        runOnMain {
            m.show.invoke(m.helper, activity, adInfo, WeakReference<Any>(cb), BIZ_SRC, CUSTOM_REWARD_TEXT)
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw AdError("广告播放超时（没有收到播放完成回调）")
        PLog.i(TAG, "广告播放结束 isEnd=$end elapsed=$elapsed total=$total")
        return ShowResult(end, elapsed, total)
    }

    private fun report(m: Meta, seq: Long, isFinished: Boolean, rewardType: Int, rewardItem: String): String {
        val rsp = m.getRsp.invoke(m.helper, seq) ?: throw AdError("广告加载结果已失效")
        val latch = CountDownLatch(1)
        var reportRsp: Any? = null
        var err = ""
        val cb = Proxy.newProxyInstance(loader, arrayOf(m.callbackClass), InvocationHandler { proxy, method, args ->
            when (method.name) {
                m.cbSuccessName -> {
                    reportRsp = args?.getOrNull(0)
                    latch.countDown()
                    null
                }
                m.cbErrorName -> {
                    err = errorText(args)
                    latch.countDown()
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "RewardAdReportCb"
                else -> null
            }
        })
        val params = m.reportCtor.newInstance(seq, isFinished, rewardType, rewardItem, 0, rsp, null)
        m.report.invoke(m.helper, params, cb)
        if (!latch.await(25, TimeUnit.SECONDS)) throw AdError("奖励上报超时")
        val got = reportRsp ?: throw AdError("奖励上报失败${if (err.isNotEmpty()) "：$err" else ""}")
        return describeReport(got)
    }

    private fun firstAdInfo(rsp: Any): Any? = runCatching {
        val msgs = rsp.javaClass.getField("vac_adv_msgs").get(rsp)
        val list = msgs.javaClass.getMethod("get").invoke(msgs) as? List<*> ?: return null
        val meta = list.firstOrNull() ?: return null
        meta.javaClass.getField("adv_rsp").get(meta)
    }.getOrNull()

    private fun describeReport(rsp: Any): String {
        val retCode = runCatching {
            val f = rsp.javaClass.getField("ret_code").get(rsp)
            f.javaClass.getMethod("get").invoke(f) as? Int ?: 0
        }.getOrDefault(0)
        val errMsg = runCatching {
            val f = rsp.javaClass.getField("error_msg").get(rsp)
            f.javaClass.getMethod("get").invoke(f) as? String ?: ""
        }.getOrDefault("")
        val busi = runCatching {
            val f = rsp.javaClass.getField("busi_buffer").get(rsp)
            val bsm = f.javaClass.getMethod("get").invoke(f)
            String(bsm.javaClass.getMethod("toByteArray").invoke(bsm) as ByteArray, Charsets.UTF_8)
        }.getOrDefault("")
        return JSONObject()
            .put("code", 0)
            .put("remoteCode", retCode)
            .put("remoteErrMsg", errMsg)
            .put("remoteBusiBuffer", busi)
            .toString()
    }

    private fun errorText(args: Array<Any?>?): String {
        val msg = args?.getOrNull(1)?.toString().orEmpty()
        val code = args?.getOrNull(0)?.toString().orEmpty()
        return msg.ifEmpty { code }.ifEmpty { "未知错误" }
    }

    /**
     * 仅返回 QQ 当前已处于前台的 Activity，绝不强行 startActivity(SplashActivity) 抢占用户屏幕。
     */
    private fun activity(): Activity? = ActivityTracker.current()

    private fun runOnMain(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        var thrown: Throwable? = null
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                block()
            } catch (t: Throwable) {
                thrown = t
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(10, TimeUnit.SECONDS)) throw AdError("启动广告页超时")
        thrown?.let { throw it }
    }
}
