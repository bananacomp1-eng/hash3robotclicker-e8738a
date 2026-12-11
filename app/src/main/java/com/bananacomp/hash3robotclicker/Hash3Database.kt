package com.bananacomp.hash3robotclicker

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        BrowserProfileEntity::class,
        AppShortcutEntity::class,
        TaskEntity::class,
        TaskStepEntity::class,
        WorkerQuestionEntity::class,
        ExecutionHistoryEntity::class,
        LocalSettingEntity::class
    ],
    version = 1,
    exportSchema = false
)
@TypeConverters(RoomConverters::class)
abstract class Hash3Database : RoomDatabase() {
    abstract fun dao(): Hash3Dao

    companion object {
        @Volatile private var instance: Hash3Database? = null

        fun get(context: Context): Hash3Database = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                Hash3Database::class.java,
                "hash3_local.db"
            ).build().also { instance = it }
        }
    }
}
