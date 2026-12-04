package org.pqvault.app

/** Produces only authenticated ciphertext; no master password is required by a session. */
fun interface VaultPersistenceNative {
    fun save(handle: Long): ByteArray
}

object JniVaultPersistenceNative : VaultPersistenceNative {
    override fun save(handle: Long): ByteArray = NativeBridge.save(handle)
}
