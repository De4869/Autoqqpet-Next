package io.github.juwanhwang.autoqqpet.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.juwanhwang.autoqqpet.BuildConfig
import io.github.juwanhwang.autoqqpet.ui.Attribution
import io.github.juwanhwang.autoqqpet.ui.Copy
import io.github.juwanhwang.autoqqpet.ui.EulaTerms
import io.github.juwanhwang.autoqqpet.ui.Route
import io.github.juwanhwang.autoqqpet.ui.UpdateChecker
import io.github.juwanhwang.autoqqpet.ui.components.AevumCard
import io.github.juwanhwang.autoqqpet.ui.components.AevumDialogHost
import io.github.juwanhwang.autoqqpet.ui.components.DialogSpec
import io.github.juwanhwang.autoqqpet.ui.components.Glyphs
import io.github.juwanhwang.autoqqpet.ui.components.Hairline
import io.github.juwanhwang.autoqqpet.ui.components.ListRow
import io.github.juwanhwang.autoqqpet.ui.components.MarkdownLite
import io.github.juwanhwang.autoqqpet.ui.components.Page
import io.github.juwanhwang.autoqqpet.ui.components.PetGlyph
import io.github.juwanhwang.autoqqpet.ui.components.PetMood
import io.github.juwanhwang.autoqqpet.ui.components.Pill
import io.github.juwanhwang.autoqqpet.ui.components.SectionLabel
import io.github.juwanhwang.autoqqpet.ui.components.ToastHost
import io.github.juwanhwang.autoqqpet.ui.components.rememberToast
import io.github.juwanhwang.autoqqpet.ui.data.Backend
import io.github.juwanhwang.autoqqpet.ui.theme.Aevum
import io.github.juwanhwang.autoqqpet.ui.theme.AevumType
import io.github.juwanhwang.autoqqpet.ui.theme.Space
import kotlinx.coroutines.launch

/** 关于：它是什么、它承诺什么、上游原作致谢、更新与链接。 */
@Composable
fun AboutScreen(onBack: () -> Unit, onOpen: (Route) -> Unit) {
    val c = Aevum.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = rememberToast()
    var dialog by remember { mutableStateOf<DialogSpec?>(null) }
    var checking by remember { mutableStateOf(false) }

    fun triggerCheck() {
        if (checking) return
        checking = true
        toast.show("正在检查更新…")
        scope.launch {
            val outcome = UpdateChecker.checkNow(context)
            checking = false
            when (outcome) {
                is UpdateChecker.Outcome.UpdateAvailable ->
                    dialog = UpdateChecker.updateDialog(context, outcome.release, allowSkip = false) { dialog = null }
                is UpdateChecker.Outcome.UpToDate ->
                    toast.show("当前已是最新版本（${outcome.latestTag}）")
                UpdateChecker.Outcome.NoReleaseYet ->
                    toast.show("当前为最新构建（尚未发布新版 Release）")
                is UpdateChecker.Outcome.Failed ->
                    toast.show("检查更新失败：${outcome.reason}")
            }
        }
    }

    Box {
    Page(title = "关于", onBack = onBack) {
        item(key = "hero") {
            Column(Modifier.fillMaxWidth().padding(top = Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(contentAlignment = Alignment.Center) {
                    Glow(c.accent, Modifier.size(200.dp))
                    PetGlyph(PetMood.AWAKE, body = c.surface, face = c.ink, leaf = c.adventure, modifier = Modifier.size(112.dp))
                }
                Spacer(Modifier.height(Space.md))
                Text(Attribution.APP_NAME, style = AevumType.headline, color = c.ink)
                Text("QQ 宠物自动托管（社区续作） · ${BuildConfig.VERSION_NAME}", style = AevumType.caption, color = c.inkMuted)
                Spacer(Modifier.height(Space.md))
                Pill(Copy.NOT_TENCENT, c.inkMuted)
            }
        }
        item(key = "credits_label") { SectionLabel("上游与致谢") }
        item(key = "credits") {
            AevumCard(contentPadding = PaddingValues(0.dp)) {
                ListRow(
                    "原作者：${Attribution.ORIGINAL_AUTHOR}",
                    summary = "本项目基于开源项目 ${Attribution.ORIGINAL_PROJECT} 二次开发与延续维护，衷心感谢原作者的无私开源与协议分析工作。",
                    glyph = Glyphs.Heart,
                    glyphTint = c.care,
                    onClick = { dialog = Attribution.dialogSpec(context, cancelable = true) { dialog = null } },
                )
                Hairline(inset = 62.dp)
                ListRow(
                    "原项目地址（${Attribution.ORIGINAL_PROJECT}）",
                    summary = Attribution.UPSTREAM_URL,
                    glyph = Glyphs.External,
                    glyphTint = c.accent,
                    onClick = { open(context, Backend.UPSTREAM_URL) },
                )
                Hairline(inset = 62.dp)
                ListRow(
                    "致谢与二开来源弹窗",
                    summary = "查看完整二次开发声明、原项目致谢与版权声明",
                    glyph = Glyphs.Info,
                    onClick = { dialog = Attribution.dialogSpec(context, cancelable = true) { dialog = null } },
                )
            }
        }
        item(key = "promises_label") { SectionLabel("承诺") }
        item(key = "promises") {
            AevumCard(contentPadding = PaddingValues(0.dp)) {
                ListRow("免费", summary = "没有内购、会员、广告。收费的都不是本项目。", glyph = Glyphs.Coin, glyphTint = c.success)
                Hairline(inset = 62.dp)
                ListRow("不采集不上传", summary = "网络权限仅用于检查 GitHub Releases 新版本（设置中可关），不采集不上传任何数据；宠物请求由 QQ 自己发往腾讯。", glyph = Glyphs.Lock, glyphTint = c.accent)
                Hairline(inset = 62.dp)
                ListRow("不抢屏幕", summary = "不在后台把 QQ 拉到前台，没有悬浮窗。需要你动手时只发通知。", glyph = Glyphs.Shield, glyphTint = c.adventure)
            }
        }
        item(key = "links_label") { SectionLabel("更新与链接") }
        item(key = "links") {
            AevumCard(contentPadding = PaddingValues(0.dp)) {
                ListRow(
                    "检查更新",
                    summary = if (checking) "正在向 GitHub Releases 查询最新版本…" else "当前 v${BuildConfig.VERSION_NAME} · 点此检测新版 APK",
                    glyph = Glyphs.Refresh,
                    glyphTint = c.success,
                    onClick = { triggerCheck() },
                )
                Hairline(inset = 62.dp)
                ListRow("更新发布页（Releases）", summary = Attribution.RELEASES_URL, glyph = Glyphs.External, onClick = { open(context, Attribution.RELEASES_URL) })
                Hairline(inset = 62.dp)
                ListRow("${Attribution.APP_NAME} 项目主页", summary = Backend.PROJECT_URL, glyph = Glyphs.External, onClick = { open(context, Backend.PROJECT_URL) })
                Hairline(inset = 62.dp)
                if (Backend.GROUP_URL.isNotEmpty()) {
                    ListRow("Telegram 交流群", summary = "提问、反馈、更新消息", glyph = Glyphs.Users, onClick = { open(context, Backend.GROUP_URL) })
                    Hairline(inset = 62.dp)
                }
                ListRow("反馈问题", summary = "带上运行快照提交到本分支，更快定位", glyph = Glyphs.Chat, onClick = { onOpen(Route.DIAGNOSTICS) })
                Hairline(inset = 62.dp)
                ListRow("许可协议", summary = "用户许可协议；源码延续 PolyForm Noncommercial 1.0.0 开源", glyph = Glyphs.Lock, onClick = { onOpen(Route.LICENSE) })
            }
        }
        item(key = "fine") {
            Text(
                "${Attribution.REQUIRED_NOTICE}\n\n「QQ」「QQ 宠物」及相关标识归腾讯所有。本项目是社区衍生个人作品，与腾讯没有任何关联，也未获授权或背书。\n使用即表示你了解并接受非官方自动化的风险。",
                style = AevumType.caption, color = c.inkMuted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = Space.xxl, start = Space.md, end = Space.md),
            )
        }
    }
    ToastHost(toast)
    AevumDialogHost(spec = dialog, onClose = { dialog = null })
    }
}

/** 协议全文（只读）。同意流程在首启引导里；这里展示已同意的版本指纹。 */
@Composable
fun LicenseScreen(onBack: () -> Unit) {
    val c = Aevum.colors
    val context = LocalContext.current
    val text = remember { EulaTerms.text(context) }
    val agreed = remember { EulaTerms.agreed(context) }
    val digest = remember { EulaTerms.digest(context).take(12) }
    Page(title = "许可协议", onBack = onBack, subtitle = if (agreed) "你已同意此版本 · 指纹 $digest" else "此版本尚未同意") {
        item(key = "body") {
            AevumCard(modifier = Modifier.padding(top = Space.lg), contentPadding = PaddingValues(Space.xl)) {
                MarkdownLite(text)
            }
        }
    }
}
