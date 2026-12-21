package com.songguomusic.app

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.PlatformContext
import com.songguomusic.app.player.DesktopLyricsOverlayManager
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.util.createArtworkImageLoader
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class SongguoMusicApp : Application(), SingletonImageLoader.Factory {

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        if (!isSecondaryProcess()) com.songguomusic.app.data.backup.BackupInstaller.install(dataDir)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = createArtworkImageLoader(context, httpClients.get().artwork)

    @Inject
    lateinit var httpClients: dagger.Lazy<SongHttpClients>

    @Inject
    lateinit var playerController: dagger.Lazy<PlayerController>

    @Inject
    lateinit var desktopLyricsOverlay: dagger.Lazy<DesktopLyricsOverlayManager>

    private var startedActivityCount: Int = 0

    override fun onCreate() {
        super.onCreate()
        if (isSecondaryProcess()) return
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) {
                startedActivityCount++
                desktopLyricsOverlay.get().setAppInForeground(true)
            }
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                if (startedActivityCount == 0 && !activity.isChangingConfigurations) {
                    desktopLyricsOverlay.get().setAppInForeground(false)
                }
            }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
        // Pre-warm bundled SoftLiquid bottom-bar & playback WebP bitmaps off the Main thread
        // so Frame 1 hits RAM directly without blocking UI composition on WebP decoding.
        val appResources = resources
        val lexiconDir = noBackupFilesDir
        java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "SONG-IconWarm").apply { isDaemon = true }
        }.let { exec ->
            exec.execute {
                runCatching {
                    com.songguomusic.app.ui.components.prepareSoftLiquidStartupArtworkSync(appResources)
                }
                runCatching {
                    com.songguomusic.app.lyrics.JapaneseLexiconStore.loadFromDirectory(lexiconDir)
                }
                exec.shutdown()
            }
        }
        // Defer constructing the full PlayerController graph until after Application.onCreate()
        // so MainActivity cold-start inflation and first-frame composition are not blocked.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            playerController.get().restoreSession()
            desktopLyricsOverlay.get().ensureStarted()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            com.songguomusic.app.ui.screens.home.RecommendationMosaicCache.trimMemory()
        }
    }

    private fun isSecondaryProcess(): Boolean {
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) {
            getProcessName()
        } else {
            runCatching {
                java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000').trim()
            }.getOrDefault("")
        }
        return name.endsWith(":plugin_login") || name.endsWith(":stems")
    }
}
