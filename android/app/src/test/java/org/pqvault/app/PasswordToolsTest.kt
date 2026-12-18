package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask

class PasswordToolsTest {
    @Test fun stoppingAnOldActivityCannotDisableClipboardInANewerActiveActivity() {
        val owners = ForegroundOwners()
        val old = Any()
        val newer = Any()
        owners.set(old, true)
        owners.set(newer, true)
        owners.set(old, false) // Old onStop follows new onStart.
        assertTrue(owners.isActive())
        owners.set(old, false) // Old ViewModel onCleared repeats release.
        assertTrue(owners.isActive())
        owners.set(newer, true) // Duplicate start is idempotent.
        owners.set(newer, false)
        assertFalse(owners.isActive())
    }

    private class Port : PasswordClipboardPort {
        var text: String? = null
        var marker: String? = null
        var unavailable = false
        override fun write(bytes: ByteArray, marker: String): Boolean {
            if (unavailable) return false
            text = bytes.toString(Charsets.UTF_8); this.marker = marker
            return true
        }
        override fun clearIfOwned(marker: String): ClipboardClearResult {
            if (unavailable) return ClipboardClearResult.Unavailable
            if (this.marker != marker) return ClipboardClearResult.Replaced
            text = null; this.marker = null
            return ClipboardClearResult.Cleared
        }
    }

    @Test fun hiddenEntryCopiesActualNativePasswordAndWipesTemporaryBytes() {
        val handle = PqcTestVaultNative.create("copy-test-only-master".toByteArray())
        try {
            val id = "88888888-8888-4888-8888-888888888888"
            NativeBridge.upsert(handle, """{"id":"$id","title":"Synthetic","username":"","password":"hidden-test-only","url":"","notes":"","category":null,"created_at":1,"modified_at":1}""")
            // Snapshot is the source of a hidden/read-only detail screen; it has no password.
            assertFalse(NativeBridge.snapshot(handle).contains("hidden-test-only"))
            val port = Port()
            val clipboard = PasswordClipboard(port, { 0L }, { _, _ -> })
            val task = SecretBuffer()
            val request = task.begin()
            val bytes = NativeBridge.reveal(handle, id)
            assertTrue(task.complete(request, bytes))
            assertTrue(task.consume(request) { clipboard.copy(it.copyOf()) })
            assertEquals("hidden-test-only", port.text)
            assertArrayEquals(ByteArray(bytes.size), bytes)
        } finally { NativeBridge.close(handle) }
    }

    @Test fun thirtySecondCleanupPreservesNewClipboardContentEvenIfTextIsIdentical() {
        var now = 0L
        val scheduled = mutableListOf<() -> Unit>()
        val port = Port()
        val clipboard = PasswordClipboard(port, { now }, { delay, action ->
            assertEquals(30_000L, delay); scheduled.add(action)
        })
        val bytes = "test-only".toByteArray()
        assertTrue(clipboard.copy(bytes))
        assertArrayEquals(ByteArray(bytes.size), bytes)
        val originalMarker = port.marker
        port.marker = "another-app-marker" // Same text, a different clipboard entry.
        now = 30_000L; scheduled.single().invoke()
        assertEquals("test-only", port.text)
        assertNotEquals(originalMarker, port.marker)
    }

    @Test fun onlyCurrentOwnedCopyIsClearedWhenItsOwnDeadlinePasses() {
        var now = 0L
        val scheduled = mutableListOf<() -> Unit>()
        val port = Port()
        val clipboard = PasswordClipboard(port, { now }, { _, action -> scheduled.add(action) })
        clipboard.copy("first-test-only".toByteArray())
        val firstMarker = port.marker
        now = 20_000L
        clipboard.copy("second-test-only".toByteArray())
        assertNotEquals(firstMarker, port.marker)
        now = 30_000L; scheduled[0]()
        assertEquals("second-test-only", port.text)
        now = 50_000L; scheduled[1]()
        assertNull(port.text)
    }

    @Test fun unavailableBackgroundClipboardIsRetriedOnFocusWithoutRetainingPassword() {
        var now = 0L
        var scheduled: (() -> Unit)? = null
        val port = Port()
        val clipboard = PasswordClipboard(port, { now }, { _, action -> scheduled = action })
        clipboard.copy("background-test-only".toByteArray())
        port.unavailable = true
        now = 30_000L; scheduled!!()
        assertEquals("background-test-only", port.text)
        port.unavailable = false; clipboard.retryExpired()
        assertNull(port.text)
    }

    @Test fun failedClipboardWriteStillWipesInputAndDoesNotScheduleCleanup() {
        val port = Port().apply { unavailable = true }
        val clipboard = PasswordClipboard(port, { 0L }, { _, _ -> fail("failed write scheduled cleanup") })
        val bytes = "test-only".toByteArray()
        assertFalse(clipboard.copy(bytes))
        assertArrayEquals(ByteArray(bytes.size), bytes)
    }

    @Test fun blockedNativeResultAfterLockIsWipedAndCannotReachClipboardOrGenerator() {
        val task = SecretBuffer()
        val request = task.begin()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val bytes = "late-test-only".toByteArray()
        val result = FutureTask {
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            task.complete(request, bytes)
        }
        val worker = Thread(result)
        worker.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        task.clear() // Same invalidation used by lock and generator dismissal.
        release.countDown(); worker.join(5_000)
        assertFalse(worker.isAlive)
        assertFalse(result.get(5, TimeUnit.SECONDS))
        assertArrayEquals(ByteArray(bytes.size), bytes)
        assertFalse(task.consume(request) { fail("late clipboard delivery") })
        assertFalse(task.read(request) { fail("late generator display") })
    }

    @Test fun lockWipesCompletedResultBeforeMainThreadDeliveryAndOldCleanupLeavesNewResult() {
        val task = SecretBuffer()
        val old = task.begin()
        val bytes = "completed-test-only".toByteArray()
        task.complete(old, bytes)
        task.clear()
        assertArrayEquals(ByteArray(bytes.size), bytes)
        assertFalse(task.read(old) { fail("locked display") })
        val newer = task.begin()
        val next = "new-test-only".toByteArray()
        task.complete(newer, next)
        task.discard(old)
        assertTrue(task.consume(newer) { assertEquals("new-test-only", it.toString(Charsets.UTF_8)) })
        assertArrayEquals(ByteArray(next.size), next)
    }

    @Test fun generatorValidationExplainsDisabledTypesAndTooShortLength() {
        assertNotNull(GeneratorOptions(length = 1).validationError())
        assertNotNull(GeneratorOptions(lowercase = false, uppercase = false, digits = false, special = false).validationError())
        for ((lower, upper, digits, special) in listOf(
            listOf(true, false, false, false), listOf(false, true, false, false),
            listOf(false, false, true, false), listOf(false, false, false, true)
        )) {
            assertNull(GeneratorOptions(1, lower, upper, digits, special).validationError())
        }
        assertNotNull(GeneratorOptions(length = 31).validationError())
    }

    @Test fun kotlinJniGeneratorRejectsInvalidInputsAndSupportsLengthOneAndThirty() {
        for ((length, mask) in listOf(-1 to 1, 0 to 1, 31 to 15, Int.MAX_VALUE to 1,
            30 to 0, 1 to 15, 10 to 16, 10 to -1, 10 to 256)) {
            try { NativeBridge.generatePassword(length, mask); fail("invalid JNI generator options accepted") }
            catch (_: IllegalArgumentException) { }
        }
        for ((length, mask) in listOf(1 to 1, 1 to 2, 1 to 4, 1 to 8, 30 to 15)) {
            val bytes = NativeBridge.generatePassword(length, mask)
            try { assertEquals(length, bytes.size) } finally { bytes.fill(0) }
        }
    }
}
