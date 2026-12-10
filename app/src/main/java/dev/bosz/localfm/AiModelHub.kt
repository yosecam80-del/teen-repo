package dev.bosz.localfm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale

enum class AiModelKind { VISION, AUDIO }

/**
 * Muc hoc nong / sau theo khung hinh Video (anh tinh luon 100% chuan net).
 * Moi muc deu qua bo loc khung den / mo va loai trung lap de dam bao do chinh xac.
 */
enum class AiFrameDepth(
    val level: Int,
    val label: String,
    val shortDesc: String,
    val maxFrames: Int,
    val stepMs: Long,
    val detailGuide: String
) {
    SHALLOW(
        level = 1,
        label = "Nông (Nhanh)",
        shortDesc = "Tối đa 3 khung nét/video (đầu–giữa–cuối)",
        maxFrames = 3,
        stepMs = 15_000L,
        detailGuide = "Quét nhanh gấp 2x, hợp máy nhiều video ngắn hoặc xem tổng quan. Tự tránh khung đen/mờ."
    ),
    BALANCED(
        level = 2,
        label = "Cân bằng",
        shortDesc = "Tối đa 6 khung nét/video (~8 giây/khung)",
        maxFrames = 6,
        stepMs = 8_000L,
        detailGuide = "Khuyên dùng hằng ngày: cân đối giữa tốc độ học nền và khả năng bắt đúng cảnh chính trong video."
    ),
    DEEP(
        level = 3,
        label = "Sâu (Kỹ)",
        shortDesc = "Tối đa 12 khung nét/video (~4 giây/khung)",
        maxFrames = 12,
        stepMs = 4_000L,
        detailGuide = "Bắt tốt video đổi cảnh nhiều lần. Nếu tăng từ Nông/Cân bằng lên Sâu, máy tự học bù riêng phần video chưa đủ sâu."
    ),
    ULTRA(
        level = 4,
        label = "Siêu sâu",
        shortDesc = "Tối đa 24 khung nét/video (~2 giây/khung)",
        maxFrames = 24,
        stepMs = 2_000L,
        detailGuide = "Bắt sát từng khoảnh khắc chuyển cảnh trong clip dài; tốn thời gian học và dung lượng ngăn vector hơn."
    );

    companion object {
        fun fromLevel(lv: Int): AiFrameDepth = values().firstOrNull { it.level == lv } ?: BALANCED
    }
}

enum class AudioLangHint(val code: String, val label: String, val tokenId: Int?) {
    AUTO("auto", "Tự nhận diện", null),
    VI("vi", "Ép Tiếng Việt", 50278),
    EN("en", "Ép Tiếng Anh", 50259),
    JA("ja", "Ép Tiếng Nhật", 50266);

    companion object {
        fun fromCode(code: String?): AudioLangHint = values().firstOrNull { it.code == code } ?: AUTO
    }
}

data class AiModelPreset(
    val id: String,
    val folderName: String,
    val displayName: String,
    val kind: AiModelKind,
    val approxSize: String,
    val speedNote: String,
    val usageGuide: String,
    val whenToPick: String,
    val requiredFilesHint: String,
    val termuxDownloadCmd: String,
    val isCustomFolder: Boolean = false
)

data class VectorSlotStat(
    val modelId: String,
    val dbName: String,
    val indexedCount: Int,
    val dbBytes: Long,
    val isActive: Boolean
)

/**
 * Trung tam cau hinh & quan ly mo hinh AI (Anh/Video + Am thanh) + Xep ngan kho vector theo tung model.
 */
object AiModelHub {
    const val MODELS_ROOT = "/storage/emulated/0/LocalFM/models"
    private const val PREF_NAME = "localfm_ai_hub_v1"
    private const val KEY_VISION_ID = "vision_model_id"
    private const val KEY_AUDIO_ID = "audio_model_id"
    private const val KEY_FRAME_DEPTH = "video_frame_depth"
    private const val KEY_AUDIO_LANG = "audio_lang_hint"

    const val DEFAULT_VISION_ID = "siglip2"
    const val DEFAULT_AUDIO_ID = "whisper-small"

    @Volatile var activeVisionModelId: String = DEFAULT_VISION_ID
        private set
    @Volatile var activeAudioModelId: String = DEFAULT_AUDIO_ID
        private set
    @Volatile var activeFrameDepth: AiFrameDepth = AiFrameDepth.BALANCED
        private set
    @Volatile var activeAudioLang: AudioLangHint = AudioLangHint.AUTO
        private set

    data class DownloadStatus(
        val state: String, // DOWNLOADING | DONE | ERROR
        val pct: Int,
        val doneFiles: Int,
        val totalFiles: Int,
        val message: String
    )

    fun readDownloadStatus(modelId: String): DownloadStatus? {
        val f = File(MODELS_ROOT, ".dl_${sanitizeId(modelId)}.status")
        if (!f.isFile) return null
        val raw = runCatching { f.readText(Charsets.UTF_8).trim() }.getOrNull() ?: return null
        val parts = raw.split("|", limit = 5)
        if (parts.size < 5) return null
        return DownloadStatus(
            state = parts[0],
            pct = parts[1].toIntOrNull() ?: 0,
            doneFiles = parts[2].toIntOrNull() ?: 0,
            totalFiles = parts[3].toIntOrNull() ?: 0,
            message = parts[4]
        )
    }

    private val builtInPresets: List<AiModelPreset> = listOf(
        AiModelPreset(
            id = "siglip2",
            folderName = "siglip2",
            displayName = "SigLIP 2 Base (224px — Mặc định)",
            kind = AiModelKind.VISION,
            approxSize = "~365 MB",
            speedNote = "Nhanh • 768 chiều • Hiểu tốt cả tiếng Việt & Anh",
            usageGuide = "Mô hình chuẩn mặc định để tìm ảnh & khung hình video bằng câu mô tả đời thường (ví dụ: 'mèo nằm trên ghế', 'hóa đơn chuyển khoản').",
            whenToPick = "Dùng hằng ngày cho mọi máy; giữ sẵn kho vector ngăn gốc (localfm_semantic_v1.db).",
            requiredFilesHint = "vision_model_int8.onnx, text_model_int8.onnx, tokenizer.model",
            termuxDownloadCmd = "bash ~/local-fm/scripts/download-model.sh siglip2"
        ),
        AiModelPreset(
            id = "siglip2-large-256",
            folderName = "siglip2-large-256",
            displayName = "SigLIP 2 Large (256px — Sắc nét hơn)",
            kind = AiModelKind.VISION,
            approxSize = "~850 MB",
            speedNote = "Mạnh hơn Base • 1024 chiều • Ngăn vector riêng biệt",
            usageGuide = "Bản lớn hơn cùng họ SigLIP 2 (tự nhận cỡ ảnh 256px & chiều vector 1024). Có ngăn lưu vector riêng nên đổi qua lại không mất dữ liệu ngăn gốc.",
            whenToPick = "Khi muốn bắt chi tiết vật thể tốt hơn Base mà vẫn nhẹ hơn SO400M.",
            requiredFilesHint = "vision_model_int8.onnx, text_model_int8.onnx, tokenizer.model",
            termuxDownloadCmd = "bash ~/local-fm/scripts/download-model.sh siglip2-large-256"
        ),
        AiModelPreset(
            id = "siglip2-so400m",
            folderName = "siglip2-so400m",
            displayName = "SigLIP 2 SO400M (384px — Cực nét)",
            kind = AiModelKind.VISION,
            approxSize = "~1.1 GB",
            speedNote = "Đỉnh nhất họ SigLIP 2 • 1152 chiều • Học nền chậm hơn ~2.5x",
            usageGuide = "Nhìn rõ vật thể nhỏ và cảnh phức tạp nhất (384px). Lưu ở ngăn SQLite riêng biệt.",
            whenToPick = "Khi mày có kho ảnh quan trọng cần độ chuẩn cao nhất và sẵn sàng để máy học nền lúc sạc.",
            requiredFilesHint = "vision_model_int8.onnx, text_model_int8.onnx, tokenizer.model",
            termuxDownloadCmd = "bash ~/local-fm/scripts/download-model.sh siglip2-so400m"
        ),
        AiModelPreset(
            id = "whisper-small",
            folderName = "whisper-small",
            displayName = "Whisper-Small (Đa ngữ — Mặc định)",
            kind = AiModelKind.AUDIO,
            approxSize = "~320 MB",
            speedNote = "Chuẩn • ~2.5s cho mỗi khúc 30 giây âm thanh",
            usageGuide = "Nghe tốt tiếng Việt, Anh, Nhật, Hàn kể cả khi có nhạc nền dày (video TikTok, ghi âm bài giảng, nhạc có lời). Tự gắn mốc giây từng câu.",
            whenToPick = "Lựa chọn cân bằng nhất cho đa số video & ghi âm trên máy.",
            requiredFilesHint = "encoder_model_fp16.onnx, decoder_model_merged_int8.onnx, vocab.json",
            termuxDownloadCmd = "bash ~/local-fm/scripts/download-model.sh whisper-small"
        ),
        AiModelPreset(
            id = "phowhisper-base",
            folderName = "phowhisper-base",
            displayName = "VinAI PhoWhisper-Base (Chuyên Tiếng Việt)",
            kind = AiModelKind.AUDIO,
            approxSize = "~192 MB",
            speedNote = "Nhanh gấp ~2x Small • Huấn luyện sâu cho giọng Việt",
            usageGuide = "Mô hình chuyên trị tiếng Việt vùng miền (Bắc/Trung/Nam, nói nhanh). Nên bật kèm công tắc 'Ép Tiếng Việt' phía trên.",
            whenToPick = "Khi kho ghi âm/video chủ yếu là tiếng Việt khó nghe hoặc muốn chạy nhanh hơn Whisper-Small.",
            requiredFilesHint = "encoder_model_fp16.onnx, decoder_model_merged_int8.onnx, vocab.json",
            termuxDownloadCmd = "bash ~/local-fm/scripts/download-model.sh phowhisper-base"
        ),
        AiModelPreset(
            id = "whisper-base",
            folderName = "whisper-base",
            displayName = "Whisper-Base (Nhẹ & Nhanh 2x)",
            kind = AiModelKind.AUDIO,
            approxSize = "~92 MB",
            speedNote = "Nhanh gấp ~2x • Nhẹ RAM hơn một nửa",
            usageGuide = "Bản gọn nhẹ cùng họ Whisper (tự đọc số tầng/đầu từ config.json). Rất hợp khi cần quét hàng trăm file ghi âm giọng rõ, ít tạp âm.",
            whenToPick = "Ghi âm cuộc họp, podcast giọng nói rõ, hoặc muốn học nền âm thanh siêu nhanh.",
            requiredFilesHint = "encoder_model_fp16.onnx, decoder_model_merged_int8.onnx, vocab.json",
            termuxDownloadCmd = "bash ~/local-fm/scripts/download-model.sh whisper-base"
        ),
        AiModelPreset(
            id = "whisper-tiny",
            folderName = "whisper-tiny",
            displayName = "Whisper-Tiny (Siêu tốc)",
            kind = AiModelKind.AUDIO,
            approxSize = "~46 MB",
            speedNote = "Nhanh gấp ~4x • Độ chính xác tiếng Việt thấp hơn Small",
            usageGuide = "Chạy cực nhanh để lọc sơ bộ ghi âm tiếng Anh hoặc giọng nói rất rõ sát mic.",
            whenToPick = "Cần tốc độ tối đa trên lượng lớn file ghi âm tiếng Anh/giọng chuẩn.",
            requiredFilesHint = "encoder_model_fp16.onnx, decoder_model_merged_int8.onnx, vocab.json",
            termuxDownloadCmd = "bash ~/local-fm/scripts/download-model.sh whisper-tiny"
        )
    )

    fun sanitizeId(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9._-]"), "_").trim('_').ifEmpty { DEFAULT_VISION_ID }

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        activeVisionModelId = sanitizeId(prefs.getString(KEY_VISION_ID, DEFAULT_VISION_ID) ?: DEFAULT_VISION_ID)
        activeAudioModelId = sanitizeId(prefs.getString(KEY_AUDIO_ID, DEFAULT_AUDIO_ID) ?: DEFAULT_AUDIO_ID)
        activeFrameDepth = AiFrameDepth.fromLevel(prefs.getInt(KEY_FRAME_DEPTH, AiFrameDepth.BALANCED.level))
        activeAudioLang = AudioLangHint.fromCode(prefs.getString(KEY_AUDIO_LANG, AudioLangHint.AUTO.code))
    }

    fun visionDirFor(modelId: String = activeVisionModelId): File = File(MODELS_ROOT, sanitizeId(modelId))
    fun audioDirFor(modelId: String = activeAudioModelId): File = File(MODELS_ROOT, sanitizeId(modelId))

    /**
     * Ten file SQLite rieng cho tung model anh/video:
     * - siglip2 giu nguyen localfm_semantic_v1.db (bao toan 100% du lieu da hoc).
     * - Model khac luu o ngan rieng: localfm_semantic_<id>.db -> swap qua lai khong phai hoc lai!
     */
    fun semanticDbNameFor(modelId: String = activeVisionModelId): String {
        val id = sanitizeId(modelId)
        return if (id == DEFAULT_VISION_ID) "localfm_semantic_v1.db" else "localfm_semantic_${id}.db"
    }

    fun setActiveVisionModel(context: Context, modelId: String) {
        val clean = sanitizeId(modelId)
        if (clean == activeVisionModelId) return
        activeVisionModelId = clean
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_VISION_ID, clean).apply()
        Siglip2Engine.unload()
        SemanticVecDb.switchModelSlot(context, clean)
    }

    fun setActiveAudioModel(context: Context, modelId: String) {
        val clean = sanitizeId(modelId)
        if (clean == activeAudioModelId) return
        activeAudioModelId = clean
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_AUDIO_ID, clean).apply()
        WhisperAsrEngine.unload()
    }

    fun setFrameDepth(context: Context, depth: AiFrameDepth) {
        activeFrameDepth = depth
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_FRAME_DEPTH, depth.level).apply()
    }

    fun setAudioLangHint(context: Context, lang: AudioLangHint) {
        activeAudioLang = lang
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_AUDIO_LANG, lang.code).apply()
    }

    fun listModels(kind: AiModelKind): List<AiModelPreset> {
        val base = builtInPresets.filter { it.kind == kind }.toMutableList()
        val knownFolders = builtInPresets.map { it.folderName.lowercase(Locale.ROOT) }.toSet()
        val rootDir = File(MODELS_ROOT)
        if (rootDir.isDirectory) {
            val subDirs = rootDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()
            for (d in subDirs) {
                val low = d.name.lowercase(Locale.ROOT)
                if (low in knownFolders) continue
                val looksAudio = File(d, "vocab.json").isFile || File(d, "decoder_model_merged_int8.onnx").isFile
                val looksVision = File(d, "tokenizer.model").isFile ||
                    File(d, "vision_model_int8.onnx").isFile || File(d, "vision_model_fp16.onnx").isFile
                if ((kind == AiModelKind.AUDIO && looksAudio) || (kind == AiModelKind.VISION && looksVision)) {
                    val sz = folderSizeBytes(d)
                    base.add(
                        AiModelPreset(
                            id = sanitizeId(d.name),
                            folderName = d.name,
                            displayName = "${d.name} (Tự thêm trên máy)",
                            kind = kind,
                            approxSize = FileOps.formatSize(sz),
                            speedNote = "Mô hình tùy biến trong /LocalFM/models/${d.name}/",
                            usageGuide = if (kind == AiModelKind.VISION) {
                                "Tự nhận diện chiều vector từ config.json và có ngăn kho vector riêng biệt khi học."
                            } else {
                                "Tự đọc cấu trúc tầng & bộ lọc phổ từ config.json chuẩn Whisper ONNX."
                            },
                            whenToPick = "Dùng khi mày tự chép bộ mô hình ONNX tương thích vào thư mục models.",
                            requiredFilesHint = if (kind == AiModelKind.VISION) "vision_model*.onnx, text_model*.onnx, tokenizer.model" else "encoder_model*.onnx, decoder_model_merged*.onnx, vocab.json",
                            termuxDownloadCmd = "ls -lh /storage/emulated/0/LocalFM/models/${d.name}/",
                            isCustomFolder = true
                        )
                    )
                }
            }
        }
        return base
    }

    fun folderSizeBytes(dir: File): Long {
        if (!dir.isDirectory) return 0L
        var sum = 0L
        dir.listFiles()?.forEach { f ->
            if (f.isFile) sum += f.length()
        }
        return sum
    }

    fun checkModelStatus(preset: AiModelPreset): Pair<Boolean, String> {
        val d = File(MODELS_ROOT, preset.folderName)
        if (!d.isDirectory) return false to "Chưa có thư mục /LocalFM/models/${preset.folderName}/"
        return if (preset.kind == AiModelKind.VISION) {
            val ready = Siglip2Engine.isModelDirReady(d)
            if (ready) true to "Sẵn sàng • ${FileOps.formatSize(folderSizeBytes(d))}"
            else false to "Thiếu tệp: cần ${preset.requiredFilesHint}"
        } else {
            val ready = WhisperAsrEngine.isModelDirReady(d)
            if (ready) true to "Sẵn sàng • ${FileOps.formatSize(folderSizeBytes(d))}"
            else false to "Thiếu tệp: cần ${preset.requiredFilesHint}"
        }
    }

    /**
     * Liet ke tat ca ngan kho vector da tao tren may (moi model 1 ngan rieng).
     */
    fun listVectorSlots(context: Context): List<VectorSlotStat> {
        val dbDir = context.applicationContext.getDatabasePath("localfm_semantic_v1.db").parentFile ?: return emptyList()
        val files = dbDir.listFiles()?.filter {
            it.isFile && it.name.startsWith("localfm_semantic_") && it.name.endsWith(".db")
        } ?: emptyList()
        val ids = LinkedHashSet<String>()
        ids.add(activeVisionModelId)
        for (f in files) {
            val id = if (f.name == "localfm_semantic_v1.db") DEFAULT_VISION_ID
            else f.name.removePrefix("localfm_semantic_").removeSuffix(".db")
            ids.add(id)
        }
        return ids.map { id ->
            val dbName = semanticDbNameFor(id)
            val dbFile = context.applicationContext.getDatabasePath(dbName)
            val walFile = File("${dbFile.path}-wal")
            val totalBytes = (if (dbFile.isFile) dbFile.length() else 0L) + (if (walFile.isFile) walFile.length() else 0L)
            val cnt = SemanticVecDb.countForModelSlot(context, id)
            VectorSlotStat(
                modelId = id,
                dbName = dbName,
                indexedCount = cnt,
                dbBytes = totalBytes,
                isActive = (id == activeVisionModelId)
            )
        }.sortedByDescending { it.isActive }
    }
}

private val HubBg: Color get() = FmTheme.c.bg
private val HubCard: Color get() = FmTheme.c.surfaceElevated
private val HubCardDark: Color get() = FmTheme.c.surface
private val HubBorder: Color get() = FmTheme.c.border
private val HubAccent: Color get() = FmTheme.c.accent
private val HubGreen: Color get() = FmTheme.c.green
private val HubAmber: Color get() = FmTheme.c.accentGold
private val HubPink: Color get() = FmTheme.c.pink
private val HubDanger: Color get() = FmTheme.c.danger
private val HubText: Color get() = FmTheme.c.textMain
private val HubSub: Color get() = FmTheme.c.textSub

@Composable
fun AiModelHubScreen(
    onBack: () -> Unit,
    onOpenModelsFolder: (File) -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(0) } // 0 = Anh/Video, 1 = Am thanh
    var activeVision by remember { mutableStateOf(AiModelHub.activeVisionModelId) }
    var activeAudio by remember { mutableStateOf(AiModelHub.activeAudioModelId) }
    var frameDepth by remember { mutableStateOf(AiModelHub.activeFrameDepth) }
    var audioLang by remember { mutableStateOf(AiModelHub.activeAudioLang) }
    var refreshTick by remember { mutableStateOf(0) }
    var confirmClearMode by remember { mutableStateOf<String?>(null) } // "current" | "all"

    var dlPollTick by remember { mutableStateOf(0) }
    val visionModels = remember(refreshTick) { AiModelHub.listModels(AiModelKind.VISION) }
    val audioModels = remember(refreshTick) { AiModelHub.listModels(AiModelKind.AUDIO) }
    val vectorSlots = remember(refreshTick, activeVision) { AiModelHub.listVectorSlots(context) }
    val asrIndexed = remember(refreshTick) { AudioAsrDb.get(context).indexedCount() }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1200L)
            val all = AiModelHub.listModels(AiModelKind.VISION) + AiModelHub.listModels(AiModelKind.AUDIO)
            val anyDl = all.any { AiModelHub.readDownloadStatus(it.id)?.state == "DOWNLOADING" }
            if (anyDl) {
                dlPollTick++
                refreshTick++
            }
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        onStatus("Đã chép lệnh tải mẫu vào bộ nhớ tạm — dán sang Termux để chạy")
    }

    confirmClearMode?.let { modeKey ->
        val isAll = (modeKey == "all")
        AlertDialog(
            onDismissRequest = { confirmClearMode = null },
            containerColor = HubCard,
            titleContentColor = HubText,
            textContentColor = HubText,
            title = {
                Text(
                    if (isAll) "Xóa TẤT CẢ ngăn vector AI?" else "Xóa riêng ngăn vector [$activeVision]?",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    if (isAll) {
                        "Xóa toàn bộ vector đã học của MỌI model Ảnh/Video. Ảnh & video gốc trên máy KHÔNG bị đụng tới."
                    } else {
                        "Chỉ xóa dữ liệu vector đã học của model [$activeVision] để mày tự học lại từ đầu. Các ngăn của model khác vẫn giữ nguyên."
                    },
                    fontSize = 12.sp,
                    color = HubSub
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearMode = null
                        if (isAll) {
                            val n = SemanticVecDb.clearAllSlots(context)
                            onStatus("Đã xóa sạch $n ngăn vector AI Ảnh/Video")
                        } else {
                            SemanticVecDb.clearSlot(context, activeVision)
                            onStatus("Đã xóa riêng ngăn vector [$activeVision] (các ngăn model khác giữ nguyên)")
                        }
                        refreshTick++
                    }
                ) {
                    Text("Xác nhận xóa", color = HubDanger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearMode = null }) { Text("Hủy", color = HubSub) }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HubBg)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Thanh tieu de
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("🧠 Trung tâm Mô hình AI", color = HubText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text("Đổi model 1 chạm • Xếp ngăn vector riêng • Chỉnh mức học khung hình", color = HubSub, fontSize = 10.5.sp)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(HubCard)
                    .border(0.8.dp, HubBorder, RoundedCornerShape(7.dp))
                    .clickable { onBack() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("← Quay lại", color = HubAccent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Nut thao tac nhanh
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (tab == 0) Color(0xFF78350F) else HubCard)
                    .border(0.8.dp, if (tab == 0) HubAmber else HubBorder, RoundedCornerShape(7.dp))
                    .clickable { tab = 0 }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("🧠 AI Ảnh/Video ($activeVision)", color = if (tab == 0) HubAmber else HubSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (tab == 1) Color(0xFF831843) else HubCard)
                    .border(0.8.dp, if (tab == 1) HubPink else HubBorder, RoundedCornerShape(7.dp))
                    .clickable { tab = 1 }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("🎙 AI Âm thanh ($activeAudio)", color = if (tab == 1) HubPink else HubSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(HubCard)
                    .border(0.8.dp, HubBorder, RoundedCornerShape(7.dp))
                    .clickable {
                        val f = File(AiModelHub.MODELS_ROOT).apply { mkdirs() }
                        onOpenModelsFolder(f)
                    }
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text("📁 Thư mục models", color = HubAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(HubCard)
                    .border(0.8.dp, HubBorder, RoundedCornerShape(7.dp))
                    .clickable {
                        Siglip2Engine.unload()
                        WhisperAsrEngine.unload()
                        onStatus("Đã xả sạch RAM của mô hình AI đang nạp")
                        refreshTick++
                    }
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text("🧹 Xả RAM AI", color = HubGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(HubCard)
                    .border(0.8.dp, HubBorder, RoundedCornerShape(7.dp))
                    .clickable {
                        refreshTick++
                        onStatus("Đã quét lại thư mục /LocalFM/models/")
                    }
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text("↻ Quét lại", color = HubSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (tab == 0) {
                // Khoi 1: Tuy chinh muc hoc nong / sau theo khung hinh Video
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(HubCard)
                            .border(0.8.dp, HubAccent.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("🎞 Mức học khung hình Video (Đang chọn: ${frameDepth.label})", color = HubAccent, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Ảnh tĩnh luôn học chuẩn 100%. Với video, mọi mức đều tự lọc bỏ khung đen/mờ và khung đứng yên trùng lặp để đảm bảo mức nào cũng chính xác chuẩn.",
                            color = HubSub,
                            fontSize = 10.8.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AiFrameDepth.values().forEach { dp ->
                                val sel = (dp == frameDepth)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (sel) FmTheme.c.selectionBg else HubCardDark)
                                        .border(0.8.dp, if (sel) HubAccent else HubBorder, RoundedCornerShape(7.dp))
                                        .clickable {
                                            AiModelHub.setFrameDepth(context, dp)
                                            frameDepth = dp
                                            onStatus("Đã đặt mức học khung hình video: ${dp.label} (${dp.shortDesc})")
                                        }
                                        .padding(horizontal = 9.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        if (sel) "✓ ${dp.label}" else dp.label,
                                        color = if (sel) HubAccent else HubSub,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Text("• ${frameDepth.shortDesc}", color = HubGreen, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Text(frameDepth.detailGuide, color = HubText, fontSize = 11.sp)
                    }
                }

                // Khoi 2: Quan ly ngan kho vector xep rieng theo tung model + 2 tuy chon xoa
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(HubCard)
                            .border(0.8.dp, HubGreen.copy(alpha = 0.5f), RoundedCornerShape(9.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("🗄 Ngăn lưu vector theo từng Model (Đổi không mất dữ liệu)", color = HubGreen, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Mỗi model có 1 ngăn SQLite riêng biệt. Khi mày đổi qua model khác rồi quay lại, kho vector cũ vẫn còn nguyên không cần học lại. Muốn học lại ngăn nào thì tự tay bấm xóa bên dưới.",
                            color = HubSub,
                            fontSize = 10.8.sp
                        )
                        vectorSlots.forEach { slot ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(HubCardDark)
                                    .border(0.6.dp, if (slot.isActive) HubAmber else HubBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (slot.isActive) "★ Ngăn [${slot.modelId}] (Đang dùng)" else "Ngăn [${slot.modelId}] (Đang cất giữ)",
                                        color = if (slot.isActive) HubAmber else HubText,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "${slot.indexedCount} mục đã học • ${FileOps.formatSize(slot.dbBytes)} • ${slot.dbName}",
                                        color = HubSub,
                                        fontSize = 10.sp
                                    )
                                }
                                if (!slot.isActive && slot.indexedCount > 0) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF450A0A))
                                            .clickable {
                                                SemanticVecDb.clearSlot(context, slot.modelId)
                                                onStatus("Đã xóa riêng ngăn [${slot.modelId}]")
                                                refreshTick++
                                            }
                                            .padding(horizontal = 7.dp, vertical = 4.dp)
                                    ) {
                                        Text("Xóa ngăn", color = HubDanger, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(Color(0xFF7F1D1D))
                                    .clickable { confirmClearMode = "current" }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("🗑 Xóa ngăn đang chọn ($activeVision)", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(Color(0xFF450A0A))
                                    .border(0.8.dp, HubDanger, RoundedCornerShape(7.dp))
                                    .clickable { confirmClearMode = "all" }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("💣 Xóa TẤT CẢ ngăn vector", color = HubDanger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Khoi 3: Danh sach model AI Anh/Video co mo ta cach dung
                items(visionModels, key = { "v_${it.id}" }) { preset ->
                    ModelPresetCard(
                        preset = preset,
                        isActive = (preset.id == activeVision),
                        pollTick = dlPollTick + refreshTick,
                        onSelect = {
                            AiModelHub.setActiveVisionModel(context, preset.id)
                            activeVision = preset.id
                            onStatus("Đã chuyển AI Ảnh/Video sang [${preset.displayName}] (ngăn vector riêng đã nạp)")
                            refreshTick++
                        },
                        onAutoDownload = {
                            val (_, msg) = DeepBridgeClient.requestTermuxDownloadModel(context, preset.id)
                            onStatus(msg)
                            dlPollTick++
                            refreshTick++
                        },
                        onCopyCmd = { copyToClipboard(preset.id, preset.termuxDownloadCmd) }
                    )
                }
            } else {
                // Tab 1: AI Am thanh — ngon ngu uu tien + trang thai kho + danh sach model
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(HubCard)
                            .border(0.8.dp, HubPink.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("🌐 Ngôn ngữ ưu tiên cho AI Âm thanh (Kho đã học: $asrIndexed tệp)", color = HubPink, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Nếu video có nhạc nền dày khiến AI nhận nhầm tiếng Hàn/Trung, bật 'Ép Tiếng Việt' để khóa chuẩn tiếng Việt. Đổi giữa các model Whisper vẫn dùng chung kho lời thoại cũ không cần học lại.",
                            color = HubSub,
                            fontSize = 10.8.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AudioLangHint.values().forEach { lg ->
                                val sel = (lg == audioLang)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (sel) Color(0xFF831843) else HubCardDark)
                                        .border(0.8.dp, if (sel) HubPink else HubBorder, RoundedCornerShape(7.dp))
                                        .clickable {
                                            AiModelHub.setAudioLangHint(context, lg)
                                            audioLang = lg
                                            onStatus("Đã đặt ngôn ngữ ưu tiên AI Âm thanh: ${lg.label}")
                                        }
                                        .padding(horizontal = 9.dp, vertical = 6.dp)
                                ) {
                                    Text(if (sel) "✓ ${lg.label}" else lg.label, color = if (sel) HubPink else HubSub, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                items(audioModels, key = { "a_${it.id}" }) { preset ->
                    ModelPresetCard(
                        preset = preset,
                        isActive = (preset.id == activeAudio),
                        pollTick = dlPollTick + refreshTick,
                        onSelect = {
                            AiModelHub.setActiveAudioModel(context, preset.id)
                            activeAudio = preset.id
                            onStatus("Đã chuyển AI Âm thanh sang [${preset.displayName}] (đã xả RAM model cũ)")
                            refreshTick++
                        },
                        onAutoDownload = {
                            val (_, msg) = DeepBridgeClient.requestTermuxDownloadModel(context, preset.id)
                            onStatus(msg)
                            dlPollTick++
                            refreshTick++
                        },
                        onCopyCmd = { copyToClipboard(preset.id, preset.termuxDownloadCmd) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelPresetCard(
    preset: AiModelPreset,
    isActive: Boolean,
    pollTick: Int,
    onSelect: () -> Unit,
    onAutoDownload: () -> Unit,
    onCopyCmd: () -> Unit
) {
    val (ready, statusLine) = remember(preset.id, preset.folderName, pollTick) { AiModelHub.checkModelStatus(preset) }
    val dlStat = remember(preset.id, pollTick) { AiModelHub.readDownloadStatus(preset.id) }
    val isDownloading = (dlStat?.state == "DOWNLOADING")
    val borderColor = when {
        isActive -> HubAmber
        ready -> HubGreen.copy(alpha = 0.55f)
        else -> HubBorder
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .emberGlassCard(
                cornerRadius = 14.dp,
                glowIntensity = if (isActive) 0.48f else 0.16f,
                selected = isActive,
                fillColor = HubCard
            )
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(preset.displayName, color = HubText, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            val badgeText = when {
                isActive && ready -> "✓ ĐANG DÙNG"
                isActive && !ready -> "⚠ ĐANG CHỌN (THIẾU TỆP)"
                ready -> "SẴN SÀNG"
                else -> "CHƯA CÓ"
            }
            val badgeBg = when {
                isActive && ready -> Color(0xFF78350F)
                ready -> Color(0xFF064E3B)
                else -> HubCardDark
            }
            val badgeFg = when {
                isActive && ready -> HubAmber
                ready -> HubGreen
                else -> HubSub
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeBg)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(badgeText, color = badgeFg, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text("${preset.approxSize} • ${preset.speedNote}", color = HubAccent, fontSize = 10.8.sp, fontWeight = FontWeight.SemiBold)
        Text("Trạng thái: $statusLine", color = if (ready) HubGreen else HubDanger, fontSize = 10.5.sp)
        Text("📖 Cách dùng: ${preset.usageGuide}", color = HubText, fontSize = 11.sp)
        Text("🎯 Khi nào chọn: ${preset.whenToPick}", color = HubSub, fontSize = 10.8.sp)
        Text("📂 Thư mục: /LocalFM/models/${preset.folderName}/ (Cần: ${preset.requiredFilesHint})", color = HubSub, fontSize = 10.sp)
        if (dlStat != null && (isDownloading || (!ready && dlStat.state == "ERROR"))) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (isDownloading) "⬇ ${dlStat.message} (${dlStat.pct}%)" else "⚠ ${dlStat.message}",
                    color = if (isDownloading) HubAccent else HubDanger,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (isDownloading) {
                    LinearProgressIndicator(
                        progress = { (dlStat.pct / 100f).coerceIn(0.02f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = HubAccent,
                        trackColor = HubCardDark
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (!isActive && ready) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(FmTheme.c.selectionBg)
                        .border(0.8.dp, HubAccent, RoundedCornerShape(7.dp))
                        .clickable { onSelect() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text("⚡ Chọn dùng ngay", color = HubAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (!preset.isCustomFolder && !ready && !isDownloading) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xFF064E3B))
                        .border(0.8.dp, HubGreen, RoundedCornerShape(7.dp))
                        .clickable { onAutoDownload() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text("⬇ Tải tự động (Termux)", color = HubGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(HubCardDark)
                    .border(0.7.dp, HubBorder, RoundedCornerShape(7.dp))
                    .clickable { onCopyCmd() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text("📋 Chép lệnh", color = HubSub, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
