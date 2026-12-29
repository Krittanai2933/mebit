package com.mebit.app

import com.mebit.app.CoverableWindowsRuleTest.Companion.appRoot
import com.mebit.app.CoverableWindowsRuleTest.Companion.codeOnly
import com.mebit.app.CoverableWindowsRuleTest.Companion.sourcesOf
import com.mebit.app.CoverableWindowsRuleTest.Companion.token
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A field that takes recovery words or a passphrase is a [SecretField], and a [SecretField] never leaves out a part. Any other field that
 * Android would take for a password is kept from its autofill. No page is drawn on the host JVM, so the source is what tells.
 */
class SecretFieldRuleTest {
    private val secretField = "shared/src/SecretField.kt"

    /** Every other field of the app, by file, with what the user types into it. */
    private val plainFields = mapOf(
        "shared/src/feature/keys/HardwareScreens.kt" to listOf("the six digits a Safe 7 shows once, kept from autofill"),
        "shared/src/feature/keys/KeyScreens.kt" to listOf("a pasted public key", "a key's name"),
        "shared/src/feature/keys/RenameSheet.kt" to listOf("a key's or a wallet's name"),
        "shared/src/feature/send/SendScreen.kt" to listOf("an address", "an amount"),
        "shared/src/feature/settings/SettingsScreens.kt" to listOf("the address of a node"),
    )

    private val app = appRoot()
    private val code = sourcesOf(app).associate { it.relativeTo(app).invariantSeparatorsPath to codeOnly(it.readText()) }

    /** Compose's own text fields, by any name of theirs, a call or a reference. An import is neither, unless it gives one another name. */
    private val textField = token("""\w*TextField""")

    private fun fieldsIn(source: String): List<MatchResult> {
        val body = source.lines().joinToString("\n") { line -> if (line.trimStart().startsWith("import ") && " as " !in line) " ".repeat(line.length) else line }
        return textField.findAll(body).filter { it.value.trim('`') != "UITextField" }.toList()
    }

    @Test
    fun everyFieldIsASecretFieldOrListedWithWhatItTakes() {
        val drawn = code.mapValues { (_, source) -> fieldsIn(source).size }.filterValues { it > 0 } - secretField
        assertEquals(
            plainFields.mapValues { it.value.size },
            drawn,
            "A field that takes recovery words, a passphrase or another secret is a SecretField of $secretField. " +
                "List any other new field in this test with what it takes.",
        )
        val secrets = code.mapValues { (_, source) -> token("SecretField").findAll(source).count { source.startsWith("(", it.range.last + 1) } }.filterValues { it > 0 } - secretField
        assertEquals(mapOf("shared/src/feature/onboarding/ImportSeedScreen.kt" to 2), secrets, "the word field and the passphrase field")
    }

    @Test
    fun aSecretFieldTakesEveryPart() {
        val source = code.getValue(secretField)
        val fields = fieldsIn(source)
        assertEquals(2, fields.size, "one for each form of SecretField")
        assertTrue(Regex("""fun secretOptions\(type: KeyboardType,[^)]*\)\s*=\s*KeyboardOptions\([^)]*\bkeyboardType\s*=\s*type\b""").containsMatchIn(source), "the type reaches the field")
        for (field in fields) {
            val before = source.substring(0, field.range.first).trimEnd()
            assertTrue(Regex("""SecretKeyboard\s*\{\s*type\s*->$""").containsMatchIn(before), "the field is drawn inside SecretKeyboard and takes its type")
            for (part in listOf("""keyboardOptions\s*=\s*secretOptions\(type,\s*imeAction\)""", """modifier\s*=\s*modifier\.keptFromAutofill\(\)""")) {
                assertTrue(Regex(part).containsMatchIn(callOf(field, source)), "the field at line ${before.count { it == '\n' } + 1} has no $part")
            }
        }
    }

    /** Compose keeps a text off the clipboard while it is drawn as dots, and lets it be copied once the user has it shown. */
    @Test
    fun aSecretThatCanBeDrawnAsDotsIsKeptFromTheClipboardAlsoWhileItShows() {
        val source = code.getValue("shared/src/feature/onboarding/ImportSeedScreen.kt")
        val dotted = token("SecretField").findAll(source).filter { source.startsWith("(", it.range.last + 1) && "visualTransformation" in callOf(it, source) }.toList()
        assertEquals(1, dotted.size, "the passphrase field")
        val before = source.substring(0, dotted.single().range.first).trimEnd()
        val given = assertNotNull(Regex("""\bKeptFromClipboard\s*\{\s*(\w+)\s*->$""").find(before), "the field is drawn inside KeptFromClipboard").groupValues[1]
        assertTrue(Regex("""\bmodifier\s*=\s*$given\b""").containsMatchIn(callOf(dotted.single(), source)), "and takes the modifier it is given")
    }

    /** Compose reports a field with a password keyboard type or with dots to Android's autofill as a password, and the phone offers to save it. */
    @Test
    fun aFieldThatAutofillTakesForAPasswordIsKeptFromIt() {
        val passwords = (code - secretField).mapValues { (_, source) ->
            fieldsIn(source).map { callOf(it, source) }.filter { token("""\w*Password\w*""").containsMatchIn(it) }
        }.filterValues { it.isNotEmpty() }
        assertEquals(mapOf("shared/src/feature/keys/HardwareScreens.kt" to 1), passwords.mapValues { it.value.size }, "the Safe 7's code")
        for ((file, calls) in passwords) for (call in calls) {
            assertTrue(Regex("""\bmodifier\s*=\s*Modifier\b[^\n]*\.keptFromAutofill\(\)""").containsMatchIn(call), "the password field of $file is not kept from autofill")
        }
    }

    /** The whole call that [field] starts in [source]. */
    private fun callOf(field: MatchResult, source: String): String = source.substring(field.range.last + 1).let { it.take(endOfCall(it)) }

    /** Where the call that [source] starts with ends, so that a part of the next field is not taken for one of this. */
    private fun endOfCall(source: String): Int {
        var depth = 0
        for ((i, c) in source.withIndex()) {
            if (c == '(') depth++
            if (c == ')' && --depth == 0) return i + 1
        }
        error("a call that never ends")
    }
}
