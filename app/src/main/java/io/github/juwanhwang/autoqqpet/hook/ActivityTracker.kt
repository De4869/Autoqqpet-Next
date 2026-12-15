package io.github.juwanhwang.autoqqpet.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import io.github.juwanhwang.autoqqpet.log.PLog
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 跟踪 QQ 进程里当前处于前台（onResume 且未 onPause）的 Activity，并在前台恢复时触发 [QQQuickEntry]。
 *
 * 100% 纯 Android 官方 API [Application.registerActivityLifecycleCallbacks]，零 Xposed Method Hook：
 *  - 不修改任何系统基类 `ArtMethod` 入口；
 *  - 精准区分前后台（onPause/onStop 清空当前前台引用），避免 QQ 退到后台时强抢屏幕播广告。
 */
object ActivityTracker {

    private const val TAG = "ActivityTracker"

    @Volatile private var ref: WeakReference<Activity>? = null
    private val installed = AtomicBoolean(false)
    private val earlyAttaching = AtomicBoolean(false)

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            ref = WeakReference(activity)
            runCatching { QQQuickEntry.onActivityResumed(activity) }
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

    /** 尽早（冷启动阶段）挂载 `ActivityLifecycleCallbacks`，纯原生 API、零 Xposed Hook。 */
    fun installEarly() {
        if (installed.get() || !earlyAttaching.compareAndSet(false, true)) return
        Thread {
            try {
                repeat(40) {
                    if (installed.get()) return@Thread
                    val ctx = HostRuntime.appContext()
                    if (ctx != null && install(ctx)) return@Thread
                    try { Thread.sleep(250L) } catch (_: InterruptedException) { return@Thread }
                }
            } finally {
                earlyAttaching.set(false)
            }
        }.apply { name = "AsyncWorker-Lc"; isDaemon = true; start() }
    }

    fun install(context: Context?): Boolean {
        val app = context?.applicationContext as? Application ?: run {
            PLog.w(TAG, "前台 Activity 跟踪跳过：拿不到 Application 实例")
            return false
        }
        if (!installed.compareAndSet(false, true)) return true
        return runCatching {
            app.registerActivityLifecycleCallbacks(callbacks)
            PLog.i(TAG, "前台 Activity 跟踪已装（原生 LifecycleCallbacks，零 Hook）")
            true
        }.onFailure {
            installed.set(false)
            PLog.w(TAG, "前台 Activity 跟踪注册失败：${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    fun current(): Activity? = ref?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
}
