package dev.bosz.localfm

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

internal object TermuxSafDeleteBridge {
    private const val TERMUX_PACKAGE = "com.termux"
    private const val TERMUX_RUN_SERVICE = "com.termux.app.RunCommandService"
    private const val TERMUX_ACTION_RUN = "com.termux.RUN_COMMAND"
    private const val TERMUX_PERMISSION_RUN = "com.termux.permission.RUN_COMMAND"

    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val TERMUX_HOME = "/data/data/com.termux/files/home"
    private const val TERMUX_SCRIPT =
        "/data/data/com.termux/files/home/teen-repo/local-fm/scripts/termux-saf-delete.sh"

    private const val EXTRA_REQUEST_ID = "dev.bosz.localfm.termux_saf_request_id"
    private const val RESULT_BUNDLE_KEY = "result"
    private const val RESULT_STDOUT_KEY = "stdout"
    private const val RESULT_STDERR_KEY = "stderr"
    private const val RESULT_EXIT_CODE_KEY = "exitCode"
    private const val RESULT_ERR_KEY = "err"
    private const val RESULT_ERRMSG_KEY = "errmsg"

    private const val RESULT_OK_MARKER = "LOCALFM_SAF_DELETE=OK"
    private const val TIMEOUT_SECONDS = 300L

    private val requestSequence = AtomicInteger(1000)
    private val pending =
        ConcurrentHashMap<Int, CompletableFuture<Bundle>>()

    fun delete(
        context: Context,
        documentId: String,
        parentDocumentId: String
    ): Result<Unit> = runCatching {
        require(documentId.isNotBlank()) { "Thiếu Termux document ID" }
        require(parentDocumentId.isNotBlank()) { "Thiếu Termux parent document ID" }

        val appContext = context.applicationContext
        if (appContext.checkSelfPermission(TERMUX_PERMISSION_RUN) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException(
                "Local FM chưa được cấp quyền RUN_COMMAND của Termux"
            )
        }

        val requestId = requestSequence.getAndIncrement()
        val future = CompletableFuture<Bundle>()
        check(pending.putIfAbsent(requestId, future) == null) {
            "Trùng mã yêu cầu Termux SAF"
        }

        var resultPendingIntent: PendingIntent? = null
        try {
            val callbackIntent = Intent(
                appContext,
                TermuxSafDeleteResultReceiver::class.java
            ).apply {
                action = "dev.bosz.localfm.TERMUX_SAF_DELETE_RESULT.$requestId"
                putExtra(EXTRA_REQUEST_ID, requestId)
            }

            val pendingFlags = PendingIntent.FLAG_ONE_SHOT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_MUTABLE
                } else {
                    0
                }

            resultPendingIntent = PendingIntent.getBroadcast(
                appContext,
                requestId,
                callbackIntent,
                pendingFlags
            )

            val commandIntent = Intent(TERMUX_ACTION_RUN).apply {
                setClassName(TERMUX_PACKAGE, TERMUX_RUN_SERVICE)
                putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
                putExtra(
                    "com.termux.RUN_COMMAND_ARGUMENTS",
                    arrayOf(TERMUX_SCRIPT, documentId, parentDocumentId)
                )
                putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", resultPendingIntent)
                putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "Local FM SAF CUT")
                putExtra(
                    "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION",
                    "Xóa nguồn SAF trong Termux sau khi chuyển dữ liệu"
                )
            }

            val started = appContext.startService(commandIntent)
            check(started != null) {
                "Termux không nhận được yêu cầu RUN_COMMAND"
            }

            val result = try {
                future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (timeout: TimeoutException) {
                throw IllegalStateException(
                    "Termux không trả kết quả sau ${TIMEOUT_SECONDS}s; " +
                        "trạng thái nguồn chưa xác định, kiểm tra nguồn và đích trước khi thử lại",
                    timeout
                )
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException(
                    "Luồng chờ kết quả xóa Termux bị gián đoạn; trạng thái nguồn chưa xác định",
                    interrupted
                )
            }

            val termuxError = result.getInt(RESULT_ERR_KEY, Int.MIN_VALUE)
            if (termuxError != Activity.RESULT_OK) {
                val detail = result.getString(RESULT_ERRMSG_KEY).orEmpty()
                throw IllegalStateException(
                    "Termux RUN_COMMAND lỗi nội bộ: " +
                        detail.ifBlank { "err=$termuxError" }
                )
            }

            val exitCode = result.getInt(RESULT_EXIT_CODE_KEY, Int.MIN_VALUE)
            val stdout = result.getString(RESULT_STDOUT_KEY).orEmpty()
            val stderr = result.getString(RESULT_STDERR_KEY).orEmpty()

            if (exitCode != 0) {
                throw IllegalStateException(
                    "Script xóa Termux thất bại: exitCode=$exitCode; " +
                        stderr.ifBlank { stdout }.take(1800)
                )
            }

            if (stdout.lineSequence().none { it.trim() == RESULT_OK_MARKER }) {
                throw IllegalStateException(
                    "Termux trả exitCode=0 nhưng thiếu xác nhận xóa nguồn"
                )
            }
        } finally {
            pending.remove(requestId)
            resultPendingIntent?.cancel()
        }
    }

    internal fun acceptResult(requestId: Int, result: Bundle?) {
        val future = pending.remove(requestId) ?: return
        if (result == null) {
            future.completeExceptionally(
                IllegalStateException("Termux không gửi result bundle")
            )
        } else {
            future.complete(result)
        }
    }
}

class TermuxSafDeleteResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return

        val requestId = intent.getIntExtra(
            "dev.bosz.localfm.termux_saf_request_id",
            -1
        )
        if (requestId < 0) return

        val result = intent.getBundleExtra("result")
        TermuxSafDeleteBridge.acceptResult(requestId, result)
    }
}
