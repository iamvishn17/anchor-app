package com.anchor.app.rules

import java.time.LocalDate
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** How ANCHOR rates a day out of 10. The same as `anchor_balance.py`. The phone only reads these rules. */
internal data class Category(val id: String, val name: String, val color: Int, val need: Int, val icon: String)
internal class Link(val to: Map<String, Double>, val perWeek: Int?)
internal class RuleVersion(val start: String, val categories: List<Category>, val links: Map<String, Link>)

/** One thing an app can fill. The key is `<app id>:<part id>`. */
internal data class Part(val key: String, val label: String, val categories: List<String>, val rule: String, val perWeek: Int) { val app get() = key.substringBefore(':') }

internal class BalanceRules(payload: JSONObject?) {
    val on = payload?.value("on") == true
    val versions: List<RuleVersion>
    val since: Map<String, String>

    init {
        val found = (payload?.value("versions") as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty().mapNotNull(::version).sortedBy { it.start }
            .ifEmpty { listOf(RuleVersion(ALWAYS, DEFAULT, emptyMap())) }
        versions = listOf(found.first().let { RuleVersion(ALWAYS, it.categories, it.links) }) + found.drop(1)
        since = payload?.optJSONObject("since")?.let { o -> o.keys().asSequence().mapNotNull { k -> (o.opt(k) as? String)?.let { k to it } }.toMap() }.orEmpty()
    }

    fun at(day: LocalDate): RuleVersion = day.toString().let { key -> versions.last { it.start <= key } }

    companion object {
        const val ALWAYS = "0001-01-01"
        val DEFAULT = listOf(Category("health", "Health", 0, 1, "heart"), Category("knowledge", "Knowledge", 1, 1, "book"), Category("work", "Work", 2, 1, "case"),
            Category("life", "Daily life", 3, 1, "home"), Category("mind", "Mind", 4, 1, "moon"), Category("skills", "Skills", 5, 1, "spark"))

        private fun version(raw: JSONObject): RuleVersion? {
            val list = raw.value("categories") as? JSONArray ?: return null
            val categories = mutableListOf<Category>()
            for (i in 0 until minOf(8, list.length())) {
                val c = list.optJSONObject(i) ?: continue
                val name = (c.value("name") as? String)?.trim().orEmpty()
                if (name.isEmpty()) continue
                val id = (c.value("id") as? String)?.takeIf { it.isNotEmpty() } ?: name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).ifEmpty { "category" }
                if (categories.any { it.id == id }) continue
                categories += Category(id, name.take(24), c.whole("color")?.takeIf { it in 0..7 } ?: (categories.size % 8), c.whole("need")?.takeIf { it in 0..9 } ?: 1, c.text("icon"))
            }
            if (categories.isEmpty()) return null
            val links = (raw.value("links") as? JSONObject)?.let { o -> o.keys().asSequence().mapNotNull { k -> link(o.opt(k))?.let { k to it } }.toMap() }.orEmpty()
            val start = raw.value("from") as? String
            return RuleVersion(start?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess } ?: ALWAYS, categories, links)
        }

        private fun link(raw: Any?): Link? {
            val to = (raw as? JSONObject)?.value("to") as? JSONObject ?: return null
            var shares = to.keys().asSequence().mapNotNull { k -> (to.opt(k) as? Number)?.toDouble()?.takeIf { it > 0 }?.let { k to minOf(1.0, it) } }.toMap(LinkedHashMap())
            val total = shares.values.sum()
            if (total > 1.0001) shares = shares.mapValuesTo(LinkedHashMap()) { it.value / total }
            return Link(shares.entries.take(3).associate { it.key to it.value }, raw.whole("per_week")?.takeIf { it in 1..7 })
        }
    }
}

internal class Given(val part: String, val share: Double, val value: Double?)
internal class Slice(val category: Category, val fill: Double, val given: List<Given>)
internal class BalanceDay(val day: LocalDate, val slices: List<Slice>, logged: Boolean, today: Boolean) {
    /** Null on a past day on which nothing was recorded. That is not a zero. */
    val score: Double? = if (slices.isNotEmpty() && (logged || (today && slices.any { it.fill > 0 }))) 10 * slices.sumOf { it.fill } / slices.size else null
    fun fill(category: String): Double? = if (score == null) null else slices.firstOrNull { it.category.id == category }?.fill
}

internal class Balance(val rules: BalanceRules, val parts: Map<String, Part>, private val ended: Map<String, LocalDate>, val today: LocalDate, private val read: (String, LocalDate) -> Double?) {
    private val values = HashMap<Pair<String, LocalDate>, Double?>()
    private val days = HashMap<LocalDate, BalanceDay>()
    private fun value(part: String, day: LocalDate): Double? = (part to day).let { k -> if (k in values) values[k] else read(part, day).also { values[k] = it } }

    fun linkFor(part: Part, version: RuleVersion): Link {
        version.links[part.key]?.let { chosen -> return Link(chosen.to.filterKeys { id -> version.categories.any { it.id == id } }, chosen.perWeek ?: part.perWeek) }
        val found = part.categories.mapNotNull { name -> version.categories.firstOrNull { name.trim().lowercase().let { w -> w == it.id || w == it.name.lowercase() } }?.id }.distinct()
        return Link(found.associateWith { 1.0 / found.size }, part.perWeek)
    }

    @Synchronized fun day(day: LocalDate): BalanceDay = days.getOrPut(day) {
        if (day > today) return@getOrPut BalanceDay(day, emptyList(), false, false)
        val version = rules.at(day)
        val active = parts.values.filter { (rules.since[it.key] ?: BalanceRules.ALWAYS) <= day.toString() && ended[it.key]?.let { last -> day <= last } != false }.associate { it.key to linkFor(it, version) }
        var logged = false
        val level = LinkedHashMap<String, Pair<Double, Double?>>()
        for ((key, link) in active) {
            if (link.to.isEmpty()) continue
            val own = value(key, day)
            if (own != null && own != 0.0) logged = true
            var amount = own ?: 0.0
            val week = link.perWeek ?: 7
            if (week < 7 && amount < 1) amount = maxOf(amount, minOf(1.0, (0L..6L).sumOf { value(key, day.minusDays(it)) ?: 0.0 } / week))
            level[key] = amount to own
        }
        val slices = version.categories.mapNotNull { category ->
            val linked = level.keys.filter { category.id in active.getValue(it).to }
            if (linked.isEmpty()) return@mapNotNull null         // nothing can fill it, so it does not pull the day down
            val most = linked.sumOf { active.getValue(it).to.getValue(category.id) }
            val need = if (category.need == 0) most else minOf(category.need.toDouble(), most)
            val got = linked.associateWith { level.getValue(it).first * active.getValue(it).to.getValue(category.id) }
            val total = got.values.sum()
            val fill = if (need > 0) minOf(1.0, total / need) else 0.0
            Slice(category, fill, linked.map { Given(it, if (total > 0) fill * got.getValue(it) / total else 0.0, level.getValue(it).second) }.sortedByDescending { it.share })
        }
        BalanceDay(day, slices, logged, day == today)
    }

    fun average(list: List<LocalDate>): Double? = list.mapNotNull { day(it).score }.takeIf { it.isNotEmpty() }?.average()
    fun categories(list: List<LocalDate>): List<Category> = LinkedHashMap<String, Category>().also { out -> list.reversed().forEach { d -> day(d).slices.forEach { out.putIfAbsent(it.category.id, it.category) } } }.values.toList()
    fun fill(category: String, list: List<LocalDate>): Double? = list.mapNotNull { day(it).fill(category) }.takeIf { it.isNotEmpty() }?.average()

    /** One thing worth doing today. */
    fun hint(): String {
        val now = day(today)
        if (now.slices.isEmpty()) return ""
        var worst: Pair<Slice, Int>? = null
        for (slice in now.slices.filter { it.fill < .5 }) {
            var run = 0
            for (back in 1L..13L) { val fill = day(today.minusDays(back)).fill(slice.category.id) ?: continue; if (fill >= .05) break; run++ }
            if (worst == null || run > worst.second || (run == worst.second && slice.fill < worst.first.fill)) worst = slice to run
        }
        val (slice, run) = worst ?: return "Everything is at least half full. A good day to stop on time."
        return if (run >= 2) "${slice.category.name} has been empty for $run days." else "${slice.category.name} still has room today."
    }

    companion object {
        fun words(score: Double?) = when { score == null -> "Nothing recorded"; score >= 9 -> "Balanced"; score >= 7 -> "Nearly balanced"; score >= 4 -> "Leaning to one side"; score > 0 -> "Just getting started"; else -> "Nothing done yet" }
        fun show(score: Double?): String = score?.let { String.format(Locale.US, "%.1f", it) } ?: "–"
    }
}

/** What the PC keeps of every day. It holds the values of apps that this phone does not know. */
internal class KeptMonths(payloads: List<JSONObject>) {
    val parts: Map<String, Part>
    private val values = HashMap<LocalDate, JSONObject>()

    init {
        val found = HashMap<String, Part>()
        for (month in payloads.sortedBy { it.text("month") }) {           // the newest description wins
            month.optJSONObject("names")?.let { names -> for (key in names.keys()) names.optJSONObject(key)?.takeIf { it.text("kind") == "part" }?.let {
                found[key] = Part(key, it.text("label"), it.texts("categories").ifEmpty { listOf(it.text("categories")).filter(String::isNotEmpty) }, it.text("rule"), it.whole("per_week")?.takeIf { n -> n in 1..7 } ?: 7) } }
            val days = month.optJSONObject("days") ?: continue
            for (key in days.keys()) runCatching { LocalDate.parse("${month.text("month")}-${key.padStart(2, '0')}") }.getOrNull()?.let { day -> days.optJSONObject(key)?.let { values[day] = it } }
        }
        parts = found
    }

    fun value(part: String, day: LocalDate): Double? = (values[day]?.value(part) as? Number)?.toDouble()
    fun lastDay(part: String): LocalDate? = values.filter { it.value.has(part) }.keys.maxOrNull()
}
