plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.hilt)
}

android {
    namespace = "com.libreproject.core.common"
}

dependencies {
    api(projects.core.model)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
