// M0 voice and share spike (SPEC.md → Milestones → M0). Throwaway: delete once M3 lands.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val sharedDebugKeystore = providers.environmentVariable("MARGENT_DEBUG_KEYSTORE").orNull
    ?.let { file(it) }
    ?.takeIf { it.exists() }

android {
    namespace = "app.margent.voicespike"
    // compileSdk 37.2 for current AndroidX; targetSdk stays 36 (Android 16 behaviour). SPEC.md → Platform.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "app.margent.voicespike"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1-m0"
    }

    signingConfigs {
        getByName("debug") {
            if (sharedDebugKeystore != null) {
                storeFile = sharedDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    // Android modules do not infer the kotlin-test framework variant; name it.
    testImplementation(kotlin("test-junit5"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
