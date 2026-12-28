package com.example.livetv.settings

import com.example.livetv.settings.SettingNode.Action
import com.example.livetv.settings.SettingNode.Category
import com.example.livetv.settings.SettingNode.Choice
import com.example.livetv.settings.SettingNode.Header
import com.example.livetv.settings.SettingNode.Info
import com.example.livetv.settings.SettingNode.Toggle

/**
 * The complete settings tree, modeled on the reference design. Categories that map
 * to real Sloth TV features (resume last channel, PiP, auto frame rate, recording
 * padding) read/write live prefs; the rest are scaffolded so the full structure is
 * present and ready to wire up as features land.
 */
object SettingsTree {

    private fun onOff(key: String, default: Boolean = false) = key to default

    fun build(): List<SettingNode> = listOf(
        general(),
        playlists(),
        epg(),
        appearance(),
        playback(),
        parentalControls(),
        aiAssistant(),
        other(),
        about()
    )

    private fun general() = Category("General", children = listOf(
        Action("Setup guide", "gen_setup", subtitle = "Go through the first-time choices again"),
        Toggle("Auto start app on boot", "gen_boot_start", default = false),
        Toggle("Turn on last channel on app start", "gen_last_channel", default = true),
        Toggle("Switch to picture-in-picture mode on press Home", "gen_pip_home", default = false),
        Toggle("Confirm exit by second press Back", "gen_confirm_exit", default = true),
        Choice("User-Agent", "gen_user_agent", default = "default", options = listOf(
            "default" to "Default", "vlc" to "VLC", "exoplayer" to "ExoPlayer"
        )),
        Action("Check for updates", "gen_update", subtitle = "See whether a newer version of Sloth TV is out"),
        Action("Back up data", "gen_backup"),
        Action("Restore data", "gen_restore"),
        Action("Backup passphrase", "gen_passphrase", subtitle = "Set or change the password that protects backup files (not your PIN)"),
        Action("Show backup passphrase", "gen_passphrase_show", subtitle = "See the saved passphrase, to write it down")
    ))

    /** The playlist list is built live by SettingsActivity (add / edit / update up to 5 playlists). */
    private fun playlists() = Category("Playlists", children = emptyList())

    /** Built live by SettingsActivity (key, model, test). */
    private fun aiAssistant() = Category("AI assistant", children = emptyList())

    private fun epg() = Category("EPG", children = listOf(
        Info("EPG sources", "From playlist"),
        Info("Past days to keep EPG", "7"),
        Header("Update options"),
        Choice("Update interval, hours", "epg_update_hours", default = "24", options = listOf(
            "2" to "2", "4" to "4", "8" to "8", "16" to "16", "24" to "24", "48" to "48"
        )),
        Toggle("Update on app start", "epg_update_on_start", default = false),
        Action("Update EPG", "epg_update"),
        Action("Clear EPG", "epg_clear"),
        Info("Latest update status", "—")
    ))

    private fun appearance() = Category("Appearance", children = listOf(
        tvGuideAppearance(),
        playerAppearance(),
        Choice("Groups sorting", "app_groups_sorting", default = "name", options = listOf(
            "playlist" to "By order in playlist", "name" to "By name"
        )),
        Choice("Color theme", "app_color_theme", default = "black_red",
            options = com.example.livetv.ui.Themes.choices),
        Choice("Accent color", "app_accent_color", default = "theme", options = com.example.livetv.ui.Themes.accentChoices),
        Choice("User interface transparency, %", "app_ui_transparency", default = "30", options = listOf(
            "0" to "0", "10" to "10", "30" to "30", "50" to "50", "70" to "70", "90" to "90"
        )),
        Action("Reset button layout", "layout_reset", subtitle = "Hold OK (or press and hold) on a menu button to move or hide it")
    ))

    private fun tvGuideAppearance() = Category("TV guide", children = listOf(
        Toggle("Show channel numbers", "guide_show_numbers", default = false),
        Toggle("Show channel names", "guide_show_names", default = true),
        Toggle("Two-line channel names", "guide_two_line_names", default = true),
        Toggle("Highlight current channel in color", "guide_highlight_channel", default = true),
        Toggle("Two-line program titles", "guide_two_line_titles", default = true)
    ))

    private fun playerAppearance() = Category("Player", children = listOf(
        Toggle("Show channel logo", "player_show_logo", default = true),
        Toggle("Show program progress bar", "player_progress_bar", default = true),
        Choice("Info panel timeout, sec", "player_info_timeout", default = "9", options = listOf(
            "3" to "3", "5" to "5", "9" to "9", "15" to "15", "30" to "30"
        ))
    ))

    private fun playback() = Category("Playback", children = listOf(
        Choice("Buffer size", "pb_buffer", default = "normal", options = listOf(
            "small" to "Small", "normal" to "Normal", "large" to "Large"
        )),
        Choice("Audio decoder", "pb_audio_decoder", default = "hardware", options = listOf(
            "hardware" to "Hardware", "software" to "Software"
        )),
        Choice("Video decoder", "pb_video_decoder", default = "hardware", options = listOf(
            "hardware" to "Hardware", "software" to "Software"
        )),
        Choice("Live position", "pb_live_position", default = "closest", options = listOf(
            "closest" to "Closest to live", "normal" to "Safer (further behind live)"
        )),
        Toggle("Live rewind", "pb_rewind", default = true,
            subtitle = "Keeps up to 30 minutes of the channel you are watching: use rewind and fast-forward"),
        Toggle("Auto frame rate (AFR)", "pb_afr", default = true,
            subtitle = "Switches the TV to the picture's frame rate; the screen may blink once"),
        Toggle("Show stream info", "pb_stream_info", default = false,
            subtitle = "Resolution, frame rate, buffer and stops, on top of the picture"),
        Toggle("Switch to a backup stream", "pb_backup", default = true,
            subtitle = "If a channel fails, play the same channel from another source")
    ))

    private fun parentalControls() = Category("Parental controls", children = listOf(
        Action("PIN code", "pc_pin", subtitle = "Set or change the 4-digit PIN used for blocked channels"),
        Toggle("Lock adult-flagged groups", "pc_lock_adult", default = false,
            subtitle = "Channels, movies and shows in adult or XXX groups need the PIN")
    ))

    private fun other() = Category("Other", children = listOf(
        reminders(),
        recording(),
        vod()
    ))

    private fun reminders() = Category("Reminders", children = listOf(
        Choice("Remind before program start, min", "rem_before", default = "2", options = listOf(
            "1" to "1", "2" to "2", "5" to "5", "10" to "10"
        ))
    ))

    private fun recording() = Category("Recordings", children = listOf(
        Header("Storage"),
        // The folder rows (where recordings are saved, check the drive) are added live by SettingsActivity.
        Choice("Keep free space, GB", "rec_min_free_gb", default = "2", options = listOf(
            "1" to "1", "2" to "2", "5" to "5", "10" to "10", "20" to "20"
        )),
        Header("Start and end times"),
        // Scheduled recordings start this many minutes before the program (up to 5).
        Choice("Start recording before program start, min", "rec_pre_pad", default = "1", options = listOf(
            "0" to "0", "1" to "1", "2" to "2", "3" to "3", "4" to "4", "5" to "5"
        )),
        // Recordings stop this many minutes after the program ends (up to 120). Default 1.
        Choice("Stop recording after program end, min", "rec_post_pad", default = "1", options = listOf(
            "0" to "0", "1" to "1", "2" to "2", "3" to "3", "5" to "5", "10" to "10", "15" to "15",
            "20" to "20", "30" to "30", "45" to "45", "60" to "60", "90" to "90", "120" to "120"
        ))
    ))

    private fun vod() = Category("VOD", children = listOf(
        Toggle("Autoplay next episode", "vod_autoplay", default = true)
    ))

    private fun about() = Category("About", children = listOf(
        Info("App", "Sloth TV"),
        Info("Version", "1.0.0-beta8"),
        Info("Dolby audio decoder", "FFmpeg, LGPL 2.1"),
        Info("Built from", "M3U · XMLTV · Xtream · Media3")
    ))
}
