package dev.bosz.localfm

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * 1 ban ghi gon nhe nam trong RAM (tinh san normName 1 lan duy nhat).
 */
data class RamIndexEntry(
    val path: String,
    val parent: String,
    val name: String,
    val normName: String,
    val isDir: Boolean,
    val isHidden: Boolean,
    val size: Long,
    val lastModified: Long,
    val ext: String
)

/**
 * So muc luc nong trong RAM + chup nhi phan tren dia (search_index_v1.bin).
 * Quet da luong 8 luong song song tren Dimensity 9400+ giam thoi gian quet 17k thu muc tu 70s xuong ~2-3s.
 */
data class IndexScanReport(
    val count: Int,
    val elapsedMs: Long,
    val complete: Boolean,
    val error: String? = null
)

object RamFileIndex {
    private const val MAGIC = 0x4C464D31 // "LFM1"
    private const val SNAPSHOT_NAME = "search_index_v1.bin"
    private const val SCAN_THREADS = 8

    private val entriesRef = AtomicReference<List<RamIndexEntry>>(emptyList())
    private val lastBuiltMs = AtomicLong(0L)
    private val building = AtomicBoolean(false)
    private val snapshotLoaded = AtomicBoolean(false)
    private val lastScanReportRef = AtomicReference<IndexScanReport?>(null)

    private val scanPool = Executors.newFixedThreadPool(SCAN_THREADS) { r ->
        Thread(r, "lfm-idx-scan").apply { isDaemon = true }
    }

    fun currentEntries(): List<RamIndexEntry> = entriesRef.get()
    fun count(): Int = entriesRef.get().size
    fun isBuilding(): Boolean = building.get()
    fun lastBuildTime(): Long = lastBuiltMs.get()
    fun lastScanReport(): IndexScanReport? = lastScanReportRef.get()

    private fun snapshotFile(context: Context): File =
        File(context.filesDir, SNAPSHOT_NAME)

    /**
     * Nap ngay snapshot nhi phan tu dia vao RAM (< 200ms cho 67k tep).
     */
    fun ensureLoadedFromDisk(context: Context): Int {
        if (entriesRef.get().isNotEmpty()) return entriesRef.get().size
        if (!snapshotLoaded.compareAndSet(false, true)) return entriesRef.get().size
        val file = snapshotFile(context)
        if (!file.isFile || file.length() < 16L) return 0
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { dis ->
                val magic = dis.readInt()
                if (magic != MAGIC) return 0
                val builtAt = dis.readLong()
                val n = dis.readInt()
                if (n <= 0 || n > 1_000_000) return 0
                val list = ArrayList<RamIndexEntry>(n)
                for (i in 0 until n) {
                    val path = dis.readUTF()
                    val name = dis.readUTF()
                    val norm = dis.readUTF()
                    val flags = dis.readByte().toInt()
                    val isDir = (flags and 1) != 0
                    val isHidden = (flags and 2) != 0
                    val size = dis.readLong()
                    val mtime = dis.readLong()
                    val slash = path.lastIndexOf('/')
                    val parent = if (slash > 0) path.substring(0, slash) else "/"
                    val ext = if (isDir) "" else name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    list.add(RamIndexEntry(path, parent, name, norm, isDir, isHidden, size, mtime, ext))
                }
                entriesRef.set(list)
                lastBuiltMs.set(builtAt)
                list.size
            }
        }.getOrDefault(0)
    }

    private fun saveSnapshotToDisk(context: Context, list: List<RamIndexEntry>, builtAt: Long) {
        runCatching {
            val target = snapshotFile(context)
            val tmp = File(context.filesDir, "$SNAPSHOT_NAME.tmp")
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 64 * 1024)).use { dos ->
                dos.writeInt(MAGIC)
                dos.writeLong(builtAt)
                dos.writeInt(list.size)
                for (e in list) {
                    dos.writeUTF(e.path)
                    dos.writeUTF(e.name)
                    dos.writeUTF(e.normName)
                    val flags = (if (e.isDir) 1 else 0) or (if (e.isHidden) 2 else 0)
                    dos.writeByte(flags)
                    dos.writeLong(e.size)
                    dos.writeLong(e.lastModified)
                }
            }
            if (target.exists()) target.delete()
            tmp.renameTo(target)
        }
    }

    /**
     * Quet da luong 8 luong toan bo /storage/emulated/0 (bo qua Android/data & Android/obb),
     * tinh san normName, nap thang vao RAM va luu snapshot nhi phan.
     */
    fun rebuildAsync(
        context: Context,
        rootDir: File,
        force: Boolean = false,
        onScanResult: ((IndexScanReport) -> Unit)? = null,
        onDone: ((Int, Long) -> Unit)? = null
    ) {
        val now = System.currentTimeMillis()
        if (!force && entriesRef.get().isNotEmpty() && (now - lastBuiltMs.get()) < 180_000L) {
            val report = lastScanReportRef.get() ?: IndexScanReport(
                entriesRef.get().size, 0L, false,
                "Snapshot cũ chưa có bằng chứng scan đầy đủ."
            )
            onScanResult?.invoke(report)
            onDone?.invoke(entriesRef.get().size, 0L)
            return
        }
        if (!building.compareAndSet(false, true)) {
            val report = IndexScanReport(
                entriesRef.get().size, 0L, false,
                "Một lượt xây dựng chỉ mục LOCAL khác đang chạy."
            )
            onScanResult?.invoke(report)
            onDone?.invoke(entriesRef.get().size, 0L)
            return
        }

        val appCtx = context.applicationContext
        Thread({
            val t0 = System.currentTimeMillis()
            val scanComplete = AtomicBoolean(true)
            val scanError = AtomicReference<String?>(null)
            try {
                val rootPath = rootDir.path.trimEnd('/')
                val skipData = "$rootPath/Android/data"
                val skipObb = "$rootPath/Android/obb"

                val queue = ConcurrentLinkedDeque<Pair<File, Boolean>>() // (dir, parentHidden)
                queue.add(rootDir to false)
                val activeTasks = AtomicInteger(1)
                val workerResults = Array(SCAN_THREADS) { ArrayList<RamIndexEntry>(4096) }
                val latch = CountDownLatch(SCAN_THREADS)

                for (w in 0 until SCAN_THREADS) {
                    scanPool.execute {
                        val localList = workerResults[w]
                        try {
                            while (activeTasks.get() > 0) {
                                val pair = queue.pollFirst()
                                if (pair == null) {
                                    Thread.yield()
                                    continue
                                }
                                val (dir, parentHidden) = pair
                                try {
                                    val children = dir.listFiles()
                                    if (children != null) {
                                        val dirPath = dir.path
                                        for (f in children) {
                                            val name = f.name
                                            val path = "$dirPath/$name"
                                            if (path == skipData || path == skipObb) continue
                                            val hidden = parentHidden || name.startsWith(".")
                                            val isDir = f.isDirectory
                                            val size = if (isDir) 0L else f.length()
                                            val mtime = f.lastModified()
                                            val norm = SearchEngine.normalizeVietnamese(name)
                                            val ext = if (isDir) "" else name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                            localList.add(
                                                RamIndexEntry(
                                                    path = path,
                                                    parent = dirPath,
                                                    name = name,
                                                    normName = norm,
                                                    isDir = isDir,
                                                    isHidden = hidden,
                                                    size = size,
                                                    lastModified = mtime,
                                                    ext = ext
                                                )
                                            )
                                            if (isDir) {
                                                activeTasks.incrementAndGet()
                                                queue.addLast(f to hidden)
                                            }
                                        }
                                    } else {
                                        scanComplete.set(false)
                                        scanError.compareAndSet(null, "Không liệt kê được thư mục: ${dir.path}")
                                    }
                                } catch (t: Throwable) {
                                    scanComplete.set(false)
                                    scanError.compareAndSet(null, "Lỗi đọc ${dir.path}: ${t.message ?: t.javaClass.simpleName}")
                                } finally {
                                    activeTasks.decrementAndGet()
                                }
                            }
                        } finally {
                            latch.countDown()
                        }
                    }
                }

                latch.await()
                if (!scanComplete.get()) {
                    val elapsed = System.currentTimeMillis() - t0
                    val report = IndexScanReport(
                        entriesRef.get().size,
                        elapsed,
                        false,
                        scanError.get() ?: "Scan LOCAL chưa hoàn tất."
                    )
                    lastScanReportRef.set(report)
                    onScanResult?.invoke(report)
                    onDone?.invoke(report.count, report.elapsedMs)
                    return@Thread
                }

                val total = workerResults.sumOf { it.size }
                val merged = ArrayList<RamIndexEntry>(total)
                for (part in workerResults) merged.addAll(part)

                val finishedAt = System.currentTimeMillis()
                entriesRef.set(merged)
                lastBuiltMs.set(finishedAt)
                FolderMetaCache.rebuildFromRamIndex(merged)
                saveSnapshotToDisk(appCtx, merged, finishedAt)
                val report = IndexScanReport(
                    merged.size,
                    finishedAt - t0,
                    true,
                    null
                )
                lastScanReportRef.set(report)
                onScanResult?.invoke(report)
                onDone?.invoke(merged.size, report.elapsedMs)
            } catch (t: Throwable) {
                val report = IndexScanReport(
                    entriesRef.get().size,
                    System.currentTimeMillis() - t0,
                    false,
                    t.message ?: t.javaClass.simpleName
                )
                lastScanReportRef.set(report)
                onScanResult?.invoke(report)
                onDone?.invoke(report.count, report.elapsedMs)
            } finally {
                building.set(false)
            }
        }, "lfm-idx-coordinator").start()
    }
}

/**
 * Kho toan van cuc bo dung SQLite FTS4 (co san trong Android, 0 thu vien ngoai).
 * Luu theo (path, mtime, size) nen moi tep chi phai boc chu dung 1 lan duy nhat.
 */
class ContentFtsDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "localfm_content_fts_v1.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS doc_meta (
                path TEXT PRIMARY KEY,
                mtime INTEGER NOT NULL,
                size INTEGER NOT NULL,
                status INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS doc_fts USING fts4(
                path,
                norm_text,
                raw_text,
                notindexed=path,
                notindexed=raw_text
            )
            """.trimIndent()
        )
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        runCatching { db.enableWriteAheadLogging() }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun loadMetaMap(): HashMap<String, Pair<Long, Long>> {
        val map = HashMap<String, Pair<Long, Long>>(4096)
        runCatching {
            readableDatabase.rawQuery("SELECT path, mtime, size FROM doc_meta", null).use { c ->
                while (c.moveToNext()) {
                    map[c.getString(0)] = c.getLong(1) to c.getLong(2)
                }
            }
        }.onFailure { e ->
            android.util.Log.w("LocalFM", "ContentFtsDb.loadMetaMap: ${e.message}")
        }
        return map
    }

    fun indexedCount(): Int = runCatching {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM doc_meta WHERE status = 1", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }.getOrDefault(0)

    data class FtsRecord(
        val path: String,
        val mtime: Long,
        val size: Long,
        val normText: String,
        val rawText: String,
        val ok: Boolean
    )

    @Synchronized
    fun upsertBatch(records: List<FtsRecord>) {
        if (records.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in records) {
                db.delete("doc_fts", "path = ?", arrayOf(r.path))
                val metaCv = ContentValues().apply {
                    put("path", r.path)
                    put("mtime", r.mtime)
                    put("size", r.size)
                    put("status", if (r.ok) 1 else 0)
                }
                db.insertWithOnConflict("doc_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
                if (r.ok && r.normText.isNotEmpty()) {
                    val ftsCv = ContentValues().apply {
                        put("path", r.path)
                        put("norm_text", r.normText)
                        put("raw_text", r.rawText)
                    }
                    db.insert("doc_fts", null, ftsCv)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun pruneMissingPaths(prefix: String, alivePaths: Set<String>): Int {
        val stale = ArrayList<String>()
        runCatching {
            readableDatabase.rawQuery("SELECT path FROM doc_meta", null).use { c ->
                while (c.moveToNext()) {
                    val p = c.getString(0) ?: continue
                    if (p.startsWith(prefix) && p !in alivePaths) stale.add(p)
                }
            }
        }.onFailure { e ->
            android.util.Log.w("LocalFM", "ContentFtsDb.pruneMissingPaths: ${e.message}")
        }
        if (stale.isEmpty()) return 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in stale) {
                db.delete("doc_meta", "path = ?", arrayOf(p))
                db.delete("doc_fts", "path = ?", arrayOf(p))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return stale.size
    }

    data class FtsHit(
        val path: String,
        val snippet: String,
        val score: Int
    )

    private val ftsWordSplitRegex = Regex("[^a-z0-9]+")
    private val wsCollapseRegex = Regex("\\s+")

    @Synchronized
    fun optimizeIndex() {
        runCatching {
            writableDatabase.execSQL("INSERT INTO doc_fts(doc_fts) VALUES('optimize')")
        }.onFailure { e ->
            android.util.Log.w("LocalFM", "ContentFtsDb.optimizeIndex: ${e.message}")
        }
    }

    private fun toFtsWords(s: String): List<String> =
        ftsWordSplitRegex.split(s).filter { it.isNotEmpty() }

    private fun isWordChar(ch: Char): Boolean =
        (ch in 'a'..'z') || (ch in '0'..'9') || ch == '_'

    private fun indexOfWholeWord(normText: String, word: String, fromIndex: Int = 0): Int {
        if (word.isEmpty()) return -1
        var start = fromIndex
        val wLen = word.length
        val tLen = normText.length
        while (start < tLen) {
            val idx = normText.indexOf(word, start)
            if (idx < 0) return -1
            val leftOk = idx == 0 || !isWordChar(normText[idx - 1])
            val rightIdx = idx + wLen
            val rightOk = rightIdx >= tLen || !isWordChar(normText[rightIdx])
            if (leftOk && rightOk) return idx
            start = idx + 1
        }
        return -1
    }

    private fun countOccurrencesCap(text: String, needle: String, startFrom: Int, maxCount: Int): Int {
        if (needle.isEmpty() || maxCount <= 0) return 0
        var count = 0
        var pos = startFrom
        val step = needle.length.coerceAtLeast(1)
        while (count < maxCount && pos < text.length) {
            val idx = text.indexOf(needle, pos)
            if (idx < 0) break
            count++
            pos = idx + step
        }
        return count
    }

    private class ScoredCandidate(
        val path: String,
        val raw: String,
        val normLen: Int,
        val bestPos: Int,
        val score: Int
    )

    /**
     * Tra cuu toan van 2 tang sieu toc (< 60ms) + cham diem chinh xac truc tiep tren cot norm_text da bo dau san:
     * - Tang 1a: khop dung cum lien ("dia chi ip" hoac "192 168 1 7")
     * - Tang 1b: khop dung nguyen tu (khong dinh tu la nhu ip -> iphone)
     * - Tang 2 : bo sung khop dau tu (tu*) khi Tang 1 chua du ket qua
     */
    fun searchContent(
        tokens: List<String>,
        pathPrefix: String?,
        limit: Int = 250,
        phrases: List<String> = emptyList(),
        excludeTokens: List<String> = emptyList()
    ): List<FtsHit> {
        if (tokens.isEmpty() && phrases.isEmpty()) return emptyList()

        val exactTerms = ArrayList<String>(8)
        val prefixTerms = ArrayList<String>(8)
        val matchWords = ArrayList<String>(8)
        val literalPhrases = ArrayList<String>(4)

        for (ph in phrases) {
            val ws = toFtsWords(ph)
            if (ws.isEmpty()) continue
            val quoted = "\"" + ws.joinToString(" ") + "\""
            exactTerms.add(quoted)
            prefixTerms.add(quoted)
            literalPhrases.add(ph.trim())
            for (w in ws) if (w !in matchWords) matchWords.add(w)
        }
        for (tok in tokens) {
            val ws = toFtsWords(tok)
            if (ws.isEmpty()) continue
            if (ws.size >= 2) {
                val quoted = "\"" + ws.joinToString(" ") + "\""
                exactTerms.add(quoted)
                prefixTerms.add(quoted)
                literalPhrases.add(tok.trim())
            } else {
                val w = ws[0]
                if (w.length < 2 && tokens.size == 1 && phrases.isEmpty()) continue
                exactTerms.add(w)
                prefixTerms.add(if (w.length >= 2) "$w*" else w)
            }
            for (w in ws) if (w !in matchWords) matchWords.add(w)
        }
        if (exactTerms.isEmpty() && prefixTerms.isEmpty()) return emptyList()

        val naturalPhrase = if (phrases.isEmpty() && tokens.size >= 2) {
            tokens.joinToString(" ").trim()
        } else ""
        val naturalPhraseFts = if (naturalPhrase.isNotEmpty()) {
            val ws = toFtsWords(naturalPhrase)
            if (ws.size >= 2) "\"" + ws.joinToString(" ") + "\"" else ""
        } else ""

        val upper = pathPrefix?.takeIf { it.isNotEmpty() }?.let {
            it.dropLast(1) + (it.last().code + 1).toChar()
        }
        val sql = if (upper != null) {
            "SELECT path, norm_text, raw_text FROM doc_fts WHERE norm_text MATCH ? AND path >= ? AND path < ? LIMIT ?"
        } else {
            "SELECT path, norm_text, raw_text FROM doc_fts WHERE norm_text MATCH ? LIMIT ?"
        }

        val seen = HashSet<String>(minOf(limit * 2, 420))
        val scored = ArrayList<ScoredCandidate>(minOf(limit * 2, 320))
        val poolLimit = minOf(maxOf(limit * 2, 180), 320)

        fun evalAndAdd(path: String, norm: String, raw: String, tierBonus: Int) {
            if (excludeTokens.isNotEmpty()) {
                for (ex in excludeTokens) {
                    if (norm.indexOf(ex) >= 0) return
                }
            }
            var lineScore = 0
            var bestPos = -1
            var freqBonus = 0

            if (literalPhrases.isNotEmpty()) {
                for (lp in literalPhrases) {
                    val idx = norm.indexOf(lp)
                    if (idx < 0) return
                    lineScore += 110
                    if (bestPos < 0) bestPos = idx
                    freqBonus += countOccurrencesCap(norm, lp, idx + lp.length, 6) * 3
                }
            }
            if (naturalPhrase.isNotEmpty()) {
                val pIdx = norm.indexOf(naturalPhrase)
                if (pIdx >= 0) {
                    lineScore += 110
                    if (bestPos < 0) bestPos = pIdx
                    freqBonus += countOccurrencesCap(norm, naturalPhrase, pIdx + naturalPhrase.length, 6) * 3
                }
            }

            var wholeHits = 0
            var subHits = 0
            for (w in matchWords) {
                val wi = indexOfWholeWord(norm, w, 0)
                if (wi >= 0) {
                    wholeHits++
                    subHits++
                    if (bestPos < 0) bestPos = wi
                } else {
                    val si = norm.indexOf(w)
                    if (si >= 0) {
                        subHits++
                        if (bestPos < 0) bestPos = si
                    }
                }
            }

            if (matchWords.isNotEmpty()) {
                if (subHits < matchWords.size) return
                if (wholeHits == matchWords.size) {
                    lineScore += 65
                } else {
                    lineScore += 35
                }
                // Kiem nhanh do gan (tat ca tu khoa nam trong cung cua so 240 ky tu quanh bestPos)
                if (matchWords.size >= 2 && bestPos >= 0 && lineScore < 110) {
                    val wStart = (bestPos - 100).coerceAtLeast(0)
                    val wEnd = (bestPos + 140).coerceAtMost(norm.length)
                    var nearHits = 0
                    for (w in matchWords) {
                        val idx = norm.indexOf(w, wStart)
                        if (idx in wStart until wEnd) nearHits++
                    }
                    if (nearHits == matchWords.size) lineScore += 30
                }
                if (freqBonus == 0 && bestPos >= 0) {
                    val w0 = matchWords[0]
                    freqBonus = countOccurrencesCap(norm, w0, bestPos + w0.length, 8) * 2
                }
            }

            val totalScore = (tierBonus + lineScore.coerceAtLeast(15) + freqBonus.coerceAtMost(25)).coerceIn(25, 240)
            scored.add(ScoredCandidate(path, raw, norm.length, bestPos.coerceAtLeast(0), totalScore))
        }

        fun runTier(expr: String, tierBonus: Int, maxAdd: Int) {
            if (expr.isBlank() || seen.size >= poolLimit) return
            val args = if (upper != null) {
                arrayOf(expr, pathPrefix.orEmpty(), upper, maxAdd.toString())
            } else {
                arrayOf(expr, maxAdd.toString())
            }
            runCatching {
                readableDatabase.rawQuery(sql, args).use { c ->
                    while (c.moveToNext() && seen.size < poolLimit) {
                        val path = c.getString(0) ?: continue
                        if (pathPrefix != null && !path.startsWith(pathPrefix)) continue
                        if (!seen.add(path)) continue
                        val norm = c.getString(1) ?: ""
                        val raw = c.getString(2) ?: ""
                        evalAndAdd(path, norm, raw, tierBonus)
                    }
                }
            }.onFailure { e ->
                android.util.Log.w("LocalFM", "ContentFtsDb.searchContent($expr): ${e.message}")
            }
        }

        if (naturalPhraseFts.isNotEmpty()) {
            runTier(naturalPhraseFts, 60, poolLimit)
        }
        if (exactTerms.isNotEmpty()) {
            runTier(exactTerms.joinToString(" "), 40, poolLimit)
        }
        if (scored.size < limit && prefixTerms.isNotEmpty()) {
            val prefixExpr = prefixTerms.joinToString(" ")
            val exactExpr = exactTerms.joinToString(" ")
            if (prefixExpr != exactExpr) {
                runTier(prefixExpr, 10, maxOf(limit, 220))
            }
        }

        if (scored.isEmpty()) return emptyList()
        scored.sortByDescending { it.score }
        val topN = minOf(scored.size, limit)
        val anchorTok = naturalPhrase.ifEmpty { literalPhrases.firstOrNull() ?: matchWords.firstOrNull() ?: "" }
        val out = ArrayList<FtsHit>(topN)
        for (i in 0 until topN) {
            val sc = scored[i]
            val snippet = extractSnippetFast(sc.raw, sc.normLen, sc.bestPos, anchorTok)
            out.add(FtsHit(sc.path, snippet, sc.score))
        }
        return out
    }

    private fun extractSnippetFast(raw: String, normLen: Int, normPos: Int, anchorTok: String): String {
        if (raw.isEmpty()) return ""
        // 1. Do thang khong phan biet hoa/thuong tren raw (trung 100% cho IP, code, log, tu khong dau)
        var exactPos = if (anchorTok.isNotEmpty()) raw.indexOf(anchorTok, ignoreCase = true) else -1
        if (exactPos < 0 && anchorTok.contains(' ')) {
            val firstW = anchorTok.substringBefore(' ')
            if (firstW.length >= 2) exactPos = raw.indexOf(firstW, ignoreCase = true)
        }
        val approx = if (exactPos >= 0) {
            exactPos
        } else if (normLen > 0) {
            ((normPos.toDouble() / normLen.toDouble()) * raw.length.toDouble()).toInt().coerceIn(0, raw.length)
        } else 0

        val winStart = (approx - 320).coerceAtLeast(0)
        val winEnd = (approx + 420).coerceAtMost(raw.length)
        val window = raw.substring(winStart, winEnd)

        var pickedLine: String? = null
        if (anchorTok.isNotEmpty()) {
            for (line in window.lineSequence()) {
                val t = line.trim()
                if (t.isEmpty()) continue
                if (t.contains(anchorTok, ignoreCase = true) || SearchEngine.normalizeVietnamese(t).contains(anchorTok)) {
                    pickedLine = t
                    break
                }
            }
        }
        val base = pickedLine ?: run {
            val rel = (approx - winStart).coerceIn(0, window.length)
            val nlBefore = window.lastIndexOf('\n', (rel - 1).coerceAtLeast(0))
            val nlAfter = window.indexOf('\n', rel)
            val s = if (nlBefore >= 0) nlBefore + 1 else 0
            val e = if (nlAfter >= 0) nlAfter else window.length
            window.substring(s, e).trim().ifEmpty { window.trim() }
        }
        return formatCompactSnippet(base, anchorTok)
    }

    private fun formatCompactSnippet(target: String, anchorTok: String): String {
        val compact = wsCollapseRegex.replace(target.replace('\n', ' ').replace('\r', ' '), " ").trim()
        if (compact.length <= 135) return compact
        if (anchorTok.isEmpty()) return compact.take(135) + "…"
        val normCompact = SearchEngine.normalizeVietnamese(compact)
        val idx = normCompact.indexOf(anchorTok)
        if (idx < 0) return compact.take(135) + "…"
        val ratio = idx.toFloat() / normCompact.length.coerceAtLeast(1).toFloat()
        val approxPos = (ratio * compact.length).toInt().coerceIn(0, compact.length)
        val start = (approxPos - 35).coerceAtLeast(0)
        val end = (approxPos + 95).coerceAtMost(compact.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < compact.length) "…" else ""
        return prefix + compact.substring(start, end).trim() + suffix
    }

    companion object {
        @Volatile
        private var instance: ContentFtsDb? = null

        fun get(context: Context): ContentFtsDb =
            instance ?: synchronized(this) {
                instance ?: ContentFtsDb(context).also { instance = it }
            }
        fun checkpointForBackup() {
            synchronized(this) {
                val db = instance ?: return
                try {
                    db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
                        c.moveToFirst()
                    }
                } catch (e: Exception) {
                    android.util.Log.w("LocalFM", "ContentFtsDb.checkpointForBackup: ${e.message}")
                }
            }
        }

        fun closeAndReset() {
            synchronized(this) {
                val db = instance
                instance = null
                try {
                    db?.close()
                } catch (e: Exception) {
                    android.util.Log.w("LocalFM", "ContentFtsDb.closeAndReset: ${e.message}")
                }
            }
        }
    }
}

/**
 * Bo boc chu da dinh dang: Text / Code / DOCX / XLSX / PPTX / PDF (ngoai tuyen 100%).
 */
object ContentIndexer {
    private val textExts = setOf(
        "txt", "md", "markdown", "log", "json", "jsonl", "xml", "csv", "tsv",
        "html", "htm", "css", "scss", "js", "mjs", "cjs", "ts", "tsx", "jsx",
        "kt", "kts", "java", "py", "sh", "bash", "zsh", "c", "cpp", "h", "hpp",
        "rs", "go", "php", "rb", "sql", "yaml", "yml", "toml", "ini", "conf",
        "cfg", "env", "properties", "gradle", "glsl", "wgsl", "svg"
    )
    private val officeExts = setOf("docx", "xlsx", "pptx", "pdf")

    private val pdfInit = AtomicBoolean(false)
    private val indexing = AtomicBoolean(false)
    private val extractPool = Executors.newFixedThreadPool(6) { r ->
        Thread(r, "lfm-fts-extract").apply { isDaemon = true }
    }

    fun isIndexableExt(ext: String): Boolean = ext in textExts || ext in officeExts
    fun isIndexing(): Boolean = indexing.get()

    private fun ensurePdfBox(context: Context) {
        if (pdfInit.compareAndSet(false, true)) {
            runCatching { PDFBoxResourceLoader.init(context.applicationContext) }.onFailure { e ->
                android.util.Log.w("LocalFM", "ContentIndexer.ensurePdfBox: ${e.message}")
            }
        }
    }

    fun extractText(context: Context, file: File, ext: String): String {
        if (!file.isFile || !file.canRead()) return ""
        val maxTextBytes = 512 * 1024
        val maxOfficeBytes = 25L * 1024L * 1024L

        return when {
            ext in textExts -> runCatching {
                FileInputStream(file).use { fis ->
                    val len = minOf(file.length(), maxTextBytes.toLong()).toInt()
                    if (len <= 0) return ""
                    val buf = ByteArray(len)
                    var read = 0
                    while (read < len) {
                        val n = fis.read(buf, read, len - read)
                        if (n <= 0) break
                        read += n
                    }
                    // Bo qua tep nhi phan gia duoi text (co byte 0)
                    val probe = minOf(read, 1024)
                    for (i in 0 until probe) {
                        if (buf[i].toInt() == 0) return ""
                    }
                    String(buf, 0, read, Charsets.UTF_8)
                }
            }.getOrDefault("")

            ext == "docx" && file.length() <= maxOfficeBytes -> extractZipXml(file) { it == "word/document.xml" }
            ext == "xlsx" && file.length() <= maxOfficeBytes -> extractZipXml(file) {
                it == "xl/sharedStrings.xml" || (it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml"))
            }
            ext == "pptx" && file.length() <= maxOfficeBytes -> extractZipXml(file) {
                it.startsWith("ppt/slides/slide") && it.endsWith(".xml")
            }
            ext == "pdf" && file.length() <= maxOfficeBytes -> runCatching {
                ensurePdfBox(context)
                PDDocument.load(file).use { doc ->
                    val stripper = PDFTextStripper().apply {
                        startPage = 1
                        endPage = minOf(doc.numberOfPages, 40)
                    }
                    stripper.getText(doc) ?: ""
                }
            }.getOrDefault("")

            else -> ""
        }
    }

    private val xmlTagRegex = Regex("<[^>]+>")

    private fun extractZipXml(file: File, selector: (String) -> Boolean): String = runCatching {
        val sb = StringBuilder(4096)
        ZipFile(file).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements() && sb.length < 250_000) {
                val e = en.nextElement()
                if (e.isDirectory || !selector(e.name)) continue
                zf.getInputStream(e).use { ins ->
                    val bytes = ins.readBytes()
                    val xml = String(bytes, Charsets.UTF_8)
                    val plain = xmlTagRegex.replace(xml, " ")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&#39;", "'")
                    sb.append(plain).append('\n')
                }
            }
        }
        sb.toString()
    }.getOrDefault("")

    /**
     * Quet da luong 6 luong cac tep chua vao FTS (hoac da doi mtime/size),
     * nap theo lo 40 tep/giao dich de khong giat may.
     */
    fun indexMissingAsync(
        context: Context,
        entries: List<RamIndexEntry>,
        onProgress: (Int, Int) -> Unit,
        onBatchCommitted: () -> Unit
    ) {
        if (!indexing.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        Thread({
            try {
                val db = ContentFtsDb.get(appCtx)
                val existing = db.loadMetaMap()
                val todo = ArrayList<RamIndexEntry>(1024)
                for (e in entries) {
                    if (e.isDir || e.size <= 0L || !isIndexableExt(e.ext)) continue
                    val prev = existing[e.path]
                    if (prev == null || prev.first != e.lastModified || prev.second != e.size) {
                        todo.add(e)
                    }
                }
                val total = todo.size
                if (total == 0) {
                    onProgress(0, 0)
                    return@Thread
                }
                val done = AtomicInteger(0)
                val cursor = AtomicInteger(0)
                val batchLock = Any()
                val batch = ArrayList<ContentFtsDb.FtsRecord>(48)
                val workers = 6
                val latch = CountDownLatch(workers)

                for (w in 0 until workers) {
                    extractPool.execute {
                        try {
                            while (true) {
                                val idx = cursor.getAndIncrement()
                                if (idx >= total) break
                                val e = todo[idx]
                                val raw = extractText(appCtx, File(e.path), e.ext)
                                val trimmedRaw = if (raw.length > 180_000) raw.substring(0, 180_000) else raw
                                val norm = if (trimmedRaw.isNotEmpty()) SearchEngine.normalizeVietnamese(trimmedRaw) else ""
                                val rec = ContentFtsDb.FtsRecord(
                                    path = e.path,
                                    mtime = e.lastModified,
                                    size = e.size,
                                    normText = norm,
                                    rawText = trimmedRaw,
                                    ok = norm.isNotEmpty()
                                )
                                var toFlush: List<ContentFtsDb.FtsRecord>? = null
                                synchronized(batchLock) {
                                    batch.add(rec)
                                    if (batch.size >= 40) {
                                        toFlush = ArrayList(batch)
                                        batch.clear()
                                    }
                                }
                                if (toFlush != null) {
                                    db.upsertBatch(toFlush!!)
                                    onBatchCommitted()
                                }
                                val d = done.incrementAndGet()
                                if (d % 25 == 0 || d == total) {
                                    onProgress(d, total)
                                }
                            }
                        } finally {
                            latch.countDown()
                        }
                    }
                }
                latch.await()
                val rem = synchronized(batchLock) {
                    if (batch.isNotEmpty()) ArrayList(batch).also { batch.clear() } else emptyList()
                }
                if (rem.isNotEmpty()) {
                    db.upsertBatch(rem)
                    onBatchCommitted()
                }
                onProgress(total, total)
            } catch (_: Throwable) {
            } finally {
                indexing.set(false)
            }
        }, "lfm-fts-coordinator").start()
    }
}
