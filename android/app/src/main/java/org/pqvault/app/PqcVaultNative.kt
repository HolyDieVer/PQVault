package org.pqvault.app

/** Opaque Rust-owned keys; Kotlin receives only encrypted packages and public fingerprints. */
interface PqcVaultNative {
    fun pqcCreateKeys(password: ByteArray): ByteArray
    fun pqcUnlockKeys(data: ByteArray, password: ByteArray): Long
    fun pqcKeyFingerprints(keyHandle: Long): ByteArray
    fun pqcCloseKeys(keyHandle: Long)
    fun create(keyHandle: Long): Long
    fun unlock(data: ByteArray, keyHandle: Long): Long
}

val jniPqcVaultNative: PqcVaultNative = object : PqcVaultNative {
    override fun pqcCreateKeys(password: ByteArray) = NativeBridge.pqcCreateKeys(password)
    override fun pqcUnlockKeys(data: ByteArray, password: ByteArray) = NativeBridge.pqcUnlockKeys(data, password)
    override fun pqcKeyFingerprints(keyHandle: Long) = NativeBridge.pqcKeyFingerprints(keyHandle)
    override fun pqcCloseKeys(keyHandle: Long) = NativeBridge.pqcCloseKeys(keyHandle)
    override fun create(keyHandle: Long) = NativeBridge.create(keyHandle)
    override fun unlock(data: ByteArray, keyHandle: Long) = NativeBridge.unlock(data, keyHandle)
}
