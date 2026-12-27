package com.novatv.app.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.novatv.app.R
import com.novatv.app.data.ContentType
import com.novatv.app.data.MediaItem
import com.novatv.app.data.source.Cs3Provider
import com.novatv.app.data.source.ExtensionSearch
import com.novatv.app.data.source.LiveTvProvider
import com.novatv.app.data.source.PowerFreeProvider
import com.novatv.app.data.source.Repo
import com.novatv.app.data.source.within
import com.novatv.app.databinding.ActivityUnifiedSearchBinding
import com.novatv.app.ui.adapters.SearchResultAdapter
import com.novatv.app.util.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Unified search. Live channels show at once (they are local), then each site's results are
 * added as soon as that site answers, so one slow site never blocks the rest.
 */
class SearchActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.novatv.app.util.ThemeManager.wrapScale(newBase))
    }

    private lateinit var binding: ActivityUnifiedSearchBinding
    private lateinit var adapter: SearchResultAdapter
    private var searchJob: Job? = null

    private enum class Filter { ALL, LIVE, MOVIES, SERIES }

    private var filter = Filter.ALL
    private val results = mutableListOf<MediaItem>()
    private val resultsLock = Mutex()
    private var pending = 0
    private var presetItems: List<MediaItem>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityUnifiedSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = SearchResultAdapter { item -> open(item) }
        // cards are about 120dp wide on every screen, so text never gets squeezed
        val columns = (resources.configuration.screenWidthDp / 125).coerceIn(3, 8)
        binding.rvSearchResults.layoutManager = GridLayoutManager(this, columns)
        binding.rvSearchResults.adapter = adapter

        binding.btnSearchBack.setOnClickListener { finish() }
        binding.btnClearSearch.setOnClickListener { binding.etUnifiedSearch.setText("") }

        mapOf(
            binding.tabAll to Filter.ALL,
            binding.tabChannels to Filter.LIVE,
            binding.tabMovies to Filter.MOVIES,
            binding.tabSeries to Filter.SERIES
        ).forEach { (tab, f) -> tab.setOnClickListener { filter = f; render() } }

        @Suppress("DEPRECATION")
        val preset = intent.getParcelableArrayListExtra<MediaItem>("section_items")
        if (!preset.isNullOrEmpty()) {
            presetItems = preset
            results.addAll(preset)
            binding.etUnifiedSearch.setText(intent.getStringExtra("section_title").orEmpty())
        }
        render()

        binding.etUnifiedSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = onQueryChanged(s?.toString().orEmpty().trim())
        })
        binding.etUnifiedSearch.requestFocus()
    }

    private fun open(item: MediaItem) {
        val sec = when (item.type) {
            ContentType.SERIES -> com.novatv.app.util.ParentalLock.Section.SERIES
            ContentType.LIVE, ContentType.SPORT -> com.novatv.app.util.ParentalLock.Section.LIVE
            else -> com.novatv.app.util.ParentalLock.Section.MOVIES
        }
        com.novatv.app.util.ParentalLock.require(this, sec) { openUnlocked(item) }
    }

    private fun openUnlocked(item: MediaItem) {
        if (item.type == ContentType.LIVE && item.streamUrl.isNotBlank()) {
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("title", item.title)
                    .putExtra("streamUrl", item.streamUrl)
                    .putParcelableArrayListExtra("streams", ArrayList(item.streams))
            )
        } else {
            startActivity(Intent(this, DetailsActivity::class.java).putExtra("item", item))
        }
    }

    private fun onQueryChanged(q: String) {
        binding.btnClearSearch.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
        searchJob?.cancel()
        results.clear()
        pending = 0
        if (q.isEmpty()) {
            presetItems?.let { results.addAll(it) }
            render()
            return
        }
        pending = 1
        render()
        searchJob = lifecycleScope.launch {
            val typed = System.currentTimeMillis()
            delay(120) // letters typed quickly after each other count as one search
            // 1) what the app already has: shown at once, from the first letter
            val (extensions, own) = Repo.providers.partition { it is Cs3Provider }
            val (local, sites) = own.partition { it === PowerFreeProvider }
            add(matching(q, runCatching { withContext(Dispatchers.IO) { LiveTvProvider.search(q) } }.getOrDefault(emptyList()) +
                local.flatMap { p -> runCatching { p.search(q) }.getOrDefault(emptyList()) }))
            android.util.Log.i("Search", "on the device: ${results.size} results after ${System.currentTimeMillis() - typed} ms")
            pending = 0
            if (q.length < 2) { render(); return@launch }
            // 2) the websites, once the user has stopped typing; each adds its results when it answers
            pending = sites.size + extensions.size
            render()
            delay(if (extensions.isEmpty()) 230 else 500)
            sites.forEach { p -> launch { found(q, within(15_000) { p.search(q) }.orEmpty()) } }
            ExtensionSearch.ordered(extensions).forEach { p -> launch { found(q, ExtensionSearch.ask(p, q)) } }
        }
    }

    private suspend fun found(q: String, items: List<MediaItem>) {
        val good = matching(q, items)
        pending--
        add(good)
    }

    /** Sites return loose matches; keep only titles that really contain the words typed. */
    private suspend fun matching(q: String, items: List<MediaItem>) = withContext(Dispatchers.Default) {
        com.novatv.app.util.ContentFilter.apply(items.filter { com.novatv.app.util.TextNorm.matches(it.title, q) })
    }

    private suspend fun add(items: List<MediaItem>) {
        resultsLock.withLock {
            val seen = results.map { key(it) }.toHashSet()
            items.forEach { if (seen.add(key(it))) results.add(it) }
        }
        render()
    }

    private fun key(m: MediaItem) = m.pageUrl.ifBlank { m.streamUrl }.ifBlank { "${m.source}:${m.title}" }

    private fun render() {
        val shown = results.filter {
            when (filter) {
                Filter.ALL -> true
                Filter.LIVE -> it.type == ContentType.LIVE
                Filter.MOVIES -> it.type == ContentType.MOVIE || it.type == ContentType.KIDS
                Filter.SERIES -> it.type == ContentType.SERIES
            }
        }
        adapter.submitList(shown)
        binding.tvSearchCount.text = "${shown.size} نتيجة" + if (pending > 1) " • باقي $pending مصدر" else ""

        listOf(
            binding.tabAll to Filter.ALL, binding.tabChannels to Filter.LIVE,
            binding.tabMovies to Filter.MOVIES, binding.tabSeries to Filter.SERIES
        ).forEach { (tab, f) -> styleTab(tab, f == filter) }

        val q = binding.etUnifiedSearch.text?.toString().orEmpty().trim()
        val loading = pending > 0
        binding.pbSearchLoading.visibility = if (loading) View.VISIBLE else View.GONE
        when {
            shown.isNotEmpty() -> binding.layoutSearchEmpty.visibility = View.GONE
            q.isEmpty() && presetItems == null -> {
                binding.layoutSearchEmpty.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "ابحث عن قناة أو فيلم أو مسلسل"
                binding.tvEmptySubtitle.text = "النتائج بتطلع من أول حرف"
            }
            loading -> {
                binding.layoutSearchEmpty.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "جاري البحث..."
                binding.tvEmptySubtitle.text = ""
            }
            else -> {
                binding.layoutSearchEmpty.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "لا توجد نتائج"
                binding.tvEmptySubtitle.text = "لم نجد نتائج لـ: $q"
            }
        }
    }

    private fun styleTab(tab: TextView, active: Boolean) {
        tab.isSelected = active
        tab.setTextColor(if (active) Color.WHITE else Color.parseColor("#FF94A3B8"))
        tab.setBackgroundResource(if (active) R.drawable.bg_aj_category else R.drawable.bg_pill_button)
    }
}
