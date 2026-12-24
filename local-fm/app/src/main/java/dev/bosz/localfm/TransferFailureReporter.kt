package dev.bosz.localfm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TransferFailureReporter {
    private const val CHANNEL_ID = "localfm_transfer_reports"
    private const val NOTIFICATION_ID = 4907

    fun publish(
        context: Context,
        mode: ClipboardMode,
        destination: String,
        summary: TransferSummary,
        items: List<ClipboardItem>
    ) {
        if (summary.fail <= 0) return

        val app = context.applicationContext
        val reportDir = File(app.cacheDir, "transfer-reports")
        if (!reportDir.exists() && !reportDir.mkdirs()) {
            Toast.makeText(app, "Không tạo được thư mục báo cáo lỗi", Toast.LENGTH_LONG).show()
            return
        }

        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val reportFile = File(
            reportDir,
            "transfer-failure-$stamp-${android.os.Process.myPid()}.txt"
        )
        val stagingFile = File(reportDir, ".${reportFile.name}.part")

        val content = buildString {
            appendLine("LOCAL FM — BÁO CÁO LỖI CHUYỂN TỆP")
            appendLine("Thời gian: $stamp")
            appendLine("Mode: $mode")
            appendLine("Destination: $destination")
            appendLine("Thành công: ${summary.ok}")
            appendLine("Skipped: ${summary.skipped}")
            appendLine("Thất bại: ${summary.fail}")
            appendLine("Đã hủy: ${summary.cancelled}")
            appendLine("Processed units: ${summary.processedUnits}")
            appendLine("Elapsed ms: ${summary.elapsedMs}")
            appendLine("Lỗi đầu tiên: ${summary.firstErr}")
            appendLine()
            appendLine("SOURCE ITEMS")
            items.forEachIndexed { index, item ->
                appendLine("${index + 1}. ${item.name}")
                appendLine("   key=${item.key}")
            }
        }

        try {
            FileOutputStream(stagingFile).use { stream ->
                stream.write(content.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            if (!stagingFile.renameTo(reportFile)) {
                error("Không thể chốt file báo cáo")
            }
        } catch (e: Exception) {
            stagingFile.delete()
            Toast.makeText(
                app,
                "Không ghi được báo cáo lỗi: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        try {
            val uri = FileProvider.getUriForFile(
                app,
                "${app.packageName}.fileprovider",
                reportFile
            )

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Local FM — báo cáo lỗi chuyển tệp")
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(
                    app.contentResolver,
                    "Báo cáo lỗi chuyển tệp Local FM",
                    uri
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            val chooser = Intent.createChooser(
                sendIntent,
                "Chia sẻ báo cáo lỗi Local FM"
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            val pendingIntent = PendingIntent.getActivity(
                app,
                (System.currentTimeMillis() and 0x7fffffff).toInt(),
                chooser,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val manager = app.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Báo cáo lỗi chuyển tệp",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }

            if (NotificationManagerCompat.from(app).areNotificationsEnabled()) {
                val notification = NotificationCompat.Builder(app, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("Local FM: chuyển tệp gặp lỗi")
                    .setContentText("${summary.fail} mục lỗi — chạm để chia sẻ báo cáo")
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)
                    .build()

                NotificationManagerCompat.from(app).notify(
                    NOTIFICATION_ID,
                    notification
                )
            } else {
                app.startActivity(chooser)
            }
        } catch (e: Exception) {
            Toast.makeText(
                app,
                "Đã lưu báo cáo lỗi nhưng không mở được chia sẻ: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
