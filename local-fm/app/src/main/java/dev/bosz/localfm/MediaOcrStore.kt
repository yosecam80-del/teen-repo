package dev.bosz.localfm

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class MediaOcrHit(
    val path: String,
    val isVideo: Boolean,
    val timeMs: Long,
    val snippet: String,
    val score: Int = 60
)

/**
 * Kho toan van cho Anh & Video dung SQLite FTS4 (localfm_media_ocr_v1.db).
 * Luu theo (path, mtime, size) nen moi anh/video chi phai OCR dung 1 lan duy nhat.
 */
class MediaOcrDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "localfm_media_ocr_v1.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS media_meta (
                path TEXT PRIMARY KEY,
                mtime INTEGER NOT NULL,
                size INTEGER NOT NULL,
                kind INTEGER NOT NULL,
                status INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS media_fts USING fts4(
                path,
                kind,
                time_ms,
                norm_text,
                raw_text,
                notindexed=path,
                notindexed=kind,
                notindexed=time_ms,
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
        val map = HashMap<String, Pair<Long, Long>>(2048)
        runCatching {
            readableDatabase.rawQuery("SELECT path, mtime, size FROM media_meta", null).use { c ->
                while (c.moveToNext()) {
                    map[c.getString(0)] = c.getLong(1) to c.getLong(2)
                }
            }
        }
        return map
    }

    fun countByKind(kind: Int): Int = runCatching {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM media_meta WHERE kind = ? AND status = 1",
            arrayOf(kind.toString())
        ).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }.getOrDefault(0)

    data class FrameSegment(
        val timeMs: Long,
        val normText: String,
        val rawText: String
    )

    data class MediaRecord(
        val path: String,
        val mtime: Long,
        val size: Long,
        val kind: Int, // 1 = IMAGE, 2 = VIDEO
        val segments: List<FrameSegment>
    )

    @Synchronized
    fun upsertBatch(records: List<MediaRecord>) {
        if (records.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in records) {
                db.delete("media_fts", "path = ?", arrayOf(r.path))
                val hasContent = r.segments.any { it.normText.isNotEmpty() }
                val metaCv = ContentValues().apply {
                    put("path", r.path)
                    put("mtime", r.mtime)
                    put("size", r.size)
                    put("kind", r.kind)
                    put("status", if (hasContent) 1 else 0)
                }
                db.insertWithOnConflict("media_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
                for (seg in r.segments) {
                    if (seg.normText.isEmpty()) continue
                    val ftsCv = ContentValues().apply {
                        put("path", r.path)
                        put("kind", r.kind)
                        put("time_ms", seg.timeMs)
                        put("norm_text", seg.normText)
                        put("raw_text", seg.rawText)
                    }
                    db.insert("media_fts", null, ftsCv)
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
            readableDatabase.rawQuery("SELECT path FROM media_meta", null).use { c ->
                while (c.moveToNext()) {
                    val p = c.getString(0) ?: continue
                    if (p.startsWith(prefix) && p !in alivePaths) stale.add(p)
                }
            }
        }
        if (stale.isEmpty()) return 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in stale) {
                db.delete("media_meta", "path = ?", arrayOf(p))
                db.delete("media_fts", "path = ?", arrayOf(p))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return stale.size
    }

    private val ocrWordSplitRegex = Regex("[^a-z0-9]+")
    private val wsCollapseRegex = Regex("\\s+")

    private fun toOcrWords(s: String): List<String> =
        ocrWordSplitRegex.split(s).filter { it.isNotEmpty() }

    private fun isWordChar(ch: Char): Boolean =
        (ch in 'a'..'z') || (ch in '0'..'9') || ch == '_'

    private fun indexOfWholeWord(normText: String, word: String): Int {
        if (word.isEmpty()) return -1
        var start = 0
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

    @Synchronized
    fun optimizeIndex() {
        runCatching {
            writableDatabase.execSQL("INSERT INTO media_fts(media_fts) VALUES('optimize')")
        }.onFailure { e ->
            android.util.Log.w("LocalFM", "MediaOcrDb.optimizeIndex: ${e.message}")
        }
    }

    fun searchMedia(
        tokens: List<String>,
        pathPrefix: String?,
        includeImages: Boolean,
        includeVideos: Boolean,
        limit: Int = 250,
        phrases: List<String> = emptyList(),
        excludeTokens: List<String> = emptyList()
    ): List<MediaOcrHit> {
        if ((tokens.isEmpty() && phrases.isEmpty()) || (!includeImages && !includeVideos)) return emptyList()

        val exactTerms = ArrayList<String>(8)
        val prefixTerms = ArrayList<String>(8)
        val matchWords = ArrayList<String>(8)
        val literalPhrases = ArrayList<String>(4)

        for (ph in phrases) {
            val ws = toOcrWords(ph)
            if (ws.isEmpty()) continue
            val quoted = "\"" + ws.joinToString(" ") + "\""
            exactTerms.add(quoted)
            prefixTerms.add(quoted)
            literalPhrases.add(ph.trim())
            for (w in ws) if (w !in matchWords) matchWords.add(w)
        }
        for (tok in tokens) {
            val ws = toOcrWords(tok)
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

        val naturalPhrase = if (phrases.isEmpty() && tokens.size >= 2) tokens.joinToString(" ").trim() else ""
        val naturalPhraseFts = if (naturalPhrase.isNotEmpty()) {
            val ws = toOcrWords(naturalPhrase)
            if (ws.size >= 2) "\"" + ws.joinToString(" ") + "\"" else ""
        } else ""

        val upper = pathPrefix?.takeIf { it.isNotEmpty() }?.let {
            it.dropLast(1) + (it.last().code + 1).toChar()
        }
        val baseWhere = ArrayList<String>(4)
        baseWhere.add("norm_text MATCH ?")
        if (upper != null) {
            baseWhere.add("path >= ? AND path < ?")
        }
        if (includeImages && !includeVideos) {
            baseWhere.add("kind = $KIND_IMAGE")
        } else if (!includeImages && includeVideos) {
            baseWhere.add("kind = $KIND_VIDEO")
        }
        val sql = "SELECT path, kind, time_ms, norm_text, raw_text FROM media_fts WHERE ${baseWhere.joinToString(" AND ")} LIMIT ?"

        val bestByPath = LinkedHashMap<String, MediaOcrHit>(minOf(limit, 128))
        val poolLimit = minOf(maxOf(limit * 2, 200), 400)
        val anchorTok = naturalPhrase.ifEmpty { literalPhrases.firstOrNull() ?: matchWords.firstOrNull() ?: "" }

        fun runTier(expr: String, tierBonus: Int, maxRows: Int) {
            if (expr.isBlank() || bestByPath.size >= poolLimit) return
            val args = ArrayList<String>(4)
            args.add(expr)
            if (upper != null) {
                args.add(pathPrefix.orEmpty())
                args.add(upper)
            }
            args.add(maxRows.toString())
            runCatching {
                readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
                    while (c.moveToNext() && bestByPath.size < poolLimit) {
                        val path = c.getString(0) ?: continue
                        if (pathPrefix != null && !path.startsWith(pathPrefix)) continue
                        val kind = c.getInt(1)
                        val isVideo = (kind == KIND_VIDEO)
                        if (isVideo && !includeVideos) continue
                        if (!isVideo && !includeImages) continue
                        val timeMs = c.getLong(2)
                        val norm = c.getString(3) ?: ""
                        val raw = c.getString(4) ?: ""

                        if (excludeTokens.isNotEmpty() && excludeTokens.any { norm.indexOf(it) >= 0 }) continue

                        var lineScore = 0
                        if (literalPhrases.isNotEmpty()) {
                            var okAll = true
                            for (lp in literalPhrases) {
                                if (norm.indexOf(lp) < 0) { okAll = false; break }
                                lineScore += 110
                            }
                            if (!okAll) continue
                        }
                        if (naturalPhrase.isNotEmpty() && norm.indexOf(naturalPhrase) >= 0) {
                            lineScore += 110
                        }
                        var wholeHits = 0
                        var subHits = 0
                        for (w in matchWords) {
                            if (indexOfWholeWord(norm, w) >= 0) {
                                wholeHits++
                                subHits++
                            } else if (norm.indexOf(w) >= 0) {
                                subHits++
                            }
                        }
                        if (matchWords.isNotEmpty()) {
                            if (subHits < matchWords.size) continue
                            lineScore += if (wholeHits == matchWords.size) 70 else 40
                        }
                        val score = (tierBonus + lineScore.coerceAtLeast(15)).coerceIn(30, 240)
                        val prev = bestByPath[path]
                        if (prev != null && prev.score >= score) continue

                        val snip = buildSnippet(raw, anchorTok, matchWords)
                        val prefixTag = if (isVideo) {
                            if (timeMs > 0L) "[🎬 ${formatTimestamp(timeMs)}] " else "[🎬 Video] "
                        } else {
                            "[🖼 Ảnh] "
                        }
                        bestByPath[path] = MediaOcrHit(path, isVideo, timeMs, prefixTag + snip, score)
                    }
                }
            }.onFailure { e ->
                android.util.Log.w("LocalFM", "MediaOcrDb.searchMedia($expr): ${e.message}")
            }
        }

        if (naturalPhraseFts.isNotEmpty()) runTier(naturalPhraseFts, 60, poolLimit)
        if (exactTerms.isNotEmpty()) runTier(exactTerms.joinToString(" "), 40, poolLimit)
        if (bestByPath.size < limit && prefixTerms.isNotEmpty()) {
            val prefixExpr = prefixTerms.joinToString(" ")
            val exactExpr = exactTerms.joinToString(" ")
            if (prefixExpr != exactExpr) runTier(prefixExpr, 10, maxOf(limit * 2, 250))
        }

        val sorted = ArrayList(bestByPath.values)
        sorted.sortByDescending { it.score }
        return if (sorted.size > limit) sorted.subList(0, limit) else sorted
    }

    private fun buildSnippet(raw: String, anchorTok: String, matchWords: List<String>): String {
        if (raw.isEmpty()) return ""
        var bestLine: String? = null
        var bestScore = -1
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val normLine = SearchEngine.normalizeVietnamese(trimmed)
            var sc = 0
            if (anchorTok.isNotEmpty() && normLine.contains(anchorTok)) sc += 10
            for (w in matchWords) {
                if (normLine.contains(w)) sc += 2
            }
            if (sc > bestScore) {
                bestScore = sc
                bestLine = trimmed
                if (sc >= 10 + matchWords.size * 2) break
            }
        }
        val compact = wsCollapseRegex.replace((bestLine ?: raw.take(120)).replace('\n', ' ').replace('\r', ' '), " ").trim()
        if (compact.length <= 125) return compact
        if (anchorTok.isEmpty()) return compact.take(125) + "…"
        val normCompact = SearchEngine.normalizeVietnamese(compact)
        val idx = normCompact.indexOf(anchorTok)
        if (idx < 0) return compact.take(125) + "…"
        val ratio = idx.toFloat() / normCompact.length.coerceAtLeast(1).toFloat()
        val approxPos = (ratio * compact.length).toInt().coerceIn(0, compact.length)
        val start = (approxPos - 30).coerceAtLeast(0)
        val end = (approxPos + 90).coerceAtMost(compact.length)
        val pre = if (start > 0) "…" else ""
        val suf = if (end < compact.length) "…" else ""
        return pre + compact.substring(start, end).trim() + suf
    }

    companion object {
        const val KIND_IMAGE = 1
        const val KIND_VIDEO = 2

        @Volatile
        private var instance: MediaOcrDb? = null

        fun get(context: Context): MediaOcrDb =
            instance ?: synchronized(this) {
                instance ?: MediaOcrDb(context).also { instance = it }
            }
        fun checkpointForBackup() {
            synchronized(this) {
                val db = instance ?: return
                try {
                    db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
                        c.moveToFirst()
                    }
                } catch (e: Exception) {
                    android.util.Log.w("LocalFM", "MediaOcrDb.checkpointForBackup: ${e.message}")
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
                    android.util.Log.w("LocalFM", "MediaOcrDb.closeAndReset: ${e.message}")
                }
            }
        }

        fun formatTimestamp(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
        }
    }
}

/**
 * Bo soi chu trong Anh & Video ngoai tuyen 100% (ML Kit Text v2 + EXIF + Tong mau + Cat khung hinh Video).
 */
object MediaOcrIndexer {
    private val imgExts = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")
    private val vidExts = setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp")

    private val indexing = AtomicBoolean(false)
    private val activeProgress = AtomicReference<((Int, Int) -> Unit)?>(null)
    private val activeBatch = AtomicReference<(() -> Unit)?>(null)
    private val lastDone = AtomicInteger(0)
    private val lastTotal = AtomicInteger(0)
    private val ocrPool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "lfm-ocr-worker").apply { isDaemon = true }
    }

    fun isIndexing(): Boolean = indexing.get()

    private fun isJunkCachePath(path: String): Boolean {
        val low = path.lowercase(Locale.ROOT)
        return low.contains("/gradle_home/") ||
            low.contains("/.gradle/") ||
            low.contains("/res/drawable") ||
            low.contains("/node_modules/") ||
            low.contains("/build/intermediates/") ||
            low.contains("/.thumbnails/")
    }

    private fun decodeScaledBitmap(file: File, maxDim: Int = 1024): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null
        // Bo qua icon/sticker sieu nho < 48px
        if (w < 48 && h < 48) return null
        var sample = 1
        while (w / sample > maxDim || h / sample > maxDim) {
            sample *= 2
        }
        val decOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.path, decOpts)
    }.getOrNull()

    private fun readExifAndContext(file: File, bmp: Bitmap?): String {
        val parts = ArrayList<String>(10)
        val lowPath = file.path.lowercase(Locale.ROOT)
        if (lowPath.contains("screenshot") || lowPath.contains("chup man hinh")) {
            parts.add("ảnh chụp màn hình screenshot")
        }
        if (lowPath.contains("/dcim/camera")) {
            parts.add("ảnh camera chụp ảnh")
        }
        if (lowPath.contains("zalo")) parts.add("ảnh zalo")
        if (lowPath.contains("telegram")) parts.add("ảnh telegram")

        runCatching {
            val exif = ExifInterface(file.path)
            val dt = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            val make = exif.getAttribute(ExifInterface.TAG_MAKE)
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)
            val desc = exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)
            val comment = exif.getAttribute(ExifInterface.TAG_USER_COMMENT)
            val artist = exif.getAttribute(ExifInterface.TAG_ARTIST)
            if (!dt.isNullOrBlank()) parts.add(dt.replace(":", "-"))
            if (!make.isNullOrBlank() || !model.isNullOrBlank()) {
                parts.add(listOfNotNull(make?.trim(), model?.trim()).joinToString(" "))
            }
            if (!desc.isNullOrBlank()) parts.add(desc.trim())
            if (!comment.isNullOrBlank()) parts.add(comment.trim())
            if (!artist.isNullOrBlank()) parts.add(artist.trim())
        }

        if (bmp != null) {
            val w = bmp.width
            val h = bmp.height
            when {
                h > w * 1.25f -> parts.add("ảnh dọc")
                w > h * 1.25f -> parts.add("ảnh ngang")
                else -> parts.add("ảnh vuông")
            }
            parts.add(detectColorTone(bmp))
        }
        return parts.filter { it.isNotBlank() }.joinToString(" • ")
    }

    private fun detectColorTone(bmp: Bitmap): String {
        return runCatching {
            val stepX = (bmp.width / 12).coerceAtLeast(1)
            val stepY = (bmp.height / 12).coerceAtLeast(1)
            var sumR = 0L; var sumG = 0L; var sumB = 0L; var n = 0L
            var y = 0
            while (y < bmp.height) {
                var x = 0
                while (x < bmp.width) {
                    val px = bmp.getPixel(x, y)
                    sumR += Color.red(px)
                    sumG += Color.green(px)
                    sumB += Color.blue(px)
                    n++
                    x += stepX
                }
                y += stepY
            }
            if (n == 0L) return ""
            val r = (sumR / n).toInt()
            val g = (sumG / n).toInt()
            val b = (sumB / n).toInt()
            val lum = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
            val tags = ArrayList<String>(2)
            when {
                lum < 65 -> tags.add("nền tối màu đen dark")
                lum > 195 -> tags.add("nền sáng màu trắng light")
            }
            val maxC = maxOf(r, g, b)
            val minC = minOf(r, g, b)
            if (maxC - minC >= 35) {
                when {
                    r == maxC && g > b + 25 && g > 140 -> tags.add("màu vàng cam")
                    r == maxC -> tags.add("màu đỏ hồng")
                    g == maxC -> tags.add("màu xanh lá")
                    b == maxC -> tags.add("màu xanh dương lam")
                }
            }
            tags.joinToString(" ")
        }.getOrDefault("")
    }

    @Volatile
    private var sharedRecognizer: TextRecognizer? = null

    private fun getSharedRecognizer(): TextRecognizer {
        return sharedRecognizer ?: synchronized(this) {
            sharedRecognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
                sharedRecognizer = it
            }
        }
    }

    fun ocrBitmapQuick(bmp: Bitmap): String = runOcrOnBitmap(getSharedRecognizer(), bmp)

    fun extractVideoOcrSegments(context: Context, uri: android.net.Uri): List<MediaOcrDb.FrameSegment> {
        val segments = ArrayList<MediaOcrDb.FrameSegment>(6)
        val retriever = MediaMetadataRetriever()
        val recognizer = getSharedRecognizer()
        try {
            retriever.setDataSource(context, uri)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val metaStr = listOfNotNull(title, artist).filter { it.isNotBlank() }.joinToString(" • ")
            if (metaStr.isNotEmpty()) {
                segments.add(MediaOcrDb.FrameSegment(0L, SearchEngine.normalizeVietnamese(metaStr), metaStr))
            }
            val times = ArrayList<Long>(6)
            if (durMs <= 0L) {
                times.add(0L)
            } else {
                val count = minOf(6, ((durMs / 8000L).toInt() + 1).coerceIn(2, 6))
                val step = (durMs / count).coerceAtLeast(3000L)
                var t = minOf(1000L, durMs / 4L)
                while (t < durMs && times.size < 6) {
                    times.add(t)
                    t += step
                }
            }
            for (tMs in times) {
                val bmp = runCatching {
                    val us = tMs * 1000L
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720)
                    } else {
                        retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }.getOrNull() ?: continue
                try {
                    val txt = runOcrOnBitmap(recognizer, bmp)
                    if (txt.isNotEmpty()) {
                        val norm = SearchEngine.normalizeVietnamese(txt)
                        if (norm.isNotEmpty()) {
                            segments.add(MediaOcrDb.FrameSegment(tMs, norm, txt.take(12_000)))
                        }
                    }
                } finally {
                    bmp.recycle()
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }
        return segments
    }

    private fun runOcrOnBitmap(recognizer: TextRecognizer, bmp: Bitmap): String = runCatching {
        val img = InputImage.fromBitmap(bmp, 0)
        val res = Tasks.await(recognizer.process(img), 8, TimeUnit.SECONDS)
        res.text?.trim() ?: ""
    }.getOrDefault("")

    private fun processImage(file: File, mtime: Long, size: Long, recognizer: TextRecognizer): MediaOcrDb.MediaRecord {
        val bmp = decodeScaledBitmap(file, 1024)
        return try {
            val meta = readExifAndContext(file, bmp)
            val ocrText = if (bmp != null) runOcrOnBitmap(recognizer, bmp) else ""
            val raw = buildString {
                if (ocrText.isNotEmpty()) append(ocrText)
                if (meta.isNotEmpty()) {
                    if (isNotEmpty()) append(" | ")
                    append(meta)
                }
            }
            val norm = if (raw.isNotEmpty()) SearchEngine.normalizeVietnamese(raw) else ""
            val segs = if (norm.isNotEmpty()) {
                listOf(MediaOcrDb.FrameSegment(0L, norm, raw.take(60_000)))
            } else emptyList()
            MediaOcrDb.MediaRecord(file.path, mtime, size, MediaOcrDb.KIND_IMAGE, segs)
        } finally {
            bmp?.recycle()
        }
    }

    private fun processVideo(file: File, mtime: Long, size: Long, recognizer: TextRecognizer): MediaOcrDb.MediaRecord {
        val segments = ArrayList<MediaOcrDb.FrameSegment>(12)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val date = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val metaStr = listOfNotNull(title, artist, date).filter { it.isNotBlank() }.joinToString(" • ")
            if (metaStr.isNotEmpty()) {
                segments.add(MediaOcrDb.FrameSegment(0L, SearchEngine.normalizeVietnamese(metaStr), metaStr))
            }

            // Chon toi da 24 moc giay rai deu suot video
            val sampleTimesMs = ArrayList<Long>(24)
            if (durMs <= 0L) {
                sampleTimesMs.add(0L)
            } else {
                val stepMs = when {
                    durMs <= 40_000L -> 4_000L
                    durMs <= 180_000L -> 10_000L
                    else -> (durMs / 24L).coerceAtLeast(10_000L)
                }
                var t = minOf(1500L, durMs / 3L)
                while (t < durMs && sampleTimesMs.size < 24) {
                    sampleTimesMs.add(t)
                    t += stepMs
                }
            }

            var lastNorm = ""
            for (tMs in sampleTimesMs) {
                val frame: Bitmap? = runCatching {
                    val us = tMs * 1000L
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1280, 1280)
                    } else {
                        retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }.getOrNull()
                if (frame != null) {
                    try {
                        val txt = runOcrOnBitmap(recognizer, frame)
                        if (txt.length >= 2) {
                            val norm = SearchEngine.normalizeVietnamese(txt)
                            if (norm.isNotEmpty() && norm != lastNorm) {
                                lastNorm = norm
                                segments.add(MediaOcrDb.FrameSegment(tMs, norm, txt.take(4000)))
                            }
                        }
                    } finally {
                        frame.recycle()
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }
        return MediaOcrDb.MediaRecord(file.path, mtime, size, MediaOcrDb.KIND_VIDEO, segments)
    }

    /**
     * Quet da luong (3 luong) cac anh & video chua vao kho OCR (hoac da doi mtime/size),
     * luu theo lo 15 tep de do ket qua ngay trong luc dang soi.
     */
    fun indexMissingAsync(
        context: Context,
        entries: List<RamIndexEntry>,
        includeImages: Boolean,
        includeVideos: Boolean,
        onProgress: (Int, Int) -> Unit,
        onBatchCommitted: () -> Unit
    ) {
        if (!includeImages && !includeVideos) {
            onProgress(0, 0)
            return
        }
        activeProgress.set(onProgress)
        activeBatch.set(onBatchCommitted)
        if (!indexing.compareAndSet(false, true)) {
            val tot = lastTotal.get()
            if (tot > 0) onProgress(lastDone.get(), tot)
            return
        }
        val appCtx = context.applicationContext
        Thread({
            try {
                val db = MediaOcrDb.get(appCtx)
                val existing = db.loadMetaMap()
                val todo = ArrayList<Pair<RamIndexEntry, Boolean>>(512)
                for (e in entries) {
                    if (e.isDir || e.size < 8 * 1024L || isJunkCachePath(e.path)) continue
                    val isImg = includeImages && (e.ext in imgExts)
                    val isVid = includeVideos && (e.ext in vidExts)
                    if (!isImg && !isVid) continue
                    val prev = existing[e.path]
                    if (prev == null || prev.first != e.lastModified || prev.second != e.size) {
                        todo.add(e to isVid)
                    }
                }
                // Uu tien anh/video moi nhat truoc de ra ket qua som
                todo.sortByDescending { it.first.lastModified }
                val total = todo.size
                lastDone.set(0)
                lastTotal.set(total)
                if (total == 0) {
                    activeProgress.get()?.invoke(0, 0)
                    return@Thread
                }

                val done = AtomicInteger(0)
                val cursor = AtomicInteger(0)
                val batchLock = Any()
                val batch = ArrayList<MediaOcrDb.MediaRecord>(20)
                val workers = 2
                val latch = CountDownLatch(workers)

                for (w in 0 until workers) {
                    ocrPool.execute {
                        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                        try {
                            while (true) {
                                val idx = cursor.getAndIncrement()
                                if (idx >= total) break
                                val (e, isVid) = todo[idx]
                                val f = File(e.path)
                                if (!f.isFile || !f.canRead()) continue
                                val rec = try {
                                    if (isVid) {
                                        processVideo(f, e.lastModified, e.size, recognizer)
                                    } else {
                                        processImage(f, e.lastModified, e.size, recognizer)
                                    }
                                } catch (_: Throwable) {
                                    MediaOcrDb.MediaRecord(
                                        e.path,
                                        e.lastModified,
                                        e.size,
                                        if (isVid) MediaOcrDb.KIND_VIDEO else MediaOcrDb.KIND_IMAGE,
                                        emptyList()
                                    )
                                }
                                var toFlush: List<MediaOcrDb.MediaRecord>? = null
                                synchronized(batchLock) {
                                    batch.add(rec)
                                    if (batch.size >= 15) {
                                        toFlush = ArrayList(batch)
                                        batch.clear()
                                    }
                                }
                                if (toFlush != null) {
                                    db.upsertBatch(toFlush!!)
                                    activeBatch.get()?.invoke()
                                }
                                val d = done.incrementAndGet()
                                lastDone.set(d)
                                if (d % 10 == 0 || d == total) {
                                    activeProgress.get()?.invoke(d, total)
                                }
                            }
                        } finally {
                            runCatching { recognizer.close() }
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
                    activeBatch.get()?.invoke()
                }
                activeProgress.get()?.invoke(total, total)
            } catch (_: Throwable) {
                activeProgress.get()?.invoke(0, 0)
            } finally {
                lastDone.set(0)
                lastTotal.set(0)
                indexing.set(false)
            }
        }, "lfm-ocr-coordinator").start()
    }
}
