package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        PairedIdeEntity::class,
        DeploymentRecordEntity::class,
        BufferedLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class DroidBridgeDatabase : RoomDatabase() {
    abstract fun droidBridgeDao(): DroidBridgeDao

    companion object {
        @Volatile
        private var INSTANCE: DroidBridgeDatabase? = null

        fun getInstance(context: Context): DroidBridgeDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    DroidBridgeDatabase::class.java,
                    "droidbridge_local.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
