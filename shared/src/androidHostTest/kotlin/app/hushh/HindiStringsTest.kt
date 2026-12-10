package app.hushh

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every English string has a Hindi one (FR-12, #74), with the same arguments, so no screen falls
 * back to English. Clipping and Devanagari rendering are checked by hand on phones.
 */
class HindiStringsTest {
    private fun strings(path: String): Map<String, String> =
        Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(File(path).readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun arguments(text: String) = Regex("""%\d\$[ds]""").findAll(text).map { it.value }.sorted().toList()

    private fun check(english: String, hindi: String) {
        val en = strings(english)
        val hi = strings(hindi)
        assertEquals(en.keys.sorted(), hi.keys.sorted(), "keys in $hindi")
        for ((key, text) in en) assertEquals(arguments(text), arguments(hi.getValue(key)), "arguments of $key")
    }

    @Test
    fun everySharedStringHasAHindiOne() =
        check("src/commonMain/composeResources/values/strings.xml", "src/commonMain/composeResources/values-hi/strings.xml")

    @Test
    fun everyAndroidStringHasAHindiOne() {
        // app_name stays "hushh" in every language, so only the rest need Hindi.
        val en = strings("../androidApp/src/main/res/values/strings.xml") - "app_name"
        assertEquals(en.keys, strings("../androidApp/src/main/res/values-hi/strings.xml").keys)
    }
}
