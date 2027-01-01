package com.offerpilot.core

import com.offerpilot.core.tracking.BehaviorLog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BehaviorLogTest {
    private val b = BehaviorLog()
    private val waiting = listOf("ARGYLE", "Finding trips")
    private val direct = listOf("Delivery", "Exclusive", "CA$4", "Accept")

    /** The order seen in the device record of 2027-01-01. */
    @Test fun manual_offline_after_a_card() {
        b.onScreen(waiting, 0)
        b.onOffer("9.58/11.2/41", listOf("Delivery (2)", "CA$9.58", "I'm interested"), 1_000)
        b.onOffer("9.58/11.2/41", listOf("Delivery (2)", "CA$9.58", "I'm interested"), 2_000)
        val sheet = b.onScreen(listOf("Waybill", "GO OFFLINE"), 3_000)
        assertTrue(sheet.single().startsWith("NOT TAKEN")); assertEquals(0, b.directStreak); assertEquals(1, b.allStreak)
        val off = b.onScreen(listOf("You're offline", "Waybill"), 4_000)
        assertTrue(off.single().startsWith("OFFLINE manual notTakenInARow: direct=0 all=1"), off.toString())
        assertTrue(b.onScreen(listOf("You're offline"), 5_000).isEmpty())
        assertEquals(listOf("ONLINE after 4s offline"), b.onScreen(listOf("You're online"), 8_000))
    }

    @Test fun offline_without_a_manual_step_after_three_direct_cards() {
        b.onScreen(waiting, 0)
        for (i in 1..3) {
            b.onOffer("4/5/1$i", direct, i * 30_000L)
            if (i < 3) b.onScreen(waiting, i * 30_000L + 9_000)
        }
        val out = b.onScreen(listOf("You’re offline"), 100_000)
        assertEquals(2, out.size)
        assertTrue(out[1].startsWith("OFFLINE auto? notTakenInARow: direct=3 all=3"), out.toString())
        assertEquals(0, b.directStreak)
    }

    @Test fun a_trip_resets_the_count_and_one_bad_read_does_not_end_a_card() {
        b.onOffer("4/5/16", direct, 0); b.onScreen(waiting, 2_000)
        assertEquals(1, b.directStreak)
        b.onOffer("8/5/16", direct, 10_000)
        assertTrue(b.onScreen(listOf("?"), 11_000).isEmpty())
        assertTrue(b.onOffer("18/5/16", direct, 12_000).isEmpty())
        b.onScreen(listOf("Pick up"), 13_000)
        assertTrue(b.onScreen(listOf("Pick up"), 14_000).single().startsWith("CARD GONE after 2s"))
        b.onScreen(waiting, 900_000)
        assertEquals(0, b.directStreak)
    }
}
