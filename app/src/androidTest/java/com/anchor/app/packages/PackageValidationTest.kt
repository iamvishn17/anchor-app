package com.anchor.app.packages

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import org.junit.Assert.assertEquals
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class PackageValidationTest {
    @Test
    fun acceptsSafePackageIdentityAndPaths() {
        validatePackageIdentity("doc-writer", "2.0.0", "Doc Writer", "ANCHOR")
        validatePackagePath("android/app.json")
        validatePackagePath("windows/app/main.py")
        validateDeclaredAndroidEntry("android/app.json", setOf("android/app.json"))
        validatePackageIconPath("android/icon.png", setOf("android/icon.png"))
    }

    @Test
    fun rejectsTraversalAndMalformedVersionPaths() {
        listOf("../..", "1/2", "android/../manifest.json", "android//app.json", "/absolute/file").forEach { path ->
            expectFailure { validatePackagePath(path) }
        }
        expectFailure { validatePackageIdentity("doc-writer", "../..", "Doc Writer", "ANCHOR") }
        expectFailure { validatePackageIdentity("doc-writer", "1/2", "Doc Writer", "ANCHOR") }
        expectFailure { validatePackageIdentity("anchor", "1.0.0", "ANCHOR", "ANCHOR") }
        expectFailure { validatePackageIdentity("valid-app", "1.0.0", "", "ANCHOR") }
        expectFailure { validatePackageIdentity("valid-app", "1.0.0", "App", "") }
    }

    @Test
    fun refusesIconAndAndroidEntryOutsideDeclaredFiles() {
        expectFailure { validatePackageIconPath("../../installed-apps.json", setOf("android/app.json")) }
        expectFailure { validateDeclaredAndroidEntry("android/missing.json", setOf("android/app.json")) }
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected package validation to fail.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
