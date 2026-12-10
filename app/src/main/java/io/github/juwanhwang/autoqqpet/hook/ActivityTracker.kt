package io.github.juwanhwang.autoqqpet.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import io.github.juwanhwang.autoqqpet.log.PLog
import java.lang.ref.WeakReference

/**
 * 跟踪 QQ 进程里当前处于前台（onResume 且未 onPause）的 Activity。
 *
 * v2.3.1 起改用 Android 官方公开接口 [Application.registerActivityLifecycleCallbacks] 替代
 * 此前对 `android.app.Activity.onResume` 的 Xposed 方法 Hook：
 *  - 全仓 Release 版实现 **0 个 Xposed Method Hook**，不再改写任何系统基类方法入口；
 *  - 同时精准区分前后台（onPause 即清空当前前台引用），避免在 QQ 退到后台时强抢屏幕播广告。
 */
object ActivityTracker {

    private const val TAG = "ActivityTracker"

    @Volatile private var ref: WeakReference<Activity>? = null
    @Volatile private var installed = false

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            ref = WeakReference(activity)
        }
        override fun onActivityPaused(activity: Activity) {
            if (ref?.get() === activity) ref = null
        }
        override fun onActivityStopped(activity: Activity) {
            if (ref?.get() === activity) ref = null
        }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (ref?.get() === activity) ref = null
        }
    }

    fun install(context: Context?) {
        if (installed) return
        val app = context?.applicationContext as? Application ?: run {
            PLog.w(TAG, "前台 Activity 跟踪跳过：拿不到 Application 实例")
            return
        }
        installed = true
        runCatching {
            app.registerActivityLifecycleCallbacks(callbacks)
            PLog.i(TAG, "前台 Activity 跟踪已装（原生 LifecycleCallbacks，零 Hook）")
        }.onFailure {
            installed = false
            PLog.w(TAG, "前台 Activity 跟踪注册失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    fun current(): Activity? = ref?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
}
