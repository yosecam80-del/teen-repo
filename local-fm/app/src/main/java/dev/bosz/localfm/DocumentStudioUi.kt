package dev.bosz.localfm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Xml
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

private val DocBgDark: Color get() = FmTheme.c.bg
private val DocCardDark: Color get() = FmTheme.c.surface
private val DocTileBg: Color get() = FmTheme.c.surfaceElevated
private val DocBorder: Color get() = FmTheme.c.border
private val DocAccent: Color get() = FmTheme.c.accent
private val DocGreen: Color get() = FmTheme.c.green
private val DocAmber: Color get() = FmTheme.c.accentGold
private val DocRed: Color get() = FmTheme.c.danger
private val DocTextMain: Color get() = FmTheme.c.textMain
private val DocTextSub: Color get() = FmTheme.c.textSub

enum class DocKind(val badge: String) {
    PDF("PDF"),
    DOCX("DOCX"),
    XLSX("XLSX"),
    CSV("CSV"),
    PPTX("PPTX"),
    MARKDOWN("MD"),
    TEXT_CODE("TXT")
}

sealed class DocSource {
    abstract val displayName: String
    abstract val subtitle: String
    abstract val forceTextEditor: Boolean

    data class Local(
        val file: File,
        override val forceTextEditor: Boolean = false
    ) : DocSource() {
        override val displayName: String get() = file.name
        override val subtitle: String get() = file.path
    }

    data class Saf(
        val uri: Uri,
        val name: String,
        val size: Long,
        override val forceTextEditor: Boolean = false,
        val parentDocumentId: String? = null
    ) : DocSource() {
        override val displayName: String get() = name
        override val subtitle: String get() = "Termux ~/ • $name"
    }

    data class Deep(
        val path: String,
        val name: String,
        val size: Long,
        override val forceTextEditor: Boolean = false
    ) : DocSource() {
        override val displayName: String get() = name
        override val subtitle: String get() = path
    }
}

val LocalDocOpener = staticCompositionLocalOf<(DocSource) -> Unit> { {} }

object DocumentStudio {
    private val textExts = setOf(
        "txt", "log", "json", "jsonl", "xml", "html", "htm", "css", "scss", "less",
        "js", "mjs", "cjs", "jsx", "ts", "tsx", "kt", "kts", "java", "py", "sh", "bash", "zsh",
        "c", "cc", "cpp", "h", "hpp", "cs", "go", "rs", "php", "rb", "lua", "sql", "yaml", "yml",
        "toml", "ini", "cfg", "conf", "prop", "properties", "gradle", "env", "gitignore",
        "dockerfile", "makefile", "bat", "cmd", "ps1", "reg", "srt", "vtt", "sub", "ass",
        "svg", "rtf", "diff", "patch", "plist", "rc", "list", "info", "nfo", "tex", "bib"
    )

    private val exactTextNames = setOf(
        "makefile", "dockerfile", "license", "readme", "changelog", "hosts", "fstab",
        ".bashrc", ".profile", ".bash_profile", ".zshrc", ".gitconfig", ".gitignore", ".env", "gradlew"
    )

    fun classify(name: String): DocKind? {
        val lower = name.lowercase(Locale.ROOT).trim()
        if (lower in exactTextNames) return DocKind.TEXT_CODE
        val ext = lower.substringAfterLast('.', "")
        if (ext == lower) return null
        return when (ext) {
            "pdf" -> DocKind.PDF
            "docx" -> DocKind.DOCX
            "xlsx", "xlsm" -> DocKind.XLSX
            "csv", "tsv" -> DocKind.CSV
            "pptx" -> DocKind.PPTX
            "md", "markdown" -> DocKind.MARKDOWN
            in textExts -> DocKind.TEXT_CODE
            else -> null
        }
    }

    fun isDocument(name: String): Boolean = classify(name) != null
}

private object DocIoRunner {
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    fun <T> run(work: () -> T, onDone: (T) -> Unit) {
        pool.execute {
            val res = work()
            main.post { onDone(res) }
        }
    }
}

private data class TextLoadResult(
    val text: String,
    val truncated: Boolean,
    val totalBytes: Long
)

private data class DocxBlock(
    val text: String,
    val isHeading: Boolean = false,
    val isTableRow: Boolean = false
)

private data class SheetData(
    val name: String,
    val rows: List<List<String>>
)

private data class SlideData(
    val index: Int,
    val title: String,
    val paragraphs: List<String>
)

private object DocIo {
    private const val MAX_EDIT_BYTES = 2 * 1024 * 1024 // 2 MB
    private const val MAX_OFFICE_BYTES = 25 * 1024 * 1024 // 25 MB

    fun openInputStream(context: Context, source: DocSource): InputStream {
        return when (source) {
            is DocSource.Local -> FileInputStream(source.file)
            is DocSource.Saf -> context.contentResolver.openInputStream(source.uri)
                ?: throw IllegalStateException("Không mở được luồng đọc SAF")
            is DocSource.Deep -> {
                val pfd = DeepBridgeClient.openFd(source.path, writeMode = false).getOrThrow()
                ParcelFileDescriptor.AutoCloseInputStream(pfd)
            }
        }
    }

    fun readText(context: Context, source: DocSource): Result<TextLoadResult> = runCatching {
        openInputStream(context, source).use { inp ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            var truncated = false
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                total += n
                if (out.size() < MAX_EDIT_BYTES) {
                    val allow = (MAX_EDIT_BYTES - out.size()).coerceAtMost(n)
                    out.write(buf, 0, allow)
                    if (allow < n) truncated = true
                } else {
                    truncated = true
                    if (total > MAX_EDIT_BYTES + 256 * 1024) break
                }
            }
            val rawBytes = out.toByteArray()
            val str = rawBytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n")
            TextLoadResult(str, truncated, total)
        }
    }

    fun writeText(context: Context, source: DocSource, text: String): Result<Int> = runCatching {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        when (source) {
            is DocSource.Local -> {
                FileOutputStream(source.file, false).use { it.write(bytes) }
            }
            is DocSource.Saf -> {
                val out = context.contentResolver.openOutputStream(source.uri, "wt")
                    ?: context.contentResolver.openOutputStream(source.uri, "w")
                    ?: throw IllegalStateException("Không mở được luồng ghi SAF")
                out.use { it.write(bytes) }
            }
            is DocSource.Deep -> {
                val pfd = DeepBridgeClient.openFd(source.path, writeMode = true).getOrThrow()
                ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { it.write(bytes) }
            }
        }
        bytes.size
    }

    fun copyToTempFile(context: Context, source: DocSource, suffix: String): Result<File> = runCatching {
        val dir = File(context.cacheDir, "doc_studio").apply { mkdirs() }
        val tmp = File(dir, "doc_${System.currentTimeMillis()}$suffix")
        openInputStream(context, source).use { inp ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        }
        tmp
    }

    private fun readZipEntries(context: Context, source: DocSource, wanted: (String) -> Boolean): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        var total = 0
        openInputStream(context, source).use { inp ->
            ZipInputStream(inp).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    if (!entry.isDirectory && wanted(name)) {
                        val bos = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > MAX_OFFICE_BYTES) throw IllegalStateException("Tệp văn phòng vượt giới hạn đọc 25 MB")
                            bos.write(buf, 0, n)
                        }
                        map[name] = bos.toByteArray()
                    }
                    zis.closeEntry()
                }
            }
        }
        return map
    }

    fun parseDocx(context: Context, source: DocSource): Result<List<DocxBlock>> = runCatching {
        val entries = readZipEntries(context, source) { it == "word/document.xml" }
        val xmlBytes = entries["word/document.xml"]
            ?: throw IllegalStateException("Không tìm thấy word/document.xml trong tệp DOCX")
        val blocks = mutableListOf<DocxBlock>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        var inParagraph = false
        var inTable = false
        var isHeading = false
        val paraSb = StringBuilder()
        val rowCells = mutableListOf<String>()
        var inCell = false
        val cellSb = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(':') ?: ""
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (tag) {
                        "tbl" -> inTable = true
                        "tr" -> if (inTable) rowCells.clear()
                        "tc" -> if (inTable) { inCell = true; cellSb.clear() }
                        "p" -> {
                            inParagraph = true
                            isHeading = false
                            paraSb.clear()
                        }
                        "pStyle" -> {
                            val v = (0 until parser.attributeCount)
                                .firstOrNull { parser.getAttributeName(it).substringAfter(':') == "val" }
                                ?.let { parser.getAttributeValue(it) } ?: ""
                            if (v.startsWith("Heading", ignoreCase = true) || v.startsWith("Title", ignoreCase = true)) {
                                isHeading = true
                            }
                        }
                        "br" -> if (inCell) cellSb.append('\n') else if (inParagraph) paraSb.append('\n')
                        "tab" -> if (inCell) cellSb.append("  ") else if (inParagraph) paraSb.append("    ")
                        "t" -> {
                            val txt = parser.nextText()
                            if (inCell) cellSb.append(txt) else if (inParagraph) paraSb.append(txt)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (tag) {
                        "p" -> {
                            if (inCell) {
                                if (cellSb.isNotEmpty() && !cellSb.endsWith("\n")) cellSb.append(' ')
                            } else {
                                val line = paraSb.toString().trim()
                                if (line.isNotEmpty()) blocks.add(DocxBlock(line, isHeading = isHeading))
                            }
                            inParagraph = false
                        }
                        "tc" -> {
                            if (inCell) {
                                rowCells.add(cellSb.toString().trim())
                                inCell = false
                            }
                        }
                        "tr" -> {
                            if (inTable && rowCells.any { it.isNotEmpty() }) {
                                blocks.add(DocxBlock(rowCells.joinToString("  |  "), isTableRow = true))
                            }
                        }
                        "tbl" -> inTable = false
                    }
                }
            }
            event = parser.next()
        }
        if (blocks.isEmpty()) listOf(DocxBlock("(Tài liệu trống hoặc chỉ chứa hình ảnh)")) else blocks
    }

    private fun colRefToIndex(ref: String): Int {
        var idx = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') idx = idx * 26 + (ch - 'A' + 1)
            else if (ch in 'a'..'z') idx = idx * 26 + (ch - 'a' + 1)
            else break
        }
        return (idx - 1).coerceAtLeast(0)
    }

    fun parseXlsx(context: Context, source: DocSource): Result<List<SheetData>> = runCatching {
        val entries = readZipEntries(context, source) { name ->
            name == "xl/sharedStrings.xml" ||
                name == "xl/workbook.xml" ||
                name == "xl/_rels/workbook.xml.rels" ||
                (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
        }

        // 1. Shared strings
        val shared = mutableListOf<String>()
        entries["xl/sharedStrings.xml"]?.let { bytes ->
            val p = Xml.newPullParser()
            p.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var inSi = false
            val sb = StringBuilder()
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                val tag = p.name?.substringAfter(':') ?: ""
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        if (tag == "si") { inSi = true; sb.clear() }
                        else if (tag == "t" && inSi) sb.append(p.nextText())
                    }
                    XmlPullParser.END_TAG -> {
                        if (tag == "si" && inSi) {
                            shared.add(sb.toString())
                            inSi = false
                        }
                    }
                }
                ev = p.next()
            }
        }

        // 2. Rel map rId -> target
        val relMap = HashMap<String, String>()
        entries["xl/_rels/workbook.xml.rels"]?.let { bytes ->
            val p = Xml.newPullParser()
            p.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && (p.name?.substringAfter(':') == "Relationship")) {
                    val id = p.getAttributeValue(null, "Id") ?: ""
                    val target = p.getAttributeValue(null, "Target") ?: ""
                    if (id.isNotEmpty() && target.isNotEmpty()) {
                        val norm = if (target.startsWith("/")) target.removePrefix("/") else "xl/${target.removePrefix("xl/")}"
                        relMap[id] = norm
                    }
                }
                ev = p.next()
            }
        }

        // 3. Sheet list
        val sheetOrder = mutableListOf<Pair<String, String>>()
        entries["xl/workbook.xml"]?.let { bytes ->
            val p = Xml.newPullParser()
            p.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && (p.name?.substringAfter(':') == "sheet")) {
                    val sName = p.getAttributeValue(null, "name") ?: "Sheet"
                    var rId = ""
                    for (i in 0 until p.attributeCount) {
                        if (p.getAttributeName(i).substringAfter(':') == "id") {
                            rId = p.getAttributeValue(i) ?: ""
                            break
                        }
                    }
                    val target = relMap[rId]
                    if (target != null && entries.containsKey(target)) {
                        sheetOrder.add(sName to target)
                    }
                }
                ev = p.next()
            }
        }
        if (sheetOrder.isEmpty()) {
            entries.keys.filter { it.startsWith("xl/worksheets/sheet") }.sorted().forEachIndexed { idx, path ->
                sheetOrder.add("Sheet ${idx + 1}" to path)
            }
        }

        val result = mutableListOf<SheetData>()
        for ((sName, sPath) in sheetOrder) {
            val bytes = entries[sPath] ?: continue
            val rows = mutableListOf<List<String>>()
            val p = Xml.newPullParser()
            p.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var ev = p.eventType
            var curRow = mutableListOf<String>()
            var curColIdx = 0
            var cellType = ""
            var cellVal = StringBuilder()
            var inCell = false

            while (ev != XmlPullParser.END_DOCUMENT) {
                val tag = p.name?.substringAfter(':') ?: ""
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        when (tag) {
                            "row" -> {
                                curRow = mutableListOf()
                                curColIdx = 0
                            }
                            "c" -> {
                                inCell = true
                                cellType = p.getAttributeValue(null, "t") ?: ""
                                val ref = p.getAttributeValue(null, "r") ?: ""
                                curColIdx = if (ref.isNotEmpty()) colRefToIndex(ref) else curRow.size
                                cellVal.clear()
                            }
                            "v", "t" -> {
                                if (inCell) cellVal.append(p.nextText())
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (tag) {
                            "c" -> {
                                if (inCell) {
                                    val raw = cellVal.toString()
                                    val decoded = when (cellType) {
                                        "s" -> raw.toIntOrNull()?.let { shared.getOrNull(it) } ?: raw
                                        "b" -> if (raw == "1") "TRUE" else "FALSE"
                                        else -> raw
                                    }
                                    while (curRow.size < curColIdx && curRow.size < 64) curRow.add("")
                                    if (curRow.size < 64) curRow.add(decoded)
                                    inCell = false
                                }
                            }
                            "row" -> {
                                if (curRow.any { it.isNotEmpty() } && rows.size < 1500) {
                                    rows.add(curRow)
                                }
                            }
                        }
                    }
                }
                ev = p.next()
            }
            result.add(SheetData(sName, rows))
        }
        if (result.isEmpty()) listOf(SheetData("Sheet 1", emptyList())) else result
    }

    fun parseCsv(text: String, isTsv: Boolean): List<List<String>> {
        val sep = if (isTsv) '\t' else ','
        val rows = mutableListOf<List<String>>()
        var curRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length && rows.size < 2000) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        cell.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    cell.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    sep -> {
                        curRow.add(cell.toString())
                        cell.clear()
                    }
                    '\n' -> {
                        curRow.add(cell.toString())
                        cell.clear()
                        if (curRow.any { it.isNotEmpty() }) rows.add(curRow)
                        curRow = mutableListOf()
                    }
                    '\r' -> Unit
                    else -> cell.append(ch)
                }
            }
            i++
        }
        if (cell.isNotEmpty() || curRow.isNotEmpty()) {
            curRow.add(cell.toString())
            if (curRow.any { it.isNotEmpty() }) rows.add(curRow)
        }
        return rows
    }

    fun parsePptx(context: Context, source: DocSource): Result<List<SlideData>> = runCatching {
        val entries = readZipEntries(context, source) { name ->
            name.startsWith("ppt/slides/slide") && name.endsWith(".xml")
        }
        val sortedPaths = entries.keys.sortedBy { path ->
            Regex("slide(\\d+)\\.xml$").find(path)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 9999
        }
        val slides = mutableListOf<SlideData>()
        sortedPaths.forEachIndexed { idx, path ->
            val bytes = entries[path] ?: return@forEachIndexed
            val p = Xml.newPullParser()
            p.setInput(ByteArrayInputStream(bytes), "UTF-8")
            val paras = mutableListOf<String>()
            val sb = StringBuilder()
            var inP = false
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                val tag = p.name?.substringAfter(':') ?: ""
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        if (tag == "p") { inP = true; sb.clear() }
                        else if (tag == "t" && inP) sb.append(p.nextText())
                    }
                    XmlPullParser.END_TAG -> {
                        if (tag == "p" && inP) {
                            val line = sb.toString().trim()
                            if (line.isNotEmpty()) paras.add(line)
                            inP = false
                        }
                    }
                }
                ev = p.next()
            }
            val title = paras.firstOrNull() ?: "Trang trình chiếu ${idx + 1}"
            val body = if (paras.size > 1) paras.drop(1) else emptyList()
            slides.add(SlideData(idx + 1, title, body))
        }
        if (slides.isEmpty()) listOf(SlideData(1, "(Không có nội dung chữ trong slide)", emptyList())) else slides
    }
}

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

private val LocalBackToApp = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
fun DocumentStudioOverlay(
    source: DocSource,
    onStatus: (String) -> Unit,
    onSaved: () -> Unit,
    onClose: () -> Unit,
    onBackToApp: (() -> Unit)? = null
) {
    val kind = remember(source) {
        if (source.forceTextEditor) DocKind.TEXT_CODE
        else DocumentStudio.classify(source.displayName) ?: DocKind.TEXT_CODE
    }

    CompositionLocalProvider(LocalBackToApp provides onBackToApp) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(DocBgDark)
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        ) {
            when (kind) {
                DocKind.PDF -> PdfStudioScreen(source = source, onStatus = onStatus, onClose = onClose)
                DocKind.DOCX -> DocxStudioScreen(source = source, onStatus = onStatus, onClose = onClose)
                DocKind.XLSX -> XlsxStudioScreen(source = source, onStatus = onStatus, onClose = onClose)
                DocKind.PPTX -> PptxStudioScreen(source = source, onStatus = onStatus, onClose = onClose)
                DocKind.CSV -> CsvStudioScreen(source = source, onStatus = onStatus, onSaved = onSaved, onClose = onClose)
                DocKind.MARKDOWN, DocKind.TEXT_CODE -> TextCodeEditorScreen(
                    source = source,
                    isMarkdown = (kind == DocKind.MARKDOWN),
                    onStatus = onStatus,
                    onSaved = onSaved,
                    onClose = onClose
                )
            }
        }
    }
}

@Composable
private fun DocStudioHeader(
    title: String,
    subtitle: String,
    badge: String,
    badgeColor: Color = DocAccent,
    onClose: () -> Unit,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(DocCardDark)
            .border(0.5.dp, DocBorder)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val backToApp = LocalBackToApp.current
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(DocTileBg)
                .border(0.6.dp, DocBorder, RoundedCornerShape(6.dp))
                .clickable(onClick = onClose)
                .padding(horizontal = 9.dp, vertical = 6.dp)
        ) {
            Text("←", color = DocTextMain, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        if (backToApp != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(FmTheme.c.selectionBg)
                    .border(0.6.dp, DocAccent, RoundedCornerShape(6.dp))
                    .clickable(onClick = backToApp)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("⌂", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(badgeColor.copy(alpha = 0.2f))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(badge, color = badgeColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    text = title,
                    color = DocTextMain,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = subtitle,
                color = DocTextSub,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        trailing()
    }
}

@Composable
private fun DocToolChip(
    label: String,
    active: Boolean = false,
    accent: Color = DocAccent,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(
                when {
                    !enabled -> Color(0xFF141821)
                    active -> accent.copy(alpha = 0.22f)
                    else -> DocTileBg
                }
            )
            .border(
                0.7.dp,
                when {
                    !enabled -> Color(0xFF1E2433)
                    active -> accent
                    else -> DocBorder
                },
                RoundedCornerShape(6.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> Color(0xFF4B5563)
                active -> accent
                else -> DocTextMain
            },
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
        )
    }
}

// =========================================================================
// 1. TRINH SOAN THAO VAN BAN, MA NGUON & MARKDOWN (CO LUU TRUC TIEP 3 VUNG)
// =========================================================================
@Composable
private fun TextCodeEditorScreen(
    source: DocSource,
    isMarkdown: Boolean,
    onStatus: (String) -> Unit,
    onSaved: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember(source) { mutableStateOf(true) }
    var loadError by remember(source) { mutableStateOf<String?>(null) }
    var text by remember(source) { mutableStateOf("") }
    var originalText by remember(source) { mutableStateOf("") }
    var truncated by remember(source) { mutableStateOf(false) }
    var totalBytes by remember(source) { mutableStateOf(0L) }
    var saving by remember(source) { mutableStateOf(false) }
    var bannerMsg by remember(source) { mutableStateOf<String?>(null) }

    var previewMarkdown by remember(source) { mutableStateOf(isMarkdown) }
    var wordWrap by remember { mutableStateOf(true) }
    var showLineNumbers by remember { mutableStateOf(true) }
    var fontSizeSp by remember { mutableStateOf(13) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    val undoStack = remember(source) { mutableStateListOf<String>() }
    val redoStack = remember(source) { mutableStateListOf<String>() }
    val dirty = !loading && loadError == null && text != originalText
    val isJson = remember(source) { source.displayName.lowercase(Locale.ROOT).endsWith(".json") }

    fun pushEdit(newVal: String) {
        if (newVal == text) return
        if (undoStack.size >= 30) undoStack.removeAt(0)
        undoStack.add(text)
        redoStack.clear()
        text = newVal
    }

    fun doSave(closeAfter: Boolean = false) {
        if (truncated || saving) return
        saving = true
        val snapshot = text
        DocIoRunner.run(
            work = { DocIo.writeText(context, source, snapshot) },
            onDone = { res ->
                saving = false
                res.fold(
                    onSuccess = { nBytes ->
                        originalText = snapshot
                        totalBytes = nBytes.toLong()
                        bannerMsg = "Đã lưu (${FileOps.formatSize(totalBytes)})"
                        onStatus("Đã lưu ${source.displayName}")
                        onSaved()
                        if (closeAfter) onClose()
                    },
                    onFailure = { e ->
                        bannerMsg = "Lỗi lưu: ${e.message}"
                    }
                )
            }
        )
    }

    fun attemptClose() {
        if (dirty && !truncated) showUnsavedDialog = true else onClose()
    }

    BackHandler { attemptClose() }

    LaunchedEffect(source) {
        loading = true
        loadError = null
        DocIoRunner.run(
            work = { DocIo.readText(context, source) },
            onDone = { res ->
                loading = false
                res.fold(
                    onSuccess = { r ->
                        text = r.text
                        originalText = r.text
                        truncated = r.truncated
                        totalBytes = r.totalBytes
                        if (r.truncated) {
                            bannerMsg = "Tệp lớn hơn 2 MB — đang mở chỉ đọc phần đầu để bảo toàn dữ liệu."
                        }
                    },
                    onFailure = { e -> loadError = e.message ?: "Không đọc được tệp" }
                )
            }
        )
    }

    val lineCount = remember(text) { if (text.isEmpty()) 1 else text.count { it == '\n' } + 1 }
    val matchCount = remember(text, searchQuery) {
        if (searchQuery.isEmpty()) 0
        else {
            var count = 0
            var idx = 0
            while (true) {
                val found = text.indexOf(searchQuery, idx, ignoreCase = true)
                if (found < 0) break
                count++
                idx = found + searchQuery.length.coerceAtLeast(1)
            }
            count
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DocStudioHeader(
            title = (if (dirty) "* " else "") + source.displayName,
            subtitle = "${lineCount} dòng • ${text.length} ký tự • ${FileOps.formatSize(totalBytes)}",
            badge = if (isMarkdown) "MD" else source.displayName.substringAfterLast('.', "TXT").uppercase(Locale.ROOT).take(5),
            badgeColor = if (dirty) DocAmber else DocAccent,
            onClose = { attemptClose() }
        ) {
            if (!truncated && loadError == null && !loading) {
                DocToolChip(
                    label = if (saving) "Đang lưu..." else "Lưu",
                    active = dirty,
                    accent = DocGreen,
                    enabled = dirty && !saving
                ) { doSave(false) }
            }
        }

        // Thanh cong cu nhanh
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DocCardDark)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isMarkdown) {
                DocToolChip(
                    label = if (previewMarkdown) "Chế độ: Xem đẹp" else "Chế độ: Sửa mã",
                    active = previewMarkdown,
                    accent = DocAccent
                ) { previewMarkdown = !previewMarkdown }
            }
            DocToolChip("↶", enabled = undoStack.isNotEmpty() && !previewMarkdown) {
                if (undoStack.isNotEmpty()) {
                    redoStack.add(text)
                    text = undoStack.removeAt(undoStack.lastIndex)
                }
            }
            DocToolChip("↷", enabled = redoStack.isNotEmpty() && !previewMarkdown) {
                if (redoStack.isNotEmpty()) {
                    undoStack.add(text)
                    text = redoStack.removeAt(redoStack.lastIndex)
                }
            }
            DocToolChip("Tìm/Thay", active = showSearchBar) { showSearchBar = !showSearchBar }
            DocToolChip(if (wordWrap) "Bọc dòng: Bật" else "Bọc dòng: Tắt", active = wordWrap) { wordWrap = !wordWrap }
            DocToolChip("Số dòng", active = showLineNumbers) { showLineNumbers = !showLineNumbers }
            DocToolChip("A-") { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(10) }
            DocToolChip("A+") { fontSizeSp = (fontSizeSp + 1).coerceAtMost(22) }
            if (isJson && !truncated) {
                DocToolChip("Đẹp JSON", accent = DocAmber) {
                    val trimmed = text.trim()
                    val formatted = runCatching {
                        when {
                            trimmed.startsWith("{") -> JSONObject(trimmed).toString(2)
                            trimmed.startsWith("[") -> JSONArray(trimmed).toString(2)
                            else -> null
                        }
                    }.getOrNull()
                    if (formatted != null) {
                        pushEdit(formatted)
                        bannerMsg = "Đã căn lề đẹp JSON"
                    } else {
                        bannerMsg = "JSON không hợp lệ để định dạng"
                    }
                }
            }
            DocToolChip("Chép hết") {
                copyTextToClipboard(context, source.displayName, text)
                bannerMsg = "Đã chép toàn bộ nội dung vào khay nhớ"
            }
        }

        // Thanh tim kiem & thay the
        if (showSearchBar) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FmTheme.c.surface)
                    .border(0.5.dp, DocBorder)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Tìm chuỗi...", fontSize = 12.sp, color = DocTextSub) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        textStyle = TextStyle(color = DocTextMain, fontSize = 12.sp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = DocAccent,
                            unfocusedBorderColor = DocBorder
                        )
                    )
                    Text(
                        text = "$matchCount khớp",
                        color = if (matchCount > 0) DocGreen else DocTextSub,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (!truncated && !previewMarkdown) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = replaceQuery,
                            onValueChange = { replaceQuery = it },
                            placeholder = { Text("Thay bằng...", fontSize = 12.sp, color = DocTextSub) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            textStyle = TextStyle(color = DocTextMain, fontSize = 12.sp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = DocAmber,
                                unfocusedBorderColor = DocBorder
                            )
                        )
                        DocToolChip("Thay 1", accent = DocAmber, enabled = matchCount > 0) {
                            val idx = text.indexOf(searchQuery, ignoreCase = true)
                            if (idx >= 0) {
                                pushEdit(text.replaceRange(idx, idx + searchQuery.length, replaceQuery))
                                bannerMsg = "Đã thay 1 vị trí"
                            }
                        }
                        DocToolChip("Thay hết", accent = DocGreen, enabled = matchCount > 0) {
                            val replaced = text.replace(searchQuery, replaceQuery, ignoreCase = true)
                            pushEdit(replaced)
                            bannerMsg = "Đã thay tất cả $matchCount vị trí"
                        }
                    }
                }
            }
        }

        bannerMsg?.let { msg ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF152236))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(msg, color = DocAccent, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Text("✕", color = DocTextSub, fontSize = 11.sp, modifier = Modifier.clickable { bannerMsg = null }.padding(4.dp))
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang mở tài liệu...", color = DocTextSub, fontSize = 13.sp)
                }
                loadError != null -> Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text("Lỗi: $loadError", color = DocRed, fontSize = 13.sp)
                }
                previewMarkdown -> {
                    val mdRows = remember(text) {
                        var insideCode = false
                        text.split('\n').map { rawLine ->
                            val trimmed = rawLine.trimEnd()
                            if (trimmed.trimStart().startsWith("```")) {
                                insideCode = !insideCode
                                Triple(rawLine, true, true) // (raw, isFence, isCode)
                            } else {
                                Triple(rawLine, false, insideCode)
                            }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        itemsIndexed(mdRows) { _, (rawLine, isFence, inCodeBlock) ->
                            val line = rawLine.trimEnd()
                            if (isFence) {
                                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(DocBorder))
                            } else if (inCodeBlock) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFF111827))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = rawLine,
                                        color = Color(0xFF93C5FD),
                                        fontSize = (fontSizeSp - 1).coerceAtLeast(10).sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            } else {
                                when {
                                    line.startsWith("# ") -> Text(
                                        line.removePrefix("# "),
                                        color = DocAccent,
                                        fontSize = (fontSizeSp + 6).sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    line.startsWith("## ") -> Text(
                                        line.removePrefix("## "),
                                        color = Color(0xFF7DD3FC),
                                        fontSize = (fontSizeSp + 4).sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    line.startsWith("### ") -> Text(
                                        line.removePrefix("### "),
                                        color = DocGreen,
                                        fontSize = (fontSizeSp + 2).sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    line.startsWith("- ") || line.startsWith("* ") -> Text(
                                        "•  " + line.drop(2),
                                        color = DocTextMain,
                                        fontSize = fontSizeSp.sp
                                    )
                                    line.startsWith("> ") -> Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Color(0xFF131926))
                                            .border(0.5.dp, DocAccent.copy(alpha = 0.4f))
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(line.removePrefix("> "), color = Color(0xFFCBD5E1), fontSize = fontSizeSp.sp)
                                    }
                                    line == "---" || line == "***" -> Box(
                                        modifier = Modifier.fillMaxWidth().height(1.dp).background(DocBorder)
                                    )
                                    else -> Text(line, color = DocTextMain, fontSize = fontSizeSp.sp)
                                }
                            }
                        }
                    }
                }
                else -> {
                    val vScroll = rememberScrollState()
                    val hScroll = rememberScrollState()
                    val lineHeightSp = (fontSizeSp + 6).sp
                    val lineNumsText = remember(lineCount) {
                        val cap = lineCount.coerceAtMost(20000)
                        buildString {
                            for (i in 1..cap) {
                                append(i)
                                if (i < cap) append('\n')
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(vScroll)
                            .padding(top = 8.dp, bottom = 140.dp)
                    ) {
                        if (showLineNumbers && wordWrap.not()) {
                            Text(
                                text = lineNumsText,
                                color = Color(0xFF64748B),
                                fontSize = fontSizeSp.sp,
                                lineHeight = lineHeightSp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .background(Color(0xFF0D1119))
                                    .padding(horizontal = 8.dp)
                            )
                        } else if (showLineNumbers && wordWrap) {
                            Text(
                                text = lineNumsText,
                                color = Color(0xFF475569),
                                fontSize = (fontSizeSp - 1).coerceAtLeast(9).sp,
                                lineHeight = lineHeightSp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .background(Color(0xFF0D1119))
                                    .padding(horizontal = 6.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .then(if (!wordWrap) Modifier.horizontalScroll(hScroll) else Modifier)
                                .padding(horizontal = 10.dp)
                        ) {
                            BasicTextField(
                                value = text,
                                onValueChange = { if (!truncated) pushEdit(it) },
                                readOnly = truncated,
                                textStyle = TextStyle(
                                    color = DocTextMain,
                                    fontSize = fontSizeSp.sp,
                                    lineHeight = lineHeightSp,
                                    fontFamily = FontFamily.Monospace
                                ),
                                cursorBrush = SolidColor(DocAccent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 420.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showUnsavedDialog) {
        AlertDialog(
            onDismissRequest = { showUnsavedDialog = false },
            containerColor = DocCardDark,
            title = { Text("Chưa lưu thay đổi", color = DocTextMain, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = { Text("Bạn đã sửa ${source.displayName}. Muốn lưu lại trước khi thoát không?", color = DocTextSub, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = { showUnsavedDialog = false; doSave(closeAfter = true) }) {
                    Text("Lưu & Đóng", color = DocGreen, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showUnsavedDialog = false; onClose() }) {
                        Text("Bỏ thay đổi", color = DocRed)
                    }
                    TextButton(onClick = { showUnsavedDialog = false }) {
                        Text("Ở lại", color = DocTextSub)
                    }
                }
            }
        )
    }
}

// =========================================================================
// 2. TRINH XEM PDF GOC (PdfRenderer ANDROID — PHONG TO / LAT TRANG / NHAY TRANG)
// =========================================================================
@Composable
private fun PdfStudioScreen(
    source: DocSource,
    onStatus: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember(source) { mutableStateOf(true) }
    var errorMsg by remember(source) { mutableStateOf<String?>(null) }
    var pageCount by remember(source) { mutableStateOf(0) }
    var pageIndex by remember(source) { mutableStateOf(0) }
    var pageBitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var scale by remember(source) { mutableStateOf(1f) }
    var offsetX by remember(source) { mutableStateOf(0f) }
    var offsetY by remember(source) { mutableStateOf(0f) }
    var showJumpDialog by remember { mutableStateOf(false) }

    val holder = remember(source) {
        object {
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            var tempFile: File? = null
        }
    }

    BackHandler { onClose() }

    fun renderPage(idx: Int) {
        val r = holder.renderer ?: return
        val safeIdx = idx.coerceIn(0, (r.pageCount - 1).coerceAtLeast(0))
        DocIoRunner.run(
            work = {
                synchronized(holder) {
                    val rr = holder.renderer ?: return@synchronized null
                    rr.openPage(safeIdx).use { page ->
                        val targetW = 1440
                        val ratio = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                        val targetH = (targetW * ratio).toInt().coerceIn(320, 3200)
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            },
            onDone = { bmp ->
                if (bmp != null) {
                    pageBitmap = bmp
                    pageIndex = safeIdx
                    scale = 1f
                    offsetX = 0f
                    offsetY = 0f
                }
            }
        )
    }

    DisposableEffect(source) {
        loading = true
        errorMsg = null
        DocIoRunner.run(
            work = {
                runCatching {
                    val pfd = when (source) {
                        is DocSource.Local -> ParcelFileDescriptor.open(source.file, ParcelFileDescriptor.MODE_READ_ONLY)
                        else -> {
                            val tmp = DocIo.copyToTempFile(context, source, ".pdf").getOrThrow()
                            holder.tempFile = tmp
                            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                        }
                    }
                    val renderer = PdfRenderer(pfd)
                    synchronized(holder) {
                        holder.pfd = pfd
                        holder.renderer = renderer
                    }
                    renderer.pageCount
                }
            },
            onDone = { res ->
                loading = false
                res.fold(
                    onSuccess = { cnt ->
                        pageCount = cnt
                        if (cnt > 0) renderPage(0) else errorMsg = "Tệp PDF không có trang nào"
                    },
                    onFailure = { e ->
                        errorMsg = e.message ?: "Không mở được PDF (có thể bị khóa mật khẩu hoặc hỏng)"
                    }
                )
            }
        )
        onDispose {
            synchronized(holder) {
                runCatching { holder.renderer?.close() }
                runCatching { holder.pfd?.close() }
                holder.renderer = null
                holder.pfd = null
                holder.tempFile?.delete()
                holder.tempFile = null
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DocStudioHeader(
            title = source.displayName,
            subtitle = if (pageCount > 0) "Trang ${pageIndex + 1} / $pageCount • Chụm 2 ngón để phóng to" else source.subtitle,
            badge = "PDF",
            badgeColor = DocRed,
            onClose = onClose
        ) {
            if (scale > 1.05f) {
                DocToolChip("1x", active = true) { scale = 1f; offsetX = 0f; offsetY = 0f }
            }
            if (pageCount > 1) {
                DocToolChip("Tới trang") { showJumpDialog = true }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF06080C))
                .pointerInput(pageIndex) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = nextScale
                        if (nextScale <= 1.02f) {
                            offsetX = 0f
                            offsetY = 0f
                        } else {
                            val maxX = size.width * (nextScale - 1f) * 0.55f
                            val maxY = size.height * (nextScale - 1f) * 0.55f
                            offsetX = (offsetX + pan.x).coerceIn(-maxX, maxX)
                            offsetY = (offsetY + pan.y).coerceIn(-maxY, maxY)
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            when {
                loading -> Text("Đang dựng trang PDF...", color = DocTextSub, fontSize = 13.sp)
                errorMsg != null -> Text("Lỗi PDF: $errorMsg", color = DocRed, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                pageBitmap != null -> {
                    Image(
                        bitmap = pageBitmap!!.asImageBitmap(),
                        contentDescription = "Trang ${pageIndex + 1}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp)
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offsetX,
                                translationY = offsetY
                            )
                    )
                }
            }
        }

        if (pageCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DocCardDark)
                    .border(0.5.dp, DocBorder)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                DocToolChip("◀ Trang trước", enabled = pageIndex > 0) { renderPage(pageIndex - 1) }
                Text(
                    text = "${pageIndex + 1} / $pageCount  (${(scale * 100).toInt()}%)",
                    color = DocTextMain,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { if (pageCount > 1) showJumpDialog = true }
                )
                DocToolChip("Trang sau ▶", enabled = pageIndex < pageCount - 1) { renderPage(pageIndex + 1) }
            }
        }
    }

    if (showJumpDialog) {
        var input by remember { mutableStateOf("${pageIndex + 1}") }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            containerColor = DocCardDark,
            title = { Text("Nhảy tới trang (1..$pageCount)", color = DocTextMain, fontSize = 14.sp) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter(Char::isDigit) },
                    singleLine = true,
                    textStyle = TextStyle(color = DocTextMain, fontSize = 14.sp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val p = (input.toIntOrNull() ?: 1).coerceIn(1, pageCount) - 1
                    showJumpDialog = false
                    renderPage(p)
                }) { Text("Đi tới", color = DocAccent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) { Text("Hủy", color = DocTextSub) }
            }
        )
    }
}

// =========================================================================
// 3. TRINH DOC WORD (.docx) OFFLINE
// =========================================================================
@Composable
private fun DocxStudioScreen(
    source: DocSource,
    onStatus: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember(source) { mutableStateOf(true) }
    var errorMsg by remember(source) { mutableStateOf<String?>(null) }
    var blocks by remember(source) { mutableStateOf<List<DocxBlock>>(emptyList()) }
    var fontSizeSp by remember { mutableStateOf(14) }
    var query by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }

    BackHandler { onClose() }

    LaunchedEffect(source) {
        loading = true
        errorMsg = null
        DocIoRunner.run(
            work = { DocIo.parseDocx(context, source) },
            onDone = { res ->
                loading = false
                res.fold(
                    onSuccess = { blocks = it },
                    onFailure = { errorMsg = it.message ?: "Không đọc được DOCX" }
                )
            }
        )
    }

    val filtered = remember(blocks, query) {
        if (query.isBlank()) blocks
        else blocks.filter { it.text.contains(query, ignoreCase = true) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DocStudioHeader(
            title = source.displayName,
            subtitle = "${blocks.size} đoạn văn bản • Đọc ngoại tuyến",
            badge = "DOCX",
            badgeColor = Color(0xFF60A5FA),
            onClose = onClose
        ) {
            DocToolChip("Tìm", active = showSearch) { showSearch = !showSearch }
            DocToolChip("A-") { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(11) }
            DocToolChip("A+") { fontSizeSp = (fontSizeSp + 1).coerceAtMost(22) }
            DocToolChip("Chép") {
                copyTextToClipboard(context, source.displayName, blocks.joinToString("\n\n") { it.text })
                onStatus("Đã chép toàn bộ chữ DOCX")
            }
        }
        if (showSearch) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Lọc đoạn có chứa từ khóa...", color = DocTextSub, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                textStyle = TextStyle(color = DocTextMain, fontSize = 12.sp)
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang giải nén tài liệu Word...", color = DocTextSub, fontSize = 13.sp)
                }
                errorMsg != null -> Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text("Lỗi DOCX: $errorMsg", color = DocRed, fontSize = 13.sp)
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filtered) { b ->
                        when {
                            b.isHeading -> Text(
                                text = b.text,
                                color = DocAccent,
                                fontSize = (fontSizeSp + 3).sp,
                                fontWeight = FontWeight.Bold
                            )
                            b.isTableRow -> Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(DocTileBg)
                                    .border(0.6.dp, DocBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(b.text, color = Color(0xFFE2E8F0), fontSize = (fontSizeSp - 1).sp, fontFamily = FontFamily.Monospace)
                            }
                            else -> Text(b.text, color = DocTextMain, fontSize = fontSizeSp.sp, lineHeight = (fontSizeSp + 7).sp)
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// 4. TRINH XEM BANG TINH (.xlsx & .csv/.tsv — NHIEU SHEET, CUON 2 CHIEU)
// =========================================================================
@Composable
private fun XlsxStudioScreen(
    source: DocSource,
    onStatus: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember(source) { mutableStateOf(true) }
    var errorMsg by remember(source) { mutableStateOf<String?>(null) }
    var sheets by remember(source) { mutableStateOf<List<SheetData>>(emptyList()) }
    var activeIdx by remember(source) { mutableStateOf(0) }
    var filterQuery by remember { mutableStateOf("") }

    BackHandler { onClose() }

    LaunchedEffect(source) {
        loading = true
        errorMsg = null
        DocIoRunner.run(
            work = { DocIo.parseXlsx(context, source) },
            onDone = { res ->
                loading = false
                res.fold(
                    onSuccess = { sheets = it; activeIdx = 0 },
                    onFailure = { errorMsg = it.message ?: "Không đọc được XLSX" }
                )
            }
        )
    }

    val currentSheet = sheets.getOrNull(activeIdx)
    val rows = remember(currentSheet, filterQuery) {
        val all = currentSheet?.rows ?: emptyList()
        if (filterQuery.isBlank()) all
        else all.filter { row -> row.any { it.contains(filterQuery, ignoreCase = true) } }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DocStudioHeader(
            title = source.displayName,
            subtitle = "${sheets.size} trang tính • ${rows.size} hàng",
            badge = "XLSX",
            badgeColor = DocGreen,
            onClose = onClose
        )
        if (sheets.size > 1) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().background(DocCardDark).padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(sheets) { idx, sh ->
                    DocToolChip(sh.name, active = idx == activeIdx, accent = DocGreen) { activeIdx = idx }
                }
            }
        }
        OutlinedTextField(
            value = filterQuery,
            onValueChange = { filterQuery = it },
            placeholder = { Text("Lọc nhanh hàng theo nội dung ô...", color = DocTextSub, fontSize = 12.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            textStyle = TextStyle(color = DocTextMain, fontSize = 12.sp)
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang giải nén bảng tính...", color = DocTextSub, fontSize = 13.sp)
                }
                errorMsg != null -> Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text("Lỗi XLSX: $errorMsg", color = DocRed, fontSize = 13.sp)
                }
                else -> SpreadsheetGridView(rows = rows)
            }
        }
    }
}

@Composable
private fun CsvStudioScreen(
    source: DocSource,
    onStatus: (String) -> Unit,
    onSaved: () -> Unit,
    onClose: () -> Unit
) {
    var editRawMode by remember(source) { mutableStateOf(false) }
    if (editRawMode) {
        TextCodeEditorScreen(
            source = source,
            isMarkdown = false,
            onStatus = onStatus,
            onSaved = onSaved,
            onClose = { editRawMode = false }
        )
        return
    }
    val context = LocalContext.current
    var loading by remember(source) { mutableStateOf(true) }
    var errorMsg by remember(source) { mutableStateOf<String?>(null) }
    var rows by remember(source) { mutableStateOf<List<List<String>>>(emptyList()) }
    var filterQuery by remember { mutableStateOf("") }

    BackHandler { onClose() }

    LaunchedEffect(source, editRawMode) {
        loading = true
        errorMsg = null
        val isTsv = source.displayName.lowercase(Locale.ROOT).endsWith(".tsv")
        DocIoRunner.run(
            work = { DocIo.readText(context, source).map { DocIo.parseCsv(it.text, isTsv) } },
            onDone = { res ->
                loading = false
                res.fold(
                    onSuccess = { rows = it },
                    onFailure = { errorMsg = it.message ?: "Không đọc được CSV" }
                )
            }
        )
    }

    val filtered = remember(rows, filterQuery) {
        if (filterQuery.isBlank()) rows
        else rows.filter { r -> r.any { it.contains(filterQuery, ignoreCase = true) } }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DocStudioHeader(
            title = source.displayName,
            subtitle = "${rows.size} hàng • Dạng bảng kẻ ô",
            badge = "CSV",
            badgeColor = DocGreen,
            onClose = onClose
        ) {
            DocToolChip("Sửa thô", active = true, accent = DocAmber) { editRawMode = true }
        }
        OutlinedTextField(
            value = filterQuery,
            onValueChange = { filterQuery = it },
            placeholder = { Text("Lọc nhanh hàng...", color = DocTextSub, fontSize = 12.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            textStyle = TextStyle(color = DocTextMain, fontSize = 12.sp)
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang đọc bảng CSV...", color = DocTextSub, fontSize = 13.sp)
                }
                errorMsg != null -> Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text("Lỗi CSV: $errorMsg", color = DocRed, fontSize = 13.sp)
                }
                else -> SpreadsheetGridView(rows = filtered)
            }
        }
    }
}

@Composable
private fun SpreadsheetGridView(rows: List<List<String>>) {
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Không có dữ liệu bảng.", color = DocTextSub, fontSize = 13.sp)
        }
        return
    }
    val colCount = remember(rows) { rows.maxOfOrNull { it.size }?.coerceIn(1, 40) ?: 1 }
    val hScroll = rememberScrollState()

    fun colName(c: Int): String {
        var n = c + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.insert(0, ('A' + rem))
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    Column(modifier = Modifier.fillMaxSize().horizontalScroll(hScroll)) {
        // Hang tieu de cot A, B, C...
        Row(modifier = Modifier.background(Color(0xFF141B29))) {
            Box(
                modifier = Modifier.width(42.dp).border(0.5.dp, DocBorder).padding(6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("#", color = DocTextSub, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            for (c in 0 until colCount) {
                Box(
                    modifier = Modifier.width(128.dp).border(0.5.dp, DocBorder).padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(colName(c), color = DocAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        LazyColumn(modifier = Modifier.weight(1f)) {
            itemsIndexed(rows) { rIdx, row ->
                val bg = if (rIdx == 0) Color(0xFF162032) else if (rIdx % 2 == 0) DocBgDark else Color(0xFF0E121B)
                Row(modifier = Modifier.background(bg)) {
                    Box(
                        modifier = Modifier.width(42.dp).border(0.4.dp, DocBorder).padding(horizontal = 4.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${rIdx + 1}", color = DocTextSub, fontSize = 10.sp)
                    }
                    for (c in 0 until colCount) {
                        val cell = row.getOrNull(c) ?: ""
                        Box(
                            modifier = Modifier.width(128.dp).border(0.4.dp, DocBorder).padding(horizontal = 6.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = cell,
                                color = if (rIdx == 0) DocTextMain else Color(0xFFE2E8F0),
                                fontSize = 11.sp,
                                fontWeight = if (rIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// 5. TRINH XEM TRINH CHIEU (.pptx) OFFLINE
// =========================================================================
@Composable
private fun PptxStudioScreen(
    source: DocSource,
    onStatus: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember(source) { mutableStateOf(true) }
    var errorMsg by remember(source) { mutableStateOf<String?>(null) }
    var slides by remember(source) { mutableStateOf<List<SlideData>>(emptyList()) }
    var fontSizeSp by remember { mutableStateOf(13) }

    BackHandler { onClose() }

    LaunchedEffect(source) {
        loading = true
        errorMsg = null
        DocIoRunner.run(
            work = { DocIo.parsePptx(context, source) },
            onDone = { res ->
                loading = false
                res.fold(
                    onSuccess = { slides = it },
                    onFailure = { errorMsg = it.message ?: "Không đọc được PPTX" }
                )
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DocStudioHeader(
            title = source.displayName,
            subtitle = "${slides.size} trang trình chiếu • Đọc offline",
            badge = "PPTX",
            badgeColor = DocAmber,
            onClose = onClose
        ) {
            DocToolChip("A-") { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(11) }
            DocToolChip("A+") { fontSizeSp = (fontSizeSp + 1).coerceAtMost(21) }
            DocToolChip("Chép") {
                val all = slides.joinToString("\n\n---\n\n") { s ->
                    "Slide ${s.index}: ${s.title}\n" + s.paragraphs.joinToString("\n")
                }
                copyTextToClipboard(context, source.displayName, all)
                onStatus("Đã chép toàn bộ nội dung PPTX")
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang đọc các slide...", color = DocTextSub, fontSize = 13.sp)
                }
                errorMsg != null -> Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text("Lỗi PPTX: $errorMsg", color = DocRed, fontSize = 13.sp)
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(slides) { sl ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(DocCardDark)
                                .border(0.8.dp, DocBorder, RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(DocAmber.copy(alpha = 0.2f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("SLIDE ${sl.index}", color = DocAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                                Text(sl.title, color = DocTextMain, fontSize = (fontSizeSp + 2).sp, fontWeight = FontWeight.Bold)
                            }
                            sl.paragraphs.forEach { p ->
                                Text("• $p", color = Color(0xFFE2E8F0), fontSize = fontSizeSp.sp, lineHeight = (fontSizeSp + 6).sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
