package dev.bosz.localfm

import android.content.ContentProvider
import android.content.pm.ApplicationInfo
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

data class DeepItem(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val lastModified: Long,
    val canRead: Boolean,
    val canWrite: Boolean
)

data class DeepBridgeStatus(
    val connected: Boolean,
    val daemonUid: Int = -1,
    val daemonPid: Int = -1,
    val version: String = ""
)

data class DeepPasteDest(
    val dirPath: String,
    val label: String,
    val reload: () -> Unit
)

internal object DeepBridgeProto {
    const val AUTHORITY = "dev.bosz.localfm.deepbridge"
    const val DESCRIPTOR = "dev.bosz.localfm.IDeepBridge"
    const val PROTOCOL_VERSION = "0.4.0-deep"

    const val METHOD_REGISTER = "register_bridge"
    const val METHOD_SELF_TEST = "self_test"

    const val KEY_BINDER = "binder"
    const val KEY_PID = "pid"
    const val KEY_UID = "uid"
    const val KEY_APP_TOKEN = "app_token"

    const val EXT_ROOT = "/storage/emulated/0"
    const val DEEP_DATA = "/storage/emulated/0/Android/data"
    const val DEEP_OBB = "/storage/emulated/0/Android/obb"

    fun mediaUriForPath(path: String): Uri = Uri.Builder()
        .scheme("content")
        .authority(AUTHORITY)
        .appendPath("file")
        .appendQueryParameter("path", path)
        .build()

    const val TX_PING = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TX_LIST = IBinder.FIRST_CALL_TRANSACTION + 2
    const val TX_MKDIR = IBinder.FIRST_CALL_TRANSACTION + 3
    const val TX_RENAME = IBinder.FIRST_CALL_TRANSACTION + 4
    const val TX_DELETE = IBinder.FIRST_CALL_TRANSACTION + 5
    const val TX_COPY_MOVE = IBinder.FIRST_CALL_TRANSACTION + 6
    const val TX_READ_TEXT = IBinder.FIRST_CALL_TRANSACTION + 7
    const val TX_SHA256 = IBinder.FIRST_CALL_TRANSACTION + 8
    const val TX_OPEN_FD = IBinder.FIRST_CALL_TRANSACTION + 9
    const val TX_SHUTDOWN = IBinder.FIRST_CALL_TRANSACTION + 10
}

/**
 * Quan ly dau noi Binder IPC phia ung dung local-fm (0 quyen mang).
 */
object DeepBridgeClient {
    private const val TERMUX_PKG = "com.termux"
    private const val TERMUX_RUN_SVC = "com.termux.app.RunCommandService"
    private const val TERMUX_ACTION_RUN = "com.termux.RUN_COMMAND"
    private const val TERMUX_PERM_RUN = "com.termux.permission.RUN_COMMAND"
    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val TERMUX_PROJECT_ROOT = "/data/data/com.termux/files/home/teen-repo/local-fm"
    private const val TERMUX_BRIDGE_SCRIPT = TERMUX_PROJECT_ROOT + "/scripts/start-deep-bridge.sh"
    private const val TERMUX_DL_MODEL_SCRIPT = TERMUX_PROJECT_ROOT + "/scripts/download-model.sh"
    private const val TERMUX_MEDIA_STUDIO_SCRIPT = TERMUX_PROJECT_ROOT + "/scripts/media-studio.sh"
    private const val TERMUX_WORKDIR = TERMUX_PROJECT_ROOT

    @Volatile private var lastAutoStartMs = 0L

    fun hasTermuxRunPermission(context: android.content.Context): Boolean {
        return context.checkSelfPermission(TERMUX_PERM_RUN) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /**
     * Goi ngam Termux RunCommandService chay start-deep-bridge.sh (khong can copy-paste tay).
     * Tra ve Pair(ok, thongBao).
     */
    fun requestTermuxMediaStudio(
        context: android.content.Context,
        jobFilePath: String
    ): Pair<Boolean, String> {
        if (!hasTermuxRunPermission(context)) {
            return false to "Chưa cấp quyền RUN_COMMAND cho Local FM để chạy FFmpeg Termux"
        }
        return runCatching {
            val intent = android.content.Intent(TERMUX_ACTION_RUN).apply {
                setClassName(TERMUX_PKG, TERMUX_RUN_SVC)
                putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf(TERMUX_MEDIA_STUDIO_SCRIPT, jobFilePath))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_WORKDIR)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true to "Đã gửi tác vụ sang FFmpeg Termux"
        }.getOrElse { e ->
            false to "Không gọi được Termux FFmpeg: ${e.message}"
        }
    }

    fun requestTermuxAutoStart(
        context: android.content.Context,
        cooldownMs: Long = 3500L
    ): Pair<Boolean, String> {
        if (currentStatus().connected) return true to "Trạm vùng sâu đang sống"
        val now = System.currentTimeMillis()
        if (cooldownMs > 0L && (now - lastAutoStartMs) < cooldownMs) {
            return true to "Đang chờ Termux kích trạm vùng sâu..."
        }
        if (!hasTermuxRunPermission(context)) {
            return false to "Chưa cấp quyền RUN_COMMAND cho Local FM (cần cấp 1 lần để tự kích Termux)"
        }
        return runCatching {
            val intent = android.content.Intent(TERMUX_ACTION_RUN).apply {
                setClassName(TERMUX_PKG, TERMUX_RUN_SVC)
                putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf(TERMUX_BRIDGE_SCRIPT))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_WORKDIR)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            }
            lastAutoStartMs = now
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true to "Đã gửi lệnh tự kích trạm vùng sâu qua Termux (đợi 2–4 giây)..."
        }.getOrElse { err ->
            android.util.Log.w("LocalFM", "requestTermuxAutoStart: ${err.message}")
            false to "Không gọi được Termux ngầm: ${err.message ?: err.javaClass.simpleName}"
        }
    }

    /**
     * Day lenh tai model AI tu dong sang Termux chay ngam (Local FM van giu 0 ket noi mang ngoai).
     */
    fun requestTermuxDownloadModel(context: android.content.Context, modelId: String): Pair<Boolean, String> {
        if (!hasTermuxRunPermission(context)) {
            return false to "Chưa cấp quyền RUN_COMMAND cho Local FM (cần cấp 1 lần để tự tải qua Termux)"
        }
        return runCatching {
            val intent = android.content.Intent(TERMUX_ACTION_RUN).apply {
                setClassName(TERMUX_PKG, TERMUX_RUN_SVC)
                putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf(TERMUX_DL_MODEL_SCRIPT, modelId))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_WORKDIR)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true to "Đã gửi lệnh tải tự động [$modelId] qua Termux — theo dõi tiến độ ngay trên thẻ!"
        }.getOrElse { err ->
            android.util.Log.w("LocalFM", "requestTermuxDownloadModel: ${err.message}")
            false to "Không gọi được Termux tải model: ${err.message ?: err.javaClass.simpleName}"
        }
    }

    fun ensureConnectedViaTermux(context: android.content.Context, waitMs: Long = 5000L): Boolean {
        if (currentStatus().connected) return true
        val (ok, _) = requestTermuxAutoStart(context, cooldownMs = 2000L)
        if (!ok) return false
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            if (currentStatus().connected) return true
            try { Thread.sleep(250L) } catch (_: InterruptedException) { break }
        }
        return currentStatus().connected
    }
    private val binderRef = AtomicReference<IBinder?>(null)
    private val statusRef = AtomicReference(DeepBridgeStatus(false))
    private val listeners = CopyOnWriteArrayList<(DeepBridgeStatus) -> Unit>()
    private val deathRecipient = IBinder.DeathRecipient {
        binderRef.set(null)
        updateStatus(DeepBridgeStatus(false))
    }

    private fun updateStatus(st: DeepBridgeStatus) {
        statusRef.set(st)
        listeners.forEach { runCatching { it(st) } }
    }

    fun addListener(listener: (DeepBridgeStatus) -> Unit) {
        listeners.add(listener)
        listener(statusRef.get())
    }

    fun removeListener(listener: (DeepBridgeStatus) -> Unit) {
        listeners.remove(listener)
    }

    fun currentStatus(): DeepBridgeStatus = statusRef.get()

    internal fun attachBinder(binder: IBinder): Boolean {
        val old = binderRef.getAndSet(binder)
        if (old != null && old !== binder) {
            runCatching { old.unlinkToDeath(deathRecipient, 0) }
        }
        runCatching { binder.linkToDeath(deathRecipient, 0) }
        val st = pingInternal(binder)
        if (st.connected) {
            updateStatus(st)
            return true
        }
        binderRef.compareAndSet(binder, null)
        updateStatus(DeepBridgeStatus(false))
        return false
    }

    fun refreshStatus(): DeepBridgeStatus {
        val b = binderRef.get()
        if (b == null || !b.isBinderAlive) {
            binderRef.set(null)
            val off = DeepBridgeStatus(false)
            updateStatus(off)
            return off
        }
        val st = pingInternal(b)
        if (!st.connected) binderRef.compareAndSet(b, null)
        updateStatus(st)
        return st
    }

    private fun requireBinder(): IBinder {
        val b = binderRef.get()
        if (b == null || !b.isBinderAlive) {
            binderRef.set(null)
            updateStatus(DeepBridgeStatus(false))
            throw IllegalStateException("Trạm vùng sâu chưa bật hoặc đã ngắt kết nối")
        }
        return b
    }

    private fun pingInternal(b: IBinder): DeepBridgeStatus {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            if (!b.transact(DeepBridgeProto.TX_PING, data, reply, 0)) {
                return DeepBridgeStatus(false)
            }
            reply.readException()
            val uid = reply.readInt()
            val pid = reply.readInt()
            val ver = reply.readString() ?: ""
            DeepBridgeStatus(true, uid, pid, ver)
        } catch (_: Throwable) {
            DeepBridgeStatus(false)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun listDir(
        dirPath: String,
        showHidden: Boolean,
        sortOrder: SortOrder = SortOrder.NAME_ASC,
        computeDeepMtime: Boolean = (sortOrder == SortOrder.NEWEST || sortOrder == SortOrder.OLDEST)
    ): Result<List<DeepItem>> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(dirPath)
            data.writeInt(if (showHidden) 1 else 0)
            data.writeInt(if (computeDeepMtime) 1 else 0)
            if (!b.transact(DeepBridgeProto.TX_LIST, data, reply, 0)) {
                throw IllegalStateException("Không gọi được trạm vùng sâu")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val err = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(err.ifEmpty { "Không đọc được thư mục vùng sâu" })
            val count = reply.readInt()
            val out = ArrayList<DeepItem>(count)
            for (i in 0 until count) {
                val p = reply.readString() ?: ""
                val n = reply.readString() ?: ""
                val isDir = reply.readInt() == 1
                val size = reply.readLong()
                val mod = reply.readLong()
                val flags = reply.readInt()
                out.add(
                    DeepItem(
                        path = p,
                        name = n,
                        isDir = isDir,
                        size = size,
                        lastModified = mod,
                        canRead = (flags and 1) != 0,
                        canWrite = (flags and 2) != 0
                    )
                )
            }
            sortDeepItems(out, sortOrder)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun sortDeepItems(items: List<DeepItem>, sortOrder: SortOrder): List<DeepItem> {
        val cmp = when (sortOrder) {
            SortOrder.NEWEST -> compareByDescending<DeepItem> { it.lastModified }.thenBy { it.name.lowercase(Locale.ROOT) }
            SortOrder.OLDEST -> compareBy<DeepItem> { it.lastModified }.thenBy { it.name.lowercase(Locale.ROOT) }
            SortOrder.NAME_ASC -> compareBy<DeepItem> { it.name.lowercase(Locale.ROOT) }
            SortOrder.NAME_DESC -> compareByDescending<DeepItem> { it.name.lowercase(Locale.ROOT) }
            SortOrder.SIZE_DESC -> compareByDescending<DeepItem> { it.size }.thenBy { it.name.lowercase(Locale.ROOT) }
            SortOrder.SIZE_ASC -> compareBy<DeepItem> { it.size }.thenBy { it.name.lowercase(Locale.ROOT) }
        }
        return items.sortedWith(compareByDescending<DeepItem> { it.isDir }.then(cmp))
    }

    fun mkdir(parentPath: String, name: String): Result<String> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(parentPath)
            data.writeString(name)
            if (!b.transact(DeepBridgeProto.TX_MKDIR, data, reply, 0)) {
                throw IllegalStateException("Lỗi gọi Binder TX_MKDIR")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val msg = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(msg.ifEmpty { "Không tạo được thư mục" })
            msg
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun rename(path: String, newName: String): Result<String> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(path)
            data.writeString(newName)
            if (!b.transact(DeepBridgeProto.TX_RENAME, data, reply, 0)) {
                throw IllegalStateException("Lỗi gọi Binder TX_RENAME")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val msg = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(msg.ifEmpty { "Không đổi được tên" })
            msg
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun delete(path: String): Result<Unit> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(path)
            if (!b.transact(DeepBridgeProto.TX_DELETE, data, reply, 0)) {
                throw IllegalStateException("Lỗi gọi Binder TX_DELETE")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val msg = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(msg.ifEmpty { "Không xóa được mục vùng sâu" })
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun copyOrMove(srcPath: String, dstDirPath: String, isMove: Boolean): Result<String> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(srcPath)
            data.writeString(dstDirPath)
            data.writeInt(if (isMove) 1 else 0)
            if (!b.transact(DeepBridgeProto.TX_COPY_MOVE, data, reply, 0)) {
                throw IllegalStateException("Lỗi gọi Binder TX_COPY_MOVE")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val msg = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(msg.ifEmpty { "Chép/dời thất bại" })
            msg
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun readTextPreview(path: String, maxBytes: Int = 128 * 1024): Result<Pair<String, Boolean>> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(path)
            data.writeInt(maxBytes)
            if (!b.transact(DeepBridgeProto.TX_READ_TEXT, data, reply, 0)) {
                throw IllegalStateException("Lỗi gọi Binder TX_READ_TEXT")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val err = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(err.ifEmpty { "Không đọc được nội dung tệp" })
            val bytes = reply.createByteArray() ?: ByteArray(0)
            val truncated = reply.readInt() == 1
            String(bytes, Charsets.UTF_8) to truncated
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun sha256(path: String): Result<String> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(path)
            if (!b.transact(DeepBridgeProto.TX_SHA256, data, reply, 0)) {
                throw IllegalStateException("Lỗi gọi Binder TX_SHA256")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val res = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(res.ifEmpty { "Không tính được SHA-256" })
            res
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun openFd(path: String, writeMode: Boolean): Result<ParcelFileDescriptor> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            data.writeString(path)
            data.writeInt(if (writeMode) 1 else 0)
            if (!b.transact(DeepBridgeProto.TX_OPEN_FD, data, reply, 0)) {
                throw IllegalStateException("Lỗi gọi Binder TX_OPEN_FD")
            }
            reply.readException()
            val ok = reply.readInt() == 1
            val err = reply.readString() ?: ""
            if (!ok) throw IllegalStateException(err.ifEmpty { "Không mở được ống tệp" })
            val pfd = ParcelFileDescriptor.CREATOR.createFromParcel(reply)
            pfd ?: throw IllegalStateException("Ống tệp trống")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun shutdownDaemon(): Result<Unit> = runCatching {
        val b = requireBinder()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeepBridgeProto.DESCRIPTOR)
            b.transact(DeepBridgeProto.TX_SHUTDOWN, data, reply, 0)
            reply.readException()
        } finally {
            data.recycle()
            reply.recycle()
            binderRef.set(null)
            updateStatus(DeepBridgeStatus(false))
        }
    }
}

/**
 * Cong don Binder IPC phia app. Chi cho phep uid=2000 (shell) hoac uid=0 (root) goi vao.
 */
class DeepBridgeProvider : ContentProvider() {
    companion object {
        private val appToken = Binder()
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val callingUid = Binder.getCallingUid()
        if (callingUid != 2000 && callingUid != 0) {
            throw SecurityException("Tu choi UID la ($callingUid) goi DeepBridgeProvider")
        }
        val isProdMethod = (method == DeepBridgeProto.METHOD_REGISTER || method == DeepBridgeProto.METHOD_SELF_TEST)
        if (!isProdMethod) {
            val isDebuggable = ((context?.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            if (!isDebuggable) {
                throw SecurityException("Method thu nghiem bi khoa tren ban Release: $method")
            }
        }
        return when (method) {
            DeepBridgeProto.METHOD_REGISTER -> {
                val binder = extras?.getBinder(DeepBridgeProto.KEY_BINDER)
                    ?: throw IllegalArgumentException("Thieu binder tu tram phu tro")
                val attached = DeepBridgeClient.attachBinder(binder)
                Bundle().apply {
                    putBoolean("ok", attached)
                    putInt("app_uid", Process.myUid())
                    putInt("app_pid", Process.myPid())
                    putBinder(DeepBridgeProto.KEY_APP_TOKEN, appToken)
                }
            }
            DeepBridgeProto.METHOD_SELF_TEST -> {
                val st = DeepBridgeClient.refreshStatus()
                val dataRes = if (st.connected) DeepBridgeClient.listDir(DeepBridgeProto.DEEP_DATA, true) else null
                val obbRes = if (st.connected) DeepBridgeClient.listDir(DeepBridgeProto.DEEP_OBB, true) else null
                Bundle().apply {
                    putBoolean("connected", st.connected)
                    putInt("daemon_uid", st.daemonUid)
                    putInt("daemon_pid", st.daemonPid)
                    putString("daemon_version", st.version)
                    putInt("app_uid", Process.myUid())
                    putInt("app_pid", Process.myPid())
                    putInt("data_count", dataRes?.getOrNull()?.size ?: -1)
                    putInt("obb_count", obbRes?.getOrNull()?.size ?: -1)
                    putString("data_err", dataRes?.exceptionOrNull()?.message ?: "")
                    putString("obb_err", obbRes?.exceptionOrNull()?.message ?: "")
                }
            }
            "ai_test" -> {
                val t0 = System.currentTimeMillis()
                val ready = Siglip2Engine.isModelReady()
                val qVec = Siglip2Engine.encodeText("địa chỉ ip")
                val tText = System.currentTimeMillis() - t0
                var imgPath = ""
                var imgVec: FloatArray? = null
                val tImg0 = System.currentTimeMillis()
                val roots = listOf(
                    java.io.File("/storage/emulated/0/Pictures/Screenshots"),
                    java.io.File("/storage/emulated/0/DCIM/Screenshots"),
                    java.io.File("/storage/emulated/0/DCIM/Camera"),
                    java.io.File("/storage/emulated/0/Download")
                )
                var sampleFile: java.io.File? = null
                for (r in roots) {
                    sampleFile = r.listFiles()?.firstOrNull { f ->
                        f.isFile && f.length() > 12_000L &&
                            f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp")
                    }
                    if (sampleFile != null) break
                }
                if (sampleFile != null) {
                    imgPath = sampleFile.path
                    val bmp = android.graphics.BitmapFactory.decodeFile(sampleFile.path)
                    if (bmp != null) {
                        try {
                            imgVec = Siglip2Engine.encodeBitmap(bmp)
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
                val tImg = System.currentTimeMillis() - tImg0
                var cos = -9f
                if (qVec != null && imgVec != null) {
                    var d = 0f
                    for (i in qVec.indices) d += qVec[i] * imgVec[i]
                    cos = d
                }
                val dbCnt = context?.let { SemanticVecDb.get(it).indexedCount() } ?: -1
                Bundle().apply {
                    putBoolean("model_ready", ready)
                    putBoolean("text_ok", qVec != null)
                    putInt("text_dim", qVec?.size ?: 0)
                    putLong("text_ms", tText)
                    putString("sample_img", imgPath)
                    putBoolean("vision_ok", imgVec != null)
                    putInt("vision_dim", imgVec?.size ?: 0)
                    putLong("vision_ms", tImg)
                    putFloat("cosine", cos)
                    putInt("db_indexed", dbCnt)
                    putString("last_err", Siglip2Engine.lastError ?: "")
                }
            }
            "auto_start_deep" -> {
                val ctx = context ?: throw IllegalStateException("Thieu context")
                val (ok, msg) = DeepBridgeClient.requestTermuxAutoStart(ctx, cooldownMs = 0L)
                Bundle().apply {
                    putBoolean("ok", ok)
                    putString("msg", msg)
                    putBoolean("has_perm", DeepBridgeClient.hasTermuxRunPermission(ctx))
                }
            }
            "fts_test" -> {
                val ctx = context ?: throw IllegalStateException("Thieu context")
                val q = arg?.takeIf { it.isNotBlank() } ?: "địa chỉ ip"
                val parsed = SearchEngine.parseSmartQuery(q)
                val t0 = System.currentTimeMillis()
                val hits = ContentFtsDb.get(ctx).searchContent(
                    tokens = parsed.includeTokens,
                    pathPrefix = "/storage/emulated/0/",
                    limit = 50,
                    phrases = parsed.phrases,
                    excludeTokens = parsed.excludeTokens
                )
                val ms = System.currentTimeMillis() - t0
                val top = hits.take(3).joinToString(" | ") { h ->
                    "${java.io.File(h.path).name}(sc=${h.score}): ${h.snippet.take(50)}"
                }
                Bundle().apply {
                    putString("query", q)
                    putInt("count", hits.size)
                    putLong("ms", ms)
                    putString("top3", top)
                }
            }
            "ocr_test" -> {
                val ctx = context ?: throw IllegalStateException("Thieu context")
                val q = arg?.takeIf { it.isNotBlank() } ?: "địa chỉ ip"
                val parsed = SearchEngine.parseSmartQuery(q)
                val t0 = System.currentTimeMillis()
                val hits = MediaOcrDb.get(ctx).searchMedia(
                    tokens = parsed.includeTokens,
                    pathPrefix = "/storage/emulated/0/",
                    includeImages = true,
                    includeVideos = true,
                    limit = 50,
                    phrases = parsed.phrases,
                    excludeTokens = parsed.excludeTokens
                )
                val ms = System.currentTimeMillis() - t0
                val top = hits.take(3).joinToString(" | ") { h ->
                    "${java.io.File(h.path).name}(sc=${h.score}): ${h.snippet.take(55)}"
                }
                Bundle().apply {
                    putString("query", q)
                    putInt("count", hits.size)
                    putLong("ms", ms)
                    putString("top3", top)
                }
            }
            "asr_test" -> {
                val ctx = context ?: throw IllegalStateException("Thieu context")
                val filePath = arg?.takeIf { it.isNotBlank() } ?: ""
                val f = java.io.File(filePath)
                val t0 = System.currentTimeMillis()
                val segs = if (f.isFile) WhisperAsrEngine.transcribeMedia(ctx, f, null, maxSec = 70) else emptyList()
                val ms = System.currentTimeMillis() - t0
                if (f.isFile && segs.isNotEmpty()) {
                    AudioAsrDb.get(ctx).saveTranscript(f.path, f.lastModified(), f.length(), segs)
                }
                val qHits = AudioAsrDb.get(ctx).searchAudio(listOf("meo", "chon"), "/storage/emulated/0/", 5)
                Bundle().apply {
                    putBoolean("model_ready", WhisperAsrEngine.isModelReady())
                    putBoolean("file_exists", f.isFile)
                    putInt("seg_count", segs.size)
                    putLong("ms", ms)
                    putString("last_err", WhisperAsrEngine.lastError ?: "")
                    putString("sample", segs.take(3).joinToString(" | ") { "[${it.startMs / 1000}s] ${it.text.take(60)}" })
                    putInt("db_total", AudioAsrDb.get(ctx).indexedCount())
                    putInt("search_hits", qHits.size)
                    putString("search_top", qHits.firstOrNull()?.let { "${java.io.File(it.path).name}@${it.timeMs}ms: ${it.snippet.take(60)}" } ?: "")
                }
            }
            "hub_archive_test" -> {
                val ctx = context ?: throw IllegalStateException("Thieu context")
                AiModelHub.init(ctx)
                val tmpDir = java.io.File(ctx.cacheDir, "test_arc_${System.currentTimeMillis()}").apply { mkdirs() }
                val srcFile = java.io.File(tmpDir, "hello_vn.txt").apply { writeText("LocalFM Gói Trần AES-256 + ZipSlip Guard OK!") }
                val zipFile = java.io.File(tmpDir, "secure.zip")
                val tgzFile = java.io.File(tmpDir, "pack.tar.gz")
                val outGood = java.io.File(tmpDir, "out_good")
                val outBad = java.io.File(tmpDir, "out_bad")
                val outTgz = java.io.File(tmpDir, "out_tgz")

                val cZip = ArchiveEngine.compressBlocking(listOf(srcFile), zipFile, ArchiveFormat.ZIP, 6, "MatKhau@123")
                val listZip = ArchiveEngine.listEntries(zipFile, "MatKhau@123").getOrDefault(emptyList())
                val eBadPwd = ArchiveEngine.extractBlocking(zipFile, outBad, "SaiMatKhau")
                val eGoodPwd = ArchiveEngine.extractBlocking(zipFile, outGood, "MatKhau@123")
                val contentMatch = java.io.File(outGood, "hello_vn.txt").takeIf { it.isFile }?.readText() == srcFile.readText()

                val cTgz = ArchiveEngine.compressBlocking(listOf(srcFile), tgzFile, ArchiveFormat.TAR_GZ)
                val eTgz = ArchiveEngine.extractBlocking(tgzFile, outTgz)
                val tgzMatch = java.io.File(outTgz, "hello_vn.txt").takeIf { it.isFile }?.readText() == srcFile.readText()

                var zipSlipBlocked = false
                try {
                    ArchiveEngine.resolveSafeTarget(outGood, "../../evil_escape.txt")
                } catch (_: SecurityException) {
                    zipSlipBlocked = true
                }
                tmpDir.deleteRecursively()

                // Test xep ngan vector rieng theo model (bao toan siglip2)
                val origVision = AiModelHub.activeVisionModelId
                val origDepth = AiModelHub.activeFrameDepth
                val origSiglipCount = SemanticVecDb.countForModelSlot(ctx, "siglip2")
                AiModelHub.setActiveVisionModel(ctx, "test_slot_b")
                val dummyVec = FloatArray(768) { 0.01f }
                SemanticVecDb.get(ctx).upsertBatch(listOf(
                    SemanticVecDb.MediaVecRecord("/tmp/dummy_slot_b.jpg", 1L, 100L, SemanticVecDb.KIND_IMAGE, listOf(0L to dummyVec), 3)
                ))
                val slotBCount = SemanticVecDb.countForModelSlot(ctx, "test_slot_b")
                AiModelHub.setActiveVisionModel(ctx, origVision)
                val siglipAfterSwap = SemanticVecDb.countForModelSlot(ctx, "siglip2")
                SemanticVecDb.clearSlot(ctx, "test_slot_b")
                val slotBAfterClear = SemanticVecDb.countForModelSlot(ctx, "test_slot_b")
                val siglipAfterClearB = SemanticVecDb.countForModelSlot(ctx, "siglip2")
                AiModelHub.setFrameDepth(ctx, AiFrameDepth.DEEP)
                val depthChanged = (AiModelHub.activeFrameDepth == AiFrameDepth.DEEP)
                AiModelHub.setFrameDepth(ctx, origDepth)

                Bundle().apply {
                    putBoolean("zip_aes_ok", cZip.ok && eGoodPwd.ok && contentMatch && listZip.any { it.encrypted })
                    putBoolean("zip_bad_pwd_blocked", !eBadPwd.ok)
                    putBoolean("tgz_ok", cTgz.ok && eTgz.ok && tgzMatch)
                    putBoolean("zip_slip_blocked", zipSlipBlocked)
                    putInt("siglip_before", origSiglipCount)
                    putInt("slot_b_written", slotBCount)
                    putInt("siglip_after_swap", siglipAfterSwap)
                    putInt("slot_b_after_clear", slotBAfterClear)
                    putInt("siglip_after_clear_b", siglipAfterClearB)
                    putBoolean("depth_switch_ok", depthChanged)
                    putInt("vision_presets", AiModelHub.listModels(AiModelKind.VISION).size)
                    putInt("audio_presets", AiModelHub.listModels(AiModelKind.AUDIO).size)
                }
            }
            else -> throw UnsupportedOperationException("Khong ho tro method=$method")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val callingUid = Binder.getCallingUid()
        if (callingUid != Process.myUid()) {
            throw SecurityException("Tu choi UID ngoai ($callingUid) doc tep qua DeepBridgeProvider")
        }
        val path = uri.getQueryParameter("path")
            ?: throw IllegalArgumentException("Thieu tham so path")
        val writeMode = mode.contains('w', ignoreCase = true)
        return DeepBridgeClient.openFd(path, writeMode).getOrThrow()
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? {
        val path = uri.getQueryParameter("path") ?: return null
        val ext = path.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "pdf" -> "application/pdf"
            "txt", "log", "json", "xml", "md" -> "text/plain"
            else -> "application/octet-stream"
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

/**
 * Tram phu tro chay bang /system/bin/app_process64 duoi quyen shell (uid=2000).
 * Nap truc tiep tu base.apk cua local-fm, 0 quyen mang, giao tiep thuan Binder IPC.
 */
object DeepDirListCache {
    private const val TTL_MS = 20_000L
    private const val MAX_DIRS = 32
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<List<DeepItem>, Long>>()

    fun get(path: String, showHidden: Boolean, sortOrder: SortOrder): List<DeepItem>? {
        val key = "$path|$showHidden|${sortOrder.name}"
        val pair = cache[key] ?: return null
        if (System.currentTimeMillis() - pair.second > TTL_MS) {
            cache.remove(key)
            return null
        }
        return pair.first
    }

    fun put(path: String, showHidden: Boolean, sortOrder: SortOrder, items: List<DeepItem>) {
        if (cache.size >= MAX_DIRS) cache.clear()
        cache["$path|$showHidden|${sortOrder.name}"] = items to System.currentTimeMillis()
    }

    fun invalidateAll() {
        cache.clear()
    }
}

object DeepBridgeDaemon {
    private val exitLatch = CountDownLatch(1)

    @JvmStatic
    fun main(args: Array<String>) {
        var allowedAppUid = -1
        for (a in args) {
            if (a.startsWith("--app-uid=")) {
                allowedAppUid = a.substringAfter('=').toIntOrNull() ?: -1
            }
        }
        if (allowedAppUid <= 0) {
            allowedAppUid = resolveAppUid("dev.bosz.localfm")
        }
        if (allowedAppUid <= 0) {
            System.err.println("DEEP_BRIDGE_ERR: Khong xac dinh duoc UID cua dev.bosz.localfm")
            System.exit(2)
            return
        }

        val service = DeepBridgeService(allowedAppUid) {
            Thread {
                runCatching { Thread.sleep(150L) }
                exitLatch.countDown()
                System.exit(0)
            }.start()
        }

        var pushed = false
        var lastErr: Throwable? = null
        for (attempt in 1..4) {
            val res = pushBinderToApp(service)
            if (res.isSuccess) {
                pushed = true
                val b = res.getOrThrow()
                val appPid = b?.getInt("app_pid", -1) ?: -1
                println("DEEP_BRIDGE_READY uid=${Process.myUid()} pid=${Process.myPid()} allowedAppUid=$allowedAppUid appPid=$appPid")
                System.out.flush()
                break
            } else {
                lastErr = res.exceptionOrNull()
                runCatching { Thread.sleep(500L) }
            }
        }
        if (!pushed) {
            System.err.println("DEEP_BRIDGE_PUSH_FAIL: ${lastErr?.javaClass?.simpleName}: ${lastErr?.message}")
            lastErr?.printStackTrace(System.err)
            System.exit(3)
            return
        }

        try {
            exitLatch.await()
        } catch (_: InterruptedException) {
            // Ket thuc sach
        }
    }

    private fun resolveAppUid(pkg: String): Int = runCatching {
        val smCls = Class.forName("android.os.ServiceManager")
        val getSvc = smCls.getMethod("getService", String::class.java)
        val raw = getSvc.invoke(null, "package") as? IBinder ?: return -1
        val stubCls = Class.forName("android.content.pm.IPackageManager\$Stub")
        val pm = stubCls.getMethod("asInterface", IBinder::class.java).invoke(null, raw) ?: return -1
        val mLong = pm.javaClass.methods.firstOrNull {
            it.name == "getPackageUid" && it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == java.lang.Long.TYPE &&
                it.parameterTypes[2] == Integer.TYPE
        }
        if (mLong != null) {
            return (mLong.invoke(pm, pkg, 0L, 0) as? Int) ?: -1
        }
        val mInt = pm.javaClass.methods.firstOrNull {
            it.name == "getPackageUid" && it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == Integer.TYPE &&
                it.parameterTypes[2] == Integer.TYPE
        }
        if (mInt != null) {
            return (mInt.invoke(pm, pkg, 0, 0) as? Int) ?: -1
        }
        -1
    }.getOrDefault(-1)

    private fun buildAttributionSource(): Any? = runCatching {
        val cls = Class.forName("android.content.AttributionSource")
        val ctor3 = cls.constructors.firstOrNull {
            it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == Integer.TYPE &&
                it.parameterTypes[1] == String::class.java &&
                it.parameterTypes[2] == String::class.java
        }
        if (ctor3 != null) {
            return ctor3.newInstance(Process.myUid(), "com.android.shell", null)
        }
        val builderCls = Class.forName("android.content.AttributionSource\$Builder")
        val builder = builderCls.getConstructor(Integer.TYPE).newInstance(Process.myUid())
        builderCls.getMethod("setPackageName", String::class.java).invoke(builder, "com.android.shell")
        builderCls.getMethod("build").invoke(builder)
    }.getOrNull()

    private fun pushBinderToApp(service: IBinder): Result<Bundle?> = runCatching {
        val amCls = Class.forName("android.app.ActivityManager")
        val am = amCls.getMethod("getService").invoke(null)
            ?: throw IllegalStateException("ActivityManager.getService() tra null")
        val token = Binder()
        val getExt = am.javaClass.methods.firstOrNull {
            it.name == "getContentProviderExternal" && it.parameterTypes.size == 4
        } ?: throw NoSuchMethodException("Khong thay getContentProviderExternal(4)")

        val holder = getExt.invoke(am, DeepBridgeProto.AUTHORITY, 0, token, "localfm-bridge")
            ?: throw IllegalStateException("Khong mo duoc provider ${DeepBridgeProto.AUTHORITY}")

        try {
            val providerField = holder.javaClass.getField("provider")
            val provider = providerField.get(holder)
                ?: throw IllegalStateException("ContentProviderHolder.provider = null")

            val extras = Bundle().apply {
                putBinder(DeepBridgeProto.KEY_BINDER, service)
                putInt(DeepBridgeProto.KEY_PID, Process.myPid())
                putInt(DeepBridgeProto.KEY_UID, Process.myUid())
            }

            val attrSource = buildAttributionSource()
            val call5Attr = provider.javaClass.methods.firstOrNull {
                it.name == "call" && it.parameterTypes.size == 5 &&
                    it.parameterTypes[0].name == "android.content.AttributionSource"
            }
            val result: Any? = if (call5Attr != null && attrSource != null) {
                call5Attr.invoke(provider, attrSource, DeepBridgeProto.AUTHORITY, DeepBridgeProto.METHOD_REGISTER, null, extras)
            } else {
                val call5Str = provider.javaClass.methods.firstOrNull {
                    it.name == "call" && it.parameterTypes.size == 5 &&
                        it.parameterTypes[0] == String::class.java
                } ?: throw NoSuchMethodException("Khong thay IContentProvider.call phu hop")
                call5Str.invoke(provider, "com.android.shell", DeepBridgeProto.AUTHORITY, DeepBridgeProto.METHOD_REGISTER, null, extras)
            }
            result as? Bundle
        } finally {
            runCatching {
                val rm = am.javaClass.methods.firstOrNull {
                    it.name == "removeContentProviderExternalAsUser" && it.parameterTypes.size == 3
                }
                rm?.invoke(am, DeepBridgeProto.AUTHORITY, token, 0)
            }
        }
    }
}

private class DeepBridgeService(
    private val allowedAppUid: Int,
    private val onShutdown: () -> Unit
) : Binder() {
    private val deepMtimeCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()
    private val DEEP_MTIME_TTL_MS = 15_000L


    private fun checkCaller() {
        val uid = getCallingUid()
        if (uid != allowedAppUid && uid != 2000 && uid != 0) {
            throw SecurityException("Tu choi goi trai phep tu UID=$uid")
        }
    }

    private fun normalizePath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) {
            throw SecurityException("Đường dẫn rỗng hoặc chứa ký tự không hợp lệ")
        }
        val mapped = when {
            trimmed == "/sdcard" -> DeepBridgeProto.EXT_ROOT
            trimmed.startsWith("/sdcard/") -> DeepBridgeProto.EXT_ROOT + trimmed.removePrefix("/sdcard")
            else -> trimmed
        }
        if (!mapped.startsWith("/")) {
            throw SecurityException("Đường dẫn phải là đường dẫn tuyệt đối")
        }
        val f = File(mapped)
        return try {
            if (f.exists()) {
                f.canonicalPath
            } else {
                val tail = ArrayDeque<String>()
                var cur: File? = f
                while (cur != null && !cur.exists()) {
                    val seg = cur.name
                    if (seg.isEmpty() || seg == "." || seg == ".." || seg.contains('\u0000')) {
                        throw SecurityException("Thành phần đường dẫn không hợp lệ: $seg")
                    }
                    tail.addFirst(seg)
                    cur = cur.parentFile
                }
                val baseCanon = cur?.canonicalPath
                    ?: throw SecurityException("Không xác định được thư mục gốc hợp lệ")
                var acc = baseCanon.trimEnd('/')
                for (seg in tail) {
                    acc = "$acc/$seg"
                }
                acc.ifEmpty { "/" }
            }
        } catch (se: SecurityException) {
            throw se
        } catch (t: Throwable) {
            throw SecurityException("Không chuẩn hóa được đường dẫn an toàn: ${t.message}")
        }
    }

    private fun isInside(path: String, base: String): Boolean =
        path == base || path.startsWith("$base/")

    private fun isDeepAllowed(path: String): Boolean =
        isInside(path, DeepBridgeProto.DEEP_DATA) || isInside(path, DeepBridgeProto.DEEP_OBB)

    private fun isExtAllowed(path: String): Boolean =
        isInside(path, DeepBridgeProto.EXT_ROOT)

    private fun validateSingleName(name: String): String {
        val clean = name.trim()
        if (clean.isEmpty() || clean == "." || clean == ".." || clean.contains('/') || clean.contains('\u0000')) {
            throw IllegalArgumentException("Tên không hợp lệ: $name")
        }
        return clean
    }

    private fun uniqueTarget(destDir: File, rawName: String, isDir: Boolean): File {
        var cand = File(destDir, rawName)
        if (!cand.exists()) return cand
        val base = if (isDir || rawName.indexOf('.', 1) < 0) rawName else rawName.substringBeforeLast('.')
        val ext = if (isDir || rawName.indexOf('.', 1) < 0) "" else ".${rawName.substringAfterLast('.')}"
        for (i in 1..999) {
            cand = File(destDir, "${base}_$i$ext")
            if (!cand.exists()) return cand
        }
        throw IllegalStateException("Quá nhiều tệp trùng tên trong thư mục đích")
    }

    private fun deleteRecursiveSafe(target: File): Boolean {
        val pathObj = target.toPath()
        if (Files.isSymbolicLink(pathObj)) {
            return target.delete()
        }
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                if (!deleteRecursiveSafe(child)) return false
            }
        }
        return target.delete()
    }

    private fun copyRecursive(src: File, dst: File) {
        val srcPath = src.toPath()
        if (Files.isSymbolicLink(srcPath)) {
            return
        }
        if (src.isDirectory) {
            if (!dst.exists() && !dst.mkdirs()) {
                throw IllegalStateException("Không tạo được thư mục ${dst.name}")
            }
            src.listFiles()?.forEach { child ->
                copyRecursive(child, File(dst, child.name))
            }
        } else {
            dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val buf = ByteArray(128 * 1024)
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) {
            reply?.writeString(DeepBridgeProto.DESCRIPTOR)
            return true
        }
        if (code !in DeepBridgeProto.TX_PING..DeepBridgeProto.TX_SHUTDOWN) {
            return super.onTransact(code, data, reply, flags)
        }
        data.enforceInterface(DeepBridgeProto.DESCRIPTOR)
        checkCaller()
        val out = reply ?: return true

        when (code) {
            DeepBridgeProto.TX_PING -> {
                out.writeNoException()
                out.writeInt(Process.myUid())
                out.writeInt(Process.myPid())
                out.writeString(DeepBridgeProto.PROTOCOL_VERSION)
                return true
            }
            DeepBridgeProto.TX_LIST -> {
                val rawPath = data.readString() ?: ""
                val showHidden = data.readInt() == 1
                val needDeepMtime = if (data.dataAvail() >= 4) data.readInt() == 1 else true
                out.writeNoException()
                val canon = normalizePath(rawPath)
                if (!isDeepAllowed(canon)) {
                    out.writeInt(0)
                    out.writeString("Đường dẫn nằm ngoài vùng sâu được phép: $canon")
                    return true
                }
                val dir = File(canon)
                if (!dir.exists() || !dir.isDirectory) {
                    out.writeInt(0)
                    out.writeString("Thư mục không tồn tại: $canon")
                    return true
                }
                val kids = dir.listFiles()
                if (kids == null) {
                    out.writeInt(0)
                    out.writeString("Không có quyền liệt kê: $canon")
                    return true
                }
                val filtered = kids.filter { showHidden || !it.name.startsWith(".") }
                val nowMs = System.currentTimeMillis()
                val mtimeDeadline = nowMs + 650L
                fun deepMtimeOf(rootDir: File): Long {
                    val own = rootDir.lastModified()
                    if (!needDeepMtime) return own
                    val cKey = "${rootDir.path}|$showHidden"
                    deepMtimeCache[cKey]?.let { (cached, ts) ->
                        if (nowMs - ts <= DEEP_MTIME_TTL_MS) return maxOf(own, cached)
                    }
                    var best = own
                    if (System.currentTimeMillis() >= mtimeDeadline) return best
                    val q = ArrayDeque<Pair<File, Int>>()
                    q.add(rootDir to 0)
                    var seen = 0
                    while (q.isNotEmpty() && seen < 1200 && System.currentTimeMillis() < mtimeDeadline) {
                        val (cur, d) = q.removeFirst()
                        val sub = cur.listFiles() ?: continue
                        for (c in sub) {
                            seen++
                            val cn = c.name
                            if (!showHidden && cn.startsWith(".")) continue
                            val cm = c.lastModified()
                            if (cm > best) best = cm
                            if (c.isDirectory && d < 5 && seen < 1200) {
                                q.addLast(c to (d + 1))
                            }
                        }
                    }
                    deepMtimeCache[cKey] = best to nowMs
                    return best
                }
                out.writeInt(1)
                out.writeString("")
                out.writeInt(filtered.size)
                for (f in filtered) {
                    val isD = f.isDirectory
                    out.writeString(f.path)
                    out.writeString(f.name)
                    out.writeInt(if (isD) 1 else 0)
                    out.writeLong(if (isD) 0L else f.length().coerceAtLeast(0L))
                    out.writeLong(if (isD) deepMtimeOf(f) else f.lastModified())
                    val fl = (if (f.canRead()) 1 else 0) or (if (f.canWrite()) 2 else 0)
                    out.writeInt(fl)
                }
                return true
            }
            DeepBridgeProto.TX_MKDIR -> {
                deepMtimeCache.clear()
                val rawParent = data.readString() ?: ""
                val rawName = data.readString() ?: ""
                out.writeNoException()
                val res = runCatching {
                    val parentCanon = normalizePath(rawParent)
                    if (!isDeepAllowed(parentCanon)) throw SecurityException("Ngoài vùng sâu được phép")
                    val clean = validateSingleName(rawName)
                    val target = File(parentCanon, clean)
                    if (target.exists()) throw IllegalStateException("Thư mục đã tồn tại")
                    if (!target.mkdirs()) throw IllegalStateException("Không tạo được thư mục $clean")
                    target.path
                }
                if (res.isSuccess) {
                    out.writeInt(1)
                    out.writeString(res.getOrThrow())
                } else {
                    out.writeInt(0)
                    out.writeString(res.exceptionOrNull()?.message ?: "Lỗi tạo thư mục")
                }
                return true
            }
            DeepBridgeProto.TX_RENAME -> {
                deepMtimeCache.clear()
                val rawPath = data.readString() ?: ""
                val rawNewName = data.readString() ?: ""
                out.writeNoException()
                val res = runCatching {
                    val canon = normalizePath(rawPath)
                    if (!isDeepAllowed(canon) || canon == DeepBridgeProto.DEEP_DATA || canon == DeepBridgeProto.DEEP_OBB) {
                        throw SecurityException("Không được đổi tên gốc vùng sâu")
                    }
                    val clean = validateSingleName(rawNewName)
                    val src = File(canon)
                    val parent = src.parentFile ?: throw IllegalStateException("Thiếu thư mục cha")
                    val dst = File(parent, clean)
                    if (dst.exists()) throw IllegalStateException("Tên đích đã tồn tại")
                    if (!src.renameTo(dst)) throw IllegalStateException("Hệ thống từ chối đổi tên")
                    dst.path
                }
                if (res.isSuccess) {
                    out.writeInt(1)
                    out.writeString(res.getOrThrow())
                } else {
                    out.writeInt(0)
                    out.writeString(res.exceptionOrNull()?.message ?: "Lỗi đổi tên")
                }
                return true
            }
            DeepBridgeProto.TX_DELETE -> {
                deepMtimeCache.clear()
                val rawPath = data.readString() ?: ""
                out.writeNoException()
                val res = runCatching {
                    val canon = normalizePath(rawPath)
                    if (!isDeepAllowed(canon) || canon == DeepBridgeProto.DEEP_DATA || canon == DeepBridgeProto.DEEP_OBB) {
                        throw SecurityException("Không được xóa thư mục gốc vùng sâu")
                    }
                    val target = File(canon)
                    if (!target.exists()) return@runCatching
                    if (!deleteRecursiveSafe(target)) throw IllegalStateException("Xóa không hoàn tất: ${target.name}")
                }
                if (res.isSuccess) {
                    out.writeInt(1)
                    out.writeString("OK")
                } else {
                    out.writeInt(0)
                    out.writeString(res.exceptionOrNull()?.message ?: "Lỗi xóa mục")
                }
                return true
            }
            DeepBridgeProto.TX_COPY_MOVE -> {
                deepMtimeCache.clear()
                val rawSrc = data.readString() ?: ""
                val rawDstDir = data.readString() ?: ""
                val isMove = data.readInt() == 1
                out.writeNoException()
                val res = runCatching {
                    val srcCanon = normalizePath(rawSrc)
                    val dstCanon = normalizePath(rawDstDir)
                    if (!isExtAllowed(srcCanon) || !isExtAllowed(dstCanon)) {
                        throw SecurityException("Chỉ cho phép chép/dời trong /storage/emulated/0")
                    }
                    if (!isDeepAllowed(srcCanon) && !isDeepAllowed(dstCanon)) {
                        throw SecurityException("Ít nhất một đầu phải thuộc vùng sâu")
                    }
                    val src = File(srcCanon)
                    val dstDir = File(dstCanon)
                    if (!src.exists()) throw IllegalStateException("Nguồn không tồn tại: ${src.name}")
                    if (!dstDir.exists() || !dstDir.isDirectory) throw IllegalStateException("Thư mục đích không tồn tại")
                    if (src.isDirectory && (dstCanon == srcCanon || dstCanon.startsWith("$srcCanon/"))) {
                        throw IllegalStateException("Không thể dán ${src.name} vào chính nó")
                    }
                    if (isMove && src.parentFile?.canonicalPath == dstCanon) {
                        return@runCatching src.path
                    }
                    val target = uniqueTarget(dstDir, src.name, src.isDirectory)
                    if (Files.isSymbolicLink(src.toPath())) {
                        if (isMove && src.renameTo(target)) {
                            return@runCatching target.path
                        }
                        throw IllegalStateException("Không hỗ trợ chép/dời liên kết mềm: ${src.name}")
                    }
                    if (isMove && src.renameTo(target)) {
                        return@runCatching target.path
                    }
                    try {
                        copyRecursive(src, target)
                    } catch (t: Throwable) {
                        runCatching { deleteRecursiveSafe(target) }
                        throw t
                    }
                    if (isMove && !deleteRecursiveSafe(src)) {
                        throw IllegalStateException("Đã chép nhưng không xóa được nguồn ${src.name}")
                    }
                    target.path
                }
                if (res.isSuccess) {
                    out.writeInt(1)
                    out.writeString(res.getOrThrow())
                } else {
                    out.writeInt(0)
                    out.writeString(res.exceptionOrNull()?.message ?: "Lỗi chép/dời vùng sâu")
                }
                return true
            }
            DeepBridgeProto.TX_READ_TEXT -> {
                val rawPath = data.readString() ?: ""
                val maxBytes = data.readInt().coerceIn(1024, 512 * 1024)
                out.writeNoException()
                val res = runCatching {
                    val canon = normalizePath(rawPath)
                    if (!isExtAllowed(canon)) throw SecurityException("Đường dẫn bị chặn")
                    val f = File(canon)
                    if (!f.exists() || !f.isFile) throw IllegalStateException("Không phải tệp thường")
                    val len = f.length()
                    val toRead = minOf(len, maxBytes.toLong()).toInt()
                    val buf = ByteArray(toRead)
                    var off = 0
                    FileInputStream(f).use { input ->
                        while (off < toRead) {
                            val n = input.read(buf, off, toRead - off)
                            if (n <= 0) break
                            off += n
                        }
                    }
                    val actual = if (off == toRead) buf else buf.copyOf(off)
                    actual to (len > maxBytes)
                }
                if (res.isSuccess) {
                    val (bytes, trunc) = res.getOrThrow()
                    out.writeInt(1)
                    out.writeString("")
                    out.writeByteArray(bytes)
                    out.writeInt(if (trunc) 1 else 0)
                } else {
                    out.writeInt(0)
                    out.writeString(res.exceptionOrNull()?.message ?: "Lỗi đọc tệp")
                }
                return true
            }
            DeepBridgeProto.TX_SHA256 -> {
                val rawPath = data.readString() ?: ""
                out.writeNoException()
                val res = runCatching {
                    val canon = normalizePath(rawPath)
                    if (!isExtAllowed(canon)) throw SecurityException("Đường dẫn bị chặn")
                    val f = File(canon)
                    if (!f.exists() || !f.isFile) throw IllegalStateException("Không phải tệp thường")
                    val md = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(128 * 1024)
                    FileInputStream(f).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            md.update(buf, 0, n)
                        }
                    }
                    md.digest().joinToString("") { "%02x".format(it) }
                }
                if (res.isSuccess) {
                    out.writeInt(1)
                    out.writeString(res.getOrThrow())
                } else {
                    out.writeInt(0)
                    out.writeString(res.exceptionOrNull()?.message ?: "Lỗi tính SHA-256")
                }
                return true
            }
            DeepBridgeProto.TX_OPEN_FD -> {
                val rawPath = data.readString() ?: ""
                val writeMode = data.readInt() == 1
                out.writeNoException()
                val res = runCatching {
                    val canon = normalizePath(rawPath)
                    if (!isExtAllowed(canon)) throw SecurityException("Đường dẫn bị chặn")
                    val f = File(canon)
                    if (writeMode) {
                        if (!isDeepAllowed(canon)) throw SecurityException("Chỉ cho mở ghi trong vùng sâu")
                        f.parentFile?.let { if (!it.exists()) it.mkdirs() }
                        ParcelFileDescriptor.open(
                            f,
                            ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
                        )
                    } else {
                        if (!f.exists() || !f.isFile) throw IllegalStateException("Không tìm thấy tệp")
                        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                }
                if (res.isSuccess) {
                    val pfd = res.getOrThrow()
                    out.writeInt(1)
                    out.writeString("")
                    pfd.writeToParcel(out, ParcelFileDescriptor.PARCELABLE_WRITE_RETURN_VALUE)
                } else {
                    out.writeInt(0)
                    out.writeString(res.exceptionOrNull()?.message ?: "Lỗi mở ống tệp")
                }
                return true
            }
            DeepBridgeProto.TX_SHUTDOWN -> {
                out.writeNoException()
                onShutdown()
                return true
            }
        }
        return false
    }
}
