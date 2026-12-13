package dev.bosz.localfm

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import android.util.Log
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class SemanticHit(
    val path: String,
    val isVideo: Boolean,
    val timeMs: Long,
    val similarity: Float,
    val badge: String
)

/**
 * Bo tach tu SentencePiece BPE doc truc tiep tokenizer.model cua SigLIP 2 (Gemma 256k vocab).
 * Khong can thu vien ngoai, nap 1 lan mat ~150ms.
 */
class GemmaBpeTokenizer private constructor(
    private val pieceToId: HashMap<String, Int>,
    private val pieceScore: HashMap<String, Float>,
    private val byteFallback: IntArray
) {
    fun encode(rawQuery: String, maxLen: Int = 64): LongArray {
        val out = LongArray(maxLen) { PAD_ID.toLong() }
        val clean = rawQuery.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) {
            out[0] = EOS_ID.toLong()
            return out
        }

        // Them dau cach gia '▁' dau cau neu tu dau tien co trong tu dien (vd: '▁mèo')
        val firstWord = clean.substringBefore(' ')
        val prepared = if (pieceToId.containsKey("\u2581$firstWord")) {
            "\u2581" + clean.replace(' ', '\u2581')
        } else {
            clean.replace(' ', '\u2581')
        }

        // Khoi tao moi ky tu thanh 1 manh, roi gop dan cap lien ke co score cao nhat (BPE)
        val syms = ArrayList<String>(prepared.length)
        var i = 0
        while (i < prepared.length) {
            val cp = prepared.codePointAt(i)
            val charLen = Character.charCount(cp)
            syms.add(prepared.substring(i, i + charLen))
            i += charLen
        }

        while (syms.size >= 2) {
            var bestIdx = -1
            var bestScore = Float.NEGATIVE_INFINITY
            var bestMerged = ""
            for (k in 0 until syms.size - 1) {
                val merged = syms[k] + syms[k + 1]
                val sc = pieceScore[merged]
                if (sc != null && sc > bestScore) {
                    bestScore = sc
                    bestIdx = k
                    bestMerged = merged
                }
            }
            if (bestIdx < 0) break
            syms[bestIdx] = bestMerged
            syms.removeAt(bestIdx + 1)
        }

        val ids = ArrayList<Int>(maxLen)
        for (sym in syms) {
            val id = pieceToId[sym]
            if (id != null) {
                ids.add(id)
            } else {
                val utf8 = sym.toByteArray(Charsets.UTF_8)
                for (b in utf8) {
                    val fb = byteFallback[b.toInt() and 0xFF]
                    ids.add(if (fb >= 0) fb else UNK_ID)
                }
            }
            if (ids.size >= maxLen - 1) break
        }
        val limit = minOf(ids.size, maxLen - 1)
        for (k in 0 until limit) {
            out[k] = ids[k].toLong()
        }
        out[limit] = EOS_ID.toLong()
        return out
    }

    companion object {
        private const val PAD_ID = 0
        private const val EOS_ID = 1
        private const val UNK_ID = 3

        fun load(modelFile: File): GemmaBpeTokenizer {
            val data = modelFile.readBytes()
            val pieceToId = HashMap<String, Int>(262144)
            val pieceScore = HashMap<String, Float>(262144)
            val byteFallback = IntArray(256) { -1 }

            var pos = 0
            val len = data.size
            var idx = 0

            fun readVarint(): Long {
                var v = 0L
                var shift = 0
                while (pos < len) {
                    val b = data[pos++].toInt() and 0xFF
                    v = v or ((b and 0x7F).toLong() shl shift)
                    if ((b and 0x80) == 0) return v
                    shift += 7
                }
                return v
            }

            fun skipField(wt: Int) {
                when (wt) {
                    0 -> readVarint()
                    1 -> pos += 8
                    2 -> {
                        val ln = readVarint().toInt()
                        pos += ln
                    }
                    5 -> pos += 4
                    else -> pos = len
                }
            }

            while (pos < len) {
                val tag = readVarint().toInt()
                val fn = tag ushr 3
                val wt = tag and 7
                if (fn == 1 && wt == 2) {
                    val msgLen = readVarint().toInt()
                    val msgEnd = (pos + msgLen).coerceAtMost(len)
                    var piece = ""
                    var score = 0f
                    var type = 1
                    while (pos < msgEnd) {
                        val ptag = readVarint().toInt()
                        val pfn = ptag ushr 3
                        val pwt = ptag and 7
                        when {
                            pfn == 1 && pwt == 2 -> {
                                val slen = readVarint().toInt()
                                piece = String(data, pos, slen, Charsets.UTF_8)
                                pos += slen
                            }
                            pfn == 2 && pwt == 5 -> {
                                val bits = (data[pos].toInt() and 0xFF) or
                                    ((data[pos + 1].toInt() and 0xFF) shl 8) or
                                    ((data[pos + 2].toInt() and 0xFF) shl 16) or
                                    ((data[pos + 3].toInt() and 0xFF) shl 24)
                                score = java.lang.Float.intBitsToFloat(bits)
                                pos += 4
                            }
                            pfn == 3 && pwt == 0 -> {
                                type = readVarint().toInt()
                            }
                            else -> skipField(pwt)
                        }
                    }
                    pieceToId[piece] = idx
                    if (type == 1) {
                        pieceScore[piece] = score
                    } else if (type == 6 && piece.length == 6 && piece.startsWith("<0x") && piece.endsWith(">")) {
                        val bv = piece.substring(3, 5).toIntOrNull(16)
                        if (bv != null && bv in 0..255) byteFallback[bv] = idx
                    }
                    idx++
                } else {
                    skipField(wt)
                }
            }
            return GemmaBpeTokenizer(pieceToId, pieceScore, byteFallback)
        }
    }
}

/**
 * Dong co chay SigLIP 2 ONNX dat ngoai APK tai /storage/emulated/0/LocalFM/models/siglip2/.
 */
object Siglip2Engine {
    @Volatile var EMBED_DIM = 768
        private set
    @Volatile var IMG_SIZE = 224
        private set
    const val MODEL_DIR_PATH = "/storage/emulated/0/LocalFM/models/siglip2"

    private val initLock = Any()
    private val sessionRwLock = java.util.concurrent.locks.ReentrantReadWriteLock()
    @Volatile private var lastUsedAtMs: Long = 0L

    @Volatile private var envRef: OrtEnvironment? = null
    @Volatile private var tokenizer: GemmaBpeTokenizer? = null
    @Volatile private var visionSession: OrtSession? = null
    @Volatile private var textSession: OrtSession? = null
    @Volatile var lastError: String? = null
        private set

    private fun recordError(tag: String, t: Throwable) {
        val msg = "$tag: ${t.javaClass.simpleName}: ${t.message ?: ""}".take(220)
        lastError = msg
        Log.e("LocalFM-AI", msg, t)
    }

    private fun ensureEnv(): OrtEnvironment? {
        envRef?.let { return it }
        return try {
            OrtEnvironment.getEnvironment().also { envRef = it }
        } catch (t: Throwable) {
            recordError("OrtEnv", t)
            null
        }
    }

    private val queryCacheLock = Any()
    private val queryCache = LinkedHashMap<String, FloatArray>(64, 0.75f, true)

    private fun resolveModelDir(): File = AiModelHub.visionDirFor()

    private fun refreshConfigFromDir(dir: File) {
        var dim = 768
        var img = 224
        runCatching {
            val cfg = File(dir, "config.json")
            if (cfg.isFile) {
                val obj = org.json.JSONObject(cfg.readText(Charsets.UTF_8))
                val vCfg = obj.optJSONObject("vision_config")
                val d = vCfg?.optInt("hidden_size", 0)?.takeIf { it > 0 }
                    ?: obj.optInt("projection_dim", 0).takeIf { it > 0 }
                    ?: obj.optInt("hidden_size", 0).takeIf { it > 0 }
                val sz = vCfg?.optInt("image_size", 0)?.takeIf { it > 0 }
                    ?: obj.optInt("image_size", 0).takeIf { it > 0 }
                if (d != null) dim = d
                if (sz != null) img = sz
            }
            val pre = File(dir, "preprocessor_config.json")
            if (pre.isFile) {
                val pObj = org.json.JSONObject(pre.readText(Charsets.UTF_8))
                val szObj = pObj.optJSONObject("size")
                val h = szObj?.optInt("height", 0)?.takeIf { it > 0 } ?: pObj.optInt("size", 0).takeIf { it > 0 }
                if (h != null) img = h
            }
        }
        EMBED_DIM = dim
        IMG_SIZE = img
    }

    fun modelFilesFor(dir: File): Triple<File, File, File> {
        val vis = listOf("vision_model_int8.onnx", "vision_model_fp16.onnx", "vision_model.onnx")
            .map { File(dir, it) }.firstOrNull { it.isFile } ?: File(dir, "vision_model_int8.onnx")
        val txt = listOf("text_model_int8.onnx", "text_model_fp16.onnx", "text_model.onnx")
            .map { File(dir, it) }.firstOrNull { it.isFile } ?: File(dir, "text_model_int8.onnx")
        val tok = File(dir, "tokenizer.model")
        return Triple(vis, txt, tok)
    }

    fun modelFiles(): Triple<File, File, File> {
        val dir = resolveModelDir()
        refreshConfigFromDir(dir)
        return modelFilesFor(dir)
    }

    fun isModelDirReady(dir: File): Boolean {
        val (vis, txt, tok) = modelFilesFor(dir)
        return vis.isFile && vis.length() > 1_000_000L &&
            txt.isFile && txt.length() > 1_000_000L &&
            tok.isFile && tok.length() > 100_000L
    }

    fun isModelReady(): Boolean = isModelDirReady(resolveModelDir())

    private fun closeSessionsLocked() {
        synchronized(initLock) {
            runCatching { visionSession?.close() }
            runCatching { textSession?.close() }
            visionSession = null
            textSession = null
            tokenizer = null
            lastError = null
        }
        synchronized(queryCacheLock) { queryCache.clear() }
    }

    fun unload() {
        sessionRwLock.writeLock().lock()
        try {
            closeSessionsLocked()
        } finally {
            sessionRwLock.writeLock().unlock()
        }
    }

    fun unloadIfIdle(minIdleMs: Long = 0L): Boolean {
        if (visionSession == null && textSession == null && tokenizer == null) return false
        if (minIdleMs > 0L && (System.currentTimeMillis() - lastUsedAtMs) < minIdleMs) return false
        if (!sessionRwLock.writeLock().tryLock()) return false
        return try {
            if (minIdleMs > 0L && (System.currentTimeMillis() - lastUsedAtMs) < minIdleMs) {
                false
            } else {
                val hadAny = visionSession != null || textSession != null || tokenizer != null
                closeSessionsLocked()
                hadAny
            }
        } finally {
            sessionRwLock.writeLock().unlock()
        }
    }

    private fun ensureVision(): OrtSession? {
        visionSession?.let { return it }
        synchronized(initLock) {
            visionSession?.let { return it }
            val env = ensureEnv() ?: return null
            val (vis, _, _) = modelFiles()
            if (!vis.isFile) {
                lastError = "Thieu vision_model_int8.onnx"
                return null
            }
            return try {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(6)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                env.createSession(vis.path, opts).also { sess ->
                    runCatching {
                        val outInfo = sess.outputInfo["pooler_output"] ?: sess.outputInfo.values.firstOrNull()
                        val ti = outInfo?.info as? ai.onnxruntime.TensorInfo
                        val lastDim = ti?.shape?.lastOrNull()?.toInt() ?: 0
                        if (lastDim >= 256) EMBED_DIM = lastDim
                    }
                    visionSession = sess
                    lastError = null
                }
            } catch (t: Throwable) {
                recordError("LoadVision", t)
                null
            }
        }
    }

    private fun ensureTextAndTokenizer(): Pair<OrtSession, GemmaBpeTokenizer>? {
        val ts = textSession
        val tk = tokenizer
        if (ts != null && tk != null) return ts to tk
        synchronized(initLock) {
            val env = ensureEnv() ?: return null
            val (_, txt, tokFile) = modelFiles()
            if (!txt.isFile || !tokFile.isFile) {
                lastError = "Thieu text_model_int8.onnx hoac tokenizer.model"
                return null
            }
            val loadedTok = tokenizer ?: try {
                GemmaBpeTokenizer.load(tokFile).also { tokenizer = it }
            } catch (t: Throwable) {
                recordError("LoadTokenizer", t)
                return null
            }
            val loadedTxt = textSession ?: try {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(6)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                env.createSession(txt.path, opts).also {
                    textSession = it
                    lastError = null
                }
            } catch (t: Throwable) {
                recordError("LoadText", t)
                return null
            }
            return loadedTxt to loadedTok
        }
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += (v * v).toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm > 1e-8f) {
            val inv = 1f / norm
            for (i in vec.indices) vec[i] *= inv
        }
        return vec
    }

    private fun extractPoolerOutput(res: OrtSession.Result): FloatArray? {
        val opt = res.get("pooler_output")
        val value = if (opt.isPresent) opt.get() else res[0]
        val tensor = value as? OnnxTensor ?: return null
        val fb = tensor.floatBuffer ?: return null
        if (fb.remaining() < EMBED_DIM) return null
        val arr = FloatArray(EMBED_DIM)
        fb.get(arr, 0, EMBED_DIM)
        return l2Normalize(arr)
    }

    private fun fillNormalizedPlane(src: Bitmap, dst: FloatArray, offset: Int) {
        val scaled = if (src.width == IMG_SIZE && src.height == IMG_SIZE) {
            src
        } else {
            Bitmap.createScaledBitmap(src, IMG_SIZE, IMG_SIZE, true)
        }
        try {
            val plane = IMG_SIZE * IMG_SIZE
            val pixels = IntArray(plane)
            scaled.getPixels(pixels, 0, IMG_SIZE, 0, 0, IMG_SIZE, IMG_SIZE)
            val gBase = offset + plane
            val bBase = offset + 2 * plane
            for (i in 0 until plane) {
                val px = pixels[i]
                dst[offset + i] = ((px ushr 16) and 0xFF) / 127.5f - 1.0f
                dst[gBase + i] = ((px ushr 8) and 0xFF) / 127.5f - 1.0f
                dst[bBase + i] = (px and 0xFF) / 127.5f - 1.0f
            }
        } finally {
            if (scaled !== src) scaled.recycle()
        }
    }

    fun encodeBitmap(src: Bitmap): FloatArray? {
        sessionRwLock.readLock().lock()
        try {
            lastUsedAtMs = System.currentTimeMillis()
        val env = ensureEnv() ?: return null
        val sess = ensureVision() ?: return null
        return try {
            val plane = IMG_SIZE * IMG_SIZE
            val input = FloatArray(3 * plane)
            fillNormalizedPlane(src, input, 0)
            val shape = longArrayOf(1L, 3L, IMG_SIZE.toLong(), IMG_SIZE.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
                sess.run(mapOf("pixel_values" to tensor)).use { res ->
                    extractPoolerOutput(res)
                }
            }
        } catch (t: Throwable) {
            recordError("RunVision", t)
            null
        }
            } finally {
            lastUsedAtMs = System.currentTimeMillis()
            sessionRwLock.readLock().unlock()
        }
    }

    /**
     * Gop lo B anh (vd: 4 anh) chay 1 nhip ONNX duy nhat -> nhanh hon & khong tranh loi CPU.
     * Tu dong quay ve chay tung anh neu mo hinh tu choi batch > 1.
     */
    fun encodeVideoUriQuick(context: Context, uri: android.net.Uri): List<Pair<Long, FloatArray>> {
        if (!isModelReady()) return emptyList()
        val frames = ArrayList<Pair<Long, Bitmap>>(6)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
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
                        retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256)
                    } else {
                        retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }.getOrNull()
                if (bmp != null) frames.add(tMs to bmp)
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }
        if (frames.isEmpty()) return emptyList()
        return try {
            val vecs = encodeBitmapsBatch(frames.map { it.second })
            val out = ArrayList<Pair<Long, FloatArray>>(vecs.size)
            for (i in frames.indices) {
                val v = vecs.getOrNull(i)
                if (v != null) out.add(frames[i].first to v)
            }
            out
        } finally {
            for ((_, b) in frames) runCatching { if (!b.isRecycled) b.recycle() }
        }
    }

    fun encodeBitmapsBatch(bitmaps: List<Bitmap>): List<FloatArray?> {
        sessionRwLock.readLock().lock()
        try {
            lastUsedAtMs = System.currentTimeMillis()
        if (bitmaps.isEmpty()) return emptyList()
        if (bitmaps.size == 1) return listOf(encodeBitmap(bitmaps[0]))
        val env = ensureEnv() ?: return List(bitmaps.size) { null }
        val sess = ensureVision() ?: return List(bitmaps.size) { null }
        val b = bitmaps.size
        val stride = 3 * IMG_SIZE * IMG_SIZE
        return try {
            val input = FloatArray(b * stride)
            for (k in 0 until b) {
                fillNormalizedPlane(bitmaps[k], input, k * stride)
            }
            val shape = longArrayOf(b.toLong(), 3L, IMG_SIZE.toLong(), IMG_SIZE.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
                sess.run(mapOf("pixel_values" to tensor)).use { res ->
                    val opt = res.get("pooler_output")
                    val value = if (opt.isPresent) opt.get() else res[0]
                    val outTensor = value as? OnnxTensor
                    val fb = outTensor?.floatBuffer
                    if (fb != null && fb.remaining() >= b * EMBED_DIM) {
                        val outList = ArrayList<FloatArray?>(b)
                        for (k in 0 until b) {
                            val arr = FloatArray(EMBED_DIM)
                            fb.get(arr, 0, EMBED_DIM)
                            outList.add(l2Normalize(arr))
                        }
                        return outList
                    }
                    bitmaps.map { encodeBitmap(it) }
                }
            }
        } catch (_: Throwable) {
            bitmaps.map { encodeBitmap(it) }
        }
            } finally {
            lastUsedAtMs = System.currentTimeMillis()
            sessionRwLock.readLock().unlock()
        }
    }

    fun isQueryCached(query: String): Boolean {
        val key = query.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return false
        return synchronized(queryCacheLock) { queryCache.containsKey(key) }
    }

    fun encodeText(query: String): FloatArray? {
        sessionRwLock.readLock().lock()
        try {
            lastUsedAtMs = System.currentTimeMillis()
        val key = query.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return null
        synchronized(queryCacheLock) {
            queryCache[key]?.let { return it }
        }
        val env = ensureEnv() ?: return null
        val (sess, tok) = ensureTextAndTokenizer() ?: return null
        return try {
            val ids = tok.encode(key, 64)
            val shape = longArrayOf(1L, ids.size.toLong())
            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { tensor ->
                sess.run(mapOf("input_ids" to tensor)).use { res ->
                    val vec = extractPoolerOutput(res)
                    if (vec != null) {
                        synchronized(queryCacheLock) {
                            if (queryCache.size >= 64) {
                                val firstKey = queryCache.keys.firstOrNull()
                                if (firstKey != null) queryCache.remove(firstKey)
                            }
                            queryCache[key] = vec
                        }
                    }
                    vec
                }
            }
        } catch (t: Throwable) {
            recordError("RunText", t)
            null
        }
            } finally {
            lastUsedAtMs = System.currentTimeMillis()
            sessionRwLock.readLock().unlock()
        }
    }
}

/**
 * Kho vector dac trung 768 chieu (nen Int16 chi 1.5KB/muc) + RAM Cache quet khop < 5ms.
 */
class SemanticVecDb private constructor(context: Context, val slotModelId: String, dbName: String) :
    SQLiteOpenHelper(context.applicationContext, dbName, null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vec_meta (
                path TEXT PRIMARY KEY,
                mtime INTEGER NOT NULL,
                size INTEGER NOT NULL,
                kind INTEGER NOT NULL,
                status INTEGER NOT NULL,
                depth_level INTEGER NOT NULL DEFAULT 2
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vec_items (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                path TEXT NOT NULL,
                kind INTEGER NOT NULL,
                time_ms INTEGER NOT NULL,
                emb BLOB NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_vec_items_path ON vec_items(path)")
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        runCatching { db.enableWriteAheadLogging() }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE vec_meta ADD COLUMN depth_level INTEGER NOT NULL DEFAULT 2") }
        }
    }

    data class VecRow(
        val path: String,
        val kind: Int,
        val timeMs: Long,
        val vec: FloatArray
    )

    data class MediaVecRecord(
        val path: String,
        val mtime: Long,
        val size: Long,
        val kind: Int,
        val frames: List<Pair<Long, FloatArray>>,
        val depthLevel: Int = AiModelHub.activeFrameDepth.level
    )

    class FlatVecStore(
        val count: Int,
        val paths: Array<String>,
        val kinds: IntArray,
        val times: LongArray,
        val scales: FloatArray,
        val qData: ByteArray
    )

    @Volatile private var ramFlat: FlatVecStore? = null
    private val cacheLock = Any()

    private fun quantizeToInt8(vec: FloatArray, outBytes: ByteArray, byteOffset: Int): Float {
        var maxAbs = 0f
        for (v in vec) {
            val a = if (v < 0f) -v else v
            if (a > maxAbs) maxAbs = a
        }
        val scale = if (maxAbs > 1e-6f) maxAbs / 127f else 1f / 127f
        val inv = 1f / scale
        for (i in vec.indices) {
            val q = (vec[i] * inv).roundToInt().coerceIn(-127, 127)
            outBytes[byteOffset + i] = q.toByte()
        }
        return scale
    }

    fun loadMetaMap(): HashMap<String, Pair<Long, Long>> {
        val map = HashMap<String, Pair<Long, Long>>(4096)
        runCatching {
            readableDatabase.rawQuery("SELECT path, mtime, size FROM vec_meta", null).use { c ->
                while (c.moveToNext()) {
                    map[c.getString(0)] = c.getLong(1) to c.getLong(2)
                }
            }
        }
        return map
    }

    fun loadMetaDepthMap(): HashMap<String, Triple<Long, Long, Int>> {
        val map = HashMap<String, Triple<Long, Long, Int>>(4096)
        runCatching {
            readableDatabase.rawQuery("SELECT path, mtime, size, depth_level FROM vec_meta", null).use { c ->
                while (c.moveToNext()) {
                    map[c.getString(0)] = Triple(c.getLong(1), c.getLong(2), c.getInt(3))
                }
            }
        }
        return map
    }

    @Synchronized
    fun clearAllRows() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("vec_items", null, null)
            db.delete("vec_meta", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        synchronized(cacheLock) { ramFlat = null }
        runCatching { db.execSQL("VACUUM") }
    }

    fun indexedCount(): Int = runCatching {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM vec_meta WHERE status = 1", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }.getOrDefault(0)

    private fun packInt16(vec: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(vec.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vec) {
            val s = (v.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
            bb.putShort(s)
        }
        return bb.array()
    }

    private fun unpackInt16(blob: ByteArray): FloatArray? {
        val n = blob.size / 2
        if (n != Siglip2Engine.EMBED_DIM) return null
        val bb = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(n)
        val inv = 1f / 32767f
        for (i in 0 until n) {
            out[i] = bb.short * inv
        }
        return out
    }

    @Synchronized
    fun upsertBatch(records: List<MediaVecRecord>) {
        if (records.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in records) {
                db.delete("vec_items", "path = ?", arrayOf(r.path))
                val metaCv = ContentValues().apply {
                    put("path", r.path)
                    put("mtime", r.mtime)
                    put("size", r.size)
                    put("kind", r.kind)
                    put("status", if (r.frames.isNotEmpty()) 1 else 0)
                    put("depth_level", r.depthLevel)
                }
                db.insertWithOnConflict("vec_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
                for ((tMs, vec) in r.frames) {
                    val cv = ContentValues().apply {
                        put("path", r.path)
                        put("kind", r.kind)
                        put("time_ms", tMs)
                        put("emb", packInt16(vec))
                    }
                    db.insert("vec_items", null, cv)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        synchronized(cacheLock) {
            val cur = ramFlat
            if (cur != null) {
                val dim = Siglip2Engine.EMBED_DIM
                val updatedPaths = HashSet<String>(records.size * 2)
                var addRows = 0
                for (r in records) {
                    updatedPaths.add(r.path)
                    addRows += r.frames.size
                }
                var keepCount = 0
                for (i in 0 until cur.count) {
                    if (cur.paths[i] !in updatedPaths) keepCount++
                }
                val newN = keepCount + addRows
                val pathsArr = Array(newN) { "" }
                val kindsArr = IntArray(newN)
                val timesArr = LongArray(newN)
                val scalesArr = FloatArray(newN)
                val qArr = ByteArray(newN * dim)
                var dst = 0
                for (i in 0 until cur.count) {
                    val p = cur.paths[i]
                    if (p in updatedPaths) continue
                    pathsArr[dst] = p
                    kindsArr[dst] = cur.kinds[i]
                    timesArr[dst] = cur.times[i]
                    scalesArr[dst] = cur.scales[i]
                    System.arraycopy(cur.qData, i * dim, qArr, dst * dim, dim)
                    dst++
                }
                for (r in records) {
                    for ((tMs, vec) in r.frames) {
                        if (vec.size != dim) continue
                        pathsArr[dst] = r.path
                        kindsArr[dst] = r.kind
                        timesArr[dst] = tMs
                        scalesArr[dst] = quantizeToInt8(vec, qArr, dst * dim)
                        dst++
                    }
                }
                ramFlat = FlatVecStore(dst, pathsArr, kindsArr, timesArr, scalesArr, qArr)
            }
        }
    }

    @Synchronized
    fun pruneMissingPaths(prefix: String, alivePaths: Set<String>): Int {
        val stale = ArrayList<String>()
        runCatching {
            readableDatabase.rawQuery("SELECT path FROM vec_meta", null).use { c ->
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
                db.delete("vec_meta", "path = ?", arrayOf(p))
                db.delete("vec_items", "path = ?", arrayOf(p))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        synchronized(cacheLock) { ramFlat = null }
        return stale.size
    }

    fun ensureRamFlat(): FlatVecStore {
        ramFlat?.let { return it }
        synchronized(cacheLock) {
            ramFlat?.let { return it }
            val dim = Siglip2Engine.EMBED_DIM
            val tmpPaths = ArrayList<String>(4096)
            val tmpKinds = ArrayList<Int>(4096)
            val tmpTimes = ArrayList<Long>(4096)
            val tmpVecs = ArrayList<FloatArray>(4096)
            runCatching {
                readableDatabase.rawQuery("SELECT path, kind, time_ms, emb FROM vec_items", null).use { c ->
                    while (c.moveToNext()) {
                        val path = c.getString(0) ?: continue
                        val kind = c.getInt(1)
                        val tMs = c.getLong(2)
                        val blob = c.getBlob(3) ?: continue
                        val vec = unpackInt16(blob) ?: continue
                        if (vec.size != dim) continue
                        tmpPaths.add(path)
                        tmpKinds.add(kind)
                        tmpTimes.add(tMs)
                        tmpVecs.add(vec)
                    }
                }
            }
            val n = tmpPaths.size
            val pathsArr = tmpPaths.toTypedArray()
            val kindsArr = IntArray(n) { tmpKinds[it] }
            val timesArr = LongArray(n) { tmpTimes[it] }
            val scalesArr = FloatArray(n)
            val qData = ByteArray(n * dim)
            for (idx in 0 until n) {
                scalesArr[idx] = quantizeToInt8(tmpVecs[idx], qData, idx * dim)
            }
            val store = FlatVecStore(n, pathsArr, kindsArr, timesArr, scalesArr, qData)
            ramFlat = store
            return store
        }
    }

    /**
     * Quet khop ngu nghia tren mang phang Int8 RAM (giam 4x RAM, an tron L2/L3 cache).
     * SigLIP 2 cosine similarity thuong nam o [0.06..0.24].
     */
    fun searchByVector(
        queryVec: FloatArray,
        pathPrefix: String?,
        topK: Int = 60
    ): List<SemanticHit> {
        val store = ensureRamFlat()
        if (store.count == 0) return emptyList()

        val bestByPath = HashMap<String, Triple<Int, Long, Float>>(256)
        val dim = Siglip2Engine.EMBED_DIM
        val qData = store.qData
        val scales = store.scales
        val paths = store.paths
        val kinds = store.kinds
        val times = store.times
        for (idx in 0 until store.count) {
            val p = paths[idx]
            if (pathPrefix != null && !p.startsWith(pathPrefix)) continue
            val base = idx * dim
            var acc = 0f
            var i = 0
            while (i < dim) {
                acc += queryVec[i] * qData[base + i].toInt()
                i++
            }
            val dot = acc * scales[idx]
            if (dot < 0.055f) continue
            val prev = bestByPath[p]
            if (prev == null || dot > prev.third) {
                bestByPath[p] = Triple(kinds[idx], times[idx], dot)
            }
        }
        if (bestByPath.isEmpty()) return emptyList()

        val sorted = bestByPath.entries.sortedByDescending { it.value.third }
        val topSim = sorted.first().value.third
        val cutoff = maxOf(0.062f, topSim - 0.065f)

        val out = ArrayList<SemanticHit>(minOf(topK, sorted.size))
        for (en in sorted) {
            val (kind, tMs, sim) = en.value
            if (sim < cutoff && out.size >= 8) break
            if (sim < 0.055f) break
            val isVid = (kind == KIND_VIDEO)
            val pct = (((sim - 0.04f) / 0.16f).coerceIn(0.15f, 0.99f) * 100f).roundToInt()
            val badge = if (isVid) {
                if (tMs > 0L) "[🧠 AI $pct% • 🎬 ${MediaOcrDb.formatTimestamp(tMs)}] Khớp ngữ cảnh video"
                else "[🧠 AI $pct% • 🎬 Video] Khớp ngữ cảnh video"
            } else {
                "[🧠 AI $pct%] Khớp ngữ cảnh hình ảnh"
            }
            out.add(SemanticHit(en.key, isVid, tMs, sim, badge))
            if (out.size >= topK) break
        }
        return out
    }

    companion object {
        const val KIND_IMAGE = 1
        const val KIND_VIDEO = 2

        @Volatile
        private var instance: SemanticVecDb? = null

        fun get(context: Context): SemanticVecDb {
            val wantId = AiModelHub.activeVisionModelId
            val cur = instance
            if (cur != null && cur.slotModelId == wantId) return cur
            return synchronized(this) {
                val cur2 = instance
                if (cur2 != null && cur2.slotModelId == wantId) return@synchronized cur2
                runCatching { cur2?.close() }
                val dbName = AiModelHub.semanticDbNameFor(wantId)
                SemanticVecDb(context.applicationContext, wantId, dbName).also { instance = it }
            }
        }
        fun checkpointForBackup() {
            synchronized(this) {
                val db = instance ?: return
                try {
                    db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
                        c.moveToFirst()
                    }
                } catch (e: Exception) {
                    android.util.Log.w("LocalFM", "SemanticVecDb.checkpointForBackup: ${e.message}")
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
                    android.util.Log.w("LocalFM", "SemanticVecDb.closeAndReset: ${e.message}")
                }
            }
        }

        fun switchModelSlot(context: Context, modelId: String) {
            synchronized(this) {
                val cur = instance
                if (cur != null && cur.slotModelId != modelId) {
                    runCatching { cur.close() }
                    instance = null
                }
            }
            get(context)
        }

        fun countForModelSlot(context: Context, modelId: String): Int {
            val clean = AiModelHub.sanitizeId(modelId)
            val cur = instance
            if (cur != null && cur.slotModelId == clean) return cur.indexedCount()
            val dbName = AiModelHub.semanticDbNameFor(clean)
            val dbFile = context.applicationContext.getDatabasePath(dbName)
            if (!dbFile.isFile) return 0
            return runCatching {
                val tmp = SemanticVecDb(context.applicationContext, clean, dbName)
                try { tmp.indexedCount() } finally { runCatching { tmp.close() } }
            }.getOrDefault(0)
        }

        fun clearSlot(context: Context, modelId: String) {
            val clean = AiModelHub.sanitizeId(modelId)
            synchronized(this) {
                val cur = instance
                if (cur != null && cur.slotModelId == clean) {
                    cur.clearAllRows()
                    return
                }
            }
            val dbName = AiModelHub.semanticDbNameFor(clean)
            context.applicationContext.deleteDatabase(dbName)
        }

        fun clearAllSlots(context: Context): Int {
            val slots = AiModelHub.listVectorSlots(context)
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
            var n = 0
            for (s in slots) {
                if (context.applicationContext.deleteDatabase(s.dbName)) n++
            }
            return n.coerceAtLeast(slots.size)
        }
    }
}

/**
 * Bo quet nen 2 luong tao vector SigLIP 2 cho toan bo Anh & Video (luu vinh vien vao SQLite).
 */
data class AiRunSnapshot(
    val running: Boolean,
    val done: Int,
    val total: Int,
    val startedAtMs: Long,
    val lastStepMs: Long,
    val stopped: Boolean
)

/**
 * Bo quet nen kien truc ong dan: 2 luong giai ma anh/video truoc + 1 luong chay ONNX doc quyen gom lo 4 anh.
 * Co dong ho song (gio/phut/giay + nhip cong moi lo) va co dung sach.
 */
object SemanticIndexer {
    private val imgExts = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")
    private val vidExts = setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp")

    private val indexing = AtomicBoolean(false)
    private val stopFlag = AtomicBoolean(false)
    private val activeProgress = AtomicReference<((Int, Int) -> Unit)?>(null)
    private val activeBatch = AtomicReference<(() -> Unit)?>(null)
    private val lastDone = AtomicInteger(0)
    private val lastTotal = AtomicInteger(0)
    private val startedAtMs = AtomicLong(0L)
    private val lastStepMs = AtomicLong(0L)

    data class MediaSourceItem(
        val dbKey: String,
        val file: File?,
        val uri: android.net.Uri?,
        val lastModified: Long,
        val size: Long,
        val isVideo: Boolean
    )

    private val decodePool = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "lfm-siglip-decode").apply { isDaemon = true }
    }

    fun isIndexing(): Boolean = indexing.get()

    fun requestStop() {
        stopFlag.set(true)
    }

    fun liveState(): AiRunSnapshot = AiRunSnapshot(
        running = indexing.get(),
        done = lastDone.get(),
        total = lastTotal.get(),
        startedAtMs = startedAtMs.get(),
        lastStepMs = lastStepMs.get(),
        stopped = stopFlag.get()
    )

    fun formatDurationHms(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return when {
            h > 0L -> String.format(Locale.US, "%dh%02dm%02ds", h, m, s)
            m > 0L -> String.format(Locale.US, "%dm%02ds", m, s)
            else -> "${s}s"
        }
    }

    fun formatLiveClock(st: AiRunSnapshot = liveState()): String {
        val elapsed = if (st.startedAtMs > 0L) (System.currentTimeMillis() - st.startedAtMs).coerceAtLeast(0L) else 0L
        val base = formatDurationHms(elapsed)
        val step = st.lastStepMs
        return if (step > 0L) {
            val sec = step / 1000.0
            String.format(Locale.US, "%s (+%.1fs)", base, sec)
        } else {
            base
        }
    }

    private fun isJunkCachePath(path: String): Boolean {
        val low = path.lowercase(Locale.ROOT)
        return low.contains("/gradle_home/") ||
            low.contains("/.gradle/") ||
            low.contains("/res/drawable") ||
            low.contains("/node_modules/") ||
            low.contains("/build/intermediates/") ||
            low.contains("/.thumbnails/")
    }

    private fun decodeThumb(file: File): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w < 48 && h < 48) return null
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / sample > 384 || h / sample > 384) sample *= 2
        val dec = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.path, dec)
    }.getOrNull()

    /**
     * Cham diem chat luong khung hinh (do sang + do net canh) va chu ky 8x8 chong khung den/mo/trung lap.
     */
    private fun frameQualityAndSig(bmp: Bitmap): Pair<Float, Long> {
        val w = bmp.width
        val h = bmp.height
        if (w < 8 || h < 8) return 0f to 0L
        val gx = 8
        val gy = 8
        val lum = FloatArray(gx * gy)
        var sum = 0f
        for (y in 0 until gy) {
            val py = ((y + 0.5f) * h / gy).toInt().coerceIn(0, h - 1)
            for (x in 0 until gx) {
                val px = ((x + 0.5f) * w / gx).toInt().coerceIn(0, w - 1)
                val c = bmp.getPixel(px, py)
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val l = 0.299f * r + 0.587f * g + 0.114f * b
                lum[y * gx + x] = l
                sum += l
            }
        }
        val mean = sum / lum.size
        var variance = 0f
        var edge = 0f
        var sig = 0L
        for (y in 0 until gy) {
            for (x in 0 until gx) {
                val idx = y * gx + x
                val v = lum[idx]
                val d = v - mean
                variance += d * d
                if (x + 1 < gx) edge += kotlin.math.abs(v - lum[idx + 1])
                if (y + 1 < gy) edge += kotlin.math.abs(v - lum[idx + gx])
                if (v >= mean) sig = sig or (1L shl idx)
            }
        }
        val std = kotlin.math.sqrt(variance / lum.size)
        val avgEdge = edge / (2f * gx * gy)
        // Khung den thui (mean < 14) hoac mot mau bet (std < 9) bi phat diem nang
        val score = if (mean < 14f || mean > 246f || std < 9f) std * 0.2f else (std + avgEdge * 1.5f)
        return score to sig
    }

    private fun extractSmartFrames(retriever: MediaMetadataRetriever, depth: AiFrameDepth): List<Pair<Long, Bitmap>> {
        val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val times = ArrayList<Long>(depth.maxFrames)
        if (durMs <= 0L) {
            times.add(0L)
        } else {
            val rawCount = ((durMs / depth.stepMs).toInt() + 1).coerceIn(2, depth.maxFrames)
            val count = if (durMs < 4000L) minOf(2, rawCount) else rawCount
            val span = (durMs - 600L).coerceAtLeast(1000L)
            val step = span / count.coerceAtLeast(1)
            var t = minOf(500L, durMs / 6L)
            while (t < durMs && times.size < depth.maxFrames) {
                times.add(t)
                t += step.coerceAtLeast(1200L)
            }
        }

        fun grabAt(ms: Long): Bitmap? = runCatching {
            val us = ms.coerceAtLeast(0L) * 1000L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256)
            } else {
                retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        }.getOrNull()

        val out = ArrayList<Pair<Long, Bitmap>>(times.size)
        var prevSig: Long? = null
        for (tMs in times) {
            if (stopFlag.get()) break
            var bestBmp = grabAt(tMs) ?: continue
            var bestMs = tMs
            var (bestScore, bestSig) = frameQualityAndSig(bestBmp)
            // Neu trung khung den/mo (< 18) -> nhich +700ms lay khung net thay the
            if (bestScore < 18f && durMs > 1500L) {
                val altMs = (tMs + 700L).coerceAtMost((durMs - 200L).coerceAtLeast(0L))
                val altBmp = grabAt(altMs)
                if (altBmp != null) {
                    val (altSc, altSig) = frameQualityAndSig(altBmp)
                    if (altSc > bestScore) {
                        runCatching { bestBmp.recycle() }
                        bestBmp = altBmp
                        bestMs = altMs
                        bestScore = altSc
                        bestSig = altSig
                    } else {
                        runCatching { altBmp.recycle() }
                    }
                }
            }
            // Chong khung trung lap lien tiep (khoang cach Hamming <= 3 bit tren 64 o)
            val lastS = prevSig
            if (lastS != null && out.isNotEmpty() && java.lang.Long.bitCount(lastS xor bestSig) <= 3) {
                runCatching { bestBmp.recycle() }
                continue
            }
            prevSig = bestSig
            out.add(bestMs to bestBmp)
        }
        return out
    }

    private fun decodeVideoFrames(file: File): List<Pair<Long, Bitmap>> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            extractSmartFrames(retriever, AiModelHub.activeFrameDepth)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeThumbUri(context: Context, uri: android.net.Uri): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        val w = opts.outWidth
        val h = opts.outHeight
        if (w < 48 && h < 48) return null
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / sample > 384 || h / sample > 384) sample *= 2
        val dec = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, dec) }
    }.getOrNull()

    private fun decodeVideoFramesUri(context: Context, uri: android.net.Uri): List<Pair<Long, Bitmap>> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            extractSmartFrames(retriever, AiModelHub.activeFrameDepth)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { retriever.release() }
        }
    }

    private class DecodedItem(
        val src: MediaSourceItem?,
        val frames: List<Pair<Long, Bitmap>>,
        val isPoison: Boolean = false
    ) {
        fun recycleAll() {
            for ((_, b) in frames) {
                runCatching { if (!b.isRecycled) b.recycle() }
            }
        }
    }

    fun isSupportedExt(ext: String): Pair<Boolean, Boolean> {
        val e = ext.lowercase(Locale.ROOT)
        return (e in imgExts) to (e in vidExts)
    }

    fun indexMissingAsync(
        context: Context,
        entries: List<RamIndexEntry>,
        onProgress: (Int, Int) -> Unit,
        onBatchCommitted: () -> Unit
    ) {
        val sources = ArrayList<MediaSourceItem>(512)
        for (e in entries) {
            if (e.isDir || e.size < 8 * 1024L || isJunkCachePath(e.path)) continue
            val isImg = e.ext in imgExts
            val isVid = e.ext in vidExts
            if (!isImg && !isVid) continue
            sources.add(MediaSourceItem(e.path, File(e.path), null, e.lastModified, e.size, isVid))
        }
        indexMissingSourcesAsync(context, sources, onProgress, onBatchCommitted)
    }

    fun indexMissingSourcesAsync(
        context: Context,
        sources: List<MediaSourceItem>,
        onProgress: (Int, Int) -> Unit,
        onBatchCommitted: () -> Unit
    ) {
        if (!Siglip2Engine.isModelReady()) {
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
        stopFlag.set(false)
        startedAtMs.set(System.currentTimeMillis())
        lastStepMs.set(0L)
        val appCtx = context.applicationContext

        Thread({
            val queue = ArrayBlockingQueue<DecodedItem>(14)
            try {
                val db = SemanticVecDb.get(appCtx)
                val existing = db.loadMetaDepthMap()
                val targetDepth = AiModelHub.activeFrameDepth.level
                val todo = ArrayList<MediaSourceItem>(1024)
                for (s in sources) {
                    if (s.size < 8 * 1024L || isJunkCachePath(s.dbKey)) continue
                    val prev = existing[s.dbKey]
                    val needUpgradeDepth = s.isVideo && prev != null && prev.third < targetDepth
                    if (prev == null || prev.first != s.lastModified || prev.second != s.size || needUpgradeDepth) {
                        todo.add(s)
                    }
                }
                // Uu tien anh moi nhat truoc, video xu ly sau de anh len nhanh tuc thi
                todo.sortWith(compareBy<MediaSourceItem> { it.isVideo }.thenByDescending { it.lastModified })
                val total = todo.size
                lastDone.set(0)
                lastTotal.set(total)
                if (total == 0) {
                    activeProgress.get()?.invoke(0, 0)
                    return@Thread
                }

                val cursor = AtomicInteger(0)
                val decoders = 3
                val producerLatch = CountDownLatch(decoders)

                // 3 luong Producer giai ma anh/video truoc vao hang doi (ho tro ca File & Uri 3 vung)
                for (w in 0 until decoders) {
                    decodePool.execute {
                        try {
                            while (!stopFlag.get() && Siglip2Engine.lastError == null) {
                                val idx = cursor.getAndIncrement()
                                if (idx >= total) break
                                val s = todo[idx]
                                val decodedFrames: List<Pair<Long, Bitmap>> = try {
                                    when {
                                        s.file != null -> {
                                            if (!s.file.isFile || !s.file.canRead()) emptyList()
                                            else if (s.isVideo) decodeVideoFrames(s.file)
                                            else decodeThumb(s.file)?.let { listOf(0L to it) } ?: emptyList()
                                        }
                                        s.uri != null -> {
                                            if (s.isVideo) decodeVideoFramesUri(appCtx, s.uri)
                                            else decodeThumbUri(appCtx, s.uri)?.let { listOf(0L to it) } ?: emptyList()
                                        }
                                        else -> emptyList()
                                    }
                                } catch (_: Throwable) {
                                    emptyList()
                                }
                                val item = DecodedItem(s, decodedFrames)
                                var offered = false
                                while (!stopFlag.get() && Siglip2Engine.lastError == null && !offered) {
                                    offered = queue.offer(item, 250L, TimeUnit.MILLISECONDS)
                                }
                                if (!offered) item.recycleAll()
                            }
                        } finally {
                            producerLatch.countDown()
                        }
                    }
                }

                Thread({
                    try {
                        producerLatch.await()
                    } finally {
                        queue.put(DecodedItem(null, emptyList(), isPoison = true))
                    }
                }, "lfm-siglip-sentinel").start()

                // 1 luong Consumer doc quyen chay ONNX gom lo 6 anh/nhip -> toi uu Dimensity 9400+
                val pendingDb = ArrayList<SemanticVecDb.MediaVecRecord>(18)
                val pendingImages = ArrayList<DecodedItem>(6)
                var doneCount = 0

                fun flushDbIfNeeded(force: Boolean) {
                    if (pendingDb.isEmpty()) return
                    if (force || pendingDb.size >= 12) {
                        db.upsertBatch(ArrayList(pendingDb))
                        pendingDb.clear()
                        activeBatch.get()?.invoke()
                    }
                }

                fun runImageBatch() {
                    if (pendingImages.isEmpty()) return
                    val stepT0 = System.currentTimeMillis()
                    try {
                        val bmps = pendingImages.map { it.frames[0].second }
                        val vecs = Siglip2Engine.encodeBitmapsBatch(bmps)
                        val stepMs = (System.currentTimeMillis() - stepT0).coerceAtLeast(1L)
                        lastStepMs.set(stepMs / pendingImages.size.coerceAtLeast(1))
                        for (i in pendingImages.indices) {
                            val it = pendingImages[i]
                            val s = it.src ?: continue
                            val v = vecs.getOrNull(i)
                            if (v != null || Siglip2Engine.lastError == null) {
                                val frames = if (v != null) listOf(0L to v) else emptyList()
                                pendingDb.add(
                                    SemanticVecDb.MediaVecRecord(
                                        s.dbKey, s.lastModified, s.size,
                                        SemanticVecDb.KIND_IMAGE, frames
                                    )
                                )
                            }
                            doneCount++
                        }
                        lastDone.set(doneCount)
                        flushDbIfNeeded(false)
                        activeProgress.get()?.invoke(doneCount, total)
                    } finally {
                        for (it in pendingImages) it.recycleAll()
                        pendingImages.clear()
                    }
                }

                while (true) {
                    if (stopFlag.get() || Siglip2Engine.lastError != null) break
                    val item = queue.poll(300L, TimeUnit.MILLISECONDS) ?: continue
                    if (item.isPoison) break
                    val s = item.src ?: continue

                    if (item.frames.isEmpty()) {
                        if (Siglip2Engine.lastError == null) {
                            pendingDb.add(
                                SemanticVecDb.MediaVecRecord(
                                    s.dbKey, s.lastModified, s.size,
                                    if (s.isVideo) SemanticVecDb.KIND_VIDEO else SemanticVecDb.KIND_IMAGE,
                                    emptyList()
                                )
                            )
                        }
                        doneCount++
                        lastDone.set(doneCount)
                        flushDbIfNeeded(false)
                        if (doneCount % 8 == 0 || doneCount == total) {
                            activeProgress.get()?.invoke(doneCount, total)
                        }
                        continue
                    }

                    if (!s.isVideo && item.frames.size == 1) {
                        pendingImages.add(item)
                        if (pendingImages.size >= 6) {
                            runImageBatch()
                        }
                    } else {
                        runImageBatch()
                        val stepT0 = System.currentTimeMillis()
                        try {
                            val bmps = item.frames.map { it.second }
                            val vecs = Siglip2Engine.encodeBitmapsBatch(bmps)
                            val stepMs = (System.currentTimeMillis() - stepT0).coerceAtLeast(1L)
                            lastStepMs.set(stepMs)
                            val outFrames = ArrayList<Pair<Long, FloatArray>>(vecs.size)
                            for (i in item.frames.indices) {
                                val v = vecs.getOrNull(i)
                                if (v != null) outFrames.add(item.frames[i].first to v)
                            }
                            if (outFrames.isNotEmpty() || Siglip2Engine.lastError == null) {
                                pendingDb.add(
                                    SemanticVecDb.MediaVecRecord(
                                        s.dbKey, s.lastModified, s.size,
                                        SemanticVecDb.KIND_VIDEO, outFrames
                                    )
                                )
                            }
                            doneCount++
                            lastDone.set(doneCount)
                            flushDbIfNeeded(false)
                            activeProgress.get()?.invoke(doneCount, total)
                        } finally {
                            item.recycleAll()
                        }
                    }
                }

                runImageBatch()
                flushDbIfNeeded(true)
                // Don bitmap du trong hang doi neu dung som
                while (true) {
                    val left = queue.poll() ?: break
                    left.recycleAll()
                }
                activeProgress.get()?.invoke(doneCount, total)
            } catch (_: Throwable) {
                activeProgress.get()?.invoke(lastDone.get(), lastTotal.get())
            } finally {
                indexing.set(false)
            }
        }, "lfm-siglip-coordinator").start()
    }
}
