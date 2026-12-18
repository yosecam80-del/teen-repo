package dev.bosz.localfm

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class BackupSummaryInfo(
    val hasManifest: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val lastModified: Long
)

data class BackupOpResult(
    val ok: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val message: String
)

object LocalDataBackup {
    private const val MANIFEST_NAME = "manifest.sha256"
    private val ALLOWED_DB = Regex("^databases/localfm_[A-Za-z0-9._-]+\\.db$")
    private val ALLOWED_PREFS = setOf(
        "shared_prefs/localfm_ai_hub_v1.xml",
        "shared_prefs/localfm_ui_prefs.xml",
        WhitelistStore.PREFS_REL_PATH
    )
    private const val ALLOWED_INDEX = "files/search_index_v1.bin"
    private val MANIFEST_LINE = Regex("^([0-9a-fA-F]{64})  (.+)$")

    private fun isAllowedRelPath(rel: String): Boolean {
        if (rel.contains("..") || rel.startsWith("/") || rel.contains('\\')) return false
        return ALLOWED_DB.matches(rel) || rel == ALLOWED_INDEX || rel in ALLOWED_PREFS
    }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        val digest = md.digest()
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    private fun atomicCopy(src: File, dst: File) {
        val parent = dst.parentFile ?: throw IOException("Thiếu thư mục đích cho ${dst.name}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Không tạo được thư mục ${parent.path}")
        }
        val tmp = File(parent, "${dst.name}.lfm_tmp")
        val buf = ByteArray(256 * 1024)
        try {
            FileInputStream(src).use { fis ->
                FileOutputStream(tmp).use { fos ->
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                    }
                    fos.flush()
                    fos.fd.sync()
                }
            }
            if (dst.exists() && !dst.delete()) {
                throw IOException("Không thay được tệp đích ${dst.name}")
            }
            if (!tmp.renameTo(dst)) {
                throw IOException("Không đổi tên tạm sang ${dst.name}")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun atomicWriteText(dst: File, content: String) {
        val parent = dst.parentFile ?: throw IOException("Thiếu thư mục đích cho ${dst.name}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Không tạo được thư mục ${parent.path}")
        }
        val tmp = File(parent, "${dst.name}.lfm_tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (dst.exists() && !dst.delete()) {
                throw IOException("Không thay được ${dst.name}")
            }
            if (!tmp.renameTo(dst)) {
                throw IOException("Không đổi tên tạm sang ${dst.name}")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    fun inspectBackup(backupDir: File): BackupSummaryInfo {
        val man = File(backupDir, MANIFEST_NAME)
        if (!man.isFile) return BackupSummaryInfo(false, 0, 0L, 0L)
        var cnt = 0
        var total = 0L
        try {
            for (raw in man.readLines(Charsets.UTF_8)) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                val m = MANIFEST_LINE.matchEntire(line) ?: continue
                val rel = m.groupValues[2]
                if (!isAllowedRelPath(rel)) continue
                val f = File(backupDir, rel)
                if (f.isFile) {
                    cnt++
                    total += f.length()
                }
            }
        } catch (_: Exception) {
            return BackupSummaryInfo(false, 0, 0L, 0L)
        }
        return BackupSummaryInfo(cnt > 0, cnt, total, man.lastModified())
    }

    fun exportToDir(context: Context, backupDir: File): BackupOpResult {
        if (ContentIndexer.isIndexing()) {
            return BackupOpResult(false, 0, 0L, "Đang lập chỉ mục FTS — hãy đợi hoàn tất rồi sao lưu.")
        }
        val appCtx = context.applicationContext
        val dataDir = File(appCtx.applicationInfo.dataDir)
        val dbDir = appCtx.getDatabasePath("localfm_content_fts_v1.db").parentFile ?: File(dataDir, "databases")
        val prefsDir = File(dataDir, "shared_prefs")

        return try {
            ContentFtsDb.checkpointForBackup()
            MediaOcrDb.checkpointForBackup()
            SemanticVecDb.checkpointForBackup()
            AudioAsrDb.checkpointForBackup()

            val items = ArrayList<Pair<String, File>>()
            dbDir.listFiles()?.filter { it.isFile && it.name.startsWith("localfm_") && it.name.endsWith(".db") }
                ?.sortedBy { it.name }
                ?.forEach { f ->
                    val rel = "databases/${f.name}"
                    if (isAllowedRelPath(rel)) items.add(rel to f)
                }

            val ramSnap = File(appCtx.filesDir, "search_index_v1.bin")
            if (ramSnap.isFile) items.add(ALLOWED_INDEX to ramSnap)

            for (prefRel in ALLOWED_PREFS.sorted()) {
                val pf = File(prefsDir, prefRel.removePrefix("shared_prefs/"))
                if (pf.isFile) items.add(prefRel to pf)
            }

            if (items.isEmpty()) {
                return BackupOpResult(false, 0, 0L, "Chưa có tệp DB nào để sao lưu.")
            }

            val manifestLines = ArrayList<String>(items.size)
            var totalBytes = 0L
            for ((rel, srcFile) in items) {
                val dstFile = File(backupDir, rel)
                atomicCopy(srcFile, dstFile)
                val digest = sha256Of(dstFile)
                manifestLines.add("$digest  $rel")
                totalBytes += dstFile.length()
            }
            atomicWriteText(File(backupDir, MANIFEST_NAME), manifestLines.joinToString("\n") + "\n")
            BackupOpResult(
                ok = true,
                fileCount = items.size,
                totalBytes = totalBytes,
                message = "Đã sao lưu ${items.size} tệp (${FileOps.formatSize(totalBytes)}) kèm SHA-256."
            )
        } catch (e: Exception) {
            android.util.Log.w("LocalFM", "LocalDataBackup.exportToDir failed", e)
            BackupOpResult(false, 0, 0L, "Lỗi sao lưu: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun importFromDir(context: Context, backupDir: File): BackupOpResult {
        if (ContentIndexer.isIndexing()) {
            return BackupOpResult(false, 0, 0L, "Đang lập chỉ mục FTS — hãy dừng trước khi khôi phục.")
        }
        val manFile = File(backupDir, MANIFEST_NAME)
        if (!manFile.isFile) {
            return BackupOpResult(false, 0, 0L, "Không thấy $MANIFEST_NAME trong ${backupDir.path}.")
        }
        val appCtx = context.applicationContext
        val dataDir = File(appCtx.applicationInfo.dataDir)
        val dbDir = appCtx.getDatabasePath("localfm_content_fts_v1.db").parentFile ?: File(dataDir, "databases")
        val prefsDir = File(dataDir, "shared_prefs")

        return try {
            val entries = ArrayList<Pair<String, File>>()
            var dbCount = 0
            for (raw in manFile.readLines(Charsets.UTF_8)) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                val m = MANIFEST_LINE.matchEntire(line)
                    ?: return BackupOpResult(false, 0, 0L, "Dòng manifest không hợp lệ: $line")
                val expectedSha = m.groupValues[1].lowercase(Locale.US)
                val rel = m.groupValues[2]
                if (!isAllowedRelPath(rel)) {
                    return BackupOpResult(false, 0, 0L, "Từ chối đường dẫn ngoài phạm vi: $rel")
                }
                val srcFile = File(backupDir, rel)
                if (!srcFile.isFile) {
                    return BackupOpResult(false, 0, 0L, "Thiếu tệp sao lưu: $rel")
                }
                val actualSha = sha256Of(srcFile)
                if (actualSha != expectedSha) {
                    return BackupOpResult(false, 0, 0L, "Sai SHA-256 ở $rel — hủy khôi phục để bảo toàn DB hiện tại.")
                }
                if (rel.startsWith("databases/")) dbCount++
                entries.add(rel to srcFile)
            }
            if (dbCount == 0) {
                return BackupOpResult(false, 0, 0L, "Bản sao lưu không chứa tệp DB nào.")
            }

            ContentFtsDb.closeAndReset()
            MediaOcrDb.closeAndReset()
            SemanticVecDb.closeAndReset()
            AudioAsrDb.closeAndReset()

            var totalBytes = 0L
            for ((rel, srcFile) in entries) {
                val dstFile = when {
                    rel.startsWith("databases/") -> {
                        val name = rel.removePrefix("databases/")
                        val target = File(dbDir, name)
                        for (suf in listOf("-wal", "-shm", "-journal")) {
                            File(dbDir, "$name$suf").delete()
                        }
                        target
                    }
                    rel == ALLOWED_INDEX -> File(appCtx.filesDir, "search_index_v1.bin")
                    rel.startsWith("shared_prefs/") -> File(prefsDir, rel.removePrefix("shared_prefs/"))
                    else -> continue
                }
                atomicCopy(srcFile, dstFile)
                totalBytes += dstFile.length()
            }
            BackupOpResult(
                ok = true,
                fileCount = entries.size,
                totalBytes = totalBytes,
                message = "Đã khôi phục ${entries.size} tệp (${FileOps.formatSize(totalBytes)}). Đang đóng app để nạp lại DB..."
            )
        } catch (e: Exception) {
            android.util.Log.w("LocalFM", "LocalDataBackup.importFromDir failed", e)
            BackupOpResult(false, 0, 0L, "Lỗi khôi phục: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

@Composable
fun LocalDataBackupDialog(
    backupDir: File,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var info by remember(backupDir.path) { mutableStateOf(LocalDataBackup.inspectBackup(backupDir)) }
    var busy by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusIsErr by remember { mutableStateOf(false) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val bgColor = Color(0xFF111827)
    val mainText = Color(0xFFF3F4F6)
    val subText = Color(0xFF9CA3AF)
    val okColor = Color(0xFF34D399)
    val errColor = Color(0xFFF87171)

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = bgColor,
        title = {
            Text(
                text = "💾 Sao lưu & Khôi phục DB",
                color = mainText,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Thư mục: ${backupDir.path}",
                    color = subText,
                    fontSize = 11.sp
                )
                if (info.hasManifest) {
                    Text(
                        text = "Bản sao lưu sẵn có: ${info.fileCount} tệp • ${FileOps.formatSize(info.totalBytes)} • ${FileOps.formatTime(info.lastModified)}",
                        color = okColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Text(
                        text = "Chưa có bản sao lưu hợp lệ (manifest.sha256) trong thư mục này.",
                        color = FmTheme.c.accentGold,
                        fontSize = 12.sp
                    )
                }
                Text(
                    text = "Bao gồm: DB FTS, OCR, Vector AI (SigLIP2), Audio ASR, RAM Index và cài đặt giao diện/AI. Luôn kiểm SHA-256 trước khi khôi phục.",
                    color = subText,
                    fontSize = 11.5.sp
                )
                if (confirmRestore && !busy) {
                    Text(
                        text = "Xác nhận ghi đè DB hiện tại bằng bản sao lưu? Sau khi hoàn tất, app sẽ tự đóng — mở lại Local FM để nạp sạch dữ liệu.",
                        color = FmTheme.c.accentGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                val curStatus = statusMsg
                if (curStatus != null) {
                    Text(
                        text = curStatus,
                        color = if (statusIsErr) errColor else okColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = !busy,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        onClick = {
                            confirmRestore = false
                            busy = true
                            statusIsErr = false
                            statusMsg = "Đang sao lưu và tính SHA-256..."
                            Thread({
                                val res = LocalDataBackup.exportToDir(context, backupDir)
                                val updated = LocalDataBackup.inspectBackup(backupDir)
                                mainHandler.post {
                                    busy = false
                                    info = updated
                                    statusIsErr = !res.ok
                                    statusMsg = res.message
                                }
                            }, "lfm-data-export").start()
                        }
                    ) {
                        Text("Sao lưu", fontSize = 12.5.sp)
                    }
                    Button(
                        enabled = !busy && info.hasManifest,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        onClick = {
                            if (!confirmRestore) {
                                confirmRestore = true
                                return@Button
                            }
                            confirmRestore = false
                            busy = true
                            statusIsErr = false
                            statusMsg = "Đang kiểm SHA-256 & khôi phục..."
                            Thread({
                                val res = LocalDataBackup.importFromDir(context, backupDir)
                                mainHandler.post {
                                    busy = false
                                    statusIsErr = !res.ok
                                    statusMsg = res.message
                                    if (res.ok) {
                                        mainHandler.postDelayed({
                                            (context as? Activity)?.finishAffinity()
                                            Process.killProcess(Process.myPid())
                                        }, 700L)
                                    }
                                }
                            }, "lfm-data-import").start()
                        }
                    ) {
                        Text(if (confirmRestore) "Xác nhận nạp" else "Khôi phục", fontSize = 12.5.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                onClick = onDismiss
            ) {
                Text("Đóng", color = mainText)
            }
        }
    )
}
