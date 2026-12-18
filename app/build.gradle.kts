import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.cazaautos.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cazaautos.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Firmada con la llave de depuración para que se pueda instalar directo
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += "tflite" }
}

// Descarga el modelo detector de autos (EfficientDet-Lite0, de Google MediaPipe) la primera vez que se compila.
val downloadModel by tasks.registering {
    val out = file("src/main/assets/efficientdet_lite0.tflite")
    outputs.file(out)
    doLast {
        if (!out.exists() || out.length() < 1000) {
            out.parentFile.mkdirs()
            val url = "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite"
            URI(url).toURL().openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
            println("Modelo descargado: ${out.length()} bytes")
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadModel) }

dependencies {
    val camerax = "1.4.2"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mediapipe:tasks-vision:0.10.20")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
