package com.mebit.app.data

import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.TxSeen
import kotlinx.coroutines.runBlocking

/**
 * [DescribedCore.findTx] of a test in which no node may be asked. It throws an Error, which no code of the app catches, so a question that should
 * not be there fails the test. A test core names its own [DescribedCore.findTx], because the default asks the real nodes.
 */
internal val ASKS_NO_NODE: (KeyNetwork, String) -> TxSeen = { _, txid -> throw AssertionError("a node was asked about $txid") }

/** [DescribedCore.findTx] over nodes that never saw any transaction. */
internal val KNOWS_NOTHING: (KeyNetwork, String) -> TxSeen = { _, _ -> TxSeen.NOT_KNOWN }

/** The user's clear of [guard] over [form], run to its end before it returns. */
internal fun GuardExits.clearNow(guard: Unsettled, form: SendDraft = SendDraft(141L)): ClearAnswer = runBlocking { clearUnconfirmedSend(guard, form) }

/**
 * The line on which the guard file remembers a payment of [guardKey] that its user cleared at [atSeconds], with every txid of its [chain], oldest first.
 * Of a chain that holds a [cancel] it says how many come before the first one when [beforeCancel] does.
 */
internal fun unseenLine(guardKey: String, atSeconds: Long, vararg chain: String, cancel: Boolean = false, beforeCancel: Int? = null): String =
    "$guardKey unseen $atSeconds ${chain.joinToString(",")}${if (cancel) " cancel" else ""}${beforeCancel?.let { " $it" }.orEmpty()}\n"

/** The lines of this guard file that stop a payment by themselves, so all but those of payments that a user cleared. */
internal fun FakePlainFile.guardLines(): List<String> = text.orEmpty().lines().filter { it.isNotEmpty() && " unseen " !in it }
