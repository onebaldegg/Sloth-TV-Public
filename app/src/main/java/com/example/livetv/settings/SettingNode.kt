package com.example.livetv.settings

/**
 * A node in the settings tree. The whole Settings UI is built from these, so the
 * entire category structure exists as data instead of nine hand-coded screens.
 */
sealed class SettingNode {
    abstract val title: String

    /** Drills into a sub-screen. */
    data class Category(
        override val title: String,
        val subtitle: String? = null,
        val children: List<SettingNode>
    ) : SettingNode()

    /** A red section header (not focusable). */
    data class Header(override val title: String) : SettingNode()

    /** A boolean switch backed by a pref key. */
    data class Toggle(
        override val title: String,
        val key: String,
        val default: Boolean = false,
        val subtitle: String? = null
    ) : SettingNode()

    /** A single-choice setting; drilling in shows its options as radios. */
    data class Choice(
        override val title: String,
        val key: String,
        val default: String,
        /** value to display-label */
        val options: List<Pair<String, String>>
    ) : SettingNode()

    /** One option inside a Choice drill-in. */
    data class Radio(
        override val title: String,
        val key: String,
        val value: String
    ) : SettingNode()

    /** A tappable action identified by [id]. */
    data class Action(
        override val title: String,
        val id: String,
        val subtitle: String? = null
    ) : SettingNode()

    /** Display-only row (title + value). */
    data class Info(
        override val title: String,
        val subtitle: String
    ) : SettingNode()
}
