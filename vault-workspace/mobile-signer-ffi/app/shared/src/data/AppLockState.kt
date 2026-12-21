package com.mebit.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mebit.app.BiometricResult
import com.mebit.app.Biometrics
import com.mebit.app.SleepCountingTime
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * When the app asks for the owner again: after it has been in the background for more than a minute, and before it signs a send.
 * Only matters once the user turned the lock on, except that a phone whose own lock is gone signs nothing. In memory only: a cold
 * start begins at the wallet gate, which asks for the owner itself when a wallet is saved, and this lock starts unlocked with the nav
 * host that owns it.
 */
class AppLockState(internal val clock: TimeSource = SleepCountingTime) {
    var locked: Boolean by mutableStateOf(false)
        private set

    private var leftAt: TimeMark? = null

    fun onBackground() {
        leftAt = clock.markNow()
    }

    /** [enabled] is whether App Lock is in force ([Wallets.appLockInForce]). */
    fun onForeground(enabled: Boolean) {
        val left = leftAt
        leftAt = null
        if (enabled && left != null && left.elapsedNow() > GRACE) locked = true
    }

    fun unlock() {
        locked = false
    }

    /**
     * Asks for the owner before spending while App Lock is in force. A phone whose own lock is gone is asked even with it off,
     * and its check answers Unavailable, so it signs nothing. Fails closed, so anything but a match refuses.
     */
    suspend fun confirm(biometrics: Biometrics, enabled: Boolean, reason: String): Boolean =
        (!enabled && biometrics.available()) || biometrics.authenticate(reason, allowPasscode = true) == BiometricResult.Success

    /**
     * Asks for the owner before the 24 words open once first setup is over, with App Lock on or off. A phone whose own lock is gone
     * is not asked and shows no words. Fails closed, so anything but a match keeps them shut.
     */
    suspend fun confirmWords(biometrics: Biometrics): Boolean =
        biometrics.available() && biometrics.authenticate("ยืนยันตัวตนเพื่อดู 24 คำ", allowPasscode = true) == BiometricResult.Success

    private companion object {
        val GRACE = 60.seconds
    }
}
