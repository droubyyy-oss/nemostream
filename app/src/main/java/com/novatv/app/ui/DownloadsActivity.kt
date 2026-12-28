package com.novatv.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.exoplayer.offline.Download
import androidx.recyclerview.widget.GridLayoutManager
import com.novatv.app.R
import com.novatv.app.data.Downloads
import com.novatv.app.data.WatchProgress
import com.novatv.app.databinding.ActivitySettingsBinding
import com.novatv.app.ui.adapters.SettingRow
import com.novatv.app.ui.adapters.SettingsAdapter
import com.novatv.app.util.ThemeManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Same look as Settings: every downloaded title on its own card, to play, pause or delete. */
class DownloadsActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ThemeManager.wrapScale(newBase))
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var adapter: SettingsAdapter
    private var items: List<Download> = emptyList()
    private var rows: List<SettingRow> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBackSettings.setOnClickListener { finish() }
        binding.tvDeviceInfo.visibility = View.GONE
        binding.tvSettingsTitle.text = "التنزيلات"
        adapter = SettingsAdapter(emptyList()) { row -> items.firstOrNull { it.request.id == row.id }?.let(::onClick) }
        binding.rvSettings.layoutManager = GridLayoutManager(this, 2)
        binding.rvSettings.itemAnimator = null
        binding.rvSettings.adapter = adapter
        Downloads.carryOn()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { refresh(); delay(1_000) } }
        }
    }

    private suspend fun refresh() {
        items = Downloads.list()
        val free = String.format(java.util.Locale.US, "%.1f GB", Downloads.freeBytes() / 1073741824.0)
        binding.tvSettingsSubtitle.text = "المساحة الفاضية: $free • اضغط على أي عنصر للتشغيل أو الإيقاف أو الحذف"
        val fresh = if (items.isEmpty())
            listOf(SettingRow("none", "ما في تنزيلات", "افتح أي فيلم أو مسلسل واضغط \"تحميل\"", R.drawable.ic_download_cloud, clickable = false))
        else items.map(::row)
        if (fresh == rows) return
        val old = rows
        rows = fresh
        // Same titles: only their cards change, so the remote's focus stays where it is.
        if (old.map { it.id } == fresh.map { it.id }) adapter.update(fresh) else adapter.submit(fresh)
    }

    private fun row(d: Download): SettingRow {
        val i = Downloads.Info.of(d.request)
        val done = AppInstaller.size(d.bytesDownloaded)
        val pct = d.percentDownloaded.toInt().coerceAtLeast(0)
        val (text, badge) = when {
            d.state == Download.STATE_COMPLETED -> "جاهز بدون إنترنت • $done" to "تشغيل"
            d.state == Download.STATE_FAILED -> "فشل التنزيل • اضغط لإعادة المحاولة" to "فشل"
            d.state == Download.STATE_STOPPED -> "متوقف مؤقتاً • $done" to "$pct%"
            d.state == Download.STATE_DOWNLOADING -> "جاري التنزيل • $done" to "$pct%"
            d.state == Download.STATE_REMOVING -> "جاري الحذف..." to "حذف"
            Downloads.waitsForWifi() -> "بانتظار الواي فاي (من إعدادات شبكة التنزيل)" to "$pct%"
            else -> "بالانتظار" to "$pct%"
        }
        return SettingRow(d.request.id, i.title, text, R.drawable.ic_download_cloud, badge, d.state == Download.STATE_COMPLETED)
    }

    private fun onClick(d: Download) {
        val id = d.request.id
        val i = Downloads.Info.of(d.request)
        val first: Pair<String, () -> Unit>? = when (d.state) {
            Download.STATE_COMPLETED -> "تشغيل" to { play(id, i) }
            Download.STATE_FAILED -> "إعادة المحاولة" to { Downloads.retry(d) }
            Download.STATE_STOPPED -> "إكمال التنزيل" to { Downloads.resume(id) }
            Download.STATE_DOWNLOADING, Download.STATE_QUEUED, Download.STATE_RESTARTING -> "إيقاف مؤقت" to { Downloads.pause(id) }
            else -> null
        }
        val actions = listOfNotNull(first, "حذف" to {
            AjDialog.confirm(this, "حذف التنزيل", "حذف \"${i.title}\" من الجهاز؟", "حذف", { Downloads.remove(id) }, R.drawable.ic_nav_trash); Unit
        })
        AjDialog.menu(this, i.title, actions.map { it.first }, R.drawable.ic_download_cloud) { actions[it].second() }
    }

    private fun play(id: String, i: Downloads.Info) {
        val intent = Intent(this, PlayerActivity::class.java).putExtra("title", i.title).putExtra("streamUrl", Downloads.SCHEME + id)
        // An episode alone does not know its series' order, so "Continue watching" is kept for movies only.
        if (i.episode) { startActivity(intent); return }
        intent.putExtra("show", i.show)
        val at = WatchProgress.get(this, i.show)?.position ?: 0L
        if (at < 5000) { startActivity(intent); return }
        AjDialog.message(this, "أكمل المشاهدة", "بدك تكمل من مكان ما وقفت ولا تبدأ من جديد؟", primary = "من مكان التوقف", secondary = "من البداية",
            icon = R.drawable.ic_play_filled, onPrimary = { startActivity(intent.putExtra("startAt", at)) }, onSecondary = { startActivity(intent) })
    }
}
