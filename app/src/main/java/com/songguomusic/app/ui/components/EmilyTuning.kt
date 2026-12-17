package com.songguomusic.app.ui.components

import com.songguomusic.app.data.prefs.EmilyVisualSettings
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class EmilyTuningSection(val label: String, val resetLabel: String) {
    STAGE("舞台", "恢复均衡风格，保留 AI 舞台选择"),
    COVER("粒子", "恢复粒子外观"),
    RHYTHM("律动", "恢复律动强度与速度"),
    LYRICS("歌词", "恢复舞台歌词样式，保留翻译开关和时间"),
}

/** One mapping for the slider, accessibility actions, default mark, comparison and reset.
 * The document stores renderer units. Values shown as a strength cover the whole ruler. */
internal enum class EmilyDial(
    val label: String,
    val hint: String,
    val minimum: Float,
    val maximum: Float,
    val tag: String,
    val example: String = "",
) {
    POINT("粒子大小", "细小光点到饱满颗粒", .55f, 1.75f, "emily_point_scale"),
    LIGHT("封面明暗", "向右提亮暗部，保留封面原色", .6f, 1.8f, "emily_color_boost"),
    DEPTH("浮雕深度", "让封面亮部凸起，侧看更明显", 0f, 1f, "emily_cover_depth"),
    WAVE("粒子起伏", "音乐推动封面表面前后起伏", 0f, 1.6f, "emily_particle_intensity", "wave"),
    SPEED("波纹流速", "只改变纹理游动速度，鼓点仍跟拍", .3f, 2f, "emily_flow_speed", "speed"),
    JUMP("鼓点弹跳", "封面和歌词一起放大、回弹", 0f, 2f, "emily_stage_jump", "jump"),
    SWAY("镜头摇摆", "随拍左右偏转、轻微倾斜", 0f, 1.8f, "emily_camera_strength", "sway"),
    FONT("歌词大小", "原文与译文一起缩放，长句自动适配", .65f, 1.4f, "emily_lyric_scale");

    val home: Float get() = read(defaults)
    fun read(v: EmilyVisualSettings): Float = when (this) {
        POINT -> v.pointScale
        LIGHT -> v.colorBoost
        DEPTH -> v.depth
        WAVE -> v.intensity
        SPEED -> v.flowSpeed
        JUMP -> v.stageJumpStrength
        SWAY -> v.cameraStrength
        FONT -> v.lyricScale
    }
    fun apply(v: EmilyVisualSettings, value: Float): EmilyVisualSettings {
        val x = if (value.isFinite()) value.coerceIn(minimum, maximum) else home
        return when (this) {
            POINT -> v.copy(pointScale = x)
            LIGHT -> v.copy(colorBoost = x)
            DEPTH -> v.copy(depth = x)
            WAVE -> v.copy(intensity = x)
            SPEED -> v.copy(flowSpeed = x)
            JUMP -> v.copy(stageJumpStrength = x)
            SWAY -> v.copy(cameraStrength = x)
            FONT -> v.copy(lyricScale = x)
        }
    }
    fun position(value: Float) = ((value - minimum) / (maximum - minimum)).coerceIn(0f, 1f)
    fun fromPosition(position: Float): Float {
        val value = minimum + position.coerceIn(0f, 1f) * (maximum - minimum)
        return ((value * 100f).roundToInt() / 100f).coerceIn(minimum, maximum)
    }
    fun format(value: Float): String = when (this) {
        POINT, SPEED, FONT -> String.format(Locale.ROOT, "%.2f×", value)
        LIGHT -> ((value - 1f) * 100f).roundToInt().let { if (it > 0) "+$it" else it.toString() }
        else -> if (value == 0f) "关闭" else "${(position(value) * 100f).roundToInt().coerceAtLeast(1)}%"
    }
    companion object {
        private val defaults = EmilyVisualSettings()
        val cover = listOf(POINT, LIGHT, DEPTH)
        val rhythm = listOf(WAVE, SPEED, JUMP, SWAY)
        val style = cover + rhythm
    }
}

/** Only copy the fields on the page. An overall style never changes AI, lyrics or player state. */
internal fun EmilyTuningSection.copyLook(
    current: EmilyVisualSettings,
    from: EmilyVisualSettings,
): EmilyVisualSettings {
    val controls = when (this) {
        EmilyTuningSection.STAGE -> EmilyDial.style
        EmilyTuningSection.COVER -> EmilyDial.cover
        EmilyTuningSection.RHYTHM -> EmilyDial.rhythm
        EmilyTuningSection.LYRICS -> return current.copy(
            particleLyrics = from.particleLyrics, lyricScale = from.lyricScale, lyricDisplayMode = from.lyricDisplayMode,
            lyricMotionStyle = from.lyricMotionStyle, lyricGlow = from.lyricGlow,
            lyricTranslationMode = from.lyricTranslationMode,
        )
    }
    return controls.fold(current) { value, dial -> dial.apply(value, dial.read(from)) }
}

internal data class EmilyStagePreset(
    val name: String,
    val hint: String,
    private val target: EmilyVisualSettings,
) {
    fun apply(value: EmilyVisualSettings) = EmilyTuningSection.STAGE.copyLook(value, target)
    fun matches(value: EmilyVisualSettings) = EmilyDial.style.all { abs(it.read(value) - it.read(target)) < .005f }
}

internal val EmilyStagePresets = listOf(
    EmilyStagePreset("均衡", "轻微跟拍", EmilyVisualSettings()),
    EmilyStagePreset("现场", "强鼓点 · 大摇摆", EmilyVisualSettings(
        stageJumpStrength = 1.25f, intensity = 1.25f, cameraStrength = 1.05f, depth = .42f,
        pointScale = 1.12f, colorBoost = 1.32f, flowSpeed = 1.35f,
    )),
    EmilyStagePreset("浮雕", "细颗粒 · 深层次", EmilyVisualSettings(
        stageJumpStrength = .35f, intensity = .70f, cameraStrength = .35f, depth = .78f,
        pointScale = .88f, colorBoost = 1.20f, flowSpeed = .80f,
    )),
    EmilyStagePreset("静谧", "慢起伏 · 无弹跳", EmilyVisualSettings(
        stageJumpStrength = 0f, intensity = .35f, cameraStrength = .12f, depth = .18f,
        pointScale = .92f, colorBoost = .95f, flowSpeed = .55f,
    )),
)

internal fun emilyStageStatus(phase: String?, playing: Boolean, reduced: Boolean): String = when {
    reduced -> "已减少动态效果，舞台律动暂停"
    phase == "comparing" -> "松开后恢复 AI 舞台"
    phase == "mix" -> "跟随当前混音片段"
    phase in listOf("unavailable", "unsupported", "pcm") -> "当前仅能跟随实时频谱"
    phase == "analyzing" -> "正在分析整曲"
    phase == "preview" -> if (playing) "首段已生效 · 补全整曲中" else "首段就绪 · 补全整曲中"
    phase == "restoring" -> "正在读取舞台缓存"
    phase in listOf("ready", "prewarm", "memory", "disk") -> when {
        !playing -> when (phase) {
            "ready" -> "新分析就绪，播放后跟随"
            "prewarm" -> "预分析就绪，播放后跟随"
            else -> "缓存分析就绪，播放后跟随"
        }
        phase == "ready" -> "本次新分析 · 已跟随歌曲"
        phase == "prewarm" -> "已提前预分析 · 跟随歌曲"
        phase == "memory" -> "已复用内存缓存分析"
        else -> "已复用本地缓存分析"
    }
    else -> "等待本曲音频"
}

internal val emilyLyricStyles = listOf(
    "float" to "漂浮", "glass" to "流光", "smooth" to "柔和",
    "quick" to "轻快", "shine" to "闪耀", "glitch" to "故障",
)
internal fun emilyLyricStyleHint(style: String) = when (style) {
    "glass" -> "换句时轻滑，亮边掠过字面"
    "smooth" -> "慢速淡入淡出，减少位移"
    "quick" -> "快速换句，缩短停留的余影"
    "shine" -> "换句时增强扫光和闪烁"
    "glitch" -> "短暂错位和色彩分离"
    else -> "换句时缓缓上浮"
}
