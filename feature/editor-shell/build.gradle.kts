plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.compose)
    alias(libs.plugins.libre.android.hilt)
}

android {
    namespace = "com.libreproject.feature.editorshell"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.lokEngine)
    implementation(projects.core.documentCanvas)
    implementation(projects.core.jsdialogCompose)
    implementation(projects.core.data)
    implementation(projects.feature.suiteEditors)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)

    testImplementation(testFixtures(projects.core.model))
    testImplementation(testFixtures(projects.core.data))
    testImplementation(testFixtures(projects.core.lokEngine))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
