plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.chmod777.itantra"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.chmod777.itantra"
        minSdk = 26
        targetSdk = 37
        // Every build that leaves the laptop needs a higher number, or phones refuse the update.
        versionCode = 2
        versionName = "1.1"
        // Shown in Settings and in reports, so that everybody can say which build they have. A plus sign means changes that are not committed.
        resValue("string", "build_commit", providers.exec {
            workingDir = rootDir
            commandLine("git", "describe", "--always", "--dirty=+", "--abbrev=7", "--exclude", "*")
        }.standardOutput.asText.get().trim())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        resValues = true
    }
    // Packed as they are: they hardly shrink, and the engine reads them faster.
    androidResources {
        noCompress += listOf("onnx", "bin")
    }
    // The speech files are about 1 GB and not in git. tools/stage_speech_files.py puts them in one
    // folder; name it with -PspeechFiles=<folder> or in ~/.gradle/gradle.properties. Without it the app
    // builds and runs, but has no speech in it beyond what is in src/main/assets.
    providers.gradleProperty("speechFiles").orNull?.let { sourceSets.getByName("main").assets.directories.add(it) }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.tink.android)
    implementation(libs.noise.java)
    implementation(libs.zxing.core)
    implementation(libs.zxing.android.embedded) {
        // zxing core is pinned directly above.
        exclude(group = "com.google.zxing", module = "core")
    }
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}