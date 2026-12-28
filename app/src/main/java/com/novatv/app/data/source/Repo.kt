package com.novatv.app.data.source

import android.util.Log
import com.novatv.app.data.ContentType
import com.novatv.app.data.HomeSection
import com.novatv.app.data.MediaItem
import com.novatv.app.data.Playlist
import com.novatv.app.data.StreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
            if (pl.isStalker) return listOf(stalker(pl))
            if (!pl.isXtream) return emptyList() // M3U playlists carry live channels only
            val key = pl.server + "|" + pl.username + "|" + pl.name
            if (xtream == null || xtreamKey != key) { xtream = XtreamProvider(pl); xtreamKey = key; cachedSections = null }
            return listOf(xtream!!)
        }

    @Volatile private var stalker: Pair<Playlist, StalkerProvider>? = null

    /** One session for the live channels and the movies: a portal closes the older of two. */
    @Synchronized fun stalker(pl: Playlist): StalkerProvider =
        stalker?.takeIf { it.first == pl }?.second ?: StalkerProvider(pl).also { stalker = pl to it }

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
     * A slow site is given up after 8 seconds so it never holds the others back.
     */
    suspend fun homeSections(forceRefresh: Boolean = false): List<HomeSection> = withContext(Dispatchers.IO) {
        if (!forceRefresh) cachedSections?.let { if (it.isNotEmpty()) { ExtensionHome.start(); return@withContext complete(it) } }
        val startedWith = cachedSections
        loadLock.withLock {
            // Someone else finished loading while we waited.
            cachedSections?.let { if (it.isNotEmpty() && (!forceRefresh || it !== startedWith)) return@withLock complete(it) }
            com.novatv.app.data.PlaylistRepo.pickServer(com.novatv.app.NovaApp.instance)
            if (powerFree) {
                runCatching { PowerFreeProvider.items(forceRefresh) }.onSuccess { Log.i("Home", "links: ${it.size} titles") }
                    .onFailure { Log.w("Home", "links", it) } // also starts the extensions
            }
            // Read before the websites start: on a slow device they take all its time, and with
            // the same time limit even the list that is already in memory would be lost.
            val builtIn = if (powerFree) runCatching { PowerFreeProvider.getHomeSections() }.getOrDefault(emptyList()) else emptyList()
            val sections = coroutineScope {
                // The extensions have a few seconds; whatever comes later is added to the open page.
                val extensions = async { if (powerFree) ExtensionHome.load(forceRefresh, EXTENSIONS_WAIT) }
                val vod = providers.filter { it !is Cs3Provider }.map { p ->
                    async { if (p === PowerFreeProvider) builtIn else load(p.name) { p.getHomeSections() } }
                }
                val live = async { load("live") { LiveTvProvider.sections() } }
                val vodLists = vod.awaitAll()
                val merged = if (powerFree) {
                    // Round-robin across sources so the top of home shows many sources, not only the first two.
                    (0 until (vodLists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> vodLists.mapNotNull { it.getOrNull(i) } }
                } else vodLists.flatten()
                extensions.await()
                (merged + live.await())
            }.filter { it.items.isNotEmpty() }
            if (sections.isNotEmpty()) cachedSections = sections
            complete(sections)
        }
    }

    private const val PROVIDER_TIMEOUT = 8_000L
    /** The user's own subscription is the only source: nothing else waits for it. */
    private const val SUBSCRIPTION_TIMEOUT = 45_000L
    private const val EXTENSIONS_WAIT = 5_000L

    /** [base] with the extension rows that are here by now, right after the first rows. */
    private fun complete(base: List<HomeSection>): List<HomeSection> =
        familyFiltered(if (powerFree) base.take(3) + ExtensionHome.sections() + base.drop(3) else base)

    /** Extension rows for the home page that is open; none when a subscription is active. */
    fun extensionSections(): List<HomeSection> = if (powerFree) familyFiltered(ExtensionHome.sections()) else emptyList()

    /** One source's rows; none when it fails or is too slow. The log says which. */
    private suspend fun load(name: String, block: suspend () -> List<HomeSection>): List<HomeSection> {
        val start = System.currentTimeMillis()
        val result = within(if (usingPlaylist) SUBSCRIPTION_TIMEOUT else PROVIDER_TIMEOUT) { runCatching { block() } }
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

    /** The same title is often in several rows; it is counted and listed once. */
    fun keyOf(m: MediaItem) = m.pageUrl.ifBlank { m.streamUrl }.ifBlank { "${m.source}:${m.title}" }

    val MOVIES = setOf(ContentType.MOVIE, ContentType.KIDS)
    val SERIES = setOf(ContentType.SERIES)

    /** Titles of these types that are here by now, by category (or by source). */
    suspend fun titles(types: Set<ContentType>): Map<String, List<MediaItem>> = withContext(Dispatchers.Default) {
        val sections = homeSections()
        val grouped = linkedMapOf<String, LinkedHashMap<String, MediaItem>>()
        val byCategory = groupByCategory
        for (sec in sections) for (item in sec.items) {
            if (item.type in types) grouped.getOrPut(if (byCategory) item.category else item.source) { linkedMapOf() }.putIfAbsent(keyOf(item), item)
        }
        grouped.mapValues { it.value.values.toList() }
    }

    /** What the last update brought, counted exactly as the Movies, Series and Live pages count it. */
    suspend fun summary(sections: List<HomeSection>): String? = withContext(Dispatchers.Default) {
        val all = sections.flatMap { it.items }
        val movies = all.filter { it.type in MOVIES }.distinctBy(::keyOf).size
        val series = all.filter { it.type in SERIES }.distinctBy(::keyOf).size
        val live = runCatching { LiveTvProvider.loadCategories() }.getOrDefault(emptyList()).flatMap { it.channels }.distinctBy(LiveTvProvider::keyOf).size
        if (movies + series + live == 0) return@withContext null
        val waiting = if (powerFree) ExtensionHome.waiting else 0
        "تم التحديث: $movies فيلم، $series مسلسل، $live قناة" + if (waiting > 0) "\nباقي $waiting مصدر لم يرد بعد، يُضاف محتواه تلقائيًا" else ""
    }

    /** Why a title would not open, when the app knows. */
    fun whyNoLinks(item: MediaItem): String =
        if ((providerOf(item) as? Cs3Provider)?.isGuarded == true)
            "الموقع طلب تحقق Cloudflare. إذا ظهرت نافذة التحقق أكملها ثم أعد المحاولة، أو جرّب تشغيل الـ VPN أو إيقافه."
        else "تعذر استخراج رابط التشغيل من هذا المصدر حالياً."

    suspend fun loadDetails(item: MediaItem): MediaItem {
        if (item.type == ContentType.LIVE && item.streamUrl.isNotBlank()) return item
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
