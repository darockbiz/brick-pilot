import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Cheia de upload pentru Google Play; fișierul nu intră în git
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "ro.awebdesign.brickpilot"
    compileSdk = 36

    defaultConfig {
        applicationId = "ro.awebdesign.brickpilot"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.5.1"

        // OpenCV are biblioteci native pentru fiecare procesor; telefoanele reale sunt ARM
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("upload") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("upload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
    }

    // Log și celelalte clase Android întorc valori implicite în testele de pe calculator
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // Librăriile proiectului: mers, controllere, viziune, comportamente
    implementation(project(":hub:lego"))
    implementation(project(":hub:cada"))
    implementation(project(":pilot:avoid"))
    implementation(project(":pilot:line"))
    implementation(project(":pilot:target"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)

    testImplementation(libs.junit)
    testImplementation(project(":test-support"))
    // Direct, ca clasele OpenCV pentru calculator să fie înaintea celor Android pe classpath
    testImplementation(libs.opencv.desktop)
}
