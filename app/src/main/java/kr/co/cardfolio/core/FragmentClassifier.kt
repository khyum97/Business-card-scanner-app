package kr.co.cardfolio.core

/** Non-generative prediction for a single ambiguous business-card fragment. */
data class FragmentPrediction(
    val label: String,
    val confidence: Float,
)

/**
 * Stage-2 classifier interface for ambiguous text fragments left after crisp
 * regex extraction (email, website, phone, fax, BRN/date/postal/ISO).
 * Implementations MUST never fabricate or mutate text characters.
 */
interface FragmentClassifier : AutoCloseable {
    fun classifyBatch(texts: List<String>): List<FragmentPrediction>
    override fun close() {}
}

/** Pure-Kotlin hybrid merger combining Stage-1 rule output with Stage-2 ML votes. */
object HybridMerger {
    const val LABEL_NAME_KO = "name_ko"
    const val LABEL_NAME_EN = "name_en"
    const val LABEL_COMPANY = "company"
    const val LABEL_DEPARTMENT = "department"
    const val LABEL_TITLE_KO = "title_ko"
    const val LABEL_TITLE_EN = "title_en"
    const val LABEL_ADDRESS = "address"
    const val LABEL_IGNORE = "ignore"

    const val FILL_THRESHOLD = 0.65f
    const val ADDRESS_FILL_THRESHOLD = 0.70f
    const val CORRECT_THRESHOLD = 0.85f

    data class AmbiguousSegment(
        val text: String,
        val isExplicitlyLabeled: Boolean = false,
        val hasCorporateMarker: Boolean = false,
    )

    fun merge(
        base: CardFields,
        segments: List<AmbiguousSegment>,
        predictions: List<FragmentPrediction>,
        hasStrongCompany: (String) -> Boolean,
        normalizeKoreanName: (String) -> String = { it.replace(" ", "").trim() },
    ): CardFields {
        if (segments.isEmpty() || segments.size != predictions.size) return base

        data class Vote(val seg: AmbiguousSegment, val pred: FragmentPrediction)
        val votes = segments.zip(predictions).map { (s, p) -> Vote(s, p) }
        val voteByNorm = votes.associateBy { it.seg.text.trim().lowercase() }

        fun bestFor(label: String, minConf: Float, exclude: Set<String> = emptySet()): String? =
            votes.filter {
                !it.seg.isExplicitlyLabeled &&
                    it.pred.label == label &&
                    it.pred.confidence >= minConf &&
                    it.seg.text.trim().lowercase() !in exclude
            }.maxByOrNull { it.pred.confidence }?.seg?.text?.trim()

        var name = base.name
        var nameEn = base.nameEn
        var company = base.company
        var department = base.department
        var title = base.title
        var titleEn = base.titleEn
        var address = base.address

        // 1. Very conservative correction of weak rule-assigned `company` (no corp marker / suffix).
        if (company.isNotBlank() && !hasStrongCompany(company)) {
            val compKey = company.trim().lowercase()
            val compVote = voteByNorm[compKey]
            if (compVote != null && !compVote.seg.isExplicitlyLabeled && compVote.pred.confidence >= CORRECT_THRESHOLD) {
                when (compVote.pred.label) {
                    LABEL_IGNORE -> company = ""
                    LABEL_DEPARTMENT -> {
                        if (department.isBlank()) department = company
                        company = ""
                    }
                    LABEL_TITLE_KO -> {
                        if (title.isBlank()) title = company
                        company = ""
                    }
                    LABEL_TITLE_EN -> {
                        if (titleEn.isBlank()) titleEn = company
                        company = ""
                    }
                    LABEL_NAME_KO -> {
                        if (name.isBlank()) name = normalizeKoreanName(company)
                        company = ""
                    }
                    LABEL_NAME_EN -> {
                        if (nameEn.isBlank()) nameEn = company
                        company = ""
                    }
                    LABEL_ADDRESS -> {
                        if (address.isBlank()) address = company
                        company = ""
                    }
                }
            }
        }

        // 2. Conservative guard against a slogan/ignore fragment leaking into weak name/dept/title.
        fun isStrongIgnore(value: String): Boolean {
            val v = voteByNorm[value.trim().lowercase()] ?: return false
            return !v.seg.isExplicitlyLabeled &&
                v.pred.label == LABEL_IGNORE &&
                v.pred.confidence >= 0.92f
        }
        if (department.isNotBlank() && !department.contains("/") && isStrongIgnore(department)) {
            department = ""
        }
        if (name.isNotBlank() && isStrongIgnore(name)) {
            name = ""
        }
        if (nameEn.isNotBlank() && isStrongIgnore(nameEn)) {
            nameEn = ""
        }

        // 3. Fill empty fields from high-confidence ML votes (original fragment text preserved).
        if (name.isBlank()) {
            bestFor(LABEL_NAME_KO, FILL_THRESHOLD)?.let { cand ->
                val collapsed = normalizeKoreanName(cand)
                if (collapsed.isNotBlank()) name = collapsed
            }
        }
        if (nameEn.isBlank()) {
            bestFor(LABEL_NAME_EN, FILL_THRESHOLD)?.let { nameEn = it }
        }

        val usedPerson = setOfNotNull(
            name.trim().lowercase().takeIf { it.isNotEmpty() },
            nameEn.trim().lowercase().takeIf { it.isNotEmpty() },
        )

        if (department.isBlank()) {
            bestFor(LABEL_DEPARTMENT, FILL_THRESHOLD, exclude = usedPerson)?.let { department = it }
        }
        if (title.isBlank()) {
            bestFor(LABEL_TITLE_KO, FILL_THRESHOLD, exclude = usedPerson)?.let { title = it }
        }
        if (titleEn.isBlank()) {
            bestFor(LABEL_TITLE_EN, FILL_THRESHOLD, exclude = usedPerson)?.let { titleEn = it }
        }

        val usedNonCompany = usedPerson + listOf(department, title, titleEn)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

        if (company.isBlank()) {
            bestFor(LABEL_COMPANY, FILL_THRESHOLD, exclude = usedNonCompany)?.let { company = it }
        }

        if (address.isBlank()) {
            bestFor(LABEL_ADDRESS, ADDRESS_FILL_THRESHOLD, exclude = usedNonCompany)?.let { address = it }
        }

        // Final anti-collision guard: never mirror person name into company.
        if (company.isNotBlank() && company.trim().lowercase() in usedPerson) {
            company = ""
        }

        // Never mutate crisp Stage-1 fields (phones, fax, email, website, memo).
        return base.copy(
            name = name,
            nameEn = nameEn,
            company = company,
            department = department,
            title = title,
            titleEn = titleEn,
            address = address,
        )
    }
}
