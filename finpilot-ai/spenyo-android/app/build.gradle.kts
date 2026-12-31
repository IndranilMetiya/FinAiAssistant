plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.spenyo.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.spenyo.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The rules run on this computer and on a phone, whose regular expressions work differently.
    // Both read the examples that finpilot-ios-local/make-examples.py writes with the Python rules.
    sourceSets {
        listOf("test", "androidTest").forEach {
            getByName(it) {
                kotlin.directories.add("src/sharedTest/java")
                resources.directories.add("../../finpilot-ios-local/FinPilotLocalTests")
            }
        }
    }
    packaging { resources.excludes += "**/*.swift" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    // Asks for permission to keep the backup in the user's own Google Drive.
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    // Android itself reads the text of a PDF only from version 15. Bouncy Castle is for files locked with a certificate, which banks do not send.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") { exclude(group = "org.bouncycastle") }
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
