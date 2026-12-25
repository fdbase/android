plugins {
    alias(libs.plugins.fdbase.android.feature)
}

android {
    namespace = "com.fdbase.mobile.feature.onboarding"
}

dependencies {
    implementation(projects.core.toneir)
    implementation(projects.core.network)
    implementation(projects.core.security)
    implementation(projects.core.database)
    implementation(projects.core.diagnostics)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
