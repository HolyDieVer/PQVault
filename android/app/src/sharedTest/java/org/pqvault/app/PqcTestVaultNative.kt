package org.pqvault.app

import java.io.File

/** Real JNI fixtures only: retains encrypted packages indexed by public hashes, never passwords or handles. */
object PqcTestVaultNative : PqcVaultNative by jniPqcVaultNative {
    private val packages = mutableMapOf<String, ByteArray>()

    fun create(password: ByteArray): Long = try {
        val encrypted = withPassword(password) { pqcCreateKeys(it) }
        try {
            val key = withPassword(password) { pqcUnlockKeys(encrypted, it) }
            try {
                val fingerprints = pqcKeyFingerprints(key)
                synchronized(packages) { packages[index(fingerprints)] = encrypted.copyOf() }
                create(key)
            } finally { runCatching { pqcCloseKeys(key) } }
        } finally { encrypted.fill(0) }
    } finally { password.fill(0) }

    fun unlock(data: ByteArray, password: ByteArray): Long = try {
        val encrypted = packageFor(fingerprintsFor(data))
        try {
            val key = withPassword(password) { pqcUnlockKeys(encrypted, it) }
            try { unlock(data, key) }
            finally { runCatching { pqcCloseKeys(key) } }
        } finally { encrypted.fill(0) }
    } finally { password.fill(0) }

    fun packageFor(fingerprints: ByteArray): ByteArray = synchronized(packages) {
        packages[index(fingerprints)]?.copyOf() ?: error("No synthetic owner package for fingerprints")
    }

    /** Untrusted v2 lookup hint; native unlock still authenticates the package and complete vault. */
    fun fingerprintsFor(data: ByteArray): ByteArray {
        require(data.size in 4649..16_781_865 && data[8] == 2.toByte() && data[9] == 0.toByte())
        require(data.copyOfRange(0, 8).contentEquals("PQVAULT\u0000".toByteArray(Charsets.US_ASCII)))
        require(data.copyOfRange(68, 76).contentEquals("PQVTRN01".toByteArray(Charsets.US_ASCII)))
        return data.copyOfRange(80, 144)
    }

    fun writeFixture(directory: File, data: ByteArray) {
        installPackage(File(directory, "no-backup/pqc"), data)
        File(directory, "vault.pqv").writeBytes(data)
    }

    fun installPackage(directory: File, data: ByteArray) {
        val fingerprints = fingerprintsFor(data)
        val encrypted = packageFor(fingerprints)
        try {
            val storage = PqcKeyStorage(directory)
            val existing = runCatching { storage.read(fingerprints) }.getOrNull()
            if (existing != null) {
                try { check(existing.contentEquals(encrypted)) } finally { existing.fill(0) }
            } else storage.createVerified(fingerprints, encrypted) { it.contentEquals(encrypted) }
        } finally { encrypted.fill(0); fingerprints.fill(0) }
    }

    val readOnlyBytes: ByteArray by lazy {
        val handle = create("legacy-test-only".toByteArray())
        try {
            val group = NativeBridge.addCategory(handle, "Synthetic group")
            NativeBridge.upsert(handle, """{"id":"99999999-9999-4999-8999-999999999999","title":"Synthetic account","username":"synthetic","password":"fixture password","url":"","notes":"","category":"$group","created_at":1,"modified_at":1}""")
            NativeBridge.save(handle)
        } finally { NativeBridge.close(handle) }
    }

    private fun index(fingerprints: ByteArray): String {
        require(fingerprints.size == 64)
        return fingerprints.joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun <T> withPassword(password: ByteArray, action: (ByteArray) -> T): T {
        val copy = password.copyOf()
        try { return action(copy) } finally { copy.fill(0) }
    }
}
