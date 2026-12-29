package com.alforjadigital.ultimatevideoeditor

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import com.alforjadigital.ultimatevideoeditor.crash.CrashContext
import com.alforjadigital.ultimatevideoeditor.crash.CrashHandler
import com.alforjadigital.ultimatevideoeditor.crash.AndroidProcessExitSource
import com.alforjadigital.ultimatevideoeditor.crash.CrashReportStore
import com.alforjadigital.ultimatevideoeditor.crash.ProcessExitRecorder
import com.alforjadigital.ultimatevideoeditor.proxy.ProxyManager
import com.alforjadigital.ultimatevideoeditor.ui.about.AppVersion
import com.alforjadigital.ultimatevideoeditor.ui.language.AppLocale
import java.io.File

class UVEditorApp : Application() {
    // From Android 13 the system applies the per-app language; before that the picked language is applied here.
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocale.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        AppLocale.syncPreference(this)
        // Local only: the report is a text file in private storage that the About screen can show, copy or share
        // when the user asks. Nothing is sent anywhere.
        val store = CrashReportStore(File(filesDir, "crash"))
        val context = CrashContext(
            appVersion = AppVersion.of(this).display,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
        )
        CrashHandler.install(store = store, context = context)
        // The Java handler cannot see a segmentation fault or an ANR: ask the system what happened to the previous
        // process and add a short local summary to the same report. Off the main thread, so start-up never waits.
        Thread({
            val _ = runCatching {
                ProcessExitRecorder(
                    source = AndroidProcessExitSource(this),
                    store = store,
                    handled = File(filesDir, "crash/last-exit-handled.txt"),
                    context = context,
                ).recordNewExits()
            }
        }, "exit-info").start()
    }

    // Proxies are made in the background; when the system runs short of memory they yield to what the user is doing.
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            ProxyManager.peek()?.onMemoryPressure()
        }
    }
}
