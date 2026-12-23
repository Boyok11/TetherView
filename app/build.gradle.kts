plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ua.tetherview.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "ua.tetherview.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "0.5"

        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Для швидкого встановлення релізна збірка підписується debug-ключем.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
    }
}

dependencies {
    // Доступ до UVC (libusb + libuvc + libjpeg-turbo), Apache 2.0
    implementation("com.herohan:UVCAndroid:1.0.13")
}
