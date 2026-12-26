package dev.bosz.localfm

import android.media.MediaScannerConnection
import java.nio.file.LinkOption
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StorageInfo(
    val usedBytes: Long,
    val totalBytes: Long,
    val freeBytes: Long,
    val ratio: Float
)

sealed class StorageReadState {
    data class Ready(val info: StorageInfo) : StorageReadState()
    data class Unavailable(val reason: String) : StorageReadState()
}

enum class MediaZone(val label: String) {
    LOCAL("Máy"),
    TERMUX("Termux"),
    DEEP("Sâu")
}

data class FileItem(
    val file: File,
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val lastModified: Long,
    val zone: MediaZone = MediaZone.LOCAL,
    val uri: Uri? = null,
    val treeUri: Uri? = null,
    val deepPath: String? = null,
    val parentDocumentId: String? = null
)

enum class MediaKind { IMAGE, VIDEO, AUDIO }

enum class SortOrder(val label: String, val shortLabel: String) {
    NEWEST("Mới nhất (ngày sửa)", "Mới nhất"),
    OLDEST("Cũ nhất (ngày sửa)", "Cũ nhất"),
    NAME_ASC("Tên A → Z", "A-Z"),
    NAME_DESC("Tên Z → A", "Z-A"),
    SIZE_DESC("Nặng nhất trước", "Nặng nhất"),
    SIZE_ASC("Nhẹ nhất trước", "Nhẹ nhất")
}

enum class MediaCategory(val label: String, val sub: String, val exts: Set<String>) {
    IMAGES("Ảnh", "JPG, PNG, WEBP, GIF", setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")),
    VIDEOS("Video", "MP4, MKV, WEBM, MOV", setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "ts")),
    AUDIO("Âm thanh", "MP3, FLAC, WAV, M4A", setOf("mp3", "flac", "wav", "ogg", "m4a", "aac", "opus", "amr")),
    DOCS("Tài liệu", "PDF, TXT, MD, DOC", setOf("pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "json", "xml", "log")),
    APKS("APK", "APK, APKS, XAPK", setOf("apk", "apks", "xapk"))
}

object FileOps {

    val rootStorage: File
        get() = Environment.getExternalStorageDirectory()

    val downloadDir: File
        get() = File(rootStorage, "Download")

    fun isSymlink(file: File): Boolean = try {
        Files.isSymbolicLink(file.toPath())
    } catch (_: Exception) {
        false
    }

    fun existsNoFollow(file: File): Boolean = try {
        Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    } catch (_: Exception) {
        file.exists()
    }

    fun isDirectoryNoFollow(file: File): Boolean = !isSymlink(file) && file.isDirectory

    fun scanMediaPaths(context: Context?, paths: Collection<String>) {
        val appCtx = context?.applicationContext ?: return
        val unique = paths.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(128)
            .toList()
        if (unique.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(appCtx, unique.toTypedArray(), null, null)
        } catch (_: Exception) {
        }
    }

    fun mediaKindOf(file: File): MediaKind? {
        if (file.isDirectory) return null
        val ext = file.extension.lowercase(Locale.ROOT)
        return when (ext) {
            in MediaCategory.IMAGES.exts -> MediaKind.IMAGE
            in MediaCategory.VIDEOS.exts -> MediaKind.VIDEO
            in MediaCategory.AUDIO.exts -> MediaKind.AUDIO
            else -> null
        }
    }

    fun sortItems(items: List<FileItem>, sortOrder: SortOrder, foldersFirst: Boolean = true): List<FileItem> {
        val cmp: Comparator<FileItem> = when (sortOrder) {
            SortOrder.NEWEST -> compareByDescending<FileItem> { it.lastModified }
                .thenBy { it.name.lowercase(Locale.ROOT) }
            SortOrder.OLDEST -> compareBy<FileItem> { it.lastModified }
                .thenBy { it.name.lowercase(Locale.ROOT) }
            SortOrder.NAME_ASC -> compareBy { it.name.lowercase(Locale.ROOT) }
            SortOrder.NAME_DESC -> compareByDescending { it.name.lowercase(Locale.ROOT) }
            SortOrder.SIZE_DESC -> compareByDescending<FileItem> { it.size }
                .thenBy { it.name.lowercase(Locale.ROOT) }
            SortOrder.SIZE_ASC -> compareBy<FileItem> { it.size }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        }
        return if (foldersFirst) {
            items.sortedWith(compareBy<FileItem> { !it.isDir }.then(cmp))
        } else {
            items.sortedWith(cmp)
        }
    }

    private val deepMtimeCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()
    private const val DEEP_MTIME_TTL_MS = 30_000L
    private val dirListCache = java.util.concurrent.ConcurrentHashMap<String, Pair<List<FileItem>, Long>>()
    private const val DIR_LIST_TTL_MS = 20_000L

    fun invalidateMtimeCache() {
        deepMtimeCache.clear()
        dirListCache.clear()
    }

    fun getCachedDir(path: String, showHidden: Boolean, sortOrder: SortOrder): List<FileItem>? {
        val key = "$path|$showHidden|${sortOrder.name}"
        val pair = dirListCache[key] ?: return null
        if (System.currentTimeMillis() - pair.second > DIR_LIST_TTL_MS) {
            dirListCache.remove(key)
            return null
        }
        return pair.first
    }

    private fun putCachedDir(path: String, showHidden: Boolean, sortOrder: SortOrder, list: List<FileItem>) {
        if (dirListCache.size >= 32) dirListCache.clear()
        dirListCache["$path|$showHidden|${sortOrder.name}"] = list to System.currentTimeMillis()
    }

    /**
     * Tinh thoi gian sua doi thuc cua 1 thu muc bang moc moi nhat trong tat ca tep/thu muc con sau ben trong.
     * Uu tien an thang RamFileIndex khi dang tuoi (< 5 phut) de mo thu muc tuc thi < 5ms.
     */
    fun computeDeepMtime(
        dir: File,
        showHidden: Boolean,
        deadlineMs: Long,
        ramDirMax: Map<String, Long>? = null
    ): Long {
        val own = dir.lastModified()
        val key = "${dir.path}|$showHidden"
        val now = System.currentTimeMillis()
        deepMtimeCache[key]?.let { (cachedMtime, ts) ->
            if (now - ts <= DEEP_MTIME_TTL_MS) return maxOf(own, cachedMtime)
        }
        val ramVal = ramDirMax?.get(dir.path)
        if (ramVal != null && RamFileIndex.count() > 0 && (now - RamFileIndex.lastBuildTime()) < 300_000L) {
            val fastBest = maxOf(own, ramVal)
            deepMtimeCache[key] = fastBest to now
            return fastBest
        }
        var best = maxOf(own, ramVal ?: 0L)
        val stack = ArrayDeque<Pair<File, Int>>()
        stack.add(dir to 0)
        var visited = 0
        while (stack.isNotEmpty() && visited < 2500 && System.currentTimeMillis() < deadlineMs) {
            val (cur, depth) = stack.removeFirst()
            val kids = cur.listFiles() ?: continue
            for (k in kids) {
                visited++
                val kn = k.name
                if (!showHidden && kn.startsWith(".")) continue
                if (isSymlink(k)) continue
                val km = k.lastModified()
                if (km > best) best = km
                if (isDirectoryNoFollow(k) && depth < 6 && visited < 2500) {
                    if (!showHidden && (kn == "node_modules" || kn == ".gradle" || kn == ".git")) continue
                    stack.addLast(k to (depth + 1))
                }
            }
        }
        deepMtimeCache[key] = best to now
        return best
    }

    private fun buildRamDirMaxMap(parentPath: String, showHidden: Boolean): Map<String, Long> {
        val entries = RamFileIndex.currentEntries()
        if (entries.isEmpty()) return emptyMap()
        val prefix = parentPath.trimEnd('/') + "/"
        val out = HashMap<String, Long>(64)
        for (e in entries) {
            if (!showHidden && e.isHidden) continue
            if (!e.path.startsWith(prefix)) continue
            val rel = e.path.substring(prefix.length)
            val slash = rel.indexOf('/')
            if (slash > 0) {
                val topDir = prefix + rel.substring(0, slash)
                val prev = out[topDir]
                if (prev == null || e.lastModified > prev) out[topDir] = e.lastModified
            }
        }
        return out
    }

    fun listDir(dir: File, showHidden: Boolean = false, sortOrder: SortOrder = SortOrder.NEWEST): Result<List<FileItem>> = runCatching {
        if (!dir.exists()) error("Thư mục không tồn tại: ${dir.path}")
        if (!dir.isDirectory) error("Không phải thư mục: ${dir.path}")
        val raw = dir.listFiles() ?: error("Không có quyền đọc: ${dir.path}")
        val needDeepMtime = (sortOrder == SortOrder.NEWEST || sortOrder == SortOrder.OLDEST)
        val ramDirMax = if (needDeepMtime) buildRamDirMaxMap(dir.path, showHidden) else null
        val deadline = System.currentTimeMillis() + 650L
        raw.asSequence()
            .filter { showHidden || !it.name.startsWith(".") }
            .map { f ->
                val attrs = runCatching {
                    Files.readAttributes(f.toPath(), BasicFileAttributes::class.java)
                }.getOrNull()
                val isDir = attrs?.isDirectory ?: f.isDirectory
                val size = if (isDir) 0L else (attrs?.size() ?: f.length())
                val ownMtime = attrs?.lastModifiedTime()?.toMillis() ?: f.lastModified()
                val mtime = if (isDir && needDeepMtime) {
                    maxOf(ownMtime, computeDeepMtime(f, showHidden, deadline, ramDirMax))
                } else {
                    ownMtime
                }
                FileItem(
                    file = f,
                    name = f.name,
                    path = f.path,
                    isDir = isDir,
                    size = size,
                    lastModified = mtime
                )
            }
            .toList()
            .let { sorted ->
                val out = sortItems(sorted, sortOrder, foldersFirst = true)
                putCachedDir(dir.path, showHidden, sortOrder, out)
                out
            }
    }

    private val blackholeExact = setOf(
        ".git", ".hg", ".svn", "node_modules", ".gradle", ".cache",
        ".thumbnails", ".\$recycle_bin\$", "__pycache__", ".npm", ".cargo", ".rustup"
    )

    private data class HiddenCategorySnapshot(
        val buckets: Map<MediaCategory, List<FileItem>>,
        val progress: MediaScanProgress
    )

    @Volatile
    private var hiddenAllCache: HiddenCategorySnapshot? = null
    private val hiddenScanLock = Any()
    private val prewarmExec = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun isBlackholeDirName(name: String): Boolean {
        val low = name.lowercase(Locale.ROOT)
        return low.startsWith(".trash") || low in blackholeExact
    }

    private fun isBlackholePath(path: String): Boolean {
        val low = path.lowercase(Locale.ROOT)
        return low.contains("/.trash") ||
            low.contains("/.git/") ||
            low.contains("/node_modules/") ||
            low.contains("/.gradle/") ||
            low.contains("/.cache/") ||
            low.contains("/.thumbnails/") ||
            low.contains("/.\$recycle_bin\$/") ||
            low.contains("/android/data/") ||
            low.contains("/android/obb/")
    }

    fun invalidateCategoryCache() {
        hiddenAllCache = null
        dirListCache.clear()
    }

    fun prewarmHiddenCache(context: Context, root: File) {
        if (hiddenAllCache != null) return
        val appCtx = context.applicationContext
        prewarmExec.execute {
            runCatching { ensureHiddenAllCache(appCtx, root) }
        }
    }

    fun matchesCategory(name: String, category: MediaCategory): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext.isNotEmpty() && ext in category.exts
    }

    fun safToCategoryItem(
        entry: SafCachedEntry,
        treeUri: Uri,
        category: MediaCategory
    ): FileItem? {
        if (entry.isDir) return null
        if (!matchesCategory(entry.name, category)) return null
        val path = if (entry.relPath == "~") "~/" + entry.name else entry.relPath + "/" + entry.name
        val uri = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.docId)
        }.getOrNull() ?: return null
        return FileItem(
            file = File(path),
            name = entry.name,
            path = path,
            isDir = entry.isDir,
            size = entry.size,
            lastModified = entry.lastModified,
            zone = MediaZone.TERMUX,
            uri = uri,
            treeUri = treeUri,
            parentDocumentId = entry.parentDocId
        )
    }

    fun deepToCategoryItem(entry: DeepCachedEntry, category: MediaCategory): FileItem? {
        if (entry.isDir) return null
        if (!matchesCategory(entry.name, category)) return null
        return FileItem(
            file = File(entry.path),
            name = entry.name,
            path = entry.path,
            isDir = entry.isDir,
            size = entry.size,
            lastModified = entry.lastModified,
            zone = MediaZone.DEEP,
            uri = DeepBridgeProto.mediaUriForPath(entry.path),
            deepPath = entry.path
        )
    }

    fun mergeCategoryZones(
        context: Context,
        root: File,
        category: MediaCategory,
        sortOrder: SortOrder,
        showHidden: Boolean,
        zone: MediaZone,
        local: List<FileItem>,
        saf: List<SafCachedEntry>,
        deep: List<DeepCachedEntry>,
        termuxTreeUri: Uri?
    ): List<FileItem> {
        val out = ArrayList<FileItem>()
        val seen = HashSet<String>()
        when (zone) {
            MediaZone.LOCAL -> {
                for (item in local) {
                    val key = "local:" + item.path
                    if (seen.add(key)) out.add(item)
                }
            }
            MediaZone.TERMUX -> {
                if (termuxTreeUri != null) {
                    for (entry in saf) {
                        if (!showHidden && (entry.name.startsWith(".") || entry.relPath.contains("/."))) continue
                        safToCategoryItem(entry, termuxTreeUri, category)?.let { item ->
                            val key = "termux:" + item.path
                            if (seen.add(key)) out.add(item)
                        }
                    }
                }
            }
            MediaZone.DEEP -> {
                for (entry in deep) {
                    if (!showHidden && (entry.name.startsWith(".") || entry.path.contains("/."))) continue
                    deepToCategoryItem(entry, category)?.let { item ->
                        val key = "deep:" + item.path
                        if (seen.add(key)) out.add(item)
                    }
                }
            }
        }
        return sortItems(out, sortOrder, foldersFirst = false)
    }

    fun scanCategory(
        context: Context,
        root: File,
        category: MediaCategory,
        sortOrder: SortOrder = SortOrder.NEWEST,
        showHidden: Boolean = false,
        shouldStop: () -> Boolean = { false }
    ): MediaScanResult<FileItem> {
        if (showHidden) {
            val snapshot = ensureHiddenAllCache(context, root, shouldStop)
            val items = sortItems(
                snapshot.buckets[category] ?: emptyList(),
                sortOrder,
                foldersFirst = false
            )
            return MediaScanResult(items, snapshot.progress)
        }

        val fast = runCatching {
            queryMediaStore(context, category, sortOrder)
        }

        return if (fast.isSuccess) {
            mergeFreshDiskFiles(
                root = root,
                category = category,
                base = fast.getOrThrow(),
                sortOrder = sortOrder,
                shouldStop = shouldStop
            )
        } else {
            scanCategoryFallback(
                root = root,
                category = category,
                sortOrder = sortOrder,
                shouldStop = shouldStop
            )
        }
    }

    private fun mergeFreshDiskFiles(
        root: File,
        category: MediaCategory,
        base: List<FileItem>,
        sortOrder: SortOrder,
        shouldStop: () -> Boolean
    ): MediaScanResult<FileItem> {
        val seen = HashSet<String>(base.size + 128)
        val merged = ArrayList<FileItem>(base.size + 64)

        for (item in base) {
            if (seen.add(item.path)) merged.add(item)
        }

        val hotDirs = listOf(
            "Download", "Downloads", "Movies", "DCIM", "Pictures",
            "Music", "Recordings", "Documents", "LocalFM", "Telegram", "Zalo", "TikTok"
        )
        val exts = category.exts
        val stack = ArrayDeque<Pair<File, Int>>()

        for (name in hotDirs) {
            val d = File(root, name)
            if (d.isDirectory && d.canRead()) stack.addLast(d to 0)
        }

        var visitedDirs = 0
        var failedDirs = 0
        var cancelled = false

        while (stack.isNotEmpty()) {
            if (shouldStop()) {
                cancelled = true
                break
            }

            val (dir, depth) = stack.removeLast()
            visitedDirs++

            val children = dir.listFiles()
            if (children == null) {
                failedDirs++
                continue
            }

            for (f in children) {
                if (shouldStop()) {
                    cancelled = true
                    break
                }

                val fn = f.name
                if (fn.startsWith(".")) continue
                if (isSymlink(f)) continue

                if (isDirectoryNoFollow(f)) {
                    if (depth < 3 &&
                        !isBlackholeDirName(fn) &&
                        !isBlackholePath(f.path)
                    ) {
                        stack.addLast(f to (depth + 1))
                    }
                } else if (f.isFile && f.length() > 0L) {
                    val ext = f.extension.lowercase(Locale.ROOT)
                    if (ext in exts && seen.add(f.path)) {
                        merged.add(
                            FileItem(
                                f, fn, f.path, false,
                                f.length(), f.lastModified()
                            )
                        )
                    }
                }
            }

            if (cancelled) break
        }

        val complete = !cancelled && failedDirs == 0
        val reason = when {
            cancelled -> "Đã chuyển khỏi danh mục đang quét"
            failedDirs > 0 -> "Có $failedDirs thư mục bổ sung không đọc được"
            else -> null
        }

        return MediaScanResult(
            sortItems(merged, sortOrder, foldersFirst = false),
            MediaScanProgress(
                visitedDirectories = visitedDirs,
                matchedFiles = merged.size,
                failedDirectories = failedDirs,
                complete = complete,
                reason = reason
            )
        )
    }

    private fun ensureHiddenAllCache(
        context: Context,
        root: File,
        shouldStop: () -> Boolean = { false }
    ): HiddenCategorySnapshot {
        hiddenAllCache?.let { return it }

        synchronized(hiddenScanLock) {
            hiddenAllCache?.let { return it }

            val extToCat = HashMap<String, MediaCategory>(64)
            for (cat in MediaCategory.entries) {
                for (ext in cat.exts) extToCat[ext] = cat
            }

            val buckets = HashMap<MediaCategory, ArrayList<FileItem>>(
                MediaCategory.entries.size
            )
            for (cat in MediaCategory.entries) {
                buckets[cat] = ArrayList(256)
            }

            val seen = HashSet<String>(4096)
            val rootPath = root.path
            var visitedDirs = 0
            var failedDirs = 0
            var matchedFiles = 0
            var mediaStoreComplete = false
            var mediaStoreFailed = false
            var timedOut = false
            var cancelled = false

            // Nguồn 1: MediaStore.Files.
            try {
                val uri = android.provider.MediaStore.Files.getContentUri("external")
                val projection = arrayOf(
                    android.provider.MediaStore.Files.FileColumns.DATA,
                    android.provider.MediaStore.Files.FileColumns.SIZE,
                    android.provider.MediaStore.Files.FileColumns.DATE_MODIFIED
                )
                val selection =
                    "${android.provider.MediaStore.Files.FileColumns.SIZE} > 0"

                val cursor = context.contentResolver.query(
                    uri, projection, selection, null, null
                ) ?: error("MediaStore.Files không trả về dữ liệu")

                cursor.use { c ->
                    val iData = c.getColumnIndex(
                        android.provider.MediaStore.Files.FileColumns.DATA
                    )
                    val iSize = c.getColumnIndex(
                        android.provider.MediaStore.Files.FileColumns.SIZE
                    )
                    val iMod = c.getColumnIndex(
                        android.provider.MediaStore.Files.FileColumns.DATE_MODIFIED
                    )

                    if (iData < 0) {
                        error("MediaStore.Files thiếu cột đường dẫn")
                    }

                    while (c.moveToNext()) {
                        if (shouldStop()) {
                            cancelled = true
                            break
                        }

                        val path = c.getString(iData)
                        if (path.isNullOrEmpty() ||
                            !path.startsWith(rootPath) ||
                            isBlackholePath(path)
                        ) continue

                        val dot = path.lastIndexOf('.')
                        val slash = path.lastIndexOf('/')
                        if (dot <= slash + 1 || dot >= path.length - 1) continue

                        val ext = path.substring(dot + 1).lowercase(Locale.ROOT)
                        val cat = extToCat[ext] ?: continue
                        if (!seen.add(path)) continue

                        val size = if (iSize >= 0) c.getLong(iSize) else 0L
                        val modified =
                            (if (iMod >= 0) c.getLong(iMod) else 0L) * 1000L
                        val name = path.substring(slash + 1)

                        buckets[cat]!!.add(
                            FileItem(
                                File(path), name, path,
                                false, size, modified
                            )
                        )
                        matchedFiles++
                    }
                }

                mediaStoreComplete = !cancelled
            } catch (_: Throwable) {
                mediaStoreFailed = true
            }

            // Nguồn 2: quét bổ sung các tệp ẩn và .nomedia.
            val androidData = File(root, "Android/data").path
            val androidObb = File(root, "Android/obb").path
            val globalDeadline = System.nanoTime() + 1_500_000_000L

            val topChildren = if (cancelled) {
                emptyArray()
            } else {
                root.listFiles()
            }

            if (!cancelled && topChildren == null) {
                failedDirs++
            }

            if (topChildren != null && !cancelled) {
                for (top in topChildren) {
                    if (shouldStop()) {
                        cancelled = true
                        break
                    }
                    if (System.nanoTime() > globalDeadline) {
                        timedOut = true
                        break
                    }
                    if (isSymlink(top)) continue

                    val topName = top.name

                    if (isDirectoryNoFollow(top)) {
                        if (isBlackholeDirName(topName)) continue

                        val branchDeadline = minOf(
                            globalDeadline,
                            System.nanoTime() + 260_000_000L
                        )
                        val stack = ArrayDeque<File>()
                        stack.add(top)

                        while (stack.isNotEmpty()) {
                            if (shouldStop()) {
                                cancelled = true
                                break
                            }
                            if (System.nanoTime() > branchDeadline) {
                                timedOut = true
                                break
                            }

                            val cur = stack.removeLast()
                            val currentPath = cur.path
                            if (currentPath == androidData ||
                                currentPath == androidObb
                            ) continue

                            visitedDirs++
                            val children = cur.listFiles()
                            if (children == null) {
                                failedDirs++
                                continue
                            }

                            for (f in children) {
                                if (shouldStop()) {
                                    cancelled = true
                                    break
                                }
                                if (isSymlink(f)) continue

                                val name = f.name
                                if (isDirectoryNoFollow(f)) {
                                    if (!isBlackholeDirName(name)) {
                                        val path = f.path
                                        if (path != androidData &&
                                            path != androidObb
                                        ) {
                                            stack.add(f)
                                        }
                                    }
                                } else {
                                    val dot = name.lastIndexOf('.')
                                    if (dot <= 0 || dot >= name.length - 1) {
                                        continue
                                    }

                                    val ext = name.substring(dot + 1)
                                        .lowercase(Locale.ROOT)
                                    val cat = extToCat[ext] ?: continue
                                    val path = f.path
                                    if (!seen.add(path)) continue

                                    buckets[cat]!!.add(
                                        FileItem(
                                            f, name, path, false,
                                            f.length(), f.lastModified()
                                        )
                                    )
                                    matchedFiles++
                                }
                            }

                            if (cancelled) break
                        }

                        if (cancelled) break
                        if (timedOut) break
                    } else {
                        val dot = topName.lastIndexOf('.')
                        if (dot > 0 && dot < topName.length - 1) {
                            val ext = topName.substring(dot + 1)
                                .lowercase(Locale.ROOT)
                            val cat = extToCat[ext]
                            val path = top.path

                            if (cat != null && seen.add(path)) {
                                buckets[cat]!!.add(
                                    FileItem(
                                        top, topName, path, false,
                                        top.length(), top.lastModified()
                                    )
                                )
                                matchedFiles++
                            }
                        }
                    }
                }
            }

            val complete =
                mediaStoreComplete &&
                !mediaStoreFailed &&
                !timedOut &&
                !cancelled &&
                failedDirs == 0

            val reason = when {
                cancelled -> "Đã chuyển khỏi danh mục đang quét"
                timedOut -> "Hết thời gian quét bổ sung"
                mediaStoreFailed -> "Không đọc được đầy đủ MediaStore"
                failedDirs > 0 ->
                    "Có $failedDirs thư mục không đọc được"
                !mediaStoreComplete ->
                    "Nguồn MediaStore chưa được đọc hết"
                else -> null
            }

            val snapshot = HiddenCategorySnapshot(
                buckets = buckets,
                progress = MediaScanProgress(
                    visitedDirectories = visitedDirs,
                    matchedFiles = matchedFiles,
                    failedDirectories = failedDirs,
                    complete = complete,
                    reason = reason
                )
            )

            // Không biến dữ liệu dở dang thành cache hoàn chỉnh.
            if (complete) hiddenAllCache = snapshot
            return snapshot
        }
    }

    private fun queryMediaStore(context: Context, category: MediaCategory, sortOrder: SortOrder): List<FileItem> {
        val uri = when (category) {
            MediaCategory.IMAGES -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            MediaCategory.VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            MediaCategory.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            MediaCategory.DOCS, MediaCategory.APKS -> MediaStore.Files.getContentUri("external")
        }
        val projection = arrayOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        val selection = if (category == MediaCategory.DOCS || category == MediaCategory.APKS) {
            val extClause = category.exts.joinToString(" OR ") { "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.$it'" }
            "${MediaStore.MediaColumns.SIZE} > 0 AND ($extClause)"
        } else {
            null
        }
        val sqlSort = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        val out = ArrayList<FileItem>(512)

        val cursor = context.contentResolver.query(
            uri, projection, selection, null, sqlSort
        ) ?: error("MediaStore không trả về dữ liệu")
        cursor.use { c ->
            val idxData = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            val idxName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val idxSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val idxMod = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            if (idxData < 0) {
                error("MediaStore thiếu cột đường dẫn; chuyển sang quét dự phòng")
            }

            while (c.moveToNext()) {
                val path = c.getString(idxData) ?: continue
                if (path.contains("/.") || path.contains("/Android/data/") || path.contains("/Android/obb/")) continue
                val f = File(path)
                if (!f.isFile) continue
                val name = (if (idxName >= 0) c.getString(idxName) else null)?.takeIf { it.isNotEmpty() } ?: f.name
                if (name.startsWith(".")) continue
                val size = if (idxSize >= 0) c.getLong(idxSize) else 0L
                if (size <= 0L && f.length() <= 0L) continue
                val modSec = if (idxMod >= 0) c.getLong(idxMod) else 0L
                out.add(
                    FileItem(
                        file = f,
                        name = name,
                        path = path,
                        isDir = false,
                        size = size,
                        lastModified = modSec * 1000L
                    )
                )
            }
        }
        return sortItems(out, sortOrder, foldersFirst = false)
    }

    private fun scanCategoryFallback(
        root: File,
        category: MediaCategory,
        sortOrder: SortOrder = SortOrder.NEWEST,
        shouldStop: () -> Boolean = { false }
    ): MediaScanResult<FileItem> {
        val found = mutableListOf<FileItem>()
        val queue = ArrayDeque<File>()
        queue.add(root)

        val visitedLimit = 30000
        var visitedEntries = 0
        var visitedDirs = 0
        var failedDirs = 0
        var limitReached = false
        var cancelled = false

        while (queue.isNotEmpty()) {
            if (shouldStop()) {
                cancelled = true
                break
            }
            if (visitedEntries >= visitedLimit) {
                limitReached = true
                break
            }

            val dir = queue.removeFirst()
            visitedDirs++

            val children = dir.listFiles()
            if (children == null) {
                failedDirs++
                continue
            }

            for (f in children) {
                if (shouldStop()) {
                    cancelled = true
                    break
                }
                if (visitedEntries >= visitedLimit) {
                    limitReached = true
                    break
                }

                visitedEntries++

                val name = f.name
                if (name.startsWith(".")) continue
                if (isSymlink(f)) continue

                if (isDirectoryNoFollow(f)) {
                    val parentName = dir.name
                    if (parentName == "Android" &&
                        (name == "data" || name == "obb")
                    ) continue
                    queue.add(f)
                } else {
                    val ext = f.extension.lowercase(Locale.ROOT)
                    if (ext in category.exts) {
                        found.add(
                            FileItem(
                                file = f,
                                name = name,
                                path = f.path,
                                isDir = false,
                                size = f.length(),
                                lastModified = f.lastModified()
                            )
                        )
                    }
                }
            }

            if (cancelled || limitReached) break
        }

        val complete =
            queue.isEmpty() &&
            !cancelled &&
            !limitReached &&
            failedDirs == 0

        val reason = when {
            cancelled -> "Đã chuyển khỏi danh mục đang quét"
            limitReached || queue.isNotEmpty() ->
                "Đạt giới hạn $visitedLimit mục; kết quả chưa đầy đủ"
            failedDirs > 0 ->
                "Có $failedDirs thư mục không đọc được"
            else -> null
        }

        return MediaScanResult(
            sortItems(found, sortOrder, foldersFirst = false),
            MediaScanProgress(
                visitedDirectories = visitedDirs,
                matchedFiles = found.size,
                failedDirectories = failedDirs,
                complete = complete,
                reason = reason
            )
        )
    }

    fun copyItem(src: File, destDir: File): Result<File> = runCatching {
        if (!src.exists()) error("Nguồn không tồn tại")
        if (!destDir.exists() || !destDir.isDirectory) error("Thư mục đích không hợp lệ")
        if (src.isDirectory && isSameOrSubPath(src, destDir)) {
            error("Không thể chép thư mục vào chính nó")
        }
        val target = uniqueTarget(destDir, src.name, src.isDirectory)
        copyRecursive(src, target)
        target
    }

    fun moveItem(src: File, destDir: File): Result<File> = runCatching {
        if (!src.exists()) error("Nguồn không tồn tại")
        if (!destDir.exists() || !destDir.isDirectory) error("Thư mục đích không hợp lệ")
        val srcParent = runCatching { src.canonicalFile.parentFile }.getOrNull()
        val dstCanon = runCatching { destDir.canonicalFile }.getOrNull()
        if (srcParent != null && srcParent == dstCanon) {
            error("Nguồn và đích cùng một thư mục")
        }
        if (src.isDirectory && isSameOrSubPath(src, destDir)) {
            error("Không thể dời thư mục vào chính nó")
        }
        val target = uniqueTarget(destDir, src.name, src.isDirectory)
        if (src.renameTo(target)) {
            target
        } else {
            copyRecursive(src, target)
            if (!existsNoFollow(target)) error("Chép sang đích thất bại")
            if (!deleteLocalSafe(src)) error("Đã chép nhưng xóa nguồn cũ thất bại")
            target
        }
    }

    fun renameItem(src: File, rawName: String): Result<File> = runCatching {
        val name = validateName(rawName)
        if (!existsNoFollow(src)) error("Nguồn không tồn tại")
        val parent = src.parentFile ?: error("Không tìm thấy thư mục cha")
        if (src.name == name) return@runCatching src
        val dst = File(parent, name)
        val caseOnlyChange = src.name.equals(name, ignoreCase = true)
        if (existsNoFollow(dst)) {
            val parentCanon = runCatching { parent.canonicalPath }.getOrElse { parent.path }
            val rootCanon = runCatching { rootStorage.canonicalPath }.getOrElse { rootStorage.path }
            val onSharedStorage = parentCanon == rootCanon || parentCanon.startsWith("$rootCanon/")
            val sameFile = caseOnlyChange && (
                onSharedStorage ||
                runCatching { Files.isSameFile(src.toPath(), dst.toPath()) }.getOrDefault(false)
            )
            if (!sameFile) error("Tên đã tồn tại: $name")
            var tmp = File(parent, ".lfm_ren_${System.nanoTime()}_${src.name}")
            var attempt = 0
            while (existsNoFollow(tmp) && attempt < 50) {
                attempt++
                tmp = File(parent, ".lfm_ren_${System.nanoTime()}_${attempt}_${src.name}")
            }
            if (existsNoFollow(tmp)) error("Không tạo được tên tạm để đổi hoa-thường")
            if (!src.renameTo(tmp)) error("Đổi tên thất bại")
            if (!tmp.renameTo(dst)) {
                tmp.renameTo(src)
                error("Đổi tên thất bại")
            }
            dst
        } else {
            if (!src.renameTo(dst)) error("Đổi tên thất bại")
            dst
        }
    }

    fun deleteItem(target: File): Result<Unit> = runCatching {
        if (!existsNoFollow(target)) error("Mục không còn tồn tại")
        if (isSymlink(target)) {
            if (!Files.deleteIfExists(target.toPath())) error("Không gỡ được liên kết: ${target.name}")
            return@runCatching
        }
        val canon = runCatching { target.canonicalPath }.getOrElse { target.path }
        val rootCanon = runCatching { rootStorage.canonicalPath }.getOrElse { rootStorage.path }
        if (canon == "/" || canon == "/storage" || canon == "/storage/emulated" || canon == rootCanon) {
            error("Bị chặn: không cho xóa thư mục gốc")
        }
        if (!deleteLocalSafe(target)) error("Xóa thất bại (có thể thiếu quyền)")
    }

    fun createFolder(parent: File, rawName: String): Result<File> = runCatching {
        val name = validateName(rawName)
        val dst = File(parent, name)
        if (dst.exists()) error("Đã tồn tại: $name")
        if (!dst.mkdir()) error("Tạo thư mục thất bại")
        dst
    }

    fun computeSha256(file: File): Result<String> = runCatching {
        if (!file.isFile) error("Chỉ tính SHA-256 cho tệp tin")
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    private val timeFormatter: java.time.format.DateTimeFormatter =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    private fun fmtFixed1(value: Double, unit: String): String {
        val scaled = kotlin.math.round(value * 10.0).toLong()
        return "${scaled / 10L}.${kotlin.math.abs(scaled % 10L)} $unit"
    }

    private fun fmtFixed2(value: Double, unit: String): String {
        val scaled = kotlin.math.round(value * 100.0).toLong()
        val frac = kotlin.math.abs(scaled % 100L)
        return if (frac < 10L) "${scaled / 100L}.0$frac $unit" else "${scaled / 100L}.$frac $unit"
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return fmtFixed1(kb, "KB")
        val mb = kb / 1024.0
        if (mb < 1024.0) return fmtFixed1(mb, "MB")
        return fmtFixed2(mb / 1024.0, "GB")
    }

    fun formatGb(bytes: Long): String =
        fmtFixed1(bytes.toDouble() / (1024.0 * 1024.0 * 1024.0), "GB")

    fun formatTime(millis: Long): String {
        if (millis <= 0L) return "-"
        return java.time.Instant.ofEpochMilli(millis)
            .atZone(java.time.ZoneId.systemDefault())
            .format(timeFormatter)
    }

    private fun validateName(raw: String): String {
        val name = raw.trim()
        if (
            name.isEmpty() ||
            name == "." ||
            name == ".." ||
            name.contains('/') ||
            name.contains('\\') ||
            name.contains('\u0000') ||
            name.contains('\n') ||
            name.contains('\r')
        ) {
            error("Tên không hợp lệ")
        }
        return name
    }

    private fun isSameOrSubPath(src: File, destDir: File): Boolean {
        val s = runCatching { src.canonicalPath }.getOrElse { src.path }
        val d = runCatching { destDir.canonicalPath }.getOrElse { destDir.path }
        return d == s || d.startsWith(s + File.separator)
    }

    private fun uniqueTarget(destDir: File, name: String, isDir: Boolean): File {
        val direct = File(destDir, name)
        if (!direct.exists()) return direct
        val dot = if (!isDir) name.lastIndexOf('.') else -1
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (i in 1..999) {
            val cand = File(destDir, "$stem ($i)$ext")
            if (!cand.exists()) return cand
        }
        error("Quá nhiều tệp trùng tên trong thư mục đích")
    }

    private fun deleteLocalSafe(root: File): Boolean {
        if (!existsNoFollow(root)) return true
        if (isSymlink(root) || !isDirectoryNoFollow(root)) {
            return try {
                Files.deleteIfExists(root.toPath())
            } catch (_: Exception) {
                root.delete()
            }
        }
        val files = ArrayList<File>()
        val dirs = ArrayList<File>()
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            dirs.add(cur)
            val kids = cur.listFiles() ?: return false
            for (k in kids) {
                if (isDirectoryNoFollow(k)) stack.add(k) else files.add(k)
            }
        }
        var ok = true
        for (f in files) {
            val del = try { Files.deleteIfExists(f.toPath()) } catch (_: Exception) { f.delete() }
            if (!del && existsNoFollow(f)) ok = false
        }
        for (d in dirs.asReversed()) {
            val del = try { Files.deleteIfExists(d.toPath()) } catch (_: Exception) { d.delete() }
            if (!del && existsNoFollow(d)) ok = false
        }
        return ok && !existsNoFollow(root)
    }

    private fun copyRecursive(src: File, dst: File) {
        if (isSymlink(src)) return
        if (isDirectoryNoFollow(src)) {
            if (!dst.exists() && !dst.mkdirs()) error("Không tạo được thư mục đích: ${dst.path}")
            val children = src.listFiles() ?: error("Không đọc được thư mục nguồn: ${src.path}")
            for (child in children) {
                if (isSymlink(child)) continue
                copyRecursive(child, File(dst, child.name))
            }
        } else {
            val buf = ByteArray(65536)
            var completed = false
            try {
                FileInputStream(src).use { input ->
                    FileOutputStream(dst).use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                        }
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
    }
}
