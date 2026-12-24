package dev.bosz.localfm

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val WlCardDark: Color get() = FmTheme.c.surface
private val WlTileBg: Color get() = FmTheme.c.surfaceElevated
private val WlThumbBg: Color get() = FmTheme.c.thumbBg
private val WlThumbBorder: Color get() = FmTheme.c.border
private val WlAccent: Color get() = FmTheme.c.accent
private val WlGreen: Color get() = FmTheme.c.green
private val WlGreenDark: Color get() = FmTheme.c.greenDark
private val WlAmber: Color get() = FmTheme.c.accentGold
private val WlTextMain: Color get() = FmTheme.c.textMain
private val WlTextSub: Color get() = FmTheme.c.textSub
private val WlDanger: Color get() = FmTheme.c.danger

sealed class WhitelistItem {
    abstract val key: String
    abstract val name: String
    abstract val isDir: Boolean
    abstract val size: Long
    abstract val lastModified: Long
    abstract val zoneLabel: String
    abstract val zoneShort: String
    abstract val pathHint: String

    data class Local(
        val path: String,
        override val name: String,
        override val isDir: Boolean,
        override val size: Long,
        override val lastModified: Long = 0L
    ) : WhitelistItem() {
        override val key: String get() = "local:$path"
        override val zoneLabel: String get() = "Bộ nhớ máy"
        override val zoneShort: String get() = "Máy"
        override val pathHint: String get() = path

        fun toFileItem(): FileItem = FileItem(
            file = File(path),
            name = name,
            path = path,
            isDir = isDir,
            size = size,
            lastModified = lastModified
        )
    }

    data class Saf(
        val treeUri: Uri,
        val item: SafItem
    ) : WhitelistItem() {
        override val key: String get() = "saf:${item.docId}"
        override val name: String get() = item.name
        override val isDir: Boolean get() = item.isDir
        override val size: Long get() = item.size
        override val lastModified: Long get() = item.lastModified
        override val zoneLabel: String get() = "Termux ~/"
        override val zoneShort: String get() = "Termux"
        override val pathHint: String get() = item.docId
    }

    data class Deep(
        val path: String,
        override val name: String,
        override val isDir: Boolean,
        override val size: Long,
        override val lastModified: Long = 0L
    ) : WhitelistItem() {
        override val key: String get() = "deep:$path"
        override val zoneLabel: String get() = "Vùng sâu"
        override val zoneShort: String get() = "Sâu"
        override val pathHint: String get() = path
    }

    companion object {
        fun fromLocalFile(file: File): Local {
            val dir = file.isDirectory
            return Local(
                path = file.path,
                name = file.name.ifEmpty { file.path },
                isDir = dir,
                size = if (dir) 0L else file.length().coerceAtLeast(0L),
                lastModified = file.lastModified()
            )
        }
    }
}

private fun sortWhitelist(list: List<WhitelistItem>, order: SortOrder): List<WhitelistItem> {
    val comparator = Comparator<WhitelistItem> { a, b ->
        if (a.isDir != b.isDir) return@Comparator if (a.isDir) -1 else 1
        when (order) {
            SortOrder.NEWEST -> b.lastModified.compareTo(a.lastModified)
            SortOrder.OLDEST -> a.lastModified.compareTo(b.lastModified)
            SortOrder.NAME_ASC -> a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
            SortOrder.NAME_DESC -> b.name.lowercase(Locale.ROOT).compareTo(a.name.lowercase(Locale.ROOT))
            SortOrder.SIZE_DESC -> b.size.compareTo(a.size)
            SortOrder.SIZE_ASC -> a.size.compareTo(b.size)
        }.let { cmp ->
            if (cmp != 0) cmp else a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
        }
    }
    return list.sortedWith(comparator)
}

private fun loadWhitelistDirChildren(
    context: Context,
    dir: WhitelistItem,
    showHidden: Boolean,
    sortOrder: SortOrder
): Result<List<WhitelistItem>> = runCatching {
    when (dir) {
        is WhitelistItem.Local -> {
            val f = File(dir.path)
            val arr = f.listFiles() ?: emptyArray()
            val mapped = arr.mapNotNull { child ->
                if (!showHidden && child.name.startsWith(".")) return@mapNotNull null
                WhitelistItem.fromLocalFile(child)
            }
            sortWhitelist(mapped, sortOrder)
        }
        is WhitelistItem.Saf -> {
            val list = TermuxSafOps.listChildren(
                context = context,
                treeUri = dir.treeUri,
                parentDocId = dir.item.docId,
                showHidden = showHidden,
                sortOrder = sortOrder
            ).getOrThrow()
            list.map { WhitelistItem.Saf(dir.treeUri, it) }
        }
        is WhitelistItem.Deep -> {
            val list = DeepBridgeClient.listDir(
                dirPath = dir.path,
                showHidden = showHidden,
                sortOrder = sortOrder
            ).getOrThrow()
            list.map { WhitelistItem.Deep(it.path, it.name, it.isDir, it.size, it.lastModified) }
        }
    }
}

private fun zoneColorOf(entry: WhitelistItem): Color = when (entry) {
    is WhitelistItem.Local -> WlAccent
    is WhitelistItem.Saf -> WlGreen
    is WhitelistItem.Deep -> WlAmber
}

@Composable
private fun WhitelistThumbBox(
    entry: WhitelistItem,
    modifier: Modifier = Modifier,
    badgeFontSp: Int = 11
) {
    val context = LocalContext.current
    when (entry) {
        is WhitelistItem.Local -> {
            val fileItem = remember(entry.path, entry.size, entry.lastModified, entry.isDir) {
                entry.toFileItem()
            }
            MediaThumbBox(
                item = fileItem,
                modifier = modifier,
                badgeFontSp = badgeFontSp
            )
        }
        is WhitelistItem.Saf -> {
            val kind = remember(entry.name, entry.isDir) {
                if (entry.isDir) null else FileOps.mediaKindOf(File(entry.name))
            }
            Box(
                modifier = modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(WlThumbBg)
                    .border(0.6.dp, WlThumbBorder, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (kind == MediaKind.IMAGE) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(entry.item.uri)
                            .size(320)
                            .crossfade(false)
                            .build(),
                        contentDescription = entry.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    FileTypeIcon(
                        name = entry.name,
                        isDir = entry.isDir,
                        modifier = Modifier.fillMaxSize(),
                        badgeFontSp = badgeFontSp
                    )
                }
            }
        }
        is WhitelistItem.Deep -> {
            Box(
                modifier = modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(WlThumbBg)
                    .border(0.6.dp, WlThumbBorder, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                FileTypeIcon(
                    name = entry.name,
                    isDir = entry.isDir,
                    modifier = Modifier.fillMaxSize(),
                    badgeFontSp = badgeFontSp
                )
            }
        }
    }
}

@Composable
private fun rememberWhitelistMetaLine(
    entry: WhitelistItem,
    showHidden: Boolean,
    metaVersion: Int,
    compact: Boolean
): Pair<String, Color> {
    val context = LocalContext.current
    if (!entry.isDir) {
        val txt = if (compact) {
            "${entry.zoneShort}·${FileOps.formatSize(entry.size)}"
        } else {
            "${entry.zoneLabel} • ${FileOps.formatSize(entry.size)}"
        }
        return txt to WlTextSub
    }

    var dirMeta by remember(entry.key, showHidden, metaVersion) {
        mutableStateOf(
            when (entry) {
                is WhitelistItem.Local -> FolderMetaCache.getLocal(entry.path, showHidden)
                is WhitelistItem.Saf -> FolderMetaCache.getSaf(entry.item.docId, showHidden)
                is WhitelistItem.Deep -> FolderMetaCache.getDeep(entry.path, showHidden)
            }
        )
    }
    var dirAppLabel by remember(entry.name) {
        mutableStateOf(AppFolderIconCache.getCached(entry.name)?.label)
    }

    LaunchedEffect(entry.key, showHidden, metaVersion) {
        if (dirMeta == null) {
            when (entry) {
                is WhitelistItem.Local -> FolderMetaCache.loadLocal(File(entry.path), showHidden) { dirMeta = it }
                is WhitelistItem.Saf -> FolderMetaCache.loadSaf(context, entry.treeUri, entry.item.docId, showHidden) { dirMeta = it }
                is WhitelistItem.Deep -> FolderMetaCache.loadDeep(entry.path, showHidden) { dirMeta = it }
            }
        }
    }
    LaunchedEffect(entry.name) {
        if (dirAppLabel == null && !AppFolderIconCache.isKnownMiss(entry.name)) {
            AppFolderIconCache.load(context, entry.name) { m -> dirAppLabel = m?.label }
        }
    }

    val cleanAppLabel = dirAppLabel?.takeIf { it != entry.name }
    val countStr = dirMeta?.let { FolderMetaCache.format(it, compact = compact) }
    val text = when {
        cleanAppLabel != null && countStr != null ->
            if (compact) "$cleanAppLabel·$countStr" else "$cleanAppLabel • $countStr"
        countStr != null ->
            if (compact) countStr else "${entry.zoneShort} • $countStr"
        cleanAppLabel != null -> cleanAppLabel
        else -> "${entry.zoneShort} • Thư mục"
    }
    val color = if (cleanAppLabel != null) Color(0xFF93C5FD) else zoneColorOf(entry)
    return text to color
}

@Composable
private fun QrCodeCanvas(
    content: String,
    modifier: Modifier = Modifier
) {
    val matrix = remember(content) {
        runCatching { QrCodeEncoder.encode(content) }.getOrNull()
    }
    if (matrix == null) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White),
            contentAlignment = Alignment.Center
        ) {
            Text("Lỗi tạo mã QR", color = Color.Black, fontSize = 12.sp)
        }
        return
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val quiet = 4
            val total = matrix.size + quiet * 2
            val cell = minOf(size.width, size.height) / total
            val offsetX = (size.width - cell * total) / 2f
            val offsetY = (size.height - cell * total) / 2f
            drawRect(color = Color.White, size = size)
            for (y in 0 until matrix.size) {
                for (x in 0 until matrix.size) {
                    if (matrix.get(x, y)) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(offsetX + (x + quiet) * cell, offsetY + (y + quiet) * cell),
                            size = Size(cell + 0.35f, cell + 0.35f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun WhitelistHomeCard(
    count: Int,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit
) {
    val active = count > 0
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(WlCardDark)
            .border(
                1.dp,
                if (active) WlGreen.copy(alpha = 0.7f) else WlThumbBorder,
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
                text = "Rổ trắng",
                color = WlTextMain,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (active) WlGreenDark else Color(0xFF1F2937))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (active) "$count mục" else "Trống",
                    color = if (active) WlGreen else WlTextSub,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Text(
            text = "Cổng hai chiều: gửi Rổ trắng và nhận tệp qua mã QR từ iPhone/máy tính",
            color = WlTextSub,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WhitelistScreen(
    items: List<WhitelistItem>,
    excludedKeys: Set<String>,
    rootLocalDir: File,
    inboxDir: File,
    currentLocalDir: File,
    displayMode: DisplayMode,
    sortOrder: SortOrder,
    showHidden: Boolean,
    metaVersion: Int,
    onChangeInboxDir: (File) -> Unit,
    onOpenInboxDir: (File) -> Unit,
    onPinchZoom: (Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onExcludeKeys: (Set<String>) -> Unit,
    onClearExcluded: () -> Unit,
    onClearAll: () -> Unit,
    onBackHome: () -> Unit,
    onRegisterBack: ((() -> Boolean)?) -> Unit,
    onStatus: (String) -> Unit,
    onSearchWhitelist: () -> Unit = {}
) {
    val context = LocalContext.current
    var activeServer by remember { mutableStateOf<QrDropServer?>(null) }
    var serverSnap by remember { mutableStateOf<QrDropSnapshot?>(null) }
    var selectedIpIdx by remember { mutableStateOf(0) }
    var statsTick by remember { mutableStateOf(0) }

    // Ngan xep duyet vao trong thu muc nam trong Ro trang (de xem & go muc con khoi Ro)
    var browseStack by remember { mutableStateOf<List<WhitelistItem>>(emptyList()) }
    var dirChildren by remember { mutableStateOf<List<WhitelistItem>>(emptyList()) }
    var dirLoading by remember { mutableStateOf(false) }
    var dirError by remember { mutableStateOf<String?>(null) }
    var childSelectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var childRangeAnchors by remember { mutableStateOf<List<String>>(emptyList()) }

    val currentBrowseDir = browseStack.lastOrNull()

    fun stopServerNow(silent: Boolean = false) {
        val srv = activeServer
        if (srv != null) {
            srv.stop()
            activeServer = null
            serverSnap = null
            if (!silent) onStatus("Đã đóng cổng phát QR & Link")
        }
    }

    fun shortLocalPath(dir: File): String {
        val rp = rootLocalDir.path.trimEnd('/')
        return if (dir.path.startsWith(rp)) {
            dir.path.removePrefix(rp).ifEmpty { "/" }
        } else {
            dir.path
        }
    }

    fun startServerNow() {
        stopServerNow(silent = true)
        val appCtx = context.applicationContext
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val srv = QrDropServer(
            context = appCtx,
            entries = items,
            excludedKeys = excludedKeys,
            inboxDir = inboxDir,
            initialPinEnabled = true,
            initialStampNowEnabled = true,
            initialUploadEnabled = true,
            onStatsChanged = {
                handler.post { statsTick++ }
            }
        )
        val res = srv.start()
        res.onSuccess { snap ->
            activeServer = srv
            serverSnap = snap
            selectedIpIdx = 0
            val modeMsg = if (items.isEmpty()) {
                "chế độ Hứng tệp → ${inboxDir.name}"
            } else {
                "2 chiều: gửi ${items.size} mục & hứng → ${inboxDir.name}"
            }
            onStatus("Đã mở cổng QR & Link tại cổng ${snap.port} ($modeMsg)")
        }.onFailure { err ->
            onStatus("Không mở được cổng phát: ${err.message}")
        }
    }

    LaunchedEffect(statsTick, activeServer) {
        activeServer?.let { srv ->
            serverSnap = srv.snapshot()
        }
    }

    // Tai danh sach con khi dang mo xem 1 thu muc ben trong Ro trang
    LaunchedEffect(currentBrowseDir?.key, showHidden, sortOrder, metaVersion) {
        childSelectedKeys = emptySet()
        childRangeAnchors = emptyList()
        val dir = currentBrowseDir
        if (dir == null) {
            dirChildren = emptyList()
            dirLoading = false
            dirError = null
            return@LaunchedEffect
        }
        dirLoading = true
        dirError = null
        val loaded = withContext(Dispatchers.IO) {
            loadWhitelistDirChildren(context, dir, showHidden, sortOrder)
        }
        dirLoading = false
        loaded.onSuccess { list ->
            dirChildren = list
            dirError = null
        }.onFailure { err ->
            dirChildren = emptyList()
            dirError = err.message ?: "Không đọc được thư mục"
        }
    }

    // Neu goc thu muc trong browseStack bi go khoi items -> quay ve goc Ro trang
    LaunchedEffect(items) {
        val rootDir = browseStack.firstOrNull()
        if (rootDir != null && items.none { it.key == rootDir.key }) {
            browseStack = emptyList()
        }
    }

    // Dang ky nut Back vat ly cho man Ro trang (dong cong -> bo chon nhieu -> lui thu muc cha -> ve Home)
    DisposableEffect(activeServer, browseStack, childSelectedKeys) {
        onRegisterBack {
            when {
                activeServer != null -> {
                    stopServerNow()
                    true
                }
                childSelectedKeys.isNotEmpty() -> {
                    childSelectedKeys = emptySet()
                    childRangeAnchors = emptyList()
                    true
                }
                browseStack.isNotEmpty() -> {
                    browseStack = browseStack.dropLast(1)
                    true
                }
                else -> false
            }
        }
        onDispose {
            onRegisterBack(null)
        }
    }

    // Giu sang man hinh trong luc cong dang MO de chong HyperOS bop song Wi-Fi; tu nha khi dong cong
    DisposableEffect(activeServer != null) {
        val win = run {
            var c: Context? = context
            var act: Activity? = null
            while (c is ContextWrapper) {
                if (c is Activity) {
                    act = c
                    break
                }
                c = c.baseContext
            }
            act?.window
        }
        val keep = (activeServer != null)
        if (keep) {
            win?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (keep) {
                win?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    // Tu dong dong cong khi thoat man Ro trang
    DisposableEffect(Unit) {
        onDispose {
            activeServer?.stop()
            activeServer = null
        }
    }

    // Neu dang phat QR & Link thi hien man hinh phat truc tiep
    val liveServer = activeServer
    val liveSnap = serverSnap
    if (liveServer != null && liveSnap != null && liveSnap.running) {
        val addrs = liveSnap.addresses
        val chosenAddr = addrs.getOrNull(selectedIpIdx.coerceIn(0, (addrs.size - 1).coerceAtLeast(0)))
        val shareUrl = chosenAddr?.let { liveServer.urlFor(it.ip) }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Thanh tren cua man phat QR & Link
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(WlCardDark)
                    .border(1.dp, WlGreen.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (items.isEmpty()) {
                            "Cổng Hứng QR đang MỞ (Nhận tệp)"
                        } else {
                            "Cổng 2 chiều đang MỞ (${items.size} gửi • Hứng)"
                        },
                        color = WlGreen,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Gửi: ${liveSnap.downloadCount} (${FileOps.formatSize(liveSnap.bytesServed)}) • Nhận: ${liveSnap.uploadCount} (${FileOps.formatSize(liveSnap.bytesReceived)})" +
                            if (liveSnap.blockedIps > 0) " • Khóa ${liveSnap.blockedIps} IP" else "",
                        color = WlTextSub,
                        fontSize = 10.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF991B1B))
                        .clickable { stopServerNow() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Đóng cổng", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (shareUrl == null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(WlCardDark)
                        .border(1.dp, WlAmber, RoundedCornerShape(10.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Chưa tìm thấy mạng nội bộ (Wi-Fi hoặc Điểm phát sóng)",
                        color = WlAmber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Hãy bật Wi-Fi chung hoặc bật Điểm phát sóng cá nhân (tắt 4G), rồi bấm Quét lại mạng.",
                        color = WlTextSub,
                        fontSize = 11.sp
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(FmTheme.c.accentCrimson)
                            .clickable {
                                serverSnap = liveServer.snapshot()
                                selectedIpIdx = 0
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text("↻ Quét lại mạng", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                if (addrs.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        addrs.forEachIndexed { idx, net ->
                            val picked = idx == selectedIpIdx
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (picked) FmTheme.c.selectionBg else WlTileBg)
                                    .border(
                                        1.dp,
                                        if (picked) WlAccent else WlThumbBorder,
                                        RoundedCornerShape(7.dp)
                                    )
                                    .clickable { selectedIpIdx = idx }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Column {
                                    Text(net.label, color = if (picked) WlAccent else WlTextMain, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    Text(net.ip, color = WlTextSub, fontSize = 10.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }

                // Khung Ma QR + Link
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(WlCardDark)
                        .border(1.dp, WlThumbBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "${chosenAddr.label} • ${chosenAddr.ip}:${liveSnap.port}",
                        color = WlAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    QrCodeCanvas(
                        content = shareUrl,
                        modifier = Modifier.size(230.dp)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0B0F18))
                            .border(0.8.dp, WlThumbBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = shareUrl,
                            color = WlTextMain,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(FmTheme.c.accentCrimson)
                                .clickable {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("Liên kết Local FM", shareUrl))
                                    onStatus("Đã chép link: $shareUrl")
                                }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Chép liên kết", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF047857))
                                .clickable {
                                    val msg = buildString {
                                        append(shareUrl)
                                        if (liveSnap.pinEnabled) append("\nMã PIN: ${liveSnap.pin}")
                                    }
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, msg)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(sendIntent, "Chia sẻ link Rổ trắng"))
                                    }.onFailure {
                                        onStatus("Không mở được hộp chia sẻ: ${it.message}")
                                    }
                                }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Chia sẻ liên kết", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(FmTheme.c.surfaceAlt)
                                .clickable {
                                    serverSnap = liveServer.snapshot()
                                    if (selectedIpIdx >= (serverSnap?.addresses?.size ?: 1)) selectedIpIdx = 0
                                    onStatus("Đã quét lại địa chỉ mạng nội bộ")
                                }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("↻", color = WlTextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Khung khoa PIN 4 so + cong tac bat/tat
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(WlCardDark)
                        .border(
                            1.dp,
                            if (liveSnap.pinEnabled) WlAmber.copy(alpha = 0.7f) else WlThumbBorder,
                            RoundedCornerShape(10.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (liveSnap.pinEnabled) "Khóa mã PIN: ${liveSnap.pin}" else "Khóa mã PIN: ĐANG TẮT",
                            color = if (liveSnap.pinEnabled) WlAmber else WlTextSub,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = if (liveSnap.pinEnabled) {
                                "Sai 5 lần tự khóa IP • Nên bật khi dùng chung Wi-Fi"
                            } else {
                                "Máy quét QR vào tải thẳng • Chỉ tắt ở Điểm phát sóng riêng"
                            },
                            color = WlTextSub,
                            fontSize = 10.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (liveSnap.pinEnabled) Color(0xFF78350F) else Color(0xFF1F2937))
                            .clickable {
                                liveServer.setPinEnabled(!liveSnap.pinEnabled)
                                serverSnap = liveServer.snapshot()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (liveSnap.pinEnabled) "Tắt PIN" else "Bật PIN",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Cong tac chieu Hung nguoc (iPhone/PC -> Local FM)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(WlCardDark)
                        .border(
                            1.dp,
                            if (liveSnap.uploadEnabled) WlAccent.copy(alpha = 0.7f) else WlThumbBorder,
                            RoundedCornerShape(10.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (liveSnap.uploadEnabled) "Chiều Hứng (Nhận tệp): ĐANG BẬT" else "Chiều Hứng (Nhận tệp): ĐANG TẮT",
                            color = if (liveSnap.uploadEnabled) WlAccent else WlTextSub,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Lưu vào: ${shortLocalPath(inboxDir)} (chống ghi đè, không xóa tệp cũ)",
                            color = WlTextSub,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (liveSnap.uploadEnabled) FmTheme.c.selectionBg else Color(0xFF1F2937))
                            .clickable {
                                liveServer.setUploadEnabled(!liveSnap.uploadEnabled)
                                serverSnap = liveServer.snapshot()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (liveSnap.uploadEnabled) "Tắt Hứng" else "Bật Hứng",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Danh sach tep vua hung duoc tu iPhone / PC (hien theo thoi gian thuc)
                if (liveSnap.recentReceived.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(WlCardDark)
                            .border(1.dp, WlGreen.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Vừa nhận ${liveSnap.uploadCount} tệp (${FileOps.formatSize(liveSnap.bytesReceived)})",
                                color = WlGreen,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF047857))
                                    .clickable {
                                        stopServerNow(silent = true)
                                        onOpenInboxDir(inboxDir)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("Mở thư mục nhận", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        liveSnap.recentReceived.take(8).forEach { rec ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(WlTileBg)
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "✓ ${rec.name}",
                                    color = WlTextMain,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                                )
                                Text(
                                    text = FileOps.formatSize(rec.size),
                                    color = WlGreen,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }

                // Cong tac ngay gui (chi hien khi co tep trong Ro trang de gui di)
                if (items.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(WlCardDark)
                            .border(
                                1.dp,
                                if (liveSnap.stampNowEnabled) WlGreen.copy(alpha = 0.7f) else WlThumbBorder,
                                RoundedCornerShape(10.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = if (liveSnap.stampNowEnabled) "Ngày gửi: Hôm nay (vào Ảnh chính)" else "Ngày gửi: Giữ nguyên gốc",
                                color = if (liveSnap.stampNowEnabled) WlGreen else WlTextSub,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (liveSnap.stampNowEnabled) {
                                    "Chỉ đổi giờ trên bản gửi đi (không nén lại) • Tệp gốc máy này giữ nguyên"
                                } else {
                                    "Giữ nguyên ngày chụp & SHA-256 gốc 100% (hợp bắn sang PC)"
                                },
                                color = WlTextSub,
                                fontSize = 10.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (liveSnap.stampNowEnabled) Color(0xFF064E3B) else Color(0xFF1F2937))
                                .clickable {
                                    liveServer.setStampNowEnabled(!liveSnap.stampNowEnabled)
                                    serverSnap = liveServer.snapshot()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (liveSnap.stampNowEnabled) "Dùng gốc" else "Dùng hôm nay",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Text(
                    text = "Tăng tốc ĐANG BẬT: giữ sáng màn chống bóp sóng • ống TCP 1 MB • Keep-Alive • đẩy 4–6 làn song song • vá ngày video trực tiếp. Phát Điểm phát sóng 5 GHz + tắt 4G để đạt tốc độ cao nhất (0 MB data).",
                    color = WlTextSub,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }
        return
    }

    // CHẾ ĐỘ XEM & GỠ CON BÊN TRONG THƯ MỤC CỦA RỔ TRẮNG
    if (currentBrowseDir != null) {
        val activeChildren = remember(dirChildren, excludedKeys) {
            dirChildren.filterNot { it.key in excludedKeys }
        }
        val excludedInHere = dirChildren.size - activeChildren.size
        val selecting = childSelectedKeys.isNotEmpty()

        fun toggleChildSelect(child: WhitelistItem) {
            if (child.key in childSelectedKeys) {
                childSelectedKeys = childSelectedKeys - child.key
                childRangeAnchors = childRangeAnchors.filterNot { it == child.key }
            } else {
                childSelectedKeys = childSelectedKeys + child.key
                childRangeAnchors = childRangeAnchors + child.key
            }
        }

        fun selectAllChildren() {
            val all = activeChildren.map { it.key }.toSet()
            childRangeAnchors = emptyList()
            childSelectedKeys = if (all.isNotEmpty() && childSelectedKeys.containsAll(all)) emptySet() else all
        }

        fun selectRangeChildren() {
            val idxMap = HashMap<String, Int>(activeChildren.size * 2)
            activeChildren.forEachIndexed { i, it -> idxMap[it.key] = i }
            val anchors = childRangeAnchors.mapNotNull { idxMap[it] }
            if (anchors.size >= 2) {
                val pair = anchors.takeLast(2)
                val lo = minOf(pair[0], pair[1])
                val hi = maxOf(pair[0], pair[1])
                childSelectedKeys = childSelectedKeys + activeChildren.subList(lo, hi + 1).map { it.key }
                childRangeAnchors = emptyList()
            }
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            // Thanh tren cua thu muc con trong Ro trang
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(WlCardDark)
                    .border(1.dp, WlAccent.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(FmTheme.c.surfaceAlt)
                            .clickable { browseStack = browseStack.dropLast(1) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("←", color = WlTextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentBrowseDir.name,
                            color = WlTextMain,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append("Trong Rổ • ${activeChildren.size} mục sẽ gửi")
                                if (excludedInHere > 0) append(" • đã gỡ $excludedInHere")
                            },
                            color = WlAccent,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (excludedKeys.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(FmTheme.c.selectionBg)
                            .clickable {
                                onClearExcluded()
                                onStatus("Đã khôi phục tất cả mục con vào lại Rổ trắng")
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text("Khôi phục (${excludedKeys.size})", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Nhac an toan: go khoi Ro khong xoa tep goc
            Text(
                text = "Bấm ✕ hoặc nhấn giữ để gỡ bớt mục con khỏi Rổ (chỉ không phát qua QR — tệp gốc trên máy vẫn nguyên).",
                color = WlTextSub,
                fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            // Thanh chon nhieu muc con de go 1 luot
            if (selecting) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(FmTheme.c.selectionBg)
                        .border(1.dp, WlAccent, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Đã chọn ${childSelectedKeys.size}",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF991B1B))
                                .clickable {
                                    val count = childSelectedKeys.size
                                    onExcludeKeys(childSelectedKeys)
                                    childSelectedKeys = emptySet()
                                    childRangeAnchors = emptyList()
                                    onStatus("Đã gỡ $count mục con khỏi Rổ trắng (tệp gốc giữ nguyên)")
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text("Gỡ khỏi Rổ", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        if (childRangeAnchors.size >= 2) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(FmTheme.c.accentCrimson)
                                    .clickable { selectRangeChildren() }
                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                Text("Đoạn", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF1F2937))
                                .clickable { selectAllChildren() }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        ) {
                            Text("Hết", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF1F2937))
                                .clickable {
                                    childSelectedKeys = emptySet()
                                    childRangeAnchors = emptyList()
                                }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        ) {
                            Text("✕", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Danh sach / Luoi muc con ben trong thu muc
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    dirLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Đang đọc thư mục...", color = WlTextSub, fontSize = 13.sp)
                    }
                    dirError != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Lỗi: $dirError", color = WlDanger, fontSize = 12.sp)
                    }
                    activeChildren.isEmpty() -> Column(
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (excludedInHere > 0) "Đã gỡ hết $excludedInHere mục con trong thư mục này" else "Thư mục này trống",
                            color = WlTextMain,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    displayMode == DisplayMode.LIST -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            items(activeChildren, key = { it.key }) { child ->
                                val isSelected = child.key in childSelectedKeys
                                val (metaLine, metaColor) = rememberWhitelistMetaLine(
                                    entry = child,
                                    showHidden = showHidden,
                                    metaVersion = metaVersion,
                                    compact = false
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSelected) FmTheme.c.selectionBg else WlTileBg)
                                        .border(
                                            width = if (isSelected) 1.dp else 0.6.dp,
                                            color = if (isSelected) WlAccent else WlThumbBorder,
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .combinedClickable(
                                            onClick = {
                                                if (selecting) toggleChildSelect(child)
                                                else if (child.isDir) browseStack = browseStack + child
                                            },
                                            onLongClick = { toggleChildSelect(child) }
                                        )
                                        .padding(horizontal = 8.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (selecting) {
                                        Text(
                                            text = if (isSelected) "☑" else "☐",
                                            color = if (isSelected) WlAccent else WlTextSub,
                                            fontSize = 15.sp
                                        )
                                    }
                                    WhitelistThumbBox(
                                        entry = child,
                                        modifier = Modifier.size(40.dp),
                                        badgeFontSp = 9
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = child.name,
                                            color = WlTextMain,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (child.isDir) "$metaLine ›" else metaLine,
                                            color = metaColor,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(FmTheme.c.surfaceAlt)
                                            .clickable {
                                                onExcludeKeys(setOf(child.key))
                                                onStatus("Đã gỡ \"${child.name}\" khỏi Rổ (tệp gốc giữ nguyên)")
                                            }
                                            .padding(horizontal = 8.dp, vertical = 5.dp)
                                    ) {
                                        Text("✕", color = WlDanger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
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
                            items(activeChildren, key = { it.key }) { child ->
                                val isSelected = child.key in childSelectedKeys
                                val (metaLine, metaColor) = rememberWhitelistMetaLine(
                                    entry = child,
                                    showHidden = showHidden,
                                    metaVersion = metaVersion,
                                    compact = cols >= 4
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSelected) FmTheme.c.selectionBg else WlTileBg)
                                        .border(
                                            width = if (isSelected) 1.5.dp else 0.6.dp,
                                            color = if (isSelected) WlAccent else WlThumbBorder,
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .combinedClickable(
                                            onClick = {
                                                if (selecting) toggleChildSelect(child)
                                                else if (child.isDir) browseStack = browseStack + child
                                            },
                                            onLongClick = { toggleChildSelect(child) }
                                        )
                                        .padding(5.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                                        WhitelistThumbBox(
                                            entry = child,
                                            modifier = Modifier.fillMaxSize(),
                                            badgeFontSp = if (cols >= 4) 10 else 12
                                        )
                                        if (selecting) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopStart)
                                                    .padding(3.dp)
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(if (isSelected) WlAccent else Color(0xBB090B10))
                                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                            ) {
                                                Text(
                                                    text = if (isSelected) "✓" else " ",
                                                    color = Color.Black,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(3.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color(0xBB090B10))
                                                .clickable {
                                                    onExcludeKeys(setOf(child.key))
                                                    onStatus("Đã gỡ \"${child.name}\" khỏi Rổ (tệp gốc giữ nguyên)")
                                                }
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        ) {
                                            Text("✕", color = WlDanger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Text(
                                        text = child.name,
                                        color = WlTextMain,
                                        fontSize = if (cols >= 4) 10.sp else 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = metaLine,
                                        color = metaColor,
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

            // Nut quay ve goc Ro trang & phat QR ngay
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(FmTheme.c.surfaceAlt)
                        .clickable { browseStack = emptyList() }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Về gốc Rổ trắng", color = WlTextMain, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .weight(1.4f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF047857))
                        .clickable { startServerNow() }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Mở cổng QR & Link", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }

    // MÀN GỐC RỔ TRẮNG
    val visibleItems = remember(items, showHidden, sortOrder) {
        val filtered = if (showHidden) items else items.filterNot { it.name.startsWith(".") }
        sortWhitelist(filtered, sortOrder)
    }
    val hiddenCount = items.size - visibleItems.size
    val dirCount = visibleItems.count { it.isDir }
    val fileCount = visibleItems.size - dirCount
    val knownBytes = visibleItems.filter { !it.isDir }.sumOf { it.size.coerceAtLeast(0L) }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Thanh dieu huong dau trang
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(WlCardDark)
                .border(1.dp, WlThumbBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(FmTheme.c.surfaceAlt)
                        .clickable(onClick = onBackHome)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("←", color = WlTextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Column {
                    Text(
                        text = "Rổ trắng (${items.size})",
                        color = WlTextMain,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (items.isEmpty()) {
                            "Chưa chọn mục nào"
                        } else {
                            buildString {
                                if (dirCount > 0) append("$dirCount thư mục (bấm để xem con)")
                                if (dirCount > 0 && fileCount > 0) append(" • ")
                                if (fileCount > 0) append("$fileCount tệp (${FileOps.formatSize(knownBytes)})")
                                if (hiddenCount > 0) {
                                    if (isNotEmpty()) append(" • ")
                                    append("đang ẩn $hiddenCount")
                                }
                            }
                        },
                        color = WlGreen,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (items.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF0369A1))
                            .clickable(onClick = onSearchWhitelist)
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text("🔍 Tìm", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF7F1D1D))
                            .clickable(onClick = onClearAll)
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text("Xóa sạch", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Hien thanh nho neu dang co muc con bi go khoi thu muc trong Ro
        if (excludedKeys.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF172554))
                    .border(0.8.dp, WlAccent.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Đã lọc bỏ ${excludedKeys.size} mục con trong thư mục (tệp gốc giữ nguyên)",
                    color = Color(0xFFDBEAFE),
                    fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(FmTheme.c.accentCrimson)
                        .clickable {
                            onClearExcluded()
                            onStatus("Đã khôi phục lại toàn bộ mục con vào Rổ trắng")
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Khôi phục", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Danh sach hoac Luoi cac mon trong Ro trang
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                items.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Rổ trắng đang trống",
                            color = WlTextMain,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Ở Bộ nhớ máy, Danh mục, Termux ~/ hoặc Vùng sâu: nhấn giữ để chọn nhiều hoặc bấm ⋮ trên từng mục → chọn \"+ Rổ trắng\".",
                            color = WlTextSub,
                            fontSize = 12.sp
                        )
                    }
                }
                visibleItems.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Đang ẩn $hiddenCount mục bắt đầu bằng dấu chấm (.)",
                            color = WlTextMain,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Bật \"Hiện tệp ẩn\" trong menu ⋮ để xem lại.",
                            color = WlTextSub,
                            fontSize = 11.sp
                        )
                    }
                }
                displayMode == DisplayMode.LIST -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(visibleItems, key = { it.key }) { entry ->
                            val (metaLine, metaColor) = rememberWhitelistMetaLine(
                                entry = entry,
                                showHidden = showHidden,
                                metaVersion = metaVersion,
                                compact = false
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(WlTileBg)
                                    .border(0.6.dp, WlThumbBorder, RoundedCornerShape(8.dp))
                                    .then(
                                        if (entry.isDir) {
                                            Modifier.clickable { browseStack = listOf(entry) }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                WhitelistThumbBox(
                                    entry = entry,
                                    modifier = Modifier.size(40.dp),
                                    badgeFontSp = 9
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = entry.name,
                                        color = WlTextMain,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (entry.isDir) "$metaLine • chạm xem con ›" else metaLine,
                                        color = metaColor,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(FmTheme.c.surfaceAlt)
                                        .clickable { onRemove(entry.key) }
                                        .padding(horizontal = 8.dp, vertical = 5.dp)
                                ) {
                                    Text("✕", color = WlDanger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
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
                        items(visibleItems, key = { it.key }) { entry ->
                            val (metaLine, metaColor) = rememberWhitelistMetaLine(
                                entry = entry,
                                showHidden = showHidden,
                                metaVersion = metaVersion,
                                compact = cols >= 4
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(WlTileBg)
                                    .border(0.6.dp, WlThumbBorder, RoundedCornerShape(8.dp))
                                    .then(
                                        if (entry.isDir) {
                                            Modifier.clickable { browseStack = listOf(entry) }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .padding(5.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                                    WhitelistThumbBox(
                                        entry = entry,
                                        modifier = Modifier.fillMaxSize(),
                                        badgeFontSp = if (cols >= 4) 10 else 12
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xBB090B10))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = if (entry.isDir) "${entry.zoneShort}›" else entry.zoneShort,
                                            color = zoneColorOf(entry),
                                            fontSize = if (cols >= 4) 7.5.sp else 8.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xBB090B10))
                                            .clickable { onRemove(entry.key) }
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text("✕", color = WlDanger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Text(
                                    text = entry.name,
                                    color = WlTextMain,
                                    fontSize = if (cols >= 4) 10.sp else 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = metaLine,
                                    color = metaColor,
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

        // Khung chon thu muc nhan + nut mo cong 2 chieu (mo duoc ke ca khi Ro dang trong!)
        val presetInboxes = remember(rootLocalDir, currentLocalDir) {
            val base = linkedMapOf(
                "Tải về" to File(rootLocalDir, "Download/LocalFM-Inbox"),
                "DCIM" to File(rootLocalDir, "DCIM/LocalFM-Inbox"),
                "Ảnh" to File(rootLocalDir, "Pictures/LocalFM-Inbox")
            )
            if (currentLocalDir.exists() && currentLocalDir.isDirectory &&
                base.values.none { it.path == currentLocalDir.path }
            ) {
                base["Đang mở (${currentLocalDir.name.ifEmpty { "/" }})"] = currentLocalDir
            }
            base.entries.toList()
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(WlCardDark)
                .border(
                    1.dp,
                    if (items.isNotEmpty()) WlGreen.copy(alpha = 0.6f) else WlAccent.copy(alpha = 0.6f),
                    RoundedCornerShape(10.dp)
                )
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Thư mục Hứng: ${shortLocalPath(inboxDir)}",
                    color = WlAccent,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(FmTheme.c.surfaceAlt)
                        .clickable { onOpenInboxDir(inboxDir) }
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text("Mở TM", color = WlTextMain, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                presetInboxes.forEach { (label, dir) ->
                    val picked = inboxDir.path == dir.path
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (picked) FmTheme.c.selectionBg else WlTileBg)
                            .border(
                                0.8.dp,
                                if (picked) WlAccent else WlThumbBorder,
                                RoundedCornerShape(6.dp)
                            )
                            .clickable {
                                onChangeInboxDir(dir)
                                onStatus("Đặt thư mục Hứng: ${shortLocalPath(dir)}")
                            }
                            .padding(horizontal = 5.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (picked) WlAccent else WlTextSub,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (items.isNotEmpty()) Color(0xFF047857) else FmTheme.c.accentCrimson)
                    .clickable { startServerNow() }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (items.isNotEmpty()) {
                        "Mở cổng 2 chiều — Gửi ${items.size} mục & Hứng tệp"
                    } else {
                        "Mở cổng Hứng QR (Nhận ảnh/video/tệp từ iPhone & PC)"
                    },
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "Khóa phạm vi: máy kia chỉ tải được các mục trong Rổ trắng và chỉ gửi được vào đúng thư mục Hứng trên.",
                color = WlTextSub,
                fontSize = 10.sp
            )
        }
    }
}
