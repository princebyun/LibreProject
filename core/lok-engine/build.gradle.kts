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

    testFixtures {
        enable = true
    }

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

    testFixturesImplementation(projects.core.model)
    testFixturesImplementation(libs.kotlinx.coroutines.core)

    testImplementation(testFixtures(projects.core.model))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
