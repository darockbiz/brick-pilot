plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ro.awebdesign.brickpilot.vision"
}

dependencies {
    api(libs.opencv)
    // ImageAnalysis.Analyzer: detectoarele primesc cadrele direct de la CameraX
    api(libs.camera.core)

    testImplementation(libs.junit)
    testImplementation(project(":test-support"))
    // Direct, ca clasele OpenCV pentru calculator să fie înaintea celor Android pe classpath
    testImplementation(libs.opencv.desktop)
}
