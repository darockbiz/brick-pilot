plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ro.awebdesign.brickpilot.hub.lego"
}

dependencies {
    api(project(":hub:api"))

    testImplementation(libs.junit)
}
