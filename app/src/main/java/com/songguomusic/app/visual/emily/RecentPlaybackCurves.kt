package com.songguomusic.app.visual.emily

/**
 * A refreshed signed URL can change the stage scope even for identical audio. Only after
 * an authorised, complete playback cache entry has been read and re-hashed may we try
 * its previous curve file. No URLs, audio, credentials or curves are retained here.
 * Confined to the native analysis worker. The original file's size and CRC still apply.
 */
internal class RecentPlaybackCurves {
    internal data class Proof(val rendition: String, val content: String)
    private val files = LinkedHashMap<Proof, String>(4, .75f, true)

    private fun rendition(
        grant: EmilyAnalysisAuthority?, revision: Long, songKey: String, representation: String, nowMs: Long,
    ): String? {
        if (grant == null || grant.epoch <= 0 || grant.knownSources.isEmpty() ||
            nowMs >= grant.rightsDeadlineMs
        ) return null
        val scope = "lyrics-playback-v1/${grant.epoch}/$revision/${grant.rightsDeadlineMs}"
        return stageCurveKey(scope, songKey, representation, "hint")
    }

    // A hint only chooses the order of I/O. It cannot read a curve or identify an audio file.
    fun mayReuse(
        grant: EmilyAnalysisAuthority?, revision: Long, songKey: String, representation: String, nowMs: Long,
    ): Boolean {
        if (files.isEmpty()) return false
        val hint = rendition(grant, revision, songKey, representation, nowMs) ?: return false
        return files.keys.any { it.rendition == hint }
    }

    fun proof(
        grant: EmilyAnalysisAuthority?,
        revision: Long,
        songKey: String,
        representation: String,
        digest: String,
        completePlaybackCache: Boolean,
        nowMs: Long,
    ): Proof? {
        if (!completePlaybackCache || !StageCurveCache.validToken("48000-$digest")) return null
        val id = rendition(grant, revision, songKey, representation, nowMs) ?: return null
        return Proof(id, VerifiedAnalysisMediaStore.hash("$id/$digest"))
    }

    fun remember(proof: Proof?, fileKey: String) {
        if (proof == null) return
        files[proof] = fileKey
        if (files.size > 4) files.remove(files.keys.first())
    }

    fun read(proof: Proof?, cache: StageCurveCache): ByteArray? {
        val fileKey = files[proof ?: return null] ?: return null
        val bytes = cache.read(fileKey)
        if (bytes == null) files.remove(proof)
        return bytes
    }
}
