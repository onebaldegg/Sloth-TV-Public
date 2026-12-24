package com.example.livetv.ui

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.example.livetv.data.ChannelOverrides
import com.example.livetv.data.ChannelPrefs
import com.example.livetv.data.GuideLoader
import com.example.livetv.settings.SettingsStore
import java.util.Locale

/** Closed captions, Display mode and Channel options: the panels opened from the second bottom menu. */
@UnstableApi
object PlayerPanels {

    val displayModes = listOf(
        "normal" to "Normal", "full" to "Full", "zoom" to "Zoom", "zoom235" to "Zoom - 2.35:1",
        "reduced" to "Reduced", "4_3" to "4:3", "16_9" to "16:9", "235" to "2.35:1"
    )

    fun displayLabel(id: String) = displayModes.firstOrNull { it.first == id }?.second ?: "Normal"

    private fun toast(h: WatchActivity, s: String) = Toast.makeText(h, s, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- closed captions

    class CcTrack(val label: String, val group: Tracks.Group, val index: Int)

    /** Broadcast captions are named CC1 to CC4 (analog) or Digital CC; other subtitles by their language. */
    fun captionTracks(h: WatchActivity): List<CcTrack> {
        val p = h.exo() ?: return emptyList()
        val out = ArrayList<CcTrack>()
        var next608 = 1
        var next708 = 1
        var other = 1
        for (g in p.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val name = when (mimeOf(f)) {
                    MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_MP4CEA608 ->
                        "CC" + (f.accessibilityChannel.takeIf { it > 0 } ?: next608).also { next608 = it + 1 }
                    MimeTypes.APPLICATION_CEA708 ->
                        "Digital CC " + (f.accessibilityChannel.takeIf { it > 0 } ?: next708).also { next708 = it + 1 }
                    else -> f.label ?: "Subtitles ${other++}"
                }
                val lang = f.language?.takeIf { it != "und" }?.let { Locale(it).displayLanguage }
                out += CcTrack(if (lang.isNullOrBlank() || name == lang) name else "$name  ($lang)", g, i)
            }
        }
        return out
    }

    private fun mimeOf(f: Format): String? =
        if (f.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) f.codecs else f.sampleMimeType

    fun currentCaption(h: WatchActivity): String {
        val p = h.exo() ?: return "Off"
        if (p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return "Off"
        val t = captionTracks(h).firstOrNull { it.group.isTrackSelected(it.index) } ?: return "Off"
        return t.label.substringBefore("  (")
    }

    private val sizes = listOf("small" to "Small", "normal" to "Normal", "large" to "Large", "xlarge" to "Extra large")
    private val styles = listOf("system" to "Shield system setting", "white" to "White on black",
        "yellow" to "Yellow on black", "outline" to "White with outline, no box")

    fun showCaptions(h: WatchActivity, onChange: () -> Unit) {
        val store = SettingsStore(h)
        lateinit var panel: SidePanel
        panel = SidePanel(h, "Closed captions") {
            val p = h.exo()
            val tracks = captionTracks(h)
            val off = p == null || p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) ||
                tracks.none { it.group.isTrackSelected(it.index) }
            val rows = ArrayList<SidePanel.Row>()
            rows += SidePanel.Row("Off", radio = off) {
                store.setBool("cc_on", false)
                h.declineCaptions()
                h.exo()?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
                panel.dismiss(); onChange()
            }
            tracks.forEach { t ->
                rows += SidePanel.Row(t.label, radio = !off && t.group.isTrackSelected(t.index)) {
                    store.setBool("cc_on", true)
                    h.exo()?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, t.index)).build() }
                    panel.dismiss(); onChange()
                }
            }
            if (tracks.isEmpty()) rows += SidePanel.Row("No captions on this channel right now", dimmed = true) {}
            val whenMuted = store.getBool("cc_when_muted", true)
            rows += SidePanel.Row("Show captions when muted", if (whenMuted) "On" else "Off") {
                store.setBool("cc_when_muted", !whenMuted)
                h.applyCaptionRule(); panel.refresh()
            }
            val size = store.getString("cc_size", "normal")
            rows += SidePanel.Row("Caption size", sizes.first { it.first == size }.second) {
                store.setString("cc_size", sizes[(sizes.indexOfFirst { it.first == size } + 1) % sizes.size].first)
                h.applyCaptionStyle(); panel.refresh()
            }
            val style = store.getString("cc_style", "system")
            rows += SidePanel.Row("Caption style", styles.first { it.first == style }.second) {
                store.setString("cc_style", styles[(styles.indexOfFirst { it.first == style } + 1) % styles.size].first)
                h.applyCaptionStyle(); panel.refresh()
            }
            rows
        }.show()
    }

    // ---------------------------------------------------------------- display mode

    fun showDisplayMode(h: WatchActivity, onChange: () -> Unit) {
        val url = h.currentUrl() ?: return
        val key = com.example.livetv.recording.RecordingMeta.key(url)
        lateinit var panel: SidePanel
        panel = SidePanel(h, "Display mode") {
            val now = ChannelPrefs.displayMode(h, key)
            displayModes.map { (id, label) ->
                SidePanel.Row(label, radio = id == now) {
                    ChannelPrefs.setDisplayMode(h, key, id); h.applyDisplayMode(); panel.refresh(); onChange()
                }
            } + SidePanel.Row("Apply to all channels") {
                ChannelPrefs.setDisplayModeForAll(h, now); h.applyDisplayMode(); panel.dismiss()
                toast(h, "\"${displayLabel(now)}\" is now used on all channels")
                onChange()
            }
        }.show(displayModes.indexOfFirst { it.first == ChannelPrefs.displayMode(h, key) }.coerceAtLeast(0))
    }

    // ---------------------------------------------------------------- channel options

    private val externalChoices = listOf("never" to "Never", "vod" to "For VOD only", "always" to "Always")

    fun showChannelOptions(h: WatchActivity) {
        // Name, block, hide and guide offset belong to the chosen channel; decoders to the stream that is playing
        // (they differ while a backup stands in).
        val url = h.chosenUrl() ?: return
        val stream = h.currentUrl() ?: url
        val channel = com.example.livetv.data.GuideHolder.guide?.channels?.firstOrNull { it.streamUrl == url }
            ?: run { toast(h, "Channel options need the channel list. Try again in a moment."); return }
        val overrides = ChannelOverrides.get(h)
        val store = SettingsStore(h)
        lateinit var panel: SidePanel
        panel = SidePanel(h, overrides.name(channel)) {
            val editorOn = store.getBool("names_editor", true)
            val edited = overrides.nameIsEdited(channel)
            val offset = ChannelPrefs.epgOffset(h, url)
            val blocked = ChannelPrefs.isBlocked(h, url)
            val ext = store.getString("ext_player", "never")
            listOf(
                SidePanel.Row("Channel name", overrides.name(channel)) {
                    prompt(h, "Channel name", overrides.name(channel)) { name ->
                        overrides.setName(url, name.takeIf { it.isNotBlank() && it != channel.name })
                        if (!editorOn) store.setBool("names_editor", true)
                        panel.dismiss(); showChannelOptions(h)
                    }
                },
                SidePanel.Row("Restore channel name", channel.name, dimmed = !edited) {
                    if (edited) { overrides.setName(url, null); panel.dismiss(); showChannelOptions(h) }
                    else toast(h, "This channel already has its original name")
                },
                SidePanel.Row("Channel names editor", if (editorOn) "On" else "Off") {
                    store.setBool("names_editor", !editorOn); panel.refresh()
                    toast(h, if (editorOn) "Showing the provider's channel names" else "Showing your edited channel names")
                },
                SidePanel.Row("Stream info", if (store.getBool("pb_stream_info", false)) "On" else "Off") {
                    store.setBool("pb_stream_info", !store.getBool("pb_stream_info", false)); h.refreshStreamInfo(); panel.refresh()
                },
                SidePanel.Row("Audio decoder", if (ChannelPrefs.softwareAudio(h, stream)) "Software" else "Hardware") {
                    ChannelPrefs.setSoftwareAudio(h, stream, !ChannelPrefs.softwareAudio(h, stream)); h.reloadStream(); panel.refresh()
                },
                SidePanel.Row("Video decoder", if (ChannelPrefs.softwareVideo(h, stream)) "Software" else "Hardware") {
                    ChannelPrefs.setSoftwareVideo(h, stream, !ChannelPrefs.softwareVideo(h, stream)); h.reloadStream(); panel.refresh()
                },
                SidePanel.Row("Use external player", externalChoices.first { it.first == ext }.second) {
                    val next = externalChoices[(externalChoices.indexOfFirst { it.first == ext } + 1) % externalChoices.size].first
                    val apply = {
                        store.setString("ext_player", next); panel.refresh()
                        if (next != "never") toast(h, "Channels open in your other video player. That app is given the channel address, which includes your login")
                    }
                    // Sending the address (with the login) to another app is not something to switch on unseen.
                    if (next != "never" && ChannelPrefs.hasPin(h)) PinDialog.require(h, "Enter your PIN to send channels to another player. That app is given each channel's address, which includes your login.", onOk = apply)
                    else apply()
                },
                SidePanel.Row("EPG time offset, h:min", ChannelPrefs.offsetText(offset)) {
                    chooseOffset(h, url, offset) { panel.refresh() }
                },
                SidePanel.Row(if (blocked) "Unblock channel" else "Block channel", if (blocked) "Blocked: needs your PIN to watch" else null) {
                    PinDialog.require(h, if (blocked) "Enter your PIN to unblock this channel." else "Enter your PIN to block this channel.") {
                        ChannelPrefs.setBlocked(h, url, !blocked)
                        toast(h, if (blocked) "Channel unblocked" else "Channel blocked")
                        panel.dismiss()
                        if (!blocked) h.reloadStream()
                    }
                },
                SidePanel.Row("Hide channel") {
                    AlertDialog.Builder(h).setTitle("Hide channel?")
                        .setMessage("\"${overrides.name(channel)}\" is removed from the guide and channel lists.\n" +
                            "Bring it back in Settings > Playlists > your playlist > Hidden channels.")
                        .setPositiveButton("Hide") { _, _ ->
                            panel.dismiss()
                            h.zapAwayFromCurrent()
                            ChannelPrefs.hide(h, url, overrides.name(channel))
                            GuideLoader.reapplyDetached(h)
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            )
        }.show()
    }

    private fun chooseOffset(h: WatchActivity, url: String, current: Int, done: () -> Unit) {
        val values = (-24..24).map { it * 30 }                         // -12:00 to +12:00 in half hours
        AlertDialog.Builder(h).setTitle("EPG time offset")
            .setSingleChoiceItems(values.map { ChannelPrefs.offsetText(it) }.toTypedArray(), values.indexOf(current).coerceAtLeast(0)) { d, i ->
                ChannelPrefs.setEpgOffset(h, url, values[i])
                GuideLoader.reapplyDetached(h)
                d.dismiss(); done()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun prompt(h: WatchActivity, title: String, initial: String, onOk: (String) -> Unit) {
        val input = android.widget.EditText(h).apply {
            setText(initial); setSingleLine(); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val pad = (20 * h.resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(h).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        val dlg = AlertDialog.Builder(h).setTitle(title).setView(box)
            .setPositiveButton("Save") { _, _ -> onOk(input.text.toString().trim()) }
            .setNegativeButton("Cancel", null).create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dlg.show()
        input.setOnEditorActionListener { v, _, _ ->
            (h.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(v.windowToken, 0)
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
            true
        }
        input.requestFocus()
    }
}
