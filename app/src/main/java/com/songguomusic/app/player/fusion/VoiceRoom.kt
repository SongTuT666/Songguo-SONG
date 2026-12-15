package com.songguomusic.app.player.fusion

/**
 * Short, damped early reflections for a departing lead. Only the separated
 * voice feeds this room. Tap spacing follows the pulse in the 31–120 ms
 * region, without placing an audible echo on the next weak subdivision.
 * Input is 48 kHz, interleaved L/R calls. One instance per printed variant.
 */
internal class VoiceRoom(beatFrames: Int) {
    private val size = (beatFrames/5).coerceIn(3680,5760)
    private val a = intArrayOf(size*41/100,size*47/100)
    private val b = intArrayOf(size*78/100,size*69/100)
    private val rings = Array(2) { FloatArray(size) }
    private val smooth = FloatArray(2)
    private var pos = 0

    fun process(ch: Int, filtered: Float): Float {
        val x = rings[ch]
        val p = pos-a[ch]
        val q = pos-b[ch]
        val early = x[if (p<0) p+size else p]
        val cross = rings[1-ch][if (q<0) q+size else q]
        val tail = x[pos]
        val wet = .49f*early+.31f*cross+.20f*tail
        smooth[ch] += .31f*(wet-smooth[ch])
        x[pos] = filtered+.18f*smooth[ch]
        if (ch==1 && ++pos==size) pos = 0
        return smooth[ch]
    }
}
