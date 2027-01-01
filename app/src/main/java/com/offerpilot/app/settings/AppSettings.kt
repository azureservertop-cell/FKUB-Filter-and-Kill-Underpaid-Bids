package com.offerpilot.app.settings

import com.offerpilot.core.i18n.Lang
import com.offerpilot.core.model.Verdict
import com.offerpilot.core.rules.EvaluatorSettings

enum class OverlayPosition { TOP, CENTER }

enum class FuelPriceMode { AUTO, MANUAL }

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Fuel price source. In [FuelPriceMode.AUTO] (default) the price is fetched from public regional averages
 * and written into the evaluator's fuel price; in MANUAL the user types it and the app makes no network requests.
 */
data class FuelSettings(
    val mode: FuelPriceMode = FuelPriceMode.AUTO,
    /** City or region to look up, e.g. "London" or "Toronto". */
    val region: String = "London",
    val fetchedAt: Long = 0L,
    val attemptedAt: Long = 0L,
    val fetchedRegion: String = "",
    val period: String = "",
    val sourceRegion: String = "",
    val source: String = "",
    /** Last fetch error, null after a success. */
    val error: String? = null,
)

/**
 * Sound settings for one tier. A null [customPath] uses the built-in sound .
 * Custom files are copied into app-private storage and their path is stored here.
 */
data class TierSound(
    val enabled: Boolean = true,
    val volume: Float = 1.0f,
    val customPath: String? = null,
)

val SOUND_TIERS = listOf(Verdict.GREAT, Verdict.GOOD, Verdict.MIN_WAGE, Verdict.LOSS, Verdict.TERRIBLE)

val DEFAULT_TIER_SOUNDS: Map<Verdict, TierSound> = mapOf(
    Verdict.GREAT to TierSound(),
    Verdict.GOOD to TierSound(),
    Verdict.MIN_WAGE to TierSound(),
    Verdict.LOSS to TierSound(),
    Verdict.TERRIBLE to TierSound(),
)

/** All user settings (persisted locally in DataStore). */
data class AppSettings(
    val evaluator: EvaluatorSettings = EvaluatorSettings(),
    /** App and overlay language. English by default. */
    val language: Lang = Lang.EN,
    /** Light / dark / follow system (default). */
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val fuel: FuelSettings = FuelSettings(),
    /** Master switch: when paused the service stays connected but doesn't recognize or alert. */
    val monitoringEnabled: Boolean = true,
    /** Master switch for tier sounds: purple air horn, blue coin, green none, yellow fart. */
    val soundEnabled: Boolean = true,
    /** Per-tier sound settings (custom file, volume, on/off). */
    val tierSounds: Map<Verdict, TierSound> = DEFAULT_TIER_SOUNDS,
    val vibrationEnabled: Boolean = true,
    val overlayEnabled: Boolean = true,
    /** Screen edge glow (purple / blue / green / yellow). */
    val edgeGlowEnabled: Boolean = true,
    /** Colour-wheel mode: the glow / pill colour mixes continuously between the tier colours by how good the offer is. */
    val colorWheelEnabled: Boolean = false,
    /**
     * Colour-wheel mode only: the ratio at and below which the colour is pure red. The other colours are pure exactly
     * where their tier starts (the tier thresholds), so thresholds and colours are one set of numbers.
     */
    val wheelRedRatio: Double = 0.5,
    /** When nodes don't contain the offer (Uber hides the popup), recognize it via accessibility screenshot + on-device OCR. */
    val ocrEnabled: Boolean = true,
    val overlayPosition: OverlayPosition = OverlayPosition.TOP,
    val overlaySeconds: Int = 8,
    /** Keep the pill and glow until the offer leaves the screen instead of hiding them after [overlaySeconds]. */
    val overlayUntilGone: Boolean = true,
    val debugMode: Boolean = false,
    /** Developer options (Debug tab, snapshots). Hidden until the version number is tapped 7 times. */
    val developerMode: Boolean = false,
    /** The user has read the first-run disclosure and agreed. Nothing is read before that. */
    val consentAccepted: Boolean = false,
    /** The driver has reviewed the car costs and target on the Rules tab (defaults are only examples). */
    val rulesConfirmed: Boolean = false,
    /** In debug mode, automatically save a node snapshot when a likely offer is detected. */
    val autoSnapshot: Boolean = false,
    /** Whether snapshots include a screenshot. Off by default (PRD 10.4: screenshots are not persisted by default). */
    val snapshotScreenshot: Boolean = false,
    /** Save a log entry (read text, OCR lines, why it failed) every time an offer is shown as "Unreadable". Off until the user turns it on. */
    val logUnreadable: Boolean = false,
    /** Debug: log how each offer ended and when the driver went on- or offline (see BehaviorLog). Off until turned on. */
    val behaviorLog: Boolean = false,
    /** Keep price / km / minutes of every recognised offer for the Stats tab. */
    val historyEnabled: Boolean = true,
    /** Your cities for the out-of-town alert, comma or semicolon separated. Blank = the fuel-price city. */
    val homeCities: String = "",
    /** OCR reading area, as % of screen height from the top. Default: the whole screen. */
    val ocrTopPercent: Int = 0,
    val ocrBottomPercent: Int = 100,
    /** Apps to watch, picked by the user from the installed-app list. Empty = nothing is read. */
    val targetPackages: Set<String> = emptySet(),
)
