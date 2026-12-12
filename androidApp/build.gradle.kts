plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release tags must be "v" + this (release.yml checks). versionCode follows it, so every release
// counts as newer to Android, Obtainium and the stores: 0.1.0 → 100, 1.2.3 → 10203.
val appVersion = "0.1.0"

android {
    namespace = "app.neel"
    compileSdk = 37

    defaultConfig {
        applicationId = "in.swsn.neel"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersion.split(".").map(String::toInt).let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }
        versionName = appVersion
    }

    // The release key comes from the environment (CI secrets), never from the repo. The same key
    // signs the GitHub and Google Play builds (and F-Droid's, if its build is reproducible), so
    // each can update the others (#118).
    val keystore = System.getenv("NEEL_KEYSTORE")
    signingConfigs {
        create("release") {
            keystore?.let { storeFile = file(it) }
            storePassword = System.getenv("NEEL_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("NEEL_KEY_ALIAS")
            keyPassword = System.getenv("NEEL_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    // The bundled model: works offline, with no Google Play services download.
    implementation(libs.mlkit.barcode)
}
