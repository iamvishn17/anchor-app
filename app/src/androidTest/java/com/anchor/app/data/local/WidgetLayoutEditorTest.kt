package com.anchor.app.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class WidgetLayoutEditorTest {
    @Test
    fun removingPhoneWidgetPreservesOtherPlatformWidgetsAndTheirOrder() {
        val source = """{"custom":"keep","widgets":[
            {"app":"focuslog","widget":"timer"},
            {"app":"task-tracker","widget":"today"},
            {"app":"usage-tracker","widget":"today"}
        ]}"""
        val changed = WidgetLayoutEditor.change(source, "task-tracker", "today", add = false)
        assertEquals(
            listOf("focuslog::timer", "usage-tracker::today"),
            WidgetLayoutEditor.placements(changed)
        )
        assertEquals("keep", JSONObject(changed).getString("custom"))
    }

    @Test
    fun addingWidgetKeepsUnknownEntriesAndDoesNotDuplicateExistingPlacement() {
        val source = """{"widgets":[
            {"app":"focuslog","widget":"timer"},
            {"app":"task-tracker","widget":"today"},
            {"legacy":"keep"}
        ]}"""
        val changed = WidgetLayoutEditor.change(source, "usage-tracker", "today", add = true)
        val placements = WidgetLayoutEditor.placements(changed)
        assertEquals(
            listOf("focuslog::timer", "task-tracker::today", "usage-tracker::today"),
            placements
        )
        assertTrue(JSONObject(changed).getJSONArray("widgets").getJSONObject(2).has("legacy"))
        val duplicate = WidgetLayoutEditor.change(changed, "focuslog", "timer", add = true)
        assertEquals(placements, WidgetLayoutEditor.placements(duplicate))
    }
}
