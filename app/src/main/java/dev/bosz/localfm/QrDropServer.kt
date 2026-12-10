package dev.bosz.localfm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class LocalNetAddr(
    val iface: String,
    val ip: String,
    val label: String
)

data class ReceivedFileInfo(
    val name: String,
    val path: String,
    val size: Long,
    val receivedAtMs: Long
)

data class QrDropSnapshot(
    val running: Boolean,
    val port: Int,
    val token: String,
    val pin: String,
    val pinEnabled: Boolean,
    val stampNowEnabled: Boolean,
    val uploadEnabled: Boolean,
    val inboxPath: String,
    val addresses: List<LocalNetAddr>,
    val downloadCount: Int,
    val bytesServed: Long,
    val uploadCount: Int,
    val bytesReceived: Long,
    val recentReceived: List<ReceivedFileInfo>,
    val blockedIps: Int,
    val error: String? = null
)

private data class BytePatch(
    val offset: Long,
    val data: ByteArray
)

/**
 * Tram phat HTTP noi bo 2 chieu (Gui & Hung) Turbo thuan Java:
 * - Mo tran bang thong: SO_RCVBUF / SO_SNDBUF = 1 MB, TCP_NODELAY, IPTOS_THROUGHPUT,
 *   khoi doc/ghi 512 KB bom thang ra ong mang, HTTP/1.1 Keep-Alive toi da 120 luot/ong.
 * - Be luong song song toi da 24 luong (hung 2/4/6 lan upload + thumb dong thoi khong nghen).
 * - Video MP4/MOV/M4V o che do "Ngay gui = Hom nay": va ngay truc tiep tren duong bay (Stream-Patch)
 *   dung toa do atom mvhd/tkhd/mdhd/©day -> 0 giay cho chep dem, 0 MB ton o dia, ho tro Range 206 & ZIP.
 * - Chieu Hung: POST /upload/<token>?name=... ghi luong thang 512 KB vao tep tam .part (0 an RAM),
 *   khoa cung sandbox canonicalPath, loc ten tep, tu danh so chong ghi de, goi MediaScanner.
 * - Khoa IP noi bo + Khoa PIN 4 so (sai 5 lan khoa IP) + chong Path Traversal.
 */
class QrDropServer(
    private val context: Context,
    entries: List<WhitelistItem>,
    private val excludedKeys: Set<String> = emptySet(),
    private val inboxDir: File,
    initialPinEnabled: Boolean = true,
    initialStampNowEnabled: Boolean = true,
    initialUploadEnabled: Boolean = true,
    private val onStatsChanged: () -> Unit = {}
) {
    private val items: List<WhitelistItem> = entries.toList()
    private val rng = SecureRandom()
    val token: String = randomAlphaNum(8)
    val pin: String = String.format(Locale.US, "%04d", rng.nextInt(10000))
    private val authCookieValue: String = randomAlphaNum(24)

    private val running = AtomicBoolean(false)
    private val pinEnabled = AtomicBoolean(initialPinEnabled)
    private val stampNowEnabled = AtomicBoolean(initialStampNowEnabled)
    private val uploadEnabled = AtomicBoolean(initialUploadEnabled)
    private val downloadCount = AtomicInteger(0)
    private val bytesServed = AtomicLong(0L)
    private val uploadCount = AtomicInteger(0)
    private val bytesReceived = AtomicLong(0L)
    private val recentReceived = ConcurrentLinkedDeque<ReceivedFileInfo>()
    private val uploadNameLock = Any()
    private val lastUiNotifyMs = AtomicLong(0L)

    private val failedPinByIp = ConcurrentHashMap<String, Int>()
    private val blockedIps = ConcurrentHashMap.newKeySet<String>()

    private val stampDir = File(context.cacheDir, "qrdrop_stamp_$token")
    private val stampedFiles = ConcurrentHashMap<Int, File>()
    private val stampLocks = ConcurrentHashMap<Int, Any>()
    private val videoPatchCache = ConcurrentHashMap<Int, List<BytePatch>>()

    private val thumbCache = object : LruCache<Int, ByteArray>(12 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: ByteArray): Int = value.size.coerceAtLeast(1)
    }

    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null
    @Volatile
    private var pool: ExecutorService? = null
    @Volatile
    private var boundPort: Int = 0
    @Volatile
    private var lastError: String? = null

    private fun notifyStatsThrottled(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val prev = lastUiNotifyMs.get()
        if (force || now - prev >= 500L) {
            if (force || lastUiNotifyMs.compareAndSet(prev, now)) {
                if (force) lastUiNotifyMs.set(now)
                onStatsChanged()
            }
        }
    }

    fun setPinEnabled(enabled: Boolean) {
        pinEnabled.set(enabled)
        notifyStatsThrottled(force = true)
    }

    fun setStampNowEnabled(enabled: Boolean) {
        val changed = stampNowEnabled.getAndSet(enabled) != enabled
        if (changed && !enabled) {
            clearStampCache()
        }
        notifyStatsThrottled(force = true)
    }

    fun setUploadEnabled(enabled: Boolean) {
        uploadEnabled.set(enabled)
        notifyStatsThrottled(force = true)
    }

    fun start(): Result<QrDropSnapshot> = runCatching {
        if (running.get()) return@runCatching snapshot()
        cleanupOrphanStampDirs(context.cacheDir)
        val ss = openPreferredSocket()
        serverSocket = ss
        boundPort = ss.localPort
        lastError = null
        running.set(true)

        val workerSeq = AtomicInteger(1)
        val tf = ThreadFactory { r ->
            Thread(r, "LocalFmQrWorker-${workerSeq.getAndIncrement()}").apply {
                isDaemon = true
                priority = (Thread.NORM_PRIORITY + 1).coerceAtMost(Thread.MAX_PRIORITY)
            }
        }
        val exec = ThreadPoolExecutor(
            4,
            24,
            30L,
            TimeUnit.SECONDS,
            SynchronousQueue(),
            tf,
            ThreadPoolExecutor.CallerRunsPolicy()
        )
        pool = exec

        val t = Thread({
            while (running.get()) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                exec.execute { handleClient(client) }
            }
        }, "LocalFmQrDropAccept")
        t.isDaemon = true
        t.priority = (Thread.NORM_PRIORITY + 1).coerceAtMost(Thread.MAX_PRIORITY)
        acceptThread = t
        t.start()
        notifyStatsThrottled(force = true)
        snapshot()
    }.onFailure { err ->
        lastError = err.message ?: "Không mở được cổng mạng nội bộ"
        stop()
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        try { pool?.shutdownNow() } catch (_: Throwable) {}
        pool = null
        acceptThread = null
        thumbCache.evictAll()
        clearStampCache()
        notifyStatsThrottled(force = true)
    }

    private fun clearStampCache() {
        stampedFiles.clear()
        stampLocks.clear()
        videoPatchCache.clear()
        runCatching { stampDir.deleteRecursively() }
    }

    fun snapshot(): QrDropSnapshot = QrDropSnapshot(
        running = running.get(),
        port = boundPort,
        token = token,
        pin = pin,
        pinEnabled = pinEnabled.get(),
        stampNowEnabled = stampNowEnabled.get(),
        uploadEnabled = uploadEnabled.get(),
        inboxPath = inboxDir.path,
        addresses = discoverLocalAddresses(),
        downloadCount = downloadCount.get(),
        bytesServed = bytesServed.get(),
        uploadCount = uploadCount.get(),
        bytesReceived = bytesReceived.get(),
        recentReceived = recentReceived.toList(),
        blockedIps = blockedIps.size,
        error = lastError
    )

    fun urlFor(ip: String): String = "http://$ip:$boundPort/s/$token"

    private fun openPreferredSocket(): ServerSocket {
        val preferredPorts = intArrayOf(8899, 8989, 9898, 0)
        var lastEx: Exception? = null
        for (p in preferredPorts) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                // Dat SO_RCVBUF truoc bind() de kernel thuong luong TCP Window Scaling lon ngay tu SYN
                runCatching { ss.receiveBufferSize = SOCKET_BUF_BYTES }
                ss.bind(java.net.InetSocketAddress("0.0.0.0", p), 64)
                return ss
            } catch (e: Exception) {
                lastEx = e
            }
        }
        throw lastEx ?: IllegalStateException("Không mở được cổng TCP")
    }

    private fun handleClient(socket: Socket) {
        try {
            runCatching {
                socket.tcpNoDelay = true
                socket.sendBufferSize = SOCKET_BUF_BYTES
                socket.receiveBufferSize = SOCKET_BUF_BYTES
                socket.trafficClass = 0x08 // IPTOS_THROUGHPUT
            }

            val remoteAddr = socket.inetAddress
            val remoteIp = remoteAddr?.hostAddress ?: "unknown"
            val rawOut = socket.getOutputStream()

            if (!isAllowedLocalAddress(remoteAddr)) {
                writeSimpleResponse(rawOut, 403, "Forbidden", "text/plain; charset=utf-8", "Chỉ cho phép kết nối từ mạng nội bộ (LAN/Hotspot).", keepAlive = false)
                return
            }
            if (remoteIp in blockedIps) {
                writeSimpleResponse(rawOut, 429, "Too Many Requests", "text/plain; charset=utf-8", "Thiết bị đã bị khóa do nhập sai mã PIN quá 5 lần.", keepAlive = false)
                return
            }

            val input = BufferedInputStream(socket.getInputStream(), IO_BUF_BYTES)
            var handledCount = 0

            // Vong lap HTTP/1.1 Keep-Alive: giu ong TCP nong de tranh TCP Slow Start giua cac tep
            while (running.get() && handledCount < MAX_KEEP_ALIVE_REQS) {
                if (remoteIp in blockedIps) break
                socket.soTimeout = if (handledCount == 0) 20_000 else KEEP_ALIVE_IDLE_MS
                val requestLine = try {
                    readAsciiLine(input, 4096)
                } catch (_: SocketTimeoutException) {
                    null
                } ?: break
                if (requestLine.isBlank()) continue
                handledCount++

                val parts = requestLine.trim().split(' ')
                if (parts.size < 2) {
                    writeSimpleResponse(rawOut, 400, "Bad Request", "text/plain; charset=utf-8", "Bad Request", keepAlive = false)
                    break
                }
                val method = parts[0].uppercase(Locale.ROOT)
                val rawTarget = parts[1]
                val protocol = parts.getOrNull(2)?.uppercase(Locale.ROOT) ?: "HTTP/1.0"

                val headers = HashMap<String, String>()
                var hCount = 0
                while (hCount < 64) {
                    val line = readAsciiLine(input, 4096) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val v = line.substring(colon + 1).trim()
                        headers[k] = v
                    }
                    hCount++
                }

                val wantKeepAlive = (protocol == "HTTP/1.1") &&
                    (headers["connection"]?.lowercase(Locale.ROOT)?.contains("close") != true) &&
                    (handledCount < MAX_KEEP_ALIVE_REQS)

                val pathOnly = rawTarget.substringBefore('?')
                val queryPart = rawTarget.substringAfter('?', "")

                val lowerPath = pathOnly.lowercase(Locale.ROOT)
                if (".." in lowerPath || "%2e" in lowerPath || "\\" in lowerPath || "%5c" in lowerPath) {
                    writeSimpleResponse(rawOut, 403, "Forbidden", "text/plain; charset=utf-8", "Đường dẫn không hợp lệ.", keepAlive = false)
                    break
                }

                val authed = !pinEnabled.get() || hasValidAuthCookie(headers["cookie"])

                // Xac thuc PIN
                if (method == "POST" && pathOnly == "/auth/$token") {
                    val contentLen = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 1024)
                    val bodyBytes = ByteArray(contentLen)
                    var read = 0
                    while (read < contentLen) {
                        val n = input.read(bodyBytes, read, contentLen - read)
                        if (n <= 0) break
                        read += n
                    }
                    val fullyRead = (read == contentLen)
                    val form = String(bodyBytes, 0, read, Charsets.UTF_8)
                    val submittedPin = extractFormField(form, "pin").trim()
                    if (constantTimeEquals(submittedPin, pin)) {
                        failedPinByIp.remove(remoteIp)
                        val ka = wantKeepAlive && fullyRead
                        val resp = buildString {
                            append("HTTP/1.1 303 See Other\r\n")
                            append("Location: /s/$token\r\n")
                            append("Set-Cookie: lfm_pin=$authCookieValue; Path=/; HttpOnly; SameSite=Lax\r\n")
                            append("Content-Length: 0\r\n")
                            append(connectionHeader(ka))
                            append("\r\n")
                        }
                        rawOut.write(resp.toByteArray(Charsets.US_ASCII))
                        rawOut.flush()
                        if (!ka) break
                    } else {
                        val fails = failedPinByIp.merge(remoteIp, 1) { a, b -> a + b } ?: 1
                        if (fails >= 5) {
                            blockedIps.add(remoteIp)
                            notifyStatsThrottled(force = true)
                            writeSimpleResponse(rawOut, 429, "Too Many Requests", "text/plain; charset=utf-8", "Sai mã PIN quá 5 lần — đã khóa địa chỉ này trong phiên.", keepAlive = false)
                            break
                        } else {
                            val remain = 5 - fails
                            val ka = wantKeepAlive && fullyRead
                            writeSimpleResponse(rawOut, 401, "Unauthorized", "text/html; charset=utf-8", renderPinPage("Sai mã PIN (còn $remain lần thử)."), keepAlive = ka)
                            if (!ka) break
                        }
                    }
                    continue
                }

                // Chieu Hung nguoc: POST /upload/<token>?name=<ten>
                if (method == "POST" && pathOnly == "/upload/$token") {
                    if (!authed) {
                        writeJsonResponse(rawOut, 403, "Forbidden", """{"ok":false,"error":"Cần nhập đúng mã PIN trước khi gửi tệp."}""", keepAlive = false)
                        break
                    }
                    if (!uploadEnabled.get()) {
                        writeJsonResponse(rawOut, 403, "Forbidden", """{"ok":false,"error":"Máy nhận đang tạm tắt chiều Hứng tệp."}""", keepAlive = false)
                        break
                    }
                    val keepGoing = handleUpload(socket, input, rawOut, headers, queryPart, wantKeepAlive)
                    if (!keepGoing) break
                    continue
                }

                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(rawOut, 405, "Method Not Allowed", "text/plain; charset=utf-8", "Method Not Allowed", keepAlive = false)
                    break
                }

                if (pathOnly == "/s/$token" || pathOnly == "/s/$token/") {
                    if (!authed) {
                        writeSimpleResponse(rawOut, 200, "OK", "text/html; charset=utf-8", renderPinPage(null), headOnly = (method == "HEAD"), keepAlive = wantKeepAlive)
                    } else {
                        writeSimpleResponse(rawOut, 200, "OK", "text/html; charset=utf-8", renderIndexPage(), headOnly = (method == "HEAD"), keepAlive = wantKeepAlive)
                    }
                    if (!wantKeepAlive) break
                    continue
                }

                if (!authed) {
                    writeSimpleResponse(rawOut, 403, "Forbidden", "text/plain; charset=utf-8", "Cần nhập đúng mã PIN tại trang chính trước khi tải.", keepAlive = false)
                    break
                }

                // Anh thu nho tai nhanh (giu Keep-Alive de bung 100 anh tuc thi)
                val thumbPrefix = "/thumb/$token/"
                if (pathOnly.startsWith(thumbPrefix)) {
                    val id = pathOnly.removePrefix(thumbPrefix).toIntOrNull()
                    val entry = if (id != null && id in items.indices) items[id] else null
                    if (entry == null || entry.isDir || mediaKindOfName(entry.name) != MediaKind.IMAGE) {
                        writeSimpleResponse(rawOut, 404, "Not Found", "text/plain; charset=utf-8", "No thumb", keepAlive = wantKeepAlive)
                    } else {
                        val ka = serveImageThumb(rawOut, id!!, entry, headOnly = (method == "HEAD"), wantKeepAlive = wantKeepAlive)
                        if (!ka) break
                    }
                    if (!wantKeepAlive) break
                    continue
                }

                // Xem truc tiep ban goc 100% (inline + dung MIME + Range 206 + video stream-patch)
                val viewPrefix = "/view/$token/"
                if (pathOnly.startsWith(viewPrefix)) {
                    val id = pathOnly.removePrefix(viewPrefix).toIntOrNull()
                    val entry = if (id != null && id in items.indices) items[id] else null
                    if (entry == null || entry.isDir) {
                        writeSimpleResponse(rawOut, 404, "Not Found", "text/plain; charset=utf-8", "Không tìm thấy tệp.", keepAlive = wantKeepAlive)
                        if (!wantKeepAlive) break
                    } else {
                        socket.soTimeout = 60_000
                        val ka = serveSingleFile(rawOut, id!!, entry, headers["range"], headOnly = (method == "HEAD"), inline = true, wantKeepAlive = wantKeepAlive)
                        if (!ka) break
                    }
                    continue
                }

                // Tai tron bo Ro trang thanh .zip khong nen (luong khong co Content-Length -> dong ong sau khi xong)
                if (pathOnly == "/zip/$token/all") {
                    if (items.isEmpty()) {
                        writeSimpleResponse(rawOut, 404, "Not Found", "text/plain; charset=utf-8", "Rổ trắng đang trống.", keepAlive = wantKeepAlive)
                        if (!wantKeepAlive) break
                        continue
                    }
                    socket.soTimeout = 60_000
                    if (method == "HEAD") {
                        writeZipHeaders(rawOut, "localfm-whitelist.zip")
                        rawOut.flush()
                    } else {
                        serveZipAll(rawOut)
                    }
                    break
                }

                // Tai 1 thu muc trong Ro trang thanh .zip khong nen
                val zipPrefix = "/zip/$token/"
                if (pathOnly.startsWith(zipPrefix)) {
                    val id = pathOnly.removePrefix(zipPrefix).toIntOrNull()
                    val entry = if (id != null && id in items.indices) items[id] else null
                    if (entry == null) {
                        writeSimpleResponse(rawOut, 404, "Not Found", "text/plain; charset=utf-8", "Không tìm thấy mục.", keepAlive = wantKeepAlive)
                        if (!wantKeepAlive) break
                        continue
                    }
                    socket.soTimeout = 60_000
                    val zipName = "${sanitizeFilename(entry.name)}.zip"
                    if (method == "HEAD") {
                        writeZipHeaders(rawOut, zipName)
                        rawOut.flush()
                    } else {
                        serveZipSingle(rawOut, entry, zipName)
                    }
                    break
                }

                // Tai 1 tep goc (attachment + dung MIME + Range 206 + video stream-patch)
                val dlPrefix = "/dl/$token/"
                if (pathOnly.startsWith(dlPrefix)) {
                    val id = pathOnly.removePrefix(dlPrefix).toIntOrNull()
                    val entry = if (id != null && id in items.indices) items[id] else null
                    if (entry == null || entry.isDir) {
                        writeSimpleResponse(rawOut, 404, "Not Found", "text/plain; charset=utf-8", "Không tìm thấy tệp.", keepAlive = wantKeepAlive)
                        if (!wantKeepAlive) break
                    } else {
                        socket.soTimeout = 60_000
                        val ka = serveSingleFile(rawOut, id!!, entry, headers["range"], headOnly = (method == "HEAD"), inline = false, wantKeepAlive = wantKeepAlive)
                        if (!ka) break
                    }
                    continue
                }

                writeSimpleResponse(rawOut, 404, "Not Found", "text/plain; charset=utf-8", "Không tìm thấy đường dẫn.", keepAlive = wantKeepAlive)
                if (!wantKeepAlive) break
            }
        } catch (_: Throwable) {
            // Ket noi bi huy giua chung hoac dong cong
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    /**
     * Nhan luong tep tho ghi thang khoi 512 KB ra tep tam .part (0 an RAM),
     * giu ong Keep-Alive sau khi da doc tron ven Content-Length.
     */
    private fun handleUpload(
        socket: Socket,
        input: InputStream,
        out: OutputStream,
        headers: Map<String, String>,
        queryPart: String,
        wantKeepAlive: Boolean
    ): Boolean {
        val contentLen = headers["content-length"]?.toLongOrNull()
        if (contentLen == null || contentLen < 0L) {
            writeJsonResponse(out, 411, "Length Required", """{"ok":false,"error":"Thiếu độ dài tệp (Content-Length)."}""", keepAlive = false)
            return false
        }

        if (!inboxDir.exists() && !inboxDir.mkdirs()) {
            writeJsonResponse(out, 500, "Internal Server Error", """{"ok":false,"error":"Không tạo được thư mục nhận trên máy."}""", keepAlive = false)
            return false
        }
        val canonicalInbox = runCatching { inboxDir.canonicalFile }.getOrNull()
        if (canonicalInbox == null || !canonicalInbox.isDirectory || !canonicalInbox.canWrite()) {
            writeJsonResponse(out, 500, "Internal Server Error", """{"ok":false,"error":"Không ghi được vào thư mục nhận."}""", keepAlive = false)
            return false
        }
        if (contentLen > 0L && canonicalInbox.usableSpace < contentLen + 16L * 1024L * 1024L) {
            writeJsonResponse(out, 507, "Insufficient Storage", """{"ok":false,"error":"Bộ nhớ trống trên máy nhận không đủ."}""", keepAlive = false)
            return false
        }

        val rawNameFromQuery = extractFormField(queryPart, "name")
        val rawNameFromHeader = headers["x-file-name"]?.let {
            runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
        }.orEmpty()
        val rawName = rawNameFromQuery.ifBlank { rawNameFromHeader }.ifBlank {
            "nhan_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.bin"
        }
        val safeName = sanitizeUploadFilename(rawName)

        if (headers["expect"]?.lowercase(Locale.ROOT)?.contains("100-continue") == true) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
        }

        socket.soTimeout = 60_000
        val tmpFile = File(canonicalInbox, ".lfm_up_${System.nanoTime()}_${rng.nextInt(100000)}.part")
        var completed = false
        try {
            FileOutputStream(tmpFile).use { fos ->
                val buf = ByteArray(IO_BUF_BYTES)
                var remaining = contentLen
                while (remaining > 0L && running.get()) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                    bytesReceived.addAndGet(n.toLong())
                    remaining -= n.toLong()
                    notifyStatsThrottled(force = false)
                }
                fos.flush()
                completed = (remaining == 0L)
            }

            if (!completed) {
                runCatching { tmpFile.delete() }
                writeJsonResponse(out, 400, "Bad Request", """{"ok":false,"error":"Đứt kết nối trước khi nhận đủ tệp (đã hủy tệp tạm)."}""", keepAlive = false)
                return false
            }

            val finalFile: File = synchronized(uploadNameLock) {
                val target = allocateUniqueDestFile(canonicalInbox, safeName)
                val targetCanon = target.canonicalFile
                if (targetCanon.parentFile != canonicalInbox) {
                    throw SecurityException("Chặn ghi ra ngoài thư mục nhận")
                }
                if (!tmpFile.renameTo(targetCanon)) {
                    tmpFile.copyTo(targetCanon, overwrite = false)
                    tmpFile.delete()
                }
                targetCanon
            }

            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(finalFile.absolutePath),
                    arrayOf(mimeTypeFor(finalFile.name)),
                    null
                )
            }

            uploadCount.incrementAndGet()
            recentReceived.addFirst(
                ReceivedFileInfo(
                    name = finalFile.name,
                    path = finalFile.absolutePath,
                    size = finalFile.length(),
                    receivedAtMs = System.currentTimeMillis()
                )
            )
            while (recentReceived.size > 20) {
                recentReceived.pollLast()
            }
            notifyStatsThrottled(force = true)

            val escapedName = escapeJson(finalFile.name)
            writeJsonResponse(out, 200, "OK", """{"ok":true,"savedName":"$escapedName","size":${finalFile.length()}}""", keepAlive = wantKeepAlive)
            return wantKeepAlive
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            val msg = escapeJson(t.message ?: "Lỗi ghi tệp trên máy nhận")
            writeJsonResponse(out, 500, "Internal Server Error", """{"ok":false,"error":"$msg"}""", keepAlive = false)
            return false
        }
    }

    private fun allocateUniqueDestFile(dir: File, safeName: String): File {
        val first = File(dir, safeName)
        if (!first.exists()) return first
        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var i = 1
        while (true) {
            val cand = File(dir, "$stem ($i)$ext")
            if (!cand.exists()) return cand
            i++
        }
    }

    /**
     * Lay danh sach toa do va ngay gio tren duong bay cho video MP4/MOV/M4V (0 chep dem, 0 ton o dia).
     */
    private fun getOrBuildVideoPatches(id: Int, entry: WhitelistItem): List<BytePatch> {
        if (!stampNowEnabled.get() || entry.isDir || !isIsoVideoName(entry.name)) return emptyList()
        videoPatchCache[id]?.let { return it }
        val lock = stampLocks.computeIfAbsent(id) { Any() }
        synchronized(lock) {
            videoPatchCache[id]?.let { return it }
            val nowMs = System.currentTimeMillis()
            val patches = when (entry) {
                is WhitelistItem.Local -> collectIsoDatePatchesFromFile(File(entry.path), nowMs)
                is WhitelistItem.Saf -> runCatching {
                    context.contentResolver.openFileDescriptor(entry.item.uri, "r")?.use { fd ->
                        FileInputStream(fd.fileDescriptor).use { fis ->
                            collectIsoDatePatchesFromChannel(fis.channel, nowMs)
                        }
                    } ?: emptyList()
                }.getOrDefault(emptyList())
                is WhitelistItem.Deep -> runCatching {
                    DeepBridgeClient.openFd(entry.path, writeMode = false).getOrNull()?.use { fd ->
                        FileInputStream(fd.fileDescriptor).use { fis ->
                            collectIsoDatePatchesFromChannel(fis.channel, nowMs)
                        }
                    } ?: emptyList()
                }.getOrDefault(emptyList())
            }
            videoPatchCache[id] = patches
            return patches
        }
    }

    /**
     * Chi tao ban dem EXIF cho anh (.jpg/.png/.webp, dung luong nho vai MB).
     * Video dung Stream-Patch truc tiep nen KHONG bao gio chep dem!
     */
    private fun getOrBuildStampedImageFile(id: Int, entry: WhitelistItem): File? {
        if (!stampNowEnabled.get() || entry.isDir || !isExifImageName(entry.name)) return null
        stampedFiles[id]?.takeIf { it.exists() && it.isFile }?.let { return it }

        val lock = stampLocks.computeIfAbsent(id) { Any() }
        synchronized(lock) {
            stampedFiles[id]?.takeIf { it.exists() && it.isFile }?.let { return it }
            val ext = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val created = runCatching {
                if (!stampDir.exists()) stampDir.mkdirs()
                val dst = File(stampDir, "item_${id}.${ext.ifEmpty { "bin" }}")
                val tmp = File(stampDir, "item_${id}.tmp")
                val copied = copyWhitelistEntryToFile(entry, tmp)
                if (!copied) {
                    tmp.delete()
                    return@runCatching null
                }
                val nowMs = System.currentTimeMillis()
                stampExifDateInPlace(tmp, nowMs)
                tmp.setLastModified(nowMs)
                if (dst.exists()) dst.delete()
                if (!tmp.renameTo(dst)) {
                    tmp.copyTo(dst, overwrite = true)
                    tmp.delete()
                }
                dst.setLastModified(nowMs)
                dst
            }.getOrNull()
            if (created != null) {
                stampedFiles[id] = created
            }
            return created
        }
    }

    private fun copyWhitelistEntryToFile(entry: WhitelistItem, dst: File): Boolean = runCatching {
        when (entry) {
            is WhitelistItem.Local -> {
                val src = File(entry.path)
                if (!src.exists() || !src.isFile || !src.canRead()) return false
                FileInputStream(src).use { ins -> copyStreamToFile(ins, dst) }
                true
            }
            is WhitelistItem.Saf -> {
                val ins = context.contentResolver.openInputStream(entry.item.uri) ?: return false
                ins.use { copyStreamToFile(it, dst) }
                true
            }
            is WhitelistItem.Deep -> {
                val pfd = DeepBridgeClient.openFd(entry.path, writeMode = false).getOrNull() ?: return false
                pfd.use { fd ->
                    FileInputStream(fd.fileDescriptor).use { ins -> copyStreamToFile(ins, dst) }
                }
                true
            }
        }
    }.getOrDefault(false)

    private fun copyStreamToFile(ins: InputStream, dst: File) {
        FileOutputStream(dst).use { fos ->
            val buf = ByteArray(IO_BUF_BYTES)
            while (running.get()) {
                val n = ins.read(buf)
                if (n <= 0) break
                fos.write(buf, 0, n)
            }
            fos.flush()
        }
    }

    private fun serveImageThumb(
        out: OutputStream,
        id: Int,
        entry: WhitelistItem,
        headOnly: Boolean,
        wantKeepAlive: Boolean
    ): Boolean {
        val jpeg = thumbCache.get(id) ?: buildImageThumbJpeg(entry)?.also {
            thumbCache.put(id, it)
        }
        if (jpeg == null) {
            return serveSingleFile(out, id, entry, null, headOnly = headOnly, inline = true, wantKeepAlive = wantKeepAlive)
        }
        val hdr = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: image/jpeg\r\n")
            append("Content-Length: ${jpeg.size}\r\n")
            append("Cache-Control: private, max-age=300\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append(connectionHeader(wantKeepAlive))
            append("\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        if (!headOnly) out.write(jpeg)
        out.flush()
        return wantKeepAlive
    }

    private fun buildImageThumbJpeg(entry: WhitelistItem, maxDim: Int = 360): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        var rotation = 0

        when (entry) {
            is WhitelistItem.Local -> {
                BitmapFactory.decodeFile(entry.path, bounds)
                rotation = readExifRotationPath(entry.path)
            }
            is WhitelistItem.Saf -> {
                context.contentResolver.openInputStream(entry.item.uri)?.use { ins ->
                    BitmapFactory.decodeStream(ins, null, bounds)
                }
                context.contentResolver.openInputStream(entry.item.uri)?.use { ins ->
                    rotation = readExifRotationStream(ins)
                }
            }
            is WhitelistItem.Deep -> {
                DeepBridgeClient.openFd(entry.path, writeMode = false).getOrNull()?.use { fd ->
                    BitmapFactory.decodeFileDescriptor(fd.fileDescriptor, null, bounds)
                }
                DeepBridgeClient.openFd(entry.path, writeMode = false).getOrNull()?.use { fd ->
                    rotation = readExifRotationStream(FileInputStream(fd.fileDescriptor))
                }
            }
        }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxDim) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val rawBmp: Bitmap? = when (entry) {
            is WhitelistItem.Local -> BitmapFactory.decodeFile(entry.path, decodeOpts)
            is WhitelistItem.Saf -> context.contentResolver.openInputStream(entry.item.uri)?.use { ins ->
                BitmapFactory.decodeStream(ins, null, decodeOpts)
            }
            is WhitelistItem.Deep -> DeepBridgeClient.openFd(entry.path, writeMode = false).getOrNull()?.use { fd ->
                BitmapFactory.decodeFileDescriptor(fd.fileDescriptor, null, decodeOpts)
            }
        }
        val bmp = rawBmp ?: return null
        val finalBmp = if (rotation != 0) {
            val mat = Matrix().apply { postRotate(rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mat, true)
            if (rotated !== bmp) bmp.recycle()
            rotated
        } else {
            bmp
        }
        val baos = ByteArrayOutputStream(24 * 1024)
        finalBmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        finalBmp.recycle()
        baos.toByteArray()
    }.getOrNull()

    private fun readExifRotationPath(path: String): Int = runCatching {
        exifOrientationToDeg(ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
    }.getOrDefault(0)

    private fun readExifRotationStream(ins: InputStream): Int = runCatching {
        exifOrientationToDeg(ExifInterface(ins).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
    }.getOrDefault(0)

    private fun exifOrientationToDeg(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    private fun serveSingleFile(
        out: OutputStream,
        id: Int,
        entry: WhitelistItem,
        rangeHeader: String?,
        headOnly: Boolean,
        inline: Boolean,
        wantKeepAlive: Boolean
    ): Boolean {
        val mime = mimeTypeFor(entry.name)
        val lastModMs = if (stampNowEnabled.get()) System.currentTimeMillis() else entry.lastModified.takeIf { it > 0L }

        // Anh EXIF -> phat ban dem (vai MB, xu ly trong vai ms)
        val stampedImg = getOrBuildStampedImageFile(id, entry)
        if (stampedImg != null && stampedImg.exists() && stampedImg.isFile && stampedImg.canRead()) {
            return serveLocalDiskFile(out, stampedImg, entry.name, mime, rangeHeader, headOnly, inline, lastModMs, emptyList(), wantKeepAlive)
        }

        // Video MP4/MOV/M4V -> Stream-Patch truc tiep (0 giay cho, 0 MB dem)
        val videoPatches = getOrBuildVideoPatches(id, entry)

        when (entry) {
            is WhitelistItem.Local -> {
                val file = File(entry.path)
                if (!file.exists() || !file.isFile || !file.canRead()) {
                    writeSimpleResponse(out, 404, "Not Found", "text/plain; charset=utf-8", "Tệp gốc không còn tồn tại hoặc không đọc được.", keepAlive = wantKeepAlive)
                    return wantKeepAlive
                }
                return serveLocalDiskFile(out, file, entry.name, mime, rangeHeader, headOnly, inline, lastModMs, videoPatches, wantKeepAlive)
            }

            is WhitelistItem.Saf -> {
                val pfd = try {
                    context.contentResolver.openFileDescriptor(entry.item.uri, "r")
                } catch (_: Throwable) { null }
                if (pfd == null) {
                    writeSimpleResponse(out, 404, "Not Found", "text/plain; charset=utf-8", "Không mở được tệp Termux SAF.", keepAlive = wantKeepAlive)
                    return wantKeepAlive
                }
                pfd.use { fd ->
                    val realSize = fd.statSize.takeIf { it >= 0L } ?: entry.size.coerceAtLeast(0L)
                    val (start, end, isPartial) = parseRange(rangeHeader, realSize) ?: run {
                        writeSimpleResponse(out, 416, "Range Not Satisfiable", "text/plain; charset=utf-8", "Range Not Satisfiable", keepAlive = wantKeepAlive)
                        return wantKeepAlive
                    }
                    val len = if (realSize == 0L) 0L else (end - start + 1L)
                    writeFileHeaders(out, entry.name, mime, realSize, start, end, isPartial, inline, lastModMs, wantKeepAlive)
                    if (headOnly || len <= 0L) {
                        out.flush()
                        return wantKeepAlive
                    }
                    var sentAll = false
                    FileInputStream(fd.fileDescriptor).use { fis ->
                        if (start > 0L) {
                            try {
                                fis.channel.position(start)
                            } catch (_: Throwable) {
                                skipFully(fis, start)
                            }
                        }
                        sentAll = streamFixed(fis, out, len, start, videoPatches)
                    }
                    if (!inline || start == 0L) {
                        downloadCount.incrementAndGet()
                    }
                    notifyStatsThrottled(force = true)
                    return wantKeepAlive && sentAll
                }
            }

            is WhitelistItem.Deep -> {
                val pfd = DeepBridgeClient.openFd(entry.path, writeMode = false).getOrNull()
                if (pfd == null) {
                    writeSimpleResponse(out, 503, "Service Unavailable", "text/plain; charset=utf-8", "Trạm phụ trợ Vùng sâu chưa kết nối hoặc không mở được tệp.", keepAlive = wantKeepAlive)
                    return wantKeepAlive
                }
                pfd.use { fd ->
                    val realSize = fd.statSize.takeIf { it >= 0L } ?: entry.size.coerceAtLeast(0L)
                    val (start, end, isPartial) = parseRange(rangeHeader, realSize) ?: run {
                        writeSimpleResponse(out, 416, "Range Not Satisfiable", "text/plain; charset=utf-8", "Range Not Satisfiable", keepAlive = wantKeepAlive)
                        return wantKeepAlive
                    }
                    val len = if (realSize == 0L) 0L else (end - start + 1L)
                    writeFileHeaders(out, entry.name, mime, realSize, start, end, isPartial, inline, lastModMs, wantKeepAlive)
                    if (headOnly || len <= 0L) {
                        out.flush()
                        return wantKeepAlive
                    }
                    var sentAll = false
                    FileInputStream(fd.fileDescriptor).use { fis ->
                        if (start > 0L) {
                            try {
                                fis.channel.position(start)
                            } catch (_: Throwable) {
                                skipFully(fis, start)
                            }
                        }
                        sentAll = streamFixed(fis, out, len, start, videoPatches)
                    }
                    if (!inline || start == 0L) {
                        downloadCount.incrementAndGet()
                    }
                    notifyStatsThrottled(force = true)
                    return wantKeepAlive && sentAll
                }
            }
        }
    }

    private fun serveLocalDiskFile(
        out: OutputStream,
        file: File,
        displayName: String,
        mime: String,
        rangeHeader: String?,
        headOnly: Boolean,
        inline: Boolean,
        lastModMs: Long?,
        patches: List<BytePatch>,
        wantKeepAlive: Boolean
    ): Boolean {
        val total = file.length()
        val (start, end, isPartial) = parseRange(rangeHeader, total) ?: run {
            writeSimpleResponse(out, 416, "Range Not Satisfiable", "text/plain; charset=utf-8", "Range Not Satisfiable", keepAlive = wantKeepAlive)
            return wantKeepAlive
        }
        val len = if (total == 0L) 0L else (end - start + 1L)
        writeFileHeaders(out, displayName, mime, total, start, end, isPartial, inline, lastModMs, wantKeepAlive)
        if (headOnly || len <= 0L) {
            out.flush()
            return wantKeepAlive
        }
        var sentAll = false
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(IO_BUF_BYTES)
            var left = len
            var fileOffset = start
            while (left > 0L && running.get()) {
                val toRead = minOf(buf.size.toLong(), left).toInt()
                val n = raf.read(buf, 0, toRead)
                if (n <= 0) break
                if (patches.isNotEmpty()) {
                    applyPatches(buf, n, fileOffset, patches)
                }
                out.write(buf, 0, n)
                bytesServed.addAndGet(n.toLong())
                fileOffset += n.toLong()
                left -= n.toLong()
                notifyStatsThrottled(force = false)
            }
            out.flush()
            sentAll = (left == 0L)
        }
        if (!inline || start == 0L) {
            downloadCount.incrementAndGet()
        }
        notifyStatsThrottled(force = true)
        return wantKeepAlive && sentAll
    }

    private fun serveZipSingle(out: OutputStream, entry: WhitelistItem, zipName: String) {
        writeZipHeaders(out, zipName)
        val zipTimeMs = if (stampNowEnabled.get()) System.currentTimeMillis() else null
        val countingOut = CountingOutputStream(out, bytesServed) { notifyStatsThrottled(false) }
        ZipOutputStream(countingOut).use { zos ->
            zos.setMethod(ZipOutputStream.DEFLATED)
            zos.setLevel(Deflater.NO_COMPRESSION)
            val usedNames = HashSet<String>()
            writeWhitelistItemToZip(zos, entry, "", usedNames, zipTimeMs)
            zos.finish()
        }
        out.flush()
        downloadCount.incrementAndGet()
        notifyStatsThrottled(force = true)
    }

    private fun serveZipAll(out: OutputStream) {
        writeZipHeaders(out, "localfm-whitelist.zip")
        val zipTimeMs = if (stampNowEnabled.get()) System.currentTimeMillis() else null
        val countingOut = CountingOutputStream(out, bytesServed) { notifyStatsThrottled(false) }
        ZipOutputStream(countingOut).use { zos ->
            zos.setMethod(ZipOutputStream.DEFLATED)
            zos.setLevel(Deflater.NO_COMPRESSION)
            val usedNames = HashSet<String>()
            for (entry in items) {
                if (!running.get()) break
                writeWhitelistItemToZip(zos, entry, "", usedNames, zipTimeMs)
            }
            zos.finish()
        }
        out.flush()
        downloadCount.incrementAndGet()
        notifyStatsThrottled(force = true)
    }

    private fun writeWhitelistItemToZip(
        zos: ZipOutputStream,
        entry: WhitelistItem,
        prefix: String,
        usedNames: MutableSet<String>,
        zipTimeMs: Long?
    ) {
        val safeBase = sanitizeFilename(entry.name)
        when (entry) {
            is WhitelistItem.Local -> {
                val f = File(entry.path)
                if (!f.exists()) return
                if (f.isDirectory) {
                    val dirRoot = uniqueZipName(usedNames, "$prefix$safeBase/")
                    addLocalDirToZip(zos, f, dirRoot, usedNames, depth = 0, zipTimeMs = zipTimeMs)
                } else if (f.isFile && f.canRead()) {
                    val zName = uniqueZipName(usedNames, "$prefix$safeBase")
                    putLocalFileToZip(zos, zName, f, zipTimeMs)
                }
            }

            is WhitelistItem.Saf -> {
                if (entry.isDir) {
                    val dirRoot = uniqueZipName(usedNames, "$prefix$safeBase/")
                    addSafDirToZip(zos, entry.treeUri, entry.item.docId, dirRoot, usedNames, depth = 0, zipTimeMs = zipTimeMs)
                } else {
                    val zName = uniqueZipName(usedNames, "$prefix$safeBase")
                    putStreamMaybeStampedToZip(zos, zName, entry.name, zipTimeMs) {
                        context.contentResolver.openInputStream(entry.item.uri)
                    }
                }
            }

            is WhitelistItem.Deep -> {
                if (entry.isDir) {
                    val dirRoot = uniqueZipName(usedNames, "$prefix$safeBase/")
                    addDeepDirToZip(zos, entry.path, dirRoot, usedNames, depth = 0, zipTimeMs = zipTimeMs)
                } else {
                    val zName = uniqueZipName(usedNames, "$prefix$safeBase")
                    DeepBridgeClient.openFd(entry.path, writeMode = false).getOrNull()?.use { fd ->
                        putStreamMaybeStampedToZip(zos, zName, entry.name, zipTimeMs) {
                            FileInputStream(fd.fileDescriptor)
                        }
                    }
                }
            }
        }
    }

    private fun addLocalDirToZip(
        zos: ZipOutputStream,
        dir: File,
        prefix: String,
        usedNames: MutableSet<String>,
        depth: Int,
        zipTimeMs: Long?
    ) {
        if (depth > 20 || !running.get()) return
        val children = dir.listFiles() ?: return
        if (children.isEmpty()) {
            val ze = ZipEntry(prefix).apply { if (zipTimeMs != null) time = zipTimeMs }
            zos.putNextEntry(ze)
            zos.closeEntry()
            return
        }
        var wroteAny = false
        for (child in children) {
            if (!running.get()) return
            if ("local:${child.path}" in excludedKeys) continue
            wroteAny = true
            val safe = sanitizeFilename(child.name)
            if (child.isDirectory) {
                addLocalDirToZip(zos, child, "$prefix$safe/", usedNames, depth + 1, zipTimeMs)
            } else if (child.isFile && child.canRead()) {
                val zName = uniqueZipName(usedNames, "$prefix$safe")
                putLocalFileToZip(zos, zName, child, zipTimeMs)
            }
        }
        if (!wroteAny) {
            val ze = ZipEntry(prefix).apply { if (zipTimeMs != null) time = zipTimeMs }
            zos.putNextEntry(ze)
            zos.closeEntry()
        }
    }

    private fun addSafDirToZip(
        zos: ZipOutputStream,
        treeUri: Uri,
        parentDocId: String,
        prefix: String,
        usedNames: MutableSet<String>,
        depth: Int,
        zipTimeMs: Long?
    ) {
        if (depth > 20 || !running.get()) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        var hadAny = false
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            while (c.moveToNext() && running.get()) {
                val docId = c.getString(0) ?: continue
                if ("saf:$docId" in excludedKeys) continue
                hadAny = true
                val origName = c.getString(1) ?: "item"
                val name = sanitizeFilename(origName)
                val mime = c.getString(2) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    addSafDirToZip(zos, treeUri, docId, "$prefix$name/", usedNames, depth + 1, zipTimeMs)
                } else {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val zName = uniqueZipName(usedNames, "$prefix$name")
                    putStreamMaybeStampedToZip(zos, zName, origName, zipTimeMs) {
                        context.contentResolver.openInputStream(docUri)
                    }
                }
            }
        }
        if (!hadAny) {
            val ze = ZipEntry(prefix).apply { if (zipTimeMs != null) time = zipTimeMs }
            zos.putNextEntry(ze)
            zos.closeEntry()
        }
    }

    private fun addDeepDirToZip(
        zos: ZipOutputStream,
        dirPath: String,
        prefix: String,
        usedNames: MutableSet<String>,
        depth: Int,
        zipTimeMs: Long?
    ) {
        if (depth > 20 || !running.get()) return
        val children = DeepBridgeClient.listDir(dirPath, showHidden = true, sortOrder = SortOrder.NAME_ASC).getOrNull() ?: return
        if (children.isEmpty()) {
            val ze = ZipEntry(prefix).apply { if (zipTimeMs != null) time = zipTimeMs }
            zos.putNextEntry(ze)
            zos.closeEntry()
            return
        }
        var wroteAny = false
        for (child in children) {
            if (!running.get()) return
            if ("deep:${child.path}" in excludedKeys) continue
            wroteAny = true
            val safe = sanitizeFilename(child.name)
            if (child.isDir) {
                addDeepDirToZip(zos, child.path, "$prefix$safe/", usedNames, depth + 1, zipTimeMs)
            } else {
                val zName = uniqueZipName(usedNames, "$prefix$safe")
                DeepBridgeClient.openFd(child.path, writeMode = false).getOrNull()?.use { fd ->
                    putStreamMaybeStampedToZip(zos, zName, child.name, zipTimeMs) {
                        FileInputStream(fd.fileDescriptor)
                    }
                }
            }
        }
        if (!wroteAny) {
            val ze = ZipEntry(prefix).apply { if (zipTimeMs != null) time = zipTimeMs }
            zos.putNextEntry(ze)
            zos.closeEntry()
        }
    }

    /**
     * Goi tep Local vao ZIP:
     * - Video MP4/MOV/M4V: Stream-Patch truc tiep 512 KB (0 tep tam, 0 gioi han dung luong).
     * - Anh EXIF: chep tep tam vai MB sua EXIF roi xoa ngay.
     * - Tep khac: bom thang luong 512 KB.
     */
    private fun putLocalFileToZip(zos: ZipOutputStream, entryName: String, file: File, zipTimeMs: Long?) {
        if (zipTimeMs != null && isIsoVideoName(file.name)) {
            val patches = collectIsoDatePatchesFromFile(file, zipTimeMs)
            FileInputStream(file).use { fis -> putStreamEntry(zos, entryName, fis, zipTimeMs, patches) }
            return
        }
        putStreamMaybeStampedToZip(zos, entryName, file.name, zipTimeMs) { FileInputStream(file) }
    }

    private fun putStreamMaybeStampedToZip(
        zos: ZipOutputStream,
        entryName: String,
        origName: String,
        zipTimeMs: Long?,
        openStream: () -> InputStream?
    ) {
        if (zipTimeMs != null && isExifImageName(origName)) {
            val ext = origName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            var tmp: File? = null
            try {
                if (!stampDir.exists()) stampDir.mkdirs()
                tmp = File.createTempFile("zipstamp_", ".${ext.ifEmpty { "bin" }}", stampDir)
                val src = openStream() ?: return
                src.use { copyStreamToFile(it, tmp) }
                stampExifDateInPlace(tmp, zipTimeMs)
                FileInputStream(tmp).use { fis -> putStreamEntry(zos, entryName, fis, zipTimeMs, emptyList()) }
                return
            } catch (_: Throwable) {
                // fallback sang luong goc
            } finally {
                runCatching { tmp?.delete() }
            }
        }
        openStream()?.use { ins -> putStreamEntry(zos, entryName, ins, zipTimeMs, emptyList()) }
    }

    private fun putStreamEntry(
        zos: ZipOutputStream,
        entryName: String,
        ins: InputStream,
        zipTimeMs: Long?,
        patches: List<BytePatch>
    ) {
        val ze = ZipEntry(entryName).apply { if (zipTimeMs != null) time = zipTimeMs }
        zos.putNextEntry(ze)
        val buf = ByteArray(IO_BUF_BYTES)
        var offset = 0L
        while (running.get()) {
            val n = ins.read(buf)
            if (n <= 0) break
            if (patches.isNotEmpty()) {
                applyPatches(buf, n, offset, patches)
            }
            zos.write(buf, 0, n)
            offset += n.toLong()
        }
        zos.closeEntry()
    }

    private fun streamFixed(
        ins: InputStream,
        out: OutputStream,
        len: Long,
        startOffset: Long,
        patches: List<BytePatch>
    ): Boolean {
        val buf = ByteArray(IO_BUF_BYTES)
        var left = len
        var fileOffset = startOffset
        while (left > 0L && running.get()) {
            val toRead = minOf(buf.size.toLong(), left).toInt()
            val n = ins.read(buf, 0, toRead)
            if (n <= 0) break
            if (patches.isNotEmpty()) {
                applyPatches(buf, n, fileOffset, patches)
            }
            out.write(buf, 0, n)
            bytesServed.addAndGet(n.toLong())
            fileOffset += n.toLong()
            left -= n.toLong()
            notifyStatsThrottled(force = false)
        }
        out.flush()
        return left == 0L
    }

    private fun skipFully(ins: InputStream, bytes: Long) {
        var rem = bytes
        val sink = ByteArray(64 * 1024)
        while (rem > 0L) {
            val skipped = ins.skip(rem)
            if (skipped > 0L) {
                rem -= skipped
            } else {
                val n = ins.read(sink, 0, minOf(sink.size.toLong(), rem).toInt())
                if (n <= 0) break
                rem -= n.toLong()
            }
        }
    }

    private fun parseRange(rangeHeader: String?, total: Long): Triple<Long, Long, Boolean>? {
        if (rangeHeader.isNullOrBlank() || total <= 0L) {
            return Triple(0L, (total - 1L).coerceAtLeast(0L), false)
        }
        val m = Regex("^bytes=(\\d*)-(\\d*)$").matchEntire(rangeHeader.trim().lowercase(Locale.ROOT))
            ?: return Triple(0L, total - 1L, false)
        val sStr = m.groupValues[1]
        val eStr = m.groupValues[2]
        val start: Long
        val end: Long
        when {
            sStr.isEmpty() && eStr.isNotEmpty() -> {
                val suffix = eStr.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                start = (total - suffix).coerceAtLeast(0L)
                end = total - 1L
            }
            sStr.isNotEmpty() -> {
                start = sStr.toLongOrNull() ?: return null
                end = if (eStr.isEmpty()) total - 1L else (eStr.toLongOrNull() ?: return null).coerceAtMost(total - 1L)
            }
            else -> return null
        }
        if (start < 0L || start >= total || start > end) return null
        return Triple(start, end, true)
    }

    private fun connectionHeader(keepAlive: Boolean): String = if (keepAlive) {
        "Connection: keep-alive\r\nKeep-Alive: timeout=15, max=$MAX_KEEP_ALIVE_REQS\r\n"
    } else {
        "Connection: close\r\n"
    }

    private fun writeFileHeaders(
        out: OutputStream,
        rawName: String,
        mimeType: String,
        total: Long,
        start: Long,
        end: Long,
        isPartial: Boolean,
        inline: Boolean,
        lastModMs: Long?,
        keepAlive: Boolean
    ) {
        val len = if (total == 0L) 0L else (end - start + 1L)
        val safeAscii = sanitizeAsciiFilename(rawName)
        val encodedUtf8 = URLEncoder.encode(sanitizeFilename(rawName), "UTF-8").replace("+", "%20")
        val disp = if (inline) "inline" else "attachment"
        val hdr = buildString {
            if (isPartial) {
                append("HTTP/1.1 206 Partial Content\r\n")
                append("Content-Range: bytes $start-$end/$total\r\n")
            } else {
                append("HTTP/1.1 200 OK\r\n")
            }
            append("Content-Type: $mimeType\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: $len\r\n")
            append("Content-Disposition: $disp; filename=\"$safeAscii\"; filename*=UTF-8''$encodedUtf8\r\n")
            if (lastModMs != null && lastModMs > 0L) {
                append("Last-Modified: ${formatHttpDate(lastModMs)}\r\n")
            }
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append(connectionHeader(keepAlive))
            append("\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
    }

    private fun writeZipHeaders(out: OutputStream, zipName: String) {
        val safeAscii = sanitizeAsciiFilename(zipName)
        val encodedUtf8 = URLEncoder.encode(zipName, "UTF-8").replace("+", "%20")
        val hdr = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/zip\r\n")
            append("Content-Disposition: attachment; filename=\"$safeAscii\"; filename*=UTF-8''$encodedUtf8\r\n")
            append("Last-Modified: ${formatHttpDate(System.currentTimeMillis())}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
    }

    private fun writeSimpleResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: String,
        headOnly: Boolean = false,
        keepAlive: Boolean = false
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val hdr = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append(connectionHeader(keepAlive))
            append("\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        if (!headOnly) out.write(bytes)
        out.flush()
    }

    private fun writeJsonResponse(out: OutputStream, code: Int, reason: String, json: String, keepAlive: Boolean) {
        writeSimpleResponse(out, code, reason, "application/json; charset=utf-8", json, headOnly = false, keepAlive = keepAlive)
    }

    private fun renderPinPage(errorMsg: String?): String = buildString {
        append("<!doctype html><html lang='vi'><head><meta charset='utf-8'>")
        append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
        append("<title>Local FM — Nhập mã PIN</title>")
        append("<style>body{margin:0;background:#090b10;color:#f8fafc;font-family:-apple-system,system-ui,sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center;padding:16px}")
        append(".card{width:100%;max-width:360px;background:#12161f;border:1px solid #283246;border-radius:14px;padding:20px;box-sizing:border-box}")
        append("h1{margin:0 0 6px;font-size:18px;color:#38bdf8}p{margin:0 0 14px;font-size:13px;color:#9ca3af}")
        append("input{width:100%;box-sizing:border-box;padding:12px;font-size:24px;letter-spacing:8px;text-align:center;border-radius:10px;border:1px solid #38bdf8;background:#0b0f18;color:#fff;margin-bottom:12px}")
        append("button{width:100%;padding:12px;border:0;border-radius:10px;background:#047857;color:#fff;font-weight:700;font-size:15px;cursor:pointer}")
        append(".err{color:#f87171;font-size:13px;margin-bottom:10px}</style></head><body><div class='card'>")
        append("<h1>Local FM — Cổng 2 chiều Turbo</h1>")
        append("<p>Nhập mã PIN 4 số đang hiện trên điện thoại để gửi hoặc nhận tệp bản gốc.</p>")
        if (!errorMsg.isNullOrBlank()) {
            append("<div class='err'>").append(escapeHtml(errorMsg)).append("</div>")
        }
        append("<form method='post' action='/auth/$token'>")
        append("<input name='pin' inputmode='numeric' pattern='[0-9]{4}' maxlength='4' placeholder='••••' autofocus required>")
        append("<button type='submit'>Mở khóa cổng 2 chiều</button></form></div></body></html>")
    }

    private fun renderIndexPage(): String = buildString {
        val dirCount = items.count { it.isDir }
        val fileCount = items.size - dirCount
        val hasSendItems = items.isNotEmpty()
        val canUpload = uploadEnabled.get()
        val hasImages = items.any { !it.isDir && mediaKindOfName(it.name) == MediaKind.IMAGE }
        val hasVideos = items.any { !it.isDir && mediaKindOfName(it.name) == MediaKind.VIDEO }
        val stampNote = if (stampNowEnabled.get()) {
            "Ngày gửi: Hôm nay (tự nổi cuối Ảnh chính)"
        } else {
            "Ngày gửi: Giữ nguyên gốc (100% SHA-256)"
        }
        val titleText = when {
            hasSendItems && canUpload -> "Local FM — Gửi & Nhận 2 chiều Turbo"
            hasSendItems -> "Local FM — Rổ trắng (${items.size} mục)"
            else -> "Local FM — Hứng tệp Turbo"
        }

        append("<!doctype html><html lang='vi'><head><meta charset='utf-8'>")
        append("<meta name='viewport' content='width=device-width,initial-scale=1,viewport-fit=cover'>")
        append("<title>").append(escapeHtml(titleText)).append("</title>")
        append("<style>")
        append("*{box-sizing:border-box}body{margin:0;background:#090b10;color:#f8fafc;font-family:-apple-system,system-ui,sans-serif;padding:12px}")
        append(".wrap{max-width:720px;margin:0 auto}")
        append(".top,.upbox{background:#12161f;border:1px solid #283246;border-radius:12px;padding:13px;margin-bottom:12px}")
        append(".upbox{border-color:#0284c7}")
        append("h1{margin:0 0 4px;font-size:18px;color:#34d399}h2{margin:0 0 4px;font-size:16px;color:#38bdf8}")
        append(".sub{font-size:12px;color:#9ca3af;line-height:1.4}")
        append(".upbtns{display:flex;gap:8px;margin-top:10px;flex-wrap:wrap}")
        append(".upbtn{flex:1;min-width:140px;text-align:center;background:#0284c7;color:#fff;font-weight:700;font-size:13px;padding:11px 10px;border-radius:9px;border:0;cursor:pointer}")
        append(".upbtn.alt{background:#047857}.upbtn.cancel{flex:0 0 auto;background:#991b1b;display:none}")
        append(".lanebar{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-top:9px;flex-wrap:wrap}")
        append(".lanegrp{display:flex;gap:5px}")
        append(".lane{background:#171c28;border:1px solid #283246;color:#9ca3af;font-size:11px;font-weight:700;padding:5px 9px;border-radius:7px;cursor:pointer}")
        append(".lane.on{background:#0c4a6e;border-color:#38bdf8;color:#38bdf8}")
        append(".iosnote{margin-top:8px;padding:7px 9px;border-radius:8px;background:#171c28;border:1px solid #283246;color:#cbd5e1;font-size:11px;line-height:1.4}")
        append(".iosnote b{color:#38bdf8}")
        append(".uplist{margin-top:10px;display:flex;flex-direction:column;gap:7px}")
        append(".uprow{background:#171c28;border:1px solid #283246;border-radius:8px;padding:8px 10px}")
        append(".uprow-top{display:flex;justify-content:space-between;gap:8px;font-size:12px;font-weight:600}")
        append(".upname{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;flex:1}")
        append(".upst{font-size:11px;color:#9ca3af;flex-shrink:0}.upst.ok{color:#34d399}.upst.err{color:#f87171}")
        append(".bar{height:6px;background:#0b0f18;border-radius:4px;overflow:hidden;margin-top:6px}")
        append(".bar > i{display:block;height:100%;width:0%;background:#38bdf8;transition:width .1s}")
        append(".bar.ok > i{background:#34d399}.bar.err > i{background:#f87171}")
        append(".upsum{margin-top:8px;font-size:12px;color:#e0f2fe;font-weight:700}")
        append(".tip{margin-top:10px;padding:10px 11px;border-radius:9px;background:#0b2434;border:1px solid #0284c7;color:#e0f2fe;font-size:12px;line-height:1.45}")
        append(".tip-title{font-weight:800;color:#38bdf8;margin-bottom:6px;font-size:12.5px}")
        append(".tip ol{margin:0;padding-left:18px}.tip li{margin-bottom:5px}.tip li:last-child{margin-bottom:0}")
        append(".tip b{color:#fff}")
        append(".all{display:block;text-align:center;text-decoration:none;background:#047857;color:#fff;font-weight:700;padding:11px;border-radius:10px;margin-top:10px;font-size:14px}")
        append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:9px;margin-bottom:12px}")
        append(".card{background:#171c28;border:1px solid #283246;border-radius:10px;overflow:hidden;display:flex;flex-direction:column}")
        append(".thumbbox{position:relative;width:100%;aspect-ratio:1/1;background:#0f1420;display:flex;align-items:center;justify-content:center;cursor:pointer;overflow:hidden}")
        append(".thumbbox img{width:100%;height:100%;object-fit:cover;pointer-events:none;-webkit-touch-callout:none;user-select:none}")
        append(".badge{position:absolute;top:6px;left:6px;background:rgba(9,11,16,.82);color:#38bdf8;font-size:10px;font-weight:700;padding:2px 6px;border-radius:5px}")
        append(".badge.vid{color:#fbbf24}.badge.dir{color:#34d399}")
        append(".cbody{padding:8px;display:flex;flex-direction:column;gap:5px;flex:1}")
        append(".name{font-size:12px;font-weight:600;word-break:break-word;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}")
        append(".meta{font-size:10.5px;color:#9ca3af}")
        append(".acts{display:flex;gap:5px;margin-top:auto}")
        append(".btn{flex:1;text-align:center;text-decoration:none;border:0;background:#0284c7;color:#fff;font-weight:700;font-size:11.5px;padding:7px 6px;border-radius:7px;cursor:pointer}")
        append(".btn.green{background:#047857}.btn.dir{background:#b45309}.btn.gray{background:#232b3a;color:#e2e8f0}")
        append(".iconbig{font-size:15px;font-weight:800;color:#93c5fd;letter-spacing:1px}")
        append(".lb{position:fixed;inset:0;background:rgba(5,7,12,.96);z-index:99;display:none;flex-direction:column;padding:env(safe-area-inset-top) 10px env(safe-area-inset-bottom) 10px}")
        append(".lb.open{display:flex}")
        append(".lb-top{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:10px 4px}")
        append(".lb-title{font-size:13px;font-weight:700;color:#fff;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;flex:1}")
        append(".lb-hint{background:#064e3b;border:1px solid #34d399;color:#ecfdf5;font-size:12px;padding:8px 10px;border-radius:8px;text-align:center;margin-bottom:8px}")
        append(".lb-stage{flex:1;min-height:0;display:flex;align-items:center;justify-content:center;overflow:hidden}")
        append(".lb-stage img{max-width:100%;max-height:100%;object-fit:contain;border-radius:6px;-webkit-touch-callout:default}")
        append(".lb-stage video{max-width:100%;max-height:100%;border-radius:6px;background:#000}")
        append(".lb-bar{display:flex;gap:8px;padding:10px 0}")
        append("</style></head><body><div class='wrap'>")

        // KHU 1: HUNG NGUOC TURBO (iPhone / PC -> Local FM)
        if (canUpload) {
            append("<div class='upbox'>")
            append("<h2>⬆ Gửi ảnh / video / tệp vào Local FM (Turbo)</h2>")
            append("<div class='sub'>Đẩy song song nhiều làn + giữ ống Keep-Alive • Thư mục nhận: <b>").append(escapeHtml(inboxDir.name)).append("</b></div>")
            append("<input id='pickMedia' type='file' multiple accept='image/*,video/*' style='display:none'>")
            append("<input id='pickAny' type='file' multiple style='display:none'>")
            append("<div class='upbtns'>")
            append("<button type='button' class='upbtn' onclick=\"document.getElementById('pickMedia').click()\">Chọn Ảnh / Video (Thư viện)</button>")
            append("<button type='button' class='upbtn alt' onclick=\"document.getElementById('pickAny').click()\">Chọn từ Tệp (100% gốc)</button>")
            append("<button type='button' id='upCancel' class='upbtn cancel' onclick='cancelUploads()'>Dừng</button>")
            append("</div>")
            append("<div class='lanebar'><span class='sub'>Số làn đẩy song song:</span><div class='lanegrp'>")
            append("<button type='button' class='lane' data-n='2' onclick='setLanes(2)'>2 làn</button>")
            append("<button type='button' class='lane on' data-n='4' onclick='setLanes(4)'>4 làn</button>")
            append("<button type='button' class='lane' data-n='6' onclick='setLanes(6)'>6 làn (Max)</button>")
            append("</div></div>")
            append("<div class='iosnote'><b>Mẹo iPhone gửi gốc không phải chờ nén:</b> Khi mở <b>Thư viện ảnh</b>, chạm nút <b>Tùy chọn (Options)</b> góc dưới → chọn <b>Định dạng hiện tại</b> (iPhone sẽ không chuyển đổi HEIC/MOV). Nếu chọn qua <b>Chọn từ Tệp</b> thì luôn gửi thẳng 100% gốc.</div>")
            append("<div id='upSummary' class='upsum'></div>")
            append("<div id='upList' class='uplist'></div>")
            append("</div>")
        }

        // KHU 2: GUI TU LOCAL FM SANG MAY NHAN (RO TRANG)
        if (hasSendItems) {
            val exclNote = if (excludedKeys.isNotEmpty()) " • đã lọc bỏ ${excludedKeys.size} mục con" else ""
            append("<div class='top'>")
            append("<h1>⬇ Nhận từ Rổ trắng (${items.size} mục)</h1>")
            append("<div class='sub'>Chất lượng gốc 100% • $dirCount thư mục • $fileCount tệp$exclNote • $stampNote</div>")
            if (hasImages || hasVideos || dirCount > 0) {
                append("<div class='tip'><div class='tip-title'>Hướng dẫn iPhone lưu thẳng vào Ảnh chính (đủ nét gốc 100%):</div><ol>")
                if (hasImages) {
                    append("<li><b>Ảnh lẻ:</b> Chạm vào ảnh (hoặc bấm <b>Xem / Lưu Ảnh</b>) → khi ảnh mở lớn, <b>nhấn giữ thẳng vào ảnh → chọn &quot;Lưu vào Ảnh&quot;</b>.</li>")
                }
                if (hasVideos) {
                    append("<li><b>Video lẻ:</b> Bấm <b>Tải gốc</b> → chạm mũi tên tải <b>⬇</b> (hoặc <b>Aa</b>) trên thanh địa chỉ Safari → <b>Tải về</b> → mở video → bấm <b>Chia sẻ (↑) → &quot;Lưu video&quot;</b>.</li>")
                }
                if (items.size > 1 || dirCount > 0) {
                    append("<li><b>Nhiều ảnh / Video trong thư mục (.zip):</b> Bấm <b>Tải trọn bộ</b> hoặc <b>Tải TM (.zip)</b> → mở bằng app <b>Tệp (Files)</b> → chạm tệp <b>.zip</b> để tự giải nén thành thư mục → mở thư mục → bấm <b>⋯ → Chọn → Chọn tất cả</b> → bấm <b>Chia sẻ (↑) → &quot;Lưu hình ảnh / video&quot;</b>.</li>")
                }
                append("</ol></div>")
            }
            if (items.size > 1 || dirCount > 0) {
                append("<a class='all' href='/zip/$token/all'>Tải trọn bộ (${items.size} mục — .zip không nén)</a>")
            }
            append("</div><div class='grid'>")

            items.forEachIndexed { idx, it ->
                val kind = if (it.isDir) null else mediaKindOfName(it.name)
                val kindTag = when {
                    it.isDir -> "dir"
                    kind == MediaKind.IMAGE -> "img"
                    kind == MediaKind.VIDEO -> "vid"
                    kind == MediaKind.AUDIO -> "aud"
                    else -> "file"
                }
                val extLabel = it.name.substringAfterLast('.', "").uppercase(Locale.ROOT).take(5).ifEmpty { "TỆP" }
                val safeName = escapeHtml(it.name)
                val meta = if (it.isDir) {
                    "${it.zoneLabel} • Thư mục"
                } else {
                    "${it.zoneLabel} • ${FileOps.formatSize(it.size)}"
                }

                append("<div class='card' data-idx='$idx' data-kind='$kindTag' data-name=\"$safeName\">")
                append("<div class='thumbbox'")
                if (kindTag == "img" || kindTag == "vid") {
                    append(" onclick='openViewer($idx)'")
                }
                append(">")
                when (kindTag) {
                    "img" -> {
                        append("<img loading='lazy' src='/thumb/$token/$idx' alt=\"$safeName\">")
                        append("<span class='badge'>ẢNH</span>")
                    }
                    "vid" -> {
                        append("<span class='iconbig'>▶ VIDEO</span>")
                        append("<span class='badge vid'>").append(escapeHtml(extLabel)).append("</span>")
                    }
                    "dir" -> {
                        append("<span class='iconbig'>THƯ MỤC</span>")
                        append("<span class='badge dir'>TM</span>")
                    }
                    else -> {
                        append("<span class='iconbig'>").append(escapeHtml(extLabel)).append("</span>")
                        append("<span class='badge'>").append(escapeHtml(it.zoneShort)).append("</span>")
                    }
                }
                append("</div><div class='cbody'>")
                append("<div class='name'>").append(safeName).append("</div>")
                append("<div class='meta'>").append(escapeHtml(meta)).append("</div>")
                append("<div class='acts'>")
                when (kindTag) {
                    "img" -> {
                        append("<button type='button' class='btn green' onclick='openViewer($idx)'>Xem / Lưu Ảnh</button>")
                        append("<a class='btn gray' href='/dl/$token/$idx'>Tải</a>")
                    }
                    "vid" -> {
                        append("<button type='button' class='btn' onclick='openViewer($idx)'>Xem</button>")
                        append("<a class='btn green' href='/dl/$token/$idx'>Tải gốc</a>")
                    }
                    "dir" -> {
                        append("<a class='btn dir' href='/zip/$token/$idx'>Tải TM (.zip)</a>")
                    }
                    else -> {
                        append("<a class='btn' href='/dl/$token/$idx'>Tải gốc</a>")
                    }
                }
                append("</div></div></div>")
            }
            append("</div>")
        }

        append("</div>")
        append("<div id='lb' class='lb'>")
        append("<div class='lb-top'><div id='lbTitle' class='lb-title'></div>")
        append("<button type='button' class='btn gray' style='flex:0 0 auto;padding:7px 12px' onclick='closeViewer()'>Đóng ✕</button></div>")
        append("<div id='lbHint' class='lb-hint'></div>")
        append("<div id='lbStage' class='lb-stage'></div>")
        append("<div class='lb-bar'>")
        append("<button type='button' id='lbPrev' class='btn gray' onclick='stepViewer(-1)'>◀ Trước</button>")
        append("<a id='lbRaw' class='btn' target='_blank' href='#'>Mở gốc</a>")
        append("<a id='lbDl' class='btn green' href='#'>Tải tệp</a>")
        append("<button type='button' id='lbNext' class='btn gray' onclick='stepViewer(1)'>Sau ▶</button>")
        append("</div></div>")

        append("<script>")
        append("const TK='$token';")
        append("const cards=[...document.querySelectorAll('.card')].map(el=>({idx:+el.dataset.idx,kind:el.dataset.kind,name:el.dataset.name}));")
        append("const mediaIds=cards.filter(c=>c.kind==='img'||c.kind==='vid').map(c=>c.idx);")
        append("let curIdx=-1;")
        append("function openViewer(idx){")
        append("  const c=cards.find(x=>x.idx===idx); if(!c)return; curIdx=idx;")
        append("  const lb=document.getElementById('lb'), st=document.getElementById('lbStage');")
        append("  document.getElementById('lbTitle').textContent=c.name;")
        append("  document.getElementById('lbRaw').href='/view/'+TK+'/'+idx;")
        append("  document.getElementById('lbDl').href='/dl/'+TK+'/'+idx;")
        append("  st.innerHTML='';")
        append("  if(c.kind==='img'){")
        append("    document.getElementById('lbHint').textContent='iPhone: Nhấn giữ vào ảnh bên dưới → chọn \"Lưu vào Ảnh\" để lưu bản gốc 100% thẳng vào Ảnh chính.';")
        append("    const im=document.createElement('img'); im.src='/view/'+TK+'/'+idx; im.alt=c.name; st.appendChild(im);")
        append("  }else{")
        append("    document.getElementById('lbHint').textContent='iPhone: Xem trực tiếp ở đây, hoặc bấm \"Tải tệp\" → mở mũi tên ⬇ trên Safari → Chia sẻ → Lưu video.';")
        append("    const vd=document.createElement('video'); vd.src='/view/'+TK+'/'+idx; vd.controls=true; vd.playsInline=true; vd.preload='metadata'; st.appendChild(vd);")
        append("  }")
        append("  const pos=mediaIds.indexOf(idx);")
        append("  document.getElementById('lbPrev').style.visibility=(pos>0)?'visible':'hidden';")
        append("  document.getElementById('lbNext').style.visibility=(pos>=0&&pos<mediaIds.length-1)?'visible':'hidden';")
        append("  lb.classList.add('open');")
        append("}")
        append("function stepViewer(d){const p=mediaIds.indexOf(curIdx); if(p>=0&&mediaIds[p+d]!==undefined)openViewer(mediaIds[p+d]);}")
        append("function closeViewer(){document.getElementById('lbStage').innerHTML=''; document.getElementById('lb').classList.remove('open'); curIdx=-1;}")

        // Hang doi upload DA LAN SONG SONG (mac dinh 4 lan, chon duoc 2/4/6 lan) + tinh tong toc do MB/s
        append("let maxLanes=4, upQueue=[], activeJobs=new Set(), upAbort=false, doneCnt=0, failCnt=0, batchStart=0, batchBytesDone=0;")
        append("function setLanes(n){")
        append("  maxLanes=n;")
        append("  document.querySelectorAll('.lane').forEach(b=>b.classList.toggle('on', +b.dataset.n===n));")
        append("  pumpQueue();")
        append("}")
        append("function fmtSz(b){if(b<1024)return b+' B'; if(b<1048576)return (b/1024).toFixed(1)+' KB'; if(b<1073741824)return (b/1048576).toFixed(1)+' MB'; return (b/1073741824).toFixed(2)+' GB';}")
        append("function onFilesPicked(fileList){")
        append("  if(!fileList||!fileList.length)return;")
        append("  if(!activeJobs.size && !upQueue.length){batchStart=Date.now(); batchBytesDone=0;}")
        append("  upAbort=false;")
        append("  const box=document.getElementById('upList');")
        append("  for(const f of fileList){")
        append("    const row=document.createElement('div'); row.className='uprow';")
        append("    row.innerHTML=\"<div class='uprow-top'><span class='upname'></span><span class='upst'>Đang chờ...</span></div><div class='bar'><i></i></div>\";")
        append("    row.querySelector('.upname').textContent=f.name+' ('+fmtSz(f.size)+')';")
        append("    box.prepend(row);")
        append("    upQueue.push({file:f, row:row, loaded:0, xhr:null});")
        append("  }")
        append("  pumpQueue();")
        append("}")
        append("function cancelUploads(){")
        append("  upAbort=true; upQueue=[];")
        append("  for(const j of activeJobs){if(j.xhr){try{j.xhr.abort();}catch(e){}}}")
        append("  updateUpSummary();")
        append("}")
        append("function updateUpSummary(){")
        append("  const s=document.getElementById('upSummary'); if(!s)return;")
        append("  const c=document.getElementById('upCancel'); if(c)c.style.display=activeJobs.size?'inline-block':'none';")
        append("  let inFlight=0; for(const j of activeJobs) inFlight+=j.loaded;")
        append("  const dt=Math.max(0.15, (Date.now()-batchStart)/1000);")
        append("  const totalSpd=((batchBytesDone+inFlight)/1048576/dt).toFixed(1);")
        append("  if(activeJobs.size){")
        append("    s.textContent='Đang đẩy '+activeJobs.size+'/'+maxLanes+' làn • Tổng tốc độ: '+totalSpd+' MB/s • Xong: '+doneCnt+(failCnt?' • Lỗi: '+failCnt:'')+' • Chờ: '+upQueue.length;")
        append("  }else if(doneCnt||failCnt){")
        append("    s.textContent='Hoàn tất: '+doneCnt+' tệp thành công'+(failCnt?' • '+failCnt+' lỗi':'')+' • Trung bình: '+totalSpd+' MB/s.';")
        append("  }")
        append("}")
        append("function pumpQueue(){")
        append("  while(!upAbort && activeJobs.size<maxLanes && upQueue.length){")
        append("    const job=upQueue.shift();")
        append("    activeJobs.add(job);")
        append("    sendOneJob(job);")
        append("  }")
        append("  updateUpSummary();")
        append("}")
        append("function sendOneJob(job){")
        append("  const file=job.file, row=job.row;")
        append("  const st=row.querySelector('.upst'), bar=row.querySelector('.bar'), fill=bar.querySelector('i');")
        append("  const xhr=new XMLHttpRequest(); job.xhr=xhr; const t0=Date.now();")
        append("  xhr.open('POST', '/upload/'+TK+'?name='+encodeURIComponent(file.name||'file.bin'), true);")
        append("  xhr.setRequestHeader('Content-Type', 'application/octet-stream');")
        append("  xhr.upload.onprogress=e=>{")
        append("    if(e.lengthComputable&&e.total>0){")
        append("      job.loaded=e.loaded;")
        append("      const pct=Math.min(100, Math.round(e.loaded*100/e.total));")
        append("      const dt=Math.max(0.1, (Date.now()-t0)/1000);")
        append("      const spd=(e.loaded/1048576/dt).toFixed(1);")
        append("      fill.style.width=pct+'%'; st.textContent=pct+'% • '+spd+' MB/s';")
        append("      updateUpSummary();")
        append("    }")
        append("  };")
        append("  const finish=()=>{activeJobs.delete(job); pumpQueue();};")
        append("  xhr.onload=()=>{")
        append("    try{")
        append("      const j=JSON.parse(xhr.responseText||'{}');")
        append("      if(xhr.status===200&&j.ok){doneCnt++; batchBytesDone+=file.size; fill.style.width='100%'; bar.classList.add('ok'); st.classList.add('ok'); st.textContent='✓ '+j.savedName;}")
        append("      else{failCnt++; bar.classList.add('err'); st.classList.add('err'); st.textContent='Lỗi: '+(j.error||xhr.status);}")
        append("    }catch(e){failCnt++; bar.classList.add('err'); st.classList.add('err'); st.textContent='Lỗi HTTP '+xhr.status;}")
        append("    finish();")
        append("  };")
        append("  xhr.onerror=()=>{failCnt++; bar.classList.add('err'); st.classList.add('err'); st.textContent='Đứt kết nối'; finish();};")
        append("  xhr.onabort=()=>{bar.classList.add('err'); st.classList.add('err'); st.textContent='Đã hủy'; finish();};")
        append("  xhr.send(file);")
        append("}")
        append("const pm=document.getElementById('pickMedia'); if(pm) pm.addEventListener('change', e=>{onFilesPicked(e.target.files); e.target.value='';});")
        append("const pa=document.getElementById('pickAny'); if(pa) pa.addEventListener('change', e=>{onFilesPicked(e.target.files); e.target.value='';});")
        append("</script></body></html>")
    }

    private fun hasValidAuthCookie(cookieHeader: String?): Boolean {
        if (cookieHeader.isNullOrBlank()) return false
        for (part in cookieHeader.split(';')) {
            val kv = part.trim()
            if (kv.startsWith("lfm_pin=")) {
                val v = kv.removePrefix("lfm_pin=").trim()
                if (constantTimeEquals(v, authCookieValue)) return true
            }
        }
        return false
    }

    private fun readAsciiLine(input: InputStream, maxLen: Int): String? {
        val sb = StringBuilder()
        var prevCr = false
        while (sb.length < maxLen) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (prevCr && sb.isNotEmpty()) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            prevCr = (b == '\r'.code)
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun extractFormField(form: String, key: String): String {
        for (pair in form.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == key) {
                return try {
                    URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                } catch (_: Throwable) {
                    pair.substring(eq + 1)
                }
            }
        }
        return ""
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun randomAlphaNum(len: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val sb = StringBuilder(len)
        repeat(len) { sb.append(chars[rng.nextInt(chars.length)]) }
        return sb.toString()
    }

    private fun isAllowedLocalAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
        val raw = addr.address
        if (raw.size == 4) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            if (b0 == 10 || b0 == 127) return true
            if (b0 == 192 && b1 == 168) return true
            if (b0 == 172 && b1 in 16..31) return true
        }
        return false
    }

    private class CountingOutputStream(
        private val delegate: OutputStream,
        private val counter: AtomicLong,
        private val onTick: () -> Unit
    ) : OutputStream() {
        override fun write(b: Int) {
            delegate.write(b)
            counter.incrementAndGet()
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            counter.addAndGet(len.toLong())
            onTick()
        }
        override fun flush() = delegate.flush()
    }

    companion object {
        private const val SOCKET_BUF_BYTES = 1024 * 1024   // 1 MB TCP Window
        private const val IO_BUF_BYTES = 512 * 1024        // 512 KB stream block
        private const val MAX_KEEP_ALIVE_REQS = 120
        private const val KEEP_ALIVE_IDLE_MS = 15_000
        private const val MAC_EPOCH_DELTA_SEC = 2082844800L

        fun cleanupOrphanStampDirs(cacheDir: File) {
            runCatching {
                cacheDir.listFiles()?.forEach { f ->
                    if (f.isDirectory && f.name.startsWith("qrdrop_stamp_")) {
                        f.deleteRecursively()
                    }
                }
            }
        }

        fun isExifImageName(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in setOf("jpg", "jpeg", "png", "webp")
        }

        fun isIsoVideoName(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in setOf("mp4", "mov", "m4v")
        }

        private fun applyPatches(buf: ByteArray, readLen: Int, chunkFileOffset: Long, patches: List<BytePatch>) {
            if (patches.isEmpty() || readLen <= 0) return
            val chunkEnd = chunkFileOffset + readLen.toLong()
            for (p in patches) {
                val pStart = p.offset
                val pEnd = pStart + p.data.size.toLong()
                if (pEnd <= chunkFileOffset || pStart >= chunkEnd) continue
                val ovStart = maxOf(chunkFileOffset, pStart)
                val ovEnd = minOf(chunkEnd, pEnd)
                val len = (ovEnd - ovStart).toInt()
                System.arraycopy(
                    p.data,
                    (ovStart - pStart).toInt(),
                    buf,
                    (ovStart - chunkFileOffset).toInt(),
                    len
                )
            }
        }

        private fun collectIsoDatePatchesFromFile(file: File, nowMs: Long): List<BytePatch> = runCatching {
            if (!file.exists() || !file.isFile || !file.canRead()) return emptyList()
            FileInputStream(file).use { fis ->
                collectIsoDatePatchesFromChannel(fis.channel, nowMs)
            }
        }.getOrDefault(emptyList())

        private fun collectIsoDatePatchesFromChannel(ch: FileChannel, nowMs: Long): List<BytePatch> = runCatching {
            val size = ch.size()
            if (size < 16L) return emptyList()
            val macSec = (nowMs / 1000L) + MAC_EPOCH_DELTA_SEC
            val isoNow = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date(nowMs))
            val out = ArrayList<BytePatch>(8)
            scanIsoBoxesChannel(ch, 0L, size, macSec, isoNow, depth = 0, out = out)
            out.sortBy { it.offset }
            out
        }.getOrDefault(emptyList())

        private fun readExactChannel(ch: FileChannel, pos: Long, dst: ByteArray): Boolean {
            val bb = ByteBuffer.wrap(dst)
            var p = pos
            while (bb.hasRemaining()) {
                val n = ch.read(bb, p)
                if (n <= 0) return false
                p += n.toLong()
            }
            return true
        }

        private fun scanIsoBoxesChannel(
            ch: FileChannel,
            startPos: Long,
            endPos: Long,
            macSec: Long,
            isoNow: String,
            depth: Int,
            out: MutableList<BytePatch>
        ) {
            if (depth > 8) return
            var pos = startPos
            val hdr = ByteArray(8)
            val ext8 = ByteArray(8)
            val mini4 = ByteArray(4)
            while (pos + 8L <= endPos) {
                if (!readExactChannel(ch, pos, hdr)) break
                var boxSize = readUInt32BE(hdr, 0)
                val t0 = hdr[4].toInt() and 0xFF
                val t1 = hdr[5].toInt() and 0xFF
                val t2 = hdr[6].toInt() and 0xFF
                val t3 = hdr[7].toInt() and 0xFF
                val type = String(hdr, 4, 4, Charsets.ISO_8859_1)

                var headerLen = 8L
                if (boxSize == 1L) {
                    if (pos + 16L > endPos || !readExactChannel(ch, pos + 8L, ext8)) break
                    boxSize = ByteBuffer.wrap(ext8).long
                    headerLen = 16L
                } else if (boxSize == 0L) {
                    boxSize = endPos - pos
                }
                if (boxSize < headerLen || pos + boxSize > endPos) break

                val bodyStart = pos + headerLen
                val boxEnd = pos + boxSize

                when {
                    type == "moov" || type == "trak" || type == "mdia" || type == "udta" -> {
                        scanIsoBoxesChannel(ch, bodyStart, boxEnd, macSec, isoNow, depth + 1, out)
                    }
                    type == "mvhd" || type == "tkhd" || type == "mdhd" -> {
                        if (bodyStart + 12L <= boxEnd && readExactChannel(ch, bodyStart, mini4)) {
                            val ver = mini4[0].toInt() and 0xFF
                            if (ver == 0 && bodyStart + 12L <= boxEnd) {
                                val data = ByteBuffer.allocate(8)
                                    .putInt(macSec.toInt())
                                    .putInt(macSec.toInt())
                                    .array()
                                out.add(BytePatch(bodyStart + 4L, data))
                            } else if (ver == 1 && bodyStart + 20L <= boxEnd) {
                                val data = ByteBuffer.allocate(16)
                                    .putLong(macSec)
                                    .putLong(macSec)
                                    .array()
                                out.add(BytePatch(bodyStart + 4L, data))
                            }
                        }
                    }
                    t0 == 0xA9 && t1 == 'd'.code && t2 == 'a'.code && t3 == 'y'.code -> {
                        if (bodyStart + 4L < boxEnd && readExactChannel(ch, bodyStart, mini4)) {
                            val strLen = ((mini4[0].toInt() and 0xFF) shl 8) or (mini4[1].toInt() and 0xFF)
                            val strPos = bodyStart + 4L
                            if (strLen >= 10 && strPos + strLen <= boxEnd) {
                                val repBytes = isoNow.toByteArray(Charsets.US_ASCII)
                                val outBytes = ByteArray(strLen) { idx ->
                                    if (idx < repBytes.size) repBytes[idx] else ' '.code.toByte()
                                }
                                out.add(BytePatch(strPos, outBytes))
                            }
                        }
                    }
                }
                pos = boxEnd
            }
        }

        private fun stampExifDateInPlace(file: File, nowMs: Long) {
            runCatching {
                val nowDate = Date(nowMs)
                val localFmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(nowDate)
                val tzOffset = SimpleDateFormat("XXX", Locale.US).format(nowDate)
                val exif = ExifInterface(file.path)
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, localFmt)
                exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, localFmt)
                exif.setAttribute(ExifInterface.TAG_DATETIME, localFmt)
                exif.setAttribute("OffsetTime", tzOffset)
                exif.setAttribute("OffsetTimeOriginal", tzOffset)
                exif.setAttribute("OffsetTimeDigitized", tzOffset)
                if (exif.getAttribute(ExifInterface.TAG_GPS_DATESTAMP) != null ||
                    exif.getAttribute(ExifInterface.TAG_GPS_TIMESTAMP) != null
                ) {
                    val utcDate = SimpleDateFormat("yyyy:MM:dd", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }.format(nowDate)
                    val utcTime = SimpleDateFormat("HH:mm:ss", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }.format(nowDate)
                    exif.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, utcDate)
                    exif.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, utcTime)
                }
                exif.saveAttributes()
            }
        }

        private fun readUInt32BE(b: ByteArray, off: Int): Long =
            ((b[off].toLong() and 0xFFL) shl 24) or
                ((b[off + 1].toLong() and 0xFFL) shl 16) or
                ((b[off + 2].toLong() and 0xFFL) shl 8) or
                (b[off + 3].toLong() and 0xFFL)

        private fun formatHttpDate(ms: Long): String =
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }.format(Date(ms))

        fun mediaKindOfName(name: String): MediaKind? {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when (ext) {
                in MediaCategory.IMAGES.exts -> MediaKind.IMAGE
                in MediaCategory.VIDEOS.exts -> MediaKind.VIDEO
                in MediaCategory.AUDIO.exts -> MediaKind.AUDIO
                else -> null
            }
        }

        fun mimeTypeFor(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when (ext) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "bmp" -> "image/bmp"
                "heic" -> "image/heic"
                "heif" -> "image/heif"
                "mp4", "m4v" -> "video/mp4"
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "3gp" -> "video/3gpp"
                "avi" -> "video/x-msvideo"
                "mp3" -> "audio/mpeg"
                "m4a", "aac" -> "audio/mp4"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                "ogg", "opus" -> "audio/ogg"
                "pdf" -> "application/pdf"
                "txt", "md", "log", "csv" -> "text/plain; charset=utf-8"
                "json" -> "application/json; charset=utf-8"
                "xml" -> "application/xml; charset=utf-8"
                "zip" -> "application/zip"
                "apk" -> "application/vnd.android.package-archive"
                else -> "application/octet-stream"
            }
        }

        fun discoverLocalAddresses(): List<LocalNetAddr> {
            val result = ArrayList<LocalNetAddr>()
            val ifaces = try {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            } catch (_: Throwable) {
                emptyList()
            }
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase(Locale.ROOT)
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("pdp") || n.startsWith("dummy")) continue
                val addrs = ni.inetAddresses?.toList().orEmpty()
                for (a in addrs) {
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                        val ip = a.hostAddress ?: continue
                        val label = when {
                            n.startsWith("ap") || n.startsWith("swlan") || n.contains("hotspot") || n == "wlan1" -> "Điểm phát sóng ($n)"
                            n.startsWith("wlan") || n.startsWith("wifi") -> "Wi-Fi ($n)"
                            n.startsWith("rndis") || n.startsWith("usb") -> "Cáp USB ($n)"
                            else -> "Mạng nội bộ ($n)"
                        }
                        result.add(LocalNetAddr(n, ip, label))
                    }
                }
            }
            return result.distinctBy { it.ip }.sortedBy { item ->
                when {
                    item.label.startsWith("Điểm phát sóng") -> 0
                    item.label.startsWith("Wi-Fi") -> 1
                    item.label.startsWith("Cáp USB") -> 2
                    else -> 3
                }
            }
        }

        private fun sanitizeUploadFilename(raw: String): String {
            val tail = raw.substringAfterLast('/').substringAfterLast('\\')
            val cleaned = buildString(tail.length) {
                for (ch in tail) {
                    if (ch.code < 32 || ch in charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')) {
                        append('_')
                    } else {
                        append(ch)
                    }
                }
            }.replace("..", "_").trim().trimStart('.')
            val capped = if (cleaned.length > 180) {
                val dot = cleaned.lastIndexOf('.')
                if (dot in 1..(cleaned.length - 2) && cleaned.length - dot <= 12) {
                    val ext = cleaned.substring(dot)
                    cleaned.substring(0, (180 - ext.length).coerceAtLeast(1)) + ext
                } else {
                    cleaned.substring(0, 180)
                }
            } else {
                cleaned
            }
            return capped.ifEmpty { "nhan_${System.currentTimeMillis()}.bin" }
        }

        private fun sanitizeFilename(name: String): String =
            name.replace('/', '_')
                .replace('\\', '_')
                .replace('\r', '_')
                .replace('\n', '_')
                .replace('"', '_')
                .trim()
                .ifEmpty { "item" }

        private fun sanitizeAsciiFilename(name: String): String {
            val cleaned = sanitizeFilename(name).map { ch ->
                if (ch.code in 32..126 && ch != '"' && ch != '\\' && ch != ';') ch else '_'
            }.joinToString("")
            return cleaned.ifEmpty { "file" }
        }

        private fun uniqueZipName(used: MutableSet<String>, desired: String): String {
            if (used.add(desired)) return desired
            val isDir = desired.endsWith("/")
            val body = if (isDir) desired.removeSuffix("/") else desired
            val dot = if (isDir) -1 else body.lastIndexOf('.')
            val stem = if (dot > 0) body.substring(0, dot) else body
            val ext = if (dot > 0) body.substring(dot) else ""
            var i = 2
            while (true) {
                val cand = if (isDir) "${stem}_$i/" else "${stem}_$i$ext"
                if (used.add(cand)) return cand
                i++
            }
        }

        private fun escapeHtml(s: String): String = buildString(s.length) {
            for (c in s) {
                when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(c)
                }
            }
        }

        private fun escapeJson(s: String): String = buildString(s.length + 8) {
            for (c in s) {
                when (c) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 32) append(' ') else append(c)
                }
            }
        }
    }
}
