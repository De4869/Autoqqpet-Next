package io.github.juwanhwang.autoqqpet.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.juwanhwang.autoqqpet.ModulePrefs
import io.github.juwanhwang.autoqqpet.ui.components.DialogSpec

/**
 * 原作者署名、上游项目链接与首次启动致谢弹窗（遵循 PolyForm Noncommercial 1.0.0 许可要求）。
 */
object Attribution {

    const val APP_NAME = "Autoqqpet Next"
    const val ORIGINAL_AUTHOR = "Juwan Hwang"
    const val ORIGINAL_PROJECT = "Autoqqpet"
    const val UPSTREAM_URL = "https://github.com/Juwan-Hwang/Autoqqpet"
    const val PROJECT_URL = "https://github.com/De4869/Autoqqpet-Next"
    const val RELEASES_URL = "https://github.com/De4869/Autoqqpet-Next/releases/latest"
    const val RELEASES_API_URL = "https://api.github.com/repos/De4869/Autoqqpet-Next/releases/latest"
    const val ISSUE_URL = "https://github.com/De4869/Autoqqpet-Next/issues/new"
    const val REQUIRED_NOTICE = "Required Notice: Copyright © 2026 Juwan Hwang (https://github.com/Juwan-Hwang/Autoqqpet)"

    const val KEY_ACK = "attribution_ack_v1"

    fun needsAck(context: Context): Boolean =
        !context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ACK, false)

    fun markAck(context: Context) {
        context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ACK, true).apply()
    }

    fun openUrl(context: Context, url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun dialogSpec(
        context: Context,
        cancelable: Boolean = false,
        onDone: () -> Unit = {},
    ): DialogSpec = DialogSpec(
        title = "致谢原作者 · 二次开发声明",
        message = "$APP_NAME 是基于原作者 $ORIGINAL_AUTHOR 的开源项目 $ORIGINAL_PROJECT 二次开发与延续维护的社区衍生版本。\n\n" +
            "衷心感谢原作者 $ORIGINAL_AUTHOR 的无私开源、核心架构设计与前期协议逆向分析工作！\n\n" +
            "原项目地址：\n$UPSTREAM_URL\n\n" +
            "本分支项目与更新地址：\n$PROJECT_URL\n\n" +
            "本分支延续 PolyForm Noncommercial 1.0.0 协议，永久免费、严格非商用，不采集不上传任何数据。\n" +
            REQUIRED_NOTICE,
        confirm = "知道了，感谢原作者",
        onConfirm = {
            markAck(context)
            onDone()
        },
        dismiss = "访问原项目（$ORIGINAL_PROJECT）",
        onDismiss = {
            markAck(context)
            openUrl(context, UPSTREAM_URL)
            onDone()
        },
        cancelable = cancelable,
    )
}
