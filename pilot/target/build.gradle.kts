plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ro.awebdesign.brickpilot.pilot.target"
}

dependencies {
    api(project(":drive"))
    api(project(":vision:target"))

    testImplementation(libs.junit)
}
