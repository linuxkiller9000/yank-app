plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.linuxkiller9000.yank"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.linuxkiller9000.yank"
        minSdk = 29
        targetSdk = 34
        versionCode = 79
        versionName = "0.5.57"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    signingConfigs {
        create("release") {
            // The keystore never lives in the repo. The build reads the path and
            // the password file from the environment; the password itself is in
            // the user's vault and is never printed or committed.
            val store = System.getenv("YANK_KEYSTORE")
            val passFile = System.getenv("YANK_STORE_PASS_FILE")
            if (!store.isNullOrBlank() && !passFile.isNullOrBlank()) {
                storeFile = file(store)
                storePassword = file(passFile).readText().trim()
                keyAlias = System.getenv("YANK_KEY_ALIAS") ?: "yank"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            val store = System.getenv("YANK_KEYSTORE")
            if (!store.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // The alpha channel: its own package, so it installs beside the snapshot app
        // instead of replacing it, and its own key, because the key that signed the
        // first alpha builds was lost with the box that generated it.
        create("alpha") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            applicationIdSuffix = ".alpha"
            versionNameSuffix = "-alpha.1"
            matchingFallbacks += listOf("release")
        }
        create("snapshot") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            applicationIdSuffix = ".snapshot"
            versionNameSuffix = "-snapshot.1"
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // This class of bug only shows up on a device older than the one it was built on:
    // a call added after minSdk links fine and dies at runtime with NoSuchMethodError.
    // Lint's NewApi check is the only thing that catches it before it ships, so it is
    // the one check the build fails on.
    lint {
        checkOnly += setOf("NewApi")
        abortOnError = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // The python and quickjs payloads are zip archives named .so. Stripping
            // them again misaligns the segments and the process segfaults on load.
            keepDebugSymbols += listOf("**/*.so")
        }
        resources { excludes += setOf("META-INF/*.kotlin_module") }
    }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // NewPipe Extractor (GPL-3.0, credited in the README): pure Java extraction for
    // YouTube and SoundCloud. No CPython, no ffmpeg, no unpacked engine.
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    // yt-dlp as a library: it owns the Python bootstrap, we never hand-roll it.
    // No ffmpeg: yt-dlp hands back separate video and audio and MediaMuxer joins them.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
    testImplementation("androidx.test:core:1.5.0")
}

// Lets the unpack test run against the real published engine pack when its path
// is supplied, so the file we ship is opened in a test before it reaches a phone.
tasks.withType<Test>().configureEach {
    // Delta patches are checked against the real APK pair that was published.
    listOf("YANK_PATCH_OLD", "YANK_PATCH_NEW", "YANK_PATCH_FILE").forEach { name ->
        System.getenv(name)?.let { environment(name, it) }
    }
}
