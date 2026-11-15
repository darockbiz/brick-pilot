plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ro.awebdesign.brickpilot.hub.cada"
}

dependencies {
    api(project(":hub:api"))
    // TrackMixer: mersul pe șenile, reglat pentru puterea motoarelor CaDA
    api(project(":drive"))

    testImplementation(libs.junit)
}
