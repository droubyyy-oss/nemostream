package com.novatv.app.data.source

import android.util.Log
import com.novatv.app.BuildConfig
import com.novatv.app.NovaApp
import com.novatv.app.data.ContentType
import com.novatv.app.data.EpisodeItem
import com.novatv.app.data.HomeSection
import com.novatv.app.data.MediaItem
import com.novatv.app.data.PowerFreeLinks
import com.novatv.app.data.StreamSource
import com.novatv.app.data.SubtitleSource
import com.novatv.app.util.TextNorm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * "المحتوى المجاني الكامل": everything found at the links in [PowerFreeLinks], in one list.
 * The last good copy of each link is kept on the device, shown at once on the next start,
 * and refreshed in the background. A link that fails never hides the others.
 * The Cloud catalog also ships inside the app, for when its repository cannot be reached.
 */
object PowerFreeProvider : ContentProvider {
    private const val TAG = "PowerFree"
    private const val EPISODE_MARK = "#episode="
    private const val JUST_LOADED_MS = 30_000L

    override val name = "المحتوى المجاني الكامل"
    override val mainUrl = ""

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    @Volatile private var memory: List<MediaItem>? = null
    @Volatile private var downloadedAt = 0L

    /** Details files opened lately, so Play does not download them again. */
    private val details = object : LinkedHashMap<String, JSONObject>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?) = size > 20
    }

    private val client by lazy {
        Http.client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    // ---------------------------------------------------------------- loading the links

    suspend fun items(forceRefresh: Boolean = false): List<MediaItem> = withContext(Dispatchers.IO) {
        // Searching must not wait for a refresh that is under way.
        if (!forceRefresh) memory?.let { return@withContext it }
        lock.withLock {
            // Home and Live refresh one after the other: one download is enough for both.
            val fresh = System.currentTimeMillis() - downloadedAt < JUST_LOADED_MS
            memory?.let { if (!forceRefresh || fresh) return@withLock it }
            val loaded = coroutineScope {
                PowerFreeLinks.enabled(NovaApp.instance)
                    .map { link -> async { loadLink(link, forceRefresh) } }
                    .awaitAll()
            }.flatten().distinctBy { it.pageUrl }
            if (forceRefresh && loaded.isNotEmpty()) downloadedAt = System.currentTimeMillis()
            if (loaded.isNotEmpty()) memory = loaded
            loaded
        }
    }

    private val folder by lazy { File(NovaApp.instance.filesDir, "power_free").apply { mkdirs() } }

    private fun savedCopy(link: String) = File(folder, "${link.hashCode()}.txt")

    /** The catalog that came with this version of the app, copied out once so single files can be read from it. */
    private val bundle: ZipFile? by lazy {
        runCatching {
            val file = File(folder, "bundle-${BuildConfig.VERSION_CODE}.zip")
            if (!file.exists()) {
                // A new version brings a newer catalog than the copy saved by the old one.
                folder.listFiles { f -> f.name.startsWith("bundle-") }?.forEach { it.delete() }
                savedCopy(PowerFreeLinks.CLOUD + "catalog.json").delete()
                val temp = File(folder, "bundle.tmp")
                NovaApp.instance.assets.open("power_free.zip").use { from -> temp.outputStream().use { from.copyTo(it) } }
                temp.renameTo(file)
            }
            ZipFile(file)
        }.onFailure { Log.w(TAG, "bundle: ${it.message}") }.getOrNull()
    }

    private fun bundled(url: String): String {
        if (!url.startsWith(PowerFreeLinks.CLOUD)) return ""
        val zip = bundle ?: return ""
        return runCatching {
            zip.getEntry(url.removePrefix(PowerFreeLinks.CLOUD))?.let { e -> zip.getInputStream(e).use { it.readBytes().decodeToString() } }
        }.getOrNull().orEmpty()
    }

    private suspend fun loadLink(link: String, forceRefresh: Boolean): List<MediaItem> {
        val shipped = bundled(link)
        val file = savedCopy(link)
        val saved = runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull().orEmpty().ifBlank { shipped }
        if (!forceRefresh) {
            val items = parse(link, saved)
            if (items != null) {
                background.launch {
                    val text = download(link)
                    if (text != saved && parse(link, text) != null) {
                        save(file, text)
                        // Screens opened from now on show the new copy.
                        memory = null
                        Repo.clearCache()
                        LiveTvProvider.clearCache()
                    }
                }
                return items
            }
        }
        val text = download(link)
        val items = parse(link, text)
        if (items == null) {
            // The home page does not wait for this: the content appears when the link answers.
            if (text.isBlank()) { unanswered.add(link); retryUnanswered() }
            return parse(link, saved).orEmpty()
        }
        save(file, text)
        return items
    }

    /** Links that did not answer yet, and those being asked again right now. */
    private val unanswered: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val asking: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun isUnanswered(link: String) = link in unanswered

    fun retryUnanswered() {
        for (link in unanswered.toList()) {
            if (!asking.add(link)) continue
            background.launch {
                try {
                    val text = Download.patient(client, link).decodeToString()
                    if (!PowerFreeLinks.isEnabled(NovaApp.instance, link) || link !in PowerFreeLinks.all(NovaApp.instance)) {
                        unanswered.remove(link)
                    } else if (parse(link, text) != null) {
                        save(savedCopy(link), text)
                        unanswered.remove(link)
                        memory = null
                        Repo.clearCache()
                        LiveTvProvider.clearCache()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "$link: ${e.message}")
                } finally {
                    asking.remove(link)
                }
            }
        }
    }

    /** Written to a second file first: closing the app half way never leaves a broken copy. */
    private fun save(file: File, text: String) {
        runCatching {
            val temp = File(file.path + ".tmp")
            temp.writeText(text)
            if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
        }
    }

    private fun download(url: String): String = runCatching {
        client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string().orEmpty() else error("HTTP ${resp.code}")
        }
    }.onFailure { Log.w(TAG, "$url: ${it.message}") }.getOrDefault("")

    // ---------------------------------------------------------------- reading a link

    /** Forgets what is in memory after a link was added or removed. */
    fun linksChanged() { memory = null }

    /** What is behind a link, in words, or null when the app cannot use it. */
    suspend fun describe(link: String): String? = withContext(Dispatchers.IO) {
        val text = runCatching { Download.patient(client, link, tries = 4).decodeToString() }.getOrDefault("")
        val root = runCatching { JSONObject(text.trimStart('\uFEFF', ' ', '\r', '\n', '\t')) }.getOrNull()
        if (root?.has("pluginLists") == true) "مستودع إضافات: ${root.text("name").ifBlank { "CloudStream" }}"
        else parse(link, text)?.let { "${it.size} عنصر" }
    }

    /** The titles behind a link; null when it is not something the app can read. */
    private suspend fun parse(link: String, raw: String): List<MediaItem>? {
        val text = raw.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        return runCatching {
            when {
                text.startsWith("{") -> JSONObject(text).let { root ->
                    if (root.has("pluginLists")) {
                        // Its titles come from the extensions themselves, see Repo.providers.
                        Cs3Extensions.addRepository(link, root)
                        emptyList()
                    } else parseCatalog(link, root).ifEmpty { null }
                }
                text.contains("#EXTINF") -> parseM3u(text).ifEmpty { null }
                else -> null
            }
        }.onFailure { Log.w(TAG, "$link: ${it.message}") }.getOrNull()
    }

    private suspend fun parseCatalog(link: String, root: JSONObject): List<MediaItem> {
        val list = root.optJSONArray("items") ?: return emptyList()
        val items = list.objects().mapNotNull { o ->
            val title = o.text("title")
            val page = Http.fixUrl(o.text("details"), link)
            if (title.isBlank() || page.isBlank()) return@mapNotNull null
            val type = when (o.text("type")) {
                "series" -> ContentType.SERIES
                "live" -> ContentType.LIVE
                else -> ContentType.MOVIE
            }
            val group = o.optJSONArray("groups")?.optString(0).orEmpty().ifBlank { defaultGroup(type) }
            item(title, type, group, o.text("poster"), page, year = o.text("year"))
        }
        // The live screen plays an address directly, so channels need theirs up front.
        val (live, rest) = items.partition { it.type == ContentType.LIVE }
        if (live.isEmpty()) return rest
        val limit = Semaphore(12)
        val channels = coroutineScope {
            live.map { ch ->
                async(Dispatchers.IO) {
                    limit.withPermit {
                        val streams = runCatching { streamsOf(detailsOf(ch.pageUrl)) }.getOrDefault(emptyList())
                        streams.firstOrNull()?.let { ch.copy(streamUrl = it.url, streams = streams) }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        return rest + channels
    }

    private val videoFile = Regex("""\.(mp4|mkv|webm|avi|mov)(\?|$)""", RegexOption.IGNORE_CASE)
    private val logoTag = Regex("""tvg-logo="([^"]*)"""")
    private val groupTag = Regex("""group-title="([^"]*)"""")

    private fun parseM3u(text: String): List<MediaItem> {
        val out = mutableListOf<MediaItem>()
        var title = ""; var logo = ""; var group = ""
        for (line in text.lineSequence()) {
            val l = line.trim()
            if (l.startsWith("#EXTINF")) {
                title = l.substringAfterLast(",").trim()
                logo = logoTag.find(l)?.groupValues?.get(1).orEmpty()
                group = groupTag.find(l)?.groupValues?.get(1).orEmpty()
            } else if (l.startsWith("http") && title.isNotBlank()) {
                val type = if (videoFile.containsMatchIn(l)) ContentType.MOVIE else ContentType.LIVE
                out.add(item(title, type, group.ifBlank { defaultGroup(type) }, logo, l, streamUrl = l))
                title = ""
            }
        }
        return out
    }

    private fun defaultGroup(type: ContentType) = when (type) {
        ContentType.SERIES -> "مسلسلات"
        ContentType.LIVE -> "بث مباشر"
        else -> "أفلام"
    }

    private fun item(
        title: String, type: ContentType, group: String, poster: String, page: String,
        year: String = "", streamUrl: String = ""
    ) = MediaItem(
        id = page.hashCode(), title = title, subtitle = "", description = "",
        imageUrl = poster, backdropUrl = poster, type = type, category = group, rating = 0.0,
        year = if (type == ContentType.LIVE) "LIVE" else year,
        duration = if (type == ContentType.LIVE) "مباشر" else "",
        streamUrl = streamUrl, pageUrl = page, source = name
    )

    // ---------------------------------------------------------------- the list

    suspend fun liveCategories(forceRefresh: Boolean): List<LiveCategory> {
        val live = (LiveTvProvider.officialChannels + items(forceRefresh).filter { it.type == ContentType.LIVE })
            .distinctBy { it.streamUrl }
        return listOf(LiveCategory("all", "كل القنوات", live)) +
            live.groupBy { it.category }.map { (group, list) -> LiveCategory("pf:$group", group, list) }
    }

    override suspend fun getHomeSections(): List<HomeSection> {
        val all = items()
        val movies = all.filter { it.type == ContentType.MOVIE }.groupBy { it.category }.map { HomeSection(it.key, it.value) }
        val series = all.filter { it.type == ContentType.SERIES }
        // Series come second: the home page shows only the first rows.
        return movies.take(1) + HomeSection("مسلسلات", series) + movies.drop(1)
    }

    override suspend fun search(query: String): List<MediaItem> =
        items().filter { it.type != ContentType.LIVE && TextNorm.matches(it.title, query) }

    // ---------------------------------------------------------------- one title

    private fun detailsOf(page: String): JSONObject {
        synchronized(details) { details[page] }?.let { return it }
        return JSONObject(download(page).ifBlank { bundled(page) }).also { synchronized(details) { details[page] = it } }
    }

    private fun isDetailsFile(page: String) = page.substringBefore('#').substringBefore('?').endsWith(".json", true)

    override suspend fun loadDetails(item: MediaItem): MediaItem = withContext(Dispatchers.IO) {
        if (!isDetailsFile(item.pageUrl)) return@withContext item
        val o = detailsOf(item.pageUrl)
        val poster = o.text("poster").ifBlank { item.imageUrl }
        val tags = o.optJSONArray("tags")?.let { t -> (0 until t.length()).map { t.optString(it) } }.orEmpty().filter { it.isNotBlank() }
        val episodes = o.optJSONArray("episodes").objects().mapIndexed { i, e ->
            val number = e.optInt("episode", i + 1)
            EpisodeItem(
                title = e.text("title").ifBlank { "الحلقة $number" },
                episodeNumber = number,
                seasonNumber = e.optInt("season", 1),
                pageUrl = item.pageUrl + EPISODE_MARK + i,
                posterUrl = e.text("poster").ifBlank { poster }
            )
        }
        item.copy(
            title = o.text("title").ifBlank { item.title },
            description = listOf(
                o.text("plot"),
                if (tags.isEmpty()) "" else "التصنيفات: " + tags.joinToString("، "),
                o.text("source").let { if (it.isBlank()) "" else "المصدر: $it" }
            ).filter { it.isNotBlank() }.joinToString("\n\n"),
            imageUrl = poster,
            backdropUrl = poster,
            year = o.text("year").ifBlank { item.year },
            duration = o.optInt("minutes", 0).let { if (it > 0) "$it دقيقة" else "" },
            // Left empty so Play asks loadStreamLinks for every quality and the subtitles.
            streamUrl = "",
            episodes = episodes
        )
    }

    override suspend fun loadStreamLinks(item: MediaItem): List<StreamSource> = withContext(Dispatchers.IO) {
        if (!isDetailsFile(item.pageUrl)) {
            return@withContext listOf(StreamSource(item.pageUrl, item.title))
        }
        val o = detailsOf(item.pageUrl.substringBefore(EPISODE_MARK))
        val episode = item.pageUrl.substringAfter(EPISODE_MARK, "").toIntOrNull() ?: return@withContext streamsOf(o)
        o.optJSONArray("episodes")?.optJSONObject(episode)?.let { streamsOf(it) }.orEmpty()
    }

    /** The streams of a movie, channel or episode, best quality first as in the file. */
    private fun streamsOf(o: JSONObject): List<StreamSource> {
        val subtitles = o.optJSONArray("subtitles").objects().mapNotNull { s ->
            s.text("url").takeIf { it.startsWith("http") }?.let { SubtitleSource(it, s.text("label").ifBlank { "ترجمة" }) }
        }
        return o.optJSONArray("streams").objects().mapNotNull { s ->
            val url = s.text("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val quality = s.optInt("quality", 0)
            val headers = s.optJSONObject("headers")?.let { h -> h.keys().asSequence().associateWith { h.optString(it) } }.orEmpty()
            StreamSource(
                url = url,
                label = listOf(if (quality > 0) "${quality}p" else "", s.text("label")).filter { it.isNotBlank() }.joinToString(" • "),
                headers = headers,
                subtitles = subtitles
            )
        }
    }

    /** optString returns the word "null" for a JSON null. */
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
