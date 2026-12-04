import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    id("secant.dependency-conventions")
}

kotlin {
    android {
        namespace = "co.electriccoin.zcash.receive"
        compileSdk = project.property("ANDROID_COMPILE_SDK_VERSION").toString().toInt()
        minSdk = project.property("ANDROID_MIN_SDK_VERSION").toString().toInt()
        compilerOptions.jvmTarget.set(JvmTarget.fromTarget(project.property("KOTLIN_JVM_TARGET").toString()))
        androidResources.enable = true
        withHostTestBuilder {}.configure {}
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.foundation)
            implementation(compose.components.resources)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

compose.resources {
    packageOfResClass = "co.electriccoin.zcash.receive.resources"
}
