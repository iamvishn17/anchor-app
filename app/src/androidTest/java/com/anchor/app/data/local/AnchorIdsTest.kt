package com.anchor.app.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import org.junit.Assert.assertEquals
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class AnchorIdsTest {
    @Test
    fun deterministicIdsMatchTheWindowsApplicationContract() {
        assertEquals(
            "75e80cb4-338f-5120-b9e3-6a69311eb66d",
            AnchorIds.anchorRecordId("layout:dashboard")
        )
        assertEquals(
            "17e2dd1f-90f0-587e-9ab2-a31320cd675d",
            AnchorIds.anchorRecordId("layout:services")
        )
        assertEquals(
            "80e02ca9-089c-5412-80dd-4c2c32fd9548",
            AnchorIds.anchorRecordId("productivity-apps")
        )
        assertEquals(
            "c08a597f-9a77-50c1-a2ae-ab34703fc345",
            AnchorIds.installedAppRecordId("task-tracker")
        )
    }
}
