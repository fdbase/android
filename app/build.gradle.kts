plugins {
    alias(libs.plugins.fdbase.android.application)
    alias(libs.plugins.fdbase.android.compose)
}

android {
    namespace = "com.fdbase.mobile"

    defaultConfig {
        applicationId = "com.fdbase.mobile"
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.tone)
    implementation(projects.core.toneir)
    implementation(projects.core.security)
    implementation(projects.core.network)
    implementation(projects.core.database)
    implementation(projects.core.diagnostics)
    implementation(projects.core.voicecapture)

    implementation(projects.feature.onboarding)
    implementation(projects.feature.hub)
    implementation(projects.feature.chat)
    implementation(projects.feature.approvals)
    implementation(projects.feature.spaces)
    implementation(projects.feature.settings)
    implementation(projects.feature.voicecapture)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.biometric)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.collections.immutable)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
