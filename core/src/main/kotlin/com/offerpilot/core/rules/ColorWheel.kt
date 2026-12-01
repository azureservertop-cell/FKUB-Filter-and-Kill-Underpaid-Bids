package com.offerpilot.core.rules

/**
 * Colour-wheel mode: instead of one fixed colour per tier, the colour moves continuously with the ratio
 * (tip-free pay ÷ the driver's own required pay), so "how far above or below my own standard" is visible at a glance.
 *
 * The result is a position on the scale red (0) → yellow (1) → green (2) → blue (3) → purple (4). Each pure colour
 * sits where its tier starts: yellow at ratio 1, green at [EvaluatorSettings.goodRatio], blue at
 * [EvaluatorSettings.greatRatio]; pure red is half the required pay or less, and pure purple is [PURPLE_ABOVE_GREAT]
 * above the blue threshold (200% with the default 150%). In between the colours mix (orange, lime, teal, violet).
 */
object ColorWheel {
    const val RED_RATIO = 0.5
    const val PURPLE_ABOVE_GREAT = 0.5

    fun position(ratio: Double?, goodRatio: Double, greatRatio: Double): Double? {
        val r = ratio?.takeIf { it.isFinite() } ?: return null
        val good = goodRatio.coerceAtLeast(1.0)
        val great = greatRatio.coerceAtLeast(good)
        fun part(from: Double, to: Double) = if (to - from < 1e-9) 1.0 else ((r - from) / (to - from)).coerceIn(0.0, 1.0)
        return when {
            r < 1.0 -> part(RED_RATIO, 1.0)
            r < good -> 1.0 + part(1.0, good)
            r < great -> 2.0 + part(good, great)
            else -> 3.0 + part(great, great + PURPLE_ABOVE_GREAT)
        }
    }
}
