plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.moth"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.moth"
        minSdk = 26
        // Deliberately 28 (same as Termux): apps targeting API 29+ run in an
        // SELinux domain that cannot exec binaries from app-private storage,
        // which kills PRoot (and its loader) instantly. API 28 apps may exec
        // from filesDir, which is how every PRoot-on-Android app works.
        // compileSdk stays 35; we use no APIs whose runtime behavior differs
        // problematically at target 28 (no notifications/FGS/storage access).
        targetSdk = 28
        versionCode = 23
        versionName = "4.2.0"

        // PRoot binaries live in assets/proot/<abi>/proot (see tools/get-proot.sh).
        // Keep them uncompressed so they can be executed after extraction verify.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            excludes += listOf("darwin/**", "win/**")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.documentfile:documentfile:1.0.1")

    // Real Terminal emulator (VT) + view, same library Termux uses.
    implementation("com.github.termux.termux-app:terminal-view:v0.118.0")
    implementation("com.github.termux.termux-app:terminal-emulator:v0.118.0")

    // Streaming tar extraction: .tar.gz (Arch Linux ARM) and .tar.zst
    // (x86_64 archlinux-bootstrap, Waydroid/emulator) rootfses.
    implementation("org.apache.commons:commons-compress:1.26.2")
    // Pure-JVM zstd for the x86_64 bootstrap tarball (.tar.zst) — no native
    // lib to package (zstd-jni upstream ships desktop natives only).
    implementation("io.airlift:aircompressor:0.27")
}
