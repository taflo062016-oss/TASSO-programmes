plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "cm.tasso.files"
    compileSdk = 34

    defaultConfig {
        applicationId = "cm.tasso.files"
        minSdk = 30
        targetSdk = 34
        versionCode = 12
        versionName = "2.1-fr"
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

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
}
