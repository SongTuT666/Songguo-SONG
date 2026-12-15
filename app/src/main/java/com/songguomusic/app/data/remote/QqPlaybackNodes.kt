package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.qqFileMid
import com.songguomusic.app.data.remote.catalog.qqTrackMid
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A refreshed QQ vkey can return the same list of SIP hosts. For one recording, prefer a
 * different host on the next attempt. Never remember a URL, query, key or credential.
 */
internal class QqPlaybackNodes(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private class Failure(val mid: String, val file: String, val host: String, val at: Long)
    private val recent = ArrayDeque<Failure>()

    @Synchronized
    fun failed(song: Song) {
        val mid = song.qqTrackMid ?: return
        val file = song.qqFileMid ?: return
        val host = song.remoteStreamUrl?.toHttpUrlOrNull()?.host ?: return
        recent.removeAll { it.mid == mid && it.file == file && it.host == host }
        if (recent.size >= 16) recent.removeFirst()
        recent.addLast(Failure(mid, file, host, nowMs()))
    }

    @Synchronized
    fun failedHosts(song: Song): List<String> {
        if (recent.isEmpty()) return emptyList()
        val now = nowMs()
        while (recent.isNotEmpty() && now - recent.first().at >= 90_000L) recent.removeFirst()
        val mid = song.qqTrackMid ?: return emptyList()
        val file = song.qqFileMid ?: return emptyList()
        return recent.filter { it.mid == mid && it.file == file }.map { it.host }
    }
}

/** Only the latest provider response supplies nodes. Absolute purl fields keep their own host. */
internal fun preferredQqPlaybackNode(sip: List<String>, failedHosts: List<String>): HttpUrl? =
    sip.mapNotNull { value -> qqStreamUrl(value)?.let { url -> value to url } }
        .minWithOrNull(compareBy<Pair<String, HttpUrl>>(
            // A raw IPv4/IPv6 literal upgraded from http:// to https://<IP>/ will fail TLS hostname
            // verification, so keep domain nodes ahead of IP literals even after a domain retry.
            { (_, url) -> ':' in url.host || url.host.all { it.isDigit() || it == '.' } },
            // Untried nodes come first within the same class; if all have failed, retry the least recently failed one.
            { (_, url) -> failedHosts.indexOf(url.host) },
            { (value, _) -> value.startsWith("http://", ignoreCase = true) },
        ))?.second
