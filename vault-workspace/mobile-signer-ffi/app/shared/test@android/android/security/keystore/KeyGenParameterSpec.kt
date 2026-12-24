package android.security.keystore

import java.security.spec.AlgorithmParameterSpec

/** Stands in for the phone's own class, which the host JVM's android.jar only declares: it carries the alias, all that a fake Keystore reads. */
class KeyGenParameterSpec private constructor(val keystoreAlias: String) : AlgorithmParameterSpec {
    class Builder(private val alias: String, @Suppress("UNUSED_PARAMETER") purposes: Int) {
        fun setKeySize(@Suppress("UNUSED_PARAMETER") size: Int) = this
        fun setBlockModes(@Suppress("UNUSED_PARAMETER") vararg modes: String) = this
        fun setEncryptionPaddings(@Suppress("UNUSED_PARAMETER") vararg paddings: String) = this
        fun setUnlockedDeviceRequired(@Suppress("UNUSED_PARAMETER") required: Boolean) = this
        fun build() = KeyGenParameterSpec(alias)
    }
}
