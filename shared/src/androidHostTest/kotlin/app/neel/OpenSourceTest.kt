package app.neel

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every library the app ships is credited in Settings, with its licence text in the app (#122). */
class OpenSourceTest {
    /** Libraries used only by tests: they are not in the app. */
    private val testOnly = setOf("org.jetbrains.kotlin:kotlin-test", "org.jetbrains.kotlinx:kotlinx-coroutines-test", "androidx.test:runner",
        "com.ionspin.kotlin:multiplatform-crypto-libsodium-bindings-jvm")

    @Test
    fun everyLibraryInTheAppIsCredited() {
        val libraries = Regex("""module = "([^"]+)"""").findAll(File("../gradle/libs.versions.toml").readText()).map { it.groupValues[1] }.toSet() - testOnly
        val credited = openSource.flatMap { it.modules }.toSet()
        assertEquals(emptyList(), libraries.filter { it !in credited }, "add these to openSource in OpenSource.kt")
    }

    @Test
    fun everyLicenceTextIsInTheApp() {
        for (project in openSource) {
            assertTrue(File("src/commonMain/composeResources/${project.licenceFile}").isFile, "${project.name}: ${project.licenceFile} is missing")
        }
    }
}
