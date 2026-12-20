package kr.co.cardfolio.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kr.co.cardfolio.CardModel
import kr.co.cardfolio.core.Entry
import kr.co.cardfolio.core.displayName

val Paper = Color(0xFFF6F8F5)
val Ink = Color(0xFF142B28)
val Subtle = Color(0xFF546762)
val Teal = Color(0xFF006D5B)
val DarkTeal = Color(0xFF094D43)
val Mint = Color(0xFFDFF3EA)
val Lime = Color(0xFFC7F48D)
val Rule = Color(0xFFDFE6E1)
val Danger = Color(0xFFB53B39)
val Rounded = RoundedCornerShape(19.dp)
val ButtonShape = RoundedCornerShape(15.dp)

@Composable
fun CardTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Teal, onPrimary = Color.White, secondary = DarkTeal,
            secondaryContainer = Mint, onSecondaryContainer = DarkTeal,
            background = Paper, onBackground = Ink, surface = Color.White,
            surfaceContainerLowest = Color.White, surfaceContainer = Color.White,
            surfaceContainerHigh = Color.White, surfaceContainerLow = Paper,
            onSurface = Ink, onSurfaceVariant = Subtle, outline = Rule, outlineVariant = Rule,
            error = Danger, surfaceTint = Color.Transparent,
            inverseSurface = Ink, inverseOnSurface = Color.White
        ),
        content = content
    )
}

@Composable
fun PageHeading(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 22.dp, end = 12.dp, top = 14.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), fontSize = 30.sp, fontWeight = FontWeight.Bold,
            letterSpacing = (-1).sp, color = Ink)
        actions()
    }
}

@Composable
fun SmallBar(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "뒤로") }
        Text(title, Modifier.weight(1f).padding(start = 5.dp), color = Ink,
            fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
fun SolidAction(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier,
                enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick, modifier.heightIn(min = 55.dp), enabled = enabled, shape = ButtonShape,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp)
    ) {
        icon?.let { Icon(it, null, Modifier.size(22.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun LightAction(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier,
                onClick: () -> Unit) {
    OutlinedButton(
        onClick, modifier.heightIn(min = 54.dp), shape = ButtonShape,
        colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.White, contentColor = Ink),
        border = BorderStroke(1.dp, Rule),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp)
    ) {
        icon?.let { Icon(it, null, Modifier.size(21.dp), tint = Teal); Spacer(Modifier.width(8.dp)) }
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(Rounded).background(Color.White).border(1.dp, Rule, Rounded),
        content = content)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(top = 18.dp, bottom = 11.dp, start = 3.dp),
        fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp)
}

@Composable
fun RowAction(
    icon: ImageVector, title: String, subtitle: String? = null, tint: Color = Teal,
    onClick: (() -> Unit)? = null, end: @Composable (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(tint.copy(alpha = .09f)),
            contentAlignment = Alignment.Center) { Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp)) }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 13.sp, lineHeight = 19.sp, color = Subtle)
        }
        if (end != null) end() else if (onClick != null)
            Icon(Icons.Rounded.ChevronRight, null, tint = Subtle, modifier = Modifier.size(21.dp))
    }
}

@Composable
fun Confirm(title: String, message: String, action: String, close: () -> Unit,
            destructive: Boolean = false, proceed: () -> Unit) {
    AlertDialog(
        onDismissRequest = close, containerColor = Color.White, shape = Rounded,
        title = { Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold) },
        text = { Text(message, fontSize = 15.sp, lineHeight = 23.sp) },
        confirmButton = { TextButton(onClick = { close(); proceed() }) {
            Text(action, color = if (destructive) Danger else Teal, fontWeight = FontWeight.Bold)
        } },
        dismissButton = { TextButton(onClick = close) { Text("취소", color = Subtle) } }
    )
}

@Composable
fun rememberScan(model: CardModel, file: String?, max: Int): Bitmap? {
    val data by produceState<Bitmap?>(null, file, max) {
        value = null
        if (file != null) value = withContext(Dispatchers.IO) { model.store.loadPhoto(file, max) }
    }
    return data
}

@Composable
fun ScanPhoto(
    model: CardModel, entry: Entry, fresh: Bitmap? = null, freshBack: Bitmap? = null,
    small: Boolean = false, preferBack: Boolean = false
) {
    val hasFront = fresh != null || entry.image != null
    val hasBack = freshBack != null || entry.backImage != null
    var showBack by remember(entry.id, hasFront, hasBack, preferBack) {
        mutableStateOf((preferBack && hasBack) || (!hasFront && hasBack))
    }
    if (small) {
        val thumbFile = entry.image ?: entry.backImage
        val image = fresh ?: rememberScan(model, thumbFile, 220)
        Box(Modifier.width(83.dp).aspectRatio(1.62f).clip(RoundedCornerShape(9.dp))
            .background(Mint).border(1.dp, Ink.copy(.06f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center) {
            if (image == null) Text(entry.fields.displayName.take(1), fontWeight = FontWeight.Bold,
                fontSize = 21.sp, color = DarkTeal)
            else Image(image.asImageBitmap(), "명함 사진", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            if (hasBack) {
                Box(Modifier.align(Alignment.BottomEnd).padding(3.dp)
                    .background(Ink.copy(.72f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)) {
                    Text("앞·뒤", color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold, lineHeight = 10.sp)
                }
            }
        }
        return
    }
    if (!hasFront && !hasBack) return
    val activeFresh = if (showBack) freshBack else fresh
    val activeFile = if (showBack) entry.backImage else entry.image
    val image = activeFresh ?: rememberScan(model, activeFile, 1150)
    var enlarge by remember(activeFile, activeFresh) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        if (hasFront && hasBack) {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SideChip("앞면", !showBack, Modifier.weight(1f)) { showBack = false }
                SideChip("뒷면", showBack, Modifier.weight(1f)) { showBack = true }
            }
        }
        if (image != null) {
            Box(Modifier.fillMaxWidth().heightIn(max = 250.dp).aspectRatio(1.75f)
                .clip(Rounded).background(Color(0xFFE8EEEA)).clickable { enlarge = true }
                .border(1.dp, Rule, Rounded)) {
                Image(image.asImageBitmap(), if (showBack) "명함 뒷면 사진 확대" else "명함 사진 확대",
                    Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                if (hasBack) {
                    Text(if (showBack) "뒷면" else "앞면",
                        Modifier.align(Alignment.TopStart).padding(10.dp)
                            .background(Ink.copy(.65f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                Icon(Icons.Rounded.ZoomIn, null, Modifier.align(Alignment.BottomEnd).padding(10.dp)
                    .background(Ink.copy(.65f), CircleShape).padding(6.dp).size(21.dp), tint = Color.White)
            }
        }
    }
    if (enlarge && image != null) {
        val full = activeFresh ?: rememberScan(model, activeFile, 2400) ?: image
        Dialog(onDismissRequest = { enlarge = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            var scale by remember { mutableFloatStateOf(1f) }
            var pan by remember { mutableStateOf(Offset.Zero) }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Image(full.asImageBitmap(), "두 손가락으로 확대", Modifier.fillMaxSize()
                    .pointerInput(full) {
                        detectTransformGestures { _, shift, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 6f)
                            val dx = size.width * (scale - 1) / 2
                            val dy = size.height * (scale - 1) / 2
                            pan = Offset((pan.x + shift.x).coerceIn(-dx, dx), (pan.y + shift.y).coerceIn(-dy, dy))
                        }
                    }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = pan.x; translationY = pan.y },
                    contentScale = ContentScale.Fit)
                if (hasFront && hasBack) {
                    Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 22.dp)
                        .background(Ink.copy(.75f), CircleShape).padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton({ showBack = false; scale = 1f; pan = Offset.Zero }) {
                            Text("앞면", color = if (!showBack) Lime else Color.White, fontWeight = FontWeight.Bold)
                        }
                        TextButton({ showBack = true; scale = 1f; pan = Offset.Zero }) {
                            Text("뒷면", color = if (showBack) Lime else Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                IconButton({ enlarge = false }, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp)
                    .background(Ink.copy(.7f), CircleShape)) { Icon(Icons.Rounded.Close, "닫기", tint = Color.White) }
            }
        }
    }
}

@Composable
private fun SideChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick, modifier = modifier.heightIn(min = 38.dp),
        shape = RoundedCornerShape(11.dp),
        color = if (selected) Mint else Color.White,
        border = BorderStroke(1.dp, if (selected) Teal else Rule)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
            Text(label, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) Teal else Subtle)
        }
    }
}

/** A pair of overlapping cards inside the four scan marks. */
@Composable
fun CardArt(modifier: Modifier = Modifier, qr: Boolean = false) {
    Canvas(modifier.aspectRatio(1.38f).semantics { contentDescription = if (qr) "QR 명함" else "명함 스캔" }) {
        val scale = minOf(size.width / 300, size.height / 215)
        withTransform({
            translate((size.width - 300 * scale) / 2, (size.height - 215 * scale) / 2)
            scale(scale, scale, Offset.Zero)
        }) {
            fun shape(x: Float, y: Float, w: Float, h: Float, r: Float, color: Color) =
                drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(r, r))
            drawCircle(Color(0xFFE4F2E9), 96f, Offset(151f, 108f))
            rotate(-12f, Offset(136f, 91f)) {
                shape(48f, 36f, 178f, 112f, 14f, Color(0xFFAFE394))
                shape(63f, 54f, 60f, 6f, 3f, Color(0xFF579964))
            }
            rotate(6f, Offset(165f, 120f)) {
                shape(74f, 70f, 184f, 114f, 14f, Ink.copy(.08f))
                shape(74f, 62f, 184f, 114f, 14f, DarkTeal)
                drawCircle(Lime, 11f, Offset(105f, 95f))
                shape(96f, 127f, 55f, 8f, 4f, Color.White)
                shape(96f, 145f, 84f, 5f, 3f, Color.White.copy(.62f))
                if (qr) {
                    shape(187f, 92f, 54f, 54f, 6f, Color.White)
                    for (i in 0..6) for (j in 0..6) {
                        if (((i + j * 3) % 5 < 2 || (i == 0 && j < 3))) {
                            shape(193f + i * 6, 98f + j * 6, 6f, 6f, 0f, Ink)
                        }
                    }
                } else {
                    shape(201f, 86f, 34f, 5f, 2f, Color.White.copy(.7f))
                    shape(190f, 98f, 45f, 5f, 2f, Color.White.copy(.7f))
                }
            }
            for (dx in listOf(1f, -1f)) for (dy in listOf(1f, -1f)) {
                val x = if (dx == 1f) 21f else 279f
                val y = if (dy == 1f) 24f else 190f
                val path = Path().apply {
                    moveTo(x, y + dy * 21); lineTo(x, y + dy * 8)
                    quadraticTo(x, y, x + dx * 8, y); lineTo(x + dx * 21, y)
                }
                drawPath(path, Teal, style = Stroke(3.8f, cap = StrokeCap.Round))
            }
        }
    }
}
