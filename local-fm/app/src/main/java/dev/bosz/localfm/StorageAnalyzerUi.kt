package dev.bosz.localfm

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

private val AzCardDark: Color get() = FmTheme.c.surface
private val AzTileBg: Color get() = FmTheme.c.surfaceElevated
private val AzBorder: Color get() = FmTheme.c.border
private val AzAccent: Color get() = FmTheme.c.accent
private val AzGreen: Color get() = FmTheme.c.green
private val AzAmber: Color get() = FmTheme.c.accentGold
private val AzDanger: Color get() = FmTheme.c.danger
private val AzTextMain: Color get() = FmTheme.c.textMain
private val AzTextSub: Color get() = FmTheme.c.textSub

private enum class AnalyzerTab(val label: String) {
    OVERVIEW("Toàn cảnh & Cây"),
    JUNK("Dọn rác"),
    DUPLICATES("Trùng lặp"),
    REORG("Nặng & Gom gọn")
}

@Composable
fun StorageAnalyzerScreen(
    rootDir: File,
    termuxTreeUri: Uri?,
    deepConnected: Boolean,
    onBackHome: () -> Unit,
    onRegisterBack: ((() -> Boolean)?) -> Unit,
    onOpenLocalDir: (File) -> Unit,
    onOpenLocalFile: (FileItem, List<FileItem>) -> Unit,
    onDeleteLocalPaths: (List<String>, () -> Unit) -> Unit,
    onDeleteDeepPaths: (List<String>, () -> Unit) -> Unit,
    onRefreshStorage: () -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val rootPath = remember(rootDir) { rootDir.path.trimEnd('/') }

    var activeTab by remember { mutableStateOf(AnalyzerTab.OVERVIEW) }
    var snapshot by remember { mutableStateOf<StorageSnapshot?>(StorageAnalyzerEngine.lastSnapshot()) }
    var busyMessage by remember { mutableStateOf<String?>(null) }
    var lastSyncReport by remember { mutableStateOf<SyncReport?>(null) }

    // Tab 1: Drill-down thu muc
    var currentTreePath by remember { mutableStateOf(rootPath) }

    // Tab 2: Chon rac
    var selectedJunkIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedJunkGroups by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmJunkDelete by remember { mutableStateOf(false) }

    // Tab 3: Trung lap
    var dupGroups by remember { mutableStateOf<List<DuplicateGroup>>(emptyList()) }
    var dupScanned by remember { mutableStateOf(false) }
    var dupScanComplete by remember { mutableStateOf(false) }
    var dupStatus by remember { mutableStateOf("Chưa quét trùng lặp — cần chỉ mục LOCAL hoàn chỉnh và mới") }
    var selectedDupPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDupDelete by remember { mutableStateOf(false) }

    // Tab 4: Tep nang & Reorg
    var largeThresholdMb by remember { mutableStateOf(50) }
    var reorgDir by remember { mutableStateOf(File(rootDir, "Download")) }
    var reorgMode by remember { mutableStateOf(ReorgMode.BY_TYPE) }
    var reorgPlan by remember { mutableStateOf<ReorgPlan?>(null) }
    var confirmReorgRun by remember { mutableStateOf(false) }
    var undoAvailable by remember { mutableStateOf(StorageAnalyzerEngine.lastUndo() != null) }
    var confirmUndo by remember { mutableStateOf(false) }

    fun applySnapshot(snap: StorageSnapshot) {
        snapshot = snap
        val defaults = HashSet<String>()
        for (g in snap.junkGroups) {
            for (it in g.items) {
                if (it.defaultSelected) defaults.add(it.id)
            }
        }
        selectedJunkIds = defaults
        if (snap.dirStats[currentTreePath] == null) currentTreePath = rootPath
    }

    fun runFastLoad() {
        busyMessage = "Đang dựng nhanh bản đồ dung lượng từ RAM..."
        Thread({
            val snap = StorageAnalyzerEngine.buildSnapshotFromCurrentData(
                context = context,
                rootDir = rootDir,
                deepIncluded = lastSyncReport?.deepComplete == true,
                termuxIncluded = lastSyncReport?.safComplete == true,
                localComplete = RamFileIndex.lastScanReport()?.complete == true
            )
            mainHandler.post {
                applySnapshot(snap)
                busyMessage = null
            }
        }, "lfm-az-fast").start()
    }

    fun runFullSyncAndAnalyze() {
        busyMessage = "Đang đồng bộ chỉ mục 3 vùng..."
        UnifiedIndexSync.syncAllRegions(
            context = context,
            rootDir = rootDir,
            termuxTreeUri = termuxTreeUri,
            includeDeep = deepConnected,
            onProgress = { msg -> mainHandler.post { busyMessage = msg } },
            onDone = { rep ->
                val snap = StorageAnalyzerEngine.buildSnapshotFromCurrentData(
                    context = context,
                    rootDir = rootDir,
                    deepIncluded = rep.deepComplete,
                    termuxIncluded = rep.safComplete,
                    localComplete = rep.localComplete
                )
                mainHandler.post {
                    lastSyncReport = rep
                    applySnapshot(snap)
                    busyMessage = null
                    onRefreshStorage()
                    val tail = if (rep.totalPruned > 0) " • dọn ${rep.totalPruned} tệp ma" else ""
                    onStatus(
                        "Đồng bộ 3 vùng xong (${rep.elapsedMs}ms): Máy ${rep.localCount}" +
                            (if (rep.safConnected) " • Termux ${rep.safCount}" else "") +
                            (if (rep.deepConnected) " • Vùng sâu ${rep.deepCount}" else "") + tail
                    )
                }
            }
        )
    }

    fun runDuplicateScan() {
        if (RamFileIndex.isBuilding() || UnifiedIndexSync.isSyncing()) {
            onStatus("Đang có lượt đồng bộ/quét khác chạy.")
            return
        }

        val report = RamFileIndex.lastScanReport()
        val indexAge = System.currentTimeMillis() - RamFileIndex.lastBuildTime()

        if (report?.complete != true ||
            indexAge < 0L ||
            indexAge > 180_000L
        ) {
            dupScanned = false
            dupScanComplete = false
            selectedDupPaths = emptySet()
            dupStatus =
                "Chỉ mục LOCAL chưa đủ mới hoặc chưa xác nhận hoàn chỉnh. Đang đồng bộ lại..."
            onStatus(dupStatus)
            runFullSyncAndAnalyze()
            return
        }

        val entries = RamFileIndex.currentEntries()
        busyMessage = "Đang săn trùng lặp 3 tầng..."
        dupScanComplete = false
        selectedDupPaths = emptySet()

        StorageAnalyzerEngine.scanDuplicatesAsync(
            entries = entries,
            minSizeBytes = 1024L,
            onProgress = { message ->
                mainHandler.post {
                    dupStatus = message
                    busyMessage = message
                }
            },
            onDone = { result ->
                mainHandler.post {
                    dupGroups = result.groups
                    dupScanned = true
                    dupScanComplete = result.complete
                    busyMessage = null
                    selectedDupPaths = emptySet()

                    val waste = result.groups.sumOf { it.wastedBytes }

                    dupStatus = when {
                        !result.complete ->
                            "SCAN CHƯA HOÀN CHỈNH: ${result.failedFiles} tệp lỗi. " +
                                "Không được phép xóa. " +
                                (result.reason ?: "Hãy đồng bộ và quét lại.")

                        result.groups.isEmpty() ->
                            "Không phát hiện tệp trùng lặp trong phạm vi đã quét " +
                                "(${result.elapsedMs}ms)"

                        else ->
                            "Tìm thấy ${result.groups.size} nhóm trùng • " +
                                "có thể giải phóng ${FileOps.formatSize(waste)} " +
                                "(${result.elapsedMs}ms)"
                    }
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        if (RamFileIndex.count() == 0) {
            runFullSyncAndAnalyze()
        } else {
            runFastLoad()
        }
    }

    DisposableEffect(activeTab, currentTreePath, rootPath) {
        onRegisterBack {
            if (activeTab == AnalyzerTab.OVERVIEW && currentTreePath != rootPath) {
                val parent = currentTreePath.substringBeforeLast('/', rootPath)
                currentTreePath = if (parent.length < rootPath.length) rootPath else parent
                true
            } else {
                false
            }
        }
        onDispose { onRegisterBack(null) }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Thanh dieu khien dau trang Analyzer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(AzCardDark)
                .border(0.8.dp, AzBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Phân tích dung lượng", color = AzTextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                val sub = when {
                    busyMessage != null -> busyMessage!!
                    lastSyncReport != null -> {
                        val r = lastSyncReport!!
                        "3 vùng: Máy ${r.localCount}" +
                            (if (r.safConnected) " • Termux ${r.safCount}" else "") +
                            (if (r.deepConnected) " • Sâu ${r.deepCount}" else "") +
                            (if (r.totalPruned > 0) " • -${r.totalPruned} ma" else "")
                    }
                    snapshot != null -> "${snapshot!!.totalLocalFiles} tệp • ${snapshot!!.totalLocalDirs} thư mục (${snapshot!!.scanMs}ms)"
                    else -> "Đang chuẩn bị..."
                }
                Text(sub, color = if (busyMessage != null) AzAmber else AzTextSub, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (busyMessage == null) FmTheme.c.selectionBg else AzTileBg)
                    .border(0.8.dp, if (busyMessage == null) AzAccent else AzBorder, RoundedCornerShape(8.dp))
                    .clickable(enabled = busyMessage == null) { runFullSyncAndAnalyze() }
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text(
                    if (busyMessage == null) "↻ Đồng bộ 3 vùng" else "Đang quét...",
                    color = if (busyMessage == null) AzAccent else AzTextSub,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (busyMessage != null) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = AzAccent,
                trackColor = AzTileBg
            )
        }

        // 4 the cong viec
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AnalyzerTab.values().forEach { tab ->
                val sel = (activeTab == tab)
                val badge = when (tab) {
                    AnalyzerTab.JUNK -> snapshot?.junkGroups?.sumOf { it.items.size }?.takeIf { it > 0 }?.let { " ($it)" } ?: ""
                    AnalyzerTab.DUPLICATES -> dupGroups.size.takeIf { it > 0 }?.let { " ($it)" } ?: ""
                    else -> ""
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (sel) FmTheme.c.selectionBg else AzCardDark)
                        .border(0.9.dp, if (sel) AzAccent else AzBorder, RoundedCornerShape(14.dp))
                        .clickable { activeTab = tab }
                        .padding(horizontal = 11.dp, vertical = 6.dp)
                ) {
                    Text(
                        "${tab.label}$badge",
                        color = if (sel) AzAccent else AzTextMain,
                        fontSize = 12.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        val snap = snapshot
        if (snap == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(busyMessage ?: "Đang đọc dung lượng...", color = AzTextSub, fontSize = 13.sp)
            }
            return@Column
        }

        when (activeTab) {
            AnalyzerTab.OVERVIEW -> {
                val curStat = snap.dirStats[currentTreePath] ?: snap.dirStats[rootPath]
                val parentTotal = (curStat?.totalBytes ?: 1L).coerceAtLeast(1L)
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "summary_bar") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(AzCardDark)
                                .border(0.8.dp, AzBorder, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    "Đã dùng ${FileOps.formatGb(snap.usedBytes)} / ${FileOps.formatGb(snap.totalBytes)}",
                                    color = AzTextMain,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    "Trống ${FileOps.formatGb(snap.freeBytes)}",
                                    color = AzGreen,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp
                                )
                            }
                            // Thanh mau phan bo
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(12.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF1F2736))
                            ) {
                                val denom = snap.totalBytes.coerceAtLeast(1L).toFloat()
                                AnalyzerCategory.values().forEach { c ->
                                    val b = snap.categoryBytes[c] ?: 0L
                                    val w = (b.toFloat() / denom)
                                    if (w > 0.008f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .weight(w)
                                                .background(Color(c.colorHex))
                                        )
                                    }
                                }
                                val freeW = (snap.freeBytes.toFloat() / denom)
                                if (freeW > 0.008f) {
                                    Box(Modifier.fillMaxHeight().weight(freeW).background(Color(0xFF1F2736)))
                                }
                            }
                            // Chu thich 2 cot
                            val visibleCats = AnalyzerCategory.values().filter { (snap.categoryBytes[it] ?: 0L) > 0L }
                            visibleCats.chunked(2).forEach { pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    pair.forEach { c ->
                                        val b = snap.categoryBytes[c] ?: 0L
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Box(Modifier.size(8.dp).clip(CircleShape).background(Color(c.colorHex)))
                                            Text(
                                                c.label,
                                                color = AzTextSub,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(FileOps.formatSize(b), color = AzTextMain, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                            if (!snap.localComplete || !snap.deepIncluded || !snap.termuxIncluded) {
                                val missing = buildList {
                                    if (!snap.localComplete) add("LOCAL chưa xác nhận đầy đủ")
                                    if (!snap.deepIncluded) add("DEEP chưa xác nhận đầy đủ")
                                    if (!snap.termuxIncluded) add("TERMUX chưa xác nhận đầy đủ")
                                }.joinToString(", ")
                                Text(
                                    "Dữ liệu chưa đủ để kết luận toàn vùng: $missing",
                                    color = AzAmber,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }

                    // Thanh vi tri cay thu muc
                    item(key = "tree_nav") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(AzTileBg)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (currentTreePath != rootPath) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(AzCardDark)
                                            .border(0.7.dp, AzBorder, RoundedCornerShape(6.dp))
                                            .clickable {
                                                val p = currentTreePath.substringBeforeLast('/', rootPath)
                                                currentTreePath = if (p.length < rootPath.length) rootPath else p
                                            }
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text("← Lùi", color = AzAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Text(
                                    text = currentTreePath.removePrefix(rootPath).ifEmpty { "/storage/emulated/0" },
                                    color = AzTextMain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                "Mở ↗",
                                color = AzAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onOpenLocalDir(File(currentTreePath)) }
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }

                    if (curStat != null) {
                        items(curStat.childDirPaths, key = { "dir:$it" }) { childPath ->
                            val st = snap.dirStats[childPath] ?: return@items
                            val pct = ((st.totalBytes.toFloat() / parentTotal.toFloat()) * 100f).coerceIn(0f, 100f)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(AzCardDark)
                                    .border(0.6.dp, AzBorder, RoundedCornerShape(10.dp))
                                    .clickable { currentTreePath = st.path }
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("📁 ${st.name}", color = AzTextMain, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(FileOps.formatSize(st.totalBytes), color = AzAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                                LinearProgressIndicator(
                                    progress = { (pct / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                    color = if (pct > 40f) AzDanger else AzAccent,
                                    trackColor = AzTileBg
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("${st.subDirCount} TM • ${st.fileCount} tệp", color = AzTextSub, fontSize = 11.sp)
                                    Text(String.format("%.1f%%", pct), color = AzTextSub, fontSize = 11.sp)
                                }
                            }
                        }

                        items(curStat.directFiles.take(80), key = { "file:${it.path}" }) { fe ->
                            val pct = ((fe.size.toFloat() / parentTotal.toFloat()) * 100f).coerceIn(0f, 100f)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(AzTileBg)
                                    .clickable {
                                        val f = File(fe.path)
                                        val fi = FileItem(f, fe.name, fe.path, false, fe.size, fe.lastModified)
                                        onOpenLocalFile(fi, listOf(fi))
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(fe.name, color = AzTextMain, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(String.format("%.1f%% thư mục này", pct), color = AzTextSub, fontSize = 10.5.sp)
                                }
                                Text(FileOps.formatSize(fe.size), color = AzAmber, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            AnalyzerTab.JUNK -> {
                val allJunkItems = remember(snap) { snap.junkGroups.flatMap { it.items } }
                val selectedItems = remember(allJunkItems, selectedJunkIds) { allJunkItems.filter { it.id in selectedJunkIds } }
                val selectedBytes = selectedItems.sumOf { it.size }
                val canDeleteSelected = selectedItems.isNotEmpty() &&
                    selectedItems.all { item ->
                        when (item.region) {
                            JunkTargetRegion.LOCAL -> snap.localComplete
                            JunkTargetRegion.DEEP -> snap.deepIncluded
                        }
                    }

                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AzCardDark)
                            .border(0.8.dp, AzBorder, RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Đã chọn ${selectedItems.size} mục rác", color = AzTextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("Giải phóng dự kiến: ${FileOps.formatSize(selectedBytes)}", color = AzGreen, fontSize = 11.5.sp)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selectedItems.isNotEmpty()) Color(0xFF7F1D1D) else AzTileBg)
                                .border(0.8.dp, if (selectedItems.isNotEmpty()) AzDanger else AzBorder, RoundedCornerShape(8.dp))
                                .clickable(enabled = canDeleteSelected) { confirmJunkDelete = true }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text("Xóa rác", color = if (selectedItems.isNotEmpty()) Color.White else AzTextSub, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (snap.junkGroups.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("Máy rất sạch — không phát hiện nhóm rác nào.", color = AzGreen, fontSize = 13.sp)
                        }
                    } else {
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(snap.junkGroups, key = { it.id }) { grp ->
                                val expanded = grp.id in expandedJunkGroups
                                val selInGrp = grp.items.count { it.id in selectedJunkIds }
                                val riskColor = if (grp.risk == JunkRisk.SAFE) AzGreen else AzAmber
                                val riskLabel = if (grp.risk == JunkRisk.SAFE) "AN TOÀN" else "XEM KỸ"
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(11.dp))
                                        .background(AzCardDark)
                                        .border(0.8.dp, riskColor.copy(alpha = 0.45f), RoundedCornerShape(11.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            expandedJunkGroups = if (expanded) expandedJunkGroups - grp.id else expandedJunkGroups + grp.id
                                        },
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(riskLabel, color = riskColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                Text(grp.title, color = AzTextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Text("${grp.subtitle} • ${grp.items.size} mục (${FileOps.formatSize(grp.totalBytes)})", color = AzTextSub, fontSize = 11.sp)
                                        }
                                        Text(
                                            if (selInGrp == grp.items.size) "Bỏ hết" else "Chọn hết",
                                            color = AzAccent,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable {
                                                    val ids = grp.items.map { it.id }.toSet()
                                                    selectedJunkIds = if (selInGrp == grp.items.size) selectedJunkIds - ids else selectedJunkIds + ids
                                                }
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                        )
                                        Text(if (expanded) "▲" else "▼", color = AzTextSub, fontSize = 12.sp)
                                    }

                                    if (expanded) {
                                        grp.items.take(80).forEach { it ->
                                            val checked = it.id in selectedJunkIds
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (checked) Color(0xFF1E293B) else AzTileBg)
                                                    .clickable {
                                                        selectedJunkIds = if (checked) selectedJunkIds - it.id else selectedJunkIds + it.id
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(if (checked) "☑" else "☐", color = if (checked) AzAccent else AzTextSub, fontSize = 14.sp)
                                                Spacer(Modifier.width(7.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(it.name, color = AzTextMain, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(it.detail, color = AzTextSub, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                Text(FileOps.formatSize(it.size), color = AzAmber, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                        if (grp.items.size > 80) {
                                            Text("... còn ${grp.items.size - 80} mục nữa (dùng nút Chọn hết ở trên)", color = AzTextSub, fontSize = 10.5.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnalyzerTab.DUPLICATES -> {
                val selWaste = remember(dupGroups, selectedDupPaths) {
                    var sum = 0L
                    for (g in dupGroups) {
                        for (f in g.files) if (f.path in selectedDupPaths) sum += f.size
                    }
                    sum
                }
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AzCardDark)
                            .border(0.8.dp, AzBorder, RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Phạm vi: chỉ LOCAL • không quét TERMUX/DEEP.", color = AzTextSub, fontSize = 10.5.sp)
                        Text(dupStatus, color = AzTextMain, fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(FmTheme.c.selectionBg)
                                    .border(0.8.dp, AzAccent, RoundedCornerShape(8.dp))
                                    .clickable(enabled = busyMessage == null) { runDuplicateScan() }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(if (dupScanned) "↻ Quét lại trùng lặp" else "🔍 Quét trùng lặp 3 tầng", color = AzAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selectedDupPaths.isNotEmpty()) Color(0xFF7F1D1D) else AzTileBg)
                                    .border(0.8.dp, if (selectedDupPaths.isNotEmpty()) AzDanger else AzBorder, RoundedCornerShape(8.dp))
                                    .clickable(
                                        enabled = selectedDupPaths.isNotEmpty() &&
                                            dupScanned &&
                                            dupScanComplete &&
                                            busyMessage == null
                                    ) { confirmDupDelete = true }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    if (selectedDupPaths.isNotEmpty()) "Xóa ${selectedDupPaths.size} bản thừa (${FileOps.formatSize(selWaste)})" else "Xóa bản thừa",
                                    color = if (selectedDupPaths.isNotEmpty()) Color.White else AzTextSub,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(dupGroups, key = { it.sha256 }) { grp ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(AzCardDark)
                                    .border(0.8.dp, AzBorder, RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("${grp.files.size} bản giống hệt • ${FileOps.formatSize(grp.fileSize)}/bản", color = AzTextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    Text("Tiết kiệm ${FileOps.formatSize(grp.wastedBytes)}", color = AzGreen, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Text("SHA-256: ${grp.sha256.take(16)}...", color = AzTextSub, fontSize = 10.sp)
                                grp.files.forEachIndexed { idx, fe ->
                                    val checked = fe.path in selectedDupPaths
                                    val isRecKeep = idx == grp.recommendedKeepIndex
                                    val selectedCountInGrp = grp.files.count { it.path in selectedDupPaths }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (checked) Color(0xFF2B171B) else AzTileBg)
                                            .clickable(enabled = dupScanComplete) {
                                                if (!checked && selectedCountInGrp >= grp.files.size - 1) {
                                                    onStatus("Đã khóa chống xóa trắng cả nhóm — luôn giữ lại ít nhất 1 bản!")
                                                } else {
                                                    selectedDupPaths = if (checked) selectedDupPaths - fe.path else selectedDupPaths + fe.path
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(if (checked) "☑" else "☐", color = if (checked) AzDanger else AzGreen, fontSize = 14.sp)
                                        Spacer(Modifier.width(7.dp))
                                        Column(Modifier.weight(1f)) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text(fe.name, color = AzTextMain, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                                if (isRecKeep) {
                                                    Text("GIỮ GỐC", color = AzGreen, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                            Text(fe.parent.removePrefix(rootPath).ifEmpty { "/" }, color = AzTextSub, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Text(
                                            "Xem",
                                            color = AzAccent,
                                            fontSize = 11.sp,
                                            modifier = Modifier
                                                .clickable {
                                                    val f = File(fe.path)
                                                    val fi = FileItem(f, fe.name, fe.path, false, fe.size, fe.lastModified)
                                                    onOpenLocalFile(fi, listOf(fi))
                                                }
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnalyzerTab.REORG -> {
                val filteredLarge = remember(snap, largeThresholdMb) {
                    val minB = largeThresholdMb.toLong() * 1024L * 1024L
                    snap.largeFiles.filter { it.size >= minB }
                }
                val presetDirs = remember(rootDir) {
                    listOf(
                        "Download" to File(rootDir, "Download"),
                        "Documents" to File(rootDir, "Documents"),
                        "Pictures" to File(rootDir, "Pictures"),
                        "Thư mục đang soi" to File(currentTreePath)
                    ).distinctBy { it.second.path }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Khu 1: Tai cau truc nhanh (Smart Reorg)
                    item(key = "reorg_box") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(AzCardDark)
                                .border(0.8.dp, AzAccent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Gom gọn thư mục lộn xộn (Chạy thử + Hoàn tác)", color = AzTextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                if (undoAvailable) {
                                    Text(
                                        "↩ Hoàn tác",
                                        color = AzAmber,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF2B2110))
                                            .clickable { confirmUndo = true }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            Text("Thư mục đích: ${reorgDir.path.removePrefix(rootPath).ifEmpty { "/" }} (chỉ gom tệp lẻ cấp 1, giữ nguyên thư mục con)", color = AzTextSub, fontSize = 11.sp)

                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                presetDirs.forEach { (lbl, dir) ->
                                    val sel = reorgDir.path == dir.path
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (sel) FmTheme.c.selectionBg else AzTileBg)
                                            .border(0.7.dp, if (sel) AzAccent else AzBorder, RoundedCornerShape(12.dp))
                                            .clickable { reorgDir = dir; reorgPlan = null }
                                            .padding(horizontal = 9.dp, vertical = 5.dp)
                                    ) {
                                        Text(lbl, color = if (sel) AzAccent else AzTextMain, fontSize = 11.sp)
                                    }
                                }
                            }

                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ReorgMode.values().forEach { m ->
                                    val sel = reorgMode == m
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(if (sel) Color(0xFF064E3B) else AzTileBg)
                                            .border(0.8.dp, if (sel) AzGreen else AzBorder, RoundedCornerShape(9.dp))
                                            .clickable { reorgMode = m; reorgPlan = null }
                                            .padding(8.dp)
                                    ) {
                                        Text(m.label, color = if (sel) AzGreen else AzTextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        Text(m.desc, color = AzTextSub, fontSize = 10.sp, maxLines = 2)
                                    }
                                }
                            }

                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(FmTheme.c.selectionBg)
                                        .border(0.8.dp, AzAccent, RoundedCornerShape(8.dp))
                                        .clickable {
                                            val built = runCatching {
                                                StorageAnalyzerEngine.buildReorgPlan(
                                                    reorgDir,
                                                    reorgMode
                                                )
                                            }
                                            reorgPlan = built.getOrNull()
                                            built.exceptionOrNull()?.let {
                                                onStatus(
                                                    "Không tạo được preview: " +
                                                        (it.message ?: it.javaClass.simpleName)
                                                )
                                            }
                                        }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Xem trước (Chạy thử)", color = AzAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                                val curPlan = reorgPlan
                                if (curPlan != null && curPlan.moves.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF059669))
                                            .clickable { confirmReorgRun = true }
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("Thực hiện gom (${curPlan.moves.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                }
                            }

                            reorgPlan?.let { p ->
                                if (p.moves.isEmpty()) {
                                    Text("Không có tệp lẻ nào cần gom trong thư mục này.", color = AzGreen, fontSize = 11.5.sp)
                                } else {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(AzTileBg)
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text("Dự kiến dời ${p.moves.size} tệp (${FileOps.formatSize(p.totalBytes)}) • bỏ qua ${p.skippedProtected} tệp ẩn/bảo vệ:", color = AzTextMain, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                        p.folderSummary.forEach { (folder, pair) ->
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("→ $folder/", color = AzAccent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                                Text("${pair.first} tệp (${FileOps.formatSize(pair.second)})", color = AzTextSub, fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Khu 2: Tep nang nhat
                    item(key = "large_header") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Tệp nặng nhất (${filteredLarge.size})", color = AzTextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(50, 100, 500).forEach { mb ->
                                    val sel = largeThresholdMb == mb
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (sel) FmTheme.c.selectionBg else AzCardDark)
                                            .border(0.7.dp, if (sel) AzAccent else AzBorder, RoundedCornerShape(10.dp))
                                            .clickable { largeThresholdMb = mb }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(">${mb}MB", color = if (sel) AzAccent else AzTextSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }

                    items(filteredLarge.take(120), key = { "lg:${it.path}" }) { fe ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(AzCardDark)
                                .border(0.6.dp, AzBorder, RoundedCornerShape(9.dp))
                                .clickable {
                                    val f = File(fe.path)
                                    val fi = FileItem(f, fe.name, fe.path, false, fe.size, fe.lastModified)
                                    onOpenLocalFile(fi, listOf(fi))
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(fe.name, color = AzTextMain, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${fe.parent.removePrefix(rootPath).ifEmpty { "/" }} • ${FileOps.formatTime(fe.lastModified)}", color = AzTextSub, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.width(6.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                Text(FileOps.formatSize(fe.size), color = AzDanger, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Text(
                                    "Thư mục ↗",
                                    color = AzAccent,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.clickable { onOpenLocalDir(File(fe.parent)) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Hop thoai xac nhan xoa rac
    if (confirmJunkDelete) {
        val snapNow = snapshot
        val allItems = snapNow?.junkGroups?.flatMap { it.items } ?: emptyList()
        val chosen = allItems.filter { it.id in selectedJunkIds }
        val totalSz = chosen.sumOf { it.size }

        AlertDialog(
            onDismissRequest = { confirmJunkDelete = false },
            containerColor = AzCardDark,
            title = {
                Text(
                    "Xác nhận dọn ${chosen.size} mục rác?",
                    color = AzTextMain,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    "Sẽ xóa vĩnh viễn ${chosen.size} mục " +
                        "(giải phóng khoảng ${FileOps.formatSize(totalSz)}). " +
                        "Chỉ thực hiện khi vùng nguồn đã quét hoàn chỉnh.",
                    color = AzTextSub,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val latestSnap = snapshot
                    val latestItems =
                        latestSnap?.junkGroups?.flatMap { it.items } ?: emptyList()
                    val latestChosen =
                        latestItems.filter { it.id in selectedJunkIds }

                    val safeNow =
                        latestSnap != null &&
                        latestChosen.isNotEmpty() &&
                        latestChosen.size == selectedJunkIds.size &&
                        latestChosen.all { item ->
                            when (item.region) {
                                JunkTargetRegion.LOCAL -> latestSnap.localComplete
                                JunkTargetRegion.DEEP -> latestSnap.deepIncluded
                            }
                        }

                    confirmJunkDelete = false

                    if (!safeNow) {
                        onStatus(
                            "Đã khóa thao tác: snapshot thay đổi hoặc vùng nguồn chưa quét hoàn chỉnh."
                        )
                    } else {
                        val localPaths = latestChosen
                            .filter { it.region == JunkTargetRegion.LOCAL }
                            .map { it.path }

                        val deepPaths = latestChosen
                            .filter { it.region == JunkTargetRegion.DEEP }
                            .map { it.path }

                        if (localPaths.isNotEmpty()) {
                            onDeleteLocalPaths(localPaths) {
                                if (deepPaths.isNotEmpty()) {
                                    onDeleteDeepPaths(deepPaths) {
                                        runFullSyncAndAnalyze()
                                    }
                                } else {
                                    runFullSyncAndAnalyze()
                                }
                            }
                        } else if (deepPaths.isNotEmpty()) {
                            onDeleteDeepPaths(deepPaths) {
                                runFullSyncAndAnalyze()
                            }
                        }
                    }
                }) {
                    Text("Xóa ngay", color = AzDanger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmJunkDelete = false }) {
                    Text("Hủy", color = AzTextSub)
                }
            }
        )
    }

    // Hop thoai xac nhan xoa trung lap
    if (confirmDupDelete) {
        val paths = selectedDupPaths.toSet()
        val groupsAtConfirm = dupGroups

        AlertDialog(
            onDismissRequest = { confirmDupDelete = false },
            containerColor = AzCardDark,
            title = {
                Text(
                    "Xóa ${paths.size} bản trùng thừa?",
                    color = AzTextMain,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    "Ứng dụng sẽ xác minh lại metadata và SHA-256 của toàn bộ " +
                        "nhóm liên quan. Nếu dữ liệu đã thay đổi hoặc không còn " +
                        "bản giữ lại, thao tác sẽ bị từ chối.",
                    color = AzTextSub,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDupDelete = false

                    if (!dupScanComplete || paths.isEmpty()) {
                        onStatus("Kết quả scan không còn hợp lệ. Hãy quét lại.")
                    } else {
                        busyMessage = "Đang xác minh lại các nhóm trùng lặp..."

                        StorageAnalyzerEngine.validateDuplicateDeletionAsync(
                            groups = groupsAtConfirm,
                            selectedPaths = paths
                        ) { validation ->
                            mainHandler.post {
                                val safePaths = validation.getOrNull()

                                if (safePaths == null) {
                                    busyMessage = null
                                    dupScanComplete = false
                                    selectedDupPaths = emptySet()
                                    dupStatus =
                                        "Đã khóa xóa vì dữ liệu thay đổi: " +
                                            (validation.exceptionOrNull()?.message
                                                ?: "Không xác minh được nhóm")
                                    onStatus(dupStatus)
                                } else {
                                    dupScanComplete = false

                                    onDeleteLocalPaths(safePaths) {
                                        selectedDupPaths = emptySet()
                                        dupGroups = emptyList()
                                        dupScanned = false
                                        dupScanComplete = false
                                        runFullSyncAndAnalyze()
                                    }
                                }
                            }
                        }
                    }
                }) {
                    Text(
                        "Xác minh và xóa",
                        color = AzDanger,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDupDelete = false }) {
                    Text("Hủy", color = AzTextSub)
                }
            }
        )
    }

    // Hop thoai xac nhan gom thu muc
    if (confirmReorgRun && reorgPlan != null) {
        val planNow = reorgPlan!!

        AlertDialog(
            onDismissRequest = { confirmReorgRun = false },
            containerColor = AzCardDark,
            title = {
                Text(
                    "Thực hiện gom ${planNow.moves.size} tệp?",
                    color = AzTextMain,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    "Ứng dụng sẽ kiểm tra lại inventory, nguồn và đích trước " +
                        "khi di chuyển. Nếu preview đã cũ, không tệp nào được " +
                        "di chuyển và mày phải tạo preview mới.",
                    color = AzTextSub,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReorgRun = false
                    busyMessage = "Đang xác minh preview và gom tệp..."

                    StorageAnalyzerEngine.executeReorgPlanAsync(planNow) { res ->
                        mainHandler.post {
                            undoAvailable = res.undoAvailable
                            reorgPlan = null

                            if (res.ok == 0 && res.fail > 0) {
                                busyMessage = null
                                onStatus(
                                    "Không thực hiện thao tác: ${res.firstErr}. " +
                                        "Hãy tạo preview mới."
                                )
                            } else {
                                onStatus(
                                    if (res.fail == 0) {
                                        "Đã gom xong ${res.ok} tệp (có sẵn Hoàn tác)"
                                    } else {
                                        "Gom xong ${res.ok}, lỗi ${res.fail} (${res.firstErr})"
                                    }
                                )
                                runFullSyncAndAnalyze()
                            }
                        }
                    }
                }) {
                    Text("Gom ngay", color = AzGreen, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReorgRun = false }) {
                    Text("Hủy", color = AzTextSub)
                }
            }
        )
    }

    // Hop thoai xac nhan Hoan tac
    if (confirmUndo) {
        AlertDialog(
            onDismissRequest = { confirmUndo = false },
            containerColor = AzCardDark,
            title = {
                Text(
                    "Hoàn tác lượt gom gần nhất?",
                    color = AzTextMain,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    "Ứng dụng xác minh kích thước, thời gian sửa đổi và SHA-256 " +
                        "trước khi trả tệp về vị trí cũ. Tệp đổi nội dung hoặc bị " +
                        "xung đột sẽ được giữ nguyên và giữ lại trong danh sách Undo.",
                    color = AzTextSub,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUndo = false
                    busyMessage = "Đang xác minh và hoàn tác..."

                    StorageAnalyzerEngine.undoLastReorgAsync { res ->
                        mainHandler.post {
                            undoAvailable = res.undoAvailable

                            if (res.ok == 0 && res.fail > 0) {
                                busyMessage = null
                                onStatus(
                                    "Chưa hoàn tác được mục nào; nhật ký vẫn được giữ. " +
                                        "${res.firstErr}"
                                )
                            } else {
                                onStatus(
                                    if (res.fail == 0) {
                                        "Đã hoàn tác ${res.ok} tệp"
                                    } else {
                                        "Hoàn tác ${res.ok}, còn ${res.fail} lỗi " +
                                            "(${res.firstErr}). Nhật ký còn giữ mục chưa xử lý."
                                    }
                                )
                                runFullSyncAndAnalyze()
                            }
                        }
                    }
                }) {
                    Text("Hoàn tác", color = AzAmber, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUndo = false }) {
                    Text("Hủy", color = AzTextSub)
                }
            }
        )
    }

}
