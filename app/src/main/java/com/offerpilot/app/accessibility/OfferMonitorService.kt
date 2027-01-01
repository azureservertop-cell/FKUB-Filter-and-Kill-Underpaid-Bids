package com.offerpilot.app.accessibility

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.offerpilot.app.OfferPilotApp
import com.offerpilot.app.action.NoOpOfferActionHandler
import com.offerpilot.app.action.OfferActionHandler
import com.offerpilot.app.capture.ScreenOcr
import com.offerpilot.app.debug.SnapshotStore
import com.offerpilot.app.feedback.Haptics
import com.offerpilot.app.feedback.SoundPlayer
import com.offerpilot.app.overlay.OverlayController
import com.offerpilot.app.settings.AppSettings
import com.offerpilot.app.fuel.FuelPriceUpdater
import com.offerpilot.core.OfferPipeline
import com.offerpilot.core.PipelineOutput
import com.offerpilot.core.format.OfferMessages
import com.offerpilot.core.model.DeliveryOffer
import com.offerpilot.core.model.EvaluationResult
import com.offerpilot.core.model.OfferSource
import com.offerpilot.core.model.ParseIssue
import com.offerpilot.core.model.ScreenText
import com.offerpilot.core.parser.DropoffCity
import com.offerpilot.core.stats.OfferRecord
import com.offerpilot.app.history.OfferHistory
import com.offerpilot.core.parser.AdapterResult
import com.offerpilot.core.parser.UberAdapterConfig
import com.offerpilot.core.parser.UberDriverAdapter
import com.offerpilot.core.rules.OfferEvaluator
import com.offerpilot.core.tracking.OfferTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * Offer monitoring service (PRD 2.2 / 4.4).
 *
 * Window events → throttled read of the target app's text → OfferPipeline (adapter + dedupe + evaluation)
 * → overlay / sound / vibration. Recognition, evaluation, display and actions are decoupled; the action module is a no-op.
 *
 * Performance: events are throttled to at most one read per [READ_INTERVAL_MS]; nodes are read on a worker thread
 * with a node cap; every exception is swallowed and degrades to "no offer", never affecting Uber Driver.
 */
class OfferMonitorService : AccessibilityService() {

    companion object {
        private const val TAG = "OfferMonitor"
        private const val READ_INTERVAL_MS = 150L
        private const val MAX_AUTO_SNAPSHOTS = 30
        /** Continuous capture: minimum gap between two snapshots, and the per-session limit. */
        private const val RECORD_MIN_INTERVAL_MS = 1000L
        private const val RECORD_SCREENSHOT_DELAY_MS = 350L
        /** Minimum gap between two OCR screenshots (the system also rate-limits takeScreenshot). */
        private const val OCR_MIN_INTERVAL_MS = 800L
        /** How long to keep looking for the watched app after it was last seen. */
        private const val KEEP_LOOKING_MS = 30 * 60_000L
        /** A screenshot or recognition that takes longer than this is given up. */
        private const val OCR_TIMEOUT_MS = 6_000L
        /** About the last five to ten minutes. */
        private const val RECENT_TRACE_LINES = 600
        /** Wait after a scroll before reading the list again. */
        private const val LIST_SETTLE_MS = 300L
        /** How often an offer list on screen is re-read so badges stay in place. */
        private const val LIST_REFRESH_MS = 1_000L
        private const val OPAQUE_MAX_MISSES = 3
        /** OCR interval for an Uber window that has repeatedly shown no offer. */
        private const val OCR_IDLE_INTERVAL_MS = 2_000L
        /** Longest a verdict stays up when it is kept until the offer disappears. */
        private const val OVERLAY_MAX_SECONDS = 60
        /** Same as [OCR_IDLE_INTERVAL_MS], for unreadable windows of unknown apps: read them rarely. */
        private const val OCR_FOREIGN_IDLE_INTERVAL_MS = 15_000L
        const val RECORD_MAX_COUNT = 1000

        private var instanceRef = WeakReference<OfferMonitorService>(null)
        val instance: OfferMonitorService? get() = instanceRef.get()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var worker: HandlerThread
    private lateinit var workHandler: Handler
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var settings = AppSettings()
    private lateinit var reader: NodeReader
    private lateinit var overlay: OverlayController
    private lateinit var haptics: Haptics
    private lateinit var sounds: SoundPlayer
    private lateinit var snapshots: SnapshotStore
    private lateinit var ocr: ScreenOcr
    private val actionHandler: OfferActionHandler = NoOpOfferActionHandler

    // Worker thread only
    private var adapter = UberDriverAdapter()
    private var evaluator = OfferEvaluator()
    private var pipeline = OfferPipeline(adapter, evaluator)
    /** When the target app last scrolled; list badges read before this are stale. */
    @Volatile private var lastScrollAt = 0L
    private var readScheduled = false
    private var lastAutoSnapshotKey: String? = null
    private var buttonCallback: AccessibilityButtonController.AccessibilityButtonCallback? = null

    // Continuous capture session (worker thread only)
    private var recordDir: java.io.File? = null
    private var recordCount = 0
    private var recordLastHash = 0
    private var recordLastAt = 0L
    private var recordStartedAt = 0L

    private val readRunnable = Runnable { readScheduled = false; processFrame() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        worker = HandlerThread("offer-monitor").apply { start() }
        workHandler = Handler(worker.looper)
        reader = NodeReader(this)
        overlay = OverlayController(this)
        haptics = Haptics(this)
        sounds = SoundPlayer(this)
        snapshots = SnapshotStore(this)
        ocr = ScreenOcr(this) { r -> workHandler.post(r) }
        MonitorState.update { it.copy(serviceConnected = true) }
        connectedAt = System.currentTimeMillis()
        trace("service connected")

        val repo = (application as OfferPilotApp).settings
        // Auto fuel price: check hourly; the updater itself refreshes at most every 12 h.
        scope.launch {
            while (true) {
                runCatching { FuelPriceUpdater.refreshIfDue(repo) }
                kotlinx.coroutines.delay(60 * 60 * 1000L)
            }
        }
        scope.launch {
            repo.settings.collect { s ->
                val old = settings
                settings = s
                if (::sounds.isInitialized) sounds.prepare(s.tierSounds)
                workHandler.post { rebuildPipeline(s) }
                if (old.debugMode != s.debugMode || buttonCallback == null) updateAccessibilityButton(s.debugMode)
                if (old.behaviorLog != s.behaviorLog) watchTaps(s.behaviorLog)
                if (!s.monitoringEnabled) clearOutputs()
            }
        }
    }

    /** Taps in the watched app are only reported to us while the behaviour log is on. */
    private fun watchTaps(on: Boolean) {
        workHandler.post { behaviorLog = com.offerpilot.core.tracking.BehaviorLog(); if (on) behavior { listOf("LOG STARTED") } }
        val info = serviceInfo ?: return
        info.eventTypes = if (on) info.eventTypes or AccessibilityEvent.TYPE_VIEW_CLICKED
        else info.eventTypes and AccessibilityEvent.TYPE_VIEW_CLICKED.inv()
        serviceInfo = info
    }

    private var behaviorLog = com.offerpilot.core.tracking.BehaviorLog()

    /** Worker thread. Debug only: what happened to each offer, and on- / offline changes. */
    private fun behavior(f: com.offerpilot.core.tracking.BehaviorLog.() -> List<String>) {
        if (!settings.behaviorLog) return
        runCatching { behaviorLog.f().forEach { snapshots.appendBehavior(it) } }.onFailure { Log.w(TAG, "behaviour log failed", it) }
    }

    private fun rebuildPipeline(s: AppSettings) {
        adapter = UberDriverAdapter(UberAdapterConfig(targetPackages = s.targetPackages))
        evaluator = OfferEvaluator(s.evaluator.copy(homeCities = s.homeCities.ifBlank { s.fuel.region }))
        pipeline = OfferPipeline(adapter, evaluator, OfferTracker())
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        eventsSeen++
        lastEventAt = System.currentTimeMillis()
        if (event.packageName?.toString() in settings.targetPackages) { targetEventsSeen++; lastTargetEventAt = lastEventAt }
        if (!(settings.monitoringEnabled || recording)) return
        if (settings.targetPackages.isEmpty() || !settings.consentAccepted) return // no app picked or no consent yet: read nothing
        if (!::workHandler.isInitialized) return
        // Events from other apps are only used to notice that the user left Uber; their content is never read.
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            if (event.packageName?.toString() !in settings.targetPackages) return
            // The list is moving: drop the per-card badges now and read again once it settles.
            lastScrollAt = SystemClock.elapsedRealtime()
            if (::overlay.isInitialized) overlay.hideCards()
            scheduleRead(LIST_SETTLE_MS)
            return
        }
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            // Only delivered while the behaviour log is on. Kept: short button labels of the watched app, without digits.
            if (settings.behaviorLog && event.packageName?.toString() in settings.targetPackages) {
                val label = (event.text.joinToString(" ").ifBlank { event.contentDescription?.toString().orEmpty() }).trim()
                val shown = if (label.length in 1..25 && label.none { it.isDigit() }) label else "(other)"
                workHandler.post { behavior { listOf(onTap(shown, System.currentTimeMillis())) } }
            }
            return
        }
        val relevant = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                // A window appeared or changed (e.g. a "Match" card sliding up over Uber's map): forget the "no offer here"
                // back-off so the next OCR runs right away instead of after the idle interval.
                if (event.packageName?.toString() in settings.targetPackages) workHandler.post { opaqueMisses.clear() }
                true
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> event.packageName?.toString() in settings.targetPackages
            else -> false
        }
        if (!relevant) return
        // A window change is looked at right away. Plain content changes (the map redraws all the time) don't cut a back-off
        // short below the idle interval, to save battery.
        val backingOff = event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && inBackOff
        scheduleRead(if (backingOff) OCR_IDLE_INTERVAL_MS else READ_INTERVAL_MS)
    }

    // Counters for the "last few minutes" report: whether events reach the service at all. No content.
    @Volatile private var connectedAt = 0L
    @Volatile private var eventsSeen = 0L
    @Volatile private var targetEventsSeen = 0L
    @Volatile private var lastEventAt = 0L
    @Volatile private var lastTargetEventAt = 0L

    /** When a window of the watched app was last seen. */
    private var targetSeenAt = 0L
    private var lastNullWindows = ""
    private var nullFrames = 0

    private var readDueAt = 0L
    /** The pending read was scheduled by the OCR back-off. */
    @Volatile private var inBackOff = false

    /**
     * One read is pending at a time and the earliest request wins. (It used to be the first request: a read scheduled by
     * the back-off, up to [OCR_FOREIGN_IDLE_INTERVAL_MS] away, swallowed every window event in between, so an offer that
     * appeared meanwhile was not looked at.)
     */
    private fun scheduleRead(delayMs: Long) {
        workHandler.post {
            val due = SystemClock.uptimeMillis() + delayMs
            if (readScheduled && readDueAt <= due) return@post
            workHandler.removeCallbacks(readRunnable)
            readScheduled = true
            readDueAt = due
            workHandler.postAtTime(readRunnable, due)
        }
    }

    /** Worker thread. */
    private fun processFrame() {
        val s = settings
        if (!s.monitoringEnabled && recordDir == null) return
        if (s.targetPackages.isEmpty() || !s.consentAccepted) return
        val now = System.currentTimeMillis()
        inBackOff = false
        try {
            val read = reader.read(s.targetPackages, now)
            MonitorState.update { it.copy(targetInForeground = read != null) }
            // Don't rely on events alone. Record of 2027-01-01: Uber's window was unreadable for one moment, no event followed for
            // 41 s, and an offer shown in that time was never looked at. So look again every 2 s while Uber is in use.
            if (read != null) targetSeenAt = now
            if (now - targetSeenAt < KEEP_LOOKING_MS) scheduleRead(OCR_IDLE_INTERVAL_MS)
            if (recordDir != null && read != null) recordFrame(read, now)
            if (!s.monitoringEnabled) return

            if (read == null) {
                frameGeneration++
                offerWindowId = null
                val windows = reader.describeWindows()
                if (windows != lastNullWindows || ++nullFrames % 15 == 0) trace("frame: no window of the watched app, windows=$windows")
                lastNullWindows = windows
                overlay.hideCards()
                handle(pipeline.processResult(AdapterResult.NoOffer, now), s, now)
                return
            }
            val adapted = adapter.extract(read.screen)
            val nodeOfferComplete = (adapted is AdapterResult.Offer && adapted.complete) ||
                (adapted is AdapterResult.OfferList && adapted.cards.any { it.complete })
            val candidate = if (!nodeOfferComplete && s.ocrEnabled) hiddenOfferRegion(read) else null
            trace("frame nodes=${read.screen.nodes.size} windows=${read.windows.size} opaque=${read.opaqueWindows.size} " +
                "adapter=${adapted::class.simpleName} candidate=${candidate?.id} allowed=${candidate?.let { ocrAllowed(it.id) }} inFlight=$ocrInFlight " +
                "list=" + (read.windows.map { "u" to it } + read.opaqueWindows.map { "x" to it }).joinToString(" ") { (k, w) ->
                    "$k${w.id}${if (w.isApplication) "a" else ""}[${w.bounds.toShortString()}]m${opaqueMisses[w.id] ?: 0}" })
            if (candidate != null && !ocrAllowed(candidate.id)) {
                // Still Uber's hidden screen, but OCR'd it recently with no offer: look again when the back-off ends.
                // Don't treat this as a normal frame: that used to drop the OCR in flight, and if Uber sent no further
                // events (it often doesn't while an offer is up), a popup that appeared now was never read.
                val since = SystemClock.elapsedRealtime() - (lastOcrAtFor[candidate.id] ?: 0L)
                inBackOff = true
                scheduleRead((idleInterval(candidate.id) - since).coerceAtLeast(READ_INTERVAL_MS))
                return
            }
            val region = candidate
            if (region == null) {
                frameGeneration++
                MonitorState.update { it.copy(lastAdapterNote = adapter.lastDebug?.note) }
                dispatch(adapted, s, now)
            } else {
                // Nodes are hidden: don't feed an "empty" frame to the tracker (it would think the offer vanished); use OCR instead.
                requestOcr(region, read.screen.packageName)
            }
        } catch (t: Throwable) {
            // Fail safe: any parse/read error is only logged; no verdict is shown and nothing is retried in a loop
            Log.w(TAG, "frame failed", t)
            clearOutputs()
        }
    }

    /**
     * Decides whether an offer popup is probably on screen but unreadable via nodes; returns the screen region to OCR, or null.
     * The caller applies the OCR back-off ([ocrAllowed]).
     *
     * Real-device snapshots (Android 15): when Uber shows an offer in the foreground, its whole UI layer disappears from the accessibility tree, leaving only the map.
     * When Uber is in the background it draws its own (non-application) windows on top of other apps.
     */
    private fun hiddenOfferRegion(read: NodeReader.ScreenRead): NodeReader.TargetWindow? {
        val dm = resources.displayMetrics
        // Windows that may hold the card:
        //  - a large window Uber draws over other apps;
        //  - Uber's own screen. Its text may be fully hidden, or a few map / street labels may stay readable while the card
        //    itself is hidden, so readable text is no reason to skip it;
        //  - large unreadable windows: while an Uber window exists (e.g. the floating bubble), possibly the offer card.
        // They take turns, the one read longest ago first. None may be picked every time: a screen that hides its text
        // but shows no offer would keep a card in another window from ever being read.
        foreignWindowIds = read.opaqueWindows.mapTo(HashSet()) { it.id }
        val overlayWindow = read.windows.firstOrNull {
            !it.isApplication && it.bounds.width() >= dm.widthPixels / 2 && it.bounds.height() >= dm.heightPixels / 6
        }
        val candidates = (listOfNotNull(overlayWindow, read.windows.firstOrNull { it.isApplication }) + read.opaqueWindows).distinctBy { it.id }
        // While an offer is shown, stay on its window, or reads of the others would count as "the offer is gone".
        candidates.firstOrNull { it.id == offerWindowId }?.let { return it }
        // Windows allowed now come first; if all are backing off, the one whose wait ends first.
        return candidates.sortedWith(compareBy({ !ocrAllowed(it.id) }, {
            (lastOcrAtFor[it.id] ?: 0L) + if (ocrAllowed(it.id)) 0L else idleInterval(it.id)
        })).firstOrNull()
    }

    /** The window the current offer was read from; null when none. */
    private var offerWindowId: Int? = null

    /** Unreadable window id → number of consecutive OCR passes that found no offer. */
    private val opaqueMisses = HashMap<Int, Int>()
    /** Window id → when it was last OCR'd. */
    private val lastOcrAtFor = HashMap<Int, Long>()

    /**
     * After [OPAQUE_MAX_MISSES] OCR passes on the same Uber window found no offer (e.g. a screen that hides its text but isn't
     * an offer), OCR that window at most every [idleInterval] instead of every [OCR_MIN_INTERVAL_MS].
     */
    private fun ocrAllowed(windowId: Int): Boolean =
        (opaqueMisses[windowId] ?: 0) < OPAQUE_MAX_MISSES ||
            SystemClock.elapsedRealtime() - (lastOcrAtFor[windowId] ?: 0L) >= idleInterval(windowId)

    /** Unreadable windows that may belong to another app (a game, a video): once they showed no offer, look rarely. */
    private var foreignWindowIds: Set<Int> = emptySet()

    private fun idleInterval(windowId: Int): Long =
        if (windowId in foreignWindowIds) OCR_FOREIGN_IDLE_INTERVAL_MS else OCR_IDLE_INTERVAL_MS

    // ---------------- OCR ----------------

    private var ocrInFlight = false
    private var lastOcrAt = 0L
    private var frameGeneration = 0L
    private var ocrNoOfferStreak = 0
    private var lastOcrLines: List<String> = emptyList()
    private var lastOcrLinesAt = 0L

    /** Worker thread. At least [OCR_MIN_INTERVAL_MS] apart, one at a time. */
    private fun requestOcr(window: NodeReader.TargetWindow, pkg: String) {
        if (ocrInFlight) {
            // A screenshot whose answer never comes must not stop recognition for good.
            if (SystemClock.elapsedRealtime() - lastOcrAt < OCR_TIMEOUT_MS) { scheduleRead(OCR_MIN_INTERVAL_MS); return }
            trace("ocr timed out, starting over")
        }
        val wait = OCR_MIN_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastOcrAt)
        if (wait > 0) { scheduleRead(wait); return }
        ocrInFlight = true
        lastOcrAt = SystemClock.elapsedRealtime()
        scheduleRead(OCR_TIMEOUT_MS)
        lastOcrAtFor[window.id] = lastOcrAt
        if (lastOcrAtFor.size > 50) lastOcrAtFor.clear()
        val gen = frameGeneration
        val started = SystemClock.elapsedRealtime()
        val (bandTop, bandBottom) = ocrBand(settings)
        ocr.onProbe = if (recordDir != null) { summary -> trace("probe $summary") } else null
        ocr.onPriceCorrected = { change -> trace("price second opinion: $change") }
        ocr.recognize(window.bounds, window.id, pkg, bandTop, bandBottom) { banded ->
            // The card sits higher than the reading area (e.g. a single Trip Radar card near the top): the trip line was
            // read but the price was cut off. Read the whole window once more instead of giving up.
            val cutOff = banded != null && (bandTop > 0 || bandBottom != Int.MAX_VALUE) && runCatching {
                (adapter.extract(banded) as? AdapterResult.Offer)?.offer?.issues?.contains(ParseIssue.PAYOUT_MISSING) == true
            }.getOrDefault(false)
            if (cutOff) ocr.recognize(window.bounds, window.id, pkg, 0, Int.MAX_VALUE) { full -> onOcr(window, gen, started, full ?: banded) }
            else onOcr(window, gen, started, banded)
        }
    }

    /** Worker thread (ML Kit callback). */
    private fun onOcr(window: NodeReader.TargetWindow, gen: Long, started: Long, screen: ScreenText?) {
        ocrInFlight = false
        val s = settings
        var found = false
        try {
            val adapted = screen?.let { adapter.extract(it) }
            if (adapted != null) {
                found = adapted is AdapterResult.Offer || adapted is AdapterResult.OfferList
                if (found) opaqueMisses.remove(window.id) else opaqueMisses[window.id] = (opaqueMisses[window.id] ?: 0) + 1
                if (opaqueMisses.size > 50) opaqueMisses.clear()
            }
            // A normal node frame arrived while OCR was running (the popup closed) → discard, so no stale verdict is shown
            val stale = gen != frameGeneration
            if (screen == null || adapted == null || stale) {
                trace("ocr window=${window.id} dropped: screenshot=${screen != null} stale=$stale" + if (screen == null) " error=${ocr.lastError}" else "")
            } else if (s.monitoringEnabled) {
                lastOcrLines = screen.nodes.map { it.text }
                lastOcrLinesAt = System.currentTimeMillis()
                MonitorState.update { it.copy(lastAdapterNote = "OCR: " + (adapter.lastDebug?.note ?: "")) }
                // One OCR pass that misses the card (countdown animation, a half-drawn frame) shouldn't make the
                // verdict blink off: while an offer is shown, only the second miss in a row hides it.
                val blip = adapted is AdapterResult.NoOffer && pipeline.tracker.activeOffer != null && ocrNoOfferStreak == 0
                ocrNoOfferStreak = if (adapted is AdapterResult.NoOffer) ocrNoOfferStreak + 1 else 0
                // Foreign windows are left out: only the watched app's own screens tell its state.
                val at = System.currentTimeMillis()
                if (adapted is AdapterResult.Offer && adapted.complete) {
                    val o = adapted.offer
                    behavior { onOffer("${o.estimatedPayout}/${o.distanceKm}km/${o.durationMinutes}min", screen.nodes.map { it.text }, at) }
                } else if (adapted is AdapterResult.NoOffer && window.id !in foreignWindowIds) {
                    behavior { onScreen(screen.nodes.map { it.text }, at) }
                }
                if (found) offerWindowId = window.id else if (ocrNoOfferStreak >= 2) offerWindowId = null
                // The text read is only traced for the watched app's own window or when it is an offer card
                val text = if (found || window.id !in foreignWindowIds) screen.nodes.joinToString(" | ") { it.text } else "(not logged)"
                trace("ocr window=${window.id} lines=${screen.nodes.size} ms=${SystemClock.elapsedRealtime() - started} " +
                    "result=${adapted::class.simpleName} blip=$blip note=${adapter.lastDebug?.note} text=$text")
                when {
                    // The list scrolled while this screenshot was being read: positions are stale, read again instead
                    adapted is AdapterResult.OfferList && lastScrollAt > started -> scheduleRead(LIST_SETTLE_MS)
                    !blip -> dispatch(adapted, s, System.currentTimeMillis())
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ocr handling failed", t)
        }
        // Uber doesn't always emit events while the popup is up: look again so we notice it closing or changing.
        // After a few passes without an offer, look less often, but don't stop: a card can appear without any event.
        scheduleRead(if (found || (opaqueMisses[window.id] ?: 0) < OPAQUE_MAX_MISSES) OCR_MIN_INTERVAL_MS else OCR_IDLE_INTERVAL_MS)
    }

    /** Offer lists get per-card badges; everything else goes through the popup tracker. */
    private fun dispatch(adapted: AdapterResult, s: AppSettings, now: Long) {
        if (adapted is AdapterResult.OfferList) {
            handle(pipeline.processResult(AdapterResult.NoOffer, now), s, now) // no popup on screen
            showList(adapted, s)
        } else {
            overlay.hideCards()
            handle(pipeline.processResult(adapted, now), s, now)
        }
    }

    /** Colour-wheel mode: where this offer sits between red and purple; null when the mode is off. */
    private fun wheelPosition(r: com.offerpilot.core.model.EvaluationResult, s: AppSettings): Double? =
        if (s.colorWheelEnabled) com.offerpilot.core.rules.ColorWheel.position(r.ratio, com.offerpilot.core.rules.ColorWheelStops.forTiers(s.evaluator, s.wheelRedRatio)) else null

    private val listHistoryKeys = LinkedHashSet<String>()

    /**
     * Trip Radar: the driver is browsing several offers, so there is no sound or glow; each complete card gets
     * a small badge with its estimated net hourly next to its price.
     */
    private fun showList(list: AdapterResult.OfferList, s: AppSettings) {
        val badges = list.cards.filter { it.complete }.mapNotNull { c ->
            val r = evaluator.evaluate(c.offer, System.currentTimeMillis())
            if (!r.isConclusive) return@mapNotNull null
            val town = if (!s.evaluator.outOfTownAlert) null
            else DropoffCity.outOfTown(c.offer.dropoffCity, s.homeCities.ifBlank { s.fuel.region })
            recordListHistory(c.offer, s)
            OverlayController.CardBadge(OfferMessages.overlay(c.offer, r, s.language, town), r.verdict, c.anchor.top, c.anchor.bottom, wheelPosition(r, s))
        }
        if (s.overlayEnabled && badges.isNotEmpty()) overlay.showCards(badges) else overlay.hideCards()
        MonitorState.update { it.copy(lastAdapterNote = adapter.lastDebug?.note) }
        // Keep reading while the list is on screen so badges stay in place and new cards get one.
        scheduleRead(LIST_REFRESH_MS)
    }

    private fun recordListHistory(o: DeliveryOffer, s: AppSettings) {
        if (!s.historyEnabled || o.source == OfferSource.MOCK) return
        val price = o.estimatedPayout ?: return
        val km = o.distanceKm ?: return
        val min = o.durationMinutes ?: return
        val key = "$price/$km/$min"
        if (!listHistoryKeys.add(key)) return
        if (listHistoryKeys.size > 100) listHistoryKeys.remove(listHistoryKeys.first())
        val rec = OfferRecord(System.currentTimeMillis(), price, km, min, o.kind, o.shopItems, o.shopUnits)
        workHandler.post { runCatching { OfferHistory.append(this, rec) } }
    }

    private fun handle(output: PipelineOutput, s: AppSettings, now: Long) {
        when (output) {
            is PipelineOutput.Show -> {
                present(output, s)
                maybeAutoSnapshot(s, output)
                Log.d(TAG, "offer ${output.offer.source}: ${output.result.verdict}")
            }
            PipelineOutput.Clear -> clearOutputs()
            is PipelineOutput.RecheckLater -> scheduleRead(output.delayMs)
            PipelineOutput.None -> Unit
        }
    }

    private var lastHistoryKey: String? = null

    /** Stats tab history: one record per announced, judged offer (numbers only). */
    private fun recordHistory(out: PipelineOutput.Show, s: AppSettings) {
        val o = out.offer
        if (!s.historyEnabled || !out.announce || !out.result.isConclusive || o.source == OfferSource.MOCK) return
        val price = o.estimatedPayout ?: return
        val km = o.distanceKm ?: return
        val min = o.durationMinutes ?: return
        val key = "$price/$km/$min"
        if (key == lastHistoryKey) return
        lastHistoryKey = key
        val rec = OfferRecord(System.currentTimeMillis(), price, km, min, o.kind, o.shopItems, o.shopUnits)
        workHandler.post { runCatching { OfferHistory.append(this, rec) } }
    }

    private var lastUnreadableLogAt = 0L

    /** Saves what was read and why it couldn't be judged, so "Unreadable" offers can be diagnosed later. Local only. */
    private fun logUnreadable(out: PipelineOutput.Show, s: AppSettings) {
        val now = System.currentTimeMillis()
        if (now - lastUnreadableLogAt < 3_000) return
        lastUnreadableLogAt = now
        val ocrLines = recentOcrLines()
        val adapterDebug = adapter.lastDebug
        workHandler.post {
            try {
                val o = out.offer
                val eval = org.json.JSONObject().apply {
                    put("source", o.source.name)
                    put("payout", o.estimatedPayout ?: org.json.JSONObject.NULL)
                    put("distanceKm", o.distanceKm ?: org.json.JSONObject.NULL)
                    put("durationMin", o.durationMinutes ?: org.json.JSONObject.NULL)
                    put("confidence", o.confidence.toDouble())
                    put("issues", org.json.JSONArray(o.issues.map { it.name }))
                    put("unknownReasons", org.json.JSONArray(out.result.unknownReasons.map { it.name }))
                    put("detail", OfferMessages.detail(o, out.result, com.offerpilot.core.i18n.Lang.EN))
                    put("appVersion", runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "")
                }
                val file = snapshots.capture(s.targetPackages, "unreadable", adapterDebug, into = snapshots.unreadableDir, ocrLines = ocrLines, evaluation = eval)
                if (file != null && s.snapshotScreenshot) captureScreenshot(file)
                snapshots.trimUnreadable()
                MonitorState.update { it.copy(lastSnapshotPath = file?.absolutePath) }
            } catch (t: Throwable) {
                Log.w(TAG, "unreadable log failed", t)
            }
        }
    }

    private fun present(out: PipelineOutput.Show, s: AppSettings) {
        if (!out.result.isConclusive && s.logUnreadable && s.developerMode && out.offer.source != OfferSource.MOCK) logUnreadable(out, s)
        recordHistory(out, s)
        // City-only comparison in memory; the city is never logged or stored.
        val outOfTown = if (!s.evaluator.outOfTownAlert) null
        else DropoffCity.outOfTown(out.offer.dropoffCity, s.homeCities.ifBlank { s.fuel.region })
        val overlayText = OfferMessages.overlay(out.offer, out.result, s.language, outOfTown)
        MonitorState.update {
            it.copy(
                lastRecognition = LastRecognition(
                    timeMs = out.offer.timestamp,
                    success = out.result.isConclusive,
                    summary = overlayText,
                    detail = OfferMessages.detail(out.offer, out.result, s.language),
                )
            )
        }
        trace("show ${out.result.verdict} announce=${out.announce} pill=${s.overlayEnabled} glow=${s.edgeGlowEnabled} reasons=${out.result.unknownReasons}")
        if (s.overlayEnabled || s.edgeGlowEnabled) {
            overlay.show(
                overlayText, out.result.verdict, s.overlayPosition,
                // "Until gone": the tracker clears it when the card leaves; the cap is only a safety net.
                if (s.overlayUntilGone && out.offer.source != OfferSource.MOCK) OVERLAY_MAX_SECONDS else s.overlaySeconds,
                showText = s.overlayEnabled, showGlow = s.edgeGlowEnabled,
                wheel = wheelPosition(out.result, s),
            )
        }
        if (out.announce) {
            if (s.soundEnabled) sounds.play(out.result.verdict, s.tierSounds[out.result.verdict])
            if (s.vibrationEnabled) mainHandler.post { runCatching { haptics.play(out.result.verdict) } }
        }
        actionHandler.onEvaluated(out.offer, out.result) // no-op: v1 never performs any action
    }

    private fun screenHeight(): Int = runCatching {
        getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds.height()
    }.getOrDefault(resources.displayMetrics.heightPixels)

    /** The OCR reading area in screen pixels, from the user's percentages. */
    private fun ocrBand(s: AppSettings): Pair<Int, Int> {
        val h = screenHeight()
        val top = s.ocrTopPercent.coerceIn(0, 95)
        val bottom = s.ocrBottomPercent.coerceIn(top + 5, 100)
        return h * top / 100 to (if (bottom >= 100) Int.MAX_VALUE else h * bottom / 100)
    }

    /** Settings page: outline the reading area on the real screen for a few seconds. */
    fun showOcrBand(topPercent: Int, bottomPercent: Int) {
        if (!::overlay.isInitialized) return
        val h = screenHeight()
        overlay.showBand(h * topPercent / 100, h * bottomPercent / 100)
    }

    /** Called from the mock page: previews a mock offer with the real overlay / sound / vibration. */
    fun preview(offer: DeliveryOffer, result: EvaluationResult) {
        present(PipelineOutput.Show(offer, result, announce = true), settings)
    }

    private fun clearOutputs() {
        if (!::overlay.isInitialized) return
        overlay.hide()
        overlay.hideCards()
        sounds.stop()
    }

    // ---------------- Debug snapshots ----------------

    private fun maybeAutoSnapshot(s: AppSettings, out: PipelineOutput.Show) {
        if (!s.debugMode || !s.autoSnapshot) return
        val key = OfferTracker.dedupKey(out.offer)
        if (key == lastAutoSnapshotKey) return
        if (snapshots.list().size >= MAX_AUTO_SNAPSHOTS) return
        lastAutoSnapshotKey = key
        takeSnapshotNow("auto:${out.result.verdict}")
    }

    // ---------------- Continuous capture ----------------

    /** While capturing, one line per decision (frames, OCR passes) in trace.txt, to see why an offer was missed. */
    private fun trace(msg: String) {
        val dir = recordDir
        runCatching {
            val t = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            synchronized(recentTrace) {
                // Text read from the screen (it can hold addresses) is only kept with developer options on.
                recentTrace.addLast(t + " " + if (settings.developerMode) msg else msg.substringBefore(" text=").substringBefore("second opinion:"))
                while (recentTrace.size > RECENT_TRACE_LINES) recentTrace.removeFirst()
            }
            if (dir != null) java.io.File(dir, "trace.txt").appendText("$t $msg\n")
        }
    }

    /** The latest decisions, in memory only; written to a file when the user asks. */
    private val recentTrace = ArrayDeque<String>()

    /** Called from the UI: saves the latest decisions as a zip to share, for an offer that was just missed. */
    fun saveRecentTrace(): java.io.File? = runCatching {
        val dir = snapshots.newSessionDir()
        val s = settings
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        val head = "version=$version android=${android.os.Build.VERSION.SDK_INT} monitoring=${s.monitoringEnabled} ocr=${s.ocrEnabled} " +
            "band=${s.ocrTopPercent}-${s.ocrBottomPercent} screen=${screenHeight()} targets=${s.targetPackages} pill=${s.overlayEnabled} glow=${s.edgeGlowEnabled}"
        fun at(ms: Long) = if (ms == 0L) "never" else java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ms))
        val health = "saved=${at(System.currentTimeMillis())} connected=${at(connectedAt)} events=$eventsSeen last=${at(lastEventAt)} " +
            "targetEvents=$targetEventsSeen last=${at(lastTargetEventAt)} consent=${s.consentAccepted} developer=${s.developerMode} " +
            "readPending=$readScheduled ocrInFlight=$ocrInFlight lastError=${ocr.lastError}"
        val lines = synchronized(recentTrace) { recentTrace.toList() }
        java.io.File(dir, "trace.txt").writeText((listOf(head, health) + lines).joinToString("\n"))
        SnapshotStore.zipSession(dir, textOnly = true)
    }.onFailure { Log.w(TAG, "recent trace failed", it) }.getOrNull()

    @Volatile private var recording = false

    /** Called from the UI: start continuous capture. Saves a snapshot each time the target app's text changes (at least 1 s apart). */
    fun startRecording() {
        workHandler.post {
            if (recordDir != null) return@post
            val dir = snapshots.newSessionDir()
            recordDir = dir; recordCount = 0; recordLastHash = 0; recordLastAt = 0L
            recordStartedAt = System.currentTimeMillis()
            recording = true
            publishRecording()
            scheduleRead(0)
        }
    }

    /** Called from the UI: stop continuous capture and pack it into a zip. */
    fun stopRecording() {
        workHandler.post {
            val dir = recordDir ?: return@post
            recordDir = null
            recording = false
            overlay.hideBadge()
            val hasTrace = java.io.File(dir, "trace.txt").exists()
            val zip = runCatching { if (recordCount > 0 || hasTrace) SnapshotStore.zipSession(dir) else null }
                .onFailure { Log.w(TAG, "zip failed", it) }.getOrNull()
            if (recordCount == 0 && !hasTrace) dir.deleteRecursively()
            MonitorState.update { it.copy(recording = null, lastSnapshotPath = zip?.absolutePath ?: it.lastSnapshotPath) }
        }
    }

    /** Worker thread: save only when the screen text changed, to avoid duplicates from map animation. */
    private fun recordFrame(read: NodeReader.ScreenRead, now: Long) {
        val dir = recordDir ?: return
        val hash = read.signature
        if (hash == recordLastHash) return
        if (now - recordLastAt < RECORD_MIN_INTERVAL_MS) {
            // Read once more later so the final state after a change is also saved
            scheduleRead(RECORD_MIN_INTERVAL_MS - (now - recordLastAt))
            return
        }
        val file = runCatching {
            snapshots.capture(settings.targetPackages, "record", adapter.lastDebug, into = dir, ocrLines = recentOcrLines())
        }
            .onFailure { Log.w(TAG, "record failed", it) }.getOrNull() ?: return
        // Slightly later, so the offer read of this same frame gets the screenshot first (the system rate-limits them).
        if (settings.snapshotScreenshot) workHandler.postDelayed({ captureScreenshot(file) }, RECORD_SCREENSHOT_DELAY_MS)
        recordLastHash = hash
        recordLastAt = now
        recordCount++
        publishRecording()
        if (recordCount >= RECORD_MAX_COUNT) stopRecording()
    }

    private fun recentOcrLines(): List<String>? =
        lastOcrLines.takeIf { System.currentTimeMillis() - lastOcrLinesAt < 3_000 }

    private fun publishRecording() {
        val dir = recordDir ?: return
        MonitorState.update {
            it.copy(recording = RecordingStatus(dir.name, recordStartedAt, recordCount, RECORD_MAX_COUNT))
        }
        overlay.showBadge(settings.language.t("● REC $recordCount", "● 抓取中 $recordCount"))
    }

    /** Called from the UI: capture the current screen after [delayMs] (time to switch to Uber). */
    fun scheduleSnapshot(delayMs: Long) {
        MonitorState.update { it.copy(snapshotCountdownUntil = System.currentTimeMillis() + delayMs) }
        workHandler.postDelayed({
            MonitorState.update { it.copy(snapshotCountdownUntil = null) }
            takeSnapshotNow("delayed")
        }, delayMs)
    }

    /** Worker thread. */
    private fun takeSnapshotNow(reason: String) {
        val s = settings
        val file = runCatching { snapshots.capture(s.targetPackages, reason, adapter.lastDebug, ocrLines = recentOcrLines()) }
            .onFailure { Log.w(TAG, "snapshot failed", it) }.getOrNull() ?: return
        MonitorState.update { it.copy(lastSnapshotPath = file.absolutePath) }
        if (s.snapshotScreenshot) captureScreenshot(file)
    }

    private fun captureScreenshot(jsonFile: java.io.File) {
        val exec = Executors.newSingleThreadExecutor()
        takeScreenshot(Display.DEFAULT_DISPLAY, exec, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                try {
                    val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    if (bmp != null) snapshots.saveScreenshot(bmp, jsonFile)
                    result.hardwareBuffer.close()
                } catch (t: Throwable) {
                    Log.w(TAG, "screenshot save failed", t)
                } finally {
                    exec.shutdown()
                }
            }

            override fun onFailure(errorCode: Int) {
                Log.w(TAG, "screenshot failed: $errorCode")
                exec.shutdown()
            }
        })
    }

    /** In debug mode, show the accessibility button in the nav bar: tap it while Uber shows an offer to capture a snapshot. */
    private fun updateAccessibilityButton(enabled: Boolean) {
        val info = serviceInfo ?: return
        info.flags = if (enabled) info.flags or AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON
        else info.flags and AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON.inv()
        serviceInfo = info
        val controller = accessibilityButtonController
        buttonCallback?.let { controller.unregisterAccessibilityButtonCallback(it) }
        buttonCallback = null
        if (enabled) {
            val cb = object : AccessibilityButtonController.AccessibilityButtonCallback() {
                override fun onClicked(controller: AccessibilityButtonController) {
                    workHandler.post { takeSnapshotNow("button") }
                }
            }
            controller.registerAccessibilityButtonCallback(cb)
            buttonCallback = cb
        }
    }

    override fun onInterrupt() {
        clearOutputs()
    }

    override fun onDestroy() {
        // Permission revoked or service turned off: remove all hints and exit safely
        clearOutputs()
        if (::overlay.isInitialized) overlay.hideBadge()
        MonitorState.update { it.copy(recording = null) }
        if (::sounds.isInitialized) runCatching { sounds.release() }
        if (::ocr.isInitialized) runCatching { ocr.close() }
        if (::worker.isInitialized) worker.quitSafely()
        scope.cancel()
        MonitorState.update { it.copy(serviceConnected = false, targetInForeground = false) }
        instanceRef = WeakReference(null)
        super.onDestroy()
    }
}
