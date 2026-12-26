package com.lagradost.cloudstream3

import android.app.Activity
import android.widget.Toast
import com.lagradost.cloudstream3.utils.Event
import com.novatv.app.NovaApp

/** See CloudStreamApp.kt. [activity] is the screen the user has open. */
object CommonActivity {
    val activity: Activity? get() = NovaApp.currentActivity

    val onColorSelectedEvent = Event<Pair<Int, Int>>()
    val onDialogDismissedEvent = Event<Int>()

    fun showToast(message: Int, duration: Int? = null) {
        val act = activity ?: return
        showToast(act, runCatching { act.getString(message) }.getOrNull(), duration)
    }

    fun showToast(message: String?, duration: Int? = null) = showToast(activity, message, duration)

    fun showToast(act: Activity?, message: Int, duration: Int? = null) =
        showToast(act, runCatching { act?.getString(message) }.getOrNull(), duration)

    fun showToast(act: Activity?, message: String?, duration: Int? = null) {
        if (act == null || message.isNullOrBlank()) return
        act.runOnUiThread { runCatching { Toast.makeText(act, message.trim(), duration ?: Toast.LENGTH_SHORT).show() } }
    }
}
