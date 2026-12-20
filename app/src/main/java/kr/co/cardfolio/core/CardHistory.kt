package kr.co.cardfolio.core

data class FieldDiff(
    val key: String,
    val label: String,
    val before: String,
    val after: String,
    val defaultApply: Boolean,
)

/**
 * Pure-Kotlin helper for (4) 승진·이직 전후 보기 (before/after comparison and history chains).
 */
object CardHistory {
    private fun norm(s: String): String = s.trim().replace(Regex("""\s+"""), " ")

    fun computeDiffs(old: CardFields, incoming: CardFields): List<FieldDiff> {
        val pairs = listOf(
            Triple("company", "회사명", old.company to incoming.company),
            Triple("department", "부서", old.department to incoming.department),
            Triple("title", "직함", old.title to incoming.title),
            Triple("titleEn", "영문 직함", old.titleEn to incoming.titleEn),
            Triple("phone1", "전화번호 1", old.phone1 to incoming.phone1),
            Triple("phone2", "전화번호 2", old.phone2 to incoming.phone2),
            Triple("phone3", "전화번호 3", old.phone3 to incoming.phone3),
            Triple("fax", "팩스", old.fax to incoming.fax),
            Triple("email", "이메일", old.email to incoming.email),
            Triple("address", "주소", old.address to incoming.address),
            Triple("website", "웹사이트", old.website to incoming.website),
            Triple("name", "이름", old.name to incoming.name),
            Triple("nameEn", "영문 이름", old.nameEn to incoming.nameEn),
        )
        val baseDiffs = pairs.mapNotNull { (key, label, values) ->
            val before = values.first.trim()
            val after = values.second.trim()
            if (norm(before) == norm(after)) null
            else FieldDiff(
                key = key,
                label = label,
                before = before,
                after = after,
                // Pre-check only non-blank replacements so missing fields on a new card never wipe old data accidentally.
                defaultApply = after.isNotBlank(),
            )
        }
        // Surface inherited memo explicitly so the user sees it before updating (or exporting to Contacts).
        val oldMemo = old.memo.trim()
        val newMemo = incoming.memo.trim()
        val memoDiff = if (oldMemo.isNotEmpty() && oldMemo != newMemo && oldMemo !in newMemo) {
            val preview = if (newMemo.isEmpty()) "$oldMemo (이전 메모 유지)" else "$oldMemo\n---\n$newMemo"
            val fits = preview.length <= CardBackup.MAX_MEMO_CHARS
            FieldDiff(
                key = "memo",
                label = if (fits) "메모 (이전 내용 합치기)" else "메모 (용량 초과로 합치기 불가)",
                before = oldMemo,
                after = if (fits) preview else newMemo,
                defaultApply = fits,
            )
        } else null
        return if (memoDiff != null) baseDiffs + memoDiff else baseDiffs
    }

    /**
     * Merges selected diff fields from incoming onto old, preserving unselected fields.
     * Old memo is ONLY carried forward when "memo" is explicitly included in selectedKeys
     * (and total length stays within CardBackup.MAX_MEMO_CHARS).
     */
    fun applySelected(old: CardFields, incoming: CardFields, selectedKeys: Set<String>): CardFields {
        fun pick(key: String, oldVal: String, newVal: String): String =
            if (key in selectedKeys) newVal.trim() else oldVal.trim()

        val oldMemo = old.memo.trim()
        val newMemo = incoming.memo.trim()
        val mergedMemo = if ("memo" in selectedKeys && oldMemo.isNotEmpty()) {
            val combined = when {
                newMemo.isEmpty() || newMemo == oldMemo -> oldMemo
                oldMemo in newMemo -> newMemo
                newMemo in oldMemo -> oldMemo
                else -> "$oldMemo\n---\n$newMemo"
            }
            if (combined.length <= CardBackup.MAX_MEMO_CHARS) combined else newMemo
        } else {
            newMemo
        }
        return CardFields(
            name = pick("name", old.name, incoming.name),
            nameEn = pick("nameEn", old.nameEn, incoming.nameEn),
            company = pick("company", old.company, incoming.company),
            department = pick("department", old.department, incoming.department),
            title = pick("title", old.title, incoming.title),
            titleEn = pick("titleEn", old.titleEn, incoming.titleEn),
            phone1 = pick("phone1", old.phone1, incoming.phone1),
            phone2 = pick("phone2", old.phone2, incoming.phone2),
            phone3 = pick("phone3", old.phone3, incoming.phone3),
            fax = pick("fax", old.fax, incoming.fax),
            email = pick("email", old.email, incoming.email),
            address = pick("address", old.address, incoming.address),
            website = pick("website", old.website, incoming.website),
            memo = mergedMemo,
        ).trimmed()
    }

    /** Short Korean diff summary for timeline rows (e.g. "회사: A사 → B사 · 직함: 대리 → 과장"). */
    fun summaryLine(old: CardFields, incoming: CardFields): String {
        val diffs = computeDiffs(old, incoming)
        if (diffs.isEmpty()) return "동일 정보 갱신"
        val prioritized = diffs.sortedBy {
            when (it.key) {
                "company" -> 0
                "title" -> 1
                "department" -> 2
                "phone1", "phone2", "phone3" -> 3
                else -> 4
            }
        }
        return prioritized.take(2).joinToString(" · ") { d ->
            val b = d.before.ifBlank { "없음" }
            val a = d.after.ifBlank { "삭제" }
            "${d.label}: $b → $a"
        } + if (prioritized.size > 2) " 외 ${prioritized.size - 2}건" else ""
    }

    /** Walks prevCardId links safely (cycle-proof), returning predecessors newest -> oldest. */
    fun predecessorsOf(entry: Entry, allCards: List<Entry>): List<Entry> {
        val byId = allCards.associateBy { it.id }
        val visited = HashSet<Long>().apply { if (entry.id > 0L) add(entry.id) }
        val result = ArrayList<Entry>()
        var cursor = entry.prevCardId
        while (cursor != null && cursor > 0L && visited.add(cursor)) {
            val prev = byId[cursor] ?: break
            result.add(prev)
            cursor = prev.prevCardId
        }
        return result
    }

    /** Returns the newer card that superseded this archived card, if present. */
    fun successorOf(entry: Entry, allCards: List<Entry>): Entry? =
        if (entry.id <= 0L) null
        else allCards.filter { it.prevCardId == entry.id && it.id != entry.id }
            .maxByOrNull { it.created }
}
