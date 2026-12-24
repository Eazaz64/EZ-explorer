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
        versionCode = 3
        versionName = "2.1"
        ndk { abiFilters += "arm64-v8a" }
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
    packaging {
        resources { excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "META-INF/*.md") }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // ZIP files, with passwords
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    // RAR (old and new), 7z, tar and others: the 7-Zip engine
    implementation("com.github.omicronapps:7-Zip-JBinding-4Android:Release-16.02-2.03")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
