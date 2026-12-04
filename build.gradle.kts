plugins {
    id("com.android.application") version "9.4.0" apply false
    id("com.android.library") version "9.4.0" apply false
}

if (providers.gradleProperty("cameraModulesDir").isPresent) {
    configure(listOf(project(":camera-core"), project(":camera-dji-ble"))) {
        layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("camera-modules/$name"))
    }
}
