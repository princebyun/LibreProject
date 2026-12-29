plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.hilt)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.room)
}

room {
    schemaDirectory("$projectDir/schemas")
}

android {
    namespace = "com.libreproject.core.data"
    // Shared test fakes (src/testFixtures), also used by the feature modules' unit tests.
    testFixtures.enable = true
    sourceSets {
        // Expose Room exported schema JSONs to local Robolectric MigrationTestHelper tests (G8).
        getByName("test").assets.srcDirs("$projectDir/schemas")
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.lokEngine)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.kotlinx.serialization.json)

    testFixturesImplementation(projects.core.common)
    testFixturesImplementation(libs.androidx.datastore)
    testFixturesImplementation(libs.junit)
    testFixturesImplementation(libs.kotlinx.coroutines.test)

    testImplementation(testFixtures(project))
    testImplementation(testFixtures(projects.core.lokEngine))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.room.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
}
