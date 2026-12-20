package kr.co.cardfolio.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.co.cardfolio.CardModel
import kr.co.cardfolio.Page
import kr.co.cardfolio.core.*

@Composable
fun LibraryPage(
    model: CardModel, shoot: () -> Unit, pick: () -> Unit, manual: () -> Unit, contact: (String, Boolean) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        PageHeading("명함첩") {
            IconButton(onClick = { model.go(Page.MINE) }) {
                Icon(Icons.Rounded.QrCodeScanner, "내 명함 QR 보기", modifier = Modifier.size(25.dp))
            }
        }
        if (model.cards.isEmpty()) {
            EmptyBook(false, shoot, pick, manual)
        } else {
            val searchIndex = remember(model.cards) {
                model.cards.associate { it.id to EntrySearchIndex(it) }
            }
            val archivedCount = remember(model.cards) { model.cards.count { it.isArchived } }
            val usedTags = remember(model.cards, model.customTagPresets) {
                val freq = ContextTags.usedByFrequency(model.cards).toMap()
                val merged = LinkedHashMap<String, Pair<String, Int>>()
                for ((tag, count) in ContextTags.usedByFrequency(model.cards)) {
                    merged[tag.lowercase()] = tag to count
                }
                for (preset in model.customTagPresets) {
                    val key = preset.lowercase()
                    if (key !in merged) merged[key] = preset to (freq[preset] ?: 0)
                }
                merged.values.toList()
            }
            var showColorFilter by remember { mutableStateOf(model.selectedAccent != null || model.selectedZone != null) }
            var showAddTagDialog by remember { mutableStateOf(false) }
            val activeTag = model.selectedTag?.takeIf { sel -> usedTags.any { it.first.equals(sel, ignoreCase = true) } }
            val availableColors = remember(model.cards) {
                val present = model.cards.mapNotNull { AccentColor.fromId(it.accentBucket) }.toSet()
                if (present.isEmpty()) AccentColor.entries else AccentColor.entries.filter { it in present }
            }
            val cards = remember(
                model.cards, searchIndex, model.query, model.favoritesOnly,
                model.alphabetical, activeTag, model.selectedAccent, model.selectedZone, model.showArchived
            ) {
                val searching = model.query.isNotBlank()
                val all = model.cards.mapNotNull { entry ->
                    if (entry.isArchived && !model.showArchived && !searching) return@mapNotNull null
                    if (model.favoritesOnly && !entry.favorite) return@mapNotNull null
                    if (activeTag != null && !ContextTags.has(entry.tags, activeTag)) return@mapNotNull null
                    if (model.selectedAccent != null && AccentColor.fromId(entry.accentBucket) != model.selectedAccent) return@mapNotNull null
                    if (model.selectedZone != null && AccentZone.fromId(entry.accentZone) != model.selectedZone) return@mapNotNull null
                    val match = entry.searchMatch(model.query, searchIndex[entry.id] ?: EntrySearchIndex(entry))
                    if (match.matched) entry to match else null
                }
                if (model.alphabetical) all.sortedBy { it.first.fields.displayName.lowercase() } else all
            }
            val focus = LocalFocusManager.current
            OutlinedTextField(
                model.query, { model.query = it }, singleLine = true, shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Subtle) },
                placeholder = { Text("이름, 초성(ㄱㅁㅅ), 태그, 뒷면 품목, 번호", fontSize = 15.sp, color = Subtle) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (model.query.isNotBlank()) IconButton({ model.query = "" }) { Icon(Icons.Rounded.Close, "검색어 지우기") }
                        IconButton({ showColorFilter = !showColorFilter }) {
                            Icon(
                                Icons.Rounded.Palette,
                                "색상으로 찾기",
                                tint = if (showColorFilter || model.selectedAccent != null) Teal else Subtle,
                            )
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = Color.White, focusedContainerColor = Color.White,
                    unfocusedBorderColor = Rule
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 19.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("${cards.size}장", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = Ink)
                Spacer(Modifier.weight(1f))
                TextButton({ model.favoritesOnly = !model.favoritesOnly },
                    colors = ButtonDefaults.textButtonColors(contentColor = if (model.favoritesOnly) Teal else Subtle),
                    contentPadding = PaddingValues(horizontal = 9.dp)) {
                    Icon(if (model.favoritesOnly) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        null, Modifier.size(19.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("즐겨찾기", fontSize = 13.sp)
                }
                TextButton({ model.alphabetical = !model.alphabetical },
                    colors = ButtonDefaults.textButtonColors(contentColor = Subtle),
                    contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Rounded.SwapVert, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(if (model.alphabetical) "이름순" else "최신순", fontSize = 13.sp)
                }
            }
            if (showColorFilter) {
                Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    LazyRow(
                        Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item(key = "color:all") {
                            FilterChip(
                                selected = model.selectedAccent == null && model.selectedZone == null,
                                onClick = { model.selectedAccent = null; model.selectedZone = null },
                                label = { Text("전체 색", fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Mint, selectedLabelColor = DarkTeal),
                            )
                        }
                        items(availableColors, key = { "color:${it.id}" }) { color ->
                            val selected = model.selectedAccent == color
                            FilterChip(
                                selected = selected,
                                onClick = { model.selectedAccent = if (selected) null else color },
                                leadingIcon = {
                                    Box(
                                        Modifier.size(12.dp)
                                            .background(Color(0xFF000000.toInt() or color.swatchRgb), CircleShape)
                                            .border(0.5.dp, Color(0x33000000), CircleShape)
                                    )
                                },
                                label = { Text(color.label, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Mint, selectedLabelColor = DarkTeal),
                            )
                        }
                    }
                    LazyRow(
                        Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(AccentZone.entries, key = { "zone:${it.id}" }) { zone ->
                            val selected = model.selectedZone == zone
                            FilterChip(
                                selected = selected,
                                onClick = { model.selectedZone = if (selected) null else zone },
                                label = { Text(zone.label, fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Mint, selectedLabelColor = DarkTeal),
                            )
                        }
                    }
                }
            }
            LazyRow(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (usedTags.isNotEmpty()) {
                    item(key = "ctrl:all") {
                        FilterChip(
                            selected = activeTag == null,
                            onClick = { model.selectedTag = null },
                            label = { Text("전체", fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Mint, selectedLabelColor = DarkTeal),
                        )
                    }
                    items(usedTags, key = { "u:${it.first.lowercase()}" }) { (tag, count) ->
                        val selected = activeTag != null && activeTag.equals(tag, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { model.selectedTag = if (selected) null else tag },
                            label = { Text(if (count > 0) "#$tag ($count)" else "#$tag", fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Mint, selectedLabelColor = DarkTeal),
                        )
                    }
                }
                if (archivedCount > 0) {
                    item(key = "ctrl:archived") {
                        FilterChip(
                            selected = model.showArchived,
                            onClick = { model.showArchived = !model.showArchived },
                            label = { Text("이전 명함 ($archivedCount)", fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFFFEF3C7), selectedLabelColor = Color(0xFF92400E)),
                        )
                    }
                }
                item(key = "ctrl:add") {
                    AssistChip(
                        onClick = { showAddTagDialog = true },
                        leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(16.dp), tint = Teal) },
                        label = { Text("태그 추가", fontSize = 12.sp, color = Teal) },
                    )
                }
            }
            if (showAddTagDialog) {
                var newTag by remember { mutableStateOf("") }
                val saveNewTag = {
                    if (model.addCustomTagPreset(newTag)) {
                        model.notify("새 태그를 추가했어요. 명함 편집·상세에서 바로 고를 수 있어요.")
                    }
                    showAddTagDialog = false
                }
                AlertDialog(
                    onDismissRequest = { showAddTagDialog = false },
                    containerColor = Color.White,
                    title = { Text("새 태그 추가", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("자주 쓰는 태그를 추가해 두면 명함마다 한 번에 붙이고 찾을 수 있어요.", fontSize = 13.sp, color = Subtle)
                            OutlinedTextField(
                                value = newTag,
                                onValueChange = { if (it.length <= 80) newTag = it },
                                placeholder = { Text("예: 부산 전시회, VIP (쉼표 구분)", fontSize = 14.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { saveNewTag() }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(enabled = ContextTags.parse(newTag).isNotEmpty(), onClick = saveNewTag) {
                            Text("추가", fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton({ showAddTagDialog = false }) { Text("취소", color = Subtle) }
                    },
                )
            }
            if (cards.isEmpty()) {
                Column(Modifier.weight(1f).fillMaxWidth().padding(25.dp).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Rounded.SearchOff, null, tint = Subtle, modifier = Modifier.size(38.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        when {
                            model.query.isNotEmpty() -> "검색 결과가 없어요."
                            model.selectedAccent != null -> "‘${model.selectedAccent!!.label}’ 계열 명함이 없어요."
                            activeTag != null -> "‘#$activeTag’ 태그의 명함이 없어요."
                            else -> "즐겨찾기한 명함이 없어요."
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton({
                        model.query = ""
                        model.favoritesOnly = false
                        model.selectedTag = null
                        model.selectedAccent = null
                        model.selectedZone = null
                        model.showArchived = false
                    }) { Text("전체 명함 보기") }
                    Spacer(Modifier.height(60.dp))
                }
            } else LazyColumn(Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(cards, key = { it.first.id }) { (entry, match) ->
                    val info = entry.fields
                    val primary = info.phones.firstOrNull()
                    Row(Modifier.fillMaxWidth().clip(Rounded).background(Color.White)
                        .border(1.dp, Rule, Rounded).clickable { model.detail(entry) }
                        .padding(start = 14.dp, end = 8.dp, top = 16.dp, bottom = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ScanPhoto(model, entry, small = true)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (entry.accentRgb != null) {
                                    Box(
                                        Modifier.padding(end = 6.dp).size(9.dp)
                                            .background(Color(0xFF000000.toInt() or entry.accentRgb), CircleShape)
                                            .border(0.5.dp, Color(0x33000000), CircleShape)
                                    )
                                }
                                Text(info.displayName, Modifier.weight(1f, false), color = Ink, fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (entry.isArchived) {
                                    Text(
                                        "이전",
                                        color = Color(0xFF92400E),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(start = 5.dp)
                                            .background(Color(0xFFFEF3C7), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                                if (entry.favorite) Icon(Icons.Rounded.Star, "즐겨찾기한 명함",
                                    Modifier.padding(start = 4.dp).size(17.dp), tint = Color(0xFFDB9416))
                            }
                            val subtitle = listOf(info.company.takeIf { it != info.displayName }.orEmpty(), info.title)
                                .filter { it.isNotBlank() }.joinToString(" · ")
                            if (subtitle.isNotEmpty()) Text(subtitle, color = Subtle, fontSize = 13.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            val number = primary ?: info.email
                            if (number.isNotBlank() && number != info.displayName) {
                                Text(number, color = Teal, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                    overflow = TextOverflow.Ellipsis, maxLines = 1)
                            }
                            val cardTags = remember(entry.tags) { ContextTags.parse(entry.tags) }
                            if (cardTags.isNotEmpty() && match.source != MatchSource.TAG) {
                                Row(
                                    modifier = Modifier.padding(top = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    for (tag in cardTags.take(2)) {
                                        Text(
                                            "#$tag",
                                            color = DarkTeal,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.background(Mint, RoundedCornerShape(5.dp))
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        )
                                    }
                                    if (cardTags.size > 2) {
                                        Text("+${cardTags.size - 2}", color = Subtle, fontSize = 11.sp)
                                    }
                                }
                            }
                            if (match.matchedLine != null && match.source != MatchSource.FIELD) {
                                val badge = when (match.source) {
                                    MatchSource.TAG -> "태그"
                                    MatchSource.BACK_OCR -> "뒷면"
                                    MatchSource.FRONT_OCR -> "원문"
                                    MatchSource.MEMO -> "메모"
                                    MatchSource.FIELD -> ""
                                }
                                Row(
                                    modifier = Modifier.padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        badge,
                                        color = if (match.source == MatchSource.BACK_OCR || match.source == MatchSource.TAG) DarkTeal else Subtle,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .background(
                                                if (match.source == MatchSource.BACK_OCR || match.source == MatchSource.TAG) Mint else Color(0xFFF1F4F3),
                                                RoundedCornerShape(5.dp),
                                            )
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                    Text(
                                        match.matchedLine,
                                        color = Subtle,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (primary != null) {
                            IconButton(onClick = { contact(primary, false) }) {
                                Box(Modifier.background(Mint, CircleShape).padding(10.dp)) {
                                    Icon(Icons.Rounded.Call, "${info.displayName} 전화 걸기", Modifier.size(19.dp), tint = Teal)
                                }
                            }
                        } else Icon(Icons.Rounded.ChevronRight, null, tint = Subtle)
                    }
                }
            }
        }
    }
}

@Composable
fun EmptyBook(mine: Boolean, shoot: () -> Unit, pick: () -> Unit, manual: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CardArt(Modifier.widthIn(max = 263.dp).fillMaxWidth(), qr = mine)
        Spacer(Modifier.height(20.dp))
        Text(if (mine) "내 명함을 QR로 건네세요" else "첫 명함을 담아보세요",
            color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold,
            letterSpacing = (-.65).sp, textAlign = TextAlign.Center, lineHeight = 33.sp)
        Spacer(Modifier.height(10.dp))
        Text(if (mine) "한 번 등록하면 상대방이 QR을 스캔해\n내 연락처를 저장할 수 있어요."
            else "사진을 찍거나 불러오면 모서리를 맞추고\n이름과 연락처를 읽어 드려요.",
            fontSize = 15.sp, lineHeight = 23.sp, color = Subtle, textAlign = TextAlign.Center)
        Spacer(Modifier.height(34.dp))
        SolidAction(if (mine) "내 명함 촬영" else "명함 촬영", Icons.Rounded.PhotoCamera,
            Modifier.widthIn(max = 390.dp).fillMaxWidth(), onClick = shoot)
        Spacer(Modifier.height(11.dp))
        LightAction("사진 불러오기", Icons.Rounded.PhotoLibrary, Modifier.widthIn(max = 390.dp).fillMaxWidth(), pick)
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = manual, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.EditNote, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text("직접 입력", fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(12.dp))
    }
}
