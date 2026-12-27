package com.novatv.app.data.source

import android.util.Log
import com.novatv.app.data.HomeSection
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
import java.util.concurrent.ConcurrentHashMap

private val detached = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
    private const val LIMIT_MS = 12_000L

    /** Threads of their own: a slow extension must never hold up the app's own work. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val threads = Dispatchers.IO.limitedParallelism(24)

    private class Rows(val at: Long, val sections: List<HomeSection>)

    private val rows = ConcurrentHashMap<String, Rows>()
    private val loading = ConcurrentHashMap<String, Job>()
    private val limit = Semaphore(8)

    private val _arrived = MutableStateFlow(0)
    val arrived: StateFlow<Int> = _arrived

    /** What is here now, one row of each source first, so the top of the page is not all from one site. */
    fun sections(): List<HomeSection> {
        val lists = Cs3Extensions.providers.mapNotNull { rows[it.name]?.sections }.filter { it.isNotEmpty() }
        return (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }

    fun forget() = rows.clear()

    /** Asks the sources whose rows are missing or old (all when [force]) and waits at most [waitMs] for them. */
    suspend fun load(force: Boolean, waitMs: Long) {
        val jobs = start(force)
        if (jobs.isNotEmpty() && waitMs > 0) withTimeoutOrNull(waitMs) { jobs.joinAll() }
    }

    fun start(force: Boolean = false): List<Job> {
        val now = System.currentTimeMillis()
        return Cs3Extensions.providers.filter { force || now - (rows[it.name]?.at ?: 0) > FRESH_MS }.map { p ->
            loading.compute(p.name) { _, old -> old?.takeIf { it.isActive } ?: detached.launch { limit.withPermit { ask(p) } } }!!
        }
    }

    private suspend fun ask(p: ContentProvider) {
        val from = System.currentTimeMillis()
        val found = within(LIMIT_MS) { p.getHomeSections() }
        Log.i("Home", "${p.name}: ${found?.let { "${it.size} rows" } ?: "too slow or failed"}, ${System.currentTimeMillis() - from} ms")
        // A failed refresh keeps the rows that are already shown.
        rows[p.name] = Rows(System.currentTimeMillis(), found?.ifEmpty { null } ?: rows[p.name]?.sections.orEmpty())
        if (!found.isNullOrEmpty()) _arrived.update { it + 1 }
    }
}

/** Search in the extensions: the ones that answered quickly before are asked first. */
object ExtensionSearch {
    private const val LIMIT_MS = 8_000L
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
