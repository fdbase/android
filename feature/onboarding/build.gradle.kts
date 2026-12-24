plugins {
    alias(libs.plugins.fdbase.android.feature)
}

android {
    namespace = "com.fdbase.mobile.feature.onboarding"
}

dependencies {
    implementation(projects.core.network)
    implementation(projects.core.security)
}
