import java.util.Properties

plugins {
    alias(libs.plugins.libre.android.application)
    alias(libs.plugins.libre.android.compose)
    alias(libs.plugins.libre.android.hilt)
}

val keystoreProperties = Properties().apply {
    val userHome = System.getProperty("user.home")
    val candidates = buildList {
        add(rootProject.file("keystore.properties"))
        System.getenv("LIBRE_KEYSTORE_PROPERTIES")?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
        if (!userHome.isNullOrBlank()) add(File(userHome, ".libre-signing/keystore.properties"))
        add(File("/home/droid/.libre-signing/keystore.properties"))
    }
    val propFile = candidates.firstOrNull { it.isFile }
    if (propFile != null) {
        propFile.inputStream().use { load(it) }
    }
}

fun resolveGitOutput(vararg args: String): String? = runCatching {
    val process = ProcessBuilder(listOf("git") + args)
        .directory(rootProject.projectDir)
        .redirectErrorStream(true)
        .start()
    val out = process.inputStream.bufferedReader().readText().trim()
    if (process.waitFor() == 0 && out.isNotBlank()) out else null
}.getOrNull()

val resolvedVersionCode: Int = providers.gradleProperty("appVersionCode").orNull?.toIntOrNull()
    ?: resolveGitOutput("rev-list", "--count", "HEAD")?.toIntOrNull()?.coerceAtLeast(1)
    ?: 1

val resolvedGitCommit: String = providers.gradleProperty("appGitCommit").orNull?.takeIf { it.isNotBlank() }
    ?: resolveGitOutput("rev-parse", "--short", "HEAD")
    ?: "local"

android {
    namespace = "com.libreproject.app"

    defaultConfig {
        applicationId = "com.libreproject.app"
        versionCode = resolvedVersionCode
        versionName = "1.0.0"
        resValue("string", "app_build_git_commit", resolvedGitCommit)
    }

    androidResources {
        // Keep LibreOffice UNO type registries, resources, and native libraries uncompressed for mmap loading.
        noCompress += listOf("rdb", "res", "xcd", "so")
    }

    bundle {
        abi {
            enableSplit = true
        }
        density {
            enableSplit = true
        }
        language {
            // Preserve all locale resources for multi-language document editing and spell/UI switching.
            enableSplit = false
        }
    }

    signingConfigs {
        create("release") {
            val rawStorePath = keystoreProperties.getProperty("storeFile")
            if (!rawStorePath.isNullOrBlank()) {
                val directFile = file(rawStorePath)
                storeFile = if (directFile.isAbsolute || directFile.exists()) {
                    directFile
                } else {
                    rootProject.file(rawStorePath)
                }
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (!keystoreProperties.getProperty("storeFile").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // What :benchmark measures: the release build, installed next to the user's own app.
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            // A baseline profile is recorded with the names the source uses.
            if (providers.gradleProperty("baselineProfile").orNull.toBoolean()) {
                isMinifyEnabled = false
                isShrinkResources = false
            }
        }
    }

    // The release scripts copy the engine into the source tree; measuring takes it from its cache.
    val enginePrebuilt = providers.environmentVariable("LIBRE_LOK_PREBUILT_DIR").map(::File)
        .getOrElse(File(System.getProperty("user.home"), ".libre-lok-prebuilt/26.2.7.3"))
    if (enginePrebuilt.isDirectory) {
        sourceSets.getByName("benchmark") {
            jniLibs.srcDir(enginePrebuilt.resolve("jniLibs"))
            assets.srcDir(enginePrebuilt.resolve("assets"))
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.lokEngine)
    implementation(projects.core.data)
    implementation(projects.feature.home)
    implementation(projects.feature.editorShell)
    implementation(projects.feature.baseStudio)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.profileinstaller)

    testImplementation(libs.junit)
}
