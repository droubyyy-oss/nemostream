package com.novatv.app.util

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.novatv.app.BuildConfig
import com.novatv.app.R
import com.novatv.app.data.source.Cs3Extensions
import com.novatv.app.ui.AjDialog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps every crash in a file of its own, for "سجل الكراشات" in Settings, and shows the last one on the
 * next launch. A crash caused by an extension names it, and that extension does not start again by itself.
 */
object CrashReporter {
    private const val PREF = "aljoud_crash"
    private const val UNSEEN = "unseen"
    private const val MAX_KEPT = 30

    /** One saved crash. [extension] is empty when the app itself is the cause. */
    class Crash(val file: File, val time: Long, val extension: String, val trace: String) {
        /** What the user copies: also says on what device and version it happened. */
        val report: String
            get() = "ALJOUD+ ${trace.substringBefore('\n')}\n${date(time)}\n" +
                (if (extension.isBlank()) "" else "Extension: $extension\n") + trace.substringAfter('\n')
        /** The error itself, without where it happened. */
        val summary: String
            get() = trace.lineSequence().drop(2).firstOrNull { it.isNotBlank() }.orEmpty().trim().take(140)
    }

    private fun folder(ctx: Context) = File(ctx.applicationContext.filesDir, "crashes").apply { mkdirs() }

    fun date(time: Long): String = SimpleDateFormat("yyyy/MM/dd  HH:mm:ss", Locale.US).format(Date(time))

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Otherwise the app would close again at every start.
            val extension = runCatching { Cs3Extensions.disableAfterCrash(error) }.getOrNull()
            // A background thread of an extension ends alone: the app can go on without it.
            val goesOn = extension != null && thread !== Looper.getMainLooper().thread
            runCatching { save(app, thread, error, extension.orEmpty(), closes = !goesOn) }
            if (goesOn) return@setDefaultUncaughtExceptionHandler
            previous?.uncaughtException(thread, error)
        }
    }

    private fun save(ctx: Context, thread: Thread, error: Throwable, extension: String, closes: Boolean) {
        val time = System.currentTimeMillis()
        val device = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) • ${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE}"
        val text = "$extension\n$device\nThread: ${thread.name}\n${Log.getStackTraceString(error).take(12_000)}"
        var file = File(folder(ctx), "$time.txt")
        var n = 1
        while (file.exists()) file = File(folder(ctx), "${time + n++}.txt")
        file.writeText(text)
        if (closes) ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(UNSEEN, file.name).commit()
        list(ctx).dropLast(MAX_KEPT).forEach { it.file.delete() }
    }

    /** Oldest first, so "كراش 1" stays the first one that happened. */
    fun list(ctx: Context): List<Crash> = folder(ctx).listFiles { f -> f.name.endsWith(".txt") }.orEmpty().mapNotNull { f ->
        val time = f.name.removeSuffix(".txt").toLongOrNull() ?: return@mapNotNull null
        val text = runCatching { f.readText() }.getOrNull() ?: return@mapNotNull null
        Crash(f, time, text.substringBefore('\n'), text.substringAfter('\n'))
    }.sortedBy { it.time }

    fun count(ctx: Context): Int = folder(ctx).list()?.size ?: 0

    fun clear(ctx: Context) { folder(ctx).listFiles()?.forEach { it.delete() } }

    fun copy(act: Activity, text: String) {
        val done = runCatching {
            act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ALJOUD+ crash", text))
        }.isSuccess
        Toast.makeText(act, if (done) "تم النسخ" else "جهازك لا يدعم النسخ، جرّب «مشاركة»", Toast.LENGTH_LONG).show()
    }

    fun showIfCrashed(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val name = prefs.getString(UNSEEN, null) ?: return
        prefs.edit().remove(UNSEEN).apply()
        val crash = list(activity).firstOrNull { it.file.name == name } ?: return
        val cause = if (crash.extension.isBlank()) "" else "السبب: إضافة «${crash.extension}». تم تعطيلها تلقائيًا حتى لا يتكرر.\n\n"
        AjDialog.message(
            activity, "التطبيق توقف آخر مرة",
            "${cause}محفوظ في: الإعدادات ← سجل الكراشات\n\n${crash.report}",
            primary = "نسخ", secondary = "إغلاق", icon = R.drawable.ic_nav_info,
            onPrimary = { copy(activity, crash.report) }
        )
    }
}
