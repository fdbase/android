plugins {
    alias(libs.plugins.fdbase.android.library)
    alias(libs.plugins.fdbase.android.compose)
}

android {
    namespace = "com.fdbase.mobile.core.toneir"
}

dependencies {
    api(projects.core.tone)
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(libs.kotlinx.serialization.json)
}
