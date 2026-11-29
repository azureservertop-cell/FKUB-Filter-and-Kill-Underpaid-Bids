package com.offerpilot.core.tracking

import com.offerpilot.core.model.DeliveryOffer
import com.offerpilot.core.parser.AdapterResult
import kotlin.math.roundToLong

/**
 * Offer lifecycle tracking: dedupe, settle time for incomplete offers, invalidate as soon as it disappears (PRD 4.3 / 4.4).
 *
 * Pure logic, no threads or timers: the caller calls [onFrame] for every screen frame it reads;
 * on [TrackerEvent.PendingIncomplete] it should read another frame after [settleMs].
 */
class OfferTracker(
    /** The same offer isn't announced twice within this window. */
    private val dedupWindowMs: Long = 20_000,
    /** How long to wait for missing fields before reporting "incomplete". */
    val settleMs: Long = 700,
) {
    private var current: DeliveryOffer? = null
    private var currentKey: String? = null
    private var incompleteSince: Long? = null
    private val recentlyAnnounced = LinkedHashMap<String, Long>()

    val activeOffer: DeliveryOffer? get() = current

    fun onFrame(result: AdapterResult, now: Long): TrackerEvent {
        prune(now)
        when (result) {
            // An offer list (Trip Radar) is not a popup offer: the popup tracker treats it as "no popup".
            is AdapterResult.NoOffer, is AdapterResult.OfferList -> {
                incompleteSince = null
                val prev = current ?: return TrackerEvent.Idle
                current = null
                currentKey = null
                return TrackerEvent.OfferGone(prev)
            }
            is AdapterResult.Offer -> {
                val offer = steady(result.offer)
                val key = dedupKey(offer)
                if (!result.complete) {
                    // While a complete offer is shown, an occasional incomplete frame doesn't change the verdict
                    if (current != null && currentKey != null && !currentKey!!.contains("?")) return TrackerEvent.Unchanged
                    val since = incompleteSince ?: now.also { incompleteSince = it }
                    if (now - since < settleMs) return TrackerEvent.PendingIncomplete
                }
                incompleteSince = if (result.complete) null else incompleteSince
                if (key == currentKey) {
                    // Same numbers, but this read also caught the drop-off city: show it
                    val cur = current
                    if (cur != null && cur.dropoffCity == null && offer.dropoffCity != null) {
                        current = offer
                        return TrackerEvent.NewOffer(offer, replaced = cur, suppressAnnouncement = true)
                    }
                    return TrackerEvent.Unchanged
                }
                val replaced = current
                current = offer
                currentKey = key
                val announcedAt = recentlyAnnounced[key]
                val duplicate = announcedAt != null && now - announcedAt < dedupWindowMs
                recentlyAnnounced[key] = now
                return TrackerEvent.NewOffer(offer, replaced = replaced, suppressAnnouncement = duplicate)
            }
        }
    }

    /**
     * One card read twice can come out differently when OCR drops part of a line ("1 hr 10 min" read as "10 min").
     * Uber doesn't change a card's time while it is shown, so for the same price and distance keep the longer time
     * (the dropped part only ever makes it shorter) and any city already read, instead of flipping between results.
     */
    private fun steady(read: DeliveryOffer): DeliveryOffer {
        val o = steadyPrice(read)
        val cur = current ?: return o
        if (cur.estimatedPayout == null || cur.distanceKm == null) return o
        if (o.estimatedPayout != cur.estimatedPayout || o.distanceKm != cur.distanceKm) return o
        val longer = listOfNotNull(cur.durationMinutes, o.durationMinutes).maxOrNull()
        return o.copy(durationMinutes = longer, dropoffCity = o.dropoffCity ?: cur.dropoffCity,
            shopItems = o.shopItems ?: cur.shopItems, shopUnits = o.shopUnits ?: cur.shopUnits, kind = o.kind ?: cur.kind)
    }

    private var votesFor: String? = null
    private val priceVotes = HashMap<Double, Int>()
    private var lastPrice: Double? = null
    private var priceStreak = 0

    /**
     * OCR sometimes reads one card's price differently from frame to frame ("CA$13.45" as "CA$113.45"), while the trip
     * line stays the same. For the same distance and time, keep the price read most often instead of flipping; a price
     * read [PRICE_STREAK] times in a row also wins, so a new card with the same trip line still gets through.
     */
    private fun steadyPrice(o: DeliveryOffer): DeliveryOffer {
        val price = o.estimatedPayout
        val card = if (o.distanceKm != null && o.durationMinutes != null) "${o.distanceKm}|${o.durationMinutes}" else null
        if (card == null || card != votesFor) {
            priceVotes.clear(); lastPrice = null; priceStreak = 0
            votesFor = card
        }
        if (card == null || price == null) return o
        priceVotes[price] = (priceVotes[price] ?: 0) + 1
        priceStreak = if (price == lastPrice) priceStreak + 1 else 1
        lastPrice = price
        val shown = current?.estimatedPayout ?: return o
        if (current?.distanceKm != o.distanceKm || price == shown) return o
        val wins = priceStreak >= PRICE_STREAK || (priceVotes[price] ?: 0) > (priceVotes[shown] ?: 0)
        return if (wins) o else o.copy(estimatedPayout = shown)
    }

    fun reset() {
        current = null; currentKey = null; incompleteSince = null; recentlyAnnounced.clear()
        votesFor = null; priceVotes.clear(); lastPrice = null; priceStreak = 0
    }

    private fun prune(now: Long) {
        recentlyAnnounced.entries.removeAll { now - it.value > dedupWindowMs }
    }

    companion object {
        private const val PRICE_STREAK = 3

        fun dedupKey(o: DeliveryOffer): String {
            val p = o.estimatedPayout?.let { (it * 100).roundToLong().toString() } ?: "?"
            val k = o.distanceKm?.let { (it * 10).roundToLong().toString() } ?: "?"
            val m = o.durationMinutes?.roundToLong()?.toString() ?: "?"
            return "$p|$k|$m"
        }
    }
}

sealed interface TrackerEvent {
    data object Idle : TrackerEvent
    data object Unchanged : TrackerEvent
    /** Offer fields incomplete, waiting for them; the caller should read again after settleMs. */
    data object PendingIncomplete : TrackerEvent
    /** New offer (or its content changed). With suppressAnnouncement=true only the overlay is refreshed, no speech. */
    data class NewOffer(
        val offer: DeliveryOffer,
        val replaced: DeliveryOffer?,
        val suppressAnnouncement: Boolean,
    ) : TrackerEvent
    /** Offer popup gone: the verdict must be withdrawn immediately. */
    data class OfferGone(val offer: DeliveryOffer) : TrackerEvent
}
