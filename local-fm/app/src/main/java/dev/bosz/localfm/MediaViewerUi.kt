package dev.bosz.localfm

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Size as CoilSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

data class MediaViewerSession(
    val kind: MediaKind,
    val items: List<FileItem>,
    val initialIndex: Int,
    val uriMap: Map<String, Uri> = emptyMap(),
    val initialPositionMs: Long = 0L
)

private enum class PlaybackLoopMode(val label: String) {
    SEQUENTIAL("Tuần tự"),
    REPEAT_ALL("Lặp tất cả"),
    REPEAT_ONE("Lặp 1 bài"),
    SHUFFLE("Ngẫu nhiên")
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaViewerOverlay(
    session: MediaViewerSession,
    onClose: () -> Unit,
    onQueueTransfer: (FileItem, ClipboardMode) -> Unit
) {
    var index by remember(session) {
        mutableStateOf(session.initialIndex.coerceIn(0, (session.items.size - 1).coerceAtLeast(0)))
    }
    var barsVisible by remember(session) { mutableStateOf(true) }
    var isLocked by remember(session) { mutableStateOf(false) }
    var showUnlockHint by remember(session) { mutableStateOf(false) }
    var hintTrigger by remember(session) { mutableStateOf(0) }
    var loopMode by remember(session) { mutableStateOf(PlaybackLoopMode.REPEAT_ALL) }
    var bgPlayEnabled by remember(session) { mutableStateOf(session.kind == MediaKind.AUDIO) }
    var isVideoScrubbing by remember(session) { mutableStateOf(false) }
    var videoInteractTick by remember(session) { mutableStateOf(0) }
    var showInfoDialog by remember(session) { mutableStateOf(false) }
    val viewerCtx = LocalContext.current
    val pipCtrl = LocalPipController.current
    val inPip = pipCtrl.isInPip

    val current = session.items.getOrNull(index) ?: run {
        onClose()
        return
    }

    // Khóa nút quay lại khi đang bật chống bấm loạn
    BackHandler {
        if (showInfoDialog) {
            showInfoDialog = false
        } else if (isLocked) {
            hintTrigger++
        } else {
            onClose()
        }
    }

    // Tự ẩn nút mở khóa sau 2.5 giây mỗi khi chạm lúc đang khóa
    LaunchedEffect(isLocked, hintTrigger) {
        if (isLocked && hintTrigger > 0) {
            showUnlockHint = true
            delay(2500L)
            showUnlockHint = false
        } else if (!isLocked) {
            showUnlockHint = false
        }
    }

    // Tự ẩn thanh điều khiển video sau 3.5 giây nếu không khóa, không mở bảng thông tin và không đang rà thanh thời gian
    LaunchedEffect(session.kind, barsVisible, isLocked, inPip, isVideoScrubbing, showInfoDialog, videoInteractTick) {
        if (barsVisible && !isLocked && !inPip && !isVideoScrubbing && !showInfoDialog) {
            delay(1000L)
            if (!isVideoScrubbing && !isLocked && !inPip && !showInfoDialog) {
                barsVisible = false
            }
        }
    }

    // Ẩn / hiện thanh trạng thái + thanh điều hướng hệ thống (immersive mode)
    val view = LocalView.current
    val hideSystemBars = isLocked || !barsVisible
    DisposableEffect(view, hideSystemBars) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            val ctrl = WindowCompat.getInsetsController(window, view)
            ctrl.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hideSystemBars) {
                ctrl.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {}
    }

    // Trả lại thanh hệ thống khi đóng trình xem
    DisposableEffect(view) {
        onDispose {
            val window = view.context.findActivity()?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        when (session.kind) {
            MediaKind.IMAGE -> ImageViewerContent(
                items = session.items,
                uriMap = session.uriMap,
                currentIndex = index,
                item = current,
                contentUri = session.uriMap[current.path],
                isLocked = isLocked,
                modifier = Modifier.fillMaxSize(),
                onSingleTap = {
                    if (!isLocked) barsVisible = !barsVisible
                },
                onSwipePrev = {
                    if (!isLocked && session.items.size > 1) {
                        index = if (index > 0) index - 1 else session.items.lastIndex
                    }
                },
                onSwipeNext = {
                    if (!isLocked && session.items.size > 1) {
                        index = if (index < session.items.lastIndex) index + 1 else 0
                    }
                },
                onSwipeDismiss = {
                    if (!isLocked) onClose()
                }
            )
            MediaKind.VIDEO, MediaKind.AUDIO -> ExoMediaContent(
                items = session.items,
                uriMap = session.uriMap,
                currentIndex = index,
                initialPositionMs = session.initialPositionMs,
                isAudio = (session.kind == MediaKind.AUDIO),
                isLocked = isLocked,
                inPip = inPip,
                barsVisible = barsVisible,
                loopMode = loopMode,
                bgPlayEnabled = bgPlayEnabled,
                modifier = Modifier.fillMaxSize(),
                onIndexChanged = { newIdx ->
                    if (newIdx in session.items.indices) index = newIdx
                },
                onToggleBars = {
                    if (!isLocked && !inPip) {
                        barsVisible = !barsVisible
                        videoInteractTick++
                    }
                },
                onVideoInteract = { videoInteractTick++ },
                onVideoScrubbingChanged = { scrubbing ->
                    isVideoScrubbing = scrubbing
                    if (scrubbing) barsVisible = true
                },
                onAudioBackgroundTap = {
                    if (!isLocked) barsVisible = !barsVisible
                }
            )
        }

        // Thanh điều khiển trên cùng (ẩn khi chạm, khi khóa hoặc đang ở cửa sổ nổi PiP)
        if (barsVisible && !isLocked && !inPip) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color(0xCC000000))
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ViewerBtn("← Đóng", onClick = onClose)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = current.name,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${index + 1}/${session.items.size} • ${FileOps.formatSize(current.size)}",
                            color = Color(0xFFCBD5E1),
                            fontSize = 10.sp
                        )
                    }
                    if (session.items.size > 1) {
                        ViewerBtn("◀") {
                            index = if (index > 0) index - 1 else session.items.lastIndex
                        }
                        ViewerBtn("▶") {
                            index = if (index < session.items.lastIndex) index + 1 else 0
                        }
                    }
                    ViewerBtn("ⓘ", active = showInfoDialog) {
                        showInfoDialog = true
                        videoInteractTick++
                    }
                    ViewerBtn("🔒 Khóa") {
                        showInfoDialog = false
                        isLocked = true
                        barsVisible = false
                        hintTrigger++
                    }
                }

                if (session.kind == MediaKind.VIDEO || session.kind == MediaKind.AUDIO) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ViewerBtn(
                            label = "↻ ${loopMode.label}",
                            active = (loopMode != PlaybackLoopMode.SEQUENTIAL)
                        ) {
                            val vals = PlaybackLoopMode.entries
                            loopMode = vals[(loopMode.ordinal + 1) % vals.size]
                        }
                        ViewerBtn(
                            label = if (bgPlayEnabled) "Phát nền: BẬT" else "Phát nền: TẮT",
                            active = bgPlayEnabled
                        ) {
                            bgPlayEnabled = !bgPlayEnabled
                        }
                        if (session.kind == MediaKind.VIDEO) {
                            ViewerBtn(label = "⧉ Nổi") {
                                barsVisible = false
                                pipCtrl.enterPip()
                            }
                        }
                    }
                }
            }
        }

        // Hộp thoại thông tin chi tiết & SHA-256 cho ảnh/video/âm thanh đang xem
        if (showInfoDialog) {
            val contentUri = session.uriMap[current.path]
            val kindLabel = when (session.kind) {
                MediaKind.IMAGE -> "Ảnh"
                MediaKind.VIDEO -> "Đoạn phim"
                MediaKind.AUDIO -> "Âm thanh"
            }
            var mediaMeta by remember(current.path, contentUri) { mutableStateOf("Đang đọc thông số...") }
            var shaText by remember(current.path, contentUri) { mutableStateOf("Đang tính SHA-256...") }

            LaunchedEffect(current.path, contentUri) {
                val pair = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val meta = readMediaQuickMeta(viewerCtx, current, contentUri, session.kind)
                    val hash = computeMediaSha256(viewerCtx, current, contentUri)
                    meta to hash
                }
                mediaMeta = pair.first
                shaText = pair.second
            }

            val pathVal = remember(current.path, contentUri) {
                if (current.file.isFile) {
                    runCatching { current.file.canonicalPath }.getOrElse { current.path }
                } else {
                    current.path
                }
            }
            val infoFields = buildList {
                add(DetailCopyField("Tên", current.name))
                add(DetailCopyField("Loại", "$kindLabel (${index + 1}/${session.items.size})"))
                add(DetailCopyField("Đường dẫn", pathVal, mono = true))
                if (contentUri != null) {
                    add(DetailCopyField("URI", contentUri.toString(), mono = true))
                }
                if (mediaMeta.isNotBlank()) {
                    add(DetailCopyField("Thông số", mediaMeta))
                }
                add(DetailCopyField("Dung lượng", "${FileOps.formatSize(current.size)} (${current.size} bytes)"))
                add(DetailCopyField("Sửa đổi", FileOps.formatTime(current.lastModified)))
                add(DetailCopyField("SHA-256", shaText, mono = true))
            }
            ItemDetailCopyDialog(
                title = "Thông tin $kindLabel",
                fields = infoFields,
                onCopyItem = {
                    onQueueTransfer(current, ClipboardMode.COPY)
                },
                onMoveItem = {
                    onQueueTransfer(current, ClipboardMode.CUT)
                },
                onDismiss = {
                    showInfoDialog = false
                    videoInteractTick++
                }
            )
        }

        // Lớp phủ khóa chống bấm loạn: nuốt mọi thao tác chạm/vuốt/zoom
        if (isLocked && !inPip) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                val isNewDown = event.changes.any { it.pressed && !it.previousPressed }
                                event.changes.forEach { it.consume() }
                                if (isNewDown) {
                                    hintTrigger++
                                }
                            }
                        }
                    }
            )
            if (showUnlockHint) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(14.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xD90F172A))
                        .border(1.dp, Color(0xFF38BDF8), RoundedCornerShape(20.dp))
                        .combinedClickable(
                            onClick = { hintTrigger++ },
                            onLongClick = {
                                isLocked = false
                                barsVisible = true
                            }
                        )
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = "🔒 Giữ để mở khóa",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun ImageViewerContent(
    items: List<FileItem>,
    uriMap: Map<String, Uri>,
    currentIndex: Int,
    item: FileItem,
    contentUri: Uri?,
    isLocked: Boolean,
    modifier: Modifier,
    onSingleTap: () -> Unit,
    onSwipePrev: () -> Unit,
    onSwipeNext: () -> Unit,
    onSwipeDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val imageLoader = remember(context) {
        ImageLoader.Builder(context)
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .allowHardware(false)
            .components {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .build()
    }

    // Nap san anh ke tiep & truoc do de vuot chuyen tuc thi
    LaunchedEffect(currentIndex, items) {
        if (items.size > 1) {
            val neighbors = listOf(
                if (currentIndex < items.lastIndex) currentIndex + 1 else 0,
                if (currentIndex > 0) currentIndex - 1 else items.lastIndex
            ).distinct()
            for (ni in neighbors) {
                val nItem = items[ni]
                val req = ImageRequest.Builder(context)
                    .data(uriMap[nItem.path] ?: nItem.file)
                    .size(CoilSize(4096, 4096))
                    .precision(Precision.INEXACT)
                    .bitmapConfig(Bitmap.Config.ARGB_8888)
                    .allowHardware(false)
                    .build()
                imageLoader.enqueue(req)
            }
        }
    }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var imageIntrinsic by remember(item.path) { mutableStateOf(Size.Zero) }

    val scaleAnim = remember(item.path) { Animatable(1f) }
    val offXAnim = remember(item.path) { Animatable(0f) }
    val offYAnim = remember(item.path) { Animatable(0f) }

    val singleTapState by rememberUpdatedState(onSingleTap)
    val swipePrevState by rememberUpdatedState(onSwipePrev)
    val swipeNextState by rememberUpdatedState(onSwipeNext)
    val swipeDismissState by rememberUpdatedState(onSwipeDismiss)

    fun maxBounds(targetScale: Float): Pair<Float, Float> {
        val cw = containerSize.width.toFloat()
        val ch = containerSize.height.toFloat()
        if (cw <= 0f || ch <= 0f || targetScale <= 1f) return 0f to 0f
        val iw = imageIntrinsic.width
        val ih = imageIntrinsic.height
        val (fitW, fitH) = if (iw > 0f && ih > 0f) {
            val s = minOf(cw / iw, ch / ih)
            (iw * s) to (ih * s)
        } else {
            cw to ch
        }
        val maxX = ((fitW * targetScale - cw) * 0.5f).coerceAtLeast(0f)
        val maxY = ((fitH * targetScale - ch) * 0.5f).coerceAtLeast(0f)
        return maxX to maxY
    }

    fun clampOffset(x: Float, y: Float, s: Float): Offset {
        val (mx, my) = maxBounds(s)
        return Offset(x.coerceIn(-mx, mx), y.coerceIn(-my, my))
    }

    val springSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 460f
    )

    var lastTapMs by remember(item.path) { mutableStateOf(0L) }
    var lastTapPos by remember(item.path) { mutableStateOf(Offset.Zero) }
    var pendingSingleTap by remember(item.path) { mutableStateOf<Job?>(null) }

    val imageRequest = remember(item.path, contentUri) {
        ImageRequest.Builder(context)
            .data(contentUri ?: item.file)
            .size(CoilSize(4096, 4096))
            .precision(Precision.INEXACT)
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .allowHardware(false)
            .crossfade(false)
            .build()
    }

    Box(
        modifier = modifier
            .onSizeChanged { containerSize = it }
            .pointerInput(item.path, isLocked) {
                if (isLocked) return@pointerInput
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    val downTime = firstDown.uptimeMillis
                    val downPos = firstDown.position
                    var movedTotal = 0f
                    var wasMultiTouch = false
                    var dragAxis = 0 // 0=none, 1=horiz swipe, 2=vert dismiss
                    val velTracker = VelocityTracker()
                    velTracker.addPosition(firstDown.uptimeMillis, firstDown.position)

                    scope.launch {
                        scaleAnim.stop()
                        offXAnim.stop()
                        offYAnim.stop()
                    }

                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        val count = pressed.size
                        if (count >= 2) {
                            wasMultiTouch = true
                            pendingSingleTap?.cancel()
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            val curScale = scaleAnim.value
                            val nextScale = (curScale * zoomChange).coerceIn(0.85f, 8f)
                            val scaleRatio = if (curScale > 0f) nextScale / curScale else 1f

                            val centerX = containerSize.width * 0.5f
                            val centerY = containerSize.height * 0.5f
                            val focusX = centroid.x - centerX
                            val focusY = centroid.y - centerY

                            val rawX = (offXAnim.value - focusX) * scaleRatio + focusX + panChange.x
                            val rawY = (offYAnim.value - focusY) * scaleRatio + focusY + panChange.y
                            val clamped = if (nextScale > 1f) clampOffset(rawX, rawY, nextScale) else Offset.Zero

                            scope.launch {
                                scaleAnim.snapTo(nextScale)
                                offXAnim.snapTo(clamped.x)
                                offYAnim.snapTo(clamped.y)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (count == 1) {
                            val ch = pressed.first()
                            val delta = ch.position - ch.previousPosition
                            movedTotal += hypot(delta.x, delta.y)
                            velTracker.addPosition(ch.uptimeMillis, ch.position)

                            if (scaleAnim.value > 1.02f) {
                                val clamped = clampOffset(
                                    offXAnim.value + delta.x,
                                    offYAnim.value + delta.y,
                                    scaleAnim.value
                                )
                                scope.launch {
                                    offXAnim.snapTo(clamped.x)
                                    offYAnim.snapTo(clamped.y)
                                }
                                if (ch.positionChanged()) ch.consume()
                            } else if (!wasMultiTouch && movedTotal > 12f) {
                                pendingSingleTap?.cancel()
                                if (dragAxis == 0) {
                                    dragAxis = if (abs(ch.position.x - downPos.x) >= abs(ch.position.y - downPos.y)) 1 else 2
                                }
                                scope.launch {
                                    if (dragAxis == 1) {
                                        offXAnim.snapTo(offXAnim.value + delta.x)
                                        offYAnim.snapTo(0f)
                                    } else {
                                        offYAnim.snapTo(offYAnim.value + delta.y)
                                        offXAnim.snapTo(0f)
                                    }
                                }
                                if (ch.positionChanged()) ch.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    val upTime = SystemClock.uptimeMillis()
                    val vel = runCatching { velTracker.calculateVelocity() }.getOrNull()

                    if (!wasMultiTouch && movedTotal < 24f && (upTime - downTime) < 350L) {
                        val isDouble = (upTime - lastTapMs) < 280L &&
                            hypot(downPos.x - lastTapPos.x, downPos.y - lastTapPos.y) < 140f
                        if (isDouble) {
                            pendingSingleTap?.cancel()
                            lastTapMs = 0L
                            scope.launch {
                                if (scaleAnim.value > 1.05f) {
                                    launch { scaleAnim.animateTo(1f, springSpec) }
                                    launch { offXAnim.animateTo(0f, springSpec) }
                                    launch { offYAnim.animateTo(0f, springSpec) }
                                } else {
                                    val target = 2.8f
                                    val cx = containerSize.width * 0.5f
                                    val cy = containerSize.height * 0.5f
                                    val rawX = -(downPos.x - cx) * (target - 1f)
                                    val rawY = -(downPos.y - cy) * (target - 1f)
                                    val clamped = clampOffset(rawX, rawY, target)
                                    launch { scaleAnim.animateTo(target, springSpec) }
                                    launch { offXAnim.animateTo(clamped.x, springSpec) }
                                    launch { offYAnim.animateTo(clamped.y, springSpec) }
                                }
                            }
                        } else {
                            lastTapMs = upTime
                            lastTapPos = downPos
                            pendingSingleTap?.cancel()
                            pendingSingleTap = scope.launch {
                                delay(230L)
                                singleTapState()
                            }
                        }
                    } else if (scaleAnim.value < 1.02f) {
                        val dx = offXAnim.value
                        val dy = offYAnim.value
                        val vx = vel?.x ?: 0f
                        val vy = vel?.y ?: 0f
                        if (dragAxis == 1 && (abs(dx) > containerSize.width * 0.2f || abs(vx) > 900f)) {
                            if (dx < 0f || vx < -900f) swipeNextState() else swipePrevState()
                            scope.launch {
                                offXAnim.snapTo(0f)
                                offYAnim.snapTo(0f)
                                scaleAnim.snapTo(1f)
                            }
                        } else if (dragAxis == 2 && (abs(dy) > containerSize.height * 0.16f || abs(vy) > 1000f)) {
                            swipeDismissState()
                        } else {
                            scope.launch {
                                launch { scaleAnim.animateTo(1f, springSpec) }
                                launch { offXAnim.animateTo(0f, springSpec) }
                                launch { offYAnim.animateTo(0f, springSpec) }
                            }
                        }
                    } else {
                        // Da truot quan tinh muot co khoa bien khi dang phong to
                        val (mx, my) = maxBounds(scaleAnim.value)
                        val vx = vel?.x ?: 0f
                        val vy = vel?.y ?: 0f
                        scope.launch {
                            val decay = exponentialDecay<Float>(frictionMultiplier = 2.6f)
                            launch {
                                offXAnim.updateBounds(lowerBound = -mx, upperBound = mx)
                                offXAnim.animateDecay(vx, decay)
                                offXAnim.updateBounds(null, null)
                            }
                            launch {
                                offYAnim.updateBounds(lowerBound = -my, upperBound = my)
                                offYAnim.animateDecay(vy, decay)
                                offYAnim.updateBounds(null, null)
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val dismissRatio = if (scaleAnim.value <= 1.02f && containerSize.height > 0) {
            (abs(offYAnim.value) / (containerSize.height * 0.45f)).coerceIn(0f, 0.35f)
        } else 0f
        val visualScale = scaleAnim.value * (1f - dismissRatio * 0.4f)

        AsyncImage(
            model = imageRequest,
            imageLoader = imageLoader,
            contentDescription = item.name,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            onSuccess = { state ->
                imageIntrinsic = state.painter.intrinsicSize
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = visualScale,
                    scaleY = visualScale,
                    translationX = offXAnim.value,
                    translationY = offYAnim.value,
                    alpha = 1f - dismissRatio
                )
        )
    }
}

@AndroidOptIn(UnstableApi::class)
@Composable
private fun ExoMediaContent(
    items: List<FileItem>,
    uriMap: Map<String, Uri>,
    currentIndex: Int,
    initialPositionMs: Long = 0L,
    isAudio: Boolean,
    isLocked: Boolean,
    inPip: Boolean,
    barsVisible: Boolean,
    loopMode: PlaybackLoopMode,
    bgPlayEnabled: Boolean,
    modifier: Modifier,
    onIndexChanged: (Int) -> Unit,
    onToggleBars: () -> Unit,
    onVideoInteract: () -> Unit,
    onVideoScrubbingChanged: (Boolean) -> Unit,
    onAudioBackgroundTap: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(context) {
        ExoPlayer.Builder(context).build().apply {
            setHandleAudioBecomingNoisy(true)
        }
    }
    val toggleBarsState by rememberUpdatedState(onToggleBars)
    val indexCallback by rememberUpdatedState(onIndexChanged)
    val bgEnabledState by rememberUpdatedState(bgPlayEnabled)

    // Nạp nguyên playlist 1 lần khi mở phiên
    LaunchedEffect(items) {
        val mediaItems = items.map { MediaItem.fromUri(uriMap[it.path] ?: Uri.fromFile(it.file)) }
        player.setMediaItems(mediaItems, currentIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)), initialPositionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = true
    }

    // Đồng bộ khi người dùng bấm nút ◀ / ▶ trên thanh trên cùng
    LaunchedEffect(currentIndex) {
        if (currentIndex in items.indices && player.currentMediaItemIndex != currentIndex) {
            player.seekToDefaultPosition(currentIndex)
            player.playWhenReady = true
        }
    }

    // Áp dụng chế độ lặp / ngẫu nhiên
    LaunchedEffect(loopMode) {
        when (loopMode) {
            PlaybackLoopMode.SEQUENTIAL -> {
                player.shuffleModeEnabled = false
                player.repeatMode = Player.REPEAT_MODE_OFF
            }
            PlaybackLoopMode.REPEAT_ALL -> {
                player.shuffleModeEnabled = false
                player.repeatMode = Player.REPEAT_MODE_ALL
            }
            PlaybackLoopMode.REPEAT_ONE -> {
                player.shuffleModeEnabled = false
                player.repeatMode = Player.REPEAT_MODE_ONE
            }
            PlaybackLoopMode.SHUFFLE -> {
                player.shuffleModeEnabled = true
                player.repeatMode = Player.REPEAT_MODE_ALL
            }
        }
    }

    // Bật / tắt dịch vụ giữ nhịp phát nền
    val curItem = items.getOrNull(currentIndex)
    LaunchedEffect(bgPlayEnabled, curItem?.name) {
        if (bgPlayEnabled) {
            MediaKeepAliveService.start(context, curItem?.name ?: "Đang phát")
        } else {
            MediaKeepAliveService.stop(context)
        }
    }

    // Lắng nghe chuyển bài tự động từ ExoPlayer
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = player.currentMediaItemIndex
                if (idx in items.indices) {
                    indexCallback(idx)
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            MediaKeepAliveService.stop(context)
            player.release()
        }
    }

    // Nếu TẮT phát nền thì tự tạm dừng khi màn hình tắt / rời app
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !bgEnabledState) {
                player.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (isAudio && curItem != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(curItem.path) {
                        detectTapGestures(onTap = { onAudioBackgroundTap() })
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 120.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("♪", color = Color(0xFF38BDF8), fontSize = 54.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = curItem.name,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = curItem.file.parent ?: "",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = isAudio && !isLocked && !inPip
                    controllerShowTimeoutMs = 0
                    controllerHideOnTouch = false
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
                if (!isAudio || isLocked || inPip) {
                    if (view.useController) {
                        view.useController = false
                        view.hideController()
                    }
                } else {
                    if (!view.useController) {
                        view.useController = true
                        view.showController()
                    }
                }
            },
            modifier = if (isAudio) {
                Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            } else {
                Modifier.fillMaxSize()
            }
        )

        // Chế độ Video: chạm để ẩn/hiện bar, vuốt trái/phải để tua ngược/trước 10s
        if (!isAudio && !isLocked && !inPip) {
            var swipeHint by remember { mutableStateOf("") }
            LaunchedEffect(swipeHint) {
                if (swipeHint.isNotEmpty()) {
                    delay(750L)
                    swipeHint = ""
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { toggleBarsState() })
                    }
                    .pointerInput(player) {
                        var dragSum = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { dragSum = 0f },
                            onHorizontalDrag = { _, dragAmount -> dragSum += dragAmount },
                            onDragEnd = {
                                if (kotlin.math.abs(dragSum) > 65f) {
                                    val deltaMs = if (dragSum > 0f) 10_000L else -10_000L
                                    val dur = player.duration.coerceAtLeast(0L)
                                    val target = (player.currentPosition + deltaMs).coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
                                    player.seekTo(target)
                                    swipeHint = if (deltaMs > 0L) "⏩ +10s" else "⏪ -10s"
                                    onVideoInteract()
                                }
                            }
                        )
                    }
            ) {
                if (swipeHint.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xB3000000))
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(swipeHint, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (curItem != null) {
                VideoScrubController(
                    player = player,
                    item = curItem,
                    contentUri = uriMap[curItem.path],
                    visible = barsVisible,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    onUserInteract = onVideoInteract,
                    onScrubbingChanged = onVideoScrubbingChanged
                )
            }
        }
    }
}

@Composable
private fun ViewerBtn(label: String, active: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) Color(0xFF0284C7) else Color(0xFF334155))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

private fun formatMediaMetaDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(java.util.Locale.US, "%02d:%02d", m, s)
    }
}

private fun readMediaQuickMeta(
    context: Context,
    item: FileItem,
    contentUri: Uri?,
    kind: MediaKind
): String {
    if (kind == MediaKind.IMAGE) {
        return runCatching {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (item.file.isFile && item.file.canRead()) {
                android.graphics.BitmapFactory.decodeFile(item.file.path, opts)
            } else if (contentUri != null) {
                context.contentResolver.openInputStream(contentUri)?.use { inp ->
                    android.graphics.BitmapFactory.decodeStream(inp, null, opts)
                }
            }
            val w = opts.outWidth
            val h = opts.outHeight
            val mime = opts.outMimeType ?: ""
            buildString {
                if (w > 0 && h > 0) append("${w} × ${h} px")
                if (mime.isNotBlank()) {
                    if (isNotEmpty()) append(" • ")
                    append(mime)
                }
            }.ifBlank { "Không đọc được độ phân giải" }
        }.getOrElse { "Không đọc được thông số" }
    }
    val mmr = android.media.MediaMetadataRetriever()
    return try {
        if (item.file.isFile && item.file.canRead()) {
            mmr.setDataSource(item.file.path)
        } else if (contentUri != null) {
            mmr.setDataSource(context, contentUri)
        } else {
            return "Không có nguồn đọc thông số"
        }
        val w = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val h = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val dur = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val mime = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: ""
        buildString {
            if (w > 0 && h > 0) append("${w} × ${h} px")
            if (dur > 0L) {
                if (isNotEmpty()) append(" • ")
                append("Thời lượng ${formatMediaMetaDuration(dur)}")
            }
            if (mime.isNotBlank()) {
                if (isNotEmpty()) append(" • ")
                append(mime)
            }
        }.ifBlank { "Không đọc được thông số" }
    } catch (_: Throwable) {
        "Không đọc được thông số"
    } finally {
        runCatching { mmr.release() }
    }
}

private fun computeMediaSha256(
    context: Context,
    item: FileItem,
    contentUri: Uri?
): String {
    if (item.file.isFile && item.file.canRead()) {
        return FileOps.computeSha256(item.file).getOrElse { "Lỗi: ${it.message}" }
    }
    if (contentUri != null) {
        return runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            context.contentResolver.openInputStream(contentUri)?.use { inp ->
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            } ?: return "Không mở được luồng đọc"
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrElse { "Lỗi: ${it.message}" }
    }
    return "(Không đọc trực tiếp được tệp)"
}
