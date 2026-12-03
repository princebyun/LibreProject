plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.libreproject.core.jsdialog"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
