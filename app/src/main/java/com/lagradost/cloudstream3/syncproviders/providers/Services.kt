package com.lagradost.cloudstream3.syncproviders.providers

import com.lagradost.cloudstream3.syncproviders.AuthToken
import com.lagradost.cloudstream3.syncproviders.SubtitleAPI
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.syncproviders.SyncIdName

/*
 * See CloudStreamApp.kt. The services CloudStream can sign in to. This app has no accounts for them:
 * extensions find every one signed out, as in CloudStream before the user signs in.
 */
class MALApi : SyncAPI() {
    override var name = "MAL"
    override val idPrefix = "mal"
    override val mainUrl = "https://myanimelist.net"
    override val syncIdName = SyncIdName.MyAnimeList
}

class KitsuApi : SyncAPI() {
    override var name = "Kitsu"
    override val idPrefix = "kitsu"
    override val mainUrl = "https://kitsu.app"
    override val syncIdName = SyncIdName.Kitsu
}

class SimklApi : SyncAPI() {
    override val name = "Simkl"
    override val idPrefix = "simkl"
    override val mainUrl = "https://api.simkl.com"
    override val syncIdName = SyncIdName.Simkl

    companion object {
        fun getHeaders(token: AuthToken): Map<String, String> = mapOf("Authorization" to "Bearer ${token.accessToken}")
    }
}

class LocalList : SyncAPI() {
    override val name = "Local"
    override val idPrefix = "local"
    override val syncIdName = SyncIdName.LocalList
}

class OpenSubtitlesApi : SubtitleAPI() {
    override val name = "OpenSubtitles"
    override val idPrefix = "opensubtitles"
}

class Addic7ed : SubtitleAPI() {
    override val name = "Addic7ed"
    override val idPrefix = "addic7ed"
}

class SubDlApi : SubtitleAPI() {
    override val name = "SubDL"
    override val idPrefix = "subdl"
}

class SubSourceApi : SubtitleAPI() {
    override val name = "SubSource"
    override val idPrefix = "subsource"
}
