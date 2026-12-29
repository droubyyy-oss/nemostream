package com.novatv.app.ui

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.novatv.app.BuildConfig
import com.novatv.app.R
import com.novatv.app.data.AppReleases
import com.novatv.app.databinding.ActivitySettingsBinding
import com.novatv.app.ui.adapters.SettingRow
import com.novatv.app.ui.adapters.SettingsAdapter
import com.novatv.app.util.ThemeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Same look as Settings: every published version of the app, to install any of them. */
class VersionsActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ThemeManager.wrapScale(newBase))
    }

    private lateinit var adapter: SettingsAdapter
    private val installer = AppInstaller(this)
    private var releases: List<AppReleases.Release> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
        val binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBackSettings.setOnClickListener { finish() }
        binding.tvDeviceInfo.visibility = View.GONE
        binding.tvSettingsTitle.text = "كل النسخ (Releases)"
        binding.tvSettingsSubtitle.text = "المثبّتة الآن: v${BuildConfig.VERSION_NAME} • اختر أي نسخة لتثبيتها"
        adapter = SettingsAdapter(emptyList()) { row ->
            if (row.id == RETRY) load() else releases.firstOrNull { it.version == row.id }?.let { installer.ask(it) }
        }
        binding.rvSettings.layoutManager = GridLayoutManager(this, 2)
        binding.rvSettings.adapter = adapter
        load()
    }

    private fun load() {
        adapter.submit(listOf(SettingRow("loading", "جاري قراءة النسخ...", "من صفحة Releases على GitHub", R.drawable.ic_refresh, clickable = false)))
        lifecycleScope.launch {
            try {
                releases = AppReleases.list()
                Log.i("Update", "${releases.size} versions: ${releases.joinToString { it.version }}")
                adapter.submit(releases.mapIndexed { i, r ->
                    SettingRow(
                        r.version, "الإصدار ${r.version}" + if (i == 0) " (الأحدث)" else "",
                        listOf(r.date, if (r.size > 0) AppInstaller.size(r.size) else "").filter { it.isNotEmpty() }.joinToString(" • ") + if (r.needsUninstall) "\nبتحتاج حذف النسخة الحالية أول" else "",
                        R.drawable.ic_download_cloud, if (r.isInstalled) "المثبّتة" else "تثبيت", r.isInstalled || i == 0, clickable = !r.isInstalled
                    )
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Update", "list", e)
                adapter.submit(listOf(SettingRow(RETRY, "تعذر قراءة النسخ", if (e is IllegalStateException) e.message.orEmpty() else "تأكد من الإنترنت ثم اضغط للمحاولة من جديد",
                    R.drawable.ic_refresh, "إعادة", true)))
            }
        }
    }

    private companion object { const val RETRY = "retry" }
}
