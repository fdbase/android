import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

group = "com.fdbase.mobile.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.compose.gradlePlugin)
    compileOnly(libs.ksp.gradlePlugin)
    compileOnly(libs.hilt.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "fdbase.android.application"
            implementationClass = "com.fdbase.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "fdbase.android.library"
            implementationClass = "com.fdbase.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidCompose") {
            id = "fdbase.android.compose"
            implementationClass = "com.fdbase.buildlogic.AndroidComposeConventionPlugin"
        }
        register("androidFeature") {
            id = "fdbase.android.feature"
            implementationClass = "com.fdbase.buildlogic.AndroidFeatureConventionPlugin"
        }
        register("kotlinJvm") {
            id = "fdbase.kotlin.jvm"
            implementationClass = "com.fdbase.buildlogic.KotlinJvmConventionPlugin"
        }
    }
}
