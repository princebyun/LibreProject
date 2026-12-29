plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.compose)
}

android {
    namespace = "com.libreproject.core.canvas"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.lokEngine)
    implementation(libs.androidx.core.ktx)

    testImplementation(testFixtures(projects.core.lokEngine))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
