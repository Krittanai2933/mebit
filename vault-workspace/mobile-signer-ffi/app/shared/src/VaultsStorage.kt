package com.mebit.app

import androidx.compose.runtime.Composable
import com.mebit.ffi.signer.KeyNetwork

/** What the saved-vaults store holds, learned without a prompt. */
sealed interface VaultsProbe {
    data object Empty : VaultsProbe

    data object Present : VaultsProbe

    /** A copy is there but its OS key is gone for good, as after the phone's screen lock was removed, so nothing will ever open it. */
    data object KeyGone : VaultsProbe

    data class Unavailable(val why: Why) : VaultsProbe
}

/** One small text saved by the OS's secret store and replaced whole. Never throws. */
internal interface VaultsStorage {
    /** The text, "" when nothing is saved, null when it could not be read this moment, which proves nothing about what is saved. Never shows a sheet. */
    fun read(): String?

    /** Replaces the text whole, so a reader finds the old text or the new. True when the new text is saved. Never prompts. */
    fun write(text: String): Boolean

    /** True when nothing is left saved. Never prompts. */
    fun delete(): Boolean

    /** What this store holds, learned without a prompt. */
    fun probe(): VaultsProbe = when (val t = read()) {
        null -> VaultsProbe.Unavailable(Why.TryLater)
        "" -> VaultsProbe.Empty
        else -> VaultsProbe.Present
    }

    /** True when an owner check already passed for this store's next read. */
    fun ownerReady(): Boolean = false
}

/** This platform's store for [network]'s saved vaults. */
@Composable
internal expect fun rememberVaultsStorage(network: KeyNetwork): VaultsStorage
