package com.novatv.app.data.source

import com.novatv.app.data.ContentType
import com.novatv.app.data.HomeSection
import com.novatv.app.data.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LiveCategory(
    val id: String,
    val name: String,
    val channels: List<MediaItem>
)

object LiveTvProvider {

    private val builtInChannels = listOf(
        liveItem("iFilmTV العربية", "iFilmTV", "https://live.presstv.ir/hls/ifilmar.m3u8", "https://ar.ifilmtv.ir/img/i.png"),
        liveItem("iFilmTV English", "iFilmTV", "https://live.presstv.ir/hls/ifilmen.m3u8", "https://en.ifilmtv.ir/img/i.png"),
        liveItem("iFilmTV فارسی", "iFilmTV", "https://live.presstv.ir/hls/ifilmfa.m3u8", "https://ar.ifilmtv.ir/img/i.png"),
        liveItem("الجزيرة الإخبارية", "أخبار", "https://live-hls-web-aja.getaj.net/AJA/index.m3u8", ""),
        liveItem("الجزيرة مباشر", "أخبار", "https://live-hls-web-ajm.getaj.net/AJM/index.m3u8", ""),
        liveItem("الجزيرة الوثائقية", "وثائقي", "https://live-hls-web-ajd.getaj.net/AJD/index.m3u8", ""),
        liveItem("Al Jazeera English", "News", "https://live-hls-web-aje.getaj.net/AJE/index.m3u8", ""),
        liveItem("العربية الإخبارية", "أخبار", "https://live.alarabiya.net/alarabiapublish/alarabiya.smil/playlist.m3u8", ""),
        liveItem("الحدث", "أخبار", "https://av.alarabiya.net/alarabiapublish/alhadath.smil/playlist.m3u8", ""),
        liveItem("سكاي نيوز عربية", "أخبار", "https://stream.skynewsarabia.com/hls/sna.m3u8", ""),
        liveItem("فرانس 24 عربي", "أخبار", "https://cdn.france24.com/hls/fr24ar.m3u8", ""),
        liveItem("DW عربية", "أخبار", "https://dwamdstream103.akamaized.net/hls/live/2015526/dwstream103/index.m3u8", "")
    )

    /** Broadcasters' own channels for "المحتوى المجاني الكامل", without the addresses that no longer answer. */
    val officialChannels: List<MediaItem> = builtInChannels.filterNot { ch ->
        listOf("live.presstv.ir", "cdn.france24.com", "live-hls-web-aje.getaj.net").any { ch.streamUrl.contains(it) }
    }

    @Volatile private var cachedCategories: List<LiveCategory>? = null

    fun clearCache() {
        cachedCategories = null
        com.novatv.app.data.PlaylistRepo.clearCache()
    }

    /** One channel, whichever list it came from. Channels of extensions get their address only when they are opened. */
    fun keyOf(ch: MediaItem) = ch.streamUrl.ifBlank { ch.pageUrl }

    /** The app's own channels, then those of the extensions that have answered by now. */
    suspend fun loadCategories(forceRefresh: Boolean = false): List<LiveCategory> {
        val own = ownCategories(forceRefresh)
        if (com.novatv.app.data.PlaylistRepo.active(com.novatv.app.NovaApp.instance) != null) return own
        return withContext(Dispatchers.Default) {
            val rows = Repo.extensionSections()
                .map { it.copy(items = it.items.filter { m -> m.type == ContentType.LIVE }.distinctBy(::keyOf)) }
                .filter { it.items.isNotEmpty() }
            if (rows.isEmpty()) return@withContext own
            val all = (own.firstOrNull { it.id == "all" }?.channels.orEmpty() + rows.flatMap { it.items }).distinctBy(::keyOf)
            android.util.Log.i("Live", "${all.size} channels, ${rows.size} lists of extensions")
            listOf(LiveCategory("all", "كل القنوات", all)) + own.filter { it.id != "all" } +
                rows.map { LiveCategory("ext:${it.title}", it.title, it.items) }
        }
    }

    private suspend fun ownCategories(forceRefresh: Boolean = false): List<LiveCategory> = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            cachedCategories?.let { return@withContext familyFiltered(it) }
        }

        // A subscription playlist is active: show only its channels (the free channels are hidden)
        val ctx = com.novatv.app.NovaApp.instance
        if (com.novatv.app.data.PlaylistRepo.active(ctx) != null) {
            com.novatv.app.data.PlaylistRepo.pickServer(ctx)
            val pc = runCatching { com.novatv.app.data.PlaylistRepo.liveCategories(ctx) }.getOrDefault(emptyList())
            val all = pc.flatMap { it.channels }.distinctBy(::keyOf)
            val result = if (all.isEmpty()) emptyList() else listOf(LiveCategory("all", "كل القنوات", all)) + pc
            if (result.isNotEmpty()) cachedCategories = result
            android.util.Log.i("Live", "subscription: ${all.size} channels")
            return@withContext familyFiltered(result)
        }

        // The free content: the official channels and those found at its links.
        val free = PowerFreeProvider.liveCategories(forceRefresh)
        cachedCategories = free
        familyFiltered(free)
    }

    private fun familyFiltered(cats: List<LiveCategory>) =
        cats.map { it.copy(channels = com.novatv.app.util.ContentFilter.apply(it.channels)) }

    suspend fun sections(): List<HomeSection> {
        val cats = ownCategories()
        return cats.filter { it.channels.isNotEmpty() }.map { HomeSection(it.name, it.channels.take(30)) }
    }

    suspend fun search(query: String): List<MediaItem> {
        if (query.isBlank()) return emptyList()
        val all = loadCategories().flatMap { it.channels }.distinctBy(::keyOf)
        return all.filter { com.novatv.app.util.TextNorm.matches(it.title, query) }.take(80)
    }

    private fun liveItem(title: String, category: String, url: String, logo: String) = MediaItem(
        id = url.hashCode(),
        title = title,
        subtitle = " • بث مباشر",
        description = "بث مباشر: ",
        imageUrl = logo,
        backdropUrl = logo,
        type = ContentType.LIVE,
        category = category,
        rating = 0.0,
        year = "LIVE",
        duration = "مباشر",
        streamUrl = url,
        pageUrl = url,
        source = "LiveTV"
    )
}
