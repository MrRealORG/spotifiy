import java.io.File
import java.net.URL
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.spotifiy.music"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.spotifiy.music"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            // arm64 covers every current device; armeabi-v7a kept for older 32-bit phones
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17 -O2 -fvisibility=hidden -ffunction-sections -fdata-sections"
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += setOf("META-INF/*.version", "LICENSE*", "NOTICE*")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Shizuku — elevated shell without root
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // target detection
    implementation("org.tensorflow:tensorflow-lite:2.14.0")
    implementation("org.tensorflow:tensorflow-lite-support:0.4.4")
}

// ---------------------------------------------------------------------------
// Bake the detection model into assets on first checkout.
// Downloads the SSD MobileNet V1 (COCO, quantized) archive once, unpacks
// model.tflite (+ label map when present) into src/main/assets. Runs on the
// CI runner automatically; local builds get it too. Skips entirely when the
// model is already present, and fails the build loudly if the download
// produces nothing — a model-less APK is exactly what we're not shipping.
// ---------------------------------------------------------------------------
val fetchModel by tasks.registering {
    val assetsDir = layout.projectDirectory.dir("src/main/assets").asFile
    val modelFile = File(assetsDir, "model.tflite")
    val labelsFile = File(assetsDir, "labels.txt")

    outputs.files(modelFile, labelsFile)
    onlyIf { !modelFile.exists() || modelFile.length() == 0L }

    doLast {
        val url = "https://storage.googleapis.com/download.tensorflow.org/models/tflite/" +
                "coco_ssd_mobilenet_v1_1.0_quant_2018_06_29.zip"
        val zip = File.createTempFile("ssd", ".zip")
        try {
            val conn = URL(url).openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 60_000
            }
            conn.getInputStream().use { input ->
                zip.outputStream().use { output -> input.copyTo(output) }
            }
            ZipInputStream(zip.inputStream().buffered()).use { zin ->
                var entry = zin.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        when {
                            entry.name.endsWith(".tflite") ->
                                modelFile.outputStream().use { out -> zin.copyTo(out) }
                            entry.name.contains("label", ignoreCase = true) ->
                                labelsFile.outputStream().use { out -> zin.copyTo(out) }
                        }
                    }
                    zin.closeEntry()
                    entry = zin.nextEntry
                }
            }
        } finally {
            zip.delete()
        }
        if (!modelFile.exists() || modelFile.length() == 0L)
            throw GradleException("fetchModel: no .tflite found in downloaded archive")
        logger.lifecycle(
            "fetchModel: model.tflite ${modelFile.length()} bytes, " +
                    "labels=${if (labelsFile.exists()) labelsFile.length() else 0} bytes"
        )
    }
}

// any task that merges assets must see the model first
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchModel) }
