package com.example.livetv.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.example.livetv.ai.AiProviders
import com.example.livetv.ai.AiSettings
import com.example.livetv.ai.GuideSearch
import com.example.livetv.data.GuideHolder
import com.example.livetv.data.GuideLoader
import com.example.livetv.recording.RecordingManager
import com.example.livetv.reminder.Reminders
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

/**
 * The assistant: ask for programs by voice or typing. With an AI service set up (Settings > AI assistant) it understands
 * plain language and searches the guide for you; without one it does a simple keyword search. Matching programs appear
 * as cards on the right: OK on one lets you watch it, record it or set a reminder. Ask Me Anything is for any other question
 * (spoken or typed): the answer is shown in full and Up/Down scroll it. Find & Customize (spoken or typed) also
 * answers questions about the guide and can personalize the app
 * (see Personalize): SLOTH shows the change and waits for Apply. FAQ explains all this. The buttons are in a column on the left, so
 * Left and Right on the remote switch between the buttons and the results.
 */
class AssistantActivity : OverlayActivity() {

    private companion object { const val FIND_LABEL = "Find & Customize"; const val ASK_LABEL = "Ask Me Anything"; const val MAX_CARDS = 12 }

    private lateinit var palette: Palette
    private lateinit var scroll: ScrollView
    private lateinit var log: LinearLayout
    private lateinit var hint: TextView
    private lateinit var findBtn: Button
    private lateinit var clearBtn: Button
    private lateinit var knowBtn: Button
    private lateinit var faqBtn: Button
    private lateinit var panelView: LinearLayout
    private lateinit var titleView: TextView
    private val changes = mutableListOf<com.example.livetv.ai.Personalize.Change>()   // waiting for the user's yes
    private val knowledge = mutableListOf<JSONObject>()      // the general-question conversation, for follow-ups
    private var askingKnowledge = false                      // what the words being spoken are for
    private val history = mutableListOf<JSONObject>()
    private val turnStarts = mutableListOf<Int>()      // where each exchange begins in [history]

    /**
     * Keeps the conversation to about the last 24 messages (six or eight exchanges, tool answers included). Whole
     * exchanges are dropped, oldest first, so what is kept is still valid for the AI service.
     */
    private fun trimHistory() {
        while (history.size > 24 && turnStarts.size > 1) {
            val cut = turnStarts[1]
            repeat(cut) { history.removeAt(0) }
            turnStarts.removeAt(0)
            for (i in turnStarts.indices) turnStarts[i] -= cut
        }
    }
    private var lastHits: List<GuideSearch.Hit> = emptyList()
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var busy = false
    private var thinking: TextView? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startListening() else toast("Microphone permission is needed for voice. You can still type.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Themes.current(this)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0) }
        root.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.12f))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.groupsPanel(Themes.panelAlpha(this@AssistantActivity)))
            setPadding(dp(28), dp(24), dp(28), dp(16))
        }
        root.addView(panel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.88f))

        panelView = panel
        titleView = TextView(this).apply {
            text = "SLOTH"; textSize = 24f; setTextColor(palette.text)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        panel.addView(titleView)
        hint = TextView(this).apply { textSize = 14f; setTextColor(palette.textDim); setPadding(0, dp(4), 0, dp(12)) }
        panel.addView(hint)

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        panel.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Left: the buttons, stacked.
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun barButton(label: String, click: () -> Unit) = Button(this).apply {
            id = View.generateViewId()
            text = label; isAllCaps = false; textSize = 18f; minHeight = 0; minimumHeight = 0
            stateListAnimator = null
            gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = palette.rowBackground(dp(8).toFloat()); setTextColor(palette.titleColors())
            setOnClickListener { click() }
            buttons.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(10) })
        }
        findBtn = barButton(FIND_LABEL) { askFind() }
        knowBtn = barButton(ASK_LABEL) { askKnowledge() }
        faqBtn = barButton("FAQ") { showFaq() }
        clearBtn = barButton("New chat") { newChat() }
        buttonColumn().chainVertically(wrap = false)      // Up and Down stay in the button column
        body.addView(buttons, LinearLayout.LayoutParams(dp(210), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(20) })

        // Right: the conversation and the result cards.
        log = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { isFillViewport = false; isFocusable = false; addView(log) }
        body.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        setContentView(root)
        refreshHint()
        addAssistant(greeting())
        root.post { findBtn.requestFocus() }
    }

    // ------------------------------------------------------------ text helpers

    private fun hasAi() = AiProviders.configured(this)

    private fun refreshHint() {
        hint.text = if (hasAi()) "Ask in plain language, for example: \"any football on tonight?\"   (" +
            AiProviders.label(AiSettings.provider(this)) + ")"
        else "Basic keyword search. Set up an AI service in Settings > AI assistant to ask in plain language."
    }

    private fun greeting() = if (hasAi())
        "Hi, I'm SLOTH. Choose Find & Customize to find something to watch or ask what is on and when.\n" +
        "It can also change colors and layout, for example \"use the midnight blue theme\".\n" +
        "For any other question, choose Ask Me Anything. FAQ explains the rest."
    else "Choose Find & Customize and name a show, team or topic to find matching programs in your guide."

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun addLine(text: String, color: Int, bold: Boolean = false, follow: Boolean = true): TextView {
        val tv = TextView(this).apply {
            this.text = text; textSize = 18f; setTextColor(color)
            tag = when (color) { palette.accent -> "accent"; palette.textDim -> "dim"; else -> "text" }
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            val p = (8 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        log.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (follow) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun addUser(text: String) { addLine("You: $text", palette.accent, bold = true, follow = false) }

    /**
     * Puts [question] at the top of the screen, so its answer and results read downwards from there. [keep] is the
     * highlighted result: the view only goes further down if that would otherwise be off screen.
     */
    private fun showFromTop(question: View, keep: View? = null) {
        scroll.post {
            log.minimumHeight = question.top + scroll.height      // room to scroll a short answer up to the top
            log.post {
                val y = if (keep == null) question.top else maxOf(question.top, keep.bottom - scroll.height)
                scroll.scrollTo(0, y.coerceAtLeast(0))
            }
        }
    }
    /** AI services often answer with Markdown; this screen shows plain text. */
    private fun addAssistant(text: String, follow: Boolean = true) {
        // Paired markers only, so a title such as M*A*S*H keeps its asterisks.
        val plain = text.replace(Regex("""(?<![A-Za-z0-9])(\*{1,3}|`)(?=\S)(.+?)(?<=\S)(?![A-Za-z0-9])"""), "$2")
            .replace(Regex("""(?m)^#+\s*"""), "")
        addLine(plain, palette.text, follow = follow)
    }

    private fun addCards(hits: List<GuideSearch.Hit>, question: View) {
        val d = resources.displayMetrics.density
        val now = System.currentTimeMillis()
        var first: View? = null
        val showNumbers = com.example.livetv.settings.SettingsStore(this).getBool("guide_show_numbers", false)
        for (h in hits) {
            val live = h.program.isLiveAt(now)
            val card = TextView(this).apply {
                id = View.generateViewId()
                val channel = (if (h.favorite) "\u2605 " else "") + (if (showNumbers) "${h.number}  " else "") + h.channelName
                text = if (h.channelOnly) "$channel\nLive channel (no guide data)"
                    else "$channel\n${h.program.title}\n" + GuideSearch.whenText(h.program) + (if (live) "   LIVE NOW" else "")
                textSize = 16f
                tag = "card"
                isFocusable = true; isClickable = true
                background = palette.rowBackground(8 * d); setTextColor(palette.titleColors())
                val p = (12 * d).toInt(); setPadding(p, p / 2 + 2, p, p / 2 + 2)
                nextFocusLeftId = findBtn.id                       // Left always returns to the button column
                setOnClickListener { programMenu(h) }
            }
            if (first == null) first = card
            log.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (6 * d).toInt() })
        }
        val f = first
        if (f != null) {
            // Right from any button goes to the newest results.
            buttonColumn().forEach { it.nextFocusRightId = f.id }
            f.requestFocus()
        }
        showFromTop(question, f)
    }

    // ------------------------------------------------------------ input

    private fun buttonColumn() = listOf(findBtn, knowBtn, faqBtn, clearBtn)

    private fun newChat() {
        history.clear(); turnStarts.clear(); knowledge.clear(); lastHits = emptyList(); log.removeAllViews(); log.minimumHeight = 0
        buttonColumn().forEach { it.nextFocusRightId = View.NO_ID }
        refreshHint(); addAssistant(greeting())
    }

    /** Find & Customize: the guide, programs and personalizing, spoken or typed. */
    private fun askFind() {
        if (listening) { recognizer?.stopListening(); return }
        if (busy) return
        AlertDialog.Builder(this).setTitle(FIND_LABEL)
            .setItems(arrayOf("Speak my request", "Type my request")) { _, i ->
                if (i == 0) onSpeak() else askTyped()
            }.show()
    }

    /** Ask Me Anything: a general question, spoken or typed. */
    private fun askKnowledge() {
        if (listening) { recognizer?.stopListening(); return }
        if (!hasAi()) { toast("Ask Me Anything needs an AI service. Set one up in Settings > AI assistant."); return }
        if (busy) return
        AlertDialog.Builder(this).setTitle(ASK_LABEL)
            .setItems(arrayOf("Speak my question", "Type my question")) { _, i ->
                if (i == 0) onSpeak(forKnowledge = true) else askTyped(forKnowledge = true)
            }.show()
    }

    private fun askTyped(forKnowledge: Boolean = false) {
        val input = EditText(this).apply {
            hint = if (forKnowledge) "What do you want to know?" else "A show, a question or a change"; setSingleLine()
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        val dlg = AlertDialog.Builder(this).setTitle(if (forKnowledge) ASK_LABEL else FIND_LABEL).setView(box)
            .setPositiveButton("Ask", null).setNegativeButton("Cancel", null).create()
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dlg.show()
        fun go() { val t = input.text.toString().trim(); if (t.isNotEmpty()) { dlg.dismiss(); if (forKnowledge) submitKnowledge(t) else submit(t) } }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { go() }
        input.setOnEditorActionListener { v, _, _ ->
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(v.windowToken, 0)
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
            true
        }
        input.clearFocus()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
    }

    // ------------------------------------------------------------ voice

    private fun onSpeak(forKnowledge: Boolean = false) {
        if (listening) { recognizer?.stopListening(); return }
        askingKnowledge = forKnowledge
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Voice input is not available on this device. Choose to type instead."); return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO); return
        }
        startListening()
    }

    /** The button that shows "Listening...": the one the question belongs to. */
    private fun spokenButton() = if (askingKnowledge) knowBtn else findBtn

    private fun restoreLabels() { findBtn.text = FIND_LABEL; knowBtn.text = ASK_LABEL }

    private fun startListening() {
        recognizer?.destroy()
        restoreLabels()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { r ->
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { listening = true; spokenButton().text = "Listening..." }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { spokenButton().text = "Working..." }
                override fun onError(error: Int) {
                    listening = false; restoreLabels()
                    toast(when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I did not catch that. Try again."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice recognition needs an internet connection."
                        else -> "Voice input failed. Choose to type instead."
                    })
                }
                override fun onResults(results: Bundle?) {
                    listening = false; restoreLabels()
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!text.isNullOrBlank()) { if (askingKnowledge) submitKnowledge(text) else submit(text) }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        ?.let { hint.text = "\"$it\"" }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        }
    }

    override fun onAssistKey() { onSpeak() }       // the mic button on the remote is Find & Customize, spoken

    override fun onDestroy() { recognizer?.destroy(); super.onDestroy() }

    // ------------------------------------------------------------ asking

    private fun submit(text: String) {
        if (busy) return
        busy = true
        refreshHint()
        addUser(text)
        val question = log.getChildAt(log.childCount - 1)
        thinking = addLine("Working on it...", palette.textDim, follow = false)
        showFromTop(question)
        changes.clear()
        lifecycleScope.launch {
            var reply = ""
            var hits: List<GuideSearch.Hit> = emptyList()
            try {
                if (GuideHolder.guide == null) GuideLoader.load(this@AssistantActivity)
                if (hasAi()) { reply = askAi(text); hits = lastHits }
                else { val starred = favoriteUrls()
                    hits = (GuideSearch.findChannels(this@AssistantActivity, text, 6, starred) +
                        GuideSearch.search(this@AssistantActivity, text, favorites = starred))
                    .distinctBy { it.channel.streamUrl + "@" + it.program.startMillis }; lastHits = hits
                    reply = if (hits.isEmpty()) "Nothing in the next 24 hours matched. Try fewer words, or set up an AI service for plain-language search."
                    else "Found ${hits.size} match" + (if (hits.size == 1) "" else "es") + ":" }
            } catch (e: Exception) { reply = e.message ?: "Something went wrong." }
            thinking?.let { log.removeView(it) }; thinking = null
            addAssistant(reply, follow = false)
            addCards(hits, question)
            busy = false
            if (changes.isNotEmpty()) confirmChanges()
        }
    }

    private suspend fun favoriteUrls(): Set<String> =
        com.example.livetv.data.local.AppDatabase.get(this).favoriteDao().allUrls().toSet()

    private suspend fun askAi(text: String): String {
        val ai = AiProviders.create(this)
        AiProviders.ensureModel(this, ai)
        trimHistory()
        lastHits = emptyList()
        turnStarts += history.size
        history += ai.userTurn(text)
        val system = "You are the assistant inside Sloth TV, a live TV app. Help the user find things to watch in their TV guide. " +
            "For anything about what to watch, use the search_guide tool; never guess what is on. Times are the user's local time. " +
            "Questions about the guide or a program (when it is on, which channel, what is on a channel, what it is about) " +
            "are answered from the search results too. For general questions that " +
            "are not about TV or this app, tell the user to choose Ask Me Anything. " +
            "The user may instead ask to personalize the app: themes, colors, layout, order; showing, hiding, renaming and " +
            "moving groups; renaming, hiding, bringing back, favoriting and moving channels; sorting the guide (the guide_sorting setting); and cleaning up " +
            "favorite channel names; colors beyond the ready-made themes (set_custom_theme with any two hex colors; look_up_colors " +
            "finds a team's or brand's colors); adding a public EPG (guide listings) source to a playlist (look_up_epg_sources " +
            "finds files; add_epg_source asks the user to confirm adding one); and arranging menu buttons (move_button, show_or_hide_button, reset_menu_buttons; " +
            "list_menu_buttons shows what is where). For that, do not search the guide: use the matching tool (list_app_settings then " +
            "change_app_setting for settings). If a tool says several channels match, ask which one. " +
            "Any setting in list_app_settings may be changed, including playback, recording, reminder and guide update settings. " +
            "Recordings: list_recordings, schedule_recording and cancel_recording. " +
            "Nothing changes until the user confirms on screen, so never say it is done; say you have asked them to confirm. " +
            "If something is not in those lists (including anything about playlists, logins, PIN or parental locks, or deleting " +
            "finished recordings), say you cannot change it here. New features need a change to the app's code, which is made " +
            "on a computer with the source code, not from the TV. " +
            "How to answer a TV question: the first sentence gives the direct answer with the program title, the channel name " +
            "and the time, for example \"The next news is Eyewitness News on ABC (KABC) Los Angeles today at 11:00 PM.\" " +
            "Never answer only that several are on. Results marked favorite are the user's favorite channels: when any " +
            "of them fits, lead with it and say it is a favorite. Then add useful detail in one to three more sentences: " +
            "when it ends, what it is about (from the description), and up to two other good choices, each with channel and " +
            "time. Stay on what was asked. Plain text only. The app also shows the results as selectable cards, so do not " +
            "list more than those. If the question could mean many different stations, still answer with the best one, " +
            "then say naming a city or station will narrow it. " +
            "For 'next' or 'when' questions set upcoming_only to true (and to_hours up to 168 if nothing is found soon); " +
            "if the result has anything in on_now that fits (favorites especially), say first that it is on right now " +
            "and when it ends, then give the next one. " +
            "Be fast: make as few tool calls as possible, ideally one. For a topic such as cooking or football, put several " +
            "related words in one query separated by | (for example cooking|food|chef|baking) instead of making more calls, " +
            "and when you need several searches request them together in the same turn. Only mention programs that a search actually " +
            "returned. If nothing matches, try one broader search (related terms, a wider time window) before giving up. Current time: " +
            java.text.SimpleDateFormat("EEEE, MMMM d, yyyy h:mm a zzz", java.util.Locale.getDefault()).format(Date())
        val found = LinkedHashMap<String, GuideSearch.Hit>()
        val favorites = favoriteUrls()
        val showNumbers = com.example.livetv.settings.SettingsStore(this).getBool("guide_show_numbers", false)
        val channelActions = com.example.livetv.ai.ChannelActions(this, favorites, changes)
        val layoutActions = com.example.livetv.ai.LayoutActions(this, changes)
        val recordingActions = com.example.livetv.ai.RecordingActions(this, channelActions, changes)
        val answer = ai.chat(history, system) { name, args ->
            when (name) {
                "search_guide" -> {
                    val hits = GuideSearch.search(
                        this, args.optString("query").takeIf { it.isNotBlank() },
                        group = args.optString("group").takeIf { it.isNotBlank() },
                        channel = args.optString("channel").takeIf { it.isNotBlank() },
                        fromHours = if (args.has("from_hours")) args.optDouble("from_hours") else null,
                        toHours = if (args.has("to_hours")) args.optDouble("to_hours") else null,
                        airingNow = args.optBoolean("airing_now", false),
                        limit = args.optInt("limit", 12),
                        upcomingOnly = args.optBoolean("upcoming_only", false),
                        favorites = favorites
                    )
                    for (h in hits) found.putIfAbsent(h.channel.streamUrl + "@" + h.program.startMillis, h)
                    val result = GuideSearch.toJson(hits, showNumbers)
                    // "When is the next...": one that has just started matters as much as the next one.
                    if (args.optBoolean("upcoming_only", false)) {
                        val now = GuideSearch.search(
                            this, args.optString("query").takeIf { it.isNotBlank() },
                            group = args.optString("group").takeIf { it.isNotBlank() },
                            channel = args.optString("channel").takeIf { it.isNotBlank() },
                            airingNow = true, limit = 3, favorites = favorites
                        )
                        for (h in now) found.putIfAbsent(h.channel.streamUrl + "@" + h.program.startMillis, h)
                        result.put("on_now", GuideSearch.toJson(now, showNumbers).getJSONArray("results"))
                    }
                    result
                }
                "find_channels" -> {
                    val hits = GuideSearch.findChannels(this, args.optString("name"), args.optInt("limit", 12), favorites)
                    for (h in hits) found.putIfAbsent(h.channel.streamUrl + "@" + h.program.startMillis, h)
                    GuideSearch.toJson(hits, showNumbers)
                }
                "list_groups" -> JSONObject().put("groups", JSONArray(GuideSearch.groups(this).take(80)))
                "list_app_settings" -> com.example.livetv.ai.Personalize.listSettings(this)
                "change_app_setting" -> com.example.livetv.ai.Personalize.requestSetting(
                    this, args.optString("setting"), args.optString("value"), changes)
                "show_or_hide_group" -> com.example.livetv.ai.Personalize.requestGroupVisibility(
                    this, args.optString("group"), args.optBoolean("visible", true), changes)
                "rename_group" -> com.example.livetv.ai.Personalize.requestGroupRename(
                    this, args.optString("group"), args.optString("new_name"), changes)
                "set_custom_theme" -> com.example.livetv.ai.Personalize.requestCustomTheme(
                    args.optString("background"), args.optString("accent"), args.optString("name"), changes)
                "look_up_colors" -> lookUpColors(ai, args.optString("subject"))
                "look_up_epg_sources" -> lookUpEpgSources(ai, args.optString("for_what"))
                "add_epg_source" -> com.example.livetv.ai.EpgActions.request(
                    this, args.optString("url"), args.optString("playlist"), changes)
                "rename_channel" -> channelActions.rename(args.optString("channel"), args.optString("new_name"), args.optString("playlist"))
                "hide_channel" -> channelActions.hide(args.optString("channel"), args.optString("playlist"))
                "unhide_channel" -> channelActions.unhide(args.optString("channel"))
                "set_favorite" -> channelActions.setFavorite(args.optString("channel"), args.optBoolean("favorite", true), args.optString("playlist"))
                "move_channel" -> channelActions.move(args.optString("channel"), args.optString("list"), args.optString("playlist"),
                    args.optString("position"), args.optString("other"))
                "move_group" -> channelActions.moveGroup(args.optString("group"), args.optString("position"))
                "list_recordings" -> recordingActions.list()
                "schedule_recording" -> recordingActions.schedule(args.optString("channel"), args.optString("playlist"),
                    args.optString("date"), args.optString("start"), args.optString("stop"), args.optString("name"))
                "cancel_recording" -> recordingActions.cancel(args.optLong("id", -1), args.optBoolean("series", false))
                "list_menu_buttons" -> layoutActions.list()
                "move_button" -> layoutActions.move(args.optString("button"), args.optString("menu"),
                    args.optString("position"), args.optString("other"))
                "show_or_hide_button" -> layoutActions.setVisible(args.optString("button"), args.optString("menu"),
                    args.optBoolean("visible", true))
                "reset_menu_buttons" -> layoutActions.reset()
                "clean_up_names" -> channelActions.cleanUpNames(args.optJSONArray("keep_prefixes"), args.optJSONArray("also_remove"))
                else -> JSONObject().put("error", "unknown tool $name")
            }
        }
        // Cards for what the assistant looked at: favorites first, then on now, then by start time.
        val now = System.currentTimeMillis()
        lastHits = found.values.sortedWith(compareBy({ !it.favorite }, { !it.program.isLiveAt(now) }, { it.program.startMillis }))
            .take(MAX_CARDS)
        return ai.note?.let { "$answer\n($it)" } ?: answer
    }

    /** The colors of something, found on the web where the AI service can search it (otherwise from what it knows). */
    private suspend fun lookUpColors(ai: com.example.livetv.ai.AiProvider, subject: String): JSONObject {
        if (subject.isBlank()) return JSONObject().put("error", "Say what the colors are for.")
        return try {
            val history = mutableListOf(ai.userTurn("What are the official colors of: $subject? Give the main colors as hex codes, " +
                "name each one, and say which is the dark base color and which is the bright highlight color."))
            val system = "Answer in at most four short lines. Hex codes like #552583. No other text."
            JSONObject().put("colors", ai.answer(history, system).text)
        } catch (e: Exception) {
            JSONObject().put("error", "Could not look it up. Use the colors you know, or ask the user for hex codes.")
        }
    }

    /** Public EPG files (XMLTV) for a country or kind of channel, found on the web where the AI service can search. */
    private suspend fun lookUpEpgSources(ai: com.example.livetv.ai.AiProvider, forWhat: String): JSONObject {
        val what = forWhat.trim().take(80).ifBlank { "US channels" }
        return try {
            val history = mutableListOf(ai.userTurn("Find up to 5 public, free XMLTV guide (EPG) files for: $what. " +
                "Only direct links to .xml or .xml.gz files, as full https addresses, one per line, each with a few words about what it covers. " +
                "No login or paid sources."))
            val system = "Answer with at most five short lines. Full https links only. No other text."
            JSONObject().put("sources", ai.answer(history, system).text)
                .put("note", "Check each address ends in .xml or .xml.gz. add_epg_source asks the user to confirm.")
        } catch (e: Exception) {
            JSONObject().put("error", "Could not look it up. Ask the user for an EPG address.")
        }
    }

    // ------------------------------------------------------------ general knowledge

    private fun submitKnowledge(text: String) {
        if (busy) return
        busy = true
        refreshHint()
        addUser(text)
        val question = log.getChildAt(log.childCount - 1)
        thinking = addLine("Thinking...", palette.textDim, follow = false)
        showFromTop(question)
        lifecycleScope.launch {
            var answer: com.example.livetv.ai.KnowledgeAnswer? = null
            var problem = ""
            try {
                val ai = AiProviders.create(this@AssistantActivity)
                AiProviders.ensureModel(this@AssistantActivity, ai)
                if (knowledge.size > 20) knowledge.clear()
                val start = knowledge.size
                knowledge += ai.userTurn(text)
                try { answer = ai.answer(knowledge, knowledgePrompt()) }
                catch (e: Exception) { while (knowledge.size > start) knowledge.removeAt(knowledge.size - 1); throw e }
            } catch (e: Exception) {
                problem = e.message ?: "Something went wrong."
            }
            thinking?.let { log.removeView(it) }; thinking = null
            val a = answer
            if (a == null) { addAssistant(problem, follow = false); showFromTop(question) } else showAnswer(a, question)
            busy = false
        }
    }

    private fun knowledgePrompt() = "You answer general questions inside a TV app; the answer is read on a television. " +
        "Lead with the direct answer in the first sentence, then give useful detail in a few short paragraphs " +
        "(about 120 to 250 words in all). Plain text only: no Markdown, no tables, no links. " +
        "Stay on exactly what was asked, with specific names, dates and figures rather than generalities. " +
        "No filler and no closing offers. " +
        "Never open with a disclaimer. Only if the facts may have changed recently and you could not check them, " +
        "add one short sentence saying so at the very end. Today is " +
        java.text.SimpleDateFormat("EEEE, MMMM d, yyyy", java.util.Locale.US).format(Date()) + "."

    /** The full answer, starting at the question; it is highlighted so Up and Down scroll through it. */
    private fun showAnswer(a: com.example.livetv.ai.KnowledgeAnswer, question: View) {
        addAssistant(a.text, follow = false)
        val view = log.getChildAt(log.childCount - 1) as TextView
        makeReadable(view, knowBtn)
        addLine((if (a.searched) "Checked with a web search." else
            "From the AI's own memory, not checked online (your AI key does not include web search), so recent changes " +
            "may be missing.") + "   Up / Down to scroll, Left for the buttons.", palette.textDim, follow = false).textSize = 13f
        view.requestFocus()
        showFromTop(question)
    }

    /** A long text that can be highlighted, so Up and Down scroll through it and Left goes back to [from]. */
    private fun makeReadable(view: TextView, from: Button) {
        val d = resources.displayMetrics.density
        view.id = View.generateViewId()
        view.isFocusable = true
        view.setLineSpacing(0f, 1.15f)
        view.background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply {
                setColor(0x1AFFFFFF); setStroke((2 * d).toInt(), palette.accent); cornerRadius = 8 * d
            })
        }
        view.nextFocusLeftId = from.id
        buttonColumn().forEach { it.nextFocusRightId = view.id }
    }

    // ------------------------------------------------------------ FAQ

    private fun showFaq() {
        if (busy) return
        log.removeAllViews(); log.minimumHeight = 0
        val provider = if (hasAi()) AiProviders.label(AiSettings.provider(this)) else null
        val view = addLine(com.example.livetv.ai.SlothFaq.text(provider, com.example.livetv.ai.AiUsage.todayText()), palette.text, follow = false)
        view.textSize = 16f
        makeReadable(view, faqBtn)
        view.requestFocus()
        scroll.postDelayed({ scroll.scrollTo(0, 0) }, 150)      // start reading at the top
    }

    // ------------------------------------------------------------ personalizing

    /** Nothing SLOTH asked for happens until the user chooses Apply here. */
    private fun confirmChanges() {
        val asked = changes.toList()
        changes.clear()
        // Channel and group names come from the provider: shown as single, shortened lines, so one cannot push the others off.
        fun line(text: String) = text.replace(Regex("[\\u0000-\\u001F\\u007F\\u2028\\u2029]+"), " ").take(160)
        val dialog = AlertDialog.Builder(this).setTitle("SLOTH wants to change")
            .setMessage(asked.joinToString("\n") { line(it.description) } +
                if (asked.any { it.permanent }) "\n\nA cancelled or stopped recording can't be brought back with Undo." else "")
            .setPositiveButton("Apply") { _, _ ->
                // Recording a blocked channel asks for the PIN, as it does in the guide.
                val blocked = asked.mapNotNull { it.lockedUrl }
                    .firstOrNull { com.example.livetv.data.ChannelPrefs.needsPin(this, it) }
                if (blocked == null) applyChanges(asked, ::line)
                else PinDialog.guard(this, blocked) { applyChanges(asked, ::line) }
            }
            .setNegativeButton("Cancel") { _, _ -> addAssistant("Nothing was changed.") }
            .show()
        // One press of OK applies a change (Undo follows). It starts on Cancel when there is no Undo, and for a long batch:
        // that is more than was asked for.
        val careful = asked.size > 5 || asked.any { it.permanent }
        dialog.getButton(if (careful) AlertDialog.BUTTON_NEGATIVE else AlertDialog.BUTTON_POSITIVE).requestFocus()
    }

    private fun applyChanges(asked: List<com.example.livetv.ai.Personalize.Change>, line: (String) -> String) {
        lifecycleScope.launch {
            val done = ArrayList<String>()
            val undo = ArrayList<() -> Unit>()
            for (change in asked) {
                try {
                    val takeBack = change.apply(this@AssistantActivity)
                    if (!change.permanent) undo += takeBack
                    done += line(change.description)
                }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { addAssistant("Not done: ${line(change.description)}. ${e.message.orEmpty()}") }
            }
            if (done.isEmpty()) return@launch
            repaint()
            // A new or removed favorite may leave names to tidy, as it does elsewhere in the app.
            if (done.any { "favorites:" in it }) NameCleanup.offer(this@AssistantActivity)
            addAssistant("Done: " + done.joinToString("; "))
            if (undo.isNotEmpty()) addUndo(undo)
        }
    }

    private fun addUndo(undo: List<() -> Unit>) {
        val d = resources.displayMetrics.density
        val button = TextView(this).apply {
            id = View.generateViewId()
            text = "Undo that change"; textSize = 16f; tag = "card"
            isFocusable = true; isClickable = true
            background = palette.rowBackground(8 * d); setTextColor(palette.titleColors())
            val p = (12 * d).toInt(); setPadding(p, p / 2 + 2, p, p / 2 + 2)
            nextFocusLeftId = findBtn.id
            setOnClickListener {
                undo.asReversed().forEach { it() }
                log.removeView(this)
                buttonColumn().forEach { it.nextFocusRightId = View.NO_ID }
                repaint()
                addAssistant("Undone.")
                findBtn.requestFocus()
            }
        }
        log.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        buttonColumn().forEach { it.nextFocusRightId = button.id }
        button.requestFocus()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** Take up new colors or transparency without losing the conversation. */
    private fun repaint() {
        palette = Themes.current(this)
        val d = resources.displayMetrics.density
        panelView.setBackgroundColor(palette.groupsPanel(Themes.panelAlpha(this)))
        titleView.setTextColor(palette.text)
        hint.setTextColor(palette.textDim)
        buttonColumn().forEach { it.background = palette.rowBackground(8 * d); it.setTextColor(palette.titleColors()) }
        for (i in 0 until log.childCount) {
            val v = log.getChildAt(i) as? TextView ?: continue
            when (v.tag) {
                "card" -> { v.background = palette.rowBackground(8 * d); v.setTextColor(palette.titleColors()) }
                "accent" -> v.setTextColor(palette.accent)
                "dim" -> v.setTextColor(palette.textDim)
                else -> v.setTextColor(palette.text)
            }
        }
    }

    // ------------------------------------------------------------ what to do with a result

    private fun programMenu(h: GuideSearch.Hit) {
        val now = System.currentTimeMillis()
        val p = h.program
        val live = p.isLiveAt(now)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (h.channelOnly) {
            options += "Watch now" to {
                WatchActivity.tuneInPlace(h.channel.streamUrl, h.channelName, h.channel.userAgent)
                WatchActivity.clearOverlays(this)
            }
        } else if (live) {
            options += "Watch now" to {
                WatchActivity.tuneInPlace(h.channel.streamUrl, h.channelName, h.channel.userAgent)
                WatchActivity.clearOverlays(this)
            }
            options += "Record now until it ends" to {
                PinDialog.guard(this, h.channel.streamUrl) { RecordUi.untilProgramEnd(this, h.channel, p.title, p.stopMillis) }
            }
        } else if (p.startMillis > now) {
            options += "Remind me" to {
                val ok = Reminders.schedule(this, h.channel, h.channelName, p)
                toast(if (ok) "Reminder set for ${GuideSearch.whenText(p)}" else "That program has already started")
            }
            options += "Record this program" to {
                PinDialog.guard(this, h.channel.streamUrl) {
                    lifecycleScope.launch {
                        val id = RecordingManager(this@AssistantActivity).schedule(h.channel, p.title, p.startMillis, p.stopMillis)
                        toast(when {
                            id >= 0 -> "Recording scheduled: ${p.title}"
                            id == RecordingManager.NO_CONNECTION -> "No free connection: another recording is already set for that time"
                            else -> "Already scheduled"
                        })
                    }
                }
            }
            options += "Watch this channel now" to {
                WatchActivity.tuneInPlace(h.channel.streamUrl, h.channelName, h.channel.userAgent)
                WatchActivity.clearOverlays(this)
            }
        } else { toast("That program has already ended"); return }
        AlertDialog.Builder(this).setTitle(p.title)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }.show()
    }
}
