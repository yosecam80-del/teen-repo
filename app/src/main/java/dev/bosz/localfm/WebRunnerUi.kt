package dev.bosz.localfm

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

private val WrBg: Color get() = FmTheme.c.bg
private val WrBar: Color get() = FmTheme.c.surface
private val WrCard: Color get() = FmTheme.c.surfaceElevated
private val WrBorder: Color get() = FmTheme.c.border
private val WrAccent: Color get() = FmTheme.c.accent
private val WrGreen: Color get() = FmTheme.c.green
private val WrAmber: Color get() = FmTheme.c.accentGold
private val WrDanger: Color get() = FmTheme.c.danger
private val WrTextMain: Color get() = FmTheme.c.textMain
private val WrTextSub: Color get() = FmTheme.c.textSub

sealed class WebSession {
    abstract val title: String
    abstract val subtitle: String

    data class LocalDir(
        val rootDir: File,
        val entryRelative: String,
        override val title: String
    ) : WebSession() {
        override val subtitle: String get() = rootDir.path
        fun entryDocSource(): DocSource = DocSource.Local(File(rootDir, entryRelative), forceTextEditor = true)
    }

    data class ZipArchive(
        val zipFile: File,
        override val title: String = zipFile.name
    ) : WebSession() {
        override val subtitle: String get() = "ZIP • ${zipFile.path}"
    }

    data class SafProject(
        val treeUri: Uri?,
        val entryUri: Uri,
        val entryName: String,
        val parentDocId: String?,
        override val title: String = entryName
    ) : WebSession() {
        override val subtitle: String get() = "Termux ~/ • ${parentDocId ?: entryName}"
        fun entryDocSource(): DocSource = DocSource.Saf(entryUri, entryName, 0L, forceTextEditor = true)
    }

    data class DeepDir(
        val rootDirPath: String,
        val entryRelative: String,
        override val title: String
    ) : WebSession() {
        override val subtitle: String get() = "Vùng sâu • $rootDirPath"
        fun entryDocSource(): DocSource = DocSource.Deep(
            path = "${rootDirPath.trimEnd('/')}/$entryRelative",
            name = entryRelative.substringAfterLast('/'),
            size = 0L,
            forceTextEditor = true
        )
    }
}

enum class WebOrientLock(val label: String, val flag: Int) {
    AUTO("Tự động", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED),
    PORTRAIT("Dọc", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    LANDSCAPE("Ngang", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
}

data class WebConsoleEntry(
    val id: Long,
    val level: String, // LOG, WARN, ERR
    val message: String,
    val source: String
)

object WebRunnerEngine {
    const val VIRTUAL_HOST = "localfm.app"
    const val VIRTUAL_ORIGIN = "https://$VIRTUAL_HOST"
    const val LIBS_PREFIX = "__libs__/"

    fun isHtmlFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext == "html" || ext == "htm" || ext == "xhtml"
    }

    fun isZipFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) == "zip"

    fun hasIndexHtml(dir: File): Boolean =
        dir.isDirectory && (File(dir, "index.html").isFile || File(dir, "index.htm").isFile)

    fun indexHtmlName(dir: File): String =
        if (File(dir, "index.html").isFile) "index.html" else "index.htm"

    fun sharedLibsDir(): File = File(FileOps.rootStorage, "LocalFM/libs")

    fun mimeTypeFor(path: String): String {
        val clean = path.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "html", "htm", "xhtml" -> "text/html"
            "js", "mjs", "cjs" -> "application/javascript"
            "css" -> "text/css"
            "json", "map", "webmanifest" -> "application/json"
            "wasm" -> "application/wasm"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "ico" -> "image/x-icon"
            "glb" -> "model/gltf-binary"
            "gltf" -> "model/gltf+json"
            "obj", "mtl", "glsl", "vert", "frag", "wgsl", "txt", "md", "csv", "xml", "shader" -> "text/plain"
            "hdr", "exr", "bin", "dat", "pck", "data" -> "application/octet-stream"
            "mp3" -> "audio/mpeg"
            "ogg", "oga", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "m4a", "aac" -> "audio/mp4"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            else -> "application/octet-stream"
        }
    }

    fun isTextMime(mime: String): Boolean =
        mime.startsWith("text/") ||
            mime == "application/javascript" ||
            mime == "application/json" ||
            mime == "image/svg+xml" ||
            mime == "model/gltf+json"

    fun sanitizeRelPath(rawPath: String?): String? {
        if (rawPath == null) return ""
        val decoded = runCatching { URLDecoder.decode(rawPath, "UTF-8") }.getOrDefault(rawPath)
        if ('\u0000' in decoded || '\\' in decoded) return null
        val segments = decoded.split('/')
        val out = ArrayList<String>(segments.size)
        for (seg in segments) {
            when (seg) {
                "", "." -> continue
                ".." -> return null
                else -> out.add(seg)
            }
        }
        return out.joinToString("/")
    }

    fun encodeUrlPath(relPath: String): String =
        relPath.split('/').filter { it.isNotEmpty() }.joinToString("/") { Uri.encode(it) }

    fun errorResponse(code: Int, reason: String, body: String): WebResourceResponse {
        val bytes = body.toByteArray(Charsets.UTF_8)
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            code,
            reason,
            mapOf(
                "Cache-Control" to "no-store",
                "Access-Control-Allow-Origin" to VIRTUAL_ORIGIN
            ),
            ByteArrayInputStream(bytes)
        )
    }

    fun baseHeaders(contentLength: Long? = null): MutableMap<String, String> {
        val m = HashMap<String, String>()
        m["Cache-Control"] = "no-store, no-cache, must-revalidate"
        m["Access-Control-Allow-Origin"] = VIRTUAL_ORIGIN
        m["Cross-Origin-Resource-Policy"] = "same-origin"
        m["Accept-Ranges"] = "bytes"
        if (contentLength != null && contentLength >= 0L) {
            m["Content-Length"] = contentLength.toString()
        }
        return m
    }
}

/**
 * Bo giai quyet tai nguyen ao cho https://localfm.app/ (khong mo cong TCP, khoa chat sandbox).
 */
private class VirtualOriginResolver(
    private val context: Context,
    private val session: WebSession
) {
    private val libsRootCanon: File? = runCatching { WebRunnerEngine.sharedLibsDir().canonicalFile }.getOrNull()
    private val localRootCanon: File? = (session as? WebSession.LocalDir)?.let { s ->
        runCatching { s.rootDir.canonicalFile }.getOrNull()
    }

    private var zipFile: ZipFile? = null
    private var zipPrefix: String = ""
    private var zipEntryMap: Map<String, String> = emptyMap()
    private var zipResolvedEntry: String? = null
    var initError: String? = null
        private set

    // Cache cay thu muc cho SAF de tai asset Three.js nhanh
    private val safDirCache = ConcurrentHashMap<String, Map<String, SafItem>>()

    init {
        val zipSess = session as? WebSession.ZipArchive
        if (zipSess != null) {
            runCatching {
                val zf = ZipFile(zipSess.zipFile)
                zipFile = zf
                val entries = ArrayList<String>()
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (!e.isDirectory) {
                        val norm = WebRunnerEngine.sanitizeRelPath(e.name)
                        if (!norm.isNullOrEmpty()) entries.add(norm)
                    }
                }
                val htmls = entries.filter { WebRunnerEngine.isHtmlFile(it) }
                val picked = htmls.minWithOrNull(
                    compareBy<String>(
                        { !(it.substringAfterLast('/').equals("index.html", ignoreCase = true) || it.substringAfterLast('/').equals("index.htm", ignoreCase = true)) },
                        { it.count { ch -> ch == '/' } },
                        { it.length }
                    )
                )
                if (picked == null) {
                    initError = "Gói .zip không chứa tệp .html/.htm nào."
                } else {
                    val slash = picked.lastIndexOf('/')
                    zipPrefix = if (slash >= 0) picked.substring(0, slash + 1) else ""
                    zipResolvedEntry = if (slash >= 0) picked.substring(slash + 1) else picked
                    val map = HashMap<String, String>(entries.size * 2)
                    val en2 = zf.entries()
                    while (en2.hasMoreElements()) {
                        val e = en2.nextElement()
                        if (e.isDirectory) continue
                        val norm = WebRunnerEngine.sanitizeRelPath(e.name) ?: continue
                        if (zipPrefix.isEmpty() || norm.startsWith(zipPrefix)) {
                            val rel = norm.removePrefix(zipPrefix)
                            map[rel] = e.name
                            map[rel.lowercase(Locale.ROOT)] = e.name
                        }
                    }
                    zipEntryMap = map
                }
            }.onFailure { err ->
                initError = "Không đọc được gói .zip: ${err.message}"
            }
        }
    }

    fun initialUrl(): String? {
        if (initError != null) return null
        val rel = when (val s = session) {
            is WebSession.LocalDir -> s.entryRelative
            is WebSession.ZipArchive -> zipResolvedEntry ?: return null
            is WebSession.SafProject -> s.entryName
            is WebSession.DeepDir -> s.entryRelative
        }
        return "${WebRunnerEngine.VIRTUAL_ORIGIN}/${WebRunnerEngine.encodeUrlPath(rel)}"
    }

    fun resolve(reqPath: String?, rangeHeader: String?): WebResourceResponse {
        val relRaw = WebRunnerEngine.sanitizeRelPath(reqPath)
            ?: return WebRunnerEngine.errorResponse(403, "Forbidden", "Chặn đường dẫn leo thư mục.")
        val rel = relRaw.ifEmpty {
            when (val s = session) {
                is WebSession.LocalDir -> s.entryRelative
                is WebSession.ZipArchive -> zipResolvedEntry ?: "index.html"
                is WebSession.SafProject -> s.entryName
                is WebSession.DeepDir -> s.entryRelative
            }
        }

        // Kho thu vien dung chung ngoai tuyen: https://localfm.app/__libs__/...
        if (rel.startsWith(WebRunnerEngine.LIBS_PREFIX)) {
            val libRel = rel.removePrefix(WebRunnerEngine.LIBS_PREFIX)
            val libsRoot = libsRootCanon
                ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Chưa có thư mục /LocalFM/libs")
            return serveLocalFileSandboxed(libsRoot, libRel, rangeHeader)
        }

        return when (val s = session) {
            is WebSession.LocalDir -> {
                val rootCanon = localRootCanon
                    ?: return WebRunnerEngine.errorResponse(500, "Error", "Không mở được thư mục dự án.")
                serveLocalFileSandboxed(rootCanon, rel, rangeHeader)
            }
            is WebSession.ZipArchive -> serveZipEntry(rel)
            is WebSession.SafProject -> serveSafEntry(s, rel)
            is WebSession.DeepDir -> serveDeepEntry(s, rel)
        }
    }

    private fun serveLocalFileSandboxed(rootCanon: File, rel: String, rangeHeader: String?): WebResourceResponse {
        val candidate = runCatching { File(rootCanon, rel).canonicalFile }.getOrNull()
            ?: return WebRunnerEngine.errorResponse(403, "Forbidden", "Đường dẫn không hợp lệ.")
        val rootPrefix = rootCanon.path.trimEnd('/') + "/"
        if (candidate.path != rootCanon.path && !candidate.path.startsWith(rootPrefix)) {
            return WebRunnerEngine.errorResponse(403, "Forbidden", "Chặn đọc tệp ngoài hộp cát dự án.")
        }
        val target = if (candidate.isDirectory) {
            File(candidate, "index.html").takeIf { it.isFile } ?: File(candidate, "index.htm")
        } else {
            candidate
        }
        if (!target.exists() || !target.isFile || !target.canRead()) {
            return WebRunnerEngine.errorResponse(404, "Not Found", "Không thấy: $rel")
        }
        val mime = WebRunnerEngine.mimeTypeFor(target.name)
        val enc = if (WebRunnerEngine.isTextMime(mime)) "utf-8" else null
        val total = target.length()

        if (!rangeHeader.isNullOrBlank() && total > 0L) {
            val m = Regex("^bytes=(\\d*)-(\\d*)$").matchEntire(rangeHeader.trim().lowercase(Locale.ROOT))
            if (m != null) {
                val sStr = m.groupValues[1]
                val eStr = m.groupValues[2]
                val start = if (sStr.isNotEmpty()) sStr.toLongOrNull() ?: 0L else 0L
                val end = if (eStr.isNotEmpty()) (eStr.toLongOrNull() ?: (total - 1L)).coerceAtMost(total - 1L) else (total - 1L)
                if (start in 0L..end && end < total) {
                    val len = end - start + 1L
                    val headers = WebRunnerEngine.baseHeaders(len)
                    headers["Content-Range"] = "bytes $start-$end/$total"
                    return WebResourceResponse(
                        mime,
                        enc,
                        206,
                        "Partial Content",
                        headers,
                        BoundedFileInputStream(target, start, len)
                    )
                }
            }
        }

        val headers = WebRunnerEngine.baseHeaders(total)
        return WebResourceResponse(mime, enc, 200, "OK", headers, FileInputStream(target))
    }

    private fun serveZipEntry(rel: String): WebResourceResponse {
        val zf = zipFile ?: return WebRunnerEngine.errorResponse(500, "Error", "Chưa mở gói .zip.")
        val exactName = zipEntryMap[rel] ?: zipEntryMap[rel.lowercase(Locale.ROOT)]
            ?: zipEntryMap["$rel/index.html"]
            ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không thấy trong .zip: $rel")
        val entry = zf.getEntry(exactName)
            ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không thấy entry: $rel")
        val mime = WebRunnerEngine.mimeTypeFor(exactName)
        val enc = if (WebRunnerEngine.isTextMime(mime)) "utf-8" else null
        val headers = WebRunnerEngine.baseHeaders(entry.size.takeIf { it >= 0L })
        return WebResourceResponse(mime, enc, 200, "OK", headers, zf.getInputStream(entry))
    }

    private fun serveSafEntry(sess: WebSession.SafProject, rel: String): WebResourceResponse {
        // Tep chinh: mo thang bang entryUri de an 100%
        if (rel == sess.entryName) {
            val ins = runCatching { context.contentResolver.openInputStream(sess.entryUri) }.getOrNull()
                ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không đọc được tệp SAF.")
            val mime = WebRunnerEngine.mimeTypeFor(sess.entryName)
            return WebResourceResponse(mime, if (WebRunnerEngine.isTextMime(mime)) "utf-8" else null, 200, "OK", WebRunnerEngine.baseHeaders(), ins)
        }
        val treeUri = sess.treeUri ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không có quyền duyệt thư mục SAF.")
        val baseDocId = sess.parentDocId ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không xác định được thư mục cha SAF.")

        val segs = rel.split('/').filter { it.isNotEmpty() }
        var curDocId = baseDocId
        var foundItem: SafItem? = null
        for ((i, seg) in segs.withIndex()) {
            val map = safDirCache.computeIfAbsent(curDocId) { dirId ->
                val list = TermuxSafOps.listChildren(context, treeUri, dirId, true, SortOrder.NAME_ASC).getOrDefault(emptyList())
                list.associateBy { it.name }
            }
            val item = map[seg] ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không thấy trong Termux: $rel")
            if (i < segs.lastIndex) {
                if (!item.isDir) return WebRunnerEngine.errorResponse(404, "Not Found", "Không phải thư mục: $seg")
                curDocId = item.docId
            } else {
                foundItem = item
            }
        }
        val target = foundItem ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không thấy: $rel")
        val ins = runCatching { context.contentResolver.openInputStream(target.uri) }.getOrNull()
            ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không mở được: $rel")
        val mime = WebRunnerEngine.mimeTypeFor(target.name)
        return WebResourceResponse(mime, if (WebRunnerEngine.isTextMime(mime)) "utf-8" else null, 200, "OK", WebRunnerEngine.baseHeaders(target.size.takeIf { it > 0L }), ins)
    }

    private fun serveDeepEntry(sess: WebSession.DeepDir, rel: String): WebResourceResponse {
        val fullPath = "${sess.rootDirPath.trimEnd('/')}/$rel"
        val pfd = DeepBridgeClient.openFd(fullPath, writeMode = false).getOrNull()
            ?: return WebRunnerEngine.errorResponse(404, "Not Found", "Không đọc được từ Vùng sâu: $rel")
        val mime = WebRunnerEngine.mimeTypeFor(rel)
        val enc = if (WebRunnerEngine.isTextMime(mime)) "utf-8" else null
        val sz = pfd.statSize.takeIf { it >= 0L }
        val stream = object : FileInputStream(pfd.fileDescriptor) {
            override fun close() {
                try { super.close() } finally { runCatching { pfd.close() } }
            }
        }
        return WebResourceResponse(mime, enc, 200, "OK", WebRunnerEngine.baseHeaders(sz), stream)
    }

    fun close() {
        safDirCache.clear()
        runCatching { zipFile?.close() }
        zipFile = null
    }
}

private class BoundedFileInputStream(
    file: File,
    start: Long,
    private var remaining: Long
) : InputStream() {
    private val raf = RandomAccessFile(file, "r").apply { seek(start) }

    override fun read(): Int {
        if (remaining <= 0L) return -1
        val b = raf.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0L) return -1
        val toRead = minOf(len.toLong(), remaining).toInt()
        val n = raf.read(b, off, toRead)
        if (n > 0) remaining -= n.toLong()
        return n
    }

    override fun close() {
        runCatching { raf.close() }
    }
}

private class WebRunnerJsBridge(
    private val onFps: (Int) -> Unit
) {
    @JavascriptInterface
    fun reportFps(fps: Int) {
        onFps(fps.coerceIn(0, 240))
    }
}

private const val FPS_PROBE_JS = """
(function(){
  if(window.__lfmFpsInstalled) return;
  window.__lfmFpsInstalled = true;
  var frames = 0, last = performance.now();
  function tick(now){
    frames++;
    var dt = now - last;
    if(dt >= 500){
      var fps = Math.round((frames * 1000) / dt);
      frames = 0; last = now;
      try { if(window.LocalFmHost) window.LocalFmHost.reportFps(fps); } catch(e){}
    }
    requestAnimationFrame(tick);
  }
  requestAnimationFrame(tick);
})();
"""

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebRunnerOverlay(
    session: WebSession,
    reloadToken: Int = 0,
    onEditCode: ((DocSource) -> Unit)? = null,
    onStatus: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val activity = remember(context) {
        var c: Context? = context
        var act: Activity? = null
        while (c is ContextWrapper) {
            if (c is Activity) {
                act = c
                break
            }
            c = c.baseContext
        }
        act
    }

    val resolver = remember(session) { VirtualOriginResolver(context.applicationContext, session) }
    val allowExternalNet = remember(session) { AtomicBoolean(false) }

    var netUnlocked by remember(session) { mutableStateOf(false) }
    var blockedCount by remember(session) { mutableStateOf(0) }
    var blockedHosts by remember(session) { mutableStateOf<List<String>>(emptyList()) }
    var fps by remember(session) { mutableStateOf(0) }
    var showFps by remember(session) { mutableStateOf(true) }
    var immersive by remember(session) { mutableStateOf(false) }
    var orientLock by remember(session) { mutableStateOf(WebOrientLock.AUTO) }
    var showConsole by remember(session) { mutableStateOf(false) }
    var consoleOnlyErr by remember(session) { mutableStateOf(false) }
    var jsCmd by remember(session) { mutableStateOf("") }
    var pageTitle by remember(session) { mutableStateOf(session.title) }
    var loadProgress by remember(session) { mutableStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val consoleLogs = remember(session) { mutableStateListOf<WebConsoleEntry>() }
    var logSeq by remember(session) { mutableStateOf(0L) }

    val errorCount = consoleLogs.count { it.level == "ERR" }

    fun appendLog(level: String, msg: String, src: String) {
        logSeq++
        if (consoleLogs.size >= 250) consoleLogs.removeAt(0)
        consoleLogs.add(WebConsoleEntry(logSeq, level, msg, src))
    }

    // Tai lai nong khi nguoi dung sua code va luu lai tu DocumentStudio
    LaunchedEffect(reloadToken) {
        if (reloadToken > 0) {
            blockedCount = 0
            blockedHosts = emptyList()
            webViewRef?.reload()
        }
    }

    // Ap dung Khoa xoay man hinh + Giu sang man hinh + Toan man hinh (Immersive)
    DisposableEffect(activity, orientLock, immersive) {
        val win = activity?.window
        win?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        activity?.requestedOrientation = orientLock.flag
        if (win != null) {
            val ctrl = WindowCompat.getInsetsController(win, win.decorView)
            if (immersive) {
                ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctrl.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {}
    }

    // Don sach WebView, ZipFile, xoay man hinh va thanh he thong khi dong WebRunner
    DisposableEffect(session) {
        onDispose {
            val win = activity?.window
            win?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (win != null) {
                WindowCompat.getInsetsController(win, win.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    wv.removeJavascriptInterface("LocalFmHost")
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            webViewRef = null
            resolver.close()
        }
    }

    BackHandler(enabled = true) {
        when {
            showConsole -> showConsole = false
            immersive -> immersive = false
            webViewRef?.canGoBack() == true -> webViewRef?.goBack()
            else -> onClose()
        }
    }

    val editSource: DocSource? = remember(session) {
        when (session) {
            is WebSession.LocalDir -> session.entryDocSource()
            is WebSession.SafProject -> session.entryDocSource()
            is WebSession.DeepDir -> session.entryDocSource()
            is WebSession.ZipArchive -> null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WrBg)
            .then(if (immersive) Modifier else Modifier.statusBarsPadding().navigationBarsPadding())
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Thanh dieu khien tren (an di khi bat Toan man hinh)
            if (!immersive) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(WrBar)
                        .border(0.6.dp, WrBorder)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        WrChip("✕", Color(0xFF7F1D1D), Color.White) { onClose() }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pageTitle,
                                color = WrTextMain,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = (if (netUnlocked) "Mở CDN tạm" else "Kín 100%") +
                                    " • ${session.subtitle}",
                                color = if (netUnlocked) WrAmber else WrGreen,
                                fontSize = 9.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (showFps) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Color(0xFF0B1320))
                                    .border(0.6.dp, WrBorder, RoundedCornerShape(5.dp))
                                    .clickable { showFps = !showFps }
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "${fps} FPS",
                                    color = if (fps >= 50) WrGreen else if (fps >= 25) WrAmber else WrTextSub,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        WrChip("↻", Color(0xFF1F2937), WrTextMain) {
                            blockedCount = 0
                            blockedHosts = emptyList()
                            webViewRef?.reload()
                        }
                    }

                    // Hang cong cu choi game & dev nhanh
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        WrChip("⛶ Toàn màn", FmTheme.c.selectionBg, WrAccent) { immersive = true }
                        WrChip("↻ Xoay: ${orientLock.label}", WrCard, WrTextMain) {
                            val all = WebOrientLock.values()
                            orientLock = all[(orientLock.ordinal + 1) % all.size]
                        }
                        WrChip(
                            label = if (errorCount > 0) "Console ($errorCount lỗi)" else "Console (${consoleLogs.size})",
                            bg = if (errorCount > 0) Color(0xFF7F1D1D) else if (showConsole) FmTheme.c.selectionBg else WrCard,
                            fg = if (errorCount > 0) Color.White else if (showConsole) WrAccent else WrTextMain
                        ) { showConsole = !showConsole }
                        if (editSource != null && onEditCode != null) {
                            WrChip("✎ Sửa code", Color(0xFF064E3B), WrGreen) {
                                onEditCode(editSource)
                            }
                        }
                        WrChip(
                            label = if (netUnlocked) "🌐 Đang mở CDN" else "🛡 Kín (Bật CDN)",
                            bg = if (netUnlocked) Color(0xFF78350F) else WrCard,
                            fg = if (netUnlocked) WrAmber else WrTextSub
                        ) {
                            val next = !netUnlocked
                            netUnlocked = next
                            allowExternalNet.set(next)
                            if (next) {
                                blockedCount = 0
                                blockedHosts = emptyList()
                                onStatus("Đã mở mạng tạm cho phiên WebRunner này (đóng là tự khóa)")
                            } else {
                                onStatus("Đã khóa kín WebRunner (Offline Sandbox)")
                            }
                            webViewRef?.reload()
                        }
                        if (!showFps) {
                            WrChip("Hiện FPS", WrCard, WrTextSub) { showFps = true }
                        }
                    }

                    // Canh bao khi co ket noi ra ngoai (CDN Three.js...) bi tuong lua chan
                    if (!netUnlocked && blockedCount > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color(0xFF451A03))
                                .border(0.8.dp, WrAmber.copy(alpha = 0.7f), RoundedCornerShape(7.dp))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Đã chặn $blockedCount kết nối ngoài (${blockedHosts.take(2).joinToString(", ")})",
                                color = Color(0xFFFEF3C7),
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 6.dp)
                            )
                            WrChip("Mở mạng phiên này", Color(0xFFB45309), Color.White) {
                                netUnlocked = true
                                allowExternalNet.set(true)
                                blockedCount = 0
                                blockedHosts = emptyList()
                                webViewRef?.reload()
                            }
                        }
                    }
                }
            }

            // Thanh tien do tai trang mong
            if (loadProgress in 1..99 && !immersive) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(loadProgress / 100f)
                        .height(2.dp)
                        .background(WrAccent)
                )
            }

            // Vung WebView chinh (hoac thong bao loi neu .zip khong co HTML)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val initErr = resolver.initError
                val startUrl = remember(resolver) { resolver.initialUrl() }
                if (initErr != null || startUrl == null) {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(initErr ?: "Không khởi tạo được trang Web.", color = WrDanger, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        WrChip("Đóng", FmTheme.c.surfaceAlt, WrTextMain) { onClose() }
                    }
                } else {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                setBackgroundColor(AndroidColor.parseColor("#07090E"))
                                setLayerType(View.LAYER_TYPE_HARDWARE, null)

                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    databaseEnabled = true
                                    mediaPlaybackRequiresUserGesture = false
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    setSupportZoom(true)
                                    builtInZoomControls = true
                                    displayZoomControls = false
                                    textZoom = 100
                                    cacheMode = WebSettings.LOAD_NO_CACHE
                                    // Khoa chat tat ca dac quyen doc tep file:// nguy hiem
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    @Suppress("DEPRECATION")
                                    allowFileAccessFromFileURLs = false
                                    @Suppress("DEPRECATION")
                                    allowUniversalAccessFromFileURLs = false
                                    setGeolocationEnabled(false)
                                }

                                addJavascriptInterface(
                                    WebRunnerJsBridge { newFps ->
                                        mainHandler.post { fps = newFps }
                                    },
                                    "LocalFmHost"
                                )

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        mainHandler.post { loadProgress = newProgress }
                                    }

                                    override fun onReceivedTitle(view: WebView?, title: String?) {
                                        if (!title.isNullOrBlank() && !title.startsWith("https://localfm.app")) {
                                            mainHandler.post { pageTitle = title }
                                        }
                                    }

                                    override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                                        if (cm != null) {
                                            val lv = when (cm.messageLevel()) {
                                                ConsoleMessage.MessageLevel.ERROR -> "ERR"
                                                ConsoleMessage.MessageLevel.WARNING -> "WARN"
                                                else -> "LOG"
                                            }
                                            val src = "${cm.sourceId()?.substringAfterLast('/') ?: ""}:${cm.lineNumber()}"
                                            val msg = cm.message() ?: ""
                                            mainHandler.post { appendLog(lv, msg, src) }
                                        }
                                        return true
                                    }

                                    override fun onPermissionRequest(request: PermissionRequest?) {
                                        // Tu choi camera/micro mac dinh de giu kin rieng tu
                                        request?.deny()
                                    }
                                }

                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): WebResourceResponse? {
                                        val uri = request?.url ?: return null
                                        val scheme = (uri.scheme ?: "").lowercase(Locale.ROOT)
                                        if (scheme == "data" || scheme == "blob" || scheme == "about") return null

                                        val host = (uri.host ?: "").lowercase(Locale.ROOT)
                                        if (host == WebRunnerEngine.VIRTUAL_HOST) {
                                            val range = request.requestHeaders?.entries
                                                ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                                                ?.value
                                            return resolver.resolve(uri.path, range)
                                        }

                                        // Tuong lua mang ngoai: mac dinh chan sach
                                        if (!allowExternalNet.get()) {
                                            val h = host.ifEmpty { uri.toString().take(40) }
                                            mainHandler.post {
                                                blockedCount++
                                                if (h !in blockedHosts && blockedHosts.size < 8) {
                                                    blockedHosts = blockedHosts + h
                                                }
                                                appendLog("WARN", "Tường lửa chặn: $uri", "Firewall")
                                            }
                                            return WebRunnerEngine.errorResponse(
                                                403,
                                                "Blocked by LocalFM Sandbox",
                                                "Blocked external host: $h"
                                            )
                                        }
                                        return null
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val uri = request?.url ?: return true
                                        val host = (uri.host ?: "").lowercase(Locale.ROOT)
                                        if (host == WebRunnerEngine.VIRTUAL_HOST) return false
                                        if (!allowExternalNet.get()) {
                                            val h = host.ifEmpty { uri.toString().take(40) }
                                            mainHandler.post {
                                                blockedCount++
                                                if (h !in blockedHosts && blockedHosts.size < 8) {
                                                    blockedHosts = blockedHosts + h
                                                }
                                            }
                                            return true
                                        }
                                        return false
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        view?.evaluateJavascript(FPS_PROBE_JS, null)
                                    }
                                }

                                webViewRef = this
                                loadUrl(startUrl)
                            }
                        }
                    )
                }

                // Vien thuoc nho goc tren-phai khi dang bat Toan man hinh de thoat / xem FPS
                if (immersive) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 10.dp, end = 10.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xAA090B10))
                            .border(0.7.dp, WrBorder, RoundedCornerShape(16.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (showFps) {
                            Text(
                                text = "${fps}fps",
                                color = if (fps >= 50) WrGreen else WrAmber,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        if (errorCount > 0) {
                            Text(
                                text = "$errorCount!",
                                color = WrDanger,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable {
                                    immersive = false
                                    showConsole = true
                                }
                            )
                        }
                        Text(
                            text = "Thu gọn",
                            color = WrAccent,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { immersive = false }
                        )
                    }
                }
            }

            // Mini Console soi loi JS & chay lenh truc tiep
            if (showConsole && !immersive) {
                val shownLogs = if (consoleOnlyErr) consoleLogs.filter { it.level == "ERR" } else consoleLogs
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .background(Color(0xFF0B0F18))
                        .border(0.8.dp, WrBorder)
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            WrChip(
                                label = "Tất cả (${consoleLogs.size})",
                                bg = if (!consoleOnlyErr) FmTheme.c.selectionBg else WrCard,
                                fg = if (!consoleOnlyErr) WrAccent else WrTextSub
                            ) { consoleOnlyErr = false }
                            WrChip(
                                label = "Lỗi ($errorCount)",
                                bg = if (consoleOnlyErr) Color(0xFF7F1D1D) else WrCard,
                                fg = if (consoleOnlyErr) Color.White else WrDanger
                            ) { consoleOnlyErr = true }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            WrChip("Chép", WrCard, WrTextMain) {
                                val text = shownLogs.joinToString("\n") { "[${it.level}] ${it.source}: ${it.message}" }
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("WebRunner Console", text))
                                onStatus("Đã chép ${shownLogs.size} dòng Console")
                            }
                            WrChip("Xóa", WrCard, WrTextSub) { consoleLogs.clear() }
                            WrChip("✕", WrCard, WrTextSub) { showConsole = false }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        items(shownLogs, key = { it.id }) { entry ->
                            val c = when (entry.level) {
                                "ERR" -> WrDanger
                                "WARN" -> WrAmber
                                else -> Color(0xFFCBD5E1)
                            }
                            Text(
                                text = "[${entry.level}] ${entry.source} • ${entry.message}",
                                color = c,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    // O go lenh JS truc tiep (eval)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(WrCard)
                            .border(0.6.dp, WrBorder, RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(">", color = WrAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Box(modifier = Modifier.weight(1f)) {
                            if (jsCmd.isEmpty()) {
                                Text("Gõ lệnh JS kiểm thử...", color = WrTextSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                            BasicTextField(
                                value = jsCmd,
                                onValueChange = { jsCmd = it },
                                singleLine = true,
                                textStyle = TextStyle(color = WrTextMain, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                                cursorBrush = SolidColor(WrAccent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        WrChip("Chạy", Color(0xFF047857), Color.White) {
                            val code = jsCmd.trim()
                            if (code.isNotEmpty()) {
                                appendLog("LOG", "> $code", "eval")
                                jsCmd = ""
                                webViewRef?.evaluateJavascript(code) { res ->
                                    mainHandler.post { appendLog("LOG", "← $res", "eval") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WrChip(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(label, color = fg, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
