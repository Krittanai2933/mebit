package com.mebit.app.data

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A [DescribedCore] that a test makes without a `findTx` asks the real nodes about a payment that the test cleared, which on iOS leaves this
 * computer. So every one of them names its own, and the others that could post for real name theirs. Every test folder of the module is read.
 */
class TestCoresAskNoNodeRuleTest {
    @Test
    fun everyCoreATestMakesAnswersForTheNodesItself() {
        val cores = testSources().flatMap { file -> coresIn(file.readText()).map { (line, call) -> Triple(file.name, line, call) } }
        val open = cores.filter { (_, _, call) -> !Regex("""\bfindTx\s*=""").containsMatchIn(call) }
        assertEquals(emptyList(), open.map { (file, line, _) -> "$file:$line makes a DescribedCore without a findTx, give it ASKS_NO_NODE, KNOWS_NOTHING or the test's own node" })
        assertTrue(cores.size > 30, "the rule still finds the cores, ${cores.size}")
    }

    @Test
    fun theRuleSeesACoreThatForgetsOne() {
        val source = "val a = DescribedCore(\n  detail = { _, _, _ -> null },\n)\nval b = DescribedCore(findTx = node)\nval c = DescribedCore()"
        assertEquals(listOf(1, 5), coresIn(source).filter { (_, call) -> "findTx" !in call }.map { it.first })
    }

    /** The line and the text between its brackets of every core made in [source]. */
    private fun coresIn(source: String): List<Pair<Int, String>> = Regex("""\bDescribedCore\(""").findAll(source).map { match ->
        var depth = 1
        var end = match.range.last + 1
        while (depth > 0 && end < source.length) {
            when (source[end++]) {
                '(' -> depth++
                ')' -> depth--
            }
        }
        source.take(match.range.first).count { it == '\n' } + 1 to source.substring(match.range.last + 1, end)
    }.toList()

    private fun testSources(): List<File> {
        val here = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        val shared = assertNotNull(generateSequence(here) { it.parentFile }.map { File(it, "shared") }.firstOrNull { File(it, "src").isDirectory }, "the shared module above $here")
        return shared.listFiles { f -> f.isDirectory && f.name.startsWith("test") }.orEmpty().flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" && it.name != "TestCoresAskNoNodeRuleTest.kt" } }
    }
}
