package io.github.juwanhwang.autoqqpet.store

import android.content.Context
import io.github.juwanhwang.autoqqpet.ModulePrefs
import io.github.juwanhwang.autoqqpet.pet.FriendPolicy
import io.github.juwanhwang.autoqqpet.pet.Schedule
import io.github.juwanhwang.autoqqpet.ui.data.Backend
import org.json.JSONObject

/**
 * 配置与排班一键导出 / 导入（JSON 备份）。
 *
 * 导出内容（不含个人账本、不含昵称名册，只含设置 + 排班 + 互动/雇佣/火花/目标群名单）：
 *  - `format = "autoqqpet_backup"`, `v = 1`
 *  - `settings`: 登记表 `SettingKeys.ALL` 当前值（自动剥离 `auto_on`，避免导入瞬间误开托管）
 *  - `friends`: `friend_list`/`friend_list_mode`/`hire_list`/`hire_list_mode`/`spark_bl`/`spark_list_mode`/`group_list`
 *
 * 解析（[parse]）为纯函数，严格经 [SettingKeys.coerce] 校验类型与范围，坏键/未知键静默跳过。
 */
object SettingsBackup {

    const val FORMAT = "autoqqpet_backup"
    const val VERSION = 1

    private val FRIEND_KEYS = listOf(
        FriendPolicy.KEY_FRIEND_LIST,
        FriendPolicy.KEY_FRIEND_LIST_MODE,
        FriendPolicy.KEY_HIRE_LIST,
        FriendPolicy.KEY_HIRE_LIST_MODE,
        FriendPolicy.KEY_SPARK_BL,
        FriendPolicy.KEY_SPARK_LIST_MODE,
        FriendPolicy.KEY_GROUP_LIST,
    )

    data class ParsedBackup(
        val settings: Map<String, Any>,
        val schedule: Schedule?,
        val friendList: List<String>?,
        val friendListMode: String?,
        val hireList: List<String>?,
        val hireListMode: String?,
        val sparkList: List<String>?,
        val sparkListMode: String?,
        val groupCodes: List<Long>?,
    ) {
        val settingCount: Int get() = settings.size
        val scheduleSteps: Int get() = schedule?.steps?.size ?: 0
        val groupCount: Int get() = groupCodes?.size ?: 0
    }

    /** 打包当前全部设置、排班与名单为格式化 JSON 字符串。 */
    fun exportJson(context: Context, nowMs: Long = System.currentTimeMillis()): String {
        val ui = context.applicationContext.getSharedPreferences(ModulePrefs.NAME, Context.MODE_PRIVATE)
        val settings = JSONObject()
        for (d in SettingKeys.ALL) {
            if (d.key == SettingKeys.AUTO_ON.key) continue
            when (d.type) {
                SettingKeys.Type.BOOL -> settings.put(d.key, SettingKeys.bool(ui, d))
                SettingKeys.Type.INT -> settings.put(d.key, SettingKeys.int(ui, d))
                SettingKeys.Type.LONG -> settings.put(d.key, SettingKeys.long(ui, d))
                SettingKeys.Type.STRING -> settings.put(d.key, SettingKeys.string(ui, d))
            }
        }
        val friendsRaw = runCatching {
            JSONObject(Store.prefs(context).getString(Store.EXTRACT_FRIENDS, "{}") ?: "{}")
        }.getOrDefault(JSONObject())
        val friends = JSONObject()
        for (k in FRIEND_KEYS) {
            if (friendsRaw.has(k)) friends.put(k, friendsRaw.optString(k, ""))
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("v", VERSION)
            .put("exported_at", nowMs)
            .put("settings", settings)
            .put("friends", friends)
            .toString(2)
    }

    /** 解析并校验备份 JSON（纯函数，可单测）。 */
    fun parse(text: String): Result<ParsedBackup> = runCatching {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "备份内容为空" }
        val root = JSONObject(trimmed)
        val fmt = root.optString("format", "")
        require(fmt == FORMAT) { "不是有效的 Autoqqpet 备份文件（format=$fmt）" }
        val sObj = root.optJSONObject("settings") ?: error("备份缺少 settings 字段")

        val coerced = LinkedHashMap<String, Any>()
        var parsedSchedule: Schedule? = null
        for (d in SettingKeys.ALL) {
            if (d.key == SettingKeys.AUTO_ON.key) continue
            if (!sObj.has(d.key) || sObj.isNull(d.key)) continue
            val raw = sObj.opt(d.key)
            if (d.key == SettingKeys.SCHEDULE_JSON.key) {
                val str = raw?.toString().orEmpty()
                if (str.isNotBlank()) parsedSchedule = Schedule.parse(str)
                continue
            }
            val ok = SettingKeys.coerce(d, raw) ?: continue
            coerced[d.key] = ok
        }

        val fObj = root.optJSONObject("friends")
        fun csvUins(key: String): List<String>? =
            if (fObj != null && fObj.has(key)) fObj.optString(key, "").split(",")
                .map { it.trim() }.filter { it.isNotEmpty() && it.all(Char::isDigit) }.distinct()
            else null
        fun modeOf(key: String): String? =
            fObj?.optString(key, "")?.takeIf { it == FriendPolicy.MODE_WL || it == FriendPolicy.MODE_BL }
        val groupCodes: List<Long>? = if (fObj != null && fObj.has(FriendPolicy.KEY_GROUP_LIST)) {
            fObj.optString(FriendPolicy.KEY_GROUP_LIST, "").split(",")
                .mapNotNull { it.trim().toLongOrNull() }.filter { it > 0L }.distinct()
        } else null

        ParsedBackup(
            settings = coerced,
            schedule = parsedSchedule,
            friendList = csvUins(FriendPolicy.KEY_FRIEND_LIST),
            friendListMode = modeOf(FriendPolicy.KEY_FRIEND_LIST_MODE),
            hireList = csvUins(FriendPolicy.KEY_HIRE_LIST),
            hireListMode = modeOf(FriendPolicy.KEY_HIRE_LIST_MODE),
            sparkList = csvUins(FriendPolicy.KEY_SPARK_BL),
            sparkListMode = modeOf(FriendPolicy.KEY_SPARK_LIST_MODE),
            groupCodes = groupCodes,
        )
    }

    /**
     * 将已校验的备份**批量**应用到本地界面 prefs、主存与在线 QQ 进程：
     *  - 所有设置 + 排班合并为 1 次主存落盘 + 1 次 SharedPreferences 提交 + 1 条 `Store.sendToHost` 广播，
     *    彻底避免逐项发 50+ 条 `setopt` 广播导致的跨进程风暴与并发反复重建 Runner。
     */
    fun apply(context: Context, backend: Backend, backup: ParsedBackup) {
        val batch = LinkedHashMap<String, Any>(backup.settings)
        backup.schedule?.let { sched ->
            val encoded = Schedule.encode(backend.withUniqueIds(sched))
            batch[SettingKeys.SCHEDULE_JSON.key] = encoded
        }

        if (batch.isNotEmpty()) {
            // 1. 先批量合并进主存并盖最新时间戳（后续 prefs 写入触发 settingsMirror 时见同值会自动跳过，不重复写磁盘）
            Store.mergeSettingsLocal(context, batch)
            // 2. 单次事务写入界面 prefs
            val ed = backend.prefs.edit()
            for ((k, v) in batch) {
                val d = SettingKeys.def(k) ?: continue
                SettingKeys.put(ed, d, v)
            }
            ed.apply()
            backend.notifyUiChanged()
            // 3. 单条签名受保护广播整份推送给 QQ 侧 SideStore，一次性灌回并只重建一次 Runner
            Store.sendToHost(context, settingsJson = Store.read(context, Store.EXTRACT_SETTINGS), dailyJson = null)
            io.github.juwanhwang.autoqqpet.keepalive.KeepAliveService.refresh(context)
        }

        if (backup.friendList != null || backup.friendListMode != null) {
            val cur = Store.prefs(context).getString(Store.EXTRACT_FRIENDS, "{}") ?: "{}"
            val obj = runCatching { JSONObject(cur) }.getOrDefault(JSONObject())
            val list = backup.friendList ?: obj.optString(FriendPolicy.KEY_FRIEND_LIST, "").split(",").filter { it.isNotBlank() }
            backend.setList("friend", list, backup.friendListMode)
        }
        if (backup.hireList != null || backup.hireListMode != null) {
            val cur = Store.prefs(context).getString(Store.EXTRACT_FRIENDS, "{}") ?: "{}"
            val obj = runCatching { JSONObject(cur) }.getOrDefault(JSONObject())
            val list = backup.hireList ?: obj.optString(FriendPolicy.KEY_HIRE_LIST, "").split(",").filter { it.isNotBlank() }
            backend.setList("hire", list, backup.hireListMode)
        }
        backup.sparkList?.let { backend.setSparkBlacklist(it) }
        backup.sparkListMode?.let { backend.setSparkListMode(it) }
        backup.groupCodes?.let { backend.setGroupList(it) }
        backend.cfgCheck()
    }
}
