package com.songguomusic.app.player

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.songguomusic.app.R
import com.songguomusic.app.util.AppIconManager

/**
 * Pure JVM-testable flag resolver for Flyme status-bar lyrics:
 * - Full media notifications returned to Media3 (`tickerOnlyUpdate = false`) MUST NEVER set
 *   `FLAG_ONLY_UPDATE_TICKER`, otherwise Flyme skips refreshing artwork, title & play/pause buttons.
 * - Ticker-only reposts (`tickerOnlyUpdate = true`) ALWAYS set `FLAG_ONLY_UPDATE_TICKER` (both when
 *   showing a new lyric line and when clearing on pause/track switch), so stale Notification snapshots
 *   can never overwrite Media3's fresh Play/Pause card state.
 */
internal fun resolveFlymeTickerFlags(
    existingFlags: Int,
    show: Boolean,
    tickerOnlyUpdate: Boolean,
    alwaysShowFlag: Int,
    onlyUpdateFlag: Int,
): Int {
    val cleared = existingFlags and (alwaysShowFlag or onlyUpdateFlag).inv()
    return when {
        show && tickerOnlyUpdate -> cleared or alwaysShowFlag or onlyUpdateFlag
        show -> cleared or alwaysShowFlag
        tickerOnlyUpdate -> cleared or onlyUpdateFlag
        else -> cleared
    }
}

/**
 * 魅族 Flyme 及兼容 ROM 状态栏歌词桥接（原生 Kotlin 实现，参考 zzyoxml/md3Music）。
 *
 * 严格按能力门控：仅当设备反射具备 `FLAG_ALWAYS_SHOW_TICKER` / `FLAG_ONLY_UPDATE_TICKER`
 * 或厂商为 Meizu/Flyme 时生效；在 ColorOS、HyperOS、OriginOS 等非 Flyme 机型上完全透传，
 * 不修改任何 Notification 对象，避免干扰各厂商灵动岛/流体云/原子随身听对媒体通知的解析。
 */
internal object FlymeLyricBridge {
    private const val TAG = "FlymeStatusBarLyric"
    internal const val DEFAULT_FLAG_ALWAYS_SHOW_TICKER = 0x01000000
    internal const val DEFAULT_FLAG_ONLY_UPDATE_TICKER = 0x02000000

    private val lock = Any()
    @Volatile private var enabled = false
    @Volatile private var currentLyric = ""
    @Volatile private var mediaNotification: Notification? = null
    @Volatile private var mediaNotificationId = -1
    @Volatile private var postedConfirmed = false
    @Volatile private var appContext: Context? = null

    fun isFlymeDevice(): Boolean {
        val display = Build.DISPLAY.orEmpty()
        if (display.contains("flyme", ignoreCase = true)) return true
        return Build.MANUFACTURER.equals("meizu", ignoreCase = true) ||
            Build.BRAND.equals("meizu", ignoreCase = true)
    }

    private val reflectedFlags: Pair<Int, Int>? by lazy {
        runCatching {
            val always = Notification::class.java.getField("FLAG_ALWAYS_SHOW_TICKER").getInt(null)
            val onlyUpdate = Notification::class.java.getField("FLAG_ONLY_UPDATE_TICKER").getInt(null)
            always to onlyUpdate
        }.getOrNull()
    }

    fun isSupported(): Boolean = reflectedFlags != null || isFlymeDevice()

    private fun flagAlways(): Int = reflectedFlags?.first ?: DEFAULT_FLAG_ALWAYS_SHOW_TICKER
    private fun flagOnlyUpdate(): Int = reflectedFlags?.second ?: DEFAULT_FLAG_ONLY_UPDATE_TICKER

    /** Cache notification on synchronous createNotification return path only (full card update). */
    fun attach(context: Context, notificationId: Int, notification: Notification) {
        if (!isSupported()) return
        synchronized(lock) {
            appContext = context.applicationContext
            if (mediaNotificationId != notificationId || mediaNotification !== notification) {
                postedConfirmed = false
            }
            mediaNotificationId = notificationId
            mediaNotification = notification
            decorateLocked(notification, tickerOnlyUpdate = false)
        }
    }

    fun setEnabled(context: Context, value: Boolean) {
        val toRepost: Pair<Int, Notification>? = synchronized(lock) {
            appContext = context.applicationContext
            val effective = value && isSupported()
            val changed = enabled != effective
            enabled = effective
            if (!effective) currentLyric = ""
            if ((changed || !effective) && mediaNotificationId >= 0) {
                mediaNotification?.let { n ->
                    decorateLocked(n, tickerOnlyUpdate = true)
                    mediaNotificationId to n
                }
            } else {
                null
            }
        }
        toRepost?.let { (id, n) -> repostSafely(id, n) }
    }

    fun updateLyric(lyric: String?) {
        if (!enabled || !isSupported()) return
        val toRepost: Pair<Int, Notification>? = synchronized(lock) {
            if (!enabled) return
            val text = lyric?.trim().orEmpty()
            if (text == currentLyric) return
            currentLyric = text
            val n = mediaNotification ?: return
            if (mediaNotificationId < 0) return
            decorateLocked(n, tickerOnlyUpdate = true)
            mediaNotificationId to n
        }
        toRepost?.let { (id, n) -> repostSafely(id, n) }
    }

    fun clear() {
        val toRepost: Pair<Int, Notification>? = synchronized(lock) {
            val hadLyric = currentLyric.isNotEmpty()
            currentLyric = ""
            if (enabled && isSupported() && hadLyric && mediaNotificationId >= 0) {
                mediaNotification?.let { n ->
                    decorateLocked(n, tickerOnlyUpdate = true)
                    mediaNotificationId to n
                }
            } else {
                null
            }
        }
        toRepost?.let { (id, n) -> repostSafely(id, n) }
    }

    fun detach() {
        clear()
        synchronized(lock) {
            mediaNotification = null
            mediaNotificationId = -1
            postedConfirmed = false
        }
    }

    private fun decorateLocked(n: Notification, tickerOnlyUpdate: Boolean) {
        if (!isSupported()) return
        val show = enabled && currentLyric.isNotEmpty()
        n.tickerText = if (show) currentLyric else ""
        n.flags = resolveFlymeTickerFlags(
            existingFlags = n.flags,
            show = show,
            tickerOnlyUpdate = tickerOnlyUpdate,
            alwaysShowFlag = flagAlways(),
            onlyUpdateFlag = flagOnlyUpdate(),
        )
        runCatching {
            val extras = n.extras ?: Bundle().also { n.extras = it }
            if (show) {
                val tickerIcon = appContext?.let { AppIconManager.selectedIcon(it).notificationSmallIconRes }
                    ?: R.drawable.ic_notif_squirrel
                extras.putInt("ticker_icon", tickerIcon)
                extras.putBoolean("ticker_icon_switch", false)
            } else {
                extras.remove("ticker_icon")
                extras.remove("ticker_icon_switch")
            }
        }
    }

    private fun repostSafely(notificationId: Int, n: Notification) {
        val ctx = appContext ?: return
        if (notificationId < 0) return
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val active = runCatching { nm.activeNotifications.any { it.id == notificationId } }.getOrDefault(false)
            synchronized(lock) {
                if (mediaNotificationId != notificationId || mediaNotification !== n) return
                if (active) {
                    postedConfirmed = true
                } else if (!postedConfirmed) {
                    return
                } else {
                    mediaNotification = null
                    mediaNotificationId = -1
                    postedConfirmed = false
                    return
                }
            }
            nm.notify(notificationId, n)
        } catch (error: Throwable) {
            Log.w(TAG, "Flyme ticker repost failed: ${error.javaClass.simpleName}")
        }
    }
}
