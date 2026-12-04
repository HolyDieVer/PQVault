package org.pqvault.app

object NativeBridge {
    init { System.loadLibrary("pqvault_ffi") }
    external fun create(password: ByteArray): Long
    external fun unlock(data: ByteArray, password: ByteArray): Long
    external fun snapshot(handle: Long): String
    external fun upsert(handle: Long, entryJson: String)
    external fun remove(handle: Long, entryId: String)
    external fun reveal(handle: Long, entryId: String): ByteArray
    external fun addCategory(handle: Long, name: String): String
    external fun save(handle: Long): ByteArray
    external fun close(handle: Long)
}
