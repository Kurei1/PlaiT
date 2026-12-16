package kurei.plait.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val calibratorHttp get() = kurei.plait.app.data.remote.PlaitNetwork.client

private suspend fun loadBitmapForCalibration(context: Context, uriStr: String): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val bytes: ByteArray? = when {
            uriStr.startsWith("http://") || uriStr.startsWith("https://") -> {
                val req = Request.Builder().url(uriStr).build()
                calibratorHttp.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.bytes() else null
                }
            }
            uriStr.startsWith("content://") -> {
                context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes() }
            }
            uriStr.startsWith("file://") -> {
                val path = Uri.parse(uriStr).path ?: return@runCatching null
                File(path).takeIf { it.exists() }?.readBytes()
            }
            else -> {
                File(uriStr).takeIf { it.exists() }?.readBytes()
            }
        }
        if (bytes == null || bytes.isEmpty()) return@runCatching null
        // Decode with reasonable max dimension so huge camera photos stay smooth
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        val maxDim = max(opts.outWidth, opts.outHeight)
        while (maxDim / sample > 2048) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }.getOrNull()
}

private suspend fun saveCroppedCover(
    context: Context,
    playlistId: String,
    source: Bitmap,
    cropSizePx: Float,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val imgW = source.width.toFloat()
        val imgH = source.height.toFloat()
        val srcSizeF = (cropSizePx / scale).coerceIn(1f, min(imgW, imgH))
        val centerX = (imgW / 2f) - (offsetX / scale)
        val centerY = (imgH / 2f) - (offsetY / scale)
        val left = (centerX - srcSizeF / 2f).roundToInt().coerceIn(0, (source.width - 1).coerceAtLeast(0))
        val top = (centerY - srcSizeF / 2f).roundToInt().coerceIn(0, (source.height - 1).coerceAtLeast(0))
        val side = srcSizeF.roundToInt().coerceIn(1, min(source.width - left, source.height - top))

        val cropped = Bitmap.createBitmap(source, left, top, side, side)
        val finalBmp = if (cropped.width > 720) {
            Bitmap.createScaledBitmap(cropped, 720, 720, true).also {
                if (it !== cropped) cropped.recycle()
            }
        } else cropped

        val dir = File(context.filesDir, "playlist_covers").apply { mkdirs() }
        val safeId = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val outFile = File(dir, "${safeId}_cal_${System.currentTimeMillis()}.jpg")
        outFile.outputStream().use { out ->
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        if (finalBmp !== source) finalBmp.recycle()
        outFile.toURI().toString()
    }.getOrNull()
}

/**
 * Interactive cover calibrator: displays the original photo with a centered square cover frame.
 * Supports drag/pan + pinch-to-zoom + Scale slider, strictly clamped so the crop rectangle
 * NEVER goes outside the image edges.
 */
@Composable
fun CoverCalibratorDialog(
    playlistId: String,
    sourceUri: String,
    onDismiss: () -> Unit,
    onApplied: (calibratedFileUri: String) -> Unit,
) {
    val ctx = LocalContext.current
    val appLang = LocalAppLanguage.current
    val scope = rememberCoroutineScope()

    var bitmap by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(sourceUri) { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(sourceUri) {
        loading = true
        bitmap = loadBitmapForCalibration(ctx, sourceUri)
        loading = false
    }

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    // zoomFactor = 1.0f means minimum allowed scale (image fills crop box exactly, no out-of-bounds edges)
    var zoomFactor by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    val cropRatio = 0.78f
    val cropSizePx = min(viewportSize.width, viewportSize.height) * cropRatio

    fun clampOffsets(bmp: Bitmap, zf: Float, ox: Float, oy: Float): Pair<Float, Float> {
        if (cropSizePx <= 0f) return 0f to 0f
        val minScale = max(cropSizePx / bmp.width.toFloat(), cropSizePx / bmp.height.toFloat())
        val scale = minScale * zf.coerceIn(1f, 4f)
        val maxOx = ((bmp.width * scale - cropSizePx) / 2f).coerceAtLeast(0f)
        val maxOy = ((bmp.height * scale - cropSizePx) / 2f).coerceAtLeast(0f)
        return ox.coerceIn(-maxOx, maxOx) to oy.coerceIn(-maxOy, maxOy)
    }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Crop, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text(
                            tr("Calibrate cover", "Ajuster la couverture", "ضبط الغلاف"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    IconButton(
                        onClick = {
                            zoomFactor = 1f
                            offsetX = 0f
                            offsetY = 0f
                        },
                        enabled = bitmap != null && !saving,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.Default.RestartAlt,
                            tr("Reset position", "Réinitialiser la position", "إعادة ضبط الموضع"),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Text(
                    tr(
                        "Drag to position and adjust scale. The frame always stays inside the image.",
                        "Faites glisser pour positionner et ajustez le zoom. Le cadre reste toujours dans l'image.",
                        "اسحب لتحديد الموضع واضبط التكبير. يبقى الإطار دائماً داخل حدود الصورة.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Interactive crop canvas
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF0A0A0F))
                        .clipToBounds()
                        .onSizeChanged { viewportSize = it }
                        .pointerInput(bitmap, cropSizePx) {
                            val bmp = bitmap ?: return@pointerInput
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextZoom = (zoomFactor * zoom).coerceIn(1f, 4f)
                                val (cx, cy) = clampOffsets(bmp, nextZoom, offsetX + pan.x, offsetY + pan.y)
                                zoomFactor = nextZoom
                                offsetX = cx
                                offsetY = cy
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = bitmap
                    if (loading) {
                        CircularProgressIndicator()
                    } else if (bmp == null) {
                        Text(
                            tr("Couldn't load image", "Impossible de charger l'image", "تعذّر تحميل الصورة"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (cropSizePx > 0f) {
                        val minScale = max(cropSizePx / bmp.width.toFloat(), cropSizePx / bmp.height.toFloat())
                        val activeScale = minScale * zoomFactor
                        val (clampedX, clampedY) = clampOffsets(bmp, zoomFactor, offsetX, offsetY)

                        val imgBmp = remember(bmp) { bmp.asImageBitmap() }
                        val density = androidx.compose.ui.platform.LocalDensity.current
                        val baseWdp = with(density) { (bmp.width * minScale).toDp() }
                        val baseHdp = with(density) { (bmp.height * minScale).toDp() }

                        Image(
                            bitmap = imgBmp,
                            contentDescription = tr("Cover image", "Image de couverture", "صورة الغلاف"),
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .requiredSize(baseWdp, baseHdp)
                                .graphicsLayer {
                                    scaleX = zoomFactor
                                    scaleY = zoomFactor
                                    translationX = clampedX
                                    translationY = clampedY
                                },
                        )

                        // Dimmed outer overlay + crisp square cover rectangle with corner guides
                        Canvas(Modifier.fillMaxSize()) {
                            val left = (size.width - cropSizePx) / 2f
                            val top = (size.height - cropSizePx) / 2f
                            val rect = Rect(left, top, left + cropSizePx, top + cropSizePx)
                            val hole = Path().apply { addRect(rect) }
                            clipPath(hole, clipOp = ClipOp.Difference) {
                                drawRect(Color.Black.copy(alpha = 0.62f))
                            }
                            // Rectangle border
                            drawRect(
                                color = Color.White.copy(alpha = 0.9f),
                                topLeft = Offset(left, top),
                                size = Size(cropSizePx, cropSizePx),
                                style = Stroke(width = 2.dp.toPx()),
                            )
                            // Rule-of-thirds subtle grid lines
                            val third = cropSizePx / 3f
                            val gridColor = Color.White.copy(alpha = 0.22f)
                            drawLine(gridColor, Offset(left + third, top), Offset(left + third, top + cropSizePx), 1.dp.toPx())
                            drawLine(gridColor, Offset(left + third * 2, top), Offset(left + third * 2, top + cropSizePx), 1.dp.toPx())
                            drawLine(gridColor, Offset(left, top + third), Offset(left + cropSizePx, top + third), 1.dp.toPx())
                            drawLine(gridColor, Offset(left, top + third * 2), Offset(left + cropSizePx, top + third * 2), 1.dp.toPx())
                        }
                    }
                }

                // Scale slider (zoom in/out, 1.0x = minimum edge-safe scale)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            tr("Scale", "Zoom", "التكبير"),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            String.format(Locale.US, "%.2f×", zoomFactor),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Slider(
                        value = zoomFactor,
                        onValueChange = { next ->
                            zoomFactor = next
                            bitmap?.let { bmp ->
                                val (cx, cy) = clampOffsets(bmp, next, offsetX, offsetY)
                                offsetX = cx
                                offsetY = cy
                            }
                        },
                        valueRange = 1f..4f,
                        enabled = bitmap != null && !saving,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !saving,
                        modifier = Modifier.weight(1f),
                    ) { Text(tr("Cancel", "Annuler", "إلغاء")) }
                    Button(
                        onClick = {
                            val bmp = bitmap ?: return@Button
                            if (cropSizePx <= 0f) return@Button
                            saving = true
                            val minScale = max(cropSizePx / bmp.width.toFloat(), cropSizePx / bmp.height.toFloat())
                            val activeScale = minScale * zoomFactor
                            val (cx, cy) = clampOffsets(bmp, zoomFactor, offsetX, offsetY)
                            scope.launch {
                                val saved = saveCroppedCover(ctx, playlistId, bmp, cropSizePx, activeScale, cx, cy)
                                saving = false
                                if (saved != null) {
                                    onApplied(saved)
                                } else {
                                    toast(
                                        ctx,
                                        trLang(
                                            appLang,
                                            "Couldn't save calibrated cover",
                                            "Impossible d'enregistrer la couverture ajustée",
                                            "تعذّر حفظ الغلاف بعد الضبط",
                                        ),
                                    )
                                }
                            }
                        },
                        enabled = bitmap != null && !saving,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (saving) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        } else {
                            Text(tr("Apply", "Appliquer", "تطبيق"), fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
