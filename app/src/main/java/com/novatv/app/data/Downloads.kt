package com.novatv.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.media3.common.MediaItem as ExoItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.scheduler.Requirements
import com.novatv.app.data.source.Http
import com.novatv.app.data.source.Repo
import com.novatv.app.util.Streams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Movies and episodes kept on the device, to watch without internet. */
object Downloads {
    /** A link of the player that means "the downloaded title with this id". */
    const val SCHEME = "download:"

    private lateinit var app: Context
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun init(ctx: Context) { app = ctx.applicationContext }

    private val dir: File by lazy { File(app.getExternalFilesDir(null) ?: app.filesDir, "downloads") }
    private val subsDir: File get() = File(app.filesDir, "download_subs")
    private val db by lazy { StandaloneDatabaseProvider(app) }
    private val cache by lazy { SimpleCache(dir, NoOpCacheEvictor(), db) }

    private fun writing(src: StreamSource) = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(Streams.http(src))

    private val threads = Executors.newFixedThreadPool(6)

    /** Every site wants its own headers: each download opens its links with those it was found with. */
    private val downloaders = DownloaderFactory { request ->
        DefaultDownloaderFactory(writing(Info.of(request).source()), threads).createDownloader(request)
    }

    val manager: DownloadManager by lazy {
        DownloadManager(app, DefaultDownloadIndex(db), downloaders).apply {
            maxParallelDownloads = 2
            minRetryCount = 5
            requirements = network()
            addListener(object : DownloadManager.Listener {
                override fun onDownloadChanged(m: DownloadManager, d: Download, e: Exception?) {
                    Log.i("Offline", "${Info.of(d.request).title}: state ${d.state}, ${d.bytesDownloaded} bytes" + if (e != null) ", $e" else "")
                }
                override fun onDownloadRemoved(m: DownloadManager, d: Download) {
                    subsDir.listFiles()?.filter { it.name.startsWith("${d.request.id}-") }?.forEach { it.delete() }
                }
            })
        }
    }

    private fun network() = Requirements(if (UiPrefs.downloadNet(app) == 1) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

    /** Settings > download network. */
    fun networkChanged() { manager.requirements = network() }

    fun waitsForWifi(): Boolean {
        if (UiPrefs.downloadNet(app) != 1) return false
        val cm = app.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
    }

    /** What the list shows, saved inside the download itself. */
    data class Info(
        val title: String, val url: String, val referer: String, val headers: Map<String, String>, val hls: Boolean, val dash: Boolean,
        val show: MediaItem, val episode: Boolean, val page: String, val subs: List<SubtitleSource>
    ) {
        fun source() = StreamSource(url, title, referer, headers, hls, emptyList(), dash)

        fun bytes(): ByteArray = JSONObject().apply {
            put("title", title); put("url", url); put("referer", referer); put("headers", JSONObject(headers)); put("hls", hls); put("dash", dash)
            put("episode", episode); put("page", page)
            put("subs", JSONArray(subs.map { JSONObject().put("url", it.url).put("label", it.label) }))
            put("show", JSONObject().apply {
                put("id", show.id); put("title", show.title); put("imageUrl", show.imageUrl); put("backdropUrl", show.backdropUrl)
                put("type", show.type.name); put("category", show.category); put("rating", show.rating); put("year", show.year)
                put("streamUrl", show.streamUrl); put("pageUrl", show.pageUrl); put("source", show.source)
            })
        }.toString().toByteArray()

        companion object {
            fun of(r: DownloadRequest): Info {
                val o = JSONObject(String(r.data))
                val s = o.getJSONObject("show")
                val h = o.getJSONObject("headers")
                val subs = o.getJSONArray("subs")
                return Info(
                    o.getString("title"), o.getString("url"), o.getString("referer"), h.keys().asSequence().associateWith { h.getString(it) },
                    o.getBoolean("hls"), o.getBoolean("dash"),
                    MediaItem(
                        id = s.getInt("id"), title = s.getString("title"), subtitle = "", description = "", imageUrl = s.getString("imageUrl"),
                        backdropUrl = s.getString("backdropUrl"), type = runCatching { ContentType.valueOf(s.getString("type")) }.getOrDefault(ContentType.MOVIE),
                        category = s.getString("category"), rating = s.optDouble("rating", 0.0), year = s.getString("year"), duration = "",
                        streamUrl = s.getString("streamUrl"), pageUrl = s.getString("pageUrl"), source = s.getString("source")
                    ),
                    o.getBoolean("episode"), o.getString("page"),
                    (0 until subs.length()).map { subs.getJSONObject(it).let { x -> SubtitleSource(x.getString("url"), x.getString("label")) } }
                )
            }
        }
    }

    private fun idOf(m: MediaItem) = "d" + java.security.MessageDigest.getInstance("MD5")
        .digest(m.pageUrl.ifBlank { m.streamUrl }.ifBlank { "${m.source}:${m.title}" }.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Newest first. */
    suspend fun list(): List<Download> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Download>()
        manager.downloadIndex.getDownloads().use { while (it.moveToNext()) out.add(it.download) }
        // The index is written now and then; the running ones are known better by the manager.
        val live = withContext(Dispatchers.Main) { manager.currentDownloads }.associateBy { it.request.id }
        out.map { live[it.request.id] ?: it }.sortedByDescending { it.startTimeMs }
    }

    suspend fun find(m: MediaItem): Download? = withContext(Dispatchers.IO) { manager.downloadIndex.getDownload(idOf(m)) }

    fun freeBytes(): Long = (app.getExternalFilesDir(null) ?: app.filesDir).usableSpace

    fun remove(id: String) = DownloadService.sendRemoveDownload(app, DownloadsService::class.java, id, false)
    fun pause(id: String) = DownloadService.sendSetStopReason(app, DownloadsService::class.java, id, PAUSED, false)
    fun resume(id: String) = DownloadService.sendSetStopReason(app, DownloadsService::class.java, id, Download.STOP_REASON_NONE, false)
    const val PAUSED = 1

    /** Carries on with what was not finished when the app was closed. */
    fun carryOn() {
        main.launch {
            val open = withContext(Dispatchers.IO) {
                runCatching { list().any { it.state == Download.STATE_QUEUED || it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_RESTARTING } }.getOrDefault(false)
            }
            if (open) runCatching { DownloadService.start(app, DownloadsService::class.java) }
        }
    }

    /** One after the other: finding the links of a whole season at once would be refused by many sites. */
    private val finding = Mutex()

    /**
     * Downloads each title: finds its links if [links] does not have them, and picks the best quality the device can show.
     * [show] is the movie or series they belong to.
     */
    fun add(show: MediaItem, items: List<MediaItem>, episode: Boolean, links: List<StreamSource>? = null) {
        val keep = show.copy(episodes = emptyList(), streams = emptyList(), description = "", subtitle = "")
        main.launch {
            finding.withLock {
                var ok = 0
                for (m in items) {
                    val id = idOf(m)
                    val old = find(m)
                    if (old != null && old.state != Download.STATE_FAILED) { ok++; continue }
                    val found = links ?: runCatching { Repo.loadStreamLinks(m) }.getOrDefault(emptyList()).filter { it.url.isNotBlank() }
                    // The first link that answers.
                    val request = found.take(5).firstNotNullOfOrNull { src ->
                        try { request(id, m, src, keep, episode) } catch (e: Exception) { Log.w("Offline", "${m.title}: ${src.label}: $e"); null }
                    }
                    if (request == null) { say("تعذر تنزيل: ${m.title}"); continue }
                    ok++
                    Log.i("Offline", "added ${m.title}")
                    // Foreground is not allowed once the app is in the background: the download then waits for the next start.
                    runCatching { DownloadService.sendAddDownload(app, DownloadsService::class.java, request, false) }
                        .onFailure { manager.addDownload(request) }
                }
                if (items.size > 1) say("أضيف $ok من ${items.size} للتنزيلات")
            }
        }
    }

    fun retry(d: Download) {
        val i = Info.of(d.request)
        if (i.episode) add(i.show, listOf(i.show.copy(title = i.title, pageUrl = i.page, streamUrl = "")), true)
        else add(i.show, listOf(i.show), false)
    }

    private fun say(s: String) = Toast.makeText(app, s, Toast.LENGTH_LONG).show()

    private suspend fun request(id: String, m: MediaItem, src: StreamSource, show: MediaItem, episode: Boolean): DownloadRequest {
        val subs = withContext(Dispatchers.IO) { saveSubtitles(id, src.subtitles) }
        val info = Info(m.title, src.url, src.referer, src.headers, src.isHls, src.isDash, show, episode, m.pageUrl, subs)
        val item = ExoItem.Builder().setUri(Uri.parse(src.url)).setMimeType(Streams.mimeOf(src))
            // A new link of the same file carries on where the old one stopped.
            .apply { if (!src.isHls && !src.isDash) setCustomCacheKey(id) }
            .build()
        val helper = DownloadHelper.forMediaItem(app, item, Streams.renderers(app), Streams.http(src))
        return suspendCancellableCoroutine { c ->
            c.invokeOnCancellation { helper.release() }
            helper.prepare(object : DownloadHelper.Callback {
                override fun onPrepared(h: DownloadHelper) {
                    val r = runCatching { h.getDownloadRequest(id, info.bytes()) }
                    h.release()
                    if (c.isActive) r.fold({ c.resume(it) }, { c.resumeWithException(it) })
                }
                override fun onPrepareError(h: DownloadHelper, e: IOException) {
                    h.release()
                    if (c.isActive) c.resumeWithException(e)
                }
            })
        }
    }

    private fun saveSubtitles(id: String, subs: List<SubtitleSource>): List<SubtitleSource> = subs.take(6).mapIndexedNotNull { n, s ->
        runCatching {
            val r = Http.getResponse(s.url)
            if (!r.isSuccessful || !r.text.contains("-->")) return@runCatching null
            val f = File(subsDir.apply { mkdirs() }, "$id-$n." + if (r.text.trimStart('\uFEFF').startsWith("WEBVTT")) "vtt" else "srt")
            f.writeText(r.text)
            SubtitleSource(Uri.fromFile(f).toString(), s.label)
        }.getOrNull()
    }

    /** For the player: reads only from the device. Subtitles are plain files next to it. */
    fun offline(): CacheDataSource.Factory = CacheDataSource.Factory().setCache(cache)
        .setCacheWriteDataSinkFactory(null)
        .setUpstreamDataSourceFactory(FileDataSource.Factory())

    fun playable(id: String, withSubtitles: Boolean): ExoItem? {
        val d = manager.downloadIndex.getDownload(id)?.takeIf { it.state == Download.STATE_COMPLETED } ?: return null
        return d.request.toMediaItem().buildUpon()
            .setSubtitleConfigurations(if (withSubtitles) Info.of(d.request).subs.map { Streams.subtitle(it.url, it.label) } else emptyList())
            .build()
    }
}
