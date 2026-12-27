package com.lagradost.cloudstream3.actions

import com.lagradost.cloudstream3.utils.UiText

/** See CloudStreamApp.kt. Extra entries for the "play with" menu of CloudStream; this app has no such menu. */
abstract class VideoClickAction {
    abstract val name: UiText
    open val oneSource: Boolean = false
    open val isPlayer: Boolean = false
    var sourcePlugin: String? = null
    fun uniqueId() = "$sourcePlugin:${this::class.java.name}"
}
