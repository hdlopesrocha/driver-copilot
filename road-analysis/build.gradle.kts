plugins {
    alias(libs.plugins.kotlin.jvm)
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
    api(project(":routing"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
