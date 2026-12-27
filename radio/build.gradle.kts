import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Versao automatica: no Actions vem do numero da execucao e do commit; local fica "-dev".
val ciRun: Int? = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()
val ciSha: String? = providers.environmentVariable("GITHUB_SHA").orNull?.take(7)

android {
    namespace = "com.fabio.fsradio"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.fabio.fsradio"
        minSdk = 26
        // A central e Android 10 (API 29). Target 29 evita as restricoes de visibilidade de pacotes do Android 11+.
        targetSdk = 29
        versionCode = maxOf(1, ciRun ?: 1)
        versionName = if (ciRun != null) "0.1.$ciRun" + (if (ciSha != null) "-$ciSha" else "") else "0.1-dev"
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
