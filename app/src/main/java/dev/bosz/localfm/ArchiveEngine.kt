package dev.bosz.localfm

import android.os.Handler
import android.os.Looper
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class ArchiveFormat(val ext: String, val label: String, val supportsPassword: Boolean) {
    ZIP("zip", "ZIP (Chuẩn phổ biến, hỗ trợ mật khẩu AES-256)", true),
    TAR_GZ("tar.gz", "TAR.GZ (Nén gọn kiểu Linux/Termux)", false),
    TAR("tar", "TAR (Đóng gói không nén, siêu nhanh)", false)
}

enum class ArchiveConflictMode(val label: String) {
    AUTO_RENAME("Tự đổi tên"),
    OVERWRITE("Ghi đè"),
    SKIP("Bỏ qua")
}

data class ArchiveEntryInfo(
    val entryPath: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val compressedSize: Long,
    val lastModified: Long,
    val encrypted: Boolean
)

data class ArchiveProgress(
    val title: String,
    val currentName: String,
    val doneFiles: Int,
    val totalFiles: Int,
    val bytesDone: Long,
    val bytesTotal: Long
) {
    val fraction: Float
        get() = when {
            bytesTotal > 0L -> (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f)
            totalFiles > 0 -> (doneFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

data class ArchiveResult(
    val ok: Boolean,
    val message: String,
    val outputFile: File? = null,
    val extractedCount: Int = 0,
    val skippedCount: Int = 0,
    val cancelled: Boolean = false
)

class ArchiveTaskHandle {
    private val cancelFlag = AtomicBoolean(false)
    fun cancel() { cancelFlag.set(true) }
    fun isCancelled(): Boolean = cancelFlag.get()
}

/**
 * Bo nen & giai nen Goi Tran:
 * - ZIP (mat khau AES-256 bang zip4j), 7Z (LZMA2), TAR, TAR.GZ / TGZ, TAR.XZ / TXZ, GZ.
 * - Khoa cung chong lo hong vuot rao thu muc (Zip Slip) & chan symlink doc trong TAR.
 */
object ArchiveEngine {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun isArchiveFile(name: String): Boolean {
        val low = name.lowercase(Locale.ROOT)
        return low.endsWith(".zip") || low.endsWith(".apk") || low.endsWith(".jar") ||
            low.endsWith(".7z") || low.endsWith(".tar") ||
            low.endsWith(".tar.gz") || low.endsWith(".tgz") ||
            low.endsWith(".tar.xz") || low.endsWith(".txz") ||
            low.endsWith(".gz")
    }

    fun isZipLike(name: String): Boolean {
        val low = name.lowercase(Locale.ROOT)
        return low.endsWith(".zip") || low.endsWith(".apk") || low.endsWith(".jar")
    }

    fun isSevenZ(name: String): Boolean = name.lowercase(Locale.ROOT).endsWith(".7z")

    fun isTarGz(name: String): Boolean {
        val low = name.lowercase(Locale.ROOT)
        return low.endsWith(".tar.gz") || low.endsWith(".tgz")
    }

    fun isTarXz(name: String): Boolean {
        val low = name.lowercase(Locale.ROOT)
        return low.endsWith(".tar.xz") || low.endsWith(".txz")
    }

    fun isPlainTar(name: String): Boolean = name.lowercase(Locale.ROOT).endsWith(".tar")

    fun isPlainGz(name: String): Boolean {
        val low = name.lowercase(Locale.ROOT)
        return low.endsWith(".gz") && !low.endsWith(".tar.gz")
    }

    fun stripArchiveExt(name: String): String {
        val low = name.lowercase(Locale.ROOT)
        return when {
            low.endsWith(".tar.gz") -> name.dropLast(7)
            low.endsWith(".tar.xz") -> name.dropLast(7)
            low.endsWith(".tgz") -> name.dropLast(4)
            low.endsWith(".txz") -> name.dropLast(4)
            else -> name.substringBeforeLast('.', name)
        }.ifBlank { "extracted" }
    }

    /**
     * Khoa bao mat chong Zip Slip: kiem tra duong dan chuan hoa phai nam gon ben trong destDir.
     */
    fun resolveSafeTarget(destDir: File, entryPath: String): File {
        val clean = entryPath.replace('\\', '/').trimStart('/')
        if (clean.isEmpty() || clean.contains('\u0000')) {
            throw SecurityException("Đường dẫn mục nén không hợp lệ: $entryPath")
        }
        val destCanon = destDir.canonicalPath.trimEnd(File.separatorChar)
        val outFile = File(destDir, clean)
        val outCanon = outFile.canonicalPath
        if (outCanon != destCanon && !outCanon.startsWith(destCanon + File.separatorChar)) {
            throw SecurityException("Chặn vượt rào thư mục (Zip Slip): $entryPath")
        }
        return outFile
    }

    private fun resolveConflictFile(target: File, mode: ArchiveConflictMode): File? {
        if (!target.exists()) return target
        return when (mode) {
            ArchiveConflictMode.OVERWRITE -> target
            ArchiveConflictMode.SKIP -> null
            ArchiveConflictMode.AUTO_RENAME -> {
                val parent = target.parentFile ?: return target
                val base = if (target.isDirectory) target.name else target.name.substringBeforeLast('.', target.name)
                val ext = if (!target.isDirectory && target.name.contains('.')) "." + target.name.substringAfterLast('.') else ""
                var idx = 1
                while (idx < 9999) {
                    val cand = File(parent, "${base}_($idx)$ext")
                    if (!cand.exists()) return cand
                    idx++
                }
                File(parent, "${base}_${System.currentTimeMillis()}$ext")
            }
        }
    }

    fun isEncryptedZip(file: File): Boolean = runCatching {
        if (!isZipLike(file.name)) return false
        ZipFile(file).isEncrypted
    }.getOrDefault(false)

    /**
     * Doc cay tep ben trong goi nen (khong can giai nen ra o cung).
     */
    fun listEntries(archiveFile: File, password: String? = null): Result<List<ArchiveEntryInfo>> = runCatching {
        if (!archiveFile.isFile || !archiveFile.canRead()) error("Không đọc được tệp lưu trữ")
        val out = ArrayList<ArchiveEntryInfo>(128)
        when {
            isZipLike(archiveFile.name) -> {
                val zf = if (!password.isNullOrEmpty()) ZipFile(archiveFile, password.toCharArray()) else ZipFile(archiveFile)
                zf.use { z ->
                    for (fh in z.fileHeaders) {
                        val ep = fh.fileName.replace('\\', '/').trimEnd('/')
                        if (ep.isEmpty()) continue
                        out.add(
                            ArchiveEntryInfo(
                                entryPath = ep,
                                name = ep.substringAfterLast('/'),
                                isDir = fh.isDirectory,
                                size = fh.uncompressedSize.coerceAtLeast(0L),
                                compressedSize = fh.compressedSize.coerceAtLeast(0L),
                                lastModified = fh.lastModifiedTimeEpoch,
                                encrypted = fh.isEncrypted
                            )
                        )
                    }
                }
            }
            isSevenZ(archiveFile.name) -> {
                val builder = SevenZFile.builder().setFile(archiveFile)
                if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
                builder.get().use { sz ->
                    for (en in sz.entries) {
                        val ep = (en.name ?: "").replace('\\', '/').trimEnd('/')
                        if (ep.isEmpty()) continue
                        out.add(
                            ArchiveEntryInfo(
                                entryPath = ep,
                                name = ep.substringAfterLast('/'),
                                isDir = en.isDirectory,
                                size = en.size.coerceAtLeast(0L),
                                compressedSize = 0L,
                                lastModified = runCatching { en.lastModifiedDate.time }.getOrDefault(0L),
                                encrypted = false
                            )
                        )
                    }
                }
            }
            isPlainTar(archiveFile.name) || isTarGz(archiveFile.name) || isTarXz(archiveFile.name) -> {
                openTarStream(archiveFile).use { tis ->
                    var en = tis.nextEntry
                    while (en != null) {
                        val ep = en.name.replace('\\', '/').trimEnd('/')
                        if (ep.isNotEmpty() && !en.isSymbolicLink && !en.isLink) {
                            out.add(
                                ArchiveEntryInfo(
                                    entryPath = ep,
                                    name = ep.substringAfterLast('/'),
                                    isDir = en.isDirectory,
                                    size = en.size.coerceAtLeast(0L),
                                    compressedSize = 0L,
                                    lastModified = en.modTime.time,
                                    encrypted = false
                                )
                            )
                        }
                        en = tis.nextEntry
                    }
                }
            }
            isPlainGz(archiveFile.name) -> {
                val innerName = stripArchiveExt(archiveFile.name)
                out.add(
                    ArchiveEntryInfo(
                        entryPath = innerName,
                        name = innerName,
                        isDir = false,
                        size = archiveFile.length(),
                        compressedSize = archiveFile.length(),
                        lastModified = archiveFile.lastModified(),
                        encrypted = false
                    )
                )
            }
            else -> error("Định dạng nén chưa hỗ trợ: ${archiveFile.name}")
        }
        out.sortWith(compareByDescending<ArchiveEntryInfo> { it.isDir }.thenBy { it.entryPath.lowercase(Locale.ROOT) })
        out
    }

    private fun openTarStream(file: File): TarArchiveInputStream {
        val fis = BufferedInputStream(FileInputStream(file), 65536)
        val raw: InputStream = when {
            isTarGz(file.name) -> GzipCompressorInputStream(fis)
            isTarXz(file.name) -> XZCompressorInputStream(fis)
            else -> fis
        }
        return TarArchiveInputStream(raw)
    }

    private fun copyStreamWithCancel(
        input: InputStream,
        dest: File,
        handle: ArchiveTaskHandle,
        onBytes: (Long) -> Unit
    ) {
        dest.parentFile?.mkdirs()
        val buf = ByteArray(65536)
        FileOutputStream(dest).use { fos ->
            var n = input.read(buf)
            while (n >= 0) {
                if (handle.isCancelled()) {
                    runCatching { fos.close() }
                    runCatching { dest.delete() }
                    return
                }
                if (n > 0) {
                    fos.write(buf, 0, n)
                    onBytes(n.toLong())
                }
                n = input.read(buf)
            }
        }
    }

    /**
     * Giai nen toan bo hoac giai nen loc theo danh sach selectedEntries (null = giai nen het).
     */
    fun extractBlocking(
        archiveFile: File,
        destDir: File,
        password: String? = null,
        conflictMode: ArchiveConflictMode = ArchiveConflictMode.AUTO_RENAME,
        selectedEntries: Set<String>? = null,
        handle: ArchiveTaskHandle = ArchiveTaskHandle(),
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ): ArchiveResult {
        if (!archiveFile.isFile) return ArchiveResult(false, "Tệp nén không tồn tại")
        if (!destDir.exists() && !destDir.mkdirs()) return ArchiveResult(false, "Không tạo được thư mục đích: ${destDir.path}")

        fun matchesSelection(ep: String): Boolean {
            if (selectedEntries == null || selectedEntries.isEmpty()) return true
            if (ep in selectedEntries) return true
            return selectedEntries.any { sel -> ep.startsWith("$sel/") }
        }

        var extracted = 0
        var skipped = 0
        var bytesDone = 0L
        var lastEmit = 0L
        fun emit(curName: String, doneF: Int, totF: Int, totB: Long, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (force || now - lastEmit >= 120L) {
                lastEmit = now
                onProgress?.invoke(ArchiveProgress("Đang giải nén ${archiveFile.name}", curName, doneF, totF, bytesDone, totB))
            }
        }

        return try {
            when {
                isZipLike(archiveFile.name) -> {
                    val zf = if (!password.isNullOrEmpty()) ZipFile(archiveFile, password.toCharArray()) else ZipFile(archiveFile)
                    zf.use { z ->
                        val headers = z.fileHeaders.filter { fh ->
                            val ep = fh.fileName.replace('\\', '/').trimEnd('/')
                            ep.isNotEmpty() && matchesSelection(ep)
                        }
                        val totFiles = headers.size
                        val totBytes = headers.sumOf { it.uncompressedSize.coerceAtLeast(0L) }
                        for ((idx, fh) in headers.withIndex()) {
                            if (handle.isCancelled()) return ArchiveResult(false, "Đã hủy giải nén", destDir, extracted, skipped, cancelled = true)
                            val ep = fh.fileName.replace('\\', '/').trimEnd('/')
                            val safeOut = resolveSafeTarget(destDir, ep)
                            if (fh.isDirectory) {
                                safeOut.mkdirs()
                                continue
                            }
                            val finalTarget = resolveConflictFile(safeOut, conflictMode)
                            if (finalTarget == null) {
                                skipped++
                                emit(fh.fileName, idx + 1, totFiles, totBytes)
                                continue
                            }
                            emit(fh.fileName.substringAfterLast('/'), idx, totFiles, totBytes)
                            z.getInputStream(fh).use { zis ->
                                copyStreamWithCancel(zis, finalTarget, handle) { delta ->
                                    bytesDone += delta
                                    emit(finalTarget.name, idx, totFiles, totBytes)
                                }
                            }
                            if (handle.isCancelled()) return ArchiveResult(false, "Đã hủy giải nén", destDir, extracted, skipped, cancelled = true)
                            extracted++
                        }
                        emit("Hoàn tất", totFiles, totFiles, totBytes, force = true)
                    }
                }
                isSevenZ(archiveFile.name) -> {
                    val builder = SevenZFile.builder().setFile(archiveFile)
                    if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
                    builder.get().use { sz ->
                        val all = sz.entries.toList()
                        val totFiles = all.size
                        val totBytes = all.sumOf { it.size.coerceAtLeast(0L) }
                        var idx = 0
                        var en = sz.nextEntry
                        while (en != null) {
                            if (handle.isCancelled()) return ArchiveResult(false, "Đã hủy giải nén 7z", destDir, extracted, skipped, cancelled = true)
                            idx++
                            val ep = (en.name ?: "").replace('\\', '/').trimEnd('/')
                            if (ep.isNotEmpty() && matchesSelection(ep)) {
                                val safeOut = resolveSafeTarget(destDir, ep)
                                if (en.isDirectory) {
                                    safeOut.mkdirs()
                                } else {
                                    val finalTarget = resolveConflictFile(safeOut, conflictMode)
                                    if (finalTarget == null) {
                                        skipped++
                                    } else {
                                        emit(finalTarget.name, idx, totFiles, totBytes)
                                        finalTarget.parentFile?.mkdirs()
                                        val buf = ByteArray(65536)
                                        FileOutputStream(finalTarget).use { fos ->
                                            var n = sz.read(buf)
                                            while (n >= 0) {
                                                if (handle.isCancelled()) {
                                                    runCatching { fos.close() }
                                                    runCatching { finalTarget.delete() }
                                                    return ArchiveResult(false, "Đã hủy giải nén 7z", destDir, extracted, skipped, cancelled = true)
                                                }
                                                if (n > 0) {
                                                    fos.write(buf, 0, n)
                                                    bytesDone += n
                                                    emit(finalTarget.name, idx, totFiles, totBytes)
                                                }
                                                n = sz.read(buf)
                                            }
                                        }
                                        extracted++
                                    }
                                }
                            }
                            en = sz.nextEntry
                        }
                        emit("Hoàn tất", totFiles, totFiles, totBytes, force = true)
                    }
                }
                isPlainTar(archiveFile.name) || isTarGz(archiveFile.name) || isTarXz(archiveFile.name) -> {
                    val totBytes = archiveFile.length()
                    openTarStream(archiveFile).use { tis ->
                        var idx = 0
                        var en = tis.nextEntry
                        while (en != null) {
                            if (handle.isCancelled()) return ArchiveResult(false, "Đã hủy giải nén TAR", destDir, extracted, skipped, cancelled = true)
                            idx++
                            if (en.isSymbolicLink || en.isLink) {
                                skipped++
                                en = tis.nextEntry
                                continue
                            }
                            val ep = en.name.replace('\\', '/').trimEnd('/')
                            if (ep.isNotEmpty() && matchesSelection(ep)) {
                                val safeOut = resolveSafeTarget(destDir, ep)
                                if (en.isDirectory) {
                                    safeOut.mkdirs()
                                } else {
                                    val finalTarget = resolveConflictFile(safeOut, conflictMode)
                                    if (finalTarget == null) {
                                        skipped++
                                    } else {
                                        emit(finalTarget.name, idx, 0, totBytes)
                                        copyStreamWithCancel(tis, finalTarget, handle) { delta ->
                                            bytesDone += delta
                                            emit(finalTarget.name, idx, 0, totBytes)
                                        }
                                        if (handle.isCancelled()) return ArchiveResult(false, "Đã hủy giải nén TAR", destDir, extracted, skipped, cancelled = true)
                                        extracted++
                                    }
                                }
                            }
                            en = tis.nextEntry
                        }
                    }
                }
                isPlainGz(archiveFile.name) -> {
                    val innerName = stripArchiveExt(archiveFile.name)
                    val safeOut = resolveSafeTarget(destDir, innerName)
                    val finalTarget = resolveConflictFile(safeOut, conflictMode)
                    if (finalTarget == null) {
                        skipped++
                    } else {
                        GzipCompressorInputStream(BufferedInputStream(FileInputStream(archiveFile), 65536)).use { gzis ->
                            copyStreamWithCancel(gzis, finalTarget, handle) { delta ->
                                bytesDone += delta
                                emit(finalTarget.name, 1, 1, archiveFile.length())
                            }
                        }
                        extracted++
                    }
                }
                else -> return ArchiveResult(false, "Định dạng không hỗ trợ: ${archiveFile.name}")
            }
            val msg = buildString {
                append("Giải nén xong $extracted tệp vào ${destDir.name}")
                if (skipped > 0) append(" (bỏ qua $skipped)")
            }
            ArchiveResult(true, msg, destDir, extracted, skipped)
        } catch (se: SecurityException) {
            ArchiveResult(false, se.message ?: "Bị chặn do đường dẫn không an toàn (Zip Slip)")
        } catch (t: Throwable) {
            val raw = t.message ?: t.javaClass.simpleName
            val friendly = if (raw.contains("Wrong password", ignoreCase = true) || raw.contains("password", ignoreCase = true)) {
                "Sai mật khẩu hoặc tệp yêu cầu mật khẩu"
            } else {
                "Lỗi giải nén: $raw"
            }
            ArchiveResult(false, friendly)
        }
    }

    /**
     * Nen 1 hoac nhieu tep/thu muc thanh .zip (ho tro AES-256), .tar.gz hoac .tar.
     */
    fun compressBlocking(
        sources: List<File>,
        outputFile: File,
        format: ArchiveFormat,
        level: Int = 6,
        password: String? = null,
        handle: ArchiveTaskHandle = ArchiveTaskHandle(),
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ): ArchiveResult {
        if (sources.isEmpty()) return ArchiveResult(false, "Chưa chọn mục nào để nén")
        val allItems = ArrayList<Pair<File, String>>(128)
        var totalBytes = 0L

        fun collect(f: File, relPrefix: String) {
            if (!f.exists()) return
            val rel = if (relPrefix.isEmpty()) f.name else "$relPrefix/${f.name}"
            if (f.isDirectory) {
                allItems.add(f to "$rel/")
                val kids = f.listFiles() ?: return
                for (k in kids) collect(k, rel)
            } else {
                allItems.add(f to rel)
                totalBytes += f.length().coerceAtLeast(0L)
            }
        }
        for (s in sources) collect(s, "")
        if (allItems.isEmpty()) return ArchiveResult(false, "Không có dữ liệu hợp lệ để nén")

        val tmpOut = File(outputFile.parentFile ?: File("/storage/emulated/0"), ".${outputFile.name}.part_${System.currentTimeMillis()}")
        var bytesDone = 0L
        var lastEmit = 0L
        val totalFiles = allItems.count { !it.first.isDirectory }
        var doneFiles = 0

        fun emit(curName: String, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (force || now - lastEmit >= 120L) {
                lastEmit = now
                onProgress?.invoke(ArchiveProgress("Đang nén ${outputFile.name}", curName, doneFiles, totalFiles, bytesDone, totalBytes))
            }
        }

        return try {
            outputFile.parentFile?.mkdirs()
            when (format) {
                ArchiveFormat.ZIP -> {
                    val usePwd = !password.isNullOrEmpty()
                    val zf = if (usePwd) ZipFile(tmpOut, password!!.toCharArray()) else ZipFile(tmpOut)
                    val compLevel = when (level) {
                        0 -> CompressionLevel.NO_COMPRESSION
                        1 -> CompressionLevel.FASTEST
                        9 -> CompressionLevel.ULTRA
                        else -> CompressionLevel.NORMAL
                    }
                    zf.use { z ->
                        for ((f, rel) in allItems) {
                            if (handle.isCancelled()) {
                                runCatching { tmpOut.delete() }
                                return ArchiveResult(false, "Đã hủy nén tệp", cancelled = true)
                            }
                            if (f.isDirectory) continue
                            val zp = ZipParameters().apply {
                                fileNameInZip = rel
                                compressionMethod = if (level == 0) CompressionMethod.STORE else CompressionMethod.DEFLATE
                                compressionLevel = compLevel
                                if (usePwd) {
                                    isEncryptFiles = true
                                    encryptionMethod = EncryptionMethod.AES
                                    aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                                }
                            }
                            emit(f.name)
                            z.addFile(f, zp)
                            doneFiles++
                            bytesDone += f.length().coerceAtLeast(0L)
                            emit(f.name)
                        }
                    }
                }
                ArchiveFormat.TAR, ArchiveFormat.TAR_GZ -> {
                    val baseOut = BufferedOutputStream(FileOutputStream(tmpOut), 65536)
                    val rawOut = if (format == ArchiveFormat.TAR_GZ) GzipCompressorOutputStream(baseOut) else baseOut
                    TarArchiveOutputStream(rawOut).use { tos ->
                        tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                        tos.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                        val buf = ByteArray(65536)
                        for ((f, rel) in allItems) {
                            if (handle.isCancelled()) {
                                runCatching { tmpOut.delete() }
                                return ArchiveResult(false, "Đã hủy nén tệp", cancelled = true)
                            }
                            val entry = TarArchiveEntry(f, rel)
                            tos.putArchiveEntry(entry)
                            if (!f.isDirectory) {
                                emit(f.name)
                                FileInputStream(f).use { fis ->
                                    var n = fis.read(buf)
                                    while (n >= 0) {
                                        if (handle.isCancelled()) {
                                            runCatching { tmpOut.delete() }
                                            return ArchiveResult(false, "Đã hủy nén tệp", cancelled = true)
                                        }
                                        if (n > 0) {
                                            tos.write(buf, 0, n)
                                            bytesDone += n
                                            emit(f.name)
                                        }
                                        n = fis.read(buf)
                                    }
                                }
                                doneFiles++
                            }
                            tos.closeArchiveEntry()
                        }
                        tos.finish()
                    }
                }
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tmpOut.renameTo(outputFile)) {
                tmpOut.copyTo(outputFile, overwrite = true)
                tmpOut.delete()
            }
            emit("Hoàn tất", force = true)
            val lockNote = if (format == ArchiveFormat.ZIP && !password.isNullOrEmpty()) " (khóa AES-256)" else ""
            ArchiveResult(true, "Đã nén xong ${outputFile.name} (${FileOps.formatSize(outputFile.length())})$lockNote", outputFile, doneFiles)
        } catch (t: Throwable) {
            runCatching { tmpOut.delete() }
            ArchiveResult(false, "Lỗi nén tệp: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun runExtractAsync(
        archiveFile: File,
        destDir: File,
        password: String? = null,
        conflictMode: ArchiveConflictMode = ArchiveConflictMode.AUTO_RENAME,
        selectedEntries: Set<String>? = null,
        onProgress: (ArchiveProgress) -> Unit,
        onDone: (ArchiveResult) -> Unit
    ): ArchiveTaskHandle {
        val handle = ArchiveTaskHandle()
        Thread({
            val res = extractBlocking(archiveFile, destDir, password, conflictMode, selectedEntries, handle) { p ->
                mainHandler.post { onProgress(p) }
            }
            mainHandler.post { onDone(res) }
        }, "lfm-archive-extract").start()
        return handle
    }

    fun runCompressAsync(
        sources: List<File>,
        outputFile: File,
        format: ArchiveFormat,
        level: Int = 6,
        password: String? = null,
        onProgress: (ArchiveProgress) -> Unit,
        onDone: (ArchiveResult) -> Unit
    ): ArchiveTaskHandle {
        val handle = ArchiveTaskHandle()
        Thread({
            val res = compressBlocking(sources, outputFile, format, level, password, handle) { p ->
                mainHandler.post { onProgress(p) }
            }
            mainHandler.post { onDone(res) }
        }, "lfm-archive-compress").start()
        return handle
    }
}
