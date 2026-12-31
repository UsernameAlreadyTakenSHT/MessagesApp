import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing, kept out of the repository: the properties file named by
// MESSAGESAPP_KEYSTORE_PROPERTIES, else ~/.messagesapp/keystore.properties. Its storeFile is
// relative to that file. Without one, the release build stays unsigned, which is also what
// naming a file that does not exist is for.
val keystorePropsFile = (
    System.getenv("MESSAGESAPP_KEYSTORE_PROPERTIES")?.let(::File)
        ?: File(System.getProperty("user.home"), ".messagesapp/keystore.properties")
    ).takeIf { it.isFile }
val keystoreProps = Properties().apply {
    keystorePropsFile?.inputStream()?.use { load(it) }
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
        versionCode = 11
        versionName = "0.1.10"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = keystorePropsFile!!.parentFile.resolve(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // What is given out: not debuggable, so that plugging the phone into a computer
            // does not open the app's files, and signed with a key of its own. The code is
            // left as it is, neither shrunk nor renamed.
            if (keystoreProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
            vcsInfo.include = false
        }
    }
    // Two APKs: one for the phones of today, which leaves out what only other processors run,
    // and one for everything, emulators on a computer included.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }
    // No Google-encrypted list of dependencies in the APK: nobody else can read it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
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
        // The same revision is to give the same APK to whoever builds it, signature aside:
        // tools/same_apk.py compares. So the native libraries go in as their makers built
        // them: left to itself the build strips them with whatever NDK the computer has, or
        // not at all if it has none. Which JDK compiles makes no difference, 21 and 25 tried.
        jniLibs.keepDebugSymbols += "**/*.so"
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
    // obfs4, Snowflake and the like: what carries Tor where Tor itself is blocked.
    implementation(libs.iptproxy)
    // The camera in the conversation: a picture or a film is taken in the app, and stays in it.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    // Real org.json for the JVM tests: the one in android.jar is a stub.
    testImplementation(libs.org.json)
}
