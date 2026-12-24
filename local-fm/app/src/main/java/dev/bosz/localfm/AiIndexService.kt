package dev.bosz.localfm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dich vu chay nen (Foreground Service) de hoc vector SigLIP 2 an toan khi an app.
 * Khong dung mang, co thanh tien do song (gio/phut/giay + nhip cong) va nut Dung ngay tren thong bao.
 */
class AiIndexService : Service() {

    private val runningLoop = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AiModelHub.init(applicationContext)
        if (intent?.action == ACTION_STOP) {
            SemanticIndexer.requestStop()
            AudioAsrIndexer.requestStop()
            stopCleanly()
            return START_NOT_STICKY
        }

        val rootPath = intent?.getStringExtra(EXTRA_ROOT_PATH) ?: "/storage/emulated/0"
        val termuxUriStr = intent?.getStringExtra(EXTRA_TERMUX_URI)
        ensureChannel()
        val initNotif = buildNotif(
            title = "Local FM • AI học trong nền",
            text = "Đang chuẩn bị danh sách ảnh và đoạn phim...",
            done = 0,
            total = 0,
            indeterminate = true
        )
        startForegroundSafe(initNotif)

        if (!runningLoop.compareAndSet(false, true)) {
            return START_NOT_STICKY
        }
        activeRunning.set(true)

        val appCtx = applicationContext
        Thread({
            var wakeLock: android.os.PowerManager.WakeLock? = null
            try {
                runCatching {
                    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    wakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "LocalFM:AiIndexBg")?.apply {
                        setReferenceCounted(false)
                        acquire(45L * 60L * 1000L)
                    }
                }
                if (!Siglip2Engine.isModelReady()) {
                    notifyText("Thiếu mô hình SigLIP 2 tại /LocalFM/models/siglip2/", 0, 0, false)
                    Thread.sleep(1500)
                    return@Thread
                }

                // 1. Vung Bo nho may
                notifyText("Đang gom ảnh và đoạn phim từ 3 vùng (Máy + Termux + Vùng sâu)...", 0, 0, true)
                RamFileIndex.ensureLoadedFromDisk(appCtx)
                if (RamFileIndex.count() == 0) {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    RamFileIndex.rebuildAsync(appCtx, File(rootPath), force = true) { _, _ ->
                        latch.countDown()
                    }
                    latch.await()
                }
                val sources = ArrayList<SemanticIndexer.MediaSourceItem>(4096)
                for (e in RamFileIndex.currentEntries()) {
                    if (e.isDir || e.size < 8 * 1024L) continue
                    val (isImg, isVid) = SemanticIndexer.isSupportedExt(e.ext)
                    if (!isImg && !isVid) continue
                    sources.add(SemanticIndexer.MediaSourceItem(e.path, File(e.path), null, e.lastModified, e.size, isVid))
                }

                // 2. Vung Termux ~/ (neu da noi SAF)
                val treeUri = termuxUriStr?.takeIf { it.isNotBlank() }?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() }
                if (treeUri != null) {
                    var safList = UnifiedIndexSync.currentSafEntries()
                    if (safList.isEmpty()) {
                        val (scanned, _) = UnifiedIndexSync.scanSafSnapshot(appCtx, treeUri)
                        if (scanned.isNotEmpty()) {
                            UnifiedIndexSync.updateSafSnapshot(scanned)
                            safList = scanned
                        }
                    }
                    for (se in safList) {
                        if (se.isDir || se.size < 8 * 1024L) continue
                        val ext = se.name.substringAfterLast('.', "")
                        val (isImg, isVid) = SemanticIndexer.isSupportedExt(ext)
                        if (!isImg && !isVid) continue
                        val u = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, se.docId)
                        sources.add(SemanticIndexer.MediaSourceItem("saf:${se.docId}", null, u, se.lastModified, se.size, isVid))
                    }
                }

                // 3. Vung sau Android/data + obb (tu kich Termux neu tram dang tat & da co quyen RUN_COMMAND)
                if (!DeepBridgeClient.currentStatus().connected && DeepBridgeClient.hasTermuxRunPermission(appCtx)) {
                    notifyText("Đang tự khởi động cầu nối Vùng sâu qua Termux...", 0, 0, true)
                    DeepBridgeClient.ensureConnectedViaTermux(appCtx, waitMs = 5000L)
                }
                if (DeepBridgeClient.currentStatus().connected) {
                    var deepList = UnifiedIndexSync.currentDeepEntries()
                    if (deepList.isEmpty()) {
                        val (scanned, _) = UnifiedIndexSync.scanDeepSnapshot()
                        if (scanned.isNotEmpty()) {
                            UnifiedIndexSync.updateDeepSnapshot(scanned)
                            deepList = scanned
                        }
                    }
                    for (de in deepList) {
                        if (de.isDir || de.size < 8 * 1024L) continue
                        val lowP = de.path.lowercase(Locale.ROOT)
                        if (lowP.contains("/cache/") || lowP.contains("/code_cache/") || lowP.contains("/.thumbnails/")) continue
                        val ext = de.name.substringAfterLast('.', "")
                        val (isImg, isVid) = SemanticIndexer.isSupportedExt(ext)
                        if (!isImg && !isVid) continue
                        val u = DeepBridgeProto.mediaUriForPath(de.path)
                        sources.add(SemanticIndexer.MediaSourceItem("deep:${de.path}", null, u, de.lastModified, de.size, isVid))
                    }
                }

                val doneLatch = java.util.concurrent.CountDownLatch(1)
                var lastNotifMs = 0L

                SemanticIndexer.indexMissingSourcesAsync(
                    context = appCtx,
                    sources = sources,
                    onProgress = { d, tot ->
                        val now = System.currentTimeMillis()
                        val st = SemanticIndexer.liveState()
                        val clock = SemanticIndexer.formatLiveClock(st)
                        if (tot == 0 || d >= tot || st.stopped) {
                            val totalVec = SemanticVecDb.get(appCtx).indexedCount()
                            val msg = if (st.stopped) {
                                "Đã tạm dừng ở $d/$tot • $clock (đã lưu $totalVec mục)"
                            } else {
                                "Hoàn tất học nền: $totalVec ảnh/video • $clock"
                            }
                            notifyText(msg, tot, tot, false)
                            doneLatch.countDown()
                        } else if (now - lastNotifMs >= 900L) {
                            lastNotifMs = now
                            notifyText("Đang học $d/$tot • $clock", d, tot, false)
                        }
                    },
                    onBatchCommitted = {}
                )

                // Cap nhat dong ho song moi giay + phanh pin an toan (< 10% khong sac -> tu dung)
                var batTick = 0
                while (doneLatch.count > 0L) {
                    if (!SemanticIndexer.isIndexing()) break
                    batTick++
                    if (batTick % 10 == 0 && isBatteryTooLow(appCtx)) {
                        android.util.Log.w("LocalFM", "AiIndexService: Pin < 10%, tu dung hoc nen de bao ve may")
                        SemanticIndexer.requestStop()
                        notifyText("Pin dưới 10% — đã tự dừng học nền để bảo vệ máy", 0, 0, false)
                        break
                    }
                    val st = SemanticIndexer.liveState()
                    if (st.total > 0) {
                        val clock = SemanticIndexer.formatLiveClock(st)
                        notifyText("Đang học ${st.done}/${st.total} • $clock", st.done, st.total, false)
                    }
                    try {
                        if (doneLatch.await(1L, java.util.concurrent.TimeUnit.SECONDS)) break
                    } catch (_: InterruptedException) {
                        break
                    }
                }

                // Pha 2: Hoc AI Am thanh (Whisper-Small Int8) cho Nhac & Video 3 vung
                if (WhisperAsrEngine.isModelReady() && !isBatteryTooLow(appCtx) && !SemanticIndexer.liveState().stopped) {
                    val audioSources = ArrayList<SemanticIndexer.MediaSourceItem>(256)
                    for (e in RamFileIndex.currentEntries()) {
                        if (e.isDir || e.size < 16 * 1024L) continue
                        if (!WhisperAsrEngine.isSupportedExt(e.ext)) continue
                        audioSources.add(SemanticIndexer.MediaSourceItem(e.path, File(e.path), null, e.lastModified, e.size, e.ext in WhisperAsrEngine.VIDEO_EXTS))
                    }
                    if (treeUri != null) {
                        for (se in UnifiedIndexSync.currentSafEntries()) {
                            if (se.isDir || se.size < 16 * 1024L) continue
                            val ext = se.name.substringAfterLast('.', "")
                            if (!WhisperAsrEngine.isSupportedExt(ext)) continue
                            val u = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, se.docId)
                            audioSources.add(SemanticIndexer.MediaSourceItem("saf:${se.docId}", null, u, se.lastModified, se.size, ext in WhisperAsrEngine.VIDEO_EXTS))
                        }
                    }
                    if (DeepBridgeClient.currentStatus().connected) {
                        for (de in UnifiedIndexSync.currentDeepEntries()) {
                            if (de.isDir || de.size < 16 * 1024L) continue
                            val lowP = de.path.lowercase(Locale.ROOT)
                            if (lowP.contains("/cache/") || lowP.contains("/code_cache/") || lowP.contains("/.thumbnails/")) continue
                            val ext = de.name.substringAfterLast('.', "")
                            if (!WhisperAsrEngine.isSupportedExt(ext)) continue
                            val u = DeepBridgeProto.mediaUriForPath(de.path)
                            audioSources.add(SemanticIndexer.MediaSourceItem("deep:${de.path}", null, u, de.lastModified, de.size, ext in WhisperAsrEngine.VIDEO_EXTS))
                        }
                    }
                    if (audioSources.isNotEmpty()) {
                        notifyText("🎙 Bắt đầu lập chỉ mục AI âm thanh (${audioSources.size} tệp)...", 0, audioSources.size, false)
                        AudioAsrIndexer.indexSourcesBlocking(appCtx, audioSources) { d, tot, nm ->
                            if (isBatteryTooLow(appCtx)) {
                                AudioAsrIndexer.requestStop()
                            } else {
                                notifyText("🎙 Học âm thanh $d/$tot: ${nm.take(24)}", d, tot, false)
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                android.util.Log.w("LocalFM", "AiIndexService loop error: ${t.message}")
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
                runningLoop.set(false)
                activeRunning.set(false)
                if (!MainActivity.isUiVisibleNow()) {
                    Siglip2Engine.unloadIfIdle(minIdleMs = 0L)
                    WhisperAsrEngine.unloadIfIdle(minIdleMs = 0L)
                }
                stopCleanly()
            }
        }, "lfm-ai-bg-service").start()

        return START_NOT_STICKY
    }

    private fun startForegroundSafe(notif: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }
    }

    private fun isBatteryTooLow(ctx: Context): Boolean = runCatching {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager ?: return false
        val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) bm.isCharging else false
        pct in 1..9 && !charging
    }.getOrDefault(false)

    private fun stopCleanly() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun notifyText(text: String, done: Int, total: Int, indeterminate: Boolean) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notif = buildNotif(
            title = "Local FM • AI ảnh và đoạn phim",
            text = text,
            done = done,
            total = total,
            indeterminate = indeterminate
        )
        runCatching { nm.notify(NOTIF_ID, notif) }
    }

    private fun buildNotif(
        title: String,
        text: String,
        done: Int,
        total: Int,
        indeterminate: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this, 10, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AiIndexService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this, 11, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val b = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Dừng học",
                    stopPi
                ).build()
            )
        if (total > 0) {
            b.setProgress(total, done.coerceIn(0, total), indeterminate)
        } else if (indeterminate) {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Học chỉ mục AI nền",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    companion object {
        private val activeRunning = AtomicBoolean(false)
        fun isRunningNow(): Boolean = activeRunning.get()

        private const val CHANNEL_ID = "localfm_ai_index_bg"
        private const val NOTIF_ID = 3302
        private const val ACTION_STOP = "dev.bosz.localfm.ACTION_STOP_AI_BG"
        private const val EXTRA_ROOT_PATH = "root_path"
        private const val EXTRA_TERMUX_URI = "termux_uri"

        fun start(context: Context, rootPath: String, termuxTreeUri: android.net.Uri? = null) {
            runCatching {
                val i = Intent(context, AiIndexService::class.java).apply {
                    putExtra(EXTRA_ROOT_PATH, rootPath)
                    if (termuxTreeUri != null) putExtra(EXTRA_TERMUX_URI, termuxTreeUri.toString())
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
            }
        }

        fun stop(context: Context) {
            SemanticIndexer.requestStop()
            AudioAsrIndexer.requestStop()
            runCatching {
                val i = Intent(context, AiIndexService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(i)
            }
        }
    }
}
