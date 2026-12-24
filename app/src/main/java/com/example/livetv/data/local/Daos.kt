package com.example.livetv.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.livetv.data.UrlVault

@Dao
interface ChannelDao {

    @Query("SELECT * FROM channels WHERE accountKey = :accountKey ORDER BY name")
    suspend fun rawForAccount(accountKey: String): List<ChannelEntity>

    suspend fun forAccount(accountKey: String): List<ChannelEntity> =
        rawForAccount(accountKey).map { it.copy(streamUrl = UrlVault.open(it.streamUrl)) }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun rawUpsertAll(channels: List<ChannelEntity>)

    suspend fun upsertAll(channels: List<ChannelEntity>) =
        rawUpsertAll(channels.map { it.copy(streamUrl = UrlVault.seal(it.streamUrl)) })

    @Query("DELETE FROM channels WHERE accountKey = :accountKey")
    suspend fun clearAccount(accountKey: String)

    @androidx.room.Transaction
    suspend fun replaceForAccount(accountKey: String, channels: List<ChannelEntity>) {
        clearAccount(accountKey)
        upsertAll(channels)
    }
}

@Dao
interface FavoriteDao {

    @Query("SELECT streamUrl FROM favorites")
    suspend fun rawAllUrls(): List<String>

    suspend fun allUrls(): List<String> = rawAllUrls().map { UrlVault.open(it) }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun rawAdd(favorite: FavoriteEntity)

    suspend fun add(favorite: FavoriteEntity) = rawAdd(FavoriteEntity(UrlVault.seal(favorite.streamUrl)))

    @Query("DELETE FROM favorites WHERE streamUrl = :streamUrl")
    suspend fun rawRemove(streamUrl: String)

    suspend fun remove(streamUrl: String) = rawRemove(UrlVault.seal(streamUrl))
}

@Dao
interface RecordingDao {

    @Insert
    suspend fun insert(recording: RecordingEntity): Long

    @Query("UPDATE recordings SET status = :status, endMillis = :endMillis WHERE id = :id")
    suspend fun finish(id: Long, status: String, endMillis: Long)

    @Query("SELECT * FROM recordings ORDER BY startMillis DESC")
    suspend fun all(): List<RecordingEntity>

    @Query("SELECT * FROM recordings WHERE status = 'RUNNING'")
    suspend fun running(): List<RecordingEntity>

    @Delete
    suspend fun delete(recording: RecordingEntity)
}

@Dao
interface ScheduleDao {

    @Insert
    suspend fun rawInsert(item: ScheduledRecordingEntity): Long

    suspend fun insert(item: ScheduledRecordingEntity): Long = rawInsert(item.copy(streamUrl = UrlVault.seal(item.streamUrl)))

    @Query("SELECT * FROM scheduled_recordings WHERE id = :id")
    suspend fun rawById(id: Long): ScheduledRecordingEntity?

    suspend fun byId(id: Long): ScheduledRecordingEntity? = rawById(id)?.let { it.copy(streamUrl = UrlVault.open(it.streamUrl)) }

    @Query("SELECT * FROM scheduled_recordings ORDER BY startMillis")
    suspend fun rawAll(): List<ScheduledRecordingEntity>

    suspend fun all(): List<ScheduledRecordingEntity> = rawAll().map { it.copy(streamUrl = UrlVault.open(it.streamUrl)) }

    @Query("SELECT * FROM scheduled_recordings WHERE endMillis > :now ORDER BY startMillis")
    suspend fun rawUpcoming(now: Long): List<ScheduledRecordingEntity>

    suspend fun upcoming(now: Long): List<ScheduledRecordingEntity> =
        rawUpcoming(now).map { it.copy(streamUrl = UrlVault.open(it.streamUrl)) }

    @Query("SELECT COUNT(*) FROM scheduled_recordings WHERE streamUrl = :url AND startMillis = :start")
    suspend fun rawCountAt(url: String, start: Long): Int

    suspend fun countAt(url: String, start: Long): Int = rawCountAt(UrlVault.seal(url), start)

    @Query("DELETE FROM scheduled_recordings WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface SeriesDao {

    @Insert
    suspend fun rawInsert(rule: SeriesRuleEntity): Long

    suspend fun insert(rule: SeriesRuleEntity): Long = rawInsert(rule.copy(streamUrl = UrlVault.seal(rule.streamUrl)))

    @Query("SELECT * FROM series_rules")
    suspend fun rawAll(): List<SeriesRuleEntity>

    suspend fun all(): List<SeriesRuleEntity> = rawAll().map { it.copy(streamUrl = UrlVault.open(it.streamUrl)) }

    @Delete
    suspend fun delete(rule: SeriesRuleEntity)
}
