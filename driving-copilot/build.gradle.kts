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
    api(project(":road-analysis"))
    api(project(":driving-profile"))
    api(project(":navigation"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

dependencies {
    testImplementation(project(":navigation"))
    testImplementation(project(":gear-advisor"))
    testImplementation(project(":trip-analytics"))
    testImplementation(project(":core:vehicle"))
}
