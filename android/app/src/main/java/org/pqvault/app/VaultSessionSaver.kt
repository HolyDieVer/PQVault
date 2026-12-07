package org.pqvault.app

/** Native work never holds a lease across provider IO; invalidated results cannot start a write. */
class VaultSessionSaver(private val lease: NativeSessionLease, private val native: VaultPersistenceNative) {
    private fun active(handle: Long, epoch: Long) = lease.epoch() == epoch && lease.current() == handle && handle > 0L

    private fun snapshot(handle: Long, epoch: Long): ByteArray {
        check(active(handle, epoch)) { "Session invalidated" }
        val encrypted = native.save(handle)
        if (!active(handle, epoch)) {
            encrypted.fill(0)
            error("Session invalidated")
        }
        return encrypted
    }

    fun persist(handle: Long, epoch: Long, files: VaultFileStorage, source: VaultLocation, create: Boolean = false) {
        val encrypted = snapshot(handle, epoch)
        if (create) files.create(source, encrypted) { active(handle, epoch) }
        else files.save(source, encrypted) { active(handle, epoch) }
    }
}
