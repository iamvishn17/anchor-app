package com.anchor.app.data.local

import org.json.JSONArray
import org.json.JSONObject

/**
 * Edits one placement without dropping widgets or metadata owned by other platforms.
 */
internal object WidgetLayoutEditor {
    fun placements(payloadJson: String): List<String> {
        val widgets = runCatching { JSONObject(payloadJson).optJSONArray("widgets") }.getOrNull() ?: JSONArray()
        return (0 until widgets.length()).mapNotNull { index ->
            widgets.optJSONObject(index)?.let { item ->
                val app = item.optString("app")
                val widget = item.optString("widget")
                if (app.isNotBlank() && widget.isNotBlank()) "$app::$widget" else null
            }
        }
    }

    fun change(payloadJson: String, app: String, widget: String, add: Boolean): String {
        require(app.isNotBlank() && widget.isNotBlank())
        val payload = runCatching { JSONObject(payloadJson) }.getOrDefault(JSONObject())
        val existing = payload.optJSONArray("widgets") ?: JSONArray()
        val next = JSONArray()
        var found = false
        for (index in 0 until existing.length()) {
            val item = existing.opt(index)
            val matches = item is JSONObject &&
                item.optString("app") == app && item.optString("widget") == widget
            if (matches) {
                found = true
                if (!add) continue
            }
            next.put(item)
        }
        if (add && !found) next.put(JSONObject().put("app", app).put("widget", widget))
        payload.put("widgets", next)
        return payload.toString()
    }
}
