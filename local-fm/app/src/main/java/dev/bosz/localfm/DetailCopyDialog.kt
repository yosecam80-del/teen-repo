package dev.bosz.localfm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class DetailCopyField(
    val label: String,
    val value: String,
    val mono: Boolean = false
)

fun copyPlainText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Đã chép $label", Toast.LENGTH_SHORT).show()
}

/**
 * Khung cuon doc dung chung cho hop thoai menu 3 cham & chi tiet:
 * tu gioi han chieu cao va ve thanh truot (scrollbar) o mep phai khi noi dung tran khung nhin.
 */
@Composable
fun ScrollableDialogColumn(
    maxHeight: Dp = 420.dp,
    spacedBy: Dp = 6.dp,
    trackColor: Color = FmTheme.c.border,
    thumbColor: Color = FmTheme.c.accent,
    content: @Composable ColumnScope.() -> Unit
) {
    val scrollState = rememberScrollState()
    val hasOverflow = scrollState.maxValue > 0
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .drawWithContent {
                drawContent()
                val maxVal = scrollState.maxValue
                if (maxVal > 0 && size.height > 0f) {
                    val barW = 4.dp.toPx()
                    val padV = 4.dp.toPx()
                    val trackH = (size.height - padV * 2f).coerceAtLeast(1f)
                    val totalContentH = size.height + maxVal.toFloat()
                    val thumbH = (trackH * (size.height / totalContentH))
                        .coerceIn(28.dp.toPx().coerceAtMost(trackH), trackH)
                    val ratio = (scrollState.value.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    val thumbY = padV + (trackH - thumbH) * ratio
                    val barX = size.width - barW - 1.dp.toPx()
                    val r = CornerRadius(barW / 2f, barW / 2f)
                    drawRoundRect(
                        color = trackColor.copy(alpha = 0.65f),
                        topLeft = Offset(barX, padV),
                        size = Size(barW, trackH),
                        cornerRadius = r
                    )
                    drawRoundRect(
                        color = thumbColor.copy(alpha = 0.92f),
                        topLeft = Offset(barX, thumbY),
                        size = Size(barW, thumbH),
                        cornerRadius = r
                    )
                }
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(end = if (hasOverflow) 10.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(spacedBy),
            content = content
        )
    }
}

@Composable
fun ItemDetailCopyDialog(
    title: String,
    fields: List<DetailCopyField>,
    onCopyItem: (() -> Unit)? = null,
    onMoveItem: (() -> Unit)? = null,
    containerColor: Color = FmTheme.c.surface,
    accentColor: Color = FmTheme.c.accent,
    textMainColor: Color = FmTheme.c.textMain,
    textSubColor: Color = FmTheme.c.textSub,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var copiedHint by remember { mutableStateOf<String?>(null) }

    val fullText = remember(fields) {
        fields.joinToString("\n") { "${it.label}: ${it.value}" }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = containerColor,
        titleContentColor = textMainColor,
        textContentColor = textMainColor,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = textMainColor)
                if (copiedHint != null) {
                    Text(
                        text = copiedHint!!,
                        fontSize = 10.5.sp,
                        color = Color(0xFF34D399),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        text = {
            ScrollableDialogColumn(
                maxHeight = 420.dp,
                spacedBy = 6.dp,
                thumbColor = accentColor
            ) {
                fields.forEach { f ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(FmTheme.c.surfaceElevated)
                            .border(0.7.dp, FmTheme.c.border, RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = f.label,
                                fontSize = 10.5.sp,
                                color = accentColor,
                                fontWeight = FontWeight.Bold
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Color(0xFF1E293B))
                                    .border(0.6.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(5.dp))
                                    .clickable {
                                        copyPlainText(context, f.label, f.value)
                                        copiedHint = "✓ Đã chép: ${f.label}"
                                    }
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Chép",
                                    fontSize = 10.sp,
                                    color = accentColor,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Text(
                            text = f.value,
                            fontSize = if (f.mono) 10.5.sp else 11.5.sp,
                            fontFamily = if (f.mono) FontFamily.Monospace else FontFamily.Default,
                            color = if (f.mono) textMainColor else Color(0xFFE2E8F0)
                        )
                    }
                }

                if (onCopyItem != null || onMoveItem != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(FmTheme.c.surfaceElevated)
                            .border(0.7.dp, FmTheme.c.border, RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Chuyển tệp đang xem",
                            fontSize = 11.5.sp,
                            color = accentColor,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Đưa tệp gốc vào khay chuyển; chọn thư mục đích ở Duyệt rồi bấm Dán.",
                            fontSize = 10.5.sp,
                            color = textSubColor
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            onCopyItem?.let { action ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(FmTheme.c.selectionBg)
                                        .border(0.8.dp, accentColor, RoundedCornerShape(7.dp))
                                        .clickable(onClick = action)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "Chép",
                                        color = Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            onMoveItem?.let { action ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(Color(0xFF1E293B))
                                        .border(0.8.dp, accentColor.copy(alpha = 0.7f), RoundedCornerShape(7.dp))
                                        .clickable(onClick = action)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "Dời",
                                        color = accentColor,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(FmTheme.c.selectionBg)
                    .border(0.8.dp, accentColor, RoundedCornerShape(7.dp))
                    .clickable {
                        copyPlainText(context, "toàn bộ thông tin", fullText)
                        copiedHint = "✓ Đã chép toàn bộ (${fields.size} mục)"
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "📋 Chép toàn bộ",
                    fontSize = 11.5.sp,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Đóng", color = textSubColor)
            }
        }
    )
}
