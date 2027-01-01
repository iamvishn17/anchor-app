package com.anchor.app.hub

import android.content.Context
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.OutboxEntity
import com.anchor.app.loadApps
import com.anchor.app.rules.Others
import com.anchor.app.rules.Tasks
import com.anchor.app.rules.TasksActions
import com.anchor.app.rules.TasksModel
import com.anchor.app.rules.text
import java.time.LocalDateTime
import org.json.JSONObject

/**
 * Keeps the list of Tasks in order. It runs only right after the changes of the other devices have arrived, so that
 * nothing is deleted here that was finished somewhere else.
 */
internal object TaskKeeper {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("anchor_account_state", Context.MODE_PRIVATE)

    /** The server kept a newer deletion instead of this phone's finish. Whether the task had run out is known after the pull. */
    fun noteLost(context: Context, operation: OutboxEntity, serverDeleted: Boolean) {
        if (!serverDeleted || operation.appId != Tasks.APP || operation.recordType != "task" || operation.action != "upsert") return
        val lost = runCatching { JSONObject(operation.payloadJson ?: return) }.getOrNull() ?: return
        if (lost.text("status") != "done") return
        val all = JSONObject(prefs(context).getString("lost_finishes", "{}")!!).put(operation.recordId, lost)
        prefs(context).edit().putString("lost_finishes", all.toString()).commit()
    }

    /** Returns whether there is something new to send. */
    suspend fun afterPull(context: Context, dao: AnchorDao, account: String, now: LocalDateTime = LocalDateTime.now()): Boolean {
        val lists = Checklists.installed(context, loadApps(context))
        val kinds = Books.kinds(Tasks.APP, Tasks.KINDS) + Checklists.all(lists).flatMap { Books.kinds(it.app, it.kinds) }
        val book = Books.read(dao, kinds)
        if (!book.has(Tasks.APP)) return false
        val model = TasksModel(book, Others(book, lists), now)
        val actions = TasksActions(model)
        val lost = JSONObject(prefs(context).getString("lost_finishes", "{}")!!)
        val rescued = lost.keys().asSequence().toList().flatMap { actions.rescue(it, lost.getJSONObject(it)) }
        // Items of other apps join a day once, so that the person can take them off again.
        val day = "$account/${model.today}"
        val firstToday = prefs(context).getString("joined", null) != day
        val deleted = if (firstToday) dao.deletedIds(Tasks.APP, "pick").toSet() else emptySet()
        val changes = rescued + actions.settle { it in deleted }.filter { firstToday || it.kind != "pick" }
            .filter { c -> rescued.none { it.kind == c.kind && it.id == c.id } }
        dao.write(changes)
        prefs(context).edit().remove("lost_finishes").putString("joined", day).commit()
        return changes.isNotEmpty()
    }
}
