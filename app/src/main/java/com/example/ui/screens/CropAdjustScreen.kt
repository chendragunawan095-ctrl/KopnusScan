package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.scanner.DocumentEnhancer
import com.example.scanner.DocumentQuad
import com.example.scanner.DraftPage
import com.example.scanner.NormPoint
import com.example.ui.theme.OrangeVibrant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun CropAdjustScreen(
    page: DraftPage?,
    isBusy: Boolean,
    onQuadChange: (DocumentQuad) -> Unit,
    onAutoDetect: () -> Unit,
    onRotate: () -> Unit,
    onApply: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    var previewBitmap by remember(page?.originalPath) { mutableStateOf<Bitmap?>(null) }
    var workingQuad by remember(page?.id, page?.quad) {
        mutableStateOf(page?.quad ?: DocumentQuad.fullFrame())
    }
    var activeCorner by remember { mutableIntStateOf(-1) }

    LaunchedEffect(page?.originalPath) {
        val path = page?.originalPath ?: return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            DocumentEnhancer.loadOrientedBitmap(File(path), maxLongEdge = 1600)
        }
        previewBitmap = loaded
    }

    DisposableEffect(Unit) {
        onDispose {
            previewBitmap?.recycle()
            previewBitmap = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07111F)),
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("crop_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = Color.White,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.crop_screen_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                )
                Text(
                    text = stringResource(R.string.crop_screen_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }

        // Interactive Crop Canvas with Loupe Magnifier
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = previewBitmap
            if (bmp == null) {
                CircularProgressIndicator(color = OrangeVibrant)
            } else {
                val density = LocalDensity.current
                val boxW = with(density) { maxWidth.toPx() }
                val boxH = with(density) { maxHeight.toPx() }
                val scale = min(boxW / bmp.width.toFloat(), boxH / bmp.height.toFloat())
                val drawW = bmp.width * scale
                val drawH = bmp.height * scale
                val offsetX = (boxW - drawW) * 0.5f
                val offsetY = (boxH - drawH) * 0.5f
                val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                val touchRadius = with(density) { 42.dp.toPx() }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("crop_canvas")
                        .pointerInput(drawW, drawH, offsetX, offsetY) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    val pts = workingQuad.asList().map {
                                        Offset(offsetX + it.x * drawW, offsetY + it.y * drawH)
                                    }
                                    var best = -1
                                    var bestDist = touchRadius
                                    pts.forEachIndexed { idx, p ->
                                        val d = hypot(start.x - p.x, start.y - p.y)
                                        if (d < bestDist) {
                                            bestDist = d
                                            best = idx
                                        }
                                    }
                                    activeCorner = best
                                },
                                onDragEnd = {
                                    if (activeCorner >= 0) {
                                        onQuadChange(workingQuad)
                                    }
                                    activeCorner = -1
                                },
                                onDragCancel = {
                                    activeCorner = -1
                                },
                                onDrag = { change, _ ->
                                    if (activeCorner >= 0) {
                                        change.consume()
                                        val pos = change.position
                                        val nx = ((pos.x - offsetX) / drawW).coerceIn(0.01f, 0.99f)
                                        val ny = ((pos.y - offsetY) / drawH).coerceIn(0.01f, 0.99f)
                                        val np = NormPoint(nx, ny)
                                        val updated = when (activeCorner) {
                                            0 -> workingQuad.copy(topLeft = np)
                                            1 -> workingQuad.copy(topRight = np)
                                            2 -> workingQuad.copy(bottomRight = np)
                                            3 -> workingQuad.copy(bottomLeft = np)
                                            else -> workingQuad
                                        }
                                        if (updated.isReasonable()) {
                                            workingQuad = updated
                                        }
                                    }
                                },
                            )
                        },
                ) {
                    // Draw photo
                    drawImage(
                        image = imageBitmap,
                        dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt()),
                        dstSize = IntSize(drawW.roundToInt(), drawH.roundToInt()),
                    )

                    val tl = Offset(offsetX + workingQuad.topLeft.x * drawW, offsetY + workingQuad.topLeft.y * drawH)
                    val tr = Offset(offsetX + workingQuad.topRight.x * drawW, offsetY + workingQuad.topRight.y * drawH)
                    val br = Offset(offsetX + workingQuad.bottomRight.x * drawW, offsetY + workingQuad.bottomRight.y * drawH)
                    val bl = Offset(offsetX + workingQuad.bottomLeft.x * drawW, offsetY + workingQuad.bottomLeft.y * drawH)

                    val quadPath = Path().apply {
                        moveTo(tl.x, tl.y)
                        lineTo(tr.x, tr.y)
                        lineTo(br.x, br.y)
                        lineTo(bl.x, bl.y)
                        close()
                    }

                    // Dim outside region
                    val outsidePath = Path().apply {
                        addRect(Rect(offsetX, offsetY, offsetX + drawW, offsetY + drawH))
                        addPath(quadPath)
                        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                    }
                    drawPath(outsidePath, Color.Black.copy(alpha = 0.56f))

                    // Subtle inner grid lines inside selected quad
                    val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 10f))
                    val t1 = Offset(tl.x + (tr.x - tl.x) / 3f, tl.y + (tr.y - tl.y) / 3f)
                    val b1 = Offset(bl.x + (br.x - bl.x) / 3f, bl.y + (br.y - bl.y) / 3f)
                    val t2 = Offset(tl.x + 2f * (tr.x - tl.x) / 3f, tl.y + 2f * (tr.y - tl.y) / 3f)
                    val b2 = Offset(bl.x + 2f * (br.x - bl.x) / 3f, bl.y + 2f * (br.y - bl.y) / 3f)
                    drawLine(Color.White.copy(alpha = 0.3f), t1, b1, strokeWidth = 1.dp.toPx(), pathEffect = dash)
                    drawLine(Color.White.copy(alpha = 0.3f), t2, b2, strokeWidth = 1.dp.toPx(), pathEffect = dash)

                    // Quad border
                    drawPath(
                        quadPath,
                        color = OrangeVibrant,
                        style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )

                    // Corner handles
                    val handleR = 12.dp.toPx()
                    listOf(tl, tr, br, bl).forEachIndexed { idx, pt ->
                        val isActive = idx == activeCorner
                        val r = if (isActive) handleR * 1.25f else handleR
                        drawCircle(Color.Black.copy(alpha = 0.35f), radius = r + 3.dp.toPx(), center = pt)
                        drawCircle(Color.White, radius = r, center = pt)
                        drawCircle(OrangeVibrant, radius = r * 0.55f, center = pt)
                    }

                    // Magnifier Loupe when dragging a corner
                    if (activeCorner in 0..3) {
                        val ptNorm = workingQuad.asList()[activeCorner]
                        val ptScreen = Offset(offsetX + ptNorm.x * drawW, offsetY + ptNorm.y * drawH)
                        val loupeRadius = 46.dp.toPx()
                        val loupeCenter = Offset(
                            x = ptScreen.x.coerceIn(loupeRadius + 8f, size.width - loupeRadius - 8f),
                            y = if (ptScreen.y > loupeRadius * 2.4f) {
                                ptScreen.y - loupeRadius * 1.85f
                            } else {
                                ptScreen.y + loupeRadius * 1.85f
                            },
                        )
                        val loupePath = Path().apply {
                            addOval(
                                Rect(
                                    loupeCenter.x - loupeRadius,
                                    loupeCenter.y - loupeRadius,
                                    loupeCenter.x + loupeRadius,
                                    loupeCenter.y + loupeRadius,
                                ),
                            )
                        }
                        val zoom = 2.2f
                        val dstW = drawW * zoom
                        val dstH = drawH * zoom
                        val dstLeft = loupeCenter.x - ptNorm.x * dstW
                        val dstTop = loupeCenter.y - ptNorm.y * dstH

                        drawCircle(Color.Black.copy(alpha = 0.5f), radius = loupeRadius + 4.dp.toPx(), center = loupeCenter)
                        clipPath(loupePath) {
                            drawImage(
                                image = imageBitmap,
                                dstOffset = IntOffset(dstLeft.roundToInt(), dstTop.roundToInt()),
                                dstSize = IntSize(dstW.roundToInt(), dstH.roundToInt()),
                            )
                            val cross = 12.dp.toPx()
                            drawLine(
                                OrangeVibrant,
                                Offset(loupeCenter.x - cross, loupeCenter.y),
                                Offset(loupeCenter.x + cross, loupeCenter.y),
                                strokeWidth = 2.dp.toPx(),
                            )
                            drawLine(
                                OrangeVibrant,
                                Offset(loupeCenter.x, loupeCenter.y - cross),
                                Offset(loupeCenter.x, loupeCenter.y + cross),
                                strokeWidth = 2.dp.toPx(),
                            )
                        }
                        drawCircle(
                            OrangeVibrant,
                            radius = loupeRadius,
                            center = loupeCenter,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                    }
                }
            }
        }

        // Bottom Controls Bar
        Surface(
            color = Color(0xFF0E1C30),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    CropToolButton(
                        icon = Icons.Rounded.AutoFixHigh,
                        label = stringResource(R.string.action_auto_detect),
                        onClick = onAutoDetect,
                        tag = "crop_auto_detect_button",
                    )
                    CropToolButton(
                        icon = Icons.Rounded.SelectAll,
                        label = stringResource(R.string.action_select_all),
                        onClick = {
                            val full = DocumentQuad.fullFrame(inset = 0.015f)
                            workingQuad = full
                            onQuadChange(full)
                        },
                        tag = "crop_select_all_button",
                    )
                    CropToolButton(
                        icon = Icons.AutoMirrored.Rounded.RotateRight,
                        label = stringResource(R.string.action_rotate),
                        onClick = onRotate,
                        tag = "crop_rotate_button",
                    )
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        onQuadChange(workingQuad)
                        onApply()
                    },
                    enabled = !isBusy && page != null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OrangeVibrant,
                        contentColor = Color(0xFF2B1000),
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("crop_apply_button"),
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_apply),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun CropToolButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    tag: String,
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.testTag(tag),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.85f),
            )
        }
    }
}
