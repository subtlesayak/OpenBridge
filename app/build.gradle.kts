plugins { id("com.android.application") }

android {
    namespace = "app.gripbridge"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "app.gripbridge"
        minSdk = 31
        targetSdk = 37
        versionCode = 134
        versionName = "0.9.0-dev"
        testInstrumentationRunner = "app.gripbridge.NativeChecks"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes.named("release") {
        isDebuggable = false
        isMinifyEnabled = true
        isShrinkResources = true
        optimization.keepRules { ignoreFrom("com.github.izivkov:GShockAPI") }
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "gshock-keep.pro")
    }
    lint { abortOnError = true }
}
dependencies {
    implementation(project(":bridge-core"))
    implementation(project(":camera-dji-ble"))
    constraints {
        debugImplementation("com.google.guava:guava:33.7.2-android") {
            because("Fixes CVE-2026-102554 in the runtime Guava dependency")
        }
        implementation("androidx.concurrent:concurrent-futures:1.2.0") {
            because("Preserves the verified AndroidX version selected before Media3 became debug-only")
        }
        implementation("org.jspecify:jspecify:1.0.1") {
            because("Preserves the verified annotation version selected before Media3 became debug-only")
        }
        implementation("com.google.errorprone:error_prone_annotations:2.50.0") {
            because("Keeps the Gson compile classpath aligned with the existing runtime version")
        }
    }
    val media3Version = "1.11.1"
    debugImplementation("androidx.media3:media3-exoplayer:$media3Version")
    debugImplementation("androidx.media3:media3-inspector-frame:$media3Version")
    debugImplementation("androidx.media3:media3-effect:$media3Version")
    debugImplementation("androidx.media3:media3-transformer:$media3Version")
    debugImplementation("androidx.media3:media3-ui:$media3Version")
    implementation("com.github.izivkov:GShockAPI:1.8.5") {
        // The 1.8.5 AAR uses Nordic's Java GATT manager and contains no Compose UI.
        exclude(group = "androidx.compose.material3", module = "material3")
        exclude(group = "no.nordicsemi.android.kotlin.ble", module = "client")
    }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    androidTestImplementation("junit:junit:4.13.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.14.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.code.gson:gson:2.13.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
