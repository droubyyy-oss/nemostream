package com.novatv.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import com.novatv.app.R
import com.novatv.app.databinding.ActivitySettingsBinding
import com.novatv.app.ui.adapters.SettingRow
import com.novatv.app.ui.adapters.SettingsAdapter
import com.novatv.app.util.CrashReporter
import com.novatv.app.util.ThemeManager

/** Same look as Settings: every saved crash on its own card, to read, copy, share or delete. */
class CrashLogsActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ThemeManager.wrapScale(newBase))
    }

    private lateinit var adapter: SettingsAdapter
    private var crashes: List<CrashReporter.Crash> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
        val binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBackSettings.setOnClickListener { finish() }
        binding.tvDeviceInfo.visibility = View.GONE
        binding.tvSettingsTitle.text = "سجل الكراشات (Crash Logs)"
        binding.tvSettingsSubtitle.text = "اضغط على أي كراش لعرضه أو نسخه"
        adapter = SettingsAdapter(emptyList()) { onRowClicked(it) }
        binding.rvSettings.layoutManager = GridLayoutManager(this, 2)
        binding.rvSettings.adapter = adapter
        refresh()
    }

    private fun refresh() {
        crashes = CrashReporter.list(this)
        if (crashes.isEmpty()) {
            adapter.submit(listOf(SettingRow(NONE, "لا يوجد أي كراش", "إذا توقف التطبيق فجأة، بيظهر السبب هون", R.drawable.ic_check, "تمام", true, clickable = false)))
            return
        }
        val top = listOf(
            SettingRow(COPY_ALL, "نسخ الكل", "كل الكراشات مع بعض، مفصولة عن بعضها", R.drawable.ic_playlist, "نسخ", true),
            SettingRow(CLEAR, "مسح السجل", "حذف كل الكراشات المحفوظة", R.drawable.ic_nav_trash, "مسح", false)
        )
        // Newest first; the number says in what order they happened.
        adapter.submit(top + crashes.mapIndexed { i, c ->
            SettingRow(c.file.name, title(i, c), "${CrashReporter.date(c.time)}\n${c.summary}", R.drawable.ic_nav_info,
                if (c.extension.isBlank()) "التطبيق" else "إضافة", false)
        }.reversed())
    }

    private fun title(i: Int, c: CrashReporter.Crash) = "كراش ${i + 1}" + if (c.extension.isBlank()) "" else " • ${c.extension}"

    private fun onRowClicked(row: SettingRow) {
        when (row.id) {
            NONE -> {}
            COPY_ALL -> CrashReporter.copy(this, crashes.mapIndexed { i, c -> "===== Crash ${i + 1} =====\n${c.report}" }
                .takeLast(10).joinToString("\n\n")) // the clipboard refuses very long texts
            CLEAR -> AjDialog.confirm(this, "مسح السجل", "حذف كل الكراشات المحفوظة؟", "مسح", { CrashReporter.clear(this); refresh() }, R.drawable.ic_nav_trash)
            else -> {
                val i = crashes.indexOfFirst { it.file.name == row.id }
                if (i >= 0) open(i, crashes[i])
            }
        }
    }

    private fun open(i: Int, c: CrashReporter.Crash) {
        AjDialog.menu(this, title(i, c), listOf("نسخ", "عرض كامل", "مشاركة — واتساب، إيميل أو أي تطبيق", "حذف"), R.drawable.ic_nav_info) {
            when (it) {
                0 -> CrashReporter.copy(this, c.report)
                1 -> AjDialog.message(this, title(i, c), c.report, primary = "نسخ", secondary = "إغلاق",
                    icon = R.drawable.ic_nav_info, onPrimary = { CrashReporter.copy(this, c.report) })
                2 -> runCatching {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, c.report), "مشاركة"))
                }.onFailure { Toast.makeText(this, "لا يوجد تطبيق للمشاركة على هذا الجهاز", Toast.LENGTH_SHORT).show() }
                3 -> { c.file.delete(); refresh() }
            }
        }
    }

    private companion object {
        const val NONE = "none"
        const val COPY_ALL = "copy_all"
        const val CLEAR = "clear"
    }
}
