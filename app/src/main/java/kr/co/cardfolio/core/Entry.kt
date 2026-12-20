package kr.co.cardfolio.core

data class ContactRef(val id: Long, val version: Long, val target: SaveTarget)

data class Entry(
    val id: Long = 0,
    val fields: CardFields = CardFields(),
    val image: String? = null,
    val backImage: String? = null,
    val ocr: String = "",
    val created: Long = System.currentTimeMillis(),
    val favorite: Boolean = false,
    val mine: Boolean = false,
    val contact: ContactRef? = null,
    val tags: String = "",
    val prevCardId: Long? = null,
    val archivedAt: Long = 0L,
    val accentRgb: Int? = null,
    val accentBucket: String = "",
    val accentZone: String = "",
) {
    val isArchived: Boolean get() = archivedAt > 0L
}
