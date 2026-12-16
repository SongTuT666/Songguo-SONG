package com.songguomusic.app.player

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log

/**
 * 魅族 Flyme 及兼容 ROM 状态栏歌词桥接（原生 Kotlin 实现，参考 zzyoxml/md3Music）。
 *
 * 严格按能力门控：仅当设备反射具备 `FLAG_ALWAYS_SHOW_TICKER` / `FLAG_ONLY_UPDATE_TICKER`
 * 或厂商为 Meizu/Flyme 时生效；在 ColorOS、HyperOS、OriginOS 等非 Flyme 机型上完全透传，
 * 不修改任何 Notification 对象，避免干扰各厂商灵动岛/流体云/原子随身听对媒体通知的解析。
 */
internal object FlymeLyricBridge {
    private const val TAG = "FlymeStatusBarLyric"
    private const val FLAG_ALWAYS_SHOW_TICKER = 0x01000000
    private const val FLAG_ONLY_UPDATE_TICKER = 0x02000000
    private const val FLYME_TICKER_FLAGS = FLAG_ALWAYS_SHOW_TICKER or FLAG_ONLY_UPDATE_TICKER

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

    private val deviceFlags: Int? by lazy {
        runCatching {
            val a = Notification::class.java.getField("FLAG_ALWAYS_SHOW_TICKER").getInt(null)
            val b = Notification::class.java.getField("FLAG_ONLY_UPDATE_TICKER").getInt(null)
            a or b
        }.getOrNull()
    }

    fun isSupported(): Boolean = deviceFlags != null || isFlymeDevice()

    private fun effectiveFlags(): Int = deviceFlags ?: FLYME_TICKER_FLAGS

    /** Cache notification on synchronous createNotification return path only. */
    fun attach(context: Context, notificationId: Int, notification: Notification) {
        if (!isSupported()) return
        appContext = context.applicationContext
        if (mediaNotificationId != notificationId || mediaNotification !== notification) {
            postedConfirmed = false
        }
        mediaNotificationId = notificationId
        mediaNotification = notification
        decorate(notification)
    }

    /** Decorate async artwork update callback without overwriting cached notification reference. */
    fun decorateOnly(notification: Notification) {
        if (!isSupported()) return
        decorate(notification)
    }

    fun setEnabled(context: Context, value: Boolean) {
        appContext = context.applicationContext
        val effective = value && isSupported()
        val changed = enabled != effective
        enabled = effective
        if (!effective) currentLyric = ""
        if (changed || !effective) {
            mediaNotification?.let {
                decorate(it)
                repost(it)
            }
        }
    }

    fun updateLyric(lyric: String?) {
        if (!enabled || !isSupported()) return
        val text = lyric?.trim().orEmpty()
        if (text == currentLyric) return
        currentLyric = text
        val n = mediaNotification ?: return
        decorate(n)
        repost(n)
    }

    fun clear() {
        currentLyric = ""
        if (enabled && isSupported()) {
            mediaNotification?.let {
                decorate(it)
                repost(it)
            }
        }
    }

    private fun decorate(n: Notification) {
        if (!isSupported()) return
        val f = effectiveFlags()
        val show = enabled && currentLyric.isNotEmpty()
        if (show) {
            n.tickerText = currentLyric
            n.flags = n.flags or f
        } else {
            n.tickerText = ""
            n.flags = n.flags and f.inv()
        }
    }

    private fun repost(n: Notification) {
        val ctx = appContext ?: return
        if (mediaNotificationId < 0) return
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val active = nm.activeNotifications.any { it.id == mediaNotificationId }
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
            nm.notify(mediaNotificationId, n)
        } catch (error: Exception) {
            Log.w(TAG, "Flyme ticker repost failed: ${error.message}")
        }
    }
}
