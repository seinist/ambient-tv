package com.ambient.tv.ui.settings

/** Positions come from the actual visible list, so sections and conditional rows cannot shift a search target. */
internal class SettingsItemIndex {
    private var positions: Map<String, Int> = emptyMap()

    fun replace(items: Map<String, Int>) {
        positions = items.toMap()
    }

    fun indexOf(key: String?): Int? = key?.let(positions::get)

    // Source pages with tabs: the tab each hidden keyed row is on, and how to switch to it.
    private var tabOfKey: Map<String, SourceTab> = emptyMap()
    private var selectTab: ((SourceTab) -> Unit)? = null

    fun setTabs(tabs: Map<String, SourceTab>, select: ((SourceTab) -> Unit)?) {
        tabOfKey = tabs
        selectTab = select
    }

    // Playback pages with closed sections: the section each hidden keyed row is in, and how to open it.
    private var sectionOfKey: Map<String, String> = emptyMap()
    private var openSection: ((String) -> Unit)? = null

    fun setFolded(sections: Map<String, String>, open: ((String) -> Unit)?) {
        sectionOfKey = sections
        openSection = open
    }

    /** Opens the closed section holding [key]; true when one was opened. */
    fun revealFolded(key: String?): Boolean {
        if (key == null || positions.containsKey(key)) return false
        val section = sectionOfKey[key] ?: return false
        openSection?.invoke(section) ?: return false
        return true
    }

    /** Switches to the tab holding [key] when that row is not shown; true when a switch was made. */
    fun revealTab(key: String?): Boolean {
        if (key == null || positions.containsKey(key)) return false
        val tab = tabOfKey[key] ?: return false
        selectTab?.invoke(tab) ?: return false
        return true
    }

    /** Explicit search/link landings start at the top if no specific row is available. Normal Back restores scroll. */
    fun landingPosition(key: String?, requested: Boolean): Int? = if (requested) indexOf(key) ?: 0 else null
}
