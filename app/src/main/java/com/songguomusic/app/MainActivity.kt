package com.songguomusic.app

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.prefs.AnimationSpeed
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.FontColorPreference
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.AppRoot
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.theme.MineradioTheme
import com.songguomusic.app.util.AppIconManager
import com.songguomusic.app.util.AppLauncherIcon
import com.songguomusic.app.util.EXTRA_ICON_SWITCH_RESTART
import com.songguomusic.app.util.EXTRA_ICON_SWITCH_TARGET_ID
import com.songguomusic.app.widget.SongWidgetUpdater
import com.songguomusic.app.widget.WidgetLaunchRouter
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var mainActivityStartState: MainActivityStartState
    @Inject lateinit var playerController: Lazy<PlayerController>
    @Inject lateinit var widgetLaunchRouter: WidgetLaunchRouter
    @Inject lateinit var widgetUpdater: Lazy<SongWidgetUpdater>
    private val refreshRateController by lazy { WindowRefreshRateController(window) }
    private var returnedFromStop = false
    private var autoPlayTriggeredForActivity = false

    override fun dump(prefix: String, fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        super.dump(prefix, fd, writer, args)
        writer.println(prefix + "SONG_CHROME_RUNTIME " + com.songguomusic.app.ui.components.chrome.ChromeRuntimeDiagnostics.describe())
    }

    @OptIn(androidx.activity.ExperimentalActivityApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Preserve the existing callback priority across page START/STOP while
        // adopting the newer dispatcher implementation.
        androidx.activity.ActivityFlags.isOnBackPressedLifecycleOrderMaintained = false
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val iconSwitchRestart = intent?.getBooleanExtra(EXTRA_ICON_SWITCH_RESTART, false) == true
        val iconSwitchTargetId = intent?.getStringExtra(EXTRA_ICON_SWITCH_TARGET_ID)
        autoPlayTriggeredForActivity = savedInstanceState != null || iconSwitchRestart
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Edge-to-edge 底部由 Compose 自己绘制，禁止系统补一层导航栏对比色矩形。
            window.isNavigationBarContrastEnforced = false
        }
        if (savedInstanceState == null && !iconSwitchRestart) {
            requestNotificationPermissionIfNeeded()
        }
        scheduleFinalizeIconSwitchIfNeeded(iconSwitchTargetId, showNotice = iconSwitchRestart)
        widgetLaunchRouter.dispatchFromIntent(intent)
        setContent {
            // Keep business startup concurrent; the existing AppRoot first-draw gate waits for
            // these disk settings so its first visible frame uses the saved speed and text color.
            val animationSpeed: AnimationSpeed? by settingsRepository.animationSpeed
                .collectAsStateWithLifecycle(initialValue = null)
            val fontColor: FontColorPreference? by settingsRepository.fontColor
                .collectAsStateWithLifecycle(initialValue = null)
            val displayRefreshRate: DisplayRefreshRatePreference by settingsRepository.displayRefreshRatePreference
                .collectAsStateWithLifecycle(initialValue = DisplayRefreshRatePreference.FOLLOW_DISPLAY)
            val activeAppIcon by AppIconManager.observeSelectedIcon(applicationContext)
                .collectAsStateWithLifecycle()
            LaunchedEffect(activeAppIcon) {
                applyTaskDescriptionIcon(activeAppIcon)
            }
            SideEffect {
                DisplayRefreshRateRuntime.update(displayRefreshRate)
            }
            CompositionLocalProvider(LocalDisplayRefreshRatePreference provides displayRefreshRate) {
                MineradioTheme(
                    animationSpeed = animationSpeed?.multiplier ?: 1f,
                    customFontColorArgb = fontColor?.argb,
                ) {
                    Box(Modifier.fillMaxSize().rootRefreshRatePreference(displayRefreshRate)) {
                        AppRoot(
                            measureHomeStartup = savedInstanceState == null,
                            motionSettingsReady = animationSpeed != null && fontColor != null,
                            widgetLaunchRouter = widgetLaunchRouter,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val iconSwitchRestart = intent.getBooleanExtra(EXTRA_ICON_SWITCH_RESTART, false)
        val iconSwitchTargetId = intent.getStringExtra(EXTRA_ICON_SWITCH_TARGET_ID)
        scheduleFinalizeIconSwitchIfNeeded(iconSwitchTargetId, showNotice = iconSwitchRestart)
        widgetLaunchRouter.dispatchFromIntent(intent)
    }

    private fun scheduleFinalizeIconSwitchIfNeeded(targetId: String?, showNotice: Boolean) {
        window.decorView.postDelayed(
            {
                if (isFinishing || isDestroyed) return@postDelayed
                val finalized = AppIconManager.finalizePendingAliasSwitch(this, targetId)
                val active = finalized ?: AppLauncherIcon.fromId(targetId)
                if (active != null) {
                    applyTaskDescriptionIcon(active)
                    if (showNotice) {
                        AppNoticeCenter.post("已切换为「${active.title}」")
                    }
                }
            },
            320L,
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshRateController.refresh()
        widgetUpdater.get().refreshAllInstalledWidgets()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            // Activity 1.13 also reapplies edge-to-edge from a decor child. Restore
            // the App-owned bar before drawing, even if that child runs after us.
            window.decorView.doOnPreDraw { window.isNavigationBarContrastEnforced = false }
        }
    }

    override fun onStart() {
        super.onStart()
        mainActivityStartState.setStarted(true)
        if (returnedFromStop) {
            playerController.get().onAppReturnedToForeground()
        } else if (!autoPlayTriggeredForActivity) {
            autoPlayTriggeredForActivity = true
            playerController.get().triggerAutoPlayOnAppLaunch { mainActivityStartState.started.value }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshRateController.start()
    }

    override fun onPause() {
        refreshRateController.stop()
        super.onPause()
    }

    override fun onStop() {
        returnedFromStop = true
        mainActivityStartState.setStarted(false)
        if (!isChangingConfigurations) {
            AppIconManager.commitPendingIcon(this)
        }
        super.onStop()
    }

    private fun applyTaskDescriptionIcon(icon: AppLauncherIcon) {
        runCatching {
            val label = getString(R.string.app_name)
            val description = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    ActivityManager.TaskDescription.Builder()
                        .setLabel(label)
                        .setIcon(icon.mipmapRes)
                        .build()
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    @Suppress("DEPRECATION")
                    ActivityManager.TaskDescription(label, icon.mipmapRes)
                }
                else -> {
                    @Suppress("DEPRECATION")
                    ActivityManager.TaskDescription(
                        label,
                        AppIconManager.cachedNotificationBadgeBitmap(this, icon, sizePx = 192),
                    )
                }
            }
            setTaskDescription(description)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            val prefs = getSharedPreferences("song_permission_prompts", MODE_PRIVATE)
            if (!prefs.getBoolean("post_notifications_requested", false)) {
                prefs.edit().putBoolean("post_notifications_requested", true).apply()
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
    }
}

