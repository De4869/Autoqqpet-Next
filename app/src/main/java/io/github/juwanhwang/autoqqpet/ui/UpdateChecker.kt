package io.github.juwanhwang.autoqqpet.ui

import android.content.Context
import io.github.juwanhwang.autoqqpet.BuildConfig
import io.github.juwanhwang.autoqqpet.ModulePrefs
import io.github.juwanhwang.autoqqpet.ui.components.DialogSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Releases 自动更新检查器（零额外网络库依赖、纯解析逻辑可单测）。
 *
 * 仅向 `https://api.github.com/repos/De4869/Autoqqpet-Next/releases/latest` 发起只读 GET 请求，
 * 不附带任何用户/设备/QQ 信息；启动自动检查每 6 小时至多触发一次，用户可在设置中关闭。
 */
object UpdateChecker {

    const val KEY_AUTO_CHECK = "ui_auto_update_check"
    const val KEY_LAST_CHECK_AT = "ui_last_update_check_at"
    const val KEY_SKIP_TAG = "ui_skip_update_tag"
    private const val AUTO_CHECK_INTERVAL_MS = 6 * 3600_000L

    data class ReleaseInfo(
        val tagName: String,
        val title: String,
        val notes: String,
        val htmlUrl: String,
        val apkUrl: String?,
    ) {
        val downloadUrl: String get() = apkUrl?.takeIf { it.isNotBlank() } ?: htmlUrl.ifBlank { Attribution.RELEASES_URL }
    }

    sealed class Outcome {
        data class UpdateAvailable(val release: ReleaseInfo) : Outcome()
        data class UpToDate(val latestTag: String) : Outcome()
        data object NoReleaseYet : Outcome()
        data class Failed(val reason: String) : Outcome()
    }

    /** 解析 GitHub Releases latest JSON（纯函数，可单测）。 */
    fun parseRelease(jsonText: String): ReleaseInfo? = runCatching {
        val obj = JSONObject(jsonText)
        val tag = obj.optString("tag_name", "").trim()
        if (tag.isEmpty()) return@runCatching null
        val title = obj.optString("name", "").trim().ifBlank { tag }
        val notes = obj.optString("body", "").trim()
        val htmlUrl = obj.optString("html_url", "").trim().ifBlank { Attribution.RELEASES_URL }
        val assets = obj.optJSONArray("assets")
        var releaseApk: String? = null
        var anyApk: String? = null
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name", "").lowercase()
                val dl = a.optString("browser_download_url", "").trim()
                if (name.endsWith(".apk") && dl.isNotEmpty()) {
                    if (anyApk == null) anyApk = dl
                    if (!name.contains("debug")) {
                        releaseApk = dl
                        break
                    }
                }
            }
        }
        ReleaseInfo(tagName = tag, title = title, notes = notes, htmlUrl = htmlUrl, apkUrl = releaseApk ?: anyApk)
    }.getOrNull()

    /** 比较版本号：[remoteTag]（如 `v2.3.1`）是否严格高于 [currentVersion]（如 `2.3.0`）。 */
    fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        val r = versionParts(remoteTag)
        val c = versionParts(currentVersion)
        if (r.isEmpty() || c.isEmpty()) return false
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun versionParts(raw: String): List<Int> {
        val clean = raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')
        return clean.split('.').mapNotNull { it.trim().toIntOrNull() }
    }

    fun autoCheckEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CHECK, true)

    fun shouldAutoCheck(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!autoCheckEnabled(context)) return false
        val prefs = context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
        return nowMs - prefs.getLong(KEY_LAST_CHECK_AT, 0L) >= AUTO_CHECK_INTERVAL_MS
    }

    fun isSkipped(context: Context, tag: String): Boolean =
        context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
            .getString(KEY_SKIP_TAG, "") == tag

    fun skipTag(context: Context, tag: String) {
        context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SKIP_TAG, tag).apply()
    }

    fun markChecked(context: Context, nowMs: Long = System.currentTimeMillis()) {
        context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_CHECK_AT, nowMs).apply()
    }

    /** 从 GitHub `/releases/latest` 的 302 Location 响应头解析最新标签（不消耗 GitHub API 限额；纯函数，可单测）。 */
    internal fun parseTagFromRedirect(location: String?): String? {
        val loc = location?.trim().orEmpty()
        val marker = "/releases/tag/"
        val idx = loc.indexOf(marker)
        if (idx < 0) return null
        val tail = loc.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore('/')
            .trim()
        return tail.takeIf { it.isNotEmpty() }
    }

    /** 是否应该把本次检查写入冷却时间戳：仅拿到明确结果时才记，网络超时/断网/限流失败不锁死 6 小时。 */
    internal fun shouldMarkChecked(outcome: Outcome): Boolean = outcome !is Outcome.Failed

    private sealed class RedirectProbe {
        data class Tag(val tagName: String, val htmlUrl: String) : RedirectProbe()
        data object NoReleaseYet : RedirectProbe()
        data object Unavailable : RedirectProbe()
    }

    private fun probeLatestRedirect(currentVersion: String): RedirectProbe {
        var conn: HttpURLConnection? = null
        return try {
            val latestUrl = "${Attribution.RELEASES_URL}/latest"
            conn = (URL(latestUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "Autoqqpet-Next/$currentVersion")
            }
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location")
            when {
                code in 300..399 -> {
                    val tag = parseTagFromRedirect(loc)
                    if (tag != null) {
                        val html = loc?.takeIf { it.startsWith("http") } ?: "${Attribution.RELEASES_URL}/tag/$tag"
                        RedirectProbe.Tag(tag, html)
                    } else if (loc?.endsWith("/releases") == true) {
                        RedirectProbe.NoReleaseYet
                    } else {
                        RedirectProbe.Unavailable
                    }
                }
                code == 404 -> RedirectProbe.NoReleaseYet
                else -> RedirectProbe.Unavailable
            }
        } catch (_: Throwable) {
            RedirectProbe.Unavailable
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchLatestFromApi(currentVersion: String): Outcome {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(Attribution.RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Autoqqpet-Next/$currentVersion")
            }
            val code = conn.responseCode
            if (code == 404) return Outcome.NoReleaseYet
            if (code == 403 || code == 429) return Outcome.Failed("GitHub 接口请求受限（HTTP $code），请稍后再试")
            if (code !in 200..299) return Outcome.Failed("HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val rel = parseRelease(body) ?: return Outcome.Failed("返回格式无法解析")
            if (isNewer(rel.tagName, currentVersion)) Outcome.UpdateAvailable(rel)
            else Outcome.UpToDate(rel.tagName)
        } catch (t: Throwable) {
            Outcome.Failed(t.message?.take(60) ?: "网络连接失败")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 联网查询 GitHub Releases 最新版本（挂起函数，在 IO 线程执行）。
     *
     * 1. 先走不占 API 配额的 `/releases/latest` 302 跳转探测（避免蜂窝 NAT 共享 IP 触发 60 次/小时 403 限流）；
     * 2. 确有新版本时再调 API 拉取更新日志与直链 APK（若 API 限流，则优雅降级为打开 Release 页）；
     * 3. 仅在拿到明确结果后记录冷却时间，断网/超时失败不会锁死 6 小时。
     */
    suspend fun checkNow(
        context: Context,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): Outcome = withContext(Dispatchers.IO) {
        val outcome: Outcome = when (val probe = probeLatestRedirect(currentVersion)) {
            is RedirectProbe.NoReleaseYet -> Outcome.NoReleaseYet
            is RedirectProbe.Tag -> {
                if (!isNewer(probe.tagName, currentVersion)) {
                    Outcome.UpToDate(probe.tagName)
                } else {
                    when (val api = fetchLatestFromApi(currentVersion)) {
                        is Outcome.UpdateAvailable -> api
                        else -> Outcome.UpdateAvailable(
                            ReleaseInfo(
                                tagName = probe.tagName,
                                title = probe.tagName,
                                notes = "",
                                htmlUrl = probe.htmlUrl,
                                apkUrl = null,
                            ),
                        )
                    }
                }
            }
            RedirectProbe.Unavailable -> fetchLatestFromApi(currentVersion)
        }
        if (shouldMarkChecked(outcome)) markChecked(context)
        outcome
    }

    /** 构建「发现新版本」弹窗。 */
    fun updateDialog(
        context: Context,
        release: ReleaseInfo,
        currentVersion: String = BuildConfig.VERSION_NAME,
        allowSkip: Boolean = true,
        onClose: () -> Unit = {},
    ): DialogSpec {
        val summaryNotes = release.notes.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(8)
            .joinToString("\n")
            .take(420)
        val msg = buildString {
            append("当前版本：v$currentVersion  →  最新版本：${release.tagName}\n")
            if (summaryNotes.isNotBlank()) {
                append("\n更新内容：\n")
                append(summaryNotes)
            }
            append("\n\n发布地址：\n")
            append(release.htmlUrl)
        }
        return DialogSpec(
            title = "发现新版本 ${release.tagName}",
            message = msg,
            confirm = if (release.apkUrl != null) "下载新版 APK" else "前往发布页下载",
            onConfirm = {
                Attribution.openUrl(context, release.downloadUrl)
                onClose()
            },
            dismiss = if (allowSkip) "忽略此版本" else "稍后再说",
            onDismiss = {
                if (allowSkip) skipTag(context, release.tagName)
                onClose()
            },
            cancelable = true,
        )
    }
}
