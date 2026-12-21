package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.WeakHashMap

@Database(
    entities = [
        StreamProfileEntity::class,
        MediaItemEntity::class,
        PlaylistEntity::class,
        PlaylistEntryEntity::class,
        StudioTaskEntity::class,
        PairedPcEntity::class,
        ScheduleEntity::class,
        DownloadHistoryEntity::class,
        ConversionPresetEntity::class,
        RecordingHistoryEntity::class,
        LogEntryEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class LoopCastDatabase : RoomDatabase() {
    abstract fun streamProfileDao(): StreamProfileDao
    abstract fun mediaLibraryDao(): MediaLibraryDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun studioTaskDao(): StudioTaskDao
    abstract fun pairedPcDao(): PairedPcDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun historyDao(): HistoryDao

    companion object {
        private val instances = WeakHashMap<Context, LoopCastDatabase>()

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_history ADD COLUMN videoId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE download_history ADD COLUMN channelName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE download_history ADD COLUMN thumbnailUrl TEXT")
                db.execSQL("ALTER TABLE download_history ADD COLUMN downloadMode TEXT NOT NULL DEFAULT 'VIDEO_AUDIO'")
                db.execSQL("ALTER TABLE download_history ADD COLUMN resolution TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE download_history ADD COLUMN formatExt TEXT NOT NULL DEFAULT 'mp4'")
                db.execSQL("ALTER TABLE download_history ADD COLUMN durationSeconds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_history ADD COLUMN lastPlaybackPositionMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_history ADD COLUMN sha256Checksum TEXT")
                db.execSQL("ALTER TABLE download_history ADD COLUMN isVerifiedPlayable INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_history ADD COLUMN vaultState TEXT NOT NULL DEFAULT 'NONE'")
            }
        }

        fun getInstance(context: Context): LoopCastDatabase {
            val appCtx = context.applicationContext ?: context
            return synchronized(this) {
                instances.getOrPut(appCtx) {
                    Room.databaseBuilder(
                        appCtx,
                        LoopCastDatabase::class.java,
                        "loopcast_studio.db"
                    )
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                        .fallbackToDestructiveMigration(dropAllTables = false)
                        .build()
                }
            }
        }
    }
}
