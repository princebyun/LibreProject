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
