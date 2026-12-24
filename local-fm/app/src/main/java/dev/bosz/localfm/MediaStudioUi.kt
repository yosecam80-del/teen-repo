package dev.bosz.localfm

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class MediaStudioTab(val label: String) {
    EXTRACT_MP3("🎵 Trích MP3"),
    EDIT_FX("🎛 Cắt & FX"),
    MERGE("🔗 Nối tệp"),
    COMPRESS("🗜 Nén nhẹ")
}

data class MediaJobStatus(
    val state: String,
    val pct: Int,
    val msg: String,
    val outPath: String
)

object MediaStudioEngine {
    val jobsDir: File
        get() = File(Environment.getExternalStorageDirectory(), "LocalFM/media_jobs")

    private val videoExts = setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp", "ts", "flv")
    private val audioExts = setOf("mp3", "m4a", "wav", "flac", "ogg", "aac", "opus", "wma")
    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")

    fun isVideo(f: File): Boolean = f.isFile && f.extension.lowercase() in videoExts
    fun isAudio(f: File): Boolean = f.isFile && f.extension.lowercase() in audioExts
    fun isImage(f: File): Boolean = f.isFile && f.extension.lowercase() in imageExts
    fun isSupported(f: File): Boolean = isVideo(f) || isAudio(f) || isImage(f)

    fun mediaKindOf(f: File): String = when {
        isImage(f) -> "image"
        isAudio(f) -> "audio"
        else -> "video"
    }

    fun probeDurationSec(f: File): Int {
        if (!f.isFile || isImage(f)) return 0
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            (ms / 1000L).toInt().coerceAtLeast(0)
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun formatSec(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val m = s / 60
        val r = s % 60
        return "%02d:%02d".format(m, r)
    }

    fun writeJobAndLaunch(context: Context, payload: JSONObject): Triple<Boolean, String, File?> {
        return runCatching {
            jobsDir.mkdirs()
            val id = "job_${System.currentTimeMillis()}"
            val jobFile = File(jobsDir, "$id.json")
            jobFile.writeText(payload.toString(2), Charsets.UTF_8)
            val (ok, msg) = DeepBridgeClient.requestTermuxMediaStudio(context, jobFile.absolutePath)
            Triple(ok, msg, if (ok) jobFile else null)
        }.getOrElse { e ->
            Triple(false, "Lỗi tạo tác vụ: ${e.message}", null)
        }
    }

    fun readJobStatus(jobFile: File): MediaJobStatus? {
        val stFile = File(jobFile.absolutePath.removeSuffix(".json") + ".status")
        if (!stFile.isFile) return null
        val map = mutableMapOf<String, String>()
        runCatching {
            stFile.readLines(Charsets.UTF_8).forEach { ln ->
                val idx = ln.indexOf('=')
                if (idx > 0) map[ln.substring(0, idx)] = ln.substring(idx + 1)
            }
        }
        return MediaJobStatus(
            state = map["STATE"] ?: "RUNNING",
            pct = map["PCT"]?.toIntOrNull() ?: 0,
            msg = map["MSG"] ?: "",
            outPath = map["OUT"] ?: ""
        )
    }
}

private val fxPresets = listOf(
    "bass" to "🔊 Bass Boost",
    "reverb" to "🏛 Vang Hall",
    "8d" to "🎧 Âm thanh 8D",
    "vocal" to "🎤 Trong giọng",
    "denoise" to "🔇 Khử nhiễu",
    "loudnorm" to "📊 Chuẩn âm lượng",
    "slowed_reverb" to "🌙 Slowed+Reverb",
    "nightcore" to "⚡ Nightcore"
)

@Composable
fun MediaStudioDialog(
    inputFiles: List<File>,
    initialTab: MediaStudioTab,
    onDismiss: () -> Unit,
    onDone: (File, String) -> Unit
) {
    val context = LocalContext.current
    var files by remember(inputFiles) { mutableStateOf(inputFiles.filter { MediaStudioEngine.isSupported(it) }) }
    var showFilePicker by remember { mutableStateOf(false) }
    val firstFile = files.firstOrNull()
    val isImg = firstFile != null && MediaStudioEngine.isImage(firstFile)
    val isAud = firstFile != null && MediaStudioEngine.isAudio(firstFile)
    val isVid = firstFile != null && MediaStudioEngine.isVideo(firstFile)

    val totalSec = remember(firstFile?.path) {
        if (firstFile != null) MediaStudioEngine.probeDurationSec(firstFile) else 0
    }

    var tab by remember(initialTab, firstFile?.path, files.size) {
        mutableStateOf(
            when {
                files.size >= 2 -> MediaStudioTab.MERGE
                isImg -> MediaStudioTab.COMPRESS
                isAud && initialTab == MediaStudioTab.EXTRACT_MP3 -> MediaStudioTab.EDIT_FX
                else -> initialTab
            }
        )
    }
    var outDir by remember(firstFile?.parent) {
        mutableStateOf(firstFile?.parentFile ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
    }
    var showFolderPicker by remember { mutableStateOf(false) }

    var startSec by remember(firstFile?.path) { mutableIntStateOf(0) }
    var endSec by remember(firstFile?.path, totalSec) { mutableIntStateOf(totalSec) }

    var fastCopy by remember { mutableStateOf(false) }
    var mp3Bitrate by remember { mutableStateOf("320k") }
    var fadeInSec by remember { mutableFloatStateOf(0f) }
    var fadeOutSec by remember { mutableFloatStateOf(0f) }
    var speedVal by remember { mutableFloatStateOf(1f) }
    var volVal by remember { mutableFloatStateOf(1f) }
    var selectedFx by remember { mutableStateOf<Set<String>>(emptySet()) }
    var fxLevels by remember { mutableStateOf(emptyMap<String, Float>()) }

    var compressPreset by remember { mutableStateOf("high") }
    var imgFormat by remember { mutableStateOf("webp") }
    var imgQuality by remember { mutableFloatStateOf(88f) }
    var videoCrf by remember { mutableFloatStateOf(21f) }
    var videoCodec by remember { mutableStateOf("libx264") }
    var maxRes by remember { mutableIntStateOf(0) }

    var activeJob by remember { mutableStateOf<File?>(null) }
    var jobStatus by remember { mutableStateOf<MediaJobStatus?>(null) }
    var launchErr by remember { mutableStateOf("") }

    var previewJob by remember { mutableStateOf<File?>(null) }
    var previewMsg by remember { mutableStateOf("") }
    var isPlayingPreview by remember { mutableStateOf(false) }
    var previewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    fun stopPreview() {
        runCatching { previewPlayer?.stop() }
        runCatching { previewPlayer?.release() }
        previewPlayer = null
        isPlayingPreview = false
    }

    DisposableEffect(Unit) {
        onDispose { stopPreview() }
    }

    LaunchedEffect(activeJob) {
        val jf = activeJob ?: return@LaunchedEffect
        while (true) {
            val st = MediaStudioEngine.readJobStatus(jf)
            if (st != null) {
                jobStatus = st
                if (st.state == "DONE" || st.state == "ERROR") break
            }
            delay(450L)
        }
    }

    LaunchedEffect(previewJob) {
        val jf = previewJob ?: return@LaunchedEffect
        while (true) {
            val st = MediaStudioEngine.readJobStatus(jf)
            if (st != null) {
                if (st.state == "DONE" && st.outPath.isNotEmpty()) {
                    previewJob = null
                    stopPreview()
                    runCatching {
                        val mp = MediaPlayer()
                        mp.setDataSource(st.outPath)
                        mp.setOnCompletionListener {
                            isPlayingPreview = false
                            previewMsg = "Đã phát xong bản nghe thử"
                        }
                        mp.prepare()
                        mp.start()
                        previewPlayer = mp
                        isPlayingPreview = true
                        previewMsg = "▶ Đang phát thử..."
                    }.onFailure { e ->
                        previewMsg = "Lỗi phát thử: ${e.message}"
                    }
                    break
                } else if (st.state == "ERROR") {
                    previewJob = null
                    previewMsg = st.msg
                    break
                }
            }
            delay(350L)
        }
    }

    if (showFilePicker) {
        StudioFilePickerDialog(
            initialDir = outDir,
            selectedFiles = files,
            onDismiss = { showFilePicker = false },
            onConfirm = { picked ->
                files = picked
                showFilePicker = false
            }
        )
    }

    if (showFolderPicker) {
        FolderPickerDialog(
            initialDir = outDir,
            title = "Chọn thư mục lưu thành phẩm",
            onDismiss = { showFolderPicker = false },
            onPick = {
                outDir = it
                showFolderPicker = false
            }
        )
    }

    val isRunning = (activeJob != null && jobStatus?.state != "DONE" && jobStatus?.state != "ERROR")

    fun buildFxLevelsJson(): JSONObject {
        val obj = JSONObject()
        selectedFx.forEach { id ->
            obj.put(id, (fxLevels[id] ?: 70f).toInt())
        }
        return obj
    }

    AlertDialog(
        onDismissRequest = { if (!isRunning) { stopPreview(); onDismiss() } },
        containerColor = FmTheme.c.surface,
        titleContentColor = FmTheme.c.textMain,
        textContentColor = FmTheme.c.textMain,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("🎛 Xưởng Đa Phương Tiện", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = FmTheme.c.accentGold)
                    if (totalSec > 0) {
                        Text("⏱ ${MediaStudioEngine.formatSec(totalSec)}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = FmTheme.c.accent)
                    }
                }
                Text(
                    when {
                        files.isEmpty() -> "Chưa chọn tệp • bấm + Chọn tệp bên dưới"
                        files.size > 1 -> "${files.size} tệp đã chọn • ${firstFile?.name ?: ""}"
                        else -> "${firstFile?.name ?: ""} • ${FileOps.formatSize(firstFile?.length() ?: 0L)}"
                    },
                    fontSize = 11.sp,
                    color = FmTheme.c.textSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 470.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .emberGlassCard(cornerRadius = 10.dp, glowIntensity = if (files.isEmpty()) 0.42f else 0.14f)
                        .clickable(enabled = !isRunning) { showFilePicker = true }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tệp đầu vào (${files.size})", fontSize = 10.sp, color = FmTheme.c.textSub)
                        Text(
                            if (files.isEmpty()) "Bấm để chọn Ảnh / MP3 / Video..." else files.joinToString(", ") { it.name },
                            fontSize = 11.5.sp,
                            color = if (files.isEmpty()) FmTheme.c.accentGold else FmTheme.c.textMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text("+ Chọn tệp", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = FmTheme.c.accentGold)
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val tabs = when {
                        isImg -> listOf(MediaStudioTab.COMPRESS)
                        isAud -> listOf(MediaStudioTab.EDIT_FX, MediaStudioTab.MERGE, MediaStudioTab.COMPRESS)
                        else -> MediaStudioTab.entries
                    }
                    tabs.forEach { t ->
                        val sel = (tab == t)
                        Box(
                            modifier = Modifier
                                .emberGlassCard(cornerRadius = 10.dp, glowIntensity = if (sel) 0.45f else 0.1f, selected = sel)
                                .clickable(enabled = !isRunning) { tab = t }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(t.label, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = if (sel) FmTheme.c.accentCore else FmTheme.c.textSub)
                        }
                    }
                }

                when (tab) {
                    MediaStudioTab.EXTRACT_MP3, MediaStudioTab.EDIT_FX -> {
                        StudioTimeStepperRow(
                            label = "Bắt đầu",
                            sec = startSec,
                            maxSec = if (totalSec > 0) totalSec else 36000,
                            onChange = { startSec = it },
                            quickLabel = "00:00",
                            onQuick = { startSec = 0 }
                        )
                        StudioTimeStepperRow(
                            label = "Kết thúc",
                            sec = endSec,
                            maxSec = if (totalSec > 0) totalSec else 36000,
                            onChange = { endSec = it },
                            quickLabel = "Hết",
                            onQuick = { endSec = totalSec }
                        )

                        if (tab == MediaStudioTab.EXTRACT_MP3 || isAud) {
                            Text("Chất lượng MP3", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = FmTheme.c.textSub)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("128k", "192k", "320k").forEach { br ->
                                    StudioChip(br, mp3Bitrate == br) { mp3Bitrate = br }
                                }
                            }
                        } else {
                            StudioChip(if (fastCopy) "✓ Cắt nhanh không nén lại (1 giây)" else "Cắt nhanh không nén lại (-c copy)", fastCopy) {
                                fastCopy = !fastCopy
                            }
                        }

                        if (!(tab == MediaStudioTab.EDIT_FX && fastCopy)) {
                            Text("Tăng âm dần: ${fadeInSec.toInt()}s  •  Giảm âm dần: ${fadeOutSec.toInt()}s", fontSize = 11.5.sp, color = FmTheme.c.textMain)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Slider(value = fadeInSec, onValueChange = { fadeInSec = it }, valueRange = 0f..10f, modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(thumbColor = FmTheme.c.accentGold, activeTrackColor = FmTheme.c.accent))
                                Slider(value = fadeOutSec, onValueChange = { fadeOutSec = it }, valueRange = 0f..10f, modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(thumbColor = FmTheme.c.accentGold, activeTrackColor = FmTheme.c.accent))
                            }

                            Text("Tốc độ: ${"%.2f".format(speedVal)}x  •  Âm lượng: ${(volVal * 100).toInt()}%", fontSize = 11.5.sp, color = FmTheme.c.textMain)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Slider(value = speedVal, onValueChange = { speedVal = it }, valueRange = 0.5f..2.0f, modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(thumbColor = FmTheme.c.accentGold, activeTrackColor = FmTheme.c.accent))
                                Slider(value = volVal, onValueChange = { volVal = it }, valueRange = 0.5f..2.0f, modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(thumbColor = FmTheme.c.accentGold, activeTrackColor = FmTheme.c.accent))
                            }

                            Text("Hiệu ứng âm thanh (bật để chỉnh mức độ)", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = FmTheme.c.accentGold)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                fxPresets.chunked(2).forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        row.forEach { (id, lbl) ->
                                            val on = id in selectedFx
                                            Box(modifier = Modifier.weight(1f)) {
                                                StudioChip(if (on) "✓ $lbl" else lbl, on, fullWidth = true) {
                                                    selectedFx = if (on) selectedFx - id else selectedFx + id
                                                    if (!on && id !in fxLevels) fxLevels = fxLevels + (id to 70f)
                                                }
                                            }
                                        }
                                    }
                                }
                                if (selectedFx.isNotEmpty()) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .emberGlassCard(cornerRadius = 10.dp, glowIntensity = 0.16f)
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        fxPresets.filter { it.first in selectedFx }.forEach { (id, lbl) ->
                                            val lv = fxLevels[id] ?: 70f
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(lbl, fontSize = 11.sp, color = FmTheme.c.textMain)
                                                Text("${lv.toInt()}%", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = FmTheme.c.accentGold)
                                            }
                                            Slider(
                                                value = lv,
                                                onValueChange = { fxLevels = fxLevels + (id to it) },
                                                valueRange = 10f..100f,
                                                colors = SliderDefaults.colors(thumbColor = FmTheme.c.accentGold, activeTrackColor = FmTheme.c.accent)
                                            )
                                        }
                                    }
                                }
                            }

                            if (firstFile != null && !isImg) {
                                fun triggerPreview(edge: String) {
                                    if (previewJob != null || isRunning) return
                                    stopPreview()
                                    val prevOut = File(MediaStudioEngine.jobsDir, "preview_${edge}_${System.currentTimeMillis()}.mp3")
                                    val pJson = JSONObject().apply {
                                        put("mode", "preview")
                                        put("preview_edge", edge)
                                        put("inputs", JSONArray(listOf(firstFile.absolutePath)))
                                        put("output", prevOut.absolutePath)
                                        put("start", if (startSec > 0) startSec.toString() else "")
                                        put("end", if (endSec > 0 && (totalSec == 0 || endSec < totalSec)) endSec.toString() else "")
                                        put("fade_in", fadeInSec.toDouble())
                                        put("fade_out", fadeOutSec.toDouble())
                                        put("speed", speedVal.toDouble())
                                        put("volume", volVal.toDouble())
                                        put("fx", JSONArray(selectedFx.toList()))
                                        put("fx_levels", buildFxLevelsJson())
                                    }
                                    val (ok, msg, jf) = MediaStudioEngine.writeJobAndLaunch(context, pJson)
                                    if (ok && jf != null) {
                                        previewJob = jf
                                        previewMsg = if (edge == "end") "Đang tạo 10s cuối..." else "Đang tạo 10s đầu..."
                                    } else {
                                        previewMsg = msg
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (isPlayingPreview) {
                                        StudioChip("⏹ Dừng nghe thử", true) {
                                            stopPreview()
                                            previewMsg = "Đã dừng nghe thử"
                                        }
                                    } else {
                                        StudioChip("▶ 10s đầu", previewJob != null) { triggerPreview("start") }
                                        StudioChip("▶ 10s cuối", previewJob != null) { triggerPreview("end") }
                                    }
                                    if (previewMsg.isNotEmpty()) {
                                        Text(previewMsg, fontSize = 10.5.sp, color = FmTheme.c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    MediaStudioTab.MERGE -> {
                        Text(
                            if (files.size >= 2) "Sẽ nối tuần tự ${files.size} tệp đã chọn:"
                            else "Cần chọn ít nhất 2 tệp (bấm + Chọn tệp ở trên hoặc tích chọn nhiều ngoài danh sách).",
                            fontSize = 12.sp,
                            color = if (files.size >= 2) FmTheme.c.green else FmTheme.c.accentGold
                        )
                        files.take(8).forEachIndexed { idx, f ->
                            Text("${idx + 1}. ${f.name}", fontSize = 11.sp, color = FmTheme.c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (isAud) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("128k", "192k", "320k").forEach { br ->
                                    StudioChip(br, mp3Bitrate == br) { mp3Bitrate = br }
                                }
                            }
                        }
                    }

                    MediaStudioTab.COMPRESS -> {
                        Text("Mức nén dung lượng (${if (isImg) "Hình ảnh" else if (isAud) "Âm thanh" else "Video"})", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = FmTheme.c.accentGold)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("high" to "Chất lượng cao", "balanced" to "Cân bằng", "compact" to "Siêu nhẹ", "custom" to "Tùy chỉnh").forEach { (k, l) ->
                                StudioChip(l, compressPreset == k) {
                                    compressPreset = k
                                    when (k) {
                                        "high" -> { imgQuality = 90f; videoCrf = 20f; mp3Bitrate = "192k"; maxRes = 0 }
                                        "balanced" -> { imgQuality = 80f; videoCrf = 25f; mp3Bitrate = "128k"; maxRes = if (isVid) 1080 else 0 }
                                        "compact" -> { imgQuality = 68f; videoCrf = 30f; mp3Bitrate = "96k"; maxRes = if (isVid) 720 else 1600 }
                                    }
                                }
                            }
                        }
                        if (isImg) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StudioChip("WebP (nhẹ)", imgFormat == "webp") { imgFormat = "webp" }
                                StudioChip("JPG", imgFormat == "jpg") { imgFormat = "jpg" }
                                StudioChip("PNG (nét gốc)", imgFormat == "png") { imgFormat = "png" }
                            }
                            if (compressPreset == "custom") {
                                Text("Chất lượng ảnh: ${imgQuality.toInt()}%", fontSize = 11.5.sp, color = FmTheme.c.textMain)
                                Slider(value = imgQuality, onValueChange = { imgQuality = it }, valueRange = 40f..98f,
                                    colors = SliderDefaults.colors(thumbColor = FmTheme.c.accentGold, activeTrackColor = FmTheme.c.accent))
                            }
                        } else if (isAud) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("96k", "128k", "192k", "256k").forEach { br ->
                                    StudioChip(br, mp3Bitrate == br) { mp3Bitrate = br }
                                }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StudioChip("H.264 (tương thích)", videoCodec == "libx264") { videoCodec = "libx264" }
                                StudioChip("H.265 (nhẹ hơn ~35%)", videoCodec == "libx265") { videoCodec = "libx265" }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StudioChip("Giữ gốc", maxRes == 0) { maxRes = 0 }
                                StudioChip("1080p", maxRes == 1080) { maxRes = 1080 }
                                StudioChip("720p", maxRes == 720) { maxRes = 720 }
                            }
                            if (compressPreset == "custom") {
                                Text("Độ nén CRF: ${videoCrf.toInt()} (thấp = nét hơn)", fontSize = 11.5.sp, color = FmTheme.c.textMain)
                                Slider(value = videoCrf, onValueChange = { videoCrf = it }, valueRange = 16f..34f,
                                    colors = SliderDefaults.colors(thumbColor = FmTheme.c.accentGold, activeTrackColor = FmTheme.c.accent))
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .emberGlassCard(cornerRadius = 10.dp, glowIntensity = 0.12f)
                        .clickable(enabled = !isRunning) { showFolderPicker = true }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Lưu vào thư mục", fontSize = 10.sp, color = FmTheme.c.textSub)
                        Text(outDir.path, fontSize = 11.5.sp, color = FmTheme.c.textMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("Đổi →", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = FmTheme.c.accentGold)
                }

                if (launchErr.isNotEmpty()) {
                    Text(launchErr, fontSize = 11.5.sp, color = FmTheme.c.danger)
                }
                val st = jobStatus
                if (st != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        EmberProgressBar(progress = st.pct / 100f, height = 7.dp)
                        Text(
                            st.msg,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when (st.state) {
                                "DONE" -> FmTheme.c.green
                                "ERROR" -> FmTheme.c.danger
                                else -> FmTheme.c.accentGold
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            val st = jobStatus
            if (st?.state == "DONE" && st.outPath.isNotEmpty()) {
                TextButton(onClick = { stopPreview(); onDone(File(st.outPath), st.msg) }) {
                    Text("✓ Xong", color = FmTheme.c.green, fontWeight = FontWeight.Bold)
                }
            } else {
                TextButton(
                    enabled = !isRunning && files.isNotEmpty() && !(tab == MediaStudioTab.MERGE && files.size < 2),
                    onClick = {
                        stopPreview()
                        launchErr = ""
                        val f0 = firstFile ?: return@TextButton
                        val baseName = f0.nameWithoutExtension
                        val ts = (System.currentTimeMillis() / 1000L) % 10000L
                        val outExt = when (tab) {
                            MediaStudioTab.EXTRACT_MP3 -> "mp3"
                            MediaStudioTab.EDIT_FX -> if (isAud) "mp3" else f0.extension.ifBlank { "mp4" }
                            MediaStudioTab.MERGE -> if (isAud) "mp3" else "mp4"
                            MediaStudioTab.COMPRESS -> when {
                                isImg -> imgFormat
                                isAud -> "mp3"
                                else -> "mp4"
                            }
                        }
                        val suffix = when (tab) {
                            MediaStudioTab.EXTRACT_MP3 -> "mp3"
                            MediaStudioTab.EDIT_FX -> "edit"
                            MediaStudioTab.MERGE -> "merged"
                            MediaStudioTab.COMPRESS -> "lite"
                        }
                        val outFile = File(outDir, "${baseName}_${suffix}_${ts}.$outExt")
                        val payload = JSONObject().apply {
                            put("mode", when (tab) {
                                MediaStudioTab.EXTRACT_MP3 -> "extract_mp3"
                                MediaStudioTab.EDIT_FX -> "edit_media"
                                MediaStudioTab.MERGE -> "merge"
                                MediaStudioTab.COMPRESS -> "compress"
                            })
                            put("inputs", JSONArray(files.map { it.absolutePath }))
                            put("output", outFile.absolutePath)
                            put("is_audio", isAud)
                            put("media_kind", MediaStudioEngine.mediaKindOf(f0))
                            put("start", if (startSec > 0) startSec.toString() else "")
                            put("end", if (endSec > 0 && (totalSec == 0 || endSec < totalSec)) endSec.toString() else "")
                            put("fast_copy", fastCopy)
                            put("mp3_bitrate", mp3Bitrate)
                            put("fade_in", fadeInSec.toDouble())
                            put("fade_out", fadeOutSec.toDouble())
                            put("speed", speedVal.toDouble())
                            put("volume", volVal.toDouble())
                            put("fx", JSONArray(selectedFx.toList()))
                            put("fx_levels", buildFxLevelsJson())
                            put("compress_preset", compressPreset)
                            put("img_quality", imgQuality.toInt())
                            put("video_crf", videoCrf.toInt())
                            put("video_codec", videoCodec)
                            put("max_height", if (isVid) maxRes else 0)
                            put("max_width", if (isImg) maxRes else 0)
                        }
                        val (ok, msg, jf) = MediaStudioEngine.writeJobAndLaunch(context, payload)
                        if (ok && jf != null) {
                            activeJob = jf
                            jobStatus = MediaJobStatus("RUNNING", 3, "Đã gửi sang FFmpeg Termux...", "")
                        } else {
                            launchErr = msg
                        }
                    }
                ) {
                    Text(if (isRunning) "Đang xử lý..." else "▶ Thực hiện", color = FmTheme.c.accentGold, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !isRunning, onClick = { stopPreview(); onDismiss() }) {
                Text("Đóng", color = FmTheme.c.textSub)
            }
        }
    )
}

@Composable
private fun StudioTimeStepperRow(
    label: String,
    sec: Int,
    maxSec: Int,
    onChange: (Int) -> Unit,
    quickLabel: String,
    onQuick: () -> Unit
) {
    val mins = (sec / 60).coerceAtLeast(0)
    val rem = (sec % 60).coerceIn(0, 59)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .emberGlassCard(cornerRadius = 10.dp, glowIntensity = 0.1f)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 11.sp, color = FmTheme.c.textSub, modifier = Modifier.width(50.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            StudioChip("-5s", false) { onChange((sec - 5).coerceAtLeast(0)) }
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .emberGlassCard(cornerRadius = 6.dp, glowIntensity = 0.08f)
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                BasicTextField(
                    value = "%02d".format(mins),
                    onValueChange = { raw ->
                        val d = raw.filter { it.isDigit() }.takeLast(3).toIntOrNull() ?: 0
                        onChange((d * 60 + rem).coerceIn(0, maxSec))
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(color = FmTheme.c.textMain, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                    cursorBrush = SolidColor(FmTheme.c.accentGold),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Text(":", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = FmTheme.c.accentGold)
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .emberGlassCard(cornerRadius = 6.dp, glowIntensity = 0.08f)
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                BasicTextField(
                    value = "%02d".format(rem),
                    onValueChange = { raw ->
                        val d = (raw.filter { it.isDigit() }.takeLast(2).toIntOrNull() ?: 0).coerceIn(0, 59)
                        onChange((mins * 60 + d).coerceIn(0, maxSec))
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(color = FmTheme.c.textMain, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                    cursorBrush = SolidColor(FmTheme.c.accentGold),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            StudioChip("+5s", false) { onChange((sec + 5).coerceAtMost(maxSec)) }
            StudioChip(quickLabel, false, onClick = onQuick)
        }
    }
}

@Composable
private fun StudioChip(label: String, selected: Boolean, fullWidth: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            .emberGlassCard(cornerRadius = 9.dp, glowIntensity = if (selected) 0.40f else 0.1f, selected = selected)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) FmTheme.c.accentCore else FmTheme.c.textSub,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StudioFilePickerDialog(
    initialDir: File,
    selectedFiles: List<File>,
    onDismiss: () -> Unit,
    onConfirm: (List<File>) -> Unit
) {
    val root = remember { Environment.getExternalStorageDirectory() }
    var curDir by remember { mutableStateOf(if (initialDir.isDirectory) initialDir else root) }
    var picked by remember { mutableStateOf(selectedFiles.map { it.absolutePath }.toSet()) }
    var viewCols by remember { mutableIntStateOf(1) } // 1 = Liet ke, 2/3/4 = Luoi 2/3/4
    var sortMode by remember { mutableStateOf("newest") }
    var showHidden by remember { mutableStateOf(false) }
    var showOptMenu by remember { mutableStateOf(false) }

    val entries = remember(curDir.path, sortMode, showHidden) {
        val raw = curDir.listFiles()?.filter { showHidden || !it.name.startsWith(".") } ?: emptyList()
        val dirs = raw.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        val mediaRaw = raw.filter { MediaStudioEngine.isSupported(it) }
        val media = when (sortMode) {
            "name" -> mediaRaw.sortedBy { it.name.lowercase() }
            "size" -> mediaRaw.sortedByDescending { it.length() }
            else -> mediaRaw.sortedByDescending { it.lastModified() }
        }
        dirs + media
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FmTheme.c.surface,
        titleContentColor = FmTheme.c.textMain,
        textContentColor = FmTheme.c.textMain,
        title = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Chọn tệp (${picked.size})", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = FmTheme.c.accentGold)
                    Text(curDir.path, fontSize = 10.5.sp, color = FmTheme.c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box {
                    StudioChip("⋮", showOptMenu) { showOptMenu = true }
                    DropdownMenu(
                        expanded = showOptMenu,
                        onDismissRequest = { showOptMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (viewCols == 1) "✓ Xem: Liệt kê" else "Xem: Liệt kê", fontSize = 12.5.sp) },
                            onClick = { viewCols = 1; showOptMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (viewCols == 2) "✓ Xem: Lưới 2" else "Xem: Lưới 2", fontSize = 12.5.sp) },
                            onClick = { viewCols = 2; showOptMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (viewCols == 3) "✓ Xem: Lưới 3" else "Xem: Lưới 3", fontSize = 12.5.sp) },
                            onClick = { viewCols = 3; showOptMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (viewCols == 4) "✓ Xem: Lưới 4" else "Xem: Lưới 4", fontSize = 12.5.sp) },
                            onClick = { viewCols = 4; showOptMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (sortMode == "newest") "✓ Sắp xếp: Mới nhất" else "Sắp xếp: Mới nhất", fontSize = 12.5.sp) },
                            onClick = { sortMode = "newest"; showOptMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (sortMode == "name") "✓ Sắp xếp: Tên A-Z" else "Sắp xếp: Tên A-Z", fontSize = 12.5.sp) },
                            onClick = { sortMode = "name"; showOptMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (sortMode == "size") "✓ Sắp xếp: Dung lượng lớn" else "Sắp xếp: Dung lượng lớn", fontSize = 12.5.sp) },
                            onClick = { sortMode = "size"; showOptMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (showHidden) "✓ Hiện tệp ẩn: Bật" else "Hiện tệp ẩn: Tắt", fontSize = 12.5.sp) },
                            onClick = { showHidden = !showHidden; showOptMenu = false }
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StudioChip("↑ Lên", false) {
                        val p = curDir.parentFile
                        if (p != null && curDir.path != root.path && p.canRead()) curDir = p
                    }
                    StudioChip("Tải xuống", false) {
                        val dl = File(root, "Download")
                        if (dl.isDirectory) curDir = dl
                    }
                    StudioChip("Movies", false) {
                        val mv = File(root, "Movies")
                        if (mv.isDirectory) curDir = mv
                    }
                    StudioChip("DCIM", false) {
                        val dc = File(root, "DCIM")
                        if (dc.isDirectory) curDir = dc
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (viewCols > 1) {
                        entries.chunked(viewCols).forEach { rowItems ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                rowItems.forEach { f ->
                                    val isSel = f.absolutePath in picked
                                    val fi = FileItem(f, f.name, f.path, f.isDirectory, f.length(), f.lastModified())
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .emberGlassCard(cornerRadius = 8.dp, glowIntensity = if (isSel) 0.42f else 0.08f, selected = isSel)
                                            .clickable {
                                                if (f.isDirectory) curDir = f
                                                else picked = if (isSel) picked - f.absolutePath else picked + f.absolutePath
                                            }
                                            .padding(4.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        MediaThumbBox(
                                            item = fi,
                                            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                            badgeFontSp = if (viewCols >= 3) 9 else 11
                                        )
                                        Text(
                                            text = (if (isSel) "✓ " else "") + f.name,
                                            fontSize = if (viewCols >= 4) 9.sp else 10.5.sp,
                                            color = if (isSel) FmTheme.c.accentCore else FmTheme.c.textMain,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                repeat(viewCols - rowItems.size) { Box(Modifier.weight(1f)) }
                            }
                        }
                    } else {
                        entries.forEach { f ->
                            val isSel = f.absolutePath in picked
                            val fi = FileItem(f, f.name, f.path, f.isDirectory, f.length(), f.lastModified())
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .emberGlassCard(cornerRadius = 8.dp, glowIntensity = if (isSel) 0.35f else 0.08f, selected = isSel)
                                    .clickable {
                                        if (f.isDirectory) curDir = f
                                        else picked = if (isSel) picked - f.absolutePath else picked + f.absolutePath
                                    }
                                    .padding(horizontal = 7.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MediaThumbBox(item = fi, modifier = Modifier.size(38.dp), badgeFontSp = 9)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = (if (isSel) "✓ " else "") + f.name,
                                        fontSize = 12.sp,
                                        color = if (isSel) FmTheme.c.accentCore else FmTheme.c.textMain,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!f.isDirectory) {
                                        Text(FileOps.formatSize(f.length()), fontSize = 10.sp, color = FmTheme.c.textSub)
                                    }
                                }
                            }
                        }
                    }
                    if (entries.isEmpty()) {
                        Text("Thư mục này chưa có tệp ảnh/nhạc/video.", fontSize = 11.5.sp, color = FmTheme.c.textSub)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(picked.map { File(it) }.filter { it.isFile }) }) {
                Text("Dùng (${picked.size})", color = FmTheme.c.accentGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Hủy", color = FmTheme.c.textSub)
            }
        }
    )
}
