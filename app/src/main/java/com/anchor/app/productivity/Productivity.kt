package com.anchor.app.productivity

import android.content.Context
import com.anchor.app.InstalledApp
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.kit.KitDefinition
import com.anchor.app.market.AccountApps
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import org.json.JSONArray
import org.json.JSONObject

/** The person's own rules. They are the same record on every device. */
internal data class ScoreSettings(
    val apps: List<String>? = null, val weights: Map<String, Int> = emptyMap(), val expected: Set<String> = emptySet(),
    val daysOff: Set<Int> = emptySet(), val target: Int = 70, val colors: Map<String, Int> = emptyMap()
) {
    companion object {
        fun read(payload: JSONObject?): ScoreSettings {
            if (payload == null) return ScoreSettings()
            fun texts(name: String) = (payload.opt(name) as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }
            fun numbers(name: String) = payload.optJSONObject(name)?.let { o -> o.keys().asSequence().mapNotNull { k -> (o.opt(k) as? Number)?.let { k to it.toInt() } }.toMap() }.orEmpty()
            val off = (payload.opt("days_off") as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { (a.opt(it) as? Number)?.toInt() } }.orEmpty().filter { it in 0..6 }.toSet()
            return ScoreSettings(texts("apps")?.distinct(), numbers("weights").filterValues { it in 1..3 }, texts("expected").orEmpty().toSet(),
                if (off.size == 7) emptySet() else off, (payload.opt("target") as? Number)?.toInt()?.takeIf { it in 10..100 } ?: 70, numbers("colors"))
        }
    }
}

internal data class AppPoints(val appId: String, val points: Double, val part: DayPart?)
internal data class DayTotal(val day: LocalDate, val score: Double?, val apps: List<AppPoints>, val off: Boolean)

/** Everything the productivity pages show. The Dashboard, the gauge and the Productivity page all use this. */
internal class ProductivityReport(
    private val scores: Map<String, Map<LocalDate, DayPart>>, val settings: ScoreSettings,
    val names: Map<String, String>, val today: LocalDate = LocalDate.now()
) {
    /** Apps that can be chosen: those with a rule, and those the person already chose elsewhere. */
    val choices: List<String> = (scores.keys + settings.apps.orEmpty()).distinct().sortedBy { nameOf(it).lowercase() }
    val counted: List<String> = settings.apps ?: scores.keys.sortedBy { nameOf(it).lowercase() }
    private val first = scores.mapValues { (_, days) -> days.keys.filter { it > today.minusDays(366) && it <= today }.minOrNull() }

    fun nameOf(id: String) = names[id] ?: id
    fun canScore(id: String) = id in scores
    fun weight(id: String) = settings.weights[id] ?: 2
    val colorOf: Map<String, Int> = buildMap {
        for (id in counted) settings.colors[id]?.takeIf { it in 0 until COLORS && it !in values }?.let { put(id, it) }
        for (id in counted) if (id !in this) put(id, (0 until COLORS).firstOrNull { it !in values } ?: (size % COLORS))
    }

    fun day(day: LocalDate): DayTotal {
        val off = day.dayOfWeek.value - 1 in settings.daysOff
        val parts = counted.map { id ->
            val part = scores[id]?.get(day)
            val start = first[id]
            val missed = part == null && id in settings.expected && day < today && !off && start != null && day >= start
            id to (part ?: if (missed) DayPart(0.0, "Nothing recorded") else null)
        }
        val total = parts.filter { it.second != null }.sumOf { weight(it.first) }
        val points = parts.map { (id, part) -> AppPoints(id, if (part == null || total == 0) 0.0 else part.score * weight(id) / total, part) }
        return DayTotal(day, if (total == 0) null else points.sumOf { it.points }, points, off)
    }

    fun onTarget(total: DayTotal) = total.score != null && total.score.roundToInt() >= settings.target

    fun streak(): Int {
        var count = 0
        var empty = 0
        var day = today
        while (empty <= 14) {
            val total = day(day)
            when {
                total.off || total.score == null -> empty++
                onTarget(total) -> { count++; empty = 0 }
                day != today -> return count
            }
            day = day.minusDays(1)
        }
        return count
    }

    fun average(days: List<LocalDate>): Double? = days.map(::day).filter { !it.off }.mapNotNull { it.score }.takeIf { it.isNotEmpty() }?.average()

    companion object { const val COLORS = 8 }
}

internal class ProductivitySource(private val context: Context, private val dao: AnchorDao) {
    private val builtIn = listOf(TaskScore, FocusScore, WritingScore)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(here: List<InstalledApp>): Flow<ProductivityReport> {
        val kits = here.mapNotNull { app -> KitDefinition.load(context, app)?.score }
        val rules = builtIn + kits.filter { kit -> builtIn.none { it.appId == kit.appId } }
        val types = (rules.flatMap { it.types } + PublishedScore.TYPE).distinct()
        return combine(
            dao.observeStamps(types).distinctUntilChanged(), AccountApps.observe(dao),
            dao.observeRecord("anchor", "productivity", AnchorIds.anchorRecordId("productivity-apps"))
        ) { stamps, account, row -> Triple(stamps, account, row) }.mapLatest { (stamps, account, row) ->
            val names = account.associate { it.id to it.name } + here.associate { it.id to it.name }
            val inAccount = account.filter { it.installed }.map { it.id }.toSet() + here.map { it.id }
            val byApp = stamps.groupBy { it.appId }
            val published = byApp.filter { (id, list) -> rules.none { it.appId == id } && list.any { it.recordType == PublishedScore.TYPE } }
                .keys.map { PublishedScore(it, names[it] ?: it) }
            val scores = (rules + published).filter { it.appId in inAccount || !byApp[it.appId].isNullOrEmpty() }.associate { rule ->
                val digests = byApp[rule.appId].orEmpty().filter { it.recordType in rule.types }.mapNotNull { stamp ->
                    val key = "${stamp.appId}/${stamp.recordType}/${stamp.id}"
                    val mark = "${stamp.updatedAt}/${stamp.version}/${stamp.serverSeq}/${rule.javaClass.name}"
                    val known = CACHE[key]
                    val value = if (known != null && known.first == mark) known.second else {
                        val payload = dao.record(stamp.appId, stamp.recordType, stamp.id)?.payloadJson
                        // A record that cannot be read is skipped. It must never stop the page.
                        runCatching { payload?.let { rule.digest(stamp.recordType, stamp.id, JSONObject(it)) } }.getOrNull().also { CACHE[key] = mark to it }
                    }
                    value?.let { Digest(stamp.recordType, stamp.id, it) }
                }
                rule.appId to runCatching { rule.days(digests) }.getOrDefault(emptyMap())
            }
            val settings = ScoreSettings.read(row?.takeIf { !it.deleted }?.let { runCatching { JSONObject(it.payloadJson) }.getOrNull() })
            ProductivityReport(scores, settings, rules.associate { it.appId to it.name } + names)
        }.flowOn(Dispatchers.IO)
    }

    private companion object { val CACHE = ConcurrentHashMap<String, Pair<String, Any?>>() }
}
