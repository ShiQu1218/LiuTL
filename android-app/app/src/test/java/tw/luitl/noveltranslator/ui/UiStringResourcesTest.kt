package tw.luitl.noveltranslator.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UI text belongs in res/values/strings.xml so it can be translated. Any source file with Compose
 * UI must not hard-code CJK text in a string literal; use stringResource or UiText instead.
 */
class UiStringResourcesTest {
    // Gradle runs unit tests from the module directory (android-app/app).
    private val sourceRoot = File("src/main/java")

    @Test
    fun composeFilesHaveNoHardCodedCjkText() {
        val composeFiles = sourceRoot.walkTopDown()
            .filter { it.extension == "kt" && it.readText().contains("@Composable") }
            .toList()
        assertTrue("no Compose sources found under ${sourceRoot.absolutePath}", composeFiles.size > 5)

        val offenders = composeFiles.flatMap { file ->
            hardCodedCjkLiterals(file.readText()).map { "${file.relativeTo(sourceRoot)}: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun scannerFindsLiteralsButIgnoresComments() {
        val source = """
            // 註解
            /* 區塊註解 */
            val a = "ok"
            val b = "中文"
            val c = "x ${'$'}{if (y) "內層" else "z"}"
        """.trimIndent()

        assertEquals(listOf("\"中文\"", "\"x ${'$'}{if (y) \"內層\" else \"z\"}\""), hardCodedCjkLiterals(source))
    }

    @Test
    fun formatPlaceholdersAreNumberedWithoutGaps() {
        val resources = File("src/main/res/values/strings.xml").readText()
        val bad = Regex("<string name=\"([^\"]+)\">(.*?)</string>").findAll(resources)
            .filter { match ->
                val numbers = Regex("""%(\d+)\$""").findAll(match.groupValues[2]).map { it.groupValues[1].toInt() }.toSet()
                numbers.isNotEmpty() && numbers != (1..numbers.max()).toSet()
            }
            .map { it.groupValues[1] }
            .toList()
        assertEquals(emptyList<String>(), bad)
    }
}

/** Outermost string literals (templates included) that contain CJK or full-width characters. */
internal fun hardCodedCjkLiterals(source: String): List<String> {
    val found = mutableListOf<String>()
    var i = 0
    while (i < source.length) {
        when {
            source.startsWith("//", i) -> i = source.indexOf('\n', i).let { if (it < 0) source.length else it }
            source.startsWith("/*", i) -> i = source.indexOf("*/", i) + 2
            source.startsWith("\"\"\"", i) -> {
                val end = source.indexOf("\"\"\"", i + 3) + 3
                found += source.substring(i, end)
                i = end
            }
            source[i] == '\'' -> {
                var j = i + 1
                while (source[j] != '\'') j += if (source[j] == '\\') 2 else 1
                i = j + 1
            }
            source[i] == '"' -> {
                val end = stringLiteralEnd(source, i)
                found += source.substring(i, end)
                i = end
            }
            else -> i++
        }
    }
    return found.filter { literal -> literal.any { it.code >= 0x3000 } }
}

private fun stringLiteralEnd(source: String, start: Int): Int {
    var j = start + 1
    while (j < source.length) {
        when {
            source[j] == '\\' -> j += 2
            source[j] == '"' -> return j + 1
            source.startsWith("\${", j) -> {
                var depth = 1
                j += 2
                while (j < source.length && depth > 0) {
                    when (source[j]) {
                        '"' -> { j = stringLiteralEnd(source, j); continue }
                        '{' -> depth++
                        '}' -> depth--
                    }
                    j++
                }
            }
            else -> j++
        }
    }
    return j
}
