plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.lessonscribe"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.lessonscribe"
        minSdk = 26
        targetSdk = 29
        versionCode = 1
        versionName = "1.0"
    }
    signingConfigs {
        create("stable") {
            storeFile = file("keystore.jks")
            storePassword = "android"
            keyAlias = "debug"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("stable") }
        getByName("release") { signingConfig = signingConfigs.getByName("stable") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
