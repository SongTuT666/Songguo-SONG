package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing

/** Shared duration tokens for Song's motion language. */
object SongMotionDurations {
    /** Direct manipulation is driven by gesture progress, not a clock. */
    const val DIRECT = 0

    const val MICRO_SHORT = 90
    const val MICRO = 140
    const val MICRO_EMPHASIZED = 180

    const val STANDARD = 240
    const val COLOR = 160
    const val FADE = 120
    const val SURFACE_OPEN = 320
    const val SURFACE_CLOSE = 260
    const val MENU_OPEN = 200
    const val MENU_CLOSE = 160
    const val PANEL_OPEN = 260
    const val PANEL_CLOSE = 200
    const val QUEUE_OPEN = PANEL_OPEN
    const val QUEUE_CLOSE = PANEL_CLOSE

    const val HERO = 320
}

/** Shorter surface travel uses a shorter clock, preserving the same acceleration and landing. */
internal enum class SourceSurfaceKind(val openMillis: Int, val closeMillis: Int) {
    PAGE(SongMotionDurations.SURFACE_OPEN, SongMotionDurations.SURFACE_CLOSE),
    MENU(SongMotionDurations.MENU_OPEN, SongMotionDurations.MENU_CLOSE),
    PANEL(SongMotionDurations.PANEL_OPEN, SongMotionDurations.PANEL_CLOSE),
    QUEUE(SongMotionDurations.QUEUE_OPEN, SongMotionDurations.QUEUE_CLOSE),
}

/** Easing curves shared by duration-based Song animations. */
object SongMotionEasings {
    // Spatial clocks use one critically damped response, including the bounded final landing.
    val SurfaceClose: Easing = ResponseSpringEasing
    /** Opacity/color should blend evenly rather than lag behind a spatial spring's tail. */
    val Optical: Easing = LinearEasing
}
