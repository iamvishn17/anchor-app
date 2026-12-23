package com.anchor.app.runtime

import androidx.activity.compose.BackHandler

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.content.Context
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.RecordEntity
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Declarative ANCHOR Compose Schema 2 host.
 *
 * The host deliberately executes no package-supplied code. It reads android/app.json,
 * validates the runtime contract and renders supported nodes using native Compose.
 */
data class AncAppDefinition(
    val appId: String,
    val recordType: String,
    val screens: List<JSONObject>,
    val widgets: List<JSONObject>,
    val raw: JSONObject
)

object AncDefinitionLoader {
    fun load(context: Context, appId: String, version: String): AncAppDefinition {
        val file = File(context.filesDir, "extensions/$appId/$version/android/app.json")
        require(file.isFile) { "Android app descriptor is missing." }
        val json = JSONObject(file.readText())
        require(json.optString("runtime") == "anchor.compose-schema.v1") {
            "Unsupported Android runtime."
        }
        require(json.optInt("schema") == 2) { "Unsupported Compose schema version." }
        require(json.optString("app_id") == appId) { "Descriptor app_id does not match the package." }
        val recordType = json.optString("record_type")
        require(recordType.matches(Regex("[a-z][a-z0-9_]{0,47}"))) {
            "Descriptor record_type is invalid."
        }
        val screensValue = json.opt("screens")
        val screens = when (screensValue) {
            is JSONArray -> (0 until screensValue.length()).map { index ->
                screensValue.optJSONObject(index) ?: throw IllegalArgumentException("Screen $index must be an object.")
            }
            is JSONObject -> {
                val result = mutableListOf<JSONObject>()
                val keys = screensValue.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val screen = screensValue.optJSONObject(key)
                        ?: throw IllegalArgumentException("Screen $key must be an object.")
                    if (!screen.has("id")) screen.put("id", key)
                    result.add(screen)
                }
                result
            }
            else -> emptyList()
        }
        require(screens.isNotEmpty()) { "The app descriptor does not define any screens." }
        val widgetsValue = json.opt("widgets")
        val widgets = when (widgetsValue) {
            is JSONArray -> (0 until widgetsValue.length()).mapNotNull { widgetsValue.optJSONObject(it) }
            is JSONObject -> {
                val result = mutableListOf<JSONObject>()
                val keys = widgetsValue.keys()
                while (keys.hasNext()) {
                    val surface = keys.next()
                    when (val value = widgetsValue.opt(surface)) {
                        is JSONArray -> for (index in 0 until value.length()) {
                            value.optJSONObject(index)?.let { widget ->
                                if (!widget.has("surface")) widget.put("surface", surface)
                                result.add(widget)
                            }
                        }
                        is JSONObject -> {
                            if (!value.has("surface")) value.put("surface", surface)
                            result.add(value)
                        }
                    }
                }
                result
            }
            else -> emptyList()
        }
        return AncAppDefinition(appId, recordType, screens, widgets, json)
    }

    fun canOpen(context: Context, appId: String, version: String): Boolean = runCatching {
        val definition = load(context, appId, version)
        definition.screens.any { screenNodes(it).length() > 0 }
    }.getOrDefault(false)
}

@Composable
fun AncAppWorkspace(
    context: Context,
    appId: String,
    version: String,
    dao: AnchorDao,
    onBack: () -> Unit
) {
    val loaded = remember(appId, version) { runCatching { AncDefinitionLoader.load(context, appId, version) } }
    if (loaded.isFailure) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onBack) { Text("Back") }
            Text("Application could not be opened", style = MaterialTheme.typography.titleLarge)
            Text(loaded.exceptionOrNull()?.message ?: "The app descriptor is invalid.")
        }
        return
    }
    val definition = loaded.getOrThrow()
    val rows by dao.observeRecords(appId, definition.recordType).collectAsState(initial = emptyList())
    val appRows = rows.filter { it.appId == appId && !it.deleted }
    val values = rememberSaveable(appId, version, saver = stringMapSaver) { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    val firstScreenId = definition.screens.first().optString("id", "home")
    var screenStack by rememberSaveable(appId, version, stateSaver = stringListSaver) { mutableStateOf(listOf(firstScreenId)) }
    val activeScreenId = screenStack.last()
    BackHandler(enabled = screenStack.size > 1) {
        screenStack = screenStack.dropLast(1)
    }
    val screen = definition.screens.firstOrNull {
        it.optString("id", "home") == activeScreenId
    } ?: definition.screens.first()

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { if (screenStack.size > 1) screenStack = screenStack.dropLast(1) else onBack() }) { Text("Back") }
            Text(screen.optString("title", appId), style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(12.dp))
        val nodes = screenNodes(screen)
        if (nodes.length() == 0) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This screen has no renderable content.", style = MaterialTheme.typography.titleMedium)
                    Text("The descriptor loaded, but its screen layout is empty or uses an unrecognized structure.")
                    Text("Screen keys: ${screen.keys().asSequence().toList().joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items((0 until nodes.length()).map { nodes.getJSONObject(it) }) { node ->
                    AncNode(
                        node = node,
                        values = values,
                        rows = appRows,
                        appId = appId,
                        defaultRecordType = definition.recordType,
                        dao = dao,
                        scope = scope,
                        onNavigate = { target ->
                            if (definition.screens.any { it.optString("id", "home") == target } &&
                                target != activeScreenId) screenStack = screenStack + target
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun AncPackageWidget(
    context: Context,
    appId: String,
    version: String,
    widgetId: String,
    dao: AnchorDao
) {
    val loaded = remember(appId, version) { runCatching { AncDefinitionLoader.load(context, appId, version) } }
    val definition = loaded.getOrNull()
    val widget = definition?.widgets?.firstOrNull {
        it.optString("id", it.optString("widget_id")) == widgetId
    }
    if (definition == null || widget == null) {
        Text("This package widget is unavailable.")
        return
    }
    val rows by dao.observeRecords(appId, definition.recordType).collectAsState(initial = emptyList())
    val appRows = rows.filter { it.appId == appId && !it.deleted }
    val scope = rememberCoroutineScope()
    val content = screenNodes(widget)
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(widget.optString("title", widgetId), style = MaterialTheme.typography.titleMedium)
        for (index in 0 until content.length()) {
            content.optJSONObject(index)?.let { node ->
                AncNode(node, remember(appId, widgetId) { mutableStateMapOf<String, String>() },
                    appRows, appId, definition.recordType, dao, scope, {})
            }
        }
    }
}

@Composable
private fun AncNode(
    node: JSONObject,
    values: MutableMap<String, String>,
    rows: List<RecordEntity>,
    appId: String,
    defaultRecordType: String,
    dao: AnchorDao,
    scope: kotlinx.coroutines.CoroutineScope,
    onNavigate: (String) -> Unit
) {
    val type = node.optString("type", node.optString("component", node.optString("kind", "text"))).lowercase()
    val text = node.optString("text", node.optString("title", node.optString("label", node.optString("value", ""))))
    val key = node.optString("id", node.optString("field", text))
    val children = nodeArray(node.opt("children") ?: node.opt("components") ?: node.opt("content") ?: node.opt("layout") ?: node.opt("items"))
    when (type) {
        "column", "section", "group", "panel", "container", "vertical", "stack" -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.titleMedium)
                for (i in 0 until children.length()) {
                    children.optJSONObject(i)?.let {
                        AncNode(it, values, rows, appId, defaultRecordType, dao, scope, onNavigate)
                    }
                }
            }
        }
        "row", "horizontal" -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in 0 until children.length()) {
                children.optJSONObject(i)?.let {
                    AncNode(it, values, rows, appId, defaultRecordType, dao, scope, onNavigate)
                }
            }
        }
        "card" -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.titleMedium)
                for (i in 0 until children.length()) {
                    children.optJSONObject(i)?.let {
                        AncNode(it, values, rows, appId, defaultRecordType, dao, scope, onNavigate)
                    }
                }
            }
        }
        "text", "heading", "label" -> Text(
            text,
            style = if (type == "heading") MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge
        )
        "spacer" -> Spacer(Modifier.height(node.optInt("height", 12).coerceIn(0, 120).dp))
        "divider" -> Divider()
        "input", "textfield", "text_field", "text-input", "textinput" -> OutlinedTextField(
            value = values[key] ?: node.optString("value", ""),
            onValueChange = { values[key] = it },
            label = { Text(node.optString("label", text.ifBlank { key })) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = node.optBoolean("single_line", true)
        )
        "checkbox", "toggle", "switch" -> {
            val checked = values[key] == "true"
            Row(Modifier.fillMaxWidth()) {
                Checkbox(checked = checked, onCheckedChange = { values[key] = it.toString() })
                Text(node.optString("label", text.ifBlank { key }), modifier = Modifier.padding(top = 12.dp))
            }
        }
        "button", "action" -> Button(onClick = {
            val action = node.optJSONObject("action") ?: JSONObject()
            when (action.optString("type")) {
                "navigate" -> onNavigate(action.optString("screen"))
                "create_record", "update_record", "save_record" -> scope.launch {
                    val typeName = action.optString("record_type", defaultRecordType)
                    val idField = action.optString("record_id_field")
                    val requestedId = idField.takeIf { it.isNotBlank() }?.let { values[it] }.orEmpty()
                    val recordId = if (action.optString("type") == "create_record" || requestedId.isBlank())
                        UUID.randomUUID().toString() else requestedId
                    val existing = dao.record(appId, typeName, recordId)
                    val payload = if (existing != null && action.optBoolean("merge", true))
                        runCatching { JSONObject(existing.payloadJson) }.getOrDefault(JSONObject()) else JSONObject()
                    val fields = action.optJSONArray("fields") ?: JSONArray()
                    for (i in 0 until fields.length()) {
                        val field = fields.optString(i)
                        payload.put(field, values[field] ?: "")
                    }
                    dao.saveLocalChange(
                        RecordEntity(appId, typeName, recordId, payload.toString(), System.currentTimeMillis()), "upsert"
                    )
                    values.clear()
                }
                "delete_record" -> {
                    val id = values[action.optString("record_id_field")] ?: ""
                    if (id.isNotBlank()) scope.launch {
                        val typeName = action.optString("record_type", defaultRecordType)
                        val existing = dao.record(appId, typeName, id)
                        if (existing != null) dao.saveLocalChange(
                            existing.copy(updatedAt = System.currentTimeMillis(), deleted = true), "delete"
                        )
                    }
                }
            }
        }) { Text(text.ifBlank { node.optString("label", "Continue") }) }
        "records", "record_list", "recordlist", "list", "collection" -> {
            val recordType = node.optString("record_type", defaultRecordType)
            val selected = rows.filter { it.recordType == recordType }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.titleMedium)
                if (selected.isEmpty()) Text(node.optString("empty_text", "No records yet."))
                selected.forEach { record ->
                    val payload = runCatching { JSONObject(record.payloadJson) }.getOrDefault(JSONObject())
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(payload.optString(node.optString("title_field", "title"), record.id))
                            if (node.optBoolean("show_details", true)) {
                                val detail = payload.optString(node.optString("subtitle_field", "notes"))
                                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        else -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(node.optString("label", type), style = MaterialTheme.typography.titleSmall)
                Text("This component is not supported by this ANCHOR runtime build.")
            }
        }
    }
}

private val stringMapSaver = androidx.compose.runtime.saveable.Saver<MutableMap<String, String>, HashMap<String, String>>(
    save = { HashMap(it) },
    restore = { saved -> mutableStateMapOf<String, String>().apply { putAll(saved) } }
)
private val stringListSaver = androidx.compose.runtime.saveable.listSaver<List<String>, String>(
    save = { it },
    restore = { it.toList() }
)

private fun screenNodes(screen: JSONObject): JSONArray {
    // Screens and widgets may expose their root as a node, an array, or a named layout.
    for (name in listOf("components", "content", "layout", "root", "body", "children", "items")) {
        if (screen.has(name) && !screen.isNull(name)) {
            val nodes = nodeArray(screen.opt(name))
            if (nodes.length() > 0) return nodes
        }
    }
    return if (isNodeObject(screen)) JSONArray().put(screen) else JSONArray()
}

private fun isNodeObject(value: JSONObject): Boolean =
    value.has("type") || value.has("component") || value.has("kind") ||
        value.has("children") || value.has("components") || value.has("content") ||
        value.has("items") || value.has("layout") || value.has("text") ||
        value.has("title") || value.has("label") || value.has("value") ||
        value.has("field") || value.has("action")

private fun nodeArray(value: Any?): JSONArray = when (value) {
    is JSONArray -> value
    is JSONObject -> {
        if (isNodeObject(value)) JSONArray().put(value)
        else {
            val result = JSONArray()
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                when (val child = value.opt(key)) {
                    is JSONObject -> {
                        if (!child.has("id")) child.put("id", key)
                        result.put(child)
                    }
                    is JSONArray -> for (index in 0 until child.length()) {
                        child.optJSONObject(index)?.let { item ->
                            if (!item.has("id")) item.put("id", "$key-$index")
                            result.put(item)
                        }
                    }
                }
            }
            result
        }
    }
    else -> JSONArray()
}
