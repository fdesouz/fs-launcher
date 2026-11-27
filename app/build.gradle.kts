import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.fabio.carlauncher"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.fabio.carlauncher"
        minSdk = 26
        // A central é Android 10 (API 29). Target 29 evita as restrições de visibilidade de pacotes do Android 11+.
        targetSdk = 29
        versionCode = 5
        versionName = "0.5"
    }

    signingConfigs {
        create("fixedRelease") {
            storeFile = rootProject.file(
                providers.environmentVariable("FS_KEYSTORE_PATH").orNull
                    ?: "keystore/fs-launcher.jks"
            )
            storePassword = providers.environmentVariable("FS_STORE_PASSWORD").orNull
            keyAlias = providers.environmentVariable("FS_KEY_ALIAS").orNull
            keyPassword = providers.environmentVariable("FS_KEY_PASSWORD").orNull
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixedRelease")
        }
    }

    lint {
        abortOnError = false
        disable += listOf("ExpiredTargetSdkVersion", "OldTargetApi")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
