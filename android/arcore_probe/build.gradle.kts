// Phase 4B ARCore Milestone 1: STANDALONE probe application.
//
// Deliberately isolated from :app (the FYP streaming app):
//   * separate applicationId, so it installs alongside the FYP app;
//   * the ARCore dependency is declared HERE ONLY -- :app gains nothing;
//   * no shared code, no camera code reused, no networking.
// Toolchain values mirror :app exactly (AGP 9.4.0 built-in Kotlin,
// compileSdk/targetSdk 37, minSdk 26, Java 11).
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.fyp3d.arcoreprobe"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.fyp3d.arcoreprobe"
        minSdk = 26
        targetSdk = 37
        versionCode = 3
        versionName = "0.3-probe"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // ARCore SDK 1.57.0 -- matches the runtime installed on the Pixel 7 Pro
    // (com.google.ar.core 1.57.262640293, device preflight 28 Nov 2026) and
    // the latest release on Google Maven at the time.
    implementation("com.google.ar:core:1.57.0")

    testImplementation(libs.junit)
}
