package com.songguomusic.app.visual.immersive

import android.graphics.Bitmap

/** Screen-local handoff shared by the native ambience and the particle surface. */
internal class StageBackdropMix {
    class Sample(val from: String, val to: String, val bitmap: Bitmap, val progress: Float)
    @Volatile var sample: Sample? = null
}
