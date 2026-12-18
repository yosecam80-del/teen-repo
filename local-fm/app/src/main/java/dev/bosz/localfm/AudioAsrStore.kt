package dev.bosz.localfm

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class AudioAsrSegment(
    val startMs: Long,
    val text: String
)

data class AudioAsrHit(
    val path: String,
    val snippet: String,
    val timeMs: Long,
    val score: Int
)

/**
 * Bo rut am thanh PCM 16kHz mono bang giai ma phan cung Android (MediaExtractor + MediaCodec)
 * + bo tinh Log-Mel 80 kenh (Slaney) + chay Whisper-Small Int8 tren ONNX Runtime co san.
 */
object WhisperAsrEngine {
    const val MODEL_DIR_PATH = "/storage/emulated/0/LocalFM/models/whisper-small"
    private const val SAMPLE_RATE = 16000
    private const val CHUNK_SAMPLES = 480000 // 30s
    private const val N_FFT = 400
    private const val N_FREQS = 201
    private const val HOP_LENGTH = 160
    private const val N_FRAMES = 3000
    @Volatile private var N_MELS = 80
    @Volatile private var DEC_LAYERS = 12
    @Volatile private var DEC_HEADS = 12
    @Volatile private var DEC_HEAD_DIM = 64
    private const val MAX_DURATION_SEC = 600 // Gioi han 10 phut/tep de bao ve RAM

    private const val TOK_EOT = 50257
    private const val TOK_SOT = 50258
    private const val TOK_LANG_START = 50259
    private const val TOK_LANG_END = 50357
    private const val TOK_TRANSCRIBE = 50359
    private const val TOK_NOSPEECH = 50362
    private const val TOK_NOTIMESTAMPS = 50363
    private const val TOK_TS_BEGIN = 50364

    @Volatile var lastError: String? = null
        private set

    private val loadLock = Any()
    private val sessionRwLock = java.util.concurrent.locks.ReentrantReadWriteLock()
    @Volatile private var lastUsedAtMs: Long = 0L
    @Volatile private var ortEnv: OrtEnvironment? = null
    @Volatile private var encSess: OrtSession? = null
    @Volatile private var decSess: OrtSession? = null
    @Volatile private var idToTok: Array<String?>? = null
    @Volatile private var byteDecoder: Map<Char, Int>? = null
    @Volatile private var melFilters: FloatArray? = null // 80 * 201
    @Volatile private var hannWin: FloatArray? = null    // 400
    @Volatile private var dftCos: FloatArray? = null     // 201 * 400
    @Volatile private var dftSin: FloatArray? = null     // 201 * 400

    val AUDIO_EXTS = setOf("mp3", "m4a", "wav", "flac", "ogg", "opus", "aac", "amr", "wma", "3ga", "mid")
    val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts")

    fun isSupportedExt(ext: String): Boolean {
        val e = ext.lowercase(Locale.ROOT)
        return e in AUDIO_EXTS || e in VIDEO_EXTS
    }

    private fun resolveModelDir(): File = AiModelHub.audioDirFor()

    private fun resolveEncoderFile(dir: File): File? =
        listOf("encoder_model_fp16.onnx", "encoder_model.onnx")
            .map { File(dir, it) }
            .firstOrNull { it.isFile }

    private fun resolveDecoderFile(dir: File): File? =
        listOf("decoder_model_merged_int8.onnx", "decoder_model_merged_quantized.onnx", "decoder_model_merged_fp16.onnx", "decoder_model_merged.onnx")
            .map { File(dir, it) }
            .firstOrNull { it.isFile }

    fun isModelDirReady(dir: File): Boolean =
        resolveEncoderFile(dir) != null &&
            resolveDecoderFile(dir) != null &&
            File(dir, "vocab.json").isFile

    fun isModelReady(): Boolean = isModelDirReady(resolveModelDir())

    private fun closeSessionsLocked() {
        synchronized(loadLock) {
            runCatching { encSess?.close() }
            runCatching { decSess?.close() }
            encSess = null
            decSess = null
            idToTok = null
            byteDecoder = null
            melFilters = null
            lastError = null
        }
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
        if (encSess == null && decSess == null) return false
        if (minIdleMs > 0L && (System.currentTimeMillis() - lastUsedAtMs) < minIdleMs) return false
        if (!sessionRwLock.writeLock().tryLock()) return false
        return try {
            if (minIdleMs > 0L && (System.currentTimeMillis() - lastUsedAtMs) < minIdleMs) {
                false
            } else {
                val hadAny = encSess != null || decSess != null
                closeSessionsLocked()
                hadAny
            }
        } finally {
            sessionRwLock.writeLock().unlock()
        }
    }

    private fun ensureMathTables() {
        if (melFilters != null && dftCos != null) return
        // 1. Slaney Mel filterbank (80 x 201)
        val fMin = 0.0
        val fMax = SAMPLE_RATE / 2.0
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        fun hzToMel(f: Double) = if (f >= minLogHz) minLogMel + ln(f / minLogHz) / logStep else f / fSp
        fun melToHz(m: Double) = if (m >= minLogMel) minLogHz * exp(logStep * (m - minLogMel)) else fSp * m

        val allFreqs = DoubleArray(N_FREQS) { i -> fMax * i / (N_FREQS - 1) }
        val mMin = hzToMel(fMin)
        val mMax = hzToMel(fMax)
        val fPts = DoubleArray(N_MELS + 2) { i -> melToHz(mMin + (mMax - mMin) * i / (N_MELS + 1)) }
        val w = FloatArray(N_MELS * N_FREQS)
        for (i in 0 until N_MELS) {
            val dLo = fPts[i + 1] - fPts[i]
            val dHi = fPts[i + 2] - fPts[i + 1]
            val enorm = 2.0 / (fPts[i + 2] - fPts[i])
            val rowOff = i * N_FREQS
            for (k in 0 until N_FREQS) {
                val lower = (allFreqs[k] - fPts[i]) / dLo
                val upper = (fPts[i + 2] - allFreqs[k]) / dHi
                val v = max(0.0, min(lower, upper)) * enorm
                w[rowOff + k] = v.toFloat()
            }
        }
        melFilters = w

        // 2. Hann window (400)
        hannWin = FloatArray(N_FFT) { n -> (0.5 * (1.0 - cos(2.0 * PI * n / N_FFT))).toFloat() }

        // 3. Bang tra cos/sin DFT 400 diem (201 x 400)
        val cTab = FloatArray(N_FREQS * N_FFT)
        val sTab = FloatArray(N_FREQS * N_FFT)
        val twoPiOverN = 2.0 * PI / N_FFT
        for (k in 0 until N_FREQS) {
            val off = k * N_FFT
            for (n in 0 until N_FFT) {
                val ang = twoPiOverN * k * n
                cTab[off + n] = cos(ang).toFloat()
                sTab[off + n] = sin(ang).toFloat()
            }
        }
        dftCos = cTab
        dftSin = sTab
    }

    private fun ensureLoaded(): Boolean {
        if (encSess != null && decSess != null && idToTok != null) return true
        synchronized(loadLock) {
            if (encSess != null && decSess != null && idToTok != null) return true
            val dir = resolveModelDir()
            if (!isModelDirReady(dir)) {
                lastError = "Thiếu mô hình Whisper tại ${dir.path}"
                return false
            }
            return try {
                // Doc cau truc tang dong tu config.json (tuong thich Whisper Tiny / Base / Small / PhoWhisper)
                var layers = 12; var heads = 12; var dModel = 768; var mels = 80
                runCatching {
                    val cfgFile = File(dir, "config.json")
                    if (cfgFile.isFile) {
                        val c = JSONObject(cfgFile.readText(Charsets.UTF_8))
                        layers = c.optInt("decoder_layers", layers).coerceAtLeast(1)
                        heads = c.optInt("decoder_attention_heads", heads).coerceAtLeast(1)
                        dModel = c.optInt("d_model", dModel).coerceAtLeast(64)
                        mels = c.optInt("num_mel_bins", mels).coerceIn(80, 128)
                    }
                }
                if (mels != N_MELS) melFilters = null
                DEC_LAYERS = layers
                DEC_HEADS = heads
                DEC_HEAD_DIM = (dModel / heads).coerceAtLeast(16)
                N_MELS = mels
                ensureMathTables()
                // Nap vocab GPT-2 byte-level
                val vocabJson = JSONObject(File(dir, "vocab.json").readText(Charsets.UTF_8))
                val arr = arrayOfNulls<String>(51865)
                val keys = vocabJson.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val id = vocabJson.optInt(k, -1)
                    if (id in arr.indices) arr[id] = k
                }
                idToTok = arr

                val bs = ArrayList<Int>(256)
                for (b in '!'.code..'~'.code) bs.add(b)
                for (b in 0xA1..0xAC) bs.add(b)
                for (b in 0xAE..0xFF) bs.add(b)
                val cs = ArrayList<Int>(bs)
                var n = 0
                for (b in 0..255) {
                    if (!bs.contains(b)) {
                        bs.add(b)
                        cs.add(256 + n)
                        n++
                    }
                }
                val bDec = HashMap<Char, Int>(512)
                for (i in bs.indices) bDec[cs[i].toChar()] = bs[i]
                byteDecoder = bDec

                val env = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(4)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val encFile = resolveEncoderFile(dir) ?: throw IllegalStateException("Thiếu encoder_model_fp16.onnx")
                encSess = env.createSession(encFile.path, opts)
                val decFile = resolveDecoderFile(dir) ?: throw IllegalStateException("Thiếu decoder_model_merged")
                decSess = env.createSession(decFile.path, opts)
                ortEnv = env
                lastError = null
                true
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                Log.w("LocalFM", "WhisperAsrEngine load error: $lastError")
                false
            }
        }
    }

    private fun decodeTokenIds(ids: List<Int>): String {
        val arr = idToTok ?: return ""
        val bDec = byteDecoder ?: return ""
        val out = ByteArrayOutputStream(ids.size * 4)
        for (id in ids) {
            if (id < 0 || id >= TOK_EOT) continue
            val tok = arr.getOrNull(id) ?: continue
            for (ch in tok) {
                val b = bDec[ch]
                if (b != null) out.write(b)
            }
        }
        return out.toString("UTF-8").trim()
    }

    private fun computeLogMel(pcm: FloatArray): FloatArray {
        val melW = melFilters!!
        val win = hannWin!!
        val cTab = dftCos!!
        val sTab = dftSin!!

        // Reflect pad 200 dau va 200 cuoi
        val padded = FloatArray(CHUNK_SAMPLES + N_FFT)
        for (i in 0 until 200) padded[i] = pcm[200 - i]
        System.arraycopy(pcm, 0, padded, 200, CHUNK_SAMPLES)
        for (i in 0 until 200) padded[200 + CHUNK_SAMPLES + i] = pcm[CHUNK_SAMPLES - 2 - i]

        val outMel = FloatArray(N_MELS * N_FRAMES)
        val frame = FloatArray(N_FFT)
        val power = FloatArray(N_FREQS)
        var maxVal = -1e9f

        for (t in 0 until N_FRAMES) {
            val base = t * HOP_LENGTH
            for (n in 0 until N_FFT) frame[n] = padded[base + n] * win[n]

            for (k in 0 until N_FREQS) {
                val off = k * N_FFT
                var re = 0f
                var im = 0f
                for (n in 0 until N_FFT) {
                    val x = frame[n]
                    re += x * cTab[off + n]
                    im -= x * sTab[off + n]
                }
                power[k] = re * re + im * im
            }

            for (m in 0 until N_MELS) {
                val mOff = m * N_FREQS
                var sum = 0f
                for (k in 0 until N_FREQS) sum += melW[mOff + k] * power[k]
                val lg = log10(max(sum, 1e-10f))
                outMel[m * N_FRAMES + t] = lg
                if (lg > maxVal) maxVal = lg
            }
        }

        val floorVal = maxVal - 8.0f
        for (i in outMel.indices) {
            val clamped = max(outMel[i], floorVal)
            outMel[i] = (clamped + 4.0f) * 0.25f
        }
        return outMel
    }

    private fun argmax(arr: FloatArray, from: Int, toExclusive: Int): Int {
        var bestIdx = from
        var bestVal = Float.NEGATIVE_INFINITY
        for (i in from until toExclusive) {
            if (arr[i] > bestVal) {
                bestVal = arr[i]
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun softmaxProb(arr: FloatArray, targetIdx: Int): Float {
        var mx = Float.NEGATIVE_INFINITY
        for (v in arr) if (v > mx) mx = v
        var sum = 0.0
        for (v in arr) sum += exp((v - mx).toDouble())
        return (exp((arr[targetIdx] - mx).toDouble()) / max(sum, 1e-12)).toFloat()
    }

    /**
     * Boc loi 1 khuc 30s (pcm480k: 480000 mau 16kHz mono) thanh danh sach cau co moc giay.
     */
    fun transcribeChunk30s(pcm480k: FloatArray, chunkStartMs: Long): List<AudioAsrSegment> {
        if (!ensureLoaded()) return emptyList()
        var sumSq = 0.0
        for (v in pcm480k) sumSq += (v * v).toDouble()
        val rms = sqrt(sumSq / pcm480k.size).toFloat()
        if (rms < 0.008f) return emptyList() // Doan im lang -> bo qua chong ao giac

        val env = ortEnv ?: return emptyList()
        val enc = encSess ?: return emptyList()
        val dec = decSess ?: return emptyList()

        val logMel = computeLogMel(pcm480k)
        val encTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(logMel), longArrayOf(1L, N_MELS.toLong(), N_FRAMES.toLong()))
        var encResult: OrtSession.Result? = null
        var hiddenTensor: OnnxTensor? = null
        val emptyKv = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1L, DEC_HEADS.toLong(), 0L, DEC_HEAD_DIM.toLong()))
        val falseBool = OnnxTensor.createTensor(env, booleanArrayOf(false))
        val trueBool = OnnxTensor.createTensor(env, booleanArrayOf(true))

        val encKvTensors = arrayOfNulls<OnnxTensor>(DEC_LAYERS * 2)
        var decKvTensors = arrayOfNulls<OnnxTensor>(DEC_LAYERS * 2)
        val resultsToClose = ArrayList<OrtSession.Result>(128)

        try {
            encResult = enc.run(mapOf("input_features" to encTensor))
            hiddenTensor = encResult[0] as OnnxTensor

            // Buoc 0: Tu nhan ngon ngu + kiem xac suat khong co tieng noi (<|nospeech|>)
            val langId: Int
            run {
                val ids0 = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(TOK_SOT.toLong())), longArrayOf(1L, 1L))
                val feeds0 = HashMap<String, OnnxTensor>(52)
                feeds0["input_ids"] = ids0
                feeds0["encoder_hidden_states"] = hiddenTensor
                feeds0["use_cache_branch"] = falseBool
                for (i in 0 until DEC_LAYERS) {
                    feeds0["past_key_values.$i.decoder.key"] = emptyKv
                    feeds0["past_key_values.$i.decoder.value"] = emptyKv
                    feeds0["past_key_values.$i.encoder.key"] = emptyKv
                    feeds0["past_key_values.$i.encoder.value"] = emptyKv
                }
                val r0 = dec.run(feeds0)
                ids0.close()
                try {
                    val logits3d = r0[0].value as Array<Array<FloatArray>>
                    val lastLogits = logits3d[0][0]
                    val noSpeechProb = softmaxProb(lastLogits, TOK_NOSPEECH)
                    if (noSpeechProb > 0.65f && rms < 0.045f) return emptyList()
                    langId = AiModelHub.activeAudioLang.tokenId ?: argmax(lastLogits, TOK_LANG_START, TOK_LANG_END + 1)
                } finally {
                    r0.close()
                }
            }

            // Buoc 1: Nap prefix [<|sot|>, lang, <|transcribe|>] de lay KV-cache & ep moc giay dau
            val ids1 = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(TOK_SOT.toLong(), langId.toLong(), TOK_TRANSCRIBE.toLong())),
                longArrayOf(1L, 3L)
            )
            val feeds1 = HashMap<String, OnnxTensor>(52)
            feeds1["input_ids"] = ids1
            feeds1["encoder_hidden_states"] = hiddenTensor
            feeds1["use_cache_branch"] = falseBool
            for (i in 0 until DEC_LAYERS) {
                feeds1["past_key_values.$i.decoder.key"] = emptyKv
                feeds1["past_key_values.$i.decoder.value"] = emptyKv
                feeds1["past_key_values.$i.encoder.key"] = emptyKv
                feeds1["past_key_values.$i.encoder.value"] = emptyKv
            }
            val r1 = dec.run(feeds1)
            ids1.close()
            resultsToClose.add(r1)

            for (i in 0 until DEC_LAYERS) {
                decKvTensors[i * 2] = r1[1 + i * 4] as OnnxTensor
                decKvTensors[i * 2 + 1] = r1[1 + i * 4 + 1] as OnnxTensor
                encKvTensors[i * 2] = r1[1 + i * 4 + 2] as OnnxTensor
                encKvTensors[i * 2 + 1] = r1[1 + i * 4 + 3] as OnnxTensor
            }

            val firstLogits = (r1[0].value as Array<Array<FloatArray>>)[0][2]
            // Ep token dau tien la moc thoi gian (>= 50364) de luon co moc giay
            var nextTok = argmax(firstLogits, TOK_TS_BEGIN, firstLogits.size)
            val gen = ArrayList<Int>(160)
            var lastTsTok = nextTok

            for (step in 0 until 150) {
                if (nextTok == TOK_EOT) break
                gen.add(nextTok)
                if (gen.size >= 8) {
                    val n = gen.size
                    if (gen[n - 1] == gen[n - 5] && gen[n - 2] == gen[n - 6] &&
                        gen[n - 3] == gen[n - 7] && gen[n - 4] == gen[n - 8]
                    ) break
                }

                val stepIds = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(nextTok.toLong())), longArrayOf(1L, 1L))
                val fStep = HashMap<String, OnnxTensor>(52)
                fStep["input_ids"] = stepIds
                fStep["encoder_hidden_states"] = hiddenTensor
                fStep["use_cache_branch"] = trueBool
                for (i in 0 until DEC_LAYERS) {
                    fStep["past_key_values.$i.decoder.key"] = decKvTensors[i * 2]!!
                    fStep["past_key_values.$i.decoder.value"] = decKvTensors[i * 2 + 1]!!
                    fStep["past_key_values.$i.encoder.key"] = encKvTensors[i * 2]!!
                    fStep["past_key_values.$i.encoder.value"] = encKvTensors[i * 2 + 1]!!
                }
                val rStep = dec.run(fStep)
                stepIds.close()
                resultsToClose.add(rStep)

                val nextDecKv = arrayOfNulls<OnnxTensor>(DEC_LAYERS * 2)
                for (i in 0 until DEC_LAYERS) {
                    nextDecKv[i * 2] = rStep[1 + i * 4] as OnnxTensor
                    nextDecKv[i * 2 + 1] = rStep[1 + i * 4 + 1] as OnnxTensor
                }
                decKvTensors = nextDecKv

                val logits = (rStep[0].value as Array<Array<FloatArray>>)[0][0]
                // Chan token notimestamps & chan moc giay quay nguoc
                logits[TOK_NOTIMESTAMPS] = Float.NEGATIVE_INFINITY
                for (ts in TOK_TS_BEGIN until lastTsTok) logits[ts] = Float.NEGATIVE_INFINITY
                nextTok = argmax(logits, 0, logits.size)
                if (nextTok >= TOK_TS_BEGIN) lastTsTok = nextTok
            }

            // Gom thanh tung cau kem moc giay
            val segs = ArrayList<AudioAsrSegment>(8)
            var curMs = chunkStartMs
            val buf = ArrayList<Int>(64)
            for (tid in gen) {
                if (tid >= TOK_TS_BEGIN) {
                    val tsMs = chunkStartMs + ((tid - TOK_TS_BEGIN) * 20L)
                    if (buf.isNotEmpty()) {
                        val txt = cleanTranscript(decodeTokenIds(buf))
                        if (txt.isNotEmpty()) segs.add(AudioAsrSegment(curMs, txt))
                        buf.clear()
                    }
                    curMs = tsMs
                } else {
                    buf.add(tid)
                }
            }
            if (buf.isNotEmpty()) {
                val txt = cleanTranscript(decodeTokenIds(buf))
                if (txt.isNotEmpty()) segs.add(AudioAsrSegment(curMs, txt))
            }
            return segs
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            Log.w("LocalFM", "WhisperAsrEngine transcribe error: $lastError")
            return emptyList()
        } finally {
            for (r in resultsToClose) runCatching { r.close() }
            runCatching { encResult?.close() }
            runCatching { encTensor.close() }
            runCatching { emptyKv.close() }
            runCatching { falseBool.close() }
            runCatching { trueBool.close() }
        }
    }

    private fun cleanTranscript(raw: String): String {
        val s = raw.trim().replace(Regex("\\s+"), " ")
        if (s.length < 2) return ""
        // Loc cac nhan ao giac kieu [Music], [두 번째 요리], (Nhac)
        if ((s.startsWith("[") && s.endsWith("]")) || (s.startsWith("(") && s.endsWith(")"))) return ""
        return s
    }

    /**
     * Doc the thong tin nhac nhung san (Ten bai, Ca si, Album, The loai) — 0 ton AI.
     */
    fun extractMediaTags(context: Context, file: File?, uri: Uri?): String {
        val mmr = MediaMetadataRetriever()
        return try {
            when {
                file != null -> mmr.setDataSource(file.path)
                uri != null -> mmr.setDataSource(context, uri)
                else -> return ""
            }
            val parts = ArrayList<String>(4)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            parts.joinToString(" • ")
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { mmr.release() }
        }
    }

    /**
     * Giai ma file Nhac / Video sang PCM 16kHz mono bang MediaExtractor + MediaCodec.
     */
    fun decodeToPcm16k(context: Context, file: File?, uri: Uri?, maxSec: Int = MAX_DURATION_SEC): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            when {
                file != null -> extractor.setDataSource(file.path)
                uri != null -> extractor.setDataSource(context, uri, null)
                else -> return null
            }
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    format = fmt
                    break
                }
            }
            if (audioTrack < 0 || format == null) return null
            extractor.selectTrack(audioTrack)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcCh = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val maxOutSamples = maxSec * SAMPLE_RATE
            val outChunks = ArrayList<FloatArray>(32)
            var totalOut = 0
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var fracPos = 0.0

            while (!sawOutputEos && totalOut < maxOutSamples) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sz = extractor.readSampleData(inBuf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx >= 0) {
                    if (info.size > 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val shortCount = info.size / 2
                        val frames = shortCount / max(srcCh, 1)
                        if (frames > 0) {
                            val mono = FloatArray(frames)
                            val sb = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            if (srcCh == 1) {
                                for (i in 0 until frames) mono[i] = sb.get() / 32768f
                            } else {
                                for (i in 0 until frames) {
                                    var acc = 0f
                                    for (c in 0 until srcCh) acc += sb.get()
                                    mono[i] = (acc / srcCh) / 32768f
                                }
                            }
                            if (srcRate == SAMPLE_RATE) {
                                outChunks.add(mono)
                                totalOut += mono.size
                            } else {
                                val step = srcRate.toDouble() / SAMPLE_RATE.toDouble()
                                val est = ((frames - fracPos) / step).toInt().coerceAtLeast(0) + 1
                                val res = FloatArray(est)
                                var w = 0
                                var p = fracPos
                                while (p < frames - 1 && w < est) {
                                    val i0 = p.toInt()
                                    val frac = (p - i0).toFloat()
                                    res[w++] = mono[i0] * (1f - frac) + mono[i0 + 1] * frac
                                    p += step
                                }
                                fracPos = p - frames
                                if (fracPos < 0.0) fracPos = 0.0
                                if (w > 0) {
                                    val trimmed = if (w == res.size) res else res.copyOf(w)
                                    outChunks.add(trimmed)
                                    totalOut += w
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawOutputEos = true
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcCh = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }

            if (totalOut == 0) return null
            val finalLen = min(totalOut, maxOutSamples)
            val result = FloatArray(finalLen)
            var pos = 0
            for (c in outChunks) {
                val copyLen = min(c.size, finalLen - pos)
                if (copyLen <= 0) break
                System.arraycopy(c, 0, result, pos, copyLen)
                pos += copyLen
            }
            result
        } catch (t: Throwable) {
            Log.w("LocalFM", "decodeToPcm16k error: ${t.message}")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Boc toan bo file Nhac/Video thanh danh sach doan loi kem moc giay.
     */
    fun transcribeMedia(context: Context, file: File?, uri: Uri?, maxSec: Int = MAX_DURATION_SEC): List<AudioAsrSegment> {
        sessionRwLock.readLock().lock()
        try {
            lastUsedAtMs = System.currentTimeMillis()
        val segs = ArrayList<AudioAsrSegment>(16)
        val tags = extractMediaTags(context, file, uri)
        if (tags.isNotBlank()) segs.add(AudioAsrSegment(0L, "🎵 $tags"))

        if (!isModelReady()) return segs
        val pcm = decodeToPcm16k(context, file, uri, maxSec) ?: return segs
        var offset = 0
        while (offset < pcm.size) {
            val rem = pcm.size - offset
            if (rem < SAMPLE_RATE / 3) break // Bo duoi < 0.33s
            val chunk = FloatArray(CHUNK_SAMPLES)
            System.arraycopy(pcm, offset, chunk, 0, min(rem, CHUNK_SAMPLES))
            val startMs = (offset.toLong() * 1000L) / SAMPLE_RATE.toLong()
            segs.addAll(transcribeChunk30s(chunk, startMs))
            offset += CHUNK_SAMPLES
        }
        return segs
            } finally {
            lastUsedAtMs = System.currentTimeMillis()
            sessionRwLock.readLock().unlock()
        }
    }
}

/**
 * Kho SQLite FTS4 2 tang cho loi noi/loi hat AI Am thanh (localfm_audio_asr_v1.db).
 */
class AudioAsrDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "localfm_audio_asr_v1.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS asr_meta (
                path TEXT PRIMARY KEY,
                mtime INTEGER NOT NULL,
                size INTEGER NOT NULL,
                seg_count INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS asr_fts USING fts4(
                path,
                time_ms,
                raw_text,
                norm_text,
                notindexed=path,
                notindexed=time_ms,
                notindexed=raw_text
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun isUpToDate(path: String, mtime: Long, size: Long): Boolean {
        val db = readableDatabase
        db.rawQuery("SELECT mtime, size FROM asr_meta WHERE path = ? LIMIT 1", arrayOf(path)).use { c ->
            if (!c.moveToFirst()) return false
            return c.getLong(0) == mtime && c.getLong(1) == size
        }
    }

    fun indexedCount(): Int {
        val db = readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM asr_meta", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun saveTranscript(path: String, mtime: Long, size: Long, segments: List<AudioAsrSegment>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("asr_fts", "path = ?", arrayOf(path))
            for (seg in segments) {
                val raw = seg.text.trim()
                if (raw.isEmpty()) continue
                val norm = SearchEngine.normalizeVietnamese(raw)
                db.execSQL(
                    "INSERT INTO asr_fts(path, time_ms, raw_text, norm_text) VALUES (?, ?, ?, ?)",
                    arrayOf<Any>(path, seg.startMs, raw, norm)
                )
            }
            db.execSQL(
                "INSERT OR REPLACE INTO asr_meta(path, mtime, size, seg_count) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(path, mtime, size, segments.size)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun ftsTokensOf(raw: String): List<String> =
        raw.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    private fun formatTimeMmSs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.ROOT, "%02d:%02d", totalSec / 60L, totalSec % 60L)
    }

    fun searchAudio(
        tokens: List<String>,
        pathPrefix: String?,
        limit: Int = 80,
        phrases: List<String> = emptyList(),
        excludeTokens: List<String> = emptyList()
    ): List<AudioAsrHit> {
        val cleanInc = tokens.flatMap { ftsTokensOf(it) }.distinct()
        val cleanPhrases = phrases.map { ftsTokensOf(it) }.filter { it.isNotEmpty() }
        val cleanExc = excludeTokens.flatMap { ftsTokensOf(it) }.distinct()
        if (cleanInc.isEmpty() && cleanPhrases.isEmpty()) return emptyList()

        val prefixLike = pathPrefix?.let { "$it%" }
        val bestByPath = LinkedHashMap<String, AudioAsrHit>(limit)

        fun runTier(matchExpr: String, tierBonus: Int) {
            if (matchExpr.isBlank()) return
            val sql = if (prefixLike != null) {
                "SELECT path, time_ms, raw_text, norm_text FROM asr_fts WHERE asr_fts MATCH ? AND path LIKE ? LIMIT ?"
            } else {
                "SELECT path, time_ms, raw_text, norm_text FROM asr_fts WHERE asr_fts MATCH ? LIMIT ?"
            }
            val args = if (prefixLike != null) {
                arrayOf(matchExpr, prefixLike, (limit * 3).toString())
            } else {
                arrayOf(matchExpr, (limit * 3).toString())
            }
            try {
                readableDatabase.rawQuery(sql, args).use { c ->
                    while (c.moveToNext()) {
                        val p = c.getString(0) ?: continue
                        val tMs = c.getLong(1)
                        val raw = c.getString(2) ?: ""
                        val norm = c.getString(3) ?: ""
                        if (cleanExc.isNotEmpty() && cleanExc.any { norm.contains(it) }) continue
                        val sc = tierBonus + cleanInc.count { norm.contains(it) } * 15
                        val badge = "[🎙 ${formatTimeMmSs(tMs)}] $raw"
                        val prev = bestByPath[p]
                        if (prev == null || sc > prev.score) {
                            bestByPath[p] = AudioAsrHit(p, badge, tMs, sc)
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w("LocalFM", "AudioAsrDb search error: ${t.message}")
            }
        }

        // Tang 1: Nguyen cum / nguyen tu
        val exactParts = ArrayList<String>()
        for (ph in cleanPhrases) exactParts.add("\"${ph.joinToString(" ")}\"")
        if (cleanInc.size >= 2) exactParts.add("\"${cleanInc.joinToString(" ")}\"")
        else if (cleanInc.size == 1) exactParts.add(cleanInc[0])
        if (exactParts.isNotEmpty()) runTier(exactParts.joinToString(" "), 230)

        // Tang 2: Dau tu (prefix*)
        if (bestByPath.size < limit) {
            val preParts = ArrayList<String>()
            for (ph in cleanPhrases) preParts.add("\"${ph.joinToString(" ")}\"")
            for (t in cleanInc) preParts.add("${t}*")
            if (preParts.isNotEmpty()) runTier(preParts.joinToString(" "), 165)
        }

        return bestByPath.values.sortedByDescending { it.score }.take(limit)
    }

    fun pruneMissingPaths(pathPrefix: String, alivePaths: Set<String>): Int {
        val stale = ArrayList<String>()
        readableDatabase.rawQuery("SELECT path FROM asr_meta WHERE path LIKE ?", arrayOf("$pathPrefix%")).use { c ->
            while (c.moveToNext()) {
                val p = c.getString(0) ?: continue
                if (p !in alivePaths) stale.add(p)
            }
        }
        if (stale.isEmpty()) return 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in stale) {
                db.delete("asr_fts", "path = ?", arrayOf(p))
                db.delete("asr_meta", "path = ?", arrayOf(p))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return stale.size
    }

    fun optimizeIndex() {
        runCatching { writableDatabase.execSQL("INSERT INTO asr_fts(asr_fts) VALUES('optimize')") }
    }

    companion object {
        @Volatile private var instance: AudioAsrDb? = null
        fun get(context: Context): AudioAsrDb =
            instance ?: synchronized(this) {
                instance ?: AudioAsrDb(context.applicationContext).also { instance = it }
            }
        fun checkpointForBackup() {
            synchronized(this) {
                val db = instance ?: return
                try {
                    db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
                        c.moveToFirst()
                    }
                } catch (e: Exception) {
                    android.util.Log.w("LocalFM", "AudioAsrDb.checkpointForBackup: ${e.message}")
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
                    android.util.Log.w("LocalFM", "AudioAsrDb.closeAndReset: ${e.message}")
                }
            }
        }
    }
}

/**
 * Bo hoc nen AI Am thanh 3 vung (May + Termux + Vung sau).
 */
object AudioAsrIndexer {
    data class LiveState(
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val currentName: String = "",
        val stopped: Boolean = false
    )

    private val running = AtomicBoolean(false)
    private val stopFlag = AtomicBoolean(false)
    private val stateRef = AtomicReference(LiveState())

    fun liveState(): LiveState = stateRef.get()
    fun isIndexing(): Boolean = running.get()
    fun requestStop() { stopFlag.set(true) }

    fun indexSourcesBlocking(
        context: Context,
        sources: List<SemanticIndexer.MediaSourceItem>,
        onProgress: (Int, Int, String) -> Unit
    ) {
        if (!running.compareAndSet(false, true)) return
        stopFlag.set(false)
        val db = AudioAsrDb.get(context)
        try {
            val todo = sources.filter { !db.isUpToDate(it.dbKey, it.lastModified, it.size) }
            val total = todo.size
            stateRef.set(LiveState(running = true, done = 0, total = total, currentName = ""))
            if (total == 0) {
                onProgress(0, 0, "")
                return
            }
            var done = 0
            for (src in todo) {
                if (stopFlag.get()) break
                val name = src.file?.name ?: src.dbKey.substringAfterLast('/')
                stateRef.set(LiveState(running = true, done = done, total = total, currentName = name))
                onProgress(done, total, name)
                val segs = WhisperAsrEngine.transcribeMedia(context, src.file, src.uri)
                db.saveTranscript(src.dbKey, src.lastModified, src.size, segs)
                done++
                stateRef.set(LiveState(running = true, done = done, total = total, currentName = name))
                onProgress(done, total, name)
            }
        } finally {
            val cur = stateRef.get()
            stateRef.set(cur.copy(running = false, stopped = stopFlag.get()))
            running.set(false)
        }
    }
}
