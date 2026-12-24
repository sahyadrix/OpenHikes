package app.openhikes

import android.app.Application
import androidx.room.Room
import app.openhikes.core.database.OpenHikesDatabase

class OpenHikesApplication : Application() {

    lateinit var database: OpenHikesDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        database = Room.databaseBuilder(
            applicationContext,
            OpenHikesDatabase::class.java,
            "openhikes.db"
        ).build()
    }
}
