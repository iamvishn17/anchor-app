package com.anchor.app.packages

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Installs declarative .anc packages without executing package-supplied code.
 * All archive I/O and filesystem mutations run off the main thread.
 */
class PackageInstaller(private val context: Context) {
    suspend fun install(uri: Uri): String = withContext(Dispatchers.IO) {
        installBlocking(uri)
    }

    private fun installBlocking(uri: Uri): String {
        val token = UUID.randomUUID().toString()
        val incoming = File(context.cacheDir, "incoming-$token.anc")
        var staging: File? = null
        var archiveTemp: File? = null
        var registryTemp: File? = null
        var targetBackup: File? = null
        var archiveBackup: File? = null
        var registryBackup: File? = null
        var targetInstalled = false
        var archiveInstalled = false
        var registryInstalled = false
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(incoming).use { output -> copyLimited(input, output, MAX_ARCHIVE_BYTES) }
            } ?: throw IllegalArgumentException("Could not read the selected package.")

            ZipFile(incoming).use { zip ->
                val manifestEntry = zip.getEntry("manifest.json")
                    ?: throw IllegalArgumentException("This .anc package has no manifest.json.")
                val manifestText = zip.getInputStream(manifestEntry).use { readTextLimited(it, MAX_MANIFEST_BYTES) }
                val manifest = JSONObject(manifestText)
                val id = manifest.optString("id")
                val name = manifest.optString("name")
                val version = manifest.optString("version")
                val publisher = manifest.optString("publisher")
                require(id.matches(Regex("[a-z0-9][a-z0-9-]{1,47}")) && id != "anchor") {
                    "Invalid application ID."
                }
                require(version.matches(Regex("[0-9A-Za-z][0-9A-Za-z.+-]{0,31}"))) {
                    "Invalid application version."
                }
                require(name.isNotBlank() && publisher.isNotBlank()) {
                    "Package name and publisher are required."
                }
                val format = manifest.optInt("format", 0)
                require(format in 1..2) { "Unsupported .anc package format." }

                val declared = manifest.optJSONArray("files") ?: JSONArray()
                require(declared.length() > 0) { "The package does not declare any files." }
                val paths = linkedSetOf<String>()
                val entries = mutableListOf<Pair<String, java.util.zip.ZipEntry>>()
                var unpackedBytes = 0L
                for (index in 0 until declared.length()) {
                    val item = declared.getJSONObject(index)
                    val path = item.getString("path")
                    validatePath(path)
                    require(paths.add(path)) { "The package lists $path more than once." }
                    val extension = path.substringAfterLast('.', "").lowercase()
                    require(extension in ALLOWED_EXTENSIONS) { "Unsupported package file type: $path" }
                    if (format == 2) {
                        require(path.startsWith("windows/app/") || path.startsWith("android/")) {
                            "Invalid format-2 package path: $path"
                        }
                    } else {
                        require(path.startsWith("app/")) { "Legacy packages may only contain app/ files." }
                    }
                    val entry = zip.getEntry("files/$path") ?: zip.getEntry(path)
                        ?: throw IllegalArgumentException("Package file missing: $path")
                    require(!entry.isDirectory) { "Package file is a directory: $path" }
                    val expected = item.optString("sha256")
                    if (format == 2) require(expected.matches(Regex("[0-9a-fA-F]{64}"))) {
                        "Missing checksum for $path."
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    val actualBytes = zip.getInputStream(entry).use { input ->
                        val buffer = ByteArray(8192)
                        var count = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            count += read
                            unpackedBytes += read
                            require(unpackedBytes <= MAX_UNPACKED_BYTES) {
                                "Unpacked package exceeds 100 MB."
                            }
                            digest.update(buffer, 0, read)
                        }
                        count
                    }
                    require(entry.size < 0 || entry.size == actualBytes) {
                        "Package entry size is inconsistent: $path"
                    }
                    if (expected.isNotBlank()) {
                        val actual = digest.digest().joinToString("") { "%02x".format(it) }
                        require(actual.equals(expected, ignoreCase = true)) {
                            "Checksum failed for $path."
                        }
                    }
                    entries += path to entry
                }

                val platformList = manifest.optJSONArray("platforms") ?: JSONArray().put("windows")
                val declaresAndroid = (0 until platformList.length()).any {
                    platformList.optString(it) == "android"
                }
                val androidImplementation = manifest.optJSONObject("implementations")?.optJSONObject("android")
                val androidSupported = if (declaresAndroid && androidImplementation != null) {
                    val entryPath = androidImplementation.optString("entry")
                    require(entryPath in paths) {
                        "The Android entry is not covered by the package checksum list."
                    }
                    require(androidImplementation.optString("runtime") == "anchor.compose-schema.v1" &&
                        entryPath.startsWith("android/") && entryPath.endsWith(".json")) {
                        "This package declares an unsupported Android runtime."
                    }
                    val descriptorEntry = entries.first { it.first == entryPath }.second
                    val descriptor = JSONObject(zip.getInputStream(descriptorEntry).use {
                        readTextLimited(it, MAX_MANIFEST_BYTES)
                    })
                    require(descriptor.optString("runtime") == "anchor.compose-schema.v1" &&
                        descriptor.optString("app_id") == id) {
                        "The Android descriptor must contain a supported runtime and matching app_id."
                    }
                    true
                } else false
                require(!declaresAndroid || androidSupported) {
                    "The package declares Android support but has no supported Android implementation."
                }

                val declaredIcon = manifest.optJSONObject("icons")?.optString("android").orEmpty()
                val iconPath = declaredIcon.ifBlank {
                    if (format == 2 && "android/icon.png" in paths) "android/icon.png"
                    else manifest.optString("icon")
                }
                require(iconPath.isBlank() || iconPath in paths) {
                    "The Android icon must be included in the package file list."
                }

                val extensionsRoot = File(context.filesDir, "extensions").canonicalFile
                val appRoot = File(extensionsRoot, id).canonicalFile
                val target = File(appRoot, version).canonicalFile
                require(target.parentFile?.parentFile == extensionsRoot &&
                    target.parentFile?.name == id && target.name == version) {
                    "Unsafe application installation folder."
                }
                require(appRoot.mkdirs() || appRoot.isDirectory) {
                    "Could not create the application folder."
                }
                staging = File(appRoot, ".tmp-$token")
                require(staging!!.mkdirs()) { "Could not create the temporary application folder." }

                var extractedBytes = 0L
                for ((relativePath, entry) in entries) {
                    val output = File(staging, relativePath)
                    require(output.canonicalPath.startsWith(staging!!.canonicalPath + File.separator)) {
                        "Unsafe output path."
                    }
                    output.parentFile?.mkdirs()
                    val digest = MessageDigest.getInstance("SHA-256")
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(output).use { sink ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                extractedBytes += read
                                require(extractedBytes <= MAX_UNPACKED_BYTES) {
                                    "Unpacked package exceeds 100 MB."
                                }
                                digest.update(buffer, 0, read)
                                sink.write(buffer, 0, read)
                            }
                        }
                    }
                    val expected = declared.getJSONObject(entries.indexOfFirst { it.first == relativePath }).optString("sha256")
                    if (expected.isNotBlank()) {
                        val actual = digest.digest().joinToString("") { "%02x".format(it) }
                        require(actual.equals(expected, ignoreCase = true)) {
                            "Checksum failed while extracting $relativePath."
                        }
                    }
                }

                val packageDir = File(context.filesDir, "packages").apply { mkdirs() }
                val savedArchive = File(packageDir, "$id-$version.anc")
                archiveTemp = File(packageDir, ".$id-$version-$token.tmp")
                incoming.copyTo(archiveTemp!!, overwrite = true)
                val packageSha = sha256(archiveTemp!!)
                val signer = manifest.optJSONObject("signature")?.optString("key_id").orEmpty()

                val registry = File(context.filesDir, "installed-apps.json")
                val oldRegistry = if (registry.isFile) JSONArray(registry.readText()) else JSONArray()
                val updated = JSONArray()
                for (index in 0 until oldRegistry.length()) {
                    val existing = oldRegistry.getJSONObject(index)
                    if (existing.optString("id") != id) updated.put(existing)
                }
                updated.put(JSONObject()
                    .put("id", id).put("name", name).put("version", version)
                    .put("description", manifest.optString("description"))
                    .put("publisher", publisher).put("installedAt", System.currentTimeMillis())
                    .put("path", "extensions/$id/$version")
                    .put("packagePath", savedArchive.absolutePath)
                    .put("sha256", packageSha).put("signer", signer)
                    .put("platforms", platformList).put("androidSupport", androidSupported)
                    .put("iconPath", iconPath))
                registryTemp = File(context.filesDir, ".installed-apps-$token.tmp")
                registryTemp!!.writeText(updated.toString(2))

                if (target.exists()) {
                    targetBackup = File(appRoot, ".backup-$token")
                    require(target.renameTo(targetBackup!!)) { "Could not preserve the previous app version." }
                }
                if (savedArchive.exists()) {
                    archiveBackup = File(packageDir, ".backup-$id-$token")
                    require(savedArchive.renameTo(archiveBackup!!)) { "Could not preserve the previous package archive." }
                }
                if (registry.exists()) {
                    registryBackup = File(context.filesDir, ".installed-apps-$token.backup")
                    require(registry.renameTo(registryBackup!!)) { "Could not preserve the previous app registry." }
                }
                require(staging!!.renameTo(target)) { "Could not activate the new application version." }
                targetInstalled = true
                require(archiveTemp!!.renameTo(savedArchive)) { "Could not save the installed package archive." }
                archiveInstalled = true
                require(registryTemp!!.renameTo(registry)) { "Could not save the installed app registry." }
                registryInstalled = true

                targetBackup?.deleteRecursively()
                archiveBackup?.delete()
                registryBackup?.delete()
                appRoot.listFiles()?.filter {
                    it.isDirectory && it.name != version && !it.name.startsWith(".")
                }?.forEach { it.deleteRecursively() }
                packageDir.listFiles()?.filter {
                    it.isFile && it.name.startsWith("$id-") && it.name.endsWith(".anc") && it != savedArchive
                }?.forEach { it.delete() }
                return "$name installed successfully."
            }
        } catch (error: Exception) {
            val extensionsRoot = File(context.filesDir, "extensions")
            val appId = runCatching { JSONObject(ZipFile(incoming).use { zip ->
                zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() }
            }).optString("id") }.getOrNull()
            if (targetInstalled && appId != null) {
                File(extensionsRoot, "$appId/${JSONObject().optString("unused")}").deleteRecursively()
            }
            targetBackup?.let { backup ->
                val id = backup.parentFile?.name
                val version = backup.name
                if (id != null) {
                    val destination = File(extensionsRoot, "$id/$version")
                    if (!destination.exists()) backup.renameTo(destination)
                }
            }
            if (archiveInstalled) {
                val name = archiveTemp?.name?.removePrefix(".")?.substringBeforeLast("-") 
                if (name != null) File(context.filesDir, "packages/$name.anc").delete()
            }
            archiveBackup?.let { backup ->
                val destination = File(backup.parentFile, backup.name.removePrefix(".backup-").substringBeforeLast("-") + ".anc")
                if (!destination.exists()) backup.renameTo(destination)
            }
            if (registryInstalled) File(context.filesDir, "installed-apps.json").delete()
            registryBackup?.let { if (!File(context.filesDir, "installed-apps.json").exists()) it.renameTo(File(context.filesDir, "installed-apps.json")) }
            throw error
        } finally {
            incoming.delete()
            staging?.deleteRecursively()
            archiveTemp?.delete()
            registryTemp?.delete()
        }
    }

    private fun validatePath(path: String) {
        val parts = path.split("/")
        require(path.isNotBlank() && !path.startsWith("/") &&
            parts.all { it.isNotEmpty() && it != "." && it != ".." } &&
            !path.contains('\\') && !path.contains(':')) {
            "Unsafe package path: $path"
        }
    }

    private fun copyLimited(input: java.io.InputStream, output: FileOutputStream, limit: Long) {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= limit) { "Package exceeds the 50 MB limit." }
            output.write(buffer, 0, read)
        }
    }

    private fun readTextLimited(input: java.io.InputStream, limit: Int): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= limit) { "Package manifest is too large." }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MAX_ARCHIVE_BYTES = 50L * 1024 * 1024
        private const val MAX_UNPACKED_BYTES = 100L * 1024 * 1024
        private const val MAX_MANIFEST_BYTES = 1024 * 1024
        private val ALLOWED_EXTENSIONS = setOf("py", "json", "txt", "md", "qss", "png", "svg")
    }
}
