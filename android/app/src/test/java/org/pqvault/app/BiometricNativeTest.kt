package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test

/** The isolated old adapter never authorizes a v2 file, regardless of supplied material. */
class BiometricNativeTest {
    @Test fun oldAdapterRejectsEnrollmentAndWipesEveryPassword() {
        for (size in listOf(0, 1, 32, 1025, 1_048_577)) {
            val password = ByteArray(size) { 42 }
            assertThrows(IllegalStateException::class.java) { JniBiometricNative.enroll(0, byteArrayOf(), password) }
            assertTrue(password.all { it == 0.toByte() })
        }
    }
    @Test fun oldMaterialCannotOpenARealV2VaultAndIsWiped() {
        val handle = PqcTestVaultNative.create("synthetic-master".toByteArray())
        try {
            val bytes = NativeBridge.save(handle)
            for (size in listOf(0, 96, 97, 1_048_577)) {
                val material = ByteArray(size) { 42 }
                assertThrows(IllegalStateException::class.java) { JniBiometricNative.unlock(bytes, material) }
                assertTrue(material.all { it == 0.toByte() })
            }
            assertTrue(NativeBridge.snapshot(handle).contains("entries"))
        } finally { NativeBridge.close(handle) }
    }
    @Test fun localPackagePasswordApisWipeRejectedOversizedArrays() {
        for (size in listOf(0, 1025, 1_048_577)) {
            val password = ByteArray(size) { 42 }
            assertThrows(IllegalArgumentException::class.java) { NativeBridge.pqcCreateKeys(password) }
            assertTrue(password.all { it == 0.toByte() })
            val input = ByteArray(size) { 42 }
            assertThrows(IllegalArgumentException::class.java) { NativeBridge.pqcUnlockKeys(byteArrayOf(), input) }
            assertTrue(input.all { it == 0.toByte() })
        }
    }
}
