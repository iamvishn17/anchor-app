package com.anchor.app.testutil

import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Help with the machine the tests run on: its own error boxes, its screen size and pictures of the screen. */
internal object Emulator {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    fun shell(command: String) { automation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }

    /** The launcher of the emulator sometimes hangs. Its error box covers ANCHOR and takes the keys. */
    fun clearErrorBoxes() {
        repeat(3) {
            val root = automation.rootInActiveWindow ?: return
            if (root.findAccessibilityNodeInfosByText("responding").isNullOrEmpty()) return
            root.findAccessibilityNodeInfosByText("Wait").orEmpty().forEach { node ->
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            Thread.sleep(700)
        }
    }

    fun picture(name: String) {
        clearErrorBoxes()
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val full = automation.takeScreenshot() ?: return
        val width = if (full.width > full.height) 1100 else 480
        File(folder).mkdirs()
        File(folder, "$name.jpg").outputStream().use {
            Bitmap.createScaledBitmap(full.copy(Bitmap.Config.ARGB_8888, false), width, width * full.height / full.width, true).compress(Bitmap.CompressFormat.JPEG, 72, it)
        }
    }
}
