package dev.bosz.localfm

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PersistedWhitelistState(
    val items: List<WhitelistItem>,
    val excludedKeys: Set<String>,
    val inboxDir: File
)

object WhitelistStore {
    const val PREFS_NAME = "localfm_whitelist_v1"
    const val PREFS_REL_PATH = "shared_prefs/localfm_whitelist_v1.xml"
    private const val KEY_JSON = "state_json_v1"

    fun defaultInbox(rootLocalDir: File): File = File(rootLocalDir, "Download/LocalFM-Inbox")

    fun load(context: Context, rootLocalDir: File): PersistedWhitelistState {
        val defaultInbox = defaultInbox(rootLocalDir)
        val raw = try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_JSON, null)
        } catch (_: Exception) {
            null
        }
        if (raw.isNullOrBlank()) {
            return PersistedWhitelistState(emptyList(), emptySet(), defaultInbox)
        }
        return try {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<WhitelistItem>(arr.length())
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                when (it.optString("type")) {
                    "local" -> {
                        val p = it.optString("path", "")
                        if (p.isNotEmpty()) {
                            items.add(
                                WhitelistItem.Local(
                                    path = p,
                                    name = it.optString("name", File(p).name.ifEmpty { p }),
                                    isDir = it.optBoolean("isDir", false),
                                    size = it.optLong("size", 0L),
                                    lastModified = it.optLong("lastModified", 0L)
                                )
                            )
                        }
                    }
                    "saf" -> {
                        val uriStr = it.optString("treeUri", "")
                        val docId = it.optString("docId", "")
                        if (uriStr.isNotEmpty() && docId.isNotEmpty()) {
                            val tUri = Uri.parse(uriStr)
                            val itemUriStr = it.optString("itemUri", "")
                            val iUri = if (itemUriStr.isNotEmpty()) {
                                Uri.parse(itemUriStr)
                            } else {
                                android.provider.DocumentsContract.buildDocumentUriUsingTree(tUri, docId)
                            }
                            items.add(
                                WhitelistItem.Saf(
                                    treeUri = tUri,
                                    item = SafItem(
                                        docId = docId,
                                        uri = iUri,
                                        name = it.optString("name", docId),
                                        mimeType = it.optString("mimeType", "application/octet-stream"),
                                        isDir = it.optBoolean("isDir", false),
                                        size = it.optLong("size", 0L),
                                        lastModified = it.optLong("lastModified", 0L),
                                        parentDocumentId = it.optString("parentDocumentId", "").takeIf { parent -> parent.isNotEmpty() }
                                    )
                                )
                            )
                        }
                    }
                    "deep" -> {
                        val p = it.optString("path", "")
                        if (p.isNotEmpty()) {
                            items.add(
                                WhitelistItem.Deep(
                                    path = p,
                                    name = it.optString("name", File(p).name.ifEmpty { p }),
                                    isDir = it.optBoolean("isDir", false),
                                    size = it.optLong("size", 0L),
                                    lastModified = it.optLong("lastModified", 0L)
                                )
                            )
                        }
                    }
                }
            }

            val exArr = obj.optJSONArray("excludedKeys") ?: JSONArray()
            val excluded = LinkedHashSet<String>(exArr.length())
            for (i in 0 until exArr.length()) {
                val k = exArr.optString(i, "")
                if (k.isNotEmpty()) excluded.add(k)
            }

            val inboxPath = obj.optString("inboxDir", "").trim()
            val inbox = if (inboxPath.isNotEmpty()) File(inboxPath) else defaultInbox

            PersistedWhitelistState(items = items, excludedKeys = excluded, inboxDir = inbox)
        } catch (_: Exception) {
            PersistedWhitelistState(emptyList(), emptySet(), defaultInbox)
        }
    }

    fun save(
        context: Context,
        items: List<WhitelistItem>,
        excludedKeys: Set<String>,
        inboxDir: File
    ) {
        try {
            val arr = JSONArray()
            for (item in items) {
                val o = JSONObject()
                when (item) {
                    is WhitelistItem.Local -> {
                        o.put("type", "local")
                        o.put("path", item.path)
                        o.put("name", item.name)
                        o.put("isDir", item.isDir)
                        o.put("size", item.size)
                        o.put("lastModified", item.lastModified)
                    }
                    is WhitelistItem.Saf -> {
                        o.put("type", "saf")
                        o.put("treeUri", item.treeUri.toString())
                        o.put("docId", item.item.docId)
                        o.put("itemUri", item.item.uri.toString())
                        o.put("name", item.item.name)
                        o.put("mimeType", item.item.mimeType)
                        o.put("isDir", item.item.isDir)
                        o.put("size", item.item.size)
                        o.put("lastModified", item.item.lastModified)
                        item.item.parentDocumentId?.let { o.put("parentDocumentId", it) }
                    }
                    is WhitelistItem.Deep -> {
                        o.put("type", "deep")
                        o.put("path", item.path)
                        o.put("name", item.name)
                        o.put("isDir", item.isDir)
                        o.put("size", item.size)
                        o.put("lastModified", item.lastModified)
                    }
                }
                arr.put(o)
            }
            val exArr = JSONArray()
            for (k in excludedKeys) exArr.put(k)

            val rootObj = JSONObject()
                .put("items", arr)
                .put("excludedKeys", exArr)
                .put("inboxDir", inboxDir.path)

            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_JSON, rootObj.toString())
                .commit()
        } catch (_: Exception) {
        }
    }
}
