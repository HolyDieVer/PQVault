package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test

class VaultGroupsTest {
    private fun entry(id: String, group: String?, title: String = id) =
        EntryView(id, title, "synthetic", "", "", group, 1, 1)

    @Test fun groupAllAndUngroupedDestinationsFilterMembershipIndependentlyOfSearch() {
        val entries = listOf(entry("one", "group-a"), entry("two", "group-b"), entry("three", null))
        assertEquals(listOf("one"), entriesFor(entries, EntryFilter.Group("group-a"), "").map { it.id })
        assertEquals(listOf("three"), entriesFor(entries, EntryFilter.Ungrouped, "").map { it.id })
        assertEquals(3, entriesFor(entries, EntryFilter.All, "synthetic").size)
        assertTrue(entriesFor(entries, EntryFilter.Group("group-a"), "two").isEmpty())
        assertTrue(entriesFor(entries, EntryFilter.Groups, "").isEmpty())
    }

    @Test fun missingAndUnknownIconsUseSafeContextDefaults() {
        assertEquals("key", VaultIconIds.resolve(null, group = false))
        assertEquals("folder", VaultIconIds.resolve(null, group = true))
        assertEquals("key", VaultIconIds.resolve("future-icon", group = false))
        assertEquals("folder", VaultIconIds.resolve("future-icon", group = true))
        for (id in listOf("key", "lock", "folder", "file", "browser", "mail", "bank", "gamepad")) {
            assertEquals(id, VaultIconIds.resolve(id, group = false))
        }
        for (id in listOf("discord", "steam")) {
            assertFalse(VaultIconIds.labels.containsKey(id))
            assertEquals("key", VaultIconIds.resolve(id, group = false))
            assertEquals("folder", VaultIconIds.resolve(id, group = true))
        }
    }
}
