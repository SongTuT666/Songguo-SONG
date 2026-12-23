package com.songguomusic.app

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import com.songguomusic.app.util.AppIconManager
import com.songguomusic.app.util.AppLauncherIcon
import com.songguomusic.app.util.EXTRA_ICON_SWITCH_RESTART
import com.songguomusic.app.util.EXTRA_ICON_SWITCH_TARGET_ID

/**
 * Isolated trampoline Activity (dedicated `taskAffinity`, `singleInstance`, `excludeFromRecents`)
 * that stays safely in the foreground while PackageManager disables the previous launcher
 * `<activity-alias>` and ActivityTaskManager tears down the old task. Once the old task is gone,
 * it launches a fresh task rooted on the new `<activity-alias>` while retaining foreground BAL
 * privileges on Android 12–17 / ColorOS 17.
 */
class IconRestartActivity : ComponentActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var relaunched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = Unit
            },
        )

        val targetId = intent?.getStringExtra(EXTRA_ICON_SWITCH_TARGET_ID)
        val target = AppLauncherIcon.fromId(targetId) ?: AppIconManager.selectedIcon(this)

        setContentView(buildTransitionContentView(target))

        // Disable previous launcher aliases while THIS isolated task stays in foreground.
        handler.postDelayed(
            {
                if (isFinishing || isDestroyed) return@postDelayed
                AppIconManager.finalizePendingAliasSwitch(this, target.id)
                // Wait for PackageManager broadcast + ActivityTaskManager removal of old task
                // (~540ms measured on ColorOS 17) before starting a brand-new task on target alias.
                handler.postDelayed(
                    { launchFreshTargetTask(target) },
                    RELAUNCH_AFTER_DISABLE_DELAY_MS,
                )
            },
            DISABLE_AFTER_ATTACH_DELAY_MS,
        )
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun launchFreshTargetTask(target: AppLauncherIcon) {
        if (relaunched || isFinishing || isDestroyed) return
        relaunched = true
        val restartIntent = Intent.makeRestartActivityTask(target.componentName(applicationContext)).apply {
            setPackage(packageName)
            putExtra(EXTRA_ICON_SWITCH_RESTART, true)
            putExtra(EXTRA_ICON_SWITCH_TARGET_ID, target.id)
        }
        runCatching { startActivity(restartIntent) }
            .onFailure {
                val fallback = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra(EXTRA_ICON_SWITCH_RESTART, true)
                    putExtra(EXTRA_ICON_SWITCH_TARGET_ID, target.id)
                }
                runCatching { startActivity(fallback) }
            }
        finish()
    }

    private fun buildTransitionContentView(target: AppLauncherIcon): LinearLayout {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val bgColor = if (night) Color.parseColor("#111317") else Color.parseColor("#F7F4EE")
        val titleColor = if (night) Color.parseColor("#F5F3EE") else Color.parseColor("#1C2220")
        val subColor = if (night) Color.parseColor("#9AA0A8") else Color.parseColor("#6E726C")
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bgColor)

            val iconSize = dp(76)
            val iconView = ImageView(this@IconRestartActivity).apply {
                val bmp = AppIconManager.cachedNotificationBadgeBitmap(
                    this@IconRestartActivity,
                    target,
                    sizePx = iconSize.coerceAtLeast(160),
                )
                if (bmp != null) {
                    setImageBitmap(bmp)
                } else {
                    setImageResource(target.mipmapRes)
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.TRANSPARENT)
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }
            addView(iconView)

            val titleView = TextView(this@IconRestartActivity).apply {
                text = "正在切换为「${target.title}」"
                setTextColor(titleColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(20) }
            }
            addView(titleView)

            val subView = TextView(this@IconRestartActivity).apply {
                text = "正在自动重启应用…"
                setTextColor(subColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }
            addView(subView)
        }
    }

    private companion object {
        const val DISABLE_AFTER_ATTACH_DELAY_MS = 120L
        const val RELAUNCH_AFTER_DISABLE_DELAY_MS = 850L
    }
}
