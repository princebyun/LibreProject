plugins {
    alias(libs.plugins.libre.jvm.library)
    // UnoContract and its table (src/testFixtures), also used by the other modules' unit tests.
    `java-test-fixtures`
}

dependencies {
    testImplementation(libs.junit)
}
