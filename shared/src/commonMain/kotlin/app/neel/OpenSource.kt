package app.neel

/**
 * An open-source project Neel uses, credited in Settings. [modules] are its Maven coordinates in
 * `gradle/libs.versions.toml`, so OpenSourceTest fails when a new library isn't credited.
 */
internal class OpenSourceProject(val name: String, val licence: String, val url: String, val licenceFile: String?, val modules: List<String> = emptyList())

private const val APACHE = "files/licences/apache-2.0.txt"

/** Hand-kept: add a project here when you add a library. */
internal val openSource = listOf(
    OpenSourceProject("bitchat", "Unlicense (public domain)", "https://github.com/permissionlesstech/bitchat", "files/licences/unlicense-bitchat.txt"),
    OpenSourceProject("libsodium", "ISC", "https://libsodium.org", "files/licences/isc-libsodium.txt"),
    OpenSourceProject(
        "Kotlin Multiplatform libsodium bindings", "Apache-2.0", "https://github.com/ionspin/kotlin-multiplatform-libsodium", APACHE,
        listOf("com.ionspin.kotlin:multiplatform-crypto-libsodium-bindings"),
    ),
    OpenSourceProject("Kotlin", "Apache-2.0", "https://kotlinlang.org", APACHE),
    OpenSourceProject("kotlinx.coroutines", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines", APACHE, listOf("org.jetbrains.kotlinx:kotlinx-coroutines-core")),
    OpenSourceProject("kotlinx.serialization", "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization", APACHE, listOf("org.jetbrains.kotlinx:kotlinx-serialization-json")),
    // kotlinx-io ships a NOTICE file, which Apache-2.0 asks us to pass on.
    OpenSourceProject("kotlinx-io", "Apache-2.0", "https://github.com/Kotlin/kotlinx-io", "files/licences/notice-kotlinx-io.txt", listOf("org.jetbrains.kotlinx:kotlinx-io-core")),
    OpenSourceProject("kotlinx-datetime", "Apache-2.0", "https://github.com/Kotlin/kotlinx-datetime", APACHE, listOf("org.jetbrains.kotlinx:kotlinx-datetime")),
    OpenSourceProject(
        "Compose Multiplatform and Material 3", "Apache-2.0", "https://github.com/JetBrains/compose-multiplatform", APACHE,
        listOf(
            "org.jetbrains.compose.runtime:runtime", "org.jetbrains.compose.foundation:foundation", "org.jetbrains.compose.ui:ui",
            "org.jetbrains.compose.material3:material3", "org.jetbrains.compose.material:material-icons-core",
            "org.jetbrains.compose.components:components-resources", "org.jetbrains.androidx.navigationevent:navigationevent-compose",
        ),
    ),
    OpenSourceProject("AndroidX Activity", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/activity", APACHE, listOf("androidx.activity:activity-compose")),
    OpenSourceProject(
        "CameraX", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/camera", APACHE,
        listOf("androidx.camera:camera-camera2", "androidx.camera:camera-lifecycle", "androidx.camera:camera-view"),
    ),
    OpenSourceProject("qrcode-kotlin", "MIT", "https://github.com/g0dkar/qrcode-kotlin", "files/licences/mit-qrcode-kotlin.txt", listOf("io.github.g0dkar:qrcode-kotlin")),
    // Not open source; replaced by zxing-cpp in #117.
    OpenSourceProject("ML Kit barcode scanning", "ML Kit Terms of Service", "https://developers.google.com/ml-kit/terms", null, listOf("com.google.mlkit:barcode-scanning")),
)
