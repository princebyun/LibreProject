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
    alias(libs.plugins.roborazzi) apply false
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

// ARCHITECTURE.md Section 7.5 & Milestone 7: Android 15+ 16KB ELF Page Alignment verification (#61)
tasks.register("verify16KbPageAlignment") {
    group = "verification"
    description = "Verifies NDK 16KB ELF page-size flags, 64-bit ABI filtering, uncompressed jniLibs packaging, and built .so/APK/AAB alignment."

    val verifierFile = file("scripts/Verify16KbElfAlignment.java")
    val abiListProvider = providers.gradleProperty("abiList")

    doLast {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val javaBin = java.io.File(System.getProperty("java.home"), if (isWindows) "bin/java.exe" else "bin/java")
        val cmd = mutableListOf(
            javaBin.absolutePath,
            verifierFile.absolutePath,
            "--root",
            rootDir.absolutePath,
        )
        abiListProvider.orNull?.takeIf { it.isNotBlank() }?.let {
            cmd += "--allowed-abis"
            cmd += it
        }
        val proc = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText().trim()
        val exitCode = proc.waitFor()
        if (exitCode != 0) {
            throw GradleException(output.ifEmpty { "16KB ELF Page Alignment verification failed (exit $exitCode)" })
        }
        logger.lifecycle(output)
    }
}
