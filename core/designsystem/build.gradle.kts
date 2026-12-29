plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.compose)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.libreproject.core.designsystem"
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

roborazzi {
    outputDir.set(file("src/test/snapshots"))
}

dependencies {
    api(projects.core.model)
    api(libs.androidx.compose.material.icons.extended)
    api(libs.androidx.compose.material3.window.size)

    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
