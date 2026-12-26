package com.mebit.app

import com.mebit.app.data.FIRST_TX
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.NodeChoice
import com.mebit.ffi.signer.chainFindTx
import com.mebit.ffi.signer.chainUseNode
import kotlin.native.EagerInitialization
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Every request of the real library goes to a closed port of the computer that runs the tests from now on. */
internal fun useNoNode() = KeyNetwork.entries.forEach { chainUseNode(NodeChoice.Own("https://127.0.0.1:1/api"), it) }

// This program holds the real library, so a call that a test did not fake would ask the public nodes or post to them. This runs before the first test.
@Suppress("unused")
@OptIn(ExperimentalStdlibApi::class)
@EagerInitialization
private val noNode: Unit = useNoNode()

/** No test of this program can reach a node, whatever it forgets to fake. */
class NoRealNodeIosTest {
    @Test
    fun aCallThatNoTestFakedEndsOnThisComputer() {
        for (network in KeyNetwork.entries) {
            val said = assertFailsWith<MobileSignerException>("$network") { chainFindTx(FIRST_TX.txid, network) }.message.orEmpty()
            assertTrue("127.0.0.1:1/" in said && "blockstream" !in said && "mempool" !in said, "$network: $said")
        }
    }
}
