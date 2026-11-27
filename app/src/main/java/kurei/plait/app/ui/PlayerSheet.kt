package kurei.plait.app.ui

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.net.toUri
import androidx.media3.common.Player
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kurei.plait.app.data.AppLanguage
import kurei.plait.app.data.local.TrackEntity
import kurei.plait.app.data.local.TrackKeyframeEntity
import kurei.plait.app.data.remote.SourceIds
import kurei.plait.app.data.remote.ThumbCache
import kurei.plait.app.domain.command.TracklistExporter
import kurei.plait.app.player.AudioWaveMonitor
import kurei.plait.app.player.KeyframeController
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private val StartColor = Color(0xFF4ADE80)
private val StopColor = Color(0xFFFF6B6B)
private val SpeedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

private fun formatSpeed(speed: Float): String = when {
    abs(speed - 0.5f) < 0.02f -> "0.5×"
    abs(speed - 0.75f) < 0.02f -> "0.75×"
    abs(speed - 1.0f) < 0.02f -> "1.0×"
    abs(speed - 1.25f) < 0.02f -> "1.25×"
    abs(speed - 1.5f) < 0.02f -> "1.5×"
    abs(speed - 2.0f) < 0.02f -> "2.0×"
    else -> "${"%.2f".format(Locale.US, speed).trimEnd('0').trimEnd('.')}×"
}

/** Editable copy of a track's keyframes. Null positions = keyframe not set. */
data class KfDraft(
    val startMs: Long? = null,
    val startFade: Boolean = false,
    val startFadeMs: Long = 3000,
    val startDb: Int = -60,
    val stopMs: Long? = null,
    val stopFade: Boolean = false,
    val stopFadeMs: Long = 3000,
)

private fun TrackKeyframeEntity?.toDraft() = if (this == null) KfDraft() else KfDraft(
    startMs, startFadeEnabled, startFadeMs, startDb, stopMs, stopFadeEnabled, stopFadeMs,
)

private fun KfDraft.toEntity(trackId: Long): TrackKeyframeEntity? =
    if (startMs == null && stopMs == null) null
    else TrackKeyframeEntity(trackId, startMs, startFade, startFadeMs, startDb.coerceAtMost(0), stopMs, stopFade, stopFadeMs)

// ───────────── Aurora ambient color palette ─────────────

@Immutable
internal data class AuroraPalette(
    val c1: Color,
    val c2: Color,
    val c3: Color,
    val bgTop: Color,
    val bgMid: Color,
    val bgBot: Color,
)

private val NebulaVioletPalette = AuroraPalette(
    c1 = Color(0xFF7C3AED),
    c2 = Color(0xFFB692FF),
    c3 = Color(0xFFE4D4FF),
    bgTop = Color(0xFF120E24),
    bgMid = Color(0xFF0C0A19),
    bgBot = Color(0xFF0A0816),
)

private fun paletteFromHue(hue: Float): AuroraPalette {
    val h = ((hue % 360f) + 360f) % 360f
    return AuroraPalette(
        c1 = Color.hsv(h, 0.82f, 0.84f),
        c2 = Color.hsv(h, 0.66f, 0.98f),
        c3 = Color.hsv(h, 0.24f, 1.00f),
        bgTop = Color.hsv(h, 0.62f, 0.14f),
        bgMid = Color.hsv(h, 0.56f, 0.085f),
        bgBot = Color.hsv(h, 0.52f, 0.06f),
    )
}

private val AuroraPaletteCache = java.util.concurrent.ConcurrentHashMap<String, AuroraPalette>()

@Composable
internal fun rememberAuroraPalette(artworkUri: Any?, ambientMode: Boolean): AuroraPalette {
    val ctx = LocalContext.current
    val cacheKey = artworkUri?.toString()?.takeIf { it.isNotBlank() }

    // Synchronously seed from in-memory cache on composition entry so returning from Settings
    // or expanding/shrinking the player NEVER flashes default Nebula Violet for the same track.
    var extracted by remember {
        mutableStateOf(
            if (ambientMode && cacheKey != null) AuroraPaletteCache[cacheKey] else null
        )
    }

    LaunchedEffect(cacheKey, ambientMode) {
        if (!ambientMode || artworkUri == null || cacheKey == null) {
            extracted = null
            return@LaunchedEffect
        }
        AuroraPaletteCache[cacheKey]?.let { cached ->
            extracted = cached
            return@LaunchedEffect
        }
        val target = withContext(Dispatchers.Default) {
            runCatching {
                val resolved = ThumbCache.resolve(ctx, artworkUri)
                val req = ImageRequest.Builder(ctx)
                    .data(resolved)
                    .size(48, 48)
                    .allowHardware(false)
                    .build()
                val res = SingletonImageLoader.get(ctx).execute(req)
                val bmp = res.image?.toBitmap() ?: return@runCatching null
                val hsv = FloatArray(3)
                var bestScore = 0f
                var bestHue = 265f
                val w = bmp.width
                val h = bmp.height
                val stepX = (w / 16).coerceAtLeast(1)
                val stepY = (h / 16).coerceAtLeast(1)
                val hueBins = FloatArray(36)
                var x = 0
                while (x < w) {
                    var y = 0
                    while (y < h) {
                        val px = bmp.getPixel(x, y)
                        android.graphics.Color.colorToHSV(px, hsv)
                        val sat = hsv[1]
                        val v = hsv[2]
                        if (sat > 0.22f && v > 0.18f && v < 0.98f) {
                            val weight = sat * sat * (0.4f + 0.6f * v)
                            val bin = ((hsv[0] / 10f).toInt()).coerceIn(0, 35)
                            hueBins[bin] += weight
                        }
                        y += stepY
                    }
                    x += stepX
                }
                for (i in 0 until 36) {
                    if (hueBins[i] > bestScore) {
                        bestScore = hueBins[i]
                        bestHue = i * 10f + 5f
                    }
                }
                if (bestScore > 0.5f) paletteFromHue(bestHue) else NebulaVioletPalette
            }.getOrNull()
        }
        if (target != null) {
            AuroraPaletteCache[cacheKey] = target
        }
        extracted = target
    }

    val target = if (ambientMode) extracted ?: NebulaVioletPalette else NebulaVioletPalette
    val anim = tween<Color>(550)
    val c1 by animateColorAsState(target.c1, anim, label = "auroraC1")
    val c2 by animateColorAsState(target.c2, anim, label = "auroraC2")
    val c3 by animateColorAsState(target.c3, anim, label = "auroraC3")
    val bgTop by animateColorAsState(target.bgTop, anim, label = "auroraTop")
    val bgMid by animateColorAsState(target.bgMid, anim, label = "auroraMid")
    val bgBot by animateColorAsState(target.bgBot, anim, label = "auroraBot")
    return AuroraPalette(c1, c2, c3, bgTop, bgMid, bgBot)
}

// ───────────── Smooth tickless seek bar with keyframe dots ─────────────

@Composable
private fun AuroraSeekBar(
    state: PlayerUiState,
    startMs: Long?,
    stopMs: Long?,
    palette: AuroraPalette,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = state.durationMs.coerceAtLeast(1L)
    val livePosMs = remember { mutableLongStateOf(state.positionMs) }

    // Sync immediately on seek / track change / pause
    LaunchedEffect(state.positionMs, state.item?.mediaId) {
        if (dragging == null) livePosMs.longValue = state.positionMs
    }

    // Continuous VSync glide while playing — zero 500ms tik-tok jumps, draw-phase only
    LaunchedEffect(state.isPlaying, state.player, state.item?.mediaId) {
        if (!state.isPlaying) {
            livePosMs.longValue = state.player.currentPosition.coerceAtLeast(0L)
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos {
                if (dragging == null) {
                    livePosMs.longValue = state.player.currentPosition.coerceAtLeast(0L)
                }
            }
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp)
                    .pointerInput(dur) {
                        detectTapGestures { offset ->
                            val inset = 7.dp.toPx()
                            val w = (size.width - inset * 2).coerceAtLeast(1f)
                            val frac = ((offset.x - inset) / w).coerceIn(0f, 1f)
                            val targetMs = (frac * dur).toLong()
                            livePosMs.longValue = targetMs
                            state.player.seekTo(targetMs)
                        }
                    }
                    .pointerInput(dur) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val inset = 7.dp.toPx()
                                val w = (size.width - inset * 2).coerceAtLeast(1f)
                                dragging = ((offset.x - inset) / w).coerceIn(0f, 1f)
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val inset = 7.dp.toPx()
                                val w = (size.width - inset * 2).coerceAtLeast(1f)
                                dragging = ((change.position.x - inset) / w).coerceIn(0f, 1f)
                            },
                            onDragEnd = {
                                dragging?.let {
                                    val targetMs = (it * dur).toLong()
                                    livePosMs.longValue = targetMs
                                    state.player.seekTo(targetMs)
                                }
                                dragging = null
                            },
                            onDragCancel = { dragging = null },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val fraction = dragging ?: (livePosMs.longValue.toFloat() / dur).coerceIn(0f, 1f)
                    val inset = 7.dp.toPx()
                    val cy = size.height / 2f
                    val trackW = (size.width - inset * 2).coerceAtLeast(1f)
                    val trackH = 5.dp.toPx()
                    val corner = CornerRadius(trackH / 2f, trackH / 2f)

                    // Inactive track
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.14f),
                        topLeft = Offset(inset, cy - trackH / 2f),
                        size = Size(trackW, trackH),
                        cornerRadius = corner,
                    )

                    // Active gradient fill + soft glow
                    val fillW = (trackW * fraction).coerceAtLeast(0f)
                    if (fillW > 0f) {
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(palette.c1.copy(alpha = 0.45f), palette.c2.copy(alpha = 0.55f)),
                                startX = inset,
                                endX = inset + fillW,
                            ),
                            topLeft = Offset(inset, cy - trackH * 1.1f),
                            size = Size(fillW, trackH * 2.2f),
                            cornerRadius = CornerRadius(trackH, trackH),
                        )
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(palette.c1, palette.c2),
                                startX = inset,
                                endX = inset + fillW,
                            ),
                            topLeft = Offset(inset, cy - trackH / 2f),
                            size = Size(fillW, trackH),
                            cornerRadius = corner,
                        )
                    }

                    // 4-pointed Gemini sparkle/star keyframe markers
                    fun drawSparkleStar(cx: Float, cyPos: Float, r: Float, fillColor: Color) {
                        val p = Path().apply {
                            moveTo(cx, cyPos - r)
                            quadraticTo(cx, cyPos, cx + r, cyPos)
                            quadraticTo(cx, cyPos, cx, cyPos + r)
                            quadraticTo(cx, cyPos, cx - r, cyPos)
                            quadraticTo(cx, cyPos, cx, cyPos - r)
                            close()
                        }
                        drawPath(p, fillColor)
                    }
                    fun kfStar(ms: Long?, color: Color) {
                        if (ms == null || state.durationMs <= 0L) return
                        val x = inset + trackW * (ms.toFloat() / dur).coerceIn(0f, 1f)
                        drawSparkleStar(x, cy, 8.5.dp.toPx(), Color.Black.copy(alpha = 0.70f))
                        drawSparkleStar(x, cy, 6.8.dp.toPx(), color)
                    }
                    kfStar(startMs, StartColor)
                    kfStar(stopMs, StopColor)

                    // Glowing circular thumb
                    val thumbX = inset + fillW
                    val thumbR = if (dragging != null) 8.dp.toPx() else 7.dp.toPx()
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(palette.c2.copy(alpha = 0.75f), Color.Transparent),
                            center = Offset(thumbX, cy),
                            radius = thumbR * 2.4f,
                        ),
                        radius = thumbR * 2.4f,
                        center = Offset(thumbX, cy),
                    )
                    drawCircle(palette.c3, thumbR, Offset(thumbX, cy))
                    drawCircle(
                        color = Color.White,
                        radius = thumbR,
                        center = Offset(thumbX, cy),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val shown = dragging?.let { (it * dur).toLong() } ?: state.positionMs
                Text(
                    TracklistExporter.formatDuration(shown / 1000),
                    fontSize = 11.5.sp,
                    color = Color(0xFF9C99B8),
                )
                Text(
                    TracklistExporter.formatDuration(state.durationMs / 1000),
                    fontSize = 11.5.sp,
                    color = Color(0xFF9C99B8),
                )
            }
        }
    }
}

// ───────────── Source badge (cardless YouTube / SoundCloud / Local) ─────────────

@Composable
private fun SourceBadgeButton(videoId: String?, onClick: () -> Unit) {
    val isSc = !videoId.isNullOrBlank() && SourceIds.isSoundCloudId(videoId)
    val isLocal = !videoId.isNullOrBlank() && videoId.startsWith("local_")
    val label = when {
        isLocal -> tr("Local", "Local", "محلي")
        isSc -> "SoundCloud"
        else -> "YouTube"
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = !videoId.isNullOrBlank() && !isLocal, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (isLocal) {
            Icon(
                Icons.Default.MusicNote,
                contentDescription = tr("Local audio", "Audio local", "صوت محلي"),
                tint = Color(0xFFC4A6FF),
                modifier = Modifier.size(21.dp),
            )
        } else if (isSc) {
            Canvas(Modifier.size(22.dp)) {
                val s = size.width / 24f
                val orange = Color(0xFFFF6A00)
                drawRoundRect(orange, Offset(1.5f * s, 12.5f * s), Size(1.8f * s, 4.5f * s), CornerRadius(0.9f * s))
                drawRoundRect(orange, Offset(4.5f * s, 10.2f * s), Size(1.8f * s, 6.8f * s), CornerRadius(0.9f * s))
                drawRoundRect(orange, Offset(7.5f * s, 8.4f * s), Size(1.8f * s, 8.6f * s), CornerRadius(0.9f * s))
                drawRoundRect(orange, Offset(11f * s, 10.4f * s), Size(11.5f * s, 6.6f * s), CornerRadius(3.3f * s))
                drawCircle(orange, 4.4f * s, Offset(15.2f * s, 11.4f * s))
            }
        } else {
            Canvas(Modifier.size(22.dp)) {
                val s = size.width / 24f
                drawRoundRect(
                    color = Color(0xFFFF2D46),
                    topLeft = Offset(2f * s, 5f * s),
                    size = Size(20f * s, 14f * s),
                    cornerRadius = CornerRadius(4.5f * s, 4.5f * s),
                )
                val tri = Path().apply {
                    moveTo(10f * s, 9.2f * s)
                    lineTo(15.6f * s, 12f * s)
                    lineTo(10f * s, 14.8f * s)
                    close()
                }
                drawPath(tri, Color.White)
            }
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

// ───────────── Animated |◄ and ►| Wave-Triangle Buttons ─────────────

@Composable
private fun WaveTriangleButton(
    isNext: Boolean,
    isPlaying: Boolean,
    phase: Float,
    palette: AuroraPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playProgress by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "wavePlayProgress",
    )
    val smoothBands = remember { FloatArray(7) }
    val velBands = remember { FloatArray(7) }
    val waveTick = remember { mutableIntStateOf(0) }
    LaunchedEffect(isPlaying) {
        var lastNanos = 0L
        while (true) {
            var done = false
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now
                val raw = AudioWaveMonitor.bands.value
                var anyMoving = false
                for (i in 0 until 7) {
                    val target = if (isPlaying) raw.getOrElse(i) { 0f } else 0f
                    val cur = smoothBands[i]
                    val diff = target - cur
                    val omega = if (diff >= 0f) 14.0f else 8.0f
                    val accel = (diff * omega * omega) - (2f * omega * velBands[i])
                    val nextVel = velBands[i] + accel * dt
                    val nextVal = (cur + nextVel * dt).coerceIn(0f, 1.2f)
                    velBands[i] = nextVel
                    smoothBands[i] = nextVal
                    if (nextVal > 0.005f || abs(nextVel) > 0.005f) anyMoving = true
                }
                waveTick.intValue = waveTick.intValue + 1
                if (!isPlaying && !anyMoving) done = true
            }
            if (done) break
        }
    }
    val heightsDp = remember(isNext) {
        val base = listOf(10f, 18f, 28f, 38f, 48f, 58f, 68f)
        if (isNext) base.reversed() else base
    }
    Box(
        modifier = modifier
            .height(86.dp)
            .width(62.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
            @Suppress("UNUSED_VARIABLE")
            val tick = waveTick.intValue // draw-phase subscription only
            val totalBars = 8
            val barW = 3.dp.toPx()
            val stemW = 3.5.dp.toPx()
            val gap = ((size.width - stemW - barW * 7) / (totalBars - 1)).coerceAtLeast(2.dp.toPx())
            val cy = size.height / 2f
            var x = (size.width - (stemW + barW * 7 + gap * 7)) / 2f

            fun drawBar(bx: Float, w: Float, hDp: Float, isStem: Boolean, idx: Int) {
                val bandEnergy = smoothBands[idx % 7]
                val activePulse = (0.76f + 0.18f * sin(phase * 3.2f + idx * 0.65f) + bandEnergy * 0.34f)
                    .coerceIn(0.60f, 1.20f)
                val idleScale = 0.46f
                // Smoothly interpolate between resting silhouette (0f) and live animated wave (1f)
                val p = playProgress
                val scale = idleScale + (activePulse - idleScale) * p
                val h = (hDp.dp.toPx() * scale).coerceIn(6.dp.toPx(), size.height * 0.92f)
                val alpha = 0.42f + (0.94f - 0.42f) * p
                val brush = if (isStem) {
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = alpha), palette.c2.copy(alpha = alpha)),
                        startY = cy - h / 2f,
                        endY = cy + h / 2f,
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(palette.c3.copy(alpha = alpha), palette.c1.copy(alpha = alpha * 0.65f)),
                        startY = cy - h / 2f,
                        endY = cy + h / 2f,
                    )
                }
                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(bx, cy - h / 2f),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(w / 2f, w / 2f),
                )
            }

            if (!isNext) {
                drawBar(x, stemW, 56f, true, 0)
                x += stemW + gap
                for (i in 0 until 7) {
                    drawBar(x, barW, heightsDp[i], false, i)
                    x += barW + gap
                }
            } else {
                for (i in 0 until 7) {
                    drawBar(x, barW, heightsDp[i], false, 6 - i)
                    x += barW + gap
                }
                drawBar(x, stemW, 56f, true, 0)
            }
        }
    }
}

// ───────────── Handwritten "This is a Button" onboarding callout ─────────────

@Composable
private fun HandwrittenWaveHint(
    visible: Boolean,
    isPlaying: Boolean,
    phase: Float,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(250)),
        exit = fadeOut(tween(350)),
        modifier = modifier,
    ) {
        val floatY = if (isPlaying) -3.5f * sin(phase * 2.4f) else 0f
        val rot = if (isPlaying) -12f + 1.5f * sin(phase * 2.4f) else -12f
        val isAr = LocalAppLanguage.current == AppLanguage.AR
        Column(
            modifier = Modifier.graphicsLayer {
                translationY = floatY.dp.toPx()
                rotationZ = rot
            },
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = tr("This is a Button", "Ceci est un bouton", "هذا زر"),
                color = Color.White.copy(alpha = 0.94f),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = if (isAr) FontFamily.Default else FontFamily.Cursive,
                fontStyle = if (isAr) FontStyle.Normal else FontStyle.Italic,
            )
            Canvas(Modifier.padding(start = 10.dp).size(width = 48.dp, height = 42.dp)) {
                val sx = size.width / 54f
                val sy = size.height / 48f
                val stroke = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val shaft = Path().apply {
                    moveTo(26f * sx, 2f * sy)
                    cubicTo(14f * sx, 9f * sy, 8f * sx, 22f * sy, 16f * sx, 40f * sy)
                }
                val head = Path().apply {
                    moveTo(9f * sx, 34f * sy)
                    cubicTo(12.5f * sx, 37f * sy, 14.5f * sx, 39.5f * sy, 17f * sx, 42.5f * sy)
                    cubicTo(18.5f * sx, 38.5f * sy, 20.5f * sx, 35f * sy, 24f * sx, 32f * sy)
                }
                drawPath(shaft, Color.White.copy(alpha = 0.92f), style = stroke)
                drawPath(head, Color.White.copy(alpha = 0.92f), style = stroke)
            }
        }
    }
}

// ───────────── full player sheet ─────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerSheet(state: PlayerUiState, vm: MainViewModel, onDismiss: () -> Unit) {
    val md = state.item?.mediaMetadata
    val videoId = state.item?.mediaId
    val trackId = md?.extras?.getLong(KeyframeController.EXTRA_TRACK_ID, -1L)?.takeIf { it >= 0 }
    val saved by remember(trackId) { trackId?.let { vm.observeKeyframe(it) } ?: flowOf(null) }
        .collectAsState(initial = null)
    val ambientMode by vm.settings.playerAmbientMode.collectAsState()
    val waveHintUses by vm.settings.waveHintUses.collectAsState()
    val showWaveHint = waveHintUses < 3
    val favouriteIds by vm.favouriteVideoIds.collectAsState()
    val isFavourite = !videoId.isNullOrBlank() && videoId in favouriteIds

    val palette = rememberAuroraPalette(md?.artworkUri, ambientMode)

    // Continuous smooth animation phase that runs ONLY while playing (freezes cleanly when paused)
    var animPhase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.isPlaying) {
        if (!state.isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    animPhase = (animPhase + dt) % (2f * PI.toFloat() * 100f)
                }
                lastNanos = now
            }
        }
    }

    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(KfDraft()) }
    var menu by remember { mutableStateOf(false) }
    var speedMenuOpen by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }
    LaunchedEffect(trackId) { editing = false }

    val activeTrackEntity = remember(state.item, state.durationMs) {
        val it = state.item ?: return@remember null
        if (it.mediaId.isBlank()) return@remember null
        TrackEntity(
            id = 0,
            playlistId = "",
            videoId = it.mediaId,
            title = it.mediaMetadata.title?.toString().orEmpty().ifBlank { it.mediaId },
            channel = it.mediaMetadata.artist?.toString().orEmpty(),
            durationSeconds = (state.durationMs / 1000L).coerceAtLeast(0L),
            thumbnailUrl = it.mediaMetadata.artworkUri?.toString(),
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp),
        containerColor = palette.bgBot,
        dragHandle = null,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    // Base deep vertical gradient
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to palette.bgTop,
                            0.55f to palette.bgMid,
                            1.0f to palette.bgBot,
                        )
                    )
                    // Aurora Borealis (#02) — 3 silky, 100% edgeless radial curtains swaying smoothly
                    val swayA = sin(animPhase * 0.85f) * size.width * 0.16f
                    val swayB = cos(animPhase * 0.68f) * size.width * 0.16f
                    val swayC = sin(animPhase * 1.1f + 1.2f) * size.width * 0.12f
                    val alphaA = 0.36f + 0.14f * sin(animPhase * 0.85f)
                    val alphaB = 0.32f + 0.14f * cos(animPhase * 0.68f)
                    val alphaC = 0.22f + 0.10f * sin(animPhase * 1.1f)

                    fun drawSoftCurtain(cx: Float, cy: Float, r: Float, sx: Float, sy: Float, inner: Color, mid: Color) {
                        withTransform({ scale(sx, sy, Offset(cx, cy)) }) {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    0.0f to inner,
                                    0.45f to mid,
                                    1.0f to Color.Transparent,
                                    center = Offset(cx, cy),
                                    radius = r,
                                ),
                                radius = r,
                                center = Offset(cx, cy),
                            )
                        }
                    }

                    drawSoftCurtain(
                        cx = size.width * 0.22f + swayA,
                        cy = size.height * 0.16f,
                        r = size.width * 0.68f,
                        sx = 0.85f,
                        sy = 1.45f,
                        inner = palette.c2.copy(alpha = alphaA),
                        mid = palette.c1.copy(alpha = alphaA * 0.42f),
                    )
                    drawSoftCurtain(
                        cx = size.width * 0.78f + swayB,
                        cy = size.height * 0.20f,
                        r = size.width * 0.72f,
                        sx = 0.85f,
                        sy = 1.45f,
                        inner = palette.c1.copy(alpha = alphaB),
                        mid = palette.c2.copy(alpha = alphaB * 0.36f),
                    )
                    drawSoftCurtain(
                        cx = size.width * 0.50f + swayC,
                        cy = size.height * 0.32f,
                        r = size.width * 0.62f,
                        sx = 0.95f,
                        sy = 1.25f,
                        inner = palette.c2.copy(alpha = alphaC),
                        mid = palette.c1.copy(alpha = alphaC * 0.32f),
                    )
                },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 22.dp)
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Drag handle pill
                Box(
                    Modifier
                        .padding(top = 12.dp, bottom = 14.dp)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.28f))
                )

                if (!editing) {
                    val ctx = LocalContext.current
                    val artistName = md?.artist?.toString().orEmpty().trim()
                    val followedCreators by vm.searchStore.followed.collectAsState()
                    val isArtistFollowed = artistName.isNotBlank() &&
                        followedCreators.any { it.name.equals(artistName, ignoreCase = true) }
                    val artistSource = if (!videoId.isNullOrBlank() && SourceIds.isSoundCloudId(videoId)) {
                        kurei.plait.app.data.remote.SearchSource.SOUNDCLOUD
                    } else {
                        kurei.plait.app.data.remote.SearchSource.YOUTUBE
                    }
                    val isLocalTrack = !videoId.isNullOrBlank() && videoId.startsWith("local_")

                    // Cardless Top Bar: Source (left) | Follow pill (center) | PlaylistAdd + More (right)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SourceBadgeButton(videoId) {
                            if (!videoId.isNullOrBlank()) {
                                val intent = Intent(Intent.ACTION_VIEW, SourceIds.externalWatchUrl(videoId).toUri())
                                runCatching { ctx.startActivity(intent) }
                            }
                        }

                        if (artistName.isNotBlank() && !isLocalTrack) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (isArtistFollowed) palette.c2.copy(alpha = 0.20f)
                                        else Color.White.copy(alpha = 0.08f)
                                    )
                                    .border(
                                        1.dp,
                                        if (isArtistFollowed) palette.c2.copy(alpha = 0.55f)
                                        else Color.White.copy(alpha = 0.16f),
                                        CircleShape,
                                    )
                                    .clickable {
                                        val chUrl = if (!videoId.isNullOrBlank() && SourceIds.isSoundCloudId(videoId)) {
                                            SourceIds.soundCloudUserUrlFromTrackId(videoId)
                                        } else ""
                                        vm.toggleFollowCreator(name = artistName, channelUrl = chUrl, source = artistSource)
                                    }
                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isArtistFollowed) Icons.Default.Check else Icons.Default.Add,
                                        contentDescription = null,
                                        tint = if (isArtistFollowed) palette.c3 else Color.White,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = if (isArtistFollowed) tr("Following", "Abonné", "متابَع") else tr("Follow", "Suivre", "متابعة"),
                                        color = if (isArtistFollowed) palette.c3 else Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { showAddToPlaylist = true },
                                enabled = !videoId.isNullOrBlank(),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.PlaylistAdd,
                                    contentDescription = tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل"),
                                    tint = Color(0xFFF4F2FF),
                                )
                            }
                            Box {
                                IconButton(onClick = { menu = true }) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = tr("More", "Plus", "المزيد"),
                                        tint = Color(0xFFF4F2FF),
                                    )
                                }
                                DropdownMenu(
                                    expanded = menu,
                                    onDismissRequest = { menu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(tr("Ambient mode", "Mode ambiant", "الوضع المحيطي")) },
                                        leadingIcon = { Icon(Icons.Default.AutoAwesome, null) },
                                        trailingIcon = {
                                            Icon(
                                                if (ambientMode) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                                contentDescription = null,
                                                tint = if (ambientMode) palette.c2 else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = {
                                            vm.settings.setPlayerAmbientMode(!ambientMode)
                                            menu = false
                                        },
                                    )
                                    if (trackId != null) {
                                        DropdownMenuItem(
                                            text = { Text(tr("Keyframes", "Repères", "النقاط الزمنية")) },
                                            leadingIcon = { Icon(Icons.Default.Flag, null) },
                                            onClick = {
                                                menu = false
                                                draft = saved.toDraft()
                                                editing = true
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(tr("Shortcuts", "Raccourcis", "الاختصارات")) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, null) },
                                        onClick = {
                                            menu = false
                                            onDismiss()
                                            vm.setShowVolumeShortcuts(true)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Art Stage: Halo + Left |◄ Wave + Square Cover Art + Right ►| Wave + Handwritten Hint
                    val blurredIds by vm.blurredVideoIds.collectAsState()
                    val blurPct by vm.settings.blurPercent.collectAsState()
                    val isBlurred = !videoId.isNullOrBlank() && videoId in blurredIds
                    val s = LocalStrings.current

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            // Luminous circular halo behind the cover art
                            Canvas(Modifier.size(226.dp)) {
                                val r = size.minDimension / 2f
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            palette.c2.copy(alpha = 0.30f),
                                            palette.c1.copy(alpha = 0.10f),
                                            Color.Transparent,
                                        ),
                                        radius = r * 1.15f,
                                    ),
                                    radius = r * 1.15f,
                                )
                                drawCircle(
                                    color = palette.c2.copy(alpha = 0.30f),
                                    radius = r,
                                    style = Stroke(width = 1.dp.toPx()),
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                WaveTriangleButton(
                                    isNext = false,
                                    isPlaying = state.isPlaying,
                                    phase = animPhase,
                                    palette = palette,
                                    onClick = {
                                        vm.settings.recordWaveButtonUse()
                                        state.player.seekToPrevious()
                                    },
                                    modifier = Modifier.weight(1f),
                                )

                                Box(
                                    modifier = Modifier
                                        .size(194.dp)
                                        .shadow(22.dp, RoundedCornerShape(26.dp), ambientColor = Color.Black, spotColor = Color.Black)
                                        .clip(RoundedCornerShape(26.dp))
                                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(26.dp))
                                        .clickable(enabled = !videoId.isNullOrBlank()) {
                                            videoId?.let { vm.setBlur(it, !isBlurred) }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    ThumbImage(
                                        model = md?.artworkUri,
                                        blurred = isBlurred,
                                        blurPercent = blurPct,
                                        modifier = Modifier.matchParentSize(),
                                    )
                                    if (isBlurred) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier.padding(14.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.VisibilityOff,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(40.dp),
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                s.clickToShowThumb,
                                                color = Color.White,
                                                style = MaterialTheme.typography.bodySmall,
                                                textAlign = TextAlign.Center,
                                            )
                                        }
                                    }
                                }

                                WaveTriangleButton(
                                    isNext = true,
                                    isPlaying = state.isPlaying,
                                    phase = animPhase,
                                    palette = palette,
                                    onClick = {
                                        vm.settings.recordWaveButtonUse()
                                        state.player.seekToNext()
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            // Handwritten "This is a Button" hint pointing to the left |◄ button
                            HandwrittenWaveHint(
                                visible = showWaveHint,
                                isPlaying = state.isPlaying,
                                phase = animPhase,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .offset(x = (-2).dp, y = (-4).dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))

                    // Title Row: 44dp Heart (left) + Centered Title/Artist + 44dp Speed (right)
                    val isCustomSpeed = abs(state.playbackSpeed - 1.0f) >= 0.02f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Heart button (Favourites) — exact visual twin of the enabled Speed button
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isFavourite) palette.c2.copy(alpha = 0.16f)
                                    else Color.White.copy(alpha = 0.05f)
                                )
                                .border(
                                    1.dp,
                                    if (isFavourite) palette.c2.copy(alpha = 0.48f)
                                    else Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(14.dp),
                                )
                                .clickable(enabled = activeTrackEntity != null) {
                                    activeTrackEntity?.let { vm.toggleFavourite(it) }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isFavourite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = if (isFavourite) {
                                    tr("Remove from Favourites", "Retirer des favoris", "إزالة من المفضلة")
                                } else {
                                    tr("Add to Favourites", "Ajouter aux favoris", "إضافة إلى المفضلة")
                                },
                                tint = if (isFavourite) palette.c3 else Color(0xFF9E9BB8),
                                modifier = Modifier.size(21.dp),
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val titleStr = md?.title?.toString().orEmpty()
                            key(titleStr) {
                                MarqueeText(
                                    text = titleStr,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        color = Color.White,
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    centerWhenFits = true,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = md?.artist?.toString().orEmpty(),
                                color = Color(0xFFABA8C6),
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        // Speed button + 44dp-wide upward popover list
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Box(contentAlignment = Alignment.Center) {
                                val density = LocalDensity.current
                                if (speedMenuOpen) {
                                    Popup(
                                        alignment = Alignment.BottomCenter,
                                        offset = IntOffset(0, with(density) { (-52).dp.roundToPx() }),
                                        onDismissRequest = { speedMenuOpen = false },
                                        properties = PopupProperties(focusable = true),
                                    ) {
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            Column(
                                                modifier = Modifier
                                                    .width(44.dp)
                                                    .shadow(16.dp, RoundedCornerShape(14.dp))
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(Color(0xF0100D1E))
                                                    .border(1.dp, palette.c2.copy(alpha = 0.36f), RoundedCornerShape(14.dp))
                                                    .padding(4.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                SpeedOptions.forEach { spd ->
                                                    val selected = abs(state.playbackSpeed - spd) < 0.02f
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clip(RoundedCornerShape(9.dp))
                                                            .background(if (selected) palette.c2.copy(alpha = 0.24f) else Color.Transparent)
                                                            .then(
                                                                if (selected) Modifier.border(
                                                                    1.dp,
                                                                    palette.c2.copy(alpha = 0.45f),
                                                                    RoundedCornerShape(9.dp),
                                                                ) else Modifier
                                                            )
                                                            .clickable {
                                                                state.player.setPlaybackSpeed(spd)
                                                                state.playbackSpeed = spd
                                                                speedMenuOpen = false
                                                            }
                                                            .padding(vertical = 7.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text = formatSpeed(spd),
                                                            color = if (selected) palette.c3 else Color(0xFFCBC7E2),
                                                            fontSize = 10.5.sp,
                                                            fontWeight = FontWeight.ExtraBold,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            if (isCustomSpeed) palette.c2.copy(alpha = 0.16f)
                                            else Color.White.copy(alpha = 0.05f)
                                        )
                                        .border(
                                            1.dp,
                                            if (isCustomSpeed) palette.c2.copy(alpha = 0.48f)
                                            else Color.White.copy(alpha = 0.12f),
                                            RoundedCornerShape(14.dp),
                                        )
                                        .clickable { speedMenuOpen = !speedMenuOpen },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isCustomSpeed) {
                                        Text(
                                            text = formatSpeed(state.playbackSpeed),
                                            color = palette.c3,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            maxLines = 1,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Speed,
                                            contentDescription = tr("Playback speed", "Vitesse de lecture", "سرعة التشغيل"),
                                            tint = Color(0xFF9E9BB8),
                                            modifier = Modifier.size(21.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    // Smooth tickless seekbar
                    AuroraSeekBar(state, saved?.startMs, saved?.stopMs, palette)

                    Spacer(Modifier.height(16.dp))

                    // Bottom Transport Row: Shuffle | -5s | Luminous Play Orb | +5s | Repeat
                    AuroraControls(state, palette)

                    Spacer(Modifier.height(6.dp))
                } else {
                    // Keyframe editor
                    Text(
                        md?.title?.toString().orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    AuroraSeekBar(state, draft.startMs, draft.stopMs, palette)
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // Dark Glossy Luminous Play / Pause Orb (matches main player)
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .drawBehind {
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            colors = listOf(
                                                palette.c2.copy(alpha = 0.52f),
                                                palette.c1.copy(alpha = 0.22f),
                                                Color.Transparent,
                                            ),
                                            radius = size.minDimension * 0.95f,
                                        ),
                                        radius = size.minDimension * 0.95f,
                                    )
                                }
                                .clip(CircleShape)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color(0xFF28252E), Color(0xFF0E0C12)),
                                    )
                                )
                                .border(
                                    1.dp,
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.White.copy(alpha = 0.42f),
                                            palette.c2.copy(alpha = 0.24f),
                                            Color.White.copy(alpha = 0.08f),
                                        ),
                                    ),
                                    CircleShape,
                                )
                                .clickable {
                                    if (state.player.isPlaying) state.player.pause() else state.player.play()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = tr("Play/Pause", "Lecture/Pause", "تشغيل/إيقاف مؤقت"),
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Text(
                            tr(
                                "Scrub to a spot, then add a keyframe there.",
                                "Faites glisser jusqu'à un passage, puis ajoutez-y un repère.",
                                "اسحب إلى الموضع المطلوب، ثم أضف نقطة زمنية هناك.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.68f),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    KeyframeEditor(
                        draft = draft,
                        onDraft = { draft = it },
                        positionMs = { (state.positionMs / 100) * 100 },
                        durationMs = state.durationMs,
                        palette = palette,
                        onCancel = { editing = false },
                        onDone = {
                            trackId?.let { vm.saveKeyframe(it, draft.toEntity(it)) }
                            editing = false
                        },
                    )
                }
            }
        }
    }

    val activeItem = state.item
    if (showAddToPlaylist && activeItem != null && activeItem.mediaId.isNotBlank() && activeTrackEntity != null) {
        val allPlaylists by vm.playlists.collectAsState()
        val containing by vm.observePlaylistsContaining(activeItem.mediaId).collectAsState(emptyList())
        AlertDialog(
            onDismissRequest = { showAddToPlaylist = false },
            title = { Text(tr("Add to playlist", "Ajouter à une playlist", "إضافة إلى قائمة تشغيل")) },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    allPlaylists.forEach { ps ->
                        val isAdded = ps.playlist.playlistId in containing
                        Surface(
                            onClick = { vm.addTrackToOtherPlaylist(ps.playlist.playlistId, ps.playlist.title, activeTrackEntity) },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(ps.playlist.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (isAdded) {
                                    Icon(Icons.Default.CheckCircle, tr("Added", "Ajouté", "تمت الإضافة"), tint = Color(0xFF4ADE80), modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text("${ps.trackCount}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ showAddToPlaylist = false }) { Text(tr("Done", "Terminé", "تم")) } },
        )
    }
}

@Composable
private fun AuroraControls(state: PlayerUiState, palette: AuroraPalette) {
    val descShuffle = tr("Shuffle", "Aléatoire", "خلط")
    val descBack5 = tr("Back 5 seconds", "Reculer de 5 secondes", "رجوع 5 ثوانٍ")
    val descPlayPause = tr("Play/Pause", "Lecture/Pause", "تشغيل/إيقاف مؤقت")
    val descFwd5 = tr("Forward 5 seconds", "Avancer de 5 secondes", "تقديم 5 ثوانٍ")
    val descRepeat = tr("Repeat", "Répéter", "تكرار")

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Cardless Shuffle
            IconButton(
                onClick = { state.player.shuffleModeEnabled = !state.shuffle },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    Icons.Default.Shuffle,
                    contentDescription = descShuffle,
                    tint = if (state.shuffle) palette.c2 else Color.White.copy(alpha = 0.86f),
                    modifier = Modifier.size(22.dp),
                )
            }

            // Back 5s bow arrow
            IconButton(
                onClick = {
                    val target = (state.player.currentPosition - 5000L).coerceAtLeast(0L)
                    state.player.seekTo(target)
                },
                modifier = Modifier.size(46.dp),
            ) {
                Icon(
                    Icons.Default.Replay5,
                    contentDescription = descBack5,
                    tint = Color.White,
                    modifier = Modifier.size(30.dp),
                )
            }

            // Dark Glossy Luminous Play / Pause Orb
            Box(
                modifier = Modifier
                    .size(66.dp)
                    .drawBehind {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    palette.c2.copy(alpha = 0.55f),
                                    palette.c1.copy(alpha = 0.25f),
                                    Color.Transparent,
                                ),
                                radius = size.minDimension * 0.92f,
                            ),
                            radius = size.minDimension * 0.92f,
                        )
                    }
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFF28252E), Color(0xFF0E0C12)),
                        )
                    )
                    .border(
                        1.2.dp,
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.45f),
                                palette.c2.copy(alpha = 0.22f),
                                Color.White.copy(alpha = 0.08f),
                            ),
                        ),
                        CircleShape,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (state.player.isPlaying) state.player.pause() else state.player.play()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (state.loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.8.dp,
                        color = Color.White,
                    )
                } else {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = descPlayPause,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }

            // Forward 5s bow arrow
            IconButton(
                onClick = {
                    val dur = state.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
                    val target = (state.player.currentPosition + 5000L).coerceAtMost(dur)
                    state.player.seekTo(target)
                },
                modifier = Modifier.size(46.dp),
            ) {
                Icon(
                    Icons.Default.Forward5,
                    contentDescription = descFwd5,
                    tint = Color.White,
                    modifier = Modifier.size(30.dp),
                )
            }

            // Cardless Repeat
            val repeatOn = state.repeat != Player.REPEAT_MODE_OFF
            IconButton(
                onClick = {
                    state.player.repeatMode = when (state.repeat) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    if (state.repeat == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    contentDescription = descRepeat,
                    tint = if (repeatOn) palette.c2 else Color.White.copy(alpha = 0.86f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

// ───────────── keyframe editor ─────────────

@Composable
private fun KeyframeEditor(
    draft: KfDraft,
    onDraft: (KfDraft) -> Unit,
    positionMs: () -> Long,
    durationMs: Long,
    palette: AuroraPalette,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    val orderError = draft.startMs != null && draft.stopMs != null && draft.stopMs <= draft.startMs
    val rangeError = durationMs > 0 && ((draft.startMs ?: 0) > durationMs || (draft.stopMs ?: 0) > durationMs)

    SectionCard(tr("Start keyframe", "Repère de début", "نقطة البداية"), StartColor) {
        val has = draft.startMs != null
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KfButton(
                text = if (has) {
                    tr("Delete start keyframe", "Supprimer le repère de début", "حذف نقطة البداية")
                } else {
                    tr("Add start keyframe", "Ajouter un repère de début", "إضافة نقطة بداية")
                },
                destructive = has,
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onDraft(draft.copy(startMs = if (has) null else positionMs())) }
            if (has) TimeField(draft.startMs!!, { onDraft(draft.copy(startMs = it)) }, Modifier.width(112.dp))
        }
        SwitchRow(tr("Rising sound", "Fondu d'entrée", "تدرّج رفع الصوت"), draft.startFade, has, palette) { onDraft(draft.copy(startFade = it)) }
        if (draft.startFade) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecField(tr("Duration (s)", "Durée (s)", "المدة (ث)"), draft.startFadeMs, has, { onDraft(draft.copy(startFadeMs = it)) }, Modifier.weight(1f))
                DbField(tr("Start level (dB)", "Niveau initial (dB)", "مستوى البداية (\u2066dB\u2069)"), draft.startDb, has, { onDraft(draft.copy(startDb = it)) }, Modifier.weight(1f))
            }
            Text(
                tr(
                    "0 dB = full volume; negative = quieter. Default −60 dB (almost silent).",
                    "0 dB = volume max ; négatif = plus bas. Par défaut −60 dB (presque silencieux).",
                    "\u20660 dB\u2069 = أعلى صوت؛ القيم السالبة أخفض. الافتراضي \u2066−60 dB\u2069 (شبه صامت).",
                ),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.56f),
            )
        }
    }
    Spacer(Modifier.height(12.dp))

    SectionCard(tr("Stop keyframe", "Repère de fin", "نقطة النهاية"), StopColor) {
        val has = draft.stopMs != null
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KfButton(
                text = if (has) {
                    tr("Delete stop keyframe", "Supprimer le repère de fin", "حذف نقطة النهاية")
                } else {
                    tr("Add stop keyframe", "Ajouter un repère de fin", "إضافة نقطة نهاية")
                },
                destructive = has,
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onDraft(draft.copy(stopMs = if (has) null else positionMs())) }
            if (has) TimeField(draft.stopMs!!, { onDraft(draft.copy(stopMs = it)) }, Modifier.width(112.dp))
        }
        SwitchRow(tr("Fade out", "Fondu de sortie", "تلاشي الصوت"), draft.stopFade, has, palette) { onDraft(draft.copy(stopFade = it)) }
        if (draft.stopFade) {
            SecField(tr("Duration (s)", "Durée (s)", "المدة (ث)"), draft.stopFadeMs, has, { onDraft(draft.copy(stopFadeMs = it)) }, Modifier.fillMaxWidth())
            Text(
                tr(
                    "The fade finishes exactly at the stop keyframe, then the next track starts.",
                    "Le fondu se termine exactement au repère de fin, puis la piste suivante démarre.",
                    "ينتهي التلاشي تماماً عند نقطة النهاية، ثم يبدأ المقطع التالي.",
                ),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.56f),
            )
        }
    }

    if (orderError || rangeError) {
        Spacer(Modifier.height(8.dp))
        Text(
            if (orderError) {
                tr(
                    "The stop keyframe must be after the start keyframe.",
                    "Le repère de fin doit être après le repère de début.",
                    "يجب أن تكون نقطة النهاية بعد نقطة البداية.",
                )
            } else {
                tr(
                    "A keyframe is beyond the end of the track.",
                    "Un repère dépasse la fin de la piste.",
                    "إحدى النقاط الزمنية تتجاوز نهاية المقطع.",
                )
            },
            color = Color(0xFFFF7A90),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Spacer(Modifier.height(16.dp))
    val canSave = !orderError && !rangeError
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Frosted Glass Cancel Pill
        Box(
            modifier = Modifier
                .weight(1f)
                .height(46.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.07f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
                .clickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                tr("Cancel", "Annuler", "إلغاء"),
                color = Color.White.copy(alpha = 0.9f),
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
        }
        // Luminous Accent Done Pill
        Box(
            modifier = Modifier
                .weight(1f)
                .height(46.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (canSave) Brush.horizontalGradient(listOf(palette.c2, palette.c1))
                    else SolidColor(Color.White.copy(alpha = 0.10f))
                )
                .border(
                    1.dp,
                    if (canSave) palette.c3.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f),
                    RoundedCornerShape(16.dp),
                )
                .clickable(enabled = canSave, onClick = onDone),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                tr("Done", "Terminé", "تم"),
                color = if (canSave) Color.White else Color.White.copy(alpha = 0.4f),
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun SectionCard(title: String, color: Color, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(15.dp)) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val r = size.minDimension / 2f
                    drawCircle(color.copy(alpha = 0.28f), radius = r * 1.15f)
                    val star = Path().apply {
                        moveTo(cx, cy - r)
                        quadraticTo(cx, cy, cx + r, cy)
                        quadraticTo(cx, cy, cx, cy + r)
                        quadraticTo(cx, cy, cx - r, cy)
                        quadraticTo(cx, cy, cx, cy - r)
                        close()
                    }
                    drawPath(star, color)
                }
                Spacer(Modifier.width(9.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            content()
        }
    }
}

@Composable
private fun KfButton(
    text: String,
    destructive: Boolean,
    palette: AuroraPalette,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val bg = if (destructive) Color(0xFFFF5C7C).copy(alpha = 0.14f) else palette.c2.copy(alpha = 0.18f)
    val border = if (destructive) Color(0xFFFF5C7C).copy(alpha = 0.48f) else palette.c2.copy(alpha = 0.48f)
    val fg = if (destructive) Color(0xFFFF8AA0) else palette.c3

    Box(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                if (destructive) Icons.Default.Delete else Icons.Default.Add,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = text,
                color = fg,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    palette: AuroraPalette,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            Modifier.weight(1f),
            color = if (enabled) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.42f),
            fontSize = 14.sp,
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = palette.c2.copy(alpha = 0.85f),
                uncheckedThumbColor = Color.White.copy(alpha = 0.65f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.12f),
                uncheckedBorderColor = Color.White.copy(alpha = 0.22f),
            ),
        )
    }
}

// ───────────── input fields ─────────────

private fun fmtTime(ms: Long): String {
    val tenths = (ms % 1000) / 100
    val base = TracklistExporter.formatDuration(ms / 1000)
    return if (tenths > 0) "$base.$tenths" else base
}

private fun parseTime(s: String): Long? {
    val t = s.trim()
    if (t.isEmpty()) return null
    val parts = t.split(':')
    if (parts.size > 3) return null
    var seconds = 0.0
    for (p in parts) {
        val v = p.toDoubleOrNull() ?: return null
        if (v < 0) return null
        seconds = seconds * 60 + v
    }
    return (seconds * 1000).toLong()
}

private fun fmtSec(ms: Long): String {
    val v = ms / 1000.0
    return if (ms % 1000 == 0L) (ms / 1000).toString() else "%.1f".format(Locale.US, v)
}

@Composable
private fun TimeField(ms: Long, onChange: (Long) -> Unit, modifier: Modifier) {
    var text by remember { mutableStateOf(fmtTime(ms)) }
    LaunchedEffect(ms) { if (parseTime(text) != ms && parseTime(text)?.div(100) != ms / 100) text = fmtTime(ms) }
    OutlinedTextField(
        text, { text = it; parseTime(it)?.let(onChange) },
        modifier = modifier,
        singleLine = true,
        label = { Text(tr("Time", "Temps", "الوقت")) },
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
        isError = parseTime(text) == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
    )
}

@Composable
private fun SecField(label: String, ms: Long, enabled: Boolean, onChange: (Long) -> Unit, modifier: Modifier) {
    var text by remember { mutableStateOf(fmtSec(ms)) }
    OutlinedTextField(
        text,
        { text = it; it.replace(',', '.').toDoubleOrNull()?.takeIf { v -> v >= 0 }?.let { v -> onChange((v * 1000).toLong()) } },
        modifier = modifier,
        singleLine = true,
        label = { Text(label) },
        enabled = enabled,
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
        isError = text.replace(',', '.').toDoubleOrNull()?.let { it < 0 } ?: true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

@Composable
private fun DbField(label: String, db: Int, enabled: Boolean, onChange: (Int) -> Unit, modifier: Modifier) {
    var text by remember { mutableStateOf(db.toString()) }
    OutlinedTextField(
        text,
        {
            val v = it.trim().removePrefix("+").toIntOrNull()
            when {
                v == null -> text = it
                v > 0 -> { text = "-$v"; onChange(-v) }
                else -> { text = it; onChange(v) }
            }
        },
        modifier = modifier,
        singleLine = true,
        label = { Text(label) },
        enabled = enabled,
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
    )
}
