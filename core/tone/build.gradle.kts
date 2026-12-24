plugins {
    alias(libs.plugins.fdbase.android.library)
    alias(libs.plugins.fdbase.android.compose)
}

android {
    namespace = "com.fdbase.mobile.core.tone"

    sourceSets {
        getByName("main") {
            kotlin.directories.add("../../../shared/generated/android")
        }
    }
}

dependencies {
    api(projects.core.model)
}
