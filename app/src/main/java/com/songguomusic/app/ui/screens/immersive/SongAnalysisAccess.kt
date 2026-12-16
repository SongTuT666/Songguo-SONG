package com.songguomusic.app.ui.screens.immersive

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.neteaseAuthStore
import com.songguomusic.app.data.remote.platformAccountStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.*

/**
 * One set of revocable grants for both consumers of StageCurveCache. Keeping
 * the tracker in a ViewModel would mint a different epoch for the same bytes.
 * No renderer, WebView or playback controls are constructed here.
 */
@Singleton
class SongAnalysisAccess @Inject constructor(
    @ApplicationContext private val context: Context,
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val plugins: PluginAppRepository,
) {
    private fun neteaseAnalysisStamp(prefs: Preferences): String? =
        prefs[stringPreferencesKey("cookie_ciphertext")]?.takeIf(String::isNotBlank)?.let { encrypted ->
            analysisScopeDigest(encrypted, prefs[stringPreferencesKey("profile_json")])
        }
    private fun platformAnalysisKey(source: MusicSource) = stringPreferencesKey(when (source) {
        MusicSource.QQ -> "qq_cookie_encrypted"
        MusicSource.KUGOU -> "kugou_cookie_encrypted"
        MusicSource.QISHUI -> "qishui_cookie_encrypted"
        MusicSource.BODIAN -> "bodian_cookie_encrypted"
        else -> error("Unsupported analysis source")
    })
    private fun platformAnalysisStamp(prefs: Preferences, source: MusicSource): String? =
        prefs[platformAnalysisKey(source)]?.takeIf(String::isNotBlank)?.let { analysisScopeDigest(it) }
    private val neteaseAnalysisScope = fencedAnalysisScopes("NETEASE",
        context.neteaseAuthStore.data.map(::neteaseAnalysisStamp), { netease.session },
        { neteaseAnalysisStamp(context.neteaseAuthStore.data.first()) }) { session, stamp ->
        val profile = session?.profile
        val deadline = if (profile?.svipActive == true) profile.svipExpireTime.takeIf { it > 0 } ?: 0L else Long.MAX_VALUE
        analysisSourceScope("NETEASE", stamp, profile?.userId?.takeIf { it > 0 }?.toString(),
            loggedIn = !session?.cookie.isNullOrBlank(), rightsKnown = profile?.svipKnown == true && profile.vipType >= 0,
            rightsTag = "${profile?.vipType}:${profile?.svipKnown}:${profile?.svipActive}:${profile?.svipExpireTime}",
            rightsDeadlineMs = deadline)
    }
    private fun platformAnalysisScope(source: MusicSource) = fencedAnalysisScopes(source.name,
        context.platformAccountStore.data.map { platformAnalysisStamp(it, source) }, { platforms.session(source) },
        { platformAnalysisStamp(context.platformAccountStore.data.first(), source) }) { session, stamp ->
        val loggedIn = session?.loggedIn == true && session.source == source
        val rightsKnown = (session?.vipKnown == true && session.vipType >= 0) ||
            (loggedIn && source in setOf(MusicSource.KUGOU, MusicSource.BODIAN))
        analysisSourceScope(source.name, stamp, session?.userId,
            loggedIn = loggedIn,
            rightsKnown = rightsKnown,
            rightsTag = "${session?.vipKnown}:${session?.vipType}:${session?.writeReady}")
    }
    private val pluginAnalysisScope: Flow<EmilyAnalysisSourceScope> = plugins.analysisScopeFingerprint
        .map { fingerprint ->
            val enabled = fingerprint.isNotBlank()
            analysisSourceScope(
                source = MusicSource.PLUGIN.name,
                credentialStamp = if (enabled) analysisScopeDigest(fingerprint) else null,
                accountId = if (enabled) "plugins" else null,
                loggedIn = enabled,
                rightsKnown = enabled,
                rightsTag = if (enabled) "enabled" else "none",
            )
        }
        .distinctUntilChanged()
    // Optional analysis identity only. Store/session failures cannot alter the original player/catalog.
    private val analysisAuthorityTracker = EmilyAnalysisAuthorityTracker()
    internal val emilyAnalysisAuthority = combine(
        combine(
            neteaseAnalysisScope,
            platformAnalysisScope(MusicSource.KUGOU),
            platformAnalysisScope(MusicSource.QQ),
            platformAnalysisScope(MusicSource.QISHUI),
            platformAnalysisScope(MusicSource.BODIAN),
        ) { n, k, q, s, b -> listOf(n, k, q, s, b) },
        pluginAnalysisScope,
    ) { builtins, plugin ->
        analysisAuthorityTracker.update(builtins + plugin)
    }.stateIn(CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.WhileSubscribed(30_000L, replayExpirationMillis = Long.MAX_VALUE),
        com.songguomusic.app.visual.emily.EmilyAnalysisAuthority(
            com.songguomusic.app.visual.emily.EmilyAnalysisAuthority.nextEpoch(), emptySet()))
}
