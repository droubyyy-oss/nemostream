package com.lagradost.cloudstream3.ui

import com.novatv.app.R

/** See CloudStreamApp.kt. */
enum class WatchType(val internalId: Int, val stringRes: Int, val iconRes: Int) {
    WATCHING(0, R.string.type_watching, R.drawable.ic_playlist),
    COMPLETED(1, R.string.type_completed, R.drawable.ic_playlist),
    ONHOLD(2, R.string.type_on_hold, R.drawable.ic_playlist),
    DROPPED(3, R.string.type_dropped, R.drawable.ic_playlist),
    PLANTOWATCH(4, R.string.type_plan_to_watch, R.drawable.ic_playlist),
    NONE(5, R.string.type_none, R.drawable.ic_playlist);

    companion object {
        fun fromInternalId(id: Int?) = entries.find { it.internalId == id } ?: NONE
    }
}

enum class SyncWatchType(val internalId: Int, val stringRes: Int, val iconRes: Int) {
    NONE(-1, R.string.type_none, R.drawable.ic_playlist),
    WATCHING(0, R.string.type_watching, R.drawable.ic_playlist),
    COMPLETED(1, R.string.type_completed, R.drawable.ic_playlist),
    ONHOLD(2, R.string.type_on_hold, R.drawable.ic_playlist),
    DROPPED(3, R.string.type_dropped, R.drawable.ic_playlist),
    PLANTOWATCH(4, R.string.type_plan_to_watch, R.drawable.ic_playlist),
    REWATCHING(5, R.string.type_re_watching, R.drawable.ic_playlist);

    companion object {
        fun fromInternalId(id: Int?) = entries.find { it.internalId == id } ?: NONE
    }
}
