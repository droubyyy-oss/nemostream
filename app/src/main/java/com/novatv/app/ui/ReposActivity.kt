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
 * Extensions install by themselves; one the user deletes stays deleted until it is installed again here.
 */
class ReposActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ThemeManager.wrapScale(newBase))
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var adapter: SettingsAdapter
    private var rows: List<SettingRow> = emptyList()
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
            else "تتثبت الإضافات تلقائيًا • اضغط على أي إضافة لحذفها"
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
            val name = Cs3Extensions.repoName(url)
            val own = url in added
            if (name != null) {
                val list = Cs3Extensions.extensions(url)
                val on = list.count { it.state == Cs3Extensions.State.INSTALLED }
                SettingRow(url, name, (if (own) "رابط خاص" else "مفعّل تلقائيًا") + " • $on من ${list.size} إضافة مثبّتة",
                    R.drawable.ic_nav_sources, "فتح", true)
            } else {
                SettingRow(url, if (url.startsWith(PowerFreeLinks.CLOUD)) "كتالوج Internet Archive" else "قائمة محتوى",
                    if (own) url else "مفعّل تلقائيًا • أفلام ملكية عامة",
                    R.drawable.ic_playlist, if (own) "حذف" else "مفعّل", !own, clickable = own)
            }
        }
    }

    private fun extensionRows(repo: String): List<SettingRow> {
        val delete = if (repo in PowerFreeLinks.added(this)) listOf(
            SettingRow(DELETE_REPO, "حذف الـ Repository", "يحذف الرابط وكل إضافاته", R.drawable.ic_nav_trash, "حذف", false)
        ) else emptyList()
        return delete + Cs3Extensions.extensions(repo).map { e ->
            val (badge, note) = when (e.state) {
                Cs3Extensions.State.INSTALLED -> "مثبّتة" to ""
                Cs3Extensions.State.INSTALLING -> "جاري التثبيت" to ""
                Cs3Extensions.State.REMOVED -> "محذوفة" to "اضغط لإعادة تثبيتها"
                Cs3Extensions.State.DUPLICATE -> "مكررة" to "مثبّتة من مستودع آخر"
                Cs3Extensions.State.DOWN -> "متوقفة" to "أوقفها صاحبها"
                Cs3Extensions.State.FAILED -> "لا تعمل" to "غير متوافقة مع هذا التطبيق أو تعذّر تحميلها"
            }
            SettingRow(e.url, e.name, note.ifBlank { e.description }.ifBlank { "إضافة محتوى" },
                R.drawable.ic_nav_sources, badge, e.state == Cs3Extensions.State.INSTALLED,
                clickable = e.state != Cs3Extensions.State.DOWN)
        }
    }

    private fun onRowClicked(row: SettingRow) {
        val repo = link
        when {
            row.id == ADD -> PlaylistUi.addRepo(this, lifecycleScope) { startExtensions() }
            row.id == DELETE_REPO && repo != null -> deleteLink(repo) { finish() }
            repo == null && Cs3Extensions.repoName(row.id) != null ->
                startActivity(Intent(this, ReposActivity::class.java).putExtra(LINK, row.id))
            repo == null -> deleteLink(row.id) {}
            row.badgeText == "محذوفة" -> lifecycleScope.launch {
                Toast.makeText(this@ReposActivity, "جاري تثبيت ${row.title}...", Toast.LENGTH_SHORT).show()
                withContext(Dispatchers.IO) { Cs3Extensions.restore(repo, row.id) }
                Repo.changedByUser = true
                refresh()
            }
            else -> AjDialog.confirm(this, "حذف الإضافة", "حذف \"${row.title}\"؟ لن تتثبت من جديد إلا إذا أعدت تثبيتها من هنا.", "حذف", {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { Cs3Extensions.remove(repo, row.id) }
                    Repo.changedByUser = true
                    refresh()
                }
            }, R.drawable.ic_nav_trash)
        }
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
    }
}
