package dev.bosz.localfm

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PermissionDashboardScreen(
    modifier: Modifier = Modifier,
    hasStoragePerm: Boolean,
    termuxTreeUri: Uri?,
    termuxRunPermissionGranted: Boolean,
    termuxProbeStatus: String,
    onRequestStorage: () -> Unit,
    onConnectSaf: () -> Unit,
    onRequestRunPermission: () -> Unit,
    onProbeRunCommand: () -> Unit,
    onOpenTermuxSettings: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenLocalAppSettings: () -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val safGranted = remember(termuxTreeUri) {
        termuxTreeUri != null && context.contentResolver.persistedUriPermissions.any {
            it.uri == termuxTreeUri && it.isReadPermission && it.isWritePermission
        }
    }
    val probePass = termuxProbeStatus == "PASS"
    val probePending = termuxProbeStatus == "PENDING"
    val probeBlocked = termuxProbeStatus.startsWith("BLOCKED")
    val probeFailed = termuxProbeStatus.startsWith("FAILED")
    val probeDetail = when {
        probePass -> "Termux đã nhận và thực thi lệnh kiểm tra vô hại."
        probePending -> "Đã gửi yêu cầu. Đợi Termux trả kết quả."
        probeBlocked -> "Termux từ chối yêu cầu. Kiểm tra allow-external-apps trong termux.properties."
        probeFailed -> termuxProbeStatus.substringAfter(": ", termuxProbeStatus)
        else -> "Chưa kiểm tra. Không thể kết luận allow-external-apps chỉ bằng quyền Android."
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(FmTheme.c.bg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("🔐 Quyền & kết nối", color = FmTheme.c.textMain, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("Trạng thái được đọc từ Android và kết quả kiểm tra thực tế.", color = FmTheme.c.textSub, fontSize = 11.sp)
            }
            TextButton(onClick = onBack) { Text("Đóng") }
        }

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            PermissionStatusCard(
                title = "LOCAL · Quyền truy cập mọi tệp",
                status = if (hasStoragePerm) "ĐÃ CẤP" else "CHƯA CẤP",
                statusColor = if (hasStoragePerm) Color(0xFF34D399) else Color(0xFFF87171),
                detail = "Quyền truy cập bộ nhớ dùng chung Android. Đây là quyền riêng của Local FM, không thay thế SAF hoặc RUN_COMMAND.",
                actionLabel = if (hasStoragePerm) "Mở cài đặt quyền" else "Xin quyền bộ nhớ",
                onAction = onRequestStorage
            )

            PermissionStatusCard(
                title = "TERMUX · Cây SAF",
                status = if (safGranted) "ĐÃ CẤP" else "CHƯA CÓ QUYỀN HỢP LỆ",
                statusColor = if (safGranted) Color(0xFF34D399) else Color(0xFFF87171),
                detail = if (safGranted)
                    "Ứng dụng còn persisted quyền đọc và ghi trên tree URI đã chọn."
                else
                    "Chọn lại thư mục gốc Termux bằng DocumentsProvider. Quyền SAF độc lập với All Files Access.",
                actionLabel = if (safGranted) "Đổi / cấp lại thư mục" else "Chọn thư mục Termux",
                onAction = onConnectSaf
            )

            PermissionStatusCard(
                title = "TERMUX · RUN_COMMAND",
                status = if (termuxRunPermissionGranted) "ĐÃ CẤP" else "CHƯA CẤP",
                statusColor = if (termuxRunPermissionGranted) Color(0xFF34D399) else Color(0xFFF87171),
                detail = "Cho phép Local FM gửi lệnh chạy trong môi trường Termux. Chỉ cấp cho ứng dụng mà mày tin cậy.",
                actionLabel = if (termuxRunPermissionGranted) "Mở cài đặt Local FM" else "Xin quyền RUN_COMMAND",
                onAction = if (termuxRunPermissionGranted) onOpenLocalAppSettings else onRequestRunPermission
            )

            PermissionStatusCard(
                title = "TERMUX · allow-external-apps",
                status = when {
                    probePass -> "XANH · HOẠT ĐỘNG"
                    probePending -> "ĐANG KIỂM TRA"
                    probeBlocked -> "BỊ TERMUX CHẶN"
                    probeFailed -> "KIỂM TRA LỖI"
                    else -> "CHƯA XÁC MINH"
                },
                statusColor = when {
                    probePass -> Color(0xFF34D399)
                    probePending -> Color(0xFFFBBF24)
                    probeBlocked || probeFailed -> Color(0xFFF87171)
                    else -> Color(0xFFFBBF24)
                },
                detail = probeDetail,
                actionLabel = if (probePending) "Đang chờ kết quả…" else "Kiểm tra bằng lệnh an toàn",
                onAction = onProbeRunCommand,
                enabled = termuxRunPermissionGranted && !probePending
            )

            if (!probePass) {
                Card(colors = CardDefaults.cardColors(containerColor = FmTheme.c.surface)) {
                    Column(
                        modifier = Modifier.padding(13.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Text("Nếu Termux chặn lệnh RUN_COMMAND", color = FmTheme.c.textMain, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Trong Termux, mở ~/.termux/termux.properties và đặt:\nallow-external-apps = true\nSau đó chạy termux-reload-settings hoặc khởi động lại Termux.",
                            color = FmTheme.c.textSub,
                            fontSize = 12.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenTermuxApp) { Text("Mở Termux") }
                            TextButton(onClick = onOpenTermuxSettings) { Text("Cài đặt Termux") }
                        }
                    }
                }
            }

            Text(
                "Không có quyền nào được tự bật ngầm. Nút kiểm tra chỉ chạy printf để xác minh đường RUN_COMMAND; không ghi hoặc xóa dữ liệu.",
                color = FmTheme.c.textSub,
                fontSize = 11.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = onRefresh) { Text("↻ Làm mới trạng thái") }
        }
    }
}

@Composable
private fun PermissionStatusCard(
    title: String,
    status: String,
    statusColor: Color,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit,
    enabled: Boolean = true
) {
    Card(colors = CardDefaults.cardColors(containerColor = FmTheme.c.surface)) {
        Column(
            modifier = Modifier.padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Text(title, color = FmTheme.c.textMain, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(status, color = statusColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Text(detail, color = FmTheme.c.textSub, fontSize = 11.sp)
            Button(
                onClick = onAction,
                enabled = enabled,
                colors = ButtonDefaults.buttonColors(containerColor = FmTheme.c.accent)
            ) {
                Text(actionLabel, color = FmTheme.c.bg, fontSize = 12.sp)
            }
        }
    }
}
