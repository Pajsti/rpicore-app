// Sdílené jádro telefonu i hodinek: síť (RpiClient, endpointy), modely, JSON, úložiště.
// Balíčky zůstávají cz.rpicore.app.core.* – appky se kvůli přesunu nemusely měnit.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "cz.rpicore.core"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 33
        consumerProguardFiles("consumer-rules.pro")
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { abortOnError = true; disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion") }
}

dependencies {
    api(libs.okhttp)
    api(libs.serialization.json)
    api(libs.coroutines.android)
    api(libs.datastore.preferences)
    implementation(libs.androidx.core.ktx)
}
