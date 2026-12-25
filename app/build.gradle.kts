import java.security.KeyStore
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The signing key never lives in the project. GitHub Actions passes it through environment variables,
// a local build can use keystore.properties (ignored by Git). See README-ANDROID-TV-HE.md.
val signingFile = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(envName: String, propName: String): String =
    System.getenv(envName)?.takeIf { it.isNotBlank() } ?: signingFile.getProperty(propName).orEmpty()

val releaseKeyFile = signingValue("ANDROID_KEYSTORE_FILE", "storeFile")
val releaseKeyPassword = signingValue("ANDROID_KEYSTORE_PASSWORD", "password")

// Updates come from the GitHub repository that built the APK. It must not be the repository of the Windows version.
val updateRepository = System.getenv("GITHUB_REPOSITORY")?.takeIf { Regex("[\\w.-]+/[\\w.-]+").matches(it) }
    ?: "therealpuglatz/chosen-player-android-new"

android {
    namespace = "com.chosenplayer.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.chosenplayer.tv"
        minSdk = 24
        targetSdk = 35
        // Raise both numbers for every published version
        versionCode = 328
        versionName = "2.20"
        buildConfigField("String", "UPDATE_REPOSITORY", "\"$updateRepository\"")
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (releaseKeyFile.isNotEmpty()) {
            create("release") {
                storeFile = file(releaseKeyFile)
                storeType = "PKCS12"
                storePassword = releaseKeyPassword
                // Windows saves the key without its name, so the name is taken from the file
                keyAlias = KeyStore.getInstance("PKCS12").run {
                    file(releaseKeyFile).inputStream().use { load(it, releaseKeyPassword.toCharArray()) }
                    aliases().toList().single { isKeyEntry(it) }
                }
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Without the key the APK stays unsigned. A debug key differs on every machine and would block updates.
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // The tests run the whole app in a simulated TV. Each class gets a fresh process, two at a time.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.setForkEvery(1L)
                it.maxParallelForks = 2
                it.maxHeapSize = "1500m"
                it.jvmArgs(
                    "--add-opens=java.base/java.nio=ALL-UNNAMED",
                    "--add-exports=java.base/java.nio=ALL-UNNAMED"
                )
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.tv:tv-material:1.0.0")

    val media3Version = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.media3:media3-test-utils-robolectric:$media3Version")
}
