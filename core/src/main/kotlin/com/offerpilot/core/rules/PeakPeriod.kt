package com.offerpilot.core.rules

/**
 * A daily period with slower food, in local time of day in hours (17.5 = 5:30 pm); start included, end not.
 * A start after the end runs past midnight. Equal start and end = never.
 */
data class PeakPeriod(val startHour: Double = 17.0, val endHour: Double = 19.0, val multiplier: Double = 1.5) {
    operator fun contains(hour: Double): Boolean = when {
        startHour == endHour -> false
        startHour < endHour -> hour >= startHour && hour < endHour
        else -> hour >= startHour || hour < endHour
    }

    companion object {
        /** Few staff and long drive-through lines at night. */
        val NIGHT = PeakPeriod(0.0, 8.0, 2.0)

        /** For storage: "17.0,19.0,1.5;23.0,5.0,2.0"; an empty text is an empty list. */
        fun format(periods: List<PeakPeriod>): String = periods.joinToString(";") { "${it.startHour},${it.endHour},${it.multiplier}" }

        /** Entries that can't be read are left out. */
        fun parse(text: String): List<PeakPeriod> = text.split(';').mapNotNull { part ->
            val v = part.split(',').map { it.trim().toDoubleOrNull() ?: return@mapNotNull null }
            if (v.size == 3) PeakPeriod(v[0], v[1], v[2]) else null
        }
    }
}
