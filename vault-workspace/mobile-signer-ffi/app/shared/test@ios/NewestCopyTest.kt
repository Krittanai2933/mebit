@file:OptIn(ExperimentalForeignApi::class)

package com.mebit.app

import com.mebit.ffi.signer.KeyNetwork
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecNotAvailable
import platform.Security.errSecSuccess

/** What the process does at one step of a store call. */
internal enum class Fault {
    None,

    /** The step does nothing and answers that it failed. */
    Refused,

    /** The step takes effect and answers that it failed. */
    WrongAnswer,

    /** The step takes effect and the process dies. */
    Killed,
}

internal class ProcessKilled : RuntimeException()

/** Which step of a run meets which fault. Every step past the script meets none. */
internal class FaultScript(private val faults: List<Fault>) {
    var steps = 0
        private set

    fun <T> step(refused: T, run: () -> T): T = when (faults.getOrElse(steps++) { Fault.None }) {
        Fault.None -> run()
        Fault.Refused -> refused
        Fault.WrongAnswer -> refused.also { run() }
        Fault.Killed -> run().let { throw ProcessKilled() }
    }
}

/** One record of one phone, as a process sees it. A text is a number, so a test can say which save it came from. */
internal interface TwoSlotPhone {
    /** Puts the phone in [seed]'s state and starts a process whose steps meet [script]. */
    fun reset(seed: Seed, script: FaultScript)

    /** What a new process opens, or null when it finds nothing. */
    fun launchAndRead(): Int?

    /** Saves [text] as the process that last read or wrote, [at] this second of the phone clock. */
    fun save(text: Int, at: Int): Boolean

    fun erase(): Boolean
}

/** A phone before the run: one copy, text 0, in [held], or none, and the [note] an earlier save, an earlier key or no build at all left. */
internal data class Seed(val held: Slot?, val note: String?)

/** A run whose launch opened a text it must not open. */
internal data class Broken(val seed: Seed, val acts: String, val faults: List<Fault>, val opened: Int?, val allowed: Set<Int?>)

/**
 * Runs [acts] (S a save, E an erase, L a launch) on [phone] and then launches twice more. A launch must open the last save that answered
 * it was written, or one that came after it and did not, and what one launch opened the next must open too. An erase that did not answer
 * may leave any copy. Answers the first launch that broke this, or null, and how many steps the run took.
 */
internal fun runActs(phone: TwoSlotPhone, seed: Seed, acts: String, faults: List<Fault>, clock: (Int) -> Int): Pair<Broken?, Int> {
    val script = FaultScript(faults)
    phone.reset(seed, script)
    var allowed = setOf(seed.held?.let { 0 })
    var broken: Broken? = null
    fun launch() {
        while (true) {
            val opened = try {
                phone.launchAndRead()
            } catch (e: ProcessKilled) {
                continue
            }
            if (opened !in allowed && broken == null) broken = Broken(seed, acts, faults, opened, allowed)
            allowed = setOf(opened)
            return
        }
    }
    launch()
    acts.forEachIndexed { i, act ->
        val text = i + 1
        try {
            when (act) {
                'S' -> {
                    allowed = allowed + text
                    if (phone.save(text, clock(i))) allowed = setOf(text)
                }
                'E' -> {
                    allowed = (0..acts.length).toSet() + null
                    if (phone.erase()) allowed = setOf(null)
                }
                else -> launch()
            }
        } catch (e: ProcessKilled) {
            launch()
        }
    }
    repeat(2) { launch() }
    return broken to script.steps
}

/** Every way for at most [most] steps of [acts] to meet one of [kinds], each run once. Answers how many runs there were, and gives [onBroken] those that broke the rule. */
internal fun everyOrder(phone: TwoSlotPhone, seed: Seed, acts: String, most: Int, kinds: List<Fault>, clock: (Int) -> Int, onBroken: (Broken) -> Unit): Int {
    var runs = 0
    fun from(faults: List<Fault>, left: Int) {
        runs++
        val (broken, steps) = runActs(phone, seed, acts, faults, clock)
        broken?.let(onBroken)
        if (left == 0) return
        for (at in faults.size until steps) {
            val quiet = faults + List(at - faults.size) { Fault.None }
            for (kind in kinds) from(quiet + kind, left - 1)
        }
    }
    from(emptyList(), most)
    return runs
}

internal val SEEDS = listOf(null, Slot.A, Slot.B).flatMap { held -> listOf(null, "A", "B", "a", "").map { Seed(held, it) } }

/** Every order of saves, erases and launches of up to [length] acts. */
internal fun actsUpTo(length: Int): List<String> = (1..length).flatMap { n -> (0 until n).fold(listOf("")) { all, _ -> all.flatMap { a -> "SEL".map { a + it } } } }

/** A Keychain of two accounts and the note file, both in memory, in which every call is a step. [notes] false is a build with no note. */
private abstract class FakePhone(private val notes: Boolean) : TwoSlotPhone {
    /** Each slot's text, and the date of its add in seconds. */
    protected val held = mutableMapOf<Slot, Pair<Int, Double>>()
    private var adds = 0
    protected var noted: String? = null
    protected lateinit var script: FaultScript

    override fun reset(seed: Seed, script: FaultScript) {
        held.clear()
        seed.held?.let { held[it] = 0 to 1_000.0 }
        noted = seed.note
        adds = 0
        this.script = script
    }

    protected fun add(slot: Slot, text: Int, at: Int): Int = script.step(errSecNotAvailable) {
        if (slot in held) errSecDuplicateItem else errSecSuccess.also { held[slot] = text to at + ++adds / 1e6 }
    }

    protected fun delete(slot: Slot): Int = script.step(errSecNotAvailable) { if (held.remove(slot) != null) errSecSuccess else errSecItemNotFound }

    protected fun note(slot: Slot): Boolean = if (!notes) true else script.step(false) { true.also { noted = slot.name } }

    protected fun newest(): Slot =
        (if (notes) Slot.entries.firstOrNull { it.name == noted } else null) ?: pickNewest(held.mapValues { it.value.second })
}

/** The calls `KeychainShelf` makes for one place. */
private class FakeWallet(notes: Boolean) : FakePhone(notes) {
    private var saved = false

    /** What the shelf's `lastKnown` holds. A new process knows none. */
    private var known: Slot? = null

    override fun launchAndRead(): Int? {
        known = null
        val reads = Slot.entries.associateWith { slot -> held[slot]?.let { ReadResult.Bytes(byteArrayOf(it.first.toByte()), StoreVersion(0)) } ?: ReadResult.NotFound }
        val read = slotsOutcome(reads) {
            newest().also {
                known = it
                delete(it.other)
            }
        }
        return (read as? ReadResult.Bytes)?.bytes?.single()?.toInt().also { saved = it != null }
    }

    override fun save(text: Int, at: Int): Boolean {
        val status = if (saved) {
            replaceInFreeSlot(known, add = { add(it, text, at) }, delete = ::delete, added = { known = it }, note = ::note)
        } else {
            createInBothSlots({ add(it, text, at) }, { delete(it) }).also { if (it == errSecSuccess) known = Slot.A }
        }
        return (status == errSecSuccess).also { if (it) saved = true }
    }

    override fun erase(): Boolean = Slot.entries.map { delete(it) }.all { it == errSecSuccess || it == errSecItemNotFound }.also { if (it) saved = false }
}

/** The calls [KeychainVaults] makes. */
private class FakeBook(notes: Boolean) : FakePhone(notes) {
    private var current: Slot? = null

    override fun launchAndRead(): Int? {
        current = when (held.size) {
            0 -> null
            1 -> held.keys.single()
            else -> newest().also { delete(it.other) }
        }
        return current?.let { held.getValue(it).first }
    }

    override fun save(text: Int, at: Int): Boolean {
        val slot = current?.other ?: Slot.A
        var added = add(slot, text, at)
        if (added == errSecDuplicateItem) {
            delete(slot)
            added = add(slot, text, at)
        }
        if (added != errSecSuccess) return false
        current = slot
        return settledOn(slot, ::note, ::delete)
    }

    override fun erase(): Boolean = Slot.entries.map { delete(it) }.all { it == errSecSuccess || it == errSecItemNotFound }.also { current = null }
}

/**
 * Issue #27: the next launch opens the copy a save said was written, whatever the phone clock did. The test executable cannot reach the
 * Keychain, so the orders of events run on a fake that makes the same calls, and the same runs were compared with a simulator's own
 * Keychain on 23 Dec 2026.
 */
class NewestCopyTest {
    private val clocks = listOf({ i: Int -> 2_000 + i }, { i: Int -> 500 - i }) // forward from the seed's copy, and moved back before each save

    private fun assertOpensTheLastWritten(phone: TwoSlotPhone, length: Int, most: Int, vararg kinds: Fault) = clocks.forEach { clock ->
        SEEDS.forEach { seed ->
            actsUpTo(length).forEach { acts -> everyOrder(phone, seed, acts, most, kinds.toList(), clock) { fail("$it") } }
        }
    }

    @Test
    fun aLaunchOpensTheLastWrittenKeyInEveryOrderOfFaults() = assertOpensTheLastWritten(FakeWallet(notes = true), length = 3, most = 2, Fault.Refused, Fault.Killed)

    @Test
    fun aLaunchOpensTheLastWrittenBookInEveryOrderOfFaults() = assertOpensTheLastWritten(FakeBook(notes = true), length = 3, most = 2, Fault.Refused, Fault.Killed)

    /** Three faults, because a book lost its only copy at the third: a delete that worked and answered a failure, a refused note, and a refused add in the next save. */
    @Test
    fun aDeleteThatWorkedAndAnsweredAFailureNeverCostsBothCopies() = listOf(FakeWallet(notes = true), FakeBook(notes = true)).forEach {
        assertOpensTheLastWritten(it, length = 2, most = 3, Fault.Refused, Fault.WrongAnswer, Fault.Killed)
    }

    @Test
    fun withoutTheNoteTheseRunsFindTheBug() = listOf(FakeWallet(notes = false), FakeBook(notes = false)).forEach { phone ->
        val (forward, back) = clocks
        val leftOver = listOf(Fault.None, Fault.Refused) // the add, then the delete of the old copy
        val seed = Seed(Slot.B, null)
        assertNull(runActs(phone, seed, "S", leftOver, forward).first)
        assertEquals(Broken(seed, "S", leftOver, opened = 0, allowed = setOf(1)), runActs(phone, seed, "S", leftOver, back).first)
    }

    @Test
    fun aWriteIsDoneOnlyWhenItsCopyIsAloneOrNoted() {
        for (noted in listOf(true, false)) {
            for (left in listOf(errSecSuccess, errSecItemNotFound, errSecNotAvailable)) {
                assertEquals(noted || left != errSecNotAvailable, settledOn(Slot.B, { noted }, { left }), "noted $noted, delete $left")
            }
        }
    }

    /** Saves 1 under [faults] and then 2 to 4 under none, in one process, and answers what the next launch opens. */
    private fun savesAfter(phone: TwoSlotPhone, held: Slot?, faults: List<Fault>, firstWorks: Boolean, clock: (Int) -> Int): Int? {
        phone.reset(Seed(held, null), FaultScript(faults))
        phone.launchAndRead()
        assertEquals(firstWorks, phone.save(1, clock(0)), "save 1")
        (2..4).forEach { assertTrue(phone.save(it, clock(it - 1)), "save $it after $faults") }
        return phone.launchAndRead()
    }

    @Test
    fun aSaveWorksAgainAfterOneWhoseDeleteFailed() = clocks.forEach { clock ->
        for (phone in listOf(FakeWallet(notes = true), FakeBook(notes = true))) {
            val delete = listOf(Fault.None, Fault.Refused) // the add, then the delete of the old copy
            assertEquals(4, savesAfter(phone, Slot.B, delete, firstWorks = true, clock))
            assertEquals(4, savesAfter(phone, Slot.B, delete + Fault.Refused, firstWorks = false, clock), "the note was refused too")
        }
    }

    @Test
    fun aSaveWorksAfterACreateThatLeftBothItsCopies() = clocks.forEach { clock ->
        assertEquals(4, savesAfter(FakeWallet(notes = true), held = null, listOf(Fault.None, Fault.None, Fault.Refused), firstWorks = true, clock))
    }

    @Test
    fun aReplaceThatFindsBothSlotsTakenFreesOnlyTheOlderCopy() {
        for (known in listOf(null, Slot.A, Slot.B)) {
            val held = mutableSetOf(Slot.A, Slot.B)
            val status = replaceInFreeSlot(
                known,
                add = { if (it in held) errSecDuplicateItem else errSecNotAvailable },
                delete = { if (held.remove(it)) errSecSuccess else errSecItemNotFound },
                added = { fail("no add worked") },
                note = { fail("no copy to note") },
            )
            assertEquals(if (known == null) errSecDuplicateItem else errSecNotAvailable, status, "known $known")
            assertEquals(if (known == null) setOf(Slot.A, Slot.B) else setOf(known), held.toSet(), "known $known")
        }
    }

    @Test
    fun aReplaceGivesUpWhileTheOlderCopyCannotBeDeleted() {
        var adds = 0
        val status = replaceInFreeSlot(
            Slot.B,
            add = { errSecDuplicateItem.also { if (++adds > 10) fail("it never gives up") } },
            delete = { errSecNotAvailable },
            added = { fail("no add worked") },
            note = { fail("no copy to note") },
        )
        assertEquals(errSecDuplicateItem, status)
    }

    private val folder = (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String) + "/mebit"
    private val names = listOf("newest-copy-test-1", "newest-copy-test-2")

    @AfterTest
    fun removeTheNotes() = names.forEach { name -> listOf(name, "main/$name").forEach { NSFileManager.defaultManager.removeItemAtPath("$folder/$it", error = null) } }

    @Test
    fun aNoteOutlivesItsWriterAndStaysWithItsNetworkAndName() {
        val all = listOf(KeyNetwork.TEST, KeyNetwork.MAIN).flatMap { network -> names.map { network to it } }
        fun read() = all.map { (network, name) -> NewestCopy(network, name).slot() }
        assertEquals(listOf(null, null, null, null), read())
        all.forEachIndexed { i, (network, name) -> assertTrue(NewestCopy(network, name).note(if (i % 2 == 0) Slot.A else Slot.B)) }
        assertEquals(listOf<Slot?>(Slot.A, Slot.B, Slot.A, Slot.B), read())
        assertTrue(NewestCopy(KeyNetwork.MAIN, names[0]).note(Slot.B))
        assertEquals(listOf<Slot?>(Slot.A, Slot.B, Slot.B, Slot.B), read())
    }

    @Test
    fun aNoteThatCannotBeWrittenSaysSoAndOneThatSaysNothingKnownIsNoNote() {
        val note = NewestCopy(KeyNetwork.TEST, names[0])
        assertTrue(note.note(Slot.A))
        listOf("", "a", "A\n", "C", "AB").forEach { text ->
            assertTrue(plainFile("$folder/${names[0]}").write(text))
            assertNull(note.slot(), "note '$text'")
        }
        removeTheNotes()
        assertTrue(NSFileManager.defaultManager.createDirectoryAtPath("$folder/${names[0]}/x", withIntermediateDirectories = true, attributes = null, error = null))
        assertFalse(note.note(Slot.B), "a folder is in the way")
        assertNull(note.slot())
    }
}
