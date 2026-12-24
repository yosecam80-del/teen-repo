package dev.bosz.localfm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class TransferTaskState(val label: String) {
    RUNNING("Đang chạy"),
    CANCELLING("Đang hủy"),
    SUCCESS("Thành công"),
    PARTIAL("Một phần"),
    FAILED("Lỗi / gián đoạn"),
    CANCELLED("Đã hủy")
}

data class TransferTaskRecord(
    val id: String,
    val title: String,
    val destination: String,
    val state: TransferTaskState,
    val startedAt: Long,
    val finishedAt: Long,
    val doneItems: Int,
    val totalItems: Int,
    val successCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val processedUnits: Int,
    val elapsedMs: Long,
    val message: String
)

data class TransferHistoryResult(
    val records: List<TransferTaskRecord>,
    val error: String? = null
)

object TransferHistoryStore {
    private const val PERSIST_ERROR =
        "Không lưu được lịch sử tác vụ. Danh sách đang hiển thị có thể chưa được lưu bền vững."

    private const val PREFS_NAME = "localfm_transfer_history_v1"
    private const val KEY_JSON = "history_json_v1"
    private const val MAX_RECORDS = 50
    private val lock = Any()

    fun load(context: Context): TransferHistoryResult = synchronized(lock) {
        val rows = read(context)
        val now = System.currentTimeMillis()
        val recovered = rows.map { row ->
            if (row.state == TransferTaskState.RUNNING ||
                row.state == TransferTaskState.CANCELLING
            ) {
                row.copy(
                    state = TransferTaskState.FAILED,
                    finishedAt = now,
                    message = "Tiến trình kết thúc khi tác vụ chưa ghi nhận kết quả. " +
                        "Kiểm tra nguồn và đích trước khi thao tác lại."
                )
            } else {
                row
            }
        }
        val sorted = recovered.sortedByDescending { it.startedAt }
        if (recovered != rows && !persist(context, recovered)) {
            TransferHistoryResult(sorted, PERSIST_ERROR)
        } else {
            TransferHistoryResult(sorted)
        }
    }

    fun start(context: Context, taskId: String): TransferHistoryResult =
        synchronized(lock) {
            val rows = read(context)
            val entry = TransferTaskRecord(
                id = taskId,
                title = "Đang chuẩn bị",
                destination = "",
                state = TransferTaskState.RUNNING,
                startedAt = System.currentTimeMillis(),
                finishedAt = 0L,
                doneItems = 0,
                totalItems = 0,
                successCount = 0,
                skippedCount = 0,
                failedCount = 0,
                processedUnits = 0,
                elapsedMs = 0L,
                message = "Đang chuẩn bị tác vụ."
            )
            val next = (listOf(entry) + rows.filterNot { it.id == taskId })
                .take(MAX_RECORDS)
            if (persist(context, next)) {
                TransferHistoryResult(next)
            } else {
                TransferHistoryResult(rows, PERSIST_ERROR)
            }
        }

    fun markCancelling(
        context: Context,
        taskId: String
    ): TransferHistoryResult = synchronized(lock) {
        val rows = read(context)
        val next = rows.map { row ->
            if (row.id == taskId && row.state == TransferTaskState.RUNNING) {
                row.copy(
                    state = TransferTaskState.CANCELLING,
                    message = "Đang gửi yêu cầu hủy."
                )
            } else row
        }
        if (persist(context, next)) {
            TransferHistoryResult(next)
        } else {
            TransferHistoryResult(rows, PERSIST_ERROR)
        }
    }

    fun complete(
        context: Context,
        taskId: String,
        progress: TransferProgress?,
        summary: TransferSummary
    ): TransferHistoryResult = synchronized(lock) {
        val rows = read(context)
        val now = System.currentTimeMillis()
        val base = rows.firstOrNull { it.id == taskId } ?: TransferTaskRecord(
            id = taskId,
            title = "Chuyển dữ liệu",
            destination = "",
            state = TransferTaskState.RUNNING,
            startedAt = now - summary.elapsedMs,
            finishedAt = 0L,
            doneItems = 0,
            totalItems = 0,
            successCount = 0,
            skippedCount = 0,
            failedCount = 0,
            processedUnits = 0,
            elapsedMs = 0L,
            message = ""
        )

        val finalState = when {
            summary.cancelled -> TransferTaskState.CANCELLED
            summary.fail > 0 && summary.ok == 0 -> TransferTaskState.FAILED
            summary.fail > 0 || summary.skipped > 0 -> TransferTaskState.PARTIAL
            else -> TransferTaskState.SUCCESS
        }

        val title = progress?.kind?.let {
            when (it) {
                TransferKind.COPY -> "Sao chép"
                TransferKind.MOVE -> "Di chuyển"
                TransferKind.DELETE -> "Xóa"
            }
        } ?: base.title

        val total = maxOf(
            progress?.totalItems ?: 0,
            summary.ok + summary.skipped + summary.fail
        )
        val done = maxOf(
            progress?.doneItems ?: 0,
            summary.processedUnits
        )

        val message = when {
            summary.cancelled ->
                "Đã hủy; kiểm tra các mục đã xử lý trước khi thao tác lại."
            summary.fail > 0 ->
                "Có mục lỗi; chi tiết thuộc báo cáo lỗi riêng."
            summary.skipped > 0 ->
                "Một số mục đã được bỏ qua theo kết quả engine."
            else -> "Hoàn tất."
        }

        val completed = base.copy(
            title = title,
            destination = progress?.destLabel
                ?.takeIf { it.isNotBlank() } ?: base.destination,
            state = finalState,
            finishedAt = now,
            doneItems = done,
            totalItems = total,
            successCount = summary.ok,
            skippedCount = summary.skipped,
            failedCount = summary.fail,
            processedUnits = summary.processedUnits,
            elapsedMs = summary.elapsedMs,
            message = message
        )

        val next = (listOf(completed) + rows.filterNot { it.id == taskId })
            .sortedByDescending { it.startedAt }
            .take(MAX_RECORDS)
        if (persist(context, next)) {
            TransferHistoryResult(next)
        } else {
            TransferHistoryResult(rows, PERSIST_ERROR)
        }
    }

    private fun read(context: Context): List<TransferTaskRecord> = runCatching {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_JSON, null)

        if (raw.isNullOrBlank()) {
            return@runCatching emptyList<TransferTaskRecord>()
        }

        val array = JSONArray(raw)
        val rows = ArrayList<TransferTaskRecord>(array.length())

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id", "")
            if (id.isBlank()) continue

            val state = runCatching {
                TransferTaskState.valueOf(
                    item.optString("state", TransferTaskState.FAILED.name)
                )
            }.getOrDefault(TransferTaskState.FAILED)

            rows.add(
                TransferTaskRecord(
                    id = id,
                    title = item.optString("title", "Chuyển dữ liệu"),
                    destination = item.optString("destination", ""),
                    state = state,
                    startedAt = item.optLong("startedAt", 0L),
                    finishedAt = item.optLong("finishedAt", 0L),
                    doneItems = item.optInt("doneItems", 0),
                    totalItems = item.optInt("totalItems", 0),
                    successCount = item.optInt("successCount", 0),
                    skippedCount = item.optInt("skippedCount", 0),
                    failedCount = item.optInt("failedCount", 0),
                    processedUnits = item.optInt("processedUnits", 0),
                    elapsedMs = item.optLong("elapsedMs", 0L),
                    message = item.optString("message", "")
                )
            )
        }
        rows.sortedByDescending { it.startedAt }
    }.getOrDefault(emptyList())

    private fun persist(
        context: Context,
        rows: List<TransferTaskRecord>
    ): Boolean {
        val array = JSONArray()
        rows.take(MAX_RECORDS).forEach { row ->
            array.put(
                JSONObject()
                    .put("id", row.id)
                    .put("title", row.title)
                    .put("destination", row.destination)
                    .put("state", row.state.name)
                    .put("startedAt", row.startedAt)
                    .put("finishedAt", row.finishedAt)
                    .put("doneItems", row.doneItems)
                    .put("totalItems", row.totalItems)
                    .put("successCount", row.successCount)
                    .put("skippedCount", row.skippedCount)
                    .put("failedCount", row.failedCount)
                    .put("processedUnits", row.processedUnits)
                    .put("elapsedMs", row.elapsedMs)
                    .put("message", row.message)
            )
        }

        return runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_JSON, array.toString())
                .commit()
        }.getOrDefault(false)
    }
}
