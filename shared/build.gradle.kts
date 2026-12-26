plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    android {
        namespace = "io.github.horstbuchholz.scanapp.shared"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 26
    }
    // Only for tests and screenshots on a PC, there is no desktop app.
    jvm("desktop")
    // Compiled already so that the shared code stays usable for the later iOS app.
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.material3)
            implementation(libs.compose.icons)
            api(libs.coroutines.core)
            implementation(libs.serialization.json)
            implementation(libs.ktor.network)
            implementation(libs.datetime)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        named("desktopTest").dependencies {
            implementation(compose.desktop.currentOs)
        }
    }
}
