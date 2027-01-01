package com.anchor.app.rules

import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONObject

/** How another app keeps its checklist: which records are the items, and where its ticks go. */
internal data class Checklist(
    val app: String, val name: String, val items: String, val log: String, val nameField: String = "name",
    val groupField: String? = null, val groupKind: String? = null, val once: String? = null
) {
    val kinds: List<String> get() = listOfNotNull(items, log, groupKind, once, if (app == "nine-grid") "goal" else null)

    companion object {
        /** For apps that are in the account, but not on this phone. */
        val KNOWN = listOf(
            Checklist("attack-mode", "Attack Mode", "task", "check", "name", "power", "power"),
            Checklist("nine-grid", "9×9 Grid", "routine", "check", "name", "area", "area", "step")
        )

        /** From the description inside a package. */
        fun read(sheet: JSONObject, app: String, name: String): Checklist? {
            val score = sheet.optJSONObject("score") ?: return null
            if (score.text("type") != "checklist" || score.text("items").isEmpty() || score.text("log").isEmpty()) return null
            val records = sheet.optJSONObject("records") ?: JSONObject()
            val fields = records.optJSONObject(score.text("items"))?.optJSONArray("fields")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            val group = fields.firstOrNull { it.text("type") == "ref" }
            return Checklist(app, name, score.text("items"), score.text("log"), fields.firstOrNull { it.text("type") == "text" }?.text("id") ?: "name",
                group?.text("id"), group?.text("of"), if (records.has("step")) "step" else null)
        }
    }
}

internal data class OtherItem(val app: String, val id: String, val kind: String, val title: String, val group: String, val category: String, val due: Boolean, val done: Boolean)

/** The bridge from Tasks to the other apps: what they have planned for a day, and ticking it there. */
internal class Others(private val book: Book, lists: List<Checklist>) {
    val apps: Map<String, Checklist> = (Checklist.KNOWN.filter { k -> lists.none { it.app == k.app } } + lists).filter { it.app != Tasks.APP }.associateBy { it.app }

    fun name(app: String) = apps[app]?.name ?: app.replace('-', ' ').replaceFirstChar(Char::uppercase)

    /** Null when nobody can say, because the app's records are not here. */
    fun done(app: String, item: String, kind: String, day: LocalDate): Boolean? {
        val list = apps[app] ?: return null
        if (!book.has(app)) return null
        if (kind == "once") return book.map(app, list.once ?: "step")[item]?.let { it.text("done_day").take(10) == day.toString() }
        return book.map(app, list.log)[Ids.tick(app, list.log, item, day)]?.value("done") == true
    }

    /** Everything the other apps offer for a day, what they planned for it first. */
    fun items(day: LocalDate): List<OtherItem> {
        val out = mutableListOf<OtherItem>()
        for ((app, list) in apps) {
            val groups = list.groupKind?.let { book.map(app, it) }.orEmpty()
            val ended = if (app == "nine-grid") book.list(app, "goal").filter { it.payload.yes("finished_on") }.map { it.id }.toSet() else emptySet()
            for (kind in listOf("item", "once")) {
                if (kind == "once" && list.once == null) continue
                for (row in book.list(app, if (kind == "item") list.items else list.once!!)) {
                    val p = row.payload
                    val title = oneLine(p.text(list.nameField), 10_000)
                    val group = list.groupField?.let { groups[p.text(it)] }
                    if (title.isEmpty() || p.yes("archived") || group?.text("goal")?.let { it in ended } == true) continue
                    val due = if (kind == "once") {
                        if (p.text("done_day").take(10) !in listOf("", day.toString())) continue
                        p.text("due").take(10) == day.toString()
                    } else p.wholes("weekdays").let { it.isNullOrEmpty() || day.weekday in it }
                    out += OtherItem(app, row.id, kind, title, group?.text("name").orEmpty(), group?.text("category").orEmpty(), due, done(app, row.id, kind, day) == true)
                }
            }
        }
        return out.sortedWith(compareBy({ it.app }, { !it.due }, { it.group.lowercase() }, { it.title.lowercase() }))
    }

    /** The same record the app itself would write. */
    fun tick(app: String, item: String, kind: String, day: LocalDate, on: Boolean, now: LocalDateTime): Change? {
        val list = apps[app] ?: return null
        if (kind == "once") {
            val type = list.once ?: "step"
            val row = book.map(app, type)[item] ?: return null
            return Change(app, type, item, row.with("done_day" to if (on) day.toString() else ""))
        }
        return Change(app, list.log, Ids.tick(app, list.log, item, day), json("item" to item, "day" to day.toString(), "done" to on, "at" to stamp(now)))
    }
}
