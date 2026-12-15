package com.songguomusic.app.player.fusion

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.data.remote.catalog.qqFileMid
import com.songguomusic.app.data.remote.qqPlaybackCandidates
import java.security.MessageDigest
import okhttp3.HttpUrl

/**
 * Compute only for the two currently authorized streams. A digest is an identity,
 * never evidence of access. Only a separate account-bound key may ignore CDN rotation.
 */
internal fun fusionReuseKey(a: Song, b: Song, durationUs: Long, accountBound: Boolean = false): String? {
    if (durationUs <= 0L) return null
    val first = fusionStreamKey(a, accountBound) ?: return null
    val second = fusionStreamKey(b, accountBound) ?: return null
    return MessageDigest.getInstance("SHA-256")
        .digest("$durationUs:$first:$second".toByteArray(Charsets.UTF_8)).toHexString()
}

/** The caller must also bind this digest to the current authority for this particular source. */
internal fun fusionStreamKey(song: Song, accountBound: Boolean = false): String? {
    val url = fusionStreamUrl(song) ?: return null
    val digest = MessageDigest.getInstance("SHA-256")
    // Length-prefix every field. Delimiters can occur in plugin IDs, URLs and header values.
    fun field(value: String?) {
        val data = value.orEmpty().toByteArray(Charsets.UTF_8)
        digest.update((data.size ushr 24).toByte())
        digest.update((data.size ushr 16).toByte())
        digest.update((data.size ushr 8).toByte())
        digest.update(data.size.toByte())
        digest.update(data)
    }
    field(song.source.name)
    field(song.pluginId)
    field(song.remoteId)
    field(song.platformRowKey())
    field(song.durationMs.toString())
    field(song.requestedPlaybackQuality?.name)
    field(song.resolvedPlaybackQuality?.name)
    field(song.platformData[PLAYBACK_QUALITY_BITRATE_KEY])
    field(song.platformData["media_mid"])
    field(song.platformData["album_audio_id"])
    field(song.platformData["hash"])
    field(song.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY])
    field(song.platformData["pluginStreamType"])
    field(song.platformData["pluginQuality"])
    field(song.platformData["pluginActualSource"])
    field(song.platformData["pluginActualTrackId"])
    // Unknown endpoints may distinguish entirely different audio via the query of a shared path.
    val file = url.encodedPath.substringAfterLast('/')
    field(when {
        accountBound && song.source == MusicSource.NETEASE && file.isNotBlank() -> file
        accountBound && song.source == MusicSource.QQ -> qqRendition(song, url) ?: song.remoteStreamUrl
        accountBound && song.source == MusicSource.KUGOU -> kugouRendition(url) ?: song.remoteStreamUrl
        accountBound && song.source == MusicSource.BODIAN -> bodianRendition(url) ?: song.remoteStreamUrl
        accountBound && song.source == MusicSource.QISHUI -> qishuiRendition(url) ?: song.remoteStreamUrl
        else -> song.remoteStreamUrl
    })
    val headers = song.remoteHeaders.toSortedMap(String.CASE_INSENSITIVE_ORDER)
    field(headers.size.toString())
    for ((name, value) in headers) {
        field(name.lowercase())
        field(value)
    }
    return digest.digest().toHexString()
}

// QQ signs the same file again on resume. Only strip delivery parameters
// for a confirmed file MID, exact resolved tier and the provider's own CDN.
// Keep all other query fields, including any selectors, in the fingerprint.
private fun qqRendition(song: Song, url: HttpUrl): String? {
    if (!url.host.endsWith(".qqmusic.qq.com") || url.port != 443 || url.fragment != null) return null
    val mid = song.qqFileMid ?: return null
    val quality = song.resolvedPlaybackQuality ?: return null
    if (qqPlaybackCandidates(quality).none {
            it.quality == quality && url.encodedPath == "/" + it.filename(mid)
        }) return null
    val stable = url.newBuilder().host("stream.qqmusic.qq.com")
    for (name in listOf("vkey", "guid", "fromtag", "uin")) stable.removeAllQueryParameters(name)
    return stable.build().toString()
}

private val MEDIA_FILE_EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "wav")

private fun kugouRendition(url: HttpUrl): String? {
    val host = url.host.lowercase()
    if (!host.endsWith(".kugou.com") && !host.endsWith(".kugou.net")) return null
    if (url.fragment != null) return null
    val file = url.encodedPath.substringAfterLast('/')
    val ext = file.substringAfterLast('.', "").lowercase()
    if (ext !in MEDIA_FILE_EXTENSIONS || file.substringBeforeLast('.').length < 8) return null
    val stable = url.newBuilder().scheme("https").host("stream.kugou.com").port(443)
    for (name in listOf("key", "sign", "t", "expires", "expire", "token", "userid", "mid", "s", "k")) {
        stable.removeAllQueryParameters(name)
    }
    return stable.build().toString()
}

private fun bodianRendition(url: HttpUrl): String? {
    val host = url.host.lowercase()
    if (!host.endsWith(".kuwo.cn")) return null
    if (url.fragment != null) return null
    val file = url.encodedPath.substringAfterLast('/')
    val ext = file.substringAfterLast('.', "").lowercase()
    if (ext !in MEDIA_FILE_EXTENSIONS || file.substringBeforeLast('.').isBlank()) return null
    val stable = url.newBuilder().scheme("https").host("stream.kuwo.cn").port(443)
    for (name in listOf("t", "sign", "key", "token", "expire", "expires", "auth_key")) {
        stable.removeAllQueryParameters(name)
    }
    return stable.build().toString()
}

private fun qishuiRendition(url: HttpUrl): String? {
    val host = url.host.lowercase()
    val isQishuiCdn = host.endsWith(".douyinvod.com") || host.endsWith(".byteimg.com") ||
        host.endsWith(".bytedance.com") || host.endsWith(".bytecdn.cn") || host.endsWith(".snssdk.com")
    if (!isQishuiCdn || url.fragment != null || url.encodedPath.length <= 1) return null
    val stable = url.newBuilder().scheme("https").host("stream.qishui.invalid").port(443)
    for (name in listOf("x-expires", "x-signature", "policy", "sign", "t", "ts", "l", "a", "br", "bt", "cd", "ch", "cr", "cs", "cv", "dr", "ds", "er", "ft", "lr", "mime_type", "net", "pl", "qs", "rc")) {
        stable.removeAllQueryParameters(name)
    }
    return stable.build().toString()
}

private fun digestId(value: String) = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).toHexString()

// The online fingerprint already includes authority and current rendition.
// Recheck both local file descriptors before looking up any paired PCM.
internal fun fusionFileKey(durationUs: Long, a: String?, b: String?, remote: String?): String? = when {
    durationUs <= 0L -> null
    a != null && b != null -> digestId("local-judge5:$durationUs:$a:$b")
    remote == null -> null
    a != null -> digestId("file-stream-v1:$durationUs:$a:$remote")
    b != null -> digestId("stream-file-v1:$durationUs:$remote:$b")
    else -> null
}

/** Version the two finished prints separately. Raw stem blocks remain
 * reusable by the unchanged model and exact sample digest. */
internal class FusionKeys(key: String, revision: String) {
    // Recheck finished edits after kick ownership, NNLS attribution, flam NMS,
    // monophonic harmony and per-version review-marker fixes.
    val standard = digestId("edit-28:$revision:$key")
    val enhanced = digestId("stems-33:$revision:$key")
}

/** Player thread only. Cached bridge samples are shared read-only with the sink. */
internal class FusionReuse {
    // A Hit with a null offer means analysis completed and chose a regular transition.
    // Never insert a timeout, transport failure or cancelled analysis.
    class Hit(val offer: FusionOffer?, private val createdMs: Long) {
        // Reserve room for each digest, map entry, timeline and array headers.
        val bytes = 1024L + (offer?.samples?.size ?: 0) * Float.SIZE_BYTES.toLong() +
            (offer?.trace?.data?.size ?: 0) + (offer?.trace?.vocalLevels?.size ?: 0) +
            (offer?.outputGain?.bytes ?: 0L)
        fun expired(nowMs: Long): Boolean {
            val lifetimeMs = if (offer == null) 90_000L else 600_000L
            return nowMs - createdMs !in 0L until lifetimeMs
        }
    }

    private val entries = LinkedHashMap<String, Hit>(16, .75f, true)

    fun get(key: String, nowMs: Long): Hit? {
        entries.values.removeAll { it.expired(nowMs) }
        return entries[key]
    }

    fun put(key: String, offer: FusionOffer?, nowMs: Long) {
        if (key.length > 64) return
        entries.remove(key)
        entries.values.removeAll { it.expired(nowMs) }
        val hit = Hit(offer, nowMs)
        val limit = 12L * 1024 * 1024
        if (hit.bytes > limit) return
        var bytes = entries.values.sumOf { it.bytes } + hit.bytes
        val oldest = entries.values.iterator()
        while (entries.size >= 16 || bytes > limit) {
            bytes -= oldest.next().bytes
            oldest.remove()
        }
        entries[key] = hit
    }

    fun clear() = entries.clear()
}
