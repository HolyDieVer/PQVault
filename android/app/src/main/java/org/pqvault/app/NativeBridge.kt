package org.pqvault.app

object NativeBridge {
    init { System.loadLibrary("pqvault_ffi") }
    external fun pqcCreateKeys(password: ByteArray): ByteArray
    external fun pqcUnlockKeys(data: ByteArray, password: ByteArray): Long
    external fun pqcKeyFingerprints(keyHandle: Long): ByteArray
    external fun pqcCloseKeys(keyHandle: Long)
    external fun create(keyHandle: Long): Long
    external fun unlock(data: ByteArray, keyHandle: Long): Long
    external fun snapshot(handle: Long): String
    external fun upsert(handle: Long, entryJson: String)
    external fun remove(handle: Long, entryId: String)
    external fun reveal(handle: Long, entryId: String): ByteArray
    external fun generatePassword(length: Int, types: Int): ByteArray
    external fun addCategory(handle: Long, name: String): String
    external fun upsertCategory(handle: Long, categoryJson: String)
    external fun save(handle: Long): ByteArray
    external fun close(handle: Long)
    // Library API only. Identity enrollment and sharing screens are not implemented.
    external fun share(handle: Long, recipientPublic: ByteArray, senderSeed: ByteArray, context: ByteArray): ByteArray
    external fun receiveShare(data: ByteArray, recipientSeed: ByteArray, trustedSenderPublic: ByteArray, context: ByteArray, destinationKeyHandle: Long): Long
}
