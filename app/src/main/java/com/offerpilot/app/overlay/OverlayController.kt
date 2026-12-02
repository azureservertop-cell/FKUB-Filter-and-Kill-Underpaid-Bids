package com.offerpilot.app.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.offerpilot.app.settings.OverlayPosition
import com.offerpilot.core.model.Verdict

/**
 * Accessibility overlay hints (TYPE_ACCESSIBILITY_OVERLAY; no "draw over other apps" permission needed).
 * Not touchable or focusable: never covers or intercepts Uber's accept button (shown at the top of the screen by default,
 * while the accept area is usually at the bottom).
 */
class OverlayController(private val service: AccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private val hideRunnable = Runnable { hide() }

    private var glow: EdgeGlowView? = null

    /**
     * Shows a verdict. [showText] controls the text pill, [showGlow] the edge glow (no glow when the verdict is unknown).
     */
    fun show(
        text: String, verdict: Verdict, position: OverlayPosition, seconds: Int, showText: Boolean = true, showGlow: Boolean = true,
        /** Colour-wheel mode: position on red (0) → yellow (1) → green (2) → blue (3) → purple (4); null = the tier's fixed colour. */
        wheel: Double? = null,
    ) {
        main.post {
            main.removeCallbacks(hideRunnable)
            main.postDelayed(hideRunnable, seconds.coerceIn(2, 60) * 1000L)
            if (showGlow && verdict != Verdict.UNKNOWN) {
                val g = glow ?: EdgeGlowView(service).also { v ->
                    runCatching { wm.addView(v, glowParams()) }.onFailure { return@also }
                    glow = v
                }
                g.setGlowColor(colorFor(verdict, wheel) or 0xFF000000.toInt())
                g.startPulse()
            } else {
                removeGlow()
            }
            if (!showText) { removeText(); return@post }
            val tv = view ?: createView().also { v ->
                runCatching { wm.addView(v, params(position)) }.onFailure { return@post }
                view = v
            }
            runCatching { wm.updateViewLayout(tv, params(position)) }
            tv.text = text
            val bg = colorFor(verdict, wheel)
            (tv.background as GradientDrawable).setColor(bg)
            tv.setTextColor(textOn(bg))
        }
    }

    fun hide() {
        main.post {
            main.removeCallbacks(hideRunnable)
            removeText()
            removeGlow()
        }
    }

    private fun removeText() {
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    private fun removeGlow() {
        glow?.let { it.stopPulse(); runCatching { wm.removeView(it) } }
        glow = null
    }

    private fun glowParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    /** One badge per offer card in a list (Trip Radar): its text, colour and the card's price line on screen. */
    data class CardBadge(val text: String, val verdict: Verdict, val top: Int, val bottom: Int, val wheel: Double? = null)

    private val cardViews = mutableListOf<TextView>()

    /**
     * Shows a small badge at the right edge of each card's price line. Called again after every read, so the badges
     * follow the list as it scrolls; [hideCards] removes them while the list is moving.
     */
    fun showCards(badges: List<CardBadge>) {
        main.post {
            val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, service.resources.displayMetrics) }
            while (cardViews.size > badges.size) cardViews.removeAt(cardViews.lastIndex).let { runCatching { wm.removeView(it) } }
            badges.forEachIndexed { i, b ->
                val tv = cardViews.getOrNull(i) ?: createView().also { v ->
                    v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    v.setPadding(dp(12f).toInt(), dp(6f).toInt(), dp(12f).toInt(), dp(6f).toInt())
                    v.maxLines = 1
                    runCatching { wm.addView(v, cardParams(0)) }.onFailure { return@post }
                    cardViews += v
                }
                tv.text = b.text
                val bg = colorFor(b.verdict, b.wheel)
                (tv.background as GradientDrawable).setColor(bg)
                tv.setTextColor(textOn(bg))
                val badgeH = dp(34f).toInt()
                val y = (b.top + b.bottom) / 2 - badgeH / 2
                runCatching { wm.updateViewLayout(tv, cardParams(y)) }
            }
        }
    }

    fun hideCards() {
        main.post {
            cardViews.forEach { runCatching { wm.removeView(it) } }
            cardViews.clear()
        }
    }

    private fun cardParams(y: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Screen coordinates, so the badge lines up with the card text read from the screen
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        gravity = Gravity.TOP or Gravity.END
        x = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 28f, service.resources.displayMetrics).toInt()
        this.y = y
    }

    private var bandView: android.view.View? = null
    private val hideBand = Runnable { bandView?.let { runCatching { wm.removeView(it) } }; bandView = null }

    /** Dims everything outside the OCR reading area for 3 s so the user can see what will be read. */
    fun showBand(top: Int, bottom: Int) {
        main.post {
            main.removeCallbacks(hideBand)
            hideBand.run()
            val dim = android.graphics.Paint().apply { color = Color.parseColor("#99000000") }
            val line = android.graphics.Paint().apply {
                color = Color.parseColor("#FF1E88E5"); style = android.graphics.Paint.Style.STROKE
                strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3f, service.resources.displayMetrics)
            }
            val v = object : android.view.View(service) {
                override fun onDraw(c: android.graphics.Canvas) {
                    val loc = IntArray(2).also { getLocationOnScreen(it) }
                    val t = (top - loc[1]).toFloat()
                    val b = (bottom - loc[1]).toFloat()
                    c.drawRect(0f, 0f, width.toFloat(), t, dim)
                    c.drawRect(0f, b, width.toFloat(), height.toFloat(), dim)
                    c.drawRect(0f, t, width.toFloat(), b, line)
                }
            }
            runCatching { wm.addView(v, glowParams()) }.onFailure { return@post }
            bandView = v
            main.postDelayed(hideBand, 3000)
        }
    }

    private var badge: TextView? = null

    /** Small badge in the top-left corner during continuous capture (not touchable). */
    fun showBadge(text: String) {
        main.post {
            val tv = badge ?: createView().also { v ->
                v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                v.setTextColor(Color.WHITE)
                (v.background as GradientDrawable).setColor(Color.parseColor("#CCC62828"))
                val p = params(OverlayPosition.TOP).apply { gravity = Gravity.TOP or Gravity.START; x = 16 }
                runCatching { wm.addView(v, p) }.onFailure { return@post }
                badge = v
            }
            tv.text = text
        }
    }

    fun hideBadge() {
        main.post {
            badge?.let { runCatching { wm.removeView(it) } }
            badge = null
        }
    }

    private fun createView(): TextView {
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, service.resources.displayMetrics) }
        return TextView(service).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(18f).toInt(), dp(10f).toInt(), dp(18f).toInt(), dp(10f).toInt())
            background = GradientDrawable().apply { cornerRadius = dp(16f) }
            elevation = dp(6f)
            maxLines = 2
        }
    }

    private fun params(position: OverlayPosition) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        val h = service.resources.displayMetrics.heightPixels
        when (position) {
            OverlayPosition.TOP -> { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (h * 0.06).toInt() }
            OverlayPosition.CENTER -> { gravity = Gravity.CENTER; y = 0 }
        }
    }

    /** Black text on light backgrounds (yellow, lime), white on the rest. */
    private fun textOn(bg: Int): Int =
        if (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg) > 150) Color.BLACK else Color.WHITE

    /**
     * [wheel] set: mix the two neighbouring tier colours around the colour wheel (through orange, lime, teal) instead of
     * using the tier's fixed colour.
     */
    private fun colorFor(v: Verdict, wheel: Double?): Int {
        if (wheel == null || v == Verdict.UNKNOWN) return colorFor(v)
        val stops = listOf(Verdict.TERRIBLE, Verdict.LOSS, Verdict.MIN_WAGE, Verdict.GOOD, Verdict.GREAT).map { colorFor(it) } + WHEEL_PURPLE
        val p = wheel.coerceIn(0.0, 5.0)
        val i = p.toInt().coerceAtMost(4)
        val t = (p - i).toFloat()
        val a = FloatArray(3).also { Color.colorToHSV(stops[i], it) }
        val b = FloatArray(3).also { Color.colorToHSV(stops[i + 1], it) }
        val hsv = floatArrayOf(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)
        return Color.HSVToColor(Color.alpha(stops[i]), hsv)
    }

    /** Colour-wheel mode only: far above the "must take" threshold (deeper magenta beyond purple). */
    private val WHEEL_PURPLE = Color.parseColor("#E6C2185B")

    private fun colorFor(v: Verdict) = when (v) {
        Verdict.TERRIBLE -> Color.parseColor("#E6E53935") // red
        Verdict.GREAT -> Color.parseColor("#E68E24AA")   // purple
        Verdict.GOOD -> Color.parseColor("#E61E88E5")    // blue
        Verdict.MIN_WAGE -> Color.parseColor("#E643A047") // green
        Verdict.LOSS -> Color.parseColor("#E6FBC02D")    // yellow
        Verdict.UNKNOWN -> Color.parseColor("#E6616161")
    }
}
