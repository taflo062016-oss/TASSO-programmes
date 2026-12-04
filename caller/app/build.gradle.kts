plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "cm.tasso.caller"
    compileSdk = 34

    defaultConfig {
        applicationId = "cm.tasso.caller"
        minSdk = 31
        targetSdk = 34
        versionCode = 3
        versionName = "1.2-fr"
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
    // Autorisation Google (envoi des enregistrements vers Google Drive)
    implementation("com.google.android.gms:play-services-auth:21.2.0")
}
