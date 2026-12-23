plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.eazaz.ezexplorer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.eazaz.ezexplorer"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    // The same key every time, so a new version installs over the old one and keeps your settings.
    signingConfigs {
        create("ez") {
            storeFile = file("ezexplorer.keystore")
            storePassword = "ezexplorer"
            keyAlias = "ez"
            keyPassword = "ezexplorer"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("ez")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
