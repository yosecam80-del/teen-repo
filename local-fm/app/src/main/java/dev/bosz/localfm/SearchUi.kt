package dev.bosz.localfm

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

private val SrCardDark: Color get() = FmTheme.c.surface
private val SrTileBg: Color get() = FmTheme.c.surfaceElevated
private val SrBorder: Color get() = FmTheme.c.border
private val SrAccent: Color get() = FmTheme.c.accent
private val SrGreen: Color get() = FmTheme.c.green
private val SrAmber: Color get() = FmTheme.c.accentGold
private val SrDanger: Color get() = FmTheme.c.danger
private val SrTextMain: Color get() = FmTheme.c.textMain
private val SrTextSub: Color get() = FmTheme.c.textSub

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    initialScope: SearchScope,
    rootLocalDir: File,
    localStartDir: File,
    termuxTreeUri: Uri?,
    termuxStartDocId: String?,
    deepStartDir: String,
    showHidden: Boolean,
    displayMode: DisplayMode,
    sortOrder: SortOrder,
    useRelevanceSort: Boolean,
    externalReloadTick: Int,
    searchTargets: List<SearchTarget>,
    currentContextTarget: SearchTarget?,
    whitelistTargets: List<SearchTarget>,
    onPinchZoom: (Boolean) -> Unit,
    onAddSearchTargets: (List<SearchTarget>) -> Unit,
    onRemoveSearchTarget: (String) -> Unit,
    onClearSearchTargets: () -> Unit,
    onBack: () -> Unit,
    onRegisterBack: ((() -> Boolean)?) -> Unit,
    onOpenLocalDir: (File) -> Unit,
    onOpenLocalFile: (FileItem, List<FileItem>) -> Unit,
    onOpenMediaSession: (MediaViewerSession) -> Unit,
    onOpenDocument: (DocSource) -> Unit,
    onAddWhitelist: (List<WhitelistItem>) -> Unit,
    onPutClipboard: (ClipboardMode, List<ClipboardItem>) -> Unit,
    onDeleteLocalPaths: (List<String>, () -> Unit) -> Unit,
    onDeleteSafItems: (List<SafItem>, () -> Unit) -> Unit,
    onDeleteDeepItems: (List<DeepItem>, () -> Unit) -> Unit,
    onOpenAiHub: () -> Unit = {},
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val seqRef = remember { AtomicLong(0L) }

    var scope by remember(initialScope) { mutableStateOf(initialScope) }
    var filter by remember { mutableStateOf(SearchFilter.ALL) }
    var searchContent by remember { mutableStateOf(false) }
    var searchImages by remember { mutableStateOf(false) }
    var searchVideos by remember { mutableStateOf(false) }
    var searchAi by remember { mutableStateOf(false) }
    var searchAudio by remember { mutableStateOf(false) }
    var asrSnapshot by remember { mutableStateOf(AudioAsrIndexer.liveState()) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var infoText by remember { mutableStateOf("Nhập từ khóa (hỗ trợ không dấu) hoặc chọn bộ lọc 1 chạm bên dưới") }
    var reloadTick by remember { mutableStateOf(0) }
    var aiSnapshot by remember { mutableStateOf(SemanticIndexer.liveState()) }
    var liveClockText by remember { mutableStateOf("") }
    var searchStartedAt by remember { mutableStateOf(0L) }

    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var rangeAnchors by remember { mutableStateOf<List<String>>(emptyList()) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showMediaTargetDialog by remember { mutableStateOf(false) }

    val selecting = selectedKeys.isNotEmpty()
    val effectiveTargets = remember(searchTargets, currentContextTarget, localStartDir.path) {
        if (searchTargets.isNotEmpty()) searchTargets
        else listOfNotNull(currentContextTarget ?: SearchTarget.LocalPath(localStartDir.path, true))
    }
    val displayedHits = remember(hits, sortOrder, useRelevanceSort) {
        if (useRelevanceSort) hits
        else when (sortOrder) {
            SortOrder.NEWEST -> hits.sortedWith(compareByDescending<SearchHit> { it.isDir }.thenByDescending { it.lastModified })
            SortOrder.OLDEST -> hits.sortedWith(compareByDescending<SearchHit> { it.isDir }.thenBy { it.lastModified })
            SortOrder.NAME_ASC -> hits.sortedWith(compareByDescending<SearchHit> { it.isDir }.thenBy { it.name.lowercase() })
            SortOrder.NAME_DESC -> hits.sortedWith(compareByDescending<SearchHit> { it.isDir }.thenByDescending { it.name.lowercase() })
            SortOrder.SIZE_DESC -> hits.sortedWith(compareByDescending<SearchHit> { it.isDir }.thenByDescending { it.size })
            SortOrder.SIZE_ASC -> hits.sortedWith(compareByDescending<SearchHit> { it.isDir }.thenBy { it.size })
        }
    }

    val groupedHits = remember(displayedHits) {
        displayedHits.groupBy { it.zoneShort }
            .toSortedMap(compareBy<String> { it.lowercase() })
            .entries.toList()
    }

    // Dong ho song dem lien tuc tung giay (gio/phut/giay + nhip hoc xong cong them)
    LaunchedEffect(searching, reloadTick) {
        while (true) {
            val st = SemanticIndexer.liveState()
            val asrSt = AudioAsrIndexer.liveState()
            aiSnapshot = st
            asrSnapshot = asrSt
            liveClockText = when {
                st.running -> {
                    val clk = SemanticIndexer.formatLiveClock(st)
                    if (st.total > 0) "⏱ $clk (${st.done}/${st.total})" else "⏱ $clk"
                }
                asrSt.running -> {
                    if (asrSt.total > 0) "🎙 AI Âm thanh (${asrSt.done}/${asrSt.total})" else "🎙 AI Âm thanh..."
                }
                searching && searchStartedAt > 0L -> {
                    val el = (System.currentTimeMillis() - searchStartedAt).coerceAtLeast(0L)
                    if (el >= 1000L) "⏱ ${SemanticIndexer.formatDurationHms(el)}" else ""
                }
                else -> ""
            }
            delay(1000L)
        }
    }

    fun toggleSelect(hit: SearchHit) {
        if (hit.key in selectedKeys) {
            selectedKeys = selectedKeys - hit.key
            rangeAnchors = rangeAnchors.filterNot { it == hit.key }
        } else {
            selectedKeys = selectedKeys + hit.key
            rangeAnchors = rangeAnchors + hit.key
        }
    }

    fun selectAll() {
        val all = displayedHits.map { it.key }.toSet()
        rangeAnchors = emptyList()
        selectedKeys = if (all.isNotEmpty() && selectedKeys.containsAll(all)) emptySet() else all
    }

    fun selectRange() {
        val idxMap = HashMap<String, Int>(displayedHits.size * 2)
        displayedHits.forEachIndexed { i, h -> idxMap[h.key] = i }
        val anchors = rangeAnchors.mapNotNull { idxMap[it] }
        if (anchors.size >= 2) {
            val pair = anchors.takeLast(2)
            val lo = minOf(pair[0], pair[1])
            val hi = maxOf(pair[0], pair[1])
            selectedKeys = selectedKeys + displayedHits.subList(lo, hi + 1).map { it.key }
            rangeAnchors = emptyList()
        }
    }

    fun openUnifiedMedia(clicked: SearchHit, kind: MediaKind) {
        val mediaItems = ArrayList<FileItem>(32)
        val uriMap = HashMap<String, Uri>()
        var targetIdx = 0
        for (h in displayedHits) {
            if (h.isDir) continue
            val k = when (h) {
                is SearchHit.Local -> FileOps.mediaKindOf(h.item.file)
                is SearchHit.Saf -> FileOps.mediaKindOf(File(h.name))
                is SearchHit.Deep -> FileOps.mediaKindOf(File(h.name))
            }
            if (k != kind) continue
            if (h.key == clicked.key) targetIdx = mediaItems.size
            when (h) {
                is SearchHit.Local -> mediaItems.add(h.item)
                is SearchHit.Saf -> {
                    mediaItems.add(
                        FileItem(
                            File("/termux/${h.name}"), h.name, h.item.docId,
                            false, h.size, h.lastModified,
                            zone = MediaZone.TERMUX,
                            uri = h.item.uri,
                            parentDocumentId = h.item.parentDocumentId
                        )
                    )
                    uriMap[h.item.docId] = h.item.uri
                }
                is SearchHit.Deep -> {
                    val mediaUri = DeepBridgeProto.mediaUriForPath(h.item.path)
                    mediaItems.add(
                        FileItem(
                            File(h.item.path), h.name, h.item.path,
                            false, h.size, h.lastModified,
                            zone = MediaZone.DEEP,
                            uri = mediaUri,
                            deepPath = h.item.path
                        )
                    )
                    uriMap[h.item.path] = mediaUri
                }
            }
        }
        if (mediaItems.isEmpty()) return
        onOpenMediaSession(
            MediaViewerSession(
                kind = kind,
                items = mediaItems,
                initialIndex = targetIdx.coerceIn(0, mediaItems.lastIndex),
                uriMap = uriMap,
                initialPositionMs = clicked.matchTimeMs
            )
        )
    }

    fun openHit(hit: SearchHit) {
        when (hit) {
            is SearchHit.Local -> {
                if (hit.isDir) {
                    onOpenLocalDir(hit.item.file)
                } else {
                    val kind = FileOps.mediaKindOf(hit.item.file)
                    if (kind != null) {
                        openUnifiedMedia(hit, kind)
                    } else {
                        val pool = displayedHits.filterIsInstance<SearchHit.Local>().map { it.item }
                        onOpenLocalFile(hit.item, pool)
                    }
                }
            }
            is SearchHit.Saf -> {
                if (hit.isDir) {
                    onStatus("Thư mục Termux: ${hit.pathDisplay}/${hit.name} (nhấn giữ để + Đích hoặc + Rổ trắng)")
                } else {
                    val kind = FileOps.mediaKindOf(File(hit.name))
                    if (kind != null) {
                        openUnifiedMedia(hit, kind)
                    } else if (DocumentStudio.isDocument(hit.name)) {
                        onOpenDocument(DocSource.Saf(hit.item.uri, hit.name, hit.size, parentDocumentId = hit.item.parentDocumentId))
                    } else {
                        onStatus("Tệp Termux: ${hit.name} (${FileOps.formatSize(hit.size)}) — nhấn giữ để + Rổ trắng hoặc Chép")
                    }
                }
            }
            is SearchHit.Deep -> {
                if (hit.isDir) {
                    onStatus("Thư mục Vùng sâu: ${hit.item.path} (nhấn giữ để + Đích hoặc + Rổ trắng)")
                } else {
                    val kind = FileOps.mediaKindOf(File(hit.name))
                    if (kind != null) {
                        openUnifiedMedia(hit, kind)
                    } else if (DocumentStudio.isDocument(hit.name)) {
                        onOpenDocument(DocSource.Deep(hit.item.path, hit.name, hit.size))
                    } else {
                        onStatus("Tệp Vùng sâu: ${hit.name} (${FileOps.formatSize(hit.size)}) — nhấn giữ để + Rổ trắng hoặc Chép")
                    }
                }
            }
        }
    }

    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    // Chay tim kiem sieu toc (debounce 60ms) + huy luong cu bang seqRef
    LaunchedEffect(query, scope, filter, searchContent, searchImages, searchVideos, searchAi, searchAudio, showHidden, reloadTick, externalReloadTick, effectiveTargets) {
        selectedKeys = emptySet()
        rangeAnchors = emptyList()
        val trimmed = query.trim()
        if (trimmed.isEmpty() && filter == SearchFilter.ALL && scope != SearchScope.TARGETS) {
            seqRef.incrementAndGet()
            hits = emptyList()
            searching = false
            infoText = "Nhập từ khóa (hỗ trợ không dấu) hoặc chọn bộ lọc 1 chạm bên dưới"
            return@LaunchedEffect
        }
        delay(if (trimmed.isEmpty()) 25L else 60L)
        val mySeq = seqRef.incrementAndGet()
        searching = true
        searchStartedAt = System.currentTimeMillis()
        infoText = "Đang tìm trong ${scope.label}..."
        SearchEngine.search(
            context = context.applicationContext,
            scope = scope,
            query = trimmed,
            filter = filter,
            searchContent = searchContent,
            searchImages = searchImages,
            searchVideos = searchVideos,
            searchAi = searchAi,
            searchAudio = searchAudio,
            rootLocalDir = rootLocalDir,
            localStartDir = localStartDir,
            termuxTreeUri = termuxTreeUri,
            termuxStartDocId = termuxStartDocId,
            deepStartDir = deepStartDir,
            showHidden = showHidden,
            seqRef = seqRef,
            mySeq = mySeq,
            targets = effectiveTargets,
            onPartial = { batch, msg ->
                if (seqRef.get() == mySeq) {
                    hits = batch
                    infoText = msg
                }
            },
            onDone = { batch, msg ->
                if (seqRef.get() == mySeq) {
                    hits = batch
                    infoText = msg
                    searching = false
                }
            }
        )
    }

    DisposableEffect(selectedKeys) {
        onRegisterBack {
            if (selectedKeys.isNotEmpty()) {
                selectedKeys = emptySet()
                rangeAnchors = emptyList()
                true
            } else {
                false
            }
        }
        onDispose {
            seqRef.incrementAndGet()
            onRegisterBack(null)
        }
    }

    if (showDeleteConfirm && selectedKeys.isNotEmpty()) {
        val picked = hits.filter { it.key in selectedKeys }
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = SrCardDark,
            titleContentColor = SrTextMain,
            textContentColor = Color(0xFFCBD5E1),
            title = { Text("Xóa ${picked.size} mục đã chọn?") },
            text = { Text("Xóa vĩnh viễn ${picked.size} tệp/thư mục khỏi máy? Không thể hoàn tác.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    val locals = picked.filterIsInstance<SearchHit.Local>().map { it.item.path }
                    val safs = picked.filterIsInstance<SearchHit.Saf>().map { it.item }
                    val deeps = picked.filterIsInstance<SearchHit.Deep>().map { it.item }
                    selectedKeys = emptySet()
                    rangeAnchors = emptyList()
                    fun runDeepDel() {
                        if (deeps.isNotEmpty()) onDeleteDeepItems(deeps) { reloadTick++ } else reloadTick++
                    }
                    fun runSafDel() {
                        if (safs.isNotEmpty()) onDeleteSafItems(safs) { runDeepDel() } else runDeepDel()
                    }
                    if (locals.isNotEmpty()) onDeleteLocalPaths(locals) { runSafDel() } else runSafDel()
                }) { Text("Xóa hết", color = SrDanger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Hủy", color = SrTextSub) }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // Thanh o tim kiem vien thuoc vien lua
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .emberGlassCard(cornerRadius = 22.dp, glowIntensity = 0.46f)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(FmTheme.c.surfaceAlt)
                    .clickable(onClick = onBack)
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Text("←", color = SrTextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = "Tìm tên tệp/TM (không cần dấu)...",
                        color = SrTextSub,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = SrTextMain, fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(SrAccent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(FmTheme.c.surfaceAlt)
                        .clickable { query = "" }
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text("✕", color = SrTextSub, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Hop thoai them nhom Da phuong tien vao Ro Dich tim
        if (showMediaTargetDialog) {
            AlertDialog(
                onDismissRequest = { showMediaTargetDialog = false },
                containerColor = SrCardDark,
                titleContentColor = SrTextMain,
                textContentColor = SrTextMain,
                title = { Text("Thêm nhóm Đa phương tiện vào 🎯 Đích tìm", fontSize = 14.sp, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MediaCategory.entries.forEach { cat ->
                            val t = SearchTarget.MediaGroup(cat, null)
                            val exists = searchTargets.any { it.key == t.key }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (exists) FmTheme.c.selectionBg else SrTileBg)
                                    .border(0.8.dp, if (exists) SrAccent else SrBorder, RoundedCornerShape(8.dp))
                                    .clickable {
                                        if (exists) onRemoveSearchTarget(t.key) else onAddSearchTargets(listOf(t))
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = if (exists) "✓ ${cat.label} (${cat.sub})" else "+ ${cat.label} (${cat.sub})",
                                    color = if (exists) SrAccent else SrTextMain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showMediaTargetDialog = false }) { Text("Xong", color = SrAccent, fontWeight = FontWeight.Bold) }
                }
            )
        }

        // Chon pham vi tim kiem: Toan bo (3 vung) -> Ro Dich tim -> Tung vung
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            SearchScope.values().forEach { sc ->
                val active = (scope == sc)
                val label = if (sc == SearchScope.TARGETS) {
                    if (searchTargets.isNotEmpty()) "🎯 Đích (${searchTargets.size})" else "🎯 Đích tìm"
                } else {
                    sc.label
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (active) FmTheme.c.selectionBg else SrCardDark)
                        .border(0.8.dp, if (active) SrAccent else SrBorder, RoundedCornerShape(7.dp))
                        .clickable { scope = sc }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = label,
                        color = if (active) SrAccent else SrTextSub,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // Thanh quan ly Ro Dich tim (gom 1 hoac nhieu dich mix 3 vung + Da phuong tien)
        if (scope == SearchScope.TARGETS) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(SrCardDark)
                    .border(0.8.dp, SrAccent.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (searchTargets.isEmpty()) {
                        val defT = effectiveTargets.firstOrNull()
                        Text(
                            text = "Mặc định: [${defT?.zoneTag ?: "Máy"}] ${defT?.label ?: "/"} (thêm đích để gộp nhiều nơi)",
                            color = SrTextSub,
                            fontSize = 10.5.sp
                        )
                    } else {
                        searchTargets.forEach { t ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF1E293B))
                                    .border(0.7.dp, SrAccent.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                                    .clickable { onRemoveSearchTarget(t.key) }
                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("${t.zoneTag}: ${t.label}", color = SrTextMain, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text("✕", color = SrDanger, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    currentContextTarget?.let { ctxT ->
                        val hasCtx = searchTargets.any { it.key == ctxT.key }
                        if (!hasCtx) {
                            SearchActBtn("+ Đang mở (${ctxT.label.take(14)})", Color(0xFF0369A1)) {
                                onAddSearchTargets(listOf(ctxT))
                            }
                        }
                    }
                    SearchActBtn("+ Đa PT", Color(0xFF6D28D9)) { showMediaTargetDialog = true }
                    if (whitelistTargets.isNotEmpty()) {
                        SearchActBtn("+ Rổ trắng (${whitelistTargets.size})", Color(0xFF047857)) {
                            onAddSearchTargets(whitelistTargets)
                        }
                    }
                    if (searchTargets.isNotEmpty()) {
                        SearchActBtn("Xóa rổ", Color(0xFF7F1D1D)) { onClearSearchTargets() }
                    }
                }
            }
        }

        // Cong tac tim sau noi dung / OCR / Video / AI — ho tro day du cho ca 3 vung
        run {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (searchContent) Color(0xFF064E3B) else SrCardDark)
                        .border(0.8.dp, if (searchContent) SrGreen else SrBorder, RoundedCornerShape(7.dp))
                        .clickable { searchContent = !searchContent }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (searchContent) "✓ 📄 Trong tệp" else "📄 Trong tệp",
                        color = if (searchContent) SrGreen else SrTextSub,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (searchImages) FmTheme.c.selectionBg else SrCardDark)
                        .border(0.8.dp, if (searchImages) SrAccent else SrBorder, RoundedCornerShape(7.dp))
                        .clickable { searchImages = !searchImages }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (searchImages) "✓ 🖼 Trong ảnh (OCR)" else "🖼 Trong ảnh (OCR)",
                        color = if (searchImages) SrAccent else SrTextSub,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (searchVideos) Color(0xFF4C1D95) else SrCardDark)
                        .border(0.8.dp, if (searchVideos) Color(0xFFC084FC) else SrBorder, RoundedCornerShape(7.dp))
                        .clickable { searchVideos = !searchVideos }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (searchVideos) "✓ 🎬 Trong video" else "🎬 Trong video",
                        color = if (searchVideos) Color(0xFFC084FC) else SrTextSub,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (searchAi) Color(0xFF78350F) else SrCardDark)
                        .border(0.8.dp, if (searchAi) SrAmber else SrBorder, RoundedCornerShape(7.dp))
                        .clickable { searchAi = !searchAi }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (searchAi) "✓ 🧠 AI Ảnh/Video" else "🧠 AI Ảnh/Video",
                        color = if (searchAi) SrAmber else SrTextSub,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (searchAudio) Color(0xFF831843) else SrCardDark)
                        .border(0.8.dp, if (searchAudio) Color(0xFFF472B6) else SrBorder, RoundedCornerShape(7.dp))
                        .clickable { searchAudio = !searchAudio }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (searchAudio) "✓ 🎙 AI Âm thanh" else "🎙 AI Âm thanh",
                        color = if (searchAudio) Color(0xFFF472B6) else SrTextSub,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (aiSnapshot.running || asrSnapshot.running) Color(0xFF450A0A) else Color(0xFF1E1B4B))
                        .border(
                            0.8.dp,
                            if (aiSnapshot.running || asrSnapshot.running) SrDanger else Color(0xFF818CF8),
                            RoundedCornerShape(7.dp)
                        )
                        .clickable {
                            if (aiSnapshot.running || asrSnapshot.running) {
                                AiIndexService.stop(context)
                                onStatus("Đã yêu cầu dừng học nền AI (dữ liệu đã học vẫn được giữ)")
                            } else {
                                if (!Siglip2Engine.isModelReady() && !WhisperAsrEngine.isModelReady()) {
                                    onStatus("Chưa có mô hình AI tại /LocalFM/models/siglip2 hoặc whisper-small")
                                } else {
                                    AiIndexService.start(context, rootLocalDir.path, termuxTreeUri)
                                    onStatus("Đã bật Học nền AI (Ảnh/Video + Âm thanh, ẩn app vẫn chạy)")
                                }
                            }
                        }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (aiSnapshot.running || asrSnapshot.running) "⏹ Dừng AI" else "⚡ Học nền AI",
                        color = if (aiSnapshot.running || asrSnapshot.running) SrDanger else Color(0xFFA5B4FC),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(SrCardDark)
                        .border(0.8.dp, Color(0xFFFBBF24), RoundedCornerShape(7.dp))
                        .clickable { onOpenAiHub() }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "⚙ Mô hình AI",
                        color = SrAmber,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(SrCardDark)
                        .border(0.7.dp, SrBorder, RoundedCornerShape(7.dp))
                        .clickable {
                            infoText = "Đang đồng bộ chỉ mục 3 vùng..."
                            UnifiedIndexSync.syncAllRegions(
                                context = context,
                                rootDir = rootLocalDir,
                                termuxTreeUri = termuxTreeUri,
                                includeDeep = DeepBridgeClient.currentStatus().connected,
                                onProgress = { msg -> mainHandler.post { infoText = msg } },
                                onDone = { rep ->
                                    mainHandler.post {
                                        val tail = if (rep.totalPruned > 0) " • dọn ${rep.totalPruned} tệp ma" else ""
                                        onStatus(
                                            "Đồng bộ 3 vùng (${rep.elapsedMs}ms): Máy ${rep.localCount}" +
                                                (if (rep.safConnected) " • Termux ${rep.safCount}" else "") +
                                                (if (rep.deepConnected) " • Vùng sâu ${rep.deepCount}" else "") + tail
                                        )
                                        reloadTick++
                                    }
                                }
                            )
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "↻ Đồng bộ 3 vùng",
                        color = SrAccent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Bo loc 1 cham cuon ngang
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            SearchFilter.values().forEach { f ->
                val active = (filter == f)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (active) Color(0xFF064E3B) else SrTileBg)
                        .border(0.8.dp, if (active) SrGreen else SrBorder, RoundedCornerShape(14.dp))
                        .clickable { filter = f }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = f.label,
                        color = if (active) SrGreen else SrTextSub,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Dong trang thai tim kiem + dong ho song lien tuc
        val fullStatusLine = if (liveClockText.isNotEmpty()) "$infoText  •  $liveClockText" else infoText
        Text(
            text = fullStatusLine,
            color = if (searching || aiSnapshot.running) SrAccent else SrTextSub,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )

        // Thanh chon nhieu ket qua tim kiem
        if (selecting) {
            val picked = hits.filter { it.key in selectedKeys }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(FmTheme.c.selectionBg)
                    .border(1.dp, SrAccent, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Chọn ${picked.size}", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SearchActBtn("+ Đích", Color(0xFF6D28D9)) {
                        val ts = picked.map { h ->
                            when (h) {
                                is SearchHit.Local -> SearchTarget.LocalPath(h.item.path, h.isDir, h.name)
                                is SearchHit.Saf -> SearchTarget.SafPath(h.treeUri, h.item.docId, h.isDir, h.name)
                                is SearchHit.Deep -> SearchTarget.DeepPath(h.item.path, h.isDir, h.name)
                            }
                        }
                        onAddSearchTargets(ts)
                        selectedKeys = emptySet()
                        rangeAnchors = emptyList()
                    }
                    SearchActBtn("+ Rổ", Color(0xFF047857)) {
                        onAddWhitelist(picked.map { it.toWhitelistItem() })
                        selectedKeys = emptySet()
                        rangeAnchors = emptyList()
                    }
                    SearchActBtn("Chép", FmTheme.c.accentCrimson) {
                        onPutClipboard(ClipboardMode.COPY, picked.map { it.toClipboardItem() })
                        selectedKeys = emptySet()
                        rangeAnchors = emptyList()
                    }
                    SearchActBtn("Cắt", Color(0xFFB45309)) {
                        onPutClipboard(ClipboardMode.CUT, picked.map { it.toClipboardItem() })
                        selectedKeys = emptySet()
                        rangeAnchors = emptyList()
                    }
                    if (rangeAnchors.size >= 2) {
                        SearchActBtn("Đoạn", Color(0xFF1D4ED8)) { selectRange() }
                    }
                    SearchActBtn("Hết", Color(0xFF1F2937)) { selectAll() }
                    SearchActBtn("Xóa", Color(0xFF991B1B)) { showDeleteConfirm = true }
                }
            }
        }

        // Danh sach / Luoi ket qua — an truc tiep kieu xem & sap xep tu menu 3 cham
        val sortTag = if (useRelevanceSort) "Độ khớp" else sortOrder.shortLabel
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(displayMode) {
                    if (displayMode == DisplayMode.LIST) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var zoomAccum = 1f
                        var fired = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed == 0) break
                            if (pressed >= 2 && !fired) {
                                val z = event.calculateZoom()
                                if (abs(z - 1f) > 0.01f) {
                                    zoomAccum *= z
                                    if (zoomAccum >= 1.24f) {
                                        onPinchZoom(true)
                                        fired = true
                                    } else if (zoomAccum <= 0.80f) {
                                        onPinchZoom(false)
                                        fired = true
                                    }
                                }
                            }
                        }
                    }
                }
        ) {
            if (displayedHits.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (searching) "Đang tìm..." else "Chưa có kết quả phù hợp ($sortTag • ${displayMode.shortLabel}).",
                        color = SrTextSub,
                        fontSize = 12.5.sp
                    )
                }
            } else if (displayMode != DisplayMode.LIST) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(displayMode.columns),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    groupedHits.forEach { (zone, zoneHits) ->
                        item(
                            span = { GridItemSpan(maxLineSpan) },
                            key = "source-group:$zone"
                        ) {
                            SearchSourceHeader(zone, zoneHits.size)
                        }
                        gridItems(zoneHits, key = { it.key }) { hit ->
                        val isSelected = hit.key in selectedKeys
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) FmTheme.c.selectionBg else SrTileBg)
                                .border(
                                    width = if (isSelected) 1.2.dp else 0.6.dp,
                                    color = if (isSelected) SrAccent else SrBorder,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .combinedClickable(
                                    onClick = { if (selecting) toggleSelect(hit) else openHit(hit) },
                                    onLongClick = { toggleSelect(hit) }
                                )
                                .padding(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                            ) {
                                SearchHitThumb(hit, modifier = Modifier.fillMaxSize())
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(3.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xCC0F172A))
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                ) {
                                    Text(hit.zoneShort, color = SrAccent, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                                }
                                if (selecting) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xCC0F172A))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = if (isSelected) "☑" else "☐",
                                            color = if (isSelected) SrAccent else SrTextSub,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                            Text(
                                text = hit.name,
                                color = SrTextMain,
                                fontSize = if (displayMode == DisplayMode.GRID_SMALL) 9.5.sp else 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subLine = hit.matchSnippet?.takeIf { it.isNotBlank() }
                                ?: (if (hit.isDir) "Thư mục" else FileOps.formatSize(hit.size))
                            Text(
                                text = subLine,
                                color = if (!hit.matchSnippet.isNullOrBlank()) SrAmber else SrTextSub,
                                fontSize = if (displayMode == DisplayMode.GRID_SMALL) 8.5.sp else 9.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    groupedHits.forEach { (zone, zoneHits) ->
                        item(key = "source-group:$zone") {
                            SearchSourceHeader(zone, zoneHits.size)
                        }
                        items(zoneHits, key = { it.key }) { hit ->
                        val isSelected = hit.key in selectedKeys
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) FmTheme.c.selectionBg else SrTileBg)
                                .border(
                                    width = if (isSelected) 1.dp else 0.6.dp,
                                    color = if (isSelected) SrAccent else SrBorder,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .combinedClickable(
                                    onClick = {
                                        if (selecting) toggleSelect(hit) else openHit(hit)
                                    },
                                    onLongClick = { toggleSelect(hit) }
                                )
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (selecting) {
                                Text(
                                    text = if (isSelected) "☑" else "☐",
                                    color = if (isSelected) SrAccent else SrTextSub,
                                    fontSize = 15.sp
                                )
                            }
                            SearchHitThumb(hit, modifier = Modifier.size(38.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = hit.name,
                                    color = SrTextMain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val sizeStr = if (hit.isDir) "Thư mục" else FileOps.formatSize(hit.size)
                                Text(
                                    text = "${hit.zoneShort} • $sizeStr • ${hit.pathDisplay}",
                                    color = SrTextSub,
                                    fontSize = 9.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                hit.matchSnippet?.takeIf { it.isNotBlank() }?.let { snip ->
                                    Text(
                                        text = "“$snip”",
                                        color = SrAmber,
                                        fontSize = 10.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (hit is SearchHit.Local && !selecting) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(FmTheme.c.surfaceAlt)
                                        .clickable {
                                            val targetDir = if (hit.isDir) hit.item.file else (hit.item.file.parentFile ?: rootLocalDir)
                                            onOpenLocalDir(targetDir)
                                        }
                                        .padding(horizontal = 7.dp, vertical = 5.dp)
                                ) {
                                    Text("↗", color = SrAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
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
private fun SearchSourceHeader(zone: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 7.dp, bottom = 2.dp, start = 2.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            text = zone,
            color = SrAccent,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(FmTheme.c.surfaceAlt)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = "$count kết quả",
                color = SrTextSub,
                fontSize = 9.sp
            )
        }
    }
}

@Composable
private fun SearchActBtn(label: String, bg: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp)
    ) {
        Text(label, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SearchHitThumb(hit: SearchHit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    when (hit) {
        is SearchHit.Local -> MediaThumbBox(item = hit.item, modifier = modifier, badgeFontSp = 9)
        is SearchHit.Saf -> {
            val kind = remember(hit.name, hit.isDir) { if (hit.isDir) null else FileOps.mediaKindOf(File(hit.name)) }
            Box(
                modifier = modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(FmTheme.c.thumbBg)
                    .border(0.6.dp, SrBorder, RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (kind == MediaKind.IMAGE) {
                    AsyncImage(
                        model = ImageRequest.Builder(context).data(hit.item.uri).size(240).crossfade(false).build(),
                        contentDescription = hit.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    FileTypeIcon(name = hit.name, isDir = hit.isDir, modifier = Modifier.fillMaxSize(), badgeFontSp = 9)
                }
            }
        }
        is SearchHit.Deep -> {
            val kind = remember(hit.name, hit.isDir) { if (hit.isDir) null else FileOps.mediaKindOf(File(hit.name)) }
            Box(
                modifier = modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(FmTheme.c.thumbBg)
                    .border(0.6.dp, SrBorder, RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (kind == MediaKind.IMAGE) {
                    val uri = remember(hit.item.path) { DeepBridgeProto.mediaUriForPath(hit.item.path) }
                    AsyncImage(
                        model = ImageRequest.Builder(context).data(uri).size(240).crossfade(false).build(),
                        contentDescription = hit.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    FileTypeIcon(name = hit.name, isDir = hit.isDir, modifier = Modifier.fillMaxSize(), badgeFontSp = 9)
                }
            }
        }
    }
}
