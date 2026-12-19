package com.songguomusic.app.widget

import android.content.Context
import android.content.SharedPreferences
import com.songguomusic.app.data.model.MusicSource

enum class PlaybackWidgetStyle(
    val id: String,
    val label: String,
    val description: String,
) {
    AMBIENT_GLASS(
        id = "ambient_glass",
        label = "封面流光玻璃",
        description = "封面弥散光晕与镜面高光",
    ),
    FROSTED_GLASS(
        id = "frosted_glass",
        label = "清透半透玻璃",
        description = "通透磨砂玻璃底板",
    ),
    FULL_COVER(
        id = "full_cover",
        label = "纯享大图封面",
        description = "专辑封面铺满整卡",
    );

    companion object {
        fun fromId(raw: String?): PlaybackWidgetStyle =
            entries.firstOrNull { it.id == raw } ?: AMBIENT_GLASS
    }
}

enum class WidgetToneMode(
    val id: String,
    val label: String,
) {
    AUTO("auto", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromId(raw: String?): WidgetToneMode =
            entries.firstOrNull { it.id == raw } ?: AUTO
    }
}

enum class PlaybackWidgetLayoutMode {
    COMPACT_4X1,
    SQUARE_2X2,
    FULL_4X2,
}

enum class ListeningWallLayoutMode {
    COMPACT_4X2,
    LARGE_4X4,
}

enum class DiscoveryLayoutMode {
    COMPACT_2X2,
    WIDE_4X2,
}

data class PlaybackWidgetConfig(
    val style: PlaybackWidgetStyle = PlaybackWidgetStyle.AMBIENT_GLASS,
    val showLyrics: Boolean = true,
    val opacityPercent: Int = DEFAULT_WIDGET_OPACITY,
    val tone: WidgetToneMode = WidgetToneMode.AUTO,
)

data class ListeningWallWidgetConfig(
    val opacityPercent: Int = 84,
    val tone: WidgetToneMode = WidgetToneMode.AUTO,
)

data class DiscoveryWidgetConfig(
    val preferredSource: MusicSource? = null,
    val opacityPercent: Int = 86,
    val tone: WidgetToneMode = WidgetToneMode.AUTO,
)

internal const val DEFAULT_WIDGET_OPACITY = 88
internal const val MIN_WIDGET_OPACITY = 0
internal const val MAX_WIDGET_OPACITY = 100

internal data class PlaybackBackdropMetrics(
    val widthPx: Int,
    val heightPx: Int,
    val cornerRadiusPx: Float,
    val coverSizePx: Int,
)

/** Resolves the adaptive playback widget layout from launcher-reported min dimensions (in dp). */
internal fun resolvePlaybackWidgetLayoutMode(minWidthDp: Int, minHeightDp: Int): PlaybackWidgetLayoutMode = when {
    minWidthDp < 210 && minHeightDp >= 105 -> PlaybackWidgetLayoutMode.SQUARE_2X2
    minHeightDp < 105 -> PlaybackWidgetLayoutMode.COMPACT_4X1
    else -> PlaybackWidgetLayoutMode.FULL_4X2
}

/**
 * Computes proportional backdrop bitmap dimensions & corner radius matching the launcher's actual
 * widget cell aspect ratio so wider n×1 (4×1, 5×1, 6×1...) and n×2 (4×2, 5×2, 6×2...) widgets
 * scale cleanly with zero oval corner distortion or artwork stretching.
 */
internal fun computePlaybackBackdropMetrics(
    layoutMode: PlaybackWidgetLayoutMode,
    widgetWidthDp: Int,
    widgetHeightDp: Int,
): PlaybackBackdropMetrics = when (layoutMode) {
    PlaybackWidgetLayoutMode.SQUARE_2X2 -> {
        val wDp = (if (widgetWidthDp > 0) widgetWidthDp else 160).coerceIn(110, 320)
        val hDp = (if (widgetHeightDp > 0) widgetHeightDp else 160).coerceIn(110, 320)
        val aspect = (wDp.toFloat() / hDp.toFloat()).coerceIn(0.75f, 1.35f)
        val bw = if (aspect >= 1f) 320 else (320f * aspect).toInt().coerceAtLeast(240)
        val bh = if (aspect >= 1f) (320f / aspect).toInt().coerceAtLeast(240) else 320
        val radius = minOf(bw, bh) * 0.145f
        PlaybackBackdropMetrics(widthPx = bw, heightPx = bh, cornerRadiusPx = radius, coverSizePx = 120)
    }
    PlaybackWidgetLayoutMode.COMPACT_4X1 -> {
        val wDp = (if (widgetWidthDp > 0) widgetWidthDp else 328).coerceIn(240, 720)
        val hDp = (if (widgetHeightDp > 0) widgetHeightDp else 72).coerceIn(52, 108)
        val aspect = (wDp.toFloat() / hDp.toFloat()).coerceIn(2.8f, 8.0f)
        val bw = (wDp * 1.35f).toInt().coerceIn(360, 560)
        val bh = (bw / aspect).toInt().coerceIn(72, 128)
        // Balanced ~20dp desktop widget curvature concentric with the 46dp cover (no oversized semicircle pill)
        val radius = (bh * 0.27f).coerceIn(20f, 30f)
        PlaybackBackdropMetrics(widthPx = bw, heightPx = bh, cornerRadiusPx = radius, coverSizePx = 112)
    }
    PlaybackWidgetLayoutMode.FULL_4X2 -> {
        val wDp = (if (widgetWidthDp > 0) widgetWidthDp else 328).coerceIn(240, 720)
        val hDp = (if (widgetHeightDp > 0) widgetHeightDp else 156).coerceIn(110, 360)
        val aspect = (wDp.toFloat() / hDp.toFloat()).coerceIn(1.2f, 4.6f)
        val bw = (wDp * 1.25f).toInt().coerceIn(360, 560)
        val bh = (bw / aspect).toInt().coerceIn(140, 280)
        // Preserve constant visual corner radius (~26dp) across 4×2, 5×2, 6×2...
        val radius = (minOf(bw, bh) * 0.175f).coerceIn(24f, 42f)
        PlaybackBackdropMetrics(widthPx = bw, heightPx = bh, cornerRadiusPx = radius, coverSizePx = 148)
    }
}

/** Resolves compact 4x2 vs expanded 4x4 layout for the Listening Wall widget. */
internal fun resolveListeningWallLayoutMode(minWidthDp: Int, minHeightDp: Int): ListeningWallLayoutMode =
    if (minHeightDp >= 210) ListeningWallLayoutMode.LARGE_4X4 else ListeningWallLayoutMode.COMPACT_4X2

/**
 * Computes high-DPI Listening Wall canvas dimensions scaled safely by display density so QHD+
 * screens render crisp cover mosaics & calendar cells while low-DPI API 26 devices stay well
 * below RemoteViews Binder bitmap limits.
 */
internal fun computeListeningWallCanvasSize(compact4x2: Boolean, density: Float): Pair<Int, Int> {
    val scale = (density / 3.5f).coerceIn(0.65f, 1.0f)
    return if (compact4x2) {
        (960f * scale).toInt().coerceAtLeast(620) to (480f * scale).toInt().coerceAtLeast(310)
    } else {
        val side = (920f * scale).toInt().coerceAtLeast(600)
        side to side
    }
}

/** Resolves 2x2 vs 4x2 layout for the Discovery quick-launch widget. */
internal fun resolveDiscoveryLayoutMode(minWidthDp: Int, minHeightDp: Int): DiscoveryLayoutMode =
    if (minWidthDp < 210) DiscoveryLayoutMode.COMPACT_2X2 else DiscoveryLayoutMode.WIDE_4X2

internal fun clampWidgetOpacity(percent: Int): Int =
    percent.coerceIn(MIN_WIDGET_OPACITY, MAX_WIDGET_OPACITY)

/** Maps stored glass opacity (0..100, 100=solid) to user-facing glass transparency (0..100, 100=fully clear). */
internal fun widgetOpacityToTransparencyPercent(opacityPercent: Int): Int =
    (100 - clampWidgetOpacity(opacityPercent)).coerceIn(0, 100)

/** Maps user-facing glass transparency (0..100, 100=fully clear) to stored glass opacity (0..100, 100=solid). */
internal fun widgetTransparencyToOpacityPercent(transparencyPercent: Int): Int =
    clampWidgetOpacity(100 - transparencyPercent.coerceIn(0, 100))

/** Device-local per-widget appearance preferences (isolated from portable cloud/backup archives). */
internal object WidgetConfigStore {
    private const val PREFS_NAME = "song_desktop_widgets_v1"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadDefaultPlaybackConfig(context: Context): PlaybackWidgetConfig {
        val p = prefs(context)
        return PlaybackWidgetConfig(
            style = PlaybackWidgetStyle.fromId(p.getString("pb_default_style", null)),
            showLyrics = p.getBoolean("pb_default_lyrics", true),
            opacityPercent = clampWidgetOpacity(p.getInt("pb_default_opacity", DEFAULT_WIDGET_OPACITY)),
            tone = WidgetToneMode.fromId(p.getString("pb_default_tone", null)),
        )
    }

    fun saveDefaultPlaybackConfig(context: Context, config: PlaybackWidgetConfig) {
        prefs(context).edit()
            .putString("pb_default_style", config.style.id)
            .putBoolean("pb_default_lyrics", config.showLyrics)
            .putInt("pb_default_opacity", clampWidgetOpacity(config.opacityPercent))
            .putString("pb_default_tone", config.tone.id)
            .apply()
    }

    fun loadPlaybackConfig(context: Context, appWidgetId: Int): PlaybackWidgetConfig {
        val p = prefs(context)
        val fallback = loadDefaultPlaybackConfig(context)
        return PlaybackWidgetConfig(
            style = p.getString("pb_${appWidgetId}_style", null)?.let { PlaybackWidgetStyle.fromId(it) } ?: fallback.style,
            showLyrics = if (p.contains("pb_${appWidgetId}_lyrics")) p.getBoolean("pb_${appWidgetId}_lyrics", fallback.showLyrics) else fallback.showLyrics,
            opacityPercent = if (p.contains("pb_${appWidgetId}_opacity")) clampWidgetOpacity(p.getInt("pb_${appWidgetId}_opacity", fallback.opacityPercent)) else fallback.opacityPercent,
            tone = p.getString("pb_${appWidgetId}_tone", null)?.let { WidgetToneMode.fromId(it) } ?: fallback.tone,
        )
    }

    fun savePlaybackConfig(context: Context, appWidgetId: Int, config: PlaybackWidgetConfig) {
        prefs(context).edit()
            .putString("pb_${appWidgetId}_style", config.style.id)
            .putBoolean("pb_${appWidgetId}_lyrics", config.showLyrics)
            .putInt("pb_${appWidgetId}_opacity", clampWidgetOpacity(config.opacityPercent))
            .putString("pb_${appWidgetId}_tone", config.tone.id)
            .apply()
    }

    fun loadDefaultListeningWallConfig(context: Context): ListeningWallWidgetConfig {
        val p = prefs(context)
        return ListeningWallWidgetConfig(
            opacityPercent = clampWidgetOpacity(p.getInt("wall_default_opacity", 84)),
            tone = WidgetToneMode.fromId(p.getString("wall_default_tone", null)),
        )
    }

    fun saveDefaultListeningWallConfig(context: Context, config: ListeningWallWidgetConfig) {
        prefs(context).edit()
            .putInt("wall_default_opacity", clampWidgetOpacity(config.opacityPercent))
            .putString("wall_default_tone", config.tone.id)
            .apply()
    }

    fun loadListeningWallConfig(context: Context, appWidgetId: Int): ListeningWallWidgetConfig {
        val p = prefs(context)
        val fallback = loadDefaultListeningWallConfig(context)
        return ListeningWallWidgetConfig(
            opacityPercent = if (p.contains("wall_${appWidgetId}_opacity")) clampWidgetOpacity(p.getInt("wall_${appWidgetId}_opacity", fallback.opacityPercent)) else fallback.opacityPercent,
            tone = p.getString("wall_${appWidgetId}_tone", null)?.let { WidgetToneMode.fromId(it) } ?: fallback.tone,
        )
    }

    fun saveListeningWallConfig(context: Context, appWidgetId: Int, config: ListeningWallWidgetConfig) {
        prefs(context).edit()
            .putInt("wall_${appWidgetId}_opacity", clampWidgetOpacity(config.opacityPercent))
            .putString("wall_${appWidgetId}_tone", config.tone.id)
            .apply()
    }

    fun loadDefaultDiscoveryConfig(context: Context): DiscoveryWidgetConfig {
        val p = prefs(context)
        val rawSource = p.getString("disc_default_source", null)
        val source = rawSource?.let { name -> MusicSource.entries.firstOrNull { it.name == name } }
        return DiscoveryWidgetConfig(
            preferredSource = source,
            opacityPercent = clampWidgetOpacity(p.getInt("disc_default_opacity", 86)),
            tone = WidgetToneMode.fromId(p.getString("disc_default_tone", null)),
        )
    }

    fun saveDefaultDiscoveryConfig(context: Context, config: DiscoveryWidgetConfig) {
        prefs(context).edit().apply {
            if (config.preferredSource != null) {
                putString("disc_default_source", config.preferredSource.name)
            } else {
                remove("disc_default_source")
            }
            putInt("disc_default_opacity", clampWidgetOpacity(config.opacityPercent))
            putString("disc_default_tone", config.tone.id)
        }.apply()
    }

    fun loadDiscoveryConfig(context: Context, appWidgetId: Int): DiscoveryWidgetConfig {
        val p = prefs(context)
        val fallback = loadDefaultDiscoveryConfig(context)
        val source = if (p.contains("disc_${appWidgetId}_source")) {
            p.getString("disc_${appWidgetId}_source", null)?.let { name -> MusicSource.entries.firstOrNull { it.name == name } }
        } else {
            fallback.preferredSource
        }
        return DiscoveryWidgetConfig(
            preferredSource = source,
            opacityPercent = if (p.contains("disc_${appWidgetId}_opacity")) clampWidgetOpacity(p.getInt("disc_${appWidgetId}_opacity", fallback.opacityPercent)) else fallback.opacityPercent,
            tone = p.getString("disc_${appWidgetId}_tone", null)?.let { WidgetToneMode.fromId(it) } ?: fallback.tone,
        )
    }

    fun saveDiscoveryConfig(context: Context, appWidgetId: Int, config: DiscoveryWidgetConfig) {
        prefs(context).edit().apply {
            if (config.preferredSource != null) {
                putString("disc_${appWidgetId}_source", config.preferredSource.name)
            } else {
                remove("disc_${appWidgetId}_source")
            }
            putInt("disc_${appWidgetId}_opacity", clampWidgetOpacity(config.opacityPercent))
            putString("disc_${appWidgetId}_tone", config.tone.id)
        }.apply()
    }

    fun deleteWidgetConfig(context: Context, appWidgetId: Int) {
        prefs(context).edit()
            .remove("pb_${appWidgetId}_style")
            .remove("pb_${appWidgetId}_lyrics")
            .remove("pb_${appWidgetId}_opacity")
            .remove("pb_${appWidgetId}_tone")
            .remove("wall_${appWidgetId}_opacity")
            .remove("wall_${appWidgetId}_tone")
            .remove("disc_${appWidgetId}_source")
            .remove("disc_${appWidgetId}_opacity")
            .remove("disc_${appWidgetId}_tone")
            .apply()
    }
}
