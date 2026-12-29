package com.afcam.viewer

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Keeps new code on the design tokens and the wording rules (DESIGN_SYSTEM.md, NAMING_AND_CONTENT_RULES.md). */
class DesignRulesTest {
    private val sources = File("src/main/java").walk().filter { it.extension == "kt" }.toList()
    private val layouts = File("src/main/res").walk().filter { it.extension == "xml" && it.parentFile!!.name.startsWith("layout") }.toList()

    /** "file:line text" of every code line that breaks a rule; comments don't count. */
    private fun find(files: List<File>, bad: (String) -> Boolean) = files.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (!l.trim().startsWith("*") && !l.trim().startsWith("//") && !l.trim().startsWith("/*") && bad(l)) "${f.name}:${i + 1} ${l.trim().take(120)}" else null }
    }
    private fun none(list: List<String>) = assertEquals("", list.joinToString("\n"))
    private val strings = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")
    private fun texts(line: String) = strings.findAll(line).map { it.groupValues[1] }

    @Test fun coloursComeFromTokens() {
        none(find(sources) { Regex("0x[0-9A-Fa-f]{8}\\b|Color\\.parseColor").containsMatchIn(it) })
        none(find(layouts) { Regex("\"#[0-9A-Fa-f]{3,8}\"").containsMatchIn(it) })
    }

    @Test fun spacingIsOnTheScale() {
        val scale = setOf(0, 4, 8, 12, 16, 20, 24, 28, 32, 40, 48, 64, 56 /* the text edge of a list row: 16 + icon 24 + 16 */)
        none(find(sources) { l -> Regex("setPadding(?:Relative)?\\((.*)").find(l)?.groupValues?.get(1)?.let { rest ->
            Regex("\\bdp\\((\\d+)\\)").findAll(rest).any { it.groupValues[1].toInt() !in scale } && "Field(" !in l
        } ?: false }.filterNot { "dp(1)" in it /* status badge on a video tile */ })
    }

    @Test fun sharedDialogsOnly() =
        none(find(sources) { Regex("(?<!Material)AlertDialog\\.Builder\\(|\\bSpinner\\(").containsMatchIn(it) })

    @Test fun noEmoji() = none(find(sources) { l -> texts(l).any { t -> t.codePoints().anyMatch { it in 0x2600..0x27BF || it in 0x1F000..0x1FAFF || it in 0x25A0..0x25FF || it in 0x2B00..0x2BFF } } })

    @Test fun destructiveButtonsNameTheAction() =
        none(find(sources) { Regex("set(Positive|Negative|Neutral)Button\\(\"(OK|Ok|Yes|No|Continue|Done|Proceed|Go)\"").containsMatchIn(it) })

    @Test fun buttonsAreTitleCase() = none(find(sources) { l ->
        Regex("\\b(?:button|wideButton|set(?:Positive|Negative|Neutral)Button)\\((?:\\w+, )?\"([^\"$]+)\"").findAll(l).any { m ->
            m.groupValues[1].split(' ').any { w -> w.first().isLetter() && w.first().isLowerCase() }
        }
    })

    @Test fun oldTermsAreGone() = none(find(sources) { l ->
        texts(l).any { t -> ' ' in t && Regex("\\b(LAN Mode|Local mode|Cloud mode|NVR settings|Stream encryption|Verify code)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) }
    })
}
