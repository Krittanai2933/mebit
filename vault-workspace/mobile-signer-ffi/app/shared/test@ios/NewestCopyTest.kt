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
import platform.Foundation.NSFilePosixPermissions
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecNotAvailable
import platform.Security.errSecSuccess

/** What the process does at one step of a store call. A process that dies before a step leaves what one that dies after the step before it leaves. */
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

/**
 * A phone before the run: one copy, text 0, in [held], or none, and the [note] an earlier save, an earlier key or no build at all left. With
 * [beside], an older build also left text -1, added earlier, in the other slot.
 */
internal data class Seed(val held: Slot?, val note: String?, val beside: Boolean = false)

/** A run whose launch opened a text it must not open. */
internal data class Broken(val seed: Seed, val acts: String, val faults: List<Fault>, val opened: Int?, val allowed: Set<Int?>)

/** What a run did: the first launch that broke the rule, or null, how many [steps] it took, and what each launch [opened]. */
internal class Run(val broken: Broken?, val steps: Int, val opened: List<Int?>)

/**
 * Runs [acts] (S a save, E an erase, L a launch) on [phone] and then launches twice more. A launch must open the last save that answered
 * it was written, or one that came after it and did not, and what one launch opened the next must open too. An erase that did not answer
 * may leave any copy.
 */
internal fun runActs(phone: TwoSlotPhone, seed: Seed, acts: String, faults: List<Fault>, clock: (Int) -> Int): Run {
    val script = FaultScript(faults)
    phone.reset(seed, script)
    var allowed = setOf(if (seed.beside && seed.note == seed.held?.other?.name) -1 else seed.held?.let { 0 })
    var broken: Broken? = null
    val everOpened = mutableListOf<Int?>()
    fun launch() {
        while (true) {
            val opened = try {
                phone.launchAndRead()
            } catch (e: ProcessKilled) {
                continue
            }
            if (opened !in allowed && broken == null) broken = Broken(seed, acts, faults, opened, allowed)
            allowed = setOf(opened)
            everOpened += opened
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
                    allowed = (-1..acts.length).toSet() + null
                    if (phone.erase()) allowed = setOf(null)
                }
                else -> launch()
            }
        } catch (e: ProcessKilled) {
            launch()
        }
    }
    repeat(2) { launch() }
    return Run(broken, script.steps, everOpened)
}

/** Gives [run] every way for at most [most] of its steps to meet one of [kinds], each once. [run] answers how many steps it took. Answers how many runs there were. */
internal fun everyScript(most: Int, kinds: List<Fault>, run: (List<Fault>) -> Int): Int {
    var runs = 0
    fun from(faults: List<Fault>, left: Int) {
        runs++
        val steps = run(faults)
        if (left == 0) return
        for (at in faults.size until steps) {
            val quiet = faults + List(at - faults.size) { Fault.None }
            for (kind in kinds) from(quiet + kind, left - 1)
        }
    }
    from(emptyList(), most)
    return runs
}

/** Runs [acts] under [everyScript] and gives [onBroken] the runs that broke the rule. Answers how many runs there were. */
internal fun everyOrder(phone: TwoSlotPhone, seed: Seed, acts: String, most: Int, kinds: List<Fault>, clock: (Int) -> Int, onBroken: (Broken) -> Unit): Int =
    everyScript(most, kinds) { faults -> runActs(phone, seed, acts, faults, clock).also { it.broken?.let(onBroken) }.steps }

internal val SEEDS = listOf(null, Slot.A, Slot.B).flatMap { held -> listOf(null, "A", "B", "a", "").map { Seed(held, it) } } +
    Slot.entries.flatMap { held -> listOf(null, "A", "B").map { Seed(held, it, beside = true) } }

/** Every order of saves, erases and launches of up to [length] acts. */
internal fun actsUpTo(length: Int): List<String> = (1..length).flatMap { n -> (0 until n).fold(listOf("")) { all, _ -> all.flatMap { a -> "SEL".map { a + it } } } }

/** Whose calls a fake phone makes. */
internal enum class Build {
    /** Before issue #27: nothing names the newer copy. */
    NoNote,

    /** The build after it (add3d1ce): a save notes a copy it could not leave alone, and nothing removes the note. */
    KeepsTheNote,

    Today,
}

/**
 * A Keychain of two accounts and the note file, both in memory, in which every call is a step. A note call that [Build.KeepsTheNote] does not
 * make is still a step there, which does nothing, so one script of faults meets the same calls on it and on [Build.Today].
 */
internal abstract class FakePhone(private val build: Build) : TwoSlotPhone {
    /** Each slot's text, and the date of its add in seconds. */
    protected val held = mutableMapOf<Slot, Pair<Int, Double>>()
    private var adds = 0
    var noted: String? = null
        private set
    val copies get() = held.size
    protected lateinit var script: FaultScript

    override fun reset(seed: Seed, script: FaultScript) {
        held.clear()
        seed.held?.let { held[it] = 0 to 1_000.0 }
        if (seed.beside) held[seed.held!!.other] = -1 to 900.0
        noted = seed.note
        adds = 0
        this.script = script
    }

    protected fun add(slot: Slot, text: Int, at: Int): Int = script.step(errSecNotAvailable) {
        if (slot in held) errSecDuplicateItem else errSecSuccess.also { held[slot] = text to at + ++adds / 1e6 }
    }

    protected fun delete(slot: Slot): Int = script.step(errSecNotAvailable) { if (held.remove(slot) != null) errSecSuccess else errSecItemNotFound }

    protected fun note(slot: Slot?): Boolean = when (build) {
        Build.NoNote -> true
        Build.KeepsTheNote -> if (slot == null) noCall() else script.step(false) { true.also { noted = slot.name } }
        Build.Today -> script.step(false) { true.also { noted = slot?.name } }
    }

    private fun noCall(): Boolean = script.step(false) { true }

    /** Which of two copies a read opens. It deletes the other. */
    protected fun settled(): Slot {
        val newest = (if (build == Build.NoNote) null else Slot.entries.firstOrNull { it.name == noted }) ?: pickNewest(held.mapValues { it.value.second })
        leftAlone(newest, ::note, ::delete)
        return newest
    }

    protected fun eraseBoth(): Boolean = Slot.entries.map { delete(it) }.all { it == errSecSuccess || it == errSecItemNotFound }.also { if (it) note(null) }
}

/** The calls `KeychainShelf` makes for one place. */
internal class FakeWallet(build: Build) : FakePhone(build) {
    private var saved = false

    /** What the shelf's `lastKnown` holds. A new process knows none. */
    private var known: Slot? = null

    override fun launchAndRead(): Int? {
        known = null
        val reads = Slot.entries.associateWith { slot -> held[slot]?.let { ReadResult.Bytes(byteArrayOf(it.first.toByte()), StoreVersion(0)) } ?: ReadResult.NotFound }
        val read = slotsOutcome(reads) { settled().also { known = it } }
        reads.entries.singleOrNull { it.value is ReadResult.Bytes }?.let { known = it.key }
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

    override fun erase(): Boolean = eraseBoth().also { if (it) saved = false }
}

/** The calls [KeychainVaults] makes. */
internal class FakeBook(build: Build) : FakePhone(build) {
    private var current: Slot? = null

    override fun launchAndRead(): Int? {
        current = when (held.size) {
            0 -> null
            1 -> held.keys.single()
            else -> settled()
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

    override fun erase(): Boolean = eraseBoth().also { current = null }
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
    fun aLaunchOpensTheLastWrittenKeyInEveryOrderOfFaults() = assertOpensTheLastWritten(FakeWallet(Build.Today), length = 3, most = 2, Fault.Refused, Fault.Killed)

    @Test
    fun aLaunchOpensTheLastWrittenBookInEveryOrderOfFaults() = assertOpensTheLastWritten(FakeBook(Build.Today), length = 3, most = 2, Fault.Refused, Fault.Killed)

    /** Three faults, because a book lost its only copy at the third: a delete that worked and answered a failure, a refused note, and a refused add in the next save. */
    @Test
    fun aDeleteThatWorkedAndAnsweredAFailureNeverCostsBothCopies() = listOf(FakeWallet(Build.Today), FakeBook(Build.Today)).forEach {
        assertOpensTheLastWritten(it, length = 2, most = 3, Fault.Refused, Fault.WrongAnswer, Fault.Killed)
    }

    /** Three faults and two saves, so a note whose removal failed is still there when a later save is cut off. */
    @Test
    fun aNoteThatCouldNotBeRemovedNeverCostsTheLastWrittenCopy() = listOf(FakeWallet(Build.Today), FakeBook(Build.Today)).forEach { phone ->
        for (clock in clocks) for (held in Slot.entries) for (acts in listOf("SLS", "SSS")) {
            everyOrder(phone, Seed(held, null), acts, most = 3, listOf(Fault.Refused, Fault.Killed), clock) { fail("$it") }
        }
    }

    /** After any run, the first launch, save and erase that meet no fault each leave no note, unless there was one copy and they had nothing to settle. */
    @Test
    fun noNoteIsLeftOnceOneCopyIsLeft() = listOf(FakeWallet(Build.Today), FakeBook(Build.Today)).forEach { phone ->
        for (clock in clocks) for (seed in SEEDS) for (acts in actsUpTo(2)) {
            everyScript(most = 2, listOf(Fault.Refused, Fault.WrongAnswer, Fault.Killed)) { faults ->
                val steps = runActs(phone, seed, acts, faults, clock).steps
                val run = "$seed $acts $faults"
                val two = phone.copies == 2
                val opened = phone.launchAndRead()
                if (two) assertNull(phone.noted, "a launch after $run")
                assertEquals(if (opened == null) 0 else 1, phone.copies, "a launch after $run")
                assertTrue(phone.save(9, clock(9)), "a save after $run")
                if (opened != null) assertNull(phone.noted, "a save after $run")
                assertEquals(1, phone.copies, "a save after $run")
                assertTrue(phone.erase(), "an erase after $run")
                assertNull(phone.noted, "an erase after $run")
                steps
            }
        }
    }

    @Test
    fun aLaunchWhoseDeleteFailsLeavesTheNoteAsItWas() = listOf(FakeWallet(Build.Today), FakeBook(Build.Today)).forEach { phone ->
        for (seed in SEEDS.filter { it.beside }) for (fault in listOf(Fault.Refused, Fault.WrongAnswer)) {
            phone.reset(seed, FaultScript(listOf(fault)))
            phone.launchAndRead()
            assertEquals(seed.note, phone.noted, "$seed $fault")
            assertEquals(if (fault == Fault.Refused) 2 else 1, phone.copies, "$seed $fault")
        }
    }

    /**
     * The clock moves forward, so the dates are right, and the first launch that differs from the build that kept its notes opens a newer copy.
     * After that launch the copies lie in other slots, so the script's later faults may meet other calls.
     */
    @Test
    fun withTheClockRightNoLaunchOpensAnOlderCopyThanWhenNotesStayed() {
        val (forward, _) = clocks
        val phones = listOf<(Build) -> FakePhone>(::FakeWallet, ::FakeBook).map { it(Build.Today) to it(Build.KeepsTheNote) }
        for ((today, before) in phones) {
            fun compare(seed: Seed, acts: String, most: Int) = everyScript(most, listOf(Fault.Refused, Fault.Killed)) { faults ->
                val now = runActs(today, seed, acts, faults, forward)
                val then = runActs(before, seed, acts, faults, forward)
                val (new, old) = now.opened.zip(then.opened).firstOrNull { (new, old) -> new != old } ?: (null to null)
                if (new != null && old != null) assertTrue(new > old, "$seed $acts $faults opened ${now.opened}, was ${then.opened}")
                maxOf(now.steps, then.steps)
            }
            for (seed in SEEDS) for (acts in actsUpTo(2)) compare(seed, acts, most = 2)
            for (held in Slot.entries) compare(Seed(held, null), "SS", most = 3) // a save cut off, a launch whose delete fails, and a save cut off
        }
    }

    /** Save 1's delete is refused, so its slot is noted. A launch leaves copy 1 alone, and save 2 dies after its add to the other slot. */
    @Test
    fun aNoteLeftBehindMadeTheseRunsOpenTheOlderCopy() {
        val (forward, _) = clocks
        val beforeTheCut = mapOf<(Build) -> FakePhone, Int>(::FakeWallet to 6, ::FakeBook to 5) // the key's save 2 first finds its copy's own slot taken
        beforeTheCut.forEach { (phone, steps) ->
            val faults = List(steps) { if (it == 1) Fault.Refused else Fault.None } + Fault.Killed
            fun lastOpened(build: Build) = runActs(phone(build), Seed(Slot.B, null), "SLS", faults, forward).opened.last()
            assertEquals(1, lastOpened(Build.KeepsTheNote))
            assertEquals(3, lastOpened(Build.Today))
        }
    }

    @Test
    fun withoutTheNoteTheseRunsFindTheBug() = listOf(FakeWallet(Build.NoNote), FakeBook(Build.NoNote)).forEach { phone ->
        val (forward, back) = clocks
        val leftOver = listOf(Fault.None, Fault.Refused) // the add, then the delete of the old copy
        val seed = Seed(Slot.B, null)
        assertNull(runActs(phone, seed, "S", leftOver, forward).broken)
        assertEquals(Broken(seed, "S", leftOver, opened = 0, allowed = setOf(1)), runActs(phone, seed, "S", leftOver, back).broken)
    }

    @Test
    fun aWriteIsDoneOnlyWhenItsCopyIsAloneOrNoted() {
        for (noted in listOf(true, false)) {
            for (left in listOf(errSecSuccess, errSecItemNotFound, errSecNotAvailable)) {
                val notes = mutableListOf<Slot?>()
                assertEquals(noted || left != errSecNotAvailable, settledOn(Slot.B, { notes += it; noted }, { left }), "noted $noted, delete $left")
                assertEquals(listOf(if (left == errSecNotAvailable) Slot.B else null), notes, "noted $noted, delete $left")
            }
        }
    }

    @Test
    fun aCopyIsLeftAloneOnlyWhenTheOlderOneIsGone() {
        for (removed in listOf(true, false)) {
            for (left in listOf(errSecSuccess, errSecItemNotFound, errSecNotAvailable)) {
                val calls = mutableListOf<String>()
                val gone = left != errSecNotAvailable
                assertEquals(gone, leftAlone(Slot.B, { calls += "note $it"; removed }, { calls += "delete $it"; left }), "removed $removed, delete $left")
                assertEquals(listOf("delete A") + if (gone) listOf("note null") else emptyList(), calls, "removed $removed, delete $left")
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
        for (phone in listOf(FakeWallet(Build.Today), FakeBook(Build.Today))) {
            val delete = listOf(Fault.None, Fault.Refused) // the add, then the delete of the old copy
            assertEquals(4, savesAfter(phone, Slot.B, delete, firstWorks = true, clock))
            assertEquals(4, savesAfter(phone, Slot.B, delete + Fault.Refused, firstWorks = false, clock), "the note was refused too")
        }
    }

    @Test
    fun aSaveWorksAfterACreateThatLeftBothItsCopies() = clocks.forEach { clock ->
        assertEquals(4, savesAfter(FakeWallet(Build.Today), held = null, listOf(Fault.None, Fault.None, Fault.Refused), firstWorks = true, clock))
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
    fun aRemovedNoteIsGoneForItsNetworkAndNameOnly() {
        val all = listOf(KeyNetwork.TEST, KeyNetwork.MAIN).flatMap { network -> names.map { network to it } }
        all.forEach { (network, name) -> assertTrue(NewestCopy(network, name).note(null), "nothing was noted for $network $name") }
        all.forEach { (network, name) -> assertTrue(NewestCopy(network, name).note(Slot.B)) }
        all.forEachIndexed { i, (network, name) ->
            repeat(2) { assertTrue(NewestCopy(network, name).note(null), "removal ${it + 1} of $network $name") }
            assertFalse(NSFileManager.defaultManager.fileExistsAtPath("$folder/${network.folder(name)}"), "$network $name")
            assertEquals(List<Slot?>(all.size) { if (it <= i) null else Slot.B }, all.map { (network, name) -> NewestCopy(network, name).slot() })
        }
        assertTrue(NewestCopy(KeyNetwork.MAIN, names[0]).note(Slot.A))
        assertEquals(Slot.A, NewestCopy(KeyNetwork.MAIN, names[0]).slot(), "noted again after a removal")
    }

    @Test
    fun aNoteThatCannotBeRemovedSaysSoAndStays() {
        val note = NewestCopy(KeyNetwork.MAIN, names[0])
        assertTrue(note.note(Slot.A))
        fun mode(posix: Int) = assertTrue(NSFileManager.defaultManager.setAttributes(mapOf<Any?, Any?>(NSFilePosixPermissions to posix), ofItemAtPath = "$folder/main", error = null))
        mode(0x16D) // 0555: nothing in the folder can be removed
        try {
            assertFalse(note.note(null))
            assertEquals(Slot.A, note.slot())
        } finally {
            mode(0x1ED) // 0755
        }
        assertTrue(note.note(null))
        assertNull(note.slot())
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
        assertTrue(note.note(null), "a removal takes the folder away")
        assertTrue(note.note(Slot.B))
        assertEquals(Slot.B, note.slot())
    }
}
