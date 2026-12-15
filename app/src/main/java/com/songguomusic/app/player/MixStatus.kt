package com.songguomusic.app.player

enum class MixStage { PREPARING, READY, MIXING }

enum class MixKind { SMART, ADAPTIVE, AI, AI_CLASSIC, AI_ARRANGED }

internal fun playbackMixKind(enhanced: Boolean, arrangement: String?, adaptive: Boolean): MixKind = when {
    !enhanced -> if (adaptive) MixKind.ADAPTIVE else MixKind.SMART
    arrangement == "classic" -> MixKind.AI_CLASSIC
    arrangement.isNullOrBlank() -> MixKind.AI
    else -> MixKind.AI_ARRANGED
}

data class MixStatus(
    val stage: MixStage,
    val nextTitle: String,
    val progress: Float = 0f,
    val ai: Boolean = false,
    val kind: MixKind = if (ai) MixKind.AI else MixKind.SMART,
)

/** A consumed PCM offer can still be queued behind ordinary audio in AudioTrack. */
internal fun bridgeMixStatus(
    title: String,
    state: String,
    offered: Boolean,
    audibleMs: Long,
    lengthMs: Long,
    enhanced: Boolean,
    kind: MixKind = if (enhanced) MixKind.AI else MixKind.SMART,
    preparingAi: Boolean = false,
    retrying: Boolean = false,
): MixStatus? = when {
    // While the standard print is still replaceable, describe the pending work.
    // The ai flag stays false until an enhanced print has actually been selected.
    state == "planning" || state == "listening" || (state == "waiting" && retrying) ||
        (state == "armed" && offered && preparingAi && !enhanced) ->
        MixStatus(MixStage.PREPARING, title, kind = if (preparingAi) MixKind.AI else MixKind.SMART)
    state == "adaptive_window" && offered -> MixStatus(MixStage.READY, title, kind = MixKind.ADAPTIVE)
    state == "armed" && offered -> MixStatus(MixStage.READY, title, ai = enhanced, kind = kind)
    state != "rendering" || lengthMs <= 0L || audibleMs >= lengthMs -> null
    audibleMs < 0L -> MixStatus(MixStage.READY, title, ai = enhanced, kind = kind)
    else -> MixStatus(MixStage.MIXING, title, audibleMs.toFloat() / lengthMs, enhanced, kind)
}
