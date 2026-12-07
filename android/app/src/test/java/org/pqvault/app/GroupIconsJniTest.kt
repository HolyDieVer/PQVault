package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class GroupIconsJniTest {
    @Test fun chosenEntryIconAndMembershipSurviveEncryptedReopen() {
        val password = "group-jvm-synthetic-master".toByteArray()
        val handle = NativeBridge.create(password.copyOf())
        var reopened = 0L
        try {
            val group = NativeBridge.addCategory(handle, "Тестова група")
            NativeBridge.upsert(handle, """{"id":"99999999-9999-4999-8999-999999999999","title":"Synthetic icon","username":"","password":"test-only","url":"","notes":"","category":"$group","icon_id":"steam","created_at":1,"modified_at":1}""")
            val encrypted = NativeBridge.save(handle)
            assertFalse(encrypted.toString(Charsets.UTF_8).contains("Synthetic icon"))
            reopened = NativeBridge.unlock(encrypted, password.copyOf())
            val snapshot = NativeBridge.snapshot(reopened)
            assertTrue(snapshot.contains("\"icon_id\":\"steam\""))
            assertEquals("key", VaultIconIds.resolve("steam"))
            assertTrue(snapshot.contains("\"category\":\"$group\""))
            assertFalse(snapshot.contains("test-only"))
        } finally {
            if (reopened > 0) NativeBridge.close(reopened)
            NativeBridge.close(handle)
            password.fill(0)
        }
    }
    @Test fun groupRenameAndIconChangeRetainEntriesAndIdsAcrossSave() {
        val master = "group-edit-synthetic-master".toByteArray()
        val handle = NativeBridge.create(master.copyOf())
        var reopened = 0L
        val group = "11111111-1111-4111-8111-111111111111"
        val id = "22222222-2222-4222-8222-222222222222"
        try {
            NativeBridge.upsertCategory(handle, """{"id":"$group","name":"Before","icon_id":"bank"}""")
            fun saveEntry(category: String) = NativeBridge.upsert(handle,
                """{"id":"$id","title":"Synthetic member","username":"","password":"test-only","url":"","notes":"","category":$category,"icon_id":"discord","created_at":1,"modified_at":1}""")
            saveEntry("\"$group\"")
            NativeBridge.upsertCategory(handle, """{"id":"$group","name":"After","icon_id":"gamepad"}""")
            reopened = NativeBridge.unlock(NativeBridge.save(handle), master.copyOf())
            val snapshot = NativeBridge.snapshot(reopened)
            assertTrue(snapshot.contains("\"id\":\"$id\""))
            assertTrue(snapshot.contains("\"category\":\"$group\""))
            assertTrue(snapshot.contains("\"name\":\"After\""))
            assertTrue(snapshot.contains("\"icon_id\":\"gamepad\""))
            assertTrue(snapshot.contains("\"icon_id\":\"discord\""))
            assertFalse(snapshot.contains("Before"))
            saveEntry("null")
            assertTrue(NativeBridge.snapshot(handle).contains("\"category\":null"))
            assertTrue(NativeBridge.snapshot(handle).contains("\"id\":\"$group\""))
        } finally {
            if (reopened > 0) NativeBridge.close(reopened)
            NativeBridge.close(handle); master.fill(0)
        }
    }

    @Test fun actualPreIconEncryptedFileOpensWithEntryAndGroupDefaults() {
        val root = File(requireNotNull(System.getProperty("pqvault.projectRoot")))
        val bytes = root.resolve("tests/fixtures/legacy-icons-0.3.pqv").readBytes()
        val master = "legacy-test-only".toByteArray()
        val handle = NativeBridge.unlock(bytes, master)
        try {
            val snapshot = NativeBridge.snapshot(handle)
            assertTrue(snapshot.contains("\"icon_id\":\"key\""))
            assertTrue(snapshot.contains("\"icon_id\":\"folder\""))
            assertTrue(snapshot.contains("Synthetic account"))
            assertFalse(snapshot.contains("fixture password"))
        } finally { NativeBridge.close(handle); master.fill(0) }
    }

    @Test fun unknownIconsAreRetainedButRenderedWithDefaultsAndClosedHandleRejectsChanges() {
        val handle = NativeBridge.create("unknown-icon-test-master".toByteArray())
        val group = "44444444-4444-4444-8444-444444444444"
        NativeBridge.upsertCategory(handle, """{"id":"$group","name":"Future","icon_id":"future-brand"}""")
        assertTrue(NativeBridge.snapshot(handle).contains("future-brand"))
        assertEquals("folder", VaultIconIds.resolve("future-brand", group = true))
        NativeBridge.close(handle)
        try {
            NativeBridge.upsertCategory(handle, """{"id":"$group","name":"Late","icon_id":"key"}""")
            fail("Closed handle must reject category mutation")
        } catch (_: IllegalStateException) { }
        try {
            NativeBridge.reveal(handle, "99999999-9999-4999-8999-999999999999")
            fail("Closed handle must reject copy/reveal")
        } catch (_: IllegalStateException) { }
    }

}
