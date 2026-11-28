plugins {
    id("com.android.test")
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "com.metrolist.baselineprofile"
    compileSdk = 37

    defaultConfig {
        // Profile collection needs API 28+ (rooted) or API 33+ (non-rooted) devices.
        minSdk = 28
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The plugin does not forward the target package on AGP 9; mirror the app's release id.
        testInstrumentationRunnerArguments["targetAppId"] =
            System.getenv("METROLIST_APPLICATION_ID")?.takeIf { it.isNotBlank() } ?: "com.neuma.app.debug1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    targetProjectPath = ":app"

    // Must mirror the app's flavour dimension so variants of the two modules can be matched.
    flavorDimensions += listOf("variant")
    productFlavors {
        create("foss") { dimension = "variant" }
        create("gms") { dimension = "variant" }
        create("izzy") { dimension = "variant" }
    }
}

baselineProfile {
    // Run on the connected emulator/device; no Gradle Managed Device needs downloading.
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.benchmark.macro.junit4)
    implementation(libs.uiautomator)
}
