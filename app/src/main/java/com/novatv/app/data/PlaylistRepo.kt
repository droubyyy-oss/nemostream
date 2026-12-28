package com.novatv.app.data

import android.content.Context
import android.util.Log
import com.novatv.app.data.source.Http
import com.novatv.app.data.source.LiveCategory
import com.novatv.app.data.source.LiveTvProvider
import com.novatv.app.data.source.Repo
import com.novatv.app.data.source.StalkerProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** The user's own IPTV subscription: Xtream Codes API, a Stalker / MAG portal or an M3U link. One active playlist. */
data class Playlist(
    val type: String,          // "xtream", "stalker" or "m3u"
    val name: String,
    val server: String = "",   // xtream, stalker
    val username: String = "", // stalker: the MAC address
    val password: String = "",
    val url: String = "",      // m3u
    val expiry: Long = 0L,     // unix seconds, 0 = unlimited
    val status: String = "",
    /** xtream: other addresses of the same subscription, used when [server] stops answering */
    val backups: List<String> = emptyList()
) {
    val isXtream get() = type == "xtream"
    val isStalker get() = type == "stalker"
    val kind get() = when (type) { "xtream" -> "Xtream Codes API"; "stalker" -> "Stalker / MAG"; else -> "رابط M3U" }
}

object PlaylistRepo {
    private const val PREF = "aljoud_playlist"

    @Volatile private var cache: List<LiveCategory>? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun toJson(p: Playlist) = JSONObject()
        .put("type", p.type).put("name", p.name).put("server", p.server).put("username", p.username)
        .put("password", p.password).put("url", p.url).put("expiry", p.expiry).put("status", p.status)
        .put("backups", JSONArray(p.backups))

    private fun fromJson(o: JSONObject) = Playlist(
        o.optString("type"), o.optString("name"), o.optString("server"), o.optString("username"),
        o.optString("password"), o.optString("url"), o.optLong("expiry"), o.optString("status"),
        o.optJSONArray("backups")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    )

    /** All saved playlists (the free content is not in this list; it is [POWER_FREE_INDEX]). */
    fun all(ctx: Context): List<Playlist> {
        val pr = prefs(ctx)
        // one-time move from the single-playlist version
        pr.getString("active", null)?.let { old ->
            runCatching { saveAll(ctx, listOf(fromJson(JSONObject(old)))) }
            pr.edit().remove("active").putInt("activeIdx", 0).apply()
        }
        val raw = pr.getString("list", "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun saveAll(ctx: Context, list: List<Playlist>) {
        val arr = JSONArray(); list.forEach { arr.put(toJson(it)) }
        prefs(ctx).edit().putString("list", arr.toString()).apply()
    }

    /** Special index for the built-in "المحتوى المجاني الكامل" list (shown to every user for free). */
    const val POWER_FREE_INDEX = -2

    fun isPowerFree(ctx: Context): Boolean = activeIndex(ctx) == POWER_FREE_INDEX

    /** [POWER_FREE_INDEX] unless one of the user's own playlists, an index in [all], is active. */
    fun activeIndex(ctx: Context): Int {
        val idx = prefs(ctx).getInt("activeIdx", POWER_FREE_INDEX)
        return if (idx in all(ctx).indices) idx else POWER_FREE_INDEX
    }

    fun active(ctx: Context): Playlist? = all(ctx).getOrNull(activeIndex(ctx))

    fun setActive(ctx: Context, idx: Int) {
        prefs(ctx).edit().putInt("activeIdx", idx).apply()
        cache = null
    }

    /** Adds a playlist and makes it the active one. */
    fun save(ctx: Context, p: Playlist) {
        val list = all(ctx) + p
        saveAll(ctx, list)
        setActive(ctx, list.size - 1)
    }

    fun setBackups(ctx: Context, idx: Int, servers: List<String>) {
        val list = all(ctx).toMutableList()
        val p = list.getOrNull(idx) ?: return
        list[idx] = p.copy(backups = servers - p.server)
        saveAll(ctx, list)
        checkedUntil = 0L
    }

    /** "a.com:80, b.com" as addresses. */
    fun parseServers(s: String): List<String> =
        s.split(',', '،', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }.map(::normalizeServer).distinct()

    fun remove(ctx: Context, idx: Int) {
        val list = all(ctx).toMutableList()
        if (idx !in list.indices) return
        val active = activeIndex(ctx)
        list.removeAt(idx)
        saveAll(ctx, list)
        setActive(ctx, when {
            active == idx -> POWER_FREE_INDEX
            active > idx -> active - 1
            else -> active
        })
    }

    fun clearCache() { cache = null }

    fun normalizeServer(s: String): String {
        var v = s.trim().trimEnd('/')
        if (!v.startsWith("http://") && !v.startsWith("https://")) v = "http://$v"
        return v
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun api(p: Playlist, action: String? = null) =
        "${p.server}/player_api.php?username=${enc(p.username)}&password=${enc(p.password)}" +
            (action?.let { "&action=$it" } ?: "")

    // ---------------------------------------------------------------- spare servers

    private val choosing = Mutex()
    @Volatile private var checkedUntil = 0L

    /** Something did not play: check the server again at the next load. */
    fun doubtServer() { checkedUntil = 0L }

    private fun answers(p: Playlist, server: String): Boolean = runCatching {
        val quick = Http.client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(api(p.copy(server = server))).header("User-Agent", AppConfig.userAgent()).build()
        quick.newCall(req).execute().use { it.isSuccessful && JSONObject(it.body?.string().orEmpty()).optJSONObject("user_info")?.optInt("auth") == 1 }
    }.getOrDefault(false)

    /** Before loading: when the subscription's server is down, moves to the first spare one that accepts the login. */
    suspend fun pickServer(ctx: Context) = withContext(Dispatchers.IO) {
        choosing.withLock {
            val idx = activeIndex(ctx)
            val p = all(ctx).getOrNull(idx)?.takeIf { it.isXtream && it.backups.isNotEmpty() } ?: return@withLock
            if (System.currentTimeMillis() < checkedUntil) return@withLock
            if (!answers(p, p.server)) {
                val up = coroutineScope { p.backups.map { s -> async { s.takeIf { answers(p, s) } } }.awaitAll() }.firstOrNull { it != null }
                if (up == null) { Log.w("Servers", "none of ${p.backups.size + 1} answers"); return@withLock }
                val list = all(ctx).toMutableList()
                if (list.getOrNull(idx) != p) return@withLock // the user changed it meanwhile
                list[idx] = p.copy(server = up, backups = p.backups - up + p.server)
                saveAll(ctx, list)
                LiveTvProvider.clearCache()
                Log.i("Servers", "moved to a spare server")
            }
            checkedUntil = System.currentTimeMillis() + 5 * 60_000
        }
    }

    /** The same stream on each server of the active subscription, the current one first. */
    fun mirrors(ctx: Context, url: String): List<String> {
        val p = active(ctx)?.takeIf { it.isXtream } ?: return listOf(url)
        val servers = listOf(p.server) + p.backups
        val from = servers.firstOrNull { url.startsWith("$it/") } ?: return listOf(url)
        return servers.map { it + url.removePrefix(from) }
    }

    /** Opens a session with a Stalker / MAG portal. */
    suspend fun loginStalker(name: String, portal: String, mac: String): Result<Playlist> = withContext(Dispatchers.IO) {
        runCatching {
            val m = StalkerProvider.mac(mac) ?: error("عنوان MAC لازم يكون مثل 00:1A:79:12:34:56")
            val p = Playlist("stalker", name.ifBlank { "الجود MAG" }, StalkerProvider.normalize(portal), m, status = "Active")
            p.copy(password = StalkerProvider(p).check()) // no password here: the place keeps the end date as the portal writes it
        }
    }

    /** Logs in to an Xtream server. Returns the saved-ready playlist, or an error message. */
    suspend fun loginXtream(name: String, server: String, user: String, pass: String, backups: List<String> = emptyList()): Result<Playlist> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = Playlist("xtream", name.ifBlank { "الجود A1" }, normalizeServer(server), user.trim(), pass.trim())
                    .let { p ->
                        // The first address may be the one that is down today.
                        if (backups.isEmpty() || answers(p, p.server)) p.copy(backups = backups - p.server)
                        else backups.firstOrNull { answers(p, it) }?.let { up -> p.copy(server = up, backups = backups - up + p.server) } ?: p.copy(backups = backups - p.server)
                    }
                val res = Http.getResponse(api(base))
                if (!res.isSuccessful) error("الخادم ردّ برمز ${res.code}")
                val info = JSONObject(res.text).optJSONObject("user_info") ?: error("الرد من الخادم غير صالح")
                if (info.optInt("auth", 0) != 1) error("اسم المستخدم أو كلمة المرور غير صحيحة")
                val status = info.optString("status")
                if (status.isNotBlank() && !status.equals("Active", true)) error("الاشتراك غير نشط ($status)")
                base.copy(expiry = info.optString("exp_date").toLongOrNull() ?: 0L, status = status.ifBlank { "Active" })
            }
        }

    /** Checks that an M3U link answers with a playlist. */
    suspend fun checkM3u(name: String, url: String): Result<Playlist> = withContext(Dispatchers.IO) {
        runCatching {
            val u = url.trim()
            if (!u.startsWith("http")) error("الرابط لازم يبدأ بـ http")
            val text = Http.get(u)
            if (!text.contains("#EXTINF")) error("الرابط لا يحتوي على قائمة قنوات M3U")
            Playlist("m3u", name.ifBlank { "قائمة M3U" }, url = u, status = "Active")
        }
    }

    /** Live channels of the active playlist, grouped by its own categories. */
    suspend fun liveCategories(ctx: Context): List<LiveCategory> = withContext(Dispatchers.IO) {
        cache?.let { return@withContext it }
        val p = active(ctx) ?: return@withContext emptyList()
        val cats = runCatching {
            when {
                p.isXtream -> xtreamLive(ctx, p)
                p.isStalker -> Repo.stalker(p).live()
                else -> m3uLive(p)
            }
        }.onFailure { Log.w("Live", "${p.type}: $it") }.getOrDefault(emptyList())
        if (cats.isNotEmpty()) cache = cats
        cats
    }

    private fun xtreamLive(ctx: Context, p: Playlist): List<LiveCategory> {
        val ext = if (UiPrefs.liveFormat(ctx) == 1) "ts" else "m3u8"
        val catNames = mutableMapOf<String, String>()
        JSONArray(Http.get(api(p, "get_live_categories"))).let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                catNames[o.optString("category_id")] = o.optString("category_name")
            }
        }
        val streams = JSONArray(Http.get(api(p, "get_live_streams")))
        val byCat = linkedMapOf<String, MutableList<MediaItem>>()
        for (i in 0 until streams.length()) {
            val o = streams.getJSONObject(i)
            val id = o.optString("stream_id")
            val catName = catNames[o.optString("category_id")] ?: "أخرى"
            val url = "${p.server}/live/${p.username}/${p.password}/$id.$ext"
            byCat.getOrPut(catName) { mutableListOf() }.add(channel(o.optString("name"), catName, url, o.optString("stream_icon"), p.name))
        }
        return byCat.map { (name, list) -> LiveCategory("pl:$name", name, list) }
    }

    private fun m3uLive(p: Playlist): List<LiveCategory> {
        val text = Http.get(p.url)
        val byCat = linkedMapOf<String, MutableList<MediaItem>>()
        var title = ""; var logo = ""; var group = ""
        for (line in text.lineSequence()) {
            val l = line.trim()
            if (l.startsWith("#EXTINF")) {
                title = l.substringAfterLast(",").trim()
                logo = Regex("""tvg-logo="([^"]*)"""").find(l)?.groupValues?.get(1).orEmpty()
                group = Regex("""group-title="([^"]*)"""").find(l)?.groupValues?.get(1).orEmpty().ifBlank { "أخرى" }
            } else if (l.startsWith("http") && title.isNotBlank()) {
                byCat.getOrPut(group) { mutableListOf() }.add(channel(title, group, l, logo, p.name))
                title = ""; logo = ""
            }
        }
        return byCat.map { (name, list) -> LiveCategory("pl:$name", name, list) }
    }

    private fun channel(title: String, cat: String, url: String, logo: String, source: String) = MediaItem(
        id = url.hashCode(), title = title, subtitle = " • بث مباشر", description = "بث مباشر",
        imageUrl = logo, backdropUrl = logo, type = ContentType.LIVE, category = cat, rating = 0.0,
        year = "LIVE", duration = "مباشر", streamUrl = url, pageUrl = url, source = source
    )
}
