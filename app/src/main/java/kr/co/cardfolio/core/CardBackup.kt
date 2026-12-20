package kr.co.cardfolio.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Arrays
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupPrefs(
    val defaultTarget: SaveTarget = SaveTarget.Book,
    val aiAssistEnabled: Boolean = true,
    val shareScope: ShareScope = ShareScope.ALL,
    val customTagPresets: List<String> = emptyList(),
)

data class BackupPayload(
    val schemaVersion: Int = CardBackup.MANIFEST_VERSION,
    val exportedAt: Long,
    val appVersion: String,
    val cards: List<Entry>,
    val ownCard: Entry?,
    val prefs: BackupPrefs,
    // Maps child card index -> parent card index inside `cards` (device-independent history links).
    val prevLinks: Map<Int, Int> = emptyMap(),
)

data class BackupSummary(
    val exportedAt: Long,
    val appVersion: String,
    val cardCount: Int,
    val hasOwnCard: Boolean,
    val photoCount: Int,
    val newCount: Int,
    val duplicateCount: Int,
)

data class MergePlan(
    val toImport: List<Entry>,
    val skippedDuplicates: Int,
    val importOwnCard: Boolean,
    val applyPrefs: Boolean,
    val importPrevIndices: Map<Int, Int> = emptyMap(),
    val importPrevExistingIds: Map<Int, Long> = emptyMap(),
)

data class RestoreResult(
    val importedCards: Int,
    val skippedDuplicates: Int,
    val restoredOwnCard: Boolean,
    val restoredPrefs: Boolean,
    val missingPhotos: Int,
)

class BackupException(
    val kind: Kind,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind {
        PASSWORD_TOO_SHORT,
        UNSUPPORTED_FORMAT,
        BAD_PASSWORD_OR_CORRUPTED,
        TOO_LARGE,
        INVALID_CONTENT,
    }
}

/**
 * Pure-Kotlin, zero-dependency offline encrypted backup engine (.cfbak).
 * Chunked Streaming AEAD Format v1 (constant ~256 KiB memory, safe on Android Conscrypt):
 *   header (42B): "CFBK01"(6) + version=1(1) + reserved=0(3) + iterationsBE(4) + salt(16) + baseNonce(12)
 *   chunks (0..N): isFinal(1B: 0|1) + plainLenBE(4B) + AES-256-GCM(nonce=baseNonce^chunkIdx, AAD=header+chunkIdx+isFinal+plainLen, plaintext)
 */
object CardBackup {
    private val MAGIC = byteArrayOf('C'.code.toByte(), 'F'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte(), '0'.code.toByte(), '1'.code.toByte())
    const val FORMAT_VERSION: Byte = 1
    const val HEADER_BYTES = 42
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val GCM_TAG_BITS = 128
    const val GCM_TAG_BYTES = 16
    const val CHUNK_BYTES = 256 * 1024
    const val CHUNK_FRAME_HEADER_BYTES = 5 // isFinal(1) + plainLenBE(4)
    const val DEFAULT_ITERATIONS = 210_000
    const val MIN_ITERATIONS = 10_000
    const val MAX_ITERATIONS = 1_000_000
    const val MIN_PASSWORD_LENGTH = 8
    const val MANIFEST_NAME = "manifest.json"
    const val MANIFEST_VERSION = 1

    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 512L * 1024 * 1024
    // Separate headroom for ZIP headers/central directory and incompressible DEFLATE overhead.
    const val MAX_ZIP_FILE_BYTES = 528L * 1024 * 1024
    // Allows room above MAX_ZIP_FILE_BYTES for chunk headers and GCM tags so valid exports always import.
    const val MAX_ENCRYPTED_BYTES = 544L * 1024 * 1024
    const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
    const val MAX_IMAGE_BYTES = 20 * 1024 * 1024
    const val MAX_ZIP_ENTRIES = 10_000
    const val MAX_CARD_COUNT = 20_000

    // Per-field character limits keeping every SQLite row comfortably under Android's ~2 MB CursorWindow limit.
    const val MAX_SHORT_FIELD_CHARS = 500
    const val MAX_ADDRESS_CHARS = 3_000
    const val MAX_MEMO_CHARS = 50_000
    const val MAX_OCR_CHARS = 100_000
    const val MAX_TAGS_CHARS = 500
    const val MAX_APP_VERSION_CHARS = 64

    private const val IO_BUF = 64 * 1024
    private val safeImageName = Regex("""^[A-Za-z0-9_-]{1,80}\.jpg$""")
    private val extExtract = Regex("""(?i)(?:\(?내선|\(?ext\.?|ex\.?|x)\s*[:.]?\s*(\d{1,5})\)?$""")
    private val companyStrip = Regex("""(?i)(\(주\)|㈜|\[주]|주식회사|\(유\)|㈲|유한회사|co\.,?\s*ltd\.?|inc\.?|corp\.?|llc|ltd\.?)""")
    private val dialCheck = Regex("""\+?[0-9]{3,15}""")
    private val krCell = Regex("""01[016789][0-9]{7,8}""")
    private val rng = SecureRandom()

    fun isSafeImageName(name: String): Boolean = safeImageName.matches(name)

    fun isJpegHeader(bytes: ByteArray, length: Int = bytes.size): Boolean =
        length >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF

    fun writeEncryptedBackup(
        payload: BackupPayload,
        password: CharArray,
        tempZipFile: File,
        output: OutputStream,
        imageProvider: (String) -> InputStream?,
        iterations: Int = DEFAULT_ITERATIONS,
        chunkSize: Int = CHUNK_BYTES,
    ) {
        if (password.size < MIN_PASSWORD_LENGTH) {
            throw BackupException(BackupException.Kind.PASSWORD_TOO_SHORT, "비밀번호는 ${MIN_PASSWORD_LENGTH}자 이상이어야 해요.")
        }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "Unsupported iteration count: $iterations" }
        require(chunkSize in 1024..CHUNK_BYTES) { "Unsupported chunk size: $chunkSize" }
        val pwCopy = password.copyOf()
        var keyBytes: ByteArray? = null
        try {
            val writtenImages = HashSet<String>()
            var totalBytes = 0L
            var entryCount = 0
            val allEntries = buildList {
                payload.ownCard?.let { add(it) }
                addAll(payload.cards)
            }
            if (payload.cards.size > MAX_CARD_COUNT) {
                throw BackupException(BackupException.Kind.TOO_LARGE, "백업할 명함 수가 너무 많아요.")
            }
            val manifestBytes = encodeManifestBounded(payload, MAX_MANIFEST_BYTES)
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempZipFile), IO_BUF)).use { zos ->
                zos.setLevel(Deflater.DEFAULT_COMPRESSION)
                zos.putNextEntry(ZipEntry(MANIFEST_NAME))
                zos.write(manifestBytes)
                zos.closeEntry()
                entryCount++
                totalBytes += manifestBytes.size

                for (entry in allEntries) {
                    for (imgName in listOfNotNull(entry.image, entry.backImage)) {
                        if (!isSafeImageName(imgName) || !writtenImages.add(imgName)) continue
                        val stream = imageProvider(imgName) ?: continue
                        stream.use { input ->
                            val buf = ByteArray(IO_BUF)
                            val firstRead = input.read(buf)
                            if (firstRead <= 0) return@use
                            if (entryCount + 1 > MAX_ZIP_ENTRIES) {
                                throw BackupException(BackupException.Kind.TOO_LARGE, "백업 파일 개수가 허용 범위를 넘었어요.")
                            }
                            if (firstRead > MAX_IMAGE_BYTES || totalBytes + firstRead > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                                throw BackupException(BackupException.Kind.TOO_LARGE, "백업 전체 용량이 허용 범위를 넘었어요.")
                            }
                            zos.putNextEntry(ZipEntry("images/$imgName"))
                            entryCount++
                            var entryBytes = firstRead.toLong()
                            zos.write(buf, 0, firstRead)
                            totalBytes += firstRead
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                entryBytes += n
                                totalBytes += n
                                if (entryBytes > MAX_IMAGE_BYTES || totalBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                                    throw BackupException(BackupException.Kind.TOO_LARGE, "백업 사진 용량이 허용 범위를 넘었어요.")
                                }
                                zos.write(buf, 0, n)
                            }
                            zos.closeEntry()
                        }
                    }
                }
            }

            if (tempZipFile.length() > MAX_ZIP_FILE_BYTES) {
                throw BackupException(BackupException.Kind.TOO_LARGE, "백업 압축 파일이 허용 크기를 넘었어요.")
            }

            // Stream-encrypt tempZipFile in independent authenticated chunks (bounded RAM even on Conscrypt).
            val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
            val baseNonce = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
            val header = buildHeader(iterations, salt, baseNonce)
            keyBytes = deriveKey(pwCopy, salt, iterations)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val bos = BufferedOutputStream(output, IO_BUF)
            bos.write(header)
            var writtenEnc = HEADER_BYTES.toLong()

            val curBuf = ByteArray(chunkSize)
            val nextBuf = ByteArray(chunkSize)
            var chunkIndex = 0
            BufferedInputStream(FileInputStream(tempZipFile), IO_BUF).use { fis ->
                var curLen = readUpTo(fis, curBuf)
                while (true) {
                    val nextLen = if (curLen == chunkSize) readUpTo(fis, nextBuf) else 0
                    val isFinal = nextLen == 0
                    val frameHeader = buildChunkFrameHeader(isFinal, curLen)
                    val aad = buildChunkAad(header, chunkIndex, frameHeader)
                    cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, chunkNonce(baseNonce, chunkIndex)))
                    cipher.updateAAD(aad)
                    val ct = cipher.doFinal(curBuf, 0, curLen)
                    writtenEnc += frameHeader.size + ct.size
                    if (writtenEnc > MAX_ENCRYPTED_BYTES) {
                        throw BackupException(BackupException.Kind.TOO_LARGE, "암호화 백업 파일이 허용 크기를 넘었어요.")
                    }
                    bos.write(frameHeader)
                    bos.write(ct)
                    if (isFinal) break
                    System.arraycopy(nextBuf, 0, curBuf, 0, nextLen)
                    curLen = nextLen
                    chunkIndex++
                }
            }
            bos.flush()
        } finally {
            Arrays.fill(pwCopy, '\u0000')
            keyBytes?.let { Arrays.fill(it, 0.toByte()) }
            tempZipFile.delete()
        }
    }

    /**
     * Verifies header + every chunk's AES-256-GCM tag (including index, isFinal, and EOF check)
     * before returning tempZipFile. Deletes tempZipFile immediately on any failure.
     */
    fun decryptToZipFile(
        input: InputStream,
        password: CharArray,
        tempZipFile: File,
    ) {
        if (password.isEmpty()) {
            throw BackupException(BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED, "비밀번호를 입력해 주세요.")
        }
        val pwCopy = password.copyOf()
        var keyBytes: ByteArray? = null
        var succeeded = false
        try {
            val bis = BufferedInputStream(input, IO_BUF)
            val header = ByteArray(HEADER_BYTES)
            readFully(bis, header)
            val (iterations, salt, baseNonce) = parseHeader(header)
            keyBytes = deriveKey(pwCopy, salt, iterations)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val frameHeader = ByteArray(CHUNK_FRAME_HEADER_BYTES)
            var totalEnc = HEADER_BYTES.toLong()
            var totalPlain = 0L
            var chunkIndex = 0
            var sawFinal = false

            BufferedOutputStream(FileOutputStream(tempZipFile), IO_BUF).use { fos ->
                while (!sawFinal) {
                    readFully(bis, frameHeader)
                    val flag = frameHeader[0].toInt() and 0xFF
                    if (flag != 0 && flag != 1) {
                        throw BackupException(BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED, "백업 파일이 손상되었어요.")
                    }
                    val isFinal = flag == 1
                    val plainLen = ByteBuffer.wrap(frameHeader, 1, 4).int
                    if (plainLen < 0 || plainLen > CHUNK_BYTES || (!isFinal && plainLen == 0)) {
                        throw BackupException(BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED, "백업 파일이 손상되었어요.")
                    }
                    val ctLen = plainLen + GCM_TAG_BYTES
                    totalEnc += CHUNK_FRAME_HEADER_BYTES + ctLen
                    if (totalEnc > MAX_ENCRYPTED_BYTES) {
                        throw BackupException(BackupException.Kind.TOO_LARGE, "백업 파일이 허용 크기를 넘었어요.")
                    }
                    val ct = ByteArray(ctLen)
                    readFully(bis, ct)
                    val aad = buildChunkAad(header, chunkIndex, frameHeader)
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, chunkNonce(baseNonce, chunkIndex)))
                    cipher.updateAAD(aad)
                    val plain = cipher.doFinal(ct)
                    totalPlain += plain.size
                    if (totalPlain > MAX_ZIP_FILE_BYTES) {
                        throw BackupException(BackupException.Kind.TOO_LARGE, "백업 파일이 허용 크기를 넘었어요.")
                    }
                    if (plain.isNotEmpty()) fos.write(plain)
                    sawFinal = isFinal
                    chunkIndex++
                }
                if (bis.read() != -1) {
                    throw BackupException(BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED, "백업 파일 끝에 예상치 못한 데이터가 있어요.")
                }
                fos.flush()
            }
            succeeded = true
        } catch (e: BackupException) {
            throw e
        } catch (e: AEADBadTagException) {
            throw BackupException(
                BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED,
                "비밀번호가 맞지 않거나 백업 파일이 손상되었어요.",
                e,
            )
        } catch (e: EOFException) {
            throw BackupException(
                BackupException.Kind.UNSUPPORTED_FORMAT,
                "명함첩 백업 파일(.cfbak)이 아니거나 파일이 잘렸어요.",
                e,
            )
        } catch (e: Exception) {
            throw BackupException(
                BackupException.Kind.BAD_PASSWORD_OR_CORRUPTED,
                "백업 파일을 풀지 못했어요. 비밀번호와 파일 상태를 확인해 주세요.",
                e,
            )
        } finally {
            Arrays.fill(pwCopy, '\u0000')
            keyBytes?.let { Arrays.fill(it, 0.toByte()) }
            if (!succeeded) tempZipFile.delete()
        }
    }

    /** Reads and validates manifest.json + referenced image availability from an authenticated ZIP. */
    fun readPayload(zipFile: File): BackupPayload {
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            var entryCount = 0
            var manifestEntry: ZipEntry? = null
            val imageNames = HashSet<String>()
            while (entries.hasMoreElements()) {
                val ze = entries.nextElement()
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw BackupException(BackupException.Kind.TOO_LARGE, "백업 안의 파일 개수가 너무 많아요.")
                }
                val name = ze.name
                when {
                    name == MANIFEST_NAME -> {
                        if (manifestEntry != null) {
                            throw BackupException(BackupException.Kind.INVALID_CONTENT, "중복된 manifest.json이 들어 있어요.")
                        }
                        manifestEntry = ze
                    }
                    name.startsWith("images/") -> {
                        val base = name.removePrefix("images/")
                        if (!isSafeImageName(base) || !imageNames.add(base)) {
                            throw BackupException(BackupException.Kind.INVALID_CONTENT, "유효하지 않은 사진 경로가 들어 있어요.")
                        }
                    }
                    else -> throw BackupException(BackupException.Kind.INVALID_CONTENT, "허용되지 않은 파일이 백업에 들어 있어요.")
                }
            }
            val manifest = manifestEntry
                ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "백업 정보(manifest.json)를 찾지 못했어요.")
            val manifestText = zip.getInputStream(manifest).use { input ->
                readBoundedBytes(input, MAX_MANIFEST_BYTES).toString(StandardCharsets.UTF_8)
            }
            return decodeManifest(manifestText)
        }
    }

    /**
     * Copies one allow-listed image entry out of the verified ZIP.
     * Returns null ONLY if the entry is missing, unsafe, empty, or not a JPEG.
     * Propagates IOException on destination write failures (e.g. disk full) so DB transactions roll back cleanly.
     */
    fun copyVerifiedImage(
        zip: ZipFile,
        imageName: String,
        targetFile: File,
        totalBytesSoFar: Long,
    ): Long? {
        if (!isSafeImageName(imageName)) return null
        val ze = zip.getEntry("images/$imageName") ?: return null
        val buf = ByteArray(IO_BUF)
        var entryBytes = 0L
        var wrote = false
        try {
            zip.getInputStream(ze).use { input ->
                val firstRead = input.read(buf)
                if (firstRead <= 0 || !isJpegHeader(buf, firstRead)) return null
                entryBytes = firstRead.toLong()
                if (totalBytesSoFar + entryBytes > MAX_TOTAL_UNCOMPRESSED_BYTES || entryBytes > MAX_IMAGE_BYTES) {
                    throw BackupException(BackupException.Kind.TOO_LARGE, "복원 사진 용량이 허용 범위를 넘었어요.")
                }
                BufferedOutputStream(FileOutputStream(targetFile), IO_BUF).use { out ->
                    wrote = true
                    out.write(buf, 0, firstRead)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        entryBytes += n
                        if (entryBytes > MAX_IMAGE_BYTES || totalBytesSoFar + entryBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            throw BackupException(BackupException.Kind.TOO_LARGE, "복원 사진 용량이 허용 범위를 넘었어요.")
                        }
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            return entryBytes
        } catch (e: BackupException) {
            if (wrote) targetFile.delete()
            throw e
        } catch (e: IOException) {
            if (wrote) targetFile.delete()
            throw e
        } catch (_: Exception) {
            if (wrote) targetFile.delete()
            return null
        }
    }

    fun countReferencedPhotos(payload: BackupPayload, zipFile: File): Int {
        val refs = LinkedHashSet<String>()
        payload.ownCard?.let {
            it.image?.takeIf(::isSafeImageName)?.let(refs::add)
            it.backImage?.takeIf(::isSafeImageName)?.let(refs::add)
        }
        payload.cards.forEach {
            it.image?.takeIf(::isSafeImageName)?.let(refs::add)
            it.backImage?.takeIf(::isSafeImageName)?.let(refs::add)
        }
        ZipFile(zipFile).use { zip ->
            return refs.count { zip.getEntry("images/$it") != null }
        }
    }

    fun summarize(payload: BackupPayload, existingCards: List<Entry>, photoCount: Int): BackupSummary {
        val plan = planMergeRestore(payload, existingCards, includeOwnCard = false, restorePrefs = false)
        return BackupSummary(
            exportedAt = payload.exportedAt,
            appVersion = payload.appVersion,
            cardCount = payload.cards.size,
            hasOwnCard = payload.ownCard != null,
            photoCount = photoCount,
            newCount = plan.toImport.size,
            duplicateCount = plan.skippedDuplicates,
        )
    }

    /**
     * Non-destructive O(N) indexed merge planner:
     * - Respects caller's explicit includeOwnCard flag (never forces own-card restore when unchecked).
     * - Preserves distinct people who share a company email or main landline.
     * - Always clears device-local ContactRef links and assigns fresh IDs on insert.
     */
    fun planMergeRestore(
        payload: BackupPayload,
        existingCards: List<Entry>,
        includeOwnCard: Boolean,
        restorePrefs: Boolean,
    ): MergePlan {
        val index = MergeIndex()
        existingCards.forEach(index::add)
        val historyNodeIndices = HashSet<Int>(payload.prevLinks.size * 2).apply {
            addAll(payload.prevLinks.keys)
            addAll(payload.prevLinks.values)
        }
        val toImport = ArrayList<Entry>()
        val payloadToImportIdx = HashMap<Int, Int>()
        val payloadToExistingId = HashMap<Int, Long>()
        var skipped = 0
        for ((origIdx, incoming) in payload.cards.withIndex()) {
            val cleaned = incoming.copy(
                id = 0L,
                mine = false,
                contact = null,
                prevCardId = null,
                tags = ContextTags.format(ContextTags.parse(incoming.tags)),
            )
            // Any node participating in a history chain (child OR root/parent) deduplicates strictly
            // by exact fingerprint so DESC [active successor, active root] restores never drop the root or link.
            val isHistoryNode = origIdx in historyNodeIndices
            val matchedExistingId = if (isHistoryNode) {
                index.findFingerprintExistingId(cleaned)
            } else {
                index.findDuplicateExistingId(cleaned)
            }
            if (matchedExistingId != null) {
                skipped++
                if (matchedExistingId > 0L) payloadToExistingId[origIdx] = matchedExistingId
            } else {
                payloadToImportIdx[origIdx] = toImport.size
                toImport.add(cleaned)
                index.add(cleaned)
            }
        }
        val importPrevIndices = LinkedHashMap<Int, Int>()
        val importPrevExistingIds = LinkedHashMap<Int, Long>()
        for ((childOrigIdx, parentOrigIdx) in payload.prevLinks) {
            val childPos = payloadToImportIdx[childOrigIdx] ?: continue
            val parentPos = payloadToImportIdx[parentOrigIdx]
            if (parentPos != null && parentPos != childPos) {
                importPrevIndices[childPos] = parentPos
            } else {
                val existingParentId = payloadToExistingId[parentOrigIdx]
                if (existingParentId != null && existingParentId > 0L) {
                    importPrevExistingIds[childPos] = existingParentId
                }
            }
        }
        return MergePlan(
            toImport = toImport,
            skippedDuplicates = skipped,
            importOwnCard = payload.ownCard != null && includeOwnCard,
            applyPrefs = restorePrefs,
            importPrevIndices = importPrevIndices,
            importPrevExistingIds = importPrevExistingIds,
        )
    }

    private fun normalizeKey(raw: String): String =
        raw.lowercase().filterNot { it.isWhitespace() || it in "-.()" }

    private fun phoneKey(raw: String): String? {
        val stripped = raw.trim().replace(extExtract, "")
        val key = normalizeKey(stripped)
        if (!dialCheck.matches(key)) return null
        val local = if (key.startsWith("+82")) "0" + key.drop(3).trimStart('0') else key
        return local.takeIf { it.length >= 7 }
    }

    private fun isMobileKey(key: String): Boolean = krCell.matches(key)

    private fun extractExt(raw: String): String =
        extExtract.find(raw.trim())?.groupValues?.get(1).orEmpty()

    private fun companyNormKey(raw: String): String =
        raw.lowercase().replace(companyStrip, "").filter { it.isLetterOrDigit() || it in '\uAC00'..'\uD7A3' }

    private fun mobileKeySet(fields: CardFields): Set<String> =
        fields.phones.mapNotNull(::phoneKey).filter(::isMobileKey).toSet()

    private fun mobilesDisjoint(a: Set<String>, b: Set<String>): Boolean =
        a.isNotEmpty() && b.isNotEmpty() && a.none { it in b }

    private data class ContactSig(val mobiles: Set<String>, val email: String)

    private fun contactsConflict(a: ContactSig, b: ContactSig): Boolean =
        mobilesDisjoint(a.mobiles, b.mobiles) ||
            (a.email.isNotEmpty() && b.email.isNotEmpty() && a.email != b.email)

    private data class CardFingerprint(val created: Long, val fields: CardFields, val tags: String)

    /**
     * O(1)-amortized bucketed duplicate index that preserves distinct colleagues sharing
     * company email or main landline (even when names or personal mobiles are missing).
     */
    private class MergeIndex {
        private val fingerprints = HashMap<CardFingerprint, Long>()
        private val mobileAny = HashMap<String, Long>()
        private val mobileBlank = HashMap<String, Long>()
        private val mobileByName = HashMap<String, Long>()
        private val emailByName = HashMap<String, MutableList<Pair<ContactSig, Long>>>()
        private val emailBlankByComp = HashMap<String, MutableList<Pair<ContactSig, Long>>>()
        private val landlineByName = HashMap<String, MutableList<Pair<ContactSig, Long>>>()
        private val landlineByNameAnyComp = HashMap<String, MutableList<Pair<ContactSig, Long>>>()
        private val landlineBlank = HashMap<String, MutableList<Pair<ContactSig, Long>>>()

        private fun addBounded(map: HashMap<String, MutableList<Pair<ContactSig, Long>>>, key: String, sig: ContactSig, id: Long) {
            val list = map.getOrPut(key) { mutableListOf() }
            if (list.size < 32) list.add(sig to id)
        }

        private fun findCompatibleId(list: List<Pair<ContactSig, Long>>?, candidate: ContactSig): Long? =
            list?.firstOrNull { (existing, _) -> !contactsConflict(existing, candidate) }?.second

        fun add(entry: Entry) {
            val id = entry.id
            val f = entry.fields
            fingerprints.putIfAbsent(CardFingerprint(entry.created, f, entry.tags), id)
            // Archived cards deduplicate exact fingerprints only, so they never block importing a newer active card.
            if (entry.isArchived) return
            val normName = normalizeKey(f.primaryName)
            val compKey = companyNormKey(f.company)
            val mobiles = mobileKeySet(f)
            val emailKey = f.email.trim().lowercase()
            val sig = ContactSig(mobiles, emailKey)

            for (mk in mobiles) {
                mobileAny.putIfAbsent(mk, id)
                if (normName.isEmpty()) mobileBlank.putIfAbsent(mk, id) else mobileByName.putIfAbsent("$mk|$normName", id)
            }

            if (emailKey.isNotEmpty()) {
                if (normName.isNotEmpty()) {
                    addBounded(emailByName, "$emailKey|$normName", sig, id)
                } else if (compKey.isNotEmpty()) {
                    addBounded(emailBlankByComp, "$emailKey|$compKey", sig, id)
                }
            }

            for (phone in f.phones) {
                val pk = phoneKey(phone) ?: continue
                if (isMobileKey(pk)) continue
                val ext = extractExt(phone)
                if (normName.isNotEmpty()) {
                    addBounded(landlineByNameAnyComp, "$pk|$ext|$normName", sig, id)
                    if (compKey.isNotEmpty()) addBounded(landlineByName, "$pk|$ext|$normName|$compKey", sig, id)
                } else if (compKey.isNotEmpty() || ext.isNotEmpty()) {
                    addBounded(landlineBlank, "$pk|$ext|$compKey", sig, id)
                }
            }
        }

        fun findFingerprintExistingId(candidate: Entry): Long? =
            fingerprints[CardFingerprint(candidate.created, candidate.fields, candidate.tags)]

        fun findDuplicateExistingId(candidate: Entry): Long? {
            val cf = candidate.fields
            fingerprints[CardFingerprint(candidate.created, cf, candidate.tags)]?.let { return it }
            // Archived incoming cards only match exact fingerprints so career history snapshots stay intact.
            if (candidate.isArchived) return null
            val normName = normalizeKey(cf.primaryName)
            val compKey = companyNormKey(cf.company)
            val mobiles = mobileKeySet(cf)
            val emailKey = cf.email.trim().lowercase()
            val sig = ContactSig(mobiles, emailKey)

            for (mk in mobiles) {
                if (normName.isEmpty()) {
                    mobileAny[mk]?.let { return it }
                } else {
                    mobileBlank[mk]?.let { return it }
                    mobileByName["$mk|$normName"]?.let { return it }
                }
            }

            if (emailKey.isNotEmpty()) {
                if (normName.isNotEmpty()) {
                    findCompatibleId(emailByName["$emailKey|$normName"], sig)?.let { return it }
                } else if (compKey.isNotEmpty()) {
                    findCompatibleId(emailBlankByComp["$emailKey|$compKey"], sig)?.let { return it }
                }
            }

            for (phone in cf.phones) {
                val pk = phoneKey(phone) ?: continue
                if (isMobileKey(pk)) continue
                val ext = extractExt(phone)
                if (normName.isNotEmpty()) {
                    findCompatibleId(landlineByNameAnyComp["$pk|$ext|$normName"], sig)?.let { return it }
                    if (compKey.isNotEmpty()) {
                        findCompatibleId(landlineByName["$pk|$ext|$normName|$compKey"], sig)?.let { return it }
                    }
                } else if (compKey.isNotEmpty() || ext.isNotEmpty()) {
                    findCompatibleId(landlineBlank["$pk|$ext|$compKey"], sig)?.let { return it }
                }
            }
            return null
        }
    }

    private fun buildHeader(iterations: Int, salt: ByteArray, baseNonce: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_BYTES)
        buf.put(MAGIC)
        buf.put(FORMAT_VERSION)
        buf.put(0); buf.put(0); buf.put(0)
        buf.putInt(iterations)
        buf.put(salt)
        buf.put(baseNonce)
        return buf.array()
    }

    private fun buildChunkFrameHeader(isFinal: Boolean, plainLen: Int): ByteArray {
        val buf = ByteBuffer.allocate(CHUNK_FRAME_HEADER_BYTES)
        buf.put(if (isFinal) 1.toByte() else 0.toByte())
        buf.putInt(plainLen)
        return buf.array()
    }

    private fun buildChunkAad(header: ByteArray, chunkIndex: Int, frameHeader: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_BYTES + 4 + CHUNK_FRAME_HEADER_BYTES)
        buf.put(header)
        buf.putInt(chunkIndex)
        buf.put(frameHeader)
        return buf.array()
    }

    private fun chunkNonce(baseNonce: ByteArray, chunkIndex: Int): ByteArray {
        val out = baseNonce.copyOf()
        out[8] = (out[8].toInt() xor (chunkIndex ushr 24)).toByte()
        out[9] = (out[9].toInt() xor (chunkIndex ushr 16)).toByte()
        out[10] = (out[10].toInt() xor (chunkIndex ushr 8)).toByte()
        out[11] = (out[11].toInt() xor chunkIndex).toByte()
        return out
    }

    private data class ParsedHeader(val iterations: Int, val salt: ByteArray, val baseNonce: ByteArray)

    private fun parseHeader(header: ByteArray): ParsedHeader {
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) {
                throw BackupException(BackupException.Kind.UNSUPPORTED_FORMAT, "명함첩 백업 파일(.cfbak)이 아니에요.")
            }
        }
        if (header[6] != FORMAT_VERSION) {
            throw BackupException(BackupException.Kind.UNSUPPORTED_FORMAT, "지원하지 않는 백업 형식 버전이에요.")
        }
        if (header[7].toInt() != 0 || header[8].toInt() != 0 || header[9].toInt() != 0) {
            throw BackupException(BackupException.Kind.UNSUPPORTED_FORMAT, "백업 파일 헤더가 올바르지 않아요.")
        }
        val iterations = ByteBuffer.wrap(header, 10, 4).int
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw BackupException(BackupException.Kind.UNSUPPORTED_FORMAT, "지원하지 않는 암호화 설정이에요.")
        }
        val salt = header.copyOfRange(14, 14 + SALT_BYTES)
        val baseNonce = header.copyOfRange(14 + SALT_BYTES, HEADER_BYTES)
        return ParsedHeader(iterations, salt, baseNonce)
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun readUpTo(input: InputStream, dest: ByteArray): Int {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    private fun readFully(input: InputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n < 0) throw EOFException("Unexpected end of stream")
            offset += n
        }
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw BackupException(BackupException.Kind.TOO_LARGE, "백업 메타데이터가 허용 크기를 넘었어요.")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    // -------------------------------------------------------------------------
    // Manifest encoding / decoding (strict pure Kotlin MiniJson, zero org.json)
    // -------------------------------------------------------------------------

    private fun requireMax(value: String, maxChars: Int, label: String): String {
        if (value.length > maxChars) {
            throw BackupException(BackupException.Kind.TOO_LARGE, "항목($label)이 너무 길어 백업할 수 없어요. (최대 ${maxChars}자)")
        }
        return value
    }

    internal fun encodeManifest(payload: BackupPayload): String =
        encodeManifestBounded(payload, MAX_MANIFEST_BYTES).toString(StandardCharsets.UTF_8)

    /** Builds device-independent prevLinks map from SQLite IDs inside payload.cards. */
    fun buildPrevLinks(cards: List<Entry>): Map<Int, Int> {
        val idToIdx = HashMap<Long, Int>(cards.size * 2)
        cards.forEachIndexed { idx, entry ->
            if (entry.id > 0L) idToIdx[entry.id] = idx
        }
        val links = LinkedHashMap<Int, Int>()
        cards.forEachIndexed { idx, entry ->
            val parentId = entry.prevCardId ?: return@forEachIndexed
            val parentIdx = idToIdx[parentId] ?: return@forEachIndexed
            if (parentIdx != idx) links[idx] = parentIdx
        }
        return links
    }

    internal fun encodeManifestBounded(payload: BackupPayload, maxBytes: Int): ByteArray {
        val presets = ContextTags.parsePresets(payload.prefs.customTagPresets.joinToString(","))
        val prefsObj = linkedMapOf<String, Any?>(
            "defaultTarget" to encodeTarget(payload.prefs.defaultTarget),
            "aiAssistEnabled" to payload.prefs.aiAssistEnabled,
            "shareScope" to payload.prefs.shareScope.id,
        )
        if (presets.isNotEmpty()) {
            prefsObj["customTagPresets"] = presets.map { requireMax(it, ContextTags.MAX_TAG_LENGTH, "customTagPresets") }
        }
        val root = linkedMapOf<String, Any?>(
            "schemaVersion" to payload.schemaVersion.toLong(),
            "exportedAt" to payload.exportedAt,
            "appVersion" to requireMax(payload.appVersion, MAX_APP_VERSION_CHARS, "appVersion"),
            "prefs" to prefsObj,
            "ownCard" to payload.ownCard?.let { encodeEntry(it, null) },
            "cards" to payload.cards.mapIndexed { idx, card -> encodeEntry(card, payload.prevLinks[idx]) },
        )
        return MiniJson.stringifyUtf8Bounded(root, maxBytes)
    }

    internal fun decodeManifest(json: String): BackupPayload {
        val root = MiniJson.parse(json) as? Map<*, *>
            ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "백업 정보가 손상되었어요.")
        val schemaLong = root["schemaVersion"] as? Long
            ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "백업 스키마 버전 형식이 올바르지 않아요.")
        if (schemaLong != MANIFEST_VERSION.toLong()) {
            throw BackupException(BackupException.Kind.UNSUPPORTED_FORMAT, "지원하지 않는 백업 버전($schemaLong)이에요.")
        }
        val exportedAt = root["exportedAt"] as? Long
            ?: if (root["exportedAt"] == null) 0L
            else throw BackupException(BackupException.Kind.INVALID_CONTENT, "백업 일시 형식이 올바르지 않아요.")
        val appVersion = boundedString(root, "appVersion", MAX_APP_VERSION_CHARS)
        val prefsMap = root["prefs"] as? Map<*, *>
        val rawPresets = prefsMap?.get("customTagPresets")
        val decodedPresets = when (rawPresets) {
            null -> emptyList()
            is List<*> -> {
                if (rawPresets.size > ContextTags.MAX_PRESETS) {
                    throw BackupException(BackupException.Kind.INVALID_CONTENT, "태그 프리셋 개수가 허용 범위를 넘었어요.")
                }
                rawPresets.mapNotNull { item ->
                    val str = item as? String
                        ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "태그 프리셋 형식이 올바르지 않아요.")
                    if (str.length > ContextTags.MAX_TAG_LENGTH) {
                        throw BackupException(BackupException.Kind.INVALID_CONTENT, "태그 프리셋 길이가 허용 범위를 넘었어요.")
                    }
                    str.trim().takeIf { it.isNotEmpty() }
                }
            }
            else -> throw BackupException(BackupException.Kind.INVALID_CONTENT, "태그 프리셋 형식이 올바르지 않아요.")
        }
        val prefs = BackupPrefs(
            defaultTarget = decodeTarget(prefsMap?.get("defaultTarget")),
            aiAssistEnabled = prefsMap?.get("aiAssistEnabled") as? Boolean ?: true,
            shareScope = ShareScope.fromId(prefsMap?.get("shareScope") as? String),
            customTagPresets = ContextTags.parsePresets(decodedPresets.joinToString(",")),
        )
        val ownCard = (root["ownCard"] as? Map<*, *>)?.let { decodeEntry(it, forceMine = true).first }
        val rawCards = root["cards"] as? List<*>
            ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "백업 명함 목록이 없어요.")
        if (rawCards.size > MAX_CARD_COUNT) {
            throw BackupException(BackupException.Kind.TOO_LARGE, "백업 명함 수가 허용 범위를 넘었어요.")
        }
        val cards = ArrayList<Entry>(rawCards.size)
        val prevLinks = LinkedHashMap<Int, Int>()
        for ((idx, item) in rawCards.withIndex()) {
            val map = item as? Map<*, *>
                ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "명함 항목 형식이 올바르지 않아요.")
            val (entry, prevIdx) = decodeEntry(map, forceMine = false)
            cards.add(entry)
            if (prevIdx != null) {
                if (prevIdx !in rawCards.indices || prevIdx == idx) {
                    throw BackupException(BackupException.Kind.INVALID_CONTENT, "이전 명함 연결 정보가 올바르지 않아요.")
                }
                prevLinks[idx] = prevIdx
            }
        }
        // Reject any multi-node cycle in prevLinks in O(N).
        val visitState = IntArray(rawCards.size) // 0=unvisited, 1=visiting, 2=done
        for (start in rawCards.indices) {
            if (visitState[start] != 0) continue
            var cur: Int? = start
            val path = ArrayList<Int>()
            while (cur != null && visitState[cur] == 0) {
                visitState[cur] = 1
                path.add(cur)
                cur = prevLinks[cur]
            }
            if (cur != null && visitState[cur] == 1) {
                throw BackupException(BackupException.Kind.INVALID_CONTENT, "이전 명함 연결에 순환이 있어요.")
            }
            for (node in path) visitState[node] = 2
        }
        return BackupPayload(
            schemaVersion = schemaLong.toInt(),
            exportedAt = exportedAt,
            appVersion = appVersion,
            cards = cards,
            ownCard = ownCard,
            prefs = prefs,
            prevLinks = prevLinks,
        )
    }

    private fun boundedString(map: Map<*, *>, key: String, maxChars: Int): String {
        val raw = map[key] ?: return ""
        val str = raw as? String
            ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "항목($key)의 형식이 올바르지 않아요.")
        if (str.length > maxChars) {
            throw BackupException(BackupException.Kind.INVALID_CONTENT, "항목($key)의 길이가 허용 범위를 넘었어요.")
        }
        return str
    }

    private fun encodeEntry(entry: Entry, prevCardIndex: Int?): Map<String, Any?> = linkedMapOf<String, Any?>(
        "created" to entry.created,
        "favorite" to entry.favorite,
        "image" to entry.image?.takeIf(::isSafeImageName),
        "backImage" to entry.backImage?.takeIf(::isSafeImageName),
        "ocr" to requireMax(entry.ocr, MAX_OCR_CHARS, "ocr"),
        "tags" to requireMax(ContextTags.format(ContextTags.parse(entry.tags)), MAX_TAGS_CHARS, "tags"),
        "fields" to linkedMapOf(
            "name" to requireMax(entry.fields.name, MAX_SHORT_FIELD_CHARS, "name"),
            "nameEn" to requireMax(entry.fields.nameEn, MAX_SHORT_FIELD_CHARS, "nameEn"),
            "company" to requireMax(entry.fields.company, MAX_SHORT_FIELD_CHARS, "company"),
            "department" to requireMax(entry.fields.department, MAX_SHORT_FIELD_CHARS, "department"),
            "title" to requireMax(entry.fields.title, MAX_SHORT_FIELD_CHARS, "title"),
            "titleEn" to requireMax(entry.fields.titleEn, MAX_SHORT_FIELD_CHARS, "titleEn"),
            "phone1" to requireMax(entry.fields.phone1, MAX_SHORT_FIELD_CHARS, "phone1"),
            "phone2" to requireMax(entry.fields.phone2, MAX_SHORT_FIELD_CHARS, "phone2"),
            "phone3" to requireMax(entry.fields.phone3, MAX_SHORT_FIELD_CHARS, "phone3"),
            "fax" to requireMax(entry.fields.fax, MAX_SHORT_FIELD_CHARS, "fax"),
            "email" to requireMax(entry.fields.email, MAX_SHORT_FIELD_CHARS, "email"),
            "address" to requireMax(entry.fields.address, MAX_ADDRESS_CHARS, "address"),
            "website" to requireMax(entry.fields.website, MAX_SHORT_FIELD_CHARS, "website"),
            "memo" to requireMax(entry.fields.memo, MAX_MEMO_CHARS, "memo"),
        ),
    ).apply {
        if (prevCardIndex != null) put("prevCardIndex", prevCardIndex.toLong())
        if (entry.archivedAt > 0L) put("archivedAt", entry.archivedAt)
        if (entry.accentRgb != null) put("accentRgb", (entry.accentRgb and 0xFFFFFF).toLong())
        if (entry.accentBucket.isNotEmpty()) put("accentBucket", requireMax(entry.accentBucket, 24, "accentBucket"))
        if (entry.accentZone.isNotEmpty()) put("accentZone", requireMax(entry.accentZone, 24, "accentZone"))
    }

    private fun decodeEntry(map: Map<*, *>, forceMine: Boolean): Pair<Entry, Int?> {
        val f = map["fields"] as? Map<*, *>
            ?: throw BackupException(BackupException.Kind.INVALID_CONTENT, "명함 필드 정보가 없어요.")
        val img = (map["image"] as? String)?.takeIf { it.isNotBlank() && isSafeImageName(it) }
        val backImg = (map["backImage"] as? String)?.takeIf { it.isNotBlank() && isSafeImageName(it) }
        val created = when (val rawCreated = map["created"]) {
            null -> System.currentTimeMillis()
            is Long -> if (rawCreated >= 0L) rawCreated else throw BackupException(BackupException.Kind.INVALID_CONTENT, "명함 등록 시간이 올바르지 않아요.")
            else -> throw BackupException(BackupException.Kind.INVALID_CONTENT, "명함 등록 시간 형식이 올바르지 않아요.")
        }
        val archivedAt = when (val rawArch = map["archivedAt"]) {
            null -> 0L
            is Long -> if (rawArch >= 0L) rawArch else throw BackupException(BackupException.Kind.INVALID_CONTENT, "보관 일시가 올바르지 않아요.")
            else -> throw BackupException(BackupException.Kind.INVALID_CONTENT, "보관 일시 형식이 올바르지 않아요.")
        }
        val prevCardIndex = when (val rawPrev = map["prevCardIndex"]) {
            null -> null
            is Long -> {
                if (rawPrev < 0L || rawPrev > MAX_CARD_COUNT) {
                    throw BackupException(BackupException.Kind.INVALID_CONTENT, "이전 명함 연결 번호가 올바르지 않아요.")
                }
                rawPrev.toInt()
            }
            else -> throw BackupException(BackupException.Kind.INVALID_CONTENT, "이전 명함 연결 형식이 올바르지 않아요.")
        }
        val accentRgb = when (val rawRgb = map["accentRgb"]) {
            null -> null
            is Long -> if (rawRgb in 0L..0xFFFFFFL) rawRgb.toInt()
            else throw BackupException(BackupException.Kind.INVALID_CONTENT, "색상 값이 올바르지 않아요.")
            else -> throw BackupException(BackupException.Kind.INVALID_CONTENT, "색상 형식이 올바르지 않아요.")
        }
        val accentBucket = boundedString(map, "accentBucket", 24).let { raw ->
            when {
                raw.isEmpty() || raw == AccentColor.NONE_ID -> raw
                AccentColor.fromId(raw) != null -> raw
                else -> ""
            }
        }
        val accentZone = boundedString(map, "accentZone", 24).let { raw ->
            if (AccentZone.fromId(raw) != null) raw else ""
        }
        val entry = Entry(
            id = 0L,
            mine = forceMine,
            created = created,
            favorite = map["favorite"] as? Boolean ?: false,
            image = img,
            backImage = backImg,
            ocr = boundedString(map, "ocr", MAX_OCR_CHARS),
            tags = ContextTags.format(ContextTags.parse(boundedString(map, "tags", MAX_TAGS_CHARS))),
            contact = null, // Device-local contact links are intentionally never exported/restored.
            prevCardId = null,
            archivedAt = archivedAt,
            accentRgb = accentRgb,
            accentBucket = accentBucket,
            accentZone = accentZone,
            fields = CardFields(
                name = boundedString(f, "name", MAX_SHORT_FIELD_CHARS),
                nameEn = boundedString(f, "nameEn", MAX_SHORT_FIELD_CHARS),
                company = boundedString(f, "company", MAX_SHORT_FIELD_CHARS),
                department = boundedString(f, "department", MAX_SHORT_FIELD_CHARS),
                title = boundedString(f, "title", MAX_SHORT_FIELD_CHARS),
                titleEn = boundedString(f, "titleEn", MAX_SHORT_FIELD_CHARS),
                phone1 = boundedString(f, "phone1", MAX_SHORT_FIELD_CHARS),
                phone2 = boundedString(f, "phone2", MAX_SHORT_FIELD_CHARS),
                phone3 = boundedString(f, "phone3", MAX_SHORT_FIELD_CHARS),
                fax = boundedString(f, "fax", MAX_SHORT_FIELD_CHARS),
                email = boundedString(f, "email", MAX_SHORT_FIELD_CHARS),
                address = boundedString(f, "address", MAX_ADDRESS_CHARS),
                website = boundedString(f, "website", MAX_SHORT_FIELD_CHARS),
                memo = boundedString(f, "memo", MAX_MEMO_CHARS),
            ),
        )
        return entry to prevCardIndex
    }

    private fun encodeTarget(target: SaveTarget): Any = when (target) {
        SaveTarget.Book -> "book"
        SaveTarget.Phone -> "phone"
        SaveTarget.Editor -> "editor"
        is SaveTarget.Cloud -> linkedMapOf(
            "type" to requireMax(target.type, 128, "defaultTarget.type"),
            "name" to requireMax(target.account, 256, "defaultTarget.name"),
        )
    }

    private fun decodeTarget(raw: Any?): SaveTarget = when (raw) {
        "phone" -> SaveTarget.Phone
        "editor" -> SaveTarget.Editor
        "book", null -> SaveTarget.Book
        is Map<*, *> -> {
            val type = boundedString(raw, "type", 128)
            val name = boundedString(raw, "name", 256)
            if (type.isNotBlank() && name.isNotBlank()) SaveTarget.Cloud(type, name) else SaveTarget.Book
        }
        else -> SaveTarget.Book
    }
}

/** Minimal strict RFC 8259 JSON serializer/parser rejecting duplicate keys, deep nesting, and huge allocations. */
internal object MiniJson {
    private const val MAX_DEPTH = 16
    private const val MAX_ARRAY_ELEMENTS = 25_000
    private const val MAX_OBJECT_KEYS = 64
    private const val MAX_TOTAL_NODES = 600_000
    private const val MAX_STRING_CHARS = 120_000

    fun stringifyUtf8Bounded(value: Any?, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(4096, maxBytes))
        val sink = object : Appendable {
            private fun checkAndWriteByte(b: Int) {
                if (out.size() + 1 > maxBytes) {
                    throw BackupException(BackupException.Kind.TOO_LARGE, "백업 메타데이터가 허용 크기를 넘었어요.")
                }
                out.write(b)
            }

            override fun append(csq: CharSequence?): Appendable = append(csq ?: "null", 0, (csq ?: "null").length)
            override fun append(csq: CharSequence?, start: Int, end: Int): Appendable {
                val seq = csq ?: "null"
                var i = start
                while (i < end) {
                    val ch = seq[i]
                    if (Character.isHighSurrogate(ch) && i + 1 < end && Character.isLowSurrogate(seq[i + 1])) {
                        val cp = Character.toCodePoint(ch, seq[i + 1])
                        checkAndWriteByte(0xF0 or (cp ushr 18))
                        checkAndWriteByte(0x80 or ((cp ushr 12) and 0x3F))
                        checkAndWriteByte(0x80 or ((cp ushr 6) and 0x3F))
                        checkAndWriteByte(0x80 or (cp and 0x3F))
                        i += 2
                    } else {
                        append(ch)
                        i++
                    }
                }
                return this
            }

            override fun append(c: Char): Appendable {
                val code = c.code
                when {
                    code < 0x80 -> checkAndWriteByte(code)
                    code < 0x800 -> {
                        checkAndWriteByte(0xC0 or (code ushr 6))
                        checkAndWriteByte(0x80 or (code and 0x3F))
                    }
                    else -> {
                        checkAndWriteByte(0xE0 or (code ushr 12))
                        checkAndWriteByte(0x80 or ((code ushr 6) and 0x3F))
                        checkAndWriteByte(0x80 or (code and 0x3F))
                    }
                }
                return this
            }
        }
        writeValue(value, sink)
        return out.toByteArray()
    }

    private fun writeValue(value: Any?, sb: Appendable) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> sb.append(value.toString())
            is String -> writeString(value, sb)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(k.toString(), sb)
                    sb.append(':')
                    writeValue(v, sb)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeValue(item, sb)
                }
                sb.append(']')
            }
            else -> error("Unsupported JSON value: ${value::class.java.simpleName}")
        }
    }

    private fun writeString(s: String, sb: Appendable) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch == '"' -> { sb.append("\\\""); i++ }
                ch == '\\' -> { sb.append("\\\\"); i++ }
                ch == '\b' -> { sb.append("\\b"); i++ }
                ch == '\u000C' -> { sb.append("\\f"); i++ }
                ch == '\n' -> { sb.append("\\n"); i++ }
                ch == '\r' -> { sb.append("\\r"); i++ }
                ch == '\t' -> { sb.append("\\t"); i++ }
                ch.code < 0x20 -> {
                    sb.append("\\u")
                    sb.append(ch.code.toString(16).padStart(4, '0'))
                    i++
                }
                Character.isHighSurrogate(ch) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                    sb.append(s, i, i + 2)
                    i += 2
                }
                Character.isSurrogate(ch) -> {
                    sb.append("\\u")
                    sb.append(ch.code.toString(16).padStart(4, '0'))
                    i++
                }
                else -> { sb.append(ch); i++ }
            }
        }
        sb.append('"')
    }

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val result = parser.readValue(0)
        parser.skipWs()
        if (!parser.eof) fail("Trailing characters at ${parser.pos}")
        return result
    }

    private fun fail(msg: String): Nothing =
        throw BackupException(BackupException.Kind.INVALID_CONTENT, "JSON 파싱 오류: $msg")

    private class Parser(private val s: String) {
        var pos = 0
        private var nodes = 0
        val eof get() = pos >= s.length

        fun skipWs() {
            while (!eof && s[pos] in " \t\r\n") pos++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("Depth limit exceeded")
            if (++nodes > MAX_TOTAL_NODES) fail("Node limit exceeded")
            skipWs()
            if (eof) fail("Unexpected EOF")
            return when (val ch = s[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> consume("true", true)
                'f' -> consume("false", false)
                'n' -> consume("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> fail("Unexpected '$ch' at $pos")
            }
        }

        private fun consume(literal: String, value: Any?): Any? {
            if (!s.startsWith(literal, pos)) fail("Expected $literal at $pos")
            pos += literal.length
            return value
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (!eof && s[pos] == '}') { pos++; return map }
            while (true) {
                skipWs()
                if (eof || s[pos] != '"') fail("Expected key at $pos")
                val key = readString()
                if (map.containsKey(key)) fail("Duplicate key: $key")
                if (map.size >= MAX_OBJECT_KEYS) fail("Object key limit exceeded")
                skipWs()
                if (eof || s[pos] != ':') fail("Expected ':' at $pos")
                pos++
                map[key] = readValue(depth)
                skipWs()
                if (eof) fail("Unterminated object")
                when (s[pos++]) {
                    ',' -> continue
                    '}' -> return map
                    else -> fail("Expected ',' or '}' at ${pos - 1}")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++
            val list = ArrayList<Any?>()
            skipWs()
            if (!eof && s[pos] == ']') { pos++; return list }
            while (true) {
                if (list.size >= MAX_ARRAY_ELEMENTS) fail("Array length limit exceeded")
                list.add(readValue(depth))
                skipWs()
                if (eof) fail("Unterminated array")
                when (s[pos++]) {
                    ',' -> continue
                    ']' -> return list
                    else -> fail("Expected ',' or ']' at ${pos - 1}")
                }
            }
        }

        private fun readString(): String {
            pos++
            val sb = StringBuilder()
            while (!eof) {
                val ch = s[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (eof) fail("Unterminated escape")
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) fail("Invalid unicode escape")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: fail("Invalid hex escape: $hex")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> fail("Invalid escape '\\$esc'")
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) fail("Unescaped control char")
                        sb.append(ch)
                    }
                }
                if (sb.length > MAX_STRING_CHARS) fail("String length limit exceeded")
            }
            fail("Unterminated string")
        }

        private fun readNumber(): Number {
            val start = pos
            if (!eof && s[pos] == '-') pos++
            if (eof) fail("Invalid number")
            if (s[pos] == '0') pos++ else if (s[pos] in '1'..'9') {
                while (!eof && s[pos].isDigit()) pos++
            } else fail("Invalid number at $pos")
            var isFloat = false
            if (!eof && s[pos] == '.') {
                isFloat = true; pos++
                if (eof || !s[pos].isDigit()) fail("Invalid fraction at $pos")
                while (!eof && s[pos].isDigit()) pos++
            }
            if (!eof && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true; pos++
                if (!eof && (s[pos] == '+' || s[pos] == '-')) pos++
                if (eof || !s[pos].isDigit()) fail("Invalid exponent at $pos")
                while (!eof && s[pos].isDigit()) pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDoubleOrNull() ?: fail("Invalid double $token")
            else token.toLongOrNull() ?: token.toDoubleOrNull() ?: fail("Invalid long $token")
        }
    }
}
