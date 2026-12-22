plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.hilt)
    alias(libs.plugins.libre.android.ndk)
}

val skipExternalNativeBuild = providers.gradleProperty("skipExternalNativeBuild")
    .map { it.toBoolean() }
    .orElse(false)
    .get()

android {
    namespace = "com.libreproject.core.lok"

    if (!skipExternalNativeBuild) {
        externalNativeBuild {
            ndkBuild {
                path = file("src/main/cpp/Android.mk")
            }
        }
    }
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(testFixtures(projects.core.model))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
