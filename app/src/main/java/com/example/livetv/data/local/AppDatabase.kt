package com.example.livetv.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChannelEntity::class,
        FavoriteEntity::class,
        RecordingEntity::class,
        ScheduledRecordingEntity::class,
        SeriesRuleEntity::class
    ],
    version = 2,
    exportSchema = true           // app/schemas/ records each version, for writing migrations
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun channelDao(): ChannelDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun recordingDao(): RecordingDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun seriesDao(): SeriesDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "livetv.db"
            )
                // Favorites, recordings and schedules live here and must survive updates. Any change to the tables
                // needs a higher version AND a Migration added with addMigrations(...); without one the app
                // fails to open the database instead of silently emptying it. Only the first prototype (1) is rebuilt.
                .fallbackToDestructiveMigrationFrom(1)
                .build()
                .also { instance = it }
        }
    }
}
