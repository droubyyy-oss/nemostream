package com.novatv.app.ui

import android.widget.TextView
import com.novatv.app.data.source.Repo
import com.novatv.app.databinding.ActivitySeriesBinding

class SeriesActivity : VodSectionActivity() {
    override val types get() = Repo.SERIES
    override val emptyMessage = "تعذر جلب المسلسلات من المصادر — جرّب تفعيل VPN أو تحديث المصادر"

    override fun inflate(): Views {
        val b = ActivitySeriesBinding.inflate(layoutInflater)
        return Views(
            b.root, b.btnBackSeries, b.btnSeriesSearchToggle, b.layoutSeriesSearchExpanded, b.etSearchSeries, b.btnSeriesSearchClose,
            b.spacerSeriesHeader, b.btnSortSeries, b.btnSortSeries.getChildAt(0) as? TextView, b.seriesRecycler, b.progressSeries,
            b.seriesCatList, b.layoutCatHeaderSeries, b.btnCatSearchToggleSeries, b.layoutCatSearchExpandedSeries, b.etSearchCategorySeries, b.btnCatSearchCloseSeries
        )
    }
}
