plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.shishir.appdns.approver"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.shishir.appdns.approver"
        minSdk = 28
        targetSdk = 35
        versionCode = 6
        versionName = "0.5-alerts"
        // TEMPORARY test scaffold (until Phase 4): lets this app pair with a locked app on the same phone.
        buildConfigField("boolean", "ALLOW_SAME_DEVICE", "true")
    }

    signingConfigs {
        create("release") {
            storeFile = file("${rootDir}/appdns-v3.keystore")
            storePassword = System.getenv("APPDNS_STORE_PASSWORD") ?: "appdns-v3-local"
            keyAlias = "appdns"
            keyPassword = System.getenv("APPDNS_KEY_PASSWORD") ?: "appdns-v3-local"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Pairing/crypto code shared with the locked app.
    sourceSets.getByName("main").java.srcDir("../shared/src/main/kotlin")

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-messaging")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.guava:guava:33.3.1-android")   // ListenableFuture type used by the CameraX API
    implementation("com.google.zxing:core:3.5.3")
}
