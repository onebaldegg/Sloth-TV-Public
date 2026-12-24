package com.example.livetv.data

/**
 * Holds the most recently loaded Guide in memory so other screens (EPG guide,
 * search) can use it without re-fetching. Set by MainActivity after a load.
 *
 * This is deliberately simple process-scoped state; the durable copy lives in Room.
 */
object GuideHolder {
    @Volatile
    var guide: PlaylistRepository.Guide? = null

    /** When [guide] was last fetched from the network (0 = never / from cache). */
    @Volatile
    var loadedAt: Long = 0L
}
