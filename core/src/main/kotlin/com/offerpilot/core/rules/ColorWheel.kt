package com.offerpilot.core.rules

/**
 * User-configurable ratio anchors for the five colour-wheel stops.
 *
 * Each value is the offer ratio (tip-free pay ÷ required pay) at which that colour is "pure":
 *   - [red]    – pure red  (default 0.50 = only 50 % of required pay)
 *   - [yellow] – pure yellow, the "just meets target" point (default 0.75)
 *   - [green]  – pure green (default 1.00 = exactly required pay)
 *   - [blue]   – pure blue / must-take (default 1.25)
 *   - [purple] – pure purple, far above must-take (default 1.50)
 *
 * Between stops the colour blends continuously (orange, lime, teal, violet).
 */
data class ColorWheelStops(
    val red: Double = 0.50,
    val yellow: Double = 0.75,
    val green: Double = 1.00,
    val blue: Double = 1.25,
    val purple: Double = 1.50,
) {
    companion object {
        /**
         * Stops that follow the tier thresholds, so colours and tiers are one set of numbers: each colour is pure exactly
         * where its tier starts (yellow at [EvaluatorSettings.terribleRatio], green at meetsRatio, blue at goodRatio, purple at
         * greatRatio) and blends towards the next colour across the tier. [red] is where pure red ends, below yellow.
         */
        fun forTiers(settings: EvaluatorSettings, red: Double) = ColorWheelStops(
            red = red.coerceIn(0.0, settings.terribleRatio.coerceAtLeast(0.0)),
            yellow = settings.terribleRatio,
            green = settings.meetsRatio,
            blue = settings.goodRatio,
            purple = settings.greatRatio,
        )
    }
}

/**
 * Colour-wheel mode: instead of one fixed colour per tier, the colour moves continuously with the ratio
 * (tip-free pay ÷ the driver's own required pay), so "how far above or below my own standard" is visible at a glance.
 *
 * The result is a position on the scale red (0) → yellow (1) → green (2) → blue (3) → purple (4). Each pure colour
 * sits at the ratio defined in [ColorWheelStops]. In between the colours mix (orange, lime, teal, violet).
 */
object ColorWheel {

    fun position(ratio: Double?, stops: ColorWheelStops): Double? {
        val r = ratio?.takeIf { it.isFinite() } ?: return null
        // Ensure the five anchors are in ascending order (clamp each to be at least its predecessor).
        val s0 = stops.red
        val s1 = stops.yellow.coerceAtLeast(s0)
        val s2 = stops.green.coerceAtLeast(s1)
        val s3 = stops.blue.coerceAtLeast(s2)
        val s4 = stops.purple.coerceAtLeast(s3)

        fun part(from: Double, to: Double) =
            if (to - from < 1e-9) 1.0 else ((r - from) / (to - from)).coerceIn(0.0, 1.0)

        return when {
            r < s1 -> part(s0, s1)           // 0..1  red → yellow
            r < s2 -> 1.0 + part(s1, s2)     // 1..2  yellow → green
            r < s3 -> 2.0 + part(s2, s3)     // 2..3  green → blue
            else   -> 3.0 + part(s3, s4)     // 3..4  blue → purple
        }
    }

    // ---------------------------------------------------------------------------
    // Legacy overload kept for existing call sites that pass goodRatio/greatRatio.
    // Internally maps to the new ColorWheelStops with the original defaults.
    // ---------------------------------------------------------------------------
    @Deprecated(
        "Pass a ColorWheelStops instead",
        ReplaceWith("position(ratio, ColorWheelStops(red = RED_RATIO, yellow = 1.0, green = goodRatio, blue = greatRatio, purple = greatRatio + PURPLE_ABOVE_GREAT))")
    )
    fun position(ratio: Double?, goodRatio: Double, greatRatio: Double): Double? {
        val stops = ColorWheelStops(
            red = RED_RATIO,
            yellow = 1.0,
            green = goodRatio.coerceAtLeast(1.0),
            blue = greatRatio.coerceAtLeast(goodRatio),
            purple = greatRatio.coerceAtLeast(goodRatio) + PURPLE_ABOVE_GREAT,
        )
        return position(ratio, stops)
    }

    const val RED_RATIO = 0.5
    const val PURPLE_ABOVE_GREAT = 0.5
}
