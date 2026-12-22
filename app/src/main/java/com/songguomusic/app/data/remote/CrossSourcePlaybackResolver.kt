package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.CrossSourceMatchCandidate
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_LOCAL_ID_KEY
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_MODE_AUTO
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_MODE_PINNED
import com.songguomusic.app.data.model.PreferredAudioSourceRecord
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioPluginId
import com.songguomusic.app.data.model.actualAudioRemoteId
import com.songguomusic.app.data.model.actualAudioSource
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.data.model.withAlternateAudioFrom
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.repository.MusicRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Scores and resolves cross-source audio matches for grayed, unavailable, or 30s-preview tracks
 * strictly using the user's local library, logged-in music sources, and enabled stream plugins.
 */
@Singleton
class CrossSourcePlaybackResolver @Inject constructor(
    private val musicRepository: MusicRepository,
    private val neteaseAccounts: NeteaseAccountRepository,
    private val platformAccounts: PlatformAccountRepository,
    private val musicPlugins: MusicPluginRepository,
    private val settingsRepository: SettingsRepository,
) {
    private val fallbackOrder = listOf(
        MusicSource.NETEASE,
        MusicSource.QQ,
        MusicSource.KUGOU,
        MusicSource.QISHUI,
        MusicSource.BODIAN,
        MusicSource.PLUGIN,
    )

    internal suspend fun loggedInOnlineSources(): Set<MusicSource> {
        val result = LinkedHashSet<MusicSource>()
        val hasNetease = try {
            neteaseAccounts.session.first() != null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
        if (hasNetease) {
            result.add(MusicSource.NETEASE)
        }
        for (source in listOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
            val active = try {
                val session = platformAccounts.session(source).first()
                session?.loggedIn == true && !session.sessionExpired
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (active) result.add(source)
        }
        val hasEnabledStreamPlugin = try {
            musicPlugins.enabledStreamPlugins().isNotEmpty()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
        if (hasEnabledStreamPlugin) {
            result.add(MusicSource.PLUGIN)
        }
        return result
    }

    /**
     * Resolves a previously pinned/remembered alternate source for [hostSong], if one is saved.
     * Returns `null` when no mapping exists or the mapped candidate fails to yield playable audio.
     */
    internal suspend fun resolvePinnedFallback(
        hostSong: Song,
        resolveCandidate: suspend (Song) -> RemoteMusicRepository.PlaybackResolution,
    ): Song? {
        val record = settingsRepository.preferredAudioSource(hostSong.stableKey) ?: return null
        val targetSource = record.musicSource ?: return null
        if (targetSource == hostSong.source && record.pluginId == hostSong.pluginId) return null
        if (targetSource == MusicSource.LOCAL) {
            val localMatch = findLocalCandidate(hostSong, preferredLocalId = record.localId) ?: return null
            return hostSong.withAlternateAudioFrom(localMatch, mode = PLAYBACK_ACTUAL_MODE_PINNED)
        }
        val candidate = record.toCandidateSong() ?: return null
        val resolved = try {
            withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolveCandidate(candidate) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }?.song ?: return null
        if (!isPlayableAlternateStream(resolved)) return null
        return hostSong.withAlternateAudioFrom(resolved, mode = PLAYBACK_ACTUAL_MODE_PINNED)
    }

    /**
     * Searches Local + logged-in online sources (and optionally extra public sources for manual UI)
     * and returns scored, deduplicated cross-source candidates sorted by match quality.
     */
    internal suspend fun searchCandidates(
        hostSong: Song,
        customQuery: String? = null,
        includeUnauthenticatedForManual: Boolean = false,
        searchRemotePage: suspend (MusicSource, String, Int) -> CatalogPage<Song>,
    ): List<CrossSourceMatchCandidate> {
        val cleanedTitle = AmllTtmlLyricsSource.stripTitleNoise(hostSong.title)
        val primaryArtist = hostSong.artist.split(ARTIST_SPLIT_REGEX).firstOrNull()?.trim().orEmpty()
        val query = customQuery?.trim()?.takeIf(String::isNotBlank)
            ?: listOf(cleanedTitle, primaryArtist).filter(String::isNotBlank).joinToString(" ").ifBlank { hostSong.title.trim() }
        if (query.isBlank()) return emptyList()

        val loggedIn = loggedInOnlineSources()
        val targetOnlineSources = buildList {
            for (source in fallbackOrder) {
                if (source == hostSong.source && source != MusicSource.PLUGIN) continue
                if (source in loggedIn) {
                    add(source)
                } else if (includeUnauthenticatedForManual && source != MusicSource.PLUGIN) {
                    add(source)
                }
            }
        }

        val activeActualSource = hostSong.actualAudioSource?.takeIf { hostSong.isUsingAlternateAudioSource }
        val activeActualPluginId = hostSong.actualAudioPluginId
        val activeActualRemoteId = hostSong.actualAudioRemoteId

        val rawCandidates = coroutineScope {
            val localDeferred = async {
                if (hostSong.isLocal) emptyList()
                else searchLocalCandidates(hostSong, customQuery)
            }
            val remoteDeferreds = targetOnlineSources.map { source ->
                async {
                    val isLoggedInSource = source in loggedIn
                    val rows = runCatching {
                        withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                            searchRemotePage(source, query, if (includeUnauthenticatedForManual) 8 else 6).items
                        }.orEmpty()
                    }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        emptyList()
                    }
                    rows.filter { candidate ->
                        candidate.source != MusicSource.SPOTIFY &&
                            candidate.externalPlaybackUri.isNullOrBlank() &&
                            !(candidate.source == hostSong.source && candidate.pluginId == hostSong.pluginId &&
                                candidate.remoteId == hostSong.remoteId)
                    }.mapNotNull { candidate ->
                        scoreCandidate(
                            hostSong = hostSong,
                            candidate = candidate,
                            isLoggedInSource = isLoggedInSource,
                            relaxedForManualQuery = !customQuery.isNullOrBlank(),
                            activeActualSource = activeActualSource,
                            activeActualPluginId = activeActualPluginId,
                            activeActualRemoteId = activeActualRemoteId,
                        )
                    }
                }
            }
            val localMatches = localDeferred.await().mapNotNull { localSong ->
                scoreCandidate(
                    hostSong = hostSong,
                    candidate = localSong,
                    isLoggedInSource = true,
                    relaxedForManualQuery = !customQuery.isNullOrBlank(),
                    activeActualSource = activeActualSource,
                    activeActualPluginId = activeActualPluginId,
                    activeActualRemoteId = activeActualRemoteId,
                )
            }
            localMatches + remoteDeferreds.awaitAll().flatten()
        }

        // Deduplicate by stableCandidateKey and sort: logged-in/local high-confidence matches first.
        val deduped = LinkedHashMap<String, CrossSourceMatchCandidate>()
        rawCandidates
            .sortedWith(
                compareByDescending<CrossSourceMatchCandidate> { it.candidateSong.isLocal && it.score >= AUTO_FALLBACK_MIN_SCORE }
                    .thenByDescending { it.isLoggedInSource }
                    .thenByDescending { it.score }
                    .thenBy { it.durationDiffMs ?: Long.MAX_VALUE },
            )
            .forEach { item ->
                deduped.putIfAbsent(item.stableCandidateKey, item)
            }
        return deduped.values.take(if (includeUnauthenticatedForManual) 24 else 8).toList()
    }

    /**
     * Automatically finds and resolves the highest-confidence full-length playable track from
     * Local library or the user's logged-in other sources when [hostSong] is unavailable or a 30s trial.
     */
    internal suspend fun resolveAutoFallback(
        hostSong: Song,
        searchRemotePage: suspend (MusicSource, String, Int) -> CatalogPage<Song>,
        resolveCandidate: suspend (Song) -> RemoteMusicRepository.PlaybackResolution,
    ): Song? {
        if (hostSong.isLocal || hostSong.source == MusicSource.SPOTIFY) return null
        if (hostSong.title.isBlank()) return null

        val candidates = searchCandidates(
            hostSong = hostSong,
            customQuery = null,
            includeUnauthenticatedForManual = false,
            searchRemotePage = searchRemotePage,
        ).filter { it.score >= AUTO_FALLBACK_MIN_SCORE && it.isLoggedInSource }
        if (candidates.isEmpty()) return null

        // Probe at most 4 top candidates (local hits immediately with zero network).
        for (item in candidates.take(4)) {
            val candidate = item.candidateSong
            if (candidate.isLocal) {
                return hostSong.withAlternateAudioFrom(candidate, mode = PLAYBACK_ACTUAL_MODE_AUTO)
            }
            val resolved = runCatching {
                withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolveCandidate(candidate) }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                null
            }?.song ?: continue
            if (isPlayableAlternateStream(resolved)) {
                return hostSong.withAlternateAudioFrom(resolved, mode = PLAYBACK_ACTUAL_MODE_AUTO)
            }
        }
        return null
    }

    private suspend fun findLocalCandidate(hostSong: Song, preferredLocalId: Long?): Song? {
        if (!musicRepository.canReadSongs) return null
        val localSongs = try {
            musicRepository.loadSongsForPlayback()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        if (preferredLocalId != null) {
            localSongs.firstOrNull { it.id == preferredLocalId }?.let { matched ->
                // Guard against cross-device MediaStore ID drift: accept only if title loosely matches.
                val hostBase = AmllTtmlLyricsSource.normalizeForMatch(AmllTtmlLyricsSource.stripTitleNoise(hostSong.title))
                val candBase = AmllTtmlLyricsSource.normalizeForMatch(AmllTtmlLyricsSource.stripTitleNoise(matched.title))
                if (hostBase.isBlank() || candBase.isBlank() ||
                    hostBase == candBase || candBase in hostBase || hostBase in candBase
                ) {
                    return matched
                }
            }
        }
        return localSongs
            .mapNotNull { candidate ->
                scoreCandidate(
                    hostSong = hostSong,
                    candidate = candidate,
                    isLoggedInSource = true,
                    relaxedForManualQuery = false,
                    activeActualSource = null,
                    activeActualPluginId = null,
                    activeActualRemoteId = null,
                )?.takeIf { it.score >= AUTO_FALLBACK_MIN_SCORE }
            }
            .maxByOrNull { it.score }
            ?.candidateSong
    }

    private suspend fun searchLocalCandidates(hostSong: Song, customQuery: String?): List<Song> {
        if (!musicRepository.canReadSongs) return emptyList()
        val localSongs = try {
            musicRepository.loadSongsForPlayback()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        if (localSongs.isEmpty()) return emptyList()
        val queryNorm = AmllTtmlLyricsSource.normalizeForMatch(customQuery ?: AmllTtmlLyricsSource.stripTitleNoise(hostSong.title))
        if (queryNorm.isBlank()) return emptyList()
        return localSongs.filter { song ->
            val titleNorm = AmllTtmlLyricsSource.normalizeForMatch(song.title)
            val artistNorm = AmllTtmlLyricsSource.normalizeForMatch(song.artist)
            queryNorm in titleNorm || titleNorm in queryNorm ||
                (customQuery != null && queryNorm in (titleNorm + artistNorm))
        }.take(6)
    }

    companion object {
        internal const val AUTO_FALLBACK_MIN_SCORE = 0.88f
        internal const val MANUAL_MIN_SCORE = 0.35f
        private const val SEARCH_TIMEOUT_MS = 4_200L
        private const val RESOLVE_TIMEOUT_MS = 5_500L
        private val ARTIST_SPLIT_REGEX = Regex("""\s*(?:/|&|,|、|;|feat\.?|ft\.?|×|x|\|)\s*""", RegexOption.IGNORE_CASE)

        internal fun isPlayableAlternateStream(song: Song): Boolean {
            if (song.isTrial) return false
            if (song.isLocal) return song.id > 0L
            return !song.remoteStreamUrl.isNullOrBlank()
        }

        internal fun scoreCandidate(
            hostSong: Song,
            candidate: Song,
            isLoggedInSource: Boolean,
            relaxedForManualQuery: Boolean = false,
            activeActualSource: MusicSource? = null,
            activeActualPluginId: String? = null,
            activeActualRemoteId: String? = null,
        ): CrossSourceMatchCandidate? {
            val hostTitleRaw = hostSong.title.trim()
            val candTitleRaw = candidate.title.trim()
            if (hostTitleRaw.isBlank() || candTitleRaw.isBlank()) return null

            val hostNorm = AmllTtmlLyricsSource.normalizeForMatch(hostTitleRaw)
            val hostBase = AmllTtmlLyricsSource.normalizeForMatch(AmllTtmlLyricsSource.stripTitleNoise(hostTitleRaw))
            val candNorm = AmllTtmlLyricsSource.normalizeForMatch(candTitleRaw)
            val candBase = AmllTtmlLyricsSource.normalizeForMatch(AmllTtmlLyricsSource.stripTitleNoise(candTitleRaw))
            if (hostNorm.isBlank() || candNorm.isBlank()) return null

            val titleScore = when {
                hostNorm == candNorm -> 1.00f
                hostBase.isNotBlank() && hostBase == candBase -> 0.94f
                hostBase.length >= 2 && candBase.length >= 2 && (candBase in hostBase || hostBase in candBase) -> 0.78f
                else -> bigramDice(bigrams(hostBase.ifBlank { hostNorm }), bigrams(candBase.ifBlank { candNorm })) * 0.85f
            }

            // Version-flag isolation: never auto-match a studio original to a Live / Remix / Instrumental.
            val hostFlags = AmllTtmlLyricsSource.versionFlags("$hostTitleRaw ${hostSong.album}")
            val candFlags = AmllTtmlLyricsSource.versionFlags("$candTitleRaw ${candidate.album}")
            val versionPenalty = if (hostFlags != candFlags) -0.40f else 0f

            // Artist matching
            val hostArtists = splitArtists(hostSong.artist)
            val candArtists = splitArtists(candidate.artist)
            val artistScore = when {
                hostArtists.isEmpty() || candArtists.isEmpty() -> 0f
                hostArtists.any { h -> candArtists.any { c -> h == c || (h.length >= 2 && c.length >= 2 && (h in c || c in h)) } } -> 0.30f
                else -> -0.34f
            }

            // Duration check (restore Qishui full duration when host was truncated by preview)
            val hostDuration = hostSong.platformData[QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY]
                ?.toLongOrNull()?.takeIf { it > 0L }
                ?: hostSong.durationMs.takeIf { it > 0L && (!hostSong.isTrial || it > 90_000L) }
                ?: 0L
            val candDuration = candidate.durationMs
            val diffMs = if (hostDuration > 0L && candDuration > 0L) abs(hostDuration - candDuration) else null
            val durationScore = when {
                diffMs == null -> 0f
                diffMs <= 3_000L -> 0.16f
                diffMs <= 8_000L -> 0.08f
                diffMs <= 16_000L -> -0.04f
                else -> -0.30f
            }

            val total = titleScore + versionPenalty + artistScore + durationScore
            val minThreshold = if (relaxedForManualQuery) 0.10f else MANUAL_MIN_SCORE
            if (total < minThreshold) return null

            val label = when (candidate.source) {
                MusicSource.PLUGIN -> candidate.platformData["pluginName"]?.takeIf(String::isNotBlank)
                    ?: candidate.pluginId?.takeIf(String::isNotBlank)
                    ?: candidate.source.displayName
                else -> candidate.source.displayName
            }
            val isActive = activeActualSource != null &&
                candidate.source == activeActualSource &&
                (activeActualSource != MusicSource.PLUGIN || candidate.pluginId == activeActualPluginId) &&
                if (candidate.isLocal) {
                    val activeLocalId = hostSong.platformData[PLAYBACK_ACTUAL_LOCAL_ID_KEY]
                    activeLocalId != null && activeLocalId == candidate.id.toString()
                } else {
                    activeActualRemoteId == null || candidate.remoteId == activeActualRemoteId
                }

            return CrossSourceMatchCandidate(
                candidateSong = candidate,
                sourceLabel = label,
                score = total,
                isLoggedInSource = isLoggedInSource,
                durationDiffMs = diffMs,
                isCurrentlyActive = isActive,
            )
        }

        private fun splitArtists(raw: String): Set<String> =
            raw.split(ARTIST_SPLIT_REGEX)
                .map(AmllTtmlLyricsSource::normalizeForMatch)
                .filter(String::isNotEmpty)
                .toSet()

        private fun bigrams(s: String): Set<Long> {
            if (s.length < 2) return if (s.isEmpty()) emptySet() else setOf(s[0].code.toLong())
            val out = HashSet<Long>(s.length)
            for (i in 0 until s.length - 1) {
                out.add((s[i].code.toLong() shl 16) or s[i + 1].code.toLong())
            }
            return out
        }

        private fun bigramDice(a: Set<Long>, b: Set<Long>): Float {
            if (a.isEmpty() || b.isEmpty()) return 0f
            var hit = 0
            for (k in a) if (k in b) hit++
            return (2f * hit) / (a.size + b.size)
        }
    }
}
