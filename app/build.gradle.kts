plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.roadcopilot.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.roadcopilot.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "1.4.1"
    }
    signingConfigs {
        create("release") {
            val envStore = System.getenv("ROADCOPILOT_KEYSTORE_PATH")
            storeFile = if (!envStore.isNullOrBlank()) file(envStore) else rootProject.file("release/roadcopilot-release.jks")
            storePassword = System.getenv("ROADCOPILOT_KEYSTORE_PASSWORD") ?: "roadcopilot-release"
            keyAlias = System.getenv("ROADCOPILOT_KEY_ALIAS") ?: "roadcopilot"
            keyPassword = System.getenv("ROADCOPILOT_KEY_PASSWORD") ?: "roadcopilot-release"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":core:geo"))
    implementation(project(":core:database"))
    implementation(project(":core:network"))
    implementation(project(":core:location"))
    implementation(project(":core:audio"))
    implementation(project(":core:vehicle"))
    implementation(project(":navigation"))
    implementation(project(":routing"))
    implementation(project(":road-analysis"))
    implementation(project(":curve-analysis"))
    implementation(project(":hazard-analysis"))
    implementation(project(":driving-copilot"))
    implementation(project(":driving-profile"))
    implementation(project(":gear-advisor"))
    implementation(project(":tts"))
    implementation(project(":obd"))
    implementation(project(":telemetry"))
    implementation(project(":vehicle-health"))
    implementation(project(":trip-analytics"))
    implementation(project(":offline-maps"))
    implementation(project(":offline-router"))
    implementation(project(":android-auto"))
    implementation(project(":settings"))
    implementation(project(":design-system"))
    implementation(project(":intelligence"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.maplibre)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    testImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
