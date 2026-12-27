package com.novatv.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novatv.app.data.ContentType
import com.novatv.app.data.FavoritesManager
import com.novatv.app.data.MediaItem
import com.novatv.app.data.WatchProgress
import com.novatv.app.data.source.ExtensionHome
import com.novatv.app.data.source.ExtensionSearch
import com.novatv.app.data.source.Cs3Provider
import com.novatv.app.data.source.PowerFreeProvider
import com.novatv.app.data.source.Repo
import com.novatv.app.data.source.within
import com.novatv.app.ui.adapters.CategoryAdapter
import com.novatv.app.ui.adapters.CategoryRow
import com.novatv.app.ui.adapters.VodAdapter
import com.novatv.app.util.ContentFilter
import com.novatv.app.util.TextNorm
import com.novatv.app.util.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Movies and Series pages: the same page with other titles. */
abstract class VodSectionActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(ThemeManager.wrapScale(newBase))
    }

    protected class Views(
        val root: View, val back: View, val toggle: View, val expanded: View, val search: EditText, val clear: View,
        val spacer: View, val sort: View, val sortText: TextView?, val grid: RecyclerView, val progress: View,
        val catList: RecyclerView, val catHeader: View, val catToggle: View, val catExpanded: View, val catSearch: EditText, val catClose: View
    )

    protected abstract fun inflate(): Views
    protected abstract val types: Set<ContentType>
    protected abstract val emptyMessage: String

    private lateinit var v: Views
    private lateinit var searchNav: VodSearchNav
    private lateinit var adapter: VodAdapter
    private lateinit var categories: CategoryAdapter

    private var grouped: Map<String, List<MediaItem>> = emptyMap()
    /** Every title once. New ones go to the end, so nothing moves while the user is looking. */
    private var all: List<MediaItem> = emptyList()
    private var currentList: List<MediaItem> = emptyList()
    private var selectedKey = "all"
    private var sortAlpha = false

    private var filterJob: Job? = null
    private var onlineJob: Job? = null
    /** What the websites answered for the words typed. */
    private var online: List<MediaItem> = emptyList()
    private var loading = true
    private var asking = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
        v = inflate()
        setContentView(v.root)
        intent.getStringExtra("filterSource")?.takeIf { it.isNotBlank() }?.let { selectedKey = it }

        adapter = VodAdapter(emptyList()) { item ->
            // From "Continue watching" the details page asks: resume or start again.
            startActivity(Intent(this, DetailsActivity::class.java).putExtra("item", item).putExtra("resume", selectedKey == "cw"))
        }
        v.grid.layoutManager = GridLayoutManager(this, if (resources.configuration.screenWidthDp >= 750) 5 else 4)
        v.grid.setHasFixedSize(true)
        v.grid.setItemViewCacheSize(10)
        v.grid.adapter = adapter

        categories = CategoryAdapter(emptyList()) { row -> selectCategory(row.id) }
        v.catList.layoutManager = LinearLayoutManager(this)
        v.catList.setHasFixedSize(true)
        v.catList.adapter = categories

        setupHeader()
        load()
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        (::searchNav.isInitialized && searchNav.onKey(event)) || super.dispatchKeyEvent(event)

    private fun setupHeader() {
        searchNav = VodSearchNav(this, v.back, v.toggle, v.expanded, v.search, v.clear, v.spacer, v.sort, v.grid).also { it.setup() }
        v.catToggle.setOnClickListener {
            v.catHeader.visibility = View.GONE
            v.catExpanded.visibility = View.VISIBLE
            v.catSearch.requestFocus()
        }
        v.catClose.setOnClickListener {
            v.catSearch.setText("")
            v.catExpanded.visibility = View.GONE
            v.catHeader.visibility = View.VISIBLE
        }
        v.catSearch.doAfterTextChanged { renderCategories() }
        v.search.doAfterTextChanged { onQueryChanged() }
        v.sort.setOnClickListener {
            sortAlpha = !sortAlpha
            v.sortText?.text = if (sortAlpha) "ترتيب أبجدي" else "بحسب ما تم اضافته"
            show()
        }
    }

    /** Coming back from a details page: favorites may have changed. */
    override fun onResume() {
        super.onResume()
        if (loading) return
        renderCategories()
        if (selectedKey == "fav" || selectedKey == "cw") selectCategory(selectedKey)
    }

    // ---------------------------------------------------------------- titles

    @OptIn(FlowPreview::class)
    private fun load() {
        showProgress()
        lifecycleScope.launch {
            update()
            loading = false
            showProgress()
            if (grouped.isEmpty()) Toast.makeText(this@VodSectionActivity, emptyMessage, Toast.LENGTH_LONG).show()
            // Sources that answer later are added to the open page.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ExtensionHome.arrived.sample(3_000).collect { update() }
            }
        }
    }

    private suspend fun update() {
        val now = runCatching { Repo.titles(types) }.getOrDefault(emptyMap())
        if (now.isEmpty()) { if (loading) { renderCategories(); selectCategory(selectedKey) }; return }
        val before = all
        val merged = withContext(Dispatchers.Default) {
            val fresh = LinkedHashMap<String, MediaItem>()
            now.values.forEach { list -> list.forEach { fresh.putIfAbsent(Repo.keyOf(it), it) } }
            val kept = before.filter { fresh.remove(Repo.keyOf(it)) != null }
            kept + fresh.values
        }
        val same = now == grouped
        grouped = now
        all = merged
        if (same && !loading) return
        android.util.Log.i("Section", "${javaClass.simpleName}: ${all.size} titles")
        renderCategories()
        if (selectedKey != "fav" && selectedKey != "cw" || loading) selectCategory(selectedKey)
    }

    private fun favorites() = FavoritesManager.getAll(this).filter { it.type in types }

    /** Started but not finished; the latest first. */
    private fun continueList() = WatchProgress.list(this, types).map { it.show }

    private fun renderCategories() {
        val q = v.catSearch.text?.toString().orEmpty().trim()
        val rows = buildList {
            add(CategoryRow("all", "الكل (جميع المصادر)", all.size))
            add(CategoryRow("fav", "المفضلة", favorites().size))
            add(CategoryRow("cw", "أكمل المشاهدة", continueList().size))
            // sources (free content) or the subscription's own categories
            grouped.forEach { (key, list) -> if (list.isNotEmpty()) add(CategoryRow(key, key, list.size)) }
        }.filter { q.isBlank() || TextNorm.matches(it.title, q) }
        categories.submit(rows, selectedKey)
    }

    private fun selectCategory(key: String) {
        selectedKey = key
        currentList = when (key) {
            "all" -> all
            "fav" -> favorites()
            "cw" -> continueList()
            else -> grouped[key].orEmpty()
        }
        show()
    }

    // ---------------------------------------------------------------- search

    private fun query() = v.search.text?.toString().orEmpty().trim()

    /** The titles of the page first, then what the websites themselves find: they have far more than their front page shows. */
    private fun onQueryChanged() {
        onlineJob?.cancel()
        online = emptyList()
        asking = 0
        showProgress()
        show()
        val q = query()
        if (q.length < 2) return
        onlineJob = lifecycleScope.launch {
            delay(500)
            val (extensions, sites) = Repo.providers.filter { it !== PowerFreeProvider }.partition { it is Cs3Provider }
            asking = extensions.size + sites.size
            showProgress()
            sites.forEach { p -> launch { found(q, within(15_000) { p.search(q) }.orEmpty()) } }
            ExtensionSearch.ordered(extensions).forEach { p -> launch { found(q, ExtensionSearch.ask(p, q)) } }
        }
    }

    private suspend fun found(q: String, items: List<MediaItem>) {
        val good = withContext(Dispatchers.Default) {
            ContentFilter.apply(items.filter { it.type in types && TextNorm.matches(it.title, q) })
        }
        asking--
        if (good.isNotEmpty()) { online = online + good; show() }
        if (asking == 0) {
            showProgress()
            filterJob?.join()
            if (adapter.itemCount == 0) Toast.makeText(this, "لا توجد نتائج لـ: $q", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showProgress() { v.progress.visibility = if (loading || asking > 0) View.VISIBLE else View.GONE }

    /** Fills the grid. Thousands of titles are searched and sorted away from the screen's own thread. */
    private fun show() {
        filterJob?.cancel()
        val q = query()
        val base = currentList
        val extra = online
        val sorted = sortAlpha
        if (q.isEmpty() && !sorted) { adapter.submit(base); return }
        filterJob = lifecycleScope.launch {
            val list = withContext(Dispatchers.Default) {
                val hits = if (q.isEmpty()) base
                else (base.filter { TextNorm.matches(it.title, q) } + extra).distinctBy { Repo.keyOf(it) }
                if (sorted) hits.sortedBy { it.title } else hits
            }
            adapter.submit(list)
            if (q.isNotEmpty()) android.util.Log.i("Section", "search: ${list.size - extra.size.coerceAtMost(list.size)} on the page, ${list.size} in all")
        }
    }
}
