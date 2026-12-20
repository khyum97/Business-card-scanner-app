package kr.co.cardfolio.core

sealed interface SaveTarget {
    data object Book : SaveTarget
    data object Phone : SaveTarget
    data object Editor : SaveTarget
    data class Cloud(val type: String, val account: String) : SaveTarget
}

fun resolveDefault(saved: SaveTarget, available: List<SaveTarget.Cloud>): SaveTarget =
    if (saved is SaveTarget.Cloud && saved !in available) SaveTarget.Book else saved

val CardFields.phones: List<String>
    get() = listOf(phone1, phone2, phone3).filter { it.isNotBlank() }

val CardFields.primaryName: String
    get() = name.ifBlank { nameEn }

val CardFields.primaryTitle: String
    get() = title.ifBlank { titleEn }

val CardFields.displayName: String
    get() = primaryName.ifBlank { company }.ifBlank { phones.firstOrNull() ?: email }.ifBlank { "이름 없음" }

val CardFields.role: String
    get() = listOf(department, primaryTitle).filter { it.isNotBlank() }.joinToString(" · ")

private fun String.key() = lowercase().filterNot { it.isWhitespace() || it in "-.()" }

private val CHOSEONG_CHARS = charArrayOf(
    'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ',
    'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ',
)
private val CHOSEONG_SET = CHOSEONG_CHARS.toSet()

fun extractChoseong(text: String): String = buildString(text.length) {
    for (ch in text) {
        if (ch in '\uAC00'..'\uD7A3') {
            append(CHOSEONG_CHARS[(ch.code - 0xAC00) / 588])
        } else {
            append(ch.lowercaseChar())
        }
    }
}

private fun hasChoseongJamo(token: String): Boolean = token.any { it in CHOSEONG_SET }

/** Matches mixed Hangul syllable + choseong tokens (e.g. "김ㅁㅅ" matches "김민수"). */
private fun containsMixedChoseong(haystackKey: String, tokenKey: String): Boolean {
    if (tokenKey.length > haystackKey.length) return false
    for (start in 0..(haystackKey.length - tokenKey.length)) {
        var ok = true
        for (k in tokenKey.indices) {
            val tc = tokenKey[k]
            val hc = haystackKey[start + k]
            if (tc in CHOSEONG_SET) {
                val hInit = if (hc in '\uAC00'..'\uD7A3') CHOSEONG_CHARS[(hc.code - 0xAC00) / 588] else hc
                if (hInit != tc) {
                    ok = false
                    break
                }
            } else if (hc != tc) {
                ok = false
                break
            }
        }
        if (ok) return true
    }
    return false
}

private fun phoneDigitVariants(raw: String): List<String> {
    val d = raw.filter(Char::isDigit)
    if (d.isEmpty()) return emptyList()
    val out = mutableListOf(d)
    if (d.startsWith("82") && d.length >= 9) {
        val rest = d.removePrefix("82")
        out.add(if (rest.startsWith("0")) rest else "0$rest")
    } else if (d.startsWith("0082") && d.length >= 11) {
        val rest = d.removePrefix("0082")
        out.add(if (rest.startsWith("0")) rest else "0$rest")
    } else if (d.startsWith("0") && d.length >= 8) {
        out.add("82${d.drop(1)}")
    }
    return out
}

data class SearchMatch(
    val matched: Boolean,
    val matchedLine: String? = null,
    val source: MatchSource = MatchSource.FIELD,
)

enum class MatchSource { FIELD, TAG, MEMO, FRONT_OCR, BACK_OCR }

/** Precomputed search index per card so typing in LibraryPage stays O(N) with zero regex/OCR splitting. */
class EntrySearchIndex(entry: Entry) {
    private val mainRaw = listOf(
        entry.fields.name, entry.fields.nameEn, entry.fields.company, entry.fields.department,
        entry.fields.title, entry.fields.titleEn, entry.fields.phone1, entry.fields.phone2, entry.fields.phone3,
        entry.fields.fax, entry.fields.email, entry.fields.address, entry.fields.website,
    ).filter { it.isNotBlank() }
    val mainKeys: List<String> = mainRaw.map { it.key() }
    val phoneDigits: List<String> = listOf(entry.fields.phone1, entry.fields.phone2, entry.fields.phone3, entry.fields.fax)
        .flatMap { phoneDigitVariants(it) }
        .distinct()
    val tagLines: List<Pair<String, String>> = ContextTags.parse(entry.tags).map { it to it.key() }
    val memoLines: List<Pair<String, String>> = entry.fields.memo.lines()
        .map { it.trim() }.filter { it.isNotEmpty() }.map { it to it.key() }
    val frontOcrLines: List<Pair<String, String>> = stripBackOcr(entry.ocr).lines()
        .map { it.trim() }.filter { it.isNotEmpty() }.map { it to it.key() }
    val backOcrLines: List<Pair<String, String>> = extractBackOcr(entry.ocr).lines()
        .map { it.trim() }.filter { it.isNotEmpty() }.map { it to it.key() }
}

fun CardFields.matches(search: String): Boolean {
    val query = search.key()
    return query.isEmpty() || listOf(name, nameEn, company, department, title, titleEn, phone1, phone2, phone3,
        fax, email, address, website, memo).any { query in it.key() }
}

/**
 * Multi-token AND search across structured fields, Korean choseong/mixed initials
 * (e.g. "ㄱㅁㅅ" or "김ㅁㅅ"), +82/0 domestic phone equivalence, memo, front OCR, and
 * back OCR (returning the matching raw line for hidden hits).
 */
fun Entry.searchMatch(search: String, index: EntrySearchIndex = EntrySearchIndex(this)): SearchMatch {
    val tokens = search.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return SearchMatch(true)

    fun tokenMatchesKey(hayKey: String, rawLine: String, tokenKey: String, hasChoseong: Boolean, digitVariants: List<String>): Boolean {
        if (tokenKey in hayKey) return true
        if (hasChoseong && containsMixedChoseong(hayKey, tokenKey)) return true
        if (digitVariants.isNotEmpty()) {
            val lineVariants = phoneDigitVariants(rawLine)
            if (lineVariants.any { lv -> digitVariants.any { tv -> tv in lv } }) return true
        }
        return false
    }

    var snippet: String? = null
    var snippetSource = MatchSource.FIELD

    for (rawToken in tokens) {
        val tKey = rawToken.key()
        if (tKey.isEmpty()) continue
        val hasChoseong = hasChoseongJamo(tKey)
        val rawDigits = rawToken.filter(Char::isDigit)
        val isPhoneQuery = rawDigits.length >= 2 && rawToken.all { it.isDigit() || it in "+-.() " }
        val qDigitVariants = if (isPhoneQuery) phoneDigitVariants(rawToken) else emptyList()

        val inMain = index.mainKeys.any { mk ->
            tKey in mk || (hasChoseong && containsMixedChoseong(mk, tKey))
        } || (isPhoneQuery && index.phoneDigits.any { pd -> qDigitVariants.any { qd -> qd in pd } })
        if (inMain) continue

        val tagHit = index.tagLines.firstOrNull { (raw, key) ->
            tokenMatchesKey(key, raw, tKey, hasChoseong, qDigitVariants)
        }?.first
        if (tagHit != null) {
            if (snippet == null) {
                snippet = tagHit
                snippetSource = MatchSource.TAG
            }
            continue
        }

        val memoHit = index.memoLines.firstOrNull { (raw, key) ->
            tokenMatchesKey(key, raw, tKey, hasChoseong, qDigitVariants)
        }?.first
        if (memoHit != null) {
            if (snippet == null) {
                snippet = memoHit
                snippetSource = MatchSource.MEMO
            }
            continue
        }

        val backHit = index.backOcrLines.firstOrNull { (raw, key) ->
            tokenMatchesKey(key, raw, tKey, hasChoseong, qDigitVariants)
        }?.first
        if (backHit != null) {
            snippet = backHit
            snippetSource = MatchSource.BACK_OCR
            continue
        }

        val frontHit = index.frontOcrLines.firstOrNull { (raw, key) ->
            tokenMatchesKey(key, raw, tKey, hasChoseong, qDigitVariants)
        }?.first
        if (frontHit != null) {
            if (snippet == null) {
                snippet = frontHit
                snippetSource = MatchSource.FRONT_OCR
            }
            continue
        }

        return SearchMatch(false)
    }

    return SearchMatch(true, matchedLine = snippet, source = snippetSource)
}

// Only simple numbers reach the dialer. An OCR line may include arbitrary text or USSD codes.
private val dialPattern = Regex("""\+?[0-9]{3,15}""")
private val extension = Regex("""(?i)\s*(?:\(?내선|\(?ext\.?|x)\s*[:.]?\s*[0-9]+\)?$""")
fun dialNumber(value: String): String? = value.trim().replace(extension, "").key()
    .takeIf { dialPattern.matches(it) }

private fun String.phoneKey(): String? {
    val value = dialNumber(this) ?: return null
    val local = if (value.startsWith("+82")) "0" + value.drop(3).trimStart('0') else value
    return local.takeIf { it.length >= 7 }
}

private val koreanCell = Regex("""01[016789][0-9]{7,8}""")
fun mobileType(raw: String, first: Boolean): Boolean {
    val number = raw.phoneKey() ?: return first
    return if (number.startsWith('0') && !number.startsWith("00")) koreanCell.matches(number) else first
}

fun CardFields.overlaps(other: CardFields): Boolean {
    if (email.isNotBlank() && email.trim().equals(other.email.trim(), ignoreCase = true)) return true
    val keys = phones.mapNotNull { it.phoneKey() }
    return other.phones.any { it.phoneKey() in keys }
}

enum class DuplicateKind { NONE, EXACT_PERSON, COLLEAGUE }

private val extDigitsExtractRegex = Regex("""(?i)(?:\(?내선|\(?ext\.?|ex\.?|x)\s*[:.]?\s*(\d{1,5})\)?$""")
private val companyStripRegex = Regex("""(?i)(\(주\)|㈜|\[주]|주식회사|\(유\)|㈲|유한회사|co\.,?\s*ltd\.?|inc\.?|corp\.?|llc|ltd\.?)""")

private fun String.extractExt(): String =
    extDigitsExtractRegex.find(trim())?.groupValues?.get(1).orEmpty()

private fun String.companyNormKey(): String =
    lowercase().replace(companyStripRegex, "").filter { it.isLetterOrDigit() || it in '\uAC00'..'\uD7A3' }

private fun String.isMobileDigits(): Boolean {
    val key = phoneKey() ?: return false
    return koreanCell.matches(key)
}

/** Strict allow-list for confirmed Korean corporate/landline/main numbers (used in WORK preset). */
private fun String.isConfirmedWorkNumber(): Boolean {
    val key = phoneKey() ?: return false
    if (koreanCell.matches(key)) return false
    return formatKoreanPhoneDigits(key) != null
}

private fun samePersonName(a: String, b: String): Boolean {
    val ka = a.key()
    val kb = b.key()
    return ka.isNotEmpty() && kb.isNotEmpty() && ka == kb
}

/**
 * Distinguishes an exact duplicate person from a colleague who shares the same
 * company landline/main number (e.g. different extension or different person name).
 */
fun CardFields.matchDuplicate(other: CardFields): DuplicateKind {
    // Same email -> exact person
    if (email.isNotBlank() && other.email.isNotBlank() &&
        email.trim().equals(other.email.trim(), ignoreCase = true)
    ) return DuplicateKind.EXACT_PERSON

    // Same personal mobile number -> exact person
    val myMobiles = phones.filter { it.isMobileDigits() }.mapNotNull { it.phoneKey() }.toSet()
    val otherMobiles = other.phones.filter { it.isMobileDigits() }.mapNotNull { it.phoneKey() }.toSet()
    if (myMobiles.isNotEmpty() && otherMobiles.any { it in myMobiles }) return DuplicateKind.EXACT_PERSON

    // Landline / main-number comparison (preserving extensions!)
    val myLandlines = phones.filterNot { it.isMobileDigits() }.mapNotNull { p ->
        p.phoneKey()?.let { it to p.extractExt() }
    }
    val otherLandlines = other.phones.filterNot { it.isMobileDigits() }.mapNotNull { p ->
        p.phoneKey()?.let { it to p.extractExt() }
    }
    var foundColleague = false
    for ((mk, mExt) in myLandlines) {
        for ((ok, oExt) in otherLandlines) {
            if (mk != ok) continue
            val nameA = primaryName
            val nameB = other.primaryName
            val compA = company.companyNormKey()
            val compB = other.company.companyNormKey()
            val sameOrBlankCompany = compA.isEmpty() || compB.isEmpty() || compA == compB

            val sameExt = mExt == oExt
            val namesKnownAndSame = samePersonName(nameA, nameB)
            val namesKnownAndDifferent = nameA.isNotBlank() && nameB.isNotBlank() && !namesKnownAndSame
            when {
                // Require identity evidence: same extension + matching/blank name on same company, OR matching name.
                sameExt && !namesKnownAndDifferent && (sameOrBlankCompany || namesKnownAndSame) -> return DuplicateKind.EXACT_PERSON
                sameOrBlankCompany && (namesKnownAndDifferent || mExt != oExt) -> foundColleague = true
            }
        }
    }
    return if (foundColleague) DuplicateKind.COLLEAGUE else DuplicateKind.NONE
}

/** Shared landline/main-number label for UI display inside colleague hints. */
fun CardFields.sharedLandlineWith(other: CardFields): String? {
    val otherKeys = other.phones.filterNot { it.isMobileDigits() }.mapNotNull { it.phoneKey() }.toSet()
    return phones.firstOrNull { !it.isMobileDigits() && it.phoneKey() in otherKeys }
}

/** Share-scope presets for My Card QR and .vcf export (memo/photo/OCR are always excluded). */
enum class ShareScope(val id: String, val label: String, val desc: String) {
    ALL("all", "전체", "휴대폰·회사번호·이메일·주소 등 전부"),
    WORK("work", "전시회용", "회사·직함·회사번호·이메일만 (휴대폰 제외)"),
    CLIENT("client", "거래처용", "휴대폰·회사번호·이메일 포함 (주소 제외)"),
    BASIC("basic", "최소 정보", "이름·회사·직함·대표 연락처 1개만");

    companion object {
        fun fromId(id: String?): ShareScope = entries.firstOrNull { it.id == id } ?: ALL
    }
}

/** Tracks persisted vs selected ShareScope so consecutive failed writes never widen to an unsaved choice. */
class ShareScopeTracker(initial: ShareScope) {
    var persisted: ShareScope = initial
        private set
    var current: ShareScope = initial
        private set
    private var seq = 0L

    fun select(scope: ShareScope): Long {
        current = scope
        return ++seq
    }

    fun onWriteResult(ticket: Long, scope: ShareScope, saved: Boolean): Boolean {
        if (saved) {
            persisted = scope
            return false
        }
        if (ticket == seq) {
            current = persisted
            return true
        }
        return false
    }
}

fun CardFields.forShare(scope: ShareScope): CardFields {
    val clean = copy(memo = "")
    return when (scope) {
        ShareScope.ALL -> clean
        ShareScope.WORK -> {
            // Allow-list only confirmed Korean landline/main work numbers (blocks 010 and unknown foreign mobiles).
            val workPhones = clean.phones.filter { it.isConfirmedWorkNumber() }
            clean.copy(
                phone1 = workPhones.getOrNull(0).orEmpty(),
                phone2 = workPhones.getOrNull(1).orEmpty(),
                phone3 = workPhones.getOrNull(2).orEmpty(),
                fax = "",
                address = "",
                website = "",
            )
        }
        ShareScope.CLIENT -> clean.copy(address = "")
        ShareScope.BASIC -> {
            val singlePhone = clean.phones.firstOrNull().orEmpty()
            clean.copy(
                department = "",
                phone1 = singlePhone,
                phone2 = "",
                phone3 = "",
                fax = "",
                email = if (singlePhone.isBlank()) clean.email else "",
                address = "",
                website = "",
            )
        }
    }
}

fun CardFields.excludedLabels(scope: ShareScope): List<String> {
    val scoped = forShare(scope)
    return buildList {
        val origMobiles = phones.count { it.isMobileDigits() }
        val keptMobiles = scoped.phones.count { it.isMobileDigits() }
        val origNonMobiles = phones.size - origMobiles
        val keptNonMobiles = scoped.phones.size - keptMobiles
        if (origMobiles > keptMobiles) add("휴대폰")
        if (origNonMobiles > keptNonMobiles) add("추가 번호")
        if (department.isNotBlank() && scoped.department.isBlank()) add("부서")
        if (fax.isNotBlank() && scoped.fax.isBlank()) add("팩스")
        if (email.isNotBlank() && scoped.email.isBlank()) add("이메일")
        if (address.isNotBlank() && scoped.address.isBlank()) add("주소")
        if (website.isNotBlank() && scoped.website.isBlank()) add("웹사이트")
    }
}

private val krMobilePrefixes = setOf("010", "011", "016", "017", "018", "019")
private val krAreaCodes = setOf("031", "032", "033", "041", "042", "043", "044", "051", "052", "053", "054", "055", "061", "062", "063", "064")
private val krSpecialPrefixes = setOf("070", "080", "060", "030", "050")
private val kr4DigitPrefixes = setOf("0502", "0503", "0504", "0505", "0506", "0507", "0508")
private val krRepPrefixes = setOf("15", "16", "18")
private val phoneExtParenRegex = Regex("""\s*\(\s*(내선|ext\.?|ex\.?)\s*[:.]?\s*(\d{1,5})\s*\)$""", RegexOption.IGNORE_CASE)
private val phoneExtInlineRegex = Regex("""\s+(내선|ext\.?|ex\.?)\s*[:.]?\s*(\d{1,5})$""", RegexOption.IGNORE_CASE)
private val phoneRangeTailRegex = Regex("""\s*~\s*\d{1,4}$""")
private val phoneSepRunRegex = Regex("""[\s.\-()]+""")
private val phoneMultiDashRegex = Regex("""-{2,}""")

fun formatKoreanPhoneDigits(digits: String): String? = when {
    digits.startsWith("02") && digits.length == 9 ->
        "02-${digits.substring(2, 5)}-${digits.substring(5)}"
    digits.startsWith("02") && digits.length == 10 ->
        "02-${digits.substring(2, 6)}-${digits.substring(6)}"
    digits.length == 11 && digits.substring(0, 3) in krMobilePrefixes ->
        "${digits.substring(0, 3)}-${digits.substring(3, 7)}-${digits.substring(7)}"
    digits.length == 10 && digits.substring(0, 3) in krMobilePrefixes ->
        "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
    digits.length == 12 && digits.substring(0, 4) in kr4DigitPrefixes ->
        "${digits.substring(0, 4)}-${digits.substring(4, 8)}-${digits.substring(8)}"
    digits.length == 11 && digits.substring(0, 4) in kr4DigitPrefixes ->
        "${digits.substring(0, 4)}-${digits.substring(4, 7)}-${digits.substring(7)}"
    digits.length == 11 && digits.substring(0, 3) in krAreaCodes ->
        "${digits.substring(0, 3)}-${digits.substring(3, 7)}-${digits.substring(7)}"
    digits.length == 10 && digits.substring(0, 3) in krAreaCodes ->
        "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
    digits.length == 11 && digits.substring(0, 3) in krSpecialPrefixes ->
        "${digits.substring(0, 3)}-${digits.substring(3, 7)}-${digits.substring(7)}"
    digits.length == 10 && digits.substring(0, 3) in krSpecialPrefixes ->
        "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
    digits.length == 8 && digits.substring(0, 2) in krRepPrefixes ->
        "${digits.substring(0, 4)}-${digits.substring(4)}"
    else -> null
}

private val krParenIntlRegex = Regex("""^\(82[-.\s]?0?([1-9]\d?)\)[-.\s]*(\d{3,4})[-.\s]?(\d{4})$""")

/**
 * Standardize Korean numbers to hyphenated form (e.g. 010-1234-5678, 02-555-1234, 1588-1234),
 * converting +82/0082/(82-xx) prefixes, preserving extensions, and tidying non-KR international separators.
 */
fun formatPhoneNumber(raw: String): String {
    if (raw.isBlank()) return ""
    var body = buildString(raw.length) {
        for (ch in raw.trim()) {
            when (ch) {
                in '\uFF01'..'\uFF5E' -> append((ch.code - 0xFEE0).toChar())
                '\u2013', '\u2014', '\u2212', '\u2010', '\u2011', '\u2015' -> append('-')
                '\u00A0', '\u3000', '\t' -> append(' ')
                else -> append(ch)
            }
        }
    }.replace(Regex("[ ]{2,}"), " ").trim()

    var extSuffix = ""
    phoneExtParenRegex.find(body)?.let { m ->
        val label = if (m.groupValues[1].equals("내선", ignoreCase = true)) "내선" else "ext."
        extSuffix = " ($label ${m.groupValues[2]})"
        body = body.substring(0, m.range.first).trimEnd()
    } ?: phoneExtInlineRegex.find(body)?.let { m ->
        val label = if (m.groupValues[1].equals("내선", ignoreCase = true)) "내선" else "ext."
        extSuffix = " $label ${m.groupValues[2]}"
        body = body.substring(0, m.range.first).trimEnd()
    }
    phoneRangeTailRegex.find(body)?.let { m ->
        body = body.substring(0, m.range.first).trimEnd()
    }

    krParenIntlRegex.matchEntire(body)?.let { m ->
        val local = "0${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}"
        formatKoreanPhoneDigits(local)?.let { return it + extSuffix }
    }

    // Only treat the body as a phone if it consists solely of phone characters.
    if (body.any { !(it.isDigit() || it in "+-.() ") }) {
        return raw.trim().replace(Regex("[ ]{2,}"), " ")
    }
    val digits = body.filter(Char::isDigit)
    if (digits.length < 7) return raw.trim().replace(Regex("[ ]{2,}"), " ")

    val isPlus = body.startsWith("+")
    val is00 = body.startsWith("00")
    if ((isPlus && digits.startsWith("82")) || (is00 && digits.startsWith("0082"))) {
        val rest = if (isPlus) digits.removePrefix("82") else digits.removePrefix("0082")
        val local = if (rest.startsWith("0")) rest else "0$rest"
        formatKoreanPhoneDigits(local)?.let { return it + extSuffix }
    }
    if (!isPlus && !is00) {
        val compactDash = body.replace(" ", "").replace('.', '-')
        val groups = compactDash.split('-').filter { it.isNotEmpty() }
        val looksTruncated343 = groups.size == 3 &&
            groups[0].length == 3 && groups[1].length == 4 && groups[2].length == 3 &&
            digits.startsWith("0") && !digits.startsWith("02")
        if (looksTruncated343) return compactDash + extSuffix
        formatKoreanPhoneDigits(digits)?.let { return it + extSuffix }
    }
    if (isPlus || is00) {
        val cleaned = body.replace(phoneSepRunRegex, "-")
            .replace(phoneMultiDashRegex, "-")
            .trim('-')
        return cleaned + extSuffix
    }
    return body + extSuffix
}

fun CardFields.trimmed() = CardFields(
    name = name.trim(),
    company = company.trim(),
    department = department.trim(),
    title = title.trim(),
    phone1 = formatPhoneNumber(phone1),
    phone2 = formatPhoneNumber(phone2),
    phone3 = formatPhoneNumber(phone3),
    fax = formatPhoneNumber(fax),
    email = email.trim(),
    address = address.trim(),
    website = website.trim(),
    memo = memo.trim(),
    nameEn = nameEn.trim(),
    titleEn = titleEn.trim(),
)

const val BACK_OCR_MARKER = "[뒷면]"

fun stripBackOcr(current: String): String {
    val trimmed = current.trimEnd()
    return when {
        trimmed.startsWith(BACK_OCR_MARKER) -> ""
        "\n\n$BACK_OCR_MARKER" in trimmed -> trimmed.substringBefore("\n\n$BACK_OCR_MARKER").trimEnd()
        "\n$BACK_OCR_MARKER" in trimmed -> trimmed.substringBefore("\n$BACK_OCR_MARKER").trimEnd()
        else -> trimmed
    }
}

fun extractBackOcr(current: String): String = when {
    current.startsWith(BACK_OCR_MARKER) -> current.removePrefix(BACK_OCR_MARKER).trim()
    "\n\n$BACK_OCR_MARKER" in current -> current.substringAfter("\n\n$BACK_OCR_MARKER").trim()
    "\n$BACK_OCR_MARKER" in current -> current.substringAfter("\n$BACK_OCR_MARKER").trim()
    else -> ""
}

fun mergeBackOcr(current: String, backText: String): String {
    val front = stripBackOcr(current)
    val back = backText.trim()
    if (back.isEmpty()) return front
    return if (front.isEmpty()) "$BACK_OCR_MARKER\n$back" else "$front\n\n$BACK_OCR_MARKER\n$back"
}

/** Fill only currently blank fields from another parsed side (e.g. card back), never overwriting memo or existing values. */
fun CardFields.fillBlanksFrom(other: CardFields): CardFields {
    val usedKeys = (phones + fax).mapNotNull { it.phoneKey() }.toMutableSet()
    val extras = other.phones.filter { candidate ->
        val key = candidate.phoneKey()
        key == null || usedKeys.add(key)
    }
    var extraIdx = 0
    fun fillPhone(current: String): String =
        current.ifBlank { extras.getOrNull(extraIdx++).orEmpty() }
    val nextFax = fax.ifBlank {
        val candidate = other.fax
        val key = candidate.phoneKey()
        if (candidate.isNotBlank() && (key == null || key !in usedKeys)) candidate else ""
    }
    return copy(
        name = name.ifBlank { other.name },
        nameEn = nameEn.ifBlank { other.nameEn },
        company = company.ifBlank { other.company },
        department = department.ifBlank { other.department },
        title = title.ifBlank { other.title },
        titleEn = titleEn.ifBlank { other.titleEn },
        phone1 = fillPhone(phone1),
        phone2 = fillPhone(phone2),
        phone3 = fillPhone(phone3),
        fax = nextFax,
        email = email.ifBlank { other.email },
        address = address.ifBlank { other.address },
        website = website.ifBlank { other.website },
    )
}

fun CardFields.countFilledDifference(before: CardFields): Int = listOf(
    before.name to name, before.nameEn to nameEn, before.company to company,
    before.department to department, before.title to title, before.titleEn to titleEn,
    before.phone1 to phone1, before.phone2 to phone2, before.phone3 to phone3,
    before.fax to fax, before.email to email, before.address to address, before.website to website
).count { (oldVal, newVal) -> oldVal.isBlank() && newVal.isNotBlank() }

/**
 * Pure helper for 1-second meeting context tags stored on Entry (never exported to VCard/QR/Contacts).
 */
object ContextTags {
    const val MAX_TAGS = 10
    const val MAX_TAG_LENGTH = 20
    const val MAX_PRESETS = 30
    val PRESETS: List<String> = listOf("전시회", "미팅", "소개", "거래처", "협력사", "컨퍼런스", "지인")
    private val splitRegex = Regex("""[,;\n\r#]+""")
    private val spaceRunRegex = Regex("""\s+""")

    fun clean(raw: String): String = raw
        .replace(splitRegex, " ")
        .replace(spaceRunRegex, " ")
        .trim()
        .take(MAX_TAG_LENGTH)
        .trim()

    fun parse(raw: String, maxCount: Int = MAX_TAGS): List<String> {
        if (raw.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>(minOf(maxCount, 16))
        for (part in raw.split(splitRegex)) {
            val cleaned = part.replace(spaceRunRegex, " ").trim().take(MAX_TAG_LENGTH).trim()
            if (cleaned.isEmpty()) continue
            if (seen.add(cleaned.lowercase()) && result.size < maxCount) {
                result.add(cleaned)
            }
        }
        return result
    }

    fun format(tags: List<String>, maxCount: Int = MAX_TAGS): String =
        parse(tags.joinToString(","), maxCount).joinToString(", ")

    fun parsePresets(raw: String): List<String> {
        val defaultKeys = PRESETS.map { it.lowercase() }.toSet()
        return parse(raw, maxCount = MAX_PRESETS).filterNot { it.lowercase() in defaultKeys }
    }

    fun formatPresets(presets: List<String>): String {
        val defaultKeys = PRESETS.map { it.lowercase() }.toSet()
        return format(presets.filterNot { it.lowercase() in defaultKeys }, maxCount = MAX_PRESETS)
    }

    fun addPreset(current: List<String>, rawInput: String): List<String>? {
        val defaultKeys = PRESETS.map { it.lowercase() }.toSet()
        val additions = parse(rawInput, maxCount = MAX_PRESETS).filterNot { it.lowercase() in defaultKeys }
        if (additions.isEmpty()) return current
        val merged = LinkedHashMap<String, String>()
        current.forEach { merged[it.lowercase()] = it }
        for (item in additions) {
            val key = item.lowercase()
            if (key in merged) continue
            if (merged.size >= MAX_PRESETS) return null
            merged[key] = item
        }
        return merged.values.toList()
    }

    fun removePreset(current: List<String>, tag: String): List<String> {
        val target = clean(tag).lowercase()
        return current.filterNot { it.lowercase() == target }
    }

    fun has(raw: String, tag: String): Boolean {
        val target = clean(tag).lowercase()
        return target.isNotEmpty() && parse(raw).any { it.lowercase() == target }
    }

    /** Returns updated formatted tag string, or null if adding would exceed MAX_TAGS. */
    fun toggle(raw: String, tag: String): String? {
        val cleaned = clean(tag)
        if (cleaned.isEmpty()) return raw
        val current = parse(raw)
        val idx = current.indexOfFirst { it.equals(cleaned, ignoreCase = true) }
        return if (idx >= 0) {
            format(current.filterIndexed { i, _ -> i != idx })
        } else {
            if (current.size >= MAX_TAGS) null
            else format(current + cleaned)
        }
    }

    /** Returns updated formatted tag string (supporting comma/# separated multi-add), or null if cap exceeded. */
    fun add(raw: String, input: String): String? {
        val additions = parse(input, maxCount = MAX_TAGS + 1)
        if (additions.isEmpty()) return format(parse(raw))
        val current = parse(raw).toMutableList()
        for (tag in additions) {
            if (current.any { it.equals(tag, ignoreCase = true) }) continue
            if (current.size >= MAX_TAGS) return null
            current.add(tag)
        }
        return format(current)
    }

    /** Custom tags used across cards, ordered by frequency (excluding built-in PRESETS). */
    fun recentCustom(entries: List<Entry>, limit: Int = 10): List<String> {
        val presetKeys = PRESETS.map { it.lowercase() }.toSet()
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (entry in entries) {
            for (tag in parse(entry.tags)) {
                val key = tag.lowercase()
                if (key in presetKeys) continue
                val prev = counts[key]
                counts[key] = (prev?.first ?: tag) to ((prev?.second ?: 0) + 1)
            }
        }
        return counts.values.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    /** All active tags across cards for LibraryPage filtering, ordered by frequency. */
    fun usedByFrequency(entries: List<Entry>): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (entry in entries) {
            for (tag in parse(entry.tags)) {
                val key = tag.lowercase()
                val prev = counts[key]
                counts[key] = (prev?.first ?: tag) to ((prev?.second ?: 0) + 1)
            }
        }
        return counts.values.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
    }
}
