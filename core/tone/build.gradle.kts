plugins {
    alias(libs.plugins.fdbase.android.library)
    alias(libs.plugins.fdbase.android.compose)
}

android {
    namespace = "com.fdbase.mobile.core.tone"

    sourceSets {
        getByName("main") {
            kotlin.directories.add("../../contracts/generated")
        }
    }
}

dependencies {
    api(projects.core.model)
}
