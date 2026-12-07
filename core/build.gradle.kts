plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Compiled with the JDK 21 in .devenv but emits Java 17 bytecode, so the Android app can use this module.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

dependencies {
    api(libs.graphhopper.core)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
