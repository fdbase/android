plugins {
    alias(libs.plugins.fdbase.android.feature)
}

android {
    namespace = "com.fdbase.mobile.feature.voicecapture"
}

dependencies {
    implementation(projects.core.toneir)
    implementation(projects.core.network)
    implementation(projects.core.voicecapture)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
