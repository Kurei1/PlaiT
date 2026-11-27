package kurei.plait.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.transformations
import kotlinx.coroutines.delay
import kurei.plait.app.data.AppThemeMode
import kurei.plait.app.domain.command.TracklistExporter

@Composable
fun PlaiTTheme(mode: AppThemeMode = AppThemeMode.DARK, content: @Composable () -> Unit) {
    val useDark = when (mode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val scheme = if (useDark) darkColorScheme(
        primary = Color(0xFFB69CFF),
        onPrimary = Color(0xFF1B0B45),
        secondary = Color(0xFF7FDBCA),
        background = Color(0xFF0E0E12),
        surface = Color(0xFF0E0E12),
        surfaceContainer = Color(0xFF1A1A22),
        surfaceContainerHigh = Color(0xFF22222C),
        surfaceContainerHighest = Color(0xFF2A2A36),
        primaryContainer = Color(0xFF3B2A78),
        onPrimaryContainer = Color(0xFFE7DEFF),
    ) else lightColorScheme(
        primary = Color(0xFF6745D6),
        onPrimary = Color.White,
        secondary = Color(0xFF00796B),
        background = Color(0xFFF6F5FA),
        surface = Color(0xFFF6F5FA),
        surfaceContainer = Color(0xFFECEAEF),
        surfaceContainerHigh = Color(0xFFE3E0EA),
        surfaceContainerHighest = Color(0xFFDAD6E5),
        primaryContainer = Color(0xFFE7DEFF),
        onPrimaryContainer = Color(0xFF1B0B45),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

private val SmartCropSingleton = SmartSquareCropTransformation()

@Composable
fun ThumbImage(
    model: Any?,
    blurred: Boolean,
    blurPercent: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    smartCrop: Boolean = true,
) {
    val ctx = LocalContext.current
    val resolvedModel = remember(model) {
        kurei.plait.app.data.remote.ThumbCache.resolve(ctx, model)
    }
    val req = remember(resolvedModel, blurred, blurPercent, smartCrop) {
        val transforms = buildList<coil3.transform.Transformation> {
            if (smartCrop) add(SmartCropSingleton)
            if (blurred && blurPercent > 0) add(BlurTransformation(blurPercent))
        }
        ImageRequest.Builder(ctx)
            .data(resolvedModel)
            .apply {
                if (smartCrop) {
                    size(coil3.size.Size(480, 480))
                }
                if (transforms.isNotEmpty()) {
                    allowHardware(false)
                    transformations(transforms)
                }
            }
            .build()
    }
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.matchParentSize(),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        AsyncImage(
            model = req,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
    }
}
/** Snapshot of the Player state for Compose. */
@Stable
class PlayerUiState(val player: Player) {
    var isPlaying by mutableStateOf(player.isPlaying)
    var item by mutableStateOf<MediaItem?>(player.currentMediaItem)
    var shuffle by mutableStateOf(player.shuffleModeEnabled)
    var repeat by mutableIntStateOf(player.repeatMode)
    var buffering by mutableStateOf(player.playbackState == Player.STATE_BUFFERING)
    /** True while the user wants playback but audio isn't flowing yet (first load, mid-track rebuffering). */
    var loading by mutableStateOf(false)
    var positionMs by mutableLongStateOf(player.currentPosition)
    var durationMs by mutableLongStateOf(player.duration.coerceAtLeast(0))
    var playbackSpeed by mutableFloatStateOf(player.playbackParameters.speed)

    fun refresh() {
        isPlaying = player.isPlaying
        item = player.currentMediaItem
        shuffle = player.shuffleModeEnabled
        repeat = player.repeatMode
        buffering = player.playbackState == Player.STATE_BUFFERING
        loading = player.playbackState == Player.STATE_BUFFERING ||
            (player.playWhenReady && player.playbackState == Player.STATE_IDLE)
        positionMs = player.currentPosition
        durationMs = if (player.duration == C.TIME_UNSET) 0 else player.duration
        playbackSpeed = player.playbackParameters.speed
    }
}

@Composable
fun rememberPlayerUiState(player: Player?): PlayerUiState? {
    if (player == null) return null
    val state = remember(player) { PlayerUiState(player) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = state.refresh()
        }
        player.addListener(l)
        state.refresh()
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(player, state.isPlaying) {
        while (state.isPlaying) { state.refresh(); delay(500) }
    }
    return state
}

@Composable
fun PlaybackBar(state: PlayerUiState?, vm: MainViewModel) {
    if (state == null || state.item == null) return
    var expanded by remember { mutableStateOf(false) }
    val md = state.item!!.mediaMetadata
    val blurredIds by vm.blurredVideoIds.collectAsState()
    val blurPct by vm.settings.blurPercent.collectAsState()
    val ambientMode by vm.settings.playerAmbientMode.collectAsState()
    val isBlurred = state.item!!.mediaId in blurredIds
    val palette = rememberAuroraPalette(md.artworkUri, ambientMode)

    // Smooth VSync progress tracking while playing (zero 500ms jumps)
    val dur = state.durationMs.coerceAtLeast(1L)
    val livePosMs = remember { mutableLongStateOf(state.positionMs) }
    LaunchedEffect(state.positionMs, state.item?.mediaId) {
        livePosMs.longValue = state.positionMs
    }
    LaunchedEffect(state.isPlaying, state.player, state.item?.mediaId) {
        if (!state.isPlaying) {
            livePosMs.longValue = state.player.currentPosition.coerceAtLeast(0L)
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos {
                livePosMs.longValue = state.player.currentPosition.coerceAtLeast(0L)
            }
        }
    }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    val verticalThresholdPx = with(density) { 36.dp.toPx() }
    val maxVerticalPreviewPx = with(density) { 24.dp.toPx() }
    val offsetX = remember(state.item?.mediaId) { androidx.compose.animation.core.Animatable(0f) }
    val offsetY = remember(state.item?.mediaId) { androidx.compose.animation.core.Animatable(0f) }

    Surface(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fillMaxWidth()
            .graphicsLayer {
                translationX = offsetX.value
                translationY = offsetY.value
                alpha = (1f - (abs(offsetX.value) / (dismissThresholdPx * 2.2f))).coerceIn(0.25f, 1f)
            }
            .pointerInput(state.item?.mediaId) {
                var lockAxis = 0 // 0 = undecided, 1 = horizontal, 2 = vertical
                var totalX = 0f
                var totalY = 0f
                detectDragGestures(
                    onDragStart = {
                        lockAxis = 0
                        totalX = 0f
                        totalY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        totalX += dragAmount.x
                        totalY += dragAmount.y
                        if (lockAxis == 0 && (abs(totalX) > 10f || abs(totalY) > 10f)) {
                            lockAxis = if (abs(totalX) >= abs(totalY)) 1 else 2
                        }
                        scope.launch {
                            if (lockAxis == 1) {
                                offsetX.snapTo(totalX)
                            } else if (lockAxis == 2) {
                                offsetY.snapTo(totalY.coerceIn(-maxVerticalPreviewPx, maxVerticalPreviewPx))
                            }
                        }
                    },
                    onDragEnd = {
                        scope.launch {
                            if (lockAxis == 1 && abs(offsetX.value) >= dismissThresholdPx) {
                                val target = if (offsetX.value > 0f) dismissThresholdPx * 3.5f else -dismissThresholdPx * 3.5f
                                offsetX.animateTo(target, androidx.compose.animation.core.tween(180))
                                vm.connection.clearPlayback()
                                offsetX.snapTo(0f)
                            } else {
                                if (lockAxis == 2 && abs(totalY) >= verticalThresholdPx) {
                                    vm.openCurrentTrackInPlaylist(state.item)
                                }
                                launch { offsetX.animateTo(0f, androidx.compose.animation.core.spring()) }
                                launch { offsetY.animateTo(0f, androidx.compose.animation.core.spring()) }
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            launch { offsetX.animateTo(0f, androidx.compose.animation.core.spring()) }
                            launch { offsetY.animateTo(0f, androidx.compose.animation.core.spring()) }
                        }
                    },
                )
            },
        shape = RoundedCornerShape(22.dp),
        color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, palette.c2.copy(alpha = 0.34f)),
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                        colors = listOf(
                            palette.bgTop.copy(alpha = 0.96f),
                            palette.bgMid.copy(alpha = 0.96f),
                            palette.bgBot.copy(alpha = 0.96f),
                        )
                    )
                ),
        ) {
            Row(
                Modifier
                    .clickable { expanded = true }
                    .padding(start = 10.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(13.dp)),
                ) {
                    ThumbImage(
                        model = md.artworkUri,
                        blurred = isBlurred,
                        blurPercent = blurPct,
                        modifier = Modifier.matchParentSize(),
                    )
                }

                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    key(md.title) {
                        MarqueeText(
                            md.title?.toString().orEmpty(),
                            MaterialTheme.typography.titleSmall.copy(
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                color = Color.White,
                            ),
                        )
                    }
                    Spacer(Modifier.height(1.dp))
                    Text(
                        md.artist?.toString().orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.68f),
                    )
                }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { state.player.seekToPrevious() },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.SkipPrevious,
                                contentDescription = tr("Previous", "Précédent", "السابق"),
                                tint = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        Spacer(Modifier.width(2.dp))

                        // Mini Dark Glossy Luminous Play / Pause Orb (matches FullPlayerSheet)
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .drawBehind {
                                    drawCircle(
                                        brush = androidx.compose.ui.graphics.Brush.radialGradient(
                                            colors = listOf(
                                                palette.c2.copy(alpha = 0.48f),
                                                palette.c1.copy(alpha = 0.18f),
                                                Color.Transparent,
                                            ),
                                            radius = size.minDimension * 0.92f,
                                        ),
                                        radius = size.minDimension * 0.92f,
                                    )
                                }
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        colors = listOf(Color(0xFF28252E), Color(0xFF0E0C12)),
                                    )
                                )
                                .border(
                                    1.dp,
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        colors = listOf(
                                            Color.White.copy(alpha = 0.42f),
                                            palette.c2.copy(alpha = 0.25f),
                                            Color.White.copy(alpha = 0.08f),
                                        ),
                                    ),
                                    androidx.compose.foundation.shape.CircleShape,
                                )
                                .clickable {
                                    if (state.player.playWhenReady) state.player.pause() else state.player.play()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (state.loading) {
                                CircularProgressIndicator(
                                    Modifier.size(18.dp),
                                    strokeWidth = 2.2.dp,
                                    color = Color.White,
                                )
                            } else {
                                Icon(
                                    if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = tr("Play/Pause", "Lecture/Pause", "تشغيل/إيقاف مؤقت"),
                                    tint = Color.White,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }

                        Spacer(Modifier.width(2.dp))

                        IconButton(
                            onClick = { state.player.seekToNext() },
                            enabled = state.player.hasNextMediaItem(),
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.SkipNext,
                                contentDescription = tr("Next", "Suivant", "التالي"),
                                tint = if (state.player.hasNextMediaItem()) Color.White.copy(alpha = 0.88f)
                                else Color.White.copy(alpha = 0.30f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            // Smooth VSync Aurora Gradient Progress Line
            androidx.compose.foundation.Canvas(
                modifier = Modifier.fillMaxWidth().height(2.5.dp),
            ) {
                val frac = if (state.durationMs > 0L) (livePosMs.longValue.toFloat() / dur).coerceIn(0f, 1f) else 0f
                drawRect(Color.White.copy(alpha = 0.09f))
                val fillW = size.width * frac
                if (fillW > 0f) {
                    drawRect(
                        brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                            colors = listOf(palette.c1, palette.c2),
                            startX = 0f,
                            endX = fillW,
                        ),
                        size = androidx.compose.ui.geometry.Size(fillW, size.height),
                    )
                }
            }
        }
    }
    if (expanded) FullPlayerSheet(state, vm) { expanded = false }
}


private fun isRtlText(text: String): Boolean {
    for (ch in text) {
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE -> return true
            Character.DIRECTIONALITY_LEFT_TO_RIGHT,
            Character.DIRECTIONALITY_LEFT_TO_RIGHT_EMBEDDING,
            Character.DIRECTIONALITY_LEFT_TO_RIGHT_OVERRIDE -> return false
        }
    }
    return false
}

/**
 * Single-line text that, when too long, scrolls smoothly in the natural reading direction
 * (LTR scrolls left, RTL/Arabic scrolls right), waits 1s, scrolls back faster, waits 2s, and repeats.
 */
@Composable
fun MarqueeText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    centerWhenFits: Boolean = false,
) {
    var containerW by remember { mutableIntStateOf(0) }
    var textW by remember { mutableIntStateOf(0) }
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val overflow = (textW - containerW).coerceAtLeast(0)
    val rtl = remember(text) { isRtlText(text) }

    LaunchedEffect(text, overflow) {
        offset.snapTo(0f)
        if (overflow <= 0) return@LaunchedEffect
        val forwardMs = (overflow / (40f * density) * 1000).toInt().coerceAtLeast(400)
        val backMs = (forwardMs / 3).coerceAtLeast(250)
        while (true) {
            delay(2000)
            offset.animateTo(overflow.toFloat(), androidx.compose.animation.core.tween(forwardMs, easing = androidx.compose.animation.core.LinearEasing))
            delay(1000)
            offset.animateTo(0f, androidx.compose.animation.core.tween(backMs, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }

    val boxAlign = when {
        overflow <= 0 && centerWhenFits -> Alignment.Center
        rtl -> androidx.compose.ui.AbsoluteAlignment.CenterRight
        else -> androidx.compose.ui.AbsoluteAlignment.CenterLeft
    }
    val wrapAlign = when {
        overflow <= 0 && centerWhenFits -> Alignment.CenterHorizontally
        rtl -> androidx.compose.ui.AbsoluteAlignment.Right
        else -> androidx.compose.ui.AbsoluteAlignment.Left
    }

    Box(
        modifier = modifier.fillMaxWidth().clipToBounds().onSizeChanged { containerW = it.width },
        contentAlignment = boxAlign,
    ) {
        Text(
            text = text,
            style = style,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .wrapContentWidth(align = wrapAlign, unbounded = true)
                .onSizeChanged { textW = it.width }
                .graphicsLayer {
                    translationX = if (rtl) offset.value else -offset.value
                },
        )
    }
}

/**
 * File-explorer style drag-to-select on a [LazyColumn].
 * - When [enabled] is true and the user presses in the checkbox zone ([hotspotWidth]) and drags,
 *   every item touched is selected/deselected and the list auto-scrolls at variable speed near edges.
 * - If [enabled] flips from false to true mid-gesture (after a long-press enters selection mode),
 *   continuing to drag without lifting the finger immediately drag-selects from that first item.
 */
@Composable
fun <K> Modifier.dragSelectOnCheckboxes(
    enabled: Boolean,
    listState: LazyListState,
    hotspotWidth: Dp = 72.dp,
    fromEnd: Boolean = false,
    keyToId: (Any) -> K?,
    isSelected: (K) -> Boolean,
    onSetSelected: (K, Boolean) -> Unit,
): Modifier {
    val density = LocalDensity.current
    val hotspotPx = with(density) { hotspotWidth.toPx() }
    val edgeZonePx = with(density) { 72.dp.toPx() }
    val maxSpeedPx = with(density) { 20.dp.toPx() }

    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val currentPhysicalRight by rememberUpdatedState(fromEnd xor isRtl)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentKeyToId by rememberUpdatedState(keyToId)
    val currentIsSelected by rememberUpdatedState(isSelected)
    val currentOnSetSelected by rememberUpdatedState(onSetSelected)

    return this.pointerInput(listState, fromEnd, isRtl) {
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val wasEnabledAtDown = currentEnabled
                val inZone = if (currentPhysicalRight) down.position.x >= size.width - hotspotPx else down.position.x <= hotspotPx
                if (wasEnabledAtDown && !inZone) return@awaitEachGesture

                val slop = viewConfiguration.touchSlop
                var dragStarted = false
                var cancelledBeforeEnable = false
                var pointerY = down.position.y
                var targetState = true
                var scrollJob: kotlinx.coroutines.Job? = null

                fun selectAtY(y: Float) {
                    val clampedY = y.coerceIn(0f, listState.layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f))
                    val item = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                        clampedY >= it.offset && clampedY <= it.offset + it.size
                    } ?: return
                    val id = currentKeyToId(item.key) ?: return
                    currentOnSetSelected(id, targetState)
                }

                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        pointerY = change.position.y

                        if (!dragStarted) {
                            if (!currentEnabled) {
                                // Still waiting for long-press to enter selection mode; if user scrolled first, abort.
                                if ((change.position - down.position).getDistance() > slop) {
                                    cancelledBeforeEnable = true
                                    break
                                }
                                continue
                            }
                            if (cancelledBeforeEnable) break
                            if (abs(change.position.y - down.position.y) > slop) {
                                dragStarted = true
                                val firstItem = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                                    down.position.y >= it.offset && down.position.y <= it.offset + it.size
                                }
                                val firstId = firstItem?.let { currentKeyToId(it.key) }
                                targetState = if (!wasEnabledAtDown) true else !(firstId?.let { currentIsSelected(it) } ?: false)
                                if (firstId != null) currentOnSetSelected(firstId, targetState)
                                selectAtY(pointerY)
                                change.consume()

                                scrollJob = launch {
                                    while (true) {
                                        withFrameMillis { }
                                        val viewportH = listState.layoutInfo.viewportSize.height.toFloat()
                                        if (viewportH > 0f) {
                                            val delta = when {
                                                pointerY < edgeZonePx -> {
                                                    val factor = ((edgeZonePx - pointerY) / edgeZonePx).coerceIn(0f, 1f)
                                                    -maxSpeedPx * factor * factor.coerceAtLeast(0.25f)
                                                }
                                                pointerY > viewportH - edgeZonePx -> {
                                                    val factor = ((pointerY - (viewportH - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1f)
                                                    maxSpeedPx * factor * factor.coerceAtLeast(0.25f)
                                                }
                                                else -> 0f
                                            }
                                            if (delta != 0f) {
                                                listState.scrollBy(delta)
                                                selectAtY(pointerY)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            change.consume()
                            selectAtY(pointerY)
                        }
                    }
                } finally {
                    scrollJob?.cancel()
                }
            }
        }
    }
}




