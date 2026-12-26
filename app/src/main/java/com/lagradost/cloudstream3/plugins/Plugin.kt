package com.lagradost.cloudstream3.plugins

import android.content.Context
import android.content.res.Resources

/**
 * The class Android extensions of CloudStream extend. It lives in the CloudStream app, not in its
 * library, so .cs3 files look for it here under this exact name. Do not move or rename it.
 */
abstract class Plugin : BasePlugin() {
    @Throws(Throwable::class)
    open fun load(context: Context) {
        load()
    }

    /** Filled only for extensions that bring their own resources. */
    var resources: Resources? = null

    /** Extensions may set this; the app has no settings page for them. */
    var openSettings: ((context: Context) -> Unit)? = null
}
