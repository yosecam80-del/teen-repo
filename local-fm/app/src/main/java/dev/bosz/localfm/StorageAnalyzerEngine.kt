package dev.bosz.localfm

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

data class SafCachedEntry(
    val docId: String,
    val parentDocId: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val lastModified: Long,
    val relPath: String = "~",
    val normName: String = SearchEngine.normalizeVietnamese(name)
)

data class DeepCachedEntry(
    val path: String,
    val parent: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val lastModified: Long,
    val normName: String = SearchEngine.normalizeVietnamese(name)
)

data class MediaScanProgress(
    val visitedDirectories: Int,
    val matchedFiles: Int,
    val failedDirectories: Int,
    val complete: Boolean,
    val reason: String? = null
)

data class MediaScanResult<T>(
    val entries: List<T>,
    val progress: MediaScanProgress
)

data class SyncReport(
    val localCount: Int,
    val localComplete: Boolean,
    val safCount: Int,
    val safConnected: Boolean,
    val safComplete: Boolean,
    val deepCount: Int,
    val deepConnected: Boolean,
    val deepComplete: Boolean,
    val prunedFts: Int,
    val prunedOcr: Int,
    val prunedVec: Int,
    val elapsedMs: Long
) {
    val totalPruned: Int get() = prunedFts + prunedOcr + prunedVec
}

/**
 * Bo dong bo chi muc 3 vung: Bo nho may (RAM 8 luong) + Termux ~/ (SAF) + Vung sau (DeepBridge),
 * kem xoa dem cu va don ban ghi "tep ma" trong ca 3 kho SQLite tim sau.
 */
object UnifiedIndexSync {
    private val safEntriesRef = AtomicReference<List<SafCachedEntry>>(emptyList())
    private val deepEntriesRef = AtomicReference<List<DeepCachedEntry>>(emptyList())
    private val syncing = AtomicBoolean(false)
    private val lastSyncMs = AtomicReference(0L)

    private val syncPool = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "lfm-sync-3r").apply { isDaemon = true }
    }

    fun currentSafEntries(): List<SafCachedEntry> = safEntriesRef.get()
    fun currentDeepEntries(): List<DeepCachedEntry> = deepEntriesRef.get()
    fun updateSafSnapshot(list: List<SafCachedEntry>) {
        safEntriesRef.set(list)
        FolderMetaCache.rebuildFromSafEntries(list)
    }
    fun updateDeepSnapshot(list: List<DeepCachedEntry>) {
        deepEntriesRef.set(list)
        FolderMetaCache.rebuildFromDeepEntries(list)
    }
    fun isSyncing(): Boolean = syncing.get()
    fun lastSyncTime(): Long = lastSyncMs.get()

    fun syncAllRegions(
        context: Context,
        rootDir: File,
        termuxTreeUri: Uri?,
        includeDeep: Boolean = DeepBridgeClient.currentStatus().connected,
        onProgress: ((String) -> Unit)? = null,
        onDone: ((SyncReport) -> Unit)? = null
    ) {
        if (!syncing.compareAndSet(false, true)) {
            onProgress?.invoke("Đang có lượt đồng bộ khác chạy; lượt này chưa được thực hiện.")
            onDone?.invoke(
                SyncReport(
                    localCount = RamFileIndex.count(),
                    localComplete = false,
                    safCount = safEntriesRef.get().size,
                    safConnected = termuxTreeUri != null,
                    safComplete = false,
                    deepCount = deepEntriesRef.get().size,
                    deepConnected = DeepBridgeClient.currentStatus().connected,
                    deepComplete = false,
                    prunedFts = 0,
                    prunedOcr = 0,
                    prunedVec = 0,
                    elapsedMs = 0L
                )
            )
            return
        }
        val appCtx = context.applicationContext
        Thread({
            val t0 = System.currentTimeMillis()
            try {
                onProgress?.invoke("Đang xóa đệm cũ & quét đồng bộ 3 vùng...")
                FolderMetaCache.invalidateAll()
                FileOps.invalidateMtimeCache()
                FileOps.invalidateCategoryCache()
                TermuxSafOps.invalidateMtimeCache()
                DeepDirListCache.invalidateAll()

                val localLatch = CountDownLatch(1)
                var localCnt = 0
                var localComplete = false
                var localAlive: HashSet<String>? = null

                RamFileIndex.rebuildAsync(
                    context = appCtx,
                    rootDir = rootDir,
                    force = true,
                    onDone = { _, _ -> },
                    onScanResult = { result ->
                        localCnt = result.count
                        localComplete = result.complete
                        if (result.complete) {
                            val cur = RamFileIndex.currentEntries()
                            val set = HashSet<String>(cur.size)
                            for (e in cur) {
                                if (!e.isDir) set.add(e.path)
                            }
                            localAlive = set
                        }
                        localLatch.countDown()
                    }
                )

                val safLatch = CountDownLatch(1)
                var safCnt = 0
                var safComplete = false
                var safAlive: HashSet<String>? = null
                if (termuxTreeUri != null) {
                    syncPool.execute {
                        try {
                            val (list, ok) = scanSafSnapshot(appCtx, termuxTreeUri)
                            safEntriesRef.set(list)
                            FolderMetaCache.rebuildFromSafEntries(list)
                            safCnt = list.size
                            safComplete = ok
                            if (ok) {
                                val set = HashSet<String>(list.size)
                                for (e in list) if (!e.isDir) set.add("saf:${e.docId}")
                                safAlive = set
                            }
                        } finally {
                            safLatch.countDown()
                        }
                    }
                } else {
                    safEntriesRef.set(emptyList())
                    safLatch.countDown()
                }

                var deepConnected = includeDeep && DeepBridgeClient.currentStatus().connected
                if (!deepConnected && DeepBridgeClient.hasTermuxRunPermission(appCtx)) {
                    onProgress?.invoke("Đang tự kích trạm Vùng sâu qua Termux...")
                    deepConnected = DeepBridgeClient.ensureConnectedViaTermux(appCtx, waitMs = 5000L)
                }
                val deepLatch = CountDownLatch(1)
                var deepCnt = 0
                var deepComplete = false
                var deepAlive: HashSet<String>? = null
                if (deepConnected) {
                    syncPool.execute {
                        try {
                            val (list, ok) = scanDeepSnapshot()
                            deepEntriesRef.set(list)
                            FolderMetaCache.rebuildFromDeepEntries(list)
                            deepCnt = list.size
                            deepComplete = ok
                            if (ok) {
                                val set = HashSet<String>(list.size)
                                for (e in list) if (!e.isDir) set.add("deep:${e.path}")
                                deepAlive = set
                            }
                        } finally {
                            deepLatch.countDown()
                        }
                    }
                } else {
                    deepEntriesRef.set(emptyList())
                    deepLatch.countDown()
                }

                localLatch.await()
                safLatch.await()
                deepLatch.await()

                onProgress?.invoke("Đang dọn bản ghi tệp ma trong 3 kho tìm sâu...")
                val ftsDb = ContentFtsDb.get(appCtx)
                val ocrDb = MediaOcrDb.get(appCtx)
                val vecDb = SemanticVecDb.get(appCtx)
                val asrDb = AudioAsrDb.get(appCtx)

                var pFts = 0
                var pOcr = 0
                var pVec = 0
                val rootPrefix = rootDir.path.trimEnd('/') + "/"

                if (localComplete) localAlive?.let { alive ->
                    if (alive.isNotEmpty()) {
                        pFts += ftsDb.pruneMissingPaths(rootPrefix, alive)
                        pOcr += ocrDb.pruneMissingPaths(rootPrefix, alive)
                        pVec += vecDb.pruneMissingPaths(rootPrefix, alive)
                        pOcr += asrDb.pruneMissingPaths(rootPrefix, alive)
                    }
                }
                if (safComplete) {
                    safAlive?.let { alive ->
                        pFts += ftsDb.pruneMissingPaths("saf:", alive)
                        pOcr += ocrDb.pruneMissingPaths("saf:", alive)
                        pVec += vecDb.pruneMissingPaths("saf:", alive)
                        pOcr += asrDb.pruneMissingPaths("saf:", alive)
                    }
                }
                if (deepComplete) {
                    deepAlive?.let { alive ->
                        pFts += ftsDb.pruneMissingPaths("deep:", alive)
                        pOcr += ocrDb.pruneMissingPaths("deep:", alive)
                        pVec += vecDb.pruneMissingPaths("deep:", alive)
                        pOcr += asrDb.pruneMissingPaths("deep:", alive)
                    }
                }
                if (pFts > 0) ftsDb.optimizeIndex()
                if (pOcr > 0) {
                    ocrDb.optimizeIndex()
                    asrDb.optimizeIndex()
                }

                val elapsed = System.currentTimeMillis() - t0
                lastSyncMs.set(System.currentTimeMillis())
                onDone?.invoke(
                    SyncReport(
                        localCount = localCnt,
                        localComplete = localComplete,
                        safCount = safCnt,
                        safConnected = termuxTreeUri != null,
                        safComplete = safComplete,
                        deepCount = deepCnt,
                        deepConnected = deepConnected,
                        deepComplete = deepComplete,
                        prunedFts = pFts,
                        prunedOcr = pOcr,
                        prunedVec = pVec,
                        elapsedMs = elapsed
                    )
                )
            } finally {
                syncing.set(false)
            }
        }, "lfm-sync-master").start()
    }

    internal fun scanSafSnapshot(
        context: Context,
        treeUri: Uri,
        maxEntries: Int = 45_000,
        timeoutMs: Long = 18_000L
    ): Pair<List<SafCachedEntry>, Boolean> {
        data class SafScanNode(
            val docId: String,
            val relPath: String,
            val ancestors: Set<String>
        )

        val out = ArrayList<SafCachedEntry>(1024)
        val rootId = runCatching {
            TermuxSafOps.rootDocId(treeUri)
        }.getOrNull() ?: return emptyList<SafCachedEntry>() to false

        val queue = ArrayDeque<SafScanNode>()
        val seenOccurrences = HashSet<Pair<String, String>>(512)
        queue.add(SafScanNode(rootId, "~", setOf(rootId)))

        val deadline = System.currentTimeMillis() + timeoutMs
        var truncated = false
        var rootOk = false
        var failed = false

        while (queue.isNotEmpty()) {
            if (System.currentTimeMillis() > deadline || out.size >= maxEntries) {
                truncated = true
                break
            }

            val node = queue.removeFirst()
            val res = TermuxSafOps.listChildren(
                context = context,
                treeUri = treeUri,
                parentDocId = node.docId,
                showHidden = true,
                sortOrder = SortOrder.NAME_ASC,
                computeDeepMtime = false
            )

            if (node.docId == rootId) {
                if (res.isFailure) return emptyList<SafCachedEntry>() to false
                rootOk = true
            }

            val list = res.getOrNull()
            if (list == null) {
                failed = true
                continue
            }

            for (it in list) {
                if (node.docId == rootId && it.isDir && it.name == "storage") continue

                val occurrence = node.docId to it.docId
                if (!seenOccurrences.add(occurrence)) continue

                out.add(
                    SafCachedEntry(
                        docId = it.docId,
                        parentDocId = node.docId,
                        name = it.name,
                        isDir = it.isDir,
                        size = it.size,
                        lastModified = it.lastModified,
                        relPath = node.relPath
                    )
                )

                // Expand each occurrence, but stop cycles within its own ancestry.
                if (it.isDir && it.docId !in node.ancestors) {
                    queue.addLast(
                        SafScanNode(
                            docId = it.docId,
                            relPath = "${node.relPath}/${it.name}",
                            ancestors = node.ancestors + it.docId
                        )
                    )
                }

                if (out.size >= maxEntries) {
                    truncated = true
                    break
                }
            }
        }

        return out to (rootOk && !truncated && !failed)
    }

    internal fun scanDeepSnapshot(
        maxEntries: Int = 60_000,
        timeoutMs: Long = 18_000L
    ): Pair<List<DeepCachedEntry>, Boolean> {
        if (!DeepBridgeClient.currentStatus().connected) {
            return emptyList<DeepCachedEntry>() to false
        }

        val out = ArrayList<DeepCachedEntry>(2048)
        val roots = listOf(DeepBridgeProto.DEEP_DATA, DeepBridgeProto.DEEP_OBB)
        val queue = ArrayDeque<String>()
        val visited = HashSet<String>(1024)
        roots.forEach {
            queue.add(it)
            visited.add(it)
        }

        val successfulRoots = HashSet<String>()
        val deadline = System.currentTimeMillis() + timeoutMs
        var truncated = false
        var failed = false

        while (queue.isNotEmpty()) {
            if (System.currentTimeMillis() > deadline || out.size >= maxEntries) {
                truncated = true
                break
            }

            val curPath = queue.removeFirst()
            val res = DeepBridgeClient.listDir(
                curPath,
                showHidden = true,
                sortOrder = SortOrder.NAME_ASC,
                computeDeepMtime = false
            )

            if (curPath in roots && res.isSuccess) {
                successfulRoots.add(curPath)
            }

            val list = res.getOrNull()
            if (list == null) {
                failed = true
                continue
            }

            for (it in list) {
                out.add(
                    DeepCachedEntry(
                        path = it.path,
                        parent = curPath,
                        name = it.name,
                        isDir = it.isDir,
                        size = it.size,
                        lastModified = it.lastModified
                    )
                )

                if (it.isDir && visited.add(it.path)) {
                    queue.addLast(it.path)
                }

                if (out.size >= maxEntries) {
                    truncated = true
                    break
                }
            }
        }

        return out to (successfulRoots.containsAll(roots) && !truncated && !failed)
    }


    private const val MEDIA_SCAN_CACHE_TTL_MS = 45_000L
    private const val MEDIA_SCAN_TIMEOUT_MS = 18_000L
    private const val MEDIA_SCAN_CALL_TIMEOUT_MS = 3_000L
    private const val MEDIA_SCAN_MAX_DIRS = 10_000
    private const val MEDIA_SCAN_MAX_FILES = 30_000

    private val safMediaCache =
        ConcurrentHashMap<String, Pair<MediaScanResult<SafCachedEntry>, Long>>()
    private val deepMediaCache =
        ConcurrentHashMap<String, Pair<MediaScanResult<DeepCachedEntry>, Long>>()

    private fun newMediaCallPool(name: String) = ThreadPoolExecutor(
        2,
        2,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(2),
        { task -> Thread(task, name).apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    private val safMediaCallPool = newMediaCallPool("lfm-media-saf")
    private val deepMediaCallPool = newMediaCallPool("lfm-media-deep")

    fun invalidateMediaScanCache() {
        safMediaCache.clear()
        deepMediaCache.clear()
    }

    private fun <T> boundedMediaCall(
        pool: ThreadPoolExecutor,
        timeoutMs: Long,
        call: () -> T
    ): Result<T> {
        val future = try {
            pool.submit(Callable<T> { call() })
        } catch (t: Throwable) {
            return Result.failure(t)
        }

        return try {
            Result.success(future.get(timeoutMs, TimeUnit.MILLISECONDS))
        } catch (t: TimeoutException) {
            future.cancel(true)
            Result.failure(
                IllegalStateException("Lời gọi provider/Binder quá ${timeoutMs}ms", t)
            )
        } catch (t: ExecutionException) {
            Result.failure(t.cause ?: t)
        } catch (t: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
            Result.failure(t)
        } catch (t: Throwable) {
            future.cancel(true)
            Result.failure(t)
        }
    }

    internal fun scanSafMediaSnapshot(
        context: Context,
        treeUri: Uri,
        category: MediaCategory,
        shouldStop: () -> Boolean = { false },
        onPartial: ((List<SafCachedEntry>, MediaScanProgress) -> Unit)? = null
    ): MediaScanResult<SafCachedEntry> {
        val cacheKey = "$treeUri|${category.name}"
        val now = System.currentTimeMillis()
        safMediaCache[cacheKey]?.let { cached ->
            if (now - cached.second < MEDIA_SCAN_CACHE_TTL_MS) {
                runCatching { onPartial?.invoke(cached.first.entries, cached.first.progress) }
                return cached.first
            }
            safMediaCache.remove(cacheKey)
        }

        val rootResult = runCatching { TermuxSafOps.rootDocId(treeUri) }
        val rootId = rootResult.getOrNull()
        if (rootId.isNullOrBlank()) {
            val rootError = rootResult.exceptionOrNull()
            val rootReason = if (rootError is SecurityException) {
                "SAF từ chối quyền truy cập thư mục gốc; quyền thư mục Termux có thể không còn hiệu lực"
            } else {
                "Không truy cập được SAF root; URI hoặc nhà cung cấp tài liệu không hợp lệ"
            }
            val result = MediaScanResult<SafCachedEntry>(
                emptyList(),
                MediaScanProgress(0, 0, 1, false, rootReason)
            )
            runCatching { onPartial?.invoke(result.entries, result.progress) }
            return result
        }

        data class Node(
            val docId: String,
            val relPath: String,
            val ancestors: Set<String>
        )

        val queue = ArrayDeque<Node>()
        val seenOccurrences = HashSet<Pair<String, String>>()
        val out = ArrayList<SafCachedEntry>(512)
        queue.add(Node(rootId, "~", setOf(rootId)))

        val deadline = System.currentTimeMillis() + MEDIA_SCAN_TIMEOUT_MS
        var visited = 0
        var failed = 0
        var permissionDenied = false
        var rootOk = false
        var stopReason: String? = null
        var lastPublishMs = 0L
        var lastPublishCount = 0

        fun publish(force: Boolean = false) {
            val tick = System.currentTimeMillis()
            if (!force &&
                tick - lastPublishMs < 450L &&
                out.size - lastPublishCount < 24
            ) return

            val progress = MediaScanProgress(
                visited,
                out.size,
                failed,
                false,
                null
            )
            runCatching { onPartial?.invoke(out.toList(), progress) }
            lastPublishMs = tick
            lastPublishCount = out.size
        }

        while (queue.isNotEmpty()) {
            if (shouldStop()) {
                stopReason = "Đã chuyển khỏi danh mục đang quét"
                break
            }
            if (System.currentTimeMillis() >= deadline) {
                stopReason = "Hết thời gian quét tổng"
                break
            }
            if (visited >= MEDIA_SCAN_MAX_DIRS) {
                stopReason = "Đạt giới hạn thư mục"
                break
            }

            val node = queue.removeFirst()
            visited++

            val response = boundedMediaCall(safMediaCallPool, MEDIA_SCAN_CALL_TIMEOUT_MS) {
                TermuxSafOps.listChildren(
                    context = context,
                    treeUri = treeUri,
                    parentDocId = node.docId,
                    showHidden = true,
                    sortOrder = SortOrder.NAME_ASC,
                    computeDeepMtime = false
                ).getOrThrow()
            }

            val children = response.getOrNull()
            if (children == null) {
                if (response.exceptionOrNull() is SecurityException) {
                    permissionDenied = true
                }
                failed++
                publish()
                continue
            }

            if (node.docId == rootId) rootOk = true

            for (item in children) {
                if (node.docId == rootId && item.isDir && item.name == "storage") {
                    continue
                }

                if (!seenOccurrences.add(node.docId to item.docId)) continue

                if (item.isDir) {
                    if (item.docId !in node.ancestors) {
                        queue.addLast(
                            Node(
                                item.docId,
                                "${node.relPath}/${item.name}",
                                node.ancestors + item.docId
                            )
                        )
                    }
                } else if (FileOps.matchesCategory(item.name, category)) {
                    out.add(
                        SafCachedEntry(
                            docId = item.docId,
                            parentDocId = node.docId,
                            name = item.name,
                            isDir = false,
                            size = item.size,
                            lastModified = item.lastModified,
                            relPath = node.relPath
                        )
                    )
                    if (out.size >= MEDIA_SCAN_MAX_FILES) {
                        stopReason = "Đạt giới hạn tệp Media"
                        break
                    }
                }
            }

            publish()
            if (stopReason != null) break
        }

        val complete = rootOk && queue.isEmpty() && failed == 0 && stopReason == null
        val reason = if (complete) null else stopReason
            ?: if (permissionDenied) {
                "SAF từ chối quyền truy cập ở ít nhất một nhánh; quyền thư mục Termux có thể không còn hiệu lực"
            } else if (!rootOk) {
                "Không đọc được thư mục gốc SAF; nhà cung cấp tài liệu không trả được dữ liệu"
            } else if (failed > 0) {
                "Nhà cung cấp SAF không đọc được $failed nhánh"
            } else {
                "Cây SAF chưa được duyệt hết"
            }

        val result = MediaScanResult(
            out.toList(),
            MediaScanProgress(visited, out.size, failed, complete, reason)
        )
        runCatching { onPartial?.invoke(result.entries, result.progress) }

        if (complete) {
            safMediaCache[cacheKey] = result to System.currentTimeMillis()
        }
        return result
    }

    internal fun scanDeepMediaSnapshot(
        category: MediaCategory,
        shouldStop: () -> Boolean = { false },
        onPartial: ((List<DeepCachedEntry>, MediaScanProgress) -> Unit)? = null
    ): MediaScanResult<DeepCachedEntry> {
        val cacheKey =
            "${DeepBridgeProto.DEEP_DATA}|${DeepBridgeProto.DEEP_OBB}|${category.name}"
        if (!DeepBridgeClient.currentStatus().connected) {
            val result = MediaScanResult<DeepCachedEntry>(
                emptyList(),
                MediaScanProgress(0, 0, 0, false, "Deep Bridge chưa kết nối")
            )
            runCatching { onPartial?.invoke(result.entries, result.progress) }
            return result
        }

        val now = System.currentTimeMillis()
        deepMediaCache[cacheKey]?.let { cached ->
            if (now - cached.second < MEDIA_SCAN_CACHE_TTL_MS) {
                runCatching { onPartial?.invoke(cached.first.entries, cached.first.progress) }
                return cached.first
            }
            deepMediaCache.remove(cacheKey)
        }

        val roots = listOf(DeepBridgeProto.DEEP_DATA, DeepBridgeProto.DEEP_OBB)
        val queue = ArrayDeque<String>()
        val visitedPaths = HashSet<String>()
        roots.forEach {
            queue.addLast(it)
            visitedPaths.add(it)
        }

        val successfulRoots = HashSet<String>()
        val out = ArrayList<DeepCachedEntry>(512)
        val deadline = System.currentTimeMillis() + MEDIA_SCAN_TIMEOUT_MS
        var visited = 0
        var failed = 0
        var stopReason: String? = null
        var lastPublishMs = 0L
        var lastPublishCount = 0

        fun publish(force: Boolean = false) {
            val tick = System.currentTimeMillis()
            if (!force &&
                tick - lastPublishMs < 450L &&
                out.size - lastPublishCount < 24
            ) return

            val progress = MediaScanProgress(
                visited,
                out.size,
                failed,
                false,
                null
            )
            runCatching { onPartial?.invoke(out.toList(), progress) }
            lastPublishMs = tick
            lastPublishCount = out.size
        }

        while (queue.isNotEmpty()) {
            if (shouldStop()) {
                stopReason = "Đã chuyển khỏi danh mục đang quét"
                break
            }
            if (!DeepBridgeClient.currentStatus().connected) {
                stopReason = "Deep Bridge đã ngắt kết nối trong khi quét"
                break
            }
            if (System.currentTimeMillis() >= deadline) {
                stopReason = "Hết thời gian quét tổng"
                break
            }
            if (visited >= MEDIA_SCAN_MAX_DIRS) {
                stopReason = "Đạt giới hạn thư mục"
                break
            }

            val current = queue.removeFirst()
            visited++

            val response = boundedMediaCall(deepMediaCallPool, MEDIA_SCAN_CALL_TIMEOUT_MS) {
                DeepBridgeClient.listDir(
                    current,
                    showHidden = true,
                    sortOrder = SortOrder.NAME_ASC,
                    computeDeepMtime = false
                ).getOrThrow()
            }

            val children = response.getOrNull()
            if (children == null) {
                val bridgeStatus = runCatching {
                    DeepBridgeClient.refreshStatus()
                }.getOrNull()
                if (bridgeStatus?.connected != true) {
                    stopReason = "Deep Bridge đã ngắt kết nối trong khi quét"
                    publish(force = true)
                    break
                }
                failed++
                publish()
                continue
            }

            if (current in roots) successfulRoots.add(current)

            for (item in children) {
                if (item.isDir) {
                    if (visitedPaths.add(item.path)) queue.addLast(item.path)
                } else if (FileOps.matchesCategory(item.name, category)) {
                    out.add(
                        DeepCachedEntry(
                            path = item.path,
                            parent = current,
                            name = item.name,
                            isDir = false,
                            size = item.size,
                            lastModified = item.lastModified
                        )
                    )
                    if (out.size >= MEDIA_SCAN_MAX_FILES) {
                        stopReason = "Đạt giới hạn tệp Media"
                        break
                    }
                }
            }

            publish()
            if (stopReason != null) break
        }

        val bridgeConnected = DeepBridgeClient.currentStatus().connected
        val complete = successfulRoots.containsAll(roots) &&
            queue.isEmpty() && failed == 0 && stopReason == null && bridgeConnected

        val reason = if (complete) null else stopReason
            ?: if (!bridgeConnected) "Deep Bridge đã ngắt kết nối trong khi quét"
            else if (failed > 0) "Có $failed thư mục DEEP không đọc được"
            else if (!successfulRoots.containsAll(roots)) "Không đọc được đủ hai root DEEP"
            else "Cây DEEP chưa được duyệt hết"

        val result = MediaScanResult(
            out.toList(),
            MediaScanProgress(visited, out.size, failed, complete, reason)
        )
        runCatching { onPartial?.invoke(result.entries, result.progress) }

        if (complete) {
            deepMediaCache[cacheKey] = result to System.currentTimeMillis()
        }
        return result
    }


}

// =====================================================================
// STORAGE ANALYZER + SMART JUNK + 3-TIER DUPLICATES + SMART REORG
// =====================================================================

enum class AnalyzerCategory(val label: String, val colorHex: Long) {
    VIDEOS("Video", 0xFF38BDF8),
    IMAGES("Ảnh", 0xFF34D399),
    AUDIO("Âm thanh", 0xFFA78BFA),
    DOCS_CODE("Tài liệu & Code", 0xFFFBBF24),
    APK_ARCHIVE("APK & Nén", 0xFFFB7185),
    DEEP_DATA("Vùng sâu (data/obb)", 0xFFF97316),
    TERMUX("Termux ~/", 0xFF2DD4BF),
    OTHER("Khác", 0xFF94A3B8),
    SYSTEM("Hệ thống / Không quyền", 0xFF475569)
}

enum class JunkRisk { SAFE, REVIEW }

enum class JunkTargetRegion { LOCAL, DEEP }

data class JunkItem(
    val id: String,
    val path: String,
    val name: String,
    val size: Long,
    val isDir: Boolean,
    val region: JunkTargetRegion,
    val detail: String,
    val defaultSelected: Boolean
)

data class JunkGroup(
    val id: String,
    val title: String,
    val subtitle: String,
    val risk: JunkRisk,
    val items: List<JunkItem>
) {
    val totalBytes: Long get() = items.sumOf { it.size }
}

data class DirNodeStat(
    val path: String,
    val name: String,
    val totalBytes: Long,
    val fileCount: Int,
    val subDirCount: Int,
    val childDirPaths: List<String>,
    val directFiles: List<RamIndexEntry>
)

data class DuplicateGroup(
    val sha256: String,
    val fileSize: Long,
    val files: List<RamIndexEntry>,
    val recommendedKeepIndex: Int
) {
    val wastedBytes: Long get() = fileSize * (files.size - 1).coerceAtLeast(0)
}

data class DuplicateScanResult(
    val groups: List<DuplicateGroup>,
    val complete: Boolean,
    val candidateFiles: Int,
    val failedFiles: Int,
    val elapsedMs: Long,
    val reason: String? = null
)

data class StorageSnapshot(
    val totalBytes: Long,
    val freeBytes: Long,
    val usedBytes: Long,
    val scannedLocalBytes: Long,
    val localComplete: Boolean,
    val deepBytes: Long,
    val deepIncluded: Boolean,
    val termuxBytes: Long,
    val termuxIncluded: Boolean,
    val totalLocalFiles: Int,
    val totalLocalDirs: Int,
    val categoryBytes: Map<AnalyzerCategory, Long>,
    val dirStats: Map<String, DirNodeStat>,
    val largeFiles: List<RamIndexEntry>,
    val junkGroups: List<JunkGroup>,
    val generatedAtMs: Long,
    val scanMs: Long
)

enum class ReorgMode(val label: String, val desc: String) {
    BY_TYPE("Theo loại tệp", "Ảnh / Video / Âm thanh / Tài liệu / APK / Nén / Code / Khác"),
    BY_MONTH("Theo Năm-Tháng", "Gom vào thư mục 2026-11, 2026-10...")
}

data class ReorgMoveEntry(
    val source: File,
    val targetDirName: String,
    val targetFile: File,
    val size: Long,
    val lastModified: Long
)

data class ReorgPlan(
    val rootDir: File,
    val mode: ReorgMode,
    val moves: List<ReorgMoveEntry>,
    val skippedProtected: Int,
    val folderSummary: List<Pair<String, Pair<Int, Long>>>,
    val inventoryFingerprint: String
) {
    val totalBytes: Long get() = moves.sumOf { it.size }
}

data class ReorgUndoEntry(
    val originalSource: File,
    val movedDestination: File,
    val size: Long,
    val lastModified: Long,
    val sha256: String
)

data class ReorgUndoLog(
    val rootDir: File,
    val mode: ReorgMode,
    val timestampMs: Long,
    val movedEntries: List<ReorgUndoEntry>,
    val createdDirs: List<File>
)

data class ReorgExecResult(
    val ok: Int,
    val fail: Int,
    val firstErr: String,
    val undoAvailable: Boolean
)

object StorageAnalyzerEngine {

    private val archiveExts = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso")
    private val codeExts = setOf(
        "kt", "java", "py", "js", "ts", "jsx", "tsx", "html", "htm", "css", "scss",
        "c", "cpp", "h", "hpp", "rs", "go", "sh", "bash", "zsh", "gradle", "yml",
        "yaml", "toml", "ini", "cfg", "conf", "sql", "properties", "smali"
    )
    private val tempExts = setOf("tmp", "part", "crdownload", "download", "bak")
    private val hashPool = Executors.newFixedThreadPool(8) { r ->
        Thread(r, "lfm-dup-hash").apply { isDaemon = true }
    }

    private val lastUndoRef = AtomicReference<ReorgUndoLog?>(null)
    private val lastSnapshotRef = AtomicReference<StorageSnapshot?>(null)

    fun lastUndo(): ReorgUndoLog? = lastUndoRef.get()
    fun lastSnapshot(): StorageSnapshot? = lastSnapshotRef.get()

    /**
     * Hang rao bao ve cung: tuyet doi khong tu gom vao rac hay tu doi vi tri.
     */
    fun isProtectedPath(path: String): Boolean {
        val low = path.lowercase(Locale.ROOT)
        if (low.contains("/localfm/models")) return true
        if (low.contains("/localfm/libs")) return true
        if (low.endsWith("/.nomedia")) return true
        if (low.contains("/.git/") || low.endsWith("/.git")) return true
        if (low.contains("/android/data/") && low.contains("/files")) return true
        if (low.contains("/android/obb")) return true
        return false
    }

    fun classifyExt(ext: String): AnalyzerCategory {
        val e = ext.lowercase(Locale.ROOT)
        return when {
            e in MediaCategory.VIDEOS.exts -> AnalyzerCategory.VIDEOS
            e in MediaCategory.IMAGES.exts -> AnalyzerCategory.IMAGES
            e in MediaCategory.AUDIO.exts -> AnalyzerCategory.AUDIO
            e in MediaCategory.DOCS.exts || e in codeExts -> AnalyzerCategory.DOCS_CODE
            e in MediaCategory.APKS.exts || e in archiveExts -> AnalyzerCategory.APK_ARCHIVE
            else -> AnalyzerCategory.OTHER
        }
    }

    fun buildSnapshotFromCurrentData(
        context: Context,
        rootDir: File,
        deepIncluded: Boolean,
        termuxIncluded: Boolean,
        localComplete: Boolean = RamFileIndex.lastScanReport()?.complete == true
    ): StorageSnapshot {
        val t0 = System.currentTimeMillis()
        RamFileIndex.ensureLoadedFromDisk(context)
        val entries = RamFileIndex.currentEntries()
        val deepEntries = if (deepIncluded) UnifiedIndexSync.currentDeepEntries() else emptyList()
        val safEntries = if (termuxIncluded) UnifiedIndexSync.currentSafEntries() else emptyList()

        val rootPath = rootDir.path.trimEnd('/')
        val stat = runCatching { StatFs(rootPath) }.getOrNull()
        val totalBytes = stat?.totalBytes ?: 0L
        val freeBytes = stat?.availableBytes ?: 0L
        val usedBytes = (totalBytes - freeBytes).coerceAtLeast(0L)

        val catBytes = LinkedHashMap<AnalyzerCategory, Long>()
        for (c in AnalyzerCategory.values()) catBytes[c] = 0L

        val dirSizes = HashMap<String, Long>(4096)
        val dirFileCounts = HashMap<String, Int>(4096)
        val dirSubCounts = HashMap<String, Int>(4096)
        val dirChildDirs = HashMap<String, ArrayList<String>>(2048)
        val dirDirectFiles = HashMap<String, ArrayList<RamIndexEntry>>(2048)
        val dirHasAnyChild = HashSet<String>(4096)
        val allDirs = ArrayList<RamIndexEntry>(2048)

        dirSizes[rootPath] = 0L
        dirFileCounts[rootPath] = 0
        dirSubCounts[rootPath] = 0

        var scannedLocalBytes = 0L
        var fileCount = 0
        var dirCount = 0

        val largeFiles = ArrayList<RamIndexEntry>(256)
        val zeroFiles = ArrayList<JunkItem>()
        val tempFiles = ArrayList<JunkItem>()
        val logFiles = ArrayList<JunkItem>()
        val thumbDirs = ArrayList<JunkItem>()
        val apkCandidates = ArrayList<RamIndexEntry>()
        val oldDownloadFiles = ArrayList<JunkItem>()
        val dlPrefix = "$rootPath/Download/"
        val ninetyDaysAgo = System.currentTimeMillis() - 90L * 24L * 3600L * 1000L

        for (e in entries) {
            dirHasAnyChild.add(e.parent)
            if (e.isDir) {
                dirCount++
                allDirs.add(e)
                dirChildDirs.getOrPut(e.parent) { ArrayList() }.add(e.path)
                dirSubCounts[e.parent] = (dirSubCounts[e.parent] ?: 0) + 1
                dirSizes.putIfAbsent(e.path, 0L)
                dirFileCounts.putIfAbsent(e.path, 0)
                dirSubCounts.putIfAbsent(e.path, 0)
            } else {
                fileCount++
                scannedLocalBytes += e.size
                val cat = classifyExt(e.ext)
                catBytes[cat] = (catBytes[cat] ?: 0L) + e.size
                dirDirectFiles.getOrPut(e.parent) { ArrayList() }.add(e)

                // Cong don len cac thu muc cha cho toi rootPath
                var p = e.parent
                var guard = 0
                while (p.length >= rootPath.length && guard < 32) {
                    dirSizes[p] = (dirSizes[p] ?: 0L) + e.size
                    dirFileCounts[p] = (dirFileCounts[p] ?: 0) + 1
                    if (p == rootPath) break
                    val slash = p.lastIndexOf('/')
                    if (slash <= 0) break
                    p = p.substring(0, slash)
                    guard++
                }

                if (e.size >= 50L * 1024L * 1024L) {
                    largeFiles.add(e)
                }

                if (!isProtectedPath(e.path)) {
                    when {
                        e.size == 0L -> {
                            zeroFiles.add(
                                JunkItem(
                                    id = "zero:${e.path}",
                                    path = e.path,
                                    name = e.name,
                                    size = 0L,
                                    isDir = false,
                                    region = JunkTargetRegion.LOCAL,
                                    detail = e.parent.removePrefix(rootPath).ifEmpty { "/" },
                                    defaultSelected = true
                                )
                            )
                        }
                        e.ext in tempExts -> {
                            tempFiles.add(
                                JunkItem(
                                    id = "tmp:${e.path}",
                                    path = e.path,
                                    name = e.name,
                                    size = e.size,
                                    isDir = false,
                                    region = JunkTargetRegion.LOCAL,
                                    detail = e.parent.removePrefix(rootPath).ifEmpty { "/" },
                                    defaultSelected = true
                                )
                            )
                        }
                        e.ext == "log" -> {
                            logFiles.add(
                                JunkItem(
                                    id = "log:${e.path}",
                                    path = e.path,
                                    name = e.name,
                                    size = e.size,
                                    isDir = false,
                                    region = JunkTargetRegion.LOCAL,
                                    detail = e.parent.removePrefix(rootPath).ifEmpty { "/" },
                                    defaultSelected = true
                                )
                            )
                        }
                        e.ext == "apk" -> apkCandidates.add(e)
                    }
                    if (e.path.startsWith(dlPrefix) && e.lastModified > 0L && e.lastModified < ninetyDaysAgo && e.size >= 1024L * 1024L) {
                        oldDownloadFiles.add(
                            JunkItem(
                                id = "olddl:${e.path}",
                                path = e.path,
                                name = e.name,
                                size = e.size,
                                isDir = false,
                                region = JunkTargetRegion.LOCAL,
                                detail = "Tải về từ ${FileOps.formatTime(e.lastModified)}",
                                defaultSelected = false
                            )
                        )
                    }
                }
            }
        }

        // Thu muc rong & .thumbnails
        val emptyDirs = ArrayList<JunkItem>()
        for (d in allDirs) {
            if (isProtectedPath(d.path)) continue
            if (d.name == ".thumbnails") {
                val sz = dirSizes[d.path] ?: 0L
                if (sz > 0L || (dirFileCounts[d.path] ?: 0) > 0) {
                    thumbDirs.add(
                        JunkItem(
                            id = "thumb:${d.path}",
                            path = d.path,
                            name = ".thumbnails",
                            size = sz,
                            isDir = true,
                            region = JunkTargetRegion.LOCAL,
                            detail = d.parent.removePrefix(rootPath).ifEmpty { "/" } + " (${dirFileCounts[d.path] ?: 0} tệp)",
                            defaultSelected = true
                        )
                    )
                }
                continue
            }
            if (!d.isHidden && !dirHasAnyChild.contains(d.path)) {
                val rel = d.parent.removePrefix(rootPath).ifEmpty { "/" }
                if (!d.path.startsWith("$rootPath/Android")) {
                    emptyDirs.add(
                        JunkItem(
                            id = "empty:${d.path}",
                            path = d.path,
                            name = d.name,
                            size = 0L,
                            isDir = true,
                            region = JunkTargetRegion.LOCAL,
                            detail = "Thư mục rỗng trong $rel",
                            defaultSelected = true
                        )
                    )
                }
            }
        }

        // Doi chieu APK voi PackageManager
        val apkJunk = ArrayList<JunkItem>(apkCandidates.size)
        val pm = context.packageManager
        for (apk in apkCandidates.sortedByDescending { it.size }.take(120)) {
            val statusLabel = classifyApkInstallStatus(pm, apk.path)
            val isAlreadyInstalled = statusLabel.startsWith("Đã cài")
            apkJunk.add(
                JunkItem(
                    id = "apk:${apk.path}",
                    path = apk.path,
                    name = apk.name,
                    size = apk.size,
                    isDir = false,
                    region = JunkTargetRegion.LOCAL,
                    detail = "$statusLabel • ${apk.parent.removePrefix(rootPath).ifEmpty { "/" }}",
                    defaultSelected = isAlreadyInstalled
                )
            )
        }

        // Vung sau (Android/data + Android/obb) & cache app
        var deepBytes = 0L
        val deepCacheSizes = HashMap<String, Long>()
        val deepCacheCounts = HashMap<String, Int>()
        val dataPrefix = "${DeepBridgeProto.DEEP_DATA}/"
        for (de in deepEntries) {
            if (!de.isDir) {
                deepBytes += de.size
                if (de.path.startsWith(dataPrefix)) {
                    val rest = de.path.removePrefix(dataPrefix)
                    val parts = rest.split('/')
                    if (parts.size >= 3 && (parts[1] == "cache" || parts[1] == "code_cache")) {
                        val cacheRoot = "$dataPrefix${parts[0]}/${parts[1]}"
                        deepCacheSizes[cacheRoot] = (deepCacheSizes[cacheRoot] ?: 0L) + de.size
                        deepCacheCounts[cacheRoot] = (deepCacheCounts[cacheRoot] ?: 0) + 1
                    }
                }
            }
        }
        catBytes[AnalyzerCategory.DEEP_DATA] = deepBytes

        val deepCacheJunk = deepCacheSizes.entries
            .filter { it.value >= 256L * 1024L }
            .sortedByDescending { it.value }
            .map { (cachePath, sz) ->
                val pkg = cachePath.removePrefix(dataPrefix).substringBefore('/')
                val sub = cachePath.substringAfterLast('/')
                val appLabel = runCatching {
                    val ai = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(ai)?.toString() ?: pkg
                }.getOrDefault(pkg)
                JunkItem(
                    id = "dcache:$cachePath",
                    path = cachePath,
                    name = "$appLabel ($sub)",
                    size = sz,
                    isDir = true,
                    region = JunkTargetRegion.DEEP,
                    detail = "$pkg • ${deepCacheCounts[cachePath] ?: 0} tệp",
                    defaultSelected = false
                )
            }

        // Termux ~/
        var termuxBytes = 0L
        for (se in safEntries) {
            if (!se.isDir) termuxBytes += se.size
        }
        catBytes[AnalyzerCategory.TERMUX] = termuxBytes

        // He thong / khong quyen doc = Used - (Local + Deep)
        // (Termux nam o phan vung /data/data cung chung StatFs /data voi /storage/emulated/0)
        val knownSum = scannedLocalBytes + deepBytes + termuxBytes
        catBytes[AnalyzerCategory.SYSTEM] = (usedBytes - knownSum).coerceAtLeast(0L)

        // Xay dirStats cho drill-down
        val dirStats = HashMap<String, DirNodeStat>(dirSizes.size)
        for ((path, sz) in dirSizes) {
            val childDirs = (dirChildDirs[path] ?: emptyList())
                .sortedByDescending { dirSizes[it] ?: 0L }
            val files = (dirDirectFiles[path] ?: emptyList())
                .sortedByDescending { it.size }
            val name = if (path == rootPath) "Bộ nhớ chính" else path.substringAfterLast('/')
            dirStats[path] = DirNodeStat(
                path = path,
                name = name,
                totalBytes = sz,
                fileCount = dirFileCounts[path] ?: 0,
                subDirCount = dirSubCounts[path] ?: 0,
                childDirPaths = childDirs,
                directFiles = files
            )
        }

        val junkGroups = ArrayList<JunkGroup>()
        if (thumbDirs.isNotEmpty()) {
            junkGroups.add(JunkGroup("thumbs", "Đệm ảnh thu nhỏ (.thumbnails)", "Hệ thống tự dựng lại khi cần, xóa rất an toàn", JunkRisk.SAFE, thumbDirs.sortedByDescending { it.size }))
        }
        if (tempFiles.isNotEmpty()) {
            junkGroups.add(JunkGroup("temp", "Tệp tải dở & tạm (.tmp/.part/.bak)", "Rác phát sinh khi tải đứt quãng", JunkRisk.SAFE, tempFiles.sortedByDescending { it.size }))
        }
        if (apkJunk.isNotEmpty()) {
            junkGroups.add(JunkGroup("apks", "Gói cài đặt APK", "Đối chiếu trực tiếp với app đã cài trên máy", JunkRisk.SAFE, apkJunk))
        }
        if (logFiles.isNotEmpty()) {
            junkGroups.add(JunkGroup("logs", "Tệp nhật ký (.log)", "Nhật ký chạy ứng dụng cũ", JunkRisk.SAFE, logFiles.sortedByDescending { it.size }))
        }
        if (zeroFiles.isNotEmpty()) {
            junkGroups.add(JunkGroup("zero", "Tệp rỗng 0 byte", "Tệp không có nội dung", JunkRisk.SAFE, zeroFiles.take(300)))
        }
        if (emptyDirs.isNotEmpty()) {
            junkGroups.add(JunkGroup("emptydir", "Thư mục rỗng", "Không chứa tệp hay thư mục con (đã chừa thư mục ẩn)", JunkRisk.SAFE, emptyDirs.take(300)))
        }
        if (deepCacheJunk.isNotEmpty()) {
            junkGroups.add(JunkGroup("deepcache", "Đệm ứng dụng Android/data/*/cache", "Đọc qua Vùng sâu (uid=2000) — tuyệt đối không chạm files/", JunkRisk.REVIEW, deepCacheJunk))
        }
        if (oldDownloadFiles.isNotEmpty()) {
            junkGroups.add(JunkGroup("olddl", "Tải xuống cũ trên 90 ngày (>1MB)", "Kiểm tra lại trước khi tích xóa", JunkRisk.REVIEW, oldDownloadFiles.sortedByDescending { it.size }.take(150)))
        }

        largeFiles.sortByDescending { it.size }

        val snap = StorageSnapshot(
            totalBytes = totalBytes,
            freeBytes = freeBytes,
            usedBytes = usedBytes,
            scannedLocalBytes = scannedLocalBytes,
            localComplete = localComplete,
            deepBytes = deepBytes,
            deepIncluded = deepIncluded,
            termuxBytes = termuxBytes,
            termuxIncluded = termuxIncluded,
            totalLocalFiles = fileCount,
            totalLocalDirs = dirCount,
            categoryBytes = catBytes,
            dirStats = dirStats,
            largeFiles = largeFiles,
            junkGroups = junkGroups,
            generatedAtMs = System.currentTimeMillis(),
            scanMs = System.currentTimeMillis() - t0
        )
        lastSnapshotRef.set(snap)
        return snap
    }

    @Suppress("DEPRECATION")
    private fun classifyApkInstallStatus(pm: android.content.pm.PackageManager, apkPath: String): String {
        val arch = runCatching { pm.getPackageArchiveInfo(apkPath, 0) }.getOrNull() ?: return "APK không đọc được"
        val pkg = arch.packageName ?: return "APK chưa cài"
        val apkVer = if (Build.VERSION.SDK_INT >= 28) arch.longVersionCode else arch.versionCode.toLong()
        val installed = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() ?: return "Chưa cài ($pkg)"
        val instVer = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        return when {
            instVer > apkVer -> "Đã cài bản mới hơn (v$instVer > v$apkVer)"
            instVer == apkVer -> "Đã cài trùng bản (v$apkVer)"
            else -> "Bản cũ hơn trên máy (chưa nâng cấp)"
        }
    }

    /**
     * San trung lap 3 tang chinh xac 100% tung bit:
     * Tang 1: Cung dung luong -> Tang 2: Van tay 3 diem (64KB dau/giua/cuoi) 8 luong -> Tang 3: SHA-256 toan tep.
     */
    private fun matchesDuplicateIndexEntry(entry: RamIndexEntry): Boolean {
        val file = File(entry.path)
        return file.isFile &&
            file.canRead() &&
            file.length() == entry.size &&
            file.lastModified() == entry.lastModified
    }

    fun scanDuplicatesAsync(
        entries: List<RamIndexEntry>,
        minSizeBytes: Long = 1024L,
        onProgress: (String) -> Unit,
        onDone: (DuplicateScanResult) -> Unit
    ) {
        Thread({
            val t0 = System.currentTimeMillis()
            val failedFiles = AtomicInteger(0)
            val firstFailure = AtomicReference<String?>(null)
            var groups: List<DuplicateGroup> = emptyList()
            var candidateCount = 0

            fun markFailure(entry: RamIndexEntry, reason: String) {
                failedFiles.incrementAndGet()
                firstFailure.compareAndSet(
                    null,
                    "${entry.path}: $reason"
                )
            }

            fun result(complete: Boolean): DuplicateScanResult {
                return DuplicateScanResult(
                    groups = groups,
                    complete = complete,
                    candidateFiles = candidateCount,
                    failedFiles = failedFiles.get(),
                    elapsedMs = System.currentTimeMillis() - t0,
                    reason = firstFailure.get()
                )
            }

            try {
                onProgress("Tầng 1/3: Gom tệp cùng kích thước...")
                val bySize = HashMap<Long, ArrayList<RamIndexEntry>>()

                for (entry in entries) {
                    if (entry.isDir || entry.size < minSizeBytes) continue
                    if (isProtectedPath(entry.path)) continue
                    bySize.getOrPut(entry.size) { ArrayList(2) }.add(entry)
                }

                val sizeCandidates = ArrayList<RamIndexEntry>()
                for (group in bySize.values) {
                    if (group.size >= 2) sizeCandidates.addAll(group)
                }

                candidateCount = sizeCandidates.size

                if (sizeCandidates.isEmpty()) {
                    onDone(result(true))
                    return@Thread
                }

                onProgress(
                    "Tầng 2/3: Quét vân tay nhanh " +
                        "(${sizeCandidates.size} ứng viên)..."
                )

                val quickBuckets =
                    ConcurrentHashMap<String, ArrayList<RamIndexEntry>>()
                val qLatch = CountDownLatch(sizeCandidates.size)

                for (entry in sizeCandidates) {
                    hashPool.execute {
                        try {
                            if (!matchesDuplicateIndexEntry(entry)) {
                                markFailure(entry, "Tệp thay đổi hoặc không đọc được")
                            } else {
                                val signature =
                                    computeQuickFingerprint(
                                        File(entry.path),
                                        entry.size
                                    )

                                if (signature == null) {
                                    markFailure(entry, "Không tạo được fingerprint")
                                } else if (!matchesDuplicateIndexEntry(entry)) {
                                    markFailure(entry, "Metadata thay đổi trong lúc hash")
                                } else {
                                    val key = "${entry.size}:$signature"
                                    val bucket = quickBuckets.computeIfAbsent(key) {
                                        ArrayList(2)
                                    }
                                    synchronized(bucket) {
                                        bucket.add(entry)
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            markFailure(
                                entry,
                                t.message ?: t.javaClass.simpleName
                            )
                        } finally {
                            qLatch.countDown()
                        }
                    }
                }

                qLatch.await()

                val fullCandidates = ArrayList<RamIndexEntry>()
                for (bucket in quickBuckets.values) {
                    if (bucket.size >= 2) fullCandidates.addAll(bucket)
                }

                if (fullCandidates.isEmpty()) {
                    onDone(result(failedFiles.get() == 0))
                    return@Thread
                }

                onProgress(
                    "Tầng 3/3: Kiểm chứng SHA-256 toàn tệp " +
                        "(${fullCandidates.size} tệp)..."
                )

                val shaBuckets =
                    ConcurrentHashMap<String, ArrayList<RamIndexEntry>>()
                val fullLatch = CountDownLatch(fullCandidates.size)

                for (entry in fullCandidates) {
                    hashPool.execute {
                        try {
                            if (!matchesDuplicateIndexEntry(entry)) {
                                markFailure(entry, "Tệp thay đổi trước SHA-256")
                            } else {
                                val sha = computeFullSha256(File(entry.path))

                                if (sha == null) {
                                    markFailure(entry, "Không tạo được SHA-256")
                                } else if (!matchesDuplicateIndexEntry(entry)) {
                                    markFailure(entry, "Tệp thay đổi trong lúc SHA-256")
                                } else {
                                    val bucket = shaBuckets.computeIfAbsent(sha) {
                                        ArrayList(2)
                                    }
                                    synchronized(bucket) {
                                        bucket.add(entry)
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            markFailure(
                                entry,
                                t.message ?: t.javaClass.simpleName
                            )
                        } finally {
                            fullLatch.countDown()
                        }
                    }
                }

                fullLatch.await()

                val found = ArrayList<DuplicateGroup>()
                for ((sha, bucket) in shaBuckets) {
                    if (bucket.size >= 2) {
                        val sorted = bucket.sortedBy { it.path }
                        found.add(
                            DuplicateGroup(
                                sha256 = sha,
                                fileSize = sorted.first().size,
                                files = sorted,
                                recommendedKeepIndex =
                                    pickBestOriginalIndex(sorted)
                            )
                        )
                    }
                }

                found.sortByDescending { it.wastedBytes }
                groups = found

                onDone(result(failedFiles.get() == 0))
            } catch (t: Throwable) {
                if (failedFiles.get() == 0) {
                    failedFiles.incrementAndGet()
                }
                firstFailure.compareAndSet(
                    null,
                    t.message ?: t.javaClass.simpleName
                )
                onDone(result(false))
            }
        }, "lfm-dup-master").start()
    }

    fun validateDuplicateDeletionAsync(
        groups: List<DuplicateGroup>,
        selectedPaths: Set<String>,
        onDone: (Result<List<String>>) -> Unit
    ) {
        Thread({
            val validation: Result<List<String>> = runCatching {
                val selected = selectedPaths.toSet()
                if (selected.isEmpty()) {
                    throw IllegalStateException("Chưa chọn tệp cần xóa")
                }

                val covered = HashSet<String>()
                val affected = groups.filter { group ->
                    group.files.any { it.path in selected }
                }

                for (group in affected) {
                    val selectedInGroup =
                        group.files.count { it.path in selected }

                    if (selectedInGroup >= group.files.size) {
                        throw IllegalStateException(
                            "Nhóm ${group.sha256.take(12)} không còn bản giữ lại"
                        )
                    }

                    for (entry in group.files) {
                        if (entry.path in selected) covered.add(entry.path)

                        if (isProtectedPath(entry.path) ||
                            entry.size != group.fileSize ||
                            !matchesDuplicateIndexEntry(entry)
                        ) {
                            throw IllegalStateException(
                                "Tệp đã thay đổi hoặc không còn hợp lệ: ${entry.path}"
                            )
                        }

                        val currentSha = computeFullSha256(File(entry.path))
                        if (currentSha != group.sha256 ||
                            !matchesDuplicateIndexEntry(entry)
                        ) {
                            throw IllegalStateException(
                                "SHA-256/metadata không còn khớp: ${entry.path}"
                            )
                        }
                    }
                }

                if (covered != selected) {
                    throw IllegalStateException(
                        "Danh sách xóa không còn thuộc kết quả scan hiện tại"
                    )
                }

                selected.toList()
            }

            onDone(validation)
        }, "lfm-dup-delete-check").start()
    }

    private fun computeQuickFingerprint(file: File, size: Long): String? = runCatching {
        if (!file.isFile || !file.canRead()) return null
        val md = MessageDigest.getInstance("SHA-256")
        val chunk = 64 * 1024
        val buf = ByteArray(chunk)
        RandomAccessFile(file, "r").use { raf ->
            if (size <= chunk * 3L) {
                var n = raf.read(buf)
                while (n > 0) {
                    md.update(buf, 0, n)
                    n = raf.read(buf)
                }
            } else {
                // Dau
                val n1 = raf.read(buf, 0, chunk)
                if (n1 > 0) md.update(buf, 0, n1)
                // Giua
                raf.seek((size / 2L) - (chunk / 2L))
                val n2 = raf.read(buf, 0, chunk)
                if (n2 > 0) md.update(buf, 0, n2)
                // Cuoi
                raf.seek(size - chunk)
                val n3 = raf.read(buf, 0, chunk)
                if (n3 > 0) md.update(buf, 0, n3)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun computeFullSha256(file: File): String? = runCatching {
        if (!file.isFile || !file.canRead()) return null
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        FileInputStream(file).use { fis ->
            var n = fis.read(buf)
            while (n > 0) {
                md.update(buf, 0, n)
                n = fis.read(buf)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun pickBestOriginalIndex(files: List<RamIndexEntry>): Int {
        var bestIdx = 0
        var bestScore = Int.MIN_VALUE
        for (i in files.indices) {
            val f = files[i]
            val lowPath = f.path.lowercase(Locale.ROOT)
            val lowName = f.name.lowercase(Locale.ROOT)
            var score = 0
            if (lowPath.contains("/dcim/") || lowPath.contains("/documents/") || lowPath.contains("/pictures/") || lowPath.contains("/movies/")) score += 40
            if (lowPath.contains("/download/")) score -= 20
            if (lowPath.contains("whatsapp") || lowPath.contains("telegram") || lowPath.contains("zalo") || lowPath.contains("cache")) score -= 25
            if (Regex("""\(\d+\)\.[^.]+$""").containsMatchIn(lowName) || lowName.contains("copy") || lowName.contains("sao chép")) score -= 35
            score -= (f.path.length / 20)
            // Uu tien ngay sua cu hon (ban goc)
            if (score > bestScore || (score == bestScore && f.lastModified < files[bestIdx].lastModified)) {
                bestScore = score
                bestIdx = i
            }
        }
        return bestIdx
    }

    // -----------------------------------------------------------------
    // SMART REORG (DRY-RUN PREVIEW + EXECUTE + 1-TAP UNDO)
    // -----------------------------------------------------------------

    private fun reorgInventoryFingerprint(dir: File): String {
        val children = dir.listFiles()
            ?: throw IllegalStateException("Không đọc được inventory thư mục")

        val digest = MessageDigest.getInstance("SHA-256")
        for (child in children.sortedBy {
            it.name.lowercase(Locale.ROOT)
        }) {
            val kind = when {
                child.isFile -> "F"
                child.isDirectory -> "D"
                else -> "O"
            }
            val canonical = runCatching {
                child.canonicalPath
            }.getOrDefault(child.absolutePath)

            val row = "$canonical\u0000${child.name}\u0000$kind" +
                "\u0000${child.length()}\u0000${child.lastModified()}\n"

            digest.update(row.toByteArray(Charsets.UTF_8))
        }

        return digest.digest().joinToString("") {
            "%02x".format(it)
        }
    }

    fun buildReorgPlan(targetDir: File, mode: ReorgMode): ReorgPlan {
        val root = targetDir.canonicalFile
        if (!root.isDirectory) {
            throw IllegalStateException(
                "Thư mục preview không tồn tại hoặc không đọc được: $root"
            )
        }

        val inventory = reorgInventoryFingerprint(root)
        val children = root.listFiles()
            ?: throw IllegalStateException("Không đọc được thư mục nguồn")

        val moves = ArrayList<ReorgMoveEntry>()
        val reservedTargets = HashSet<String>()
        val summaryMap = LinkedHashMap<String, Pair<Int, Long>>()
        var skipped = 0
        val ymFmt = SimpleDateFormat("yyyy-MM", Locale.ROOT)

        for (file in children.filter { it.isFile }.sortedBy {
            it.name.lowercase(Locale.ROOT)
        }) {
            if (file.name.startsWith(".") || isProtectedPath(file.path)) {
                skipped++
                continue
            }

            val bucket = when (mode) {
                ReorgMode.BY_TYPE -> reorgBucketForFile(file)
                ReorgMode.BY_MONTH ->
                    ymFmt.format(Date(file.lastModified().coerceAtLeast(0L)))
            }

            val destFolder = File(root, bucket)
            val destFile = pickUniqueDestFile(
                destFolder,
                file.name,
                reservedTargets
            )

            reservedTargets.add(destFile.path)

            val size = file.length()
            moves.add(
                ReorgMoveEntry(
                    source = file,
                    targetDirName = bucket,
                    targetFile = destFile,
                    size = size,
                    lastModified = file.lastModified()
                )
            )

            val current = summaryMap[bucket] ?: (0 to 0L)
            summaryMap[bucket] =
                (current.first + 1) to (current.second + size)
        }

        val summary = summaryMap.entries
            .sortedByDescending { it.value.second }
            .map { it.key to it.value }

        return ReorgPlan(
            rootDir = root,
            mode = mode,
            moves = moves,
            skippedProtected = skipped,
            folderSummary = summary,
            inventoryFingerprint = inventory
        )
    }

    private fun reorgPlanStaleReason(plan: ReorgPlan): String? {
        val root = try {
            plan.rootDir.canonicalFile
        } catch (t: Throwable) {
            return "Preview không hợp lệ: không xác định được thư mục nguồn"
        }

        if (!root.isDirectory) {
            return "Preview đã cũ: thư mục nguồn không còn truy cập được"
        }

        val currentInventory = try {
            reorgInventoryFingerprint(root)
        } catch (t: Throwable) {
            return "Preview đã cũ: không đọc được inventory hiện tại"
        }

        if (currentInventory != plan.inventoryFingerprint) {
            return "Preview đã cũ: nội dung thư mục nguồn đã thay đổi"
        }

        for (move in plan.moves) {
            val source = try {
                move.source.canonicalFile
            } catch (t: Throwable) {
                return "Preview đã cũ: không xác minh được tệp nguồn"
            }

            if (source.parentFile != root ||
                !move.source.isFile ||
                move.source.length() != move.size ||
                move.source.lastModified() != move.lastModified
            ) {
                return "Preview đã cũ: nguồn thay đổi ${move.source.name}"
            }

            val expectedParent = File(
                root,
                move.targetDirName
            ).canonicalFile

            val actualParent = move.targetFile.parentFile?.canonicalFile
                ?: return "Preview không hợp lệ: thiếu thư mục đích"

            if (actualParent != expectedParent ||
                move.targetFile.exists()
            ) {
                return "Preview đã cũ: đích thay đổi ${move.targetFile.name}"
            }
        }

        return null
    }

    private fun reorgBucketForFile(file: File): String {
        val ext = file.extension.lowercase(Locale.ROOT)
        return when {
            ext in MediaCategory.IMAGES.exts -> "Ảnh"
            ext in MediaCategory.VIDEOS.exts -> "Video"
            ext in MediaCategory.AUDIO.exts -> "Âm thanh"
            ext in MediaCategory.APKS.exts -> "APK"
            ext in archiveExts -> "Nén"
            ext in codeExts -> "Code"
            ext in MediaCategory.DOCS.exts -> "Tài liệu"
            else -> "Khác"
        }
    }

    private fun pickUniqueDestFile(destDir: File, rawName: String, reserved: Set<String>): File {
        var candidate = File(destDir, rawName)
        if (!candidate.exists() && candidate.path !in reserved) return candidate
        val dot = rawName.lastIndexOf('.')
        val stem = if (dot > 0) rawName.substring(0, dot) else rawName
        val ext = if (dot > 0) rawName.substring(dot) else ""
        var idx = 1
        while (idx < 9999) {
            candidate = File(destDir, "$stem ($idx)$ext")
            if (!candidate.exists() && candidate.path !in reserved) return candidate
            idx++
        }
        return File(destDir, "${stem}_${System.currentTimeMillis()}$ext")
    }

    fun executeReorgPlanAsync(
        plan: ReorgPlan,
        onDone: (ReorgExecResult) -> Unit
    ) {
        Thread({
            var ok = 0
            var fail = 0
            var firstErr = ""
            val movedEntries = ArrayList<ReorgUndoEntry>(plan.moves.size)
            val createdDirs = ArrayList<File>()

            val staleReason = reorgPlanStaleReason(plan)
            if (staleReason != null) {
                onDone(
                    ReorgExecResult(
                        ok = 0,
                        fail = 1,
                        firstErr = staleReason,
                        undoAvailable = lastUndoRef.get() != null
                    )
                )
                return@Thread
            }

            for (move in plan.moves) {
                try {
                    if (!move.source.isFile ||
                        move.source.length() != move.size ||
                        move.source.lastModified() != move.lastModified
                    ) {
                        throw IllegalStateException(
                            "Nguồn thay đổi trước khi di chuyển: ${move.source.name}"
                        )
                    }

                    val sourceSha256 = computeFullSha256(move.source)
                        ?: throw IllegalStateException(
                            "Không xác minh được SHA-256 nguồn: ${move.source.name}"
                        )

                    if (!move.source.isFile ||
                        move.source.length() != move.size ||
                        move.source.lastModified() != move.lastModified
                    ) {
                        throw IllegalStateException(
                            "Nguồn thay đổi trong lúc xác minh SHA-256: ${move.source.name}"
                        )
                    }

                    if (move.targetFile.exists()) {
                        throw IllegalStateException(
                            "Đích đã tồn tại: ${move.targetFile.name}"
                        )
                    }

                    val parent = move.targetFile.parentFile
                        ?: throw IllegalStateException("Thiếu thư mục đích")

                    if (parent.exists() && !parent.isDirectory) {
                        throw IllegalStateException(
                            "Đường dẫn đích không phải thư mục: $parent"
                        )
                    }

                    if (!parent.exists()) {
                        if (!parent.mkdirs()) {
                            throw IllegalStateException(
                                "Không tạo được thư mục: $parent"
                            )
                        }
                        createdDirs.add(parent)
                    }

                    if (!move.source.renameTo(move.targetFile)) {
                        copyAndDeleteSafe(move.source, move.targetFile)
                    }

                    if (move.targetFile.exists() && !move.source.exists()) {
                        movedEntries.add(
                            ReorgUndoEntry(
                                originalSource = move.source,
                                movedDestination = move.targetFile,
                                size = move.size,
                                lastModified = move.targetFile.lastModified(),
                                sha256 = sourceSha256
                            )
                        )
                    }

                    val movedSha256 = if (move.targetFile.isFile) {
                        computeFullSha256(move.targetFile)
                    } else {
                        null
                    }

                    if (!move.targetFile.isFile ||
                        move.targetFile.length() != move.size ||
                        move.source.exists() ||
                        movedSha256 != sourceSha256
                    ) {
                        throw IllegalStateException(
                            "Không xác minh được dữ liệu sau khi gom (SHA-256): ${move.source.name}"
                        )
                    }

                    ok++
                } catch (t: Throwable) {
                    fail++
                    if (firstErr.isEmpty()) {
                        firstErr = t.message ?: "Lỗi dời tệp"
                    }
                    break
                }
            }

            if (movedEntries.isNotEmpty()) {
                lastUndoRef.set(
                    ReorgUndoLog(
                        rootDir = plan.rootDir,
                        mode = plan.mode,
                        timestampMs = System.currentTimeMillis(),
                        movedEntries = movedEntries.toList(),
                        createdDirs = createdDirs.toList()
                    )
                )
            }

            onDone(
                ReorgExecResult(
                    ok = ok,
                    fail = fail,
                    firstErr = firstErr,
                    undoAvailable = movedEntries.isNotEmpty()
                )
            )
        }, "lfm-reorg-exec").start()
    }

    fun undoLastReorgAsync(onDone: (ReorgExecResult) -> Unit) {
        val log = lastUndoRef.get()
        if (log == null) {
            onDone(
                ReorgExecResult(
                    0, 0, "Không có lượt gom nào để hoàn tác", false
                )
            )
            return
        }

        Thread({
            var ok = 0
            var fail = 0
            var firstErr = ""
            val remaining = ArrayList<ReorgUndoEntry>()

            for (entry in log.movedEntries.asReversed()) {
                try {
                    val original = entry.originalSource
                    val moved = entry.movedDestination

                    if (!moved.exists()) {
                        if (original.isFile &&
                            original.length() == entry.size &&
                            original.lastModified() == entry.lastModified &&
                            computeFullSha256(original) == entry.sha256
                        ) {
                            ok++
                            continue
                        }

                        throw IllegalStateException(
                            "Không tìm thấy bản đã di chuyển hoặc bản gốc hợp lệ: ${original.name}"
                        )
                    }

                    if (original.exists()) {
                        throw IllegalStateException(
                            "Vị trí cũ đã có dữ liệu: ${original.name}"
                        )
                    }

                    if (!moved.isFile ||
                        moved.length() != entry.size ||
                        moved.lastModified() != entry.lastModified ||
                        computeFullSha256(moved) != entry.sha256
                    ) {
                        throw IllegalStateException(
                            "Tệp đã thay đổi nội dung sau khi gom (SHA-256 không khớp): ${moved.name}"
                        )
                    }

                    val parent = original.parentFile
                        ?: throw IllegalStateException("Thiếu thư mục gốc")

                    if (!parent.exists() && !parent.mkdirs()) {
                        throw IllegalStateException(
                            "Không tạo được thư mục gốc: $parent"
                        )
                    }

                    if (!moved.renameTo(original)) {
                        copyAndDeleteSafe(moved, original)
                    }

                    if (!original.isFile ||
                        original.length() != entry.size ||
                        original.lastModified() != entry.lastModified ||
                        computeFullSha256(original) != entry.sha256
                    ) {
                        throw IllegalStateException(
                            "Không xác minh được SHA-256 sau hoàn tác: ${original.name}"
                        )
                    }

                    ok++
                } catch (t: Throwable) {
                    fail++
                    remaining.add(entry)
                    if (firstErr.isEmpty()) {
                        firstErr = t.message ?: "Lỗi hoàn tác"
                    }
                }
            }

            remaining.reverse()

            for (dir in log.createdDirs) {
                runCatching {
                    if (dir.isDirectory &&
                        dir.listFiles()?.isEmpty() == true
                    ) {
                        dir.delete()
                    }
                }
            }

            val updatedLog = if (remaining.isEmpty()) {
                null
            } else {
                log.copy(movedEntries = remaining.toList())
            }

            lastUndoRef.set(updatedLog)

            onDone(
                ReorgExecResult(
                    ok = ok,
                    fail = fail,
                    firstErr = firstErr,
                    undoAvailable = updatedLog != null
                )
            )
        }, "lfm-reorg-undo").start()
    }

    private fun copyAndDeleteSafe(src: File, dst: File) {
        if (!src.isFile) {
            throw IllegalStateException("Nguồn không còn là tệp: $src")
        }
        if (dst.exists()) {
            throw IllegalStateException("Từ chối ghi đè đích: $dst")
        }

        val parent = dst.parentFile
            ?: throw IllegalStateException("Đích không có thư mục cha")

        if (!parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Không tạo được thư mục đích: $parent")
        }

        if (!dst.createNewFile()) {
            throw IllegalStateException("Không tạo được tệp đích: $dst")
        }

        val expectedSize = src.length()
        val expectedMtime = src.lastModified()
        val buf = ByteArray(256 * 1024)

        try {
            FileInputStream(src).use { input ->
                FileOutputStream(dst, false).use { output ->
                    var n = input.read(buf)
                    while (n > 0) {
                        output.write(buf, 0, n)
                        n = input.read(buf)
                    }
                    output.fd.sync()
                }
            }

            if (dst.length() != expectedSize ||
                src.length() != expectedSize ||
                src.lastModified() != expectedMtime
            ) {
                throw IllegalStateException(
                    "Nguồn thay đổi hoặc sai kích thước sau khi chép"
                )
            }

            if (!dst.setLastModified(expectedMtime) ||
                dst.lastModified() != expectedMtime
            ) {
                throw IllegalStateException(
                    "Không bảo toàn được thời gian sửa đổi"
                )
            }

            if (!src.delete()) {
                throw IllegalStateException(
                    "Đã chép nhưng không xóa được bản gốc"
                )
            }
        } catch (t: Throwable) {
            runCatching { dst.delete() }
            throw t
        }
    }

}
