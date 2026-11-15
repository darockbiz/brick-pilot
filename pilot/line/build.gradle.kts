plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ro.awebdesign.brickpilot.pilot.line"
}

dependencies {
    api(project(":drive"))
    api(project(":vision:line"))

    testImplementation(libs.junit)
    // Testele pe capturi reale de pe telefon rulează viziunea pe calculator
    testImplementation(project(":test-support"))
    testImplementation(libs.opencv.desktop)
}
