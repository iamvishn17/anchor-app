package com.anchor.app.packages

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class PackageInstallerAtomicityTest {
    @Test
    fun rejectedUpdateLeavesThePreviouslyInstalledVersionIntact() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appId = "atomic-install-test"
        val appRoot = File(context.filesDir, "extensions/$appId")
        val packageDir = File(context.filesDir, "packages")
        val registry = File(context.filesDir, "installed-apps.json")
        val originalRegistry = if (registry.isFile) registry.readBytes() else null
        appRoot.deleteRecursively()
        File(packageDir, "$appId-1.0.0.anc").delete()

        val validArchive = createPackage(context.cacheDir, appId, "1.0.0", corruptChecksum = false)
        val brokenArchive = createPackage(context.cacheDir, appId, "1.1.0", corruptChecksum = true)
        try {
            PackageInstaller(context).install(Uri.fromFile(validArchive))
            val oldDescriptor = File(appRoot, "1.0.0/android/app.json")
            assertTrue(oldDescriptor.isFile)

            var refused = false
            try {
                PackageInstaller(context).install(Uri.fromFile(brokenArchive))
            } catch (_: IllegalArgumentException) {
                refused = true
            }
            assertTrue("The bad package should be refused.", refused)
            assertTrue("The previous app version must remain installed.", oldDescriptor.isFile)
            assertFalse("The refused version must not leave a partial folder.", File(appRoot, "1.1.0").exists())

            val installed = JSONArray(registry.readText())
            val entry = (0 until installed.length()).mapNotNull { installed.optJSONObject(it) }
                .first { it.optString("id") == appId }
            assertTrue(entry.optString("version") == "1.0.0")
        } finally {
            appRoot.deleteRecursively()
            File(packageDir, "$appId-1.0.0.anc").delete()
            File(packageDir, "$appId-1.1.0.anc").delete()
            if (originalRegistry == null) registry.delete() else registry.writeBytes(originalRegistry)
            validArchive.delete()
            brokenArchive.delete()
        }
    }

    @Test
    fun traversalVersionsReservedIdsAndUnsafeIconsDoNotChangeAppFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = File(context.filesDir, "installed-apps.json")
        val extensions = File(context.filesDir, "extensions")
        val packages = File(context.filesDir, "packages")
        val registryBefore = if (registry.isFile) registry.readBytes() else null
        val extensionNamesBefore = extensions.listFiles()?.map { it.name }?.toSet().orEmpty()
        val packageNamesBefore = packages.listFiles()?.map { it.name }?.toSet().orEmpty()
        val malicious = listOf(
            createPackage(context.cacheDir, "unsafe-version", "../..", false, archiveName = "unsafe-version-a.anc"),
            createPackage(context.cacheDir, "unsafe-version", "1/2", false, archiveName = "unsafe-version-b.anc"),
            createPackage(context.cacheDir, "anchor", "1.0.0", false, archiveName = "reserved-anchor.anc"),
            createPackage(context.cacheDir, "unsafe-icon", "1.0.0", false,
                iconPathOverride = "../../installed-apps.json", archiveName = "unsafe-icon.anc")
        )
        try {
            malicious.forEach { archive ->
                var refused = false
                try {
                    PackageInstaller(context).install(Uri.fromFile(archive))
                } catch (_: IllegalArgumentException) {
                    refused = true
                }
                assertTrue("Unsafe package ${archive.name} should be refused.", refused)
            }
            if (registryBefore == null) assertFalse(registry.exists())
            else org.junit.Assert.assertArrayEquals(registryBefore, registry.readBytes())
            assertEquals(extensionNamesBefore, extensions.listFiles()?.map { it.name }?.toSet().orEmpty())
            assertEquals(packageNamesBefore, packages.listFiles()?.map { it.name }?.toSet().orEmpty())
        } finally {
            malicious.forEach { it.delete() }
        }
    }

    private fun createPackage(
        directory: File, appId: String, version: String, corruptChecksum: Boolean,
        iconPathOverride: String? = null, archiveName: String? = null
    ): File {
        val descriptor = JSONObject()
            .put("runtime", "anchor.compose-schema.v1")
            .put("schema", 2)
            .put("app_id", appId)
            .put("record_type", "note")
            .put("fields", JSONArray())
            .put("screens", JSONArray().put(JSONObject()
                .put("id", "home")
                .put("components", JSONArray().put(JSONObject().put("type", "text").put("text", "Test")))))
            .put("widgets", JSONArray())
        val bytes = descriptor.toString().toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val fileList = JSONArray().put(JSONObject()
            .put("path", "android/app.json")
            .put("sha256", if (corruptChecksum) "0".repeat(64) else digest))
        val manifest = JSONObject()
            .put("format", 2)
            .put("id", appId)
            .put("name", "Atomic Test")
            .put("version", version)
            .put("publisher", "ANCHOR Test")
            .put("platforms", JSONArray().put("android"))
            .put("implementations", JSONObject().put("android", JSONObject()
                .put("runtime", "anchor.compose-schema.v1")
                .put("entry", "android/app.json")))
            .put("files", fileList)
        if (iconPathOverride != null) manifest.put("icon", iconPathOverride)
        val archive = File(directory, archiveName ?: "$appId-$version.anc")
        ZipOutputStream(FileOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("files/android/app.json"))
            zip.write(bytes)
            zip.closeEntry()
        }
        return archive
    }
}
