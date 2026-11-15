pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "BrickPilot"
include(":app")

// Tipuri comune de mers: Drive, Drivetrain, calibrarea direcției (Kotlin pur)
include(":drive")

// Controllere de motoare: interfața comună și câte o librărie pentru fiecare hub
include(":hub:api", ":hub:lego", ":hub:cada")

// Viziune (OpenCV + CameraX): perspectivă comună, linie, podea / obstacole, obiect urmărit
include(":vision:common", ":vision:line", ":vision:floor", ":vision:target")

// Comportamente: din ce vede camera fac o comandă Drive
include(":pilot:avoid", ":pilot:line", ":pilot:target")

// OpenCV pentru testele de pe calculator
include(":test-support")
