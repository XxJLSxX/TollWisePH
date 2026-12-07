plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * The app's version, semantic versioning (MAJOR.MINOR.PATCH). Bump it for every release; it is the only place.
 * versionCode is derived from it (MAJOR*10000 + MINOR*100 + PATCH), so MINOR and PATCH must stay below 100.
 */
val appVersion = "0.0.2"

/** How many release APKs to keep in releases/. Older ones are deleted when a new release is built. */
val keptReleases = 5

val semver = Regex("""(\d+)\.(\d+)\.(\d+)""")
val (vMajor, vMinor, vPatch) = requireNotNull(semver.matchEntire(appVersion)) { "appVersion must be MAJOR.MINOR.PATCH" }
    .destructured.toList().map { it.toInt() }
require(vMinor < 100 && vPatch < 100) { "MINOR and PATCH must be below 100 for versionCode" }

android {
    namespace = "ph.tollwise"
    // The current Compose libraries require compiling against API 37.1; the app still targets API 36.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "ph.tollwise"
        minSdk = 26
        targetSdk = 36
        versionCode = vMajor * 10_000 + vMinor * 100 + vPatch
        versionName = appVersion
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sideloaded personal build: sign release with the debug key until a real key is set up.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    // The routing graph zip (built by tools/graph-builder) ships inside the APK.
    sourceSets.getByName("main").assets.directories.add("../data/app-assets")
    androidResources { noCompress += "zip" }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/*.kotlin_module", "META-INF/versions/**",
            )
        }
    }
}

dependencies {
    implementation(project(":core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.datastore.preferences)

    implementation(libs.maplibre.android)
    implementation(libs.play.services.location)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
}

/*
 * Every release build is copied to releases/TollWisePH-v<version>.apk, and only the newest [keptReleases] versions
 * are kept. The folder is git-ignored: the APKs are far over GitHub's 100 MB file limit, so publish them as
 * GitHub Releases instead.
 */
val archiveRelease = tasks.register("archiveRelease") {
    description = "Copies the release APK to releases/ and keeps only the newest $keptReleases versions."
    val apkDir = layout.buildDirectory.dir("outputs/apk/release")
    val releasesDir = rootProject.layout.projectDirectory.dir("releases").asFile
    val version = appVersion
    val keep = keptReleases
    doLast {
        val apk = apkDir.get().asFile.listFiles { f -> f.extension == "apk" }?.maxByOrNull { it.lastModified() }
            ?: throw GradleException("No release APK in ${apkDir.get().asFile}")
        releasesDir.mkdirs()
        val target = File(releasesDir, "TollWisePH-v$version.apk")
        apk.copyTo(target, overwrite = true)
        logger.lifecycle("Release archived: $target")

        // Newest first by semantic version (not file date, so rebuilding an old version can't evict a newer one).
        val pattern = Regex("""TollWisePH-v(\d+)\.(\d+)\.(\d+)\.apk""")
        val releases = releasesDir.listFiles().orEmpty().mapNotNull { f ->
            pattern.matchEntire(f.name)?.destructured?.toList()?.map { it.toInt() }?.let { (a, b, c) -> f to Triple(a, b, c) }
        }.sortedWith(compareByDescending<Pair<File, Triple<Int, Int, Int>>> { it.second.first }
            .thenByDescending { it.second.second }.thenByDescending { it.second.third })
        releases.drop(keep).forEach { (f, _) ->
            f.delete()
            logger.lifecycle("Old release removed: ${f.name}")
        }
    }
}
tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(archiveRelease) }
