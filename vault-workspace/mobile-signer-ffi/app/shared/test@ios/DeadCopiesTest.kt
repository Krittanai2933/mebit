package com.mebit.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import platform.Security.errSecDuplicateItem
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecNotAvailable
import platform.Security.errSecSuccess

/** What the two stores do differently with their two slots. */
private enum class Kept { Key, Book }

/**
 * An iPhone whose passcode can be cycled, one record in two slots, and the app over it, by what the phone answered on 24 Dec 2026: a cycle
 * leaves every item there and dead, an add over a dead one answers errSecNotAvailable, and a delete works. The decisions are the app's own
 * functions. The calls between them are those of KeychainShelf and KeychainVaults, which no test executable can run. Every add, delete and
 * note is a step of [script]. The clock moves back at each add, so only the note tells two copies apart.
 */
private class CycledPhone(private val kept: Kept) {
    private class Item(val text: Int, val date: Double, var dead: Boolean = false)

    private val items = mutableMapOf<Slot, Item>()
    private var noted: Slot? = null
    private var adds = 0
    lateinit var script: FaultScript

    // What the app's process knows. A new one knows nothing.
    private var newest: Slot? = null
    private var onPhone = false
    private var owed = false

    /** The record the app holds in memory. */
    var memory: Int? = null
        private set

    /** A new key's Create whose add worked and answered a failure. The store said it was not saved, and a retry meets the copy as another key's. */
    val newKeyUnsure get() = kept == Kept.Key && memory != null && !onPhone && items.isNotEmpty()

    val allDead get() = items.values.all { it.dead }

    private fun add(slot: Slot, text: Int): Int = script.step(errSecNotAvailable) {
        when (items[slot]?.dead) {
            null -> errSecSuccess.also { items[slot] = Item(text, 1_000.0 - ++adds) }
            true -> errSecNotAvailable
            false -> errSecDuplicateItem
        }
    }

    private fun delete(slot: Slot): Int = script.step(errSecNotAvailable) { if (items.remove(slot) != null) errSecSuccess else errSecItemNotFound }

    private fun note(slot: Slot?): Boolean = script.step(false) { true.also { noted = slot } }

    private fun status(slot: Slot): Int = when (items[slot]?.dead) {
        null -> errSecItemNotFound
        true -> errSecNotAvailable
        false -> errSecInteractionNotAllowed
    }

    /** The app is opened again, and what it finds is in [memory]. Copies of which none opens are erased by the user, on the recovery screen. */
    fun launch() {
        newest = null
        owed = false
        memory = null
        val reads = Slot.entries.associateWith { slot ->
            readOutcome(if (items[slot]?.dead == false) errSecSuccess else status(slot), items[slot]?.takeIf { !it.dead }?.let { byteArrayOf(it.text.toByte()) }, StoreVersion(0))
        }
        val read = slotsOutcome(reads) {
            (noted ?: pickNewest(items.mapValues { it.value.date })).also {
                newest = it
                leftAlone(it, ::note, ::delete)
            }
        }
        memory = (read as? ReadResult.Bytes)?.bytes?.single()?.toInt()
        reads.entries.singleOrNull { it.value is ReadResult.Bytes }?.let { newest = it.key }
        onPhone = memory != null
        if (memory == null && items.isNotEmpty()) {
            // The recovery screen stays until an erase works.
            while (!Slot.entries.map(::delete).all { it == errSecSuccess || it == errSecItemNotFound }) continue
            note(null)
        }
    }

    /** A change by the user, saved as the app saves it. True when the store said it is written. */
    fun save(text: Int): Boolean {
        memory = text
        return write(text).also { owed = !it }
    }

    private fun write(text: Int): Boolean = when {
        kept == Kept.Book -> {
            val slot = newest?.other ?: Slot.A
            var added = add(slot, text)
            if (added == errSecDuplicateItem || added == errSecNotAvailable) {
                delete(slot)
                added = add(slot, text)
            }
            if (added != errSecSuccess) false else settledOn(slot.also { newest = it }, ::note, ::delete)
        }
        onPhone -> replaceInFreeSlot(newest, { add(it, text) }, ::delete, { newest = it }, ::note) == errSecSuccess
        else -> (createInBothSlots({ add(it, text) }, { delete(it) }) == errSecSuccess).also { if (it) newest = Slot.A }
    }.also { if (it) onPhone = true }

    fun cycle() = items.values.forEach { it.dead = true }

    /** The app comes back to the front: up to six tries, as WalletGate makes them. True when nothing is owed any more. */
    fun returns(): Boolean {
        repeat(6) {
            val statuses = Slot.entries.map(::status)
            // The probe of a book also asks for an account nothing is saved under, and the other nine places of a key are empty here.
            val lost = if (kept == Kept.Book) {
                vaultsProbeOutcome(statuses + errSecItemNotFound, passcodeSet = true, unlocked = true).let { it == VaultsProbe.KeyGone || it == VaultsProbe.Empty }
            } else {
                namedProbeOutcome(statuses + List(18) { errSecItemNotFound }, passcodeSet = true, unlocked = true).let { it == StoreProbe.KeyGone || it == StoreProbe.Empty }
            }
            if (memory != null && (onPhone || kept == Kept.Book) && lost) owed = true
            if (owed && write(memory!!)) owed = false
            if (!owed) return true
        }
        return false
    }
}

/** GitHub issue #151, with every order of saves, passcode cycles and app restarts, and faults at every Keychain call between them. */
class DeadCopiesTest {
    /**
     * Runs [acts] on a phone holding text 0: S a save, C a passcode cycle and the app's return, L a restart of the app. Then the app returns
     * once more with nothing failing, and a restart must open what it held. In between, a restart must open the last save that answered
     * it was written, or a later one. Answers how many steps it took.
     */
    private fun run(kept: Kept, acts: String, faults: List<Fault>): Int {
        val phone = CycledPhone(kept)
        phone.script = FaultScript(emptyList())
        phone.launch()
        assertTrue(phone.save(0))
        phone.launch()
        val script = FaultScript(faults)
        phone.script = script
        var allowed = setOf<Int?>(0)
        fun launch() {
            while (true) {
                try {
                    phone.launch()
                    break
                } catch (e: ProcessKilled) {
                    continue
                }
            }
            if (phone.memory !in allowed) fail("$kept $acts $faults: a restart opened ${phone.memory}, not one of $allowed")
            allowed = setOf(phone.memory)
        }
        acts.forEachIndexed { i, act ->
            try {
                when (act) {
                    'S' -> {
                        allowed = allowed + (i + 1)
                        if (phone.save(i + 1)) allowed = setOf(i + 1)
                    }
                    'C' -> {
                        phone.cycle()
                        allowed = setOf(null, phone.memory)
                        if (phone.returns()) allowed = setOf(phone.memory)
                    }
                    else -> launch()
                }
            } catch (e: ProcessKilled) {
                launch()
            }
        }
        val steps = script.steps
        phone.script = FaultScript(emptyList())
        if (phone.newKeyUnsure) {
            // The one gap left, which is older than issue #151: only a restart settles it, and a cycle before that restart costs the new key.
            assertFalse(phone.returns(), "$kept $acts $faults: the gap is closed, so check this run as the others")
            val opens = if (phone.allDead) setOf(null) else allowed - null
            phone.launch()
            assertTrue(phone.memory in opens, "$kept $acts $faults: the restart after a new key's unsure save opened ${phone.memory}, not one of $opens")
            return steps
        }
        val held = phone.memory
        assertTrue(phone.returns(), "$kept $acts $faults: a save is still owed though nothing fails")
        phone.launch()
        assertEquals(held, phone.memory, "$kept $acts $faults: the restart after a quiet return")
        return steps
    }

    private fun every(kept: Kept, acts: List<String>, most: Int, vararg kinds: Fault) = acts.forEach { a -> everyScript(most, kinds.toList()) { faults -> run(kept, a, faults) } }

    private val orders = (1..4).flatMap { n -> (0 until n).fold(listOf("")) { all, _ -> all.flatMap { a -> "SCL".map { a + it } } } }

    @Test
    fun noOrderOfSavesCyclesAndRestartsLosesAKey() {
        every(Kept.Key, orders, most = 1, Fault.Refused, Fault.WrongAnswer, Fault.Killed)
        every(Kept.Key, orders.filter { it.length <= 3 }, most = 2, Fault.Refused, Fault.WrongAnswer, Fault.Killed)
    }

    @Test
    fun noOrderOfSavesCyclesAndRestartsLosesTheWalletList() {
        every(Kept.Book, orders, most = 1, Fault.Refused, Fault.WrongAnswer, Fault.Killed)
        every(Kept.Book, orders.filter { it.length <= 3 }, most = 2, Fault.Refused, Fault.WrongAnswer, Fault.Killed)
    }
}
