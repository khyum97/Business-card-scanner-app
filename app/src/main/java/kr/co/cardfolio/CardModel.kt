package kr.co.cardfolio

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kr.co.cardfolio.core.*
import kr.co.cardfolio.data.CardStore
import kr.co.cardfolio.data.ContactBook
import kr.co.cardfolio.data.Destinations
import kr.co.cardfolio.ml.OnnxCardClassifier
import kr.co.cardfolio.scan.CardColorExtractor
import kr.co.cardfolio.scan.CardScanner
import kr.co.cardfolio.scan.Quad
import java.io.File
import java.io.IOException
import java.util.Arrays
import java.util.UUID

enum class Page { BOOK, MINE, SETTINGS, CROP, EDIT, DETAIL }
private data class ScanOutcome(
    val bitmap: Bitmap,
    val text: String,
    val proof: ScanProof?,
    val fields: CardFields,
)
sealed interface Effect {
    data class Message(val text: String, val owner: Page) : Effect
    data class External(val intent: Intent) : Effect
}
data class PendingBackup(
    val summary: BackupSummary,
    val payload: BackupPayload,
    val tempZip: File,
)

class CardModel(app: Application) : AndroidViewModel(app) {
    val store = CardStore(app)
    private val book = ContactBook(app)
    private val classifier = OnnxCardClassifier(app)
    private val messages = Channel<Effect>(Channel.BUFFERED)
    val effects = messages.receiveAsFlow()

    var page by mutableStateOf(Page.BOOK)
        private set
    var loading by mutableStateOf(true)
        private set
    var loadError by mutableStateOf(false)
        private set
    var busy by mutableStateOf<String?>(null)
        private set
    var cards by mutableStateOf(emptyList<Entry>())
        private set
    var ownCard by mutableStateOf<Entry?>(null)
        private set
    var selected by mutableStateOf<Entry?>(null)
        private set
    var destinations by mutableStateOf(Destinations())
        private set
    var defaultTarget by mutableStateOf<SaveTarget>(SaveTarget.Book)
        private set
    var aiAssistEnabled by mutableStateOf(true)
        private set
    var shareScope by mutableStateOf(ShareScope.ALL)
        private set
    var customTagPresets by mutableStateOf(emptyList<String>())
        private set
    val aiModelAvailable get() = classifier.isAvailable()
    var target by mutableStateOf<SaveTarget>(SaveTarget.Book)
    var updateLinked by mutableStateOf(false)
    var draft by mutableStateOf(Entry())
        private set
    var corrected by mutableStateOf<Bitmap?>(null)
        private set
    var correctedBack by mutableStateOf<Bitmap?>(null)
        private set
    var frontProof by mutableStateOf<ScanProof?>(null)
        private set
    var backProof by mutableStateOf<ScanProof?>(null)
        private set
    var isBackCapture by mutableStateOf(false)
        private set
    var backSavesImmediately by mutableStateOf(false)
        private set
    var detailShowBack by mutableStateOf(false)
    var source by mutableStateOf<Bitmap?>(null)
        private set
    var autoCorners by mutableStateOf<Quad?>(null)
        private set
    var corners by mutableStateOf(Quad.full)
    var standardRatio by mutableStateOf(false)
    var query by mutableStateOf("")
    var selectedTag by mutableStateOf<String?>(null)
    var selectedAccent by mutableStateOf<AccentColor?>(null)
    var selectedZone by mutableStateOf<AccentZone?>(null)
    var showArchived by mutableStateOf(false)
    var favoritesOnly by mutableStateOf(false)
    var alphabetical by mutableStateOf(false)
    var pendingBackup by mutableStateOf<PendingBackup?>(null)
        private set
    private var origin = Page.BOOK
    private var editOrigin = Page.BOOK
    private var initial = CardFields()
    private var initialTags = ""
    private var initialBackImage: String? = null
    private var savedBackEntry: Entry? = null
    private var forSelf = false
    private var writtenDefault: SaveTarget = SaveTarget.Book
    private var scopeTracker = ShareScopeTracker(ShareScope.ALL)
    private var accountRequest = 0
    private var shareScopeJob: Job? = null
    private var tagJob: Job? = null
    private var presetJob: Job? = null
    private var accentBackfillJob: Job? = null

    val hasChanges get() = draft.fields != initial || draft.tags != initialTags || corrected != null ||
        correctedBack != null || draft.backImage != initialBackImage
    val duplicateMatch: Pair<Entry, DuplicateKind>? get() {
        if (draft.mine) return null
        val activeCards = cards.filterNot { it.isArchived }
        val exact = activeCards.firstOrNull {
            it.id != draft.id && it.fields.matchDuplicate(draft.fields) == DuplicateKind.EXACT_PERSON
        }
        if (exact != null) return exact to DuplicateKind.EXACT_PERSON
        val colleague = activeCards.firstOrNull {
            it.id != draft.id && it.fields.matchDuplicate(draft.fields) == DuplicateKind.COLLEAGUE
        }
        return colleague?.let { it to DuplicateKind.COLLEAGUE }
    }
    val duplicate: Entry? get() = duplicateMatch?.first

    fun colleaguesOf(entry: Entry): List<Entry> = cards.filter {
        !it.isArchived && it.id != entry.id && it.fields.matchDuplicate(entry.fields) == DuplicateKind.COLLEAGUE
    }

    fun predecessorsOf(entry: Entry): List<Entry> = CardHistory.predecessorsOf(entry, cards)
    fun successorOf(entry: Entry): Entry? = CardHistory.successorOf(entry, cards)

    init { reload() }

    fun reload() {
        viewModelScope.launch {
            loading = true
            loadError = false
            try {
                val (entries, saved, aiOn, scope, presets) = withContext(Dispatchers.IO) {
                    cleanupStaleBackupTemp()
                    listOf(
                        store.all(),
                        store.defaultTarget,
                        store.aiAssistEnabled,
                        store.shareScope,
                        store.customTagPresets,
                    )
                }
                @Suppress("UNCHECKED_CAST")
                val loadedEntries = entries as List<Entry>
                cards = loadedEntries.filterNot { it.mine }
                ownCard = loadedEntries.firstOrNull { it.mine }
                writtenDefault = saved as SaveTarget
                aiAssistEnabled = aiOn as Boolean
                scopeTracker = ShareScopeTracker(scope as ShareScope)
                shareScope = scopeTracker.current
                @Suppress("UNCHECKED_CAST")
                customTagPresets = presets as List<String>
                refreshAccounts()
                scheduleAccentBackfill()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                loadError = true
            } finally {
                loading = false
            }
        }
    }

    fun refreshAccounts(afterPermission: Boolean = false) {
        val request = ++accountRequest
        viewModelScope.launch {
            val available = withContext(Dispatchers.IO) {
                runCatching { book.destinations() }.getOrDefault(Destinations())
            }
            if (request != accountRequest) return@launch
            destinations = available
            defaultTarget = allowed(writtenDefault)
            target = allowed(target)
            if (afterPermission && !available.permitted) {
                notify("연락처 권한이 없어요. ‘연락처 앱에서 선택’으로도 저장할 수 있어요.")
            }
        }
    }

    private fun allowed(value: SaveTarget): SaveTarget = when {
        value == SaveTarget.Phone && !destinations.phoneAvailable -> SaveTarget.Book
        else -> resolveDefault(value, destinations.accounts)
    }

    fun setDefault(value: SaveTarget) {
        runTask("기본 저장 위치를 변경하고 있어요") {
            withContext(Dispatchers.IO) { store.defaultTarget = value }
            writtenDefault = value
            defaultTarget = value
            notify("기본 저장 위치를 변경했어요.")
        }
    }

    fun setAiAssist(enabled: Boolean) {
        runTask("분류 설정을 저장하고 있어요") {
            withContext(Dispatchers.IO) { store.aiAssistEnabled = enabled }
            aiAssistEnabled = enabled
            notify(
                if (enabled && aiModelAvailable) "AI 항목 보조 분류를 켰어요."
                else if (enabled) "모델 파일이 없어 규칙 모드로 동작해요."
                else "규칙 기반 분류만 사용해요."
            )
        }
    }

    fun updateShareScope(scope: ShareScope) {
        val tracker = scopeTracker
        val ticket = tracker.select(scope)
        val prior = shareScopeJob
        shareScope = tracker.current
        shareScopeJob = viewModelScope.launch {
            // Serialize persistence so rapid chip taps can never commit an older wider scope last.
            prior?.join()
            val saved = withContext(Dispatchers.IO) { runCatching { store.shareScope = scope }.isSuccess }
            val reverted = tracker.onWriteResult(ticket, scope, saved)
            if (reverted) {
                shareScope = tracker.current
                notify("공개 범위 설정을 저장하지 못했어요. 마지막 저장 설정을 유지합니다.")
            }
        }
    }

    private fun activeClassifier(): FragmentClassifier? =
        if (aiAssistEnabled && classifier.isAvailable()) classifier else null

    fun go(tab: Page) {
        if (busy != null) return
        page = tab
        selected = null
        resetCapture()
    }

    fun detail(entry: Entry) {
        detailShowBack = false
        selected = entry
        page = Page.DETAIL
    }

    private fun prepare(entry: Entry) {
        draft = entry
        initial = entry.fields
        initialTags = entry.tags
        initialBackImage = entry.backImage
        correctedBack = null
        frontProof = null
        backProof = null
        target = if (entry.id == 0L && !entry.mine) defaultTarget else SaveTarget.Book
        updateLinked = false
    }

    fun edit(entry: Entry) {
        origin = page
        editOrigin = page
        detailShowBack = false
        val latest = if (entry.mine) ownCard ?: entry else cards.firstOrNull { it.id == entry.id } ?: entry
        prepare(latest)
        page = Page.EDIT
    }

    fun change(fields: CardFields) {
        draft = draft.copy(fields = fields)
    }

    fun changeDraftTags(tags: String) {
        draft = draft.copy(tags = tags)
    }

    fun toggleTag(entry: Entry, tag: String) {
        enqueueTagUpdate(entry.id) { current ->
            val next = ContextTags.toggle(current.tags, tag)
            if (next == null) {
                notify("태그는 최대 ${ContextTags.MAX_TAGS}개까지 달 수 있어요.")
                null
            } else next
        }
    }

    fun addTag(entry: Entry, raw: String) {
        if (ContextTags.parse(raw, maxCount = ContextTags.MAX_TAGS + 1).isEmpty()) return
        enqueueTagUpdate(entry.id) { current ->
            val next = ContextTags.add(current.tags, raw)
            if (next == null) {
                notify("태그는 최대 ${ContextTags.MAX_TAGS}개까지 달 수 있어요.")
                null
            } else next.takeIf { it != current.tags }
        }
    }

    private fun enqueueTagUpdate(entryId: Long, computeNext: (Entry) -> String?) {
        val prior = tagJob
        tagJob = viewModelScope.launch {
            prior?.join()
            val latest = cards.firstOrNull { it.id == entryId }
                ?: selected?.takeIf { it.id == entryId }
                ?: return@launch
            val next = computeNext(latest) ?: return@launch
            try {
                withContext(Dispatchers.IO) { store.updateTags(latest.id, next) }
                val fresh = cards.firstOrNull { it.id == latest.id }
                    ?: selected?.takeIf { it.id == latest.id }
                    ?: latest
                replace(fresh.copy(tags = next))
                if (page == Page.EDIT && draft.id == latest.id && draft.tags == initialTags) {
                    draft = draft.copy(tags = next)
                    initialTags = next
                }
                rememberCustomTagsAsPresets(next)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                notify("태그를 저장하지 못했어요.")
            }
        }
    }

    fun addCustomTagPreset(rawInput: String): Boolean {
        val updated = ContextTags.addPreset(customTagPresets, rawInput)
        if (updated == null) {
            notify("사용자 태그는 최대 ${ContextTags.MAX_PRESETS}개까지 추가할 수 있어요.")
            return false
        }
        if (updated == customTagPresets) return false
        customTagPresets = updated
        persistTagPresets(updated)
        return true
    }

    fun removeCustomTagPreset(tag: String) {
        val updated = ContextTags.removePreset(customTagPresets, tag)
        if (updated == customTagPresets) return
        customTagPresets = updated
        persistTagPresets(updated)
    }

    private fun rememberCustomTagsAsPresets(tags: String) {
        val updated = ContextTags.addPreset(customTagPresets, tags) ?: return
        if (updated == customTagPresets) return
        customTagPresets = updated
        persistTagPresets(updated)
    }

    private fun persistTagPresets(next: List<String>) {
        val prior = presetJob
        presetJob = viewModelScope.launch {
            prior?.join()
            try {
                withContext(Dispatchers.IO) { store.customTagPresets = next }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                notify("태그 목록을 저장하지 못했어요.")
            }
        }
    }

    private fun scheduleAccentBackfill() {
        val missing = cards.filter { it.accentBucket.isEmpty() && it.image != null }
            .map { it.id to requireNotNull(it.image) }
        if (missing.isEmpty()) return
        accentBackfillJob?.cancel()
        accentBackfillJob = viewModelScope.launch {
            val updates = withContext(Dispatchers.IO) {
                buildList {
                    for ((id, imgName) in missing) {
                        coroutineContext.ensureActive()
                        val info = try {
                            val thumb = store.loadPhoto(imgName, 96) ?: continue
                            try {
                                CardColorExtractor.extract(thumb)
                            } finally {
                                thumb.recycle()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // Corrupted/OOM thumbnail must never crash the app; skip and leave untouched.
                            continue
                        }
                        val ok = runCatching { store.updateAccent(id, info) }.getOrDefault(false)
                        if (ok) add(Triple(id, imgName, info))
                    }
                }
            }
            if (updates.isNotEmpty()) {
                val map = updates.associate { (id, imgName, info) -> id to (imgName to info) }
                cards = cards.map { entry ->
                    val upd = map[entry.id] ?: return@map entry
                    if (entry.image != upd.first || entry.accentBucket.isNotEmpty()) entry
                    else {
                        val info = upd.second
                        if (info == null) entry.copy(accentRgb = null, accentBucket = AccentColor.NONE_ID, accentZone = "")
                        else entry.copy(accentRgb = info.rgb, accentBucket = info.bucket.id, accentZone = info.zone.id)
                    }
                }
                selected?.let { cur ->
                    val upd = map[cur.id]
                    if (upd != null && cur.image == upd.first && cur.accentBucket.isEmpty()) {
                        val info = upd.second
                        selected = if (info == null) cur.copy(accentRgb = null, accentBucket = AccentColor.NONE_ID, accentZone = "")
                        else cur.copy(accentRgb = info.rgb, accentBucket = info.bucket.id, accentZone = info.zone.id)
                    }
                }
            }
        }
    }

    private fun backupDir(): File = File(getApplication<Application>().cacheDir, "backup").apply { mkdirs() }

    private fun cleanupStaleBackupTemp() {
        val keep = pendingBackup?.tempZip?.absolutePath
        val dir = File(getApplication<Application>().cacheDir, "backup")
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.absolutePath != keep) file.delete()
        }
    }

    private fun currentAppVersion(): String = runCatching {
        val app = getApplication<Application>()
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    fun exportBackup(uri: Uri, password: CharArray) {
        val pwCopy = password.copyOf()
        Arrays.fill(password, '\u0000')
        runTask("암호화 백업 파일을 만들고 있어요", "백업 파일을 만들지 못했어요. 저장 공간과 비밀번호를 확인해 주세요.") {
            val tempZip = File(backupDir(), "export-${UUID.randomUUID()}.zip")
            try {
                val app = getApplication<Application>()
                presetJob?.join()
                withContext(Dispatchers.IO) {
                    val allEntries = store.all()
                    val cardList = allEntries.filterNot { it.mine }
                    val payload = BackupPayload(
                        exportedAt = System.currentTimeMillis(),
                        appVersion = currentAppVersion(),
                        cards = cardList,
                        ownCard = allEntries.firstOrNull { it.mine },
                        prefs = BackupPrefs(
                            defaultTarget = store.defaultTarget,
                            aiAssistEnabled = store.aiAssistEnabled,
                            shareScope = store.shareScope,
                            customTagPresets = store.customTagPresets,
                        ),
                        prevLinks = CardBackup.buildPrevLinks(cardList),
                    )
                    val out = app.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("저장 위치를 열지 못했어요.")
                    out.use { stream ->
                        CardBackup.writeEncryptedBackup(
                            payload = payload,
                            password = pwCopy,
                            tempZipFile = tempZip,
                            output = stream,
                            imageProvider = { name -> store.openImageStream(name) },
                        )
                    }
                }
                notify("암호화 백업 파일을 저장했어요.")
            } catch (e: BackupException) {
                notify(e.message)
            } finally {
                Arrays.fill(pwCopy, '\u0000')
                tempZip.delete()
            }
        }
    }

    fun prepareRestore(uri: Uri, password: CharArray) {
        val pwCopy = password.copyOf()
        Arrays.fill(password, '\u0000')
        runTask("백업 파일을 확인하고 있어요", "백업 파일을 열지 못했어요. 비밀번호와 파일 상태를 확인해 주세요.") {
            cancelPendingBackup()
            val tempZip = File(backupDir(), "restore-${UUID.randomUUID()}.zip")
            var handedOff = false
            try {
                val app = getApplication<Application>()
                val pending = withContext(Dispatchers.IO) {
                    val input = app.contentResolver.openInputStream(uri)
                        ?: throw IOException("백업 파일을 열지 못했어요.")
                    input.use { stream -> CardBackup.decryptToZipFile(stream, pwCopy, tempZip) }
                    val payload = CardBackup.readPayload(tempZip)
                    val photoCount = CardBackup.countReferencedPhotos(payload, tempZip)
                    val existing = store.all().filterNot { it.mine }
                    val summary = CardBackup.summarize(payload, existing, photoCount)
                    PendingBackup(summary, payload, tempZip)
                }
                pendingBackup = pending
                handedOff = true
            } catch (e: BackupException) {
                notify(e.message)
            } finally {
                Arrays.fill(pwCopy, '\u0000')
                if (!handedOff) tempZip.delete()
            }
        }
    }

    fun confirmRestore(overwriteOwnCard: Boolean, restorePrefs: Boolean) {
        val pending = pendingBackup ?: return
        runTask("백업 데이터를 복원하고 있어요", "복원을 마치지 못했어요. 기존 명함은 안전하게 유지됐어요.") {
            pendingBackup = null
            try {
                presetJob?.join()
                val result = withContext(Dispatchers.IO) {
                    val existing = store.all()
                    val existingCards = existing.filterNot { it.mine }
                    val plan = CardBackup.planMergeRestore(
                        payload = pending.payload,
                        existingCards = existingCards,
                        includeOwnCard = overwriteOwnCard,
                        restorePrefs = restorePrefs,
                    )
                    val res = store.restoreFromBackup(pending.payload, plan, pending.tempZip)
                    val refreshed = store.all()
                    val prefs = listOf(store.defaultTarget, store.aiAssistEnabled, store.shareScope, store.customTagPresets)
                    Triple(res, refreshed, prefs)
                }
                val (res, refreshed, prefs) = result
                cards = refreshed.filterNot { it.mine }
                ownCard = refreshed.firstOrNull { it.mine }
                writtenDefault = prefs[0] as SaveTarget
                aiAssistEnabled = prefs[1] as Boolean
                scopeTracker = ShareScopeTracker(prefs[2] as ShareScope)
                shareScope = scopeTracker.current
                @Suppress("UNCHECKED_CAST")
                customTagPresets = prefs[3] as List<String>
                refreshAccounts()
                scheduleAccentBackfill()
                val parts = buildList {
                    add("새 명함 ${res.importedCards}장 복원")
                    if (res.skippedDuplicates > 0) add("중복 ${res.skippedDuplicates}장 건너뜀")
                    if (res.restoredOwnCard) add("내 명함 반영")
                    if (res.restoredPrefs) add("설정 반영")
                    if (res.missingPhotos > 0) add("누락 사진 ${res.missingPhotos}장")
                }
                notify(parts.joinToString(" · "))
            } catch (e: BackupException) {
                notify(e.message)
            } finally {
                pending.tempZip.delete()
            }
        }
    }

    fun cancelPendingBackup() {
        val current = pendingBackup
        pendingBackup = null
        current?.tempZip?.delete()
    }

    fun loadPhoto(uri: Uri, mine: Boolean, cleanUp: () -> Unit = {}) {
        origin = if (mine) Page.MINE else Page.BOOK
        editOrigin = origin
        forSelf = mine
        isBackCapture = false
        backSavesImmediately = false
        savedBackEntry = null
        openCrop(uri, cleanUp)
    }

    fun loadBackPhoto(uri: Uri, entry: Entry? = null, cleanUp: () -> Unit = {}) {
        isBackCapture = true
        backSavesImmediately = entry != null
        savedBackEntry = entry
        if (entry != null) origin = Page.DETAIL
        openCrop(uri, cleanUp)
    }

    private fun openCrop(uri: Uri, cleanUp: () -> Unit) {
        runTask("명함의 네 모서리를 찾고 있어요", "사진을 읽지 못했어요. 다른 사진을 골라 주세요.") {
            val image = try {
                withContext(Dispatchers.IO) { CardScanner.load(getApplication(), uri) }
            } finally {
                cleanUp()
            }
            val quad = withContext(Dispatchers.Default) { runCatching { CardScanner.find(image) }.getOrNull() }
            source = image
            autoCorners = quad
            corners = quad ?: Quad.full
            standardRatio = false
            page = Page.CROP
        }
    }

    fun rotate() {
        val old = source ?: return
        runTask("사진을 돌리고 있어요") {
            source = withContext(Dispatchers.Default) { CardScanner.rotate(old) }
            autoCorners = autoCorners?.rotate()
            corners = corners.rotate()
        }
    }

    fun scan() {
        val image = source ?: return
        val quad = corners
        val backMode = isBackCapture
        val immediate = backSavesImmediately
        val targetEntry = savedBackEntry
        runTask(
            if (backMode) "뒷면을 보정하고 글자를 읽고 있어요" else "글자를 읽고 항목을 구분하고 있어요",
            "사진 보정에 실패했어요. 모서리를 다시 맞춰 주세요."
        ) {
            val warped = withContext(Dispatchers.Default) { CardScanner.warp(image, quad, standardRatio) }
            val outcome = withContext(Dispatchers.Default) {
                var sideProof: ScanProof? = null
                val (oriented, raw, largeHints) = try {
                    val scanRes = CardScanner.orientAndRecognizeWithLayout(warped)
                    sideProof = ScanProof(
                        boxes = scanRes.layout.boxes,
                        passTexts = scanRes.passTexts,
                        width = scanRes.bitmap.width,
                        height = scanRes.bitmap.height,
                        isBack = backMode,
                        passBoxes = scanRes.passBoxes,
                    )
                    Triple(scanRes.bitmap, scanRes.text, scanRes.layout.largeTextHints)
                } catch (problem: Exception) {
                    if (problem is CancellationException) throw problem
                    val fallback = if (warped.height > warped.width) CardScanner.rotate(warped, 90f) else warped
                    Triple(fallback, "", emptyList())
                }
                val data = runCatching {
                    CardParser.parseHybrid(raw, activeClassifier(), largeHints)
                }.getOrDefault(CardFields())
                ScanOutcome(oriented, raw, sideProof, data)
            }
            val result = outcome.bitmap
            val text = outcome.text
            val sideProof = outcome.proof
            val fields = outcome.fields
            if (backMode) {
                if (immediate) {
                    val base = targetEntry ?: selected ?: error("명함을 찾지 못했어요.")
                    val mergedFields = base.fields.fillBlanksFrom(fields).trimmed()
                    val filled = mergedFields.countFilledDifference(base.fields)
                    val saved = withContext(Dispatchers.IO) {
                        store.save(base.copy(fields = mergedFields, ocr = mergeBackOcr(base.ocr, text)), backPhoto = result)
                    }
                    replace(saved)
                    clearCropState()
                    detailShowBack = true
                    page = Page.DETAIL
                    notify(
                        when {
                            filled > 0 -> "뒷면을 저장하고 비어 있던 ${filled}개 항목을 채웠어요."
                            text.isNotBlank() -> "뒷면을 저장했어요. 수정에서 ▼ 버튼으로 인식 내용을 고를 수 있어요."
                            else -> "뒷면 사진을 저장했어요."
                        }
                    )
                } else {
                    val before = draft.fields
                    val mergedFields = before.fillBlanksFrom(fields)
                    val filled = mergedFields.countFilledDifference(before)
                    correctedBack = result
                    backProof = sideProof
                    draft = draft.copy(fields = mergedFields, ocr = mergeBackOcr(draft.ocr, text))
                    clearCropState()
                    origin = editOrigin
                    detailShowBack = true
                    page = Page.EDIT
                    notify(
                        when {
                            filled > 0 -> "뒷면을 추가하고 비어 있던 ${filled}개 항목을 채웠어요."
                            text.isNotBlank() -> "뒷면을 추가했어요. ▼ 버튼으로 인식 내용을 고를 수 있어요."
                            else -> "뒷면 사진을 추가했어요."
                        }
                    )
                }
            } else {
                corrected = result
                val existing = if (forSelf) ownCard else null
                prepare((existing ?: Entry(mine = forSelf)).copy(fields = fields, ocr = text))
                frontProof = sideProof
                origin = editOrigin
                detailShowBack = false
                page = Page.EDIT
                if (fields == CardFields()) notify("자동 입력할 항목을 찾지 못했어요. 사진을 보며 직접 적어 주세요.")
            }
        }
    }

    private fun parsedFromOcr(ocr: String, keepMemo: String): CardFields {
        val clf = activeClassifier()
        val front = runCatching { CardParser.parseHybrid(stripBackOcr(ocr), clf) }.getOrDefault(CardFields())
        val backText = extractBackOcr(ocr)
        val merged = if (backText.isNotBlank()) {
            val back = runCatching { CardParser.parseHybrid(backText, clf) }.getOrDefault(CardFields())
            front.fillBlanksFrom(back)
        } else front
        return merged.copy(memo = keepMemo).trimmed()
    }

    fun reclassifyDraftFromOcr() {
        if (draft.ocr.isBlank()) return
        val ocr = draft.ocr
        val memo = draft.fields.memo
        runTask("인식 원문으로 다시 분류하고 있어요") {
            val updated = withContext(Dispatchers.Default) { parsedFromOcr(ocr, memo) }
            draft = draft.copy(fields = updated)
            notify("인식 원문으로 항목을 다시 분류했어요. 확인 후 저장해 주세요.")
        }
    }

    fun reclassifyFromOcr(entry: Entry) {
        if (entry.ocr.isBlank()) return
        runTask("인식 원문으로 다시 분류하고 있어요") {
            val updated = withContext(Dispatchers.Default) {
                entry.copy(fields = parsedFromOcr(entry.ocr, entry.fields.memo))
            }
            val saved = withContext(Dispatchers.IO) { store.save(updated) }
            replace(saved)
            notify("인식 원문으로 항목을 다시 분류했어요.")
        }
    }

    fun removeBackFromDraft() {
        correctedBack = null
        backProof = null
        draft = draft.copy(backImage = null, ocr = stripBackOcr(draft.ocr))
        detailShowBack = false
    }

    fun removeBack(entry: Entry) {
        runTask("뒷면 사진을 삭제하고 있어요") {
            val saved = withContext(Dispatchers.IO) {
                store.save(entry.copy(backImage = null, ocr = stripBackOcr(entry.ocr)))
            }
            replace(saved)
            detailShowBack = false
            notify("뒷면 사진을 삭제했어요.")
        }
    }

    fun reframe() {
        corrected = null
        isBackCapture = false
        backSavesImmediately = false
        page = Page.CROP
    }

    fun back() {
        if (busy != null) return
        if (page == Page.CROP && isBackCapture) {
            val returnToEdit = !backSavesImmediately
            clearCropState()
            if (returnToEdit) {
                origin = editOrigin
                page = Page.EDIT
            } else {
                page = Page.DETAIL
            }
        } else if (page == Page.CROP || page == Page.EDIT) {
            resetCapture()
            page = origin
        } else go(Page.BOOK)
    }

    private fun clearCropState() {
        source = null
        autoCorners = null
        isBackCapture = false
        backSavesImmediately = false
        savedBackEntry = null
    }

    private fun resetCapture() {
        clearCropState()
        corrected = null
        correctedBack = null
        frontProof = null
        backProof = null
        detailShowBack = false
        draft = Entry()
        initial = CardFields()
        initialTags = ""
        initialBackImage = null
        target = SaveTarget.Book
    }

    private fun replace(entry: Entry) {
        if (entry.mine) {
            ownCard = entry
        } else {
            cards = if (cards.none { it.id == entry.id }) listOf(entry) + cards
                else cards.map { if (it.id == entry.id) entry else it }
            if (selected?.id == entry.id) selected = entry
        }
    }

    fun toggleFavorite(entry: Entry) {
        val nextFav = !entry.favorite
        runTask(null) {
            withContext(Dispatchers.IO) { store.updateFavorite(entry.id, nextFav) }
            val fresh = cards.firstOrNull { it.id == entry.id }
                ?: selected?.takeIf { it.id == entry.id }
                ?: entry
            replace(fresh.copy(favorite = nextFav))
        }
    }

    fun delete(entry: Entry) {
        runTask("명함을 삭제하고 있어요") {
            withContext(Dispatchers.IO) { store.remove(entry) }
            if (entry.mine) ownCard = null else cards = cards.filterNot { it.id == entry.id }
            selected = null
            page = if (entry.mine) Page.MINE else Page.BOOK
            resetCapture()
            notify("명함첩에서 삭제했어요.")
        }
    }

    fun save() {
        val values = draft.fields.trimmed()
        val chosen = target
        val old = draft
        val photo = corrected
        val backPhoto = correctedBack
        val sync = updateLinked && old.contact != null
        val tagsUnchangedInDraft = old.tags == initialTags
        runTask("저장하고 있어요", "저장하지 못했어요. 휴대폰의 여유 공간을 확인해 주세요.") {
            tagJob?.join()
            val effectiveTags = if (old.id > 0L && tagsUnchangedInDraft) {
                cards.firstOrNull { it.id == old.id }?.tags ?: old.tags
            } else old.tags
            val saved = withContext(Dispatchers.IO) {
                val accent = photo?.let { runCatching { CardColorExtractor.extract(it) }.getOrNull() }
                val latestEntry = if (old.id > 0L) cards.firstOrNull { it.id == old.id } else null
                val withAccent = when {
                    photo != null && accent == null -> old.copy(fields = values, tags = effectiveTags, accentRgb = null, accentBucket = AccentColor.NONE_ID, accentZone = "")
                    photo != null && accent != null -> old.copy(fields = values, tags = effectiveTags, accentRgb = accent.rgb, accentBucket = accent.bucket.id, accentZone = accent.zone.id)
                    latestEntry != null -> old.copy(fields = values, tags = effectiveTags, accentRgb = latestEntry.accentRgb, accentBucket = latestEntry.accentBucket, accentZone = latestEntry.accentZone)
                    else -> old.copy(fields = values, tags = effectiveTags)
                }
                store.save(withAccent, photo, backPhoto)
            }
            if (!saved.mine) rememberCustomTagsAsPresets(saved.tags)
            replace(saved)
            resetCapture()
            if (saved.mine) {
                page = Page.MINE
                notify("내 명함을 저장했어요.")
            } else {
                if (old.id == 0L) {
                    query = ""
                    selectedTag = null
                    selectedAccent = null
                    selectedZone = null
                    favoritesOnly = false
                }
                detail(saved)
                when {
                    sync -> export(saved, requireNotNull(saved.contact).target, true)
                    chosen != SaveTarget.Book && saved.contact == null -> export(saved, chosen, false)
                    else -> notify("명함첩에 저장했어요.")
                }
            }
        }
    }

    /** (4) 승진·이직 업데이트: creates a new linked card and archives oldEntry atomically. */
    fun saveCareerUpdate(oldEntry: Entry, selectedKeys: Set<String>) {
        val incoming = draft.fields.trimmed()
        val mergedFields = CardHistory.applySelected(oldEntry.fields, incoming, selectedKeys)
        val combinedTags = ContextTags.parse(
            listOf(oldEntry.tags, draft.tags).filter { it.isNotBlank() }.joinToString(","),
            maxCount = ContextTags.MAX_TAGS * 2,
        )
        val tagsTruncated = combinedTags.size > ContextTags.MAX_TAGS
        val mergedTags = ContextTags.format(combinedTags.take(ContextTags.MAX_TAGS))
        val photo = corrected
        val backPhoto = correctedBack
        val incomingOcr = draft.ocr
        val chosen = target
        runTask("승진·이직 이력을 저장하고 있어요", "저장하지 못했어요. 여유 공간을 확인해 주세요.") {
            tagJob?.join()
            val (savedNew, archivedOld) = withContext(Dispatchers.IO) {
                val accent = photo?.let { runCatching { CardColorExtractor.extract(it) }.getOrNull() }
                val newEntry = Entry(
                    fields = mergedFields,
                    image = null,
                    backImage = null,
                    ocr = incomingOcr,
                    tags = mergedTags,
                    favorite = oldEntry.favorite,
                    accentRgb = if (photo != null) accent?.rgb else oldEntry.accentRgb,
                    accentBucket = if (photo != null) (accent?.bucket?.id ?: AccentColor.NONE_ID) else oldEntry.accentBucket,
                    accentZone = if (photo != null) (accent?.zone?.id ?: "") else oldEntry.accentZone,
                )
                store.saveCareerUpdate(oldEntry, newEntry, photo, backPhoto)
            }
            rememberCustomTagsAsPresets(mergedTags)
            replace(archivedOld)
            replace(savedNew)
            resetCapture()
            query = ""
            selectedTag = null
            selectedAccent = null
            selectedZone = null
            favoritesOnly = false
            detail(savedNew)
            if (chosen != SaveTarget.Book) export(savedNew, chosen, false)
            else if (tagsTruncated) notify("이전 명함을 보관하고 업데이트했어요. 태그는 최대 ${ContextTags.MAX_TAGS}개까지 유지됐어요.")
            else notify("이전 명함을 보관하고 새 명함으로 업데이트했어요.")
        }
    }

    fun unarchive(entry: Entry) {
        if (!entry.isArchived) return
        runTask(null, "보관 해제하지 못했어요.") {
            withContext(Dispatchers.IO) { store.unarchiveCard(entry.id) }
            val fresh = cards.firstOrNull { it.id == entry.id } ?: entry
            replace(fresh.copy(archivedAt = 0L))
            notify("이전 명함을 다시 목록에 표시해요.")
        }
    }

    fun exportExisting(entry: Entry, place: SaveTarget) {
        if (entry.contact != null || place == SaveTarget.Book) return
        runTask("연락처를 저장하고 있어요") { export(entry, place, false) }
    }

    private suspend fun export(entry: Entry, place: SaveTarget, update: Boolean) {
        if (place == SaveTarget.Editor) {
            messages.send(Effect.External(ContactBook.editorIntent(entry.fields)))
            return
        }
        val ref = try {
            withContext(Dispatchers.IO) {
                if (update) book.update(entry.fields, requireNotNull(entry.contact))
                else book.insert(entry.fields, place)
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            refreshAccounts()
            notify(if (update) "명함첩만 수정했어요. 기존 연락처의 변경 내용과 권한을 확인해 주세요."
                else "명함첩에만 저장했어요. 연락처 권한과 저장 위치를 확인해 주세요.")
            return
        }
        replace(entry.copy(contact = ref))
        try {
            withContext(Dispatchers.IO) { store.link(entry.id, ref) }
            notify(if (update) "명함첩과 연락처를 수정했어요." else "명함첩과 연락처에 저장했어요.")
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            notify("연락처는 저장했지만 연결 정보를 기록하지 못했어요.")
        }
    }

    fun openContact(ref: ContactRef) {
        runTask(null, "연락처 권한을 확인해 주세요.") {
            val intent = withContext(Dispatchers.IO) { book.viewIntent(ref) }
            if (intent != null) messages.send(Effect.External(intent))
            else notify("연락처를 찾지 못했어요. 연락처 권한과 삭제 여부를 확인해 주세요.")
        }
    }

    fun notify(text: String) {
        messages.trySend(Effect.Message(text, page))
    }

    private var working = false
    private fun runTask(
        label: String?,
        failure: String = "작업을 마치지 못했어요. 다시 시도해 주세요.",
        task: suspend () -> Unit
    ) {
        if (working) return
        working = true
        busy = label
        viewModelScope.launch {
            try {
                task()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                notify(failure)
            } finally {
                working = false
                busy = null
            }
        }
    }

    override fun onCleared() {
        accentBackfillJob?.cancel()
        cancelPendingBackup()
        classifier.close()
        messages.close()
        store.close()
        super.onCleared()
    }
}
