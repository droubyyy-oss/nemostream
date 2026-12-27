package com.novatv.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.novatv.app.R
import com.novatv.app.data.PowerFreeLinks
import com.novatv.app.data.source.Cs3Extensions
import com.novatv.app.data.source.LiveTvProvider
import com.novatv.app.data.source.PowerFreeProvider
import com.novatv.app.data.source.Repo
import com.novatv.app.databinding.ActivitySettingsBinding
import com.novatv.app.ui.adapters.SettingRow
import com.novatv.app.ui.adapters.SettingsAdapter
import com.novatv.app.util.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Same look as Settings. Without a link: the repos. With one: the extensions of that repo.
 * Extensions install by themselves; one the user deletes or switches off stays so until it is started again here.
 */
class ReposActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ThemeManager.wrapScale(newBase))
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var adapter: SettingsAdapter
    private var rows: List<SettingRow> = emptyList()
    @Volatile private var states: Map<String, Cs3Extensions.Info> = emptyMap()
    private val link: String? by lazy { intent.getStringExtra(LINK) }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBackSettings.setOnClickListener { finish() }
        binding.tvDeviceInfo.visibility = View.GONE
        binding.tvSettingsTitle.text = link?.let { Cs3Extensions.repoName(it) } ?: "المستودعات (Repositories)"
        binding.tvSettingsSubtitle.text =
            if (link == null) "اختر مستودعًا لعرض إضافاته، أو أضف رابطك الخاص"
            else "تتثبت الإضافات تلقائيًا • اضغط على أي إضافة لتعطيلها أو تفعيلها أو حذفها"
        adapter = SettingsAdapter(emptyList()) { onRowClicked(it) }
        binding.rvSettings.layoutManager = GridLayoutManager(this, 2)
        binding.rvSettings.adapter = adapter
        startExtensions()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Extensions arrive in the background: follow them while the screen is open.
                while (true) { refresh(); delay(1_500) }
            }
        }
    }

    /** Reads the links, which also installs what is missing; needed when another playlist is active. */
    private fun startExtensions() {
        PowerFreeProvider.retryUnanswered()
        lifecycleScope.launch { runCatching { PowerFreeProvider.items() } }
    }

    private suspend fun refresh() {
        val current = link
        val fresh = withContext(Dispatchers.IO) { if (current == null) repoRows() else extensionRows(current) }
        // Redrawing takes the focus away from the remote control: only when something changed.
        if (fresh == rows) return
        rows = fresh
        adapter.submit(fresh)
    }

    private fun repoRows(): List<SettingRow> {
        val added = PowerFreeLinks.added(this)
        return listOf(
            SettingRow(ADD, "إضافة Repository جديد", "الصق رابط repo.json أو catalog.json أو M3U",
                R.drawable.ic_customize, "جديد +", true)
        ) + PowerFreeLinks.all(this).map { url ->
            val on = PowerFreeLinks.isEnabled(this, url)
            val name = Cs3Extensions.repoName(url)
            val own = url in added
            val origin = if (own) "رابط خاص" else "جاهز مع التطبيق"
            if (name != null) {
                val list = Cs3Extensions.extensions(url)
                val running = list.count { it.state == Cs3Extensions.State.INSTALLED }
                SettingRow(url, name, "$origin • $running من ${list.size} إضافة شغّالة • اضغط لفتحه",
                    R.drawable.ic_nav_sources, if (on) ON else OFF, on)
            } else if (on && PowerFreeProvider.isUnanswered(url)) {
                SettingRow(url, "الرابط لم يرد بعد", "تُعاد المحاولة تلقائيًا • $url", R.drawable.ic_refresh, "انتظار", false)
            } else {
                SettingRow(url, if (url.startsWith(PowerFreeLinks.CLOUD)) "كتالوج Internet Archive" else "قائمة محتوى",
                    if (own) url else "$origin • اضغط للتفعيل أو التعطيل",
                    R.drawable.ic_playlist, if (on) ON else OFF, on)
            }
        }
    }

    private fun extensionRows(repo: String): List<SettingRow> {
        val on = PowerFreeLinks.isEnabled(this, repo)
        val top = mutableListOf(
            SettingRow(TOGGLE_REPO, "تشغيل الـ Repository", if (on) "اضغط لتعطيله مع كل إضافاته" else "معطّل مع كل إضافاته • اضغط لتفعيله",
                R.drawable.ic_settings, if (on) ON else OFF, on)
        )
        if (repo in PowerFreeLinks.added(this)) top +=
            SettingRow(DELETE_REPO, "حذف الـ Repository", "يحذف الرابط وكل إضافاته", R.drawable.ic_nav_trash, "حذف", false)
        states = Cs3Extensions.extensions(repo).associateBy { it.url }
        return top + states.values.map { e ->
            val (badge, note) = when (e.state) {
                Cs3Extensions.State.INSTALLED -> "مفعّلة" to e.problem
                Cs3Extensions.State.INSTALLING -> "جاري التثبيت" to ""
                Cs3Extensions.State.DISABLED -> "معطّلة" to ""
                Cs3Extensions.State.REMOVED -> "محذوفة" to "اضغط لتثبيتها من جديد"
                Cs3Extensions.State.DUPLICATE -> "مكررة" to "شغّالة من مستودع آخر"
                Cs3Extensions.State.DOWN -> "متوقفة" to "أوقفها صاحبها"
                Cs3Extensions.State.NOT_NEEDED -> "غير لازمة" to "تضيف أزرارًا لواجهة CloudStream الأصلية فقط، وليس فيها محتوى"
                Cs3Extensions.State.FAILED -> "لا تعمل" to e.problem.ifBlank { "سبب غير معروف" }
            }
            SettingRow(e.url, e.name, note.ifBlank { e.description }.ifBlank { "إضافة محتوى" },
                R.drawable.ic_nav_sources, badge, e.state == Cs3Extensions.State.INSTALLED,
                clickable = on && e.state != Cs3Extensions.State.DOWN && e.state != Cs3Extensions.State.NOT_NEEDED)
        }
    }

    private fun onRowClicked(row: SettingRow) {
        val repo = link
        when {
            row.id == ADD -> PlaylistUi.addRepo(this, lifecycleScope) { startExtensions() }
            row.id == DELETE_REPO && repo != null -> deleteLink(repo) { finish() }
            row.id == TOGGLE_REPO && repo != null -> toggleLink(repo)
            repo == null && Cs3Extensions.repoName(row.id) != null ->
                startActivity(Intent(this, ReposActivity::class.java).putExtra(LINK, row.id))
            repo == null && row.id !in PowerFreeLinks.added(this) -> toggleLink(row.id)
            repo == null -> AjDialog.menu(this, row.title,
                listOf(if (PowerFreeLinks.isEnabled(this, row.id)) "تعطيل" else "تفعيل", "حذف الرابط"), row.iconRes) {
                if (it == 0) toggleLink(row.id) else deleteLink(row.id) {}
            }
            else -> states[row.id]?.let { extensionMenu(repo, it) }
        }
    }

    private fun extensionMenu(repo: String, e: Cs3Extensions.Info) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        val start = { change { Cs3Extensions.enable(repo, e.url) } }
        when (e.state) {
            Cs3Extensions.State.REMOVED -> actions += "تثبيت من جديد" to start
            Cs3Extensions.State.DISABLED -> actions += "تفعيل" to start
            Cs3Extensions.State.FAILED -> actions += "إعادة المحاولة — ${e.problem}" to start
            else -> {}
        }
        if (e.hasSettings) actions += "إعدادات الإضافة" to { openSettings(e) }
        if (e.state != Cs3Extensions.State.REMOVED) {
            if (e.state != Cs3Extensions.State.DISABLED) actions += "تعطيل — تبقى مثبّتة لكن لا تعمل" to { change { Cs3Extensions.disable(repo, e.url) } }
            actions += "حذف — لا تتثبت تلقائيًا بعدها" to { change { Cs3Extensions.remove(repo, e.url) } }
        }
        AjDialog.menu(this, e.name, actions.map { it.first }, R.drawable.ic_nav_sources) { actions[it].second() }
    }

    private fun openSettings(e: Cs3Extensions.Info) {
        // Written by the extension's author: it may need parts of CloudStream that are not here.
        try { Cs3Extensions.openSettings(e.url, this) } catch (t: Throwable) {
            Toast.makeText(this, "تعذّر فتح إعدادات هذه الإضافة", Toast.LENGTH_LONG).show()
        }
    }

    /** Applies a choice in the background and shows the result. */
    private fun change(action: suspend () -> Unit) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { action() }
            Repo.changedByUser = true
            refresh()
        }
    }

    private fun toggleLink(url: String) {
        val on = !PowerFreeLinks.isEnabled(this, url)
        PowerFreeLinks.setEnabled(this, url, on)
        change {
            if (!on) Cs3Extensions.stopRepository(url)
            PowerFreeProvider.linksChanged()
            Repo.clearCache()
            LiveTvProvider.clearCache()
        }
        if (on) startExtensions()
    }

    private fun deleteLink(url: String, onDone: () -> Unit) {
        AjDialog.confirm(this, "حذف الـ Repository", "سيختفي محتوى هذا الرابط من «المحتوى المجاني الكامل»:\n$url", "حذف", {
            PowerFreeLinks.remove(this, url)
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { Cs3Extensions.removeRepository(url) }
                PowerFreeProvider.linksChanged()
                Repo.clearCache()
                Repo.changedByUser = true
                LiveTvProvider.clearCache()
                refresh()
                onDone()
            }
        }, R.drawable.ic_nav_trash)
    }

    private companion object {
        const val LINK = "link"
        const val ADD = "add"
        const val DELETE_REPO = "delete_repo"
        const val TOGGLE_REPO = "toggle_repo"
        const val ON = "مفعّل"
        const val OFF = "معطّل"
    }
}
