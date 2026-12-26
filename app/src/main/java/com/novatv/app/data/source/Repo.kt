package com.novatv.app.data.source

import android.util.Log
import com.novatv.app.data.ContentType
import com.novatv.app.data.HomeSection
import com.novatv.app.data.MediaItem
import com.novatv.app.data.StreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object Repo {
    /** "المحتوى المجاني الكامل": Arabic series from iFilm's own site, then the catalog and the added links. */
    private val freeProviders: List<ContentProvider> = listOf(
        IFilmTvProvider("iFilmTV (AR)", "https://ar.ifilmtv.ir", "iFilmTV العربية", seriesOnly = true),
        PowerFreeProvider
    )

    @Volatile private var xtream: XtreamProvider? = null
    @Volatile private var xtreamKey = ""

    /** The content sources in use: the active Xtream subscription, or the free content. */
    val providers: List<ContentProvider>
        get() {
            val pl = com.novatv.app.data.PlaylistRepo.active(com.novatv.app.NovaApp.instance)
                ?: return freeProviders + Cs3Extensions.providers
            if (!pl.isXtream) return emptyList() // M3U playlists carry live channels only
            val key = pl.server + "|" + pl.username + "|" + pl.name
            if (xtream == null || xtreamKey != key) { xtream = XtreamProvider(pl); xtreamKey = key; cachedSections = null }
            return listOf(xtream!!)
        }

    /** True when "المحتوى المجاني الكامل" is the active list. */
    private val powerFree: Boolean
        get() = com.novatv.app.data.PlaylistRepo.isPowerFree(com.novatv.app.NovaApp.instance)

    /** These lists have categories of their own. */
    private val groupByCategory: Boolean get() = usingPlaylist || powerFree

    /** The owner of a title. Favorites can come from a built-in list that is not the active one. */
    private fun providerOf(item: MediaItem): ContentProvider? =
        (providers + freeProviders + Cs3Extensions.providers).firstOrNull { it.name == item.source }

    /** True when a subscription playlist (not the free content) is active. */
    val usingPlaylist: Boolean
        get() = com.novatv.app.data.PlaylistRepo.active(com.novatv.app.NovaApp.instance) != null

    @Volatile private var cachedSections: List<HomeSection>? = null

    /** Set when the user changed lists, repos or extensions: the home page reloads when it is shown again. */
    @Volatile var changedByUser = false

    fun providerNames(): List<String> = providers.map { it.name }

    fun clearCache() {
        cachedSections = null
        xtream = null
    }

    private val loadLock = Mutex()

    /** What the app already has on the device: shown at once, while the slower sources are still loading. */
    suspend fun builtInSections(): List<HomeSection> =
        if (powerFree) familyFiltered(PowerFreeProvider.getHomeSections().filter { it.items.isNotEmpty() }) else emptyList()

    /**
     * One shared load: if the home page is still loading when Movies / Series is opened,
     * that screen waits for the same load instead of starting a second one.
     * A slow site is given up after 15 seconds so it never holds the others back.
     */
    suspend fun homeSections(forceRefresh: Boolean = false): List<HomeSection> = withContext(Dispatchers.IO) {
        // While extensions are still arriving, never reuse a partial cached home list.
        if (!forceRefresh && !Cs3Extensions.isLoading) cachedSections?.let { if (it.isNotEmpty()) return@withContext familyFiltered(it) }
        val startedWith = cachedSections
        loadLock.withLock {
            // Someone else finished loading while we waited.
            if (!Cs3Extensions.isLoading) cachedSections?.let { if (it.isNotEmpty() && (!forceRefresh || it !== startedWith)) return@withLock familyFiltered(it) }
            if (powerFree) {
                runCatching { PowerFreeProvider.items(forceRefresh) }.onSuccess { Log.i("Home", "links: ${it.size} titles") }
                    .onFailure { Log.w("Home", "links", it) } // also starts the extensions
                Cs3Extensions.awaitReady(20_000)
            }
            // Read before the websites start: on a slow device they take all its time, and with
            // the same time limit even the list that is already in memory would be lost.
            val builtIn = if (powerFree) runCatching { PowerFreeProvider.getHomeSections() }.getOrDefault(emptyList()) else emptyList()
            val sections = coroutineScope {
                val vod = providers.map { p ->
                    async { if (p === PowerFreeProvider) builtIn else load(p.name) { p.getHomeSections() } }
                }
                val live = async { load("live") { LiveTvProvider.sections() } }
                val vodLists = vod.awaitAll()
                val merged = if (powerFree) {
                    // Round-robin across sources so the top of home shows many sources, not only the first two.
                    (0 until (vodLists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> vodLists.mapNotNull { it.getOrNull(i) } }
                } else vodLists.flatten()
                (merged + live.await())
            }.filter { it.items.isNotEmpty() }
            if (sections.isNotEmpty() && (!powerFree || !Cs3Extensions.isLoading)) cachedSections = sections
            familyFiltered(sections)
        }
    }

    private const val PROVIDER_TIMEOUT = 15_000L

    /** One source's rows; none when it fails or is too slow. The log says which. */
    private suspend fun load(name: String, block: suspend () -> List<HomeSection>): List<HomeSection> {
        val start = System.currentTimeMillis()
        val result = withTimeoutOrNull(PROVIDER_TIMEOUT) { runCatching { block() } }
        val outcome = when {
            result == null -> "too slow"
            result.isFailure -> "failed: ${result.exceptionOrNull()}"
            else -> "${result.getOrThrow().size} rows"
        }
        Log.i("Home", "$name: $outcome, ${System.currentTimeMillis() - start} ms")
        return result?.getOrNull().orEmpty()
    }

    /** Family mode (Settings): hide adult titles from every section. */
    private fun familyFiltered(sections: List<HomeSection>) =
        sections.map { it.copy(items = com.novatv.app.util.ContentFilter.apply(it.items)) }.filter { it.items.isNotEmpty() }

    suspend fun liveSections(): List<HomeSection> = withContext(Dispatchers.IO) {
        runCatching { LiveTvProvider.sections() }.getOrDefault(emptyList())
    }

    suspend fun getMoviesBySource(forceRefresh: Boolean = false): Map<String, List<MediaItem>> = withContext(Dispatchers.Default) {
        val sections = homeSections(forceRefresh)
        val grouped = linkedMapOf<String, MutableList<MediaItem>>()
        for (sec in sections) {
            for (item in sec.items) {
                if (item.type == ContentType.MOVIE || item.type == ContentType.KIDS) {
                    grouped.getOrPut(if (groupByCategory) item.category else item.source) { mutableListOf() }.add(item)
                }
            }
        }
        grouped.mapValues { (_, list) -> list.distinctBy { it.pageUrl.ifBlank { it.title } } }
    }

    suspend fun getSeriesBySource(forceRefresh: Boolean = false): Map<String, List<MediaItem>> = withContext(Dispatchers.Default) {
        val sections = homeSections(forceRefresh)
        val grouped = linkedMapOf<String, MutableList<MediaItem>>()
        for (sec in sections) {
            for (item in sec.items) {
                if (item.type == ContentType.SERIES) {
                    grouped.getOrPut(if (groupByCategory) item.category else item.source) { mutableListOf() }.add(item)
                }
            }
        }
        grouped.mapValues { (_, list) -> list.distinctBy { it.pageUrl.ifBlank { it.title } } }
    }

    suspend fun search(query: String): List<MediaItem> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isBlank()) return@withContext emptyList()
        coroutineScope {
            val vodDef = providers.map { p ->
                async { runCatching { p.search(q) }.getOrDefault(emptyList()) }
            }
            val liveDef = async { runCatching { LiveTvProvider.search(q) }.getOrDefault(emptyList()) }
            val all = vodDef.awaitAll().flatten() + liveDef.await()
            all.distinctBy { it.pageUrl.ifBlank { ":" } }
        }
    }

    suspend fun loadDetails(item: MediaItem): MediaItem {
        if (item.type == ContentType.LIVE) return item
        val p = providerOf(item) ?: return item
        return runCatching { p.loadDetails(item) }.getOrDefault(item)
    }

    suspend fun loadStreamLinks(item: MediaItem): List<StreamSource> {
        if (item.type == ContentType.LIVE && item.streamUrl.isNotBlank()) {
            return listOf(StreamSource(item.streamUrl, item.title))
        }
        val p = providerOf(item)
        val links = if (p != null) runCatching { p.loadStreamLinks(item) }.getOrDefault(emptyList()) else emptyList()
        if (links.isNotEmpty()) return links
        if (item.streamUrl.isNotBlank() && (item.streamUrl.contains(".m3u8", true) || item.streamUrl.contains(".mp4", true) || item.streamUrl.contains(".mpd", true))) {
            return listOf(StreamSource(item.streamUrl, "Direct", item.source))
        }
        return emptyList()
    }

    suspend fun loadStreamUrl(item: MediaItem): String = loadStreamLinks(item).firstOrNull()?.url.orEmpty()
}
