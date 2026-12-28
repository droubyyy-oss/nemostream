package com.novatv.app.util

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.novatv.app.R
import kotlin.math.abs

/** Touch screens: slide up or down on the left half for brightness, on the right half for volume. */
class SwipeControls(private val act: Activity, private val enabled: () -> Boolean) {
    private val audio = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val slop = ViewConfiguration.get(act).scaledTouchSlop * 1.5f
    private var downX = 0f
    private var downY = 0f
    private var start = 0f
    private var bright = false
    private var watching = false
    private var sliding = false

    private val label: TextView by lazy {
        val d = act.resources.displayMetrics.density
        TextView(act).apply {
            setBackgroundResource(R.drawable.bg_aj_ctrl)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            typeface = ResourcesCompat.getFont(context, R.font.meme)
            setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (10 * d).toInt())
            visibility = View.GONE
            act.addContentView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (28 * d).toInt() })
        }
    }
    private val hide = Runnable { label.visibility = View.GONE }

    private fun volume(): Float = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private fun brightness(): Float {
        val own = act.window.attributes.screenBrightness
        if (own >= 0) return own
        return runCatching { Settings.System.getInt(act.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
    }

    /** Call first in dispatchTouchEvent. True: the touch was a slide and is used up. [pass] cancels the touch for the views below. */
    fun handle(e: MotionEvent, pass: (MotionEvent) -> Unit): Boolean {
        val dm = act.resources.displayMetrics
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sliding = false
                downX = e.x; downY = e.y
                // The edges belong to the system's own gestures.
                watching = enabled() && e.y > dm.heightPixels * 0.1f && e.y < dm.heightPixels * 0.9f
                bright = e.x < act.window.decorView.width / 2f
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!sliding) watching = false
            MotionEvent.ACTION_MOVE -> if (watching) {
                val dy = downY - e.y
                if (!sliding && abs(dy) > slop && abs(dy) > abs(e.x - downX) * 1.5f) {
                    sliding = true
                    start = if (bright) brightness() else volume()
                    downY = e.y
                    val t = SystemClock.uptimeMillis()
                    MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, e.x, e.y, 0).let { pass(it); it.recycle() }
                } else if (!sliding && abs(e.x - downX) > slop) watching = false
                if (sliding) set((start + (downY - e.y) / (dm.heightPixels * 0.7f)).coerceIn(0f, 1f))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                watching = false
                if (sliding) { sliding = false; label.postDelayed(hide, 700); return true }
            }
        }
        return sliding
    }

    private fun set(v: Float) {
        if (bright) {
            act.window.attributes = act.window.attributes.apply { screenBrightness = v.coerceAtLeast(0.02f) }
        } else {
            // Some devices refuse this in "do not disturb".
            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0) }
        }
        label.removeCallbacks(hide)
        label.text = (if (bright) "السطوع " else "الصوت ") + "${Math.round(v * 100)}%"
        label.visibility = View.VISIBLE
    }
}
