plugins {
    alias(libs.plugins.libre.android.library)
    alias(libs.plugins.libre.android.compose)
}

android {
    namespace = "com.libreproject.core.designsystem"
}

dependencies {
    api(projects.core.model)
    api(libs.androidx.compose.material.icons.extended)
    api(libs.androidx.compose.material3.window.size)
    api(libs.androidx.compose.material3.adaptive)
    api(libs.androidx.compose.material3.adaptive.layout)
    api(libs.androidx.compose.material3.adaptive.navigation)
}
