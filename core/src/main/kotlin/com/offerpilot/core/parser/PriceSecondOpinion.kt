package com.offerpilot.core.parser

/**
 * Second opinion on the price of an offer card.
 *
 * At full size the recogniser sometimes drops or invents a thin "1" in Uber's price ("CA$1.06" for CA$11.06,
 * "CA$7011" for CA$7.01, "+ CA$3.45" for +CA$13.45). In device recordings (Nov 29–30, 619 card reads) the same picture
 * read at half size never made that mistake and was right in all 15 reads where the two disagreed, so when both reads
 * carry exactly one price and the amounts differ, the half-size price line replaces the full-size one.
 * Everything else (trip line, addresses, positions) stays from the full-size read.
 */
object PriceSecondOpinion {
    private val AMOUNT = Regex("""^CA\$(\d+(?:\.\d{1,2})?)$""")
    private val PLUS = Regex("""^\s*\+\s*""")

    /** The amount when [line] is a standalone price line ("CA$6.78", "+ CA$703", "CA$1L.50"), after OCR repair; else null. */
    fun amountOf(line: String): Double? {
        val bare = PLUS.replace(line, "")
        if (!bare.contains('$') && !bare.trimStart().startsWith("CA", ignoreCase = true)) return null
        val repaired = OfferParser.repairOcrPriceLine(bare).first.trim()
        return AMOUNT.matchEntire(repaired)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    /**
     * Index of the price line in [primary] and the text to put there, or null when nothing should change: the reads
     * agree, or either of them has no price or more than one (a list of cards).
     */
    fun correction(primary: List<String>, half: List<String>): Pair<Int, String>? {
        val p = primary.withIndex().filter { amountOf(it.value) != null }
        val h = half.filter { amountOf(it) != null }
        if (p.size != 1 || h.size != 1) return null
        if (amountOf(p[0].value) == amountOf(h[0])) return null
        // Keep the "+" of an add-on offer even if the half-size read lost it.
        val plus = PLUS.containsMatchIn(p[0].value) && !PLUS.containsMatchIn(h[0])
        return p[0].index to (if (plus) "+" else "") + h[0]
    }
}
