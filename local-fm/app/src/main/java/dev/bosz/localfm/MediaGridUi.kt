package dev.bosz.localfm
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.defaultMinSize

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.ThumbnailUtils
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

private val GridCardDark: Color get() = FmTheme.c.surface
private val GridTileBg: Color get() = FmTheme.c.surfaceElevated
private val GridThumbBg: Color get() = FmTheme.c.thumbBg
private val GridThumbBorder: Color get() = FmTheme.c.border
private val GridAccentBlue: Color get() = FmTheme.c.accent
private val GridTextMain: Color get() = FmTheme.c.textMain
private val GridTextSub: Color get() = FmTheme.c.textSub
private val GridDangerRed: Color get() = FmTheme.c.danger

data class FileSelectionController(
    val selectedPaths: Set<String> = emptySet(),
    val onToggle: (FileItem) -> Unit = {}
)

val LocalFileSelection = staticCompositionLocalOf { FileSelectionController() }

enum class DisplayMode(val label: String, val shortLabel: String, val columns: Int) {
    LIST("Liệt kê (Danh sách)", "Liệt kê", 1),
    GRID_LARGE("Lưới To (2 cột)", "Lưới 2", 2),
    GRID_MEDIUM("Lưới Trung bình (3 cột)", "Lưới 3", 3),
    GRID_SMALL("Lưới Nhỏ (4 cột)", "Lưới 4", 4)
}

fun stepGridZoom(current: DisplayMode, zoomIn: Boolean): DisplayMode = when (current) {
    DisplayMode.LIST -> DisplayMode.LIST
    DisplayMode.GRID_LARGE -> if (zoomIn) DisplayMode.GRID_LARGE else DisplayMode.GRID_MEDIUM
    DisplayMode.GRID_MEDIUM -> if (zoomIn) DisplayMode.GRID_LARGE else DisplayMode.GRID_SMALL
    DisplayMode.GRID_SMALL -> if (zoomIn) DisplayMode.GRID_MEDIUM else DisplayMode.GRID_SMALL
}

private data class FolderAlbum(
    val folderPath: String,
    val folderName: String,
    val items: List<FileItem>,
    val coverItem: FileItem?
)

private data class MediaTimeGroup(
    val key: String,
    val label: String,
    val items: List<FileItem>
) {
    val coverItem: FileItem? get() = items.firstOrNull()
}

internal object VideoThumbCache {
    private const val DISK_MAX_BYTES = 32L * 1024L * 1024L
    private const val DISK_MAX_FILES = 600
    private val diskWrites = java.util.concurrent.atomic.AtomicInteger(0)

    private val cache = object : LruCache<String, Bitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val failed = Collections.synchronizedSet(HashSet<String>())
    private val inFlight = Collections.synchronizedMap(HashMap<String, MutableList<(Bitmap?) -> Unit>>())
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    fun getCached(path: String): Bitmap? = cache.get(path)

    fun trimMemory() {
        cache.evictAll()
        failed.clear()
    }

    private fun pruneDiskCacheIfNeeded(dir: File) {
        val n = diskWrites.incrementAndGet()
        if (n != 1 && n % 40 != 0) return
        runCatching {
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            var totalBytes = files.sumOf { it.length() }
            if (files.size <= DISK_MAX_FILES && totalBytes <= DISK_MAX_BYTES) return
            val targetFiles = (DISK_MAX_FILES * 8) / 10
            val targetBytes = (DISK_MAX_BYTES * 8L) / 10L
            val sorted = files.sortedBy { it.lastModified() }
            var remaining = files.size
            for (f in sorted) {
                if (remaining <= targetFiles && totalBytes <= targetBytes) break
                val sz = f.length()
                if (f.delete()) {
                    totalBytes -= sz
                    remaining--
                }
            }
        }
    }

    private fun diskFile(context: Context, file: File): File {
        val dir = File(context.cacheDir, "vthumbs")
        if (!dir.exists()) dir.mkdirs()
        val sig = "${file.path}_${file.length()}_${file.lastModified()}"
        val h = sig.hashCode().toUInt().toString(16)
        return File(dir, "vt_${h}.jpg")
    }

    fun load(context: Context, file: File, uri: android.net.Uri? = null, retryFailed: Boolean = false, onReady: (Bitmap?) -> Unit) {
        val key = file.path
        cache.get(key)?.let {
            onReady(it)
            return
        }
        if (retryFailed) failed.remove(key)
        if (failed.contains(key)) {
            onReady(null)
            return
        }
        synchronized(inFlight) {
            val waiters = inFlight[key]
            if (waiters != null) {
                waiters.add(onReady)
                return
            }
            inFlight[key] = mutableListOf(onReady)
        }
        val appCtx = context.applicationContext
        pool.execute {
            val dFile = diskFile(appCtx, file)
            var bmp: Bitmap? = null
            if (dFile.isFile && dFile.length() > 0L) {
                bmp = runCatching { BitmapFactory.decodeFile(dFile.path) }.getOrNull()
                if (bmp != null) {
                    runCatching { dFile.setLastModified(System.currentTimeMillis()) }
                }
            }
            if (bmp == null) {
                if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    bmp = runCatching {
                        appCtx.contentResolver.loadThumbnail(uri, Size(320, 320), null)
                    }.getOrNull()
                }
                if (bmp == null) {
                    bmp = runCatching {
                        if (uri != null) {
                            val mmr = android.media.MediaMetadataRetriever()
                            try {
                                mmr.setDataSource(appCtx, uri)
                                mmr.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            } finally {
                                mmr.release()
                            }
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ThumbnailUtils.createVideoThumbnail(file, Size(320, 320), null)
                        } else {
                            @Suppress("DEPRECATION")
                            ThumbnailUtils.createVideoThumbnail(file.path, MediaStore.Images.Thumbnails.MINI_KIND)
                        }
                    }.getOrNull()
                }
                if (bmp != null) {
                    runCatching {
                        dFile.outputStream().use { out ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 78, out)
                        }
                        dFile.parentFile?.let { pruneDiskCacheIfNeeded(it) }
                    }
                }
            }
            if (bmp != null) {
                cache.put(key, bmp)
            } else {
                failed.add(key)
            }
            val callbacks = synchronized(inFlight) { inFlight.remove(key) ?: emptyList() }
            main.post {
                callbacks.forEach { cb -> cb(bmp) }
            }
        }
    }
}

internal fun Modifier.gridPinchZoom(
    enabled: Boolean,
    onPinchZoom: (Boolean) -> Unit
): Modifier {
    if (!enabled) return this
    return pointerInput(onPinchZoom) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var accZoom = 1f
            do {
                val event = awaitPointerEvent()
                val pressedCount = event.changes.count { it.pressed }
                if (pressedCount >= 2) {
                    val zoom = event.calculateZoom()
                    if (abs(zoom - 1f) > 0.008f) {
                        accZoom *= zoom
                        event.changes.forEach { it.consume() }
                        if (accZoom >= 1.18f) {
                            onPinchZoom(true)
                            accZoom = 1f
                        } else if (accZoom <= 0.84f) {
                            onPinchZoom(false)
                            accZoom = 1f
                        }
                    }
                } else {
                    accZoom = 1f
                }
            } while (event.changes.any { it.pressed })
        }
    }
}

private object ApkIconCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val failed = Collections.synchronizedSet(HashSet<String>())
    private val inFlight = Collections.synchronizedMap(HashMap<String, MutableList<(Bitmap?) -> Unit>>())
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun getCached(path: String): Bitmap? = cache.get(path)

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val w = drawable.intrinsicWidth.coerceIn(64, 192)
        val h = drawable.intrinsicHeight.coerceIn(64, 192)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }

    fun load(context: Context, file: File, onReady: (Bitmap?) -> Unit) {
        val key = "${file.path}_${file.lastModified()}"
        cache.get(key)?.let {
            onReady(it)
            return
        }
        if (failed.contains(key)) {
            onReady(null)
            return
        }
        synchronized(inFlight) {
            val waiters = inFlight[key]
            if (waiters != null) {
                waiters.add(onReady)
                return
            }
            inFlight[key] = mutableListOf(onReady)
        }
        val appCtx = context.applicationContext
        pool.execute {
            val bmp = runCatching {
                val pm = appCtx.packageManager
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageArchiveInfo(file.path, 0)
                val appInfo = pkgInfo?.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = file.path
                    appInfo.publicSourceDir = file.path
                    val icon = appInfo.loadIcon(pm)
                    drawableToBitmap(icon)
                } else null
            }.getOrNull()
            if (bmp != null) cache.put(key, bmp) else failed.add(key)
            val cbs = synchronized(inFlight) { inFlight.remove(key) ?: emptyList() }
            main.post { cbs.forEach { it(bmp) } }
        }
    }
}

data class AppFolderMeta(
    val packageName: String,
    val label: String,
    val icon: Bitmap
)

object AppFolderIconCache {
    private val cache = object : LruCache<String, AppFolderMeta>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: AppFolderMeta): Int = value.icon.byteCount.coerceAtLeast(4096)
    }
    private val notFound = Collections.synchronizedSet(HashSet<String>())
    private val inFlight = Collections.synchronizedMap(HashMap<String, MutableList<(AppFolderMeta?) -> Unit>>())
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var labelIndex: Map<String, String>? = null
    private val indexLock = Any()

    private val genericFolderNames = setOf(
        "android", "data", "obb", "media", "download", "downloads", "documents", "document",
        "dcim", "pictures", "picture", "movies", "movie", "music", "audio", "video", "videos",
        "images", "image", "photos", "photo", "alarms", "ringtones", "notifications", "podcasts",
        "audiobooks", "recordings", "screenshots", "camera", "cache", "files", "file", "backup",
        "backups", "temp", "tmp", "log", "logs", "bin", "lib", "etc", "usr", "var", "home",
        "src", "app", "build", "config", "configs", "fonts", "themes", "wallpapers", "none"
    )

    private val knownFolderAliases = mapOf(
        "telegram" to listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"),
        "zalo" to listOf("com.zing.zalo"),
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "facebook" to listOf("com.facebook.katana"),
        "messenger" to listOf("com.facebook.orca"),
        "instagram" to listOf("com.instagram.android"),
        "tiktok" to listOf("com.ss.android.ugc.trill", "com.zhiliaoapp.musically"),
        "capcut" to listOf("com.lemon.lvoverseas"),
        "termux" to listOf("com.termux"),
        "viber" to listOf("com.viber.voip"),
        "line" to listOf("jp.naver.line.android"),
        "shopee" to listOf("com.shopee.vn"),
        "lazada" to listOf("com.lazada.android"),
        "grab" to listOf("com.grabtaxi.passenger"),
        "spotify" to listOf("com.spotify.music"),
        "youtube" to listOf("com.google.android.youtube"),
        "chrome" to listOf("com.android.chrome"),
        "firefox" to listOf("org.mozilla.firefox"),
        "snapseed" to listOf("com.niksoftware.snapseed"),
        "picsart" to listOf("com.picsart.studio"),
        "canva" to listOf("com.canva.editor"),
        "mt2" to listOf("bin.mt.plus", "bin.mt.plus.canary"),
        "shizuku" to listOf("moe.shizuku.privileged.api")
    )

    fun getCached(folderName: String): AppFolderMeta? = cache.get(folderName)
    fun isKnownMiss(folderName: String): Boolean = notFound.contains(folderName)

    private fun looksLikePackage(name: String): Boolean {
        if (name.length < 4 || name.length > 140) return false
        if (!name.contains('.') || name.startsWith('.') || name.endsWith('.')) return false
        if (name.contains(' ') || name.contains('/')) return false
        for (ch in name) {
            val ok = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '.' || ch == '_' || ch == '-'
            if (!ok) return false
        }
        return true
    }

    private fun drawableToIconBitmap(drawable: Drawable): Bitmap {
        val target = 96
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val b = drawable.bitmap
            if (b.width <= 128 && b.height <= 128) return b
            return Bitmap.createScaledBitmap(b, target, target, true)
        }
        val bmp = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        drawable.setBounds(0, 0, target, target)
        drawable.draw(canvas)
        return bmp
    }

    private fun getOrBuildLabelIndex(context: Context): Map<String, String> {
        labelIndex?.let { return it }
        synchronized(indexLock) {
            labelIndex?.let { return it }
            val map = HashMap<String, String>()
            runCatching {
                val pm = context.packageManager
                @Suppress("DEPRECATION")
                val apps = pm.getInstalledApplications(0)
                for (ai in apps) {
                    val lbl = runCatching { pm.getApplicationLabel(ai)?.toString()?.trim() }.getOrNull()
                    if (!lbl.isNullOrEmpty() && lbl.length >= 3) {
                        val key = lbl.lowercase(Locale.ROOT)
                        if (key !in genericFolderNames && !map.containsKey(key)) {
                            map[key] = ai.packageName
                        }
                    }
                }
            }
            labelIndex = map
            return map
        }
    }

    private fun resolveApp(context: Context, folderName: String): AppFolderMeta? {
        val pm = context.packageManager
        fun tryPkg(pkg: String): AppFolderMeta? = runCatching {
            @Suppress("DEPRECATION")
            val ai = pm.getApplicationInfo(pkg, 0)
            val icon = drawableToIconBitmap(pm.getApplicationIcon(ai))
            val lbl = pm.getApplicationLabel(ai)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
            AppFolderMeta(packageName = pkg, label = lbl, icon = icon)
        }.getOrNull()

        if (looksLikePackage(folderName)) {
            return tryPkg(folderName)
        }
        val lower = folderName.trim().lowercase(Locale.ROOT)
        if (lower.length < 3 || lower in genericFolderNames) return null

        knownFolderAliases[lower]?.forEach { pkg ->
            tryPkg(pkg)?.let { return it }
        }
        val byLabel = getOrBuildLabelIndex(context)[lower]
        if (byLabel != null) {
            tryPkg(byLabel)?.let { return it }
        }
        return null
    }

    fun load(context: Context, folderName: String, onReady: (AppFolderMeta?) -> Unit) {
        if (folderName.isBlank()) {
            onReady(null)
            return
        }
        cache.get(folderName)?.let {
            onReady(it)
            return
        }
        if (notFound.contains(folderName)) {
            onReady(null)
            return
        }
        val lower = folderName.trim().lowercase(Locale.ROOT)
        if (!looksLikePackage(folderName) && (lower.length < 3 || lower in genericFolderNames)) {
            notFound.add(folderName)
            onReady(null)
            return
        }
        synchronized(inFlight) {
            val waiters = inFlight[folderName]
            if (waiters != null) {
                waiters.add(onReady)
                return
            }
            inFlight[folderName] = mutableListOf(onReady)
        }
        val appCtx = context.applicationContext
        pool.execute {
            val meta = resolveApp(appCtx, folderName)
            if (meta != null) cache.put(folderName, meta) else notFound.add(folderName)
            val cbs = synchronized(inFlight) { inFlight.remove(folderName) ?: emptyList() }
            main.post { cbs.forEach { it(meta) } }
        }
    }
}

@Composable
fun FileTypeIcon(
    name: String,
    isDir: Boolean,
    modifier: Modifier = Modifier,
    badgeFontSp: Int = 10
) {
    if (isDir) {
        val ctx = LocalContext.current
        var appMeta by remember(name) { mutableStateOf(AppFolderIconCache.getCached(name)) }
        LaunchedEffect(name) {
            if (appMeta == null && !AppFolderIconCache.isKnownMiss(name)) {
                AppFolderIconCache.load(ctx, name) { loaded -> appMeta = loaded }
            }
        }
        BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
            val tiny = maxWidth < 46.dp
            Canvas(modifier = Modifier.fillMaxSize(0.80f)) {
                val w = size.width
                val h = size.height
                // Tai thu muc phia sau
                val backPath = Path().apply {
                    moveTo(w * 0.06f, h * 0.22f)
                    lineTo(w * 0.06f, h * 0.14f)
                    lineTo(w * 0.42f, h * 0.14f)
                    lineTo(w * 0.52f, h * 0.25f)
                    lineTo(w * 0.94f, h * 0.25f)
                    lineTo(w * 0.94f, h * 0.42f)
                    lineTo(w * 0.06f, h * 0.42f)
                    close()
                }
                drawPath(
                    backPath,
                    brush = Brush.verticalGradient(
                        listOf(Color(0xFFF59E0B), Color(0xFFB45309))
                    )
                )
                // Mep giay trang lap lo ben trong thu muc
                drawRoundRect(
                    color = FmTheme.c.textMain,
                    topLeft = Offset(w * 0.13f, h * 0.27f),
                    size = ComposeSize(w * 0.74f, h * 0.16f),
                    cornerRadius = CornerRadius(w * 0.05f, w * 0.05f)
                )
                // Mat truoc thu muc vang ruc co khoi
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        listOf(Color(0xFFFDE047), Color(0xFFFBBF24), Color(0xFFD97706)),
                        startY = h * 0.31f,
                        endY = h * 0.89f
                    ),
                    topLeft = Offset(w * 0.05f, h * 0.31f),
                    size = ComposeSize(w * 0.90f, h * 0.58f),
                    cornerRadius = CornerRadius(w * 0.11f, w * 0.11f)
                )
                // Vet sang mep tren
                drawRoundRect(
                    color = Color(0xFFFEF9C3).copy(alpha = 0.78f),
                    topLeft = Offset(w * 0.12f, h * 0.36f),
                    size = ComposeSize(w * 0.76f, h * 0.06f),
                    cornerRadius = CornerRadius(w * 0.03f, w * 0.03f)
                )
            }
            appMeta?.let { meta ->
                val badgeSize = maxWidth * (if (tiny) 0.58f else 0.54f)
                val corner = if (tiny) 5.dp else 9.dp
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = if (tiny) 1.dp else 4.dp, bottom = if (tiny) 1.dp else 4.dp)
                        .size(badgeSize)
                        .clip(RoundedCornerShape(corner))
                        .background(Color(0xFF0B0F17))
                        .border(if (tiny) 0.8.dp else 1.2.dp, Color(0xFF0F172A), RoundedCornerShape(corner))
                        .padding(if (tiny) 1.dp else 1.5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = meta.icon.asImageBitmap(),
                        contentDescription = meta.label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(if (tiny) 4.dp else 7.dp))
                    )
                }
            }
        }
        return
    }

    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val isAudio = ext in setOf("mp3", "flac", "wav", "ogg", "m4a", "aac", "opus", "amr")
    val isArchive = ext in setOf("zip", "rar", "7z", "tar", "gz", "xz", "bz2")
    val isApk = ext in setOf("apk", "apks", "xapk")
    val isPdf = ext == "pdf"
    val isSheet = ext in setOf("xls", "xlsx", "csv")
    val isSlide = ext in setOf("ppt", "pptx")
    val isCode = ext in setOf("kt", "java", "py", "sh", "bash", "js", "ts", "c", "cpp", "h", "json", "xml", "yaml", "yml", "html", "css", "sql", "gradle")
    val isDoc = ext in setOf("doc", "docx", "rtf", "odt", "txt", "md", "log", "ini", "conf", "cfg", "properties")

    if (isAudio) {
        BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
            val tiny = maxWidth < 46.dp
            Canvas(modifier = Modifier.fillMaxSize(0.78f)) {
                val r = size.minDimension * 0.5f
                drawCircle(
                    brush = Brush.linearGradient(
                        listOf(Color(0xFFE879F9), Color(0xFFA855F7), Color(0xFF6366F1))
                    ),
                    radius = r
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.28f),
                    radius = r * 0.72f,
                    style = Stroke(width = (r * 0.08f).coerceAtLeast(1.5f))
                )
            }
            Text(
                text = "♪",
                color = Color.White,
                fontSize = if (tiny) 15.sp else (badgeFontSp + 12).sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
        return
    }

    if (isApk) {
        BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
            val tiny = maxWidth < 46.dp
            Canvas(modifier = Modifier.fillMaxSize(0.78f)) {
                val w = size.width
                val h = size.height
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(Color(0xFF4ADE80), Color(0xFF16A34A))),
                    topLeft = Offset(w * 0.06f, h * 0.06f),
                    size = ComposeSize(w * 0.88f, h * 0.88f),
                    cornerRadius = CornerRadius(w * 0.22f, w * 0.22f)
                )
                // Dau Android sang o nua tren
                val sw = (w * 0.055f).coerceAtLeast(1.8f)
                drawLine(Color.White, Offset(w * 0.34f, h * 0.22f), Offset(w * 0.41f, h * 0.33f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(Color.White, Offset(w * 0.66f, h * 0.22f), Offset(w * 0.59f, h * 0.33f), strokeWidth = sw, cap = StrokeCap.Round)
                drawArc(
                    color = Color.White,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = Offset(w * 0.25f, h * 0.28f),
                    size = ComposeSize(w * 0.50f, h * 0.44f)
                )
                drawCircle(Color(0xFF16A34A), radius = w * 0.04f, center = Offset(w * 0.40f, h * 0.42f))
                drawCircle(Color(0xFF16A34A), radius = w * 0.04f, center = Offset(w * 0.60f, h * 0.42f))
            }
            Text(
                text = ext.uppercase(Locale.ROOT).take(4),
                color = Color.White,
                fontSize = if (tiny) 7.5.sp else (badgeFontSp).sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = maxHeight * 0.16f)
            )
        }
        return
    }

    val (accent, accentDark, badge) = when {
        isPdf -> Triple(Color(0xFFF43F5E), Color(0xFFBE123C), "PDF")
        isArchive -> Triple(Color(0xFFFB923C), Color(0xFFC2410C), ext.uppercase(Locale.ROOT).take(4))
        isSheet -> Triple(Color(0xFF34D399), Color(0xFF047857), ext.uppercase(Locale.ROOT).take(4))
        isSlide -> Triple(Color(0xFFF97316), Color(0xFFC2410C), ext.uppercase(Locale.ROOT).take(4))
        isCode -> Triple(Color(0xFF22D3EE), Color(0xFF0E7490), ext.uppercase(Locale.ROOT).take(4))
        isDoc -> Triple(FmTheme.c.accent, Color(0xFF0369A1), ext.uppercase(Locale.ROOT).take(4))
        else -> Triple(FmTheme.c.textSub, Color(0xFF475569), ext.uppercase(Locale.ROOT).take(4).ifEmpty { "FILE" })
    }

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val tiny = maxWidth < 46.dp
        Canvas(modifier = Modifier.fillMaxSize(0.78f)) {
            val w = size.width
            val h = size.height
            val fold = w * 0.25f
            val docPath = Path().apply {
                moveTo(w * 0.12f, h * 0.05f)
                lineTo(w * 0.88f - fold, h * 0.05f)
                lineTo(w * 0.88f, h * 0.05f + fold)
                lineTo(w * 0.88f, h * 0.95f)
                lineTo(w * 0.12f, h * 0.95f)
                close()
            }
            // Than giay trang sang noi bat tren nen Dark Mode
            drawPath(
                docPath,
                brush = Brush.verticalGradient(
                    listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0))
                )
            )
            // Goc gap bong
            val foldPath = Path().apply {
                moveTo(w * 0.88f - fold, h * 0.05f)
                lineTo(w * 0.88f - fold, h * 0.05f + fold)
                lineTo(w * 0.88f, h * 0.05f + fold)
                close()
            }
            drawPath(foldPath, color = accent.copy(alpha = 0.72f))

            // Chi tiet nhan dien truc quan o phan tren to giay
            when {
                isArchive -> {
                    val zx = w * 0.44f
                    val zw = w * 0.12f
                    val zh = h * 0.06f
                    for (i in 0..4) {
                        val yy = h * (0.14f + i * 0.085f)
                        val ox = if (i % 2 == 0) zx - w * 0.05f else zx + w * 0.05f
                        drawRoundRect(
                            color = accentDark,
                            topLeft = Offset(ox, yy),
                            size = ComposeSize(zw, zh),
                            cornerRadius = CornerRadius(2f, 2f)
                        )
                    }
                }
                isSheet -> {
                    val gx = w * 0.24f
                    val gy = h * 0.21f
                    val gw = w * 0.50f
                    val gh = h * 0.28f
                    drawRect(color = accentDark.copy(alpha = 0.25f), topLeft = Offset(gx, gy), size = ComposeSize(gw, gh))
                    val st = (w * 0.03f).coerceAtLeast(1.2f)
                    drawLine(accentDark, Offset(gx, gy + gh * 0.5f), Offset(gx + gw, gy + gh * 0.5f), strokeWidth = st)
                    drawLine(accentDark, Offset(gx + gw * 0.5f, gy), Offset(gx + gw * 0.5f, gy + gh), strokeWidth = st)
                    drawRect(color = accentDark, topLeft = Offset(gx, gy), size = ComposeSize(gw, gh), style = Stroke(width = st))
                }
                isCode -> {
                    val st = (w * 0.048f).coerceAtLeast(1.6f)
                    val cy = h * 0.35f
                    // <
                    drawLine(accentDark, Offset(w * 0.36f, cy - h * 0.08f), Offset(w * 0.24f, cy), st, StrokeCap.Round)
                    drawLine(accentDark, Offset(w * 0.24f, cy), Offset(w * 0.36f, cy + h * 0.08f), st, StrokeCap.Round)
                    // /
                    drawLine(accent, Offset(w * 0.54f, cy - h * 0.10f), Offset(w * 0.44f, cy + h * 0.10f), st, StrokeCap.Round)
                    // >
                    drawLine(accentDark, Offset(w * 0.62f, cy - h * 0.08f), Offset(w * 0.74f, cy), st, StrokeCap.Round)
                    drawLine(accentDark, Offset(w * 0.74f, cy), Offset(w * 0.62f, cy + h * 0.08f), st, StrokeCap.Round)
                }
                else -> {
                    val lineC = if (isPdf) accent.copy(alpha = 0.55f) else FmTheme.c.textSub
                    val lh = (h * 0.055f).coerceAtLeast(1.8f)
                    drawRoundRect(lineC, Offset(w * 0.22f, h * 0.23f), ComposeSize(w * 0.36f, lh), CornerRadius(3f, 3f))
                    drawRoundRect(lineC, Offset(w * 0.22f, h * 0.34f), ComposeSize(w * 0.52f, lh), CornerRadius(3f, 3f))
                    drawRoundRect(lineC, Offset(w * 0.22f, h * 0.45f), ComposeSize(w * 0.42f, lh), CornerRadius(3f, 3f))
                }
            }

            // Dai nhan mau ruc o nua duoi
            drawRoundRect(
                brush = Brush.horizontalGradient(listOf(accent, accentDark)),
                topLeft = Offset(w * 0.08f, h * 0.58f),
                size = ComposeSize(w * 0.84f, h * 0.28f),
                cornerRadius = CornerRadius(w * 0.09f, w * 0.09f)
            )
        }
        Text(
            text = badge,
            color = Color.White,
            fontSize = if (tiny) 7.sp else (badgeFontSp).coerceAtLeast(8).sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = maxHeight * 0.18f)
        )
    }
}

private object UriThumbCache {
    private val cache = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val failed = Collections.synchronizedSet(HashSet<String>())
    private val inFlight = Collections.synchronizedMap(HashMap<String, MutableList<(Bitmap?) -> Unit>>())
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun getCached(key: String): Bitmap? = cache.get(key)

    fun load(context: Context, key: String, uri: android.net.Uri, retryFailed: Boolean = false, onReady: (Bitmap?) -> Unit) {
        cache.get(key)?.let {
            onReady(it)
            return
        }
        if (retryFailed) failed.remove(key)
        if (failed.contains(key)) {
            onReady(null)
            return
        }
        synchronized(inFlight) {
            val waiters = inFlight[key]
            if (waiters != null) {
                waiters.add(onReady)
                return
            }
            inFlight[key] = mutableListOf(onReady)
        }
        val appCtx = context.applicationContext
        pool.execute {
            var bmp: Bitmap? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    bmp = appCtx.contentResolver.loadThumbnail(uri, Size(320, 320), null)
                }.onFailure {
                    bmp = null
                }
            }
            if (bmp == null) {
                runCatching {
                    appCtx.contentResolver.openInputStream(uri)?.use { inp ->
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeStream(inp, null, opts)
                        val sample = maxOf(1, maxOf(opts.outWidth, opts.outHeight) / 320)
                        opts.inJustDecodeBounds = false
                        opts.inSampleSize = sample
                        appCtx.contentResolver.openInputStream(uri)?.use { inp2 ->
                            bmp = BitmapFactory.decodeStream(inp2, null, opts)
                        }
                    }
                }.onFailure {
                    bmp = null
                }
            }
            if (bmp != null) {
                cache.put(key, bmp!!)
            } else {
                failed.add(key)
            }
            val callbacks = synchronized(inFlight) { inFlight.remove(key) ?: emptyList() }
            main.post {
                callbacks.forEach { cb -> cb(bmp) }
            }
        }
    }
}

private val GridShape8 = RoundedCornerShape(8.dp)
private val GridShape4 = RoundedCornerShape(4.dp)
private val GridShape3 = RoundedCornerShape(3.dp)
private val GridZoneBadgeBg = Color(0xB30F172A)
private val GridPlayBadgeBg = Color(0xBB000000)
private val GridMenuPillBg = Color(0x99000000)

@Composable
fun MediaThumbBox(
    item: FileItem,
    modifier: Modifier = Modifier,
    badgeFontSp: Int = 11,
    retryToken: Int = 0
) {
    val context = LocalContext.current
    val kind = remember(item.path, item.isDir) { FileOps.mediaKindOf(item.file) }
    val isApk = remember(item.name, item.isDir) {
        !item.isDir && item.name.lowercase(Locale.ROOT).endsWith(".apk")
    }

    Box(
        modifier = modifier
            .clip(GridShape8)
            .background(GridThumbBg)
            .border(0.6.dp, GridThumbBorder, GridShape8),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = item.zone.label,
            color = Color.White,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(3.dp)
                .clip(GridShape3)
                .background(GridZoneBadgeBg)
                .padding(horizontal = 3.dp, vertical = 1.dp)
        )
        when {
            item.isDir -> {
                FileTypeIcon(name = item.name, isDir = true, modifier = Modifier.fillMaxSize(), badgeFontSp = badgeFontSp)
            }
            kind == MediaKind.IMAGE -> {
                val uri = if (item.zone != MediaZone.LOCAL) item.uri else null
                if (uri != null) {
                    val key = uri.toString()
                    var bmp by remember(key, retryToken) { mutableStateOf(UriThumbCache.getCached(key)) }
                    LaunchedEffect(key, retryToken) {
                        if (bmp == null) {
                            UriThumbCache.load(context, key, uri, retryFailed = retryToken > 0) { loaded -> bmp = loaded }
                        }
                    }
                    val safImgBmp = remember(bmp) { bmp?.asImageBitmap() }
                    if (safImgBmp != null) {
                        Image(
                            bitmap = safImgBmp,
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        FileTypeIcon(
                            name = item.name,
                            isDir = false,
                            modifier = Modifier.fillMaxSize(),
                            badgeFontSp = badgeFontSp
                        )
                    }
                } else {
                    val imgReq = remember(context, item.path, item.lastModified) {
                        ImageRequest.Builder(context)
                            .data(item.file)
                            .size(320)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = imgReq,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            kind == MediaKind.VIDEO -> {
                var bmp by remember(item.path, retryToken) { mutableStateOf(VideoThumbCache.getCached(item.path)) }
                LaunchedEffect(item.path, retryToken) {
                    if (bmp == null) {
                        VideoThumbCache.load(context, item.file, item.uri, retryFailed = retryToken > 0) { loaded -> bmp = loaded }
                    }
                }
                val vidImgBmp = remember(bmp) { bmp?.asImageBitmap() }
                if (vidImgBmp != null) {
                    Image(
                        bitmap = vidImgBmp,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text("▶", color = GridAccentBlue, fontSize = (badgeFontSp + 6).sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(GridShape4)
                        .background(GridPlayBadgeBg)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("▶", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
            isApk -> {
                val key = "${item.path}_${item.lastModified}"
                var apkBmp by remember(key) { mutableStateOf(ApkIconCache.getCached(key)) }
                LaunchedEffect(key) {
                    if (apkBmp == null) {
                        ApkIconCache.load(context, item.file) { loaded -> apkBmp = loaded }
                    }
                }
                val apkImgBmp = remember(apkBmp) { apkBmp?.asImageBitmap() }
                if (apkImgBmp != null) {
                    Image(
                        bitmap = apkImgBmp,
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(0.76f)
                    )
                } else {
                    FileTypeIcon(name = item.name, isDir = false, modifier = Modifier.fillMaxSize(), badgeFontSp = badgeFontSp)
                }
            }
            else -> {
                FileTypeIcon(name = item.name, isDir = false, modifier = Modifier.fillMaxSize(), badgeFontSp = badgeFontSp)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileGridBody(
    items: List<FileItem>,
    loading: Boolean,
    error: String?,
    displayMode: DisplayMode,
    showHidden: Boolean = false,
    metaVersion: Int = 0,
    onPinchZoom: (Boolean) -> Unit,
    onOpenDir: (File) -> Unit,
    onOpenMedia: (FileItem) -> Unit,
    onItemAction: (FileItem) -> Unit,
    emptyMessage: String = "Thư mục trống"
) {
    val docOpener = LocalDocOpener.current
    val cols = displayMode.columns.coerceAtLeast(2)
    when {
        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Đang đọc...", color = GridTextSub, fontSize = 12.sp)
        }
        error != null -> Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
            Text(error, color = GridDangerRed, fontSize = 12.sp)
        }
        items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(emptyMessage, color = GridTextSub, fontSize = 12.sp)
        }
        else -> {
            val selection = LocalFileSelection.current
            val curSort = LocalSortOrder.current
            val topRecentPair = remember(items, curSort) {
                if (curSort == SortOrder.NEWEST) {
                    val top5 = ArrayList<FileItem>(6)
                    for (it in items) {
                        if (top5.size < 5 || it.lastModified > top5.last().lastModified) {
                            var pos = top5.size
                            while (pos > 0 && it.lastModified > top5[pos - 1].lastModified) pos--
                            top5.add(pos, it)
                            if (top5.size > 5) top5.removeAt(5)
                        }
                    }
                    top5.mapTo(HashSet(8)) { it.path } to top5.firstOrNull()?.path
                } else {
                    emptySet<String>() to null
                }
            }
            val topRecentSet = topRecentPair.first
            val top1RecentPath = topRecentPair.second
            LazyVerticalGrid(
                columns = GridCells.Fixed(cols),
                modifier = Modifier
                    .fillMaxSize()
                    .gridPinchZoom(enabled = true, onPinchZoom = onPinchZoom),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(items, key = { it.path }, contentType = { if (it.isDir) "dir" else "file" }) { item ->
                    val selecting = selection.selectedPaths.isNotEmpty()
                    val isSelected = item.path in selection.selectedPaths
                    val isTopRecent = item.path in topRecentSet
                    val isTop1Recent = item.path == top1RecentPath
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) FmTheme.c.selectionBg else GridTileBg)
                        .border(
                            width = when { isSelected -> 1.5.dp; isTop1Recent -> 1.6.dp; isTopRecent -> 1.4.dp; else -> 0.dp },
                            color = when { isSelected -> GridAccentBlue; isTop1Recent -> GridDangerRed; isTopRecent -> FmTheme.c.accentGold; else -> Color.Transparent },
                            shape = RoundedCornerShape(8.dp)
                        )
                        .combinedClickable(
                            onClick = {
                                if (selecting) {
                                    selection.onToggle(item)
                                } else {
                                    when {
                                        item.isDir -> onOpenDir(item.file)
                                        FileOps.mediaKindOf(item.file) != null -> onOpenMedia(item)
                                        DocumentStudio.isDocument(item.name) -> docOpener(DocSource.Local(item.file))
                                        else -> onItemAction(item)
                                    }
                                }
                            },
                            onLongClick = { selection.onToggle(item) }
                        )
                        .padding(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                        MediaThumbBox(
                            item = item,
                            modifier = Modifier.fillMaxSize(),
                            badgeFontSp = if (cols >= 4) 10 else 12
                        )
                        if (selecting) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(3.dp)
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (isSelected) GridAccentBlue else Color(0xB30F172A))
                                    .border(1.dp, if (isSelected) Color.White else GridTextSub, RoundedCornerShape(4.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Text("✓", color = FmTheme.c.bg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clickable { onItemAction(item) }
                                .semantics { contentDescription = "Tùy chọn ${item.name}" },
                            contentAlignment = Alignment.TopEnd
                        ) {
                            Text(
                                text = "⋮",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .padding(3.dp)
                                    .clip(GridShape4)
                                    .background(GridMenuPillBg)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                    Text(
                        text = item.name,
                        color = GridTextMain,
                        fontSize = if (cols >= 4) 10.sp else 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (item.isDir) {
                        val appCtx = androidx.compose.ui.platform.LocalContext.current
                        var dirMeta by remember(item.path, showHidden, metaVersion) {
                            mutableStateOf(FolderMetaCache.getLocal(item.path, showHidden))
                        }
                        var dirAppLabel by remember(item.name) {
                            mutableStateOf(AppFolderIconCache.getCached(item.name)?.label)
                        }
                        LaunchedEffect(item.path, showHidden, metaVersion) {
                            if (dirMeta == null) {
                                FolderMetaCache.loadLocal(item.file, showHidden) { dirMeta = it }
                            }
                        }
                        LaunchedEffect(item.name) {
                            if (dirAppLabel == null && !AppFolderIconCache.isKnownMiss(item.name)) {
                                AppFolderIconCache.load(appCtx, item.name) { m -> dirAppLabel = m?.label }
                            }
                        }
                        val cleanAppLabel = dirAppLabel?.takeIf { it != item.name }
                        val countStr = dirMeta?.let { FolderMetaCache.format(it, compact = cols >= 4) }
                        val metaLine = when {
                            cleanAppLabel != null && countStr != null ->
                                if (cols >= 4) "$cleanAppLabel·$countStr" else "$cleanAppLabel • $countStr"
                            countStr != null -> countStr
                            cleanAppLabel != null -> cleanAppLabel
                            else -> "Thư mục"
                        }
                        Text(
                            text = metaLine,
                            color = if (cleanAppLabel != null) Color(0xFF93C5FD) else GridAccentBlue,
                            fontSize = if (cols >= 4) 8.sp else 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        val sizeText = remember(item.size) { FileOps.formatSize(item.size) }
                        Text(
                            text = sizeText,
                            color = GridTextSub,
                            fontSize = if (cols >= 4) 8.sp else 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
        }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CategoryAlbumView(
    category: MediaCategory,
    zone: MediaZone,
    items: List<FileItem>,
    recentMedia: List<RecentHomeItem> = emptyList(),
    onOpenRecentMedia: (RecentHomeItem) -> Unit = {},
    loading: Boolean,
    error: String? = null,
    notice: String? = null,
    rootPath: String,
    selectedFolder: String?,
    displayMode: DisplayMode,
    showHidden: Boolean = false,
    metaVersion: Int = 0,
    onSelectFolder: (String) -> Unit,
    onClearFolder: () -> Unit,
    onBackHome: () -> Unit,
    onRefresh: () -> Unit,
    onPinchZoom: (Boolean) -> Unit,
    onItemOpen: (FileItem, List<FileItem>) -> Unit,
    onItemAction: (FileItem) -> Unit
) {
    val albums = remember(items) {
        items.groupBy { it.file.parent ?: "/" }.map { (folderPath, list) ->
            val name = File(folderPath).name.ifEmpty { "/" }
            FolderAlbum(
                folderPath = folderPath,
                folderName = name,
                items = list,
                coverItem = list.firstOrNull()
            )
        }
    }
    val activeAlbum = remember(albums, selectedFolder) {
        if (selectedFolder == null) null else albums.firstOrNull { it.folderPath == selectedFolder }
    }
    val isMediaCategory = (category == MediaCategory.IMAGES || category == MediaCategory.VIDEOS)

    val canGroupByTime = zone == MediaZone.LOCAL &&
        (category == MediaCategory.IMAGES ||
            category == MediaCategory.VIDEOS ||
            category == MediaCategory.AUDIO)

    var groupByTime by remember(category, zone) { mutableStateOf(false) }
    var selectedTimeKey by remember(category, zone) {
        mutableStateOf<String?>(null)
    }
    var showNewestExpanded by remember(category, zone) {
        mutableStateOf(false)
    }
    var showRecentExpanded by remember(category, zone) {
        mutableStateOf(false)
    }

    val timeGroups = remember(items, canGroupByTime) {
        if (!canGroupByTime) {
            emptyList()
        } else {
            val keyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
            val labelFormat = SimpleDateFormat("EEEE, dd/MM/yyyy", Locale("vi", "VN"))

            items.asSequence()
                .filter { !it.isDir }
                .groupBy { item ->
                    if (item.lastModified > 0L) {
                        keyFormat.format(Date(item.lastModified))
                    } else {
                        "0000-00-00"
                    }
                }
                .map { (key, groupedItems) ->
                    val ordered = groupedItems.sortedByDescending { it.lastModified }
                    MediaTimeGroup(
                        key = key,
                        label = if (key == "0000-00-00") {
                            "Chưa rõ ngày sửa"
                        } else {
                            labelFormat.format(Date(ordered.first().lastModified))
                        },
                        items = ordered
                    )
                }
                .sortedByDescending { it.key }
        }
    }

    val activeTimeGroup = remember(timeGroups, selectedTimeKey) {
        timeGroups.firstOrNull { it.key == selectedTimeKey }
    }
    val rootCountLabel = if (groupByTime) {
        "${timeGroups.size} ngày"
    } else {
        "${albums.size} thư mục"
    }
    val top5Paths = remember(activeAlbum, activeTimeGroup, items) {
        (activeAlbum?.items ?: activeTimeGroup?.items ?: items)
            .sortedByDescending { it.lastModified }
            .take(5)
            .map { it.path }
            .toSet()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(10.dp))
            .background(GridCardDark)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                GridSmallBtn("←") {
                    when {
                        activeAlbum != null -> onClearFolder()
                        selectedTimeKey != null -> selectedTimeKey = null
                        else -> onBackHome()
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            activeAlbum != null ->
                                "${activeAlbum.folderName} (${activeAlbum.items.size})"
                            activeTimeGroup != null ->
                                "${activeTimeGroup.label} (${activeTimeGroup.items.size} tệp)"
                            else ->
                                "${category.label} ($rootCountLabel • ${items.size} tệp)"
                        },
                        color = GridTextMain,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeAlbum != null) {
                        Text(
                            text = gridShortPath(activeAlbum.folderPath, rootPath),
                            color = GridAccentBlue,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (activeTimeGroup != null) {
                        Text(
                            text = "Nhóm theo ngày sửa",
                            color = GridAccentBlue,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (canGroupByTime) {
                GridSmallBtn("Làm mới") { onRefresh() }
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(FmTheme.c.surfaceAlt))

        if (canGroupByTime && activeAlbum == null && selectedTimeKey == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GridSmallBtn(
                    if (groupByTime) "Thư mục" else "Thư mục ✓"
                ) {
                    groupByTime = false
                    selectedTimeKey = null
                }
                GridSmallBtn(
                    if (groupByTime) "Ngày sửa ✓" else "Ngày sửa"
                ) {
                    groupByTime = true
                    selectedTimeKey = null
                }
            }
        }

        if (notice != null && items.isNotEmpty()) {
            Text(
                text = notice,
                color = if (notice.startsWith("Quét chưa đầy đủ")) GridDangerRed else GridTextSub,
                fontSize = 10.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (activeAlbum == null && selectedTimeKey == null && !groupByTime && items.any { !it.isDir }) {
            val newestItems = remember(items) {
                items.asSequence()
                    .filter { !it.isDir }
                    .sortedByDescending { it.lastModified }
                    .take(3)
                    .toList()
            }
            if (newestItems.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(GridTileBg)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { showNewestExpanded = !showNewestExpanded }
                            .padding(horizontal = 5.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("✦", color = FmTheme.c.accentGold, fontSize = 14.sp)
                        Text(
                            "Mới nhất",
                            modifier = Modifier.weight(1f),
                            color = GridTextMain,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "${newestItems.size}",
                            color = GridTextSub,
                            fontSize = 10.sp
                        )
                        Text(
                            if (showNewestExpanded) "⌃" else "⌄",
                            color = FmTheme.c.accentGold,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (showNewestExpanded) {
                        newestItems.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onItemOpen(item, items) }
                                    .padding(horizontal = 5.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("✦", color = FmTheme.c.accentGold, fontSize = 15.sp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        item.name,
                                        color = GridTextMain,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        FileOps.formatTime(item.lastModified),
                                        color = GridTextSub,
                                        fontSize = 9.sp,
                                        maxLines = 1
                                    )
                                }
                                Text("MỞ", color = FmTheme.c.accent, fontSize = 9.sp)
                            }
                        }
                    }
                }
            }
        }

        if (activeAlbum == null && selectedTimeKey == null && !groupByTime && recentMedia.isNotEmpty()) {
            val recentItems = recentMedia.take(3)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(GridTileBg)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showRecentExpanded = !showRecentExpanded }
                        .padding(horizontal = 5.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("↗", color = FmTheme.c.green, fontSize = 14.sp)
                    Text(
                        "Đã mở gần đây",
                        modifier = Modifier.weight(1f),
                        color = GridTextMain,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${recentItems.size}",
                        color = GridTextSub,
                        fontSize = 10.sp
                    )
                    Text(
                        if (showRecentExpanded) "⌃" else "⌄",
                        color = FmTheme.c.green,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (showRecentExpanded) {
                    recentItems.forEach { recent ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onOpenRecentMedia(recent) }
                                .padding(horizontal = 5.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("↗", color = FmTheme.c.green, fontSize = 14.sp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    recent.name,
                                    color = GridTextMain,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "Đã mở • ${FileOps.formatTime(recent.openedAt)}",
                                    color = GridTextSub,
                                    fontSize = 9.sp,
                                    maxLines = 1
                                )
                            }
                            Text("MỞ", color = FmTheme.c.accent, fontSize = 9.sp)
                        }
                    }
                }
            }
        }

        when {
            loading && items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Đang quét ${category.label}...", color = GridTextSub, fontSize = 13.sp)
            }
            error != null -> Box(
                Modifier.fillMaxSize().padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(error, color = GridDangerRed, fontSize = 12.sp)
            }
            items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    notice ?: "Không tìm thấy tệp nào.",
                    color = if (notice?.startsWith("Quét chưa đầy đủ") == true) GridDangerRed else GridTextSub,
                    fontSize = 13.sp
                )
            }
            // Cấp thời gian: nhóm tệp LOCAL theo ngày sửa
            activeAlbum == null && groupByTime && selectedTimeKey == null -> {
                if (timeGroups.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            "Không có tệp để phân loại theo ngày sửa.",
                            color = GridTextSub,
                            fontSize = 13.sp
                        )
                    }
                } else if (displayMode == DisplayMode.LIST) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(timeGroups, key = { it.key }) { group ->
                            val cover = group.coverItem
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(GridTileBg)
                                    .clickable { selectedTimeKey = group.key }
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)
                            ) {
                                if (isMediaCategory && cover != null) {
                                    MediaThumbBox(
                                        retryToken = if (zone == MediaZone.DEEP) metaVersion else 0,
                                        item = cover,
                                        modifier = Modifier.size(42.dp),
                                        badgeFontSp = 9
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(FmTheme.c.bg),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "♫",
                                            color = FmTheme.c.accentGold,
                                            fontSize = 19.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        group.label,
                                        color = GridTextMain,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "Ngày sửa • ${group.items.size} tệp",
                                        color = GridTextSub,
                                        fontSize = 10.sp,
                                        maxLines = 1
                                    )
                                }
                                Text(
                                    "MỞ ›",
                                    color = GridAccentBlue,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                } else {
                    val cols = displayMode.columns.coerceAtLeast(2)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        modifier = Modifier
                            .fillMaxSize()
                            .gridPinchZoom(enabled = true, onPinchZoom = onPinchZoom),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        items(timeGroups, key = { it.key }) { group ->
                            val cover = group.coverItem
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(GridTileBg)
                                    .clickable { selectedTimeKey = group.key }
                                    .padding(5.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                ) {
                                    if (isMediaCategory && cover != null) {
                                        MediaThumbBox(
                                        retryToken = if (zone == MediaZone.DEEP) metaVersion else 0,
                                            item = cover,
                                            modifier = Modifier.fillMaxSize(),
                                            badgeFontSp = if (cols >= 4) 10 else 12
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(FmTheme.c.bg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                "♫",
                                                color = FmTheme.c.accentGold,
                                                fontSize = 25.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(5.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xCC0F172A))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            "${group.items.size}",
                                            color = GridAccentBlue,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Text(
                                    group.label,
                                    color = GridTextMain,
                                    fontSize = if (cols >= 4) 9.sp else 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${group.items.size} tệp",
                                    color = GridTextSub,
                                    fontSize = if (cols >= 4) 8.sp else 9.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Cấp 1: Danh sách thư mục chứa (ở chế độ Liệt kê gom gọn theo thư mục gốc, hỗ trợ nhấn giữ chọn nhiều)
            activeAlbum == null && selectedTimeKey == null -> {
                val selection = LocalFileSelection.current
                val selecting = selection.selectedPaths.isNotEmpty()
                fun albumAsDirItem(folderPath: String, folderName: String): FileItem {
                    val f = File(folderPath)
                    return FileItem(
                        file = f,
                        name = folderName,
                        path = folderPath,
                        isDir = true,
                        size = 0L,
                        lastModified = f.lastModified(),
                        zone = zone
                    )
                }
                if (displayMode == DisplayMode.LIST) {
                    val rootGroups = remember(albums, rootPath) {
                        albums.groupBy { alb ->
                            val rel = gridShortPath(alb.folderPath, rootPath).trimStart('/')
                            if (rel.isEmpty()) "/" else rel.substringBefore('/')
                        }.entries.toList()
                    }
                    var expandedRoots by remember(category, zone) { mutableStateOf<Set<String>>(emptySet()) }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        rootGroups.forEach { (rootKey, groupAlbums) ->
                            if (groupAlbums.size == 1) {
                                val album = groupAlbums.first()
                                item(key = "single:${album.folderPath}") {
                                    val isSelected = album.folderPath in selection.selectedPaths
                                    val dirItem = remember(album.folderPath, zone) { albumAsDirItem(album.folderPath, album.folderName) }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (isSelected) FmTheme.c.selectionBg else GridTileBg)
                                            .border(
                                                width = if (isSelected) 1.dp else 0.dp,
                                                color = if (isSelected) GridAccentBlue else Color.Transparent,
                                                shape = RoundedCornerShape(7.dp)
                                            )
                                            .combinedClickable(
                                                onClick = {
                                                    if (selecting && album.items.firstOrNull()?.zone == MediaZone.LOCAL) {
                                                        selection.onToggle(dirItem)
                                                    } else {
                                                        onSelectFolder(album.folderPath)
                                                    }
                                                },
                                                onLongClick = {
                                                    if (album.items.firstOrNull()?.zone == MediaZone.LOCAL) {
                                                        selection.onToggle(dirItem)
                                                    } else {
                                                        onSelectFolder(album.folderPath)
                                                    }
                                                }
                                            )
                                            .padding(7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                                    ) {
                                        if (selecting) {
                                            Text(
                                                text = if (isSelected) "☑" else "☐",
                                                color = if (isSelected) GridAccentBlue else GridTextSub,
                                                fontSize = 15.sp
                                            )
                                        }
                                        if (isMediaCategory && album.coverItem != null) {
                                            MediaThumbBox(
                                        retryToken = if (zone == MediaZone.DEEP) metaVersion else 0,
                                                item = album.coverItem,
                                                modifier = Modifier.size(40.dp),
                                                badgeFontSp = 10
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(FmTheme.c.bg),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("TM", color = Color(0xFFFBBF24), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = album.folderName,
                                                color = GridTextMain,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = gridShortPath(album.folderPath, rootPath),
                                                color = GridTextSub,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = album.items.map { it.zone }.distinct().joinToString(" • ") { it.label },
                                                color = GridAccentBlue,
                                                fontSize = 9.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = "${album.items.size} tệp ›",
                                            color = GridAccentBlue,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 4.dp)
                                        )
                                    }
                                }
                            } else {
                                val isExpanded = rootKey in expandedRoots
                                val totalFiles = groupAlbums.sumOf { it.items.size }
                                item(key = "group:$rootKey") {
                                    val rootDirFile = remember(rootPath, rootKey) {
                                        if (rootKey == "/") File(rootPath) else File(rootPath, rootKey)
                                    }
                                    val rootSelected = rootDirFile.path in selection.selectedPaths
                                    val rootDirItem = remember(rootDirFile.path, rootKey, zone) {
                                        albumAsDirItem(rootDirFile.path, rootKey)
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (rootSelected) FmTheme.c.selectionBg else Color(0xFF1A2130))
                                            .border(
                                                width = if (rootSelected) 1.dp else 0.dp,
                                                color = if (rootSelected) GridAccentBlue else Color.Transparent,
                                                shape = RoundedCornerShape(7.dp)
                                            )
                                            .combinedClickable(
                                                onClick = {
                                                    expandedRoots = if (isExpanded) expandedRoots - rootKey else expandedRoots + rootKey
                                                },
                                                onLongClick = {
                                                    val hasLocal = groupAlbums.any { a -> a.items.any { it.zone == MediaZone.LOCAL } }
                                                    if (hasLocal && FileOps.isDirectoryNoFollow(rootDirFile)) {
                                                        selection.onToggle(rootDirItem)
                                                    }
                                                }
                                            )
                                            .padding(horizontal = 9.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = if (isExpanded) "▾" else "▸",
                                            color = GridAccentBlue,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(FmTheme.c.bg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("TM", color = Color(0xFFFBBF24), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = rootKey,
                                                color = GridTextMain,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${groupAlbums.size} TM con • $totalFiles tệp",
                                                color = GridAccentBlue,
                                                fontSize = 10.sp
                                            )
                                        }
                                        Text(
                                            text = if (isExpanded) "Thu" else "Mở",
                                            color = GridTextSub,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                if (isExpanded) {
                                    items(groupAlbums, key = { "sub:${it.folderPath}" }) { album ->
                                        val isSelected = album.folderPath in selection.selectedPaths
                                        val dirItem = remember(album.folderPath, zone) { albumAsDirItem(album.folderPath, album.folderName) }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 14.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isSelected) FmTheme.c.selectionBg else GridTileBg)
                                                .border(
                                                    width = if (isSelected) 1.dp else 0.dp,
                                                    color = if (isSelected) GridAccentBlue else Color.Transparent,
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                                .combinedClickable(
                                                    onClick = {
                                                        if (selecting && zone == MediaZone.LOCAL) selection.onToggle(dirItem)
                                                        else onSelectFolder(album.folderPath)
                                                    },
                                                    onLongClick = {
                                                        if (zone == MediaZone.LOCAL) selection.onToggle(dirItem)
                                                        else onSelectFolder(album.folderPath)
                                                    }
                                                )
                                                .padding(7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (selecting) {
                                                Text(
                                                    text = if (isSelected) "☑" else "☐",
                                                    color = if (isSelected) GridAccentBlue else GridTextSub,
                                                    fontSize = 14.sp
                                                )
                                            }
                                            if (isMediaCategory && album.coverItem != null) {
                                                MediaThumbBox(
                                        retryToken = if (zone == MediaZone.DEEP) metaVersion else 0,
                                                    item = album.coverItem,
                                                    modifier = Modifier.size(34.dp),
                                                    badgeFontSp = 9
                                                )
                                            } else {
                                                Text("TM", color = Color(0xFFFBBF24), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = album.folderName,
                                                    color = GridTextMain,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = gridShortPath(album.folderPath, rootPath),
                                                    color = GridTextSub,
                                                    fontSize = 9.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                text = "${album.items.size} ›",
                                                color = GridAccentBlue,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val cols = displayMode.columns.coerceAtLeast(2)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        modifier = Modifier
                            .fillMaxSize()
                            .gridPinchZoom(enabled = true, onPinchZoom = onPinchZoom),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        items(albums, key = { it.folderPath }) { album ->
                            val isSelected = album.folderPath in selection.selectedPaths
                            val dirItem = remember(album.folderPath, zone) { albumAsDirItem(album.folderPath, album.folderName) }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) FmTheme.c.selectionBg else GridTileBg)
                                    .border(
                                        width = if (isSelected) 1.8.dp else 0.dp,
                                        color = if (isSelected) GridAccentBlue else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            if (selecting) selection.onToggle(dirItem)
                                            else onSelectFolder(album.folderPath)
                                        },
                                        onLongClick = {
                                                        if (zone == MediaZone.LOCAL) selection.onToggle(dirItem)
                                                        else onSelectFolder(album.folderPath)
                                                    }
                                    )
                            ) {
                                if (album.coverItem != null) {
                                    MediaThumbBox(
                                        retryToken = if (zone == MediaZone.DEEP) metaVersion else 0,
                                        item = album.coverItem,
                                        modifier = Modifier.fillMaxSize(),
                                        badgeFontSp = if (cols >= 4) 10 else 12
                                    )
                                }
                                if (selecting) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(5.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (isSelected) GridAccentBlue else Color(0xBB090B10))
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = if (isSelected) "✓" else " ",
                                            color = Color.Black,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(5.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xCC0F172A))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "${album.items.size}",
                                        color = GridAccentBlue,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .align(Alignment.BottomCenter)
                                        .background(Color(0xCC000000))
                                        .padding(horizontal = 6.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = album.folderName,
                                        color = Color.White,
                                        fontSize = if (cols >= 4) 10.sp else 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    var albMeta by remember(album.folderPath, zone, showHidden, metaVersion) {
                                        mutableStateOf(
                                            if (zone == MediaZone.LOCAL) {
                                                FolderMetaCache.getLocal(album.folderPath, showHidden)
                                            } else null
                                        )
                                    }
                                    LaunchedEffect(album.folderPath, zone, showHidden, metaVersion) {
                                        if (zone == MediaZone.LOCAL && albMeta == null) {
                                            FolderMetaCache.loadLocal(File(album.folderPath), showHidden) { albMeta = it }
                                        }
                                    }
                                    Text(
                                        text = albMeta?.let { FolderMetaCache.format(it, compact = cols >= 4) }
                                            ?: "${album.items.size} tệp",
                                        color = GridAccentBlue,
                                        fontSize = if (cols >= 4) 8.5.sp else 9.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // Cấp 2: Các tệp bên trong thư mục đã chọn
            selectedTimeKey != null && activeTimeGroup == null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Nhóm ngày sửa không còn dữ liệu.",
                            color = GridTextSub,
                            fontSize = 12.sp
                        )
                        GridSmallBtn("Quay lại") { selectedTimeKey = null }
                    }
                }
            }
            else -> {
                val folderFiles = activeAlbum?.items ?: activeTimeGroup?.items.orEmpty()
                if (displayMode == DisplayMode.LIST) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(folderFiles, key = { it.path }) { item ->
                            val selection = LocalFileSelection.current
                            val selecting = selection.selectedPaths.isNotEmpty()
                            val isSelected = item.path in selection.selectedPaths
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSelected) FmTheme.c.selectionBg else GridTileBg)
                                    .border(
                                        width = when {
                                            isSelected -> 1.5.dp
                                            item.path == top5Paths.firstOrNull() -> 1.6.dp
                                            item.path in top5Paths -> 1.4.dp
                                            else -> 0.dp
                                        },
                                        color = when {
                                            isSelected -> GridAccentBlue
                                            item.path == top5Paths.firstOrNull() -> GridDangerRed
                                            item.path in top5Paths -> FmTheme.c.accentGold
                                            else -> Color.Transparent
                                        },
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            if (selecting) selection.onToggle(item) else onItemOpen(item, folderFiles)
                                        },
                                        onLongClick = { selection.onToggle(item) }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (selecting) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (isSelected) GridAccentBlue else FmTheme.c.bg)
                                            .border(1.dp, if (isSelected) Color.White else GridTextSub, RoundedCornerShape(4.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isSelected) {
                                            Text("✓", color = FmTheme.c.bg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                if (isMediaCategory) {
                                    MediaThumbBox(
                                        retryToken = if (zone == MediaZone.DEEP) metaVersion else 0,
                                        item = item,
                                        modifier = Modifier.size(42.dp),
                                        badgeFontSp = 9
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        color = GridTextMain,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${FileOps.formatSize(item.size)} • ${FileOps.formatTime(item.lastModified)}",
                                        color = GridTextSub,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(onClickLabel = "Tùy chọn ${item.name}") { onItemAction(item) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "⋮",
                                        color = GridTextSub,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val cols = displayMode.columns.coerceAtLeast(2)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        modifier = Modifier
                            .fillMaxSize()
                            .gridPinchZoom(enabled = true, onPinchZoom = onPinchZoom),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(folderFiles, key = { it.path }) { item ->
                            val selection = LocalFileSelection.current
                            val selecting = selection.selectedPaths.isNotEmpty()
                            val isSelected = item.path in selection.selectedPaths
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (isSelected) FmTheme.c.selectionBg else GridTileBg)
                                    .border(
                                        width = when {
                                            isSelected -> 1.5.dp
                                            item.path == top5Paths.firstOrNull() -> 1.6.dp
                                            item.path in top5Paths -> 1.4.dp
                                            else -> 0.dp
                                        },
                                        color = when {
                                            isSelected -> GridAccentBlue
                                            item.path == top5Paths.firstOrNull() -> GridDangerRed
                                            item.path in top5Paths -> FmTheme.c.accentGold
                                            else -> Color.Transparent
                                        },
                                        shape = RoundedCornerShape(7.dp)
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            if (selecting) selection.onToggle(item) else onItemOpen(item, folderFiles)
                                        },
                                        onLongClick = { selection.onToggle(item) }
                                    )
                                    .padding(4.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                                    MediaThumbBox(
                                        retryToken = if (zone == MediaZone.DEEP) metaVersion else 0,
                                        item = item,
                                        modifier = Modifier.fillMaxSize(),
                                        badgeFontSp = if (cols >= 4) 10 else 12
                                    )
                                    if (selecting) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .padding(3.dp)
                                                .size(19.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(if (isSelected) GridAccentBlue else Color(0xB30F172A))
                                                .border(1.dp, if (isSelected) Color.White else GridTextSub, RoundedCornerShape(4.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Text("✓", color = FmTheme.c.bg, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    Text(
                                        text = "⋮",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0x99000000))
                                            .clickable { onItemAction(item) }
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                                Text(
                                    text = item.name,
                                    color = GridTextMain,
                                    fontSize = if (cols >= 4) 9.sp else 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = FileOps.formatSize(item.size),
                                    color = GridTextSub,
                                    fontSize = if (cols >= 4) 8.sp else 9.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GridSmallBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(FmTheme.c.surfaceAlt)
            .clickable(onClickLabel = label, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = GridTextMain, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

private fun gridShortPath(path: String, rootPath: String): String {
    return when {
        path == rootPath -> "/"
        path.startsWith("$rootPath/") -> "/" + path.removePrefix("$rootPath/")
        else -> path
    }
}
