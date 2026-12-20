package kr.co.cardfolio.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.co.cardfolio.CardModel
import kr.co.cardfolio.core.*

private data class VerifyRequest(
    val label: String,
    val value: String,
    val snippet: VerifySnippet,
    val isPhone: Boolean,
    val onApply: (String) -> Unit,
)

@Composable
private fun Field(
    label: String, value: String, modifier: Modifier = Modifier, type: KeyboardType = KeyboardType.Text,
    lines: Int = 1, suggestions: List<String> = emptyList(), secondary: List<String> = emptyList(),
    append: Boolean = false, formatPhone: Boolean = false,
    verifySnippet: VerifySnippet? = null, onVerify: (() -> Unit)? = null,
    onChange: (String) -> Unit
) {
    val limit = if (lines > 1) 3000 else 500
    val primary = remember(suggestions) { suggestions.distinct().take(12) }
    val others = remember(secondary, primary) {
        val seen = primary.toSet()
        secondary.filterNot { it in seen }.distinct().take(20)
    }
    val hasChoices = primary.isNotEmpty() || others.isNotEmpty()
    var expanded by remember { mutableStateOf(false) }
    var wasFocused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val applyChoice: (String) -> Unit = { picked ->
        expanded = false
        val cleaned = if (formatPhone) formatPhoneNumber(picked) else picked
        val next = if (append && value.isNotBlank()) "$value\n$cleaned" else cleaned
        onChange(next.take(limit))
    }
    Box(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value, onValueChange = { if (it.length <= limit) onChange(it) },
            modifier = Modifier.fillMaxWidth().testTag("field-$label").onFocusChanged { state ->
                if (wasFocused && !state.isFocused && formatPhone && value.isNotBlank()) {
                    val normalized = formatPhoneNumber(value)
                    if (normalized != value) onChange(normalized)
                }
                wasFocused = state.isFocused
            },
            label = { Text(label) }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 10,
            shape = RoundedCornerShape(13.dp),
            leadingIcon = if (value.isNotEmpty()) {
                {
                    IconButton(onClick = { onChange("") }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Close, "$label 지우기", Modifier.size(16.dp), tint = Subtle)
                    }
                }
            } else null,
            trailingIcon = if (hasChoices || (verifySnippet != null && onVerify != null)) {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (verifySnippet != null && onVerify != null) {
                            val warn = verifySnippet.hasDisagreement
                            IconButton(onClick = { focus.clearFocus(); onVerify() }, modifier = Modifier.size(38.dp)) {
                                Icon(
                                    if (warn) Icons.Rounded.WarningAmber else Icons.Rounded.ImageSearch,
                                    "$label 인쇄 원문 대조",
                                    Modifier.size(20.dp),
                                    tint = if (warn) Color(0xFFB45309) else Teal,
                                )
                            }
                        }
                        if (hasChoices) {
                            IconButton(onClick = { focus.clearFocus(); expanded = true }, modifier = Modifier.size(38.dp)) {
                                Icon(Icons.Rounded.ArrowDropDown, "$label 자동 채우기", tint = Teal)
                            }
                        }
                    }
                }
            } else null,
            supportingText = if (verifySnippet?.hasDisagreement == true && onVerify != null) {
                {
                    Text(
                        "인식 패스 간 차이가 있어요 · 아이콘을 눌러 원본과 대조해 주세요",
                        color = Color(0xFFB45309), fontSize = 12.sp,
                        modifier = Modifier.clickable { focus.clearFocus(); onVerify() }
                    )
                }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = type,
                imeAction = if (lines == 1) ImeAction.Next else ImeAction.Default),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
                focusedBorderColor = Teal,
                unfocusedBorderColor = if (verifySnippet?.hasDisagreement == true) Color(0xFFD97706) else Color(0xFFCBD7D1),
                unfocusedLabelColor = Subtle
            )
        )
        DropdownMenu(
            expanded = expanded, onDismissRequest = { expanded = false },
            containerColor = Color.White,
            modifier = Modifier.heightIn(max = 320.dp).widthIn(min = 220.dp, max = 340.dp)
        ) {
            for (option in primary) {
                DropdownMenuItem(
                    text = { Text(option, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Ink) },
                    onClick = { applyChoice(option) }
                )
            }
            if (primary.isNotEmpty() && others.isNotEmpty()) {
                HorizontalDivider(color = Rule)
                Text("다른 인식 항목", Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    fontSize = 12.sp, color = Subtle, fontWeight = FontWeight.Medium)
            }
            for (option in others) {
                DropdownMenuItem(
                    text = { Text(option, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Subtle) },
                    onClick = { applyChoice(option) }
                )
            }
        }
    }
}

@Composable
fun EditPage(model: CardModel, back: () -> Unit, requestContacts: () -> Unit, onAddBack: () -> Unit) {
    val draft = model.draft
    val f = draft.fields
    val mine = draft.mine
    val current = draft.contact
    val fresh = model.corrected
    val freshBack = model.correctedBack
    val hasBack = freshBack != null || draft.backImage != null
    var showTarget by rememberSaveable { mutableStateOf(false) }
    var duplicate by remember { mutableStateOf<Pair<Entry, DuplicateKind>?>(null) }
    var reframe by rememberSaveable { mutableStateOf(false) }
    var removeBack by rememberSaveable { mutableStateOf(false) }
    var reclassify by rememberSaveable { mutableStateOf(false) }
    var showRaw by rememberSaveable { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    var verifyReq by remember { mutableStateOf<VerifyRequest?>(null) }
    val focus = LocalFocusManager.current
    val suggestions = remember(draft.ocr) { CardParser.suggestions(draft.ocr) }
    val frontProof = model.frontProof
    val backProof = model.backProof
    fun snippetFor(label: String, value: String, isPhone: Boolean): VerifySnippet? =
        if (fresh == null && freshBack == null) null
        else CardVerify.findSnippet(label, value, frontProof, backProof, isPhone)
    val otherLines = suggestions.all
    val heading = when {
        mine -> if (draft.id == 0L) "내 명함 등록" else "내 명함 수정"
        fresh != null -> "인식 결과 확인"
        draft.id != 0L -> "명함 수정"
        else -> "직접 입력"
    }
    val valid = f.name.isNotBlank() || f.nameEn.isNotBlank() || f.company.isNotBlank() ||
        (!mine && (f.phones.isNotEmpty() || f.email.isNotBlank()))
    val submit = {
        focus.clearFocus()
        if (!valid) invalid = true
        else if (model.duplicateMatch != null) duplicate = model.duplicateMatch
        else model.save()
    }
    Column(Modifier.fillMaxSize()) {
        SmallBar(heading, back) {
            TextButton(onClick = submit) { Text("저장", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
            .padding(start = 19.dp, end = 19.dp, bottom = 26.dp)) {
            if (draft.image != null || fresh != null || hasBack) {
                Spacer(Modifier.height(6.dp))
                ScanPhoto(model, draft, fresh = fresh, freshBack = freshBack, preferBack = model.detailShowBack)
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                if (fresh != null && model.source != null) {
                    TextButton({ reframe = true }) { Text("다시 보정") }
                }
                TextButton(onClick = onAddBack) {
                    Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (hasBack) "뒷면 교체" else "뒷면 추가")
                }
                if (hasBack) {
                    TextButton({ removeBack = true }) { Text("뒷면 삭제", color = Danger) }
                }
                if (draft.ocr.isNotBlank()) TextButton({ reclassify = true }) { Text("다시 분류") }
                if (draft.ocr.isNotBlank()) TextButton({ showRaw = !showRaw }) {
                    Text(if (showRaw) "인식 원문 닫기" else "인식 원문 보기")
                    Icon(if (showRaw) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
            }
            if (showRaw && draft.ocr.isNotBlank()) Panel { SelectionContainer {
                Text(draft.ocr, Modifier.padding(16.dp), fontSize = 14.sp, color = Ink, lineHeight = 21.sp)
            } }
            if (fresh != null || mine) {
                val tip = when {
                    mine -> "메모와 사진을 제외한 입력 내용이 내 명함 QR에 담겨요."
                    draft.ocr.isBlank() -> "글자를 읽지 못했어요. 사진을 다시 보정하거나 아래에 직접 입력해 주세요."
                    else -> "사진을 눌러 확대하고, 각 칸의 ▼ 버튼으로 인식된 내용을 바로 고를 수 있어요."
                }
                Text(tip, Modifier.fillMaxWidth().padding(top = 6.dp)
                    .background(Mint, ButtonShape).padding(14.dp), color = DarkTeal, fontSize = 14.sp, lineHeight = 21.sp)
            }
            SectionTitle("기본 정보")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field("이름", f.name, suggestions = suggestions.names, secondary = otherLines) { model.change(f.copy(name = it)) }
                Field("영문 이름", f.nameEn, suggestions = suggestions.namesEn, secondary = otherLines) { model.change(f.copy(nameEn = it)) }
                Field("회사명", f.company, suggestions = suggestions.companies, secondary = otherLines) { model.change(f.copy(company = it)) }
                Field("부서", f.department, suggestions = suggestions.departments, secondary = otherLines) { model.change(f.copy(department = it)) }
                Field("직함", f.title, suggestions = suggestions.titles, secondary = otherLines) { model.change(f.copy(title = it)) }
                Field("영문 직함", f.titleEn, suggestions = suggestions.titlesEn, secondary = otherLines) { model.change(f.copy(titleEn = it)) }
            }
            SectionTitle("연락처")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val p1Snip = remember(f.phone1, frontProof, backProof) { snippetFor("전화번호 1", f.phone1, true) }
                val p2Snip = remember(f.phone2, frontProof, backProof) { snippetFor("전화번호 2", f.phone2, true) }
                val p3Snip = remember(f.phone3, frontProof, backProof) { snippetFor("전화번호 3", f.phone3, true) }
                val faxSnip = remember(f.fax, frontProof, backProof) { snippetFor("팩스", f.fax, true) }
                val emailSnip = remember(f.email, frontProof, backProof) { snippetFor("이메일", f.email, false) }
                Field("전화번호 1", f.phone1, type = KeyboardType.Phone, suggestions = suggestions.phones, secondary = otherLines, formatPhone = true,
                    verifySnippet = p1Snip, onVerify = p1Snip?.let { s -> { verifyReq = VerifyRequest("전화번호 1", f.phone1, s, true) { v -> model.change(f.copy(phone1 = v)) } } }) { model.change(f.copy(phone1 = it)) }
                Field("전화번호 2", f.phone2, type = KeyboardType.Phone, suggestions = suggestions.phones, secondary = otherLines, formatPhone = true,
                    verifySnippet = p2Snip, onVerify = p2Snip?.let { s -> { verifyReq = VerifyRequest("전화번호 2", f.phone2, s, true) { v -> model.change(f.copy(phone2 = v)) } } }) { model.change(f.copy(phone2 = it)) }
                Field("전화번호 3", f.phone3, type = KeyboardType.Phone, suggestions = suggestions.phones, secondary = otherLines, formatPhone = true,
                    verifySnippet = p3Snip, onVerify = p3Snip?.let { s -> { verifyReq = VerifyRequest("전화번호 3", f.phone3, s, true) { v -> model.change(f.copy(phone3 = v)) } } }) { model.change(f.copy(phone3 = it)) }
                Field("팩스", f.fax, type = KeyboardType.Phone, suggestions = suggestions.phones, secondary = otherLines, formatPhone = true,
                    verifySnippet = faxSnip, onVerify = faxSnip?.let { s -> { verifyReq = VerifyRequest("팩스", f.fax, s, true) { v -> model.change(f.copy(fax = v)) } } }) { model.change(f.copy(fax = it)) }
                Field("이메일", f.email, type = KeyboardType.Email, suggestions = suggestions.emails, secondary = otherLines,
                    verifySnippet = emailSnip, onVerify = emailSnip?.let { s -> { verifyReq = VerifyRequest("이메일", f.email, s, false) { v -> model.change(f.copy(email = v)) } } }) { model.change(f.copy(email = it)) }
                Field("주소", f.address, lines = 2, suggestions = suggestions.addresses, secondary = otherLines) { model.change(f.copy(address = it)) }
                Field("웹사이트", f.website, type = KeyboardType.Uri, suggestions = suggestions.websites, secondary = otherLines) { model.change(f.copy(website = it)) }
                if (!mine) {
                    ContextTagSection(
                        currentTags = draft.tags,
                        customPresets = model.customTagPresets,
                        recentCustom = remember(model.cards) { ContextTags.recentCustom(model.cards) },
                        onChange = { model.changeDraftTags(it) },
                        onAddCustomPreset = { model.addCustomTagPreset(it) },
                        onLimitReached = { model.notify("태그는 최대 ${ContextTags.MAX_TAGS}개까지 달 수 있어요.") },
                    )
                }
                Field("메모", f.memo, lines = 3, suggestions = otherLines, append = true) { model.change(f.copy(memo = it)) }
            }
            if (!mine && (model.target != SaveTarget.Book || model.updateLinked)) {
                Text("연락처에는 메모도 저장됩니다. 사진과 인식 원문은 명함첩에만 남아요.",
                    Modifier.padding(7.dp, 10.dp), color = Subtle, fontSize = 13.sp)
            }
        }
        HorizontalDivider()
        Column(Modifier.background(Color.White).padding(start = 19.dp, end = 19.dp, bottom = 12.dp)) {
            if (invalid && !valid) Text(
                if (mine) "이름이나 회사명을 입력해 주세요." else "이름, 회사명, 전화번호, 이메일 중 한 가지를 입력해 주세요.",
                Modifier.padding(top = 10.dp), color = Danger, fontSize = 14.sp)
            if (!mine) {
                if (current == null) {
                    val selected = model.target
                    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clickable {
                        focus.clearFocus()
                        showTarget = true
                    }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("저장 위치", fontSize = 14.sp, color = Subtle)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                            Text(selected.label, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Teal)
                            if (selected is SaveTarget.Cloud) Text(selected.account, fontSize = 12.sp,
                                color = Subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Rounded.ExpandMore, null, tint = Teal)
                    }
                } else Row(Modifier.fillMaxWidth().heightIn(min = 58.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("연결된 연락처도 수정", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(current.target.label, color = Subtle, fontSize = 13.sp)
                    }
                    Switch(model.updateLinked, onCheckedChange = {
                        if (it && !model.destinations.permitted) requestContacts() else model.updateLinked = it
                    })
                }
            } else Spacer(Modifier.height(12.dp))
            SolidAction(if (mine) "저장하고 QR 보기" else "명함 저장", Icons.Rounded.Check,
                Modifier.fillMaxWidth(), onClick = submit)
        }
    }
    if (showTarget) DestinationSheet(model, model.target, requestContacts, { showTarget = false }) { model.target = it }
    if (reframe) Confirm("다시 보정할까요?", "현재 입력한 내용은 새 인식 결과로 바뀝니다.", "다시 보정",
        { reframe = false }) { model.reframe() }
    if (removeBack) Confirm("뒷면 사진을 삭제할까요?", "뒷면 사진과 뒷면 인식 원문이 제거됩니다.", "삭제",
        { removeBack = false }, true) { model.removeBackFromDraft() }
    if (reclassify) Confirm("원문으로 다시 분류할까요?", "메모는 유지하고, 앞면·뒷면 인식 원문으로 각 항목을 다시 채웁니다.", "다시 분류",
        { reclassify = false }) { model.reclassifyDraftFromOcr() }
    duplicate?.let { (other, kind) ->
        if (kind == DuplicateKind.COLLEAGUE) {
            val shared = f.sharedLandlineWith(other.fields)
            val otherShared = other.fields.sharedLandlineWith(f)
            val detail = buildString {
                append("‘${other.fields.displayName}’ 명함과 같은 회사 대표번호를 쓰고 있어요.")
                if (!shared.isNullOrBlank() || !otherShared.isNullOrBlank()) {
                    append("\n• 기존: ${other.fields.displayName} · ${otherShared.orEmpty()}")
                    append("\n• 현재: ${f.displayName} · ${shared.orEmpty()}")
                }
                append("\n별도 동료 명함으로 저장할까요?")
            }
            Confirm("같은 대표번호 동료가 있어요", detail, "동료로 저장", { duplicate = null }) { model.save() }
        } else {
            val diffs = remember(other.fields, f) { CardHistory.computeDiffs(other.fields, f.trimmed()) }
            if (draft.id == 0L && diffs.isNotEmpty()) {
                CareerChangeDialog(
                    existing = other,
                    diffs = diffs,
                    onDismiss = { duplicate = null },
                    onSaveSeparate = { duplicate = null; model.save() },
                    onUpdateCareer = { selectedKeys ->
                        duplicate = null
                        model.saveCareerUpdate(other, selectedKeys)
                    },
                )
            } else {
                Confirm("이미 저장한 번호나 이메일이에요",
                    "‘${other.fields.displayName}’ 명함과 연락처가 같아요. 별도 명함으로 저장할까요?",
                    "계속 저장", { duplicate = null }) { model.save() }
            }
        }
    }
    verifyReq?.let { req ->
        val srcBitmap = if (req.snippet.isBack) freshBack else fresh
        VerifyDialog(req, srcBitmap, onDismiss = { verifyReq = null })
    }
}

@Composable
private fun VerifyDialog(req: VerifyRequest, source: Bitmap?, onDismiss: () -> Unit) {
    var edited by remember(req.value) { mutableStateOf(req.value) }
    val cropBitmap = remember(source, req.snippet.cropBox) {
        source?.let { bmp ->
            val b = req.snippet.cropBox
            val x = b.left.coerceIn(0, (bmp.width - 1).coerceAtLeast(0))
            val y = b.top.coerceIn(0, (bmp.height - 1).coerceAtLeast(0))
            val w = (b.right - x).coerceIn(1, (bmp.width - x).coerceAtLeast(1))
            val h = (b.bottom - y).coerceIn(1, (bmp.height - y).coerceAtLeast(1))
            runCatching { Bitmap.createBitmap(bmp, x, y, w, h) }.getOrNull()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (req.snippet.hasDisagreement) Icons.Rounded.WarningAmber else Icons.Rounded.ImageSearch,
                    null,
                    tint = if (req.snippet.hasDisagreement) Color(0xFFB45309) else Teal,
                )
                Spacer(Modifier.width(8.dp))
                Text("${req.label} 원문 대조", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (req.snippet.isBack) "뒷면 인쇄 원본 확대" else "앞면 인쇄 원본 확대",
                    fontSize = 12.sp, color = Subtle, fontWeight = FontWeight.Medium
                )
                if (cropBitmap != null) {
                    Image(
                        cropBitmap.asImageBitmap(),
                        contentDescription = "${req.label} 확대 이미지",
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp, max = 140.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, Rule, RoundedCornerShape(10.dp))
                            .background(Color(0xFFF3F6F5)),
                        contentScale = ContentScale.Fit,
                    )
                }
                Text("선택된 인식 줄", fontSize = 12.sp, color = Subtle)
                val highlightedPrimary = remember(req.snippet.primaryLine, req.snippet.diffIndices) {
                    buildAnnotatedString {
                        req.snippet.primaryLine.forEachIndexed { idx, ch ->
                            if (idx in req.snippet.diffIndices) {
                                withStyle(
                                    SpanStyle(
                                        color = Color(0xFF7C2D12),
                                        background = Color(0xFFFCD34D),
                                        fontWeight = FontWeight.ExtraBold,
                                        textDecoration = TextDecoration.Underline,
                                    )
                                ) {
                                    append(ch)
                                }
                            } else append(ch)
                        }
                    }
                }
                Text(
                    highlightedPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp,
                    modifier = Modifier.fillMaxWidth().background(Color(0xFFF6F8F7), RoundedCornerShape(8.dp)).padding(10.dp),
                )
                req.snippet.altLine?.let { alt ->
                    Text("다른 보정 패스 인식 (다른 자리 강조)", fontSize = 12.sp, color = Color(0xFFB45309))
                    val highlightedAlt = remember(alt, req.snippet.altDiffIndices) {
                        buildAnnotatedString {
                            alt.forEachIndexed { idx, ch ->
                                if (idx in req.snippet.altDiffIndices) {
                                    withStyle(
                                        SpanStyle(
                                            color = Color(0xFF7C2D12),
                                            background = Color(0xFFFCD34D),
                                            fontWeight = FontWeight.ExtraBold,
                                            textDecoration = TextDecoration.Underline,
                                        )
                                    ) {
                                        append(ch)
                                    }
                                } else append(ch)
                            }
                        }
                    }
                    Text(
                        highlightedAlt,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        modifier = Modifier.fillMaxWidth().background(Color(0xFFFFFBEB), RoundedCornerShape(8.dp)).padding(10.dp),
                    )
                }
                OutlinedTextField(
                    value = edited,
                    onValueChange = { if (it.length <= 120) edited = it },
                    label = { Text("저장할 값 수정") },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 16.sp),
                    keyboardOptions = KeyboardOptions(keyboardType = if (req.isPhone) KeyboardType.Phone else KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val finalValue = if (req.isPhone) formatPhoneNumber(edited) else edited.trim()
                req.onApply(finalValue)
                onDismiss()
            }) { Text("적용", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("닫기", color = Subtle) }
        },
    )
}

@Composable
private fun CareerChangeDialog(
    existing: Entry,
    diffs: List<FieldDiff>,
    onDismiss: () -> Unit,
    onSaveSeparate: () -> Unit,
    onUpdateCareer: (Set<String>) -> Unit,
) {
    val selected = remember(existing.id, diffs) {
        mutableStateMapOf<String, Boolean>().apply {
            diffs.forEach { d -> put(d.key, d.defaultApply) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.History, null, tint = Teal)
                Spacer(Modifier.width(8.dp))
                Text("승진·이직 전후 비교", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "‘${existing.fields.displayName}’ 명함과 바뀐 항목이에요. 반영할 항목만 고르면 기존 명함은 이력으로 안전하게 보관돼요.",
                    fontSize = 13.sp, color = Subtle, lineHeight = 19.sp,
                )
                for (d in diffs) {
                    val checked = selected[d.key] ?: false
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (checked) Mint.copy(alpha = 0.45f) else Color(0xFFF6F8F7))
                            .clickable { selected[d.key] = !checked }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = { selected[d.key] = it })
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(d.label, fontSize = 12.sp, color = Subtle, fontWeight = FontWeight.SemiBold)
                            Text("이전: ${d.before.ifBlank { "(비어 있음)" }}", fontSize = 12.sp, color = Subtle)
                            Text(
                                "변경: ${d.after.ifBlank { "(비워 두기)" }}",
                                fontSize = 13.sp,
                                color = if (d.after.isBlank()) Danger else DarkTeal,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                TextButton(onClick = onSaveSeparate, modifier = Modifier.align(Alignment.End)) {
                    Text("별도 명함으로 저장", color = Subtle, fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onUpdateCareer(selected.filterValues { it }.keys)
            }) { Text("이력 보관 후 업데이트", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소", color = Subtle) }
        },
    )
}

@Composable
internal fun ContextTagSection(
    currentTags: String,
    customPresets: List<String> = emptyList(),
    recentCustom: List<String>,
    onChange: (String) -> Unit,
    onAddCustomPreset: ((String) -> Unit)? = null,
    onLimitReached: () -> Unit,
) {
    val active = remember(currentTags) { ContextTags.parse(currentTags) }
    val choices = remember(customPresets, recentCustom, active) {
        val list = LinkedHashSet<String>()
        list.addAll(ContextTags.PRESETS)
        list.addAll(customPresets)
        list.addAll(recentCustom)
        list.addAll(active)
        list.toList()
    }
    var custom by remember { mutableStateOf("") }
    val addCustom = {
        val parsed = ContextTags.parse(custom, maxCount = ContextTags.MAX_TAGS)
        if (parsed.isNotEmpty()) {
            val next = ContextTags.add(currentTags, custom)
            if (next == null) onLimitReached() else {
                onAddCustomPreset?.invoke(custom)
                onChange(next)
                custom = ""
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("만남 맥락 태그 (${active.size}/${ContextTags.MAX_TAGS})", fontSize = 13.sp, color = Subtle, fontWeight = FontWeight.Medium)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (tag in choices) {
                val selected = active.any { it.equals(tag, ignoreCase = true) }
                FilterChip(
                    selected = selected,
                    onClick = {
                        val next = ContextTags.toggle(currentTags, tag)
                        if (next == null) onLimitReached() else onChange(next)
                    },
                    label = { Text(tag, fontSize = 13.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Mint,
                        selectedLabelColor = DarkTeal,
                    ),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = custom,
                onValueChange = { if (it.length <= 80) custom = it },
                placeholder = { Text("새 태그 추가 (쉼표로 여러 개 가능)", fontSize = 13.sp, color = Subtle) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { addCustom() }),
                modifier = Modifier.weight(1f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.White,
                    unfocusedContainerColor = Color.White,
                    focusedBorderColor = Teal,
                    unfocusedBorderColor = Rule,
                ),
            )
            TextButton(
                enabled = ContextTags.parse(custom, maxCount = ContextTags.MAX_TAGS).isNotEmpty(),
                onClick = addCustom,
            ) { Text("추가", fontWeight = FontWeight.Bold) }
        }
    }
}
