package com.anchor.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anchor.app.data.local.AnchorDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class TasksPersistenceTest {
    @Test
    fun nativeTasksCanBeCreatedStartedFinishedReopenedAndDeleted() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val tasks = TaskDatabase(context, database.dao())
            tasks.add("Test ANCHOR task", "", 1)
            var current = tasks.all().single()
            assertEquals("todo", current.status)

            tasks.advance(current.id, current.status)
            current = tasks.all().single()
            assertEquals("doing", current.status)

            tasks.advance(current.id, current.status)
            current = tasks.all().single()
            assertEquals("done", current.status)
            assertTrue(!current.finishedAt.isNullOrBlank())

            tasks.advance(current.id, current.status)
            current = tasks.all().single()
            assertEquals("todo", current.status)

            tasks.delete(current.id)
            assertTrue(tasks.all().isEmpty())
        } finally {
            database.close()
        }
    }
}
