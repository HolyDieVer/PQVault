package org.pqvault.app

/** Real JNI fixtures only: retains encrypted packages indexed by public hashes, never passwords or handles. */
object PqcTestVaultNative : PqcVaultNative by jniPqcVaultNative {
    private val packages = mutableMapOf<String, ByteArray>()

    fun create(password: ByteArray): Long {
        val encrypted = withPassword(password) { pqcCreateKeys(it) }
        try {
            val key = withPassword(password) { pqcUnlockKeys(encrypted, it) }
            try {
                val fingerprints = pqcKeyFingerprints(key)
                synchronized(packages) { packages[index(fingerprints)] = encrypted.copyOf() }
                return create(key)
            } finally { runCatching { pqcCloseKeys(key) } }
        } finally { encrypted.fill(0) }
    }

    fun unlock(data: ByteArray, password: ByteArray): Long {
        val encrypted = packageFor(fingerprintsFor(data))
        try {
            val key = withPassword(password) { pqcUnlockKeys(encrypted, it) }
            try { return unlock(data, key) }
            finally { runCatching { pqcCloseKeys(key) } }
        } finally { encrypted.fill(0) }
    }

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

    private fun index(fingerprints: ByteArray): String {
        require(fingerprints.size == 64)
        return fingerprints.joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun <T> withPassword(password: ByteArray, action: (ByteArray) -> T): T {
        val copy = password.copyOf()
        try { return action(copy) } finally { copy.fill(0) }
    }
}
