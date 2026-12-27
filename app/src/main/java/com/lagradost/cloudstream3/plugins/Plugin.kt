package com.lagradost.cloudstream3.plugins

import android.content.Context
import android.content.res.Resources
import com.lagradost.cloudstream3.actions.VideoClickAction

/**
 * The class Android extensions of CloudStream extend. It lives in the CloudStream app, not in its
 * library, so .cs3 files look for it here under this exact name. Do not move or rename it.
 */
abstract class Plugin : BasePlugin() {
    @Throws(Throwable::class)
    open fun load(context: Context) {
        load()
    }

    /** For the "play with" menu of CloudStream, which this app does not have. */
    fun registerVideoClickAction(element: VideoClickAction) { element.sourcePlugin = filename }

    /** Filled only for extensions that bring their own resources. */
    var resources: Resources? = null

    /** Extensions may set this: opened from the extension's menu in Settings. */
    var openSettings: ((context: Context) -> Unit)? = null
}
