package dev.bosz.localfm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private val DeepCardDark: Color get() = FmTheme.c.surface
private val DeepTileBg: Color get() = FmTheme.c.surfaceElevated
private val DeepThumbBg: Color get() = FmTheme.c.thumbBg
private val DeepThumbBorder: Color get() = FmTheme.c.border
private val DeepAccent: Color get() = FmTheme.c.accent
private val DeepGreen: Color get() = FmTheme.c.green
private val DeepAmber: Color get() = FmTheme.c.accentGold
private val DeepTextMain: Color get() = FmTheme.c.textMain
private val DeepTextSub: Color get() = FmTheme.c.textSub
private val DeepDanger: Color get() = FmTheme.c.danger

private const val START_CMD_SHORT = "bash ~/local-fm/scripts/start-deep-bridge.sh"

private object DeepUiRunner {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    fun <T> run(work: () -> T, onDone: (T) -> Unit) {
        pool.execute {
            val res = work()
            main.post { onDone(res) }
        }
    }
}

@Composable
fun DeepEntryCard(
    connected: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(DeepCardDark)
            .border(
                1.dp,
                if (connected) DeepGreen.copy(alpha = 0.65f) else DeepAmber.copy(alpha = 0.45f),
                RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Vùng sâu",
                color = DeepTextMain,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (connected) Color(0xFF064E3B) else Color(0xFF451A03))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (connected) "Đã kết nối" else "Chưa kết nối",
                    color = if (connected) DeepGreen else DeepAmber,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Text(
            text = "Android/data • obb",
            color = DeepTextSub,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeepStorageBrowser(
    onOpenDual: () -> Unit = {},
    showHidden: Boolean,
    sortOrder: SortOrder,
    displayMode: DisplayMode,
    reloadTrigger: Int,
    metaVersion: Int = 0,
    onPinchZoom: (Boolean) -> Unit,
    onBackHome: () -> Unit,
    onRegisterBack: ((() -> Boolean)?) -> Unit,
    onStatus: (String) -> Unit,
    onPutClipboard: (ClipboardMode, List<ClipboardItem>) -> Unit,
    onDestChanged: (DeepPasteDest?) -> Unit,
    onDeleteDeepBatch: (List<DeepItem>, () -> Unit) -> Unit,
    onOpenMediaSession: (MediaViewerSession) -> Unit = {},
    onOpenDocument: (DocSource) -> Unit = {},
    onAddWhitelist: (List<WhitelistItem>) -> Unit = {},
    onAddSearchTargets: (List<SearchTarget>) -> Unit = {},
    initialSearchPath: String? = null,
    onSearchTargetConsumed: (String) -> Unit = {}
) {
    val context = LocalContext.current
    var bridgeStatus by remember { mutableStateOf(DeepBridgeClient.currentStatus()) }
    var rootPath by remember { mutableStateOf(DeepBridgeProto.DEEP_DATA) }
    var curPath by remember { mutableStateOf(DeepBridgeProto.DEEP_DATA) }
    var items by remember { mutableStateOf<List<DeepItem>>(emptyList()) }
    var lastLoadedPath by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var nameFilter by remember { mutableStateOf("") }
    val latestCurPath by rememberUpdatedState(curPath)
    val latestShowHidden by rememberUpdatedState(showHidden)
    val latestSortOrder by rememberUpdatedState(sortOrder)
    val visibleItems = remember(items, nameFilter) {
        val query = nameFilter.trim()
        if (query.isEmpty()) items else items.filter { it.name.contains(query, ignoreCase = true) }
    }

    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var deepRangeAnchors by remember { mutableStateOf<List<String>>(emptyList()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    var actionItem by remember { mutableStateOf<DeepItem?>(null) }
    var renameTarget by remember { mutableStateOf<DeepItem?>(null) }
    var deleteTarget by remember { mutableStateOf<DeepItem?>(null) }
    var showNewFolder by remember { mutableStateOf(false) }
    var detailTarget by remember { mutableStateOf<DeepItem?>(null) }
    var detailSha by remember { mutableStateOf<String?>(null) }
    var textPreview by remember { mutableStateOf<Pair<String, String>?>(null) }
    val reloadGeneration = remember { AtomicInteger(0) }

    fun reload(silent: Boolean = false) {
        val requestId = reloadGeneration.incrementAndGet()
        val targetDir = curPath
        val requestShowHidden = showHidden
        val requestSortOrder = sortOrder

        val st = DeepBridgeClient.refreshStatus()
        bridgeStatus = st
        if (!st.connected) {
            items = emptyList()
            lastLoadedPath = null
            error = null
            loading = false
            return
        }

        val keepOld = silent && lastLoadedPath == targetDir && items.isNotEmpty()
        if (!keepOld) {
            val cached = DeepDirListCache.get(
                targetDir, requestShowHidden, requestSortOrder
            )
            if (cached != null) {
                items = cached
                lastLoadedPath = targetDir
                loading = false
            } else {
                loading = true
            }
        }
        error = null

        DeepUiRunner.run(
            work = {
                DeepBridgeClient.listDir(
                    targetDir, requestShowHidden, requestSortOrder
                )
            },
            onDone = { res ->
                val requestStillCurrent =
                    requestId == reloadGeneration.get() &&
                    latestCurPath == targetDir &&
                    latestShowHidden == requestShowHidden &&
                    latestSortOrder == requestSortOrder &&
                    DeepBridgeClient.currentStatus().connected

                if (requestStillCurrent) {
                    loading = false
                    res.fold(
                        onSuccess = {
                            DeepDirListCache.put(
                                targetDir, requestShowHidden, requestSortOrder, it
                            )
                            items = it
                            lastLoadedPath = targetDir
                        },
                        onFailure = {
                            error = it.message ?: "Lỗi đọc vùng sâu"
                            items = emptyList()
                            lastLoadedPath = null
                            bridgeStatus = DeepBridgeClient.refreshStatus()
                        }
                    )
                }
            }
        )
    }

    fun openDeepItem(item: DeepItem) {
        if (item.isDir) {
            curPath = item.path
            nameFilter = ""
            return
        }
        val kind = FileOps.mediaKindOf(java.io.File(item.name))
        if (kind != null) {
            val sameKind = visibleItems.filter { !it.isDir && FileOps.mediaKindOf(java.io.File(it.name)) == kind }
            val uriMap = HashMap<String, android.net.Uri>(sameKind.size)
            val fileItems = sameKind.map { d ->
                val f = java.io.File(d.path)
                val mediaUri = DeepBridgeProto.mediaUriForPath(d.path)
                uriMap[f.path] = mediaUri
                FileItem(
                    f, d.name, f.path, false, d.size, d.lastModified,
                    zone = MediaZone.DEEP,
                    uri = mediaUri,
                    deepPath = d.path
                )
            }
            val initIdx = sameKind.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
            onOpenMediaSession(MediaViewerSession(kind, fileItems, initIdx, uriMap))
        } else if (DocumentStudio.isDocument(item.name)) {
            onOpenDocument(DocSource.Deep(item.path, item.name, item.size))
        } else {
            actionItem = item
        }
    }

    fun toggleSelect(item: DeepItem) {
        if (item.path in selectedPaths) {
            selectedPaths = selectedPaths - item.path
            deepRangeAnchors = deepRangeAnchors.filterNot { it == item.path }
        } else {
            selectedPaths = selectedPaths + item.path
            deepRangeAnchors = deepRangeAnchors + item.path
        }
    }

    fun selectAll() {
        val all = visibleItems.map { it.path }.toSet()
        deepRangeAnchors = emptyList()
        selectedPaths = if (all.isNotEmpty() && selectedPaths.containsAll(all)) emptySet() else all
    }

    fun selectRange() {
        val indexByPath = HashMap<String, Int>(visibleItems.size * 2)
        visibleItems.forEachIndexed { idx, it -> indexByPath[it.path] = idx }
        val anchorIndices = deepRangeAnchors.mapNotNull { indexByPath[it] }
        if (anchorIndices.size >= 2) {
            val pair = anchorIndices.takeLast(2)
            val lo = minOf(pair[0], pair[1])
            val hi = maxOf(pair[0], pair[1])
            selectedPaths = selectedPaths + visibleItems.subList(lo, hi + 1).map { it.path }
            deepRangeAnchors = emptyList()
            onStatus("Đã chốt đoạn (${hi - lo + 1} mục) — tick đầu/cuối mới để chọn thêm đoạn")
        }
    }

    fun putDeepClipboard(clipMode: ClipboardMode, targets: List<DeepItem>) {
        if (targets.isEmpty()) return
        selectedPaths = emptySet()
        deepRangeAnchors = emptyList()
        onPutClipboard(clipMode, targets.map { ClipboardItem.Deep(it.path, it.name, it.isDir, it.size) })
    }

    var autoStarting by remember { mutableStateOf(false) }

    fun copyStartCommand() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("start-deep-bridge", START_CMD_SHORT))
        onStatus("Đã chép lệnh kích trạm vào bộ nhớ tạm")
    }

    fun triggerTermuxStart(manual: Boolean) {
        val (ok, msg) = DeepBridgeClient.requestTermuxAutoStart(context, cooldownMs = if (manual) 1500L else 4000L)
        onStatus(msg)
        if (ok) {
            autoStarting = true
        }
    }

    DisposableEffect(Unit) {
        val listener: (DeepBridgeStatus) -> Unit = { st ->
            bridgeStatus = st
            if (st.connected) autoStarting = false
        }
        DeepBridgeClient.addListener(listener)
        onDispose {
            reloadGeneration.incrementAndGet()
            DeepBridgeClient.removeListener(listener)
        }
    }

    LaunchedEffect(Unit) {
        if (!DeepBridgeClient.currentStatus().connected && DeepBridgeClient.hasTermuxRunPermission(context)) {
            triggerTermuxStart(manual = false)
        }
    }

    LaunchedEffect(initialSearchPath) {
        val targetPath = initialSearchPath ?: return@LaunchedEffect
        val dataRoot = DeepBridgeProto.DEEP_DATA
        val obbRoot = DeepBridgeProto.DEEP_OBB

        val targetRoot = when {
            targetPath == dataRoot ||
                targetPath.startsWith(dataRoot.trimEnd('/') + "/") -> dataRoot
            targetPath == obbRoot ||
                targetPath.startsWith(obbRoot.trimEnd('/') + "/") -> obbRoot
            else -> null
        }

        if (targetRoot == null) {
            onStatus("Đường dẫn tìm kiếm không thuộc Android/data hoặc Android/obb.")
            onSearchTargetConsumed(targetPath)
            return@LaunchedEffect
        }

        rootPath = targetRoot
        curPath = targetPath
        nameFilter = ""
        selectedPaths = emptySet()
        deepRangeAnchors = emptyList()
        onSearchTargetConsumed(targetPath)
    }

    LaunchedEffect(bridgeStatus.connected, curPath, showHidden, sortOrder, reloadTrigger) {
        selectedPaths = emptySet()
        deepRangeAnchors = emptyList()
        if (bridgeStatus.connected) {
            reload(silent = (lastLoadedPath == curPath && items.isNotEmpty()))
        } else {
            reloadGeneration.incrementAndGet()
            items = emptyList()
            lastLoadedPath = null
            loading = false
            error = null
        }
    }

    DisposableEffect(bridgeStatus.connected, curPath) {
        if (bridgeStatus.connected) {
            val shortLbl = curPath.removePrefix(DeepBridgeProto.EXT_ROOT + "/")
            onDestChanged(DeepPasteDest(curPath, shortLbl) { reload(silent = true) })
        } else {
            onDestChanged(null)
        }
        onDispose { onDestChanged(null) }
    }

    DisposableEffect(curPath, rootPath, selectedPaths) {
        onRegisterBack {
            when {
                selectedPaths.isNotEmpty() -> {
                    selectedPaths = emptySet()
                    deepRangeAnchors = emptyList()
                    true
                }
                curPath != rootPath -> {
                    val parent = File(curPath).parent ?: rootPath
                    curPath = if (parent.startsWith(rootPath)) parent else rootPath
                    true
                }
                else -> false
            }
        }
        onDispose { onRegisterBack(null) }
    }

    val dirCount = remember(items) { items.count { it.isDir } }
    val fileCount = items.size - dirCount
    val shortPath = curPath.removePrefix(DeepBridgeProto.EXT_ROOT + "/")
    val breadcrumbParts = remember(curPath, rootPath) {
        buildList {
            val rootLabel = if (rootPath == DeepBridgeProto.DEEP_DATA) "Android/data" else "Android/obb"
            add(rootPath to rootLabel)
            var accumulated = rootPath
            curPath.removePrefix(rootPath).split('/').filter { it.isNotBlank() }.forEach { part ->
                accumulated += "/$part"
                add(accumulated to part)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(10.dp))
            .background(DeepCardDark)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Thanh trang thai tram phu tro + chuyen nhanh data/obb
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(DeepTileBg)
                .border(
                    0.8.dp,
                    if (bridgeStatus.connected) DeepGreen.copy(alpha = 0.55f) else DeepAmber.copy(alpha = 0.55f),
                    RoundedCornerShape(8.dp)
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (bridgeStatus.connected) {
                        "DEEP: Đã kết nối (UID=${bridgeStatus.daemonUid})"
                    } else {
                        "DEEP: Chưa kết nối"
                    },
                    color = if (bridgeStatus.connected) DeepGreen else DeepAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (bridgeStatus.connected) {
                        "Kết nối nội bộ • Không dùng mạng"
                    } else {
                        "Khởi động cầu nối bằng ADB qua Termux."
                    },
                    color = DeepTextSub,
                    fontSize = 10.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DeepSmallBtn("Kiểm tra") {
                    reload()
                    onStatus(if (DeepBridgeClient.currentStatus().connected) "Trạm vùng sâu đang sống" else "Chưa thấy trạm vùng sâu")
                }
                if (bridgeStatus.connected) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF7F1D1D))
                            .clickable {
                                DeepUiRunner.run(
                                    work = { DeepBridgeClient.shutdownDaemon() },
                                    onDone = {
                                        items = emptyList()
                                        onStatus("Đã tắt trạm phụ trợ vùng sâu")
                                    }
                                )
                            }
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text("Tắt", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (!bridgeStatus.connected) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(DeepTileBg)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Cách mở khóa Android/data & Android/obb",
                    color = DeepTextMain,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (autoStarting) {
                        "Đang gọi Termux tự kích trạm vùng sâu ngầm (vui lòng đợi 2–4 giây)..."
                    } else if (!DeepBridgeClient.hasTermuxRunPermission(context)) {
                        "Chưa cấp quyền chạy lệnh Termux. Cấp quyền cho Local FM trong mục Quyền và kết nối để tự khởi động cầu nối."
                    } else {
                        "Bấm nút Tự kích trạm bên dưới để Local FM tự gọi Termux chạy ngầm (không cần copy-paste):"
                    },
                    color = if (autoStarting) DeepAccent else DeepTextSub,
                    fontSize = 12.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(FmTheme.c.bg)
                        .border(1.dp, DeepThumbBorder, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        text = START_CMD_SHORT,
                        color = DeepAccent,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF065F46))
                            .border(1.dp, DeepGreen, RoundedCornerShape(8.dp))
                            .clickable { triggerTermuxStart(manual = true) }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = if (autoStarting) "⏳ Đang kích..." else "⚡ Tự kích trạm",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(DeepAccent)
                            .clickable { copyStartCommand() }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text("Chép lệnh", color = FmTheme.c.bg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1F2937))
                            .clickable { reload() }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text("Kiểm tra kết nối", color = DeepTextMain, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(
                    text = "Trạm chạy với quyền ADB giới hạn (UID 2000), kết nối nội bộ với Local FM; không mở mạng.",
                    color = DeepTextSub,
                    fontSize = 11.sp
                )
            }
            return
        }

        // Nut chuyen nhanh Android/data <-> Android/obb
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val inData = rootPath == DeepBridgeProto.DEEP_DATA
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (inData) DeepAccent else DeepTileBg)
                    .clickable {
                        rootPath = DeepBridgeProto.DEEP_DATA
                        curPath = DeepBridgeProto.DEEP_DATA
                        nameFilter = ""
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    "Android/data",
                    color = if (inData) FmTheme.c.bg else DeepTextMain,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (!inData) DeepAccent else DeepTileBg)
                    .clickable {
                        rootPath = DeepBridgeProto.DEEP_OBB
                        curPath = DeepBridgeProto.DEEP_OBB
                        nameFilter = ""
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    "Android/obb",
                    color = if (!inData) FmTheme.c.bg else DeepTextMain,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Thanh dieu huong thu muc
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            DeepSmallBtn("↑") {
                if (curPath != rootPath) {
                    val parent = File(curPath).parent ?: rootPath
                    curPath = if (parent.startsWith(rootPath)) parent else rootPath
                    nameFilter = ""
                } else {
                    onBackHome()
                }
            }
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                breadcrumbParts.forEachIndexed { index, part ->
                    if (index > 0) Text("›", color = DeepTextSub, fontSize = 12.sp)
                    Text(
                        text = part.second,
                        color = if (part.first == curPath) DeepAccent else DeepTextMain,
                        fontSize = 11.sp,
                        fontWeight = if (part.first == curPath) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable {
                                if (part.first != curPath) {
                                    curPath = part.first
                                    nameFilter = ""
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 3.dp)
                    )
                }
            }
            DeepSmallBtn("↻") { reload() }
            DeepSmallBtn("+ Thư mục") { showNewFolder = true }
            DeepSmallBtn("⇄") { onOpenDual() }
            DeepSmallBtn("📋") {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("path", shortPath))
                android.widget.Toast.makeText(context, "Đã chép: ${shortPath}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        Text(
            text = if (nameFilter.isBlank()) "$dirCount thư mục • $fileCount tệp" else "${visibleItems.size}/${items.size} mục khớp",
            color = DeepTextSub,
            fontSize = 9.sp,
            maxLines = 1
        )
        OutlinedTextField(
            value = nameFilter,
            onValueChange = {
                nameFilter = it
                selectedPaths = emptySet()
                deepRangeAnchors = emptyList()
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Lọc tên trong thư mục hiện tại") }
        )

        // Thanh chon nhieu + chon nhieu doan
        if (selectedPaths.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(FmTheme.c.surfaceAlt)
                    .border(1.dp, DeepAccent, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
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
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (deepRangeAnchors.size >= 2) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(FmTheme.c.accentCrimson)
                                    .clickable { selectRange() }
                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                Text("Chọn đoạn", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        DeepSmallBtn("Tất cả") { selectAll() }
                        DeepSmallBtn("✕") {
                            selectedPaths = emptySet()
                            deepRangeAnchors = emptyList()
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DeepSmallBtn("Chép") {
                        putDeepClipboard(ClipboardMode.COPY, items.filter { it.path in selectedPaths })
                    }
                    DeepSmallBtn("Cắt") {
                        putDeepClipboard(ClipboardMode.CUT, items.filter { it.path in selectedPaths })
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF6D28D9))
                            .clickable {
                                val picked = items.filter { it.path in selectedPaths }.map {
                                    SearchTarget.DeepPath(it.path, it.isDir, it.name)
                                }
                                onAddSearchTargets(picked)
                                selectedPaths = emptySet()
                                deepRangeAnchors = emptyList()
                            }
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text("Thêm đích", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF047857))
                            .clickable {
                                val picked = items.filter { it.path in selectedPaths }.map {
                                    WhitelistItem.Deep(it.path, it.name, it.isDir, it.size, it.lastModified)
                                }
                                onAddWhitelist(picked)
                                selectedPaths = emptySet()
                                deepRangeAnchors = emptyList()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("Thêm Rổ trắng", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF991B1B))
                            .clickable { showBatchDeleteConfirm = true }
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text("Xóa", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        val pinchMod = Modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var acc = 1f
                var fired = false
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.count { it.pressed } >= 2) {
                        acc *= event.calculateZoom()
                        if (!fired && acc > 1.24f) {
                            fired = true
                            onPinchZoom(true)
                        } else if (!fired && acc < 0.80f) {
                            fired = true
                            onPinchZoom(false)
                        }
                    }
                } while (event.changes.any { it.pressed })
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth().then(pinchMod)) {
            when {
                loading -> Text("Đang đọc vùng sâu...", color = DeepTextSub, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
                error != null -> Column(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text("Không thể đọc thư mục vùng sâu", color = DeepDanger, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(error ?: "Lỗi không xác định", color = DeepTextSub, fontSize = 11.sp)
                    DeepSmallBtn("Thử lại") { reload() }
                }
                visibleItems.isEmpty() && nameFilter.isNotBlank() -> Text(
                    "Không có mục khớp với tên lọc.",
                    color = DeepTextSub,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(8.dp)
                )
                visibleItems.isEmpty() -> Text("Thư mục trống.", color = DeepTextSub, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
                displayMode == DisplayMode.LIST -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(visibleItems, key = { it.path }) { item ->
                            val topRecentDeep = remember(items, sortOrder) {
                                if (sortOrder == SortOrder.NEWEST) items.sortedByDescending { it.lastModified }.take(5).map { it.path }
                                else emptyList()
                            }
                            val selecting = selectedPaths.isNotEmpty()
                            val isSelected = item.path in selectedPaths
                            val isTopRecent = item.path in topRecentDeep
                            val isTop1Recent = topRecentDeep.firstOrNull() == item.path
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) Color(0xFF1A2538) else DeepTileBg)
                                    .border(
                                        when { isSelected -> 1.5.dp; isTop1Recent -> 1.6.dp; isTopRecent -> 1.3.dp; else -> 0.5.dp },
                                        when { isSelected -> DeepAccent; isTop1Recent -> DeepDanger; isTopRecent -> FmTheme.c.accentGold; else -> DeepThumbBorder.copy(alpha = 0.45f) },
                                        RoundedCornerShape(8.dp)
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            if (selecting) toggleSelect(item)
                                            else openDeepItem(item)
                                        },
                                        onLongClick = { toggleSelect(item) }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(DeepThumbBg)
                                        .border(0.6.dp, DeepThumbBorder, RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    FileTypeIcon(name = item.name, isDir = item.isDir, modifier = Modifier.fillMaxSize(), badgeFontSp = 8)
                                    if (selecting) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .size(16.dp)
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(if (isSelected) DeepAccent else Color(0xCC090B10))
                                                .border(1.dp, if (isSelected) Color.White else DeepTextSub, RoundedCornerShape(3.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Text("✓", color = FmTheme.c.bg, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    val appCtx = androidx.compose.ui.platform.LocalContext.current
                                    var dirAppLabel by remember(item.name, item.isDir) {
                                        mutableStateOf(if (item.isDir) AppFolderIconCache.getCached(item.name)?.label else null)
                                    }
                                    LaunchedEffect(item.name, item.isDir) {
                                        if (item.isDir && dirAppLabel == null && !AppFolderIconCache.isKnownMiss(item.name)) {
                                            AppFolderIconCache.load(appCtx, item.name) { meta -> dirAppLabel = meta?.label }
                                        }
                                    }
                                    val cleanAppLabel = dirAppLabel?.takeIf { it != item.name }
                                    Text(item.name, color = DeepTextMain, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = when {
                                            item.isDir && cleanAppLabel != null -> "$cleanAppLabel • ${FileOps.formatTime(item.lastModified)}"
                                            item.isDir -> FileOps.formatTime(item.lastModified)
                                            else -> "${FileOps.formatSize(item.size)} • ${FileOps.formatTime(item.lastModified)}"
                                        },
                                        color = if (cleanAppLabel != null) Color(0xFF93C5FD) else DeepTextSub,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "⋮",
                                    color = DeepTextSub,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable { actionItem = item }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
                else -> {
                    val cols = displayMode.columns.coerceAtLeast(2)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        modifier = Modifier
                            .fillMaxSize()
                            .gridPinchZoom(enabled = true, onPinchZoom = onPinchZoom),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(visibleItems, key = { it.path }) { item ->
                            val topRecentDeep = remember(items, sortOrder) {
                                if (sortOrder == SortOrder.NEWEST) items.sortedByDescending { it.lastModified }.take(5).map { it.path }
                                else emptyList()
                            }
                            val selecting = selectedPaths.isNotEmpty()
                            val isSelected = item.path in selectedPaths
                            val isTopRecent = item.path in topRecentDeep
                            val isTop1Recent = topRecentDeep.firstOrNull() == item.path
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) Color(0xFF1A2538) else DeepTileBg)
                                    .border(
                                        when { isSelected -> 1.5.dp; isTop1Recent -> 1.6.dp; isTopRecent -> 1.4.dp; else -> 0.5.dp },
                                        when { isSelected -> DeepAccent; isTop1Recent -> DeepDanger; isTopRecent -> FmTheme.c.accentGold; else -> DeepThumbBorder.copy(alpha = 0.5f) },
                                        RoundedCornerShape(8.dp)
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            if (selecting) toggleSelect(item)
                                            else openDeepItem(item)
                                        },
                                        onLongClick = { toggleSelect(item) }
                                    )
                                    .padding(4.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(DeepThumbBg)
                                        .border(0.6.dp, DeepThumbBorder, RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    FileTypeIcon(
                                        name = item.name,
                                        isDir = item.isDir,
                                        modifier = Modifier.fillMaxSize(),
                                        badgeFontSp = if (cols >= 4) 9 else 11
                                    )
                                    if (selecting) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .padding(4.dp)
                                                .size(20.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(if (isSelected) DeepAccent else Color(0xAA090B10))
                                                .border(1.dp, if (isSelected) Color.White else DeepTextSub, RoundedCornerShape(4.dp)),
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
                                            .padding(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xAA090B10))
                                            .clickable { actionItem = item }
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text("⋮", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                val appCtx = androidx.compose.ui.platform.LocalContext.current
                                var dirAppLabel by remember(item.name, item.isDir) {
                                    mutableStateOf(if (item.isDir) AppFolderIconCache.getCached(item.name)?.label else null)
                                }
                                var dirMeta by remember(item.path, showHidden, metaVersion, item.isDir) {
                                    mutableStateOf(if (item.isDir) FolderMetaCache.getDeep(item.path, showHidden) else null)
                                }
                                LaunchedEffect(item.name, item.isDir) {
                                    if (item.isDir && dirAppLabel == null && !AppFolderIconCache.isKnownMiss(item.name)) {
                                        AppFolderIconCache.load(appCtx, item.name) { meta -> dirAppLabel = meta?.label }
                                    }
                                }
                                LaunchedEffect(item.path, showHidden, metaVersion, item.isDir) {
                                    if (item.isDir && dirMeta == null) {
                                        FolderMetaCache.loadDeep(item.path, showHidden) { dirMeta = it }
                                    }
                                }
                                val cleanAppLabel = dirAppLabel?.takeIf { it != item.name }
                                val countStr = dirMeta?.let { FolderMetaCache.format(it, compact = cols >= 4) }
                                Text(
                                    text = item.name,
                                    color = DeepTextMain,
                                    fontSize = if (cols >= 4) 10.sp else 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        item.isDir && cleanAppLabel != null && countStr != null ->
                                            if (cols >= 4) "$cleanAppLabel·$countStr" else "$cleanAppLabel • $countStr"
                                        item.isDir && countStr != null -> countStr
                                        item.isDir && cleanAppLabel != null -> cleanAppLabel
                                        item.isDir -> "Thư mục"
                                        else -> FileOps.formatSize(item.size)
                                    },
                                    color = when {
                                        item.isDir && cleanAppLabel != null -> Color(0xFF93C5FD)
                                        item.isDir -> DeepAccent
                                        else -> DeepTextSub
                                    },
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

    // Hop thoai thao tac 1 muc vung sau
    actionItem?.let { target ->
        AlertDialog(
            onDismissRequest = { actionItem = null },
            containerColor = DeepCardDark,
            title = { Text(target.name, color = DeepTextMain, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                ScrollableDialogColumn(maxHeight = 440.dp, spacedBy = 6.dp, thumbColor = DeepAccent) {
                    if (!target.isDir && FileOps.mediaKindOf(java.io.File(target.name)) != null) {
                        DeepDialogBtn("Mở xem (ảnh / video / âm thanh)") {
                            actionItem = null
                            openDeepItem(target)
                        }
                    }
                    if (!target.isDir) {
                        DeepDialogBtn(if (DocumentStudio.isDocument(target.name)) "Mở xem / Sửa tài liệu" else "Mở bằng Trình soạn thảo chữ") {
                            actionItem = null
                            val isDoc = DocumentStudio.isDocument(target.name)
                            onOpenDocument(DocSource.Deep(target.path, target.name, target.size, forceTextEditor = !isDoc))
                        }
                    }
                    DeepDialogBtn("Thêm vào Rổ trắng") {
                        actionItem = null
                        onAddWhitelist(listOf(WhitelistItem.Deep(target.path, target.name, target.isDir, target.size, target.lastModified)))
                    }
                    DeepDialogBtn("Chép vào khay nhớ tạm") {
                        actionItem = null
                        putDeepClipboard(ClipboardMode.COPY, listOf(target))
                    }
                    DeepDialogBtn("Cắt (dời) vào khay nhớ tạm") {
                        actionItem = null
                        putDeepClipboard(ClipboardMode.CUT, listOf(target))
                    }
                    DeepDialogBtn("Chọn nhiều mục") {
                        actionItem = null
                        if (target.path !in selectedPaths) {
                            selectedPaths = selectedPaths + target.path
                            deepRangeAnchors = deepRangeAnchors + target.path
                        }
                    }
                    DeepDialogBtn("Đổi tên") {
                        actionItem = null
                        renameTarget = target
                    }
                    DeepDialogBtn("Chi tiết & SHA-256") {
                        actionItem = null
                        detailTarget = target
                        detailSha = if (target.isDir) "(Thư mục)" else "Đang tính..."
                        if (!target.isDir) {
                            DeepUiRunner.run(
                                work = { DeepBridgeClient.sha256(target.path) },
                                onDone = { r -> detailSha = r.getOrElse { "Lỗi: ${it.message}" } }
                            )
                        }
                    }
                    DeepDialogBtn("Xóa", danger = true) {
                        actionItem = null
                        deleteTarget = target
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionItem = null }) { Text("Đóng", color = DeepTextSub) }
            }
        )
    }

    // Tao thu muc moi trong vung sau
    if (showNewFolder) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            containerColor = DeepCardDark,
            title = { Text("Tạo thư mục vùng sâu", color = DeepTextMain, fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text("Tên thư mục mới") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = name.trim()
                    if (clean.isEmpty()) return@TextButton
                    showNewFolder = false
                    DeepUiRunner.run(
                        work = { DeepBridgeClient.mkdir(curPath, clean) },
                        onDone = { r ->
                            r.fold(
                                onSuccess = {
                                    onStatus("Đã tạo thư mục $clean")
                                    reload()
                                },
                                onFailure = { onStatus("Lỗi tạo thư mục: ${it.message}") }
                            )
                        }
                    )
                }) { Text("Tạo", color = DeepAccent) }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolder = false }) { Text("Hủy", color = DeepTextSub) }
            }
        )
    }

    // Doi ten
    renameTarget?.let { target ->
        var newName by remember(target.path) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = DeepCardDark,
            title = { Text("Đổi tên", color = DeepTextMain, fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = newName.trim()
                    if (clean.isEmpty() || clean == target.name) {
                        renameTarget = null
                        return@TextButton
                    }
                    renameTarget = null
                    DeepUiRunner.run(
                        work = { DeepBridgeClient.rename(target.path, clean) },
                        onDone = { r ->
                            r.fold(
                                onSuccess = {
                                    onStatus("Đã đổi tên thành $clean")
                                    reload()
                                },
                                onFailure = { onStatus("Lỗi đổi tên: ${it.message}") }
                            )
                        }
                    )
                }) { Text("Lưu", color = DeepAccent) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Hủy", color = DeepTextSub) }
            }
        )
    }

    // Xac nhan xoa 1 muc
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = DeepCardDark,
            title = { Text("Xóa khỏi vùng sâu?", color = DeepDanger, fontSize = 15.sp) },
            text = { Text("Xóa vĩnh viễn \"${target.name}\"? Thao tác này không thể hoàn tác.", color = DeepTextMain, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    onDeleteDeepBatch(listOf(target)) { reload() }
                }) { Text("Xóa", color = DeepDanger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Hủy", color = DeepTextSub) }
            }
        )
    }

    // Xac nhan xoa hang loat
    if (showBatchDeleteConfirm && selectedPaths.isNotEmpty()) {
        val targets = items.filter { it.path in selectedPaths }
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            containerColor = DeepCardDark,
            title = { Text("Xóa ${targets.size} mục vùng sâu?", color = DeepDanger, fontSize = 15.sp) },
            text = { Text("Xóa vĩnh viễn ${targets.size} tệp/thư mục đang chọn? Không thể hoàn tác.", color = DeepTextMain, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showBatchDeleteConfirm = false
                    selectedPaths = emptySet()
                    deepRangeAnchors = emptyList()
                    onDeleteDeepBatch(targets) { reload() }
                }) { Text("Xóa hết", color = DeepDanger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text("Hủy", color = DeepTextSub) }
            }
        )
    }

    // Chi tiet & SHA-256
    detailTarget?.let { target ->
        val deepFields = listOf(
            DetailCopyField("Tên", target.name),
            DetailCopyField("Loại", if (target.isDir) "Thư mục" else "Tệp"),
            DetailCopyField("Đường dẫn", target.path, mono = true),
            DetailCopyField("Dung lượng", if (target.isDir) "Thư mục" else "${FileOps.formatSize(target.size)} (${target.size} bytes)"),
            DetailCopyField("Sửa đổi", FileOps.formatTime(target.lastModified)),
            DetailCopyField("SHA-256", detailSha ?: "", mono = true)
        )
        ItemDetailCopyDialog(
            title = "Chi tiết tệp vùng sâu",
            fields = deepFields,
            containerColor = DeepCardDark,
            accentColor = DeepAccent,
            textMainColor = DeepTextMain,
            textSubColor = DeepTextSub,
            onDismiss = { detailTarget = null }
        )
    }

    // Xem truoc tep chu
    textPreview?.let { (title, body) ->
        AlertDialog(
            onDismissRequest = { textPreview = null },
            containerColor = DeepCardDark,
            title = { Text(title, color = DeepTextMain, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(FmTheme.c.bg)
                        .padding(8.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(body, color = DeepTextMain, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = {
                TextButton(onClick = { textPreview = null }) { Text("Đóng", color = DeepAccent) }
            }
        )
    }
}

@Composable
private fun DeepSmallBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(FmTheme.c.surfaceAlt)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp)
    ) {
        Text(label, color = DeepTextMain, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DeepDialogBtn(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (danger) Color(0xFF450A0A) else DeepTileBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            color = if (danger) DeepDanger else DeepTextMain,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
