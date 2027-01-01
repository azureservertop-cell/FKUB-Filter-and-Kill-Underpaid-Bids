package com.offerpilot.core.rules

/** Evaluation mode. */
enum class RuleMode {
    /**
     * Default: vehicle cost + target net hourly.
     * required pay = km × vehicle cost per km + hours × target net hourly
     * The user only enters fuel consumption, fuel price, maintenance per 100 km and target net hourly.
     */
    NET_HOURLY,

    /** PRD 3.1 simple rule: max(km × min per km, minutes × min per minute). */
    PER_KM_PER_MINUTE,
}

/**
 * User-configurable personal filter rules (PRD 3.1 / 3.4). Not an official Uber pay standard.
 * Units: CAD, km, minutes.
 */
data class EvaluatorSettings(
    val mode: RuleMode = RuleMode.NET_HOURLY,
    /** Target net earnings per hour (after fuel and maintenance). */
    /**
     * Default = Ontario general minimum wage, a public statutory figure: $17.95/h from 2026-10-01 to 2027-09-30
     * (https://www.ontario.ca/minimumwage). It changes every October 1; update [ONTARIO_MINIMUM_WAGE] then.
     * Only a starting point: drivers are asked to set their own target.
     */
    val targetNetHourly: Double = ONTARIO_MINIMUM_WAGE,
    /** Used by the simple rule mode. */
    val minPerKm: Double = 0.80,
    val minPerMinute: Double = 0.50,
    /** Minimum acceptable order amount; 0 means no limit. */
    val minOrderAmount: Double = 0.0,
    /**
     * Share of the shown price that isn't tip. Uber shows a price "including estimated tip" and the tip isn't guaranteed,
     * so only shown price × this share is judged. Default 0.85 (about a 15–18% tip). 1 means no deduction.
     */
    val tipFreeShare: Double = 0.85,
    /** ratio < this value is red (far below target / TERRIBLE). Default 0.8 = under 80% of required pay. */
    val terribleRatio: Double = 0.8,
    /**
     * ratio ≥ this value is green ("meets target"). 1.0 = exactly the required pay, which is what the driver's own
     * standard asks for; the driver may move the green line a little above or below it.
     */
    val meetsRatio: Double = 1.0,
    /** ratio ≥ 1 is green (meets target); ≥ this value is blue (pays well). */
    val goodRatio: Double = 1.2,
    /** ratio ≥ this value is purple (must-take). */
    val greatRatio: Double = 1.5,
    val fuelLitersPer100Km: Double = 10.0,
    val fuelPricePerLiter: Double = 1.36,
    /** Maintenance / wear cost per 100 km (servicing, tires, depreciation, ...). */
    val maintenancePer100Km: Double = 10.0,
    /** No verdict below this confidence. */
    val minConfidence: Float = 0.6f,
    /** Offer data older than this many ms is stale. */
    val maxOfferAgeMs: Long = 30_000,
    /** Alert when the drop-off city differs from the driver's own city (city only; doesn't change the verdict). */
    val outOfTownAlert: Boolean = true,
    /**
     * Count the empty drive back for out-of-town offers: distance and time are multiplied by
     * [returnDistanceMultiplier] (1.5 = the trip plus half of it again for the way back). Off by default.
     */
    val outOfTownReturnTrip: Boolean = false,
    /** Waiting at the restaurant, added to every offer's time (Uber's time doesn't include it). */
    val pickupWaitMinutes: Double = 2.0,
    /** Restaurants are slower at rush hour: between the two times below, [pickupWaitMinutes] is multiplied. */
    val peakWaitEnabled: Boolean = true,
    /** Local time of day in hours (17.5 = 5:30 pm); start included, end not. A start after the end runs past midnight. */
    val peakStartHour: Double = 17.0,
    val peakEndHour: Double = 19.0,
    val peakWaitMultiplier: Double = 1.5,
    /** Shop orders: add item count × [shopMinutesPerItem] minutes of shopping to the trip time. */
    val shopTimeEnabled: Boolean = true,
    val shopMinutesPerItem: Double = 0.5,
    /**
     * Count units instead of items ("22 items (30 units)": 30 instead of 22). Items = different products, each one a
     * separate search in the store, so items is the default; units also counts several of the same product.
     */
    val shopCountUnits: Boolean = false,
    val returnDistanceMultiplier: Double = 1.5,
    /** The driver's cities (comma separated), filled in from the app settings at runtime; not stored here. */
    val homeCities: String = "",
    /** Plausibility limits: anything beyond is treated as bad data. */
    val maxPlausiblePayout: Double = 500.0,
    val maxPlausibleKm: Double = 300.0,
    val maxPlausibleMinutes: Double = 360.0,
    /** An average speed above this (km/h) is treated as bad data. */
    val maxPlausibleSpeedKmh: Double = 130.0,
) {
    val vehicleCostPerKm: Double
        get() = (fuelLitersPer100Km * fuelPricePerLiter + maintenancePer100Km) / 100.0

    /** Whether a local time of day (in hours) falls in the rush hours. Equal start and end = never. */
    fun isPeak(hour: Double): Boolean = when {
        !peakWaitEnabled || peakStartHour == peakEndHour -> false
        peakStartHour < peakEndHour -> hour >= peakStartHour && hour < peakEndHour
        else -> hour >= peakStartHour || hour < peakEndHour
    }

    /** Minutes of waiting for the food at a local time of day (in hours). */
    fun waitMinutesAt(hour: Double): Double = pickupWaitMinutes * (if (isPeak(hour)) peakWaitMultiplier else 1.0)

    /** Target net hourly converted to per minute. */
    val netPerMinute: Double get() = targetNetHourly / 60.0

    /** Minimum pay needed to hit the target for the given km and minutes (current mode's formula, no validation). */
    fun requiredFor(km: Double, minutes: Double): Double = when (mode) {
        RuleMode.NET_HOURLY -> km * vehicleCostPerKm + minutes * netPerMinute
        RuleMode.PER_KM_PER_MINUTE -> kotlin.math.max(km * minPerKm, minutes * minPerMinute)
    }

    /** What Uber must show (tip included) for the tip-free part to reach [ratio] × required pay. */
    fun displayedPriceFor(km: Double, minutes: Double, ratio: Double = 1.0): Double =
        requiredFor(km, minutes) * ratio / tipFreeShare.coerceAtLeast(0.01)
}

/** Ontario general minimum wage in $/h, effective 2026-10-01 (changes every October 1). */
const val ONTARIO_MINIMUM_WAGE = 17.95
