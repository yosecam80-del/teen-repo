package dev.bosz.localfm

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class SearchScope(val label: String) {
    ALL_ZONES("Toàn bộ (3 vùng)"),
    TARGETS("🎯 Đích tìm"),
    LOCAL_ALL("Bộ nhớ máy"),
    TERMUX("Termux ~/"),
    DEEP("Vùng sâu")
}

sealed class SearchTarget {
    abstract val key: String
    abstract val label: String
    abstract val zoneTag: String

    data class LocalPath(
        val path: String,
        val isDir: Boolean,
        override val label: String = File(path).name.ifEmpty { "/" }
    ) : SearchTarget() {
        override val key: String get() = "t_local:$path"
        override val zoneTag: String get() = "Máy"
    }

    data class SafPath(
        val treeUri: Uri,
        val docId: String,
        val isDir: Boolean,
        override val label: String
    ) : SearchTarget() {
        override val key: String get() = "t_saf:$docId"
        override val zoneTag: String get() = "Termux"
    }

    data class DeepPath(
        val path: String,
        val isDir: Boolean,
        override val label: String = File(path).name.ifEmpty { path }
    ) : SearchTarget() {
        override val key: String get() = "t_deep:$path"
        override val zoneTag: String get() = "Sâu"
    }

    data class MediaGroup(
        val category: MediaCategory,
        val folderPath: String? = null
    ) : SearchTarget() {
        override val key: String get() = "t_media:${category.name}:${folderPath ?: "*"}"
        override val label: String
            get() = if (folderPath != null) {
                "${category.label}: ${File(folderPath).name.ifEmpty { "/" }}"
            } else {
                category.label
            }
        override val zoneTag: String get() = "Đa PT"
    }
}

enum class SearchFilter(val label: String) {
    ALL("Tất cả"),
    DIRS("Thư mục"),
    IMAGES("Ảnh"),
    VIDEOS("Đoạn phim"),
    AUDIO("Âm thanh"),
    DOCS("Tài liệu"),
    CODE_WEB("Mã nguồn / Web"),
    LARGE_50M("Nặng >50MB"),
    RECENT_7D("7 ngày")
}

sealed class SearchHit {
    abstract val key: String
    abstract val name: String
    abstract val isDir: Boolean
    abstract val size: Long
    abstract val lastModified: Long
    abstract val zoneShort: String
    abstract val pathDisplay: String
    abstract val score: Int
    abstract val matchSnippet: String?
    abstract val matchTimeMs: Long

    data class Local(
        val item: FileItem,
        override val score: Int,
        override val matchSnippet: String? = null,
        override val matchTimeMs: Long = 0L
    ) : SearchHit() {
        override val key: String get() = "local:${item.path}"
        override val name: String get() = item.name
        override val isDir: Boolean get() = item.isDir
        override val size: Long get() = item.size
        override val lastModified: Long get() = item.lastModified
        override val zoneShort: String get() = "Máy"
        override val pathDisplay: String
            get() = (item.file.parent ?: "/").removePrefix("/storage/emulated/0").ifEmpty { "/" }
    }

    data class Saf(
        val treeUri: Uri,
        val item: SafItem,
        override val pathDisplay: String,
        override val score: Int,
        override val matchSnippet: String? = null,
        override val matchTimeMs: Long = 0L
    ) : SearchHit() {
        override val key: String get() = "saf:${item.docId}"
        override val name: String get() = item.name
        override val isDir: Boolean get() = item.isDir
        override val size: Long get() = item.size
        override val lastModified: Long get() = item.lastModified
        override val zoneShort: String get() = "Termux"
    }

    data class Deep(
        val item: DeepItem,
        override val score: Int,
        override val matchSnippet: String? = null,
        override val matchTimeMs: Long = 0L
    ) : SearchHit() {
        override val key: String get() = "deep:${item.path}"
        override val name: String get() = item.name
        override val isDir: Boolean get() = item.isDir
        override val size: Long get() = item.size
        override val lastModified: Long get() = item.lastModified
        override val zoneShort: String get() = "Sâu"
        override val pathDisplay: String
            get() = (File(item.path).parent ?: item.path).removePrefix("/storage/emulated/0").ifEmpty { "/" }
    }

    fun toWhitelistItem(): WhitelistItem = when (this) {
        is Local -> WhitelistItem.Local(item.path, item.name, item.isDir, item.size, item.lastModified)
        is Saf -> WhitelistItem.Saf(treeUri, item)
        is Deep -> WhitelistItem.Deep(item.path, item.name, item.isDir, item.size, item.lastModified)
    }

    fun toClipboardItem(): ClipboardItem = when (this) {
        is Local -> ClipboardItem.Local(item.path)
        is Saf -> ClipboardItem.Saf(treeUri, item)
        is Deep -> ClipboardItem.Deep(item.path, item.name, item.isDir, item.size)
    }
}

object SearchEngine {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val diacriticRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val wsSplitRegex = Regex("\\s+")
    private val searchPool = java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
        Thread(r, "lfm-search-worker").apply { isDaemon = true }
    }

    private val imgExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
    private val vidExts = setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp", "ts")
    private val audExts = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "amr")
    private val docExts = setOf("pdf", "docx", "xlsx", "pptx", "csv", "tsv", "txt", "md", "rtf", "epub")
    private val codeExts = setOf(
        "html", "htm", "css", "scss", "less", "js", "mjs", "cjs", "ts", "tsx", "jsx", "json", "jsonl",
        "xml", "svg", "wasm", "glsl", "vert", "frag", "wgsl", "glb", "gltf", "obj", "mtl", "fbx", "hdr",
        "kt", "kts", "java", "py", "sh", "bash", "c", "cpp", "h", "hpp", "rs", "go", "php", "rb", "lua",
        "sql", "yaml", "yml", "toml", "ini", "cfg", "conf", "md", "gradle"
    )

    fun normalizeVietnamese(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                'đ', 'Đ' -> sb.append('d')
                else -> sb.append(ch)
            }
        }
        val nfd = Normalizer.normalize(sb.toString(), Normalizer.Form.NFD)
        return diacriticRegex.replace(nfd, "").lowercase(Locale.ROOT)
    }

    data class ParsedQuery(
        val includeTokens: List<String>,
        val excludeTokens: List<String>,
        val phrases: List<String>,
        val requiredExts: Set<String>,
        val minSizeBytes: Long?,
        val maxSizeBytes: Long?,
        val aiText: String
    ) {
        val hasAnyConstraint: Boolean
            get() = includeTokens.isNotEmpty() || excludeTokens.isNotEmpty() || phrases.isNotEmpty() ||
                requiredExts.isNotEmpty() || minSizeBytes != null || maxSizeBytes != null
    }

    private val sizeOpRegex = Regex("^([<>]=?)(\\d+(?:\\.\\d+)?)([kmg]?b?)$")

    fun parseSmartQuery(raw: String): ParsedQuery {
        val includes = ArrayList<String>(4)
        val excludes = ArrayList<String>(2)
        val phrases = ArrayList<String>(2)
        val exts = LinkedHashSet<String>(2)
        val aiWords = ArrayList<String>(6)
        var minBytes: Long? = null
        var maxBytes: Long? = null

        val trimmed = raw.trim()
        val sbRest = StringBuilder()
        var i = 0
        while (i < trimmed.length) {
            if (trimmed[i] == '"') {
                val close = trimmed.indexOf('"', i + 1)
                if (close > i + 1) {
                    val phRaw = trimmed.substring(i + 1, close).trim()
                    val phNorm = normalizeVietnamese(phRaw)
                    if (phNorm.isNotEmpty()) {
                        phrases.add(phNorm)
                        aiWords.add(phRaw)
                    }
                    i = close + 1
                    continue
                }
            }
            sbRest.append(trimmed[i])
            i++
        }

        val rawParts = sbRest.toString().split(wsSplitRegex).filter { it.isNotBlank() }
        for (part in rawParts) {
            val low = normalizeVietnamese(part)
            if (low.isEmpty()) continue
            if (low.startsWith("-") && low.length >= 2) {
                excludes.add(low.substring(1))
                continue
            }
            if (low.startsWith("ext:") && low.length >= 5) {
                val e = low.substring(4).trimStart('.')
                if (e.isNotEmpty()) exts.add(e)
                continue
            }
            if (low.startsWith(".") && low.length in 2..8 && low.substring(1).all { it.isLetterOrDigit() }) {
                exts.add(low.substring(1))
                continue
            }
            val sm = sizeOpRegex.matchEntire(low)
            if (sm != null) {
                val op = sm.groupValues[1]
                val num = sm.groupValues[2].toDoubleOrNull()
                val unit = sm.groupValues[3]
                if (num != null) {
                    val mult = when {
                        unit.startsWith("g") -> 1024.0 * 1024.0 * 1024.0
                        unit.startsWith("m") -> 1024.0 * 1024.0
                        unit.startsWith("k") -> 1024.0
                        else -> 1.0
                    }
                    val bytes = (num * mult).toLong().coerceAtLeast(0L)
                    if (op.startsWith(">")) minBytes = maxOf(minBytes ?: 0L, bytes)
                    else maxBytes = minOf(maxBytes ?: Long.MAX_VALUE, bytes)
                    continue
                }
            }
            includes.add(low)
            aiWords.add(part)
        }

        val finalAi = aiWords.joinToString(" ").trim()
        return ParsedQuery(includes, excludes, phrases, exts, minBytes, maxBytes, finalAi)
    }

    fun parseTokens(query: String): List<String> {
        val p = parseSmartQuery(query)
        val out = ArrayList<String>(p.includeTokens.size + p.phrases.size * 2)
        out.addAll(p.includeTokens)
        for (ph in p.phrases) {
            for (w in ph.split(wsSplitRegex)) {
                if (w.isNotEmpty() && w !in out) out.add(w)
            }
        }
        return out
    }

    private fun isWordBoundary(s: String, idx: Int): Boolean {
        if (idx <= 0) return true
        val prev = s[idx - 1]
        return prev == ' ' || prev == '_' || prev == '-' || prev == '.' || prev == '/' || prev == '(' || prev == '['
    }

    private fun fastAsciiFold(ch: Char): Char {
        if (ch in 'a'..'z' || ch in '0'..'9') return ch
        if (ch in 'A'..'Z') return (ch.code + 32).toChar()
        return when (ch) {
            'đ', 'Đ' -> 'd'
            'à','á','ạ','ả','ã','â','ầ','ấ','ậ','ẩ','ẫ','ă','ằ','ắ','ặ','ẳ','ẵ',
            'À','Á','Ạ','Ả','Ã','Â','Ầ','Ấ','Ậ','Ẩ','Ẫ','Ă','Ằ','Ắ','Ặ','Ẳ','Ẵ' -> 'a'
            'è','é','ẹ','ẻ','ẽ','ê','ề','ế','ệ','ể','ễ',
            'È','É','Ẹ','Ẻ','Ẽ','Ê','Ề','Ế','Ệ','Ể','Ễ' -> 'e'
            'ì','í','ị','ỉ','ĩ','Ì','Í','Ị','Ỉ','Ĩ' -> 'i'
            'ò','ó','ọ','ỏ','õ','ô','ồ','ố','ộ','ổ','ỗ','ơ','ờ','ớ','ợ','ở','ỡ',
            'Ò','Ó','Ọ','Ỏ','Õ','Ô','Ồ','Ố','Ộ','Ổ','Ỗ','Ơ','Ờ','Ớ','Ợ','Ở','Ỡ' -> 'o'
            'ù','ú','ụ','ủ','ũ','ư','ừ','ứ','ự','ử','ữ',
            'Ù','Ú','Ụ','Ủ','Ũ','Ư','Ừ','Ứ','Ự','Ử','Ữ' -> 'u'
            'ỳ','ý','ỵ','ỷ','ỹ','Ỳ','Ý','Ỵ','Ỷ','Ỹ' -> 'y'
            else -> ch.lowercaseChar()
        }
    }

    private fun matchCamelOrInitials(rawName: String, normTok: String): Boolean {
        val tokLen = normTok.length
        if (tokLen < 2 || tokLen > 10) return false
        var matched = 0
        var prevSep = true
        val n = rawName.length
        for (idx in 0 until n) {
            val ch = rawName[idx]
            if (ch == '_' || ch == '-' || ch == ' ' || ch == '.') {
                prevSep = true
                continue
            }
            if (prevSep || (ch in 'A'..'Z' && idx > 0 && rawName[idx - 1] in 'a'..'z')) {
                if (fastAsciiFold(ch) != normTok[matched]) return false
                matched++
                if (matched == tokLen) return true
                prevSep = false
            }
        }
        return false
    }

    fun passesSmartConstraints(ext: String, isDir: Boolean, size: Long, parsed: ParsedQuery): Boolean {
        if (parsed.requiredExts.isNotEmpty()) {
            if (isDir || ext !in parsed.requiredExts) return false
        }
        if (parsed.minSizeBytes != null && (isDir || size < parsed.minSizeBytes)) return false
        if (parsed.maxSizeBytes != null && (isDir || size > parsed.maxSizeBytes)) return false
        return true
    }

    fun matchScoreSmart(
        rawName: String,
        normName: String,
        normParent: String,
        parsed: ParsedQuery
    ): Int {
        for (ex in parsed.excludeTokens) {
            if (normName.contains(ex) || (normParent.isNotEmpty() && normParent.contains(ex))) return -1
        }
        for (ph in parsed.phrases) {
            if (!normName.contains(ph) && !normParent.contains(ph)) return -1
        }
        if (parsed.includeTokens.isEmpty() && parsed.phrases.isEmpty()) return 20

        val stem = normName.substringBeforeLast('.')
        var total = 0
        var matchedChars = 0
        for (ph in parsed.phrases) {
            if (normName.contains(ph)) {
                total += 120
                matchedChars += ph.length
            } else {
                total += 40
            }
        }
        for (tok in parsed.includeTokens) {
            val idx = normName.indexOf(tok)
            if (idx >= 0) {
                matchedChars += tok.length
                total += when {
                    normName == tok || stem == tok -> 140
                    idx == 0 -> 85
                    isWordBoundary(normName, idx) -> 65
                    else -> 35
                }
            } else if (matchCamelOrInitials(rawName, tok)) {
                total += 55
                matchedChars += tok.length
            } else if (normParent.isNotEmpty() && normParent.contains(tok)) {
                total += 25
            } else {
                return -1
            }
        }
        val coverage = ((matchedChars.toFloat() / normName.length.coerceAtLeast(1).toFloat()) * 25f).toInt().coerceIn(0, 25)
        return total + coverage
    }

    fun matchScoreNorm(normName: String, tokens: List<String>): Int {
        if (tokens.isEmpty()) return 10
        var total = 0
        for (tok in tokens) {
            val idx = normName.indexOf(tok)
            if (idx < 0) return -1
            total += when {
                normName == tok -> 100
                idx == 0 -> 60
                else -> 30
            }
        }
        return total
    }

    fun matchScore(name: String, tokens: List<String>): Int =
        matchScoreNorm(normalizeVietnamese(name), tokens)

    fun passesFilterExt(
        ext: String,
        isDir: Boolean,
        size: Long,
        lastModified: Long,
        filter: SearchFilter,
        sevenDaysAgo: Long
    ): Boolean {
        if (filter == SearchFilter.ALL) return true
        if (filter == SearchFilter.DIRS) return isDir
        if (isDir) return false
        return when (filter) {
            SearchFilter.IMAGES -> ext in imgExts
            SearchFilter.VIDEOS -> ext in vidExts
            SearchFilter.AUDIO -> ext in audExts
            SearchFilter.DOCS -> ext in docExts
            SearchFilter.CODE_WEB -> ext in codeExts
            SearchFilter.LARGE_50M -> size >= 50L * 1024L * 1024L
            SearchFilter.RECENT_7D -> lastModified >= sevenDaysAgo
            else -> true
        }
    }

    fun passesFilter(
        name: String,
        isDir: Boolean,
        size: Long,
        lastModified: Long,
        filter: SearchFilter,
        sevenDaysAgo: Long
    ): Boolean {
        val ext = if (isDir) "" else name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return passesFilterExt(ext, isDir, size, lastModified, filter, sevenDaysAgo)
    }

    fun search(
        context: Context,
        scope: SearchScope,
        query: String,
        filter: SearchFilter,
        searchContent: Boolean,
        searchImages: Boolean,
        searchVideos: Boolean,
        searchAi: Boolean,
        searchAudio: Boolean = false,
        rootLocalDir: File,
        localStartDir: File,
        termuxTreeUri: Uri?,
        termuxStartDocId: String?,
        deepStartDir: String,
        showHidden: Boolean,
        seqRef: AtomicLong,
        mySeq: Long,
        targets: List<SearchTarget> = emptyList(),
        maxResults: Int = 500,
        onPartial: (List<SearchHit>, String) -> Unit,
        onDone: (List<SearchHit>, String) -> Unit
    ) {
        val parsed = parseSmartQuery(query)
        val tokens = parseTokens(query)
        val aiQueryText = parsed.aiText
        val sevenDaysAgo = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        val appCtx = context.applicationContext

        fun postPartial(list: List<SearchHit>, info: String) {
            if (seqRef.get() != mySeq) return
            mainHandler.post { if (seqRef.get() == mySeq) onPartial(list, info) }
        }

        fun postDone(list: List<SearchHit>, info: String) {
            if (seqRef.get() != mySeq) return
            mainHandler.post { if (seqRef.get() == mySeq) onDone(list, info) }
        }

        searchPool.execute {
            val t0 = System.currentTimeMillis()
            try {
                when (scope) {
                    SearchScope.ALL_ZONES -> {
                        RamFileIndex.ensureLoadedFromDisk(appCtx)
                        val rootPrefix = rootLocalDir.path.trimEnd('/') + "/"
                        val combined = LinkedHashMap<String, SearchHit>(256)
                        val needFts = searchContent && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needOcr = (searchImages || searchVideos) && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needAudio = searchAudio && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needAi = searchAi && aiQueryText.length >= 2 && Siglip2Engine.isModelReady()
                        val qVec = if (needAi) Siglip2Engine.encodeText(aiQueryText) else null
                        val aiNote = when {
                            searchAi && aiQueryText.length >= 2 && !Siglip2Engine.isModelReady() -> " • Thiếu mô hình AI"
                            needAi && qVec == null -> " • Lỗi AI: ${Siglip2Engine.lastError ?: "vector"}"
                            else -> ""
                        }

                        // 1. Vung Bo nho may (nha ket qua tuc thi truoc)
                        val localEntries = RamFileIndex.currentEntries()
                        if (localEntries.isEmpty()) {
                            val latch = java.util.concurrent.CountDownLatch(1)
                            RamFileIndex.rebuildAsync(appCtx, rootLocalDir, force = true) { _, _ -> latch.countDown() }
                            latch.await(12L, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        var localHitsCnt = 0
                        for (e in RamFileIndex.currentEntries()) {
                            if (seqRef.get() != mySeq) return@execute
                            if (!showHidden && e.name.startsWith(".")) continue
                            if (!passesFilterExt(e.ext, e.isDir, e.size, e.lastModified, filter, sevenDaysAgo)) continue
                            if (!passesSmartConstraints(e.ext, e.isDir, e.size, parsed)) continue
                            val normParent = normalizeVietnamese(e.path.substringBeforeLast('/').substringAfterLast('/'))
                            val sc = matchScoreSmart(e.name, e.normName, normParent, parsed)
                            if (sc < 0) continue
                            val fi = FileItem(File(e.path), e.name, e.path, e.isDir, e.size, e.lastModified)
                            val h = SearchHit.Local(fi, sc + 100, null)
                            combined[h.key] = h
                        }
                        if (needFts) {
                            for (fh in ContentFtsDb.get(appCtx).searchContent(parsed.includeTokens, rootPrefix, 220, parsed.phrases, parsed.excludeTokens)) {
                                if (seqRef.get() != mySeq) return@execute
                                val k = "local:${fh.path}"
                                val prev = combined[k] as? SearchHit.Local
                                if (prev != null) {
                                    combined[k] = prev.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = fh.snippet)
                                } else {
                                    val f = File(fh.path)
                                    if (!f.exists()) continue
                                    val name = f.name
                                    if (!showHidden && name.startsWith(".")) continue
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    val fLen = f.length(); val fMod = f.lastModified()
                                    if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                    if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                    if (parsed.excludeTokens.isNotEmpty() && parsed.excludeTokens.any { normalizeVietnamese(name).contains(it) }) continue
                                    combined[k] = SearchHit.Local(FileItem(f, name, fh.path, false, fLen, fMod), fh.score, fh.snippet)
                                }
                            }
                        }
                        if (needOcr) {
                            for (oh in MediaOcrDb.get(appCtx).searchMedia(parsed.includeTokens, rootPrefix, searchImages, searchVideos, 220, parsed.phrases, parsed.excludeTokens)) {
                                if (seqRef.get() != mySeq) return@execute
                                val k = "local:${oh.path}"
                                val prev = combined[k] as? SearchHit.Local
                                if (prev != null) {
                                    combined[k] = prev.copy(
                                        score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                        matchSnippet = prev.matchSnippet ?: oh.snippet,
                                        matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                    )
                                } else {
                                    val f = File(oh.path)
                                    if (!f.exists()) continue
                                    val name = f.name
                                    if (!showHidden && name.startsWith(".")) continue
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    val fLen = f.length(); val fMod = f.lastModified()
                                    if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                    if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                    if (parsed.excludeTokens.isNotEmpty() && parsed.excludeTokens.any { normalizeVietnamese(name).contains(it) }) continue
                                    combined[k] = SearchHit.Local(FileItem(f, name, oh.path, false, fLen, fMod), oh.score, oh.snippet, oh.timeMs)
                                }
                            }
                        }
                        if (needAudio) {
                            for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, rootPrefix, 120, parsed.phrases, parsed.excludeTokens)) {
                                if (seqRef.get() != mySeq) return@execute
                                val k = "local:${au.path}"
                                val prev = combined[k] as? SearchHit.Local
                                if (prev != null) {
                                    combined[k] = prev.copy(
                                        score = prev.score + (au.score / 2).coerceAtLeast(45),
                                        matchSnippet = prev.matchSnippet ?: au.snippet,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else au.timeMs
                                    )
                                } else {
                                    val f = File(au.path)
                                    if (!f.exists()) continue
                                    val name = f.name
                                    if (!showHidden && name.startsWith(".")) continue
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    val fLen = f.length(); val fMod = f.lastModified()
                                    if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                    if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                    combined[k] = SearchHit.Local(FileItem(f, name, au.path, false, fLen, fMod), au.score, au.snippet, au.timeMs)
                                }
                            }
                        }
                        if (qVec != null) {
                            for (ah in SemanticVecDb.get(appCtx).searchByVector(qVec, rootPrefix, 60)) {
                                if (seqRef.get() != mySeq) return@execute
                                val k = "local:${ah.path}"
                                val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                val prev = combined[k] as? SearchHit.Local
                                if (prev != null) {
                                    combined[k] = prev.copy(
                                        score = prev.score + aiSc,
                                        matchSnippet = prev.matchSnippet ?: ah.badge,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                    )
                                } else {
                                    val f = File(ah.path)
                                    if (!f.exists()) continue
                                    val name = f.name
                                    if (!showHidden && name.startsWith(".")) continue
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    val fLen = f.length(); val fMod = f.lastModified()
                                    if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                    if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                    combined[k] = SearchHit.Local(FileItem(f, name, ah.path, false, fLen, fMod), aiSc, ah.badge, ah.timeMs)
                                }
                            }
                        }
                        localHitsCnt = combined.size
                        val partialLocal = combined.values
                            .sortedWith(compareByDescending<SearchHit> { it.score }.thenByDescending { it.lastModified })
                            .take(maxResults)
                        postPartial(partialLocal, "Toàn bộ (3 vùng): Máy $localHitsCnt • đang gộp Termux & Vùng sâu...")

                        // 2. Vung Termux ~/ (tu ban dem RAM hoac quet nhanh 1 lan)
                        var safHitsCnt = 0
                        if (termuxTreeUri != null) {
                            var safSnap = UnifiedIndexSync.currentSafEntries()
                            if (safSnap.isEmpty()) {
                                val (scanned, _) = UnifiedIndexSync.scanSafSnapshot(appCtx, termuxTreeUri, maxEntries = 25_000, timeoutMs = 8_000L)
                                if (scanned.isNotEmpty()) {
                                    UnifiedIndexSync.updateSafSnapshot(scanned)
                                    safSnap = scanned
                                }
                            }
                            val safByKey = HashMap<String, Pair<SafItem, String>>(minOf(safSnap.size * 2, 16_384))
                            for (se in safSnap) {
                                if (seqRef.get() != mySeq) return@execute
                                if (!showHidden && (se.name.startsWith(".") || se.relPath.contains("/."))) continue
                                val ext = if (se.isDir) "" else se.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                if (!passesFilterExt(ext, se.isDir, se.size, se.lastModified, filter, sevenDaysAgo)) continue
                                if (!passesSmartConstraints(ext, se.isDir, se.size, parsed)) continue
                                val docUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(termuxTreeUri, se.docId)
                                val mime = if (se.isDir) android.provider.DocumentsContract.Document.MIME_TYPE_DIR else ""
                                val item = SafItem(docId = se.docId, uri = docUri, name = se.name, mimeType = mime, isDir = se.isDir, size = se.size, lastModified = se.lastModified, parentDocumentId = se.parentDocId)
                                if (!se.isDir && (needFts || needOcr || qVec != null)) safByKey["saf:${se.docId}"] = item to se.relPath
                                val sc = matchScoreSmart(se.name, se.normName, normalizeVietnamese(se.relPath), parsed)
                                if (sc >= 0) {
                                    val h = SearchHit.Saf(termuxTreeUri, item, se.relPath, sc + 100)
                                    combined[h.key] = h
                                }
                            }
                            if (needFts && safByKey.isNotEmpty()) {
                                for (fh in ContentFtsDb.get(appCtx).searchContent(parsed.includeTokens, "saf:", 160, parsed.phrases, parsed.excludeTokens)) {
                                    val pair = safByKey[fh.path] ?: continue
                                    val (it, rel) = pair
                                    val prev = combined[fh.path] as? SearchHit.Saf
                                    combined[fh.path] = prev?.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = prev.matchSnippet ?: fh.snippet)
                                        ?: SearchHit.Saf(termuxTreeUri, it, rel, fh.score, fh.snippet)
                                }
                            }
                            if (needOcr && safByKey.isNotEmpty()) {
                                for (oh in MediaOcrDb.get(appCtx).searchMedia(parsed.includeTokens, "saf:", searchImages, searchVideos, 160, parsed.phrases, parsed.excludeTokens)) {
                                    val pair = safByKey[oh.path] ?: continue
                                    val (it, rel) = pair
                                    val prev = combined[oh.path] as? SearchHit.Saf
                                    combined[oh.path] = prev?.copy(
                                        score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                        matchSnippet = prev.matchSnippet ?: oh.snippet,
                                        matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                    ) ?: SearchHit.Saf(termuxTreeUri, it, rel, oh.score, oh.snippet, oh.timeMs)
                                }
                            }
                            if (needAudio && safByKey.isNotEmpty()) {
                                for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, "saf:", 80, parsed.phrases, parsed.excludeTokens)) {
                                    val pair = safByKey[au.path] ?: continue
                                    val prev = combined[au.path] as? SearchHit.Saf
                                    combined[au.path] = prev?.copy(
                                        score = prev.score + (au.score / 2).coerceAtLeast(45),
                                        matchSnippet = prev.matchSnippet ?: au.snippet,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else au.timeMs
                                    ) ?: SearchHit.Saf(termuxTreeUri, pair.first, pair.second, au.score, au.snippet, au.timeMs)
                                }
                            }
                            if (qVec != null && safByKey.isNotEmpty()) {
                                for (ah in SemanticVecDb.get(appCtx).searchByVector(qVec, "saf:", 40)) {
                                    val pair = safByKey[ah.path] ?: continue
                                    val (it, rel) = pair
                                    val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                    val prev = combined[ah.path] as? SearchHit.Saf
                                    combined[ah.path] = prev?.copy(
                                        score = prev.score + aiSc,
                                        matchSnippet = prev.matchSnippet ?: ah.badge,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                    ) ?: SearchHit.Saf(termuxTreeUri, it, rel, aiSc, ah.badge, ah.timeMs)
                                }
                            }
                            safHitsCnt = combined.values.count { it is SearchHit.Saf }
                        }

                        // 3. Vung sau Android/data + obb (neu tram dang song)
                        var deepHitsCnt = 0
                        val deepAlive = DeepBridgeClient.currentStatus().connected
                        if (deepAlive) {
                            var deepSnap = UnifiedIndexSync.currentDeepEntries()
                            if (deepSnap.isEmpty()) {
                                val (scanned, _) = UnifiedIndexSync.scanDeepSnapshot()
                                if (scanned.isNotEmpty()) {
                                    UnifiedIndexSync.updateDeepSnapshot(scanned)
                                    deepSnap = scanned
                                }
                            }
                            val deepByKey = HashMap<String, DeepItem>(minOf(deepSnap.size * 2, 16_384))
                            for (de in deepSnap) {
                                if (seqRef.get() != mySeq) return@execute
                                if (!showHidden && de.name.startsWith(".")) continue
                                val ext = if (de.isDir) "" else de.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                if (!passesFilterExt(ext, de.isDir, de.size, de.lastModified, filter, sevenDaysAgo)) continue
                                if (!passesSmartConstraints(ext, de.isDir, de.size, parsed)) continue
                                val item = DeepItem(de.path, de.name, de.isDir, de.size, de.lastModified, true, true)
                                if (!de.isDir && (needFts || needOcr || qVec != null)) deepByKey["deep:${de.path}"] = item
                                val sc = matchScoreSmart(de.name, de.normName, normalizeVietnamese(de.parent.substringAfterLast('/')), parsed)
                                if (sc >= 0) {
                                    val h = SearchHit.Deep(item, sc + 100)
                                    combined[h.key] = h
                                }
                            }
                            if (needFts && deepByKey.isNotEmpty()) {
                                for (fh in ContentFtsDb.get(appCtx).searchContent(parsed.includeTokens, "deep:", 160, parsed.phrases, parsed.excludeTokens)) {
                                    val it = deepByKey[fh.path] ?: continue
                                    val prev = combined[fh.path] as? SearchHit.Deep
                                    combined[fh.path] = prev?.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = prev.matchSnippet ?: fh.snippet)
                                        ?: SearchHit.Deep(it, fh.score, fh.snippet)
                                }
                            }
                            if (needOcr && deepByKey.isNotEmpty()) {
                                for (oh in MediaOcrDb.get(appCtx).searchMedia(parsed.includeTokens, "deep:", searchImages, searchVideos, 160, parsed.phrases, parsed.excludeTokens)) {
                                    val it = deepByKey[oh.path] ?: continue
                                    val prev = combined[oh.path] as? SearchHit.Deep
                                    combined[oh.path] = prev?.copy(
                                        score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                        matchSnippet = prev.matchSnippet ?: oh.snippet,
                                        matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                    ) ?: SearchHit.Deep(it, oh.score, oh.snippet, oh.timeMs)
                                }
                            }
                            if (needAudio && deepByKey.isNotEmpty()) {
                                for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, "deep:", 80, parsed.phrases, parsed.excludeTokens)) {
                                    val it = deepByKey[au.path] ?: continue
                                    val prev = combined[au.path] as? SearchHit.Deep
                                    combined[au.path] = prev?.copy(
                                        score = prev.score + (au.score / 2).coerceAtLeast(45),
                                        matchSnippet = prev.matchSnippet ?: au.snippet,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else au.timeMs
                                    ) ?: SearchHit.Deep(it, au.score, au.snippet, au.timeMs)
                                }
                            }
                            if (qVec != null && deepByKey.isNotEmpty()) {
                                for (ah in SemanticVecDb.get(appCtx).searchByVector(qVec, "deep:", 40)) {
                                    val it = deepByKey[ah.path] ?: continue
                                    val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                    val prev = combined[ah.path] as? SearchHit.Deep
                                    combined[ah.path] = prev?.copy(
                                        score = prev.score + aiSc,
                                        matchSnippet = prev.matchSnippet ?: ah.badge,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                    ) ?: SearchHit.Deep(it, aiSc, ah.badge, ah.timeMs)
                                }
                            }
                            deepHitsCnt = combined.values.count { it is SearchHit.Deep }
                        }

                        val sorted = combined.values
                            .sortedWith(compareByDescending<SearchHit> { it.score }.thenByDescending { it.lastModified })
                            .take(maxResults)
                        val zoneSummary = buildList {
                            add("Máy $localHitsCnt")
                            if (termuxTreeUri != null) add("Termux $safHitsCnt")
                            if (deepAlive) add("Sâu $deepHitsCnt") else add("Sâu: tắt")
                        }.joinToString(" • ")
                        postDone(sorted, "3 vùng: ${sorted.size} kq ($zoneSummary) • ${System.currentTimeMillis() - t0}ms$aiNote")
                    }

                    SearchScope.TARGETS -> {
                        val effectiveTargets = if (targets.isNotEmpty()) targets else listOf(SearchTarget.LocalPath(localStartDir.path, true))
                        val combined = LinkedHashMap<String, SearchHit>(256)
                        val needFts = searchContent && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needOcr = (searchImages || searchVideos) && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needAudio = searchAudio && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needAi = searchAi && aiQueryText.length >= 2 && Siglip2Engine.isModelReady()
                        val qVec = if (needAi) Siglip2Engine.encodeText(aiQueryText) else null
                        val aiNote = when {
                            searchAi && aiQueryText.length >= 2 && !Siglip2Engine.isModelReady() -> " • Thiếu mô hình AI"
                            needAi && qVec == null -> " • Lỗi AI: ${Siglip2Engine.lastError ?: "vector"}"
                            else -> ""
                        }

                        val localDirTargets = effectiveTargets.filterIsInstance<SearchTarget.LocalPath>().filter { it.isDir }.map { it.path.trimEnd('/') + "/" }
                        val localFileTargets = effectiveTargets.filterIsInstance<SearchTarget.LocalPath>().filter { !it.isDir }.map { it.path }.toHashSet()
                        val mediaFolderTargets = effectiveTargets.filterIsInstance<SearchTarget.MediaGroup>().filter { it.folderPath != null }
                        val mediaAllExts = HashSet<String>()
                        for (mg in effectiveTargets.filterIsInstance<SearchTarget.MediaGroup>()) {
                            if (mg.folderPath == null) mediaAllExts.addAll(mg.category.exts)
                        }
                        val safTargets = effectiveTargets.filterIsInstance<SearchTarget.SafPath>()
                        val deepTargets = effectiveTargets.filterIsInstance<SearchTarget.DeepPath>()

                        fun matchesLocalTarget(path: String, ext: String, isDir: Boolean): Boolean {
                            if (path in localFileTargets) return true
                            for (dp in localDirTargets) if (path.startsWith(dp)) return true
                            if (!isDir && mediaAllExts.isNotEmpty() && ext in mediaAllExts) return true
                            if (!isDir && mediaFolderTargets.isNotEmpty()) {
                                for (mf in mediaFolderTargets) {
                                    val fp = mf.folderPath!!.trimEnd('/') + "/"
                                    if (path.startsWith(fp) && ext in mf.category.exts) return true
                                }
                            }
                            return false
                        }

                        val needLocalScan = localDirTargets.isNotEmpty() || localFileTargets.isNotEmpty() || mediaFolderTargets.isNotEmpty() || mediaAllExts.isNotEmpty()
                        if (needLocalScan) {
                            RamFileIndex.ensureLoadedFromDisk(appCtx)
                            val rootPrefix = rootLocalDir.path.trimEnd('/') + "/"
                            for (e in RamFileIndex.currentEntries()) {
                                if (seqRef.get() != mySeq) return@execute
                                if (!showHidden && e.name.startsWith(".")) continue
                                if (!matchesLocalTarget(e.path, e.ext, e.isDir)) continue
                                if (!passesFilterExt(e.ext, e.isDir, e.size, e.lastModified, filter, sevenDaysAgo)) continue
                                if (!passesSmartConstraints(e.ext, e.isDir, e.size, parsed)) continue
                                val sc = matchScoreSmart(e.name, e.normName, normalizeVietnamese(e.path.substringBeforeLast('/').substringAfterLast('/')), parsed)
                                if (sc < 0) continue
                                val fi = FileItem(File(e.path), e.name, e.path, e.isDir, e.size, e.lastModified)
                                val h = SearchHit.Local(fi, sc + 100, null)
                                combined[h.key] = h
                            }
                            if (needFts) {
                                for (fh in ContentFtsDb.get(appCtx).searchContent(parsed.includeTokens, rootPrefix, 250, parsed.phrases, parsed.excludeTokens)) {
                                    if (seqRef.get() != mySeq) return@execute
                                    val f = File(fh.path)
                                    val name = f.name
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    if (!matchesLocalTarget(fh.path, ext, false)) continue
                                    val k = "local:${fh.path}"
                                    val prev = combined[k] as? SearchHit.Local
                                    if (prev != null) {
                                        combined[k] = prev.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = fh.snippet)
                                    } else {
                                        if (!f.exists() || (!showHidden && name.startsWith("."))) continue
                                        val fLen = f.length(); val fMod = f.lastModified()
                                        if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                        if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                        combined[k] = SearchHit.Local(FileItem(f, name, fh.path, false, fLen, fMod), fh.score, fh.snippet)
                                    }
                                }
                            }
                            if (needOcr) {
                                for (oh in MediaOcrDb.get(appCtx).searchMedia(parsed.includeTokens, rootPrefix, searchImages, searchVideos, 250, parsed.phrases, parsed.excludeTokens)) {
                                    if (seqRef.get() != mySeq) return@execute
                                    val f = File(oh.path)
                                    val name = f.name
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    if (!matchesLocalTarget(oh.path, ext, false)) continue
                                    val k = "local:${oh.path}"
                                    val prev = combined[k] as? SearchHit.Local
                                    if (prev != null) {
                                        combined[k] = prev.copy(
                                            score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                            matchSnippet = prev.matchSnippet ?: oh.snippet,
                                            matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                        )
                                    } else {
                                        if (!f.exists() || (!showHidden && name.startsWith("."))) continue
                                        val fLen = f.length(); val fMod = f.lastModified()
                                        if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                        if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                        combined[k] = SearchHit.Local(FileItem(f, name, oh.path, false, fLen, fMod), oh.score, oh.snippet, oh.timeMs)
                                    }
                                }
                            }
                            if (needAudio) {
                                for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, rootPrefix, 120, parsed.phrases, parsed.excludeTokens)) {
                                    if (seqRef.get() != mySeq) return@execute
                                    val f = File(au.path)
                                    val name = f.name
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    if (!matchesLocalTarget(au.path, ext, false)) continue
                                    val k = "local:${au.path}"
                                    val prev = combined[k] as? SearchHit.Local
                                    if (prev != null) {
                                        combined[k] = prev.copy(
                                            score = prev.score + (au.score / 2).coerceAtLeast(45),
                                            matchSnippet = prev.matchSnippet ?: au.snippet,
                                            matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else au.timeMs
                                        )
                                    } else {
                                        if (!f.exists() || (!showHidden && name.startsWith("."))) continue
                                        val fLen = f.length(); val fMod = f.lastModified()
                                        if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                        if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                        combined[k] = SearchHit.Local(FileItem(f, name, au.path, false, fLen, fMod), au.score, au.snippet, au.timeMs)
                                    }
                                }
                            }
                            if (qVec != null) {
                                for (ah in SemanticVecDb.get(appCtx).searchByVector(qVec, rootPrefix, 80)) {
                                    if (seqRef.get() != mySeq) return@execute
                                    val f = File(ah.path)
                                    val name = f.name
                                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    if (!matchesLocalTarget(ah.path, ext, false)) continue
                                    val k = "local:${ah.path}"
                                    val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                    val prev = combined[k] as? SearchHit.Local
                                    if (prev != null) {
                                        combined[k] = prev.copy(
                                            score = prev.score + aiSc,
                                            matchSnippet = prev.matchSnippet ?: ah.badge,
                                            matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                        )
                                    } else {
                                        if (!f.exists() || (!showHidden && name.startsWith("."))) continue
                                        val fLen = f.length(); val fMod = f.lastModified()
                                        if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                        if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                        combined[k] = SearchHit.Local(FileItem(f, name, ah.path, false, fLen, fMod), aiSc, ah.badge, ah.timeMs)
                                    }
                                }
                            }
                        }

                        val needSafScan = (safTargets.isNotEmpty() || mediaAllExts.isNotEmpty()) && (termuxTreeUri != null || safTargets.isNotEmpty())
                        if (needSafScan) {
                            val tUri = termuxTreeUri ?: safTargets.firstOrNull()?.treeUri
                            if (tUri != null) {
                                var safSnap = UnifiedIndexSync.currentSafEntries()
                                if (safSnap.isEmpty()) {
                                    val (scanned, _) = UnifiedIndexSync.scanSafSnapshot(appCtx, tUri, maxEntries = 25_000, timeoutMs = 8_000L)
                                    if (scanned.isNotEmpty()) {
                                        UnifiedIndexSync.updateSafSnapshot(scanned)
                                        safSnap = scanned
                                    }
                                }
                                fun matchesSaf(docId: String, ext: String, isDir: Boolean): Boolean {
                                    if (!isDir && mediaAllExts.isNotEmpty() && ext in mediaAllExts) return true
                                    for (st in safTargets) {
                                        if (docId == st.docId) return true
                                        if (st.isDir && docId.startsWith(st.docId.trimEnd('/') + "/")) return true
                                    }
                                    return false
                                }
                                val safByKey = HashMap<String, Pair<SafItem, String>>(256)
                                for (se in safSnap) {
                                    if (seqRef.get() != mySeq) return@execute
                                    if (!showHidden && (se.name.startsWith(".") || se.relPath.contains("/."))) continue
                                    val ext = if (se.isDir) "" else se.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    if (!matchesSaf(se.docId, ext, se.isDir)) continue
                                    if (!passesFilterExt(ext, se.isDir, se.size, se.lastModified, filter, sevenDaysAgo)) continue
                                    if (!passesSmartConstraints(ext, se.isDir, se.size, parsed)) continue
                                    val docUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tUri, se.docId)
                                    val mime = if (se.isDir) android.provider.DocumentsContract.Document.MIME_TYPE_DIR else ""
                                    val item = SafItem(docId = se.docId, uri = docUri, name = se.name, mimeType = mime, isDir = se.isDir, size = se.size, lastModified = se.lastModified, parentDocumentId = se.parentDocId)
                                    if (!se.isDir && (needFts || needOcr || qVec != null)) safByKey["saf:${se.docId}"] = item to se.relPath
                                    val sc = matchScoreSmart(se.name, se.normName, normalizeVietnamese(se.relPath), parsed)
                                    if (sc >= 0) combined["saf:${se.docId}"] = SearchHit.Saf(tUri, item, se.relPath, sc + 100)
                                }
                                if (needFts && safByKey.isNotEmpty()) {
                                    for (fh in ContentFtsDb.get(appCtx).searchContent(parsed.includeTokens, "saf:", 160, parsed.phrases, parsed.excludeTokens)) {
                                        val pair = safByKey[fh.path] ?: continue
                                        val prev = combined[fh.path] as? SearchHit.Saf
                                        combined[fh.path] = prev?.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = prev.matchSnippet ?: fh.snippet)
                                            ?: SearchHit.Saf(tUri, pair.first, pair.second, fh.score, fh.snippet)
                                    }
                                }
                                if (needOcr && safByKey.isNotEmpty()) {
                                    for (oh in MediaOcrDb.get(appCtx).searchMedia(parsed.includeTokens, "saf:", searchImages, searchVideos, 160, parsed.phrases, parsed.excludeTokens)) {
                                        val pair = safByKey[oh.path] ?: continue
                                        val prev = combined[oh.path] as? SearchHit.Saf
                                        combined[oh.path] = prev?.copy(
                                            score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                            matchSnippet = prev.matchSnippet ?: oh.snippet,
                                            matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                        ) ?: SearchHit.Saf(tUri, pair.first, pair.second, oh.score, oh.snippet, oh.timeMs)
                                    }
                                }
                                if (qVec != null && safByKey.isNotEmpty()) {
                                    for (ah in SemanticVecDb.get(appCtx).searchByVector(qVec, "saf:", 40)) {
                                        val pair = safByKey[ah.path] ?: continue
                                        val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                        val prev = combined[ah.path] as? SearchHit.Saf
                                        combined[ah.path] = prev?.copy(
                                            score = prev.score + aiSc,
                                            matchSnippet = prev.matchSnippet ?: ah.badge,
                                            matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                        ) ?: SearchHit.Saf(tUri, pair.first, pair.second, aiSc, ah.badge, ah.timeMs)
                                    }
                                }
                            }
                        }

                        val needDeepScan = (deepTargets.isNotEmpty() || mediaAllExts.isNotEmpty()) && DeepBridgeClient.currentStatus().connected
                        if (needDeepScan) {
                            var deepSnap = UnifiedIndexSync.currentDeepEntries()
                            if (deepSnap.isEmpty()) {
                                val (scanned, _) = UnifiedIndexSync.scanDeepSnapshot()
                                if (scanned.isNotEmpty()) {
                                    UnifiedIndexSync.updateDeepSnapshot(scanned)
                                    deepSnap = scanned
                                }
                            }
                            fun matchesDeep(path: String, ext: String, isDir: Boolean): Boolean {
                                if (!isDir && mediaAllExts.isNotEmpty() && ext in mediaAllExts) return true
                                for (dt in deepTargets) {
                                    if (path == dt.path) return true
                                    if (dt.isDir && path.startsWith(dt.path.trimEnd('/') + "/")) return true
                                }
                                return false
                            }
                            val deepByKey = HashMap<String, DeepItem>(256)
                            for (de in deepSnap) {
                                if (seqRef.get() != mySeq) return@execute
                                if (!showHidden && de.name.startsWith(".")) continue
                                val ext = if (de.isDir) "" else de.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                if (!matchesDeep(de.path, ext, de.isDir)) continue
                                if (!passesFilterExt(ext, de.isDir, de.size, de.lastModified, filter, sevenDaysAgo)) continue
                                if (!passesSmartConstraints(ext, de.isDir, de.size, parsed)) continue
                                val item = DeepItem(de.path, de.name, de.isDir, de.size, de.lastModified, true, true)
                                if (!de.isDir && (needFts || needOcr || qVec != null)) deepByKey["deep:${de.path}"] = item
                                val sc = matchScoreSmart(de.name, de.normName, normalizeVietnamese(de.parent.substringAfterLast('/')), parsed)
                                if (sc >= 0) combined["deep:${de.path}"] = SearchHit.Deep(item, sc + 100)
                            }
                            if (needFts && deepByKey.isNotEmpty()) {
                                for (fh in ContentFtsDb.get(appCtx).searchContent(parsed.includeTokens, "deep:", 160, parsed.phrases, parsed.excludeTokens)) {
                                    val it = deepByKey[fh.path] ?: continue
                                    val prev = combined[fh.path] as? SearchHit.Deep
                                    combined[fh.path] = prev?.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = prev.matchSnippet ?: fh.snippet)
                                        ?: SearchHit.Deep(it, fh.score, fh.snippet)
                                }
                            }
                            if (needOcr && deepByKey.isNotEmpty()) {
                                for (oh in MediaOcrDb.get(appCtx).searchMedia(parsed.includeTokens, "deep:", searchImages, searchVideos, 160, parsed.phrases, parsed.excludeTokens)) {
                                    val it = deepByKey[oh.path] ?: continue
                                    val prev = combined[oh.path] as? SearchHit.Deep
                                    combined[oh.path] = prev?.copy(
                                        score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                        matchSnippet = prev.matchSnippet ?: oh.snippet,
                                        matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                    ) ?: SearchHit.Deep(it, oh.score, oh.snippet, oh.timeMs)
                                }
                            }
                            if (needAudio && deepByKey.isNotEmpty()) {
                                for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, "deep:", 80, parsed.phrases, parsed.excludeTokens)) {
                                    val it = deepByKey[au.path] ?: continue
                                    val prev = combined[au.path] as? SearchHit.Deep
                                    combined[au.path] = prev?.copy(
                                        score = prev.score + (au.score / 2).coerceAtLeast(45),
                                        matchSnippet = prev.matchSnippet ?: au.snippet,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else au.timeMs
                                    ) ?: SearchHit.Deep(it, au.score, au.snippet, au.timeMs)
                                }
                            }
                            if (qVec != null && deepByKey.isNotEmpty()) {
                                for (ah in SemanticVecDb.get(appCtx).searchByVector(qVec, "deep:", 40)) {
                                    val it = deepByKey[ah.path] ?: continue
                                    val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                    val prev = combined[ah.path] as? SearchHit.Deep
                                    combined[ah.path] = prev?.copy(
                                        score = prev.score + aiSc,
                                        matchSnippet = prev.matchSnippet ?: ah.badge,
                                        matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                    ) ?: SearchHit.Deep(it, aiSc, ah.badge, ah.timeMs)
                                }
                            }
                        }

                        val sorted = combined.values
                            .sortedWith(compareByDescending<SearchHit> { it.score }.thenByDescending { it.lastModified })
                            .take(maxResults)
                        postDone(sorted, "🎯 ${effectiveTargets.size} đích: ${sorted.size} kết quả (${System.currentTimeMillis() - t0}ms)$aiNote")
                    }

                    SearchScope.LOCAL_ALL -> {
                        RamFileIndex.ensureLoadedFromDisk(appCtx)
                        val prefix: String? = null
                        // Co lap du lieu SQLite cho Bo nho may, khong lan saf: va deep:
                        val localDbPrefix = rootLocalDir.path.trimEnd('/') + "/"

                        fun queryRamAndFts(statusTail: String, isFinal: Boolean, allowFastPhase: Boolean = true) {
                            if (seqRef.get() != mySeq) return
                            val qStart = System.currentTimeMillis()
                            val entries = RamFileIndex.currentEntries()
                            val hitMap = LinkedHashMap<String, SearchHit.Local>(256)

                            // A. Loc ten tep toan mang RAM (zero-alloc + cache thu muc cha -> ~15-30ms cho 90k muc)
                            val needParentNorm = parsed.includeTokens.size > 1 || parsed.excludeTokens.isNotEmpty() || parsed.phrases.isNotEmpty()
                            val parentNormCache = if (needParentNorm) HashMap<String, String>(2048) else null
                            for (e in entries) {
                                if (seqRef.get() != mySeq) return
                                if (!showHidden && e.isHidden) continue
                                if (prefix != null && !e.path.startsWith(prefix)) continue
                                if (!passesFilterExt(e.ext, e.isDir, e.size, e.lastModified, filter, sevenDaysAgo)) continue
                                if (!passesSmartConstraints(e.ext, e.isDir, e.size, parsed)) continue
                                val normParent = if (parentNormCache != null) {
                                    parentNormCache.getOrPut(e.parent) { normalizeVietnamese(e.parent.substringAfterLast('/')) }
                                } else ""
                                val sc = matchScoreSmart(e.name, e.normName, normParent, parsed)
                                if (sc < 0) continue
                                val fi = FileItem(File(e.path), e.name, e.path, e.isDir, e.size, e.lastModified)
                                hitMap[e.path] = SearchHit.Local(fi, sc + 100, null)
                            }

                            // B. Neu bat cong tac "Trong tep" va co tu khoa -> tra SQLite FTS4 2 tang co cham diem
                            if (searchContent && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())) {
                                val ftsHits = ContentFtsDb.get(appCtx).searchContent(
                                    tokens = parsed.includeTokens,
                                    pathPrefix = localDbPrefix,
                                    limit = 250,
                                    phrases = parsed.phrases,
                                    excludeTokens = parsed.excludeTokens
                                )
                                for (fh in ftsHits) {
                                    if (seqRef.get() != mySeq) return
                                    val p = fh.path
                                    val existing = hitMap[p]
                                    if (existing != null) {
                                        hitMap[p] = existing.copy(
                                            score = existing.score + (fh.score / 2).coerceAtLeast(35),
                                            matchSnippet = fh.snippet
                                        )
                                    } else {
                                        val f = File(p)
                                        if (!f.exists()) continue
                                        val name = f.name
                                        if (!showHidden && name.startsWith(".")) continue
                                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                        val fLen = f.length()
                                        val fMod = f.lastModified()
                                        if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                        if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                        if (parsed.excludeTokens.isNotEmpty()) {
                                            val nName = normalizeVietnamese(name)
                                            if (parsed.excludeTokens.any { nName.contains(it) }) continue
                                        }
                                        val fi = FileItem(f, name, p, false, fLen, fMod)
                                        hitMap[p] = SearchHit.Local(fi, fh.score, fh.snippet)
                                    }
                                }
                            }

                            // C. Neu bat cong tac "Trong anh" hoac "Trong video" -> tra kho OCR/EXIF FTS4 2 tang co cham diem
                            if ((searchImages || searchVideos) && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())) {
                                val ocrHits = MediaOcrDb.get(appCtx).searchMedia(
                                    tokens = parsed.includeTokens,
                                    pathPrefix = localDbPrefix,
                                    includeImages = searchImages,
                                    includeVideos = searchVideos,
                                    limit = 250,
                                    phrases = parsed.phrases,
                                    excludeTokens = parsed.excludeTokens
                                )
                                for (oh in ocrHits) {
                                    if (seqRef.get() != mySeq) return
                                    val p = oh.path
                                    val existing = hitMap[p]
                                    if (existing != null) {
                                        hitMap[p] = existing.copy(
                                            score = existing.score + (oh.score / 2).coerceAtLeast(40),
                                            matchSnippet = existing.matchSnippet ?: oh.snippet,
                                            matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else existing.matchTimeMs
                                        )
                                    } else {
                                        val f = File(p)
                                        if (!f.exists()) continue
                                        val name = f.name
                                        if (!showHidden && name.startsWith(".")) continue
                                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                        val fLen = f.length()
                                        val fMod = f.lastModified()
                                        if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                        if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                        if (parsed.excludeTokens.isNotEmpty()) {
                                            val nName = normalizeVietnamese(name)
                                            if (parsed.excludeTokens.any { nName.contains(it) }) continue
                                        }
                                        val fi = FileItem(f, name, p, false, fLen, fMod)
                                        hitMap[p] = SearchHit.Local(fi, oh.score, oh.snippet, oh.timeMs)
                                    }
                                }
                            }

                            // C2. Neu bat cong tac "AI Am thanh" -> tra loi noi / loi hat + the nhac tu AudioAsrDb
                            if (searchAudio && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())) {
                                for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, localDbPrefix, 120, parsed.phrases, parsed.excludeTokens)) {
                                    if (seqRef.get() != mySeq) return
                                    val p = au.path
                                    val existing = hitMap[p]
                                    if (existing != null) {
                                        hitMap[p] = existing.copy(
                                            score = existing.score + (au.score / 2).coerceAtLeast(45),
                                            matchSnippet = existing.matchSnippet ?: au.snippet,
                                            matchTimeMs = if (existing.matchTimeMs > 0L) existing.matchTimeMs else au.timeMs
                                        )
                                    } else {
                                        val f = File(p)
                                        if (!f.exists()) continue
                                        val name = f.name
                                        if (!showHidden && name.startsWith(".")) continue
                                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                        val fLen = f.length(); val fMod = f.lastModified()
                                        if (!passesFilterExt(ext, false, fLen, fMod, filter, sevenDaysAgo)) continue
                                        if (!passesSmartConstraints(ext, false, fLen, parsed)) continue
                                        hitMap[p] = SearchHit.Local(FileItem(f, name, p, false, fLen, fMod), au.score, au.snippet, au.timeMs)
                                    }
                                }
                            }

                            // D. Neu bat cong tac "AI Anh/Video" -> nha ket qua Ten/FTS/OCR tuc thi truoc, roi chay AI tron vao
                            var aiNote = ""
                            if (searchAi && aiQueryText.length >= 2) {
                                if (!Siglip2Engine.isModelReady()) {
                                    aiNote = " • Chưa có mô hình AI tại /LocalFM/models/siglip2/"
                                } else {
                                    if (allowFastPhase && !Siglip2Engine.isQueryCached(aiQueryText)) {
                                        val fastSorted = hitMap.values
                                            .sortedWith(compareByDescending<SearchHit.Local> { it.score }.thenByDescending { it.lastModified })
                                            .take(maxResults)
                                        val fastMs = (System.currentTimeMillis() - qStart).coerceAtLeast(1L)
                                        postPartial(fastSorted, "${fastSorted.size} kết quả (${fastMs}ms) • đang chạy AI...")
                                    }
                                    val qVec = Siglip2Engine.encodeText(aiQueryText)
                                    if (qVec == null) {
                                        aiNote = " • Lỗi AI: ${Siglip2Engine.lastError ?: "không tạo được vector câu tìm"}"
                                    } else {
                                        val isNaturalPhrase = aiQueryText.split(wsSplitRegex).size >= 3
                                        val aiHits = SemanticVecDb.get(appCtx).searchByVector(qVec, localDbPrefix, topK = 60)
                                        for (ah in aiHits) {
                                            if (seqRef.get() != mySeq) return
                                            val p = ah.path
                                            val aiScore = if (isNaturalPhrase) {
                                                (ah.similarity * 950f).toInt().coerceIn(50, 220)
                                            } else {
                                                (ah.similarity * 550f).toInt().coerceIn(35, 140)
                                            }
                                            val existing = hitMap[p]
                                            if (existing != null) {
                                                hitMap[p] = existing.copy(
                                                    score = existing.score + aiScore,
                                                    matchSnippet = existing.matchSnippet ?: ah.badge,
                                                    matchTimeMs = if (existing.matchTimeMs > 0L) existing.matchTimeMs else ah.timeMs
                                                )
                                            } else {
                                                val f = File(p)
                                                if (!f.exists()) continue
                                                val name = f.name
                                                if (!showHidden && name.startsWith(".")) continue
                                                if (!passesFilter(name, false, f.length(), f.lastModified(), filter, sevenDaysAgo)) continue
                                                val fi = FileItem(f, name, p, false, f.length(), f.lastModified())
                                                hitMap[p] = SearchHit.Local(fi, aiScore, ah.badge, ah.timeMs)
                                            }
                                        }
                                    }
                                }
                            }

                            val sorted = hitMap.values
                                .sortedWith(compareByDescending<SearchHit.Local> { it.score }.thenByDescending { it.lastModified })
                                .take(maxResults)
                            val ms = (System.currentTimeMillis() - qStart).coerceAtLeast(1L)
                            val label = "${sorted.size} kết quả (${ms}ms • ${entries.size} mục RAM)$statusTail$aiNote"
                            if (isFinal) postDone(sorted, label) else postPartial(sorted, label)
                        }

                        fun kickDeepIndexers() {
                            val entriesNow = RamFileIndex.currentEntries()
                            val needDoc = searchContent && tokens.isNotEmpty()
                            val needMedia = (searchImages || searchVideos) && tokens.isNotEmpty()
                            val needAi = searchAi && aiQueryText.length >= 2 && Siglip2Engine.isModelReady()

                            val docDone = java.util.concurrent.atomic.AtomicBoolean(!needDoc)
                            val mediaDone = java.util.concurrent.atomic.AtomicBoolean(!needMedia)
                            val aiDone = java.util.concurrent.atomic.AtomicBoolean(!needAi)
                            fun allDone(): Boolean = docDone.get() && mediaDone.get() && aiDone.get()

                            if (!needDoc && !needMedia && !needAi) {
                                queryRamAndFts("", true, allowFastPhase = false)
                                return
                            }

                            if (needDoc) {
                                ContentIndexer.indexMissingAsync(
                                    context = appCtx,
                                    entries = entriesNow,
                                    onProgress = { d, tot ->
                                        if (seqRef.get() != mySeq) return@indexMissingAsync
                                        if (tot == 0 || d >= tot) {
                                            docDone.set(true)
                                            val ftsCnt = ContentFtsDb.get(appCtx).indexedCount()
                                            queryRamAndFts(" • FTS $ftsCnt tệp", allDone(), allowFastPhase = false)
                                        } else {
                                            queryRamAndFts(" • đọc tệp $d/$tot...", false, allowFastPhase = false)
                                        }
                                    },
                                    onBatchCommitted = {
                                        if (seqRef.get() == mySeq) queryRamAndFts(" • đang cập nhật FTS tệp...", false, allowFastPhase = false)
                                    }
                                )
                            }
                            if (needMedia) {
                                MediaOcrIndexer.indexMissingAsync(
                                    context = appCtx,
                                    entries = entriesNow,
                                    includeImages = searchImages,
                                    includeVideos = searchVideos,
                                    onProgress = { d, tot ->
                                        if (seqRef.get() != mySeq) return@indexMissingAsync
                                        if (tot == 0 || d >= tot) {
                                            mediaDone.set(true)
                                            val db = MediaOcrDb.get(appCtx)
                                            val imgC = db.countByKind(MediaOcrDb.KIND_IMAGE)
                                            val vidC = db.countByKind(MediaOcrDb.KIND_VIDEO)
                                            queryRamAndFts(" • OCR $imgC ảnh/$vidC video", allDone(), allowFastPhase = false)
                                        } else {
                                            queryRamAndFts(" • soi OCR $d/$tot...", false, allowFastPhase = false)
                                        }
                                    },
                                    onBatchCommitted = {
                                        if (seqRef.get() == mySeq) queryRamAndFts(" • đang cập nhật OCR...", false, allowFastPhase = false)
                                    }
                                )
                            }
                            if (needAi) {
                                var lastAiUiMs = 0L
                                SemanticIndexer.indexMissingAsync(
                                    context = appCtx,
                                    entries = entriesNow,
                                    onProgress = { d, tot ->
                                        if (seqRef.get() != mySeq) return@indexMissingAsync
                                        if (tot == 0 || d >= tot) {
                                            aiDone.set(true)
                                            val aiCnt = SemanticVecDb.get(appCtx).indexedCount()
                                            queryRamAndFts(" • AI $aiCnt ảnh/video", allDone(), allowFastPhase = false)
                                        }
                                    },
                                    onBatchCommitted = {
                                        val now = System.currentTimeMillis()
                                        if (seqRef.get() == mySeq && (now - lastAiUiMs) >= 1800L) {
                                            lastAiUiMs = now
                                            val st = SemanticIndexer.liveState()
                                            queryRamAndFts(" • AI học ${st.done}/${st.total}", false, allowFastPhase = false)
                                        }
                                    }
                                )
                            }
                        }

                        val needDeep = (searchContent || searchImages || searchVideos || searchAi) && tokens.isNotEmpty()
                        if (RamFileIndex.count() == 0) {
                            postPartial(emptyList(), "Đang dựng chỉ mục RAM 8 luồng lần đầu (~2–3 giây)...")
                            RamFileIndex.rebuildAsync(appCtx, rootLocalDir, force = true) { _, _ ->
                                if (seqRef.get() != mySeq) return@rebuildAsync
                                queryRamAndFts(if (needDeep) " • đang soi nội dung..." else "", !needDeep)
                                if (needDeep) kickDeepIndexers()
                            }
                        } else {
                            queryRamAndFts(if (needDeep) " • đang kiểm tệp/ảnh mới..." else "", !needDeep)
                            RamFileIndex.rebuildAsync(appCtx, rootLocalDir, force = false) { _, _ ->
                                if (seqRef.get() == mySeq && !needDeep) queryRamAndFts("", true)
                            }
                            if (needDeep) kickDeepIndexers()
                        }
                    }

                    SearchScope.TERMUX -> {
                        if (termuxTreeUri == null) {
                            postDone(emptyList(), "Chưa cấp quyền thư mục Termux ~/")
                            return@execute
                        }
                        val needDoc = searchContent && tokens.isNotEmpty()
                        val needOcrImg = searchImages && tokens.isNotEmpty()
                        val needOcrVid = searchVideos && tokens.isNotEmpty()
                        val needAudio = searchAudio && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needAi = searchAi && query.trim().length >= 2 && Siglip2Engine.isModelReady()
                        val qVec = if (needAi) Siglip2Engine.encodeText(query.trim()) else null
                        val aiErrNote = when {
                            searchAi && query.trim().length >= 2 && !Siglip2Engine.isModelReady() ->
                                " • Thiếu mô hình AI"
                            needAi && qVec == null ->
                                " • Lỗi AI: ${Siglip2Engine.lastError ?: "vector"}"
                            else -> ""
                        }

                        val hitMap = LinkedHashMap<String, SearchHit.Saf>(128)
                        val candidates = ArrayList<Pair<SafItem, String>>(256)
                        val rootDocId = TermuxSafOps.rootDocId(termuxTreeUri)
                        val startId = termuxStartDocId ?: rootDocId
                        val safSnap = UnifiedIndexSync.currentSafEntries()
                        var dirsScanned = 0
                        if (safSnap.isNotEmpty() && startId == rootDocId) {
                            for (se in safSnap) {
                                if (seqRef.get() != mySeq) return@execute
                                if (!showHidden && (se.name.startsWith(".") || se.relPath.contains("/."))) continue
                                val ext = if (se.isDir) "" else se.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                if (!passesFilterExt(ext, se.isDir, se.size, se.lastModified, filter, sevenDaysAgo)) continue
                                if (!passesSmartConstraints(ext, se.isDir, se.size, parsed)) continue
                                val docUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(termuxTreeUri, se.docId)
                                val mime = if (se.isDir) android.provider.DocumentsContract.Document.MIME_TYPE_DIR else ""
                                val item = SafItem(docId = se.docId, uri = docUri, name = se.name, mimeType = mime, isDir = se.isDir, size = se.size, lastModified = se.lastModified, parentDocumentId = se.parentDocId)
                                val sc = matchScoreSmart(se.name, se.normName, normalizeVietnamese(se.relPath), parsed)
                                if (sc >= 0) hitMap[se.docId] = SearchHit.Saf(termuxTreeUri, item, se.relPath, sc + 100)
                                if (!se.isDir && (needDoc || needOcrImg || needOcrVid || needAudio || (needAi && qVec != null))) {
                                    candidates.add(item to se.relPath)
                                }
                            }
                            dirsScanned = safSnap.size
                        } else {
                            val stack = ArrayDeque<Pair<String, String>>()
                            val captured = if (startId == rootDocId) ArrayList<SafCachedEntry>(1024) else null
                            stack.add(startId to "~")
                            while (stack.isNotEmpty() && dirsScanned < 450) {
                                if (seqRef.get() != mySeq) return@execute
                                val (docId, rel) = stack.removeFirst()
                                dirsScanned++
                                val children = TermuxSafOps.listChildren(
                                    appCtx, termuxTreeUri, docId, showHidden, SortOrder.NAME_ASC, computeDeepMtime = false
                                ).getOrDefault(emptyList())
                                for (it in children) {
                                    if (seqRef.get() != mySeq) return@execute
                                    if (docId == rootDocId && it.isDir && it.name == "storage") continue
                                    captured?.add(SafCachedEntry(it.docId, docId, it.name, it.isDir, it.size, it.lastModified, rel))
                                    val ext = if (it.isDir) "" else it.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    if (passesFilterExt(ext, it.isDir, it.size, it.lastModified, filter, sevenDaysAgo) &&
                                        passesSmartConstraints(ext, it.isDir, it.size, parsed)
                                    ) {
                                        val sc = matchScoreSmart(it.name, normalizeVietnamese(it.name), normalizeVietnamese(rel), parsed)
                                        if (sc >= 0) hitMap[it.docId] = SearchHit.Saf(termuxTreeUri, it, rel, sc + 100)
                                        if (!it.isDir && (needDoc || needOcrImg || needOcrVid || needAudio || (needAi && qVec != null))) {
                                            candidates.add(it to rel)
                                        }
                                    }
                                    if (it.isDir && stack.size < 650) {
                                        if (!showHidden && (it.name == "node_modules" || it.name == ".gradle" || it.name == ".git")) continue
                                        stack.addLast(it.docId to "$rel/${it.name}")
                                    }
                                }
                                if (dirsScanned % 12 == 0) {
                                    val part = hitMap.values.sortedWith(
                                        compareByDescending<SearchHit.Saf> { it.score }.thenByDescending { it.lastModified }
                                    ).take(maxResults)
                                    postPartial(part, "Termux ~/: ${part.size} kết quả ($dirsScanned thư mục)...")
                                }
                            }
                            if (captured != null && captured.isNotEmpty() && showHidden) {
                                UnifiedIndexSync.updateSafSnapshot(captured)
                            }
                        }

                        // Quet sau noi dung / OCR / Video / AI cho Termux (co cache SQLite theo tien to saf:)
                        if (candidates.isNotEmpty() && (needDoc || needOcrImg || needOcrVid || needAudio || (needAi && qVec != null))) {
                            val ftsDb = if (needDoc) ContentFtsDb.get(appCtx) else null
                            val ftsMeta = ftsDb?.loadMetaMap() ?: HashMap()
                            val ocrDb = if (needOcrImg || needOcrVid) MediaOcrDb.get(appCtx) else null
                            val ocrMeta = ocrDb?.loadMetaMap() ?: HashMap()
                            val vecDb = if (needAi && qVec != null) SemanticVecDb.get(appCtx) else null
                            val vecMeta = vecDb?.loadMetaMap() ?: HashMap()

                            val candByKey = HashMap<String, Pair<SafItem, String>>(candidates.size * 2)
                            for (pair in candidates) candByKey["saf:${pair.first.docId}"] = pair

                            fun mergeCachedResults(tail: String) {
                                if (ftsDb != null) {
                                    for (fh in ftsDb.searchContent(parsed.includeTokens, "saf:", 200, parsed.phrases, parsed.excludeTokens)) {
                                        val pair = candByKey[fh.path] ?: continue
                                        val (it, rel) = pair
                                        val prev = hitMap[it.docId]
                                        hitMap[it.docId] = if (prev != null) {
                                            prev.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = prev.matchSnippet ?: fh.snippet)
                                        } else {
                                            SearchHit.Saf(termuxTreeUri, it, rel, fh.score, fh.snippet)
                                        }
                                    }
                                }
                                if (ocrDb != null) {
                                    for (oh in ocrDb.searchMedia(parsed.includeTokens, "saf:", needOcrImg, needOcrVid, 200, parsed.phrases, parsed.excludeTokens)) {
                                        val pair = candByKey[oh.path] ?: continue
                                        val (it, rel) = pair
                                        val prev = hitMap[it.docId]
                                        hitMap[it.docId] = if (prev != null) {
                                            prev.copy(
                                                score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                                matchSnippet = prev.matchSnippet ?: oh.snippet,
                                                matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                            )
                                        } else {
                                            SearchHit.Saf(termuxTreeUri, it, rel, oh.score, oh.snippet, oh.timeMs)
                                        }
                                    }
                                }
                                if (needAudio) {
                                    for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, "saf:", 80, parsed.phrases, parsed.excludeTokens)) {
                                        val pair = candByKey[au.path] ?: continue
                                        val (it, rel) = pair
                                        val prev = hitMap[it.docId]
                                        hitMap[it.docId] = if (prev != null) {
                                            prev.copy(
                                                score = prev.score + (au.score / 2).coerceAtLeast(45),
                                                matchSnippet = prev.matchSnippet ?: au.snippet,
                                                matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else au.timeMs
                                            )
                                        } else {
                                            SearchHit.Saf(termuxTreeUri, it, rel, au.score, au.snippet, au.timeMs)
                                        }
                                    }
                                }
                                if (vecDb != null && qVec != null) {
                                    for (ah in vecDb.searchByVector(qVec, "saf:", 60)) {
                                        val pair = candByKey[ah.path] ?: continue
                                        val (it, rel) = pair
                                        val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                        val prev = hitMap[it.docId]
                                        hitMap[it.docId] = if (prev != null) {
                                            prev.copy(
                                                score = prev.score + aiSc,
                                                matchSnippet = prev.matchSnippet ?: ah.badge,
                                                matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                            )
                                        } else {
                                            SearchHit.Saf(termuxTreeUri, it, rel, aiSc, ah.badge, ah.timeMs)
                                        }
                                    }
                                }
                                val part = hitMap.values.sortedWith(
                                    compareByDescending<SearchHit.Saf> { it.score }.thenByDescending { it.lastModified }
                                ).take(maxResults)
                                postPartial(part, "Termux ~/: ${part.size} kết quả$tail$aiErrNote")
                            }

                            mergeCachedResults(" • đang soi sâu...")
                            val newFts = ArrayList<ContentFtsDb.FtsRecord>(16)
                            val newOcr = ArrayList<MediaOcrDb.MediaRecord>(8)
                            val newVec = ArrayList<SemanticVecDb.MediaVecRecord>(8)
                            var processed = 0
                            val totalCand = candidates.size

                            for ((it, _) in candidates) {
                                if (seqRef.get() != mySeq) return@execute
                                processed++
                                val ext = it.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                val dbKey = "saf:${it.docId}"

                                // 1. Doc noi dung tep
                                if (ftsDb != null && ContentIndexer.isIndexableExt(ext) && it.size in 1L..(8L * 1024L * 1024L)) {
                                    val prev = ftsMeta[dbKey]
                                    if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                        val rawText = extractTextFromUri(appCtx, it.uri, ext)
                                        val norm = if (rawText.isNotEmpty()) normalizeVietnamese(rawText) else ""
                                        newFts.add(
                                            ContentFtsDb.FtsRecord(
                                                path = dbKey,
                                                mtime = it.lastModified,
                                                size = it.size,
                                                normText = norm,
                                                rawText = rawText.take(250_000),
                                                ok = norm.isNotEmpty()
                                            )
                                        )
                                        if (newFts.size >= 10) {
                                            ftsDb.upsertBatch(ArrayList(newFts)); newFts.clear()
                                        }
                                    }
                                }

                                // 2. OCR anh & video
                                if (ocrDb != null) {
                                    if (needOcrImg && ext in imgExts && it.size in 4096L..(25L * 1024L * 1024L)) {
                                        val prev = ocrMeta[dbKey]
                                        if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                            val bmp = decodeBitmapFromUri(appCtx, it.uri, 1024)
                                            val txt = if (bmp != null) {
                                                try { MediaOcrIndexer.ocrBitmapQuick(bmp) } finally { bmp.recycle() }
                                            } else ""
                                            val norm = if (txt.isNotEmpty()) normalizeVietnamese(txt) else ""
                                            val segs = if (norm.isNotEmpty()) listOf(MediaOcrDb.FrameSegment(0L, norm, txt.take(30_000))) else emptyList()
                                            newOcr.add(MediaOcrDb.MediaRecord(dbKey, it.lastModified, it.size, MediaOcrDb.KIND_IMAGE, segs))
                                            if (newOcr.size >= 6) {
                                                ocrDb.upsertBatch(ArrayList(newOcr)); newOcr.clear()
                                            }
                                        }
                                    } else if (needOcrVid && ext in vidExts && it.size >= 8192L) {
                                        val prev = ocrMeta[dbKey]
                                        if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                            val segs = MediaOcrIndexer.extractVideoOcrSegments(appCtx, it.uri)
                                            newOcr.add(MediaOcrDb.MediaRecord(dbKey, it.lastModified, it.size, MediaOcrDb.KIND_VIDEO, segs))
                                            if (newOcr.size >= 3) {
                                                ocrDb.upsertBatch(ArrayList(newOcr)); newOcr.clear()
                                            }
                                        }
                                    }
                                }

                                // 3. AI Anh/Video SigLIP 2
                                if (vecDb != null && qVec != null) {
                                    val isImg = ext in imgExts && it.size in 8192L..(25L * 1024L * 1024L)
                                    val isVid = ext in vidExts && it.size >= 8192L
                                    if (isImg || isVid) {
                                        val prev = vecMeta[dbKey]
                                        if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                            val frames = if (isImg) {
                                                val bmp = decodeBitmapFromUri(appCtx, it.uri, 384)
                                                if (bmp != null) {
                                                    try {
                                                        val v = Siglip2Engine.encodeBitmap(bmp)
                                                        if (v != null) listOf(0L to v) else emptyList()
                                                    } finally { bmp.recycle() }
                                                } else emptyList()
                                            } else {
                                                Siglip2Engine.encodeVideoUriQuick(appCtx, it.uri)
                                            }
                                            newVec.add(
                                                SemanticVecDb.MediaVecRecord(
                                                    dbKey, it.lastModified, it.size,
                                                    if (isVid) SemanticVecDb.KIND_VIDEO else SemanticVecDb.KIND_IMAGE,
                                                    frames
                                                )
                                            )
                                            if (newVec.size >= 4) {
                                                vecDb.upsertBatch(ArrayList(newVec)); newVec.clear()
                                            }
                                        }
                                    }
                                }

                                if (processed % 15 == 0) {
                                    if (newFts.isNotEmpty()) { ftsDb?.upsertBatch(ArrayList(newFts)); newFts.clear() }
                                    if (newOcr.isNotEmpty()) { ocrDb?.upsertBatch(ArrayList(newOcr)); newOcr.clear() }
                                    if (newVec.isNotEmpty()) { vecDb?.upsertBatch(ArrayList(newVec)); newVec.clear() }
                                    mergeCachedResults(" • soi sâu $processed/$totalCand...")
                                }
                            }
                            if (newFts.isNotEmpty()) ftsDb?.upsertBatch(newFts)
                            if (newOcr.isNotEmpty()) ocrDb?.upsertBatch(newOcr)
                            if (newVec.isNotEmpty()) vecDb?.upsertBatch(newVec)
                            mergeCachedResults("")
                        }

                        val sorted = hitMap.values
                            .sortedWith(compareByDescending<SearchHit.Saf> { it.score }.thenByDescending { it.lastModified })
                            .take(maxResults)
                        postDone(sorted, "Termux ~/: ${sorted.size} kết quả (${System.currentTimeMillis() - t0}ms)$aiErrNote")
                    }

                    SearchScope.DEEP -> {
                        if (!DeepBridgeClient.currentStatus().connected) {
                            postDone(emptyList(), "Trạm phụ trợ Vùng sâu chưa kết nối")
                            return@execute
                        }
                        val needDoc = searchContent && tokens.isNotEmpty()
                        val needOcrImg = searchImages && tokens.isNotEmpty()
                        val needOcrVid = searchVideos && tokens.isNotEmpty()
                        val needAudio = searchAudio && (tokens.isNotEmpty() || parsed.phrases.isNotEmpty())
                        val needAi = searchAi && query.trim().length >= 2 && Siglip2Engine.isModelReady()
                        val qVec = if (needAi) Siglip2Engine.encodeText(query.trim()) else null
                        val aiErrNote = when {
                            searchAi && query.trim().length >= 2 && !Siglip2Engine.isModelReady() ->
                                " • Thiếu mô hình AI"
                            needAi && qVec == null ->
                                " • Lỗi AI: ${Siglip2Engine.lastError ?: "vector"}"
                            else -> ""
                        }

                        val hitMap = LinkedHashMap<String, SearchHit.Deep>(128)
                        val candidates = ArrayList<DeepItem>(256)
                        val baseDeep = deepStartDir.ifBlank { DeepBridgeProto.DEEP_DATA }.trimEnd('/')
                        val baseDeepPrefix = "$baseDeep/"
                        val deepSnap = UnifiedIndexSync.currentDeepEntries()
                        var dirsScanned = 0
                        if (deepSnap.isNotEmpty()) {
                            for (de in deepSnap) {
                                if (seqRef.get() != mySeq) return@execute
                                if (!de.path.startsWith(baseDeepPrefix)) continue
                                if (!showHidden && de.name.startsWith(".")) continue
                                val ext = if (de.isDir) "" else de.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                if (!passesFilterExt(ext, de.isDir, de.size, de.lastModified, filter, sevenDaysAgo)) continue
                                if (!passesSmartConstraints(ext, de.isDir, de.size, parsed)) continue
                                val item = DeepItem(de.path, de.name, de.isDir, de.size, de.lastModified, true, true)
                                val sc = matchScoreSmart(de.name, de.normName, normalizeVietnamese(de.parent.substringAfterLast('/')), parsed)
                                if (sc >= 0) hitMap[de.path] = SearchHit.Deep(item, sc + 100)
                                if (!de.isDir && (needDoc || needOcrImg || needOcrVid || needAudio || (needAi && qVec != null))) {
                                    candidates.add(item)
                                }
                            }
                            dirsScanned = deepSnap.size
                        } else {
                            val stack = ArrayDeque<String>()
                            stack.add(baseDeep)
                            while (stack.isNotEmpty() && dirsScanned < 400) {
                                if (seqRef.get() != mySeq) return@execute
                                val dir = stack.removeFirst()
                                dirsScanned++
                                val children = DeepBridgeClient.listDir(dir, showHidden, SortOrder.NAME_ASC, computeDeepMtime = false).getOrDefault(emptyList())
                                for (it in children) {
                                    if (seqRef.get() != mySeq) return@execute
                                    val ext = if (it.isDir) "" else it.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    if (passesFilterExt(ext, it.isDir, it.size, it.lastModified, filter, sevenDaysAgo) &&
                                        passesSmartConstraints(ext, it.isDir, it.size, parsed)
                                    ) {
                                        val sc = matchScoreSmart(it.name, normalizeVietnamese(it.name), normalizeVietnamese(dir.substringAfterLast('/')), parsed)
                                        if (sc >= 0) hitMap[it.path] = SearchHit.Deep(it, sc + 100)
                                        if (!it.isDir && (needDoc || needOcrImg || needOcrVid || needAudio || (needAi && qVec != null))) {
                                            candidates.add(it)
                                        }
                                    }
                                    if (it.isDir && stack.size < 550) {
                                        stack.addLast(it.path)
                                    }
                                }
                                if (dirsScanned % 15 == 0) {
                                    val part = hitMap.values.sortedWith(
                                        compareByDescending<SearchHit.Deep> { it.score }.thenByDescending { it.lastModified }
                                    ).take(maxResults)
                                    postPartial(part, "Vùng sâu: ${part.size} kết quả ($dirsScanned thư mục)...")
                                }
                            }
                        }

                        // Quet sau noi dung / OCR / Video / AI cho Vung sau (co cache SQLite theo tien to deep:)
                        if (candidates.isNotEmpty() && (needDoc || needOcrImg || needOcrVid || needAudio || (needAi && qVec != null))) {
                            val ftsDb = if (needDoc) ContentFtsDb.get(appCtx) else null
                            val ftsMeta = ftsDb?.loadMetaMap() ?: HashMap()
                            val ocrDb = if (needOcrImg || needOcrVid) MediaOcrDb.get(appCtx) else null
                            val ocrMeta = ocrDb?.loadMetaMap() ?: HashMap()
                            val vecDb = if (needAi && qVec != null) SemanticVecDb.get(appCtx) else null
                            val vecMeta = vecDb?.loadMetaMap() ?: HashMap()

                            val candByKey = HashMap<String, DeepItem>(candidates.size * 2)
                            for (it in candidates) candByKey["deep:${it.path}"] = it

                            fun mergeDeepCached(tail: String) {
                                if (ftsDb != null) {
                                    for (fh in ftsDb.searchContent(parsed.includeTokens, "deep:", 200, parsed.phrases, parsed.excludeTokens)) {
                                        val it = candByKey[fh.path] ?: continue
                                        val prev = hitMap[it.path]
                                        hitMap[it.path] = if (prev != null) {
                                            prev.copy(score = prev.score + (fh.score / 2).coerceAtLeast(35), matchSnippet = prev.matchSnippet ?: fh.snippet)
                                        } else {
                                            SearchHit.Deep(it, fh.score, fh.snippet)
                                        }
                                    }
                                }
                                if (ocrDb != null) {
                                    for (oh in ocrDb.searchMedia(parsed.includeTokens, "deep:", needOcrImg, needOcrVid, 200, parsed.phrases, parsed.excludeTokens)) {
                                        val it = candByKey[oh.path] ?: continue
                                        val prev = hitMap[it.path]
                                        hitMap[it.path] = if (prev != null) {
                                            prev.copy(
                                                score = prev.score + (oh.score / 2).coerceAtLeast(40),
                                                matchSnippet = prev.matchSnippet ?: oh.snippet,
                                                matchTimeMs = if (oh.timeMs > 0L) oh.timeMs else prev.matchTimeMs
                                            )
                                        } else {
                                            SearchHit.Deep(it, oh.score, oh.snippet, oh.timeMs)
                                        }
                                    }
                                }
                                if (needAudio) {
                                    for (au in AudioAsrDb.get(appCtx).searchAudio(parsed.includeTokens, "deep:", 80, parsed.phrases, parsed.excludeTokens)) {
                                        val it = candByKey[au.path] ?: continue
                                        val prev = hitMap[it.path]
                                        hitMap[it.path] = if (prev != null) {
                                            prev.copy(
                                                score = prev.score + (au.score / 2).coerceAtLeast(45),
                                                matchSnippet = prev.matchSnippet ?: au.snippet,
                                                matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else au.timeMs
                                            )
                                        } else {
                                            SearchHit.Deep(it, au.score, au.snippet, au.timeMs)
                                        }
                                    }
                                }
                                if (vecDb != null && qVec != null) {
                                    for (ah in vecDb.searchByVector(qVec, "deep:", 60)) {
                                        val it = candByKey[ah.path] ?: continue
                                        val aiSc = (ah.similarity * 500f).toInt().coerceIn(30, 120)
                                        val prev = hitMap[it.path]
                                        hitMap[it.path] = if (prev != null) {
                                            prev.copy(
                                                score = prev.score + aiSc,
                                                matchSnippet = prev.matchSnippet ?: ah.badge,
                                                matchTimeMs = if (prev.matchTimeMs > 0L) prev.matchTimeMs else ah.timeMs
                                            )
                                        } else {
                                            SearchHit.Deep(it, aiSc, ah.badge, ah.timeMs)
                                        }
                                    }
                                }
                                val part = hitMap.values.sortedWith(
                                    compareByDescending<SearchHit.Deep> { it.score }.thenByDescending { it.lastModified }
                                ).take(maxResults)
                                postPartial(part, "Vùng sâu: ${part.size} kết quả$tail$aiErrNote")
                            }

                            mergeDeepCached(" • đang soi sâu...")
                            val newFts = ArrayList<ContentFtsDb.FtsRecord>(16)
                            val newOcr = ArrayList<MediaOcrDb.MediaRecord>(8)
                            val newVec = ArrayList<SemanticVecDb.MediaVecRecord>(8)
                            var processed = 0
                            val totalCand = candidates.size

                            for (it in candidates) {
                                if (seqRef.get() != mySeq) return@execute
                                processed++
                                val ext = it.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                val dbKey = "deep:${it.path}"
                                val deepUri = DeepBridgeProto.mediaUriForPath(it.path)

                                // 1. Doc noi dung tep
                                if (ftsDb != null && ContentIndexer.isIndexableExt(ext) && it.size in 1L..(8L * 1024L * 1024L)) {
                                    val prev = ftsMeta[dbKey]
                                    if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                        val rawText = if (ext in setOf("pdf", "docx", "xlsx", "pptx")) {
                                            extractTextFromUri(appCtx, deepUri, ext)
                                        } else {
                                            DeepBridgeClient.readTextPreview(it.path, 256 * 1024).getOrNull()?.first ?: ""
                                        }
                                        val norm = if (rawText.isNotEmpty()) normalizeVietnamese(rawText) else ""
                                        newFts.add(
                                            ContentFtsDb.FtsRecord(
                                                path = dbKey,
                                                mtime = it.lastModified,
                                                size = it.size,
                                                normText = norm,
                                                rawText = rawText.take(250_000),
                                                ok = norm.isNotEmpty()
                                            )
                                        )
                                        if (newFts.size >= 10) {
                                            ftsDb.upsertBatch(ArrayList(newFts)); newFts.clear()
                                        }
                                    }
                                }

                                // 2. OCR anh & video
                                if (ocrDb != null) {
                                    if (needOcrImg && ext in imgExts && it.size in 4096L..(25L * 1024L * 1024L)) {
                                        val prev = ocrMeta[dbKey]
                                        if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                            val bmp = decodeBitmapFromUri(appCtx, deepUri, 1024)
                                            val txt = if (bmp != null) {
                                                try { MediaOcrIndexer.ocrBitmapQuick(bmp) } finally { bmp.recycle() }
                                            } else ""
                                            val norm = if (txt.isNotEmpty()) normalizeVietnamese(txt) else ""
                                            val segs = if (norm.isNotEmpty()) listOf(MediaOcrDb.FrameSegment(0L, norm, txt.take(30_000))) else emptyList()
                                            newOcr.add(MediaOcrDb.MediaRecord(dbKey, it.lastModified, it.size, MediaOcrDb.KIND_IMAGE, segs))
                                            if (newOcr.size >= 6) {
                                                ocrDb.upsertBatch(ArrayList(newOcr)); newOcr.clear()
                                            }
                                        }
                                    } else if (needOcrVid && ext in vidExts && it.size >= 8192L) {
                                        val prev = ocrMeta[dbKey]
                                        if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                            val segs = MediaOcrIndexer.extractVideoOcrSegments(appCtx, deepUri)
                                            newOcr.add(MediaOcrDb.MediaRecord(dbKey, it.lastModified, it.size, MediaOcrDb.KIND_VIDEO, segs))
                                            if (newOcr.size >= 3) {
                                                ocrDb.upsertBatch(ArrayList(newOcr)); newOcr.clear()
                                            }
                                        }
                                    }
                                }

                                // 3. AI Anh/Video SigLIP 2
                                if (vecDb != null && qVec != null) {
                                    val isImg = ext in imgExts && it.size in 8192L..(25L * 1024L * 1024L)
                                    val isVid = ext in vidExts && it.size >= 8192L
                                    if (isImg || isVid) {
                                        val prev = vecMeta[dbKey]
                                        if (prev == null || prev.first != it.lastModified || prev.second != it.size) {
                                            val frames = if (isImg) {
                                                val bmp = decodeBitmapFromUri(appCtx, deepUri, 384)
                                                if (bmp != null) {
                                                    try {
                                                        val v = Siglip2Engine.encodeBitmap(bmp)
                                                        if (v != null) listOf(0L to v) else emptyList()
                                                    } finally { bmp.recycle() }
                                                } else emptyList()
                                            } else {
                                                Siglip2Engine.encodeVideoUriQuick(appCtx, deepUri)
                                            }
                                            newVec.add(
                                                SemanticVecDb.MediaVecRecord(
                                                    dbKey, it.lastModified, it.size,
                                                    if (isVid) SemanticVecDb.KIND_VIDEO else SemanticVecDb.KIND_IMAGE,
                                                    frames
                                                )
                                            )
                                            if (newVec.size >= 4) {
                                                vecDb.upsertBatch(ArrayList(newVec)); newVec.clear()
                                            }
                                        }
                                    }
                                }

                                if (processed % 15 == 0) {
                                    if (newFts.isNotEmpty()) { ftsDb?.upsertBatch(ArrayList(newFts)); newFts.clear() }
                                    if (newOcr.isNotEmpty()) { ocrDb?.upsertBatch(ArrayList(newOcr)); newOcr.clear() }
                                    if (newVec.isNotEmpty()) { vecDb?.upsertBatch(ArrayList(newVec)); newVec.clear() }
                                    mergeDeepCached(" • soi sâu $processed/$totalCand...")
                                }
                            }
                            if (newFts.isNotEmpty()) ftsDb?.upsertBatch(newFts)
                            if (newOcr.isNotEmpty()) ocrDb?.upsertBatch(newOcr)
                            if (newVec.isNotEmpty()) vecDb?.upsertBatch(newVec)
                            mergeDeepCached("")
                        }

                        val sorted = hitMap.values
                            .sortedWith(compareByDescending<SearchHit.Deep> { it.score }.thenByDescending { it.lastModified })
                            .take(maxResults)
                        postDone(sorted, "Vùng sâu: ${sorted.size} kết quả (${System.currentTimeMillis() - t0}ms)$aiErrNote")
                    }
                }
            } catch (t: Throwable) {
                android.util.Log.w("LocalFM", "SearchEngine.search: ${t.message}")
                postDone(emptyList(), "Lỗi tìm kiếm: ${t.message}")
            }
        }
    }

    private fun extractTextFromUri(context: Context, uri: Uri, ext: String): String {
        val isOfficeOrPdf = ext in setOf("pdf", "docx", "xlsx", "pptx")
        if (!isOfficeOrPdf) {
            return runCatching {
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    val maxB = 256 * 1024
                    val buf = ByteArray(16 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (total < maxB) {
                        val n = inp.read(buf, 0, minOf(buf.size, maxB - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toString("UTF-8")
                } ?: ""
            }.getOrDefault("")
        }
        val tmp = File(context.cacheDir, "sr_${System.nanoTime()}.$ext")
        return try {
            context.contentResolver.openInputStream(uri)?.use { inp ->
                tmp.outputStream().use { out -> inp.copyTo(out) }
            } ?: return ""
            ContentIndexer.extractText(context, tmp, ext)
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun decodeBitmapFromUri(context: Context, uri: Uri, maxDim: Int): android.graphics.Bitmap? {
        return runCatching {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { inp ->
                android.graphics.BitmapFactory.decodeStream(inp, null, opts)
            }
            val w = opts.outWidth
            val h = opts.outHeight
            if (w <= 0 || h <= 0 || (w < 48 && h < 48)) return null
            var sample = 1
            while (w / sample > maxDim || h / sample > maxDim) sample *= 2
            val dec = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { inp ->
                android.graphics.BitmapFactory.decodeStream(inp, null, dec)
            }
        }.getOrNull()
    }
}
