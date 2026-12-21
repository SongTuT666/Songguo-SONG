package com.songguomusic.app.lyrics.alignment

import android.content.Context
import android.util.Log
import com.songguomusic.app.ai.StemModel
import com.songguomusic.app.ai.StemSignal
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.player.fusion.StemBlocks
import com.songguomusic.app.player.fusion.StemClient
import com.songguomusic.app.visual.emily.DryVocalStemCurveStore
import com.songguomusic.app.visual.emily.SongVocalCurve
import com.songguomusic.app.visual.emily.SongVocalCurveService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Optionally reuses the user's already-installed `:stems` SCNet / HT-Demucs 4-stem model
 * (lane 3 = dry vocals) on up to 3 drum-heavy lyric windows (7.8 s each) to splice crisp
 * percussion-free 50 Hz vocal curves into [DryVocalStemCurveStore].
 *
 * Strictly opt-in via Settings, zero extra APK weight, zero interference with playback audio,
 * and automatically skipped if no stem model is installed or device memory/thermal budget is tight.
 */
internal object DryVocalStemEnhancer {
    private const val TAG = "SongDryVocalAlign"
    internal const val WINDOW_MS = 7_800L
    private const val SOURCE_PCM_RATE = 16_000
    private const val VOCAL_STEM_LANE = 3

    fun isStemModelInstalled(context: Context): Boolean = runCatching {
        val modelFile = StemModel.activeFile(context.noBackupFilesDir)
        modelFile.isFile && modelFile.length() == StemModel.expectedBytes(modelFile)
    }.getOrDefault(false)

    /**
     * Picks up to [maxWindows] non-overlapping 7.8 s lyric windows where mixed-audio vocal confidence
     * is weakest relative to lyric density (typical heavy-drum choruses / bridges).
     */
    fun selectDrumHeavyWindows(
        document: LyricDocument,
        curve: SongVocalCurve,
        maxWindows: Int = 3,
    ): List<Long> {
        if (maxWindows <= 0 || curve.durationMs < WINDOW_MS || document.lines.isEmpty()) return emptyList()
        val sung = document.lines.filter {
            !it.isBackground && it.text.isNotBlank() && !LrcParser.isLyricCreditLine(it.text)
        }
        if (sung.size < 3) return emptyList()

        val maxStart = (curve.durationMs - WINDOW_MS).coerceAtLeast(0L)
        val step = 3_900L
        data class WindowScore(val startMs: Long, val priority: Float)
        val candidates = ArrayList<WindowScore>()
        var wStart = 0L
        while (wStart <= maxStart) {
            val wEnd = wStart + WINDOW_MS
            val linesInWindow = sung.count { it.sungStartMs in wStart until wEnd }
            if (linesInWindow >= 2) {
                // Measure mean mixed-audio rawLevel inside this sung window: low mixed level despite
                // dense sung lyrics signals drum/accompaniment masking where dry stem separation helps most.
                var sumRaw = 0f
                var samples = 0
                var t = wStart
                while (t < wEnd) {
                    sumRaw += curve.rawLevel(t.toDouble())
                    samples++
                    t += 100L
                }
                val meanRaw = if (samples > 0) sumRaw / samples else 1f
                if (meanRaw < 0.58f) {
                    val maskingNeed = (0.62f - meanRaw).coerceAtLeast(0f)
                    val score = linesInWindow * (0.4f + maskingNeed * 2.2f)
                    candidates += WindowScore(wStart, score)
                }
            }
            wStart += step
        }
        if (candidates.isEmpty()) return emptyList()
        candidates.sortByDescending { it.priority }
        val picked = ArrayList<Long>(maxWindows)
        for (c in candidates) {
            if (picked.size >= maxWindows) break
            if (picked.none { kotlin.math.abs(it - c.startMs) < WINDOW_MS }) {
                picked += c.startMs
            }
        }
        return picked.sorted()
    }

    /**
     * Linearly resamples 16 kHz mono 16-bit PCM into a 44.1 kHz stereo interleaved block
     * (`StemBlocks.COUNT = 2 * StemSignal.FRAMES`) accepted directly by [StemClient.split].
     */
    fun upsample16kMonoTo44k1StereoStemBlock(mono16k: ShortArray): FloatArray {
        val out = FloatArray(StemBlocks.COUNT)
        if (mono16k.isEmpty()) return out
        val ratio = SOURCE_PCM_RATE.toDouble() / StemSignal.RATE.toDouble()
        val lastIdx = mono16k.lastIndex
        val invScale = 1f / 32768f
        for (frame in 0 until StemSignal.FRAMES) {
            val srcPos = frame * ratio
            val i0 = srcPos.toInt().coerceIn(0, lastIdx)
            val i1 = (i0 + 1).coerceAtMost(lastIdx)
            val frac = (srcPos - i0).toFloat()
            val s0 = mono16k[i0] * invScale
            val s1 = mono16k[i1] * invScale
            val sample = (s0 + (s1 - s0) * frac).coerceIn(-1f, 1f)
            val dst = frame * 2
            out[dst] = sample
            out[dst + 1] = sample
        }
        return out
    }

    /**
     * Runs bounded background dry-vocal stem enhancement on up to 2 drum-heavy lyric windows
     * using the already-installed SCNet/HT-Demucs model and publishes into [DryVocalStemCurveStore].
     */
    suspend fun enhanceIfEligible(
        context: Context,
        song: Song,
        document: LyricDocument,
        curve: SongVocalCurve,
        vocalCurveService: SongVocalCurveService,
    ) {
        if (!isStemModelInstalled(context)) return
        if (DryVocalStemCurveStore.hasPublished(song.stableKey)) return
        val windows = withContext(Dispatchers.Default) {
            selectDrumHeavyWindows(document, curve, maxWindows = 2)
        }
        if (windows.isEmpty()) return

        try {
            vocalCurveService.withAlignmentAudio(song, curve) { pcm, active, decoder ->
                val jobContext = currentCoroutineContext()
                fun alive() = jobContext.isActive && active()
                if (!alive()) return@withAlignmentAudio
                val maxEnd = windows.maxOf { it + WINDOW_MS }
                decoder?.let { runInterruptible { it.readThrough(maxEnd) } }
                if (!alive()) return@withAlignmentAudio

                val blocks = ArrayList<Pair<Long, FloatArray>>(windows.size)
                for (startMs in windows) {
                    if (!alive()) return@withAlignmentAudio
                    val raw16k = pcm.read(startMs, startMs + WINDOW_MS) ?: continue
                    if (raw16k.size < SOURCE_PCM_RATE * 4) continue
                    blocks += startMs to upsample16kMonoTo44k1StereoStemBlock(raw16k)
                }
                if (blocks.isEmpty() || !alive()) return@withAlignmentAudio

                var published = 0
                StemClient.split(
                    context = context,
                    count = blocks.size,
                    input = { idx -> blocks[idx].second },
                    current = ::alive,
                    onStatus = { _ -> },
                    failed = { msg -> Log.d(TAG, "Dry vocal enhancement skipped: $msg") },
                ) { idx, _, parts ->
                    if (!alive()) return@split false
                    val vocalStem = parts.getOrNull(VOCAL_STEM_LANE) ?: return@split true
                    val dryCurve = SongVocalCurve.fromDryVocalPcm(
                        pcm = vocalStem,
                        sampleRateHz = StemSignal.RATE,
                        stereoInterleaved = true,
                    )
                    if (dryCurve != null) {
                        DryVocalStemCurveStore.publish(song.stableKey, blocks[idx].first, dryCurve)
                        published++
                    }
                    true
                }
                if (published > 0) {
                    Log.i(TAG, "Published $published dry-vocal SCNet window(s) for '${song.title}'")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.d(TAG, "Dry vocal enhancement fallback: ${error.javaClass.simpleName}")
        }
    }
}
