package com.offerpilot.app.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.offerpilot.core.model.Box
import com.offerpilot.core.model.OfferSource
import com.offerpilot.core.model.ScreenText
import com.offerpilot.core.model.TextNode
import com.offerpilot.core.parser.PriceSecondOpinion
import java.util.concurrent.Executor

/**
 * OCR fallback (PRD 2.2, second priority).
 *
 * Phase 0 real-device snapshots confirmed: while an offer popup is up, Uber Driver hides its whole UI layer from the
 * accessibility tree, so price / distance / time can't be read from nodes. In that case:
 *   AccessibilityService.takeScreenshot() → crop to the Uber window → ML Kit on-device text recognition
 *   → ScreenText(source = OCR) → the same UberDriverAdapter.
 *
 * Only called when the service suspects a hidden popup; rate-limited, never a tight screenshot loop.
 * Screenshots stay in memory, are recycled right after recognition and never written to disk. Fully local, no network.
 */
class ScreenOcr(
    private val service: AccessibilityService,
    private val executor: Executor,
) {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Error code of the last failed screenshot (for the debug trace). */
    @Volatile var lastError: Int? = null
        private set

    /**
     * [onResult] is called on [executor]; null on failure.
     *
     * On Android 14+ takeScreenshotOfWindow captures only Uber's window, so our own overlay hint
     * (otherwise text like "$5 / 3km" would be read as offer content) and other apps' text are excluded.
     * Older versions take a full screenshot and crop it to the Uber window.
     */
    /**
     * [bandTop]..[bandBottom]: the part of the screen (screen y, pixels) the user chose to read; everything else is cut
     * off before recognition, which is faster and keeps map labels out.
     */
    fun recognize(
        region: Rect, windowId: Int, packageName: String,
        bandTop: Int = 0, bandBottom: Int = Int.MAX_VALUE,
        retried: Boolean = false,
        onResult: (ScreenText?) -> Unit,
    ) {
        val takenAt = System.currentTimeMillis()
        try {
            val windowOnly = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && windowId >= 0
            val callback = object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    var full: Bitmap? = null
                    var crop: Bitmap? = null
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        full = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        result.hardwareBuffer.close()
                        val src = full ?: return onResult(null)
                        // r: region of the screenshot to recognize; (ox, oy): screenshot → screen coordinate offset
                        val r: Rect
                        val ox: Int
                        val oy: Int
                        if (windowOnly) {
                            r = Rect(0, 0, src.width, src.height); ox = region.left; oy = region.top
                        } else {
                            r = Rect(region).apply { if (!intersect(0, 0, src.width, src.height)) set(0, 0, src.width, src.height) }
                            ox = 0; oy = 0
                        }
                        // Keep only the reading area the user set (bitmap y = screen y - oy)
                        r.top = maxOf(r.top, bandTop - oy)
                        r.bottom = minOf(r.bottom, if (bandBottom == Int.MAX_VALUE) r.bottom else bandBottom - oy)
                        if (r.height() <= 0) {
                            recycle(full, null)
                            onResult(ScreenText(packageName, emptyList(), takenAt, OfferSource.OCR))
                            return
                        }
                        val c = if (r.width() == src.width && r.height() == src.height) src
                        else Bitmap.createBitmap(src, r.left, r.top, r.width(), r.height())
                        crop = c
                        recognizer.process(InputImage.fromBitmap(c, 0))
                            .addOnSuccessListener(executor) { text ->
                                val lines = text.textBlocks.flatMap { it.lines }
                                // Only offer cards (they carry the "estimated tip" label), so other apps' text never reaches the trace
                                val isCard = lines.any { '$' in it.text } && lines.any { it.text.contains("estimated", ignoreCase = true) }
                                fun deliver(priceFix: Pair<Int, String>?) {
                                    val nodes = lines.mapIndexed { i, line ->
                                        val b = line.boundingBox
                                        TextNode(
                                            text = if (priceFix?.first == i) priceFix.second else line.text,
                                            bounds = b?.let {
                                                Box(it.left + r.left + ox, it.top + r.top + oy, it.right + r.left + ox, it.bottom + r.top + oy)
                                            },
                                        )
                                    }
                                    if (priceFix != null) onPriceCorrected?.invoke("${lines[priceFix.first].text} -> ${priceFix.second}")
                                    onResult(ScreenText(packageName, nodes, takenAt, OfferSource.OCR))
                                    val probe = onProbe
                                    if (probe != null && isCard) {
                                        val first = StringBuilder("1x: ").append(keyLines(lines.map { it.text }))
                                        runProbes(c, listOf(0.5f, 2f), first) { summary ->
                                            recycle(full, crop)
                                            probe(summary)
                                        }
                                    } else {
                                        recycle(full, crop)
                                    }
                                }
                                // Offer cards get a second read at half size: it decides the price when the two disagree.
                                if (isCard) readHalf(c) { half ->
                                    deliver(half?.let { runCatching { PriceSecondOpinion.correction(lines.map { l -> l.text }, it) }.getOrNull() })
                                } else deliver(null)
                            }
                            .addOnFailureListener(executor) { e ->
                                Log.w(TAG, "ocr failed", e)
                                recycle(full, crop)
                                onResult(null)
                            }
                    } catch (t: Throwable) {
                        Log.w(TAG, "screenshot processing failed", t)
                        recycle(full, crop)
                        onResult(null)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    Log.w(TAG, "screenshot failed: $errorCode (windowOnly=$windowOnly)")
                    // Window screenshot failed (e.g. an unreadable overlay window) → fall back to full screenshot + crop
                    lastError = errorCode
                    when {
                        // The system allows one screenshot every ~333 ms, shared with debug captures: wait and try once more
                        // instead of losing this read (in continuous capture this used to drop about 3 reads in 10).
                        errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && !retried ->
                            retryHandler.postDelayed({
                                recognize(region, windowId, packageName, bandTop, bandBottom, retried = true, onResult = onResult)
                            }, RETRY_DELAY_MS)
                        windowOnly -> recognize(region, -1, packageName, bandTop, bandBottom, retried, onResult)
                        else -> onResult(null)
                    }
                }
            }
            if (windowOnly) service.takeScreenshotOfWindow(windowId, executor, callback)
            else service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)
        } catch (t: Throwable) {
            Log.w(TAG, "takeScreenshot threw", t)
            executor.execute { onResult(null) }
        }
    }

    /**
     * Debug only (set while continuous capture is on): the same picture is read again at half and double size and the
     * price / trip lines of all three reads go to the trace, to find out whether another size reads Uber's digits better.
     * These extra reads are only logged; the half-size second opinion on the price is separate, see [readHalf].
     */
    @Volatile var onProbe: ((String) -> Unit)? = null

    /** Called with "full-size text -> half-size text" whenever the half-size read replaced the price (for the trace). */
    @Volatile var onPriceCorrected: ((String) -> Unit)? = null

    /** Reads [src] again at half size; [done] gets the recognised lines, or null when that wasn't possible. */
    private fun readHalf(src: Bitmap, done: (List<String>?) -> Unit) {
        val w = src.width / 2
        val h = src.height / 2
        if (src.isRecycled || w < 32 || h < 32) return done(null)
        val scaled = try { Bitmap.createScaledBitmap(src, w, h, true) } catch (t: Throwable) { return done(null) }
        recognizer.process(InputImage.fromBitmap(scaled, 0)).addOnCompleteListener(executor) { task ->
            if (scaled !== src && !scaled.isRecycled) scaled.recycle()
            done(if (task.isSuccessful) task.result.textBlocks.flatMap { it.lines }.map { it.text } else null)
        }
    }

    private fun runProbes(src: Bitmap, scales: List<Float>, acc: StringBuilder, done: (String) -> Unit) {
        val s = scales.firstOrNull() ?: return done(acc.toString())
        val rest = scales.drop(1)
        val w = (src.width * s).toInt()
        val h = (src.height * s).toInt()
        if (src.isRecycled || w < 32 || h < 32 || w.toLong() * h > MAX_PROBE_PIXELS) return runProbes(src, rest, acc, done)
        val scaled = try { Bitmap.createScaledBitmap(src, w, h, true) } catch (t: Throwable) { return runProbes(src, rest, acc, done) }
        recognizer.process(InputImage.fromBitmap(scaled, 0)).addOnCompleteListener(executor) { task ->
            if (task.isSuccessful) {
                acc.append(" || ").append(s).append("x: ").append(keyLines(task.result.textBlocks.flatMap { it.lines }.map { it.text }))
            }
            if (scaled !== src && !scaled.isRecycled) scaled.recycle()
            runProbes(src, rest, acc, done)
        }
    }

    private fun keyLines(lines: List<String>): String =
        lines.filter { '$' in it || it.contains("min") || it.contains("km") }.joinToString(" | ")

    fun close() = recognizer.close()

    private fun recycle(vararg bitmaps: Bitmap?) {
        bitmaps.filterNotNull().distinct().forEach { if (!it.isRecycled) it.recycle() }
    }

    private companion object {
        const val TAG = "ScreenOcr"
        const val RETRY_DELAY_MS = 350L
        const val MAX_PROBE_PIXELS = 8_000_000L
    }
}
