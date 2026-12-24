package com.example.livetv.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A general-knowledge answer. [searched]: the service looked it up on the web, so it is up to date. */
class KnowledgeAnswer(val text: String, val searched: Boolean)

/** One AI service the assistant can talk to. Each keeps its own chat history format. */
interface AiProvider {
    var model: String
    suspend fun listModels(): List<String>
    suspend fun autoModel(): String = listModels().firstOrNull() ?: throw GeminiClient.ApiError("No models are available for this account")
    suspend fun ping(): String
    /** Something the user should know about the last answer (for example a fallback to another model). */
    val note: String? get() = null
    /** A user message in this provider's own history format. */
    fun userTurn(text: String): JSONObject
    /** Runs the conversation (and any tool calls) until the model answers in text. */
    suspend fun chat(history: MutableList<JSONObject>, system: String, runTool: suspend (String, JSONObject) -> JSONObject): String
    /** A general question (no TV guide involved), using the service's web search where it has one. */
    suspend fun answer(history: MutableList<JSONObject>, system: String): KnowledgeAnswer
}

/** The tools the assistant may use, described once and converted for each service. */
object AiTools {

    data class Spec(val name: String, val description: String, val params: JSONObject)

    private fun p(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)

    val specs = listOf(
        Spec("search_guide",
            "Search the user's TV guide for programs. Returns matching programs with channel, time and description.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("query", p("string", "Keywords: show title, sport, team, league, genre word or actor. Separate alternatives with | (for example cooking|food|chef|baking) to match any of them. Leave empty to list everything in the time window."))
                .put("group", p("string", "Only channels whose group name contains this text (see list_groups)."))
                .put("channel", p("string", "Only channels whose name contains this text."))
                .put("from_hours", p("number", "Window start, hours from now (default 0, can be negative down to -1)."))
                .put("to_hours", p("number", "Window end, hours from now (default 24, max 336 = 2 weeks)."))
                .put("airing_now", p("boolean", "Only programs on right now."))
                .put("upcoming_only", p("boolean", "Only programs that have not started yet. Use for 'when is the next...' questions."))
                .put("limit", p("integer", "Maximum results (default 12, max 30)")))),
        Spec("find_channels",
            "Find TV channels by name (for example 'ESPN' or 'food network'), including channels with no guide data.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("name", p("string", "Words from the channel name."))
                .put("limit", p("integer", "Maximum results (default 12, max 30)")))),
        Spec("list_groups", "List the names of the channel groups, to help choose a group filter.",
            JSONObject().put("type", "object").put("properties", JSONObject())),
        Spec("list_app_settings", "List the look and layout settings the user may change, with current values and choices.",
            JSONObject().put("type", "object").put("properties", JSONObject())),
        Spec("change_app_setting", "Ask the user to confirm a change to one setting. Use list_app_settings first.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("setting", p("string", "The setting's name from list_app_settings."))
                .put("value", p("string", "One of its choices.")))
                .put("required", JSONArray().put("setting").put("value"))),
        Spec("show_or_hide_group", "Ask the user to confirm showing or hiding a channel group, or an All channels list.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("group", p("string", "Group name. For an All channels list say \"All channels\" plus the playlist name, \"shared\" or \"every\"."))
                .put("visible", p("boolean", "true to show, false to hide.")))
                .put("required", JSONArray().put("group").put("visible"))),
        Spec("rename_channel", "Ask the user to confirm renaming one channel. An empty new_name restores the provider's name.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("channel", p("string", "The channel's current name."))
                .put("new_name", p("string", "The new name."))
                .put("playlist", p("string", "Playlist name, only if the user says one.")))
                .put("required", JSONArray().put("channel").put("new_name"))),
        Spec("hide_channel", "Ask the user to confirm hiding one channel from the guide and lists.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("channel", p("string", "Channel name."))
                .put("playlist", p("string", "Playlist name, only if the user says one.")))
                .put("required", JSONArray().put("channel"))),
        Spec("unhide_channel", "Ask the user to confirm bringing back a hidden channel.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("channel", p("string", "Name of the hidden channel (empty to list them).")))
                .put("required", JSONArray().put("channel"))),
        Spec("set_favorite", "Ask the user to confirm adding or removing a favorite.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("channel", p("string", "Channel name."))
                .put("favorite", p("boolean", "true to add, false to remove."))
                .put("playlist", p("string", "Playlist name, only if the user says one.")))
                .put("required", JSONArray().put("channel").put("favorite"))),
        Spec("move_channel", "Ask the user to confirm moving one channel within a list (the order used in the guide and by Up/Down).",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("channel", p("string", "Channel to move."))
                .put("position", p("string", "top, bottom, before or after."))
                .put("other", p("string", "For before/after: the channel it goes next to."))
                .put("list", p("string", "favorites (default), all, or a group name."))
                .put("playlist", p("string", "Playlist name; leave empty unless the user says one.")))
                .put("required", JSONArray().put("channel").put("position"))),
        Spec("move_group", "Ask the user to confirm moving a channel group to the top or bottom of its playlist's groups.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("group", p("string", "Group name."))
                .put("position", p("string", "top or bottom.")))
                .put("required", JSONArray().put("group").put("position"))),
        Spec("clean_up_names", "Suggest shorter names for the favorite channels (drops category prefixes like US: or SPORTS:, HD, EAST, WEST) and ask the user to confirm.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("keep_prefixes", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                    .put("description", "Prefixes the user wants kept, such as NBA."))
                .put("also_remove", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                    .put("description", "Further prefixes or end words the user wants removed, such as 4K.")))),
        Spec("list_menu_buttons", "List the buttons of the main menu and the two bottom menus, in order, with hidden ones.",
            JSONObject().put("type", "object").put("properties", JSONObject())),
        Spec("move_button", "Ask the user to confirm moving a menu button: within a menu, or from one bottom menu to the other.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("button", p("string", "The button, for example Favorite, Record, PiP, TV guide, Recordings."))
                .put("menu", p("string", "Where it should be: first (the first bottom menu, OK on live TV), second (the second bottom menu, OK then Down) or main (the side menu). Leave empty to keep it in its menu."))
                .put("position", p("string", "first, last, before or after. Leave empty if the user does not say where."))
                .put("other", p("string", "For before/after: the button it goes next to.")))
                .put("required", JSONArray().put("button"))),
        Spec("show_or_hide_button", "Ask the user to confirm hiding or showing a menu button.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("button", p("string", "The button's name."))
                .put("visible", p("boolean", "true to show, false to hide."))
                .put("menu", p("string", "main, first or second; needed only when the name is in two menus.")))
                .put("required", JSONArray().put("button").put("visible"))),
        Spec("reset_menu_buttons", "Ask the user to confirm putting all menu buttons back where they started.",
            JSONObject().put("type", "object").put("properties", JSONObject())),
        Spec("set_custom_theme", "Ask the user to confirm a custom color theme made from any two colors: a background and an accent. " +
            "Use it when the user wants colors the ready-made themes do not have (a team, a brand, a mood, \"forest green\"). " +
            "Choose the colors yourself from what you know; if you are not sure what a team or brand uses, call look_up_colors first.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("background", p("string", "Main panel color as hex, for example #0B1A4D. Dark colors suit TV best; the app picks readable text."))
                .put("accent", p("string", "Highlight color as hex, for example #26C6DA."))
                .put("name", p("string", "A short name for what the user asked, for example Lakers.")))
                .put("required", JSONArray().put("background").put("accent"))),
        Spec("look_up_colors", "Look up the colors of a team, brand, place or idea on the web, to use in set_custom_theme. Returns hex colors.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("subject", p("string", "What the colors are for, for example \"Los Angeles Lakers\".")))
                .put("required", JSONArray().put("subject"))),
        Spec("look_up_epg_sources", "Look up public XMLTV guide (EPG) files on the web that can fill in channels a playlist's own guide lacks. Returns addresses.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("for_what", p("string", "A country or kind of channel, for example \"UK channels\" or \"US local stations\".")))
                .put("required", JSONArray().put("for_what"))),
        Spec("add_epg_source", "Ask the user to confirm adding a public EPG (XMLTV, .xml or .xml.gz) address to a playlist, to fill in more of its guide. " +
            "Only for addresses the user gave or look_up_epg_sources returned.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("url", p("string", "The full https address of the .xml or .xml.gz file."))
                .put("playlist", p("string", "The playlist's name; leave empty when the user has only one.")))
                .put("required", JSONArray().put("url"))),
        Spec("list_recordings", "List the recordings that are scheduled or running, and the series being recorded.",
            JSONObject().put("type", "object").put("properties", JSONObject())),
        Spec("schedule_recording", "Ask the user to confirm recording a channel between two clock times, with or without guide data " +
            "(for example a pay-per-view event). For a program in the guide, search_guide first and use its times.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("channel", p("string", "Channel name."))
                .put("start", p("string", "Start time, 24-hour HH:mm, local."))
                .put("stop", p("string", "Stop time, 24-hour HH:mm. Earlier than the start means the next day."))
                .put("date", p("string", "Day it starts, yyyy-MM-dd. Leave empty for the next time the clock reads the start time."))
                .put("name", p("string", "A name for the recording, such as the event."))
                .put("playlist", p("string", "Playlist name, only if the user says one.")))
                .put("required", JSONArray().put("channel").put("start").put("stop"))),
        Spec("cancel_recording", "Ask the user to confirm cancelling a scheduled or running recording, or stopping a series. " +
            "Use list_recordings first. Finished recordings cannot be deleted here.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("id", p("integer", "The id from list_recordings."))
                .put("series", p("boolean", "true when the id is a series id.")))
                .put("required", JSONArray().put("id"))),
        Spec("rename_group", "Ask the user to confirm renaming a channel group.",
            JSONObject().put("type", "object").put("properties", JSONObject()
                .put("group", p("string", "Current group name."))
                .put("new_name", p("string", "The new name.")))
                .put("required", JSONArray().put("group").put("new_name")))
    )

    fun gemini(): JSONArray = JSONArray().put(JSONObject().put("functionDeclarations", JSONArray().also { a ->
        specs.forEach { a.put(JSONObject().put("name", it.name).put("description", it.description).put("parameters", it.params)) }
    }))

    fun openAi(): JSONArray = JSONArray().also { a ->
        specs.forEach { a.put(JSONObject().put("type", "function").put("function",
            JSONObject().put("name", it.name).put("description", it.description).put("parameters", it.params))) }
    }

    fun anthropic(): JSONArray = JSONArray().also { a ->
        specs.forEach { a.put(JSONObject().put("name", it.name).put("description", it.description).put("input_schema", it.params)) }
    }
}

object AiProviders {

    val ids = listOf("gemini", "anthropic", "openai", "ollama")

    fun label(id: String) = when (id) {
        "gemini" -> "Google Gemini"
        "anthropic" -> "Anthropic Claude"
        "openai" -> "OpenAI"
        "ollama" -> "Ollama (your own server)"
        else -> id
    }

    fun keyHelp(id: String) = when (id) {
        "gemini" -> "Free keys at aistudio.google.com/apikey"
        "anthropic" -> "Get a key at console.anthropic.com (paid API)"
        "openai" -> "Get a key at platform.openai.com/api-keys (paid API)"
        else -> ""
    }

    fun privacy(id: String) = if (id == "ollama")
        "Your questions and matching listings go only to your own Ollama server. Your playlist login is never sent."
    else "Your questions and the matching TV listings go to ${label(id)}. Your playlist login and stream addresses are never sent."

    fun configured(ctx: Context): Boolean {
        val id = AiSettings.provider(ctx)
        return if (id == "ollama") AiSettings.url(ctx).isNotBlank() else AiSettings.key(ctx, id).isNotBlank()
    }

    fun create(ctx: Context, id: String = AiSettings.provider(ctx)): AiProvider {
        val model = AiSettings.model(ctx, id)
        return when (id) {
            "anthropic" -> AnthropicClient(AiSettings.key(ctx, id), model)
            "openai" -> OpenAiClient("https://api.openai.com/v1", AiSettings.key(ctx, id), model, ollama = false)
            "ollama" -> OpenAiClient(AiSettings.url(ctx).trimEnd('/') + "/v1", AiSettings.key(ctx, id), model, ollama = true)
            else -> GeminiClient(AiSettings.key(ctx, id), model)
        }
    }

    /** Makes sure a model is chosen (picks one automatically the first time) and returns it. */
    suspend fun ensureModel(ctx: Context, p: AiProvider, id: String = AiSettings.provider(ctx)): String {
        if (p.model.isBlank()) { p.model = p.autoModel(); AiSettings.setModel(ctx, p.model, id) }
        return p.model
    }
}
