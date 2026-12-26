package dev.bosz.localfm
import android.provider.DocumentsContract
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.defaultMinSize

import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

private val BgDark: Color get() = FmTheme.c.bg
private val CardDark: Color get() = FmTheme.c.surface
private val CardAlt: Color get() = FmTheme.c.surfaceAlt
private val AccentBlue: Color get() = FmTheme.c.accent
private val TextMain: Color get() = FmTheme.c.textMain
private val TextSub: Color get() = FmTheme.c.textSub
private val DangerRed: Color get() = FmTheme.c.danger

private object BgRunner {
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    fun <T> run(work: () -> T, onResult: (T) -> Unit) {
        pool.execute {
            val res = work()
            main.post { onResult(res) }
        }
    }
}

private val LocalMediaOpener = staticCompositionLocalOf<(FileItem, List<FileItem>) -> Unit> { { _, _ -> } }

private enum class ViewMode {
    HOME, SINGLE, MEDIA_LOCAL, MEDIA_TERMUX, MEDIA_DEEP,
    DUAL, TERMUX, DEEP, WHITELIST, SEARCH, ANALYZER, AI_HUB
}

private fun ViewMode.isMediaPage(): Boolean =
    this == ViewMode.MEDIA_LOCAL ||
    this == ViewMode.MEDIA_TERMUX ||
    this == ViewMode.MEDIA_DEEP

private fun mediaPageMode(zone: MediaZone): ViewMode = when (zone) {
    MediaZone.LOCAL -> ViewMode.MEDIA_LOCAL
    MediaZone.TERMUX -> ViewMode.MEDIA_TERMUX
    MediaZone.DEEP -> ViewMode.MEDIA_DEEP
}
private enum class MainTab { HOME, EXPLORER, MEDIA, TRANSFER, TOOLS }

private val LocalArchiveOpener = compositionLocalOf<(File) -> Unit> { {} }

private data class ClipboardActions(
    val copyOne: (FileItem) -> Unit = {},
    val cutOne: (FileItem) -> Unit = {},
    val selectOne: (FileItem) -> Unit = {},
    val addWhitelistOne: (FileItem) -> Unit = {}
)

private val LocalClipboardActions = staticCompositionLocalOf { ClipboardActions() }

private data class PaneState(
    val dir: File,
    val items: List<FileItem> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null
)

@Composable
fun LocalFmApp(
    hasStoragePerm: Boolean,
    storage: StorageReadState,
    onRequestPermission: () -> Unit,
    onRefreshStorage: () -> Unit,
    externalOpen: ExternalOpenRequest? = null,
    onConsumeExternalOpen: () -> Unit = {},
    onOpenDefaultAppSettings: () -> Unit = {},
    termuxRunPermissionGranted: Boolean,
    termuxProbeStatus: String,
    onRequestTermuxRunPermission: () -> Unit,
    onProbeTermuxRunCommand: () -> Unit,
    onOpenTermuxSettings: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenLocalAppSettings: () -> Unit,
    onRefreshPermissions: () -> Unit
) {
    val context = LocalContext.current
    val root = remember { FileOps.rootStorage }
    val dlDir = remember { FileOps.downloadDir.takeIf { it.exists() } ?: root }
    val singleSeq = remember { AtomicLong(0L) }
    val leftSeq = remember { AtomicLong(0L) }
    val rightSeq = remember { AtomicLong(0L) }
    val catSeq = remember { AtomicLong(0L) }

    var mode by remember { mutableStateOf(ViewMode.HOME) }
    var showHidden by remember { mutableStateOf(false) }
    var sortOrder by remember { mutableStateOf(SortOrder.NEWEST) }
    var showSortDialog by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showNavMenu by remember { mutableStateOf(false) }
    var showTransferCenter by remember { mutableStateOf(false) }
    var showPermissionDashboard by remember { mutableStateOf(false) }
    var showDisplayDialog by remember { mutableStateOf(false) }
    var mediaDisplayMode by remember { mutableStateOf(DisplayMode.GRID_MEDIUM) }
    var listDisplayMode by remember { mutableStateOf(DisplayMode.GRID_MEDIUM) }
    var searchDisplayMode by remember { mutableStateOf(DisplayMode.LIST) }
    var selectedCategoryFolder by remember { mutableStateOf<String?>(null) }
    var mediaSession by remember { mutableStateOf<MediaViewerSession?>(null) }
    var docSession by remember { mutableStateOf<DocSource?>(null) }
    var webSession by remember { mutableStateOf<WebSession?>(null) }
    var webReloadToken by remember { mutableStateOf(0) }
    var statusText by remember { mutableStateOf("Sẵn sàng • Ngoại tuyến 100% • 0 quyền mạng") }

    var singlePane by remember { mutableStateOf(PaneState(root)) }
    var leftPane by remember { mutableStateOf(PaneState(root)) }
    var rightPane by remember { mutableStateOf(PaneState(dlDir)) }
    var activeDualSide by remember { mutableStateOf(0) } // 0 = left, 1 = right

    var activeCategory by remember { mutableStateOf<MediaCategory?>(null) }
    var categoryItems by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var activeMediaZone by remember { mutableStateOf(MediaZone.LOCAL) }
    var mediaZonePicker by remember { mutableStateOf<MediaZone?>(null) }
    var showMediaZoneDialog by remember { mutableStateOf(false) }
    var categoryLoading by remember { mutableStateOf(false) }
    var categoryError by remember { mutableStateOf<String?>(null) }
    var categoryNotice by remember { mutableStateOf<String?>(null) }

    var actionItem by remember { mutableStateOf<FileItem?>(null) }
    var actionSourceSide by remember { mutableStateOf<Int?>(null) }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var deleteTarget by remember { mutableStateOf<FileItem?>(null) }
    var createFolderParent by remember { mutableStateOf<File?>(null) }
    var detailTarget by remember { mutableStateOf<FileItem?>(null) }
    var archiveBrowseFile by remember { mutableStateOf<File?>(null) }
    var compressTargets by remember { mutableStateOf<List<File>?>(null) }
    var mediaStudioReq by remember { mutableStateOf<Pair<List<File>, MediaStudioTab>?>(null) }
    var extractTarget by remember { mutableStateOf<Pair<File, Set<String>?>?>(null) }
    var archiveProgress by remember { mutableStateOf<ArchiveProgress?>(null) }
    var archiveHandle by remember { mutableStateOf<ArchiveTaskHandle?>(null) }

    val isVisualMediaContext = (mode.isMediaPage() &&
        (activeCategory == MediaCategory.IMAGES || activeCategory == MediaCategory.VIDEOS))
    val currentDisplayMode = when {
        mode == ViewMode.SEARCH -> searchDisplayMode
        isVisualMediaContext -> mediaDisplayMode
        else -> listDisplayMode
    }

    fun updateDisplayMode(next: DisplayMode) {
        when {
            mode == ViewMode.SEARCH -> searchDisplayMode = next
            isVisualMediaContext -> mediaDisplayMode = next
            else -> listDisplayMode = next
        }
        statusText = "Kiểu xem: ${next.label}"
    }

    fun applyPinchZoom(zoomIn: Boolean) {
        val next = stepGridZoom(currentDisplayMode, zoomIn)
        if (next != currentDisplayMode) {
            updateDisplayMode(next)
        }
    }

    var termuxBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var termuxPasteDest by remember { mutableStateOf<SafPasteDest?>(null) }
    var deepBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var deepPasteDest by remember { mutableStateOf<DeepPasteDest?>(null) }
    var deepReloadTrigger by remember { mutableStateOf(0) }
    var deepConnected by remember { mutableStateOf(DeepBridgeClient.currentStatus().connected) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val l: (DeepBridgeStatus) -> Unit = { st -> deepConnected = st.connected }
        DeepBridgeClient.addListener(l)
        onDispose { DeepBridgeClient.removeListener(l) }
    }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    val initialWl = remember(root.path) { WhitelistStore.load(context, root) }
    var whitelist by remember { mutableStateOf<List<WhitelistItem>>(initialWl.items) }
    var showDataBackupDialog by remember { mutableStateOf(false) }
    var whitelistExcludedKeys by remember { mutableStateOf<Set<String>>(initialWl.excludedKeys) }
    var whitelistInboxDir by remember { mutableStateOf(initialWl.inboxDir) }
    fun persistWhitelistState(
        nextItems: List<WhitelistItem> = whitelist,
        nextExcluded: Set<String> = whitelistExcludedKeys,
        nextInbox: File = whitelistInboxDir
    ) {
        WhitelistStore.save(context, nextItems, nextExcluded, nextInbox)
    }
    var whitelistBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var searchBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var analyzerBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var searchPrevMode by remember { mutableStateOf(ViewMode.HOME) }
    var searchInitialScope by remember { mutableStateOf(SearchScope.ALL_ZONES) }
    var searchTargets by remember { mutableStateOf<List<SearchTarget>>(emptyList()) }
    var searchContextTarget by remember { mutableStateOf<SearchTarget?>(null) }
    var searchUseRelevanceSort by remember { mutableStateOf(true) }
    var searchReloadTick by remember { mutableStateOf(0) }
    var pendingSearchSafTarget by remember {
        mutableStateOf<Pair<Uri, SafItem>?>(null)
    }
    var pendingSearchDeepPath by remember {
        mutableStateOf<String?>(null)
    }

    fun addSearchTargets(newTargets: List<SearchTarget>) {
        if (newTargets.isEmpty()) return
        val existing = searchTargets.map { it.key }.toHashSet()
        val added = newTargets.filter { existing.add(it.key) }
        if (added.isNotEmpty()) {
            searchTargets = searchTargets + added
            statusText = "Đã thêm ${added.size} mục vào 🎯 Đích tìm (tổng ${searchTargets.size})"
        } else {
            statusText = "Các mục chọn đã có sẵn trong 🎯 Đích tìm"
        }
    }

    fun captureCurrentSearchContext(): SearchTarget? = when (mode) {
        ViewMode.SINGLE -> SearchTarget.LocalPath(singlePane.dir.path, true)
        ViewMode.DUAL -> {
            val d = if (activeDualSide == 0) leftPane.dir else rightPane.dir
            SearchTarget.LocalPath(d.path, true)
        }
        ViewMode.MEDIA_LOCAL, ViewMode.MEDIA_TERMUX, ViewMode.MEDIA_DEEP -> activeCategory?.let { SearchTarget.MediaGroup(it, selectedCategoryFolder) }
        ViewMode.TERMUX -> termuxPasteDest?.let { SearchTarget.SafPath(it.treeUri, it.docId, true, it.label) }
        ViewMode.DEEP -> SearchTarget.DeepPath(deepPasteDest?.dirPath ?: DeepBridgeProto.DEEP_DATA, true)
        else -> null
    }
    var rangeAnchors by remember { mutableStateOf<List<String>>(emptyList()) }
    var clipboard by remember { mutableStateOf<FileClipboard?>(null) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var activeTransfer by remember { mutableStateOf<TransferProgress?>(null) }
    var activeTransferHandle by remember { mutableStateOf<TransferHandle?>(null) }

    var activeTransferTaskId by remember { mutableStateOf<String?>(null) }
    val initialTransferHistory = remember(context) {
        TransferHistoryStore.load(context)
    }
    var transferHistory by remember {
        mutableStateOf(initialTransferHistory.records)
    }
    var transferHistoryWarning by remember {
        mutableStateOf(initialTransferHistory.error)
    }
    var recentHomeFiles by remember(context) {
        mutableStateOf(RecentHomeStore.load(context))
    }

    fun persistRecentHomeFile(item: RecentHomeItem) {
        if (RecentHomeStore.record(context, item)) {
            recentHomeFiles = RecentHomeStore.load(context)
        } else {
            statusText = "Không lưu được tệp gần đây; dữ liệu đang hiển thị được giữ nguyên."
        }
    }

    fun applyTransferHistoryResult(result: TransferHistoryResult) {
        if (result.error == null) {
            transferHistory = result.records
            transferHistoryWarning = null
        } else {
            transferHistoryWarning = result.error
        }
    }

    fun beginTrackedTransfer(): String {
        val id = java.util.UUID.randomUUID().toString()
        activeTransferTaskId = id
        applyTransferHistoryResult(TransferHistoryStore.start(context, id))
        return id
    }

    fun finishTrackedTransfer(taskId: String, summary: TransferSummary) {
        applyTransferHistoryResult(
            TransferHistoryStore.complete(
                context = context,
                taskId = taskId,
                progress = activeTransfer,
                summary = summary
            )
        )
        if (activeTransferTaskId == taskId) {
            activeTransferTaskId = null
        }
    }

    fun cancelTrackedTransfer() {
        activeTransferHandle?.cancel()
        val id = activeTransferTaskId ?: return
        applyTransferHistoryResult(
            TransferHistoryStore.markCancelling(context, id)
        )
    }
    var metaVersion by remember { mutableStateOf(0) }
    val selectedMainTab = when {
        showTransferCenter -> MainTab.TRANSFER
        showPermissionDashboard || mode == ViewMode.AI_HUB || mode == ViewMode.ANALYZER || mode == ViewMode.WHITELIST -> MainTab.TOOLS
        mode == ViewMode.HOME -> MainTab.HOME
        mode.isMediaPage() -> MainTab.MEDIA
        else -> MainTab.EXPLORER
    }

    // Tự bỏ chọn khi chuyển sang thư mục, vùng, chế độ xem hoặc chế độ hiển thị tệp ẩn
    LaunchedEffect(mode, singlePane.dir.path, leftPane.dir.path, rightPane.dir.path, selectedCategoryFolder, showHidden, activeMediaZone, activeCategory) {
        selectedPaths = emptySet()
        rangeAnchors = emptyList()
    }

    // Don tep gui tu ung dung ngoai (ACTION_VIEW / ACTION_EDIT)
    LaunchedEffect(externalOpen?.token) {
        val req = externalOpen ?: return@LaunchedEffect
        val mime = (req.mimeType ?: "").lowercase(java.util.Locale.ROOT)
        val fakeFile = if (req.uri.scheme == "file" && !req.uri.path.isNullOrBlank()) {
            File(req.uri.path!!)
        } else {
            File("/external/${req.displayName}")
        }
        val mediaKind = FileOps.mediaKindOf(File(req.displayName)) ?: when {
            mime.startsWith("image/") -> MediaKind.IMAGE
            mime.startsWith("video/") -> MediaKind.VIDEO
            mime.startsWith("audio/") -> MediaKind.AUDIO
            else -> null
        }
        if (mediaKind != null) {
            val item = FileItem(fakeFile, req.displayName, fakeFile.path, false, 0L, System.currentTimeMillis())
            val uriMap = if (req.uri.scheme == "file") emptyMap() else mapOf(fakeFile.path to req.uri)
            mediaSession = MediaViewerSession(mediaKind, listOf(item), 0, uriMap)
        } else if (req.uri.scheme == "file" && fakeFile.exists()) {
            val isDoc = DocumentStudio.isDocument(req.displayName)
            DocumentEditorActivity.launch(context, DocSource.Local(fakeFile, forceTextEditor = !isDoc))
        } else {
            val isDoc = DocumentStudio.isDocument(req.displayName) || mime == "application/pdf"
            DocumentEditorActivity.launch(context, DocSource.Saf(req.uri, req.displayName, 0L, forceTextEditor = !isDoc))
        }
        statusText = "Đang mở từ ngoài: ${req.displayName}"
        onConsumeExternalOpen()
    }

    fun openWithOtherApp(file: File) {
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val ext = file.name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val viewIntent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = android.content.Intent.createChooser(viewIntent, "Mở ${file.name} bằng...")
            context.startActivity(chooser)
        }.onFailure { e ->
            statusText = "Không mở được bằng ứng dụng khác: ${e.message}"
        }
    }

    // Quet ngam san nhom tep an ngay khi mo app de gat nut la hien tuc thi
    LaunchedEffect(hasStoragePerm) {
        if (hasStoragePerm) {
            FileOps.prewarmHiddenCache(context, root)
        }
    }

    fun loadSingle(dir: File, silent: Boolean = false) {
        val token = singleSeq.incrementAndGet()
        val keepOld = silent && singlePane.dir.path == dir.path && singlePane.items.isNotEmpty()
        if (!keepOld) {
            val cached = FileOps.getCachedDir(dir.path, showHidden, sortOrder)
            if (cached != null) {
                singlePane = PaneState(dir, cached, false, null)
            } else {
                singlePane = singlePane.copy(dir = dir, loading = true, error = null)
            }
        }
        BgRunner.run({ FileOps.listDir(dir, showHidden, sortOrder) }) { res ->
            if (singleSeq.get() != token) return@run
            singlePane = res.fold(
                onSuccess = { PaneState(dir, it, false, null) },
                onFailure = { PaneState(dir, emptyList(), false, it.message ?: "Lỗi đọc thư mục") }
            )
        }
    }

    fun loadDual(side: Int, dir: File, silent: Boolean = false) {
        val seq = if (side == 0) leftSeq else rightSeq
        val token = seq.incrementAndGet()
        val cur = if (side == 0) leftPane else rightPane
        val keepOld = silent && cur.dir.path == dir.path && cur.items.isNotEmpty()
        if (!keepOld) {
            val cached = FileOps.getCachedDir(dir.path, showHidden, sortOrder)
            val next = if (cached != null) PaneState(dir, cached, false, null)
            else cur.copy(dir = dir, loading = true, error = null)
            if (side == 0) leftPane = next else rightPane = next
        }
        BgRunner.run({ FileOps.listDir(dir, showHidden, sortOrder) }) { res ->
            if (seq.get() != token) return@run
            val next = res.fold(
                onSuccess = { PaneState(dir, it, false, null) },
                onFailure = { PaneState(dir, emptyList(), false, it.message ?: "Lỗi đọc thư mục") }
            )
            if (side == 0) leftPane = next else rightPane = next
        }
    }

    val termuxTreeUri = LocalTermuxSaf.current.treeUri
    var termuxProviderState by remember(termuxTreeUri) {
        mutableStateOf(if (termuxTreeUri == null) "NOT_CONFIGURED" else "CHECKING")
    }
    var termuxProviderDetail by remember(termuxTreeUri) {
        mutableStateOf(
            if (termuxTreeUri == null) "Chưa chọn thư mục Termux" else "Đang kiểm tra quyền truy cập"
        )
    }
    val termuxProbeSeq = remember { AtomicLong(0L) }

    LaunchedEffect(termuxTreeUri, mode) {
        val token = termuxProbeSeq.incrementAndGet()
        if (mode != ViewMode.HOME) return@LaunchedEffect

        val tree = termuxTreeUri
        if (tree == null) {
            termuxProviderState = "NOT_CONFIGURED"
            termuxProviderDetail = "Chưa chọn thư mục Termux"
            return@LaunchedEffect
        }

        termuxProviderState = "CHECKING"
        termuxProviderDetail = "Đang kiểm tra quyền truy cập"

        BgRunner.run({
            runCatching {
                val rootId = TermuxSafOps.rootDocId(tree)
                TermuxSafOps.listChildren(
                    context = context,
                    treeUri = tree,
                    parentDocId = rootId,
                    showHidden = false,
                    sortOrder = SortOrder.NEWEST,
                    computeDeepMtime = false
                ).getOrThrow()
            }
        }) { result ->
            if (termuxProbeSeq.get() != token) return@run

            result.fold(
                onSuccess = {
                    termuxProviderState = "CONNECTED"
                    termuxProviderDetail = "${it.size} mục ở thư mục gốc"
                },
                onFailure = {
                    termuxProviderState = "ERROR"
                    termuxProviderDetail =
                        "Không thể đọc thư mục gốc"
                }
            )
        }
    }

    fun loadCategory(
        cat: MediaCategory,
        zone: MediaZone,
        silent: Boolean = false,
        termuxTreeUri: Uri?,
        deepConnected: Boolean
    ) {
        val token = catSeq.incrementAndGet()
        if (activeMediaZone != zone) selectedCategoryFolder = null

        activeCategory = cat
        activeMediaZone = zone
        mode = mediaPageMode(zone)
        categoryLoading = true
        categoryItems = emptyList()
        categoryError = null
        categoryNotice = "Đang chuẩn bị quét ${cat.label} • ${zone.label}..."

        if (!silent) statusText = categoryNotice ?: "Đang quét..."
        val t0 = System.currentTimeMillis()
        val mainHandler = Handler(Looper.getMainLooper())

        fun formatNotice(progress: MediaScanProgress): String? {
            if (progress.complete) return null
            val phase = if (progress.reason == null) "Đang quét" else "Quét chưa đầy đủ"
            val failures = if (progress.failedDirectories > 0) {
                " • ${progress.failedDirectories} nhánh lỗi"
            } else ""
            val reason = progress.reason?.let { " • $it" } ?: ""
            val suffix = if (progress.reason != null) {
                " • Kết quả đã tìm được vẫn được giữ."
            } else ""
            return "$phase • ${progress.matchedFiles} tệp • " +
                "${progress.visitedDirectories} thư mục$failures$reason$suffix"
        }

        fun publishPartial(
            saf: List<SafCachedEntry>,
            deep: List<DeepCachedEntry>,
            tree: Uri?,
            progress: MediaScanProgress
        ) {
            val partial = FileOps.mergeCategoryZones(
                context = context,
                root = root,
                category = cat,
                sortOrder = sortOrder,
                showHidden = showHidden,
                zone = zone,
                local = emptyList(),
                saf = saf,
                deep = deep,
                termuxTreeUri = tree
            )
            val notice = formatNotice(progress)
            mainHandler.post {
                if (catSeq.get() != token) return@post
                categoryItems = partial
                categoryNotice = notice
                if (notice != null) statusText = notice
            }
        }

        BgRunner.run({
            runCatching {
                when (zone) {
                    MediaZone.LOCAL -> {
                        val scan = FileOps.scanCategory(
                            context = context,
                            root = root,
                            category = cat,
                            sortOrder = sortOrder,
                            showHidden = showHidden,
                            shouldStop = { catSeq.get() != token }
                        )
                        scan.entries to formatNotice(scan.progress)
                    }

                    MediaZone.TERMUX -> {
                        val tree = termuxTreeUri
                            ?: error("Chưa cấp quyền SAF tree cho TERMUX")

                        val scan = UnifiedIndexSync.scanSafMediaSnapshot(
                            context = context,
                            treeUri = tree,
                            category = cat,
                            shouldStop = { catSeq.get() != token },
                            onPartial = { entries, progress ->
                                publishPartial(entries, emptyList(), tree, progress)
                            }
                        )

                        val list = FileOps.mergeCategoryZones(
                            context = context,
                            root = root,
                            category = cat,
                            sortOrder = sortOrder,
                            showHidden = showHidden,
                            zone = zone,
                            local = emptyList(),
                            saf = scan.entries,
                            deep = emptyList(),
                            termuxTreeUri = tree
                        )
                        list to formatNotice(scan.progress)
                    }

                    MediaZone.DEEP -> {
                        check(deepConnected) { "Deep Bridge chưa kết nối" }

                        val scan = UnifiedIndexSync.scanDeepMediaSnapshot(
                            category = cat,
                            shouldStop = { catSeq.get() != token },
                            onPartial = { entries, progress ->
                                publishPartial(emptyList(), entries, null, progress)
                            }
                        )

                        val list = FileOps.mergeCategoryZones(
                            context = context,
                            root = root,
                            category = cat,
                            sortOrder = sortOrder,
                            showHidden = showHidden,
                            zone = zone,
                            local = emptyList(),
                            saf = emptyList(),
                            deep = scan.entries,
                            termuxTreeUri = null
                        )
                        list to formatNotice(scan.progress)
                    }
                }
            }
        }) { result ->
            if (catSeq.get() != token) return@run

            val elapsed = System.currentTimeMillis() - t0
            result.fold(
                onSuccess = { (list, notice) ->
                    categoryItems = list
                    categoryError = null
                    categoryNotice = notice
                    statusText = notice
                        ?: "${cat.label} • ${zone.label}: ${list.size} mục • ${elapsed} ms"
                },
                onFailure = { error ->
                    categoryItems = emptyList()
                    categoryNotice = null
                    categoryError = error.message
                        ?: "Không thể đọc Media từ ${zone.label}"
                    statusText = "Đa phương tiện ${zone.label}: ${categoryError}"
                }
            )
            categoryLoading = false
        }
    }

    LaunchedEffect(deepConnected, mode, activeMediaZone) {
        if (mode == ViewMode.MEDIA_DEEP && activeMediaZone == MediaZone.DEEP) {
            catSeq.incrementAndGet()
            categoryLoading = false
            categoryItems = emptyList()
            selectedCategoryFolder = null
            categoryNotice = null

            if (deepConnected) {
                categoryError = null
                UnifiedIndexSync.invalidateMediaScanCache()
                metaVersion++
                activeCategory?.let {
                    loadCategory(
                        it,
                        MediaZone.DEEP,
                        silent = true,
                        termuxTreeUri = termuxTreeUri,
                        deepConnected = true
                    )
                }
            } else {
                categoryError = "Deep Bridge đã ngắt kết nối"
                statusText = "Đa phương tiện DEEP: Deep Bridge đã ngắt kết nối"
            }
        }
    }

    fun refreshVisible(silent: Boolean = false) {
        onRefreshStorage()
        FileOps.invalidateCategoryCache()
        FileOps.invalidateMtimeCache()
        TermuxSafOps.invalidateMtimeCache()
        DeepDirListCache.invalidateAll()
        UnifiedIndexSync.invalidateMediaScanCache()
        FolderMetaCache.invalidateAll()
        metaVersion++
        when (mode) {
            ViewMode.SINGLE -> loadSingle(singlePane.dir, silent = silent)
            ViewMode.DUAL -> {
                loadDual(0, leftPane.dir, silent = silent)
                loadDual(1, rightPane.dir, silent = silent)
            }
            ViewMode.MEDIA_LOCAL, ViewMode.MEDIA_TERMUX, ViewMode.MEDIA_DEEP -> activeCategory?.let { loadCategory(it, activeMediaZone, silent = silent, termuxTreeUri = termuxTreeUri, deepConnected = deepConnected) }
            ViewMode.TERMUX -> Unit
            ViewMode.DEEP -> deepReloadTrigger++
            ViewMode.WHITELIST -> {
                val updated = whitelist.mapNotNull { entry ->
                    when (entry) {
                        is WhitelistItem.Local -> {
                            val f = File(entry.path)
                            if (FileOps.existsNoFollow(f)) WhitelistItem.fromLocalFile(f) else null
                        }
                        else -> entry
                    }
                }
                val removed = whitelist.size - updated.size
                whitelist = updated
                if (updated.isEmpty()) whitelistExcludedKeys = emptySet()
                persistWhitelistState(nextItems = updated)
                if (removed > 0) {
                    statusText = "Đã làm mới Rổ trắng (gỡ $removed mục không còn tồn tại)"
                }
            }
            ViewMode.SEARCH -> searchReloadTick++
            ViewMode.AI_HUB -> Unit
            ViewMode.HOME, ViewMode.ANALYZER -> Unit
        }
        if (!mode.isMediaPage() && hasStoragePerm) {
            FileOps.prewarmHiddenCache(context, root)
        }
    }

    fun toggleSelect(item: FileItem) {
        if (item.path in selectedPaths) {
            selectedPaths = selectedPaths - item.path
            rangeAnchors = rangeAnchors.filterNot { it == item.path }
        } else {
            selectedPaths = selectedPaths + item.path
            rangeAnchors = rangeAnchors + item.path
        }
    }

    fun addToWhitelist(incoming: List<WhitelistItem>) {
        if (incoming.isEmpty()) return
        val incomingKeys = incoming.map { it.key }.toSet()
        val nextExcluded = if (whitelistExcludedKeys.any { it in incomingKeys }) {
            whitelistExcludedKeys - incomingKeys
        } else {
            whitelistExcludedKeys
        }
        whitelistExcludedKeys = nextExcluded
        val existingKeys = whitelist.map { it.key }.toHashSet()
        val fresh = incoming.filter { it.key !in existingKeys }
        if (fresh.isEmpty()) {
            persistWhitelistState(nextExcluded = nextExcluded)
            statusText = "Các mục chọn đã có sẵn trong Rổ trắng (${whitelist.size})"
        } else {
            val nextItems = whitelist + fresh
            whitelist = nextItems
            persistWhitelistState(nextItems = nextItems, nextExcluded = nextExcluded)
            statusText = "Đã thêm ${fresh.size} mục vào Rổ trắng (tổng ${nextItems.size})"
        }
    }

    fun visibleSelectableItems(): List<FileItem> = when (mode) {
        ViewMode.SINGLE -> singlePane.items
        ViewMode.MEDIA_LOCAL, ViewMode.MEDIA_TERMUX, ViewMode.MEDIA_DEEP -> {
            val sel = selectedCategoryFolder
            if (sel != null) {
                categoryItems.filter { (it.file.parent ?: "/") == sel }
            } else {
                categoryItems.map { it.file.parent ?: "/" }.distinct().map { p ->
                    val f = File(p)
                    FileItem(
                        file = f,
                        name = f.name.ifEmpty { "/" },
                        path = p,
                        isDir = true,
                        size = 0L,
                        lastModified = f.lastModified()
                    )
                }
            }
        }
        ViewMode.DUAL -> if (activeDualSide == 1) rightPane.items else leftPane.items
        else -> emptyList()
    }

    fun selectAllVisible() {
        val allPaths = visibleSelectableItems().map { it.path }.toSet()
        rangeAnchors = emptyList()
        selectedPaths = if (allPaths.isNotEmpty() && selectedPaths.containsAll(allPaths)) {
            emptySet()
        } else {
            allPaths
        }
    }

    fun selectRangeVisible() {
        val list = visibleSelectableItems()
        val indexByPath = HashMap<String, Int>(list.size * 2)
        list.forEachIndexed { idx, it -> indexByPath[it.path] = idx }
        val anchorIndices = rangeAnchors.mapNotNull { indexByPath[it] }
        if (anchorIndices.size >= 2) {
            val pair = anchorIndices.takeLast(2)
            val lo = minOf(pair[0], pair[1])
            val hi = maxOf(pair[0], pair[1])
            selectedPaths = selectedPaths + list.subList(lo, hi + 1).map { it.path }
            rangeAnchors = emptyList()
            statusText = "Đã chốt đoạn (${hi - lo + 1} mục) — tick đầu/cuối mới để chọn thêm đoạn"
        }
    }

    fun putClipboardItems(clipMode: ClipboardMode, items: List<ClipboardItem>) {
        if (items.isEmpty()) return
        clipboard = FileClipboard(clipMode, items)
        selectedPaths = emptySet()
        rangeAnchors = emptyList()
        val verb = if (clipMode == ClipboardMode.COPY) "chép" else "cắt"
        statusText = "Đã lưu ${items.size} mục để $verb — mở thư mục đích rồi bấm Dán"
    }

    fun putClipboard(clipMode: ClipboardMode, paths: List<String>) {
        putClipboardItems(clipMode, paths.map { ClipboardItem.Local(it) })
    }

    fun pruneSafClipboard(deletedDocIds: Set<String>) {
        if (deletedDocIds.isEmpty()) return
        clipboard?.let { c ->
            val rem = c.items.filterNot { it is ClipboardItem.Saf && it.item.docId in deletedDocIds }
            clipboard = if (rem.isEmpty()) null else c.copy(items = rem)
        }
    }

    fun pruneSafClipboardOccurrences(occurrenceKeys: Set<String>) {
        if (occurrenceKeys.isEmpty()) return
        clipboard?.let { c ->
            val rem = c.items.filterNot {
                it is ClipboardItem.Saf && it.key in occurrenceKeys
            }
            clipboard = if (rem.isEmpty()) null else c.copy(items = rem)
        }
    }

    fun pasteClipboardTo(destDir: File) {
        val clip = clipboard ?: return
        if (activeTransfer != null) return
        if (!destDir.isDirectory) {
            statusText = "Thư mục đích không hợp lệ"
            return
        }
        val verb = if (clip.mode == ClipboardMode.COPY) "chép" else "dời"
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runPasteToLocal(
            context = context,
            mode = clip.mode,
            entries = clip.items,
            destDir = destDir,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = { refreshVisible(silent = true) },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                TransferFailureReporter.publish(context, clip.mode, destDir.name, sum, clip.items)
                if (sum.deletedSafIds.isNotEmpty()) pruneSafClipboard(sum.deletedSafIds)
                if (sum.removedSafOccurrenceKeys.isNotEmpty()) {
                    pruneSafClipboardOccurrences(sum.removedSafOccurrenceKeys)
                }
                if (clip.mode == ClipboardMode.CUT && sum.fail == 0 && !sum.cancelled) {
                    clipboard = null
                }
                refreshVisible(silent = true)
                val sec = String.format(java.util.Locale.US, "%.1fs", sum.elapsedMs / 1000.0)
                statusText = when {
                    sum.cancelled -> "Đã hủy (xong ${sum.ok} mục trong $sec)"
                    sum.fail == 0 && sum.skipped == 0 -> "Đã $verb ${sum.ok} mục -> ${destDir.name} ($sec)"
                    sum.fail == 0 -> "Đã $verb ${sum.ok} mục (${sum.skipped} đã sẵn ở đích, $sec)"
                    else -> "Đã $verb ${sum.ok} mục, lỗi ${sum.fail} (${sum.firstErr})"
                }
            }
        )
    }

    fun pasteClipboardToSaf(dest: SafPasteDest) {
        val clip = clipboard ?: return
        if (activeTransfer != null) return
        val verb = if (clip.mode == ClipboardMode.COPY) "chép" else "dời"
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runPasteToSaf(
            context = context,
            mode = clip.mode,
            entries = clip.items,
            dest = dest,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = {
                dest.reload()
                refreshVisible(silent = true)
            },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                TransferFailureReporter.publish(context, clip.mode, dest.label, sum, clip.items)
                if (sum.deletedSafIds.isNotEmpty()) pruneSafClipboard(sum.deletedSafIds)
                if (sum.removedSafOccurrenceKeys.isNotEmpty()) {
                    pruneSafClipboardOccurrences(sum.removedSafOccurrenceKeys)
                }
                if (clip.mode == ClipboardMode.CUT && sum.fail == 0 && !sum.cancelled) {
                    clipboard = null
                }
                val sec = String.format(java.util.Locale.US, "%.1fs", sum.elapsedMs / 1000.0)
                statusText = when {
                    sum.cancelled -> "Đã hủy (xong ${sum.ok} mục trong $sec)"
                    sum.fail == 0 && sum.skipped == 0 -> "Đã $verb ${sum.ok} mục -> ${dest.label} ($sec)"
                    sum.fail == 0 -> "Đã $verb ${sum.ok} mục (${sum.skipped} đã sẵn ở đích, $sec)"
                    else -> "Đã $verb ${sum.ok} mục, lỗi ${sum.fail} (${sum.firstErr})"
                }
            }
        )
    }

    fun deleteLocalFiles(targets: List<File>) {
        if (targets.isEmpty() || activeTransfer != null) return
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runDeleteLocal(
            targets = targets,
            context = context,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = { refreshVisible(silent = true) },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                clipboard?.let { c ->
                    val rem = c.items.filter { it !is ClipboardItem.Local || File(it.path).exists() }
                    clipboard = if (rem.isEmpty()) null else c.copy(items = rem)
                }
                val sec = String.format(java.util.Locale.US, "%.1fs", sum.elapsedMs / 1000.0)
                statusText = when {
                    sum.cancelled -> "Đã hủy xóa (đã dọn ${sum.processedUnits} mục trong $sec)"
                    sum.fail == 0 -> "Đã xóa ${sum.ok} mục (${sum.processedUnits} đối tượng, $sec)"
                    else -> "Đã xóa ${sum.ok} mục, lỗi ${sum.fail} (${sum.firstErr})"
                }
            }
        )
    }


    fun copyOrMoveSingleLocal(src: File, destDir: File, isMove: Boolean) {
        if (activeTransfer != null) return
        val cm = if (isMove) ClipboardMode.CUT else ClipboardMode.COPY
        val verb = if (isMove) "dời" else "chép"
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runPasteToLocal(
            context = context,
            mode = cm,
            entries = listOf(ClipboardItem.Local(src.path)),
            destDir = destDir,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = { refreshVisible(silent = true) },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                val sec = String.format(java.util.Locale.US, "%.1fs", sum.elapsedMs / 1000.0)
                statusText = when {
                    sum.cancelled -> "Đã hủy $verb ${src.name}"
                    sum.fail == 0 -> "Đã $verb ${src.name} -> ${destDir.name} ($sec)"
                    else -> "Lỗi $verb: ${sum.firstErr}"
                }
            }
        )
    }

    fun pasteClipboardToDeep(dest: DeepPasteDest) {
        val clip = clipboard ?: return
        if (clip.items.isEmpty() || activeTransfer != null) return
        val entries = clip.items
        val clipMode = clip.mode
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runPasteToDeep(
            context = context,
            mode = clipMode,
            entries = entries,
            destDirPath = dest.dirPath,
            destLabel = dest.label,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = {
                dest.reload()
                refreshVisible(silent = true)
            },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                TransferFailureReporter.publish(context, clipMode, dest.label, sum, entries)
                if (sum.deletedSafIds.isNotEmpty()) pruneSafClipboard(sum.deletedSafIds)
                if (sum.removedSafOccurrenceKeys.isNotEmpty()) {
                    pruneSafClipboardOccurrences(sum.removedSafOccurrenceKeys)
                }
                if (clipMode == ClipboardMode.CUT && sum.fail == 0 && !sum.cancelled) {
                    clipboard = null
                }
                val verb = if (clipMode == ClipboardMode.COPY) "Chép" else "Dời"
                statusText = when {
                    sum.cancelled -> "Đã hủy $verb vùng sâu (xong ${sum.ok})"
                    sum.fail == 0 -> "$verb xong ${sum.ok} mục vào ${dest.label}"
                    else -> "$verb vùng sâu: ${sum.ok} xong, ${sum.fail} lỗi (${sum.firstErr})"
                }
            }
        )
    }

    fun deleteDeepItemsWithUi(targets: List<DeepItem>, onAfter: () -> Unit) {
        if (targets.isEmpty() || activeTransfer != null) return
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runDeleteDeep(
            targets = targets,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = {
                onAfter()
                refreshVisible(silent = true)
            },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                if (sum.ok > 0 && !sum.cancelled && sum.fail == 0) {
                    val delPaths = targets.map { it.path.trimEnd('/') }.toHashSet()
                    clipboard?.let { c ->
                        val rem = c.items.filterNot { ci ->
                            ci is ClipboardItem.Deep && delPaths.any { dp ->
                                val cp = ci.path.trimEnd('/')
                                cp == dp || cp.startsWith("$dp/")
                            }
                        }
                        clipboard = if (rem.isEmpty()) null else c.copy(items = rem)
                    }
                }
                statusText = when {
                    sum.cancelled -> "Đã hủy xóa vùng sâu (xong ${sum.ok})"
                    sum.fail == 0 -> "Đã xóa ${sum.ok} mục vùng sâu"
                    else -> "Xóa vùng sâu: ${sum.ok} xong, ${sum.fail} lỗi (${sum.firstErr})"
                }
            }
        )
    }

    fun deleteSafItemsWithUi(targets: List<SafItem>, onAfter: () -> Unit) {
        if (targets.isEmpty() || activeTransfer != null) return
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runDeleteSaf(
            context = context,
            targets = targets,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = {
                onAfter()
                refreshVisible(silent = true)
            },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                if (sum.deletedSafIds.isNotEmpty()) pruneSafClipboard(sum.deletedSafIds)
                statusText = when {
                    sum.cancelled -> "Đã hủy xóa Termux (xong ${sum.ok} mục)"
                    sum.fail == 0 -> "Đã xóa ${sum.ok} mục trong Termux"
                    else -> "Đã xóa ${sum.ok} mục, lỗi ${sum.fail} (${sum.firstErr})"
                }
            }
        )
    }

    val resolvedTermuxTreeUri = termuxTreeUri ?: LocalTermuxSaf.current.treeUri

    fun resolveSelectedFileItems(): List<FileItem> {
        if (selectedPaths.isEmpty()) return emptyList()
        val byPath = LinkedHashMap<String, FileItem>()
        for (it in categoryItems) byPath.putIfAbsent(it.path, it)
        for (it in singlePane.items) byPath.putIfAbsent(it.path, it)
        for (it in leftPane.items) byPath.putIfAbsent(it.path, it)
        for (it in rightPane.items) byPath.putIfAbsent(it.path, it)
        return selectedPaths.map { p ->
            byPath[p] ?: FileItem(
                file = File(p),
                name = File(p).name.ifEmpty { p },
                path = p,
                isDir = FileOps.isDirectoryNoFollow(File(p)),
                size = 0L,
                lastModified = 0L,
                zone = MediaZone.LOCAL
            )
        }
    }

    fun fileItemToClipboardItem(item: FileItem): ClipboardItem? = when (item.zone) {
        MediaZone.LOCAL -> ClipboardItem.Local(item.path)
        MediaZone.TERMUX -> {
            val tUri = resolvedTermuxTreeUri
            val u = item.uri
            if (tUri != null && u != null) {
                val docId = runCatching { DocumentsContract.getDocumentId(u) }.getOrNull() ?: item.path
                ClipboardItem.Saf(
                    treeUri = tUri,
                    item = SafItem(
                        docId = docId,
                        uri = u,
                        name = item.name,
                        mimeType = DocumentsContract.Document.MIME_TYPE_DIR.takeIf { item.isDir } ?: "application/octet-stream",
                        isDir = item.isDir,
                        size = item.size,
                        lastModified = item.lastModified,
                        parentDocumentId = item.parentDocumentId
                    )
                )
            } else null
        }
        MediaZone.DEEP -> ClipboardItem.Deep(
            path = item.path,
            name = item.name,
            isDir = item.isDir,
            size = item.size
        )
    }

    fun fileItemToWhitelistItem(item: FileItem): WhitelistItem? = when (item.zone) {
        MediaZone.LOCAL -> WhitelistItem.fromLocalFile(item.file)
        MediaZone.TERMUX -> {
            val tUri = resolvedTermuxTreeUri
            val u = item.uri
            if (tUri != null && u != null) {
                val docId = runCatching { DocumentsContract.getDocumentId(u) }.getOrNull() ?: item.path
                WhitelistItem.Saf(
                    treeUri = tUri,
                    item = SafItem(
                        docId = docId,
                        uri = u,
                        name = item.name,
                        mimeType = DocumentsContract.Document.MIME_TYPE_DIR.takeIf { item.isDir } ?: "application/octet-stream",
                        isDir = item.isDir,
                        size = item.size,
                        lastModified = item.lastModified,
                        parentDocumentId = item.parentDocumentId
                    )
                )
            } else null
        }
        MediaZone.DEEP -> WhitelistItem.Deep(
            path = item.path,
            name = item.name,
            isDir = item.isDir,
            size = item.size,
            lastModified = item.lastModified
        )
    }

    fun fileItemToSearchTarget(item: FileItem): SearchTarget? = when (item.zone) {
        MediaZone.LOCAL -> SearchTarget.LocalPath(item.path, item.isDir, item.name.ifEmpty { "/" })
        MediaZone.TERMUX -> {
            val tUri = resolvedTermuxTreeUri
            val u = item.uri
            if (tUri != null && u != null) {
                val docId = runCatching { DocumentsContract.getDocumentId(u) }.getOrNull() ?: item.path
                SearchTarget.SafPath(tUri, docId, item.isDir, item.name)
            } else null
        }
        MediaZone.DEEP -> SearchTarget.DeepPath(item.path, item.isDir, item.name)
    }

    fun deleteFileItemsByZone(items: List<FileItem>, onAfter: () -> Unit = {}) {
        if (items.isEmpty()) return
        val locals = items.filter { it.zone == MediaZone.LOCAL }.map { it.file }
        val safs = items.filter { it.zone == MediaZone.TERMUX }.mapNotNull { it.uri?.let { u ->
            val docId = runCatching { DocumentsContract.getDocumentId(u) }.getOrNull() ?: it.path
            SafItem(docId, u, it.name, "application/octet-stream", it.isDir, it.size, it.lastModified, parentDocumentId = it.parentDocumentId)
        }}
        val deeps = items.filter { it.zone == MediaZone.DEEP }.map {
            DeepItem(it.path, it.name, it.isDir, it.size, it.lastModified, canRead = true, canWrite = true)
        }
        when {
            locals.isNotEmpty() && safs.isEmpty() && deeps.isEmpty() -> {
                deleteLocalFiles(locals)
                onAfter()
            }
            safs.isNotEmpty() && locals.isEmpty() && deeps.isEmpty() -> deleteSafItemsWithUi(safs, onAfter)
            deeps.isNotEmpty() && locals.isEmpty() && safs.isEmpty() -> deleteDeepItemsWithUi(deeps, onAfter)
            else -> {
                if (locals.isNotEmpty()) deleteLocalFiles(locals)
                if (safs.isNotEmpty()) deleteSafItemsWithUi(safs) {}
                if (deeps.isNotEmpty()) deleteDeepItemsWithUi(deeps) {}
                onAfter()
            }
        }
    }

    fun deleteSelectedBatch() {
        val selectedItems = resolveSelectedFileItems()
        if (selectedItems.isEmpty()) return
        selectedPaths = emptySet()
        rangeAnchors = emptyList()
        deleteFileItemsByZone(selectedItems)
    }

    fun exportSafItemWithUi(treeUri: android.net.Uri, item: SafItem, destDir: File) {
        if (activeTransfer != null) return
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runPasteToLocal(
            context = context,
            mode = ClipboardMode.COPY,
            entries = listOf(ClipboardItem.Saf(treeUri, item)),
            destDir = destDir,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = { refreshVisible(silent = true) },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                statusText = when {
                    sum.cancelled -> "Đã hủy chép ${item.name}"
                    sum.fail == 0 -> "Đã chép ${item.name} -> ${destDir.name}"
                    else -> "Lỗi chép: ${sum.firstErr}"
                }
            }
        )
    }

    fun importLocalToSafWithUi(treeUri: android.net.Uri, parentDocId: String, src: File, onAfter: () -> Unit) {
        if (activeTransfer != null) return
        val dest = SafPasteDest(treeUri, parentDocId, "Termux ~/", onAfter)
        val transferTaskId = beginTrackedTransfer()
        activeTransferHandle = FileTransferEngine.runPasteToSaf(
            context = context,
            mode = ClipboardMode.COPY,
            entries = listOf(ClipboardItem.Local(src.path)),
            dest = dest,
            onProgress = { activeTransfer = it },
            onBeforeDismiss = {
                onAfter()
                refreshVisible(silent = true)
            },
            onDone = { sum ->
                finishTrackedTransfer(transferTaskId, sum)
                activeTransfer = null
                activeTransferHandle = null
                statusText = when {
                    sum.cancelled -> "Đã hủy nhập ${src.name}"
                    sum.fail == 0 -> "Đã nhập ${src.name} vào Termux"
                    else -> "Lỗi nhập: ${sum.firstErr}"
                }
            }
        )
    }


    val activeTermuxTreeUri = LocalTermuxSaf.current.treeUri

    fun recordRecentDocument(src: DocSource) {
        val item = when (src) {
            is DocSource.Local -> RecentHomeItem(
                zone = MediaZone.LOCAL,
                type = "DOCUMENT",
                name = src.displayName,
                path = src.file.absolutePath,
                size = src.file.length(),
                modifiedAt = src.file.lastModified()
            )
            is DocSource.Saf -> RecentHomeItem(
                zone = MediaZone.TERMUX,
                type = "DOCUMENT",
                name = src.displayName,
                path = "",
                uri = src.uri.toString(),
                treeUri = activeTermuxTreeUri?.toString(),
                parentDocumentId = src.parentDocumentId,
                size = src.size
            )
            is DocSource.Deep -> RecentHomeItem(
                zone = MediaZone.DEEP,
                type = "DOCUMENT",
                name = src.displayName,
                path = src.path,
                size = src.size
            )
        }
        persistRecentHomeFile(item)
    }

    fun recordRecentMedia(target: FileItem) {
        val item = RecentHomeItem(
            zone = target.zone,
            type = "MEDIA",
            name = target.name,
            path = when (target.zone) {
                MediaZone.LOCAL -> target.path
                MediaZone.TERMUX -> ""
                MediaZone.DEEP -> target.deepPath ?: target.path
            },
            uri = target.uri?.toString(),
            treeUri = target.treeUri?.toString()
                ?: if (target.zone == MediaZone.TERMUX) activeTermuxTreeUri?.toString() else null,
            parentDocumentId = target.parentDocumentId,
            size = target.size,
            modifiedAt = target.lastModified
        )
        persistRecentHomeFile(item)
    }

    fun openDocumentSmart(src: DocSource) {
        recordRecentDocument(src)
        if (!src.forceTextEditor && WebRunnerEngine.isHtmlFile(src.displayName)) {
            when (src) {
                is DocSource.Local -> {
                    val parent = src.file.parentFile ?: root
                    webSession = WebSession.LocalDir(parent, src.file.name, src.file.name)
                    return
                }
                is DocSource.Saf -> {
                    val parentDocId = src.parentDocumentId
                    if (parentDocId.isNullOrEmpty()) {
                        statusText = "Không thể mở HTML SAF: thiếu parentDocumentId"
                        return
                    }
                    webSession = WebSession.SafProject(
                        treeUri = activeTermuxTreeUri,
                        entryUri = src.uri,
                        entryName = src.name,
                        parentDocId = parentDocId,
                        title = src.name
                    )
                    return
                }
                is DocSource.Deep -> {
                    val parent = File(src.path).parent ?: "/storage/emulated/0/Android/data"
                    webSession = WebSession.DeepDir(parent, src.name, src.name)
                    return
                }
            }
        }
        DocumentEditorActivity.launch(context, src)
    }

    fun openMedia(target: FileItem, pool: List<FileItem>) {
        val kind = FileOps.mediaKindOf(target.file) ?: return
        if (target.zone != MediaZone.LOCAL && target.uri == null) {
            statusText = "Thiếu URI truy cập media ${target.zone.label}"
            return
        }

        recordRecentMedia(target)

        val sameKind = pool.filter {
            it.zone == target.zone &&
                FileOps.mediaKindOf(it.file) == kind &&
                (it.zone == MediaZone.LOCAL || it.uri != null)
        }
        val list = if (sameKind.isNotEmpty()) sameKind else listOf(target)
        val idx = list.indexOfFirst { it.path == target.path }.coerceAtLeast(0)
        val uriMap = list.mapNotNull { item ->
            item.uri?.let { uri -> item.path to uri }
        }.toMap()

        mediaSession = MediaViewerSession(
            kind = kind,
            items = list,
            initialIndex = idx,
            uriMap = uriMap
        )
    }

    fun openRecentHomeItem(item: RecentHomeItem) {
        when (item.zone) {
            MediaZone.LOCAL -> {
                val file = File(item.path)
                if (!file.exists()) {
                    statusText = "Tệp LOCAL không còn tồn tại: ${item.name}"
                    return
                }
                if (item.type == "MEDIA") {
                    val target = FileItem(
                        file, item.name, file.absolutePath, false,
                        item.size, item.modifiedAt, MediaZone.LOCAL
                    )
                    openMedia(target, listOf(target))
                } else {
                    openDocumentSmart(DocSource.Local(file))
                }
            }

            MediaZone.TERMUX -> {
                val activeTree = activeTermuxTreeUri?.toString()
                if (item.uri.isNullOrBlank() ||
                    item.treeUri.isNullOrBlank() ||
                    activeTree != item.treeUri
                ) {
                    statusText = "SAF scope đã đổi hoặc không còn quyền; không mở Recent TERMUX."
                    return
                }
                val uri = Uri.parse(item.uri)
                val tree = Uri.parse(item.treeUri)
                if (item.type == "MEDIA") {
                    val fakeFile = File("/termux/${item.name}")
                    val target = FileItem(
                        fakeFile, item.name, fakeFile.path, false,
                        item.size, item.modifiedAt, MediaZone.TERMUX,
                        uri = uri, treeUri = tree,
                        parentDocumentId = item.parentDocumentId
                    )
                    openMedia(target, listOf(target))
                } else {
                    openDocumentSmart(
                        DocSource.Saf(
                            uri = uri,
                            name = item.name,
                            size = item.size,
                            parentDocumentId = item.parentDocumentId
                        )
                    )
                }
            }

            MediaZone.DEEP -> {
                if (!deepConnected) {
                    statusText = "DEEP Bridge chưa kết nối; không mở Recent DEEP."
                    mode = ViewMode.DEEP
                    return
                }
                if (item.path.isBlank()) {
                    statusText = "Recent DEEP thiếu đường dẫn nguồn."
                    return
                }
                if (item.type == "MEDIA") {
                    val file = File(item.path)
                    val target = FileItem(
                        file, item.name, item.path, false,
                        item.size, item.modifiedAt, MediaZone.DEEP,
                        uri = DeepBridgeProto.mediaUriForPath(item.path),
                        deepPath = item.path
                    )
                    openMedia(target, listOf(target))
                } else {
                    openDocumentSmart(
                        DocSource.Deep(
                            path = item.path,
                            name = item.name,
                            size = item.size
                        )
                    )
                }
            }
        }
    }

    LaunchedEffect(mode) {
        if (mode == ViewMode.HOME) {
            BgRunner.run({ DeepBridgeClient.refreshStatus() }) { state ->
                deepConnected = state.connected
            }
        }
    }

    LaunchedEffect(sortOrder) {
        rangeAnchors = emptyList()
        singlePane = singlePane.copy(items = FileOps.sortItems(singlePane.items, sortOrder, foldersFirst = true))
        leftPane = leftPane.copy(items = FileOps.sortItems(leftPane.items, sortOrder, foldersFirst = true))
        rightPane = rightPane.copy(items = FileOps.sortItems(rightPane.items, sortOrder, foldersFirst = true))
        categoryItems = FileOps.sortItems(categoryItems, sortOrder, foldersFirst = false)
        if (hasStoragePerm && (sortOrder == SortOrder.NEWEST || sortOrder == SortOrder.OLDEST)) {
            if (mode == ViewMode.SINGLE) loadSingle(singlePane.dir, silent = true)
            if (mode == ViewMode.DUAL) {
                loadDual(0, leftPane.dir, silent = true)
                loadDual(1, rightPane.dir, silent = true)
            }
        }
    }

    LaunchedEffect(hasStoragePerm, showHidden, mode) {
        if (hasStoragePerm) {
            when (mode) {
                ViewMode.SINGLE -> loadSingle(singlePane.dir)
                ViewMode.DUAL -> {
                    loadDual(0, leftPane.dir)
                    loadDual(1, rightPane.dir)
                }
                else -> Unit
            }
        }
    }

    BackHandler(enabled = selectedPaths.isNotEmpty() || showPermissionDashboard || showTransferCenter || mode != ViewMode.HOME) {
        if (showTransferCenter) {
            showTransferCenter = false
            return@BackHandler
        }
        if (showPermissionDashboard) {
            showPermissionDashboard = false
            return@BackHandler
        }
        if (selectedPaths.isNotEmpty()) {
            selectedPaths = emptySet()
            rangeAnchors = emptyList()
            return@BackHandler
        }
        when (mode) {
            ViewMode.SINGLE -> {
                val parent = singlePane.dir.parentFile
                if (parent != null && singlePane.dir.path != root.path && parent.canRead()) {
                    loadSingle(parent)
                } else {
                    mode = ViewMode.HOME
                }
            }
            ViewMode.MEDIA_LOCAL, ViewMode.MEDIA_TERMUX, ViewMode.MEDIA_DEEP -> {
                if (selectedCategoryFolder != null) {
                    selectedCategoryFolder = null
                } else {
                    mode = ViewMode.HOME
                }
            }
            ViewMode.DUAL -> {
                val cur = if (activeDualSide == 0) leftPane.dir else rightPane.dir
                val parent = cur.parentFile
                if (parent != null && cur.path != root.path && parent.canRead()) {
                    loadDual(activeDualSide, parent)
                } else {
                    mode = ViewMode.HOME
                }
            }
            ViewMode.TERMUX -> {
                val handled = termuxBackHandler?.invoke() ?: false
                if (!handled) mode = ViewMode.HOME
            }
            ViewMode.DEEP -> {
                val handled = deepBackHandler?.invoke() ?: false
                if (!handled) mode = ViewMode.HOME
            }
            ViewMode.WHITELIST -> {
                val handled = whitelistBackHandler?.invoke() ?: false
                if (!handled) mode = ViewMode.HOME
            }
            ViewMode.SEARCH -> {
                val handled = searchBackHandler?.invoke() ?: false
                if (!handled) mode = if (searchPrevMode == ViewMode.SEARCH) ViewMode.HOME else searchPrevMode
            }
            ViewMode.ANALYZER -> {
                val handled = analyzerBackHandler?.invoke() ?: false
                if (!handled) mode = ViewMode.HOME
            }
            ViewMode.AI_HUB -> {
                mode = ViewMode.HOME
            }
            ViewMode.HOME -> Unit
        }
    }

    CompositionLocalProvider(
        LocalMediaOpener provides { item, pool -> openMedia(item, pool) },
        LocalSortOrder provides sortOrder,
        LocalDocOpener provides { src -> openDocumentSmart(src) },
        LocalArchiveOpener provides { f -> archiveBrowseFile = f },
        LocalFileSelection provides FileSelectionController(
            selectedPaths = selectedPaths,
            onToggle = { toggleSelect(it) }
        ),
        LocalClipboardActions provides ClipboardActions(
            copyOne = { fileItemToClipboardItem(it)?.let { ci -> putClipboardItems(ClipboardMode.COPY, listOf(ci)) } },
            cutOne = { fileItemToClipboardItem(it)?.let { ci -> putClipboardItems(ClipboardMode.CUT, listOf(ci)) } },
            selectOne = {
                selectedPaths = setOf(it.path)
                rangeAnchors = listOf(it.path)
            },
            addWhitelistOne = {
                fileItemToWhitelistItem(it)?.let { wi -> addToWhitelist(listOf(wi)) }
            }
        )
    ) {
    val transferBackdropBlur by animateDpAsState(
        targetValue = if (activeTransfer != null) 12.dp else 0.dp,
        animationSpec = tween(220),
        label = "transfer_backdrop_blur"
    )
    Box(modifier = Modifier.fillMaxSize()) {
    if (showBatchDeleteConfirm && selectedPaths.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            containerColor = CardDark,
            titleContentColor = TextMain,
            textContentColor = Color(0xFFCBD5E1),
            title = { Text("Xóa ${selectedPaths.size} mục đã chọn?") },
            text = { Text("Xóa vĩnh viễn ${selectedPaths.size} tệp/thư mục đang chọn? Thao tác này không thể hoàn tác.") },
            confirmButton = {
                TextButton(onClick = {
                    showBatchDeleteConfirm = false
                    deleteSelectedBatch()
                }) { Text("Xóa hết", color = DangerRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text("Hủy", color = TextSub) }
            }
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(if (transferBackdropBlur > 0.5.dp) Modifier.blur(transferBackdropBlur) else Modifier)
            .obsidianBackdrop()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Top Header: Menu 3 gạch bên trái + Tiêu đề + Menu 3 chấm bên phải
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    ModeChip("☰", showNavMenu) { showNavMenu = true }
                    DropdownMenu(
                        expanded = showNavMenu,
                        onDismissRequest = { showNavMenu = false },
                        modifier = Modifier.background(CardDark)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.HOME) "✓ Trang chủ" else "Trang chủ",
                                    color = if (mode == ViewMode.HOME) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.HOME
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.SINGLE && singlePane.dir.path == root.path) "✓ Bộ nhớ chính" else "Bộ nhớ chính",
                                    color = if (mode == ViewMode.SINGLE && singlePane.dir.path == root.path) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.SINGLE
                                loadSingle(root)
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.SINGLE && singlePane.dir.path == dlDir.path) "✓ Tải xuống" else "Tải xuống",
                                    color = if (mode == ViewMode.SINGLE && singlePane.dir.path == dlDir.path) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.SINGLE
                                loadSingle(dlDir)
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.DUAL) "✓ 2 cửa sổ" else "2 cửa sổ",
                                    color = if (mode == ViewMode.DUAL) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.DUAL
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.TERMUX) "✓ Termux ~/" else "Termux ~/",
                                    color = if (mode == ViewMode.TERMUX) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.TERMUX
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.DEEP) "✓ Vùng sâu (data/obb)" else "Vùng sâu (data/obb)",
                                    color = if (mode == ViewMode.DEEP) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.DEEP
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.SEARCH) "✓ Tìm kiếm xuyên 3 vùng" else "Tìm kiếm xuyên 3 vùng",
                                    color = if (mode == ViewMode.SEARCH) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                if (mode != ViewMode.SEARCH) {
                                    searchPrevMode = mode
                                    searchContextTarget = captureCurrentSearchContext()
                                }
                                searchInitialScope = SearchScope.ALL_ZONES
                                mode = ViewMode.SEARCH
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.WHITELIST) "✓ Rổ trắng (${whitelist.size})" else "Rổ trắng (${whitelist.size})",
                                    color = if (mode == ViewMode.WHITELIST) Color(0xFF34D399) else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.WHITELIST
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.ANALYZER) "✓ Phân tích dung lượng & Dọn rác" else "Phân tích dung lượng & Dọn rác",
                                    color = if (mode == ViewMode.ANALYZER) AccentBlue else Color(0xFFFBBF24),
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                selectedPaths = emptySet()
                                rangeAnchors = emptyList()
                                mode = ViewMode.ANALYZER
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (mode == ViewMode.AI_HUB) "✓ 🧠 Mô hình AI & Khung hình" else "🧠 Mô hình AI & Khung hình",
                                    color = if (mode == ViewMode.AI_HUB) AccentBlue else Color(0xFFF472B6),
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mode = ViewMode.AI_HUB
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (showPermissionDashboard) "✓ 🔐 Quyền & kết nối" else "🔐 Quyền & kết nối",
                                    color = if (showPermissionDashboard) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                showPermissionDashboard = true
                                onRefreshPermissions()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "🎛 Xưởng Đa Phương Tiện",
                                    color = FmTheme.c.accentGold,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                mediaStudioReq = emptyList<File>() to MediaStudioTab.EXTRACT_MP3
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "💾 Sao lưu / Khôi phục DB",
                                    color = Color(0xFF34D399),
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                showDataBackupDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "Mở theo mặc định (Cài đặt)",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showNavMenu = false
                                onOpenDefaultAppSettings()
                            }
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (mode != ViewMode.HOME) CardAlt.copy(alpha = 0.65f) else Color.Transparent)
                        .clickable {
                            selectedPaths = emptySet()
                            rangeAnchors = emptyList()
                            selectedCategoryFolder = null
                            showNavMenu = false
                            mode = ViewMode.HOME
                            onRefreshStorage()
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Canvas(modifier = Modifier.size(28.dp)) {
                        val w = size.width
                        val h = size.height
                        drawRoundRect(
                            color = Color(0xFF1E293B),
                            topLeft = Offset(w * 0.06f, h * 0.14f),
                            size = Size(w * 0.44f, h * 0.24f),
                            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f)
                        )
                        drawRoundRect(
                            color = Color(0xFF1E293B),
                            topLeft = Offset(w * 0.06f, h * 0.24f),
                            size = Size(w * 0.88f, h * 0.66f),
                            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f)
                        )
                        drawRoundRect(
                            color = FmTheme.c.accent,
                            topLeft = Offset(w * 0.14f, h * 0.38f),
                            size = Size(w * 0.72f, h * 0.44f),
                            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f)
                        )
                    }
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        Text(
                            text = "Local FM",
                            color = TextMain,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val verCtx = LocalContext.current
                        val appVersionLabel = remember(verCtx) {
                            "v" + (runCatching {
                                verCtx.packageManager.getPackageInfo(verCtx.packageName, 0).versionName
                            }.getOrNull() ?: "")
                        }
                        Text(
                            text = appVersionLabel,
                            color = AccentBlue,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModeChip(
                    label = "🔍",
                    selected = (mode == ViewMode.SEARCH)
                ) {
                    if (mode == ViewMode.SEARCH) {
                        mode = if (searchPrevMode == ViewMode.SEARCH) ViewMode.HOME else searchPrevMode
                    } else {
                        searchPrevMode = mode
                        searchContextTarget = captureCurrentSearchContext()
                        searchInitialScope = SearchScope.ALL_ZONES
                        mode = ViewMode.SEARCH
                    }
                }
                ModeChip(
                    label = if (whitelist.isNotEmpty()) "Rổ (${whitelist.size})" else "Rổ",
                    selected = (mode == ViewMode.WHITELIST || whitelist.isNotEmpty())
                ) {
                    mode = ViewMode.WHITELIST
                }
                Box {
                    ModeChip("⋮", showMoreMenu) { showMoreMenu = true }
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                        modifier = Modifier.background(CardDark)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "⊞ Kiểu xem: ${currentDisplayMode.shortLabel}",
                                    color = TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showMoreMenu = false
                                showDisplayDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                val sortLbl = if (mode == ViewMode.SEARCH && searchUseRelevanceSort) "Độ khớp" else sortOrder.shortLabel
                                Text(
                                    "↕ Sắp xếp: $sortLbl",
                                    color = TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showMoreMenu = false
                                showSortDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (showHidden) "✓ Hiện tệp ẩn: BẬT" else "Hiện tệp ẩn: TẮT",
                                    color = if (showHidden) AccentBlue else TextMain,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showMoreMenu = false
                                showHidden = !showHidden
                                statusText = if (showHidden) "Đã bật hiện tệp ẩn" else "Đã tắt hiện tệp ẩn"
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "✦ Giao diện: ${FmTheme.mode.shortLabel}",
                                    color = FmTheme.c.accentGold,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                            },
                            onClick = {
                                showMoreMenu = false
                                val next = FmTheme.toggle(context)
                                statusText = "Đã chuyển giao diện: ${next.label}"
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text("📋 Lịch sử tác vụ", color = TextMain, fontSize = 13.sp)
                            },
                            onClick = {
                                showMoreMenu = false
                                showPermissionDashboard = false
                                showTransferCenter = true
                                statusText = "Đã mở lịch sử tác vụ"
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text("↻ Làm mới", color = TextMain, fontSize = 13.sp)
                            },
                            onClick = {
                                showMoreMenu = false
                                refreshVisible()
                                statusText = "Đã làm mới danh sách"
                            }
                        )
                    }
                }
            }
        }

        // Điều hướng theo ngữ cảnh: vùng Explorer / Media / nhóm Tools.
        if (!showTransferCenter) {
            when {
                mode == ViewMode.SINGLE || mode == ViewMode.DUAL || mode == ViewMode.TERMUX || mode == ViewMode.DEEP -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ModeChip("LOCAL", mode == ViewMode.SINGLE || mode == ViewMode.DUAL) {
                            showPermissionDashboard = false
                            mode = ViewMode.SINGLE
                            loadSingle(root)
                        }
                        ModeChip("TERMUX", mode == ViewMode.TERMUX) {
                            showPermissionDashboard = false
                            mode = ViewMode.TERMUX
                        }
                        ModeChip("DEEP", mode == ViewMode.DEEP) {
                            showPermissionDashboard = false
                            mode = ViewMode.DEEP
                        }
                        ModeChip("Hai ngăn", mode == ViewMode.DUAL) {
                            showPermissionDashboard = false
                            mode = ViewMode.DUAL
                        }
                    }
                }
                mode.isMediaPage() -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ModeChip("LOCAL", activeMediaZone == MediaZone.LOCAL) {
                            activeCategory?.let {
                                loadCategory(it, MediaZone.LOCAL, termuxTreeUri = termuxTreeUri, deepConnected = deepConnected)
                            }
                        }
                        ModeChip("TERMUX", activeMediaZone == MediaZone.TERMUX) {
                            activeCategory?.let {
                                loadCategory(it, MediaZone.TERMUX, termuxTreeUri = termuxTreeUri, deepConnected = deepConnected)
                            }
                        }
                        ModeChip("DEEP", activeMediaZone == MediaZone.DEEP) {
                            activeCategory?.let {
                                loadCategory(it, MediaZone.DEEP, termuxTreeUri = termuxTreeUri, deepConnected = deepConnected)
                            }
                        }
                        ModeChip(
                            label = "${activeCategory?.label ?: "Đa phương tiện"} ▾",
                            selected = true
                        ) {
                            mediaZonePicker = activeMediaZone
                        }
                    }
                }
                mode == ViewMode.AI_HUB || mode == ViewMode.ANALYZER || mode == ViewMode.WHITELIST || showPermissionDashboard -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ModeChip("Trung tâm AI", mode == ViewMode.AI_HUB) {
                            showPermissionDashboard = false
                            mode = ViewMode.AI_HUB
                        }
                        ModeChip("Phân tích", mode == ViewMode.ANALYZER) {
                            showPermissionDashboard = false
                            mode = ViewMode.ANALYZER
                        }
                        ModeChip("Rổ trắng", mode == ViewMode.WHITELIST) {
                            showPermissionDashboard = false
                            mode = ViewMode.WHITELIST
                        }
                        ModeChip("Quyền & kết nối", showPermissionDashboard) {
                            showPermissionDashboard = true
                            onRefreshPermissions()
                        }
                        ModeChip("Xưởng đa phương tiện", false) {
                            showPermissionDashboard = false
                            mediaStudioReq = emptyList<File>() to MediaStudioTab.EXTRACT_MP3
                        }
                        ModeChip("Sao lưu", false) {
                            showPermissionDashboard = false
                            showDataBackupDialog = true
                        }
                        ModeChip("Cài đặt", false) {
                            onOpenDefaultAppSettings()
                        }
                    }
                }
            }
        }

        // Thanh thao tác Chọn nhiều (hiện khi nhấn giữ để tích chọn)
        if (selectedPaths.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(FmTheme.c.selectionBg)
                    .border(1.dp, AccentBlue, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Đã chọn ${selectedPaths.size} mục",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (rangeAnchors.size >= 2) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(FmTheme.c.accentCrimson)
                                    .clickable { selectRangeVisible() }
                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                Text("Đoạn", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        SmallBtn("Hết") { selectAllVisible() }
                        SmallBtn("✕") {
                            selectedPaths = emptySet()
                            rangeAnchors = emptyList()
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SmallBtn("Chép") {
                        val ci = resolveSelectedFileItems().mapNotNull { fileItemToClipboardItem(it) }
                        if (ci.isNotEmpty()) putClipboardItems(ClipboardMode.COPY, ci)
                    }
                    SmallBtn("Cắt") {
                        val ci = resolveSelectedFileItems().mapNotNull { fileItemToClipboardItem(it) }
                        if (ci.isNotEmpty()) putClipboardItems(ClipboardMode.CUT, ci)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF991B1B))
                            .clickable { showBatchDeleteConfirm = true }
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text("🗑 Xóa", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    val selectedZoneItems = resolveSelectedFileItems()
                    val localSelectedFiles = selectedZoneItems.filter { it.zone == MediaZone.LOCAL }.map { it.file }.filter { FileOps.existsNoFollow(it) }
                    if (localSelectedFiles.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF0369A1))
                                .clickable {
                                    compressTargets = localSelectedFiles
                                    selectedPaths = emptySet()
                                    rangeAnchors = emptyList()
                                }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        ) {
                            Text("📦 Nén", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    val selMedia = localSelectedFiles.filter { MediaStudioEngine.isSupported(it) }
                    if (selMedia.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(FmTheme.c.accentCrimson)
                                .clickable {
                                    val tab = if (selMedia.size >= 2) MediaStudioTab.MERGE else MediaStudioTab.EXTRACT_MP3
                                    mediaStudioReq = selMedia to tab
                                    selectedPaths = emptySet()
                                    rangeAnchors = emptyList()
                                }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        ) {
                            Text("🎛 Xưởng", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF6D28D9))
                            .clickable {
                                val ts = selectedZoneItems.mapNotNull { fileItemToSearchTarget(it) }
                                addSearchTargets(ts)
                                selectedPaths = emptySet()
                                rangeAnchors = emptyList()
                            }
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text("+ Đích", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF047857))
                            .clickable {
                                val wls = selectedZoneItems.mapNotNull { fileItemToWhitelistItem(it) }
                                addToWhitelist(wls)
                                selectedPaths = emptySet()
                                rangeAnchors = emptyList()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("+ Rổ trắng", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }

                }
            }
        }

        // Thanh Khay nhớ tạm (Dán vào thư mục đang mở hoặc Trái/Phải ở chế độ 2 cửa sổ)
        clipboard?.let { clip ->
            val verb = if (clip.mode == ClipboardMode.COPY) "Chép" else "Cắt"
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(FmTheme.c.surface)
                    .border(1.dp, Color(0xFF34D399), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val hasSaf = clip.items.any { it is ClipboardItem.Saf }
                    val hasLocal = clip.items.any { it is ClipboardItem.Local }
                    val hasDeep = clip.items.any { it is ClipboardItem.Deep }
                    val srcTag = when {
                        hasDeep && (hasLocal || hasSaf) -> " (nhiều vùng)"
                        hasDeep -> " (vùng sâu)"
                        hasSaf && hasLocal -> " (máy + ~/)"
                        hasSaf -> " (từ ~/)"
                        else -> ""
                    }
                    Text(
                        text = "Khay nhớ: $verb ${clip.items.size} mục$srcTag",
                        color = Color(0xFF34D399),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        when (mode) {
                            ViewMode.SINGLE -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xFF059669))
                                        .clickable { pasteClipboardTo(singlePane.dir) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text("Dán vào đây", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            ViewMode.DUAL -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xFF059669))
                                        .clickable { pasteClipboardTo(leftPane.dir) }
                                        .padding(horizontal = 7.dp, vertical = 4.dp)
                                ) {
                                    Text("Dán Trái", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(FmTheme.c.accentCrimson)
                                        .clickable { pasteClipboardTo(rightPane.dir) }
                                        .padding(horizontal = 7.dp, vertical = 4.dp)
                                ) {
                                    Text("Dán Phải", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            ViewMode.MEDIA_LOCAL -> {
                                val selFolder = selectedCategoryFolder
                                if (selFolder != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF059669))
                                            .clickable { pasteClipboardTo(File(selFolder)) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("Dán vào TM này", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            ViewMode.MEDIA_TERMUX, ViewMode.MEDIA_DEEP -> Unit
                            ViewMode.TERMUX -> {
                                val dst = termuxPasteDest
                                if (dst != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF059669))
                                            .clickable { pasteClipboardToSaf(dst) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("Dán vào ~/", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            ViewMode.DEEP -> {
                                val dst = deepPasteDest
                                if (dst != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF059669))
                                            .clickable { pasteClipboardToDeep(dst) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("Dán vùng sâu", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            else -> Unit
                        }
                        SmallBtn("✕") { clipboard = null }
                    }
                }
            }
        }

        if (!hasStoragePerm) {
            PermissionBanner(onRequestPermission)
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (showTransferCenter) {
                TransferCenterPanel(
                    progress = activeTransfer,
                    clipboardCount = clipboard?.items?.size ?: 0,
                    history = transferHistory,
                    historyWarning = transferHistoryWarning,
                    onCancel = { cancelTrackedTransfer() }
                )
            } else {
            when (mode) {
                ViewMode.HOME -> HomeDashboard(
                    storage = storage,
                    localReady = hasStoragePerm,
                    termuxStatus = termuxProviderState,
                    termuxDetail = termuxProviderDetail,
                    deepConnected = deepConnected,
                    onRequestPermission = onRequestPermission,
                    whitelistCount = whitelist.size,
                    onOpenAnalyzer = {
                        selectedPaths = emptySet()
                        rangeAnchors = emptyList()
                        mode = ViewMode.ANALYZER
                    },
                    onOpenStorage = {
                        mode = ViewMode.SINGLE
                        loadSingle(root)
                    },
                    onOpenDownload = {
                        mode = ViewMode.SINGLE
                        loadSingle(dlDir)
                    },
                    onOpenCategory = { cat, zone ->
                        selectedCategoryFolder = null
                        FileOps.invalidateCategoryCache()
                                                loadCategory(cat, zone, termuxTreeUri = termuxTreeUri, deepConnected = deepConnected)
                    },
                    onPickMediaZone = { mediaZonePicker = it },
                    onOpenTermux = { mode = ViewMode.TERMUX },
                    onOpenDeep = { mode = ViewMode.DEEP },
                    onOpenDual = { mode = ViewMode.DUAL },
                    onOpenWhitelist = { mode = ViewMode.WHITELIST },
                    onOpenAiHub = { mode = ViewMode.AI_HUB },
                    onOpenArchives = {
                        searchPrevMode = ViewMode.HOME
                        searchContextTarget = captureCurrentSearchContext()
                        searchInitialScope = SearchScope.ALL_ZONES
                        mode = ViewMode.SEARCH
                        statusText = "Gõ .zip / .7z / .tar để lọc nhanh gói nén"
                    }
                )

                ViewMode.SINGLE -> SinglePaneView(
                    pane = singlePane,
                    rootPath = root.path,
                    displayMode = listDisplayMode,
                    showHidden = showHidden,
                    metaVersion = metaVersion,
                    onPinchZoom = { applyPinchZoom(it) },
                    onNavigate = { loadSingle(it) },
                    onRefresh = { loadSingle(singlePane.dir) },
                    onNewFolder = { createFolderParent = singlePane.dir },
                    onOpenDualHere = {
                        leftPane = leftPane.copy(dir = singlePane.dir)
                        mode = ViewMode.DUAL
                    },
                    onOpenMedia = { item -> openMedia(item, singlePane.items) },
                    onItemAction = { item ->
                        actionItem = item
                        actionSourceSide = null
                    }
                )

                ViewMode.MEDIA_LOCAL, ViewMode.MEDIA_TERMUX, ViewMode.MEDIA_DEEP -> CategoryAlbumView(
                    category = activeCategory ?: MediaCategory.IMAGES,
                    zone = activeMediaZone,
                    items = categoryItems,
                    recentMedia = recentHomeFiles.filter { it.zone == activeMediaZone && it.type == "MEDIA" },
                    onOpenRecentMedia = { openRecentHomeItem(it) },
                    loading = categoryLoading,
                    error = categoryError,
                    notice = categoryNotice,
                    rootPath = when (activeMediaZone) {
                        MediaZone.LOCAL -> root.path
                        MediaZone.TERMUX -> "~"
                        MediaZone.DEEP -> ""
                    },
                    selectedFolder = selectedCategoryFolder,
                    displayMode = currentDisplayMode,
                    showHidden = showHidden,
                    metaVersion = metaVersion,
                    onSelectFolder = { selectedCategoryFolder = it },
                    onClearFolder = { selectedCategoryFolder = null },
                    onBackHome = {
                        selectedCategoryFolder = null
                        mode = ViewMode.HOME
                    },
                    onRefresh = {
                        FileOps.invalidateCategoryCache()
                        UnifiedIndexSync.invalidateMediaScanCache()
                        activeCategory?.let { loadCategory(it, activeMediaZone, termuxTreeUri = termuxTreeUri, deepConnected = deepConnected) }
                    },
                    onPinchZoom = { applyPinchZoom(it) },
                    onItemOpen = { item, folderPool ->
                        when {
                            FileOps.mediaKindOf(item.file) != null ->
                                openMedia(item, folderPool)

                            item.zone == MediaZone.LOCAL && ArchiveEngine.isArchiveFile(item.name) ->
                                archiveBrowseFile = item.file

                            item.zone == MediaZone.LOCAL && DocumentStudio.isDocument(item.name) ->
                                openDocumentSmart(DocSource.Local(item.file))

                            else -> {
                                actionItem = item
                                actionSourceSide = null
                            }
                        }
                    },
                    onItemAction = { item ->
                        actionItem = item
                        actionSourceSide = null
                    }
                )

                ViewMode.TERMUX -> TermuxSafBrowser(
                    initialSearchTreeUri = pendingSearchSafTarget?.first,
                    initialSearchTarget = pendingSearchSafTarget?.second,
                    onSearchTargetConsumed = { docId ->
                        if (pendingSearchSafTarget?.second?.docId == docId) {
                            pendingSearchSafTarget = null
                        }
                    },
                    onOpenDual = { mode = ViewMode.DUAL },
                    rootLocalDir = root,
                    downloadDir = dlDir,
                    currentLocalDir = singlePane.dir,
                    showHidden = showHidden,
                    sortOrder = sortOrder,
                    displayMode = listDisplayMode,
                    metaVersion = metaVersion,
                    onPinchZoom = { applyPinchZoom(it) },
                    onBackHome = { mode = ViewMode.HOME },
                    onRegisterBack = { termuxBackHandler = it },
                    onStatus = { statusText = it },
                    onOpenMediaSession = { mediaSession = it },
                    onPutClipboard = { cm, list -> putClipboardItems(cm, list) },
                    onDestChanged = { termuxPasteDest = it },
                    onSafDeleted = { pruneSafClipboard(it) },
                    onDeleteSafBatch = { targets, after -> deleteSafItemsWithUi(targets, after) },
                    onExportSafItem = { u, sItem, dDir -> exportSafItemWithUi(u, sItem, dDir) },
                    onImportLocalItem = { u, pId, f, after -> importLocalToSafWithUi(u, pId, f, after) },
                    onOpenDocument = { openDocumentSmart(it) },
                    onAddWhitelist = { addToWhitelist(it) },
                    onAddSearchTargets = { addSearchTargets(it) }
                )

                ViewMode.DEEP -> DeepStorageBrowser(
                    initialSearchPath = pendingSearchDeepPath,
                    onSearchTargetConsumed = { path ->
                        if (pendingSearchDeepPath == path) {
                            pendingSearchDeepPath = null
                        }
                    },
                    onOpenDual = { mode = ViewMode.DUAL },
                    showHidden = showHidden,
                    sortOrder = sortOrder,
                    displayMode = listDisplayMode,
                    reloadTrigger = deepReloadTrigger,
                    metaVersion = metaVersion,
                    onPinchZoom = { applyPinchZoom(it) },
                    onBackHome = { mode = ViewMode.HOME },
                    onRegisterBack = { deepBackHandler = it },
                    onStatus = { statusText = it },
                    onPutClipboard = { cm, list -> putClipboardItems(cm, list) },
                    onDestChanged = { deepPasteDest = it },
                    onDeleteDeepBatch = { targets, after -> deleteDeepItemsWithUi(targets, after) },
                    onOpenMediaSession = { mediaSession = it },
                    onOpenDocument = { openDocumentSmart(it) },
                    onAddWhitelist = { addToWhitelist(it) },
                    onAddSearchTargets = { addSearchTargets(it) }
                )

                ViewMode.WHITELIST -> WhitelistScreen(
                    items = whitelist,
                    excludedKeys = whitelistExcludedKeys,
                    rootLocalDir = root,
                    inboxDir = whitelistInboxDir,
                    currentLocalDir = singlePane.dir,
                    displayMode = listDisplayMode,
                    sortOrder = sortOrder,
                    showHidden = showHidden,
                    metaVersion = metaVersion,
                    onChangeInboxDir = { nextInbox ->
                        whitelistInboxDir = nextInbox
                        persistWhitelistState(nextInbox = nextInbox)
                    },
                    onOpenInboxDir = { target ->
                        if (!FileOps.existsNoFollow(target)) target.mkdirs()
                        mode = ViewMode.SINGLE
                        loadSingle(target)
                    },
                    onPinchZoom = { applyPinchZoom(it) },
                    onRemove = { key ->
                        val removedItem = whitelist.firstOrNull { it.key == key }
                        val nextList = whitelist.filterNot { it.key == key }
                        val nextExcluded = if (nextList.isEmpty()) {
                            emptySet()
                        } else if (removedItem?.isDir == true) {
                            val prefix = "${removedItem.pathHint.trimEnd('/')}/"
                            whitelistExcludedKeys.filterNot { k ->
                                val idx = k.indexOf(':')
                                val kp = if (idx >= 0) k.substring(idx + 1) else k
                                kp.startsWith(prefix)
                            }.toSet()
                        } else {
                            whitelistExcludedKeys
                        }
                        whitelist = nextList
                        whitelistExcludedKeys = nextExcluded
                        persistWhitelistState(nextItems = nextList, nextExcluded = nextExcluded)
                        statusText = "Đã gỡ 1 mục khỏi Rổ trắng (còn ${nextList.size})"
                    },
                    onExcludeKeys = { keys ->
                        val nextExcluded = whitelistExcludedKeys + keys
                        whitelistExcludedKeys = nextExcluded
                        persistWhitelistState(nextExcluded = nextExcluded)
                    },
                    onClearExcluded = {
                        whitelistExcludedKeys = emptySet()
                        persistWhitelistState(nextExcluded = emptySet())
                    },
                    onClearAll = {
                        whitelist = emptyList()
                        whitelistExcludedKeys = emptySet()
                        persistWhitelistState(nextItems = emptyList(), nextExcluded = emptySet())
                        statusText = "Đã xóa sạch Rổ trắng"
                    },
                    onBackHome = { mode = ViewMode.HOME },
                    onRegisterBack = { whitelistBackHandler = it },
                    onStatus = { statusText = it },
                    onSearchWhitelist = {
                        val ts = whitelist.map { w ->
                            when (w) {
                                is WhitelistItem.Local -> SearchTarget.LocalPath(w.path, w.isDir, w.name)
                                is WhitelistItem.Saf -> SearchTarget.SafPath(w.treeUri, w.item.docId, w.isDir, w.name)
                                is WhitelistItem.Deep -> SearchTarget.DeepPath(w.path, w.isDir, w.name)
                            }
                        }
                        if (ts.isNotEmpty()) {
                            searchTargets = ts
                            searchPrevMode = ViewMode.WHITELIST
                            searchInitialScope = SearchScope.TARGETS
                            mode = ViewMode.SEARCH
                            statusText = "Đang tìm trong ${ts.size} mục từ Rổ trắng"
                        }
                    }
                )

                ViewMode.SEARCH -> SearchScreen(
                    initialScope = searchInitialScope,
                    rootLocalDir = root,
                    localStartDir = singlePane.dir,
                    termuxTreeUri = LocalTermuxSaf.current.treeUri,
                    termuxStartDocId = termuxPasteDest?.docId,
                    deepStartDir = deepPasteDest?.dirPath ?: "/storage/emulated/0/Android/data",
                    showHidden = showHidden,
                    displayMode = searchDisplayMode,
                    sortOrder = sortOrder,
                    useRelevanceSort = searchUseRelevanceSort,
                    externalReloadTick = searchReloadTick,
                    searchTargets = searchTargets,
                    currentContextTarget = searchContextTarget,
                    whitelistTargets = whitelist.map { w ->
                        when (w) {
                            is WhitelistItem.Local -> SearchTarget.LocalPath(w.path, w.isDir, w.name)
                            is WhitelistItem.Saf -> SearchTarget.SafPath(w.treeUri, w.item.docId, w.isDir, w.name)
                            is WhitelistItem.Deep -> SearchTarget.DeepPath(w.path, w.isDir, w.name)
                        }
                    },
                    onPinchZoom = { applyPinchZoom(it) },
                    onAddSearchTargets = { addSearchTargets(it) },
                    onRemoveSearchTarget = { key -> searchTargets = searchTargets.filterNot { it.key == key } },
                    onClearSearchTargets = {
                        searchTargets = emptyList()
                        statusText = "Đã xóa sạch 🎯 Đích tìm"
                    },
                    onBack = {
                        mode = if (searchPrevMode == ViewMode.SEARCH) ViewMode.HOME else searchPrevMode
                    },
                    onRegisterBack = { searchBackHandler = it },
                    onOpenLocalDir = { dir ->
                        mode = ViewMode.SINGLE
                        loadSingle(dir)
                    },
                    onOpenSafDir = { treeUri, item ->
                        pendingSearchDeepPath = null
                        pendingSearchSafTarget = treeUri to item
                        mode = ViewMode.TERMUX
                    },
                    onOpenDeepDir = { path ->
                        pendingSearchSafTarget = null
                        pendingSearchDeepPath = path
                        mode = ViewMode.DEEP
                    },
                    onOpenLocalFile = { item, pool ->
                        when {
                            FileOps.mediaKindOf(item.file) != null -> openMedia(item, pool)
                            ArchiveEngine.isArchiveFile(item.name) -> archiveBrowseFile = item.file
                            DocumentStudio.isDocument(item.name) -> openDocumentSmart(DocSource.Local(item.file))
                            else -> {
                                actionItem = item
                                actionSourceSide = null
                            }
                        }
                    },
                    onOpenMediaSession = { mediaSession = it },
                    onOpenDocument = { openDocumentSmart(it) },
                    onAddWhitelist = { addToWhitelist(it) },
                    onPutClipboard = { cm, list -> putClipboardItems(cm, list) },
                    onDeleteLocalPaths = { paths, after ->
                        val targets = paths.map { File(it) }
                        if (targets.isNotEmpty() && activeTransfer == null) {
                            val transferTaskId = beginTrackedTransfer()
                            activeTransferHandle = FileTransferEngine.runDeleteLocal(
                                targets = targets,
                                context = context,
                                onProgress = { activeTransfer = it },
                                onBeforeDismiss = {
                                    after()
                                    refreshVisible(silent = true)
                                },
                                onDone = { sum ->
                                    finishTrackedTransfer(transferTaskId, sum)
                                    activeTransfer = null
                                    activeTransferHandle = null
                                    statusText = when {
                                        sum.cancelled -> "Đã hủy xóa (xong ${sum.ok} mục)"
                                        sum.fail == 0 -> "Đã xóa ${sum.ok} mục"
                                        else -> "Xóa xong ${sum.ok}, lỗi ${sum.fail} (${sum.firstErr})"
                                    }
                                    onRefreshStorage()
                                }
                            )
                        }
                    },
                    onDeleteSafItems = { targets, after -> deleteSafItemsWithUi(targets, after) },
                    onDeleteDeepItems = { targets, after -> deleteDeepItemsWithUi(targets, after) },
                    onOpenAiHub = { mode = ViewMode.AI_HUB },
                    onStatus = { statusText = it }
                )

                ViewMode.AI_HUB -> AiModelHubScreen(
                    onBack = { mode = ViewMode.HOME },
                    onOpenModelsFolder = { dir ->
                        mode = ViewMode.SINGLE
                        loadSingle(dir)
                    },
                    onStatus = { statusText = it }
                )

                ViewMode.ANALYZER -> StorageAnalyzerScreen(
                    rootDir = root,
                    termuxTreeUri = LocalTermuxSaf.current.treeUri,
                    deepConnected = deepConnected,
                    onBackHome = { mode = ViewMode.HOME },
                    onRegisterBack = { analyzerBackHandler = it },
                    onOpenLocalDir = { dir ->
                        mode = ViewMode.SINGLE
                        loadSingle(dir)
                    },
                    onOpenLocalFile = { item, pool ->
                        when {
                            FileOps.mediaKindOf(item.file) != null -> openMedia(item, pool)
                            ArchiveEngine.isArchiveFile(item.name) -> archiveBrowseFile = item.file
                            DocumentStudio.isDocument(item.name) -> openDocumentSmart(DocSource.Local(item.file))
                            else -> {
                                actionItem = item
                                actionSourceSide = null
                            }
                        }
                    },
                    onDeleteLocalPaths = { paths, after ->
                        val targets = paths.map { File(it) }
                        if (targets.isNotEmpty() && activeTransfer == null) {
                            val transferTaskId = beginTrackedTransfer()
                            activeTransferHandle = FileTransferEngine.runDeleteLocal(
                                targets = targets,
                                context = context,
                                onProgress = { activeTransfer = it },
                                onBeforeDismiss = {
                                    after()
                                    refreshVisible(silent = true)
                                },
                                onDone = { sum ->
                                    finishTrackedTransfer(transferTaskId, sum)
                                    activeTransfer = null
                                    activeTransferHandle = null
                                    statusText = when {
                                        sum.cancelled -> "Đã hủy xóa (xong ${sum.ok} mục)"
                                        sum.fail == 0 -> "Đã xóa ${sum.ok} mục"
                                        else -> "Xóa xong ${sum.ok}, lỗi ${sum.fail} (${sum.firstErr})"
                                    }
                                    onRefreshStorage()
                                }
                            )
                        }
                    },
                    onDeleteDeepPaths = { paths, after ->
                        val targets = paths.map { p -> DeepItem(p, p.substringAfterLast('/'), true, 0L, 0L, true, true) }
                        deleteDeepItemsWithUi(targets, after)
                    },
                    onRefreshStorage = onRefreshStorage,
                    onStatus = { statusText = it }
                )

                ViewMode.DUAL -> Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DualPaneColumn(
                        title = "TRÁI",
                        pane = leftPane,
                        isActive = activeDualSide == 0,
                        rootPath = root.path,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onActivate = { activeDualSide = 0 },
                        onNavigate = {
                            activeDualSide = 0
                            loadDual(0, it)
                        },
                        onRefresh = { loadDual(0, leftPane.dir) },
                        onNewFolder = {
                            activeDualSide = 0
                            createFolderParent = leftPane.dir
                        },
                        onItemAction = { item ->
                            activeDualSide = 0
                            actionItem = item
                            actionSourceSide = 0
                        }
                    )
                    DualPaneColumn(
                        title = "PHẢI",
                        pane = rightPane,
                        isActive = activeDualSide == 1,
                        rootPath = root.path,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onActivate = { activeDualSide = 1 },
                        onNavigate = {
                            activeDualSide = 1
                            loadDual(1, it)
                        },
                        onRefresh = { loadDual(1, rightPane.dir) },
                        onNewFolder = {
                            activeDualSide = 1
                            createFolderParent = rightPane.dir
                        },
                        onItemAction = { item ->
                            activeDualSide = 1
                            actionItem = item
                            actionSourceSide = 1
                        }
                    )
                }
            }
            }
            if (showPermissionDashboard) {
                PermissionDashboardScreen(
                    modifier = Modifier.fillMaxSize(),
                    hasStoragePerm = hasStoragePerm,
                    termuxTreeUri = LocalTermuxSaf.current.treeUri,
                    termuxRunPermissionGranted = termuxRunPermissionGranted,
                    termuxProbeStatus = termuxProbeStatus,
                    onRequestStorage = onRequestPermission,
                    onConnectSaf = LocalTermuxSaf.current.requestConnect,
                    onRequestRunPermission = onRequestTermuxRunPermission,
                    onProbeRunCommand = onProbeTermuxRunCommand,
                    onOpenTermuxSettings = onOpenTermuxSettings,
                    onOpenTermuxApp = onOpenTermuxApp,
                    onOpenLocalAppSettings = onOpenLocalAppSettings,
                    onRefresh = onRefreshPermissions,
                    onBack = { showPermissionDashboard = false }
                )
            }
        }

        // Global bottom navigation: 5 điểm vào chính.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(CardDark)
                .padding(horizontal = 3.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val navItems = listOf(
                Triple("⌂", "Trang chủ", MainTab.HOME),
                Triple("▤", "Duyệt", MainTab.EXPLORER),
                Triple("▧", "Đa phương tiện", MainTab.MEDIA),
                Triple("⇄", "Chuyển", MainTab.TRANSFER),
                Triple("⚙", "Công cụ", MainTab.TOOLS)
            )
            navItems.forEach { (glyph, label, tab) ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selectedMainTab == tab) CardAlt else Color.Transparent)
                        .clickable {
                            when (tab) {
                                MainTab.HOME -> {
                                    showTransferCenter = false
                                    showPermissionDashboard = false
                                    mode = ViewMode.HOME
                                }
                                MainTab.EXPLORER -> {
                                    showTransferCenter = false
                                    showPermissionDashboard = false
                                    if (mode != ViewMode.SINGLE && mode != ViewMode.DUAL &&
                                        mode != ViewMode.TERMUX && mode != ViewMode.DEEP) {
                                        mode = ViewMode.SINGLE
                                        loadSingle(root)
                                    }
                                }
                                MainTab.MEDIA -> {
                                    showTransferCenter = false
                                    showPermissionDashboard = false
                                    if (!mode.isMediaPage()) showMediaZoneDialog = true
                                }
                                MainTab.TRANSFER -> {
                                    showPermissionDashboard = false
                                    showTransferCenter = true
                                }
                                MainTab.TOOLS -> {
                                    showTransferCenter = false
                                    showPermissionDashboard = false
                                    mode = ViewMode.AI_HUB
                                }
                            }
                        }
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = glyph,
                        color = if (selectedMainTab == tab) AccentBlue else TextSub,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = label,
                        color = if (selectedMainTab == tab) TextMain else TextSub,
                        fontSize = 9.sp,
                        fontWeight = if (selectedMainTab == tab) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }

        // Bottom Status Bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(CardDark)
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Text(
                text = statusText,
                color = Color(0xFFCBD5E1),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    // Lop xem ruot goi nen & hop thoai Nen / Giai nen / Tien do
    archiveBrowseFile?.let { arcFile ->
        ArchiveBrowserOverlay(
            archiveFile = arcFile,
            onClose = { archiveBrowseFile = null },
            onRequestExtract = { f, sel -> extractTarget = f to sel }
        )
    }

    val studioReq = mediaStudioReq
    if (studioReq != null) {
        MediaStudioDialog(
            inputFiles = studioReq.first,
            initialTab = studioReq.second,
            onDismiss = { mediaStudioReq = null },
            onDone = { outFile, msg ->
                mediaStudioReq = null
                statusText = "$msg → ${outFile.name}"
                refreshVisible()
            }
        )
    }

    compressTargets?.let { targets ->
        val destDir = when (mode) {
            ViewMode.SINGLE -> singlePane.dir
            ViewMode.DUAL -> if (activeDualSide == 0) leftPane.dir else rightPane.dir
            else -> targets.firstOrNull()?.parentFile ?: root
        }
        CompressDialog(
            sources = targets,
            defaultDestDir = destDir,
            onDismiss = { compressTargets = null },
            onStart = { outFile, fmt, lv, pwd ->
                compressTargets = null
                archiveHandle = ArchiveEngine.runCompressAsync(
                    sources = targets,
                    outputFile = outFile,
                    format = fmt,
                    level = lv,
                    password = pwd,
                    onProgress = { archiveProgress = it },
                    onDone = { res ->
                        archiveProgress = null
                        archiveHandle = null
                        statusText = res.message
                        refreshVisible(silent = true)
                        onRefreshStorage()
                    }
                )
            }
        )
    }

    extractTarget?.let { (arcFile, selEntries) ->
        ExtractDialog(
            archiveFile = arcFile,
            selectedEntries = selEntries,
            onDismiss = { extractTarget = null },
            onStart = { destDir, pwd, conflictMode ->
                extractTarget = null
                archiveHandle = ArchiveEngine.runExtractAsync(
                    archiveFile = arcFile,
                    destDir = destDir,
                    password = pwd,
                    conflictMode = conflictMode,
                    selectedEntries = selEntries,
                    onProgress = { archiveProgress = it },
                    onDone = { res ->
                        archiveProgress = null
                        archiveHandle = null
                        statusText = res.message
                        refreshVisible(silent = true)
                        onRefreshStorage()
                    }
                )
            }
        )
    }

    archiveProgress?.let { prog ->
        ArchiveProgressDialog(
            progress = prog,
            onCancel = { archiveHandle?.cancel() }
        )
    }

    // Dialog: Action menu (zone-aware for LOCAL / TERMUX / DEEP)
    actionItem?.let { item ->
        val isLocalZone = (item.zone == MediaZone.LOCAL)
        val otherDir = if (isLocalZone) {
            when (actionSourceSide) {
                0 -> rightPane.dir
                1 -> leftPane.dir
                else -> null
            }
        } else null
        val canRunWebApp = isLocalZone && (
            (!item.isDir && (WebRunnerEngine.isHtmlFile(item.name) || WebRunnerEngine.isZipFile(item.name))) ||
                (item.isDir && WebRunnerEngine.hasIndexHtml(item.file))
            )
        val runWebLabel = when {
            item.isDir -> "▶ Chạy WebApp (index.html)"
            WebRunnerEngine.isZipFile(item.name) -> "▶ Chạy gói WebGame (.zip)"
            else -> "▶ Chạy Web / 3D (WebRunner)"
        }
        ItemActionDialog(
            item = item,
            canOpenMedia = (FileOps.mediaKindOf(item.file) != null || item.uri != null),
            canRunWeb = canRunWebApp,
            runWebLabel = runWebLabel,
            otherPaneDir = otherDir,
            showJumpParent = (mode.isMediaPage() && isLocalZone),
            onDismiss = { actionItem = null },
            onRunWeb = {
                actionItem = null
                if (isLocalZone) {
                    webSession = when {
                        item.isDir -> WebSession.LocalDir(item.file, WebRunnerEngine.indexHtmlName(item.file), item.name)
                        WebRunnerEngine.isZipFile(item.name) -> WebSession.ZipArchive(item.file, item.name)
                        else -> WebSession.LocalDir(item.file.parentFile ?: root, item.name, item.name)
                    }
                }
            },
            onOpenDoc = {
                actionItem = null
                val isHtml = WebRunnerEngine.isHtmlFile(item.name)
                val isDoc = DocumentStudio.isDocument(item.name)
                val forceTxt = (!isDoc || isHtml)
                if (isLocalZone) {
                    docSession = DocSource.Local(item.file, forceTextEditor = forceTxt)
                } else {
                    val u = item.uri
                    if (u != null) {
                        docSession = DocSource.Saf(u, item.name, item.size, forceTextEditor = forceTxt, parentDocumentId = item.parentDocumentId)
                    } else {
                        statusText = "Không mở được tài liệu ${item.zone.label}"
                    }
                }
            },
            onBrowseArchive = {
                actionItem = null
                if (isLocalZone) archiveBrowseFile = item.file
            },
            onExtractArchive = {
                actionItem = null
                if (isLocalZone) extractTarget = item.file to null
            },
            onCompressItem = {
                actionItem = null
                if (isLocalZone) compressTargets = listOf(item.file)
            },
            onOpenMediaStudio = { tab ->
                actionItem = null
                if (isLocalZone) mediaStudioReq = listOf(item.file) to tab
            },
            onOpenWithOther = {
                actionItem = null
                if (isLocalZone) openWithOtherApp(item.file)
            },
            onOpenMedia = {
                actionItem = null
                val pool = when (mode) {
                    ViewMode.MEDIA_LOCAL, ViewMode.MEDIA_TERMUX, ViewMode.MEDIA_DEEP -> {
                        val sel = selectedCategoryFolder
                        if (sel != null) categoryItems.filter { (it.file.parent ?: "/") == sel }
                        else categoryItems
                    }
                    ViewMode.SINGLE -> singlePane.items
                    ViewMode.DUAL -> if (actionSourceSide == 1) rightPane.items else leftPane.items
                    ViewMode.HOME, ViewMode.TERMUX, ViewMode.DEEP, ViewMode.WHITELIST,
                    ViewMode.SEARCH, ViewMode.ANALYZER, ViewMode.AI_HUB -> listOf(item)
                }
                openMedia(item, pool)
            },
            onCopyOther = { dest ->
                actionItem = null
                if (isLocalZone) copyOrMoveSingleLocal(item.file, dest, isMove = false)
            },
            onMoveOther = { dest ->
                actionItem = null
                if (isLocalZone) copyOrMoveSingleLocal(item.file, dest, isMove = true)
            },
            onOpenInDual = {
                actionItem = null
                if (isLocalZone) {
                    val parent = item.file.parentFile ?: root
                    leftPane = leftPane.copy(dir = parent)
                    mode = ViewMode.DUAL
                }
            },
            onJumpParent = {
                actionItem = null
                if (isLocalZone) {
                    val parent = item.file.parentFile ?: root
                    mode = ViewMode.SINGLE
                    loadSingle(parent)
                }
            },
            onRename = {
                actionItem = null
                renameTarget = item
            },
            onDelete = {
                actionItem = null
                deleteTarget = item
            },
            onDetails = {
                actionItem = null
                detailTarget = item
            }
        )
    }

    // Chọn vùng dữ liệu trước khi chọn danh mục Media
    if (showMediaZoneDialog) {
        AlertDialog(
            onDismissRequest = { showMediaZoneDialog = false },
            containerColor = CardDark,
            titleContentColor = TextMain,
            textContentColor = Color(0xFFCBD5E1),
            title = { Text("Chọn vùng Media") },
            text = {
                Column {
                    listOf(
                        MediaZone.LOCAL to "LOCAL",
                        MediaZone.TERMUX to "TERMUX",
                        MediaZone.DEEP to "DEEP"
                    ).forEach { (zone, label) ->
                        TextButton(
                            onClick = {
                                showMediaZoneDialog = false
                                activeMediaZone = zone
                                mediaZonePicker = zone
                            }
                        ) {
                            Text(label, color = TextMain)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showMediaZoneDialog = false }) {
                    Text("Đóng", color = TextSub)
                }
            }
        )
    }

    // Dialog: Media zone catalog picker
    mediaZonePicker?.let { zone ->
        AlertDialog(
            onDismissRequest = { mediaZonePicker = null },
            containerColor = CardDark,
            titleContentColor = TextMain,
            textContentColor = Color(0xFFCBD5E1),
            title = { Text("Chọn danh mục ${zone.label}") },
            text = {
                Column {
                    listOf(
                        MediaCategory.IMAGES to "Ảnh",
                        MediaCategory.VIDEOS to "Video",
                        MediaCategory.AUDIO to "Âm thanh",
                        MediaCategory.DOCS to "Tài liệu",
                        MediaCategory.APKS to "APK"
                    ).forEach { (cat, label) ->
                        TextButton(onClick = {
                            mediaZonePicker = null
                            selectedCategoryFolder = null
                            FileOps.invalidateCategoryCache()
                                                        loadCategory(cat, zone, termuxTreeUri = termuxTreeUri, deepConnected = deepConnected)
                        }) { Text(label, color = TextMain) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { mediaZonePicker = null }) { Text("Đóng", color = TextSub) }
            }
        )
    }

    // Dialog: Rename (zone-aware)
    renameTarget?.let { item ->
        InputNameDialog(
            title = "Đổi tên",
            initial = item.name,
            confirmLabel = "Lưu",
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                renameTarget = null
                when (item.zone) {
                    MediaZone.LOCAL -> {
                        BgRunner.run({ FileOps.renameItem(item.file, newName) }) { res ->
                            statusText = res.fold(
                                onSuccess = {
                                    FileOps.scanMediaPaths(context, listOf(item.file.path, it.path))
                                    "Đã đổi tên -> ${it.name}"
                                },
                                onFailure = { "Lỗi đổi tên: ${it.message}" }
                            )
                            refreshVisible()
                        }
                    }
                    MediaZone.TERMUX -> {
                        val u = item.uri
                        if (u == null) {
                            statusText = "Lỗi đổi tên: thiếu URI Termux"
                        } else {
                            val docId = runCatching { DocumentsContract.getDocumentId(u) }.getOrNull() ?: item.path
                            val safObj = SafItem(docId, u, item.name, "application/octet-stream", item.isDir, item.size, item.lastModified, parentDocumentId = item.parentDocumentId)
                            BgRunner.run({ TermuxSafOps.renameItem(context, safObj, newName) }) { res ->
                                statusText = res.fold(
                                    onSuccess = { "Đã đổi tên -> $newName" },
                                    onFailure = { "Lỗi đổi tên: ${it.message}" }
                                )
                                refreshVisible()
                            }
                        }
                    }
                    MediaZone.DEEP -> {
                        BgRunner.run({ DeepBridgeClient.rename(item.path, newName) }) { res ->
                            statusText = res.fold(
                                onSuccess = { "Đã đổi tên -> $newName" },
                                onFailure = { "Lỗi đổi tên: ${it.message}" }
                            )
                            refreshVisible()
                        }
                    }
                }
            }
        )
    }

    // Dialog: Create folder
    createFolderParent?.let { parent ->
        InputNameDialog(
            title = "Tạo thư mục mới",
            initial = "",
            confirmLabel = "Tạo",
            onDismiss = { createFolderParent = null },
            onConfirm = { folderName ->
                createFolderParent = null
                BgRunner.run({ FileOps.createFolder(parent, folderName) }) { res ->
                    statusText = res.fold(
                        onSuccess = { "Đã tạo thư mục: ${it.name}" },
                        onFailure = { "Lỗi tạo thư mục: ${it.message}" }
                    )
                    refreshVisible()
                }
            }
        )
    }

    // Dialog: Delete confirm (zone-aware)
    deleteTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = CardDark,
            titleContentColor = TextMain,
            textContentColor = Color(0xFFCBD5E1),
            title = { Text("Xác nhận xóa") },
            text = {
                Text(
                    "Xóa vĩnh viễn ${if (item.isDir) "thư mục" else "tệp"}:\n${item.name}\n\nĐường dẫn: ${item.path}",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    deleteFileItemsByZone(listOf(item))
                }) {
                    Text("Xóa hẳn", color = DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("Hủy", color = TextSub)
                }
            }
        )
    }

    // Dialog: Details + SHA-256
    detailTarget?.let { item ->
        ItemDetailDialog(
            item = item,
            onDismiss = { detailTarget = null }
        )
    }

    // Dialog: Display Mode
    if (showDisplayDialog) {
        AlertDialog(
            onDismissRequest = { showDisplayDialog = false },
            containerColor = CardDark,
            titleContentColor = TextMain,
            textContentColor = TextMain,
            title = { Text("Chọn kiểu hiển thị") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DisplayMode.entries.forEach { opt ->
                        val active = (opt == currentDisplayMode)
                        ActionRowBtn(
                            label = if (active) "✓ ${opt.label}" else opt.label,
                            textColor = if (active) AccentBlue else TextMain
                        ) {
                            updateDisplayMode(opt)
                            showDisplayDialog = false
                        }
                    }
                    Text(
                        text = "Mẹo: Ở chế độ lưới, banh/chụm 2 ngón tay để phóng to hoặc thu nhỏ ô.",
                        color = TextSub,
                        fontSize = 11.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showDisplayDialog = false }) { Text("Đóng", color = TextSub) }
            }
        )
    }

    // Dialog: Sort Order
    if (showSortDialog) {
        AlertDialog(
            onDismissRequest = { showSortDialog = false },
            containerColor = CardDark,
            titleContentColor = TextMain,
            textContentColor = TextMain,
            title = { Text("Sắp xếp theo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (mode == ViewMode.SEARCH) {
                        ActionRowBtn(
                            label = if (searchUseRelevanceSort) "✓ 🎯 Độ khớp chuẩn (mặc định)" else "🎯 Độ khớp chuẩn (mặc định)",
                            textColor = if (searchUseRelevanceSort) AccentBlue else TextMain
                        ) {
                            searchUseRelevanceSort = true
                            showSortDialog = false
                            statusText = "Đã sắp xếp kết quả theo Độ khớp chuẩn"
                        }
                    }
                    SortOrder.entries.forEach { opt ->
                        val active = (opt == sortOrder) && !(mode == ViewMode.SEARCH && searchUseRelevanceSort)
                        ActionRowBtn(
                            label = if (active) "✓ ${opt.label}" else opt.label,
                            textColor = if (active) AccentBlue else TextMain
                        ) {
                            sortOrder = opt
                            if (mode == ViewMode.SEARCH) searchUseRelevanceSort = false
                            showSortDialog = false
                            statusText = "Đã sắp xếp: ${opt.label}"
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSortDialog = false }) { Text("Đóng", color = TextSub) }
            }
        )
    }

    // Overlay tiến độ cũ được nhường chỗ khi đang xem Transfer Center.
    if (!showTransferCenter) {
        TransferProgressOverlay(
            progress = activeTransfer,
            onCancel = { cancelTrackedTransfer() }
        )
    }

    // Full-screen Media Viewer Overlay
    mediaSession?.let { sess ->
        MediaViewerOverlay(
            session = sess,
            onClose = { mediaSession = null },
            onQueueTransfer = { item, clipMode ->
                val transferItem = when (item.zone) {
                    MediaZone.LOCAL -> {
                        if (item.file.isFile && item.file.canRead()) {
                            ClipboardItem.Local(item.path)
                        } else {
                            null
                        }
                    }
                    MediaZone.TERMUX -> {
                        item.takeIf { it.uri != null }?.let {
                            fileItemToClipboardItem(it)
                        }
                    }
                    MediaZone.DEEP -> {
                        item.takeIf { it.path.isNotBlank() }?.let {
                            fileItemToClipboardItem(it)
                        }
                    }
                }

                if (transferItem == null) {
                    val message = when (item.zone) {
                        MediaZone.LOCAL ->
                            "Tệp LOCAL không còn là nguồn tệp đọc được."
                        MediaZone.TERMUX ->
                            "Không xác định được nguồn TERMUX hoặc quyền SAF đã mất."
                        MediaZone.DEEP ->
                            "Không xác định được đường dẫn nguồn DEEP."
                    }
                    statusText = message
                    android.widget.Toast.makeText(
                        context,
                        message,
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                } else {
                    putClipboardItems(clipMode, listOf(transferItem))
                    showPermissionDashboard = false
                    showTransferCenter = true
                    mediaSession = null
                    statusText = if (clipMode == ClipboardMode.COPY) {
                        "Đã đưa tệp vào khay chép. Chọn thư mục đích trong Duyệt rồi bấm Dán."
                    } else {
                        "Đã đưa tệp vào khay dời. Chọn thư mục đích trong Duyệt rồi bấm Dán."
                    }
                }
            }
        )
    }

    // Full-screen Web / WebGame / Three.js Runner Overlay (https://localfm.app/ sandbox)
    webSession?.let { sess ->
        WebRunnerOverlay(
            session = sess,
            reloadToken = webReloadToken,
            onEditCode = { src -> docSession = src },
            onStatus = { statusText = it },
            onClose = { webSession = null }
        )
    }

    // Full-screen Document Studio Overlay (PDF / DOCX / XLSX / CSV / PPTX / Code & Text Editor)
    docSession?.let { src ->
        DocumentStudioOverlay(
            source = src,
            onStatus = { statusText = it },
            onSaved = {
                if (webSession != null) webReloadToken++
                when (mode) {
                    ViewMode.SINGLE -> loadSingle(singlePane.dir, silent = true)
                    ViewMode.DUAL -> { loadDual(0, leftPane.dir, silent = true); loadDual(1, rightPane.dir, silent = true) }
                    ViewMode.DEEP -> deepReloadTrigger++
                    else -> Unit
                }
            },
            onClose = { docSession = null }
        )
    }
    if (showDataBackupDialog) {
        LocalDataBackupDialog(
            backupDir = File(root, "Download/LocalFM-Backup"),
            onDismiss = { showDataBackupDialog = false }
        )
    }
    }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(
    item: FileItem,
    compact: Boolean,
    allItems: List<FileItem>,
    mediaOpener: (FileItem, List<FileItem>) -> Unit,
    onOpenDir: (File) -> Unit,
    onItemAction: (FileItem) -> Unit,
    isTopRecent: Boolean = false,
    isTop1Recent: Boolean = false
) {
    val selection = LocalFileSelection.current
    val docOpener = LocalDocOpener.current
    val archiveOpener = LocalArchiveOpener.current
    val selecting = selection.selectedPaths.isNotEmpty()
    val isSelected = item.path in selection.selectedPaths
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (isSelected) FmTheme.c.selectionBg else FmTheme.c.surfaceElevated)
            .border(
                width = when { isSelected -> 1.5.dp; isTop1Recent -> 1.6.dp; isTopRecent -> 1.2.dp; else -> 0.dp },
                color = when { isSelected -> AccentBlue; isTop1Recent -> DangerRed; isTopRecent -> FmTheme.c.accentGold; else -> Color.Transparent },
                shape = RoundedCornerShape(6.dp)
            )
            .combinedClickable(
                onClick = {
                    if (selecting) {
                        selection.onToggle(item)
                    } else {
                        when {
                            item.isDir -> onOpenDir(item.file)
                            FileOps.mediaKindOf(item.file) != null -> mediaOpener(item, allItems)
                            ArchiveEngine.isArchiveFile(item.name) -> archiveOpener(item.file)
                            DocumentStudio.isDocument(item.name) -> docOpener(DocSource.Local(item.file))
                            else -> onItemAction(item)
                        }
                    }
                },
                onLongClick = { selection.onToggle(item) }
            )
            .padding(horizontal = if (compact) 5.dp else 8.dp, vertical = if (compact) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (compact) {
            Text(
                text = if (selecting) {
                    if (isSelected) "✓" else "○"
                } else {
                    if (item.isDir) "D" else "F"
                },
                color = if (selecting) {
                    if (isSelected) AccentBlue else TextSub
                } else {
                    if (item.isDir) Color(0xFFFBBF24) else AccentBlue
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(15.dp)
            )
        } else {
            Box(
                modifier = Modifier.padding(end = 8.dp).size(34.dp),
                contentAlignment = Alignment.Center
            ) {
                MediaThumbBox(item = item, modifier = Modifier.fillMaxSize(), badgeFontSp = 8)
                if (selecting) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .size(16.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (isSelected) AccentBlue else Color(0xCC0F172A))
                            .border(1.dp, if (isSelected) Color.White else TextSub, RoundedCornerShape(3.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Text("✓", color = FmTheme.c.bg, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                color = TextMain,
                fontSize = if (compact) 11.sp else 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = remember(item.size, item.lastModified, item.isDir, item.zone, compact) {
                if (compact) {
                    if (item.isDir) "${item.zone.label} • ${FileOps.formatTime(item.lastModified)}"
                    else "${item.zone.label} • ${FileOps.formatSize(item.size)} • ${FileOps.formatTime(item.lastModified)}"
                } else {
                    if (item.isDir) FileOps.formatTime(item.lastModified)
                    else "${FileOps.formatSize(item.size)} • ${FileOps.formatTime(item.lastModified)}"
                }
            }
            Text(
                text = subtitle,
                color = TextSub,
                fontSize = if (compact) 9.sp else 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = if (compact) 40.dp else 48.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable { onItemAction(item) }
                .semantics { contentDescription = "Tùy chọn ${item.name}" },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "⋮",
                color = TextSub,
                fontSize = if (compact) 13.sp else 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun TransferCenterPanel(
    progress: TransferProgress?,
    clipboardCount: Int,
    history: List<TransferTaskRecord>,
    historyWarning: String?,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(16.dp))
            .background(CardDark)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Trung tâm chuyển dữ liệu",
            color = TextMain,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )

        if (progress == null) {
            Text(
                "Hiện không có tác vụ chuyển dữ liệu đang chạy.",
                color = TextSub,
                fontSize = 13.sp
            )
            Text(
                "Khay nhớ tạm: $clipboardCount mục",
                color = TextMain,
                fontSize = 13.sp
            )
        } else {
            val fraction = if (progress.totalBytes > 0L) {
                (progress.doneBytes.toFloat() / progress.totalBytes.toFloat())
                    .coerceIn(0f, 1f)
            } else if (progress.totalItems > 0) {
                (progress.doneItems.toFloat() / progress.totalItems.toFloat())
                    .coerceIn(0f, 1f)
            } else 0f

            Text(
                progress.destLabel,
                color = AccentBlue,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                if (progress.scanning) "Đang quét dữ liệu…" else progress.currentItem,
                color = TextMain,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(9.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(CardAlt)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .background(AccentBlue)
                )
            }

            Text(
                "${progress.doneItems}/${progress.totalItems} mục • " +
                    "${FileOps.formatSize(progress.doneBytes)} / " +
                    FileOps.formatSize(progress.totalBytes),
                color = TextMain,
                fontSize = 12.sp
            )
            Text(
                "Tốc độ: ${FileOps.formatSize(progress.speedBytesPerSec)}/s • " +
                    "${"%.1f".format(progress.itemsPerSec)} mục/s • " +
                    "${progress.activeThreads} luồng",
                color = TextSub,
                fontSize = 11.sp
            )

            if (progress.doneMessage.isNotBlank()) {
                Text(progress.doneMessage, color = TextSub, fontSize = 11.sp)
            }

            Button(
                onClick = onCancel,
                enabled = !progress.cancelling && !progress.finished
            ) {
                Text(if (progress.cancelling) "Đang hủy…" else "Hủy tác vụ")
            }
        }

        historyWarning?.let { warning ->
            Text(
                warning,
                color = DangerRed,
                fontSize = 11.sp
            )
        }

        Text(
            "Lịch sử gần đây",
            color = TextMain,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )

        if (history.isEmpty()) {
            Text("Chưa có tác vụ được ghi nhận.", color = TextSub, fontSize = 12.sp)
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(history.take(50), key = { it.id }) { entry ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardAlt)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                entry.title,
                                modifier = Modifier.weight(1f),
                                color = TextMain,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                entry.state.label,
                                color = TextSub,
                                fontSize = 11.sp
                            )
                        }

                        if (entry.destination.isNotBlank()) {
                            Text(
                                "Đích: ${entry.destination}",
                                color = TextSub,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Text(
                            "${entry.doneItems}/${entry.totalItems} mục • " +
                                "${entry.successCount} xong • " +
                                "${entry.skippedCount} bỏ qua • " +
                                "${entry.failedCount} lỗi",
                            color = TextMain,
                            fontSize = 11.sp
                        )

                        Text(
                            java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.SHORT,
                                java.text.DateFormat.SHORT
                            ).format(java.util.Date(entry.startedAt)) +
                                " • " +
                                String.format(
                                    java.util.Locale.US,
                                    "%.1fs",
                                    entry.elapsedMs / 1000.0
                                ),
                            color = TextSub,
                            fontSize = 10.sp
                        )

                        if (entry.message.isNotBlank()) {
                            Text(entry.message, color = TextSub, fontSize = 10.sp)
                        }
                    }
                }
            }
        }

        Text(
            "Lưu tối đa 50 tác vụ gần nhất. Hàng đợi và thử lại chưa thuộc giai đoạn này.",
            color = TextSub,
            fontSize = 10.sp
        )
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val isSearch = (label == "🔍")
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .pressSpring(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 40.dp)
                .emberGlassCard(
                    cornerRadius = if (isSearch) 18.dp else 11.dp,
                    glowIntensity = if (selected || isSearch) 0.45f else 0.14f,
                    selected = selected
                )
                .padding(horizontal = if (isSearch) 11.dp else 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (selected) FmTheme.c.accentCore else TextMain,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun PermissionBanner(onRequestPermission: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF451A03))
            .border(1.dp, Color(0xFFF59E0B), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text("Chưa có quyền đọc toàn bộ bộ nhớ", color = Color(0xFFFDE68A), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("Cấp quyền quản lý tất cả tệp để duyệt và sửa tệp thật.", color = Color(0xFFFEF3C7), fontSize = 11.sp)
        }
        Button(
            onClick = onRequestPermission,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text("Cấp quyền", fontSize = 12.sp)
        }
    }
}

@Composable
private fun HomeDashboard(
    storage: StorageReadState,
    localReady: Boolean,
    termuxStatus: String,
    termuxDetail: String,
    deepConnected: Boolean,
    onRequestPermission: () -> Unit,
    whitelistCount: Int,
    onOpenAnalyzer: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenDownload: () -> Unit,
    onOpenCategory: (MediaCategory, MediaZone) -> Unit,
    onPickMediaZone: (MediaZone) -> Unit,
    onOpenTermux: () -> Unit,
    onOpenDeep: () -> Unit,
    onOpenDual: () -> Unit,
    onOpenWhitelist: () -> Unit,
    onOpenAiHub: () -> Unit,
    onOpenArchives: () -> Unit
) {
    val storageInfo = (storage as? StorageReadState.Ready)?.info
    val storageError = (storage as? StorageReadState.Unavailable)?.reason
    val pct = storageInfo?.ratio?.coerceIn(0f, 1f)?.times(100f)?.toInt()

    val termuxStatusLabel = when (termuxStatus) {
        "CONNECTED" -> "Đã kết nối"
        "CHECKING" -> "Đang kiểm tra"
        "ERROR" -> "Lỗi truy cập"
        else -> "Chưa kết nối"
    }
    val termuxStatusTint = when (termuxStatus) {
        "CONNECTED" -> FmTheme.c.green
        "ERROR" -> FmTheme.c.accentCrimson
        else -> FmTheme.c.accentGold
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        // BENTO 1 — dung lượng / cửa sổ kép / rổ trắng
        Row(
            modifier = Modifier.fillMaxWidth().height(152.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.08f)
                    .fillMaxHeight()
                    .emberGlassCard(cornerRadius = 18.dp, glowIntensity = 0.48f)
                    .pressSpring(onClick = onOpenAnalyzer)
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                if (storageInfo != null) {
                    EmberStorageRing(
                        progress = storageInfo.ratio,
                        size = 84.dp,
                        strokeWidth = 7.5.dp
                    )
                } else {
                    Text("—", color = TextSub, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (storageInfo != null) "Đã dùng $pct%" else "Dung lượng chưa khả dụng",
                        color = TextMain,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.5.sp,
                        maxLines = 1
                    )
                    Text(
                        storageInfo?.let {
                            "${FileOps.formatGb(it.usedBytes)} / ${FileOps.formatGb(it.totalBytes)}"
                        } ?: storageError ?: "Chưa có dữ liệu StatFs",
                        color = TextSub,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        when {
                            !localReady -> "LOCAL • Cần cấp quyền"
                            storageInfo != null -> "LOCAL • Đã đo dung lượng"
                            else -> "LOCAL • Không đo được dung lượng"
                        },
                        color = when {
                            !localReady -> FmTheme.c.accentGold
                            storageInfo != null -> FmTheme.c.green
                            else -> FmTheme.c.accentCrimson
                        },
                        fontSize = 9.sp,
                        maxLines = 1
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .emberGlassCard(cornerRadius = 16.dp, glowIntensity = 0.28f)
                        .pressSpring(onClick = onOpenDual)
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Cửa sổ kép",
                            color = TextMain,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp,
                            maxLines = 1
                        )
                        Text(
                            "⇄",
                            color = FmTheme.c.accentGold,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    }
                    Text(
                        "Chia trái / phải",
                        color = FmTheme.c.accent,
                        fontSize = 10.5.sp,
                        maxLines = 1
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .emberGlassCard(
                            cornerRadius = 16.dp,
                            glowIntensity = if (whitelistCount > 0) 0.36f else 0.18f
                        )
                        .pressSpring(onClick = onOpenWhitelist)
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Rổ trắng",
                            color = TextMain,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp,
                            maxLines = 1
                        )
                        Text(
                            "✦ $whitelistCount",
                            color = FmTheme.c.accentGold,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                    Text("Két tệp quan trọng", color = TextSub, fontSize = 10.5.sp, maxLines = 1)
                }
            }
        }

        // BENTO 2 — đúng bốn vùng/chức năng, không lặp TERMUX hoặc DEEP
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .emberGlassCard(cornerRadius = 18.dp, glowIntensity = 0.24f)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(72.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ZoneStatusTile(
                    title = "LOCAL",
                    status = if (localReady) "Sẵn sàng" else "Cần quyền",
                    detail = if (localReady) "Quyền truy cập toàn bộ tệp" else "Chạm để cấp quyền",
                    tint = if (localReady) FmTheme.c.green else FmTheme.c.accentGold,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = {
                        if (localReady) onOpenStorage() else onRequestPermission()
                    }
                )
                ZoneStatusTile(
                    title = "TERMUX",
                    status = termuxStatusLabel,
                    detail = termuxDetail,
                    tint = termuxStatusTint,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = onOpenTermux
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().height(72.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ZoneStatusTile(
                    title = "DEEP",
                    status = if (deepConnected) "Cầu nối hoạt động" else "Chưa bật",
                    detail = if (deepConnected) "Kết nối hệ thống sẵn sàng" else "Mở Termux để bật cầu nối",
                    tint = if (deepConnected) FmTheme.c.green else FmTheme.c.accentGold,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = onOpenDeep
                )
                ZoneStatusTile(
                    title = "Trung tâm AI",
                    status = "Trung tâm AI",
                    detail = "Mô hình & công cụ",
                    tint = FmTheme.c.accentCore,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = onOpenAiHub
                )
            }
        }


    }
}

@Composable
private fun BentoGridCell(
    title: String,
    glyph: String,
    tint: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .pressSpring(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        EmberCategoryGlyph(kind = glyph, tint = tint, size = 26.dp)
        Text(
            text = title,
            color = TextMain,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ZoneStatusTile(
    title: String,
    status: String,
    detail: String,
    tint: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(FmTheme.c.surface)
            .border(
                1.dp,
                tint.copy(alpha = 0.38f),
                RoundedCornerShape(12.dp)
            )
            .pressSpring(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            color = TextSub,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            text = status,
            color = tint,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = detail,
            color = TextSub,
            fontSize = 8.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BentoDockItem(
    label: String,
    glyph: String,
    tint: Color,
    highlighted: Boolean,
    statusDot: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .then(
                if (highlighted) {
                    Modifier.emberGlassCard(cornerRadius = 18.dp, glowIntensity = 0.62f, selected = true)
                } else {
                    Modifier.clip(RoundedCornerShape(18.dp))
                }
            )
            .pressSpring(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        EmberCategoryGlyph(kind = glyph, tint = tint, size = if (highlighted) 24.dp else 22.dp)
        Text(
            text = if (statusDot) "● $label" else label,
            color = if (highlighted) FmTheme.c.accentCore else if (statusDot) FmTheme.c.green else TextMain,
            fontSize = 11.sp,
            fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SinglePaneView(
    pane: PaneState,
    rootPath: String,
    displayMode: DisplayMode,
    showHidden: Boolean,
    metaVersion: Int,
    onPinchZoom: (Boolean) -> Unit,
    onNavigate: (File) -> Unit,
    onRefresh: () -> Unit,
    onNewFolder: () -> Unit,
    onOpenDualHere: () -> Unit,
    onOpenMedia: (FileItem) -> Unit,
    onItemAction: (FileItem) -> Unit
) {
    var filterQuery by remember(pane.dir.path) { mutableStateOf("") }
    val filteredItems = remember(pane.items, filterQuery) {
        val query = filterQuery.trim()
        if (query.isEmpty()) pane.items
        else pane.items.filter { it.name.contains(query, ignoreCase = true) }
    }
    val filteredPane = remember(pane, filteredItems) { pane.copy(items = filteredItems) }
    val emptyMessage = if (filterQuery.isBlank()) "Thư mục trống" else "Không tìm thấy mục phù hợp"

    val breadcrumb = remember(rootPath, pane.dir.path) {
        val root = File(rootPath)
        val result = mutableListOf<Pair<String, File>>()
        result.add((root.name.ifBlank { "Bộ nhớ" }) to root)
        val relative = pane.dir.path.removePrefix(rootPath).trim('/')
        var current = root
        if (relative.isNotEmpty()) {
            relative.split('/').filter { it.isNotBlank() }.forEach { segment ->
                current = File(current, segment)
                result.add(segment to current)
            }
        }
        result
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .emberGlassCard(cornerRadius = 14.dp, glowIntensity = 0.16f)
            .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SmallBtn("↑") {
                val parent = pane.dir.parentFile
                if (parent != null && pane.dir.path != rootPath && parent.canRead()) onNavigate(parent)
            }
            val paneDirCount = remember(pane.items) { pane.items.count { it.isDir } }
            val paneFileCount = pane.items.size - paneDirCount
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = shortPath(pane.dir.path, rootPath),
                    color = AccentBlue,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        pane.loading -> "Đang đọc LOCAL..."
                        pane.error != null -> "LOCAL • Lỗi truy cập"
                        else -> "$paneDirCount thư mục • $paneFileCount tệp • LOCAL"
                    },
                    color = TextSub,
                    fontSize = 9.5.sp,
                    maxLines = 1
                )
            }
            SmallBtn("↻", onRefresh)
            SmallBtn("+TM", onNewFolder)
            SmallBtn("⇄", onOpenDualHere)
            val spCtx = LocalContext.current
            SmallBtn("📋") {
                val cm = spCtx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("path", pane.dir.path))
                android.widget.Toast.makeText(spCtx, "Đã chép đường dẫn: ${pane.dir.path}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            breadcrumb.forEachIndexed { index, entry ->
                TextButton(
                    onClick = { if (entry.second.path != pane.dir.path) onNavigate(entry.second) },
                    contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = entry.first,
                        color = if (index == breadcrumb.lastIndex) AccentBlue else TextSub,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
                if (index < breadcrumb.lastIndex) {
                    Text("›", color = TextSub, fontSize = 12.sp)
                }
            }
        }

        OutlinedTextField(
            value = filterQuery,
            onValueChange = { filterQuery = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
            placeholder = { Text("Lọc tên trong thư mục hiện tại", fontSize = 11.sp) },
            trailingIcon = {
                if (filterQuery.isNotEmpty()) {
                    TextButton(
                        onClick = { filterQuery = "" },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("Xóa", fontSize = 11.sp)
                    }
                }
            }
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(FmTheme.c.surfaceAlt))

        if (displayMode == DisplayMode.LIST) {
            FileListBody(
                pane = filteredPane,
                compact = false,
                onOpenDir = onNavigate,
                onItemAction = onItemAction,
                emptyMessage = emptyMessage
            )
        } else {
            FileGridBody(
                items = filteredItems,
                loading = pane.loading,
                error = pane.error,
                displayMode = displayMode,
                showHidden = showHidden,
                metaVersion = metaVersion,
                onPinchZoom = onPinchZoom,
                onOpenDir = onNavigate,
                onOpenMedia = onOpenMedia,
                onItemAction = onItemAction,
                emptyMessage = emptyMessage
            )
        }
    }
}

@Composable
private fun DualPaneColumn(
    title: String,
    pane: PaneState,
    isActive: Boolean,
    rootPath: String,
    modifier: Modifier,
    onActivate: () -> Unit,
    onNavigate: (File) -> Unit,
    onRefresh: () -> Unit,
    onNewFolder: () -> Unit,
    onItemAction: (FileItem) -> Unit
) {
    Column(
        modifier = modifier
            .emberGlassCard(
                cornerRadius = 14.dp,
                glowIntensity = if (isActive) 0.42f else 0.10f,
                selected = isActive,
                fillColor = CardDark
            )
            .clickable(onClick = onActivate)
            .padding(7.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, color = if (isActive) AccentBlue else TextSub, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SmallBtn("↑") {
                    val p = pane.dir.parentFile
                    if (p != null && pane.dir.path != rootPath && p.canRead()) onNavigate(p)
                }
                SmallBtn("+", onNewFolder)
                SmallBtn("↻", onRefresh)
            }
        }
        Text(
            text = shortPath(pane.dir.path, rootPath),
            color = TextMain,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(FmTheme.c.surfaceAlt))

        FileListBody(
            pane = pane,
            compact = true,
            onOpenDir = onNavigate,
            onItemAction = onItemAction
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListBody(
    pane: PaneState,
    compact: Boolean,
    onOpenDir: (File) -> Unit,
    onItemAction: (FileItem) -> Unit,
    emptyMessage: String = "Thư mục trống"
) {
    val mediaOpener = LocalMediaOpener.current
    when {
        pane.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Đang đọc...", color = TextSub, fontSize = 12.sp)
        }
        pane.error != null -> Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
            Text(pane.error, color = DangerRed, fontSize = 12.sp)
        }
        pane.items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(emptyMessage, color = TextSub, fontSize = 12.sp)
        }
        else -> {
            val dirs = remember(pane.items) { pane.items.filter { it.isDir } }
            val files = remember(pane.items) { pane.items.filter { !it.isDir } }
            val curSort = LocalSortOrder.current
            val topRecentPair = remember(pane.items, curSort) {
                if (curSort == SortOrder.NEWEST) {
                    val top5 = ArrayList<FileItem>(6)
                    for (it in pane.items) {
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
            var showDirs by remember(pane.dir.path) { mutableStateOf(true) }
            var showFiles by remember(pane.dir.path) { mutableStateOf(true) }
            val renderItems = remember(pane.items, compact, dirs, files, showDirs, showFiles) {
                if (compact) pane.items
                else buildList {
                    if (showDirs) addAll(dirs)
                    if (showFiles) addAll(files)
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (!compact && dirs.isNotEmpty() && files.isNotEmpty()) {
                    item(key = "hdr_dirs", contentType = "header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(FmTheme.c.bg)
                                .clickable { showDirs = !showDirs }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${if (showDirs) "▾" else "▸"} Thư mục (${dirs.size})",
                                color = Color(0xFFFBBF24),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(if (showDirs) "Thu" else "Mở", color = TextSub, fontSize = 10.sp)
                        }
                    }
                    if (showDirs) {
                        items(dirs, key = { it.path }, contentType = { "dir" }) { item ->
                            FileListRow(
                                item, compact, pane.items, mediaOpener, onOpenDir, onItemAction,
                                isTopRecent = item.path in topRecentSet,
                                isTop1Recent = item.path == top1RecentPath
                            )
                        }
                    }
                    item(key = "hdr_files", contentType = "header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(FmTheme.c.bg)
                                .clickable { showFiles = !showFiles }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${if (showFiles) "▾" else "▸"} Tệp (${files.size})",
                                color = AccentBlue,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(if (showFiles) "Thu" else "Mở", color = TextSub, fontSize = 10.sp)
                        }
                    }
                    if (showFiles) {
                        items(files, key = { it.path }, contentType = { "file" }) { item ->
                            FileListRow(
                                item, compact, pane.items, mediaOpener, onOpenDir, onItemAction,
                                isTopRecent = item.path in topRecentSet,
                                isTop1Recent = item.path == top1RecentPath
                            )
                        }
                    }
                } else {
                    items(renderItems, key = { it.path }, contentType = { if (it.isDir) "dir" else "file" }) { item ->
                        FileListRow(
                            item, compact, pane.items, mediaOpener, onOpenDir, onItemAction,
                            isTopRecent = item.path in topRecentSet,
                            isTop1Recent = item.path == top1RecentPath
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .pressSpring(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .emberGlassCard(cornerRadius = 10.dp, glowIntensity = 0.12f, fillColor = FmTheme.c.surfaceElevated)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(label, color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ItemActionDialog(
    item: FileItem,
    canOpenMedia: Boolean,
    canRunWeb: Boolean = false,
    runWebLabel: String = "▶ Chạy Web / 3D (WebRunner)",
    otherPaneDir: File?,
    showJumpParent: Boolean,
    onDismiss: () -> Unit,
    onRunWeb: () -> Unit = {},
    onOpenDoc: () -> Unit = {},
    onBrowseArchive: () -> Unit = {},
    onExtractArchive: () -> Unit = {},
    onCompressItem: () -> Unit = {},
    onOpenMediaStudio: (MediaStudioTab) -> Unit = {},
    onOpenWithOther: () -> Unit = {},
    onOpenMedia: () -> Unit,
    onCopyOther: (File) -> Unit,
    onMoveOther: (File) -> Unit,
    onOpenInDual: () -> Unit,
    onJumpParent: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDetails: () -> Unit
) {
    val clipActions = LocalClipboardActions.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardDark,
        titleContentColor = TextMain,
        textContentColor = Color(0xFFCBD5E1),
        title = {
            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
        },
        text = {
            ScrollableDialogColumn(maxHeight = 440.dp, spacedBy = 8.dp, thumbColor = AccentBlue) {
                Text(
                    if (item.isDir) "Thư mục • ${item.path}" else "${FileOps.formatSize(item.size)} • ${item.path}",
                    color = TextSub,
                    fontSize = 11.sp
                )
                if (canRunWeb) {
                    ActionRowBtn(runWebLabel, textColor = Color(0xFF34D399)) { onRunWeb() }
                }
                if (canOpenMedia) {
                    ActionRowBtn("Mở xem (ảnh / video / âm thanh)", textColor = AccentBlue) { onOpenMedia() }
                }
                if (!item.isDir) {
                    val isHtml = WebRunnerEngine.isHtmlFile(item.name)
                    val isDoc = DocumentStudio.isDocument(item.name)
                    ActionRowBtn(
                        when {
                            isHtml -> "Sửa mã nguồn HTML (Trình soạn thảo)"
                            isDoc -> "Mở xem / Sửa tài liệu"
                            else -> "Mở bằng Trình soạn thảo chữ"
                        },
                        textColor = Color(0xFF93C5FD)
                    ) { onOpenDoc() }
                    ActionRowBtn("Mở bằng ứng dụng khác", textColor = TextMain) { onOpenWithOther() }
                }
                if (!item.isDir && ArchiveEngine.isArchiveFile(item.name)) {
                    ActionRowBtn("📦 Xem ruột gói nén", textColor = AccentBlue) { onBrowseArchive() }
                    ActionRowBtn("📂 Giải nén...", textColor = Color(0xFF34D399)) { onExtractArchive() }
                }
                if (!item.isDir && MediaStudioEngine.isSupported(item.file)) {
                    ActionRowBtn("🎛 Xưởng Đa Phương Tiện (MP3 / Cắt / FX / Nén)", textColor = FmTheme.c.accentGold) {
                        val defaultTab = when {
                            MediaStudioEngine.isImage(item.file) -> MediaStudioTab.COMPRESS
                            MediaStudioEngine.isAudio(item.file) -> MediaStudioTab.EDIT_FX
                            else -> MediaStudioTab.EXTRACT_MP3
                        }
                        onOpenMediaStudio(defaultTab)
                    }
                }
                ActionRowBtn("📦 Nén thành .zip / .tar.gz", textColor = FmTheme.c.accent) { onCompressItem() }
                ActionRowBtn("+ Rổ trắng (Whitelist)", textColor = Color(0xFF34D399)) {
                    onDismiss()
                    clipActions.addWhitelistOne(item)
                }
                ActionRowBtn("Chép (vào khay nhớ tạm)", textColor = Color(0xFF34D399)) {
                    onDismiss()
                    clipActions.copyOne(item)
                }
                ActionRowBtn("Cắt / Dời (vào khay nhớ tạm)", textColor = Color(0xFFFBBF24)) {
                    onDismiss()
                    clipActions.cutOne(item)
                }
                ActionRowBtn("Chọn nhiều (bắt đầu tích chọn)") {
                    onDismiss()
                    clipActions.selectOne(item)
                }
                if (otherPaneDir != null) {
                    ActionRowBtn("Chép sang bên kia (${otherPaneDir.name})") { onCopyOther(otherPaneDir) }
                    ActionRowBtn("Dời sang bên kia (${otherPaneDir.name})") { onMoveOther(otherPaneDir) }
                } else {
                    if (showJumpParent) {
                        ActionRowBtn("Mở thư mục chứa") { onJumpParent() }
                    }
                    ActionRowBtn("Mở trong 2 cửa sổ để chép/dời") { onOpenInDual() }
                }
                ActionRowBtn("Đổi tên") { onRename() }
                ActionRowBtn("Soi chi tiết & SHA-256") { onDetails() }
                ActionRowBtn("Xóa", textColor = DangerRed) { onDelete() }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Đóng", color = TextSub) }
        }
    )
}

@Composable
private fun ActionRowBtn(label: String, textColor: Color = TextMain, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(CardAlt)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(label, color = textColor, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun InputNameDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardDark,
        titleContentColor = TextMain,
        textContentColor = TextMain,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                label = { Text("Tên") }
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value) }) {
                Text(confirmLabel, color = AccentBlue, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy", color = TextSub) }
        }
    )
}

@Composable
private fun ItemDetailDialog(item: FileItem, onDismiss: () -> Unit) {
    val realPath = remember(item.path) {
        runCatching { item.file.canonicalPath }.getOrElse { item.path }
    }
    val perms = remember(item.path) {
        buildString {
            append(if (item.file.canRead()) "r" else "-")
            append(if (item.file.canWrite()) "w" else "-")
            append(if (item.file.canExecute()) "x" else "-")
        }
    }
    var shaState by remember(item.path) {
        mutableStateOf(if (item.isDir) "(Thư mục không tính SHA-256)" else "Đang tính SHA-256...")
    }

    LaunchedEffect(item.path) {
        if (!item.isDir) {
            BgRunner.run({ FileOps.computeSha256(item.file) }) { res ->
                shaState = res.fold(
                    onSuccess = { it },
                    onFailure = { "Lỗi: ${it.message}" }
                )
            }
        }
    }

    val detailFields = buildList {
        add(DetailCopyField("Tên", item.name))
        add(DetailCopyField("Đường dẫn thật (Realpath)", realPath, mono = true))
        add(DetailCopyField("Loại", if (item.isDir) "Thư mục" else "Tệp"))
        add(DetailCopyField("Quyền hạn", perms, mono = true))
        add(DetailCopyField("Sửa đổi", FileOps.formatTime(item.lastModified)))
        if (!item.isDir) {
            add(DetailCopyField("Dung lượng", "${FileOps.formatSize(item.size)} (${item.size} bytes)"))
        }
        add(DetailCopyField("SHA-256", shaState, mono = true))
    }
    ItemDetailCopyDialog(
        title = "Chi tiết & SHA-256",
        fields = detailFields,
        containerColor = CardDark,
        accentColor = AccentBlue,
        textMainColor = TextMain,
        textSubColor = TextSub,
        onDismiss = onDismiss
    )
}

private fun shortPath(path: String, rootPath: String): String {
    return when {
        path == rootPath -> "/"
        path.startsWith("$rootPath/") -> "/" + path.removePrefix("$rootPath/")
        else -> path
    }
}

val LocalSortOrder = staticCompositionLocalOf { SortOrder.NEWEST }
