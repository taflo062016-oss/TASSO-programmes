plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "cm.tasso.appelsessai"
    compileSdk = 34

    defaultConfig {
        applicationId = "cm.tasso.appelsessai"
        minSdk = 31
        targetSdk = 34
        versionCode = 1
        versionName = "0.1-essai"
    }

    signingConfigs {
        create("essai") {
            storeFile = file("essai.keystore")
            storePassword = "tassoessai"
            keyAlias = "essai"
            keyPassword = "tassoessai"
        }
    }

    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("essai") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("essai")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
