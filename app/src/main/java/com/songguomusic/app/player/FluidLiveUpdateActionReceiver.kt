package com.songguomusic.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.songguomusic.app.ai.StemResources
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.update.AppUpdateRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Handles quick actions tapped inside Android 16+ / ColorOS 16+ Fluid Cloud Live Update cards. */
@AndroidEntryPoint
class FluidLiveUpdateActionReceiver : BroadcastReceiver() {
    @Inject lateinit var playerController: dagger.Lazy<PlayerController>
    @Inject lateinit var appUpdateRepository: dagger.Lazy<AppUpdateRepository>
    @Inject lateinit var fluidCoordinator: dagger.Lazy<FluidLiveUpdateCoordinator>
    @Inject lateinit var settingsRepository: dagger.Lazy<SettingsRepository>

    override fun onReceive(context: Context, intent: Intent?) {
        runCatching {
            when (intent?.action) {
                FLUID_ACTION_SLEEP_EXTEND_15M -> playerController.get().extendSleepTimer(15)
                FLUID_ACTION_SLEEP_CANCEL -> {
                    playerController.get().setSleepTimer(null)
                    FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_SLEEP_TIMER)
                }
                FLUID_ACTION_MODEL_CANCEL -> StemResources.get(context).stop()
                FLUID_ACTION_UPDATE_CANCEL -> {
                    appUpdateRepository.get().cancelDownload()
                    fluidCoordinator.get().clearUpdateDownload()
                }
                FLUID_ACTION_LYRIC_CAPSULE_CLOSE -> {
                    fluidCoordinator.get().clearExperimentalLyric()
                    val pending = goAsync()
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        try {
                            runCatching {
                                settingsRepository.get().setExperimentalLiveLyricCapsuleEnabled(false)
                            }
                        } finally {
                            runCatching { pending.finish() }
                        }
                    }
                }
                FLUID_ACTION_DESKTOP_LYRICS_UNLOCK -> {
                    val pending = goAsync()
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        try {
                            runCatching {
                                settingsRepository.get().setDesktopLyricsLocked(false)
                            }
                        } finally {
                            runCatching { pending.finish() }
                        }
                    }
                }
                FLUID_ACTION_DESKTOP_LYRICS_CLOSE -> {
                    val pending = goAsync()
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        try {
                            runCatching {
                                settingsRepository.get().setDesktopLyricsEnabled(false)
                            }
                        } finally {
                            runCatching { pending.finish() }
                        }
                    }
                }
            }
        }
    }
}
