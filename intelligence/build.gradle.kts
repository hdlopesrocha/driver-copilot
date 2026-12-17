plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":core:geo"))
    api(project(":curve-analysis"))
    api(project(":hazard-analysis"))
    api(project(":road-analysis"))
    api(project(":core:vehicle"))
    api(project(":driving-profile"))
    api(project(":gear-advisor"))
    api(project(":routing"))
    api(project(":core:network"))
    api(project(":driving-copilot"))
    api(project(":navigation"))
    api(project(":trip-analytics"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
