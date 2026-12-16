package com.songguomusic.app.lyrics.alignment

import androidx.annotation.Keep
import com.songguomusic.app.visual.emily.LyricPcm
import java.io.Closeable

/** Only one analysis worker owns a session. No Media3 player or audio sink is constructed here. */
@Keep
internal object AcousticKernel {
    private val loaded by lazy {
        try {
            System.loadLibrary("songalign")
            true
        } catch (_: LinkageError) { false }
    }
    private external fun create(bytes: ByteArray): Long
    private external fun evaluate(handle: Long, pcm: ShortArray): FloatArray?
    private external fun dispose(handle: Long)

    internal fun open(graph: ByteArray): Session? {
        if (!loaded) return null
        return create(graph).takeIf { it != 0L }?.let { Session(it) }
    }

    class Session internal constructor(private var handle: Long) : Closeable {
        fun predict(recording: LyricPcm, window: AlignmentWindow, current: () -> Boolean): FloatArray? {
            check(handle != 0L)
            if (!current()) return null
            val pcm = recording.read(window.audioStartMs, window.limitMs) ?: return null
            return try {
                if (current()) evaluate(handle, pcm) else null
            } finally {
                pcm.fill(0)
            }
        }

        override fun close() {
            if (handle != 0L) {
                dispose(handle)
                handle = 0L
            }
        }
    }
}
