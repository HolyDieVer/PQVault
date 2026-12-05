package org.pqvault.app

/** Produces only authenticated ciphertext; no master password is required by a session. */
fun interface VaultPersistenceNative {
    fun save(handle: Long): ByteArray
}

val jniVaultPersistenceNative = VaultPersistenceNative { NativeBridge.save(it) }
