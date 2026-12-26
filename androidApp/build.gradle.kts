plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "io.github.horstbuchholz.scanapp"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "io.github.horstbuchholz.scanapp"
        minSdk = 26
        // 37 would additionally require the runtime permission for local network access.
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    signingConfigs {
        // Optional fixed test key (not in the repo): with it a new build installs over the previous
        // one wherever it was built. Without it Gradle uses the key of the local machine.
        val key = file("debug.keystore")
        if (key.exists()) getByName("debug") { storeFile = key }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
