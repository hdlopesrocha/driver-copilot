package com.roadcopilot.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.roadcopilot.core.AppDispatchers
import com.roadcopilot.core.TimeProvider
import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.offlinemaps.OfflineEngine
import com.roadcopilot.settings.SettingsRepository
import org.maplibre.android.MapLibre
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import java.io.File
import java.util.Date

@HiltAndroidApp
class RoadCopilotApp : Application() {
    @Inject lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
        // MapLibre Native requires a process-wide instance before any MapView is created.
        MapLibre.getInstance(this)
        OfflineEngine.initialize(this, container.db, container.settingsRepository)
        createNotificationChannels()
        container.initialize()
    }

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                File(dir, "last_crash.txt").writeText(
                    "${Date()} thread=${thread.name}\n${error.stackTraceToString()}",
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(NAV_CHANNEL_ID, "Navegação Road Copilot", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Instruções de navegação em primeiro plano"
                    setShowBadge(false)
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL_ID, "Alertas de manutenção", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
    }

    companion object {
        const val NAV_CHANNEL_ID = "navigation"
        const val ALERT_CHANNEL_ID = "alerts"
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun provideDatabase(@ApplicationContext context: Context): RoadCopilotDatabase = RoadCopilotDatabase.create(context)

    @Provides @Singleton
    fun provideSettings(@ApplicationContext context: Context): SettingsRepository = SettingsRepository(context)

    @Provides @Singleton
    fun provideDispatchers(): AppDispatchers = AppDispatchers()

    @Provides @Singleton
    fun provideTime(): TimeProvider = TimeProvider.SYSTEM
}
