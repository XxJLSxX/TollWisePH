plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(project(":core"))
    implementation(libs.slf4j.simple)
}

application {
    mainClass.set("ph.tollwise.tools.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx8g")
}

// Resolve relative paths (data/...) against the repository root, not tools/graph-builder.
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}
