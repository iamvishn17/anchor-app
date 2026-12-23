package com.anchor.app.packages

internal fun validatePackageIdentity(id: String, version: String, name: String, publisher: String) {
    require(id.matches(Regex("[a-z0-9][a-z0-9-]{1,47}")) && id != "anchor") {
        "Invalid application ID."
    }
    require(version.matches(Regex("[0-9A-Za-z][0-9A-Za-z.+-]{0,31}"))) {
        "Invalid application version."
    }
    require(name.isNotBlank() && version.isNotBlank() && publisher.isNotBlank()) {
        "Package name, version and publisher are required."
    }
}

internal fun validatePackagePath(path: String) {
    val parts = path.split("/")
    require(path.isNotBlank() && !path.startsWith("/") &&
        parts.all { it.isNotEmpty() && it != "." && it != ".." } &&
        !path.contains('\\') && !path.contains(':')) {
        "Unsafe package path: $path"
    }
}

internal fun validatePackageIconPath(iconPath: String, declaredPaths: Set<String>) {
    validatePackagePathIfPresent(iconPath)
    require(iconPath.isBlank() || iconPath in declaredPaths) {
        "The Android icon must be included in the package file list."
    }
}

internal fun validateDeclaredAndroidEntry(entryPath: String, declaredPaths: Set<String>) {
    validatePackagePath(entryPath)
    require(entryPath in declaredPaths) {
        "The Android entry is not covered by the package checksum list."
    }
}

private fun validatePackagePathIfPresent(path: String) {
    if (path.isNotBlank()) validatePackagePath(path)
}
