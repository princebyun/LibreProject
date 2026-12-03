plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.hilt)
    alias(libs.plugins.libre.android.ndk)
}

android {
    namespace = "com.libreproject.core.lok"

    externalNativeBuild {
        ndkBuild {
            path = file("src/main/cpp/Android.mk")
        }
    }
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
