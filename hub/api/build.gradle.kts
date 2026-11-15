plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ro.awebdesign.brickpilot.hub"
}

dependencies {
    testImplementation(libs.junit)
}
