package com.anchor.app.hub

import android.content.Context
import com.anchor.app.InstalledApp
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.local.RecordStamp
import com.anchor.app.kit.KitDefinition
import com.anchor.app.market.AccountApp
import com.anchor.app.market.AccountApps
import com.anchor.app.productivity.Digest
import com.anchor.app.productivity.FocusScore
import com.anchor.app.productivity.ScoreRule
import com.anchor.app.productivity.WritingScore
import com.anchor.app.rules.*
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import org.json.JSONObject

/** Reads records for the rules. A payload is parsed once, and again only when it changed. */
internal object Books {
    private val cache = ConcurrentHashMap<String, Pair<String, Row>>()

    fun of(rows: List<RecordEntity>): Book {
        val out = HashMap<String, MutableList<Row>>()
        for (record in rows) {
            val kind = "${record.appId}/${record.recordType}"
            val key = "$kind/${record.id}"
            val known = cache[key]
            val row = if (known != null && known.first == record.payloadJson) known.second
                else Row(record.id, runCatching { JSONObject(record.payloadJson) }.getOrNull() ?: continue).also { cache[key] = record.payloadJson to it }
            out.getOrPut(kind) { mutableListOf() } += row
        }
        return Book(out)
    }

    fun kinds(app: String, types: List<String>) = types.map { "$app/$it" }
    suspend fun read(dao: AnchorDao, kinds: List<String>): Book = of(dao.recordsOf(kinds.distinct()))
}

internal object Checklists {
    private val cache = ConcurrentHashMap<String, Checklist>()
    /** The checklists of the apps on this phone. Two apps are known even when they are not installed here. */
    fun installed(context: Context, apps: List<InstalledApp>): List<Checklist> = apps.filter { it.androidSupport && it.id != Tasks.APP }.mapNotNull { app ->
        val key = "${app.id}/${app.version}/${app.sha256}"
        cache[key] ?: runCatching { Checklist.read(JSONObject(File(context.filesDir, "extensions/${app.id}/${app.version}/android/app.json").readText()), app.id, app.name) }.getOrNull()?.also { cache[key] = it }
    }
    fun all(lists: List<Checklist>) = Checklist.KNOWN.filter { k -> lists.none { it.app == k.app } } + lists
}

/** Balance as the phone shows it. [balance] is null while it is switched off. */
internal class BalanceState(val on: Boolean, val balance: Balance?, val names: Map<String, String>) {
    fun nameOf(part: Part): String = (names[part.app] ?: part.app.replace('-', ' ').replaceFirstChar(Char::uppercase)).let { app -> if (part.label.isBlank() || part.label == app) app else "$app: ${part.label}" }
}

/**
 * Everything the pages know about Tasks, Attack Mode, the Grid and Balance, read once for all of them.
 * Nothing is calculated while no page looks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class Hub(private val context: Context, val dao: AnchorDao, private val apps: List<InstalledApp>, scope: CoroutineScope) {
    private val lists = Checklists.installed(context, apps)
    private val kinds = (Books.kinds(Tasks.APP, Tasks.KINDS) + Books.kinds(Attack.APP, Attack.KINDS) + Books.kinds(Grid.APP, Grid.KINDS) +
        Checklists.all(lists).flatMap { Books.kinds(it.app, it.kinds) }).distinct()

    private val book: StateFlow<Book?> = dao.observeRecordsOf(kinds).distinctUntilChanged().conflate().map { Books.of(it) }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** Changes when a new day may have begun. */
    private val minutes: Flow<LocalDateTime> = flow { while (true) { emit(LocalDateTime.now()); delay(20_000) } }

    val tasks: StateFlow<TasksModel?> = combine(book, minutes) { b, now -> b to now }.let { pairs ->
        var last: TasksModel? = null
        pairs.mapLatest { (b, now) ->
            if (b == null) null else {
                val known = last
                if (known != null && known.book === b && known.clock.day(now) == known.today) known
                else TasksModel(b, Others(b, lists), now).also { last = it }
            }
        }
    }.distinctUntilChanged { a, b -> a === b }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    val attack: StateFlow<AttackModel?> = book.mapLatest { it?.let(::AttackModel) }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)
    val grid: StateFlow<GridModel?> = book.mapLatest { it?.let(::GridModel) }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private val scoreTypes = (FocusScore.types + WritingScore.types + "day").distinct()
    private val kept = dao.observeRecordsOf(listOf("anchor/balance", "anchor/balance_month")).distinctUntilChanged()
    private val stamps = dao.observeStamps(scoreTypes).distinctUntilChanged().map { rows -> rows.filter { it.appId == FocusScore.appId || it.appId == WritingScore.appId } }.distinctUntilChanged()

    val balance: StateFlow<BalanceState?> = combine(tasks, kept, stamps, AccountApps.observe(dao), minutes.map { it.toLocalDate() }.distinctUntilChanged()) { model, rows, marks, account, today ->
        Inputs(model, rows, marks, account, today) }.conflate().mapLatest { it.build() }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private inner class Inputs(val model: TasksModel?, val rows: List<RecordEntity>, val stamps: List<RecordStamp>, val account: List<AccountApp>, val today: LocalDate) {
        suspend fun build(): BalanceState? {
            model ?: return null
            val saved = rows.firstOrNull { it.recordType == "balance" && it.id == AnchorIds.anchorRecordId("balance") }?.let { runCatching { JSONObject(it.payloadJson) }.getOrNull() }
            val rules = BalanceRules(saved)
            val names = account.associate { it.id to it.name } + apps.associate { it.id to it.name }
            if (!rules.on) return BalanceState(false, null, names)
            val months = KeptMonths(rows.filter { it.recordType == "balance_month" }.mapNotNull { runCatching { JSONObject(it.payloadJson) }.getOrNull() })
            val kits = apps.mapNotNull { app -> KitDefinition.load(context, app)?.takeIf { it.balance.isNotEmpty() && it.appId !in BalanceParts.OWN }?.let { kit -> kit to kit.score } }.filter { it.second != null }
            val live = kits.associate { (kit, rule) -> kit.appId to runCatching { rule!!.days(digests(rule, dao.stampsOf(kit.appId).filter { it.recordType in rule.types }))[today]?.score }.getOrNull() }
            val balance = BalanceParts(model, AttackModel(model.book), GridModel(model.book), months, account.associate { it.id to it.installed },
                scores(FocusScore), scores(WritingScore), kits.flatMap { it.first.balance }, live, today).balance(rules)
            (0L..13L).forEach { balance.day(today.minusDays(it)) }          // not while the page is being drawn
            return BalanceState(true, balance, names)
        }

        private suspend fun scores(rule: ScoreRule): Map<LocalDate, Double> =
            runCatching { rule.days(digests(rule, stamps.filter { it.appId == rule.appId && it.recordType in rule.types })).mapValues { it.value.score / 100 } }.getOrDefault(emptyMap())
    }

    private suspend fun digests(rule: ScoreRule, stamps: List<RecordStamp>): List<Digest> = stamps.mapNotNull { stamp ->
        val key = "${stamp.appId}/${stamp.recordType}/${stamp.id}"
        val mark = "${stamp.updatedAt}/${stamp.version}/${stamp.serverSeq}"
        val known = DIGESTS[key]
        val value = if (known != null && known.first == mark) known.second else {
            val payload = dao.record(stamp.appId, stamp.recordType, stamp.id)?.payloadJson
            // A record that cannot be read is skipped. It must never stop the page.
            runCatching { payload?.let { rule.digest(stamp.recordType, stamp.id, JSONObject(it)) } }.getOrNull().also { DIGESTS[key] = mark to it }
        }
        value?.let { Digest(stamp.recordType, stamp.id, it) }
    }

    private companion object { val DIGESTS = ConcurrentHashMap<String, Pair<String, Any?>>() }
}

/** Writes what the rules worked out. Every record gets its own, newer time, so the order survives the sync. */
internal suspend fun AnchorDao.write(changes: List<Change>) {
    if (changes.isEmpty()) return
    val now = System.currentTimeMillis()
    saveLocalChanges(changes.mapIndexed { index, c -> RecordEntity(c.app, c.kind, c.id, if (c.deleted) "{}" else c.payload.toString(), now + index, deleted = c.deleted) })
}
