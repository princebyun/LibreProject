plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.room) apply false
}

// ARCHITECTURE.md Section 4.3 dependency boundary verification task
tasks.register("verifyModuleDependencies") {
    group = "verification"
    description = "Verifies module dependency rules defined in ARCHITECTURE.md Section 4.3."

    val allowedDependencies: Map<String, Set<String>> = mapOf(
        ":core:model" to emptySet(),
        ":core:common" to setOf(":core:model"),
        ":core:designsystem" to setOf(":core:model"),
        ":core:lok-engine" to setOf(":core:model", ":core:common"),
        ":core:document-canvas" to setOf(":core:model", ":core:common", ":core:designsystem", ":core:lok-engine"),
        ":core:jsdialog-compose" to setOf(":core:model", ":core:common", ":core:designsystem"),
        ":core:data" to setOf(":core:model", ":core:common", ":core:lok-engine"),
        ":feature:home" to setOf(":core:model", ":core:common", ":core:designsystem", ":core:data"),
        ":feature:suite-editors" to setOf(
            ":core:model",
            ":core:common",
            ":core:designsystem",
            ":core:jsdialog-compose",
            ":core:document-canvas",
            ":core:data",
        ),
        ":feature:editor-shell" to setOf(
            ":feature:suite-editors",
            ":core:model",
            ":core:common",
            ":core:designsystem",
            ":core:jsdialog-compose",
            ":core:document-canvas",
            ":core:data",
            ":core:lok-engine",
        ),
        ":feature:base-studio" to setOf(
            ":feature:editor-shell",
            ":core:model",
            ":core:common",
            ":core:designsystem",
            ":core:jsdialog-compose",
            ":core:data",
            ":core:lok-engine",
        ),
        // Measures the installed app from outside; nothing may depend on it.
        ":benchmark" to setOf(":core:common"),
    )

    doLast {
        val violations = mutableListOf<String>()
        var verifiedCount = 0
        subprojects.forEach { sub ->
            if (sub.path == ":app" || sub.subprojects.isNotEmpty()) return@forEach
            val allowed = allowedDependencies[sub.path]
            if (allowed == null) {
                violations += "${sub.path} is not listed in verifyModuleDependencies.allowedDependencies"
                return@forEach
            }
            verifiedCount++
            val actual = sub.configurations
                .filter { it.name in setOf("api", "implementation", "compileOnly", "runtimeOnly") }
                .flatMap { it.dependencies.withType(org.gradle.api.artifacts.ProjectDependency::class.java) }
                .map { it.path }
                .toSet()

            val disallowed = actual - allowed
            if (disallowed.isNotEmpty()) {
                violations += "${sub.path} has forbidden dependencies: $disallowed (allowed: $allowed)"
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Architecture module boundary violations detected:\n" + violations.joinToString("\n"),
            )
        }
        logger.lifecycle("All $verifiedCount module boundaries verified cleanly against ARCHITECTURE.md Section 4.3.")
    }
}

subprojects {
    tasks.matching { it.name == "check" }.configureEach {
        dependsOn(rootProject.tasks.named("verifyModuleDependencies"))
    }
}

// ARCHITECTURE.md Section 7.5 & Milestone 7: Android 15+ 16KB ELF Page Alignment verification
tasks.register("verify16KbPageAlignment") {
    group = "verification"
    description = "Verifies NDK 16KB ELF page-size flags, 64-bit ABI filtering, uncompressed jniLibs packaging, and built .so/APK/AAB alignment."

    doLast {
        val androidMk = file("core/lok-engine/src/main/cpp/Android.mk")
        val applicationMk = file("core/lok-engine/src/main/cpp/Application.mk")
        val appPlugin = file("build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt")
        val ndkPlugin = file("build-logic/convention/src/main/kotlin/AndroidNdkConventionPlugin.kt")

        val errors = mutableListOf<String>()
        if (!androidMk.exists() || !androidMk.readText().contains("-Wl,-z,max-page-size=16384")) {
            errors += "Missing -Wl,-z,max-page-size=16384 in core/lok-engine/src/main/cpp/Android.mk"
        }
        val appMkText = if (applicationMk.exists()) applicationMk.readText() else ""
        if (!appMkText.contains("arm64-v8a") || Regex("""\b(armeabi-v7a|x86)\b""").containsMatchIn(appMkText)) {
            errors += "Application.mk must target 64-bit ABIs (arm64-v8a, x86_64) only."
        }
        listOf(appPlugin, ndkPlugin).forEach { pluginFile ->
            if (!pluginFile.exists() || !pluginFile.readText().contains("useLegacyPackaging = false")) {
                errors += "Missing useLegacyPackaging = false in ${pluginFile.path}"
            }
        }
        val appPluginText = if (appPlugin.exists()) appPlugin.readText() else ""
        if (!appPluginText.contains("abiFilters") ||
            !appPluginText.contains("arm64-v8a") ||
            !appPluginText.contains("x86_64")
        ) {
            errors += "AndroidApplicationConventionPlugin.kt must restrict defaultConfig.ndk.abiFilters to arm64-v8a and x86_64."
        }

        val builtSoFiles = listOf(file("core/lok-engine/build"), file("app/build"))
            .filter { it.exists() }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "so" }.toList() }

        val packagedArchives = file("app/build/outputs")
            .takeIf { it.exists() }
            ?.walkTopDown()
            ?.filter { it.isFile && (it.extension == "apk" || it.extension == "aab") }
            ?.toList()
            .orEmpty()

        fun resolveReadelfPath(): String? {
            val isWindows = System.getProperty("os.name").lowercase().contains("win")
            val sdkCandidates = mutableListOf<String>()
            val localProps = file("local.properties")
            if (localProps.exists()) {
                val props = java.util.Properties()
                localProps.inputStream().use { props.load(it) }
                props.getProperty("sdk.dir")?.takeIf { it.isNotBlank() }?.let { sdkCandidates += it }
            }
            System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkCandidates += it }
            System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }?.let { sdkCandidates += it }

            val targetNames = if (isWindows) {
                setOf("llvm-readelf.exe", "llvm-readelf")
            } else {
                setOf("llvm-readelf")
            }
            for (sdkPath in sdkCandidates.distinct()) {
                val ndkDir = java.io.File(sdkPath, "ndk")
                if (!ndkDir.isDirectory) continue
                val versionDirs = ndkDir.listFiles()
                    ?.filter { it.isDirectory }
                    ?.sortedByDescending { it.name }
                    .orEmpty()
                for (versionDir in versionDirs) {
                    val found = versionDir.walkTopDown()
                        .firstOrNull { it.isFile && it.name in targetNames }
                    if (found != null) return found.absolutePath
                }
            }

            val lookupCmd = if (isWindows) "where.exe" else "which"
            val pathCandidates = if (isWindows) {
                listOf("llvm-readelf.exe", "llvm-readelf", "readelf.exe", "readelf")
            } else {
                listOf("llvm-readelf", "readelf")
            }
            for (cmd in pathCandidates) {
                val resolved = runCatching {
                    val proc = ProcessBuilder(lookupCmd, cmd).start()
                    val firstLine = proc.inputStream.bufferedReader().readLines().firstOrNull { it.isNotBlank() }?.trim()
                    if (proc.waitFor() == 0 && !firstLine.isNullOrBlank()) firstLine else null
                }.getOrNull()
                if (resolved != null) return resolved
            }
            return null
        }

        val readelfPath = if (builtSoFiles.isNotEmpty() || packagedArchives.isNotEmpty()) {
            resolveReadelfPath()
        } else {
            null
        }

        if ((builtSoFiles.isNotEmpty() || packagedArchives.isNotEmpty()) && readelfPath == null) {
            errors += "Neither llvm-readelf nor readelf found (checked NDK under local.properties/ANDROID_HOME and PATH) to inspect ${builtSoFiles.size} loose .so files and ${packagedArchives.size} packaged archive(s)."
        }

        fun verifyElfFile(label: String, soFile: java.io.File) {
            val tool = readelfPath ?: return
            val proc = ProcessBuilder(tool, "-lW", soFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            val loadAligns = output.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("LOAD ") }
                .mapNotNull { line ->
                    val last = line.split(Regex("\\s+")).lastOrNull() ?: return@mapNotNull null
                    last.removePrefix("0x").toLongOrNull(16)
                }
                .toList()
            if (exitCode != 0 || loadAligns.isEmpty() || loadAligns.any { it < 16384L }) {
                errors += "ELF PT_LOAD alignment < 16KB in $label: $loadAligns"
            }
        }

        var packagedSoCount = 0
        if (readelfPath != null) {
            builtSoFiles.forEach { soFile ->
                verifyElfFile(soFile.absolutePath, soFile)
            }

            val supported64BitAbis = setOf("arm64-v8a", "x86_64")
            val configuredAbis = providers.gradleProperty("abiList")
                .orNull
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?.takeIf { it.isNotEmpty() }
                ?: supported64BitAbis
            if (!configuredAbis.all { it in supported64BitAbis }) {
                errors += "Disallowed ABI in -PabiList=$configuredAbis (allowed: $supported64BitAbis)"
            }
            val abiRegex = Regex("""(?:^|/)lib/([^/]+)/([^/]+\.so)$""")
            packagedArchives.forEach { archive ->
                java.util.zip.ZipFile(archive).use { zip ->
                    val soEntries = zip.entries().asSequence()
                        .filter { !it.isDirectory && it.name.endsWith(".so") }
                        .toList()
                    if (soEntries.isEmpty()) {
                        errors += "No native .so libraries found inside ${archive.path}"
                    }
                    val lokBridgeAbis = mutableSetOf<String>()
                    soEntries.forEach { entry ->
                        val match = abiRegex.find(entry.name)
                        val abi = match?.groupValues?.get(1)
                        val soName = match?.groupValues?.get(2)
                        if (abi == null || abi !in configuredAbis) {
                            errors += "Disallowed ABI native library in ${archive.name}: ${entry.name} (allowed: $configuredAbis)"
                        } else if (soName == "liblok_bridge.so") {
                            lokBridgeAbis += abi
                        }
                        if (archive.extension == "apk" && entry.method != java.util.zip.ZipEntry.STORED) {
                            errors += "Compressed .so inside APK (must be STORED for Android 15+ mmap): ${archive.name}!${entry.name}"
                        }
                        val tempFile = java.nio.file.Files.createTempFile("elf16k_", ".so").toFile()
                        try {
                            zip.getInputStream(entry).use { input ->
                                tempFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            verifyElfFile("${archive.name}!${entry.name}", tempFile)
                            packagedSoCount++
                        } finally {
                            tempFile.delete()
                        }
                    }
                    configuredAbis.forEach { requiredAbi ->
                        if (requiredAbi !in lokBridgeAbis) {
                            errors += "Missing liblok_bridge.so for ABI $requiredAbi in ${archive.name}"
                        }
                    }
                }
            }
        }

        if (errors.isNotEmpty()) {
            throw GradleException("16KB ELF Page Alignment verification failed:\n" + errors.joinToString("\n"))
        }
        val toolName = readelfPath?.let { java.io.File(it).name } ?: "none"
        logger.lifecycle(
            "16KB ELF Page Alignment verified cleanly (flags + 64-bit ABIs + uncompressed jniLibs; tool=$toolName; inspected ${builtSoFiles.size} loose .so files and $packagedSoCount packaged .so entries across ${packagedArchives.size} archive(s)).",
        )
    }
}
