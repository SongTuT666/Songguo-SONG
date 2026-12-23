package com.songguomusic.app.util

import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.res.ResourcesCompat
import com.songguomusic.app.IconRestartActivity
import com.songguomusic.app.MainActivity
import com.songguomusic.app.R
import com.songguomusic.app.player.SystemIslandCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val COLOROS_EXTRA_SMALL_ICON = "oplus_small_icon"
internal const val COLOROS_EXTRA_SMALL_ICON_USE_APP_ICON = "oplus_smallicon_use_app_icon"

/**
 * Switchable desktop launcher icons backed by manifest <activity-alias> entries targeting
 * [com.songguomusic.app.MainActivity]. Organized as two Light / Dark opposite-color pairs:
 * - 白昼松鼠 / 暗夜松鼠
 * - 白昼琉璃 / 暗夜琉璃
 */
internal enum class AppLauncherIcon(
    val id: String,
    val title: String,
    val aliasClassName: String,
    @DrawableRes val mipmapRes: Int,
    @DrawableRes val notificationSmallIconRes: Int,
    @DrawableRes val localAvatarRes: Int? = null,
    val isManifestDefault: Boolean = false,
) {
    SQUIRREL(
        id = "squirrel",
        title = "白昼松鼠",
        aliasClassName = "com.songguomusic.app.LauncherSquirrelAlias",
        mipmapRes = R.mipmap.song_launcher_squirrel_v2,
        notificationSmallIconRes = R.drawable.ic_notif_squirrel,
        localAvatarRes = R.drawable.song_local_account_avatar,
        isManifestDefault = true,
    ),
    SQUIRREL_DARK(
        id = "squirrel_dark",
        title = "暗夜松鼠",
        aliasClassName = "com.songguomusic.app.LauncherSquirrelDarkAlias",
        mipmapRes = R.mipmap.song_launcher_squirrel_dark,
        notificationSmallIconRes = R.drawable.ic_notif_squirrel,
        localAvatarRes = R.drawable.song_local_account_avatar_dark,
    ),
    PINECONE_GLASS(
        id = "pinecone_glass",
        title = "白昼琉璃",
        aliasClassName = "com.songguomusic.app.LauncherPineconeGlassAlias",
        mipmapRes = R.mipmap.song_launcher_pinecone_glass,
        notificationSmallIconRes = R.drawable.ic_notif_pinecone,
    ),
    PINECONE_DARK(
        id = "pinecone_dark",
        title = "暗夜琉璃",
        aliasClassName = "com.songguomusic.app.LauncherPineconeDarkAlias",
        mipmapRes = R.mipmap.song_launcher_pinecone_dark,
        notificationSmallIconRes = R.drawable.ic_notif_pinecone,
    );

    fun componentName(context: Context): ComponentName =
        ComponentName(context.packageName, aliasClassName)

    companion object {
        val default: AppLauncherIcon = entries.first { it.isManifestDefault }

        fun fromId(id: String?): AppLauncherIcon? = entries.firstOrNull { it.id == id }
    }
}

internal const val EXTRA_ICON_SWITCH_RESTART = "com.songguomusic.app.extra.ICON_SWITCH_RESTART"
internal const val EXTRA_ICON_SWITCH_TARGET_ID = "com.songguomusic.app.extra.ICON_SWITCH_TARGET_ID"

/**
 * Phase 1 of an immediate icon switch with automatic app restart:
 * returns ONLY the component enable step for [target] so the new `<activity-alias>` is active
 * BEFORE launching the restart task while the current foreground Activity still owns BAL rights.
 */
internal fun planAppIconEnableTarget(
    target: AppLauncherIcon,
    currentStates: Map<AppLauncherIcon, Int>,
): Pair<AppLauncherIcon, Int>? {
    val targetState = currentStates[target] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    return if (targetState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
        null
    } else {
        target to PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }
}

/**
 * Phase 2 of an immediate icon switch with automatic app restart:
 * once the restarted Activity is running under [target], disables every other launcher alias so
 * only one desktop icon remains and disabling the previous alias never kills the new foreground task.
 */
internal fun planAppIconDisableOthers(
    target: AppLauncherIcon,
    currentStates: Map<AppLauncherIcon, Int>,
): List<Pair<AppLauncherIcon, Int>> = AppLauncherIcon.entries.mapNotNull { other ->
    if (other == target) return@mapNotNull null
    val state = currentStates[other] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    val effectivelyDisabled = state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
        (!other.isManifestDefault && state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
    if (effectivelyDisabled) null else other to PackageManager.COMPONENT_ENABLED_STATE_DISABLED
}

/**
 * Resolves the small-icon resource for system notifications:
 * - On ColorOS/OPlus, status bar / Fluid Cloud displays full-color app icons; passing the active
 *   adaptive mipmap lets ColorOS match the user's selected icon instead of falling back to the
 *   static manifest `<application android:icon>`.
 * - On AOSP/Pixel/OriginOS/HyperOS/One UI, notifications require a crisp monochrome alpha
 *   silhouette matching the chosen icon family (squirrel vs. glass pinecone).
 */
@DrawableRes
internal fun resolveNotificationSmallIconRes(
    icon: AppLauncherIcon,
    isColorOs: Boolean,
): Int = if (isColorOs) icon.mipmapRes else icon.notificationSmallIconRes

internal enum class AppIconSwitchResult {
    SWITCHED,
    ALREADY_ACTIVE,
    FAILED,
}

/**
 * Pure state resolver decoupled from PackageManager for unit testing.
 * Mirrors Android manifest defaults: an explicit ENABLED alias wins; otherwise the manifest
 * default alias in DEFAULT state is active.
 */
internal fun resolveActiveAppLauncherIcon(
    states: Map<AppLauncherIcon, Int>,
): AppLauncherIcon {
    AppLauncherIcon.entries.firstOrNull {
        states[it] == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }?.let { return it }

    val defaultIcon = AppLauncherIcon.default
    val defaultState = states[defaultIcon] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    if (defaultState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
        return defaultIcon
    }
    return defaultIcon
}

/**
 * Computes the minimal ordered PackageManager component updates needed to switch to [target].
 * Always enables [target] FIRST before disabling all other aliases so the launcher never observes
 * zero enabled MAIN/LAUNCHER entries mid-transition.
 */
internal fun planAppIconComponentUpdates(
    target: AppLauncherIcon,
    currentStates: Map<AppLauncherIcon, Int>,
): List<Pair<AppLauncherIcon, Int>> {
    val updates = ArrayList<Pair<AppLauncherIcon, Int>>(AppLauncherIcon.entries.size)
    val targetState = currentStates[target] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    val targetAlreadyEffectivelyEnabled = targetState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
        (target.isManifestDefault && targetState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

    val othersToDisable = AppLauncherIcon.entries.filter { other ->
        if (other == target) return@filter false
        val state = currentStates[other] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val effectivelyDisabled = state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            (!other.isManifestDefault && state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        !effectivelyDisabled
    }

    if (targetAlreadyEffectivelyEnabled && othersToDisable.isEmpty()) {
        return emptyList()
    }

    if (targetState != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
        updates.add(target to PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
    }
    for (other in othersToDisable) {
        updates.add(other to PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }
    return updates
}

internal object AppIconManager {

    private const val PREFS_NAME = "song_app_icon_state"
    private const val KEY_PENDING_CLEANUP_TARGET_ID = "pending_cleanup_target_id"

    @Volatile
    private var pendingTarget: AppLauncherIcon? = null

    @Volatile
    private var restartInFlight: Boolean = false

    @Volatile
    private var initializedFlow = false
    private val _selectedIconFlow = MutableStateFlow(AppLauncherIcon.default)
    private val _iconChangeTicks = MutableStateFlow(0L)
    private val previewCache = HashMap<Int, ImageBitmap>(4)
    private val badgeBitmapCache = HashMap<Int, Bitmap>(4)

    fun currentActiveIcon(context: Context): AppLauncherIcon {
        val appContext = context.applicationContext
        readPendingCleanupTarget(appContext)?.let { return it }
        val pm = appContext.packageManager
        val states = readStates(appContext, pm)
        return resolveActiveAppLauncherIcon(states)
    }

    /** Returns the user's selected icon (including a pending switch queued for next backgrounding). */
    fun selectedIcon(context: Context): AppLauncherIcon {
        val icon = pendingTarget ?: currentActiveIcon(context)
        if (!initializedFlow) {
            initializedFlow = true
            _selectedIconFlow.value = icon
        }
        return icon
    }

    /** Reactive stream shared by Settings picker and Local Music account card / dock avatar. */
    fun observeSelectedIcon(context: Context): StateFlow<AppLauncherIcon> {
        if (!initializedFlow) {
            initializedFlow = true
            _selectedIconFlow.value = pendingTarget ?: currentActiveIcon(context)
        }
        return _selectedIconFlow.asStateFlow()
    }

    /**
     * Emits a monotonically increasing tick both when a new icon is staged AND right after
     * PackageManager commits the `<activity-alias>` swap, so active media notifications,
     * Fluid Cloud capsules, and desktop lyric lock notifications re-post with the new icon.
     */
    fun observeIconChangeTicks(context: Context): StateFlow<Long> {
        observeSelectedIcon(context)
        return _iconChangeTicks.asStateFlow()
    }

    fun syncFromSystem(context: Context) {
        val icon = pendingTarget ?: currentActiveIcon(context)
        initializedFlow = true
        _selectedIconFlow.value = icon
    }

    /**
     * Switches to [target] and automatically restarts the app onto the new `<activity-alias>`:
     * 1. Enables [target] first while the current Activity is still in the foreground.
     * 2. Persists a cleanup marker so stale aliases are always disabled even if the OS recycles the process.
     * 3. Launches a fresh task targeting [target]'s alias component via [Intent.makeRestartActivityTask]
     *    (exempt from Android 12–17 BAL restrictions because the current Activity is foreground).
     * 4. The restarted [MainActivity] calls [finalizePendingAliasSwitch] to disable all previous aliases
     *    safely without finishing the newly active task.
     */
    fun switchIconAndRestart(context: Context, target: AppLauncherIcon): AppIconSwitchResult {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val states = readStates(appContext, pm)
        val alreadyActive = pendingTarget == null &&
            readPendingCleanupTarget(appContext) == null &&
            planAppIconComponentUpdates(target, states).isEmpty()
        if (alreadyActive) {
            initializedFlow = true
            _selectedIconFlow.value = target
            return AppIconSwitchResult.ALREADY_ACTIVE
        }

        return runCatching {
            planAppIconEnableTarget(target, states)?.let { (icon, newState) ->
                pm.setComponentEnabledSetting(
                    icon.componentName(appContext),
                    newState,
                    PackageManager.DONT_KILL_APP,
                )
            }
            pendingTarget = null
            restartInFlight = true
            writePendingCleanupTarget(appContext, target)
            initializedFlow = true
            _selectedIconFlow.value = target
            _iconChangeTicks.value = _iconChangeTicks.value + 1L

            val trampolineIntent = Intent(appContext, IconRestartActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                putExtra(EXTRA_ICON_SWITCH_TARGET_ID, target.id)
            }
            val hostActivity = context.findActivity()
            if (hostActivity != null) {
                hostActivity.startActivity(trampolineIntent)
            } else {
                appContext.startActivity(trampolineIntent)
            }
            AppIconSwitchResult.SWITCHED
        }.getOrElse {
            restartInFlight = false
            writePendingCleanupTarget(appContext, null)
            AppIconSwitchResult.FAILED
        }
    }

    /**
     * Completes Phase 2 of [switchIconAndRestart] once the restarted Activity is active under
     * the new alias, disabling all previous aliases so only one desktop icon remains.
     * Returns the finalized [AppLauncherIcon] when cleanup was performed, or null if none pending.
     */
    fun finalizePendingAliasSwitch(context: Context, intentTargetId: String? = null): AppLauncherIcon? {
        restartInFlight = false
        val appContext = context.applicationContext
        val target = readPendingCleanupTarget(appContext)
            ?: AppLauncherIcon.fromId(intentTargetId)
            ?: return null
        val pm = appContext.packageManager
        val states = readStates(appContext, pm)
        val toDisable = planAppIconDisableOthers(target, states)
        runCatching {
            for ((icon, newState) in toDisable) {
                pm.setComponentEnabledSetting(
                    icon.componentName(appContext),
                    newState,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
        writePendingCleanupTarget(appContext, null)
        pendingTarget = null
        initializedFlow = true
        _selectedIconFlow.value = target
        _iconChangeTicks.value = _iconChangeTicks.value + 1L
        return target
    }

    /**
     * Stages an icon change without disrupting the foreground Activity. Kept as a fallback
     * safety net; normal UI icon switching now uses [switchIconAndRestart].
     */
    fun scheduleIcon(context: Context, target: AppLauncherIcon): AppIconSwitchResult {
        if (selectedIcon(context) == target) return AppIconSwitchResult.ALREADY_ACTIVE
        val active = currentActiveIcon(context)
        pendingTarget = if (active == target) null else target
        initializedFlow = true
        _selectedIconFlow.value = target
        _iconChangeTicks.value = _iconChangeTicks.value + 1L
        return AppIconSwitchResult.SWITCHED
    }

    /** Commits any staged launcher alias change or pending cleanup when the activity moves to background. */
    fun commitPendingIcon(context: Context): AppIconSwitchResult {
        if (restartInFlight) return AppIconSwitchResult.ALREADY_ACTIVE
        val appContext = context.applicationContext
        if (readPendingCleanupTarget(appContext) != null) {
            val finalized = finalizePendingAliasSwitch(appContext)
            return if (finalized != null) AppIconSwitchResult.SWITCHED else AppIconSwitchResult.ALREADY_ACTIVE
        }
        val target = pendingTarget ?: return AppIconSwitchResult.ALREADY_ACTIVE
        pendingTarget = null
        return applyIcon(appContext, target)
    }

    private fun readPendingCleanupTarget(appContext: Context): AppLauncherIcon? {
        val id = runCatching {
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_PENDING_CLEANUP_TARGET_ID, null)
        }.getOrNull()
        return AppLauncherIcon.fromId(id)
    }

    private fun writePendingCleanupTarget(appContext: Context, target: AppLauncherIcon?) {
        runCatching {
            val editor = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            if (target == null) {
                editor.remove(KEY_PENDING_CLEANUP_TARGET_ID)
            } else {
                editor.putString(KEY_PENDING_CLEANUP_TARGET_ID, target.id)
            }
            editor.commit()
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    fun applyIcon(context: Context, target: AppLauncherIcon): AppIconSwitchResult {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val states = readStates(appContext, pm)
        val plan = planAppIconComponentUpdates(target, states)
        if (plan.isEmpty()) {
            initializedFlow = true
            _selectedIconFlow.value = target
            return AppIconSwitchResult.ALREADY_ACTIVE
        }

        return runCatching {
            for ((icon, newState) in plan) {
                pm.setComponentEnabledSetting(
                    icon.componentName(appContext),
                    newState,
                    PackageManager.DONT_KILL_APP,
                )
            }
            initializedFlow = true
            _selectedIconFlow.value = target
            _iconChangeTicks.value = _iconChangeTicks.value + 1L
            AppIconSwitchResult.SWITCHED
        }.getOrElse {
            AppIconSwitchResult.FAILED
        }
    }

    @DrawableRes
    fun notificationSmallIconRes(context: Context): Int =
        resolveNotificationSmallIconRes(
            icon = selectedIcon(context),
            isColorOs = SystemIslandCapabilities.isColorOsDevice(),
        )

    /**
     * Builds a PendingIntent that resolves to the currently enabled `<activity-alias>` when
     * available (falling back cleanly to [MainActivity]) so OEM Fluid Cloud / MediaSession UI
     * inspects the active alias's icon metadata and tapping always opens the app cleanly.
     */
    fun createLaunchPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val appContext = context.applicationContext
        val launchIntent = runCatching {
            appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
        }.getOrNull()?.apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Supplies ColorOS notification extras so ColorOS 15–17 SystemUI & Fluid Cloud prefer the
     * user's active app icon instead of overriding with the static manifest `<application android:icon>`.
     * Safe no-op on non-ColorOS devices.
     */
    fun applyOemNotificationExtras(context: Context, extras: Bundle, icon: AppLauncherIcon = selectedIcon(context)) {
        if (!SystemIslandCapabilities.isColorOsDevice()) return
        runCatching {
            extras.putBoolean(COLOROS_EXTRA_SMALL_ICON_USE_APP_ICON, false)
            extras.putParcelable(
                COLOROS_EXTRA_SMALL_ICON,
                Icon.createWithResource(context.applicationContext, icon.mipmapRes),
            )
        }
    }

    /**
     * Applies ColorOS active-icon overrides to an already-built Notification (e.g. Media3).
     * On ColorOS, rebuilds with a `TYPE_BITMAP` smallIcon of the user's selected [AppLauncherIcon]
     * plus `oplus_small_icon` so SystemUI / Media Fluid Cloud see the active icon rather than
     * only the static manifest `<application android:icon>`. Safe no-op on non-ColorOS devices.
     */
    fun decorateNotificationForOem(
        context: Context,
        notification: Notification,
        icon: AppLauncherIcon = selectedIcon(context),
    ): Notification {
        if (!SystemIslandCapabilities.isColorOsDevice()) return notification
        val appContext = context.applicationContext
        val rebuilt = runCatching {
            val badge = cachedNotificationBadgeBitmap(appContext, icon, sizePx = 144)
                ?: return@runCatching notification
            val oemExtras = Bundle().apply {
                applyOemNotificationExtras(appContext, this, icon)
            }
            Notification.Builder.recoverBuilder(appContext, notification)
                .setSmallIcon(Icon.createWithBitmap(badge))
                .addExtras(oemExtras)
                .build()
        }.getOrElse { notification }
        runCatching {
            val extras = rebuilt.extras ?: Bundle().also { rebuilt.extras = it }
            applyOemNotificationExtras(appContext, extras, icon)
        }
        return rebuilt
    }

    /**
     * Renders and caches a crisp rounded-squircle software ARGB_8888 Bitmap of [icon] suitable
     * for Notification `largeIcon` / Fluid Cloud card badges and legacy TaskDescription icons.
     */
    @Synchronized
    fun cachedNotificationBadgeBitmap(
        context: Context,
        icon: AppLauncherIcon = selectedIcon(context),
        sizePx: Int = 144,
    ): Bitmap? {
        val cacheKey = icon.mipmapRes * 31 + sizePx
        badgeBitmapCache[cacheKey]?.takeUnless(Bitmap::isRecycled)?.let { return it }
        val appContext = context.applicationContext
        val rendered = runCatching {
            val drawable = ResourcesCompat.getDrawable(appContext.resources, icon.mipmapRes, appContext.theme)
                ?: return null
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val radius = sizePx * 0.24f
            val clipPath = Path().apply {
                addRoundRect(RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat()), radius, radius, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(clipPath)
            if (drawable is AdaptiveIconDrawable) {
                val pad = sizePx / 4
                drawable.background?.let { bg ->
                    bg.setBounds(-pad, -pad, sizePx + pad, sizePx + pad)
                    bg.draw(canvas)
                }
                drawable.foreground?.let { fg ->
                    fg.setBounds(-pad, -pad, sizePx + pad, sizePx + pad)
                    fg.draw(canvas)
                }
            } else {
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(canvas)
            }
            canvas.restore()
            // Subtle hairline border so light icons stay legible on light notification cards
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (sizePx / 96f).coerceAtLeast(1f)
                color = 0x1A000000
            }
            canvas.drawRoundRect(
                RectF(0.5f, 0.5f, sizePx - 0.5f, sizePx - 0.5f),
                radius,
                radius,
                borderPaint,
            )
            bitmap
        }.getOrNull()
        if (rendered != null) {
            badgeBitmapCache[cacheKey] = rendered
        }
        return rendered
    }

    /**
     * Renders and caches the exact 72/108 desktop launcher viewport crop of an adaptive icon so
     * Settings previews and the Local Music account card avatar stay pixel-identical and zero-jank.
     */
    @Synchronized
    fun cachedAdaptivePreview(
        context: Context,
        @DrawableRes mipmapRes: Int,
        sizePx: Int = 192,
    ): ImageBitmap? {
        previewCache[mipmapRes]?.let { return it }
        val appContext = context.applicationContext
        val rendered = runCatching {
            val drawable = ResourcesCompat.getDrawable(appContext.resources, mipmapRes, appContext.theme)
                ?: return null
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            if (drawable is AdaptiveIconDrawable) {
                val pad = sizePx / 4
                drawable.background?.let { bg ->
                    bg.setBounds(-pad, -pad, sizePx + pad, sizePx + pad)
                    bg.draw(canvas)
                }
                drawable.foreground?.let { fg ->
                    fg.setBounds(-pad, -pad, sizePx + pad, sizePx + pad)
                    fg.draw(canvas)
                }
            } else {
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(canvas)
            }
            bitmap.asImageBitmap()
        }.getOrNull()
        if (rendered != null) {
            previewCache[mipmapRes] = rendered
        }
        return rendered
    }

    private fun readStates(context: Context, pm: PackageManager): Map<AppLauncherIcon, Int> =
        AppLauncherIcon.entries.associateWith { icon ->
            runCatching { pm.getComponentEnabledSetting(icon.componentName(context)) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        }
}
