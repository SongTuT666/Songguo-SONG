package com.songguomusic.app.visual.emily

import com.songguomusic.app.data.prefs.EmilyVisualSettings

/** Limits for the ordinary player only. This does not grant access to a recording.
 * The active Media3 item, DRM, account, data budget and power checks still apply. */
internal enum class LyricAnalysisPolicy { OFF, ON_DEVICE, ALLOW_STAGE_SOURCE }

internal fun lyricAnalysisPolicy(
    stage: EmilyVisualSettings,
    explicitAlignment: Boolean,
): LyricAnalysisPolicy = when {
    stage.stageEnabled -> LyricAnalysisPolicy.ALLOW_STAGE_SOURCE
    // A separately enabled Mandarin aligner can use local or fully cached media.
    // No stage selection on a fresh install is not a request for network analysis.
    explicitAlignment || stage.previousStageMode == null -> LyricAnalysisPolicy.ON_DEVICE
    else -> LyricAnalysisPolicy.OFF
}
