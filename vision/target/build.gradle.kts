plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ro.awebdesign.brickpilot.vision.target"
}

dependencies {
    // Ținta se caută în grila de podea
    api(project(":vision:floor"))

    testImplementation(libs.junit)
}
