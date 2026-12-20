plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jiwenhui.audiencecounter"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jiwenhui.audiencecounter"
        minSdk = 26
        targetSdk = 35
        versionCode = 9
        versionName = "0.5.1-fit-blur-background"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation("junit:junit:4.13.2")
}

// Background asset: app/src/main/assets/爱播.webp (original user-provided image)
