package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test

/** Actual host JNI checks; these do not exercise Android Keystore or a device prompt. */
class BiometricNativeTest {
    private fun master() = "biometric-jni-synthetic".toByteArray()
    private fun wiped(bytes: ByteArray) = assertTrue("JNI input must be wiped", bytes.all { it == 0.toByte() })
    private fun entry(notes: String = "") = """{"id":"11111111-1111-4111-8111-111111111111","title":"Synthetic biometric","username":"","password":"test-only-secret","url":"","notes":"$notes","category":null,"created_at":1,"modified_at":1}"""

    @Test fun nativeMaterialRoundtripWipesInputsAndSurvivesSaveAndPasswordRecovery() {
        val createPassword = master()
        var current = NativeBridge.create(createPassword)
        wiped(createPassword)
        var reopened = 0L
        var material: ByteArray? = null
        try {
            val initial = NativeBridge.save(current)
            val fresh = master()
            material = NativeBridge.biometricEnroll(current, initial, fresh)
            wiped(fresh)
            assertEquals(96, material.size)
            assertArrayEquals("PQBIOKEY".toByteArray(), material.copyOfRange(0, 8))
            assertArrayEquals(initial.copyOfRange(0, 48), material.copyOfRange(16, 64))
            NativeBridge.close(current)
            current = 0L
            val unlockMaterial = material.copyOf()
            current = NativeBridge.biometricUnlock(initial, unlockMaterial)
            wiped(unlockMaterial)
            NativeBridge.upsert(current, entry("synthetic".repeat(128)))
            val bigger = NativeBridge.save(current)
            NativeBridge.remove(current, "11111111-1111-4111-8111-111111111111")
            val smaller = NativeBridge.save(current)
            assertTrue(bigger.size > initial.size)
            assertTrue(smaller.size < bigger.size)
            for (file in listOf(bigger, smaller)) {
                val input = material.copyOf()
                reopened = NativeBridge.biometricUnlock(file, input)
                wiped(input)
                val snapshot = NativeBridge.snapshot(reopened)
                NativeBridge.close(reopened)
                reopened = 0L
                val recoveryPassword = master()
                reopened = NativeBridge.unlock(file, recoveryPassword)
                wiped(recoveryPassword)
                assertEquals(snapshot, NativeBridge.snapshot(reopened))
                NativeBridge.close(reopened)
                reopened = 0L
            }
        } finally {
            material?.fill(0)
            if (reopened > 0) NativeBridge.close(reopened)
            if (current > 0) NativeBridge.close(current)
        }
    }

    @Test fun freshWrongMasterUnrelatedAndClosedHandlesWipePasswordsWithoutChangingSession() {
        val current = NativeBridge.create(master())
        val unrelated = NativeBridge.create(master())
        var closed = false
        try {
            NativeBridge.upsert(current, entry())
            val file = NativeBridge.save(current)
            val before = NativeBridge.snapshot(current)
            val wrong = "wrong-fresh-master".toByteArray()
            assertThrows(IllegalStateException::class.java) { NativeBridge.biometricEnroll(current, file, wrong) }
            wiped(wrong)
            val fresh = master()
            assertThrows(IllegalStateException::class.java) { NativeBridge.biometricEnroll(unrelated, file, fresh) }
            wiped(fresh)
            assertEquals(before, NativeBridge.snapshot(current))
            NativeBridge.close(current)
            closed = true
            val closedPassword = master()
            assertThrows(IllegalStateException::class.java) { NativeBridge.biometricEnroll(current, file, closedPassword) }
            wiped(closedPassword)
        } finally {
            if (!closed) NativeBridge.close(current)
            NativeBridge.close(unrelated)
        }
    }

    @Test fun malformedAndOversizedSecretInputsAreWipedBeforeInvalidFileOrHandleChecks() {
        val current = NativeBridge.create(master())
        try {
            val file = NativeBridge.save(current)
            for (size in listOf(0, 1, 95, 97, 1025, 1_048_577)) {
                val material = ByteArray(size) { 42 }
                assertThrows(IllegalArgumentException::class.java) { NativeBridge.biometricUnlock(byteArrayOf(), material) }
                wiped(material)
            }
            for (size in listOf(0, 1025, 1_048_577)) {
                val password = ByteArray(size) { 42 }
                assertThrows(IllegalArgumentException::class.java) { NativeBridge.biometricEnroll(0, file, password) }
                wiped(password)
            }
            val fresh = master()
            assertThrows(IllegalStateException::class.java) { NativeBridge.biometricEnroll(0, byteArrayOf(), fresh) }
            wiped(fresh)
            val invalidFilePassword = master()
            assertThrows(IllegalStateException::class.java) { NativeBridge.biometricEnroll(current, byteArrayOf(), invalidFilePassword) }
            wiped(invalidFilePassword)
        } finally { NativeBridge.close(current) }
    }

    @Test fun originalPasswordApisWipeOversizedArraysBeforeRejectingThem() {
        for (size in listOf(0, 1025, 1_048_577)) {
            val createPassword = ByteArray(size) { 42 }
            assertThrows(IllegalArgumentException::class.java) { NativeBridge.create(createPassword) }
            wiped(createPassword)
            val openPassword = ByteArray(size) { 42 }
            assertThrows(IllegalArgumentException::class.java) { NativeBridge.unlock(byteArrayOf(), openPassword) }
            wiped(openPassword)
        }
    }

    @Test fun corruptedContextWrapperBodyAndOversizedFilesWipeMaterialWithoutHandles() {
        val current = NativeBridge.create(master())
        var material: ByteArray? = null
        try {
            val file = NativeBridge.save(current)
            material = NativeBridge.biometricEnroll(current, file, master())
            val before = NativeBridge.snapshot(current)
            for (offset in listOf(8, 20, 32, 48, 80, 128, file.lastIndex)) {
                val changed = file.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() }
                val input = material.copyOf()
                assertThrows(IllegalStateException::class.java) { NativeBridge.biometricUnlock(changed, input) }
                wiped(input)
                val password = master()
                assertThrows(IllegalStateException::class.java) { NativeBridge.biometricEnroll(current, changed, password) }
                wiped(password)
            }
            val tooLarge = ByteArray(16 * 1024 * 1024 + 145)
            val input = material.copyOf()
            assertThrows(IllegalArgumentException::class.java) { NativeBridge.biometricUnlock(tooLarge, input) }
            wiped(input)
            val password = master()
            assertThrows(IllegalArgumentException::class.java) { NativeBridge.biometricEnroll(current, tooLarge, password) }
            wiped(password)
            assertEquals(before, NativeBridge.snapshot(current))
            val goodInput = material.copyOf()
            val reopened = NativeBridge.biometricUnlock(file, goodInput)
            try { wiped(goodInput); assertEquals(before, NativeBridge.snapshot(reopened)) }
            finally { NativeBridge.close(reopened) }
        } finally { material?.fill(0); NativeBridge.close(current) }
    }

    @Test fun failedNativeValidationConsumesNoSessionsAndEightSessionLimitStillApplies() {
        val handles = mutableListOf(NativeBridge.create(master()))
        var material: ByteArray? = null
        try {
            val file = NativeBridge.save(handles.first())
            material = NativeBridge.biometricEnroll(handles.first(), file, master())
            val damaged = file.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            repeat(8) {
                val input = material.copyOf()
                assertThrows(IllegalStateException::class.java) { NativeBridge.biometricUnlock(damaged, input) }
                wiped(input)
            }
            repeat(7) {
                val input = material.copyOf()
                handles += NativeBridge.biometricUnlock(file, input)
                wiped(input)
            }
            val overflow = material.copyOf()
            assertThrows(IllegalArgumentException::class.java) { NativeBridge.biometricUnlock(file, overflow) }
            wiped(overflow)
            val password = master()
            val enrolledAtCapacity = NativeBridge.biometricEnroll(handles.first(), file, password)
            try { wiped(password); assertEquals(96, enrolledAtCapacity.size) }
            finally { enrolledAtCapacity.fill(0) }
        } finally { material?.fill(0); handles.forEach(NativeBridge::close) }
    }
}
