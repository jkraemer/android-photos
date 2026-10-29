package net.jkraemer.photos.core

/**
 * How visible scrolling text is near controls fixed at the top of the screen:
 * opaque until its top comes within [fadeDistance] of [controlsBottom], then
 * fading linearly, gone once it reaches them, so it never runs under them.
 */
fun alphaUnderControls(textTop: Float, controlsBottom: Float, fadeDistance: Float): Float =
    ((textTop - controlsBottom) / fadeDistance).coerceIn(0f, 1f)
