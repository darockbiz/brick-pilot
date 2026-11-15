plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":drive"))

    testImplementation(libs.junit)
}
