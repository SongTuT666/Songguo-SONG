package com.songguomusic.app.visual.emily

import org.json.JSONObject

/** Atomic transport ownership only; never wait for a PCM drain while holding this state lock. */
internal class EmilyPcmChannel {
    data class State(val selected: Boolean, val disabled: Boolean)
    private val lock = Any()
    private var revision = 0L
    private var selected = false
    private var disabled = false

    fun claim(eligible: () -> Boolean): Long? = synchronized(lock) {
        if (disabled || !eligible()) null else { selected = true; ++revision }
    }

    fun disable() = synchronized(lock) { disabled = true; selected = false; ++revision }

    fun invalidate(action: () -> Unit = {}) = synchronized(lock) {
        action(); selected = false; ++revision
    }

    fun current(ticket: Long): Boolean = synchronized(lock) {
        selected && !disabled && revision == ticket
    }

    fun state(): State = synchronized(lock) { State(selected, disabled) }
}

/** Main-thread, one-entry memo: raw equality never replaces canonical JSON equality. */
internal class EmilyCanonicalObjectCache(private val normalize: (String) -> String?) {
    private var lastInput: String? = null
    private var lastCanonical: String? = null

    fun canonical(input: String): String? {
        if (input == lastInput) return lastCanonical
        val value = normalize(input) ?: return null // Invalid input must remain rejectable/retryable.
        lastInput = input
        lastCanonical = value
        return value
    }
}

/**
 * One immutable preference/motion profile and the latest complete native layout.
 * The caller still samples the exact player clock and resolves the original cue on every request.
 * This cache only avoids reparsing/serializing an unchanged settings + layout combination.
 */
internal class EmilyPositionSettingsJsonCache(settingsJson: String, motionEnabled: Boolean) {
    private val settings = JSONObject(settingsJson).put("motionEnabled", motionEnabled)
    private var lastLayout: String? = null
    private var lastJson: String? = null

    fun encode(layoutJson: String): String {
        if (layoutJson == lastLayout) lastJson?.let { return it }
        // Parse before mutating or publishing the key, so malformed data cannot poison the cache.
        val layout = JSONObject(layoutJson)
        val value = settings.put("layout", layout).toString()
        lastLayout = layoutJson
        lastJson = value
        return value
    }
}

/** Only a confirmed, settled pause may replace clock polling with identity health checks. */
internal class EmilyTransportCadence<T> {
    companion object {
        const val CLOCK_INTERVAL_MS = 80L
        const val MIX_HANDOFF_INTERVAL_MS = 32L
        const val PAUSED_HEALTH_INTERVAL_MS = 1_000L
    }

    var intervalMs = CLOCK_INTERVAL_MS
        private set
    private var published: T? = null

    /** Events always publish. A health check suppresses only an unchanged settled pause. */
    fun shouldPublish(sample: T, stablePause: Boolean, healthCheck: Boolean, seed: Boolean): Boolean {
        intervalMs = if (stablePause) PAUSED_HEALTH_INTERVAL_MS else CLOCK_INTERVAL_MS
        return !healthCheck || !stablePause || seed || sample != published
    }

    fun didPublish(sample: T, activeMixHandoff: Boolean = false) {
        published = sample
        if (intervalMs != PAUSED_HEALTH_INTERVAL_MS) {
            intervalMs = if (activeMixHandoff) MIX_HANDOFF_INTERVAL_MS else CLOCK_INTERVAL_MS
        }
    }

    fun reset() {
        intervalMs = CLOCK_INTERVAL_MS
        published = null
    }
}

internal fun isEmilyTransportSettledPause(
    playing: Boolean,
    playWhenReady: Boolean,
    ready: Boolean,
    hasError: Boolean,
    timelineConfirmed: Boolean,
    mediaKey: String,
    presentedKey: String?,
    presentationPending: Boolean,
    settledIdleOrEnded: Boolean = false,
): Boolean = !playing && !playWhenReady &&
    ((ready && timelineConfirmed) || settledIdleOrEnded || hasError) &&
    mediaKey.isNotBlank() && mediaKey == presentedKey && !presentationPending
