// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.keepongo"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.keepongo.app" // 16 chars: ver Runtime.kt
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    // libkeepongo_core.so + runtime (libnode.so, libgit.so...) são copiados para cá por scripts/build-core.sh
    sourceSets["main"].jniLibs.srcDirs("src/main/jniLibs")
    packaging { jniLibs.useLegacyPackaging = true } // binários precisam ser extraídos para exec
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Sem dependências: UI em Views nativas (compilável no próprio aparelho, ver tools/build-apk.sh)
}
