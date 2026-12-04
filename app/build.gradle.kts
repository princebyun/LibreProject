plugins {
    alias(libs.plugins.libre.android.application)
    alias(libs.plugins.libre.android.compose)
    alias(libs.plugins.libre.android.hilt)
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

    buildTypes {
        release {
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
}
