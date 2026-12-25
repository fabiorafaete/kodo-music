import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing key: kept outside the code. Without it the APK is built unsigned.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

// 1.0.0 -> 2000099 and 1.0.0-alpha.1 -> 2000001: a final version always replaces its test versions.
// The private versions, before 1.0.0, went up to 1040099. Android only installs a higher code, so it starts above them.
val appVersion = property("appVersion").toString()
val appVersionCode = Regex("""(\d+)\.(\d{1,2})\.(\d{1,2})(?:-alpha\.(\d{1,2}))?""").matchEntire(appVersion)
    ?.groupValues?.drop(1)?.map { it.toIntOrNull() }
    ?.let { (major, minor, patch, alpha) -> (major!! + 1) * 1_000_000 + minor!! * 10_000 + patch!! * 100 + (alpha ?: 99) }
    ?: error("appVersion is \"$appVersion\": use 1.0.0 or 1.0.0-alpha.1")

android {
    namespace = "com.kodomusic.app"
    compileSdk = 36

    defaultConfig {
        // The identity of the installed copies: with another one Android would see another app, without the data of the person.
        applicationId = "com.youtubelite.app"
        minSdk = 30 // Android 11
        targetSdk = 36 // Android 16
        versionCode = appVersionCode
        versionName = appVersion

        // Where the app looks for updates. On GitHub Actions, the repository that is building it.
        val repository = System.getenv("GITHUB_REPOSITORY") ?: property("updateRepository").toString()
        buildConfigField("String", "UPDATE_REPOSITORY", "\"$repository\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        if (signing.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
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

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        // Only debuggers and build tools read these.
        resources.excludes += listOf("DebugProbesKt.bin", "kotlin-tooling-metadata.json", "META-INF/*.version", "META-INF/**/*.kotlin_module")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxParallelForks = 3
            it.maxHeapSize = "1536m"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Media3 (ExoPlayer + MediaSession for lockscreen/Bluetooth/native gestures)
    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version") // video that changes its resolution
    implementation("androidx.media3:media3-session:$media3Version")

    // Cover art
    implementation("io.coil-kt:coil:2.7.0")

    // Unit tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.robolectric:robolectric:4.18")
    testImplementation("org.json:json:20240303")
}
