package dev.bosz.localfm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class RecentHomeItem(
    val zone: MediaZone,
    val type: String,
    val name: String,
    val path: String,
    val uri: String? = null,
    val treeUri: String? = null,
    val parentDocumentId: String? = null,
    val size: Long = 0L,
    val modifiedAt: Long = 0L,
    val openedAt: Long = System.currentTimeMillis()
) {
    val key: String
        get() = listOf(
            zone.name,
            treeUri.orEmpty(),
            parentDocumentId.orEmpty(),
            uri ?: path,
            type
        ).joinToString("|")
}

data class HomeActivityItem(
    val timestamp: Long,
    val title: String,
    val detail: String
)

object RecentHomeStore {
    private const val PREFS = "localfm_home_recent_v1"
    private const val KEY = "recent_items_v1"
    private const val LIMIT = 16
    private val lock = Any()

    fun load(context: Context): List<RecentHomeItem> = synchronized(lock) {
        read(context)
    }

    fun record(context: Context, item: RecentHomeItem): Boolean = synchronized(lock) {
        val nextItem = item.copy(openedAt = System.currentTimeMillis())
        val rows = read(context)
        val next = (listOf(nextItem) + rows.filterNot { it.key == nextItem.key })
            .take(LIMIT)
        persist(context, next)
    }

    private fun read(context: Context): List<RecentHomeItem> = runCatching {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        val rows = ArrayList<RecentHomeItem>()
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val zone = runCatching {
                MediaZone.valueOf(row.optString("zone"))
            }.getOrNull() ?: continue
            val type = row.optString("type")
            if (type != "MEDIA" && type != "DOCUMENT") continue
            val name = row.optString("name")
            if (name.isBlank()) continue
            rows.add(
                RecentHomeItem(
                    zone = zone,
                    type = type,
                    name = name,
                    path = row.optString("path"),
                    uri = row.optString("uri").takeIf { it.isNotBlank() && it != "null" },
                    treeUri = row.optString("treeUri").takeIf { it.isNotBlank() && it != "null" },
                    parentDocumentId = row.optString("parentDocumentId")
                        .takeIf { it.isNotBlank() && it != "null" },
                    size = row.optLong("size", 0L),
                    modifiedAt = row.optLong("modifiedAt", 0L),
                    openedAt = row.optLong("openedAt", 0L)
                )
            )
        }
        rows.sortedByDescending { it.openedAt }.take(LIMIT)
    }.getOrDefault(emptyList())

    private fun persist(context: Context, rows: List<RecentHomeItem>): Boolean {
        val array = JSONArray()
        rows.take(LIMIT).forEach { item ->
            array.put(
                JSONObject()
                    .put("zone", item.zone.name)
                    .put("type", item.type)
                    .put("name", item.name)
                    .put("path", item.path)
                    .put("uri", item.uri)
                    .put("treeUri", item.treeUri)
                    .put("parentDocumentId", item.parentDocumentId)
                    .put("size", item.size)
                    .put("modifiedAt", item.modifiedAt)
                    .put("openedAt", item.openedAt)
            )
        }
        return runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY, array.toString())
                .commit()
        }.getOrDefault(false)
    }
}
