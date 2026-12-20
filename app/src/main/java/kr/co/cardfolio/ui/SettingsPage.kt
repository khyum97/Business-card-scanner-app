package kr.co.cardfolio.ui

import android.accounts.AccountManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.co.cardfolio.CardModel
import kr.co.cardfolio.PendingBackup
import kr.co.cardfolio.core.CardBackup
import kr.co.cardfolio.core.ContextTags
import kr.co.cardfolio.core.SaveTarget
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val SaveTarget.label: String get() = when (this) {
    SaveTarget.Book -> "명함첩에만 저장"
    SaveTarget.Phone -> "휴대폰 연락처"
    SaveTarget.Editor -> "연락처 앱에서 선택"
    is SaveTarget.Cloud -> if (type == "com.google") "Google 계정" else "삼성 계정"
}

val SaveTarget.summary: String get() = when (this) {
    SaveTarget.Book -> "이 앱에서만 관리"
    SaveTarget.Phone -> "기기의 연락처에 저장"
    SaveTarget.Editor -> "연락처 앱에서 계정 선택 후 저장"
    is SaveTarget.Cloud -> account
}

private val SaveTarget.symbol get() = when (this) {
    SaveTarget.Book -> Icons.Rounded.Style
    SaveTarget.Phone -> Icons.Rounded.PhoneAndroid
    SaveTarget.Editor -> Icons.Rounded.Contacts
    is SaveTarget.Cloud -> Icons.Rounded.AccountCircle
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DestinationSheet(
    model: CardModel, chosen: SaveTarget?, requestContacts: () -> Unit, close: () -> Unit,
    includeBook: Boolean = true, select: (SaveTarget) -> Unit
) {
    val places = model.destinations
    val more = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        model.refreshAccounts()
    }
    LaunchedEffect(Unit) { model.refreshAccounts() }
    ModalBottomSheet(onDismissRequest = close, containerColor = Color.White) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Text(if (includeBook) "저장 위치" else "연락처에 추가", Modifier.padding(start = 16.dp, bottom = 8.dp),
                fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(if (includeBook) "명함은 항상 앱에 남아요. 연락처에도 저장할지 선택하세요."
                else "전화번호와 메모를 포함한 명함 정보를 복사합니다.",
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 9.dp), fontSize = 14.sp, color = Subtle)
            val choices = buildList {
                if (includeBook) add(SaveTarget.Book)
                if (places.permitted && places.phoneAvailable) add(SaveTarget.Phone)
                addAll(places.accounts)
                add(SaveTarget.Editor)
            }
            for (place in choices) {
                RowAction(place.symbol, place.label, place.summary, onClick = { close(); select(place) }) {
                    if (place == chosen) Icon(Icons.Rounded.CheckCircle, "선택됨", tint = Teal)
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Rule)
            if (!places.permitted) {
                RowAction(Icons.Rounded.ManageAccounts, "휴대폰 · Google · 삼성 계정 연결",
                    "직접 저장하려면 연락처 접근을 허용해 주세요.", onClick = requestContacts)
            } else {
                RowAction(Icons.Rounded.ManageAccounts, "다른 계정 확인", "기기에서 계정을 선택해 접근 허용",
                    onClick = {
                        try {
                            more.launch(AccountManager.newChooseAccountIntent(null, null,
                                arrayOf("com.google", "com.osp.app.signin", "com.samsung.android.samsungaccount", "com.samsung.account"),
                                "명함을 저장할 연락처 계정", null, null, null))
                        } catch (_: Exception) {
                            model.notify("계정 선택을 열 수 없어요. 연락처 앱에서 선택해 주세요.")
                        }
                    })
                if (!places.phoneAvailable) Text("기기 기본 계정 설정 때문에 휴대폰에 직접 저장할 수 없어요.",
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = Subtle, fontSize = 13.sp)
            }
            Text("이 앱에서 사용할 수 있는 Google · 삼성 계정만 표시돼요. 목록에 없는 계정은 연락처 앱에서 확인하세요.",
                Modifier.padding(16.dp), fontSize = 13.sp, color = Subtle, lineHeight = 19.sp)
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
fun SettingsPage(
    model: CardModel,
    requestContacts: () -> Unit,
    launch: (Intent) -> Unit,
    onStartExport: () -> Unit = {},
    onStartImport: () -> Unit = {},
    pendingExportUri: String? = null,
    pendingImportUri: String? = null,
    onCancelExport: () -> Unit = {},
    onConfirmExport: (CharArray) -> Unit = {},
    onCancelImport: () -> Unit = {},
    onConfirmImport: (CharArray) -> Unit = {},
) {
    var show by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val settings = { launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeading("설정")
        Column(Modifier.fillMaxWidth().padding(horizontal = 19.dp)) {
            SectionTitle("연락처")
            Panel {
                RowAction(Icons.Rounded.FolderOpen, "기본 저장 위치",
                    listOfNotNull(model.defaultTarget.label, (model.defaultTarget as? SaveTarget.Cloud)?.account)
                        .joinToString(" · "), onClick = { show = true })
                HorizontalDivider(Modifier.padding(start = 70.dp))
                RowAction(Icons.Rounded.AdminPanelSettings, "연락처 권한",
                    if (model.destinations.permitted) "허용됨 · 휴대폰 설정에서 변경" else "허용 안 함 · 휴대폰 설정에서 변경",
                    onClick = settings)
            }
            Text("기본값은 새로 등록하는 명함에 적용돼요. 저장할 때마다 위치를 바꿀 수 있어요.",
                Modifier.padding(6.dp, 13.dp), color = Subtle, lineHeight = 20.sp, fontSize = 14.sp)
            SectionTitle("항목 분류")
            Panel {
                val available = model.aiModelAvailable
                val statusText = when {
                    !available -> "내장 모델 없음 · 규칙 모드로 동작"
                    model.aiAssistEnabled -> "사용 중 · 애매한 항목만 오프라인 AI(e5-small)로 보완"
                    else -> "꺼짐 · 규칙 기반 분류만 사용"
                }
                RowAction(Icons.Rounded.AutoAwesome, "AI 항목 보조 분류", statusText,
                    onClick = if (available) { { model.setAiAssist(!model.aiAssistEnabled) } } else null) {
                    Switch(
                        checked = available && model.aiAssistEnabled,
                        enabled = available,
                        onCheckedChange = { model.setAiAssist(it) },
                    )
                }
            }
            Text("전화번호 · 이메일 · URL · 팩스는 규칙으로 먼저 처리하고, 이름 · 회사 · 부서 · 직함처럼 애매한 문구만 기기 안에서 AI가 보조 분류해요.",
                Modifier.padding(6.dp, 13.dp), color = Subtle, lineHeight = 20.sp, fontSize = 14.sp)
            SectionTitle("만남 태그 관리")
            Panel {
                var tagInput by remember { mutableStateOf("") }
                val submitPreset = {
                    if (model.addCustomTagPreset(tagInput)) tagInput = ""
                }
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (tag in ContextTags.PRESETS) {
                            SuggestionChip(onClick = {}, enabled = false, label = { Text(tag, fontSize = 12.sp) })
                        }
                    }
                    if (model.customTagPresets.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (tag in model.customTagPresets) {
                                InputChip(
                                    selected = true,
                                    onClick = { model.removeCustomTagPreset(tag) },
                                    label = { Text(tag, fontSize = 12.sp) },
                                    trailingIcon = { Icon(Icons.Rounded.Close, "$tag 삭제", Modifier.size(15.dp)) },
                                    colors = InputChipDefaults.inputChipColors(
                                        selectedContainerColor = Mint,
                                        selectedLabelColor = DarkTeal,
                                        selectedTrailingIconColor = DarkTeal,
                                    ),
                                )
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = tagInput,
                            onValueChange = { if (it.length <= 80) tagInput = it },
                            placeholder = { Text("새 태그 추가 (쉼표 구분 가능)", fontSize = 13.sp, color = Subtle) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitPreset() }),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            enabled = ContextTags.parse(tagInput).isNotEmpty(),
                            onClick = submitPreset,
                        ) { Text("추가", fontWeight = FontWeight.Bold) }
                    }
                }
            }
            Text("추가한 태그는 명함 등록·상세 화면과 목록 필터에서 바로 쓸 수 있어요. (최대 ${ContextTags.MAX_PRESETS}개)",
                Modifier.padding(6.dp, 13.dp), color = Subtle, lineHeight = 20.sp, fontSize = 14.sp)
            SectionTitle("백업과 복원")
            Panel {
                RowAction(Icons.Rounded.EnhancedEncryption, "암호화 백업 파일 만들기",
                    "명함 · 사진 · 태그 · 메모를 비밀번호로 잠가 파일(.cfbak)로 저장",
                    onClick = onStartExport)
                HorizontalDivider(Modifier.padding(start = 70.dp))
                RowAction(Icons.Rounded.Restore, "백업 파일에서 복원",
                    "기존 명함을 지우지 않고 새 명함만 안전하게 병합",
                    onClick = onStartImport)
            }
            Text("이 앱은 인터넷 권한이 없으며 외부로 자동 전송하지 않아요. 다만 저장 위치로 클라우드 드라이브를 직접 고르면 암호화된 파일(.cfbak)이 그곳에 저장되며, 비밀번호를 잊으면 복원할 수 없어요.",
                Modifier.padding(6.dp, 13.dp), color = Subtle, lineHeight = 20.sp, fontSize = 14.sp)
            SectionTitle("정보와 공유")
            Panel {
                RowAction(Icons.Rounded.Lock, "기기 안에서 글자 인식",
                    "명함 사진과 인식 결과는 앱 내부에 보관해요. 앱을 삭제하면 명함첩도 삭제됩니다.")
                HorizontalDivider(Modifier.padding(start = 70.dp))
                RowAction(Icons.Rounded.CloudDone, "계정 동기화",
                    "계정에 저장한 연락처는 휴대폰의 동기화 설정을 따라요. 앱에서 명함을 지워도 연락처는 남아요.")
                HorizontalDivider(Modifier.padding(start = 70.dp))
                RowAction(Icons.Rounded.QrCode2, "QR 공유 범위",
                    "내 명함의 연락처와 회사 정보를 공유해요. 메모와 사진, 태그, 인식 원문은 포함하지 않아요.")
            }
            Text("명함첩  1.2.0", Modifier.align(Alignment.CenterHorizontally).padding(vertical = 26.dp),
                color = Subtle, fontSize = 13.sp)
        }
    }
    if (show) DestinationSheet(model, model.defaultTarget, requestContacts, { show = false }) {
        model.setDefault(it)
    }
    if (pendingExportUri != null) {
        BackupPasswordDialog(
            title = "암호화 백업 비밀번호 설정",
            subtitle = "백업 파일을 복원할 때 꼭 필요한 비밀번호예요. 잊어버리면 복구할 수 없어요.",
            confirmLabel = "암호화 저장",
            requireConfirm = true,
            onDismiss = onCancelExport,
            onConfirm = onConfirmExport,
        )
    }
    if (pendingImportUri != null) {
        BackupPasswordDialog(
            title = "백업 파일 비밀번호 입력",
            subtitle = "백업을 만들 때 설정한 비밀번호를 입력해 주세요.",
            confirmLabel = "파일 열기",
            requireConfirm = false,
            onDismiss = onCancelImport,
            onConfirm = onConfirmImport,
        )
    }
    model.pendingBackup?.let { pending ->
        RestorePreviewDialog(
            pending = pending,
            hasExistingOwnCard = model.ownCard != null,
            onDismiss = { model.cancelPendingBackup() },
            onRestore = { overwriteOwn, restorePrefs -> model.confirmRestore(overwriteOwn, restorePrefs) },
        )
    }
}

@Composable
private fun BackupPasswordDialog(
    title: String,
    subtitle: String,
    confirmLabel: String,
    requireConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (CharArray) -> Unit,
) {
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val minLen = if (requireConfirm) CardBackup.MIN_PASSWORD_LENGTH else 1
    val tooShort = pw.length < minLen
    val mismatch = requireConfirm && pw2.isNotEmpty() && pw != pw2
    val ready = !tooShort && (!requireConfirm || pw == pw2)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        title = { Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(subtitle, color = Subtle, fontSize = 14.sp, lineHeight = 20.sp)
                OutlinedTextField(
                    value = pw,
                    onValueChange = { if (it.length <= 128) pw = it },
                    label = { Text(if (requireConfirm) "비밀번호 (${CardBackup.MIN_PASSWORD_LENGTH}자 이상)" else "비밀번호") },
                    singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton({ visible = !visible }) {
                            Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "비밀번호 표시 전환")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (requireConfirm) {
                    OutlinedTextField(
                        value = pw2,
                        onValueChange = { if (it.length <= 128) pw2 = it },
                        label = { Text("비밀번호 확인") },
                        singleLine = true,
                        isError = mismatch,
                        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        supportingText = if (mismatch) { { Text("비밀번호가 서로 달라요.") } } else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ready,
                onClick = {
                    val chars = pw.toCharArray()
                    pw = ""
                    pw2 = ""
                    onConfirm(chars)
                }
            ) { Text(confirmLabel, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = {
                pw = ""
                pw2 = ""
                onDismiss()
            }) { Text("취소", color = Subtle) }
        },
    )
}

@Composable
private fun RestorePreviewDialog(
    pending: PendingBackup,
    hasExistingOwnCard: Boolean,
    onDismiss: () -> Unit,
    onRestore: (overwriteOwn: Boolean, restorePrefs: Boolean) -> Unit,
) {
    val s = pending.summary
    var overwriteOwn by remember(pending) { mutableStateOf(s.hasOwnCard && !hasExistingOwnCard) }
    var restorePrefs by remember(pending) { mutableStateOf(false) }
    val date = remember(s.exportedAt) {
        if (s.exportedAt > 0L) {
            Instant.ofEpochMilli(s.exportedAt).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy. M. d. HH:mm"))
        } else "알 수 없음"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        title = { Text("백업 복원 확인", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("백업 일시: $date" + if (s.appVersion.isNotBlank()) " (v${s.appVersion})" else "", fontSize = 13.sp, color = Subtle)
                Text("총 명함 ${s.cardCount}장 · 사진 ${s.photoCount}장", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text("새로 추가: ${s.newCount}장 · 중복 건너뜀: ${s.duplicateCount}장", fontSize = 14.sp, color = Teal)
                Text("기존 명함은 유지되며, 연락처 연결 정보는 기기별로 달라 복원하지 않아요.", fontSize = 13.sp, color = Subtle, lineHeight = 19.sp)
                if (s.hasOwnCard) {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = overwriteOwn, onCheckedChange = { overwriteOwn = it })
                        Text(
                            if (hasExistingOwnCard) "내 명함도 백업 내용으로 덮어쓰기" else "내 명함도 함께 복원",
                            fontSize = 14.sp, color = Ink,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = restorePrefs, onCheckedChange = { restorePrefs = it })
                    Text("앱 설정(기본 저장·AI·공개 범위) 함께 복원", fontSize = 14.sp, color = Ink)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRestore(overwriteOwn, restorePrefs) }) {
                Text("복원하기", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소", color = Subtle) }
        },
    )
}
