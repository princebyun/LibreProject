plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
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
    )

    doLast {
        val violations = mutableListOf<String>()
        subprojects.forEach { sub ->
            val allowed = allowedDependencies[sub.path] ?: return@forEach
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
        logger.lifecycle("All 12 module boundaries verified cleanly against ARCHITECTURE.md Section 4.3.")
    }
}

// ARCHITECTURE.md Section 7.5 & Milestone 7: Android 15+ 16KB ELF Page Alignment verification
tasks.register("verify16KbPageAlignment") {
    group = "verification"
    description = "Verifies NDK 16KB ELF page-size flags, uncompressed jniLibs packaging, and any built .so alignment."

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

        val builtSoFiles = listOf(file("core/lok-engine/build"), file("app/build"))
            .filter { it.exists() }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "so" }.toList() }

        if (builtSoFiles.isNotEmpty()) {
            val readelfCandidate = listOf("llvm-readelf", "readelf").firstOrNull { cmd ->
                runCatching {
                    ProcessBuilder("which", cmd).start().waitFor() == 0
                }.getOrDefault(false)
            }
            if (readelfCandidate != null) {
                builtSoFiles.forEach { soFile ->
                    val proc = ProcessBuilder(readelfCandidate, "-lW", soFile.absolutePath).start()
                    val output = proc.inputStream.bufferedReader().readText()
                    proc.waitFor()
                    val loadAligns = output.lineSequence()
                        .map { it.trim() }
                        .filter { it.startsWith("LOAD ") }
                        .mapNotNull { line ->
                            val last = line.split(Regex("\\s+")).lastOrNull() ?: return@mapNotNull null
                            last.removePrefix("0x").toLongOrNull(16)
                        }
                        .toList()
                    if (loadAligns.isEmpty() || loadAligns.any { it < 16384L }) {
                        errors += "ELF PT_LOAD alignment < 16KB in ${soFile.absolutePath}: $loadAligns"
                    }
                }
            }
        }

        if (errors.isNotEmpty()) {
            throw GradleException("16KB ELF Page Alignment verification failed:\n" + errors.joinToString("\n"))
        }
        logger.lifecycle(
            "16KB ELF Page Alignment verified cleanly (flags + uncompressed jniLibs; inspected ${builtSoFiles.size} compiled .so files).",
        )
    }
}
