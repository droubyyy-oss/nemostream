package com.novatv.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.novatv.app.data.AppConfig
import com.novatv.app.data.source.Http
import com.novatv.app.util.CrashReporter
import com.novatv.app.vpn.VpnManager
import java.lang.ref.WeakReference

class NovaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        registerActivityLifecycleCallbacks(screens)
        CrashReporter.install(this)
        Http.dohEnabled = AppConfig.isDohEnabled(this)
        VpnManager.init(this)
    }

    /** Remembers the open screen: extensions show their messages and settings on it. */
    private val screens = object : ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) { screen = WeakReference(activity) }
        override fun onActivityDestroyed(activity: Activity) { if (screen.get() === activity) screen = WeakReference(null) }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    }

    companion object {
        lateinit var instance: NovaApp
            private set
        @Volatile private var screen = WeakReference<Activity>(null)
        val currentActivity: Activity? get() = screen.get()
    }
}
