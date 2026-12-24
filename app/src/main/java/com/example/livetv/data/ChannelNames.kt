package com.example.livetv.data

import android.content.Context
import com.example.livetv.model.Channel

/**
 * What a channel saved with a recording or schedule is called now, after any renaming. Build it once per list: it
 * indexes every channel.
 */
class ChannelNames(channels: List<Channel>, private val nameNow: (Channel) -> String) {

    private val byUrl by lazy { channels.associateBy { it.streamUrl } }
    private val byProviderName by lazy { channels.groupBy { it.name } }

    /**
     * By the channel's address when it was saved. Without one (older recordings), by the provider's name, if every
     * channel of that name is now called the same. Otherwise [saved] as it was.
     */
    fun current(url: String?, saved: String): String {
        url?.let { u -> byUrl[u]?.let { return nameNow(it) } }
        return byProviderName[saved]?.map(nameNow)?.distinct()?.singleOrNull() ?: saved
    }

    companion object {
        fun from(context: Context): ChannelNames {
            val overrides = ChannelOverrides.get(context)
            return ChannelNames(GuideHolder.guide?.channels.orEmpty()) { overrides.name(it) }
        }
    }
}
