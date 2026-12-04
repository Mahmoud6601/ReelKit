package com.reelkit.app.di

import android.content.Context
import androidx.room.Room
import com.reelkit.app.data.db.ReelKitDatabase
import com.reelkit.app.data.prefs.UserPreferencesRepository
import com.reelkit.app.service.ProcessingJobManager

class AppContainer(context: Context) {
    val preferences = UserPreferencesRepository(context)
    val database: ReelKitDatabase = Room.databaseBuilder(context, ReelKitDatabase::class.java, "reelkit.db")
        .addMigrations(ReelKitDatabase.MIGRATION_1_2)
        .addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                super.onCreate(db)
                ReelKitDatabase.starterCollections.forEach { collection ->
                    db.execSQL(
                        "INSERT OR IGNORE INTO collections (name, iconName, colorHex, isSystem, createdAt) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any>(collection.name, collection.iconName, collection.colorHex, if (collection.isSystem) 1 else 0, collection.createdAt),
                    )
                }
            }
        })
        .build()
    val processingJobs = ProcessingJobManager(context.applicationContext)
}
