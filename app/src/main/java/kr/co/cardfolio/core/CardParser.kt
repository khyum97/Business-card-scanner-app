package kr.co.cardfolio.core

import java.util.Locale

data class OcrSuggestions(
    val names: List<String> = emptyList(),
    val namesEn: List<String> = emptyList(),
    val companies: List<String> = emptyList(),
    val departments: List<String> = emptyList(),
    val titles: List<String> = emptyList(),
    val titlesEn: List<String> = emptyList(),
    val phones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
    val addresses: List<String> = emptyList(),
    val websites: List<String> = emptyList(),
    val all: List<String> = emptyList(),
)

object CardParser {

    fun suggestions(text: String, parsed: CardFields = parse(text)): OcrSuggestions {
        if (text.isBlank()) return OcrSuggestions()
        val lines = preprocessLines(text).filterNot { it.working.trim() == BACK_OCR_MARKER }
        if (lines.isEmpty()) return OcrSuggestions()

        val allEmails = mutableListOf<String>()
        val allWebsites = mutableListOf<String>()
        val allPhones = mutableListOf<PhoneCandidate>()
        val allFaxes = mutableListOf<PhoneCandidate>()
        val addressLines = mutableListOf<String>()
        val koNames = mutableListOf<String>()
        val enNames = mutableListOf<String>()
        val companies = mutableListOf<String>()
        val departments = mutableListOf<String>()
        val titles = mutableListOf<String>()
        val rawSegments = mutableListOf<String>()

        fun addUnique(target: MutableList<String>, raw: String) {
            val v = normalizeSpaces(raw)
            if (v.isNotBlank() && !isNoiseOnly(v) && target.none { it.equals(v, ignoreCase = false) }) {
                target.add(v)
            }
        }

        // Seed from parsed values first (Korean-first defaults already applied by parse()).
        addUnique(koNames, parsed.name)
        addUnique(enNames, parsed.nameEn)
        addUnique(companies, parsed.company)
        parsed.department.split('/').forEach { addUnique(departments, it) }
        parsed.title.split('/').forEach { addUnique(titles, it) }
        parsed.titleEn.split('/').forEach { addUnique(titles, it) }
        addUnique(addressLines, parsed.address)

        for (line in lines) {
            val original = cleanDanglingSeparators(line.working)
            if (original.isNotBlank()) addUnique(rawSegments, original)
            for (part in splitStrongSeparators(line.working)) {
                val cleaned = cleanDanglingSeparators(part)
                if (cleaned.isNotBlank()) addUnique(rawSegments, cleaned)
            }

            // Collect ALL emails (not just first).
            var emailWork = line.working
            while (true) {
                val found = extractEmail(emailWork) ?: break
                addUnique(allEmails, found.value)
                emailWork = removeSpan(emailWork, found.start, found.end)
            }

            // Collect ALL websites (not just first).
            var webWork = emailWork
            while (true) {
                val found = extractWebsite(webWork) ?: break
                addUnique(allWebsites, found.value)
                webWork = removeSpan(webWork, found.start, found.end)
            }

            // Collect ALL phone and fax numbers (not capped at 3).
            val numRes = extractNumbersFromLine(webWork)
            if (numRes.matchedAny) {
                allPhones.addAll(numRes.phones)
                allFaxes.addAll(numRes.faxes)
            }

            // Classify remaining pieces into field-specific buckets.
            val cleanRest = cleanDanglingSeparators(numRes.remaining)
            for (pipePart in splitStrongSeparators(cleanRest)) {
                val piece = cleanDanglingSeparators(pipePart)
                if (piece.isBlank() || isNoiseOnly(piece)) continue
                val addrStart = PRIMARY_ADDRESS_LABEL_REGEX.find(piece)?.let { normalizeSpaces(piece.substring(it.range.last + 1)) }
                    ?: SECONDARY_ADDRESS_LABEL_REGEX.find(piece)?.let { normalizeSpaces(piece.substring(it.range.last + 1)) }
                if (addrStart != null && addrStart.isNotBlank()) addUnique(addressLines, addrStart)
                else if (looksLikeKoreanAddress(piece) || looksLikeEnglishAddress(piece)) addUnique(addressLines, piece)

                val labeled = parseExplicitLabel(piece)
                if (labeled != null) {
                    when (labeled.kind) {
                        LabelKind.NAME -> {
                            val norm = normalizeExtractedName(labeled.value)
                            if (norm.any(::isHangulSyllable)) addUnique(koNames, norm) else addUnique(enNames, norm)
                        }
                        LabelKind.COMPANY, LabelKind.AFFILIATION -> addUnique(companies, labeled.value)
                        LabelKind.DEPARTMENT -> addUnique(departments, labeled.value)
                        LabelKind.TITLE -> addUnique(titles, labeled.value)
                    }
                    continue
                }

                parseKoreanWithEnglishAlias(piece)?.let {
                    addUnique(koNames, it.koreanCollapsed)
                    addUnique(enNames, it.englishAlias)
                }
                parseEnglishWithKoreanAlias(piece)?.let {
                    addUnique(koNames, it.koreanCollapsed)
                    addUnique(enNames, it.englishAlias)
                }

                for (sub in splitRoleSubSeparators(piece)) {
                    val item = cleanDanglingSeparators(sub)
                    if (item.isBlank() || isNoiseOnly(item)) continue
                    splitInlineCompanyAndRemainder(item)?.let { (comp, rem) ->
                        addUnique(companies, comp)
                        parseRoleAndName(rem)?.let { rn ->
                            if (rn.isKoreanName) addUnique(koNames, rn.name) else addUnique(enNames, rn.name)
                            addUnique(departments, rn.department)
                            addUnique(titles, rn.title)
                        }
                    }
                    if (hasCorporateMarker(item) || looksLikeCompanyNoun(item)) addUnique(companies, item)
                    splitCombinedDeptTitle(item)?.let { (d, t) ->
                        addUnique(departments, d)
                        addUnique(titles, t)
                    }
                    parseRoleAndName(item)?.let { rn ->
                        if (rn.isKoreanName) addUnique(koNames, rn.name) else addUnique(enNames, rn.name)
                        addUnique(departments, rn.department)
                        addUnique(titles, rn.title)
                    }
                    parseDepartmentAndTitle(item)?.let { (d, t) ->
                        addUnique(departments, d)
                        addUnique(titles, t)
                    }
                    // Parenthetical bilingual titles like "대표이사 (CEO)" or "CEO (대표이사)"
                    BILINGUAL_PAREN_REGEX.matchEntire(item)?.let { pm ->
                        val a = normalizeSpaces(pm.groupValues[1])
                        val b = normalizeSpaces(pm.groupValues[2])
                        if (isTitleOnly(a) && isTitleOnly(b)) {
                            addUnique(titles, a)
                            addUnique(titles, b)
                        }
                    }
                    if (isTitleOnly(item)) addUnique(titles, item)
                    if (isStrictDepartment(item)) addUnique(departments, item)
                    collapseSpacedHangulName(item)?.let { ko ->
                        if (isLikelyKoreanName(ko, allowTwoChar = true)) addUnique(koNames, ko)
                    }
                    if (isLikelyEnglishName(item)) addUnique(enNames, item)
                    if (!hasCorporateMarker(item) && !isSlogan(item) && !isBoilerplateOrLicenseOnly(item) &&
                        !isStandaloneContactLabelOnly(item) &&
                        !isTitleOnly(item) && !isStrictDepartment(item) && item.length in 2..32 &&
                        !looksLikeKoreanAddress(item) && !looksLikeEnglishAddress(item)
                    ) {
                        addUnique(companies, item)
                    }
                }
            }
        }

        val phoneList = mutableListOf<String>()
        listOf(parsed.phone1, parsed.phone2, parsed.phone3).forEach { addUnique(phoneList, it) }
        deduplicateNumbers(allPhones).sortedByDescending { it.isMobile }.forEach { addUnique(phoneList, it.formatted) }
        addUnique(phoneList, parsed.fax)
        deduplicateNumbers(allFaxes).forEach { addUnique(phoneList, it.formatted) }

        val emailList = mutableListOf<String>()
        addUnique(emailList, parsed.email)
        allEmails.forEach { addUnique(emailList, it) }

        val webList = mutableListOf<String>()
        addUnique(webList, parsed.website)
        allWebsites.forEach { addUnique(webList, it) }

        val nameList = mutableListOf<String>()
        koNames.forEach { addUnique(nameList, it) }
        enNames.forEach { addUnique(nameList, it) }

        val nameEnList = mutableListOf<String>()
        enNames.forEach { addUnique(nameEnList, it) }
        koNames.forEach { addUnique(nameEnList, it) }

        val titleKoList = mutableListOf<String>()
        val titleEnList = mutableListOf<String>()
        val koTitleParts = titles.filter { it.any(::isHangulSyllable) }
        val enTitleParts = titles.filterNot { it.any(::isHangulSyllable) }
        koTitleParts.forEach { addUnique(titleKoList, it) }
        enTitleParts.forEach { addUnique(titleKoList, it) }
        enTitleParts.forEach { addUnique(titleEnList, it) }
        koTitleParts.forEach { addUnique(titleEnList, it) }

        // Keep Korean entries ahead when ranking companies too.
        val companyList = (companies.filter { it.any(::isHangulSyllable) } +
            companies.filterNot { it.any(::isHangulSyllable) }).distinct()

        val allPool = mutableListOf<String>()
        listOf(
            nameList, companyList, departments, titleKoList, phoneList, emailList, addressLines, webList, rawSegments
        ).forEach { group -> group.forEach { addUnique(allPool, it) } }

        return OcrSuggestions(
            names = nameList,
            namesEn = nameEnList,
            companies = companyList,
            departments = departments,
            titles = titleKoList,
            titlesEn = titleEnList,
            phones = phoneList,
            emails = emailList,
            addresses = addressLines,
            websites = webList,
            all = allPool,
        )
    }

    fun parse(text: String): CardFields {
        if (text.isBlank()) return CardFields()

        val lines = preprocessLines(text).filterNot { it.working.trim() == BACK_OCR_MARKER }
        if (lines.isEmpty()) return CardFields()

        // 1. Extract and strip emails first so domains never leak into website/company/name.
        var email = ""
        for (line in lines) {
            while (true) {
                val found = extractEmail(line.working) ?: break
                if (email.isEmpty()) email = found.value
                line.working = removeSpan(line.working, found.start, found.end)
                line.hadContact = true
            }
        }

        // 2. Extract and strip websites (avoid Co., Ltd., email leftovers, numeric dates).
        val websites = mutableListOf<String>()
        for (line in lines) {
            while (true) {
                val found = extractWebsite(line.working) ?: break
                websites.add(found.value)
                line.working = removeSpan(line.working, found.start, found.end)
                line.hadContact = true
            }
        }
        val website = selectBestWebsite(websites)

        // 3. Extract and strip phone and fax numbers (handling T/F, +82, OCR quirks, dedup, mobiles first).
        val rawPhones = mutableListOf<PhoneCandidate>()
        val rawFaxes = mutableListOf<PhoneCandidate>()
        for (line in lines) {
            val res = extractNumbersFromLine(line.working)
            if (res.matchedAny) {
                rawPhones.addAll(res.phones)
                rawFaxes.addAll(res.faxes)
                line.working = res.remaining
                line.hadContact = true
            }
            // Strip boilerplate (e.g. "ISO 9001") per pipe segment so adjacent address/contact columns survive.
            if (line.working.isNotBlank()) {
                val pipeParts = splitStrongSeparators(line.working)
                if (pipeParts.size > 1) {
                    val kept = pipeParts.filterNot { isBoilerplateOrLicenseOnly(it) }
                    line.working = kept.joinToString(" | ")
                    if (kept.isEmpty()) line.ignored = true
                } else if (isBoilerplateOrLicenseOnly(line.working)) {
                    line.ignored = true
                }
            }
        }
        val dedupedPhones = deduplicateNumbers(rawPhones)
            .sortedByDescending { it.isMobile }
        val dedupedFaxes = deduplicateNumbers(rawFaxes)

        // 4. Clean dangling punctuation after contact stripping.
        for (line in lines) {
            line.working = cleanDanglingSeparators(line.working)
        }

        // 5. Extract addresses (with continuation lines and secondary branch protection).
        val addressResult = extractAddress(lines)

        // 6. Split remaining unconsumed lines into candidate segments.
        val segments = mutableListOf<TextSegment>()
        for (line in lines) {
            if (line.ignored || line.working.isBlank()) continue
            val parts = splitStrongSeparators(line.working)
            for (part in parts) {
                val cleaned = cleanDanglingSeparators(part)
                if (cleaned.isNotBlank() && !isBoilerplateOrLicenseOnly(cleaned) && !isNoiseOnly(cleaned)) {
                    segments.add(TextSegment(lineIndex = line.index, text = cleaned))
                }
            }
        }

        var name = ""
        var company = ""
        var department = ""
        var title = ""
        val companyCandidates = mutableListOf<ScoredCandidate>()
        val koreanNameCandidates = mutableListOf<ScoredCandidate>()
        val englishNameCandidates = mutableListOf<ScoredCandidate>()
        val deptParts = mutableListOf<String>()
        val titleParts = mutableListOf<String>()

        fun addDept(value: String) {
            val v = normalizeSpaces(value)
            if (v.isNotBlank() && deptParts.none { it.equals(v, ignoreCase = true) }) {
                deptParts.add(v)
            }
        }

        fun addTitle(value: String) {
            val raw = normalizeSpaces(value)
            if (raw.isBlank()) return
            // Split parenthetical bilingual titles like "대표이사 (CEO)" or "CEO (대표이사)".
            val paren = BILINGUAL_PAREN_REGEX.matchEntire(raw)
            if (paren != null) {
                val a = normalizeSpaces(paren.groupValues[1])
                val b = normalizeSpaces(paren.groupValues[2])
                if (isTitleOnly(a) && isTitleOnly(b)) {
                    if (titleParts.none { it.equals(a, ignoreCase = true) }) titleParts.add(a)
                    if (titleParts.none { it.equals(b, ignoreCase = true) }) titleParts.add(b)
                    return
                }
            }
            if (titleParts.none { it.equals(raw, ignoreCase = true) }) {
                titleParts.add(raw)
            }
        }

        // 6a. Handle explicitly labeled fields first.
        for (seg in segments) {
            if (seg.consumed) continue
            val labeled = parseExplicitLabel(seg.text) ?: continue
            seg.consumed = true
            when (labeled.kind) {
                LabelKind.NAME -> {
                    val koAlias = parseKoreanWithEnglishAlias(labeled.value) ?: parseEnglishWithKoreanAlias(labeled.value)
                    if (koAlias != null) {
                        koreanNameCandidates.add(ScoredCandidate(koAlias.koreanCollapsed, 260, seg.lineIndex, isLabeled = true))
                        englishNameCandidates.add(ScoredCandidate(koAlias.englishAlias, 220, seg.lineIndex, isLabeled = true))
                    } else {
                        val norm = normalizeExtractedName(labeled.value)
                        if (norm.isNotBlank()) {
                            if (norm.any(::isHangulSyllable)) {
                                koreanNameCandidates.add(ScoredCandidate(norm, 260, seg.lineIndex, isLabeled = true))
                            } else {
                                englishNameCandidates.add(ScoredCandidate(norm, 220, seg.lineIndex, isLabeled = true))
                            }
                        }
                    }
                }
                LabelKind.COMPANY -> {
                    val v = normalizeSpaces(labeled.value)
                    if (v.isNotBlank()) {
                        companyCandidates.add(ScoredCandidate(v, 200, seg.lineIndex, isLabeled = true))
                    }
                }
                LabelKind.DEPARTMENT -> addDept(labeled.value)
                LabelKind.TITLE -> addTitle(labeled.value)
                LabelKind.AFFILIATION -> {
                    val v = normalizeSpaces(labeled.value)
                    if (hasCorporateMarker(v) || (looksLikeCompanyNoun(v) && !isStrictDepartment(v))) {
                        companyCandidates.add(ScoredCandidate(v, 140, seg.lineIndex, isLabeled = true))
                    } else if (isStrictDepartment(v)) {
                        addDept(v)
                    } else if (v.isNotBlank()) {
                        companyCandidates.add(ScoredCandidate(v, 80, seg.lineIndex, isLabeled = true))
                    }
                }
            }
        }

        // 6b. Split inline corporate-marked company prefix + role/name (e.g. "(주)미래테크 대표이사 김철수").
        val expandedSegments = mutableListOf<TextSegment>()
        for (seg in segments) {
            if (seg.consumed) continue
            val split = splitInlineCompanyAndRemainder(seg.text)
            if (split != null) {
                seg.consumed = true
                companyCandidates.add(ScoredCandidate(split.first, scoreCompanyCandidate(split.first, seg.lineIndex), seg.lineIndex, hasCorpMarker = true))
                val remParts = splitRoleSubSeparators(split.second)
                for (p in remParts) {
                    val cleaned = cleanDanglingSeparators(p)
                    if (cleaned.isNotBlank()) expandedSegments.add(TextSegment(seg.lineIndex, cleaned))
                }
            } else {
                val remParts = splitRoleSubSeparators(seg.text)
                if (remParts.size > 1) {
                    seg.consumed = true
                    for (p in remParts) {
                        val cleaned = cleanDanglingSeparators(p)
                        if (cleaned.isNotBlank()) expandedSegments.add(TextSegment(seg.lineIndex, cleaned))
                    }
                } else {
                    expandedSegments.add(seg)
                }
            }
        }

        // 6c. Classify remaining segments into role+name, dept+title, company, or name candidates.
        for (seg in expandedSegments) {
            if (seg.consumed) continue
            val textVal = seg.text
            if (isBoilerplateOrLicenseOnly(textVal) || isSlogan(textVal) ||
                isStandaloneContactLabelOnly(textVal) || isNoiseOnly(textVal)
            ) {
                seg.consumed = true
                continue
            }

            // Corporate-marked segment always goes to company.
            if (hasCorporateMarker(textVal)) {
                seg.consumed = true
                companyCandidates.add(
                    ScoredCandidate(
                        textVal,
                        scoreCompanyCandidate(textVal, seg.lineIndex),
                        seg.lineIndex,
                        hasCorpMarker = true,
                    ),
                )
                continue
            }

            // Strip parenthetical alias in either order: "남 궁 현 우 (Hyunwoo Namgung)" or "Hyunwoo Namgung (남궁현우)"
            val koWithEnAlias = parseKoreanWithEnglishAlias(textVal) ?: parseEnglishWithKoreanAlias(textVal)
            if (koWithEnAlias != null) {
                if (isLikelyKoreanName(koWithEnAlias.koreanCollapsed, allowTwoChar = false)) {
                    koreanNameCandidates.add(ScoredCandidate(koWithEnAlias.koreanCollapsed, 115, seg.lineIndex))
                    if (koWithEnAlias.englishAlias.isNotBlank()) {
                        englishNameCandidates.add(ScoredCandidate(koWithEnAlias.englishAlias, 100, seg.lineIndex))
                    }
                    seg.consumed = true
                    continue
                }
            }

            // Combined department + title token like "영업1팀장", "개발본부장"
            val combinedDeptTitle = splitCombinedDeptTitle(textVal)
            if (combinedDeptTitle != null) {
                addDept(combinedDeptTitle.first)
                addTitle(combinedDeptTitle.second)
                seg.consumed = true
                continue
            }

            // Role + Name (or Name + Role) on the same segment
            val roleAndName = parseRoleAndName(textVal)
            if (roleAndName != null) {
                if (roleAndName.department.isNotBlank()) addDept(roleAndName.department)
                if (roleAndName.title.isNotBlank()) addTitle(roleAndName.title)
                if (roleAndName.name.isNotBlank()) {
                    if (roleAndName.isKoreanName) {
                        koreanNameCandidates.add(ScoredCandidate(roleAndName.name, roleAndName.nameScore, seg.lineIndex))
                    } else {
                        englishNameCandidates.add(ScoredCandidate(roleAndName.name, roleAndName.nameScore, seg.lineIndex))
                    }
                }
                seg.consumed = true
                continue
            }

            // Department + Title on same segment (e.g., "플랫폼개발팀 수석연구원", "AI연구소 책임연구원")
            val deptAndTitle = parseDepartmentAndTitle(textVal)
            if (deptAndTitle != null) {
                addDept(deptAndTitle.first)
                addTitle(deptAndTitle.second)
                seg.consumed = true
                continue
            }

            // Parenthetical bilingual title like "대표이사 (CEO)" or "CEO (대표이사)"
            val parenTitle = BILINGUAL_PAREN_REGEX.matchEntire(textVal)
            if (parenTitle != null) {
                val a = normalizeSpaces(parenTitle.groupValues[1])
                val b = normalizeSpaces(parenTitle.groupValues[2])
                if (isTitleOnly(a) && isTitleOnly(b)) {
                    addTitle(a)
                    addTitle(b)
                    seg.consumed = true
                    continue
                }
            }

            // Standalone title
            if (isTitleOnly(textVal)) {
                addTitle(textVal)
                seg.consumed = true
                continue
            }

            // Standalone department (note: keep org-like "한국전자기술원" / "연구소" eligible for company if no corp-marked company!)
            if (isStrictDepartment(textVal)) {
                addDept(textVal)
                seg.consumed = true
                continue
            }

            // Plain Korean name (spaced or unspaced)
            val koCollapsed = collapseSpacedHangulName(textVal)
            if (koCollapsed != null && isLikelyKoreanName(koCollapsed, allowTwoChar = false)) {
                val score = scoreKoreanName(koCollapsed, seg.lineIndex, pairedWithRole = false)
                koreanNameCandidates.add(ScoredCandidate(koCollapsed, score, seg.lineIndex))
                continue
            }

            // Plain English name
            if (isLikelyEnglishName(textVal)) {
                val score = scoreEnglishName(textVal, seg.lineIndex, pairedWithRole = false)
                englishNameCandidates.add(ScoredCandidate(textVal, score, seg.lineIndex))
                continue
            }

            // Otherwise consider as company candidate (incl. company without (주), research institutes, brands).
            val companyScore = scoreCompanyCandidate(textVal, seg.lineIndex)
            if (companyScore > 0) {
                companyCandidates.add(ScoredCandidate(textVal, companyScore, seg.lineIndex))
            }
        }

        // 7. Keep Korean and English names in separate fields (empty if absent).
        var nameEn = ""
        if (name.isEmpty()) {
            val bestKo = koreanNameCandidates
                .filterNot { isCompanyMatch(it.value, companyCandidates) }
                .maxByOrNull { it.score }
            if (bestKo != null) {
                name = bestKo.value
            }
        }
        val bestEn = englishNameCandidates
            .filterNot { cand ->
                companyCandidates.any { it.value.equals(cand.value, ignoreCase = true) && it.score >= 80 }
            }
            .maxByOrNull { it.score }
        if (bestEn != null) {
            nameEn = normalizeSpaces(bestEn.value)
        }

        // 8. Pick best company, excluding person's name (Korean/English) and its romanized alias.
        val hasStrongCorpCompany = companyCandidates.any { it.hasCorpMarker || it.score >= 90 }
        val filteredCompanyCandidates = companyCandidates
            .filterNot { cand ->
                val v = cand.value
                (name.isNotEmpty() && v.equals(name, ignoreCase = true) && !cand.hasCorpMarker) ||
                    (nameEn.isNotEmpty() && v.equals(nameEn, ignoreCase = true) && !cand.hasCorpMarker) ||
                    (name.isNotEmpty() && isRomanizedAliasOf(name, v) && !cand.hasCorpMarker) ||
                    (deptParts.any { it.equals(v, ignoreCase = true) } && !cand.hasCorpMarker) ||
                    (titleParts.any { it.equals(v, ignoreCase = true) } && !cand.hasCorpMarker) ||
                    (hasStrongCorpCompany && isDepartmentOrLabWord(v) && !cand.hasCorpMarker && !cand.isLabeled)
            }
            .map { cand ->
                if (!cand.hasCorpMarker && !cand.isLabeled && isLikelyEnglishName(cand.value)) {
                    cand.copy(score = cand.score - 200)
                } else {
                    cand
                }
            }
            .filter { it.score > 0 }

        // If a bare org/brand like "배민" or a 3-char Korean company wasn't caught above, check leftover non-name segments.
        val bestCompany = filteredCompanyCandidates.maxByOrNull { it.score }
        if (bestCompany != null) {
            company = bestCompany.value
        }

        // If an org/lab word ended up in department when no company was found at all, keep it as company only for institution names.
        if (company.isEmpty() && deptParts.isNotEmpty()) {
            val instIdx = deptParts.indexOfFirst { INSTITUTION_AS_COMPANY_REGEX.matches(it) }
            if (instIdx >= 0) {
                company = deptParts.removeAt(instIdx)
            }
        }

        // Final department/title join separating Korean and English titles cleanly.
        department = deptParts.joinToString(" / ")
        title = titleParts.filter { it.any(::isHangulSyllable) }.joinToString(" / ")
        val titleEn = titleParts.filterNot { it.any(::isHangulSyllable) }.joinToString(" / ")

        // Final anti-collision guard: never mirror name into company/dept/title.
        if (name.isNotEmpty() && company.equals(name, ignoreCase = true)) {
            company = ""
        }
        if (nameEn.isNotEmpty() && company.equals(nameEn, ignoreCase = true)) {
            company = ""
        }

        return CardFields(
            name = name,
            company = company,
            department = department,
            title = title,
            phone1 = dedupedPhones.getOrNull(0)?.formatted.orEmpty(),
            phone2 = dedupedPhones.getOrNull(1)?.formatted.orEmpty(),
            phone3 = dedupedPhones.getOrNull(2)?.formatted.orEmpty(),
            fax = dedupedFaxes.firstOrNull()?.formatted.orEmpty(),
            email = email,
            address = addressResult,
            website = website,
            memo = "",
            nameEn = nameEn,
            titleEn = titleEn,
        )
    }

    // -------------------------------------------------------------------------
    // Data structures
    // -------------------------------------------------------------------------

    private data class WorkingLine(
        val index: Int,
        var working: String,
        val hadBlankBefore: Boolean,
        var hadContact: Boolean = false,
        var ignored: Boolean = false,
    )

    private data class TextSegment(
        val lineIndex: Int,
        val text: String,
        var consumed: Boolean = false,
    )

    private data class SpanMatch(val value: String, val start: Int, val end: Int)

    private data class PhoneCandidate(
        val formatted: String,
        val baseKey: String,
        val extDigits: String,
        val isMobile: Boolean,
    )

    private data class LineNumbersResult(
        val phones: List<PhoneCandidate>,
        val faxes: List<PhoneCandidate>,
        val remaining: String,
        val matchedAny: Boolean,
    )

    private enum class NumberLabelKind { NONE, TEL, MOBILE, FAX, TEL_FAX }

    private enum class LabelKind { NAME, COMPANY, DEPARTMENT, TITLE, AFFILIATION }

    private data class ExplicitLabel(val kind: LabelKind, val value: String)

    private data class ScoredCandidate(
        val value: String,
        val score: Int,
        val lineIndex: Int,
        val hasCorpMarker: Boolean = false,
        val isLabeled: Boolean = false,
    )

    private data class RoleNameResult(
        val name: String,
        val isKoreanName: Boolean,
        val nameScore: Int,
        val department: String = "",
        val title: String = "",
    )

    private data class KoreanEnglishAlias(val koreanCollapsed: String, val englishAlias: String)

    // -------------------------------------------------------------------------
    // Preprocessing
    // -------------------------------------------------------------------------

    private fun preprocessLines(text: String): List<WorkingLine> {
        val normalized = normalizeFullwidthAndControl(text)
        val rawLines = normalized.split(LINE_SPLIT_REGEX)
        val result = mutableListOf<WorkingLine>()
        var blankGap = false
        for (raw in rawLines) {
            val cleaned = normalizeSpaces(raw)
            if (cleaned.isEmpty()) {
                blankGap = true
                continue
            }
            result.add(
                WorkingLine(
                    index = result.size,
                    working = cleaned,
                    hadBlankBefore = blankGap,
                ),
            )
            blankGap = false
        }
        return result
    }

    private fun normalizeFullwidthAndControl(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '\u200B', '\u200C', '\u200D', '\uFEFF' -> Unit
                '\u00A0', '\u3000', '\t' -> sb.append(' ')
                in '\uFF01'..'\uFF5E' -> sb.append((ch.code - 0xFEE0).toChar())
                '\u2013', '\u2014', '\u2212', '\u2010', '\u2011', '\u2015' -> sb.append('-')
                '\u00A6', '\u2502', '\u2503' -> sb.append('|')
                '\u30FB', '\u2022', '\u2219', '\u318D' -> sb.append('\u00B7') // middle dot
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun normalizeSpaces(input: String): String {
        return input.trim().replace(MULTI_SPACE_REGEX, " ")
    }

    private fun removeSpan(text: String, start: Int, end: Int): String {
        val s = start.coerceIn(0, text.length)
        val e = end.coerceIn(s, text.length)
        val merged = text.substring(0, s) + " " + text.substring(e)
        return normalizeSpaces(merged)
    }

    private fun cleanDanglingSeparators(input: String): String {
        var s = input.trim()
        s = s.replace(REPEATED_PIPE_REGEX, " | ")
        s = s.trim { it.isWhitespace() || it in "|/,;:·•▪■◆◇▶▷※" }
        s = s.replace(MULTI_SPACE_REGEX, " ")
        return s.trim()
    }

    private fun splitStrongSeparators(input: String): List<String> {
        return input.split('|').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun splitRoleSubSeparators(input: String): List<String> {
        // Keep T/F, R&D, C/S, UI/UX intact; only split spaced "/" or "·"
        val parts = input.split(ROLE_SUB_SEPARATOR_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (parts.size > 1 && parts.none { it.length == 1 && isHangulSyllable(it[0]) }) {
            parts
        } else {
            listOf(input)
        }
    }

    // -------------------------------------------------------------------------
    // Email & Website
    // -------------------------------------------------------------------------

    private fun extractEmail(line: String): SpanMatch? {
        // Pick earliest match; on ties prefer the longest span so "a@b.co. kr" isn't truncated to "a@b.co".
        val match = listOfNotNull(
            EMAIL_REGEX.find(line),
            EMAIL_SPACED_REGEX.find(line),
            EMAIL_COMMA_DOMAIN_REGEX.find(line),
        ).minWithOrNull(compareBy({ it.range.first }, { -it.value.length }))
            ?: return null
        val matchStart = match.range.first
        val atBoundary = matchStart == 0 || line[matchStart - 1].isWhitespace() || line[matchStart - 1] in "|/,;·"
        var rawCaptured = match.groupValues[1]
        if (atBoundary) {
            val stuckLabel = STUCK_EMAIL_LABEL_REGEX.find(rawCaptured)
            if (stuckLabel != null) {
                rawCaptured = rawCaptured.substring(stuckLabel.range.last + 1)
            }
        }
        val compact = rawCaptured
            .replace(MULTI_SPACE_REGEX, "")
            .replace(" ", "")
            .lowercase(Locale.ROOT)
        val atIdx = compact.indexOf('@')
        val rawValue = if (atIdx > 0) {
            compact.substring(0, atIdx + 1) + compact.substring(atIdx + 1).replace(',', '.')
        } else compact
        if (!isValidEmail(rawValue)) return null
        val start = expandPrecedingLabel(line, matchStart, EMAIL_LABEL_PREFIX_REGEX)
        val end = match.range.last + 1
        return SpanMatch(rawValue, start, end)
    }

    private fun isValidEmail(email: String): Boolean {
        val at = email.indexOf('@')
        if (at <= 0 || at != email.lastIndexOf('@')) return false
        val local = email.substring(0, at)
        val domain = email.substring(at + 1)
        if (local.isEmpty() || domain.isEmpty() || !domain.contains('.')) return false
        val labels = domain.split('.')
        if (labels.any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') }) return false
        val tld = labels.last()
        return tld.length in 2..15 && tld.all { it in 'a'..'z' }
    }

    private fun normalizeUrlOcr(raw: String): String =
        raw.replace(BROKEN_SCHEME_REGEX, "$1://")
            .replace(OCR_SPACE_BEFORE_TLD_REGEX, ".$1")

    private fun extractWebsite(line: String): SpanMatch? {
        // 1. Explicit http(s):// (incl. OCR single-slash http:/ and ". kr")
        URL_SCHEME_REGEX.find(line)?.let { m ->
            val rawTrim = trimUrlTrailing(m.groupValues[1], keepTrailingSlash = true)
            val cleaned = normalizeUrlOcr(rawTrim)
            if (cleaned.isNotEmpty()) {
                val start = expandPrecedingLabel(line, m.range.first, WEB_LABEL_PREFIX_REGEX)
                val end = m.range.first + rawTrim.length
                return SpanMatch(cleaned, start, end)
            }
        }
        // 2. Explicit www.
        URL_WWW_REGEX.find(line)?.let { m ->
            val rawTrim = trimUrlTrailing(m.groupValues[1], keepTrailingSlash = true)
            val cleaned = normalizeUrlOcr(rawTrim)
            if (cleaned.isNotEmpty()) {
                val start = expandPrecedingLabel(line, m.range.first, WEB_LABEL_PREFIX_REGEX)
                val end = m.range.first + rawTrim.length
                return SpanMatch(cleaned, start, end)
            }
        }
        // 3. Labeled bare domain
        URL_LABELED_REGEX.find(line)?.let { m ->
            val domainGroup = m.groups[2] ?: return@let
            val rawTrim = trimUrlTrailing(domainGroup.value, keepTrailingSlash = true)
            val cleaned = normalizeUrlOcr(rawTrim)
            if (isValidBareDomain(cleaned)) {
                val start = m.range.first
                val end = domainGroup.range.first + rawTrim.length
                return SpanMatch(cleaned, start, end)
            }
        }
        // 4. Unlabeled bare domain with strict TLD whitelist
        for (m in URL_BARE_REGEX.findAll(line)) {
            val rawTrim = trimUrlTrailing(m.groupValues[1], keepTrailingSlash = true)
            val cleaned = normalizeUrlOcr(rawTrim)
            val idx = m.range.first
            if (idx > 0 && line[idx - 1] == '@') continue
            if (isCorporateSuffixDomainFalsePositive(line, idx, cleaned)) continue
            if (isValidBareDomain(cleaned)) {
                val start = expandPrecedingLabel(line, idx, WEB_LABEL_PREFIX_REGEX)
                val end = idx + rawTrim.length
                return SpanMatch(cleaned, start, end)
            }
        }

        return null
    }

    private fun isValidBareDomain(url: String): Boolean {
        val host = url.substringBefore('/').substringBefore('?').substringBefore('#')
        if (!host.contains('.')) return false
        if (host.startsWith('.') || host.endsWith('.')) return false
        val labels = host.split('.')
        if (labels.any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') }) return false
        // Require at least one letter in the host name before TLD so dates/phones never match.
        val namePart = labels.dropLast(1).joinToString(".")
        if (namePart.none { it in 'a'..'z' || it in 'A'..'Z' }) return false
        return true
    }

    private fun isCorporateSuffixDomainFalsePositive(line: String, start: Int, raw: String): Boolean {
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.startsWith("co.ltd") || lower == "ltd" || lower.endsWith(".ltd")) return true
        val prefix = line.substring(0, start).trimEnd().lowercase(Locale.ROOT)
        if (prefix.endsWith("co.") || prefix.endsWith("co,")) return true
        return false
    }

    private fun trimUrlTrailing(raw: String, keepTrailingSlash: Boolean): String {
        var s = raw
        while (s.isNotEmpty()) {
            val last = s.last()
            val shouldTrim = last in ".,;)]}>|\"'" || (!keepTrailingSlash && last == '/')
            if (shouldTrim) s = s.dropLast(1) else break
        }
        return s
    }

    private fun selectBestWebsite(urls: List<String>): String {
        if (urls.isEmpty()) return ""
        val nonSocial = urls.firstOrNull { url ->
            val lower = url.lowercase(Locale.ROOT)
            SOCIAL_HOSTS.none { host -> lower.contains(host) }
        }
        return nonSocial ?: urls.first()
    }

    private fun expandPrecedingLabel(line: String, matchStart: Int, prefixRegex: Regex): Int {
        val before = line.substring(0, matchStart)
        val labelMatch = prefixRegex.find(before) ?: return matchStart
        return labelMatch.range.first
    }

    // -------------------------------------------------------------------------
    // Phone & Fax extraction
    // -------------------------------------------------------------------------

    private fun extractNumbersFromLine(line: String): LineNumbersResult {
        if (line.isBlank()) return LineNumbersResult(emptyList(), emptyList(), line, false)

        // Split by '|', re-attaching a standalone label chunk (e.g. "FAX | 02-555-1235") to the next chunk.
        val rawParts = line.split('|')
        val parts = mutableListOf<String>()
        var pIdx = 0
        while (pIdx < rawParts.size) {
            val current = rawParts[pIdx]
            val next = rawParts.getOrNull(pIdx + 1)
            if (next != null && isStandalonePhoneLabelChunk(current)) {
                parts.add("${current.trim()} ${next.trim()}")
                pIdx += 2
            } else {
                parts.add(current)
                pIdx++
            }
        }
        val phones = mutableListOf<PhoneCandidate>()
        val faxes = mutableListOf<PhoneCandidate>()
        val keptParts = mutableListOf<String>()
        var anyMatched = false

        for (part in parts) {
            val partRes = extractNumbersFromSegment(part)
            phones.addAll(partRes.phones)
            faxes.addAll(partRes.faxes)
            if (partRes.matchedAny) anyMatched = true
            val cleaned = cleanDanglingSeparators(partRes.remaining)
            if (cleaned.isNotEmpty()) keptParts.add(cleaned)
        }

        val remaining = if (anyMatched) keptParts.joinToString(" | ") else line
        return LineNumbersResult(phones, faxes, remaining, anyMatched)
    }

    private fun extractNumbersFromSegment(segment: String): LineNumbersResult {
        if (isNonPhoneNumericSegment(segment)) {
            return LineNumbersResult(emptyList(), emptyList(), segment, false)
        }

        val phones = mutableListOf<PhoneCandidate>()
        val faxes = mutableListOf<PhoneCandidate>()
        val removeRanges = mutableListOf<IntRange>()

        var currentLabel = NumberLabelKind.NONE
        var currentLabelRange: IntRange? = null
        var currentLabelMatchedAny = false
        val tfPending = mutableListOf<PhoneCandidate>()

        fun flushTelFax() {
            if (tfPending.isEmpty()) return
            if (tfPending.size == 1) {
                phones.add(tfPending[0])
                faxes.add(tfPending[0])
            } else {
                phones.add(tfPending[0])
                faxes.add(tfPending[1])
                for (i in 2 until tfPending.size) phones.add(tfPending[i])
            }
            tfPending.clear()
        }

        var cursor = 0
        while (cursor < segment.length) {
            val labelMatch = findNextPhoneLabel(segment, cursor)
            val numMatch = findNextPhoneCandidate(segment, cursor, hasActiveLabel = currentLabel != NumberLabelKind.NONE)

            val nextIsLabel = when {
                labelMatch == null -> false
                numMatch == null -> true
                else -> labelMatch.range.first <= numMatch.start
            }

            if (nextIsLabel && labelMatch != null) {
                // Only treat as a phone label if there's actually a number following or soon after.
                val hasNumberAfter = findNextPhoneCandidate(segment, labelMatch.range.last + 1, hasActiveLabel = true) != null
                if (!hasNumberAfter) {
                    cursor = labelMatch.range.last + 1
                    continue
                }
                flushTelFax()
                currentLabel = labelMatch.kind
                currentLabelRange = labelMatch.range
                currentLabelMatchedAny = false
                cursor = labelMatch.range.last + 1
                continue
            }

            if (numMatch == null) break

            val candidate = numMatch.candidate
            var matchEnd = numMatch.end
            var kind = currentLabel

            // Check trailing label in parens: "(T)", "(F)", "(M)", "(직통)", "(대표)"
            val trailingLabelMatch = TRAILING_PHONE_LABEL_REGEX.find(segment, matchEnd)
            if (trailingLabelMatch != null && trailingLabelMatch.range.first == matchEnd) {
                kind = classifyTrailingLabel(trailingLabelMatch.groupValues[1])
                matchEnd = trailingLabelMatch.range.last + 1
            }

            // Record removal of preceding active label once a real number matches under it
            if (currentLabelRange != null && !currentLabelMatchedAny) {
                removeRanges.add(currentLabelRange)
                currentLabelMatchedAny = true
            }
            removeRanges.add(numMatch.start until matchEnd)

            when (kind) {
                NumberLabelKind.FAX -> faxes.add(candidate)
                NumberLabelKind.TEL_FAX -> tfPending.add(candidate)
                NumberLabelKind.MOBILE -> {
                    val markMobile = candidate.isMobile || !isKoreanKnownNonMobile(candidate.baseKey)
                    phones.add(if (markMobile) candidate.copy(isMobile = true) else candidate)
                }
                NumberLabelKind.TEL, NumberLabelKind.NONE -> phones.add(candidate)
            }

            cursor = matchEnd
        }

        flushTelFax()

        if (removeRanges.isEmpty()) {
            return LineNumbersResult(emptyList(), emptyList(), segment, false)
        }

        val remaining = removeRangesFromString(segment, removeRanges)
        return LineNumbersResult(phones, faxes, remaining, true)
    }

    private data class LabelMatch(val kind: NumberLabelKind, val range: IntRange)

    private fun findNextPhoneLabel(text: String, startAt: Int): LabelMatch? {
        var searchFrom = startAt
        while (searchFrom < text.length) {
            val m = PHONE_LABEL_REGEX.find(text, searchFrom) ?: return null
            val nextPos = m.range.last + 1
            val raw = m.groupValues[1]
            val kind = classifyPhoneLabel(raw)
            if (kind == NumberLabelKind.NONE) {
                searchFrom = nextPos
                continue
            }

            // Boundary check: single-letter labels must not be inside a word (e.g. "PM", "IT").
            val start = m.range.first
            if (start > 0 && (text[start - 1].isLetterOrDigit() || isHangulSyllable(text[start - 1]))) {
                searchFrom = nextPos
                continue
            }
            // Short labels without '.'/'/'/':' must be followed by space + phone start, OR (for 1-letter T/C/F/M/D/P) stuck right onto +82 / Korean prefix.
            val noPunct = !raw.contains('.') && !raw.contains('\u00B7') && !raw.contains('/') && m.groupValues[2].isEmpty()
            if (raw.length <= 2 && noPunct) {
                val rest = text.substring(nextPos)
                val spacedValid = rest.startsWith(' ') && rest.trimStart().firstOrNull()?.let { it in "0123456789+(Oo" } == true
                val stuckValid = raw.length == 1 && STUCK_PHONE_START_REGEX.containsMatchIn(rest)
                if (!spacedValid && !stuckValid) {
                    searchFrom = nextPos
                    continue
                }
            }
            return LabelMatch(kind, m.range)
        }

        return null
    }

    private fun classifyPhoneLabel(raw: String): NumberLabelKind {
        val key = raw.lowercase(Locale.ROOT).replace(" ", "")
        return when {
            key in setOf("t/f", "tel/fax", "전화/팩스", "전화·팩스") -> NumberLabelKind.TEL_FAX
            key in setOf("f", "fax", "팩스", "모사전송") -> NumberLabelKind.FAX
            key in setOf("m", "mob", "mobile", "c", "cell", "cellphone", "cellular", "hp", "hp.", "h.p", "h.p.", "h·p", "h·p.", "h/p", "cp", "cp.", "c.p", "c.p.", "c·p", "c·p.", "c/p", "휴대폰", "휴대전화", "핸드폰") -> NumberLabelKind.MOBILE
            key in setOf(
                "t", "tel", "phone", "direct", "d", "p",
                "전화", "대표전화", "대표번호", "직통전화", "직통", "연락처", "콜센터", "고객센터",
            ) -> NumberLabelKind.TEL
            else -> NumberLabelKind.NONE
        }
    }

    private fun classifyTrailingLabel(raw: String): NumberLabelKind {
        val key = raw.lowercase(Locale.ROOT)
        return when (key) {
            "f", "fax", "팩스" -> NumberLabelKind.FAX
            "m", "mob", "mobile", "c", "cell", "hp", "h.p", "h·p", "cp", "c.p", "c·p", "휴대폰", "핸드폰" -> NumberLabelKind.MOBILE
            else -> NumberLabelKind.TEL
        }
    }

    private data class FoundCandidate(val candidate: PhoneCandidate, val start: Int, val end: Int)

    private fun findNextPhoneCandidate(text: String, startAt: Int, hasActiveLabel: Boolean): FoundCandidate? {
        val spacedFallback = findSpacedKoreanCandidate(text, startAt, hasActiveLabel)
        var searchFrom = startAt
        while (searchFrom < text.length) {
            val parenKr = PAREN_KR_INTL_REGEX.find(text, searchFrom)
            val intl = INTL_PHONE_REGEX.find(text, searchFrom)
            val kor = KOREAN_PHONE_REGEX.find(text, searchFrom)
            val compact = if (hasActiveLabel) KOREAN_COMPACT_PHONE_REGEX.find(text, searchFrom) else null

            val earliest = listOfNotNull(
                parenKr?.let { "parenKr" to it },
                intl?.let { "intl" to it },
                kor?.let { "kor" to it },
                compact?.let { "compact" to it },
            ).minByOrNull { it.second.range.first }

            if (earliest == null) return spacedFallback

            // If an OCR-space-fragmented number starts strictly BEFORE the earliest strict regex match,
            // return it first so it stays bound to its preceding label (e.g. "T: 052-00 00- 99 00 F: 052-111-2222").
            if (spacedFallback != null && spacedFallback.start < earliest.second.range.first) {
                return spacedFallback
            }

            val (kind, m) = earliest
            val parsed = when (kind) {
                "parenKr" -> parseParenKrIntlCandidate(text, m)
                "intl" -> parseInternationalCandidate(text, m)
                "kor" -> parseKoreanCandidate(text, m)
                else -> parseCompactKoreanCandidate(text, m)
            }
            if (parsed != null) return parsed
            searchFrom = maxOf(searchFrom + 1, m.range.last + 1)
        }

        return spacedFallback
    }

    private fun findSpacedKoreanCandidate(text: String, startAt: Int, hasActiveLabel: Boolean): FoundCandidate? {
        var i = startAt
        while (i < text.length) {
            val ch = text[i]
            val possibleStart = (ch in "0Oo" || ch == '1') &&
                (i == 0 || (!text[i - 1].isLetterOrDigit() && text[i - 1] != '+' && !isHangulSyllable(text[i - 1])))
            if (!possibleStart) {
                i++
                continue
            }

            var j = i
            var digitsCount = 0
            var sepCount = 0
            var digitsSinceSep = 0
            var lastValidEnd = -1
            var pendingSpaces = 0
            while (j < text.length) {
                val c = text[j]
                when {
                    c.isDigit() || (c in "OoIl" && digitsCount >= 0 && sepCount > 0) || (j == i && c in "Oo") -> {
                        if (pendingSpaces >= 2) break
                        // Only break as a *new* Korean number after a space when the current last group already
                        // has 3-4 digits AND the upcoming token actually begins with a Korean prefix (01x/02/03x..080).
                        if (pendingSpaces == 1 && sepCount >= 2 && digitsCount >= 9 && digitsSinceSep >= 3 &&
                            STUCK_PHONE_START_REGEX.containsMatchIn(text.substring(j))
                        ) {
                            break
                        }
                        if (pendingSpaces == 1 && digitsCount >= 11 && c in "0Oo") break
                        pendingSpaces = 0
                        digitsCount++
                        digitsSinceSep++
                        lastValidEnd = j + 1
                        j++
                    }
                    c == '-' || c == '.' -> {
                        if (pendingSpaces >= 2) break
                        pendingSpaces = 0
                        sepCount++
                        digitsSinceSep = 0
                        j++
                    }
                    c == ' ' || c == '\t' -> {
                        pendingSpaces++
                        if (pendingSpaces >= 2) break
                        j++
                    }
                    else -> break
                }
                if (digitsCount > 13) break
            }

            if (lastValidEnd > i && digitsCount in 8..12 && sepCount >= 1) {
                val raw = text.substring(i, lastValidEnd).trimEnd { it in ".- \t" }
                val end = i + raw.length
                val boundaryOk = end >= text.length || !text[end].isDigit()
                if (boundaryOk && raw.any { it.isDigit() }) {
                    val corrected = raw.map {
                        when (it) {
                            'O', 'o' -> '0'
                            'I', 'l' -> '1'
                            else -> it
                        }
                    }.joinToString("")
                    val compact = corrected.replace(" ", "").replace("\t", "").replace('.', '-')
                    val digits = compact.filter { it.isDigit() }
                    val isBadPattern = DATE_REGEX.matches(compact) || BRN_REGEX.matches(compact) || CRN_REGEX.matches(compact)
                    val startsLikeKr = digits.startsWith("0") ||
                        (digits.length == 8 && digits.substring(0, 2) in KOREAN_REP_PREFIXES)
                    val onlyAllowedAlpha = !raw.any { it.isLetter() && it !in "OoIl" }
                    if (!isBadPattern && startsLikeKr && onlyAllowedAlpha) {
                        val groups = compact.split('-').filter { it.isNotEmpty() }
                        val looksTruncated343 = groups.size == 3 &&
                            groups[0].length == 3 && groups[1].length == 4 && groups[2].length == 3 &&
                            digits.startsWith("0") && !digits.startsWith("02")
                        val formatted = when {
                            looksTruncated343 && hasActiveLabel -> compact
                            else -> formatKoreanDigits(digits)
                                ?: if (hasActiveLabel && digits.startsWith("0") && digits.length in 8..12) compact else null
                        }
                        if (formatted != null && (hasActiveLabel || (groups.size >= 3 && formatKoreanDigits(digits) != null))) {
                            val (extSuffix, extDigits, afterExt) = consumeExtensionAndRange(text, end)
                            return FoundCandidate(
                                PhoneCandidate(
                                    formatted = formatted + extSuffix,
                                    baseKey = digits,
                                    extDigits = extDigits,
                                    isMobile = isKoreanMobile(digits),
                                ),
                                start = i,
                                end = afterExt,
                            )
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    private fun parseParenKrIntlCandidate(text: String, m: MatchResult): FoundCandidate? {
        val start = m.range.first
        if (start > 0 && (text[start - 1].isDigit() || text[start - 1] == '+')) return null
        val localDigits = "0${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}"
        val formatted = formatKoreanDigits(localDigits) ?: return null
        val (extSuffix, extDigits, end) = consumeExtensionAndRange(text, m.range.last + 1)
        return FoundCandidate(
            PhoneCandidate(
                formatted = formatted + extSuffix,
                baseKey = localDigits,
                extDigits = extDigits,
                isMobile = isKoreanMobile(localDigits),
            ),
            start = start,
            end = end,
        )
    }

    private fun parseInternationalCandidate(text: String, m: MatchResult): FoundCandidate? {
        var raw = m.value.trimEnd { it in ".,;:/- " }
        val start = m.range.first
        if (start > 0 && (text[start - 1].isDigit() || text[start - 1] == '+')) return null

        // When greedy matching spans two adjacent numbers (e.g. "+82-10-1234-5678 02-555-1234"),
        // peel trailing whitespace-separated tokens until a single valid number remains.
        while (raw.isNotEmpty()) {
            val endBase = start + raw.length
            if (endBase >= text.length || !text[endBase].isDigit()) {
                val digitsOnly = raw.filter { it.isDigit() }
                if (digitsOnly.length in 8..15) {
                    val (extSuffix, extDigits, end) = consumeExtensionAndRange(text, endBase)
                    if (digitsOnly.startsWith("82") || digitsOnly.startsWith("0082")) {
                        val withoutCc = if (digitsOnly.startsWith("0082")) digitsOnly.removePrefix("0082") else digitsOnly.removePrefix("82")
                        val localDigits = if (withoutCc.startsWith("0")) withoutCc else "0$withoutCc"
                        val formatted = formatKoreanDigits(localDigits)
                        if (formatted != null) {
                            return FoundCandidate(
                                PhoneCandidate(
                                    formatted = formatted + extSuffix,
                                    baseKey = localDigits,
                                    extDigits = extDigits,
                                    isMobile = isKoreanMobile(localDigits),
                                ),
                                start = start,
                                end = end,
                            )
                        }
                    } else {
                        val cleanedIntl = formatPhoneNumber(raw)
                        return FoundCandidate(
                            PhoneCandidate(
                                formatted = cleanedIntl + extSuffix,
                                baseKey = "+$digitsOnly",
                                extDigits = extDigits,
                                isMobile = false,
                            ),
                            start = start,
                            end = end,
                        )
                    }
                }
            }
            val lastSpace = raw.lastIndexOfAny(charArrayOf(' ', '\t'))
            if (lastSpace <= 0) return null
            raw = raw.substring(0, lastSpace).trimEnd { it in ".,;:/- " }
        }

        return null
    }

    private fun parseKoreanCandidate(text: String, m: MatchResult): FoundCandidate? {
        val raw = m.value.trimEnd { it in ".,;:/- " }
        val start = m.range.first
        var end = start + raw.length

        // Boundary check: must not be embedded in a longer alphanumeric/digit token or BRN/CRN/date.
        if (start > 0 && (text[start - 1].isDigit() || text[start - 1] == '+')) return null
        if (end < text.length && text[end].isDigit()) return null

        // Reject OCR false positives where O/l replacement hits non-phone text.
        val corrected = raw.map {
            when (it) {
                'O', 'o' -> '0'
                'I', 'l' -> '1'
                else -> it
            }
        }.joinToString("")

        // Reject dates (2026-12-19) and BRN (123-45-67890) and CRN (110111-1234567).
        if (DATE_REGEX.matches(corrected) || BRN_REGEX.matches(corrected) || CRN_REGEX.matches(corrected)) {
            return null
        }

        val digits = corrected.filter { it.isDigit() }
        val formatted = formatKoreanDigits(digits) ?: return null

        // Ensure OCR letter substitution didn't match an English word containing 'O'/'l'
        if (raw.any { it in "OoIl" }) {
            val hasSep = raw.any { it in "-. " }
            if (!hasSep || !(digits.startsWith("01") || digits.startsWith("02") || digits.startsWith("070") || isValidKoreanAreaCode(digits))) {
                return null
            }
        }

        val (extSuffix, extDigits, afterExt) = consumeExtensionAndRange(text, end)
        end = afterExt

        return FoundCandidate(
            PhoneCandidate(
                formatted = formatted + extSuffix,
                baseKey = digits,
                extDigits = extDigits,
                isMobile = isKoreanMobile(digits),
            ),
            start = start,
            end = end,
        )
    }

    private fun parseCompactKoreanCandidate(text: String, m: MatchResult): FoundCandidate? {
        val raw = m.value
        val start = m.range.first
        var end = m.range.last + 1
        if (start > 0 && text[start - 1].isDigit()) return null
        if (end < text.length && text[end].isDigit()) return null
        val digits = raw.filter { it.isDigit() }
        val formatted = formatKoreanDigits(digits) ?: return null
        val (extSuffix, extDigits, afterExt) = consumeExtensionAndRange(text, end)
        end = afterExt
        return FoundCandidate(
            PhoneCandidate(
                formatted = formatted + extSuffix,
                baseKey = digits,
                extDigits = extDigits,
                isMobile = isKoreanMobile(digits),
            ),
            start = start,
            end = end,
        )
    }

    private data class ExtensionResult(val suffix: String, val extDigits: String, val newEnd: Int)

    private fun consumeExtensionAndRange(text: String, pos: Int): ExtensionResult {
        var cur = pos
        // Consume range suffix like "~5" or "~04" (keep primary base number).
        val rangeMatch = RANGE_SUFFIX_REGEX.find(text, cur)
        if (rangeMatch != null && rangeMatch.range.first == cur) {
            cur = rangeMatch.range.last + 1
        }
        // Consume "(내선 102)" or "ext. 42".
        val extParen = EXT_PAREN_REGEX.find(text, cur)
        if (extParen != null && extParen.range.first == cur) {
            val label = extParen.groupValues[1].trim()
            val num = extParen.groupValues[2]
            val formattedLabel = if (label.equals("내선", ignoreCase = true)) "내선" else "ext."
            return ExtensionResult(" ($formattedLabel $num)", num, extParen.range.last + 1)
        }
        val extInline = EXT_INLINE_REGEX.find(text, cur)
        if (extInline != null && extInline.range.first == cur) {
            val label = extInline.groupValues[1].trim()
            val num = extInline.groupValues[2]
            val formattedLabel = if (label.equals("내선", ignoreCase = true)) "내선" else "ext."
            return ExtensionResult(" $formattedLabel $num", num, extInline.range.last + 1)
        }
        // Bare numeric extension in parens immediately after a full number, e.g. "052-222-3333 (300)".
        val extNumeric = EXT_NUMERIC_PAREN_REGEX.find(text, cur)
        if (extNumeric != null && extNumeric.range.first == cur) {
            val num = extNumeric.groupValues[1]
            return ExtensionResult(" (내선 $num)", num, extNumeric.range.last + 1)
        }
        return ExtensionResult("", "", cur)
    }

    private fun formatKoreanDigits(digits: String): String? {
        return when {
            digits.startsWith("02") && digits.length == 9 ->
                "02-${digits.substring(2, 5)}-${digits.substring(5)}"
            digits.startsWith("02") && digits.length == 10 ->
                "02-${digits.substring(2, 6)}-${digits.substring(6)}"
            isKoreanMobile(digits) && digits.length == 11 ->
                "${digits.substring(0, 3)}-${digits.substring(3, 7)}-${digits.substring(7)}"
            isKoreanMobile(digits) && digits.length == 10 ->
                "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
            digits.length == 12 && digits.substring(0, 4) in KOREAN_4DIGIT_PREFIXES ->
                "${digits.substring(0, 4)}-${digits.substring(4, 8)}-${digits.substring(8)}"
            digits.length == 11 && digits.substring(0, 4) in KOREAN_4DIGIT_PREFIXES ->
                "${digits.substring(0, 4)}-${digits.substring(4, 7)}-${digits.substring(7)}"
            digits.length == 11 && isValidKoreanAreaCode(digits) ->
                "${digits.substring(0, 3)}-${digits.substring(3, 7)}-${digits.substring(7)}"
            digits.length == 10 && isValidKoreanAreaCode(digits) ->
                "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
            digits.length == 11 && digits.substring(0, 3) in KOREAN_SPECIAL_PREFIXES ->
                "${digits.substring(0, 3)}-${digits.substring(3, 7)}-${digits.substring(7)}"
            digits.length == 10 && digits.substring(0, 3) in KOREAN_SPECIAL_PREFIXES ->
                "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
            digits.length == 8 && digits.substring(0, 2) in KOREAN_REP_PREFIXES ->
                "${digits.substring(0, 4)}-${digits.substring(4)}"
            else -> null
        }
    }

    private fun isKoreanMobile(digits: String): Boolean {
        return digits.length in 10..11 && digits.substring(0, 3) in KOREAN_MOBILE_PREFIXES
    }

    private fun isKoreanKnownNonMobile(baseKey: String): Boolean {
        if (baseKey.startsWith("+")) return false
        return baseKey.startsWith("02") ||
            (baseKey.length >= 3 && baseKey.substring(0, 3) in KOREAN_AREA_CODES) ||
            (baseKey.length >= 3 && baseKey.substring(0, 3) in KOREAN_SPECIAL_PREFIXES) ||
            (baseKey.length >= 4 && baseKey.substring(0, 4) in KOREAN_4DIGIT_PREFIXES) ||
            (baseKey.length == 8 && baseKey.substring(0, 2) in KOREAN_REP_PREFIXES)
    }

    private fun isValidKoreanAreaCode(digits: String): Boolean {
        return digits.length >= 3 && digits.substring(0, 3) in KOREAN_AREA_CODES
    }

    private fun deduplicateNumbers(list: List<PhoneCandidate>): List<PhoneCandidate> {
        val byBase = linkedMapOf<String, PhoneCandidate>()
        for (item in list) {
            val existing = byBase[item.baseKey]
            if (existing == null) {
                byBase[item.baseKey] = item
            } else if (existing.extDigits.isEmpty() && item.extDigits.isNotEmpty()) {
                // Prefer the entry carrying extension info when base digits are identical.
                byBase[item.baseKey] = item
            } else if (existing.extDigits.isNotEmpty() && item.extDigits.isNotEmpty() && existing.extDigits != item.extDigits) {
                // Distinct extensions on same base number are distinct entries.
                byBase["${item.baseKey}|ext:${item.extDigits}"] = item
            }
        }
        return byBase.values.toList()
    }

    private fun isNonPhoneNumericSegment(segment: String): Boolean {
        return NON_PHONE_LINE_KEYWORDS.any { segment.contains(it, ignoreCase = true) }
    }

    private fun removeRangesFromString(text: String, ranges: List<IntRange>): String {
        val sorted = ranges.sortedBy { it.first }
        val merged = mutableListOf<IntRange>()
        for (r in sorted) {
            if (merged.isEmpty() || r.first > merged.last().last + 1) {
                merged.add(r)
            } else {
                val prev = merged.removeAt(merged.lastIndex)
                merged.add(prev.first..maxOf(prev.last, r.last))
            }
        }
        val sb = StringBuilder()
        var cur = 0
        for (r in merged) {
            val start = r.first.coerceIn(0, text.length)
            val end = (r.last + 1).coerceIn(start, text.length)
            if (cur < start) sb.append(text, cur, start).append(' ')
            cur = end
        }
        if (cur < text.length) sb.append(text, cur, text.length)
        return normalizeSpaces(sb.toString())
    }

    // -------------------------------------------------------------------------
    // Address extraction (with continuation)
    // -------------------------------------------------------------------------

    private fun extractAddress(lines: List<WorkingLine>): String {
        var primaryAddress = ""
        var pendingPostal = ""
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.ignored || line.working.isBlank()) {
                i++
                continue
            }

            // If line has '|', inspect individual segments so we don't swallow company/name.
            val pipeParts = splitStrongSeparators(line.working)
            if (pipeParts.size > 1) {
                var matchedInPipe = false
                val kept = mutableListOf<String>()
                var pIdx = 0
                while (pIdx < pipeParts.size) {
                    val part = pipeParts[pIdx]
                    val secondary = SECONDARY_ADDRESS_LABEL_REGEX.find(part)
                    if (secondary != null) {
                        matchedInPipe = true
                        pIdx++
                        continue
                    }
                    // Preserve postal code separated by '|' (e.g. from OCR readingOrder gap heuristic).
                    val nextPipe = pipeParts.getOrNull(pIdx + 1)
                    if (primaryAddress.isEmpty() && POSTAL_ONLY_REGEX.matches(part) && nextPipe != null) {
                        val nextAddr = detectAddressStart(nextPipe, nextLine = null)
                        if (nextAddr != null) {
                            primaryAddress = normalizeSpaces("$part $nextAddr")
                            pendingPostal = ""
                            matchedInPipe = true
                            pIdx += 2
                            continue
                        }
                    }
                    val startInfo = detectAddressStart(part, nextLine = null)
                    if (startInfo != null && primaryAddress.isEmpty()) {
                        primaryAddress = if (pendingPostal.isNotEmpty() && !startInfo.contains(pendingPostal.filter(Char::isDigit))) {
                            normalizeSpaces("$pendingPostal $startInfo")
                        } else startInfo
                        pendingPostal = ""
                        matchedInPipe = true
                    } else if (primaryAddress.isEmpty() && POSTAL_ONLY_REGEX.matches(part)) {
                        // Carry a trailing standalone postal code (e.g. "우44966") into the next line's address.
                        pendingPostal = part
                        matchedInPipe = true
                    } else {
                        kept.add(part)
                    }
                    pIdx++
                }
                if (matchedInPipe) {
                    line.working = kept.joinToString(" | ")
                }
                i++
                continue
            }

            val text = line.working

            // Secondary address (지사:, 공장:, Branch:) — consume without merging into primary.
            if (SECONDARY_ADDRESS_LABEL_REGEX.containsMatchIn(text)) {
                line.working = ""
                line.ignored = true
                var j = i + 1
                while (j < lines.size && canContinueAddress(lines[j], prevAddressPart = text)) {
                    lines[j].working = ""
                    lines[j].ignored = true
                    j++
                }
                i = j
                continue
            }

            val nextText = lines.getOrNull(i + 1)?.takeIf { !it.ignored && !it.hadBlankBefore }?.working
            val startPart = detectAddressStart(text, nextText)
            if (startPart != null && primaryAddress.isEmpty()) {
                val withPending = if (pendingPostal.isNotEmpty() && !startPart.contains(pendingPostal.filter(Char::isDigit))) {
                    normalizeSpaces("$pendingPostal $startPart")
                } else startPart
                pendingPostal = ""
                val parts = mutableListOf(withPending)
                line.working = ""
                line.ignored = true
                var j = i + 1
                while (j < lines.size) {
                    val next = lines[j]
                    if (!canContinueAddress(next, prevAddressPart = parts.last())) break
                    val nextClean = cleanDanglingSeparators(next.working)
                    if (nextClean.isEmpty()) break
                    parts.add(nextClean)
                    next.working = ""
                    next.ignored = true
                    j++
                }
                primaryAddress = normalizeSpaces(parts.joinToString(" "))
                i = j
                continue
            }

            i++
        }
        return primaryAddress
    }

    private fun detectAddressStart(text: String, nextLine: String?): String? {
        val trimmed = text.trim()
        // 1. Explicit primary address label ("주소:", "본사:", "Addr.:", "Head Office:", "A.")
        val labelMatch = PRIMARY_ADDRESS_LABEL_REGEX.find(trimmed)
        if (labelMatch != null) {
            val remainder = normalizeSpaces(trimmed.substring(labelMatch.range.last + 1))
            if (remainder.isNotEmpty() && (looksLikeKoreanAddress(remainder) || looksLikeEnglishAddress(remainder) || POSTAL_ONLY_REGEX.matches(remainder))) {
                return remainder
            }
        }
        // 2. Standalone postal code followed by address line on next line
        if (POSTAL_ONLY_REGEX.matches(trimmed) && nextLine != null && (looksLikeKoreanAddress(nextLine) || looksLikeEnglishAddress(nextLine))) {
            return trimmed
        }
        // 3. Guard against company names starting with a short city/province name (e.g. "서울반도체", "부산은행")
        if (hasCorporateMarker(trimmed)) return null
        if (looksLikeKoreanAddress(trimmed) || looksLikeEnglishAddress(trimmed)) {
            return trimmed
        }

        return null
    }

    private fun looksLikeKoreanAddress(text: String): Boolean {
        val s = text.trim()
        if (s.length < 5) return false
        if (KOREAN_POSTAL_PREFIX_ADDRESS_REGEX.containsMatchIn(s)) return true
        if (KOREAN_FULL_PROVINCE_ADDRESS_REGEX.containsMatchIn(s)) return true
        if (KOREAN_SHORT_PROVINCE_ADDRESS_REGEX.containsMatchIn(s)) return true
        if (KOREAN_ROAD_ADDRESS_REGEX.containsMatchIn(s)) return true
        return false
    }

    private fun looksLikeEnglishAddress(text: String): Boolean {
        return ENGLISH_ADDRESS_REGEX.containsMatchIn(text)
    }

    private fun canContinueAddress(next: WorkingLine, prevAddressPart: String): Boolean {
        if (next.ignored || next.hadBlankBefore) return false
        val t = next.working.trim()
        if (t.isEmpty()) return false
        if (SECONDARY_ADDRESS_LABEL_REGEX.containsMatchIn(t)) return false
        if (PRIMARY_ADDRESS_LABEL_REGEX.containsMatchIn(t)) return false
        if (isBoilerplateOrLicenseOnly(t) || hasCorporateMarker(t)) return false
        if (isTitleOnly(t) || isStrictDepartment(t)) return false
        if (isLikelyKoreanName(collapseSpacedHangulName(t) ?: "", allowTwoChar = false)) return false

        // Strong continuation signals
        if (ADDRESS_CONTINUATION_REGEX.containsMatchIn(t)) return true
        if (POSTAL_ONLY_REGEX.matches(t)) return true
        if (PAREN_LEGAL_DONG_REGEX.matches(t)) return true
        if (looksLikeKoreanAddress(t)) return true
        if (prevAddressPart.endsWith(",") && !isSlogan(t) && t.length <= 60) return true
        if (ENGLISH_ADDRESS_CONTINUATION_REGEX.containsMatchIn(t)) return true
        return false
    }

    // -------------------------------------------------------------------------
    // Explicit labels
    // -------------------------------------------------------------------------

    private fun parseExplicitLabel(text: String): ExplicitLabel? {
        EXPLICIT_FIELD_LABEL_REGEX.find(text)?.let { m ->
            val key = m.groupValues[1].lowercase(Locale.ROOT).replace(".", "").trim()
            val value = normalizeSpaces(text.substring(m.range.last + 1))
            if (value.isEmpty()) return null
            val kind = when (key) {
                "name", "성명", "이름" -> LabelKind.NAME
                "company", "corp", "corporation", "회사", "회사명", "상호", "기관" -> LabelKind.COMPANY
                "dept", "department", "division", "부서" -> LabelKind.DEPARTMENT
                "title", "position", "직책", "직급", "직위" -> LabelKind.TITLE
                "소속" -> LabelKind.AFFILIATION
                else -> return null
            }
            return ExplicitLabel(kind, value)
        }

        return null
    }

    // -------------------------------------------------------------------------
    // Inline company + remainder
    // -------------------------------------------------------------------------

    private fun splitInlineCompanyAndRemainder(text: String): Pair<String, String>? {
        val m = INLINE_KOREAN_CORP_PREFIX_REGEX.find(text) ?: return null
        val tokens = normalizeSpaces(text).split(' ')
        if (tokens.size < 2) return null
        val firstPartWords = normalizeSpaces(m.groupValues[1]).split(' ').size
        val maxCompanyWords = minOf(4, tokens.size - 1)
        for (splitAt in firstPartWords..maxCompanyWords) {
            val companyPart = tokens.take(splitAt).joinToString(" ")
            val remainder = tokens.drop(splitAt).joinToString(" ")
            if (companyPart.isEmpty() || remainder.isEmpty()) continue
            val hasRoleOrName = parseRoleAndName(remainder) != null ||
                splitCombinedDeptTitle(remainder) != null ||
                isTitleOnly(remainder) ||
                (collapseSpacedHangulName(remainder)?.let { isLikelyKoreanName(it, allowTwoChar = false) } == true)
            if (hasRoleOrName) return companyPart to remainder
        }

        return null
    }

    // -------------------------------------------------------------------------
    // Roles, Department, Title, Name
    // -------------------------------------------------------------------------

    private fun parseKoreanWithEnglishAlias(text: String): KoreanEnglishAlias? {
        val m = KOREAN_WITH_PAREN_ENGLISH_REGEX.find(text) ?: return null
        val ko = collapseSpacedHangulName(m.groupValues[1]) ?: return null
        val en = normalizeSpaces(m.groupValues[2])
        return KoreanEnglishAlias(ko, en)
    }

    private fun parseEnglishWithKoreanAlias(text: String): KoreanEnglishAlias? {
        val m = ENGLISH_WITH_PAREN_KOREAN_REGEX.find(text) ?: return null
        val en = normalizeSpaces(m.groupValues[1])
        val ko = collapseSpacedHangulName(m.groupValues[2]) ?: return null
        return KoreanEnglishAlias(ko, en)
    }

    private fun splitCombinedDeptTitle(text: String): Pair<String, String>? {
        val s = normalizeSpaces(text)
        if (s.contains(' ') || s.length < 3) return null
        if (s in NON_SPLITTABLE_TITLES) return null
        val m = COMBINED_DEPT_TITLE_REGEX.matchEntire(s) ?: return null
        val dept = m.groupValues[1]
        val suffix = m.groupValues[2]
        if (dept.isEmpty() || dept in INVALID_DEPT_PREFIXES) return null
        val normalizedTitle = if (suffix == "연구소") "소장" else "${suffix}장"
        val deptName = when (suffix) {
            "사업부" -> "${dept}사업부"
            "연구소" -> "${dept}연구소"
            else -> "$dept$suffix"
        }
        return deptName to normalizedTitle
    }

    private fun parseDepartmentAndTitle(text: String): Pair<String, String>? {
        val s = normalizeSpaces(text)
        val tokens = s.split(' ')
        if (tokens.size < 2) return null

        // Try trailing 1..2 tokens as title
        for (titleLen in listOf(2, 1)) {
            if (tokens.size <= titleLen) continue
            val candidateTitle = tokens.takeLast(titleLen).joinToString(" ")
            val candidateDept = tokens.dropLast(titleLen).joinToString(" ")
            if (isTitleOnly(candidateTitle) && isStrictDepartment(candidateDept)) {
                return candidateDept to candidateTitle
            }
            val combined = splitCombinedDeptTitle(candidateTitle)
            if (combined != null && isStrictDepartment(candidateDept)) {
                return "$candidateDept ${combined.first}" to combined.second
            }
        }

        return null
    }

    private fun parseRoleAndName(text: String): RoleNameResult? {
        val s = normalizeSpaces(text)

        // Comma-separated "Name, Title" or "Title, Name" (Korean or English)
        if (s.contains(',')) {
            val commaParts = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (commaParts.size == 2) {
                val (a, b) = commaParts
                val aKo = collapseSpacedHangulName(a)
                val bKo = collapseSpacedHangulName(b)
                if (aKo != null && isLikelyKoreanName(aKo, allowTwoChar = true) && isTitleOnly(b)) {
                    return RoleNameResult(name = aKo, isKoreanName = true, nameScore = 115, title = b)
                }
                if (bKo != null && isLikelyKoreanName(bKo, allowTwoChar = true) && isTitleOnly(a)) {
                    return RoleNameResult(name = bKo, isKoreanName = true, nameScore = 115, title = a)
                }
                if (isLikelyEnglishName(a) && isTitleOnly(b)) {
                    return RoleNameResult(name = a, isKoreanName = false, nameScore = 105, title = b)
                }
                if (isTitleOnly(a) && isLikelyEnglishName(b)) {
                    return RoleNameResult(name = b, isKoreanName = false, nameScore = 105, title = a)
                }
            }
        }

        val tokens = s.split(' ')
        if (tokens.size < 2) return null

        // Korean role BEFORE name: "대표이사 김 철 수", "개발본부장 이순신", "CTO 홍길동"
        for (roleLen in 1..minOf(3, tokens.size - 1)) {
            val roleCandidate = tokens.take(roleLen).joinToString(" ")
            val rest = tokens.drop(roleLen).joinToString(" ")
            val combined = if (roleLen == 1) splitCombinedDeptTitle(roleCandidate) else null
            if (isTitleOnly(roleCandidate) || combined != null) {
                val ko = collapseSpacedHangulName(rest)
                if (ko != null && isLikelyKoreanName(ko, allowTwoChar = true)) {
                    return RoleNameResult(
                        name = ko,
                        isKoreanName = true,
                        nameScore = scoreKoreanName(ko, 0, pairedWithRole = true),
                        department = combined?.first.orEmpty(),
                        title = combined?.second ?: roleCandidate,
                    )
                }
                if (isLikelyEnglishName(rest)) {
                    return RoleNameResult(
                        name = rest,
                        isKoreanName = false,
                        nameScore = scoreEnglishName(rest, 0, pairedWithRole = true),
                        department = combined?.first.orEmpty(),
                        title = combined?.second ?: roleCandidate,
                    )
                }
            }
        }

        // Korean role AFTER name: "홍 길 동 팀장", "이 산 이사", "박민수 개발팀장", "김철수 CTO"
        for (roleLen in minOf(3, tokens.size - 1) downTo 1) {
            val roleCandidate = tokens.takeLast(roleLen).joinToString(" ")
            val head = tokens.dropLast(roleLen).joinToString(" ")
            val combined = if (roleLen == 1) splitCombinedDeptTitle(roleCandidate) else null
            if (isTitleOnly(roleCandidate) || combined != null) {
                val ko = collapseSpacedHangulName(head)
                if (ko != null && isLikelyKoreanName(ko, allowTwoChar = true)) {
                    return RoleNameResult(
                        name = ko,
                        isKoreanName = true,
                        nameScore = scoreKoreanName(ko, 0, pairedWithRole = true),
                        department = combined?.first.orEmpty(),
                        title = combined?.second ?: roleCandidate,
                    )
                }
                if (isLikelyEnglishName(head)) {
                    return RoleNameResult(
                        name = head,
                        isKoreanName = false,
                        nameScore = scoreEnglishName(head, 0, pairedWithRole = true),
                        department = combined?.first.orEmpty(),
                        title = combined?.second ?: roleCandidate,
                    )
                }
            }
            // Also "<name> <dept> <title>" e.g. "홍길동 플랫폼개발팀 수석연구원"
            if (roleLen >= 2) {
                val dt = parseDepartmentAndTitle(roleCandidate)
                val ko = collapseSpacedHangulName(head)
                if (dt != null && ko != null && isLikelyKoreanName(ko, allowTwoChar = true)) {
                    return RoleNameResult(
                        name = ko,
                        isKoreanName = true,
                        nameScore = scoreKoreanName(ko, 0, pairedWithRole = true),
                        department = dt.first,
                        title = dt.second,
                    )
                }
            }
        }

        // Department + Korean name ("플랫폼개발팀 김철수") or Korean name + Department ("김철수 플랫폼개발팀")
        for (deptLen in 1..minOf(2, tokens.size - 1)) {
            val deptHead = tokens.take(deptLen).joinToString(" ")
            val nameTail = tokens.drop(deptLen).joinToString(" ")
            if (isStrictDepartment(deptHead)) {
                val ko = collapseSpacedHangulName(nameTail)
                if (ko != null && isLikelyKoreanName(ko, allowTwoChar = false)) {
                    return RoleNameResult(
                        name = ko,
                        isKoreanName = true,
                        nameScore = scoreKoreanName(ko, 0, pairedWithRole = true),
                        department = deptHead,
                    )
                }
            }
            val deptTail = tokens.takeLast(deptLen).joinToString(" ")
            val nameHead = tokens.dropLast(deptLen).joinToString(" ")
            if (isStrictDepartment(deptTail)) {
                val ko = collapseSpacedHangulName(nameHead)
                if (ko != null && isLikelyKoreanName(ko, allowTwoChar = false)) {
                    return RoleNameResult(
                        name = ko,
                        isKoreanName = true,
                        nameScore = scoreKoreanName(ko, 0, pairedWithRole = true),
                        department = deptTail,
                    )
                }
            }
        }

        return null
    }

    private fun isTitleOnly(text: String): Boolean {
        val s = normalizeSpaces(text)
        if (s.isEmpty() || s.length > 40) return false
        if (s in KOREAN_TITLES || s in NON_SPLITTABLE_TITLES) return true
        val lower = s.lowercase(Locale.ROOT)
        if (lower in ENGLISH_TITLES) return true
        if (ENGLISH_TITLE_PATTERN_REGEX.matches(s)) return true
        return false
    }

    private fun isStrictDepartment(text: String): Boolean {
        val s = normalizeSpaces(text)
        if (s.isEmpty() || s.length > 40) return false
        if (hasCorporateMarker(s)) return false
        if (isTitleOnly(s)) return false
        // Reject company names that happen to end with "원"/"소" only if they look like big institutions? Keep "연구소"/"연구실"/"센터"/"팀"/"부"/"본부"/"실"/"사업부"/"부문"/"파트"/"그룹"
        val parts = s.split(' ')
        if (parts.all { isSingleDepartmentToken(it) }) return true
        if (ENGLISH_DEPT_REGEX.matches(s)) return true
        return false
    }

    private fun isSingleDepartmentToken(token: String): Boolean {
        if (token in KOREAN_TITLES || token in NON_SPLITTABLE_TITLES) return false
        if (CORPORATE_GROUP_REGEX.matches(token)) return false
        if (KOREAN_DEPT_TOKEN_REGEX.matches(token)) return true
        return false
    }

    private fun isDepartmentOrLabWord(text: String): Boolean {
        return isStrictDepartment(text) || text.endsWith("연구소") || text.endsWith("연구실") || text.endsWith("센터")
    }

    private fun normalizeExtractedName(value: String): String {
        val stripped = parseKoreanWithEnglishAlias(value)?.koreanCollapsed
            ?: parseEnglishWithKoreanAlias(value)?.koreanCollapsed
            ?: collapseSpacedHangulName(value)
        return stripped ?: normalizeSpaces(value)
    }

    private fun collapseSpacedHangulName(text: String): String? {
        val s = normalizeSpaces(text)
        if (s.isEmpty()) return null
        if (!s.all { isHangulSyllable(it) || it == ' ' }) return null
        val tokens = s.split(' ')
        // Unspaced 2..4 Hangul chars
        if (tokens.size == 1) {
            return if (tokens[0].length in 2..4) tokens[0] else null
        }
        // Spaced single syllables: "홍 길 동", "남 궁 현 우"
        if (tokens.all { it.length == 1 } && tokens.size in 2..4) {
            return tokens.joinToString("")
        }
        // Surname + given name: "이 영희", "남궁 민수"
        if (tokens.size == 2) {
            val (a, b) = tokens
            val joined = a + b
            if (joined.length in 2..4 && (a in KOREAN_SURNAMES || a in KOREAN_COMPOUND_SURNAMES)) {
                return joined
            }
            // Rare OCR split: "홍길 동"
            if (a.length == 2 && b.length == 1 && joined.length == 3 && a.first().toString() in KOREAN_SURNAMES) {
                return joined
            }
        }

        return null
    }

    private fun isLikelyKoreanName(name: String, allowTwoChar: Boolean): Boolean {
        if (name.length !in 2..4) return false
        if (!name.all { isHangulSyllable(it) }) return false
        if (name in KOREAN_NAME_STOPWORDS || name in KOREAN_TITLES || name in NON_SPLITTABLE_TITLES) return false
        if (KOREAN_NON_NAME_SUFFIX_REGEX.containsMatchIn(name)) return false
        if (isPlaceWord(name)) return false

        val hasCompoundSurname = name.length == 4 && name.substring(0, 2) in KOREAN_COMPOUND_SURNAMES
        val hasSingleSurname = name.substring(0, 1) in KOREAN_SURNAMES

        return when (name.length) {
            2 -> allowTwoChar && hasSingleSurname
            3 -> hasSingleSurname
            4 -> hasCompoundSurname
            else -> false
        }
    }

    private fun scoreKoreanName(name: String, lineIndex: Int, pairedWithRole: Boolean): Int {
        var score = 50
        if (pairedWithRole) score += 60
        if (name.length == 3 && name.substring(0, 1) in KOREAN_SURNAMES) score += 20
        if (name.length == 4 && name.substring(0, 2) in KOREAN_COMPOUND_SURNAMES) score += 25
        if (lineIndex in 0..4) score += 5
        return score
    }

    private fun isLikelyEnglishName(text: String): Boolean {
        val s = normalizeSpaces(text)
        if (s.length < 4 || s.length > 40) return false
        if (hasCorporateMarker(s) || isTitleOnly(s) || isStrictDepartment(s) || isSlogan(s)) return false
        // Support "LAST, FIRST" e.g. "KIM, MIN SU"
        if (ENGLISH_LAST_FIRST_NAME_REGEX.matches(s)) {
            val words = s.split(NON_LETTER_SPLIT_REGEX_CI).filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
            return words.none { it in ENGLISH_NAME_STOPWORDS }
        }
        if (!ENGLISH_NAME_REGEX.matches(s)) return false
        val words = s.split(' ').filter { it.isNotEmpty() }
        if (words.size !in 2..4) return false
        val lowerWords = words.map { it.trimEnd('.').lowercase(Locale.ROOT) }
        if (lowerWords.any { it in ENGLISH_NAME_STOPWORDS }) return false
        // At least 2 full words (length >= 2)
        if (words.count { it.trimEnd('.').length >= 2 } < 2) return false
        return true
    }

    private fun scoreEnglishName(name: String, lineIndex: Int, pairedWithRole: Boolean): Int {
        var score = 40
        if (pairedWithRole) score += 55
        if (name.contains(',')) score += 10
        if (lineIndex in 0..4) score += 5
        return score
    }

    // -------------------------------------------------------------------------
    // Company scoring & false positive protection
    // -------------------------------------------------------------------------

    private fun hasCorporateMarker(text: String): Boolean {
        return KOREAN_CORP_MARKER_REGEX.containsMatchIn(text) ||
            ENGLISH_CORP_SUFFIX_REGEX.containsMatchIn(text)
    }

    private fun looksLikeCompanyNoun(text: String): Boolean {
        return KOREAN_COMPANY_SUFFIX_REGEX.containsMatchIn(text)
    }

    private fun scoreCompanyCandidate(text: String, lineIndex: Int): Int {
        val s = normalizeSpaces(text)
        if (s.isEmpty() || s.length > 60) return -1000
        if (isBoilerplateOrLicenseOnly(s) || isSlogan(s) || isNoiseOnly(s)) return -1000

        var score = 0
        if (KOREAN_CORP_MARKER_REGEX.containsMatchIn(s)) score += 120
        if (ENGLISH_CORP_SUFFIX_REGEX.containsMatchIn(s)) score += 100
        if (looksLikeCompanyNoun(s)) score += 70
        if (INSTITUTION_AS_COMPANY_REGEX.matches(s)) score += 55

        // Fallback for short brand names without (주), e.g., "배민", "카카오", "네이버", "토스"
        // Assume Hangul defaults on bilingual Korean cards when no corporate marker overrides.
        if (score == 0) {
            val words = s.split(' ')
            val isShortBrand = s.length in 2..24 && words.size <= 3 && !isLikelyEnglishName(s) && !isLikelyKoreanName(s, allowTwoChar = false)
            if (isShortBrand) {
                score = 25
                if (s.any(::isHangulSyllable)) score += 15
                if (lineIndex == 0) score += 15
                else if (lineIndex == 1) score += 10
            }
        } else if (s.any(::isHangulSyllable)) {
            score += 10
        }
        if (lineIndex == 0 && score > 0) score += 5
        return score
    }

    private fun isCompanyMatch(name: String, candidates: List<ScoredCandidate>): Boolean {
        return candidates.any { (it.hasCorpMarker || it.score >= 90) && it.value.equals(name, ignoreCase = true) }
    }

    private fun isSlogan(text: String): Boolean {
        val s = normalizeSpaces(text)
        if (hasCorporateMarker(s)) return false
        if (KOREAN_SLOGAN_REGEX.containsMatchIn(s)) return true
        if (ENGLISH_SLOGAN_REGEX.containsMatchIn(s)) return true
        // Avoid misclassifying "Name, VP of Engineering" or similar role/name lines as slogans.
        val words = s.split(' ')
        if (words.size >= 7 && s.length > 42 && !looksLikeCompanyNoun(s)) return true
        return false
    }

    private fun isBoilerplateOrLicenseOnly(text: String): Boolean {
        val s = normalizeSpaces(text)
        if (s.isEmpty()) return true
        return BOILERPLATE_REGEX.containsMatchIn(s)
    }

    private fun isStandalonePhoneLabelChunk(segment: String): Boolean {
        val cleaned = segment.trim().trimEnd(':', '.', ',', '/', '·', ' ')
        if (cleaned.isEmpty() || cleaned.length > 12) return false
        return classifyPhoneLabel(cleaned) != NumberLabelKind.NONE
    }

    private fun isStandaloneContactLabelOnly(text: String): Boolean {
        val cleaned = normalizeSpaces(text).trimEnd(':', '.', ',', '/', '·', ' ')
        if (cleaned.isEmpty() || cleaned.length > 14) return false
        if (classifyPhoneLabel(cleaned) != NumberLabelKind.NONE) return true
        return cleaned.lowercase(Locale.ROOT).replace(" ", "") in setOf(
            "e", "email", "e-mail", "e.mail", "mail", "이메일", "메일",
            "w", "web", "website", "homepage", "url", "홈페이지", "웹사이트", "웹",
            "a", "addr", "address", "주소", "본사", "지사", "name", "성명", "이름"
        )
    }

    private fun isNoiseOnly(text: String): Boolean {
        return text.none { it.isLetterOrDigit() || isHangulSyllable(it) }
    }

    private fun isPlaceWord(name: String): Boolean {
        return name in KOREAN_PLACE_WORDS ||
            name.endsWith("구") && name.length == 3 && name.substring(0, 2) in KOREAN_DISTRICTS_PREFIXES ||
            name.endsWith("동") && name in KOREAN_DONG_WORDS
    }

    private fun isHangulSyllable(ch: Char): Boolean {
        return ch in '\uAC00'..'\uD7A3'
    }

    // -------------------------------------------------------------------------
    // Lightweight Hangul -> Romanized alias check (prevents alias leaking to company)
    // -------------------------------------------------------------------------

    private fun isRomanizedAliasOf(koreanName: String, candidate: String): Boolean {
        if (!koreanName.all { isHangulSyllable(it) }) return false
        if (!candidate.all { it in 'a'..'z' || it in 'A'..'Z' || it in " -'." }) return false
        val words = candidate.lowercase(Locale.ROOT)
            .split(NON_LETTER_SPLIT_REGEX)
            .filter { it.isNotEmpty() }
        if (words.size !in 2..3) return false
        val surname = when {
            koreanName.length == 4 && koreanName.substring(0, 2) in KOREAN_COMPOUND_SURNAMES -> koreanName.substring(0, 2)
            else -> koreanName.substring(0, 1)
        }
        val expectedSurnames = SURNAME_ROMANIZATIONS[surname] ?: return false
        return words.any { it in expectedSurnames } && !hasCorporateMarker(candidate) && !isTitleOnly(candidate) && !isStrictDepartment(candidate)
    }

    // -------------------------------------------------------------------------
    // Constants & Regexes
    // -------------------------------------------------------------------------

    private val LINE_SPLIT_REGEX = Regex("\\r\\n|\\r|\\n")
    private val MULTI_SPACE_REGEX = Regex("[ ]{2,}")
    private val REPEATED_PIPE_REGEX = Regex("(?:\\s*\\|\\s*){2,}")
    private val ROLE_SUB_SEPARATOR_REGEX = Regex("\\s+/\\s+|\\s*·\\s*")
    private val NON_LETTER_SPLIT_REGEX = Regex("[^a-z]+")
    private val NON_LETTER_SPLIT_REGEX_CI = Regex("[^A-Za-z]+")

    private val EMAIL_REGEX = Regex("(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,15})(?![A-Za-z0-9])")
    private val EMAIL_COMMA_DOMAIN_REGEX = Regex("(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:[.,][A-Za-z0-9-]+)*,(?:co\\.kr|or\\.kr|go\\.kr|ac\\.kr|re\\.kr|ne\\.kr|com|net|org|kr|io|ai|dev|me|biz|info|co|jp|cn|edu|gov|app|tech|cloud|studio|design))(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val EMAIL_SPACED_REGEX = Regex("(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-]+\\s*@\\s*[A-Za-z0-9-]+(?:\\s*\\.\\s*[A-Za-z0-9-]+)*\\s*\\.\\s*(?:co\\.kr|or\\.kr|go\\.kr|ac\\.kr|re\\.kr|ne\\.kr|com|net|org|kr|io|ai|dev|me|biz|info|co|jp|cn|edu|gov|app|tech|cloud|studio|design))(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val EMAIL_LABEL_PREFIX_REGEX = Regex("(?:^|[\\s|/,;·])(?:e\\s*[-.]?\\s*ma[il1]|mail|이메일|메일|e)\\s*[:.]?\\s*$", RegexOption.IGNORE_CASE)
    private val STUCK_EMAIL_LABEL_REGEX = Regex("^(?:(?:[Ee]\\s*[-.]?\\s*[Mm][Aa][Ii1][Ll]|[Mm][Aa][Ii1][Ll]|E)\\s*[:.]\\s*|(?:[Ee]-[Mm][Aa][Ii][Ll]|[Ee][Mm][Aa][Ii][Ll]|[Mm][Aa][Ii][Ll]|E)\\.)")

    private const val TLD_ALTERNATION =
        "co\\.kr|or\\.kr|go\\.kr|ac\\.kr|re\\.kr|ne\\.kr|pe\\.kr|co\\.jp|com\\.cn|co\\.uk|" +
            "com|net|org|kr|io|ai|dev|app|me|biz|info|tv|cc|xyz|tech|cloud|shop|store|site|online|" +
            "studio|design|agency|global|group|jp|cn|de|uk|us|edu|gov|law|pro|co"

    private val BROKEN_SCHEME_REGEX = Regex("^(https?):/(?!/)", RegexOption.IGNORE_CASE)
    private val OCR_SPACE_BEFORE_TLD_REGEX = Regex("\\.\\s+(co\\.kr|or\\.kr|go\\.kr|ac\\.kr|re\\.kr|pe\\.kr|kr|com|net|org|io|ai|dev|app)(?=\\b|/|$)", RegexOption.IGNORE_CASE)
    private val URL_SCHEME_REGEX = Regex("(https?://?[^\\s|<>\"']+(?:(?<=\\.)\\s+(?:co\\.kr|or\\.kr|go\\.kr|ac\\.kr|re\\.kr|kr|com|net|org|io|ai|dev)(?=/|$|[\\s|<>\"']))?)", RegexOption.IGNORE_CASE)
    private val URL_WWW_REGEX = Regex("(?<![A-Za-z0-9@])(www\\.[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*(?:\\.\\s?(?:co\\.kr|or\\.kr|go\\.kr|ac\\.kr|re\\.kr|kr|com|net|org|io|ai|dev|edu|gov|me|biz|info|jp|cn|uk|us|tech|cloud|studio|design))(?:/[^\\s|<>\"']*)?)", RegexOption.IGNORE_CASE)
    private val URL_LABELED_REGEX = Regex("(?:^|[\\s|/,;·])(web(?:site)?|homepage|url|site|홈페이지|웹사이트|사이트|웹|w|h)\\s*[:.]\\s*([A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*(?:\\.\\s?(?:co\\.kr|or\\.kr|go\\.kr|ac\\.kr|re\\.kr|kr|com|net|org|io|ai|dev))(?:/[^\\s|<>\"']*)?)", RegexOption.IGNORE_CASE)
    private val URL_BARE_REGEX = Regex("(?<![A-Za-z0-9@./])([A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.\\s?(?:$TLD_ALTERNATION)(?:/[^\\s|<>\"']*)?)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val WEB_LABEL_PREFIX_REGEX = Regex("(?:^|[\\s|/,;·])(?:web(?:site)?|homepage|url|site|홈페이지|웹사이트|사이트|웹|w|h)\\s*[:.]?\\s*$", RegexOption.IGNORE_CASE)

    private val SOCIAL_HOSTS = setOf("instagram.com", "facebook.com", "linkedin.com", "twitter.com", "x.com", "youtube.com", "youtu.be", "blog.naver.com", "brunch.co.kr", "github.com")

    private val PHONE_LABEL_REGEX = Regex(
        "(t/f|tel/fax|전화/팩스|전화·팩스|mobile|mob|cellphone|cellular|cell|c[.\u00B7]\\s*p\\.?|c/p|cp|h[.\u00B7]\\s*p\\.?|h/p|hp|fax|direct|phone|tel|휴대폰|휴대전화|핸드폰|대표전화|대표번호|직통전화|직통|전화|팩스|모사전송|연락처|콜센터|고객센터|[tmfcdp])(\\s*[:.)/]?)",
        RegexOption.IGNORE_CASE,
    )
    private val STUCK_PHONE_START_REGEX = Regex("^(?:\\+82|0082|0[1-8]|1[568])")
    private val TRAILING_PHONE_LABEL_REGEX = Regex("\\s*\\((t|tel|m|mob|mobile|c|cell|hp|h[.\u00B7]p|cp|c[.\u00B7]p|f|fax|팩스|직통|대표|휴대폰|핸드폰)\\)", RegexOption.IGNORE_CASE)

    private val PAREN_KR_INTL_REGEX = Regex("\\(82[-.\\s]?0?([1-9]\\d?)\\)[-.\\s]*(\\d{3,4})[-.\\s]?(\\d{4})")
    private val INTL_PHONE_REGEX = Regex("(?:\\+|00)(?!\\s*0)\\d{1,3}[-.\\s)]+(?:\\(0\\)[-.\\s]*)?(?:\\(?\\d{1,5}\\)?[-.\\s)]+){1,4}\\d{2,5}")
    private val KOREAN_PHONE_REGEX = Regex(
        "(?:\\(?[0Oo][0-9OoIl]{1,3}\\)?[-.\\s)]+[0-9OoIl]{3,4}[-.\\s]+[0-9OoIl]{4})|(?:1[568]\\d{2}[-.\\s]\\d{4})",
    )
    private val KOREAN_COMPACT_PHONE_REGEX = Regex("\\b(?:0\\d{8,11}|1[568]\\d{6})\\b")

    private val RANGE_SUFFIX_REGEX = Regex("\\s*~\\s*\\d{1,4}\\b")
    private val EXT_PAREN_REGEX = Regex("\\s*\\(\\s*(내선|ext\\.?|ex\\.?)\\s*[:.]?\\s*(\\d{1,5})\\s*\\)", RegexOption.IGNORE_CASE)
    private val EXT_INLINE_REGEX = Regex("\\s+(내선|ext\\.?|ex\\.?)\\s*[:.]?\\s*(\\d{1,5})\\b", RegexOption.IGNORE_CASE)
    private val EXT_NUMERIC_PAREN_REGEX = Regex("\\s*\\((\\d{1,4})\\)(?!\\s*\\d)")

    private val DATE_REGEX = Regex("^(?:19|20)\\d{2}[-.]\\d{1,2}[-.]\\d{1,2}$")
    private val BRN_REGEX = Regex("^\\d{3}-\\d{2}-\\d{5}$")
    private val CRN_REGEX = Regex("^\\d{6}-\\d{7}$")

    private val NON_PHONE_LINE_KEYWORDS = listOf(
        "사업자등록번호", "사업자번호", "법인등록번호", "통신판매업", "등록번호",
        "허가번호", "신고번호", "면허번호", "brn", "crn", "계좌", "예금주", "입금",
        "발행일", "작성일", "유효기간", "인증번호",
    )

    private val KOREAN_MOBILE_PREFIXES = setOf("010", "011", "016", "017", "018", "019")
    private val KOREAN_AREA_CODES = setOf("031", "032", "033", "041", "042", "043", "044", "051", "052", "053", "054", "055", "061", "062", "063", "064")
    private val KOREAN_SPECIAL_PREFIXES = setOf("070", "080", "060", "030", "050")
    private val KOREAN_4DIGIT_PREFIXES = setOf("0502", "0503", "0504", "0505", "0506", "0507", "0508")
    private val KOREAN_REP_PREFIXES = setOf("15", "16", "18")

    private val PRIMARY_ADDRESS_LABEL_REGEX = Regex("^(?:주소|본사|사무실|사업장|head\\s+office|hq|address|addr\\.?|office|a\\.?)\\s*[:.]?\\s+", RegexOption.IGNORE_CASE)
    private val SECONDARY_ADDRESS_LABEL_REGEX = Regex("^(?:지사|공장|제\\d+공장|물류센터|영업소|branch|factory)\\s*[:.]?\\s+", RegexOption.IGNORE_CASE)
    private val POSTAL_ONLY_REGEX = Regex("^(?:우편번호\\s*|우[).:\\s]*|zip\\s*)?[(\\[]?\\d{5}[)\\].]?$", RegexOption.IGNORE_CASE)

    private val KOREAN_POSTAL_PREFIX_ADDRESS_REGEX = Regex("(?:우편번호\\s*|우[).:\\s]*|[(\\[])?\\d{5}[)\\].]?\\s+(?:서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|전북|전남|경북|경남|제주|충청|전라|경상)")
    private val KOREAN_FULL_PROVINCE_ADDRESS_REGEX = Regex("^(?:서울특별시|서울시|부산광역시|부산시|대구광역시|대구시|인천광역시|인천시|광주광역시|광주시|대전광역시|대전시|울산광역시|울산시|세종특별자치시|세종시|경기도|강원특별자치도|강원도|충청북도|충청남도|전북특별자치도|전라북도|전라남도|경상북도|경상남도|제주특별자치도|제주도)\\s*\\S+(?:구|군|시|읍|면|동|로|길|대로)")
    private val KOREAN_SHORT_PROVINCE_ADDRESS_REGEX = Regex("^(?:서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|전북|전남|경북|경남|제주)\\s+(?:\\S+(?:구|군|시|읍|면|동|로|길|대로))")
    private val KOREAN_ROAD_ADDRESS_REGEX = Regex("^(?:\\S+(?:시|군|구)\\s+)?[가-힣0-9]+(?:대로|로|길)\\s*\\d+(?:번길\\s*\\d+)?(?:-\\d+)?")
    private val ENGLISH_ADDRESS_REGEX = Regex("\\b\\d{1,5}[,]?\\s+[A-Za-z0-9\\s-]+(?:ro|gil|st\\.?|street|ave\\.?|avenue|blvd\\.?|boulevard|rd\\.?|road|dr\\.?|drive|ln\\.?|lane|way|plaza|tower|bldg\\.?|building)\\b", RegexOption.IGNORE_CASE)
    private val ENGLISH_ADDRESS_CONTINUATION_REGEX = Regex("\\b(?:korea|republic\\s+of\\s+korea|seoul|busan|incheon|daegu|daejeon|gwangju|ulsan|gyeonggi|suite|ste\\.?|floor|fl\\.?|rm\\.?|room|unit|bldg\\.?|building|tower|\\d{5})\\b", RegexOption.IGNORE_CASE)
    private val ADDRESS_CONTINUATION_REGEX = Regex("(?:지하\\s*\\d+층|\\d+층|\\bB\\d+F?\\b|\\b\\d+F\\b|\\d+호|\\d+번지|빌딩|타워|센터|스퀘어|팰리스|프라자|플라자|오피스텔|지식산업센터|테크노밸리|캠퍼스|[A-Za-z]동\\s*\\d+층|동관|서관|본관|별관|신관|우[).:\\s]*\\d{5}|\\(\\d{5}\\))", RegexOption.IGNORE_CASE)
    private val PAREN_LEGAL_DONG_REGEX = Regex("^\\([가-힣0-9]+(?:동|리|가)(?:,\\s*[^)]+)?\\)$")

    private val EXPLICIT_FIELD_LABEL_REGEX = Regex("^(name|company|corp|corporation|dept\\.?|department|division|title|position|성명|이름|회사명|회사|상호|기관|부서|직책|직급|직위|소속)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)

    private val KOREAN_CORP_MARKER_REGEX = Regex("(?:\\(주\\)|㈜|\\[주\\]|주식회사|\\(유\\)|㈲|유한회사|\\(합\\)|합자회사|\\(사\\)|사단법인|\\(재\\)|재단법인|의료법인|학교법인|협동조합|농업회사법인|영농조합법인|유한책임회사)")
    private val INLINE_KOREAN_CORP_PREFIX_REGEX = Regex("^((?:\\(주\\)|㈜|\\[주\\]|주식회사|\\(유\\)|㈲|유한회사)\\s*[^\\s|]+)\\s+")
    private val ENGLISH_CORP_SUFFIX_REGEX = Regex("\\b(?:co\\.,?\\s*ltd\\.?|ltd\\.?|inc\\.?|corp\\.?|corporation|llc|llp|plc|gmbh|k\\.k\\.|limited|incorporated|holdings)\\b\\.?", RegexOption.IGNORE_CASE)

    private val KOREAN_COMPANY_SUFFIX_REGEX = Regex("(?:그룹|홀딩스|건설|전자|제약|바이오|테크|테크놀로지|소프트|소프트웨어|랩스|스튜디오|파트너스|벤처스|캐피탈|증권|보험|은행|카드|저축은행|자산운용|물산|상사|산업|중공업|화학|에너지|통신|텔레콤|모빌리티|로보틱스|솔루션|솔루션즈|시스템|시스템즈|네트웍스|네트워크|디지털|미디어|엔터테인먼트|컴퍼니|엔지니어링|아키텍처|컨설팅|법무법인|특허법인|세무법인|회계법인|노무법인|병원|의원|치과|한의원|약국|대학교|대학|고등학교|중학교|초등학교|학원|연구원|진흥원|재단|협회|조합|공사|공단|신문|방송|일보|물류|유통|식품|푸드|제과|음료|우유|패션|화장품|코스메틱|호텔|리조트|항공|해운|기술원)$")
    private val INSTITUTION_AS_COMPANY_REGEX = Regex("^(?:한국|국립|대한|서울|부산|대구|인천|광주|대전|울산|경기|세종)[가-힣A-Za-z0-9]*(?:연구원|연구소|기술원|진흥원|공사|공단|재단|협회|센터)$")

    private val CORPORATE_GROUP_REGEX = Regex("^[가-힣A-Za-z]+(?:금융|기업|산업|건설|화학|지주|메디컬|모빌리티)그룹$")
    private val KOREAN_DEPT_TOKEN_REGEX = Regex("^[가-힣A-Za-z0-9&_-]+(?:팀|부|실|과|국|처|본부|센터|부문|파트|그룹|사업부|연구소|연구실|지점|지사)$")
    private val ENGLISH_DEPT_REGEX = Regex("^[A-Za-z0-9&\\s.-]+\\b(?:dept\\.?|department|division|team|center|lab|labs|office|group|engineering|marketing|sales|finance|operations|hr|r&d)$", RegexOption.IGNORE_CASE)

    private val COMBINED_DEPT_TITLE_REGEX = Regex("^(.+)(팀|본부|실|센터|연구소|부문|사업부|국|파트|그룹|지점|공장)장$")
    private val INVALID_DEPT_PREFIXES = setOf("부", "총괄", "수석", "책임", "선임", "공동", "각자", "임시", "전임")

    private val KOREAN_WITH_PAREN_ENGLISH_REGEX = Regex("^([가-힣\\s]{2,10})\\s*\\(([A-Za-z][A-Za-z\\s.'-]{2,40})\\)$")
    private val ENGLISH_WITH_PAREN_KOREAN_REGEX = Regex("^([A-Za-z][A-Za-z\\s.'-]{2,40})\\s*\\(([가-힣\\s]{2,10})\\)$")
    private val BILINGUAL_PAREN_REGEX = Regex("^([^(]{1,35})\\s*\\(([^)]{1,35})\\)$")

    private val ENGLISH_NAME_REGEX = Regex("^[A-Z][A-Za-z.'-]*(?:\\s+[A-Z][A-Za-z.'-]*){1,3}$")
    private val ENGLISH_LAST_FIRST_NAME_REGEX = Regex("^[A-Z]{2,20},\\s+[A-Z][A-Za-z-]*(?:\\s+[A-Z][A-Za-z-]*){0,2}$")
    private val ENGLISH_TITLE_PATTERN_REGEX = Regex(
        "^(?:head\\s+of\\s+[A-Za-z&\\s]+|" +
            "(?:(?:senior|junior|lead|principal|staff|chief|assistant|associate|deputy|executive|managing|general|project|product|engineering|sales|marketing|software|hardware|global|regional|ux|ui)\\s+){0,3}" +
            "(?:ceo|cto|cfo|coo|cmo|cpo|cio|ciso|cso|vp|svp|evp|md|gm|director|manager|engineer|developer|designer|architect|consultant|analyst|specialist|coordinator|executive|officer|president|chairman|founder|co-founder|partner|professor|attorney|counsel|lead|researcher|representative)(?:\\s+(?:of|for)\\s+[A-Za-z&\\s]+)?)$",
        RegexOption.IGNORE_CASE,
    )

    private val KOREAN_SLOGAN_REGEX = Regex("(?:함께하는|최고의\\s*파트너|만듭니다|드립니다|하겠습니다|됩니다|바꾸는|내일을|미래를|가치를|신뢰를|고객과|세상을|위하여|혁신을|꿈꾸는)")
    private val ENGLISH_SLOGAN_REGEX = Regex("\\b(?:for\\s+a\\s+better|better\\s+tomorrow|your\\s+trusted|connecting\\s+people|we\\s+build|innovating\\s+the|powered\\s+by|all\\s+rights\\s+reserved|innovation\\s+for)\\b", RegexOption.IGNORE_CASE)
    private val BOILERPLATE_REGEX = Regex("(?:사업자등록번호|사업자번호|법인등록번호|통신판매업|무단복제|개인정보처리방침|copyright|all\\s+rights\\s+reserved|iso\\s*\\d{4,5}|벤처기업|인증기업|인증서|특허등록|발행일|예금주)", RegexOption.IGNORE_CASE)

    private val KOREAN_TITLES = setOf(
        "대표이사", "대표", "공동대표", "각자대표", "공동창업자", "창업자", "사장", "부사장",
        "전무이사", "전무", "상무이사", "상무", "이사", "사외이사", "등기이사", "이사장",
        "회장", "부회장", "의장", "고문", "자문", "감사", "총괄",
        "본부장", "실장", "부문장", "센터장", "원장", "소장", "국장", "처장",
        "부장", "차장", "과장", "대리", "주임", "사원", "인턴",
        "팀장", "부팀장", "파트장", "그룹장", "지점장", "점장", "공장장", "조장", "반장",
        "수석연구원", "책임연구원", "선임연구원", "전임연구원", "주임연구원", "연구원",
        "수석매니저", "책임매니저", "선임매니저", "매니저",
        "수석디자이너", "책임디자이너", "선임디자이너", "디자이너",
        "수석엔지니어", "책임엔지니어", "선임엔지니어", "엔지니어",
        "수석", "책임", "선임", "전임", "프로", "리더", "리드", "개발자", "컨설턴트", "애널리스트", "플래너",
        "박사", "교수", "부교수", "조교수", "강사", "변호사", "변리사", "세무사", "회계사", "노무사", "법무사", "건축사", "기술사",
        "PD", "PM", "PO", "PL", "TL", "CTO", "CEO", "CFO", "COO", "CMO", "CPO", "CISO", "CIO", "CSO", "VP", "SVP", "EVP", "MD", "GM",
    )

    private val NON_SPLITTABLE_TITLES = setOf(
        "대표이사", "전무이사", "상무이사", "사외이사", "등기이사", "부사장", "부회장", "이사장",
        "부본부장", "부실장", "부소장", "부원장", "부국장", "부센터장", "부팀장", "부파트장", "부지점장",
        "부교수", "조교수", "총괄이사", "총괄본부장", "총괄팀장", "선임연구원", "책임연구원", "수석연구원",
        "전임연구원", "주임연구원", "공동대표", "각자대표", "공동창업자", "공장장", "부서장",
    )

    private val ENGLISH_TITLES = setOf(
        "ceo", "cto", "cfo", "coo", "cmo", "cpo", "cio", "ciso", "cso", "vp", "svp", "evp", "md", "gm",
        "director", "managing director", "executive director", "senior manager", "general manager",
        "project manager", "product manager", "manager", "assistant manager", "team lead", "tech lead",
        "lead", "principal", "staff", "senior", "junior", "engineer", "software engineer", "developer",
        "designer", "architect", "consultant", "analyst", "specialist", "coordinator", "executive",
        "officer", "president", "vice president", "chairman", "founder", "co-founder", "partner",
        "associate", "professor", "attorney", "counsel", "agent", "representative", "sales rep",
        "account executive", "lead designer", "researcher",
    )

    private val KOREAN_SURNAMES = setOf(
        "김", "이", "박", "최", "정", "강", "조", "윤", "장", "임", "한", "오", "서", "신", "권", "황",
        "안", "송", "전", "홍", "유", "고", "문", "양", "손", "배", "백", "허", "남", "심", "노", "하",
        "곽", "성", "차", "주", "우", "구", "라", "민", "진", "지", "엄", "채", "원", "천", "방", "공",
        "현", "함", "변", "염", "여", "추", "도", "소", "석", "선", "설", "마", "길", "연", "위", "표",
        "명", "기", "반", "왕", "금", "옥", "육", "인", "맹", "제", "모", "탁", "국", "어", "은", "편",
        "용", "예", "경", "봉", "사", "부", "가", "복", "태", "목", "피", "두", "감", "음", "빈", "동",
        "온", "호", "범", "좌", "팽", "승", "간", "상", "시", "갈", "단", "견", "당", "류", "나", "추",
    )

    private val KOREAN_COMPOUND_SURNAMES = setOf(
        "남궁", "선우", "제갈", "황보", "사공", "서문", "독고", "동방", "어금", "망절", "장곡",
    )

    private val KOREAN_NAME_STOPWORDS = setOf(
        "회사", "본사", "지사", "공장", "주소", "전화", "팩스", "메일", "이름", "성명", "소속", "직책", "직급",
        "부서", "영업", "개발", "기획", "디자인", "마케팅", "인사", "재무", "회계", "총무", "법무", "연구",
        "기술", "품질", "생산", "관리", "전략", "사업", "홍보", "고객", "지원", "센터", "연구소", "법인",
        "조합", "병원", "의원", "학교", "대학", "은행", "증권", "보험", "건설", "전자", "통신", "물류",
        "유통", "식품", "상사", "산업", "화학", "그룹", "뉴스", "일보", "신문", "방송", "주식", "유한",
        "사단", "재단", "대한민국", "한국", "코리아", "보안", "안내", "문의", "상담", "예약", "주문",
        "결제", "배송", "환불", "인증", "특허", "안전", "환경", "혁신", "신뢰", "가치", "성공", "성장",
        "도전", "열정", "창조", "정직", "협업", "소통", "글로벌", "비전", "미션", "대표번호", "대표전화",
        "배민", "하나", "우리", "신한", "국민", "기업", "농협", "미래", "현대", "삼성", "한화", "두산",
        "롯데", "효성", "대림", "금호", "강사", "장사", "이사", "대표", "감사", "고문", "부서장",
    )

    private val KOREAN_NON_NAME_SUFFIX_REGEX = Regex("(?:팀장|실장|부장|차장|과장|대리|주임|사원|이사|전무|상무|사장|대표|회장|고문|감사|소장|원장|국장|센터장|본부장|선임|책임|수석|연구원|교수|박사|변호사|변리사|세무사|회계사|노무사|매니저|디자이너|개발자|엔지니어|본부|센터|부문|파트|그룹|연구소|사업부|지사|지점|공장|본점|본사|빌딩|타워|아파트|상가|전자|건설|제약|은행|증권|보험|통신|물산|상사|산업|화학|물류|유통|식품|학교|병원|의원|치과|약국|법인|조합|협회|재단|공사|공단|테크|랩스|소프트|솔루션|시스템|스튜디오|파트너스|홀딩스|캐피탈|컴퍼니|엔지니어링|디자인|컨설팅|기획실|영업부|총무과|관리국|인사처|개발팀|비서실|홍보실|디자인실|연구실|전략실|기술실|품질부|생산부|자재부|재무부|경리부|영업팀|총무팀)$")

    private val KOREAN_PLACE_WORDS = setOf(
        "서울", "부산", "대구", "인천", "광주", "대전", "울산", "세종", "경기", "강원", "충북", "충남",
        "전북", "전남", "경북", "경남", "제주", "강남", "서초", "송파", "판교", "여의도", "종로", "마포",
        "성남", "분당", "수원", "용인", "화성", "창원", "포항",
    )
    private val KOREAN_DISTRICTS_PREFIXES = setOf("강남", "서초", "송파", "강동", "강서", "마포", "용산", "종로", "중", "성동", "광진", "동대문", "중랑", "성북", "강북", "도봉", "노원", "은평", "서대문", "양천", "구로", "금천", "영등포", "동작", "관악", "분당", "수지", "기흥", "해운대", "수영", "남")
    private val KOREAN_DONG_WORDS = setOf("역삼동", "삼성동", "논현동", "신사동", "청담동", "대치동", "판교동", "정자동", "서현동", "여의도동", "합정동", "서교동")

    private val ENGLISH_NAME_STOPWORDS = setOf(
        "company", "corp", "corporation", "inc", "ltd", "llc", "llp", "co", "group", "holdings",
        "tech", "technology", "technologies", "solutions", "systems", "labs", "studio", "partners",
        "ventures", "capital", "bank", "global", "korea", "seoul", "busan", "republic", "gangnam",
        "office", "head", "branch", "street", "road", "tower", "building", "suite", "floor",
        "team", "dept", "department", "division", "center", "engineering", "platform", "product",
        "software", "hardware", "marketing", "sales", "finance", "human", "resources", "quality",
        "assurance", "customer", "service", "design", "director", "manager", "engineer", "developer",
        "senior", "junior", "lead", "principal", "chief", "executive", "officer", "president", "vice",
        "founder", "partner", "consultant", "analyst", "specialist", "better", "tomorrow", "trusted",
        "innovation", "digital", "business", "card", "rights", "reserved",
    )

    private val SURNAME_ROMANIZATIONS = mapOf(
        "김" to setOf("kim"), "이" to setOf("lee", "yi", "rhee", "li"), "박" to setOf("park", "pak", "bak"),
        "최" to setOf("choi", "choe"), "정" to setOf("jung", "jeong", "chung"), "강" to setOf("kang", "gang"),
        "조" to setOf("cho", "jo"), "윤" to setOf("yoon", "yun"), "장" to setOf("jang", "chang"),
        "임" to setOf("lim", "im"), "한" to setOf("han"), "오" to setOf("oh", "o"),
        "서" to setOf("seo", "suh"), "신" to setOf("shin", "sin"), "권" to setOf("kwon", "gwon"),
        "황" to setOf("hwang"), "안" to setOf("ahn", "an"), "송" to setOf("song"),
        "전" to setOf("jeon", "jun", "chun"), "홍" to setOf("hong"), "유" to setOf("yoo", "yu", "ryu"),
        "고" to setOf("ko", "go", "koh"), "문" to setOf("moon", "mun"), "양" to setOf("yang"),
        "손" to setOf("son", "sohn"), "배" to setOf("bae", "pai"), "백" to setOf("baek", "paik"),
        "허" to setOf("hur", "heo", "huh"), "남" to setOf("nam"), "심" to setOf("shim", "sim"),
        "노" to setOf("noh", "ro", "roh"), "하" to setOf("ha"), "곽" to setOf("kwak", "gwak"),
        "성" to setOf("sung", "seong"), "차" to setOf("cha"), "주" to setOf("joo", "ju", "choo"),
        "우" to setOf("woo", "u"), "구" to setOf("koo", "gu"), "민" to setOf("min"),
        "진" to setOf("jin"), "지" to setOf("ji", "jee"), "엄" to setOf("eom", "um"),
        "채" to setOf("chae"), "원" to setOf("won"), "천" to setOf("cheon", "chun"),
        "방" to setOf("bang", "pang"), "공" to setOf("kong", "gong"), "현" to setOf("hyun", "hyeon"),
        "함" to setOf("ham"), "변" to setOf("byun", "byeon"), "염" to setOf("yeom"),
        "여" to setOf("yeo"), "추" to setOf("choo", "chu"), "도" to setOf("do"),
        "소" to setOf("so"), "석" to setOf("seok", "suk"), "선" to setOf("sun", "seon"),
        "설" to setOf("seol", "sul"), "마" to setOf("ma"), "길" to setOf("gil", "kil"),
        "연" to setOf("yeon", "yun"), "위" to setOf("wi"), "표" to setOf("pyo"),
        "명" to setOf("myung", "myeong"), "기" to setOf("ki", "gi"), "반" to setOf("ban"),
        "왕" to setOf("wang"), "금" to setOf("geum", "kum"), "옥" to setOf("ok"),
        "인" to setOf("in"), "맹" to setOf("maeng"), "제" to setOf("je"),
        "모" to setOf("mo"), "탁" to setOf("tak"), "국" to setOf("guk", "kook"),
        "어" to setOf("eo"), "은" to setOf("eun"), "편" to setOf("pyeon"),
        "용" to setOf("yong"), "예" to setOf("ye"), "경" to setOf("kyung", "gyeong"),
        "봉" to setOf("bong"),
        "남궁" to setOf("namgung", "namkoong"), "선우" to setOf("sunwoo", "seonwoo"),
        "제갈" to setOf("jegal"), "황보" to setOf("hwangbo"), "사공" to setOf("sagong"),
        "서문" to setOf("seomun"), "독고" to setOf("dokgo"), "동방" to setOf("dongbang"),
    )

    /** Stage-1 rule parse enhanced by an optional Stage-2 non-generative ML classifier and font-size hints. */
    fun parseHybrid(
        text: String,
        classifier: FragmentClassifier?,
        largeTextHints: List<String> = emptyList(),
    ): CardFields {
        val ruleFields = parse(text)
        if (text.isBlank()) return ruleFields
        val ambiguous = if (classifier != null) extractAmbiguousSegments(text) else emptyList()
        val predictions = if (classifier != null && ambiguous.isNotEmpty()) {
            runCatching { classifier.classifyBatch(ambiguous.map { it.text }) }.getOrNull()
        } else null
        var result = if (predictions != null && predictions.size == ambiguous.size) {
            HybridMerger.merge(
                base = ruleFields,
                segments = ambiguous,
                predictions = predictions,
                hasStrongCompany = ::hasStrongCompanySignal,
                normalizeKoreanName = { raw ->
                    collapseSpacedHangulName(raw) ?: normalizeExtractedName(raw)
                },
            )
        } else ruleFields

        // Size-aware fallback: if Korean name is still empty, check large-font OCR boxes first.
        if (result.name.isBlank() && largeTextHints.isNotEmpty()) {
            val largeKo = largeTextHints.firstNotNullOfOrNull { hint ->
                val collapsed = collapseSpacedHangulName(cleanDanglingSeparators(hint))
                if (collapsed != null && isLikelyKoreanName(collapsed, allowTwoChar = true) &&
                    !hasStrongCompanySignal(collapsed) && !isTitleOnly(collapsed) && !isStrictDepartment(collapsed) &&
                    !collapsed.equals(result.company, ignoreCase = true)
                ) collapsed else null
            }
            if (largeKo != null) {
                result = result.copy(name = largeKo)
            }
        }
        return result
    }

    internal fun hasStrongCompanySignal(value: String): Boolean {
        val v = normalizeSpaces(value)
        return v.isNotEmpty() && (hasCorporateMarker(v) || looksLikeCompanyNoun(v) || CORPORATE_GROUP_REGEX.matches(v))
    }

    /** Extracts deduplicated Stage-1-unclaimed text fragments for Stage-2 classification. */
    internal fun extractAmbiguousSegments(text: String, limit: Int = 24): List<HybridMerger.AmbiguousSegment> {
        if (text.isBlank()) return emptyList()
        val lines = preprocessLines(text).filterNot { it.working.trim() == BACK_OCR_MARKER }
        if (lines.isEmpty()) return emptyList()

        val seen = linkedMapOf<String, HybridMerger.AmbiguousSegment>()
        fun push(raw: String, labeled: Boolean = false) {
            val cleaned = cleanDanglingSeparators(raw)
            if (cleaned.length < 2 || cleaned.length > 96) return
            if (isBoilerplateOrLicenseOnly(cleaned) || isStandaloneContactLabelOnly(cleaned) || isNoiseOnly(cleaned)) return
            val key = cleaned.lowercase()
            if (key in seen) {
                if (labeled && !seen[key]!!.isExplicitlyLabeled) {
                    seen[key] = seen[key]!!.copy(isExplicitlyLabeled = true)
                }
                return
            }
            if (seen.size >= limit) return
            seen[key] = HybridMerger.AmbiguousSegment(
                text = cleaned,
                isExplicitlyLabeled = labeled,
                hasCorporateMarker = hasCorporateMarker(cleaned),
            )
        }

        for (line in lines) {
            var work = line.working
            while (true) {
                val m = extractEmail(work) ?: break
                work = removeSpan(work, m.start, m.end)
            }
            while (true) {
                val m = extractWebsite(work) ?: break
                work = removeSpan(work, m.start, m.end)
            }
            val numRes = extractNumbersFromLine(work)
            work = cleanDanglingSeparators(numRes.remaining)
            if (work.isBlank()) continue

            for (pipePart in splitStrongSeparators(work)) {
                val piece = cleanDanglingSeparators(pipePart)
                if (piece.isBlank() || isBoilerplateOrLicenseOnly(piece) || isNoiseOnly(piece)) continue
                val explicit = parseExplicitLabel(piece)
                if (explicit != null) {
                    push(explicit.value, labeled = true)
                    continue
                }
                val inlineCorp = splitInlineCompanyAndRemainder(piece)
                if (inlineCorp != null) {
                    push(inlineCorp.first)
                    for (sub in splitRoleSubSeparators(inlineCorp.second)) push(sub)
                    continue
                }
                val subs = splitRoleSubSeparators(piece)
                if (subs.size > 1) {
                    for (sub in subs) push(sub)
                } else {
                    push(piece)
                }
            }
        }
        return seen.values.toList()
    }
}
