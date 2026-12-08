package org.melodist.model

import kotlinx.serialization.Serializable

@Serializable
data class FavoriteCategoryFolder(
    val id: Long = 0L,
    val title: String = "",
    val categoryKey: String = "",
    val songIds: List<Long> = emptyList(),
)

@Serializable
data class FavoriteCategoryTab(
    val key: String = "",
    val title: String = "",
    val folders: List<FavoriteCategoryFolder> = emptyList(),
)

@Serializable
data class FavoriteCategoryResult(
    val tabs: List<FavoriteCategoryTab> = emptyList(),
) {
    val isEmpty: Boolean
        get() = tabs.none { it.folders.isNotEmpty() }
}
