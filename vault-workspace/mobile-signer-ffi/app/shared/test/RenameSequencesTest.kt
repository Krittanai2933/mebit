package com.mebit.app.data

import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Names a user may type, half of them names the app gives by itself, few enough that they meet often. */
private val TYPED = listOf(
    "ออม", "บ้าน", "Work", "กระเป๋าใช้จ่าย", "กระเป๋า 2", "กระเป๋า 3", "กระเป๋า 2147483647", "กระเป๋า Jade", "กระเป๋า Jade 2", "กระเป๋า Trezor",
    "Wallet 1", "Wallet 2", "Wallet 3", "มือถือของฉัน", "มือถือ 2", "มือถือ 3", "มือถือ 11", "มือถือ 12",
)

/**
 * Random runs of adding, renaming, deleting and restarting against a model that only holds each thing's name. The seed is fixed, so a
 * failure comes back, and its message holds the steps that led to it.
 */
class RenameSequencesTest {
    @Test
    fun noSequenceOfStepsMakesTwoThingsShareANameOrLosesOne(): Unit = runBlocking {
        val outcomes = mutableMapOf<String, Int>()
        for (seed in 1..6) run(Random(seed), "seed $seed") { outcomes[it] = (outcomes[it] ?: 0) + 1 }
        for (step in listOf("add phone key", "add device key", "add wallet", "delete", "restart", "Saved", "Taken")) {
            assertTrue((outcomes[step] ?: 0) >= 10, "$step ran too few times to prove anything: $outcomes")
        }
    }

    private suspend fun run(random: Random, seed: String, count: (String) -> Unit) {
        val phone = NamedPhone()
        var app = phone.open()
        val model = LinkedHashMap<NameTarget, String>()
        val steps = mutableListOf<String>()
        var made = 0

        fun added(target: NameTarget) {
            model[target] = assertNotNull(app.names.of(target), "$seed: $steps")
        }

        repeat(120) {
            val roll = random.nextInt(100)
            when {
                roll < 10 && app.wallets.addRefusal() == null -> {
                    steps += "add phone key"
                    added(app.importKey(++made))
                    count("add phone key")
                }
                roll < 20 && model.keys.count { it is NameTarget.SavedKey } < 6 -> {
                    val fingerprint = (0xa0000000u + (++made).toUInt()).toString(16)
                    val kind = WalletKind.entries.random(random)
                    val typed = TYPED.random(random)
                    val free = model.none { (t, name) -> t is NameTarget.Key && name == typed }
                    steps += "add $kind key \"$typed\""
                    assertEquals(free, app.confirmDeviceKey(kind, fingerprint, typed), "$seed: $steps")
                    if (free) {
                        model[NameTarget.SavedKey(app.book.current.keys.last().id)] = typed
                        count("add device key")
                    }
                }
                roll < 35 -> {
                    val fingerprint = (0xb0000000u + (++made).toUInt()).toString(16)
                    val type = AddressType.entries.random(random)
                    val keys = app.keyring.keys.filter { it.verified }.shuffled(random).take(3)
                    val target = when (random.nextInt(4)) {
                        0 -> NameTarget.SingleSig(app.addSingleSig(fingerprint, type).id)
                        1 -> NameTarget.Hardware(app.addHardware(WalletKind.JADE, fingerprint, type).id)
                        2 -> NameTarget.Hardware(app.addHardware(WalletKind.TREZOR_SAFE7, fingerprint, type).id)
                        else -> if (keys.size == 3) NameTarget.Vault(app.addVault(keys).id) else null
                    }
                    if (target != null) {
                        steps += "add $target"
                        added(target)
                        count("add wallet")
                    }
                }
                roll < 75 && model.isNotEmpty() -> {
                    val target = model.keys.random(random)
                    val typed = TYPED.random(random)
                    val isKey = target is NameTarget.Key
                    val taken = model.any { (t, name) -> t != target && t is NameTarget.Key == isKey && name == typed }
                    steps += "rename $target \"$typed\""
                    val expected = if (taken) NameSave.Taken else NameSave.Saved
                    assertEquals(expected, app.names.rename(target, typed), "$seed: $steps")
                    if (!taken) model[target] = typed
                    count(expected.name)
                }
                roll < 88 && model.isNotEmpty() -> {
                    val target = model.keys.random(random)
                    steps += "delete $target"
                    when (target) {
                        is NameTarget.PhoneKey -> assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(target.place), app.book, ownerCheck = { true }), "$seed: $steps")
                        is NameTarget.SavedKey -> assertEquals(KeyRemoval.Removed, app.keyring.tryDelete(target.id) { true }, "$seed: $steps")
                        is NameTarget.SingleSig -> assertEquals(SingleSigRemoval.Removed, app.singleSigs.remove(target.id) { true }, "$seed: $steps")
                        is NameTarget.Hardware -> assertEquals(HardwareRemoval.Removed, app.hardware.remove(target.id) { true }, "$seed: $steps")
                        is NameTarget.Vault -> assertEquals(VaultRemoval.Removed, app.vaults.remove(target.id) { true }, "$seed: $steps")
                    }
                    model.remove(target)
                    count("delete")
                }
                else -> {
                    steps += "restart"
                    app = phone.open()
                    count("restart")
                }
            }
            check(app, model, "$seed: $steps")
        }
        check(phone.open(), model, "$seed, the last launch: $steps")
    }

    /** The screens show exactly the model's names, the stored book holds them, and no two keys and no two wallets share one. */
    private fun check(app: NamedApp, model: Map<NameTarget, String>, steps: String) {
        assertEquals(model.toMap(), model.keys.associateWith { app.names.of(it) }, steps)
        val keys = model.filterKeys { it is NameTarget.Key }.values
        val wallets = model.filterKeys { it is NameTarget.Wallet }.values
        assertEquals(keys.sorted(), app.keyNames().sorted(), steps)
        assertEquals(wallets.sorted(), app.walletNames().sorted(), steps)
        assertEquals(keys.size, keys.toSet().size, "two keys share a name, $steps")
        assertEquals(wallets.size, wallets.toSet().size, "two wallets share a name, $steps")
    }
}
