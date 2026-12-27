package com.novatv.app.ui

import android.widget.TextView
import com.novatv.app.data.source.Repo
import com.novatv.app.databinding.ActivityMoviesBinding

class MoviesActivity : VodSectionActivity() {
    override val types get() = Repo.MOVIES
    override val emptyMessage = "تعذر جلب الأفلام من المصادر — جرّب تفعيل VPN أو تبديل المصدر"

    override fun inflate(): Views {
        val b = ActivityMoviesBinding.inflate(layoutInflater)
        return Views(
            b.root, b.btnBackMovies, b.btnMovieSearchToggle, b.layoutMovieSearchExpanded, b.etSearchMovies, b.btnMovieSearchClose,
            b.spacerMovieHeader, b.btnSortMovies, b.btnSortMovies.getChildAt(0) as? TextView, b.moviesRecycler, b.progressMovies,
            b.movieCatList, b.layoutCatHeaderMovies, b.btnCatSearchToggleMovies, b.layoutCatSearchExpandedMovies, b.etSearchCategoryMovies, b.btnCatSearchCloseMovies
        )
    }
}
