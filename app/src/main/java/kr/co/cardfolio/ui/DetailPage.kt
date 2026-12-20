package kr.co.cardfolio.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TextSnippet
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.co.cardfolio.CardModel
import kr.co.cardfolio.core.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun DetailPage(
    model: CardModel, entry: Entry, back: () -> Unit, requestContacts: () -> Unit,
    contact: (String, Boolean) -> Unit, launch: (Intent) -> Unit, onAddBack: () -> Unit
) {
    val f = entry.fields
    val numbers = f.phones
    val hasBack = entry.backImage != null
    var remove by rememberSaveable { mutableStateOf(false) }
    var removeBack by rememberSaveable { mutableStateOf(false) }
    var reclassify by rememberSaveable { mutableStateOf(false) }
    var copy by rememberSaveable { mutableStateOf(false) }
    var showRaw by rememberSaveable { mutableStateOf(false) }
    var showTags by rememberSaveable { mutableStateOf(false) }
    var choosing by remember { mutableStateOf<Boolean?>(null) }
    var pending by remember { mutableStateOf<SaveTarget?>(null) }
    fun choose(sms: Boolean) {
        if (numbers.size == 1) contact(numbers.first(), sms)
        else choosing = sms
    }
    Column(Modifier.fillMaxSize()) {
        SmallBar("명함 상세", back) {
            IconButton(onClick = { model.toggleFavorite(entry) }) {
                if (entry.favorite) Icon(Icons.Rounded.Star, "즐겨찾기 해제", tint = Color(0xFFDB9416))
                else Icon(Icons.Rounded.StarBorder, "즐겨찾기 추가")
            }
            TextButton({ model.edit(entry) }) {
                Text("수정", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
            .padding(start = 19.dp, end = 19.dp, top = 6.dp, bottom = 28.dp)) {
            ScanPhoto(model, entry, preferBack = model.detailShowBack)
            val successor = remember(model.cards, entry) { model.successorOf(entry) }
            if (entry.isArchived) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp)
                        .background(Color(0xFFFFFBEB), RoundedCornerShape(12.dp))
                        .border(1.dp, Color(0xFFFDE68A), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.History, null, Modifier.size(18.dp), tint = Color(0xFFB45309))
                    Column(Modifier.weight(1f)) {
                        Text("보관된 이전 명함", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFF92400E))
                        Text(
                            if (successor != null) "새 명함(${successor.fields.company.ifBlank { successor.fields.displayName }})으로 업데이트되었어요."
                            else "기본 목록에서는 숨겨져 있어요.",
                            fontSize = 12.sp, color = Color(0xFF92400E),
                        )
                    }
                    if (successor != null) {
                        TextButton({ model.detail(successor) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text("최신 보기", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        TextButton({ model.unarchive(entry) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text("복구", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (entry.image != null || hasBack) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onAddBack) {
                        Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (hasBack) "뒷면 교체" else "뒷면 추가")
                    }
                    if (hasBack) {
                        TextButton({ removeBack = true }) { Text("뒷면 삭제", color = Danger) }
                    }
                }
            }
            Column(Modifier.padding(top = 20.dp, start = 3.dp, bottom = 19.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (f.company.isNotBlank() && f.company != f.displayName)
                    Text(f.company, color = Teal, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                SelectionContainer {
                    Text(f.displayName, color = Ink, fontWeight = FontWeight.Bold, fontSize = 28.sp,
                        lineHeight = 36.sp, letterSpacing = (-.6).sp)
                }
                if (f.name.isNotBlank() && f.nameEn.isNotBlank()) {
                    SelectionContainer { Text(f.nameEn, color = Subtle, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
                }
                if (f.role.isNotBlank()) Text(f.role, color = Subtle, fontSize = 16.sp)
                if (f.title.isNotBlank() && f.titleEn.isNotBlank()) Text(f.titleEn, color = Subtle, fontSize = 14.sp)
                val entryTags = remember(entry.tags) { ContextTags.parse(entry.tags) }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (tag in entryTags) {
                        Text(
                            "#$tag",
                            color = DarkTeal,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .background(Mint, RoundedCornerShape(8.dp))
                                .clickable { showTags = true }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                    Text(
                        if (entryTags.isEmpty()) "+ 만남 태그" else "+ 태그 편집",
                        color = Teal,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .border(1.dp, Rule, RoundedCornerShape(8.dp))
                            .clickable { showTags = true }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                    val accentBucket = AccentColor.fromId(entry.accentBucket)
                    val accentZone = AccentZone.fromId(entry.accentZone)
                    if (entry.accentRgb != null && accentBucket != null) {
                        Row(
                            Modifier.background(Color(0xFFF1F4F3), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                Modifier.size(10.dp).background(Color(0xFF000000.toInt() or entry.accentRgb), CircleShape)
                                    .border(0.5.dp, Rule, CircleShape)
                            )
                            Text(
                                if (accentZone != null) "${accentBucket.label} · ${accentZone.label}" else accentBucket.label,
                                fontSize = 11.sp, color = Subtle, fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            if (numbers.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SolidAction("전화", Icons.Rounded.Call, Modifier.weight(1f)) { choose(false) }
                    LightAction("문자", Icons.Rounded.ChatBubbleOutline, Modifier.weight(1f)) { choose(true) }
                }
            }
            if (numbers.isNotEmpty() || listOf(f.email, f.address, f.fax, f.website).any { it.isNotBlank() }) {
                SectionTitle("연락처")
                Panel {
                    numbers.forEachIndexed { i, number ->
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 17.dp))
                        Row(Modifier.fillMaxWidth().padding(start = 17.dp, end = 5.dp, top = 9.dp, bottom = 9.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 5.dp)) {
                                Text(if (mobileType(number, i == 0)) "휴대폰" else "전화", color = Subtle, fontSize = 13.sp)
                                SelectionContainer {
                                    Text(number, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                            IconButton({ contact(number, false) }) { Icon(Icons.Rounded.Call, "$number 전화", tint = Teal) }
                            IconButton({ contact(number, true) }) { Icon(Icons.Rounded.ChatBubbleOutline, "$number 문자", tint = Teal) }
                        }
                    }
                    if (f.fax.isNotBlank()) Info("팩스", f.fax)
                    if (f.email.isNotBlank()) Info("이메일", f.email) {
                        launch(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", f.email, null)))
                    }
                    if (f.address.isNotBlank()) Info("주소", f.address) {
                        launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(f.address)}")))
                    }
                    if (f.website.isNotBlank()) Info("웹사이트", f.website) {
                        val url = f.website.let { if (':' in it && !it.startsWith("www.")) it else "https://$it" }
                        val uri = Uri.parse(url)
                        if (uri.scheme?.lowercase() in listOf("https", "http") && !uri.host.isNullOrBlank())
                            launch(Intent(Intent.ACTION_VIEW, uri))
                        else model.notify("웹사이트 주소를 확인해 주세요.")
                    }
                }
            }
            if (f.memo.isNotBlank()) {
                SectionTitle("메모")
                Panel { SelectionContainer { Text(f.memo, Modifier.padding(17.dp), fontSize = 16.sp, lineHeight = 24.sp) } }
            }
            val colleagues = remember(model.cards, entry) { model.colleaguesOf(entry) }
            if (colleagues.isNotEmpty()) {
                SectionTitle("같은 대표번호 동료 (${colleagues.size}명)")
                Panel {
                    colleagues.forEachIndexed { idx, peer ->
                        if (idx > 0) HorizontalDivider(Modifier.padding(start = 70.dp))
                        val sharedNum = peer.fields.sharedLandlineWith(f)
                        val peerSub = listOfNotNull(
                            peer.fields.role.takeIf { it.isNotBlank() },
                            sharedNum?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        RowAction(Icons.Rounded.Groups, peer.fields.displayName, peerSub,
                            onClick = { model.detail(peer) })
                    }
                }
            }
            val history = remember(model.cards, entry) { model.predecessorsOf(entry) }
            if (history.isNotEmpty()) {
                SectionTitle("승진·이직 이력 (${history.size}건)")
                Panel {
                    var newer = entry
                    history.forEachIndexed { idx, prev ->
                        if (idx > 0) HorizontalDivider(Modifier.padding(start = 70.dp))
                        val prevDate = Instant.ofEpochMilli(prev.created).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("yyyy. M. d."))
                        val summary = CardHistory.summaryLine(prev.fields, newer.fields)
                        val title = listOf(prev.fields.company, prev.fields.role)
                            .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { prev.fields.displayName }
                        RowAction(Icons.Rounded.History, "$title ($prevDate)", summary,
                            onClick = { model.detail(prev) })
                        newer = prev
                    }
                }
            }
            Spacer(Modifier.height(19.dp))
            Panel {
                val ref = entry.contact
                if (ref == null) {
                    RowAction(Icons.Rounded.PersonAddAlt, "연락처에 추가", "휴대폰 또는 계정에 저장",
                        onClick = { copy = true })
                } else {
                    RowAction(Icons.Rounded.Contacts, "저장한 연락처 열기",
                        if (ref.target is SaveTarget.Cloud) ref.target.summary else ref.target.label,
                        onClick = {
                            if (model.destinations.permitted) model.openContact(ref) else requestContacts()
                        })
                }
                if (entry.image == null && !hasBack) {
                    HorizontalDivider(Modifier.padding(start = 70.dp))
                    RowAction(Icons.Rounded.AddPhotoAlternate, "뒷면 추가", "명함 뒷면 사진 촬영 또는 불러오기",
                        onClick = onAddBack)
                }
                if (entry.ocr.isNotBlank()) {
                    HorizontalDivider(Modifier.padding(start = 70.dp))
                    RowAction(Icons.Rounded.AutoFixHigh, "원문으로 다시 분류", "메모는 유지하고 앞·뒷면 원문 재분석",
                        onClick = { reclassify = true })
                    HorizontalDivider(Modifier.padding(start = 70.dp))
                    RowAction(Icons.AutoMirrored.Rounded.TextSnippet, if (showRaw) "인식 원문 닫기" else "인식 원문 보기",
                        onClick = { showRaw = !showRaw })
                    if (showRaw) SelectionContainer {
                        Text(entry.ocr, Modifier.padding(17.dp), color = Ink, lineHeight = 22.sp)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 13.dp, start = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                val date = Instant.ofEpochMilli(entry.created).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("yyyy. M. d."))
                Text("$date 등록", color = Subtle, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton({ remove = true }) { Text("명함 삭제", color = Danger) }
            }
        }
    }
    choosing?.let { sms ->
        AlertDialog(
            onDismissRequest = { choosing = null },
            title = { Text(if (sms) "문자 보낼 번호" else "전화 걸 번호", fontSize = 20.sp) },
            text = { Column {
                for (num in numbers) TextButton(onClick = { choosing = null; contact(num, sms) },
                    modifier = Modifier.fillMaxWidth()) { Text(num, fontSize = 18.sp) }
            } },
            confirmButton = { TextButton({ choosing = null }) { Text("취소") } }
        )
    }
    if (remove) Confirm("명함을 삭제할까요?", "사진과 메모가 함께 삭제돼요. 휴대폰과 계정에 저장한 연락처는 남습니다.",
        "삭제", { remove = false }, true) { model.delete(entry) }
    if (removeBack) Confirm("뒷면 사진을 삭제할까요?", "앞면 사진과 입력한 정보는 그대로 남아요.",
        "삭제", { removeBack = false }, true) { model.removeBack(entry) }
    if (reclassify) Confirm("원문으로 다시 분류할까요?", "메모는 유지하고, 앞면·뒷면 인식 원문으로 각 항목을 다시 채웁니다.", "다시 분류",
        { reclassify = false }) { model.reclassifyFromOcr(entry) }
    if (copy) DestinationSheet(model, null, requestContacts, { copy = false }, includeBook = false) {
        if (it == SaveTarget.Editor) model.exportExisting(entry, it) else pending = it
    }
    pending?.let { target ->
        val destination = if (target is SaveTarget.Cloud) "${target.label} (${target.account})" else target.label
        Confirm("연락처에 추가할까요?", "$destination 위치에 ‘${f.displayName}’ 연락처를 새로 만듭니다.",
            "추가", { pending = null }) { model.exportExisting(entry, target) }
    }
    if (showTags) {
        val recent = remember(model.cards) { ContextTags.recentCustom(model.cards) }
        AlertDialog(
            onDismissRequest = { showTags = false },
            containerColor = Color.White,
            title = { Text("만남 맥락 태그", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            text = {
                ContextTagSection(
                    currentTags = entry.tags,
                    customPresets = model.customTagPresets,
                    recentCustom = recent,
                    onChange = { next ->
                        val cur = ContextTags.parse(entry.tags)
                        val updated = ContextTags.parse(next)
                        val removed = cur.filter { old -> updated.none { it.equals(old, ignoreCase = true) } }
                        val added = updated.filter { c -> cur.none { it.equals(c, ignoreCase = true) } }
                        when {
                            removed.isNotEmpty() -> removed.forEach { model.toggleTag(entry, it) }
                            added.isNotEmpty() -> model.addTag(entry, added.joinToString(","))
                        }
                    },
                    onAddCustomPreset = { model.addCustomTagPreset(it) },
                    onLimitReached = { model.notify("태그는 최대 ${ContextTags.MAX_TAGS}개까지 달 수 있어요.") },
                )
            },
            confirmButton = { TextButton({ showTags = false }) { Text("완료", fontWeight = FontWeight.Bold) } },
        )
    }
}

@Composable
private fun Info(label: String, value: String, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
        .padding(horizontal = 17.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, fontSize = 13.sp, color = Subtle)
            SelectionContainer { Text(value, fontSize = 16.sp, color = Ink, lineHeight = 23.sp) }
        }
        if (click != null) Icon(Icons.AutoMirrored.Rounded.OpenInNew, label + " 열기", tint = Teal,
            modifier = Modifier.padding(start = 12.dp).size(20.dp))
    }
}
