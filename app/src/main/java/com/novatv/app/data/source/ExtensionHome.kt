package com.novatv.app.data.source

import android.util.Log
import com.novatv.app.NovaApp
import com.novatv.app.data.ContentType
import com.novatv.app.data.HomeSection
import com.novatv.app.data.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal val detached = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * Runs [block] and gives up after [ms], even when it holds its thread: extensions are written by others,
 * and a plain time limit has no effect on code that never pauses. Null when it failed or was too slow.
 */
suspend fun <T> within(ms: Long, block: suspend () -> T): T? {
    val work = detached.async { runCatching { block() } }
    try {
        return withTimeoutOrNull(ms) { work.await() }?.getOrNull()
    } finally {
        work.cancel()
    }
}

/**
 * Home rows of the extensions. A repo can bring a hundred of them, so nobody waits for all: each one's rows
 * are kept as they arrive, and [arrived] tells the open screen that there is more to show.
 */
object ExtensionHome {
    private const val FRESH_MS = 30 * 60_000L
    private const val LIMIT_MS = 60_000L
    private const val RETRY_MS = 3 * 60_000L
    private const val KEEP_MS = 14 * 24 * 3_600_000L

    /** Threads of their own: a slow extension must never hold up the app's own work. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val threads = Dispatchers.IO.limitedParallelism(48)

    private class Rows(val at: Long, val sections: List<HomeSection>)

    private val rows = ConcurrentHashMap<String, Rows>()
    private val loading = ConcurrentHashMap<String, Job>()
    private val limit = Semaphore(12)

    private val _arrived = MutableStateFlow(0)
    val arrived: StateFlow<Int> = _arrived

    /** What is here now, one row of each source first, so the top of the page is not all from one site. */
    fun sections(): List<HomeSection> {
        val lists = Cs3Extensions.providers.mapNotNull { rows[it.name]?.sections }.filter { it.isNotEmpty() }
        return (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }

    /** Sources that have not answered yet. */
    val waiting: Int get() = loading.values.count { it.isActive }

    /** True when the source was asked and gave nothing. */
    fun isEmpty(source: String) = rows[source]?.sections?.isEmpty() == true

    fun forget() {
        rows.clear()
        detached.launch(Dispatchers.IO) { folder.listFiles()?.forEach { it.delete() } }
    }

    // ---------------------------------------------------------------- kept on the device

    private val folder by lazy { File(NovaApp.instance.filesDir, "extension_rows").apply { mkdirs() } }
    private fun fileOf(source: String) = File(folder, Integer.toHexString(source.hashCode()) + ".json")

    /** The rows of the last time, so the whole list is there when the app opens instead of growing bit by bit. */
    private fun restore(sources: List<ContentProvider>) {
        var any = false
        for (p in sources) {
            if (rows.containsKey(p.name)) continue
            val file = fileOf(p.name)
            val age = System.currentTimeMillis() - file.lastModified()
            if (!file.exists() || age > KEEP_MS) continue
            val saved = runCatching { decode(p.name, file.readText()) }.getOrNull().orEmpty()
            if (saved.isNotEmpty() && rows.putIfAbsent(p.name, Rows(file.lastModified(), saved)) == null) any = true
        }
        if (any) {
            Log.i("Home", "from the last time: ${sources.sumOf { rows[it.name]?.sections.orEmpty().sumOf { s -> s.items.size } }} titles")
            _arrived.update { it + 1 }
        }
    }

    private fun save(source: String, sections: List<HomeSection>) {
        runCatching {
            val temp = File(folder, fileOf(source).name + ".tmp")
            temp.writeText(encode(source, sections))
            temp.renameTo(fileOf(source))
        }
    }

    private fun encode(source: String, sections: List<HomeSection>) = JSONObject().put("source", source).put("rows", JSONArray().apply {
        sections.forEach { s ->
            put(JSONObject().put("t", s.title).put("i", JSONArray().apply {
                s.items.forEach { put(JSONArray().put(it.title).put(it.pageUrl).put(it.imageUrl).put(it.type.name)) }
            }))
        }
    }).toString()

    private fun decode(source: String, text: String): List<HomeSection> {
        val root = JSONObject(text)
        if (root.optString("source") != source) return emptyList()
        val list = root.getJSONArray("rows")
        return (0 until list.length()).map { list.getJSONObject(it) }.map { row ->
            val title = row.getString("t")
            val items = row.getJSONArray("i")
            HomeSection(title, (0 until items.length()).map { items.getJSONArray(it) }.map { a ->
                val type = ContentType.valueOf(a.getString(3))
                MediaItem(
                    id = a.getString(1).hashCode(), title = a.getString(0), subtitle = "", description = "",
                    imageUrl = a.getString(2), backdropUrl = a.getString(2), type = type, category = title,
                    rating = 0.0, year = "", duration = if (type == ContentType.LIVE) "مباشر" else "",
                    pageUrl = a.getString(1), source = source
                )
            })
        }
    }

    /** Asks the sources whose rows are missing or old (all when [force]) and waits at most [waitMs] for them. */
    suspend fun load(force: Boolean, waitMs: Long) {
        val jobs = start(force)
        if (jobs.isNotEmpty() && waitMs > 0) withTimeoutOrNull(waitMs) { jobs.joinAll() }
    }

    fun start(force: Boolean = false): List<Job> {
        val all = Cs3Extensions.providers
        restore(all)
        val now = System.currentTimeMillis()
        return all.filter { force || now - (rows[it.name]?.at ?: 0) > FRESH_MS }.map { p ->
            loading.compute(p.name) { _, old -> old?.takeIf { it.isActive } ?: detached.launch { limit.withPermit { ask(p) } } }!!
        }
    }

    private suspend fun ask(p: ContentProvider) {
        val from = System.currentTimeMillis()
        val found = within(LIMIT_MS) { p.getHomeSections() }
        Log.i("Home", "${p.name}: ${found?.let { "${it.size} rows" } ?: "too slow or failed"}, ${System.currentTimeMillis() - from} ms")
        // A failed refresh keeps the rows that are already shown.
        // It is asked again soon: turning the VPN on or off changes which sites answer.
        val now = System.currentTimeMillis()
        if (found.isNullOrEmpty()) {
            rows[p.name] = Rows(now - FRESH_MS + RETRY_MS, rows[p.name]?.sections.orEmpty())
            return
        }
        rows[p.name] = Rows(now, found)
        save(p.name, found)
        _arrived.update { it + 1 }
    }
}

/** Search in the extensions: the ones that answered quickly before are asked first. */
object ExtensionSearch {
    private const val LIMIT_MS = 20_000L
    private val speed = ConcurrentHashMap<String, Long>()
    private val limit = Semaphore(12)

    fun ordered(all: List<ContentProvider>) = all.sortedBy { speed[it.name] ?: 2_000L }

    suspend fun ask(p: ContentProvider, query: String) = limit.withPermit {
        val from = System.currentTimeMillis()
        val found = within(LIMIT_MS) { p.search(query) }
        speed[p.name] = if (found == null) LIMIT_MS else System.currentTimeMillis() - from
        found.orEmpty()
    }
}
