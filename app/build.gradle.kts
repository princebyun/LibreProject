import java.util.Properties

plugins {
    alias(libs.plugins.libre.android.application)
    alias(libs.plugins.libre.android.compose)
    alias(libs.plugins.libre.android.hilt)
}

val keystoreProperties = Properties().apply {
    val propFile = rootProject.file("keystore.properties")
    if (propFile.exists()) {
        propFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.libreproject.app"

    defaultConfig {
        applicationId = "com.libreproject.app"
        versionCode = 1
        versionName = "1.0.0"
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
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.lokEngine)
    implementation(projects.core.documentCanvas)
    implementation(projects.core.jsdialogCompose)
    implementation(projects.core.data)
    implementation(projects.feature.home)
    implementation(projects.feature.suiteEditors)
    implementation(projects.feature.editorShell)
    implementation(projects.feature.baseStudio)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.window)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)

    testImplementation(libs.junit)
}
