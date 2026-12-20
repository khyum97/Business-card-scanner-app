package kr.co.cardfolio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import kr.co.cardfolio.core.Entry
import kr.co.cardfolio.core.dialNumber
import kr.co.cardfolio.data.ContactBook
import kr.co.cardfolio.ui.*
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CardTheme { CardApp() } }
    }
}

private fun cameraFile(context: Context) = File(context.cacheDir, "camera/capture.jpg")
private fun cameraUri(context: Context): Uri {
    val photo = cameraFile(context)
    photo.parentFile?.mkdirs()
    photo.delete()
    return FileProvider.getUriForFile(context, "${context.packageName}.files", photo)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardApp(model: CardModel = viewModel()) {
    val context = LocalContext.current
    val notices = remember { Page.entries.associateWith { SnackbarHostState() } }
    val snackbar = notices.getValue(model.page)
    DisposableEffect(snackbar) {
        onDispose { snackbar.currentSnackbarData?.dismiss() }
    }
    var adding by rememberSaveable { mutableStateOf(false) }
    var addingBack by rememberSaveable { mutableStateOf(false) }
    var captureBack by rememberSaveable { mutableStateOf(false) }
    var backEntryId by rememberSaveable { mutableStateOf<Long?>(null) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var mine by rememberSaveable { mutableStateOf(false) }
    var captured by rememberSaveable { mutableStateOf<String?>(null) }
    var exportUri by rememberSaveable { mutableStateOf<String?>(null) }
    var importUri by rememberSaveable { mutableStateOf<String?>(null) }
    val handlePhoto: (Uri, () -> Unit) -> Unit = { uri, cleanUp ->
        if (captureBack) {
            val target = backEntryId?.let { id ->
                model.cards.firstOrNull { it.id == id } ?: model.selected?.takeIf { it.id == id }
            }
            captureBack = false
            backEntryId = null
            model.loadBackPhoto(uri, target, cleanUp)
        } else {
            model.loadPhoto(uri, mine, cleanUp)
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) handlePhoto(uri) {}
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = captured?.let(Uri::parse)
        if (ok && uri != null) handlePhoto(uri) { cameraFile(context).delete() }
        else {
            cameraFile(context).delete()
            captureBack = false
            backEntryId = null
        }
        captured = null
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        model.refreshAccounts(afterPermission = true)
    }
    val backupExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        exportUri = uri?.toString()
    }
    val backupImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importUri = uri?.toString()
    }
    val startExport: () -> Unit = {
        val stamp = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        try {
            backupExport.launch("cardfolio-backup-$stamp.cfbak")
        } catch (_: Exception) {
            model.notify("백업 파일을 저장할 앱을 찾지 못했어요.")
        }
    }
    val startImport: () -> Unit = {
        try {
            backupImport.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            model.notify("백업 파일을 열 앱을 찾지 못했어요.")
        }
    }
    val requestContacts = { permissions.launch(ContactBook.permissions) }
    val pick: (Boolean) -> Unit = {
        mine = it
        captureBack = false
        backEntryId = null
        adding = false
        try {
            photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            model.notify("사진을 선택할 앱을 찾지 못했어요.")
        }
    }
    val shoot: (Boolean) -> Unit = {
        mine = it
        captureBack = false
        backEntryId = null
        adding = false
        try {
            val uri = cameraUri(context)
            captured = uri.toString()
            camera.launch(uri)
        } catch (_: Exception) {
            captured = null
            model.notify("카메라를 열 수 없어요. 사진을 불러오거나 직접 입력해 주세요.")
        }
    }
    val openBackSheet: (Entry?) -> Unit = { entry ->
        backEntryId = entry?.id
        addingBack = true
    }
    val shootBack: () -> Unit = {
        captureBack = true
        addingBack = false
        try {
            val uri = cameraUri(context)
            captured = uri.toString()
            camera.launch(uri)
        } catch (_: Exception) {
            captured = null
            captureBack = false
            backEntryId = null
            model.notify("카메라를 열 수 없어요. 사진을 불러와 주세요.")
        }
    }
    val pickBack: () -> Unit = {
        captureBack = true
        addingBack = false
        try {
            photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            captureBack = false
            backEntryId = null
            model.notify("사진을 선택할 앱을 찾지 못했어요.")
        }
    }
    val manual: (Boolean) -> Unit = {
        adding = false
        model.edit(if (it) model.ownCard ?: Entry(mine = true) else Entry())
    }
    val launch: (Intent) -> Unit = { intent ->
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            model.notify("이 작업을 지원하는 앱을 찾지 못했어요.")
        }
    }
    val contact: (String, Boolean) -> Unit = { raw, sms ->
        val number = dialNumber(raw)
        if (number == null) model.notify("먼저 전화번호를 확인해 주세요.")
        else launch(
            Intent(if (sms) Intent.ACTION_SENDTO else Intent.ACTION_DIAL,
                Uri.fromParts(if (sms) "smsto" else "tel", number, null))
        )
    }
    val back: () -> Unit = {
        if (model.page == Page.EDIT && model.hasChanges) discard = true else model.back()
    }

    LifecycleResumeEffect(Unit) {
        model.refreshAccounts()
        onPauseOrDispose { }
    }
    LaunchedEffect(model) {
        model.effects.collect { effect ->
            when (effect) {
                is Effect.External -> launch(effect.intent)
                is Effect.Message -> {
                    val host = notices.getValue(effect.owner)
                    host.currentSnackbarData?.dismiss()
                    if (model.page == effect.owner) this.launch { host.showSnackbar(effect.text) }
                }
            }
        }
    }
    BackHandler(model.page != Page.BOOK && !adding && !addingBack, onBack = back)
    val main = model.page in listOf(Page.BOOK, Page.MINE, Page.SETTINGS)
    Scaffold(
        containerColor = Paper,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
        bottomBar = { if (main) Tabs(model) },
        snackbarHost = {
            val clearance = if (model.page == Page.EDIT) 124.dp else 0.dp
            SnackbarHost(snackbar, Modifier.imePadding().padding(bottom = clearance))
        },
        floatingActionButton = {
            if (model.page == Page.BOOK && model.cards.isNotEmpty() && !model.loadError) {
                ExtendedFloatingActionButton(
                    onClick = { adding = true },
                    containerColor = Teal, contentColor = Color.White, shape = ButtonShape
                ) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(12.dp))
                    Text("명함 추가", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()
            .then(if (main) Modifier else Modifier.navigationBarsPadding()),
            contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                when {
                    model.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    model.loadError -> Column(Modifier.padding(28.dp).align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("명함첩을 열지 못했어요.", fontSize = 18.sp)
                        Spacer(Modifier.height(12.dp))
                        SolidAction("다시 시도", Icons.Rounded.Refresh) { model.reload() }
                    }
                    model.page == Page.BOOK -> LibraryPage(model, { shoot(false) }, { pick(false) }, { manual(false) }, contact)
                    model.page == Page.MINE -> MinePage(model, { shoot(true) }, { pick(true) }, { manual(true) }, launch)
                    model.page == Page.SETTINGS -> SettingsPage(
                        model = model,
                        requestContacts = requestContacts,
                        launch = launch,
                        onStartExport = startExport,
                        onStartImport = startImport,
                        pendingExportUri = exportUri,
                        pendingImportUri = importUri,
                        onCancelExport = {
                            exportUri?.let { raw ->
                                runCatching { DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(raw)) }
                            }
                            exportUri = null
                        },
                        onConfirmExport = { pw ->
                            exportUri?.let { raw ->
                                exportUri = null
                                model.exportBackup(Uri.parse(raw), pw)
                            }
                        },
                        onCancelImport = { importUri = null },
                        onConfirmImport = { pw ->
                            importUri?.let { raw ->
                                importUri = null
                                model.prepareRestore(Uri.parse(raw), pw)
                            }
                        },
                    )
                    model.page == Page.CROP -> CropPage(model, back)
                    model.page == Page.EDIT -> EditPage(model, back, requestContacts, { openBackSheet(null) })
                    model.page == Page.DETAIL -> model.selected?.let {
                        DetailPage(model, it, back, requestContacts, contact, launch, { openBackSheet(it) })
                    }
                }
            }
        }
    }
    if (adding) {
        ModalBottomSheet(onDismissRequest = { adding = false }, containerColor = Color.White) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp)) {
                Text("명함 추가", Modifier.padding(start = 16.dp, bottom = 8.dp),
                    fontSize = 22.sp, fontWeight = FontWeight.Bold)
                RowAction(Icons.Rounded.PhotoCamera, "명함 촬영", "카메라로 찍어 바로 스캔", onClick = { shoot(false) })
                RowAction(Icons.Rounded.PhotoLibrary, "사진 불러오기", "저장해 둔 사진에서 글자 인식", onClick = { pick(false) })
                RowAction(Icons.Rounded.EditNote, "직접 입력", "사진 없이 새 명함 만들기", onClick = { manual(false) })
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    if (addingBack) {
        ModalBottomSheet(onDismissRequest = { addingBack = false; backEntryId = null }, containerColor = Color.White) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp)) {
                Text("뒷면 추가", Modifier.padding(start = 16.dp, bottom = 8.dp),
                    fontSize = 22.sp, fontWeight = FontWeight.Bold)
                RowAction(Icons.Rounded.PhotoCamera, "뒷면 촬영", "카메라로 뒷면 찍어 보정", onClick = shootBack)
                RowAction(Icons.Rounded.PhotoLibrary, "사진 불러오기", "저장해 둔 뒷면 사진 선택", onClick = pickBack)
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    if (discard) Confirm("작성을 그만둘까요?", "저장하지 않은 내용은 사라집니다.", "나가기",
        { discard = false }, true) { model.back() }
    model.busy?.let { message ->
        Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
            Row(Modifier.background(Color.White, Rounded).padding(23.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(25.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(16.dp))
                Text(message, fontSize = 15.sp, color = Ink)
            }
        }
    }
}

@Composable
private fun Tabs(model: CardModel) {
    val tabs = listOf(
        Triple(Page.BOOK, "명함첩", Icons.Rounded.Style),
        Triple(Page.MINE, "내 명함", Icons.Rounded.QrCode2),
        Triple(Page.SETTINGS, "설정", Icons.Rounded.Settings)
    )
    Column {
        HorizontalDivider(color = Rule)
        NavigationBar(containerColor = Color.White, tonalElevation = 0.dp) {
            for ((tab, name, icon) in tabs) {
                val selected = model.page == tab
                NavigationBarItem(
                    selected, onClick = { if (!selected) model.go(tab) },
                    icon = { Icon(icon, null, Modifier.size(24.dp)) },
                    label = { Text(name, fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Teal, selectedTextColor = Teal, indicatorColor = Mint,
                        unselectedIconColor = Subtle, unselectedTextColor = Subtle
                    )
                )
            }
        }
    }
}
