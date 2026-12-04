package org.pqvault.app

/** Native secret operations run off Main; lifecycle ownership stays in SecretBuffer. */
interface PasswordNative {
    fun reveal(handle: Long, id: String): ByteArray
    fun generate(length: Int, types: Int): ByteArray
}

object JniPasswordNative : PasswordNative {
    override fun reveal(handle: Long, id: String) = NativeBridge.reveal(handle, id)
    override fun generate(length: Int, types: Int) = NativeBridge.generatePassword(length, types)
}
