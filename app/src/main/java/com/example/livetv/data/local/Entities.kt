package com.example.livetv.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A cached channel row. We keep a local copy of the channel list so the app opens
 * instantly on restart and still shows channels if the provider is briefly
 * unreachable. Keyed by stream URL (unique per channel within an account).
 */
@Entity(tableName = "channels")
data class ChannelEntity(
    @PrimaryKey val streamUrl: String,
    val accountKey: String,
    val name: String,
    val group: String?,
    val logoUrl: String?,
    val tvgId: String?,
    val userAgent: String?
)

/**
 * A favorite, stored separately so it survives channel-list refreshes. Marking a
 * channel favorite just adds its stream URL here; the UI merges this at display.
 */
@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val streamUrl: String
)

/** A finished or in-progress capture on disk. */
@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val channelName: String,
    val filePath: String,
    val startMillis: Long,
    val endMillis: Long?,     // null while still recording
    val status: String        // RUNNING, COMPLETED, FAILED
) {
    companion object {
        const val RUNNING = "RUNNING"
        const val COMPLETED = "COMPLETED"
        const val FAILED = "FAILED"
    }
}

/** A future recording the user (or a series rule) asked for. */
@Entity(tableName = "scheduled_recordings")
data class ScheduledRecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val channelName: String,
    val streamUrl: String,
    val userAgent: String?,
    val startMillis: Long,    // already includes pre-padding
    val endMillis: Long,      // already includes post-padding
    val seriesRuleId: Long? = null
)

/** "Record every showing of X" — the engine scans the guide and schedules matches. */
@Entity(tableName = "series_rules")
data class SeriesRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val titlePattern: String,     // matched case-insensitively against program titles
    val channelTvgId: String?,    // optional: restrict to one channel
    val channelName: String,
    val streamUrl: String,
    val userAgent: String?
)
