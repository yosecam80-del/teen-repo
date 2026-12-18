package dev.bosz.localfm

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val ArcBg: Color get() = FmTheme.c.bg
private val ArcCard: Color get() = FmTheme.c.surfaceElevated
private val ArcBorder: Color get() = FmTheme.c.border
private val ArcAccent: Color get() = FmTheme.c.accent
private val ArcGreen: Color get() = FmTheme.c.green
private val ArcAmber: Color get() = FmTheme.c.accentGold
private val ArcDanger: Color get() = FmTheme.c.danger
private val ArcText: Color get() = FmTheme.c.textMain
private val ArcSub: Color get() = FmTheme.c.textSub

@Composable
fun CompressDialog(
    sources: List<File>,
    defaultDestDir: File,
    onDismiss: () -> Unit,
    onStart: (outputFile: File, format: ArchiveFormat, level: Int, password: String?) -> Unit
) {
    val defaultBase = remember(sources) {
        if (sources.size == 1) sources[0].name.substringBeforeLast('.', sources[0].name)
        else "goi_nen_${sources.size}_muc"
    }
    var fileName by remember { mutableStateOf(defaultBase) }
    var destDir by remember(defaultDestDir.path) { mutableStateOf(defaultDestDir) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf(ArchiveFormat.ZIP) }
    var level by remember { mutableStateOf(6) }
    var password by remember { mutableStateOf("") }

    if (showFolderPicker) {
        FolderPickerDialog(
            initialDir = destDir,
            title = "Chọn thư mục lưu tệp nén",
            onDismiss = { showFolderPicker = false },
            onPick = { picked ->
                destDir = picked
                showFolderPicker = false
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ArcCard,
        titleContentColor = ArcText,
        textContentColor = ArcText,
        title = { Text("📦 Nén ${sources.size} mục", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(ArcBg)
                        .border(0.8.dp, ArcBorder, RoundedCornerShape(7.dp))
                        .clickable { showFolderPicker = true }
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Thư mục lưu:", color = ArcSub, fontSize = 10.sp)
                        Text(destDir.path, color = ArcAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("📁 Chọn", color = ArcGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                }
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("Tên gói nén (không cần đuôi)", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Định dạng:", color = ArcSub, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ArchiveFormat.values().forEach { fmt ->
                        val active = (format == fmt)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) FmTheme.c.selectionBg else ArcBg)
                                .border(0.8.dp, if (active) ArcAccent else ArcBorder, RoundedCornerShape(7.dp))
                                .clickable { format = fmt }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text(".${fmt.ext}", color = if (active) ArcAccent else ArcSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Text(format.label, color = ArcSub, fontSize = 10.5.sp)

                if (format == ArchiveFormat.ZIP) {
                    Text("Mức nén:", color = ArcSub, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0 to "Không nén", 1 to "Nhanh", 6 to "Cân bằng", 9 to "Tối đa").forEach { (lv, lbl) ->
                            val active = (level == lv)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (active) Color(0xFF064E3B) else ArcBg)
                                    .border(0.8.dp, if (active) ArcGreen else ArcBorder, RoundedCornerShape(7.dp))
                                    .clickable { level = lv }
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Text(lbl, color = if (active) ArcGreen else ArcSub, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Mật khẩu AES-256 (để trống = không khóa)", fontSize = 11.sp) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val clean = fileName.trim().ifEmpty { defaultBase }
                    val finalName = if (clean.lowercase(Locale.ROOT).endsWith(".${format.ext}")) clean else "$clean.${format.ext}"
                    onStart(File(destDir, finalName), format, level, password.takeIf { it.isNotEmpty() && format.supportsPassword })
                }
            ) {
                Text("Bắt đầu nén", color = ArcGreen, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy", color = ArcSub) }
        }
    )
}

@Composable
fun ExtractDialog(
    archiveFile: File,
    selectedEntries: Set<String>? = null,
    onDismiss: () -> Unit,
    onStart: (destDir: File, password: String?, conflictMode: ArchiveConflictMode) -> Unit
) {
    val parentDir = archiveFile.parentFile ?: File("/storage/emulated/0")
    val subFolderName = remember(archiveFile.path) { ArchiveEngine.stripArchiveExt(archiveFile.name) }
    var useSubFolder by remember { mutableStateOf(true) }
    var baseDir by remember(archiveFile.path) { mutableStateOf(parentDir) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var conflictMode by remember { mutableStateOf(ArchiveConflictMode.AUTO_RENAME) }
    val needPwdHint = remember(archiveFile.path) { ArchiveEngine.isEncryptedZip(archiveFile) || ArchiveEngine.isSevenZ(archiveFile.name) }
    val finalDestDir = if (useSubFolder) File(baseDir, subFolderName) else baseDir

    if (showFolderPicker) {
        FolderPickerDialog(
            initialDir = baseDir,
            title = "Chọn thư mục đích giải nén",
            onDismiss = { showFolderPicker = false },
            onPick = { picked ->
                baseDir = picked
                showFolderPicker = false
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ArcCard,
        titleContentColor = ArcText,
        textContentColor = ArcText,
        title = {
            val tag = if (selectedEntries.isNullOrEmpty()) "📂 Giải nén toàn bộ" else "📂 Giải nén ${selectedEntries.size} mục"
            Text("$tag • ${archiveFile.name}", fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (useSubFolder) FmTheme.c.selectionBg else ArcBg)
                            .border(0.8.dp, if (useSubFolder) ArcAccent else ArcBorder, RoundedCornerShape(7.dp))
                            .clickable { useSubFolder = true }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text("Tạo thư mục riêng", color = if (useSubFolder) ArcAccent else ArcSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (!useSubFolder) FmTheme.c.selectionBg else ArcBg)
                            .border(0.8.dp, if (!useSubFolder) ArcAccent else ArcBorder, RoundedCornerShape(7.dp))
                            .clickable { useSubFolder = false }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text("Bung thẳng vào đích", color = if (!useSubFolder) ArcAccent else ArcSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(ArcBg)
                        .border(0.8.dp, ArcAccent.copy(alpha = 0.7f), RoundedCornerShape(7.dp))
                        .clickable { showFolderPicker = true }
                        .padding(horizontal = 9.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Đường dẫn bung ra:", color = ArcSub, fontSize = 10.sp)
                        Text(finalDestDir.path, color = ArcAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Box(
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF064E3B))
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text("📁 Chọn nơi", color = ArcGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text("Khi trùng tệp:", color = ArcSub, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ArchiveConflictMode.values().forEach { cm ->
                        val active = (conflictMode == cm)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) Color(0xFF064E3B) else ArcBg)
                                .border(0.8.dp, if (active) ArcGreen else ArcBorder, RoundedCornerShape(7.dp))
                                .clickable { conflictMode = cm }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(cm.label, color = if (active) ArcGreen else ArcSub, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (needPwdHint) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Mật khẩu giải nén (nếu có khóa)", fontSize = 11.sp) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onStart(finalDestDir, password.takeIf { it.isNotEmpty() }, conflictMode)
                }
            ) {
                Text("Giải nén", color = ArcAccent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy", color = ArcSub) }
        }
    )
}

@Composable
fun ArchiveProgressDialog(
    progress: ArchiveProgress,
    onCancel: () -> Unit
) {
    val pct = (progress.fraction * 100f).toInt().coerceIn(0, 100)
    AlertDialog(
        onDismissRequest = {},
        containerColor = ArcCard,
        titleContentColor = ArcText,
        textContentColor = ArcText,
        title = { Text(progress.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(progress.currentName, color = ArcSub, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                    color = ArcAccent,
                    trackColor = ArcBg
                )
                val info = buildString {
                    append("$pct%")
                    if (progress.totalFiles > 0) append(" • ${progress.doneFiles}/${progress.totalFiles} tệp")
                    if (progress.bytesTotal > 0L) append(" • ${FileOps.formatSize(progress.bytesDone)}/${FileOps.formatSize(progress.bytesTotal)}")
                }
                Text(info, color = ArcGreen, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) { Text("Hủy", color = ArcDanger, fontWeight = FontWeight.Bold) }
        }
    )
}

@Composable
fun ArchiveBrowserOverlay(
    archiveFile: File,
    onClose: () -> Unit,
    onRequestExtract: (archiveFile: File, selectedEntries: Set<String>?) -> Unit
) {
    var entries by remember(archiveFile.path) { mutableStateOf<List<ArchiveEntryInfo>>(emptyList()) }
    var loading by remember(archiveFile.path) { mutableStateOf(true) }
    var errText by remember(archiveFile.path) { mutableStateOf<String?>(null) }
    var curPrefix by remember(archiveFile.path) { mutableStateOf("") }
    var selected by remember(archiveFile.path) { mutableStateOf<Set<String>>(emptySet()) }
    var pwdInput by remember(archiveFile.path) { mutableStateOf("") }
    var reloadTick by remember(archiveFile.path) { mutableStateOf(0) }

    LaunchedEffect(archiveFile.path, reloadTick) {
        loading = true
        errText = null
        val res = withContext(Dispatchers.IO) { ArchiveEngine.listEntries(archiveFile, pwdInput.takeIf { it.isNotEmpty() }) }
        res.onSuccess { entries = it }.onFailure { errText = it.message ?: "Không đọc được tệp lưu trữ" }
        loading = false
    }

    // Tinh danh sach muc o tang thu muc hien tai (curPrefix)
    val visibleRows = remember(entries, curPrefix) {
        val dirs = LinkedHashMap<String, ArchiveEntryInfo>()
        val files = ArrayList<ArchiveEntryInfo>()
        val pfx = if (curPrefix.isEmpty()) "" else "$curPrefix/"
        for (en in entries) {
            if (!en.entryPath.startsWith(pfx)) continue
            val rem = en.entryPath.removePrefix(pfx)
            if (rem.isEmpty()) continue
            val slash = rem.indexOf('/')
            if (slash >= 0) {
                val subName = rem.substring(0, slash)
                val fullDir = if (curPrefix.isEmpty()) subName else "$curPrefix/$subName"
                if (fullDir !in dirs) {
                    dirs[fullDir] = ArchiveEntryInfo(fullDir, subName, true, 0L, 0L, en.lastModified, en.encrypted)
                }
            } else if (en.isDir) {
                if (en.entryPath !in dirs) dirs[en.entryPath] = en
            } else {
                files.add(en)
            }
        }
        dirs.values.sortedBy { it.name.lowercase(Locale.ROOT) } + files.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    val totalRaw = remember(entries) { entries.sumOf { if (it.isDir) 0L else it.size } }
    val totalComp = remember(entries) { entries.sumOf { if (it.isDir) 0L else it.compressedSize } }
    val ratioStr = if (totalRaw > 0L && totalComp > 0L) {
        val pct = (100.0 - (totalComp * 100.0 / totalRaw)).toInt().coerceIn(0, 99)
        " • nén gọn ~$pct%"
    } else ""

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ArcBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("📦 ${archiveFile.name}", color = ArcText, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${entries.count { !it.isDir }} tệp • ${FileOps.formatSize(totalRaw)}$ratioStr",
                    color = ArcSub,
                    fontSize = 11.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFF7F1D1D))
                    .clickable { onClose() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("Đóng", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (curPrefix.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(ArcCard)
                        .border(0.8.dp, ArcBorder, RoundedCornerShape(7.dp))
                        .clickable {
                            curPrefix = if (curPrefix.contains('/')) curPrefix.substringBeforeLast('/') else ""
                        }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text("⬆ Lên 1 cấp", color = ArcAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFF064E3B))
                    .border(0.8.dp, ArcGreen, RoundedCornerShape(7.dp))
                    .clickable { onRequestExtract(archiveFile, null) }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text("📂 Giải nén hết", color = ArcGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            if (selected.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(FmTheme.c.selectionBg)
                        .border(0.8.dp, ArcAccent, RoundedCornerShape(7.dp))
                        .clickable { onRequestExtract(archiveFile, selected) }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text("📂 Bung ${selected.size} mục chọn", color = ArcAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(ArcCard)
                        .clickable { selected = emptySet() }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text("Bỏ chọn", color = ArcSub, fontSize = 11.sp)
                }
            }
        }

        Text("Đang xem: /${curPrefix}", color = ArcAmber, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

        if (loading) {
            Text("Đang đọc danh sách tệp trong gói nén...", color = ArcSub, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
        } else if (errText != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(8.dp)) {
                Text("Lỗi: $errText", color = ArcDanger, fontSize = 12.sp)
                OutlinedTextField(
                    value = pwdInput,
                    onValueChange = { pwdInput = it },
                    label = { Text("Nhập mật khẩu nếu tệp bị khóa", fontSize = 11.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(FmTheme.c.selectionBg)
                        .clickable { reloadTick++ }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text("Mở lại với mật khẩu", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                items(visibleRows, key = { it.entryPath }) { en ->
                    val isSel = en.entryPath in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (isSel) FmTheme.c.selectionBg else ArcCard)
                            .border(0.7.dp, if (isSel) ArcAccent else ArcBorder, RoundedCornerShape(7.dp))
                            .clickable {
                                if (en.isDir) {
                                    curPrefix = en.entryPath
                                } else {
                                    selected = if (isSel) selected - en.entryPath else selected + en.entryPath
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(if (isSel) ArcAccent else ArcBg)
                                .clickable {
                                    selected = if (isSel) selected - en.entryPath else selected + en.entryPath
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(if (isSel) "✓" else "○", color = if (isSel) Color.Black else ArcSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(if (en.isDir) "📁" else if (en.encrypted) "🔒" else "📄", fontSize = 14.sp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(en.name, color = ArcText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val sub = if (en.isDir) "Thư mục bên trong gói nén" else buildString {
                                append(FileOps.formatSize(en.size))
                                if (en.compressedSize > 0L && en.size > 0L) {
                                    append(" → ${FileOps.formatSize(en.compressedSize)}")
                                }
                                if (en.encrypted) append(" • Có mật khẩu")
                            }
                            Text(sub, color = ArcSub, fontSize = 10.5.sp)
                        }
                        if (!en.isDir) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF064E3B))
                                    .clickable { onRequestExtract(archiveFile, setOf(en.entryPath)) }
                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                Text("Bung lẻ", color = ArcGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FolderPickerDialog(
    initialDir: File,
    title: String = "Chọn thư mục",
    onDismiss: () -> Unit,
    onPick: (File) -> Unit
) {
    val root = remember { File("/storage/emulated/0") }
    var curDir by remember(initialDir.path) {
        mutableStateOf(if (initialDir.isDirectory && initialDir.canRead()) initialDir else root)
    }
    var showNewFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var reloadTick by remember { mutableStateOf(0) }

    val subDirs = remember(curDir.path, reloadTick) {
        curDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase(Locale.ROOT) }
            ?: emptyList()
    }

    if (showNewFolder) {
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            containerColor = ArcCard,
            titleContentColor = ArcText,
            textContentColor = ArcText,
            title = { Text("Tạo thư mục mới", fontSize = 14.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Tên thư mục", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val nm = newFolderName.trim()
                        if (nm.isNotEmpty() && !nm.contains('/')) {
                            val nf = File(curDir, nm)
                            if (nf.mkdirs() || nf.isDirectory) {
                                curDir = nf
                                reloadTick++
                            }
                        }
                        newFolderName = ""
                        showNewFolder = false
                    }
                ) { Text("Tạo & Mở", color = ArcGreen, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolder = false }) { Text("Hủy", color = ArcSub) }
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ArcCard,
        titleContentColor = ArcText,
        textContentColor = ArcText,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("📁 $title", fontSize = 14.5.sp, fontWeight = FontWeight.Bold)
                Text(curDir.path, color = ArcAmber, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                // Nhay nhanh cac thu muc hay dung
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    listOf(
                        "Bộ nhớ chính" to root,
                        "Tải xuống" to File(root, "Download"),
                        "DCIM" to File(root, "DCIM"),
                        "Tài liệu" to File(root, "Documents"),
                        "Gốc" to initialDir
                    ).forEach { (lbl, dir) ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (curDir.path == dir.path) FmTheme.c.selectionBg else ArcBg)
                                .border(0.7.dp, if (curDir.path == dir.path) ArcAccent else ArcBorder, RoundedCornerShape(6.dp))
                                .clickable {
                                    if (dir.isDirectory && dir.canRead()) curDir = dir
                                }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        ) {
                            Text(lbl, color = if (curDir.path == dir.path) ArcAccent else ArcSub, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Nut len 1 cap + tao thu muc moi
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val parent = curDir.parentFile
                    if (parent != null && curDir.path != root.path && parent.canRead()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ArcBg)
                                .border(0.7.dp, ArcBorder, RoundedCornerShape(6.dp))
                                .clickable { curDir = parent }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text("⬆ Lên 1 cấp", color = ArcAccent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF064E3B))
                            .border(0.7.dp, ArcGreen, RoundedCornerShape(6.dp))
                            .clickable { showNewFolder = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("+ Thư mục mới", color = ArcGreen, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Danh sach thu muc con
                if (subDirs.isEmpty()) {
                    Text("(Không có thư mục con)", color = ArcSub, fontSize = 11.sp, modifier = Modifier.padding(vertical = 12.dp))
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(230.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(subDirs, key = { it.path }) { dir ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ArcBg)
                                    .border(0.6.dp, ArcBorder, RoundedCornerShape(6.dp))
                                    .clickable { curDir = dir }
                                    .padding(horizontal = 9.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Text("📁", fontSize = 13.sp)
                                Text(dir.name, color = ArcText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(curDir) }) {
                Text("✓ Chọn thư mục này", color = ArcGreen, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy", color = ArcSub) }
        }
    )
}
