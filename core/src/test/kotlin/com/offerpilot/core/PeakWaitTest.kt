package com.offerpilot.core

import com.offerpilot.core.model.DeliveryOffer
import com.offerpilot.core.model.OfferSource
import com.offerpilot.core.rules.EvaluatorSettings
import com.offerpilot.core.rules.OfferEvaluator
import com.offerpilot.core.stats.OfferRecord
import com.offerpilot.core.stats.OfferStats
import java.util.Calendar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PeakWaitTest {
    private fun offer(t: Long = 0L) = DeliveryOffer(offerId = "p", estimatedPayout = 10.0, distanceKm = 5.0, durationMinutes = 20.0,
        timestamp = t, source = OfferSource.MOCK, confidence = 1f)

    private fun minutesAt(hour: Double, s: EvaluatorSettings = EvaluatorSettings()) =
        OfferEvaluator(s) { hour }.withExtraTime(offer()).durationMinutes

    @Test
    fun default_peak_is_5_to_7_pm_with_half_again_the_wait() {
        assertEquals(22.0, minutesAt(16.99))
        assertEquals(23.0, minutesAt(17.0))
        assertEquals(23.0, minutesAt(18.99))
        assertEquals(22.0, minutesAt(19.0))
    }

    @Test
    fun switch_off_empty_range_and_no_wait() {
        assertEquals(22.0, minutesAt(18.0, EvaluatorSettings(peakWaitEnabled = false)))
        assertEquals(22.0, minutesAt(18.0, EvaluatorSettings(peakStartHour = 18.0, peakEndHour = 18.0)))
        assertEquals(20.0, minutesAt(18.0, EvaluatorSettings(pickupWaitMinutes = 0.0)))
    }

    @Test
    fun range_may_run_past_midnight() {
        val s = EvaluatorSettings(peakStartHour = 22.5, peakEndHour = 1.0)
        assertEquals(22.0, minutesAt(22.0, s))
        assertEquals(23.0, minutesAt(22.5, s))
        assertEquals(23.0, minutesAt(0.5, s))
        assertEquals(22.0, minutesAt(1.0, s))
    }

    @Test
    fun history_uses_each_records_own_local_time() {
        fun at(hour: Int) = Calendar.getInstance().apply { set(2026, 11, 15, hour, 30, 0) }.timeInMillis
        val s = OfferStats.compute(listOf(OfferRecord(at(12), 10.0, 5.0, 20.0), OfferRecord(at(18), 10.0, 5.0, 20.0)), EvaluatorSettings()) { 0 }
        assertEquals(2, s.judged.size)
        assertTrue(s.judged[1].netHourly < s.judged[0].netHourly)
    }
}
