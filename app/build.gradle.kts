import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/*
 * Release signing. Values come from (first match wins):
 *   1. environment variables  SIGNING_STORE_FILE, SIGNING_STORE_PASSWORD,
 *                             SIGNING_KEY_ALIAS, SIGNING_KEY_PASSWORD   (used by CI)
 *   2. keystore.properties in the project root (local builds, git-ignored):
 *        storeFile=/path/to/release.jks
 *        storePassword=...
 *        keyAlias=...
 *        keyPassword=...
 * Without either, release builds fall back to the debug key, unless
 * -PrequireReleaseSigning is given (CI), in which case the build fails.
 */
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(prop)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("SIGNING_STORE_FILE", "storeFile")
val releaseStorePassword = signingValue("SIGNING_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("SIGNING_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("SIGNING_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { it != null } && file(releaseStoreFile!!).exists()

if (!hasReleaseSigning && project.hasProperty("requireReleaseSigning")) {
    throw GradleException(
        "Release signing is required but not configured: set SIGNING_STORE_FILE, " +
            "SIGNING_STORE_PASSWORD, SIGNING_KEY_ALIAS and SIGNING_KEY_PASSWORD."
    )
}

android {
    namespace = "app.gimy.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.gimy.tv"
        minSdk = 23
        targetSdk = 35
        // CI passes increasing numbers so a new APK installs over the old one.
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        // The VERSION file is the single source of the app version; CI may
        // override it (e.g. "1.0.0-dev.42" for non-release builds).
        versionName = (findProperty("versionName") as String?)
            ?: rootProject.file("VERSION").takeIf { it.exists() }?.readText()?.trim()
            ?: "0.0.0"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                logger.warn("Release signing not configured: signing the release APK with the debug key.")
                signingConfigs.getByName("debug")
            }
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // Native player (phase 1): ExoPlayer + HLS, and Jsoup to read the episode page.
    // Media3 1.9.x is the newest line that still builds with compileSdk 35.
    implementation("androidx.media3:media3-exoplayer:1.9.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.0")
    implementation("androidx.media3:media3-ui:1.9.0")
    // Export downloads as MP4 (Mp4Remuxer: copies the streams, no re-encoding).
    implementation("androidx.media3:media3-muxer:1.9.0")
    implementation("org.jsoup:jsoup:1.18.3")

    // Native browse screens (phase 2).
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("io.coil-kt:coil:2.7.0")

    testImplementation("junit:junit:4.13.2")
    // Smoke tests that start the real screens on the JVM (catch startup crashes).
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    // Real org.json for JVM unit tests (android.jar only has stubs).
    testImplementation("org.json:json:20250517")
}
