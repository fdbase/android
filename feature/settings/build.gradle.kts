plugins {
    alias(libs.plugins.fdbase.android.feature)
}

android {
    namespace = "com.fdbase.mobile.feature.settings"
}

dependencies {
    implementation(projects.core.network)
    implementation(projects.core.security)
    implementation(projects.core.database)
}
