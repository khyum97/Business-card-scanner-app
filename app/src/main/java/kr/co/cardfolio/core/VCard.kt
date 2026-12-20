package kr.co.cardfolio.core

/**
 * Pure vCard 3.0 encoder for QR symbols (RFC 2426).
 *
 * Output is UTF-8 text with CRLF line endings. Only populated fields are
 * emitted; memo and any nonpublic data are never included. Values are escaped
 * per RFC 2426 (backslash, semicolon, comma) and CR/LF characters are replaced
 * with spaces so user data cannot inject extra properties or lines. Long lines
 * are folded at 75 UTF-8 bytes per RFC 2425 (CRLF + single space, the
 * continuation space counts toward the limit), never splitting a codepoint, so
 * Hangul and other multibyte characters survive folding intact.
 *
 */
object VCard {

    private const val CRLF = "\r\n"
    private const val MAX_LINE_BYTES = 75

    fun encode(card: CardFields): String {
        val lines = mutableListOf<String>()
        lines += "BEGIN:VCARD"
        lines += "VERSION:3.0"

        // FN and N from the full name, falling back to company when the name is blank.
        // The whole escaped name goes into the N family string; no surname splitting,
        // which receivers would otherwise reorder or guess.
        val displayName = card.primaryName.ifBlank { card.company }
        if (displayName.isNotBlank()) {
            val escapedName = escape(displayName)
            lines += line("FN", escapedName)
            lines += line("N", "$escapedName;;;;")
        }

        // ORG carries company and department as ORG:company;department.
        if (card.company.isNotBlank() || card.department.isNotBlank()) {
            val org = escape(card.company) + if (card.department.isNotBlank()) ";" + escape(card.department) else ""
            lines += line("ORG", org)
        }
        if (card.primaryTitle.isNotBlank()) {
            lines += line("TITLE", escape(card.primaryTitle))
        }

        listOf(card.phone1, card.phone2, card.phone3).forEachIndexed { index, phone ->
            if (phone.isNotBlank()) {
                val type = if (mobileType(phone, index == 0)) "TYPE=CELL" else "TYPE=WORK"
                lines += typedProp("TEL", type, escape(phone))
            }
        }
        if (card.fax.isNotBlank()) lines += typedProp("TEL", "TYPE=WORK,FAX", escape(card.fax))

        if (card.email.isNotBlank()) lines += line("EMAIL", escape(card.email))
        if (card.website.isNotBlank()) lines += line("URL", escape(card.website))
        if (card.address.isNotBlank()) {
            // ADR has seven subfields; a single address string goes into the street field.
            lines += line("ADR", ";;" + escape(card.address) + ";;;;")
        }

        lines += "END:VCARD"
        return lines.joinToString(CRLF) + CRLF
    }

    /** RFC 2426 escaping plus newline-injection protection (CR/LF become spaces). */
    private fun escape(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                ';' -> sb.append("\\;")
                ',' -> sb.append("\\,")
                '\n', '\r' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun typedProp(name: String, type: String, value: String): String =
        fold("$name;$type:$value")

    private fun line(name: String, value: String): String = fold("$name:$value")

    /**
     * RFC 2425 folding measured in UTF-8 bytes: physical lines are at most 75
     * bytes including the single leading continuation space, and codepoints are
     * never split across a fold.
     */
    private fun fold(line: String): String {
        if (line.toByteArray(Charsets.UTF_8).size <= MAX_LINE_BYTES) return line
        val segments = mutableListOf<String>()
        val segment = StringBuilder()
        var segmentBytes = 0
        var budget = MAX_LINE_BYTES
        var i = 0
        while (i < line.length) {
            val codePoint = String(Character.toChars(line.codePointAt(i)))
            val codePointBytes = codePoint.toByteArray(Charsets.UTF_8).size
            if (segmentBytes + codePointBytes > budget) {
                segments += segment.toString()
                segment.clear()
                segmentBytes = 0
                budget = MAX_LINE_BYTES - 1 // continuation lines count their leading space
            }
            segment.append(codePoint)
            segmentBytes += codePointBytes
            i += codePoint.length
        }
        if (segment.isNotEmpty()) segments += segment.toString()
        return segments.mapIndexed { index, part ->
            if (index == 0) part else " " + part
        }.joinToString(CRLF)
    }
}
