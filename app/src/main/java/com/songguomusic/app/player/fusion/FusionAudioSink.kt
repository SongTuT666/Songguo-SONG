package com.songguomusic.app.player.fusion

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

/** One port per deck. No reference to a player, Activity, Uri or account. */
internal class FusionPort {
    val offered = AtomicReference<FusionOffer?>()
    val pickup = AtomicReference<DeckPickup?>()
    @Volatile var pickupStatus = "idle"
    @Volatile var outputSafetyMs = 0
    @Volatile var pickupPrint = 0
    @Volatile var pickupSync = 0L
    @Volatile var pickupFrames = 0
    @Volatile var mixing = false
    @Volatile var consumedAheadUs = 0L
    // Media3 measures loading from the audible position. PCM already
    // consumed by the bridge is no longer buffered input for the decoder.
    fun needsSource(bufferedUs: Long): Boolean {
        val ahead = consumedAheadUs
        return mixing && ahead > 0 && bufferedUs < ahead+8_000_000L
    }
    @Volatile var readable = false
    @Volatile var playable = false
    @Volatile var formatNote = ""
    @Volatile var state = "idle"
    @Volatile var renderedMs = 0L
    // Last print accepted by the downstream sink, separate from the offer.
    // Keep the receipt across the join, reset on flush or new entry.
    @Volatile var acceptedPrint = 0
    @Volatile var acceptedFrames = 0
    @Volatile var audibleMs = -1L
    @Volatile var activeTrace: StageTrace? = null
    fun audibleStage(): StageBridge? {
        if (!mixing || state != "rendering") return null
        val trace = activeTrace
        val ms = audibleMs
        return if (ms >= 0 && ms < lengthMs && mixing && activeTrace === trace) StageBridge(trace,ms) else null
    }
    @Volatile var joins = 0
    @Volatile var enteredMs = 0L
    @Volatile var reuse = "none"
    @Volatile var prepareMs = 0L
    @Volatile var readMs = 0L
    @Volatile var parallelWindows = false
    @Volatile var capacity = "na"
    @Volatile var strategy = "none"
    @Volatile var retries = 0
    @Volatile var lastFailure = "none"
    @Volatile var windowMs = 0L
    @Volatile var grid = "none"
    @Volatile var choice = "none"
    @Volatile var exitMs = -1L
    @Volatile var startMs = 0L
    @Volatile var lengthMs = 0L
    @Volatile var cueMs = -1L
    @Volatile var handoffMs = -1L
    @Volatile var pulse: LivePulse? = null
    @Volatile var pulseEndMs = -1L
    @Volatile var dualMs = -1
    @Volatile var layerMs = -1
    fun disarm() { offered.set(null); pickup.set(null); pulse = null }
}

/** Keep normal preload, back buffer, startup and seek policy. In an
 * accelerated tail, refill from the decoder frontier even when the
 * apparent media buffer (which includes consumed packets) looks full. */
@UnstableApi
internal class FusionLoadControl(private val normal: LoadControl, private val port: FusionPort) :
    LoadControl {
    // Kotlin delegation does not forward Java interface defaults. Keep the
    // allocator, track selections and all player lifecycle events together.
    override fun onPrepared(playerId: PlayerId) = normal.onPrepared(playerId)
    override fun onStopped(playerId: PlayerId) = normal.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = normal.onReleased(playerId)
    override fun getAllocator(playerId: PlayerId) = normal.getAllocator(playerId)
    override fun getBackBufferDurationUs(playerId: PlayerId) = normal.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: PlayerId) = normal.retainBackBufferFromKeyframe(playerId)
    override fun onTracksSelected(parameters: LoadControl.Parameters, groups: TrackGroupArray,
                                  selections: Array<out ExoTrackSelection?>) =
        normal.onTracksSelected(parameters,groups,selections)
    override fun shouldContinuePreloading(playerId: PlayerId, timeline: Timeline,
                                         period: MediaSource.MediaPeriodId, bufferedPositionUs: Long) =
        normal.shouldContinuePreloading(playerId,timeline,period,bufferedPositionUs)
    override fun shouldStartPlayback(parameters: LoadControl.Parameters) = normal.shouldStartPlayback(parameters)

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        normal.shouldContinueLoading(parameters) || port.needsSource(parameters.bufferedDurationUs)
}

/**
 * Sits before the spectrum/immersive tap. Only the two overlapped parts are
 * replaced. Native decoders, stream identities, session and AudioTrack remain
 * in place. Media3 can retry a codec buffer; retain our buffer until accepted.
 */
@UnstableApi
internal class FusionAudioSink(sink: AudioSink, private val port: FusionPort) : ForwardingAudioSink(sink) {
    private var streamUs = 0L
    private var debtUs = 0L
    private var originUs = 0L
    private var incomingAdjustmentUs = 0L
    private var inputThroughUs = 0L
    private var route: FusionOffer? = null
    private var sampleOffset = 0
    private var inputRate = 0
    private var inputEncoding = 0
    private var inputChannels = 0
    private var inputBytes = 0
    private var sinkRate = 0
    private var sinkEncoding = 0
    private var sinkChannels = 0
    private var sinkBytes = 0
    private var deferredConfig: AudioSink.AudioSinkConfig? = null
    private var scratch = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var pending = false
    private var pendingUs = 0L
    // Count accepted/generated output in the sink's frame domain. Repeated
    // microsecond rounding shifts the interpolator's phase across codec packets.
    private var bridgeFrames = 0
    private var completed = false
    private var pendingComplete = false
    private var bypassPending = false
    private var bypassUs = 0L
    private lateinit var entry: FusionTimeline.Entry
    // Only a fresh pre-armed B deck may take an intro. B retains its
    // packet count, frame count, clock, padding and original decoder.
    private var intro: DeckPickup? = null
    private var introFirst = -1
    private var introNext = -1
    private var submittedIntro = 0
    private var submittedId = 0
    private var firstPacket = true

    private fun applySinkFormat(f: Format, frameBytes: Int) {
        sinkRate = f.sampleRate
        sinkEncoding = f.pcmEncoding
        sinkChannels = f.channelCount
        sinkBytes = frameBytes
    }

    private fun applyDeferredConfig() {
        val cfg = deferredConfig ?: return
        deferredConfig = null
        val f = cfg.format
        applySinkFormat(f, bytesPerFrame(f))
        super.configure(cfg)
    }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val f = audioSinkConfig.format
        val nextBytes = bytesPerFrame(f)
        inputRate = f.sampleRate
        inputEncoding = f.pcmEncoding
        inputChannels = f.channelCount
        inputBytes = nextBytes
        port.readable = nextBytes > 0
        port.formatNote = when {
            inputChannels > 2 -> "当前输出为 ${inputChannels} 声道"
            !port.readable -> "当前输出格式不支持分轨"
            f.encoderDelay > 0 || f.encoderPadding > 0 -> "解码输出带有首尾裁切标记"
            else -> ""
        }
        port.playable = port.readable && f.encoderDelay <= 0 && f.encoderPadding <= 0
        val formatChanged = sinkRate != 0 &&
            (sinkRate != inputRate || sinkEncoding != inputEncoding || sinkChannels != inputChannels)
        if (route != null && !completed) {
            if (!port.playable) {
                // A decoder may report a different format from the analysis extractor.
                // Never leave a half-finished clock map applied to raw passthrough.
                deferredConfig = null
                port.disarm()
                intro = null
                clearClock()
                super.handleDiscontinuity()
                applySinkFormat(f, nextBytes)
                super.configure(audioSinkConfig)
                return
            }
            if (formatChanged) {
                // Keep downstream AudioTrack running at Track A's format across the bridge so
                // DefaultAudioSink never drains & reopens AudioTrack mid-mix. Resample Track B's
                // 20 ms exit blend & boundary tail into the active sink format, then switch to
                // Track B's native bit-perfect format once dry playback resumes.
                deferredConfig = audioSinkConfig
                return
            }
            deferredConfig = null
            applySinkFormat(f, nextBytes)
            super.configure(audioSinkConfig)
            return
        }
        deferredConfig = null
        if (!port.playable) {
            port.disarm()
            intro = null
            if (route != null || debtUs != 0L) {
                clearClock()
                super.handleDiscontinuity()
            }
        } else if (formatChanged) {
            port.pulse?.reset()
            sampleOffset = 0
            port.disarm()
            intro = null
            if (route != null) {
                // Bridge already finished writing; hold Track B's configure until dry passthrough
                // so the last buffered frames complete smoothly on the current AudioTrack.
                deferredConfig = audioSinkConfig
                return
            }
        }
        applySinkFormat(f, nextBytes)
        super.configure(audioSinkConfig)
    }

    private fun bytesPerFrame(f: Format): Int {
        if (f.sampleMimeType != MimeTypes.AUDIO_RAW || f.channelCount !in 1..2 ||
            f.sampleRate !in 32000..192000) return 0
        return f.channelCount * when (f.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        if (streamUs != outputStreamOffsetUs) port.pulse?.reset()
        streamUs = outputStreamOffsetUs
        // Offers (including cached ones) use Player.duration in milliseconds.
        // Anchor the decoder at B's actual microsecond period offset. Even
        // 0.7 ms of rounding would replay 31 frames of a 44.1 kHz vocal.
        val time = route?.time
        if (time != null && !completed && streamUs != originUs) {
            val diff = streamUs - originUs - time.durationUs
            if (diff in -100_000L..100_000L) incomingAdjustmentUs = diff
        }
        super.setOutputStreamOffsetUs(outputStreamOffsetUs - debtUs)
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val clock = super.getCurrentPositionUs(sourceEnded)
        if (clock == AudioSink.CURRENT_POSITION_NOT_SET) return clock
        val src = clock + debtUs
        val time = route?.time ?: return src
        val played = src-originUs
        val incoming = played >= time.startUs + time.splitUs + entry.shiftUs
        val pos = entry.position(played) + originUs + if (incoming) incomingAdjustmentUs else 0L
        port.audibleMs = entry.audibleMs(played)
        port.consumedAheadUs = (inputThroughUs-pos).coerceIn(0L,36_000_000L)
        if (completed && played >= time.startUs + time.lengthUs + entry.shiftUs) {
            debtUs += entry.saving + incomingAdjustmentUs
            route = null
            port.activeTrace = null
            port.renderedMs = time.lengthUs/1000
            port.joins++
            port.audibleMs = -1L
            port.state = "joined"
            port.consumedAheadUs = 0L
            port.mixing = false
            super.setOutputStreamOffsetUs(streamUs-debtUs)
        }
        return pos
    }

    private fun passthrough(buffer: ByteBuffer, pts: Long, units: Int): Boolean {
        // A partial dry write may outlive the audible join and its clock debt.
        if (!bypassPending) bypassUs = if (pts == C.TIME_UNSET) pts else pts - debtUs
        val done = super.handleBuffer(buffer, bypassUs, units)
        bypassPending = !done
        return done
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (pending) return drain(buffer, encodedAccessUnitCount)
        // Never replace a partially consumed decoder buffer on an AudioSink retry.
        if (bypassPending || inputBytes == 0 || sinkBytes == 0 || presentationTimeUs == C.TIME_UNSET || buffer.remaining() < inputBytes) {
            if (!bypassPending && deferredConfig != null && (route == null || completed)) {
                applyDeferredConfig()
            }
            return passthrough(buffer,presentationTimeUs,encodedAccessUnitCount)
        }
        val frames = buffer.remaining()/inputBytes
        val sizeUs = inputUs(frames)
        if (firstPacket) {
            firstPacket = false
            val prepared = port.pickup.getAndSet(null)
            if (prepared!=null) {
                intro = prepared.takeIf {
                    port.playable && it.rate==inputRate && inputChannels==2 &&
                        abs(presentationTimeUs-streamUs)<=20_000L
                }
                port.pickupStatus = if (intro!=null) "checking" else "format"
            }
        }
        if (intro!=null && route==null) {
            // A cached B -> C offer may be armed while the last packets
            // of B's pickup are still in flight. A future edit must not cut
            // the return ramp, nor should this pickup consume the new offer.
            val next = port.offered.get()
            if (next!=null && presentationTimeUs-streamUs+sizeUs>next.time.startUs) {
                intro=null
                port.pickupStatus="superseded"
            } else if (writePickup(buffer,presentationTimeUs,frames)) {
                return drain(buffer,encodedAccessUnitCount)
            }
        }
        if (route == null) {
            if (deferredConfig != null) applyDeferredConfig()
            // Observe energy only for a live handover. Do this once at first
            // submission, never on retries of a partially consumed buffer.
            port.pulse?.let { pulse ->
                val le = if (buffer.order() == ByteOrder.LITTLE_ENDIAN) buffer
                else buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                var at = le.position() + sampleOffset * inputBytes
                val width = inputBytes / inputChannels
                while (at <= le.limit()-inputBytes) {
                    val l = sampleInput(le,at)
                    val r = if (inputChannels == 2) sampleInput(le,at+width) else l
                    pulse.accept((l+r)*.5f,(l-r)*.5f,inputRate/8)
                    at += 8*inputBytes
                }
                sampleOffset = (at-le.limit())/inputBytes
                port.pulseEndMs = (presentationTimeUs-streamUs+sizeUs)/1000
            }
            val offer = if (port.playable) port.offered.get() else null
            if (offer != null && presentationTimeUs-streamUs + sizeUs > offer.time.startUs &&
                port.offered.compareAndSet(offer,null)) {
                if (offer.time.canEnter(presentationTimeUs - streamUs)) {
                    originUs = streamUs
                    incomingAdjustmentUs = 0L
                    entry = offer.time.Entry(presentationTimeUs - streamUs)
                    bridgeFrames = 0
                    port.acceptedPrint = 0
                    port.acceptedFrames = 0
                    port.outputSafetyMs = offer.outputGain?.correctedMs ?: 0
                    route = offer
                    port.activeTrace = offer.trace
                    completed = false
                    pendingComplete = false
                    port.enteredMs = (entry.bridgeStart - offer.time.startUs) / 1000
                    port.audibleMs = -1L
                    port.renderedMs = port.enteredMs
                    port.mixing = true
                    port.state = "rendering"
                } else port.state = "late"
            }
        }
        val offer = route ?: run {
            if (deferredConfig != null) applyDeferredConfig()
            return passthrough(buffer,presentationTimeUs,encodedAccessUnitCount)
        }
        val t = offer.time
        val fromUs = presentationTimeUs - originUs - incomingAdjustmentUs
        val toUs = fromUs + sizeUs
        val stopUs = t.durationUs + t.resumeUs
        inputThroughUs = originUs + incomingAdjustmentUs + min(toUs,stopUs)
        if (completed || fromUs >= stopUs) {
            completed = true
            if (deferredConfig != null) applyDeferredConfig()
            return passthrough(buffer,presentationTimeUs-entry.saving-incomingAdjustmentUs,encodedAccessUnitCount)
        }
        val head = inputFrame(t.startUs-fromUs).coerceIn(0,frames)
        // Snap the cut and packet PTS to B's sample grid separately. Rounding
        // their difference can change by one frame between packets when the
        // 48 kHz cut falls near a half frame at the actual input rate.
        val untilResumeInput = inputFrame(t.resumeUs) - inputFrame(fromUs - t.durationUs)
        val tailInput = (frames - untilResumeInput).coerceIn(0,frames-head)
        val total = sinkFrame(t.startUs + t.lengthUs - entry.bridgeStart)
        val returning = sinkFrame(t.returnUs)
        val remainingInputAfter = untilResumeInput - frames
        val remainingSinkAfter = if (inputRate == sinkRate) remainingInputAfter
            else (remainingInputAfter.toDouble() * sinkRate / inputRate).roundToInt()
        val endFrame = if (remainingSinkAfter <= returning) {
            total - remainingSinkAfter.coerceAtLeast(0)
        } else min(total - returning, sinkFrame(entry.writeAt(toUs) - entry.bridgeStart))
        val count = (endFrame - bridgeFrames).coerceAtLeast(0)
        val crossFormat = deferredConfig != null
        val headSink = if (crossFormat) 0 else head
        val tailSink = if (tailInput <= 0) 0
            else if (!crossFormat) tailInput
            else (tailInput.toDouble() * sinkRate / inputRate).roundToInt().coerceAtLeast(1)
        val need = (headSink + count + tailSink) * sinkBytes
        if (need == 0) {
            if (untilResumeInput <= frames) completed = true
            buffer.position(buffer.limit())
            return true
        }
        if (scratch.capacity() < need) {
            scratch = ByteBuffer.allocateDirect(max(need,65536)).order(ByteOrder.nativeOrder())
        }
        scratch.clear()
        if (headSink > 0) copy(buffer, buffer.position(), headSink * sinkBytes)
        val samples = offer.samples
        val envelope = offer.outputGain
        val step = 48000.0 / sinkRate
        val inPerSink = inputRate.toDouble() / sinkRate
        val firstSample = (entry.bridgeStart - t.startUs) * .048
        val rampFrames = if (bridgeFrames == 0 && entry.sourceStart > t.startUs && !crossFormat)
            min(sinkFrame(24_000L), min(frames - head, count)) else 0
        val dryInput = if ((rampFrames > 0 || endFrame > total - returning || (crossFormat && tailSink > 0)) &&
            buffer.order() != ByteOrder.LITTLE_ENDIAN) buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN) else buffer
        val totalFrames = samples.size / 2
        val maxBase = totalFrames - 2
        for (i in 0 until count) {
            val at = firstSample + (bridgeFrames + i) * step
            val f = at.toInt().coerceIn(0, maxBase)
            val w = (at - f).toFloat().coerceIn(0f, 1f)
            val gain = envelope?.at(f,w) ?: 1f
            val l = interpolateFusionSample(samples, totalFrames, f, w, channel = 0, level = gain)
            val r = interpolateFusionSample(samples, totalFrames, f, w, channel = 1, level = gain)
            // Both ends ease to the actual decoder waveform. On the return
            // use a bridge-wide index so retries and packet boundaries never
            // restart the envelope. Complementary weights keep unity gain for
            // an already aligned print.
            val left = total - bridgeFrames - i
            val exit = left <= returning && returning > 1
            if (exit || (i < rampFrames && rampFrames > 1)) {
                val fraction = if (exit) (left-1).toDouble()/(returning-1) else i.toDouble()/(rampFrames-1)
                val blend = (.5 - .5 * cos(PI * fraction)).toFloat()
                if (exit && crossFormat) {
                    val srcAt = (untilResumeInput - left * inPerSink).coerceIn(0.0, (frames - 1).toDouble())
                    val dryL = interpolateInputSample(dryInput, frames, srcAt, 0)
                    val dryR = if (inputChannels == 2) interpolateInputSample(dryInput, frames, srcAt, 1) else dryL
                    if (sinkChannels == 1) {
                        val dryM = (dryL + dryR) * .5f
                        putSink(dryM + blend * ((l + r) * .5f - dryM))
                    } else {
                        putSink(dryL + blend * (l - dryL))
                        putSink(dryR + blend * (r - dryR))
                    }
                } else {
                    val source = if (exit) (untilResumeInput - left).coerceIn(0,frames-1) else head+i
                    val pos = buffer.position() + source * inputBytes
                    val dry = sampleInput(dryInput, pos)
                    if (sinkChannels == 1) {
                        val dryM = if (inputChannels == 2) (dry + sampleInput(dryInput, pos + inputBytes / 2)) * .5f else dry
                        putSink(dryM + blend*((l+r)*.5f-dryM))
                    } else {
                        val right = if (inputChannels == 2) sampleInput(dryInput, pos + inputBytes / 2) else dry
                        putSink(dry + blend*(l-dry))
                        putSink(right + blend*(r-right))
                    }
                }
            } else if (sinkChannels==1) putSink((l+r)*.5f) else { putSink(l); putSink(r) }
        }
        if (tailSink > 0) {
            if (!crossFormat) {
                copy(buffer, buffer.limit() - tailInput * inputBytes, tailInput * inputBytes)
            } else {
                val tailStart = frames - tailInput
                for (i in 0 until tailSink) {
                    val srcAt = (tailStart + i * inPerSink).coerceIn(0.0, (frames - 1).toDouble())
                    val dryL = interpolateInputSample(dryInput, frames, srcAt, 0)
                    val dryR = if (inputChannels == 2) interpolateInputSample(dryInput, frames, srcAt, 1) else dryL
                    if (sinkChannels == 1) putSink((dryL + dryR) * .5f)
                    else { putSink(dryL); putSink(dryR) }
                }
            }
        }
        scratch.flip()
        pendingUs = originUs + entry.sourceStart + sinkUs(bridgeFrames - headSink) - debtUs
        pending = true
        pendingComplete = untilResumeInput <= frames
        bridgeFrames += count
        port.renderedMs = (entry.bridgeStart - t.startUs + sinkUs(bridgeFrames))/1000
        return drain(buffer,encodedAccessUnitCount)
    }

    /**
     * Verify a short, non-silent slice against the native decoder before
     * changing a single sample. A stale prefetch, a different master or a
     * shifted decoder must keep its normal overlap. No IO or lookahead here.
     */
    private fun writePickup(buffer: ByteBuffer, pts: Long, frames: Int): Boolean {
        val plan = intro ?: return false
        fun decline(reason: String): Boolean {
            port.pickupStatus = reason
            intro = null
            return false
        }
        val from = inputFrame(pts-streamUs)
        if (frames<=0 || buffer.remaining()!=frames*inputBytes || !port.playable ||
                inputRate!=plan.rate || inputChannels!=2 || deferredConfig!=null || from<0 ||
                (introNext>=0 && abs(from-introNext)>2)) return decline("discontinuity")
        val first = if (introNext>=0) introNext else from
        introNext = first+frames
        val source = if (buffer.order()==ByteOrder.LITTLE_ENDIAN) buffer
            else buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val step = 48000.0/inputRate
        if (introFirst<0) {
            val end=min(frames,1024)
            if ((first+end)*step>=plan.verify.size/2-1) return decline("quiet")
            var a=0.0
            var b=0.0
            var ab=0.0
            val inc=max(1,end/128)
            var count=0
            for (i in 0 until end step inc) {
                val at=(first+i)*step
                val f=at.toInt()
                val u=at-f
                val j=2*f
                for (ch in 0..1) {
                    val m=sampleInput(source,buffer.position()+i*inputBytes+ch*inputBytes/2).toDouble()
                    val n=plan.verify[j+ch]*(1-u)+plan.verify[j+2+ch]*u
                    a+=m*m
                    b+=n*n
                    ab+=m*n
                    count++
                }
            }
            if (max(a,b)<count*.0000025 || count<8) return false
            if (!ab.isFinite() || ab<.85*sqrt(a*b) || a !in .55*b..1.82*b) return decline("mismatch")
            introFirst=first
            port.outputSafetyMs=plan.outputGain?.correctedMs ?: 0
            port.pickupStatus="matched"
        }
        val total=(plan.frames/step).roundToInt()
        val written=min(total-first,frames)
        if (written<=0) return decline("complete")
        val need=buffer.remaining()
        if (scratch.capacity()<need) scratch=ByteBuffer.allocateDirect(max(65536,need)).order(ByteOrder.nativeOrder())
        scratch.clear()
        val ramp=max(2,inputRate/20)
        for (i in 0 until written) {
            val pos = first+i
            val at = pos*step
            val f = at.toInt().coerceIn(0,plan.frames-2)
            val w = (at-f).toFloat().coerceIn(0f,1f)
            val amount=PartScore.ease(min(pos-introFirst,total-1-pos).toDouble()/ramp).toFloat()
            val gain=plan.outputGain?.at(f,w) ?: 1f
            for (ch in 0..1) {
                val wet=interpolateFusionSample(plan.pcm,plan.frames,f,w,ch,gain)
                val value=if (amount==1f) wet else {
                    val dry=sampleInput(source,buffer.position()+i*inputBytes+ch*inputBytes/2)
                    dry+amount*(wet-dry)
                }
                putSink(value.coerceIn(-1f,1f))
            }
        }
        if (frames>written) copy(buffer,buffer.position()+written*inputBytes,(frames-written)*inputBytes)
        scratch.flip()
        pendingUs=pts-debtUs
        pending=true
        submittedIntro=written
        submittedId=plan.print
        if (first+written>=total) intro=null
        return true
    }

    private fun copy(original: ByteBuffer,start: Int,size: Int) {
        val slice = original.duplicate()
        slice.position(start)
        slice.limit(start+size)
        scratch.put(slice)
    }
    private fun inputFrame(us: Long) = (us*inputRate/1e6).roundToInt()
    private fun inputUs(frames: Int) = (frames*1e6/inputRate).roundToLong()
    private fun sinkFrame(us: Long) = (us*sinkRate/1e6).roundToInt()
    private fun sinkUs(frames: Int) = (frames*1e6/sinkRate).roundToLong()
    private fun sampleInput(input: ByteBuffer, pos: Int): Float = when (inputEncoding) {
        C.ENCODING_PCM_16BIT -> input.getShort(pos) / 32768f
        C.ENCODING_PCM_24BIT -> ((input.get(pos).toInt() and 255) or
            ((input.get(pos+1).toInt() and 255) shl 8) or (input.get(pos+2).toInt() shl 16)) / 8388608f
        C.ENCODING_PCM_32BIT -> input.getInt(pos) / 2147483648f
        C.ENCODING_PCM_FLOAT -> input.getFloat(pos)
        else -> 0f
    }

    private fun interpolateInputSample(input: ByteBuffer, frames: Int, at: Double, channel: Int): Float {
        val clamped = at.coerceIn(0.0, (frames - 1).toDouble())
        val base = clamped.toInt()
        val frac = clamped - base
        val width = inputBytes / inputChannels
        val offset = input.position() + channel * width
        if (frac <= 1e-6 || base + 1 >= frames) return sampleInput(input, offset + base * inputBytes)
        if (frac >= 1.0 - 1e-6) return sampleInput(input, offset + (base + 1) * inputBytes)
        // 12-tap Blackman-windowed anti-aliased Sinc interpolation (-58 dB stopband, prevents aliasing on 48k -> 44.1k)
        val ratio = if (inputRate > 0 && sinkRate > 0 && sinkRate < inputRate) {
            (sinkRate.toDouble() / inputRate.toDouble()).coerceIn(0.25, 0.96)
        } else {
            1.0
        }
        var sum = 0.0
        var norm = 0.0
        val radius = 6
        for (tap in (1 - radius)..radius) {
            val idx = (base + tap).coerceIn(0, frames - 1)
            val dist = tap - frac
            val x = dist * ratio
            val sinc = if (kotlin.math.abs(x) < 1e-6) 1.0 else {
                val px = kotlin.math.PI * x
                kotlin.math.sin(px) / px
            }
            val u = dist / radius
            val window = if (kotlin.math.abs(u) >= 1.0) 0.0 else {
                0.42 + 0.5 * kotlin.math.cos(kotlin.math.PI * u) + 0.08 * kotlin.math.cos(2.0 * kotlin.math.PI * u)
            }
            val w = sinc * window
            sum += sampleInput(input, offset + idx * inputBytes) * w
            norm += w
        }
        val out = if (norm > 1e-6) (sum / norm).toFloat() else sampleInput(input, offset + base * inputBytes)
        return out.coerceIn(-1f, 1f)
    }

    private fun putSink(v: Float) {
        val c = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        when (sinkEncoding) {
            C.ENCODING_PCM_16BIT -> scratch.putShort((c*32767f).roundToInt().toShort())
            C.ENCODING_PCM_FLOAT -> scratch.putFloat(c)
            C.ENCODING_PCM_24BIT -> {
                val bits = (c*8388607f).roundToInt()
                scratch.put(bits.toByte()).put((bits shr 8).toByte()).put((bits shr 16).toByte())
            }
            C.ENCODING_PCM_32BIT -> scratch.putInt((c*2147483647.0).roundToInt())
        }
    }

    private fun drain(buffer: ByteBuffer, count: Int): Boolean {
        if (!super.handleBuffer(scratch,pendingUs,count)) return false
        if (submittedIntro>0) {
            port.pickupFrames+=submittedIntro
            port.pickupPrint=submittedId
            port.pickupStatus=if (intro==null) "complete" else "accepted"
            submittedIntro=0
        } else {
            if (bridgeFrames>0) {
                port.acceptedFrames = bridgeFrames
                port.acceptedPrint = route?.printId ?: port.acceptedPrint
            }
            if (pendingComplete) {
                completed = true
                pendingComplete = false
            }
        }
        pending = false
        buffer.position(buffer.limit())
        return true
    }

    private fun clearClock() {
        if (route != null || port.state == "joined") {
            port.state = "flushed"
            port.renderedMs = 0L
        }
        port.pulse?.reset()
        sampleOffset = 0
        intro = null
        introNext = -1
        introFirst = -1
        submittedIntro = 0
        port.pickupFrames = 0
        port.outputSafetyMs = 0
        port.pickupPrint = 0
        port.pickupSync = 0L
        port.pickupStatus = "idle"
        pending = false
        port.acceptedPrint = 0
        port.acceptedFrames = 0
        bypassPending = false
        completed = false
        pendingComplete = false
        route = null
        port.activeTrace = null
        incomingAdjustmentUs = 0L
        inputThroughUs = 0L
        port.consumedAheadUs = 0L
        port.audibleMs = -1L
        port.mixing = false
        debtUs = 0L
        super.setOutputStreamOffsetUs(streamUs)
    }
    override fun flush() {
        clearClock()
        applyDeferredConfig()
        super.flush()
    }
    override fun reset() {
        clearClock()
        deferredConfig = null
        port.disarm()
        port.readable = false
        port.playable = false
        super.reset()
    }
}

/** 12-tap Blackman-windowed Sinc interpolation for 48 kHz -> device rate resampling (-58 dB anti-alias). */
internal fun interpolateFusionSampleRaw(
    samples: FloatArray,
    totalFrames: Int,
    baseFrame: Int,
    frac: Float,
    channel: Int,
    cutoffRatio: Double = 0.91875, // 44.1 / 48 kHz default anti-alias guard
): Float {
    val y1 = samples[2 * baseFrame + channel]
    if (frac <= 1e-6f) return y1
    if (frac >= 1f - 1e-6f && baseFrame + 1 < totalFrames) {
        return samples[2 * (baseFrame + 1) + channel]
    }
    val ratio = cutoffRatio.coerceIn(0.25, 1.0)
    var sum = 0.0
    var norm = 0.0
    val radius = 6
    val fFrac = frac.toDouble()
    for (tap in (1 - radius)..radius) {
        val idx = (baseFrame + tap).coerceIn(0, totalFrames - 1)
        val dist = tap - fFrac
        val x = dist * ratio
        val sinc = if (kotlin.math.abs(x) < 1e-6) 1.0 else {
            val px = kotlin.math.PI * x
            kotlin.math.sin(px) / px
        }
        val u = dist / radius
        val window = if (kotlin.math.abs(u) >= 1.0) 0.0 else {
            0.42 + 0.5 * kotlin.math.cos(kotlin.math.PI * u) + 0.08 * kotlin.math.cos(2.0 * kotlin.math.PI * u)
        }
        val w = sinc * window
        sum += samples[2 * idx + channel] * w
        norm += w
    }
    return if (norm > 1e-6) (sum / norm).toFloat() else y1
}

internal fun interpolateFusionSample(
    samples: FloatArray,
    totalFrames: Int,
    baseFrame: Int,
    frac: Float,
    channel: Int,
    level: Float = 1f,
    cutoffRatio: Double = 0.91875,
): Float = (interpolateFusionSampleRaw(samples, totalFrames, baseFrame, frac, channel, cutoffRatio) * level)
    .coerceIn(-1f, 1f)
