package org.pqvault.app

// Display metadata lives only in the unlocked ViewModel; never saved-state bundles.
data class GroupView(val id: String, val name: String, val iconId: String = "folder")

sealed interface EntryFilter {
    data object Groups : EntryFilter
    data object All : EntryFilter
    data object Ungrouped : EntryFilter
    data class Group(val id: String) : EntryFilter
}

fun entriesFor(entries: List<EntryView>, filter: EntryFilter, query: String): List<EntryView> =
    entries.filter { entry ->
        val member = when (filter) {
            EntryFilter.Groups -> false
            EntryFilter.All -> true
            EntryFilter.Ungrouped -> entry.category == null
            is EntryFilter.Group -> entry.category == filter.id
        }
        member && (entry.title.contains(query, ignoreCase = true) || entry.username.contains(query, ignoreCase = true))
    }.sortedBy { it.title.lowercase() }

object VaultIconIds {
    val labels = linkedMapOf(
        "key" to "Ключ", "lock" to "Замок", "folder" to "Папка", "file" to "Файл",
        "browser" to "Браузер", "mail" to "Пошта", "bank" to "Банк",
        "gamepad" to "Ігри", "discord" to "Discord", "steam" to "Steam®",
    )
    fun resolve(id: String?, group: Boolean = false): String =
        id?.takeIf { it in labels } ?: if (group) "folder" else "key"
}
