import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The relay server of the Internet transport: a plain JVM program, run it with
//   gradlew :relay:run --args="47900"
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

application {
    mainClass = "io.github.usernamealreadytakensht.messagesapp.relay.RelayServerKt"
}
