plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.usernamealreadytakensht.messagesapp"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.usernamealreadytakensht.messagesapp"
        minSdk = 29
        targetSdk = 37
        versionCode = 9
        versionName = "0.1.8"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources.excludes += "DebugProbesKt.bin"
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    // QR codes: drawing the profile's, scanning a contact's.
    implementation(libs.zxing.embedded)
    // Tor, to reach contacts across the Internet without a server of our own.
    implementation(libs.tor.android)
    // X25519 and ChaCha20-Poly1305, for the encryption of links (Noise).
    implementation(libs.bouncycastle)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    // The relay server, to test the Internet transport against the real thing.
    testImplementation(project(":relay"))
    // Real org.json for the JVM tests: the one in android.jar is a stub.
    testImplementation(libs.org.json)
}
