plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.compose)
}

android {
    namespace = "com.libreproject.feature.suite"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.jsdialogCompose)
    implementation(projects.core.documentCanvas)
    implementation(projects.core.data)

    testImplementation(libs.junit)
}
