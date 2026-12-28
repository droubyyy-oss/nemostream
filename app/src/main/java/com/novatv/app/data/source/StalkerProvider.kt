package com.novatv.app.data.source

import android.net.Uri
import android.util.Log
import com.novatv.app.data.ContentType
import com.novatv.app.data.EpisodeItem
import com.novatv.app.data.HomeSection
import com.novatv.app.data.MediaItem
import com.novatv.app.data.Playlist
import com.novatv.app.data.PlaylistRepo
import com.novatv.app.data.StreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The user's own Stalker / MAG subscription: the portal's address and the MAC address registered with the seller. */
class StalkerProvider(private val pl: Playlist) : ContentProvider {
    override val name: String = pl.name
    override val mainUrl: String = pl.server

    private val headers = mapOf(
        "User-Agent" to AGENT,
        "X-User-Agent" to "Model: MAG250; Link: WiFi",
        "Accept" to "*/*",
        "Cookie" to "mac=${Uri.encode(pl.username)}; stb_lang=en; timezone=Asia%2FJerusalem"
    )

    private val login = Mutex()
    @Volatile private var endpoint = ""
    @Volatile private var token = ""

    private fun ask(url: String, withToken: String): Any? {
        val h = if (withToken.isEmpty()) headers else headers + ("Authorization" to "Bearer $withToken")
        val r = Http.getResponse("$url&JsHttpRequest=1-xml", "${pl.server}/c/", h)
        if (!r.isSuccessful) error("HTTP ${r.code}")
        // "Authorization failed." comes as plain text with code 200.
        return JSONObject(r.text.trim()).opt("js")
    }

    /** Portals keep their API at one of three places. */
    private suspend fun handshake(old: String) = login.withLock {
        if (token.isNotEmpty() && token != old) return@withLock // another request has just done it
        val places = if (endpoint.isNotEmpty()) listOf(endpoint)
        else listOf("/portal.php", "/server/load.php", "/stalker_portal/server/load.php").map { pl.server + it }
        var why: Throwable? = null
        for (p in places) {
            val t = runCatching { (ask("$p?type=stb&action=handshake&token=", "") as? JSONObject)?.optString("token").orEmpty() }
                .onFailure { why = it }.getOrDefault("")
            if (t.isBlank()) continue
            // Some portals answer nothing else until the profile was asked for.
            runCatching { ask("$p?type=stb&action=get_profile&hd=1&num_banks=2&stb_type=MAG250&auth_second_step=0", t) }
            endpoint = p
            token = t
            return@withLock
        }
        throw IllegalStateException("البورتال ما رد على هذا العنوان", why)
    }

    /** The "js" part of the answer. When the session ran out, a new one is opened once. */
    private suspend fun call(query: String): Any? = withContext(Dispatchers.IO) {
        if (token.isEmpty()) handshake("")
        val used = token
        try { ask("$endpoint?$query", used) } catch (e: Exception) {
            handshake(used)
            ask("$endpoint?$query", token)
        }
    }

    private fun rows(js: Any?): List<JSONObject> {
        val arr = js as? JSONArray ?: (js as? JSONObject)?.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    /** Opens a session and returns when the subscription ends, as the portal writes it. Fails when the MAC is not accepted. */
    suspend fun check(): String {
        handshake("")
        val info = runCatching { call("type=account_info&action=get_main_info") as? JSONObject }.getOrNull()
        if (rows(call("type=itv&action=get_genres")).isEmpty()) error("عنوان MAC غير مسجّل على هذا البورتال")
        return info?.let { text(it, "phone").ifBlank { text(it, "end_date") } }.orEmpty()
    }

    // ---------------------------------------------------------------- live

    suspend fun live(): List<LiveCategory> = coroutineScope {
        val genres = async { rows(call("type=itv&action=get_genres")).associate { text(it, "id") to text(it, "title") } }
        val channels = async { rows(call("type=itv&action=get_all_channels")) }
        val names = genres.await()
        channels.await().filter { text(it, "cmd").isNotBlank() }
            .groupBy { names[text(it, "tv_genre_id")]?.takeIf(String::isNotBlank) ?: "أخرى" }
            .map { (cat, list) ->
                LiveCategory("pl:$cat", cat, list.map { o ->
                    val page = ITV + text(o, "cmd")
                    val logo = picture(text(o, "logo"), "/stalker_portal/misc/logos/320/")
                    MediaItem(
                        id = (text(o, "id") + page).hashCode(), title = text(o, "name"), subtitle = " • بث مباشر", description = "بث مباشر",
                        imageUrl = logo, backdropUrl = logo, type = ContentType.LIVE, category = cat, rating = 0.0,
                        year = "LIVE", duration = "مباشر", pageUrl = page, source = pl.name
                    )
                })
            }
    }

    // ---------------------------------------------------------------- movies and series

    /** The portal gives 14 titles a page: the newest of every category here, the rest through search. */
    override suspend fun getHomeSections(): List<HomeSection> = coroutineScope {
        val few = Semaphore(6)
        suspend fun section(type: String, label: String): List<HomeSection> =
            rows(call("type=$type&action=get_categories")).filter { text(it, "id") !in setOf("", "*", "0") }.map { c ->
                async {
                    val cat = text(c, "title")
                    val items = (1..PAGES).map { p ->
                        async { few.withPermit { runCatching { rows(call("type=$type&action=get_ordered_list&category=${text(c, "id")}&sortby=added&p=$p")) }.getOrDefault(emptyList()) } }
                    }.awaitAll().flatten().map { title(it, type, cat) }.distinctBy { it.pageUrl }
                    HomeSection("$label - $cat", items)
                }
            }.awaitAll()
        val movies = async { runCatching { section("vod", "أفلام") }.getOrDefault(emptyList()) }
        val series = async { runCatching { section("series", "مسلسلات") }.getOrDefault(emptyList()) }
        (movies.await() + series.await()).filter { it.items.isNotEmpty() }
            .also { Log.i("Stalker", "${it.size} rows, ${it.sumOf { s -> s.items.size }} titles") }
    }

    private fun title(o: JSONObject, type: String, cat: String): MediaItem {
        val asSeries = type == "series" || text(o, "is_series") == "1"
        val image = picture(text(o, "screenshot_uri"), "")
        // What is needed later to open it: its type, number and command.
        val page = (if (asSeries) SERIES else VOD) + "$type|${text(o, "id")}|${text(o, "cmd")}"
        return MediaItem(
            id = page.hashCode(), title = text(o, "name"), subtitle = text(o, "actors"), description = text(o, "description"),
            imageUrl = image, backdropUrl = image, type = if (asSeries) ContentType.SERIES else ContentType.MOVIE,
            category = cat.ifBlank { text(o, "genres_str") }, rating = text(o, "rating_imdb").toDoubleOrNull() ?: 0.0,
            year = text(o, "year").take(4), duration = text(o, "time").takeIf { it.isNotBlank() && it != "0" }?.let { "$it د" }.orEmpty(),
            pageUrl = page, source = pl.name
        )
    }

    override suspend fun search(query: String): List<MediaItem> = coroutineScope {
        listOf("vod", "series").map { t ->
            async { runCatching { rows(call("type=$t&action=get_ordered_list&category=*&search=${Uri.encode(query)}&p=1")).map { title(it, t, "") } }.getOrDefault(emptyList()) }
        }.awaitAll().flatten()
    }

    override suspend fun loadDetails(item: MediaItem): MediaItem {
        if (!item.pageUrl.startsWith(SERIES)) return item
        val (type, id) = item.pageUrl.removePrefix(SERIES).split("|", limit = 3)
        val seasons = rows(call("type=$type&action=get_ordered_list&movie_id=${Uri.encode(id)}&season_id=0&episode_id=0&p=1"))
        val episodes = seasons.flatMapIndexed { n, s ->
            val number = Regex("\\d+").find(text(s, "name"))?.value?.toIntOrNull() ?: (seasons.size - n)
            val arr = s.optJSONArray("series") ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optString(it).toIntOrNull() }.map { e ->
                EpisodeItem("الحلقة $e", e, number, "$EPISODE$e|${text(s, "cmd")}", picture(text(s, "screenshot_uri"), ""))
            }
        }.distinctBy { it.pageUrl }.sortedWith(compareBy({ it.seasonNumber }, { it.episodeNumber }))
        return item.copy(episodes = episodes)
    }

    // ---------------------------------------------------------------- playing

    override suspend fun loadStreamLinks(item: MediaItem): List<StreamSource> {
        val p = item.pageUrl
        val url = when {
            p.startsWith(ITV) -> link("itv", p.removePrefix(ITV), "")
            p.startsWith(EPISODE) -> p.removePrefix(EPISODE).split("|", limit = 2).let { (n, cmd) -> link("vod", cmd, n) }
            p.startsWith(VOD) -> link("vod", p.removePrefix(VOD).split("|", limit = 3)[2], "")
            else -> ""
        }
        return if (url.isBlank()) emptyList() else listOf(StreamSource(url, pl.name, "${pl.server}/c/", mapOf("User-Agent" to AGENT)))
    }

    /** The portal turns its command into an address that works for a short while. */
    private suspend fun link(type: String, cmd: String, episode: String): String {
        val made = runCatching {
            (call("type=$type&action=create_link&cmd=${Uri.encode(cmd)}&series=$episode&forced_storage=undefined&disable_ad=0&download=0") as? JSONObject)
                ?.optString("cmd").orEmpty()
        }.onFailure { Log.w("Stalker", "link: $it") }.getOrDefault("")
        return address(made).ifBlank { address(cmd).takeIf { !it.contains("//localhost") }.orEmpty() }
    }

    /** "ffmpeg http://..." */
    private fun address(cmd: String) = cmd.trim().split(' ').firstOrNull { it.startsWith("http") }.orEmpty()

    private fun text(o: JSONObject, key: String) = o.optString(key).trim().takeIf { it != "null" }.orEmpty()

    private fun picture(p: String, folder: String): String = when {
        p.isBlank() -> ""
        p.startsWith("http") -> p
        p.startsWith("/") -> Uri.parse(pl.server).let { "${it.scheme}://${it.encodedAuthority}$p" }
        else -> if (folder.isEmpty()) "${pl.server}/$p" else pl.server.removeSuffix("/stalker_portal") + folder + p
    }

    companion object {
        private const val AGENT = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
        private const val ITV = "stalker:itv:"
        private const val VOD = "stalker:vod:"
        private const val SERIES = "stalker:series:"
        private const val EPISODE = "stalker:ep:"
        private const val PAGES = 3

        /** "http://host:80/c/" and "http://host/stalker_portal/c/index.html" both become the address before "/c". */
        fun normalize(s: String): String = PlaylistRepo.normalizeServer(s).substringBefore('?').removeSuffix("/index.html").removeSuffix("/portal.php")
            .trimEnd('/').removeSuffix("/c").trimEnd('/')

        /** "001a79aabbcc", "00-1A-79-..." and "00:1a:79:..." become 00:1A:79:AA:BB:CC. Null when it is not a MAC address. */
        fun mac(s: String): String? = s.filter { it.isLetterOrDigit() }.uppercase().takeIf { it.matches(Regex("[0-9A-F]{12}")) }?.chunked(2)?.joinToString(":")
    }
}
