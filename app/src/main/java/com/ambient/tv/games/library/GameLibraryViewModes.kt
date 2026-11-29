package com.ambient.tv.games.library

import com.ambient.tv.games.GameSystems

/** Only these values and scoped keys may enter settings or a portable backup. */
internal object GameLibraryViewModes {
    val values = setOf("grid", "landscape", "list", "landscape_list", "cover_info", "landscape_info", "cover_wall", "landscape_wall", "cover_cinematic", "landscape_cinematic", "rows", "landscape_rows")
    const val VIEW_KEY = "game_library_view_style"
    const val COVER_DENSITY_KEY = "game_library_grid_columns"
    const val LANDSCAPE_DENSITY_KEY = "game_library_landscape_columns"
    private val rommSection = Regex("p[0-9]{1,19}")
    fun scopedKey(section: String): String? =
        if (GameSystems.byId(section) != null || rommSection.matches(section)) "$VIEW_KEY.$section" else null
    fun landscape(view: String) = view.startsWith("landscape")
    fun densityKey(view: String) = if (landscape(view)) LANDSCAPE_DENSITY_KEY else COVER_DENSITY_KEY
}
