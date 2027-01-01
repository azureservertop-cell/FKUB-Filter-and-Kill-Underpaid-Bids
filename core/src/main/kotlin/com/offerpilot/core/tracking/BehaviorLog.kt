package com.offerpilot.core.tracking

/**
 * Debug only: turns what is read from the screen into a short log of how each offer ended and when the driver went
 * offline, to find out what makes Uber take a driver offline. It only observes.
 *
 * Seen on a real device (2027-01-01): "Finding trips" / "You're online" while waiting, "GO OFFLINE" in the sheet the driver
 * opens to go offline by hand, "You're offline" afterwards. How an automatic offline looks isn't known yet, so "auto" only
 * means that no manual step was seen, and the screen's text is logged with it.
 */
class BehaviorLog {
    enum class Screen { WAITING, OFFLINE_SHEET, OFFLINE, OTHER }

    private class Open(val key: String, val direct: Boolean, val since: Long, var lastSeen: Long) { var goneLogged = false }

    private var open: Open? = null
    private var missed = 0
    private var online = false
    private var offlineAt = 0L
    private var manualHintAt: Long? = null

    /** Offers in a row that were not taken: direct ones ("Exclusive" / "Accept") and all of them. */
    var directStreak = 0; private set
    var allStreak = 0; private set

    /** An offer card is on screen: "price/km/min". The same trip with another price is one card whose price was misread. */
    fun onOffer(key: String, lines: List<String>, now: Long): List<String> {
        missed = 0
        online = true
        val cur = open
        if (cur != null && cur.key.substringAfter('/') == key.substringAfter('/') && now - cur.lastSeen < SAME_CARD_MS) {
            cur.lastSeen = now; cur.goneLogged = false
            return emptyList()
        }
        val out = mutableListOf<String>()
        // A new card straight after the last one: that one was not taken (an add-on "+" card can also come during a trip).
        val addOn = lines.any { it.trimStart().startsWith("+") }
        if (cur != null) out += if (addOn || now - cur.lastSeen > TRIP_MS) taken() else notTaken(cur, "next card")
        val button = BUTTONS.firstOrNull { b -> lines.any { norm(it) == b } }
        val exclusive = lines.any { norm(it).contains("exclusive") }
        open = Open(key, exclusive || button == "accept", now, now)
        out += "OFFER $key button=${button ?: "?"} exclusive=$exclusive addOn=$addOn"
        return out
    }

    /** A screen without an offer card was read. */
    fun onScreen(lines: List<String>, now: Long): List<String> {
        val screen = classify(lines)
        val out = mutableListOf<String>()
        if (screen == Screen.OFFLINE_SHEET) manualHintAt = now
        open?.let { cur ->
            missed++
            when {
                screen != Screen.OTHER -> {
                    out += if (now - cur.lastSeen > TRIP_MS) taken() else notTaken(cur, screen.name)
                    open = null
                }
                // One unreadable pass is not the end of the card
                missed >= 2 && !cur.goneLogged -> {
                    cur.goneLogged = true
                    out += "CARD GONE after ${(cur.lastSeen - cur.since) / 1000}s, next screen: ${lines.joinToString(" | ")}"
                }
            }
        }
        if (screen == Screen.WAITING && !online) {
            online = true
            out += "ONLINE" + if (offlineAt > 0) " after ${(now - offlineAt) / 1000}s offline" else ""
        }
        if (screen == Screen.OFFLINE && online) {
            online = false
            offlineAt = now
            val manual = manualHintAt?.let { now - it < MANUAL_MS } == true
            out += "OFFLINE ${if (manual) "manual" else "auto?"} notTakenInARow: direct=$directStreak all=$allStreak screen: ${lines.joinToString(" | ")}"
            directStreak = 0; allStreak = 0; manualHintAt = null
        }
        return out
    }

    /** The driver tapped something in the watched app (only when the app reports it). */
    fun onTap(label: String, now: Long): String {
        if (norm(label).contains("go offline")) manualHintAt = now
        return "TAP $label"
    }

    private fun notTaken(o: Open, next: String): String {
        allStreak++
        if (o.direct) directStreak++
        return "NOT TAKEN ${o.key} on screen ${(o.lastSeen - o.since) / 1000}s, then $next; in a row: direct=$directStreak all=$allStreak"
    }

    private fun taken(): String {
        directStreak = 0; allStreak = 0
        return "PROBABLY TAKEN, count back to 0"
    }

    companion object {
        private const val SAME_CARD_MS = 20_000L
        /** No trip is this short: waiting for offers again within this time means the card wasn't taken. */
        private const val TRIP_MS = 4 * 60_000L
        private const val MANUAL_MS = 15_000L
        private val BUTTONS = listOf("accept", "match", "i'm interested")

        private fun norm(s: String) = s.trim().lowercase().replace('’', '\'')

        fun classify(lines: List<String>): Screen {
            val l = lines.map(::norm)
            return when {
                l.any { it.contains("go offline") } -> Screen.OFFLINE_SHEET
                l.any { it.contains("you're offline") || it.contains("youre offline") } -> Screen.OFFLINE
                l.any { it.contains("finding trips") || it.contains("searching for trips") || it.contains("you're online") } -> Screen.WAITING
                else -> Screen.OTHER
            }
        }
    }
}
