package dev.bosz.localfm

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

private class VideoFrameScrubber(
    context: Context,
    private val file: File,
    private val contentUri: Uri?
) {
    private val appCtx = context.applicationContext
    private val cache = object : LruCache<Long, Bitmap>(28 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val storyboardLock = Any()
    private val storyboard = TreeMap<Long, Bitmap>()

    private val liveLock = Any()
    private var liveRetriever: MediaMetadataRetriever? = null
    private var liveInitAttempted = false

    private val prebuildLock = Any()
    private var prebuildRetriever: MediaMetadataRetriever? = null

    private val liveExec = Executors.newSingleThreadExecutor()
    private val prebuildExec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val released = AtomicBoolean(false)
    private val scrubbingActive = AtomicBoolean(false)
    private val prebuildStarted = AtomicBoolean(false)
    private val pendingBucketMs = AtomicLong(-1L)
    private val liveWorkerRunning = AtomicBoolean(false)

    @Volatile
    private var latestCallback: ((Bitmap?) -> Unit)? = null

    init {
        // Mở nóng ống giải mã chính ngay khi vào video để chạm lần đầu không bị khựng
        liveExec.execute { ensureLiveRetriever() }
    }

    private fun openRetriever(): MediaMetadataRetriever? = runCatching {
        MediaMetadataRetriever().apply {
            if (contentUri != null) {
                setDataSource(appCtx, contentUri)
            } else {
                setDataSource(file.path)
            }
        }
    }.getOrNull()

    private fun ensureLiveRetriever(): MediaMetadataRetriever? = synchronized(liveLock) {
        if (released.get()) return null
        if (!liveInitAttempted) {
            liveInitAttempted = true
            liveRetriever = openRetriever()
        }
        liveRetriever
    }

    private fun decodeWith(r: MediaMetadataRetriever, timeMs: Long, w: Int, h: Int): Bitmap? {
        val timeUs = timeMs.coerceAtLeast(0L) * 1000L
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            } else {
                r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        }.getOrNull()
    }

    private fun stepOf(durationMs: Long): Long = when {
        durationMs <= 60_000L -> 500L
        durationMs <= 300_000L -> 1_000L
        durationMs <= 1_200_000L -> 1_500L
        else -> 2_500L
    }

    private fun bucketOf(timeMs: Long, durationMs: Long): Long {
        val step = stepOf(durationMs)
        return (timeMs.coerceAtLeast(0L) / step) * step
    }

    fun setScrubbing(active: Boolean) {
        scrubbingActive.set(active)
    }

    // Dựng ngầm ~28 khung mẫu rải đều cả clip để vuốt tới đâu có ảnh 0ms tới đó
    fun startPrebuild(durationMs: Long) {
        if (durationMs <= 0L || released.get()) return
        if (!prebuildStarted.compareAndSet(false, true)) return
        prebuildExec.execute {
            val r = synchronized(prebuildLock) {
                if (released.get()) return@execute
                openRetriever().also { prebuildRetriever = it }
            } ?: return@execute

            val samples = when {
                durationMs < 10_000L -> 10
                durationMs < 60_000L -> 20
                else -> 28
            }
            val interval = (durationMs / samples).coerceAtLeast(400L)
            for (i in 0 until samples) {
                if (released.get()) break
                // Tạm nhường bộ giải mã nếu người dùng đang kéo tay trên thanh tua
                while (scrubbingActive.get() && !released.get()) {
                    try {
                        Thread.sleep(50L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                if (released.get()) break
                val tMs = (i * interval).coerceAtMost((durationMs - 200L).coerceAtLeast(0L))
                val bmp = synchronized(prebuildLock) {
                    if (released.get()) null else decodeWith(r, tMs, 240, 135)
                }
                if (bmp != null && !released.get()) {
                    synchronized(storyboardLock) {
                        storyboard[tMs] = bmp
                    }
                }
            }
            synchronized(prebuildLock) {
                runCatching { prebuildRetriever?.release() }
                prebuildRetriever = null
            }
        }
    }

    // Lấy khung hình tức thì (0ms) từ RAM cache hoặc cuộn phim mẫu gần nhất
    fun getInstantFrame(timeMs: Long, durationMs: Long): Bitmap? {
        val bucket = bucketOf(timeMs, durationMs)
        cache.get(bucket)?.let { if (!it.isRecycled) return it }
        synchronized(storyboardLock) {
            if (storyboard.isEmpty()) return null
            val floor = storyboard.floorEntry(timeMs)
            val ceil = storyboard.ceilingEntry(timeMs)
            val pick = when {
                floor == null -> ceil
                ceil == null -> floor
                abs(timeMs - floor.key) <= abs(ceil.key - timeMs) -> floor
                else -> ceil
            }
            val bmp = pick?.value
            return if (bmp != null && !bmp.isRecycled) bmp else null
        }
    }

    // Yêu cầu ống giải mã chính tinh chỉnh đúng khung hình tại điểm dừng (bỏ qua mốc cũ ở giữa)
    fun requestExactFrame(timeMs: Long, durationMs: Long, onReady: (Bitmap?) -> Unit) {
        if (released.get()) return
        val bucket = bucketOf(timeMs, durationMs)
        cache.get(bucket)?.let { hit ->
            if (!hit.isRecycled) {
                onReady(hit)
                return
            }
        }
        latestCallback = onReady
        pendingBucketMs.set(bucket)
        if (liveWorkerRunning.compareAndSet(false, true)) {
            liveExec.execute { drainLiveLoop() }
        }
    }

    private fun drainLiveLoop() {
        try {
            while (!released.get()) {
                val targetMs = pendingBucketMs.getAndSet(-1L)
                if (targetMs < 0L) break

                val cached = cache.get(targetMs)
                if (cached != null && !cached.isRecycled) {
                    val cb = latestCallback
                    main.post { if (!released.get()) cb?.invoke(cached) }
                    continue
                }

                val r = ensureLiveRetriever() ?: continue
                val bmp = synchronized(liveLock) {
                    if (released.get()) null else decodeWith(r, targetMs, 280, 158)
                }
                if (bmp != null && !released.get()) {
                    cache.put(targetMs, bmp)
                    synchronized(storyboardLock) {
                        if (storyboard.size < 96) {
                            storyboard[targetMs] = bmp
                        }
                    }
                    if (pendingBucketMs.get() < 0L) {
                        val cb = latestCallback
                        main.post { if (!released.get()) cb?.invoke(bmp) }
                    }
                }
            }
        } finally {
            liveWorkerRunning.set(false)
            if (!released.get() && pendingBucketMs.get() >= 0L && liveWorkerRunning.compareAndSet(false, true)) {
                liveExec.execute { drainLiveLoop() }
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        scrubbingActive.set(false)
        latestCallback = null
        pendingBucketMs.set(-1L)
        liveExec.execute {
            synchronized(liveLock) {
                runCatching { liveRetriever?.release() }
                liveRetriever = null
            }
            cache.evictAll()
        }
        prebuildExec.execute {
            synchronized(prebuildLock) {
                runCatching { prebuildRetriever?.release() }
                prebuildRetriever = null
            }
            synchronized(storyboardLock) {
                storyboard.clear()
            }
        }
        liveExec.shutdown()
        prebuildExec.shutdown()
    }
}

private fun formatMediaTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", m, s)
    }
}

@Composable
fun VideoScrubController(
    player: ExoPlayer,
    item: FileItem,
    contentUri: Uri?,
    visible: Boolean,
    modifier: Modifier = Modifier,
    onUserInteract: () -> Unit,
    onScrubbingChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    val scrubber = remember(item.path, contentUri) {
        VideoFrameScrubber(context, item.file, contentUri)
    }
    DisposableEffect(scrubber) {
        onDispose { scrubber.release() }
    }

    var isPlaying by remember(player) { mutableStateOf(player.isPlaying) }
    var durationMs by remember(item.path) { mutableStateOf(player.duration.coerceAtLeast(0L)) }
    var positionMs by remember(item.path) { mutableStateOf(player.currentPosition.coerceAtLeast(0L)) }

    var isScrubbing by remember(item.path) { mutableStateOf(false) }
    var scrubMs by remember(item.path) { mutableStateOf(0L) }
    var scrubFraction by remember(item.path) { mutableStateOf(0f) }
    var previewBitmap by remember(item.path) { mutableStateOf<Bitmap?>(null) }
    var trackWidthPx by remember { mutableStateOf(1) }

    val onInteractState by rememberUpdatedState(onUserInteract)
    val onScrubState by rememberUpdatedState(onScrubbingChanged)

    // Ngay khi biết tổng thời lượng video thì dựng ngầm cuộn phim mẫu
    LaunchedEffect(scrubber, durationMs) {
        if (durationMs > 0L) {
            scrubber.startPrebuild(durationMs)
        }
    }

    // Cập nhật trạng thái phát & đồng hồ mỗi 250ms
    LaunchedEffect(player, item.path) {
        while (true) {
            isPlaying = player.isPlaying
            val d = player.duration
            if (d > 0L) durationMs = d
            if (!isScrubbing) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
            }
            delay(250L)
        }
    }

    if (!visible && !isScrubbing) return

    val displayMs = if (isScrubbing) scrubMs else positionMs
    val progress = if (durationMs > 0L) {
        (displayMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val previewWidthDp = 160.dp
    val previewHeightDp = 90.dp
    val previewWidthPx = with(density) { previewWidthDp.roundToPx() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xCC000000))
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Ô khung hình nổi chạy mượt theo đầu ngón tay khi đang rà
        if (isScrubbing) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(previewHeightDp + 8.dp)
            ) {
                val maxOffset = (trackWidthPx - previewWidthPx).coerceAtLeast(0)
                val rawX = (scrubFraction * trackWidthPx - previewWidthPx / 2f).roundToInt()
                val clampedX = rawX.coerceIn(0, maxOffset)

                Box(
                    modifier = Modifier
                        .offset { IntOffset(clampedX, 0) }
                        .width(previewWidthDp)
                        .height(previewHeightDp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0F172A))
                        .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = previewBitmap
                    if (bmp != null && !bmp.isRecycled) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("Đang lấy khung...", color = Color(0xFF94A3B8), fontSize = 11.sp)
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 4.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xCC000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = formatMediaTime(scrubMs),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        // Hàng mốc thời gian
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatMediaTime(displayMs),
                color = if (isScrubbing) Color(0xFF38BDF8) else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = formatMediaTime(durationMs),
                color = Color(0xFFCBD5E1),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        // Thanh kéo tua có vùng chạm cao 30dp để rà tay mượt
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
                .pointerInput(item.path, durationMs) {
                    if (durationMs <= 0L) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val w = trackWidthPx.coerceAtLeast(1)
                        var frac = (down.position.x / w.toFloat()).coerceIn(0f, 1f)
                        var targetMs = (frac * durationMs).toLong()

                        isScrubbing = true
                        scrubber.setScrubbing(true)
                        scrubFraction = frac
                        scrubMs = targetMs
                        onScrubState(true)
                        onInteractState()

                        scrubber.getInstantFrame(targetMs, durationMs)?.let { previewBitmap = it }
                        scrubber.requestExactFrame(targetMs, durationMs) { bmp ->
                            if (isScrubbing && bmp != null) previewBitmap = bmp
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            frac = (change.position.x / w.toFloat()).coerceIn(0f, 1f)
                            targetMs = (frac * durationMs).toLong()
                            scrubFraction = frac
                            scrubMs = targetMs
                            // 0ms: đổi ngay sang khung gần nhất trong cuộn phim mẫu
                            scrubber.getInstantFrame(targetMs, durationMs)?.let { previewBitmap = it }
                            // Song song tinh chỉnh khung chính xác nếu tay dừng lại
                            scrubber.requestExactFrame(targetMs, durationMs) { bmp ->
                                if (isScrubbing && bmp != null) previewBitmap = bmp
                            }
                        }

                        player.seekTo(targetMs)
                        positionMs = targetMs
                        isScrubbing = false
                        scrubber.setScrubbing(false)
                        onScrubState(false)
                        onInteractState()
                    }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF475569))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF38BDF8))
            )
            val thumbSizePx = with(density) { (if (isScrubbing) 16.dp else 12.dp).roundToPx() }
            val thumbX = (progress * trackWidthPx - thumbSizePx / 2f).roundToInt()
                .coerceIn(0, (trackWidthPx - thumbSizePx).coerceAtLeast(0))
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbX, 0) }
                    .size(if (isScrubbing) 16.dp else 12.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .border(1.5.dp, Color(0xFF38BDF8), CircleShape)
            )
        }

        // Hàng nút điều khiển: Tua lùi 10s • Phát/Tạm dừng • Tua tới 10s
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ScrubActionBtn("« 10s") {
                val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                player.seekTo(target)
                positionMs = target
                onInteractState()
            }
            Spacer(Modifier.width(16.dp))
            ScrubActionBtn(if (isPlaying) "❚❚ Tạm dừng" else "▶ Phát", primary = true) {
                if (player.isPlaying) {
                    player.pause()
                    isPlaying = false
                } else {
                    if (player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0L)
                    }
                    player.play()
                    isPlaying = true
                }
                onInteractState()
            }
            Spacer(Modifier.width(16.dp))
            ScrubActionBtn("10s »") {
                val maxMs = if (durationMs > 0L) durationMs else Long.MAX_VALUE
                val target = (player.currentPosition + 10_000L).coerceAtMost(maxMs)
                player.seekTo(target)
                positionMs = target
                onInteractState()
            }
        }
    }
}

@Composable
private fun ScrubActionBtn(label: String, primary: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (primary) Color(0xFF0284C7) else Color(0xFF334155))
            .clickable(onClick = onClick)
            .padding(horizontal = if (primary) 18.dp else 12.dp, vertical = 7.dp)
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}
