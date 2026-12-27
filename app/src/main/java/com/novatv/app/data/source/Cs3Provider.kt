package com.novatv.app.data.source

import android.util.Log
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.novatv.app.NovaApp
import com.novatv.app.data.ContentType
import com.novatv.app.data.EpisodeItem
import com.novatv.app.data.HomeSection
import com.novatv.app.data.MediaItem
import com.novatv.app.data.StreamSource
import com.novatv.app.data.SubtitleSource
import com.novatv.app.data.UiPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections

/** One source of a CloudStream extension, shown like every other source of the app. */
class Cs3Provider(private val api: MainAPI, override val name: String = api.name) : ContentProvider {
    override val mainUrl: String = api.mainUrl

    // ---------------------------------------------------------------- lists

    override suspend fun getHomeSections(): List<HomeSection> = withContext(ExtensionHome.threads) {
        if (!api.hasMainPage) return@withContext emptyList()
        // Some sites turn away requests that come together; their extensions ask for one row at a time.
        val limit = Semaphore(if (api.sequentialMainPage) 1 else 3)
        coroutineScope {
            api.mainPage.take(MAX_ROWS).mapIndexed { i, row ->
                async {
                    limit.withPermit {
                        if (i > 0 && api.sequentialMainPage) delay(api.sequentialMainPageDelay)
                        // Below the limit of the home page, so one slow row does not lose the others.
                        withTimeoutOrNull(ROW_MS) {
                            attempt("home ${row.name}") { api.getMainPage(1, MainPageRequest(row.name, row.data, row.horizontalImages)) }
                        }?.items.orEmpty()
                    }
                }
            }.awaitAll().flatten()
        }.take(MAX_ROWS).mapNotNull { list ->
            val title = if (list.name.isBlank()) name else "$name - ${list.name}"
            val items = list.list.mapNotNull { item(it, title) }
            if (items.isEmpty()) null else HomeSection(title, items)
        }
    }

    override suspend fun search(query: String): List<MediaItem> = withContext(searchThreads) {
        attempt("search") { api.search(query, 1) }?.items.orEmpty().mapNotNull { item(it, name) }
    }

    private fun item(r: SearchResponse, category: String): MediaItem? {
        val type = r.type
        if (r.name.isBlank() || r.url.isBlank() || type == TvType.Torrent) return null
        if (type == TvType.NSFW && UiPrefs.familyMode(NovaApp.instance)) return null
        val poster = r.posterUrl.orEmpty()
        return MediaItem(
            id = r.url.hashCode(), title = r.name, subtitle = "", description = "",
            imageUrl = poster, backdropUrl = poster, type = typeOf(type), category = category,
            rating = 0.0, year = "", duration = if (typeOf(type) == ContentType.LIVE) "مباشر" else "", pageUrl = r.url, source = name
        )
    }

    val hasHome: Boolean get() = api.hasMainPage

    private val liveOnly = api.supportedTypes.isNotEmpty() && api.supportedTypes.all { it == TvType.Live }

    /** Does the site keep people out until they pass its check? */
    val isGuarded: Boolean get() = com.lagradost.cloudstream3.network.CloudflareKiller.isGuarded(api.mainUrl)

    private fun typeOf(t: TvType?) = if (liveOnly) ContentType.LIVE else when (t) {
        TvType.Live -> ContentType.LIVE
        TvType.TvSeries, TvType.Anime, TvType.OVA, TvType.Cartoon, TvType.AsianDrama, TvType.Podcast -> ContentType.SERIES
        else -> ContentType.MOVIE
    }

    // ---------------------------------------------------------------- one title

    override suspend fun loadDetails(item: MediaItem): MediaItem = withContext(Dispatchers.IO) {
        val r = attempt("load") { api.load(item.pageUrl) } ?: return@withContext item
        val poster = r.posterUrl?.ifBlank { null } ?: item.imageUrl
        val episodes = episodesOf(r)
        item.copy(
            title = r.name.ifBlank { item.title },
            subtitle = r.actors.orEmpty().joinToString("،") { it.actor.name },
            description = listOf(r.plot.orEmpty(), r.tags.orEmpty().let { if (it.isEmpty()) "" else "التصنيفات: " + it.joinToString("، ") })
                .filter { it.isNotBlank() }.joinToString("\n\n"),
            imageUrl = poster,
            backdropUrl = r.backgroundPosterUrl?.ifBlank { null } ?: poster,
            type = if (episodes.isNotEmpty()) ContentType.SERIES else if (item.type == ContentType.LIVE) ContentType.LIVE else ContentType.MOVIE,
            year = r.year?.toString() ?: item.year,
            duration = r.duration?.takeIf { it > 0 }?.let { "$it دقيقة" }.orEmpty(),
            streamUrl = "",
            episodes = episodes.mapIndexed { i, e ->
                EpisodeItem(
                    title = e.name?.ifBlank { null } ?: "الحلقة ${e.episode ?: (i + 1)}",
                    episodeNumber = e.episode ?: (i + 1),
                    seasonNumber = e.season ?: 1,
                    pageUrl = EPISODE + e.data,
                    posterUrl = e.posterUrl?.ifBlank { null } ?: poster
                )
            }
        )
    }

    private fun episodesOf(r: LoadResponse): List<Episode> = when (r) {
        is TvSeriesLoadResponse -> r.episodes
        // Subtitled and dubbed lists hold the same episodes: show the longer one.
        is AnimeLoadResponse -> r.episodes.values.maxByOrNull { it.size }.orEmpty()
        else -> emptyList()
    }

    override suspend fun loadStreamLinks(item: MediaItem): List<StreamSource> = withContext(Dispatchers.IO) {
        val data = if (item.pageUrl.startsWith(EPISODE)) item.pageUrl.removePrefix(EPISODE)
        else when (val r = attempt("load") { api.load(item.pageUrl) }) {
            is MovieLoadResponse -> r.dataUrl
            is LiveStreamLoadResponse -> r.dataUrl
            else -> r?.let { episodesOf(it) }?.firstOrNull()?.data
        } ?: return@withContext emptyList()

        val links = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val subtitles = Collections.synchronizedList(mutableListOf<SubtitleSource>())
        // Links arrive one by one. With none yet, wait as long as CloudStream does: the extension may be showing
        // a check that the user has to answer. Once there is one, the slower servers get a few seconds more.
        val work = detached.async(Dispatchers.IO) {
            attempt("links") {
                api.loadLinks(data, false, { s -> subtitles.add(SubtitleSource(s.url, s.lang)) }, { l -> links.add(l) })
            }
        }
        try {
            val end = System.currentTimeMillis() + (api.loadLinksTimeoutMs ?: LINKS_MS)
            var firstAt = 0L
            while (!work.isCompleted) {
                val now = System.currentTimeMillis()
                if (firstAt == 0L && links.isNotEmpty()) firstAt = now
                if (now > end || firstAt > 0 && now - firstAt > MORE_LINKS_MS) break
                delay(100)
            }
        } finally {
            work.cancel()
        }
        val subs = synchronized(subtitles) { subtitles.toList() }.filter { it.url.startsWith("http") }.distinctBy { it.url }.take(MAX_SUBTITLES)
        synchronized(links) { links.toList() }
            .filter { it.url.startsWith("http") && it.type != ExtractorLinkType.TORRENT && it.type != ExtractorLinkType.MAGNET }
            .distinctBy { it.url }
            .sortedByDescending { it.quality }
            .map { l ->
                StreamSource(
                    url = l.url,
                    label = listOf(if (l.quality in 100..4400) "${l.quality}p" else "", l.name).filter { it.isNotBlank() }.joinToString(" • "),
                    referer = l.referer,
                    headers = l.getAllHeaders(),
                    isHls = l.isM3u8,
                    isDash = l.isDash,
                    subtitles = subs
                )
            }
    }

    /** Extensions are written by others: any failure, even a missing class, only means "nothing found". */
    private suspend fun <T> attempt(what: String, block: suspend () -> T?): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        Log.w("Cs3", "$name $what: $t")
        null
    }

    private companion object {
        /** Apart from the home page's: a search never waits for rows that are still loading. */
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val searchThreads = Dispatchers.IO.limitedParallelism(24)
        const val EPISODE = "cs3:"
        const val MAX_ROWS = 12
        const val ROW_MS = 25_000L
        const val MAX_SUBTITLES = 12
        const val LINKS_MS = 120_000L
        const val MORE_LINKS_MS = 8_000L
    }
}
