package dev.bosz.localfm

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

data class PipController(
    val isInPip: Boolean = false,
    val enterPip: () -> Unit = {}
)

data class TermuxSafController(
    val treeUri: Uri? = null,
    val requestConnect: () -> Unit = {},
    val disconnect: () -> Unit = {}
)

val LocalPipController = staticCompositionLocalOf { PipController() }
val LocalTermuxSaf = staticCompositionLocalOf { TermuxSafController() }

data class SafDirNode(
    val docId: String,
    val name: String
)

data class SafItem(
    val docId: String,
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val isDir: Boolean,
    val size: Long,
    val lastModified: Long,
    val parentDocumentId: String? = null
)

enum class ClipboardMode { COPY, CUT }

sealed class ClipboardItem {
    abstract val key: String
    abstract val name: String

    data class Local(val path: String) : ClipboardItem() {
        override val key: String get() = "local:$path"
        override val name: String get() = File(path).name
    }

    data class Saf(val treeUri: Uri, val item: SafItem) : ClipboardItem() {
        override val key: String
            get() = "saf:$treeUri|${item.parentDocumentId ?: "?"}|${item.docId}"
        override val name: String get() = item.name
    }

    data class Deep(val path: String, override val name: String, val isDir: Boolean, val size: Long) : ClipboardItem() {
        override val key: String get() = "deep:$path"
    }
}

data class FileClipboard(
    val mode: ClipboardMode,
    val items: List<ClipboardItem>
)

data class SafPasteDest(
    val treeUri: Uri,
    val docId: String,
    val label: String,
    val reload: () -> Unit
)

private val SafCardDark: Color get() = FmTheme.c.surface
private val SafTileBg: Color get() = FmTheme.c.surfaceElevated
private val SafThumbBg: Color get() = FmTheme.c.thumbBg
private val SafThumbBorder: Color get() = FmTheme.c.border
private val SafAccent: Color get() = FmTheme.c.accent
private val SafGreen: Color get() = FmTheme.c.green
private val SafTextMain: Color get() = FmTheme.c.textMain
private val SafTextSub: Color get() = FmTheme.c.textSub
private val SafDanger: Color get() = FmTheme.c.danger

private object SafBgRunner {
    private val exec = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    fun <T> run(work: () -> T, onDone: (T) -> Unit) {
        exec.execute {
            val res = work()
            main.post { onDone(res) }
        }
    }
}

object TermuxSafOps {
    private val PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    fun rootDocId(treeUri: Uri): String = DocumentsContract.getTreeDocumentId(treeUri)

    private val safDeepMtimeCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()
    private const val SAF_MTIME_TTL_MS = 20_000L
    private val safDirListCache = java.util.concurrent.ConcurrentHashMap<String, Pair<List<SafItem>, Long>>()
    private const val SAF_DIR_TTL_MS = 20_000L

    fun invalidateMtimeCache() {
        safDeepMtimeCache.clear()
        safDirListCache.clear()
    }

    fun getCachedDir(treeUri: Uri, docId: String, showHidden: Boolean, sortOrder: SortOrder): List<SafItem>? {
        val key = "$treeUri|$docId|$showHidden|${sortOrder.name}"
        val pair = safDirListCache[key] ?: return null
        if (System.currentTimeMillis() - pair.second > SAF_DIR_TTL_MS) {
            safDirListCache.remove(key)
            return null
        }
        return pair.first
    }

    fun putCachedDir(treeUri: Uri, docId: String, showHidden: Boolean, sortOrder: SortOrder, list: List<SafItem>) {
        if (safDirListCache.size >= 32) safDirListCache.clear()
        safDirListCache["$treeUri|$docId|$showHidden|${sortOrder.name}"] = list to System.currentTimeMillis()
    }

    private fun computeSafDeepMtime(
        context: Context,
        treeUri: Uri,
        dirDocId: String,
        ownMod: Long,
        showHidden: Boolean,
        deadlineMs: Long
    ): Long {
        val key = "$treeUri|$dirDocId|$showHidden"
        val now = System.currentTimeMillis()
        safDeepMtimeCache[key]?.let { (cached, ts) ->
            if (now - ts <= SAF_MTIME_TTL_MS) return maxOf(ownMod, cached)
        }
        var best = ownMod
        val stack = ArrayDeque<Pair<String, Int>>()
        stack.add(dirDocId to 0)
        var dirsVisited = 0
        while (stack.isNotEmpty() && dirsVisited < 80 && System.currentTimeMillis() < deadlineMs) {
            val (curId, depth) = stack.removeFirst()
            dirsVisited++
            val cUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, curId)
            runCatching {
                context.contentResolver.query(cUri, PROJECTION, null, null, null)?.use { c ->
                    val iId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val iName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val iMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val iMod = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    while (c.moveToNext()) {
                        val id = if (iId >= 0) c.getString(iId) else null
                        val name = if (iName >= 0) c.getString(iName) else null
                        if (id.isNullOrEmpty() || name.isNullOrEmpty()) continue
                        if (!showHidden && name.startsWith(".")) continue
                        val mod = if (iMod >= 0 && !c.isNull(iMod)) c.getLong(iMod) else 0L
                        if (mod > best) best = mod
                        val mime = if (iMime >= 0) (c.getString(iMime) ?: "") else ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR && depth < 4 && dirsVisited < 80) {
                            if (!showHidden && (name == "node_modules" || name == ".gradle" || name == ".git" || name == "__pycache__")) continue
                            stack.addLast(id to (depth + 1))
                        }
                    }
                }
            }
        }
        safDeepMtimeCache[key] = best to now
        return best
    }

    fun listChildren(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        showHidden: Boolean,
        sortOrder: SortOrder,
        computeDeepMtime: Boolean = false
    ): Result<List<SafItem>> = runCatching {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val out = ArrayList<SafItem>(64)
        context.contentResolver.query(childrenUri, PROJECTION, null, null, null)?.use { c ->
            val iId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val iName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val iMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val iSize = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val iMod = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (c.moveToNext()) {
                val id = if (iId >= 0) c.getString(iId) else null
                val name = if (iName >= 0) c.getString(iName) else null
                if (id.isNullOrEmpty() || name.isNullOrEmpty()) continue
                if (!showHidden && name.startsWith(".")) continue
                val mime = if (iMime >= 0) (c.getString(iMime) ?: "") else ""
                val isDir = (mime == DocumentsContract.Document.MIME_TYPE_DIR)
                val size = if (iSize >= 0 && !c.isNull(iSize)) c.getLong(iSize) else 0L
                val mod = if (iMod >= 0 && !c.isNull(iMod)) c.getLong(iMod) else 0L
                val itemUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                out.add(
                    SafItem(
                        docId = id,
                        uri = itemUri,
                        name = name,
                        mimeType = mime,
                        isDir = isDir,
                        size = size,
                        lastModified = mod,
                        parentDocumentId = parentDocId
                    )
                )
            }
        } ?: error("Không đọc được thư mục từ Termux")

        if (computeDeepMtime && (sortOrder == SortOrder.NEWEST || sortOrder == SortOrder.OLDEST)) {
            val deadline = System.currentTimeMillis() + 850L
            for (i in out.indices) {
                val it = out[i]
                if (it.isDir && System.currentTimeMillis() < deadline) {
                    val deepMod = computeSafDeepMtime(context, treeUri, it.docId, it.lastModified, showHidden, deadline)
                    if (deepMod > it.lastModified) {
                        out[i] = it.copy(lastModified = deepMod)
                    }
                }
            }
        }

        val cmp: Comparator<SafItem> = when (sortOrder.name) {
            "NEWEST" -> compareByDescending<SafItem> { it.isDir }.thenByDescending { it.lastModified }
            "OLDEST" -> compareByDescending<SafItem> { it.isDir }.thenBy { it.lastModified }
            "LARGEST", "SIZE_DESC" -> compareByDescending<SafItem> { it.isDir }.thenByDescending { it.size }
            "SMALLEST", "SIZE_ASC" -> compareByDescending<SafItem> { it.isDir }.thenBy { it.size }
            "NAME_DESC", "Z_TO_A" -> compareByDescending<SafItem> { it.isDir }
                .thenByDescending { it.name.lowercase(Locale.ROOT) }
            else -> compareByDescending<SafItem> { it.isDir }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        }
        out.sortedWith(cmp)
    }

    fun createFolder(context: Context, treeUri: Uri, parentDocId: String, name: String): Result<Unit> = runCatching {
        val clean = name.trim()
        require(clean.isNotEmpty() && !clean.contains('/')) { "Tên thư mục không hợp lệ" }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            context.contentResolver,
            parentUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            clean
        )
        require(created != null) { "Termux từ chối tạo thư mục" }
    }

    fun renameItem(context: Context, item: SafItem, newName: String): Result<Unit> = runCatching {
        val clean = newName.trim()
        require(clean.isNotEmpty() && !clean.contains('/')) { "Tên mới không hợp lệ" }
        val res = DocumentsContract.renameDocument(context.contentResolver, item.uri, clean)
        require(res != null) { "Đổi tên thất bại" }
    }

    fun deleteItem(context: Context, item: SafItem): Result<Unit> = runCatching {
        val ok = DocumentsContract.deleteDocument(context.contentResolver, item.uri)
        require(ok) { "Không xóa được mục này" }
    }

    fun isSameOrDescendant(
        context: Context,
        treeUri: Uri,
        ancestorDocId: String,
        candidateDocId: String
    ): Result<Boolean> = runCatching {
        val queue = ArrayDeque<String>()
        val visited = HashSet<String>()
        queue.add(ancestorDocId)
        visited.add(ancestorDocId)

        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == candidateDocId) return@runCatching true

            val children = listChildren(
                context,
                treeUri,
                current,
                true,
                SortOrder.NAME_ASC
            ).getOrThrow()

            for (child in children) {
                if (child.isDir && visited.add(child.docId)) {
                    queue.addLast(child.docId)
                }
            }
        }
        false
    }

    fun removeSafOccurrence(
        context: Context,
        treeUri: Uri,
        item: SafItem
    ): Result<Unit> = runCatching {
        val parentId = item.parentDocumentId
            ?: error("Không xác định được thư mục cha; giữ nguyên nguồn")

        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
        try {
            DocumentsContract.removeDocument(
                context.contentResolver,
                item.uri,
                parentUri
            )
        } catch (unsupported: UnsupportedOperationException) {
            if (treeUri.authority != "com.termux.documents") throw unsupported
            TermuxSafDeleteBridge.delete(
                context,
                item.docId,
                parentId
            ).getOrThrow()
        }
        invalidateMtimeCache()
    }

    fun sha256(context: Context, item: SafItem): Result<String> = runCatching {
        require(!item.isDir) { "Không tính SHA-256 cho thư mục" }
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        context.contentResolver.openInputStream(item.uri)?.use { inp ->
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        } ?: error("Không mở được luồng đọc tệp")
        md.digest().joinToString("") { "%02x".format(it) }
    }

    fun readTextPreview(context: Context, item: SafItem, maxBytes: Int = 128 * 1024): Result<String> = runCatching {
        require(!item.isDir) { "Đây là thư mục" }
        context.contentResolver.openInputStream(item.uri)?.use { inp ->
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val n = inp.read(buf, total, maxBytes - total)
                if (n <= 0) break
                total += n
            }
            val text = String(buf, 0, total, Charsets.UTF_8)
            if (total >= maxBytes) "$text\n\n... (cắt bớt ở mốc 128KB)" else text
        } ?: error("Không đọc được nội dung tệp")
    }

    fun exportToLocal(context: Context, treeUri: Uri, item: SafItem, destDir: File): Result<File> = runCatching {
        require(destDir.isDirectory || destDir.mkdirs()) { "Không mở được thư mục đích" }
        if (item.isDir) {
            val targetDir = uniqueLocalTarget(destDir, item.name)
            require(targetDir.mkdirs()) { "Không tạo được thư mục đích" }
            exportDirRec(context, treeUri, item.docId, targetDir)
            targetDir
        } else {
            val targetFile = uniqueLocalTarget(destDir, item.name)
            context.contentResolver.openInputStream(item.uri)?.use { inp ->
                targetFile.outputStream().use { out -> inp.copyTo(out, 64 * 1024) }
            } ?: error("Không đọc được tệp nguồn từ Termux")
            targetFile
        }
    }

    private fun exportDirRec(context: Context, treeUri: Uri, dirDocId: String, destDir: File) {
        val children = listChildren(context, treeUri, dirDocId, true, SortOrder.NEWEST).getOrThrow()
        for (child in children) {
            if (child.isDir) {
                val sub = File(destDir, child.name)
                sub.mkdirs()
                exportDirRec(context, treeUri, child.docId, sub)
            } else {
                val outFile = File(destDir, child.name)
                context.contentResolver.openInputStream(child.uri)?.use { inp ->
                    outFile.outputStream().use { out -> inp.copyTo(out, 64 * 1024) }
                }
            }
        }
    }

    fun uniqueSafName(context: Context, treeUri: Uri, parentDocId: String, desiredName: String): String {
        val existing = listChildren(context, treeUri, parentDocId, true, SortOrder.NEWEST)
            .getOrDefault(emptyList())
            .map { it.name }
            .toHashSet()
        if (desiredName !in existing) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var i = 1
        while (true) {
            val cand = "${base}_($i)$ext"
            if (cand !in existing) return cand
            i++
        }
    }

    fun importFromLocal(context: Context, treeUri: Uri, parentDocId: String, src: File): Result<Unit> = runCatching {
        require(src.exists()) { "Không thấy tệp nguồn" }
        val targetName = uniqueSafName(context, treeUri, parentDocId, src.name)
        importLocalNode(context, treeUri, parentDocId, src, targetName)
    }

    private fun importLocalNode(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        src: File,
        targetName: String
    ) {
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        if (src.isDirectory) {
            val createdDir = DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                targetName
            ) ?: error("Không tạo được thư mục trong Termux")
            val newDocId = DocumentsContract.getDocumentId(createdDir)
            src.listFiles()?.forEach { child ->
                importLocalNode(context, treeUri, newDocId, child, child.name)
            }
        } else {
            val ext = src.extension.lowercase(Locale.ROOT)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            val created = DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                mime,
                targetName
            ) ?: error("Không tạo được tệp đích trong Termux")
            context.contentResolver.openOutputStream(created)?.use { out ->
                src.inputStream().use { inp -> inp.copyTo(out, 64 * 1024) }
            } ?: error("Không mở được luồng ghi vào Termux")
        }
    }

    fun copySafToSaf(
        context: Context,
        srcTreeUri: Uri,
        item: SafItem,
        destTreeUri: Uri,
        destParentDocId: String
    ): Result<Unit> = runCatching {
        if (item.isDir && srcTreeUri == destTreeUri) {
            val nested = isSameOrDescendant(
                context,
                srcTreeUri,
                item.docId,
                destParentDocId
            ).getOrThrow()
            if (nested) {
                error("Không thể dán ${item.name} vào chính nó")
            }
        }
        val targetName = uniqueSafName(context, destTreeUri, destParentDocId, item.name)
        copySafNode(context, srcTreeUri, item, destTreeUri, destParentDocId, targetName)
    }

    private fun copySafNode(
        context: Context,
        srcTreeUri: Uri,
        item: SafItem,
        destTreeUri: Uri,
        destParentDocId: String,
        targetName: String
    ) {
        val destParentUri = DocumentsContract.buildDocumentUriUsingTree(destTreeUri, destParentDocId)
        if (item.isDir) {
            val createdDir = DocumentsContract.createDocument(
                context.contentResolver,
                destParentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                targetName
            ) ?: error("Không tạo được thư mục đích trong Termux")
            val newDocId = DocumentsContract.getDocumentId(createdDir)
            val children = listChildren(context, srcTreeUri, item.docId, true, SortOrder.NEWEST).getOrThrow()
            for (child in children) {
                copySafNode(context, srcTreeUri, child, destTreeUri, newDocId, child.name)
            }
        } else {
            val mime = item.mimeType.takeIf {
                it.isNotBlank() && it != DocumentsContract.Document.MIME_TYPE_DIR
            } ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(item.name.substringAfterLast('.', "").lowercase(Locale.ROOT))
                ?: "application/octet-stream"
            val created = DocumentsContract.createDocument(
                context.contentResolver,
                destParentUri,
                mime,
                targetName
            ) ?: error("Không tạo được tệp đích trong Termux")
            context.contentResolver.openInputStream(item.uri)?.use { inp ->
                context.contentResolver.openOutputStream(created)?.use { out ->
                    inp.copyTo(out, 64 * 1024)
                } ?: error("Không mở được luồng ghi vào Termux")
            } ?: error("Không đọc được tệp nguồn trong Termux")
        }
    }

    private fun uniqueLocalTarget(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (f.exists()) {
            f = File(dir, "${base}_($i)$ext")
            i++
        }
        return f
    }

    fun isLikelyText(name: String): Boolean {
        val low = name.lowercase(Locale.ROOT)
        if (low.startsWith(".") && low.indexOf('.', 1) < 0) return true
        val ext = low.substringAfterLast('.', "")
        return ext in setOf(
            "txt", "md", "sh", "bash", "zsh", "py", "kt", "java", "c", "cpp", "h",
            "json", "xml", "yaml", "yml", "toml", "ini", "conf", "cfg", "properties",
            "gradle", "log", "csv", "html", "css", "js", "ts", "sql", "rc"
        )
    }
}

@Composable
fun TermuxHomeEntryCard(
    connected: Boolean,
    onOpen: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(SafCardDark)
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Termux ~/",
                color = SafTextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (connected) "Đã kết nối • Duyệt, xem, chép 2 chiều không cần root"
                else "Chưa cấp quyền • Bấm để mở thẳng thư mục nhà Termux",
                color = if (connected) SafGreen else SafTextSub,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = if (connected) "Mở ›" else "Kết nối ›",
            color = SafAccent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TermuxSafBrowser(
    onOpenDual: () -> Unit = {},
    rootLocalDir: File,
    downloadDir: File,
    currentLocalDir: File,
    showHidden: Boolean,
    sortOrder: SortOrder,
    displayMode: DisplayMode = DisplayMode.GRID_MEDIUM,
    metaVersion: Int = 0,
    onPinchZoom: (Boolean) -> Unit = {},
    onBackHome: () -> Unit,
    onRegisterBack: ((() -> Boolean)?) -> Unit,
    onStatus: (String) -> Unit,
    onOpenMediaSession: (MediaViewerSession) -> Unit,
    onPutClipboard: (ClipboardMode, List<ClipboardItem>) -> Unit = { _, _ -> },
    onDestChanged: (SafPasteDest?) -> Unit = {},
    onSafDeleted: (Set<String>) -> Unit = {},
    onDeleteSafBatch: (List<SafItem>, () -> Unit) -> Unit = { _, _ -> },
    onExportSafItem: (Uri, SafItem, File) -> Unit = { _, _, _ -> },
    onImportLocalItem: (Uri, String, File, () -> Unit) -> Unit = { _, _, _, _ -> },
    onOpenDocument: (DocSource) -> Unit = {},
    onAddWhitelist: (List<WhitelistItem>) -> Unit = {},
    onAddSearchTargets: (List<SearchTarget>) -> Unit = {},
    initialSearchTreeUri: Uri? = null,
    initialSearchTarget: SafItem? = null,
    onSearchTargetConsumed: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val safCtrl = LocalTermuxSaf.current
    val treeUri = safCtrl.treeUri

    var stack by remember(treeUri) {
        mutableStateOf(
            if (treeUri != null) listOf(SafDirNode(TermuxSafOps.rootDocId(treeUri), "~"))
            else emptyList()
        )
    }
    var items by remember(treeUri) { mutableStateOf<List<SafItem>>(emptyList()) }
    var loading by remember(treeUri) { mutableStateOf(false) }
    var error by remember(treeUri) { mutableStateOf<String?>(null) }
    var filterQuery by remember(treeUri) { mutableStateOf("") }

    var actionItem by remember { mutableStateOf<SafItem?>(null) }
    var renameTarget by remember { mutableStateOf<SafItem?>(null) }
    var deleteTarget by remember { mutableStateOf<SafItem?>(null) }
    var showNewFolder by remember { mutableStateOf(false) }
    var showImportPicker by remember { mutableStateOf(false) }
    var detailTarget by remember { mutableStateOf<SafItem?>(null) }
    var textPreviewTarget by remember { mutableStateOf<SafItem?>(null) }
    var selectedDocIds by remember(treeUri) { mutableStateOf<Set<String>>(emptySet()) }
    var safRangeAnchors by remember(treeUri) { mutableStateOf<List<String>>(emptyList()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    var lastLoadedDocId by remember(treeUri) { mutableStateOf<String?>(null) }
    val curNode = stack.lastOrNull()
    val visibleItems = remember(items, filterQuery) {
        val query = filterQuery.trim()
        if (query.isEmpty()) items
        else items.filter { it.name.contains(query, ignoreCase = true) }
    }

    fun resolveSearchStack(
        target: SafItem,
        entries: List<SafCachedEntry>,
        rootId: String
    ): List<SafDirNode>? {
        val byId = entries.associateBy { it.docId }
        val reverse = ArrayList<SafDirNode>()
        val visited = HashSet<String>()
        var cursor = target.docId

        while (cursor != rootId) {
            if (!visited.add(cursor)) return null

            val entry = byId[cursor]
            val nodeName = entry?.name
                ?: if (cursor == target.docId) target.name else return null

            reverse.add(SafDirNode(cursor, nodeName))

            val parentId = entry?.parentDocId
                ?: if (cursor == target.docId) target.parentDocumentId else null

            if (parentId.isNullOrBlank()) return null
            cursor = parentId
        }

        return listOf(SafDirNode(rootId, "~")) + reverse.asReversed()
    }

    fun reload(silent: Boolean = false) {
        val u = treeUri ?: return
        val node = stack.lastOrNull() ?: return
        val keepOld = silent && lastLoadedDocId == node.docId && items.isNotEmpty()
        if (!keepOld) {
            val cached = TermuxSafOps.getCachedDir(u, node.docId, showHidden, sortOrder)
            if (cached != null) {
                items = cached
                lastLoadedDocId = node.docId
                loading = false
            } else {
                loading = true
            }
        }
        error = null
        val wantDeepMtime = (sortOrder == SortOrder.NEWEST || sortOrder == SortOrder.OLDEST)
        SafBgRunner.run({
            TermuxSafOps.listChildren(context, u, node.docId, showHidden, sortOrder, computeDeepMtime = wantDeepMtime)
        }) { res ->
            loading = false
            res.fold(
                onSuccess = {
                    TermuxSafOps.putCachedDir(u, node.docId, showHidden, sortOrder, it)
                    items = it
                    lastLoadedDocId = node.docId
                },
                onFailure = { error = it.message ?: "Lỗi đọc thư mục Termux" }
            )
        }
    }

    fun toggleSelectSaf(item: SafItem) {
        if (item.docId in selectedDocIds) {
            selectedDocIds = selectedDocIds - item.docId
            safRangeAnchors = safRangeAnchors.filterNot { it == item.docId }
        } else {
            selectedDocIds = selectedDocIds + item.docId
            safRangeAnchors = safRangeAnchors + item.docId
        }
    }

    fun selectAllSaf() {
        val allIds = visibleItems.map { it.docId }.toSet()
        safRangeAnchors = emptyList()
        selectedDocIds = if (allIds.isNotEmpty() && selectedDocIds.containsAll(allIds)) {
            emptySet()
        } else {
            allIds
        }
    }

    fun selectRangeSaf() {
        val indexById = HashMap<String, Int>(visibleItems.size * 2)
        visibleItems.forEachIndexed { idx, it -> indexById[it.docId] = idx }
        val anchorIndices = safRangeAnchors.mapNotNull { indexById[it] }
        if (anchorIndices.size >= 2) {
            val pair = anchorIndices.takeLast(2)
            val lo = minOf(pair[0], pair[1])
            val hi = maxOf(pair[0], pair[1])
            selectedDocIds = selectedDocIds + visibleItems.subList(lo, hi + 1).map { it.docId }
            safRangeAnchors = emptyList()
            onStatus("Đã chốt đoạn (${hi - lo + 1} mục) — tick đầu/cuối mới để chọn thêm đoạn")
        }
    }

    fun putSafClipboard(clipMode: ClipboardMode, targets: List<SafItem>) {
        val u = treeUri ?: return
        if (targets.isEmpty()) return
        selectedDocIds = emptySet()
        safRangeAnchors = emptyList()
        onPutClipboard(clipMode, targets.map { ClipboardItem.Saf(u, it) })
    }

    fun deleteSelectedSafBatch() {
        val targets = items.filter { it.docId in selectedDocIds }
        if (targets.isEmpty()) return
        selectedDocIds = emptySet()
        safRangeAnchors = emptyList()
        onDeleteSafBatch(targets) { reload(silent = true) }
    }

    LaunchedEffect(treeUri, initialSearchTreeUri, initialSearchTarget?.docId) {
        val target = initialSearchTarget ?: return@LaunchedEffect
        val activeTree = treeUri

        if (activeTree == null || activeTree != initialSearchTreeUri) {
            onStatus("Không thể mở kết quả: vùng SAF hiện tại không khớp nguồn tìm kiếm.")
            onSearchTargetConsumed(target.docId)
            return@LaunchedEffect
        }

        val rootId = runCatching {
            TermuxSafOps.rootDocId(activeTree)
        }.getOrNull()

        if (rootId == null) {
            onStatus("Không xác định được thư mục gốc SAF.")
            onSearchTargetConsumed(target.docId)
            return@LaunchedEffect
        }

        val cachedStack = resolveSearchStack(
            target,
            UnifiedIndexSync.currentSafEntries(),
            rootId
        )

        if (cachedStack != null) {
            stack = cachedStack
            filterQuery = ""
            onStatus("Đã mở đúng thư mục TERMUX từ kết quả tìm kiếm.")
            onSearchTargetConsumed(target.docId)
            return@LaunchedEffect
        }

        loading = true
        SafBgRunner.run(
            work = {
                runCatching {
                    UnifiedIndexSync.scanSafSnapshot(
                        context = context,
                        treeUri = activeTree,
                        maxEntries = 45_000,
                        timeoutMs = 18_000L
                    )
                }.getOrNull()
            },
            onDone = { scan ->
                loading = false
                val rebuiltStack = scan?.let {
                    resolveSearchStack(target, it.first, rootId)
                }

                if (rebuiltStack != null) {
                    stack = rebuiltStack
                    filterQuery = ""
                    onStatus("Đã mở đúng thư mục TERMUX từ kết quả tìm kiếm.")
                } else {
                    onStatus(
                        "Không dựng được đầy đủ đường dẫn SAF của thư mục này. " +
                        "Hãy làm mới vùng TERMUX rồi thử lại."
                    )
                }

                onSearchTargetConsumed(target.docId)
            }
        )
    }

    LaunchedEffect(treeUri, curNode?.docId, showHidden, sortOrder) {
        selectedDocIds = emptySet()
        safRangeAnchors = emptyList()
        filterQuery = ""
        if (treeUri != null && curNode != null) reload()
    }

    DisposableEffect(treeUri, curNode?.docId, stack) {
        if (treeUri != null && curNode != null) {
            val lbl = stack.joinToString("/") { it.name }.ifEmpty { "~" }
            onDestChanged(SafPasteDest(treeUri, curNode.docId, lbl) { reload(silent = true) })
        } else {
            onDestChanged(null)
        }
        onDispose { onDestChanged(null) }
    }

    DisposableEffect(stack, selectedDocIds) {
        onRegisterBack {
            when {
                selectedDocIds.isNotEmpty() -> {
                    selectedDocIds = emptySet()
                    safRangeAnchors = emptyList()
                    true
                }
                stack.size > 1 -> {
                    stack = stack.dropLast(1)
                    true
                }
                else -> false
            }
        }
        onDispose { onRegisterBack(null) }
    }

    fun openSafItem(item: SafItem) {
        if (item.isDir) {
            stack = stack + SafDirNode(item.docId, item.name)
            return
        }
        val kind = FileOps.mediaKindOf(File(item.name))
        if (kind != null) {
            val sameKind = items.filter { !it.isDir && FileOps.mediaKindOf(File(it.name)) == kind }
            val uriMap = HashMap<String, Uri>(sameKind.size)
            val fileItems = sameKind.map { s ->
                val f = File("/termux/${s.docId}")
                uriMap[f.path] = s.uri
                FileItem(
                    f, s.name, f.path, false, s.size, s.lastModified,
                    zone = MediaZone.TERMUX,
                    uri = s.uri,
                    parentDocumentId = s.parentDocumentId
                )
            }
            val initIdx = sameKind.indexOfFirst { it.docId == item.docId }.coerceAtLeast(0)
            onOpenMediaSession(MediaViewerSession(kind, fileItems, initIdx, uriMap))
        } else if (DocumentStudio.isDocument(item.name) || TermuxSafOps.isLikelyText(item.name)) {
            val isDoc = DocumentStudio.isDocument(item.name)
            onOpenDocument(DocSource.Saf(item.uri, item.name, item.size, forceTextEditor = !isDoc, parentDocumentId = item.parentDocumentId))
        } else {
            actionItem = item
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(10.dp))
            .background(SafCardDark)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // Header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                SafSmallBtn("←") {
                    if (stack.size > 1) stack = stack.dropLast(1) else onBackHome()
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        stack.forEachIndexed { index, node ->
                            if (index > 0) {
                                Text("›", color = SafTextSub, fontSize = 12.sp)
                            }
                            Text(
                                text = node.name,
                                color = if (index == stack.lastIndex) SafTextMain else SafAccent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier.clickable { stack = stack.take(index + 1) }
                            )
                        }
                    }
                    val safDirsCount = remember(items) { items.count { it.isDir } }
                    val safFilesCount = items.size - safDirsCount
                    Text(
                        text = if (treeUri != null) "$safDirsCount thư mục • $safFilesCount tệp • SAF" else "Chưa kết nối",
                        color = SafAccent,
                        fontSize = 10.sp
                    )
                }
            }
            if (treeUri != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SafSmallBtn("↻") { reload() }
                    SafSmallBtn("+TM") { showNewFolder = true }
                    SafSmallBtn("Nhập") { showImportPicker = true }
                    SafSmallBtn("⇄") { onOpenDual() }
                    SafSmallBtn("📋") {
                        val rawP = (if (stack.isEmpty()) "Termux ~/" else stack.joinToString("/") { it.name }).toString()
                        val fullP = if (rawP.startsWith("~/")) "/data/data/com.termux/files/home" + rawP.removePrefix("~") else rawP
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("path", fullP))
                        android.widget.Toast.makeText(context, "Đã chép: $fullP", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(FmTheme.c.surfaceAlt))

        if (treeUri != null) {
            OutlinedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Lọc tên trong thư mục này") },
                placeholder = { Text("Nhập tên tệp hoặc thư mục") }
            )
        }

        if (treeUri != null && selectedDocIds.isNotEmpty()) {
            val selectedItems = items.filter { it.docId in selectedDocIds }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(FmTheme.c.selectionBg)
                    .border(1.dp, SafAccent, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Đã chọn ${selectedDocIds.size} mục",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (safRangeAnchors.size >= 2) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(FmTheme.c.accentCrimson)
                                    .clickable { selectRangeSaf() }
                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                Text("Đoạn", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        SafSmallBtn("Hết") { selectAllSaf() }
                        SafSmallBtn("✕") {
                            selectedDocIds = emptySet()
                            safRangeAnchors = emptyList()
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SafSmallBtn("Chép") { putSafClipboard(ClipboardMode.COPY, selectedItems) }
                    SafSmallBtn("Cắt") { putSafClipboard(ClipboardMode.CUT, selectedItems) }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF6D28D9))
                            .clickable {
                                onAddSearchTargets(selectedItems.map { SearchTarget.SafPath(treeUri, it.docId, it.isDir, it.name) })
                                selectedDocIds = emptySet()
                                safRangeAnchors = emptyList()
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
                                onAddWhitelist(selectedItems.map { WhitelistItem.Saf(treeUri, it) })
                                selectedDocIds = emptySet()
                                safRangeAnchors = emptyList()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("+ Rổ trắng", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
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

        if (treeUri == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Kết nối thư mục nhà ~/ của Termux",
                    color = SafTextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "1. Bấm nút bên dưới để mở hộp thoại chọn thư mục Android.\n2. Mở menu ☰ góc trên bên trái → chọn Termux.\n3. Bấm \"Dùng thư mục này\" (chỉ cần cấp 1 lần duy nhất).",
                    color = SafTextSub,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(FmTheme.c.accentCrimson)
                        .clickable { safCtrl.requestConnect() }
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    Text("Chọn thư mục Termux ~/", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang đọc Termux...", color = SafTextSub, fontSize = 13.sp)
                }
                error != null -> Column(
                    modifier = Modifier.fillMaxSize().padding(12.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(error!!, color = SafDanger, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    SafSmallBtn("Kết nối lại") { safCtrl.requestConnect() }
                }
                items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("(Thư mục trống)", color = SafTextSub, fontSize = 13.sp)
                }
                visibleItems.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Không có mục khớp với từ khóa lọc", color = SafTextSub, fontSize = 13.sp)
                }
                displayMode == DisplayMode.LIST -> {
                    val safDirs = remember(visibleItems) { visibleItems.filter { it.isDir } }
                    val safFiles = remember(visibleItems) { visibleItems.filter { !it.isDir } }
                    var showSafDirs by remember(curNode?.docId) { mutableStateOf(true) }
                    var showSafFiles by remember(curNode?.docId) { mutableStateOf(true) }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (safDirs.isNotEmpty()) {
                            item(key = "hdr_dirs") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(FmTheme.c.thumbBg)
                                        .clickable { showSafDirs = !showSafDirs }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${if (showSafDirs) "▾" else "▸"} Thư mục (${safDirs.size})",
                                        color = Color(0xFFFBBF24),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(if (showSafDirs) "Thu" else "Mở", color = SafTextSub, fontSize = 10.sp)
                                }
                            }
                            if (showSafDirs) {
                                items(safDirs, key = { it.docId }) { item ->
                                    val isSelected = item.docId in selectedDocIds
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (isSelected) FmTheme.c.selectionBg else SafTileBg)
                                            .then(if (isSelected) Modifier.border(1.dp, SafAccent, RoundedCornerShape(6.dp)) else Modifier)
                                            .combinedClickable(
                                                onClick = { if (selectedDocIds.isNotEmpty()) toggleSelectSaf(item) else openSafItem(item) },
                                                onLongClick = { toggleSelectSaf(item) }
                                            )
                                            .padding(horizontal = 8.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isSelected) SafAccent else FmTheme.c.thumbBg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Text("✓", color = FmTheme.c.thumbBg, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            } else {
                                                FileTypeIcon(name = item.name, isDir = true, modifier = Modifier.fillMaxSize(), badgeFontSp = 8)
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.name, color = SafTextMain, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(FileOps.formatTime(item.lastModified), color = SafTextSub, fontSize = 10.sp, maxLines = 1)
                                        }
                                        Text(
                                            text = "⋮",
                                            color = SafTextSub,
                                            fontSize = 16.sp,
                                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { actionItem = item }.padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (safFiles.isNotEmpty()) {
                            item(key = "hdr_files") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(FmTheme.c.thumbBg)
                                        .clickable { showSafFiles = !showSafFiles }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${if (showSafFiles) "▾" else "▸"} Tệp (${safFiles.size})",
                                        color = SafAccent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(if (showSafFiles) "Thu" else "Mở", color = SafTextSub, fontSize = 10.sp)
                                }
                            }
                            if (showSafFiles) {
                                items(safFiles, key = { it.docId }) { item ->
                                    val isSelected = item.docId in selectedDocIds
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (isSelected) FmTheme.c.selectionBg else SafTileBg)
                                            .then(if (isSelected) Modifier.border(1.dp, SafAccent, RoundedCornerShape(6.dp)) else Modifier)
                                            .combinedClickable(
                                                onClick = { if (selectedDocIds.isNotEmpty()) toggleSelectSaf(item) else openSafItem(item) },
                                                onLongClick = { toggleSelectSaf(item) }
                                            )
                                            .padding(horizontal = 8.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isSelected) SafAccent else FmTheme.c.thumbBg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Text("✓", color = FmTheme.c.thumbBg, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            } else {
                                                FileTypeIcon(name = item.name, isDir = false, modifier = Modifier.fillMaxSize(), badgeFontSp = 8)
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.name, color = SafTextMain, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${FileOps.formatSize(item.size)} • ${FileOps.formatTime(item.lastModified)}", color = SafTextSub, fontSize = 10.sp, maxLines = 1)
                                        }
                                        Text(
                                            text = "⋮",
                                            color = SafTextSub,
                                            fontSize = 16.sp,
                                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { actionItem = item }.padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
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
                        items(visibleItems, key = { it.docId }) { item ->
                            val topRecentSaf = remember(visibleItems, sortOrder) {
                                if (sortOrder == SortOrder.NEWEST) visibleItems.sortedByDescending { it.lastModified }.take(5).map { it.docId }
                                else emptyList()
                            }
                            val isSelected = item.docId in selectedDocIds
                            val selecting = selectedDocIds.isNotEmpty()
                            val isTopRecent = item.docId in topRecentSaf
                            val isTop1Recent = topRecentSaf.firstOrNull() == item.docId
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) FmTheme.c.selectionBg else SafTileBg)
                                    .border(
                                        width = when { isSelected -> 1.5.dp; isTop1Recent -> 1.6.dp; isTopRecent -> 1.4.dp; else -> 0.dp },
                                        color = when { isSelected -> SafAccent; isTop1Recent -> SafDanger; isTopRecent -> FmTheme.c.accentGold; else -> Color.Transparent },
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .combinedClickable(
                                        onClick = { if (selecting) toggleSelectSaf(item) else openSafItem(item) },
                                        onLongClick = { toggleSelectSaf(item) }
                                    )
                                    .padding(5.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(SafThumbBg)
                                        .border(0.6.dp, SafThumbBorder, RoundedCornerShape(8.dp)),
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
                                                .padding(3.dp)
                                                .size(20.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(if (isSelected) SafAccent else Color(0xB30F172A))
                                                .border(1.dp, if (isSelected) Color.White else SafTextSub, RoundedCornerShape(4.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Text("✓", color = FmTheme.c.thumbBg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    Text(
                                        text = "⋮",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0x99000000))
                                            .clickable { actionItem = item }
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                                Text(
                                    text = item.name,
                                    color = SafTextMain,
                                    fontSize = if (cols >= 4) 10.sp else 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (item.isDir) {
                                    var dirMeta by remember(item.docId, showHidden, metaVersion) {
                                        mutableStateOf(FolderMetaCache.getSaf(item.docId, showHidden))
                                    }
                                    LaunchedEffect(item.docId, showHidden, metaVersion) {
                                        if (dirMeta == null) {
                                            FolderMetaCache.loadSaf(context, treeUri, item.docId, showHidden) { dirMeta = it }
                                        }
                                    }
                                    Text(
                                        text = dirMeta?.let { FolderMetaCache.format(it, compact = cols >= 4) } ?: "Thư mục",
                                        color = SafAccent,
                                        fontSize = if (cols >= 4) 8.5.sp else 9.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Text(
                                        text = FileOps.formatSize(item.size),
                                        color = SafTextSub,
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

    // Dialog: Action menu cho mục trong Termux
    actionItem?.let { target ->
        AlertDialog(
            onDismissRequest = { actionItem = null },
            containerColor = SafCardDark,
            titleContentColor = SafTextMain,
            textContentColor = SafTextMain,
            title = { Text(target.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp) },
            text = {
                ScrollableDialogColumn(maxHeight = 440.dp, spacedBy = 6.dp, thumbColor = SafAccent) {
                    if (!target.isDir) {
                        val isDoc = DocumentStudio.isDocument(target.name)
                        SafDialogBtn(if (isDoc) "Mở xem / Sửa tài liệu" else "Mở bằng Trình soạn thảo chữ", SafAccent) {
                            actionItem = null
                            onOpenDocument(DocSource.Saf(target.uri, target.name, target.size, forceTextEditor = !isDoc, parentDocumentId = target.parentDocumentId))
                        }
                    }
                    if (!target.isDir && FileOps.mediaKindOf(File(target.name)) != null) {
                        SafDialogBtn("Mở bằng trình xem", SafAccent) {
                            actionItem = null
                            openSafItem(target)
                        }
                    }
                    SafDialogBtn("+ Rổ trắng (Whitelist)", SafGreen) {
                        val u = treeUri ?: return@SafDialogBtn
                        actionItem = null
                        onAddWhitelist(listOf(WhitelistItem.Saf(u, target)))
                    }
                    SafDialogBtn("Chép (khay nhớ chung)", SafGreen) {
                        actionItem = null
                        putSafClipboard(ClipboardMode.COPY, listOf(target))
                    }
                    SafDialogBtn("Cắt (khay nhớ chung)", SafAccent) {
                        actionItem = null
                        putSafClipboard(ClipboardMode.CUT, listOf(target))
                    }
                    SafDialogBtn("Chọn nhiều mục") {
                        actionItem = null
                        if (target.docId !in selectedDocIds) {
                            selectedDocIds = selectedDocIds + target.docId
                            safRangeAnchors = safRangeAnchors + target.docId
                        }
                    }
                    SafDialogBtn("Chép ra /Download", SafGreen) {
                        val u = treeUri ?: return@SafDialogBtn
                        actionItem = null
                        onExportSafItem(u, target, downloadDir)
                    }
                    if (currentLocalDir.path != downloadDir.path) {
                        SafDialogBtn("Chép sang thư mục đang mở (${currentLocalDir.name})") {
                            val u = treeUri ?: return@SafDialogBtn
                            actionItem = null
                            onExportSafItem(u, target, currentLocalDir)
                        }
                    }
                    SafDialogBtn("Đổi tên") {
                        actionItem = null
                        renameTarget = target
                    }
                    SafDialogBtn("Chi tiết & SHA-256") {
                        actionItem = null
                        detailTarget = target
                    }
                    SafDialogBtn("Xóa", SafDanger) {
                        actionItem = null
                        deleteTarget = target
                    }
                    SafDialogBtn("Đổi thư mục gốc Termux", SafTextSub) {
                        actionItem = null
                        safCtrl.requestConnect()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionItem = null }) { Text("Đóng", color = SafTextSub) }
            }
        )
    }

    // Dialog: Tạo thư mục mới trong Termux
    if (showNewFolder && treeUri != null && curNode != null) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            containerColor = SafCardDark,
            titleContentColor = SafTextMain,
            textContentColor = SafTextMain,
            title = { Text("Tạo thư mục trong Termux") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Tên thư mục") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = name
                    showNewFolder = false
                    SafBgRunner.run({ TermuxSafOps.createFolder(context, treeUri, curNode.docId, n) }) { res ->
                        onStatus(res.fold(
                            onSuccess = { reload(); "Đã tạo thư mục $n" },
                            onFailure = { "Lỗi: ${it.message}" }
                        ))
                    }
                }) { Text("Tạo", color = SafAccent) }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolder = false }) { Text("Hủy", color = SafTextSub) }
            }
        )
    }

    // Dialog: Đổi tên
    renameTarget?.let { target ->
        var name by remember(target.docId) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = SafCardDark,
            titleContentColor = SafTextMain,
            textContentColor = SafTextMain,
            title = { Text("Đổi tên") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Tên mới") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = name
                    renameTarget = null
                    SafBgRunner.run({ TermuxSafOps.renameItem(context, target, n) }) { res ->
                        onStatus(res.fold(
                            onSuccess = { reload(); "Đã đổi tên thành $n" },
                            onFailure = { "Lỗi đổi tên: ${it.message}" }
                        ))
                    }
                }) { Text("Lưu", color = SafAccent) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Hủy", color = SafTextSub) }
            }
        )
    }

    // Dialog: Xác nhận xóa
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = SafCardDark,
            titleContentColor = SafTextMain,
            textContentColor = SafTextMain,
            title = { Text("Xóa mục trong Termux?") },
            text = { Text("Xóa vĩnh viễn \"${target.name}\"? Không thể hoàn tác.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    onDeleteSafBatch(listOf(target)) { reload() }
                }) { Text("Xóa", color = SafDanger) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Hủy", color = SafTextSub) }
            }
        )
    }

    // Dialog: Xác nhận xóa hàng loạt trong Termux
    if (showBatchDeleteConfirm && selectedDocIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            containerColor = SafCardDark,
            titleContentColor = SafTextMain,
            textContentColor = SafTextMain,
            title = { Text("Xóa ${selectedDocIds.size} mục trong Termux?") },
            text = { Text("Xóa vĩnh viễn ${selectedDocIds.size} tệp/thư mục đang chọn? Thao tác này không thể hoàn tác.") },
            confirmButton = {
                TextButton(onClick = {
                    showBatchDeleteConfirm = false
                    deleteSelectedSafBatch()
                }) { Text("Xóa hết", color = SafDanger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text("Hủy", color = SafTextSub) }
            }
        )
    }

    // Dialog: Chi tiết & SHA-256
    detailTarget?.let { target ->
        var hashText by remember(target.docId) { mutableStateOf(if (target.isDir) "(Thư mục)" else "Đang tính...") }
        LaunchedEffect(target.docId) {
            if (!target.isDir) {
                SafBgRunner.run({ TermuxSafOps.sha256(context, target) }) { res ->
                    hashText = res.getOrElse { "Lỗi: ${it.message}" }
                }
            }
        }
        val safFields = listOf(
            DetailCopyField("Tên", target.name),
            DetailCopyField("Loại", if (target.isDir) "Thư mục" else "Tệp"),
            DetailCopyField("Document ID", target.docId, mono = true),
            DetailCopyField("Dung lượng", if (target.isDir) "Thư mục" else "${FileOps.formatSize(target.size)} (${target.size} bytes)"),
            DetailCopyField("Sửa đổi", FileOps.formatTime(target.lastModified)),
            DetailCopyField("SHA-256", hashText, mono = true)
        )
        ItemDetailCopyDialog(
            title = "Chi tiết mục Termux",
            fields = safFields,
            containerColor = SafCardDark,
            accentColor = SafAccent,
            textMainColor = SafTextMain,
            textSubColor = SafTextSub,
            onDismiss = { detailTarget = null }
        )
    }

    // Dialog: Xem nhanh tệp chữ / script
    textPreviewTarget?.let { target ->
        var content by remember(target.docId) { mutableStateOf("Đang đọc...") }
        LaunchedEffect(target.docId) {
            SafBgRunner.run({ TermuxSafOps.readTextPreview(context, target) }) { res ->
                content = res.getOrElse { "Lỗi đọc: ${it.message}" }
            }
        }
        AlertDialog(
            onDismissRequest = { textPreviewTarget = null },
            containerColor = SafCardDark,
            titleContentColor = SafTextMain,
            textContentColor = SafTextMain,
            title = { Text(target.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp) },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(FmTheme.c.thumbBg)
                        .verticalScroll(rememberScrollState())
                        .padding(8.dp)
                ) {
                    Text(
                        text = content,
                        color = SafTextMain,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { textPreviewTarget = null }) { Text("Đóng", color = SafAccent) }
            }
        )
    }

    // Dialog: Chọn tệp từ bộ nhớ máy để nhập vào thư mục Termux hiện tại
    if (showImportPicker && treeUri != null && curNode != null) {
        var pickDir by remember { mutableStateOf(downloadDir.takeIf { it.exists() } ?: rootLocalDir) }
        var localList by remember(pickDir) { mutableStateOf<List<File>>(emptyList()) }
        LaunchedEffect(pickDir) {
            SafBgRunner.run({
                pickDir.listFiles()
                    ?.filter { showHidden || !it.name.startsWith(".") }
                    ?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
                    ?: emptyList()
            }) { localList = it }
        }
        AlertDialog(
            onDismissRequest = { showImportPicker = false },
            containerColor = SafCardDark,
            titleContentColor = SafTextMain,
            textContentColor = SafTextMain,
            title = {
                Column {
                    Text("Nhập từ bộ nhớ máy vào ~/", fontSize = 14.sp)
                    Text(
                        text = pickDir.path.removePrefix(rootLocalDir.path).ifEmpty { "/" },
                        color = SafAccent,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    if (pickDir.path != rootLocalDir.path && pickDir.parentFile != null) {
                        SafDialogBtn("↑ Lên thư mục cha", SafAccent) {
                            pickDir = pickDir.parentFile!!
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(localList, key = { it.path }) { f ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(SafTileBg)
                                    .clickable {
                                        if (f.isDirectory) {
                                            pickDir = f
                                        } else {
                                            showImportPicker = false
                                            onImportLocalItem(treeUri, curNode.docId, f) { reload() }
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (f.isDirectory) "📁 ${f.name}" else f.name,
                                    color = SafTextMain,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (f.isDirectory) {
                                    Text(
                                        text = "Chép TM",
                                        color = SafGreen,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(FmTheme.c.thumbBg)
                                            .clickable {
                                                showImportPicker = false
                                                onImportLocalItem(treeUri, curNode.docId, f) { reload() }
                                            }
                                            .padding(horizontal = 6.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showImportPicker = false }) { Text("Đóng", color = SafTextSub) }
            }
        )
    }
}

@Composable
private fun SafSmallBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(FmTheme.c.surfaceAlt)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp)
    ) {
        Text(label, color = SafTextMain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SafDialogBtn(label: String, color: Color = SafTextMain, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(SafTileBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(label, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
