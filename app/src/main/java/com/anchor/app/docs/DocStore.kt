package com.anchor.app.docs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.loadApps
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

internal object DocIds {
    private val namespace = UUID.fromString("5b0f6a1e-94c2-4d6b-8a57-0c1d3e7f2a94")
    fun named(text: String): String {
        val ns = ByteBuffer.allocate(16).putLong(namespace.mostSignificantBits).putLong(namespace.leastSignificantBits).array()
        val hash = MessageDigest.getInstance("SHA-1").digest(ns + text.toByteArray(Charsets.UTF_8))
        hash[6] = ((hash[6].toInt() and 0x0f) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
        return ByteBuffer.wrap(hash, 0, 16).let { UUID(it.long, it.long).toString() }
    }
    val settings = named("settings")
    fun part(doc: String, index: Int) = named("$doc:part:$index")
    fun image(doc: String, sha: String, index: Int) = named("$doc:image:$sha:$index")
}

internal class IncompleteDocument : Exception("Still downloading")

internal data class DocInfo(val id: String, val payload: JSONObject) {
    private fun text(name: String) = if (payload.isNull(name)) "" else payload.optString(name)
    val title get() = text("title").ifBlank { DocStore.UNTITLED }
    val preview get() = text("preview")
    val updatedAt get() = text("updated_at")
    val createdAt get() = text("created_at")
    val family get() = text("family_id").ifBlank { null }
    val starred get() = payload.optBoolean("starred")
    val trashed get() = text("trashed_at").isNotBlank()
    val words get() = payload.optInt("words")
    val pages get() = payload.optInt("pages")
    val parts get() = payload.optJSONArray("parts").texts()
    val images get() = payload.optJSONArray("images").texts()
}

internal data class DocFamily(val id: String, val name: String, val color: String, val createdAt: String)
internal data class DocTemplate(val id: String, val label: String, val title: String, val html: String)

private fun JSONArray?.texts(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }

/** Every read and write of Doc Writer. The records are the same ones the Windows app uses. */
internal class DocStore(private val context: Context, private val dao: AnchorDao) {
    companion object {
        const val APP = "doc-writer"
        const val UNTITLED = "Untitled document"
        private const val MAX_RECORD = 58_000          // ANCHOR refuses more than 60,000 bytes
        private const val PART_CHARS = 40_000
        private const val IMAGE_CHARS = 48_000
        private const val MAX_IMAGE_BYTES = 1_500_000
        private val SHA = Regex("[0-9a-f]{40}")
        private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
        fun now(): String = Instant.now().atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS).format(stamp)
        fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        fun imageNames(html: String) = Regex("dw-image:([0-9a-f]{40})").findAll(html).map { it.groupValues[1] }.distinct().toList()
        private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8).size

        /** Cuts a long text so that every piece fits in one record. */
        fun slices(text: String): List<String> {
            val out = mutableListOf<String>()
            var at = 0
            while (at < text.length) {
                var end = minOf(at + PART_CHARS, text.length)
                while (true) {
                    // A character outside the basic range is two chars; never cut between them.
                    if (end < text.length && end - at > 1 && text[end - 1].isHighSurrogate()) end--
                    if (bytes(JSONObject.quote(text.substring(at, end))) <= MAX_RECORD - 1_000) break
                    end = at + (end - at) / 2
                }
                out += text.substring(at, end)
                at = end
            }
            return out
        }

        fun whenText(iso: String): String {
            val at = runCatching { java.time.OffsetDateTime.parse(iso.replace("Z", "+00:00")).toInstant() }.getOrNull() ?: return ""
            val time = at.atZone(ZoneId.systemDefault())
            val minutes = ChronoUnit.MINUTES.between(at, Instant.now())
            val clock = time.format(DateTimeFormatter.ofPattern("HH:mm"))
            return when {
                minutes in 0..0 -> "Just now"
                minutes in 1..59 -> "$minutes min ago"
                time.toLocalDate() == LocalDate.now() -> "Today $clock"
                time.toLocalDate() == LocalDate.now().minusDays(1) -> "Yesterday $clock"
                time.year == LocalDate.now().year -> time.format(DateTimeFormatter.ofPattern("d MMM"))
                else -> time.format(DateTimeFormatter.ofPattern("d MMM yyyy"))
            }
        }
    }

    private val pictures = File(context.filesDir, "doc-images").apply { mkdirs() }

    // ---------- reading ----------

    fun observeDocuments(): Flow<List<DocInfo>> = dao.observeRecords(APP, "document").map { rows ->
        rows.mapNotNull { row -> runCatching { DocInfo(row.id, JSONObject(row.payloadJson)) }.getOrNull()?.takeIf { it.payload.length() > 0 } }
            .sortedByDescending { it.updatedAt }
    }

    fun observe(id: String): Flow<DocInfo?> = dao.observeRecord(APP, "document", id).map { row ->
        row?.takeIf { !it.deleted }?.let { runCatching { DocInfo(id, JSONObject(it.payloadJson)) }.getOrNull() } }

    suspend fun document(id: String): DocInfo? = dao.record(APP, "document", id)?.takeIf { !it.deleted }
        ?.let { runCatching { DocInfo(id, JSONObject(it.payloadJson)) }.getOrNull() }?.takeIf { it.payload.length() > 0 }

    /** The whole text. Never half a document: throws while a part is missing. */
    suspend fun html(doc: DocInfo): String {
        if (doc.parts.isEmpty()) return if (doc.payload.isNull("html")) "" else doc.payload.optString("html")
        return doc.parts.mapIndexed { index, hash ->
            val part = dao.record(APP, "document_part", DocIds.part(doc.id, index))?.takeIf { !it.deleted }?.let { JSONObject(it.payloadJson) }
            if (part == null || part.optString("hash") != hash) throw IncompleteDocument()
            part.optString("text")
        }.joinToString("")
    }

    // ---------- writing ----------

    private suspend fun write(type: String, id: String, payload: JSONObject) =
        dao.saveLocalChange(RecordEntity(APP, type, id, payload.toString(), System.currentTimeMillis()), "upsert")

    private suspend fun erase(type: String, id: String) {
        dao.record(APP, type, id)?.takeIf { !it.deleted }?.let {
            dao.saveLocalChange(it.copy(payloadJson = "{}", deleted = true, updatedAt = System.currentTimeMillis()), "delete") }
    }

    /** Creates or updates a document. Only what changed is written, and the document itself last. */
    suspend fun save(id: String, html: String, picturesFrom: String = id, change: JSONObject.() -> Unit = {}): DocInfo {
        val old = document(id)
        val payload = old?.let { JSONObject(it.payload.toString()) } ?: JSONObject()
        payload.change()
        val time = now()
        val names = imageNames(html)
        payload.put("title", cleanTitle(payload.optString("title"))).put("schema", 3).put("updated_at", time).put("images", JSONArray(names))
        if (payload.isNull("created_at")) payload.put("created_at", time)
        if (!payload.has("family_id")) payload.put("family_id", JSONObject.NULL)
        if (!payload.has("starred")) payload.put("starred", false)
        if (!payload.has("trashed_at")) payload.put("trashed_at", JSONObject.NULL)
        payload.put("page", DocPage.read(payload).toJson(payload.optJSONObject("page")))
        payload.put("preview", payload.optString("preview").take(300))
        for (sha in names) if (old == null || sha !in old.images) sendImage(id, sha, picturesFrom)
        payload.put("html", html).put("parts", JSONArray())
        val before = old?.parts.orEmpty()
        var parts = emptyList<String>()
        if (bytes(payload.toString()) > MAX_RECORD) {
            val pieces = slices(html)
            parts = pieces.map { sha1(it.toByteArray(Charsets.UTF_8)) }
            pieces.forEachIndexed { index, text -> if (before.getOrNull(index) != parts[index])
                write("document_part", DocIds.part(id, index), JSONObject().put("doc_id", id).put("index", index).put("hash", parts[index]).put("text", text)) }
            payload.put("html", "").put("parts", JSONArray(parts))
        }
        write("document", id, payload)
        for (index in parts.size until before.size) erase("document_part", DocIds.part(id, index))
        for (sha in old?.images.orEmpty()) if (sha !in names) eraseImage(id, sha)
        return DocInfo(id, payload)
    }

    /** Changes details without touching the text. */
    suspend fun update(id: String, touch: Boolean = false, change: JSONObject.() -> Unit) {
        val payload = document(id)?.payload ?: return
        payload.change()
        if (touch) payload.put("updated_at", now())
        write("document", id, payload)
    }

    suspend fun rename(id: String, title: String) = update(id, touch = true) { put("title", cleanTitle(title)) }

    suspend fun duplicate(doc: DocInfo): String {
        val id = UUID.randomUUID().toString()
        save(id, html(doc), doc.id) {
            put("title", doc.title.take(113) + " (copy)")
            for (key in listOf("preview", "words", "pages", "family_id", "page")) put(key, doc.payload.opt(key) ?: JSONObject.NULL)
        }
        return id
    }

    suspend fun deleteForever(doc: DocInfo) {
        doc.parts.indices.forEach { erase("document_part", DocIds.part(doc.id, it)) }
        doc.images.forEach { eraseImage(doc.id, it) }
        erase("document", doc.id)
    }

    fun cleanTitle(text: String) = text.trim().replace(Regex("\\s+"), " ").take(120).ifBlank { UNTITLED }

    // ---------- pictures ----------

    /** Keeps picture bytes on this phone and returns their name, or null when it is not a picture. */
    fun addImage(data: ByteArray): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0) return null
        val fine = data.size <= MAX_IMAGE_BYTES && bounds.outWidth <= 1600 && bounds.outMimeType in setOf("image/png", "image/jpeg")
        val bytes = if (fine) data else pack(data, bounds) ?: return null
        val sha = sha1(bytes)
        File(pictures, sha).takeIf { !it.isFile }?.writeBytes(bytes)
        return sha
    }

    private fun pack(data: ByteArray, bounds: BitmapFactory.Options): ByteArray? {
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 1600) sample *= 2
        val raw = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val turned = turn(raw, data)
        val image = if (turned.width > 1600) Bitmap.createScaledBitmap(turned, 1600, (turned.height * 1600f / turned.width).toInt().coerceAtLeast(1), true) else turned
        fun encode(source: Bitmap, format: Bitmap.CompressFormat, quality: Int) = ByteArrayOutputStream().also { source.compress(format, quality, it) }.toByteArray()
        if (image.hasAlpha()) encode(image, Bitmap.CompressFormat.PNG, 100).takeIf { it.size <= MAX_IMAGE_BYTES }?.let { return it }
        val flat = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(image, 0f, 0f, null) } }
        for (quality in listOf(88, 75, 60)) encode(flat, Bitmap.CompressFormat.JPEG, quality).takeIf { it.size <= MAX_IMAGE_BYTES }?.let { return it }
        return encode(flat, Bitmap.CompressFormat.JPEG, 40)
    }

    /** A phone's photo is often stored on its side, with a note of how to turn it. */
    private fun turn(image: Bitmap, data: ByteArray): Bitmap {
        val angle = runCatching { when (android.media.ExifInterface(data.inputStream()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f } }.getOrDefault(0f)
        return if (angle == 0f) image else Bitmap.createBitmap(image, 0, 0, image.width, image.height, android.graphics.Matrix().apply { postRotate(angle) }, true)
    }

    fun pick(uri: Uri): Triple<String, Int, Int>? {
        val sha = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let {
            // Always packed again: this turns the photo upright and removes the place where it was taken.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it, 0, it.size, bounds)
            if (bounds.outWidth <= 0) null else pack(it, bounds)?.let(::addImage)
        } ?: return null
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(File(pictures, sha).path, size)
        return Triple(sha, size.outWidth, size.outHeight)
    }

    /** Picture bytes, or null when they have not arrived yet. */
    suspend fun image(sha: String, docId: String): ByteArray? {
        if (!sha.matches(SHA)) return null
        val file = File(pictures, sha)
        if (file.isFile) return file.readBytes()
        val first = slice(docId, sha, 0) ?: return null
        val text = StringBuilder(first.optString("data"))
        for (index in 1 until first.optInt("total")) text.append((slice(docId, sha, index) ?: return null).optString("data"))
        val bytes = runCatching { Base64.decode(text.toString(), Base64.DEFAULT) }.getOrNull() ?: return null
        if (sha1(bytes) != sha) return null
        file.writeBytes(bytes)
        return bytes
    }

    private suspend fun slice(doc: String, sha: String, index: Int): JSONObject? =
        dao.record(APP, "document_image", DocIds.image(doc, sha, index))?.takeIf { !it.deleted }?.let { runCatching { JSONObject(it.payloadJson) }.getOrNull() }

    private suspend fun sendImage(doc: String, sha: String, from: String) {
        val bytes = image(sha, from) ?: return
        val pieces = Base64.encodeToString(bytes, Base64.NO_WRAP).chunked(IMAGE_CHARS)
        pieces.forEachIndexed { index, data -> write("document_image", DocIds.image(doc, sha, index),
            JSONObject().put("doc_id", doc).put("sha", sha).put("index", index).put("total", pieces.size).put("data", data)) }
    }

    private suspend fun eraseImage(doc: String, sha: String) {
        val total = slice(doc, sha, 0)?.optInt("total") ?: return
        for (index in 0 until total) erase("document_image", DocIds.image(doc, sha, index))
    }

    // ---------- families ----------

    fun observeFamilies(): Flow<List<DocFamily>> = dao.observeRecords(APP, "family").map { rows -> rows.mapNotNull(::family).sortedBy { it.name.lowercase() } }
    private fun family(row: RecordEntity) = runCatching { JSONObject(row.payloadJson) }.getOrNull()?.takeIf { it.optString("name").isNotBlank() }
        ?.let { DocFamily(row.id, it.optString("name"), it.optString("color"), it.optString("created_at")) }

    /** Creates or changes a family. The message of the exception is for the person. */
    suspend fun saveFamily(id: String?, name: String, color: String): String {
        val clean = name.trim().replace(Regex("\\s+"), " ").take(60)
        require(clean.isNotEmpty()) { "Give the family a name." }
        val all = dao.records(APP, "family").mapNotNull(::family)
        all.firstOrNull { it.id != id && it.name.equals(clean, true) }?.let { throw IllegalArgumentException("You already have a family called ${it.name}.") }
        val target = id ?: UUID.randomUUID().toString()
        val old = dao.record(APP, "family", target)?.takeIf { !it.deleted }?.let { JSONObject(it.payloadJson) } ?: JSONObject().put("created_at", now())
        write("family", target, old.put("name", clean).put("color", color))
        return target
    }

    /** Its documents stay and become unfiled. */
    suspend fun deleteFamily(id: String) {
        dao.records(APP, "document").mapNotNull { document(it.id) }.filter { it.family == id }.forEach { update(it.id) { put("family_id", JSONObject.NULL) } }
        erase("family", id)
    }

    // ---------- the word goal ----------

    fun observeWords(): Flow<Map<LocalDate, Int>> = dao.observeRecords(APP, "writing_day").map { rows -> rows.mapNotNull { row ->
        runCatching { JSONObject(row.payloadJson).let { LocalDate.parse(it.getString("day")) to it.getInt("words") } }.getOrNull()
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() } }

    fun observeGoal(): Flow<Int> = dao.observeRecord(APP, "settings", DocIds.settings).map { row ->
        row?.let { runCatching { JSONObject(it.payloadJson).optInt("daily_goal") }.getOrNull() }?.takeIf { it > 0 } ?: 300 }

    suspend fun addWords(count: Int) {
        if (count <= 0) return
        val prefs = context.getSharedPreferences("anchor_account_state", Context.MODE_PRIVATE)
        val device = prefs.getString("doc_device", null) ?: UUID.randomUUID().toString().replace("-", "").also { prefs.edit().putString("doc_device", it).apply() }
        val day = LocalDate.now().toString()
        val id = DocIds.named("day:$day:$device")
        val old = dao.record(APP, "writing_day", id)?.takeIf { !it.deleted }?.let { JSONObject(it.payloadJson).optInt("words") } ?: 0
        write("writing_day", id, JSONObject().put("day", day).put("words", old + count))
    }

    // ---------- from the package ----------

    private val descriptor: JSONObject by lazy {
        runCatching { loadApps(context).first { it.id == APP }.let { JSONObject(File(context.filesDir, "extensions/$APP/${it.version}/android/app.json").readText()) } }.getOrDefault(JSONObject())
    }
    val styles: JSONObject get() = descriptor.optJSONObject("text")?.optJSONObject("styles") ?: JSONObject()
    val templates: List<DocTemplate> by lazy {
        val list = descriptor.optJSONArray("templates") ?: JSONArray()
        (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { DocTemplate(it.optString("id"), it.optString("label"), it.optString("title"), it.optString("html")) }
            .ifEmpty { listOf(DocTemplate("blank", "Blank", UNTITLED, "")) }
    }
    val familyColors = listOf("#2F6BFF", "#E8602C", "#2E9E6B", "#8B5CF6", "#E5484D", "#D99A00", "#0E9AA7", "#6B717A")
}

/** Page setup in px at 96 dpi, with only valid values. */
internal data class DocPage(
    val paper: String, val landscape: Boolean, val margins: String, val header: String, val footer: String, val numbers: String
) {
    private val size = PAPERS.getValue(paper).let { if (landscape) it.second to it.first else it }
    val width get() = size.first * MM
    val height get() = size.second * MM

    fun toJson(old: JSONObject?): JSONObject = (old ?: JSONObject()).put("paper", paper).put("landscape", landscape)
        .put("margins", margins).put("header", header).put("footer", footer).put("numbers", numbers)

    fun forEditor(): JSONObject = JSONObject().put("w", width).put("h", height)
        .put("m", JSONArray().apply { MARGINS.getValue(margins).forEach { put(it * MM) } })
        .put("header", header).put("footer", footer).put("numbers", numbers)

    companion object {
        private const val MM = 96 / 25.4
        private val PAPERS = mapOf("A4" to (210.0 to 297.0), "A5" to (148.0 to 210.0), "Letter" to (215.9 to 279.4), "Legal" to (215.9 to 355.6))
        private val MARGINS = mapOf("Normal" to listOf(25.4, 25.4, 25.4, 25.4), "Narrow" to listOf(12.7, 12.7, 12.7, 12.7),
            "Moderate" to listOf(25.4, 19.1, 25.4, 19.1), "Wide" to listOf(25.4, 50.8, 25.4, 50.8))
        private val NUMBERS = setOf("None", "Bottom centre", "Bottom right", "Top right")
        fun read(payload: JSONObject): DocPage {
            val page = payload.optJSONObject("page") ?: JSONObject()
            return DocPage(page.optString("paper").takeIf { it in PAPERS } ?: "A4", page.optBoolean("landscape"),
                page.optString("margins").takeIf { it in MARGINS } ?: "Normal", page.optString("header").take(200), page.optString("footer").take(200),
                page.optString("numbers").takeIf { it in NUMBERS } ?: "None")
        }
    }
}
