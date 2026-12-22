package com.songguomusic.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.playbackQualityRank
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Evaluates current network transport and estimated downstream bandwidth to cap online audio
 * quality during weak or fluctuating network conditions, preventing playback stalls.
 */
@Singleton
class NetworkQualityAdvisor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun isConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isUnmeteredNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        val isWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return isWifiOrEthernet || (!cm.isActiveNetworkMetered && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    fun recommendedMaxQuality(): PlaybackQuality? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val active = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(active) ?: return null
        val downKbps = caps.linkDownstreamBandwidthKbps
        val metered = cm.isActiveNetworkMetered || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

        return when {
            // Severely constrained link (< 600 kbps) -> 128k keeps stream uninterrupted.
            downKbps in 1 until 600 -> PlaybackQuality.STANDARD
            // Weak link (< 2 Mbps cellular or < 1.5 Mbps Wi-Fi) -> 320k HQ (~0.32 Mbps).
            isCellular && downKbps in 1 until 2_000 -> PlaybackQuality.HIGH
            !isWifiOrEthernet && metered && downKbps in 1 until 1_800 -> PlaybackQuality.HIGH
            isWifiOrEthernet && downKbps in 1 until 1_500 -> PlaybackQuality.HIGH
            // Moderate link (< 6.5 Mbps cellular or < 5.5 Mbps Wi-Fi) -> cap ultra-heavy 24/96–192k
            // Hi-Res/Master streams (~3.5–5.5 Mbps) down to CD Lossless FLAC (~1 Mbps).
            isCellular && downKbps in 1 until 6_500 -> PlaybackQuality.LOSSLESS
            isWifiOrEthernet && downKbps in 1 until 5_500 -> PlaybackQuality.LOSSLESS
            // Healthy 4G/5G/Wi-Fi/Ethernet (or unknown bandwidth) -> keep user's full choice.
            else -> null
        }
    }

    fun adaptQuality(source: MusicSource, preferred: PlaybackQuality): PlaybackQuality {
        val normalizedPreferred = normalizePlaybackQuality(source, preferred)
        val cap = recommendedMaxQuality() ?: return normalizedPreferred
        return if (playbackQualityRank(source, normalizedPreferred) > playbackQualityRank(source, cap)) {
            normalizePlaybackQuality(source, cap)
        } else {
            normalizedPreferred
        }
    }
}
