package kr.co.cardfolio.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.co.cardfolio.CardModel
import kr.co.cardfolio.scan.Corner
import kr.co.cardfolio.scan.Quad
import kotlin.math.roundToInt

private data class PhotoRect(val origin: Offset, val width: Float, val height: Float) {
    fun map(p: Corner) = Offset(origin.x + width * p.x, origin.y + height * p.y)
    companion object {
        fun fit(width: Float, height: Float, margin: Float, photo: Bitmap): PhotoRect {
            val ratio = minOf((width - 2 * margin) / photo.width, (height - 2 * margin) / photo.height)
                .coerceAtLeast(.001f)
            val w = photo.width * ratio
            val h = photo.height * ratio
            return PhotoRect(Offset((width - w) / 2, (height - h) / 2), w, h)
        }
    }
}

@Composable
fun CropPage(model: CardModel, back: () -> Unit) {
    val src = model.source ?: return
    Column(Modifier.fillMaxSize()) {
        SmallBar(if (model.isBackCapture) "뒷면 모서리 보정" else "모서리 보정", back) {
            IconButton(onClick = model::rotate) { Icon(Icons.AutoMirrored.Rounded.RotateRight, "오른쪽으로 90도 회전", tint = Teal) }
        }
        Text(if (model.autoCorners == null) "모서리가 선명하지 않아요. 네 점을 명함 끝에 맞춰 주세요."
            else "네 점을 끌어 명함 끝에 맞춰 주세요.",
            color = Subtle, fontSize = 14.sp, lineHeight = 20.sp,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 13.dp))
        CropCanvas(model, src, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(20.dp)).background(Color(0xFF142521)))
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)
            .horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ model.corners = model.autoCorners ?: Quad.full }, enabled = model.autoCorners != null) {
                Icon(Icons.Rounded.AutoFixHigh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(5.dp))
                Text("자동")
            }
            TextButton({ model.corners = Quad.full }) {
                Icon(Icons.Rounded.CropFree, null, Modifier.size(19.dp))
                Spacer(Modifier.width(5.dp))
                Text("전체")
            }
            FilterChip(selected = model.standardRatio, onClick = { model.standardRatio = !model.standardRatio },
                label = { Text("90 × 50 비율") },
                leadingIcon = if (model.standardRatio) {
                    { Icon(Icons.Rounded.Check, null, Modifier.size(17.dp)) }
                } else null)
        }
        val actionLabel = when {
            model.isBackCapture && model.backSavesImmediately -> "보정하고 뒷면 저장"
            model.isBackCapture -> "보정하고 뒷면 추가"
            else -> "보정하고 글자 읽기"
        }
        SolidAction(actionLabel, Icons.Rounded.DocumentScanner,
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 13.dp),
            enabled = model.corners.valid, onClick = model::scan)
    }
}

@Composable
private fun CropCanvas(model: CardModel, src: Bitmap, modifier: Modifier) {
    val image = remember(src) { src.asImageBitmap() }
    var active by remember(src) { mutableIntStateOf(-1) }
    Canvas(modifier.semantics { contentDescription = "명함 영역 조절" }.pointerInput(src) {
        val area = PhotoRect.fit(size.width.toFloat(), size.height.toFloat(), 21.dp.toPx(), src)
        detectDragGestures(
            onDragStart = { touch ->
                val corners = model.corners
                val near = (0..3).minBy { (area.map(corners[it]) - touch).getDistance() }
                active = if ((area.map(corners[near]) - touch).getDistance() < 56.dp.toPx()) near else -1
            },
            onDragCancel = { active = -1 },
            onDragEnd = { active = -1 }
        ) { change, delta ->
            if (active >= 0) {
                change.consume()
                val old = model.corners[active]
                model.corners = model.corners.move(active, old.x + delta.x / area.width, old.y + delta.y / area.height)
            }
        }
    }) {
        val area = PhotoRect.fit(size.width, size.height, 21.dp.toPx(), src)
        val pos = model.corners.points.map(area::map)
        drawImage(image, dstOffset = IntOffset(area.origin.x.roundToInt(), area.origin.y.roundToInt()),
            dstSize = IntSize(area.width.roundToInt().coerceAtLeast(1), area.height.roundToInt().coerceAtLeast(1)),
            filterQuality = FilterQuality.Medium)
        val outline = Path().apply {
            moveTo(pos[0].x, pos[0].y)
            for (p in pos.drop(1)) lineTo(p.x, p.y)
            close()
        }
        val shadow = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(Offset.Zero, size))
            addPath(outline)
        }
        drawPath(shadow, Color.Black.copy(.50f))
        for (i in 1..2) {
            val fraction = i / 3f
            drawLine(Teal.copy(alpha = .43f), lerp(pos[0], pos[1], fraction), lerp(pos[3], pos[2], fraction), 1.dp.toPx())
            drawLine(Teal.copy(alpha = .43f), lerp(pos[0], pos[3], fraction), lerp(pos[1], pos[2], fraction), 1.dp.toPx())
        }
        drawPath(outline, Ink.copy(.64f), style = Stroke(3.8.dp.toPx()))
        drawPath(outline, Lime, style = Stroke(2.2.dp.toPx()))
        pos.forEachIndexed { index, p ->
            drawCircle(Ink.copy(.65f), 13.dp.toPx(), p)
            drawCircle(if (index == active) Lime else Color.White, 11.dp.toPx(), p)
            drawCircle(Teal, 5.dp.toPx(), p)
        }
        if (active >= 0) {
            val corner = model.corners[active]
            val radius = minOf(53.dp.toPx(), size.minDimension * .22f)
            val center = Offset(if (corner.x < .5f) size.width - radius - 12.dp.toPx() else radius + 12.dp.toPx(),
                radius + 12.dp.toPx())
            val mask = Path().apply { addOval(Rect(center, radius)) }
            clipPath(mask) {
                drawCircle(Ink, radius, center)
                val zoom = 2.7f
                drawImage(image,
                    dstOffset = IntOffset((center.x - area.width * corner.x * zoom).roundToInt(),
                        (center.y - area.height * corner.y * zoom).roundToInt()),
                    dstSize = IntSize((area.width * zoom).roundToInt(), (area.height * zoom).roundToInt()))
                for (axis in listOf(Offset(1f, 0f), Offset(0f, 1f))) {
                    drawLine(Ink, center - axis * radius, center + axis * radius, 2.8.dp.toPx())
                    drawLine(Lime, center - axis * radius, center + axis * radius, 1.4.dp.toPx())
                }
            }
            drawCircle(Color.White, radius, center, style = Stroke(2.dp.toPx()))
        }
    }
}
