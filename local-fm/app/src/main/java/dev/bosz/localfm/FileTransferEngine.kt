package dev.bosz.localfm

import java.nio.file.Files
import java.nio.file.LinkOption
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class FolderMeta(
    val subDirs: Int,
    val files: Int
)

object FolderMetaCache {
    private val localCache = ConcurrentHashMap<String, FolderMeta>()
    private val safCache = ConcurrentHashMap<String, FolderMeta>()
    private val deepCache = ConcurrentHashMap<String, FolderMeta>()
    @Volatile private var ramLocalVis: Map<String, FolderMeta> = emptyMap()
    @Volatile private var ramLocalAll: Map<String, FolderMeta> = emptyMap()
    @Volatile private var ramSafVis: Map<String, FolderMeta> = emptyMap()
    @Volatile private var ramSafAll: Map<String, FolderMeta> = emptyMap()
    @Volatile private var ramDeepVis: Map<String, FolderMeta> = emptyMap()
    @Volatile private var ramDeepAll: Map<String, FolderMeta> = emptyMap()

    private val localInFlight = HashMap<String, MutableList<(FolderMeta) -> Unit>>()
    private val safInFlight = HashMap<String, MutableList<(FolderMeta) -> Unit>>()
    private val deepInFlight = HashMap<String, MutableList<(FolderMeta) -> Unit>>()
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    fun invalidateAll() {
        localCache.clear()
        safCache.clear()
        deepCache.clear()
        ramLocalVis = emptyMap()
        ramLocalAll = emptyMap()
        ramSafVis = emptyMap()
        ramSafAll = emptyMap()
        ramDeepVis = emptyMap()
        ramDeepAll = emptyMap()
    }

    fun rebuildFromRamIndex(entries: List<RamIndexEntry>) {
        val visD = HashMap<String, Int>(1024)
        val visF = HashMap<String, Int>(1024)
        val allD = HashMap<String, Int>(1024)
        val allF = HashMap<String, Int>(1024)
        val dirs = HashSet<String>(1024)
        for (e in entries) {
            dirs.add(e.parent)
            if (e.isDir) {
                dirs.add(e.path)
                allD[e.parent] = (allD[e.parent] ?: 0) + 1
                if (!e.name.startsWith(".")) visD[e.parent] = (visD[e.parent] ?: 0) + 1
            } else {
                allF[e.parent] = (allF[e.parent] ?: 0) + 1
                if (!e.name.startsWith(".")) visF[e.parent] = (visF[e.parent] ?: 0) + 1
            }
        }
        val mVis = HashMap<String, FolderMeta>(dirs.size)
        val mAll = HashMap<String, FolderMeta>(dirs.size)
        for (d in dirs) {
            mVis[d] = FolderMeta(visD[d] ?: 0, visF[d] ?: 0)
            mAll[d] = FolderMeta(allD[d] ?: 0, allF[d] ?: 0)
        }
        ramLocalVis = mVis
        ramLocalAll = mAll
    }

    fun rebuildFromSafEntries(entries: List<SafCachedEntry>) {
        val visD = HashMap<String, Int>(512)
        val visF = HashMap<String, Int>(512)
        val allD = HashMap<String, Int>(512)
        val allF = HashMap<String, Int>(512)
        val dirs = HashSet<String>(512)
        for (e in entries) {
            dirs.add(e.parentDocId)
            if (e.isDir) {
                dirs.add(e.docId)
                allD[e.parentDocId] = (allD[e.parentDocId] ?: 0) + 1
                if (!e.name.startsWith(".")) visD[e.parentDocId] = (visD[e.parentDocId] ?: 0) + 1
            } else {
                allF[e.parentDocId] = (allF[e.parentDocId] ?: 0) + 1
                if (!e.name.startsWith(".")) visF[e.parentDocId] = (visF[e.parentDocId] ?: 0) + 1
            }
        }
        val mVis = HashMap<String, FolderMeta>(dirs.size)
        val mAll = HashMap<String, FolderMeta>(dirs.size)
        for (d in dirs) {
            mVis[d] = FolderMeta(visD[d] ?: 0, visF[d] ?: 0)
            mAll[d] = FolderMeta(allD[d] ?: 0, allF[d] ?: 0)
        }
        ramSafVis = mVis
        ramSafAll = mAll
    }

    fun rebuildFromDeepEntries(entries: List<DeepCachedEntry>) {
        val visD = HashMap<String, Int>(512)
        val visF = HashMap<String, Int>(512)
        val allD = HashMap<String, Int>(512)
        val allF = HashMap<String, Int>(512)
        val dirs = HashSet<String>(512)
        for (e in entries) {
            dirs.add(e.parent)
            if (e.isDir) {
                dirs.add(e.path)
                allD[e.parent] = (allD[e.parent] ?: 0) + 1
                if (!e.name.startsWith(".")) visD[e.parent] = (visD[e.parent] ?: 0) + 1
            } else {
                allF[e.parent] = (allF[e.parent] ?: 0) + 1
                if (!e.name.startsWith(".")) visF[e.parent] = (visF[e.parent] ?: 0) + 1
            }
        }
        val mVis = HashMap<String, FolderMeta>(dirs.size)
        val mAll = HashMap<String, FolderMeta>(dirs.size)
        for (d in dirs) {
            mVis[d] = FolderMeta(visD[d] ?: 0, visF[d] ?: 0)
            mAll[d] = FolderMeta(allD[d] ?: 0, allF[d] ?: 0)
        }
        ramDeepVis = mVis
        ramDeepAll = mAll
    }

    fun getLocal(path: String, showHidden: Boolean): FolderMeta? =
        localCache["$path|$showHidden"] ?: (if (showHidden) ramLocalAll[path] else ramLocalVis[path])

    fun loadLocal(dir: File, showHidden: Boolean, onReady: (FolderMeta) -> Unit) {
        getLocal(dir.path, showHidden)?.let {
            onReady(it)
            return
        }
        val key = "${dir.path}|$showHidden"
        val startWork = synchronized(localInFlight) {
            val list = localInFlight[key]
            if (list != null) {
                list.add(onReady)
                false
            } else {
                localInFlight[key] = mutableListOf(onReady)
                true
            }
        }
        if (!startWork) return
        pool.execute {
            val meta = runCatching {
                val kids = dir.listFiles() ?: emptyArray()
                var d = 0
                var f = 0
                for (k in kids) {
                    if (!showHidden && k.name.startsWith(".")) continue
                    if (k.isDirectory) d++ else f++
                }
                FolderMeta(d, f)
            }.getOrElse { FolderMeta(0, 0) }
            localCache[key] = meta
            val cbs = synchronized(localInFlight) { localInFlight.remove(key) ?: emptyList() }
            main.post { cbs.forEach { it(meta) } }
        }
    }

    fun getSaf(docId: String, showHidden: Boolean): FolderMeta? =
        safCache["$docId|$showHidden"] ?: (if (showHidden) ramSafAll[docId] else ramSafVis[docId])

    fun loadSaf(context: Context, treeUri: Uri, docId: String, showHidden: Boolean, onReady: (FolderMeta) -> Unit) {
        getSaf(docId, showHidden)?.let {
            onReady(it)
            return
        }
        val key = "$docId|$showHidden"
        val startWork = synchronized(safInFlight) {
            val list = safInFlight[key]
            if (list != null) {
                list.add(onReady)
                false
            } else {
                safInFlight[key] = mutableListOf(onReady)
                true
            }
        }
        if (!startWork) return
        val appCtx = context.applicationContext
        pool.execute {
            val meta = runCatching {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                val proj = arrayOf(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                )
                var d = 0
                var f = 0
                appCtx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                    val iName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val iMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (c.moveToNext()) {
                        val name = if (iName >= 0) c.getString(iName) ?: "" else ""
                        if (!showHidden && name.startsWith(".")) continue
                        val mime = if (iMime >= 0) c.getString(iMime) ?: "" else ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) d++ else f++
                    }
                }
                FolderMeta(d, f)
            }.getOrElse { FolderMeta(0, 0) }
            safCache[key] = meta
            val cbs = synchronized(safInFlight) { safInFlight.remove(key) ?: emptyList() }
            main.post { cbs.forEach { it(meta) } }
        }
    }

    fun getDeep(path: String, showHidden: Boolean): FolderMeta? =
        deepCache["$path|$showHidden"] ?: (if (showHidden) ramDeepAll[path] else ramDeepVis[path])

    fun loadDeep(path: String, showHidden: Boolean, onReady: (FolderMeta) -> Unit) {
        getDeep(path, showHidden)?.let {
            onReady(it)
            return
        }
        val key = "$path|$showHidden"
        val startWork = synchronized(deepInFlight) {
            val list = deepInFlight[key]
            if (list != null) {
                list.add(onReady)
                false
            } else {
                deepInFlight[key] = mutableListOf(onReady)
                true
            }
        }
        if (!startWork) return
        pool.execute {
            val res = DeepBridgeClient.listDir(path, showHidden, SortOrder.NAME_ASC, computeDeepMtime = false)
            val meta = res.getOrNull()?.let { kids ->
                var d = 0
                var f = 0
                for (k in kids) {
                    if (k.isDir) d++ else f++
                }
                FolderMeta(d, f)
            }
            val cbs = synchronized(deepInFlight) { deepInFlight.remove(key) ?: emptyList() }
            if (meta != null) {
                deepCache[key] = meta
                main.post { cbs.forEach { it(meta) } }
            }
        }
    }

    fun format(meta: FolderMeta, compact: Boolean = false): String {
        return if (compact) {
            "${meta.subDirs}TM·${meta.files}T"
        } else {
            "${meta.subDirs} TM • ${meta.files} tệp"
        }
    }
}

enum class TransferKind(val title: String, val verb: String, val accentColor: Color) {
    COPY("Đang sao chép", "chép", Color(0xFF34D399)),
    MOVE("Đang di chuyển", "dời", Color(0xFFFBBF24)),
    DELETE("Đang xóa", "xóa", Color(0xFFF87171))
}

data class TransferProgress(
    val kind: TransferKind,
    val destLabel: String,
    val currentItem: String,
    val doneItems: Int,
    val totalItems: Int,
    val doneBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val itemsPerSec: Float,
    val threads: Int,
    val scanning: Boolean,
    val cancelling: Boolean,
    val activeThreads: Int = 1,
    val finished: Boolean = false,
    val failed: Boolean = false,
    val doneMessage: String = ""
)

data class TransferSummary(
    val ok: Int,
    val skipped: Int,
    val fail: Int,
    val cancelled: Boolean,
    val firstErr: String,
    val processedUnits: Int,
    val deletedSafIds: Set<String> = emptySet(),
    val removedSafOccurrenceKeys: Set<String> = emptySet(),
    val elapsedMs: Long
)

class TransferHandle(private val cancelFlag: AtomicBoolean) {
    fun cancel() {
        cancelFlag.set(true)
    }
    fun isCancelled(): Boolean = cancelFlag.get()
}

object FileTransferEngine {
    const val THREAD_COUNT = 8
    private const val COPY_BUF_SIZE = 128 * 1024
    private const val MIN_VISIBLE_MS = 460L
    private const val MIN_DONE_HOLD_MS = 320L

    private val workerSeq = AtomicInteger(0)
    private val coordPool = Executors.newFixedThreadPool(2)
    private val workerPool = Executors.newFixedThreadPool(THREAD_COUNT) { r ->
        Thread(r, "lfm-xfer-worker-${workerSeq.incrementAndGet()}").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun isOnWorkerThread(): Boolean =
        Thread.currentThread().name.startsWith("lfm-xfer-worker-")

    private fun deletePathNoFollow(f: File): Boolean = try {
        Files.deleteIfExists(f.toPath())
    } catch (_: Exception) {
        f.delete()
    }

    private fun uniqueLocalTarget(
        destDir: File,
        name: String,
        isDir: Boolean,
        reservedLower: MutableSet<String>? = null
    ): File {
        fun isTaken(cand: File): Boolean {
            val low = cand.name.lowercase(Locale.ROOT)
            if (reservedLower != null && low in reservedLower) return true
            return FileOps.existsNoFollow(cand)
        }
        val direct = File(destDir, name)
        if (!isTaken(direct)) {
            reservedLower?.add(direct.name.lowercase(Locale.ROOT))
            return direct
        }
        val dot = if (!isDir) name.lastIndexOf('.') else -1
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (i in 1..9999) {
            val cand = File(destDir, "$stem ($i)$ext")
            if (!isTaken(cand)) {
                reservedLower?.add(cand.name.lowercase(Locale.ROOT))
                return cand
            }
        }
        error("Quá nhiều tệp trùng tên trong thư mục đích")
    }

    private fun uniqueDeepChildPath(
        parentDirPath: String,
        existingLower: MutableSet<String>,
        rawName: String,
        isDir: Boolean
    ): Pair<String, String> {
        var cand = rawName
        if (cand.lowercase(Locale.ROOT) in existingLower) {
            val dot = if (!isDir) rawName.lastIndexOf('.') else -1
            val stem = if (dot > 0) rawName.substring(0, dot) else rawName
            val ext = if (dot > 0) rawName.substring(dot) else ""
            var found: String? = null
            for (i in 1..999) {
                val next = "${stem}_$i$ext"
                if (next.lowercase(Locale.ROOT) !in existingLower) {
                    found = next
                    break
                }
            }
            cand = found ?: error("Quá nhiều tệp trùng tên trong thư mục đích")
        }
        existingLower.add(cand.lowercase(Locale.ROOT))
        return cand to File(parentDirPath, cand).path
    }

    private fun isProtectedRoot(target: File): Boolean {
        val canon = runCatching { target.canonicalPath }.getOrElse { target.path }
        val rootCanon = runCatching { FileOps.rootStorage.canonicalPath }.getOrElse { FileOps.rootStorage.path }
        return canon == "/" || canon == "/storage" || canon == "/storage/emulated" || canon == rootCanon
    }

    private fun isSameOrSubPath(src: File, destDir: File): Boolean {
        val s = runCatching { src.canonicalPath }.getOrElse { src.path }
        val d = runCatching { destDir.canonicalPath }.getOrElse { destDir.path }
        return d == s || d.startsWith(s + File.separator)
    }

    private fun isSameOrSubPathStr(srcPath: String, destDirPath: String): Boolean {
        val s = srcPath.trimEnd('/')
        val d = destDirPath.trimEnd('/')
        return d == s || d.startsWith("$s/")
    }

    private class ProgressEmitter(
        private val kind: TransferKind,
        private val destLabel: String,
        private val cancelFlag: AtomicBoolean,
        private val onProgress: (TransferProgress) -> Unit
    ) {
        val startMs = System.currentTimeMillis()
        val doneItems = AtomicInteger(0)
        val totalItems = AtomicInteger(0)
        val doneBytes = AtomicLong(0L)
        val totalBytes = AtomicLong(0L)
        val activeWorkers = AtomicInteger(0)
        val peakWorkers = AtomicInteger(1)
        val currentItem = AtomicReference("Đang chuẩn bị...")
        private val lastEmitMs = AtomicLong(0L)

        fun enterWorker() {
            val cur = activeWorkers.incrementAndGet()
            while (true) {
                val p = peakWorkers.get()
                if (cur <= p || peakWorkers.compareAndSet(p, cur)) break
            }
        }

        fun exitWorker() {
            activeWorkers.decrementAndGet()
        }

        fun emit(scanning: Boolean = false, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force) {
                val prev = lastEmitMs.get()
                if (now - prev < 55L) return
                if (!lastEmitMs.compareAndSet(prev, now)) return
            } else {
                lastEmitMs.set(now)
            }
            val elapsedSec = ((now - startMs).coerceAtLeast(80L)) / 1000.0
            val dBytes = doneBytes.get()
            val dItems = doneItems.get()
            val live = activeWorkers.get().coerceIn(0, THREAD_COUNT)
            val snap = TransferProgress(
                kind = kind,
                destLabel = destLabel,
                currentItem = currentItem.get(),
                doneItems = dItems,
                totalItems = totalItems.get(),
                doneBytes = dBytes,
                totalBytes = totalBytes.get(),
                speedBytesPerSec = (dBytes / elapsedSec).toLong(),
                itemsPerSec = (dItems / elapsedSec).toFloat(),
                threads = THREAD_COUNT,
                scanning = scanning,
                cancelling = cancelFlag.get(),
                activeThreads = if (live > 0) live else 1,
                finished = false,
                failed = false,
                doneMessage = ""
            )
            mainHandler.post { onProgress(snap) }
        }

        fun finishAndHold(
            summary: TransferSummary,
            onBeforeDismiss: (() -> Unit)?,
            onDone: (TransferSummary) -> Unit
        ) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val elapsedSec = (elapsed.coerceAtLeast(80L)) / 1000.0
            val dBytes = doneBytes.get()
            val tBytes = totalBytes.get().coerceAtLeast(dBytes)
            val dItems = doneItems.get().coerceAtLeast(summary.ok)
            val tItems = totalItems.get().coerceAtLeast(dItems)
            val secStr = String.format(Locale.US, "%.2fs", elapsed / 1000.0)
            val msg = when {
                summary.cancelled -> "Đã dừng an toàn (${summary.ok} mục • $secStr)"
                summary.fail == 0 -> "Hoàn tất ${summary.ok} mục trong $secStr • Đang đồng bộ..."
                else -> "Xong ${summary.ok}, lỗi ${summary.fail} • Đang đồng bộ..."
            }
            val doneSnap = TransferProgress(
                kind = kind,
                destLabel = destLabel,
                currentItem = msg,
                doneItems = if (!summary.cancelled && summary.fail == 0) tItems else dItems,
                totalItems = tItems,
                doneBytes = if (!summary.cancelled && summary.fail == 0 && tBytes > 0L) tBytes else dBytes,
                totalBytes = tBytes,
                speedBytesPerSec = (dBytes / elapsedSec).toLong(),
                itemsPerSec = (dItems / elapsedSec).toFloat(),
                threads = THREAD_COUNT,
                scanning = false,
                cancelling = summary.cancelled,
                activeThreads = peakWorkers.get().coerceIn(1, THREAD_COUNT),
                finished = true,
                failed = (summary.fail > 0 || summary.cancelled),
                doneMessage = msg
            )
            // Bat nhip chot 100% + kich lam moi ngam ngay lap tuc khi nen dang mo
            mainHandler.post {
                onProgress(doneSnap)
                onBeforeDismiss?.invoke()
            }
            val remainingMin = (MIN_VISIBLE_MS - elapsed).coerceAtLeast(0L)
            val holdMs = maxOf(MIN_DONE_HOLD_MS, remainingMin)
            runCatching { Thread.sleep(holdMs) }
            mainHandler.post { onDone(summary) }
        }
    }

    private fun deleteLocalTreeParallel(
        root: File,
        cancelFlag: AtomicBoolean,
        emitter: ProgressEmitter?
    ): Boolean {
        if (!FileOps.existsNoFollow(root)) return true
        if (FileOps.isSymlink(root) || !FileOps.isDirectoryNoFollow(root)) {
            if (!FileOps.isSymlink(root) && isProtectedRoot(root)) return false
            emitter?.currentItem?.set(root.name)
            val ok = deletePathNoFollow(root) || !FileOps.existsNoFollow(root)
            if (ok) {
                emitter?.doneItems?.incrementAndGet()
                emitter?.emit()
            }
            return ok
        }
        if (isProtectedRoot(root)) return false
        val files = ArrayList<File>()
        val dirs = ArrayList<File>()
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            if (cancelFlag.get()) return false
            val cur = stack.removeLast()
            dirs.add(cur)
            val kids = cur.listFiles() ?: return false
            for (k in kids) {
                if (FileOps.isDirectoryNoFollow(k)) stack.add(k) else files.add(k)
            }
        }
        val runSequential = isOnWorkerThread()
        if (files.isNotEmpty()) {
            if (runSequential) {
                for (f in files) {
                    if (cancelFlag.get()) return false
                    emitter?.currentItem?.set(f.name)
                    if (!deletePathNoFollow(f) && FileOps.existsNoFollow(f)) return false
                    emitter?.doneItems?.incrementAndGet()
                    emitter?.emit()
                }
            } else {
                val chunkSize = ((files.size + THREAD_COUNT - 1) / THREAD_COUNT).coerceAtLeast(1)
                val tasks = files.chunked(chunkSize).map { batch ->
                    Callable<Boolean> {
                        emitter?.enterWorker()
                        try {
                            var allOk = true
                            for (f in batch) {
                                if (cancelFlag.get()) return@Callable false
                                emitter?.currentItem?.set(f.name)
                                if (!deletePathNoFollow(f) && FileOps.existsNoFollow(f)) allOk = false
                                emitter?.doneItems?.incrementAndGet()
                                emitter?.emit()
                            }
                            allOk
                        } finally {
                            emitter?.exitWorker()
                        }
                    }
                }
                val futures = workerPool.invokeAll(tasks)
                var okAll = true
                for (ft in futures) {
                    if (!runCatching { ft.get() }.getOrDefault(false)) okAll = false
                }
                if (!okAll || cancelFlag.get()) return false
            }
        }
        val byDepth = dirs.groupBy { it.path.count { ch -> ch == File.separatorChar } }
            .entries.sortedByDescending { it.key }
        for ((_, levelDirs) in byDepth) {
            if (cancelFlag.get()) return false
            if (runSequential) {
                for (d in levelDirs) {
                    if (cancelFlag.get()) return false
                    if (!deletePathNoFollow(d) && FileOps.existsNoFollow(d)) return false
                    emitter?.doneItems?.incrementAndGet()
                    emitter?.emit()
                }
            } else {
                val chunkSize = ((levelDirs.size + THREAD_COUNT - 1) / THREAD_COUNT).coerceAtLeast(1)
                val tasks = levelDirs.chunked(chunkSize).map { batch ->
                    Callable<Boolean> {
                        emitter?.enterWorker()
                        try {
                            var ok = true
                            for (d in batch) {
                                if (cancelFlag.get()) return@Callable false
                                if (!deletePathNoFollow(d) && FileOps.existsNoFollow(d)) ok = false
                                emitter?.doneItems?.incrementAndGet()
                                emitter?.emit()
                            }
                            ok
                        } finally {
                            emitter?.exitWorker()
                        }
                    }
                }
                val futures = workerPool.invokeAll(tasks)
                for (ft in futures) {
                    if (!runCatching { ft.get() }.getOrDefault(false)) return false
                }
            }
        }
        return !FileOps.existsNoFollow(root)
    }

    fun runDeleteLocal(
        targets: List<File>,
        context: Context? = null,
        onProgress: (TransferProgress) -> Unit,
        onBeforeDismiss: (() -> Unit)? = null,
        onDone: (TransferSummary) -> Unit
    ): TransferHandle {
        val cancelFlag = AtomicBoolean(false)
        val handle = TransferHandle(cancelFlag)
        val emitter = ProgressEmitter(TransferKind.DELETE, "Bộ nhớ máy", cancelFlag, onProgress)
        val appCtx = context?.applicationContext
        emitter.emit(scanning = true, force = true)

        coordPool.execute {
            val allFiles = ArrayList<File>()
            val allDirs = ArrayList<File>()
            val seenPaths = HashSet<String>()
            val scannedPaths = Collections.synchronizedSet(LinkedHashSet<String>())
            var fail = 0
            var firstErr = ""

            for (t in targets) {
                if (cancelFlag.get()) break
                if (!FileOps.existsNoFollow(t)) continue
                val tIsLink = FileOps.isSymlink(t)
                if (!tIsLink && isProtectedRoot(t)) {
                    fail++
                    if (firstErr.isEmpty()) firstErr = "Không được xóa thư mục gốc"
                    continue
                }
                if (tIsLink || !FileOps.isDirectoryNoFollow(t)) {
                    if (seenPaths.add(t.path)) {
                        allFiles.add(t)
                        emitter.totalItems.incrementAndGet()
                    }
                } else {
                    val stack = ArrayDeque<File>()
                    stack.add(t)
                    while (stack.isNotEmpty() && !cancelFlag.get()) {
                        val cur = stack.removeLast()
                        if (!seenPaths.add(cur.path)) continue
                        allDirs.add(cur)
                        emitter.totalItems.incrementAndGet()
                        emitter.currentItem.set("Đang quét: ${cur.name}")
                        emitter.emit(scanning = true)
                        val kids = cur.listFiles()
                        if (kids == null) {
                            if (firstErr.isEmpty()) firstErr = "Không đọc được thư mục ${cur.name}"
                            continue
                        }
                        for (k in kids) {
                            if (FileOps.isDirectoryNoFollow(k)) {
                                stack.add(k)
                            } else if (seenPaths.add(k.path)) {
                                allFiles.add(k)
                                emitter.totalItems.incrementAndGet()
                            }
                        }
                    }
                }
            }

            emitter.emit(scanning = false, force = true)

            if (!cancelFlag.get() && allFiles.isNotEmpty()) {
                val chunkSize = ((allFiles.size + THREAD_COUNT - 1) / THREAD_COUNT).coerceAtLeast(1)
                val tasks = allFiles.chunked(chunkSize).map { batch ->
                    Callable<String?> {
                        emitter.enterWorker()
                        try {
                            var err: String? = null
                            for (f in batch) {
                                if (cancelFlag.get()) break
                                emitter.currentItem.set(f.name)
                                val delOk = deletePathNoFollow(f) || !FileOps.existsNoFollow(f)
                                if (!delOk && err == null) {
                                    err = "Không xóa được ${f.name}"
                                } else if (delOk && scannedPaths.size < 128) {
                                    scannedPaths.add(f.path)
                                }
                                emitter.doneItems.incrementAndGet()
                                emitter.emit()
                            }
                            err
                        } finally {
                            emitter.exitWorker()
                        }
                    }
                }
                val futures = workerPool.invokeAll(tasks)
                for (ft in futures) {
                    val e = runCatching { ft.get() }.getOrNull()
                    if (e != null && firstErr.isEmpty()) firstErr = e
                }
            }

            if (!cancelFlag.get() && allDirs.isNotEmpty()) {
                val byDepth = allDirs.groupBy { it.path.count { ch -> ch == File.separatorChar } }
                    .entries.sortedByDescending { it.key }
                for ((_, levelDirs) in byDepth) {
                    if (cancelFlag.get()) break
                    val chunkSize = ((levelDirs.size + THREAD_COUNT - 1) / THREAD_COUNT).coerceAtLeast(1)
                    val tasks = levelDirs.chunked(chunkSize).map { batch ->
                        Callable<String?> {
                            emitter.enterWorker()
                            try {
                                var err: String? = null
                                for (d in batch) {
                                    if (cancelFlag.get()) break
                                    emitter.currentItem.set(d.name)
                                    if (!deletePathNoFollow(d) && FileOps.existsNoFollow(d) && err == null) {
                                        err = "Không xóa được thư mục ${d.name}"
                                    }
                                    emitter.doneItems.incrementAndGet()
                                    emitter.emit()
                                }
                                err
                            } finally {
                                emitter.exitWorker()
                            }
                        }
                    }
                    val futures = workerPool.invokeAll(tasks)
                    for (ft in futures) {
                        val e = runCatching { ft.get() }.getOrNull()
                        if (e != null && firstErr.isEmpty()) firstErr = e
                    }
                }
            }

            var okRoots = 0
            for (t in targets) {
                if (!FileOps.isSymlink(t) && isProtectedRoot(t)) continue
                if (!FileOps.existsNoFollow(t)) okRoots++ else {
                    fail++
                    if (firstErr.isEmpty()) firstErr = "Không xóa hết ${t.name}"
                }
            }
            FileOps.scanMediaPaths(appCtx, scannedPaths)
            FolderMetaCache.invalidateAll()
            val summary = TransferSummary(
                ok = okRoots,
                skipped = 0,
                fail = fail,
                cancelled = cancelFlag.get(),
                firstErr = firstErr,
                processedUnits = emitter.doneItems.get(),
                elapsedMs = System.currentTimeMillis() - emitter.startMs
            )
            emitter.finishAndHold(summary, onBeforeDismiss, onDone)
        }
        return handle
    }

    private fun copyStreamChunked(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        cancelFlag: AtomicBoolean,
        emitter: ProgressEmitter
    ) {
        val buf = ByteArray(COPY_BUF_SIZE)
        while (true) {
            if (cancelFlag.get()) error("Đã hủy")
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            emitter.doneBytes.addAndGet(n.toLong())
            emitter.emit()
        }
    }

    private fun copyFileChunked(
        src: File,
        dst: File,
        cancelFlag: AtomicBoolean,
        emitter: ProgressEmitter
    ) {
        dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
        var completed = false
        try {
            FileInputStream(src).use { inp ->
                FileOutputStream(dst).use { out ->
                    copyStreamChunked(inp, out, cancelFlag, emitter)
                }
            }
            completed = true
            val lm = src.lastModified()
            if (lm > 0L) dst.setLastModified(lm)
        } finally {
            if (!completed) {
                try { dst.delete() } catch (_: Exception) {}
            }
        }
    }

    fun runPasteToLocal(
        context: Context,
        mode: ClipboardMode,
        entries: List<ClipboardItem>,
        destDir: File,
        onProgress: (TransferProgress) -> Unit,
        onBeforeDismiss: (() -> Unit)? = null,
        onDone: (TransferSummary) -> Unit
    ): TransferHandle {
        val cancelFlag = AtomicBoolean(false)
        val handle = TransferHandle(cancelFlag)
        val kind = if (mode == ClipboardMode.COPY) TransferKind.COPY else TransferKind.MOVE
        val emitter = ProgressEmitter(kind, destDir.name, cancelFlag, onProgress)
        val appCtx = context.applicationContext
        emitter.emit(scanning = true, force = true)

        coordPool.execute {
            if (!destDir.isDirectory) {
                val sum = TransferSummary(0, 0, entries.size, false, "Thư mục đích không hợp lệ", 0, elapsedMs = 0)
                emitter.finishAndHold(sum, onBeforeDismiss, onDone)
                return@execute
            }

            class EntryTracker(
                val localRoot: File? = null,
                val safRoot: SafItem? = null,
                val safTreeUri: Uri? = null,
                val deepRootPath: String? = null,
                val failed: AtomicBoolean = AtomicBoolean(false)
            )

            class LocalTransferJob(
                val tracker: EntryTracker,
                val name: String,
                val dst: File,
                val localSrc: File? = null,
                val safSrcUri: Uri? = null,
                val deepSrcPath: String? = null
            )

            val trackers = ArrayList<EntryTracker>()
            val allJobs = ArrayList<LocalTransferJob>()
            val deletedSafIds = Collections.synchronizedSet(HashSet<String>())
            val removedSafOccurrenceKeys = Collections.synchronizedSet(HashSet<String>())
            var ok = 0
            var skipped = 0
            var fail = 0
            val firstErrRef = AtomicReference("")
            fun recordErr(msg: String) {
                if (msg.isNotEmpty() && msg != "CANCELLED") {
                    firstErrRef.compareAndSet("", msg)
                }
            }

            val destCanon = runCatching { destDir.canonicalPath }.getOrElse { destDir.path }
            val reservedTopLower = HashSet<String>()
            val scannedPaths = Collections.synchronizedSet(LinkedHashSet<String>())
            fun markScan(path: String?) {
                if (!path.isNullOrBlank() && scannedPaths.size < 128) scannedPaths.add(path)
            }

            // Pha 1: Quet va gom phang tat ca tep tu ca 3 vung vao 1 ro chung
            for (entry in entries) {
                if (cancelFlag.get()) break
                when (entry) {
                    is ClipboardItem.Local -> {
                        val src = File(entry.path)
                        if (!FileOps.existsNoFollow(src)) {
                            fail++
                            recordErr("Không tìm thấy ${src.name}")
                            continue
                        }
                        if (FileOps.isSymlink(src)) {
                            fail++
                            recordErr("Bỏ qua liên kết tượng trưng (${src.name})")
                            continue
                        }
                        val srcIsDir = FileOps.isDirectoryNoFollow(src)
                        if (srcIsDir && isSameOrSubPath(src, destDir)) {
                            fail++
                            recordErr("Không thể dán thư mục vào chính nó (${src.name})")
                            continue
                        }
                        val srcParentCanon = src.parentFile?.let { p -> runCatching { p.canonicalPath }.getOrElse { p.path } }
                        if (mode == ClipboardMode.CUT && srcParentCanon == destCanon) {
                            skipped++
                            continue
                        }
                        val targetRootRes = runCatching { uniqueLocalTarget(destDir, src.name, srcIsDir, reservedTopLower) }
                        if (targetRootRes.isFailure) {
                            fail++
                            recordErr(targetRootRes.exceptionOrNull()?.message ?: "Lỗi tên đích")
                            continue
                        }
                        val targetRoot = targetRootRes.getOrThrow()
                        if (mode == ClipboardMode.CUT && src.renameTo(targetRoot)) {
                            ok++
                            markScan(src.path)
                            markScan(targetRoot.path)
                            emitter.totalItems.incrementAndGet()
                            emitter.doneItems.incrementAndGet()
                            emitter.currentItem.set(src.name)
                            emitter.emit()
                            continue
                        }
                        val tracker = EntryTracker(localRoot = src)
                        trackers.add(tracker)
                        if (srcIsDir) {
                            if (!targetRoot.exists() && !targetRoot.mkdirs()) {
                                tracker.failed.set(true)
                                recordErr("Không tạo được thư mục ${targetRoot.name}")
                                continue
                            }
                            val stack = ArrayDeque<Pair<File, File>>()
                            stack.add(src to targetRoot)
                            while (stack.isNotEmpty() && !cancelFlag.get()) {
                                val (sDir, dDir) = stack.removeLast()
                                if (!dDir.exists() && !dDir.mkdirs()) {
                                    tracker.failed.set(true)
                                    recordErr("Không tạo được thư mục ${dDir.name}")
                                    break
                                }
                                emitter.currentItem.set("Đang quét: ${sDir.name}")
                                emitter.emit(scanning = true)
                                val kids = sDir.listFiles()
                                if (kids == null) {
                                    tracker.failed.set(true)
                                    recordErr("Không đọc được thư mục ${sDir.name}")
                                    continue
                                }
                                for (k in kids) {
                                    if (FileOps.isSymlink(k)) continue
                                    val dstChild = File(dDir, k.name)
                                    if (FileOps.isDirectoryNoFollow(k)) {
                                        if (!dstChild.exists() && !dstChild.mkdirs()) {
                                            tracker.failed.set(true)
                                            recordErr("Không tạo được thư mục ${dstChild.name}")
                                            continue
                                        }
                                        stack.add(k to dstChild)
                                    } else {
                                        allJobs.add(LocalTransferJob(tracker, k.name, dstChild, localSrc = k))
                                        emitter.totalItems.incrementAndGet()
                                        emitter.totalBytes.addAndGet(k.length().coerceAtLeast(0L))
                                    }
                                }
                            }
                        } else {
                            allJobs.add(LocalTransferJob(tracker, src.name, targetRoot, localSrc = src))
                            emitter.totalItems.incrementAndGet()
                            emitter.totalBytes.addAndGet(src.length().coerceAtLeast(0L))
                        }
                    }

                    is ClipboardItem.Saf -> {
                        val sItem = entry.item
                        val targetRootRes = runCatching { uniqueLocalTarget(destDir, sItem.name, sItem.isDir, reservedTopLower) }
                        if (targetRootRes.isFailure) {
                            fail++
                            recordErr(targetRootRes.exceptionOrNull()?.message ?: "Lỗi tên đích")
                            continue
                        }
                        val targetRoot = targetRootRes.getOrThrow()
                        val tracker = EntryTracker(safRoot = sItem, safTreeUri = entry.treeUri)
                        var scanErr: String? = null
                        val localList = ArrayList<LocalTransferJob>()
                        if (sItem.isDir) {
                            targetRoot.mkdirs()
                            val stack = ArrayDeque<Pair<String, File>>()
                            stack.add(sItem.docId to targetRoot)
                            while (stack.isNotEmpty() && !cancelFlag.get()) {
                                val (docId, dDir) = stack.removeLast()
                                if (!dDir.exists()) dDir.mkdirs()
                                val kidsRes = TermuxSafOps.listChildren(appCtx, entry.treeUri, docId, true, SortOrder.NEWEST)
                                if (kidsRes.isFailure) {
                                    scanErr = kidsRes.exceptionOrNull()?.message ?: "Lỗi đọc thư mục Termux"
                                    break
                                }
                                for (child in kidsRes.getOrThrow()) {
                                    val dstChild = File(dDir, child.name)
                                    if (child.isDir) {
                                        dstChild.mkdirs()
                                        stack.add(child.docId to dstChild)
                                    } else {
                                        localList.add(LocalTransferJob(tracker, child.name, dstChild, safSrcUri = child.uri))
                                        emitter.totalItems.incrementAndGet()
                                        emitter.totalBytes.addAndGet(child.size.coerceAtLeast(0L))
                                    }
                                }
                                emitter.emit(scanning = true)
                            }
                        } else {
                            localList.add(LocalTransferJob(tracker, sItem.name, targetRoot, safSrcUri = sItem.uri))
                            emitter.totalItems.incrementAndGet()
                            emitter.totalBytes.addAndGet(sItem.size.coerceAtLeast(0L))
                        }
                        if (scanErr != null) {
                            fail++
                            recordErr(scanErr)
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(localList)
                        }
                    }

                    is ClipboardItem.Deep -> {
                        val targetRootRes = runCatching { uniqueLocalTarget(destDir, entry.name, entry.isDir, reservedTopLower) }
                        if (targetRootRes.isFailure) {
                            fail++
                            recordErr(targetRootRes.exceptionOrNull()?.message ?: "Lỗi tên đích")
                            continue
                        }
                        val targetRoot = targetRootRes.getOrThrow()
                        val tracker = EntryTracker(deepRootPath = entry.path)
                        var scanErr: String? = null
                        val deepList = ArrayList<LocalTransferJob>()
                        if (entry.isDir) {
                            targetRoot.mkdirs()
                            val stack = ArrayDeque<Pair<String, File>>()
                            stack.add(entry.path to targetRoot)
                            while (stack.isNotEmpty() && !cancelFlag.get()) {
                                val (dPath, dDir) = stack.removeLast()
                                if (!dDir.exists()) dDir.mkdirs()
                                emitter.currentItem.set("Đang quét: ${dDir.name}")
                                emitter.emit(scanning = true)
                                val kidsRes = DeepBridgeClient.listDir(dPath, true, SortOrder.NAME_ASC)
                                if (kidsRes.isFailure) {
                                    scanErr = kidsRes.exceptionOrNull()?.message ?: "Lỗi đọc vùng sâu"
                                    break
                                }
                                for (child in kidsRes.getOrThrow()) {
                                    val dstChild = File(dDir, child.name)
                                    if (child.isDir) {
                                        dstChild.mkdirs()
                                        stack.add(child.path to dstChild)
                                    } else {
                                        deepList.add(LocalTransferJob(tracker, child.name, dstChild, deepSrcPath = child.path))
                                        emitter.totalItems.incrementAndGet()
                                        emitter.totalBytes.addAndGet(child.size.coerceAtLeast(0L))
                                    }
                                }
                            }
                        } else {
                            deepList.add(LocalTransferJob(tracker, entry.name, targetRoot, deepSrcPath = entry.path))
                            emitter.totalItems.incrementAndGet()
                            emitter.totalBytes.addAndGet(entry.size.coerceAtLeast(0L))
                        }
                        if (scanErr != null) {
                            fail++
                            recordErr(scanErr)
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(deepList)
                        }
                    }
                }
            }

            emitter.emit(scanning = false, force = true)

            // Pha 2: Bom du lieu song song 8 luong THAT cho toan bo danh sach da gom phang
            if (!cancelFlag.get() && allJobs.isNotEmpty()) {
                val tasks = allJobs.map { j ->
                    Callable<Unit> {
                        if (cancelFlag.get()) {
                            j.tracker.failed.set(true)
                            return@Callable
                        }
                        emitter.enterWorker()
                        try {
                            val r = runCatching {
                                emitter.currentItem.set(j.name)
                                when {
                                    j.localSrc != null -> copyFileChunked(j.localSrc, j.dst, cancelFlag, emitter)
                                    j.safSrcUri != null -> {
                                        j.dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
                                        var done = false
                                        try {
                                            appCtx.contentResolver.openInputStream(j.safSrcUri)?.use { inp ->
                                                FileOutputStream(j.dst).use { out ->
                                                    copyStreamChunked(inp, out, cancelFlag, emitter)
                                                }
                                            } ?: error("Không đọc được ${j.name}")
                                            done = true
                                        } finally {
                                            if (!done) runCatching { j.dst.delete() }
                                        }
                                    }
                                    j.deepSrcPath != null -> {
                                        j.dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
                                        var done = false
                                        try {
                                            val pfd = DeepBridgeClient.openFd(j.deepSrcPath, writeMode = false).getOrThrow()
                                            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { inp ->
                                                FileOutputStream(j.dst).use { out ->
                                                    copyStreamChunked(inp, out, cancelFlag, emitter)
                                                }
                                            }
                                            done = true
                                        } finally {
                                            if (!done) runCatching { j.dst.delete() }
                                        }
                                    }
                                }
                                markScan(j.dst.path)
                                emitter.doneItems.incrementAndGet()
                                emitter.emit()
                            }
                            if (r.isFailure) {
                                j.tracker.failed.set(true)
                                recordErr(r.exceptionOrNull()?.message ?: "Lỗi chép ${j.name}")
                            }
                        } finally {
                            emitter.exitWorker()
                        }
                    }
                }
                val futures = workerPool.invokeAll(tasks)
                for (ft in futures) {
                    runCatching { ft.get() }.onFailure { recordErr(it.message ?: "Lỗi luồng") }
                }
            }

            // Pha 3: Chot ket qua & xoa nguon neu la CUT (tach localRoot khoi workerPool tranh deadlock)
            val cutTrackers = trackers.filter { !it.failed.get() }
            fail += trackers.count { it.failed.get() }

            if (!cancelFlag.get() && cutTrackers.isNotEmpty()) {
                if (mode == ClipboardMode.CUT) {
                    val okCut = AtomicInteger(0)
                    val failCut = AtomicInteger(0)
                    val localCuts = cutTrackers.filter { it.localRoot != null }
                    val remoteCuts = cutTrackers.filter { it.localRoot == null }

                    for (tr in localCuts) {
                        if (cancelFlag.get()) break
                        val lr = tr.localRoot ?: continue
                        val delOk = deleteLocalTreeParallel(lr, cancelFlag, null)
                        if (delOk) {
                            okCut.incrementAndGet()
                            markScan(lr.path)
                        } else {
                            failCut.incrementAndGet()
                            recordErr("Đã chép nhưng không xóa được nguồn")
                        }
                    }

                    if (!cancelFlag.get() && remoteCuts.isNotEmpty()) {
                        val delTasks = remoteCuts.map { tr ->
                            Callable<Unit> {
                                emitter.enterWorker()
                                try {
                                    val delOk = when {
                                        tr.safRoot != null -> {
                                            val treeUri = tr.safTreeUri
                                                ?: error("Thiếu tree URI của nguồn SAF; giữ nguyên nguồn")
                                            try {
                                                TermuxSafOps.removeSafOccurrence(
                                                    appCtx, treeUri, tr.safRoot
                                                ).getOrThrow()
                                            } catch (cause: Throwable) {
                                                throw IllegalStateException(
                                                    "Gỡ occurrence SAF thất bại: name=${tr.safRoot.name}; docId=${tr.safRoot.docId}; parentDocumentId=${tr.safRoot.parentDocumentId}; treeUri=$treeUri; cause=${cause.javaClass.simpleName}: ${cause.message}",
                                                    cause
                                                )
                                            }
                                            removedSafOccurrenceKeys.add(
                                                ClipboardItem.Saf(treeUri, tr.safRoot).key
                                            )
                                            true
                                        }
                                        tr.deepRootPath != null -> DeepBridgeClient.delete(tr.deepRootPath).isSuccess
                                        else -> true
                                    }
                                    if (delOk) okCut.incrementAndGet() else {
                                        failCut.incrementAndGet()
                                        recordErr("Đã chép nhưng không xóa được nguồn")
                                    }
                                } finally {
                                    emitter.exitWorker()
                                }
                            }
                        }
                        workerPool.invokeAll(delTasks).forEach { fut ->
                            runCatching { fut.get() }.onFailure { e ->
                                val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                                failCut.incrementAndGet()
                                recordErr(cause.message ?: "Lỗi xóa nguồn sau khi chép")
                            }
                        }
                    }
                    ok += okCut.get()
                    fail += failCut.get()
                } else {
                    ok += cutTrackers.size
                }
            }

            FileOps.scanMediaPaths(appCtx, scannedPaths)
            FolderMetaCache.invalidateAll()
            val summary = TransferSummary(
                ok = ok,
                skipped = skipped,
                fail = fail,
                cancelled = cancelFlag.get(),
                firstErr = firstErrRef.get(),
                processedUnits = emitter.doneItems.get(),
                deletedSafIds = deletedSafIds,
                removedSafOccurrenceKeys = removedSafOccurrenceKeys,
                elapsedMs = System.currentTimeMillis() - emitter.startMs
            )
            emitter.finishAndHold(summary, onBeforeDismiss, onDone)
        }
        return handle
    }

    fun runPasteToSaf(
        context: Context,
        mode: ClipboardMode,
        entries: List<ClipboardItem>,
        dest: SafPasteDest,
        onProgress: (TransferProgress) -> Unit,
        onBeforeDismiss: (() -> Unit)? = null,
        onDone: (TransferSummary) -> Unit
    ): TransferHandle {
        val cancelFlag = AtomicBoolean(false)
        val handle = TransferHandle(cancelFlag)
        val kind = if (mode == ClipboardMode.COPY) TransferKind.COPY else TransferKind.MOVE
        val emitter = ProgressEmitter(kind, dest.label, cancelFlag, onProgress)
        val appCtx = context.applicationContext
        emitter.emit(scanning = true, force = true)

        coordPool.execute {
            class SafEntryTracker(
                val localRoot: File? = null,
                val safRoot: SafItem? = null,
                val safTreeUri: Uri? = null,
                val deepRootPath: String? = null,
                val failed: AtomicBoolean = AtomicBoolean(false)
            )

            class SafWriteJob(
                val tracker: SafEntryTracker,
                val name: String,
                val localSrc: File? = null,
                val safSrcUri: Uri? = null,
                val deepSrcPath: String? = null,
                val destUri: Uri
            )

            fun guessMime(name: String, fallback: String?): String {
                if (!fallback.isNullOrBlank() && fallback != DocumentsContract.Document.MIME_TYPE_DIR) return fallback
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            }

            fun createSafDir(parentDocId: String, name: String): String {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(dest.treeUri, parentDocId)
                val created = DocumentsContract.createDocument(
                    appCtx.contentResolver,
                    parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    name
                ) ?: error("Không tạo được thư mục $name trong Termux")
                return DocumentsContract.getDocumentId(created)
            }

            fun createSafFile(parentDocId: String, name: String, mime: String?): Uri {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(dest.treeUri, parentDocId)
                return DocumentsContract.createDocument(
                    appCtx.contentResolver,
                    parentUri,
                    guessMime(name, mime),
                    name
                ) ?: error("Không tạo được tệp $name trong Termux")
            }

            val trackers = ArrayList<SafEntryTracker>()
            val allJobs = ArrayList<SafWriteJob>()
            val deletedSafIds = Collections.synchronizedSet(HashSet<String>())
            val removedSafOccurrenceKeys = Collections.synchronizedSet(HashSet<String>())
            var ok = 0
            var skipped = 0
            var fail = 0
            val firstErrRef = AtomicReference("")
            fun recordErr(msg: String) {
                if (msg.isNotEmpty() && msg != "CANCELLED") {
                    firstErrRef.compareAndSet("", msg)
                }
            }

            // Pha 1: Quet cay & tao truoc toan bo thu muc + tep dich SAF, gom phang vao 1 danh sach
            for (entry in entries) {
                if (cancelFlag.get()) break
                when (entry) {
                    is ClipboardItem.Local -> {
                        val src = File(entry.path)
                        if (!FileOps.existsNoFollow(src)) {
                            fail++
                            recordErr("Không tìm thấy ${src.name}")
                            continue
                        }
                        if (FileOps.isSymlink(src)) {
                            fail++
                            recordErr("Bỏ qua liên kết tượng trưng (${src.name})")
                            continue
                        }
                        val tracker = SafEntryTracker(localRoot = src)
                        val jobs = ArrayList<SafWriteJob>()
                        val prepRes = runCatching {
                            val topName = TermuxSafOps.uniqueSafName(appCtx, dest.treeUri, dest.docId, src.name)
                            if (FileOps.isDirectoryNoFollow(src)) {
                                val topDocId = createSafDir(dest.docId, topName)
                                val stack = ArrayDeque<Pair<File, String>>()
                                stack.add(src to topDocId)
                                while (stack.isNotEmpty() && !cancelFlag.get()) {
                                    val (sDir, dDocId) = stack.removeLast()
                                    emitter.currentItem.set("Đang chuẩn bị: ${sDir.name}")
                                    emitter.emit(scanning = true)
                                    val kids = sDir.listFiles() ?: error("Không đọc được thư mục ${sDir.name}")
                                    for (k in kids) {
                                        if (FileOps.isSymlink(k)) continue
                                        if (FileOps.isDirectoryNoFollow(k)) {
                                            val subDocId = createSafDir(dDocId, k.name)
                                            stack.add(k to subDocId)
                                        } else {
                                            val dstUri = createSafFile(dDocId, k.name, null)
                                            jobs.add(SafWriteJob(tracker, k.name, localSrc = k, destUri = dstUri))
                                            emitter.totalItems.incrementAndGet()
                                            emitter.totalBytes.addAndGet(k.length().coerceAtLeast(0L))
                                        }
                                    }
                                }
                            } else {
                                val dstUri = createSafFile(dest.docId, topName, null)
                                jobs.add(SafWriteJob(tracker, src.name, localSrc = src, destUri = dstUri))
                                emitter.totalItems.incrementAndGet()
                                emitter.totalBytes.addAndGet(src.length().coerceAtLeast(0L))
                            }
                        }
                        if (prepRes.isFailure) {
                            fail++
                            recordErr(prepRes.exceptionOrNull()?.message ?: "Lỗi chuẩn bị SAF")
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(jobs)
                        }
                    }

                    is ClipboardItem.Saf -> {
                        val sItem = entry.item
                        if (
                            mode == ClipboardMode.CUT &&
                            entry.treeUri == dest.treeUri &&
                            sItem.parentDocumentId != null &&
                            sItem.parentDocumentId == dest.docId
                        ) {
                            skipped++
                            continue
                        }
                        val tracker = SafEntryTracker(safRoot = sItem, safTreeUri = entry.treeUri)
                        val jobs = ArrayList<SafWriteJob>()
                        val prepRes = runCatching {
                            if (sItem.isDir && entry.treeUri == dest.treeUri) {
                                val destInsideSource = TermuxSafOps.isSameOrDescendant(
                                    appCtx,
                                    entry.treeUri,
                                    sItem.docId,
                                    dest.docId
                                ).getOrThrow()
                                if (destInsideSource) {
                                    error("Không thể dán thư mục vào chính nó hoặc thư mục con (${sItem.name})")
                                }
                            }
                            val topName = TermuxSafOps.uniqueSafName(appCtx, dest.treeUri, dest.docId, sItem.name)
                            if (sItem.isDir) {
                                val topDocId = createSafDir(dest.docId, topName)
                                val stack = ArrayDeque<Pair<String, String>>()
                                stack.add(sItem.docId to topDocId)
                                while (stack.isNotEmpty() && !cancelFlag.get()) {
                                    val (srcDocId, dDocId) = stack.removeLast()
                                    val kids = TermuxSafOps.listChildren(appCtx, entry.treeUri, srcDocId, true, SortOrder.NEWEST).getOrThrow()
                                    for (child in kids) {
                                        if (child.isDir) {
                                            val subDocId = createSafDir(dDocId, child.name)
                                            stack.add(child.docId to subDocId)
                                        } else {
                                            val dstUri = createSafFile(dDocId, child.name, child.mimeType)
                                            jobs.add(SafWriteJob(tracker, child.name, safSrcUri = child.uri, destUri = dstUri))
                                            emitter.totalItems.incrementAndGet()
                                            emitter.totalBytes.addAndGet(child.size.coerceAtLeast(0L))
                                        }
                                    }
                                    emitter.emit(scanning = true)
                                }
                            } else {
                                val dstUri = createSafFile(dest.docId, topName, sItem.mimeType)
                                jobs.add(SafWriteJob(tracker, sItem.name, safSrcUri = sItem.uri, destUri = dstUri))
                                emitter.totalItems.incrementAndGet()
                                emitter.totalBytes.addAndGet(sItem.size.coerceAtLeast(0L))
                            }
                        }
                        if (prepRes.isFailure) {
                            fail++
                            recordErr(prepRes.exceptionOrNull()?.message ?: "Lỗi chuẩn bị SAF")
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(jobs)
                        }
                    }

                    is ClipboardItem.Deep -> {
                        val tracker = SafEntryTracker(deepRootPath = entry.path)
                        val jobs = ArrayList<SafWriteJob>()
                        val prepRes = runCatching {
                            val topName = TermuxSafOps.uniqueSafName(appCtx, dest.treeUri, dest.docId, entry.name)
                            if (entry.isDir) {
                                val topDocId = createSafDir(dest.docId, topName)
                                val stack = ArrayDeque<Pair<String, String>>()
                                stack.add(entry.path to topDocId)
                                while (stack.isNotEmpty() && !cancelFlag.get()) {
                                    val (dPath, dDocId) = stack.removeLast()
                                    val kids = DeepBridgeClient.listDir(dPath, true, SortOrder.NAME_ASC).getOrThrow()
                                    for (child in kids) {
                                        if (child.isDir) {
                                            val subDocId = createSafDir(dDocId, child.name)
                                            stack.add(child.path to subDocId)
                                        } else {
                                            val dstUri = createSafFile(dDocId, child.name, null)
                                            jobs.add(SafWriteJob(tracker, child.name, deepSrcPath = child.path, destUri = dstUri))
                                            emitter.totalItems.incrementAndGet()
                                            emitter.totalBytes.addAndGet(child.size.coerceAtLeast(0L))
                                        }
                                    }
                                    emitter.emit(scanning = true)
                                }
                            } else {
                                val dstUri = createSafFile(dest.docId, topName, null)
                                jobs.add(SafWriteJob(tracker, entry.name, deepSrcPath = entry.path, destUri = dstUri))
                                emitter.totalItems.incrementAndGet()
                                emitter.totalBytes.addAndGet(entry.size.coerceAtLeast(0L))
                            }
                        }
                        if (prepRes.isFailure) {
                            fail++
                            recordErr(prepRes.exceptionOrNull()?.message ?: "Lỗi chuẩn bị từ vùng sâu")
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(jobs)
                        }
                    }
                }
            }

            emitter.emit(scanning = false, force = true)

            // Pha 2: Bom du lieu song song 8 luong THAT cho toan bo Uri dich (don tep 0-byte neu huy/loi)
            if (cancelFlag.get() && allJobs.isNotEmpty()) {
                for (j in allJobs) {
                    j.tracker.failed.set(true)
                    try { DocumentsContract.deleteDocument(appCtx.contentResolver, j.destUri) } catch (_: Exception) {}
                }
            } else if (!cancelFlag.get() && allJobs.isNotEmpty()) {
                val tasks = allJobs.map { j ->
                    Callable<Unit> {
                        if (cancelFlag.get()) {
                            j.tracker.failed.set(true)
                            try { DocumentsContract.deleteDocument(appCtx.contentResolver, j.destUri) } catch (_: Exception) {}
                            return@Callable
                        }
                        emitter.enterWorker()
                        try {
                            var completed = false
                            val r = runCatching {
                                emitter.currentItem.set(j.name)
                                val inpStream = when {
                                    j.localSrc != null -> FileInputStream(j.localSrc)
                                    j.safSrcUri != null -> appCtx.contentResolver.openInputStream(j.safSrcUri)
                                    j.deepSrcPath != null -> {
                                        val pfd = DeepBridgeClient.openFd(j.deepSrcPath, false).getOrThrow()
                                        ParcelFileDescriptor.AutoCloseInputStream(pfd)
                                    }
                                    else -> null
                                } ?: error("Không mở được nguồn ${j.name}")
                                inpStream.use { inp ->
                                    appCtx.contentResolver.openOutputStream(j.destUri)?.use { out ->
                                        copyStreamChunked(inp, out, cancelFlag, emitter)
                                    } ?: error("Không ghi được ${j.name} vào Termux")
                                }
                                completed = true
                                emitter.doneItems.incrementAndGet()
                                emitter.emit()
                            }
                            if (!completed) {
                                try { DocumentsContract.deleteDocument(appCtx.contentResolver, j.destUri) } catch (_: Exception) {}
                            }
                            if (r.isFailure) {
                                j.tracker.failed.set(true)
                                recordErr(r.exceptionOrNull()?.message ?: "Lỗi ghi ${j.name}")
                            }
                        } finally {
                            emitter.exitWorker()
                        }
                    }
                }
                workerPool.invokeAll(tasks).forEach { ft ->
                    runCatching { ft.get() }.onFailure { recordErr(it.message ?: "Lỗi luồng") }
                }
            }

            // Pha 3: Chot & xoa nguon neu CUT (tach localRoot khoi workerPool tranh deadlock)
            val okTrackers = trackers.filter { !it.failed.get() }
            fail += trackers.count { it.failed.get() }
            val deletedLocalPaths = ArrayList<String>()

            if (!cancelFlag.get() && okTrackers.isNotEmpty()) {
                if (mode == ClipboardMode.CUT) {
                    val okCut = AtomicInteger(0)
                    val failCut = AtomicInteger(0)
                    val localCuts = okTrackers.filter { it.localRoot != null }
                    val remoteCuts = okTrackers.filter { it.localRoot == null }

                    for (tr in localCuts) {
                        if (cancelFlag.get()) break
                        val lr = tr.localRoot ?: continue
                        val delOk = deleteLocalTreeParallel(lr, cancelFlag, null)
                        if (delOk) {
                            okCut.incrementAndGet()
                            deletedLocalPaths.add(lr.path)
                        } else {
                            failCut.incrementAndGet()
                            recordErr("Đã chép vào Termux nhưng không xóa được nguồn")
                        }
                    }

                    if (!cancelFlag.get() && remoteCuts.isNotEmpty()) {
                        val delTasks = remoteCuts.map { tr ->
                            Callable<Unit> {
                                emitter.enterWorker()
                                try {
                                    val delOk = when {
                                        tr.safRoot != null -> {
                                            val treeUri = tr.safTreeUri
                                                ?: error("Thiếu tree URI của nguồn SAF; giữ nguyên nguồn")
                                            try {
                                                TermuxSafOps.removeSafOccurrence(
                                                    appCtx, treeUri, tr.safRoot
                                                ).getOrThrow()
                                            } catch (cause: Throwable) {
                                                throw IllegalStateException(
                                                    "Gỡ occurrence SAF thất bại: name=${tr.safRoot.name}; docId=${tr.safRoot.docId}; parentDocumentId=${tr.safRoot.parentDocumentId}; treeUri=$treeUri; cause=${cause.javaClass.simpleName}: ${cause.message}",
                                                    cause
                                                )
                                            }
                                            removedSafOccurrenceKeys.add(
                                                ClipboardItem.Saf(treeUri, tr.safRoot).key
                                            )
                                            true
                                        }
                                        tr.deepRootPath != null -> DeepBridgeClient.delete(tr.deepRootPath).isSuccess
                                        else -> true
                                    }
                                    if (delOk) okCut.incrementAndGet() else {
                                        failCut.incrementAndGet()
                                        recordErr("Đã chép vào Termux nhưng không xóa được nguồn")
                                    }
                                } finally {
                                    emitter.exitWorker()
                                }
                            }
                        }
                        workerPool.invokeAll(delTasks).forEach { fut ->
                            runCatching { fut.get() }.onFailure { e ->
                                val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                                failCut.incrementAndGet()
                                recordErr(cause.message ?: "Lỗi xóa nguồn sau khi chép vào Termux")
                            }
                        }
                    }
                    ok += okCut.get()
                    fail += failCut.get()
                } else {
                    ok += okTrackers.size
                }
            }
            if (deletedLocalPaths.isNotEmpty()) FileOps.scanMediaPaths(appCtx, deletedLocalPaths)

            FolderMetaCache.invalidateAll()
            val summary = TransferSummary(
                ok = ok,
                skipped = skipped,
                fail = fail,
                cancelled = cancelFlag.get(),
                firstErr = firstErrRef.get(),
                processedUnits = emitter.doneItems.get(),
                deletedSafIds = deletedSafIds,
                removedSafOccurrenceKeys = removedSafOccurrenceKeys,
                elapsedMs = System.currentTimeMillis() - emitter.startMs
            )
            emitter.finishAndHold(summary, onBeforeDismiss, onDone)
        }
        return handle
    }

    fun runPasteToDeep(
        context: Context,
        mode: ClipboardMode,
        entries: List<ClipboardItem>,
        destDirPath: String,
        destLabel: String,
        onProgress: (TransferProgress) -> Unit,
        onBeforeDismiss: (() -> Unit)? = null,
        onDone: (TransferSummary) -> Unit
    ): TransferHandle {
        val cancelFlag = AtomicBoolean(false)
        val handle = TransferHandle(cancelFlag)
        val kind = if (mode == ClipboardMode.COPY) TransferKind.COPY else TransferKind.MOVE
        val appCtx = context.applicationContext
        val cr = appCtx.contentResolver
        val emitter = ProgressEmitter(kind, destLabel, cancelFlag, onProgress)
        emitter.emit(scanning = true, force = true)

        coordPool.execute {
            class DeepEntryTracker(
                val localRoot: File? = null,
                val safRoot: SafItem? = null,
                val safTreeUri: Uri? = null,
                val deepRootPath: String? = null,
                val failed: AtomicBoolean = AtomicBoolean(false)
            )

            class DeepWriteJob(
                val tracker: DeepEntryTracker,
                val name: String,
                val dstPath: String,
                val localSrc: File? = null,
                val safSrcUri: Uri? = null,
                val deepSrcPath: String? = null
            )

            val existingTop = DeepBridgeClient.listDir(destDirPath, true, SortOrder.NAME_ASC)
                .getOrNull()?.map { it.name.lowercase(Locale.ROOT) }?.toMutableSet() ?: HashSet()
            val normDest = destDirPath.trimEnd('/')

            val trackers = ArrayList<DeepEntryTracker>()
            val allJobs = ArrayList<DeepWriteJob>()
            val fastMovePaths = ArrayList<ClipboardItem.Deep>()
            val deletedSafIds = Collections.synchronizedSet(HashSet<String>())
            val removedSafOccurrenceKeys = Collections.synchronizedSet(HashSet<String>())
            var ok = 0
            var skipped = 0
            var fail = 0
            val firstErrRef = AtomicReference("")
            fun recordErr(msg: String) {
                if (msg.isNotEmpty() && msg != "CANCELLED") {
                    firstErrRef.compareAndSet("", msg)
                }
            }

            // Pha 1: Quet cay & tao khung thu muc dich trong Vung sau, gom phang viec vao 1 ro
            for (entry in entries) {
                if (cancelFlag.get()) break
                when (entry) {
                    is ClipboardItem.Deep -> {
                        if (entry.isDir && isSameOrSubPathStr(entry.path, normDest)) {
                            fail++
                            recordErr("Không thể dán thư mục vào chính nó (${entry.name})")
                            continue
                        }
                        val srcParent = File(entry.path).parent?.trimEnd('/') ?: ""
                        if (mode == ClipboardMode.CUT && srcParent == normDest) {
                            skipped++
                            continue
                        }
                        if (mode == ClipboardMode.CUT) {
                            // Doi cho tuc thi tren cung o trong Vung sau (chay song song qua workerPool)
                            fastMovePaths.add(entry)
                            emitter.totalItems.incrementAndGet()
                            continue
                        }
                        val tracker = DeepEntryTracker(deepRootPath = entry.path)
                        val jobs = ArrayList<DeepWriteJob>()
                        val prepRes = runCatching {
                            val (topName, topDstPath) = uniqueDeepChildPath(normDest, existingTop, entry.name, entry.isDir)
                            if (entry.isDir) {
                                DeepBridgeClient.mkdir(normDest, topName).getOrThrow()
                                val stack = ArrayDeque<Pair<String, String>>()
                                stack.add(entry.path to topDstPath)
                                while (stack.isNotEmpty() && !cancelFlag.get()) {
                                    val (sPath, dPath) = stack.removeLast()
                                    emitter.currentItem.set("Đang quét: ${File(sPath).name}")
                                    emitter.emit(scanning = true)
                                    val kids = DeepBridgeClient.listDir(sPath, true, SortOrder.NAME_ASC).getOrThrow()
                                    for (child in kids) {
                                        val cDst = File(dPath, child.name).path
                                        if (child.isDir) {
                                            DeepBridgeClient.mkdir(dPath, child.name).getOrThrow()
                                            stack.add(child.path to cDst)
                                        } else {
                                            jobs.add(DeepWriteJob(tracker, child.name, cDst, deepSrcPath = child.path))
                                            emitter.totalItems.incrementAndGet()
                                            emitter.totalBytes.addAndGet(child.size.coerceAtLeast(0L))
                                        }
                                    }
                                }
                            } else {
                                jobs.add(DeepWriteJob(tracker, entry.name, topDstPath, deepSrcPath = entry.path))
                                emitter.totalItems.incrementAndGet()
                                emitter.totalBytes.addAndGet(entry.size.coerceAtLeast(0L))
                            }
                        }
                        if (prepRes.isFailure) {
                            fail++
                            recordErr(prepRes.exceptionOrNull()?.message ?: "Lỗi chuẩn bị vùng sâu")
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(jobs)
                        }
                    }

                    is ClipboardItem.Local -> {
                        val src = File(entry.path)
                        if (!FileOps.existsNoFollow(src)) {
                            fail++
                            recordErr("Không tìm thấy ${src.name}")
                            continue
                        }
                        if (FileOps.isSymlink(src)) {
                            fail++
                            recordErr("Bỏ qua liên kết tượng trưng (${src.name})")
                            continue
                        }
                        val srcIsDir = FileOps.isDirectoryNoFollow(src)
                        val tracker = DeepEntryTracker(localRoot = src)
                        val jobs = ArrayList<DeepWriteJob>()
                        val prepRes = runCatching {
                            val (topName, topDstPath) = uniqueDeepChildPath(normDest, existingTop, src.name, srcIsDir)
                            if (srcIsDir) {
                                DeepBridgeClient.mkdir(normDest, topName).getOrThrow()
                                val stack = ArrayDeque<Pair<File, String>>()
                                stack.add(src to topDstPath)
                                while (stack.isNotEmpty() && !cancelFlag.get()) {
                                    val (sDir, dPath) = stack.removeLast()
                                    emitter.currentItem.set("Đang quét: ${sDir.name}")
                                    emitter.emit(scanning = true)
                                    val kids = sDir.listFiles() ?: error("Không đọc được thư mục ${sDir.name}")
                                    for (k in kids) {
                                        if (FileOps.isSymlink(k)) continue
                                        val cDst = File(dPath, k.name).path
                                        if (FileOps.isDirectoryNoFollow(k)) {
                                            DeepBridgeClient.mkdir(dPath, k.name).getOrThrow()
                                            stack.add(k to cDst)
                                        } else {
                                            jobs.add(DeepWriteJob(tracker, k.name, cDst, localSrc = k))
                                            emitter.totalItems.incrementAndGet()
                                            emitter.totalBytes.addAndGet(k.length().coerceAtLeast(0L))
                                        }
                                    }
                                }
                            } else {
                                jobs.add(DeepWriteJob(tracker, src.name, topDstPath, localSrc = src))
                                emitter.totalItems.incrementAndGet()
                                emitter.totalBytes.addAndGet(src.length().coerceAtLeast(0L))
                            }
                        }
                        if (prepRes.isFailure) {
                            fail++
                            recordErr(prepRes.exceptionOrNull()?.message ?: "Lỗi chuẩn bị vào vùng sâu")
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(jobs)
                        }
                    }

                    is ClipboardItem.Saf -> {
                        val sItem = entry.item
                        val tracker = DeepEntryTracker(safRoot = sItem, safTreeUri = entry.treeUri)
                        val jobs = ArrayList<DeepWriteJob>()
                        val prepRes = runCatching {
                            val (topName, topDstPath) = uniqueDeepChildPath(normDest, existingTop, sItem.name, sItem.isDir)
                            if (sItem.isDir) {
                                DeepBridgeClient.mkdir(normDest, topName).getOrThrow()
                                val stack = ArrayDeque<Pair<String, String>>()
                                stack.add(sItem.docId to topDstPath)
                                while (stack.isNotEmpty() && !cancelFlag.get()) {
                                    val (docId, dPath) = stack.removeLast()
                                    emitter.currentItem.set("Đang quét: ${File(dPath).name}")
                                    emitter.emit(scanning = true)
                                    val kids = TermuxSafOps.listChildren(appCtx, entry.treeUri, docId, true, SortOrder.NAME_ASC).getOrThrow()
                                    for (child in kids) {
                                        val cDst = File(dPath, child.name).path
                                        if (child.isDir) {
                                            DeepBridgeClient.mkdir(dPath, child.name).getOrThrow()
                                            stack.add(child.docId to cDst)
                                        } else {
                                            jobs.add(DeepWriteJob(tracker, child.name, cDst, safSrcUri = child.uri))
                                            emitter.totalItems.incrementAndGet()
                                            emitter.totalBytes.addAndGet(child.size.coerceAtLeast(0L))
                                        }
                                    }
                                }
                            } else {
                                jobs.add(DeepWriteJob(tracker, sItem.name, topDstPath, safSrcUri = sItem.uri))
                                emitter.totalItems.incrementAndGet()
                                emitter.totalBytes.addAndGet(sItem.size.coerceAtLeast(0L))
                            }
                        }
                        if (prepRes.isFailure) {
                            fail++
                            recordErr(prepRes.exceptionOrNull()?.message ?: "Lỗi chuẩn bị từ Termux")
                        } else {
                            trackers.add(tracker)
                            allJobs.addAll(jobs)
                        }
                    }
                }
            }

            emitter.emit(scanning = false, force = true)

            // Pha 2A: Doi cho nhanh song song 8 luong cho CUT Deep -> Deep
            if (!cancelFlag.get() && fastMovePaths.isNotEmpty()) {
                val okFast = AtomicInteger(0)
                val failFast = AtomicInteger(0)
                val tasks = fastMovePaths.map { item ->
                    Callable<Unit> {
                        if (cancelFlag.get()) return@Callable
                        emitter.enterWorker()
                        try {
                            emitter.currentItem.set(item.name)
                            val r = DeepBridgeClient.copyOrMove(item.path, normDest, isMove = true)
                            if (r.isSuccess) {
                                okFast.incrementAndGet()
                                emitter.doneItems.incrementAndGet()
                            } else {
                                failFast.incrementAndGet()
                                recordErr(r.exceptionOrNull()?.message ?: "Lỗi dời ${item.name}")
                            }
                            emitter.emit()
                        } finally {
                            emitter.exitWorker()
                        }
                    }
                }
                workerPool.invokeAll(tasks).forEach { fut ->
                    runCatching { fut.get() }.onFailure { e ->
                        val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                        failFast.incrementAndGet()
                        recordErr(cause.message ?: "Lỗi dời tệp vùng sâu")
                    }
                }
                ok += okFast.get()
                fail += failFast.get()
            }

            // Pha 2B: Bom du lieu song song 8 luong THAT vao Vung sau qua openFd
            if (!cancelFlag.get() && allJobs.isNotEmpty()) {
                val tasks = allJobs.map { j ->
                    Callable<Unit> {
                        if (cancelFlag.get()) {
                            j.tracker.failed.set(true)
                            return@Callable
                        }
                        emitter.enterWorker()
                        try {
                            val r = runCatching {
                                emitter.currentItem.set(j.name)
                                val outPfd = DeepBridgeClient.openFd(j.dstPath, writeMode = true).getOrThrow()
                                var completed = false
                                try {
                                    val inpStream = when {
                                        j.localSrc != null -> FileInputStream(j.localSrc)
                                        j.safSrcUri != null -> cr.openInputStream(j.safSrcUri)
                                        j.deepSrcPath != null -> {
                                            val inPfd = DeepBridgeClient.openFd(j.deepSrcPath, writeMode = false).getOrThrow()
                                            ParcelFileDescriptor.AutoCloseInputStream(inPfd)
                                        }
                                        else -> null
                                    } ?: run {
                                        outPfd.close()
                                        error("Không mở được nguồn ${j.name}")
                                    }
                                    inpStream.use { inp ->
                                        ParcelFileDescriptor.AutoCloseOutputStream(outPfd).use { out ->
                                            copyStreamChunked(inp, out, cancelFlag, emitter)
                                        }
                                    }
                                    completed = true
                                } finally {
                                    if (!completed) runCatching { DeepBridgeClient.delete(j.dstPath) }
                                }
                                emitter.doneItems.incrementAndGet()
                                emitter.emit()
                            }
                            if (r.isFailure) {
                                j.tracker.failed.set(true)
                                recordErr(r.exceptionOrNull()?.message ?: "Lỗi dán ${j.name}")
                            }
                        } finally {
                            emitter.exitWorker()
                        }
                    }
                }
                workerPool.invokeAll(tasks).forEach { ft ->
                    runCatching { ft.get() }.onFailure { recordErr(it.message ?: "Lỗi luồng") }
                }
            }

            // Pha 3: Xoa nguon neu la CUT (tach localRoot khoi workerPool tranh deadlock)
            val okTrackers = trackers.filter { !it.failed.get() }
            fail += trackers.count { it.failed.get() }
            val deletedLocalPaths = ArrayList<String>()
            if (!cancelFlag.get() && okTrackers.isNotEmpty()) {
                if (mode == ClipboardMode.CUT) {
                    val okCut = AtomicInteger(0)
                    val failCut = AtomicInteger(0)
                    val localCuts = okTrackers.filter { it.localRoot != null }
                    val remoteCuts = okTrackers.filter { it.localRoot == null }

                    for (tr in localCuts) {
                        if (cancelFlag.get()) break
                        val lr = tr.localRoot ?: continue
                        val delOk = deleteLocalTreeParallel(lr, cancelFlag, null)
                        if (delOk) {
                            okCut.incrementAndGet()
                            deletedLocalPaths.add(lr.path)
                        } else {
                            failCut.incrementAndGet()
                            recordErr("Đã chép vào vùng sâu nhưng không xóa được nguồn")
                        }
                    }

                    if (!cancelFlag.get() && remoteCuts.isNotEmpty()) {
                        val delTasks = remoteCuts.map { tr ->
                            Callable<Unit> {
                                emitter.enterWorker()
                                try {
                                    val delOk = when {
                                        tr.safRoot != null -> {
                                            val treeUri = tr.safTreeUri
                                                ?: error("Thiếu tree URI của nguồn SAF; giữ nguyên nguồn")
                                            try {
                                                TermuxSafOps.removeSafOccurrence(
                                                    appCtx, treeUri, tr.safRoot
                                                ).getOrThrow()
                                            } catch (cause: Throwable) {
                                                throw IllegalStateException(
                                                    "Gỡ occurrence SAF thất bại: name=${tr.safRoot.name}; docId=${tr.safRoot.docId}; parentDocumentId=${tr.safRoot.parentDocumentId}; treeUri=$treeUri; cause=${cause.javaClass.simpleName}: ${cause.message}",
                                                    cause
                                                )
                                            }
                                            removedSafOccurrenceKeys.add(
                                                ClipboardItem.Saf(treeUri, tr.safRoot).key
                                            )
                                            true
                                        }
                                        tr.deepRootPath != null -> DeepBridgeClient.delete(tr.deepRootPath).isSuccess
                                        else -> true
                                    }
                                    if (delOk) okCut.incrementAndGet() else {
                                        failCut.incrementAndGet()
                                        recordErr("Đã chép vào vùng sâu nhưng không xóa được nguồn")
                                    }
                                } finally {
                                    emitter.exitWorker()
                                }
                            }
                        }
                        workerPool.invokeAll(delTasks).forEach { fut ->
                            runCatching { fut.get() }.onFailure { e ->
                                val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                                failCut.incrementAndGet()
                                recordErr(cause.message ?: "Lỗi xóa nguồn sau khi chép vào vùng sâu")
                            }
                        }
                    }
                    ok += okCut.get()
                    fail += failCut.get()
                } else {
                    ok += okTrackers.size
                }
            }
            if (deletedLocalPaths.isNotEmpty()) FileOps.scanMediaPaths(appCtx, deletedLocalPaths)

            FolderMetaCache.invalidateAll()
            val summary = TransferSummary(
                ok = ok,
                skipped = skipped,
                fail = fail,
                cancelled = cancelFlag.get(),
                firstErr = firstErrRef.get(),
                processedUnits = emitter.doneItems.get(),
                deletedSafIds = deletedSafIds,
                removedSafOccurrenceKeys = removedSafOccurrenceKeys,
                elapsedMs = System.currentTimeMillis() - emitter.startMs
            )
            emitter.finishAndHold(summary, onBeforeDismiss, onDone)
        }
        return handle
    }

    fun runDeleteDeep(
        targets: List<DeepItem>,
        onProgress: (TransferProgress) -> Unit,
        onBeforeDismiss: (() -> Unit)? = null,
        onDone: (TransferSummary) -> Unit
    ): TransferHandle {
        val cancelFlag = AtomicBoolean(false)
        val handle = TransferHandle(cancelFlag)
        val emitter = ProgressEmitter(TransferKind.DELETE, "Vùng sâu", cancelFlag, onProgress)
        emitter.emit(scanning = true, force = true)

        coordPool.execute {
            class DeepDelRoot(
                val root: DeepItem,
                val rootDeleted: AtomicBoolean = AtomicBoolean(false),
                val failed: AtomicBoolean = AtomicBoolean(false)
            )

            val rootTrackers = ArrayList<DeepDelRoot>(targets.size)
            val allFiles = ArrayList<Pair<DeepDelRoot, DeepItem>>()
            val allDirs = ArrayList<Pair<DeepDelRoot, DeepItem>>()
            val seenPaths = HashSet<String>()
            val firstErrRef = AtomicReference("")
            fun recordErr(msg: String) {
                if (msg.isNotEmpty()) firstErrRef.compareAndSet("", msg)
            }

            // Pha 1: Quet phang toan bo tep & thu muc trong Vung sau gan dung muc goc
            for (t in targets) {
                if (cancelFlag.get()) break
                val rt = DeepDelRoot(t)
                rootTrackers.add(rt)
                if (!t.isDir) {
                    if (seenPaths.add(t.path)) {
                        allFiles.add(rt to t)
                        emitter.totalItems.incrementAndGet()
                    }
                } else {
                    val stack = ArrayDeque<DeepItem>()
                    stack.add(t)
                    while (stack.isNotEmpty() && !cancelFlag.get()) {
                        val cur = stack.removeLast()
                        if (!seenPaths.add(cur.path)) continue
                        allDirs.add(rt to cur)
                        emitter.totalItems.incrementAndGet()
                        emitter.currentItem.set("Đang quét: ${cur.name}")
                        emitter.emit(scanning = true)
                        val kidsRes = DeepBridgeClient.listDir(cur.path, true, SortOrder.NAME_ASC)
                        if (kidsRes.isFailure) {
                            rt.failed.set(true)
                            recordErr(kidsRes.exceptionOrNull()?.message ?: "Không đọc được ${cur.name}")
                            continue
                        }
                        for (k in kidsRes.getOrThrow()) {
                            if (k.isDir) {
                                stack.add(k)
                            } else if (seenPaths.add(k.path)) {
                                allFiles.add(rt to k)
                                emitter.totalItems.incrementAndGet()
                            }
                        }
                    }
                }
            }

            emitter.emit(scanning = false, force = true)

            // Pha 2: Xoa tep song song 8 luong THAT
            val failCount = AtomicInteger(0)
            if (!cancelFlag.get() && allFiles.isNotEmpty()) {
                val tasks = allFiles.map { (rt, item) ->
                    Callable<Unit> {
                        if (cancelFlag.get()) return@Callable
                        emitter.enterWorker()
                        try {
                            emitter.currentItem.set(item.name)
                            val r = DeepBridgeClient.delete(item.path)
                            if (r.isFailure) {
                                rt.failed.set(true)
                                failCount.incrementAndGet()
                                recordErr(r.exceptionOrNull()?.message ?: "Lỗi xóa ${item.name}")
                            } else if (item.path == rt.root.path) {
                                rt.rootDeleted.set(true)
                            }
                            emitter.doneItems.incrementAndGet()
                            emitter.emit()
                        } finally {
                            emitter.exitWorker()
                        }
                    }
                }
                workerPool.invokeAll(tasks).forEach { fut ->
                    runCatching { fut.get() }.onFailure { e ->
                        val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                        failCount.incrementAndGet()
                        recordErr(cause.message ?: "Lỗi xóa tệp vùng sâu")
                    }
                }
            }

            // Pha 3: Don thu muc rong tu sau ra nong theo tang song song 8 luong
            if (!cancelFlag.get() && allDirs.isNotEmpty()) {
                val byDepth = allDirs.groupBy { it.second.path.count { ch -> ch == '/' } }
                    .entries.sortedByDescending { it.key }
                for ((_, levelDirs) in byDepth) {
                    if (cancelFlag.get()) break
                    val tasks = levelDirs.map { (rt, dir) ->
                        Callable<Unit> {
                            if (cancelFlag.get()) return@Callable
                            emitter.enterWorker()
                            try {
                                emitter.currentItem.set(dir.name)
                                val r = DeepBridgeClient.delete(dir.path)
                                if (r.isFailure) {
                                    rt.failed.set(true)
                                    failCount.incrementAndGet()
                                    recordErr(r.exceptionOrNull()?.message ?: "Lỗi xóa thư mục ${dir.name}")
                                } else if (dir.path == rt.root.path) {
                                    rt.rootDeleted.set(true)
                                }
                                emitter.doneItems.incrementAndGet()
                                emitter.emit()
                            } finally {
                                emitter.exitWorker()
                            }
                        }
                    }
                    workerPool.invokeAll(tasks).forEach { fut ->
                        runCatching { fut.get() }.onFailure { e ->
                            val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                            failCount.incrementAndGet()
                            recordErr(cause.message ?: "Lỗi xóa thư mục vùng sâu")
                        }
                    }
                }
            }

            val okRoots = rootTrackers.count { it.rootDeleted.get() && !it.failed.get() }
            val failRoots = if (cancelFlag.get()) {
                rootTrackers.count { it.failed.get() }
            } else {
                rootTrackers.count { !it.rootDeleted.get() || it.failed.get() }
            }
            val summary = TransferSummary(
                ok = okRoots,
                skipped = 0,
                fail = failRoots,
                cancelled = cancelFlag.get(),
                firstErr = firstErrRef.get(),
                processedUnits = emitter.doneItems.get(),
                elapsedMs = System.currentTimeMillis() - emitter.startMs
            )
            emitter.finishAndHold(summary, onBeforeDismiss, onDone)
        }
        return handle
    }

    fun runDeleteSaf(
        context: Context,
        targets: List<SafItem>,
        onProgress: (TransferProgress) -> Unit,
        onBeforeDismiss: (() -> Unit)? = null,
        onDone: (TransferSummary) -> Unit
    ): TransferHandle {
        val cancelFlag = AtomicBoolean(false)
        val handle = TransferHandle(cancelFlag)
        val emitter = ProgressEmitter(TransferKind.DELETE, "Termux ~/", cancelFlag, onProgress)
        val appCtx = context.applicationContext
        emitter.totalItems.set(targets.size)
        emitter.emit(scanning = false, force = true)

        coordPool.execute {
            val okCount = AtomicInteger(0)
            val failCount = AtomicInteger(0)
            val firstErr = AtomicReference("")
            val deletedIds = Collections.synchronizedSet(HashSet<String>())

            val tasks = targets.map { t ->
                Callable<Unit> {
                    if (cancelFlag.get()) return@Callable
                    emitter.enterWorker()
                    try {
                        emitter.currentItem.set(t.name)
                        val res = TermuxSafOps.deleteItem(appCtx, t)
                        if (res.isSuccess) {
                            okCount.incrementAndGet()
                            deletedIds.add(t.docId)
                        } else {
                            failCount.incrementAndGet()
                            firstErr.compareAndSet("", res.exceptionOrNull()?.message ?: "Không xóa được ${t.name}")
                        }
                        emitter.doneItems.incrementAndGet()
                        emitter.emit()
                    } finally {
                        emitter.exitWorker()
                    }
                }
            }
            workerPool.invokeAll(tasks).forEach { fut ->
                runCatching { fut.get() }.onFailure { e ->
                    val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                    failCount.incrementAndGet()
                    firstErr.compareAndSet("", cause.message ?: "Lỗi xóa mục Termux")
                }
            }
            FolderMetaCache.invalidateAll()
            val summary = TransferSummary(
                ok = okCount.get(),
                skipped = 0,
                fail = failCount.get(),
                cancelled = cancelFlag.get(),
                firstErr = firstErr.get(),
                processedUnits = emitter.doneItems.get(),
                deletedSafIds = deletedIds,
                elapsedMs = System.currentTimeMillis() - emitter.startMs
            )
            emitter.finishAndHold(summary, onBeforeDismiss, onDone)
        }
        return handle
    }
}

/**
 * Lop phu tien do toan man hinh co chuyen dong lo xo, nen toi + lam mo trang phia sau,
 * va nhip chot hoan tat 100% tick xanh truoc khi tan mo lien mach.
 */
@Composable
fun TransferProgressOverlay(
    progress: TransferProgress?,
    onCancel: () -> Unit
) {
    var lastShown by remember { mutableStateOf<TransferProgress?>(null) }
    if (progress != null) {
        lastShown = progress
    }

    AnimatedVisibility(
        visible = progress != null,
        enter = fadeIn(animationSpec = tween(170)),
        exit = fadeOut(animationSpec = tween(210))
    ) {
        val shown = progress ?: lastShown ?: return@AnimatedVisibility
        val targetAccent = when {
            shown.finished && !shown.failed -> Color(0xFF34D399)
            shown.finished && shown.failed -> Color(0xFFF87171)
            else -> shown.kind.accentColor
        }
        val accent by animateColorAsState(
            targetValue = targetAccent,
            animationSpec = tween(220),
            label = "transfer_accent"
        )

        val inf = rememberInfiniteTransition(label = "transfer_anim")
        val spinDeg by inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(820, easing = LinearEasing), RepeatMode.Restart),
            label = "spin"
        )
        val shimmerPos by inf.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(tween(1050, easing = LinearEasing), RepeatMode.Restart),
            label = "shimmer"
        )

        val rawFraction = when {
            shown.finished && !shown.failed -> 1f
            shown.scanning -> 0f
            shown.totalBytes > 0L -> (shown.doneBytes.toFloat() / shown.totalBytes.toFloat()).coerceIn(0f, 1f)
            shown.totalItems > 0 -> (shown.doneItems.toFloat() / shown.totalItems.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        val smoothFraction by animateFloatAsState(
            targetValue = rawFraction,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
            label = "bar_fill"
        )
        val pct = (rawFraction * 100f).toInt().coerceIn(0, 100)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xA805070C))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(horizontal = 22.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedVisibility(
                visible = progress != null,
                enter = scaleIn(
                    initialScale = 0.90f,
                    animationSpec = spring(dampingRatio = 0.76f, stiffness = 420f)
                ) + fadeIn(tween(150)),
                exit = scaleOut(targetScale = 0.94f, animationSpec = tween(180)) + fadeOut(tween(180))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFF161C29), Color(0xFF0E131D))
                            )
                        )
                        .border(1.3.dp, accent.copy(alpha = 0.72f), RoundedCornerShape(18.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Vong xoay trang thai -> chuyen thanh tick xanh khi xong
                        Canvas(modifier = Modifier.size(32.dp)) {
                            val strokeW = 3.4.dp.toPx()
                            val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            if (shown.finished) {
                                drawCircle(color = accent.copy(alpha = 0.20f))
                                drawCircle(color = accent, style = stroke)
                                if (!shown.failed) {
                                    val p = Path().apply {
                                        moveTo(size.width * 0.28f, size.height * 0.52f)
                                        lineTo(size.width * 0.44f, size.height * 0.68f)
                                        lineTo(size.width * 0.73f, size.height * 0.34f)
                                    }
                                    drawPath(path = p, color = accent, style = stroke)
                                } else {
                                    drawLine(
                                        color = accent,
                                        start = Offset(size.width * 0.34f, size.height * 0.34f),
                                        end = Offset(size.width * 0.66f, size.height * 0.66f),
                                        strokeWidth = strokeW,
                                        cap = StrokeCap.Round
                                    )
                                    drawLine(
                                        color = accent,
                                        start = Offset(size.width * 0.66f, size.height * 0.34f),
                                        end = Offset(size.width * 0.34f, size.height * 0.66f),
                                        strokeWidth = strokeW,
                                        cap = StrokeCap.Round
                                    )
                                }
                            } else {
                                drawCircle(color = FmTheme.c.surfaceAlt, style = stroke)
                                drawArc(
                                    color = accent,
                                    startAngle = spinDeg,
                                    sweepAngle = 115f,
                                    useCenter = false,
                                    style = stroke
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    shown.finished && !shown.failed -> "Hoàn tất!"
                                    shown.finished && shown.cancelling -> "Đã dừng"
                                    shown.finished && shown.failed -> "Xong có lỗi"
                                    shown.cancelling -> "Đang dừng an toàn..."
                                    else -> shown.kind.title
                                },
                                color = FmTheme.c.textMain,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Đích: ${shown.destLabel}",
                                color = FmTheme.c.textSub,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(accent.copy(alpha = 0.16f))
                                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (shown.finished) "Đỉnh ${shown.activeThreads}/${shown.threads}T"
                                else "${shown.activeThreads}/${shown.threads} luồng",
                                color = accent,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Thanh tien do muot + vet sang chay
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(11.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(FmTheme.c.bg)
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height
                            if (!shown.finished && (shown.scanning || (shown.totalItems == 0 && shown.totalBytes == 0L))) {
                                val segW = w * 0.34f
                                val startX = (shimmerPos * w) - segW * 0.5f
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(Color.Transparent, accent, Color.Transparent),
                                        startX = startX,
                                        endX = startX + segW
                                    ),
                                    topLeft = Offset(startX.coerceAtLeast(0f), 0f),
                                    size = Size(segW.coerceAtMost(w), h)
                                )
                            } else {
                                val fillW = (w * smoothFraction).coerceIn(0f, w)
                                drawRect(color = accent, size = Size(fillW, h))
                                if (!shown.finished && fillW > 8f) {
                                    val glowX = shimmerPos * fillW
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.48f), Color.Transparent),
                                            startX = glowX - 44f,
                                            endX = glowX + 44f
                                        ),
                                        size = Size(fillW, h)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (shown.scanning && !shown.finished) "Đang quét mục..." else "$pct%",
                            color = accent,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (shown.totalItems > 0) "${shown.doneItems} / ${shown.totalItems} mục"
                            else "${shown.doneItems} mục",
                            color = Color(0xFFE2E8F0),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    val speedLine = when {
                        shown.finished -> shown.doneMessage
                        shown.scanning -> "Đang thống kê kích thước & cây thư mục..."
                        shown.kind == TransferKind.DELETE -> {
                            String.format(Locale.US, "Tốc độ: %.0f mục/giây", shown.itemsPerSec)
                        }
                        shown.totalBytes > 0L -> {
                            "${FileOps.formatSize(shown.doneBytes)} / ${FileOps.formatSize(shown.totalBytes)} • ${FileOps.formatSize(shown.speedBytesPerSec)}/s"
                        }
                        else -> String.format(Locale.US, "Tốc độ: %.1f mục/giây", shown.itemsPerSec)
                    }
                    Text(
                        text = speedLine,
                        color = if (shown.finished) accent else Color(0xFFCBD5E1),
                        fontSize = 11.sp,
                        fontWeight = if (shown.finished) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (!shown.finished) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(7.dp))
                                .background(FmTheme.c.bg)
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = shown.currentItem,
                                color = FmTheme.c.textSub,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (shown.cancelling) FmTheme.c.surfaceAlt else Color(0xFF7F1D1D))
                                    .clickable(enabled = !shown.cancelling, onClick = onCancel)
                                    .padding(horizontal = 16.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = if (shown.cancelling) "Đang dừng..." else "Hủy",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
